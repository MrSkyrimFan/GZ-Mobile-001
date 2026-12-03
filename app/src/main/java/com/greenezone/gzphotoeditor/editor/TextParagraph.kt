package com.greenezone.gzphotoeditor.editor

enum class TextDirection(val label: String) {
    AUTO("Auto"), LTR("Left to right"), RTL("Right to left")
}

enum class TextVerticalAlignment(val label: String) {
    TOP("Top"), CENTER("Center"), BOTTOM("Bottom")
}

/** Opt-in paragraph layout. An absent style preserves the original caption renderer. */
data class TextParagraph(
    val direction: TextDirection = TextDirection.AUTO,
    val lineSpacing: Float = 1f,
    val justified: Boolean = false,
    val verticalAlignment: TextVerticalAlignment = TextVerticalAlignment.CENTER
) {
    init { require(lineSpacing in 1f..MAX_LINE_SPACING) }

    internal fun wire(): String = buildString {
        append(direction.name).append(',').append(lineSpacing)
        if (justified) append(JUSTIFIED_SUFFIX)
        if (verticalAlignment != TextVerticalAlignment.CENTER) append(',').append(verticalAlignment.name)
    }

    companion object {
        const val MAX_LINE_SPACING = 2f
        private const val JUSTIFIED_SUFFIX = ",INTER_WORD"

        internal fun read(
            value: String, allowJustification: Boolean = false, allowVerticalAlignment: Boolean = false
        ): TextParagraph? {
            val lastField = value.substringAfterLast(',')
            val alignment = when (lastField) {
                "TOP" -> TextVerticalAlignment.TOP
                "BOTTOM" -> TextVerticalAlignment.BOTTOM
                else -> TextVerticalAlignment.CENTER
            }
            if (alignment != TextVerticalAlignment.CENTER && !allowVerticalAlignment) return null
            val layout = if (alignment == TextVerticalAlignment.CENTER) value else value.substringBeforeLast(',')
            val justified = layout.endsWith(JUSTIFIED_SUFFIX)
            if (justified && !allowJustification) return null
            val end = if (justified) layout.length - JUSTIFIED_SUFFIX.length else layout.length
            val split = layout.indexOf(',')
            if (split < 0 || split + 1 >= end) return null
            val direction = TextDirection.entries.firstOrNull { it.name == layout.substring(0, split) } ?: return null
            val leading = layout.substring(split + 1, end).toFloatOrNull() ?: return null
            if (leading !in 1f..MAX_LINE_SPACING) return null
            return TextParagraph(direction, leading, justified, alignment).takeIf { it.wire() == value }
        }
    }
}
