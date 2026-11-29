package com.greenezone.gzphotoeditor.editor

import kotlin.math.hypot
import kotlin.math.roundToInt

enum class ProBrushTip(val label: String) {
    SMOOTH("Smooth"), GRAIN("Grain")
}

/** Original procedural coverage. Coordinates are local to the normalized tip, not the viewport. */
internal object ProBrushTipCoverage {
    const val SIDE = 96

    fun alpha(tip: ProBrushTip, x: Int, y: Int, hardness: Float): Int {
        require(x in 0 until SIDE && y in 0 until SIDE && hardness in 0f..1f)
        val px = (x + .5) * 2.0 / SIDE - 1.0
        val py = (y + .5) * 2.0 / SIDE - 1.0
        val distance = hypot(px, py)
        val edge = ((1.0 - distance) * SIDE / 2.0 + .5).coerceIn(0.0, 1.0)
        if (edge == 0.0) return 0
        val softness = if (hardness == 1f) 1.0
            else ((1.0 - distance) / (1.0 - hardness)).coerceIn(0.0, 1.0)
        val density = when (tip) {
            ProBrushTip.SMOOTH -> 255
            ProBrushTip.GRAIN -> {
                val clustered = noise(x / 7, y / 7, 0x1937418)
                val fine = noise(x / 2, y / 2, 0x6d5e102)
                val mixed = (3 * fine + clustered) / 4
                ((mixed - 16) * 255 / 207).coerceIn(0, 255)
            }
        }
        return (density * softness * edge).roundToInt()
    }

    private fun noise(x: Int, y: Int, seed: Int): Int {
        var bits = seed xor (x * 0x1f35a7bd) xor (y * 0x2d09c5f1)
        bits = (bits xor (bits ushr 16)) * 0x45d9f3b
        bits = (bits xor (bits ushr 16)) * 0x45d9f3b
        return (bits xor (bits ushr 16)) and 255
    }
}
