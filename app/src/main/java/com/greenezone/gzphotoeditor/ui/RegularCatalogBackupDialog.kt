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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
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
import com.greenezone.gzphotoeditor.editor.RegularCatalogCodec
import com.greenezone.gzphotoeditor.editor.RegularCatalogDocumentWriter
import com.greenezone.gzphotoeditor.editor.RegularCatalogStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal object CatalogBackupTags {
    const val LIST = "regular-catalog-backup-list"
    const val WRITE = "regular-catalog-backup-write"
    const val READ = "regular-catalog-backup-read"
    const val REPAIR = "regular-catalog-repair-links"
    const val APPLY_REPAIR = "regular-catalog-apply-link-repair"
    const val RESTORE = "regular-catalog-backup-restore"
    const val KEEP_MISSING = "regular-catalog-backup-keep-missing"
    const val CANCEL = "regular-catalog-backup-cancel"
    const val CLOSE = "regular-catalog-backup-close"

    fun link(id: UUID) = "regular-catalog-backup-link-$id"
}

internal class RegularCatalogBackupRequest(
    val targeted: RegularCatalogTargetedRepair? = null,
    val unreadable: RegularCatalogStore.UnreadableIdentity? = null
)

internal data class RegularCatalogTargetedRepair(
    val expected: RegularCatalogStore.Snapshot,
    val target: RegularCatalogItemTarget
)

private data class CatalogLinkReview(
    val expected: RegularCatalogStore.Snapshot,
    val archive: RegularCatalogCodec.Decoded?,
    val links: List<RegularCatalogBackupIo.Link>,
    val archiveUri: Uri? = null
) {
    val repair: Boolean get() = archive == null
    val canApply: Boolean get() = if (repair) links.any { it.uri != null } else links.all { it.uri != null }
}

private data class CatalogRelinkRequest(val review: CatalogLinkReview, val link: RegularCatalogBackupIo.Link)

