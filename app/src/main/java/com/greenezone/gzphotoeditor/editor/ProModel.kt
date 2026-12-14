package com.greenezone.gzphotoeditor.editor

import java.util.UUID

/** Original bitmap files and editable vector layers coexist in one ordered stack. */
enum class ProLayerKind(val label: String) {
    IMAGE("Image"), TEXT("Text"), SHAPE("Shape"), DRAWING("Brush"), ADJUSTMENT("Adjustment")
}

enum class ProBlend(val label: String) {
    NORMAL("Normal"), MULTIPLY("Multiply"), SCREEN("Screen"), OVERLAY("Overlay"),
    SOFT_LIGHT("Soft light"), HARD_LIGHT("Hard light"), DARKEN("Darken"), LIGHTEN("Lighten"),
    COLOR_DODGE("Color dodge"), COLOR_BURN("Color burn"), DIFFERENCE("Difference"),
    EXCLUSION("Exclusion"), HUE("Hue"), SATURATION("Saturation"), COLOR("Color"),
    LUMINOSITY("Luminosity")
}
enum class ProAspect(val label: String, val ratio: Float) {
    SQUARE("Square 1:1", 1f), PORTRAIT("Portrait 4:5", .8f),
    STORY("Story 9:16", 9f / 16f), LANDSCAPE("Wide 16:9", 16f / 9f)
}
enum class ProBackground(val label: String, val argb: Int) {
    BLACK("Black", -0x1000000), WHITE("White", -1),
    TRANSPARENT("Transparent", 0)
}
/** Source-bound neutral pose, carried independently of authoring and layer order. */
data class ProSourcePlacement(val id: String, val x: Float, val y: Float, val scale: Float) {
    internal fun valid(): Boolean = id.length in 1..80 && x in 0f..1f && y in 0f..1f && scale in .1f..2f
}

data class ProCanvasSetup(
    val aspect: ProAspect,
    val background: ProBackground,
    val sourceAspectRatio: Float?,
    val canvasSize: ProPixelSize?
) {
    companion object {
        fun from(document: ProDocument) = ProCanvasSetup(
            document.aspect, document.background, document.sourceAspectRatio, document.canvasSize
        )
    }
}

/** Editable coverage belongs to one oriented source and one stable layer identity. */
data class ProPaintedMask(
    val id: String,
    val layerId: String,
    val placementId: String,
    val source: ProMaskSourceRef,
    val coverage: ProMaskCoverage = ProMaskCoverage(),
    val enabled: Boolean = true,
    val subject: ProSubjectMatte? = null,
    val colorRange: ProColorRangeMask? = null,
    val importedPixelMask: ProImportedPixelMask? = null,
    val attachment: ProPaintedMaskAttachment? = null,
    val colorRangeRefinement: ProColorRangeRefinement? = null,
    val linkedSelection: ProCompoundMask? = null,
    val density: Int = 255
) {
    init {
        require(density in 0..255)
        require(subject == null || subject.mask.basis == ProSubjectBasis(layerId, placementId, source))
        require(colorRange == null || (subject == null && colorRange.size == source.size))
        require(importedPixelMask == null ||
            (subject == null && colorRange == null && importedPixelMask.size == source.size))
        require(colorRangeRefinement == null ||
            (colorRange != null && ProColorRangeRefinement.supports(colorRange.size)))
        require(attachment?.fixedPerspective == null ||
            subject == null && colorRange == null && importedPixelMask == null && linkedSelection == null)
        linkedSelection?.let { linked ->
            require(subject == null && colorRange == null && importedPixelMask == null)
            require(linked.selection.operations.isNotEmpty() &&
                linked.attachment.layerKind == ProLayerKind.IMAGE &&
                linked.attachment.layerId == layerId && linked.attachment.placementId == placementId &&
                linked.attachment.orientedSourceSize == source.size)
        }
        require(coverage.strokes.all { it.reservedDabs(source.size) <= ProMaskPressureReplay.MAX_DABS })
    }

    internal fun coverageAtDensity(gray: Int): Int = 255 - ((255 - gray) * density + 127) / 255

    internal val hasRasterCoverage: Boolean get() =
        subject != null || colorRange != null || importedPixelMask != null ||
            linkedSelection != null || coverage.strokes.isNotEmpty()
}

data class ProPrecisionPngRef(
    val source: ProMaskSourceRef,
    val profile: RegularWorkingProfile,
    val inputProfile: RegularWorkingProfile = profile,
    val openingAssignment: RegularWorkingProfile? = null,
    val profileEdits: RegularProfileEdits = RegularProfileEdits(),
    val isTiffSource: Boolean = false
) {
    init {
        require(openingAssignment == null || openingAssignment == inputProfile)
        require(profileEdits.working(inputProfile) == profile)
    }

    internal val hasManagedProfile: Boolean get() = openingAssignment != null || !profileEdits.isNeutral
    internal val sourceFormat: RegularPrecisionFormat
        get() = if (isTiffSource) RegularPrecisionFormat.TIFF16 else RegularPrecisionFormat.PNG16
}

