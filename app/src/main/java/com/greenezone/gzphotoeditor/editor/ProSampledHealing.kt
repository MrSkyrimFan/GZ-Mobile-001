package com.greenezone.gzphotoeditor.editor

import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Frozen sampled healing. Transfer the donor's local high-frequency residual onto the
 * target's local low-frequency color before ordinary brush coverage composites it.
 */
internal object ProSampledHealing {
    private const val MAX_WINDOW_READ_PIXELS = 262_144
    private const val MAX_RADIUS = 12
    private val shifts = intArrayOf(16, 8, 0)

    class NeedsOpaquePhoto : IllegalArgumentException("Sampled heal needs opaque donor and target neighborhoods.")
    class FootprintTooLarge : IllegalArgumentException("This heal stroke needs too many nearby pixels.")

    fun capture(
        target: ProCloneTarget,
        revision: Long,
        stroke: ProCloneStroke,
        checkActive: () -> Unit = {},
        read: (ProCloneRegion, IntArray) -> Unit
    ): ProCloneDonorPatch? =
        capture(target, revision, stroke, checkActive, read, read)

    fun capture(
        target: ProCloneTarget,
        revision: Long,
        stroke: ProCloneStroke,
        checkActive: () -> Unit,
        readTarget: (ProCloneRegion, IntArray) -> Unit,
        readDonor: (ProCloneRegion, IntArray) -> Unit
    ): ProCloneDonorPatch? {
        val size = target.size
        require(size.pixelCount <= ProAuthoredClone.MAX_SOURCE_PIXELS)
        val radius = (stroke.destination.radius * minOf(size.width, size.height) * .75)
            .roundToInt().coerceIn(2, MAX_RADIUS)
        return ProCloneDonorPatch.capture(target, revision, stroke, checkActive) { donor, output ->
            if (donor.pixelCount > ProAuthoredClone.MAX_PATCH_PIXELS) throw FootprintTooLarge()
            val xOffset = stroke.offsetX * size.width
            val yOffset = stroke.offsetY * size.height
            val firstTargetX = floor((donor.left - xOffset).coerceIn(0.0, size.width - 1.0)).toInt()
            val firstTargetY = floor((donor.top - yOffset).coerceIn(0.0, size.height - 1.0)).toInt()
            val lastTargetX = floor((donor.left + donor.width - 1 - xOffset)
                .coerceIn(0.0, size.width - 1.0)).toInt()
            val lastTargetY = floor((donor.top + donor.height - 1 - yOffset)
                .coerceIn(0.0, size.height - 1.0)).toInt()
            val targetRead = ProCloneRegion(firstTargetX, firstTargetY,
                minOf(size.width - 1, lastTargetX + 1) - firstTargetX + 1,
                minOf(size.height - 1, lastTargetY + 1) - firstTargetY + 1)
            val donorPlane = SourcePlane(size, donor, radius, checkActive, readDonor)
            val targetPlane = SourcePlane(size, targetRead, radius, checkActive, readTarget)
            for (row in 0 until donor.height) {
                checkActive()
                val donorY = donor.top + row
                val targetY = (donorY - yOffset).coerceIn(0.0, size.height - 1.0)
                for (column in 0 until donor.width) {
                    val donorX = donor.left + column
                    val targetX = (donorX - xOffset).coerceIn(0.0, size.width - 1.0)
                    val donorArgb = donorPlane.pixel(donorX, donorY)
                    var healed = -0x1000000
                    for (channel in shifts.indices) {
                        val value = (donorArgb ushr shifts[channel]) and 255
                        val donorColor = donorPlane.mean(channel, donorX, donorY)
                        val targetColor = targetPlane.interpolatedMean(channel, targetX, targetY)
                        val checked = (targetColor + value - donorColor).roundToInt().coerceIn(0, 255)
                        healed = healed or (checked shl shifts[channel])
                    }
                    output[row * donor.width + column] = healed
                }
            }
        }
    }

    private class SourcePlane(
        private val size: ProPixelSize,
        centers: ProCloneRegion,
        private val radius: Int,
        checkActive: () -> Unit,
        read: (ProCloneRegion, IntArray) -> Unit
    ) {
        private val left = (centers.left - radius).coerceAtLeast(0)
        private val top = (centers.top - radius).coerceAtLeast(0)
        private val width = minOf(size.width, centers.left + centers.width + radius) - left
        private val height = minOf(size.height, centers.top + centers.height + radius) - top
        private val stride = width + 1
        private val pixels: IntArray
        private val sums: Array<IntArray>

        init {
            if (width.toLong() * height > MAX_WINDOW_READ_PIXELS) throw FootprintTooLarge()
            pixels = IntArray(width * height)
            sums = Array(shifts.size) { IntArray(stride * (height + 1)) }
            checkActive()
            read(ProCloneRegion(left, top, width, height), pixels)
            val rowSums = IntArray(shifts.size)
            for (y in 0 until height) {
                checkActive()
                rowSums.fill(0)
                for (x in 0 until width) {
                    val argb = pixels[y * width + x]
                    if (argb ushr 24 != 255) throw NeedsOpaquePhoto()
                    val index = (y + 1) * stride + x + 1
                    for (channel in shifts.indices) {
                        rowSums[channel] += (argb ushr shifts[channel]) and 255
                        sums[channel][index] = sums[channel][index - stride] + rowSums[channel]
                    }
                }
            }
        }

        fun pixel(column: Int, row: Int): Int = pixels[(row - top) * width + column - left]

        fun mean(channel: Int, x: Int, y: Int): Double {
            val minX = (x - radius).coerceAtLeast(0) - left
            val minY = (y - radius).coerceAtLeast(0) - top
            val maxX = minOf(size.width, x + radius + 1) - left
            val maxY = minOf(size.height, y + radius + 1) - top
            val plane = sums[channel]
            val total = plane[maxY * stride + maxX] - plane[minY * stride + maxX] -
                plane[maxY * stride + minX] + plane[minY * stride + minX]
            return total.toDouble() / ((maxX - minX) * (maxY - minY))
        }

        fun interpolatedMean(channel: Int, x: Double, y: Double): Double {
            val left = floor(x).toInt()
            val top = floor(y).toInt()
            val right = (left + 1).coerceAtMost(size.width - 1)
            val bottom = (top + 1).coerceAtMost(size.height - 1)
            val dx = x - left
            val dy = y - top
            val upper = mean(channel, left, top) * (1.0 - dx) + mean(channel, right, top) * dx
            val lower = mean(channel, left, bottom) * (1.0 - dx) + mean(channel, right, bottom) * dx
            return upper * (1.0 - dy) + lower * dy
        }
    }
}
