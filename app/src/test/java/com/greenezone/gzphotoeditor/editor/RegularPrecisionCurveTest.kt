package com.greenezone.gzphotoeditor.editor

import java.util.concurrent.CancellationException
import java.util.zip.CRC32
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularPrecisionCurveTest {
    private val curve = RegularPrecisionCurveEdits(.4f, .55f, .8f)
    private val srgb = PrecisionTiff16.ColorSpace.SRGB

    @Test fun preparedEvaluatorPreservesLegacyByteTablesAndOwnsItsPointSnapshot() {
        // CRCs independently evaluated from every old public 8-bit table entry.
        val stock = listOf(
            CurvePoints(listOf(0f, .4f, .55f, .8f, 1f)) to 2089608395L,
            CurvePoints(listOf(.1f, .76f, .19f, .8f, .9f)) to 3265478861L,
            CurvePoints(listOf(.09f, .09f, .35f, .35f, .82f)) to 4204530278L
        )
        for ((points, expected) in stock) {
            val bytes = requireNotNull(CurveMath.table(points))
            assertEquals(256, bytes.size)
            assertEquals(expected, CRC32().apply { bytes.forEach(::update) }.value)
        }
        assertNull(CurveMath.table(CurvePoints()))
        val mutable = mutableListOf(0f, .4f, .55f, .8f, 1f)
        val prepared = CurveMath.prepare(CurvePoints(mutable))
        mutable[2] = .1f
        assertEquals(.55f.toRawBits(), prepared.evaluate(.5f).toRawBits())
    }

    @Test fun realLinearGrayKnotsAndOutOfRangeHeadroomMatchKnownValues() {
        val shades = floatArrayOf(-.1f, .0625f, .125f, .25f, .38f, .5f, .65f, .75f, .95f, 1f, 1.4f)
        val output = render(curve, srgb, false, FloatArray(shades.size * 3) { shades[it / 3] })
        val expected = floatArrayOf(-.1f, .108522728f, .222727269f, .4f, .481301516f, .55f,
            .697999954f, .8f, .960711122f, 1f, 1.4f)
        assertArrayEquals(FloatArray(expected.size * 3) { expected[it / 3] }, output, .000002f)
        for (index in listOf(0, 9, 10)) {
            assertEquals(shades[index].toRawBits(), output[index * 3].toRawBits())
        }

        val ramp = FloatArray(4097 * 3) { (it / 3) / 4096f }
        val samples = render(curve, srgb, false, ramp)
        for (x in 1 until 4097) assertTrue(samples[x * 3] > samples[(x - 1) * 3])
    }

    @Test fun signedColorAlphaAndHiddenValuesRemainExactAtTheSpecifiedStage() {
        val srgbOut = render(curve, srgb, true,
            floatArrayOf(-.19f, .75f, 1.6f, .625f, 9f, -2f, .5f, 0f))
        val p3Out = render(curve, PrecisionTiff16.ColorSpace.DISPLAY_P3, true,
            floatArrayOf(-.023114249f, .718797445f, 1.507884264f, .625f, 9f, -2f, .5f, 0f))
        // The first RGB triple is the same physical color in two separate working primaries.
        assertArrayEquals(floatArrayOf(-.203828409f, .804585814f, 1.716449857f, .625f, 9f, -2f, .5f, 0f),
            srgbOut, .000002f)
        assertArrayEquals(floatArrayOf(-.024796531f, .771112323f, 1.617629766f, .625f, 9f, -2f, .5f, 0f),
            p3Out, .000002f)
        for (result in listOf(srgbOut, p3Out)) assertEquals(.625f.toRawBits(), result[3].toRawBits())
    }

    @Test fun nearBlackPositiveLuminanceRemainsBoundedWithSignedSubnormalChannels() {
        // The red/blue balance gives positive Double luminance below half a Float subnormal.
        // The limiting .4 / .25 gain safely yields the next signed Float bin.
        val tiny = Float.MIN_VALUE
        val corrected = render(curve, srgb, true, floatArrayOf(tiny, 0f, -tiny, .5f))
        assertEquals(2, corrected[0].toRawBits())
        assertEquals(0, corrected[1].toRawBits())
        assertEquals(Int.MIN_VALUE or 2, corrected[2].toRawBits())
        assertEquals(.5f.toRawBits(), corrected[3].toRawBits())
        val blackToe = render(RegularPrecisionCurveEdits(quarter = 0f), srgb, false, floatArrayOf(.125f, .125f, .125f))
        assertArrayEquals(floatArrayOf(0f, 0f, 0f), blackToe, 0f)
    }

    @Test fun cancellationOrNonFiniteSourceNeverPublishesAnIncompleteRow() {
        val input = RegularLinearRows(false) { _, row -> row.fill(.125f) }
        val output = FloatArray(130 * 3) { -7f }
        val effect = RegularPrecisionCurveRows(130, 1, curve, srgb, input)
        var checks = 0
        assertThrows(CancellationException::class.java) {
            effect.writeRow(0, output) { if (++checks == 4) throw CancellationException() }
        }
        assertTrue(output.all { it == -7f })
        effect.writeRow(0, output) {}
        val prior = output.copyOf()
        assertEquals(.222727269f, prior[0], .000002f)
        val unusable = RegularPrecisionCurveRows(130, 1, curve, srgb,
            RegularLinearRows(false) { _, row -> row[0] = .125f })
        assertThrows(IllegalArgumentException::class.java) { unusable.writeRow(0, output) {} }
        assertArrayEquals(prior, output, 0f)
    }

    @Test fun canonicalCurveWireRejectsIdentityMalformedPointsAndUnorderedKnots() {
        assertEquals(curve, RegularPrecisionCurveEdits.read(curve.wire()))
        val neutral = RegularPrecisionCurveEdits()
        assertTrue(neutral.isNeutral)
        assertNull(RegularPrecisionCurveEdits.read(neutral.wire()))
        assertNull(RegularPrecisionCurveEdits.read("0,-2147483648,1061158912"))
        assertNull(RegularPrecisionCurveEdits.read("0,2143289344,1061158912"))
        assertNull(RegularPrecisionCurveEdits.read("0,1061158912,1056964608"))
        assertNull(RegularPrecisionCurveEdits.read(curve.wire() + ",0"))
        assertThrows(IllegalArgumentException::class.java) { RegularPrecisionCurveEdits(quarter = .8f, midpoint = .5f) }
    }

    private fun render(
        edits: RegularPrecisionCurveEdits, space: PrecisionTiff16.ColorSpace, alpha: Boolean, input: FloatArray
    ): FloatArray {
        val source = RegularLinearRows(alpha) { _, row -> input.copyInto(row) }
        val channels = if (alpha) 4 else 3
        val rows = RegularPrecisionCurveRows(input.size / channels, 1, edits, space, source)
        return FloatArray(input.size).also { rows.writeRow(0, it) {} }
    }
}
