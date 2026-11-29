package com.greenezone.gzphotoeditor.editor

/** Two sRGB endpoint colors and a clockwise direction measured from left to right. */
data class ProBackdropGradient(
    val startArgb: Int = 0xff1e624e.toInt(),
    val endArgb: Int = 0xff163450.toInt(),
    val angleDegrees: Int = 0
) {
    init { require(angleDegrees in 0..359) }

    /** Interpolate premultiplied color, returning straight ARGB for Android's bitmap input. */
    internal fun sample(position: Int, steps: Int): Int {
        require(steps in 1..4096 && position in 0..steps)
        val startWeight = (startArgb ushr 24) * (steps - position)
        val endWeight = (endArgb ushr 24) * position
        val alphaWeight = startWeight + endWeight
        val alpha = (alphaWeight + steps / 2) / steps
        if (alpha == 0) return 0
        fun channel(shift: Int): Int {
            val first = startArgb ushr shift and 255
            val last = endArgb ushr shift and 255
            return ((first * startWeight + last * endWeight + alphaWeight / 2) / alphaWeight) shl shift
        }
        return (alpha shl 24) or channel(16) or channel(8) or channel(0)
    }
}
