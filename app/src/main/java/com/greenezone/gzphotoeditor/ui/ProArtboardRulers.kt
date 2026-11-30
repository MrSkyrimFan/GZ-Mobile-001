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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProRulerTicks

internal object ProArtboardRulers {
    private const val RAIL_COLOR = -0xdad1c5
    private const val TICK_COLOR = -0x403429
    private const val LABEL_COLOR = -0x0b0906

    fun draw(canvas: Canvas, frame: ProCanvasFrame, native: ProPixelSize, density: Density) = with(density) {
        val left = maxOf(0f, frame.left)
        val top = maxOf(0f, frame.top)
        val right = minOf(frame.width, frame.left + frame.w)
        val bottom = minOf(frame.height, frame.top + frame.h)
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = LABEL_COLOR
            textSize = 11.sp.toPx()
        }
        val padding = 4.dp.toPx()
        val leftBand = maxOf(38.dp.toPx(), label.measureText(native.height.toString()) + padding * 3)
        val topBand = maxOf(21.dp.toPx(), label.fontSpacing + padding * 2)
        if (right - left < leftBand + 8.dp.toPx() || bottom - top < topBand + 8.dp.toPx()) return@with

        val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TICK_COLOR
            strokeWidth = 1.dp.toPx()
        }
        val rail = Paint().apply { color = RAIL_COLOR }
        val across = ProRulerTicks.visible(native.width, frame.left.toDouble(), frame.w.toDouble() / native.width,
            left + leftBand, right, maxOf(58.dp.toPx(), label.measureText(native.width.toString()) + padding * 3))
        val down = ProRulerTicks.visible(native.height, frame.top.toDouble(), frame.h.toDouble() / native.height,
            top + topBand, bottom, maxOf(44.dp.toPx(), label.fontSpacing + padding * 3))
        val smallTick = 3.dp.toPx()
        val largeTick = 7.dp.toPx()
        val saved = canvas.save()
        try {
            canvas.clipRect(left, top, right, bottom)
            canvas.drawRect(left, top, right, top + topBand, rail)
            canvas.drawRect(left, top + topBand, left + leftBand, bottom, rail)
            canvas.drawText("px", left + padding, top + padding - label.ascent(), label)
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
    if (snap) {
        Text("Snap to center and thirds guides. Photo edges also snap to the artboard.",
            color = EditorMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 14.dp))
    }
}
