package com.greenezone.gzphotoeditor.ui

import android.graphics.Canvas
import android.graphics.Paint
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLiquifyRegion
import com.greenezone.gzphotoeditor.editor.ProMaskPoint
import com.greenezone.gzphotoeditor.editor.ProPaintedMaskProjection

internal data class ProLiquifyAreaGuide(val area: ProLiquifyRegion?, val first: ProMaskPoint?)

internal fun ProLiquifyAreaGuide.draw(canvas: Canvas, layer: ProLayer, width: Int, height: Int) {
    if (area == null && first == null) return
    val source = layer.sourceSize ?: return
    val unit = minOf(source.width, source.height) * .0045f
    val line = unit.coerceAtLeast(.6f)
    val projection = ProPaintedMaskProjection(layer, width, height)
    val saved = projection.enterSourceSpace(canvas)
    val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xfffde06f.toInt()
        style = Paint.Style.STROKE
        strokeWidth = line
    }
    try {
        area?.let { canvas.drawRect(it.left.toFloat(), it.top.toFloat(),
            it.right.toFloat(), it.bottom.toFloat(), brush) }
        first?.let { canvas.drawCircle(it.x * source.width, it.y * source.height, line * 2f, brush) }
    } finally { canvas.restoreToCount(saved) }
}
