package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.*
import org.junit.Test

/** Exact color memo behavior; the existing Android reader tests retain the uncached scalar oracle. */
class GifYuvColorCacheTest {
    private fun packed(y: Int, u: Int, v: Int): Int = y or (u shl 8) or (v shl 16)
    private fun exact(sample: Int, color: EditedVideoPreviewReader.PreviewColor): Int =
        color.pixel(sample and 255, (sample ushr 8) and 255, (sample ushr 16) and 255)

    @Test fun repeatedSamplesReuseExactArgbAcrossFreshEquivalentColorObjects() {
        val cache = EditedVideoPreviewReader.YuvColorCache()
        val sample = packed(128, 98, 169)
        val expected = exact(sample, EditedVideoPreviewReader.PreviewColor(hd = true, fullRange = false))
        repeat(100) {
            // Decoder metadata creates fresh PreviewColor objects on successive frames.
            val color = EditedVideoPreviewReader.PreviewColor(hd = true, fullRange = false)
            assertEquals(expected, cache.pixel(sample, color))
        }
        assertEquals(1L, cache.misses)
        assertEquals(99L, cache.hits)
        assertEquals(32 * 1024, cache.storageBytes)
        val independentReader = EditedVideoPreviewReader.YuvColorCache()
        assertEquals(expected, independentReader.pixel(sample,
            EditedVideoPreviewReader.PreviewColor(hd = true, fullRange = false)))
        assertEquals("A different reader must not inherit entries", 1L, independentReader.misses)
        assertEquals(0L, independentReader.hits)
        assertEquals(99L, cache.hits)
    }

    @Test fun moreThanCapacityReplacementsAlwaysRecomputeTheExactOriginalConversion() {
        val cache = EditedVideoPreviewReader.YuvColorCache()
        val color = EditedVideoPreviewReader.PreviewColor(hd = false, fullRange = false)
        // Odd multiplication gives distinct 24-bit keys here; more than twice the cache capacity.
        val samples = IntArray(8193) { (it * 104_729) and 0x00ffffff }
        for (sample in samples) assertEquals(exact(sample, color), cache.pixel(sample, color))
        val firstPassMisses = cache.misses
        assertEquals(samples.size.toLong(), firstPassMisses)
        for (index in samples.indices.reversed()) {
            val sample = samples[index]
            assertEquals("An evicted/colliding key must not reuse another color",
                exact(sample, color), cache.pixel(sample, color))
        }
        assertTrue("Revisiting more entries than fit must recompute evicted colors", cache.misses > firstPassMisses)
        assertEquals("Replacements must not grow retained storage", 32 * 1024, cache.storageBytes)
        val sample = samples[0]
        val hitsBefore = cache.hits
        assertEquals(exact(sample, color), cache.pixel(sample, color))
        assertEquals(hitsBefore + 1L, cache.hits)
    }

    @Test fun everyMatrixAndRangeIdentityKeepsItsOwnExactColorWhenMetadataChanges() {
        val cache = EditedVideoPreviewReader.YuvColorCache()
        val sample = packed(128, 98, 169)
        val matrices = listOf(
            EditedVideoPreviewReader.PreviewColor(hd = false, fullRange = false),
            EditedVideoPreviewReader.PreviewColor(hd = false, fullRange = true),
            EditedVideoPreviewReader.PreviewColor(hd = true, fullRange = false),
            EditedVideoPreviewReader.PreviewColor(hd = true, fullRange = true)
        )
        assertEquals("The fixture must distinguish every matrix/range pair",
            4, matrices.map { exact(sample, it) }.toSet().size)
        repeat(20) { round ->
            for (index in matrices.indices) {
                val color = matrices[(index + round) % matrices.size]
                assertEquals(exact(sample, color), cache.pixel(sample, color))
                assertEquals(exact(sample, color), cache.pixel(sample, color))
            }
        }
        assertTrue(cache.hits >= 80L)
        assertTrue("All four color identities need an original conversion", cache.misses >= 4L)
        assertEquals(32 * 1024, cache.storageBytes)
    }

    @Test fun channelExtremesAndZeroKeyRetainOpaqueExactArgb() {
        val cache = EditedVideoPreviewReader.YuvColorCache()
        val levels = intArrayOf(0, 1, 15, 16, 128, 235, 254, 255)
        for (hd in listOf(false, true)) for (fullRange in listOf(false, true)) {
            val color = EditedVideoPreviewReader.PreviewColor(hd, fullRange)
            for (y in levels) for (u in levels) for (v in levels) {
                val sample = packed(y, u, v)
                val actual = cache.pixel(sample, color)
                assertEquals(exact(sample, color), actual)
                assertEquals("Memoization must preserve opaque ARGB", 255, actual ushr 24)
            }
        }
        assertEquals(32 * 1024, cache.storageBytes)
    }

    @Test fun identicalLumaCopiesTheCompletePreviousOutputRow() {
        val cache = EditedVideoPreviewReader.YuvColorCache()
        val previousLuma = byteArrayOf(17, 99, -1)
        val currentLuma = byteArrayOf(17, 99, -1)
        // Three source samples have already expanded to a five-pixel output row.
        val pixels = intArrayOf(17, 11, 11, 22, 33, 33, 0, 0, 0, 0, 0, 17)
        assertTrue(cache.reuseOriginalArgbRow(currentLuma, previousLuma, pixels, offset = 6, width = 5))
        val expected = intArrayOf(17, 11, 11, 22, 33, 33, 11, 11, 22, 33, 33, 17)
        assertArrayEquals(expected, pixels)
        assertEquals(1L, cache.reusedArgbRows)

        currentLuma[2] = -2
        pixels.fill(0, fromIndex = 6, toIndex = 11)
        assertFalse(cache.reuseOriginalArgbRow(currentLuma, previousLuma, pixels, offset = 6, width = 5))
        assertArrayEquals(intArrayOf(17, 11, 11, 22, 33, 33, 0, 0, 0, 0, 0, 17), pixels)
        assertEquals(1L, cache.reusedArgbRows)
        assertEquals(32 * 1024, cache.storageBytes)
    }

    @Test fun originalRowsMatchScalarColorAcrossCropParityAndPlaneStrides() {
        val cache = EditedVideoPreviewReader.YuvColorCache()
        val yValues = byteArrayOf(0, 17, 17, 99, 99, 99, 99, 7, -1, 60, 60)
        for (hd in listOf(false, true)) for (fullRange in listOf(false, true)) {
            val color = EditedVideoPreviewReader.PreviewColor(hd, fullRange)
            for (oddLeft in listOf(false, true)) for (width in 1..yValues.size) {
                for (stride in 1..2) {
                    val u = ByteArray(8 * stride) { if (it % stride == 0) (34 + it * 15).toByte() else -1 }
                    val v = ByteArray(8 * stride) { if (it % stride == 0) (223 - it * 17).toByte() else -1 }
                    val destination = IntArray(width + 2) { 17 }
                    cache.copyOriginalRow(yValues, u, v, stride, stride, width, oddLeft, destination, 1, color)
                    assertEquals(17, destination.first())
                    assertEquals(17, destination.last())
                    for (x in 0 until width) {
                        val chroma = (x + if (oddLeft) 1 else 0) / 2 * stride
                        assertEquals(
                            color.pixel(yValues[x].toInt() and 255, u[chroma].toInt() and 255, v[chroma].toInt() and 255),
                            destination[x + 1]
                        )
                    }
                }
            }
        }
    }
}
