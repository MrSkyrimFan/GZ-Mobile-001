package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportPixelSize
import com.greenezone.gzphotoeditor.editor.ExportPlacement
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.RegularCatalog
import com.greenezone.gzphotoeditor.editor.RegularJpegRights
import com.greenezone.gzphotoeditor.editor.SocialPreset

internal data class RegularBatchDeliverySize(
    val preset: SocialPreset,
    val placement: ExportPlacement,
    val background: ExportBackground = ExportBackground.BLACK,
    val customSize: ExportPixelSize? = null
)

private enum class SizeOption(val tag: String) { PLACEMENT("placement"), BACKGROUND("background") }

private class SizeOptionMenu(val format: ImageExportFormat, val option: SizeOption)

internal fun RegularBatchDeliverySize.withCompatibleBackground(
    format: ImageExportFormat, nativePrecision: Boolean
): RegularBatchDeliverySize = if (background == ExportBackground.TRANSPARENT &&
    !batchDeliveryKeepsTransparency(format, nativePrecision)) copy(background = ExportBackground.WHITE) else this

private fun batchDeliveryKeepsTransparency(format: ImageExportFormat, nativePrecision: Boolean): Boolean =
    when (format) {
        ImageExportFormat.JPEG, ImageExportFormat.BMP, ImageExportFormat.PDF -> false
        ImageExportFormat.TIFF -> nativePrecision
        else -> true
    }

internal fun batchDeliveryFormatName(format: ImageExportFormat): String = when (format) {
    ImageExportFormat.JPEG -> "JPEG"
    ImageExportFormat.BMP -> "BMP"
    ImageExportFormat.PDF -> "PDF"
    ImageExportFormat.TIFF -> "TIFF"
    ImageExportFormat.WEBP -> "WebP"
    ImageExportFormat.WEBP_LOSSLESS -> "Lossless WebP"
    else -> "PNG"
}

@Composable
internal fun RegularBatchDeliverySizesDialog(
    formats: List<ImageExportFormat>,
    existing: Map<ImageExportFormat, RegularBatchDeliverySize>,
    nativePrecision: Boolean,
    customPixelLimit: Long,
    onClose: () -> Unit,
    onApply: (Map<ImageExportFormat, RegularBatchDeliverySize>) -> Unit
) {
    var draft by remember(formats, existing, nativePrecision) {
        mutableStateOf(existing.mapValues { (format, size) ->
            if (format in formats) size.withCompatibleBackground(format, nativePrecision) else size
        })
    }
    val customModes = remember(formats, existing) {
        formats.associateWith { mutableStateOf(existing[it]?.customSize != null) }
    }
    var dimensions by remember(formats, existing) {
        mutableStateOf(formats.associateWith { format ->
            val size = existing[format]?.customSize
            (size?.width?.toString().orEmpty()) to (size?.height?.toString().orEmpty())
        })
    }
    val maxEdge = if (nativePrecision) PrecisionPng16.MAX_EDGE else ExportPixelSize.MAX_EDGE
    val maxPixels = if (nativePrecision) minOf(customPixelLimit, PrecisionPng16.MAX_PIXELS.toLong()) else customPixelLimit
    val customChecks = dimensions.mapValues { (_, fields) ->
        checkCustomExportSize(fields.first, fields.second, maxEdge, maxPixels)
    }
    val choosingPreset = remember { mutableStateOf<ImageExportFormat?>(null) }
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
                    val custom = customModes.getValue(format)
                    DeliverySizeFields(format, draft[format], choosingPreset, choosingOption, custom = custom,
                        keepTransparency = batchDeliveryKeepsTransparency(format, nativePrecision)) { size ->
                        draft = if (size == null) draft - format else draft + (format to size)
                    }
                    if (custom.value) {
                        val (width, height) = dimensions.getValue(format)
                        val fieldTag = "regular-batch-custom-${batchDeliveryFormatName(format)}"
                        ExportCustomDimensionFields(
                            width, height,
                            { dimensions = dimensions + (format to (it to dimensions.getValue(format).second)) },
                            { dimensions = dimensions + (format to (dimensions.getValue(format).first to it)) },
                            fieldTag
                        )
                        if (width.isNotEmpty() && height.isNotEmpty()) {
                            customChecks.getValue(format).message?.let { message ->
                                Text(message, modifier = Modifier.testTag("$fieldTag-error"))
                            }
                        }
                    }
                }
                Text("Fit uses the selected background for padding.")
            }
        },
        confirmButton = {
            TextButton(
                enabled = formats.all { !customModes.getValue(it).value || customChecks[it]?.size != null },
                onClick = applySizes@{
                    val selected = draft.toMutableMap()
                    for (format in formats) {
                        if (customModes.getValue(format).value) {
                            val (width, height) = dimensions.getValue(format)
                            val explicit = exportCustomDimensions(width, height, maxEdge, maxPixels) ?: return@applySizes
                            val size = draft[format] ?: return@applySizes
                            selected[format] = size.copy(customSize = explicit)
                        }
                    }
                    onApply(selected)
                }
            ) { Text("Apply sizes") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } }
    )
}

