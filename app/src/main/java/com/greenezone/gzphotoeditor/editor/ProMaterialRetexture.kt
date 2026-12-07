package com.greenezone.gzphotoeditor.editor

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/** Editable coverage on the oriented layer grid displayed after Liquify deformation. */
internal data class ProMaterialRetexture(
    val period: Int = 12,
    val relief: Int = 45,
    val coverage: ProMaskCoverage = ProMaskCoverage(),
    val baseRegion: ProLiquifyRegion? = null,
    val followsWarp: Boolean = false
) {
    init {
        require(period in MIN_PERIOD..MAX_PERIOD && relief in 1..100)
        require(coverage.strokes.size <= MAX_STROKES && pointCount <= MAX_POINTS)
        require(coverage.strokes.all {
            it.points.size <= MAX_STROKE_POINTS && it.radius in ProLiquifyStroke.MIN_RADIUS..ProLiquifyStroke.MAX_RADIUS &&
                it.hardness == BRUSH_HARDNESS && it.pressureSamples == null && (it.target == 0 || it.target == 255)
        })
    }

    val hasCoverage: Boolean get() = baseRegion != null || coverage.strokes.isNotEmpty()
    val pointCount: Int get() = coverage.strokes.sumOf { it.points.size }

    fun addStroke(points: List<ProMaskPoint>, radius: Float, paints: Boolean): ProMaterialRetexture =
        copy(coverage = ProMaskCoverage(coverage.strokes + ProMaskStroke(points, radius,
            if (paints) 255 else 0, BRUSH_HARDNESS)))

    companion object {
        const val MIN_PERIOD = 4
        const val MAX_PERIOD = 48
        const val MAX_STROKES = 8
        const val MAX_STROKE_POINTS = 96
        const val MAX_POINTS = 256
        const val MAX_DOCUMENT_POINTS = 768
        const val BRUSH_HARDNESS = .62f
    }
}

/** Original procedural warp/weft relief on the exact native layer grid. */
internal class ProMaterialWeave(
    private val material: ProMaterialRetexture,
    private val native: ProPixelSize,
    private val width: Int,
    private val height: Int
) {
    private data class Lane(val strip: Int, val wave: Double)

    private val columns = Array(width) { lane((it + .5) * native.width / width) }
    private val rows = Array(height) { lane((it + .5) * native.height / height) }
    private val footprint = maxOf(native.width.toDouble() / width, native.height.toDouble() / height)
    // Taper subpixel relief in smaller previews. Keep its phase tied to the native layer grid.
    private val gain = (.35 * material.relief / 100) * (2.0 - footprint * 4 / material.period).coerceIn(0.0, 1.0)

    fun shade(argb: Int, coverage: Int, column: Int, row: Int, sourcePoint: DoubleArray? = null): Int {
        if (coverage == 0 || gain == 0.0 || argb ushr 24 == 0) return argb
        val tone = if (sourcePoint == null) {
            val x = columns[column]
            val y = rows[row]
            mix(x.strip, y.strip, x.wave, y.wave)
        } else {
            val x = sourcePoint[0] * native.width / material.period
            val y = sourcePoint[1] * native.height / material.period
            val xStrip = floor(x).toInt()
            val yStrip = floor(y).toInt()
            mix(xStrip, yStrip, wave(x, xStrip), wave(y, yStrip))
        }
        val amount = gain * tone * coverage / 255
        fun shadeChannel(shift: Int): Int {
            val channel = (argb ushr shift) and 255
            val range = if (amount >= 0) 255 - channel else channel
            return (channel + amount * range).roundToInt() shl shift
        }
        return (argb and -0x1000000) or shadeChannel(16) or shadeChannel(8) or shadeChannel(0)
    }

    private fun lane(center: Double): Lane {
        val position = center / material.period
        val strip = floor(position).toInt()
        return Lane(strip, wave(position, strip))
    }

    private fun wave(position: Double, strip: Int): Double = 1.0 - 4.0 * abs(position - strip - .5)

    private fun mix(xStrip: Int, yStrip: Int, xWave: Double, yWave: Double): Double =
        if ((xStrip + yStrip) % 2 == 0) .75 * xWave + .25 * yWave else .25 * xWave + .75 * yWave
}
