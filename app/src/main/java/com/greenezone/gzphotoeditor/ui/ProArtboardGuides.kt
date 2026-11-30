package com.greenezone.gzphotoeditor.ui

import kotlin.math.abs

internal data class ProGuideMatch(val x: Float? = null, val y: Float? = null)

internal data class ProGuideAxisSnap(val layerPosition: Float, val guide: Float)

/** Artboard guides in the same normalized frame as layer positions. */
internal object ProArtboardGuides {
    val positions = listOf(1f / 3f, .5f, 2f / 3f)
    val centerTargets = positions.map { ProGuideAxisSnap(it, it) }

    fun withPhotoEdges(position: Float, leading: Float, trailing: Float): List<ProGuideAxisSnap> = buildList {
        addAll(centerTargets)
        val alignLeading = position - leading
        val alignTrailing = position + (1f - trailing)
        if (alignLeading in 0f..1f) add(ProGuideAxisSnap(alignLeading, 0f))
        if (alignTrailing in 0f..1f) add(ProGuideAxisSnap(alignTrailing, 1f))
    }

    fun snapAxis(
        proposed: Float, start: Float, framePixels: Float, previous: ProGuideAxisSnap?,
        acquirePixels: Float, releasePixels: Float, targets: List<ProGuideAxisSnap> = centerTargets
    ): ProGuideAxisSnap? {
        if (previous != null && abs(proposed - previous.layerPosition) * framePixels <= releasePixels) return previous
        // A resting axis must not move just because the layer is near one of its guides.
        if (abs(proposed - start) * framePixels < acquirePixels / 4f) return null
        val nearest = targets.minBy { abs(proposed - it.layerPosition) }
        return nearest.takeIf { abs(proposed - it.layerPosition) * framePixels <= acquirePixels }
    }
}
