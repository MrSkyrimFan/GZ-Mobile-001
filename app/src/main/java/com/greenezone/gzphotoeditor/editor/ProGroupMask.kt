package com.greenezone.gzphotoeditor.editor

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Editable composition or effect coverage on a Group artboard. The optional effect identity
 * fences reduced-opacity paint from whole-Group masks. Placement transforms all coverage together.
 */
data class ProGroupMask(
    val id: String,
    val groupId: String,
    val artboard: ProPixelSize,
    val selection: ProCompoundSelection? = null,
    val coverage: ProMaskCoverage = ProMaskCoverage(),
    val enabled: Boolean = true,
    val density: Int = 255,
    val inverted: Boolean = false,
    val version: Int = VERSION,
    val pixelBase: ProGroupMaskPixelBase? = null,
    val placement: ProGroupMaskPlacement = ProGroupMaskPlacement(),
    /** Reduced-opacity paint is bound to one effect, never the whole Group contribution. */
    val effectId: String? = null
) {
    init {
        require(version == VERSION && id != groupId && validGroupMaskId(id) && validGroupMaskId(groupId))
        require(ProMath.validSourceAspect(artboard.aspect) && density in 0..255)
        require(pixelBase == null || (selection == null && pixelBase.fits(artboard)))
        require(effectId == null || (validGroupMaskId(effectId) && effectId != id && effectId != groupId &&
            pixelBase == null && placement.canvasExtent == null))
        require(coverage.strokes.all {
            (it.opacityPercent == 100 || effectId != null) &&
                it.reservedDabs(artboard) <= ProMaskPressureReplay.MAX_DABS
        })
    }

    internal val hasPressure: Boolean get() = coverage.strokes.any { it.pressureSamples != null }
    internal val hasFlow: Boolean get() = coverage.strokes.any { it.flowPercent != null }

    /** A different edge adjustment must be cleared before replacing it. */
    internal fun editableEdgeRadius(step: ProAuthoredSelectionStep): Int? {
        val recipe = selection ?: return null
        if (recipe.operations.isEmpty() || artboard.edge > ProMath.MAX_EXPORT_EDGE) return null
        val refinement = if (recipe.hasCoverageCombinations) {
            if (!recipe.canRefineCoverage) return null
            recipe.terminalCoverageRefinement
        } else {
            if (recipe.hasGroups || recipe.refinedInversionCount != 0) return null
            recipe.refinement
        }
        if (refinement != null && refinement.step != step) return null
        return refinement?.radiusPx ?: 0
    }

    internal fun withEdgeRefinement(step: ProAuthoredSelectionStep, radius: Int): ProGroupMask {
        val originalRadius = editableEdgeRadius(step) ?: return this
        if (radius == originalRadius || radius !in 0..ProSelectionRefinement.MAX_RADIUS) return this
        val recipe = requireNotNull(selection)
        if (radius == 0) return copy(selection = recipe.undoStep())
        val previous = if (recipe.hasCoverageCombinations) recipe.terminalCoverageRefinement else recipe.refinement
        val authored = ProAuthoredSelectionRefinement(previous?.artboard ?: artboard, step, radius)
        val refined = if (recipe.hasCoverageCombinations) {
            recipe.refineCoverage(authored) ?: return this
        } else {
            ProCompoundSelection(recipe.operations, authored)
        }
        return copy(selection = refined)
    }

    fun append(stroke: ProMaskStroke): ProGroupMask? = try {
        copy(coverage = ProMaskCoverage(coverage.strokes + stroke))
    } catch (_: IllegalArgumentException) { null }

    /** Projects normalized artboard input into the same mask space used by replay. */
    internal fun pointAt(x: Double, y: Double): ProMaskPoint? {
        val localX: Double
        val localY: Double
        if (placement.isRotated) {
            val projection = placement.projection(artboard, 1.0, 1.0) ?: return null
            val inverse = projection.inverseCoefficients()
            val dx = x - projection.originX
            val dy = y - projection.originY
            localX = inverse[0] * dx + inverse[1] * dy
            localY = inverse[2] * dx + inverse[3] * dy
        } else {
            localX = (x / placement.referenceWidth(1.0) - placement.originX) / placement.scale
            localY = (y / placement.referenceHeight(1.0) - placement.originY) / placement.scale
        }
        if (localX !in 0.0..1.0 || localY !in 0.0..1.0) return null
        return ProMaskPoint(localX.toFloat(), localY.toFloat())
    }

    internal fun samplerFor(
        ownerGroupId: String, outputSize: ProPixelSize, checkActive: () -> Unit = {}
    ): ProGroupMaskSampler? {
        if (ownerGroupId != groupId || !ProMath.validSourceAspect(outputSize.aspect)) return null
        val projection = placement.projection(artboard, outputSize.width.toDouble(), outputSize.height.toDouble())
            ?: return null
        checkActive()
        return ProGroupMaskSampler(this, outputSize, projection, checkActive)
    }

    companion object {
        const val VERSION = 1
    }
}

