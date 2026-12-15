package com.greenezone.gzphotoeditor.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Typeface
import android.icu.text.BreakIterator
import android.icu.util.ULocale
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.text.Bidi
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

object CreativeRaster {
    const val MAX_TEXT = 32
    const val MAX_SHAPES = 64
    const val MAX_INK = 160

    fun isEmpty(creative: CreativeDocument): Boolean =
        creative.text.isEmpty() && creative.strokes.isEmpty() && creative.shapes.isEmpty() &&
            creative.stickers.isEmpty() && creative.frame == null

    /** Mutates ONLY a bitmap owned by the caller. Never call on the imported source. */
    fun drawInto(target: Bitmap, creative: CreativeDocument, cancel: (() -> Unit)? = null) =
        drawInto(target, creative, null, cancel)

    internal fun drawInto(
        target: Bitmap, creative: CreativeDocument, stickers: RegularStickerBitmaps?, cancel: (() -> Unit)?
    ) = drawIntoWithFrameBounds(target, creative, stickers, cancel, frameBounds = null)

    internal fun drawIntoWithFrameBounds(
        target: Bitmap, creative: CreativeDocument, stickers: RegularStickerBitmaps?, cancel: (() -> Unit)?,
        frameBounds: RectF?
    ) {
        if (isEmpty(creative)) return
        require(target.isMutable) { "Compositing requires a caller-owned mutable bitmap" }
        drawIntoCanvas(Canvas(target), creative, target.width, target.height, stickers, cancel, frameBounds)
    }

    /** Draws genuine vector layers into a caller-owned canvas; no temporary full-frame bitmap. */
    fun drawIntoCanvas(
        canvas: Canvas, creative: CreativeDocument, width: Int, height: Int,
        cancel: (() -> Unit)? = null
    ) = drawIntoCanvas(canvas, creative, width, height, null, cancel)

    internal fun drawIntoCanvas(
        canvas: Canvas, creative: CreativeDocument, width: Int, height: Int, stickers: RegularStickerBitmaps?,
        cancel: (() -> Unit)?
    ) = drawIntoCanvas(canvas, creative, width, height, stickers, cancel, frameBounds = null)

    private fun drawIntoCanvas(
        canvas: Canvas, creative: CreativeDocument, width: Int, height: Int, stickers: RegularStickerBitmaps?,
        cancel: (() -> Unit)?, frameBounds: RectF?
    ) {
        if (isEmpty(creative)) return
        require(creative.stickers.size <= StickerOverlay.LIMIT)
        require(stickers != null || creative.stickers.isEmpty()) { "This render cannot resolve the exact sticker artwork." }
        val shorter = min(width, height).toFloat().coerceAtLeast(1f)
        fun drawFrame() {
            creative.frame?.let {
                cancel?.invoke()
                RegularFrameRaster.draw(canvas, it, frameBounds ?: RectF(0f, 0f, width.toFloat(), height.toFloat()))
            }
        }
        val nextShape = creative.shapeInFrontOfFrame
        if (creative.hasInkOrder) {
            val shapes = creative.shapes.associateBy { requireNotNull(it.id) }
            val ink = creative.strokes.associateBy { requireNotNull(it.id) }
            for (entry in requireNotNull(creative.frameShapeOrder)) {
                cancel?.invoke()
                when (entry.kind) {
                    FrameShapeKind.SHAPE -> drawShape(canvas, shapes.getValue(entry.id), width, height, shorter)
                    FrameShapeKind.INK -> drawStroke(canvas, ink.getValue(entry.id), width, height, shorter)
                    FrameShapeKind.FRAME -> if (creative.frameIsInline) drawFrame()
                }
            }
        } else {
            // Keep legacy CLEAR and the exact v27 Shape/Frame paint sequence.
            for (item in creative.shapes.take(MAX_SHAPES)) {
                cancel?.invoke()
                if (nextShape != null && item.id == nextShape) drawFrame()
                drawShape(canvas, item, width, height, shorter)
            }
            for (item in creative.strokes.take(MAX_INK)) {
                cancel?.invoke()
                drawStroke(canvas, item, width, height, shorter)
            }
        }
        for (item in creative.text.take(MAX_TEXT)) {
            cancel?.invoke()
            drawText(canvas, item, width, height, shorter, cancel)
        }
        if (stickers != null) {
            for (layer in creative.stickers) {
                cancel?.invoke()
                val bitmap = stickers.verifyAndRead(layer) { cancel?.invoke() }
                if (layer.opacity > 0f) drawSticker(canvas, layer, bitmap, width, height)
            }
        }
        if (!creative.frameIsInline) drawFrame()
    }

