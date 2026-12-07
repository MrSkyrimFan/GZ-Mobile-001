package com.greenezone.gzphotoeditor.editor

import android.graphics.Matrix
import android.graphics.RectF

/** Finds positive-area intersections of native photo frames and supported analytic apertures. */
internal object ProImageSizeOverlap {
    private data class Edge(val top: ProGeometryPoint, val bottom: ProGeometryPoint) {
        private val slope = (bottom.x - top.x) / (bottom.y - top.y)
        fun xAt(y: Double) = top.x + (y - top.y) * slope
    }

    private data class Crossing(val x: Double, val bit: Int)

    fun anyRegion(document: ProDocument, reducing: List<Int>, accepts: (Int) -> Boolean): Boolean {
        val size = requireNotNull(document.canvasSize)
        val width = size.width.toDouble()
        val height = size.height.toDouble()
        val photos = reducing.associateWith { photoEdges(document.layers[it], size) }
        val edges = photos.values.flatten() + listOf(
            Edge(ProGeometryPoint(0.0, 0.0), ProGeometryPoint(0.0, height)),
            Edge(ProGeometryPoint(width, 0.0), ProGeometryPoint(width, height))
        )

        // Within each open strip every intersected edge has the same left-to-right order.
        // At most four edges per photo (12 photos) and the two artboard edges participate.
        val levels = sortedSetOf(0.0, height)
        for ((index, edge) in edges.withIndex()) {
            if (edge.top.y in 0.0..height) levels.add(edge.top.y)
            if (edge.bottom.y in 0.0..height) levels.add(edge.bottom.y)
            for (prior in 0 until index) {
                val other = edges[prior]
                val top = maxOf(0.0, edge.top.y, other.top.y)
                val bottom = minOf(height, edge.bottom.y, other.bottom.y)
                if (top >= bottom) continue
                val first = edge.xAt(top) - other.xAt(top)
                val last = edge.xAt(bottom) - other.xAt(bottom)
                if (first * last < 0.0) levels.add(top + (bottom - top) * first / (first - last))
            }
        }

        val crossings = ArrayList<Crossing>(2 * reducing.size)
        val rows = levels.iterator()
        var previous = rows.next()
        while (rows.hasNext()) {
            val next = rows.next()
            val y = (previous + next) / 2
            val interior = y > previous && y < next
            previous = next
            if (!interior) continue
            crossings.clear()
            for ((index, outline) in photos) {
                var left = width
                var right = 0.0
                for (edge in outline) {
                    if (y <= edge.top.y || y >= edge.bottom.y) continue
                    val x = edge.xAt(y)
                    left = minOf(left, x)
                    right = maxOf(right, x)
                }
                left = maxOf(0.0, left)
                right = minOf(width, right)
                if (left < right) {
                    crossings.add(Crossing(left, 1 shl index))
                    crossings.add(Crossing(right, 1 shl index))
                }
            }
            crossings.sortBy { it.x }
            var covered = 0
            for (i in 0 until crossings.lastIndex) {
                covered = covered xor crossings[i].bit
                if (crossings[i].x < crossings[i + 1].x && accepts(covered)) return true
            }
        }
        return false
    }

    private fun photoCorners(layer: ProLayer, size: ProPixelSize): List<ProGeometryPoint> {
        if (layer.advancedPrecision != null) {
            return ProLayerPrecision.projection(layer, size.width, size.height)?.corners.orEmpty()
        }
        val placement = ProMath.bounds(layer, size.width, size.height)
        val frame = RectF(placement.left, placement.top, placement.right, placement.bottom)
        layer.mask?.let { mask ->
            val aperture = RectF()
            ProToolMath.projectedPath(mask, layer, size.width, size.height).computeBounds(aperture, true)
            if (mask.kind == ProSelectionKind.ELLIPSE) {
                // Use a rectangle fully inside the ellipse when certifying a
                // low-opacity overlap. The surrounding bounds include hidden pixels.
                val fraction = ((1.0 - 1.0 / kotlin.math.sqrt(2.0)) / 2.0).toFloat()
                aperture.inset(aperture.width() * fraction, aperture.height() * fraction)
            }
            if (!frame.intersect(aperture)) return emptyList()
        }
        val xy = floatArrayOf(frame.left, frame.top, frame.right, frame.top,
            frame.right, frame.bottom, frame.left, frame.bottom)
        if (layer.rotationDegrees != 0f) {
            Matrix().apply { setRotate(layer.rotationDegrees, layer.x * size.width, layer.y * size.height) }
                .mapPoints(xy)
        }
        return List(4) { ProGeometryPoint(xy[2 * it].toDouble(), xy[2 * it + 1].toDouble()) }
    }

    private fun photoEdges(layer: ProLayer, size: ProPixelSize): List<Edge> {
        val corners = photoCorners(layer, size)
        return corners.mapIndexedNotNull { index, first ->
            val second = corners[(index + 1) % corners.size]
            when {
                first.y < second.y -> Edge(first, second)
                second.y < first.y -> Edge(second, first)
                else -> null
            }
        }
    }
}
