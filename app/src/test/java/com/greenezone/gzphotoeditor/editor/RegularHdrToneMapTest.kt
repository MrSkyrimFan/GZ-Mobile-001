package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularHdrToneMapTest {
    @Test fun mapsAtTheDeclaredWhitePointAndUsesExposureExactlyOnce() {
        val packed = floatArrayOf(0f, 0f, 0f, .25f, .25f, .25f, 2f, 2f, 2f, 8f, 8f, 8f)
        RegularHdrToneMap(RegularHdrWhitePoint.FOUR, 1f).mapRow(packed, hasAlpha = false)
        for (channel in 0..2) {
            assertEquals(0f, packed[channel], 0f)
            // (1/2)(1+1/32)/(1+1/2) = 11/32.
            assertEquals(11f / 32f, packed[3 + channel], 0f)
            assertEquals(1f, packed[6 + channel], 0f)
            assertEquals(1f, packed[9 + channel], 0f)
        }
        val native = floatArrayOf(1f, 1f, 1f)
        val narrow = native.copyOf()
        RegularHdrToneMap(RegularHdrWhitePoint.TWO, 0f).mapRow(narrow, false)
        RegularHdrToneMap(RegularHdrWhitePoint.EIGHT, 0f).mapRow(native, false)
        assertEquals(5f / 8f, narrow[0], 0f)
        assertEquals(65f / 128f, native[0], 0f)
    }

    @Test fun gamutFitRetainsLuminanceAndAlphaAndKeepsNegativeFloorLocalToSdr() {
        val input = floatArrayOf(10f, 0f, -3f, .17003f, -5f, -1f, -.1f, .45501f)
        val sdr = input.copyOf()
        RegularHdrToneMap(RegularHdrWhitePoint.FOUR, 0f).mapRow(sdr, hasAlpha = true)
        // D65 sRGB luminance of the positive red is 2.12639006. Eq. 4 gives 0.77053276.
        // With red touching 1, equal G/B must yield that same luminance.
        assertEquals(1f, sdr[0], 0f)
        assertEquals(0.70856159f, sdr[1], .0000002f)
        assertEquals(sdr[1], sdr[2], 0f)
        assertEquals(input[3], sdr[3], 0f)
        for (channel in 4..6) assertEquals(0f, sdr[channel], 0f)
        assertEquals(input[7], sdr[7], 0f)
        assertEquals(-3f, input[2], 0f)
    }

    @Test fun rejectsNonfiniteAndBadWireAndHonorsRowCancellation() {
        val tone = RegularHdrToneMap(RegularHdrWhitePoint.FOUR, 0f)
        assertThrows(IllegalArgumentException::class.java) { tone.mapRow(floatArrayOf(1f, Float.NaN, 1f), false) }
        assertThrows(IllegalArgumentException::class.java) { RegularHdrToneMap(RegularHdrWhitePoint.TWO, Float.NaN) }
        assertThrows(IllegalStateException::class.java) { tone.mapRow(floatArrayOf(0f, 0f, 0f), false) { error("cancel") } }
        assertEquals(RegularHdrWhitePoint.FOUR, RegularHdrWhitePoint.fromWire(4))
        assertEquals(null, RegularHdrWhitePoint.fromWire(4.0))
        assertEquals(null, RegularHdrWhitePoint.fromWire("4"))
        assertEquals(null, RegularHdrWhitePoint.fromWire(16))
        val extremes = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, .001f)
        tone.mapRow(extremes, false)
        assertTrue(extremes.all { it.isFinite() && it in 0f..1f })
    }
}
