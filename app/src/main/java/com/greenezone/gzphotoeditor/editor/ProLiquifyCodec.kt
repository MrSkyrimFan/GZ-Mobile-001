package com.greenezone.gzphotoeditor.editor

import org.json.JSONArray
import org.json.JSONObject

internal object ProLiquifyCodec {
    const val FIELD = "liquify"
    private const val LEGACY_VERSION = 1
    private const val SHAPE_MODES_VERSION = 2
    private const val MATERIAL_VERSION = 3
    private const val PULL_VERSION = 4
    private const val REGION_VERSION = 5
    private val keys = setOf("version", "layer", "placement", "source", "strokes")
    private val sourceKeys = setOf("width", "height", "sha256", "bytes")
    private val strokeKeys = setOf("id", "radiusBits", "strength", "points")

    fun encode(record: ProLiquifyRecord): JSONObject = JSONObject().apply {
        put("version", when {
            record.usesRegions -> REGION_VERSION
            record.usesPull -> PULL_VERSION
            record.material != null -> MATERIAL_VERSION
            record.usesShapeModes -> SHAPE_MODES_VERSION
            else -> LEGACY_VERSION
        })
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
                    if (record.usesShapeModes || record.material != null || record.usesRegions) put("mode", stroke.mode.name)
                    stroke.region?.let { area ->
                        put("region", encodeRegion(area))
                    }
                    put("points", JSONArray().also { points ->
                        stroke.points.forEach { point ->
                            points.put(JSONArray().put(point.x.toRawBits()).put(point.y.toRawBits()))
                        }
                    })
                })
            }
        })
        record.material?.let { put(ProMaterialRetextureCodec.FIELD, ProMaterialRetextureCodec.encode(it)) }
    }

    fun decode(
        json: JSONObject,
        remainingPoints: Int,
        allowMaterial: Boolean = false,
        remainingMaterialPoints: Int = 0,
        allowPull: Boolean = false,
        allowRegion: Boolean = false,
        allowMaterialRegion: Boolean = false,
        allowWarpedMaterialPhase: Boolean = false
    ): ProLiquifyRecord {
        val version = integer(json.get("version"), LEGACY_VERSION.toLong()..REGION_VERSION.toLong()).toInt()
        require(version != PULL_VERSION || allowPull)
        require(version != REGION_VERSION || allowRegion)
        val hasMaterial = version == MATERIAL_VERSION ||
            version >= PULL_VERSION && json.has(ProMaterialRetextureCodec.FIELD)
        val source = json.getJSONObject("source")
        require(source.keys().asSequence().toSet() == sourceKeys)
        val sourceSize = ProPixelSize(
            integer(source.get("width"), 1L..Int.MAX_VALUE.toLong()).toInt(),
            integer(source.get("height"), 1L..Int.MAX_VALUE.toLong()).toInt()
        )
        require(ProLiquifyRecord.supportsSize(sourceSize))
        val sourceRef = ProMaskSourceRef(source.get("sha256") as String,
            integer(source.get("bytes"), 1L..ProMaskSource.MAX_BYTES), sourceSize)
        val material = if (hasMaterial) {
            require(allowMaterial && json.keys().asSequence().toSet() == keys + ProMaterialRetextureCodec.FIELD)
            ProMaterialRetextureCodec.decode(json.getJSONObject(ProMaterialRetextureCodec.FIELD),
                remainingMaterialPoints, sourceSize, allowMaterialRegion, allowWarpedMaterialPhase)
        } else {
            require(json.keys().asSequence().toSet() == keys)
            null
        }
        val raw = json.getJSONArray("strokes")
        val minimumStrokes = if (material != null) 0 else 1
        require(raw.length() in minimumStrokes..ProLiquifyRecord.MAX_STROKES)
        var pointsLeft = minOf(ProLiquifyRecord.MAX_POINTS, remainingPoints)
        var steps = 0
        val strokes = List(raw.length()) { index ->
            val stroke = raw.getJSONObject(index)
            val hasRegion = stroke.has("region")
            require(!hasRegion || version == REGION_VERSION)
            val mode = if (version == LEGACY_VERSION) {
                require(stroke.keys().asSequence().toSet() == strokeKeys)
                ProLiquifyMode.PUSH
            } else {
                val expectedKeys = if (hasRegion) strokeKeys + setOf("mode", "region") else strokeKeys + "mode"
                require(stroke.keys().asSequence().toSet() == expectedKeys)
                ProLiquifyMode.entries.firstOrNull { it.name == stroke.get("mode") }
                    ?: throw IllegalArgumentException("Unknown Liquify mode")
            }
            require(mode != ProLiquifyMode.PULL || (version >= PULL_VERSION && allowPull))
            val region = if (hasRegion) {
                require(!mode.paintsProtection)
                decodeRegion(stroke.getJSONArray("region"), sourceSize)
            } else null
            val points = stroke.getJSONArray("points")
            val minimum = if (mode.usesSinglePoint) 1 else 2
            require(points.length() in minimum..ProLiquifyStroke.MAX_POINTS && points.length() <= pointsLeft)
            pointsLeft -= points.length()
            ProLiquifyStroke(stroke.get("id") as String, fraction(stroke.get("radiusBits")),
                integer(stroke.get("strength"), 1L..100L).toInt(), List(points.length()) { pointIndex ->
                    val point = points.getJSONArray(pointIndex)
                    require(point.length() == 2)
                    ProMaskPoint(fraction(point.get(0)), fraction(point.get(1)))
                }, mode, region).also {
                steps += it.stepCount(sourceSize)
                require(steps <= ProLiquifyRecord.MAX_STEPS)
            }
        }
        if (version == SHAPE_MODES_VERSION) require(strokes.any { it.mode != ProLiquifyMode.PUSH })
        if (version == PULL_VERSION) require(strokes.any { it.mode == ProLiquifyMode.PULL })
        if (version == REGION_VERSION) require(strokes.any { it.region != null })
        return ProLiquifyRecord(json.get("layer") as String, json.get("placement") as String, sourceRef, strokes, material)
    }

    fun encodeRegion(region: ProLiquifyRegion): JSONArray =
        JSONArray().put(region.left).put(region.top).put(region.right).put(region.bottom)

    fun decodeRegion(area: JSONArray, sourceSize: ProPixelSize): ProLiquifyRegion {
        require(area.length() == 4)
        val xs = 0L..sourceSize.width.toLong()
        val ys = 0L..sourceSize.height.toLong()
        return ProLiquifyRegion(integer(area.get(0), xs).toInt(), integer(area.get(1), ys).toInt(),
            integer(area.get(2), xs).toInt(), integer(area.get(3), ys).toInt()).also {
            require(it.fits(sourceSize))
        }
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
