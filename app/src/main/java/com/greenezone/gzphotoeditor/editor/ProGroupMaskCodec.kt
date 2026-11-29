package com.greenezone.gzphotoeditor.editor

import org.json.JSONArray
import org.json.JSONObject

/** Numeric stroke wire shared with painted-mask v9. The older reader accepts extra fields. */
internal object ProMaskStrokeCodec {
    fun encode(coverage: ProMaskCoverage): JSONArray = JSONArray().also { strokes ->
        coverage.strokes.forEach { stroke ->
            strokes.put(JSONObject().put("radius", stroke.radius.toDouble()).put("target", stroke.target)
                .put("hardness", stroke.hardness.toDouble()).put("points", JSONArray().also { points ->
                    stroke.points.forEach { point ->
                        points.put(JSONArray().put(point.x.toDouble()).put(point.y.toDouble()))
                    }
                }))
        }
    }

    /** Counts validated raw stroke lists before allocating any typed strokes or points. */
    fun validateBudget(strokes: JSONArray, strictFields: Boolean = false): Int {
        require(strokes.length() <= ProMaskCoverage.MAX_STROKES)
        var total = 0
        for (index in 0 until strokes.length()) {
            val stroke = strokes.item<JSONObject>(index)
            if (strictFields) require(stroke.length() == 4)
            val count = stroke.field<JSONArray>("points").length()
            require(count in 1..ProMaskCoverage.MAX_POINTS_PER_STROKE)
            total += count
            require(total <= ProMaskCoverage.MAX_POINTS)
        }
        return total
    }

    fun decode(strokes: JSONArray, strictFields: Boolean = false): ProMaskCoverage {
        validateBudget(strokes, strictFields)
        return ProMaskCoverage(List(strokes.length()) { index ->
            val stroke = strokes.item<JSONObject>(index)
            val encodedPoints = stroke.field<JSONArray>("points")
            val points = List(encodedPoints.length()) { pointIndex ->
                val point = encodedPoints.item<JSONArray>(pointIndex)
                require(point.length() == 2)
                ProMaskPoint(unitFraction(point.item(0)), unitFraction(point.item(1)))
            }
            ProMaskStroke(points, unitFraction(stroke.field("radius")),
                exactInteger(stroke.field("target"), 0L..255L).toInt(), unitFraction(stroke.field("hardness")))
        })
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

    fun encode(mask: ProGroupMask): JSONObject = JSONObject()
        .put("version", if (mask.selection?.refinement != null) REFINED_WIRE_VERSION else mask.version).put("id", mask.id).put("group", mask.groupId)
        .put("artboard", JSONObject().put("width", mask.artboard.width).put("height", mask.artboard.height))
        .put("enabled", mask.enabled).put("density", mask.density).put("inverted", mask.inverted)
        .put("strokes", ProMaskStrokeCodec.encode(mask.coverage))
        .apply {
            mask.selection?.let { selection ->
                put("operations", ProCompoundMaskCodec.encodeOperations(selection))
                selection.refinement?.let { put(ProAuthoredRefinementCodec.FIELD, ProAuthoredRefinementCodec.encode(it)) }
            }
        }

    fun decode(json: JSONObject, expectedGroupId: String? = null, allowRefinement: Boolean = false): ProGroupMask {
        val refinement = ProAuthoredRefinementCodec.optional(json, allowRefinement)
        val hasOperations = json.has("operations")
        require(refinement == null || hasOperations)
        require(json.length() == 8 + (if (hasOperations) 1 else 0) + (if (refinement != null) 1 else 0))
        val version = (if (refinement != null) REFINED_WIRE_VERSION else ProGroupMask.VERSION).toLong()
        exactInteger(json.field("version"), version..version)
        val owner = json.field<String>("group")
        require(expectedGroupId == null || expectedGroupId == owner) { "Group-mask owner does not match" }
        val size = json.field<JSONObject>("artboard")
        require(size.length() == 2)
        val sizes = 1L..Int.MAX_VALUE.toLong()
        val metadata = ProGroupMask(
            id = json.field("id"), groupId = owner,
            artboard = ProPixelSize(exactInteger(size.field("width"), sizes).toInt(),
                exactInteger(size.field("height"), sizes).toInt()),
            enabled = json.field("enabled"),
            density = exactInteger(json.field("density"), 0L..255L).toInt(),
            inverted = json.field("inverted")
        )

        val strokes = json.field<JSONArray>("strokes")
        val operations = if (json.has("operations")) json.field<JSONArray>("operations") else null
        ProMaskStrokeCodec.validateBudget(strokes, strictFields = true)
        operations?.let(ProCompoundMaskCodec::validateOperationBudget)
        return metadata.copy(
            selection = operations?.let { ProCompoundMaskCodec.decodeOperations(it, refinement) },
            coverage = ProMaskStrokeCodec.decode(strokes, strictFields = true)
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
