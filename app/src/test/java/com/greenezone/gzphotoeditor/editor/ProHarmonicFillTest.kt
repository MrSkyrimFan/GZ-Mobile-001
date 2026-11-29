package com.greenezone.gzphotoeditor.editor

import java.util.concurrent.CancellationException
import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProHarmonicFillTest {
    @Test
    fun affineBoundaryReconstructsMarkedInteriorWithoutTouchingOriginalOrUnmarkedCells() {
        val width = 11
        val height = 10
        fun expected(index: Int): Int {
            val x = index % width
            val y = index / width
            return -0x1000000 or ((40 + 3 * x + 2 * y) shl 16) or ((70 + 2 * x + 4 * y) shl 8) or 130
        }
        val mask = IntArray(width * height) { index ->
            if (index % width in 3..7 && index / width in 2..7) 255 else 0
        }
        val source = IntArray(mask.size) { if (mask[it] == 0) expected(it) else 0xffff0000.toInt() }
        source[0] = 0
        val original = source.copyOf()
        val result = requireNotNull(ProHarmonicFill.apply(width, height, source, mask))
        assertArrayEquals(original, source)
        for (i in result.indices) {
            if (mask[i] == 0) {
                assertEquals(original[i], result[i])
            } else {
                for (shift in intArrayOf(16, 8, 0)) {
                    val delta = (result[i] ushr shift and 255) - (expected(i) ushr shift and 255)
                    assertTrue("pixel $i channel $shift delta $delta", abs(delta) <= 1)
                }
                assertEquals(255, result[i] ushr 24)
            }
        }
    }

    @Test
    fun refusesTransparencyEdgesAndOversizeAndCancellationLeavesTheInputUnchanged() {
        val source = IntArray(25) { 0xff009900.toInt() }
        val one = IntArray(25).apply { this[12] = 255 }
        assertNull(ProHarmonicFill.apply(5, 5, source, one))
        val edge = IntArray(25).apply { this[0] = 255 }
        assertThrows(ProHarmonicFill.Declined::class.java) { ProHarmonicFill.apply(5, 5, source, edge) }
        source[7] = 0x8000ff00.toInt()
        assertThrows(ProHarmonicFill.Declined::class.java) { ProHarmonicFill.apply(5, 5, source, one) }
        assertThrows(IllegalArgumentException::class.java) {
            ProHarmonicFill.apply(65, 1, IntArray(65), IntArray(65))
        }
        source[7] = source[0]
        source[12] = 0xffff0000.toInt()
        val saved = source.copyOf()
        var checks = 0
        assertThrows(CancellationException::class.java) {
            ProHarmonicFill.apply(5, 5, source, one) {
                if (++checks == 8) throw CancellationException()
            }
        }
        assertArrayEquals(saved, source)
        assertEquals(255, one[12])
    }
}
