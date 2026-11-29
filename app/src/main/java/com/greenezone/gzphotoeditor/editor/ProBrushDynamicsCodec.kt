package com.greenezone.gzphotoeditor.editor

import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

internal object ProBrushDynamicsCodec {
    const val FIELD = "brushDynamics"
    private const val TIP = "tip"
    private const val TILT = "tiltSamples"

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
            if (item.dynamics.hasStylusTilt) {
                val tilt = item.dynamics.tilts
                val packed = ByteArray(tilt.size * 2) { index ->
                    val sample = tilt[index / 2]
                    (if (index % 2 == 0) sample ushr 8 else sample).toByte()
                }
                record.put(TILT, Base64.getEncoder().withoutPadding().encodeToString(packed))
            }
            entries.put(record)
        } }

    fun decode(
        entries: JSONArray,
        strokes: List<InkStroke>,
        allowTexturedTip: Boolean = false,
        allowStylusTilt: Boolean = false,
        allowBristles: Boolean = false
    ): List<ProBrushStrokeDynamics> {
        require(entries.length() in 1..strokes.size && strokes.size <= CreativeRaster.MAX_INK)
        var previous = -1
        return List(entries.length()) { ordinal ->
            val item = entries.getJSONObject(ordinal)
            val hasTip = item.has(TIP)
            val hasTilt = item.has(TILT)
            require((!hasTip || allowTexturedTip) && (!hasTilt || allowStylusTilt))
            require(item.length() == 7 + (if (hasTip) 1 else 0) + (if (hasTilt) 1 else 0))
            val tip = if (hasTip) ProBrushTip.valueOf(item.get(TIP) as String).also {
                require(it != ProBrushTip.SMOOTH && (it != ProBrushTip.BRISTLES || allowBristles))
            } else ProBrushTip.SMOOTH
            val encodedIndex = item.get("index")
            require(encodedIndex is Int || encodedIndex is Long)
            val ordinalIndex = (encodedIndex as Number).toLong()
            require(ordinalIndex in 0L until strokes.size.toLong())
            val index = ordinalIndex.toInt()
            require(index > previous)
            previous = index
            val count = strokes[index].points.size
            require(count in 1..ProStrokeSampling.MAX_POINTS)
            fun unpack(name: String, size: Int): ByteArray {
                val packed = item.get(name) as String
                require(packed.length == (size * 4 + 2) / 3)
                val decoded = Base64.getDecoder().decode(packed)
                require(decoded.size == size && Base64.getEncoder().withoutPadding().encodeToString(decoded) == packed)
                return decoded
            }
            val samples = unpack("samples", count)
            val tilt = if (hasTilt) {
                val bytes = unpack(TILT, count * 2)
                List(count) { index ->
                    ((bytes[index * 2].toInt() and 255) shl 8) or (bytes[index * 2 + 1].toInt() and 255)
                }
            } else emptyList()
            fun setting(name: String): Float {
                val raw = (item.get(name) as Number).toDouble()
                val value = raw.toFloat()
                require(value.toDouble() == raw)
                return value
            }
            val settings = ProBrushSettings(setting("flow"), setting("hardness"), setting("spacing"),
                setting("stabilization"), item.get("pressure") as Boolean, tip)
            ProBrushStrokeDynamics(index, ProBrushDynamics(settings, samples.map { it.toInt() and 255 }, tilt))
        }
    }
}
