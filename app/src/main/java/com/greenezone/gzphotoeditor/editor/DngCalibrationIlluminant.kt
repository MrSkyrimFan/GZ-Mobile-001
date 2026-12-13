package com.greenezone.gzphotoeditor.editor

internal enum class DngCalibrationIlluminant(val tag: Int, val x: Double, val y: Double) {
    // CIE 015:2018 Table 9.1, CIE 1931 2° chromaticities.
    STANDARD_A(17, .44758, .40745),
    D50(23, .34567, .35850),
    D55(20, .33243, .34744),
    D65(21, .31271, .32903);

    val reciprocalTemperature: Double = 1.0 / dngColorTemperature(x, y)

    companion object {
        fun fromTag(tag: Int): DngCalibrationIlluminant? = entries.firstOrNull { it.tag == tag }
    }
}

private const val MIN_TEMPERATURE = 1_000.0
private const val MAX_TEMPERATURE = 15_000.0
private const val TEMPERATURE_STEP = 250.0
private const val MAX_UV_DISTANCE = .05

/** Nearest Planckian temperature in CIE 1960 UCS, within the supported locus fit. */
internal fun dngColorTemperature(x: Double, y: Double): Double {
    require(x > 0.0 && y > 0.0 && x + y < 1.0) { "Invalid dual DNG white chromaticity." }
    val denominator = 3.0 - 2.0 * x + 12.0 * y
    val u = 4.0 * x / denominator
    val v = 6.0 * y / denominator

    // M. Krystek (1985), equations 14–15, doi:10.1002/col.5080100109.
    fun distanceSquared(temperature: Double): Double {
        val squared = temperature * temperature
        val locusU = (.860117757 + 1.54118254e-4 * temperature + 1.28641212e-7 * squared) /
            (1.0 + 8.42420235e-4 * temperature + 7.08145163e-7 * squared)
        val locusV = (.317398726 + 4.22806245e-5 * temperature + 4.20481691e-8 * squared) /
            (1.0 - 2.89741816e-5 * temperature + 1.61456053e-7 * squared)
        val du = locusU - u
        val dv = locusV - v
        return du * du + dv * dv
    }

    var best = MIN_TEMPERATURE
    var bestDistance = distanceSquared(best)
    for (i in 1..((MAX_TEMPERATURE - MIN_TEMPERATURE) / TEMPERATURE_STEP).toInt()) {
        val temperature = MIN_TEMPERATURE + i * TEMPERATURE_STEP
        val distance = distanceSquared(temperature)
        if (distance < bestDistance) {
            best = temperature
            bestDistance = distance
        }
    }

    var lower = (best - TEMPERATURE_STEP).coerceAtLeast(MIN_TEMPERATURE)
    var upper = (best + TEMPERATURE_STEP).coerceAtMost(MAX_TEMPERATURE)
    repeat(44) {
        val third = (upper - lower) / 3.0
        val left = lower + third
        val right = upper - third
        if (distanceSquared(left) < distanceSquared(right)) upper = right
        else lower = left
    }
    val temperature = (lower + upper) / 2.0
    require(temperature > MIN_TEMPERATURE + .01 && temperature < MAX_TEMPERATURE - .01 &&
        distanceSquared(temperature) <= MAX_UV_DISTANCE * MAX_UV_DISTANCE) {
        "This dual DNG white is outside the supported Planckian temperature range."
    }
    return temperature
}
