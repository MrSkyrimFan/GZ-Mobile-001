package com.greenezone.gzphotoeditor.editor

import org.json.JSONArray
import org.json.JSONObject

/** Separate from stored raster masks. A channel carries only ordered source-grid samples. */
internal object ProSavedColorRangesCodec {
    const val FIELD = "savedColorRanges"
    private val containerKeys = setOf("version", "ranges")
    private val rangeKeys = setOf("id", "name", "layerId", "placementId", "sha256", "bytes", "width", "height",
        "metric", "mode", "tolerance", "inverted", "picks")

    fun encode(ranges: ProSavedColorRanges): JSONObject {
        require(ranges.ranges.isNotEmpty())
        val entries = JSONArray()
        for (range in ranges.ranges) {
            val picks = JSONArray()
            for (pick in range.picks) {
                picks.put(JSONArray().put(pick.column).put(pick.row).put(pick.operation.name))
            }
            entries.put(JSONObject().apply {
                put("id", range.id)
                put("name", range.name)
                put("layerId", range.layerId)
                put("placementId", range.placementId)
                put("sha256", range.source.sha256)
                put("bytes", range.source.bytes)
                put("width", range.source.size.width)
                put("height", range.source.size.height)
                put("metric", range.settings.metric.name)
                put("mode", range.settings.mode.name)
                put("tolerance", range.settings.tolerance)
                put("inverted", range.settings.inverted)
                put("picks", picks)
            })
        }
        return JSONObject().put("version", 1).put("ranges", entries)
    }

    fun decode(json: JSONObject, allowLargeSource: Boolean = false): ProSavedColorRanges {
        require(json.keys().asSequence().toSet() == containerKeys && integral(json.get("version"), 1L..1L) == 1L)
        val entries = json.getJSONArray("ranges")
        require(entries.length() in 1..ProSavedColorRanges.MAX_RANGES)
        return ProSavedColorRanges(List(entries.length()) { read(entries.getJSONObject(it), allowLargeSource) })
    }

    private fun read(record: JSONObject, allowLargeSource: Boolean): ProSavedColorRange {
        require(record.keys().asSequence().toSet() == rangeKeys)
        val dimension = 1L..ProSelectionTile.MAX_WIDTH.toLong()
        val size = ProPixelSize(integral(record.get("width"), dimension).toInt(),
            integral(record.get("height"), dimension).toInt())
        require(ProColorRangeMask.supports(size, allowLargeSource))
        val source = ProMaskSourceRef(record.get("sha256") as String,
            integral(record.get("bytes"), 1L..ProMaskSource.MAX_BYTES), size)
        val settings = ProColorRangeSettings(integral(record.get("tolerance"), 0L..100L).toInt(),
            ProSampledSelectionMetric.valueOf(record.get("metric") as String),
            ProSampledSelectionMode.valueOf(record.get("mode") as String),
            record.get("inverted") as Boolean)
        val picks = record.getJSONArray("picks")
        require(picks.length() in 1..ProColorRangeMask.MAX_PICKS)
        val samples = List(picks.length()) { index ->
            val item = picks.getJSONArray(index)
            require(item.length() == 3)
            ProColorRangePick(integral(item.get(0), 0L until size.width.toLong()).toInt(),
                integral(item.get(1), 0L until size.height.toLong()).toInt(),
                ProColorRangeOperation.valueOf(item.get(2) as String))
        }
        return ProSavedColorRange(record.get("id") as String, record.get("name") as String,
            record.get("layerId") as String, record.get("placementId") as String, source, settings, samples)
    }

    private fun integral(raw: Any, range: LongRange): Long {
        val value = when (raw) {
            is Int -> raw.toLong()
            is Long -> raw
            else -> throw IllegalArgumentException("Expected a whole numeric field")
        }
        require(value in range)
        return value
    }
}
