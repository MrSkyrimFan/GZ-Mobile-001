package com.greenezone.gzphotoeditor.editor

import java.util.Collections
import java.util.UUID
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/** The stable image and oriented source bytes used for both hints and derived coverage. */
data class ProSubjectBasis(val layerId: String, val placementId: String, val source: ProMaskSourceRef) {
    init {
        require(validSubjectId(layerId) && placementId.isNotBlank() && placementId.length <= 80)
    }
}

enum class ProSubjectHintKind(internal val coverage: Int) { KEEP(255), REMOVE(0) }

/** One continuous hard hint in normalized coordinates of the original oriented source. */
class ProSubjectHint(
    val id: String,
    val kind: ProSubjectHintKind,
    points: List<ProMaskPoint>,
    val radius: Float
) {
    init {
        require(validSubjectId(id) && points.size <= ProSubjectGuidance.MAX_POINTS && radius <= .2f)
    }

    internal val stroke = ProMaskStroke(points, radius, kind.coverage)
    val points: List<ProMaskPoint> get() = stroke.points

    override fun equals(other: Any?): Boolean =
        other is ProSubjectHint && id == other.id && kind == other.kind && stroke == other.stroke

    override fun hashCode(): Int = 31 * id.hashCode() + stroke.hashCode()
}

/** Geodesic edge cost and the width of the confidence transition in flat pixel steps. */
data class ProSubjectSettings(val edgeSensitivity: Int = 192, val softSteps: Int = 1) {
    init {
        require(edgeSensitivity in 0..256 && softSteps in 0..12)
    }
}

/** User-editable guidance. Newer hints take precedence where hard hint strokes overlap. */
class ProSubjectGuidance(
    val basis: ProSubjectBasis,
    hints: List<ProSubjectHint> = emptyList(),
    val settings: ProSubjectSettings = ProSubjectSettings()
) {
    init {
        require(hints.size <= MAX_HINTS && hints.sumOf { it.points.size } <= MAX_POINTS)
        require(hints.map { it.id }.toSet().size == hints.size)
    }

    val hints: List<ProSubjectHint> = Collections.unmodifiableList(ArrayList(hints))

    fun append(hint: ProSubjectHint): ProSubjectGuidance? {
        if (hints.size >= MAX_HINTS || hints.any { it.id == hint.id } ||
            hints.sumOf { it.points.size } + hint.points.size > MAX_POINTS) return null
        return ProSubjectGuidance(basis, hints + hint, settings)
    }

    /** Revises a stroke without changing its precedence relative to other hints. */
    fun replace(hint: ProSubjectHint): ProSubjectGuidance? {
        val index = hints.indexOfFirst { it.id == hint.id }
        if (index < 0 || hints.sumOf { it.points.size } - hints[index].points.size +
            hint.points.size > MAX_POINTS) return null
        if (hints[index] == hint) return this
        val next = hints.toMutableList()
        next[index] = hint
        return ProSubjectGuidance(basis, next, settings)
    }

    fun remove(id: String): ProSubjectGuidance? {
        val next = hints.filterNot { it.id == id }
        return if (next.size == hints.size) null else ProSubjectGuidance(basis, next, settings)
    }

    fun withSettings(next: ProSubjectSettings): ProSubjectGuidance =
        if (settings == next) this else ProSubjectGuidance(basis, hints, next)

    override fun equals(other: Any?): Boolean =
        other is ProSubjectGuidance && basis == other.basis && hints == other.hints && settings == other.settings

    override fun hashCode(): Int = 31 * (31 * basis.hashCode() + hints.hashCode()) + settings.hashCode()

    companion object {
        const val MAX_HINTS = 24
        const val MAX_POINTS = 256
    }
}

sealed interface ProSubjectResult {
    data object SourceChanged : ProSubjectResult
    data object KeepHintRequired : ProSubjectResult
    data object RemoveHintRequired : ProSubjectResult
    data class Extracted(val mask: ProSubjectMask) : ProSubjectResult
}

/**
 * Immutable straight grayscale mask from a bounded original-source proxy. Its coverage
 * is independent of source alpha, which the consuming renderer applies exactly once.
 */