data class ProLayer(
    val uri: String,
    val edits: EditDocument = EditDocument(),
    val name: String = "Image",
    val x: Float = .5f,
    val y: Float = .5f,
    val scale: Float = 1f,
    val opacity: Float = 1f,
    val visible: Boolean = true,
    val blend: ProBlend = ProBlend.NORMAL,
    val kind: ProLayerKind = ProLayerKind.IMAGE,
    val aspect: Float = 1f,
    val rotationDegrees: Float = 0f,
    val mask: ProSelection? = null,
    val retouches: List<ProRetouchMark> = emptyList(),
    val effect: ProPixelEffect = ProPixelEffect.NONE,
    val effectAmount: Float = .5f,
    val sourceSize: ProPixelSize? = null,
    val sourcePlacement: ProSourcePlacement? = null,
    val layerId: String? = null,
    val paintedMask: ProPaintedMask? = null,
    val compoundMask: ProCompoundMask? = null,
    val effectStack: ProEffectStack? = null,
    val cubicPath: ProCubicPath? = null,
    val authoredClone: ProAuthoredClone? = null,
    val advancedPrecision: ProPrecisionTransform? = null,
    val authoredHeal: ProAuthoredClone? = null,
    val liquify: ProLiquifyRecord? = null,
    val brushDynamics: List<ProBrushStrokeDynamics> = emptyList(),
    val backdropGradient: ProBackdropGradient? = null,
    val localTone: ProLocalToneRecord? = null,
    val originalIdentity: ProMaskSourceRef? = null,
    val precisionPng16: ProPrecisionPngRef? = null
) {
    val nativePlacementId: String? get() = sourcePlacement?.id
}

data class ProDocument(
    val layers: List<ProLayer> = emptyList(),
    val aspect: ProAspect = ProAspect.SQUARE,
    val background: ProBackground = ProBackground.WHITE,
    val sourceAspectRatio: Float? = null,
    val canvasSize: ProPixelSize? = null,
    val sourceCanvasSetup: ProCanvasSetup? = null,
    val linkedFinishes: List<ProLinkedFinishRef> = emptyList(),
    val layerTree: ProLayerTree? = null,
    val savedSelections: ProSavedSelections = ProSavedSelections(),
    val savedColorRanges: ProSavedColorRanges = ProSavedColorRanges(),
    val oraExternalText: ProOraExternalText? = null,
    val psdCopyright: ProPsdCopyright? = null
) {
    val canvasAspectRatio: Float get() = canvasSize?.aspect ?: sourceAspectRatio ?: aspect.ratio
}

internal fun ProDocument.withLayerTree(tree: ProLayerTree): ProDocument {
    val leafIds = layers.map { requireNotNull(it.layerId) }
    require(leafIds.size == leafIds.toSet().size && leafIds.toSet() == tree.paintOrder.toSet())
    val byId = leafIds.zip(layers).toMap()
    return copy(layers = tree.paintOrder.map(byId::getValue), layerTree = tree)
}

internal fun ProDocument.effectInstanceCount(): Int =
    layers.sumOf { it.effectStack?.effects?.size ?: 0 } +
        layerTree?.groupEffectStacks.orEmpty().sumOf { it.effects.size }

internal fun ProLayer.effectOwner(): ProEffectOwner? {
    val id = layerId ?: return null
    val scope = kind.effectScope() ?: return null
    return ProEffectOwner(scope, id)
}

internal fun ProLayerKind.effectScope(): ProEffectScope? = when (this) {
    ProLayerKind.IMAGE -> ProEffectScope.LAYER_CONTENT
    ProLayerKind.ADJUSTMENT -> ProEffectScope.ADJUSTMENT_LAYER
    else -> null
}

