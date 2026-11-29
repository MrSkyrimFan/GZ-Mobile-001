package com.greenezone.gzphotoeditor.editor

import java.util.Collections
import kotlin.math.abs
import kotlin.math.pow

/** Eight source-bound corrections on the declared working linear RGB primaries. */
class RegularPrecisionColorMixerEdits(bands: List<ColorMix> = List(ColorBand.entries.size) { ColorMix() }) {
    val bands: List<ColorMix> = Collections.unmodifiableList(ArrayList(bands))

    init {
        require(this.bands.size == ColorBand.entries.size)
        require(this.bands.all { valid(it.hue) && valid(it.saturation) && valid(it.luminance) })
    }

    val isNeutral: Boolean = this.bands.all { it.hue == 0f && it.saturation == 0f && it.luminance == 0f }

    fun withBand(band: ColorBand, value: ColorMix): RegularPrecisionColorMixerEdits =
        RegularPrecisionColorMixerEdits(bands.toMutableList().also { it[band.ordinal] = value })

    internal fun wire(): String = buildString(ColorBand.entries.size * 24) {
        for (band in bands) {
            append(bits(band.hue))
            append(bits(band.saturation))
            append(bits(band.luminance))
        }
    }

    override fun equals(other: Any?): Boolean = other is RegularPrecisionColorMixerEdits && bands == other.bands

    override fun hashCode(): Int = bands.hashCode()

    internal companion object {
        val NEUTRAL = RegularPrecisionColorMixerEdits()

        private fun valid(value: Float): Boolean = value in -1f..1f && value.toRawBits() != Int.MIN_VALUE

        private fun bits(value: Float): String = value.toRawBits().toUInt().toString(16).padStart(8, '0')

        fun read(value: String): RegularPrecisionColorMixerEdits? {
            if (value.length != ColorBand.entries.size * 24 || value.any { it !in '0'..'9' && it !in 'a'..'f' }) return null
            fun sample(offset: Int): Float = Float.fromBits(value.substring(offset, offset + 8).toUInt(16).toInt())
            val bands = List(ColorBand.entries.size) { index ->
                val offset = index * 24
                ColorMix(sample(offset), sample(offset + 8), sample(offset + 16))
            }
            if (bands.any { !valid(it.hue) || !valid(it.saturation) || !valid(it.luminance) }) return null
            return RegularPrecisionColorMixerEdits(bands).takeUnless { it.isNeutral }
        }
    }
}

