package com.greenezone.gzphotoeditor.editor

import kotlin.math.cos
import kotlin.math.sin

internal const val MAX_STRAIGHTEN_DEGREES = 15f

/** Inverse rotation in pixel coordinates about the unchanged canvas center. */
internal class RegularStraightenMap(width: Int, height: Int, degrees: Float) {
    init {
        require(width > 0 && height > 0 && degrees in -MAX_STRAIGHTEN_DEGREES..MAX_STRAIGHTEN_DEGREES)
        require(degrees != 0f)
    }

    private val centerX = (width - 1) * .5
    private val centerY = (height - 1) * .5
    private val radians = Math.toRadians(degrees.toDouble())
    private val cosAngle = cos(radians)
    private val sinAngle = sin(radians)

    fun sourceX(x: Int, y: Int): Double = centerX + (x - centerX) * cosAngle + (y - centerY) * sinAngle

    fun sourceY(x: Int, y: Int): Double = centerY - (x - centerX) * sinAngle + (y - centerY) * cosAngle
}
