package com.greenezone.gzphotoeditor.editor

import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ProSubjectMatteRefinementTest {
    @Test fun oddTailAndBothTileSeamsMatchAnIndependentNativeNeighborhood() {
        val size = ProPixelSize(259, 137)
        val source = ByteArray(size.pixelCount.toInt()) { i ->
            val x = i % size.width
            val y = i / size.width
            if ((x + y) % 17 == 0) 0 else ((x * 31 + y * 47 + x * y) and 255).toByte()
        }
        val before = source.copyOf()
        fun read(x: Int, y: Int) =
            if (x in 0 until size.width && y in 0 until size.height) source[y * size.width + x].toInt() and 255 else 0
        val radius = 3
        for (operation in ProSubjectMatteOperation.entries) {
            val output = refineSubjectCoverage(size, source, ProSubjectMatteRefinement(operation, radius))
            for (y in 0 until size.height) for (x in 0 until size.width) {
                var extreme = if (operation == ProSubjectMatteOperation.GROW) 0 else 255
                var sum = 0
                var weight = 0
                for (dy in -radius..radius) for (dx in -radius..radius) {
                    val alpha = read(x + dx, y + dy)
                    if (dx * dx + dy * dy <= radius * radius) {
                        extreme = if (operation == ProSubjectMatteOperation.GROW) maxOf(extreme, alpha)
                            else minOf(extreme, alpha)
                    }
                    val tap = (radius + 1 - abs(dx)) * (radius + 1 - abs(dy))
                    sum += alpha * tap
                    weight += tap
                }
                val expected = if (operation == ProSubjectMatteOperation.FEATHER) (sum + weight / 2) / weight else extreme
                assertEquals("${operation.name} ($x,$y)", expected, output[y * size.width + x].toInt() and 255)
            }
        }
        assertArrayEquals(before, source)
    }

    @Test fun extendedSourceRefinesOriginalCoverageAtTwoTileSeams() {
        val size = ProPixelSize(1_024, 768)
        val basis = ProSubjectBasis("80000000-0000-4000-8000-000000000001",
            "80000000-0000-4000-8000-000000000002", ProMaskSourceRef("a".repeat(64), 1L, size))
        val source = ByteArray(size.pixelCount.toInt())
        source[127 + 128 * size.width] = 255.toByte()
        val matte = ProSubjectMask.restoreExtended(basis, size, source)

        val feathered = ProSubjectMatteRefinement(ProSubjectMatteOperation.FEATHER, 2).apply(matte) {}
        assertEquals(28, feathered.coverageAt(127, 128))
        assertEquals(19, feathered.coverageAt(128, 128))
        assertEquals(13, feathered.coverageAt(128, 127))
        assertEquals(0, feathered.coverageAt(130, 128))

        val grown = ProSubjectMatteRefinement(ProSubjectMatteOperation.GROW, 2).apply(matte) {}
        assertEquals(255, grown.coverageAt(129, 128))
        assertEquals(0, grown.coverageAt(129, 127))
        assertEquals(255, matte.coverageAt(127, 128))
        assertEquals(0, matte.coverageAt(128, 128))
    }

    @Test fun cancelledOrOversizedWorkDoesNotWriteOriginalCoverage() {
        val size = ProPixelSize(259, 129)
        val source = ByteArray(size.pixelCount.toInt()) { (it and 255).toByte() }
        val before = source.copyOf()
        val recipe = ProSubjectMatteRefinement(ProSubjectMatteOperation.GROW, 8)
        class Cancelled : RuntimeException()
        var checkpoints = 0
        assertThrows(Cancelled::class.java) {
            refineSubjectCoverage(size, source, recipe) {
                if (++checkpoints == 300) throw Cancelled()
            }
        }
        assertEquals(300, checkpoints)
        assertArrayEquals(before, source)
        assertThrows(IllegalArgumentException::class.java) {
            refineSubjectCoverage(ProPixelSize(769, 1), ByteArray(769), recipe)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProSubjectMatteRefinement(ProSubjectMatteOperation.FEATHER, 0)
        }
    }
}
