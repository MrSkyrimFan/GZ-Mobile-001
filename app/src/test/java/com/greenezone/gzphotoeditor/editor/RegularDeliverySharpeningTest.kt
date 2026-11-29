package com.greenezone.gzphotoeditor.editor

import com.greenezone.gzphotoeditor.editor.PrecisionTiff16.ColorSpace
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.concurrent.CancellationException

class RegularDeliverySharpeningTest {
    @Test fun exactThreeByThreeKernelPreservesDcAndUsesNeighboringRows() {
        val source = Array(3) { FloatArray(9) { .25f } }
        for (channel in 0..2) source[1][3 + channel] = .5f
        val counts = IntArray(3)
        val filter = RegularDeliverySharpening(3, 3, false, ColorSpace.SRGB) { y, row ->
            counts[y]++
            source[y].copyInto(row)
        }
        val out = FloatArray(9)
        filter.writeRow(0, out) {}
        assertArrayEquals(floatArrayOf(.2421875f, .2421875f, .2421875f, .234375f, .234375f, .234375f,
            .2421875f, .2421875f, .2421875f), out, 1e-7f)
        filter.writeRow(1, out) {}
        assertEquals(.59375f, out[3], 1e-7f)
        filter.writeRow(2, out) {}
        assertEquals(.234375f, out[3], 1e-7f)
        assertArrayEquals(intArrayOf(1, 1, 1), counts)
    }

    @Test fun straightAlphaShieldsHiddenRgbAndKeepsPartialCoverage() {
        val source = arrayOf(
            floatArrayOf(1f, -.2f, .8f, 0f),
            floatArrayOf(.5f, .5f, .5f, .5f),
            floatArrayOf(.25f, .25f, .25f, 1f)
        )
        val filter = RegularDeliverySharpening(1, 3, true, ColorSpace.SRGB) { y, row ->
            source[y].copyInto(row)
        }
        val out = FloatArray(4)
        filter.writeRow(0, out) {}
        assertArrayEquals(source[0], out, 0f)
        filter.writeRow(1, out) {}
        assertArrayEquals(floatArrayOf(.5625f, .5625f, .5625f, .5f), out, 1e-7f)
        filter.writeRow(2, out) {}
        val last = (.25 - (.25 * .5 * .5 / 3.5)).toFloat()
        assertArrayEquals(floatArrayOf(last, last, last, 1f), out, 1e-7f)
    }

    @Test fun lumaUsesDeliveryPrimariesWithoutClippingLinearValues() {
        val source = arrayOf(
            floatArrayOf(.2f, -.1f, 1.15f),
            floatArrayOf(.7f, -.1f, 1.15f),
            floatArrayOf(.2f, -.1f, 1.15f)
        )
        for ((space, red) in listOf(ColorSpace.SRGB to .212639, ColorSpace.DISPLAY_P3 to .228975)) {
            val filter = RegularDeliverySharpening(1, 3, false, space) { y, row -> source[y].copyInto(row) }
            val out = FloatArray(3)
            filter.writeRow(1, out) {}
            val expectedDelta = (.125 * red).toFloat()
            assertArrayEquals(floatArrayOf(.7f + expectedDelta, -.1f + expectedDelta, 1.15f + expectedDelta), out, 1e-7f)
        }
    }

    @Test fun canceledRowCanBeRetriedWithTheSameValues() {
        val filter = RegularDeliverySharpening(3, 3, true, ColorSpace.DISPLAY_P3) { _, row ->
            row.fill(.25f)
        }
        val out = FloatArray(12)
        var checks = 0
        assertThrows(CancellationException::class.java) {
            filter.writeRow(1, out) { if (++checks == 3) throw CancellationException() }
        }
        filter.writeRow(1, out) {}
        assertArrayEquals(FloatArray(12) { .25f }, out, 1e-7f)
    }
}
