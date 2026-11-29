package com.greenezone.gzphotoeditor.editor

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularStraightenRowsTest {
    @Test fun nonSquareLinearRampKeepsSignedAndBrightSamplesAcrossTileAndBandEdges() = inScratch { directory ->
        val width = 130
        val height = 55
        var rowsRead = 0
        val source = RegularLinearRows(false) { y, row ->
            assertEquals(rowsRead++, y)
            for (x in 0 until width) {
                val i = x * 3
                row[i] = -.4f + x / 80f + y / 150f
                row[i + 1] = 1.4f + x / 170f - y / 65f
                row[i + 2] = .12f + x / 250f + y / 90f
            }
        }
        RegularHorizontalPerspective.openStraighten(directory, width, height, 15f, source) {}.use { rotation ->
            assertEquals(height, rowsRead)
            val row = FloatArray(width * 4)
            fun sample(x: Int, y: Int, r: Float, g: Float, b: Float) {
                rotation.writeRow(y, row) {}
                assertArrayEquals("linear RGBA ($x,$y)", floatArrayOf(r, g, b, 1f),
                    row.copyOfRange(x * 4, x * 4 + 4), .000002f)
            }
            // These are independent analytic evaluations of the source linear ramp
            // at the inverse pixel lattice, using sin(15°)=(sqrt(6)-sqrt(2))/4.
            sample(65, 25, .572074819f, 1.395534888f, .654958397f)
            sample(64, 24, .552051463f, 1.399209072f, .642202676f)
            sample(63, 23, .532028107f, 1.402883257f, .629446954f)
            sample(66, 48, .804942534f, 1.098426192f, .926605397f)
            sample(8, 20, -.066169813f, .911390909f, .539807111f)
            sample(110, 15, .941014947f, 1.963782876f, .581737670f)
            rotation.writeRow(0, row) {}
            assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f), row.copyOfRange(0, 4), 0f)
            assertEquals(height, rowsRead)
        }
        assertEquals(emptyList<String>(), directory.list().orEmpty().toList())
    }

    @Test fun partialAlphaInterpolatesCoverageWithoutHiddenNeighborColor() = inScratch { directory ->
        val source = RegularLinearRows(true) { y, row ->
            for (x in 0 until 7) {
                val i = x * 4
                row[i] = 1000f
                row[i + 1] = 800f
                row[i + 2] = -250f
                row[i + 3] = 0f
            }
            if (y == 0) floatArrayOf(2f, -.25f, .125f, .75f).copyInto(row)
        }
        RegularHorizontalPerspective.openStraighten(directory, 7, 5, 15f, source) {}.use { rotation ->
            val row = FloatArray(7 * 4)
            rotation.writeRow(0, row) {}
            // At destination (0,0), the source is (-.415415569,.844605483).
            // Only source (0,0) contributes nonzero alpha. The other colors are hidden.
            assertArrayEquals(floatArrayOf(2f, -.25f, .125f, .068130912f), row.copyOfRange(0, 4), .000001f)
            assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f), row.copyOfRange(24, 28), 0f)
        }
        assertEquals(emptyList<String>(), directory.list().orEmpty().toList())
    }

    @Test fun cancellationDoesNotLeaveAPartialFileOrPublishAnUnfinishedBand() = inScratch { directory ->
        var rowsRead = 0
        val source = RegularLinearRows(false) { _, row -> rowsRead++; row.fill(.25f) }
        assertThrows(CancellationException::class.java) {
            RegularHorizontalPerspective.openStraighten(directory, 27, 33, -15f, source) {
                if (rowsRead == 3) throw CancellationException("Stop staging")
            }
        }
        assertEquals(3, rowsRead)
        assertEquals(emptyList<String>(), directory.list().orEmpty().toList())
        assertThrows(IllegalArgumentException::class.java) {
            RegularHorizontalPerspective.openStraighten(directory, 27, 33, 15.01f, source) {}
        }
        RegularHorizontalPerspective.openStraighten(directory, 27, 33, -15f, source) {}.use { rotation ->
            val output = FloatArray(27 * 4) { -9f }
            var checks = 0
            assertThrows(CancellationException::class.java) {
                rotation.writeRow(16, output) { if (++checks == 5) throw CancellationException("Stop band") }
            }
            assertTrue(output.all { it == -9f })
            rotation.writeRow(16, output) {}
            assertArrayEquals(floatArrayOf(.25f, .25f, .25f, 1f), output.copyOfRange(52, 56), 0f)
        }
        assertEquals(emptyList<String>(), directory.list().orEmpty().toList())
    }

    private fun inScratch(test: (File) -> Unit) {
        val directory = Files.createTempDirectory("regular-straighten-").toFile()
        try {
            test(directory)
        } finally {
            directory.deleteRecursively()
        }
    }
}
