package com.greenezone.gzphotoeditor.editor

import java.util.Collections
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.hypot

enum class ProCubicHandle { INCOMING, OUTGOING }
enum class ProVectorFillRule { NONZERO, EVEN_ODD }
enum class ProVectorCap { BUTT, ROUND, SQUARE }
enum class ProVectorJoin { MITER, ROUND, BEVEL }

/** Handles are absolute in the same local fractions as their anchor. Null means the anchor. */
data class ProCubicNode(
    val id: String,
    val anchor: ProGeometryPoint,
    val incoming: ProGeometryPoint? = null,
    val outgoing: ProGeometryPoint? = null
) {
    init {
        require(validVectorId(id) && anchor.inRange(0.0, 1.0))
        require(incoming?.inRange(-1.0, 2.0) != false && outgoing?.inRange(-1.0, 2.0) != false)
    }
}

data class ProCubicNodeTarget(val layerId: String, val pathId: String, val contourId: String, val nodeId: String)

data class ProCubicSegment(
    val start: ProGeometryPoint,
    val firstControl: ProGeometryPoint,
    val secondControl: ProGeometryPoint,
    val end: ProGeometryPoint
) {
    /** Evaluate the original local cubic, with no path flattening. */
    fun pointAt(t: Double): ProGeometryPoint {
        require(t in 0.0..1.0)
        val u = 1.0 - t
        val a = u * u * u
        val b = 3 * t * u * u
        val c = 3 * t * t * u
        val d = t * t * t
        return ProGeometryPoint(
            a * start.x + b * firstControl.x + c * secondControl.x + d * end.x,
            a * start.y + b * firstControl.y + c * secondControl.y + d * end.y
        )
    }
}

class ProCubicContour(val id: String, val closed: Boolean, nodes: List<ProCubicNode>) {
    init {
        require(validVectorId(id) && nodes.size in 2..ProCubicPath.MAX_NODES)
        require(nodes.map { it.id }.toSet().size == nodes.size)
    }

    val nodes: List<ProCubicNode> = immutableVectorList(nodes)
    val segments: List<ProCubicSegment> = immutableVectorList(List(this.nodes.size - (if (closed) 0 else 1)) { index ->
        val start = this.nodes[index]
        val end = this.nodes[(index + 1) % this.nodes.size]
        ProCubicSegment(start.anchor, start.outgoing ?: start.anchor, end.incoming ?: end.anchor, end.anchor)
    })

    override fun equals(other: Any?): Boolean =
        other is ProCubicContour && id == other.id && closed == other.closed && nodes == other.nodes
    override fun hashCode(): Int = 31 * (31 * id.hashCode() + closed.hashCode()) + nodes.hashCode()
}

/** Alternating on/off lengths in local reference pixels. Phase is in the same units. */
class ProVectorDash(intervalsPx: List<Double>, val phasePx: Double = 0.0) {
    init {
        require(intervalsPx.size in 2..8 && intervalsPx.size % 2 == 0)
        require(intervalsPx.all { it in .25..512.0 })
    }

    val intervalsPx: List<Double> = immutableVectorList(intervalsPx)
    internal val period = this.intervalsPx.sum()

    init {
        require(phasePx >= 0.0 && phasePx < period)
    }

    // A contour can start and end in a partial dash period.
    internal fun fitsPieceBudget(lengthPx: Double, contourCount: Int): Boolean =
        (ceil(lengthPx / period) + 2 * contourCount) * (intervalsPx.size / 2) <= ProCubicPath.MAX_DASH_PIECES

    override fun equals(other: Any?): Boolean =
        other is ProVectorDash && intervalsPx == other.intervalsPx && phasePx.toBits() == other.phasePx.toBits()
    override fun hashCode(): Int = 31 * intervalsPx.hashCode() + phasePx.hashCode()
}

data class ProVectorStroke(
    val argb: Int,
    val widthPx: Double,
    val cap: ProVectorCap = ProVectorCap.BUTT,
    val join: ProVectorJoin = ProVectorJoin.MITER,
    val miterLimit: Double = 4.0,
    val dash: ProVectorDash? = null
) {
    init {
        require(widthPx in .125..256.0 && miterLimit in 1.0..8.0)
    }
}

data class ProVectorStyle(
    val fillArgb: Int? = null,
    val fillRule: ProVectorFillRule = ProVectorFillRule.NONZERO,
    val stroke: ProVectorStroke? = null,
    val gradientFill: ProBackdropGradient? = null
) {
    init { require(fillArgb == null || gradientFill == null) }
    internal val hasFill: Boolean get() = fillArgb != null || gradientFill != null
}

