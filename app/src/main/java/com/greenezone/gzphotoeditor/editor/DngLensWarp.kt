package com.greenezone.gzphotoeditor.editor

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sqrt

internal data class DngStageThreePlan(
    val beforeWarp: List<DngLinearOpcode>,
    val warp: DngLensWarp? = null,
    val afterWarp: List<DngLinearOpcode> = emptyList()
)

/** A bounded DNG lens warp on the full active, square-pixel RGB image. */
internal class DngLensWarp private constructor(
    private val width: Int,
    private val height: Int,
    private val model: Model,
    private val coefficients: Array<DoubleArray>,
    private val centerX: Double,
    private val centerY: Double,
    private val radius: Double
) {
    enum class Model(val coefficientCount: Int) { RECTILINEAR(6), FISHEYE(4) }

    private val radialIdentity = BooleanArray(coefficients.size) { plane ->
        val k = coefficients[plane]
        model == Model.RECTILINEAR && k[0] == 1.0 && (1..3).all { k[it] == 0.0 }
    }
    private val unwarped = BooleanArray(coefficients.size) { plane ->
        radialIdentity[plane] && coefficients[plane][4] == 0.0 && coefficients[plane][5] == 0.0
    }
    val identity = unwarped.all { it }

    fun sampler(pixels: FloatArray): Sampler = Sampler(pixels)

    inner class Sampler(private val pixels: FloatArray) {
        private val columns = IntArray(4)
        private val rows = IntArray(4)
        private var horizontal = weights[0]
        private var vertical = weights[0]
        private var column = 0
        private var row = 0
        private var diffX = 0.0
        private var diffY = 0.0
        private var dx = 0.0
        private var dy = 0.0
        private var squared = 0.0

        fun position(x: Int, y: Int) {
            // The Adobe SDK maps integer sample positions relative to the half-open image bounds.
            column = x
            row = y
            diffX = x - centerX
            diffY = y - centerY
            dx = diffX / radius
            dy = diffY / radius
            squared = minOf(1.0, dx * dx + dy * dy)
            if (coefficients.size == 1) positionPlane(0)
        }

        private fun positionPlane(plane: Int) {
            val k = coefficients[plane]
            val radial = when (model) {
                Model.RECTILINEAR -> radialPolynomial(k, squared)
                Model.FISHEYE -> if (squared < 1e-12) 1.0 else {
                    val distance = sqrt(squared)
                    val angle = atan(distance)
                    angle * radialPolynomial(k, angle * angle) / distance
                }
            }
            var offsetX = diffX * radial
            var offsetY = diffY * radial
            if (model == Model.RECTILINEAR && (k[4] != 0.0 || k[5] != 0.0)) {
                val tangentX = 2 * k[4] * dx * dy + k[5] * (squared + 2 * dx * dx)
                val tangentY = 2 * k[5] * dx * dy + k[4] * (squared + 2 * dy * dy)
                if (radialIdentity[plane]) {
                    offsetX = diffX + radius * tangentX
                    offsetY = diffY + radius * tangentY
                } else {
                    offsetX = radius * (radial * dx + tangentX)
                    offsetY = radius * (radial * dy + tangentY)
                }
            }
            val sourceX = centerX + offsetX
            val sourceY = centerY + offsetY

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
            if (coefficients.size == 3) {
                // An identity plane must choose the exact integer sample, even when another
                // plane needs interpolation and a normalize/rescale round trip would lose an ulp.
                if (unwarped[channel]) {
                    return pixels[(row * width + column) * 3 + channel].toDouble().coerceIn(0.0, 1.0)
                }
                positionPlane(channel)
            }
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

        private fun radialPolynomial(k: DoubleArray, squared: Double): Double =
            k[0] + squared * (k[1] + squared * (k[2] + squared * k[3]))

        fun read(data: ByteBuffer, width: Int, height: Int, model: Model): DngLensWarp {
            if (data.remaining() < Int.SIZE_BYTES) throw DngSensor.Malformed("Truncated DNG lens warp.")
            val count = data.int
            val coefficientBytes = Double.SIZE_BYTES * model.coefficientCount
            if (count < 1 || data.remaining().toLong() != 16L + coefficientBytes.toLong() * count) {
                throw DngSensor.Malformed("Invalid DNG lens warp size.")
            }
            if (count != 1 && count != 3) {
                throw DngSensor.Unsupported("DNG lens warp needs one shared set or one set per RGB plane.")
            }

            val coefficients = Array(count) { DoubleArray(model.coefficientCount) { data.double } }
            val nx = data.double
            val ny = data.double
            if (coefficients.any { k -> k.any { !it.isFinite() } } || nx !in 0.0..1.0 || ny !in 0.0..1.0) {
                throw DngSensor.Malformed("Invalid DNG lens warp coefficients or center.")
            }
            val cx = nx * width
            val cy = ny * height
            val radius = hypot(maxOf(cx, width - cx), maxOf(cy, height - cy))
            val maxAngle = atan(1.0)
            val maxSquared = if (model == Model.RECTILINEAR) 1.0 else maxAngle * maxAngle
            for (k in coefficients) {
                // Lower bounds on radial scale and derivative across the normalized image.
                val first = minOf(0.0, k[1] * maxSquared)
                val second = minOf(0.0, k[2] * maxSquared * maxSquared)
                val third = minOf(0.0, k[3] * maxSquared * maxSquared * maxSquared)
                val radial = k[0] + first + second + third
                val slope = k[0] + 3 * first + 5 * second + 7 * third
                val tangential = if (model == Model.RECTILINEAR) 6 * hypot(k[4], k[5]) else 0.0
                if (minOf(radial, slope) <= tangential || !(4 * radius * k.sumOf { abs(it) }).isFinite()) {
                    throw DngSensor.Unsupported("This DNG lens warp exceeds the supported invertible range.")
                }
            }
            return DngLensWarp(width, height, model, coefficients, cx, cy, radius)
        }
    }
}
