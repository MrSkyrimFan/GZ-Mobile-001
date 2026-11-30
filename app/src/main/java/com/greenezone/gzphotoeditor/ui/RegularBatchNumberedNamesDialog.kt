package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.RegularBatchNumberedNames

@Composable
internal fun RegularBatchNumberedNamesDialog(
    current: RegularBatchNumberedNames?,
    selectedCount: Int,
    formats: List<ImageExportFormat>,
    onClose: () -> Unit,
    onChoose: (RegularBatchNumberedNames?) -> Unit
) {
    var input by remember(current) { mutableStateOf(current?.prefix.orEmpty()) }
    val focus = LocalFocusManager.current
    val proposed = RegularBatchNumberedNames.fromInput(input)
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Batch file names") },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Number the selected photos in the order shown. Both formats share each photo’s number.")
                OutlinedTextField(value = input, onValueChange = {
                    if (it.length <= RegularBatchNumberedNames.MAX_PREFIX_BYTES + 16) input = it
                }, label = { Text("File name prefix") }, singleLine = true,
                    isError = input.isNotEmpty() && proposed == null,
                    supportingText = {
                        if (input.isNotEmpty() && proposed == null) Text("Use a short name without path symbols.")
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
                    modifier = Modifier.fillMaxWidth().testTag("regular-batch-name-prefix"))
                if (proposed != null && selectedCount > 0) {
                    fun example(ordinal: Int) = formats.joinToString(" · ") { proposed.fileName(ordinal, it) }
                    Text("First photo · " + example(1), modifier = Modifier.testTag("regular-batch-name-first"))
                    if (selectedCount > 1) Text("Last photo · " + example(selectedCount),
                        modifier = Modifier.testTag("regular-batch-name-last"))
                } else if (proposed != null) {
                    Text("Select photos to preview their final names.")
                }
                if (current != null) {
                    TextButton(onClick = { onChoose(null) }) { Text("Use catalog names") }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = proposed != null, onClick = {
                val live = RegularBatchNumberedNames.fromInput(input)
                if (live != null && live == proposed) onChoose(live)
            },
                modifier = Modifier.testTag("regular-batch-name-use")) { Text("Use numbered names") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } }
    )
}