internal fun ProLayer.withNewLayerId(): ProLayer {
    val id = UUID.randomUUID().toString()
    val copiedPath = cubicPath?.let { path ->
        val contourIds = path.contours.associate { it.id to UUID.randomUUID().toString() }
        val contours = path.contours.map { contour ->
            ProCubicContour(contourIds.getValue(contour.id), contour.closed,
                contour.nodes.map { it.copy(id = UUID.randomUUID().toString()) })
        }
        val operation = path.booleanOperation?.let {
            it.copy(firstContourId = contourIds.getValue(it.firstContourId),
                secondContourId = contourIds.getValue(it.secondContourId))
        }
        ProCubicPath(UUID.randomUUID().toString(), id, path.referenceSize, contours, path.style, operation)
    }
    val withoutEffects = copy(layerId = id, effectStack = null, cubicPath = copiedPath, localTone = null)
    val identified = localTone?.let { withoutEffects.copy(localTone = it.rebound(withoutEffects)) } ?: withoutEffects
    val stack = effectStack ?: return identified
    val owner = requireNotNull(identified.effectOwner())
    val copied = stack.effects.map { effect ->
        val effectId = UUID.randomUUID().toString()
        val mask = effect.paintedMask?.copy(id = UUID.randomUUID().toString(), effectId = effectId, layerId = id)
        effect.copy(id = effectId, maskId = mask?.id, paintedMask = mask)
    }
    return identified.copy(effectStack = ProEffectStack(owner, copied))
}

internal fun ProLayer.cubicFrame(canvasWidth: Int, canvasHeight: Int): ProPrecisionFrame? {
    val path = cubicPath ?: return null
    if (canvasWidth <= 0 || canvasHeight <= 0) return null
    val size = path.referenceSize
    val fit = minOf(canvasWidth.toDouble() / size.width, canvasHeight.toDouble() / size.height)
    val placed = .65 * fit * scale
    return ProPrecisionFrame(ProGeometryPoint((x * canvasWidth).toDouble(), (y * canvasHeight).toDouble()),
        size.width * placed, size.height * placed, rotationDegrees.toDouble())
}

internal fun ProLayer.cubicProjection(width: Int, height: Int): ProPrecisionProjection? =
    cubicFrame(width, height)?.let { ProPrecisionProjection.create(it, advancedPrecision ?: ProLayerPrecision.neutral) }

internal fun ProDocument.indexOfLayerId(id: String): Int =
    layers.withIndex().singleOrNull { it.value.layerId == id }?.index ?: -1

data class ProPixelSize(val width: Int, val height: Int) {
    init { require(width > 0 && height > 0) }

    val aspect: Float get() = width.toFloat() / height
    val edge: Int get() = maxOf(width, height)
    val pixelCount: Long get() = width.toLong() * height

    fun within(maxEdge: Int, maxPixels: Long): ProPixelSize {
        require(maxEdge > 0 && maxPixels > 0)
        val scale = minOf(1.0, maxEdge.toDouble() / edge, maxPixels.toDouble() / edge,
            kotlin.math.sqrt(maxPixels.toDouble() / pixelCount))
        return if (scale == 1.0) this else ProPixelSize(
            (width * scale).toInt().coerceAtLeast(1),
            (height * scale).toInt().coerceAtLeast(1)
        )
    }
}
internal fun ProLayer.withBrushStroke(stroke: InkStroke, dynamics: ProBrushDynamics? = null): ProLayer {
    val creative = edits.creative
    val records = if (dynamics == null) brushDynamics else
        brushDynamics + ProBrushStrokeDynamics(creative.strokes.size, dynamics)
    return copy(edits = edits.copy(creative = creative.copy(strokes = creative.strokes + stroke)),
        brushDynamics = records)
}

internal fun ProLayer.keepBrushStrokes(count: Int): ProLayer = copy(
    edits = edits.copy(creative = edits.creative.copy(strokes = edits.creative.strokes.take(count))),
    brushDynamics = brushDynamics.filter { it.index < count }
)

data class ProSaveTarget(
    val workId: Long = 0,
    val name: String? = null,
    val savedRef: NamedProjectRef? = null,
    val nativeOwnerId: String? = null
)

/** Content baselines are separate from the original/reset image and UI selection. */
data class ProWorkBaseline(
    val entryDocument: ProDocument,
    val savedDocument: ProDocument? = null
) {
    val cleanDocument: ProDocument get() = savedDocument ?: entryDocument
}

/** Captures the working document and the workspace state needed to restore it safely. */
data class ProHistoryEntry(
    val document: ProDocument,
    val resetDocument: ProDocument? = null,
    val selectedLayer: Int = 0,
    val saveTarget: ProSaveTarget = ProSaveTarget()
) {
    fun selectionAfter(current: ProHistoryEntry): Int {
        val savedSelection = selectedLayer.coerceIn(0, document.layers.lastIndex.coerceAtLeast(0))
        if (saveTarget.workId != current.saveTarget.workId ||
            saveTarget.nativeOwnerId != current.saveTarget.nativeOwnerId) return savedSelection
        val active = current.document.layers.getOrNull(current.selectedLayer) ?: return savedSelection
        val id = active.layerId
        if (id != null) return document.indexOfLayerId(id).takeIf { it >= 0 } ?: savedSelection

        // Legacy documents may contain indistinguishable rows. Only an exact
        // object reference or an unambiguous image placement can identify one.
        val placement = active.nativePlacementId
        return document.layers.withIndex().singleOrNull { (_, layer) ->
            layer === active || (placement != null && layer.nativePlacementId == placement)
        }?.index ?: savedSelection
    }
}

