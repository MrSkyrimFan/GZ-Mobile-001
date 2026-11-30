package com.greenezone.gzphotoeditor.editor

import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularPrecisionWhiteBalanceTest {
    @Test fun standardWorkingSpacesMatchIndependentBradfordColorAndPreserveSignedSamples() {
        val edits = RegularWhiteBalanceEdits(.75f, -.4f)
        // Independent ICC Annex E evaluation uses W3C XYZ D65 matrices and the same physical
        // input color expressed in each working RGB basis. Alpha is copied as a separate channel.
        val srgb = render(edits, PrecisionTiff16.ColorSpace.SRGB, floatArrayOf(
            -.125f, .4f, 1.45f, .48828125f,
            .5f, .5f, .5f, 1f,
            103f, -99f, .25f, 0f
        ))
        val p3 = render(edits, PrecisionTiff16.ColorSpace.DISPLAY_P3, floatArrayOf(
            -.031792533f, .382573051f, 1.347077588f, .48828125f,
            .5f, .5f, .5f, 1f,
            103f, -99f, .25f, 0f
        ))
        assertArrayEquals(floatArrayOf(
            -.104683145f, .403604955f, 1.221947543f, .48828125f,
            .531319263f, .499346210f, .414227346f, 1f,
            103f, -99f, .25f, 0f
        ), srgb, .000002f)
        assertArrayEquals(floatArrayOf(
            -.014442677f, .386732739f, 1.140039292f, .48828125f,
            .525642830f, .500407529f, .422389972f, 1f,
            103f, -99f, .25f, 0f
        ), p3, .000002f)
        assertEquals(.48828125f.toRawBits(), srgb[3].toRawBits())
        assertEquals(.48828125f.toRawBits(), p3[3].toRawBits())
        val ySrgb = srgb[4] * (87098.0 / 409605) + srgb[5] * (175762.0 / 245763) + srgb[6] * (12673.0 / 175545)
        val yP3 = p3[4] * (35783.0 / 156275) + p3[5] * (247089.0 / 357200) + p3[6] * (198249.0 / 2500400)
        assertEquals(.5, ySrgb, .000001)
        assertEquals(.5, yP3, .000001)
    }

    @Test fun warmthAndTintAreIndependentRelativeAxes() {
        val gray = floatArrayOf(.5f, .5f, .5f, 1f)
        val srgb = PrecisionTiff16.ColorSpace.SRGB
        assertArrayEquals(floatArrayOf(.593635854f, .481260628f, .409840503f, 1f),
            render(RegularWhiteBalanceEdits(1f, 0f), srgb, gray), .000002f)
        assertArrayEquals(floatArrayOf(.396791151f, .520655219f, .599377081f, 1f),
            render(RegularWhiteBalanceEdits(-1f, 0f), srgb, gray), .000002f)
        assertArrayEquals(floatArrayOf(.607097346f, .462852390f, .552550388f, 1f),
            render(RegularWhiteBalanceEdits(0f, 1f), srgb, gray), .000002f)
        assertArrayEquals(floatArrayOf(.404013618f, .533293679f, .452901526f, 1f),
            render(RegularWhiteBalanceEdits(0f, -1f), srgb, gray), .000002f)
    }

    @Test fun canceledOrIncompleteRowsNeverReachTheDestination() {
        val output = FloatArray(130 * 3) { -9f }
        val input = RegularLinearRows(false) { _, row -> row.fill(.5f) }
        val srgb = PrecisionTiff16.ColorSpace.SRGB
        val edits = RegularWhiteBalanceEdits(1f)
        val effect = RegularPrecisionWhiteBalanceRows(130, 1, edits, srgb, input)
        var checks = 0
        assertThrows(CancellationException::class.java) {
            effect.writeRow(0, output) { if (++checks == 4) throw CancellationException("Stop white balance") }
        }
        assertTrue(output.all { it == -9f })
        effect.writeRow(0, output) {}
        assertEquals(.59363585f, output[0], .000002f)
        val incomplete = RegularPrecisionWhiteBalanceRows(130, 1, edits, srgb,
            RegularLinearRows(false) { _, row -> row[0] = .5f })
        assertThrows(IllegalArgumentException::class.java) { incomplete.writeRow(0, output) {} }
        assertEquals(.59363585f, output[0], .000002f)
    }

    @Test fun whiteBalanceWireRetainsExactFloatValuesAndRejectsNeutralOrMalformedNewFields() {
        val edits = RegularWhiteBalanceEdits(.75f, -.4f)
        assertEquals(edits, RegularWhiteBalanceEdits.read(edits.wire()))
        assertTrue(RegularWhiteBalanceEdits().isNeutral)
        assertNull(RegularWhiteBalanceEdits.read("0,0"))
        assertNull(RegularWhiteBalanceEdits.read("-2147483648,1065353216"))
        assertNull(RegularWhiteBalanceEdits.read("2143289344,1065353216"))
        assertNull(RegularWhiteBalanceEdits.read("0,1073741824"))
        assertNull(RegularWhiteBalanceEdits.read("00,1065353216"))
        assertNull(RegularWhiteBalanceEdits.read(edits.wire() + ",0"))
        assertThrows(IllegalArgumentException::class.java) { RegularWhiteBalanceEdits(warmth = -1.01f) }
    }

    private fun render(edits: RegularWhiteBalanceEdits, space: PrecisionTiff16.ColorSpace, input: FloatArray): FloatArray {
        val phase = RegularPrecisionWhiteBalanceRows(input.size / 4, 1, edits, space,
            RegularLinearRows(true) { _, row -> input.copyInto(row) })
        val output = FloatArray(input.size)
        phase.writeRow(0, output) {}
        return output
    }
}
