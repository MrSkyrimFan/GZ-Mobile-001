package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.ProMath
import com.greenezone.gzphotoeditor.editor.ProPixelSize

@Composable
internal fun ProCanvasSizeDialog(
    size: ProPixelSize, detail: String?, onDismiss: () -> Unit, onApply: (ProPixelSize) -> String?,
    resample: Boolean = false
) {
    var width by remember(size) { mutableStateOf(size.width.toString()) }
    var height by remember(size) { mutableStateOf(size.height.toString()) }
    var error by remember(size) { mutableStateOf<String?>(null) }
    val max = ProMath.MAX_EXPORT_EDGE
    val validWidth = width.toIntOrNull()?.takeIf { it in 1..max }
    val validHeight = height.toIntOrNull()?.takeIf { it in 1..max }
    val keyboard = KeyboardOptions(keyboardType = KeyboardType.Number)
    val tagPrefix = if (resample) "pro-image-size" else "pro-canvas"

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (resample) "Image size" else "Canvas size") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                detail?.let { Text(it) }
                OutlinedTextField(width, { value ->
                    if (value.length <= 4 && value.all { it in '0'..'9' }) {
                        width = value
                        error = null
                    }
                },
                    singleLine = true, label = { Text("Width in pixels") }, keyboardOptions = keyboard,
                    isError = validWidth == null, modifier = Modifier.fillMaxWidth().testTag("$tagPrefix-width"))
                OutlinedTextField(height, { value ->
                    if (value.length <= 4 && value.all { it in '0'..'9' }) {
                        height = value
                        error = null
                    }
                },
                    singleLine = true, label = { Text("Height in pixels") }, keyboardOptions = keyboard,
                    isError = validHeight == null, modifier = Modifier.fillMaxWidth().testTag("$tagPrefix-height"))
                Text("Enter 1 to $max pixels per side.")
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (validWidth != null && validHeight != null) {
                    error = onApply(ProPixelSize(validWidth, validHeight))
                }
            }, enabled = validWidth != null && validHeight != null) {
                Text(if (resample) "Apply image size" else "Apply canvas size")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
