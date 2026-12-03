package com.greenezone.gzphotoeditor.editor

import java.util.UUID

/** Split a selected outgoing segment without changing its cubic geometry. */
internal fun ProCubicPath.splitAfter(target: ProCubicNodeTarget, newId: String): ProCubicPath? {
    if (target.pathId != id || target.layerId != layerId || !ProMath.validId(newId)) return null
    val contourIndex = contours.indexOfFirst { it.id == target.contourId }
    val contour = contours.getOrNull(contourIndex) ?: return null
    val startIndex = contour.nodes.indexOfFirst { it.id == target.nodeId }
    val segment = contour.segments.getOrNull(startIndex) ?: return null
    val endIndex = (startIndex + 1) % contour.nodes.size
    val (left, right) = segment.splitHalf()
    if (left.end == left.start || right.start == right.end) return null
    return try {
        val nodes = contour.nodes.toMutableList()
        val start = nodes[startIndex]
        val end = nodes[endIndex]
        nodes[startIndex] = start.copy(outgoing = left.firstControl.takeUnless { it == start.anchor })
        nodes[endIndex] = end.copy(incoming = right.secondControl.takeUnless { it == end.anchor })
        nodes.add(startIndex + 1, ProCubicNode(newId, left.end,
            left.secondControl.takeUnless { it == left.end },
            right.firstControl.takeUnless { it == right.start }))
        val amended = contours.toMutableList()
        amended[contourIndex] = ProCubicContour(contour.id, contour.closed, nodes)
        ProCubicPath(id, layerId, referenceSize, amended, style, booleanOperation)
    } catch (_: IllegalArgumentException) { null }
}

internal fun ProCubicSegment.splitHalf(): Pair<ProCubicSegment, ProCubicSegment> {
    fun midpoint(a: ProGeometryPoint, b: ProGeometryPoint) =
        ProGeometryPoint((a.x + b.x) / 2, (a.y + b.y) / 2)
    val a = midpoint(start, firstControl)
    val b = midpoint(firstControl, secondControl)
    val c = midpoint(secondControl, end)
    val d = midpoint(a, b)
    val e = midpoint(b, c)
    val pivot = midpoint(d, e)
    return ProCubicSegment(start, a, d, pivot) to ProCubicSegment(pivot, e, c, end)
}

/** Reverse a closed contour without changing its start, anchors or cubic geometry. */
internal fun ProCubicPath.reverseClosedContour(contourId: String): ProCubicPath? {
    val index = contours.indexOfFirst { it.id == contourId }
    val contour = contours.getOrNull(index)?.takeIf { it.closed } ?: return null
    val reversed = (listOf(contour.nodes.first()) + contour.nodes.drop(1).asReversed()).map {
        it.copy(incoming = it.outgoing, outgoing = it.incoming)
    }
    return try {
        val amended = contours.toMutableList()
        amended[index] = ProCubicContour(contour.id, true, reversed)
        ProCubicPath(id, layerId, referenceSize, amended, style, booleanOperation)
    } catch (_: IllegalArgumentException) {
        null
    }
}

/** Seed one editable cutout by fitting an oval inside the source anchor box. */
internal fun ProCubicPath.newCutoutOutline(): ProCubicContour? {
    if (contours.size >= ProCubicPath.MAX_CONTOURS || contours.any { !it.closed } ||
        contours.sumOf { it.nodes.size } + 4 > ProCubicPath.MAX_BOOLEAN_NODES) return null
    val original = contours.last()
    val left = original.nodes.minOf { it.anchor.x }
    val right = original.nodes.maxOf { it.anchor.x }
    val top = original.nodes.minOf { it.anchor.y }
    val bottom = original.nodes.maxOf { it.anchor.y }
    val rx = ((right - left) / 4.0).coerceIn(.03, .25)
    val ry = ((bottom - top) / 4.0).coerceIn(.03, .25)
    val cx = ((left + right) / 2.0).coerceIn(rx, 1.0 - rx)
    val cy = ((top + bottom) / 2.0).coerceIn(ry, 1.0 - ry)
    // Tangent length for a cubic approximation of each quarter of an ellipse.
    val tx = .5522847498307936 * rx
    val ty = .5522847498307936 * ry
    fun node(x: Double, y: Double, inX: Double, inY: Double, outX: Double, outY: Double) =
        ProCubicNode(UUID.randomUUID().toString(), ProGeometryPoint(x, y),
            ProGeometryPoint(x + inX, y + inY), ProGeometryPoint(x + outX, y + outY))
    return ProCubicContour(UUID.randomUUID().toString(), true, listOf(
        node(cx + rx, cy, 0.0, -ty, 0.0, ty),
        node(cx, cy + ry, tx, 0.0, -tx, 0.0),
        node(cx - rx, cy, 0.0, ty, 0.0, -ty),
        node(cx, cy - ry, -tx, 0.0, tx, 0.0)
    ))
}

/** Place only a new staged companion across the source edge with more room. */
internal fun ProCubicPath.placeUnionOutline(added: ProCubicContour): ProCubicContour {
    val source = contours.last()
    val left = source.nodes.minOf { it.anchor.x }
    val right = source.nodes.maxOf { it.anchor.x }
    val addedLeft = added.nodes.minOf { it.anchor.x }
    val addedRight = added.nodes.maxOf { it.anchor.x }
    val center = (addedLeft + addedRight) / 2.0
    val side = if (1.0 - right >= left) right else left
    val shift = (side - center).coerceIn(-addedLeft, 1.0 - addedRight)
    if (shift == 0.0) return added
    fun move(handle: ProGeometryPoint?) = handle?.let { ProGeometryPoint(it.x + shift, it.y) }
    return ProCubicContour(added.id, added.closed, added.nodes.map {
        it.copy(anchor = ProGeometryPoint((it.anchor.x + shift).coerceIn(0.0, 1.0), it.anchor.y),
            incoming = move(it.incoming), outgoing = move(it.outgoing))
    })
}