/** Hue is the linear RGB hexcone angle. Hue and saturation preserve CIE Y; luminance is a local EV. */
internal class RegularPrecisionColorMixerRows(
    private val width: Int,
    private val height: Int,
    private val edits: RegularPrecisionColorMixerEdits,
    working: PrecisionTiff16.ColorSpace,
    private val source: RegularLinearRows
) {
    init {
        require(width in 1..5600 && height in 1..5600 && width.toLong() * height <= 24_000_000L)
    }

    private val neutral = edits.isNeutral
    private val channels = if (source.hasAlpha) 4 else 3
    private val scratch = FloatArray(width * channels)
    private val centers = ColorBand.entries.map { it.centerHue.toDouble() }.toDoubleArray()
    private val hues = edits.bands.map { it.hue.toDouble() }.toDoubleArray()
    private val saturations = edits.bands.map { it.saturation.toDouble() }.toDoubleArray()
    private val luminances = edits.bands.map { it.luminance.toDouble() }.toDoubleArray()

    // XYZ D65 Y coefficients from the W3C CSS Color 4 linear sRGB and Display P3 matrices.
    private val greenY = if (working == PrecisionTiff16.ColorSpace.SRGB) 175762.0 / 245763 else 247089.0 / 357200
    private val blueY = if (working == PrecisionTiff16.ColorSpace.SRGB) 12673.0 / 175545 else 198249.0 / 2500400

    fun writeRow(y: Int, destination: FloatArray, checkActive: () -> Unit) {
        require(y in 0 until height && destination.size >= scratch.size)
        checkActive()
        scratch.fill(Float.NaN)
        source.read(y, scratch)
        for (x in 0 until width) {
            if (x and 63 == 0) checkActive()
            val offset = x * channels
            val red = scratch[offset].toDouble()
            val green = scratch[offset + 1].toDouble()
            val blue = scratch[offset + 2].toDouble()
            require(red.isFinite() && green.isFinite() && blue.isFinite()) {
                "The linear source did not supply a complete finite RGB row."
            }
            if (source.hasAlpha) {
                val alpha = scratch[offset + 3]
                require(alpha in 0f..1f) { "Alpha must be straight coverage from 0 to 1." }
                if (alpha == 0f) continue
            }
            if (neutral) continue
            val maximum = maxOf(red, green, blue)
            val range = maximum - minOf(red, green, blue)
            if (range == 0.0) continue
            val originalY = luminance(red, green, blue)
            if (originalY <= 0.0) continue

            val turn = when (maximum) {
                red -> (green - blue) / range
                green -> (blue - red) / range + 2.0
                else -> (red - green) / range + 4.0
            }
            val hue = if (turn < 0.0) (turn + 6.0) * 60.0 else turn * 60.0
            var low = centers.lastIndex
            for (index in 1..centers.lastIndex) {
                if (hue < centers[index]) {
                    low = index - 1
                    break
                }
            }
            val high = (low + 1) % centers.size
            val relative = (hue - centers[low]) / ((if (high == 0) 360.0 else centers[high]) - centers[low])
            val neighbor = smooth(relative)
            val hueEdit = blend(hues[low], hues[high], neighbor)
            val saturationEdit = blend(saturations[low], saturations[high], neighbor)
            val luminanceEdit = blend(luminances[low], luminances[high], neighbor)
            if (hueEdit == 0.0 && saturationEdit == 0.0 && luminanceEdit == 0.0) continue

            // Suppress near-neutral hue instability, reaching full influence at a 5% relative range.
            val relativeRange = range / maxOf(abs(red), abs(green), abs(blue))
            val influence = smooth((relativeRange / .05).coerceIn(0.0, 1.0))
            val hueShift = hueEdit * influence * 30.0
            val chromaScale = 1.0 + saturationEdit * influence
            val stop = luminanceEdit * influence
            val gain = if (stop == 0.0) 1.0 else 2.0.pow(stop)
            if (hueShift == 0.0 && chromaScale == 1.0) {
                if (gain != 1.0) {
                    scratch[offset] = finite(red * gain)
                    scratch[offset + 1] = finite(green * gain)
                    scratch[offset + 2] = finite(blue * gain)
                }
            } else if (hueShift == 0.0) {
                scratch[offset] = sample(originalY, red - originalY, chromaScale, gain)
                scratch[offset + 1] = sample(originalY, green - originalY, chromaScale, gain)
                scratch[offset + 2] = sample(originalY, blue - originalY, chromaScale, gain)
            } else {
                val sector = ((hue + hueShift + 360.0) % 360.0) / 60.0
                val peer = 1.0 - abs(sector % 2.0 - 1.0)
                val index = sector.toInt()
                val r = when (index) { 0, 5 -> 1.0; 1, 4 -> peer; else -> 0.0 }
                val g = when (index) { 1, 2 -> 1.0; 0, 3 -> peer; else -> 0.0 }
                val b = when (index) { 3, 4 -> 1.0; 2, 5 -> peer; else -> 0.0 }
                val shiftedY = luminance(r, g, b)
                val chroma = range * chromaScale
                scratch[offset] = sample(originalY, r - shiftedY, chroma, gain)
                scratch[offset + 1] = sample(originalY, g - shiftedY, chroma, gain)
                scratch[offset + 2] = sample(originalY, b - shiftedY, chroma, gain)
            }
        }
        checkActive()
        scratch.copyInto(destination)
    }

    private fun luminance(red: Double, green: Double, blue: Double): Double =
        red + (green - red) * greenY + (blue - red) * blueY

    private fun blend(low: Double, high: Double, fraction: Double): Double =
        low * (1.0 - fraction) + high * fraction

    private fun smooth(fraction: Double): Double = fraction * fraction * (3.0 - 2.0 * fraction)

    private fun sample(center: Double, offset: Double, scale: Double, gain: Double): Float =
        finite((center + offset * scale) * gain)

    private fun finite(value: Double): Float = value.toFloat().also {
            require(it.isFinite()) { "Color mixer exceeds the supported linear RGB range." }
    }
}
