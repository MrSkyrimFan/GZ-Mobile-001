package com.greenezone.gzphotoeditor.editor

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot

internal data class DngStageThreePlan(
    val beforeWarp: List<DngLinearOpcode>,
    val warp: DngWarpRectilinear? = null,
    val afterWarp: List<DngLinearOpcode> = emptyList()
)

/** One square-pixel DNG WarpRectilinear set shared by all three active RGB planes. */
internal class DngWarpRectilinear private constructor(
    private val width: Int,
    private val height: Int,
    private val coefficients: DoubleArray,
    private val centerX: Double,
    private val centerY: Double,
    private val radius: Double
) {
    val identity = coefficients[0] == 1.0 && (1..5).all { coefficients[it] == 0.0 }

    fun sampler(pixels: FloatArray): Sampler = Sampler(pixels)

    inner class Sampler(private val pixels: FloatArray) {
        private val columns = IntArray(4)
        private val rows = IntArray(4)
        private var horizontal = weights[0]
        private var vertical = weights[0]

        fun position(x: Int, y: Int) {
            // The Adobe SDK maps integer sample positions relative to the half-open image bounds.
            val dx = (x - centerX) / radius
            val dy = (y - centerY) / radius
            val squared = minOf(1.0, dx * dx + dy * dy)
            val radial = coefficients[0] + squared *
                (coefficients[1] + squared * (coefficients[2] + squared * coefficients[3]))
            val tangentialX = 2 * coefficients[4] * dx * dy + coefficients[5] * (squared + 2 * dx * dx)
            val tangentialY = 2 * coefficients[5] * dx * dy + coefficients[4] * (squared + 2 * dy * dy)
            val sourceX = centerX + radius * (radial * dx + tangentialX)
            val sourceY = centerY + radius * (radial * dy + tangentialY)

            // Beyond this interpolation halo every tap repeats the same edge sample.
            val sx = sourceX.coerceIn(-2.0, width + 1.0)
            val sy = sourceY.coerceIn(-2.0, height + 1.0)
            val baseX = floor(sx).toInt()
            val baseY = floor(sy).toInt()
            horizontal = weights[((sx - baseX) * PHASES).toInt().coerceIn(0, PHASES - 1)]
            vertical = weights[((sy - baseY) * PHASES).toInt().coerceIn(0, PHASES - 1)]
            for (tap in 0..3) {
                columns[tap] = (baseX + tap - 1).coerceIn(0, width - 1) * 3
                rows[tap] = (baseY + tap - 1).coerceIn(0, height - 1) * width * 3
            }
        }

        fun sample(channel: Int): Double {
            var result = 0.0
            for (y in 0..3) {
                var line = 0.0
                for (x in 0..3) line += pixels[rows[y] + columns[x] + channel] * horizontal[x]
                result += line * vertical[y]
            }
            return result.coerceIn(0.0, 1.0)
        }
    }

    companion object {
        private const val PHASES = 32
        private val weights = Array(PHASES) { phase ->
            DoubleArray(4) { tap ->
                val x = abs(tap - 1.0 - phase.toDouble() / PHASES)
                when {
                    x < 1.0 -> 1.0 + x * x * (1.25 * x - 2.25)
                    x < 2.0 -> ((-.75 * x + 3.75) * x - 6.0) * x + 3.0
                    else -> 0.0
                }
            }
        }

        fun read(data: ByteBuffer, width: Int, height: Int): DngWarpRectilinear {
            if (data.remaining() < Int.SIZE_BYTES) throw DngSensor.Malformed("Truncated DNG rectilinear warp.")
            val count = data.int
            if (count < 1 || data.remaining().toLong() != 16L + 48L * count) {
                throw DngSensor.Malformed("Invalid DNG rectilinear warp size.")
            }
            if (count != 1) throw DngSensor.Unsupported("Use one shared DNG rectilinear warp coefficient set.")

            val k = DoubleArray(6) { data.double }
            val nx = data.double
            val ny = data.double
            if (k.any { !it.isFinite() } || nx !in 0.0..1.0 || ny !in 0.0..1.0) {
                throw DngSensor.Malformed("Invalid DNG rectilinear warp coefficients or center.")
            }
            val cx = nx * width
            val cy = ny * height
            val radius = hypot(maxOf(cx, width - cx), maxOf(cy, height - cy))
            val radial = k[0] + minOf(0.0, k[1]) + minOf(0.0, k[2]) + minOf(0.0, k[3])
            val slope = k[0] + 3 * minOf(0.0, k[1]) + 5 * minOf(0.0, k[2]) + 7 * minOf(0.0, k[3])
            val tangential = 6 * hypot(k[4], k[5])
            if (minOf(radial, slope) <= tangential || !(4 * radius * k.sumOf { abs(it) }).isFinite()) {
                throw DngSensor.Unsupported("This DNG rectilinear warp exceeds the supported invertible range.")
            }
            return DngWarpRectilinear(width, height, k, cx, cy, radius)
        }
    }
}
