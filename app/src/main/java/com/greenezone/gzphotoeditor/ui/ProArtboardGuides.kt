package com.greenezone.gzphotoeditor.ui

import com.greenezone.gzphotoeditor.editor.BrushPoint
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class ProGuideMatch(val x: Float? = null, val y: Float? = null)

internal data class ProGuideArtboard(val workId: Long, val size: ProPixelSize)

internal enum class ProGuideAxis(val label: String) {
    VERTICAL("vertical"), HORIZONTAL("horizontal");

    fun position(point: BrushPoint, size: ProPixelSize): Float? {
        if (point.x !in 0f..1f || point.y !in 0f..1f) return null
        val (normalized, length) = when (this) {
            VERTICAL -> point.x to size.width
            HORIZONTAL -> point.y to size.height
        }
        val pixel = (normalized * length).roundToInt()
        return (pixel.toFloat() / length).takeIf { pixel in 1 until length }
    }
}

internal data class ProAuthoredGuides(val x: Float? = null, val y: Float? = null) {
    fun position(axis: ProGuideAxis): Float? = if (axis == ProGuideAxis.VERTICAL) x else y
    fun with(axis: ProGuideAxis, position: Float?): ProAuthoredGuides =
        if (axis == ProGuideAxis.VERTICAL) copy(x = position) else copy(y = position)

    fun descriptions(size: ProPixelSize): List<String> = buildList {
        x?.let { add("Vertical guide at ${(it * size.width).roundToInt()} pixels") }
        y?.let { add("Horizontal guide at ${(it * size.height).roundToInt()} pixels") }
    }
}

internal data class ProGuideAxisSnap(val layerPosition: Float, val guide: Float)

/** Artboard guides in the same normalized frame as layer positions. */
internal object ProArtboardGuides {
    private const val PROJECTION_ROUNDOFF = 0.000001f
    val positions = listOf(1f / 3f, .5f, 2f / 3f)
    val centerTargets = positions.map { ProGuideAxisSnap(it, it) }

    fun withPhotoEdges(
        position: Float, leading: Float, trailing: Float, authoredGuide: Float? = null
    ): List<ProGuideAxisSnap> = buildList {
        addAll(centerTargets)
        fun addTarget(center: Float, guide: Float) {
            val target = ProGuideAxisSnap(center, guide)
            if (center in 0f..1f && target !in this) add(target)
        }
        addTarget(position - leading, 0f)
        addTarget(position + (1f - trailing), 1f)
        if (authoredGuide != null) {
            // Keep the earlier targets ahead of new ones for equally close matches.
            addTarget(authoredGuide, authoredGuide)
            addTarget(position + (authoredGuide - leading), authoredGuide)
            addTarget(position + (authoredGuide - trailing), authoredGuide)
        }
        for (guide in positions) {
            addTarget(position + (guide - leading), guide)
            addTarget(position + (guide - trailing), guide)
        }
    }

    fun withAuthoredGuide(targets: List<ProGuideAxisSnap>, position: Float?): List<ProGuideAxisSnap> =
        if (position == null || targets.any { it.layerPosition == position && it.guide == position }) targets
        else targets + ProGuideAxisSnap(position, position)

    fun snapAxis(
        proposed: Float, start: Float, framePixels: Float, previous: ProGuideAxisSnap?,
        acquirePixels: Float, releasePixels: Float, targets: List<ProGuideAxisSnap> = centerTargets
    ): ProGuideAxisSnap? {
        if (previous != null && abs(proposed - previous.layerPosition) * framePixels <= releasePixels) return previous
        // A resting axis must not move just because the layer is near one of its guides.
        if (abs(proposed - start) * framePixels < acquirePixels / 4f) return null
        val nearestDistance = targets.minOfOrNull { abs(proposed - it.layerPosition) } ?: return null
        if (nearestDistance * framePixels > acquirePixels) return null
        // Projection roundoff can make an equally close guide appear nearer. Keep the earlier guide.
        return targets.firstOrNull {
            val distance = abs(proposed - it.layerPosition)
            distance - nearestDistance <= PROJECTION_ROUNDOFF && distance * framePixels <= acquirePixels
        }
    }
}
