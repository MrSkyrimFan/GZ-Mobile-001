package com.greenezone.gzphotoeditor.editor

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.hypot

internal data class ProCubicPathWireBudget(
    val pathId: String,
    val contourCount: Int,
    val nodeCount: Int,
    val hasDifference: Boolean = false,
    val hasUnion: Boolean = false,
    val hasOverlap: Boolean = false,
    val hasBooleanGradient: Boolean = false,
    val hasBooleanDash: Boolean = false,
    val hasMultiContourBoolean: Boolean = false
)

/** Versioned native vector payload. The enclosing stream reader checks literal duplicate keys. */
internal object ProCubicPathCodec {
    const val FIELD = "cubicPath"
    private const val VERSION = 1
    private const val GRADIENT_VERSION = 2
    private const val DIFFERENCE_VERSION = 3
    private const val UNION_VERSION = 4
    private const val OVERLAP_VERSION = 5
    private const val BOOLEAN_GRADIENT_VERSION = 6
    private const val BOOLEAN_DASH_VERSION = 7
    private const val MULTI_CONTOUR_BOOLEAN_VERSION = 8

    class InvalidBooleanDashOutline : IllegalArgumentException("Invalid dashed Boolean outline.")

    private fun requireSupportedBooleanDash(path: ProCubicPath, checkActive: () -> Unit = {}) {
        if (path.hasBooleanDash && !ProCubicPathRaster.canBuildOutline(path, checkActive)) {
            throw InvalidBooleanDashOutline()
        }
    }

    private fun wireVersion(path: ProCubicPath): Int {
        if (path.hasMultiContourBoolean) return MULTI_CONTOUR_BOOLEAN_VERSION
        if (path.hasBooleanDash) return BOOLEAN_DASH_VERSION
        if (path.hasBooleanGradient) return BOOLEAN_GRADIENT_VERSION
        return when (path.booleanOperation?.kind) {
            ProCubicBooleanKind.INTERSECT, ProCubicBooleanKind.XOR -> OVERLAP_VERSION
            ProCubicBooleanKind.UNION -> UNION_VERSION
            ProCubicBooleanKind.DIFFERENCE -> DIFFERENCE_VERSION
            null -> if (path.style.gradientFill != null) GRADIENT_VERSION else VERSION
        }
    }

    fun encode(path: ProCubicPath, checkActive: () -> Unit = {}): JSONObject {
        requireSupportedBooleanDash(path, checkActive)
        return JSONObject()
            .put("version", wireVersion(path)).put("id", path.id).put("layer", path.layerId)
            .put("reference", JSONObject().put("width", path.referenceSize.width).put("height", path.referenceSize.height))
            .put("contours", JSONArray().also { contours ->
                for (contour in path.contours) {
                    contours.put(JSONObject().put("id", contour.id).put("closed", contour.closed)
                        .put("nodes", JSONArray().also { nodes ->
                            for (node in contour.nodes) {
                                nodes.put(JSONObject().put("id", node.id).put("anchor", point(node.anchor)).apply {
                                    node.incoming?.let { put("incoming", point(it)) }
                                    node.outgoing?.let { put("outgoing", point(it)) }
                                })
                            }
                        }))
                }
            })
            .put("style", encodeStyle(path.style)).apply {
                path.booleanOperation?.let {
                    if (path.hasBooleanGradient || path.hasBooleanDash || path.hasMultiContourBoolean) {
                        put("boolean", taggedOperation(it))
                    } else when (it.kind) {
                        ProCubicBooleanKind.DIFFERENCE ->
                            put("difference", JSONObject().put("keep", it.firstContourId).put("cut", it.secondContourId))
                        ProCubicBooleanKind.UNION ->
                            put("union", JSONObject().put("first", it.firstContourId).put("second", it.secondContourId))
                        ProCubicBooleanKind.INTERSECT, ProCubicBooleanKind.XOR ->
                            put("overlap", taggedOperation(it))
                    }
                }
            }
    }

    private fun taggedOperation(operation: ProCubicBoolean): JSONObject =
        JSONObject().put("kind", operation.kind.name)
            .put("first", operation.firstContourId).put("second", operation.secondContourId)