class ProSubjectMask private constructor(
    val basis: ProSubjectBasis,
    val sampleSize: ProPixelSize,
    private val samples: ByteArray
) {
    fun copySamples(): ByteArray = samples.copyOf()

    internal val hasFractionalCoverage by lazy(LazyThreadSafetyMode.PUBLICATION) {
        samples.any { (it.toInt() and 255) in 1..254 }
    }

    /** An exact-source duplicate keeps immutable coverage under its new editing owner. */
    internal fun rebound(owner: ProSubjectBasis): ProSubjectMask {
        require(owner.source == basis.source)
        return if (owner == basis) this else ProSubjectMask(owner, sampleSize, samples)
    }

    fun coverageAt(column: Int, row: Int): Int {
        require(column in 0 until sampleSize.width && row in 0 until sampleSize.height)
        return samples[row * sampleSize.width + column].toInt() and 255
    }

    /** Samples at source-relative pixel centers. Coordinates outside the image get zero. */
    fun sample(x: Double, y: Double): Int = sample(x, y, null)

    private fun sample(x: Double, y: Double, opacity: IntArray?): Int {
        if (x !in 0.0..1.0 || y !in 0.0..1.0) return 0
        val sx = x * sampleSize.width - .5
        val sy = y * sampleSize.height - .5
        val x0 = floor(sx).toInt()
        val y0 = floor(sy).toInt()
        val fx = sx - x0
        val fy = sy - y0
        val left = x0.coerceIn(0, sampleSize.width - 1)
        val right = (x0 + 1).coerceIn(0, sampleSize.width - 1)
        val top = y0.coerceIn(0, sampleSize.height - 1)
        val bottom = (y0 + 1).coerceIn(0, sampleSize.height - 1)
        fun alpha(column: Int, row: Int): Int {
            val original = coverageAt(column, row)
            return opacity?.get(original) ?: original
        }
        val a = alpha(left, top) * (1.0 - fx) + alpha(right, top) * fx
        val b = alpha(left, bottom) * (1.0 - fx) + alpha(right, bottom) * fx
        return (a * (1.0 - fy) + b * fy).roundToInt()
    }

    /** Fills a projected tile that can subsequently receive the existing mask brush strokes. */
    internal fun write(
        region: ProMaskRegion, output: IntArray, checkActive: () -> Unit = {},
        scratch: IntArray = IntArray(region.size), opacity: IntArray? = null
    ) {
        require(output.size >= region.size && scratch.size >= region.size && output !== scratch)
        require(opacity == null || opacity.size == 256)
        checkActive()
        for (row in 0 until region.height) {
            checkActive()
            val r = region.rowOffset + row
            for (column in 0 until region.width) {
                val c = region.columnOffset + column
                val x = region.firstX + (c * region.columnX + r * region.rowX)
                val y = region.firstY + (c * region.columnY + r * region.rowY)
                scratch[row * region.width + column] = sample(x, y, opacity)
            }
        }
        checkActive()
        scratch.copyInto(output, endIndex = region.size)
    }

    override fun equals(other: Any?): Boolean = this === other ||
        (other is ProSubjectMask && basis == other.basis && sampleSize == other.sampleSize &&
            samples.contentEquals(other.samples))

    override fun hashCode(): Int = 31 * (31 * basis.hashCode() + sampleSize.hashCode()) + samples.contentHashCode()

    companion object {
        /** Restores coverage bytes after the caller has verified their native record. */
        fun restore(basis: ProSubjectBasis, sampleSize: ProPixelSize, samples: ByteArray): ProSubjectMask {
            require(validSubjectSampleSize(basis, sampleSize) && samples.size.toLong() == sampleSize.pixelCount)
            return ProSubjectMask(basis, sampleSize, samples.copyOf())
        }

        internal fun restoreExtended(
            basis: ProSubjectBasis, sampleSize: ProPixelSize, samples: ByteArray
        ): ProSubjectMask {
            require(sampleSize == basis.source.size && ProSubjectNativeWire.supports(sampleSize))
            require(!validSubjectSampleSize(basis, sampleSize) && samples.size.toLong() == sampleSize.pixelCount)
            return ProSubjectMask(basis, sampleSize, samples.copyOf())
        }
    }
}

/**
 * Two exact multi-source shortest-distance fields on a four-neighbor pixel graph.
 * Along flat colors each step costs 256. Premultiplied sRGB and alpha discontinuities
 * add a nonnegative edge penalty, so nearby scribbles on the same side of an edge win.
 * Confidence softness can create partial coverage without estimating latent foreground
 * color or reconstructing details missing from the analysis proxy.
 */
