package com.greenezone.gzphotoeditor.editor

import java.security.MessageDigest
import java.util.Collections
import java.util.UUID
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * One oriented layer-image coordinate frame. The caller advances sourceRevision when
 * replacement, crop, or other source geometry changes this frame. Canvas transforms and
 * later color edits leave it intact. The active workspace still owns publication.
 */
data class ProCloneTarget(
    val layerId: String,
    val placementId: String,
    val sourceRevision: Long,
    val size: ProPixelSize
) {
    init {
        require(canonicalCloneId(layerId) && placementId.isNotBlank() && placementId.length <= 80)
        require(sourceRevision >= 0L)
    }
}

data class ProCloneRegion(val left: Int, val top: Int, val width: Int, val height: Int) {
    init {
        require(left >= 0 && top >= 0 && width > 0 && height > 0)
        require(left <= Int.MAX_VALUE - width && top <= Int.MAX_VALUE - height)
        require(width.toLong() * height <= Int.MAX_VALUE)
    }

    val pixelCount: Int get() = width * height

    internal fun fits(size: ProPixelSize): Boolean =
        left + width <= size.width && top + height <= size.height
}

/**
 * Both coordinates use the same normalized, oriented layer-image frame. Null alignment
 * anchor means the donor resets to the first destination point of each stroke. Passing the
 * first stroke's destination anchor keeps its donor offset across subsequent strokes.
 */
data class ProCloneStroke(
    val donor: ProMaskPoint,
    val destination: ProMaskStroke,
    val strength: Int = 255,
    val alignedDestination: ProMaskPoint? = null
) {
    init {
        require(destination.target == 255 && destination.pressureSamples == null && strength in 1..255)
    }

    private val anchor get() = alignedDestination ?: destination.points.first()
    internal val offsetX get() = donor.x.toDouble() - anchor.x
    internal val offsetY get() = donor.y.toDouble() - anchor.y

    /** Plans the exact bounded patch without reading source pixels. */
    fun donorRegionFor(target: ProCloneTarget): ProCloneRegion? = proCloneDonorRegion(target, this)
}

/** Metadata for a bounded frozen patch stored as canonical straight packed ARGB pixels. */
data class ProCloneDonorRef(
    val target: ProCloneTarget,
    val contentRevision: Long,
    val region: ProCloneRegion,
    val sha256: String
) {
    init {
        require(contentRevision >= 0L && region.fits(target.size))
        require(region.pixelCount <= ProCloneRecipe.MAX_DONOR_PIXELS_PER_STROKE)
        require(sha256.length == 64 && sha256.all { it in '0'..'9' || it in 'a'..'f' })
    }
}

class ProCloneDonorPatch private constructor(
    val ref: ProCloneDonorRef,
    private val pixels: IntArray
) {
    fun copyPixels(): IntArray = pixels.copyOf()

    internal fun isOpaque(): Boolean = pixels.all { it ushr 24 == 255 }

    internal fun pixel(x: Int, y: Int): Int {
        val column = x - ref.region.left
        val row = y - ref.region.top
        check(column in 0 until ref.region.width && row in 0 until ref.region.height)
        return pixels[row * ref.region.width + column]
    }

    override fun equals(other: Any?): Boolean = other is ProCloneDonorPatch && ref == other.ref
    override fun hashCode(): Int = ref.hashCode()

    companion object {
        /**
         * The reader fills the requested rectangle with straight ARGB from the specified
         * prepared layer content revision. The callback is never called for a declined
         * footprint. The input content can be released once this function returns.
         */
        fun capture(
            target: ProCloneTarget,
            contentRevision: Long,
            stroke: ProCloneStroke,
            checkActive: () -> Unit = {},
            read: (ProCloneRegion, IntArray) -> Unit
        ): ProCloneDonorPatch? {
            require(contentRevision >= 0L)
            checkActive()
            val region = stroke.donorRegionFor(target) ?: return null
            val buffer = IntArray(region.pixelCount)
            read(region, buffer)
            checkActive()
            val snapshot = buffer.copyOf()
            val sha = clonePixelDigest(snapshot, checkActive)
            return ProCloneDonorPatch(ProCloneDonorRef(target, contentRevision, region, sha), snapshot)
        }

        /** Takes an independent snapshot and verifies the stored big-endian ARGB digest. */
        fun restore(
            ref: ProCloneDonorRef,
            pixels: IntArray,
            checkActive: () -> Unit = {}
        ): ProCloneDonorPatch? {
            checkActive()
            if (pixels.size != ref.region.pixelCount) return null
            val snapshot = pixels.copyOf()
            if (clonePixelDigest(snapshot, checkActive) != ref.sha256) return null
            return ProCloneDonorPatch(ref, snapshot)
        }
    }
}

