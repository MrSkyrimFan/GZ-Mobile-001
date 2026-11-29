package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.ProBrushSettings

@Composable
internal fun ProBrushDynamicsDeck(settings: ProBrushSettings, onSettings: (ProBrushSettings) -> Unit) {
    val defaults = ProBrushSettings()
    DockChip("Stylus pressure", settings.pressure) { onSettings(settings.copy(pressure = !settings.pressure)) }
    if (settings.pressure) {
        Text("Finger input uses full pressure.", color = EditorMuted, fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 13.dp))
    }
    SingleAdjustment("Flow", settings.flow * 100, 5f, 100f, true,
        onReset = { onSettings(settings.copy(flow = defaults.flow)) },
        onChange = { onSettings(settings.copy(flow = it / 100f)) }, onFinished = {}, valueSuffix = "%")
    SingleAdjustment("Hardness", settings.hardness * 100, 0f, 100f, true,
        onReset = { onSettings(settings.copy(hardness = defaults.hardness)) },
        onChange = { onSettings(settings.copy(hardness = it / 100f)) }, onFinished = {}, valueSuffix = "%")
    SingleAdjustment("Spacing", settings.spacing * 100, 8f, 100f, true,
        onReset = { onSettings(settings.copy(spacing = defaults.spacing)) },
        onChange = { onSettings(settings.copy(spacing = it / 100f)) }, onFinished = {}, valueSuffix = "%")
    SingleAdjustment("Stabilization", settings.stabilization * 100, 0f, 85f, true,
        onReset = { onSettings(settings.copy(stabilization = defaults.stabilization)) },
        onChange = { onSettings(settings.copy(stabilization = it / 100f)) }, onFinished = {}, valueSuffix = "%")
}