@Composable
internal fun RegularSizedNativeExportDialog(
    initialColorSpace: PrecisionTiff16.ColorSpace,
    customPixelLimit: Long,
    onClose: () -> Unit,
    fixedFormat: ImageExportFormat? = null,
    allowProfileChoice: Boolean = true,
    allowSharpening: Boolean = false,
    limitToStandardDimensions: Boolean = false,
    onExport: (ExportSettings, PrecisionTiff16.ColorSpace, RegularJpegRights?, Boolean) -> Unit
) {
    var format by remember(fixedFormat) { mutableStateOf(fixedFormat ?: ImageExportFormat.PNG) }
    var colorSpace by remember(initialColorSpace) { mutableStateOf(initialColorSpace) }
    val custom = remember { mutableStateOf(false) }
    var width by remember { mutableStateOf("") }
    var height by remember { mutableStateOf("") }
    val customSize = if (custom.value) exportCustomDimensions(width, height, PrecisionPng16.MAX_EDGE,
        minOf(customPixelLimit, PrecisionPng16.MAX_PIXELS.toLong())) else null
    var size by remember { mutableStateOf(RegularBatchDeliverySize(
        SocialPreset.INSTAGRAM_SQUARE, ExportPlacement.FIT, ExportBackground.TRANSPARENT
    )) }
    val choosingPreset = remember { mutableStateOf<ImageExportFormat?>(null) }
    val choosingOption = remember { mutableStateOf<SizeOptionMenu?>(null) }
    var sharpen by remember { mutableStateOf(false) }
    var editRights by remember { mutableStateOf(false) }
    var credit by remember { mutableStateOf("") }
    var copyright by remember { mutableStateOf("") }
    val displayedFields = credit to copyright
    val normalizedCredit = RegularCatalog.normalizeCreditLine(credit)
    val normalizedCopyright = RegularCatalog.normalizeCopyrightNotice(copyright)
    val rightsValid = normalizedCredit != null && normalizedCopyright != null
    val selectedSpace = colorSpace
    val settings = if (custom.value && customSize == null) null else ExportSettings(
        format = format, preset = if (custom.value) SocialPreset.ORIGINAL else size.preset,
        placement = size.placement, background = size.background, customSize = customSize
    )
    val selectedSharpening = allowSharpening && sharpen
    val liveSettings by rememberUpdatedState(settings)
    val liveSpace by rememberUpdatedState(selectedSpace)
    val liveSharpening by rememberUpdatedState(selectedSharpening)

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Resize 16-bit export") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (fixedFormat == null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (choice in listOf(ImageExportFormat.PNG, ImageExportFormat.TIFF)) {
                        FilterChip(
                            selected = choice == format,
                            onClick = {
                                format = choice
                                choosingPreset.value = null
                                choosingOption.value = null
                            },
                            label = { Text(batchDeliveryFormatName(choice)) },
                            modifier = Modifier.testTag("regular-native-size-format-${choice.name}")
                        )
                    }
                }
                if (allowProfileChoice) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (choice in PrecisionTiff16.ColorSpace.entries) {
                        FilterChip(
                            selected = choice == colorSpace,
                            onClick = { colorSpace = choice },
                            label = { Text(if (choice == PrecisionTiff16.ColorSpace.DISPLAY_P3) "Display P3" else "sRGB") }
                        )
                    }
                }
                DeliverySizeFields(format, size, choosingPreset, choosingOption, allowOriginal = false,
                    custom = custom, customTag = "regular-native-size-custom",
                    acceptsPreset = { !limitToStandardDimensions ||
                        PrecisionPng16.supportsStandardDimensions(it.width, it.height) }) {
                    size = requireNotNull(it)
                }
                if (custom.value) {
                    ExportCustomDimensionFields(width, height, { width = it }, { height = it }, "regular-native-custom")
                    if (customSize != null) {
                        Text("Output: ${customSize.width} × ${customSize.height} pixels")
                    } else if (width.isNotEmpty() && height.isNotEmpty()) {
                        Text("Enter 1–${PrecisionPng16.MAX_EDGE} pixels per side within this device's export limit.")
                    }
                }
                if (allowSharpening) {
                    FilterChip(selected = sharpen, onClick = { sharpen = !sharpen },
                        label = { Text("Sharpen output") },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("regular-native-size-sharpen"))
                }
                if (editRights) {
                    OutlinedTextField(
                        value = credit,
                        onValueChange = { if (it.length <= RegularJpegRights.MAX_CREDIT) credit = it },
                        label = { Text("Credit") },
                        isError = normalizedCredit == null,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("regular-native-size-credit")
                    )
                    OutlinedTextField(
                        value = copyright,
                        onValueChange = { if (it.length <= RegularCatalog.MAX_COPYRIGHT_NOTICE_CHARS) copyright = it },
                        label = { Text("Copyright notice") },
                        isError = normalizedCopyright == null,
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth().testTag("regular-native-size-copyright")
                    )
                    TextButton(onClick = {
                        editRights = false
                        credit = ""
                        copyright = ""
                    }) { Text("Remove export metadata") }
                } else {
                    TextButton(onClick = { editRights = true }) { Text("Add credit and copyright") }
                }
            }
        },
        confirmButton = {
            key(displayedFields, settings, selectedSpace, selectedSharpening) {
                TextButton(
                    enabled = rightsValid && settings != null,
                    onClick = {
                        if (displayedFields != (credit to copyright) || !rightsValid ||
                            settings == null || liveSettings != settings || liveSpace != selectedSpace ||
                            liveSharpening != selectedSharpening) return@TextButton
                        val selectedCredit = normalizedCredit?.takeIf { it.isNotEmpty() }
                        val selectedCopyright = normalizedCopyright?.takeUnless { it.isBlank() }
                        val rights = if (selectedCredit != null || selectedCopyright != null)
                            RegularJpegRights(creditLine = selectedCredit, copyrightNotice = selectedCopyright) else null
                        onExport(settings, selectedSpace, rights, selectedSharpening)
                    },
                    modifier = Modifier.testTag("regular-native-size-export")
                ) { Text("Choose destination…") }
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } }
    )
}

