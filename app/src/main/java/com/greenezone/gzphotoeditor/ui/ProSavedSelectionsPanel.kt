package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import com.greenezone.gzphotoeditor.editor.ProSavedSelections

@Composable
internal fun ProSavedSelectionsPanel(
    saved: ProSavedSelections,
    canSave: Boolean,
    enabled: Boolean,
    onBack: () -> Unit,
    onSave: () -> Unit,
    onRecall: (String) -> Unit,
    onRename: (String) -> Unit,
    onReplace: (String) -> Unit,
    onDelete: (String) -> Unit
) {
    var selectionId by remember { mutableStateOf<String?>(null) }
    val selected = saved.channels.firstOrNull { it.id == selectionId }
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            TextButton(onClick = onBack, enabled = enabled) { Text("Back to selection") }
            TextButton(onClick = onSave,
                enabled = enabled && canSave && saved.channels.size < ProSavedSelections.MAX_CHANNELS) {
                Text("Save current selection")
            }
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
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { onRecall(selected.id) }, enabled = enabled) { Text("Recall") }
                TextButton(onClick = { onRename(selected.id) }, enabled = enabled) { Text("Rename selection") }
                TextButton(onClick = { onReplace(selected.id) }, enabled = enabled && canSave) {
                    Text("Replace from current selection")
                }
                TextButton(onClick = { onDelete(selected.id) }, enabled = enabled) { Text("Delete selection") }
            }
        }
    }
}