data class ProHistory(
    val undo: List<ProHistoryEntry> = emptyList(),
    val redo: List<ProHistoryEntry> = emptyList()
) {
    fun checkpoint(before: ProHistoryEntry, after: ProHistoryEntry): ProHistory =
        if (before.document == after.document && before.resetDocument == after.resetDocument &&
            before.saveTarget == after.saveTarget) this
        else copy(undo = (undo + before).takeLast(35), redo = emptyList())

    fun bindSavedName(target: ProSaveTarget): ProHistory = mapTargets { entry ->
        if (entry.workId == target.workId) target else entry
    }

    fun forgetSavedName(name: String): ProHistory = mapTargets { entry ->
        if (entry.name == name) entry.copy(name = null, savedRef = null) else entry
    }

    fun bindSavedProject(target: ProSaveTarget): ProHistory = mapTargets { entry ->
        when {
            entry.workId == target.workId -> target
            entry.savedRef?.id != null && entry.savedRef.id == target.savedRef?.id ->
                entry.copy(name = target.name, savedRef = target.savedRef)
            else -> entry
        }
    }

    fun forgetSavedProject(id: String): ProHistory = mapTargets { entry ->
        if (entry.savedRef?.id == id) entry.copy(name = null, savedRef = null) else entry
    }

    private fun mapTargets(change: (ProSaveTarget) -> ProSaveTarget): ProHistory = copy(
        undo = undo.map { it.copy(saveTarget = change(it.saveTarget)) },
        redo = redo.map { it.copy(saveTarget = change(it.saveTarget)) }
    )

    fun undo(now: ProHistoryEntry): Pair<ProHistoryEntry, ProHistory>? =
        undo.lastOrNull()?.let { it to copy(undo = undo.dropLast(1), redo = (redo + now).takeLast(35)) }

    fun redo(now: ProHistoryEntry): Pair<ProHistoryEntry, ProHistory>? =
        redo.lastOrNull()?.let { it to copy(redo = redo.dropLast(1), undo = (undo + now).takeLast(35)) }

    fun checkpoint(before: ProDocument, after: ProDocument): ProHistory =
        checkpoint(ProHistoryEntry(before), ProHistoryEntry(after))

    fun undo(now: ProDocument): Pair<ProDocument, ProHistory>? =
        undo(ProHistoryEntry(now))?.let { (entry, history) -> entry.document to history }

    fun redo(now: ProDocument): Pair<ProDocument, ProHistory>? =
        redo(ProHistoryEntry(now))?.let { (entry, history) -> entry.document to history }
}
data class ProRect(val left: Float, val top: Float, val right: Float, val bottom: Float)

object ProMath {
    const val MAX_LAYERS = 12
    internal const val MAX_PAINTED_POINTS = 8_192
    internal const val MAX_SUBJECT_SAMPLES = 1_048_576L
    internal const val MAX_EFFECT_INSTANCES = 64
    internal const val MAX_DOCUMENT_CUBIC_CONTOURS = 32
    internal const val MAX_DOCUMENT_CUBIC_NODES = 1024
    internal const val MAX_COMPOUND_OPERATIONS = 96
    internal const val MAX_COMPOUND_POINTS = 4_096
    internal const val MAX_LINKED_FINISHES = 35
    const val MIN_SOURCE_ASPECT = 1f / 12_000f
    const val MAX_SOURCE_ASPECT = 12_000f

    private val layerIdPattern = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private const val NIL_LAYER_ID = "00000000-0000-0000-0000-000000000000"

    internal fun validId(id: String): Boolean = id != NIL_LAYER_ID && layerIdPattern.matches(id)

    fun validSourceAspect(ratio: Float): Boolean = ratio in MIN_SOURCE_ASPECT..MAX_SOURCE_ASPECT
    private fun validHierarchy(document: ProDocument): Boolean {
        val tree = document.layerTree ?: return true
        if (tree.paintOrder != document.layers.map { it.layerId }) return false
        if (tree.groupMasks.any { it.placement.canvasExtent?.canvas?.let { canvas -> canvas != document.canvasSize } == true }) {
            return false
        }
        val adjustments = document.layers.filter { it.kind == ProLayerKind.ADJUSTMENT }
            .mapNotNull { it.layerId }.toSet()
        fun valid(nodes: List<ProLayerNode>): Boolean = nodes.all { node ->
            when (node) {
                is ProLayerNode.Layer -> node.clippingBase == null ||
                    (node.id !in adjustments && node.clippingBase !in adjustments)
                is ProLayerNode.Group -> valid(node.children)
            }
        }
        return valid(tree.roots)
    }

