package com.greenezone.gzphotoeditor.editor

internal enum class RegularProofWarningRange(val label: String, val workingLabel: String = label) {
    BOTH("Both limits"),
    ABOVE_WHITE("Above target white", "Above working white"),
    BELOW_BLACK("Below target black", "Below working black")
}

internal data class RegularOutputProof(
    val target: PrecisionTiff16.ColorSpace,
    val markClipped: Boolean = false,
    val warningRange: RegularProofWarningRange = RegularProofWarningRange.BOTH,
    val workingRange: Boolean = false
) {
    val showsWarnings: Boolean get() = workingRange || markClipped

    fun sampleSpace(
        edits: RegularProfileEdits,
        input: RegularWorkingProfile?,
        display: PrecisionTiff16.ColorSpace
    ): PrecisionTiff16.ColorSpace = when {
        !workingRange -> target
        edits.isNeutral -> display
        else -> edits.working(requireNotNull(input)).space
    }
}

/** Measures range before display conversion and clips only when simulating an output target. */
internal class RegularProofRow(
    private val proof: RegularOutputProof,
    private val exposure: Double,
    width: Int,
    private val hasAlpha: Boolean,
    private val displaySpace: PrecisionTiff16.ColorSpace = PrecisionTiff16.ColorSpace.SRGB,
    private val sampleSpace: PrecisionTiff16.ColorSpace = proof.target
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
                if (!proof.workingRange) row[index] = exposed.coerceIn(0.0, 1.0).toFloat()
            }
            val warn = when (proof.warningRange) {
                RegularProofWarningRange.BOTH -> belowBlack || aboveWhite
                RegularProofWarningRange.ABOVE_WHITE -> aboveWhite
                RegularProofWarningRange.BELOW_BLACK -> belowBlack
            }
            clipped[x] = proof.showsWarnings && warn && (!hasAlpha || row[offset + 3] > 0f)
        }
        convertLinearWorkingRgbRow(row, channels, sampleSpace, displaySpace, checkActive)
    }

    fun isMarked(x: Int): Boolean = clipped[x]

    companion object {
        private const val PRECISION_TOLERANCE = .000001
        const val WARNING_RGB = 0x00ff00cc
    }
}
