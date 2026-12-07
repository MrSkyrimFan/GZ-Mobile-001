package com.greenezone.gzphotoeditor.editor

import kotlin.math.abs
import kotlin.math.pow

/** Bounded integer translation for tripod brackets with verified overlapping texture. */
internal object RegularHdrAlignment {
    const val MAX_SHIFT = 12
    const val MIN_EDGE = 40
    private const val MAX_SAMPLES_PER_AXIS = 112
    private const val MAX_ERROR = .08
    private const val MIN_MARGIN = .012

    /** A reference pixel at (x,y) is sampled at (x+dx,y+dy) in the contributing image. */
    data class Offset(val dx: Int, val dy: Int) {
        init { require(dx in -MAX_SHIFT..MAX_SHIFT && dy in -MAX_SHIFT..MAX_SHIFT) }
    }

    data class Crop(val left: Int, val top: Int, val width: Int, val height: Int)

    class Prepared internal constructor(val width: Int, val height: Int, internal val luminance: FloatArray)

    fun prepare(
        width: Int, height: Int, stops: Double, checkActive: () -> Unit = {},
        colorSpace: PrecisionTiff16.ColorSpace = PrecisionTiff16.ColorSpace.SRGB,
        readRow: (y: Int, rgb: FloatArray) -> Unit
    ): Prepared {
        require(width in MIN_EDGE..RegularHdrSource.MAX_EDGE && height in MIN_EDGE..RegularHdrSource.MAX_EDGE &&
            width.toLong() * height <= RegularHdrSource.MAX_PIXELS && stops.isFinite() && abs(stops) <= 12.0)
        checkActive()
        val scale = 2.0.pow(-stops)
        val luma = FloatArray(width * height)
        val row = FloatArray(width * 3)
        for (y in 0 until height) {
            checkActive()
            row.fill(Float.NaN)
            readRow(y, row)
            for (x in 0 until width) {
                val offset = x * 3
                val r = row[offset]
                val g = row[offset + 1]
                val b = row[offset + 2]
                require(r in 0f..1f && g in 0f..1f && b in 0f..1f) { "Invalid bracket RGB data." }
                val signal = hdrCaptureLuminance(r, g, b, colorSpace)
                luma[y * width + x] = if (signal < .004f || maxOf(r, g, b) >= .975f) Float.NaN
                    else (signal * scale).toFloat()
            }
        }
        return Prepared(width, height, luma)
    }

    fun align(reference: Prepared, source: Prepared, checkActive: () -> Unit = {}): Offset {
        require(reference.width == source.width && reference.height == source.height)
        val width = reference.width
        val height = reference.height
        val stride = maxOf(1, (maxOf(width, height) + MAX_SAMPLES_PER_AXIS - 1) / MAX_SAMPLES_PER_AXIS)
        val margin = MAX_SHIFT + 1
        val anchor = ArrayList<Int>()
        for (y in margin until height - margin step stride) {
            checkActive()
            for (x in margin until width - margin step stride) {
                val index = y * width + x
                val luma = reference.luminance
                val value = luma[index]
                val texture = abs(luma[index + 1] - luma[index - 1]) +
                    abs(luma[index + width] - luma[index - width])
                if (value.isFinite() && texture > .012f + .08f * value) anchor += index
            }
        }
        require(anchor.size >= 32) { "The reference bracket has too little usable alignment texture." }
        val minimumOverlap = maxOf(24, (anchor.size * 2) / 5)
        var best = Double.POSITIVE_INFINITY
        var second = Double.POSITIVE_INFINITY
        var selected: Offset? = null
        for (dy in -MAX_SHIFT..MAX_SHIFT) {
            checkActive()
            for (dx in -MAX_SHIFT..MAX_SHIFT) {
                val shift = dy * width + dx
                var comparable = 0
                var error = 0.0
                for (index in anchor) {
                    val sample = source.luminance[index + shift]
                    if (!sample.isFinite()) continue
                    val expected = reference.luminance[index]
                    error += (abs(expected - sample) / (.02 + maxOf(abs(expected), abs(sample)))).coerceAtMost(1.0)
                    comparable++
                }
                if (comparable < minimumOverlap) continue
                val coveragePenalty = .08 * (anchor.size - comparable) / anchor.size
                val candidate = error / comparable + coveragePenalty
                if (candidate < best) {
                    second = best
                    best = candidate
                    selected = Offset(dx, dy)
                } else if (candidate < second) second = candidate
            }
        }
        checkActive()
        require(selected != null && best <= MAX_ERROR && second.isFinite() && second - best >= MIN_MARGIN) {
            "The bracket could not be aligned reliably. Use matching tripod photos with overlap and detail."
        }
        return selected
    }

    fun commonCrop(width: Int, height: Int, offsets: List<Offset>): Crop {
        require(offsets.isNotEmpty())
        val left = maxOf(0, -offsets.minOf { it.dx })
        val right = minOf(width, width - offsets.maxOf { it.dx })
        val top = maxOf(0, -offsets.minOf { it.dy })
        val bottom = minOf(height, height - offsets.maxOf { it.dy })
        val crop = Crop(left, top, right - left, bottom - top)
        require(hasRequiredArea(width, height, crop)) { "The aligned bracket has too little common coverage." }
        return crop
    }

    fun coversCrop(width: Int, height: Int, crop: Crop, offsets: List<Offset>): Boolean {
        if (crop.left < 0 || crop.top < 0 || offsets.isEmpty() || !hasRequiredArea(width, height, crop)) return false
        val left = crop.left.toLong()
        val top = crop.top.toLong()
        val right = left + crop.width
        val bottom = top + crop.height
        return right <= width && bottom <= height && offsets.all { offset ->
            left + offset.dx >= 0 && right + offset.dx <= width &&
                top + offset.dy >= 0 && bottom + offset.dy <= height
        }
    }

    private fun hasRequiredArea(width: Int, height: Int, crop: Crop): Boolean =
        crop.width >= MIN_EDGE / 2 && crop.height >= MIN_EDGE / 2 &&
            crop.width.toLong() * crop.height >= width.toLong() * height * 3 / 4
}

internal fun hdrCaptureLuminance(r: Float, g: Float, b: Float, colorSpace: PrecisionTiff16.ColorSpace): Float =
    when (colorSpace) {
        PrecisionTiff16.ColorSpace.SRGB -> .2126f * r + .7152f * g + .0722f * b
        PrecisionTiff16.ColorSpace.DISPLAY_P3 -> (35783f / 156275f) * r + (247089f / 357200f) * g + (198249f / 2500400f) * b
    }