enum class ProCloneOperationKind { DONOR, HARMONIC_FILL, SEAMLESS_BLEND }

data class ProCloneOperation(
    val id: String,
    val stroke: ProCloneStroke,
    val donor: ProCloneDonorPatch,
    val kind: ProCloneOperationKind = ProCloneOperationKind.DONOR,
    val sampling: ProCloneSampling = ProCloneSampling.ORIGINAL
) {
    init {
        require(canonicalCloneId(id))
        require(sampling == ProCloneSampling.ORIGINAL || kind == ProCloneOperationKind.DONOR)
        require(donor.ref.region == stroke.donorRegionFor(donor.ref.target))
        require(kind != ProCloneOperationKind.HARMONIC_FILL ||
            (stroke.alignedDestination == null && stroke.offsetX == 0.0 && stroke.offsetY == 0.0 &&
                ProHarmonicFill.supported(donor.ref.region)))
        require(kind != ProCloneOperationKind.SEAMLESS_BLEND ||
            (ProSeamlessBlend.targetRegion(stroke, donor.ref.target, donor.ref.region) != null && donor.isOpaque()))
    }
}

/** An immutable ordered effect with a maximum of 4 MiB of retained donor pixels. */
class ProCloneRecipe(operations: List<ProCloneOperation> = emptyList()) {
    init {
        require(operations.size <= MAX_STROKES)
        require(operations.sumOf { it.stroke.destination.points.size } <= MAX_POINTS)
        require(operations.sumOf { it.donor.ref.region.pixelCount } <= MAX_DONOR_PIXELS)
        require(operations.map { it.id }.toSet().size == operations.size)
        val target = operations.firstOrNull()?.donor?.ref?.target
        require(operations.all { it.donor.ref.target == target })
    }

    val operations: List<ProCloneOperation> = Collections.unmodifiableList(ArrayList(operations))
    val target: ProCloneTarget? get() = operations.firstOrNull()?.donor?.ref?.target

    fun samplerFor(
        target: ProCloneTarget,
        outputSize: ProPixelSize,
        checkActive: () -> Unit = {}
    ): ProCloneRetouchSampler? {
        checkActive()
        if (this.target != null && this.target != target) return null
        return ProCloneRetouchSampler(operations, target.size, outputSize, checkActive)
    }

    /** Preflights the complete new operation before a real source read. */
    fun canAppend(target: ProCloneTarget, id: String, stroke: ProCloneStroke): Boolean {
        if (!canonicalCloneId(id) || operations.any { it.id == id } || operations.size >= MAX_STROKES) return false
        if (this.target != null && this.target != target) return false
        if (operations.sumOf { it.stroke.destination.points.size } + stroke.destination.points.size > MAX_POINTS) {
            return false
        }
        val donor = stroke.donorRegionFor(target) ?: return false
        return operations.sumOf { it.donor.ref.region.pixelCount } + donor.pixelCount <= MAX_DONOR_PIXELS
    }

    override fun equals(other: Any?): Boolean = other is ProCloneRecipe && operations == other.operations
    override fun hashCode(): Int = operations.hashCode()

    companion object {
        const val MAX_STROKES = 16
        const val MAX_POINTS = 1_024
        const val MAX_DONOR_PIXELS_PER_STROKE = 262_144
        const val MAX_DONOR_PIXELS = 1_048_576
    }
}

