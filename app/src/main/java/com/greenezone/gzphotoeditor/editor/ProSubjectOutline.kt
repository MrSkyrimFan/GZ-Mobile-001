package com.greenezone.gzphotoeditor.editor

import kotlin.math.abs

internal data class ProSubjectOutlineGuide(val id: String, val name: String, val visible: Boolean)

internal sealed interface ProSubjectOutlineResult {
    data class Ready(val document: ProDocument, val changed: Boolean) : ProSubjectOutlineResult
    data class Declined(val message: String) : ProSubjectOutlineResult
}

/** A manually editable vector guide can be applied as a native, linked outline mask. */
internal object ProSubjectOutline {
    private const val FLATNESS_PX = .25
    private const val MAX_SUBDIVISION = 14
    private const val EDGE_EPSILON = 1e-8

    fun guides(document: ProDocument): List<ProSubjectOutlineGuide> = document.layers.mapNotNull { layer ->
        val id = layer.layerId ?: return@mapNotNull null
        val path = layer.cubicPath ?: return@mapNotNull null
        if (path.layerId != id || path.contours.singleOrNull()?.closed != true) return@mapNotNull null
        ProSubjectOutlineGuide(id, layer.name, layer.visible)
    }

    fun prepare(
        document: ProDocument, photoId: String, guideId: String, hideGuide: Boolean,
        checkActive: () -> Unit = {}
    ): ProSubjectOutlineResult {
        checkActive()
        val photoIndex = document.indexOfLayerId(photoId)
        val guideIndex = document.indexOfLayerId(guideId)
        val photo = document.layers.getOrNull(photoIndex)
        val guide = document.layers.getOrNull(guideIndex)
        val path = guide?.cubicPath
        val contour = path?.contours?.singleOrNull()
        if (photo == null || photo.kind != ProLayerKind.IMAGE || !photo.visible || photo.opacity <= 0f ||
            document.layerTree?.canEdit(photoId) == false || photo.mask != null ||
            photo.paintedMask != null || photo.liquify != null) {
            return ProSubjectOutlineResult.Declined("Choose an unlocked, visible photo without a painted mask, selection mask or Liquify.")
        }
        if (guide == null || guide.kind != ProLayerKind.SHAPE || path == null ||
            path.layerId != guideId || contour == null || !contour.closed) {
            return ProSubjectOutlineResult.Declined("Choose a vector layer with one closed contour.")
        }
        if (hideGuide && guide.visible && document.layerTree?.canEdit(guideId) == false) {
            return ProSubjectOutlineResult.Declined("Unlock the vector guide before hiding it, or keep it visible.")
        }
        val size = ProMath.intendedCanvasSize(document)
        val projection = guide.cubicProjection(size.width, size.height)?.localToArtboard
            ?: return ProSubjectOutlineResult.Declined("The vector guide has an unsupported transform.")
        val coefficients = projection.matrixValues()
        if (coefficients[6] != 0.0 || coefficients[7] != 0.0 || coefficients[8] == 0.0) {
            return ProSubjectOutlineResult.Declined("This subject outline needs an affine vector guide.")
        }
        val vertices = ArrayList<ProGeometryPoint>()
        for (curve in contour.segments) {
            checkActive()
            val points = listOf(curve.start, curve.firstControl, curve.secondControl, curve.end)
                .map { projection.map(it) }
            val frame = points.filterNotNull()
            if (frame.size != 4 || frame.any { it.x !in 0.0..size.width.toDouble() ||
                    it.y !in 0.0..size.height.toDouble() }) {
                return ProSubjectOutlineResult.Declined("Keep the outline and its handles inside the artboard.")
            }
            val projected = ProCubicSegment(frame[0], frame[1], frame[2], frame[3])
            if (vertices.isEmpty()) vertices += projected.start
            if (!flatten(projected, 0, vertices, checkActive)) {
                return ProSubjectOutlineResult.Declined("The curve needs too many outline points at this canvas size.")
            }
        }
        if (vertices.firstOrNull() == vertices.lastOrNull()) vertices.removeAt(vertices.lastIndex)
        if (!simple(vertices, checkActive)) {
            return ProSubjectOutlineResult.Declined("Use one outline with area and without crossing or touching itself.")
        }
        val outline = ProSelectionShape.Lasso(vertices.map { p ->
            ProSelectionPoint(p.x / size.width, p.y / size.height)
        })
        val selection = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE, outline)))
        val mask = ProCompoundMask.attach(selection, photo, size.width, size.height)
            ?: return ProSubjectOutlineResult.Declined("This photo needs its original crop and a compatible linked transform.")
        val changed = photo.compoundMask != mask || (hideGuide && guide.visible)
        if (!changed) return ProSubjectOutlineResult.Ready(document, false)
        val next = document.copy(layers = document.layers.toMutableList().apply {
            this[photoIndex] = photo.copy(compoundMask = mask)
            if (hideGuide && guide.visible) this[guideIndex] = guide.copy(visible = false)
        })
        if (!ProMath.valid(next)) return ProSubjectOutlineResult.Declined("The linked outline exceeds the project's mask budget.")
        return ProSubjectOutlineResult.Ready(next, true)
    }

    private fun flatten(
        curve: ProCubicSegment, depth: Int, output: MutableList<ProGeometryPoint>, checkActive: () -> Unit
    ): Boolean {
        checkActive()
        val tolerance = FLATNESS_PX * FLATNESS_PX
        if (distanceToSegmentSquared(curve.firstControl, curve.start, curve.end) <= tolerance &&
            distanceToSegmentSquared(curve.secondControl, curve.start, curve.end) <= tolerance) {
            val previous = output.lastOrNull()
            if (curve.end == previous) return true
            // A closing point is removed before materializing the bounded native Lasso.
            if (output.size >= ProCompoundSelection.MAX_LASSO_POINTS + 1) return false
            output += curve.end
            return true
        }
        if (depth == MAX_SUBDIVISION) return false
        val (left, right) = curve.splitHalf()
        return flatten(left, depth + 1, output, checkActive) && flatten(right, depth + 1, output, checkActive)
    }

    private fun distanceToSegmentSquared(point: ProGeometryPoint, a: ProGeometryPoint, b: ProGeometryPoint): Double {
        val x = b.x - a.x
        val y = b.y - a.y
        val length = x * x + y * y
        val amount = if (length == 0.0) 0.0 else (((point.x - a.x) * x + (point.y - a.y) * y) / length).coerceIn(0.0, 1.0)
        val dx = point.x - (a.x + amount * x)
        val dy = point.y - (a.y + amount * y)
        return dx * dx + dy * dy
    }

    private fun simple(points: List<ProGeometryPoint>, checkActive: () -> Unit): Boolean {
        if (points.size !in 3..ProCompoundSelection.MAX_LASSO_POINTS) return false
        var area = 0.0
        for (i in points.indices) {
            checkActive()
            val a = points[i]
            val b = points[(i + 1) % points.size]
            area += a.x * b.y - a.y * b.x
            for (j in i + 2 until points.size) {
                // The first and last edges share their closing endpoint.
                if (i == 0 && j == points.lastIndex) continue
                val c = points[j]
                val d = points[(j + 1) % points.size]
                if (touch(a, b, c, d)) return false
            }
        }
        return abs(area) >= 2.0
    }

    private fun touch(a: ProGeometryPoint, b: ProGeometryPoint, c: ProGeometryPoint, d: ProGeometryPoint): Boolean {
        fun side(u: ProGeometryPoint, v: ProGeometryPoint, p: ProGeometryPoint): Double =
            (v.x - u.x) * (p.y - u.y) - (v.y - u.y) * (p.x - u.x)
        fun on(u: ProGeometryPoint, v: ProGeometryPoint, p: ProGeometryPoint, cross: Double): Boolean =
            abs(cross) <= EDGE_EPSILON && p.x in minOf(u.x, v.x) - EDGE_EPSILON..maxOf(u.x, v.x) + EDGE_EPSILON &&
                p.y in minOf(u.y, v.y) - EDGE_EPSILON..maxOf(u.y, v.y) + EDGE_EPSILON
        val ac = side(a, b, c)
        val ad = side(a, b, d)
        val ca = side(c, d, a)
        val cb = side(c, d, b)
        if ((ac > EDGE_EPSILON && ad < -EDGE_EPSILON || ad > EDGE_EPSILON && ac < -EDGE_EPSILON) &&
            (ca > EDGE_EPSILON && cb < -EDGE_EPSILON || cb > EDGE_EPSILON && ca < -EDGE_EPSILON)) return true
        return on(a, b, c, ac) || on(a, b, d, ad) || on(c, d, a, ca) || on(c, d, b, cb)
    }
}
