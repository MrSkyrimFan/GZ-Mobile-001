package com.greenezone.gzphotoeditor.editor

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject

/** Numeric stroke wire shared by photo, group and filter masks. */
internal object ProMaskStrokeCodec {
    private const val OPACITY = "strokeOpacity"
    private const val PRESSURE = "pressure"
    private const val FLOW = "strokeFlow"

    fun hasFlow(strokes: JSONArray): Boolean = (0 until strokes.length()).any { index ->
        strokes.optJSONObject(index)?.has(FLOW) == true
    }

    fun hasPressure(strokes: JSONArray): Boolean = (0 until strokes.length()).any { index ->
        strokes.optJSONObject(index)?.has(PRESSURE) == true
    }

    fun hasOpacity(strokes: JSONArray): Boolean = (0 until strokes.length()).any { index ->
        strokes.optJSONObject(index)?.has(OPACITY) == true
    }

    fun encode(
        coverage: ProMaskCoverage, allowOpacity: Boolean = false, allowPressure: Boolean = false,
        allowFlow: Boolean = false
    ): JSONArray = JSONArray().also { strokes ->
        coverage.strokes.forEach { stroke ->
            strokes.put(JSONObject().put("radius", stroke.radius.toDouble()).put("target", stroke.target)
                .put("hardness", stroke.hardness.toDouble()).put("points", JSONArray().also { points ->
                    stroke.points.forEach { point ->
                        points.put(JSONArray().put(point.x.toDouble()).put(point.y.toDouble()))
                    }
                }).apply {
                    if (stroke.opacityPercent != 100) {
                        require(allowOpacity)
                        put(OPACITY, stroke.opacityPercent)
                    }
                    stroke.pressureSamples?.let { pressure ->
                        require(allowPressure)
                        put(PRESSURE, Base64.encodeToString(ByteArray(pressure.size) { pressure[it].toByte() }, Base64.NO_WRAP))
                    }
                    stroke.flowPercent?.let {
                        require(allowFlow)
                        put(FLOW, it)
                    }
                })
        }
    }

    /** Counts validated raw stroke lists before allocating any typed strokes or points. */
    fun validateBudget(
        strokes: JSONArray, strictFields: Boolean = false, allowOpacity: Boolean = false,
        allowPressure: Boolean = false, allowFlow: Boolean = false
    ): Int {
        require(strokes.length() <= ProMaskCoverage.MAX_STROKES)
        var total = 0
        for (index in 0 until strokes.length()) {
            val stroke = strokes.item<JSONObject>(index)
            val hasOpacity = stroke.has(OPACITY)
            if (hasOpacity) {
                require(allowOpacity)
                exactInteger(stroke.field(OPACITY), 1L..99L)
            }
            val hasPressure = stroke.has(PRESSURE)
            val hasFlow = stroke.has(FLOW)
            if (hasFlow) {
                require(allowFlow)
                exactInteger(stroke.field(FLOW), 1L..100L)
            }
            if (strictFields || hasOpacity || hasPressure || hasFlow) {
                val fields = 4 + (if (hasOpacity) 1 else 0) + (if (hasPressure) 1 else 0) + (if (hasFlow) 1 else 0)
                require(stroke.length() == fields)
            }
            val count = stroke.field<JSONArray>("points").length()
            require(count in 1..ProMaskCoverage.MAX_POINTS_PER_STROKE)
            if (hasPressure) {
                require(allowPressure)
                readPressure(stroke.field(PRESSURE), count)
            }
            total += count
            require(total <= ProMaskCoverage.MAX_POINTS)
        }
        return total
    }

    fun decode(
        strokes: JSONArray, strictFields: Boolean = false, allowOpacity: Boolean = false,
        allowPressure: Boolean = false, allowFlow: Boolean = false
    ): ProMaskCoverage {
        validateBudget(strokes, strictFields, allowOpacity, allowPressure, allowFlow)
        return ProMaskCoverage(List(strokes.length()) { index ->
            val stroke = strokes.item<JSONObject>(index)
            val encodedPoints = stroke.field<JSONArray>("points")
            val points = List(encodedPoints.length()) { pointIndex ->
                val point = encodedPoints.item<JSONArray>(pointIndex)
                require(point.length() == 2)
                ProMaskPoint(unitFraction(point.item(0)), unitFraction(point.item(1)))
            }
            ProMaskStroke(points, unitFraction(stroke.field("radius")),
                exactInteger(stroke.field("target"), 0L..255L).toInt(), unitFraction(stroke.field("hardness")),
                if (stroke.has(OPACITY)) exactInteger(stroke.field(OPACITY), 1L..99L).toInt() else 100,
                if (stroke.has(PRESSURE)) readPressure(stroke.field(PRESSURE), points.size).map { it.toInt() and 255 }
                else null,
                flowPercent = if (stroke.has(FLOW)) exactInteger(stroke.field(FLOW), 1L..100L).toInt() else null)
        })
    }

