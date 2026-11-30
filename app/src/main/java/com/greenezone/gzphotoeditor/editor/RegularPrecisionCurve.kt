package com.greenezone.gzphotoeditor.editor

/** Three ordered, editable interior outputs on a black- and white-anchored linear curve. */
data class RegularPrecisionCurveEdits(
    val quarter: Float = .25f,
    val midpoint: Float = .5f,
    val threeQuarters: Float = .75f
) {
    init {
        require(quarter.isCurveOutput() && midpoint.isCurveOutput() && threeQuarters.isCurveOutput())
        require(quarter <= midpoint && midpoint <= threeQuarters)
    }

    val isNeutral: Boolean get() = quarter == .25f && midpoint == .5f && threeQuarters == .75f

    internal fun points() = CurvePoints(listOf(0f, quarter, midpoint, threeQuarters, 1f))

    internal fun wire(): String = "${quarter.toRawBits()},${midpoint.toRawBits()},${threeQuarters.toRawBits()}"

    internal companion object {
        fun read(value: String): RegularPrecisionCurveEdits? {
            if (value.length !in 5..35) return null
            val fields = value.split(',', limit = 4)
            if (fields.size != 3) return null
            val bits = fields.map { it.toIntOrNull() ?: return null }
            return try {
                RegularPrecisionCurveEdits(Float.fromBits(bits[0]), Float.fromBits(bits[1]), Float.fromBits(bits[2]))
                    .takeIf { !it.isNeutral && it.wire() == value }
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }
}

private fun Float.isCurveOutput(): Boolean = this in 0f..1f && toRawBits() != Int.MIN_VALUE

/** Master curve of working luminance, preserving the RGB ratios and the document's headroom. */
internal class RegularPrecisionCurveRows(
    private val width: Int,
    private val height: Int,
    edits: RegularPrecisionCurveEdits,
    space: PrecisionTiff16.ColorSpace,
    private val source: RegularLinearRows
) {
    init {
        require(width in 1..5600 && height in 1..5600 && width.toLong() * height <= 24_000_000L)
        require(!edits.isNeutral)
    }

    private val curve = CurveMath.prepare(edits.points())
    private val quarter = edits.quarter.toDouble()
    private val toeTangentDifference = quarter - curve.firstInnerTangent
    // Y coefficients for the declared linear RGB primaries (W3C CSS Color 4).
    private val greenY = if (space == PrecisionTiff16.ColorSpace.SRGB) 175762.0 / 245763 else 247089.0 / 357200
    private val blueY = if (space == PrecisionTiff16.ColorSpace.SRGB) 12673.0 / 175545 else 198249.0 / 2500400
    private val channels = if (source.hasAlpha) 4 else 3
    private val scratch = FloatArray(width * channels)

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
            val luminance = red + (green - red) * greenY + (blue - red) * blueY
            if (luminance <= 0.0 || luminance >= 1.0) continue
            val gain = if (luminance < .25) {
                // The black-anchored first Hermite segment has a factor t = 4Y.
                // Cancel it before dividing, including when positive Y rounds to Float zero.
                val t = luminance * 4.0
                4.0 * (quarter + toeTangentDifference * t * (1.0 - t))
            } else curve.evaluate(luminance.toFloat()).toDouble() / luminance
            if (gain == 1.0) continue
            for (channel in 0..2) {
                val index = offset + channel
                val sample = (scratch[index] * gain).toFloat()
                require(sample.isFinite()) { "The master curve exceeds the supported RGB range." }
                scratch[index] = sample
            }
        }
        checkActive()
        scratch.copyInto(output)
    }
}
