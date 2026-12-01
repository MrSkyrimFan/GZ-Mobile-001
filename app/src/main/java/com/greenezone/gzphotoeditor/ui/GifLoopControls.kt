package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.KeyboardType
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifMath

@Composable
internal fun GifLoopControls(
    document: GifDocument,
    enabled: Boolean,
    sourceRepeats: Int? = null,
    onChange: (GifDocument) -> Unit
) {
    var input by remember(document) { mutableStateOf<String?>(null) }
    val repeats = document.loopCount
    DockChip("Play once", repeats == -1, enabled) {
        onChange(document.copy(forever = false, repeatCount = null))
    }
    DockChip("Loop forever", repeats == 0, enabled) {
        onChange(document.copy(forever = true, repeatCount = null))
    }
    if (sourceRepeats != null) {
        DockChip("Repeat ${sourceRepeats}×", repeats == sourceRepeats, enabled) {
            onChange(document.copy(forever = false, repeatCount = sourceRepeats))
        }
    }
    val hasCustomRepeats = repeats > 0 && repeats != sourceRepeats
    DockChip(if (hasCustomRepeats) "Repeat ${repeats}×…" else "Repeat…", hasCustomRepeats, enabled) {
        input = repeats.takeIf { it > 0 }?.toString() ?: "1"
    }
    val text = input ?: return
    val count = text.toIntOrNull()?.takeIf { it in 1..GifMath.MAX_REPEAT_COUNT }
    AlertDialog(
        onDismissRequest = { input = null },
        title = { Text("Repeat GIF") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { value ->
                    if (value.length <= 5 && value.all { it in '0'..'9' }) input = value
                },
                label = { Text("Extra repeats") },
                supportingText = { Text("Play once, then repeat 1–65,535 times.") },
                isError = text.isNotEmpty() && count == null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                enabled = enabled
            )
        },
        confirmButton = {
            TextButton(onClick = {
                input = null
                count?.let { onChange(document.copy(forever = false, repeatCount = it)) }
            }, enabled = enabled && count != null) { Text("Apply repeats") }
        },
        dismissButton = {
            TextButton(onClick = { input = null }) { Text("Cancel") }
        }
    )
}
