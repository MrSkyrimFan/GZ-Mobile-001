package com.greenezone.gzphotoeditor.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.LinkedGifPhotosFile
import com.greenezone.gzphotoeditor.editor.LinkedGifVideoFile
import com.greenezone.gzphotoeditor.editor.WorkspaceOperationToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

internal data class LinkedGifFileTransfer(val token: WorkspaceOperationToken, val action: LinkedGifVideoAction)

internal sealed interface LinkedGifVideoAction {
    data object Open : LinkedGifVideoAction
    data class Save(val document: GifDocument) : LinkedGifVideoAction
}

@Composable
internal fun LinkedGifVideoFileFlow(
    context: Context,
    action: LinkedGifVideoAction,
    owns: () -> Boolean,
    onOpen: (GifDocument) -> Unit,
    onFinish: (String?) -> Unit
) {
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(owns)
    val finish by rememberUpdatedState(onFinish)
    val adopt by rememberUpdatedState(onOpen)
    var capture by remember { mutableStateOf<((Context, Uri, () -> Unit) -> Unit)?>(null) }
    var photos by remember { mutableStateOf<LinkedGifPhotosFile.Opened?>(null) }
    var matchingPhotos by remember { mutableStateOf<Map<String, Uri>>(emptyMap()) }
    var opened by remember { mutableStateOf<GifDocument?>(null) }
    var matching by remember { mutableStateOf<GifDocument?>(null) }
    var findingMedia by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var issue by remember { mutableStateOf<String?>(null) }
    var writing by remember { mutableStateOf(false) }

    val chooseFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (!current()) return@rememberLauncherForActivityResult
        if (uri == null || uri.scheme != "content") {
            finish(null)
        } else scope.launch {
            status = "Reading the linked GIF timeline…"
            try {
                val (videoRecipe, photoRecipe) = withContext(Dispatchers.IO) {
                    val input = context.contentResolver.openInputStream(uri)
                        ?: throw IOException("The linked file could not be opened.")
                    input.buffered().use {
                        if (LinkedGifPhotosFile.hasPhotoHeader(it)) null to LinkedGifPhotosFile.open(it) { ensureActive() }
                        else LinkedGifVideoFile.open(it) { ensureActive() } to null
                    }
                }
                if (current()) {
                    opened = videoRecipe
                    photos = photoRecipe
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (current()) finish(failure.message ?: "The linked GIF project could not be read.")
            } finally {
                status = null
            }
        }
    }
    val chooseOriginal = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val archive = opened
        findingMedia = false
        if (uri == null || archive == null || !current()) return@rememberLauncherForActivityResult
        scope.launch {
            status = "Checking the original source…"
            issue = null
            matching = null
            try {
                val result = withContext(Dispatchers.IO) {
                    LinkedGifVideoFile.matching(context, archive, uri) { ensureActive() }
                }
                if (current()) matching = result
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (current()) issue = "Choose the file with the matching original bytes and timing."
            } finally {
                status = null
            }
        }
    }
    val choosePhotos = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { selected ->
        val archive = photos
        findingMedia = false
        if (selected.isEmpty() || archive == null || !current()) return@rememberLauncherForActivityResult
        scope.launch {
            status = "Checking the original photos…"
            issue = null
            try {
                val found = withContext(Dispatchers.IO) {
                    LinkedGifPhotosFile.match(context, archive, selected) { ensureActive() }
                }
                if (current()) {
                    matchingPhotos = matchingPhotos + found
                    if (found.isEmpty()) issue = "No selected photos match the original bytes."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (current()) issue = failure.message ?: "The originals could not be checked."
            } finally {
                status = null
            }
        }
    }
    val destination = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(LinkedGifVideoFile.MIME)) { uri ->
        if (!current()) return@rememberLauncherForActivityResult
        val file = capture
        val saved = action as? LinkedGifVideoAction.Save
        if (uri == null || file == null || saved == null) finish(null)
        else scope.launch {
            writing = true
            status = "Writing the linked GIF project…"
            try {
                if (uri.toString() == saved.document.video?.uri) throw IOException("Choose a file outside the original media.")
                withContext(Dispatchers.IO) { file(context, uri) { ensureActive() } }
                if (current()) finish("Linked GIF project saved")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (current()) finish(failure.message ?: "The linked GIF project could not be saved.")
            } finally {
                status = null
                writing = false
            }
        }
    }

    LaunchedEffect(action) {
        try {
            when (action) {
                LinkedGifVideoAction.Open -> chooseFile.launch(arrayOf(LinkedGifVideoFile.MIME))
                is LinkedGifVideoAction.Save -> {
                    status = "Verifying the original source…"
                    capture = withContext(Dispatchers.IO) {
                        val captured: (Context, Uri, () -> Unit) -> Unit = if (action.document.video == null) {
                            LinkedGifPhotosFile.create(context, action.document) { ensureActive() }::write
                        } else {
                            LinkedGifVideoFile.create(context, action.document) { ensureActive() }::copyTo
                        }
                        captured
                    }
                    status = null
                    if (current()) destination.launch("GZEditorPro_GIF.gzgiflink")
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (current()) finish(failure.message ?: "Could not start the linked GIF project action.")
        } finally {
            status = null
        }
    }

    val archivedClip = opened?.video
    val photoRecipe = photos
    if (photoRecipe != null) {
        LinkedGifPhotosRelinkDialog(photoRecipe.originals.size, matchingPhotos.size, findingMedia, status, issue,
            onChoose = {
                findingMedia = true
                issue = null
                try {
                    choosePhotos.launch(arrayOf("image/*"))
                } catch (_: Exception) {
                    findingMedia = false
                    issue = "Could not open the original photos picker."
                }
            }, onOpen = {
                val selected = matchingPhotos
                scope.launch {
                    status = "Verifying the matched photos…"
                    issue = null
                    try {
                        val authorized = withContext(Dispatchers.IO) {
                            LinkedGifPhotosFile.resolve(context, photoRecipe, selected) { ensureActive() }
                        }
                        if (current()) adopt(authorized)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        if (current()) issue = "An original photo changed. Choose the matching photos again."
                    } finally {
                        status = null
                    }
                }
            }, onCancel = { finish(null) })
    } else if (archivedClip != null) {
        AlertDialog(
            onDismissRequest = { if (!findingMedia) finish(null) },
            title = { Text("Relink original media") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(if (archivedClip.isGif) "Choose the matching original GIF." else "Choose the matching original video.")
                    TextButton(enabled = status == null && !findingMedia, onClick = {
                        findingMedia = true
                        issue = null
                        try {
                            chooseOriginal.launch(arrayOf(if (archivedClip.isGif) "image/gif" else "video/*"))
                        } catch (_: Exception) {
                            findingMedia = false
                            issue = "Could not open the original media picker."
                        }
                    }) { Text(if (matching == null) "Choose original…" else "Change original…") }
                    status?.let { Text(it) }
                    issue?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(enabled = matching != null && status == null && !findingMedia,
                    onClick = { matching?.let(adopt) }) { Text("Open linked GIF project") }
            },
            dismissButton = { TextButton(enabled = !findingMedia, onClick = { finish(null) }) { Text("Cancel") } })
    } else {
        status?.let { message ->
            AlertDialog(onDismissRequest = { if (!writing) finish(null) },
                title = { Text("Linked GIF project") },
                text = { Text(message) },
                confirmButton = { if (!writing) TextButton(onClick = { finish(null) }) { Text("Cancel") } })
        }
    }
}

@Composable
private fun LinkedGifPhotosRelinkDialog(
    total: Int, matched: Int, choosing: Boolean, status: String?, issue: String?,
    onChoose: () -> Unit, onOpen: () -> Unit, onCancel: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (!choosing) onCancel() },
        title = { Text("Relink original photos") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Select the original photos in any order. Repeated frames share one source.")
                Text("$matched of $total originals matched")
                TextButton(enabled = status == null && !choosing, onClick = onChoose) { Text("Choose original photos…") }
                status?.let { Text(it) }
                issue?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = matched == total && status == null && !choosing, onClick = onOpen) {
                Text("Open linked GIF project")
            }
        },
        dismissButton = { TextButton(enabled = !choosing, onClick = onCancel) { Text("Cancel") } })
}
