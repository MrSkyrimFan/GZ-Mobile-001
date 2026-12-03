package com.greenezone.gzphotoeditor.editor

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** Stage 1 repair for Bayer defects in the active sensor area. */
internal class DngBadPixels private constructor(
    private val pattern: DngSensor.BayerPattern,
    private val width: Int,
    private val selection: Selection
) {
    private sealed interface Selection {
        data class Listed(val points: Set<Int>) : Selection
        data class Rectangular(val defects: Set<Int>, val active: DngSensor.ActiveArea) : Selection
        data class Marked(val code: Int, val active: DngSensor.ActiveArea) : Selection
    }

    fun estimate(sample: (Int, Int) -> Int, checkActive: () -> Unit): Map<Int, Int> {
        val points = when (val selected = selection) {
            is Selection.Listed -> selected.points
            is Selection.Rectangular -> return estimateRectangular(selected, sample, checkActive)
            is Selection.Marked -> findMarkedPixels(selected, sample, checkActive)
        }
        return points.associateWith { point ->
            checkActive()
            val x = point % width
            val y = point / width
            val window = IntArray(25) { index -> sample(x + index % 5 - 2, y + index / 5 - 2) }
            val green = pattern.channelAt(x, y) == 1
            val gradients = if (green) greenGradients else chromaGradients
            val pairs = if (green) greenPairs else chromaPairs
            val costs = gradients.map { direction ->
                (direction.indices step 2).sumOf { i ->
                    abs(window[direction[i]] - window[direction[i + 1]])
                }
            }
            val limit = costs.min() * 3 / 2
            var total = 0
            var count = 0
            for (i in costs.indices) {
                if (costs[i] <= limit) {
                    total += window[pairs[i * 2]] + window[pairs[i * 2 + 1]]
                    count += 2
                }
            }
            (total + count / 2) / count
        }
    }

    private data class BracketEstimate(val numerator: Long, val denominator: Long) {
        fun rounded(other: BracketEstimate? = null): Int {
            if (other == null) return ((numerator + denominator / 2) / denominator).toInt()
            // Sixteen-bit codes and at most 700 same-phase intervals per sensor axis keep this sum in Long.
            val divisor = 2L * denominator * other.denominator
            val total = numerator * other.denominator + other.numerator * denominator
            return ((total + divisor / 2) / divisor).toInt()
        }
    }

    private fun estimateRectangular(
        selection: Selection.Rectangular, sample: (Int, Int) -> Int, checkActive: () -> Unit
    ): Map<Int, Int> {
        val horizontal = bracketedEstimates(selection, dx = 2, dy = 0, sample, checkActive)
        val vertical = bracketedEstimates(selection, dx = 0, dy = 2, sample, checkActive)
        return selection.defects.associateWith { point ->
            checkActive()
            val alongRow = horizontal[point]
            val alongColumn = vertical[point]
            when {
                alongRow != null -> alongRow.rounded(alongColumn)
                alongColumn != null -> alongColumn.rounded()
                else -> throw DngSensor.Unsupported("A DNG Stage 1 rectangle has no complete same-phase sensor neighborhood.")
            }
        }
    }

    private fun bracketedEstimates(
        selection: Selection.Rectangular, dx: Int, dy: Int,
        sample: (Int, Int) -> Int, checkActive: () -> Unit
    ): Map<Int, BracketEstimate> {
        val active = selection.active
        val defects = selection.defects
        val stride = dy * width + dx
        fun inActive(x: Int, y: Int) = x in active.left until active.right && y in active.top until active.bottom

        val estimates = HashMap<Int, BracketEstimate>()
        for (point in defects) {
            checkActive()
            val x = point % width
            val y = point / width
            if (!inActive(x - dx, y - dy) || point - stride in defects) continue

            // Walk each run once on a single Bayer phase. Both donors are original samples.
            var endX = x + dx
            var endY = y + dy
            var endPoint = point + stride
            var spacing = 2
            while (inActive(endX, endY) && endPoint in defects) {
                checkActive()
                endX += dx
                endY += dy
                endPoint += stride
                spacing++
            }
            if (!inActive(endX, endY)) continue

            val before = sample(x - dx, y - dy).toLong()
            val after = sample(endX, endY).toLong()
            val denominator = spacing.toLong()
            for (offset in 0 until spacing - 1) {
                checkActive()
                val distance = offset + 1
                val numerator = before * (spacing - distance) + after * distance
                estimates[point + offset * stride] = BracketEstimate(numerator, denominator)
            }
        }
        return estimates
    }

    private fun findMarkedPixels(
        marker: Selection.Marked, sample: (Int, Int) -> Int, checkActive: () -> Unit
    ): Set<Int> {
        val active = marker.active
        val points = mutableSetOf<Int>()
        for (y in active.top until active.bottom) {
            checkActive()
            for (x in active.left until active.right) {
                if (x and 1023 == 0) checkActive()
                if (sample(x, y) != marker.code) continue
                requireNeighborhood(x, y, active, "A marked bad pixel has no complete active sensor neighborhood.")
                if (points.size == MAX_REPAIRED_PIXELS) {
                    throw DngSensor.Unsupported("Too many DNG Stage 1 constant-marked pixels.")
                }
                points.add(y * width + x)
            }
        }
        requireIsolated(points, width, checkActive)
        return points
    }

    companion object {
        const val MAX_LIST_BYTES = 128 * 1024
        // A point list already bounds the number of repair sites. Rectangle expansion shares that budget.
        private const val MAX_REPAIRED_PIXELS = (MAX_LIST_BYTES - 32) / 8
        private const val FIX_BAD_PIXELS_CONSTANT = 4
        private const val FIX_BAD_PIXELS_LIST = 5
        private const val REQUIRED_VERSION = 0x01030000
        private const val RADIUS = 2

        // Directional estimates and local differences, indexed in the row-major 5 by 5 window.
        // Order is vertical, descending diagonal, horizontal, ascending diagonal.
        private val greenPairs = intArrayOf(2, 22, 6, 18, 10, 14, 8, 16)
        private val chromaPairs = intArrayOf(2, 22, 0, 24, 10, 14, 4, 20)
        private val greenGradients = listOf(
            intArrayOf(2, 22, 6, 16, 8, 18, 1, 11, 3, 13, 11, 21, 13, 23),
            intArrayOf(6, 18, 2, 14, 10, 22, 1, 13, 5, 17, 7, 19, 11, 23),
            intArrayOf(10, 14, 6, 8, 16, 18, 5, 7, 15, 17, 7, 9, 17, 19),
            intArrayOf(8, 16, 2, 10, 14, 22, 3, 11, 9, 17, 7, 15, 13, 21)
        )
        private val chromaGradients = listOf(
            intArrayOf(2, 22, 7, 17, 1, 11, 11, 21, 3, 13, 13, 23, 6, 16, 8, 18),
            intArrayOf(0, 24, 6, 18, 1, 13, 5, 17, 7, 19, 11, 23, 2, 14, 10, 22),
            intArrayOf(10, 14, 11, 13, 5, 7, 7, 9, 15, 17, 17, 19, 6, 8, 16, 18),
            intArrayOf(4, 20, 8, 16, 3, 11, 9, 17, 7, 15, 13, 21, 2, 10, 14, 22)
        )

        fun read(
            data: ByteArray,
            version: Int,
            pattern: DngSensor.BayerPattern,
            width: Int,
            bitsPerSample: Int,
            active: DngSensor.ActiveArea,
            checkActive: () -> Unit
        ): DngBadPixels {
            malformedUnless(data.size in 4..MAX_LIST_BYTES)
            val bytes = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
            if (bytes.int != 1) {
                throw DngSensor.Unsupported("Only one DNG Stage 1 bad-pixel opcode is supported.")
            }
            malformedUnless(bytes.remaining() >= 16)
            val opcode = bytes.int
            val minimum = bytes.int
            val flags = bytes.int
            val length = bytes.int
            if ((opcode != FIX_BAD_PIXELS_LIST && opcode != FIX_BAD_PIXELS_CONSTANT) ||
                minimum != REQUIRED_VERSION || version < minimum || flags !in 0..1) {
                throw DngSensor.Unsupported("This DNG Stage 1 opcode or its flags are unsupported.")
            }
            malformedUnless(length == bytes.remaining())
            // CFAPattern starts at ActiveArea. The Stage 1 opcode counts from the stored image origin.
            val rawPhase = pattern.ordinal xor ((active.top and 1) shl 1) xor (active.left and 1)
            val storedPattern = DngSensor.BayerPattern.entries[rawPhase]
            if (opcode == FIX_BAD_PIXELS_CONSTANT) {
                malformedUnless(length == 8)
                val code = Integer.toUnsignedLong(bytes.int)
                val phase = bytes.int
                if (code >= (1L shl bitsPerSample)) {
                    throw DngSensor.Unsupported("The DNG bad-pixel marker is outside the stored sample range.")
                }
                if (phase != rawPhase) {
                    throw DngSensor.Unsupported("The DNG constant bad-pixel phase does not match the stored Bayer mosaic.")
                }
                return DngBadPixels(storedPattern, width, Selection.Marked(code.toInt(), active))
            }
            malformedUnless(length >= 12)
            val phase = bytes.int
            val pointCount = bytes.int
            val rectangleCount = bytes.int
            malformedUnless(pointCount >= 0 && rectangleCount >= 0 &&
                12L + pointCount * 8L + rectangleCount * 16L == length.toLong())
            if (phase != rawPhase || (rectangleCount == 0 && pointCount == 0)) {
                throw DngSensor.Unsupported("DNG Stage 1 repair needs a Bayer defect list with the matching phase.")
            }
            val points = mutableSetOf<Int>()
            repeat(pointCount) {
                checkActive()
                val y = bytes.int
                val x = bytes.int
                if (rectangleCount == 0) {
                    requireNeighborhood(x, y, active, "A listed bad pixel has no complete active sensor neighborhood.")
                } else if (x !in active.left until active.right || y !in active.top until active.bottom) {
                    throw DngSensor.Unsupported("A listed bad pixel is outside the active sensor area.")
                }
                malformedUnless(points.add(y * width + x))
            }
            if (rectangleCount == 0) {
                requireIsolated(points, width, checkActive)
                return DngBadPixels(storedPattern, width, Selection.Listed(points))
            }

            var declaredPixels = pointCount.toLong()
            repeat(rectangleCount) {
                checkActive()
                val top = bytes.int
                val left = bytes.int
                val bottom = bytes.int
                val right = bytes.int
                malformedUnless(top >= 0 && left >= 0 && bottom > top && right > left)
                if (top < active.top || left < active.left || bottom > active.bottom || right > active.right) {
                    throw DngSensor.Unsupported("A DNG Stage 1 rectangle is outside the active sensor area.")
                }
                declaredPixels += (bottom - top).toLong() * (right - left)
                if (declaredPixels > MAX_REPAIRED_PIXELS) {
                    throw DngSensor.Unsupported("Too many DNG Stage 1 rectangular defect pixels.")
                }
                // Bound the expansion even when declarations overlap, then repair the union.
                for (y in top until bottom) {
                    checkActive()
                    for (x in left until right) points.add(y * width + x)
                }
            }
            return DngBadPixels(storedPattern, width, Selection.Rectangular(points, active))
        }

        private fun requireNeighborhood(x: Int, y: Int, active: DngSensor.ActiveArea, message: String) {
            if (x !in active.left + RADIUS until active.right - RADIUS ||
                y !in active.top + RADIUS until active.bottom - RADIUS) {
                throw DngSensor.Unsupported(message)
            }
        }

        private fun requireIsolated(points: Set<Int>, width: Int, checkActive: () -> Unit) {
            for (point in points) {
                checkActive()
                for (dy in -RADIUS..RADIUS) for (dx in -RADIUS..RADIUS) {
                    if ((dx != 0 || dy != 0) && point + dy * width + dx in points) {
                        throw DngSensor.Unsupported("Clustered DNG bad pixels are unsupported.")
                    }
                }
            }
        }

        private fun malformedUnless(valid: Boolean) {
            if (!valid) throw DngSensor.Malformed("The DNG Stage 1 bad-pixel list is malformed.")
        }
    }
}
