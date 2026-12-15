package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.graphics.fonts.FontStyle
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.CreativeRaster
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularBundledTypeface
import com.greenezone.gzphotoeditor.editor.TextAlignment
import com.greenezone.gzphotoeditor.editor.TextArc
import com.greenezone.gzphotoeditor.editor.TextDirection
import com.greenezone.gzphotoeditor.editor.TextFont
import com.greenezone.gzphotoeditor.editor.TextOverlay
import com.greenezone.gzphotoeditor.editor.TextParagraph
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularBundledFontRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun actualFontSelectionChangesExportAndColdNamedReopenRetainsItsExactIdentity() =
        verifySelectedFont(Bundled, CAPTION, PROJECT, TextDirection.RTL, expectsDifferentPixels = true)

    @Test fun devanagariFontKeepsShapedTextThroughNamedReopenAndPng() =
        verifySelectedFont(Devanagari, "ईँ क्षि त्र ज्ञ\nCafé 日本語", "Bundled Devanagari",
            TextDirection.LTR, expectsDifferentPixels = false)

    @Test fun devanagariStyleBoldUsesTheLicensedFaceThroughNamedReopenAndPng() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "Named Devanagari Bold"
        val original = source()
        val sentinel = byteArrayOf(32, 13, 68)
        val layer = TextOverlay(content = "ईँ क्षि त्र ज्ञ", font = Devanagari, width = .88f,
            height = .45f, size = .14f)
        val entry = EditDocument(creative = CreativeDocument(text = listOf(layer)))
        val expected = entry.copy(creative = entry.creative.copy(text = listOf(layer.copy(bold = true))))

        fun ink(pixels: IntArray) = BooleanArray(pixels.size) { Color.red(pixels[it]) > 120 }

        // Load one physical face at a time from the installed APK. Do not use the editor's face resolver or raster.
        fun reference(apk: ZipFile, filename: String, weight: Int): BooleanArray {
            val resource = requireNotNull(apk.getEntry("gz_fonts/noto_sans_deva_2_007/" + filename))
            val bytes = apk.getInputStream(resource).use { it.readBytes() }
            val storage = ByteBuffer.allocateDirect(bytes.size)
            storage.put(bytes)
            storage.flip()
            val family = FontFamily.Builder(Font.Builder(storage).build()).build()
            val face = Typeface.CustomFallbackBuilder(family)
                .setStyle(FontStyle(weight, FontStyle.FONT_SLANT_UPRIGHT))
                .setSystemFallback("sans-serif")
                .build()
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = face
                textSize = layer.size * 320f
                color = Color.WHITE
            }
            val words = layer.content
            val advance = paint.getRunAdvance(words, 0, words.length, 0, words.length, false, words.length)
            assertTrue("The reference must fit one line at its authored size.", advance < 360 * layer.width * .94f)
            assertTrue(paint.textSize * 1.21f < 320 * layer.height)
            val baseline = layer.y * 320 - (paint.ascent() + paint.descent()) / 2f
            val bitmap = newBitmap()
            return try {
                Canvas(bitmap).drawTextRun(words, 0, words.length, 0, words.length,
                    layer.x * 360 - advance / 2f, baseline, false, paint)
                ink(bitmapPixels(bitmap))
            } finally {
                bitmap.recycle()
            }
        }

        val (normalReference, boldReference) = ZipFile(context.applicationInfo.sourceDir).use { apk ->
            reference(apk, "NotoDeva-Regular.ttf", FontStyle.FONT_WEIGHT_NORMAL) to
                reference(apk, "NotoDeva-Bold.ttf", FontStyle.FONT_WEIGHT_BOLD)
        }
        val different = normalReference.indices.filter { normalReference[it] != boldReference[it] }
        assertTrue("The independent faces must produce distinguishable shaped masks.", different.size >= 100)

        RegularDngWorkspace(context).use { fixture ->
            val input = fixture.png("devanagari-style-source", original)
            val normalOutput = fixture.png("devanagari-normal", sentinel)
            val boldOutput = fixture.png("devanagari-bold-reopened", sentinel)
            assertTrue(ProjectStore.save(fixture.storage, name, input, entry))
            lateinit var saved: NativeRegularState

            fun showStyle() {
                compose.onNodeWithTag("photo-tools").performScrollToNode(hasText("Text", substring = false))
                tap("Text")
                compose.onNodeWithTag("regular-text-controls").performScrollToIndex(2)
                tap("Style")
            }

            fun export(editor: RegularDngEditor, destination: Uri) {
                editor.sendOrdinaryPng(destination) { assertArrayEquals(sentinel, fixture.read(destination)) }
                editor.waitText("Saved 360 × 320", substring = true)
            }

            fixture.withEditor(compose) { editor ->
                editor.openProject(name, scrollToCommand = true)
                val normal = editor.awaitRegular { it.uri == input && it.savedRef != null && it.document == entry }
                export(editor, normalOutput)
                showStyle()
                tap("Bold")
                val bold = editor.awaitRegular {
                    it.ownerId == normal.ownerId && it.document.creative.text.singleOrNull()?.bold == true
                }
                assertEquals(expected, bold.document)
                assertEquals(normal.history.undo + entry, bold.history.undo)
                assertTrue(bold.history.redo.isEmpty())
                compose.onNodeWithText("Bold", substring = false).assertIsDisplayed().assertIsSelected()
                editor.undo()
                editor.awaitRegular { it.ownerId == normal.ownerId && it.document == entry }
                editor.redo()
                editor.awaitRegular { it.ownerId == normal.ownerId && it.document == expected && it.history == bold.history }
                editor.openMountedPhotoOption("Save project")
                editor.waitText("Project saved on your phone")
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                assertEquals(input, named.content.image)
                assertEquals(expected, named.content.document)
                saved = editor.awaitRegular {
                    it.ownerId == normal.ownerId && it.savedRef == named.project && it.document == expected && it.clean == expected
                }
            }

            fixture.withEditor(compose) { editor ->
                val restored = editor.awaitRegular { it.ownerId == saved.ownerId &&
                    it.savedRef == saved.savedRef && it.uri == input && it.document == expected }
                editor.openProject(name, restoredPhoto = true)
                val reopened = editor.awaitRegular { it.ownerId != restored.ownerId &&
                    it.savedRef == restored.savedRef && it.uri == input && it.document == expected }
                assertEquals(Devanagari, reopened.document.creative.text.single().font)
                assertTrue(reopened.document.creative.text.single().bold)
                showStyle()
                compose.onNodeWithText("Bold", substring = false).assertIsDisplayed().assertIsSelected()
                export(editor, boldOutput)
            }

            fun assertFace(label: String, output: Uri, expectedInk: BooleanArray) {
                val decoded = pixels(fixture.read(output))
                assertEquals(Base, decoded.first())
                val actual = ink(decoded)
                val common = expectedInk.indices.count { expectedInk[it] && actual[it] }
                assertTrue("$label must match the independent shaped glyphs.",
                    common > .9 * expectedInk.count { it } && common > .9 * actual.count { it })
                assertTrue("$label must use the expected weight where the two faces differ.",
                    different.count { actual[it] == expectedInk[it] } > .8 * different.size)
            }

            assertFace("Normal", normalOutput, normalReference)
            assertFace("Reopened Bold", boldOutput, boldReference)
            assertArrayEquals(original, fixture.read(input))
        }
    }

    @Test fun arabicBoldItalicStaysEditableThroughNamedReopenAndPng() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "Arabic Bold Italic"
        val original = source()
        val sentinel = byteArrayOf(27, 54, 81)
        val layer = TextOverlay(content = "سَلَامٌ عَلَيْكُمْ", width = .90f, height = .48f, size = .17f)
        val entry = EditDocument(creative = CreativeDocument(text = listOf(layer)))
        val bundled = entry.copy(creative = CreativeDocument(text = listOf(layer.copy(font = Bundled))))
        val bold = bundled.copy(creative = CreativeDocument(text = listOf(layer.copy(font = Bundled, bold = true))))
        val slanted = bold.copy(creative = CreativeDocument(
            text = listOf(layer.copy(font = Bundled, bold = true, italic = true))))

        fun showText() {
            compose.onNodeWithTag("photo-tools").performScrollToNode(hasText("Text", substring = false))
            tap("Text")
        }

        fun chooseSetting(index: Int, label: String) {
            compose.onNodeWithTag("regular-text-controls").performScrollToIndex(index)
            tap(label)
        }

        fun awaitState(editor: RegularDngEditor, expected: NativeRegularState): NativeRegularState {
            val state = editor.awaitRegular {
                it.ownerId == expected.ownerId && it.contentRevision >= expected.contentRevision &&
                    it.document == expected.document && it.viewport == expected.viewport &&
                    it.savedRef == expected.savedRef && it.clean == expected.clean
            }
            assertEquals("The settled caption, history and source must belong to the same owner", expected, state)
            return state
        }

        RegularDngWorkspace(context).use { fixture ->
            val input = fixture.png("arabic-style-source", original)
            val uprightOutput = fixture.png("arabic-bold-upright", sentinel)
            val slantedOutput = fixture.png("arabic-bold-italic-reopened", sentinel)
            assertTrue(ProjectStore.save(fixture.storage, name, input, entry))
            val seed = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
            lateinit var saved: NativeRegularState

            fun export(editor: RegularDngEditor, destination: Uri) {
                editor.sendOrdinaryPng(destination) { assertArrayEquals(sentinel, fixture.read(destination)) }
                editor.waitText("Saved 360 × 320", substring = true)
            }

            fixture.withRecreatedEditor(compose, beforeRecreate = { editor ->
                editor.openProject(name, scrollToCommand = true)
                val opened = editor.awaitRegular { it.uri == input && it.savedRef == seed.project && it.document == entry }
                assertTrue(opened.history.undo.isEmpty())
                assertTrue(opened.history.redo.isEmpty())
                assertNull(opened.viewport)
                showText()
                val selecting = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.viewport?.let { view ->
                        view.tool == "TEXT" && view.selectedObjectIndex == 0
                    } == true
                }
                assertEquals(opened.copy(viewport = selecting.viewport), selecting)

                fun edit(before: NativeRegularState, document: EditDocument) =
                    awaitState(editor, before.copy(contentRevision = before.contentRevision + 1, document = document,
                        history = before.history.copy(undo = before.history.undo + before.document, redo = emptyList())))

                chooseSetting(0, "Font")
                compose.onNodeWithTag("regular-text-fonts").performScrollToIndex(TextFont.entries.indexOf(Bundled))
                tap(Bundled.label)
                val arabic = edit(selecting, bundled)
                chooseSetting(2, "Style")
                tap("Bold")
                val upright = edit(arabic, bold)
                compose.onNodeWithText("Bold", substring = false).assertIsDisplayed().assertIsSelected()
                export(editor, uprightOutput)
                awaitState(editor, upright)

                chooseSetting(2, "Style")
                tap("Italic")
                val italic = edit(upright, slanted)
                compose.onNodeWithText("Bold", substring = false).assertIsDisplayed().assertIsSelected()
                compose.onNodeWithText("Italic", substring = false).assertIsDisplayed().assertIsSelected()
                editor.undo()
                val undone = awaitState(editor, upright.copy(contentRevision = italic.contentRevision + 1,
                    history = upright.history.copy(redo = listOf(slanted))))
                editor.redo()
                val redone = awaitState(editor, italic.copy(contentRevision = undone.contentRevision + 1))

                editor.openMountedPhotoOption("Save project")
                editor.waitText("Project saved on your phone")
                val updated = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                assertNotEquals(seed.project, updated.project)
                assertEquals(seed.project.id, updated.project.id)
                assertNull(updated.content.linkedWork)
                assertEquals(name, updated.project.name)
                assertEquals(input, updated.content.image)
                assertEquals(slanted, updated.content.document)
                saved = awaitState(editor, redone.copy(savedRef = updated.project, clean = slanted))
            }, afterRecreate = { editor ->
                editor.awaitRecreatedPrecisionPhoto()
                val restored = awaitState(editor, saved)
                editor.openProject(name, restoredPhoto = true)
                val reopened = editor.awaitRegular {
                    it.ownerId != restored.ownerId && it.uri == input && it.savedRef == restored.savedRef &&
                        it.document == slanted
                }
                assertEquals(slanted, reopened.clean)
                assertEquals(slanted, reopened.entry)
                assertTrue(reopened.history.undo.isEmpty())
                assertTrue(reopened.history.redo.isEmpty())
                assertNull(reopened.viewport)

                showText()
                chooseSetting(2, "Style")
                compose.onNodeWithText("Bold", substring = false).assertIsDisplayed().assertIsSelected()
                compose.onNodeWithText("Italic", substring = false).assertIsDisplayed().assertIsSelected()
                val settled = awaitState(editor, reopened.copy(viewport = saved.viewport))
                export(editor, slantedOutput)
                awaitState(editor, settled)
                assertEquals(slanted, ProjectStore.loadNamed(fixture.storage, name)?.content?.document)
            })

            fun ink(pixels: IntArray) = BooleanArray(pixels.size) { Color.red(pixels[it]) > 120 }

            // Build the two references from only the licensed Bold face, outside the editor's
            // two-face resolver. The same weight must produce visibly different upright and slanted ink.
            val (uprightReference, slantedReference) = ZipFile(context.applicationInfo.sourceDir).use { apk ->
                val file = "NotoNaskhArabic-Bold.ttf"
                expectResource(apk, file, 325232,
                    "d328b92b6bb762fd61d6438dddb7b00dd0663115afb292a358101808efe117b2")
                val resource = requireNotNull(apk.getEntry("gz_fonts/noto_naskh_arabic_2_021/" + file))
                val bytes = apk.getInputStream(resource).use { it.readBytes() }
                val buffer = ByteBuffer.allocateDirect(bytes.size)
                buffer.put(bytes)
                buffer.flip()
                val family = FontFamily.Builder(Font.Builder(buffer).build()).build()

                fun reference(slant: Int): BooleanArray {
                    val face = Typeface.CustomFallbackBuilder(family)
                        .setStyle(FontStyle(FontStyle.FONT_WEIGHT_BOLD, slant))
                        .setSystemFallback("sans-serif")
                        .build()
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        typeface = face
                        textSize = layer.size * 320f
                        textAlign = Paint.Align.CENTER
                        color = Color.WHITE
                    }
                    assertTrue("One unclipped line is required for the reference",
                        paint.measureText(layer.content) < 360 * layer.width * .94f &&
                            paint.textSize * 1.21f < 320 * layer.height)
                    val baseline = layer.y * 320 - (paint.ascent() + paint.descent()) / 2f
                    val bitmap = newBitmap()
                    return try {
                        Canvas(bitmap).drawText(layer.content, layer.x * 360, baseline, paint)
                        ink(bitmapPixels(bitmap))
                    } finally {
                        bitmap.recycle()
                    }
                }

                reference(FontStyle.FONT_SLANT_UPRIGHT) to reference(FontStyle.FONT_SLANT_ITALIC)
            }
            val differing = uprightReference.indices.filter { uprightReference[it] != slantedReference[it] }
            assertTrue("The independent Bold references must distinguish slant: ${differing.size} pixels",
                differing.size >= 100)

            fun assertSlant(label: String, uri: Uri, expected: BooleanArray) {
                val decoded = pixels(fixture.read(uri))
                assertEquals(Base, decoded.first())
                val actual = ink(decoded)
                val common = expected.indices.count { expected[it] && actual[it] }
                assertTrue("$label must preserve independently shaped and positioned Arabic ink",
                    common > .9 * expected.count { it } && common > .9 * actual.count { it })
                val matched = differing.count { actual[it] == expected[it] }
                assertTrue("$label must choose its own slant at differing pixels: $matched/${differing.size}",
                    matched > .8 * differing.size)
            }

            assertSlant("Upright Bold", uprightOutput, uprightReference)
            assertSlant("Reopened Bold Italic", slantedOutput, slantedReference)
            assertArrayEquals(original, fixture.read(input))
        }
    }

    @Test fun thaiWeightsShapeCombiningMarksAndSurviveNamedAndPortableOpen() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val references = ZipFile(target.applicationInfo.sourceDir).use { apk ->
            expectResource(apk, "NotoThai-Regular.ttf", 37780,
                "61cf814eec46b294d6ea4401ac295d0cecd5207bd2331dcc5a15e7301d30ee44", ThaiDirectory)
            expectResource(apk, "NotoThai-Bold.ttf", 37824,
                "2ac6c6e8a478e23b15f76e4894af1fa2210f8f350e4e6e54aad530bec03efbfb", ThaiDirectory)
            expectResource(apk, "OFL.txt", 4380,
                "2e98fd23a52d253db8612cd5942c8f2ff4111b21d2367050fdca91d8ccc374a0", ThaiDirectory)
            referenceThaiFace(apk, "NotoThai-Regular.ttf", FontStyle.FONT_WEIGHT_NORMAL) to
                referenceThaiFace(apk, "NotoThai-Bold.ttf", FontStyle.FONT_WEIGHT_BOLD)
        }
        val originalBytes = source()
        val untouched = byteArrayOf(14, 54, 26, 78)
        val name = "Bundled Thai"
        var retained: Uri? = null
        try {
            RegularDngWorkspace(target).use { sending ->
                val input = sending.png("thai-original", originalBytes)
                val normalOutput = sending.png("thai-normal", untouched)
                val boldOutput = sending.png("thai-bold", untouched)
                val namedOutput = sending.png("thai-named", untouched)
                val archive = sending.photoPackage("thai")
                lateinit var normal: NativeRegularState
                lateinit var bold: NativeRegularState
                lateinit var named: NativeRegularState
                sending.withEditor(compose) { editor ->
                    editor.openOrdinary(input)
                    val owner = editor.awaitRegular { it.uri == input }
                    compose.onNodeWithTag("photo-tools").performScrollToNode(hasText("Text", substring = false))
                    tap("Text")
                    tap("+ Add text")
                    val caption = hasSetTextAction() and hasAnyAncestor(isDialog())
                    compose.onNode(caption).performTextInput(ThaiCaption)
                    compose.onNodeWithText("Apply", substring = false).assertIsEnabled().performClick()
                    editor.awaitRegular { it.ownerId == owner.ownerId &&
                        it.document.creative.text.singleOrNull()?.content == ThaiCaption }

                    compose.onNodeWithTag("regular-text-controls").performScrollToIndex(0)
                    tap("Font")
                    compose.onNodeWithTag("regular-text-fonts").performScrollToIndex(TextFont.entries.indexOf(Thai))
                    tap(Thai.label)
                    normal = editor.awaitRegular { it.ownerId == owner.ownerId &&
                        it.document.creative.text.singleOrNull()?.font == Thai }
                    val normalLayer = normal.document.creative.text.single()
                    assertEquals(ThaiCaption, normalLayer.content)
                    assertFalse(normalLayer.bold)
                    exportThaiPng(editor, sending, normalOutput, untouched)

                    compose.onNodeWithTag("regular-text-controls").performScrollToIndex(2)
                    tap("Style")
                    tap("Bold")
                    bold = editor.awaitRegular { it.ownerId == owner.ownerId &&
                        it.document.creative.text.singleOrNull()?.bold == true }
                    assertEquals(normal.document.copy(creative = normal.document.creative.copy(
                        text = listOf(normalLayer.copy(bold = true))
                    )), bold.document)
                    assertEquals(normal.document, bold.history.undo.last())
                    exportThaiPng(editor, sending, boldOutput, untouched)
                    editor.sendPhotoPackage(archive)
                    editor.waitText("Photo package saved")

                    editor.saveProject(name)
                    val saved = requireNotNull(ProjectStore.loadNamed(sending.storage, name))
                    assertEquals(bold.document, saved.content.document)
                    named = editor.awaitRegular { it.ownerId == owner.ownerId && it.savedRef == saved.project &&
                        it.document == bold.document && it.clean == bold.document }
                }
                val archiveBytes = sending.read(archive)
                assertTrue(archiveBytes.size > originalBytes.size)
                sending.withEditor(compose) { editor ->
                    val cold = editor.awaitRegular { it.ownerId == named.ownerId && it.savedRef == named.savedRef &&
                        it.uri == input && it.document == named.document }
                    editor.openProject(name)
                    val opened = editor.awaitRegular { it.ownerId != cold.ownerId && it.savedRef == cold.savedRef &&
                        it.uri == input && it.document == cold.document }
                    assertEquals(bold.document.creative.text.single(), opened.document.creative.text.single())
                    exportThaiPng(editor, sending, namedOutput, untouched)
                }

                val regularPixels = pixels(sending.read(normalOutput))
                val boldPixels = pixels(sending.read(boldOutput))
                assertThaiShaping(normal.document.creative.text.single(), references.first, regularPixels)
                assertThaiShaping(bold.document.creative.text.single(), references.second, boldPixels)
                assertTrue(regularPixels.indices.count { regularPixels[it] != boldPixels[it] } > 50)
                assertArrayEquals(boldPixels, pixels(sending.read(namedOutput)))

                RegularDngWorkspace(target).use { receiving ->
                    val priorBytes = RegularDngTestBytes.regularPng()
                    val prior = receiving.png("thai-protected", priorBytes)
                    val afterOpen = receiving.png("thai-imported", untouched)
                    val priorDocument = EditDocument(grade = Grade(exposure = .35f))
                    val priorName = "Protected photo"
                    assertTrue(ProjectStore.save(receiving.storage, priorName, prior, priorDocument))
                    val unavailable = AtomicBoolean(true)
                    val checked = CopyOnWriteArrayList<Triple<TextFont, Boolean, Boolean>>()
                    receiving.withEditor(compose, verifyPhotoPackageFont = { font, isBold, isItalic ->
                        checked += Triple(font, isBold, isItalic)
                        if (font == Thai && unavailable.get()) throw IOException("Fixture Thai font unavailable")
                        RegularBundledTypeface.verify(font, isBold, isItalic)
                    }) { editor ->
                        editor.openProject(priorName)
                        val current = editor.awaitRegular { it.uri == prior && it.document == priorDocument }
                        editor.openPhotoPackage(archive)
                        editor.waitText("Noto Sans Thai 2.002 could not be verified", substring = true)
                        editor.waitText("Your current edits are unchanged.", substring = true)
                        assertEquals(listOf(Triple(Thai, true, false)), checked.toList())
                        assertEquals(current, editor.awaitRegular { it.uri == prior })
                        assertArrayEquals(priorBytes, receiving.read(prior))
                        assertArrayEquals(archiveBytes, sending.read(archive))

                        checked.clear()
                        unavailable.set(false)
                        editor.openPhotoPackage(archive)
                        editor.waitText("Photo package opened")
                        val imported = editor.awaitRegular { it.uri.authority == target.packageName + ".nativework" }
                        retained = imported.uri
                        assertNotEquals(current.ownerId, imported.ownerId)
                        assertNull(imported.savedRef)
                        assertEquals(bold.document, imported.document)
                        assertEquals(bold.reset, imported.reset)
                        assertEquals(bold.history, imported.history)
                        assertEquals(listOf(Triple(Thai, true, false), Triple(Thai, false, false)), checked.toList())
                        assertArrayEquals(originalBytes, receiving.read(imported.uri))
                        exportThaiPng(editor, receiving, afterOpen, untouched)
                    }
                    assertArrayEquals(boldPixels, pixels(receiving.read(afterOpen)))
                    assertArrayEquals(priorBytes, receiving.read(prior))
                    assertEquals(priorDocument, ProjectStore.loadNamed(receiving.storage, priorName)?.content?.document)
                    assertArrayEquals(originalBytes, sending.read(input))
                    assertArrayEquals(archiveBytes, sending.read(archive))
                }
            }
        } finally {
            retained?.let { uri ->
                val path = uri.pathSegments
                check(uri.authority == target.packageName + ".nativework" && path.size == 3 &&
                    path.first() == "regular-package-sources" && path.last() == "original.photo")
                val folder = File(target.filesDir, "regular-package-sources-v1/" + UUID.fromString(path[1]))
                assertEquals(setOf("original.photo", "original.sha256"), requireNotNull(folder.list()).toSet())
                assertTrue(File(folder, "original.photo").delete())
                assertTrue(File(folder, "original.sha256").delete())
                assertTrue(folder.delete())
            }
        }
    }

    private fun exportThaiPng(
        editor: RegularDngEditor, workspace: RegularDngWorkspace, output: Uri, untouched: ByteArray
    ) {
        editor.sendOrdinaryPng(output) { assertArrayEquals(untouched, workspace.read(output)) }
        editor.waitText("Saved 360 × 320", substring = true)
        val terminalChunk = byteArrayOf(0, 0, 0, 0, 0x49, 0x45, 0x4e, 0x44, -82, 0x42, 0x60, -126)
        compose.waitUntil(15_000L) {
            val bytes = workspace.read(output)
            bytes.size > terminalChunk.size &&
                bytes.copyOfRange(bytes.size - terminalChunk.size, bytes.size).contentEquals(terminalChunk)
        }
    }

    private fun referenceThaiFace(apk: ZipFile, filename: String, weight: Int): Typeface {
        val entry = requireNotNull(apk.getEntry("gz_fonts/" + ThaiDirectory + "/" + filename))
        val bytes = apk.getInputStream(entry).use { it.readBytes() }
        val buffer = ByteBuffer.allocateDirect(bytes.size)
        buffer.put(bytes)
        buffer.flip()
        val family = FontFamily.Builder(Font.Builder(buffer).build()).build()
        return Typeface.CustomFallbackBuilder(family)
            .setStyle(FontStyle(weight, FontStyle.FONT_SLANT_UPRIGHT))
            .setSystemFallback("sans-serif")
            .build()
    }

    private fun assertThaiShaping(layer: TextOverlay, face: Typeface, exported: IntArray) {
        val width = 360
        val height = 320
        assertEquals(ThaiCaption, layer.content)
        assertEquals(TextAlignment.CENTER, layer.align)
        assertEquals(0f, layer.rotation, 0f)
        assertEquals(0f, layer.letterSpacing, 0f)
        assertNull(layer.arc)
        assertNull(layer.paragraph)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = face
            textSize = layer.size * height
            color = Color.WHITE
        }
        val baseline = layer.y * height - (paint.ascent() + paint.descent()) * .5f
        fun mask(pixels: IntArray) = BooleanArray(pixels.size) { Color.red(pixels[it]) > 120 }
        fun shaped(text: String): BooleanArray {
            val image = newBitmap()
            try {
                val advance = paint.getRunAdvance(text, 0, text.length, 0, text.length, false, text.length)
                assertTrue(advance < width * layer.width * .94f)
                assertTrue(paint.textSize * 1.21f < height * layer.height)
                Canvas(image).drawTextRun(text, 0, text.length, 0, text.length,
                    layer.x * width - advance * .5f, baseline, false, paint)
                return mask(bitmapPixels(image))
            } finally {
                image.recycle()
            }
        }
        fun near(ink: BooleanArray, index: Int): Boolean {
            val x = index % width
            val y = index / width
            for (row in maxOf(0, y - 1)..minOf(height - 1, y + 1)) {
                for (column in maxOf(0, x - 1)..minOf(width - 1, x + 1)) {
                    if (ink[row * width + column]) return true
                }
            }
            return false
        }
        val actual = mask(exported)
        val expected = shaped(ThaiCaption)
        val baseLetters = shaped(ThaiCaption.filterNot { it in "\u0E34\u0E38\u0E49\u0E4A" })
        val actualInk = actual.indices.filter { actual[it] }
        val expectedInk = expected.indices.filter { expected[it] }
        assertEquals(Base, exported.first())
        assertTrue(actualInk.size > 100 && expectedInk.size > 100)
        assertTrue("Expected the mounted caption to match its exact shaped face.",
            expectedInk.count { near(actual, it) } > .9 * expectedInk.size &&
                actualInk.count { near(expected, it) } > .9 * actualInk.size)
        val markInk = expectedInk.filterNot { near(baseLetters, it) }
        val above = markInk.filter { it / width < baseline - .55f * paint.textSize }
        val below = markInk.filter { it / width > baseline + 1 }
        for (band in listOf(above, below)) {
            assertTrue("Reference must distinguish a combining mark from its base letters.", band.size >= 3)
            assertTrue("Mounted caption must retain the combining mark.", band.count { near(actual, it) } > .8 * band.size)
        }
    }

    private fun verifySelectedFont(
        font: TextFont, text: String, project: String, direction: TextDirection, expectsDifferentPixels: Boolean
    ) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val originalBytes = source()
        val untouched = byteArrayOf(14, 54, 26, 78)
        RegularDngWorkspace(target).use { fixture ->
            val input = fixture.png("font-original", originalBytes)
            val systemOutput = fixture.png("font-system", untouched)
            val bundledOutput = fixture.png("font-bundled", untouched)
            lateinit var saved: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openOrdinary(input)
                val entry = editor.awaitRegular { it.uri == input }
                compose.onNodeWithTag("photo-tools").performScrollToNode(hasText("Text", substring = false))
                tap("Text")
                tap("+ Add text")
                val caption = hasSetTextAction() and hasAnyAncestor(isDialog())
                compose.onNode(caption).performTextInput(text)
                compose.onNodeWithText("Apply", substring = false).assertIsEnabled().performClick()
                editor.awaitRegular { it.ownerId == entry.ownerId && it.document.creative.text.singleOrNull()?.content == text }
                compose.onNodeWithTag("regular-text-controls").performScrollToIndex(13)
                tap("Paragraph")
                val directionLabel = if (direction == TextDirection.RTL) "Right to left" else "Left to right"
                compose.onNodeWithTag("regular-text-paragraph-directions")
                    .performScrollToNode(hasText(directionLabel, substring = false))
                tap(directionLabel)
                val system = editor.awaitRegular { it.ownerId == entry.ownerId &&
                    it.document.creative.text.singleOrNull()?.paragraph == TextParagraph(direction) }
                assertEquals(TextFont.SANS, system.document.creative.text.single().font)
                editor.sendOrdinaryPng(systemOutput) { assertArrayEquals(untouched, fixture.read(systemOutput)) }
                editor.waitText("Saved 360 × 320", substring = true)

                compose.onNodeWithTag("regular-text-controls").performScrollToIndex(0)
                tap("Font")
                compose.onNodeWithTag("regular-text-fonts").performScrollToIndex(TextFont.entries.indexOf(font))
                tap(font.label)
                val chosen = editor.awaitRegular { it.ownerId == entry.ownerId &&
                    it.document.creative.text.singleOrNull()?.font == font }
                assertEquals(system.document.copy(creative = system.document.creative.copy(
                    text = listOf(system.document.creative.text.single().copy(font = font))
                )), chosen.document)
                assertEquals(system.history.undo.size + 1, chosen.history.undo.size)
                assertEquals(system.document, chosen.history.undo.last())
                editor.undo()
                editor.awaitRegular { it.ownerId == entry.ownerId && it.document == system.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == entry.ownerId && it.document == chosen.document }
                editor.saveProject(project)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
                assertEquals(project, named.project.name)
                assertEquals(chosen.document, named.content.document)
                saved = editor.awaitRegular { it.ownerId == entry.ownerId && it.savedRef == named.project &&
                    it.document == chosen.document && it.clean == chosen.document }
            }
            fixture.withEditor(compose) { editor ->
                val cold = editor.awaitRegular { it.ownerId == saved.ownerId && it.savedRef == saved.savedRef &&
                    it.uri == input && it.document == saved.document }
                editor.openProject(project)
                val reopened = editor.awaitRegular { it.ownerId != cold.ownerId && it.savedRef == cold.savedRef &&
                    it.uri == input && it.document == cold.document }
                assertEquals(font, reopened.document.creative.text.single().font)
                editor.sendOrdinaryPng(bundledOutput) { assertArrayEquals(untouched, fixture.read(bundledOutput)) }
                editor.waitText("Saved 360 × 320", substring = true)
            }
            val system = pixels(fixture.read(systemOutput))
            val bundled = pixels(fixture.read(bundledOutput))
            assertEquals(Base, system.first())
            assertEquals(Base, bundled.first())
            assertTrue(system.count { it != Base } > 50)
            assertTrue(bundled.count { it != Base } > 50)
            if (expectsDifferentPixels) {
                assertTrue("The bundled Arabic face changes this rendered reference.",
                    system.indices.count { system[it] != bundled[it] } > 50)
            }
            assertArrayEquals(originalBytes, fixture.read(input))
        }
    }

    @Test fun installedApkContainsExactLicensedFontsAndEveryTextLayoutUsesTheFace() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        ZipFile(target.applicationInfo.sourceDir).use { apk ->
            expectResource(apk, "NotoNaskhArabic-Regular.ttf", 291980,
                "c9a039ce48a477243c1eb7d561b13de115cfd651d8a83fa42e2f4d63c2e11b00")
            expectResource(apk, "NotoNaskhArabic-Bold.ttf", 325232,
                "d328b92b6bb762fd61d6438dddb7b00dd0663115afb292a358101808efe117b2")
            expectResource(apk, "OFL.txt", 4382,
                "a7a5a25eb188bf1cd96982030d53e23c33485c69b1044a562254226857ee13af")
            expectResource(apk, "NotoDeva-Regular.ttf", 243520,
                "4e3c66638958c3e2ab5d37f47a8deb89fffeb7be9985c665a519bbc7ba762313", directory = "noto_sans_deva_2_007")
            expectResource(apk, "NotoDeva-Bold.ttf", 250176,
                "6a09c8d797cfc803d32cdc731e809424d74cbaff59f503de34ade421a08e5bc2", directory = "noto_sans_deva_2_007")
            expectResource(apk, "OFL.txt", 4386,
                "a216f6f8d85c7228093e0ee5e258d9d377e6671f68acb4db1930b29583d0f331", directory = "noto_sans_deva_2_007")
        }

        val basic = TextOverlay(content = "العربية مرحبا", width = .82f, height = .48f, size = .14f)
        val variants = listOf(basic, basic.copy(paragraph = TextParagraph(TextDirection.RTL)),
            basic.copy(arc = TextArc(85f, -.12f)))
        for (layer in variants) {
            val modern = render(layer)
            val bundled = render(layer.copy(font = Bundled))
            assertTrue(bundled.count { it != Base } > 100)
            assertTrue(modern.indices.count { modern[it] != bundled[it] } > 100)
        }
        val normal = render(basic.copy(font = Bundled))
        val bold = render(basic.copy(font = Bundled, bold = true))
        assertTrue(normal.indices.count { normal[it] != bold[it] } > 100)
        val glyphs = Paint().apply {
            typeface = RegularBundledTypeface.get(Bundled, isBold = false, isItalic = false)
        }
        assertTrue(glyphs.hasGlyph("é"))
        assertTrue(glyphs.hasGlyph("日"))
        val fallback = render(basic.copy(font = Bundled, content = "日本語",
            paragraph = TextParagraph(TextDirection.LTR)))
        assertTrue(fallback.count { it != Base } > 100)

        val indic = basic.copy(font = Devanagari, content = "ईँ क्षि त्र ज्ञ",
            paragraph = TextParagraph(TextDirection.LTR))
        val indicRegular = render(indic)
        val indicBold = render(indic.copy(bold = true))
        assertTrue(indicRegular.count { it != Base } > 100)
        assertTrue(indicBold.count { it != Base } > 100)
        assertTrue(indicRegular.indices.count { indicRegular[it] != indicBold[it] } > 100)
    }

    private fun tap(label: String) = compose.onNodeWithText(label, substring = false)
        .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }

    private fun expectResource(
        apk: ZipFile, name: String, length: Int, digest: String, directory: String = "noto_naskh_arabic_2_021"
    ) {
        val entry = requireNotNull(apk.getEntry("gz_fonts/" + directory + "/" + name))
        assertEquals(length.toLong(), entry.size)
        val hash = MessageDigest.getInstance("SHA-256")
        apk.getInputStream(entry).use { stream ->
            val buffer = ByteArray(8192)
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                hash.update(buffer, 0, read)
            }
        }
        assertEquals(digest, hash.digest().joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') })
    }

    private fun source(): ByteArray = newBitmap().let { bitmap ->
        try {
            ByteArrayOutputStream().use { bytes ->
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
                bytes.toByteArray()
            }
        } finally { bitmap.recycle() }
    }

    private fun pixels(bytes: ByteArray): IntArray {
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        return try {
            assertEquals(360, bitmap.width)
            assertEquals(320, bitmap.height)
            bitmapPixels(bitmap)
        } finally { bitmap.recycle() }
    }

    private fun render(text: TextOverlay): IntArray {
        val bitmap = newBitmap()
        return try {
            CreativeRaster.drawInto(bitmap, CreativeDocument(text = listOf(text)))
            bitmapPixels(bitmap)
        } finally { bitmap.recycle() }
    }

    private fun newBitmap() = Bitmap.createBitmap(360, 320, Bitmap.Config.ARGB_8888)
        .apply { eraseColor(Base) }

    private fun bitmapPixels(bitmap: Bitmap): IntArray =
        IntArray(bitmap.width * bitmap.height).also {
            bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        }

    private companion object {
        val Base = Color.rgb(22, 39, 66)
        val Bundled = TextFont.NOTO_NASKH_ARABIC_2_021
        val Devanagari = TextFont.NOTO_SANS_DEVANAGARI_2_007
        val Thai = TextFont.NOTO_SANS_THAI_2_002
        const val ThaiDirectory = "noto_sans_thai_2_002"
        const val ThaiCaption = "กิ๊บ กุ้ง น้ำ"
        const val CAPTION = "سلام العربية ٤٢\nCafé 日本語"
        const val PROJECT = "Bundled Arabic font"
    }
}
