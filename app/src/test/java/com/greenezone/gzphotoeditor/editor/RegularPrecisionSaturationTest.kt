package com.greenezone.gzphotoeditor.editor

import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class RegularPrecisionSaturationTest {
    @Test fun workingPrimariesGiveDistinctLuminancePreservingSignedColorsAndHeadroom() {
        val rgba = floatArrayOf(-.14f, .48f, 1.24f, .3f, 1.45f, .12f, -.22f, 1f, .2f, .2f, .2f, .7f)
        val srgb = render(rgba, .75f, PrecisionTiff16.ColorSpace.SRGB, hasAlpha = true)
        val p3 = render(rgba, .75f, PrecisionTiff16.ColorSpace.DISPLAY_P3, hasAlpha = true)
        // Independently computed from RGB-to-XYZ D65 and a 1.75 chroma multiplier.
        assertArrayEquals(floatArrayOf(
            -.5472725034f, .5377274752f, 1.867727518f, .3f,
            2.253801823f, -.07369837910f, -.6686983705f, 1f, .2f, .2f, .2f, .7f
        ), srgb, .0000003f)
        assertArrayEquals(floatArrayOf(
            -.5437203646f, .5412796140f, 1.871279597f, .3f,
            2.239316225f, -.08818397671f, -.6831839681f, 1f, .2f, .2f, .2f, .7f
        ), p3, .0000003f)
        assertMatrixY(srgb, 0, .2126390059, .7151686788, .0721923154, .4030299835)
        assertMatrixY(p3, 4, .2289745641, .6917385218, .0792869141, .3975786291)
    }

    @Test fun fullDesaturationMakesTheRealYGrayIncludingNegativeLuminanceAndHeadroom() {
        val rgb = floatArrayOf(-.14f, .48f, 1.24f, -.14f, -.48f, -.21f, 1.45f, 1.45f, 1.45f)
        val srgb = render(rgb, -1f, PrecisionTiff16.ColorSpace.SRGB, hasAlpha = false)
        val p3 = render(rgb, -1f, PrecisionTiff16.ColorSpace.DISPLAY_P3, hasAlpha = false)
        assertArrayEquals(floatArrayOf(
            .4030299783f, .4030299783f, .4030299783f, -.3882108033f, -.3882108033f, -.3882108033f, 1.45f, 1.45f, 1.45f
        ), srgb, .0000002f)
        assertArrayEquals(floatArrayOf(
            .3982938230f, .3982938230f, .3982938230f, -.38074118f, -.38074118f, -.38074118f, 1.45f, 1.45f, 1.45f
        ), p3, .0000002f)
    }

    @Test fun neutralAndTransparentLanesPreserveExactBitsIncludingSignedZeroAndHugeFiniteRgb() {
        val rgba = floatArrayOf(-0f, Float.MIN_VALUE, 1.25f, .5f,
            Float.MAX_VALUE, -Float.MAX_VALUE, -0f, 0f)
        val normal = render(rgba, 0f, PrecisionTiff16.ColorSpace.SRGB, hasAlpha = true)
        assertArrayEquals(rgba.bits(), normal.bits())
        val adjusted = render(rgba, 1f, PrecisionTiff16.ColorSpace.DISPLAY_P3, hasAlpha = true)
        assertArrayEquals(rgba.copyOfRange(4, 8).bits(), adjusted.copyOfRange(4, 8).bits())
        assertEquals(rgba[3].toRawBits(), adjusted[3].toRawBits())
    }

    @Test fun overflowAndMalformedRowsLeaveEveryOutputSampleUntouched() {
        val rangeFailure = rows(floatArrayOf(.1f, .2f, .4f, Float.MAX_VALUE, -Float.MAX_VALUE, .2f),
            1f, PrecisionTiff16.ColorSpace.SRGB, hasAlpha = false)
        val incomplete = RegularPrecisionSaturationRows(2, 1, 0f, PrecisionTiff16.ColorSpace.DISPLAY_P3,
            RegularLinearRows(false) { _, row -> row[0] = .5f })
        val invalidAlpha = rows(floatArrayOf(.1f, .2f, .3f, 1.001f),
            .5f, PrecisionTiff16.ColorSpace.SRGB, hasAlpha = true)
        val nonfiniteHidden = rows(floatArrayOf(.1f, Float.NaN, .3f, 0f),
            .5f, PrecisionTiff16.ColorSpace.SRGB, hasAlpha = true)
        val sentinel = FloatArray(8) { it + .123f }
        val destination = sentinel.copyOf()
        for (source in listOf(rangeFailure, incomplete, invalidAlpha, nonfiniteHidden)) {
            assertThrows(IllegalArgumentException::class.java) { source.writeRow(0, destination) {} }
            assertArrayEquals(sentinel.bits(), destination.bits())
        }
        assertThrows(IllegalArgumentException::class.java) {
            rows(floatArrayOf(.1f, .2f, .3f), Float.NaN, PrecisionTiff16.ColorSpace.SRGB, hasAlpha = false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            rows(floatArrayOf(.1f, .2f, .3f), -1.001f, PrecisionTiff16.ColorSpace.SRGB, hasAlpha = false)
        }
    }

    @Test fun cancellationAtThePublicationBoundaryLeavesTheDestinationAndItsTailUntouched() {
        var checks = 0
        var reads = 0
        val source = RegularPrecisionSaturationRows(2, 1, .75f, PrecisionTiff16.ColorSpace.SRGB,
            RegularLinearRows(false) { _, row ->
                reads++
                floatArrayOf(.2f, .3f, .4f, .5f, .6f, .7f).copyInto(row)
            })
        val sentinel = FloatArray(8) { -3.25f - it }
        val destination = sentinel.copyOf()
        assertThrows(CancellationException::class.java) {
            source.writeRow(0, destination) {
                checks++
                if (checks == 3) throw CancellationException("held before row publication")
            }
        }
        assertEquals(1, reads)
        assertArrayEquals(sentinel.bits(), destination.bits())
        source.writeRow(0, destination) {}
        assertEquals(2, reads)
        assertArrayEquals(sentinel.copyOfRange(6, 8).bits(), destination.copyOfRange(6, 8).bits())
    }

    private fun render(rgba: FloatArray, amount: Float, space: PrecisionTiff16.ColorSpace, hasAlpha: Boolean) =
        FloatArray(rgba.size).also { rows(rgba, amount, space, hasAlpha).writeRow(0, it) {} }

    private fun rows(input: FloatArray, amount: Float, space: PrecisionTiff16.ColorSpace, hasAlpha: Boolean) =
        RegularPrecisionSaturationRows(input.size / (if (hasAlpha) 4 else 3), 1, amount, space,
            RegularLinearRows(hasAlpha) { _, row -> input.copyInto(row) })

    private fun assertMatrixY(
        value: FloatArray, offset: Int, redY: Double, greenY: Double, blueY: Double, expected: Double
    ) {
        val y = value[offset] * redY + value[offset + 1] * greenY + value[offset + 2] * blueY
        assertEquals(expected, y, .0000001)
    }

    private fun FloatArray.bits() = map(Float::toRawBits).toIntArray()
}