/** Pixel-center replay on one worker. An abandoned or failed tile leaves output unchanged. */
class ProCloneRetouchSampler internal constructor(
    operations: List<ProCloneOperation>,
    sourceSize: ProPixelSize,
    private val outputSize: ProPixelSize,
    checkActive: () -> Unit
) {
    private val strokes = operations.map { operation ->
        val coverage = ProMaskCoverage(listOf(operation.stroke.destination))
            .sampler(sourceSize.width, sourceSize.height, checkActive)
        PreparedClone(operation, coverage)
    }
    private var pixels = IntArray(0)
    private var weights = IntArray(0)

    /**
     * Packed straight ARGB, row-major. Only the tile-sized prefix is read and written.
     * Original and output can alias. Global offsets make resized renders tile-invariant.
     */
    fun fill(
        tile: ProCloneRegion,
        original: IntArray,
        output: IntArray,
        checkActive: () -> Unit = {}
    ) {
        val size = tile.pixelCount
        require(tile.fits(outputSize) && size <= MAX_TILE_PIXELS)
        require(original.size >= size && output.size >= size)
        checkActive()
        if (pixels.size < size) {
            pixels = IntArray(size)
            weights = IntArray(size)
        }
        original.copyInto(pixels, endIndex = size)
        val coverageRegion = ProMaskRegion(
            tile.width, tile.height, .5 / outputSize.width, .5 / outputSize.height,
            1.0 / outputSize.width, 0.0, 0.0, 1.0 / outputSize.height, tile.left, tile.top
        )
        for (stroke in strokes) {
            checkActive()
            if (!stroke.overlaps(tile, outputSize)) continue
            weights.fill(0, toIndex = size)
            stroke.coverage.apply(coverageRegion, weights, checkActive)
            for (row in 0 until tile.height) {
                checkActive()
                val donorY = (tile.top + row + .5) / outputSize.height + stroke.offsetY
                if (donorY < 0.0 || donorY >= 1.0) continue
                for (column in 0 until tile.width) {
                    val index = row * tile.width + column
                    val weight = weights[index]
                    if (weight == 0) continue
                    val donorX = (tile.left + column + .5) / outputSize.width + stroke.offsetX
                    if (donorX < 0.0 || donorX >= 1.0) continue
                    pixels[index] = stroke.blend(donorX, donorY, weight, pixels[index])
                }
            }
        }
        checkActive()
        pixels.copyInto(output, endIndex = size)
    }

    companion object {
        const val MAX_TILE_PIXELS = ProMaskRegion.MAX_PIXELS
    }
}

