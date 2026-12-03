package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularOutputProofTest {
    @Test fun warningsReportExposedTargetClippingAndPreserveStraightCoverage() {
        val proof = RegularProofRow(RegularOutputProof(PrecisionTiff16.ColorSpace.SRGB, true), 2.0, 4, true)
        val row = floatArrayOf(.1f, .2f, .4f, 1f, .7f, .1f, .2f, .5f, -.1f, .7f, .1f, 0f, .5f, .3f, .1f, .25f)
        proof.prepare(row) {}
        assertArrayEquals(floatArrayOf(.2f, .4f, .8f, 1f, 1f, .2f, .4f, .5f, 0f, 1f, .2f, 0f, 1f, .6f, .2f, .25f),
            row, 1e-7f)
        assertFalse(proof.isMarked(0))
        assertTrue(proof.isMarked(1))
        assertFalse(proof.isMarked(2))
        assertFalse(proof.isMarked(3))
    }

    @Test fun signedLimitModesChangeOnlyTheWarningsBeforeDisplayConversion() {
        val base = floatArrayOf(
            -.01f, .15f, .2f, 1f, .75f, .2f, .4f, .5f, -.01f, .75f, .25f, .75f,
            .5f, .25f, -.0000002f, 1f, -.01f, .75f, .25f, 0f
        )
        val expected = floatArrayOf(
            0f, .30f, .4f, 1f, 1f, .4f, .8f, .5f, 0f, 1f, .5f, .75f,
            1f, .5f, 0f, 1f, 0f, 1f, .5f, 0f
        )
        val cases = mapOf(
            RegularProofWarningRange.BOTH to listOf(0, 1, 2),
            RegularProofWarningRange.ABOVE_WHITE to listOf(1, 2),
            RegularProofWarningRange.BELOW_BLACK to listOf(0, 2)
        )
        cases.forEach { (range, marked) ->
            val proof = RegularOutputProof(PrecisionTiff16.ColorSpace.SRGB, markClipped = true, warningRange = range)
            val simulator = RegularProofRow(proof, 2.0, 5, true)
            val row = base.copyOf()
            simulator.prepare(row) {}
            assertEquals(marked, (0..4).filter(simulator::isMarked))
            assertArrayEquals(expected, row, 1e-7f)
            val warningsOff = RegularProofRow(proof.copy(markClipped = false), 2.0, 5, true)
            warningsOff.prepare(base.copyOf()) {}
            assertTrue((0..4).none(warningsOff::isMarked))
        }
    }

    @Test fun workingRangeUsesTheActiveDevelopmentSpaceAndMarksOnlyCoveredExcursions() {
        val srgb = PrecisionTiff16.ColorSpace.SRGB
        val p3 = PrecisionTiff16.ColorSpace.DISPLAY_P3
        val input = RegularWorkingProfile.DISPLAY_P3
        val fixed = RegularProfileEdits(convertedTo = input)
        val proof = RegularOutputProof(srgb, workingRange = true)
        assertEquals(srgb, proof.sampleSpace(RegularProfileEdits(), input, srgb))
        assertEquals(p3, proof.sampleSpace(RegularProfileEdits(), input, p3))
        assertEquals(p3, proof.sampleSpace(fixed, input, srgb))
        assertEquals(srgb, proof.copy(workingRange = false).sampleSpace(fixed, input, p3))

        val samples = floatArrayOf(
            1f, 0f, 0f, 1f,
            1.5f, .3f, -.02f, .125f,
            1.5f, .3f, -.02f, 0f,
            -.025f, .2f, .3f, .75f,
            1.0000001f, 0f, 0f, .4f
        )
        val expected = mapOf(
            RegularProofWarningRange.BOTH to listOf(1, 3),
            RegularProofWarningRange.ABOVE_WHITE to listOf(1),
            RegularProofWarningRange.BELOW_BLACK to listOf(1, 3)
        )
        for ((range, markers) in expected) {
            val row = samples.copyOf()
            val checker = RegularProofRow(proof.copy(warningRange = range), 1.0, 5, hasAlpha = true,
                displaySpace = p3, sampleSpace = p3)
            checker.prepare(row) {}
            assertEquals(markers, (0..4).filter(checker::isMarked))
            assertArrayEquals(samples, row, 0f)
        }
    }

    @Test fun displayP3TargetChecksBeforeScreenConversionAndUpdatesEveryRow() {
        val proof = RegularProofRow(RegularOutputProof(PrecisionTiff16.ColorSpace.DISPLAY_P3, true), 1.0, 2, true)
        val red = floatArrayOf(1f, 0f, 0f, .55f, 1.0004f, .2f, .4f, .5f)
        proof.prepare(red) {}
        // Linear P3 red is display-sRGB out of gamut. The source is valid for the selected target.
        assertFalse(proof.isMarked(0))
        assertTrue(proof.isMarked(1))
        assertTrue(red[0] > 1.2f)
        assertTrue(red[1] < -.04f)
        assertTrue(red[2] < -.01f)
        assertEquals(.55f, red[3], 0f)
        val next = floatArrayOf(.25f, .25f, .25f, .55f, .15f, .15f, .15f, .5f)
        proof.prepare(next) {}
        assertFalse(proof.isMarked(0))
        assertFalse(proof.isMarked(1))
        assertEquals(.25f, next[0], 1e-5f)
    }
}
