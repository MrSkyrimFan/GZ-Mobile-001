package com.greenezone.gzphotoeditor.editor

import kotlin.math.floor
import kotlin.math.roundToInt

/** A separate native grayscale base, taken from an imported PSD user pixel mask. */
class ProImportedPixelMask internal constructor(
    val size: ProPixelSize,
    val outside: Int,
    samples: ByteArray
) {
    init {
        require(supports(size) && samples.size.toLong() == size.pixelCount)
        require(outside == 0 || outside == 255)
    }

    private val coverage = samples.copyOf()

    fun copySamples(): ByteArray = coverage.copyOf()

    internal fun write(region: ProMaskRegion, output: IntArray, checkActive: () -> Unit) {
        require(output.size >= region.size)
        for (row in 0 until region.height) {
            checkActive()
            val r = region.rowOffset + row
            for (column in 0 until region.width) {
                val c = region.columnOffset + column
                val x = region.firstX + (c * region.columnX + r * region.rowX)
                val y = region.firstY + (c * region.columnY + r * region.rowY)
                output[row * region.width + column] = sample(x, y)
            }
        }
    }

    private fun sample(u: Double, v: Double): Int {
        if (u !in 0.0..1.0 || v !in 0.0..1.0) return 0
        val x = (u * size.width - .5).coerceIn(0.0, size.width - 1.0)
        val y = (v * size.height - .5).coerceIn(0.0, size.height - 1.0)
        val left = floor(x).toInt()
        val top = floor(y).toInt()
        val right = minOf(left + 1, size.width - 1)
        val bottom = minOf(top + 1, size.height - 1)
        val fx = x - left
        val fy = y - top
        fun at(column: Int, row: Int) = coverage[row * size.width + column].toInt() and 255
        val a = at(left, top) * (1 - fx) + at(right, top) * fx
        val b = at(left, bottom) * (1 - fx) + at(right, bottom) * fx
        return (a * (1 - fy) + b * fy).roundToInt()
    }

    override fun equals(other: Any?): Boolean = other is ProImportedPixelMask &&
        size == other.size && outside == other.outside && coverage.contentEquals(other.coverage)

    override fun hashCode(): Int = 31 * (31 * size.hashCode() + outside) + coverage.contentHashCode()

    companion object {
        internal const val MAX_LAYER_SAMPLES = 262_144L
        internal const val MAX_DOCUMENT_SAMPLES = 1_048_576L

        internal fun supports(size: ProPixelSize): Boolean = size.pixelCount <= MAX_LAYER_SAMPLES
    }
}
