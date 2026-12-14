package com.greenezone.gzphotoeditor

import com.greenezone.gzphotoeditor.editor.*
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class ProCloneRefreshTest {
    @Test fun fixedAndLaterAlignedRefreshKeepTheCompleteStrokeAndPeers() {
        val original = record()
        for (selected in original.recipe.operations) {
            val oldPixels = original.recipe.operations.map { it.donor.copyPixels() }
            val start = selected.stroke.destination.points.first()
            val anchor = selected.stroke.alignedDestination ?: start
            val effectiveDonor = ProMaskPoint(start.x + selected.stroke.donor.x - anchor.x,
                start.y + selected.stroke.donor.y - anchor.y)
            assertNull(ProCloneDonorResample.prepare(original, selected, effectiveDonor, original.donorPixels))
            val plan = requireNotNull(ProCloneDonorResample.prepareRefresh(original, selected, original.donorPixels))
            val updated = plan.capture(19L, {}) { region, output -> read(region, output, changed = true) }
            assertNotSame(original, updated)
            assertEquals(original.source, updated.source)
            assertEquals(original.target, updated.target)
            assertEquals(original.donorPixels, updated.donorPixels)
            original.recipe.operations.zip(updated.recipe.operations).forEachIndexed { index, (old, fresh) ->
                if (old === selected) {
                    assertEquals(old.copy(donor = fresh.donor), fresh)
                    assertSame(old.stroke, fresh.stroke)
                    assertEquals(old.stroke, fresh.stroke)
                    assertEquals(old.donor.ref.copy(contentRevision = 19L, sha256 = fresh.donor.ref.sha256),
                        fresh.donor.ref)
                    assertNotEquals(old.donor.ref.sha256, fresh.donor.ref.sha256)
                    val region = fresh.donor.ref.region
                    val expected = IntArray(region.pixelCount)
                    read(region, expected, changed = true)
                    assertArrayEquals(expected, fresh.donor.copyPixels())
                } else {
                    assertSame(old, fresh)
                    assertArrayEquals(oldPixels[index], fresh.donor.copyPixels())
                }
                assertArrayEquals(oldPixels[index], old.donor.copyPixels())
            }
        }
        val aligned = original.recipe.operations.last().stroke
        assertNotEquals(aligned.destination.points.first(), aligned.alignedDestination)
        assertEquals(point(32, 32), aligned.alignedDestination)
    }

    @Test fun refreshUsesExactMembershipBoundsAndNoOpIdentityAndCancelsWithoutPublication() {
        val original = record()
        val selected = original.recipe.operations.last()
        assertNull(ProCloneDonorResample.prepareRefresh(original, selected.copy(), original.donorPixels))
        assertNull(ProCloneDonorResample.prepareRefresh(original, selected, original.donorPixels - 1))
        assertNull(ProCloneDonorResample.prepareRefresh(original, selected,
            ProAuthoredClone.MAX_DOCUMENT_PATCH_PIXELS + 1))
        val atLimit = requireNotNull(ProCloneDonorResample.prepareRefresh(original, selected,
            ProAuthoredClone.MAX_DOCUMENT_PATCH_PIXELS))
        val same = atLimit.capture(99L, {}) { region, output -> read(region, output, changed = false) }
        assertSame("A newer read revision alone must not create an edit", original, same)

        // A historical clipped Fixed patch is representable, but refresh must not silently
        // accept a donor footprint beyond the original image.
        val clippedStroke = ProCloneStroke(ProMaskPoint(.01f, .01f), destination(32, 32))
        val clipped = operation(3, clippedStroke)
        val clippedRecord = ProAuthoredClone(source, ProCloneRecipe(listOf(clipped)))
        assertNotNull(clippedStroke.donorRegionFor(target))
        assertNull(ProCloneDonorResample.prepareRefresh(clippedRecord, clipped, clippedRecord.donorPixels))

        val frozen = original.recipe.operations.map { it.donor.copyPixels() }
        var checks = 0
        var reads = 0
        val plan = requireNotNull(ProCloneDonorResample.prepareRefresh(original, selected, original.donorPixels))
        try {
            plan.capture(20L, {
                checks++
                if (checks == 2) throw CancellationException("fixture cancelled after source read")
            }) { region, output ->
                reads++
                read(region, output, changed = true)
            }
            fail("A cancelled read must not publish a refreshed recipe")
        } catch (expected: CancellationException) {
            assertEquals("fixture cancelled after source read", expected.message)
        }
        assertEquals(1, reads)
        original.recipe.operations.forEachIndexed { index, operation ->
            assertArrayEquals(frozen[index], operation.donor.copyPixels())
        }
        assertSame(original, plan.capture(21L, {}) { region, output -> read(region, output, changed = false) })
    }

    private fun record(): ProAuthoredClone {
        val fixed = operation(1, ProCloneStroke(point(16, 16), destination(32, 32), strength = 173))
        val laterAligned = operation(2, ProCloneStroke(point(16, 16), destination(40, 40),
            strength = 211, alignedDestination = point(32, 32)))
        return ProAuthoredClone(source, ProCloneRecipe(listOf(fixed, laterAligned)))
    }

    private fun operation(number: Int, stroke: ProCloneStroke): ProCloneOperation {
        val patch = requireNotNull(ProCloneDonorPatch.capture(target, 7L, stroke) { region, output ->
            read(region, output, changed = false)
        })
        return ProCloneOperation(id(number + 10), stroke, patch, sampling = ProCloneSampling.CURRENT_AND_BELOW)
    }

    private fun read(region: ProCloneRegion, output: IntArray, changed: Boolean) {
        for (row in 0 until region.height) for (column in 0 until region.width) {
            val x = region.left + column
            val y = region.top + row
            val pixel = 0xff000000.toInt() or (x shl 16) or (y shl 8) or 17
            output[row * region.width + column] = if (changed) pixel xor 0x00ffffff else pixel
        }
    }

    private companion object {
        val size = ProPixelSize(64, 64)
        val target = ProCloneTarget(id(1), "refresh-placement", 0L, size)
        val source = ProMaskSourceRef("a".repeat(64), 100L, size)
        fun id(number: Int) = "97000000-0000-4000-8000-" + number.toString().padStart(12, '0')
        fun point(x: Int, y: Int) = ProMaskPoint((x + .5f) / 64, (y + .5f) / 64)
        fun destination(x: Int, y: Int) = ProMaskStroke(listOf(point(x, y)), .05f, 255)
    }
}
