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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportPlacement
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.SocialPreset

internal data class RegularBatchDeliverySize(
    val preset: SocialPreset,
    val placement: ExportPlacement,
    val background: ExportBackground = ExportBackground.BLACK
)

private enum class SizeOption(val tag: String) { PLACEMENT("placement"), BACKGROUND("background") }

private class SizeOptionMenu(val format: ImageExportFormat, val option: SizeOption)

internal fun batchDeliveryFormatName(format: ImageExportFormat): String = when (format) {
    ImageExportFormat.JPEG -> "JPEG"
    ImageExportFormat.TIFF -> "TIFF"
    else -> "PNG"
}

@Composable
internal fun RegularBatchDeliverySizesDialog(
    formats: List<ImageExportFormat>,
    existing: Map<ImageExportFormat, RegularBatchDeliverySize>,
    onClose: () -> Unit,
    onApply: (Map<ImageExportFormat, RegularBatchDeliverySize>) -> Unit
) {
    var draft by remember(formats, existing) { mutableStateOf(existing) }
    var choosingPreset by remember { mutableStateOf<ImageExportFormat?>(null) }
    val choosingOption = remember { mutableStateOf<SizeOptionMenu?>(null) }
    DisposableEffect(choosingOption) {
        onDispose { choosingOption.value = null }
    }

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
                                        val next = draft[format]?.copy(preset = preset)
                                            ?: RegularBatchDeliverySize(preset, ExportPlacement.FIT)
                                        draft + (format to next)
                                    }
                                    choosingPreset = null
                                }, modifier = Modifier.testTag("regular-batch-preset-${preset.name}"))
                            }
                        }
                    }
                    if (size != null) {
                        BatchSizeChoice(
                            format, SizeOption.PLACEMENT, "$label · ${size.placement.label}", choosingOption,
                            ExportPlacement.entries, ExportPlacement::label
                        ) { placement ->
                            val current = draft[format] ?: return@BatchSizeChoice
                            draft = draft + (format to current.copy(placement = placement))
                        }

                        val backgrounds = ExportBackground.entries.filter {
                            format != ImageExportFormat.JPEG || it != ExportBackground.TRANSPARENT
                        }
                        BatchSizeChoice(
                            format, SizeOption.BACKGROUND, "$label background · ${size.background.label}",
                            choosingOption, backgrounds, ExportBackground::label
                        ) { background ->
                            val current = draft[format] ?: return@BatchSizeChoice
                            draft = draft + (format to current.copy(background = background))
                        }
                    }
                }
                Text("Fit uses the selected background for padding.")
            }
        },
        confirmButton = { TextButton(onClick = { onApply(draft) }) { Text("Apply sizes") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } }
    )
}

@Composable
private fun <T : Enum<T>> BatchSizeChoice(
    format: ImageExportFormat,
    option: SizeOption,
    title: String,
    choosing: MutableState<SizeOptionMenu?>,
    values: List<T>,
    optionLabel: (T) -> String,
    onChoose: (T) -> Unit
) {
    val tag = "regular-batch-${option.tag}-${batchDeliveryFormatName(format)}"
    Box(Modifier.fillMaxWidth()) {
        TextButton(
            onClick = {
                if (choosing.value == null) choosing.value = SizeOptionMenu(format, option)
            },
            modifier = Modifier.testTag(tag)
        ) { Text(title) }

        val menu = choosing.value?.takeIf { it.format == format && it.option == option }
        if (menu != null) {
            key(menu) {
                DropdownMenu(
                    expanded = true,
                    onDismissRequest = { if (choosing.value === menu) choosing.value = null }
                ) {
                    for (value in values) {
                        DropdownMenuItem(
                            text = { Text(optionLabel(value)) },
                            onClick = choose@{
                                if (choosing.value !== menu) return@choose
                                choosing.value = null
                                onChoose(value)
                            },
                            modifier = Modifier.testTag("$tag-${value.name}")
                        )
                    }
                }
            }
        }
    }
}
