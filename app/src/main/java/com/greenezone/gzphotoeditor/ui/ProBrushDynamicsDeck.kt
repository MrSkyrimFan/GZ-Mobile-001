package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.ProBrushSettings
import com.greenezone.gzphotoeditor.editor.ProBrushStampPlan
import com.greenezone.gzphotoeditor.editor.ProBrushTip
import com.greenezone.gzphotoeditor.editor.ProBrushTipBitmap
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

// An action captured before a busy interval must stay retired when editing resumes.
@Composable
internal fun rememberProPaintGate(editable: Boolean, target: Any): () -> Boolean {
    val mounted = remember(editable, target) { AtomicBoolean(false) }
    DisposableEffect(mounted) {
        mounted.set(editable)
        onDispose { mounted.set(false) }
    }
    return { mounted.get() }
}

@Composable
internal fun ProBrushDynamicsDeck(
    settings: ProBrushSettings,
    size: Float,
    opacity: Float,
    color: Int,
    eraser: Boolean,
    canvas: ProPixelSize,
    editable: Boolean,
    stylusTilt: Boolean,
    onStylusTilt: (Boolean) -> Unit,
    onSettings: (ProBrushSettings) -> Unit
) {
    val live = rememberProPaintGate(editable, eraser)
    fun change(next: ProBrushSettings) {
        if (live()) onSettings(next)
    }
    val defaults = ProBrushSettings()
    ProBrushTipControls(settings, size, opacity, color, eraser, canvas, editable) { tip ->
        change(settings.copy(tip = tip))
    }
    DockChip("Stylus pressure", settings.pressure, enabled = editable,
        bindAccessibilityAction = false, modifier = Modifier.heightIn(min = 48.dp)) {
        change(settings.copy(pressure = !settings.pressure))
    }
    if (settings.pressure) {
        Text("Finger input uses full pressure.", color = EditorMuted, fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 13.dp))
    }
    FilterChip(selected = stylusTilt, enabled = editable, onClick = { if (live()) onStylusTilt(!stylusTilt) },
        label = { Text("Stylus tilt") },
        modifier = Modifier.padding(horizontal = 12.dp).heightIn(min = 48.dp).testTag("pro-brush-stylus-tilt"))
    if (stylusTilt) {
        Text("A supported pen shapes the dab. Finger strokes stay round.", color = EditorMuted, fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 13.dp))
    }
    SingleAdjustment("Flow", settings.flow * 100, 5f, 100f, editable,
        onReset = { change(settings.copy(flow = defaults.flow)) },
        onChange = { change(settings.copy(flow = it / 100f)) }, onFinished = {}, valueSuffix = "%")
    SingleAdjustment("Hardness", settings.hardness * 100, 0f, 100f, editable,
        onReset = { change(settings.copy(hardness = defaults.hardness)) },
        onChange = { change(settings.copy(hardness = it / 100f)) }, onFinished = {}, valueSuffix = "%")
    SingleAdjustment("Spacing", settings.spacing * 100, 8f, 100f, editable,
        onReset = { change(settings.copy(spacing = defaults.spacing)) },
        onChange = { change(settings.copy(spacing = it / 100f)) }, onFinished = {}, valueSuffix = "%")
    SingleAdjustment("Stabilization", settings.stabilization * 100, 0f, 85f, editable,
        onReset = { change(settings.copy(stabilization = defaults.stabilization)) },
        onChange = { change(settings.copy(stabilization = it / 100f)) }, onFinished = {}, valueSuffix = "%")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProBrushTipControls(
    settings: ProBrushSettings,
    size: Float,
    opacity: Float,
    color: Int,
    eraser: Boolean,
    canvas: ProPixelSize,
    editable: Boolean,
    onTip: (ProBrushTip) -> Unit
) {
    FlowRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ProBrushTip.entries.forEach { tip ->
            FilterChip(selected = settings.tip == tip, enabled = editable, onClick = { onTip(tip) },
                label = { Text(tip.label) }, modifier = Modifier.heightIn(min = 48.dp)
                    .testTag("pro-brush-tip-" + tip.name.lowercase(Locale.ROOT)))
        }
    }
    val tint = if (eraser) -1 else color
    val preview = remember(settings.tip, settings.hardness, settings.flow, opacity, tint) {
        ProBrushTipBitmap.create(settings.tip, settings.hardness, tint,
            flowByte = (settings.flow * 255).roundToInt(), opacityByte = (opacity * 255).roundToInt()).asImageBitmap()
    }
    val diameter = ProBrushStampPlan.fullPressureDiameter(size, canvas.width, canvas.height)
    Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Image(preview, contentDescription = settings.tip.label + if (eraser) " eraser tip" else " brush tip",
            modifier = Modifier.size(48.dp).testTag("pro-brush-tip-preview"))
        Text(String.format(Locale.getDefault(), "Diameter %.1f px at full pressure", diameter), color = EditorMuted,
            fontSize = 12.sp, modifier = Modifier.testTag("pro-brush-tip-diameter"))
    }
}
