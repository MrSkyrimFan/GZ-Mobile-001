package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.SocialPreset

internal fun batchDeliveryFormatName(format: ImageExportFormat): String =
    if (format == ImageExportFormat.JPEG) "JPEG" else "PNG"

@Composable
internal fun RegularBatchDeliverySizesDialog(
    formats: List<ImageExportFormat>,
    existing: Map<ImageExportFormat, SocialPreset>,
    onClose: () -> Unit,
    onApply: (Map<ImageExportFormat, SocialPreset>) -> Unit
) {
    var draft by remember(formats, existing) { mutableStateOf(existing) }
    var choosing by remember { mutableStateOf<ImageExportFormat?>(null) }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Output sizes") },
        text = {
            Column {
                for (format in formats) {
                    val size = draft[format] ?: SocialPreset.ORIGINAL
                    val label = batchDeliveryFormatName(format)
                    Box(Modifier.fillMaxWidth()) {
                        TextButton(onClick = { choosing = format },
                            modifier = Modifier.testTag("regular-batch-size-$label")) {
                            Text("$label · ${size.label}")
                        }
                        DropdownMenu(expanded = choosing == format, onDismissRequest = { choosing = null }) {
                            for (preset in SocialPreset.entries) {
                                val description = if (preset == SocialPreset.ORIGINAL) preset.label
                                    else "${preset.label} · ${preset.width} × ${preset.height}"
                                DropdownMenuItem(text = { Text(description) }, onClick = {
                                    draft = if (preset == SocialPreset.ORIGINAL) draft - format
                                        else draft + (format to preset)
                                    choosing = null
                                }, modifier = Modifier.testTag("regular-batch-preset-${preset.name}"))
                            }
                        }
                    }
                }
                Text("Fixed sizes fit the full photo with black padding where needed.")
            }
        },
        confirmButton = { TextButton(onClick = { onApply(draft) }) { Text("Apply sizes") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } }
    )
}
