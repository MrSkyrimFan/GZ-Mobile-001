package com.greenezone.gzphotoeditor.editor

import android.graphics.Matrix

/** Authored coverage and refinement copied from the filter's original photo. */
data class ProEffectMaskRange(
    val selection: ProColorRangeMask,
    val refinement: ProColorRangeRefinement,
    /** Null uses original photo coordinates. An attachment can be fixed or keep an offset from the photo. */
    val fixedAttachment: ProPaintedMaskAttachment? = null,
    val fixedBaseMirrored: Boolean = false
) {
    init {
        require(fixedAttachment?.isFilterBaseAttachment() != false)
        require(!fixedBaseMirrored || fixedAttachment?.linked == false)
    }
}

internal fun ProPaintedMaskAttachment.isFilterBaseAttachment(): Boolean = mask.scale in .1f..2f

internal fun ProEffectMaskRange.linkKeepingPosition(layer: ProLayer, artboardAspect: Float): ProEffectMaskRange? {
    val fixed = fixedAttachment ?: return null
    val mirrored = layer.edits.mirrored
    if (fixed.linked || fixedBaseMirrored != mirrored ||
        !fixed.belongsIn(layer, artboardAspect, allowHorizontalFlip = true)) return null
    val photo = ProMaskArtboardPose.photo(layer)
    if (fixed.mask == photo) return copy(fixedAttachment = null, fixedBaseMirrored = false)

    val link = fixed.copy(linkedPhoto = photo)
    if (!mirrored) return copy(fixedAttachment = link)

    // Store the pre-reflection pose so the mirrored photo resolves to the exact fixed coverage.
    val pose = link.resolve(layer)
    if (!pose.isSerializable() || pose == photo) return null
    val reflected = link.copy(mask = pose)
    if (reflected.resolve(layer) != fixed.mask) return null
    return copy(fixedAttachment = reflected, fixedBaseMirrored = false)
}

internal fun supportsFixedEffectMaskBase(layer: ProLayer, artboardAspect: Float): Boolean =
    ProPaintedMaskAttachment.supports(layer, artboardAspect, allowHorizontalFlip = true)

internal fun ProLayer.canFlipFilterPhoto(artboardAspect: Float): Boolean =
    effectStack?.effects?.any { it.paintedMask?.refinedRange != null } == true &&
        paintedMask?.attachment == null && retouches.isEmpty() &&
        supportsFixedEffectMaskBase(this, artboardAspect)

internal val ProLayer.hasFixedEffectMaskBase: Boolean
    get() = effectStack?.effects?.any { it.paintedMask?.refinedRange?.fixedAttachment != null } == true

internal val ProLayer.hasLinkedEffectMaskBase: Boolean
    get() = effectStack?.effects?.any { it.paintedMask?.refinedRange?.fixedAttachment?.linked == true } == true

internal val ProLayer.hasMirroredLinkedEffectMaskBase: Boolean
    get() = edits.mirrored && hasLinkedEffectMaskBase

internal fun ProEffectMaskRange.mirroredIn(layer: ProLayer): Boolean =
    if (fixedAttachment?.linked == false) fixedBaseMirrored else layer.edits.mirrored

internal val ProLayer.hasRotatedFixedEffectMaskBase: Boolean
    get() = effectStack?.effects?.any { effect ->
        val fixed = effect.paintedMask?.refinedRange?.fixedAttachment
        fixed != null && (rotationDegrees != 0f || fixed.mask.rotationDegrees != 0f)
    } == true

internal val ProLayer.hasMirroredFixedEffectMaskBase: Boolean
    get() = effectStack?.effects?.any { effect ->
        val range = effect.paintedMask?.refinedRange
        range?.fixedAttachment != null && (edits.mirrored || range.fixedBaseMirrored)
    } == true

internal fun ProLayer.fixedEffectMaskBasesFit(artboardAspect: Float): Boolean =
    effectStack?.effects?.all { effect ->
        val fixed = effect.paintedMask?.refinedRange?.fixedAttachment
        when {
            fixed == null -> true
            fixed.linked -> fixed.belongsIn(this, artboardAspect, allowHorizontalFlip = true)
            else -> fixed.artboardAspect == artboardAspect && supportsFixedEffectMaskBase(this, artboardAspect)
        }
    } != false

