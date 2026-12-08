package com.greenezone.gzphotoeditor.editor

enum class GifPaletteStyle(val label: String) {
    ADAPTIVE("Automatic"),
    STABLE_RGB("Stable colors"),
    GRAYSCALE("Grayscale")
}

data class GifEncodingPalette(
    val style: GifPaletteStyle = GifPaletteStyle.ADAPTIVE,
    val orderedDither: Boolean = false,
    val sharedTable: Boolean = false,
    val diffusionDither: Boolean = false
) {
    init {
        require(!(orderedDither && diffusionDither))
        require(!orderedDither || style == GifPaletteStyle.STABLE_RGB)
        require(!diffusionDither || style == GifPaletteStyle.STABLE_RGB || sharedAdaptive)
    }

    internal val sharedAdaptive get() = sharedTable && style == GifPaletteStyle.ADAPTIVE
    internal val sharedAdaptiveDiffusion get() = sharedAdaptive && diffusionDither
    internal val sharedGrayscale get() = sharedTable && style == GifPaletteStyle.GRAYSCALE

    companion object {
        val DEFAULT = GifEncodingPalette()
    }
}

internal object GifFixedColors {
    private val bayer4 = intArrayOf(
        0, 8, 2, 10, 12, 4, 14, 6,
        3, 11, 1, 9, 15, 7, 13, 5
    )

    fun populate(style: GifPaletteStyle, colors: IntArray) {
        when (style) {
            GifPaletteStyle.ADAPTIVE -> return
            GifPaletteStyle.STABLE_RGB -> for (r in 0..5) for (g in 0..5) for (b in 0..5) {
                colors[1 + r * 36 + g * 6 + b] = ((r * 51) shl 16) or ((g * 51) shl 8) or (b * 51)
            }
            GifPaletteStyle.GRAYSCALE -> for (level in 0..254) {
                val gray = (level * 255 + 127) / 254
                colors[level + 1] = (gray shl 16) or (gray shl 8) or gray
            }
        }
    }

    fun index(pixel: Int, position: Int, width: Int, options: GifEncodingPalette): Int {
        val r = (pixel ushr 16) and 255
        val g = (pixel ushr 8) and 255
        val b = pixel and 255
        return when (options.style) {
            GifPaletteStyle.GRAYSCALE -> {
                val luma = (54 * r + 183 * g + 19 * b + 128) ushr 8
                1 + (luma * 254 + 127) / 255
            }
            GifPaletteStyle.STABLE_RGB -> {
                val threshold = if (!options.orderedDither) 255 * 16 else {
                    val x = position % width
                    val y = position / width
                    (bayer4[(y and 3) * 4 + (x and 3)] * 2 + 1) * 255
                }
                1 + channel(r, threshold) * 36 + channel(g, threshold) * 6 + channel(b, threshold)
            }
            GifPaletteStyle.ADAPTIVE -> error("Adaptive colors use the frame palette")
        }
    }

    private fun channel(value: Int, threshold: Int): Int {
        val scaled = value * 5
        val floor = scaled / 255
        return if ((scaled - floor * 255) * 32 > threshold) floor + 1 else floor
    }
}
