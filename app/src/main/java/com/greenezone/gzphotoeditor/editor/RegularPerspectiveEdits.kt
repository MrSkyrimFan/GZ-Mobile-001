package com.greenezone.gzphotoeditor.editor

/** Signed convergence and horizon rotation on the original-size native Develop canvas. */
data class RegularPerspectiveEdits(
    val vertical: Float = 0f,
    val horizontal: Float = 0f,
    val straighten: Float = 0f
) {
    init {
        require(vertical.isPerspectiveAmount() && horizontal.isPerspectiveAmount())
        require(straighten in -MAX_STRAIGHTEN_DEGREES..MAX_STRAIGHTEN_DEGREES &&
            straighten.toRawBits() != Int.MIN_VALUE)
    }

    val isNeutral: Boolean get() = vertical == 0f && horizontal == 0f && straighten == 0f

    internal fun wire(): String = when {
        straighten != 0f -> "${vertical.toRawBits()},${horizontal.toRawBits()},${straighten.toRawBits()}"
        horizontal != 0f -> "${vertical.toRawBits()},${horizontal.toRawBits()}"
        else -> vertical.toRawBits().toString()
    }

    internal companion object {
        fun read(value: String): RegularPerspectiveEdits? {
            if (value.length !in 1..35) return null
            val parts = value.split(',', limit = 4)
            if (parts.size !in 1..3) return null
            val bits = parts.map { it.toIntOrNull() ?: return null }
            val vertical = Float.fromBits(bits[0])
            val horizontal = Float.fromBits(bits.getOrElse(1) { 0 })
            val straighten = Float.fromBits(bits.getOrElse(2) { 0 })
            return try {
                RegularPerspectiveEdits(vertical, horizontal, straighten).takeIf { !it.isNeutral && it.wire() == value }
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }
}

private fun Float.isPerspectiveAmount(): Boolean = this in -1f..1f && toRawBits() != Int.MIN_VALUE
