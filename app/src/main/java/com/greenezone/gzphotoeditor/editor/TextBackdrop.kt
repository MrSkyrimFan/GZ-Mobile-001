package com.greenezone.gzphotoeditor.editor

/** Backing for an authored text frame. Its coverage is independent of the glyph opacity. */
data class TextBackdrop(val color: Int = -0x1000000, val opacity: Float = .75f) {
    init {
        require((color ushr 24) == 255 && opacity in 0f..1f && opacity.toRawBits() != Int.MIN_VALUE)
    }

    internal fun wire(): String = "$color,${opacity.toRawBits()}"

    companion object {
        internal fun read(value: String): TextBackdrop? {
            if (value.length !in 3..23) return null
            val parts = value.split(',', limit = 3)
            if (parts.size != 2) return null
            val color = parts[0].toIntOrNull() ?: return null
            val bits = parts[1].toIntOrNull() ?: return null
            return try {
                TextBackdrop(color, Float.fromBits(bits)).takeIf { it.wire() == value }
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }
}
