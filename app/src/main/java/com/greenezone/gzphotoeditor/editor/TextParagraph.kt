package com.greenezone.gzphotoeditor.editor

enum class TextDirection(val label: String) {
    AUTO("Auto"), LTR("Left to right"), RTL("Right to left")
}

/** Opt-in paragraph layout. An absent style preserves the original caption renderer. */
data class TextParagraph(
    val direction: TextDirection = TextDirection.AUTO,
    val lineSpacing: Float = 1f
) {
    init { require(lineSpacing in 1f..MAX_LINE_SPACING) }

    internal fun wire(): String = "${direction.name},$lineSpacing"

    companion object {
        const val MAX_LINE_SPACING = 2f

        internal fun read(value: String): TextParagraph? {
            val split = value.indexOf(',')
            if (split < 0) return null
            val direction = TextDirection.entries.firstOrNull { it.name == value.substring(0, split) }
                ?: return null
            val leading = value.substring(split + 1).toFloatOrNull() ?: return null
            if (leading !in 1f..MAX_LINE_SPACING) return null
            return TextParagraph(direction, leading).takeIf { it.wire() == value }
        }
    }
}