    /** Reserve the document's aggregate contour/node limit before constructing any path lists. */
    fun validateBudget(
        json: JSONObject,
        expectedLayerId: String,
        allowGradientFill: Boolean = false,
        allowDifference: Boolean = false,
        allowUnion: Boolean = false,
        allowOverlap: Boolean = false,
        allowBooleanGradient: Boolean = false,
        allowBooleanDash: Boolean = false,
        allowMultiContourBoolean: Boolean = false
    ): ProCubicPathWireBudget = preflight(
        json, expectedLayerId, allowGradientFill, allowDifference, allowUnion, allowOverlap, allowBooleanGradient,
        allowBooleanDash, allowMultiContourBoolean
    ).budget

    fun decode(
        json: JSONObject,
        expectedLayerId: String,
        allowGradientFill: Boolean = false,
        allowDifference: Boolean = false,
        allowUnion: Boolean = false,
        allowOverlap: Boolean = false,
        allowBooleanGradient: Boolean = false,
        allowBooleanDash: Boolean = false,
        allowMultiContourBoolean: Boolean = false
    ): ProCubicPath {
        val checked = preflight(
            json, expectedLayerId, allowGradientFill, allowDifference, allowUnion, allowOverlap, allowBooleanGradient,
            allowBooleanDash, allowMultiContourBoolean
        )
        val path = ProCubicPath(checked.budget.pathId, expectedLayerId, checked.size,
            List(checked.budget.contourCount) { index ->
                val contour = checked.contours.item<JSONObject>(index)
                val nodes = contour.field<JSONArray>("nodes")
                ProCubicContour(contour.field("id"), contour.field("closed"), List(nodes.length()) { node ->
                    readNode(nodes.item<JSONObject>(node))
                })
            }, checked.style, checked.booleanOperation)
        requireSupportedBooleanDash(path)
        return path
    }

    private data class Checked(
        val budget: ProCubicPathWireBudget,
        val size: ProPixelSize,
        val contours: JSONArray,
        val style: ProVectorStyle,
        val booleanOperation: ProCubicBoolean?
    )

