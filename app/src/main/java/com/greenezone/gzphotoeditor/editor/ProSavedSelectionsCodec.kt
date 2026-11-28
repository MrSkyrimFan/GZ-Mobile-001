package com.greenezone.gzphotoeditor.editor

import org.json.JSONArray
import org.json.JSONObject

/** Versioned native saved-selection cohort. The enclosing JSON reader owns literal duplicate keys. */
internal object ProSavedSelectionsCodec {
    const val VERSION = 1
    private val metadataOnly = ProCompoundSelection()

    private data class Record(val channel: ProSavedSelectionChannel, val operations: JSONArray)

    fun encode(saved: ProSavedSelections): JSONObject =
        JSONObject().put("version", VERSION).put("channels", JSONArray().also { channels ->
            saved.channels.forEach { channel ->
                channels.put(JSONObject().put("id", channel.id).put("name", channel.name)
                    .put("operations", ProCompoundMaskCodec.encodeOperations(channel.selection)))
            }
        })

    fun decode(json: JSONObject): ProSavedSelections {
        require(json.length() == 2)
        require(json.field<Number>("version").toDouble() == VERSION.toDouble()) {
            "Unsupported saved-selection version"
        }
        val encoded = json.field<JSONArray>("channels")
        require(encoded.length() <= ProSavedSelections.MAX_CHANNELS)
        var totalOperations = 0
        var totalPoints = 0
        val records = List(encoded.length()) { index ->
            val raw = requireNotNull(encoded.optJSONObject(index)) { "Invalid saved-selection channel" }
            require(raw.length() == 3)
            val channel = ProSavedSelectionChannel(raw.field("id"), raw.field("name"), metadataOnly)
            val operations = raw.field<JSONArray>("operations")
            val points = ProCompoundMaskCodec.validateOperationBudget(operations)
            totalOperations += operations.length()
            totalPoints += points
            require(totalOperations <= ProSavedSelections.MAX_TOTAL_OPERATIONS &&
                totalPoints <= ProSavedSelections.MAX_TOTAL_LASSO_POINTS)
            Record(channel, operations)
        }

        // Reuse the model's exact UUID and canonical-name conflict rules before building recipes.
        val identities = ProSavedSelections(records.map { it.channel }).channels
        return ProSavedSelections(List(records.size) { index ->
            identities[index].copy(selection = ProCompoundMaskCodec.decodeOperations(records[index].operations))
        })
    }

    private inline fun <reified T : Any> JSONObject.field(name: String): T =
        requireNotNull(opt(name) as? T) { "Invalid saved-selection field: $name" }
}
