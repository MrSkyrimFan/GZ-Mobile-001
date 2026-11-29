package com.greenezone.gzphotoeditor.editor

import kotlin.math.roundToInt

/** The four snapped pixel edges of the chosen area on the verified original image. */
internal data class ProLiquifyRegion(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    init { require(left >= 0 && top >= 0 && right > left && bottom > top) }

    fun fits(size: ProPixelSize): Boolean {
        val minimum = (minOf(size.width, size.height) * .04).roundToInt().coerceAtLeast(2)
        return right <= size.width && bottom <= size.height && right - left >= minimum && bottom - top >= minimum
    }

    /**
     * Exclude nodes whose bilinear influence extends outside the authored area.
     * Inside that fence ease in over two cells so the boundary does not crease.
     */
    fun meshWeight(px: Double, py: Double, spacingX: Double, spacingY: Double): Double {
        val distance = minOf(
            (px - left) / spacingX, (right - px) / spacingX,
            (py - top) / spacingY, (bottom - py) / spacingY
        )
        if (distance <= 1.0 + 1e-8) return 0.0
        val fraction = ((distance - 1.0) / 2.0).coerceIn(0.0, 1.0)
        return fraction * fraction * (3.0 - 2.0 * fraction)
    }

    companion object {
        fun between(first: ProMaskPoint, last: ProMaskPoint, size: ProPixelSize): ProLiquifyRegion? {
            val left = (minOf(first.x, last.x) * size.width).roundToInt()
            val top = (minOf(first.y, last.y) * size.height).roundToInt()
            val right = (maxOf(first.x, last.x) * size.width).roundToInt()
            val bottom = (maxOf(first.y, last.y) * size.height).roundToInt()
            if (left >= right || top >= bottom) return null
            return ProLiquifyRegion(left, top, right, bottom).takeIf { it.fits(size) }
        }
    }
}
