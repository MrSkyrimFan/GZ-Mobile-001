package com.greenezone.gzphotoeditor.editor

import kotlin.math.pow

/** Per-channel adjustments in EV within one luminance band. */
data class RegularPrecisionGradeRgb(val red: Float = 0f, val green: Float = 0f, val blue: Float = 0f) {
    init { require(red.isPrecisionColorAmount() && green.isPrecisionColorAmount() && blue.isPrecisionColorAmount()) }

    internal fun gains(): DoubleArray =
        doubleArrayOf(2.0.pow(red.toDouble()), 2.0.pow(green.toDouble()), 2.0.pow(blue.toDouble()))
}

data class RegularPrecisionColorGradeEdits(
    val shadows: RegularPrecisionGradeRgb = RegularPrecisionGradeRgb(),
    val midtones: RegularPrecisionGradeRgb = RegularPrecisionGradeRgb(),
    val highlights: RegularPrecisionGradeRgb = RegularPrecisionGradeRgb()
) {
    val isNeutral: Boolean get() = this == NEUTRAL

    internal fun wire(): String =
        listOf(shadows, midtones, highlights).flatMap { listOf(it.red, it.green, it.blue) }
            .joinToString(",") { it.toRawBits().toString() }

    internal companion object {
        val NEUTRAL = RegularPrecisionColorGradeEdits()

        fun read(value: String): RegularPrecisionColorGradeEdits? {
            val fields = value.split(',', limit = 10)
            if (fields.size != 9) return null
            val amounts = fields.map { Float.fromBits(it.toIntOrNull() ?: return null) }
            if (amounts.any { !it.isPrecisionColorAmount() }) return null
            fun band(index: Int) = RegularPrecisionGradeRgb(amounts[index], amounts[index + 1], amounts[index + 2])
            return RegularPrecisionColorGradeEdits(band(0), band(3), band(6))
                .takeIf { !it.isNeutral && it.wire() == value }
        }
    }
}

/** Linear Develop luminance adjustments and color grading in working RGB. */
data class RegularPrecisionToneEdits(
    val highlightsEv: Float = 0f, val shadowsEv: Float = 0f, val contrast: Float = 0f,
    val colorGrade: RegularPrecisionColorGradeEdits = RegularPrecisionColorGradeEdits.NEUTRAL
) {
    init {
        require(highlightsEv.isToneAmount() && shadowsEv.isToneAmount() && contrast.isPrecisionColorAmount())
    }

    val isNeutral: Boolean get() =
        highlightsEv == 0f && shadowsEv == 0f && contrast == 0f && colorGrade.isNeutral

    internal fun wire(): String {
        val bands = "${highlightsEv.toRawBits()},${shadowsEv.toRawBits()}"
        val tone = if (contrast == 0f) bands else "$bands,${contrast.toRawBits()}"
        return if (colorGrade.isNeutral) tone else "$tone~${colorGrade.wire()}"
    }

    internal companion object {
        const val MAX_EV = .75f

        fun read(value: String): RegularPrecisionToneEdits? {
            if (value.length !in 3..143) return null
            val sections = value.split('~', limit = 3)
            if (sections.size > 2) return null
            val colorGrade = if (sections.size == 2) RegularPrecisionColorGradeEdits.read(sections[1]) ?: return null
                else RegularPrecisionColorGradeEdits.NEUTRAL
            val fields = sections[0].split(',', limit = 4)
            if (fields.size !in 2..3) return null
            val highlights = Float.fromBits(fields[0].toIntOrNull() ?: return null)
            val shadows = Float.fromBits(fields[1].toIntOrNull() ?: return null)
            val contrast = if (fields.size == 3) Float.fromBits(fields[2].toIntOrNull() ?: return null) else 0f
            if (!highlights.isToneAmount() || !shadows.isToneAmount() || !contrast.isPrecisionColorAmount()) return null
            return RegularPrecisionToneEdits(highlights, shadows, contrast, colorGrade)
                .takeIf { !it.isNeutral && it.wire() == value }
        }
    }
}

private fun Float.isToneAmount(): Boolean =
    this in -RegularPrecisionToneEdits.MAX_EV..RegularPrecisionToneEdits.MAX_EV && toRawBits() != Int.MIN_VALUE

private fun Float.isPrecisionColorAmount(): Boolean = this in -1f..1f && toRawBits() != Int.MIN_VALUE

/** Luminance-based tone changes in linear working RGB, before delivery transfer or clipping. */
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
    private val gradeGains = edits.colorGrade.takeUnless { it.isNeutral }?.let {
        arrayOf(it.shadows.gains(), it.midtones.gains(), it.highlights.gains())
    }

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
            val luma = red + (green - red) * greenY + (blue - red) * blueY
            val bandGain = toneGain(luma)
            val adjustedLuma = luma * bandGain
            val gain = bandGain * contrastGain(adjustedLuma)
            val grade = gradeGains?.takeIf { luma > 0.0 }
            if (gain == 1.0 && grade == null) continue
            val gradedLuma = luma * gain
            val firstBand = if (gradedLuma <= CONTRAST_PIVOT) 0 else 1
            val mix = if (grade == null) 0.0 else gradeMix(gradedLuma, firstBand)
            for (channel in 0..2) {
                val index = offset + channel
                val channelGain = if (grade == null) 1.0 else {
                    val low = grade[firstBand][channel]
                    low + (grade[firstBand + 1][channel] - low) * mix
                }
                val sample = (scratch[index] * gain * channelGain).toFloat()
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

    // Scale all three working channels by the same bounded gain around middle gray.
    private fun contrastGain(luma: Double): Double =
        if (edits.contrast == 0f || luma <= 0.0) 1.0
        else 1.0 + edits.contrast * ((luma - CONTRAST_PIVOT) / (luma + CONTRAST_PIVOT))

    private fun gradeMix(luma: Double, firstBand: Int): Double {
        val fraction = if (firstBand == 0) luma / CONTRAST_PIVOT
            else (luma - CONTRAST_PIVOT) / (HIGHLIGHT_CEILING - CONTRAST_PIVOT)
        return smoothStep(fraction.coerceIn(0.0, 1.0))
    }

    private fun smoothStep(x: Double): Double = x * x * (3.0 - 2.0 * x)

    private companion object {
        const val CONTRAST_PIVOT = .18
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
