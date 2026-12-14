package com.greenezone.gzphotoeditor.editor

import kotlin.math.roundToInt
import kotlin.math.sqrt
import org.junit.Assert.*
import org.junit.Test

class ProRepairHardnessTest {
    private val size = ProPixelSize(64, 64)
    private val target = ProCloneTarget(id(1), "hardness-source", 0L, size)
    private val source = ProMaskSourceRef("c".repeat(64), 4_096L, size)

    @Test fun keepsFrozenIdentityAndCompleteFixedOrAlignedMapping() {
        for (aligned in listOf(false, true)) {
            val previous = operation(2, stroke(8), 80)
            val selectedStroke = stroke(24, strength = 173).copy(
                alignedDestination = if (aligned) point(40, 16) else null)
            val selected = operation(3, selectedStroke, 200,
                if (aligned) ProCloneSampling.CURRENT_AND_BELOW else ProCloneSampling.ORIGINAL)
            val later = operation(4, stroke(48), 110, ProCloneSampling.VISIBLE)
            val original = ProAuthoredClone(source, ProCloneRecipe(listOf(previous, selected, later)))
            val frozen = original.recipe.operations.map { it.donor.copyPixels() }
            val revised = requireNotNull(ProRepairHardness.preview(original, selected, 0f))
            val changed = revised.recipe.operations[1]
            val destination = selected.stroke.destination
            val expectedMask = ProMaskStroke(destination.points, destination.radius, destination.target, 0f,
                destination.opacityPercent, destination.pressureSamples, destination.flowPercent)

            assertSame(source, revised.source)
            assertSame(original.target, revised.target)
            assertEquals(original.donorPixels, revised.donorPixels)
            assertSame(previous, revised.recipe.operations[0])
            assertSame(later, revised.recipe.operations[2])
            assertNotSame(selected, changed)
            assertSame(selected.donor, changed.donor)
            assertSame(selected.stroke.donor, changed.stroke.donor)
            assertSame(selected.stroke.alignedDestination, changed.stroke.alignedDestination)
            assertEquals(selected.stroke.copy(destination = expectedMask), changed.stroke)
            assertEquals(selected.copy(stroke = selected.stroke.copy(destination = expectedMask)), changed)
            assertEquals(173, changed.stroke.strength)
            assertEquals(selected.stroke.offsetX, changed.stroke.offsetX, 0.0)
            assertEquals(selected.stroke.offsetY, changed.stroke.offsetY, 0.0)
            assertEquals(selected.sampling, changed.sampling)
            assertEquals(selected.donor.ref, changed.donor.ref)
            revised.recipe.operations.forEachIndexed { index, operation ->
                assertArrayEquals(frozen[index], operation.donor.copyPixels())
            }
            assertSame(selected, original.recipe.operations[1])
            assertEquals(1f, selected.stroke.destination.hardness, 0f)
            val restored = requireNotNull(ProRepairHardness.preview(revised, changed, 1f))
            assertEquals(original, restored)
        }
    }

    @Test fun refusesNoOpInvalidOrStaleInputAndDoesNotEditSolvedKinds() {
        val selected = operation(2, stroke(24, strength = 173), 200)
        val original = ProAuthoredClone(source, ProCloneRecipe(listOf(selected)))
        val frozen = selected.donor.copyPixels()
        for (hardness in listOf(Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY,
            -1f, -.001f, 1.001f, 2f, 1f)) {
            assertNull(ProRepairHardness.preview(original, selected, hardness))
        }
        val equalCopy = selected.copy()
        assertEquals(selected, equalCopy)
        assertNotSame(selected, equalCopy)
        assertNull(ProRepairHardness.preview(original, equalCopy, 0f))
        assertNull(ProRepairHardness.preview(original, selected.copy(id = id(9)), 0f))
        val revised = requireNotNull(ProRepairHardness.preview(original, selected, 0f))
        assertNull(ProRepairHardness.preview(revised, selected, .5f))

        val negativeZero = operation(5, stroke(24, hardness = -0f), 200)
        val zeroRecord = ProAuthoredClone(source, ProCloneRecipe(listOf(negativeZero)))
        assertNull(ProRepairHardness.preview(zeroRecord, negativeZero, 0f))
        assertEquals((-0f).toRawBits(), negativeZero.stroke.destination.hardness.toRawBits())

        val fillStroke = ProHarmonicFill.plan(target,
            ProMaskStroke(listOf(point(40, 24)), RADIUS, 255), 173)
        val pixels = IntArray(64 * 64) { gray(60) }.apply { this[24 * 64 + 40] = gray(0) }
        val filled = requireNotNull(ProHarmonicFill.capture(target, 7L, fillStroke, {}) { region, output ->
            for (row in 0 until region.height) {
                val start = (region.top + row) * 64 + region.left
                pixels.copyInto(output, row * region.width, start, start + region.width)
            }
        })
        val fill = ProCloneOperation(id(6), fillStroke, filled, ProCloneOperationKind.HARMONIC_FILL)
        val fillRecord = ProAuthoredClone(source, ProCloneRecipe(listOf(fill)))
        val fillBytes = fill.donor.copyPixels()
        assertNull(ProRepairHardness.preview(fillRecord, fill, 0f))
        assertSame(fill, fillRecord.recipe.operations.single())
        assertArrayEquals(fillBytes, fill.donor.copyPixels())

        val blend = selected.copy(kind = ProCloneOperationKind.SEAMLESS_BLEND)
        val blendRecord = ProAuthoredClone(source, ProCloneRecipe(listOf(blend)))
        assertNull(ProRepairHardness.preview(blendRecord, blend, 0f))
        assertSame(blend, blendRecord.recipe.operations.single())
        assertSame(selected, original.recipe.operations.single())
        assertArrayEquals(frozen, selected.donor.copyPixels())
    }

