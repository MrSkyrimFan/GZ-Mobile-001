package com.greenezone.gzphotoeditor.editor

/** Signed vertical convergence for the original-size native Develop canvas. */
data class RegularPerspectiveEdits(val vertical: Float = 0f) {
    init { require(vertical in -1f..1f && vertical.toRawBits() != Int.MIN_VALUE) }

    val isNeutral: Boolean get() = vertical == 0f

    internal fun wire(): String = vertical.toRawBits().toString()

    internal companion object {
        fun read(value: String): RegularPerspectiveEdits? {
            if (value.length !in 1..11) return null
            val bits = value.toIntOrNull() ?: return null
            val vertical = Float.fromBits(bits)
            if (vertical !in -1f..1f || vertical == 0f) return null
            return RegularPerspectiveEdits(vertical).takeIf { it.wire() == value }
        }
    }
}
