package com.greenezone.gzphotoeditor.editor

import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.roundToInt

internal object ProBrushRaster {
    fun draw(canvas: Canvas, layer: ProLayer, width: Int, height: Int, cancel: (() -> Unit)?) {
        val short = minOf(width, height).toFloat()
        val styled = layer.brushDynamics.associateBy(ProBrushStrokeDynamics::index)
        for ((index, stroke) in layer.edits.creative.strokes.withIndex()) {
            cancel?.invoke()
            val dynamics = styled[index]?.dynamics
            if (dynamics == null) CreativeRaster.drawStroke(canvas, stroke, width, height, short)
            else drawStroke(canvas, stroke, dynamics, width, height, short, cancel ?: {})
        }
    }

    private fun drawStroke(
        canvas: Canvas, stroke: InkStroke, dynamics: ProBrushDynamics,
        width: Int, height: Int, short: Float, checkActive: () -> Unit
    ) {
        if (stroke.opacity <= 0f) return
        val margin = stroke.thickness * short / 2f + 2f
        val rectangle = RectF(
            (stroke.points.minOf { it.x } * width - margin).coerceAtLeast(0f),
            (stroke.points.minOf { it.y } * height - margin).coerceAtLeast(0f),
            (stroke.points.maxOf { it.x } * width + margin).coerceAtMost(width.toFloat()),
            (stroke.points.maxOf { it.y } * height + margin).coerceAtMost(height.toFloat())
        )
        val restore = Paint().apply {
            alpha = (stroke.opacity * 255f).roundToInt()
            if (stroke.erase) blendMode = BlendMode.DST_OUT
        }
        val color = stroke.color or -0x1000000
        val outer = color and 0xffffff
        val hardness = dynamics.settings.hardness
        val gradient = when {
            hardness >= 1f -> null
            hardness == 0f -> RadialGradient(0f, 0f, 1f, color, outer, Shader.TileMode.CLAMP)
            else -> RadialGradient(0f, 0f, 1f, intArrayOf(color, color, outer),
                floatArrayOf(0f, hardness, 1f), Shader.TileMode.CLAMP)
        }
        val matrix = Matrix()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            shader = gradient
        }
        val saved = canvas.saveLayer(rectangle, restore)
        try {
            ProBrushStampPlan.visit(stroke, dynamics, width, height, checkActive) { x, y, radius, flow ->
                if (gradient != null) {
                    matrix.setScale(radius, radius)
                    matrix.postTranslate(x, y)
                    gradient.setLocalMatrix(matrix)
                }
                paint.alpha = (flow * 255f).roundToInt()
                canvas.drawCircle(x, y, radius, paint)
            }
        } finally {
            canvas.restoreToCount(saved)
        }
    }
}
