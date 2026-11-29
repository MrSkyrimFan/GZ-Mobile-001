package com.greenezone.gzphotoeditor.editor

/** A source-bound, finite saturation adjustment on the declared working primaries. */
data class RegularPrecisionSaturationEdits(val amount: Float = 0f) {
    init { require(amount in -1f..1f && amount.toRawBits() != Int.MIN_VALUE) }

    val isNeutral: Boolean get() = amount == 0f

    internal fun wire(): String = amount.toRawBits().toString()

    internal companion object {
        fun read(value: String): RegularPrecisionSaturationEdits? {
            if (value.length !in 1..11) return null
            val bits = value.toIntOrNull() ?: return null
            val amount = Float.fromBits(bits)
            if (amount !in -1f..1f || amount == 0f) return null
            return RegularPrecisionSaturationEdits(amount).takeIf { it.wire() == value }
        }
    }
}

/**
 * Working-space saturation for finite straight RGB. -1 removes chroma, 0 preserves the row,
 * and +1 doubles the chroma around the luminance of the declared linear RGB primaries.
 */
internal class RegularPrecisionSaturationRows(
    private val width: Int,
    private val height: Int,
    saturation: Float,
    colorSpace: PrecisionTiff16.ColorSpace,
    private val source: RegularLinearRows
) {
    init {
        require(width in 1..5600 && height in 1..5600 && width.toLong() * height <= 24_000_000L)
        require(saturation in -1f..1f) { "Saturation must be from -1 to 1." }
    }

    private val chromaScale = 1.0 + saturation.toDouble()
    private val hasAlpha = source.hasAlpha
    private val channels = if (hasAlpha) 4 else 3
    private val scratch = FloatArray(width * channels)

    // The Y row of linear sRGB/Display P3 to XYZ D65, W3C CSS Color 4.
    private val greenY = if (colorSpace == PrecisionTiff16.ColorSpace.SRGB) 175762.0 / 245763 else 247089.0 / 357200
    private val blueY = if (colorSpace == PrecisionTiff16.ColorSpace.SRGB) 12673.0 / 175545 else 198249.0 / 2500400

    fun writeRow(y: Int, destination: FloatArray, checkActive: () -> Unit) {
        require(y in 0 until height && destination.size >= scratch.size)
        checkActive()
        scratch.fill(Float.NaN)
        source.read(y, scratch)
        for (x in 0 until width) {
            if (x and 63 == 0) checkActive()
            val offset = x * channels
            val red = scratch[offset].toDouble()
            val green = scratch[offset + 1].toDouble()
            val blue = scratch[offset + 2].toDouble()
            require(red.isFinite() && green.isFinite() && blue.isFinite()) {
                "The linear source did not supply a complete finite RGB row."
            }
            if (hasAlpha) {
                val alpha = scratch[offset + 3]
                require(alpha in 0f..1f) { "Alpha must be straight coverage from 0 to 1." }
                if (alpha == 0f) continue
            }
            if (chromaScale == 1.0 || (red == green && green == blue)) continue

            val luminance = red + (green - red) * greenY + (blue - red) * blueY
            val center = luminance * (1.0 - chromaScale)
            for (channel in 0..2) {
                val index = offset + channel
                val sample = (scratch[index] * chromaScale + center).toFloat()
                require(sample.isFinite()) { "Saturation exceeds the supported RGB range." }
                scratch[index] = sample
            }
        }
        checkActive()
        scratch.copyInto(destination)
    }
}
