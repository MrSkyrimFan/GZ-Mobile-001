package com.greenezone.gzphotoeditor.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.LinkedCollageFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

internal sealed interface LinkedCollageAction {
    data object Open : LinkedCollageAction
    data class Save(val document: CollageDocument) : LinkedCollageAction
}

@Composable
internal fun LinkedCollageFileFlow(
    context: Context,
    action: LinkedCollageAction,
    ownsRequest: () -> Boolean,
    protectsDestination: (Uri, List<Uri>) -> Boolean,
    onOpened: (CollageDocument) -> Unit,
    onFinished: (String?) -> Unit
) {
    val scope = rememberCoroutineScope()
    val currentOwner by rememberUpdatedState(ownsRequest)
    val finish by rememberUpdatedState(onFinished)
    val openDocument by rememberUpdatedState(onOpened)
    val validateDestination by rememberUpdatedState(protectsDestination)
    var payload by remember { mutableStateOf<ByteArray?>(null) }
    var archive by remember { mutableStateOf<LinkedCollageFile.Opened?>(null) }
    var sources by remember { mutableStateOf<Map<String, Uri>>(emptyMap()) }
    var requested by remember { mutableStateOf<LinkedCollageFile.Link?>(null) }
    var working by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    val openArchive = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (!currentOwner()) return@rememberLauncherForActivityResult
        if (uri == null) {
            finish(null)
        } else scope.launch {
            working = "Reading linked collage…"
            try {
                val decoded = withContext(Dispatchers.IO) {
                    val stream = context.contentResolver.openInputStream(uri)
                        ?: throw IOException("The linked collage file could not be opened.")
                    stream.use { LinkedCollageFile.open(context, it) { ensureActive() } }
                }
                if (currentOwner()) archive = decoded
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (currentOwner()) finish(failure.message ?: "The linked collage could not be read.")
            } finally {
                working = null
            }
        }
    }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(LinkedCollageFile.MIME)) { uri ->
        if (!currentOwner()) return@rememberLauncherForActivityResult
        val writing = action as? LinkedCollageAction.Save
        val document = payload
        if (uri == null || writing == null || document == null) finish(null)
        else scope.launch {
            working = "Writing linked collage…"
            try {
                withContext(Dispatchers.IO) {
                    val originals = writing.document.photos.map { Uri.parse(it.uri) }
                    if (validateDestination(uri, originals)) throw IOException("Choose a destination outside the original photos.")
                    LinkedCollageFile.writeFresh(context, uri, document) { ensureActive() }
                }
                if (currentOwner()) finish("Linked collage file saved")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (currentOwner()) finish(failure.message ?: "The linked collage file could not be saved.")
            } finally {
                working = null
            }
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val expected = requested
        requested = null
        if (uri == null || expected == null || !currentOwner()) return@rememberLauncherForActivityResult
        scope.launch {
            working = "Checking original photo…"
            error = null
            try {
                withContext(Dispatchers.IO) { LinkedCollageFile.verifyPhoto(context, uri, expected.expected) { ensureActive() } }
                if (currentOwner()) sources = sources + (expected.key to uri)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (currentOwner()) error = "Choose the original photo with the matching bytes."
            } finally {
                working = null
            }
        }
    }
    LaunchedEffect(action) {
        try {
            when (action) {
                LinkedCollageAction.Open -> openArchive.launch(arrayOf(LinkedCollageFile.MIME))
                is LinkedCollageAction.Save -> {
                    working = "Checking originals for linked collage…"
                    try {
                        payload = withContext(Dispatchers.IO) {
                            LinkedCollageFile.create(context, action.document) { ensureActive() }
                        }
                    } finally {
                        working = null
                    }
                    if (currentOwner()) create.launch("GZEditorPro_Collage.gzcollage")
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (currentOwner()) finish(failure.message ?: "Could not start the linked collage action.")
        }
    }

    val opened = archive
    if (opened != null) {
        val ready = sources.size == opened.links.size
        AlertDialog(
            onDismissRequest = { if (working == null && requested == null) finish(null) },
            title = { Text("Relink original photos") },
            text = {
                Column(Modifier.heightIn(max = 310.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("Choose the matching original photos to open the editable collage.")
                    for ((index, link) in opened.links.withIndex()) {
                        val size = link.expected.size
                        Text("Photo ${index + 1} · ${size.width} × ${size.height} · ${link.tileCount} " +
                            if (link.tileCount == 1) "tile" else "tiles")
                        TextButton(enabled = working == null && requested == null, onClick = {
                            error = null
                            requested = link
                            try {
                                pick.launch(arrayOf("image/*"))
                            } catch (_: Exception) {
                                requested = null
                                error = "Could not open the photo picker."
                            }
                        }) {
                            Text(if (link.key in sources) "Change photo ${index + 1}…" else "Choose original ${index + 1}…")
                        }
                    }
                    working?.let { Text(it) }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(enabled = ready && working == null && requested == null, onClick = {
                val chosen = sources
                scope.launch {
                    working = "Verifying linked original photos…"
                    error = null
                    val acquired = mutableListOf<Uri>()
                    var adopted = false
                    try {
                        val document = withContext(Dispatchers.IO) {
                            val resolver = context.contentResolver
                            val resolved = LinkedCollageFile.resolved(context, opened, chosen) { ensureActive() }
                            for (uri in chosen.values.toSet()) {
                                ensureActive()
                                if (DocumentsContract.isDocumentUri(context, uri) &&
                                    resolver.persistedUriPermissions.none { it.isReadPermission && it.uri == uri }) {
                                    resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    acquired += uri
                                }
                            }
                            resolved
                        }
                        if (currentOwner()) {
                            openDocument(document)
                            adopted = true
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        if (currentOwner()) error = "An original photo changed or could not be kept available. Choose it again."
                    } finally {
                        if (!adopted) acquired.forEach { uri ->
                            try {
                                context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            } catch (_: SecurityException) { }
                        }
                        working = null
                    }
                }
            }) { Text("Open linked collage") } },
            dismissButton = { TextButton(enabled = working == null && requested == null,
                onClick = { finish(null) }) { Text("Cancel") } }
        )
    } else {
        working?.let { status ->
            AlertDialog(onDismissRequest = {}, title = { Text("Linked collage") },
                text = { Text(status) }, confirmButton = {})
        }
    }
}
