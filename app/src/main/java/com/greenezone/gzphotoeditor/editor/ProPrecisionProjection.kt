package com.greenezone.gzphotoeditor.editor

import java.util.Collections
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Coordinates have the unit declared by the owning map, such as local fractions or artboard pixels. */
data class ProGeometryPoint(val x: Double, val y: Double)

data class ProGeometryBounds(val left: Double, val top: Double, val right: Double, val bottom: Double)

/**
 * Stable 3×3 homogeneous coordinates. Rows evaluate x numerator, y numerator and then
 * the denominator. Maps can be composed with the existing crop and viewport transforms.
 */
class ProProjectiveMap private constructor(private val values: DoubleArray) {
    fun map(point: ProGeometryPoint): ProGeometryPoint? {
        val x = point.x
        val y = point.y
        if (!bounded(x) || !bounded(y)) return null
        val wx = values[6] * x
        val wy = values[7] * y
        val w = wx + wy + values[8]
        val wScale = abs(wx) + abs(wy) + abs(values[8])
        if (wScale == 0.0 || abs(w) <= RELATIVE_ZERO * wScale) return null
        val newX = (values[0] * x + values[1] * y + values[2]) / w
        val newY = (values[3] * x + values[4] * y + values[5]) / w
        return if (bounded(newX) && bounded(newY)) ProGeometryPoint(newX, newY) else null
    }

    /** Apply [inner] to the input first, then apply this map to the result. */
    fun after(inner: ProProjectiveMap): ProProjectiveMap? {
        val result = DoubleArray(9)
        for (row in 0..2) {
            for (column in 0..2) {
                result[row * 3 + column] = values[row * 3] * inner.values[column] +
                    values[row * 3 + 1] * inner.values[3 + column] +
                    values[row * 3 + 2] * inner.values[6 + column]
            }
        }
        return build(result)?.takeIf { it.inverse() != null }
    }

    fun inverse(): ProProjectiveMap? {
        val a = values[0]
        val b = values[1]
        val c = values[2]
        val d = values[3]
        val e = values[4]
        val f = values[5]
        val g = values[6]
        val h = values[7]
        val i = values[8]
        val c00 = e * i - f * h
        val c01 = f * g - d * i
        val c02 = d * h - e * g
        val determinant = a * c00 + b * c01 + c * c02
        val scale = abs(a * c00) + abs(b * c01) + abs(c * c02)
        if (scale == 0.0 || abs(determinant) <= RELATIVE_ZERO * scale) return null
        return build(doubleArrayOf(
            c00 / determinant, (c * h - b * i) / determinant, (b * f - c * e) / determinant,
            c01 / determinant, (a * i - c * g) / determinant, (c * d - a * f) / determinant,
            c02 / determinant, (b * g - a * h) / determinant, (a * e - b * d) / determinant
        ))
    }

    /** Independent row-major values for a platform raster/guide adapter. */
    fun matrixValues(): DoubleArray = values.copyOf()

    override fun equals(other: Any?): Boolean = other is ProProjectiveMap && values.contentEquals(other.values)
    override fun hashCode(): Int = values.contentHashCode()

    companion object {
        private const val RELATIVE_ZERO = 1e-12
        private const val MAX_MAGNITUDE = 1e12

        fun affine(
            xFromX: Double, xFromY: Double, xOffset: Double,
            yFromX: Double, yFromY: Double, yOffset: Double
        ): ProProjectiveMap? =
            build(doubleArrayOf(xFromX, xFromY, xOffset, yFromX, yFromY, yOffset, 0.0, 0.0, 1.0))
                ?.takeIf { it.inverse() != null }

        internal fun projective(values: DoubleArray): ProProjectiveMap? =
            build(values.copyOf())?.takeIf { it.inverse() != null }

        private fun build(values: DoubleArray): ProProjectiveMap? {
            if (values.size != 9 || values.any { !bounded(it) }) return null
            for (index in values.indices) {
                if (values[index] == 0.0) values[index] = 0.0
            }
            return ProProjectiveMap(values)
        }

        private fun bounded(value: Double): Boolean = value in -MAX_MAGNITUDE..MAX_MAGNITUDE
    }
}

/**
 * Relative axis factors, simultaneous shear slopes, a pivot in the post-crop local frame
 * and projective slopes per local axis fraction. All coefficients can be saved independently.
 */
data class ProPrecisionTransform(
    val scaleX: Double = 1.0,
    val scaleY: Double = 1.0,
    val skewX: Double = 0.0,
    val skewY: Double = 0.0,
    val pivotX: Double = .5,
    val pivotY: Double = .5,
    val perspectiveX: Double = 0.0,
    val perspectiveY: Double = 0.0
)

/**
 * The ordinary fitted image/shape size in native artboard pixels, including the existing
 * uniform scale. For the legacy center pivot, use the existing artboard center position.
 * An advanced pivot explicitly uses the supplied artboard anchor and stays there as the
 * other transform parameters change.
 */
data class ProPrecisionFrame(
    val pivotOnArtboard: ProGeometryPoint,
    val widthPx: Double,
    val heightPx: Double,
    val rotationDegrees: Double = 0.0
)

