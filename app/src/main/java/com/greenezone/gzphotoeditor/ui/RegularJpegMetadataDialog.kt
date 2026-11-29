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
import com.greenezone.gzphotoeditor.editor.RegularJpegRights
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
    var credit by remember(uri, initial) { mutableStateOf(initial?.rights?.creditLine.orEmpty()) }
    var terms by remember(uri, initial) { mutableStateOf(initial?.rights?.usageTerms.orEmpty()) }
    LaunchedEffect(uri, expected) {
        try {
            val result = withContext(Dispatchers.IO) {
                RegularJpegMetadata.inspect(context, uri, expected) { ensureActive() }
            }
            if (initial != null && initial.source != result.source) {
                edits = emptyMap()
                credit = ""
                terms = ""
                issue = "This source changed. Reopen the photo before selecting its metadata."
            } else inspected = result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            issue = error.message ?: "The photo metadata could not be inspected."
        }
    }
    val selected = edits.mapValues { it.value.trim() }.filterValues(String::isNotEmpty)
    val creditLine = credit.trim().takeIf(String::isNotEmpty)
    val usageTerms = terms.trim().takeIf(String::isNotEmpty)
    val creditValid = creditLine?.let { RegularJpegRights.validCredit(it) } != false
    val termsValid = usageTerms?.let { RegularJpegRights.validTerms(it) } != false
    val hasRights = creditLine != null || usageTerms != null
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
                    Text("EXIF fields use printable ASCII. Capture date uses camera time without a time zone.")
                    Text("Blank fields, GPS, serial numbers, maker notes and other metadata are omitted.")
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
                    Text("Credit and rights · IPTC Core in JPEG XMP", style = MaterialTheme.typography.titleSmall)
                    val sourceRights = current.rights
                    if (sourceRights != null) {
                        TextButton(onClick = {
                            credit = sourceRights.creditLine.orEmpty()
                            terms = sourceRights.usageTerms.orEmpty()
                        }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Use source credit and rights") }
                    } else if (current.rightsUnavailable) {
                        Text("The existing embedded credit and rights could not be read.")
                    }
                    OutlinedTextField(credit, { if (it.length <= RegularJpegRights.MAX_CREDIT) credit = it },
                        singleLine = true, isError = !creditValid, label = { Text("Credit line") },
                        supportingText = { sourceRights?.creditLine?.let { Text("Source · " + it) } },
                        modifier = Modifier.fillMaxWidth().testTag("regular-jpeg-xmp-credit"))
                    OutlinedTextField(terms, { if (it.length <= RegularJpegRights.MAX_TERMS) terms = it },
                        maxLines = 4, isError = !termsValid, label = { Text("Rights usage terms") },
                        supportingText = { sourceRights?.usageTerms?.let { Text("Source · " + it) } },
                        modifier = Modifier.fillMaxWidth().testTag("regular-jpeg-xmp-terms"))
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
                onClick = {
                    if (current != null && creditValid && termsValid) {
                        val rights = if (hasRights) RegularJpegRights(creditLine, usageTerms) else null
                        onApply(RegularJpegMetadata.Selection(current.source, selected, rights))
                    }
                },
                enabled = current != null && creditValid && termsValid && (selected.isNotEmpty() || hasRights) &&
                    selected.all { (field, value) -> field.valid(value) }
            ) { Text("Use selected metadata") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Back to export") } }
    )
}
