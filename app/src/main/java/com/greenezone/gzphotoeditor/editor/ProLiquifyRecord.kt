package com.greenezone.gzphotoeditor.editor

import java.util.Collections
import kotlin.math.ceil
import kotlin.math.hypot

internal enum class ProLiquifyMode(val label: String) {
    PUSH("Push"), EXPAND("Expand"), SHRINK("Shrink"), FREEZE("Freeze"), THAW("Thaw"), PULL("Pull");

    val usesSinglePoint: Boolean get() = this != PUSH && this != PULL
    val paintsProtection: Boolean get() = this == FREEZE || this == THAW
}

/** One authored gesture in the verified original photo's normalized coordinate space. */
class ProLiquifyStroke internal constructor(
    val id: String,
    val radius: Float,
    val strength: Int,
    points: List<ProMaskPoint>,
    internal val mode: ProLiquifyMode = ProLiquifyMode.PUSH,
    internal val region: ProLiquifyRegion? = null
) {
    init {
        require(ProMath.validId(id) && radius in MIN_RADIUS..MAX_RADIUS && strength in 1..100)
        val minimum = if (mode.usesSinglePoint) 1 else 2
        require(points.size in minimum..MAX_POINTS && points.zipWithNext().all { (first, second) -> first != second })
        require(!mode.paintsProtection || (strength == 100 && region == null))
    }

    val points: List<ProMaskPoint> = Collections.unmodifiableList(ArrayList(points))

    internal fun stepCount(size: ProPixelSize): Int {
        val spacing = radius.toDouble() * minOf(size.width, size.height) * STEP_FRACTION
        val length = points.zipWithNext().sumOf { (first, second) ->
            hypot((second.x - first.x.toDouble()) * size.width, (second.y - first.y.toDouble()) * size.height)
        }
        // Reserve one endpoint to cover accumulated floating-point rounding on long paths.
        return ceil(length / spacing).toInt() + if (mode.usesSinglePoint) 2 else 1
    }

    override fun equals(other: Any?): Boolean = other is ProLiquifyStroke && id == other.id &&
        radius == other.radius && strength == other.strength && points == other.points && mode == other.mode &&
        region == other.region

    override fun hashCode(): Int {
        val legacy = 31 * (31 * (31 * (31 * id.hashCode() + radius.hashCode()) + strength) +
            points.hashCode()) + mode.hashCode()
        return region?.let { 31 * legacy + it.hashCode() } ?: legacy
    }

    companion object {
        internal const val MIN_RADIUS = .035f
        internal const val MAX_RADIUS = .22f
        internal const val MAX_POINTS = 256
        internal const val STEP_FRACTION = .16
    }
}

