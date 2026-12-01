package com.greenezone.gzphotoeditor.editor

import kotlin.math.floor
import kotlin.math.roundToInt

enum class ProColorRangeRefinementOperation(val label: String) {
    GROW("Grow"),
    SHRINK("Shrink"),
    FEATHER("Feather")
}

/** One reversible edge setting expressed in oriented original photo pixels. */
data class ProColorRangeRefinement(val operation: ProColorRangeRefinementOperation, val radiusPx: Int) {
    init { require(radiusPx in 1..MAX_RADIUS) }

    companion object {
        const val MAX_RADIUS = 8
        internal const val LEGACY_MAX_SOURCE_PIXELS = 262_144L

        internal fun supports(size: ProPixelSize, allowLargeSource: Boolean = true): Boolean =
            ProColorRangeMask.supports(size) && (allowLargeSource || size.pixelCount <= LEGACY_MAX_SOURCE_PIXELS)
    }
}

/** Resolved grayscale view of immutable sampled bits. The original recipe remains authoritative. */
internal class ProColorRangeRefinedCoverage private constructor(
    private val size: ProPixelSize,
    private val coverage: ByteArray
) {
    fun write(region: ProMaskRegion, output: IntArray, checkActive: () -> Unit) {
        require(output.size >= region.size)
        for (row in 0 until region.height) {
            checkActive()
            val y = (region.rowOffset + row).toDouble()
            for (column in 0 until region.width) {
                val x = (region.columnOffset + column).toDouble()
                val u = region.firstX + x * region.columnX + y * region.rowX
                val v = region.firstY + x * region.columnY + y * region.rowY
                output[row * region.width + column] = sample(u, v)
            }
        }
    }

    private fun sample(u: Double, v: Double): Int {
        if (!(u >= 0.0 && u < 1.0 && v >= 0.0 && v < 1.0)) return 0
        val x = (u * size.width - .5).coerceIn(0.0, size.width - 1.0)
        val y = (v * size.height - .5).coerceIn(0.0, size.height - 1.0)
        val left = floor(x).toInt()
        val top = floor(y).toInt()
        val right = minOf(left + 1, size.width - 1)
        val bottom = minOf(top + 1, size.height - 1)
        val xMix = x - left
        val yMix = y - top
        val upper = at(left, top) * (1.0 - xMix) + at(right, top) * xMix
        val lower = at(left, bottom) * (1.0 - xMix) + at(right, bottom) * xMix
        return (upper * (1.0 - yMix) + lower * yMix).roundToInt()
    }

    private fun at(x: Int, y: Int): Int = coverage[y * size.width + x].toInt() and 255

    companion object {
        fun build(
            mask: ProColorRangeMask, spec: ProColorRangeRefinement, checkActive: () -> Unit
        ): ProColorRangeRefinedCoverage {
            val size = mask.size
            require(ProColorRangeRefinement.supports(size))
            checkActive()
            // One byte per original pixel, bounded by the Color Range source limit. The kernel uses 128px tiles.
            val bits = mask.copyCoverage()
            val output = ByteArray(size.pixelCount.toInt())
            val edge = 128
            val work = ByteArray(edge * edge)
            val domain = ProSelectionBounds(size.width, size.height)
            val operation = when (spec.operation) {
                ProColorRangeRefinementOperation.GROW -> ProSelectionRefinementKind.GROW
                ProColorRangeRefinementOperation.SHRINK -> ProSelectionRefinementKind.SHRINK
                ProColorRangeRefinementOperation.FEATHER -> ProSelectionRefinementKind.FEATHER
            }
            for (top in 0 until size.height step edge) {
                for (left in 0 until size.width step edge) {
                    val tile = ProSelectionTile(minOf(edge, size.width - left), minOf(edge, size.height - top), left, top)
                    ProSelectionRefinement.fill(operation, spec.radiusPx, tile, domain, work, checkActive) { part, raw ->
                        for (row in 0 until part.height) {
                            checkActive()
                            val start = (part.rowOffset + row) * size.width + part.columnOffset
                            for (column in 0 until part.width) {
                                val index = start + column
                                val bit = bits[index / 8].toInt() and (1 shl (index % 8))
                                raw[row * part.width + column] = if (bit != 0) 0xff.toByte() else 0.toByte()
                            }
                        }
                    }
                    for (row in 0 until tile.height) {
                        checkActive()
                        val offset = row * tile.width
                        work.copyInto(output, (top + row) * size.width + left, offset, offset + tile.width)
                    }
                }
            }
            checkActive()
            return ProColorRangeRefinedCoverage(size, output)
        }
    }
}
