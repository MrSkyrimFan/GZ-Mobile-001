package com.greenezone.gzphotoeditor.editor

/** Editable high-bit detail controls with an exact neutral path for existing projects. */
data class RegularDetailEdits(
    val luminanceNoise: Float = 0f,
    val colorNoise: Float = 0f,
    val sharpen: Float = 0f
) {
    init {
        require(listOf(luminanceNoise, colorNoise, sharpen).all {
            it in 0f..1f && it.toRawBits() != Int.MIN_VALUE
        })
    }

    val isNeutral: Boolean get() = luminanceNoise == 0f && colorNoise == 0f && sharpen == 0f

    internal fun wire(): String = listOf(luminanceNoise, colorNoise, sharpen).joinToString(",") {
        it.toRawBits().toString()
    }

    internal companion object {
        fun read(value: String): RegularDetailEdits? {
            if (value.length !in 5..32) return null
            val bits = value.split(',').map { it.toIntOrNull() ?: return null }
            if (bits.size != 3) return null
            return try {
                RegularDetailEdits(Float.fromBits(bits[0]), Float.fromBits(bits[1]), Float.fromBits(bits[2]))
                    .takeIf { !it.isNeutral && it.wire() == value }
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }
}
