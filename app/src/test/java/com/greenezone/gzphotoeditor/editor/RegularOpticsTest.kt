package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularOpticsTest {
    @Test fun neutralCopiesAllExactFloatValuesIncludingTransparentHiddenRgb() {
        val input = floatArrayOf(-.125f, 1.25f, .50001f, 0f, .32f, .62f, .90f, .375f)
        val optic = RegularOptics(2, 1, true, RegularLensCalibration()) { index, row ->
            assertEquals(0, index)
            input.copyInto(row)
        }
        val row = FloatArray(10) { 9f }
        optic.writeRow(0, row)
        assertArrayEquals(input + floatArrayOf(9f, 9f), row, 0f)
    }

    @Test fun radialAndTangentialCoordinatesUseTheCalibratedInverseMap() {
        fun render(lens: RegularLensCalibration, y: Int): FloatArray {
            val frame = RegularOptics(5, 5, false, lens) { sourceY, row ->
                repeat(5) { x ->
                    row[x * 3] = x / 4f
                    row[x * 3 + 1] = sourceY / 4f
                    row[x * 3 + 2] = 1f
                }
            }
            return FloatArray(15).also { frame.writeRow(y, it) }
        }
        val radial = render(RegularLensCalibration(radial1 = .125), 2)
        assertArrayEquals(floatArrayOf(.755f, .5f, 1f), radial.copyOfRange(9, 12), .000001f)
        val tangential = render(RegularLensCalibration(tangent1 = .025, tangent2 = -.02), 3)
        assertArrayEquals(floatArrayOf(.747f, .756f, 1f), tangential.copyOfRange(9, 12), .000001f)
    }

    @Test fun lateralAberrationMovesRedAndBlueInOppositeDirectionsAroundGreen() {
        val frame = RegularOptics(5, 5, true,
            RegularLensCalibration(redRadial = .1, blueRadial = -.1)) { _, row ->
            repeat(5) { x ->
                repeat(3) { row[x * 4 + it] = x / 4f }
                row[x * 4 + 3] = 1f
            }
        }
        val row = FloatArray(20).also { frame.writeRow(2, it) }
        assertArrayEquals(floatArrayOf(.754f, .75f, .746f, 1f), row.copyOfRange(12, 16), .000001f)
        assertArrayEquals(floatArrayOf(.5f, .5f, .5f, 1f), row.copyOfRange(8, 12), .000001f)
    }

    @Test fun shadingCorrectsSceneValuesWithoutClippingOrChangingAlpha() {
        val frame = RegularOptics(5, 5, true, RegularLensCalibration(shading1 = -.2)) { _, row ->
            repeat(5) { x ->
                row[x * 4] = -.2f
                row[x * 4 + 1] = .5f
                row[x * 4 + 2] = 1.3f
                row[x * 4 + 3] = .375f
            }
        }
        val row = FloatArray(20).also { frame.writeRow(2, it) }
        assertArrayEquals(floatArrayOf(-.2f / .968f, .5f / .968f, 1.3f / .968f, .375f),
            row.copyOfRange(12, 16), .000001f)
    }

    @Test fun manualVignetteWithLongFocalCalibrationKeepsStraightAlpha() {
        val profile = RegularLensProfile("1a".repeat(32), 5, 5, 10.0, 10.0, 2.0, 2.0,
            -.1, 0.0, 0.0, 0.0, 0.0)
        val edits = RegularLensEdits(edgeLight = .5f, calibrationProfile = profile, useVignetteWithCalibration = true)
        val sample = floatArrayOf(.8f, .45f, .25f, .375f)
        val frame = RegularOptics(5, 5, true, edits.calibration(5, 5)) { _, row ->
            repeat(5) { x -> sample.copyInto(row, x * sample.size) }
        }
        val row = FloatArray(20)
        frame.writeRow(0, row)
        // Pixel (0, 0) has r²=.08. The farthest image boundary has r²=.125, so the divisor is 1.16.
        assertArrayEquals(floatArrayOf(.8f / 1.16f, .45f / 1.16f, .25f / 1.16f, .375f),
            row.copyOfRange(0, 4), .000001f)
        frame.writeRow(2, row)
        assertArrayEquals(sample, row.copyOfRange(8, 12), 0f)
        assertThrows(IllegalArgumentException::class.java) {
            RegularLensCalibration(focalX = 2.0, focalY = 2.0, shading1 = 2.0)
        }
    }

    @Test fun calibratedFringeUsesOnlyRemainingWarpBudget() {
        val profile = RegularLensProfile("2b".repeat(32), 5, 5, 2.5, 2.5, 2.0, 2.0,
            -.1499999, 0.0, 0.0, 0.0, 0.0)
        val edits = RegularLensEdits(redShift = 1f, blueShift = -1f, calibrationProfile = profile)
        val base = profile.calibration(5, 5)
        assertEquals(base, edits.calibration(5, 5))
        val corrected = edits.copy(useFringeWithCalibration = true).calibration(5, 5)
        assertTrue(corrected.redRadial in 1e-8..1e-7)
        assertEquals(-corrected.redRadial, corrected.blueRadial, 0.0)
        assertEquals(base, corrected.copy(redRadial = 0.0, blueRadial = 0.0))
        assertThrows(IllegalArgumentException::class.java) { base.copy(redRadial = REGULAR_MANUAL_FRINGE) }
    }

    @Test fun linearResamplingUsesPremultipliedColorOnlyDuringInterpolation() {
        val frame = RegularOptics(5, 5, true, RegularLensCalibration(radial1 = .125)) { _, row ->
            repeat(5) { x ->
                row[x * 4] = if (x == 4) 44f else .2f
                row[x * 4 + 1] = .4f
                row[x * 4 + 2] = 1f
                row[x * 4 + 3] = if (x == 4) 0f else 1f
            }
        }
        val row = FloatArray(20).also { frame.writeRow(2, it) }
        assertArrayEquals(floatArrayOf(.2f, .4f, 1f, .98f), row.copyOfRange(12, 16), .000001f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f), row.copyOfRange(16, 20), 0f)
    }

    @Test fun cancellationAndPartialSourceRowsNeverPublishOrPoisonTheNextRender() {
        val result = FloatArray(15) { 91f }
        var sourceReads = 0
        var cancel = true
        val frame = RegularOptics(5, 5, false, RegularLensCalibration(radial1 = .125)) { _, row ->
            sourceReads++
            row.fill(.25f)
            if (cancel) throw InterruptedException()
        }
        assertThrows(InterruptedException::class.java) { frame.writeRow(2, result) }
        assertTrue(result.all { it == 91f })
        cancel = false
        frame.writeRow(2, result)
        assertEquals(2, sourceReads)
        assertArrayEquals(floatArrayOf(.25f, .25f, .25f), result.copyOfRange(6, 9), 0f)

        val incomplete = RegularOptics(5, 1, false, RegularLensCalibration()) { _, row -> row[0] = 1f }
        val sentinels = FloatArray(15) { 19f }
        assertThrows(IllegalArgumentException::class.java) { incomplete.writeRow(0, sentinels) }
        assertTrue(sentinels.all { it == 19f })
    }

    @Test fun rejectsNonfiniteFoldedAndOversizeCalibrationsBeforeReadingSource() {
        assertThrows(IllegalArgumentException::class.java) { RegularLensCalibration(radial2 = Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) { RegularLensCalibration(radial1 = -.5) }
        assertThrows(IllegalArgumentException::class.java) { RegularLensCalibration(shading1 = -.6) }
        assertThrows(IllegalArgumentException::class.java) { RegularLensCalibration(focalX = 0.0) }
        assertThrows(IllegalArgumentException::class.java) {
            RegularOptics(5600, 5600, true, RegularLensCalibration()) { _, _ -> error("do not read") }
        }
    }
}
