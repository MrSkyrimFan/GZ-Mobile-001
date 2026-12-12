package com.greenezone.gzphotoeditor.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import com.greenezone.gzphotoeditor.editor.RegularBundledTypeface
import com.greenezone.gzphotoeditor.editor.TextFont
import com.greenezone.gzphotoeditor.editor.RegularPortablePhotoFile
import com.greenezone.gzphotoeditor.editor.RegularPortablePhotoRecipe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface RegularPhotoPackageAction {
    data object Open : RegularPhotoPackageAction
    data class Save(val original: Uri, val recipe: RegularPortablePhotoRecipe,
        val expectedOriginal: RegularPortablePhotoFile.Fingerprint, val withOriginal: Boolean) : RegularPhotoPackageAction
}

internal data class RegularPhotoPackageTransfer(
    val token: WorkspaceOperationToken, val action: RegularPhotoPackageAction
)

private sealed interface RegularPackageRelink {
    val archive: Uri

    data class Single(override val archive: Uri, val expected: RegularPortablePhotoFile.LinkedOriginal) : RegularPackageRelink
    data class Managed(override val archive: Uri, val expected: RegularPortablePhotoFile.LinkedManagedOriginals) : RegularPackageRelink
}

internal val LocalPhotoPackageFontVerifier = staticCompositionLocalOf<(TextFont, Boolean, Boolean) -> Unit> {
    RegularBundledTypeface::verify
}

