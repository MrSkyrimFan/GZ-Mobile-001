package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProColorRangeMask
import com.greenezone.gzphotoeditor.editor.ProColorRangeOperation
import com.greenezone.gzphotoeditor.editor.ProColorRangePick
import com.greenezone.gzphotoeditor.editor.ProColorRangeRefinement
import com.greenezone.gzphotoeditor.editor.ProColorRangeRefinementOperation
import com.greenezone.gzphotoeditor.editor.ProColorRangeSettings
import com.greenezone.gzphotoeditor.editor.ProDisplacement
import com.greenezone.gzphotoeditor.editor.ProDisplacementAxis
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProEffectBrightnessRange
import com.greenezone.gzphotoeditor.editor.ProEffectImageMaskTiles
import com.greenezone.gzphotoeditor.editor.ProEffectInstance
import com.greenezone.gzphotoeditor.editor.ProEffectMaskRange
import com.greenezone.gzphotoeditor.editor.ProEffectMaskReader
import com.greenezone.gzphotoeditor.editor.ProEffectRangeChannel
import com.greenezone.gzphotoeditor.editor.ProEffectStack
import com.greenezone.gzphotoeditor.editor.ProEffectTile
import com.greenezone.gzphotoeditor.editor.ProImageGeometry
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProMaskCoverage
import com.greenezone.gzphotoeditor.editor.ProMaskPoint
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProMaskStroke
import com.greenezone.gzphotoeditor.editor.ProMath
import com.greenezone.gzphotoeditor.editor.ProPaintedEffectMask
import com.greenezone.gzphotoeditor.editor.ProPaintedMask
import com.greenezone.gzphotoeditor.editor.ProPixelEffect
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProRaster
import com.greenezone.gzphotoeditor.editor.effectOwner
import com.greenezone.gzphotoeditor.editor.withNewLayerId
import java.util.UUID
import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProDisplaceRangeTest {
    @Test fun incomingRangesUsePreviousDestinationAndKeepPreStackMapForBothAxes() {
        for (axis in ProDisplacementAxis.entries) {
            // One-pixel gutter: horizontal tiles end at 511, vertical 127-row bands at 507.
            val seam = if (axis == ProDisplacementAxis.HORIZONTAL) 511 else 507
            val photo = sourcePhoto(axis) { along, _ -> if (along == seam) gray(128) else Color.BLACK }
            val threshold = ProEffectInstance(id(), ProPixelEffect.THRESHOLD, amount = .4f)
            val style = displacement(photo, amount = 1f / 16f)
            for (channel in ProEffectRangeChannel.entries) {
                val ranged = style.copy(brightnessRange = ProEffectBrightnessRange(200, 255, channel = channel))
                rendered(photo, listOf(threshold, ranged)) { result ->
                    // The preceding stage is white, but the map remains 128/255 of one pixel.
                    // Original-input or donor gating leaves white; using modified-map white gives black.
                    assertEquals("$axis $channel incoming destination", gray(127), photo.pixel(result, seam, 32))
                }
            }
            val ranged = style.copy(brightnessRange = ProEffectBrightnessRange(200, 255))
            rendered(photo, listOf(ranged, threshold)) { result ->
                assertEquals("moving the condition before Threshold", Color.WHITE, photo.pixel(result, seam, 32))
            }
            rendered(photo, listOf(threshold, style.copy(brightnessRange = ProEffectBrightnessRange(0, 100)))) { result ->
                assertEquals("black donor cannot admit a white destination", Color.WHITE, photo.pixel(result, seam, 32))
            }
        }
    }

    @Test fun copiedRefinedRangePaintAndStrengthStayAtDestinationThroughBothAxesAndPreview() {
        for (axis in ProDisplacementAxis.entries) {
            // Sixteen-pixel gutter: the final destination in a horizontal/vertical output tile.
            val seam = if (axis == ProDisplacementAxis.HORIZONTAL) 511 else 447
            val photo = sourcePhoto(axis) { along, _ ->
                when (along) {
                    seam -> Color.RED
                    seam + 3, seam + 4 -> Color.GREEN
                    else -> Color.BLACK
                }
            }
            val style = displacement(photo).copy(strength = 128,
                brightnessRange = ProEffectBrightnessRange(200, 255, channel = ProEffectRangeChannel.RED))
            val (photoMask, copied) = copiedRange(photo, style, seam, 64)
            assertEquals(128, requireNotNull(photoMask.colorRange).selectedPixels)
            val painted = copied.copy(coverage = ProMaskCoverage(listOf(
                ProMaskStroke(listOf(photo.point(seam, 32)), .03f, 0),
                ProMaskStroke(listOf(photo.point(seam, 96)), .03f, 255)
            )))
            val effect = style.copy(maskId = painted.id, paintedMask = painted)
            rendered(photo, listOf(effect), photoMask) { result ->
                // Feather(1) of one selected column/row is 128 at its center, zero at either donor.
                // Paint is applied after that base: conceal=0, untouched=128, reveal=255.
                assertEquals(Color.RED, photo.pixel(result, seam, 32))
                assertEquals(Color.rgb(191, 64, 0), photo.pixel(result, seam, 64))
                assertEquals(Color.rgb(127, 128, 0), photo.pixel(result, seam, 96))
            }
            val soft = effect.copy(brightnessRange =
                ProEffectBrightnessRange(200, 239, 32, ProEffectRangeChannel.RED))
            rendered(photo, listOf(soft), photoMask) { result ->
                // Red=255 is 16 outside the range: range128 × mask128 × strength128.
                assertEquals(Color.rgb(223, 32, 0), photo.pixel(result, seam, 64))
                assertEquals(Color.rgb(191, 64, 0), photo.pixel(result, seam, 96))
            }
            rendered(photo, listOf(effect.copy(brightnessRange = null)), photoMask) { result ->
                assertEquals("copied base works independently of an incoming range",
                    Color.rgb(191, 64, 0), photo.pixel(result, seam, 64))
            }
            val invert = ProEffectInstance(id(), ProPixelEffect.INVERT)
            rendered(photo, listOf(effect, invert), photoMask) { result ->
                assertEquals("conceal belongs only to Displacement", Color.CYAN, photo.pixel(result, seam, 32))
                assertEquals(Color.rgb(64, 191, 255), photo.pixel(result, seam, 64))
            }
            rendered(photo, listOf(invert, effect), photoMask) { result ->
                assertEquals("incoming cyan fails Red, despite the original red", Color.CYAN,
                    photo.pixel(result, seam, 64))
            }
            val green = effect.copy(brightnessRange =
                ProEffectBrightnessRange(200, 255, channel = ProEffectRangeChannel.GREEN))
            rendered(photo, listOf(invert, green), photoMask) { result ->
                // Incoming cyan passes Green; displaced magenta does not. The copied original mask stays put.
                assertEquals(Color.rgb(64, 191, 255), photo.pixel(result, seam, 64))
            }
            assertEquals(copied.refinedRange, painted.refinedRange)
            assertEquals(ProColorRangeRefinement(ProColorRangeRefinementOperation.FEATHER, 1),
                photoMask.colorRangeRefinement)

            val scaled = sourcePhoto(axis) { along, _ ->
                when (along) {
                    in 480..500 -> Color.RED
                    in 502..506 -> Color.GREEN
                    else -> Color.BLACK
                }
            }
            val scaledStyle = displacement(scaled).copy(brightnessRange =
                ProEffectBrightnessRange(200, 255, channel = ProEffectRangeChannel.RED))
            val (scaledPhotoMask, scaledMask) = copiedRange(scaled, scaledStyle, 490, 64)
            val scaledEffect = scaledStyle.copy(maskId = scaledMask.id, paintedMask = scaledMask)
            rendered(scaled, listOf(scaledEffect), scaledPhotoMask) { result ->
                // Native edge coverage is 191. Both 3.4016px donor taps are green.
                assertEquals(Color.rgb(64, 191, 0), scaled.pixel(result, 500, 64))
            }
            rendered(scaled, listOf(scaledEffect), scaledPhotoMask, scale = 2) { result ->
                // The preview center lies between source coverages 191 and 64, giving 128.
                // Native distance16 becomes8 preview pixels; both donor taps still land on green.
                assertEquals(Color.rgb(127, 128, 0), scaled.pixel(result, 250, 32))
            }
        }
    }

    @Test fun copiedMaskBudgetAndReaderFailuresRecoverWithoutChangingSourceOrAlpha() {
        val photo = sourcePhoto(ProDisplacementAxis.HORIZONTAL, longEdge = 16, shortEdge = 12) { along, across ->
            when (along) {
                4 -> Color.argb(when (across) { 1 -> 0; 3 -> 128; else -> 255 }, 255, 0, 0)
                7, 8 -> if (across == 5) 0x0000ff00 else Color.GREEN
                else -> Color.BLACK
            }
        }
        val style = displacement(photo).copy(strength = 128,
            brightnessRange = ProEffectBrightnessRange(200, 255, channel = ProEffectRangeChannel.RED))
        val (photoMask, mask) = copiedRange(photo, style, 4, 8)
        val effect = style.copy(maskId = mask.id, paintedMask = mask)
        val stack = ProEffectStack(requireNotNull(photo.layer.effectOwner()), listOf(effect))
        val layer = photo.layer.copy(paintedMask = photoMask, effectStack = stack)
        val sampler = requireNotNull(stack.samplerFor(stack.owner))
        val tile = ProEffectTile(0, 0, photo.size.width, photo.size.height)
        val original = photo.pixels.copyOf()
        val sentinel = 0x12345678
        val output = IntArray(tile.pixelCount + 3) { sentinel }
        val untouched = output.copyOf()
        fun fill(reader: ProEffectMaskReader?) =
            sampler.fillImage(tile, photo.pixels, output, reader, null, {}, 1f)

        assertFalse(fill(null))
        assertArrayEquals(untouched, output)
        assertFalse(fill(ProEffectMaskReader { _, _, _, _, coverage -> coverage.fill(256); true }))
        assertArrayEquals(untouched, output)

        var cancelMask = true
        var calls = 0
        val reader = ProEffectImageMaskTiles(stack, layer, photo.size, photo.size.width, photo.size.height, photo.size) {
            if (cancelMask && ++calls == 5) throw CancellationException("copied range refinement cancelled")
        }
        val failure = runCatching { fill(reader) }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertEquals(5, calls)
        assertArrayEquals(untouched, output)
        assertArrayEquals(original, photo.pixels)

        cancelMask = false
        assertTrue(fill(reader))
        assertEquals("transparent destination retains its hidden red", 0x00ff0000, output[photo.index(4, 1)])
        assertEquals(Color.argb(128, 191, 64, 0), output[photo.index(4, 3)])
        assertEquals(Color.rgb(191, 64, 0), output[photo.index(4, 7)])
        assertEquals("transparent green donors fall back to the destination", Color.RED, output[photo.index(4, 5)])
        assertTrue(output.takeLast(3).all { it == sentinel })
        assertArrayEquals(original, photo.pixels)

        // A copied source plane consumes its own share of the existing 3,000,000-sample document budget.
        // These metadata-only records allocate packed selection bits, not full image pixels.
        assertTrue(ProMath.valid(budgetDocument(1500)))
        val over = budgetDocument(1501)
        assertFalse(ProMath.valid(over))
        val overLayer = over.layers.single()
        val overStack = requireNotNull(overLayer.effectStack)
        val overEffect = overStack.effects.single()
        val withoutCopy = overEffect.copy(paintedMask =
            requireNotNull(overEffect.paintedMask).copy(refinedRange = null))
        val recovered = over.copy(layers = listOf(overLayer.copy(effectStack =
            ProEffectStack(overStack.owner, listOf(withoutCopy)))))
        assertTrue("refusing the extra copied base leaves the existing range and photo mask admissible",
            ProMath.valid(recovered))
        assertEquals(overLayer.paintedMask, recovered.layers.single().paintedMask)
        assertEquals(overEffect.brightnessRange, recovered.layers.single().effectStack?.effects?.single()?.brightnessRange)
    }

    private data class Photo(
        val axis: ProDisplacementAxis, val size: ProPixelSize, val layer: ProLayer,
        val source: ProMaskSourceRef, val pixels: IntArray
    ) {
        fun index(along: Int, across: Int): Int =
            if (axis == ProDisplacementAxis.HORIZONTAL) across * size.width + along else along * size.width + across

        fun point(along: Int, across: Int): ProMaskPoint =
            if (axis == ProDisplacementAxis.HORIZONTAL)
                ProMaskPoint((along + .5f) / size.width, (across + .5f) / size.height)
            else ProMaskPoint((across + .5f) / size.width, (along + .5f) / size.height)

        fun pixel(bitmap: Bitmap, along: Int, across: Int): Int =
            if (axis == ProDisplacementAxis.HORIZONTAL) bitmap.getPixel(along, across) else bitmap.getPixel(across, along)
    }

    private fun sourcePhoto(
        axis: ProDisplacementAxis, longEdge: Int = 1040, shortEdge: Int = 128,
        pixel: (Int, Int) -> Int
    ): Photo {
        val size = if (axis == ProDisplacementAxis.HORIZONTAL) ProPixelSize(longEdge, shortEdge)
            else ProPixelSize(shortEdge, longEdge)
        val layer = ProImageGeometry.recordImport(
            ProLayer("content://fixture/displacement-range").withNewLayerId(), size)
        val pixels = IntArray(size.pixelCount.toInt()) { index ->
            val x = index % size.width
            val y = index / size.width
            if (axis == ProDisplacementAxis.HORIZONTAL) pixel(x, y) else pixel(y, x)
        }
        return Photo(axis, size, layer, ProMaskSourceRef("c".repeat(64), 42L, size), pixels)
    }

    private fun displacement(photo: Photo, amount: Float = 1f) = ProEffectInstance(
        id(), ProPixelEffect.NONE, amount = amount,
        displacement = ProDisplacement(requireNotNull(photo.layer.nativePlacementId), photo.source, photo.axis))

    private fun copiedRange(
        photo: Photo, effect: ProEffectInstance, along: Int, across: Int
    ): Pair<ProPaintedMask, ProPaintedEffectMask> {
        val index = photo.index(along, across)
        val selection = ProColorRangeMask.build(photo.size, photo.pixels, ProColorRangeSettings(tolerance = 0),
            listOf(ProColorRangePick(index % photo.size.width, index / photo.size.width, ProColorRangeOperation.ADD))) {}
        val refinement = ProColorRangeRefinement(ProColorRangeRefinementOperation.FEATHER, 1)
        val layerId = requireNotNull(photo.layer.layerId)
        val placement = requireNotNull(photo.layer.nativePlacementId)
        val photoMask = ProPaintedMask(id(), layerId, placement, photo.source, enabled = false,
            colorRange = selection, colorRangeRefinement = refinement)
        val copied = ProPaintedEffectMask(id(), effect.id, layerId, placement, photo.source,
            refinedRange = ProEffectMaskRange(requireNotNull(photoMask.colorRange),
                requireNotNull(photoMask.colorRangeRefinement)))
        return photoMask to copied
    }

    private fun rendered(
        photo: Photo, effects: List<ProEffectInstance>, photoMask: ProPaintedMask? = null,
        scale: Int = 1, check: (Bitmap) -> Unit
    ) {
        val stack = ProEffectStack(requireNotNull(photo.layer.effectOwner()), effects)
        val document = ProDocument(listOf(photo.layer.copy(paintedMask = photoMask, effectStack = stack)),
            background = ProBackground.TRANSPARENT, canvasSize = photo.size)
        val width = photo.size.width / scale
        val height = photo.size.height / scale
        val output = ProRaster.renderWithLoader(document, width, height, preview = scale != 1) { _, _, _ ->
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
                val decoded = IntArray(width * height) { index ->
                    photo.pixels[(index / width * scale) * photo.size.width + index % width * scale]
                }
                bitmap.setPixels(decoded, 0, width, 0, 0, width, height)
            }
        }
        try {
            assertEquals(width, output.width)
            assertEquals(height, output.height)
            check(output)
        } finally { output.recycle() }
    }

    private fun budgetDocument(width: Int): ProDocument {
        val size = ProPixelSize(width, 1000)
        val layer = ProImageGeometry.recordImport(
            ProLayer("content://fixture/displacement-range-budget").withNewLayerId(), size)
        val source = ProMaskSourceRef("d".repeat(64), 42L, size)
        val selection = ProColorRangeMask(size, ProColorRangeSettings(tolerance = 0),
            listOf(ProColorRangePick(0, 0, ProColorRangeOperation.ADD)),
            ByteArray(ProColorRangeMask.byteCount(size)).apply { this[0] = 1 })
        val refinement = ProColorRangeRefinement(ProColorRangeRefinementOperation.FEATHER, 1)
        val layerId = requireNotNull(layer.layerId)
        val placement = requireNotNull(layer.nativePlacementId)
        val effectId = id()
        val photoMask = ProPaintedMask(id(), layerId, placement, source, enabled = false,
            colorRange = selection, colorRangeRefinement = refinement)
        val mask = ProPaintedEffectMask(id(), effectId, layerId, placement, source,
            refinedRange = ProEffectMaskRange(selection, refinement))
        val effect = ProEffectInstance(effectId, ProPixelEffect.NONE, maskId = mask.id, paintedMask = mask,
            displacement = ProDisplacement(placement, source), brightnessRange = ProEffectBrightnessRange(200, 255))
        return ProDocument(listOf(layer.copy(paintedMask = photoMask,
            effectStack = ProEffectStack(requireNotNull(layer.effectOwner()), listOf(effect)))),
            background = ProBackground.TRANSPARENT, canvasSize = size)
    }

    private fun id(): String = UUID.randomUUID().toString()
    private fun gray(value: Int): Int = Color.rgb(value, value, value)
}
