package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.AnnotatedString
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditDocumentCodec
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.TextAlignment
import com.greenezone.gzphotoeditor.editor.TextBackdrop
import com.greenezone.gzphotoeditor.editor.TextDirection
import com.greenezone.gzphotoeditor.editor.TextFont
import com.greenezone.gzphotoeditor.editor.TextOverlay
import com.greenezone.gzphotoeditor.editor.TextParagraph
import com.greenezone.gzphotoeditor.editor.TextVerticalAlignment
import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularTextParagraphRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun realTextParagraphStaysEditableThroughUndoAndNamedColdReopen() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val original = ByteArrayOutputStream().also { bytes ->
            val bitmap = Bitmap.createBitmap(360, 320, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.rgb(22, 39, 66))
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            } finally { bitmap.recycle() }
        }.toByteArray()
        val paragraph = TextParagraph(TextDirection.RTL, 1.75f)

        RegularDngWorkspace(target).use { fixture ->
            val input = fixture.png("editable-paragraph", original)
            lateinit var savedState: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openOrdinary(input)
                val entry = editor.awaitRegular { it.uri == input }
                selectText()
                tap("+ Add text")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(CAPTION)
                tap("Apply")
                val plain = editor.awaitRegular { it.ownerId == entry.ownerId &&
                    it.document.creative.text.singleOrNull()?.content == CAPTION }
                assertNull(plain.document.creative.text.single().paragraph)

                selectParagraph()
                compose.onNodeWithTag("regular-text-paragraph-directions")
                    .performScrollToNode(hasText("Right to left", substring = false))
                tap("Right to left")
                val rtl = editor.awaitRegular { it.ownerId == entry.ownerId &&
                    it.document.creative.text.singleOrNull()?.paragraph == TextParagraph(TextDirection.RTL) }
                assertEquals(plain.document, rtl.history.undo.last())
                compose.onNodeWithContentDescription("Adjust Line spacing", substring = false)
                    .assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(1.75f)) }
                val spaced = editor.awaitRegular { it.ownerId == entry.ownerId &&
                    it.document.creative.text.singleOrNull()?.paragraph == paragraph }
                assertEquals(rtl.document, spaced.history.undo.last())

                compose.onNodeWithTag("regular-text-controls").performScrollToIndex(2)
                tap("Style")
                tap("Start")
                val styled = editor.awaitRegular { it.ownerId == entry.ownerId &&
                    it.document.creative.text.singleOrNull()?.align == TextAlignment.LEFT }
                editor.undo()
                editor.awaitRegular { it.ownerId == entry.ownerId && it.document == spaced.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == entry.ownerId && it.document == styled.document }
                editor.saveProject(PROJECT)
                val project = requireNotNull(ProjectStore.loadNamed(fixture.storage, PROJECT))
                assertEquals(PROJECT, project.project.name)
                assertEquals(styled.document, project.content.document)
                savedState = editor.awaitRegular {
                    it.ownerId == entry.ownerId && it.uri == input && it.savedRef == project.project &&
                        it.document == styled.document && it.clean == styled.document
                }
            }
            fixture.withEditor(compose) { editor ->
                val restored = editor.awaitRegular {
                    it.ownerId == savedState.ownerId && it.uri == input && it.savedRef == savedState.savedRef &&
                        it.document == savedState.document && it.clean == savedState.clean
                }
                editor.openProject(PROJECT)
                val reopened = editor.awaitRegular {
                    it.ownerId != restored.ownerId && it.uri == input && it.savedRef == savedState.savedRef &&
                        it.document == savedState.document && it.clean == savedState.clean
                }
                val text = reopened.document.creative.text.single()
                assertEquals(CAPTION, text.content)
                assertEquals(TextAlignment.LEFT, text.align)
                selectText()
                selectParagraph()
                tap("Basic layout")
                val basic = editor.awaitRegular { it.ownerId == reopened.ownerId &&
                    it.document.creative.text.singleOrNull()?.paragraph == null }
                assertEquals(text.copy(paragraph = null), basic.document.creative.text.single())
                assertEquals(reopened.document, basic.history.undo.last())
            }
            assertArrayEquals(original, fixture.read(input))
        }
    }

    @Test fun captionLimitKeepsCompleteUnicodeThroughHistoryAndNamedReopen() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val original = ByteArrayOutputStream().also { bytes ->
            val bitmap = Bitmap.createBitmap(640, 960, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.rgb(22, 39, 66))
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            } finally { bitmap.recycle() }
        }.toByteArray()
        val joinedEmoji = "👩‍🚀"
        val combiningLetter = "e\u0301"
        val narrowLine = "I" + " ".repeat(10) + "\n"
        val firstLines = narrowLine.repeat(35)
        val suffix = "\nWWWWWWWW\n$CAPTION $joinedEmoji $combiningLetter"
        val lastNarrowLine = "I" + " ".repeat(500 - firstLines.length - 1 - suffix.length)
        val accepted = firstLines + lastNarrowLine + suffix
        val rejected = listOf(
            "A".repeat(499) + "😀",
            "A".repeat(497) + joinedEmoji,
            "A".repeat(499) + combiningLetter
        )
        val name = "Unicode at the caption limit"
        val rejection = "That edit exceeds the text limit. Your previous text is still in the field."

        RegularDngWorkspace(target).use { fixture ->
            val input = fixture.png("caption-limit", original)
            val sentinel = byteArrayOf(12, 35, 48, 91)
            val destination = fixture.png("caption-limit-output", sentinel)
            lateinit var savedState: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openOrdinary(input)
                val entry = editor.awaitRegular { it.uri == input }
                selectText()
                tap("+ Add text")
                val field = compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
                fun replaceText(text: String) {
                    field.performSemanticsAction(SemanticsActions.SetText) { set -> assertTrue(set(AnnotatedString(text))) }
                }
                fun draftText() = field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text
                replaceText(CAPTION)
                rejected.forEach { candidate ->
                    replaceText(candidate)
                    compose.onNodeWithText(rejection, substring = false).assertIsDisplayed()
                    assertEquals(CAPTION, draftText())
                }
                replaceText(accepted)
                compose.onNodeWithText(rejection, substring = false).assertDoesNotExist()
                assertEquals(500, draftText().length)
                assertEquals(accepted, draftText())
                tap("Apply")
                val edited = editor.awaitRegular { it.ownerId == entry.ownerId &&
                    it.document.creative.text.singleOrNull()?.content == accepted }
                assertNull(edited.document.creative.text.single().paragraph)
                editor.undo()
                editor.awaitRegular { it.ownerId == entry.ownerId && it.document == entry.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == entry.ownerId && it.document == edited.document }
                editor.saveProject(name)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                assertEquals(name, named.project.name)
                assertEquals(input, named.content.image)
                assertEquals(edited.document, named.content.document)
                savedState = editor.awaitRegular { it.ownerId == entry.ownerId && it.savedRef == named.project &&
                    it.document == edited.document && it.clean == edited.document }
            }
            fixture.withEditor(compose) { editor ->
                editor.openProject(name)
                val reopened = editor.awaitRegular { it.ownerId != savedState.ownerId && it.uri == input &&
                    it.savedRef == savedState.savedRef && it.document == savedState.document }
                assertEquals(accepted, reopened.document.creative.text.single().content)
                editor.sendOrdinaryPng(destination) { assertArrayEquals(sentinel, fixture.read(destination)) }
                editor.waitText("Saved 640 × 960", substring = true)
            }
            val bytes = fixture.read(destination)
            val image = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            try {
                assertEquals(640, image.width)
                assertEquals(960, image.height)
                // The first 36 lines are narrow. Only the later lines extend into this region.
                val x = image.width / 2 + 8
                val y = image.height / 2
                val regionWidth = image.width - x
                val regionHeight = image.height - y
                val tail = IntArray(regionWidth * regionHeight)
                image.getPixels(tail, 0, regionWidth, x, y, regionWidth, regionHeight)
                assertTrue("The PNG must show ink from beyond the first 36 caption lines.",
                    tail.any { Color.red(it) > 170 })
            } finally {
                image.recycle()
            }
            assertArrayEquals(original, fixture.read(input))
        }
    }

    @Test fun thirtyTwoCaptionObjectsKeepBothAuthoringLimitsAndAllNamedPngSamples() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val base = Color.rgb(20, 32, 55)
        val original = ByteArrayOutputStream().also { encoded ->
            val bitmap = Bitmap.createBitmap(640, 400, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(base)
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, encoded))
            } finally {
                bitmap.recycle()
            }
        }.toByteArray()
        fun column(index: Int) = 64 + 96 * (index % 6)
        fun row(index: Int) = 52 + 56 * (index / 6)
        fun backing(index: Int) = Color.rgb(50 + 5 * index, 65 + index, 160 - index)
        val grid = List(30) { index ->
            TextOverlay(content = "C${index + 1}", x = column(index) / 640f, y = row(index) / 400f,
                width = .08f, height = .055f, size = .025f, backdrop = TextBackdrop(backing(index), 1f))
        }
        val lastColor = Color.rgb(230, 54, 37)
        val last = TextOverlay(content = "Last", x = .70f, y = .795f, width = .08f, height = .055f,
            size = .025f, backdrop = TextBackdrop(lastColor, 1f))
        val before = EditDocument(creative = CreativeDocument(text = grid + last))
        val duplicate = last.copy(x = last.x + .06f, y = last.y + .06f)
        val expected = before.copy(creative = before.creative.copy(text = before.creative.text + duplicate))
        val name = "Thirty two captions"
        val sentinel = byteArrayOf(91, 4, 28)
        RegularDngWorkspace(context).use { fixture ->
            val input = fixture.png("caption-capacity-source", original)
            val output = fixture.png("caption-capacity-export", sentinel)
            assertTrue(ProjectStore.save(fixture.storage, name, input, before))
            fun captionControl(label: String): SemanticsNodeInteraction {
                val title = hasText(label, substring = false)
                compose.onNodeWithTag("regular-text-layers").performScrollToNode(title)
                return compose.onNodeWithText(label, substring = false).assertIsDisplayed()
            }

            fixture.withEditor(compose) { editor ->
                editor.openProject(name)
                val opened = editor.awaitRegular { it.uri == input && it.document == before && it.savedRef != null }
                selectText()
                val limitGuidance = compose.onNodeWithText(
                    "Limit of 32 captions reached. Delete one to add another.", substring = false
                )
                limitGuidance.assertDoesNotExist()
                captionControl("Text 31").assertIsEnabled().performTouchInput { click(center) }
                captionControl("Text 31").assertIsSelected()
                val selected = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document == before && it.viewport?.selectedObjectIndex == 30
                }
                captionControl("Duplicate").assertIsEnabled().performTouchInput { click(center) }
                val capped = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document == expected && it.viewport?.selectedObjectIndex == 31
                }
                assertEquals(32, capped.document.creative.text.size)
                assertEquals(selected.history.undo + before, capped.history.undo)
                assertTrue(capped.history.redo.isEmpty())
                captionControl("Text 32").assertIsSelected()
                captionControl("+ Add text").assertIsNotEnabled()
                captionControl("Duplicate").assertIsNotEnabled()
                captionControl("Delete").assertIsEnabled()
                limitGuidance.assertIsDisplayed()
                assertEquals(capped, editor.awaitRegular { it.ownerId == opened.ownerId })

                editor.openMountedPhotoOption("Save project")
                editor.waitText("Project saved on your phone")
                val saved = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                assertEquals(expected, saved.content.document)
                editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == saved.project && it.clean == expected }
            }
            fixture.withEditor(compose) { editor ->
                val cold = editor.awaitRegular { it.uri == input && it.document == expected && it.savedRef != null }
                editor.openProject(name, restoredPhoto = true)
                editor.awaitRegular {
                    it.ownerId != cold.ownerId && it.savedRef == cold.savedRef && it.uri == input && it.document == expected
                }
                editor.sendOrdinaryPng(output) { assertArrayEquals(sentinel, fixture.read(output)) }
                editor.waitText("Saved 640 × 400", substring = true)
            }
            val bytes = fixture.read(output)
            val image = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            try {
                assertEquals(640, image.width)
                assertEquals(400, image.height)
                // Each sample is inside its backing and left of the centered glyphs.
                repeat(30) { index ->
                    assertEquals("Caption ${index + 1}", backing(index),
                        image.getPixel(column(index) - 18, row(index)))
                }
                assertEquals(lastColor, image.getPixel(430, 318))
                assertEquals(lastColor, image.getPixel(468, 342))
                assertEquals(base, image.getPixel(16, 16))
            } finally {
                image.recycle()
            }
            assertArrayEquals(original, fixture.read(input))
        }
    }

    @Test fun basicCaptionKeepsInteriorIndentAndSoftWrapThroughNamedPngExport() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val width = 640
        val height = 480
        val background = Color.rgb(20, 32, 55)
        val original = ByteArrayOutputStream().also { bytes ->
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(background)
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            } finally { bitmap.recycle() }
        }.toByteArray()

        val size = .06f
        val measure = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(TextFont.MONO.family, Typeface.NORMAL)
            textSize = size * height
        }
        val nearEdge = "MMMMMMMMM"
        val spaceAdvance = measure.measureText(" ")
        val wrapWidth = measure.measureText(nearEdge) + spaceAdvance * .25f
        assertTrue(spaceAdvance >= 4f && measure.measureText(" $nearEdge") > wrapWidth)
        assertTrue(measure.measureText("  Ñandú") < wrapWidth)
        assertTrue(measure.measureText("$nearEdge end") > wrapWidth)
        val baseline = "TOP\nÑandú\n\n$nearEdge\nend"
        val indented = "TOP\n  Ñandú\n   \n    $nearEdge end"
        val caption = TextOverlay(content = baseline, x = .29f, width = wrapWidth / .94f / width,
            height = .65f, size = size, font = TextFont.MONO, align = TextAlignment.LEFT)
        val peer = TextOverlay(content = "Peer", x = .77f, y = .74f, width = .26f, height = .20f,
            color = Color.YELLOW)
        val entry = EditDocument(creative = CreativeDocument(text = listOf(caption, peer)))
        val expected = entry.copy(creative = entry.creative.copy(text = listOf(caption.copy(content = indented), peer)))
        val name = "Basic caption indentation"
        val sentinel = byteArrayOf(27, 5, 19)
        RegularDngWorkspace(target).use { fixture ->
            val source = fixture.png("basic-caption-original", original)
            val controlOutput = fixture.png("basic-caption-control", sentinel)
            val reopenedOutput = fixture.png("basic-caption-reopened", sentinel)
            assertTrue(ProjectStore.save(fixture.storage, name, source, entry))
            lateinit var saved: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openProject(name)
                val opened = editor.awaitRegular { it.uri == source && it.savedRef != null && it.document == entry }
                selectText()
                editor.sendOrdinaryPng(controlOutput) { assertArrayEquals(sentinel, fixture.read(controlOutput)) }
                editor.waitText("Saved 640 × 480", substring = true)
                val layers = compose.onNodeWithTag("regular-text-layers")
                layers.performScrollToNode(hasText("Text 1", substring = false))
                val selected = compose.onNodeWithText("Text 1", substring = false)
                selected.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                selected.assertIsSelected()
                layers.performScrollToNode(hasText("Edit words", substring = false))
                tap("Edit words")
                val field = compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
                field.performSemanticsAction(SemanticsActions.SetText) { set ->
                    assertTrue(set(AnnotatedString(indented)))
                }
                assertEquals(indented, field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                tap("Apply")
                val edited = editor.awaitRegular { it.ownerId == opened.ownerId && it.document == expected }
                assertEquals(opened.history.undo + entry, edited.history.undo)
                editor.undo()
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document == entry }
                editor.redo()
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document == expected && it.history == edited.history }
                editor.openMountedPhotoOption("Save project")
                editor.waitText("Project saved on your phone")
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                assertEquals(source, named.content.image)
                assertEquals(expected, named.content.document)
                saved = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == named.project &&
                    it.document == expected && it.clean == expected }
            }

            fixture.withEditor(compose) { editor ->
                editor.awaitRegular { it.ownerId == saved.ownerId && it.uri == source &&
                    it.savedRef == saved.savedRef && it.document == expected }
                val canvas = compose.onNodeWithContentDescription("Photo editing canvas. Tap to hide or show tools.")
                compose.waitUntil(15_000) { canvas.isDisplayed() }
                editor.openProject(name, restoredPhoto = true)
                val reopened = editor.awaitRegular { it.ownerId != saved.ownerId && it.uri == source &&
                    it.savedRef == saved.savedRef && it.document == expected }
                assertEquals(listOf(indented, peer.content), reopened.document.creative.text.map { it.content })
                val options = compose.onNode(hasTestTag("workspace-options") and isEnabled())
                compose.waitUntil(15_000) { options.isDisplayed() }
                editor.sendOrdinaryPng(reopenedOutput) { assertArrayEquals(sentinel, fixture.read(reopenedOutput)) }
                editor.waitText("Saved 640 × 480", substring = true)
            }

            fun decode(uri: Uri): Bitmap {
                val bytes = fixture.read(uri)
                return requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            }
            val control = decode(controlOutput)
            val reopened = decode(reopenedOutput)
            try {
                assertEquals(width to height, control.width to control.height)
                assertEquals(width to height, reopened.width to reopened.height)
                // Only the second line moves. The whitespace-only third line consumes
                // one row and the near-full-width word and its soft continuation keep
                // their positions from the independently authored control.
                val bounds = Rect()
                val glyphs = "Ñandú"
                measure.getTextBounds(glyphs, 0, glyphs.length, bounds)
                val secondBaseline = height / 2f - 1.21f * measure.textSize -
                    (measure.ascent() + measure.descent()) / 2f
                val firstRow = (secondBaseline + bounds.top).toInt() - 2
                val lastRow = (secondBaseline + bounds.bottom).toInt() + 2
                val secondLine = firstRow..lastRow
                fun inkSpan(bitmap: Bitmap): IntRange {
                    val pixels = IntArray(width * secondLine.count())
                    bitmap.getPixels(pixels, 0, width, 0, secondLine.first, width, secondLine.count())
                    val ink = pixels.indices.filter { Color.red(pixels[it]) >= 200 }.map { it % width }
                    assertTrue("Expected visible second-line text", ink.size >= 30)
                    return ink.min()..ink.max()
                }
                val first = inkSpan(control)
                val shifted = inkSpan(reopened)
                val expectedShift = measure.measureText("  ")
                assertEquals(expectedShift, (shifted.first - first.first).toFloat(), 2f)
                assertEquals(expectedShift, (shifted.last - first.last).toFloat(), 2f)
                val before = IntArray(width)
                val after = IntArray(width)
                var firstLineVisible = false
                var wrappedLineVisible = false
                var peerVisible = false
                for (y in 0 until height) {
                    if (y in secondLine) continue
                    control.getPixels(before, 0, width, 0, y, width, 1)
                    reopened.getPixels(after, 0, width, 0, y, width, 1)
                    if (y < secondLine.first && before.any { Color.red(it) >= 200 }) firstLineVisible = true
                    if (y > secondLine.last && before.any { Color.blue(it) >= 200 }) wrappedLineVisible = true
                    if (before.any { Color.red(it) >= 200 && Color.green(it) >= 200 && Color.blue(it) <= 60 }) {
                        peerVisible = true
                    }
                    assertArrayEquals("Unchanged first line, wrapped text and peer at row $y", before, after)
                }
                assertTrue("Expected unchanged first line, later text and separate yellow caption",
                    firstLineVisible && wrappedLineVisible && peerVisible)
            } finally {
                control.recycle()
                reopened.recycle()
            }
            assertArrayEquals(original, fixture.read(source))
        }
    }

    @Test fun firstLineCaptionIndentSurvivesApplyUndoAndNamedPngExport() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val width = 640
        val height = 480
        val background = Color.rgb(20, 32, 55)
        val original = ByteArrayOutputStream().also { bytes ->
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(background)
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            } finally {
                bitmap.recycle()
            }
        }.toByteArray()
        val words = "Ñandú"
        val authored = "  $words\nSECOND"
        val caption = TextOverlay(content = "Before\nSECOND", x = .32f, y = .37f, width = .46f,
            height = .32f, size = .06f, font = TextFont.MONO, align = TextAlignment.LEFT)
        val peer = TextOverlay(content = "Peer", x = .78f, y = .76f, width = .25f, height = .20f,
            color = Color.YELLOW)
        val entry = EditDocument(creative = CreativeDocument(text = listOf(caption, peer)))
        val expected = entry.copy(creative = entry.creative.copy(text = listOf(caption.copy(content = authored), peer)))
        val name = "First line caption indent"
        val sentinel = byteArrayOf(27, 41, 19)

        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.png("first-line-original", original)
            val beforePng = fixture.png("first-line-before", sentinel)
            val afterPng = fixture.png("first-line-reopened", sentinel)
            assertTrue(ProjectStore.save(fixture.storage, name, source, entry))
            lateinit var saved: NativeRegularState

            fun export(editor: RegularDngEditor, destination: Uri) {
                editor.sendOrdinaryPng(destination) { assertArrayEquals(sentinel, fixture.read(destination)) }
                editor.waitText("Saved $width × $height", substring = true)
            }

            fixture.withEditor(compose) { editor ->
                editor.openProject(name, scrollToCommand = true)
                val prior = editor.awaitRegular { it.uri == source && it.savedRef != null && it.document == entry }
                export(editor, beforePng)
                selectText()
                val layers = compose.onNodeWithTag("regular-text-layers")
                layers.performScrollToNode(hasText("Text 1", substring = false))
                compose.onNodeWithText("Text 1", substring = false).assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                compose.onNodeWithText("Text 1", substring = false).assertIsSelected()
                layers.performScrollToNode(hasText("Edit words", substring = false))
                tap("Edit words")
                val field = compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
                field.performSemanticsAction(SemanticsActions.SetText) { set -> assertTrue(set(AnnotatedString(authored))) }
                assertEquals(authored, field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                tap("Apply")
                val edited = editor.awaitRegular {
                    it.ownerId == prior.ownerId && it.contentRevision > prior.contentRevision &&
                        it.document.creative.text.firstOrNull()?.content != caption.content
                }
                assertEquals(authored, edited.document.creative.text.first().content)
                assertEquals(expected, edited.document)
                assertEquals(prior.history.undo + entry, edited.history.undo)
                assertTrue(edited.history.redo.isEmpty())
                editor.undo()
                editor.awaitRegular { it.ownerId == prior.ownerId && it.document == entry }
                editor.redo()
                editor.awaitRegular { it.ownerId == prior.ownerId && it.document == expected && it.history == edited.history }
                editor.openMountedPhotoOption("Save project")
                editor.waitText("Project saved on your phone")
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                assertEquals(source, named.content.image)
                assertEquals(expected, named.content.document)
                saved = editor.awaitRegular {
                    it.ownerId == prior.ownerId && it.savedRef == named.project && it.document == expected && it.clean == expected
                }
            }

            fixture.withEditor(compose) { editor ->
                editor.awaitRegular { it.ownerId == saved.ownerId && it.savedRef == saved.savedRef && it.document == expected }
                editor.openProject(name, restoredPhoto = true)
                val reopened = editor.awaitRegular {
                    it.ownerId != saved.ownerId && it.savedRef == saved.savedRef && it.uri == source && it.document == expected
                }
                assertEquals(listOf(authored, peer.content), reopened.document.creative.text.map { it.content })
                export(editor, afterPng)
            }

            val measure = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.create(TextFont.MONO.family, Typeface.NORMAL)
                textSize = caption.size * height
            }
            val leading = measure.measureText("  ")
            val rowHeight = 1.21f * measure.textSize
            assertTrue(leading > 8f)
            assertTrue(measure.measureText("  $words") < caption.width * width * .94f)
            assertTrue(measure.measureText("SECOND") < caption.width * width * .94f)
            assertTrue(rowHeight * 2 < caption.height * height)
            val firstBaseline = caption.y * height - rowHeight / 2f - (measure.ascent() + measure.descent()) / 2f
            val glyphBounds = Rect()
            measure.getTextBounds(words, 0, words.length, glyphBounds)
            val unindentedLeft = caption.x * width - caption.width * width / 2f + glyphBounds.left
            val expectedLeft = unindentedLeft + leading
            val oldBounds = Rect()
            measure.getTextBounds("Before", 0, "Before".length, oldBounds)
            val firstRow = (firstBaseline + minOf(glyphBounds.top, oldBounds.top)).toInt() - 2
            val lastRow = (firstBaseline + maxOf(glyphBounds.bottom, oldBounds.bottom)).toInt() + 2

            fun decode(uri: Uri): Bitmap = requireNotNull(
                fixture.read(uri).let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            )
            val before = decode(beforePng)
            val after = decode(afterPng)
            try {
                assertEquals(width to height, before.width to before.height)
                assertEquals(width to height, after.width to after.height)
                val ink = IntArray(width * (lastRow - firstRow + 1))
                after.getPixels(ink, 0, width, 0, firstRow, width, lastRow - firstRow + 1)
                val white = ink.indices.filter { Color.red(ink[it]) >= 200 }.map { it % width }
                assertTrue("The authored first line must have visible ink.", white.size >= 30)
                assertEquals("First-line ink must move by two measured mono spaces.", expectedLeft, white.min().toFloat(), 2f)
                val oldRow = IntArray(width)
                val newRow = IntArray(width)
                var secondLineVisible = false
                var peerVisible = false
                for (y in 0 until height) {
                    if (y in firstRow..lastRow) continue
                    before.getPixels(oldRow, 0, width, 0, y, width, 1)
                    after.getPixels(newRow, 0, width, 0, y, width, 1)
                    if (oldRow.any { Color.red(it) >= 200 && Color.blue(it) >= 200 }) secondLineVisible = true
                    if (oldRow.any { Color.red(it) >= 200 && Color.green(it) >= 200 && Color.blue(it) <= 60 }) {
                        peerVisible = true
                    }
                    assertArrayEquals("Second line and separate caption stay exact at row $y", oldRow, newRow)
                }
                assertTrue("The unchanged second line and sibling must both be visible.", secondLineVisible && peerVisible)
            } finally {
                before.recycle()
                after.recycle()
            }
            assertArrayEquals(original, fixture.read(source))
        }
    }

    @Test fun realJustificationIsEditableAndExportsItsNamedReopenedCaption() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val original = ByteArrayOutputStream().also { bytes ->
            val bitmap = Bitmap.createBitmap(640, 400, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.rgb(22, 39, 66))
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            } finally { bitmap.recycle() }
        }.toByteArray()
        val caption = "BOX  BOX BOX HEAVIER HEAVIER ALIGNED BOX\nA\tC"
        val projectName = "Justified caption fixture"
        RegularDngWorkspace(target).use { fixture ->
            val input = fixture.png("justify-photo", original)
            val sentinel = byteArrayOf(12, 35, 48, 91)
            val naturalOutput = fixture.png("justify-natural", sentinel)
            val justifiedOutput = fixture.png("justify-retained", sentinel)
            lateinit var saved: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openOrdinary(input)
                val owner = editor.awaitRegular { it.uri == input }
                selectText()
                tap("+ Add text")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(caption)
                tap("Apply")
                val typed = editor.awaitRegular { it.ownerId == owner.ownerId &&
                    it.document.creative.text.singleOrNull()?.content == caption }
                assertNull(typed.document.creative.text.single().paragraph)
                tap("Typewriter")
                editor.awaitRegular { it.ownerId == owner.ownerId &&
                    it.document.creative.text.singleOrNull()?.font?.family == "monospace" }
                selectParagraph()
                paragraphChoice("Left to right")
                val natural = editor.awaitRegular { it.ownerId == owner.ownerId &&
                    it.document.creative.text.singleOrNull()?.paragraph == TextParagraph(TextDirection.LTR) }
                paragraphChoice("Natural")
                assertEquals(natural, editor.awaitRegular { it.ownerId == owner.ownerId })
                editor.sendOrdinaryPng(naturalOutput) { assertArrayEquals(sentinel, fixture.read(naturalOutput)) }
                editor.waitText("Saved 640 × 400", substring = true)
                val unmodified = natural.document.creative.text.single()
                val desired = requireNotNull(unmodified.paragraph).copy(justified = true)

                paragraphChoice("Justify")
                val formatted = editor.awaitRegular { it.ownerId == owner.ownerId &&
                    it.document.creative.text.singleOrNull()?.paragraph == desired }
                assertEquals(unmodified.copy(paragraph = desired), formatted.document.creative.text.single())
                assertEquals(natural.document.copy(creative = formatted.document.creative), formatted.document)
                assertEquals(natural.history.undo + natural.document, formatted.history.undo)
                paragraphChoice("Justify")
                assertEquals(formatted, editor.awaitRegular { it.ownerId == owner.ownerId })
                editor.undo()
                editor.awaitRegular { it.ownerId == owner.ownerId && it.document == natural.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == owner.ownerId && it.document == formatted.document }
                editor.saveProject(projectName)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, projectName))
                assertEquals(input, named.content.image)
                assertEquals(formatted.document, named.content.document)
                assertTrue(EditDocumentCodec.encode(named.content.document).lineSequence().contains("version=12"))
                saved = editor.awaitRegular { it.ownerId == owner.ownerId &&
                    it.savedRef == named.project && it.clean == formatted.document }
            }
            fixture.withEditor(compose) { editor ->
                val cold = editor.awaitRegular { it.ownerId == saved.ownerId && it.uri == input &&
                    it.savedRef == saved.savedRef && it.document == saved.document }
                editor.openProject(projectName)
                val reopened = editor.awaitRegular { it.ownerId != cold.ownerId && it.uri == input &&
                    it.savedRef == cold.savedRef && it.document == cold.document && it.clean == cold.clean }
                assertTrue(reopened.document.creative.text.single().paragraph?.justified == true)
                editor.sendOrdinaryPng(justifiedOutput) { assertArrayEquals(sentinel, fixture.read(justifiedOutput)) }
                editor.waitText("Saved 640 × 400", substring = true)
            }
            val naturalBytes = fixture.read(naturalOutput)
            val justifiedBytes = fixture.read(justifiedOutput)
            val natural = requireNotNull(BitmapFactory.decodeByteArray(naturalBytes, 0, naturalBytes.size))
            val justified = requireNotNull(BitmapFactory.decodeByteArray(justifiedBytes, 0, justifiedBytes.size))
            try {
                assertEquals(640, justified.width)
                assertEquals(400, justified.height)
                assertEquals(natural.getPixel(20, 20), justified.getPixel(20, 20))
                val ordinaryInk = firstCaptionInk(natural)
                val fullInk = firstCaptionInk(justified)
                assertTrue("Expected wrapping to expand ink width: $ordinaryInk versus $fullInk",
                    fullInk.last - fullInk.first > ordinaryInk.last - ordinaryInk.first + 5)
            } finally {
                natural.recycle()
                justified.recycle()
            }
            assertArrayEquals(original, fixture.read(input))
        }
    }

    @Test fun verticalAlignmentMovesOnlyTheSelectedRotatedUnicodeCaptionAndSurvivesNamedReopen() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val sourceColor = Color.rgb(20, 37, 56)
        val backdrop = Color.rgb(35, 68, 94)
        val original = ByteArrayOutputStream().also { bytes ->
            val bitmap = Bitmap.createBitmap(640, 400, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(sourceColor)
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            } finally {
                bitmap.recycle()
            }
        }.toByteArray()
        val caption = TextOverlay(content = "مرحبا Café 42\nنص متعدد", x = .42f, y = .5f, width = .35f,
            height = .6f, rotation = 90f, size = .046f, font = TextFont.NOTO_NASKH_ARABIC_2_021,
            paragraph = TextParagraph(TextDirection.RTL, 1.1f), backdrop = TextBackdrop(backdrop, 1f))
        val second = TextOverlay(content = "Other caption", x = .85f, y = .76f, width = .22f, height = .16f,
            color = Color.YELLOW, size = .04f, paragraph = TextParagraph(),
            backdrop = TextBackdrop(Color.rgb(80, 28, 43), 1f))
        val document = EditDocument(creative = CreativeDocument(text = listOf(caption, second)))
        val beforeName = "Centered paragraph proof"
        val afterName = "Bottom aligned paragraph proof"

        RegularDngWorkspace(target).use { fixture ->
            val input = fixture.png("paragraph-alignment-source", original)
            val sentinel = byteArrayOf(11, 43, 37)
            val centeredOutput = fixture.png("paragraph-center", sentinel)
            val topOutput = fixture.png("paragraph-top", sentinel)
            val bottomOutput = fixture.png("paragraph-bottom", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            assertTrue(ProjectStore.save(fixture.storage, beforeName, input, document))
            lateinit var saved: NativeRegularState
            fun export(editor: RegularDngEditor, destination: Uri) {
                editor.sendOrdinaryPng(destination) { assertArrayEquals(sentinel, fixture.read(destination)) }
                editor.waitText("Saved 640 × 400", substring = true)
                compose.waitUntil(15_000) {
                    journal.read(ExportWorkspace.PHOTO) == null && !fixture.read(destination).contentEquals(sentinel)
                }
            }
            fun expectAlignment(alignment: TextVerticalAlignment): EditDocument = document.copy(
                creative = document.creative.copy(text = listOf(
                    caption.copy(paragraph = requireNotNull(caption.paragraph).copy(verticalAlignment = alignment)), second
                ))
            )

            fixture.withEditor(compose) { editor ->
                editor.openProject(beforeName, scrollToCommand = true)
                val before = editor.awaitRegular { it.uri == input && it.document == document && it.savedRef != null }
                selectText()
                selectParagraph()
                val alignments = "regular-text-paragraph-vertical-alignment"
                deckChoice(alignments, "Center").assertIsSelected()
                val staleTop = requireNotNull(deckChoice(alignments, "Top").fetchSemanticsNode()
                    .config[SemanticsActions.OnClick].action)
                val secondCaption = requireNotNull(deckChoice("regular-text-layers", "Text 2").fetchSemanticsNode()
                    .config[SemanticsActions.OnClick].action)
                val firstCaption = requireNotNull(deckChoice("regular-text-layers", "Text 1").fetchSemanticsNode()
                    .config[SemanticsActions.OnClick].action)
                compose.runOnIdle {
                    secondCaption()
                    firstCaption()
                    staleTop()
                }
                deckChoice(alignments, "Center").assertIsSelected()
                assertEquals(before, editor.awaitRegular { it.ownerId == before.ownerId })
                export(editor, centeredOutput)

                deckChoice(alignments, "Top").assertIsEnabled().performTouchInput { click(center) }
                val top = editor.awaitRegular {
                    it.ownerId == before.ownerId && it.document == expectAlignment(TextVerticalAlignment.TOP)
                }
                assertEquals(before.history.undo + before.document, top.history.undo)
                export(editor, topOutput)

                deckChoice(alignments, "Bottom").assertIsEnabled().performTouchInput { click(center) }
                val bottom = editor.awaitRegular {
                    it.ownerId == before.ownerId && it.document == expectAlignment(TextVerticalAlignment.BOTTOM)
                }
                assertEquals(top.history.undo + top.document, bottom.history.undo)
                val staleCenter = requireNotNull(deckChoice(alignments, "Center").fetchSemanticsNode()
                    .config[SemanticsActions.OnClick].action)
                val undo = requireNotNull(compose.onNodeWithContentDescription("Undo", substring = false)
                    .assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                compose.runOnIdle {
                    undo()
                    staleCenter()
                }
                deckChoice(alignments, "Top").assertIsSelected()
                val undone = editor.awaitRegular { it.ownerId == before.ownerId && it.document == top.document }
                assertEquals(bottom.contentRevision + 1L, undone.contentRevision)
                assertEquals(top.history.undo, undone.history.undo)
                assertEquals(listOf(bottom.document), undone.history.redo)
                editor.redo()
                editor.awaitRegular { it.ownerId == before.ownerId && it.document == bottom.document }

                editor.openMountedPhotoOption("Save project as…")
                editor.waitText("Save editable project")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(afterName)
                tap("Save")
                editor.waitText("Project saved on your phone")
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, afterName))
                assertEquals("Bottom aligned paragraph pro", named.project.name)
                assertEquals(input, named.content.image)
                assertEquals(bottom.document, named.content.document)
                assertTrue(EditDocumentCodec.encode(named.content.document).lineSequence().contains("version=23"))
                saved = editor.awaitRegular {
                    it.ownerId == before.ownerId && it.savedRef == named.project && it.clean == bottom.document
                }
            }

            fixture.withEditor(compose) { editor ->
                val cold = editor.awaitRegular { it.ownerId == saved.ownerId && it.uri == input && it.savedRef == saved.savedRef }
                val projectName = requireNotNull(saved.savedRef).name
                val inDialog = hasAnyAncestor(isDialog())
                editor.openMountedPhotoOption("Open project…")
                editor.waitText(projectName)
                compose.onNode(hasText(projectName, substring = false) and inDialog)
                    .performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                editor.waitText("Open project")
                compose.onNode(hasText("Open project", substring = false) and inDialog)
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                val reopened = editor.awaitRegular {
                    it.ownerId != cold.ownerId && it.uri == input && it.savedRef == cold.savedRef &&
                        it.document == saved.document && it.clean == saved.clean
                }
                assertEquals(caption.content, reopened.document.creative.text[0].content)
                assertEquals(second, reopened.document.creative.text[1])
                selectText()
                selectParagraph()
                deckChoice("regular-text-paragraph-vertical-alignment", "Bottom").assertIsSelected()
                export(editor, bottomOutput)
            }

            val images = listOf(centeredOutput, topOutput, bottomOutput).map {
                val bytes = fixture.read(it)
                requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            }
            try {
                val (centered, top, bottom) = images.map(::rotatedCaptionInk)
                // +90° maps the paragraph's local top toward the right of the image.
                assertTrue("Centered ink at $centered", centered.first > 220 && centered.last < 320)
                assertTrue("Top-aligned ink at $top", top.first > 315)
                assertTrue("Bottom-aligned ink at $bottom", bottom.last < 225)
                val baseline = IntArray(144 * 80)
                images.first().getPixels(baseline, 0, 144, 470, 260, 144, 80)
                assertTrue(baseline.any { Color.red(it) >= 230 && Color.green(it) >= 230 && Color.blue(it) <= 30 })
                for (image in images) {
                    assertEquals(640, image.width)
                    assertEquals(400, image.height)
                    assertEquals(backdrop, image.getPixel(270, 100))
                    assertEquals(sourceColor, image.getPixel(120, 200))
                    val peer = IntArray(baseline.size)
                    image.getPixels(peer, 0, 144, 470, 260, 144, 80)
                    assertArrayEquals(baseline, peer)
                }
            } finally {
                images.forEach(Bitmap::recycle)
            }
            assertArrayEquals(original, fixture.read(input))
            assertEquals(document, ProjectStore.loadNamed(fixture.storage, beforeName)?.content?.document)
        }
    }

    private fun rotatedCaptionInk(bitmap: Bitmap): IntRange {
        val pixels = IntArray(270 * 240)
        bitmap.getPixels(pixels, 0, 270, 135, 80, 270, 240)
        val positions = pixels.indices.filter { index ->
            val sample = pixels[index]
            Color.red(sample) >= 235 && Color.green(sample) >= 235 && Color.blue(sample) >= 235
        }.map { 135 + it % 270 }
        assertTrue("Expected visible white ink in the rotated caption.", positions.size >= 20)
        return positions.min()..positions.max()
    }

    private fun deckChoice(tag: String, label: String): SemanticsNodeInteraction {
        val title = hasText(label, substring = false)
        compose.onNodeWithTag(tag, useUnmergedTree = true).performScrollToNode(title)
        return compose.onNode(
            hasClickAction() and hasAnyAncestor(hasTestTag(tag)) and hasAnyDescendant(title),
            useUnmergedTree = true
        ).assertIsDisplayed()
    }

    private fun paragraphChoice(label: String) {
        compose.onNodeWithTag("regular-text-paragraph-directions").performScrollToNode(hasText(label, substring = false))
        compose.onNodeWithText(label, substring = false).assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
    }

    private fun firstCaptionInk(bitmap: Bitmap): IntRange {
        val row = IntArray(bitmap.width)
        var left = bitmap.width
        var right = -1
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, row.size, 0, y, row.size, 1)
            val first = row.indexOfFirst { Color.red(it) > 170 }
            if (first < 0) {
                if (right >= 0) break
            } else {
                left = minOf(left, first)
                right = maxOf(right, row.indexOfLast { Color.red(it) > 170 })
            }
        }
        assertTrue("There must be rendered ink on the first caption line.", right > left)
        return left..right
    }

    private fun selectText() {
        // Named work can be acknowledged on disk before its editor is mounted.
        val tools = compose.onNodeWithTag("photo-tools", useUnmergedTree = true)
        compose.waitUntil(15_000) { tools.isDisplayed() }
        deckChoice("photo-tools", "Text").assertIsEnabled().performClick()
    }

    private fun selectParagraph() {
        compose.onNodeWithTag("regular-text-controls").performScrollToIndex(13)
        tap("Paragraph")
    }

    private fun tap(label: String) =
        compose.onNodeWithText(label, substring = false).assertIsEnabled().performClick()

    private companion object {
        const val CAPTION = "Café 42 مرحبا\nالعربية café 42\n日本語 con acento"
        const val PROJECT = "Multilingual paragraph"
    }
}
