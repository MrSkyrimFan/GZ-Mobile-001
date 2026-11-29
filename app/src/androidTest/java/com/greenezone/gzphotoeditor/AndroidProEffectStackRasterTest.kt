package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.ProEffectBrightnessRange
import com.greenezone.gzphotoeditor.editor.ProEffectRangeChannel
import com.greenezone.gzphotoeditor.editor.ProEffectInstance
import com.greenezone.gzphotoeditor.editor.ProEffectMaskReader
import com.greenezone.gzphotoeditor.editor.ProEffectOwner
import com.greenezone.gzphotoeditor.editor.ProEffectRaster
import com.greenezone.gzphotoeditor.editor.ProEffectScope
import com.greenezone.gzphotoeditor.editor.ProEffectStack
import com.greenezone.gzphotoeditor.editor.ProEffectStackSampler
import com.greenezone.gzphotoeditor.editor.ProEffectTile
import com.greenezone.gzphotoeditor.editor.ProPixelEffect
import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProEffectStackRasterTest {
    private val owner = ProEffectOwner(ProEffectScope.ADJUSTMENT_LAYER, id(1))
    private val invert = ProEffectInstance(id(2), ProPixelEffect.INVERT)
    private val threshold = ProEffectInstance(id(3), ProPixelEffect.THRESHOLD, amount = .75f)

    @Test
    fun anActualReorderChangesKnownPixelsWhilePreservingEveryOriginalAlpha() {
        val initial = ProEffectStack(owner, listOf(invert, threshold))
        val moved = checkNotNull(initial.moveBefore(threshold.id, invert.id))
        val pixels = intArrayOf(0xff8c8c8c.toInt(), 0x408c8c8c, 0x008c8c8c, 0x01ffffff)
        val source = pixels.copyOf()
        val a = render(initial, pixels, ProEffectTile(0, 0, 4, 1))
        val b = render(moved, pixels, ProEffectTile(0, 0, 4, 1))
        assertArrayEquals(intArrayOf(0xff000000.toInt(), 0x40000000, 0x008c8c8c, 0x01000000), a)
        assertArrayEquals(intArrayOf(0xffffffff.toInt(), 0x40ffffff, 0x008c8c8c, 0x01000000), b)
        assertArrayEquals(source, pixels)
    }

    @Test
    fun effectStrengthTimesOwnedCoverageHasKnownStraightColorAndDoesNotApplyDisabledEffects() {
        val masked = invert.copy(strength = 128, maskId = id(5))
        val stack = ProEffectStack(owner, listOf(
            masked, threshold.copy(enabled = false, maskId = id(6)), invert.copy(id = id(7), strength = 0)
        ))
        val tile = ProEffectTile(10, 7, 4, 1)
        var reads = 0
        val reader = ProEffectMaskReader { actualOwner, effectId, maskId, location, coverage ->
            assertEquals(owner, actualOwner)
            assertEquals(masked.id, effectId)
            assertEquals(masked.maskId, maskId)
            assertEquals(tile, location)
            reads++
            intArrayOf(0, 255, 128, 64).copyInto(coverage)
            true
        }
        val source = intArrayOf(0xff000000.toInt(), 0x66000000, 0x66000000, 0x01000000, 0x11223344)
        val pixels = source.copyOf()
        assertTrue(sampler(stack).fill(tile, pixels, pixels, reader))
        assertEquals(1, reads)
        assertArrayEquals(intArrayOf(0xff000000.toInt(), 0x66808080, 0x66404040, 0x01202020, 0x11223344), pixels)
        assertEquals(0x66000000, source[1])
    }

    @Test
    fun eachSingleOpaqueStyleMatchesTheUnchangedLegacyBitmapRasterExactly() {
        val pixels = intArrayOf(
            0xff000000.toInt(), 0xffb7a121.toInt(), 0xff625f62.toInt(),
            0xff157cdb.toInt(), 0xffa47f7d.toInt(), 0xffffffff.toInt()
        )
        val bitmap = Bitmap.createBitmap(pixels, 3, 2, Bitmap.Config.ARGB_8888)
        val tile = ProEffectTile(0, 0, 3, 2)
        try {
            for (kind in ProPixelEffect.entries.filter { it != ProPixelEffect.NONE }) {
                for (amount in listOf(0f, .41f, 1f)) {
                    val old = ProEffectRaster.render(bitmap, kind, amount)
                    try {
                        val expected = IntArray(tile.pixelCount)
                        old.getPixels(expected, 0, 3, 0, 0, 3, 2)
                        val effect = ProEffectInstance(id(10), kind, amount)
                        assertArrayEquals(kind.name + " amount " + amount, expected,
                            render(ProEffectStack(owner, listOf(effect)), pixels, tile))
                    } finally {
                        if (old !== bitmap) old.recycle()
                    }
                }
            }
            val original = IntArray(tile.pixelCount)
            bitmap.getPixels(original, 0, 3, 0, 0, 3, 2)
            assertArrayEquals(pixels, original)
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun oddTileCutsReplayTheSameGlobalMasksAndOrderedRgb() {
        val maskedInvert = invert.copy(strength = 196, maskId = id(11))
        val maskedPosterize = ProEffectInstance(id(12), ProPixelEffect.POSTERIZE, .42f, 174, maskId = id(13))
        val stack = ProEffectStack(owner, listOf(maskedInvert, maskedPosterize))
        val width = 7
        val height = 5
        val source = IntArray(width * height) { index ->
            ((index * 9 and 255) shl 24) or ((index * 17 and 255) shl 16) or
                ((index * 31 and 255) shl 8) or (index * 43 and 255)
        }
        val reader = ProEffectMaskReader { actualOwner, effectId, maskId, tile, data ->
            assertEquals(owner, actualOwner)
            assertEquals(if (effectId == maskedInvert.id) maskedInvert.maskId else maskedPosterize.maskId, maskId)
            val factor = if (effectId == maskedInvert.id) 41 else 29
            for (row in 0 until tile.height) {
                for (col in 0 until tile.width) {
                    data[row * tile.width + col] = ((tile.left + col) * factor + (tile.top + row) * 53) and 255
                }
            }
            true
        }
        val expected = render(stack, source, ProEffectTile(0, 0, width, height), reader)
        assertTrue(expected.indices.any { expected[it] != source[it] })
        val result = IntArray(width * height)
        val sampler = sampler(stack)
        for (tile in listOf(ProEffectTile(0, 0, 2, 5), ProEffectTile(2, 0, 5, 3), ProEffectTile(2, 3, 5, 2))) {
            val input = IntArray(tile.pixelCount)
            for (row in 0 until tile.height) {
                val offset = (tile.top + row) * width + tile.left
                source.copyInto(input, row * tile.width, offset, offset + tile.width)
            }
            assertTrue(sampler.fill(tile, input, input, reader))
            for (row in 0 until tile.height) {
                val offset = row * tile.width
                input.copyInto(result, (tile.top + row) * width + tile.left, offset, offset + tile.width)
            }
        }
        assertArrayEquals(expected, result)
    }

    @Test
    fun missingPartialInvalidAndCancelledSecondEffectLeaveWholeOutputUntouched() {
        val stack = ProEffectStack(owner, listOf(invert, threshold.copy(maskId = id(8))))
        val tile = ProEffectTile(0, 0, 2, 2)
        val original = IntArray(tile.pixelCount) { 0xff000000.toInt() }
        val sentinel = IntArray(tile.pixelCount + 1) { 0x12345678 }
        val sampler = sampler(stack)
        val out = sentinel.copyOf()
        assertFalse(sampler.fill(tile, original, out))
        val partial = ProEffectMaskReader { _, _, _, _, data ->
            data[0] = 255
            true
        }
        assertFalse(sampler.fill(tile, original, out, partial))
        val invalid = ProEffectMaskReader { _, _, _, _, data ->
            data.fill(256)
            true
        }
        assertFalse(sampler.fill(tile, original, out, invalid))
        assertArrayEquals(sentinel, out)
        var readSecond = false
        val valid = ProEffectMaskReader { _, _, _, _, data ->
            data.fill(255)
            readSecond = true
            true
        }
        try {
            sampler.fill(tile, original, out, valid) {
                if (readSecond) throw CancellationException()
            }
            fail("Expected cancellation after the preceding effect had run")
        } catch (_: CancellationException) {
            assertTrue(readSecond)
            assertArrayEquals(sentinel, out)
        }
        assertTrue(sampler.fill(tile, original, out, valid))
        assertArrayEquals(intArrayOf(
            0xffffffff.toInt(), 0xffffffff.toInt(), 0xffffffff.toInt(), 0xffffffff.toInt(), 0x12345678
        ), out)
    }

    @Test
    fun conditionUsesThePreviousStraightPixelAndMultipliesExistingCoverageOnce() {
        val conditional = invert.copy(id = id(8), strength = 128, maskId = id(9),
            brightnessRange = ProEffectBrightnessRange(96, 160, 32))
        val stack = ProEffectStack(owner, listOf(invert, conditional))
        fun gray(value: Int, alpha: Int = 255) = (alpha shl 24) or (value shl 16) or (value shl 8) or value
        val original = intArrayOf(gray(175, 64), gray(96), gray(32), gray(175, 0))
        val read = ProEffectMaskReader { actualOwner, effect, mask, _, output ->
            assertEquals(owner, actualOwner)
            assertEquals(conditional.id, effect)
            assertEquals(conditional.maskId, mask)
            output.fill(128)
            true
        }
        val tile = ProEffectTile(0, 0, 4, 1)
        val result = render(stack, original, tile, read)
        // 175 is inverted to 80. The range contributes 128/255, mask is 128/255,
        // and strength is 128/255, so the second invert adds 12 to straight gray 80.
        assertArrayEquals(intArrayOf(gray(92, 64), gray(143), gray(223), gray(175, 0)), result)
        val reordered = requireNotNull(stack.moveBefore(conditional.id, invert.id))
        assertEquals(gray(93, 64), render(reordered, original, tile, read)[0])
        assertEquals(gray(175, 64), original[0])
    }

    @Test
    fun selectedRedChannelUsesOrderedStraightInputAndExistingPaintedCoverageExactlyOnce() {
        val red = 0xffc80000.toInt()
        val green = 0xff003c00.toInt()
        val partialRed = 0x80c80000.toInt()
        val transparentRed = 0x00c80000
        val conditional = invert.copy(id = id(8), strength = 128, maskId = id(9),
            brightnessRange = ProEffectBrightnessRange(160, 255, channel = ProEffectRangeChannel.RED))
        val stack = ProEffectStack(owner, listOf(invert, conditional))
        val reader = ProEffectMaskReader { actualOwner, effect, mask, _, alpha ->
            assertEquals(owner, actualOwner)
            assertEquals(conditional.id, effect)
            assertEquals(conditional.maskId, mask)
            alpha.fill(128)
            true
        }
        val tile = ProEffectTile(0, 0, 4, 1)
        val source = intArrayOf(red, green, partialRed, transparentRed)
        val originalOrder = render(stack, source, tile, reader)
        assertArrayEquals(intArrayOf(0xff37ffff.toInt(), 0xffbfa1bf.toInt(), 0x8037ffff.toInt(), transparentRed),
            originalOrder)
        val changed = render(requireNotNull(stack.moveBefore(conditional.id, invert.id)), source, tile, reader)
        assertArrayEquals(intArrayOf(0xff5cbfbf.toInt(), 0xffffc3ff.toInt(), 0x805cbfbf.toInt(), transparentRed),
            changed)
    }

    private fun sampler(stack: ProEffectStack): ProEffectStackSampler = checkNotNull(stack.samplerFor(owner))

    private fun render(
        stack: ProEffectStack,
        pixels: IntArray,
        tile: ProEffectTile,
        masks: ProEffectMaskReader? = null
    ): IntArray = IntArray(tile.pixelCount).also { assertTrue(sampler(stack).fill(tile, pixels, it, masks)) }

    private fun id(value: Int): String = "79000000-0000-4000-8000-" + value.toString().padStart(12, '0')
}
