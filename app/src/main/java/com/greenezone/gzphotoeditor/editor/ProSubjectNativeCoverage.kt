package com.greenezone.gzphotoeditor.editor

import kotlin.math.abs

/** Lifts a bounded subject preview using edge evidence from the verified, oriented original. */
internal object ProSubjectNativeCoverage {
    const val MAX_EDGE = 2048
    const val MAX_PIXELS = 3_000_000

    private const val SUBPIXEL = 1024
    private const val SPATIAL_RADIUS = SUBPIXEL * 3 / 2
    private const val RANGE_RADIUS = 64
    private const val NO_HINT = 128

    /**
     * [readOriginalRow] fills a row with straight ARGB from the exact source bound to [guidance].
     * The result stores coverage independently of source opacity. The renderer applies opacity.
     */
    fun lift(
        guidance: ProSubjectGuidance,
        proxy: ProSubjectMask,
        proxyStraightArgb: IntArray,
        readOriginalRow: (row: Int, destination: IntArray) -> Unit,
        checkActive: () -> Unit = {}
    ): ByteArray {
        val size = guidance.basis.source.size
        val proxySize = proxy.sampleSize
        require(size.edge <= MAX_EDGE && size.pixelCount <= MAX_PIXELS)
        require(proxy.basis == guidance.basis && validSubjectSampleSize(guidance.basis, proxySize))
        require(proxyStraightArgb.size.toLong() == proxySize.pixelCount)
        checkActive()

        val proxyGuide = ProxyGuide(proxy, proxyStraightArgb, checkActive)
        val columns = IntArray(size.width) { proxyPosition(it, size.width, proxySize.width) }
        val source = IntArray(size.width)
        val hints = IntArray(size.width)
        val hintSampler = subjectHintSampler(guidance.hints, size, checkActive)
        val coverage = ByteArray(size.pixelCount.toInt())
        for (row in 0 until size.height) {
            checkActive()
            readOriginalRow(row, source)
            checkActive()
            hints.fill(NO_HINT)
            hintSampler.apply(
                ProMaskRegion(size.width, 1, .5 / size.width, .5 / size.height,
                    1.0 / size.width, 0.0, 0.0, 1.0 / size.height, rowOffset = row),
                hints, checkActive
            )
            val proxyY = proxyPosition(row, size.height, proxySize.height)
            val start = row * size.width
            for (column in 0 until size.width) {
                val pixel = source[column]
                val alpha = when {
                    pixel ushr 24 == 0 -> 0
                    hints[column] != NO_HINT -> hints[column]
                    else -> proxyGuide.coverageAt(pixel, columns[column], proxyY)
                }
                coverage[start + column] = alpha.toByte()
            }
        }
        checkActive()
        return coverage
    }

    private class ProxyGuide(proxy: ProSubjectMask, straightArgb: IntArray, checkActive: () -> Unit) {
        private val width = proxy.sampleSize.width
        private val height = proxy.sampleSize.height
        private val samples = proxy.copySamples()
        private val colors = IntArray(straightArgb.size) { index ->
            if (index % width == 0) checkActive()
            premultiplied(straightArgb[index])
        }

        // A compact-support joint bilateral kernel, centered on original pixel centers.
        fun coverageAt(pixel: Int, x: Int, y: Int): Int {
            val reference = premultiplied(pixel)
            val column = x / SUBPIXEL
            val row = y / SUBPIXEL
            val left = maxOf(0, column - 1)
            val right = minOf(width - 1, column + 1)
            val top = maxOf(0, row - 1)
            val bottom = minOf(height - 1, row + 1)
            var mass = 0L
            var total = 0L
            var spatialMass = 0L
            var spatialTotal = 0L
            for (proxyRow in top..bottom) {
                val rowWeight = spatialWeight(y, proxyRow)
                for (proxyColumn in left..right) {
                    val index = proxyRow * width + proxyColumn
                    val sample = samples[index].toInt() and 255
                    val spatial = rowWeight * spatialWeight(x, proxyColumn)
                    val weight = spatial * rangeWeight(reference, colors[index])
                    mass += weight
                    total += weight.toLong() * sample
                    spatialMass += spatial
                    spatialTotal += spatial.toLong() * sample
                }
            }
            // With no similar proxy taps, use deterministic spatial interpolation.
            return if (mass > 0L) ((total + mass / 2) / mass).toInt()
            else ((spatialTotal + spatialMass / 2) / spatialMass).toInt()
        }
    }

    private fun proxyPosition(pixel: Int, size: Int, proxySize: Int): Int =
        (((2L * pixel + 1) * proxySize * SUBPIXEL) / (2 * size)).toInt()

    private fun spatialWeight(position: Int, sample: Int): Int =
        maxOf(0, SPATIAL_RADIUS - abs(position - (sample * SUBPIXEL + SUBPIXEL / 2)))

    private fun rangeWeight(a: Int, b: Int): Int {
        val distance = maxOf(
            maxOf(abs((a ushr 24) - (b ushr 24)), abs((a ushr 16 and 255) - (b ushr 16 and 255))),
            maxOf(abs((a ushr 8 and 255) - (b ushr 8 and 255)), abs((a and 255) - (b and 255)))
        )
        return maxOf(0, RANGE_RADIUS - distance)
    }

    private fun premultiplied(pixel: Int): Int {
        val alpha = pixel ushr 24
        val red = ((pixel ushr 16 and 255) * alpha + 127) / 255
        val green = ((pixel ushr 8 and 255) * alpha + 127) / 255
        val blue = ((pixel and 255) * alpha + 127) / 255
        return (alpha shl 24) or (red shl 16) or (green shl 8) or blue
    }
}
