package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class RegularPanoramaDevelopTest {
    @Test
    fun verticalGuidePreservesExactUnionAlphaAndRejectsFalseCoverage() {
        val first = shot("top", 0, 0)
        val second = shot("bottom", -4, 39)
        val prepared = RegularPanoramaDevelop.prepare(
            listOf(first, second), RegularPanoramaSource.Direction.VERTICAL, 46
        )
        assertEquals(16, prepared.recipe.feather)
        assertEquals(RegularPanoramaMerge.Bounds(-4, 0, 64, 111), prepared.recipe.bounds)
        assertEquals(listOf(RegularPanoramaSource.Position(0, 0), RegularPanoramaSource.Position(-4, 39)),
            prepared.recipe.inputs.map { it.position })
        val stored = ByteArrayOutputStream()
        RegularPanoramaSource.write(stored, prepared.recipe, prepared.plan)
        val bytes = stored.toByteArray()
        val source = RegularPanoramaSource.open(bytes.inputStream())
        val same = RegularPanoramaSource.open(bytes.inputStream(), source.identity)
        assertEquals(312, same.uncoveredPixels)
        assertEquals(1_848, same.overlapPixels)
        val row = FloatArray(same.identity.width * 4)
        same.copyRow(0, row)
        assertEquals(0f, row[3], 0f)
        assertEquals(1f, row[4 * 4 + 3], 0f)
        same.copyRow(70, row)
        assertEquals(scene(20, 70), row[(20 + 4) * 4], .00015f)
        val falseReceipt = bytes.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        assertThrows(IllegalArgumentException::class.java) { RegularPanoramaSource.open(falseReceipt.inputStream()) }
        assertThrows(EOFException::class.java) { RegularPanoramaSource.open(bytes.copyOf(bytes.size - 1).inputStream()) }
    }

    @Test
    fun explicitFeatherChangesOverlapPixelsAndSurvivesNativeRoundTrip() {
        val delta = .020f
        val inputs = listOf(shot("top", 0, 0),
            read("bottom", frame { x, y -> scene(x - 4, y + 39) + delta }))
        val direction = RegularPanoramaSource.Direction.VERTICAL
        fun result(feather: Int): RegularPanoramaSource {
            val prepared = RegularPanoramaDevelop.prepare(inputs, direction, 46, feather)
            val encoded = ByteArrayOutputStream()
            RegularPanoramaSource.write(encoded, prepared.recipe, prepared.plan)
            return RegularPanoramaSource.open(encoded.toByteArray().inputStream())
        }
        val equal = result(0)
        val wide = result(48)
        assertEquals(0, equal.recipe.feather)
        assertEquals(48, wide.recipe.feather)
        assertEquals(equal.recipe.inputs, wide.recipe.inputs)
        assertEquals(RegularPanoramaMerge.Bounds(-4, 0, 64, 111), wide.recipe.bounds)
        val equalRow = FloatArray(64 * 4)
        val wideRow = FloatArray(64 * 4)
        equal.copyRow(20, equalRow)
        wide.copyRow(20, wideRow)
        assertEquals(scene(20, 20), equalRow[24 * 4], .00015f)
        assertEquals(equalRow[24 * 4], wideRow[24 * 4], 0f)
        equal.copyRow(40, equalRow)
        wide.copyRow(40, wideRow)
        // At world (20.5, 40.5), source edges are 20.5 and 1.5 pixels away.
        assertEquals(scene(20, 40) + delta / 2f, equalRow[24 * 4], .00015f)
        assertEquals(scene(20, 40) + delta * (1.5f / 22f), wideRow[24 * 4], .00015f)
        assertEquals(1f, wideRow[24 * 4 + 3], 0f)
        assertThrows(IllegalArgumentException::class.java) {
            RegularPanoramaDevelop.prepare(inputs, direction, 46, 49)
        }
    }

    @Test
    fun relocatingACompletePanoramaPreservesStraightAlphaAndVerifiedPlacement() {
        val prepared = RegularPanoramaDevelop.prepare(
            listOf(shot("top", 0, 0), shot("bottom", -4, 39)),
            RegularPanoramaSource.Direction.VERTICAL, 46, 48
        )
        val initial = ByteArrayOutputStream()
        RegularPanoramaSource.write(initial, prepared.recipe, prepared.plan)
        val bytes = initial.toByteArray()
        val master = RegularPanoramaSource.open(bytes.inputStream())
        val same = ByteArrayOutputStream()
        master.writeWithOriginalLocations(same, master.recipe.inputs.map { it.uri })
        assertArrayEquals(bytes, same.toByteArray())

        val newUris = listOf("content://panorama-receiver/top", "content://panorama-receiver/bottom")
        val relocated = ByteArrayOutputStream()
        master.writeWithOriginalLocations(relocated, newUris)
        val restored = RegularPanoramaSource.open(relocated.toByteArray().inputStream())
        assertEquals(master.recipe.direction, restored.recipe.direction)
        assertEquals(master.recipe.overlapGuide, restored.recipe.overlapGuide)
        assertEquals(master.recipe.bounds, restored.recipe.bounds)
        assertEquals(master.recipe.feather, restored.recipe.feather)
        assertEquals(newUris, restored.recipe.inputs.map { it.uri })
        assertEquals(master.recipe.inputs, restored.recipe.inputs.zip(master.recipe.inputs).map { (moved, prior) ->
            moved.copy(uri = prior.uri)
        })
        assertEquals(master.uncoveredPixels, restored.uncoveredPixels)
        assertEquals(master.overlapPixels, restored.overlapPixels)
        val original = FloatArray(master.identity.width * 4)
        val next = FloatArray(original.size)
        for (row in 0 until master.identity.height) {
            master.copyRow(row, original)
            restored.copyRow(row, next)
            assertArrayEquals(original, next, 0f)
        }
        val invalid = ByteArrayOutputStream()
        assertThrows(IllegalArgumentException::class.java) {
            master.writeWithOriginalLocations(invalid, listOf(newUris.first(), newUris.first()))
        }
        assertEquals(0, invalid.size())
    }

    @Test
    fun distinctFlatSourcesCannotInventAnOverlap() {
        val dark = read("dark", frame { _, _ -> .35f })
        val light = read("light", frame { _, _ -> .55f })
        val error = assertThrows(IllegalArgumentException::class.java) {
            RegularPanoramaDevelop.prepare(listOf(dark, light), RegularPanoramaSource.Direction.HORIZONTAL, 46)
        }
        assertEquals("The guided overlap has too little usable detail.", error.message)
    }

    @Test
    fun retainedReblendChangesOnlyOverlapPixelsAndRejectsAnySubstitutedInput() {
        val delta = .020f
        val first = shot("top", 0, 0)
        val second = read("bottom", frame { x, y -> scene(x - 4, y + 39) + delta })
        val inputs = listOf(first, second)
        fun native(prepared: RegularPanoramaDevelop.Prepared): RegularPanoramaSource {
            val output = ByteArrayOutputStream()
            RegularPanoramaSource.write(output, prepared.recipe, prepared.plan)
            return RegularPanoramaSource.open(output.toByteArray().inputStream())
        }
        val before = native(RegularPanoramaDevelop.prepare(inputs, RegularPanoramaSource.Direction.VERTICAL, 46))
        val after = native(RegularPanoramaDevelop.reblend(before, inputs, 0))
        assertEquals(before.recipe.inputs, after.recipe.inputs)
        assertEquals(before.recipe.bounds, after.recipe.bounds)
        assertEquals(before.recipe.direction, after.recipe.direction)
        assertEquals(before.recipe.overlapGuide, after.recipe.overlapGuide)
        assertEquals(0, after.recipe.feather)
        assertEquals(before.overlapPixels, after.overlapPixels)
        assertEquals(before.uncoveredPixels, after.uncoveredPixels)
        val oldRow = FloatArray(64 * 4)
        val newRow = FloatArray(64 * 4)
        before.copyRow(20, oldRow)
        after.copyRow(20, newRow)
        assertEquals(scene(20, 20), newRow[24 * 4], .00015f)
        assertEquals(oldRow[24 * 4], newRow[24 * 4], 0f)
        before.copyRow(40, oldRow)
        after.copyRow(40, newRow)
        // Source 1 is beyond the old 16 px feather, source 2 is 1.5 px inside its edge.
        assertEquals(scene(20, 40) + delta * (1.5f / 17.5f), oldRow[24 * 4], .00015f)
        assertEquals(scene(20, 40) + delta / 2f, newRow[24 * 4], .00015f)
        assertEquals(1f, newRow[24 * 4 + 3], 0f)
        assertThrows(IllegalArgumentException::class.java) {
            RegularPanoramaDevelop.reblend(before, inputs.reversed(), 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            RegularPanoramaDevelop.reblend(before, listOf(first, shot("bottom", -4, 39)), 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            RegularPanoramaDevelop.reblend(before, inputs, before.recipe.feather)
        }
        assertThrows(IllegalStateException::class.java) {
            RegularPanoramaDevelop.reblend(before, inputs, 0) { error("cancel") }
        }
    }

    @Test
    fun excludingAnEndpointRemapsOnlyTheSurvivingSeamAndReference() {
        val shots = listOf(shot("top", 0, 0), shot("middle", -4, 39), shot("bottom", 1, 78))
        val middle = RegularPanoramaSource.Position(-4, 39)
        val bottom = RegularPanoramaSource.Position(1, 78)
        val previous = RegularPanoramaDevelop.prepare(
            shots, RegularPanoramaSource.Direction.VERTICAL, 46, 16, listOf(middle, bottom)
        ).recipe
        val seams = mapOf(0 to 35, 1 to 60)
        val withoutFirst = RegularPanoramaDevelop.revisedRecipe(
            previous, 16, emptyList(), seams, 0
        )
        assertEquals(mapOf(0 to 60), withoutFirst.seamPositions())
        assertEquals(previous.inputs.drop(1).map { it.identity }, withoutFirst.inputs.map { it.identity })
        assertEquals(listOf(RegularPanoramaSource.Position(0, 0), RegularPanoramaSource.Position(5, 39)),
            withoutFirst.inputs.map { it.position })
        assertEquals(RegularPanoramaMerge.Bounds(0, 0, 65, 111), withoutFirst.bounds)

        val withoutLast = RegularPanoramaDevelop.revisedRecipe(
            previous, 16, emptyList(), seams, previous.inputs.lastIndex
        )
        assertEquals(mapOf(0 to 35), withoutLast.seamPositions())
        assertEquals(previous.inputs.dropLast(1), withoutLast.inputs)
        for (endpoint in withoutFirst.inputs.indices) {
            assertThrows(IllegalArgumentException::class.java) {
                RegularPanoramaDevelop.revisedRecipe(withoutFirst, 16, emptyList(), excluded = endpoint)
            }
        }
    }

    @Test
    fun interiorExclusionFindsACommonGuideAndCarriesOnlyTheSurvivingSeam() {
        val offsets = listOf(0, 24, 48, 84, 120)
        val shots = offsets.map { left ->
            read("shot-$left", frame(width = 72, height = 60) { x, y -> scene(left + x, y) })
        }
        val positions = offsets.map { RegularPanoramaSource.Position(it, 0) }
        val original = RegularPanoramaDevelop.prepare(
            shots, RegularPanoramaSource.Direction.HORIZONTAL, 58, 16, positions.drop(1)
        ).recipe
        val seams = mapOf(0 to 35, 1 to 45, 3 to 60)
        val revised = RegularPanoramaDevelop.revisedRecipe(original, 16, emptyList(), seams, excluded = 1)
        assertEquals(42, revised.overlapGuide)
        assertEquals(positions.filterIndexed { index, _ -> index != 1 }, revised.inputs.map { it.position })
        assertEquals(original.inputs.filterIndexed { index, _ -> index != 1 }, revised.inputs)
        assertEquals(mapOf(2 to 60), revised.seamPositions())
        assertEquals(original.bounds, revised.bounds)
        assertThrows(IllegalArgumentException::class.java) {
            RegularPanoramaDevelop.revisedRecipe(original, 16, emptyList(), seams, excluded = 2)
        }
    }

    @Test
    fun turnedPairWritesCanonicalV7AndRestoresExactZeroTurnEncoding() {
        val shots = listOf(
            read("left", frame(72, 60) { x, y -> scene(x, y) }),
            read("right", frame(72, 60) { x, y -> scene(x + 42, y - 3) })
        )
        val original = RegularPanoramaDevelop.prepare(shots, RegularPanoramaSource.Direction.HORIZONTAL,
            42, 16, listOf(RegularPanoramaSource.Position(42, -3)))
        fun encode(prepared: RegularPanoramaDevelop.Prepared): ByteArray = ByteArrayOutputStream().let { buffer ->
            RegularPanoramaSource.write(buffer, prepared.recipe, prepared.plan)
            buffer.toByteArray()
        }

        val originalBytes = encode(original)
        assertEquals(1, originalBytes[5].toInt())
        val retained = RegularPanoramaSource.open(originalBytes.inputStream())
        assertEquals(0, retained.recipe.turnDegrees)
        val turnedBytes = encode(RegularPanoramaDevelop.reblend(
            retained, shots, 16, emptyList(), emptyMap(), null, 5
        ) {})
        assertEquals(7, turnedBytes[5].toInt())
        val turned = RegularPanoramaSource.open(turnedBytes.inputStream())
        assertEquals(5, turned.recipe.turnDegrees)
        assertEquals(RegularPanoramaMerge.Bounds(0, -7, 117, 68), turned.recipe.bounds)
        assertArrayEquals(originalBytes, encode(RegularPanoramaDevelop.reblend(
            turned, shots, 16, emptyList(), emptyMap(), null, 0
        ) {}))

        val turnOffset = Int.SIZE_BYTES + Short.SIZE_BYTES + 4
        for (invalidTurn in listOf(0, -6, 6)) {
            val malformed = turnedBytes.copyOf().also { it[turnOffset] = invalidTurn.toByte() }
            assertThrows(IllegalArgumentException::class.java) { RegularPanoramaSource.open(malformed.inputStream()) }
        }
        val widthOffset = turnOffset + Byte.SIZE_BYTES + 2 * Int.SIZE_BYTES
        val wrongBounds = turnedBytes.copyOf().also { ByteBuffer.wrap(it).putInt(widthOffset, 116) }
        assertThrows(IllegalArgumentException::class.java) { RegularPanoramaSource.open(wrongBounds.inputStream()) }

        val manual = RegularPanoramaDevelop.revisedRecipe(retained.recipe, 16, emptyList(), seamPercent = 50)
        assertThrows(IllegalArgumentException::class.java) {
            RegularPanoramaDevelop.revisedRecipe(manual, 16, emptyList(), turnDegrees = 5)
        }
        assertEquals(mapOf(0 to 50), manual.seamPositions())
    }

    private fun shot(label: String, left: Int, top: Int) =
        read(label, frame { x, y -> scene(left + x, top + y) })

    private fun read(label: String, bytes: ByteArray) = RegularPanoramaDevelop.Shot("content://fixture/" + label,
        RegularPanoramaDevelop.openShot(bytes.inputStream(), bytes.size.toLong()))

    private fun frame(width: Int = 60, height: Int = 72, sample: (x: Int, y: Int) -> Float): ByteArray {
        val output = ByteArrayOutputStream()
        PrecisionPng16.writeLinearSrgb(width, height, output) { y, row ->
            for (x in 0 until width) {
                val red = sample(x, y)
                row[x * 3] = red
                row[x * 3 + 1] = red * .85f
                row[x * 3 + 2] = red * .6f
            }
        }
        return output.toByteArray()
    }

    private fun scene(x: Int, y: Int): Float =
        .12f + (((x * 37 + y * 73 + x * y * 11) xor ((x + 17) * (y + 29))) and 127) * .0055f
}
