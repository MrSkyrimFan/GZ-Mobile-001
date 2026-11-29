package com.greenezone.gzphotoeditor.editor

import java.util.UUID
import kotlin.math.abs

internal enum class ProRectangleBooleanOperation(val label: String) {
    UNION("Union"),
    INTERSECT("Intersect"),
    SUBTRACT("Subtract top from bottom")
}

internal data class ProRectangleEdges(val left: Double, val top: Double, val right: Double, val bottom: Double)

internal class ProRectangleBooleanPlan internal constructor(
    val document: ProDocument,
    val lower: ProLayer,
    val upper: ProLayer,
    internal val remainingTree: ProLayerTree,
    internal val canvas: ProPixelSize,
    internal val lowerEdges: ProRectangleEdges,
    internal val upperEdges: ProRectangleEdges,
    internal val fill: Int
)

internal object ProRectangleBoolean {
    /** The first supported inputs are plain, fully on-artboard, adjacent root rectangles. */
    fun prepare(document: ProDocument, ids: Set<String>): ProRectangleBooleanPlan? {
        if (ids.size != 2 || document.linkedFinishes.isNotEmpty()) return null
        val tree = document.layerTree ?: return null
        val bottomIndex = tree.roots.indexOfFirst { it.id in ids }
        val bottom = tree.roots.getOrNull(bottomIndex) as? ProLayerNode.Layer ?: return null
        val top = tree.roots.getOrNull(bottomIndex + 1) as? ProLayerNode.Layer ?: return null
        if (top.id !in ids || bottom.locked || top.locked ||
            bottom.clippingBase != null || top.clippingBase != null ||
            tree.roots.any { it is ProLayerNode.Layer && it.clippingBase in ids }) return null

        val lower = document.layers.getOrNull(document.indexOfLayerId(bottom.id)) ?: return null
        val upper = document.layers.getOrNull(document.indexOfLayerId(top.id)) ?: return null
        val lowerShape = plainRectangle(lower) ?: return null
        val upperShape = plainRectangle(upper) ?: return null
        val canvas = ProMath.intendedCanvasSize(document)
        val lowerEdges = edges(lower, lowerShape, canvas) ?: return null
        val upperEdges = edges(upper, upperShape, canvas) ?: return null
        val remainingTree = tree.removeLayer(top.id) ?: return null
        return ProRectangleBooleanPlan(document, lower, upper, remainingTree, canvas,
            lowerEdges, upperEdges, lowerShape.color)
    }

    private fun plainRectangle(layer: ProLayer): ShapeOverlay? {
        val shape = layer.edits.creative.shapes.singleOrNull() ?: return null
        if (shape.kind != ShapeKind.RECTANGLE || !shape.filled || shape.opacity != 1f ||
            shape.color ushr 24 != 255) return null
        val expected = ProLayer(
            uri = "", edits = EditDocument(creative = CreativeDocument(shapes = listOf(shape))),
            name = layer.name, x = layer.x, y = layer.y, scale = layer.scale, kind = ProLayerKind.SHAPE,
            aspect = layer.aspect, layerId = layer.layerId
        )
        return shape.takeIf { layer == expected }
    }

    private fun edges(layer: ProLayer, shape: ShapeOverlay, canvas: ProPixelSize): ProRectangleEdges? {
        // Match the straight rectangle branch of ProRaster and CreativeRaster, including their Float clamps.
        val cx = layer.x.coerceIn(0f, 1f) * canvas.width
        val cy = layer.y.coerceIn(0f, 1f) * canvas.height
        val halfWidth = (shape.width * layer.scale).coerceIn(.018f, 1f) * canvas.width / 2f
        val halfHeight = (shape.height * layer.scale).coerceIn(.018f, 1f) * canvas.height / 2f
        val left = cx - halfWidth
        val right = cx + halfWidth
        val top = cy - halfHeight
        val bottom = cy + halfHeight
        if (left < 0f || top < 0f || right > canvas.width || bottom > canvas.height ||
            !(left < right && top < bottom)) return null
        return ProRectangleEdges(left.toDouble(), top.toDouble(), right.toDouble(), bottom.toDouble())
    }

    fun yieldsArea(plan: ProRectangleBooleanPlan, operation: ProRectangleBooleanOperation): Boolean =
        contours(plan.lowerEdges, plan.upperEdges, operation).isNotEmpty()

