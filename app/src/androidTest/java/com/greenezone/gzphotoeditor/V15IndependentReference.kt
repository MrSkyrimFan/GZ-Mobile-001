package com.greenezone.gzphotoeditor

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Sparse independent 30D reference for the generated v15 contract. The callback supplies
 * decoded 12-bit codes in storage order, before slice reconstruction or cropping.
 * There is no CR2, JPEG, app or Android dependency. Gains and optical profile are fixed.
 */
internal class V15IndependentReference(private val codeAt: (Int) -> Int) {
    data class Rgb16(val red: Int, val green: Int, val blue: Int) {
        init { require(red in 0..65535 && green in 0..65535 && blue in 0..65535) }

        fun separation(other: Rgb16): Int =
            maxOf(abs(red - other.red), abs(green - other.green), abs(blue - other.blue))
    }

    data class Site(val x: Int, val y: Int)
    data class Position(val x: Double, val y: Double)
    data class Prediction(val site: Site, val source: Position, val expected: Rgb16) {
        fun accepts(sample: Rgb16): Boolean = expected.separation(sample) <= 2
    }

    companion object {
        const val WIDTH = 3504
        const val HEIGHT = 2336
        const val STORED_WIDTH = 3596
        const val STORED_HEIGHT = 2360
        const val SAMPLES = STORED_WIDTH * STORED_HEIGHT
        private const val SLICE = 1798
        private const val BLACK = 127
        private const val WHITE = 3398
        const val PROFILE = """{"image_width":3504,"image_height":2336,"camera_matrix":{"rows":3,"cols":3,"dt":"d","data":[1600,0,1752,0,1600,1168,0,0,1]},"distortion_coefficients":{"rows":1,"cols":5,"dt":"d","data":[0.0078125,0,0,0,0]}}"""
        const val PROFILE_SHA256 = "2b620ac5dfed197f62436c0a28a40cb1879e232e3a89f0566e6d8b576a0a16a2"

        fun storageIndex(sensorX: Int, sensorY: Int): Int {
            require(sensorX in 0 until STORED_WIDTH && sensorY in 0 until STORED_HEIGHT)
            val line = sensorY + if (sensorX < SLICE) 0 else STORED_HEIGHT
            return line * SLICE + sensorX % SLICE
        }
    }

    /** Both sides of the seam, fixed point, and two independent quadrants. */
    fun predictions(): List<Prediction> = listOf(
        predict(1713, 256), predict(1714, 256), predict(1752, 1168),
        predict(3120, 1760), predict(280, 208)
    )

    fun predict(x: Int, y: Int): Prediction = evaluate(x, y, null)

    // Isolate counterfactuals from the public prediction entry point. They never set its tolerance.
    internal enum class Wrong {
        NO_LENS, REVERSED_RADIAL, HALF_PIXEL, NEAREST, ROW_18, SWAP_PHASE,
        ZERO_BLACK, FULL_SCALE_WHITE, NO_EXPOSURE, DOUBLE_EXPOSURE
    }

    internal fun contrary(site: Site, wrong: Wrong): Rgb16 = evaluate(site.x, site.y, wrong).expected

    private fun evaluate(x: Int, y: Int, wrong: Wrong?): Prediction {
        require(x in 0 until WIDTH && y in 0 until HEIGHT)
        // OpenCV center coordinates in pixels. Equal focal lengths remove both normalization steps.
        val offset = if (wrong == Wrong.HALF_PIXEL) .5 else 0.0
        val dx = x - 1752 + offset
        val dy = y - 1168 + offset
        val scale = (dx * dx + dy * dy) / (128.0 * 1600.0 * 1600.0)
        val distortion = when (wrong) {
            Wrong.NO_LENS -> 0.0
            Wrong.REVERSED_RADIAL -> -scale
            else -> scale
        }
        val p = Position(x + dx * distortion, y + dy * distortion)
        val left = floor(p.x).toInt()
        val top = floor(p.y).toInt()
        fun cell(u: Int, v: Int): Vector {
            // Outside opaque RGB is black. Never clamp an out-of-crop neighbor back to the edge.
            if (u !in 0 until WIDTH || v !in 0 until HEIGHT) return Vector(0.0, 0.0, 0.0)
            val sy = v + if (wrong == Wrong.ROW_18) 18 else 19
            return mosaic(u + 84, sy, wrong)
        }
        fun line(v: Int): Vector {
            val fraction = p.x - left
            return cell(left, v) * (1 - fraction) + cell(left + 1, v) * fraction
        }
        val camera = if (wrong == Wrong.NEAREST) cell(p.x.roundToInt(), p.y.roundToInt()) else {
            val fraction = p.y - top
            line(top) * (1 - fraction) + line(top + 1) * fraction
        }
        // The linear adaptation commutes with spatial mixing. No encoding or clipping of neighbors.
        val rgb = Color.linearSrgb(camera)
        val exposure = when (wrong) {
            Wrong.NO_EXPOSURE -> 1.0
            Wrong.DOUBLE_EXPOSURE -> 2.0
            else -> sqrt(2.0)
        }
        fun encode(value: Double): Int {
            require(value.isFinite())
            val linear = (value * exposure).coerceIn(0.0, 1.0)
            val srgb = if (linear <= .0031308) 12.92 * linear else 1.055 * linear.pow(1.0 / 2.4) - .055
            return (65535.0 * srgb).roundToInt()
        }
        return Prediction(Site(x, y), p, Rgb16(encode(rgb.x), encode(rgb.y), encode(rgb.z)))
    }

