package com.greenezone.gzphotoeditor.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.EmbeddedCollageFile
import com.greenezone.gzphotoeditor.editor.LinkedCollageFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

internal sealed interface EmbeddedCollageAction : CollageFileAction {
    data object Open : EmbeddedCollageAction
    data class Save(val document: CollageDocument) : EmbeddedCollageAction
}

@Composable
internal fun EmbeddedCollageFileFlow(
    context: Context,
    action: EmbeddedCollageAction,
    ownsRequest: () -> Boolean,
    protectsDestination: (Uri, List<Uri>) -> Boolean,
    onOpened: (EmbeddedCollageFile.Staged) -> Boolean,
    onFinished: (String?) -> Unit
) {
    val owner by rememberUpdatedState(ownsRequest)
    val checkDestination by rememberUpdatedState(protectsDestination)
    val openDocument by rememberUpdatedState(onOpened)
    val finish by rememberUpdatedState(onFinished)
    val scope = rememberCoroutineScope()
    val prepared = remember { mutableStateOf<EmbeddedCollageFile.Export?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var writing by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose { prepared.value?.close() }
    }
    val choosePackage = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (!owner()) return@rememberLauncherForActivityResult
        if (uri == null || uri.scheme != "content") finish(null)
        else scope.launch {
            var opened: EmbeddedCollageFile.Staged? = null
            status = "Checking the collage and its original photos…"
            try {
                withContext(Dispatchers.IO) {
                    val stream = context.contentResolver.openInputStream(uri)
                        ?: throw IOException("The collage package could not be opened.")
                    opened = stream.use { EmbeddedCollageFile.open(context, it) { ensureActive() } }
                }
                if (owner() && openDocument(checkNotNull(opened))) opened = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (owner()) finish(failure.message ?: "The collage package could not be read.")
            } finally {
                opened?.close()
                status = null
            }
        }
    }
    val chooseDestination = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(LinkedCollageFile.MIME)) { uri ->
        if (!owner()) return@rememberLauncherForActivityResult
        val packageFile = prepared.value
        val capture = (action as? EmbeddedCollageAction.Save)?.document
        if (uri == null || packageFile == null || capture == null) finish(null)
        else scope.launch {
            writing = true
            status = "Writing the collage package…"
            try {
                withContext(Dispatchers.IO) {
                    val originals = capture.photos.map { Uri.parse(it.uri) }
                    if (checkDestination(uri, originals)) throw IOException("Choose a destination outside the original photos.")
                    packageFile.write(context, uri) { ensureActive() }
                }
                if (owner()) finish("Collage package saved")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (owner()) finish(failure.message ?: "The collage package could not be saved.")
            } finally {
                packageFile.close()
                writing = false
                status = null
            }
        }
    }

    LaunchedEffect(action) {
        var created: EmbeddedCollageFile.Export? = null
        try {
            when (action) {
                EmbeddedCollageAction.Open -> choosePackage.launch(arrayOf(LinkedCollageFile.MIME))
                is EmbeddedCollageAction.Save -> {
                    status = "Preparing the collage and its original photos…"
                    withContext(Dispatchers.IO) {
                        created = EmbeddedCollageFile.create(context, action.document) { ensureActive() }
                    }
                    if (owner()) {
                        prepared.value = created
                        created = null
                        status = null
                        chooseDestination.launch("GZEditorPro_Collage.gzcollagepack")
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (owner()) finish(failure.message ?: "The collage package action could not start.")
        } finally {
            created?.close()
            status = null
        }
    }

    status?.let { message ->
        AlertDialog(onDismissRequest = { if (!writing) finish(null) },
            title = { Text("Collage with originals") },
            text = { Text(message) },
            confirmButton = {
                if (!writing) TextButton(onClick = { finish(null) }) { Text("Cancel") }
            })
    }
}
