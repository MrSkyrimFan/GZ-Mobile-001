package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.ProSampledSelectionMetric
import com.greenezone.gzphotoeditor.editor.ProSampledSelectionMode
import com.greenezone.gzphotoeditor.editor.ProSavedColorRange
import com.greenezone.gzphotoeditor.editor.ProSavedColorRanges

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProSavedColorRangesPanel(
    saved: ProSavedColorRanges,
    canSave: Boolean,
    managing: Boolean,
    enabled: Boolean,
    checking: Boolean,
    message: String?,
    canRecall: (ProSavedColorRange) -> Boolean,
    onBack: () -> Unit,
    onSave: () -> Unit,
    onRecall: (ProSavedColorRange) -> Unit,
    onDelete: (ProSavedColorRange) -> Unit
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("pro-saved-color-ranges-panel"),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text("Saved Color ranges", color = EditorWhite, fontSize = 16.sp)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = onBack, enabled = enabled,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-saved-color-ranges-back")) {
                Text(if (managing) "Back to selection" else "Back to Color range")
            }
            if (canSave) TextButton(onClick = onSave, enabled = enabled && !checking,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-saved-color-ranges-save")) {
                Text("Save current range")
            }
        }
        if (checking || message != null) {
            Text(if (checking) "Checking the original photo…" else requireNotNull(message),
                color = EditorMuted, fontSize = 13.sp)
        }
        if (saved.ranges.isEmpty()) {
            Text("Sample a Color range to save it for later.", color = EditorMuted, fontSize = 13.sp)
        }
        for (range in saved.ranges) {
            HorizontalDivider()
            Text(range.name, color = EditorWhite, fontSize = 14.sp)
            val metric = if (range.settings.metric == ProSampledSelectionMetric.COLOR) "Color" else "Luminance"
            val mode = if (range.settings.mode == ProSampledSelectionMode.GLOBAL) "Global" else "Connected"
            val invert = if (range.settings.inverted) " · Inverted" else ""
            Text("$metric · $mode · ${range.settings.tolerance}% tolerance$invert",
                color = EditorMuted, fontSize = 13.sp)
            val compatible = canRecall(range)
            if (!compatible) Text("Open Color range on its original photo to recall this range.",
                color = EditorMuted, fontSize = 12.sp)
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { onRecall(range) }, enabled = enabled && compatible && !checking,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pro-color-range-recall-${range.id}")
                        .semantics { contentDescription = "Recall ${range.name}" }) {
                    Text("Recall")
                }
                if (managing) TextButton(onClick = { onDelete(range) }, enabled = enabled,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pro-color-range-delete-${range.id}")
                        .semantics { contentDescription = "Delete ${range.name}" }) {
                    Text("Delete range")
                }
            }
        }
    }
}
