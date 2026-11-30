package com.greenezone.gzphotoeditor.editor

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal object ProBackdropGradientRaster {
    private const val SAMPLES = 1024

    /** The small prefiltered ramp uses the ordinary shape's local rectangle and clockwise rotation. */
    fun draw(
        canvas: Canvas, width: Int, height: Int,
        shape: ShapeOverlay, gradient: ProBackdropGradient, checkActive: () -> Unit
    ) {
        require(width > 0 && height > 0 && shape.kind == ShapeKind.RECTANGLE && shape.filled)
        checkActive()
        val halfW = shape.width.coerceIn(.018f, 1f) * width / 2f
        val halfH = shape.height.coerceIn(.018f, 1f) * height / 2f
        withLocalRamp(gradient, 0f, 0f, halfW, halfH) { paint ->
            paint.alpha = (shape.opacity.coerceIn(0f, 1f) * 255).roundToInt()
            val saved = canvas.save()
            try {
                canvas.translate(shape.x.coerceIn(0f, 1f) * width, shape.y.coerceIn(0f, 1f) * height)
                canvas.rotate(shape.rotation.coerceIn(-180f, 180f))
                canvas.drawRect(-halfW, -halfH, halfW, halfH, paint)
            } finally { canvas.restoreToCount(saved) }
        }
    }

    /** The caller draws in its own local coordinates and owns any layer-wide opacity. */
    fun withLocalRamp(
        gradient: ProBackdropGradient,
        centerX: Float, centerY: Float,
        halfW: Float, halfH: Float,
        draw: (Paint) -> Unit
    ) {
        val radians = Math.toRadians(gradient.angleDegrees.toDouble())
        val x = cos(radians).toFloat()
        val y = sin(radians).toFloat()
        val extent = abs(x) * halfW + abs(y) * halfH
        if (!extent.isFinite() || extent <= 0f) return
        val step = 2f * extent / (SAMPLES - 1)
        val offset = -extent - step * .5f
        val matrix = Matrix().apply {
            setValues(floatArrayOf(x * step, -y, centerX + x * offset,
                y * step, x, centerY + y * offset, 0f, 0f, 1f))
        }
        val colors = IntArray(SAMPLES) { gradient.sample(it, SAMPLES - 1) }
        val ramp = Bitmap.createBitmap(colors, SAMPLES, 1, Bitmap.Config.ARGB_8888)
        try {
            val shader = BitmapShader(ramp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            shader.setLocalMatrix(matrix)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { this.shader = shader }
            draw(paint)
        } finally { ramp.recycle() }
    }
}