    private fun preflight(
        json: JSONObject,
        expectedLayerId: String,
        allowGradientFill: Boolean,
        allowDifference: Boolean,
        allowUnion: Boolean,
        allowOverlap: Boolean,
        allowBooleanGradient: Boolean,
        allowBooleanDash: Boolean,
        allowMultiContourBoolean: Boolean
    ): Checked {
        val version = exactInteger(json.field("version"), VERSION..MULTI_CONTOUR_BOOLEAN_VERSION)
        require(version != GRADIENT_VERSION || allowGradientFill)
        require(version != DIFFERENCE_VERSION || allowDifference)
        require(version != UNION_VERSION || allowUnion)
        require(version != OVERLAP_VERSION || allowOverlap)
        require(version != BOOLEAN_GRADIENT_VERSION || allowBooleanGradient)
        require(version != BOOLEAN_DASH_VERSION || allowBooleanDash)
        val multiContourBoolean = version == MULTI_CONTOUR_BOOLEAN_VERSION
        require(!multiContourBoolean || allowMultiContourBoolean)
        require(json.length() == if (version >= DIFFERENCE_VERSION) 7 else 6)
        val booleanOperation = when (version) {
            DIFFERENCE_VERSION -> {
                val record = json.field<JSONObject>("difference")
                require(record.length() == 2)
                ProCubicBoolean(ProCubicBooleanKind.DIFFERENCE, wireId(record.field("keep")), wireId(record.field("cut")))
            }
            UNION_VERSION -> {
                val record = json.field<JSONObject>("union")
                require(record.length() == 2)
                ProCubicBoolean(ProCubicBooleanKind.UNION, wireId(record.field("first")), wireId(record.field("second")))
            }
            OVERLAP_VERSION -> {
                val record = json.field<JSONObject>("overlap")
                require(record.length() == 3)
                val kind = when (record.field<String>("kind")) {
                    ProCubicBooleanKind.INTERSECT.name -> ProCubicBooleanKind.INTERSECT
                    ProCubicBooleanKind.XOR.name -> ProCubicBooleanKind.XOR
                    else -> throw IllegalArgumentException("Unknown cubic overlap operation.")
                }
                ProCubicBoolean(kind, wireId(record.field("first")), wireId(record.field("second")))
            }
            BOOLEAN_GRADIENT_VERSION, BOOLEAN_DASH_VERSION, MULTI_CONTOUR_BOOLEAN_VERSION -> {
                val record = json.field<JSONObject>("boolean")
                require(record.length() == 3)
                ProCubicBoolean(ProCubicBooleanKind.valueOf(record.field("kind")),
                    wireId(record.field("first")), wireId(record.field("second")))
            }
            else -> null
        }
        val id = wireId(json.field("id"))
        val layer = wireId(json.field("layer"))
        require(layer == expectedLayerId && layer != id)
        val reference = json.field<JSONObject>("reference")
        require(reference.length() == 2)
        val dimensions = 1..ProCubicPath.MAX_REFERENCE_EDGE
        val size = ProPixelSize(exactInteger(reference.field("width"), dimensions),
            exactInteger(reference.field("height"), dimensions))
        val encodedStyle = json.field<JSONObject>("style")
        val needsGradient = version == GRADIENT_VERSION || version == BOOLEAN_GRADIENT_VERSION ||
            ((version == BOOLEAN_DASH_VERSION || multiContourBoolean) && encodedStyle.has("gradient"))
        val style = readStyle(encodedStyle, needsGradient)
        val contours = json.field<JSONArray>("contours")
        require(contours.length() in 1..ProCubicPath.MAX_CONTOURS)
        var count = 0
        for (index in 0 until contours.length()) {
            val contour = contours.item<JSONObject>(index)
            require(contour.length() == 3)
            val nodes = contour.field<JSONArray>("nodes")
            require(nodes.length() in 2..ProCubicPath.MAX_NODES)
            count += nodes.length()
            require(count <= ProCubicPath.MAX_NODES)
        }

        if (booleanOperation != null) {
            require(count <= ProCubicPath.MAX_BOOLEAN_NODES)
            if (multiContourBoolean) require(contours.length() >= 3)
            else {
                require(contours.length() == 2)
                require((style.stroke?.dash != null) == (version == BOOLEAN_DASH_VERSION))
            }
        }
        val used = mutableSetOf(id, layer)
        val contourOrder = ArrayList<String>(contours.length())
        var controlLength = 0.0
        fun distance(a: ProGeometryPoint, b: ProGeometryPoint): Double =
            hypot((b.x - a.x) * size.width, (b.y - a.y) * size.height)
        fun addCurve(start: ProCubicNode, end: ProCubicNode) {
            val a = start.outgoing ?: start.anchor
            val b = end.incoming ?: end.anchor
            controlLength += distance(start.anchor, a) + distance(a, b) + distance(b, end.anchor)
            require(controlLength <= ProCubicPath.MAX_CONTROL_POLYGON_PIXELS)
        }

        for (index in 0 until contours.length()) {
            val contour = contours.item<JSONObject>(index)
            val contourId = wireId(contour.field("id"))
            require(used.add(contourId))
            val closed = contour.field<Boolean>("closed")
            contourOrder.add(contourId)
            if (booleanOperation != null) require(closed)
            val nodes = contour.field<JSONArray>("nodes")
            val first = readNode(nodes.item<JSONObject>(0))
            require(used.add(first.id))
            var previous = first
            for (nodeIndex in 1 until nodes.length()) {
                val current = readNode(nodes.item<JSONObject>(nodeIndex))
                require(used.add(current.id))
                addCurve(previous, current)
                previous = current
            }
            if (closed) addCurve(previous, first)
        }
        if (booleanOperation != null) require(booleanOperation.matchesContourOrder(contourOrder))
        style.stroke?.dash?.let { require(it.fitsPieceBudget(controlLength, contours.length())) }
        val budget = ProCubicPathWireBudget(id, contours.length(), count,
            hasDifference = version == DIFFERENCE_VERSION,
            hasUnion = version == UNION_VERSION,
            hasOverlap = version == OVERLAP_VERSION,
            hasBooleanGradient = version == BOOLEAN_GRADIENT_VERSION || (multiContourBoolean && style.gradientFill != null),
            hasBooleanDash = version == BOOLEAN_DASH_VERSION || (multiContourBoolean && style.stroke?.dash != null),
            hasMultiContourBoolean = multiContourBoolean)
        return Checked(budget, size, contours, style, booleanOperation)
    }

    private fun readNode(json: JSONObject): ProCubicNode {
        val incoming = if (json.has("incoming")) readPoint(json.field("incoming")) else null
        val outgoing = if (json.has("outgoing")) readPoint(json.field("outgoing")) else null
        require(json.length() == 2 + (if (incoming == null) 0 else 1) + (if (outgoing == null) 0 else 1))
        return ProCubicNode(wireId(json.field("id")), readPoint(json.field("anchor")), incoming, outgoing)
    }

