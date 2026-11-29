package com.greenezone.gzphotoeditor.editor

internal enum class RegularProofWarningRange(val label: String) {
    BOTH("Both limits"),
    ABOVE_WHITE("Above target white"),
    BELOW_BLACK("Below target black")
}

internal data class RegularOutputProof(
    val target: PrecisionTiff16.ColorSpace,
    val markClipped: Boolean = false,
    val warningRange: RegularProofWarningRange = RegularProofWarningRange.BOTH
)

/** Simulates target SDR clipping before conversion to the active display space. */
internal class RegularProofRow(
    private val proof: RegularOutputProof,
    private val exposure: Double,
    width: Int,
    private val hasAlpha: Boolean,
    private val displaySpace: PrecisionTiff16.ColorSpace = PrecisionTiff16.ColorSpace.SRGB
) {
    private val channels = if (hasAlpha) 4 else 3
    private val clipped = BooleanArray(width)

    fun prepare(row: FloatArray, checkActive: () -> Unit) {
        require(row.size == clipped.size * channels)
        for (x in clipped.indices) {
            if (x % 64 == 0) checkActive()
            val offset = x * channels
            var belowBlack = false
            var aboveWhite = false
            for (channel in 0..2) {
                val index = offset + channel
                val exposed = row[index] * exposure
                if (exposed < -PRECISION_TOLERANCE) belowBlack = true
                if (exposed > 1.0 + PRECISION_TOLERANCE) aboveWhite = true
                row[index] = exposed.coerceIn(0.0, 1.0).toFloat()
            }
            val warn = when (proof.warningRange) {
                RegularProofWarningRange.BOTH -> belowBlack || aboveWhite
                RegularProofWarningRange.ABOVE_WHITE -> aboveWhite
                RegularProofWarningRange.BELOW_BLACK -> belowBlack
            }
            clipped[x] = proof.markClipped && warn && (!hasAlpha || row[offset + 3] > 0f)
        }
        convertLinearWorkingRgbRow(row, channels, proof.target, displaySpace, checkActive)
    }

    fun isMarked(x: Int): Boolean = clipped[x]

    companion object {
        private const val PRECISION_TOLERANCE = .000001
        const val WARNING_RGB = 0x00ff00cc
    }
}
