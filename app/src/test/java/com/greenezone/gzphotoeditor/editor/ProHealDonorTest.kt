package com.greenezone.gzphotoeditor.editor

import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ProHealDonorTest {
    private val size = ProPixelSize(24, 16)
    private val target = ProCloneTarget(id(1), "source-placement", 0L, size)
    private val source = ProMaskSourceRef("a".repeat(64), 1_234L, size)
    private val firstStroke = ProCloneStroke(
        point(4, 6), ProMaskStroke(listOf(point(17, 6)), .07f, 255, hardness = .6f), strength = 173
    )
    private val originalPixels = IntArray(size.pixelCount.toInt()) { index ->
        when {
            index == 6 * size.width + 4 -> rgb(90, 110, 130)
            index % size.width < 12 -> rgb(40, 70, 100)
            else -> rgb(150, 160, 170)
        }
    }

    @Test fun revisionUsesOriginalTargetToneAndKeepsTheChosenIdAndLaterRepairs() {
        val first = operation(2, firstStroke, sampling = ProCloneSampling.CURRENT_AND_BELOW)
        val laterStroke = firstStroke.copy(donor = point(4, 11),
            destination = ProMaskStroke(listOf(point(17, 11)), firstStroke.destination.radius,
                firstStroke.destination.target, firstStroke.destination.hardness,
                firstStroke.destination.opacityPercent, firstStroke.destination.pressureSamples,
                firstStroke.destination.flowPercent))
        val later = operation(3, laterStroke, sampling = ProCloneSampling.VISIBLE)
        val original = ProAuthoredClone(source, ProCloneRecipe(listOf(first, later)))
        val originalPatch = first.donor.copyPixels()
        val laterPatch = later.donor.copyPixels()
        val donor = IntArray(originalPixels.size) { rgb(20, 50, 80) }.apply {
            this[6 * this@ProHealDonorTest.size.width + 7] = rgb(70, 90, 110)
        }
        val originalBefore = originalPixels.copyOf()
        val donorBefore = donor.copyOf()
        var targetReads = 0
        var donorReads = 0
        val plan = requireNotNull(ProHealDonorRevise.prepare(original, first, point(7, 6), original.donorPixels))
        val revised = requireNotNull(plan.capture(20L, {}, { region, pixels ->
            targetReads++
            read(region, pixels, originalPixels)
        }, { region, pixels ->
            donorReads++
            read(region, pixels, donor)
        }))
        val changed = revised.recipe.operations.first()

        // Independent 5x5 means are (22, 51.6, 81.2); original target tone is (150, 160, 170).
        assertEquals(rgb(198, 198, 199), value(changed, 7, 6))
        assertEquals(rgb(148, 158, 169), value(changed, 8, 6))
        assertNotEquals(donor[6 * size.width + 7], value(changed, 7, 6))
        assertEquals(1, targetReads)
        assertEquals(1, donorReads)
        assertSame(source, revised.source)
        assertEquals(original.target, revised.target)
        assertEquals(first.id, changed.id)
        assertEquals(first.kind, changed.kind)
        assertEquals(first.sampling, changed.sampling)
        assertSame(first.stroke.destination, changed.stroke.destination)
        assertEquals(first.stroke.strength, changed.stroke.strength)
        assertNull(changed.stroke.alignedDestination)
        assertEquals(point(7, 6), changed.stroke.donor)
        assertEquals(20L, changed.donor.ref.contentRevision)
        assertEquals(2, revised.recipe.operations.size)
        assertSame(later, revised.recipe.operations.last())
        assertSame(later.donor, revised.recipe.operations.last().donor)
        assertArrayEquals(originalPatch, first.donor.copyPixels())
        assertArrayEquals(laterPatch, later.donor.copyPixels())
        assertArrayEquals(originalBefore, originalPixels)
        assertArrayEquals(donorBefore, donor)
    }

    @Test fun sameCoordinateRefreshIgnoresRevisionAndUnchangedHealedContent() {
        val first = operation(2, firstStroke)
        val original = ProAuthoredClone(source, ProCloneRecipe(listOf(first)))
        val before = first.donor.copyPixels()
        val plan = requireNotNull(ProHealDonorRevise.prepare(
            original, first, first.stroke.donor, original.donorPixels
        ))
        var targetReads = 0
        var donorReads = 0
        assertNull(plan.capture(99L, {}, { region, pixels ->
            targetReads++
            read(region, pixels, originalPixels)
        }, { region, pixels ->
            donorReads++
            read(region, pixels, originalPixels)
        }))
        assertEquals(1, targetReads)
        assertEquals(1, donorReads)

        // A uniform donor-color change leaves its texture residual unchanged.
        // Comparing raw donor bytes would incorrectly turn this into an edit.
        val shiftedDonor = IntArray(originalPixels.size) { originalPixels[it] + 0x000a0a0a }
        assertNull(plan.capture(100L, {}, reader(originalPixels), reader(shiftedDonor)))
        assertEquals(1L, first.donor.ref.contentRevision)
        assertSame(first, original.recipe.operations.single())
        assertArrayEquals(before, first.donor.copyPixels())
    }

    @Test fun sameCoordinateChangedTextureRevisesOnlyTheSelectedFrozenPatch() {
        val first = operation(2, firstStroke, sampling = ProCloneSampling.VISIBLE)
        val later = operation(3, firstStroke.copy(donor = point(4, 11),
            destination = ProMaskStroke(listOf(point(17, 11)), firstStroke.destination.radius,
                firstStroke.destination.target, firstStroke.destination.hardness,
                firstStroke.destination.opacityPercent, firstStroke.destination.pressureSamples,
                firstStroke.destination.flowPercent)))
        val original = ProAuthoredClone(source, ProCloneRecipe(listOf(first, later)))
        val changedDonor = originalPixels.copyOf().apply {
            this[6 * this@ProHealDonorTest.size.width + 4] = rgb(140, 110, 130)
        }
        val revised = requireNotNull(requireNotNull(ProHealDonorRevise.prepare(
            original, first, first.stroke.donor, original.donorPixels
        )).capture(30L, {}, reader(originalPixels), reader(changedDonor)))
        val changed = revised.recipe.operations.first()
        // The red donor mean rises from 42 to 44; 150 + 140 - 44 = 246.
        assertEquals(rgb(246, 198, 199), value(changed, 4, 6))
        assertEquals(rgb(146, 158, 169), value(changed, 5, 6))
        assertEquals(first.id, changed.id)
        assertEquals(first.stroke, changed.stroke)
        assertEquals(first.sampling, changed.sampling)
        assertEquals(first.donor.ref.region, changed.donor.ref.region)
        assertNotEquals(first.donor.ref.sha256, changed.donor.ref.sha256)
        assertEquals(30L, changed.donor.ref.contentRevision)
        assertSame(later, revised.recipe.operations.last())
        assertEquals(rgb(198, 198, 199), value(first, 4, 6))
    }

    @Test fun changedCoordinatesRemainADeliberateRevisionWhenHealedPixelsMatch() {
        val flat = IntArray(originalPixels.size) { rgb(20, 50, 80) }
        val first = operation(2, firstStroke, donorPixels = flat)
        val original = ProAuthoredClone(source, ProCloneRecipe(listOf(first)))
        val revised = requireNotNull(requireNotNull(ProHealDonorRevise.prepare(
            original, first, point(7, 6), original.donorPixels
        )).capture(40L, {}, reader(originalPixels), reader(flat)))
        val changed = revised.recipe.operations.single()
        assertArrayEquals(first.donor.copyPixels(), changed.donor.copyPixels())
        assertEquals(first.donor.ref.sha256, changed.donor.ref.sha256)
        assertNotEquals(first.donor.ref.region, changed.donor.ref.region)
        assertEquals(first.id, changed.id)
        assertSame(first.stroke.destination, changed.stroke.destination)
        assertEquals(point(7, 6), changed.stroke.donor)
        assertEquals(40L, changed.donor.ref.contentRevision)
    }

    @Test fun preparationRequiresTheExactOperationAndAnUnalignedHealRecipe() {
        val first = operation(2, firstStroke)
        val original = ProAuthoredClone(source, ProCloneRecipe(listOf(first)))
        assertEquals(first, first.copy())
        assertNull(ProHealDonorRevise.prepare(original, first.copy(), point(7, 6), original.donorPixels))
        val foreignTarget = target.copy(layerId = id(9))
        val foreignPatch = requireNotNull(ProSampledHealing.capture(
            foreignTarget, 1L, firstStroke, {}, reader(originalPixels), reader(originalPixels)
        ))
        val foreign = first.copy(donor = foreignPatch)
        assertNull(ProHealDonorRevise.prepare(original, foreign, point(7, 6), original.donorPixels))

        val alignedStroke = firstStroke.copy(alignedDestination = firstStroke.destination.points.first())
        val aligned = operation(3, alignedStroke)
        val cloneRecipe = ProAuthoredClone(source, ProCloneRecipe(listOf(first, aligned)))
        assertNull(ProHealDonorRevise.prepare(cloneRecipe, first, point(7, 6), cloneRecipe.donorPixels))
        val fillStroke = firstStroke.copy(donor = firstStroke.destination.points.first())
        val fill = operation(4, fillStroke).copy(kind = ProCloneOperationKind.HARMONIC_FILL)
        val mixedRecipe = ProAuthoredClone(source, ProCloneRecipe(listOf(first, fill)))
        assertNull(ProHealDonorRevise.prepare(mixedRecipe, first, point(7, 6), mixedRecipe.donorPixels))
        assertNull(ProHealDonorRevise.prepare(mixedRecipe, fill, point(7, 6), mixedRecipe.donorPixels))
        assertNotNull(ProHealDonorRevise.prepare(original, first, point(7, 6), original.donorPixels))
    }

    @Test fun preparationRejectsIncompleteFootprintsAndPreservesTheAggregateBoundary() {
        val first = operation(2, firstStroke.copy(donor = ProMaskPoint(.25f, .375f)))
        val original = ProAuthoredClone(source, ProCloneRecipe(listOf(first)))
        assertNull(ProHealDonorRevise.prepare(original, first, ProMaskPoint(0f, 0f), original.donorPixels))
        assertNull(ProHealDonorRevise.prepare(original, first, point(6, 6), original.donorPixels - 1))
        assertNull(ProHealDonorRevise.prepare(
            original, first, point(6, 6), ProAuthoredClone.MAX_DOCUMENT_PATCH_PIXELS + 1
        ))

        // Native half-pixel movement expands this retained 6x6 footprint to 7x7.
        val replacement = requireNotNull(first.stroke.copy(donor = point(6, 6)).donorRegionFor(target))
        assertEquals(36, first.donor.ref.region.pixelCount)
        assertEquals(49, replacement.pixelCount)
        val growth = replacement.pixelCount - first.donor.ref.region.pixelCount
        assertNull(ProHealDonorRevise.prepare(
            original, first, point(6, 6), ProAuthoredClone.MAX_DOCUMENT_PATCH_PIXELS
        ))
        assertNotNull(ProHealDonorRevise.prepare(
            original, first, point(6, 6), ProAuthoredClone.MAX_DOCUMENT_PATCH_PIXELS - growth
        ))
    }

    @Test fun preparationRetainsThePerPatchCapBeforeReading() {
        val largeSize = ProPixelSize(1270, 1270)
        val largeTarget = target.copy(size = largeSize)
        val edgeStroke = ProCloneStroke(ProMaskPoint(.1f, .1f),
            ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), .1f, 255))
        val readTone: (ProCloneRegion, IntArray) -> Unit = { _, pixels -> pixels.fill(rgb(150, 160, 170)) }
        val readTexture: (ProCloneRegion, IntArray) -> Unit = { _, pixels -> pixels.fill(rgb(20, 50, 80)) }
        val edgePatch = requireNotNull(ProSampledHealing.capture(
            largeTarget, 1L, edgeStroke, {}, readTone, readTexture
        ))
        val edgeOperation = ProCloneOperation(id(2), edgeStroke, edgePatch)
        val original = ProAuthoredClone(source.copy(size = largeSize), ProCloneRecipe(listOf(edgeOperation)))
        assertTrue(edgeStroke.hasCompleteDonorFootprint(largeSize))
        assertEquals(65_536, edgePatch.ref.region.pixelCount)
        val centered = edgeStroke.copy(donor = ProMaskPoint(.5f, .5f))
        assertTrue(centered.hasCompleteDonorFootprint(largeSize))
        assertEquals(66_564, requireNotNull(centered.donorRegionFor(largeTarget)).pixelCount)
        assertNotNull(ProHealDonorRevise.prepare(
            original, edgeOperation, edgeStroke.donor, original.donorPixels
        ))
        assertNull(ProHealDonorRevise.prepare(
            original, edgeOperation, centered.donor, original.donorPixels
        ))
    }

    @Test fun captureKeepsOpaqueNeighborhoodAndCancellationRefusalsAtomic() {
        val first = operation(2, firstStroke)
        val original = ProAuthoredClone(source, ProCloneRecipe(listOf(first)))
        val before = first.donor.copyPixels()
        val plan = requireNotNull(ProHealDonorRevise.prepare(
            original, first, first.stroke.donor, original.donorPixels
        ))
        val transparentDonor = originalPixels.copyOf().apply { this[6 * this@ProHealDonorTest.size.width + 4] = 0x00445566 }
        val transparentTarget = originalPixels.copyOf().apply { this[6 * this@ProHealDonorTest.size.width + 17] = 0x00445566 }
        assertTrue(runCatching {
            plan.capture(50L, {}, reader(originalPixels), reader(transparentDonor))
        }.exceptionOrNull() is ProSampledHealing.NeedsOpaquePhoto)
        assertTrue(runCatching {
            plan.capture(50L, {}, reader(transparentTarget), reader(originalPixels))
        }.exceptionOrNull() is ProSampledHealing.NeedsOpaquePhoto)
        var reads = 0
        assertTrue(runCatching {
            plan.capture(50L, { if (reads != 0) throw CancellationException("Stopped Heal revision") },
                reader(originalPixels), { region, pixels ->
                    reads++
                    read(region, pixels, originalPixels)
                })
        }.exceptionOrNull() is CancellationException)
        assertEquals(1, reads)
        assertSame(first, original.recipe.operations.single())
        assertArrayEquals(before, first.donor.copyPixels())
    }

    private fun operation(
        ordinal: Int, stroke: ProCloneStroke, sampling: ProCloneSampling = ProCloneSampling.ORIGINAL,
        donorPixels: IntArray = originalPixels
    ): ProCloneOperation = ProCloneOperation(id(ordinal), stroke,
        requireNotNull(ProSampledHealing.capture(
            target, 1L, stroke, {}, reader(originalPixels), reader(donorPixels)
        )), sampling = sampling)

    private fun reader(sourcePixels: IntArray): (ProCloneRegion, IntArray) -> Unit =
        { region, output -> read(region, output, sourcePixels) }

    private fun read(region: ProCloneRegion, output: IntArray, sourcePixels: IntArray) {
        for (row in 0 until region.height) {
            val start = (region.top + row) * size.width + region.left
            sourcePixels.copyInto(output, row * region.width, start, start + region.width)
        }
    }

    private fun value(operation: ProCloneOperation, x: Int, y: Int): Int {
        val region = operation.donor.ref.region
        return operation.donor.copyPixels()[(y - region.top) * region.width + x - region.left]
    }

    private fun point(x: Int, y: Int) = ProMaskPoint((x + .5f) / size.width, (y + .5f) / size.height)
    private fun rgb(red: Int, green: Int, blue: Int) =
        -0x1000000 or (red shl 16) or (green shl 8) or blue
    private fun id(ordinal: Int) = "64000000-0000-4000-8000-" + ordinal.toString().padStart(12, '0')
}
