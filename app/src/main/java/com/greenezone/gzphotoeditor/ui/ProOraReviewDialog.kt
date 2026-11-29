package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.ProLayeredFormat
import com.greenezone.gzphotoeditor.editor.ProOraRecordNote

@Composable
internal fun ProOraReviewDialog(
    title: String,
    warning: String,
    notes: List<ProOraRecordNote>,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    cancelLabel: String? = "Cancel",
    failure: String? = null,
    busy: Boolean = false,
    format: ProLayeredFormat = ProLayeredFormat.OPEN_RASTER
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(when (format) {
            ProLayeredFormat.OPEN_RASTER -> "pro-openraster-review"
            ProLayeredFormat.PSD -> "pro-psd-review"
            ProLayeredFormat.EMBEDDED_PRO -> "pro-project-package-review"
            ProLayeredFormat.LINKED_PRO -> "pro-linked-project-review"
        }),
        title = { Text(title) },
        text = {
            Column(
                Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                Text(warning)
                failure?.let { Text(it) }
                notes.forEach { note -> Text(note.recordName + " — " + note.detail) }
            }
        },
        confirmButton = { TextButton(onClick = onConfirm, enabled = !busy) { Text(confirmLabel) } },
        dismissButton = { if (cancelLabel != null) TextButton(onClick = onDismiss, enabled = !busy) { Text(cancelLabel) } }
    )
}
