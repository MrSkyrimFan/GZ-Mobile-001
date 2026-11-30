package com.greenezone.gzphotoeditor.editor

import java.io.File
import java.io.OutputStream
import kotlin.math.pow
import kotlin.math.roundToInt

internal const val HDR_PQ_REFERENCE_WHITE = 203
internal const val HDR_PQ_PEAK = 1_000

/** The HDR file is display-referred. The retained bracket and developed rows remain scene-linear. */
internal fun RegularHdrLinearSource.writeHdrPqPng(
    destination: OutputStream, document: EditDocument, scratchDirectory: File,
    checkActive: () -> Unit = {}
) {
    val delivery = RegularHdrPqOutput(document.grade.exposure)
    withDevelopedRows(PrecisionTiff16.ColorSpace.SRGB, document, checkActive, scratchDirectory) { rows, width, height ->
        val channels = if (rows.hasAlpha) 4 else 3
        val input = FloatArray(width * channels)
        PrecisionPng16.writeRec2020Pq(width, height, destination, rows.hasAlpha, checkActive) { y, samples ->
            rows.read(y, input)
            delivery.encodeRow(input, rows.hasAlpha, samples, checkActive)
        }
    }
}

internal class RegularHdrPqOutput(exposureEv: Float) {
    init { require(exposureEv.isFinite() && exposureEv in -2f..2f) }

    private val scale = HDR_PQ_REFERENCE_WHITE * 2.0.pow(exposureEv.toDouble())

    fun encodeRow(
        source: FloatArray, hasAlpha: Boolean, output: ShortArray, checkActive: () -> Unit
    ) {
        val channels = if (hasAlpha) 4 else 3
        require(source.size == output.size && source.size % channels == 0)
        for (x in 0 until source.size / channels) {
            if (x % 128 == 0) checkActive()
            val offset = x * channels
            val r = source[offset].toDouble()
            val g = source[offset + 1].toDouble()
            val b = source[offset + 2].toDouble()
            require(r.isFinite() && g.isFinite() && b.isFinite()) { "Nonfinite HDR output RGB." }
            // Linear sRGB/BT.709 primaries to linear BT.2020 primaries, both with D65 white.
            output[offset] = pq16((0.627403895934699 * r + 0.329283038377884 * g + 0.043313065687417 * b) * scale)
            output[offset + 1] = pq16((0.069097289358232 * r + 0.919540395075459 * g + 0.011362315566309 * b) * scale)
            output[offset + 2] = pq16((0.016391438875150 * r + 0.088013307877226 * g + 0.895595253247624 * b) * scale)
            if (hasAlpha) {
                val alpha = source[offset + 3]
                require(alpha in 0f..1f) { "HDR PNG alpha must be straight coverage from 0 to 1." }
                output[offset + 3] = (alpha.toDouble() * 65_535).roundToInt().toShort()
            }
        }
    }

    private fun pq16(luminance: Double): Short {
        val normalized = luminance.coerceIn(0.0, HDR_PQ_PEAK.toDouble()) / 10_000.0
        // Inverse reference PQ EOTF, ITU-R BT.2100. The authored limit is not the coding denominator.
        val x = normalized.pow(2610.0 / 16_384)
        val signal = ((3424.0 / 4096 + 2413.0 / 128 * x) / (1.0 + 2392.0 / 128 * x))
            .pow(2523.0 / 32)
        return (65_535 * signal).roundToInt().toShort()
    }
}
