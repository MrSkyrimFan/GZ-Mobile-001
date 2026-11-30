package com.greenezone.gzphotoeditor.editor

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** Stage 1 repair for isolated listed points with a full active-area neighborhood. */
internal class DngBadPixels private constructor(
    private val pattern: DngSensor.BayerPattern,
    private val width: Int,
    private val points: Set<Int>
) {
    fun estimate(sample: (Int, Int) -> Int, checkActive: () -> Unit): Map<Int, Int> =
        points.associateWith { point ->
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

    companion object {
        const val MAX_LIST_BYTES = 128 * 1024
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
            active: DngSensor.ActiveArea,
            checkActive: () -> Unit
        ): DngBadPixels {
            malformedUnless(data.size in 4..MAX_LIST_BYTES)
            val bytes = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
            if (bytes.int != 1) {
                throw DngSensor.Unsupported("Only one DNG Stage 1 isolated-pixel list is supported.")
            }
            malformedUnless(bytes.remaining() >= 16)
            val opcode = bytes.int
            val minimum = bytes.int
            val flags = bytes.int
            val length = bytes.int
            if (opcode != FIX_BAD_PIXELS_LIST || minimum != REQUIRED_VERSION ||
                version < minimum || flags !in 0..1) {
                throw DngSensor.Unsupported("This DNG Stage 1 opcode or its flags are unsupported.")
            }
            malformedUnless(length >= 12 && length == bytes.remaining())
            val phase = bytes.int
            val pointCount = bytes.int
            val rectangleCount = bytes.int
            malformedUnless(pointCount >= 0 && rectangleCount >= 0 &&
                12L + pointCount * 8L + rectangleCount * 16L == length.toLong())
            // CFAPattern starts at ActiveArea. The Stage 1 opcode counts from the stored image origin.
            val rawPhase = pattern.ordinal xor ((active.top and 1) shl 1) xor (active.left and 1)
            if (phase != rawPhase || rectangleCount != 0 || pointCount == 0) {
                throw DngSensor.Unsupported("DNG Stage 1 repair needs an isolated Bayer point list with the matching phase.")
            }
            val points = mutableSetOf<Int>()
            repeat(pointCount) {
                checkActive()
                val y = bytes.int
                val x = bytes.int
                if (x !in active.left + RADIUS until active.right - RADIUS ||
                    y !in active.top + RADIUS until active.bottom - RADIUS) {
                    throw DngSensor.Unsupported("A listed bad pixel has no complete active sensor neighborhood.")
                }
                malformedUnless(points.add(y * width + x))
            }
            for (point in points) {
                checkActive()
                for (dy in -RADIUS..RADIUS) for (dx in -RADIUS..RADIUS) {
                    if ((dx != 0 || dy != 0) && point + dy * width + dx in points) {
                        throw DngSensor.Unsupported("Clustered DNG bad pixels are unsupported.")
                    }
                }
            }
            return DngBadPixels(DngSensor.BayerPattern.entries[rawPhase], width, points)
        }

        private fun malformedUnless(valid: Boolean) {
            if (!valid) throw DngSensor.Malformed("The DNG Stage 1 bad-pixel list is malformed.")
        }
    }
}
