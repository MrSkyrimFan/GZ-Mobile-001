package com.greenezone.gzphotoeditor

import android.app.Activity
import android.app.ActivityManager
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.provider.MediaStore
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollageLayout
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageQuality
import com.greenezone.gzphotoeditor.editor.CollageSourceSnapshots
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.GeometryMath
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.RegularCustomStickerStore
import com.greenezone.gzphotoeditor.editor.ShapeOverlay
import com.greenezone.gzphotoeditor.editor.StickerOverlay
import com.greenezone.gzphotoeditor.ui.CollageChildRecoveryStore
import com.greenezone.gzphotoeditor.ui.CollageRootRecoveryStore
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreen
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.sqrt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidCollageTwentyTileCustodyTest {
    @get:Rule val rule = createComposeRule()

    @Test fun twentyVerifiedDuplicateTilesKeepTheirOwnPixelsThroughNamedOpenMoveAndUndo() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "collage-twenty-owned-").toFile()
        val isolated = object : ContextWrapper(context) { override fun getFilesDir(): File = folder }
        val resolver = context.contentResolver
        val original = png()
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-collage-duplicates-" + UUID.randomUUID() + ".png")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
        try {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(original) }
            val source = ProMaskSourceRef(sha(original), original.size.toLong(), ProPixelSize(32, 32))
            val colors = List(20) { i -> Color.rgb(31 + i * 9, 79 + i * 4, 216 - i * 6) }
            val entries = colors.map { rgb ->
                CollagePhoto(uri.toString(), EditDocument(creative = CreativeDocument(
                    shapes = listOf(ShapeOverlay(color = rgb, filled = true))
                )), sourceIdentity = source)
            }
            val name = "Twenty separate edits"
            val collage = CollageDocument(entries, CollageLayout(gap = 0f, margin = 0f, cornerRadius = 0f))
            assertEquals(20, entries.map { it.id }.toSet().size)
            assertTrue(CollageStore.save(isolated, name, collage))
            val published = requireNotNull(CollageStore.loadNamed(isolated, name))
            assertEquals(collage, published.content)

            var observed = CollageDocument()
            rule.setContent {
                val host = LocalContext.current
                val storage = remember(host) { object : ContextWrapper(host) {
                    override fun getFilesDir(): File = folder
                } }
                var current by remember { mutableStateOf(observed) }
                CompositionLocalProvider(LocalContext provides storage) {
                    CollageWorkspaceScreen(current, { current = it; observed = it }, {})
                }
            }
            rule.onNodeWithTag("workspace-options").performClick()
            rule.onNodeWithText("Open project…").performClick()
            rule.waitUntil(15_000) { rule.onAllNodesWithText(name, substring = false).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText(name, substring = false).performClick()
            rule.onNodeWithText("Open", substring = false).performClick()
            rule.waitUntil(15_000) {
                rule.onAllNodesWithContentDescription("Photo collage preview").fetchSemanticsNodes().isNotEmpty()
            }
            val opened = rule.runOnIdle { observed }
            assertEquals(collage, opened)
            assertRendered(isolated, opened, colors)

            rule.onNodeWithText("Photos", substring = false).performClick()
            rule.onNodeWithTag("collage-tile-actions").performScrollToNode(hasText("Move right"))
            rule.onNodeWithText("Move right", substring = false).performClick()
            val moved = rule.runOnIdle { observed }
            assertEquals(listOf(entries[1], entries[0]) + entries.drop(2), moved.photos)
            assertRendered(isolated, moved, listOf(colors[1], colors[0]) + colors.drop(2))

            rule.onNodeWithContentDescription("Undo").performClick()
            val undone = rule.runOnIdle { observed }
            assertEquals(collage, undone)
            assertRendered(isolated, undone, colors)
            assertEquals(published, CollageStore.loadNamed(isolated, name))

            fun choose(dock: String, label: String) {
                val matcher = hasText(label, substring = false) and hasClickAction()
                rule.onNodeWithTag(dock).performScrollToNode(matcher)
                rule.onNode(matcher and hasAnyAncestor(hasTestTag(dock)))
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            }

            val originalBackground = Color.rgb(24, 28, 128)
            val editedBackground = Color.rgb(24, 28, 77)
            assertRendered(isolated, undone, colors, List(20) { originalBackground })
            choose("collage-photos", "Photo 1")
            choose("collage-tile-actions", "Edit selected")
            rule.waitUntil(20_000) { rule.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().size == 1 }
            choose("photo-tools", "Curves")
            rule.onNodeWithText("Blue", substring = false).assertIsEnabled().performTouchInput { click(center) }
            rule.onNodeWithContentDescription("Adjust Blue • Mid", substring = false)
                .assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.3f)) }

            val firstTile = entries.first()
            val grade = firstTile.edits.grade
            val editedTile = firstTile.copy(edits = firstTile.edits.copy(
                grade = grade.copy(blueCurve = grade.blueCurve.change(2, .3f))
            ))
            val applied = collage.copy(photos = listOf(editedTile) + entries.drop(1))
            val done = rule.onNode(hasText("Done", substring = false) and isEnabled() and hasClickAction())
            rule.waitUntil(20_000) {
                CollageChildRecoveryStore.read(isolated).draft?.child?.edits == editedTile.edits && done.isDisplayed()
            }
            done.performTouchInput { click(center) }
            rule.waitUntil(20_000) { rule.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isEmpty() }
            assertEquals(applied, rule.runOnIdle { observed })
            assertRendered(isolated, applied, colors, List(20) { if (it == 0) editedBackground else originalBackground })

            choose("collage-tile-actions", "Move right")
            val appliedAndMoved = applied.copy(photos = listOf(entries[1], editedTile) + entries.drop(2))
            assertEquals(appliedAndMoved, rule.runOnIdle { observed })
            rule.onNodeWithTag("collage-photos").performScrollToNode(hasText("Photo 2", substring = false))
            rule.onNodeWithText("Photo 2", substring = false).assertIsSelected()
            val movedColors = listOf(colors[1], colors[0]) + colors.drop(2)
            val movedBackgrounds = List(20) { if (it == 1) editedBackground else originalBackground }
            assertRendered(isolated, appliedAndMoved, movedColors, movedBackgrounds)

            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            assertEquals(applied, rule.runOnIdle { observed })
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            assertEquals(appliedAndMoved, rule.runOnIdle { observed })
            assertRendered(isolated, appliedAndMoved, movedColors, movedBackgrounds)
            assertEquals(published, CollageStore.loadNamed(isolated, name))
            assertArrayEquals(original, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
        } finally {
            resolver.delete(uri, null, null)
            folder.deleteRecursively()
        }
    }

    @Test fun twentyIndependentCustomStickersKeepTheirPixelsThroughFlipNamedReopenAndPng() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val providerRoot = File(context.filesDir, "collage-package-sources-v1")
        check(providerRoot.mkdirs() || providerRoot.isDirectory)
        val folder = Files.createTempDirectory(providerRoot.toPath(), "collage-twenty-stickers-").toFile()
        val mounted = mutableStateOf(true)
        var contentSet = false
        try {
            val work = File(folder, "work").apply { check(mkdir()) }
            val storage = object : ContextWrapper(context) {
                override fun getFilesDir() = work
                override fun getCacheDir() = work
            }
            fun providerUri(file: File) =
                FileProvider.getUriForFile(context, context.packageName + ".nativework", file)

            val background = Color.rgb(24, 28, 128)
            val originalBytes = png()
            val original = File(folder, "original.png").apply { writeBytes(originalBytes) }
            val source = providerUri(original)
            val sourceIdentity = ProMaskSourceRef(sha(originalBytes), originalBytes.size.toLong(), ProPixelSize(32, 32))
            val colors = List(20) { i -> Color.rgb(31 + i * 9, 79 + i * 4, 216 - i * 6) }
            val stickers = RegularCustomStickerStore(storage)
            val artworkFiles = colors.mapIndexed { i, color ->
                val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.setPixels(IntArray(32 * 32) { px ->
                        if (px % 32 in 4..13 && px / 32 in 8..23) color else Color.TRANSPARENT
                    }, 0, 32, 0, 0, 32, 32)
                    File(folder, "artwork-$i.png").apply {
                        outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                    }
                } finally { bitmap.recycle() }
            }
            val artworkBytes = artworkFiles.map { it.readBytes() }
            val layers = artworkFiles.mapIndexed { i, file ->
                stickers.prepare(providerUri(file)) {}.use { prepared ->
                    stickers.retain(prepared) {}
                    val choice = stickers.show(prepared)
                    assertEquals(sha(artworkBytes[i]), choice.sha256)
                    StickerOverlay(UUID(0L, i + 1L), choice.ref, choice.sha256, width = .60f, height = .50f)
                }
            }
            assertEquals(20, layers.map { it.id }.toSet().size)
            assertEquals(20, layers.map { it.artwork }.toSet().size)
            assertEquals(layers.map { it.artwork }.toSet(), stickers.list().map { it.ref }.toSet())
            val tiles = layers.map { sticker ->
                CollagePhoto(source.toString(), EditDocument(creative = CreativeDocument(stickers = listOf(sticker))),
                    sourceIdentity = sourceIdentity)
            }
            assertEquals(20, tiles.map { it.id }.toSet().size)
            val baseline = CollageDocument(tiles, CollageLayout(gap = 0f, margin = 0f, cornerRadius = 0f,
                quality = CollageQuality.STANDARD))
            val baselineName = "Twenty custom originals"
            assertTrue(CollageStore.save(storage, baselineName, baseline))
            val savedBaseline = requireNotNull(CollageStore.loadNamed(storage, baselineName))
            assertEquals(baselineName, savedBaseline.project.name)
            assertEquals(baseline, savedBaseline.content)

            val sentinel = byteArrayOf(23, 34, 45)
            val target = File(folder, "output.png").apply { writeBytes(sentinel) }
            val output = providerUri(target)
            assertNotEquals(source, output)
            val observed = mutableStateOf(CollageDocument())
            var exportLaunches = 0
            val picker = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                        input: I, options: ActivityOptionsCompat?) {
                        check(contract is ActivityResultContracts.StartActivityForResult && input is Intent)
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, input.action)
                        assertEquals("image/png", input.type)
                        exportLaunches++
                        dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(output))
                    }
                }
            }
            rule.setContent {
                if (mounted.value) CompositionLocalProvider(
                    LocalContext provides storage, LocalActivityResultRegistryOwner provides picker
                ) {
                    CollageWorkspaceScreen(observed.value, { observed.value = it }, {})
                }
            }
            contentSet = true

            fun waitText(label: String) = rule.waitUntil(30_000) {
                rule.onAllNodesWithText(label, substring = false).fetchSemanticsNodes().isNotEmpty()
            }

            fun touch(matcher: SemanticsMatcher) {
                rule.onNode(matcher).assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            }

            fun option(label: String) {
                touch(hasTestTag("workspace-options"))
                val item = rule.onNodeWithText(label, substring = false)
                if (!item.isDisplayed()) item.performScrollTo()
                item.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            }

            fun choose(tag: String, label: String) {
                val text = hasText(label, substring = false) and hasClickAction()
                rule.onNodeWithTag(tag).performScrollToNode(text)
                touch(text and hasAnyAncestor(hasTestTag(tag)))
            }

            fun openNamed(name: String, expected: CollageDocument) {
                waitText("Use Options to add photos or open a saved project.")
                option("Open project…")
                waitText(name)
                touch(hasText(name, substring = false) and hasAnyAncestor(isDialog()))
                touch(hasText("Open", substring = false) and hasAnyAncestor(isDialog()))
                waitText("Saved collage opened")
                assertEquals(expected, rule.runOnIdle { observed.value })
            }

            openNamed(baselineName, baseline)
            val selectedIndex = 11
            val selected = tiles[selectedIndex]
            val edited = selected.edits.copy(creative = selected.edits.creative.copy(
                stickers = listOf(layers[selectedIndex].copy(flipHorizontal = true))
            ))
            val applied = baseline.copy(photos = tiles.mapIndexed { i, tile ->
                if (i == selectedIndex) tile.copy(edits = edited) else tile
            })
            choose("collage-sections", "Photos")
            val selectedLabel = "Photo ${selectedIndex + 1}"
            choose("collage-photos", selectedLabel)
            rule.onNodeWithText(selectedLabel, substring = false).assertIsSelected()
            choose("collage-tile-actions", "Edit selected")
            rule.waitUntil(20_000) { rule.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().size == 1 }
            choose("photo-tools", "Stickers")
            val stickerRow = hasTestTag("regular-sticker-layers")
            val sticker = hasText("Sticker 1", substring = false) and hasAnyAncestor(stickerRow)
            rule.onNode(stickerRow).performScrollToIndex(1)
            rule.onNode(sticker).assertIsDisplayed().assertIsSelected()

            val actions = hasTestTag("regular-sticker-layer-actions")
            rule.onNode(actions).performScrollToIndex(2)
            val flip = hasText("Flip horizontally", substring = false) and hasAnyAncestor(actions)
            val initialFlip = rule.onNode(flip).assertIsDisplayed().assertIsEnabled().fetchSemanticsNode()
            assertTrue(initialFlip.config.getOrNull(SemanticsProperties.Selected) != true)
            touch(flip)
            rule.onNode(flip).assertIsSelected()
            var checkpoint: CollageChildRecoveryStore.Draft? = null
            val done = hasText("Done", substring = false) and isEnabled() and hasClickAction()
            rule.waitUntil(25_000) {
                checkpoint = CollageChildRecoveryStore.read(storage).draft?.takeIf {
                    it.anchor.tileId == selected.id && it.child.edits == edited
                }
                checkpoint != null && rule.onNode(done).isDisplayed()
            }
            assertEquals(listOf(selected.edits), requireNotNull(checkpoint).child.history.undo)
            assertTrue(requireNotNull(checkpoint).child.history.redo.isEmpty())
            assertEquals(baseline, rule.runOnIdle { observed.value })
            touch(done)
            rule.waitUntil(25_000) {
                observed.value == applied && rule.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isEmpty()
            }
            rule.waitUntil(25_000) {
                val root = CollageRootRecoveryStore.read(storage).draft
                root != null && root.document == applied &&
                    root.session.documentId == requireNotNull(checkpoint).anchor.parentId &&
                    root.session.history.undo == listOf(baseline) && root.session.history.redo.isEmpty()
            }
            touch(hasContentDescription("Undo", substring = false))
            assertEquals(baseline, rule.runOnIdle { observed.value })
            touch(hasContentDescription("Redo", substring = false))
            assertEquals(applied, rule.runOnIdle { observed.value })

            val name = "Twenty stickers reopened"
            option("Save project as…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
            touch(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            waitText("Collage project saved")
            val named = requireNotNull(CollageStore.loadNamed(storage, name))
            assertEquals(name, named.project.name)
            assertEquals(applied, named.content)

            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            rule.runOnIdle {
                observed.value = CollageDocument()
                mounted.value = true
            }
            openNamed(name, applied)
            option("Export image…")
            touch(hasText("JPEG · JPG  ▾", substring = false))
            touch(hasText("PNG · Lossless", substring = false))
            assertArrayEquals(sentinel, target.readBytes())
            touch(hasText("Save PNG", substring = false))
            val journal = PendingExportJournal(storage.filesDir)
            rule.waitUntil(35_000) {
                rule.onAllNodesWithText("Collage saved", substring = true).fetchSemanticsNodes().isNotEmpty() &&
                    journal.read(ExportWorkspace.COLLAGE) == null && target.length() > sentinel.size
            }
            assertEquals(1, rule.runOnIdle { exportLaunches })

            val info = BitmapFactory.Options()
            val decoded = requireNotNull(BitmapFactory.decodeFile(target.path, info))
            try {
                val manager = requireNotNull(context.getSystemService(ActivityManager::class.java))
                val edge = minOf(1600, sqrt(GeometryMath.safeExportPixels(manager.memoryClass).toDouble()).toInt())
                assertEquals("image/png", info.outMimeType)
                assertEquals(edge, decoded.width)
                assertEquals(edge, decoded.height)
                for ((i, color) in colors.withIndex()) {
                    // The square source fills each cell of the five-by-four grid. These
                    // probes lie inside the patch or its transparent mirror, away from edges.
                    val left = ((i % 5 + .30) * decoded.width / 5).toInt()
                    val right = ((i % 5 + .70) * decoded.width / 5).toInt()
                    val middleY = ((i / 5 + .50) * decoded.height / 4).toInt()
                    val outsideY = ((i / 5 + .14) * decoded.height / 4).toInt()
                    val flipped = i == selectedIndex
                    assertEquals("Tile ${i + 1} left", if (flipped) background else color,
                        decoded.getPixel(left, middleY))
                    assertEquals("Tile ${i + 1} right", if (flipped) color else background,
                        decoded.getPixel(right, middleY))
                    assertEquals("Tile ${i + 1} untouched original", background, decoded.getPixel(left, outsideY))
                }
            } finally { decoded.recycle() }
            assertEquals(savedBaseline, CollageStore.loadNamed(storage, baselineName))
            assertEquals(named, CollageStore.loadNamed(storage, name))
            assertArrayEquals(originalBytes, original.readBytes())
            for ((i, layer) in layers.withIndex()) {
                assertArrayEquals(artworkBytes[i], artworkFiles[i].readBytes())
                assertArrayEquals(artworkBytes[i],
                    stickers.portable(layer.artworkSha256) {}.source().use { it.readBytes() })
            }
        } finally {
            if (contentSet) {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
            }
            check(folder.deleteRecursively())
        }
    }

    private fun assertRendered(
        context: ContextWrapper, document: CollageDocument, expected: List<Int>, backgrounds: List<Int>? = null
    ) {
        runBlocking {
            CollageSourceSnapshots(context).use { frames ->
                val bitmap = frames.render(document, 500, 500, preview = false) {}
                try {
                    expected.forEachIndexed { i, color ->
                        val x = i % 5 * 100 + 50
                        val y = i / 5 * 125 + 62
                        assertEquals("Independent output for tile ${i + 1}", color, bitmap.getPixel(x, y))
                        backgrounds?.let {
                            val outsideShape = bitmap.getPixel(i % 5 * 100 + 8, i / 5 * 125 + 12)
                            assertEquals("Independent Develop output for tile ${i + 1}", it[i], outsideShape)
                        }
                    }
                } finally {
                    bitmap.recycle()
                }
            }
        }
    }

    private fun png(): ByteArray {
        val surface = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        return try {
            surface.eraseColor(Color.rgb(24, 28, 128))
            ByteArrayOutputStream().also {
                check(surface.compress(Bitmap.CompressFormat.PNG, 100, it))
            }.toByteArray()
        } finally {
            surface.recycle()
        }
    }

    private fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
}
