package com.greenezone.gzphotoeditor.editor

import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProSampledHealingTest {
    private val size = ProPixelSize(24, 16)
    private val target = ProCloneTarget("63000000-0000-4000-8000-000000000001", "source-placement", 0L, size)
    private val stroke = ProCloneStroke(point(4, 6), ProMaskStroke(listOf(point(17, 6)), .07f, 255))
    private val original = IntArray(size.pixelCount.toInt()) { index ->
        when {
            index == 6 * size.width + 4 -> rgb(90, 110, 130)
            index % size.width < 12 -> rgb(40, 70, 100)
            else -> rgb(150, 160, 170)
        }
    }

    @Test fun aDonorResidualUsesTheTargetsIndependentChannelMeans() {
        val sourceBefore = original.copyOf()
        val reads = mutableListOf<ProCloneRegion>()
        val patch = requireNotNull(ProSampledHealing.capture(target, 1, stroke) { region, pixels ->
            reads += region
            read(region, pixels)
        })
        val extent = patch.ref.region
        val data = patch.copyPixels()
        fun value(x: Int, y: Int): Int = data[(y - extent.top) * extent.width + x - extent.left]
        // A 5x5 donor window averages (42, 71.6, 101.2). The original target box is (150, 160, 170).
        assertEquals(rgb(198, 198, 199), value(4, 6))
        assertEquals(rgb(148, 158, 169), value(5, 6))
        assertEquals(2, reads.size)
        assertTrue(reads.all { it.pixelCount < original.size })
        assertTrue(reads.first().left < 4 && reads.last().left >= 12)
        assertArrayEquals(sourceBefore, original)
    }

    @Test fun partialAlphaAtTheDestinationRejectsTheWholeStroke() {
        val transparent = original.copyOf()
        transparent[6 * size.width + 17] = 0x00445566
        val failed = runCatching {
            ProSampledHealing.capture(target, 2, stroke) { region, pixels -> read(region, pixels, transparent) }
        }.exceptionOrNull()
        assertTrue(failed is ProSampledHealing.NeedsOpaquePhoto)
    }

    @Test fun cancellationAfterTheFirstReadCannotPublishAPatch() {
        var reads = 0
        val result = runCatching {
            ProSampledHealing.capture(target, 3, stroke, checkActive = {
                if (reads != 0) throw CancellationException("test donor canceled")
            }) { region, pixels ->
                reads++
                read(region, pixels)
            }
        }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertEquals(1, reads)
    }

    private fun read(region: ProCloneRegion, pixels: IntArray, source: IntArray = original) {
        for (row in 0 until region.height) {
            val start = (region.top + row) * size.width + region.left
            source.copyInto(pixels, row * region.width, start, start + region.width)
        }
    }

    private fun point(x: Int, y: Int) = ProMaskPoint((x + .5f) / size.width, (y + .5f) / size.height)
    private fun rgb(red: Int, green: Int, blue: Int): Int =
        -0x1000000 or (red shl 16) or (green shl 8) or blue
}