enum class ProCubicBooleanKind { DIFFERENCE, UNION, INTERSECT, XOR }

/** References the editable source contours in operation order. */
data class ProCubicBoolean(
    val kind: ProCubicBooleanKind,
    val firstContourId: String,
    val secondContourId: String
) {
    init {
        require(validVectorId(firstContourId) && validVectorId(secondContourId) && firstContourId != secondContourId)
    }

    internal fun matchesContourOrder(ids: List<String>): Boolean {
        if (ids.size < 2 || firstContourId !in ids) return false
        return if (kind == ProCubicBooleanKind.DIFFERENCE) ids.firstOrNull { it != firstContourId } == secondContourId
        else ids[0] == firstContourId && ids[1] == secondContourId
    }
}

/** One immutable layer-owned path. Geometry, node identities and style remain separately editable. */
class ProCubicPath(
    val id: String,
    val layerId: String,
    val referenceSize: ProPixelSize,
    contours: List<ProCubicContour>,
    val style: ProVectorStyle,
    val booleanOperation: ProCubicBoolean? = null
) {
    init {
        require(validVectorId(id) && validVectorId(layerId) && id != layerId)
        require(referenceSize.edge <= MAX_REFERENCE_EDGE)
        require(contours.size in 1..MAX_CONTOURS && contours.sumOf { it.nodes.size } <= MAX_NODES)
        if (booleanOperation != null) {
            require(contours.size >= 2 && contours.all { it.closed } &&
                contours.sumOf { it.nodes.size } <= MAX_BOOLEAN_NODES)
            require(booleanOperation.matchesContourOrder(contours.map { it.id }))
        }
        val seen = mutableSetOf(id, layerId)
        for (contour in contours) {
            require(seen.add(contour.id) && contour.nodes.all { seen.add(it.id) })
        }
    }

    val contours: List<ProCubicContour> = immutableVectorList(contours)
    internal val hasBooleanGradient: Boolean get() = booleanOperation != null && style.gradientFill != null
    internal val hasBooleanDash: Boolean get() = booleanOperation != null && style.stroke?.dash != null
    internal val hasMultiContourBoolean: Boolean get() = booleanOperation != null && contours.size > 2

    internal val controlBounds: ProGeometryBounds
    internal val controlLengthPx: Double

    init {
        var left = Double.POSITIVE_INFINITY
        var top = Double.POSITIVE_INFINITY
        var right = Double.NEGATIVE_INFINITY
        var bottom = Double.NEGATIVE_INFINITY
        var length = 0.0
        fun distance(a: ProGeometryPoint, b: ProGeometryPoint): Double =
            hypot((b.x - a.x) * referenceSize.width, (b.y - a.y) * referenceSize.height)
        for (contour in this.contours) for (curve in contour.segments) {
            for (point in listOf(curve.start, curve.firstControl, curve.secondControl, curve.end)) {
                left = minOf(left, point.x)
                top = minOf(top, point.y)
                right = maxOf(right, point.x)
                bottom = maxOf(bottom, point.y)
            }
            length += distance(curve.start, curve.firstControl) + distance(curve.firstControl, curve.secondControl) +
                distance(curve.secondControl, curve.end)
        }
        require(length <= MAX_CONTROL_POLYGON_PIXELS)
        style.stroke?.dash?.let { require(it.fitsPieceBudget(length, this.contours.size)) }
        controlBounds = ProGeometryBounds(left, top, right, bottom)
        controlLengthPx = length
    }

    fun replaceNode(target: ProCubicNodeTarget, replacement: ProCubicNode): ProCubicPath? {
        if (replacement.id != target.nodeId) return null
        return editNode(target) { nodes, index -> nodes[index] = replacement }
    }

    fun moveHandle(target: ProCubicNodeTarget, handle: ProCubicHandle, point: ProGeometryPoint?): ProCubicPath? =
        editNode(target) { nodes, index ->
            val node = nodes[index]
            nodes[index] = when (handle) {
                ProCubicHandle.INCOMING -> node.copy(incoming = point)
                ProCubicHandle.OUTGOING -> node.copy(outgoing = point)
            }
        }

    fun insertAfter(target: ProCubicNodeTarget, node: ProCubicNode): ProCubicPath? =
        editNode(target) { nodes, index -> nodes.add(index + 1, node) }

    fun removeNode(target: ProCubicNodeTarget): ProCubicPath? =
        editNode(target) { nodes, index -> nodes.removeAt(index) }

    internal fun canRemoveContour(contourId: String): Boolean {
        if (contours.size <= 1 || contours.none { it.id == contourId }) return false
        val operation = booleanOperation
        if (contours.size > 2 && operation?.kind == ProCubicBooleanKind.DIFFERENCE &&
            operation.firstContourId == contourId) return false
        return !style.hasFill || contours.any { it.id != contourId && it.closed }
    }

    internal fun removeContour(contourId: String): ProCubicPath? {
        if (!canRemoveContour(contourId)) return null
        val survivors = contours.filterNot { it.id == contourId }
        val operation = booleanOperation
        if (operation == null || survivors.size == 1) {
            return construct(survivors, style, booleanOperation = null)
        }
        return combineContours(survivors, operation.kind, operation.firstContourId)
    }

    fun setClosed(contourId: String, closed: Boolean): ProCubicPath? =
        editContour(contourId) { contour -> ProCubicContour(contour.id, closed, contour.nodes) }

    fun withStyle(style: ProVectorStyle): ProCubicPath? = construct(contours, style)

    internal fun withBoolean(kind: ProCubicBooleanKind, keepContourId: String, added: ProCubicContour?): ProCubicPath? =
        combineContours(if (added == null) contours else contours + added, kind, keepContourId)

    private fun combineContours(
        operands: List<ProCubicContour>, kind: ProCubicBooleanKind, keepContourId: String
    ): ProCubicPath? {
        if (operands.size < 2) return null
        val operation = when (kind) {
            ProCubicBooleanKind.DIFFERENCE -> {
                if (operands.none { it.id == keepContourId }) return null
                ProCubicBoolean(kind, keepContourId, operands.first { it.id != keepContourId }.id)
            }
            ProCubicBooleanKind.UNION, ProCubicBooleanKind.INTERSECT, ProCubicBooleanKind.XOR ->
                ProCubicBoolean(kind, operands[0].id, operands[1].id)
        }
        return construct(operands, style, operation)
    }

    internal fun clearBoolean(): ProCubicPath? = construct(contours, style, booleanOperation = null)

    private inline fun editNode(target: ProCubicNodeTarget, edit: (MutableList<ProCubicNode>, Int) -> Unit): ProCubicPath? {
        if (target.pathId != id || target.layerId != layerId) return null
        return editContour(target.contourId) { contour ->
            val index = contour.nodes.indexOfFirst { it.id == target.nodeId }
            if (index < 0) return null
            val nodes = contour.nodes.toMutableList()
            edit(nodes, index)
            ProCubicContour(contour.id, contour.closed, nodes)
        }
    }

    private inline fun editContour(contourId: String, edit: (ProCubicContour) -> ProCubicContour): ProCubicPath? {
        val index = contours.indexOfFirst { it.id == contourId }
        if (index < 0) return null
        return try {
            val amended = contours.toMutableList()
            amended[index] = edit(amended[index])
            construct(amended, style)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun construct(
        contours: List<ProCubicContour>,
        style: ProVectorStyle,
        booleanOperation: ProCubicBoolean? = this.booleanOperation
    ): ProCubicPath? = try {
        ProCubicPath(id, layerId, referenceSize, contours, style, booleanOperation).let { if (it == this) this else it }
    } catch (_: IllegalArgumentException) {
        null
    }

    override fun equals(other: Any?): Boolean = other is ProCubicPath && id == other.id && layerId == other.layerId &&
        referenceSize == other.referenceSize && contours == other.contours && style == other.style &&
        booleanOperation == other.booleanOperation

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + layerId.hashCode()
        result = 31 * result + referenceSize.hashCode()
        result = 31 * result + contours.hashCode()
        result = 31 * result + style.hashCode()
        return if (booleanOperation == null) result else 31 * result + booleanOperation.hashCode()
    }

    companion object {
        const val MAX_CONTOURS = 8
        const val MAX_NODES = 256
        const val MAX_BOOLEAN_NODES = 32
        const val MAX_REFERENCE_EDGE = 16_384
        const val MAX_CONTROL_POLYGON_PIXELS = 262_144.0
        const val MAX_DASH_PIECES = 16_384
    }
}

private fun ProGeometryPoint.inRange(min: Double, max: Double): Boolean = x in min..max && y in min..max

private fun <T> immutableVectorList(items: List<T>): List<T> =
    Collections.unmodifiableList(ArrayList(items))

private fun validVectorId(value: String): Boolean {
    if (value.length != 36) return false
    val uuid = runCatching { UUID.fromString(value) }.getOrNull() ?: return false
    return uuid.toString() == value && (uuid.mostSignificantBits != 0L || uuid.leastSignificantBits != 0L)
}