/** Keeps a Group mask's existing pixel coordinates when only the canvas extent changes. */
data class ProGroupMaskCanvasExtent(val reference: ProPixelSize, val canvas: ProPixelSize) {
    init {
        require(reference != canvas)
        require(listOf(reference, canvas).all {
            it.edge <= ProMath.MAX_EXPORT_EDGE && ProMath.validSourceAspect(it.aspect)
        })
    }
}

/** Uniform scale and clockwise rotation about the authored artboard center, followed by the offset. */
data class ProGroupMaskPlacement(
    val x: Double = 0.0, val y: Double = 0.0, val linked: Boolean = false,
    val scalePercent: Int = DEFAULT_SCALE_PERCENT,
    val rotationHundredths: Int = 0,
    val canvasExtent: ProGroupMaskCanvasExtent? = null
) {
    init {
        require(x in -1.0..1.0 && y in -1.0..1.0 && scalePercent in MIN_SCALE_PERCENT..MAX_SCALE_PERCENT)
        require(rotationHundredths in MIN_ROTATION_HUNDREDTHS..MAX_ROTATION_HUNDREDTHS)
    }

    internal val isScaled: Boolean get() = scalePercent != DEFAULT_SCALE_PERCENT
    internal val isRotated: Boolean get() = rotationHundredths != 0
    internal val isDefault: Boolean
        get() = x == 0.0 && y == 0.0 && !linked && !isScaled && !isRotated && canvasExtent == null
    internal val scale: Double get() = scalePercent / DEFAULT_SCALE_PERCENT.toDouble()
    internal val originX: Double get() = if (isScaled) x + (1.0 - scale) / 2.0 else x
    internal val originY: Double get() = if (isScaled) y + (1.0 - scale) / 2.0 else y

    internal fun referenceWidth(outputWidth: Double): Double =
        canvasExtent?.let { outputWidth / it.canvas.width * it.reference.width } ?: outputWidth

    internal fun referenceHeight(outputHeight: Double): Double =
        canvasExtent?.let { outputHeight / it.canvas.height * it.reference.height } ?: outputHeight

    internal fun projection(
        artboard: ProPixelSize, outputWidth: Double, outputHeight: Double
    ): ProSelectionProjection? {
        val width = referenceWidth(outputWidth)
        val height = referenceHeight(outputHeight)
        val radians = rotationHundredths * (Math.PI / 18_000)
        val cosine = when (rotationHundredths) {
            0 -> 1.0
            -9_000, 9_000 -> 0.0
            -18_000, 18_000 -> -1.0
            else -> cos(radians)
        }
        val sine = when (rotationHundredths) {
            0, -18_000, 18_000 -> 0.0
            -9_000 -> -1.0
            9_000 -> 1.0
            else -> sin(radians)
        }
        // Rotate in authored pixels before mapping the normalized result to the output size.
        val aspect = artboard.width.toDouble() / artboard.height
        val xx = scale * cosine
        val yy = xx
        val xy = scale * sine * aspect
        val yx = -scale * sine / aspect
        val left = (if (isRotated) .5 + x - (xx + yx) * .5 else originX) * width
        val top = (if (isRotated) .5 + y - (xy + yy) * .5 else originY) * height
        val xAxisX = width * xx
        val xAxisY = if (isRotated) height * xy else 0.0
        val yAxisX = if (isRotated) width * yx else 0.0
        val yAxisY = height * yy
        val extent = maxOf(outputWidth, outputHeight, width * scale, height * scale,
            abs(left), abs(top), abs(xAxisX), abs(xAxisY), abs(yAxisX), abs(yAxisY))
        if (extent > ProSelectionProjection.MAX_AFFINE_MAGNITUDE) return null
        return ProSelectionProjection(left, top, xAxisX, xAxisY, yAxisX, yAxisY)
    }

    internal fun translated(dx: Double, dy: Double): ProGroupMaskPlacement? {
        val nextX = x + dx / referenceWidth(1.0)
        val nextY = y + dy / referenceHeight(1.0)
        if (nextX !in -1.0..1.0 || nextY !in -1.0..1.0) return null
        return copy(x = nextX, y = nextY)
    }

    companion object {
        internal const val DEFAULT_SCALE_PERCENT = 100
        internal const val MIN_SCALE_PERCENT = 25
        internal const val MAX_SCALE_PERCENT = 400
        internal const val MIN_ROTATION_HUNDREDTHS = -18_000
        internal const val MAX_ROTATION_HUNDREDTHS = 18_000
    }
}

