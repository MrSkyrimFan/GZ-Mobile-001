package com.greenezone.gzphotoeditor.editor

import kotlin.math.abs

/**
 * Estimates a single cast from dispersed, nearly neutral linear midtones.
 * Transparent pixels, strongly colored content and competing illuminants supply no automatic advice.
 */
internal object RegularPrecisionAutoWhiteBalance {
    private const val GRID_EDGE = 64
    private const val MIN_CANDIDATES = 12
    private const val MAX_RATIO_VARIANCE = .010

    fun estimateFromLinearSrgb(
        width: Int, height: Int, source: RegularLinearRows, checkActive: () -> Unit = {}
    ): RegularWhiteBalanceEdits? {
        require(width in 1..5600 && height in 1..5600 && width.toLong() * height <= 24_000_000)
        val stepX = minOf(GRID_EDGE, width)
        val stepY = minOf(GRID_EDGE, height)
        val channels = if (source.hasAlpha) 4 else 3
        val row = FloatArray(width * channels)
        val sampleZones = BooleanArray(4)
        var visible = 0
        var candidates = 0
        var darkest = Float.POSITIVE_INFINITY
        var brightest = 0f
        var redSum = 0.0
        var blueSum = 0.0
        var redSquared = 0.0
        var blueSquared = 0.0
        for (j in 0 until stepY) {
            checkActive()
            val y = (2 * j + 1) * height / (2 * stepY)
            row.fill(Float.NaN)
            source.read(y, row)
            for (i in 0 until stepX) {
                val x = (2 * i + 1) * width / (2 * stepX)
                val at = x * channels
                if (source.hasAlpha && row[at + 3] !in .95f..1f) continue
                val r = row[at]
                val g = row[at + 1]
                val b = row[at + 2]
                val low = minOf(r, g, b)
                val high = maxOf(r, g, b)
                if (!low.isFinite() || low < .04f || high > .86f) continue
                visible++
                if (low < .68f * high) continue
                val red = r.toDouble() / g
                val blue = b.toDouble() / g
                candidates++
                val zone = (if (j < stepY / 2) 0 else 2) + (if (i < stepX / 2) 0 else 1)
                sampleZones[zone] = true
                darkest = minOf(darkest, g)
                brightest = maxOf(brightest, g)
                redSum += red
                blueSum += blue
                redSquared += red * red
                blueSquared += blue * blue
            }
        }
        checkActive()
        if (candidates < MIN_CANDIDATES || sampleZones.count { it } < 3 ||
            5 * candidates < visible || brightest < darkest * 1.45f) return null
        val red = redSum / candidates
        val blue = blueSum / candidates
        if (redSquared / candidates - red * red > MAX_RATIO_VARIANCE ||
            blueSquared / candidates - blue * blue > MAX_RATIO_VARIANCE) return null
        if (abs(red - 1.0) < .001 && abs(blue - 1.0) < .001) return RegularWhiteBalanceEdits()

        val correction = DngColorTransform.correctionWhiteFromLinearSrgb(red, blue) ?: return null
        val dx = correction.x - .3127
        val dy = correction.y - .3290
        // Invert the two existing native Warmth and Tint axes, keeping their wire and limits.
        val determinant = .026 * (-.018) - .008 * .016
        val warmth = (dx * (-.018) - .008 * dy) / determinant
        val tint = (.026 * dy - .016 * dx) / determinant
        if (warmth !in -1.0..1.0 || tint !in -1.0..1.0) return null
        fun amount(value: Double) = value.toFloat().let { if (it == 0f) 0f else it }
        return RegularWhiteBalanceEdits(amount(warmth), amount(tint))
    }
}
