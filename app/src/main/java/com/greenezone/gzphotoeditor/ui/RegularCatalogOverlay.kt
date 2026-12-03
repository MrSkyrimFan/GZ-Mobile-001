package com.greenezone.gzphotoeditor.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.RegularCatalog
import com.greenezone.gzphotoeditor.editor.RegularCatalogAdjustments
import com.greenezone.gzphotoeditor.editor.RegularCatalogDuplicates
import com.greenezone.gzphotoeditor.editor.RegularCatalogStore
import com.greenezone.gzphotoeditor.editor.RegularCatalogXmp
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal fun RegularCatalogItemTarget.matches(item: RegularCatalog.Item?): Boolean =
    item != null && item.id == itemId && item.version == itemVersion && item.sourceAssetId == sourceAssetId &&
        item.head.id == revisionId

internal data class RegularCatalogMutation(
    val success: String,
    val selectAfter: UUID? = null,
    val selectCollectionAfter: UUID? = null,
    val selectedTarget: RegularCatalogItemTarget? = null,
    val selectedCollectionTarget: RegularCatalogCollectionTarget? = null,
    val change: suspend (RegularCatalog) -> RegularCatalog.Update
)

@Composable
internal fun RegularCatalogOverlay(
    snapshot: RegularCatalogStore.Snapshot?,
    catalogStore: RegularCatalogStore,
    editorSource: Uri?,
    sourceLimit: Long,
    selectedItemId: UUID?,
    selectedCollectionId: UUID?,
    filters: RegularCatalogFilters,
    sort: RegularCatalog.SortOrder,
    status: String?,
    busy: Boolean,
    pickerPending: Boolean,
    duplicateReport: RegularCatalogDuplicates.Report?,
    showBatch: Boolean,
    backupRequest: RegularCatalogBackupRequest?,
    xmpSelection: RegularCatalogXmpSelection?,
    onClose: () -> Unit,
    onImportPhotos: () -> Unit,
    onSelectItem: (UUID) -> Unit,
    onSelectCollection: (UUID?) -> Unit,
    onOpenItem: (RegularCatalogItemTarget, Boolean) -> Unit,
    onAddCurrentPhoto: (() -> Unit)?,
    offerCurrentEditsCopy: (RegularCatalogItemTarget) -> ((String) -> Unit)?,
    onFindDuplicates: (() -> Unit)?,
    onCancelDuplicates: (() -> Unit)?,
    onCloseDuplicates: () -> Unit,
    onOpenBatch: () -> Unit,
    onCloseBatch: () -> Unit,
    onOpenBackup: () -> Unit,
    onRepairOriginal: (RegularCatalogItemTarget) -> Unit,
    onCloseBackup: (RegularCatalogBackupRequest) -> Unit,
    ownsTargetedRepair: (RegularCatalogBackupRequest) -> Boolean,
    onRestoreSnapshot: (RegularCatalogStore.Snapshot) -> Unit,
    ownsXmp: (RegularCatalogXmpSelection) -> Boolean,
    onSelectXmp: (RegularCatalogXmpSelection) -> Unit,
    onCloseXmp: (RegularCatalogXmpSelection) -> Unit,
    onApplyXmp: (RegularCatalogXmpSelection, RegularCatalogXmp.Patch) -> Unit,
    onFilterChange: (RegularCatalog, RegularCatalogFilters) -> Unit,
    onSortChange: (RegularCatalog.SortOrder) -> Unit,
    onMutation: (RegularCatalogMutation) -> Unit,
    onImportDng: (() -> Unit)? = null
) {
    fun mutateRegularCatalog(
        success: String,
        selectAfter: UUID? = null,
        selectCollectionAfter: UUID? = null,
        selectedTarget: RegularCatalogItemTarget? = null,
        selectedCollectionTarget: RegularCatalogCollectionTarget? = null,
        change: suspend (RegularCatalog) -> RegularCatalog.Update
    ) {
        onMutation(RegularCatalogMutation(success, selectAfter, selectCollectionAfter, selectedTarget,
            selectedCollectionTarget, change))
    }

    val scanningDuplicates = onCancelDuplicates != null
    val operationInProgress = busy || pickerPending || scanningDuplicates
    val selectedSource = snapshot?.catalog?.let { catalog ->
        selectedItemId?.let(catalog::item)?.sourceAssetId?.let(catalog::sourceAsset)
    }
    val canReadOriginalIptc = selectedSource != null && selectedSource.precisionFormat == null

    fun openMetadata(target: RegularCatalogItemTarget, fromOriginalIptc: Boolean) {
        val current = snapshot ?: return
        val item = current.catalog.item(target.itemId)
        if (item != null && target.matches(item)) {
            onSelectXmp(RegularCatalogXmpSelection(current, item, fromOriginalIptc))
        }
    }

    BackHandler {
        when {
            onCancelDuplicates != null -> onCancelDuplicates()
            duplicateReport != null -> onCloseDuplicates()
            !operationInProgress -> onClose()
        }
    }
    if (snapshot == null) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp)) {
            Text(status ?: "Reading catalog…", color = EditorWhite)
            TextButton(onClick = onClose, enabled = !operationInProgress) {
                Text("Close catalog")
            }
        }
    } else if (showBatch) {
        RegularBatchCatalogPanel(
            catalog = snapshot.catalog,
            selectedCollectionId = selectedCollectionId,
            selectedItemId = selectedItemId,
            catalogStore = catalogStore,
            filters = filters,
            onClose = onCloseBatch,
            modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
        )
    } else {
        RegularCatalogPanel(
            catalog = snapshot.catalog,
            selectedItemId = selectedItemId,
            selectedCollectionId = selectedCollectionId,
            busy = operationInProgress,
            status = status,
            filters = filters,
            sort = sort,
            duplicateReport = duplicateReport,
            modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
            actions = RegularCatalogPanelActions(
                onClose = onClose,
                onImportPhotos = { if (!operationInProgress) onImportPhotos() },
                onImportDng = onImportDng?.let { importDng -> { if (!operationInProgress) importDng() } },
                onSelectItem = onSelectItem,
                onSelectCollection = onSelectCollection,
                onOpenItem = { onOpenItem(it, false) },
                onOpenOriginal = { onOpenItem(it, true) },
                onVirtualCopy = { target, name ->
                    val copyId = UUID.randomUUID()
                    mutateRegularCatalog("Virtual copy created.", selectAfter = copyId) {
                        it.virtualCopy(target.itemId, target.itemVersion, copyId, UUID.randomUUID(), name)
                    }
                },
                onRename = { target, name ->
                    mutateRegularCatalog("Catalog item renamed.") {
                        it.renameItem(target.itemId, target.itemVersion, name)
                    }
                },
                onRemoveFromCollection = { item, collection ->
                    mutateRegularCatalog("Photo removed from the collection.") {
                        if (!item.matches(it.item(item.itemId))) {
                            RegularCatalog.Update.Rejected(RegularCatalog.Rejection.STALE)
                        } else it.setMembership(collection.collectionId, collection.collectionVersion,
                            item.itemId, present = false)
                    }
                },
                onAddToCollection = { target, collection ->
                    mutateRegularCatalog("Photo added to the collection.", selectedTarget = target) { current ->
                        if (!target.matches(current.item(target.itemId))) {
                            RegularCatalog.Update.Rejected(RegularCatalog.Rejection.STALE)
                        } else current.setMembership(collection.collectionId, collection.collectionVersion,
                            target.itemId, present = true)
                    }
                },
                onCreateCollection = { target, name ->
                    val id = UUID.randomUUID()
                    mutateRegularCatalog("Collection created.", selectCollectionAfter = id, selectedTarget = target) { current ->
                        if (!target.matches(current.item(target.itemId))) {
                            RegularCatalog.Update.Rejected(RegularCatalog.Rejection.STALE)
                        } else when (val created = current.createCollection(id, name)) {
                            is RegularCatalog.Update.Rejected -> created
                            is RegularCatalog.Update.Accepted -> {
                                val collection = checkNotNull(created.catalog.collection(id))
                                created.catalog.setMembership(id, collection.version, target.itemId, present = true)
                            }
                        }
                    }
                },
                onRenameManualCollection = { target, name ->
                    mutateRegularCatalog("Collection renamed.", selectedCollectionTarget = target) { current ->
                        if (current.collection(target.collectionId)?.rule != null) {
                            RegularCatalog.Update.Rejected(RegularCatalog.Rejection.WRONG_COLLECTION_KIND)
                        } else current.renameCollection(target.collectionId, target.collectionVersion, name)
                    }
                },
                onDeleteManualCollection = { target ->
                    mutateRegularCatalog("Collection removed. Its photos and edits are still in the catalog.",
                        selectedCollectionTarget = target) { current ->
                        current.deleteManualCollection(target.collectionId, target.collectionVersion)
                    }
                },
                onAddCurrentPhoto = onAddCurrentPhoto,
                onBatchExport = onOpenBatch,
                onBackup = onOpenBackup,
                onRepairOriginal = onRepairOriginal.takeIf { duplicateReport == null },
                onSidecar = { openMetadata(it, fromOriginalIptc = false) },
                onReadOriginalIptc = if (canReadOriginalIptc) {
                    { target -> openMetadata(target, fromOriginalIptc = true) }
                } else null,
                onEditMetadata = { target, metadata ->
                    mutateRegularCatalog("Photo details saved.", selectedTarget = target) { current ->
                        if (!target.matches(current.item(target.itemId))) {
                            RegularCatalog.Update.Rejected(RegularCatalog.Rejection.STALE)
                        } else current.updateItem(target.itemId, target.itemVersion, metadata)
                    }
                },
                offerCurrentEditsCopy = offerCurrentEditsCopy,
                onFindDuplicates = onFindDuplicates,
                onCancelDuplicates = onCancelDuplicates,
                onCloseDuplicates = onCloseDuplicates,
                onSaveSmartCollection = { target, name, rule ->
                    val id = target?.collectionId ?: UUID.randomUUID()
                    mutateRegularCatalog("Smart collection saved.", selectCollectionAfter = id) { current ->
                        if (target == null) current.createSmartCollection(id, name, rule)
                        else current.updateSmartCollection(id, target.collectionVersion, name, rule)
                    }
                },
                onDeleteSmartCollection = { target ->
                    mutateRegularCatalog("Smart collection deleted.") { current ->
                        current.deleteSmartCollection(target.collectionId, target.collectionVersion)
                    }
                },
                onSyncAdjustments = { source, targets, scopes ->
                    val sourceTarget = RegularCatalogItemTarget(source.itemId, source.itemVersion,
                        source.assetId, source.revisionId)
                    val requests = targets.map { RegularCatalogAdjustments.Destination(it, UUID.randomUUID()) }
                    mutateRegularCatalog("Adjustments synced.", selectedTarget = sourceTarget) { current ->
                        withContext(Dispatchers.Default) {
                            val coroutine = currentCoroutineContext()
                            RegularCatalogAdjustments.sync(current, source, requests, scopes) {
                                coroutine.ensureActive()
                            }
                        }
                    }
                },
                onSaveStack = { change ->
                    val id = change.target?.id ?: UUID.randomUUID()
                    mutateRegularCatalog("Photo stack saved.") { current ->
                        if (change.members.any { !it.matches(current.item(it.itemId)) }) {
                            RegularCatalog.Update.Rejected(RegularCatalog.Rejection.STALE)
                        } else current.saveStack(id, change.target?.version, change.name, change.members.map { it.itemId })
                    }
                },
                onUnstack = { target ->
                    mutateRegularCatalog("Photos unstacked.") { current -> current.unstack(target.id, target.version) }
                },
                onFilterChange = { onFilterChange(snapshot.catalog, it) },
                onSortChange = onSortChange
            )
        )
        backupRequest?.let { request ->
            key(request) {
                RegularCatalogBackupDialog(
                    snapshot = snapshot,
                    editorSource = editorSource,
                    store = catalogStore,
                    sourceLimit = sourceLimit,
                    onSnapshot = onRestoreSnapshot,
                    onClose = { onCloseBackup(request) },
                    targetedRepair = request.targeted,
                    ownsTargetedRepair = { ownsTargetedRepair(request) }
                )
            }
        }
        xmpSelection?.let { selection ->
            key(selection) {
                RegularCatalogXmpDialog(
                    selection = selection,
                    editorSource = editorSource,
                    store = catalogStore,
                    ownsSelection = { ownsXmp(selection) },
                    onApply = { onApplyXmp(selection, it) },
                    onClose = { onCloseXmp(selection) }
                )
            }
        }
    }
}