/** Editable coverage belongs to one effect and one verified original Photo layer. */
data class ProPaintedEffectMask(
    val id: String,
    val effectId: String,
    val layerId: String,
    val placementId: String,
    val source: ProMaskSourceRef,
    val coverage: ProMaskCoverage = ProMaskCoverage(),
    val refinedRange: ProEffectMaskRange? = null,
    val enabled: Boolean = true
) {
    init {
        require(ProMath.validId(id) && ProMath.validId(effectId) && ProMath.validId(layerId))
        require(id != effectId && placementId.isNotBlank() && placementId.length <= 80)
        require(refinedRange == null || refinedRange.selection.size == source.size)
        require(coverage.strokes.all {
            it.reservedDabs(source.size) <= ProMaskPressureReplay.MAX_DABS
        })
    }

    internal val hasPressure: Boolean get() = coverage.strokes.any { it.pressureSamples != null }
    internal val hasOpacity: Boolean get() = coverage.strokes.any { it.opacityPercent < 100 }
    internal val hasFlow: Boolean get() = coverage.strokes.any { it.flowPercent != null }

    internal fun belongsTo(layer: ProLayer, effect: ProEffectInstance): Boolean =
        layer.kind == ProLayerKind.IMAGE && layer.layerId == layerId && layer.nativePlacementId == placementId &&
            layer.sourceSize == source.size && effect.id == effectId && effect.maskId == id
}

internal fun ProLayer.effectMaskSource(): ProMaskSourceRef? =
    effectStack?.effects?.firstNotNullOfOrNull { it.paintedMask?.source }

internal fun ProLayer.colorRangeMaskPixels(): Long =
    (paintedMask?.colorRange?.size?.pixelCount ?: 0L) + effectStack?.effects.orEmpty().sumOf {
        it.paintedMask?.refinedRange?.selection?.size?.pixelCount ?: 0L
    }

internal fun ProLayer.insetBevelSource(): ProMaskSourceRef? =
    effectStack?.effects?.firstNotNullOfOrNull { it.insetBevel?.source }

internal fun ProLayer.displacementSource(): ProMaskSourceRef? =
    effectStack?.effects?.firstNotNullOfOrNull { it.displacement?.source }

internal fun ProLayer.boundPhotoSource(): ProMaskSourceRef? =
    paintedMask?.source ?: authoredClone?.source ?: authoredHeal?.source ?: effectMaskSource() ?: liquify?.source
        ?: insetBevelSource() ?: displacementSource() ?: localTone?.source ?: originalIdentity

internal fun ProLayer.declaredPhotoSources(): List<ProMaskSourceRef> = buildList {
    addAll(listOfNotNull(paintedMask?.source, authoredClone?.source, authoredHeal?.source, liquify?.source, localTone?.source))
    for (effect in effectStack?.effects.orEmpty()) {
        addAll(listOfNotNull(effect.paintedMask?.source, effect.spatialSource))
    }
}

internal fun ProLayer.rebindEffectMaskPlacement(): ProLayer {
    val stack = effectStack ?: return this
    if (stack.effects.none { it.paintedMask != null || it.spatialSource != null }) return this
    val placement = requireNotNull(nativePlacementId)
    return copy(effectStack = ProEffectStack(stack.owner, stack.effects.map { effect ->
        val mask = effect.paintedMask?.copy(placementId = placement)
        val bevel = effect.insetBevel?.copy(placementId = placement)
        effect.copy(paintedMask = mask, insetBevel = bevel,
            displacement = effect.displacement?.copy(placementId = placement))
    }))
}

/** Resolves the attachment once for either prepared image pixels or artboard inspection. */
internal class ProEffectMaskBaseGrid(
    private val artboard: ProPixelSize,
    private val grid: ProPixelSize,
    private val bounds: ProRect,
    private val layer: ProLayer,
    private val preparedImage: Boolean = false
) {
    fun projection(range: ProEffectMaskRange): (ProMaskRegion) -> ProMaskRegion {
        val pose = requireNotNull(range.fixedAttachment).resolve(layer)
        val mirrored = range.mirroredIn(layer)
        val fixed = pose.bounds(layer.aspect, artboard.width, artboard.height)
        val width = (fixed.right - fixed.left).toDouble()
        val height = (fixed.bottom - fixed.top).toDouble()
        val stepX = (bounds.right - bounds.left).toDouble() / grid.width
        val stepY = (bounds.bottom - bounds.top).toDouble() / grid.height
        val centerX = bounds.left.toDouble() + stepX / 2
        val centerY = bounds.top.toDouble() + stepY / 2
        // Prepared pixels need the same turn as the placed image. Inspection already uses artboard pixels.
        val toFixed = Matrix().apply {
            if (preparedImage) {
                setRotate(layer.rotationDegrees, layer.x * artboard.width, layer.y * artboard.height)
            }
            postRotate(-pose.rotationDegrees, pose.x * artboard.width, pose.y * artboard.height)
        }
        val affine = FloatArray(9).also(toFixed::getValues)
        val xx = affine[Matrix.MSCALE_X].toDouble()
        val xy = affine[Matrix.MSKEW_X].toDouble()
        val yx = affine[Matrix.MSKEW_Y].toDouble()
        val yy = affine[Matrix.MSCALE_Y].toDouble()
        val firstX = (xx * centerX + xy * centerY + affine[Matrix.MTRANS_X] - fixed.left) / width
        val firstY = (yx * centerX + yy * centerY + affine[Matrix.MTRANS_Y] - fixed.top) / height
        // Fixed coverage keeps its captured orientation. Linked coverage follows the photo's reflection.
        val directionX = if (mirrored) -1.0 else 1.0
        return { region ->
            region.copy(firstX = if (mirrored) 1.0 - firstX else firstX, firstY = firstY,
                columnX = directionX * xx * stepX / width, columnY = yx * stepX / height,
                rowX = directionX * xy * stepY / width, rowY = yy * stepY / height)
        }
    }
}