    private fun readPressure(encoded: String, count: Int): ByteArray {
        require(encoded.length == (count + 2) / 3 * 4)
        val decoded = Base64.decode(encoded, Base64.NO_WRAP)
        require(decoded.size == count && Base64.encodeToString(decoded, Base64.NO_WRAP) == encoded &&
            decoded.any { it != 0.toByte() } && decoded.any { it != 0xff.toByte() })
        return decoded
    }

    private fun unitFraction(value: Number): Float {
        val number = value.toDouble()
        require(number in 0.0..1.0)
        return number.toFloat()
    }
}

/** Versioned group record with independent flags and optional authoring operations. */
internal object ProGroupMaskCodec {
    private const val REFINED_WIRE_VERSION = 2
    private const val PRESSURED_WIRE_VERSION = 3
    private const val FLOW_WIRE_VERSION = 4
    private const val PIXEL_BASE_WIRE_VERSION = 5
    private const val PLACEMENT_WIRE_VERSION = 6
    private const val SCALE_WIRE_VERSION = 7
    private const val ROTATION_WIRE_VERSION = 8
    private const val CANVAS_EXTENT_WIRE_VERSION = 9
    private const val EFFECT_OPACITY_WIRE_VERSION = 10
    private const val EFFECT = "effect"
    private const val CANVAS_EXTENT = "canvasExtent"
    private const val PIXEL_BASE = "pixelBase"
    private const val PLACEMENT = "placement"

    private fun wireVersion(
        refined: Boolean, pressured: Boolean, flow: Boolean, pixelBase: Boolean, placement: ProGroupMaskPlacement,
        effectOwned: Boolean = false
    ): Int = when {
        effectOwned -> EFFECT_OPACITY_WIRE_VERSION
        placement.canvasExtent != null -> CANVAS_EXTENT_WIRE_VERSION
        placement.isRotated -> ROTATION_WIRE_VERSION
        placement.isScaled -> SCALE_WIRE_VERSION
        !placement.isDefault -> PLACEMENT_WIRE_VERSION
        pixelBase -> PIXEL_BASE_WIRE_VERSION
        flow -> FLOW_WIRE_VERSION
        pressured -> PRESSURED_WIRE_VERSION
        refined -> REFINED_WIRE_VERSION
        else -> ProGroupMask.VERSION
    }

    fun encode(mask: ProGroupMask): JSONObject = encode(mask, expectedEffectId = null)

    fun encode(mask: ProGroupMask, expectedEffectId: String?): JSONObject {
        require(mask.effectId == null || mask.effectId == expectedEffectId)
        return JSONObject()
            .put("version", wireVersion(mask.selection?.refinement != null, mask.hasPressure, mask.hasFlow,
                mask.pixelBase != null, mask.placement, effectOwned = mask.effectId != null))
            .put("id", mask.id).put("group", mask.groupId)
            .put("artboard", JSONObject().put("width", mask.artboard.width).put("height", mask.artboard.height))
            .put("enabled", mask.enabled).put("density", mask.density).put("inverted", mask.inverted)
            .put("strokes", ProMaskStrokeCodec.encode(mask.coverage, allowOpacity = mask.effectId != null,
                allowPressure = mask.hasPressure, allowFlow = mask.hasFlow))
            .apply {
                mask.effectId?.let { put(EFFECT, it) }
                if (!mask.placement.isDefault) {
                    put(PLACEMENT, JSONObject().put("x", mask.placement.x).put("y", mask.placement.y)
                        .put("linked", mask.placement.linked).apply {
                            if (mask.placement.isScaled) put("scalePercent", mask.placement.scalePercent)
                            if (mask.placement.isRotated) put("rotationHundredths", mask.placement.rotationHundredths)
                            mask.placement.canvasExtent?.let { extent ->
                                put(CANVAS_EXTENT, JSONObject()
                                    .put("referenceWidth", extent.reference.width).put("referenceHeight", extent.reference.height)
                                    .put("canvasWidth", extent.canvas.width).put("canvasHeight", extent.canvas.height))
                            }
                        })
                }
                mask.pixelBase?.let { base ->
                    put(PIXEL_BASE, JSONObject().put("left", base.left).put("top", base.top)
                        .put("width", base.plane.size.width).put("height", base.plane.size.height)
                        .put("plane", ProImportedPixelMaskCodec.encode(base.plane)))
                }
                mask.selection?.let { selection ->
                    put("operations", ProCompoundMaskCodec.encodeOperations(selection))
                    selection.refinement?.let { put(ProAuthoredRefinementCodec.FIELD, ProAuthoredRefinementCodec.encode(it)) }
                }
            }
    }