object ProSubjectExtraction {
    const val MAX_EDGE = 768
    const val MAX_PIXELS = 262_144

    /** The caller supplies original-oriented, straight sRGB pixels and their verified basis. */
    fun solve(
        guidance: ProSubjectGuidance,
        expectedBasis: ProSubjectBasis,
        sampleSize: ProPixelSize,
        straightArgb: IntArray,
        checkActive: () -> Unit = {}
    ): ProSubjectResult {
        checkActive()
        if (guidance.basis != expectedBasis) return ProSubjectResult.SourceChanged
        require(validSubjectSampleSize(expectedBasis, sampleSize))
        require(straightArgb.size.toLong() == sampleSize.pixelCount)
        if (guidance.hints.none { it.kind == ProSubjectHintKind.KEEP }) {
            return ProSubjectResult.KeepHintRequired
        }

        val labels = subjectHintLabels(guidance.hints, sampleSize, checkActive)
        var keep = false
        var remove = false
        for (i in labels.indices) {
            if ((i and 1023) == 0) checkActive()
            // Fully transparent source has no foreground color and is definite background.
            if ((straightArgb[i] ushr 24) == 0) labels[i] = REMOVE
            if (labels[i] == KEEP) keep = true
            if (labels[i] == REMOVE) remove = true
        }
        if (!keep) return ProSubjectResult.KeepHintRequired
        if (!remove) return ProSubjectResult.RemoveHintRequired

        val visible = IntArray(labels.size)
        for (i in visible.indices) {
            if ((i and 1023) == 0) checkActive()
            val pixel = straightArgb[i]
            val alpha = pixel ushr 24
            visible[i] = (alpha shl 24) or (premultiply(pixel, 16, alpha) shl 16) or
                (premultiply(pixel, 8, alpha) shl 8) or premultiply(pixel, 0, alpha)
        }
        val heap = SubjectHeap(visible.size)
        val edge = guidance.settings.edgeSensitivity
        val foreground = subjectDistances(visible, labels, KEEP, sampleSize.width, edge, heap, checkActive)
        val background = subjectDistances(visible, labels, REMOVE, sampleSize.width, edge, heap, checkActive)
        val band = guidance.settings.softSteps * FLAT_STEP
        val samples = ByteArray(visible.size)
        for (i in samples.indices) {
            if ((i and 1023) == 0) checkActive()
            val coverage = when (labels[i]) {
                KEEP -> 255
                REMOVE -> 0
                else -> subjectConfidence(foreground[i], background[i], band)
            }
            samples[i] = coverage.toByte()
        }
        checkActive()
        val mask = ProSubjectMask.restore(expectedBasis, sampleSize, samples)
        checkActive()
        return ProSubjectResult.Extracted(mask)
    }
}

private const val KEEP: Byte = 1
private const val REMOVE: Byte = 2
private const val FLAT_STEP = 256

internal fun subjectHintSampler(
    hints: List<ProSubjectHint>, size: ProPixelSize, checkActive: () -> Unit
): ProMaskCoverageSampler {
    // Even a tap exactly on a pixel corner marks the nearest pixel.
    val minimum = .71f / minOf(size.width, size.height)
    return ProMaskCoverage(hints.map { hint ->
        val stroke = hint.stroke
        if (stroke.radius >= minimum) stroke else ProMaskStroke(stroke.points, minimum, stroke.target)
    }).sampler(size.width, size.height, checkActive)
}

private fun subjectHintLabels(
    hints: List<ProSubjectHint>,
    size: ProPixelSize,
    checkActive: () -> Unit
): ByteArray {
    val labels = ByteArray(size.pixelCount.toInt())
    val sampler = subjectHintSampler(hints, size, checkActive)
    val rows = minOf(size.height, ProMaskRegion.MAX_PIXELS / size.width)
    val tile = IntArray(size.width * rows)
    var top = 0
    while (top < size.height) {
        checkActive()
        val height = minOf(rows, size.height - top)
        val region = ProMaskRegion(
            size.width, height, .5 / size.width, .5 / size.height,
            1.0 / size.width, 0.0, 0.0, 1.0 / size.height, rowOffset = top
        )
        tile.fill(128, toIndex = region.size)
        sampler.apply(region, tile, checkActive)
        val start = top * size.width
        for (i in 0 until region.size) {
            when (tile[i]) {
                255 -> labels[start + i] = KEEP
                0 -> labels[start + i] = REMOVE
            }
        }
        top += height
    }
    return labels
}