    private fun encodeStyle(style: ProVectorStyle): JSONObject = JSONObject()
        .put("fillRule", style.fillRule.name).apply {
            style.fillArgb?.let { put("fill", it) }
            style.gradientFill?.let { gradient ->
                put("gradient", JSONObject().put("startArgb", gradient.startArgb).put("endArgb", gradient.endArgb)
                    .put("angle", gradient.angleDegrees))
            }
            style.stroke?.let { stroke ->
                put("stroke", JSONObject().put("argb", stroke.argb).put("width", bits(stroke.widthPx))
                    .put("cap", stroke.cap.name).put("join", stroke.join.name).put("miter", bits(stroke.miterLimit))
                    .apply {
                        stroke.dash?.let { dash ->
                            put("dash", JSONObject().put("phase", bits(dash.phasePx))
                                .put("intervals", JSONArray().also { encoded ->
                                    for (distance in dash.intervalsPx) encoded.put(bits(distance))
                                }))
                        }
                    })
            }
        }

    private fun readStyle(json: JSONObject, needsGradient: Boolean): ProVectorStyle {
        val fill = if (json.has("fill")) exactInteger(json.field("fill"), Int.MIN_VALUE..Int.MAX_VALUE) else null
        val stroke = if (json.has("stroke")) readStroke(json.field("stroke")) else null
        require(json.has("gradient") == needsGradient && (fill == null || !needsGradient))
        val gradient = if (needsGradient) {
            val encoded = json.field<JSONObject>("gradient")
            require(encoded.length() == 3)
            val colors = Int.MIN_VALUE..Int.MAX_VALUE
            ProBackdropGradient(exactInteger(encoded.field("startArgb"), colors),
                exactInteger(encoded.field("endArgb"), colors), exactInteger(encoded.field("angle"), 0..359))
        } else null
        require(json.length() == 1 + (if (fill == null) 0 else 1) + (if (stroke == null) 0 else 1) +
            (if (gradient == null) 0 else 1))
        return ProVectorStyle(fill, ProVectorFillRule.valueOf(json.field("fillRule")), stroke, gradient)
    }

    private fun readStroke(json: JSONObject): ProVectorStroke {
        val dash = if (json.has("dash")) {
            val encoded = json.field<JSONObject>("dash")
            require(encoded.length() == 2)
            val intervals = encoded.field<JSONArray>("intervals")
            require(intervals.length() in 2..8 && intervals.length() % 2 == 0)
            ProVectorDash(List(intervals.length()) { readBits(intervals.item(it)) }, readBits(encoded.field("phase")))
        } else null
        require(json.length() == (if (dash == null) 5 else 6))
        return ProVectorStroke(
            exactInteger(json.field("argb"), Int.MIN_VALUE..Int.MAX_VALUE), readBits(json.field("width")),
            ProVectorCap.valueOf(json.field("cap")), ProVectorJoin.valueOf(json.field("join")),
            readBits(json.field("miter")), dash
        )
    }

    private fun exactInteger(value: Number, range: IntRange): Int {
        val integral = value.toInt()
        require(integral in range && value.toDouble() == integral.toDouble())
        return integral
    }

    private fun readPoint(encoded: JSONArray): ProGeometryPoint {
        require(encoded.length() == 2)
        return ProGeometryPoint(readBits(encoded.item(0)), readBits(encoded.item(1)))
    }

    private fun point(value: ProGeometryPoint): JSONArray =
        JSONArray().put(bits(value.x)).put(bits(value.y))

    private fun bits(value: Double): String = java.lang.Long.toHexString(value.toBits()).padStart(16, '0')

    private fun readBits(raw: String): Double {
        require(raw.length == 16 && raw.all { it in '0'..'9' || it in 'a'..'f' })
        return Double.fromBits(java.lang.Long.parseUnsignedLong(raw, 16)).also { require(it.isFinite()) }
    }

    private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private fun wireId(value: String): String = value.also {
        require(it != "00000000-0000-0000-0000-000000000000" && uuid.matches(it))
    }

    private inline fun <reified T : Any> JSONObject.field(name: String): T =
        requireNotNull(opt(name) as? T) { "Invalid cubic path field: $name" }

    private inline fun <reified T : Any> JSONArray.item(index: Int): T =
        requireNotNull(opt(index) as? T) { "Invalid cubic path array item: $index" }
}
