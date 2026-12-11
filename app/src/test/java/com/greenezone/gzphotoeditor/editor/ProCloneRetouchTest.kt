package com.greenezone.gzphotoeditor.editor

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ProCloneRetouchTest {
    private val target = ProCloneTarget("10000000-0000-4000-8000-000000000001", "placement", 9L, ProPixelSize(8, 4))
    private val emptyColor = 0xff090807.toInt()
    private val opaqueRed = 0xffff0000.toInt()

    @Test
    fun nativeRepairRefusesUprightOnTheTargetOrStackDonor() {
        val targetLayer = ProLayer(
            uri = "content://test/target",
            aspect = target.size.aspect,
            sourceSize = target.size,
            sourcePlacement = ProSourcePlacement("target", .5f, .5f, 1f),
            layerId = operationId(1)
        )
        val donorLayer = targetLayer.copy(
            uri = "content://test/donor",
            sourcePlacement = ProSourcePlacement("donor", .5f, .5f, 1f),
            layerId = operationId(2)
        )
        val targetBasis = ProCloneTarget(operationId(1), "target", 0L, target.size)
        val donorBasis = ProCloneTarget(operationId(2), "donor", 0L, target.size)
        assertEquals(targetBasis, ProAuthoredClone.basisFor(targetLayer))
        assertEquals(donorBasis, ProAuthoredClone.basisFor(donorLayer))

        val uprightRecipes = listOf(
            EditDocument(verticalUpright = .45f),
            EditDocument(horizontalUpright = -.45f),
            EditDocument(verticalUpright = -.45f, horizontalUpright = .45f)
        )
        for (recipe in uprightRecipes) {
            val warpedTarget = targetLayer.copy(edits = recipe)
            val warpedDonor = donorLayer.copy(edits = recipe)
            assertNull(ProAuthoredClone.basisFor(warpedTarget))
            assertNull(ProAuthoredClone.basisFor(warpedDonor))

            val targetWarped = ProDocument(layers = listOf(donorLayer, warpedTarget), canvasSize = target.size)
            val donorWarped = ProDocument(layers = listOf(warpedDonor, targetLayer), canvasSize = target.size)
            for (sampling in listOf(ProCloneSampling.CURRENT_AND_BELOW, ProCloneSampling.VISIBLE)) {
                assertNull(ProCloneStackSample.prepare(targetWarped, warpedTarget, sampling))
                assertNull(ProCloneStackSample.prepare(donorWarped, targetLayer, sampling))
                assertNull(ProCloneStackSample.prepare(donorWarped, targetLayer, sampling, healing = true))
            }
        }
    }

    @Test
    fun continuousClonePaintsExactPixelsBetweenEventsAndLeavesOtherPixelsAlone() {
        val stroke = stroke(at(1, 1), at(4, 1), at(6, 1))
        val operation = capture(stroke)
        val source = IntArray(32) { emptyColor }
        val result = IntArray(35) { 0x12345678 }
        val sampler = checkNotNull(ProCloneRecipe(listOf(operation)).samplerFor(target, target.size))
        sampler.fill(ProCloneRegion(0, 0, 8, 4), source, result)
        val expected = source.copyOf()
        for (column in 4..6) expected[8 + column] = donorPixel(column - 3, 1)
        assertArrayEquals(expected, result.copyOfRange(0, 32))
        assertArrayEquals(IntArray(3) { 0x12345678 }, result.copyOfRange(32, 35))
    }

    @Test
    fun collinearEventsDoNotIntensifyStrokeAndResizedUnevenTilesHaveNoSeams() {
        val donor = at(1, 1)
        val first = at(3, 1)
        val middle = at(4, 1)
        val last = at(6, 1)
        val sparse = stroke(donor, first, last, radius = .5f, hardness = 0f, strength = 171)
        val dense = stroke(donor, first, middle, middle, last, radius = .5f, hardness = 0f, strength = 171)
        val outputSize = ProPixelSize(19, 9)
        val all = ProCloneRegion(0, 0, 19, 9)
        val expected = render(listOf(capture(sparse)), all, outputSize)
        assertArrayEquals(expected, render(listOf(capture(dense)), all, outputSize))
        assertTrue(expected.any { it != emptyColor })
        val sampler = checkNotNull(ProCloneRecipe(listOf(capture(sparse))).samplerFor(target, outputSize))
        val recombined = IntArray(19 * 9)
        for (tile in listOf(
            ProCloneRegion(0, 0, 7, 5), ProCloneRegion(7, 0, 12, 5),
            ProCloneRegion(0, 5, 7, 4), ProCloneRegion(7, 5, 12, 4)
        )) {
            val pixels = IntArray(tile.pixelCount) { emptyColor }
            sampler.fill(tile, pixels, pixels)
            for (row in 0 until tile.height) {
                val offset = row * tile.width
                pixels.copyInto(recombined, (row + tile.top) * 19 + tile.left, offset, offset + tile.width)
            }
        }
        assertArrayEquals(expected, recombined)
    }

    @Test
    fun fixedResetsAtNewDestinationAndAlignedKeepsInitialDonorOffset() {
        val donor = at(0, 1)
        val initial = at(4, 1)
        val next = at(6, 1)
        val first = capture(stroke(donor, initial))
        val fixed = capture(stroke(donor, next), id = 2)
        val aligned = capture(stroke(donor, next, aligned = initial), id = 2)
        val reset = render(listOf(first, fixed))
        val continuing = render(listOf(first, aligned))
        assertEquals(donorPixel(0, 1), reset[12])
        assertEquals(donorPixel(0, 1), continuing[12])
        assertEquals(donorPixel(0, 1), reset[14])
        assertEquals(donorPixel(2, 1), continuing[14])
        assertEquals(emptyColor, continuing[13])
    }

    @Test
    fun softnessAndBrushStrengthBlendWithStraightAlphaAndLeaveOutOfFrameOffsetsAlone() {
        val soft = stroke(at(3, 1), at(3, 1), radius = .5f, hardness = 0f, strength = 128)
        val blend = render(listOf(capture(soft, pixel = { _, _ -> opaqueRed })), original = 0xff000000.toInt())
        assertEquals(0xff800000.toInt(), blend[11])
        assertEquals(0xff400000.toInt(), blend[3])
        assertEquals(0xff000000.toInt(), blend[1])

        val overflow = stroke(at(7, 1), at(6, 1), at(7, 1))
        val edged = render(listOf(capture(overflow)))
        assertEquals(donorPixel(7, 1), edged[14])
        assertEquals(emptyColor, edged[15])
    }

    @Test
    fun interpolationDiscardsHiddenRgbAndPartiallyTransparentDonorUsesSourceOver() {
        val four = target.copy(size = ProPixelSize(4, 4))
        val sample = ProCloneStroke(
            ProMaskPoint(.25f, .375f), ProMaskStroke(listOf(ProMaskPoint(.625f, .375f)), .24f, 255)
        )
        val operation = capture(sample, owner = four, pixel = { x, _ ->
            if (x == 0) opaqueRed else 0x000000ff
        })
        val tile = ProCloneRegion(0, 0, 4, 4)
        val transparent = render(listOf(operation), tile, four.size, four, 0)
        assertEquals(0x80ff0000.toInt(), transparent[6])
        val blue = render(listOf(operation), tile, four.size, four, 0xff0000ff.toInt())
        assertEquals(0xff800080.toInt(), blue[6])
        assertEquals(0xff0000ff.toInt(), blue[5])
        val zeroAlpha = capture(sample, owner = four, pixel = { _, _ -> 0x00abcdef })
        val transparentHidden = render(listOf(zeroAlpha), tile, four.size, four, 0x00010203)
        assertTrue(transparentHidden.all { it == 0x00010203 })
    }

    @Test
    fun donorSnapshotAndVerifiedReloadSurviveEditsAndRejectChangedPixelsOrOwner() {
        val brush = stroke(at(1, 1), at(4, 1))
        lateinit var retainedReadBuffer: IntArray
        val patch = checkNotNull(ProCloneDonorPatch.capture(target, 12L, brush) { region, pixels ->
            retainedReadBuffer = pixels
            for (row in 0 until region.height) {
                for (column in 0 until region.width) {
                    pixels[row * region.width + column] = donorPixel(region.left + column, region.top + row)
                }
            }
        })
        val bytes = ByteBuffer.allocate(patch.ref.region.pixelCount * 4)
        patch.copyPixels().forEach { bytes.putInt(it) }
        val expectedHash = MessageDigest.getInstance("SHA-256").digest(bytes.array()).joinToString("") {
            "%02x".format(it.toInt() and 255)
        }
        assertEquals(expectedHash, patch.ref.sha256)
        retainedReadBuffer.fill(0)
        val archived = patch.copyPixels()
        val restored = checkNotNull(ProCloneDonorPatch.restore(patch.ref, archived))
        assertEquals(patch, restored)
        archived[0] = archived[0] xor 1
        assertNull(ProCloneDonorPatch.restore(patch.ref, archived))
        assertNull(ProCloneDonorPatch.restore(patch.ref, archived.copyOf(archived.size - 1)))
        val committed = ProCloneOperation(operationId(1), brush, restored)
        assertEquals(donorPixel(1, 1), render(listOf(committed))[12])
        val resampled = capture(brush, contentRevision = 13L, pixel = { _, _ -> opaqueRed })
        assertEquals(opaqueRed, render(listOf(resampled))[12])
        assertNotEquals(committed.donor, resampled.donor)
        assertInvalid { ProCloneOperation(operationId(2), stroke(at(0, 0), at(6, 0)), patch) }

        val recipe = ProCloneRecipe(listOf(committed))
        assertNotNull(recipe.samplerFor(target.copy(), target.size))
        assertNull(recipe.samplerFor(target.copy(sourceRevision = 10L), target.size))
        assertNull(recipe.samplerFor(target.copy(placementId = "other"), target.size))
        assertNull(recipe.samplerFor(target.copy(layerId = operationId(99)), target.size))
        assertInvalid { ProCloneRecipe(listOf(committed, committed)) }
        val other = capture(brush, id = 2, owner = target.copy(sourceRevision = 10L))
        assertInvalid { ProCloneRecipe(listOf(committed, other)) }
    }

    @Test
    fun budgetRejectsOversizedFootprintAndAggregateBeforeReplaying() {
        val wide = target.copy(size = ProPixelSize(1024, 1024))
        val whole = stroke(ProMaskPoint(.5f, .5f), ProMaskPoint(.5f, .5f), radius = 1f)
        assertNull(whole.donorRegionFor(wide))
        assertFalse(ProCloneRecipe().canAppend(wide, operationId(1), whole))
        var read = false
        assertNull(ProCloneDonorPatch.capture(wide, 1L, whole) { _, _ -> read = true })
        assertFalse(read)

        val repeatedPoints = Array(ProMaskCoverage.MAX_POINTS_PER_STROKE) { at(4, 1) }
        val heavy = stroke(at(1, 1), *repeatedPoints)
        val first = capture(heavy, id = 1)
        val second = capture(heavy, id = 2)
        val atPointLimit = ProCloneRecipe(listOf(first, second))
        assertEquals(2, atPointLimit.operations.size)
        assertFalse(atPointLimit.canAppend(target, operationId(3), heavy))
        assertInvalid { ProCloneRecipe(listOf(first, second, capture(heavy, id = 3))) }

        val square = target.copy(size = ProPixelSize(512, 512))
        val budgetPatch = capture(whole, owner = square)
        assertEquals(262_144, budgetPatch.donor.ref.region.pixelCount)
        val four = (1..4).map { budgetPatch.copy(id = operationId(it)) }
        assertTrue(ProCloneRecipe(four.take(3)).canAppend(square, operationId(4), whole))
        assertEquals(4, ProCloneRecipe(four).operations.size)
        assertFalse(ProCloneRecipe(four).canAppend(square, operationId(5), whole))
        assertInvalid { ProCloneRecipe(four + budgetPatch.copy(id = operationId(5))) }
    }

    @Test
    fun cancellationAfterReadOrDuringReplayDoesNotPublishPartialOutput() {
        val brush = stroke(at(1, 1), at(4, 1), at(6, 1))
        var donorRead = false
        assertCancelled {
            ProCloneDonorPatch.capture(target, 3L, brush, {
                if (donorRead) throw CancellationException()
            }) { _, buffer ->
                buffer.fill(opaqueRed)
                donorRead = true
            }
        }
        assertTrue(donorRead)

        val recipe = ProCloneRecipe(listOf(capture(brush)))
        val sampler = checkNotNull(recipe.samplerFor(target, target.size))
        val out = IntArray(33) { 0x12345678 }
        val inPixels = IntArray(32) { emptyColor }
        var checks = 0
        assertCancelled {
            sampler.fill(ProCloneRegion(0, 0, 8, 4), inPixels, out) {
                if (++checks >= 6) throw CancellationException()
            }
        }
        assertArrayEquals(IntArray(33) { 0x12345678 }, out)
        sampler.fill(ProCloneRegion(0, 0, 8, 4), inPixels, out)
        assertEquals(donorPixel(1, 1), out[12])
        assertEquals(0x12345678, out[32])
    }

    private fun at(x: Int, y: Int) = ProMaskPoint((x + .5f) / 8, (y + .5f) / 4)

    private fun stroke(
        donor: ProMaskPoint,
        vararg points: ProMaskPoint,
        radius: Float = .24f,
        hardness: Float = 1f,
        strength: Int = 255,
        aligned: ProMaskPoint? = null
    ) = ProCloneStroke(donor, ProMaskStroke(points.toList(), radius, 255, hardness), strength, aligned)

    private fun capture(
        stroke: ProCloneStroke,
        id: Int = 1,
        owner: ProCloneTarget = target,
        contentRevision: Long = 12L,
        pixel: (Int, Int) -> Int = ::donorPixel
    ): ProCloneOperation {
        val patch = checkNotNull(ProCloneDonorPatch.capture(owner, contentRevision, stroke) { region, output ->
            for (row in 0 until region.height) {
                for (column in 0 until region.width) {
                    output[row * region.width + column] = pixel(region.left + column, region.top + row)
                }
            }
        })
        return ProCloneOperation(operationId(id), stroke, patch)
    }

    private fun render(
        operations: List<ProCloneOperation>,
        tile: ProCloneRegion = ProCloneRegion(0, 0, 8, 4),
        outputSize: ProPixelSize = target.size,
        owner: ProCloneTarget = target,
        original: Int = emptyColor
    ): IntArray {
        val sampler = checkNotNull(ProCloneRecipe(operations).samplerFor(owner, outputSize))
        val pixels = IntArray(tile.pixelCount) { original }
        sampler.fill(tile, pixels, pixels)
        return pixels
    }

    private fun donorPixel(x: Int, y: Int): Int =
        0xff000000.toInt() or (((x * 29 + y * 3) and 255) shl 16) or
            (((y * 49 + x * 2) and 255) shl 8) or ((y * 19 + x * 7) and 255)

    private fun operationId(value: Int): String =
        "20000000-0000-4000-8000-" + value.toString().padStart(12, '0')

    private fun assertInvalid(action: () -> Unit) {
        try {
            action()
            fail("Expected invalid clone data")
        } catch (_: IllegalArgumentException) {
            return
        }
    }

    private fun assertCancelled(action: () -> Unit) {
        try {
            action()
            fail("Expected cancellation")
        } catch (_: CancellationException) {
            return
        }
    }
}