/** Keeps original-photo identity and replay instructions independent of preview or export size. */
class ProLiquifyRecord internal constructor(
    val layerId: String,
    val placementId: String,
    val source: ProMaskSourceRef,
    strokes: List<ProLiquifyStroke>,
    internal val material: ProMaterialRetexture? = null
) {
    init {
        require(ProMath.validId(layerId) && placementId.isNotBlank() && placementId.length <= 80)
        require(supportsSize(source.size) && strokes.size <= MAX_STROKES && (strokes.isNotEmpty() || material != null))
        if (material != null) {
            require(material.hasCoverage)
            require(material.baseRegion?.fits(source.size) ?: (material.coverage.strokes.first().target == 255))
        }
        require(strokes.map { it.id }.toSet().size == strokes.size)
        require(strokes.all { it.region?.fits(source.size) != false })
        require(strokes.sumOf { it.points.size } <= MAX_POINTS && strokes.sumOf { it.stepCount(source.size) } <= MAX_STEPS)
    }

    val strokes: List<ProLiquifyStroke> = Collections.unmodifiableList(ArrayList(strokes))
    internal val usesShapeModes: Boolean get() = strokes.any { it.mode != ProLiquifyMode.PUSH }
    internal val usesPull: Boolean get() = strokes.any { it.mode == ProLiquifyMode.PULL }
    internal val usesRegions: Boolean get() = strokes.any { it.region != null }
    internal val hasProtection: Boolean get() = strokes.any { it.mode.paintsProtection }

    internal fun withStrokeStrength(stroke: ProLiquifyStroke, strength: Int): ProLiquifyRecord {
        require(!stroke.mode.paintsProtection && strokes.any { it === stroke })
        if (stroke.strength == strength) return this
        val revised = ProLiquifyStroke(stroke.id, stroke.radius, strength, stroke.points, stroke.mode, stroke.region)
        return ProLiquifyRecord(layerId, placementId, source, strokes.map { if (it === stroke) revised else it }, material)
    }

    internal fun withoutStroke(stroke: ProLiquifyStroke): ProLiquifyRecord? {
        require(strokes.any { it === stroke })
        val retained = strokes.filterNot { it === stroke }
        return if (retained.isEmpty() && material == null) null
        else ProLiquifyRecord(layerId, placementId, source, retained, material)
    }

    internal fun belongsTo(layer: ProLayer): Boolean = supports(layer) && layer.layerId == layerId &&
        layer.nativePlacementId == placementId && layer.sourceSize == source.size

    internal fun reowned(layer: ProLayer): ProLiquifyRecord = ProLiquifyRecord(
        requireNotNull(layer.layerId), requireNotNull(layer.nativePlacementId), source,
        strokes.map {
            ProLiquifyStroke(java.util.UUID.randomUUID().toString(), it.radius, it.strength, it.points, it.mode, it.region)
        },
        material
    )

    override fun equals(other: Any?): Boolean = other is ProLiquifyRecord && source == other.source &&
        layerId == other.layerId && placementId == other.placementId && strokes == other.strokes &&
        material == other.material

    override fun hashCode(): Int =
        31 * (31 * (31 * (31 * source.hashCode() + layerId.hashCode()) + placementId.hashCode()) +
            strokes.hashCode()) + (material?.hashCode() ?: 0)

    companion object {
        internal const val MAX_STROKES = 8
        internal const val MAX_POINTS = 768
        internal const val MAX_STEPS = 384
        internal const val MAX_DOCUMENT_POINTS = 3_072
        internal const val MAX_SOURCE_PIXELS = 3_000_000L
        private const val MAX_ASPECT = 4f

        internal fun supportsSize(size: ProPixelSize): Boolean =
            size.pixelCount <= MAX_SOURCE_PIXELS && size.aspect in (1f / MAX_ASPECT)..MAX_ASPECT

        internal fun supports(layer: ProLayer): Boolean {
            val size = layer.sourceSize ?: return false
            if (layer.kind != ProLayerKind.IMAGE || layer.layerId?.let(ProMath::validId) != true ||
                layer.sourcePlacement?.valid() != true || size.aspect != layer.aspect || !supportsSize(size) ||
                layer.mask != null || layer.paintedMask != null || layer.compoundMask != null ||
                layer.retouches.isNotEmpty() || layer.authoredClone != null || layer.authoredHeal != null ||
                layer.effectMaskSource() != null) return false
            val geometry = PhotoGeometry.from(layer.edits)
            return geometry.quarterTurns == 0 && !geometry.mirrored && !geometry.flipVertical &&
                geometry.straightenDegrees == 0f && geometry.crop == CropRatio.ORIGINAL && geometry.cropFrame == null
        }

        internal fun pointCount(document: ProDocument): Int =
            document.layers.sumOf { layer -> layer.liquify?.strokes.orEmpty().sumOf { it.points.size } }

        internal fun materialPointCount(document: ProDocument): Int =
            document.layers.sumOf { it.liquify?.material?.pointCount ?: 0 }

        internal fun valid(document: ProDocument): Boolean {
            if (pointCount(document) > MAX_DOCUMENT_POINTS ||
                materialPointCount(document) > ProMaterialRetexture.MAX_DOCUMENT_POINTS) return false
            val ids = mutableSetOf<String>()
            return document.layers.all { layer ->
                layer.liquify?.let { record ->
                    record.belongsTo(layer) && record.strokes.all { ids.add(it.id) }
                } != false
            }
        }
    }
}
