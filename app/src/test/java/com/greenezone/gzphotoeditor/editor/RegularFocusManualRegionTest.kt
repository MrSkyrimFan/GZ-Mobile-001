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

    @Test fun orderedManualDonorsKeepIndependentIdentitiesAndUseTheLastDonorInOverlap() {
        val later = ManualRegion(reference.identity.sha256, Region(20, 16, 34, 30), id = 2)
        val regions = listOf(correction, later)
        val native = write(regions, chosenExposure = 4)
        assertEquals(4, native[5].toInt())
        val source = RegularFocusSource.open(native.inputStream())
        assertEquals(regions, source.recipe.manualRegions)
        assertEquals(4, source.recipe.inputs[1].exposureQuarterStops)
        assertEquals(590, source.count(Decision.MANUAL))

        val row = FloatArray(grid.width * 3)
        source.copyRow(20, row)
        assertEquals(Decision.MANUAL, source.contribution(8, 20).decision)
        assertEquals(chosen.identity, source.contribution(8, 20).source.identity)
        assertEquals(1.2f, row[8 * 3], 0f)
        for (x in listOf(23, 30)) {
            assertEquals(RegularFocusSource.Contribution(reference, Decision.MANUAL), source.contribution(x, 20))
            assertEquals(.3f, row[x * 3], 0f)
        }
        assertEquals(Decision.LOW_TEXTURE_REFERENCE, source.contribution(35, 20).decision)

        val reversed = RegularFocusSource.open(write(regions.reversed()).inputStream())
        assertEquals(regions.reversed(), reversed.recipe.manualRegions)
        assertEquals(RegularFocusSource.Contribution(chosen, Decision.MANUAL), reversed.contribution(23, 20))
        val surviving = write(listOf(later))
        assertEquals(4, surviving[5].toInt())
        assertEquals(listOf(later), RegularFocusSource.open(surviving.inputStream()).recipe.manualRegions)

        val newUris = listOf("content://rebound/reference", "content://rebound/donor")
        val moved = ByteArrayOutputStream().also { source.writeWithOriginalLocations(it, newUris) }.toByteArray()
        val restored = RegularFocusSource.open(moved.inputStream())
        assertEquals(regions, restored.recipe.manualRegions)
        assertEquals(source.recipe.inputs.zip(newUris) { input, uri -> input.copy(uri = uri) }, restored.recipe.inputs)
        assertArrayEquals(source.focusMap(grid.width).straightArgb, restored.focusMap(grid.width).straightArgb)
        val restoredRow = FloatArray(row.size)
        for (y in 0 until grid.height) {
            source.copyRow(y, row)
            restored.copyRow(y, restoredRow)
            assertArrayEquals(row, restoredRow, 0f)
        }
    }

    @Test fun orderedRegionsRejectDuplicateSlotsAndEarlierDonorClaimsInOverlap() {
        val later = ManualRegion(reference.identity.sha256, Region(20, 16, 34, 30), id = 2)
        val bytes = write(listOf(correction, later))
        val pixels = bytes.size - grid.width * grid.height * 13
        val regionCount = pixels - 21 // Count and two ten-byte records.
        val overlapAssignment = pixels + (20 * grid.width + 23) * 13 + 12
        for (invalid in listOf(
            bytes.copyOf().apply { this[regionCount] = 3 },
            bytes.copyOf().apply { this[pixels - 10] = 1 },
            bytes.copyOf().apply { this[pixels - 9] = 2 },
            bytes.copyOf().apply { this[overlapAssignment] = 41 }
        )) {
            assertThrows(IllegalArgumentException::class.java) { RegularFocusSource.open(invalid.inputStream()) }
        }
    }

    private fun input(letter: String) = RegularFocusSource.Input(
        "content://fixture/" + letter,
        RegularPrecisionSource.Identity(letter.repeat(64), 1_024L, grid.width, grid.height),
        RegularHdrAlignment.Offset(0, 0)
    )

    private fun write(manual: ManualRegion?, chosenAlpha: Float = 1f): ByteArray =
        write(listOfNotNull(manual), chosenAlpha)

    private fun write(regions: List<ManualRegion>, chosenAlpha: Float = 1f, chosenExposure: Int = 0): ByteArray {
        fun image(input: RegularFocusSource.Input, shade: Float, alpha: Float) =
            RegularFocusStack.Image(RegularFocusStack.Source(input.identity.focusIdentity(), Alignment.IDENTITY,
                input.exposureQuarterStops), grid) {
                _, rgba, _ ->
                for (i in rgba.indices step 4) {
                    rgba[i] = shade
                    rgba[i + 1] = shade
                    rgba[i + 2] = shade
                    rgba[i + 3] = alpha
                }
            }
        val donor = chosen.copy(exposureQuarterStops = chosenExposure)
        val plan = RegularFocusStack.plan(listOf(image(donor, .6f, chosenAlpha), image(reference, .3f, 1f)),
            reference.identity.sha256, regions)
        return ByteArrayOutputStream().also {
            RegularFocusSource.write(it, RegularFocusSource.Recipe(crop, reference.identity.sha256,
                listOf(reference, donor), regions), plan)
        }.toByteArray()
    }
}
