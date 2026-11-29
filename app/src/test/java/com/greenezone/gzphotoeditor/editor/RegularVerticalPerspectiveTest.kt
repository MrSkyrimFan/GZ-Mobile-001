package com.greenezone.gzphotoeditor.editor

import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class RegularVerticalPerspectiveTest {
    @Test fun calibratedGridUsesSignedConvergenceWithoutClippingLinearValues() {
        val positive = grid(RegularPerspectiveEdits(1f))
        val negative = grid(RegularPerspectiveEdits(-1f))
        val upper = FloatArray(20)
        val middle = FloatArray(20)
        val reflected = FloatArray(20)
        positive.writeRow(1, upper)
        positive.writeRow(2, middle)
        negative.writeRow(3, reflected)
        // A pixel one unit above and to the right of center uses denominator 9/10.
        // Its source X,Y are 28/9 and 8/9 on this five-square sensor grid.
        assertArrayEquals(floatArrayOf(28f / 90f, 8f / 90f, 1.5f, 1f),
            upper.copyOfRange(12, 16), .000001f)
        assertArrayEquals(floatArrayOf(.3f, .2f, 1.5f, 1f), middle.copyOfRange(12, 16), .000001f)
        assertEquals(upper[12], reflected[12], .000001f)
        assertEquals(.4f - upper[13], reflected[13], .000001f)
        assertEquals(7f / 9f, upper[3], .000001f)
        assertEquals(upper[3], reflected[3], .000001f)
        // A sample outside both axes carries a quarter coverage but retains its source RGB.
        positive.writeRow(0, upper)
        assertArrayEquals(floatArrayOf(0f, 0f, -2f, .25f), upper.copyOfRange(0, 4), .000001f)
    }

    @Test fun straightAlphaIsWeightedBeforeInterpolationAndHiddenColorCannotFringe() {
        val perspective = RegularVerticalPerspective(5, 5, true, RegularPerspectiveEdits(1f)) { _, row ->
            for (x in 0..4) {
                val values = when (x) {
                    0 -> floatArrayOf(100f, 100f, 100f, 0f)
                    1 -> floatArrayOf(0f, -.5f, 2f, .25f)
                    2 -> floatArrayOf(1f, -.5f, 4f, .75f)
                    else -> floatArrayOf(0f, 0f, 0f, 1f)
                }
                values.copyInto(row, x * 4)
            }
        }
        val output = FloatArray(20)
        perspective.writeRow(3, output)
        // At x=1, source x=12/11. Contributions are 10/11×1/4 and 1/11×3/4.
        assertArrayEquals(floatArrayOf(3f / 13f, -.5f, 32f / 13f, 13f / 44f),
            output.copyOfRange(4, 8), .000001f)
        assertArrayEquals(floatArrayOf(0f, -.5f, 2f, 1f / 22f), output.copyOfRange(0, 4), .000001f)
    }

    @Test fun rowWorkRemainsBoundedAndNeverPublishesACanceledOrMalformedRow() {
        val width = 160
        val height = 29
        var malformed = true
        var reads = 0
        val perspective = RegularVerticalPerspective(width, height, false, RegularPerspectiveEdits(1f)) { _, row ->
            reads++
            if (malformed) row[0] = 1f else row.fill(.25f)
        }
        val row = FloatArray(width * 4) { -10f }
        assertThrows(IllegalArgumentException::class.java) { perspective.writeRow(height / 2, row) }
        assertTrue(row.all { it == -10f })
        malformed = false
        var checks = 0
        assertThrows(CancellationException::class.java) {
            perspective.writeRow(height / 2, row) { if (++checks == 5) throw CancellationException() }
        }
        assertTrue(row.all { it == -10f })
        val before = reads
        for (y in 0 until height) perspective.writeRow(y, row)
        assertTrue(reads - before <= height + 1)
        assertTrue(row.any { it == .25f })
        assertTrue(row.all { it.isFinite() })
        assertThrows(IllegalArgumentException::class.java) {
            RegularVerticalPerspective(5600, 5600, false, RegularPerspectiveEdits(1f)) { _, _ -> }
        }
    }

    @Test fun optionalPerspectiveWirePreservesPriorPrecisionBytesAndRejectsMismatchedRecords() {
        val prior = EditDocument(
            grade = Grade(exposure = .5f),
            precisionLens = RegularLensEdits(distortion = .5f),
            precisionDetail = RegularDetailEdits(luminanceNoise = .35f, sharpen = .23f),
            precisionProfile = RegularProfileEdits(RegularWorkingProfile.DISPLAY_P3)
        )
        val perspective = RegularPerspectiveEdits(-.65f)
        val corrected = prior.copy(precisionPerspective = perspective)
        val previous = EditDocumentCodec.encode(prior)
        assertTrue(previous.lineSequence().contains("version=5"))
        val encoded = EditDocumentCodec.encode(corrected)
        val field = "precision.perspective=${perspective.wire()}"
        assertTrue(encoded.lineSequence().contains("version=10"))
        assertEquals(previous, encoded.replace("$field\n", "").replace("version=10", "version=5"))
        assertEquals(corrected, EditDocumentCodec.decode(encoded))
        assertEquals(corrected, EditDocumentCodec.decode(EditDocumentCodec.encode(corrected)))
        for (invalid in listOf("0", "-2147483648", "2139095040", "2143289344", "1065353217", "+1065353216")) {
            assertNull(invalid, EditDocumentCodec.decode(encoded.replace(perspective.wire(), invalid)))
        }
        assertNull(EditDocumentCodec.decode(encoded.replace("$field\n", "")))
        assertNull(EditDocumentCodec.decode(encoded + "\n$field"))
        assertNull(EditDocumentCodec.decode(encoded.replace("version=10", "version=5")))
        assertThrows(IllegalArgumentException::class.java) {
            EditDocumentCodec.encode(corrected.copy(creative = CreativeDocument(frame = RegularFrame())))
        }
    }

    private fun grid(edits: RegularPerspectiveEdits) =
        RegularVerticalPerspective(5, 5, false, edits) { y, row ->
            for (x in 0..4) {
                row[x * 3] = x / 10f
                row[x * 3 + 1] = y / 10f
                row[x * 3 + 2] = if (x == 0) -2f else 1.5f
            }
        }
}