    private fun artboard(json: JSONObject): ProPixelSize {
        val size = json.field<JSONObject>("artboard")
        require(size.length() == 2)
        val sizes = 1L..Int.MAX_VALUE.toLong()
        return ProPixelSize(exactInteger(size.field("width"), sizes).toInt(),
            exactInteger(size.field("height"), sizes).toInt())
    }

    private data class PixelBaseRecord(val left: Int, val top: Int, val size: ProPixelSize, val plane: JSONObject)

    private fun pixelBaseRecord(json: JSONObject, artboard: ProPixelSize): PixelBaseRecord {
        val field = json.field<JSONObject>(PIXEL_BASE)
        require(field.length() == 5 && !json.has("operations") && !json.has(ProAuthoredRefinementCodec.FIELD))
        val left = exactInteger(field.field("left"), 0L until artboard.width.toLong()).toInt()
        val top = exactInteger(field.field("top"), 0L until artboard.height.toLong()).toInt()
        val width = exactInteger(field.field("width"), 1L..(artboard.width - left).toLong()).toInt()
        val height = exactInteger(field.field("height"), 1L..(artboard.height - top).toLong()).toInt()
        return PixelBaseRecord(left, top, ProPixelSize(width, height), field.field("plane"))
    }

    private fun readPlacement(
        json: JSONObject, allowPlacement: Boolean, allowScale: Boolean, allowRotation: Boolean,
        allowCanvasExtent: Boolean
    ): ProGroupMaskPlacement {
        if (!json.has(PLACEMENT)) return ProGroupMaskPlacement()
        require(allowPlacement)
        val value = json.field<JSONObject>(PLACEMENT)
        val hasScale = value.has("scalePercent")
        val hasRotation = value.has("rotationHundredths")
        val hasCanvasExtent = value.has(CANVAS_EXTENT)
        require(value.length() == 3 + (if (hasScale) 1 else 0) + (if (hasRotation) 1 else 0) +
            (if (hasCanvasExtent) 1 else 0))
        val scale = if (hasScale) {
            require(allowScale)
            exactInteger(value.field("scalePercent"),
                ProGroupMaskPlacement.MIN_SCALE_PERCENT.toLong()..ProGroupMaskPlacement.MAX_SCALE_PERCENT.toLong()
            ).toInt().also { require(it != ProGroupMaskPlacement.DEFAULT_SCALE_PERCENT) }
        } else ProGroupMaskPlacement.DEFAULT_SCALE_PERCENT
        val rotation = if (hasRotation) {
            require(allowRotation)
            exactInteger(value.field("rotationHundredths"),
                ProGroupMaskPlacement.MIN_ROTATION_HUNDREDTHS.toLong()..ProGroupMaskPlacement.MAX_ROTATION_HUNDREDTHS.toLong()
            ).toInt().also { require(it != 0) }
        } else 0
        val extent = if (hasCanvasExtent) {
            require(allowCanvasExtent)
            val sizes = value.field<JSONObject>(CANVAS_EXTENT)
            require(sizes.length() == 4)
            fun edge(key: String) = exactInteger(sizes.field(key), 1L..ProMath.MAX_EXPORT_EDGE.toLong()).toInt()
            ProGroupMaskCanvasExtent(
                ProPixelSize(edge("referenceWidth"), edge("referenceHeight")),
                ProPixelSize(edge("canvasWidth"), edge("canvasHeight"))
            )
        } else null
        return ProGroupMaskPlacement(value.field<Number>("x").toDouble(), value.field<Number>("y").toDouble(),
            value.field("linked"), scale, rotation, extent).also { require(!it.isDefault) }
    }

    /** Accounts for alpha before any group plane is decoded or allocated. */
    fun pixelBaseBudget(
        json: JSONObject, allowed: Boolean, allowPlacement: Boolean = false, allowScale: Boolean = false,
        allowRotation: Boolean = false, allowCanvasExtent: Boolean = false
    ): Long {
        if (!json.has(PIXEL_BASE)) return 0
        require(allowed)
        val placement = readPlacement(json, allowPlacement, allowScale, allowRotation, allowCanvasExtent)
        val version = wireVersion(false, false, false, true, placement).toLong()
        exactInteger(json.field("version"), version..version)
        val record = pixelBaseRecord(json, artboard(json))
        return ProImportedPixelMaskCodec.validateBudget(record.plane, record.size)
    }

