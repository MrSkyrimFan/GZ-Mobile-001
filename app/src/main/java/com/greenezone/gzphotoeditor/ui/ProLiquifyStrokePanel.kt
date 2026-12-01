package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.ProLiquifyRecord
import com.greenezone.gzphotoeditor.editor.ProLiquifyStroke
import kotlin.math.roundToInt

@Composable
internal fun ProLiquifyStrokePanel(
    owner: Any,
    record: ProLiquifyRecord,
    enabled: Boolean,
    checking: Boolean,
    message: String?,
    onRemove: (ProLiquifyStroke) -> Unit,
    onStrength: (ProLiquifyStroke) -> Unit,
    onBack: () -> Unit
) {
    var selected by remember(owner) { mutableStateOf<ProLiquifyStroke?>(null) }
    val stroke = selected
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("pro-liquify-edit-panel")) {
        Text("Edit Liquify strokes", color = EditorWhite, fontSize = 15.sp)
        if (message != null) Text(message, color = EditorMuted, fontSize = 13.sp)
        if (stroke == null) {
            for ((index, item) in record.strokes.withIndex()) {
                TextButton(enabled = enabled, onClick = { selected = item },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .testTag("pro-liquify-stroke-${item.id}")) {
                    Text("Stroke ${index + 1} · ${item.mode.label}")
                }
            }
        } else {
            val position = record.strokes.indexOfFirst { it === stroke } + 1
            Text("Remove stroke $position · ${stroke.mode.label}?", color = EditorWhite)
            Text("The other strokes remain. Later strokes may replay differently after this removal.",
                color = EditorMuted, fontSize = 13.sp)
            if (!stroke.mode.paintsProtection) {
                TextButton(enabled = enabled, onClick = { onStrength(stroke) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pro-liquify-edit-strength")) {
                    Text("Edit strength")
                }
            }
            TextButton(enabled = enabled, onClick = { onRemove(stroke) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-liquify-remove-stroke")) {
                Text("Remove this stroke")
            }
            TextButton(enabled = !checking, onClick = { selected = null },
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-liquify-keep-stroke")) {
                Text("Keep stroke")
            }
        }
        if (checking) Text("Verifying the original photo…", color = EditorMuted, fontSize = 13.sp)
        TextButton(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp).testTag("pro-liquify-edit-back")) {
            Text("Back to Liquify")
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProLiquifyStrengthPanel(
    stroke: ProLiquifyStroke,
    strength: Int,
    after: Boolean,
    ready: Boolean,
    enabled: Boolean,
    checking: Boolean,
    message: String?,
    onStrength: (Int) -> Unit,
    onCompare: (Boolean) -> Unit,
    onApply: () -> Unit,
    onCancel: () -> Unit
) {
    val changed = strength != stroke.strength
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("${stroke.mode.label} stroke strength", color = EditorWhite, fontSize = 15.sp)
        Text("Strength · $strength%", color = EditorWhite, fontSize = 13.sp)
        Slider(strength.toFloat(), { onStrength(it.roundToInt()) }, valueRange = 1f..100f, enabled = enabled,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("pro-liquify-stroke-strength"))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !after, enabled = enabled && changed, onClick = { onCompare(false) },
                label = { Text("Before") }, modifier = Modifier.heightIn(min = 48.dp)
                    .testTag("pro-liquify-strength-before"))
            FilterChip(selected = after, enabled = enabled && changed, onClick = { onCompare(true) },
                label = { Text("After") }, modifier = Modifier.heightIn(min = 48.dp)
                    .testTag("pro-liquify-strength-after"))
        }
        val status = message ?: when {
            checking -> "Verifying the original photo…"
            changed && after && !ready -> "Rendering the new strength…"
            else -> null
        }
        if (status != null) Text(status, color = EditorMuted, fontSize = 13.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(enabled = enabled && after && ready && changed, onClick = onApply,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-liquify-strength-apply")) {
                Text("Apply strength")
            }
            TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp)
                .testTag("pro-liquify-strength-cancel")) { Text("Cancel") }
        }
    }
}
