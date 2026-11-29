package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CollageAspect
import com.greenezone.gzphotoeditor.editor.CollageBackground
import com.greenezone.gzphotoeditor.editor.CollageCellMode
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollageMath
import com.greenezone.gzphotoeditor.editor.CollageTemplate
import com.greenezone.gzphotoeditor.editor.CollageLayout
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageQuality
import com.greenezone.gzphotoeditor.editor.CollageSourceSnapshots
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PrivacyEdit
import com.greenezone.gzphotoeditor.editor.PrivacyKind
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreen
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class CollageExportUiTest {
    @get:Rule val rule = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver
    private val journal = PendingExportJournal(context.filesDir)
    private val temporaryMedia = mutableListOf<Uri>()

    private fun document(name: String, mime: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        return requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
            .also { temporaryMedia.add(it) }
    }

    @After fun removeTestMedia() {
        journal.read(ExportWorkspace.COLLAGE)?.let { journal.discard(it) }
        temporaryMedia.forEach { resolver.delete(it, null, null) }
    }

    private fun source(index: Int, color: Int): Uri {
        val uri = document("gz-collage-$index.png", "image/png")
        val image = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        try {
            image.eraseColor(color)
            requireNotNull(resolver.openOutputStream(uri, "wt")).use {
                assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { image.recycle() }
        return uri
    }

    private fun chooseDestination(destination: Uri, format: ImageExportFormat, cancelFirst: Boolean = false) =
        object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                private var launches = 0

                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
                    check(contract is ActivityResultContracts.StartActivityForResult && input is Intent)
                    assertEquals(Intent.ACTION_CREATE_DOCUMENT, input.action)
                    assertEquals(format.mime, input.type)
                    launches++
                    if (cancelFirst && launches == 1) dispatchResult(requestCode, Activity.RESULT_CANCELED, null)
                    else dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(destination))
                }
            }
        }

    private fun verifyExport(format: ImageExportFormat, columns: Int, rows: Int) {
        val colors = List(columns * rows) { i -> Color.rgb((23 + i * 11) % 256,
            (37 + i * 29) % 256, (181 + i * 13) % 256) }
        val photos = colors.mapIndexed { i, color ->
            val edits = if (i == 0) EditDocument(privacy = listOf(PrivacyEdit(
                kind = PrivacyKind.BLACK_BAR, width = .5f, height = .5f))) else EditDocument()
            CollagePhoto(source(i, color).toString(), edits)
        }
        val collage = CollageDocument(photos, CollageLayout(quality = CollageQuality.STANDARD))
        val destination = document("gz-collage-export.${format.extension}", format.mime)
        val readableBefore = runCatching { resolver.openInputStream(destination)?.use { true } == true }
            .getOrDefault(false)
        val chooser = chooseDestination(destination, format)
        rule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides chooser) {
                CollageWorkspaceScreen(collage, {}, {})
            }
        }
        rule.onNodeWithText("Options").performClick()
        rule.onNodeWithText("Export image…").performClick()
        if (format == ImageExportFormat.PNG) {
            rule.onNodeWithText("JPEG · JPG  ▾").performClick()
            rule.onNodeWithText("PNG · Lossless").performClick()
        }
        rule.onNodeWithText("Save " + format.extension.uppercase()).performClick()
        rule.waitUntil(30_000) {
            rule.onAllNodesWithText("Collage saved", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertNull(journal.read(ExportWorkspace.COLLAGE))
        val actualBytes = requireNotNull(resolver.openInputStream(destination)).use { it.readBytes() }
        val digest = MessageDigest.getInstance("SHA-256").digest(actualBytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        Log.i("GzCollageDestinationProof", "format=${format.extension} tiles=${colors.size} " +
            "readableBefore=$readableBefore verifiedBytes=${actualBytes.size} sha256=$digest")
        val info = BitmapFactory.Options()
        val output = requireNotNull(BitmapFactory.decodeByteArray(actualBytes, 0, actualBytes.size, info))
        try {
            assertEquals(format.mime, info.outMimeType)
            assertEquals(output.width, output.height)
            assertTrue("Expected full export, not the 960px preview", output.width in 961..1600)
            val tolerance = if (format == ImageExportFormat.JPEG) 4 else 0
            for (i in colors.indices) {
                val cx = ((i % columns + .5f) * output.width / columns).toInt()
                val cy = ((i / columns + .5f) * output.height / rows).toInt()
                val actual = output.getPixel(cx, cy)
                val expected = if (i == 0) Color.BLACK else colors[i]
                assertTrue("Tile $i in $format: expected $expected, got $actual",
                    abs(Color.red(expected) - Color.red(actual)) <= tolerance &&
                    abs(Color.green(expected) - Color.green(actual)) <= tolerance &&
                    abs(Color.blue(expected) - Color.blue(actual)) <= tolerance)
            }
        } finally { output.recycle() }
        val original = requireNotNull(resolver.openInputStream(Uri.parse(photos[0].uri))).use {
            requireNotNull(BitmapFactory.decodeStream(it))
        }
        try {
            assertEquals(colors[0], original.getPixel(original.width / 2, original.height / 2))
        } finally { original.recycle() }
    }

    @Test fun missingTilePreservesExistingCollageDestination() {
        val missing = document("gz-invalid-tile.png", "image/png")
        val photos = listOf(CollagePhoto(source(0, Color.BLUE).toString()), CollagePhoto(missing.toString()))
        val destination = source(7, Color.MAGENTA)
        val before = resolver.openInputStream(destination)!!.use { it.readBytes() }
        val chooser = chooseDestination(destination, ImageExportFormat.JPEG)
        rule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides chooser) {
                CollageWorkspaceScreen(CollageDocument(photos), {}, {})
            }
        }
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText("Photo 2 is inaccessible", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("Options").performClick()
        rule.onNodeWithText("Export image…").performClick()
        rule.onNodeWithText("Save JPG").performClick()
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText("Export failed", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertArrayEquals(before, resolver.openInputStream(destination)!!.use { it.readBytes() })
    }

    @Test fun verifiedPreviewReusesExactBytesWhileAFreshRenderRejectsProviderMutation() {
        val original = source(0, Color.RED)
        val fixture = read(original)
        val tile = verifiedTile(original, fixture)
        val collage = CollageDocument(listOf(tile, tile.copy(id = java.util.UUID.randomUUID().toString())))
        runBlocking {
            CollageSourceSnapshots(context).use { preview ->
                val before = preview.render(collage, 128, 128, preview = true) {}
                try { assertEquals(Color.RED, before.getPixel(32, 64)) } finally { before.recycle() }
                rewrite(original, read(source(1, Color.BLUE)))
                val changedLayout = collage.copy(layout = collage.layout.copy(gap = .06f))
                val after = preview.render(changedLayout, 128, 128, preview = true) {}
                try {
                    assertEquals(Color.RED, after.getPixel(32, 64))
                    assertEquals(Color.RED, after.getPixel(96, 64))
                } finally { after.recycle() }
                CollageSourceSnapshots(context).use { fresh ->
                    try {
                        fresh.render(changedLayout, 128, 128, preview = true) {}.recycle()
                        fail("Fresh rendering accepted a changed provider file")
                    } catch (missing: com.greenezone.gzphotoeditor.editor.CollageRaster.MissingPhoto) {
                        assertEquals(0, missing.position)
                    }
                }
            }
        }
        assertEquals(Color.BLUE, requireNotNull(resolver.openInputStream(original)).use { input ->
            val bitmap = requireNotNull(BitmapFactory.decodeStream(input))
            try { bitmap.getPixel(16, 16) } finally { bitmap.recycle() }
        })
    }

    @Test fun verifiedExportRejectsLiveProviderReplacementAndRetriesWithTheOriginal() {
        val original = source(0, Color.RED)
        val fixture = read(original)
        val sibling = source(1, Color.GREEN)
        val siblingBytes = read(sibling)
        val mutator = source(2, Color.BLUE)
        val destination = source(7, Color.MAGENTA)
        val prior = read(destination)
        val chooser = chooseDestination(destination, ImageExportFormat.PNG)
        val collage = CollageDocument(listOf(verifiedTile(original, fixture), verifiedTile(sibling, siblingBytes)))
        rule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides chooser) {
                CollageWorkspaceScreen(collage, {}, {})
            }
        }
        rule.waitUntil(15_000) {
            rule.onAllNodesWithContentDescription("Photo collage preview").fetchSemanticsNodes().isNotEmpty()
        }
        rewrite(original, read(mutator))
        rule.onNodeWithText("Options").performClick()
        rule.onNodeWithText("Export image…").performClick()
        rule.onNodeWithText("JPEG · JPG  ▾").performClick()
        rule.onNodeWithText("PNG · Lossless").performClick()
        rule.onNodeWithText("Save PNG").performClick()
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText("Retry export").fetchSemanticsNodes().isNotEmpty()
        }
        assertNotNull(journal.read(ExportWorkspace.COLLAGE))
        assertArrayEquals(prior, read(destination))
        assertArrayEquals(siblingBytes, read(sibling))

        rewrite(original, fixture)
        rule.onNodeWithText("Retry export").performClick()
        rule.waitUntil(30_000) {
            rule.onAllNodesWithText("Collage saved", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        val bitmap = requireNotNull(resolver.openInputStream(destination)).use {
            requireNotNull(BitmapFactory.decodeStream(it))
        }
        try {
            assertEquals(Color.RED, bitmap.getPixel(bitmap.width / 4, bitmap.height / 2))
            assertEquals(Color.GREEN, bitmap.getPixel(bitmap.width * 3 / 4, bitmap.height / 2))
        } finally { bitmap.recycle() }
        assertNull(journal.read(ExportWorkspace.COLLAGE))
        assertArrayEquals(fixture, read(original))
        assertArrayEquals(siblingBytes, read(sibling))
    }

    private fun read(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun rewrite(uri: Uri, data: ByteArray) {
        requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(data) }
    }

    private fun verifiedTile(uri: Uri, bytes: ByteArray): CollagePhoto {
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        return CollagePhoto(uri.toString(), sourceIdentity = ProMaskSourceRef(sha, bytes.size.toLong(), ProPixelSize(32, 32)))
    }

    @Test fun cancelingCollagePickerKeepsDestinationAndAllowsAnotherExport() {
        val photos = listOf(CollagePhoto(source(0, Color.BLUE).toString()),
            CollagePhoto(source(1, Color.GREEN).toString()))
        val destination = source(7, Color.MAGENTA)
        val before = resolver.openInputStream(destination)!!.use { it.readBytes() }
        val chooser = chooseDestination(destination, ImageExportFormat.PNG, cancelFirst = true)
        rule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides chooser) {
                CollageWorkspaceScreen(CollageDocument(photos), {}, {})
            }
        }
        rule.onNodeWithText("Options").performClick()
        rule.onNodeWithText("Export image…").performClick()
        rule.onNodeWithText("JPEG · JPG  ▾").performClick()
        rule.onNodeWithText("PNG · Lossless").performClick()
        rule.onNodeWithText("Save PNG").performClick()
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText("Collage export canceled").fetchSemanticsNodes().isNotEmpty()
        }
        assertArrayEquals(before, resolver.openInputStream(destination)!!.use { it.readBytes() })
        assertNull(journal.read(ExportWorkspace.COLLAGE))

        rule.onNodeWithText("Options").performClick()
        rule.onNodeWithText("Export image…").performClick()
        rule.onNodeWithText("Save PNG").performClick()
        rule.waitUntil(30_000) {
            rule.onAllNodesWithText("Collage saved", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        val output = requireNotNull(resolver.openInputStream(destination)).use {
            requireNotNull(BitmapFactory.decodeStream(it))
        }
        try {
            assertTrue(output.width > 32)
        } finally { output.recycle() }
        assertNull(journal.read(ExportWorkspace.COLLAGE))
    }

    @Test fun sevenActualLayoutsAndFrameControlsReachAnOrientedTransparentPng() {
        val striped = document("gz-collage-oriented.png", "image/png")
        val strip = Bitmap.createBitmap(48, 24, Bitmap.Config.ARGB_8888)
        try {
            val pixels = IntArray(48 * 24) { i ->
                if (i / 48 < 12) Color.RED else Color.argb(128, 0, 200, 0)
            }
            strip.setPixels(pixels, 0, 48, 0, 0, 48, 24)
            requireNotNull(resolver.openOutputStream(striped, "wt")).use {
                check(strip.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { strip.recycle() }
        val originals = listOf(striped, source(1, Color.BLUE), source(2, Color.YELLOW))
        val originalBytes = originals.map { uri ->
            requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
        }
        val photos = originals.mapIndexed { index, uri ->
            CollagePhoto(uri.toString(), EditDocument(quarterTurns = if (index == 0) 1 else 0))
        }
        val destination = document("gz-collage-layout-proof.png", "image/png")
        val sentinel = byteArrayOf(11, 21, 31)
        requireNotNull(resolver.openOutputStream(destination, "wt")).use { it.write(sentinel) }
        val picker = chooseDestination(destination, ImageExportFormat.PNG)
        val initial = CollageDocument(photos, CollageLayout(quality = CollageQuality.STANDARD))
        var observed = initial
        rule.setContent {
            var doc by remember { mutableStateOf(initial) }
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                CollageWorkspaceScreen(doc, { doc = it; observed = it }, {})
            }
        }
        fun choose(tag: String, label: String) {
            val match = hasText(label, substring = false)
            rule.onNodeWithTag(tag).performScrollToNode(match)
            rule.onNode(match and hasAnyAncestor(hasTestTag(tag)))
                .performClick()
        }
        CollageTemplate.entries.forEach { layout ->
            choose("collage-layouts", layout.label)
            val chosen = rule.runOnIdle { observed }
            assertEquals(layout, chosen.layout.template)
            assertEquals(photos, chosen.photos)
        }
        rule.onNodeWithContentDescription("Undo").performClick()
        assertEquals(CollageTemplate.MAGAZINE, rule.runOnIdle { observed.layout.template })
        rule.onNodeWithContentDescription("Redo").performClick()
        assertEquals(CollageTemplate.MOSAIC, rule.runOnIdle { observed.layout.template })
        choose("collage-layouts", CollageTemplate.STACKED.label)
        choose("collage-sections", "Aspect")
        choose("collage-aspects", CollageAspect.STORY.label)
        choose("collage-sections", "Spacing")
        fun adjust(label: String) {
            choose("collage-frame-controls", label)
            rule.onNodeWithContentDescription("Adjust " + label).performTouchInput {
                swipe(Offset(width * .3f, height * .5f), Offset(width * .75f, height * .5f))
            }
        }
        adjust("Spacing")
        adjust("Outside margin")
        adjust("Corner roundness")
        adjust("Border width")
        val geometry = rule.runOnIdle { observed.layout }
        assertTrue(geometry.gap in 0.045f..0.08f)
        assertTrue(geometry.margin in 0.055f..0.10f)
        assertTrue(geometry.cornerRadius in 0.055f..0.10f)
        assertTrue(geometry.border in 0.014f..0.025f)
        choose("collage-sections", "Style")
        choose("collage-backgrounds", CollageBackground.TRANSPARENT.label)
        rule.onNodeWithText(CollageCellMode.FIT.label, substring = false).performClick()
        assertEquals(CollageCellMode.FIT, rule.runOnIdle { observed.layout.cellMode })
        rule.onNodeWithText(CollageCellMode.FILL.label, substring = false).performClick()
        assertEquals(CollageCellMode.FILL, rule.runOnIdle { observed.layout.cellMode })
        rule.onNodeWithText(CollageCellMode.FIT.label, substring = false).performClick()
        val final = rule.runOnIdle { observed }
        assertEquals(geometry.copy(background = CollageBackground.TRANSPARENT, cellMode = CollageCellMode.FIT), final.layout)
        assertEquals(photos, final.photos)
        assertArrayEquals(sentinel, requireNotNull(resolver.openInputStream(destination)).use { it.readBytes() })
        rule.onNodeWithText("Options").performClick()
        rule.onNodeWithText("Export image…").performClick()
        rule.onNodeWithText("JPEG · JPG  ▾").performClick()
        rule.onNodeWithText("PNG · Lossless").performClick()
        rule.onNodeWithText("Save PNG").performClick()
        rule.waitUntil(30_000) {
            rule.onAllNodesWithText("Collage saved", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        val png = requireNotNull(resolver.openInputStream(destination)).use {
            requireNotNull(BitmapFactory.decodeStream(it))
        }
        try {
            assertEquals(900, png.width)
            assertEquals(1600, png.height)
            assertEquals(0, Color.alpha(png.getPixel(0, 0)))
            val cells = CollageMath.innerFrames(3, final.layout)
            val first = cells.first()
            val middle = cells[1]
            val cy = ((first.top + first.bottom) * png.height / 2).toInt()
            val stripeOffset = ((first.bottom - first.top) * png.height / 8).toInt()
            val left = png.getPixel(png.width / 2 - stripeOffset, cy)
            assertEquals(128, Color.alpha(left))
            assertTrue(Color.green(left) in 197..203)
            assertEquals(Color.RED, png.getPixel(png.width / 2 + stripeOffset, cy))
            assertEquals(0, Color.alpha(png.getPixel(png.width / 4, cy)))
            val firstGap = ((first.bottom + middle.top) * png.height / 2).toInt()
            assertEquals(0, Color.alpha(png.getPixel(png.width / 2, firstGap)))
            val borderX = kotlin.math.ceil(middle.left * png.width).toInt()
            val borderY = ((middle.top + middle.bottom) * png.height / 2).toInt()
            assertTrue(Color.alpha(png.getPixel(borderX, borderY)) in 112..144)
            val nearCorner = png.getPixel(
                (middle.left * png.width).toInt() + 9, (middle.top * png.height).toInt() + 9
            )
            assertEquals(0, Color.alpha(nearCorner))
            assertEquals(Color.BLUE, png.getPixel(png.width / 2, borderY))
        } finally { png.recycle() }
        originals.forEachIndexed { index, uri ->
            assertArrayEquals(originalBytes[index], requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
        }
        assertNull(journal.read(ExportWorkspace.COLLAGE))
    }

    @Test fun savePngKeepsTwentyIndependentTilesAndTheSourcePhoto() {
        verifyExport(ImageExportFormat.PNG, columns = 5, rows = 4)
    }

    @Test fun saveJpegKeepsBothTilesAndTheSourcePhoto() {
        verifyExport(ImageExportFormat.JPEG, columns = 2, rows = 1)
    }
}
