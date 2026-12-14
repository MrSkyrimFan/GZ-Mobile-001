package com.greenezone.gzphotoeditor.editor

import java.util.UUID

enum class RegularFrameControl(val label: String) {
    WIDTH("Width"), INSET("Inset"), CORNERS("Corners"), OPACITY("Opacity"), COLOR("Color")
}

/** Width, inset and radius are fractions of the shorter visible photo edge. */
data class RegularFrame(
    val color: Int = -1,
    val opacity: Float = 1f,
    val width: Float = .03f,
    val inset: Float = 0f,
    val cornerRadius: Float = 0f,
    val id: UUID? = null
) {
    init {
        require(opacity in 0f..1f && width in MIN_WIDTH..MAX_WIDTH &&
            inset in 0f..MAX_INSET && cornerRadius in 0f..MAX_CORNER_RADIUS)
    }

    internal fun wire(): String = "$color,$opacity,$width,$inset,$cornerRadius"

    companion object {
        const val MIN_WIDTH = .002f
        const val MAX_WIDTH = .16f
        const val MAX_INSET = .2f
        const val MAX_CORNER_RADIUS = .25f

        internal fun read(value: String): RegularFrame? {
            val parts = value.split(',', limit = 6)
            if (parts.size != 5) return null
            val color = parts[0].toIntOrNull() ?: return null
            val opacity = parts[1].toFloatOrNull() ?: return null
            val width = parts[2].toFloatOrNull() ?: return null
            val inset = parts[3].toFloatOrNull() ?: return null
            val cornerRadius = parts[4].toFloatOrNull() ?: return null
            if (opacity !in 0f..1f || width !in MIN_WIDTH..MAX_WIDTH ||
                inset !in 0f..MAX_INSET || cornerRadius !in 0f..MAX_CORNER_RADIUS) return null
            return RegularFrame(color, opacity, width, inset, cornerRadius).takeIf { it.wire() == value }
        }
    }
}
