package com.greenezone.gzphotoeditor.editor

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.roundToInt

internal object RegularFrameRaster {
    fun draw(canvas: Canvas, frame: RegularFrame, photo: RectF) {
        val pixelAlpha = (Color.alpha(frame.color) * frame.opacity).roundToInt()
        val shorter = minOf(photo.width(), photo.height())
        if (pixelAlpha == 0 || shorter <= 0f) return

        val insetPx = frame.inset * shorter
        val widthPx = frame.width * shorter
        val radius = frame.cornerRadius * shorter
        val outer = RectF(photo).apply { inset(insetPx, insetPx) }
        val inner = RectF(outer).apply { inset(widthPx, widthPx) }
        val innerRadius = (radius - widthPx).coerceAtLeast(0f)
        val band = Path().apply {
            fillType = Path.FillType.EVEN_ODD
            addRoundRect(outer, radius, radius, Path.Direction.CW)
            addRoundRect(inner, innerRadius, innerRadius, Path.Direction.CW)
        }
        canvas.drawPath(band, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = frame.color
            alpha = pixelAlpha
        })
    }
}
