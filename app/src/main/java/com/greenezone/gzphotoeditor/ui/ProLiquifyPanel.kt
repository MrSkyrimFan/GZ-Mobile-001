package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.ProLiquifyMode
import com.greenezone.gzphotoeditor.editor.ProLiquifyStroke
import kotlin.math.roundToInt

internal data class ProLiquifyBrush(
    val radius: Float = .14f,
    val strength: Int = 100,
    val mode: ProLiquifyMode = ProLiquifyMode.PUSH
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProLiquifyPanel(
    layerName: String,
    brush: ProLiquifyBrush,
    strokes: Int,
    enabled: Boolean,
    preparing: Boolean,
    applying: Boolean,
    message: String?,
    hasProtection: Boolean,
    showingProtection: Boolean,
    onBrush: (ProLiquifyBrush) -> Unit,
    onShowProtection: (Boolean) -> Unit,
    onClear: () -> Unit,
    onRetexture: () -> Unit,
    onClose: () -> Unit,
    onEditStrokes: (() -> Unit)? = null,
    hasArea: Boolean = false,
    choosingArea: Boolean = false,
    firstCorner: Boolean = false,
    onChooseArea: () -> Unit = {},
    onCancelArea: () -> Unit = {},
    onClearArea: () -> Unit = {}
) {
    val mode = brush.mode
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("pro-liquify-panel")) {
        Text("Liquify · $layerName", color = EditorWhite, fontSize = 15.sp)
        FlowRow(Modifier.fillMaxWidth()) {
            TextButton(enabled = !applying, onClick = onClose, modifier = Modifier.heightIn(min = 48.dp)
                .testTag("pro-liquify-close")) { Text("Subject & Background") }
            TextButton(enabled = enabled && !choosingArea, onClick = onRetexture, modifier = Modifier.heightIn(min = 48.dp)
                .testTag("pro-retexture-open")) { Text("Retexture") }
            TextButton(enabled = enabled && !choosingArea && strokes > 0, onClick = onClear, modifier = Modifier.heightIn(min = 48.dp)
                .testTag("pro-liquify-clear")) { Text("Clear Liquify strokes") }
        }
        FlowRow(Modifier.fillMaxWidth()) {
            for (tool in ProLiquifyMode.entries) {
                TextButton(enabled = enabled && !choosingArea, onClick = { onBrush(brush.copy(mode = tool)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                        .semantics { selected = tool == mode }
                        .testTag("pro-liquify-mode-${tool.name.lowercase()}")) {
                    Text(tool.label, color = if (tool == mode && enabled) EditorMint else EditorWhite)
                }
            }
        }
        if (hasProtection) {
            TextButton(enabled = enabled && !choosingArea, onClick = { onShowProtection(!showingProtection) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-liquify-protection-overlay")) {
                Text(if (showingProtection) "Hide freeze mask" else "Show freeze mask")
            }
        }
        LiquifyAreaControls(enabled, hasArea, choosingArea, firstCorner, onChooseArea, onCancelArea, onClearArea)
        if (choosingArea) {
            message?.let { Text(it, color = EditorMuted, fontSize = 13.sp) }
            return@Column
        }
        if (hasArea && mode.paintsProtection) {
            Text("Freeze and Thaw still paint across the photo.", color = EditorMuted, fontSize = 13.sp)
        }
        Text(message ?: when {
            preparing -> "Verifying the original photo…"
            applying && mode == ProLiquifyMode.PUSH -> "Applying the push stroke…"
            applying -> "Applying ${mode.label.lowercase()}…"
            mode == ProLiquifyMode.PUSH -> "Drag on the photo to push pixels. Each completed drag adds an Undo step."
            mode == ProLiquifyMode.PULL -> "Drag to pull nearby pixels opposite your movement. Each completed stroke can be undone."
            mode == ProLiquifyMode.EXPAND -> "Tap or drag to expand a local area."
            mode == ProLiquifyMode.SHRINK -> "Tap or drag to shrink a local area."
            mode == ProLiquifyMode.FREEZE -> "Paint the area to protect from later Liquify strokes."
            else -> "Paint across a frozen area to allow it to move again."
        }, color = EditorMuted, fontSize = 13.sp, modifier = Modifier.testTag("pro-liquify-status"))
        if (strokes > 0) {
            Text(if (strokes == 1) "1 Liquify stroke" else "$strokes Liquify strokes", color = EditorMuted,
                fontSize = 13.sp, modifier = Modifier.testTag("pro-liquify-stroke-count"))
        }
        Text("${mode.label} radius · ${(brush.radius * 100).roundToInt()}%", color = EditorWhite, fontSize = 13.sp)
        Slider(brush.radius, { onBrush(brush.copy(radius = it)) }, enabled = enabled,
            valueRange = ProLiquifyStroke.MIN_RADIUS..ProLiquifyStroke.MAX_RADIUS,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("pro-liquify-radius")
                .semantics { contentDescription = "Liquify ${mode.label.lowercase()} radius" })
        if (!mode.paintsProtection) {
            Text("${mode.label} strength · ${brush.strength}%", color = EditorWhite, fontSize = 13.sp)
            Slider(brush.strength.toFloat(), { onBrush(brush.copy(strength = it.roundToInt())) }, enabled = enabled,
                valueRange = 1f..100f, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .testTag("pro-liquify-strength").semantics { contentDescription = "Liquify ${mode.label.lowercase()} strength" })
        }
        if (onEditStrokes != null && strokes > 0) {
            TextButton(enabled = enabled, onClick = onEditStrokes,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-liquify-edit-strokes")) {
                Text("Edit strokes…")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LiquifyAreaControls(
    enabled: Boolean, active: Boolean, choosing: Boolean, hasCorner: Boolean,
    onChoose: () -> Unit, onCancel: () -> Unit, onClear: () -> Unit
) {
    if (choosing) {
        Text(if (hasCorner) "Tap the opposite corner on the photo."
            else "Tap the first corner on the photo.", color = EditorMuted, fontSize = 13.sp)
        TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp)
            .testTag("pro-liquify-area-cancel")) { Text("Cancel area selection") }
    } else {
        FlowRow(Modifier.fillMaxWidth()) {
            TextButton(enabled = enabled, onClick = onChoose, modifier = Modifier.heightIn(min = 48.dp)
                .testTag("pro-liquify-area-open")) {
                Text(if (active) "Change Liquify area…" else "Restrict Liquify area…")
            }
            if (active) TextButton(enabled = enabled, onClick = onClear, modifier = Modifier.heightIn(min = 48.dp)
                .testTag("pro-liquify-area-clear")) { Text("Clear area") }
        }
    }
}
