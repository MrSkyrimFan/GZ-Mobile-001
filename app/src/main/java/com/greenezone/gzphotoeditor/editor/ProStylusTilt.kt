package com.greenezone.gzphotoeditor.editor

import kotlin.math.PI
import kotlin.math.roundToInt

/** Native nib sample: 8-bit inclination and 8-bit unoriented major axis in a half turn. */
internal object ProStylusTilt {
    const val NEUTRAL = 0

    fun isValid(sample: Int): Boolean = sample == NEUTRAL || sample in 0x0100..0xffff

    fun fromAndroid(tiltRadians: Float, orientationRadians: Float): Int {
        if (tiltRadians !in 0f..(PI / 2).toFloat() ||
            orientationRadians !in -PI.toFloat()..PI.toFloat()) return NEUTRAL
        val amount = (tiltRadians.toDouble() * 510.0 / PI).roundToInt()
        if (amount == 0) return NEUTRAL
        // Android zero points up. Canvas zero points right and positive angles turn clockwise.
        val axis = ((orientationRadians.toDouble() / PI + .5) * 256.0).roundToInt() and 255
        return (amount shl 8) or axis
    }

    fun minorScale(left: Int, right: Int, fraction: Double): Float {
        val first = left ushr 8
        val second = right ushr 8
        return (1.0 - .55 * (first + (second - first) * fraction) / 255.0).toFloat()
    }

    fun angleDegrees(left: Int, right: Int, fraction: Double): Float {
        if (left == NEUTRAL) return (right and 255) * (180f / 256)
        if (right == NEUTRAL) return (left and 255) * (180f / 256)
        val start = left and 255
        val delta = (((right and 255) - start + 128) and 255) - 128
        return ((start + delta * fraction) * (180.0 / 256)).toFloat()
    }

    fun canonical(samples: List<Int>): List<Int> =
        if (samples.any { it != NEUTRAL }) samples else emptyList()
}