/** One map drives guides, raster projection and the inverse test of the local rectangle. */
class ProPrecisionProjection private constructor(
    val localToArtboard: ProProjectiveMap,
    val artboardToLocal: ProProjectiveMap,
    corners: List<ProGeometryPoint>,
    val bounds: ProGeometryBounds
) {
    /** Local corners, clockwise from (0, 0), before any artboard clipping. */
    val corners: List<ProGeometryPoint> = Collections.unmodifiableList(ArrayList(corners))

    /** Returns exact local coordinates of an interior hit, including the rectangle edges. */
    fun hit(artboardPoint: ProGeometryPoint): ProGeometryPoint? {
        val local = artboardToLocal.map(artboardPoint) ?: return null
        if (local.x !in -HIT_TOLERANCE..(1.0 + HIT_TOLERANCE) ||
            local.y !in -HIT_TOLERANCE..(1.0 + HIT_TOLERANCE)) return null
        return ProGeometryPoint(local.x.coerceIn(0.0, 1.0), local.y.coerceIn(0.0, 1.0))
    }

    companion object {
        const val MIN_AXIS_FACTOR = .25
        const val MAX_AXIS_FACTOR = 4.0
        const val MAX_SKEW_SLOPE = 2.0
        const val MAX_PROJECTIVE_SLOPE = 1.0
        private const val MIN_SHEAR_DETERMINANT = .05
        private const val MIN_DENOMINATOR = .25
        private const val MIN_EXTENT = .001
        private const val MAX_EXTENT = 24_000_000.0
        private const val MAX_ANCHOR = 100_000_000.0
        private const val HIT_TOLERANCE = 1e-8
        private val unitCorners = listOf(
            ProGeometryPoint(0.0, 0.0), ProGeometryPoint(1.0, 0.0),
            ProGeometryPoint(1.0, 1.0), ProGeometryPoint(0.0, 1.0)
        )

        /**
         * Maps local [0,1]² through independent scales, simultaneous skew, rotation and
         * then homogeneous divide. The pivot's divisor is one. Rejects a folded or
         * numerically unstable pose instead of producing a partially useful transform.
         * Cancellation propagates before publishing a projection.
         */
        fun create(
            frame: ProPrecisionFrame,
            transform: ProPrecisionTransform = ProPrecisionTransform(),
            checkActive: () -> Unit = {}
        ): ProPrecisionProjection? {
            checkActive()
            val anchor = frame.pivotOnArtboard
            if (anchor.x !in -MAX_ANCHOR..MAX_ANCHOR || anchor.y !in -MAX_ANCHOR..MAX_ANCHOR ||
                frame.widthPx !in MIN_EXTENT..MAX_EXTENT || frame.heightPx !in MIN_EXTENT..MAX_EXTENT ||
                frame.rotationDegrees !in -180.0..180.0) return null
            if (transform.scaleX !in MIN_AXIS_FACTOR..MAX_AXIS_FACTOR ||
                transform.scaleY !in MIN_AXIS_FACTOR..MAX_AXIS_FACTOR ||
                transform.skewX !in -MAX_SKEW_SLOPE..MAX_SKEW_SLOPE ||
                transform.skewY !in -MAX_SKEW_SLOPE..MAX_SKEW_SLOPE ||
                transform.pivotX !in 0.0..1.0 || transform.pivotY !in 0.0..1.0 ||
                transform.perspectiveX !in -MAX_PROJECTIVE_SLOPE..MAX_PROJECTIVE_SLOPE ||
                transform.perspectiveY !in -MAX_PROJECTIVE_SLOPE..MAX_PROJECTIVE_SLOPE) return null
            if (1.0 - transform.skewX * transform.skewY < MIN_SHEAR_DETERMINANT) return null

            val px = transform.pivotX
            val py = transform.pivotY
            val gx = transform.perspectiveX
            val gy = transform.perspectiveY
            val w0 = 1.0 - gx * px - gy * py
            val minW = minOf(w0, w0 + gx, w0 + gx + gy, w0 + gy)
            if (minW < MIN_DENOMINATOR) return null

            val angle = Math.toRadians(frame.rotationDegrees)
            val c = cos(angle)
            val s = sin(angle)
            val width = frame.widthPx * transform.scaleX
            val height = frame.heightPx * transform.scaleY
            val xx = (c - s * transform.skewY) * width
            val xy = (c * transform.skewX - s) * height
            val yx = (s + c * transform.skewY) * width
            val yy = (s * transform.skewX + c) * height
            val forward = ProProjectiveMap.projective(doubleArrayOf(
                xx + anchor.x * gx, xy + anchor.x * gy, anchor.x * w0 - xx * px - xy * py,
                yx + anchor.y * gx, yy + anchor.y * gy, anchor.y * w0 - yx * px - yy * py,
                gx, gy, w0
            )) ?: return null
            val inverse = forward.inverse() ?: return null
            val projected = ArrayList<ProGeometryPoint>(4)
            for (local in unitCorners) {
                checkActive()
                val point = forward.map(local) ?: return null
                val reversed = inverse.map(point) ?: return null
                if (abs(reversed.x - local.x) > HIT_TOLERANCE || abs(reversed.y - local.y) > HIT_TOLERANCE) {
                    return null
                }
                projected.add(point)
            }
            // The denominator stays positive on this rectangle. Each projected edge is
            // a finite line segment, so coordinate extrema occur at the mapped corners.
            val bounds = ProGeometryBounds(
                projected.minOf { it.x }, projected.minOf { it.y },
                projected.maxOf { it.x }, projected.maxOf { it.y }
            )
            if (bounds.left >= bounds.right || bounds.top >= bounds.bottom) return null
            checkActive()
            return ProPrecisionProjection(forward, inverse, projected, bounds)
        }
    }
}
