package com.greenezone.gzphotoeditor.editor

import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularPrecisionToneTest {
    private val tone = RegularPrecisionToneEdits(highlightsEv = -.75f, shadowsEv = .75f)

    @Test fun measuredToneZonesLeaveMiddleGrayAndRevealSeparatedOverRangeSamples() {
        val shades = floatArrayOf(-.2f, .0078125f, .08f, .18f, .25f, .3f, .55f, .8f, 1.2f, 1.6f)
        val input = FloatArray(shades.size * 3) { shades[it / 3] }
        val result = render(tone, PrecisionTiff16.ColorSpace.SRGB, false, input)
        // Independently evaluated spline weights and exposure gains on the linear scales.
        val expected = floatArrayOf(-.2f, .013139007f, .112552688f, .18f, .25f, .3f,
            .424107969f, .475682855f, .713524282f, .951365709f)
        assertArrayEquals(FloatArray(expected.size * 3) { expected[it / 3] }, result, .000002f)
        for (index in listOf(0, 3, 4, 5)) {
            assertEquals(shades[index].toRawBits(), result[index * 3].toRawBits())
        }
        assertTrue(result[8 * 3] < result[9 * 3])
        assertTrue(result[9 * 3] < 1f)
    }

    @Test fun exactSignedColorAndAlphaSurviveInBothWorkingSpaces() {
        val srgb = render(tone, PrecisionTiff16.ColorSpace.SRGB, true, floatArrayOf(
            -.19f, .75f, 1.6f, .625f,
            40f, -21f, .8f, 0f
        ))
        val p3 = render(tone, PrecisionTiff16.ColorSpace.DISPLAY_P3, true, floatArrayOf(
            -.023114249f, .718797445f, 1.507884264f, .625f,
            40f, -21f, .8f, 0f
        ))
        // Independent D65 XYZ conversion describes the same signed color in each RGB basis.
        assertArrayEquals(floatArrayOf(
            -.133371651f, .526467025f, 1.123129725f, .625f, 40f, -21f, .8f, 0f
        ), srgb, .000002f)
        assertArrayEquals(floatArrayOf(
            -.016225187f, .504564226f, 1.058468580f, .625f, 40f, -21f, .8f, 0f
        ), p3, .000002f)
        assertEquals(.625f.toRawBits(), srgb[3].toRawBits())
        assertEquals(.625f.toRawBits(), p3[3].toRawBits())
    }

    @Test fun monotonicRampStaysOrderedAtAllExtremeControlCombinations() {
        val width = 4096
        val input = FloatArray(width * 3) { (it / 3) / 2048f }
        for (highlights in listOf(-.75f, .75f)) for (shadows in listOf(-.75f, .75f)) {
            val result = render(RegularPrecisionToneEdits(highlights, shadows), PrecisionTiff16.ColorSpace.SRGB, false, input)
            for (x in 1 until width) {
                assertTrue("Highlights $highlights, shadows $shadows, sample $x",
                    result[(x - 1) * 3] < result[x * 3])
            }
        }
    }

    @Test fun contrastPreservesMiddleGrayAlphaAndSignedWorkingSamples() {
        val input = floatArrayOf(
            -.2f, -.2f, -.2f, 1f,
            .02f, .02f, .02f, .25f,
            .18f, .18f, .18f, 1f,
            .5f, .5f, .5f, .75f,
            1.2f, 1.2f, 1.2f, 1f,
            .4f, -.2f, 1.5f, 0f
        )
        val result = render(RegularPrecisionToneEdits(contrast = 1f), PrecisionTiff16.ColorSpace.SRGB, true, input)
        assertArrayEquals(floatArrayOf(
            -.2f, -.2f, -.2f, 1f,
            .004f, .004f, .004f, .25f,
            .18f, .18f, .18f, 1f,
            .735294f, .735294f, .735294f, .75f,
            2.0869565f, 2.0869565f, 2.0869565f, 1f,
            .4f, -.2f, 1.5f, 0f
        ), result, .000002f)
        val reduced = render(RegularPrecisionToneEdits(contrast = -1f), PrecisionTiff16.ColorSpace.SRGB, true, input)
        assertEquals(.036f, reduced[4], .000002f)
        assertEquals(.2647059f, reduced[12], .000002f)
    }

    @Test fun colorGradeRetainsSignedRgbAndAlphaAcrossThreeLuminanceBands() {
        val grade = RegularPrecisionColorGradeEdits(
            shadows = RegularPrecisionGradeRgb(red = 1f),
            midtones = RegularPrecisionGradeRgb(green = 1f),
            highlights = RegularPrecisionGradeRgb(blue = 1f)
        )
        val input = floatArrayOf(
            .045f, .045f, .045f, .5f,
            .18f, .18f, .18f, 1f,
            .9f, .9f, .9f, .75f,
            -.25f, -.5f, -.1f, 1f,
            .6f, -.3f, 1.5f, 0f
        )
        val expected = floatArrayOf(
            .08296875f, .05203125f, .045f, .5f,
            .18f, .36f, .18f, 1f,
            .9f, .9f, 1.8f, .75f,
            -.25f, -.5f, -.1f, 1f,
            .6f, -.3f, 1.5f, 0f
        )
        val settings = RegularPrecisionToneEdits(colorGrade = grade)
        for (space in PrecisionTiff16.ColorSpace.entries) {
            assertArrayEquals(expected, render(settings, space, true, input), .000002f)
        }
        assertEquals(settings, RegularPrecisionToneEdits.read(settings.wire()))
        assertNull(RegularPrecisionToneEdits.read("0,0~0,0,0,0,0,0,0,0,0"))
        assertNull(RegularPrecisionToneEdits.read(settings.wire().replaceFirst("1065353216", "1065353217")))
        assertEquals(tone.wire(), tone.copy(colorGrade = RegularPrecisionColorGradeEdits.NEUTRAL).wire())
    }

    @Test fun whitesAndBlacksControlSeparateEndsWithoutReorderingLinearSamples() {
        val shades = floatArrayOf(-.1f, .004f, .18f, .3f, 2f, 3f)
        val input = FloatArray(shades.size * 3) { shades[it / 3] }
        val edits = RegularPrecisionToneEdits(whitesEv = -.75f, blacksEv = .75f)
        val expected = floatArrayOf(-.1f, .006727171f, .18f, .3f, 1.1892071f, 1.7838107f)
        assertArrayEquals(FloatArray(expected.size * 3) { expected[it / 3] },
            render(edits, PrecisionTiff16.ColorSpace.SRGB, false, input), .000002f)
        assertEquals(edits, RegularPrecisionToneEdits.read(edits.wire()))
        assertNull(RegularPrecisionToneEdits.read("0,0,0,0,0,0"))
        assertEquals(tone.wire(), tone.copy(whitesEv = 0f, blacksEv = 0f).wire())

        val ramp = FloatArray(4096 * 3) { (it / 3) / 1024f }
        for (white in listOf(-.75f, .75f)) for (black in listOf(-.75f, .75f)) {
            val result = render(RegularPrecisionToneEdits(whitesEv = white, blacksEv = black),
                PrecisionTiff16.ColorSpace.SRGB, false, ramp)
            for (index in 1 until ramp.size / 3) assertTrue(result[(index - 1) * 3] < result[index * 3])
        }
    }

    @Test fun gammaReshapesMidtonesAndKeepsReferenceWhiteAndOverrangeSamples() {
        val shades = floatArrayOf(-.1f, 0f, .04f, .25f, 1f, 1.5f)
        val input = FloatArray(shades.size * 3) { shades[it / 3] }
        val edits = RegularPrecisionToneEdits(gamma = 1f)
        val expected = floatArrayOf(-.1f, 0f, .2f, .5f, 1f, 1.5f)
        assertArrayEquals(FloatArray(expected.size * 3) { expected[it / 3] },
            render(edits, PrecisionTiff16.ColorSpace.SRGB, false, input), .000002f)
        assertEquals(edits, RegularPrecisionToneEdits.read(edits.wire()))
    }

    @Test fun managedColorTransferKeepsTheTargetLightEditsAndLightTransferKeepsItsColorGrade() {
        val grade = RegularPrecisionColorGradeEdits(shadows = RegularPrecisionGradeRgb(blue = .5f))
        val source = EditDocument(precisionTone = tone.copy(colorGrade = grade))
        val target = EditDocument(precisionTone = RegularPrecisionToneEdits(contrast = -.5f))
        val transferred = RegularCatalogAdjustments.projectDevelop(source, target,
            setOf(RegularCatalogAdjustments.Scope.COLOR))
        assertEquals(target.copy(precisionTone = target.precisionTone.copy(colorGrade = grade)), transferred)
        assertEquals(source, RegularCatalogAdjustments.projectDevelop(
            source.copy(precisionTone = tone), transferred, setOf(RegularCatalogAdjustments.Scope.LIGHT)))
    }

    @Test fun cancelledOrIncompleteRowsLeaveTheDestinationIntact() {
        val width = 130
        val input = RegularLinearRows(false) { _, row -> row.fill(.08f) }
        val output = FloatArray(width * 3) { -7f }
        val srgb = PrecisionTiff16.ColorSpace.SRGB
        val rows = RegularPrecisionToneRows(width, 1, tone, srgb, input)
        var checks = 0
        assertThrows(CancellationException::class.java) {
            rows.writeRow(0, output) { if (++checks == 4) throw CancellationException() }
        }
        assertTrue(output.all { it == -7f })
        rows.writeRow(0, output) {}
        assertEquals(.112552688f, output[0], .000002f)
        val malformed = RegularPrecisionToneRows(width, 1, tone, srgb,
            RegularLinearRows(false) { _, row -> row[0] = .08f })
        val prior = output.copyOf()
        assertThrows(IllegalArgumentException::class.java) { malformed.writeRow(0, output) {} }
        assertArrayEquals(prior, output, 0f)
    }

    @Test fun toneRecipeKeepsExactBitsAndRefusesNoncanonicalOrUnboundedValues() {
        assertEquals(tone, RegularPrecisionToneEdits.read(tone.wire()))
        assertEquals("-1086324736,1061158912", tone.wire())
        val contrasted = tone.copy(contrast = -.5f)
        assertEquals(contrasted, RegularPrecisionToneEdits.read(contrasted.wire()))
        assertEquals(tone.wire(), contrasted.copy(contrast = 0f).wire())
        assertNull(RegularPrecisionToneEdits.read(tone.wire() + ",1065353217"))
        assertNull(RegularPrecisionToneEdits.read(tone.wire() + ",-2147483648"))
        assertTrue(RegularPrecisionToneEdits().isNeutral)
        assertNull(RegularPrecisionToneEdits.read("0,0"))
        assertNull(RegularPrecisionToneEdits.read("-2147483648,1061158912"))
        assertNull(RegularPrecisionToneEdits.read("2143289344,1061158912"))
        assertNull(RegularPrecisionToneEdits.read("0,1065353216"))
        assertNull(RegularPrecisionToneEdits.read("00,1061158912"))
        assertNull(RegularPrecisionToneEdits.read(tone.wire() + ",0"))
        assertThrows(IllegalArgumentException::class.java) { RegularPrecisionToneEdits(highlightsEv = -.76f) }
    }

    private fun render(
        edits: RegularPrecisionToneEdits, space: PrecisionTiff16.ColorSpace, hasAlpha: Boolean, input: FloatArray
    ): FloatArray {
        val channels = if (hasAlpha) 4 else 3
        val source = RegularLinearRows(hasAlpha) { _, row -> input.copyInto(row) }
        val effect = RegularPrecisionToneRows(input.size / channels, 1, edits, space, source)
        return FloatArray(input.size).also { effect.writeRow(0, it) {} }
    }
}
