package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class ProColorRangeSetOperationsTest {
    private val size = ProPixelSize(7, 1)
    private val source = intArrayOf(gray(32), gray(102), gray(175), gray(102), 0, gray(32), gray(102, 128))
    private val connected = ProColorRangeSettings(32, ProSampledSelectionMetric.LUMINANCE,
        ProSampledSelectionMode.CONTIGUOUS)
    private val picks = listOf(
        ProColorRangePick(0, 0, ProColorRangeOperation.ADD),
        ProColorRangePick(2, 0, ProColorRangeOperation.INTERSECT),
        ProColorRangePick(6, 0, ProColorRangeOperation.ADD)
    )

    @Test fun intersectionIsOrderedAndInverseLeavesTransparentAndPaddingBitsClear() {
        val intersection = ProColorRangeMask.build(size, source, connected, picks.take(2)) {}
        assertArrayEquals(byteArrayOf(0x02), intersection.copyCoverage())
        assertEquals(1, intersection.selectedPixels)
        val combined = ProColorRangeMask.build(size, source, connected, picks) {}
        assertArrayEquals(byteArrayOf(0x62), combined.copyCoverage())
        val inverse = ProColorRangeMask.build(size, source, connected.copy(inverted = true), picks) {}
        assertArrayEquals(byteArrayOf(0x0d), inverse.copyCoverage())
        assertEquals(3, inverse.selectedPixels)
        assertTrue(inverse.usesSetOperations)
        val projected = IntArray(9)
        inverse.write(ProMaskRegion(9, 1, -.5 / 7, .5, 1.0 / 7, 0.0, 0.0, 1.0), projected) {}
        assertArrayEquals(intArrayOf(0, 255, 0, 255, 255, 0, 0, 0, 0), projected)
    }

    @Test fun cancellationDuringInversionLeavesTheOriginalSourceIntact() {
        val before = source.copyOf()
        var nonInvertedChecks = 0
        ProColorRangeMask.build(size, source, connected, picks) { nonInvertedChecks++ }
        var checks = 0
        assertThrows(CancellationException::class.java) {
            ProColorRangeMask.build(size, source, connected.copy(inverted = true), picks) {
                if (++checks == nonInvertedChecks) throw CancellationException()
            }
        }
        assertEquals(nonInvertedChecks, checks)
        assertArrayEquals(before, source)
    }

    private fun gray(value: Int, alpha: Int = 255): Int =
        (alpha shl 24) or (value shl 16) or (value shl 8) or value
}
