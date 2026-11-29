package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularPrecisionColorMixerTest {
    @Test fun exactThirtyDegreeRedHueShiftPreservesAnalyticWorkingYInBothProfiles() {
        // Native red ray at (13/16, 3/16, 3/16) becomes the pure (1, .5, 0) hue,
        // centered at the source's working XYZ Y, with unchanged RGB range 5/8.
        val original = floatArrayOf(.8125f, .1875f, .1875f, .625f)
        val edit = red(ColorMix(hue = 1f))
        val srgb = render(original, edit)
        val p3 = render(original, edit, PrecisionTiff16.ColorSpace.DISPLAY_P3)
        assertArrayEquals(floatArrayOf(.58900979f, .27650979f, -.03599021f, .625f), srgb, .0000001f)
        assertArrayEquals(floatArrayOf(.59633171f, .28383171f, -.02866829f, .625f), p3, .0000001f)
        assertEquals(.3203993787, xyzY(srgb, .2126390059, .7151686788, .0721923154), .00000005)
        assertEquals(.3306091025, xyzY(p3, .2289745641, .6917385218, .0792869141), .00000005)
        assertArrayEquals(floatArrayOf(.8125f, .1875f, .1875f, .625f), original, 0f)
    }

    @Test fun saturationAndLuminanceAreSeparateAndRetainSignedHeadroom() {
        val base = floatArrayOf(1.25f, -.125f, -.125f, .5f)
        assertArrayEquals(floatArrayOf(2.33262137f, -.41737863f, -.41737863f, .5f),
            render(base, red(ColorMix(saturation = 1f))), .0000003f)
        assertArrayEquals(floatArrayOf(2.31015997f, -.43984003f, -.43984003f, .5f),
            render(base, red(ColorMix(saturation = 1f)), PrecisionTiff16.ColorSpace.DISPLAY_P3), .0000003f)
        assertArrayEquals(floatArrayOf(.625f, -.0625f, -.0625f, .5f),
            render(base, red(ColorMix(luminance = -1f))), 0f)
        val gray = render(floatArrayOf(.8125f, .1875f, .1875f, 1f), red(ColorMix(saturation = -1f)))
        assertArrayEquals(floatArrayOf(.32039938f, .32039938f, .32039938f, 1f), gray, .0000001f)
    }

    @Test fun circularNeighborMidpointAndNearNeutralTaperHaveIndependentBounds() {
        // At 345° the input red ray is halfway between Magenta 330° and Red 360°.
        val halfway = floatArrayOf(1f, .25f, .4375f, 1f)
        val edit = red(ColorMix(luminance = 1f))
        assertArrayEquals(floatArrayOf(1.41421356f, .35355339f, .61871843f, 1f), render(halfway, edit), .0000001f)
        val canceled = edit.withBand(ColorBand.MAGENTA, ColorMix(luminance = -1f))
        assertArrayEquals(halfway.map(Float::toRawBits).toIntArray(),
            render(halfway, canceled).map(Float::toRawBits).toIntArray())
        val before = render(floatArrayOf(1f, .25f, .438f, 1f), canceled)
        val after = render(floatArrayOf(1f, .25f, .437f, 1f), canceled)
        assertTrue(before[0] < 1f && after[0] > 1f)

        // 1/40 relative chroma is halfway into the 5% taper; full +1 EV becomes +0.5 EV.
        val nearGray = floatArrayOf(1f, .975f, .975f, 1f)
        // The input Float .975 is .9750000238418579, just above the exact fractional bound.
        assertEquals(1.41421282f, render(nearGray, edit)[0], .0000001f)
    }

    @Test fun bypassKeepsExactBitsOfUntouchedHueGrayHiddenAndNonpositiveY() {
        val scene = floatArrayOf(
            .1f, .8f, .1f, .3f, // Pure green, outside Red support.
            .25f, .25f, .25f, 1f,
            3f, -.125f, Float.fromBits(Int.MIN_VALUE), 0f,
            -3f, -4f, -4f, 1f // Red ray, but nonpositive working luminance.
        )
        val active = red(ColorMix(hue = 1f, saturation = 1f, luminance = 1f))
        assertArrayEquals(scene.map(Float::toRawBits).toIntArray(), render(scene, active).map(Float::toRawBits).toIntArray())
        assertArrayEquals(scene.map(Float::toRawBits).toIntArray(),
            render(scene, RegularPrecisionColorMixerEdits.NEUTRAL).map(Float::toRawBits).toIntArray())
    }

    @Test fun cancelOverflowAndShortRowsCannotPublishAnyPartOfDestination() {
        val edit = red(ColorMix(luminance = 1f))
        val output = floatArrayOf(41f, 42f, 43f, 44f, 45f, 46f, 47f)
        val held = output.copyOf()
        val overflow = RegularPrecisionColorMixerRows(2, 1, edit, PrecisionTiff16.ColorSpace.SRGB,
            RegularLinearRows(false) { _, row ->
                floatArrayOf(.8125f, .1875f, .1875f, Float.MAX_VALUE, .125f, .125f).copyInto(row)
            })
        assertThrows(IllegalArgumentException::class.java) { overflow.writeRow(0, output) {} }
        assertArrayEquals(held, output, 0f)
        val short = RegularPrecisionColorMixerRows(2, 1, edit, PrecisionTiff16.ColorSpace.SRGB,
            RegularLinearRows(false) { _, row -> floatArrayOf(.8f, .1f, .1f).copyInto(row) })
        assertThrows(IllegalArgumentException::class.java) { short.writeRow(0, output) {} }
        assertArrayEquals(held, output, 0f)
        val cancel = RegularPrecisionColorMixerRows(2, 1, edit, PrecisionTiff16.ColorSpace.SRGB,
            RegularLinearRows(false) { _, row -> floatArrayOf(.8f, .1f, .1f, .8f, .1f, .1f).copyInto(row) })
        var checks = 0
        assertThrows(IllegalStateException::class.java) {
            cancel.writeRow(0, output) { check(++checks < 3) }
        }
        assertArrayEquals(held, output, 0f)
    }

    @Test fun mixedWireUsesStableFloatBitsAndRejectsNoncanonicalOrNeutralData() {
        val value = red(ColorMix(1f, -1f, .5f))
        val wire = "3f800000bf8000003f000000" + "0".repeat(7 * 24)
        assertEquals(wire, value.wire())
        assertEquals(value, RegularPrecisionColorMixerEdits.read(wire))
        assertNull(RegularPrecisionColorMixerEdits.read(wire.uppercase()))
        assertNull(RegularPrecisionColorMixerEdits.read(wire + "0"))
        assertNull(RegularPrecisionColorMixerEdits.read("80000000" + wire.drop(8)))
        assertNull(RegularPrecisionColorMixerEdits.read("7fc00000" + wire.drop(8)))
        assertNull(RegularPrecisionColorMixerEdits.read("40000000" + wire.drop(8)))
        assertNull(RegularPrecisionColorMixerEdits.read("0".repeat(wire.length)))
        val original = MutableList(ColorBand.entries.size) { ColorMix() }
        val frozen = RegularPrecisionColorMixerEdits(original)
        original[ColorBand.RED.ordinal] = value.bands[0]
        assertTrue(frozen.isNeutral)
    }

    private fun red(value: ColorMix) =
        RegularPrecisionColorMixerEdits.NEUTRAL.withBand(ColorBand.RED, value)

    private fun render(
        input: FloatArray,
        edits: RegularPrecisionColorMixerEdits,
        space: PrecisionTiff16.ColorSpace = PrecisionTiff16.ColorSpace.SRGB
    ): FloatArray {
        val destination = FloatArray(input.size)
        val source = RegularLinearRows(true) { _, row -> input.copyInto(row) }
        RegularPrecisionColorMixerRows(input.size / 4, 1, edits, space, source).writeRow(0, destination) {}
        return destination
    }

    private fun xyzY(rows: FloatArray, red: Double, green: Double, blue: Double): Double =
        rows[0] * red + rows[1] * green + rows[2] * blue
}
