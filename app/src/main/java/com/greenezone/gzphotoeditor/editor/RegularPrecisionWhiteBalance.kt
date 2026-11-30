package com.greenezone.gzphotoeditor.editor

/** Source-relative warmth and tint for a verified high-bit document. */
data class RegularWhiteBalanceEdits(val warmth: Float = 0f, val tint: Float = 0f) {
    init {
        require(warmth.isWhiteBalanceAmount() && tint.isWhiteBalanceAmount())
    }

    val isNeutral: Boolean get() = warmth == 0f && tint == 0f

    internal fun wire(): String = "${warmth.toRawBits()},${tint.toRawBits()}"

    internal fun targetWhite(): DngColorTransform.Chromaticity = DngColorTransform.Chromaticity(
        x = .3127 + .026 * warmth + .008 * tint,
        y = .3290 + .016 * warmth - .018 * tint
    )

    internal companion object {
        fun read(value: String): RegularWhiteBalanceEdits? {
            if (value.length !in 3..23) return null
            val points = value.split(',', limit = 3)
            if (points.size != 2) return null
            val warmth = Float.fromBits(points[0].toIntOrNull() ?: return null)
            val tint = Float.fromBits(points[1].toIntOrNull() ?: return null)
            return if (warmth.isWhiteBalanceAmount() && tint.isWhiteBalanceAmount()) {
                RegularWhiteBalanceEdits(warmth, tint).takeIf { !it.isNeutral && it.wire() == value }
            } else null
        }
    }
}

private fun Float.isWhiteBalanceAmount(): Boolean = this in -1f..1f && toRawBits() != Int.MIN_VALUE

/**
 * Adjusts D65 linear working RGB toward a unit-luminance white using the
 * ICC linear Bradford transform. Signed RGB and straight alpha remain intact.
 */
internal class RegularPrecisionWhiteBalanceRows(
    private val width: Int,
    private val height: Int,
    edits: RegularWhiteBalanceEdits,
    space: PrecisionTiff16.ColorSpace,
    private val source: RegularLinearRows
) {
    init {
        require(width in 1..5600 && height in 1..5600 && width.toLong() * height <= 24_000_000L)
        require(!edits.isNeutral)
    }

    private val channels = if (source.hasAlpha) 4 else 3
    private val scratch = FloatArray(width * channels)
    private val matrix = DngColorTransform.workingWhiteAdaptation(
        if (space == PrecisionTiff16.ColorSpace.SRGB) DngColorTransform.Space.LINEAR_SRGB
        else DngColorTransform.Space.LINEAR_DISPLAY_P3,
        edits.targetWhite()
    )

    fun writeRow(y: Int, output: FloatArray, checkActive: () -> Unit) {
        require(y in 0 until height && output.size >= scratch.size)
        checkActive()
        scratch.fill(Float.NaN)
        source.read(y, scratch)
        for (x in 0 until width) {
            if (x and 63 == 0) checkActive()
            val offset = x * channels
            val red = scratch[offset].toDouble()
            val green = scratch[offset + 1].toDouble()
            val blue = scratch[offset + 2].toDouble()
            require(red.isFinite() && green.isFinite() && blue.isFinite())
            if (source.hasAlpha) {
                val alpha = scratch[offset + 3]
                require(alpha in 0f..1f)
                if (alpha == 0f) continue
            }
            for (channel in 0..2) {
                val first = channel * 3
                val sample = (matrix[first] * red + matrix[first + 1] * green + matrix[first + 2] * blue).toFloat()
                require(sample.isFinite()) { "The white-balance adjustment exceeds the supported RGB range." }
                scratch[offset + channel] = sample
            }
        }
        checkActive()
        scratch.copyInto(output)
    }
}
