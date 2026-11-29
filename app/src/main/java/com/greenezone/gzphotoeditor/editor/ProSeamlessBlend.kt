package com.greenezone.gzphotoeditor.editor

import kotlin.math.floor
import kotlin.math.roundToInt

/** Donor-gradient repair in the original-oriented, native pixel grid. */
internal object ProSeamlessBlend {
    const val MAX_SWEEPS = 768
    private const val FRACTION_BITS = 8

    data class Offset(val x: Int, val y: Int)
    class Declined(message: String) : IllegalArgumentException(message)

    fun supports(layer: ProLayer): Boolean = ProAuthoredClone.basisFor(layer) != null &&
        layer.edits == EditDocument() && layer.retouches.isEmpty() &&
        layer.paintedMask?.takeIf { it.enabled }?.subject?.defringe == null

    fun nativeCenter(point: ProMaskPoint, size: ProPixelSize): ProMaskPoint {
        fun snap(value: Float, count: Int): Float =
            ((floor(value.toDouble() * count).toInt().coerceIn(0, count - 1) + .5) / count).toFloat()
        return ProMaskPoint(snap(point.x, size.width), snap(point.y, size.height))
    }

    fun offset(stroke: ProCloneStroke, size: ProPixelSize): Offset? {
        val anchor = stroke.destination.points.first()
        if (stroke.alignedDestination != null || nativeCenter(anchor, size) != anchor ||
            nativeCenter(stroke.donor, size) != stroke.donor) return null
        val offset = Offset((stroke.offsetX * size.width).roundToInt(), (stroke.offsetY * size.height).roundToInt())
        return offset.takeUnless { it.x == 0 && it.y == 0 }
    }

    fun targetRegion(stroke: ProCloneStroke, target: ProCloneTarget, donor: ProCloneRegion): ProCloneRegion? {
        if (!ProHarmonicFill.supported(donor)) return null
        val offset = offset(stroke, target.size) ?: return null
        val left = donor.left - offset.x
        val top = donor.top - offset.y
        if (left < 0 || top < 0 || left + donor.width > target.size.width || top + donor.height > target.size.height)
            return null
        return ProCloneRegion(left, top, donor.width, donor.height)
    }

    /**
     * Correct the donor with a signed harmonic field whose boundary is target minus donor.
     * The prepared patch retains target samples outside the mark for later bilinear replay.
     */
    fun solve(
        width: Int, height: Int, donor: IntArray, target: IntArray, coverage: IntArray,
        checkActive: () -> Unit = {}
    ): IntArray? {
        require(width in 1..ProHarmonicFill.MAX_SIDE && height in 1..ProHarmonicFill.MAX_SIDE &&
            donor.size == width * height && target.size == donor.size && coverage.size == donor.size &&
            coverage.all { it in 0..255 })
        val evens = IntArray(donor.size)
        val odds = IntArray(donor.size)
        val boundary = IntArray(donor.size * 4)
        var even = 0
        var odd = 0
        var border = 0
        for (y in 0 until height) {
            checkActive()
            for (x in 0 until width) {
                val at = y * width + x
                if (donor[at] ushr 24 != 255 || target[at] ushr 24 != 255)
                    throw Declined("Choose opaque donor and target areas with room around the mark.")
                if (coverage[at] == 0) continue
                if (x == 0 || y == 0 || x == width - 1 || y == height - 1)
                    throw Declined("Keep the donor and target mark away from the photo edges.")
                if ((x + y) and 1 == 0) evens[even++] = at else odds[odd++] = at
                if (coverage[at - 1] == 0) boundary[border++] = at - 1
                if (coverage[at + 1] == 0) boundary[border++] = at + 1
                if (coverage[at - width] == 0) boundary[border++] = at - width
                if (coverage[at + width] == 0) boundary[border++] = at + width
            }
        }
        if (even + odd == 0) return null
        check(border > 0)
        val blended = target.copyOf()
        for (shift in intArrayOf(16, 8, 0)) {
            checkActive()
            fun channel(pixel: Int) = (pixel ushr shift) and 255
            val correction = IntArray(donor.size) { i -> (channel(target[i]) - channel(donor[i])) shl FRACTION_BITS }
            var boundarySum = 0
            for (i in 0 until border) boundarySum += correction[boundary[i]]
            val initial = boundarySum / border
            for (index in 0 until even) correction[evens[index]] = initial
            for (index in 0 until odd) correction[odds[index]] = initial
            relaxRepairHarmonicPlane(correction, width, evens, even, odds, odd, MAX_SWEEPS, checkActive)
            for (i in blended.indices) if (coverage[i] > 0) {
                val source = channel(donor[i]) shl FRACTION_BITS
                val intensity = ((source + correction[i] + (1 shl (FRACTION_BITS - 1))) shr FRACTION_BITS)
                    .coerceIn(0, 255)
                blended[i] = (blended[i] and (255 shl shift).inv()) or (intensity shl shift)
            }
        }
        checkActive()
        return blended.takeUnless { it.contentEquals(target) }
    }

    fun capture(
        target: ProCloneTarget,
        contentRevision: Long,
        stroke: ProCloneStroke,
        checkActive: () -> Unit,
        readOriginal: (ProCloneRegion, IntArray) -> Unit,
        readWorkingTarget: (ProCloneRegion, IntArray) -> Unit
    ): ProCloneDonorPatch? = ProCloneDonorPatch.capture(target, contentRevision, stroke, checkActive) { donor, samples ->
        val working = targetRegion(stroke, target, donor)
            ?: throw Declined("Use a smaller stroke away from both the donor and target edges.")
        val original = IntArray(working.pixelCount)
        readWorkingTarget(working, original)
        checkActive()
        readOriginal(donor, samples)
        val width = target.size.width
        val height = target.size.height
        val dx = 1.0 / width
        val dy = 1.0 / height
        val coverage = IntArray(working.pixelCount)
        val grid = ProMaskRegion(working.width, working.height, dx * .5, dy * .5, dx, 0.0, 0.0, dy,
            columnOffset = working.left, rowOffset = working.top)
        ProMaskCoverage(listOf(stroke.destination)).sampler(width, height, checkActive).apply(grid, coverage, checkActive)
        val solved = solve(working.width, working.height, samples, original, coverage, checkActive)
            ?: throw Declined("The donor would leave the marked area unchanged.")
        solved.copyInto(samples)
    }
}
