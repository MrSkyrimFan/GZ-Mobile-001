package com.greenezone.gzphotoeditor.ui

import android.os.Build
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.NamedProjectRef
import com.greenezone.gzphotoeditor.editor.SavedPhotoProjectMetadata
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.ExportPixelSize
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.SocialPreset
import com.greenezone.gzphotoeditor.editor.ExportPlacement
import com.greenezone.gzphotoeditor.editor.ExportBackground

@Composable
private fun <T> PickerLine(
    label: String,
    value: T,
    choices: List<T>,
    name: (T) -> String,
    onChoose: (T) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    Column {
        Text(label, color = EditorMuted, fontSize = 12.sp)
        Box(Modifier.fillMaxWidth()) {
            TextButton(onClick = { open = true }) {
                Text(name(value) + "  ▾", color = EditorWhite,
                    fontSize = 15.sp, modifier = Modifier.fillMaxWidth())
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                choices.forEach { item ->
                    DropdownMenuItem(
                        text = { Text(name(item), color = EditorWhite) },
                        onClick = { onChoose(item); open = false }
                    )
                }
            }
        }
    }
}

internal fun exportCustomDimensions(width: String, height: String, maxEdge: Int, maxPixels: Long): ExportPixelSize? {
    val w = width.toIntOrNull() ?: return null
    val h = height.toIntOrNull() ?: return null
    return if (w in 1..maxEdge && h in 1..maxEdge &&
        w.toLong() * h <= minOf(maxPixels, ExportPixelSize.MAX_PIXELS)) ExportPixelSize(w, h) else null
}

@Composable
internal fun ExportCustomDimensionFields(
    width: String,
    height: String,
    onWidth: (String) -> Unit,
    onHeight: (String) -> Unit,
    tagPrefix: String
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val numbers = KeyboardOptions(keyboardType = KeyboardType.Number)
        TextField(width, { if (it.length <= 5 && it.all { ch -> ch in '0'..'9' }) onWidth(it) },
            label = { Text("Width (px)") }, singleLine = true, keyboardOptions = numbers,
            modifier = Modifier.weight(1f).testTag("$tagPrefix-width"))
        TextField(height, { if (it.length <= 5 && it.all { ch -> ch in '0'..'9' }) onHeight(it) },
            label = { Text("Height (px)") }, singleLine = true, keyboardOptions = numbers,
            modifier = Modifier.weight(1f).testTag("$tagPrefix-height"))
    }
}

@Composable
fun ExportDialog(
    settings: ExportSettings,
    onSettings: (ExportSettings) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
    originalOutput: String = "Original edited image dimensions",
    customPixelLimit: Long? = null,
    jpegMetadataControl: (@Composable () -> Unit)? = null,
    actionOwner: Any? = null,
    ownsControls: () -> Boolean = { true },
    pngOutputControl: (@Composable () -> Unit)? = null,
    tiffOutputControl: (@Composable () -> Unit)? = null
) {
    var custom by remember(customPixelLimit) {
        mutableStateOf(customPixelLimit != null && settings.customSize != null)
    }
    var width by remember { mutableStateOf(settings.customSize?.width?.toString().orEmpty()) }
    var height by remember { mutableStateOf(settings.customSize?.height?.toString().orEmpty()) }
    val customSize = if (custom && customPixelLimit != null) {
        exportCustomDimensions(width, height, ExportPixelSize.MAX_EDGE, customPixelLimit)
    } else null
    val dimensions: List<SocialPreset?> = if (customPixelLimit == null) SocialPreset.entries
        else listOf(SocialPreset.ORIGINAL, null) + SocialPreset.entries.drop(1)
    val scroll = rememberScrollState()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Export image", color = EditorWhite) },
        text = {
            key(actionOwner) {
                Column(
                    modifier = Modifier.heightIn(max = 420.dp).verticalScroll(scroll),
                    verticalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    PickerLine(
                        "FILE FORMAT", settings.format, ImageExportFormat.entries,
                        { it.label }, { onSettings(settings.copy(format = it)) }
                    )
                    PickerLine(
                        "SOCIAL PLATFORM / DIMENSIONS", if (custom) null else settings.preset, dimensions,
                        { it?.label ?: "Custom dimensions" }, { choice ->
                            if (ownsControls()) {
                                custom = choice == null
                                if (choice != null) onSettings(settings.copy(preset = choice, customSize = null))
                            }
                        }
                    )
                    if (custom) {
                        ExportCustomDimensionFields(width, height,
                            { if (ownsControls()) width = it }, { if (ownsControls()) height = it }, "export-custom")
                        if (customSize == null && width.isNotEmpty() && height.isNotEmpty()) {
                            Text("Enter 1–5000 pixels per side within this device's export limit.",
                                color = EditorMuted, fontSize = 12.sp)
                        }
                    }
                    if (custom || settings.preset != SocialPreset.ORIGINAL) {
                        val size = if (custom) customSize else ExportPixelSize(settings.preset.width, settings.preset.height)
                        size?.let {
                            Text("Output: ${it.width} × ${it.height} pixels", color = EditorMint, fontSize = 13.sp)
                        }
                        PickerLine(
                            "FRAME CONTENT", settings.placement, ExportPlacement.entries,
                            { it.label }, { onSettings(settings.copy(placement = it)) }
                        )
                        if (settings.placement == ExportPlacement.FIT || custom) {
                            PickerLine(
                                if (settings.placement == ExportPlacement.FIT) "SPACE AROUND PHOTO" else "PHOTO BACKGROUND",
                                settings.background, ExportBackground.entries,
                                { it.label }, { onSettings(settings.copy(background = it)) }
                            )
                        }
                        if (settings.placement == ExportPlacement.FILL) {
                            Text("Fill may crop the image's outer edges.",
                                color = EditorMuted, fontSize = 12.sp)
                        }
                    } else {
                        Text("Output: " + originalOutput,
                            color = EditorMuted, fontSize = 12.sp)
                    }
                    val losslessWebp = settings.format == ImageExportFormat.WEBP_LOSSLESS
                    val fixedLosslessEffort = losslessWebp && Build.VERSION.SDK_INT < Build.VERSION_CODES.R
                    val qualityApplicable = settings.format == ImageExportFormat.JPEG ||
                        settings.format == ImageExportFormat.WEBP || (losslessWebp && !fixedLosslessEffort)
                    if (qualityApplicable) {
                        Text(if (losslessWebp)
                            "WebP compression effort" else "Image quality",
                            color = EditorWhite, fontSize = 12.sp)
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            listOf(80, 90, 95, 100).forEach { quality ->
                                DockChip(quality.toString(), settings.quality == quality) {
                                    onSettings(settings.copy(quality = quality))
                                }
                            }
                        }
                    } else if (fixedLosslessEffort) {
                        Text("Lossless WebP uses fixed compression on this device.", color = EditorMuted, fontSize = 12.sp)
                    }
                    if (settings.format == ImageExportFormat.JPEG) jpegMetadataControl?.invoke()
                    if (settings.format == ImageExportFormat.PNG) pngOutputControl?.invoke()
                    if (settings.format == ImageExportFormat.TIFF) tiffOutputControl?.invoke()
                    Text(
                        "New file only. No watermark. JPEG, BMP, TIFF and PDF flatten " +
                            "transparency over white. Some photo apps cannot display TIFF or BMP.",
                        color = EditorMuted, fontSize = 11.sp
                    )
                }
            }
        },
        confirmButton = {
            key(actionOwner) {
                TextButton(enabled = !custom || customSize != null, onClick = {
                    if (ownsControls()) {
                        if (custom) onSettings(settings.copy(preset = SocialPreset.ORIGINAL, customSize = requireNotNull(customSize)))
                        onSave()
                    }
                }) {
                    Text("Save " + settings.format.extension.uppercase(), color = EditorMint)
                }
            }
        },
        dismissButton = {
            key(actionOwner) {
                TextButton(onClick = onDismiss) { Text("Cancel", color = EditorMuted) }
            }
        }
    )
}

