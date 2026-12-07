package com.greenezone.gzphotoeditor.editor

import org.json.JSONObject

internal object ProMaterialRetextureCodec {
    const val FIELD = "material"
    private const val FRAME = "AFTER_WARP_LAYER"
    private const val WARPED_PHASE_FRAME = "AFTER_WARP_LAYER_SOURCE_PHASE"
    private val keys = setOf("frame", "period", "relief", "strokes")

    fun encode(value: ProMaterialRetexture): JSONObject =
        JSONObject().put("frame", if (value.followsWarp) WARPED_PHASE_FRAME else FRAME)
            .put("period", value.period).put("relief", value.relief)
            .put("strokes", ProMaskStrokeCodec.encode(value.coverage)).apply {
                value.baseRegion?.let { put("region", ProLiquifyCodec.encodeRegion(it)) }
            }

    fun decode(
        value: JSONObject, remainingPoints: Int, sourceSize: ProPixelSize, allowRegion: Boolean,
        allowWarpedPhase: Boolean = false
    ): ProMaterialRetexture {
        val hasRegion = value.has("region")
        require(!hasRegion || allowRegion)
        require(value.keys().asSequence().toSet() == (if (hasRegion) keys + "region" else keys))
        val frame = value.get("frame")
        require(frame == FRAME || (allowWarpedPhase && frame == WARPED_PHASE_FRAME))
        val region = if (hasRegion) ProLiquifyCodec.decodeRegion(value.getJSONArray("region"), sourceSize) else null
        val period = integer(value.get("period"), ProMaterialRetexture.MIN_PERIOD..ProMaterialRetexture.MAX_PERIOD)
        val relief = integer(value.get("relief"), 1..100)
        val strokes = value.getJSONArray("strokes")
        val minimumStrokes = if (region == null) 1 else 0
        require(strokes.length() in minimumStrokes..ProMaterialRetexture.MAX_STROKES)
        val count = ProMaskStrokeCodec.validateBudget(strokes, strictFields = true)
        require(count <= minOf(ProMaterialRetexture.MAX_POINTS, remainingPoints))
        for (index in 0 until strokes.length()) {
            val points = strokes.getJSONObject(index).getJSONArray("points")
            require(points.length() <= ProMaterialRetexture.MAX_STROKE_POINTS)
        }
        return ProMaterialRetexture(period, relief, ProMaskStrokeCodec.decode(strokes, strictFields = true),
            region, followsWarp = frame == WARPED_PHASE_FRAME)
    }

    private fun integer(value: Any, bounds: IntRange): Int {
        val number = value as Number
        val integral = number.toInt()
        require(integral in bounds && number.toDouble() == integral.toDouble())
        return integral
    }
}
