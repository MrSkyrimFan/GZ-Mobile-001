package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ProRepairStrengthTest {
    private val canvas = ProPixelSize(32, 32)
    private val target = ProCloneTarget(id(1), "strength-source", 0L, canvas)
    private val source = ProMaskSourceRef("b".repeat(64), 4_096L, canvas)

    @Test fun keepsFrozenIdentityOrderAndOriginalAcrossSamplingAndAlignment() {
        for (sampling in listOf(ProCloneSampling.ORIGINAL,
            ProCloneSampling.CURRENT_AND_BELOW, ProCloneSampling.VISIBLE)) {
            val before = operation(2, stroke(8), rgb(40, 60, 80))
            val selectedStroke = stroke(16, strength = 173).copy(
                alignedDestination = if (sampling == ProCloneSampling.VISIBLE) point(18, 16) else null)
            val selected = operation(3, selectedStroke, rgb(120, 140, 160), sampling)
            val after = operation(4, stroke(24), rgb(180, 200, 220))
            val original = ProAuthoredClone(source, ProCloneRecipe(listOf(before, selected, after)))
            val frozen = selected.donor.copyPixels()
            val previous = before.donor.copyPixels()
            val later = after.donor.copyPixels()

            val revised = requireNotNull(ProRepairStrength.preview(original, selected, 96))
            val changed = revised.recipe.operations[1]

            assertSame(source, revised.source)
            assertSame(original.target, revised.target)
            assertEquals(original.donorPixels, revised.donorPixels)
            assertEquals(original.recipe.operations.map { it.id }, revised.recipe.operations.map { it.id })
            assertSame(before, revised.recipe.operations[0])
            assertSame(after, revised.recipe.operations[2])
            assertNotSame(selected, changed)
            assertSame(selected.donor, changed.donor)
            assertSame(selected.stroke.destination, changed.stroke.destination)
            assertSame(selected.stroke.donor, changed.stroke.donor)
            assertSame(selected.stroke.alignedDestination, changed.stroke.alignedDestination)
            assertEquals(selected.kind, changed.kind)
            assertEquals(sampling, changed.sampling)
            assertEquals(96, changed.stroke.strength)
            assertEquals(selected.stroke.copy(strength = 96), changed.stroke)
            assertEquals(173, selected.stroke.strength)
            assertSame(selected, original.recipe.operations[1])
            assertArrayEquals(frozen, changed.donor.copyPixels())
            assertArrayEquals(previous, before.donor.copyPixels())
            assertArrayEquals(later, after.donor.copyPixels())
        }
    }

    @Test fun refusesInvalidNoOpStaleAndUnsupportedWithoutChangingOriginal() {
        val selected = operation(2, stroke(16, strength = 173), rgb(120, 140, 160))
        val original = ProAuthoredClone(source, ProCloneRecipe(listOf(selected)))
        val frozen = selected.donor.copyPixels()
        for (strength in listOf(Int.MIN_VALUE, -1, 0, 256, Int.MAX_VALUE, 173)) {
            assertNull(ProRepairStrength.preview(original, selected, strength))
        }
        val equalCopy = selected.copy()
        assertEquals(selected, equalCopy)
        assertNotSame(selected, equalCopy)
        assertNull(ProRepairStrength.preview(original, equalCopy, 96))
        assertNull(ProRepairStrength.preview(original, selected.copy(id = id(9)), 96))
        assertNull(ProRepairStrength.preview(original,
            selected.copy(stroke = selected.stroke.copy(strength = 172)), 96))

        val revised = requireNotNull(ProRepairStrength.preview(original, selected, 96))
        assertNull(ProRepairStrength.preview(revised, selected, 64))
        val unsupported = selected.copy(kind = ProCloneOperationKind.SEAMLESS_BLEND)
        val unsupportedRecord = ProAuthoredClone(source, ProCloneRecipe(listOf(unsupported)))
        assertNull(ProRepairStrength.preview(unsupportedRecord, unsupported, 96))
        assertSame(unsupported, unsupportedRecord.recipe.operations.single())
        assertSame(selected, original.recipe.operations.single())
        assertEquals(173, selected.stroke.strength)
        assertArrayEquals(frozen, selected.donor.copyPixels())
        assertArrayEquals(frozen, unsupported.donor.copyPixels())
    }

    @Test fun replayKeepsLaterOperationOrderAndChangesOnlyTheSelectedSupport() {
        val selected = operation(2, stroke(16), rgb(220, 140, 60),
            ProCloneSampling.CURRENT_AND_BELOW)
        val later = operation(3, stroke(16, strength = 64), rgb(40, 80, 200),
            ProCloneSampling.VISIBLE)
        val separate = operation(4, stroke(24), rgb(80, 120, 160))
        val original = ProAuthoredClone(source, ProCloneRecipe(listOf(selected, later, separate)))
        val background = IntArray(canvas.pixelCount.toInt()) { rgb(20, 40, 60) }
        background[0] = 0x00112233
        val originalBackground = background.copyOf()
        val frozen = selected.donor.copyPixels()
        val revised = requireNotNull(ProRepairStrength.preview(original, selected, 128))
        val before = render(original, background)
        val after = render(revised, background)
        val center = 16 * canvas.width + 20

        // Full coverage: the selected patch blends first, then the later 64/255 patch.
        // 128/255 gives (120,90,60), then the later patch gives (100,87,95).
        assertEquals(rgb(175, 125, 95), before[center])
        assertEquals(rgb(100, 87, 95), after[center])
        assertEquals(rgb(80, 120, 160), after[24 * canvas.width + 20])
        assertEquals(0x00112233, after[0])
        for (y in 0 until canvas.height) for (x in 0 until canvas.width) {
            if (x !in 18..22 || y !in 14..18) {
                val index = y * canvas.width + x
                assertEquals("Unselected pixel ($x,$y)", before[index], after[index])
            }
        }
        val changed = revised.recipe.operations.first()
        val minimum = requireNotNull(ProRepairStrength.preview(revised, changed, 1))
        val maximum = requireNotNull(ProRepairStrength.preview(revised, changed, 255))
        assertEquals(rgb(26, 50, 95), render(minimum, background)[center])
        assertArrayEquals(before, render(maximum, background))
        assertArrayEquals(originalBackground, background)
        assertArrayEquals(frozen, selected.donor.copyPixels())
        assertSame(later, revised.recipe.operations[1])
        assertSame(separate, revised.recipe.operations[2])
    }

    @Test fun harmonicFillReplaysRevisedStrengthFromTheSameSolvedPatch() {
        val mark = ProMaskStroke(listOf(point(16, 16)), .0625f, 255)
        val fillStroke = ProHarmonicFill.plan(target, mark, 255)
        val pixels = IntArray(canvas.pixelCount.toInt()) { rgb(100, 100, 100) }
        val center = 16 * canvas.width + 16
        pixels[center] = rgb(20, 20, 20)
        val originalPixels = pixels.copyOf()
        var reads = 0
        val solved = requireNotNull(ProHarmonicFill.capture(target, 19L, fillStroke, {}) { region, output ->
            reads++
            read(region, output, pixels)
        })
        val fill = ProCloneOperation(id(2), fillStroke, solved, ProCloneOperationKind.HARMONIC_FILL)
        val original = ProAuthoredClone(source, ProCloneRecipe(listOf(fill)))
        val frozen = solved.copyPixels()
        val revised = requireNotNull(ProRepairStrength.preview(original, fill, 64))
        val changed = revised.recipe.operations.single()
        val before = render(original, pixels)
        val after = render(revised, pixels)

        assertEquals(1, reads)
        assertEquals(rgb(100, 100, 100), before[center])
        // The frozen 100-level fill over original 20 at 64/255 rounds to 40.
        assertEquals(rgb(40, 40, 40), after[center])
        assertSame(source, revised.source)
        assertSame(solved, changed.donor)
        assertSame(mark, changed.stroke.destination)
        assertSame(fill.stroke.donor, changed.stroke.donor)
        assertEquals(ProCloneOperationKind.HARMONIC_FILL, changed.kind)
        assertEquals(ProCloneSampling.ORIGINAL, changed.sampling)
        assertEquals(19L, changed.donor.ref.contentRevision)
        assertEquals(original.donorPixels, revised.donorPixels)
        assertTrue(changed.stroke.offsetX == 0.0 && changed.stroke.offsetY == 0.0)
        assertSame(fill, original.recipe.operations.single())
        assertEquals(255, fill.stroke.strength)
        assertArrayEquals(frozen, solved.copyPixels())
        assertArrayEquals(originalPixels, pixels)
        for (y in 0 until canvas.height) for (x in 0 until canvas.width) {
            if (x !in 14..18 || y !in 14..18) {
                val index = y * canvas.width + x
                assertEquals("Outside fill ($x,$y)", pixels[index], after[index])
            }
        }
    }

    private fun stroke(y: Int, strength: Int = 255): ProCloneStroke =
        ProCloneStroke(point(6, y), ProMaskStroke(listOf(point(20, y)), .0625f, 255),
            strength = strength)

    private fun operation(
        ordinal: Int, stroke: ProCloneStroke, color: Int,
        sampling: ProCloneSampling = ProCloneSampling.ORIGINAL
    ): ProCloneOperation = ProCloneOperation(id(ordinal), stroke,
        requireNotNull(ProCloneDonorPatch.capture(target, 7L, stroke) { _, output -> output.fill(color) }),
        sampling = sampling)

    private fun render(record: ProAuthoredClone, original: IntArray): IntArray {
        val output = IntArray(original.size)
        requireNotNull(record.recipe.samplerFor(target, canvas))
            .fill(ProCloneRegion(0, 0, canvas.width, canvas.height), original, output)
        return output
    }

    private fun read(region: ProCloneRegion, output: IntArray, pixels: IntArray) {
        for (row in 0 until region.height) {
            val start = (region.top + row) * canvas.width + region.left
            pixels.copyInto(output, row * region.width, start, start + region.width)
        }
    }

    private fun point(x: Int, y: Int) =
        ProMaskPoint((x + .5f) / canvas.width, (y + .5f) / canvas.height)

    private fun rgb(red: Int, green: Int, blue: Int) =
        -0x1000000 or (red shl 16) or (green shl 8) or blue

    private fun id(ordinal: Int) =
        "65000000-0000-4000-8000-" + ordinal.toString().padStart(12, '0')
}
