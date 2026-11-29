package com.greenezone.gzphotoeditor.editor

import com.greenezone.gzphotoeditor.editor.RegularFocusStack.Alignment
import com.greenezone.gzphotoeditor.editor.RegularFocusStack.Decision
import com.greenezone.gzphotoeditor.editor.RegularFocusStack.ManualRegion
import com.greenezone.gzphotoeditor.editor.RegularFocusStack.Region
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class RegularFocusManualRegionTest {
    private val grid = RegularFocusStack.Grid(48, 48, RegularFocusStack.Space.LINEAR_SRGB)
    private val reference = input("a")
    private val chosen = input("b")
    private val crop = RegularHdrAlignment.Crop(0, 0, grid.width, grid.height)
    private val region = Region(6, 12, 28, 35)
    private val correction = ManualRegion(chosen.identity.sha256, region)

    @Test fun automaticNativeVersionOneRetainsEveryHeaderAndMapByte() {
        val bytes = write(manual = null)
        val expected = ByteArrayOutputStream()
        DataOutputStream(expected).use { out ->
            out.writeInt(0x475A4653)
            out.writeShort(1)
            out.writeInt(0)
            out.writeInt(0)
            out.writeInt(48)
            out.writeInt(48)
            out.writeByte(0)
            out.writeByte(2)
            for ((letter, uri) in listOf("a" to "content://fixture/a", "b" to "content://fixture/b")) {
                out.writeUTF(uri)
                out.writeUTF(letter.repeat(64))
                out.writeLong(1_024L)
                out.writeInt(48)
                out.writeInt(48)
                out.writeByte(0)
                out.writeByte(0)
            }
            repeat(48 * 48) {
                repeat(3) { out.writeFloat(.3f) }
                out.writeByte(8) // Low texture fallback, source zero.
            }
        }
        assertArrayEquals(expected.toByteArray(), bytes)
        val restored = RegularFocusSource.open(bytes.inputStream())
        assertNull(restored.recipe.manualRegion)
        assertEquals(0, restored.count(Decision.MANUAL))
        assertEquals(48 * 48, restored.count(Decision.LOW_TEXTURE_REFERENCE))
    }

    @Test fun manualSourceAndPixelsStayExactWhileAllOutsideAssignmentsRemainAutomatic() {
        val bytes = write(correction)
        assertEquals(2, bytes[5].toInt())
        val source = RegularFocusSource.open(bytes.inputStream())
        val restored = RegularFocusSource.open(bytes.inputStream(), source.identity)
        assertEquals(correction, restored.recipe.manualRegion)
        assertEquals((28 - 6) * (35 - 12), restored.count(Decision.MANUAL))
        for ((x, y) in listOf(6 to 12, 27 to 34, 7 to 17)) {
            assertEquals(RegularFocusSource.Contribution(chosen, Decision.MANUAL), restored.contribution(x, y))
            val row = FloatArray(48 * 3)
            restored.copyRow(y, row)
            assertEquals(.6f, row[x * 3], 0f)
        }
        for ((x, y) in listOf(5 to 12, 28 to 34, 6 to 11, 27 to 35)) {
            assertEquals(RegularFocusSource.Contribution(reference, Decision.LOW_TEXTURE_REFERENCE),
                restored.contribution(x, y))
            val row = FloatArray(48 * 3)
            restored.copyRow(y, row)
            assertEquals(.3f, row[x * 3], 0f)
        }
    }

    @Test fun rejectsManualClaimsForOtherSourcesAndPixelsOutsideTheRegion() {
        val actual = write(correction)
        val rowStart = actual.size - 48 * 48 * 13
        val manualIndex = rowStart - 9
        val inside = rowStart + (12 * 48 + 6) * 13 + 12
        val outside = rowStart + 12
        val mutations = listOf(
            actual.copyOf().apply { this[manualIndex] = 2 },
            actual.copyOf().apply { this[inside] = 8 },
            actual.copyOf().apply { this[inside] = 40 },
            actual.copyOf().apply { this[outside] = actual[inside] },
            write(manual = null).apply { this[size - 1] = 41 }
        )
        for (bytes in mutations) {
            assertThrows(IllegalArgumentException::class.java) { RegularFocusSource.open(bytes.inputStream()) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            write(ManualRegion("c".repeat(64), region))
        }
        assertThrows(IllegalArgumentException::class.java) {
            write(ManualRegion(chosen.identity.sha256, Region(0, 0, 49, 48)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            write(correction, chosenAlpha = .95f)
        }
        val shiftedCrop = RegularHdrAlignment.Crop(2, 1, 62, 63)
        val requested = RegularFocusDevelop.ManualSelection(chosen.uri, 0, 0, 40, 100)
        assertEquals(Region(0, 0, 25, 63), requested.pixels(shiftedCrop))
    }

    private fun input(letter: String) = RegularFocusSource.Input(
        "content://fixture/" + letter,
        RegularPrecisionSource.Identity(letter.repeat(64), 1_024L, grid.width, grid.height),
        RegularHdrAlignment.Offset(0, 0)
    )

    private fun write(manual: ManualRegion?, chosenAlpha: Float = 1f): ByteArray {
        fun image(input: RegularFocusSource.Input, shade: Float, alpha: Float) =
            RegularFocusStack.Image(RegularFocusStack.Source(input.identity.focusIdentity(), Alignment.IDENTITY), grid) {
                _, rgba, _ ->
                for (i in rgba.indices step 4) {
                    rgba[i] = shade
                    rgba[i + 1] = shade
                    rgba[i + 2] = shade
                    rgba[i + 3] = alpha
                }
            }
        val plan = RegularFocusStack.plan(listOf(image(chosen, .6f, chosenAlpha), image(reference, .3f, 1f)),
            reference.identity.sha256, manual)
        return ByteArrayOutputStream().also {
            RegularFocusSource.write(it, RegularFocusSource.Recipe(crop, reference.identity.sha256,
                listOf(reference, chosen), manual), plan)
        }.toByteArray()
    }
}
