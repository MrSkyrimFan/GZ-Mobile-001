package com.greenezone.gzphotoeditor.editor

import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularPrecisionAutoToneTest {
    @Test fun linearPercentilesProtectTheHighlightAndLiftExistingShadows() {
        val source = grayscale { x, _ ->
            when {
                x < 4 -> .004f
                x < 42 -> .12f
                x < 58 -> .45f
                else -> .8f
            }
        }
        val suggestion = requireNotNull(RegularPrecisionAutoTone.estimateFromLinearSrgb(WIDTH, HEIGHT, source))
        assertEquals(.45f, suggestion.exposure, 0f)
        assertEquals(.12f, suggestion.tone.shadowsEv, 0f)
        assertEquals(-.21733924f, suggestion.tone.highlightsEv, .000001f)
        val row = FloatArray(WIDTH * 3)
        val tone = RegularPrecisionToneRows(WIDTH, HEIGHT, suggestion.tone, PrecisionTiff16.ColorSpace.SRGB, source)
        tone.writeRow(HEIGHT / 2, row) {}
        val exposure = 2.0.pow(suggestion.exposure.toDouble())
        assertEquals(.94, row[63 * 3] * exposure, .000002)
        assertTrue(row[0] > .004f)
        // The .12 midtone is still partly inside the established native shadow band.
        assertEquals(0.123037450f, row[20 * 3], .0000001f)
    }

    @Test fun stillProtectsBrightNativeValuesWithTheBoundedHighlightAndExposureControls() {
        val source = grayscale { x, _ ->
            when {
                x < 4 -> 0f
                x < 58 -> .20f
                else -> 1.8f
            }
        }
        val suggestion = requireNotNull(RegularPrecisionAutoTone.estimateFromLinearSrgb(WIDTH, HEIGHT, source))
        assertEquals(0f, suggestion.tone.shadowsEv, 0f)
        assertEquals(-.55f, suggestion.tone.highlightsEv, 0f)
        assertTrue(suggestion.exposure < 0f)
        val row = FloatArray(WIDTH * 3)
        RegularPrecisionToneRows(WIDTH, HEIGHT, suggestion.tone, PrecisionTiff16.ColorSpace.SRGB, source)
            .writeRow(0, row) {}
        assertEquals(0f, row[0], 0f)
        assertEquals(.94, row[63 * 3] * 2.0.pow(suggestion.exposure.toDouble()), .000002)
    }

    @Test fun flatTransparentAndEntirelyNonvisibleInputHasNoRecommendation() {
        assertNull(RegularPrecisionAutoTone.estimateFromLinearSrgb(WIDTH, HEIGHT, grayscale { _, _ -> .16f }))
        val transparent = RegularLinearRows(true) { y, dst ->
            for (x in 0 until WIDTH) {
                val at = x * 4
                repeat(3) { dst[at + it] = y * .018f }
                dst[at + 3] = 0f
            }
        }
        assertNull(RegularPrecisionAutoTone.estimateFromLinearSrgb(WIDTH, HEIGHT, transparent))
        assertNull(RegularPrecisionAutoTone.estimateFromLinearSrgb(WIDTH, HEIGHT, grayscale { _, _ -> -.8f }))
    }

    @Test fun samplesOnlySixtyFourRowsAndRespectsSourceCancellation() {
        val touched = mutableListOf<Int>()
        val source = RegularLinearRows(false) { y, dst ->
            touched.add(y)
            dst.fill(.08f + y * .0002f)
        }
        requireNotNull(RegularPrecisionAutoTone.estimateFromLinearSrgb(3840, 2160, source))
        assertEquals(64, touched.distinct().size)
        val canceled = IllegalStateException("Source retired")
        assertSame(canceled, assertThrows(IllegalStateException::class.java) {
            RegularPrecisionAutoTone.estimateFromLinearSrgb(3840, 2160, source) { throw canceled }
        })
        assertEquals(64, touched.size)
    }

    private fun grayscale(sample: (Int, Int) -> Float) = RegularLinearRows(false) { y, dst ->
        for (x in 0 until WIDTH) {
            val value = sample(x, y)
            repeat(3) { dst[x * 3 + it] = value }
        }
    }

    private companion object {
        const val WIDTH = 64
        const val HEIGHT = 16
    }
}
