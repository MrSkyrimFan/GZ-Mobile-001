package com.greenezone.gzphotoeditor.editor

enum class TextDirection(val label: String) {
    AUTO("Auto"), LTR("Left to right"), RTL("Right to left")
}

/** Opt-in paragraph layout. An absent style preserves the original caption renderer. */
data class TextParagraph(
    val direction: TextDirection = TextDirection.AUTO,
    val lineSpacing: Float = 1f,
    val justified: Boolean = false
) {
    init { require(lineSpacing in 1f..MAX_LINE_SPACING) }

    internal fun wire(): String {
        val suffix = if (justified) JUSTIFIED_SUFFIX else ""
        return "${direction.name},$lineSpacing$suffix"
    }

    companion object {
        const val MAX_LINE_SPACING = 2f
        private const val JUSTIFIED_SUFFIX = ",INTER_WORD"

        internal fun read(value: String, allowJustification: Boolean = false): TextParagraph? {
            val justified = value.endsWith(JUSTIFIED_SUFFIX)
            if (justified && !allowJustification) return null
            val end = if (justified) value.length - JUSTIFIED_SUFFIX.length else value.length
            val split = value.indexOf(',')
            if (split < 0 || split + 1 >= end) return null
            val direction = TextDirection.entries.firstOrNull { it.name == value.substring(0, split) }
                ?: return null
            val leading = value.substring(split + 1, end).toFloatOrNull() ?: return null
            if (leading !in 1f..MAX_LINE_SPACING) return null
            return TextParagraph(direction, leading, justified).takeIf { it.wire() == value }
        }
    }
}
