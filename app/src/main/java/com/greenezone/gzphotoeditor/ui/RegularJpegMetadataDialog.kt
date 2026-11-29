package com.greenezone.gzphotoeditor.ui

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.RegularJpegMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

@Composable
internal fun RegularJpegMetadataDialog(
    uri: Uri,
    expected: RegularJpegMetadata.Source?,
    initial: RegularJpegMetadata.Selection?,
    onApply: (RegularJpegMetadata.Selection?) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var inspected by remember(uri, expected) { mutableStateOf<RegularJpegMetadata.Inspection?>(null) }
    var issue by remember(uri, expected) { mutableStateOf<String?>(null) }
    var edits by remember(uri, initial) {
        mutableStateOf(initial?.values ?: emptyMap<RegularJpegMetadata.Field, String>())
    }
    LaunchedEffect(uri, expected) {
        try {
            val result = withContext(Dispatchers.IO) {
                RegularJpegMetadata.inspect(context, uri, expected) { ensureActive() }
            }
            if (initial != null && initial.source != result.source) {
                edits = emptyMap()
                issue = "This source changed. Reopen the photo before selecting its metadata."
            } else inspected = result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            issue = error.message ?: "The photo metadata could not be inspected."
        }
    }
    val selected = edits.mapValues { it.value.trim() }.filterValues(String::isNotEmpty)
    val current = inspected
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("JPEG metadata") },
        text = {
            Column(Modifier.heightIn(max = 430.dp).verticalScroll(rememberScrollState()).testTag("regular-jpeg-metadata"),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (current == null) {
                    Text(issue ?: "Inspecting JPEG metadata…")
                } else {
                    Text("Source orientation · " + current.orientationText)
                    Text("Export orientation · Normal, because the rendered pixels carry their orientation.")
                    Text("Blank fields are omitted. Use printable ASCII and a local camera time without a time zone.")
                    Text("Unsupported fields include GPS, serial numbers, maker notes, IPTC and XMP.")
                    TextButton(
                        onClick = { edits = current.values.filter { (field, value) -> field.valid(value) } },
                        enabled = current.values.any { (field, value) -> field.valid(value) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) { Text("Use source fields") }
                    for (field in RegularJpegMetadata.Field.entries) {
                        val value = edits[field].orEmpty()
                        val invalid = value.isNotBlank() && !field.valid(value.trim())
                        val sourceValue = current.values[field]
                        OutlinedTextField(
                            value = value,
                            onValueChange = { if (it.length <= field.max) edits = edits + (field to it) },
                            singleLine = true,
                            isError = invalid,
                            label = { Text(field.label) },
                            supportingText = {
                                if (sourceValue != null) {
                                    Text("Source · " + sourceValue, style = MaterialTheme.typography.bodySmall)
                                }
                                if (field == RegularJpegMetadata.Field.CAPTURE_DATE) {
                                    Text(RegularJpegMetadata.DATE_PATTERN, style = MaterialTheme.typography.bodySmall)
                                }
                            },
                            modifier = Modifier.fillMaxWidth().testTag("regular-jpeg-exif-" + field.key)
                        )
                    }
                    if (initial != null) {
                        TextButton(onClick = { onApply(null) }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text("Clear export metadata")
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (current != null) onApply(RegularJpegMetadata.Selection(current.source, selected)) },
                enabled = current != null && selected.isNotEmpty() &&
                    selected.all { (field, value) -> field.valid(value) }
            ) { Text("Use selected metadata") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Back to export") } }
    )
}
