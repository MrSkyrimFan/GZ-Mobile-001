package com.greenezone.gzphotoeditor.editor

import kotlin.math.roundToInt

/** Bounded stroke capture preserves the start, sharp bends, and newest endpoint. */
internal object ProStrokeSampling {
    const val MAX_POINTS = 500
    private const val PAINT_SUBPIXEL_STEPS = 262_144f

    /** Remove viewport projection roundoff when recording a new dynamics sample. */
    fun paintPoint(point: BrushPoint): BrushPoint {
        fun normalized(value: Float): Float = (value * PAINT_SUBPIXEL_STEPS).roundToInt() / PAINT_SUBPIXEL_STEPS
        return BrushPoint(normalized(point.x), normalized(point.y))
    }

    fun append(
        points: List<BrushPoint>, point: BrushPoint, aspect: Float, maxPoints: Int = MAX_POINTS
    ): List<BrushPoint> {
        require(maxPoints in 3..MAX_POINTS)
        if (points.lastOrNull() == point) return points
        if (points.size < maxPoints) return points + point

        val discard = discardIndex(points, point, aspect)
        return points.toMutableList().apply {
            removeAt(discard)
            add(point)
        }
    }

    fun appendStyled(
        stroke: InkStroke, dynamics: ProBrushDynamics, point: BrushPoint, pressure: Float, aspect: Float,
        tilt: Int = ProStylusTilt.NEUTRAL
    ): Pair<InkStroke, ProBrushDynamics> {
        val points = stroke.points
        val sample = ProBrushDynamics.pressureByte(dynamics.settings, pressure)
        require(ProStylusTilt.isValid(tilt))
        val previousTilt = dynamics.tilts.lastOrNull() ?: ProStylusTilt.NEUTRAL
        if (points.last() == point && dynamics.pressures.last() == sample && previousTilt == tilt) {
            return stroke to dynamics
        }
        val nextTilts = when {
            dynamics.hasStylusTilt -> dynamics.tilts.toMutableList()
            tilt != ProStylusTilt.NEUTRAL -> MutableList(points.size) { ProStylusTilt.NEUTRAL }
            else -> null
        }
        if (points.last() == point) {
            nextTilts?.set(points.lastIndex, tilt)
            return stroke to dynamics.copy(pressures = dynamics.pressures.dropLast(1) + sample,
                tilts = nextTilts?.let(ProStylusTilt::canonical).orEmpty())
        }
        val discard = if (points.size == MAX_POINTS) discardIndex(points, point, aspect) else -1
        val nextPoints = points.toMutableList()
        val nextPressures = dynamics.pressures.toMutableList()
        if (discard >= 0) {
            nextPoints.removeAt(discard)
            nextPressures.removeAt(discard)
            nextTilts?.removeAt(discard)
        }
        nextPoints.add(point)
        nextPressures.add(sample)
        nextTilts?.add(tilt)
        return stroke.copy(points = nextPoints) to dynamics.copy(pressures = nextPressures,
            tilts = nextTilts?.let(ProStylusTilt::canonical).orEmpty())
    }

    private fun discardIndex(points: List<BrushPoint>, point: BrushPoint, aspect: Float): Int {
        // Drop the interior point with the smallest visual contribution.
        var discard = 1
        var smallestImportance = Float.POSITIVE_INFINITY
        for (index in 1 until points.size) {
            val next = if (index == points.lastIndex) point else points[index + 1]
            val importance = removalImportance(points[index - 1], points[index], next, aspect)
            if (importance < smallestImportance) {
                smallestImportance = importance
                discard = index
            }
        }
        return discard
    }

    private fun removalImportance(
        start: BrushPoint, sample: BrushPoint, end: BrushPoint, aspect: Float
    ): Float {
        val dx = (end.x - start.x) * aspect
        val dy = end.y - start.y
        val lengthSquared = dx * dx + dy * dy
        val x = (sample.x - start.x) * aspect
        val y = sample.y - start.y
        if (lengthSquared == 0f) return x * x + y * y

        // Area prioritizes a broad bend over densely sampled, narrow zigzags.
        // A collinear out-and-back has no area, but its excursion still matters:
        // retain distance error when the sample lies beyond either neighbour.
        val projection = (x * dx + y * dy) / lengthSquared
        val area = kotlin.math.abs(dx * y - dy * x)
        if (projection in 0f..1f) return area
        val fraction = projection.coerceIn(0f, 1f)
        val offsetX = x - fraction * dx
        val offsetY = y - fraction * dy
        return maxOf(area, offsetX * offsetX + offsetY * offsetY)
    }
}
