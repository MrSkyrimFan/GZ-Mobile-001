package com.greenezone.gzphotoeditor.editor

import kotlin.math.pow

/** Independent Develop controls, in EV at the fully affected end of each tone band. */
data class RegularPrecisionToneEdits(val highlightsEv: Float = 0f, val shadowsEv: Float = 0f) {
    init {
        require(highlightsEv.isToneAmount() && shadowsEv.isToneAmount())
    }

    val isNeutral: Boolean get() = highlightsEv == 0f && shadowsEv == 0f

    internal fun wire(): String = "${highlightsEv.toRawBits()},${shadowsEv.toRawBits()}"

    internal companion object {
        const val MAX_EV = .75f

        fun read(value: String): RegularPrecisionToneEdits? {
            if (value.length !in 3..23) return null
            val fields = value.split(',', limit = 3)
            if (fields.size != 2) return null
            val highlights = Float.fromBits(fields[0].toIntOrNull() ?: return null)
            val shadows = Float.fromBits(fields[1].toIntOrNull() ?: return null)
            if (!highlights.isToneAmount() || !shadows.isToneAmount()) return null
            return RegularPrecisionToneEdits(highlights, shadows).takeIf { !it.isNeutral && it.wire() == value }
        }
    }
}

private fun Float.isToneAmount(): Boolean =
    this in -RegularPrecisionToneEdits.MAX_EV..RegularPrecisionToneEdits.MAX_EV && toRawBits() != Int.MIN_VALUE

/** Smooth luminance-band gains in linear working RGB, before delivery transfer or clipping. */
internal class RegularPrecisionToneRows(
    private val width: Int,
    private val height: Int,
    private val edits: RegularPrecisionToneEdits,
    space: PrecisionTiff16.ColorSpace,
    private val source: RegularLinearRows
) {
    init {
        require(width in 1..5600 && height in 1..5600 && width.toLong() * height <= 24_000_000L)
        require(!edits.isNeutral)
    }

    // The Y row of the Web Color 4 linear RGB → XYZ D65 matrix for each working space.
    private val greenY = if (space == PrecisionTiff16.ColorSpace.SRGB) 175762.0 / 245763 else 247089.0 / 357200
    private val blueY = if (space == PrecisionTiff16.ColorSpace.SRGB) 12673.0 / 175545 else 198249.0 / 2500400
    private val channels = if (source.hasAlpha) 4 else 3
    private val scratch = FloatArray(width * channels)
    private val shadowFloorGain = 2.0.pow(edits.shadowsEv.toDouble())
    private val highlightCeilingGain = 2.0.pow(edits.highlightsEv.toDouble())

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
            // The RGB-to-Y weights sum to one, so equal RGB samples use their exact gray value.
            val gain = toneGain(red + (green - red) * greenY + (blue - red) * blueY)
            if (gain == 1.0) continue
            for (channel in 0..2) {
                val index = offset + channel
                val sample = (scratch[index] * gain).toFloat()
                require(sample.isFinite()) { "The tone adjustment exceeds the supported RGB range." }
                scratch[index] = sample
            }
        }
        checkActive()
        scratch.copyInto(output)
    }

    private fun toneGain(y: Double): Double = when {
        y <= 0.0 -> 1.0
        y <= SHADOW_FLOOR -> shadowFloorGain
        y < SHADOW_END && edits.shadowsEv != 0f ->
            2.0.pow(edits.shadowsEv * (1.0 - smoothStep((y - SHADOW_FLOOR) / (SHADOW_END - SHADOW_FLOOR))))
        y >= HIGHLIGHT_CEILING -> highlightCeilingGain
        y > HIGHLIGHT_START && edits.highlightsEv != 0f ->
            2.0.pow(edits.highlightsEv * regularPrecisionHighlightWeight(y))
        else -> 1.0
    }

    private fun smoothStep(x: Double): Double = x * x * (3.0 - 2.0 * x)

    private companion object {
        const val SHADOW_FLOOR = .015
        const val SHADOW_END = .18
    }
}

private const val HIGHLIGHT_START = .30
private const val HIGHLIGHT_CEILING = .80

internal fun regularPrecisionHighlightWeight(luma: Double): Double {
    val band = ((luma - HIGHLIGHT_START) / (HIGHLIGHT_CEILING - HIGHLIGHT_START)).coerceIn(0.0, 1.0)
    return band * band * (3.0 - 2.0 * band)
}
