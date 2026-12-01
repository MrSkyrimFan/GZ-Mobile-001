package com.greenezone.gzphotoeditor.editor

import kotlin.math.abs

internal enum class ProSampledSelectionMetric { COLOR, LUMINANCE }
internal enum class ProSampledSelectionMode { GLOBAL, CONTIGUOUS }

/** A finite source grid in global pixel coordinates. */
internal data class ProSampledSelectionDomain(
    val width: Int,
    val height: Int,
    val columnOffset: Int = 0,
    val rowOffset: Int = 0,
    private val allowLargeColorRange: Boolean = false
) {
    val right: Long get() = columnOffset.toLong() + width
    val bottom: Long get() = rowOffset.toLong() + height
    val size: Int get() = width * height

    init {
        val maxPixels = if (allowLargeColorRange) ProSampledSelection.MAX_COLOR_RANGE_PIXELS
            else ProSampledSelection.MAX_SOURCE_PIXELS
        require(width in 1..ProSelectionTile.MAX_WIDTH && height in 1..ProSelectionTile.MAX_WIDTH &&
            size <= maxPixels)
        require(right <= Int.MAX_VALUE.toLong() + 1 && bottom <= Int.MAX_VALUE.toLong() + 1)
    }

    fun contains(column: Int, row: Int): Boolean =
        column >= columnOffset && column < right && row >= rowOffset && row < bottom
}

/** Straight linear RGB and alpha code values on the caller's explicitly supplied scale. */
internal data class ProSampledSelectionSample(val red: Int, val green: Int, val blue: Int, val alpha: Int) {
    init { require(validComponents(red, green, blue, alpha)) }

    fun packed(): Long = pack(red, green, blue, alpha)

    companion object {
        const val MAX_SCALE = 65_535

        /** Packed unsigned 16-bit R, G, B, A lanes from most to least significant. */
        fun pack(red: Int, green: Int, blue: Int, alpha: Int): Long {
            require(validComponents(red, green, blue, alpha))
            return (red.toLong() shl 48) or (green.toLong() shl 32) or (blue.toLong() shl 16) or alpha.toLong()
        }

        private fun validComponents(red: Int, green: Int, blue: Int, alpha: Int): Boolean =
            red in 0..MAX_SCALE && green in 0..MAX_SCALE && blue in 0..MAX_SCALE && alpha in 0..MAX_SCALE
    }
}

/** A sampled color and alpha frozen with its exact source pixel position. */
internal data class ProSampledSelectionSeed(
    val column: Int,
    val row: Int,
    val sample: ProSampledSelectionSample
)

/**
 * A binary selection on one evaluated sample grid. Output is 255 for each selected pixel and
 * zero for all other pixels, including fully transparent and out-of-domain pixels. Partial
 * source alpha stays independent of selection coverage.
 *
 * Global classification retains one bit per source cell. Contiguous mode visits four
 * in-domain neighbors and retains only the seed's connected component. The source is read
 * once per build. The packed input, bitsets, and index queue use at most 4,587,520 primitive
 * bytes for the standard domain or 12,881,072 bytes for a 3 MP Color Range domain, excluding
 * the caller's buffers.
 */
