package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.RegularFocusDevelop

@Composable
internal fun RegularFocusRegionDialog(
    photos: List<ChosenFocusPhoto>,
    initial: RegularFocusDevelop.ManualSelection?,
    defaultSource: String,
    onCancel: () -> Unit,
    onApply: (RegularFocusDevelop.ManualSelection) -> Unit
) {
    var source by remember { mutableStateOf(initial?.sourceUri ?: defaultSource) }
    var edges by remember {
        mutableStateOf(listOf(initial?.left ?: 25, initial?.top ?: 25, initial?.right ?: 75,
            initial?.bottom ?: 75).map(Int::toString))
    }
    val left = edges[0].toIntOrNull() ?: -1
    val top = edges[1].toIntOrNull() ?: -1
    val right = edges[2].toIntOrNull() ?: -1
    val bottom = edges[3].toIntOrNull() ?: -1
    val selected = if (left in 0..99 && top in 0..99 && right in (left + 1)..100 &&
        bottom in (top + 1)..100 && photos.any { it.uri.toString() == source }) {
        RegularFocusDevelop.ManualSelection(source, left, top, right, bottom)
    } else null

    AlertDialog(
        onDismissRequest = onCancel,
        modifier = Modifier.widthIn(max = 340.dp).testTag("regular-focus-region-dialog"),
        title = { Text("Focus region") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Choose which photo supplies the region. Heights and widths use the aligned image after it is cropped.")
                photos.forEachIndexed { index, photo ->
                    val uri = photo.uri.toString()
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("regular-focus-region-source-" + index)
                            .selectable(selected = source == uri, role = Role.RadioButton, onClick = { source = uri }),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = source == uri, onClick = null)
                        Text("Photo " + (index + 1) + " · " + photo.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                listOf("Left", "Top", "Right", "Bottom").forEachIndexed { index, label ->
                    OutlinedTextField(
                        value = edges[index],
                        onValueChange = { typed ->
                            if (typed.length <= 3 && typed.all { it in '0'..'9' }) {
                                edges = edges.toMutableList().apply { this[index] = typed }
                            }
                        },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        label = { Text(label + " (%)") },
                        modifier = Modifier.fillMaxWidth().testTag("regular-focus-region-edge-" + index)
                    )
                }
                if (selected == null) Text("Use 0–100% and place the right and bottom edges after the left and top.")
            }
        },
        confirmButton = {
            TextButton(enabled = selected != null, onClick = { selected?.let(onApply) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("regular-focus-region-apply")) {
                Text("Use this region")
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel,
                modifier = Modifier.heightIn(min = 48.dp).testTag("regular-focus-region-cancel")) { Text("Cancel") }
        }
    )
}
