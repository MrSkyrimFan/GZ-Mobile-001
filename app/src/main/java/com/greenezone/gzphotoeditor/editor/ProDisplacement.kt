package com.greenezone.gzphotoeditor.editor

import kotlin.math.roundToInt

/** Source-owned horizontal displacement from the photo's luminance before the ordered stack. */
data class ProDisplacement(val placementId: String, val source: ProMaskSourceRef) {
    init { require(placementId.isNotBlank() && placementId.length <= 80 && ProInsetBevel.supportsSize(source.size)) }

    internal fun belongsTo(layer: ProLayer): Boolean =
        ProInsetBevel.supports(layer) && layer.nativePlacementId == placementId && layer.sourceSize == source.size

    internal companion object {
        const val MAX_PIXELS = 16

        fun sourceDistance(amount: Float): Int = (amount * MAX_PIXELS).roundToInt()
    }
}

internal fun fillProDisplacedRgb(
    tile: ProEffectTile, original: IntArray, previous: IntArray, result: IntArray,
    distance: Float, checkActive: () -> Unit
) {
    for (row in 0 until tile.height) {
        checkActive()
        val start = row * tile.width
        for (column in 0 until tile.width) {
            val i = start + column
            val destination = previous[i]
            val map = original[i]
            val luma = (2126 * (map ushr 16 and 255) + 7152 * (map ushr 8 and 255) + 722 * (map and 255)) / 10_000f
            val sample = (column + luma * distance / 255f).coerceAtMost((tile.width - 1).toFloat())
            val low = sample.toInt()
            val fraction = sample - low
            val first = previous[start + low].takeUnless { it ushr 24 == 0 } ?: destination
            if (fraction == 0f) {
                result[i] = first
                continue
            }
            val second = previous[start + low + 1].takeUnless { it ushr 24 == 0 } ?: destination
            fun channel(shift: Int): Int {
                val a = first ushr shift and 255
                val b = second ushr shift and 255
                return (a + (b - a) * fraction).roundToInt() shl shift
            }
            result[i] = channel(16) or channel(8) or channel(0)
        }
    }
}
