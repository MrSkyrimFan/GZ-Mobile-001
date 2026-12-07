package com.greenezone.gzphotoeditor.editor

import org.json.JSONArray
import org.json.JSONObject

internal object ProPaintedMaskAttachmentCodec {
    const val FIELD = "attachment"
    private const val FIXED_PERSPECTIVE = "fixedPerspective"

    fun encode(value: ProPaintedMaskAttachment, allowFixedPerspective: Boolean = false): JSONObject {
        val precision = value.fixedPerspective
        require(precision == null || allowFixedPerspective)
        return JSONObject()
            .put("version", if (precision == null) 1 else 2)
            .put("artboardAspectBits", value.artboardAspect.toRawBits())
            .put("mask", pose(value.mask))
            .apply {
                value.linkedPhoto?.let { put("linkedPhoto", pose(it)) }
                precision?.let { put(FIXED_PERSPECTIVE, ProLayerPrecisionCodec.encode(it)) }
            }
    }

    fun decode(encoded: JSONObject): ProPaintedMaskAttachment = decode(encoded, allowFixedPerspective = false)

    fun decode(encoded: JSONObject, allowFixedPerspective: Boolean): ProPaintedMaskAttachment {
        val version = (encoded.get("version") as Number).toDouble()
        val projected = version == 2.0
        require(version == 1.0 || projected && allowFixedPerspective)
        val hasLink = encoded.has("linkedPhoto")
        val keys = setOf("version", "artboardAspectBits", "mask")
        val schema = when {
            projected -> keys + FIXED_PERSPECTIVE
            hasLink -> keys + "linkedPhoto"
            else -> keys
        }
        require(encoded.keys().asSequence().toSet() == schema)
        return ProPaintedMaskAttachment(
            rawFloat(encoded.get("artboardAspectBits")), readPose(encoded.getJSONArray("mask")),
            if (hasLink) readPose(encoded.getJSONArray("linkedPhoto")) else null,
            if (projected) ProLayerPrecisionCodec.decode(
                encoded.getJSONObject(FIXED_PERSPECTIVE), allowPerspective = true
            ) else null
        )
    }

    private fun pose(value: ProMaskArtboardPose): JSONArray = JSONArray()
        .put(value.x.toRawBits()).put(value.y.toRawBits()).put(value.scale.toRawBits()).put(value.rotationDegrees.toRawBits())

    private fun readPose(encoded: JSONArray): ProMaskArtboardPose {
        require(encoded.length() == 4)
        return ProMaskArtboardPose(rawFloat(encoded.get(0)), rawFloat(encoded.get(1)),
            rawFloat(encoded.get(2)), rawFloat(encoded.get(3)))
    }

    private fun rawFloat(value: Any): Float {
        val number = value as Number
        val bits = number.toInt()
        require(number.toDouble() == bits.toDouble())
        return Float.fromBits(bits)
    }
}
