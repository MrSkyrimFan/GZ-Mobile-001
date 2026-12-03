package com.greenezone.gzphotoeditor.editor

/** Optical corrections for a typed high-bit source. */
data class RegularLensEdits(
    val distortion: Float = 0f,
    val redShift: Float = 0f,
    val blueShift: Float = 0f,
    val edgeLight: Float = 0f,
    val calibrationProfile: RegularLensProfile? = null,
    val useVignetteWithCalibration: Boolean = false
) {
    init {
        require(listOf(distortion, redShift, blueShift, edgeLight).all {
            it in -1f..1f && it.toRawBits() != Int.MIN_VALUE
        })
        require(!useVignetteWithCalibration || calibrationProfile != null)
    }

    val isNeutral: Boolean
        get() = isManualNeutral && calibrationProfile == null

    internal val isManualNeutral: Boolean
        get() = distortion == 0f && redShift == 0f && blueShift == 0f && edgeLight == 0f

    internal fun calibration(width: Int, height: Int): RegularLensCalibration {
        val calibrated = calibrationProfile?.calibration(width, height) ?: return manualCalibration()
        return if (useVignetteWithCalibration && edgeLight != 0f) calibrated.withManualVignette(edgeLight) else calibrated
    }

    private fun manualCalibration() = RegularLensCalibration(
        radial1 = distortion.toDouble() * .08, redRadial = redShift.toDouble() * .012,
        blueRadial = blueShift.toDouble() * .012, shading1 = edgeLight.toDouble() * .25
    )

    internal fun wire(): String =
        listOf(distortion, redShift, blueShift, edgeLight).joinToString(",") { it.toRawBits().toString() }

    internal companion object {
        fun read(value: String): RegularLensEdits? {
            if (value.length !in 7..47) return null
            val bits = value.split(',').map { it.toIntOrNull() ?: return null }
            if (bits.size != 4) return null
            return try {
                RegularLensEdits(Float.fromBits(bits[0]), Float.fromBits(bits[1]),
                    Float.fromBits(bits[2]), Float.fromBits(bits[3])).takeIf {
                    !it.isNeutral && it.wire() == value
                }
            } catch (_: IllegalArgumentException) { null }
        }
    }
}

internal fun EditDocument.supportsPrecisionRecipe(): Boolean {
    val exposure = grade.exposure
    return exposure in -2f..2f && this == EditDocument(
        grade = Grade(exposure = exposure), precisionLens = precisionLens, precisionDetail = precisionDetail,
        precisionProfile = precisionProfile, precisionPerspective = precisionPerspective,
        precisionWhiteBalance = precisionWhiteBalance, precisionTone = precisionTone, precisionCurve = precisionCurve,
        precisionSaturation = precisionSaturation, precisionComponentCurves = precisionComponentCurves,
        precisionColorMixer = precisionColorMixer
    )
}
