package com.greenezone.gzphotoeditor.editor

enum class ProEffectRangeChannel(val label: String) {
    BRIGHTNESS("Brightness"), RED("Red"), GREEN("Green"), BLUE("Blue")
}

/** Inclusive straight encoded-sRGB range on the input to one ordered point effect. */
data class ProEffectBrightnessRange(
    val minimum: Int, val maximum: Int, val softness: Int = 0,
    val channel: ProEffectRangeChannel = ProEffectRangeChannel.BRIGHTNESS
) {
    init {
        require(minimum in 0..254 && maximum in (minimum + 1)..255 &&
            (minimum != 0 || maximum != 255) && softness in 0..MAX_SOFTNESS)
    }

    internal fun coverage(pixel: Int): Int {
        val r = (pixel ushr 16) and 255
        val g = (pixel ushr 8) and 255
        val b = pixel and 255
        val sample = when (channel) {
            ProEffectRangeChannel.BRIGHTNESS -> (2126 * r + 7152 * g + 722 * b + 5000) / 10_000
            ProEffectRangeChannel.RED -> r
            ProEffectRangeChannel.GREEN -> g
            ProEffectRangeChannel.BLUE -> b
        }
        val distance = when {
            sample < minimum -> minimum - sample
            sample > maximum -> sample - maximum
            else -> return 255
        }
        if (softness == 0 || distance >= softness) return 0
        return ((softness - distance) * 255 + softness / 2) / softness
    }

    companion object {
        const val MAX_SOFTNESS = 64
    }
}
