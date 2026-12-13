package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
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
import com.greenezone.gzphotoeditor.editor.ProCompoundSelection
import com.greenezone.gzphotoeditor.editor.ProSavedSelectionChannel
import com.greenezone.gzphotoeditor.editor.ProSavedSelections
import com.greenezone.gzphotoeditor.editor.ProSelectionCombine

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProSavedSelectionsPanel(
    saved: ProSavedSelections,
    activeSelection: ProCompoundSelection?,
    enabled: Boolean,
    onBack: () -> Unit,
    onSave: () -> Unit,
    onRecall: (String) -> Unit,
    onCombine: (ProSavedSelectionChannel, ProSelectionCombine) -> Unit,
    onRename: (String) -> Unit,
    onReplace: (String) -> Unit,
    onDelete: (String) -> Unit
) {
    var selectionId by remember { mutableStateOf<String?>(null) }
    val selected = saved.channels.firstOrNull { it.id == selectionId }
    val canSave = activeSelection != null
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            TextButton(onClick = onBack, enabled = enabled) { Text("Back to selection") }
            TextButton(onClick = onSave,
                enabled = enabled && canSave && saved.channels.size < ProSavedSelections.MAX_CHANNELS) {
                Text("Save current selection")
            }
        }
        if (canSave) {
            Text("Saving clears the active selection. Recall the saved selection to select it again.",
                color = EditorMuted, fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 8.dp).testTag("pro-saved-selection-save-help"))
        }
        if (saved.channels.isEmpty()) {
            Text("No saved selections", color = EditorMuted, fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 8.dp))
        }
        for (channel in saved.channels) {
            TextButton(onClick = { selectionId = channel.id }, enabled = enabled,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-saved-selection-${channel.id}")) {
                Text(channel.name, color = if (channel.id == selectionId) EditorMint else EditorWhite)
            }
        }
        if (selected != null) {
            if (canSave) {
                Text("Replacing clears the active selection, even when the saved shape is unchanged.",
                    color = EditorMuted, fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 8.dp).testTag("pro-saved-selection-replace-help"))
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { onRecall(selected.id) }, enabled = enabled) { Text("Recall") }
                TextButton(onClick = { onRename(selected.id) }, enabled = enabled) { Text("Rename selection") }
                TextButton(onClick = { onReplace(selected.id) }, enabled = enabled && canSave) {
                    Text("Replace from current selection")
                }
                TextButton(onClick = { onDelete(selected.id) }, enabled = enabled) { Text("Delete selection") }
            }
            val unavailable = when {
                activeSelection == null -> "Draw an active selection before combining."
                !activeSelection.acceptsSavedOperand(selected.selection) ->
                    if (selected.selection.hasCoverageCombinations) {
                        "This channel is too deeply combined to use here. Recall it to edit or apply it."
                    } else "Recall this channel to use its refinement or saved combinations."
                else -> null
            }
            if (unavailable != null) {
                Text(unavailable, color = EditorMuted, fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 8.dp))
            } else {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { onCombine(selected, ProSelectionCombine.ADD) }, enabled = enabled,
                        modifier = Modifier.heightIn(min = 48.dp)) { Text("Add to selection") }
                    TextButton(onClick = { onCombine(selected, ProSelectionCombine.SUBTRACT) }, enabled = enabled,
                        modifier = Modifier.heightIn(min = 48.dp)) { Text("Subtract from selection") }
                    TextButton(onClick = { onCombine(selected, ProSelectionCombine.INTERSECT) }, enabled = enabled,
                        modifier = Modifier.heightIn(min = 48.dp)) { Text("Intersect selection") }
                }
            }
        }
    }
}
