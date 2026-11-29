package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class ProSubjectOpacityTest {
    @Test fun signedOpacityIsMonotoneAndPreservesHardEndpoints() {
        val raised = ProSubjectOpacity(100).lookup()
        val lowered = ProSubjectOpacity(-100).lookup()
        assertEquals(listOf(0, 112, 192, 239, 255), listOf(0, 64, 128, 192, 255).map { raised[it] })
        assertEquals(listOf(0, 16, 64, 145, 255), listOf(0, 64, 128, 192, 255).map { lowered[it] })
        for (amount in -100..100) {
            if (amount == 0) continue
            val curve = ProSubjectOpacity(amount).lookup()
            assertEquals(0, curve.first())
            assertEquals(255, curve.last())
            for (index in 1 until curve.size) assertTrue(curve[index - 1] <= curve[index])
        }
        assertThrows(IllegalArgumentException::class.java) { ProSubjectOpacity(0) }
        assertThrows(IllegalArgumentException::class.java) { ProSubjectOpacity(101) }
    }

    @Test fun correctionRunsOnNativeSamplesBeforeProjectionAndPreservesCanceledDestination() {
        val size = ProPixelSize(4, 1)
        val source = ProMaskSourceRef("1".repeat(64), 9L, size)
        val basis = ProSubjectBasis("1ea9c72b-1c19-4688-abcb-9e1698173b08", "portrait", source)
        val samples = byteArrayOf(0, -1, 64, -128)
        val mask = ProSubjectMask.restore(basis, size, samples)
        val twoBoundaries = ProMaskRegion(2, 1, .25, .5, .5, 0.0, 0.0, 1.0)
        val result = IntArray(2)
        val curve = ProSubjectOpacity(100).lookup()
        mask.write(twoBoundaries, result, checkActive = {})
        assertArrayEquals(intArrayOf(128, 96), result)
        mask.write(twoBoundaries, result, checkActive = {}, opacity = curve)
        // The hard edge remains (0 + 255)/2. The soft edge is (112 + 192)/2.
        assertArrayEquals(intArrayOf(128, 152), result)
        assertArrayEquals(samples, mask.copySamples())

        result.fill(-42)
        var calls = 0
        assertThrows(CancellationException::class.java) {
            mask.write(twoBoundaries, result, checkActive = {
                if (++calls == 3) throw CancellationException()
            }, opacity = curve)
        }
        assertArrayEquals(intArrayOf(-42, -42), result)
        assertArrayEquals(samples, mask.copySamples())
    }
}
