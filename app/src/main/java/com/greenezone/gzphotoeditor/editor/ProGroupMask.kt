package com.greenezone.gzphotoeditor.editor

/**
 * An editable mask on a group contribution. Its reference artboard defines the brush metric.
 * Its placement transforms all coverage together in normalized artboard coordinates.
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
    val placement: ProGroupMaskPlacement = ProGroupMaskPlacement()
) {
    init {
        require(version == VERSION && id != groupId && validGroupMaskId(id) && validGroupMaskId(groupId))
        require(ProMath.validSourceAspect(artboard.aspect) && density in 0..255)
        require(pixelBase == null || (selection == null && pixelBase.fits(artboard)))
        require(coverage.strokes.all {
            it.opacityPercent == 100 && it.reservedDabs(artboard) <= ProMaskPressureReplay.MAX_DABS
        })
    }

    internal val hasPressure: Boolean get() = coverage.strokes.any { it.pressureSamples != null }
    internal val hasFlow: Boolean get() = coverage.strokes.any { it.flowPercent != null }

    fun append(stroke: ProMaskStroke): ProGroupMask? = try {
        copy(coverage = ProMaskCoverage(coverage.strokes + stroke))
    } catch (_: IllegalArgumentException) { null }

    /** Projects normalized artboard input into the same mask space used by replay. */
    internal fun pointAt(x: Double, y: Double): ProMaskPoint? {
        val localX = (x - placement.originX) / placement.scale
        val localY = (y - placement.originY) / placement.scale
        if (localX !in 0.0..1.0 || localY !in 0.0..1.0) return null
        return ProMaskPoint(localX.toFloat(), localY.toFloat())
    }

    internal fun samplerFor(
        ownerGroupId: String, outputSize: ProPixelSize, checkActive: () -> Unit = {}
    ): ProGroupMaskSampler? {
        if (ownerGroupId != groupId || !ProMath.validSourceAspect(outputSize.aspect)) return null
        val extent = maxOf(outputSize.edge.toDouble(), outputSize.edge * placement.scale,
            kotlin.math.abs(placement.originX * outputSize.width), kotlin.math.abs(placement.originY * outputSize.height))
        if (extent > ProSelectionProjection.MAX_AFFINE_MAGNITUDE) return null
        checkActive()
        return ProGroupMaskSampler(this, outputSize, checkActive)
    }

    companion object {
        const val VERSION = 1
    }
}

/** Uniform scale about the authored artboard center, followed by the group mask's offset. */
data class ProGroupMaskPlacement(
    val x: Double = 0.0, val y: Double = 0.0, val linked: Boolean = false,
    val scalePercent: Int = DEFAULT_SCALE_PERCENT
) {
    init {
        require(x in -1.0..1.0 && y in -1.0..1.0 && scalePercent in MIN_SCALE_PERCENT..MAX_SCALE_PERCENT)
    }

    internal val isScaled: Boolean get() = scalePercent != DEFAULT_SCALE_PERCENT
    internal val isDefault: Boolean get() = x == 0.0 && y == 0.0 && !linked && !isScaled
    internal val scale: Double get() = scalePercent / DEFAULT_SCALE_PERCENT.toDouble()
    internal val originX: Double get() = if (isScaled) x + (1.0 - scale) / 2.0 else x
    internal val originY: Double get() = if (isScaled) y + (1.0 - scale) / 2.0 else y

    internal fun translated(dx: Double, dy: Double): ProGroupMaskPlacement? {
        val nextX = x + dx
        val nextY = y + dy
        if (nextX !in -1.0..1.0 || nextY !in -1.0..1.0) return null
        return copy(x = nextX, y = nextY)
    }

    companion object {
        internal const val DEFAULT_SCALE_PERCENT = 100
        internal const val MIN_SCALE_PERCENT = 25
        internal const val MAX_SCALE_PERCENT = 400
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
        require(region.columnY == 0.0 && region.rowX == 0.0)
        val size = plane.size
        val scaleX = artboard.width.toDouble() / size.width
        val scaleY = artboard.height.toDouble() / size.height
        val local = region.copy(
            firstX = (region.firstX * artboard.width - left) / size.width,
            firstY = (region.firstY * artboard.height - top) / size.height,
            columnX = region.columnX * scaleX, rowY = region.rowY * scaleY
        )
        plane.write(local, output, checkActive)
        // The photo sampler's neutral exterior is zero. A PSD folder also carries a declared
        // exterior, and its right and bottom edges belong to that exterior.
        for (row in 0 until local.height) {
            checkActive()
            val y = local.firstY + (local.rowOffset + row) * local.rowY
            val start = row * local.width
            if (y < 0.0 || y >= 1.0) output.fill(plane.outside, start, start + local.width)
            else for (column in 0 until local.width) {
                val x = local.firstX + (local.columnOffset + column) * local.columnX
                if (x < 0.0 || x >= 1.0) output[start + column] = plane.outside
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
    checkActive: () -> Unit
) {
    private val active = mask.enabled && mask.density != 0
    private val placement = mask.placement
    private val vector = if (active) mask.selection?.coverageSampler(
        ProSelectionProjection(
            originX = placement.originX * outputSize.width, originY = placement.originY * outputSize.height,
            xAxisX = outputSize.width * placement.scale, xAxisY = 0.0,
            yAxisX = 0.0, yAxisY = outputSize.height * placement.scale
        )
    ) else null
    private val paint = if (active && mask.coverage.strokes.isNotEmpty())
        mask.coverage.sampler(mask.artboard.width, mask.artboard.height, checkActive) else null
    private var bytes = ByteArray(0)
    private var base = IntArray(0)

    /** Accepts artboard pixel coordinates, including its border, and rejects points outside. */
    fun pointAt(x: Double, y: Double): ProMaskPoint? {
        if (x !in 0.0..outputSize.width.toDouble() || y !in 0.0..outputSize.height.toDouble()) return null
        return mask.pointAt(x / outputSize.width, y / outputSize.height)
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
            val region = if (pixelBase != null || paint != null) {
                val width = outputSize.width.toDouble()
                val height = outputSize.height.toDouble()
                ProMaskRegion(
                    width = tile.width, height = tile.height,
                    firstX = (.5 / width - placement.originX) / placement.scale,
                    firstY = (.5 / height - placement.originY) / placement.scale,
                    columnX = (1 / width) / placement.scale, columnY = 0.0,
                    rowX = 0.0, rowY = (1 / height) / placement.scale,
                    columnOffset = tile.columnOffset, rowOffset = tile.rowOffset
                )
            } else null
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
