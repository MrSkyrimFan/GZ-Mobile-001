package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class RegularFocusExposureTest {
    @Test fun declaredGainChangesAutomaticFocusConfidenceAndTheSameRgbSamples() {
        val plain = automatic(0)
        val corrected = automatic(4)
        val x = 5
        val y = 5
        assertEquals(original.identity.sha256, plain.contribution(x, y).source.identity.sha256)
        assertEquals(RegularFocusStack.Decision.CONTENT_CONFLICT_REFERENCE, plain.contribution(x, y).decision)
        assertEquals(added.identity.sha256, corrected.contribution(x, y).source.identity.sha256)
        assertEquals(RegularFocusStack.Decision.SHARPEST, corrected.contribution(x, y).decision)
        assertEquals(4, corrected.contribution(x, y).source.exposureQuarterStops)
        val row = FloatArray(Side * 3)
        corrected.copyRow(y, row)
        for (c in 0..2) assertEquals(.44f, row[x * 3 + c], 0f)
        plain.copyRow(y, row)
        for (c in 0..2) assertEquals(.30f, row[x * 3 + c], 0f)
        assertEquals(original.identity.sha256, corrected.recipe.referenceSha256)
        assertEquals(0, corrected.recipe.inputs.first().exposureQuarterStops)
    }

    @Test fun legacyAutomaticAndManualBytesStayIdenticalAndCorrectedRecipePreservesOverrangeSamples() {
        for (region in listOf(null, manual)) {
            val baseline = constant(0, region)
            assertArrayEquals(legacyBytes(region), baseline)
            val same = RegularFocusSource.open(baseline.inputStream())
            assertEquals(region, same.recipe.manualRegion)
        }
        val bytes = constant(4, manual)
        assertEquals(3, bytes[5].toInt())
        val mapped = RegularFocusSource.open(bytes.inputStream())
        val reopened = RegularFocusSource.open(bytes.inputStream(), mapped.identity)
        assertEquals(manual, reopened.recipe.manualRegion)
        assertEquals(4, reopened.contribution(2, 2).source.exposureQuarterStops)
        assertEquals(RegularFocusStack.Decision.MANUAL, reopened.contribution(2, 2).decision)
        assertEquals(RegularFocusStack.Decision.LOW_TEXTURE_REFERENCE, reopened.contribution(6, 2).decision)
        val row = FloatArray(Side * 3)
        reopened.copyRow(2, row)
        assertEquals(1.5f, row[2 * 3], 0f)
        assertEquals(.25f, row[6 * 3], 0f)
    }

    @Test fun movingTheBracketPreservesEveryFocusDecisionAndFloatingSampleInAllWireVersions() {
        for ((gain, region) in listOf(0 to null, 0 to manual, 4 to manual)) {
            val encoded = constant(gain, region)
            val current = RegularFocusSource.open(encoded.inputStream())
            val unchanged = ByteArrayOutputStream()
            current.writeWithOriginalLocations(unchanged, current.recipe.inputs.map { it.uri })
            assertArrayEquals(encoded, unchanged.toByteArray())

            val target = listOf("content://receiving-focus/reference", "content://receiving-focus/other")
            val written = ByteArrayOutputStream()
            current.writeWithOriginalLocations(written, target)
            val restored = RegularFocusSource.open(written.toByteArray().inputStream())
            assertEquals(target, restored.recipe.inputs.map { it.uri })
            assertEquals(current.recipe.crop, restored.recipe.crop)
            assertEquals(current.recipe.referenceSha256, restored.recipe.referenceSha256)
            assertEquals(region, restored.recipe.manualRegion)
            assertEquals(current.recipe.inputs, restored.recipe.inputs.zip(current.recipe.inputs).map { (later, prior) ->
                later.copy(uri = prior.uri)
            })
            val oldRow = FloatArray(Side * 3)
            val newRow = FloatArray(oldRow.size)
            for (y in 0 until Side) {
                current.copyRow(y, oldRow)
                restored.copyRow(y, newRow)
                assertArrayEquals(oldRow, newRow, 0f)
                for (x in 0 until Side) {
                    assertEquals(current.contribution(x, y).source.identity, restored.contribution(x, y).source.identity)
                    assertEquals(current.contribution(x, y).decision, restored.contribution(x, y).decision)
                }
            }
            for (decision in RegularFocusStack.Decision.entries) assertEquals(current.count(decision), restored.count(decision))
            val invalid = ByteArrayOutputStream()
            assertThrows(IllegalArgumentException::class.java) {
                current.writeWithOriginalLocations(invalid, listOf(target.first(), target.first()))
            }
            assertEquals(0, invalid.size())
        }
    }

    @Test fun correctedWireRejectsReferenceGainAmbiguousFlagsZeroAndSamplesAboveDeclaredGain() {
        val corrected = constant(4, manual)
        val positions = correctionOffsets(corrected)
        for ((offset, value) in listOf(
            positions[0] to 4, positions[1] to 0, positions[1] to 9, positions[2] to 2
        )) {
            val invalid = corrected.copyOf().also { it[offset] = value.toByte() }
            assertThrows(IllegalArgumentException::class.java) { RegularFocusSource.open(invalid.inputStream()) }
        }
        // 1/4 stop is below our stored 1.5 linear sample for the forced corrected photo.
        val lower = corrected.copyOf().also { it[positions[1]] = 1 }
        assertThrows(IllegalArgumentException::class.java) { RegularFocusSource.open(lower.inputStream()) }
        val reference = image(original.copy(exposureQuarterStops = -2)) { _, _ -> .25f }
        assertThrows(IllegalArgumentException::class.java) {
            RegularFocusStack.plan(listOf(reference, image(added) { _, _ -> .75f }), original.identity.sha256)
        }
        val otherPlan = RegularFocusStack.plan(listOf(
            image(original) { _, _ -> .25f }, image(added) { _, _ -> .75f }
        ), original.identity.sha256)
        assertThrows(IllegalArgumentException::class.java) {
            RegularFocusSource.write(ByteArrayOutputStream(), recipe(4, null), otherPlan)
        }
    }

    private fun automatic(correction: Int): RegularFocusSource {
        val bracket = added.copy(exposureQuarterStops = correction)
        val images = listOf(image(original) { _, _ -> .30f }, image(bracket) { x, y ->
            if ((x + y) % 2 == 0) .22f else .08f
        })
        return RegularFocusSource.open(encode(recipe(correction, null), images).inputStream())
    }

    private fun constant(correction: Int, region: RegularFocusStack.ManualRegion?): ByteArray {
        val bracket = added.copy(exposureQuarterStops = correction)
        return encode(recipe(correction, region), listOf(
            image(original) { _, _ -> .25f }, image(bracket) { _, _ -> .75f }
        ))
    }

    private fun recipe(correction: Int, region: RegularFocusStack.ManualRegion?) =
        RegularFocusSource.Recipe(RegularHdrAlignment.Crop(0, 0, Side, Side), original.identity.sha256,
            listOf(original, added.copy(exposureQuarterStops = correction)), region)

    private fun encode(recipe: RegularFocusSource.Recipe, images: List<RegularFocusStack.Image>): ByteArray {
        val plan = RegularFocusStack.plan(images, original.identity.sha256, recipe.manualRegion)
        return ByteArrayOutputStream().also { RegularFocusSource.write(it, recipe, plan) }.toByteArray()
    }

    private fun image(source: RegularFocusSource.Input, sample: (Int, Int) -> Float): RegularFocusStack.Image {
        val identity = source.identity
        val model = RegularFocusStack.Source(
            RegularFocusStack.SourceIdentity(identity.sha256, identity.byteLength, identity.width, identity.height),
            RegularFocusStack.Alignment(1.0, 0.0, 0.0, 0.0, 1.0, 0.0), source.exposureQuarterStops
        )
        return RegularFocusStack.Image(model, RegularFocusStack.Grid(Side, Side, RegularFocusStack.Space.LINEAR_SRGB)) { y, row, _ ->
            repeat(Side) { x ->
                repeat(3) { c -> row[x * 4 + c] = sample(x, y) }
                row[x * 4 + 3] = 1f
            }
        }
    }

    private fun legacyBytes(region: RegularFocusStack.ManualRegion?): ByteArray = ByteArrayOutputStream().also { output ->
        DataOutputStream(output).use { out ->
            out.writeInt(0x475a4653)
            out.writeShort(if (region == null) 1 else 2)
            out.writeInt(0)
            out.writeInt(0)
            out.writeInt(Side)
            out.writeInt(Side)
            out.writeByte(0)
            out.writeByte(2)
            for (item in listOf(original, added)) {
                out.writeUTF(item.uri)
                out.writeUTF(item.identity.sha256)
                out.writeLong(item.identity.byteLength)
                out.writeInt(Side)
                out.writeInt(Side)
                out.writeShort(0)
            }
            if (region != null) {
                out.writeByte(1)
                out.writeShort(2)
                out.writeShort(2)
                out.writeShort(5)
                out.writeShort(5)
            }
            for (y in 0 until Side) for (x in 0 until Side) {
                val marked = region != null && x in 2..4 && y in 2..4
                repeat(3) { out.writeFloat(if (marked) .75f else .25f) }
                out.writeByte(if (marked) 5 * 8 + 1 else 1 * 8)
            }
        }
    }.toByteArray()

    private fun correctionOffsets(bytes: ByteArray): IntArray {
        val raw = bytes.inputStream()
        return DataInputStream(raw).use { input ->
            input.skipBytes(24)
            val found = IntArray(3)
            for (index in 0..1) {
                input.readUTF()
                input.readUTF()
                input.skipBytes(18)
                found[index] = bytes.size - raw.available()
                input.readByte()
            }
            found[2] = bytes.size - raw.available()
            found
        }
    }

    private companion object {
        const val Side = 48
        val original = RegularFocusSource.Input("content://focus/reference",
            RegularPrecisionSource.Identity("a".repeat(64), 4096, Side, Side), RegularHdrAlignment.Offset(0, 0))
        val added = RegularFocusSource.Input("content://focus/second",
            RegularPrecisionSource.Identity("b".repeat(64), 8192, Side, Side), RegularHdrAlignment.Offset(0, 0))
        val manual = RegularFocusStack.ManualRegion(added.identity.sha256, RegularFocusStack.Region(2, 2, 5, 5))
    }
}
