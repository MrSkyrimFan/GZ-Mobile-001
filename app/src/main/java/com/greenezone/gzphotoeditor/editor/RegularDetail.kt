package com.greenezone.gzphotoeditor.editor

import kotlin.math.abs
import kotlin.math.sign

/**
 * A five-row, alpha-aware native detail pass in linear working RGB. Guided
 * luminance and chroma residuals retain edges and keep the source editable.
 */
internal class RegularDetail(
    private val width: Int,
    private val height: Int,
    private val hasAlpha: Boolean,
    private val edits: RegularDetailEdits,
    colorSpace: PrecisionTiff16.ColorSpace,
    sourceFormat: RegularPrecisionFormat,
    private val readSource: (Int, FloatArray) -> Unit
) {
    constructor(
        width: Int, height: Int, hasAlpha: Boolean, edits: RegularDetailEdits,
        colorSpace: PrecisionTiff16.ColorSpace, readSource: (Int, FloatArray) -> Unit
    ) : this(width, height, hasAlpha, edits, colorSpace, RegularPrecisionFormat.PNG16, readSource)

    init {
        require(width in 1..PrecisionPng16.MAX_EDGE && height in 1..PrecisionPng16.MAX_EDGE ||
            PrecisionPng16.supportsOutputDimensions(width, height, sourceFormat))
    }

    private val channels = if (hasAlpha) 4 else 3
    private val lumaRed = if (colorSpace == PrecisionTiff16.ColorSpace.SRGB) .212639 else .228975
    private val lumaGreen = if (colorSpace == PrecisionTiff16.ColorSpace.SRGB) .715169 else .691739
    private val lumaBlue = 1.0 - lumaRed - lumaGreen
    private val rows = Array(5) { FloatArray(width * channels) }
    private val lumas = Array(5) { FloatArray(width) }
    private val loaded = IntArray(5) { -1 }
    private val output = FloatArray(width * channels)

    fun writeRow(y: Int, destination: FloatArray, checkActive: () -> Unit = {}) {
        require(y in 0 until height && destination.size >= output.size)
        val top = maxOf(0, y - 2)
        val bottom = minOf(height - 1, y + 2)
        for (sampleY in top..bottom) loadRow(sampleY, checkActive)
        val center = rows[y % rows.size]
        val centerLumas = lumas[y % rows.size]
        val textureActive = edits.texture != 0f
        for (x in 0 until width) {
            if (x % 32 == 0) checkActive()
            val offset = x * channels
            if (hasAlpha && center[offset + 3] <= 0f) {
                center.copyInto(output, offset, offset, offset + channels)
                continue
            }

            val luma = centerLumas[x].toDouble()
            val redChroma = center[offset].toDouble() - luma
            val blueChroma = center[offset + 2].toDouble() - luma
            val signal = abs(luma)
            val lumaRange = .008 + .045 * edits.luminanceNoise + .05 * signal
            val chromaRange = .010 + .065 * edits.colorNoise + .06 * signal
            val lumaScale = 1.0 / lumaRange
            val chromaScale = 1.0 / chromaRange
            var lumaDelta = 0.0
            var lumaWeight = 0.0
            var redDelta = 0.0
            var blueDelta = 0.0
            var chromaWeight = 0.0
            var sharpDelta = 0.0
            var sharpWeight = 0.0
            var textureInnerDelta = 0.0
            var textureInnerWeight = 0.0
            var textureOuterDelta = 0.0
            var textureOuterWeight = 0.0
            val left = maxOf(0, x - 2)
            val right = minOf(width - 1, x + 2)
            for (sampleY in top..bottom) {
                val dy = abs(sampleY - y)
                val neighbor = rows[sampleY % rows.size]
                val neighborLumas = lumas[sampleY % rows.size]
                for (sampleX in left..right) {
                    val dx = abs(sampleX - x)
                    val at = sampleX * channels
                    val alpha = if (hasAlpha) neighbor[at + 3].toDouble() else 1.0
                    if (alpha <= 0.0) continue
                    val spatial = PIXEL_WEIGHTS[dy] * PIXEL_WEIGHTS[dx] * alpha
                    val neighborLuma = neighborLumas[sampleX].toDouble()
                    val difference = neighborLuma - luma
                    val lumaDistance = difference * lumaScale
                    val guided = spatial / (1.0 + 4.0 * lumaDistance * lumaDistance)
                    lumaWeight += guided
                    lumaDelta += guided * difference
                    if (edits.colorNoise > 0f) {
                        val dr = neighbor[at] - neighborLuma - redChroma
                        val db = neighbor[at + 2] - neighborLuma - blueChroma
                        val chromaDistance = (dr * dr + db * db) * chromaScale * chromaScale
                        val chroma = guided / (1.0 + 3.0 * chromaDistance)
                        chromaWeight += chroma
                        redDelta += chroma * dr
                        blueDelta += chroma * db
                    }
                    if (edits.sharpen > 0f && dx <= 1 && dy <= 1) {
                        sharpWeight += spatial
                        sharpDelta += spatial * difference
                    }
                    if (textureActive) {
                        textureOuterWeight += alpha
                        textureOuterDelta += alpha * difference
                        if (dx <= 1 && dy <= 1) {
                            textureInnerWeight += alpha
                            textureInnerDelta += alpha * difference
                        }
                    }
                }
            }
            val denoised = lumaDelta / lumaWeight * edits.luminanceNoise
            val detail = if (sharpWeight > 0.0) denoised - sharpDelta / sharpWeight else 0.0
            val threshold = .0015 + .006 * edits.luminanceNoise
            val lift = sign(detail) * (abs(detail) - threshold).coerceAtLeast(0.0) * .65 * edits.sharpen
            val red = if (chromaWeight > 0.0) redDelta / chromaWeight * edits.colorNoise else 0.0
            val blue = if (chromaWeight > 0.0) blueDelta / chromaWeight * edits.colorNoise else 0.0
            val green = -(red * lumaRed + blue * lumaBlue) / lumaGreen
            val textureLift = if (textureActive) {
                // The center has positive coverage and belongs to both neighborhoods.
                val band = textureInnerDelta / textureInnerWeight - textureOuterDelta / textureOuterWeight
                val midtone = (1.0 - abs(luma - .5) * 1.4).coerceIn(.25, 1.0)
                band * edits.texture * .9 * midtone
            } else 0.0
            fun withTexture(value: Double): Float =
                if (textureLift == 0.0) value.toFloat() else (value + textureLift).toFloat()
            output[offset] = withTexture(center[offset] + denoised + lift + red)
            output[offset + 1] = withTexture(center[offset + 1] + denoised + lift + green)
            output[offset + 2] = withTexture(center[offset + 2] + denoised + lift + blue)
            if (hasAlpha) output[offset + 3] = center[offset + 3]
        }
        checkActive()
        output.copyInto(destination)
    }

    private fun loadRow(y: Int, checkActive: () -> Unit) {
        val slot = y % rows.size
        if (loaded[slot] == y) return
        loaded[slot] = -1
        checkActive()
        val row = rows[slot]
        readSource(y, row)
        val luma = lumas[slot]
        for (x in 0 until width) {
            if (x % 64 == 0) checkActive()
            val index = x * channels
            luma[x] = (row[index] * lumaRed + row[index + 1] * lumaGreen + row[index + 2] * lumaBlue).toFloat()
        }
        loaded[slot] = y
    }

    private companion object {
        val PIXEL_WEIGHTS = doubleArrayOf(1.0, .72, .35)
    }
}