    /** Average the nearest sites of each CFA color by squared distance on the absolute sensor.
     * The crop begins on an odd sensor row. Its margin is usable for real demosaic neighbors.
     */
    private fun mosaic(x: Int, y: Int, wrong: Wrong?): Vector {
        val distance = IntArray(3) { 3 }
        val count = IntArray(3)
        val sum = IntArray(3)
        for (v in y - 1..y + 1) for (u in x - 1..x + 1) {
            val channel = (u and 1) + ((v + if (wrong == Wrong.SWAP_PHASE) 1 else 0) and 1)
            val squared = (u - x) * (u - x) + (v - y) * (v - y)
            if (squared > distance[channel]) continue
            if (squared < distance[channel]) {
                distance[channel] = squared
                count[channel] = 0
                sum[channel] = 0
            }
            val code = codeAt(storageIndex(u, v))
            require(code in 0..4095) { "Invalid generated 12-bit code" }
            sum[channel] += code
            count[channel]++
        }
        val black = if (wrong == Wrong.ZERO_BLACK) 0 else BLACK
        val white = if (wrong == Wrong.FULL_SCALE_WHITE) 4095 else WHITE
        fun normalized(c: Int): Double {
            check(count[c] in 1..4)
            return (sum[c].toDouble() / count[c] - black) / (white - black)
        }
        return Vector(normalized(0), normalized(1), normalized(2))
    }

    private data class Vector(val x: Double, val y: Double, val z: Double) {
        operator fun plus(v: Vector) = Vector(x + v.x, y + v.y, z + v.z)
        operator fun times(k: Double) = Vector(x * k, y * k, z * k)
        fun dot(v: Vector) = x * v.x + y * v.y + z * v.z
        fun cross(v: Vector) = Vector(y * v.z - z * v.y, z * v.x - x * v.z, x * v.y - y * v.x)
        fun scaled(v: Vector) = Vector(x * v.x, y * v.y, z * v.z)
        operator fun div(v: Vector) = Vector(x / v.x, y / v.y, z / v.z)
    }

    /** Three simultaneous equations solved using the reciprocal row basis. */
    private class Rows(val a: Vector, val b: Vector, val c: Vector) {
        fun project(v: Vector) = Vector(a.dot(v), b.dot(v), c.dot(v))
        fun solve(v: Vector): Vector {
            val determinant = a.dot(b.cross(c))
            require(abs(determinant) > 1e-12)
            return (b.cross(c) * v.x + c.cross(a) * v.y + a.cross(b) * v.z) * (1.0 / determinant)
        }
    }

    private object Color {
        // XYZ to sensor from the published 30D calibration. Recover the illuminant from the
        // two equal green gains. Input here is raw normalized RGB, before any balance gains.
        private val sensor = Rows(Vector(.6257, -.0303, -.1000), Vector(-.7880, 1.5621, .2396),
            Vector(-.1714, .1904, .7046))
        private val cone = Rows(Vector(.8951, .2664, -.1614), Vector(-.7502, 1.7135, .0367),
            Vector(.0389, -.0685, 1.0296))
        private val d65 = Vector(.3127 / .3290, 1.0, .3583 / .3290)
        private val white = sensor.solve(Vector(1024.0 / 2009, 1.0, 1024.0 / 1783))
        private val adaptation = cone.project(d65) / cone.project(white * (1.0 / white.y))

        // Construct sRGB from xy primaries and solve for its D65 weights, independently of
        // the application's XYZ-to-output coefficients.
        private val primaries = Rows(Vector(.64, .30, .15), Vector(.33, .60, .06), Vector(.03, .10, .79))
        private val strengths = primaries.solve(d65)
        fun linearSrgb(raw: Vector): Vector {
            val scene = sensor.solve(raw)
            val adapted = cone.solve(cone.project(scene).scaled(adaptation))
            return primaries.solve(adapted) / strengths
        }
    }
}
