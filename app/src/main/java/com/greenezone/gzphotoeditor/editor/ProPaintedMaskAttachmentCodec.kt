package com.greenezone.gzphotoeditor.editor

import org.json.JSONArray
import org.json.JSONObject

internal object ProPaintedMaskAttachmentCodec {
    const val FIELD = "attachment"

    fun encode(value: ProPaintedMaskAttachment): JSONObject = JSONObject()
        .put("version", 1)
        .put("artboardAspectBits", value.artboardAspect.toRawBits())
        .put("mask", pose(value.mask))
        .apply { value.linkedPhoto?.let { put("linkedPhoto", pose(it)) } }

    fun decode(encoded: JSONObject): ProPaintedMaskAttachment {
        val hasLink = encoded.has("linkedPhoto")
        val keys = setOf("version", "artboardAspectBits", "mask")
        val schema = if (hasLink) keys + "linkedPhoto" else keys
        require(encoded.keys().asSequence().toSet() == schema)
        val version = encoded.get("version") as Number
        require(version.toDouble() == 1.0)
        return ProPaintedMaskAttachment(rawFloat(encoded.get("artboardAspectBits")), readPose(encoded.getJSONArray("mask")),
            if (hasLink) readPose(encoded.getJSONArray("linkedPhoto")) else null)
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
