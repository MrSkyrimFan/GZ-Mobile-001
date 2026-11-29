package com.greenezone.gzphotoeditor.editor

import kotlin.math.abs

/** Bounded discrete harmonic inpainting from the known, opaque four-neighbor boundary. */
internal object ProHarmonicFill {
    const val MAX_SIDE = 64
    private const val MAX_SWEEPS = 192
    private const val FRACTION_BITS = 8

    class Declined(message: String) : IllegalArgumentException(message)

    fun supported(region: ProCloneRegion): Boolean = region.width <= MAX_SIDE && region.height <= MAX_SIDE

    fun maxBrushRadius(size: ProPixelSize): Float =
        ((MAX_SIDE - 6) / (2f * minOf(size.width, size.height)))
            .coerceIn(ProAuthoredClone.MIN_RADIUS, ProAuthoredClone.MAX_RADIUS)

    /**
     * Replaces only the marked cells. Coverage magnitude is replayed by the brush compositor;
     * during the solve, every cell with positive coverage belongs to the unknown interior.
     */
    fun apply(
        width: Int,
        height: Int,
        source: IntArray,
        coverage: IntArray,
        checkActive: () -> Unit = {}
    ): IntArray? {
        require(width in 1..MAX_SIDE && height in 1..MAX_SIDE && source.size == width * height &&
            coverage.size == source.size && coverage.all { it in 0..255 })
        val odds = IntArray(source.size)
        val evens = IntArray(source.size)
        var odd = 0
        var even = 0
        var boundaryCount = 0
        val sum = IntArray(3)
        val shifts = intArrayOf(16, 8, 0)
        for (y in 0 until height) {
            checkActive()
            for (x in 0 until width) {
                val at = y * width + x
                if (coverage[at] == 0) continue
                if (x == 0 || y == 0 || x == width - 1 || y == height - 1) {
                    throw Declined("Keep the fill mark away from the photo edge.")
                }
                if (source[at] ushr 24 != 255) throw Declined("Fill from edges needs opaque photo pixels.")
                if ((x + y) and 1 == 0) evens[even++] = at else odds[odd++] = at
                fun sampleBoundary(neighbor: Int) {
                    if (coverage[neighbor] > 0) return
                    val argb = source[neighbor]
                    if (argb ushr 24 != 255) throw Declined("Fill from edges needs an opaque border around the mark.")
                    for (channel in shifts.indices) sum[channel] += argb ushr shifts[channel] and 255
                    boundaryCount++
                }
                sampleBoundary(at - 1)
                sampleBoundary(at + 1)
                sampleBoundary(at - width)
                sampleBoundary(at + width)
            }
        }
        if (odd + even == 0) return null
        check(boundaryCount > 0)
        val result = source.copyOf()
        for (channel in shifts.indices) {
            val shift = shifts[channel]
            val initial = (sum[channel] shl FRACTION_BITS) / boundaryCount
            val values = IntArray(source.size) { index ->
                if (coverage[index] > 0) initial else ((source[index] ushr shift) and 255) shl FRACTION_BITS
            }
            relaxRepairHarmonicPlane(values, width, evens, even, odds, odd, MAX_SWEEPS, checkActive)
            for (i in result.indices) if (coverage[i] > 0) {
                val intensity = (values[i] + (1 shl (FRACTION_BITS - 1))) ushr FRACTION_BITS
                result[i] = (result[i] and (255 shl shift).inv()) or (intensity shl shift)
            }
        }
        checkActive()
        return result.takeUnless { it.contentEquals(source) }
    }

    fun plan(target: ProCloneTarget, selection: ProMaskStroke, strength: Int): ProCloneStroke {
        val stroke = ProCloneStroke(selection.points.first(), selection, strength)
        val region = stroke.donorRegionFor(target)
        if (region == null || !supported(region)) {
            throw Declined("This fill mark is too large. Try a smaller brush or a shorter mark.")
        }
        return stroke
    }

    fun capture(
        target: ProCloneTarget,
        contentRevision: Long,
        stroke: ProCloneStroke,
        checkActive: () -> Unit,
        read: (ProCloneRegion, IntArray) -> Unit
    ): ProCloneDonorPatch? {
        require(stroke.offsetX == 0.0 && stroke.offsetY == 0.0)
        return ProCloneDonorPatch.capture(target, contentRevision, stroke, checkActive) { region, pixels ->
            require(supported(region))
            read(region, pixels)
            val dx = 1.0 / target.size.width
            val dy = 1.0 / target.size.height
            val covered = IntArray(region.pixelCount)
            val grid = ProMaskRegion(region.width, region.height, dx * .5, dy * .5, dx, 0.0, 0.0, dy,
                columnOffset = region.left, rowOffset = region.top)
            ProMaskCoverage(listOf(stroke.destination)).sampler(target.size.width, target.size.height, checkActive)
                .apply(grid, covered, checkActive)
            val filled = apply(region.width, region.height, pixels, covered, checkActive)
                ?: throw Declined("The marked pixels already match their surroundings.")
            filled.copyInto(pixels)
        }
    }
}

/** Integer red-black relaxation. Signed values round once per local update. */
internal fun relaxRepairHarmonicPlane(
    values: IntArray, width: Int, evens: IntArray, evenCount: Int,
    odds: IntArray, oddCount: Int, maxSweeps: Int, checkActive: () -> Unit
) {
    fun sweep(indices: IntArray, count: Int): Int {
        var change = 0
        for (position in 0 until count) {
            val at = indices[position]
            val value = (values[at - 1] + values[at + 1] + values[at - width] + values[at + width] + 2) shr 2
            change = maxOf(change, abs(values[at] - value))
            values[at] = value
        }
        return change
    }
    for (pass in 0 until maxSweeps) {
        checkActive()
        val evenChange = sweep(evens, evenCount)
        val oddChange = sweep(odds, oddCount)
        if (maxOf(evenChange, oddChange) <= 1) break
    }
}