@Composable
internal fun RegularPhotoPackageFlow(context: Context, action: RegularPhotoPackageAction,
    owns: () -> Boolean, onOpen: (RegularPortablePhotoFile.Imported) -> Boolean, onFinish: (String?) -> Unit) {
    val scope = rememberCoroutineScope()
    val isCurrent by rememberUpdatedState(owns)
    val accept by rememberUpdatedState(onOpen)
    val finish by rememberUpdatedState(onFinish)
    val verifyTypeface = LocalPhotoPackageFontVerifier.current
    var staged by remember { mutableStateOf<RegularPortablePhotoFile.Export?>(null) }
    var pendingPicker by remember { mutableStateOf(false) }
    var reading by remember { mutableStateOf(false) }
    var writing by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf<String?>(null) }

    var relink by remember { mutableStateOf<RegularPackageRelink?>(null) }
    var relinkIssue by remember { mutableStateOf<String?>(null) }

    fun readPackage(archive: Uri, selection: List<Uri> = emptyList(), target: RegularPackageRelink? = null) {
        reading = true
        scope.launch {
            var ownership: RegularPortablePhotoFile.Imported? = null
            try {
                withContext(Dispatchers.IO) {
                    ownership = when (target) {
                        null -> RegularPortablePhotoFile.open(context, archive, verifyTypeface) { ensureActive() }
                        is RegularPackageRelink.Single ->
                            RegularPortablePhotoFile.openLinked(context, archive, selection.single(), target.expected) {
                                ensureActive()
                            }
                        is RegularPackageRelink.Managed ->
                            RegularPortablePhotoFile.openLinkedManaged(context, archive, selection, target.expected) {
                                ensureActive()
                            }
                    }
                }
                val prepared = checkNotNull(ownership)
                if (isCurrent() && accept(prepared)) ownership = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (needed: RegularPortablePhotoFile.LinkedOriginalRequired) {
                if (isCurrent()) relink = RegularPackageRelink.Single(archive, needed.link)
            } catch (needed: RegularPortablePhotoFile.LinkedManagedOriginalsRequired) {
                if (isCurrent()) relink = RegularPackageRelink.Managed(archive, needed.link)
            } catch (unavailable: RegularPortablePhotoRecipe.UnavailableBundledFont) {
                if (isCurrent()) finish(unavailable.message)
            } catch (unavailable: RegularPortablePhotoFile.LinkedPackageUnavailable) {
                if (isCurrent()) finish(unavailable.message)
            } catch (_: RegularPortablePhotoFile.LinkedPackageChanged) {
                if (isCurrent()) finish("The photo package changed. Open it again.")
            } catch (_: RegularPortablePhotoFile.LinkedOriginalMismatch) {
                if (isCurrent()) relinkIssue = "That file does not match this photo package's original."
            } catch (_: RegularPortablePhotoFile.LinkedManagedOriginalsMismatch) {
                if (isCurrent()) relinkIssue = "The selected photos do not match all of the package's originals."
            } catch (_: Exception) {
                if (isCurrent()) {
                    if (target == null) finish("This photo package could not be opened. Your current edits are unchanged.")
                    else relinkIssue = "Could not verify and retain the originals. Choose the exact photos or cancel."
                }
            } finally {
                ownership?.let { pending -> withContext(Dispatchers.IO + NonCancellable) { pending.close() } }
                reading = false
            }
        }
    }

    val input = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (!isCurrent() || !pendingPicker || reading || relink != null) return@rememberLauncherForActivityResult
        pendingPicker = false
        if (uri == null) finish(null) else readPackage(uri)
    }
    val original = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val target = relink as? RegularPackageRelink.Single ?: return@rememberLauncherForActivityResult
        if (!isCurrent() || !pendingPicker || reading) return@rememberLauncherForActivityResult
        pendingPicker = false
        if (uri != null) readPackage(target.archive, listOf(uri), target)
    }
    val originals = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { selected ->
        val target = relink as? RegularPackageRelink.Managed ?: return@rememberLauncherForActivityResult
        if (!isCurrent() || !pendingPicker || reading) return@rememberLauncherForActivityResult
        pendingPicker = false
        if (selected.isNotEmpty()) readPackage(target.archive, selected, target)
    }
    val output = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(RegularPortablePhotoFile.MIME)) { uri ->
        if (!isCurrent() || !pendingPicker || writing) return@rememberLauncherForActivityResult
        pendingPicker = false
        val prepared = staged
        if (uri == null || prepared == null) {
            finish(null)
            return@rememberLauncherForActivityResult
        }
        writing = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { prepared.write(context, uri) { ensureActive() } }
                if (isCurrent()) finish("Photo package saved")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (isCurrent()) issue = failure.message ?: "The photo package could not be saved."
            } finally { writing = false }
        }
    }

    fun chooseDestination() {
        if (!isCurrent() || pendingPicker || writing || staged == null) return
        pendingPicker = true
        issue = null
        try {
            output.launch("GZEditorPro_Photo.gzphotopack")
        } catch (_: Exception) {
            pendingPicker = false
            issue = "Could not open a new destination for this photo package."
        }
    }

    LaunchedEffect(action) {
        var ownership: RegularPortablePhotoFile.Export? = null
        try {
            when (action) {
                RegularPhotoPackageAction.Open -> {
                    pendingPicker = true
                    input.launch(arrayOf(RegularPortablePhotoFile.MIME))
                }
                is RegularPhotoPackageAction.Save -> {
                    val prepared = withContext(Dispatchers.IO) {
                        RegularPortablePhotoFile.create(context, action.original, action.recipe,
                            action.expectedOriginal, action.withOriginal) { ensureActive() }.also { ownership = it }
                    }
                    if (isCurrent()) {
                        staged = prepared
                        chooseDestination()
                        awaitCancellation()
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (isCurrent()) finish(failure.message ?: "The photo package could not be prepared.")
        } finally {
            ownership?.let { pending -> withContext(Dispatchers.IO + NonCancellable) { pending.close() } }
        }
    }
    val error = issue
    if (error != null) {
        AlertDialog(onDismissRequest = { if (isCurrent()) finish(null) },
            title = { Text("Photo package could not be saved") }, text = { Text(error) },
            confirmButton = { TextButton(onClick = ::chooseDestination) { Text("Choose another destination") } },
            dismissButton = { TextButton(onClick = { if (isCurrent()) finish(null) }) { Text("Cancel") } })
    } else if (reading || writing || action is RegularPhotoPackageAction.Save && staged == null) {
        AlertDialog(onDismissRequest = {}, title = {
            Text(if (writing) "Saving photo package…" else "Checking photo package and original…")
        }, confirmButton = {}, dismissButton = {
            if (!writing) TextButton(onClick = { if (isCurrent()) finish(null) }) { Text("Cancel") }
        })
    } else if (relink != null && !pendingPicker) {
        val target = relink
        val managed = target as? RegularPackageRelink.Managed
        val message = if (managed == null) {
            "Choose the exact original photo. A verified private copy will keep these edits usable after reopening."
        } else {
            "Select all ${managed.expected.originals.size} original photos. The package includes the merged photo, " +
                "and verified private copies preserve the original inputs for later edits."
        }
        AlertDialog(onDismissRequest = { if (isCurrent()) finish(null) },
            title = { Text(if (managed == null) "Original photo needed" else "Original photos needed") },
            text = { Text(relinkIssue ?: message) },
            confirmButton = {
                TextButton(onClick = {
                    if (isCurrent() && !pendingPicker) {
                        pendingPicker = true
                        relinkIssue = null
                        try {
                            val types = arrayOf("image/*", "application/octet-stream")
                            if (managed == null) original.launch(types) else originals.launch(types)
                        } catch (_: Exception) {
                            pendingPicker = false
                            relinkIssue = "Could not open the original photo picker."
                        }
                    }
                }) { Text(if (managed == null) "Choose original…" else "Choose originals…") }
            },
            dismissButton = { TextButton(onClick = { if (isCurrent()) finish(null) }) { Text("Cancel") } })
    }
}

@Composable
internal fun RegularPhotoPackageChoices(
    canSave: Boolean, onOpen: () -> Unit, onSave: (withOriginal: Boolean) -> Unit, onDismiss: () -> Unit
) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Photo packages") },
        text = {
            Column(Modifier.fillMaxWidth()) {
                TextButton(onClick = onOpen, modifier = Modifier.fillMaxWidth()) { Text("Open photo package…") }
                TextButton(onClick = { onSave(true) }, enabled = canSave, modifier = Modifier.fillMaxWidth()) {
                    Text("Save photo package with original…")
                }
                TextButton(onClick = { onSave(false) }, enabled = canSave, modifier = Modifier.fillMaxWidth()) {
                    Text("Save photo package without original…")
                }
            }
        }, confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}
