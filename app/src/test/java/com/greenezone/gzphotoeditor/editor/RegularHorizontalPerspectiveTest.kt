package com.greenezone.gzphotoeditor.editor

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class RegularHorizontalPerspectiveTest {
    @Test fun horizontalConvergenceAndAlphaHaveIndependentKnownAnswers() = inScratch { directory ->
        val input = RegularLinearRows(true) { _, row ->
            for (x in 0..4) for (y in 0..3) {
                row[x * 4 + y] = when (y) {
                    0 -> x / 10f
                    1 -> -.5f
                    2 -> 2f
                    else -> 1f
                }
            }
        }
        RegularHorizontalPerspective.open(directory, 5, 5, 1f, input) {}.use { warp ->
            val row = FloatArray(20)
            warp.writeRow(0, row) {}
            assertArrayEquals(floatArrayOf(0f, -.5f, 2f, .25f), row.copyOfRange(0, 4), .000001f)
            assertArrayEquals(floatArrayOf(8f / 90f, -.5f, 2f, 7f / 9f), row.copyOfRange(4, 8), .000001f)
            warp.writeRow(1, row) {}
            assertArrayEquals(floatArrayOf(8f / 90f, -.5f, 2f, 1f), row.copyOfRange(4, 8), .000001f)
            assertArrayEquals(floatArrayOf(.2f, -.5f, 2f, 1f), row.copyOfRange(8, 12), .000001f)
        }
        assertArrayEquals(emptyArray<String>(), directory.list())
    }

    @Test fun tilingAndBandBoundariesKeepConsistentOpaqueInteriorAndReadSourceOnlyOnce() = inScratch { directory ->
        val width = 127
        val height = 640
        var sourceRows = 0
        val input = RegularLinearRows(true) { y, row ->
            assertEquals(sourceRows++, y)
            for (x in 0 until width) {
                row[x * 4] = 1.25f
                row[x * 4 + 1] = -.25f
                row[x * 4 + 2] = .25f
                row[x * 4 + 3] = .5f
            }
        }
        RegularHorizontalPerspective.open(directory, width, height, -1f, input) {}.use { warp ->
            assertEquals(height, sourceRows)
            val row = FloatArray(width * 4)
            for (y in listOf(239, 240, 263, 264, 320, 359, 240)) {
                warp.writeRow(y, row) {}
                for (x in 16 until width - 18) {
                    assertArrayEquals("seam ($x,$y)", floatArrayOf(1.25f, -.25f, .25f, .5f),
                        row.copyOfRange(x * 4, x * 4 + 4), .000001f)
                }
            }
            assertEquals(height, sourceRows)
        }
    }

    @Test fun cancellationOrMalformedScratchCannotPublishPartialRows() = inScratch { directory ->
        val input = RegularLinearRows(false) { _, row -> row.fill(.25f) }
        assertThrows(CancellationException::class.java) {
            var check = 0
            RegularHorizontalPerspective.open(directory, 27, 33, 1f, input) {
                if (++check == 4) throw CancellationException()
            }
        }
        assertArrayEquals(emptyArray<String>(), directory.list())
        assertThrows(IllegalArgumentException::class.java) {
            RegularHorizontalPerspective.open(directory, 27, 33, 1f, RegularLinearRows(false) { _, _ -> }) {}
        }
        assertArrayEquals(emptyArray<String>(), directory.list())
        RegularHorizontalPerspective.open(directory, 27, 33, 1f, input) {}.use { warp ->
            val output = FloatArray(27 * 4) { -10f }
            var check = 0
            assertThrows(CancellationException::class.java) {
                warp.writeRow(12, output) { if (++check == 5) throw CancellationException() }
            }
            assertTrue(output.all { it == -10f })
            warp.writeRow(12, output) {}
            assertEquals(.25f, output[4 * 13], 0f)
        }
        assertArrayEquals(emptyArray<String>(), directory.list())
    }

    @Test fun horizontalWireIsOptionalAndKeepsCanonicalVerticalRecordsExact() {
        val prior = EditDocument(precisionPerspective = RegularPerspectiveEdits(vertical = .5f))
        val next = prior.copy(precisionPerspective = prior.precisionPerspective.copy(horizontal = -.75f))
        val old = EditDocumentCodec.encode(prior)
        val current = EditDocumentCodec.encode(next)
        val key = "precision.perspective="
        val vertical = key + prior.precisionPerspective.wire()
        val both = key + next.precisionPerspective.wire()
        assertTrue(old.lineSequence().contains("version=10"))
        assertTrue(current.lineSequence().contains("version=11"))
        assertEquals(old, current.replace(both, vertical).replace("version=11", "version=10"))
        assertEquals(prior, EditDocumentCodec.decode(old))
        assertEquals(next, EditDocumentCodec.decode(current))
        assertEquals(next, EditDocumentCodec.decode(EditDocumentCodec.encode(next)))
        assertNull(EditDocumentCodec.decode(current.replace("version=11", "version=10")))
        assertNull(EditDocumentCodec.decode(old.replace("version=10", "version=11")))
        assertNull(EditDocumentCodec.decode(current.replace(both, vertical + ",0")))
        assertNull(EditDocumentCodec.decode(current.replace(both, vertical + ",2143289344")))
    }

    private fun inScratch(test: (File) -> Unit) {
        val directory = Files.createTempDirectory("horizontal-perspective-").toFile()
        try { test(directory) } finally { directory.deleteRecursively() }
    }
}
