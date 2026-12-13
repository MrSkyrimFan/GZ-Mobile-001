package com.greenezone.gzphotoeditor.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.RegularCatalog
import com.greenezone.gzphotoeditor.editor.RegularCatalogAdjustments
import com.greenezone.gzphotoeditor.editor.RegularCatalogDuplicates
import com.greenezone.gzphotoeditor.editor.RegularCatalogStore
import com.greenezone.gzphotoeditor.editor.RegularCatalogXmp
import com.greenezone.gzphotoeditor.editor.RegularJpegMetadata
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import java.util.UUID
import kotlinx.coroutines.CancellationException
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
    val showMovedFolder: Boolean = false,
    val unchanged: String? = null,
    val change: suspend (RegularCatalog) -> RegularCatalog.Update
)

@Composable
internal fun RegularCatalogOverlay(
    snapshot: RegularCatalogStore.Snapshot?,
    unreadable: RegularCatalogStore.UnreadableIdentity?,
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
    onImportMultiplePhotos: () -> Unit,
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
    ownsBackupTarget: (RegularCatalogBackupRequest) -> Boolean,
    onRestoreSnapshot: (RegularCatalogStore.Snapshot) -> Unit,
    ownsXmp: (RegularCatalogXmpSelection) -> Boolean,
    onSelectXmp: (RegularCatalogXmpSelection) -> Unit,
    onCloseXmp: (RegularCatalogXmpSelection) -> Unit,
    onApplyXmp: (RegularCatalogXmpSelection, RegularCatalogXmp.Patch) -> Unit,
    onFilterChange: (RegularCatalog, RegularCatalogFilters) -> Unit,
    onSortChange: (RegularCatalog.SortOrder) -> Unit,
    onMutation: (RegularCatalogMutation) -> Unit,
    onImportDng: (() -> Unit)? = null,
    onImportCameraRaw: (() -> Unit)? = null,
    onImportMultipleCameraRaw: (() -> Unit)? = null
) {
    fun mutateRegularCatalog(
        success: String,
        selectAfter: UUID? = null,
        selectCollectionAfter: UUID? = null,
        selectedTarget: RegularCatalogItemTarget? = null,
        selectedCollectionTarget: RegularCatalogCollectionTarget? = null,
        unchanged: String? = null,
        change: suspend (RegularCatalog) -> RegularCatalog.Update
    ) {
        onMutation(RegularCatalogMutation(success, selectAfter, selectCollectionAfter, selectedTarget,
            selectedCollectionTarget, unchanged = unchanged, change = change))
    }

    var originalExif by remember { mutableStateOf<RegularCatalogItemTarget?>(null) }
    val scanningDuplicates = onCancelDuplicates != null
    val operationInProgress = busy || pickerPending || scanningDuplicates || originalExif != null
    val selectedItem = selectedItemId?.let { snapshot?.catalog?.item(it) }
    val selectedSource = selectedItem?.sourceAssetId?.let { snapshot?.catalog?.sourceAsset(it) }
    val canReadOriginalJpeg = selectedSource != null && selectedSource.precisionFormat == null
    val exifKind = selectedSource?.originalExifKind()
    val canReadOriginalExif = exifKind != null
    val originalMetadataFormat = selectedSource?.precisionFormat
    val canReadOriginalIptc = canReadOriginalJpeg ||
        originalMetadataFormat == RegularPrecisionFormat.TIFF16 || originalMetadataFormat == RegularPrecisionFormat.DNG
    val canReadOriginalXmp = canReadOriginalIptc || originalMetadataFormat == RegularPrecisionFormat.PNG16
    val mayOpenExif by rememberUpdatedState(canReadOriginalExif && !operationInProgress &&
        backupRequest == null && xmpSelection == null && duplicateReport == null && !showBatch)
    val shownExif = originalExif?.takeIf {
        it.matches(selectedItem) && canReadOriginalExif && backupRequest == null &&
            xmpSelection == null && duplicateReport == null && !showBatch
    }
    LaunchedEffect(originalExif, shownExif) {
        if (shownExif == null) originalExif = null
    }

    fun openMetadata(target: RegularCatalogItemTarget, origin: CatalogMetadataOrigin) {
        val current = snapshot ?: return
        val item = current.catalog.item(target.itemId)
        if (item != null && target.matches(item)) {
            onSelectXmp(RegularCatalogXmpSelection(current, item, origin))
        }
    }

    BackHandler {
        when {
            originalExif != null -> originalExif = null
            onCancelDuplicates != null -> onCancelDuplicates()
            duplicateReport != null -> onCloseDuplicates()
            !operationInProgress -> onClose()
        }
    }
    if (snapshot == null) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp)) {
            Text(status ?: "Reading catalog…", color = EditorWhite)
            if (unreadable != null) {
                TextButton(onClick = onOpenBackup, enabled = !operationInProgress && backupRequest == null) {
                    Text("Recover catalog from backup…")
                }
            }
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
            sort = sort,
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
                onImportMultiplePhotos = { if (!operationInProgress) onImportMultiplePhotos() },
                onImportDng = onImportDng?.let { importDng -> { if (!operationInProgress) importDng() } },
                onImportCameraRaw = onImportCameraRaw?.let { importRaw -> { if (!operationInProgress) importRaw() } },
                onImportMultipleCameraRaw = onImportMultipleCameraRaw?.let { importRaw ->
                    { if (!operationInProgress) importRaw() }
                },
                onSelectItem = onSelectItem,
                onSelectCollection = onSelectCollection,
                onFolderMutation = { if (!operationInProgress) onMutation(it) },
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
                onAddPhotosToCollection = { collection, photos ->
                    mutateRegularCatalog("Selected photos added to the collection.", selectedCollectionTarget = collection) {
                        it.addCollectionMembers(collection.collectionId, collection.collectionVersion,
                            photos.associate { photo -> photo.itemId to photo.itemVersion })
                    }
                },
                onRatePhotos = { photos, rating ->
                    mutateRegularCatalog("Ratings updated.",
                        unchanged = "The selected photos already match the chosen rating.") { catalog ->
                        catalog.rateItems(photos.associate { it.itemId to it.itemVersion }, rating)
                    }
                },
                onLabelPhotos = { photos, label ->
                    mutateRegularCatalog("Color labels updated.",
                        unchanged = "The selected photos already match the chosen color label.") { catalog ->
                        for (target in photos) {
                            val item = catalog.item(target.itemId)
                                ?: return@mutateRegularCatalog RegularCatalog.Update.Rejected(RegularCatalog.Rejection.MISSING)
                            if (!target.matches(item)) {
                                return@mutateRegularCatalog RegularCatalog.Update.Rejected(RegularCatalog.Rejection.STALE)
                            }
                        }
                        catalog.labelItems(photos.associate { it.itemId to it.itemVersion }, label)
                    }
                },
                onFlagPhotos = { photos, flag ->
                    mutateRegularCatalog("Flags updated.",
                        unchanged = "The selected photos already match the chosen flag.") { catalog ->
                        for (target in photos) {
                            val item = catalog.item(target.itemId)
                                ?: return@mutateRegularCatalog RegularCatalog.Update.Rejected(RegularCatalog.Rejection.MISSING)
                            if (!target.matches(item)) {
                                return@mutateRegularCatalog RegularCatalog.Update.Rejected(RegularCatalog.Rejection.STALE)
                            }
                        }
                        catalog.flagItems(photos.associate { it.itemId to it.itemVersion }, flag)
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
                onCreateEmptyCollection = { expected, name ->
                    val id = UUID.randomUUID()
                    mutateRegularCatalog("Collection created.", selectCollectionAfter = id) { current ->
                        if (current === expected) current.createCollection(id, name)
                        else RegularCatalog.Update.Rejected(RegularCatalog.Rejection.STALE)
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
                onSidecar = { openMetadata(it, CatalogMetadataOrigin.SIDECAR) },
                onReadOriginalIptc = if (canReadOriginalIptc) {
                    { target -> openMetadata(target, CatalogMetadataOrigin.ORIGINAL_IPTC) }
                } else null,
                onReadOriginalXmp = if (canReadOriginalXmp) {
                    { target -> openMetadata(target, CatalogMetadataOrigin.ORIGINAL_XMP) }
                } else null,
                originalExifLabel = "View original ${exifKind ?: "JPEG"} EXIF…",
                originalXmpLabel = "Read ${CatalogMetadataOrigin.ORIGINAL_XMP.titleFor(originalMetadataFormat)}…",
                originalIptcLabel = "Read ${CatalogMetadataOrigin.ORIGINAL_IPTC.titleFor(originalMetadataFormat)}…",
                onReadOriginalExif = if (canReadOriginalExif) {
                    { target ->
                        if (mayOpenExif && originalExif == null && target.matches(selectedItem)) originalExif = target
                    }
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
                onPasteAdjustments = { copied, target, scopes ->
                    val anchor = RegularCatalogAdjustments.Anchor(target.itemId, target.itemVersion,
                        target.sourceAssetId, target.revisionId)
                    val destination = RegularCatalogAdjustments.Destination(anchor, UUID.randomUUID())
                    mutateRegularCatalog("Adjustments pasted.", selectedTarget = target) { current ->
                        RegularCatalogAdjustments.paste(current, copied, destination, scopes)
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
        if (shownExif != null && selectedSource != null && exifKind != null) key(shownExif, selectedSource) {
            RegularCatalogOriginalExifDialog(selectedSource, exifKind) {
                if (originalExif == shownExif) originalExif = null
            }
        }
    }
    backupRequest?.takeUnless { showBatch }?.let { request ->
        key(request) {
            val recovery = request.unreadable
            val reviewedCatalog = if (recovery == null) snapshot
                else if (snapshot == null && unreadable == recovery) remember {
                    RegularCatalogStore.Snapshot(RegularCatalog.empty(), identity = null)
                } else null
            if (reviewedCatalog != null) {
                RegularCatalogBackupDialog(
                    snapshot = reviewedCatalog,
                    editorSource = editorSource,
                    store = catalogStore,
                    sourceLimit = sourceLimit,
                    onSnapshot = onRestoreSnapshot,
                    onClose = { onCloseBackup(request) },
                    targetedRepair = request.targeted,
                    ownsBackupTarget = { ownsBackupTarget(request) },
                    unreadable = recovery
                )
            }
        }
    }
    if (snapshot != null && !showBatch) {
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


private fun RegularCatalog.SourceAsset.originalExifKind(): String? = when {
    isRaw -> "RAW"
    precisionFormat == RegularPrecisionFormat.TIFF16 -> "TIFF"
    precisionFormat == RegularPrecisionFormat.PNG16 -> "PNG"
    precisionFormat == null -> "JPEG"
    else -> null
}

@Composable
private fun RegularCatalogOriginalExifDialog(source: RegularCatalog.SourceAsset, kind: String, onClose: () -> Unit) {
    val context = LocalContext.current
    var metadata by remember(source) { mutableStateOf<RegularJpegMetadata.Inspection?>(null) }
    var failed by remember(source) { mutableStateOf(false) }
    LaunchedEffect(context, source) {
        try {
            val uri = Uri.parse(source.uri)
            val expected = RegularJpegMetadata.Source(source.sha256, source.byteLength)
            metadata = if (source.precisionFormat != null) {
                readVerifiedCatalogBytes(context, uri, CatalogMediaIdentity(expected.sha256, expected.bytes)) {
                    file, _, checkActive ->
                    if (source.precisionFormat == RegularPrecisionFormat.PNG16) {
                        RegularJpegMetadata.inspectVerifiedPngExif(file, expected, checkActive)
                    } else RegularJpegMetadata.inspectVerifiedExif(file, expected, checkActive)
                }
            } else withContext(Dispatchers.IO) {
                val operation = currentCoroutineContext()
                RegularJpegMetadata.inspect(context, uri, expected) { operation.ensureActive() }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Original $kind EXIF") },
        text = {
            val info = metadata
            when {
                failed -> Text("The catalog original changed or its $kind EXIF could not be read.")
                info == null -> Text("Reading the original $kind…")
                else -> Column(
                    Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Text("Orientation · ${info.orientationText}")
                    if (kind == "PNG" && info.values.isEmpty()) Text("No supported EXIF fields were found.")
                    for ((field, value) in info.values) Text("${field.label} · $value")
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close details") } }
    )
}