internal class ProSampledSelection private constructor(
    val domain: ProSampledSelectionDomain,
    val selectedPixels: Int,
    private val selected: LongArray
) {
    /** Writes only the requested prefix and leaves the destination unchanged on cancellation. */
    fun fill(tile: ProSelectionTile, output: ByteArray, checkActive: () -> Unit = {}) {
        require(output.size >= tile.size)
        checkActive()
        val result = ByteArray(tile.size)
        val left = maxOf(domain.columnOffset, tile.columnOffset).toLong()
        val top = maxOf(domain.rowOffset, tile.rowOffset).toLong()
        val right = minOf(domain.right, tile.columnOffset.toLong() + tile.width)
        val bottom = minOf(domain.bottom, tile.rowOffset.toLong() + tile.height)
        if (left < right && top < bottom) {
            val columns = (right - left).toInt()
            for (row in top until bottom) {
                checkActive()
                val source = ((row - domain.rowOffset) * domain.width + left - domain.columnOffset).toInt()
                val destination = ((row - tile.rowOffset) * tile.width + left - tile.columnOffset).toInt()
                for (column in 0 until columns) {
                    if (selected.isMarked(source + column)) result[destination + column] = (-1).toByte()
                }
            }
        }
        checkActive()
        result.copyInto(output)
    }

    companion object {
        const val MAX_SOURCE_PIXELS = 1_048_576
        const val MAX_COLOR_RANGE_PIXELS = 3_000_000

        /**
         * [read] fills the requested tile prefix with straight linear RGBA lanes. All values
         * lie in 0..[scale], where scale is the caller's code value for unit intensity.
         * Tolerance is inclusive in the same code units: COLOR is straight RGB RMS distance,
         * LUMINANCE is (2126 R + 7152 G + 722 B) / 10000 with no intermediate rounding.
         * The seed sample must still match its recorded RGBA exactly. The caller supplies a
         * stable source during this build.
         */
        fun build(
            domain: ProSampledSelectionDomain,
            scale: Int,
            seed: ProSampledSelectionSeed,
            tolerance: Int,
            metric: ProSampledSelectionMetric,
            mode: ProSampledSelectionMode,
            checkActive: () -> Unit = {},
            read: (ProSelectionTile, LongArray) -> Unit
        ): ProSampledSelection {
            require(scale in 1..ProSampledSelectionSample.MAX_SCALE && tolerance in 0..scale)
            require(domain.contains(seed.column, seed.row)) { "The selection seed is outside the sampled source" }
            val color = seed.sample
            require(color.red <= scale && color.green <= scale && color.blue <= scale && color.alpha in 1..scale) {
                "The selection seed must be a nontransparent sample in the declared scale"
            }
            checkActive()
            val seedIndex = (seed.row - domain.rowOffset) * domain.width + (seed.column - domain.columnOffset)
            val matching = LongArray((domain.size + 63) / 64)
            val rowsPerTile = minOf(ProSelectionTile.MAX_HEIGHT, ProSelectionTile.MAX_PIXELS / domain.width)
            val pixels = LongArray(domain.width * minOf(rowsPerTile, domain.height))
            val seedSample = color.packed()
            val colorLimit = 3L * tolerance * tolerance
            val seedLuminance = luminance(color.red, color.green, color.blue)
            val luminanceLimit = tolerance * 10_000
            var count = 0
            for (top in 0 until domain.height step rowsPerTile) {
                checkActive()
                val rows = minOf(rowsPerTile, domain.height - top)
                val tile = ProSelectionTile(domain.width, rows, domain.columnOffset, domain.rowOffset + top)
                pixels.fill(0L, toIndex = tile.size)
                read(tile, pixels)
                checkActive()
                for (row in 0 until rows) {
                    checkActive()
                    val start = row * domain.width
                    val startInDomain = (top + row) * domain.width
                    for (column in 0 until domain.width) {
                        val value = pixels[start + column]
                        val red = (value ushr 48).toInt()
                        val green = (value ushr 32).toInt() and 0xffff
                        val blue = (value ushr 16).toInt() and 0xffff
                        val alpha = value.toInt() and 0xffff
                        val index = startInDomain + column
                        require(red <= scale && green <= scale && blue <= scale && alpha <= scale) {
                            "A source sample exceeds the declared scale"
                        }
                        if (index == seedIndex) require(value == seedSample) { "The selection seed sample changed" }
                        if (alpha == 0) continue
                        val same = when (metric) {
                            ProSampledSelectionMetric.COLOR -> {
                                val dr = (red - color.red).toLong()
                                val dg = (green - color.green).toLong()
                                val db = (blue - color.blue).toLong()
                                dr * dr + dg * dg + db * db <= colorLimit
                            }
                            ProSampledSelectionMetric.LUMINANCE ->
                                abs(luminance(red, green, blue) - seedLuminance) <= luminanceLimit
                        }
                        if (same) {
                            matching.mark(index)
                            count++
                        }
                    }
                }
            }
            val result = if (mode == ProSampledSelectionMode.GLOBAL || count == 1 || count == domain.size) {
                ProSampledSelection(domain, count, matching)
            } else {
                contiguous(domain, seedIndex, matching, count, checkActive)
            }
            checkActive()
            return result
        }

        private fun contiguous(
            domain: ProSampledSelectionDomain,
            seed: Int,
            matching: LongArray,
            count: Int,
            checkActive: () -> Unit
        ): ProSampledSelection {
            checkActive()
            val reached = LongArray(matching.size)
            val queue = IntArray(count)
            var next = 0
            var end = 0

            fun claim(index: Int) {
                if (matching.isMarked(index) && !reached.isMarked(index)) {
                    reached.mark(index)
                    queue[end++] = index
                }
            }

            claim(seed)
            while (next < end) {
                if (next % 1024 == 0) checkActive()
                val cell = queue[next++]
                val column = cell % domain.width
                if (column > 0) claim(cell - 1)
                if (column + 1 < domain.width) claim(cell + 1)
                if (cell >= domain.width) claim(cell - domain.width)
                if (cell < domain.size - domain.width) claim(cell + domain.width)
            }
            return ProSampledSelection(domain, end, reached)
        }

        private fun luminance(red: Int, green: Int, blue: Int): Int = 2126 * red + 7152 * green + 722 * blue
    }
}

private fun LongArray.mark(index: Int) {
    val word = index / 64
    this[word] = this[word] or (1L shl (index % 64))
}

private fun LongArray.isMarked(index: Int): Boolean =
    this[index / 64] and (1L shl (index % 64)) != 0L
