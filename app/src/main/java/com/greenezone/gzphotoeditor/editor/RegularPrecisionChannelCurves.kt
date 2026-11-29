package com.greenezone.gzphotoeditor.editor

/** Three independent curves in the current linear working RGB, sharing the Master knot convention. */
data class RegularPrecisionChannelCurvesEdits(
    val red: RegularPrecisionCurveEdits = RegularPrecisionCurveEdits(),
    val green: RegularPrecisionCurveEdits = RegularPrecisionCurveEdits(),
    val blue: RegularPrecisionCurveEdits = RegularPrecisionCurveEdits()
) {
    val isNeutral: Boolean get() = red.isNeutral && green.isNeutral && blue.isNeutral

    internal fun wire(): String = listOf(red, green, blue).joinToString("|") { curve ->
        if (curve.isNeutral) "-" else curve.wire()
    }

    internal companion object {
        fun read(value: String): RegularPrecisionChannelCurvesEdits? {
            if (value.length !in 5..107) return null
            val fields = value.split('|', limit = 4)
            if (fields.size != 3) return null
            val curves = fields.map { field ->
                if (field == "-") RegularPrecisionCurveEdits()
                else RegularPrecisionCurveEdits.read(field) ?: return null
            }
            return RegularPrecisionChannelCurvesEdits(curves[0], curves[1], curves[2])
                .takeIf { !it.isNeutral && it.wire() == value }
        }
    }
}

/**
 * Hue and luminance may both change with a component curve. The input and output are straight RGB.
 * Each nonneutral curve operates within its own 0..1 component. Signed values, over-white headroom,
 * and zero-alpha hidden color retain their raw samples until the existing output boundary.
 */
internal class RegularPrecisionChannelCurveRows(
    private val width: Int,
    private val height: Int,
    edits: RegularPrecisionChannelCurvesEdits,
    private val source: RegularLinearRows
) {
    init {
        require(width in 1..5600 && height in 1..5600 && width.toLong() * height <= 24_000_000L)
    }

    private val curves = listOf(edits.red, edits.green, edits.blue).map {
        if (it.isNeutral) null else CurveMath.prepare(it.points())
    }
    private val hasAlpha = source.hasAlpha
    private val channels = if (hasAlpha) 4 else 3
    private val scratch = FloatArray(width * channels)

    fun writeRow(y: Int, destination: FloatArray, checkActive: () -> Unit) {
        require(y in 0 until height && destination.size >= scratch.size)
        checkActive()
        scratch.fill(Float.NaN)
        source.read(y, scratch)
        for (x in 0 until width) {
            if (x and 63 == 0) checkActive()
            val offset = x * channels
            require(scratch[offset].isFinite() && scratch[offset + 1].isFinite() && scratch[offset + 2].isFinite()) {
                "The linear source did not supply a complete finite RGB row."
            }
            if (hasAlpha) {
                val alpha = scratch[offset + 3]
                require(alpha in 0f..1f) { "Alpha must be straight coverage from 0 to 1." }
                if (alpha == 0f) continue
            }
            for (channel in 0..2) {
                val curve = curves[channel] ?: continue
                val sample = scratch[offset + channel]
                if (sample > 0f && sample < 1f) scratch[offset + channel] = curve.evaluate(sample)
            }
        }
        checkActive()
        scratch.copyInto(destination)
    }
}
