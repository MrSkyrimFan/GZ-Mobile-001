package com.greenezone.gzphotoeditor.editor

/** Output-size detail enhancement on straight scene-linear samples in the target RGB primaries. */
internal class RegularDeliverySharpening private constructor(
    private val width: Int,
    private val height: Int,
    private val hasAlpha: Boolean,
    space: PrecisionTiff16.ColorSpace,
    maxEdge: Int,
    maxPixels: Long,
    private val read: (Int, FloatArray) -> Unit
) {
    constructor(
        width: Int, height: Int, hasAlpha: Boolean, space: PrecisionTiff16.ColorSpace,
        read: (Int, FloatArray) -> Unit
    ) : this(width, height, hasAlpha, space, PrecisionTiff16.MAX_EDGE, PrecisionTiff16.MAX_PIXELS.toLong(), read)

    companion object {
        fun forSdrDelivery(width: Int, height: Int, hasAlpha: Boolean, read: (Int, FloatArray) -> Unit) =
            RegularDeliverySharpening(
                width, height, hasAlpha, PrecisionTiff16.ColorSpace.SRGB, ImagePipeline.EXPORT_MAX_EDGE,
                // The ordinary decoder can round each fitted dimension to the nearest pixel.
                ImagePipeline.MAX_EXPORT_PIXELS + ImagePipeline.EXPORT_MAX_EDGE, read
            )
    }

    init {
        require(width in 1..maxEdge && height in 1..maxEdge)
        require(width.toLong() * height <= maxPixels)
    }

    private val channels = if (hasAlpha) 4 else 3
    private val rows = Array(3) { FloatArray(width * channels) }
    private val luma = Array(3) { DoubleArray(width) }
    private val loaded = IntArray(3) { -1 }
    private val red = if (space == PrecisionTiff16.ColorSpace.SRGB) .212639 else .228975
    private val green = if (space == PrecisionTiff16.ColorSpace.SRGB) .715169 else .691739
    private val blue = 1.0 - red - green

    fun writeRow(y: Int, output: FloatArray, checkActive: () -> Unit) {
        require(y in 0 until height && output.size == width * channels)
        checkActive()
        val top = load(maxOf(0, y - 1), checkActive)
        val mid = load(y, checkActive)
        val bottom = load(minOf(height - 1, y + 1), checkActive)
        val center = rows[mid]
        center.copyInto(output)
        for (x in 0 until width) {
            if (x and 511 == 0) checkActive()
            val index = x * channels
            if (hasAlpha && center[index + 3] == 0f) continue
            val left = maxOf(0, x - 1)
            val right = minOf(width - 1, x + 1)
            var spatialTotal = 0.0
            var weightedLuma = 0.0
            // Separable [1 2 1] weights, with coverage shielding transparent neighbors.
            for (dy in -1..1) {
                val slot = when (dy) {
                    -1 -> top
                    0 -> mid
                    else -> bottom
                }
                val vertical = if (dy == 0) 2.0 else 1.0
                val samples = rows[slot]
                val values = luma[slot]
                val a = if (hasAlpha) samples[left * 4 + 3].toDouble() else 1.0
                val b = if (hasAlpha) samples[index + 3].toDouble() else 1.0
                val c = if (hasAlpha) samples[right * 4 + 3].toDouble() else 1.0
                spatialTotal += (a + 2.0 * b + c) * vertical
                weightedLuma += (values[left] * a + 2.0 * values[x] * b + values[right] * c) * vertical
            }
            val delta = (luma[mid][x] - weightedLuma / spatialTotal) * .5
            // Exposure is a uniform linear scale, so the encoder can apply it after this filter.
            // The delivery encoder owns transfer, sample quantization and clipping.
            for (channel in 0..2) {
                output[index + channel] = (center[index + channel] + delta).toFloat()
            }
        }
    }

    private fun load(y: Int, checkActive: () -> Unit): Int {
        val slot = y % rows.size
        if (loaded[slot] != y) {
            val row = rows[slot]
            read(y, row)
            for (x in 0 until width) {
                if (x and 511 == 0) checkActive()
                val i = x * channels
                luma[slot][x] = row[i] * red + row[i + 1] * green + row[i + 2] * blue
            }
            loaded[slot] = y
        }
        return slot
    }
}