    internal fun paintedPointCount(document: ProDocument): Int {
        val layerMasks = document.layers.mapNotNull { it.paintedMask?.coverage }
        val groupMasks = (document.layerTree?.groupMasks.orEmpty() +
            document.layerTree?.groupEffectMasks.orEmpty()).map { it.coverage }
        val effectMasks = document.layers.flatMap { layer ->
            layer.effectStack?.effects.orEmpty().mapNotNull { it.paintedMask?.coverage }
        }
        return (layerMasks + groupMasks + effectMasks).sumOf { mask -> mask.strokes.sumOf { it.points.size } }
    }

    internal fun maskDabCount(document: ProDocument): Int {
        val photoDabs = document.layers.sumOf { layer ->
            val layerMask = layer.paintedMask?.let { mask ->
                mask.coverage.strokes.sumOf { it.reservedDabs(mask.source.size) }
            } ?: 0
            val effectMasks = layer.effectStack?.effects.orEmpty().sumOf { effect ->
                effect.paintedMask?.let { mask ->
                    mask.coverage.strokes.sumOf { it.reservedDabs(mask.source.size) }
                } ?: 0
            }
            layerMask + effectMasks
        }
        val groupDabs = (document.layerTree?.groupMasks.orEmpty() +
            document.layerTree?.groupEffectMasks.orEmpty()).sumOf { mask ->
            mask.coverage.strokes.sumOf { it.reservedDabs(mask.artboard) }
        }
        return photoDabs + groupDabs
    }

    private fun validMaskBudgets(document: ProDocument): Boolean {
        val groups = document.layerTree?.groupMasks.orEmpty() + document.layerTree?.groupEffectMasks.orEmpty()
        val effectMaskIds = document.layers.flatMap { layer ->
            layer.effectStack?.effects.orEmpty().mapNotNull { it.paintedMask?.id }
        }
        val ids = document.layers.mapNotNull { it.paintedMask?.id } + groups.map { it.id } + effectMaskIds
        if (ids.size != ids.toSet().size || !ids.all(::validId) || paintedPointCount(document) > MAX_PAINTED_POINTS) {
            return false
        }
        if (maskDabCount(document) > ProMaskPressureReplay.MAX_DOCUMENT_DABS) return false
        val subjects = document.layers.mapNotNull { it.paintedMask?.subject }
        val legacySubjectSamples = subjects.sumOf {
            if (it.usesExtendedCoverage) 0L else it.mask.sampleSize.pixelCount
        }
        if (legacySubjectSamples > MAX_SUBJECT_SAMPLES ||
            subjects.sumOf { it.mask.sampleSize.pixelCount } > ProSubjectNativeWire.MAX_PIXELS) return false
        val sampledPixels = document.layers.sumOf(ProLayer::colorRangeMaskPixels)
        if (sampledPixels > ProColorRangeMask.MAX_DOCUMENT_PIXELS) return false
        val importedSamples = document.layers.sumOf { it.paintedMask?.importedPixelMask?.size?.pixelCount ?: 0L } +
            groups.sumOf { it.pixelBase?.plane?.size?.pixelCount ?: 0L }
        if (importedSamples > ProImportedPixelMask.MAX_DOCUMENT_SAMPLES) return false
        val layerRecipes = document.layers.mapNotNull {
            (it.compoundMask ?: it.paintedMask?.linkedSelection)?.selection
        }
        val recipes = layerRecipes + groups.mapNotNull { it.selection }
        return recipes.sumOf { it.participatingOperations } <= MAX_COMPOUND_OPERATIONS &&
            recipes.sumOf { it.participatingLassoPoints } <= MAX_COMPOUND_POINTS
    }