@Composable
internal fun RegularCatalogBackupDialog(
    snapshot: RegularCatalogStore.Snapshot,
    editorSource: Uri?,
    store: RegularCatalogStore,
    sourceLimit: Long,
    onSnapshot: (RegularCatalogStore.Snapshot) -> Unit,
    onClose: () -> Unit,
    targetedRepair: RegularCatalogTargetedRepair?,
    ownsBackupTarget: () -> Boolean,
    unreadable: RegularCatalogStore.UnreadableIdentity? = null
) {
    val context = LocalContext.current
    val io = remember(context, sourceLimit) { RegularCatalogBackupIo(context, sourceLimit) }
    val scope = rememberCoroutineScope()
    var preparing by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var writeRequest by remember { mutableStateOf<RegularCatalogStore.Snapshot?>(null) }
    var readRequest by remember { mutableStateOf<RegularCatalogStore.Snapshot?>(null) }
    var relinkRequest by remember { mutableStateOf<CatalogRelinkRequest?>(null) }
    var review by remember { mutableStateOf<CatalogLinkReview?>(null) }
    var mounted by remember { mutableStateOf(true) }
    val latestSnapshot by rememberUpdatedState(snapshot)
    val liveTargetOwnership by rememberUpdatedState(ownsBackupTarget)
    fun targetIsCurrent() = (targetedRepair == null && unreadable == null) || liveTargetOwnership()
    DisposableEffect(Unit) {
        onDispose { mounted = false }
    }

    fun operationPending() = preparing || writeRequest != null || readRequest != null || relinkRequest != null
    fun canStart() = mounted && !operationPending() && review == null && latestSnapshot === snapshot && targetIsCurrent()
    fun close() {
        if (mounted && !operationPending()) {
            mounted = false
            onClose()
        }
    }

    val busy = operationPending()

    val exportPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(RegularCatalogBackupIo.MIME)
    ) { destination ->
        val request = writeRequest
        writeRequest = null
        if (mounted && request != null && destination != null) {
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
        if (mounted && request != null && uri != null && targetIsCurrent()) {
            preparing = true
            scope.launch {
                try {
                    val inspected = io.inspect(uri, request.catalog)
                    review = CatalogLinkReview(request, inspected.archive, inspected.links, archiveUri = uri)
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
        if (mounted && request != null && uri != null && review === request.review && targetIsCurrent()) {
            preparing = true
            scope.launch {
                try {
                    val linked = io.relink(request.link, uri)
                    if (mounted && review === request.review && targetIsCurrent()) {
                        review = request.review.copy(links = request.review.links.map {
                            if (it.source.id == linked.source.id) linked else it
                        })
                        status = "Original photo verified."
                    }
                } catch (canceled: CancellationException) { throw canceled }
                catch (_: Exception) {
                    if (mounted && review === request.review && targetIsCurrent()) {
                        status = if (request.review.repair) "The selected photo does not match the catalog original."
                            else "The selected photo does not match the backup source."
                    }
                } finally { preparing = false }
            }
        }
    }

    LaunchedEffect(targetedRepair) {
        val request = targetedRepair ?: return@LaunchedEffect
        if (!mounted || !targetIsCurrent()) return@LaunchedEffect
        preparing = true
        status = "Checking this original photo…"
        try {
            val current = (store.load() as? RegularCatalogStore.Result.Ok)?.value
            val item = current?.catalog?.item(request.target.itemId)
            val source = current?.catalog?.sourceAsset(request.target.sourceAssetId)
            if (current == null || current.identity != request.expected.identity ||
                item == null || !request.target.matches(item) || source == null || !targetIsCurrent()) {
                current?.let(onSnapshot)
                status = "The catalog changed. Open this photo’s link repair again."
                return@LaunchedEffect
            }
            val link = io.inspectMissingLink(source, item.metadata.name)
            if (mounted && targetIsCurrent()) {
                if (link == null) {
                    status = "The original photo is already available."
                } else {
                    review = CatalogLinkReview(request.expected, archive = null, links = listOf(link))
                    status = null
                }
            }
        } catch (canceled: CancellationException) { throw canceled }
        catch (_: Exception) {
            status = "Could not check this original photo."
        } finally { preparing = false }
    }

    fun scanCurrentLinks() {
        if (!canStart()) return
        preparing = true
        status = "Checking current photo links…"
        scope.launch {
            try {
                val links = io.inspectMissingLinks(snapshot.catalog)
                if (links.isEmpty()) status = "All current photo links are available."
                else {
                    review = CatalogLinkReview(snapshot, archive = null, links = links)
                    status = null
                }
            } catch (canceled: CancellationException) { throw canceled }
            catch (_: Exception) {
                status = "Could not check the current photo links."
            } finally { preparing = false }
        }
    }

    fun completeReview(
        request: CatalogLinkReview, latest: RegularCatalogStore.Snapshot, changed: Boolean, keptMissing: Boolean
    ) {
        if (!request.repair) {
            review = null
            status = when {
                keptMissing -> "Catalog restored. Use Repair photo links to reconnect missing originals."
                changed -> "Catalog backup restored."
                else -> "All backup entries are already in the catalog."
            }
            return
        }
        val remaining = request.links.filter { it.uri == null }
        review = if (remaining.isEmpty()) null else request.copy(expected = latest, links = remaining)
        status = if (request.links.size - remaining.size == 1) "Photo link repaired." else "Photo links repaired."
    }

    suspend fun recover(
        request: CatalogLinkReview, expected: RegularCatalogStore.UnreadableIdentity, keepMissing: Boolean
    ) {
        val archive = requireNotNull(request.archive)
        val uri = requireNotNull(request.archiveUri)
        val next = io.prepareRestore(request.expected.catalog, RegularCatalogBackupIo.Restore(archive, request.links),
            keepMissing = keepMissing)
        if (!mounted || review !== request || !targetIsCurrent()) return
        val result = store.recoverUnreadable(expected, next, verifyBackup = {
            io.verifyArchive(uri, archive.identity)
        }, checkActive = {
            if (!mounted || review !== request || !targetIsCurrent()) {
                throw CancellationException("Catalog recovery review closed.")
            }
        })
        val restored = when (result) {
            is RegularCatalogStore.Result.Ok -> result.value
            is RegularCatalogStore.Result.Failed -> {
                val attempted = result.attemptedIdentity
                if (attempted == null) null
                else (store.load() as? RegularCatalogStore.Result.Ok)?.value?.takeIf { it.identity == attempted }
            }
        }
        if (!mounted || review !== request || !targetIsCurrent()) return
        review = null
        if (restored != null) {
            onSnapshot(restored)
        } else {
            status = when ((result as RegularCatalogStore.Result.Failed).reason) {
                RegularCatalogStore.Failure.STALE ->
                    "The backup or unreadable catalog changed. Reopen Catalog and review the backup again."
                RegularCatalogStore.Failure.PUBLICATION_UNVERIFIED ->
                    "Catalog recovery could not be confirmed. Reopen Catalog before retrying."
                else -> "Could not recover the catalog from this backup."
            }
        }
    }

    fun adopt(request: CatalogLinkReview, keepMissing: Boolean = false) {
        val canKeepMissing = keepMissing && !request.repair && request.links.any { it.uri == null }
        if (!mounted || operationPending() || review !== request ||
            (!request.canApply && !canKeepMissing) || !targetIsCurrent()) return
        preparing = true
        status = null
        scope.launch {
            try {
                if (unreadable != null) {
                    recover(request, unreadable, canKeepMissing)
                    return@launch
                }
                val changedMessage = when {
                    targetedRepair != null -> "The catalog changed. Open this photo’s link repair again."
                    request.repair -> "The catalog changed. Check its photo links again."
                    else -> "The catalog changed. Review the backup again."
                }
                val current = (store.load() as? RegularCatalogStore.Result.Ok)?.value
                if (current == null || current.identity != request.expected.identity) {
                    current?.let(onSnapshot)
                    review = null
                    status = changedMessage
                    return@launch
                }
                val archive = request.archive
                val backupChanged = "The catalog backup changed. Choose it again to review."
                val verifyBackup: (suspend () -> Boolean)? = archive?.let { reviewed ->
                    val uri = requireNotNull(request.archiveUri)
                    val verify: suspend () -> Boolean = { io.verifyArchive(uri, reviewed.identity) }
                    verify
                }
                val next = if (archive == null) {
                    io.prepareLiveRepair(current.catalog, request.links.filter { it.uri != null })
                } else {
                    io.prepareRestore(request.expected.catalog, RegularCatalogBackupIo.Restore(archive, request.links),
                        keepMissing = canKeepMissing)
                }
                if (!targetIsCurrent()) return@launch
                val unmodified = if (request.repair) next === current.catalog else next === request.expected.catalog
                if (unmodified) {
                    val backupIsCurrent = verifyBackup?.invoke() != false
                    val latest = (store.load() as? RegularCatalogStore.Result.Ok)?.value
                    if (!mounted || review !== request || !targetIsCurrent()) return@launch
                    if (!backupIsCurrent && latest != null && latest.identity == request.expected.identity) {
                        review = null
                        status = backupChanged
                    } else if (latest != null && latest.identity == request.expected.identity) {
                        completeReview(request, latest, changed = false, keptMissing = canKeepMissing)
                    } else {
                        latest?.let(onSnapshot)
                        review = null
                        status = changedMessage
                    }
                    return@launch
                }
                val checkReview = {
                    if (!mounted || review !== request || !targetIsCurrent()) {
                        throw CancellationException("Catalog link review closed.")
                    }
                }
                val result = if (verifyBackup == null) {
                    store.commit(request.expected.identity, next, checkReview)
                } else {
                    store.restoreBackup(request.expected.identity, next, verifyBackup, checkReview)
                }
                when (result) {
                    is RegularCatalogStore.Result.Ok -> {
                        onSnapshot(result.value)
                        completeReview(request, result.value, changed = true, keptMissing = canKeepMissing)
                    }
                    is RegularCatalogStore.Result.Failed -> {
                        val latest = (store.load() as? RegularCatalogStore.Result.Ok)?.value
                        latest?.let(onSnapshot)
                        if (latest != null && latest.identity != null && latest.identity == result.attemptedIdentity) {
                            completeReview(request, latest, changed = true, keptMissing = canKeepMissing)
                        } else {
                            status = when (result.reason) {
                                RegularCatalogStore.Failure.STALE ->
                                    if (verifyBackup != null && latest != null &&
                                        latest.identity == request.expected.identity) backupChanged else changedMessage
                                RegularCatalogStore.Failure.PUBLICATION_UNVERIFIED -> if (request.repair)
                                    "The link repair could not be confirmed. Check the catalog before retrying."
                                    else "The restore could not be confirmed. Check the catalog before retrying."
                                else -> if (request.repair) "Could not repair the photo links."
                                    else "Could not restore the catalog backup."
                            }
                            review = null
                        }
                    }
                }
            } catch (canceled: CancellationException) { throw canceled }
            catch (available: RegularCatalogBackupIo.OriginalAvailable) {
                val remaining = request.links.filterNot { it.source.id == available.sourceId }
                review = if (remaining.isEmpty()) null else request.copy(links = remaining)
                status = available.message
            } catch (permission: RegularCatalogBackupIo.MissingBookmark) {
                review = request.copy(links = request.links.map {
                    if (it.source.id == permission.sourceId) it.copy(uri = null, picked = false) else it
                })
                status = permission.message
            } catch (changed: RegularCatalogBackupIo.MissingSource) {
                review = request.copy(links = request.links.map {
                    if (it.source.id == changed.sourceId) it.copy(uri = null, picked = false) else it
                })
                status = if (request.repair) "A selected replacement is missing or has different bytes. Choose the original again."
                    else "A backup photo is missing or has different bytes. Choose the original to continue."
            } catch (conflict: RegularCatalogBackup.Conflict) {
                status = if (request.repair) "The selected photo links conflict with the current catalog." else conflict.message
            } catch (_: Exception) {
                status = when {
                    unreadable != null -> "Could not recover the catalog from this backup."
                    request.repair -> "Could not repair the photo links."
                    else -> "Could not restore the catalog backup."
                }
            } finally { preparing = false }
        }
    }

    val candidate = review
    AlertDialog(
        onDismissRequest = ::close,
        title = { Text(when {
            unreadable != null -> "Recover unreadable catalog"
            targetedRepair != null -> "Repair original link"
            else -> "Catalog backup"
        }) },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp).testTag(CatalogBackupTags.LIST),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item(key = "status") {
                    Text(status ?: when {
                        targetedRepair != null -> "Choose a file that matches the original photo."
                        busy -> "Checking catalog backup…"
                        unreadable != null -> "Recover from a verified backup. A private copy of the unreadable catalog is kept on this device."
                        else -> "Backups contain catalog details, edits and photo links. Keep the original photo files."
                    },
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
                if (candidate == null && targetedRepair == null) {
                    if (unreadable == null) item(key = CatalogBackupTags.WRITE) {
                        TextButton(onClick = {
                            if (!canStart()) return@TextButton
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
                            if (!canStart()) return@TextButton
                            readRequest = snapshot
                            status = null
                            restorePicker.launch(arrayOf(RegularCatalogBackupIo.MIME, "application/octet-stream"))
                        }, enabled = !busy, modifier = Modifier.testTag(CatalogBackupTags.READ).heightIn(min = 48.dp)) {
                            Text("Choose catalog backup…")
                        }
                    }
                    if (unreadable == null) item(key = CatalogBackupTags.REPAIR) {
                        TextButton(onClick = ::scanCurrentLinks, enabled = !busy && snapshot.catalog.sourceCount > 0,
                            modifier = Modifier.testTag(CatalogBackupTags.REPAIR).heightIn(min = 48.dp)) {
                            Text("Repair photo links…")
                        }
                    }
                } else if (candidate != null) {
                    val archive = candidate.archive?.catalog
                    val missing = candidate.links.filter { it.uri == null }
                    if (archive != null) {
                        item(key = "backup-summary") {
                            Text("${archive.itemCount} catalog items · ${archive.collectionCount} collections",
                                style = MaterialTheme.typography.titleSmall)
                        }
                        if (unreadable == null) {
                            item(key = "backup-merge") {
                                Text("Restore merges this backup into your current catalog. A conflict stops the restore.",
                                    style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    } else if (candidate.canApply) {
                        val verified = candidate.links.size - missing.size
                        item(key = "repair-summary") {
                            Text(if (verified == 1) "One replacement verified and ready to apply."
                                else "$verified replacements verified and ready to apply.",
                                style = MaterialTheme.typography.titleSmall)
                        }
                    }
                    if (missing.isNotEmpty()) {
                        item(key = "backup-missing") {
                            val label = if (missing.size == 1) "One original photo needs relinking."
                                else "${missing.size} original photos need relinking."
                            Text(label, style = MaterialTheme.typography.bodyMedium)
                        }
                        if (archive != null && unreadable == null) {
                            item(key = "backup-relink-options") {
                                Text("Choose matching originals now or relink them later.", style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                    if (archive != null && missing.isNotEmpty()) {
                        item(key = CatalogBackupTags.KEEP_MISSING) {
                            TextButton(onClick = { adopt(candidate, keepMissing = true) },
                                enabled = !busy && targetIsCurrent(),
                                modifier = Modifier.testTag(CatalogBackupTags.KEEP_MISSING).heightIn(min = 48.dp)) {
                                Text(if (unreadable == null) "Restore with missing originals"
                                    else "Recover with missing originals")
                            }
                        }
                    }
                    items(missing, key = { CatalogBackupTags.link(it.source.id) }) { link ->
                        TextButton(onClick = {
                            if (!mounted || operationPending() || review !== candidate || !targetIsCurrent()) {
                                return@TextButton
                            }
                            relinkRequest = CatalogRelinkRequest(candidate, link)
                            status = null
                            relinkPicker.launch(when {
                                link.source.rawCamera != null -> regularCameraRawPickerMimeTypes()
                                link.source.precisionFormat == RegularPrecisionFormat.DNG -> regularDngPickerMimeTypes()
                                else -> regularCatalogPhotoMimeTypes()
                            })
                        }, enabled = !busy && targetIsCurrent(),
                            modifier = Modifier.testTag(CatalogBackupTags.link(link.source.id)).heightIn(min = 48.dp)) {
                            Text("Choose original for “${link.name}”")
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (candidate == null) {
                TextButton(onClick = ::close, enabled = !busy, modifier = Modifier.testTag(CatalogBackupTags.CLOSE)) {
                    Text("Close")
                }
            } else {
                val tag = if (candidate.repair) CatalogBackupTags.APPLY_REPAIR else CatalogBackupTags.RESTORE
                TextButton(onClick = { adopt(candidate) },
                    enabled = !busy && candidate.canApply && targetIsCurrent(),
                    modifier = Modifier.testTag(tag)) {
                    Text(when {
                        unreadable != null -> "Recover catalog"
                        candidate.repair -> "Repair links"
                        else -> "Restore catalog"
                    })
                }
            }
        },
        dismissButton = {
            if (candidate != null) TextButton(onClick = {
                if (mounted && !operationPending() && review === candidate) {
                    if (targetedRepair == null) {
                        review = null
                        status = null
                    } else close()
                }
            }, enabled = !busy, modifier = Modifier.testTag(CatalogBackupTags.CANCEL)) {
                Text(if (candidate.repair) "Cancel repair" else "Cancel restore")
            }
        }
    )
}
