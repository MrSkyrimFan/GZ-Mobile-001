package com.greenezone.gzphotoeditor.editor

import org.json.JSONObject

/** Lossless, bounded wire for the currently supported affine controls. */
internal object ProLayerPrecisionCodec {
    const val FIELD = "advancedPrecision"
    private const val VERSION = 1
    private val keys = setOf("version", "scaleX", "scaleY", "skewX", "skewY", "pivotX", "pivotY")
    private val ieee = Regex("[0-9a-f]{16}")

    fun encode(pose: ProPrecisionTransform): JSONObject {
        require(ProLayerPrecision.canonical(pose) == pose)
        return JSONObject().apply {
            put("version", VERSION)
            put("scaleX", wire(pose.scaleX))
            put("scaleY", wire(pose.scaleY))
            put("skewX", wire(pose.skewX))
            put("skewY", wire(pose.skewY))
            put("pivotX", wire(pose.pivotX))
            put("pivotY", wire(pose.pivotY))
        }
    }

    fun decode(json: JSONObject): ProPrecisionTransform {
        require(json.keys().asSequence().toSet() == keys)
        require((json.get("version") as? Number)?.toDouble() == VERSION.toDouble())
        return ProPrecisionTransform(read(json, "scaleX"), read(json, "scaleY"),
            read(json, "skewX"), read(json, "skewY"), read(json, "pivotX"), read(json, "pivotY"))
            .also { require(ProLayerPrecision.canonical(it) == it) }
    }

    private fun wire(value: Double): String = java.lang.Long.toHexString(value.toRawBits()).padStart(16, '0')

    private fun read(json: JSONObject, key: String): Double {
        val text = json.get(key) as String
        require(ieee.matches(text))
        return Double.fromBits(java.lang.Long.parseUnsignedLong(text, 16))
    }
}
