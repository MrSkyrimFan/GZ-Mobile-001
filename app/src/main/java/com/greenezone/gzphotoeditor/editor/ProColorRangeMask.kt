package com.greenezone.gzphotoeditor.editor

import java.util.Collections
import kotlin.math.floor
import kotlin.math.roundToInt

internal enum class ProColorRangeOperation { ADD, SUBTRACT, INTERSECT }

internal data class ProColorRangePick(val column: Int, val row: Int, val operation: ProColorRangeOperation)

internal data class ProColorRangeSettings(
    val tolerance: Int = 12,
    val metric: ProSampledSelectionMetric = ProSampledSelectionMetric.COLOR,
    val mode: ProSampledSelectionMode = ProSampledSelectionMode.GLOBAL,
    val inverted: Boolean = false
) {
    init { require(tolerance in 0..100) }
}

/** Native source-grid selection with ordered editable samples and exact mask coverage. */
class ProColorRangeMask internal constructor(
    val size: ProPixelSize,
    internal val settings: ProColorRangeSettings,
    picks: List<ProColorRangePick>,
    coverage: ByteArray
) {
    init {
        require(supports(size))
        require(picks.size in 1..MAX_PICKS && picks.first().operation == ProColorRangeOperation.ADD)
        require(picks.all { it.column in 0 until size.width && it.row in 0 until size.height })
        require(coverage.size == byteCount(size))
        val usedBits = size.pixelCount.toInt() % 8
        require(usedBits == 0 || (coverage.last().toInt() and 0xff) ushr usedBits == 0)
    }

    internal val picks: List<ProColorRangePick> = Collections.unmodifiableList(ArrayList(picks))
    private val coverage = coverage.copyOf()
    internal val usesSetOperations: Boolean get() =
        settings.inverted || picks.any { it.operation == ProColorRangeOperation.INTERSECT }
    val selectedPixels: Int = coverage.sumOf { Integer.bitCount(it.toInt() and 0xff) }

    internal fun copyCoverage(): ByteArray = coverage.copyOf()

    internal fun write(region: ProMaskRegion, values: IntArray, checkActive: () -> Unit) {
        require(values.size >= region.size)
        for (row in 0 until region.height) {
            checkActive()
            val y = (region.rowOffset + row).toDouble()
            for (column in 0 until region.width) {
                val x = (region.columnOffset + column).toDouble()
                val u = region.firstX + x * region.columnX + y * region.rowX
                val v = region.firstY + x * region.columnY + y * region.rowY
                var alpha = 0
                if (u >= 0.0 && u < 1.0 && v >= 0.0 && v < 1.0) {
                    val index = floor(v * size.height).toInt() * size.width + floor(u * size.width).toInt()
                    if (coverage[index / 8].toInt() and (1 shl (index % 8)) != 0) alpha = 255
                }
                values[row * region.width + column] = alpha
            }
        }
    }

    override fun equals(other: Any?): Boolean = other is ProColorRangeMask && size == other.size &&
        settings == other.settings && picks == other.picks && coverage.contentEquals(other.coverage)

    override fun hashCode(): Int =
        31 * (31 * (31 * size.hashCode() + settings.hashCode()) + picks.hashCode()) + coverage.contentHashCode()

    companion object {
        internal const val MAX_PICKS = 8
        internal const val LEGACY_MAX_DOCUMENT_PIXELS = 1_048_576L
        internal const val MAX_DOCUMENT_PIXELS = 3_000_000L
        private const val LINEAR_SCALE = 65_535
        private val linearSrgb = IntArray(256) { code ->
            val srgb = code / 255.0
            val linear = if (srgb <= .04045) srgb / 12.92 else StrictMath.pow((srgb + .055) / 1.055, 2.4)
            (linear * LINEAR_SCALE).roundToInt()
        }

        internal fun supports(size: ProPixelSize, allowLargeSource: Boolean = true): Boolean =
            size.pixelCount <= (if (allowLargeSource) ProSampledSelection.MAX_COLOR_RANGE_PIXELS
                else ProSampledSelection.MAX_SOURCE_PIXELS) &&
                size.width <= ProSelectionTile.MAX_WIDTH && size.height <= ProSelectionTile.MAX_WIDTH

        internal fun byteCount(size: ProPixelSize): Int = ((size.pixelCount + 7L) / 8L).toInt()

        /** Evaluate the retained recipe against the exact, oriented, straight sRGB photo. */
        internal fun build(
            size: ProPixelSize, argb: IntArray, settings: ProColorRangeSettings, picks: List<ProColorRangePick>,
            checkActive: () -> Unit
        ): ProColorRangeMask {
            require(supports(size) && argb.size.toLong() == size.pixelCount)
            require(picks.size in 1..MAX_PICKS && picks.first().operation == ProColorRangeOperation.ADD)
            val domain = ProSampledSelectionDomain(size.width, size.height, allowLargeColorRange = true)
            val target = ByteArray(byteCount(size))
            val rowsPerTile = minOf(size.height, ProSelectionTile.MAX_HEIGHT, ProSelectionTile.MAX_PIXELS / size.width)
            val block = ByteArray(size.width * rowsPerTile)
            val tolerance = (settings.tolerance * LINEAR_SCALE + 50) / 100
            for (pick in picks) {
                checkActive()
                require(domain.contains(pick.column, pick.row))
                val seed = ProSampledSelectionSeed(pick.column, pick.row,
                    sample(argb[pick.row * size.width + pick.column]))
                val selected = ProSampledSelection.build(domain, LINEAR_SCALE, seed, tolerance, settings.metric,
                    settings.mode, checkActive) { request, output ->
                    var offset = 0
                    for (row in request.rowOffset until request.rowOffset + request.height) {
                        checkActive()
                        val start = row * size.width + request.columnOffset
                        for (index in start until start + request.width) {
                            val pixel = argb[index]
                            output[offset++] = ProSampledSelectionSample.pack(
                                linearSrgb[pixel ushr 16 and 255], linearSrgb[pixel ushr 8 and 255],
                                linearSrgb[pixel and 255], (pixel ushr 24) * 257
                            )
                        }
                    }
                }
                val intersect = pick.operation == ProColorRangeOperation.INTERSECT
                for (top in 0 until size.height step rowsPerTile) {
                    val tile = ProSelectionTile(size.width, minOf(size.height - top, rowsPerTile), 0, top)
                    selected.fill(tile, block, checkActive)
                    for (index in 0 until tile.size) {
                        val matched = block[index] != 0.toByte()
                        val shouldUpdate = if (intersect) !matched else matched
                        if (!shouldUpdate) continue
                        val cell = top * size.width + index
                        val bit = 1 shl (cell % 8)
                        val previous = target[cell / 8].toInt()
                        target[cell / 8] = if (pick.operation == ProColorRangeOperation.ADD)
                            (previous or bit).toByte() else (previous and bit.inv()).toByte()
                    }
                }
            }
            if (settings.inverted) {
                for (row in 0 until size.height) {
                    checkActive()
                    val offset = row * size.width
                    for (column in 0 until size.width) {
                        val cell = offset + column
                        if (argb[cell] ushr 24 == 0) continue
                        val index = cell / 8
                        target[index] = (target[index].toInt() xor (1 shl (cell % 8))).toByte()
                    }
                }
            }
            checkActive()
            return ProColorRangeMask(size, settings, picks, target)
        }

        private fun sample(pixel: Int): ProSampledSelectionSample = ProSampledSelectionSample(
            linearSrgb[pixel ushr 16 and 255], linearSrgb[pixel ushr 8 and 255],
            linearSrgb[pixel and 255], (pixel ushr 24) * 257
        )
    }
}