    @Test fun replaysKnownFalloffAndLaterOrderWithoutChangingAnyExteriorPixel() {
        val selected = operation(2, stroke(24, strength = 173), 200, ProCloneSampling.CURRENT_AND_BELOW)
        val later = operation(3, stroke(24, strength = 64), 40, ProCloneSampling.VISIBLE)
        val separate = operation(4, stroke(48, strength = 173), 110)
        val original = ProAuthoredClone(source, ProCloneRecipe(listOf(selected, later, separate)))
        val revised = requireNotNull(ProRepairHardness.preview(original, selected, 0f))
        val background = IntArray(64 * 64) { gray(60) }.apply { this[0] = 0x00112233 }
        val untouched = background.copyOf()
        val before = render(original, background)
        val after = render(revised, background)

        // At radius/2, soft coverage rounds 127.5 to 128. Strength remains 173.
        // First repair: center 155, edge 108; later 64/255 donor 40 gives center 126, edge 91.
        assertEquals(gray(126), before[24 * 64 + 40])
        assertEquals(gray(126), after[24 * 64 + 40])
        assertEquals(gray(126), before[27 * 64 + 40])
        assertEquals(gray(91), after[27 * 64 + 40])
        for (y in 0 until 64) for (x in 0 until 64) {
            val at = y * 64 + x
            var expectedBefore = background[at]
            var expectedAfter = background[at]
            val selectedDistance = sqrt(((x - 40) * (x - 40) + (y - 24) * (y - 24)).toDouble())
            val separateDistance = sqrt(((x - 40) * (x - 40) + (y - 48) * (y - 48)).toDouble())
            if (selectedDistance <= 6.0) {
                expectedBefore = gray(mix(mix(60, 200, 255, 173), 40, 255, 64))
                val coverage = ((1.0 - selectedDistance / 6.0).coerceIn(0.0, 1.0) * 255).roundToInt()
                expectedAfter = gray(mix(mix(60, 200, coverage, 173), 40, 255, 64))
            } else if (separateDistance <= 6.0) {
                expectedBefore = gray(mix(60, 110, 255, 173))
                expectedAfter = expectedBefore
            }
            assertEquals("Before at " + x + "," + y, expectedBefore, before[at])
            assertEquals("After at " + x + "," + y, expectedAfter, after[at])
            if (selectedDistance > 6.0) assertEquals("Protected exterior " + x + "," + y, before[at], after[at])
        }
        assertEquals(gray(55), after[30 * 64 + 40]) // Only the later repair remains at the exact radius.
        assertEquals(gray(60), after[31 * 64 + 40])
        assertArrayEquals(untouched, background)
        assertSame(later, revised.recipe.operations[1])
        assertSame(separate, revised.recipe.operations[2])
    }

    private fun stroke(y: Int, strength: Int = 255, hardness: Float = 1f) =
        ProCloneStroke(point(12, y),
            ProMaskStroke(listOf(point(40, y)), RADIUS, 255, hardness), strength)

    private fun operation(
        ordinal: Int, stroke: ProCloneStroke, color: Int,
        sampling: ProCloneSampling = ProCloneSampling.ORIGINAL
    ) = ProCloneOperation(id(ordinal), stroke,
        requireNotNull(ProCloneDonorPatch.capture(target, 7L, stroke) { _, output -> output.fill(gray(color)) }),
        sampling = sampling)

    private fun render(record: ProAuthoredClone, original: IntArray): IntArray =
        IntArray(original.size).also {
            requireNotNull(record.recipe.samplerFor(target, size))
                .fill(ProCloneRegion(0, 0, 64, 64), original, it)
        }

    private fun point(x: Int, y: Int) = ProMaskPoint((x + .5f) / 64, (y + .5f) / 64)
    private fun mix(background: Int, donor: Int, coverage: Int, strength: Int) =
        (background + (donor - background) * coverage * strength / 65_025.0).roundToInt()
    private fun gray(value: Int) = -0x1000000 or (value shl 16) or (value shl 8) or value
    private fun id(value: Int) = "97000000-0000-4000-8000-" + value.toString().padStart(12, '0')

    private companion object {
        const val RADIUS = 6f / 64f
    }
}
