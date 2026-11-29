package com.greenezone.gzphotoeditor.editor

import kotlin.math.abs

/** A reversible correction to fractional native matte coverage, with fixed hard endpoints. */
data class ProSubjectOpacity(val amount: Int) {
    init { require(amount in -100..100 && amount != 0) }

    internal fun lookup(): IntArray {
        val weight = abs(amount)
        val full = 100 * 255
        return IntArray(256) { alpha ->
            val shift = (weight * alpha * (255 - alpha) + full / 2) / full
            if (amount > 0) alpha + shift else alpha - shift
        }
    }
}
