package com.greenezone.gzphotoeditor.editor

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** A circular baseline in text-layer coordinates. Positive sweep turns clockwise on screen. */
data class TextArc(
    val sweepDegrees: Float = DEFAULT_SWEEP,
    val baselineOffset: Float = 0f
) {
    init {
        require(sweepDegrees in -MAX_SWEEP..MAX_SWEEP && baselineOffset in -1f..1f &&
            sweepDegrees.toRawBits() != Int.MIN_VALUE && baselineOffset.toRawBits() != Int.MIN_VALUE)
    }

    internal fun wire(): String = "${sweepDegrees.toRawBits()},${baselineOffset.toRawBits()}"

    companion object {
        const val DEFAULT_SWEEP = 90f
        const val MAX_SWEEP = 140f

        internal fun read(wire: String): TextArc? {
            if (wire.length !in 3..23) return null
            val pair = wire.split(',')
            if (pair.size != 2) return null
            val sweep = pair[0].toIntOrNull() ?: return null
            val baseline = pair[1].toIntOrNull() ?: return null
            return try {
                TextArc(Float.fromBits(sweep), Float.fromBits(baseline)).takeIf { it.wire() == wire }
            } catch (_: IllegalArgumentException) { null }
        }
    }
}

/** Locates a glyph's baseline midpoint and tangent by true distance along the circular path. */
internal class RegularTextArcLayout(chord: Float, sweepDegrees: Float) {
    init {
        require(chord.isFinite() && chord > 0f && sweepDegrees in -TextArc.MAX_SWEEP..TextArc.MAX_SWEEP)
    }

    data class Pose(val x: Float, val y: Float, val degrees: Float)

    private val halfAngle = abs(sweepDegrees.toDouble()) * PI / 360.0
    private val sign = if (sweepDegrees < 0f) -1.0 else 1.0
    private val straight = halfAngle < 1e-6
    private val radius = if (straight) 0.0 else chord / (2.0 * sin(halfAngle))
    val length: Float = if (straight) chord else (2.0 * radius * halfAngle).toFloat()
    val rise: Float = if (straight) 0f else (sign * sag(halfAngle)).toFloat()

    private fun sag(angle: Double): Double {
        val sine = sin(angle / 2.0)
        return 2.0 * radius * sine * sine
    }

    /** Arc is centered along its chord. The signed rise has equal margin above and below zero. */
    fun pose(distanceFromMiddle: Float): Pose {
        require(distanceFromMiddle.isFinite())
        val distance = distanceFromMiddle.coerceIn(-length / 2f, length / 2f)
        if (straight) return Pose(distance, 0f, 0f)
        val angle = (distance / radius).coerceIn(-halfAngle, halfAngle)
        return Pose(
            (radius * sin(angle)).toFloat(),
            (sign * sag(angle) - rise / 2.0).toFloat(),
            (sign * angle * 180.0 / PI).toFloat()
        )
    }
}