private class PreparedClone(
    operation: ProCloneOperation,
    val coverage: ProMaskCoverageSampler
) {
    private val strength = operation.stroke.strength
    private val donor = operation.donor
    private val size = donor.ref.target.size
    private val nativeOffset = if (operation.kind == ProCloneOperationKind.SEAMLESS_BLEND)
        requireNotNull(ProSeamlessBlend.offset(operation.stroke, size)) else null
    val offsetX = nativeOffset?.let { it.x.toDouble() / size.width } ?: operation.stroke.offsetX
    val offsetY = nativeOffset?.let { it.y.toDouble() / size.height } ?: operation.stroke.offsetY
    private val bounds = operation.stroke.destinationBounds(size)

    fun overlaps(tile: ProCloneRegion, output: ProPixelSize): Boolean =
        tile.left.toDouble() / output.width <= bounds.right &&
            (tile.left + tile.width).toDouble() / output.width >= bounds.left &&
            tile.top.toDouble() / output.height <= bounds.bottom &&
            (tile.top + tile.height).toDouble() / output.height >= bounds.top

    fun blend(x: Double, y: Double, weight: Int, background: Int): Int {
        val sourceX = x * size.width - .5
        val sourceY = y * size.height - .5
        val x0 = floor(sourceX).toInt()
        val y0 = floor(sourceY).toInt()
        val fx = sourceX - x0
        val fy = sourceY - y0
        val left = x0.coerceIn(0, size.width - 1)
        val right = (x0 + 1).coerceIn(0, size.width - 1)
        val top = y0.coerceIn(0, size.height - 1)
        val bottom = (y0 + 1).coerceIn(0, size.height - 1)
        val tl = donor.pixel(left, top)
        val tr = donor.pixel(right, top)
        val bl = donor.pixel(left, bottom)
        val br = donor.pixel(right, bottom)
        // Interpolate premultiplied samples before converting back to straight ARGB.
        val amount = weight * strength / 65_025.0
        val a = (tl ushr 24) * (1.0 - fx) * (1.0 - fy) * amount
        val b = (tr ushr 24) * fx * (1.0 - fy) * amount
        val c = (bl ushr 24) * (1.0 - fx) * fy * amount
        val d = (br ushr 24) * fx * fy * amount
        val donorAlpha = a + b + c + d
        if (donorAlpha == 0.0) return background
        val backAlpha = (background ushr 24) * (1.0 - donorAlpha.coerceAtMost(255.0) / 255.0)
        val alpha = donorAlpha + backAlpha
        val packedAlpha = alpha.roundToInt().coerceIn(0, 255)
        if (packedAlpha == 0) return 0
        fun channel(shift: Int): Int {
            val premultiplied = component(tl, shift) * a + component(tr, shift) * b +
                component(bl, shift) * c + component(br, shift) * d +
                component(background, shift) * backAlpha
            return (premultiplied / alpha).roundToInt().coerceIn(0, 255)
        }
        return (packedAlpha shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }
}

private fun component(pixel: Int, shift: Int): Int = (pixel ushr shift) and 255

private data class CloneBounds(val left: Double, val top: Double, val right: Double, val bottom: Double)

private fun ProCloneStroke.destinationBounds(size: ProPixelSize): CloneBounds {
    val points = destination.points
    val shortEdge = minOf(size.width, size.height).toDouble()
    val rx = destination.radius * shortEdge / size.width
    val ry = destination.radius * shortEdge / size.height
    return CloneBounds(
        (points.minOf { it.x.toDouble() } - rx).coerceAtLeast(0.0),
        (points.minOf { it.y.toDouble() } - ry).coerceAtLeast(0.0),
        (points.maxOf { it.x.toDouble() } + rx).coerceAtMost(1.0),
        (points.maxOf { it.y.toDouble() } + ry).coerceAtMost(1.0)
    )
}

internal fun ProCloneStroke.hasCompleteDonorFootprint(size: ProPixelSize): Boolean {
    val destination = destinationBounds(size)
    return destination.left + offsetX >= 0.0 && destination.right + offsetX <= 1.0 &&
        destination.top + offsetY >= 0.0 && destination.bottom + offsetY <= 1.0
}

private fun proCloneDonorRegion(target: ProCloneTarget, stroke: ProCloneStroke): ProCloneRegion? {
    val size = target.size
    val destination = stroke.destinationBounds(size)
    val minX = destination.left + stroke.offsetX
    val maxX = destination.right + stroke.offsetX
    val minY = destination.top + stroke.offsetY
    val maxY = destination.bottom + stroke.offsetY
    if (maxX <= 0.0 || maxY <= 0.0 || minX >= 1.0 || minY >= 1.0) return null

    // Include the two bilinear taps plus one pixel of numerical margin per edge.
    fun edge(value: Double, length: Int, margin: Int): Int =
        (floor(value.coerceIn(0.0, 1.0) * length - .5).toLong() + margin)
            .coerceIn(0L, length.toLong() - 1L).toInt()
    val left = edge(minX, size.width, -1)
    val top = edge(minY, size.height, -1)
    val right = edge(maxX, size.width, 2)
    val bottom = edge(maxY, size.height, 2)
    val width = right - left + 1
    val height = bottom - top + 1
    if (width.toLong() * height > ProCloneRecipe.MAX_DONOR_PIXELS_PER_STROKE) return null
    return ProCloneRegion(left, top, width, height)
}

private fun clonePixelDigest(pixels: IntArray, checkActive: () -> Unit): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val block = ByteArray(4096)
    var start = 0
    while (start < pixels.size) {
        checkActive()
        val count = minOf(block.size / 4, pixels.size - start)
        for (index in 0 until count) {
            val pixel = pixels[start + index]
            val offset = index * 4
            block[offset] = (pixel ushr 24).toByte()
            block[offset + 1] = (pixel ushr 16).toByte()
            block[offset + 2] = (pixel ushr 8).toByte()
            block[offset + 3] = pixel.toByte()
        }
        digest.update(block, 0, count * 4)
        start += count
    }
    val hex = "0123456789abcdef"
    val hash = digest.digest()
    checkActive()
    return buildString(64) {
        for (byte in hash) {
            val value = byte.toInt() and 255
            append(hex[value ushr 4])
            append(hex[value and 15])
        }
    }
}

private fun canonicalCloneId(value: String): Boolean {
    if (value.length != 36) return false
    val uuid = runCatching { UUID.fromString(value) }.getOrNull() ?: return false
    return uuid.toString() == value && (uuid.mostSignificantBits != 0L || uuid.leastSignificantBits != 0L)
}
