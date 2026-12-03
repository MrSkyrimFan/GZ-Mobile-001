package com.greenezone.gzphotoeditor.editor

import kotlin.math.pow

/** A scene-linear luminance chosen as the start of output white, after the current EV edit. */
internal enum class RegularHdrWhitePoint(val multiplier: Int) {
    TWO(2), FOUR(4), EIGHT(8);

    companion object {
        fun fromWire(value: Any?): RegularHdrWhitePoint? =
            (value as? Int)?.let { number -> entries.singleOrNull { it.multiplier == number } }
    }
}

/** Reinhard et al. (2002), global white-point curve and neutral-axis gamut fit in the SDR output space. */
internal class RegularHdrToneMap(
    whitePoint: RegularHdrWhitePoint, exposureEv: Float,
    colorSpace: PrecisionTiff16.ColorSpace = PrecisionTiff16.ColorSpace.SRGB
) {
    private val inverseWhiteSquare = 1.0 / (whitePoint.multiplier * whitePoint.multiplier)
    private val exposure = 2.0.pow(exposureEv.toDouble())
    // The Y row of the linear sRGB and Display P3 matrices at D65.
    private val greenY = if (colorSpace == PrecisionTiff16.ColorSpace.SRGB) .71516867876775593 else 247089.0 / 357200
    private val blueY = if (colorSpace == PrecisionTiff16.ColorSpace.SRGB) .072192315360733715 else 198249.0 / 2500400
    private val redY = if (colorSpace == PrecisionTiff16.ColorSpace.SRGB) .21263900587151036 else 1.0 - greenY - blueY

    init {
        require(exposureEv.isFinite() && exposureEv in -2f..2f)
    }

    /** Transform one complete straight RGB(A) row in place. HDR source storage remains immutable. */
    fun mapRow(row: FloatArray, hasAlpha: Boolean, checkActive: () -> Unit = {}) {
        val stride = if (hasAlpha) 4 else 3
        require(row.isNotEmpty() && row.size % stride == 0) { "Invalid HDR tone-map row." }
        for (i in row.indices step stride) {
            if ((i / stride) % 64 == 0) checkActive()
            val red = nonNegative(row[i])
            val green = nonNegative(row[i + 1])
            val blue = nonNegative(row[i + 2])
            val luminance = redY * red + greenY * green + blueY * blue
            if (luminance == 0.0) {
                row[i] = 0f
                row[i + 1] = 0f
                row[i + 2] = 0f
                continue
            }
            val displayed = (luminance * (1.0 + luminance * inverseWhiteSquare) / (1.0 + luminance)).coerceAtMost(1.0)
            val gain = displayed / luminance
            val peak = maxOf(red, green, blue) * gain
            // A single chroma factor preserves the direction around neutral and keeps luminance.
            val chroma = if (peak > 1.0) (1.0 - displayed) / (peak - displayed) else 1.0
            row[i] = fit(red, gain, displayed, chroma)
            row[i + 1] = fit(green, gain, displayed, chroma)
            row[i + 2] = fit(blue, gain, displayed, chroma)
        }
        checkActive()
    }

    private fun nonNegative(value: Float): Double {
        require(value.isFinite()) { "Nonfinite scene-linear HDR sample." }
        return value.toDouble().coerceAtLeast(0.0) * exposure
    }

    private fun fit(color: Double, gain: Double, displayed: Double, chroma: Double): Float =
        (displayed + (color * gain - displayed) * chroma).coerceIn(0.0, 1.0).toFloat()
}
