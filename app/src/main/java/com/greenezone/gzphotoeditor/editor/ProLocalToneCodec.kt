package com.greenezone.gzphotoeditor.editor

import org.json.JSONArray
import org.json.JSONObject

internal object ProLocalToneCodec {
    const val FIELD = "localTone"
    private const val VERSION = 1
    private const val SHARPEN_VERSION = 2

    fun encode(record: ProLocalToneRecord): JSONObject = JSONObject()
        .put("version", if (record.hasSharpen) SHARPEN_VERSION else VERSION)
        .put("layer", record.layerId).put("placement", record.placementId)
        .put("source", JSONObject().put("width", record.source.size.width).put("height", record.source.size.height)
            .put("sha256", record.source.sha256).put("bytes", record.source.bytes))
        .put("strokes", JSONArray().also { array ->
            record.strokes.forEach { stroke ->
                val encoded = ProMaskStrokeCodec.encode(ProMaskCoverage(listOf(stroke.cover))).getJSONObject(0)
                array.put(JSONObject().put("id", stroke.id).put("kind", stroke.kind.name)
                    .put("strength", stroke.strength).put("cover", encoded))
            }
        })

    fun decode(json: JSONObject, remainingPoints: Int, allowSharpen: Boolean = false): ProLocalToneRecord {
        require(json.keys().asSequence().toSet() == setOf("version", "layer", "placement", "source", "strokes"))
        val version = integer(json.get("version"), VERSION.toLong()..SHARPEN_VERSION.toLong()).toInt()
        require(version != SHARPEN_VERSION || allowSharpen)
        val source = json.getJSONObject("source")
        require(source.keys().asSequence().toSet() == setOf("width", "height", "sha256", "bytes"))
        val edge = 1L..ProLocalToneRecord.MAX_SOURCE_EDGE.toLong()
        val size = ProPixelSize(integer(source.get("width"), edge).toInt(), integer(source.get("height"), edge).toInt())
        require(size.pixelCount <= ProAuthoredClone.MAX_SOURCE_PIXELS)
        val basis = ProMaskSourceRef(source.get("sha256") as String,
            integer(source.get("bytes"), 1L..ProMaskSource.MAX_BYTES), size)
        val encoded = json.getJSONArray("strokes")
        require(encoded.length() in 1..ProLocalToneRecord.MAX_STROKES)
        var points = 0
        val kinds = mutableListOf<ProLocalToneKind>()
        val ids = mutableSetOf<String>()
        for (index in 0 until encoded.length()) {
            val stroke = encoded.getJSONObject(index)
            require(stroke.keys().asSequence().toSet() == setOf("id", "kind", "strength", "cover"))
            val id = stroke.get("id") as String
            require(ProMath.validId(id) && ids.add(id))
            val kind = ProLocalToneKind.valueOf(stroke.get("kind") as String)
            require(kind != ProLocalToneKind.SHARPEN ||
                version == SHARPEN_VERSION && ProLocalToneRecord.supportsSharpen(size))
            kinds += kind
            integer(stroke.get("strength"), 1L..100L)
            val cover = stroke.getJSONObject("cover")
            val count = ProMaskStrokeCodec.validateBudget(JSONArray().put(cover), strictFields = true)
            require(count <= ProLocalToneRecord.MAX_STROKE_POINTS)
            points += count
            require(points <= minOf(ProLocalToneRecord.MAX_POINTS, remainingPoints))
        }
        require(version != SHARPEN_VERSION || ProLocalToneKind.SHARPEN in kinds)
        return ProLocalToneRecord(json.get("layer") as String, json.get("placement") as String, basis,
            List(encoded.length()) { index ->
                val stroke = encoded.getJSONObject(index)
                val cover = ProMaskStrokeCodec.decode(JSONArray().put(stroke.getJSONObject("cover")), strictFields = true)
                ProLocalToneStroke(stroke.get("id") as String, kinds[index],
                    integer(stroke.get("strength"), 1L..100L).toInt(), cover.strokes.single())
            })
    }

    private fun integer(value: Any, range: LongRange): Long {
        val number = value as Number
        val result = number.toLong()
        require(result in range && result.toDouble() == number.toDouble())
        return result
    }
}
