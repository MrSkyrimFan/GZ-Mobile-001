package com.greenezone.gzphotoeditor.editor

import kotlin.math.ceil
import kotlin.math.log2
import kotlin.math.pow

/** Recommends one bounded exposure and tone-band edit from captured linear sRGB samples. */
internal object RegularPrecisionAutoTone {
    data class Suggestion(val exposure: Float, val tone: RegularPrecisionToneEdits)

    private const val GRID_EDGE = 64
    private const val MID_GRAY = .21404114048223255 // Linear equivalent of encoded sRGB .50.
    private const val HIGHLIGHT_TARGET = .94
    private const val MAX_EXPOSURE = .45
    private const val MAX_HIGHLIGHT_REDUCTION = .55
    private const val MIN_EDIT_EV = .015

    fun estimateFromLinearSrgb(
        width: Int, height: Int, source: RegularLinearRows, checkActive: () -> Unit = {}
    ): Suggestion? {
        require(width in 1..5600 && height in 1..5600 && width.toLong() * height <= 24_000_000L)
        val columns = minOf(width, GRID_EDGE)
        val rows = minOf(height, GRID_EDGE)
        val channels = if (source.hasAlpha) 4 else 3
        val scratch = FloatArray(width * channels)
        val sampled = DoubleArray(columns * rows)
        var count = 0
        for (j in 0 until rows) {
            checkActive()
            scratch.fill(Float.NaN)
            source.read((2 * j + 1) * height / (2 * rows), scratch)
            for (i in 0 until columns) {
                val offset = (2 * i + 1) * width / (2 * columns) * channels
                if (source.hasAlpha && scratch[offset + 3] !in .95f..1f) continue
                val red = scratch[offset].toDouble()
                val green = scratch[offset + 1].toDouble()
                val blue = scratch[offset + 2].toDouble()
                val luma = red + (green - red) * (175762.0 / 245763) + (blue - red) * (12673.0 / 175545)
                if (luma.isFinite()) sampled[count++] = luma.coerceAtLeast(0.0)
            }
        }
        checkActive()
        if (count < 16) return null
        sampled.sort(0, count)
        fun percentile(point: Double): Double = sampled[ceil(count * point).toInt() - 1]
        val low = percentile(.03)
        val mid = percentile(.50)
        val high = percentile(.97)
        if (mid <= 0.0 || high - low < .03) return null

        var exposure = log2(MID_GRAY / mid).coerceIn(-MAX_EXPOSURE, MAX_EXPOSURE)
        val highlightWeight = regularPrecisionHighlightWeight(high)
        var highlights = 0.0
        if (highlightWeight > 0.0 && high * 2.0.pow(exposure) > HIGHLIGHT_TARGET) {
            highlights = (log2(HIGHLIGHT_TARGET / high) - exposure) / highlightWeight
            highlights = highlights.coerceIn(-MAX_HIGHLIGHT_REDUCTION, 0.0)
            // Keep highlight limits conservative even when the selected band reaches its own bound.
            exposure = minOf(exposure,
                (log2(HIGHLIGHT_TARGET / high) - highlights * highlightWeight).coerceAtLeast(-MAX_EXPOSURE))
        }
        val shadows = if (low > 0.0 && low < .015) .12f else 0f
        fun amount(value: Double): Float = if (kotlin.math.abs(value) < MIN_EDIT_EV) 0f else value.toFloat()
        return Suggestion(amount(exposure), RegularPrecisionToneEdits(amount(highlights), shadows))
    }
}
