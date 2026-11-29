package com.greenezone.gzphotoeditor.editor

import org.json.JSONArray
import org.json.JSONObject

internal object ProLiquifyCodec {
    const val FIELD = "liquify"
    private const val VERSION = 1
    private val keys = setOf("version", "layer", "placement", "source", "strokes")
    private val sourceKeys = setOf("width", "height", "sha256", "bytes")
    private val strokeKeys = setOf("id", "radiusBits", "strength", "points")

    fun encode(record: ProLiquifyRecord): JSONObject = JSONObject().apply {
        put("version", VERSION)
        put("layer", record.layerId)
        put("placement", record.placementId)
        put("source", JSONObject().apply {
            put("width", record.source.size.width)
            put("height", record.source.size.height)
            put("sha256", record.source.sha256)
            put("bytes", record.source.bytes)
        })
        put("strokes", JSONArray().also { array ->
            record.strokes.forEach { stroke ->
                array.put(JSONObject().apply {
                    put("id", stroke.id)
                    put("radiusBits", stroke.radius.toRawBits())
                    put("strength", stroke.strength)
                    put("points", JSONArray().also { points ->
                        stroke.points.forEach { point ->
                            points.put(JSONArray().put(point.x.toRawBits()).put(point.y.toRawBits()))
                        }
                    })
                })
            }
        })
    }

    fun decode(json: JSONObject, remainingPoints: Int): ProLiquifyRecord {
        require(json.keys().asSequence().toSet() == keys &&
            integer(json.get("version"), VERSION.toLong()..VERSION.toLong()) == VERSION.toLong())
        val source = json.getJSONObject("source")
        require(source.keys().asSequence().toSet() == sourceKeys)
        val sourceSize = ProPixelSize(
            integer(source.get("width"), 1L..Int.MAX_VALUE.toLong()).toInt(),
            integer(source.get("height"), 1L..Int.MAX_VALUE.toLong()).toInt()
        )
        require(ProLiquifyRecord.supportsSize(sourceSize))
        val sourceRef = ProMaskSourceRef(source.get("sha256") as String,
            integer(source.get("bytes"), 1L..ProMaskSource.MAX_BYTES), sourceSize)
        val raw = json.getJSONArray("strokes")
        require(raw.length() in 1..ProLiquifyRecord.MAX_STROKES)
        var pointsLeft = minOf(ProLiquifyRecord.MAX_POINTS, remainingPoints)
        var steps = 0
        val strokes = List(raw.length()) { index ->
            val stroke = raw.getJSONObject(index)
            require(stroke.keys().asSequence().toSet() == strokeKeys)
            val points = stroke.getJSONArray("points")
            require(points.length() in 2..ProLiquifyStroke.MAX_POINTS && points.length() <= pointsLeft)
            pointsLeft -= points.length()
            ProLiquifyStroke(stroke.get("id") as String, fraction(stroke.get("radiusBits")),
                integer(stroke.get("strength"), 1L..100L).toInt(), List(points.length()) { pointIndex ->
                    val point = points.getJSONArray(pointIndex)
                    require(point.length() == 2)
                    ProMaskPoint(fraction(point.get(0)), fraction(point.get(1)))
                }).also {
                steps += it.stepCount(sourceSize)
                require(steps <= ProLiquifyRecord.MAX_STEPS)
            }
        }
        return ProLiquifyRecord(json.get("layer") as String, json.get("placement") as String, sourceRef, strokes)
    }

    private fun fraction(value: Any): Float {
        val bits = integer(value, Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong())
        val result = Float.fromBits(bits.toInt())
        require(result in 0f..1f)
        return result
    }

    private fun integer(value: Any, range: LongRange): Long {
        val number = value as Number
        val result = number.toLong()
        require(result in range && number.toDouble() == result.toDouble())
        return result
    }
}
