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
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLocalToneKind
import com.greenezone.gzphotoeditor.editor.ProLocalToneRecord
import kotlin.math.roundToInt

@Composable
internal fun ProOpenLocalTone(enabled: Boolean, canUseLocalDetail: Boolean = false, onClick: () -> Unit) {
    ToneAction(if (canUseLocalDetail) "Local retouch" else "Dodge & burn", "open", enabled, onClick)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProLocalTonePanel(
    layer: ProLayer, tool: ProLocalToneWorkflow, enabled: Boolean, ready: Boolean,
    onBack: () -> Unit, onApply: (ProLocalToneWorkflow.Draft) -> Unit,
    onSelect: (String) -> Unit, onRevise: (String, Int?) -> Unit
) {
    val draft = tool.draft
    val selected = layer.localTone?.strokes?.firstOrNull { it.id == tool.selectedId }
    val brush = tool.brush
    val frame = tool.binding
    val canUseLocalDetail = layer.sourceSize?.let { ProLocalToneRecord.supportsNativeGrid(it) } == true
    val canEdit = enabled && tool.binding != null && !tool.drawing && !tool.working
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("pro-local-tone-panel")) {
        val title = if (canUseLocalDetail) "Local retouch" else "Dodge & burn"
        Text("$title · ${layer.name}", color = EditorWhite, fontSize = 15.sp)
        FlowRow(Modifier.fillMaxWidth()) {
            ToneAction("Back to repair", "back", !tool.working && draft == null, onBack)
            if (draft != null) {
                ToneAction("Cancel", "cancel", true) { tool.cancelDraft(draft) }
                ToneAction("Apply stroke", "apply", canEdit && ready && tool.after) { onApply(draft) }
                ToneAction(if (tool.after) "Before edits" else "Preview edits", "compare", canEdit) {
                    tool.compare(draft, !tool.after)
                }
            }
        }
        Text(tool.message ?: when {
            tool.binding == null || tool.working -> "Verifying the original photo…"
            draft != null && !tool.after -> "Showing the layer before this edit."
            draft != null && !ready -> "Rendering tonal preview…"
            draft != null -> "Tonal preview ready."
            brush.kind == ProLocalToneKind.SHARPEN -> "Tap or drag to bring out existing detail in the marked area."
            brush.kind == ProLocalToneKind.BLUR -> "Tap or drag to soften detail in the marked area."
            brush.kind == ProLocalToneKind.GRAIN -> "Tap or drag to add fine grain to the marked area."
            else -> "Tap or drag to lighten or darken midtones on the photo."
        }, color = EditorMuted, fontSize = 13.sp, modifier = Modifier.testTag("pro-local-tone-status"))
        if (draft == null) {
            FlowRow(Modifier.fillMaxWidth()) {
                for (kind in ProLocalToneKind.entries.filter { !it.usesNativeGrid || canUseLocalDetail }) {
                    FilterChip(selected = brush.kind == kind, enabled = canEdit,
                        onClick = { tool.configure(frame, brush.copy(kind = kind)) },
                        label = { Text(kind.label) }, modifier = Modifier.heightIn(min = 48.dp)
                            .testTag("pro-local-tone-mode-${kind.name.lowercase()}"))
                }
            }
            ToneSlider("Brush radius", "${(brush.radius * 100).roundToInt()}%", "radius",
                brush.radius, ProLocalToneRecord.MIN_RADIUS..ProLocalToneRecord.MAX_RADIUS, canEdit) {
                tool.configure(frame, brush.copy(radius = it))
            }
            ToneSlider("Brush strength", "${brush.strength}%", "strength",
                brush.strength.toFloat(), 1f..100f, canEdit) { tool.configure(frame, brush.copy(strength = it.roundToInt())) }
        }
        val strokes = layer.localTone?.strokes.orEmpty()
        for ((index, stroke) in strokes.withIndex()) {
            FilterChip(selected = stroke.id == selected?.id, enabled = canEdit && draft == null,
                label = { Text("${index + 1}. ${stroke.kind.label}") }, onClick = { onSelect(stroke.id) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-local-tone-stroke-${stroke.id}"))
        }
        val active = if (draft == null) selected else draft.layer.localTone?.strokes?.firstOrNull {
            it.id == selected?.id && it.id == draft.selectedId
        }
        if (active != null) {
            ToneSlider("Stroke strength", "${active.strength}%", "stroke-strength",
                active.strength.toFloat(), 1f..100f, canEdit && tool.after) { onRevise(active.id, it.roundToInt()) }
            ToneAction("Remove stroke", "remove", canEdit && tool.after) { onRevise(active.id, null) }
        }
    }
}

@Composable
private fun ToneAction(label: String, tag: String, enabled: Boolean, action: () -> Unit) {
    TextButton(onClick = action, enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp).testTag("pro-local-tone-$tag")) { Text(label) }
}

@Composable
private fun ToneSlider(
    label: String, display: String, tag: String, value: Float, range: ClosedFloatingPointRange<Float>,
    enabled: Boolean, onChange: (Float) -> Unit
) {
    Text("$label · $display", color = EditorWhite, fontSize = 13.sp)
    Slider(value, onChange, enabled = enabled, valueRange = range,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("pro-local-tone-$tag")
            .semantics { contentDescription = label })
}