    private fun validEffectStacks(document: ProDocument): Boolean {
        val ids = mutableSetOf<String>()
        val masks = mutableSetOf<String>()
        for (layer in document.layers) {
            val stack = layer.effectStack ?: continue
            if (stack.owner != layer.effectOwner() || stack.effects.isEmpty() ||
                !layer.fixedEffectMaskBasesFit(document.canvasAspectRatio)) return false
            val expected = layer.boundPhotoSource()
            for (effect in stack.effects) {
                if (!ids.add(effect.id) || ids.size > MAX_EFFECT_INSTANCES) return false
                val bevel = effect.insetBevel
                if (bevel != null && (!bevel.belongsTo(layer) || bevel.source != expected)) return false
                val displacement = effect.displacement
                if (displacement != null && (!displacement.belongsTo(layer) || displacement.source != expected)) return false
                val mask = effect.paintedMask
                if (mask == null && effect.maskId != null) return false
                if (mask != null && (!mask.belongsTo(layer, effect) || mask.source != expected || !masks.add(mask.id))) {
                    return false
                }
            }
        }
        val groupMasks = document.layerTree?.groupEffectMasks.orEmpty()
        if (groupMasks.any { it.artboard != intendedCanvasSize(document) || !masks.add(it.id) }) return false
        var hasSoftShadow = false
        for (stack in document.layerTree?.groupEffectStacks.orEmpty()) {
            if (stack.effects.any { it.groupOuterStroke != null } &&
                !ProRaster.supportsGroupStroke(intendedCanvasSize(document))) return false
            for (effect in stack.effects) {
                if (!ids.add(effect.id) || ids.size > MAX_EFFECT_INSTANCES) return false
                if (effect.groupShadowSoftness > 0) hasSoftShadow = true
            }
        }
        return ids.intersect(masks).isEmpty() &&
            (!hasSoftShadow || ProRaster.supportsGroupExpandingEffectComposition(document))
    }

    private fun validCubicPaths(document: ProDocument): Boolean {
        val ids = mutableSetOf<String>()
        var contours = 0
        var nodes = 0
        for (layer in document.layers) {
            val path = layer.cubicPath ?: continue
            if (layer.kind != ProLayerKind.SHAPE || path.layerId != layer.layerId || !ids.add(path.id)) return false
            contours += path.contours.size
            nodes += path.contours.sumOf { it.nodes.size }
            if (contours > MAX_DOCUMENT_CUBIC_CONTOURS || nodes > MAX_DOCUMENT_CUBIC_NODES) return false
        }
        return true
    }

    internal fun sizedBlankCanvas(document: ProDocument): Boolean =
        document.layers.isEmpty() && document.canvasSize?.edge?.let { it <= MAX_EXPORT_EDGE } == true &&
            document.layerTree == null && document.linkedFinishes.isEmpty() &&
            document.savedSelections.channels.isEmpty() && document.savedColorRanges.ranges.isEmpty()

    private fun validBrushDynamics(document: ProDocument): Boolean {
        var samples = 0
        for (layer in document.layers) {
            val records = layer.brushDynamics
            if (records.isEmpty()) continue
            val strokes = layer.edits.creative.strokes
            if (layer.kind != ProLayerKind.DRAWING || records.size > strokes.size) return false
            var previous = -1
            for (item in records) {
                val ink = strokes.getOrNull(item.index) ?: return false
                if (item.index <= previous || item.dynamics.pressures.size != ink.points.size ||
                    ink.points.any { it.x !in 0f..1f || it.y !in 0f..1f } ||
                    ink.thickness !in .0015f..0.16f || ink.opacity !in 0f..1f) return false
                previous = item.index
                samples += item.dynamics.pressures.size
                if (samples > ProBrushDynamics.MAX_DOCUMENT_SAMPLES) return false
            }
        }
        return true
    }

