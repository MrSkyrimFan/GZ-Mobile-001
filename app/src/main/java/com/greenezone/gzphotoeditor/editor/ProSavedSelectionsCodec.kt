package com.greenezone.gzphotoeditor.editor

import org.json.JSONArray
import org.json.JSONObject

/** Versioned native saved-selection cohort. The enclosing JSON reader owns literal duplicate keys. */
internal object ProSavedSelectionsCodec {
    const val VERSION = 1
    private const val REFINED_VERSION = 2
    private val metadataOnly = ProCompoundSelection()

    private data class Record(
        val channel: ProSavedSelectionChannel,
        val operations: JSONArray,
        val refinement: ProAuthoredSelectionRefinement?
    )

    fun encode(saved: ProSavedSelections): JSONObject {
        val version = if (saved.channels.any { it.selection.refinement != null }) REFINED_VERSION else VERSION
        return JSONObject().put("version", version).put("channels", JSONArray().also { channels ->
            saved.channels.forEach { channel ->
                channels.put(JSONObject().put("id", channel.id).put("name", channel.name)
                    .put("operations", ProCompoundMaskCodec.encodeOperations(channel.selection)).apply {
                        channel.selection.refinement?.let {
                            put(ProAuthoredRefinementCodec.FIELD, ProAuthoredRefinementCodec.encode(it))
                        }
                    })
            }
        })
    }

    fun decode(
        json: JSONObject, allowRefinement: Boolean = false, allowInversion: Boolean = false,
        allowRefinedInversion: Boolean = false, allowGroup: Boolean = false, allowCoverage: Boolean = false,
        allowExtendedCoverage: Boolean = false, allowCoverageFeather: Boolean = false, allowCoverageGrowShrink: Boolean = false
    ): ProSavedSelections {
        require(json.length() == 2)
        val version = json.field<Number>("version").toDouble()
        val refined = version == REFINED_VERSION.toDouble() && allowRefinement
        require(version == VERSION.toDouble() || refined) { "Unsupported saved-selection version" }
        val encoded = json.field<JSONArray>("channels")
        require(encoded.length() <= ProSavedSelections.MAX_CHANNELS)
        var totalOperations = 0
        var totalPoints = 0
        val records = List(encoded.length()) { index ->
            val raw = requireNotNull(encoded.optJSONObject(index)) { "Invalid saved-selection channel" }
            val refinement = ProAuthoredRefinementCodec.optional(raw, refined)
            require(raw.length() == if (refinement == null) 3 else 4)
            val channel = ProSavedSelectionChannel(raw.field("id"), raw.field("name"), metadataOnly)
            val operations = raw.field<JSONArray>("operations")
            val budget = ProCompoundMaskCodec.validateOperationBudget(
                operations, allowInversion, allowRefinedInversion, allowGroup, allowCoverage, allowExtendedCoverage, allowCoverageFeather, allowCoverageGrowShrink)
            totalOperations += budget.operations
            totalPoints += budget.lassoPoints
            require(totalOperations <= ProSavedSelections.MAX_TOTAL_OPERATIONS &&
                totalPoints <= ProSavedSelections.MAX_TOTAL_LASSO_POINTS)
            Record(channel, operations, refinement)
        }
        require(!refined || records.any { it.refinement != null })

        // Reuse the model's exact UUID and canonical-name conflict rules before building recipes.
        val identities = ProSavedSelections(records.map { it.channel }).channels
        return ProSavedSelections(List(records.size) { index ->
            val record = records[index]
            identities[index].copy(selection = ProCompoundMaskCodec.decodeOperations(
                record.operations, record.refinement, allowInversion, allowRefinedInversion, allowGroup, allowCoverage, allowExtendedCoverage, allowCoverageFeather, allowCoverageGrowShrink))
        })
    }

    private inline fun <reified T : Any> JSONObject.field(name: String): T =
        requireNotNull(opt(name) as? T) { "Invalid saved-selection field: $name" }
}
