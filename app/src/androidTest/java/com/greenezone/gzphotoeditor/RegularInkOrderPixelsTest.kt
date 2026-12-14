package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RegularInkOrderPixelsTest {
    @Test fun mixedOrderAndEraserKeepIndependentPixelsAndSlots() = withSource { source, directory ->
        val plain = drawing()
        val selected = requireNotNull(plain.placeShapeAboveInk(0, 0))
        assertEquals(0, selected.index)
        val mixed = selected.value
        assertNull(plain.frameShapeOrder)
        assertTrue(plain.strokes.all { it.id == null })
        assertEquals(listOf(FrameShapeKind.INK, FrameShapeKind.SHAPE, FrameShapeKind.INK),
            requireNotNull(mixed.frameShapeOrder).map { it.kind })
        render(plain, source, File(directory, "plain.png")).useBitmap { bitmap ->
            assertPixels(bitmap, Triple(160, 96, Color.BLUE), Triple(160, 144, Color.GREEN),
                Triple(64, 96, Color.BLUE))
        }
        for ((width, height) in listOf(320 to 240, 160 to 120)) {
            render(mixed, source, File(directory, "mixed-" + width + ".png"), width, height).useBitmap { bitmap ->
                // A Shape above only A must not hide B or destroy A outside the Shape.
                assertPixels(bitmap, Triple(width / 2, height * 2 / 5, Color.RED),
                    Triple(width / 2, height * 3 / 5, Color.GREEN), Triple(width / 5, height * 2 / 5, Color.BLUE))
                assertOpaque(bitmap)
            }
        }

        val noOp = InkMath.eraseBounded(mixed.strokes, .5f, .05f, .01f, 4f / 3f)
        assertSame(mixed.strokes, noOp.strokes)
        assertTrue(noOp.replacements.isEmpty())
        assertSame(mixed, mixed.withErasedStrokes(noOp))

        // The cut would create three total strokes, so capacity two refuses atomically.
        val refused = InkMath.eraseBounded(mixed.strokes, .25f, .4f, .02f, 4f / 3f, maxStrokes = 2)
        assertTrue(refused.capacityExceeded)
        assertSame(mixed.strokes, refused.strokes)
        assertTrue(refused.replacements.isEmpty())
        assertSame(mixed, mixed.withErasedStrokes(refused))

        val result = InkMath.eraseBounded(mixed.strokes, .25f, .4f, .02f, 4f / 3f)
        assertFalse(result.capacityExceeded)
        assertEquals(mixed.strokes, result.replacements.map { it.original })
        val fragments = result.replacements[0].fragments
        assertEquals(2, fragments.size)
        assertEquals(mixed.strokes[0].id, fragments[0].id)
        val fresh = requireNotNull(fragments[1].id)
        assertFalse(requireNotNull(mixed.frameShapeOrder).any { it.id == fresh })
        assertEquals(listOf(mixed.strokes[1]), result.replacements[1].fragments)
        val split = mixed.withErasedStrokes(result)
        val order = requireNotNull(mixed.frameShapeOrder)
        assertEquals(listOf(order[0], FrameShapeLayer(FrameShapeKind.INK, fresh), order[1], order[2]),
            split.frameShapeOrder)
        assertEquals(result.strokes, split.strokes)
        assertSame(mixed.strokes[1], split.strokes.last())
        render(split, source, File(directory, "split.png")).useBitmap { bitmap ->
            assertPixels(bitmap, Triple(160, 96, Color.RED), Triple(160, 144, Color.GREEN),
                Triple(64, 96, Color.BLUE), Triple(80, 96, Color.WHITE))
            assertOpaque(bitmap)
        }

        val before = EditDocument(creative = mixed)
        val after = before.copy(creative = split)
        val history = EditHistory().checkpoint(before, after)
        assertEquals(listOf(before), history.undo)
        val undone = requireNotNull(history.undo(after))
        assertEquals(before, undone.first)
        assertTrue(undone.second.undo.isEmpty())
        assertEquals(after, requireNotNull(undone.second.redo(undone.first)).first)
        assertEquals(after, EditDocumentCodec.decode(EditDocumentCodec.encode(after)))
    }

    @Test fun legacyClearRefusesMixedOrderAndRecoversAfterRemoval() = withSource { source, directory ->
        val clear = InkStroke(listOf(BrushPoint(.5f, .2f), BrushPoint(.5f, .8f)),
            thickness = .05f, erase = true)
        val plain = drawing().withStrokes(drawing().strokes + clear)
        val oldFrame = drawing().withFrame(RegularFrame(color = Color.YELLOW))
            .placeFrameBehind(0).bringFrameToFront()
        val front27 = oldFrame.withStrokes(oldFrame.strokes + clear)
        for ((index, legacy) in listOf(plain, front27).withIndex()) {
            val original = EditDocument(creative = legacy)
            val wire = EditDocumentCodec.encode(original)
            assertNull(legacy.placeShapeAboveInk(0, 0))
            assertEquals(wire, EditDocumentCodec.encode(original))
            assertEquals(original, EditDocumentCodec.decode(wire))
            assertTrue(legacy.strokes.all { it.id == null })
            render(legacy, source, File(directory, "clear-" + index + ".png")).useBitmap { bitmap ->
                // CLEAR still removes previously painted Shape, Ink and source pixels.
                assertPixels(bitmap, Triple(160, 96, Color.TRANSPARENT),
                    Triple(160, 144, Color.TRANSPARENT), Triple(64, 96, Color.BLUE))
            }
            val removed = legacy.withStrokes(legacy.strokes.filterNot { it.erase })
            val recovered = requireNotNull(removed.placeShapeAboveInk(0, 0)).value
            render(recovered, source, File(directory, "recover-" + index + ".png")).useBitmap { bitmap ->
                assertPixels(bitmap, Triple(160, 96, Color.RED), Triple(160, 144, Color.GREEN),
                    Triple(64, 96, Color.BLUE))
                assertOpaque(bitmap)
            }
            assertEquals(wire, EditDocumentCodec.encode(original))
        }
    }

    @Test fun inlineAndLateFramesKeepTextStickerAndCollageBounds() = withSource { source, directory ->
        val legacy = drawing().withFrame(RegularFrame(color = Color.YELLOW, width = .16f, inset = .1f))
            .placeFrameBehind(0)
        val inline = requireNotNull(legacy.placeShapeAboveInk(0, 0)).value
        assertEquals(listOf(FrameShapeKind.FRAME, FrameShapeKind.INK, FrameShapeKind.SHAPE, FrameShapeKind.INK),
            requireNotNull(inline.frameShapeOrder).map { it.kind })
        assertTrue(inline.frameIsInline)
        assertNull(inline.shapeInFrontOfFrame)
        val front = inline.bringFrameToFront()
        assertFalse(front.frameIsInline)
        assertEquals(inline.strokes, front.strokes)
        render(inline, source, File(directory, "inline.png")).useBitmap {
            assertPixels(it, Triple(36, 96, Color.BLUE))
        }
        render(front, source, File(directory, "front.png")).useBitmap {
            assertPixels(it, Triple(36, 96, Color.YELLOW))
        }

        val artworkFile = File(directory, "sticker.png")
        writeSolid(artworkFile, 16, 16, Color.CYAN)
        val artworkBytes = artworkFile.readBytes()
        val artwork = requireNotNull(BitmapFactory.decodeFile(artworkFile.path))
        try {
            val sticker = StickerOverlay(UUID.fromString("eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee"),
                RegularStickerRef("fixture", "aa"), digest(artworkBytes),
                x = .1125f, y = .6f, width = .1f, height = .1f)
            // This borrowed fixture-owned artwork tests compositing, not a provider/library lookup.
            val bitmaps = RegularStickerBitmaps { layer, check ->
                check()
                assertEquals(sticker, layer)
                artwork
            }
            val decorated = inline.copy(
                text = listOf(TextOverlay(content = "x", x = .1125f, y = .4f,
                    width = .1f, height = .1f, opacity = 0f, backdrop = TextBackdrop(Color.MAGENTA, 1f))),
                stickers = listOf(sticker)
            )
            render(decorated, source, File(directory, "text-ink.png"), stickers = bitmaps).useBitmap {
                assertPixels(it, Triple(36, 96, Color.MAGENTA), Triple(36, 144, Color.CYAN))
            }
            render(decorated.bringFrameToFront(), source, File(directory, "text-front.png"),
                stickers = bitmaps).useBitmap {
                assertPixels(it, Triple(36, 96, Color.YELLOW), Triple(36, 144, Color.YELLOW))
            }
            assertArrayEquals(artworkBytes, artworkFile.readBytes())
        } finally { artwork.recycle() }

        val sibling = File(directory, "sibling.png")
        val siblingColor = Color.rgb(70, 80, 90)
        writeSolid(sibling, 320, 240, siblingColor)
        val siblingBytes = sibling.readBytes()
        val selected = CollagePhoto("content://fixture/ink-order/selected",
            EditDocument(creative = inline), id = "ink-order-selected")
        val other = CollagePhoto("content://fixture/ink-order/sibling", id = "ink-order-sibling")
        for (mode in CollageCellMode.entries) {
            val collage = CollageDocument(listOf(selected, other), CollageLayout(
                template = CollageTemplate.SIDE_BY_SIDE, aspect = CollageAspect.LANDSCAPE,
                gap = 0f, margin = 0f, cornerRadius = 0f, border = 0f,
                background = CollageBackground.BLACK, cellMode = mode
            ))
            for ((name, creative) in listOf("inline" to inline, "front" to front)) {
                val document = collage.copy(photos = listOf(selected.copy(edits = EditDocument(creative = creative)), other))
                val raster = CollageRaster.renderWithLoader(document, 640, 360, preview = false) { photo, _, _ ->
                    val file = when (photo.id) {
                        selected.id -> {
                            assertEquals(document.photos[0], photo)
                            source
                        }
                        other.id -> {
                            assertEquals(other, photo)
                            sibling
                        }
                        else -> error("Unexpected tile identity")
                    }
                    requireNotNull(BitmapFactory.decodeFile(file.path))
                }
                decodedPng(raster, File(directory, mode.name.lowercase() + "-" + name + ".png")).useBitmap { bitmap ->
                    assertEquals(640, bitmap.width)
                    assertEquals(360, bitmap.height)
                    if (mode == CollageCellMode.FIT) {
                        // Left cell320x360: unchanged320x240 source at (0,60).
                        assertPixels(bitmap, Triple(160, 156, Color.RED), Triple(160, 204, Color.GREEN),
                            Triple(64, 156, Color.BLUE), Triple(36, 156, if (name == "inline") Color.BLUE else Color.YELLOW),
                            Triple(160, 20, Color.BLACK))
                    } else {
                        // Fill scales1.5 and crops80px left: source(86,96) maps to(49,144).
                        assertPixels(bitmap, Triple(160, 144, Color.RED), Triple(160, 216, Color.GREEN),
                            Triple(16, 144, Color.BLUE), Triple(49, 144, if (name == "inline") Color.BLUE else Color.YELLOW),
                            Triple(160, 20, Color.WHITE))
                    }
                    assertPixels(bitmap, Triple(480, 180, siblingColor))
                    assertOpaque(bitmap)
                }
                assertEquals(other, document.photos[1])
                assertArrayEquals(siblingBytes, sibling.readBytes())
            }
        }
    }

    private fun drawing() = CreativeDocument(
        shapes = listOf(ShapeOverlay(x = .5f, y = .5f, width = .4f, height = .5f,
            color = Color.RED, filled = true)),
        strokes = listOf(
            InkStroke(listOf(BrushPoint(.1f, .4f), BrushPoint(.9f, .4f)), Color.BLUE, .05f),
            InkStroke(listOf(BrushPoint(.1f, .6f), BrushPoint(.9f, .6f)), Color.GREEN, .05f)
        )
    )

    private fun render(
        creative: CreativeDocument, source: File, output: File, width: Int = 320, height: Int = 240,
        stickers: RegularStickerBitmaps? = null
    ): Bitmap {
        val original = requireNotNull(BitmapFactory.decodeFile(source.path))
        val scaled = try { Bitmap.createScaledBitmap(original, width, height, true) }
        catch (failure: Throwable) { original.recycle(); throw failure }
        val target = try { requireNotNull(scaled.copy(Bitmap.Config.ARGB_8888, true)) }
        finally {
            if (scaled !== original) scaled.recycle()
            original.recycle()
        }
        try { CreativeRaster.drawInto(target, creative, stickers, null) }
        catch (failure: Throwable) { target.recycle(); throw failure }
        return decodedPng(target, output)
    }

    private fun decodedPng(bitmap: Bitmap, output: File): Bitmap {
        val width = bitmap.width
        val height = bitmap.height
        try { output.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
        finally { bitmap.recycle() }
        val decoded = requireNotNull(BitmapFactory.decodeFile(output.path))
        try {
            assertEquals(width, decoded.width)
            assertEquals(height, decoded.height)
            return decoded
        } catch (failure: Throwable) {
            decoded.recycle()
            throw failure
        }
    }

    private fun assertPixels(bitmap: Bitmap, vararg probes: Triple<Int, Int, Int>) {
        for ((x, y, expected) in probes) assertEquals("pixel ($x,$y)", expected, bitmap.getPixel(x, y))
    }

    private fun assertOpaque(bitmap: Bitmap) {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        assertTrue(pixels.all { Color.alpha(it) == 255 })
    }

    private fun Bitmap.useBitmap(block: (Bitmap) -> Unit) {
        try { block(this) } finally { recycle() }
    }

    private fun writeSolid(file: File, width: Int, height: Int, color: Int) {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
    }

    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun withSource(block: (File, File) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "ink-order-").toFile()
        var failure: Throwable? = null
        try {
            val source = File(directory, "original.png")
            writeSolid(source, 320, 240, Color.WHITE)
            val originalBytes = source.readBytes()
            block(source, directory)
            assertArrayEquals(originalBytes, source.readBytes())
        } catch (problem: Throwable) {
            failure = problem
            throw problem
        } finally {
            val cleanup = runCatching { check(directory.deleteRecursively()) }.exceptionOrNull()
            if (cleanup != null) {
                val primary = failure
                if (primary == null) throw cleanup
                primary.addSuppressed(cleanup)
            }
        }
    }
}
