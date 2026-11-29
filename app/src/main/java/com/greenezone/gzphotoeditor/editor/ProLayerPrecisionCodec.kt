package com.greenezone.gzphotoeditor.editor

import org.json.JSONObject

/** Lossless precision wire. Affine records retain their original version and fields. */
internal object ProLayerPrecisionCodec {
    const val FIELD = "advancedPrecision"
    private const val VERSION = 1
    private const val PERSPECTIVE_VERSION = 2
    private val keys = setOf("version", "scaleX", "scaleY", "skewX", "skewY", "pivotX", "pivotY")
    private val perspectiveKeys = keys + setOf("perspectiveX", "perspectiveY")
    private val ieee = Regex("[0-9a-f]{16}")

    fun encode(pose: ProPrecisionTransform): JSONObject {
        require(ProLayerPrecision.canonical(pose, allowPerspective = pose.hasPerspective) == pose)
        return JSONObject().apply {
            put("version", if (pose.hasPerspective) PERSPECTIVE_VERSION else VERSION)
            put("scaleX", wire(pose.scaleX))
            put("scaleY", wire(pose.scaleY))
            put("skewX", wire(pose.skewX))
            put("skewY", wire(pose.skewY))
            put("pivotX", wire(pose.pivotX))
            put("pivotY", wire(pose.pivotY))
            if (pose.hasPerspective) {
                put("perspectiveX", wire(pose.perspectiveX))
                put("perspectiveY", wire(pose.perspectiveY))
            }
        }
    }

    fun decode(json: JSONObject, allowPerspective: Boolean = false): ProPrecisionTransform {
        val version = (json.get("version") as? Number)?.toDouble()
        val perspective = version == PERSPECTIVE_VERSION.toDouble()
        require(version == VERSION.toDouble() || perspective && allowPerspective)
        require(json.keys().asSequence().toSet() == if (perspective) perspectiveKeys else keys)
        return ProPrecisionTransform(read(json, "scaleX"), read(json, "scaleY"),
            read(json, "skewX"), read(json, "skewY"), read(json, "pivotX"), read(json, "pivotY"),
            if (perspective) read(json, "perspectiveX") else 0.0,
            if (perspective) read(json, "perspectiveY") else 0.0)
            .also {
                require(perspective == it.hasPerspective &&
                    ProLayerPrecision.canonical(it, allowPerspective = perspective) == it)
            }
    }

    private fun wire(value: Double): String = java.lang.Long.toHexString(value.toRawBits()).padStart(16, '0')

    private fun read(json: JSONObject, key: String): Double {
        val text = json.get(key) as String
        require(ieee.matches(text))
        return Double.fromBits(java.lang.Long.parseUnsignedLong(text, 16))
    }
}