    fun valid(document: ProDocument): Boolean =
        (document.sourceAspectRatio == null ||
            validSourceAspect(document.sourceAspectRatio)) &&
            (document.canvasSize == null || validSourceAspect(document.canvasSize.aspect)) &&
            (document.sourceCanvasSetup?.sourceAspectRatio?.let(::validSourceAspect) != false) &&
            (document.sourceCanvasSetup?.canvasSize?.aspect?.let(::validSourceAspect) != false) &&
            document.linkedFinishes.size <= MAX_LINKED_FINISHES &&
            (document.oraExternalText == null || document.layers.isNotEmpty()) &&
            (document.psdCopyright == null || document.layers.isNotEmpty()) &&
            (document.layers.size in 1..MAX_LAYERS || sizedBlankCanvas(document)) &&
            validHierarchy(document) &&
            document.layers.all { layer ->
                layer.precisionPng16?.let { reference ->
                    reference.source.bytes <= PrecisionPng16.MAX_SOURCE_BYTES && layer.kind == ProLayerKind.IMAGE &&
                        layer.sourceSize == reference.source.size
                } != false
            } &&
            ProLayerPrecision.validPhotoPerspectiveHierarchy(document) &&
            document.layers.mapNotNull(ProLayer::nativePlacementId).let { it.size == it.toSet().size } &&
            document.layers.mapNotNull(ProLayer::layerId).let { ids ->
                ids.size == ids.toSet().size && ids.all(::validId)
            } &&
            validMaskBudgets(document) &&
            validEffectStacks(document) &&
            validCubicPaths(document) && ProAuthoredClone.valid(document) && ProLiquifyRecord.valid(document) &&
            ProLocalToneRecord.valid(document) &&
            validBrushDynamics(document) &&
            document.layers.all { item ->
                val sourceValid = when (item.kind) {
                    ProLayerKind.IMAGE -> item.uri.startsWith("content://") && item.uri.length <= 4096
                    ProLayerKind.TEXT -> item.uri.isEmpty() &&
                        item.edits.creative.text.size == 1 &&
                        item.edits.creative.text[0].content.length <= 500
                    ProLayerKind.SHAPE -> item.uri.isEmpty() && if (item.cubicPath == null) {
                        item.edits.creative.shapes.size == 1
                    } else item.edits == EditDocument()
                    ProLayerKind.DRAWING -> item.uri.isEmpty() &&
                        item.edits.creative.strokes.size <= CreativeRaster.MAX_INK &&
                        item.edits.creative.strokes.all { it.points.size <= ProStrokeSampling.MAX_POINTS }
                    ProLayerKind.ADJUSTMENT -> item.uri.isEmpty()
                }
                sourceValid && (item.backdropGradient == null ||
                    (item.kind == ProLayerKind.SHAPE && item.layerId != null && item.cubicPath == null &&
                        item.edits.creative.shapes.singleOrNull()?.let { it.kind == ShapeKind.RECTANGLE && it.filled } == true)) &&
                    ProLayerPrecision.validLayer(item) &&
                    (item.sourceSize == null || item.kind == ProLayerKind.IMAGE) &&
                    (item.originalIdentity?.let { original ->
                        item.kind == ProLayerKind.IMAGE && item.layerId != null && item.nativePlacementId != null &&
                            item.sourceSize == original.size && item.declaredPhotoSources().all { it == original }
                    } != false) &&
                    (item.sourcePlacement == null ||
                        (item.kind == ProLayerKind.IMAGE && item.sourcePlacement.valid())) &&
                    item.name.isNotBlank() && item.name.length <= 42 &&
                    item.x.isFinite() && item.y.isFinite() && item.x in 0f..1f &&
                    item.y in 0f..1f && item.scale.isFinite() &&
                    item.scale in .1f..2f && item.opacity.isFinite() && item.opacity in 0f..1f &&
                    validSourceAspect(item.aspect) &&
                    item.rotationDegrees.isFinite() && item.rotationDegrees in -180f..180f &&
                    (item.mask == null || ((item.kind == ProLayerKind.IMAGE ||
                        (item.kind == ProLayerKind.ADJUSTMENT && item.mask.anchor == null)) &&
                        ProToolMath.valid(item.mask))) &&
                    (item.paintedMask?.let { painted ->
                        item.kind == ProLayerKind.IMAGE && item.mask == null &&
                            painted.layerId == item.layerId && painted.placementId == item.nativePlacementId &&
                            painted.source.size == item.sourceSize &&
                            (painted.attachment?.belongsIn(item, document.canvasAspectRatio) != false) &&
                            (painted.linkedSelection?.let { linked ->
                                linked.projectionFor(item, 64, 64, painted.attachment?.resolve(item)) != null
                            } != false)
                    } != false) &&
                    (item.compoundMask?.let { compound ->
                        item.mask == null && item.paintedMask == null && compound.selection.operations.isNotEmpty() &&
                            compound.projectionFor(item, 64, 64) != null
                    } != false) &&
                    item.retouches.size <= ProToolMath.MAX_RETOUCH &&
                    (item.retouches.isEmpty() || item.kind == ProLayerKind.IMAGE) &&
                    item.retouches.all(ProToolMath::valid) &&
                    item.effectAmount.isFinite() && item.effectAmount in 0f..1f &&
                    (item.effect == ProPixelEffect.NONE ||
                        item.kind == ProLayerKind.ADJUSTMENT)
            }

    // Projects saved before canvas dimensions were recorded keep a stable aspect-derived size.
    private const val DEFAULT_CANVAS_EDGE = 4096
    const val MAX_EXPORT_EDGE = 4096

    fun intendedCanvasSize(document: ProDocument): ProPixelSize =
        document.canvasSize ?: sizeAtAspect(document.canvasAspectRatio, DEFAULT_CANVAS_EDGE)

    fun withAspect(document: ProDocument, aspect: ProAspect): ProDocument = document.copy(
        aspect = aspect,
        sourceAspectRatio = null,
        canvasSize = sizeAtAspect(aspect.ratio, intendedCanvasSize(document).edge)
    )

    private fun sizeAtAspect(ratio: Float, edge: Int): ProPixelSize =
        if (ratio >= 1f) ProPixelSize(edge, (edge / ratio).toInt().coerceAtLeast(1))
        else ProPixelSize((edge * ratio).toInt().coerceAtLeast(1), edge)

    fun dimensions(aspect: ProAspect, maxEdge: Int, maxPixels: Long): Pair<Int, Int> =
        dimensions(aspect.ratio, maxEdge, maxPixels)

