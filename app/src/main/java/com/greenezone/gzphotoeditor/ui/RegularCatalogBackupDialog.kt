package com.greenezone.gzphotoeditor.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.RegularCatalogBackup
import com.greenezone.gzphotoeditor.editor.RegularCatalogBackupIo
import com.greenezone.gzphotoeditor.editor.RegularCatalogDocumentWriter
import com.greenezone.gzphotoeditor.editor.RegularCatalogStore
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal object CatalogBackupTags {
    const val LIST = "regular-catalog-backup-list"
    const val WRITE = "regular-catalog-backup-write"
    const val READ = "regular-catalog-backup-read"
    const val RESTORE = "regular-catalog-backup-restore"
    const val CANCEL = "regular-catalog-backup-cancel"
    const val CLOSE = "regular-catalog-backup-close"

    fun link(id: UUID) = "regular-catalog-backup-link-$id"
}

private data class CatalogRestoreRequest(
    val expected: RegularCatalogStore.Snapshot,
    val inspected: RegularCatalogBackupIo.Restore
)

private data class CatalogRelinkRequest(val restore: CatalogRestoreRequest, val link: RegularCatalogBackupIo.Link)

@Composable
internal fun RegularCatalogBackupDialog(
    snapshot: RegularCatalogStore.Snapshot,
    editorSource: Uri?,
    store: RegularCatalogStore,
    sourceLimit: Long,
    onSnapshot: (RegularCatalogStore.Snapshot) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val io = remember(context, sourceLimit) { RegularCatalogBackupIo(context, sourceLimit) }
    val scope = rememberCoroutineScope()
    var preparing by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var writeRequest by remember { mutableStateOf<RegularCatalogStore.Snapshot?>(null) }
    var readRequest by remember { mutableStateOf<RegularCatalogStore.Snapshot?>(null) }
    var relinkRequest by remember { mutableStateOf<CatalogRelinkRequest?>(null) }
    var restore by remember { mutableStateOf<CatalogRestoreRequest?>(null) }
    val busy = preparing || writeRequest != null || readRequest != null || relinkRequest != null

    val exportPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(RegularCatalogBackupIo.MIME)
    ) { destination ->
        val request = writeRequest
        writeRequest = null
        if (request != null && destination != null) {
            preparing = true
            val source = editorSource
            scope.launch {
                try {
                    val latest = (store.load() as? RegularCatalogStore.Result.Ok)?.value
                    if (latest == null || latest.identity != request.identity) {
                        latest?.let(onSnapshot)
                        status = "The catalog changed. Start the backup again."
                    } else {
                        io.publish(request.catalog, destination, source)
                        status = "Catalog backup verified."
                    }
                } catch (canceled: CancellationException) { throw canceled }
                catch (_: RegularCatalogDocumentWriter.UnsafeDestination) {
                    status = "Choose a new, empty document for the backup."
                } catch (_: RegularCatalogDocumentWriter.UnverifiedDestination) {
                    status = "Backup output could not be verified. Choose a new file to retry."
                } catch (_: Exception) {
                    status = "Could not complete the catalog backup. Choose a new file to retry."
                } finally { preparing = false }
            }
        }
    }
    val restorePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val request = readRequest
        readRequest = null
        if (request != null && uri != null) {
            preparing = true
            scope.launch {
                try {
                    restore = CatalogRestoreRequest(request, io.inspect(uri))
                    status = null
                } catch (canceled: CancellationException) { throw canceled }
                catch (_: Exception) {
                    status = "Could not verify this catalog backup. Your catalog is unchanged."
                } finally { preparing = false }
            }
        }
    }
    val relinkPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val request = relinkRequest
        relinkRequest = null
        if (request != null && uri != null && restore === request.restore) {
            preparing = true
            scope.launch {
                try {
                    val linked = io.relink(request.link, uri)
                    if (restore === request.restore) {
                        val old = request.restore.inspected
                        restore = request.restore.copy(inspected = old.copy(
                            links = old.links.map { if (it.source.id == linked.source.id) linked else it }))
                        status = "Original photo verified."
                    }
                } catch (canceled: CancellationException) { throw canceled }
                catch (_: Exception) {
                    status = "The selected photo does not match the backup source."
                } finally { preparing = false }
            }
        }
    }

    fun adopt(request: CatalogRestoreRequest) {
        if (busy || restore !== request || !request.inspected.complete) return
        preparing = true
        status = null
        scope.launch {
            try {
                val current = (store.load() as? RegularCatalogStore.Result.Ok)?.value
                if (current == null || current.identity != request.expected.identity) {
                    current?.let(onSnapshot)
                    restore = null
                    status = "The catalog changed. Review the backup again."
                    return@launch
                }
                val next = io.prepareRestore(request.expected.catalog, request.inspected)
                if (next === request.expected.catalog) {
                    val latest = (store.load() as? RegularCatalogStore.Result.Ok)?.value
                    if (latest != null && latest.identity == request.expected.identity) {
                        status = "All backup entries are already in the catalog."
                    } else {
                        latest?.let(onSnapshot)
                        status = "The catalog changed. Review the backup again."
                    }
                    restore = null
                    return@launch
                }
                when (val result = store.commit(request.expected.identity, next)) {
                    is RegularCatalogStore.Result.Ok -> {
                        onSnapshot(result.value)
                        restore = null
                        status = "Catalog backup restored."
                    }
                    is RegularCatalogStore.Result.Failed -> {
                        val current = (store.load() as? RegularCatalogStore.Result.Ok)?.value
                        current?.let(onSnapshot)
                        val published = current != null && current.identity != null &&
                            current.identity == result.attemptedIdentity
                        status = when {
                            published -> "Catalog backup restored."
                            result.reason == RegularCatalogStore.Failure.STALE ->
                                "The catalog changed. Review the backup again."
                            result.reason == RegularCatalogStore.Failure.PUBLICATION_UNVERIFIED ->
                                "The restore could not be confirmed. Check the catalog before retrying."
                            else -> "Could not restore the catalog backup."
                        }
                        restore = null
                    }
                }
            } catch (canceled: CancellationException) { throw canceled }
            catch (permission: RegularCatalogBackupIo.MissingBookmark) {
                val old = request.inspected
                restore = request.copy(inspected = old.copy(
                    links = old.links.map { if (it.source.id == permission.sourceId) it.copy(uri = null) else it }))
                status = permission.message
            } catch (changed: RegularCatalogBackupIo.MissingSource) {
                val old = request.inspected
                restore = request.copy(inspected = old.copy(
                    links = old.links.map { if (it.source.id == changed.sourceId) it.copy(uri = null) else it }))
                status = "A backup photo is missing or has different bytes. Choose the original to continue."
            } catch (conflict: RegularCatalogBackup.Conflict) {
                status = conflict.message
            } catch (_: Exception) {
                status = "Could not restore the catalog backup."
            } finally { preparing = false }
        }
    }

    val candidate = restore
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text("Catalog backup") },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp).testTag(CatalogBackupTags.LIST),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item(key = "status") {
                    Text(status ?: if (busy) "Checking catalog backup…" else
                        "Backups contain catalog details, edits and photo links. Keep the original photo files.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
                if (candidate == null) {
                    item(key = CatalogBackupTags.WRITE) {
                        TextButton(onClick = {
                            writeRequest = snapshot
                            status = null
                            exportPicker.launch(RegularCatalogBackupIo.NAME)
                        }, enabled = !busy && snapshot.catalog.itemCount > 0,
                            modifier = Modifier.testTag(CatalogBackupTags.WRITE).heightIn(min = 48.dp)) {
                            Text("Back up catalog…")
                        }
                    }
                    item(key = CatalogBackupTags.READ) {
                        TextButton(onClick = {
                            readRequest = snapshot
                            status = null
                            restorePicker.launch(arrayOf(RegularCatalogBackupIo.MIME, "application/octet-stream"))
                        }, enabled = !busy, modifier = Modifier.testTag(CatalogBackupTags.READ).heightIn(min = 48.dp)) {
                            Text("Choose catalog backup…")
                        }
                    }
                } else {
                    val archive = candidate.inspected.archive.catalog
                    val missing = candidate.inspected.links.filter { it.uri == null }
                    item(key = "backup-summary") {
                        Text("${archive.itemCount} catalog items · ${archive.collectionCount} collections",
                            style = MaterialTheme.typography.titleSmall)
                    }
                    if (missing.isNotEmpty()) {
                        item(key = "backup-missing") {
                            val label = if (missing.size == 1) "One original photo needs relinking."
                                else "${missing.size} original photos need relinking."
                            Text(label, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    items(missing, key = { CatalogBackupTags.link(it.source.id) }) { link ->
                        TextButton(onClick = {
                            relinkRequest = CatalogRelinkRequest(candidate, link)
                            status = null
                            relinkPicker.launch(if (link.source.bayerDng != null) regularDngPickerMimeTypes()
                                else arrayOf("image/jpeg", "image/png"))
                        }, enabled = !busy,
                            modifier = Modifier.testTag(CatalogBackupTags.link(link.source.id)).heightIn(min = 48.dp)) {
                            Text("Choose original for “${link.name}”")
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (candidate == null) {
                TextButton(onClick = onClose, enabled = !busy, modifier = Modifier.testTag(CatalogBackupTags.CLOSE)) {
                    Text("Close")
                }
            } else {
                TextButton(onClick = { adopt(candidate) }, enabled = !busy && candidate.inspected.complete,
                    modifier = Modifier.testTag(CatalogBackupTags.RESTORE)) { Text("Restore catalog") }
            }
        },
        dismissButton = {
            if (candidate != null) TextButton(onClick = { restore = null; status = null }, enabled = !busy,
                modifier = Modifier.testTag(CatalogBackupTags.CANCEL)) { Text("Cancel restore") }
        }
    )
}
