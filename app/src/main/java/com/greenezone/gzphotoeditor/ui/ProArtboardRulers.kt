package com.greenezone.gzphotoeditor.ui

import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProRulerTicks

internal enum class ProRulerUnit(val symbol: String, val switchLabel: String) {
    PIXELS("px", "Show percentage rulers"),
    PERCENT("%", "Show pixel rulers");

    fun axisLength(pixels: Int): Int = if (this == PIXELS) pixels else 100

    fun description(size: ProPixelSize): String = if (this == PIXELS) {
        "Artboard rulers, ${size.width} by ${size.height} pixels"
    } else {
        "Artboard rulers, 0 to 100 percent on each axis"
    }

    fun alternate(): ProRulerUnit = if (this == PIXELS) PERCENT else PIXELS
}

internal object ProArtboardRulers {
    private const val RAIL_COLOR = -0xdad1c5
    private const val TICK_COLOR = -0x403429
    private const val LABEL_COLOR = -0x0b0906

    private data class Rails(
        val left: Float, val top: Float, val right: Float, val bottom: Float,
        val leftBand: Float, val topBand: Float, val padding: Float
    )

    private fun Density.labelPaint(): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = LABEL_COLOR
        textSize = 11.sp.toPx()
    }

    private fun Density.rails(frame: ProCanvasFrame, unit: ProRulerUnit, height: Int, label: Paint): Rails? {
        val left = maxOf(0f, frame.left)
        val top = maxOf(0f, frame.top)
        val right = minOf(frame.width, frame.left + frame.w)
        val bottom = minOf(frame.height, frame.top + frame.h)
        val padding = 4.dp.toPx()
        val leftBand = maxOf(38.dp.toPx(), label.measureText(unit.axisLength(height).toString()) + padding * 3)
        val topBand = maxOf(21.dp.toPx(), label.fontSpacing + padding * 2)
        if (right - left < leftBand + 8.dp.toPx() || bottom - top < topBand + 8.dp.toPx()) return null
        return Rails(left, top, right, bottom, leftBand, topBand, padding)
    }

    fun hitsUnit(point: Offset, frame: ProCanvasFrame, size: ProPixelSize, unit: ProRulerUnit, density: Density): Boolean =
        with(density) {
            val rails = rails(frame, unit, size.height, labelPaint()) ?: return@with false
            if (point.x !in rails.left..<rails.right || point.y !in rails.top..<rails.bottom) return@with false
            val x = point.x - rails.left
            val y = point.y - rails.top
            val target = 48.dp.toPx()
            // Extend the tap target along the existing rails without covering the canvas body.
            (x < maxOf(target, rails.leftBand) && y < rails.topBand) ||
                (x < rails.leftBand && y < maxOf(target, rails.topBand))
        }

    fun guideRail(
        point: Offset, frame: ProCanvasFrame, size: ProPixelSize, unit: ProRulerUnit, density: Density
    ): ProGuideAxis? = with(density) {
        val rails = rails(frame, unit, size.height, labelPaint()) ?: return@with null
        if (point.x !in rails.left..<rails.right || point.y !in rails.top..<rails.bottom) return@with null
        val x = point.x - rails.left
        val y = point.y - rails.top
        val corner = 48.dp.toPx()
        when {
            x < rails.leftBand && y >= maxOf(corner, rails.topBand) -> ProGuideAxis.VERTICAL
            y < rails.topBand && x >= maxOf(corner, rails.leftBand) -> ProGuideAxis.HORIZONTAL
            else -> null
        }
    }

    fun guidePosition(
        point: Offset, frame: ProCanvasFrame, size: ProPixelSize, unit: ProRulerUnit,
        axis: ProGuideAxis, density: Density
    ): Float? = with(density) {
        val rails = rails(frame, unit, size.height, labelPaint()) ?: return@with null
        if (point.x !in (rails.left + rails.leftBand)..<rails.right ||
            point.y !in (rails.top + rails.topBand)..<rails.bottom) return@with null
        axis.position(frame.point(point), size)
    }

    fun draw(canvas: Canvas, frame: ProCanvasFrame, native: ProPixelSize, unit: ProRulerUnit, density: Density) =
        with(density) {
            val label = labelPaint()
            val (left, top, right, bottom, leftBand, topBand, padding) = rails(frame, unit, native.height, label)
                ?: return@with
            val horizontalUnits = unit.axisLength(native.width)
            val verticalUnits = unit.axisLength(native.height)
            val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = TICK_COLOR
                strokeWidth = 1.dp.toPx()
            }
            val rail = Paint().apply { color = RAIL_COLOR }
            val across = ProRulerTicks.visible(horizontalUnits, frame.left.toDouble(), frame.w.toDouble() / horizontalUnits,
                left + leftBand, right, maxOf(58.dp.toPx(), label.measureText(horizontalUnits.toString()) + padding * 3))
            val down = ProRulerTicks.visible(verticalUnits, frame.top.toDouble(), frame.h.toDouble() / verticalUnits,
                top + topBand, bottom, maxOf(44.dp.toPx(), label.fontSpacing + padding * 3))
            val smallTick = 3.dp.toPx()
            val largeTick = 7.dp.toPx()
            val saved = canvas.save()
            try {
                canvas.clipRect(left, top, right, bottom)
                canvas.drawRect(left, top, right, top + topBand, rail)
                canvas.drawRect(left, top + topBand, left + leftBand, bottom, rail)
                label.isUnderlineText = true
                canvas.drawText(unit.symbol, left + padding, top + padding - label.ascent(), label)
                label.isUnderlineText = false
                for (item in across) {
                    val y = top + topBand
                    canvas.drawLine(item.screen, y, item.screen, y - if (item.major) largeTick else smallTick, tick)
                    if (item.major) {
                        val value = item.pixel.toString()
                        val x = item.screen + padding
                        if (x + label.measureText(value) <= right - padding) {
                            canvas.drawText(value, x, top + padding - label.ascent(), label)
                        }
                    }
                }
                for (item in down) {
                    val x = left + leftBand
                    canvas.drawLine(x, item.screen, x - if (item.major) largeTick else smallTick, item.screen, tick)
                    if (item.major) {
                        val baseline = item.screen - label.ascent() / 2
                        if (baseline + label.descent() <= bottom) {
                            canvas.drawText(item.pixel.toString(), left + padding, baseline, label)
                        }
                    }
                }
            } finally {
                canvas.restoreToCount(saved)
            }
        }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProTransformViewOptions(
    snap: Boolean,
    rulers: Boolean,
    snapEnabled: Boolean,
    rulersEnabled: Boolean,
    onToggleSnap: () -> Unit,
    onToggleRulers: () -> Unit
) {
    FlowRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = snap, enabled = snapEnabled, onClick = onToggleSnap,
            label = { Text("Snap to guides") },
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-transform-guide-snap"))
        FilterChip(selected = rulers, enabled = rulersEnabled, onClick = onToggleRulers,
            label = { Text("Rulers") },
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-transform-artboard-rulers"))
    }
    if (rulers) {
        Text("Drag from a ruler to place or move a guide.", color = EditorMuted, fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 14.dp))
    }
    if (snap) {
        Text("Snap to center, thirds, and placed guides. Photo edges also snap to the artboard.",
            color = EditorMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 14.dp))
    }
}
