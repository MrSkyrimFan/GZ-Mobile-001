package com.greenezone.gzphotoeditor.ui

import android.content.Intent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.ProLayeredFormat

/**
 * Use a stable key for the operation so recreation can receive Android's delayed
 * result. A retry uses a new key and cannot consume a result from the old picker.
 */
@Composable
internal fun RecoverableExportPicker(
    pending: PendingExport?,
    launchId: String?,
    onLaunch: (String) -> Unit,
    onLaunchFailed: (PendingExport, Exception) -> Unit,
    onResult: (PendingExport, ActivityResult) -> Unit
) {
    val registry = LocalActivityResultRegistryOwner.current?.activityResultRegistry
    val latestLaunch by rememberUpdatedState(onLaunch)
    val latestFailure by rememberUpdatedState(onLaunchFailed)
    val latestResult by rememberUpdatedState(onResult)
    val picking = pending?.takeIf { it.phase == PendingExportPhase.PICKING }
    var launcher by remember(registry, picking?.id) {
        mutableStateOf<ActivityResultLauncher<Intent>?>(null)
    }
    DisposableEffect(registry, picking?.id) {
        if (registry == null || picking == null) return@DisposableEffect onDispose {}
        val registration = registry.register("gz-export:" + picking.id,
            ActivityResultContracts.StartActivityForResult()) { latestResult(picking, it) }
        launcher = registration
        onDispose { registration.unregister() }
    }
    // Video GIF can finish staging after its stable result key is registered.
    LaunchedEffect(launcher, launchId, picking?.id) {
        val request = picking ?: return@LaunchedEffect
        val registration = launcher ?: return@LaunchedEffect
        if (request.id != launchId) return@LaunchedEffect
        latestLaunch(request.id)
        try {
            registration.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = request.mime
                putExtra(Intent.EXTRA_TITLE, request.filename)
            })
        } catch (error: Exception) {
            latestFailure(request, error)
        }
    }
}

private fun earlierProExportHint(request: PendingExport): String? {
    if (request.workspace != ExportWorkspace.PRO) return null
    val layered = ProLayeredFormat.fromMime(request.mime)
    val description = if (layered != null) {
        (layered.label to layered.filename).takeIf { (_, name) -> request.filename == name }
    } else {
        ImageExportFormat.entries.mapNotNull { format ->
            val name = "GZEditorPro_Pro.${format.extension}"
            if (request.mime == format.mime && request.filename == name) {
                format.label.substringBefore(" · ") to name
            } else null
        }.distinct().singleOrNull()
    }
    return description?.let { (label, name) ->
        "Earlier Pro export request: $label\nSuggested name: $name"
    } ?: "This choice concerns an earlier Pro export request."
}

@Composable
internal fun RecoverableExportDialog(
    request: PendingExport,
    onRetry: () -> Unit,
    onDiscard: () -> Unit,
    onDismiss: () -> Unit,
    unavailable: String? = null,
    failure: String? = null,
    modifier: Modifier = Modifier
) {
    val message = unavailable ?: when (request.phase) {
        PendingExportPhase.COPYING, PendingExportPhase.DESTINATION_UNCERTAIN ->
            "The previous destination may contain an incomplete or already finished file. Choose a new destination to retry with the saved edits."
        else -> "Your export settings and edits were kept. Choose a destination to try again."
    }
    val status = if (failure == null) message else failure + "\n\n" + message
    val hint = earlierProExportHint(request)
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier,
        title = { Text(if (unavailable == null) "Resume export" else "Export recovery unavailable") },
        text = {
            if (hint == null) {
                Text(status)
            } else {
                val body = "$status\n\n$hint"
                val scroll = remember(body) { ScrollState(0) }
                Box(Modifier.verticalScroll(scroll)) { Text(body) }
            }
        },
        confirmButton = {
            if (unavailable == null) TextButton(onClick = onRetry) { Text("Retry export") }
        },
        dismissButton = { TextButton(onClick = onDiscard) { Text("Discard request") } }
    )
}
