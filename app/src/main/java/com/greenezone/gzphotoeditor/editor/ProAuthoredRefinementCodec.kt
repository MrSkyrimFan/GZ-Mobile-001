package com.greenezone.gzphotoeditor.editor

import org.json.JSONObject

/** An optional authored-radius record, carried exclusively by Pro document version 17. */
internal object ProAuthoredRefinementCodec {
    const val FIELD = "refinement"

    fun encode(value: ProAuthoredSelectionRefinement): JSONObject = JSONObject()
        .put("version", 1).put("width", value.artboard.width).put("height", value.artboard.height)
        .put("step", value.step.name).put("radius", value.radiusPx)

    fun optional(container: JSONObject, allowed: Boolean): ProAuthoredSelectionRefinement? {
        if (!container.has(FIELD)) return null
        require(allowed)
        val raw = container.getJSONObject(FIELD)
        require(raw.length() == 5 && integer(raw.get("version"), 1..1) == 1)
        val edge = 1..ProMath.MAX_EXPORT_EDGE
        return ProAuthoredSelectionRefinement(
            ProPixelSize(integer(raw.get("width"), edge), integer(raw.get("height"), edge)),
            ProAuthoredSelectionStep.valueOf(raw.get("step") as String),
            integer(raw.get("radius"), 1..ProSelectionRefinement.MAX_RADIUS)
        )
    }

    private fun integer(value: Any, range: IntRange): Int {
        val number = value as Number
        val whole = number.toInt()
        require(whole in range && whole.toDouble() == number.toDouble())
        return whole
    }
}
