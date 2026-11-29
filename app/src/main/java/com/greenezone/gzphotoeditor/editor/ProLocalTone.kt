package com.greenezone.gzphotoeditor.editor

import java.util.Collections
import java.util.UUID

enum class ProLocalToneKind(val label: String) {
    DODGE("Dodge"), BURN("Burn"), SHARPEN("Sharpen"), BLUR("Blur"), GRAIN("Grain");

    internal val usesNativeGrid: Boolean get() = this == SHARPEN || this == BLUR || this == GRAIN
}

/** A native linear-strength stroke with immutable source-relative coverage. */
data class ProLocalToneStroke(
    val id: String, val kind: ProLocalToneKind, val strength: Int, val cover: ProMaskStroke,
    val grainSeed: String? = if (kind == ProLocalToneKind.GRAIN) ProLocalGrain.seedFor(id) else null
) {
    init {
        require(ProMath.validId(id) && strength in 1..100 &&
            cover.target == 255 && cover.opacityPercent == 100 && cover.pressureSamples == null &&
            cover.radius in ProLocalToneRecord.MIN_RADIUS..ProLocalToneRecord.MAX_RADIUS &&
            cover.points.size <= ProLocalToneRecord.MAX_STROKE_POINTS)
        require(if (kind == ProLocalToneKind.GRAIN) grainSeed?.let(ProLocalGrain::validSeed) == true
            else grainSeed == null)
    }
}

class ProLocalToneRecord(
    val layerId: String, val placementId: String, val source: ProMaskSourceRef, strokes: List<ProLocalToneStroke>
) {
    val strokes: List<ProLocalToneStroke> = Collections.unmodifiableList(ArrayList(strokes))
    val pointCount: Int get() = strokes.sumOf { it.cover.points.size }
    internal val hasSharpen: Boolean get() = strokes.any { it.kind == ProLocalToneKind.SHARPEN }
    internal val hasBlur: Boolean get() = strokes.any { it.kind == ProLocalToneKind.BLUR }
    internal val hasGrain: Boolean get() = strokes.any { it.kind == ProLocalToneKind.GRAIN }
    internal val hasSpatialStroke: Boolean get() = strokes.any { it.kind.usesNativeGrid }

    init {
        require(ProMath.validId(layerId) && placementId.isNotBlank() && placementId.length <= 80)
        require(source.size.pixelCount <= ProAuthoredClone.MAX_SOURCE_PIXELS && source.size.edge <= MAX_SOURCE_EDGE)
        require(this.strokes.size in 1..MAX_STROKES && this.strokes.map { it.id }.toSet().size == this.strokes.size)
        require(pointCount <= MAX_POINTS)
        require(!hasSpatialStroke || supportsNativeGrid(source.size))
    }

    internal fun belongsTo(layer: ProLayer): Boolean =
        supports(layer) && layer.layerId == layerId && layer.nativePlacementId == placementId &&
            layer.sourceSize == source.size && layer.boundPhotoSource() == source

    internal fun rebound(target: ProLayer): ProLocalToneRecord {
        require(supports(target) && target.sourceSize == source.size)
        return ProLocalToneRecord(requireNotNull(target.layerId), requireNotNull(target.nativePlacementId), source,
            strokes.map { it.copy(id = UUID.randomUUID().toString()) })
    }

    override fun equals(other: Any?): Boolean = other is ProLocalToneRecord && layerId == other.layerId &&
        placementId == other.placementId && source == other.source && strokes == other.strokes

    override fun hashCode(): Int = 31 * (31 * (31 * layerId.hashCode() + placementId.hashCode()) +
        source.hashCode()) + strokes.hashCode()

    companion object {
        internal const val MIN_RADIUS = .005f
        internal const val MAX_RADIUS = .18f
        internal const val MAX_STROKES = 8
        internal const val MAX_STROKE_POINTS = 96
        internal const val MAX_POINTS = 320
        internal const val MAX_DOCUMENT_POINTS = 960
        internal const val MAX_SOURCE_EDGE = 8_192
        internal const val MAX_LOCAL_SPATIAL_PIXELS = 1_048_576L

        internal fun supports(layer: ProLayer): Boolean =
            ProAuthoredClone.basisFor(layer)?.size?.edge?.let { it <= MAX_SOURCE_EDGE } == true

        internal fun supportsNativeGrid(size: ProPixelSize): Boolean = size.pixelCount <= MAX_LOCAL_SPATIAL_PIXELS

        internal fun pointCount(document: ProDocument): Int =
            document.layers.sumOf { it.localTone?.pointCount ?: 0 }

        internal fun valid(document: ProDocument): Boolean {
            if (pointCount(document) > MAX_DOCUMENT_POINTS) return false
            val ids = mutableSetOf<String>()
            return document.layers.all { layer ->
                layer.localTone?.let { record ->
                    record.belongsTo(layer) && record.strokes.all { ids.add(it.id) }
                } != false
            }
        }
    }
}

/** One ordered correction of straight encoded sRGB midtones at fixed input alpha. */
internal fun localTonePixel(argb: Int, kind: ProLocalToneKind, strength: Int, coverage: Int): Int {
    require(!kind.usesNativeGrid)
    if (coverage == 0 || argb ushr 24 == 0) return argb
    val maximum = 100 * 255 * 255
    val amount = strength * coverage
    fun channel(shift: Int): Int {
        val original = (argb ushr shift) and 255
        val delta = (original * (255 - original) * amount + maximum / 2) / maximum
        return (if (kind == ProLocalToneKind.DODGE) original + delta else original - delta) shl shift
    }
    return (argb and -0x1000000) or channel(16) or channel(8) or channel(0)
}
