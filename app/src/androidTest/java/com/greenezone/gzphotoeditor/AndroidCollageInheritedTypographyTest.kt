package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.CollageCellMode
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollageLayout
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageQuality
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CollageTemplate
import com.greenezone.gzphotoeditor.editor.CollageTileRecoveryStore
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.TextAlignment
import com.greenezone.gzphotoeditor.editor.TextDirection
import com.greenezone.gzphotoeditor.editor.TextFont
import com.greenezone.gzphotoeditor.editor.TextOverlay
import com.greenezone.gzphotoeditor.editor.TextParagraph
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceSession
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidCollageInheritedTypographyTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun selectedDuplicateSourceTileKeepsEditableParagraphAndSiblingPixels() =
        verifyChildParagraph(mixedScript = false)

    @Test fun mixedDirectionCombiningTextStaysEditableAndRendersInTheSelectedNamedTile() =
        verifyChildParagraph(mixedScript = true)

    @Test fun textCornerResizeToFivePercentAppliesOnlyTheVerifiedSelectedTile() {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "collage-text-corner-").toFile()
        val storage = object : ContextWrapper(activity) {
            override fun getFilesDir() = folder
        }
        val resolver = activity.contentResolver
        val originalBytes = ByteArrayOutputStream().use { output ->
            val bitmap = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.rgb(31, 58, 99))
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                output.toByteArray()
            } finally {
                bitmap.recycle()
            }
        }
        val source = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "gz-collage-text-corner-" + UUID.randomUUID() + ".png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }))
        val mounted = mutableStateOf(true)
        try {
            requireNotNull(resolver.openOutputStream(source, "wt")).use { it.write(originalBytes) }
            assertEquals(1, resolver.update(source, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))

            val proof = ProMaskSourceRef(NamedProjectIdentity.version(originalBytes),
                originalBytes.size.toLong(), ProPixelSize(320, 320))
            val original = CollageDocument(List(2) { CollagePhoto(source.toString(), sourceIdentity = proof) },
                CollageLayout(template = CollageTemplate.SIDE_BY_SIDE, quality = CollageQuality.STANDARD))
            val baselineName = "Collage typography base"
            assertTrue(CollageStore.save(storage, baselineName, original))
            val baseline = requireNotNull(CollageStore.loadNamed(storage, baselineName))
            val key = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(baselineName.toByteArray(Charsets.UTF_8))
            val namedFile = File(folder, "gz_collages/$key.gzc")
            val baselineBytes = namedFile.readBytes()
            val shown = mutableStateOf(original)
            rule.setContent {
                if (mounted.value) {
                    val session = remember { mutableStateOf(CollageWorkspaceSession(entryDocument = original)) }
                    CompositionLocalProvider(LocalContext provides storage) {
                        CollageWorkspaceScreenContent(shown.value, { shown.value = it }, {}, {},
                            session.value, { session.value = it })
                    }
                }
            }

            val photos = hasAnyAncestor(hasTestTag("collage-photos"))
            val secondPhoto = rule.onNode(hasText("Photo 2", substring = false) and hasClickAction() and photos)
            choose("collage-sections", "Photos")
            secondPhoto.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            secondPhoto.assertIsSelected()
            choose("collage-tile-actions", "Edit selected")
            rule.waitUntil(24_000) { rule.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().size == 1 }
            choose("photo-tools", "Text")
            tap("+ Add text")
            val caption = "Narrow text"
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(caption)
            dialogAction("Apply")
            rule.waitUntil(24_000) { rule.onAllNodesWithTag("editable-object").fetchSemanticsNodes().size == 1 }
            val overlay = rule.onNodeWithTag("editable-object").assertIsDisplayed()
            val canvas = overlay.fetchSemanticsNode().size
            val edge = minOf(canvas.width, canvas.height).toFloat()
            assertTrue(edge > 0f)
            val left = (canvas.width - edge) / 2f
            val top = (canvas.height - edge) / 2f
            // The default caption is centered at (.50, .50), with width .70 and height .24.
            val y = top + .62f * edge
            overlay.performTouchInput {
                swipe(Offset(left + .85f * edge, y), Offset(left + .50f * edge, y), durationMillis = 350)
            }

            assertEquals(original, rule.runOnIdle { shown.value })

            val tile = original.photos[1]
            val text = TextOverlay(content = caption, width = .05f)
            val completed = original.copy(photos = listOf(original.photos[0],
                tile.copy(edits = tile.edits.copy(creative = tile.edits.creative.copy(text = listOf(text))))))
            rule.onNode(hasText("Done", substring = false) and hasClickAction())
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil("Done installs the exact narrow caption on Photo 2", 30_000) {
                shown.value == completed && rule.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isEmpty()
            }
            secondPhoto.assertIsDisplayed().assertIsSelected()
            val installedText = rule.runOnIdle { shown.value.photos[1].edits.creative.text.single() }
            assertEquals(.05f, installedText.width, 0f)
            assertEquals(.24f, installedText.height, 0f)
            val applied = requireNotNull(CollageTileRecoveryStore.read(storage).draft)
            assertEquals(tile.id, applied.selectedTileId)
            assertEquals(completed, applied.document)

            val undo = rule.onNodeWithContentDescription("Undo", substring = false)
            val redo = rule.onNodeWithContentDescription("Redo", substring = false)
            undo.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.runOnIdle { assertEquals(original, shown.value) }
            undo.assertIsNotEnabled()
            redo.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.runOnIdle { assertEquals(completed, shown.value) }
            redo.assertIsNotEnabled()

            assertEquals(baseline, CollageStore.loadNamed(storage, baselineName))
            assertArrayEquals(baselineBytes, namedFile.readBytes())
            assertArrayEquals(originalBytes, requireNotNull(resolver.openInputStream(source)).use { it.readBytes() })
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            resolver.delete(source, null, null)
            folder.deleteRecursively()
        }
    }

    private fun verifyChildParagraph(mixedScript: Boolean) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "collage-typography-").toFile()
        val storage = object : ContextWrapper(activity) {
            override fun getFilesDir() = folder
        }
        val resolver = activity.contentResolver
        val media = mutableListOf<Uri>()
        var privateDocuments: File? = null
        fun provider(name: String, bytes: ByteArray): Uri {
            if (mixedScript) {
                val directory = privateDocuments ?: run {
                    val providerRoot = File(activity.filesDir, "regular-hdr-v1")
                    check(providerRoot.mkdirs() || providerRoot.isDirectory)
                    Files.createTempDirectory(providerRoot.toPath(), "gz-collage-mixed-text-").toFile()
                        .also { privateDocuments = it }
                }
                return FileProvider.getUriForFile(activity, "${activity.packageName}.hdrmerge",
                    File(directory, name).apply { writeBytes(bytes) })
            }
            val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "gz-collage-child-" + UUID.randomUUID() + "-" + name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }))
            media += uri
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))
            return uri
        }
        fun bytes(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
        val solid = Color.rgb(31, 58, 99)
        val originalBytes = ByteArrayOutputStream().use { out ->
            val bitmap = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(solid)
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                out.toByteArray()
            } finally { bitmap.recycle() }
        }
        val mounted = mutableStateOf(true)
        val epoch = mutableIntStateOf(0)
        val shown = mutableStateOf(CollageDocument())
        var launches = 0
        var destination: Uri? = null
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(code: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
                    check(contract is ActivityResultContracts.StartActivityForResult && input is Intent)
                    assertEquals(Intent.ACTION_CREATE_DOCUMENT, input.action)
                    assertEquals("image/png", input.type)
                    launches++
                    dispatchResult(code, Activity.RESULT_OK, Intent().setData(requireNotNull(destination)))
                }
            }
        }
        try {
            val source = provider("original.png", originalBytes)
            val proof = ProMaskSourceRef(NamedProjectIdentity.version(originalBytes),
                originalBytes.size.toLong(), ProPixelSize(320, 320))
            val original = CollageDocument(List(2) { CollagePhoto(source.toString(), sourceIdentity = proof) },
                CollageLayout(template = CollageTemplate.SIDE_BY_SIDE, quality = CollageQuality.STANDARD))
            assertTrue(CollageStore.save(storage, "Collage typography base", original))
            val baseline = requireNotNull(CollageStore.loadNamed(storage, "Collage typography base"))
            val initial = mutableStateOf(original)
            rule.setContent {
                if (mounted.value) key(epoch.intValue) {
                    val work = remember { mutableStateOf(initial.value) }
                    val session = remember { mutableStateOf(CollageWorkspaceSession(entryDocument = initial.value)) }
                    CompositionLocalProvider(LocalContext provides storage,
                        LocalActivityResultRegistryOwner provides picker) {
                        CollageWorkspaceScreenContent(work.value, {
                            work.value = it
                            shown.value = it
                        }, {}, {}, session.value, { session.value = it })
                    }
                }
            }
            fun export(name: String, expectedLaunch: Int): Bitmap {
                val marker = byteArrayOf(9, 4, 3, 6)
                val target = provider(name, marker)
                destination = target
                option("Export image…")
                tap("JPEG · JPG  ▾")
                tap("PNG · Lossless")
                tap("Save PNG")
                rule.waitUntil(45_000) {
                    launches == expectedLaunch && rule.onAllNodesWithText("Collage saved", substring = true)
                        .fetchSemanticsNodes().isNotEmpty() && bytes(target).size > marker.size
                }
                val data = bytes(target)
                return requireNotNull(BitmapFactory.decodeByteArray(data, 0, data.size))
            }
            val noText = export("before.png", 1)
            try {
                choose("collage-sections", "Photos")
                tap("Photo 2")
                choose("collage-tile-actions", "Edit selected")
                rule.waitUntil(24_000) {
                    rule.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().size == 1
                }
                choose("photo-tools", "Text")
                tap("+ Add text")
                val caption = if (mixedScript) "سَلَام ABC ٤٢\ne\u0301" else "Café BOX BOX WIDE\nTYPE A C"
                val paragraph = if (mixedScript) TextParagraph(TextDirection.RTL, 1.75f)
                    else TextParagraph(TextDirection.LTR, justified = true)
                val font = if (mixedScript) TextFont.NOTO_NASKH_ARABIC_2_021 else TextFont.MONO
                rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(caption)
                dialogAction("Apply")
                if (mixedScript) {
                    tap("Font")
                    rule.onNodeWithTag("regular-text-fonts").performScrollToIndex(TextFont.entries.lastIndex)
                }
                tap(font.label)
                if (mixedScript) {
                    choose("regular-text-controls", "Height")
                    setTextAdjustment("Height", .48f)
                }
                rule.onNodeWithTag("regular-text-controls").performScrollToIndex(13)
                tap("Paragraph")
                choose("regular-text-paragraph-directions", paragraph.direction.label)
                if (mixedScript) {
                    setTextAdjustment("Line spacing", paragraph.lineSpacing)
                    rule.onNodeWithTag("regular-text-controls").performScrollToIndex(2)
                    tap("Style")
                    tap("Start")
                    // FILL keeps only the center half of the square source across this tall tile.
                    rule.onNodeWithTag("regular-text-layers").performScrollToKey("caption-placement")
                    rule.onNodeWithTag("regular-caption-precise-placement")
                        .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    rule.onNodeWithTag("regular-caption-placement-x").performScrollTo()
                        .assertIsDisplayed().assertIsEnabled().performTextReplacement("40")
                    rule.onNodeWithTag("regular-caption-placement-apply").assertIsDisplayed().assertIsEnabled()
                        .performTouchInput { click(center) }
                } else choose("regular-text-paragraph-directions", "Justify")
                tap("Done")
                rule.waitUntil(30_000) {
                    shown.value.photos.getOrNull(1)?.edits?.creative?.text?.singleOrNull()?.paragraph == paragraph
                }
                val completed = shown.value
                assertEquals(original.photos.first(), completed.photos.first())
                val text = completed.photos[1].edits.creative.text.single()
                assertEquals(caption, text.content)
                assertEquals(font, text.font)
                assertEquals(paragraph, text.paragraph)
                if (mixedScript) {
                    assertEquals(CollageCellMode.FILL, completed.layout.cellMode)
                    assertEquals(.40f, text.x, 0f)
                    assertEquals(TextAlignment.LEFT, text.align)
                    assertEquals(.48f, text.height, 0f)
                }
                assertEquals(original.photos.map { it.id }, completed.photos.map { it.id })
                assertEquals(original.photos.map { it.uri }, completed.photos.map { it.uri })
                val childReceipt = requireNotNull(CollageTileRecoveryStore.read(storage).draft)
                assertEquals(original.photos[1].id, childReceipt.selectedTileId)
                assertEquals(completed, childReceipt.document)

                rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
                rule.runOnIdle { assertEquals(original, shown.value) }
                rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
                rule.runOnIdle { assertEquals(completed, shown.value) }
                option("Save project as…")
                rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
                    .performTextReplacement("Collage typography copy")
                dialogAction("Save")
                rule.waitUntil(25_000) {
                    CollageStore.loadNamed(storage, "Collage typography copy")?.content == completed
                }

                rule.runOnIdle {
                    initial.value = CollageDocument()
                    shown.value = CollageDocument()
                    epoch.intValue++
                }
                option("Open project…")
                waitText("Collage typography copy")
                tap("Collage typography copy")
                dialogAction("Open")
                rule.waitUntil(24_000) { shown.value == completed }
                val withText = export("after.png", 2)
                try {
                    assertEquals(noText.width, withText.width)
                    assertEquals(noText.height, withText.height)
                    assertTrue(withText.width >= 961)
                    val left = IntArray(withText.width)
                    val right = IntArray(withText.width)
                    var ink = 0
                    val inkRows = mutableListOf<Pair<Int, IntRange>>()
                    for (y in 0 until withText.height) {
                        noText.getPixels(left, 0, left.size, 0, y, left.size, 1)
                        withText.getPixels(right, 0, right.size, 0, y, right.size, 1)
                        for (x in 0 until withText.width / 2) assertEquals(left[x], right[x])
                        var first = withText.width
                        var last = -1
                        for (x in withText.width / 2 until withText.width) {
                            if (Color.red(left[x]) < 90 && Color.red(right[x]) > 185 &&
                                Color.green(right[x]) > 185 && Color.blue(right[x]) > 185) {
                                ink++
                                first = minOf(first, x)
                                last = maxOf(last, x)
                            }
                        }
                        if (mixedScript && first <= last) inkRows += y to (first..last)
                    }
                    assertTrue("The exported right tile must show the authored paragraph", ink > 200)
                    if (mixedScript) {
                        assertEquals(withText.width, withText.height)
                        assertMixedTextLines(inkRows, withText.width)
                    }
                } finally { withText.recycle() }
                assertEquals(baseline, CollageStore.loadNamed(storage, "Collage typography base"))
                assertArrayEquals(originalBytes, bytes(source))
            } finally { noText.recycle() }
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            media.forEach { resolver.delete(it, null, null) }
            privateDocuments?.let { check(it.deleteRecursively()) }
            folder.deleteRecursively()
        }
    }

    private fun setTextAdjustment(label: String, value: Float) {
        val slider = rule.onNodeWithContentDescription("Adjust $label", substring = false, useUnmergedTree = true)
        slider.assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(value)) }
    }

    private fun assertMixedTextLines(rows: List<Pair<Int, IntRange>>, width: Int) {
        // Separate true lines from small gaps within glyphs, including Arabic marks and the acute.
        val gap = (width / 80).coerceAtLeast(6)
        val gaps = (1 until rows.size).associateWith { rows[it].first - rows[it - 1].first }
        val breaks = gaps.keys.filter { gaps.getValue(it) > gap }
        assertEquals("Two regions of ink for the two saved lines; widest gap ${gaps.values.maxOrNull()} px", 1, breaks.size)
        val first = rows.subList(0, breaks.single()).map { it.second }
        val second = rows.subList(breaks.single(), rows.size).map { it.second }
        fun span(line: List<IntRange>): Int = line.maxOf { it.last } - line.minOf { it.first } + 1
        assertTrue(first.size >= 4 && second.size >= 4)
        assertTrue("Arabic, Latin, and digits occupy a wider line than the accented letter",
            span(first) > span(second) + width / 45)
        val firstRight = first.maxOf { it.last }
        val secondRight = second.maxOf { it.last }
        assertTrue("RTL Start keeps both lines near the same right margin",
            kotlin.math.abs(firstRight - secondRight) < width / 24)

        // The .506–.975 cell displays a .95-wide square, with the 210px line box at 40% of the 320px photo.
        val expectedRight = width * ((.506f + .975f) / 2f + (.40f + 105f / 320f - .5f) * .95f)
        val glyphBearingAllowance = width / 64f
        assertEquals("First line reaches the new visible RTL anchor", expectedRight, firstRight.toFloat(), glyphBearingAllowance)
        assertEquals("Accented line reaches the new visible RTL anchor", expectedRight, secondRight.toFloat(), glyphBearingAllowance)
    }

    private fun option(label: String) {
        rule.onNodeWithTag("workspace-options").performClick()
        tap(label)
    }

    private fun tap(label: String) {
        val node = rule.onNodeWithText(label, substring = false)
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performClick()
    }

    private fun choose(tag: String, label: String) {
        rule.onNodeWithTag(tag).performScrollToNode(hasText(label, substring = false))
        rule.onNodeWithText(label, substring = false).assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
    }

    private fun dialogAction(label: String) =
        rule.onNode(hasText(label, substring = false) and hasAnyAncestor(isDialog())).performClick()

    private fun waitText(label: String) = rule.waitUntil(24_000) {
        rule.onAllNodesWithText(label, substring = false).fetchSemanticsNodes().isNotEmpty()
    }
}