/** Immutable imported alpha on a bounded, whole-pixel rectangle of the owning group's artboard. */
data class ProGroupMaskPixelBase internal constructor(val left: Int, val top: Int, val plane: ProImportedPixelMask) {
    init {
        require(left >= 0 && top >= 0)
    }

    internal fun fits(artboard: ProPixelSize): Boolean =
        left.toLong() + plane.size.width <= artboard.width && top.toLong() + plane.size.height <= artboard.height

    internal fun write(
        artboard: ProPixelSize, region: ProMaskRegion, output: IntArray, checkActive: () -> Unit
    ) {
        val size = plane.size
        val scaleX = artboard.width.toDouble() / size.width
        val scaleY = artboard.height.toDouble() / size.height
        val local = region.copy(
            firstX = (region.firstX * artboard.width - left) / size.width,
            firstY = (region.firstY * artboard.height - top) / size.height,
            columnX = region.columnX * scaleX, columnY = region.columnY * scaleY,
            rowX = region.rowX * scaleX, rowY = region.rowY * scaleY
        )
        plane.write(local, output, checkActive)
        // The photo sampler's neutral exterior is zero. A PSD folder also carries a declared
        // exterior, and its right and bottom edges belong to that exterior.
        val axisAligned = local.columnY == 0.0 && local.rowX == 0.0
        for (row in 0 until local.height) {
            checkActive()
            val r = local.rowOffset + row
            val start = row * local.width
            if (axisAligned) {
                val y = local.firstY + r * local.rowY
                if (y < 0.0 || y >= 1.0) output.fill(plane.outside, start, start + local.width)
                else for (column in 0 until local.width) {
                    val x = local.firstX + (local.columnOffset + column) * local.columnX
                    if (x < 0.0 || x >= 1.0) output[start + column] = plane.outside
                }
                continue
            }
            for (column in 0 until local.width) {
                val c = local.columnOffset + column
                val x = local.firstX + (c * local.columnX + r * local.rowX)
                val y = local.firstY + (c * local.columnY + r * local.rowY)
                if (x < 0.0 || x >= 1.0 || y < 0.0 || y >= 1.0) output[start + column] = plane.outside
            }
        }
    }
}

private val groupMaskIdPattern = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
private fun validGroupMaskId(id: String): Boolean =
    id != "00000000-0000-0000-0000-000000000000" && groupMaskIdPattern.matches(id)

