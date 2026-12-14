package com.greenezone.gzphotoeditor.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.Look
import com.greenezone.gzphotoeditor.editor.RegularLookFile
import com.greenezone.gzphotoeditor.editor.SavedLooks
import com.greenezone.gzphotoeditor.editor.VerifiedNewDocument
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

private data class LookFileExport(val bytes: ByteArray, val original: Uri?)

@Composable
internal fun RegularLookFilesDialog(
    saved: List<Look>, original: Uri?, onLibraryChanged: () -> Unit, onClose: () -> Unit,
    savedLookRevision: Long = SavedLooks.revisions.value
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selected by remember(saved) { mutableStateOf<Look?>(null) }
    var pendingExport by remember { mutableStateOf<LookFileExport?>(null) }
    var pendingImport by remember { mutableStateOf(false) }
    var incoming by remember { mutableStateOf<Look?>(null) }
    var name by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    fun isBusy(): Boolean = working || pendingExport != null || pendingImport
    val busy = isBusy()

    fun operate(action: suspend () -> Unit) {
        if (working) return
        working = true
        status = null
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                status = error.message ?: "The look file could not be processed."
            } finally {
                working = false
            }
        }
    }

    val chooseImport = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val accepted = pendingImport
        pendingImport = false
        if (accepted && uri != null) operate {
            require(uri.scheme == "content")
            val pending = currentCoroutineContext()
            val look = runInterruptible(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    RegularLookFile.decode(stream) { pending.ensureActive() }
                } ?: throw IOException("The look file could not be opened.")
            }
            pending.ensureActive()
            name = look.name
            incoming = look
        }
    }
    val chooseExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(RegularLookFile.MIME)) { uri ->
        val recipe = pendingExport
        pendingExport = null
        if (recipe != null && uri != null) operate {
            withContext(Dispatchers.IO) {
                val worker = currentCoroutineContext()
                val sha = RegularLookFile.digest(recipe.bytes).joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
                val protected = listOfNotNull(recipe.original, original).filter { it.scheme == "content" }
                VerifiedNewDocument.write(
                    context, uri, "look file", recipe.bytes.size.toLong(), sha, { recipe.bytes.inputStream() },
                    { worker.ensureActive() }, protected
                )
            }
            currentCoroutineContext().ensureActive()
            status = "Saved look file verified."
        }
    }

    val review = incoming
    AlertDialog(
        onDismissRequest = { if (!isBusy()) { if (incoming == null) onClose() else incoming = null } },
        title = { Text(if (review == null) "Saved look files" else "Review imported look") },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text("Look files carry global adjustments and curves. Applying a look is a separate action.")
                if (review == null) {
                    TextButton(onClick = {
                        if (isBusy() || incoming != null) return@TextButton
                        status = null
                        pendingImport = true
                        try {
                            chooseImport.launch(arrayOf("*/*"))
                        } catch (error: RuntimeException) {
                            pendingImport = false
                            status = error.message ?: "The look file picker could not open."
                        }
                    }, enabled = !busy, modifier = Modifier.testTag("regular-look-file-import")) {
                        Text("Import look file…")
                    }
                    saved.forEach { look ->
                        FilterChip(selected = selected == look, onClick = { selected = look },
                            label = { Text(look.name) }, enabled = !busy)
                    }
                } else {
                    val adjustments = remember(review) { RegularLookFile.adjustedFields(review.grade) }
                    Text(if (adjustments.isEmpty()) "Neutral look" else adjustments.joinToString(", "))
                    OutlinedTextField(
                        value = name, onValueChange = { name = it.take(RegularLookFile.MAX_NAME_LENGTH) },
                        label = { Text("Look name") }, singleLine = true, enabled = !busy,
                        modifier = Modifier.fillMaxWidth().testTag("regular-look-file-name")
                    )
                }
                status?.let { Text(it, modifier = Modifier.testTag("regular-look-file-status")) }
            }
        },
        confirmButton = {
            if (review == null) {
                TextButton(onClick = {
                    if (isBusy() || incoming != null) return@TextButton
                    val look = selected ?: return@TextButton
                    if (!SavedLooks.isCurrent(savedLookRevision)) {
                        status = "Saved looks changed. Select the look again."
                        return@TextButton
                    }
                    status = null
                    try {
                        val label = requireNotNull(RegularLookFile.normalizedName(look.name))
                        val filename = label.map { if (it in "<>:\"/\\|?*") '_' else it }.joinToString("")
                            .trim('.', ' ').ifEmpty { "Saved look" } + RegularLookFile.EXTENSION
                        pendingExport = LookFileExport(RegularLookFile.encode(look), original)
                        chooseExport.launch(filename)
                    } catch (error: RuntimeException) {
                        pendingExport = null
                        status = error.message ?: "This look could not be exported."
                    }
                }, enabled = !busy && selected != null, modifier = Modifier.testTag("regular-look-file-export")) {
                    Text("Export selected…")
                }
            } else {
                TextButton(onClick = {
                    if (isBusy() || incoming !== review) return@TextButton
                    val exact = review
                    val approvedName = name
                    operate {
                        val result = withContext(Dispatchers.IO) { SavedLooks.importNew(context, approvedName, exact.grade) }
                        currentCoroutineContext().ensureActive()
                        status = when (result) {
                            SavedLooks.Import.SAVED -> {
                                incoming = null
                                onLibraryChanged()
                                "Saved look imported. Tap its tile to apply it."
                            }
                            SavedLooks.Import.CONFLICT -> "A saved look already uses this name. Choose another name."
                            SavedLooks.Import.INVALID_NAME -> "Enter a valid look name up to 28 characters."
                            SavedLooks.Import.FULL -> "The library already contains twenty saved looks."
                            SavedLooks.Import.STORAGE -> "The imported look could not be saved."
                        }
                    }
                }, enabled = !busy && RegularLookFile.normalizedName(name) != null,
                    modifier = Modifier.testTag("regular-look-file-confirm")) {
                    Text("Add to saved looks")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = {
                if (isBusy()) return@TextButton
                status = null
                if (incoming == null) onClose() else incoming = null
            }, enabled = !busy) { Text(if (review == null) "Close" else "Cancel") }
        }
    )
}
