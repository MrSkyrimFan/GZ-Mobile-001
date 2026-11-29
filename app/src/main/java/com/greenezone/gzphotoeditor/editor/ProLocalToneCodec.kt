package com.greenezone.gzphotoeditor.editor

import org.json.JSONArray
import org.json.JSONObject

internal object ProLocalToneCodec {
    const val FIELD = "localTone"
    private const val VERSION = 1
    private const val SHARPEN_VERSION = 2
    private const val BLUR_VERSION = 3
    private const val GRAIN_VERSION = 4

    fun encode(record: ProLocalToneRecord): JSONObject = JSONObject()
        .put("version", when {
            record.hasGrain -> GRAIN_VERSION
            record.hasBlur -> BLUR_VERSION
            record.hasSharpen -> SHARPEN_VERSION
            else -> VERSION
        })
        .put("layer", record.layerId).put("placement", record.placementId)
        .put("source", JSONObject().put("width", record.source.size.width).put("height", record.source.size.height)
            .put("sha256", record.source.sha256).put("bytes", record.source.bytes))
        .put("strokes", JSONArray().also { array ->
            record.strokes.forEach { stroke ->
                val encoded = ProMaskStrokeCodec.encode(ProMaskCoverage(listOf(stroke.cover))).getJSONObject(0)
                val entry = JSONObject().put("id", stroke.id).put("kind", stroke.kind.name)
                    .put("strength", stroke.strength).put("cover", encoded)
                stroke.grainSeed?.let { entry.put("grainSeed", it) }
                array.put(entry)
            }
        })

    fun decode(
        json: JSONObject, remainingPoints: Int, allowSharpen: Boolean = false, allowBlur: Boolean = false,
        allowGrain: Boolean = false
    ): ProLocalToneRecord {
        require(json.keys().asSequence().toSet() == setOf("version", "layer", "placement", "source", "strokes"))
        val version = integer(json.get("version"), VERSION.toLong()..GRAIN_VERSION.toLong()).toInt()
        require(version != SHARPEN_VERSION || allowSharpen)
        require(version != BLUR_VERSION || allowBlur)
        require(version != GRAIN_VERSION || allowGrain)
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
            val kind = ProLocalToneKind.valueOf(stroke.get("kind") as String)
            val expectedFields = if (kind == ProLocalToneKind.GRAIN)
                setOf("id", "kind", "strength", "cover", "grainSeed") else setOf("id", "kind", "strength", "cover")
            require(stroke.keys().asSequence().toSet() == expectedFields)
            val id = stroke.get("id") as String
            require(ProMath.validId(id) && ids.add(id))
            if (kind.usesNativeGrid) require(ProLocalToneRecord.supportsNativeGrid(size))
            when (kind) {
                ProLocalToneKind.SHARPEN -> require(version >= SHARPEN_VERSION && allowSharpen)
                ProLocalToneKind.BLUR -> require(version >= BLUR_VERSION && allowBlur)
                ProLocalToneKind.GRAIN -> require(version == GRAIN_VERSION && allowGrain &&
                    ProLocalGrain.validSeed(stroke.get("grainSeed") as String))
                else -> Unit
            }
            kinds += kind
            integer(stroke.get("strength"), 1L..100L)
            val cover = stroke.getJSONObject("cover")
            val count = ProMaskStrokeCodec.validateBudget(JSONArray().put(cover), strictFields = true)
            require(count <= ProLocalToneRecord.MAX_STROKE_POINTS)
            points += count
            require(points <= minOf(ProLocalToneRecord.MAX_POINTS, remainingPoints))
        }
        require(version != SHARPEN_VERSION || ProLocalToneKind.SHARPEN in kinds)
        require(version != BLUR_VERSION || ProLocalToneKind.BLUR in kinds)
        require(version != GRAIN_VERSION || ProLocalToneKind.GRAIN in kinds)
        return ProLocalToneRecord(json.get("layer") as String, json.get("placement") as String, basis,
            List(encoded.length()) { index ->
                val stroke = encoded.getJSONObject(index)
                val cover = ProMaskStrokeCodec.decode(JSONArray().put(stroke.getJSONObject("cover")), strictFields = true)
                ProLocalToneStroke(stroke.get("id") as String, kinds[index],
                    integer(stroke.get("strength"), 1L..100L).toInt(), cover.strokes.single(),
                    if (kinds[index] == ProLocalToneKind.GRAIN) stroke.get("grainSeed") as String else null)
            })
    }

    private fun integer(value: Any, range: LongRange): Long {
        val number = value as Number
        val result = number.toLong()
        require(result in range && result.toDouble() == number.toDouble())
        return result
    }
}
