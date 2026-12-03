package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.greenezone.gzphotoeditor.editor.ExportPlacement
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.SocialPreset

internal data class RegularBatchDeliverySize(
    val preset: SocialPreset,
    val placement: ExportPlacement
)

private class PlacementMenu(val format: ImageExportFormat)

internal fun batchDeliveryFormatName(format: ImageExportFormat): String =
    if (format == ImageExportFormat.JPEG) "JPEG" else "PNG"

@Composable
internal fun RegularBatchDeliverySizesDialog(
    formats: List<ImageExportFormat>,
    existing: Map<ImageExportFormat, RegularBatchDeliverySize>,
    onClose: () -> Unit,
    onApply: (Map<ImageExportFormat, RegularBatchDeliverySize>) -> Unit
) {
    var draft by remember(formats, existing) { mutableStateOf(existing) }
    var choosingPreset by remember { mutableStateOf<ImageExportFormat?>(null) }
    var choosingPlacement by remember { mutableStateOf<PlacementMenu?>(null) }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Output sizes") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (format in formats) {
                    val size = draft[format]
                    val presetLabel = (size?.preset ?: SocialPreset.ORIGINAL).label
                    val label = batchDeliveryFormatName(format)
                    Box(Modifier.fillMaxWidth()) {
                        TextButton(onClick = { choosingPreset = format },
                            modifier = Modifier.testTag("regular-batch-size-$label")) {
                            Text("$label · $presetLabel")
                        }
                        DropdownMenu(
                            expanded = choosingPreset == format, onDismissRequest = { choosingPreset = null }
                        ) {
                            for (preset in SocialPreset.entries) {
                                val description = if (preset == SocialPreset.ORIGINAL) preset.label
                                    else "${preset.label} · ${preset.width} × ${preset.height}"
                                DropdownMenuItem(text = { Text(description) }, onClick = {
                                    draft = if (preset == SocialPreset.ORIGINAL) {
                                        draft - format
                                    } else {
                                        val placement = draft[format]?.placement ?: ExportPlacement.FIT
                                        draft + (format to RegularBatchDeliverySize(preset, placement))
                                    }
                                    choosingPreset = null
                                }, modifier = Modifier.testTag("regular-batch-preset-${preset.name}"))
                            }
                        }
                    }
                    if (size != null) {
                        Box(Modifier.fillMaxWidth()) {
                            TextButton(
                                onClick = {
                                    if (choosingPlacement == null) choosingPlacement = PlacementMenu(format)
                                },
                                modifier = Modifier.testTag("regular-batch-placement-$label")
                            ) {
                                Text("$label · ${size.placement.label}")
                            }
                            val menu = choosingPlacement?.takeIf { it.format == format }
                            if (menu != null) {
                                key(menu) {
                                    DropdownMenu(
                                        expanded = true,
                                        onDismissRequest = {
                                            if (choosingPlacement === menu) choosingPlacement = null
                                        }
                                    ) {
                                        for (placement in ExportPlacement.entries) {
                                            DropdownMenuItem(
                                                text = { Text(placement.label) },
                                                onClick = choosePlacement@{
                                                    if (choosingPlacement !== menu) return@choosePlacement
                                                    choosingPlacement = null
                                                    val current = draft[format] ?: return@choosePlacement
                                                    draft = draft + (format to current.copy(placement = placement))
                                                },
                                                modifier = Modifier.testTag(
                                                    "regular-batch-placement-$label-${placement.name}"
                                                )
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                Text("Fit adds black padding where needed.")
            }
        },
        confirmButton = { TextButton(onClick = { onApply(draft) }) { Text("Apply sizes") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } }
    )
}