    fun apply(
        plan: ProRectangleBooleanPlan,
        current: ProDocument,
        operation: ProRectangleBooleanOperation
    ): ProDocument? {
        if (current !== plan.document) return null
        val artboardContours = contours(plan.lowerEdges, plan.upperEdges, operation)
        if (artboardContours.isEmpty()) return null
        val lowerId = requireNotNull(plan.lower.layerId)
        val size = plan.canvas
        val reference = size.within(ProMath.MAX_EXPORT_EDGE, 16_777_216)
        val style = ProVectorStyle(fillArgb = plan.fill, fillRule = ProVectorFillRule.EVEN_ODD)
        val pathId = UUID.randomUUID().toString()
        val seedContours = artboardContours.map { contour ->
            ProCubicContour(UUID.randomUUID().toString(), true, contour.map { point ->
                ProCubicNode(UUID.randomUUID().toString(), ProGeometryPoint(point.x / size.width, point.y / size.height))
            })
        }
        val template = plan.lower.copy(edits = EditDocument(), aspect = reference.aspect,
            cubicPath = ProCubicPath(pathId, lowerId, reference, seedContours, style))
        val unitFrame = template.copy(scale = 1f).cubicFrame(size.width, size.height) ?: return null
        val points = artboardContours.flatten()
        val neededScale = maxOf(
            2 * points.maxOf { abs(it.x - unitFrame.pivotOnArtboard.x) } / unitFrame.widthPx,
            2 * points.maxOf { abs(it.y - unitFrame.pivotOnArtboard.y) } / unitFrame.heightPx
        )
        if (neededScale > 2.0) return null
        val scale = maxOf(plan.lower.scale, (neededScale + .000001).coerceAtMost(2.0).toFloat())
        val placed = template.copy(scale = scale)
        val projection = placed.cubicProjection(size.width, size.height) ?: return null
        val nativeContours = seedContours.mapIndexed { contourIndex, contour ->
            val nodes = contour.nodes.mapIndexed { nodeIndex, node ->
                val local = projection.hit(artboardContours[contourIndex][nodeIndex]) ?: return null
                node.copy(anchor = local)
            }
            ProCubicContour(contour.id, true, nodes)
        }
        val result = placed.copy(cubicPath = ProCubicPath(pathId, lowerId, reference, nativeContours, style))
        val layers = current.layers.filter { it !== plan.upper }.map {
            if (it === plan.lower) result else it
        }
        return current.copy(layers = layers).withLayerTree(plan.remainingTree).takeIf(ProMath::valid)
    }

    private data class Vertex(val x: Int, val y: Int)
    private data class Edge(val from: Vertex, val to: Vertex, val direction: Int)

    /**
     * Between consecutive endpoints each operand is either wholly in or out. Walk the exposed
     * edges with occupied cells on the right, so a one-vertex contact produces two loops.
     */
    internal fun contours(
        lower: ProRectangleEdges,
        upper: ProRectangleEdges,
        operation: ProRectangleBooleanOperation
    ): List<List<ProGeometryPoint>> {
        val xs = listOf(lower.left, lower.right, upper.left, upper.right).distinct().sorted()
        val ys = listOf(lower.top, lower.bottom, upper.top, upper.bottom).distinct().sorted()
        val cells = Array(ys.lastIndex) { y ->
            BooleanArray(xs.lastIndex) { x ->
                fun covered(rect: ProRectangleEdges) = xs[x] >= rect.left && xs[x + 1] <= rect.right &&
                    ys[y] >= rect.top && ys[y + 1] <= rect.bottom
                val a = covered(lower)
                val b = covered(upper)
                when (operation) {
                    ProRectangleBooleanOperation.UNION -> a || b
                    ProRectangleBooleanOperation.INTERSECT -> a && b
                    ProRectangleBooleanOperation.SUBTRACT -> a && !b
                }
            }
        }
        fun occupied(x: Int, y: Int) = cells.getOrNull(y)?.getOrNull(x) == true
        val remaining = mutableListOf<Edge>()
        for (y in cells.indices) for (x in cells[y].indices) {
            if (!occupied(x, y)) continue
            val nw = Vertex(x, y)
            val ne = Vertex(x + 1, y)
            val se = Vertex(x + 1, y + 1)
            val sw = Vertex(x, y + 1)
            if (!occupied(x, y - 1)) remaining += Edge(nw, ne, 0)
            if (!occupied(x + 1, y)) remaining += Edge(ne, se, 1)
            if (!occupied(x, y + 1)) remaining += Edge(se, sw, 2)
            if (!occupied(x - 1, y)) remaining += Edge(sw, nw, 3)
        }

        val loops = mutableListOf<List<ProGeometryPoint>>()
        while (remaining.isNotEmpty()) {
            val first = remaining.removeAt(0)
            val loop = mutableListOf(first)
            while (loop.last().to != first.from) {
                val last = loop.last()
                val next = remaining.withIndex().filter { it.value.from == last.to }.minBy { candidate ->
                    // Right, straight, left, back in that order.
                    (last.direction - candidate.value.direction + 5) % 4
                }
                loop += remaining.removeAt(next.index)
            }
            loops += loop.mapIndexedNotNull { index, edge ->
                val previous = loop[(index + loop.lastIndex) % loop.size]
                if (previous.direction == edge.direction) null
                else ProGeometryPoint(xs[edge.from.x], ys[edge.from.y])
            }
        }
        return loops
    }
}