    fun dimensions(document: ProDocument, maxEdge: Int, maxPixels: Long): Pair<Int, Int> =
        dimensions(document.canvasAspectRatio, maxEdge, maxPixels)

    private fun dimensions(ratio: Float, maxEdge: Int, maxPixels: Long): Pair<Int, Int> {
        require(maxEdge in 64..5600 && maxPixels in 1024L..24_000_000L)
        require(validSourceAspect(ratio))
        val size = sizeAtAspect(ratio, maxEdge).within(maxEdge, maxPixels)
        return size.width to size.height
    }

    fun bounds(layer: ProLayer, canvasW: Int, canvasH: Int, imageW: Int, imageH: Int): ProRect {
        require(canvasW > 0 && canvasH > 0 && imageW > 0 && imageH > 0)
        val fit = kotlin.math.min(canvasW.toFloat() / imageW, canvasH.toFloat() / imageH)
        return fittedBounds(layer, canvasW, canvasH, imageW * fit, imageH * fit)
    }

    /** Geometry for layer guides and hit targets uses the stored source ratio. */
    fun bounds(layer: ProLayer, canvasW: Int, canvasH: Int): ProRect {
        require(canvasW > 0 && canvasH > 0 && validSourceAspect(layer.aspect))
        val fittedWidth = minOf(canvasW.toFloat(), canvasH * layer.aspect)
        val fittedHeight = fittedWidth / layer.aspect
        return fittedBounds(layer, canvasW, canvasH, fittedWidth, fittedHeight)
    }

    private fun fittedBounds(
        layer: ProLayer, canvasW: Int, canvasH: Int, fittedWidth: Float, fittedHeight: Float
    ): ProRect {
        val scale = layer.scale.coerceIn(.1f, 2f)
        val halfW = fittedWidth * scale / 2f
        val halfH = fittedHeight * scale / 2f
        val x = layer.x.coerceIn(0f, 1f) * canvasW
        val y = layer.y.coerceIn(0f, 1f) * canvasH
        return ProRect(x - halfW, y - halfH, x + halfW, y + halfH)
    }

    /**
     * Retouch points belong to the source image, not the output canvas.
     * Undo scale/move/rotation before sampling; taps outside the image are rejected.
     */
    fun canvasToImageNormalized(
        layer: ProLayer,
        canvasWidth: Int,
        canvasHeight: Int,
        canvasPoint: BrushPoint
    ): BrushPoint? {
        if (layer.kind != ProLayerKind.IMAGE || canvasWidth <= 0 || canvasHeight <= 0 ||
            !validSourceAspect(layer.aspect))
            return null
        val advanced = layer.advancedPrecision
        if (advanced != null) {
            val projection = ProLayerPrecision.projection(layer, canvasWidth, canvasHeight) ?: return null
            val local = projection.hit(ProGeometryPoint((canvasPoint.x * canvasWidth).toDouble(),
                (canvasPoint.y * canvasHeight).toDouble())) ?: return null
            return BrushPoint(local.x.toFloat(), local.y.toFloat())
        }
        val rect = bounds(layer, canvasWidth, canvasHeight)
        val centerX = layer.x * canvasWidth
        val centerY = layer.y * canvasHeight
        val rx = canvasPoint.x * canvasWidth - centerX
        val ry = canvasPoint.y * canvasHeight - centerY
        val radians = -layer.rotationDegrees * kotlin.math.PI / 180.0
        val cos = kotlin.math.cos(radians).toFloat()
        val sin = kotlin.math.sin(radians).toFloat()
        val x = centerX + rx * cos - ry * sin
        val y = centerY + rx * sin + ry * cos
        val u = (x - rect.left) / (rect.right - rect.left)
        val v = (y - rect.top) / (rect.bottom - rect.top)
        return if (u.isFinite() && v.isFinite() && u in 0f..1f && v in 0f..1f)
            BrushPoint(u, v) else null
    }

    fun insert(document: ProDocument, layer: ProLayer): ProDocument? {
        if (document.layers.size >= MAX_LAYERS) return null
        val tree = document.layerTree ?: return document.copy(layers = document.layers + layer)
        val identified = if (layer.layerId == null) layer.withNewLayerId() else layer
        val next = tree.append(requireNotNull(identified.layerId)) ?: return null
        return document.copy(layers = document.layers + identified).withLayerTree(next)
    }

    /** Index zero is the bottommost layer; final element is the topmost. */
    fun move(layers: List<ProLayer>, from: Int, to: Int): List<ProLayer> {
        if (from !in layers.indices || to !in layers.indices || from == to) return layers
        return layers.toMutableList().apply { add(to, removeAt(from)) }
    }
}