@Composable
private fun DeliverySizeFields(
    format: ImageExportFormat,
    size: RegularBatchDeliverySize?,
    choosingPreset: MutableState<ImageExportFormat?>,
    choosingOption: MutableState<SizeOptionMenu?>,
    allowOriginal: Boolean = true,
    custom: MutableState<Boolean>? = null,
    customTag: String? = null,
    keepTransparency: Boolean = true,
    acceptsPreset: (SocialPreset) -> Boolean = { true },
    onChange: (RegularBatchDeliverySize?) -> Unit
) {
    val label = batchDeliveryFormatName(format)
    val presetLabel = if (custom?.value == true) "Custom dimensions" else (size?.preset ?: SocialPreset.ORIGINAL).label
    Box(Modifier.fillMaxWidth()) {
        TextButton(onClick = { choosingPreset.value = format },
            modifier = Modifier.testTag("regular-batch-size-$label")) {
            Text("$label · $presetLabel")
        }
        DropdownMenu(
            expanded = choosingPreset.value == format, onDismissRequest = { choosingPreset.value = null }
        ) {
            if (custom != null) {
                DropdownMenuItem(text = { Text("Custom dimensions") }, onClick = {
                    if (choosingPreset.value == format) {
                        custom.value = true
                        onChange(size?.copy(preset = SocialPreset.ORIGINAL)
                            ?: RegularBatchDeliverySize(SocialPreset.ORIGINAL, ExportPlacement.FIT))
                        choosingPreset.value = null
                    }
                }, modifier = Modifier.testTag(customTag ?: "regular-batch-custom-size-$label"))
            }
            for (preset in SocialPreset.entries) {
                if ((!allowOriginal && preset == SocialPreset.ORIGINAL) || !acceptsPreset(preset)) continue
                val description = if (preset == SocialPreset.ORIGINAL) preset.label
                    else "${preset.label} · ${preset.width} × ${preset.height}"
                DropdownMenuItem(text = { Text(description) }, onClick = choosePreset@{
                    if (choosingPreset.value != format) return@choosePreset
                    val next = if (preset == SocialPreset.ORIGINAL) null
                        else size?.copy(preset = preset, customSize = null)
                            ?: RegularBatchDeliverySize(preset, ExportPlacement.FIT)
                    custom?.value = false
                    onChange(next)
                    choosingPreset.value = null
                }, modifier = Modifier.testTag("regular-batch-preset-${preset.name}"))
            }
        }
    }
    if (size != null) {
        BatchSizeChoice(
            format, SizeOption.PLACEMENT, "$label · ${size.placement.label}", choosingOption,
            ExportPlacement.entries, ExportPlacement::label
        ) { onChange(size.copy(placement = it)) }

        val backgrounds = ExportBackground.entries.filter {
            keepTransparency || it != ExportBackground.TRANSPARENT
        }
        BatchSizeChoice(
            format, SizeOption.BACKGROUND, "$label background · ${size.background.label}",
            choosingOption, backgrounds, ExportBackground::label
        ) { onChange(size.copy(background = it)) }
    }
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
