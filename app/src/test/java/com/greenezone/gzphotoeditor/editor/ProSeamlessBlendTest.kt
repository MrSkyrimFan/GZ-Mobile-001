package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ProSeamlessBlendTest {
    @Test fun twoConnectedCellsUseDonorGradientAndTargetBoundaryIndependently() {
        val width = 7
        val donor = IntArray(35) { gray(75) }
        val target = IntArray(35) { gray(75) }
        val p = 2 * width + 2
        val q = p + 1
        donor[p] = gray(120)
        donor[q] = gray(35)
        target[p] = gray(80)
        target[q] = gray(80)
        target[p - 1] = gray(65)
        target[p - width] = gray(105)
        target[p + width] = gray(85)
        target[q + 1] = gray(125)
        target[q - width] = gray(95)
        target[q + width] = gray(95)
        val originals = target.copyOf()
        val donorBefore = donor.copyOf()
        val coverage = IntArray(35).apply { this[p] = 16; this[q] = 255 }
        // Independent 4a-b=30; 4b-a=90. The corrections are 14 and 26.
        val expected = target.copyOf().apply { this[p] = gray(134); this[q] = gray(61) }
        assertArrayEquals(expected, ProSeamlessBlend.solve(width, 5, donor, target, coverage))
        assertArrayEquals(originals, target)
        assertArrayEquals(donorBefore, donor)
    }

    @Test fun signedCorrectionAndZeroOutsideCannotInventOpacity() {
        val target = IntArray(25) { gray(40) }
        val donor = IntArray(25) { gray(80) }.apply { this[12] = gray(100) }
        val coverage = IntArray(25).apply { this[12] = 255 }
        val expected = target.copyOf().apply { this[12] = gray(60) }
        assertArrayEquals(expected, ProSeamlessBlend.solve(5, 5, donor, target, coverage))
        assertNull(ProSeamlessBlend.solve(5, 5, target, target, coverage))
        val halfAlpha = donor.copyOf().apply { this[13] = 0x7f505050 }
        assertThrows(ProSeamlessBlend.Declined::class.java) {
            ProSeamlessBlend.solve(5, 5, halfAlpha, target, coverage)
        }
        assertThrows(ProSeamlessBlend.Declined::class.java) {
            ProSeamlessBlend.solve(5, 5, donor, target, IntArray(25).apply { this[10] = 255 })
        }
        class Halt : RuntimeException()
        assertThrows(Halt::class.java) {
            var checks = 0
            ProSeamlessBlend.solve(5, 5, donor, target, coverage) {
                if (++checks == 7) throw Halt()
            }
        }
    }

    @Test fun asymmetricSourceUsesIntegerCenterTranslationAndBoundedPairedPatch() {
        val size = ProPixelSize(119, 73)
        val target = ProCloneTarget("e0c81616-9a03-41c1-a107-3a919c5b2121", "placement", 0, size)
        val donor = ProSeamlessBlend.nativeCenter(ProMaskPoint(.2f, .4f), size)
        val anchor = ProSeamlessBlend.nativeCenter(ProMaskPoint(.7f, .55f), size)
        val stroke = ProCloneStroke(donor, ProMaskStroke(listOf(anchor), .02f, 255))
        val delta = ProSeamlessBlend.offset(stroke, size)
        assertEquals(ProSeamlessBlend.Offset(-60, -11), delta)
        val donorRegion = requireNotNull(stroke.donorRegionFor(target))
        val receiver = ProSeamlessBlend.targetRegion(stroke, target, donorRegion)
        assertEquals(ProCloneRegion(donorRegion.left + 60, donorRegion.top + 11,
            donorRegion.width, donorRegion.height), receiver)
        val margin = ProCloneRegion(0, 0, 65, 4)
        assertNull(ProSeamlessBlend.targetRegion(stroke, target, margin))
        assertNull(ProSeamlessBlend.offset(stroke.copy(donor = ProMaskPoint(.2f, .4f)), size))
        assertNotNull(ProSeamlessBlend.offset(stroke, size))
    }

    private fun gray(value: Int): Int = -0x1000000 or (value shl 16) or (value shl 8) or value
}
