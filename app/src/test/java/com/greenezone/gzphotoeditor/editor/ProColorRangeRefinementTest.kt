package com.greenezone.gzphotoeditor.editor

import java.util.concurrent.CancellationException
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class ProColorRangeRefinementTest {
    private val sample = ProColorRangePick(0, 0, ProColorRangeOperation.ADD)

    private fun mask(size: ProPixelSize, selected: (Int, Int) -> Boolean): ProColorRangeMask {
        val bits = ByteArray(ProColorRangeMask.byteCount(size))
        for (y in 0 until size.height) for (x in 0 until size.width) {
            if (!selected(x, y)) continue
            val index = y * size.width + x
            bits[index / 8] = (bits[index / 8].toInt() or (1 shl (index % 8))).toByte()
        }
        return ProColorRangeMask(size, ProColorRangeSettings(), listOf(sample), bits)
    }

    private fun lattice(size: ProPixelSize, width: Int = size.width, height: Int, row: Int = 0) =
        ProMaskRegion(width, height, .5 / size.width, .5 / size.height, 1.0 / size.width, 0.0,
            0.0, 1.0 / size.height, rowOffset = row)

    @Test fun allOperationsAgreeWithIndependentDiskAndTentOraclesAcrossBothTileSeams() {
        val size = ProPixelSize(257, 137)
        fun selected(x: Int, y: Int): Boolean = x in 0 until size.width && y in 0 until size.height &&
            ((x in 125..131 && (y in 0..5 || y in 124..131)) || (x in 251..256 && y in 132..136)) &&
            !(x == 128 && y == 128)
        val original = mask(size, ::selected)
        val originalBits = original.copyCoverage()
        val radius = 3
        fun expected(op: ProColorRangeRefinementOperation, x: Int, y: Int): Int {
            var any = false
            var all = true
            var weighted = 0
            var scale = 0
            for (dy in -radius..radius) for (dx in -radius..radius) {
                val hit = selected(x + dx, y + dy)
                if (dx * dx + dy * dy <= radius * radius) {
                    any = any || hit
                    all = all && hit
                }
                val weight = (radius + 1 - abs(dx)) * (radius + 1 - abs(dy))
                scale += weight
                if (hit) weighted += 255 * weight
            }
            return when (op) {
                ProColorRangeRefinementOperation.GROW -> if (any) 255 else 0
                ProColorRangeRefinementOperation.SHRINK -> if (all) 255 else 0
                ProColorRangeRefinementOperation.FEATHER -> (weighted + scale / 2) / scale
            }
        }

        for (operation in ProColorRangeRefinementOperation.entries) {
            val resolved = ProColorRangeRefinedCoverage.build(original, ProColorRangeRefinement(operation, radius)) {}
            for (row in 0 until size.height step 11) {
                val height = minOf(11, size.height - row)
                val values = IntArray(size.width * height)
                resolved.write(lattice(size, height = height, row = row), values) {}
                for (dy in 0 until height) for (x in 0 until size.width) {
                    assertEquals("$operation at ($x,${row + dy})", expected(operation, x, row + dy),
                        values[dy * size.width + x])
                }
            }
        }
        assertArrayEquals(originalBits, original.copyCoverage())
        assertEquals(listOf(sample), original.picks)
    }

    @Test fun featherProjectsSourcePixelCentersAndInterpolatesBetweenThemWithZeroOutside() {
        val size = ProPixelSize(2, 2)
        val original = mask(size) { x, y -> x == 0 && y == 0 }
        val resolved = ProColorRangeRefinedCoverage.build(original,
            ProColorRangeRefinement(ProColorRangeRefinementOperation.FEATHER, 1)) {}
        val grid = IntArray(4)
        resolved.write(lattice(size, height = 2), grid) {}
        assertArrayEquals(intArrayOf(64, 32, 32, 16), grid)
        val crossing = IntArray(5)
        resolved.write(ProMaskRegion(5, 1, -.25, .25, .25, 0.0, 0.0, .5), crossing) {}
        assertArrayEquals(intArrayOf(0, 64, 64, 48, 32), crossing)
        val outside = IntArray(2)
        resolved.write(ProMaskRegion(2, 1, 1.0, .25, .25, 0.0, 0.0, .5), outside) {}
        assertArrayEquals(intArrayOf(0, 0), outside)
    }

    @Test fun retainedPaintAppliesAfterRefinementInsteadOfBeingBlurredWithTheOriginalBits() {
        val size = ProPixelSize(2, 2)
        val original = mask(size) { x, y -> x == 0 && y == 0 }
        val region = lattice(size, height = 2)
        val values = IntArray(4)
        ProColorRangeRefinedCoverage.build(original, ProColorRangeRefinement(ProColorRangeRefinementOperation.FEATHER, 1)) {}
            .write(region, values) {}
        val paint = ProMaskCoverage(listOf(ProMaskStroke(listOf(ProMaskPoint(.25f, .25f)), .2f, 40)))
        paint.sampler(size.width, size.height).apply(region, values) {}
        assertArrayEquals(intArrayOf(40, 32, 32, 16), values)
        assertEquals(1, original.selectedPixels)
    }

    @Test fun rejectsUnsupportedSourceBudgetAndCancellationDoesNotAlterTheMaster() {
        val startOfNewTier = ProPixelSize(512, 513)
        assertFalse(ProColorRangeRefinement.supports(startOfNewTier, allowLargeSource = false))
        assertTrue(ProColorRangeRefinement.supports(startOfNewTier))
        assertTrue(ProColorRangeRefinement.supports(ProPixelSize(2_000, 1_500)))
        assertFalse(ProColorRangeRefinement.supports(ProPixelSize(2_000, 1_501)))
        val operation = ProColorRangeRefinementOperation.GROW
        assertThrows(IllegalArgumentException::class.java) { ProColorRangeRefinement(operation, 0) }
        assertThrows(IllegalArgumentException::class.java) { ProColorRangeRefinement(operation, 9) }
        val original = mask(ProPixelSize(133, 131)) { x, y -> x in 58..66 && y in 62..70 }
        val bitsBefore = original.copyCoverage()
        var checks = 0
        assertThrows(CancellationException::class.java) {
            ProColorRangeRefinedCoverage.build(original, ProColorRangeRefinement(operation, 8)) {
                if (++checks == 17) throw CancellationException("fixture cancellation")
            }
        }
        assertEquals(17, checks)
        assertArrayEquals(bitsBefore, original.copyCoverage())
        assertEquals(81, original.selectedPixels)
    }
}
