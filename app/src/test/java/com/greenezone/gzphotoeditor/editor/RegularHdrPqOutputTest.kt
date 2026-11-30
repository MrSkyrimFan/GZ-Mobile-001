package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class RegularHdrPqOutputTest {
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