/** Shares original-pixel range and stroke compositing between effect tiles and mask inspection. */
internal class ProEffectMaskCoverageSampler(
    mask: ProPaintedEffectMask,
    checkActive: () -> Unit,
    fixedGrid: ProEffectMaskBaseGrid? = null
) {
    private val strokes = mask.coverage.sampler(mask.source.size.width, mask.source.size.height, checkActive)
    private val base = mask.refinedRange?.let {
        ProColorRangeRefinedCoverage.build(it.selection, it.refinement, checkActive)
    }

    private val fixedBaseRegion = mask.refinedRange?.let { range ->
        range.takeIf { it.fixedAttachment != null }?.let { requireNotNull(fixedGrid).projection(it) }
    }

    fun write(region: ProMaskRegion, output: IntArray, checkActive: () -> Unit) {
        if (base == null) {
            strokes.write(region, output, checkActive)
        } else {
            base.write(fixedBaseRegion?.invoke(region) ?: region, output, checkActive)
            strokes.apply(region, output, checkActive)
        }
    }
}

/** Projects prepared image pixels into the filter mask's original photo coordinates. */
internal class ProEffectImageMaskTiles(
    private val stack: ProEffectStack,
    layer: ProLayer,
    decodedSize: ProPixelSize,
    width: Int,
    height: Int,
    artboard: ProPixelSize,
    private val checkActive: () -> Unit
) : ProEffectMaskReader {
    private val masks = stack.effects.associateBy(ProEffectInstance::id)
    private val samplers = mutableMapOf<String, ProEffectMaskCoverageSampler>()
    private val fixedGrid = if (stack.effects.any { it.paintedMask?.refinedRange?.fixedAttachment != null }) {
        ProEffectMaskBaseGrid(
            artboard, ProPixelSize(width, height), ProMath.bounds(layer, artboard.width, artboard.height),
            layer, preparedImage = true
        )
    } else null
    private val sourceX: DoubleArray
    private val sourceY: DoubleArray

    init {
        require(stack.owner == layer.effectOwner() && stack.owner.scope == ProEffectScope.LAYER_CONTENT)
        val neutral = PhotoGeometryPlan(decodedSize.width, decodedSize.height, PhotoGeometry.from(EditDocument()))
        val edited = PhotoGeometryPlan(decodedSize.width, decodedSize.height, PhotoGeometry.from(layer.edits))
        require(edited.width == width && edited.height == height)
        val editedToSource = Matrix()
        check(edited.projectFrom(neutral).fromAuthoring.invert(editedToSource))
        val inverse = FloatArray(9).also(editedToSource::getValues)
        check(inverse[Matrix.MPERSP_0] == 0f && inverse[Matrix.MPERSP_1] == 0f && inverse[Matrix.MPERSP_2] == 1f)
        sourceX = doubleArrayOf(inverse[Matrix.MSCALE_X].toDouble() / decodedSize.width,
            inverse[Matrix.MSKEW_X].toDouble() / decodedSize.width,
            inverse[Matrix.MTRANS_X].toDouble() / decodedSize.width)
        sourceY = doubleArrayOf(inverse[Matrix.MSKEW_Y].toDouble() / decodedSize.height,
            inverse[Matrix.MSCALE_Y].toDouble() / decodedSize.height,
            inverse[Matrix.MTRANS_Y].toDouble() / decodedSize.height)
    }

    override fun read(
        owner: ProEffectOwner, effectId: String, maskId: String, tile: ProEffectTile, coverage: IntArray
    ): Boolean {
        if (owner != stack.owner) return false
        val mask = masks[effectId]?.paintedMask ?: return false
        if (mask.id != maskId || mask.effectId != effectId) return false
        if (!mask.enabled) {
            coverage.fill(255, toIndex = tile.width * tile.height)
            return true
        }
        val sampler = samplers.getOrPut(maskId) {
            ProEffectMaskCoverageSampler(mask, checkActive, fixedGrid)
        }
        val region = ProMaskRegion(tile.width, tile.height,
            sourceX[0] * .5 + sourceX[1] * .5 + sourceX[2],
            sourceY[0] * .5 + sourceY[1] * .5 + sourceY[2],
            sourceX[0], sourceY[0], sourceX[1], sourceY[1],
            tile.left, tile.top)
        sampler.write(region, coverage, checkActive)
        return true
    }
}
