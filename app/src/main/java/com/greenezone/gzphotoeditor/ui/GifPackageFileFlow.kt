package com.greenezone.gzphotoeditor.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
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
import com.greenezone.gzphotoeditor.editor.EmbeddedGifFile
import com.greenezone.gzphotoeditor.editor.GifDocument
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface GifPackageAction {
    data object Open : GifPackageAction
    data class Save(val document: GifDocument) : GifPackageAction
}

internal data class GifPackageTransfer(val token: WorkspaceOperationToken, val action: GifPackageAction)

@Composable
internal fun GifPackageFileFlow(context: Context, action: GifPackageAction, owns: () -> Boolean,
    onOpen: (Uri) -> Unit, onFinish: (String?) -> Unit) {
    val scope = rememberCoroutineScope()
    val currentOwner by rememberUpdatedState(owns)
    val openResult by rememberUpdatedState(onOpen)
    val finish by rememberUpdatedState(onFinish)
    var packageFile by remember { mutableStateOf<EmbeddedGifFile.Export?>(null) }
    var copying by remember { mutableStateOf(false) }
    var awaitingDestination by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf<String?>(null) }

    val input = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (currentOwner()) {
            if (uri == null) finish(null) else openResult(uri)
        }
    }
    val output = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(EmbeddedGifFile.MIME)) { uri ->
        if (!currentOwner() || !awaitingDestination || copying) return@rememberLauncherForActivityResult
        awaitingDestination = false
        val file = packageFile
        if (uri == null || file == null) {
            finish(null)
            return@rememberLauncherForActivityResult
        }
        copying = true
        issue = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) { file.write(context, uri) { ensureActive() } }
                if (currentOwner()) finish("GIF package saved")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (currentOwner()) issue = failure.message ?: "The GIF package could not be saved."
            } finally { copying = false }
        }
    }

    fun chooseDestination() {
        if (!currentOwner() || packageFile == null || awaitingDestination || copying) return
        awaitingDestination = true
        issue = null
        try {
            output.launch("GZEditorPro_GIF.gzgifpack")
        } catch (_: Exception) {
            awaitingDestination = false
            issue = "A new destination could not be opened."
        }
    }

    LaunchedEffect(action) {
        var owned: EmbeddedGifFile.Export? = null
        try {
            when (action) {
                GifPackageAction.Open -> input.launch(arrayOf(EmbeddedGifFile.MIME))
                is GifPackageAction.Save -> {
                    val prepared = withContext(Dispatchers.IO) {
                        EmbeddedGifFile.create(context, action.document) { ensureActive() }.also { owned = it }
                    }
                    if (currentOwner()) {
                        packageFile = prepared
                        chooseDestination()
                        awaitCancellation()
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (currentOwner()) finish(failure.message ?: "The GIF package could not be accessed.")
        } finally {
            owned?.let { staged -> withContext(Dispatchers.IO + NonCancellable) { staged.close() } }
        }
    }

    if (action is GifPackageAction.Save) {
        val error = issue
        if (error != null) {
            AlertDialog(onDismissRequest = { if (currentOwner()) finish(null) },
                title = { Text("GIF package could not be saved") }, text = { Text(error) },
                confirmButton = {
                    TextButton(onClick = ::chooseDestination) { Text("Choose another destination") }
                },
                dismissButton = { TextButton(onClick = { if (currentOwner()) finish(null) }) { Text("Cancel") } })
        } else if (packageFile == null || copying) {
            AlertDialog(onDismissRequest = {}, title = {
                Text(if (copying) "Saving GIF package…" else "Checking the original media…")
            }, confirmButton = {}, dismissButton = {
                if (!copying) TextButton(onClick = { if (currentOwner()) finish(null) }) { Text("Cancel") }
            })
        }
    }
}

/** Staged sources become owned only after the visible workspace accepts the replacement. */
internal suspend fun adoptGifPackage(context: Context, uri: Uri, commit: (GifDocument) -> Boolean) {
    require(uri.scheme == "content" && uri.authority?.isNotBlank() == true)
    var published: EmbeddedGifFile.Published? = null
    try {
        withContext(Dispatchers.IO) {
            val file = context.contentResolver.openInputStream(uri)
                ?: throw java.io.IOException("The GIF package could not be read.")
            published = file.use { input ->
                EmbeddedGifFile.open(context, input) { ensureActive() }.use { staged ->
                    staged.publish(context) { ensureActive() }
                }
            }
        }
        val accepted = checkNotNull(published)
        if (commit(accepted.document)) accepted.adopted()
    } finally {
        published?.let { returned ->
            withContext(Dispatchers.IO + NonCancellable) { returned.discardUnadopted() }
        }
    }
}
