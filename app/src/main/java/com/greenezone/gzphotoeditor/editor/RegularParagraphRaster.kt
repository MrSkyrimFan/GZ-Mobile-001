package com.greenezone.gzphotoeditor.editor

import android.graphics.Canvas
import android.graphics.Paint
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint

internal object RegularParagraphRaster {
    fun draw(
        canvas: Canvas,
        layer: TextOverlay,
        paragraph: TextParagraph,
        brush: Paint,
        centerX: Float,
        centerY: Float,
        width: Float,
        height: Float,
        shorter: Float,
        cancel: (() -> Unit)?
    ) {
        cancel?.invoke()
        val content = layer.content.take(500).replace("\r\n", "\n").replace('\r', '\n')
        val lineWidth = (width * .94f).toInt().coerceAtLeast(1)
        val fill = TextPaint(brush).apply {
            textAlign = Paint.Align.LEFT
            letterSpacing = layer.letterSpacing.coerceIn(0f, .3f)
        }
        val layout = makeLayout(content, lineWidth, layer.align, paragraph, fill)
        var left = 0f
        var right = lineWidth.toFloat()
        for (line in 0 until layout.lineCount) {
            left = minOf(left, layout.getLineLeft(line))
            right = maxOf(right, layout.getLineRight(line))
        }
        val fit = minOf(1f, width / (right - left), height / layout.height.coerceAtLeast(1))
        val saved = canvas.save()
        try {
            canvas.translate(centerX, centerY)
            canvas.rotate(layer.rotation.coerceIn(-180f, 180f))
            if (paragraph.verticalAlignment != TextVerticalAlignment.CENTER) {
                val spare = (height - layout.height * fit).coerceAtLeast(0f) / 2f
                canvas.translate(0f, if (paragraph.verticalAlignment == TextVerticalAlignment.TOP) -spare else spare)
            }
            canvas.scale(fit, fit)
            canvas.translate(-(left + right) / 2f, -layout.height / 2f)
            val outline = layer.outline.coerceIn(0f, 1f)
            if (outline > 0f) {
                val edge = TextPaint(fill).apply {
                    clearShadowLayer()
                    color = layer.outlineColor or -0x1000000
                    alpha = fill.alpha
                    style = Paint.Style.STROKE
                    strokeJoin = Paint.Join.ROUND
                    strokeWidth = outline * shorter * .014f
                }
                makeLayout(content, lineWidth, layer.align, paragraph, edge).draw(canvas)
            }
            cancel?.invoke()
            layout.draw(canvas)
        } finally {
            canvas.restoreToCount(saved)
        }
    }

    private fun makeLayout(
        content: String,
        width: Int,
        alignment: TextAlignment,
        paragraph: TextParagraph,
        paint: TextPaint
    ): StaticLayout = StaticLayout.Builder.obtain(content, 0, content.length, paint, width)
        .setTextDirection(when (paragraph.direction) {
            TextDirection.AUTO -> TextDirectionHeuristics.FIRSTSTRONG_LTR
            TextDirection.LTR -> TextDirectionHeuristics.LTR
            TextDirection.RTL -> TextDirectionHeuristics.RTL
        })
        .setAlignment(when (alignment) {
            TextAlignment.LEFT -> Layout.Alignment.ALIGN_NORMAL
            TextAlignment.CENTER -> Layout.Alignment.ALIGN_CENTER
            TextAlignment.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
        })
        .setBreakStrategy(Layout.BREAK_STRATEGY_HIGH_QUALITY)
        .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
        .setUseLineSpacingFromFallbacks(true)
        .setIncludePad(true)
        .setLineSpacing(0f, paragraph.lineSpacing)
        .apply {
            if (paragraph.justified) setJustificationMode(Layout.JUSTIFICATION_MODE_INTER_WORD)
        }
        .build()
}