private fun premultiply(pixel: Int, shift: Int, alpha: Int): Int =
    (((pixel ushr shift) and 255) * alpha + 127) / 255

private fun subjectConfidence(foreground: Int, background: Int, band: Int): Int {
    val difference = background - foreground
    if (band == 0) return if (difference > 0) 255 else 0
    val bounded = difference.coerceIn(-band, band)
    return ((bounded + band) * 255 + band) / (2 * band)
}

private fun subjectDistances(
    visible: IntArray,
    labels: ByteArray,
    seed: Byte,
    width: Int,
    edge: Int,
    heap: SubjectHeap,
    checkActive: () -> Unit
): IntArray {
    val distances = IntArray(visible.size) { Int.MAX_VALUE }
    heap.reset()
    for (i in labels.indices) {
        if ((i and 1023) == 0) checkActive()
        if (labels[i] == seed) {
            distances[i] = 0
            heap.offerLower(i, distances)
        }
    }
    var visited = 0
    while (heap.isNotEmpty()) {
        if ((visited++ and 255) == 0) checkActive()
        val current = heap.pop(distances)
        val value = visible[current]
        val distance = distances[current]
        // A direct Manhattan path is always available. With at most 768 columns/rows
        // and a 261376 max step, the settled distance plus one step fits in Int.
        val column = current % width
        fun visit(neighbor: Int) {
            val contrast = if (edge == 0) 0 else subjectContrast(value, visible[neighbor])
            val candidate = distance + FLAT_STEP + edge * contrast
            if (candidate < distances[neighbor]) {
                distances[neighbor] = candidate
                heap.offerLower(neighbor, distances)
            }
        }
        if (column > 0) visit(current - 1)
        if (column + 1 < width) visit(current + 1)
        if (current >= width) visit(current - width)
        if (current < visible.size - width) visit(current + width)
    }
    return distances
}

private fun subjectContrast(a: Int, b: Int): Int =
    abs((a ushr 24) - (b ushr 24)) + abs(((a ushr 16) and 255) - ((b ushr 16) and 255)) +
        abs(((a ushr 8) and 255) - ((b ushr 8) and 255)) + abs((a and 255) - (b and 255))

/** Indexed binary min heap. Decrease-key never creates duplicate entries. */
private class SubjectHeap(capacity: Int) {
    private val items = IntArray(capacity)
    private val positions = IntArray(capacity)
    private var size = 0

    fun reset() {
        size = 0
        positions.fill(-1)
    }

    fun isNotEmpty(): Boolean = size != 0

    fun offerLower(item: Int, distances: IntArray) {
        var index = positions[item]
        if (index < 0) index = size++
        while (index > 0) {
            val parent = (index - 1) / 2
            val prior = items[parent]
            if (distances[prior] <= distances[item]) break
            items[index] = prior
            positions[prior] = index
            index = parent
        }
        items[index] = item
        positions[item] = index
    }

    fun pop(distances: IntArray): Int {
        val first = items[0]
        val last = items[--size]
        positions[first] = -1
        if (size == 0) return first
        var index = 0
        while (index * 2 + 1 < size) {
            val left = index * 2 + 1
            val right = left + 1
            val child = if (right < size && distances[items[right]] < distances[items[left]]) right else left
            val next = items[child]
            if (distances[last] <= distances[next]) break
            items[index] = next
            positions[next] = index
            index = child
        }
        items[index] = last
        positions[last] = index
        return first
    }
}

internal fun validSubjectSampleSize(basis: ProSubjectBasis, sample: ProPixelSize): Boolean {
    if (sample.edge > ProSubjectExtraction.MAX_EDGE || sample.pixelCount > ProSubjectExtraction.MAX_PIXELS) {
        return false
    }
    val size = basis.source.size
    if (sample.width > size.width || sample.height > size.height) return false
    val cross = abs(sample.width.toLong() * size.height - sample.height.toLong() * size.width)
    return cross <= size.edge
}

internal fun validSubjectId(value: String): Boolean {
    if (value.length != 36) return false
    val uuid = runCatching { UUID.fromString(value) }.getOrNull() ?: return false
    return uuid.toString() == value && (uuid.mostSignificantBits != 0L || uuid.leastSignificantBits != 0L)
}
