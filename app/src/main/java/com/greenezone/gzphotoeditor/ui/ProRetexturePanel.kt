package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.ProLiquifyStroke
import com.greenezone.gzphotoeditor.editor.ProMaterialRetexture
import kotlin.math.roundToInt

internal enum class ProRetextureAction { CANCEL, APPLY, COMPARE, CLEAR, FILL_AREA }
internal enum class ProRetextureSetting { SCALE, RELIEF, FOLLOW_WARP }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProRetexturePanel(
    name: String, material: ProMaterialRetexture, radius: Float, paints: Boolean,
    before: Boolean, dirty: Boolean, previewReady: Boolean, working: Boolean, editable: Boolean,
    areaAvailable: Boolean, warpAvailable: Boolean, message: String?,
    onAction: (ProRetextureAction) -> Unit,
    onBrush: (Boolean, Float) -> Unit,
    onMaterial: (ProRetextureSetting, Int) -> Unit
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("pro-retexture-panel")) {
        Text("Retexture · $name", color = EditorWhite, fontSize = 15.sp)
        FlowRow(Modifier.fillMaxWidth()) {
            RetextureButton("Cancel", "cancel", !working) { onAction(ProRetextureAction.CANCEL) }
            RetextureButton("Apply texture", "apply", editable && dirty && previewReady && !before) {
                onAction(ProRetextureAction.APPLY)
            }
            RetextureButton(if (before) "Preview edits" else "Before edits", "compare", editable && dirty) {
                onAction(ProRetextureAction.COMPARE)
            }
            RetextureButton("Clear texture area", "clear", editable && material.hasCoverage) {
                onAction(ProRetextureAction.CLEAR)
            }
            if (areaAvailable) RetextureButton("Fill Liquify area", "fill-area", editable && !before) {
                onAction(ProRetextureAction.FILL_AREA)
            }
        }
        Text(message ?: when {
            working -> "Verifying the original photo…"
            before -> "Showing the layer before these texture edits."
            dirty && !previewReady -> "Rendering texture preview…"
            dirty -> "Texture preview ready."
            else -> "Paint or erase woven relief on the photo. The preview updates when you lift."
        }, color = EditorMuted, fontSize = 13.sp, modifier = Modifier.testTag("pro-retexture-status"))
        FlowRow(Modifier.fillMaxWidth()) {
            FilterChip(selected = paints, onClick = { onBrush(true, radius) }, enabled = editable && !before,
                label = { Text("Paint texture") }, modifier = Modifier.heightIn(min = 48.dp)
                    .testTag("pro-retexture-paint"))
            FilterChip(selected = !paints, onClick = { onBrush(false, radius) }, enabled = editable && !before,
                label = { Text("Erase texture") }, modifier = Modifier.heightIn(min = 48.dp)
                    .testTag("pro-retexture-erase"))
        }
        if (warpAvailable || material.followsWarp) {
            FilterChip(selected = material.followsWarp, enabled = editable && !before,
                onClick = { onMaterial(ProRetextureSetting.FOLLOW_WARP, if (material.followsWarp) 0 else 1) },
                label = { Text("Follow Liquify") }, modifier = Modifier.heightIn(min = 48.dp)
                    .testTag("pro-retexture-follow-liquify"))
        }
        RetextureSlider("Brush radius", (radius * 100).roundToInt().toString() + "%", "radius", radius,
            ProLiquifyStroke.MIN_RADIUS..ProLiquifyStroke.MAX_RADIUS, editable && !before) { onBrush(paints, it) }
        RetextureSlider("Woven scale", "${material.period} px", "scale", material.period.toFloat(),
            ProMaterialRetexture.MIN_PERIOD.toFloat()..ProMaterialRetexture.MAX_PERIOD.toFloat(), editable && !before) {
            onMaterial(ProRetextureSetting.SCALE, it.roundToInt())
        }
        RetextureSlider("Relief", "${material.relief}%", "relief", material.relief.toFloat(), 1f..100f,
            editable && !before) { onMaterial(ProRetextureSetting.RELIEF, it.roundToInt()) }
    }
}

@Composable
private fun RetextureButton(label: String, tag: String, enabled: Boolean, action: () -> Unit) {
    TextButton(onClick = action, enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp).testTag("pro-retexture-$tag")) { Text(label) }
}

@Composable
private fun RetextureSlider(
    label: String, display: String, tag: String, value: Float,
    range: ClosedFloatingPointRange<Float>, editable: Boolean, onChange: (Float) -> Unit
) {
    Text("$label · $display", color = EditorWhite, fontSize = 13.sp)
    Slider(value, onChange, enabled = editable, valueRange = range,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("pro-retexture-$tag")
            .semantics { contentDescription = label })
}
