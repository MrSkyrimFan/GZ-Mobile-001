package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.ProMaskStroke
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProMaskCorrectionsPanel(
    layerName: String,
    strokes: List<ProMaskStroke>,
    reviewIndex: Int?,
    after: Boolean,
    ready: Boolean,
    verifying: Boolean,
    enabled: Boolean,
    issue: String?,
    onReview: (Int, ProMaskStroke) -> Unit,
    onCompare: (Boolean) -> Unit,
    onRemove: () -> Unit,
    onReturnToList: () -> Unit,
    onClose: () -> Unit
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("pro-mask-corrections"),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Mask corrections · $layerName", color = EditorWhite, fontSize = 15.sp)
        TextButton(onClick = onClose, modifier = Modifier.heightIn(min = 48.dp)
            .testTag("pro-mask-corrections-close")) { Text("Back to Mask") }
        issue?.let { Text(it, color = EditorMuted, fontSize = 13.sp) }
        if (reviewIndex == null) {
            Text("Choose a correction to preview its removal.", color = EditorMuted, fontSize = 13.sp)
            strokes.forEachIndexed { index, stroke ->
                TextButton(enabled = enabled, onClick = { onReview(index, stroke) },
                    modifier = Modifier.heightIn(min = 48.dp).fillMaxWidth().testTag("pro-mask-correction-row-$index")) {
                    Text(stroke.correctionLabel(index))
                }
            }
        } else {
            val stroke = strokes.getOrNull(reviewIndex) ?: return@Column
            Text(stroke.correctionLabel(reviewIndex), color = EditorWhite, fontSize = 13.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !after, enabled = enabled && !verifying, onClick = { onCompare(false) },
                    label = { Text("Before removal") }, modifier = Modifier.heightIn(min = 48.dp)
                        .testTag("pro-mask-correction-before"))
                FilterChip(selected = after, enabled = enabled && !verifying, onClick = { onCompare(true) },
                    label = { Text("Preview removal") }, modifier = Modifier.heightIn(min = 48.dp)
                        .testTag("pro-mask-correction-after"))
            }
            Text(when {
                verifying -> "Verifying the original photo…"
                !after -> "Showing the current mask."
                ready -> "Previewing the remaining corrections."
                else -> "Rendering the preview…"
            }, color = EditorMuted, fontSize = 13.sp, modifier = Modifier.testTag("pro-mask-correction-status"))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(enabled = enabled && after && ready && !verifying, onClick = onRemove,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pro-mask-correction-remove")) {
                    Text("Remove correction")
                }
                TextButton(onClick = onReturnToList, modifier = Modifier.heightIn(min = 48.dp)
                    .testTag("pro-mask-correction-cancel")) { Text("Keep correction") }
            }
        }
    }
}

private fun ProMaskStroke.correctionLabel(index: Int): String {
    val effect = when (target) {
        0 -> "Conceal"
        255 -> "Reveal"
        else -> "${(target * 100f / 255).roundToInt()}% coverage"
    }
    val opacity = if (opacityPercent == 100) "" else " · $opacityPercent% brush opacity"
    return "Correction ${index + 1} · $effect$opacity"
}
