package com.greenezone.gzphotoeditor.editor

/** An exact imported pinhole calibration, expressed on its original pixel grid. */
data class RegularLensProfile internal constructor(
    val sha256: String,
    val width: Int,
    val height: Int,
    val focalX: Double,
    val focalY: Double,
    val centerX: Double,
    val centerY: Double,
    val radial1: Double,
    val radial2: Double,
    val tangent1: Double,
    val tangent2: Double,
    val radial3: Double
) {
    init {
        require(sha256.length == 64 && sha256.all { it in '0'..'9' || it in 'a'..'f' })
        require(width in 2..5_600 && height in 2..5_600 && width.toLong() * height <= 24_000_000L)
        require(values().all { it.isFinite() && it.toRawBits() != Long.MIN_VALUE })
        require(!calibration(width, height).neutral) { "This profile has no optical correction." }
    }

    private fun fits(width: Int, height: Int): Boolean = this.width == width && this.height == height

    internal fun matchesSource(format: RegularPrecisionFormat, source: RegularPrecisionSource.Identity?): Boolean =
        source != null && format.supportsLensCalibration() && source.matchesFormat(format) && fits(source.width, source.height)

    internal fun calibration(width: Int, height: Int): RegularLensCalibration {
        require(fits(width, height)) { "The lens calibration does not match this source size." }
        // OpenCV positions the center of the first pixel at (0, 0). The optical
        // sampler represents that same center as (.5 / width, .5 / height).
        return RegularLensCalibration(
            focalX = focalX / width, focalY = focalY / height,
            centerX = (centerX + .5) / width, centerY = (centerY + .5) / height,
            radial1 = radial1, radial2 = radial2, radial3 = radial3,
            tangent1 = tangent1, tangent2 = tangent2
        )
    }

    private fun values(): List<Double> =
        listOf(focalX, focalY, centerX, centerY, radial1, radial2, tangent1, tangent2, radial3)

    internal fun wire(): String =
        "$sha256,$width,$height," + values().joinToString(",") { it.toRawBits().toString() }

    internal companion object {
        fun read(wire: String): RegularLensProfile? {
            if (wire.length !in 85..280) return null
            val fields = wire.split(',')
            if (fields.size != 12) return null
            val width = fields[1].toIntOrNull() ?: return null
            val height = fields[2].toIntOrNull() ?: return null
            val values = fields.drop(3).map { Double.fromBits(it.toLongOrNull() ?: return null) }
            return try {
                RegularLensProfile(fields[0], width, height, values[0], values[1], values[2], values[3],
                    values[4], values[5], values[6], values[7], values[8]).takeIf { it.wire() == wire }
            } catch (_: IllegalArgumentException) { null }
        }
    }
}

internal fun RegularPrecisionFormat.supportsLensCalibration(): Boolean = when (this) {
    RegularPrecisionFormat.PNG16, RegularPrecisionFormat.TIFF16, RegularPrecisionFormat.DNG,
    RegularPrecisionFormat.NIKON_D1H_NEF, RegularPrecisionFormat.NIKON_D2H_NEF,
    RegularPrecisionFormat.CANON_350D_CR2, RegularPrecisionFormat.CANON_400D_CR2,
    RegularPrecisionFormat.CANON_450D_CR2, RegularPrecisionFormat.CANON_40D_CR2,
    RegularPrecisionFormat.CANON_30D_CR2, RegularPrecisionFormat.CANON_1000D_CR2,
    RegularPrecisionFormat.CANON_20D_CR2, RegularPrecisionFormat.SONY_A7S_III_ARW,
    RegularPrecisionFormat.CANON_500D_CR2 -> true
    RegularPrecisionFormat.HDR_FLOAT, RegularPrecisionFormat.FOCUS_FLOAT, RegularPrecisionFormat.PANORAMA_FLOAT,
    RegularPrecisionFormat.REC2020_PQ_PNG16 -> false
}