    private fun drawSticker(canvas: Canvas, layer: StickerOverlay, bitmap: Bitmap, width: Int, height: Int) {
        val halfW = layer.width * width / 2f
        val halfH = layer.height * height / 2f
        val brush = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            alpha = (layer.opacity * 255f).roundToInt()
        }
        val saved = canvas.save()
        try {
            canvas.translate(layer.x * width, layer.y * height)
            canvas.rotate(layer.rotation)
            canvas.scale(if (layer.flipHorizontal) -1f else 1f, if (layer.flipVertical) -1f else 1f)
            canvas.drawBitmap(bitmap, null, RectF(-halfW, -halfH, halfW, halfH), brush)
        } finally {
            canvas.restoreToCount(saved)
        }
    }

    private fun paint(color: Int, alpha: Float): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color or -0x1000000
        this.alpha = (255f * alpha.coerceIn(0f, 1f)).roundToInt()
        isDither = true
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    internal fun drawStroke(c: Canvas, ink: InkStroke, w: Int, h: Int, short: Float) {
        if (ink.points.isEmpty()) return
        val path = Path()
        ink.points.take(2000).forEachIndexed { index, p ->
            val x = p.x.coerceIn(0f, 1f) * w
            val y = p.y.coerceIn(0f, 1f) * h
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        val brush = paint(ink.color, ink.opacity).apply {
            style = Paint.Style.STROKE
            strokeWidth = ink.thickness.coerceIn(.0015f, .16f) * short
            if (ink.erase) {
                xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
                alpha = 255
            }
        }
        if (ink.points.size == 1) {
            c.drawCircle(ink.points[0].x * w, ink.points[0].y * h,
                brush.strokeWidth / 2f, brush)
        } else c.drawPath(path, brush)
    }

    private fun drawShape(c: Canvas, shape: ShapeOverlay, w: Int, h: Int, short: Float) {
        val halfW = shape.width.coerceIn(.018f, 1f) * w / 2f
        val halfH = shape.height.coerceIn(.018f, 1f) * h / 2f
        val brush = paint(shape.color, shape.opacity).apply {
            style = if (shape.filled && shape.kind != ShapeKind.LINE &&
                shape.kind != ShapeKind.ARROW) Paint.Style.FILL else Paint.Style.STROKE
            strokeWidth = shape.thickness.coerceIn(.002f, .10f) * short
        }
        c.save()
        c.translate(shape.x.coerceIn(0f, 1f) * w, shape.y.coerceIn(0f, 1f) * h)
        c.rotate(shape.rotation.coerceIn(-180f, 180f))
        when (shape.kind) {
            ShapeKind.RECTANGLE -> c.drawRect(-halfW, -halfH, halfW, halfH, brush)
            ShapeKind.ELLIPSE -> c.drawOval(-halfW, -halfH, halfW, halfH, brush)
            ShapeKind.LINE -> c.drawLine(-halfW, 0f, halfW, 0f, brush)
            ShapeKind.ARROW -> {
                c.drawLine(-halfW, 0f, halfW, 0f, brush)
                val point = minOf(halfH, halfW * .55f)
                c.drawLine(halfW, 0f, halfW - point, -point * .6f, brush)
                c.drawLine(halfW, 0f, halfW - point, point * .6f, brush)
            }
            ShapeKind.TRIANGLE -> {
                val path = Path().apply {
                    moveTo(0f, -halfH)
                    lineTo(halfW, halfH)
                    lineTo(-halfW, halfH)
                    close()
                }
                c.drawPath(path, brush)
            }
            ShapeKind.STAR -> {
                val path = Path()
                for (index in 0..9) {
                    val angle = -PI / 2 + index * PI / 5
                    val r = if (index % 2 == 0) 1.0 else .45
                    val x = (cos(angle) * halfW * r).toFloat()
                    val y = (sin(angle) * halfH * r).toFloat()
                    if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close()
                c.drawPath(path, brush)
            }
        }
        c.restore()
    }

    private class TextSpacing(private val paint: Paint, val gap: Float, content: String) {
        // Keep contextual shaping intact for Devanagari as well as bidirectional text.
        val shapedLetterSpacing: Float? = if (gap > .0001f &&
            (Bidi.requiresBidi(content.toCharArray(), 0, content.length) ||
                content.any { it in '\u0900'..'\u097F' })
        ) gap / paint.textSize else null
        private val shapedPaint = shapedLetterSpacing?.let { spacing ->
            TextPaint(paint).apply { letterSpacing = spacing }
        }
        private val characters = BreakIterator.getCharacterInstance(ULocale.ROOT)

        fun parts(value: String): List<String> {
            characters.setText(value)
            val clusters = ArrayList<String>()
            var start = characters.first()
            var end = characters.next()
            while (end != BreakIterator.DONE) {
                clusters.add(value.substring(start, end))
                start = end
                end = characters.next()
            }
            return clusters
        }

        fun width(value: String): Float {
            shapedPaint?.let { return Layout.getDesiredWidth(value, it) }
            if (gap <= .0001f) return paint.measureText(value)
            val clusters = parts(value)
            return clusters.sumOf { paint.measureText(it).toDouble() }.toFloat() +
                (clusters.size - 1).coerceAtLeast(0) * gap
        }

        fun indent(word: String, leading: String, maxWidth: Float): String {
            val indented = leading + word
            if (width(indented) <= maxWidth) return indented
            // Keep a fitting first word whole. An oversized word still gets at least
            // its first grapheme on this line instead of an indentation-only wrap.
            val firstInk = if (width(word) <= maxWidth) word else parts(word).first()
            var low = 0
            var high = leading.length
            while (low < high) {
                val mid = (low + high + 1) / 2
                if (width(leading.take(mid) + firstInk) <= maxWidth) low = mid
                else high = mid - 1
            }
            return leading.take(low) + word
        }

        fun fitPrefix(value: String, maxWidth: Float): Int {
            val clusters = parts(value)
            var end = 0
            // Always advance by a whole grapheme, even if one glyph exceeds the box.
            for (cluster in clusters.dropLast(1)) {
                val next = end + cluster.length
                if (end > 0 && width(value.substring(0, next)) > maxWidth) break
                end = next
            }
            return end
        }
    }

    private fun lines(content: String, spacing: TextSpacing, maxWidth: Float): List<String> {
        val wrapped = ArrayList<String>()
        val cleaned = content.take(500).dropLastWhile { Character.isHighSurrogate(it) }
        for (paragraph in cleaned.split('\n')) {
            if (paragraph.isBlank()) {
                wrapped.add("")
                continue
            }
            val leading = paragraph.takeWhile { it == ' ' }
            var line = ""
            for ((index, word) in paragraph.drop(leading.length).split(' ').withIndex()) {
                val test = when {
                    index == 0 && leading.isNotEmpty() -> spacing.indent(word, leading, maxWidth)
                    line.isEmpty() -> word
                    else -> "$line $word"
                }
                if (line.isNotEmpty() && spacing.width(test) > maxWidth) {
                    wrapped.add(line)
                    line = word
                } else line = test
                while (spacing.width(line) > maxWidth) {
                    val fit = spacing.fitPrefix(line, maxWidth)
                    if (fit == 0) break
                    wrapped.add(line.substring(0, fit))
                    line = line.substring(fit)
                }
            }
            wrapped.add(line)
        }
        return wrapped
    }

    private fun drawSpaced(
        canvas: Canvas,
        value: String,
        x: Float,
        y: Float,
        paint: Paint,
        spacing: TextSpacing
    ) {
        if (spacing.gap <= .0001f || value.length <= 1) {
            canvas.drawText(value, x, y, paint)
            return
        }
        spacing.shapedLetterSpacing?.let { letterSpacing ->
            val shaped = TextPaint(paint).apply {
                textAlign = Paint.Align.LEFT
                this.letterSpacing = letterSpacing
            }
            val measure = ceil(Layout.getDesiredWidth(value, shaped)).toInt().coerceAtLeast(1) + 1
            val line = StaticLayout.Builder.obtain(value, 0, value.length, shaped, measure)
                .setIncludePad(false)
                .build()
            val left = line.getLineLeft(0)
            val lineWidth = line.getLineRight(0) - left
            val anchor = when (paint.textAlign) {
                Paint.Align.LEFT -> x
                Paint.Align.RIGHT -> x - lineWidth
                else -> x - lineWidth / 2f
            }
            val saved = canvas.save()
            try {
                canvas.translate(anchor - left, y - line.getLineBaseline(0))
                line.draw(canvas)
            } finally {
                canvas.restoreToCount(saved)
            }
            return
        }
        val width = spacing.width(value)
        var cursor = when (paint.textAlign) {
            Paint.Align.LEFT -> x
            Paint.Align.RIGHT -> x - width
            else -> x - width / 2f
        }
        val leftAligned = Paint(paint).apply { textAlign = Paint.Align.LEFT }
        for (cluster in spacing.parts(value)) {
            canvas.drawText(cluster, cursor, y, leftAligned)
            cursor += leftAligned.measureText(cluster) + spacing.gap
        }
    }

    private fun drawText(
        canvas: Canvas, layer: TextOverlay, w: Int, h: Int, short: Float, cancel: (() -> Unit)?
    ) {
        if (layer.content.isBlank()) return
        val bw = layer.width.coerceIn(.07f, 1f) * w
        val bh = layer.height.coerceIn(.04f, 1f) * h
        val size = layer.size.coerceIn(.012f, .24f) * short
        val face = if (layer.font.bundled) {
            RegularBundledTypeface.get(layer.font, layer.bold, layer.italic)
        } else Typeface.create(
            layer.font.family, when {
                layer.bold && layer.italic -> Typeface.BOLD_ITALIC
                layer.bold -> Typeface.BOLD
                layer.italic -> Typeface.ITALIC
                else -> Typeface.NORMAL
            }
        )
        val brush = paint(layer.color, layer.opacity).apply {
            typeface = face
            textSize = size
            style = Paint.Style.FILL
            textAlign = when (layer.align) {
                TextAlignment.LEFT -> Paint.Align.LEFT
                TextAlignment.CENTER -> Paint.Align.CENTER
                TextAlignment.RIGHT -> Paint.Align.RIGHT
            }
            if (layer.shadow > 0f) {
                setShadowLayer(layer.shadow.coerceIn(0f, 1f) * short * .036f,
                    short * .006f, short * .008f, 0xCC000000.toInt())
            }
        }
        layer.backdrop?.takeIf { it.opacity > 0f }?.let { backdrop ->
            val saved = canvas.save()
            try {
                canvas.translate(layer.x.coerceIn(0f, 1f) * w, layer.y.coerceIn(0f, 1f) * h)
                canvas.rotate(layer.rotation.coerceIn(-180f, 180f))
                val radius = min(bw, bh) * .10f
                canvas.drawRoundRect(-bw / 2f, -bh / 2f, bw / 2f, bh / 2f,
                    radius, radius, paint(backdrop.color, backdrop.opacity))
            } finally {
                canvas.restoreToCount(saved)
            }
        }
        layer.arc?.let { arc ->
            RegularArcTextRaster.draw(canvas, layer, arc, brush,
                layer.x.coerceIn(0f, 1f) * w, layer.y.coerceIn(0f, 1f) * h, bw, bh, short, cancel)
            return
        }
        layer.paragraph?.let { paragraph ->
            RegularParagraphRaster.draw(canvas, layer, paragraph, brush,
                layer.x.coerceIn(0f, 1f) * w, layer.y.coerceIn(0f, 1f) * h, bw, bh, short, cancel)
            return
        }
        val rowHeight = size * 1.21f
        val spacing = TextSpacing(brush, layer.letterSpacing.coerceIn(0f, .3f) * size, layer.content)
        val rows = lines(layer.content, spacing, bw * .94f)
        if (rows.isEmpty()) return
        val contentHeight = rows.size * rowHeight
        val fit = minOf(1f, bh / contentHeight.coerceAtLeast(1f))
        canvas.save()
        canvas.translate(layer.x.coerceIn(0f, 1f) * w, layer.y.coerceIn(0f, 1f) * h)
        canvas.rotate(layer.rotation.coerceIn(-180f, 180f))
        canvas.scale(fit, fit)
        val startY = -((rows.size - 1) * rowHeight) / 2f - (brush.ascent() + brush.descent()) / 2f
        val drawX = when (layer.align) {
            TextAlignment.LEFT -> -bw / 2f
            TextAlignment.CENTER -> 0f
            TextAlignment.RIGHT -> bw / 2f
        }
        val outline = layer.outline.coerceIn(0f, 1f)
        for ((i, row) in rows.withIndex()) {
            val y = startY + i * rowHeight
            if (outline > 0f) {
                val edge = Paint(brush).apply {
                    clearShadowLayer()
                    color = layer.outlineColor or -0x1000000
                    style = Paint.Style.STROKE
                    strokeJoin = Paint.Join.ROUND
                    strokeWidth = outline * short * .014f
                }
                drawSpaced(canvas, row, drawX, y, edge, spacing)
            }
            drawSpaced(canvas, row, drawX, y, brush, spacing)
        }
        canvas.restore()
    }
}
