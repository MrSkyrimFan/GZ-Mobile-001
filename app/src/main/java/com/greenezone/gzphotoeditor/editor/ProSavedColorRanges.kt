package com.greenezone.gzphotoeditor.editor

import java.util.Collections

/** A named recipe sampled from one stable photo's original oriented raster. */
class ProSavedColorRange internal constructor(
    val id: String,
    val name: String,
    val layerId: String,
    val placementId: String,
    val source: ProMaskSourceRef,
    internal val settings: ProColorRangeSettings,
    picks: List<ProColorRangePick>
) {
    init {
        require(ProMath.validId(id) && ProMath.validId(layerId))
        require(normalizeSavedSelectionName(name) == name && placementId.isNotBlank() && placementId.length <= 80)
        require(ProColorRangeMask.supports(source.size))
        require(picks.size in 1..ProColorRangeMask.MAX_PICKS && picks.first().operation == ProColorRangeOperation.ADD)
        require(picks.all { it.column in 0 until source.size.width && it.row in 0 until source.size.height })
    }

    internal val picks: List<ProColorRangePick> = Collections.unmodifiableList(ArrayList(picks))

    internal fun belongsTo(layer: ProLayer, verifiedSource: ProMaskSourceRef): Boolean =
        layer.kind == ProLayerKind.IMAGE && layer.layerId == layerId && layer.nativePlacementId == placementId &&
            layer.sourceSize == source.size && source == verifiedSource

    override fun equals(other: Any?): Boolean = other is ProSavedColorRange &&
        id == other.id && name == other.name && layerId == other.layerId && placementId == other.placementId &&
        source == other.source && settings == other.settings && picks == other.picks

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = result * 31 + name.hashCode()
        result = result * 31 + layerId.hashCode()
        result = result * 31 + placementId.hashCode()
        result = result * 31 + source.hashCode()
        result = result * 31 + settings.hashCode()
        return result * 31 + picks.hashCode()
    }
}

/** Ordered sampled channels contain recipes only. The same source image can own multiple ranges. */
class ProSavedColorRanges(ranges: List<ProSavedColorRange> = emptyList()) {
    init { require(ranges.size <= MAX_RANGES) }

    val ranges: List<ProSavedColorRange> = Collections.unmodifiableList(ArrayList(ranges))

    init {
        val ids = mutableSetOf<String>()
        val names = mutableSetOf<String>()
        require(this.ranges.all { ids.add(it.id) && names.add(savedSelectionNameKey(it.name)) })
    }

    internal fun add(
        id: String, name: String, layer: ProLayer, source: ProMaskSourceRef, reviewed: ProColorRangeMask
    ): ProSavedColorRanges? {
        if (ranges.size == MAX_RANGES || reviewed.selectedPixels == 0 ||
            reviewed.size != source.size || !ProMath.validId(id)) return null
        val layerId = layer.layerId?.takeIf(ProMath::validId) ?: return null
        val placement = layer.nativePlacementId?.takeIf { it.isNotBlank() && it.length <= 80 } ?: return null
        if (layer.sourceSize != source.size || layer.kind != ProLayerKind.IMAGE) return null
        val visibleName = normalizeSavedSelectionName(name) ?: return null
        if (ranges.any { it.id == id || savedSelectionNameKey(it.name) == savedSelectionNameKey(visibleName) }) return null
        val range = ProSavedColorRange(id, visibleName, layerId, placement, source, reviewed.settings, reviewed.picks)
        return ProSavedColorRanges(ranges + range)
    }

    internal fun remove(id: String): ProSavedColorRanges? {
        val index = ranges.indexOfFirst { it.id == id }
        if (index < 0) return null
        return ProSavedColorRanges(ranges.toMutableList().apply { removeAt(index) })
    }

    override fun equals(other: Any?): Boolean = other is ProSavedColorRanges && ranges == other.ranges
    override fun hashCode(): Int = ranges.hashCode()

    companion object {
        internal const val MAX_RANGES = 12
    }
}