/** One render worker uses a shared, normalized artboard projection for all tiles. */
internal class ProGroupMaskSampler(
    private val mask: ProGroupMask,
    private val outputSize: ProPixelSize,
    private val projection: ProSelectionProjection,
    checkActive: () -> Unit
) {
    private val active = mask.enabled && mask.density != 0
    private val placement = mask.placement
    private val vector = if (active) mask.selection?.coverageSampler(projection) else null
    private val inverse = if (active && placement.isRotated &&
        (mask.pixelBase != null || mask.coverage.strokes.isNotEmpty())) projection.inverseCoefficients() else null
    private val paint = if (active && mask.coverage.strokes.isNotEmpty())
        mask.coverage.sampler(mask.artboard.width, mask.artboard.height, checkActive) else null
    private var bytes = ByteArray(0)
    private var base = IntArray(0)

    /** Accepts artboard pixel coordinates, including its border, and rejects points outside. */
    fun pointAt(x: Double, y: Double): ProMaskPoint? {
        if (x !in 0.0..outputSize.width.toDouble() || y !in 0.0..outputSize.height.toDouble()) return null
        return mask.pointAt(x / outputSize.width, y / outputSize.height)
    }

    private fun maskRegion(tile: ProSelectionTile): ProMaskRegion {
        val rotated = inverse
        if (rotated != null) {
            val dx = .5 - projection.originX
            val dy = .5 - projection.originY
            return ProMaskRegion(
                width = tile.width, height = tile.height,
                firstX = rotated[0] * dx + rotated[1] * dy,
                firstY = rotated[2] * dx + rotated[3] * dy,
                columnX = rotated[0], columnY = rotated[2],
                rowX = rotated[1], rowY = rotated[3],
                columnOffset = tile.columnOffset, rowOffset = tile.rowOffset
            )
        }
        val width = placement.referenceWidth(outputSize.width.toDouble())
        val height = placement.referenceHeight(outputSize.height.toDouble())
        return ProMaskRegion(
            width = tile.width, height = tile.height,
            firstX = (.5 / width - placement.originX) / placement.scale,
            firstY = (.5 / height - placement.originY) / placement.scale,
            columnX = (1 / width) / placement.scale, columnY = 0.0,
            rowX = 0.0, rowY = (1 / height) / placement.scale,
            columnOffset = tile.columnOffset, rowOffset = tile.rowOffset
        )
    }

    /**
     * Samples the vector or imported base, applies ordered paint, then applies inversion
     * and density. Density 0 and a disabled mask reveal the contribution. Outside the artboard
     * is zero. The tile is only copied to [output] after completion.
     */
    fun fill(tile: ProSelectionTile, output: ByteArray, checkActive: () -> Unit = {}) {
        require(output.size >= tile.size)
        checkActive()
        if (bytes.size < tile.size) bytes = ByteArray(tile.size)
        if (active) {
            if (base.size < tile.size) base = IntArray(tile.size)
            val pixelBase = mask.pixelBase
            val region = if (pixelBase != null || paint != null) maskRegion(tile) else null
            when {
                pixelBase != null -> pixelBase.write(mask.artboard, requireNotNull(region), base, checkActive)
                vector != null -> {
                    vector(tile, bytes, checkActive)
                    for (index in 0 until tile.size) base[index] = bytes[index].toInt() and 255
                }
                else -> base.fill(255, toIndex = tile.size)
            }
            if (paint != null) paint.apply(requireNotNull(region), base, checkActive)
        }
        for (row in 0 until tile.height) {
            checkActive()
            val rowInside = tile.rowOffset + row in 0 until outputSize.height
            val offset = row * tile.width
            for (column in 0 until tile.width) {
                val index = offset + column
                bytes[index] = when {
                    !rowInside || tile.columnOffset + column !in 0 until outputSize.width -> 0.toByte()
                    !active -> (-1).toByte()
                    else -> {
                        val gray = if (mask.inverted) 255 - base[index] else base[index]
                        (255 - ((255 - gray) * mask.density + 127) / 255).toByte()
                    }
                }
            }
        }
        checkActive()
        bytes.copyInto(output, endIndex = tile.size)
    }
}
