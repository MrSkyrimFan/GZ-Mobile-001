package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularPrecisionAutoWhiteBalanceTest {
    @Test fun independentlyAdaptedNeutralPatchUsesTheExistingOwnedNativeCorrection() {
        val width = 16
        val height = 16
        val source = RegularLinearRows(true) { y, row ->
            val g = .13f + y * .023f
            for (x in 0 until width) {
                val at = x * 4
                when {
                    x >= 13 -> {
                        row[at] = .62f
                        row[at + 1] = .07f
                        row[at + 2] = .19f
                        row[at + 3] = 1f
                    }
                    x == 0 -> {
                        row[at] = .04f
                        row[at + 1] = .49f
                        row[at + 2] = .55f
                        row[at + 3] = 0f
                    }
                    else -> {
                        row[at] = (1.0359919302706249 * g).toFloat()
                        row[at + 1] = g
                        row[at + 2] = (.8688203470907645 * g).toFloat()
                        row[at + 3] = 1f
                    }
                }
            }
        }
        val adjustment = requireNotNull(RegularPrecisionAutoWhiteBalance.estimateFromLinearSrgb(width, height, source))
        assertEquals(-.55f, adjustment.warmth, .00001f)
        assertEquals(.35f, adjustment.tint, .00001f)
        val adapted = RegularPrecisionWhiteBalanceRows(width, height, adjustment,
            PrecisionTiff16.ColorSpace.SRGB, source)
        val row = FloatArray(width * 4)
        adapted.writeRow(9, row) {}
        assertTrue(row[5] in .30f..0.37f)
        assertEquals(row[5], row[4], .00001f)
        assertEquals(row[5], row[6], .00001f)
        assertEquals(1f, row[7], 0f)
        assertEquals(0f, row[3], 0f)
        assertEquals(.49f, row[1], 0f)
    }

    @Test fun neutralLinearDataReturnsTheCanonicalNoOp() {
        val neutral = RegularLinearRows(false) { y, row -> row.fill(.1f + y * .02f) }
        val result = requireNotNull(RegularPrecisionAutoWhiteBalance.estimateFromLinearSrgb(24, 24, neutral))
        assertEquals(RegularWhiteBalanceEdits(), result)
    }

    @Test fun refusesColorDominantFlatTransparentAndConflictingRegions() {
        val width = 16
        val height = 16
        val red = RegularLinearRows(false) { _, row ->
            for (x in 0 until width) {
                row[x * 3] = .54f
                row[x * 3 + 1] = .07f
                row[x * 3 + 2] = .06f
            }
        }
        val flat = RegularLinearRows(false) { _, row -> row.fill(.14f) }
        val transparent = RegularLinearRows(true) { _, row ->
            row.fill(.25f)
            for (x in 0 until width) row[x * 4 + 3] = 0f
        }
        val twoIlluminants = RegularLinearRows(false) { y, row ->
            val gray = .13f + y * .02f
            for (x in 0 until width) {
                row[x * 3] = gray * if (x < 8) .83f else 1.17f
                row[x * 3 + 1] = gray
                row[x * 3 + 2] = gray
            }
        }
        for (source in listOf(red, flat, transparent, twoIlluminants)) {
            assertNull(RegularPrecisionAutoWhiteBalance.estimateFromLinearSrgb(width, height, source))
        }
    }

    @Test fun aSmallLocatedPatchDoesNotSetTheWhiteBalanceForTheEntirePhoto() {
        val edge = 64
        val sameCorner = RegularLinearRows(false) { y, row ->
            row.fill(.01f)
            if (y < 4) {
                val g = .12f + y * .08f
                for (x in 0 until 3) {
                    row[x * 3] = (1.0359919302706249 * g).toFloat()
                    row[x * 3 + 1] = g
                    row[x * 3 + 2] = (.8688203470907645 * g).toFloat()
                }
            }
        }
        assertNull(RegularPrecisionAutoWhiteBalance.estimateFromLinearSrgb(edge, edge, sameCorner))
    }

    @Test fun boundsSamplingAndPropagatesCancellation() {
        val requested = mutableListOf<Int>()
        val source = RegularLinearRows(false) { y, row ->
            requested += y
            row.fill(.1f + y * .0002f)
        }
        assertEquals(RegularWhiteBalanceEdits(), RegularPrecisionAutoWhiteBalance.estimateFromLinearSrgb(3840, 2160, source))
        assertEquals(64, requested.size)
        assertEquals(requested.sorted().distinct(), requested)
        val canceled = IllegalStateException("Source retired")
        assertSame(canceled, assertThrows(IllegalStateException::class.java) {
            RegularPrecisionAutoWhiteBalance.estimateFromLinearSrgb(3840, 2160, source) { throw canceled }
        })
        assertEquals(64, requested.size)
    }
}
