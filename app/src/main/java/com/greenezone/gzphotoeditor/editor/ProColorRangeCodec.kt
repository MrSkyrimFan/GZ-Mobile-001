package com.greenezone.gzphotoeditor.editor

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject

internal object ProColorRangeCodec {
    const val FIELD = "colorRange"
    private const val LEGACY_VERSION = 1
    private const val SET_OPERATIONS_VERSION = 2
    private val keys = setOf("version", "tolerance", "metric", "mode", "picks", "bits")

    fun encode(mask: ProColorRangeMask) = JSONObject().apply {
        put("version", if (mask.usesSetOperations) SET_OPERATIONS_VERSION else LEGACY_VERSION)
        put("tolerance", mask.settings.tolerance)
        put("metric", mask.settings.metric.name)
        put("mode", mask.settings.mode.name)
        if (mask.usesSetOperations) put("inverted", mask.settings.inverted)
        put("picks", JSONArray().also { array ->
            mask.picks.forEach { pick ->
                array.put(JSONArray().put(pick.column).put(pick.row).put(pick.operation.name))
            }
        })
        put("bits", Base64.encodeToString(mask.copyCoverage(), Base64.NO_WRAP))
    }

    fun hasSetOperations(json: JSONObject): Boolean =
        exactInteger(json.get("version"), LEGACY_VERSION..SET_OPERATIONS_VERSION) == SET_OPERATIONS_VERSION

    fun validateBudget(
        json: JSONObject, size: ProPixelSize,
        allowSetOperations: Boolean = false, allowLargeSource: Boolean = false
    ): Long {
        val extended = hasSetOperations(json)
        val schema = if (extended) keys + "inverted" else keys
        require(ProColorRangeMask.supports(size, allowLargeSource) && (!extended || allowSetOperations) &&
            json.keys().asSequence().toSet() == schema)
        val inverted = extended && (json.get("inverted") as Boolean)
        exactInteger(json.get("tolerance"), 0..100)
        ProSampledSelectionMetric.valueOf(json.get("metric") as String)
        ProSampledSelectionMode.valueOf(json.get("mode") as String)
        val picks = json.getJSONArray("picks")
        require(picks.length() in 1..ProColorRangeMask.MAX_PICKS)
        var hasIntersection = false
        for (index in 0 until picks.length()) {
            val entry = picks.getJSONArray(index)
            require(entry.length() == 3)
            exactInteger(entry.get(0), 0 until size.width)
            exactInteger(entry.get(1), 0 until size.height)
            val op = ProColorRangeOperation.valueOf(entry.get(2) as String)
            if (index == 0) require(op == ProColorRangeOperation.ADD)
            if (op == ProColorRangeOperation.INTERSECT) {
                require(extended)
                hasIntersection = true
            }
        }
        if (extended) require(inverted || hasIntersection)
        val bytes = ProColorRangeMask.byteCount(size)
        require((json.get("bits") as String).length == (bytes + 2) / 3 * 4)
        return size.pixelCount
    }

    fun decodeAfterPreflight(json: JSONObject, size: ProPixelSize): ProColorRangeMask {
        val encoded = json.get("bits") as String
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        require(bytes.size == ProColorRangeMask.byteCount(size) &&
            Base64.encodeToString(bytes, Base64.NO_WRAP) == encoded)
        val samples = json.getJSONArray("picks")
        val recipe = List(samples.length()) { index ->
            val entry = samples.getJSONArray(index)
            ProColorRangePick(entry.getInt(0), entry.getInt(1), ProColorRangeOperation.valueOf(entry.getString(2)))
        }
        val settings = ProColorRangeSettings(json.getInt("tolerance"),
            ProSampledSelectionMetric.valueOf(json.getString("metric")),
            ProSampledSelectionMode.valueOf(json.getString("mode")),
            inverted = hasSetOperations(json) && (json.get("inverted") as Boolean))
        return ProColorRangeMask(size, settings, recipe, bytes)
    }

    private fun exactInteger(value: Any, range: IntRange): Int {
        val number = value as Number
        val result = number.toInt()
        require(result in range && number.toDouble() == result.toDouble())
        return result
    }
}
