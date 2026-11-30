package com.greenezone.gzphotoeditor.editor

import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularHdrPqOutputTest {
    @Test fun ordinaryPngGuardPreservesDisplayP3AndRefusesHlgAndMalformedColorSignals() {
        // Independent one-pixel RGB PNGs. Display P3 cICP is 12/13/0/1 per PNG 3.
        val displayP3 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAABGNJQ1AMDQABbgPj7wAAAA9JREFUeAEBBAD7/wCAgIADBAGBpB+QVwAAAABJRU5ErkJggg=="
        val hlg = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAABGNJQ1AJEgABTqf3kAAAAA9JREFUeAEBBAD7/wCAgIADBAGBpB+QVwAAAABJRU5ErkJggg=="
        val invalidMatrix = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAABGNJQ1AMDQEBdxjSrgAAAA9JREFUeAEBBAD7/wCAgIADBAGBpB+QVwAAAABJRU5ErkJggg=="
        fun checkColor(png: String) = Base64.getDecoder().decode(png).inputStream().use {
            PrecisionPng16.requireOrdinarySdrColor(it) {}
        }

        checkColor(displayP3)
        val hdrError = assertThrows(PrecisionPng16.UnsupportedOpenColorSignal::class.java) { checkColor(hlg) }
        assertTrue(hdrError.message.orEmpty().contains("HDR PNG"))
        val malformed = assertThrows(PrecisionPng16.UnsupportedOpenColorSignal::class.java) {
            checkColor(invalidMatrix)
        }
        assertTrue(malformed.message.orEmpty().contains("color metadata is invalid"))
    }

    @Test fun rec2020PqHasAbsoluteWhitePeakAndStraightAlpha() {
        val rgba = floatArrayOf(
            -1f, -1f, -1f, 0f,
            1f, 1f, 1f, .5f,
            10f, 10f, 10f, 1f,
            1f, 0f, 0f, .25f
        )
        val original = rgba.copyOf()
        val output = ShortArray(rgba.size)
        RegularHdrPqOutput(0f).encodeRow(rgba, hasAlpha = true, output = output) {}

        // Reference white is 203 cd/m²; values over the 1,000 cd/m² peak use code 49,271.
        // The final sample is sRGB red converted to linear Rec.2020 before the PQ EOTF inverse.
        assertArrayEquals(intArrayOf(
            0, 0, 0, 0,
            38_055, 38_055, 38_055, 32_768,
            49_271, 49_271, 49_271, 65_535,
            34_900, 21_431, 14_422, 16_384
        ), IntArray(output.size) { output[it].toInt() and 65_535 })
        assertArrayEquals(original, rgba, 0f)
    }
}
