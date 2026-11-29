package com.greenezone.gzphotoeditor.editor

import org.json.JSONObject

internal object ProMaterialRetextureCodec {
    const val FIELD = "material"
    private const val FRAME = "AFTER_WARP_LAYER"
    private val keys = setOf("frame", "period", "relief", "strokes")

    fun encode(value: ProMaterialRetexture): JSONObject =
        JSONObject().put("frame", FRAME).put("period", value.period).put("relief", value.relief)
            .put("strokes", ProMaskStrokeCodec.encode(value.coverage))

    fun decode(value: JSONObject, remainingPoints: Int): ProMaterialRetexture {
        require(value.keys().asSequence().toSet() == keys && value.get("frame") == FRAME)
        val period = integer(value.get("period"), ProMaterialRetexture.MIN_PERIOD..ProMaterialRetexture.MAX_PERIOD)
        val relief = integer(value.get("relief"), 1..100)
        val strokes = value.getJSONArray("strokes")
        require(strokes.length() in 1..ProMaterialRetexture.MAX_STROKES)
        val count = ProMaskStrokeCodec.validateBudget(strokes, strictFields = true)
        require(count <= minOf(ProMaterialRetexture.MAX_POINTS, remainingPoints))
        for (index in 0 until strokes.length()) {
            val points = strokes.getJSONObject(index).getJSONArray("points")
            require(points.length() <= ProMaterialRetexture.MAX_STROKE_POINTS)
        }
        return ProMaterialRetexture(period, relief, ProMaskStrokeCodec.decode(strokes, strictFields = true))
    }

    private fun integer(value: Any, bounds: IntRange): Int {
        val number = value as Number
        val integral = number.toInt()
        require(integral in bounds && number.toDouble() == integral.toDouble())
        return integral
    }
}
