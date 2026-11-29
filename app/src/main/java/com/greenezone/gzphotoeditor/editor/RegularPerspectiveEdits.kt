package com.greenezone.gzphotoeditor.editor

/** Signed convergence on the original-size native Develop canvas. */
data class RegularPerspectiveEdits(val vertical: Float = 0f, val horizontal: Float = 0f) {
    init {
        require(vertical.isPerspectiveAmount() && horizontal.isPerspectiveAmount())
    }

    val isNeutral: Boolean get() = vertical == 0f && horizontal == 0f

    internal fun wire(): String = if (horizontal == 0f) vertical.toRawBits().toString()
        else "${vertical.toRawBits()},${horizontal.toRawBits()}"

    internal companion object {
        fun read(value: String): RegularPerspectiveEdits? {
            if (value.length !in 1..23) return null
            val parts = value.split(',', limit = 3)
            if (parts.size !in 1..2) return null
            val first = parts[0].toIntOrNull() ?: return null
            val second = if (parts.size == 1) 0 else parts[1].toIntOrNull() ?: return null
            val vertical = Float.fromBits(first)
            val horizontal = Float.fromBits(second)
            if (!vertical.isPerspectiveAmount() || !horizontal.isPerspectiveAmount()) return null
            return RegularPerspectiveEdits(vertical, horizontal).takeIf { !it.isNeutral && it.wire() == value }
        }
    }
}

private fun Float.isPerspectiveAmount(): Boolean = this in -1f..1f && toRawBits() != Int.MIN_VALUE
