package com.greenezone.gzphotoeditor.editor

import android.graphics.Canvas
import android.graphics.Paint
import android.icu.lang.UCharacter
import android.icu.lang.UCharacter.JoiningType
import android.icu.lang.UProperty
import android.icu.lang.UScript
import android.icu.text.Bidi
import android.icu.text.BreakIterator
import android.icu.util.ULocale
import kotlin.math.abs

/** A caption laid out visually by shaped cluster, then drawn at the local arc tangents. */
internal object RegularArcTextRaster {
    internal data class Cluster(
        val start: Int, val end: Int, val contextStart: Int, val contextEnd: Int,
        val rtl: Boolean, val advance: Float
    )

    internal fun clusters(text: String, paint: Paint, checkActive: (() -> Unit)? = null): List<Cluster> {
        if (text.isEmpty()) return emptyList()
        val bidi = Bidi().apply { setPara(text, Bidi.LEVEL_DEFAULT_LTR, null) }
        val character = BreakIterator.getCharacterInstance(ULocale.ROOT).apply { setText(text) }
        val runs = ArrayList<Cluster>()
        for (visual in 0 until bidi.countRuns()) {
            checkActive?.invoke()
            val run = bidi.getVisualRun(visual)
            val rtl = (run.embeddingLevel.toInt() and 1) != 0
            val start = run.start
            val limit = run.limit
            val arabicJoins = if (rtl) arabicJoinBoundaries(text, start, limit) else null
            val shaped = ArrayList<Cluster>()
            var cursor = start
            while (cursor < limit) {
                checkActive?.invoke()
                var end = paint.getTextRunCursor(text, start, limit, rtl, cursor, Paint.CURSOR_AFTER)
                if (end <= cursor || end > limit) end = limit
                while (end < limit && (!character.isBoundary(end) || arabicJoins?.get(end - start) == true)) {
                    val next = paint.getTextRunCursor(text, start, limit, rtl, end, Paint.CURSOR_AFTER)
                    end = if (next > end && next <= limit) next else limit
                }
                val advance = paint.getRunAdvance(text, cursor, end, start, limit, rtl, end).coerceAtLeast(0f)
                // Directional marks or a format character by itself do not make an empty visible slot.
                if (advance > 0f) shaped.add(Cluster(cursor, end, start, limit, rtl, advance))
                cursor = end
            }
            if (rtl) runs.addAll(shaped.asReversed()) else runs.addAll(shaped)
        }
        return runs
    }

    /** A caret can separate letters that must be shaped and drawn on the same tangent. */
    private fun arabicJoinBoundaries(text: String, start: Int, limit: Int): BooleanArray? {
        var joinedBoundaries: BooleanArray? = null
        var spanStart = start
        var connectsToNext = false
        var connected = false
        var hasArabic = false

        fun keepSpan(end: Int) {
            if (!connected || !hasArabic) return
            val boundaries = joinedBoundaries ?: BooleanArray(limit - start).also { joinedBoundaries = it }
            boundaries.fill(true, spanStart - start + 1, end - start)
        }

        var cursor = start
        while (cursor < limit) {
            val index = cursor
            val codePoint = Character.codePointAt(text, index)
            cursor += Character.charCount(codePoint)
            val joining = UCharacter.getIntPropertyValue(codePoint, UProperty.JOINING_TYPE)
            if (joining == JoiningType.TRANSPARENT) continue

            val arabic = UScript.hasScript(codePoint, UScript.ARABIC)
            val participates = arabic || codePoint == 0x200D
            val joinsPrevious = participates && (joining == JoiningType.RIGHT_JOINING ||
                joining == JoiningType.DUAL_JOINING || joining == JoiningType.JOIN_CAUSING)
            if (connectsToNext && joinsPrevious) {
                connected = true
            } else {
                keepSpan(index)
                spanStart = index
                connected = false
                hasArabic = false
            }
            hasArabic = hasArabic || arabic
            connectsToNext = participates && (joining == JoiningType.LEFT_JOINING ||
                joining == JoiningType.DUAL_JOINING || joining == JoiningType.JOIN_CAUSING)
        }
        keepSpan(limit)
        return joinedBoundaries
    }

    fun draw(
        canvas: Canvas, layer: TextOverlay, arc: TextArc, brush: Paint,
        x: Float, y: Float, width: Float, height: Float, shorter: Float, checkActive: (() -> Unit)?
    ) {
        val content = layer.content.take(500).dropLastWhile { Character.isHighSurrogate(it) }
            .replace("\r\n", " ").map { if (it in "\r\n\u2028\u2029") ' ' else it }.joinToString("")
        if (content.isBlank()) return
        val fill = Paint(brush).apply {
            textAlign = Paint.Align.CENTER
            // The arc divides optional Latin ligatures between tangents. Required script shaping keeps context.
            fontFeatureSettings = "'liga' 0, 'clig' 0, 'dlig' 0"
        }
        val clusters = clusters(content, fill, checkActive)
        if (clusters.isEmpty()) return
        val edge = layer.outline.takeIf { it > 0f }?.let { amount ->
            Paint(fill).apply {
                clearShadowLayer()
                color = layer.outlineColor or -0x1000000
                alpha = fill.alpha
                style = Paint.Style.STROKE
                strokeJoin = Paint.Join.ROUND
                strokeWidth = amount.coerceIn(0f, 1f) * shorter * .014f
            }
        }
        val path = RegularTextArcLayout(width * .86f, arc.sweepDegrees)
        val gap = layer.letterSpacing.coerceIn(0f, .3f) * fill.textSize
        val total = clusters.sumOf { it.advance.toDouble() }.toFloat() + gap * (clusters.size - 1)
        val typeFit = minOf(1f, path.length / total)
        val adv = total * typeFit
        var cursor = when (layer.align) {
            TextAlignment.LEFT -> -path.length / 2f
            TextAlignment.CENTER -> -adv / 2f
            TextAlignment.RIGHT -> path.length / 2f - adv
        }
        val baseline = arc.baselineOffset * height * .22f
        val metrics = fill.fontMetrics
        val glyphEnvelope = metrics.bottom - metrics.top + clusters.maxOf { it.advance } + (edge?.strokeWidth ?: 0f)
        val remaining = height * .94f - 2f * abs(baseline)
        val layoutFit = minOf(1f, remaining / (abs(path.rise) + glyphEnvelope * typeFit).coerceAtLeast(1f))
        val baselineCenter = -(metrics.ascent + metrics.descent) * .5f * typeFit
        fun drawCluster(cluster: Cluster, paint: Paint) {
            canvas.drawTextRun(content, cluster.start, cluster.end, cluster.contextStart, cluster.contextEnd,
                0f, 0f, cluster.rtl, paint)
        }
        val outer = canvas.save()
        try {
            canvas.translate(x, y)
            canvas.rotate(layer.rotation.coerceIn(-180f, 180f))
            canvas.translate(0f, baseline)
            canvas.scale(layoutFit, layoutFit)
            for (cluster in clusters) {
                checkActive?.invoke()
                val advance = cluster.advance * typeFit
                val pose = path.pose(cursor + advance / 2f)
                val glyph = canvas.save()
                try {
                    canvas.translate(pose.x, pose.y + baselineCenter)
                    canvas.rotate(pose.degrees)
                    canvas.scale(typeFit, typeFit)
                    if (edge != null) drawCluster(cluster, edge)
                    drawCluster(cluster, fill)
                } finally {
                    canvas.restoreToCount(glyph)
                }
                cursor += advance + gap * typeFit
            }
        } finally {
            canvas.restoreToCount(outer)
        }
    }
}