private const val TEXT_EDIT_LIMIT = 500

@Composable
fun TextEditDialog(
    content: String,
    onContent: (String) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit
) {
    var editRejected by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit text", color = EditorWhite) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Write one or more lines. Position and style them in Text tools.",
                    color = EditorMuted, fontSize = 12.sp)
                TextField(
                    value = content,
                    onValueChange = { next ->
                        editRejected = next.length > TEXT_EDIT_LIMIT
                        if (!editRejected) onContent(next)
                    },
                    minLines = 3,
                    maxLines = 7,
                    label = { Text("Your text") },
                    isError = editRejected
                )
                Text(content.length.toString() + " / " + TEXT_EDIT_LIMIT,
                    color = EditorMuted, fontSize = 11.sp)
                if (editRejected) {
                    Text("That edit exceeds the text limit. Your previous text is still in the field.",
                        color = EditorWhite, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onSave, enabled = content.isNotBlank()) {
                Text("Apply", color = EditorMint)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = EditorMuted) }
        }
    )
}

@Composable
fun SaveNameDialog(
    title: String,
    description: String,
    name: String,
    onName: (String) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
    error: String? = null
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, color = EditorWhite) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(description, color = EditorMuted, fontSize = 13.sp)
                TextField(
                    value = name,
                    onValueChange = { onName(it.take(28)) },
                    singleLine = true,
                    label = { Text("Name") },
                    isError = error != null,
                    supportingText = error?.let { message -> { Text(message) } }
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onSave, enabled = name.isNotBlank()) {
                Text("Save", color = EditorMint)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = EditorMuted) }
        }
    )
}

@Composable
internal fun ProjectsDialog(
    projects: List<SavedPhotoProjectMetadata>,
    selectedProject: NamedProjectRef?,
    enabled: Boolean,
    onSelect: (NamedProjectRef) -> Unit,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
    workingDrafts: List<Pair<String, String>> = emptyList(),
    onOpenWorkingDraft: (String) -> Unit = {}
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("My editable projects", color = EditorWhite) },
        text = {
            Column(
                Modifier.heightIn(max = 350.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                Text(
                    "Projects save your adjustments and a reference to the original photo. " +
                        "Keep that original available on your phone.",
                    color = EditorMuted,
                    fontSize = 12.sp
                )
                if (projects.isEmpty()) {
                    Text("No saved projects yet.", color = EditorWhite)
                }
                projects.forEach { item ->
                    Column {
                        DockChip(
                            item.project.name,
                            selected = selectedProject == item.project
                        ) { onSelect(item.project) }
                        if (!item.readable) Text("Saved project unavailable", color = EditorMuted, fontSize = 12.sp)
                    }
                }
                if (workingDrafts.isNotEmpty()) {
                    Text("Working drafts", color = EditorWhite)
                    workingDrafts.forEach { (id, label) ->
                        TextButton(enabled = enabled, onClick = { onOpenWorkingDraft(id) }) { Text(label) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = enabled && projects.any { it.project == selectedProject && it.readable },
                onClick = onOpen
            ) { Text("Open project", color = EditorMint) }
        },
        dismissButton = {
            Row {
                TextButton(
                    enabled = enabled && projects.any { it.project == selectedProject },
                    onClick = onDelete
                ) { Text("Delete saved project", color = EditorMuted) }
                TextButton(onClick = onDismiss) { Text("Close", color = EditorMuted) }
            }
        }
    )
}
