package com.greenezone.gzphotoeditor.editor

import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

internal object ProBrushDynamicsCodec {
    const val FIELD = "brushDynamics"
    private const val TIP = "tip"

    fun encode(records: List<ProBrushStrokeDynamics>): JSONArray =
        JSONArray().also { entries -> records.forEach { item ->
            val settings = item.dynamics.settings
            val bytes = item.dynamics.pressures.map { it.toByte() }.toByteArray()
            val record = JSONObject().put("index", item.index)
                .put("flow", settings.flow.toDouble())
                .put("hardness", settings.hardness.toDouble())
                .put("spacing", settings.spacing.toDouble())
                .put("stabilization", settings.stabilization.toDouble())
                .put("pressure", settings.pressure)
                .put("samples", Base64.getEncoder().withoutPadding().encodeToString(bytes))
            if (settings.tip != ProBrushTip.SMOOTH) record.put(TIP, settings.tip.name)
            entries.put(record)
        } }

    fun decode(
        entries: JSONArray,
        strokes: List<InkStroke>,
        allowTexturedTip: Boolean = false
    ): List<ProBrushStrokeDynamics> {
        require(entries.length() in 1..strokes.size && strokes.size <= CreativeRaster.MAX_INK)
        var previous = -1
        return List(entries.length()) { ordinal ->
            val item = entries.getJSONObject(ordinal)
            val tip = if (item.has(TIP)) {
                require(allowTexturedTip && item.length() == 8)
                ProBrushTip.valueOf(item.get(TIP) as String).also { require(it != ProBrushTip.SMOOTH) }
            } else {
                require(item.length() == 7)
                ProBrushTip.SMOOTH
            }
            val encodedIndex = item.get("index")
            require(encodedIndex is Int || encodedIndex is Long)
            val ordinalIndex = (encodedIndex as Number).toLong()
            require(ordinalIndex in 0L until strokes.size.toLong())
            val index = ordinalIndex.toInt()
            require(index > previous)
            previous = index
            val count = strokes[index].points.size
            require(count in 1..ProStrokeSampling.MAX_POINTS)
            val packed = item.get("samples") as String
            require(packed.length == (count * 4 + 2) / 3)
            val samples = Base64.getDecoder().decode(packed)
            require(samples.size == count && Base64.getEncoder().withoutPadding().encodeToString(samples) == packed)
            fun setting(name: String): Float {
                val raw = (item.get(name) as Number).toDouble()
                val value = raw.toFloat()
                require(value.toDouble() == raw)
                return value
            }
            val settings = ProBrushSettings(setting("flow"), setting("hardness"), setting("spacing"),
                setting("stabilization"), item.get("pressure") as Boolean, tip)
            ProBrushStrokeDynamics(index, ProBrushDynamics(settings, samples.map { it.toInt() and 255 }))
        }
    }
}
