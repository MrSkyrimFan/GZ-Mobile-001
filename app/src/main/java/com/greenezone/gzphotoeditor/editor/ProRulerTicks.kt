package com.greenezone.gzphotoeditor.editor

import kotlin.math.ceil
import kotlin.math.floor

internal data class ProRulerTick(val pixel: Int, val screen: Float, val major: Boolean)

/** Plans only the part of a native pixel axis that is visible in the current canvas viewport. */
internal object ProRulerTicks {
    fun visible(
        artboardLength: Int,
        origin: Double,
        scale: Double,
        clipStart: Float,
        clipEnd: Float,
        labelGap: Float
    ): List<ProRulerTick> {
        if (artboardLength <= 0 || !origin.isFinite() || !scale.isFinite() || scale <= 0.0 ||
            !clipStart.isFinite() || !clipEnd.isFinite() || clipEnd <= clipStart ||
            !labelGap.isFinite() || labelGap <= 0f) return emptyList()

        val start = maxOf(0.0, (clipStart - origin) / scale)
        val end = minOf(artboardLength.toDouble(), (clipEnd - origin) / scale)
        if (start >= end) return emptyList()
        // Keep work bounded even for a very large viewport or a subpixel zoom.
        val spacing = maxOf(1.0, labelGap / scale, (end - start) / 90.0)
            .coerceAtMost(Int.MAX_VALUE + 1.0)
        val major = labelStep(spacing)
        val minor = when {
            major % 5 == 0L -> major / 5
            major % 2 == 0L -> major / 2
            else -> 1L
        }
        val first = ceil(start / minor).toLong()
        val last = floor(end / minor).toLong()
        if (first > last) return emptyList()
        return List((last - first + 1).toInt()) { index ->
            val pixel = (first + index) * minor
            ProRulerTick(pixel.toInt(), (origin + pixel * scale).toFloat(), pixel % major == 0L)
        }
    }

    private fun labelStep(spacing: Double): Long {
        var decade = 1L
        while (decade * 10 < spacing) decade *= 10
        return when {
            decade >= spacing -> decade
            decade * 2 >= spacing -> decade * 2
            decade * 5 >= spacing -> decade * 5
            else -> decade * 10
        }
    }
}