    fun decode(
        json: JSONObject, expectedGroupId: String? = null, allowRefinement: Boolean = false,
        allowPressure: Boolean = false, allowFlow: Boolean = false, allowPixelBase: Boolean = false,
        allowInversion: Boolean = false, allowRefinedInversion: Boolean = false, allowGroup: Boolean = false, allowCoverage: Boolean = false,
        allowExtendedCoverage: Boolean = false, allowCoverageFeather: Boolean = false,
        allowCoverageGrowShrink: Boolean = false, allowPlacement: Boolean = false, allowScale: Boolean = false,
        allowRotation: Boolean = false, allowCanvasExtent: Boolean = false,
        allowEffectOpacity: Boolean = false, expectedEffectId: String? = null
    ): ProGroupMask {
        val refinement = ProAuthoredRefinementCodec.optional(json, allowRefinement)
        val hasOperations = json.has("operations")
        val hasPixelBase = json.has(PIXEL_BASE)
        val hasPlacement = json.has(PLACEMENT)
        val hasEffect = json.has(EFFECT)
        val effectId = if (hasEffect) json.field<String>(EFFECT).also {
            require(allowEffectOpacity && expectedEffectId == it)
        } else null
        val placement = readPlacement(json, allowPlacement, allowScale, allowRotation, allowCanvasExtent)
        require(refinement == null || hasOperations)
        require(!hasPixelBase || allowPixelBase)
        require(json.length() == 8 + (if (hasOperations) 1 else 0) +
            (if (refinement != null) 1 else 0) + (if (hasPixelBase) 1 else 0) + (if (hasPlacement) 1 else 0) +
            (if (hasEffect) 1 else 0))
        val strokes = json.field<JSONArray>("strokes")
        val pressured = ProMaskStrokeCodec.hasPressure(strokes)
        val flow = ProMaskStrokeCodec.hasFlow(strokes)
        require((!pressured || allowPressure) && (!flow || allowFlow))
        val version = wireVersion(refinement != null, pressured, flow, hasPixelBase, placement,
            effectOwned = hasEffect).toLong()
        exactInteger(json.field("version"), version..version)
        val owner = json.field<String>("group")
        require(expectedGroupId == null || expectedGroupId == owner) { "Group-mask owner does not match" }
        val metadata = ProGroupMask(
            id = json.field("id"), groupId = owner, artboard = artboard(json),
            enabled = json.field("enabled"),
            density = exactInteger(json.field("density"), 0L..255L).toInt(),
            inverted = json.field("inverted"), placement = placement, effectId = effectId
        )
        val operations = if (hasOperations) json.field<JSONArray>("operations") else null
        ProMaskStrokeCodec.validateBudget(strokes, strictFields = true, allowOpacity = hasEffect,
            allowPressure = pressured, allowFlow = flow)
        operations?.let {
            ProCompoundMaskCodec.validateOperationBudget(it, allowInversion, allowRefinedInversion, allowGroup, allowCoverage, allowExtendedCoverage, allowCoverageFeather, allowCoverageGrowShrink)
        }
        val pixelBase = if (hasPixelBase) pixelBaseRecord(json, metadata.artboard).let {
            ProGroupMaskPixelBase(it.left, it.top, ProImportedPixelMaskCodec.decodeAfterPreflight(it.plane, it.size))
        } else null
        return metadata.copy(
            selection = operations?.let {
                ProCompoundMaskCodec.decodeOperations(it, refinement, allowInversion, allowRefinedInversion, allowGroup, allowCoverage, allowExtendedCoverage, allowCoverageFeather, allowCoverageGrowShrink)
            },
            coverage = ProMaskStrokeCodec.decode(strokes, strictFields = true, allowOpacity = hasEffect,
                allowPressure = pressured, allowFlow = flow),
            pixelBase = pixelBase
        )
    }
}

private fun exactInteger(number: Number, allowed: LongRange): Long {
    val integer = number.toLong()
    require(integer in allowed && number.toDouble() == integer.toDouble())
    return integer
}

private inline fun <reified T : Any> JSONObject.field(name: String): T =
    requireNotNull(opt(name) as? T) { "Invalid mask field: $name" }

private inline fun <reified T : Any> JSONArray.item(index: Int): T =
    requireNotNull(opt(index) as? T) { "Invalid mask array entry: $index" }
