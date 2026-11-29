package com.greenezone.gzphotoeditor.editor

import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularPrecisionChannelCurvesTest {
    private val liftRed = RegularPrecisionCurveEdits(.5f, .5f, .75f)
    private val liftGreen = RegularPrecisionCurveEdits(.25f, .625f, .875f)
    private val lowerBlueToe = RegularPrecisionCurveEdits(.125f, .5f, .75f)

    @Test fun independentRgbKnotsAndOffKnotHermiteValuesUseTheFullFloatLattice() {
        val rgb = floatArrayOf(.125f, .5f, .25f, .625f, .75f, .5f, .375f, .25f, .75f)
        val edits = RegularPrecisionChannelCurvesEdits(liftRed, liftGreen, lowerBlueToe)
        // Independent Hermite oracle: Red x=.125 uses t=.5 on a .0→.5 segment with tangents .5 and 0.
        // Red x=.625 uses t=.5 on a .5→.75 segment with tangents 0 and .25. x=.375 is on a plateau.
        val expected = floatArrayOf(.3125f, .625f, .125f, .59375f, .875f, .5f, .5f, .25f, .75f)
        assertArrayEquals(expected.bits(), render(rgb, edits, hasAlpha = false).bits())
    }

    @Test fun aSingleRedCurvePreservesCompanionChannelsAndTransparentHiddenColorBitForBit() {
        val rgba = floatArrayOf(.125f, -.31f, 1.42f, .03125f, .625f, .2f, .4f, .8f,
            Float.MAX_VALUE, -0f, -Float.MAX_VALUE, 0f)
        val redOnly = RegularPrecisionChannelCurvesEdits(red = liftRed)
        assertFalse(redOnly.isNeutral)
        val expected = rgba.copyOf().apply {
            this[0] = .3125f
            this[4] = .59375f
        }
        assertArrayEquals(expected.bits(), render(rgba, redOnly, hasAlpha = true).bits())
        assertTrue(RegularPrecisionChannelCurvesEdits().isNeutral)
        assertArrayEquals(rgba.bits(), render(rgba, RegularPrecisionChannelCurvesEdits(), true).bits())
    }

    @Test fun signedComponentsEndpointsAndHeadroomSurviveNonneutralCurves() {
        val rgba = floatArrayOf(-0f, -1.25f, 1.5f, .25f, -Float.MAX_VALUE, 0f, 1f, 1f,
            Float.MIN_VALUE, Float.MAX_VALUE, -Float.MIN_VALUE, .5f)
        val edits = RegularPrecisionChannelCurvesEdits(liftRed, liftGreen, lowerBlueToe)
        val expected = rgba.copyOf().apply { this[8] = 2f * Float.MIN_VALUE }
        assertArrayEquals(expected.bits(), render(rgba, edits, hasAlpha = true).bits())

        val tiny = floatArrayOf(Float.MIN_VALUE, Float.MIN_VALUE, Float.MIN_VALUE, 1f)
        val flatBlueToe = RegularPrecisionChannelCurvesEdits(blue = RegularPrecisionCurveEdits(quarter = 0f))
        val clippedBlue = tiny.copyOf().apply { this[2] = 0f }
        assertArrayEquals(clippedBlue.bits(), render(tiny, flatBlueToe, hasAlpha = true).bits())
    }

    @Test fun monotoneCurvesRemainAboveEightBitResolutionThroughoutTheInterior() {
        val width = 4097
        val rgb = FloatArray(width * 3) { (it / 3) / 4096f }
        val output = render(rgb, RegularPrecisionChannelCurvesEdits(liftRed, liftGreen, lowerBlueToe), false)
        for (channel in 0..2) {
            val samples = List(width) { output[it * 3 + channel] }
            assertEquals(0f, samples.first(), 0f)
            assertEquals(1f, samples.last(), 0f)
            assertTrue(samples.zipWithNext().all { (left, right) -> left <= right })
            assertTrue(samples.distinct().size > 2000)
        }
    }

    @Test fun invalidOrCancelledSourceLeavesTheEntireOutputUnchanged() {
        val edits = RegularPrecisionChannelCurvesEdits(red = liftRed)
        val partial = RegularPrecisionChannelCurveRows(2, 1, edits, RegularLinearRows(true) { _, row ->
            floatArrayOf(.125f, .25f, .7f, .6f, .2f, .25f, .5f).copyInto(row)
        })
        val complete = RegularPrecisionChannelCurveRows(2, 1, edits, RegularLinearRows(false) { _, row ->
            floatArrayOf(.125f, .25f, .7f, .625f, .25f, .5f).copyInto(row)
        })
        val untouched = FloatArray(11) { 5f + it }
        val target = untouched.copyOf()
        assertThrows(IllegalArgumentException::class.java) { partial.writeRow(0, target) {} }
        assertArrayEquals(untouched.bits(), target.bits())
        var checks = 0
        assertThrows(CancellationException::class.java) {
            complete.writeRow(0, target) {
                checks++
                if (checks == 3) throw CancellationException("held at publication")
            }
        }
        assertArrayEquals(untouched.bits(), target.bits())
        complete.writeRow(0, target) {}
        assertEquals(.3125f, target[0], 0f)
        assertEquals(.59375f, target[3], 0f)
        assertArrayEquals(untouched.copyOfRange(6, 11).bits(), target.copyOfRange(6, 11).bits())
    }

    private fun render(samples: FloatArray, edits: RegularPrecisionChannelCurvesEdits, hasAlpha: Boolean): FloatArray {
        val width = samples.size / (if (hasAlpha) 4 else 3)
        val rows = RegularPrecisionChannelCurveRows(width, 1, edits,
            RegularLinearRows(hasAlpha) { _, row -> samples.copyInto(row) })
        return FloatArray(samples.size).also { rows.writeRow(0, it) {} }
    }

    private fun FloatArray.bits() = map(Float::toRawBits).toIntArray()
}
