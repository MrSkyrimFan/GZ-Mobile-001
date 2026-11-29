package com.greenezone.gzphotoeditor.ui

import kotlin.math.abs

internal data class ProGuideMatch(val x: Float? = null, val y: Float? = null)

/** The artboard's thirds and center in the same normalized frame as layer positions. */
internal object ProArtboardGuides {
    val positions = listOf(1f / 3f, .5f, 2f / 3f)

    fun snapAxis(
        proposed: Float, start: Float, framePixels: Float, previous: Float?,
        acquirePixels: Float, releasePixels: Float
    ): Float? {
        if (previous != null && abs(proposed - previous) * framePixels <= releasePixels) return previous
        // A resting axis must not move just because the layer is near one of its guides.
        if (abs(proposed - start) * framePixels < acquirePixels / 4f) return null
        val nearest = positions.minBy { abs(proposed - it) }
        return nearest.takeIf { abs(proposed - it) * framePixels <= acquirePixels }
    }
}
