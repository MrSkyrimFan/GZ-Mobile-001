package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.RegularCatalog
import com.greenezone.gzphotoeditor.editor.RegularCatalogAdjustments
import com.greenezone.gzphotoeditor.editor.RegularCatalogDuplicates
import java.util.UUID

internal data class RegularCatalogItemTarget(
    val itemId: UUID,
    val itemVersion: Long,
    val sourceAssetId: UUID,
    val revisionId: UUID
)

internal data class RegularCatalogCollectionTarget(val collectionId: UUID, val collectionVersion: Long) {
    fun matchesManual(collection: RegularCatalog.Collection?): Boolean = collection != null &&
        collection.id == collectionId && collection.version == collectionVersion && collection.rule == null
}

internal data class RegularCatalogPanelActions(
    val onClose: () -> Unit,
    val onImportPhotos: () -> Unit,
    val onSelectItem: (UUID) -> Unit,
    val onSelectCollection: (UUID?) -> Unit,
    val onOpenItem: (RegularCatalogItemTarget) -> Unit,
    val onOpenOriginal: (RegularCatalogItemTarget) -> Unit,
    val onVirtualCopy: (RegularCatalogItemTarget, String) -> Unit,
    val onRename: (RegularCatalogItemTarget, String) -> Unit,
    val onRemoveFromCollection: (RegularCatalogItemTarget, RegularCatalogCollectionTarget) -> Unit,
    val onAddCurrentPhoto: (() -> Unit)? = null,
    val onBatchExport: (() -> Unit)? = null,
    val onEditMetadata: ((RegularCatalogItemTarget, RegularCatalog.Metadata) -> Unit)? = null,
    val onFilterChange: ((RegularCatalogFilters) -> Unit)? = null,
    val offerCurrentEditsCopy: (RegularCatalogItemTarget) -> ((String) -> Unit)? = { null },
    val onFindDuplicates: (() -> Unit)? = null,
    val onCancelDuplicates: (() -> Unit)? = null,
    val onCloseDuplicates: (() -> Unit)? = null,
    val onSaveSmartCollection: ((RegularCatalogCollectionTarget?, String, RegularCatalog.SmartRule) -> Unit)? = null,
    val onDeleteSmartCollection: ((RegularCatalogCollectionTarget) -> Unit)? = null,
    val onSyncAdjustments: ((RegularCatalogAdjustments.Anchor, List<RegularCatalogAdjustments.Anchor>,
        Set<RegularCatalogAdjustments.Scope>) -> Unit)? = null,
    val onPasteAdjustments: ((RegularCatalogAdjustments.CopiedAdjustments, RegularCatalogItemTarget,
        Set<RegularCatalogAdjustments.Scope>) -> Unit)? = null,
    val onBackup: (() -> Unit)? = null,
    val onSidecar: ((RegularCatalogItemTarget) -> Unit)? = null,
    val onSaveStack: ((RegularCatalogStackEdit) -> Unit)? = null,
    val onUnstack: ((RegularCatalogStackTarget) -> Unit)? = null,
    val onImportDng: (() -> Unit)? = null,
    val onImportCameraRaw: (() -> Unit)? = null,
    val onImportMultipleCameraRaw: (() -> Unit)? = null,
    val onAddToCollection: ((RegularCatalogItemTarget, RegularCatalogCollectionTarget) -> Unit)? = null,
    val onAddPhotosToCollection: ((RegularCatalogCollectionTarget, List<RegularCatalogItemTarget>) -> Unit)? = null,
    val onRatePhotos: ((List<RegularCatalogItemTarget>, Int) -> Unit)? = null,
    val onCreateCollection: ((RegularCatalogItemTarget, String) -> Unit)? = null,
    val onCreateEmptyCollection: ((RegularCatalog, String) -> Unit)? = null,
    val onRenameManualCollection: ((RegularCatalogCollectionTarget, String) -> Unit)? = null,
    val onDeleteManualCollection: ((RegularCatalogCollectionTarget) -> Unit)? = null,
    val onReadOriginalXmp: ((RegularCatalogItemTarget) -> Unit)? = null,
    val onReadOriginalIptc: ((RegularCatalogItemTarget) -> Unit)? = null,
    val onReadOriginalExif: ((RegularCatalogItemTarget) -> Unit)? = null,
    val onSortChange: ((RegularCatalog.SortOrder) -> Unit)? = null,
    val onRepairOriginal: ((RegularCatalogItemTarget) -> Unit)? = null,
    val onImportMultiplePhotos: (() -> Unit)? = null,
    val onFolderMutation: ((RegularCatalogMutation) -> Unit)? = null,
    val originalXmpLabel: String = "Read XMP from original JPEG…",
    val originalIptcLabel: String = "Read IPTC from original JPEG…",
    val originalExifLabel: String = "View original JPEG EXIF…",
    val onFlagPhotos: ((List<RegularCatalogItemTarget>, RegularCatalog.Flag) -> Unit)? = null,
    val onLabelPhotos: ((List<RegularCatalogItemTarget>, RegularCatalog.ColorLabel?) -> Unit)? = null
)

internal object RegularCatalogPanelTags {
    const val PANEL = "regular-catalog-panel"
    const val RATE_PHOTOS = "regular-catalog-rate-photos"
    const val GROUP_RATING = "regular-catalog-group-rating"
    const val FLAG_PHOTOS = "regular-catalog-flag-photos"
    const val GROUP_FLAG = "regular-catalog-group-flag"
    const val LABEL_PHOTOS = "regular-catalog-label-photos"
    const val GROUP_LABEL = "regular-catalog-group-label"
    const val STATUS = "regular-catalog-status"
    const val LIST = "regular-catalog-list"
    const val IMPORT = "regular-catalog-import"
    const val IMPORT_MULTIPLE = "regular-catalog-import-multiple"
    const val IMPORT_MULTIPLE_CAMERA_RAW = "regular-catalog-import-raw-set"
    const val IMPORT_DNG = "regular-catalog-import-dng"
    const val IMPORT_CAMERA_RAW = "regular-catalog-import-camera-raw"
    const val ADD_CURRENT = "regular-catalog-add-current"
    const val CLOSE = "regular-catalog-close"
    const val FILTER = "regular-catalog-filter"
    const val SORT = "regular-catalog-sort"
    const val OPEN_EDITS = "regular-catalog-open-edits"
    const val OPEN_ORIGINAL = "regular-catalog-open-original"
    const val REPAIR_ORIGINAL = "regular-catalog-repair-original"
    const val COPY = "regular-catalog-copy"
    const val COPY_CURRENT_EDITS = "regular-catalog-copy-current-edits"
    const val RENAME = "regular-catalog-rename"
    const val ADD_MEMBERSHIP = "regular-catalog-add-membership"
    const val CREATE_COLLECTION = "regular-catalog-create-collection"
    const val CREATE_EMPTY_COLLECTION = "regular-catalog-create-empty-collection"
    const val MANAGE_COLLECTION = "regular-catalog-manage-collection"
    const val MANUAL_COLLECTION_NAME = "regular-catalog-manual-collection-name"
    const val SAVE_MANUAL_COLLECTION = "regular-catalog-save-manual-collection"
    const val REMOVE_MANUAL_COLLECTION = "regular-catalog-remove-manual-collection"
    const val CONFIRM_REMOVE_MANUAL_COLLECTION = "regular-catalog-confirm-remove-manual-collection"
    const val CANCEL_MANUAL_COLLECTION = "regular-catalog-cancel-manual-collection"
    const val REMOVE_MEMBERSHIP = "regular-catalog-remove-membership"
    const val NAME = "regular-catalog-name"
    const val SUBMIT_NAME = "regular-catalog-submit-name"
    const val CANCEL_NAME = "regular-catalog-cancel-name"
    const val FIND_DUPLICATES = "regular-catalog-find-duplicates"
    const val CLOSE_DUPLICATES = "regular-catalog-close-duplicates"
    const val CREATE_SMART = "regular-catalog-smart-create"
    const val EDIT_SMART = "regular-catalog-smart-edit"
    const val SYNC = "regular-catalog-sync"
    const val COPY_ADJUSTMENTS = "regular-catalog-copy-adjustments"
    const val PASTE_ADJUSTMENTS = "regular-catalog-paste-adjustments"
    const val BACKUP = "regular-catalog-backup"
    const val XMP_SIDECAR = "regular-catalog-xmp-sidecar"
    const val IPTC_ORIGINAL = "regular-catalog-iptc-original"
    const val XMP_ORIGINAL = "regular-catalog-xmp-original"
    const val EXIF_ORIGINAL = "regular-catalog-exif-original"

    fun item(id: UUID) = "regular-catalog-item-$id"

    fun sort(order: RegularCatalog.SortOrder) = "$SORT-${order.name.lowercase()}"

    fun collection(id: UUID?) = "regular-catalog-collection-" + (id?.toString() ?: "all")

    fun membershipCollection(id: UUID) = "regular-catalog-membership-$id"

    fun collectionCandidate(id: UUID) = "regular-catalog-candidate-$id"
}

/**
 * Catalog browser surface. Selection and all operations belong to the host.
 * Selecting a row only reveals its actions. Publishing work or opening a source is explicit.
 */
@Composable
internal fun RegularCatalogPanel(
    catalog: RegularCatalog,
    selectedItemId: UUID?,
    selectedCollectionId: UUID?,
    actions: RegularCatalogPanelActions,
    modifier: Modifier = Modifier,
    busy: Boolean = false,
    status: String? = null,
    filters: RegularCatalogFilters = RegularCatalogFilters(),
    duplicateReport: RegularCatalogDuplicates.Report? = null,
    sort: RegularCatalog.SortOrder = RegularCatalog.SortOrder.ADDED
) {
    var showStacks by remember { mutableStateOf(false) }
    var collectionChooser by remember { mutableStateOf(false) }
    var filterDialog by remember { mutableStateOf<Any?>(null) }
    var folderDialog by remember { mutableStateOf<Any?>(null) }
    var sortDialog by remember { mutableStateOf<Any?>(null) }
    var smartDraft by remember { mutableStateOf<SmartCollectionDraft?>(null) }
    var deleteSmart by remember { mutableStateOf<SmartCollectionDraft?>(null) }
    var syncDraft by remember { mutableStateOf<CatalogSyncDraft?>(null) }
    var copiedAdjustments by remember { mutableStateOf<RegularCatalogAdjustments.CopiedAdjustments?>(null) }
    var pasteDraft by remember { mutableStateOf<CatalogPasteDraft?>(null) }
    val mounted = remember { mutableStateOf(false) }
    var nameDraft by remember { mutableStateOf<NameDraft?>(null) }
    var membershipDraft by remember { mutableStateOf<CatalogMembershipDraft?>(null) }
    var manualCollectionDraft by remember { mutableStateOf<ManualCollectionDraft?>(null) }
    var emptyCollectionDraft by remember { mutableStateOf<EmptyCollectionDraft?>(null) }
    val cullingScope = selectedCollectionId to filters
    val liveCullingScope by rememberUpdatedState(cullingScope)
    var cullingDraft by remember(cullingScope) { mutableStateOf<CatalogCullingDraft<*>?>(null) }
    val hasCatalogForeground = {
        !showStacks && filterDialog == null && folderDialog == null && sortDialog == null &&
            smartDraft == null && deleteSmart == null &&
            syncDraft == null && pasteDraft == null && nameDraft == null && membershipDraft == null &&
            manualCollectionDraft == null && emptyCollectionDraft == null && cullingDraft == null
    }
    val selectedTarget = selectedItemId?.let(catalog::item)?.target()
    val liveSelectedTarget by rememberUpdatedState(selectedTarget)
    val liveCatalog by rememberUpdatedState(catalog)
    val liveActionsEnabled by rememberUpdatedState(!busy)
    DisposableEffect(Unit) {
        mounted.value = true
        onDispose {
            mounted.value = false
            pasteDraft = null
            copiedAdjustments = null
            membershipDraft = null
            nameDraft = null
            manualCollectionDraft = null
            emptyCollectionDraft = null
            cullingDraft = null
            filterDialog = null
            folderDialog = null
            sortDialog = null
            syncDraft = null
            smartDraft = null
            deleteSmart = null
        }
    }
    LaunchedEffect(selectedTarget) {
        if (nameDraft?.target != selectedTarget) nameDraft = null
        if (membershipDraft?.target != selectedTarget) membershipDraft = null
        if (syncDraft?.target != selectedTarget) syncDraft = null
        if (pasteDraft?.target != selectedTarget) pasteDraft = null
    }
    val startMembership: ((RegularCatalogItemTarget) -> Unit)? =
        if (actions.onAddToCollection != null && actions.onCreateCollection != null) ({ target ->
            if (liveActionsEnabled && liveSelectedTarget == target) membershipDraft = CatalogMembershipDraft(target)
        }) else null
    val startSync = if (actions.onSyncAdjustments != null && catalog.itemCount > 1) ({
        item: RegularCatalog.Item ->
        if (liveActionsEnabled && syncDraft == null && liveSelectedTarget == item.target()) {
            syncDraft = CatalogSyncDraft(item, catalog)
        }
    }) else null
    fun ownsAdjustmentAction(target: RegularCatalogItemTarget) =
        mounted.value && liveActionsEnabled && liveSelectedTarget == target && hasCatalogForeground()
    val copyAdjustments: ((RegularCatalog.Item) -> Unit)? = if (actions.onPasteAdjustments != null) ({ item: RegularCatalog.Item ->
        if (ownsAdjustmentAction(item.target())) {
            copiedAdjustments = RegularCatalogAdjustments.copy(liveCatalog, RegularCatalogAdjustments.Anchor.of(item))
        }
    }) else null
    val pasteAdjustments: ((RegularCatalog.Item) -> Unit)? = copiedAdjustments?.let { copied ->
        { item: RegularCatalog.Item ->
            val target = item.target()
            if (copiedAdjustments === copied && ownsAdjustmentAction(target)) {
                val anchor = RegularCatalogAdjustments.Anchor.of(item)
                pasteDraft = CatalogPasteDraft(target, item.metadata.name, copied,
                    RegularCatalogAdjustments.compatiblePaste(liveCatalog, copied, anchor))
            }
        }
    }
    val collections = remember(catalog) { catalog.collections() }
    val activeCollection = selectedCollectionId?.let(catalog::collection)
    val activeFolder = filters.folderId?.let(catalog::folder)
    val manualTarget = activeCollection?.takeIf { it.rule == null }?.target()
    val liveManualTarget by rememberUpdatedState(manualTarget)
    val smartTarget = activeCollection?.takeIf { it.rule != null }?.target()
    val liveSmartTarget by rememberUpdatedState(smartTarget)
    LaunchedEffect(catalog) {
        if (emptyCollectionDraft?.catalog !== catalog) emptyCollectionDraft = null
    }
    LaunchedEffect(manualTarget) {
        if (manualCollectionDraft?.target != manualTarget) manualCollectionDraft = null
    }
    LaunchedEffect(smartTarget) {
        if (smartDraft?.target?.let { it != smartTarget } == true) smartDraft = null
        if (deleteSmart?.target != smartTarget) deleteSmart = null
    }

    fun chooseCollection(id: UUID?) {
        collectionChooser = false
        manualCollectionDraft = null
        smartDraft = null
        deleteSmart = null
        actions.onSelectCollection(id)
    }

    val visible = remember(catalog, selectedCollectionId, filters, sort) {
        catalog.query(filters.query(selectedCollectionId), sort)
    }
    fun canStartCulling() = mounted.value && liveActionsEnabled && liveCullingScope == cullingScope &&
        liveCatalog === catalog && hasCatalogForeground()

    Surface(modifier.fillMaxWidth().testTag(RegularCatalogPanelTags.PANEL)) {
        Column {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("Catalog", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                actions.onBatchExport?.takeIf {
                    duplicateReport == null && actions.onCancelDuplicates == null
                }?.let { openBatch ->
                    TextButton(onClick = openBatch, enabled = !busy,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("regular-catalog-batch-export")) {
                        Text("Batch export…")
                    }
                }
                val cancel = actions.onCancelDuplicates
                if (cancel != null) {
                    TextButton(onClick = cancel, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Cancel check")
                    }
                } else {
                    TextButton(onClick = actions.onClose, enabled = !busy,
                        modifier = Modifier.heightIn(min = 48.dp).testTag(RegularCatalogPanelTags.CLOSE)) {
                        Text("Close")
                    }
                }
            }
            val feedback = status?.takeIf(String::isNotBlank) ?: if (busy) "Working…" else null
            if (feedback != null) {
                Text(feedback, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
                        .testTag(RegularCatalogPanelTags.STATUS).semantics { liveRegion = LiveRegionMode.Polite })
            }
            copiedAdjustments?.let { copied ->
                Text("Copied adjustments from “${copied.name}”.", style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite })
            }
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 640.dp).testTag(RegularCatalogPanelTags.LIST),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (duplicateReport != null) {
                    item(key = RegularCatalogPanelTags.CLOSE_DUPLICATES) {
                        actions.onCloseDuplicates?.let {
                            CatalogAction("Back to catalog", RegularCatalogPanelTags.CLOSE_DUPLICATES, !busy, it)
                        }
                    }
                    item(key = "duplicate-summary") {
                        val count = duplicateReport.groups.size
                        val result = when (count) {
                            0 -> "No byte-verified duplicates found."
                            1 -> "1 verified duplicate group"
                            else -> "$count verified duplicate groups"
                        }
                        Text(result, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(12.dp))
                        val unavailable = duplicateReport.unavailableSources
                        if (unavailable > 0) {
                            Text("Files that changed or could not be read: $unavailable",
                                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 12.dp))
                        }
                    }
                    duplicateReport.groups.forEachIndexed { index, group ->
                        item(key = "duplicate-group-$index") {
                            Text("${group.itemIds.size} registered sources with matching bytes",
                                style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(12.dp))
                        }
                        items(group.itemIds, key = { RegularCatalogPanelTags.item(it) }) { itemId ->
                            catalog.item(itemId)?.let { item ->
                                CatalogItem(item, item.id == selectedItemId, null, null, busy, actions,
                                    startSync, copyAdjustments, pasteAdjustments,
                                    hasCatalogForeground = hasCatalogForeground) {
                                    nameDraft = it
                                }
                            }
                        }
                    }
                    return@LazyColumn
                }
                item(key = "import") {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CatalogAction("Import one photo…", RegularCatalogPanelTags.IMPORT, !busy,
                            actions.onImportPhotos, Modifier.weight(1f))
                        actions.onAddCurrentPhoto?.let { add ->
                            CatalogAction("Add current photo", RegularCatalogPanelTags.ADD_CURRENT, !busy,
                                add, Modifier.weight(1f))
                        }
                    }
                }
                actions.onImportMultiplePhotos?.let { importMultiple ->
                    item(key = RegularCatalogPanelTags.IMPORT_MULTIPLE) {
                        CatalogAction("Import multiple photos…", RegularCatalogPanelTags.IMPORT_MULTIPLE, !busy, importMultiple)
                    }
                }
                actions.onImportDng?.let { importDng ->
                    item(key = RegularCatalogPanelTags.IMPORT_DNG) {
                        CatalogAction("Import DNG photo…", RegularCatalogPanelTags.IMPORT_DNG, !busy, importDng)
                    }
                }
                actions.onImportCameraRaw?.let { importRaw ->
                    item(key = RegularCatalogPanelTags.IMPORT_CAMERA_RAW) {
                        CatalogAction("Import camera RAW…", RegularCatalogPanelTags.IMPORT_CAMERA_RAW, !busy, importRaw)
                    }
                }
                actions.onImportMultipleCameraRaw?.let { importRaw ->
                    item(key = RegularCatalogPanelTags.IMPORT_MULTIPLE_CAMERA_RAW) {
                        CatalogAction("Import camera RAW set…", RegularCatalogPanelTags.IMPORT_MULTIPLE_CAMERA_RAW, !busy, importRaw)
                    }
                }
                actions.onBackup?.let { backup ->
                    item(key = RegularCatalogPanelTags.BACKUP) {
                        CatalogAction("Catalog backup…", RegularCatalogPanelTags.BACKUP, !busy, backup)
                    }
                }
                actions.onFindDuplicates?.let { scan ->
                    item(key = RegularCatalogPanelTags.FIND_DUPLICATES) {
                        CatalogAction("Find byte duplicates…", RegularCatalogPanelTags.FIND_DUPLICATES,
                            !busy && catalog.sourceCount > 1, scan)
                    }
                }
                if (actions.onFolderMutation != null && actions.onFilterChange != null) {
                    item(key = "catalog-folders") {
                        CatalogAction(activeFolder?.let { "Folder · " + it.name } ?: "Folders…",
                            "regular-catalog-folders", !busy && hasCatalogForeground(), {
                                if (liveActionsEnabled && hasCatalogForeground()) folderDialog = Any()
                            })
                    }
                }
                if (collections.isNotEmpty() || selectedCollectionId != null) {
                    item(key = RegularCatalogPanelTags.FILTER) {
                        val filterName = activeCollection?.name ?: if (selectedCollectionId == null) "All photos"
                            else "Collection unavailable"
                        CatalogAction(
                            if (collectionChooser) "Hide collections" else filterName,
                            RegularCatalogPanelTags.FILTER, !busy, { collectionChooser = !collectionChooser }
                        )
                    }
                    if (collectionChooser) {
                        item(key = RegularCatalogPanelTags.collection(null)) {
                            CatalogSelectable("All photos", selectedCollectionId == null, !busy,
                                RegularCatalogPanelTags.collection(null), { chooseCollection(null) })
                        }
                        items(collections, key = { RegularCatalogPanelTags.collection(it.id) }) { collection ->
                            CatalogSelectable(collection.name, selectedCollectionId == collection.id, !busy,
                                RegularCatalogPanelTags.collection(collection.id), { chooseCollection(collection.id) },
                                collection.rule?.let {
                                    buildList {
                                        add("Smart collection")
                                        if (it.favoritesOnly) add("Favorites only")
                                        it.colorLabel?.let { color -> add(color.label + " label") }
                                    }.joinToString(" · ")
                                })
                        }
                    }
                }
                if (activeCollection != null && manualTarget != null &&
                    actions.onRenameManualCollection != null && actions.onDeleteManualCollection != null) {
                    item(key = RegularCatalogPanelTags.MANAGE_COLLECTION) {
                        CatalogAction("Manage collection…", RegularCatalogPanelTags.MANAGE_COLLECTION, !busy, {
                            if (liveActionsEnabled && liveManualTarget == manualTarget && manualCollectionDraft == null) {
                                manualCollectionDraft = ManualCollectionDraft(activeCollection)
                            }
                        })
                    }
                }
                if (actions.onCreateEmptyCollection != null) {
                    item(key = RegularCatalogPanelTags.CREATE_EMPTY_COLLECTION) {
                        CatalogAction("New collection…", RegularCatalogPanelTags.CREATE_EMPTY_COLLECTION,
                            !busy && hasCatalogForeground() && catalog.collectionCount < RegularCatalog.MAX_COLLECTIONS, {
                                if (mounted.value && liveActionsEnabled && hasCatalogForeground() && liveCatalog === catalog) {
                                    emptyCollectionDraft = EmptyCollectionDraft(catalog)
                                }
                            })
                    }
                }
                if (actions.onSaveSmartCollection != null) {
                    item(key = RegularCatalogPanelTags.CREATE_SMART) {
                        CatalogAction("New smart collection…", RegularCatalogPanelTags.CREATE_SMART, !busy, {
                            if (liveActionsEnabled && smartDraft == null && deleteSmart == null) {
                                smartDraft = SmartCollectionDraft()
                            }
                        })
                    }
                    if (activeCollection != null && smartTarget != null) {
                        item(key = RegularCatalogPanelTags.EDIT_SMART) {
                            CatalogAction("Edit smart collection…", RegularCatalogPanelTags.EDIT_SMART, !busy, {
                                if (liveActionsEnabled && liveSmartTarget == smartTarget &&
                                    smartDraft == null && deleteSmart == null) {
                                    smartDraft = SmartCollectionDraft(activeCollection)
                                }
                            })
                        }
                    }
                }
                if (actions.onSaveStack != null && actions.onUnstack != null && catalog.itemCount >= 2) {
                    item(key = RegularCatalogStackTags.OPEN) {
                        CatalogAction("Photo stacks…", RegularCatalogStackTags.OPEN, !busy, { showStacks = true })
                    }
                }
                if (actions.onFilterChange != null) {
                    item(key = "metadata-filters") {
                        val filterCount = listOf(
                            filters.minimumRating != 0, filters.flag != null, filters.tags.isNotEmpty(),
                            filters.favoritesOnly, filters.colorLabel != null, filters.searchText.isNotBlank()
                        ).count { it }
                        val filterLabel = when {
                            filterCount > 1 -> "$filterCount filters active"
                            filters.favoritesOnly -> "Favorites only"
                            filters.colorLabel != null -> filters.colorLabel.label + " label filter"
                            filters.active -> "Filters active"
                            else -> "Filter photos…"
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CatalogAction(filterLabel, "regular-catalog-metadata-filter", !busy && hasCatalogForeground(), {
                                if (liveActionsEnabled && hasCatalogForeground()) filterDialog = Any()
                            }, Modifier.weight(1f))
                            if (actions.onSortChange != null) {
                                CatalogAction("Sort photos…", RegularCatalogPanelTags.SORT,
                                    !busy && hasCatalogForeground(), {
                                    if (liveActionsEnabled && hasCatalogForeground()) sortDialog = Any()
                                }, Modifier.weight(1f))
                            }
                        }
                    }
                }
                if (visible.size > 1 && actions.onRatePhotos != null) {
                    item(key = RegularCatalogPanelTags.RATE_PHOTOS) {
                        CatalogAction("Rate photos…", RegularCatalogPanelTags.RATE_PHOTOS,
                            !busy && hasCatalogForeground(), {
                                if (canStartCulling()) {
                                    cullingDraft = CatalogCullingDraft.Rating(CatalogPhotoSelection(visible))
                                }
                            })
                    }
                }
                if (visible.size > 1 && actions.onFlagPhotos != null) {
                    item(key = RegularCatalogPanelTags.FLAG_PHOTOS) {
                        CatalogAction("Flag photos…", RegularCatalogPanelTags.FLAG_PHOTOS,
                            !busy && hasCatalogForeground(), {
                                if (canStartCulling()) {
                                    cullingDraft = CatalogCullingDraft.Flag(CatalogPhotoSelection(visible))
                                }
                            })
                    }
                }
                if (visible.size > 1 && actions.onLabelPhotos != null) {
                    item(key = RegularCatalogPanelTags.LABEL_PHOTOS) {
                        CatalogAction("Label photos…", RegularCatalogPanelTags.LABEL_PHOTOS,
                            !busy && hasCatalogForeground(), {
                                if (canStartCulling()) {
                                    cullingDraft = CatalogCullingDraft.Label(CatalogPhotoSelection(visible))
                                }
                            })
                    }
                }
                if (visible.isEmpty()) {
                    item(key = "empty") {
                        Text(when {
                            activeFolder != null && activeCollection != null && filters.active ->
                                "No photos match this folder, collection and filters together. Change one to broaden results."
                            activeFolder != null && activeCollection != null ->
                                "No photos match both this folder and collection. Choose All photos or another folder."
                            filters.active -> "No photos match these filters."
                            activeFolder != null -> "No photos in this folder."
                            selectedCollectionId == null -> "No photos in the catalog."
                            else -> "No photos in this collection."
                        },
                            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(12.dp))
                    }
                }
                items(visible, key = { RegularCatalogPanelTags.item(it.id) }) { item ->
                    val sourceName = (item.origin as? RegularCatalog.ItemOrigin.VirtualCopy)
                        ?.sourceItemId?.let(catalog::item)?.metadata?.name
                    CatalogItem(item, item.id == selectedItemId, activeCollection, sourceName, busy, actions,
                        startSync, copyAdjustments, pasteAdjustments, startMembership, hasCatalogForeground) {
                        nameDraft = it
                    }
                }
            }
        }
    }
    filterDialog?.let { dialog ->
        key(dialog) {
            fun closeFilter(): Boolean {
                if (filterDialog !== dialog || !liveActionsEnabled) return false
                filterDialog = null
                return true
            }
            actions.onFilterChange?.let { apply ->
                RegularCatalogFilterForm(filters, !busy, { closeFilter() }) {
                    if (closeFilter()) apply(it.copy(folderId = filters.folderId))
                }
            }
        }
    }
    folderDialog?.let { dialog ->
        key(dialog) {
            fun closeFolders(): Boolean {
                if (folderDialog !== dialog || !liveActionsEnabled) return false
                folderDialog = null
                return true
            }
            RegularCatalogFolders(
                catalog, activeFolder?.id, selectedItemId?.let(catalog::item), !busy,
                onClose = { closeFolders() },
                onShowPhotos = { id ->
                    if (closeFolders()) actions.onFilterChange?.invoke(filters.copy(folderId = id))
                },
                onMutation = { mutation -> if (closeFolders()) actions.onFolderMutation?.invoke(mutation) }
            )
        }
    }
    sortDialog?.let { dialog ->
        key(dialog) {
            fun closeSort(): Boolean {
                if (sortDialog !== dialog || !liveActionsEnabled) return false
                sortDialog = null
                return true
            }
            AlertDialog(
                onDismissRequest = { closeSort() },
                title = { Text("Sort photos") },
                text = {
                    Column {
                        for (order in RegularCatalog.SortOrder.entries) {
                            CatalogSelectable(order.label, order == sort, !busy, RegularCatalogPanelTags.sort(order), {
                                if (closeSort()) actions.onSortChange?.invoke(order)
                            })
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { closeSort() }, enabled = !busy) { Text("Cancel") }
                }
            )
        }
    }
    if (showStacks && actions.onSaveStack != null && actions.onUnstack != null) {
        RegularCatalogStacksDialog(catalog, busy, status, onClose = { showStacks = false },
            onSave = actions.onSaveStack, onUnstack = actions.onUnstack) { target ->
            showStacks = false
            actions.onOpenItem(target)
        }
    }
    membershipDraft?.takeIf { it.target == selectedTarget }?.let { draft ->
        fun ownsDraft() = membershipDraft === draft && liveSelectedTarget == draft.target && liveActionsEnabled
        fun closeDraft(): Boolean {
            if (!ownsDraft()) return false
            membershipDraft = null
            return true
        }
        CatalogMembershipDialog(
            item = draft.target,
            collections = collections.filter { it.rule == null },
            canCreate = catalog.collectionCount < RegularCatalog.MAX_COLLECTIONS,
            enabled = !busy,
            onCancel = { closeDraft() },
            onCreate = {
                if (closeDraft()) nameDraft = NameDraft(draft.target, NameAction.CREATE_COLLECTION, "")
            },
            onAdd = { collection ->
                if (closeDraft()) actions.onAddToCollection?.invoke(draft.target, collection)
            }
        )
    }
    emptyCollectionDraft?.takeIf { it.catalog === catalog }?.let { draft ->
        fun ownsDraft() = mounted.value && emptyCollectionDraft === draft && liveCatalog === draft.catalog && liveActionsEnabled
        CatalogNameDialog(draft.value, "New collection", "Collection name", "Create", !busy, onChange = {
            if (ownsDraft()) draft.value = it
        }, onCancel = {
            if (ownsDraft()) emptyCollectionDraft = null
        }) { value ->
            if (!ownsDraft() || draft.value.trim() != value) return@CatalogNameDialog
            emptyCollectionDraft = null
            actions.onCreateEmptyCollection?.invoke(draft.catalog, value)
        }
    }
    nameDraft?.takeIf { it.target == selectedTarget }?.let { draft ->
        fun ownsDraft() = nameDraft === draft && liveSelectedTarget == draft.target && liveActionsEnabled
        CatalogNameDialog(draft.value, draft.action.title, "Name", draft.action.submit, !busy, onChange = {
            if (ownsDraft()) draft.value = it
        }, onCancel = {
            if (ownsDraft()) nameDraft = null
        }) { value ->
            if (!ownsDraft() || draft.value.trim() != value) return@CatalogNameDialog
            nameDraft = null
            when (draft.action) {
                NameAction.RENAME -> actions.onRename(draft.target, value)
                NameAction.COPY -> actions.onVirtualCopy(draft.target, value)
                NameAction.COPY_CURRENT -> requireNotNull(draft.currentCopy)(value)
                NameAction.CREATE_COLLECTION -> actions.onCreateCollection?.invoke(draft.target, value)
            }
        }
    }
    manualCollectionDraft?.takeIf { it.target == manualTarget }?.let { draft ->
        fun ownsDraft() = mounted.value && manualCollectionDraft === draft &&
            liveManualTarget == draft.target && liveActionsEnabled
        val addition = draft.addition
        val addPhotos = actions.onAddPhotosToCollection
        if (addition != null && addPhotos != null) {
            fun ownsAddition() = ownsDraft() && draft.addition === addition
            CatalogCollectionPhotosDialog(draft.collection.name, addition, !busy,
                onCancel = { if (ownsAddition()) draft.addition = null },
                onAdd = {
                    if (ownsAddition() && addition.checked.isNotEmpty()) {
                        val selected = addition.selectedTargets()
                        manualCollectionDraft = null
                        addPhotos(draft.target, selected)
                    }
                })
        } else {
            fun ownsManager() = ownsDraft() && draft.addition == null
            CatalogManualCollectionDialog(draft, !busy,
                onName = { if (ownsManager()) draft.name = it },
                onCancel = { if (ownsManager()) manualCollectionDraft = null },
                onRename = { name ->
                    if (ownsManager() && draft.name.trim() == name) {
                        manualCollectionDraft = null
                        actions.onRenameManualCollection?.invoke(draft.target, name)
                    }
                },
                onChoosePhotos = if (addPhotos != null && catalog.itemCount > draft.collection.itemIds.size) {
                    {
                        if (ownsManager()) {
                            val available = liveCatalog.query().filterNot { it.id in draft.collection.itemIds }
                            draft.addition = CatalogPhotoSelection(available)
                        }
                    }
                } else null,
                onAskRemove = {
                    if (ownsManager()) manualCollectionDraft = ManualCollectionDraft(draft.collection, confirmingRemoval = true)
                },
                onRemove = {
                    if (ownsManager()) {
                        manualCollectionDraft = null
                        actions.onDeleteManualCollection?.invoke(draft.target)
                    }
                }
            )
        }
    }
    cullingDraft?.let { draft ->
        fun ownsDraft() = mounted.value && liveActionsEnabled && liveCullingScope == cullingScope &&
            cullingDraft === draft
        fun takeTargets(): List<RegularCatalogItemTarget>? {
            if (!ownsDraft() || draft.photos.checked.isEmpty()) return null
            val targets = draft.photos.selectedTargets()
            cullingDraft = null
            return targets
        }
        val cancel: () -> Unit = { if (ownsDraft()) cullingDraft = null }
        when (draft) {
            is CatalogCullingDraft.Rating -> actions.onRatePhotos?.let { rate ->
                CatalogCullingDialog(draft, !busy, cancel) { rating ->
                    takeTargets()?.let { rate(it, rating) }
                }
            }
            is CatalogCullingDraft.Flag -> actions.onFlagPhotos?.let { flag ->
                CatalogCullingDialog(draft, !busy, cancel) { value ->
                    takeTargets()?.let { flag(it, value) }
                }
            }
            is CatalogCullingDraft.Label -> actions.onLabelPhotos?.let { label ->
                CatalogCullingDialog(draft, !busy, cancel) { value ->
                    takeTargets()?.let { label(it, value.color) }
                }
            }
        }
    }
    syncDraft?.takeIf { it.target == selectedTarget }?.let { draft ->
        fun ownsDraft() = syncDraft === draft && liveSelectedTarget == draft.target && liveActionsEnabled
        RegularCatalogSyncDialog(draft.source, draft.catalog, !busy, onCancel = {
            if (ownsDraft()) syncDraft = null
        }) { targets, scopes ->
            if (ownsDraft()) {
                syncDraft = null
                actions.onSyncAdjustments?.invoke(RegularCatalogAdjustments.Anchor.of(draft.source), targets, scopes)
            }
        }
    }
    pasteDraft?.takeIf { it.target == selectedTarget }?.let { draft ->
        key(draft) {
            fun ownsDraft() = mounted.value && pasteDraft === draft && copiedAdjustments === draft.copied &&
                liveSelectedTarget == draft.target && liveActionsEnabled
            RegularCatalogPasteDialog(draft.copied, draft.targetName, draft.compatible, !busy, onCancel = {
                if (ownsDraft()) pasteDraft = null
            }) { scopes ->
                if (ownsDraft() && draft.compatible && scopes.isNotEmpty()) {
                    pasteDraft = null
                    actions.onPasteAdjustments?.invoke(draft.copied, draft.target, scopes)
                }
            }
        }
    }
    smartDraft?.takeIf { it.target == null || it.target == smartTarget }?.let { draft ->
        fun consumeDraft(): Boolean {
            if (smartDraft !== draft || !liveActionsEnabled ||
                (draft.target != null && liveSmartTarget != draft.target)) return false
            smartDraft = null
            return true
        }
        val requestDelete = if (draft.target != null && actions.onDeleteSmartCollection != null) ({
            if (consumeDraft()) deleteSmart = draft
        }) else null
        RegularCatalogSmartCollectionForm(draft.initial, !busy, { consumeDraft() }, requestDelete) { name, rule ->
            if (consumeDraft()) actions.onSaveSmartCollection?.invoke(draft.target, name, rule)
        }
    }
    deleteSmart?.takeIf { it.target != null && it.target == smartTarget }?.let { draft ->
        val collection = requireNotNull(draft.initial)
        val target = requireNotNull(draft.target)
        fun consumeRemoval(): Boolean {
            if (deleteSmart !== draft || liveSmartTarget != target || !liveActionsEnabled) return false
            deleteSmart = null
            return true
        }
        AlertDialog(onDismissRequest = { consumeRemoval() },
            title = { Text("Delete smart collection?") },
            text = { Text("Remove “${collection.name}” from the catalog. Its photos and edits stay in the catalog.") },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    if (consumeRemoval()) actions.onDeleteSmartCollection?.invoke(target)
                }, modifier = Modifier.testTag("regular-catalog-smart-confirm-delete")) { Text("Delete collection") }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { consumeRemoval() }) { Text("Cancel") }
            }
        )
    }
}

private data class CatalogSyncDraft(val source: RegularCatalog.Item, val catalog: RegularCatalog) {
    val target = source.target()
}

private class CatalogPasteDraft(
    val target: RegularCatalogItemTarget,
    val targetName: String,
    val copied: RegularCatalogAdjustments.CopiedAdjustments,
    val compatible: Boolean
)

private data class SmartCollectionDraft(val initial: RegularCatalog.Collection? = null) {
    val target = initial?.target()
}

private class CatalogMembershipDraft(val target: RegularCatalogItemTarget)

private class ManualCollectionDraft(
    val collection: RegularCatalog.Collection,
    val confirmingRemoval: Boolean = false
) {
    val target = collection.target()
    var name by mutableStateOf(collection.name)
    var addition by mutableStateOf<CatalogPhotoSelection?>(null)
}

private class CatalogPhotoSelection(val candidates: List<RegularCatalog.Item>) {
    var checked by mutableStateOf(emptySet<UUID>())

    fun selectedTargets(): List<RegularCatalogItemTarget> = candidates.filter { it.id in checked }.map { it.target() }
}

private sealed class CatalogCullingDraft<T : Any>(
    val photos: CatalogPhotoSelection,
    val title: String,
    val label: String,
    val placeholder: String,
    val applyLabel: String,
    val choiceTag: String,
    val options: List<T>,
    val optionLabel: (T) -> String
) {
    var choice by mutableStateOf<T?>(null)

    class Rating(photos: CatalogPhotoSelection) : CatalogCullingDraft<Int>(
        photos = photos,
        title = "Rate photos",
        label = "Rating",
        placeholder = "Choose rating",
        applyLabel = "Apply rating",
        choiceTag = RegularCatalogPanelTags.GROUP_RATING,
        options = (0..5).toList(),
        optionLabel = ::ratingLabel
    )

    class Flag(photos: CatalogPhotoSelection) : CatalogCullingDraft<RegularCatalog.Flag>(
        photos = photos,
        title = "Flag photos",
        label = "Flag",
        placeholder = "Choose flag",
        applyLabel = "Apply flag",
        choiceTag = RegularCatalogPanelTags.GROUP_FLAG,
        options = listOf(RegularCatalog.Flag.PICKED, RegularCatalog.Flag.REJECTED, RegularCatalog.Flag.UNFLAGGED),
        optionLabel = ::flagLabel
    )

    class Label(photos: CatalogPhotoSelection) : CatalogCullingDraft<LabelChoice>(
        photos = photos,
        title = "Label photos",
        label = "Color label",
        placeholder = "Choose color label",
        applyLabel = "Apply label",
        choiceTag = RegularCatalogPanelTags.GROUP_LABEL,
        options = listOf(LabelChoice(null)) + RegularCatalog.ColorLabel.entries.map { LabelChoice(it) },
        optionLabel = { it.color?.label ?: "No label" }
    )

    data class LabelChoice(val color: RegularCatalog.ColorLabel?)
}

private class CatalogMetadataDraft(val target: RegularCatalogItemTarget)

private enum class NameAction(val title: String, val submit: String) {
    RENAME("Rename catalog photo", "Save name"),
    COPY("Create virtual copy", "Create copy"),
    COPY_CURRENT("Copy current edits", "Create copy"),
    CREATE_COLLECTION("Create collection", "Create collection")
}

@Composable
private fun CatalogMembershipDialog(
    item: RegularCatalogItemTarget,
    collections: List<RegularCatalog.Collection>,
    canCreate: Boolean,
    enabled: Boolean,
    onCancel: () -> Unit,
    onCreate: () -> Unit,
    onAdd: (RegularCatalogCollectionTarget) -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (enabled) onCancel() },
        title = { Text("Add to collection") },
        text = {
            if (collections.isEmpty()) Text("No manual collections yet.")
            else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                items(collections, key = { it.id }) { collection ->
                    val containsItem = item.itemId in collection.itemIds
                    val label = if (containsItem) collection.name + " (already added)" else collection.name
                    CatalogAction(label, RegularCatalogPanelTags.membershipCollection(collection.id),
                        enabled && !containsItem, {
                            onAdd(RegularCatalogCollectionTarget(collection.id, collection.version))
                        })
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onCreate, enabled = enabled && canCreate,
                modifier = Modifier.heightIn(min = 48.dp).testTag(RegularCatalogPanelTags.CREATE_COLLECTION)) {
                Text("New collection…")
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Cancel")
            }
        }
    )
}

private class EmptyCollectionDraft(val catalog: RegularCatalog) {
    var value by mutableStateOf("")
}

private class NameDraft(
    val target: RegularCatalogItemTarget,
    val action: NameAction,
    value: String,
    val currentCopy: ((String) -> Unit)? = null
) {
    var value by mutableStateOf(value)
}

internal fun RegularCatalog.Item.target() = RegularCatalogItemTarget(id, version, sourceAssetId, head.id)

private fun RegularCatalog.Collection.target() = RegularCatalogCollectionTarget(id, version)

private fun validCatalogName(value: String): Boolean = value.length in 1..RegularCatalog.MAX_NAME_CHARS &&
    value.none(Char::isISOControl) && Charsets.UTF_8.newEncoder().canEncode(value)

@Composable
private fun CatalogManualCollectionDialog(
    draft: ManualCollectionDraft,
    enabled: Boolean,
    onName: (String) -> Unit,
    onCancel: () -> Unit,
    onRename: (String) -> Unit,
    onChoosePhotos: (() -> Unit)?,
    onAskRemove: () -> Unit,
    onRemove: () -> Unit
) {
    val name = draft.name.trim()
    val removing = draft.confirmingRemoval
    AlertDialog(
        onDismissRequest = { if (enabled) onCancel() },
        modifier = Modifier.widthIn(max = 320.dp),
        title = { Text(if (removing) "Remove collection?" else "Manage collection") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                if (removing) {
                    Text("Remove “${draft.collection.name}” from the catalog? Its photos and edits stay in All photos.")
                } else {
                    OutlinedTextField(draft.name, onName, enabled = enabled, singleLine = true,
                        label = { Text("Collection name") },
                        modifier = Modifier.fillMaxWidth().testTag(RegularCatalogPanelTags.MANUAL_COLLECTION_NAME))
                    if (onChoosePhotos != null) {
                    TextButton(onClick = onChoosePhotos, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Add photos…")
                    }
                }
                TextButton(onClick = onAskRemove, enabled = enabled,
                        modifier = Modifier.heightIn(min = 48.dp).testTag(RegularCatalogPanelTags.REMOVE_MANUAL_COLLECTION)) {
                        Text("Remove collection…")
                    }
                }
            }
        },
        confirmButton = {
            if (removing) {
                TextButton(onClick = onRemove, enabled = enabled,
                    modifier = Modifier.heightIn(min = 48.dp).testTag(RegularCatalogPanelTags.CONFIRM_REMOVE_MANUAL_COLLECTION)) {
                    Text("Remove collection")
                }
            } else {
                TextButton(onClick = { onRename(name) },
                    enabled = enabled && validCatalogName(name) && name != draft.collection.name,
                    modifier = Modifier.heightIn(min = 48.dp).testTag(RegularCatalogPanelTags.SAVE_MANUAL_COLLECTION)) {
                    Text("Save name")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel, enabled = enabled,
                modifier = Modifier.heightIn(min = 48.dp).testTag(RegularCatalogPanelTags.CANCEL_MANUAL_COLLECTION)) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun CatalogCollectionPhotosDialog(
    collectionName: String,
    draft: CatalogPhotoSelection,
    enabled: Boolean,
    onCancel: () -> Unit,
    onAdd: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (enabled) onCancel() },
        title = { Text("Add photos to $collectionName") },
        text = {
            CatalogPhotoChoices(draft, enabled)
        },
        confirmButton = {
            TextButton(onClick = onAdd, enabled = enabled && draft.checked.isNotEmpty(),
                modifier = Modifier.heightIn(min = 48.dp)) { Text("Add selected") }
        },
        dismissButton = {
            TextButton(onClick = onCancel, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
        }
    )
}

@Composable
private fun <T : Any> CatalogCullingDialog(
    draft: CatalogCullingDraft<T>, enabled: Boolean, onCancel: () -> Unit, onApply: (T) -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (enabled) onCancel() },
        title = { Text(draft.title) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                CatalogChoice<T?>(draft.label, draft.choice, draft.options,
                    { option -> option?.let(draft.optionLabel) ?: draft.placeholder }, enabled,
                    draft.choiceTag, { draft.choice = it }, Modifier.fillMaxWidth())
                CatalogPhotoChoices(draft.photos, enabled)
            }
        },
        confirmButton = {
            TextButton(onClick = { draft.choice?.let(onApply) },
                enabled = enabled && draft.choice != null && draft.photos.checked.isNotEmpty(),
                modifier = Modifier.heightIn(min = 48.dp)) { Text(draft.applyLabel) }
        },
        dismissButton = {
            TextButton(onClick = onCancel, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
        }
    )
}

@Composable
private fun CatalogPhotoChoices(draft: CatalogPhotoSelection, enabled: Boolean) {
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
        items(draft.candidates, key = { it.id }) { photo ->
            val checked = photo.id in draft.checked
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .testTag(RegularCatalogPanelTags.collectionCandidate(photo.id))
                    .toggleable(checked, enabled, Role.Checkbox) { selected ->
                        draft.checked = if (selected) draft.checked + photo.id else draft.checked - photo.id
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Checkbox(checked, onCheckedChange = null)
                val marker = if (photo.origin is RegularCatalog.ItemOrigin.VirtualCopy) " · Virtual copy" else ""
                Text(photo.metadata.name + marker)
            }
        }
    }
}

@Composable
private fun CatalogNameDialog(
    name: String,
    title: String,
    label: String,
    submit: String,
    enabled: Boolean,
    onChange: (String) -> Unit,
    onCancel: () -> Unit,
    onSubmit: (String) -> Unit
) {
    val value = name.trim()
    val valid = validCatalogName(value)
    AlertDialog(
        onDismissRequest = { if (enabled) onCancel() },
        modifier = Modifier.widthIn(max = 320.dp),
        title = { Text(title) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                OutlinedTextField(name, onChange, enabled = enabled, singleLine = true,
                    label = { Text(label) },
                    modifier = Modifier.fillMaxWidth().testTag(RegularCatalogPanelTags.NAME))
            }
        },
        confirmButton = {
            TextButton(onClick = { onSubmit(value) }, enabled = enabled && valid,
                modifier = Modifier.heightIn(min = 48.dp).testTag(RegularCatalogPanelTags.SUBMIT_NAME)) {
                Text(submit)
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel, enabled = enabled,
                modifier = Modifier.heightIn(min = 48.dp).testTag(RegularCatalogPanelTags.CANCEL_NAME)) {
                Text("Cancel")
            }
        }
    )
}

internal fun RegularCatalog.Item.catalogProvenance(sourceName: String?): String = when (origin) {
    RegularCatalog.ItemOrigin.Original -> "Original item"
    is RegularCatalog.ItemOrigin.VirtualCopy -> if (sourceName == null) "Virtual copy" else "Virtual copy of $sourceName"
    RegularCatalog.ItemOrigin.Unrecorded -> "Photo"
}

@Composable
private fun CatalogItem(
    item: RegularCatalog.Item,
    selected: Boolean,
    collection: RegularCatalog.Collection?,
    sourceName: String?,
    busy: Boolean,
    actions: RegularCatalogPanelActions,
    startSync: ((RegularCatalog.Item) -> Unit)?,
    copyAdjustments: ((RegularCatalog.Item) -> Unit)?,
    pasteAdjustments: ((RegularCatalog.Item) -> Unit)?,
    startMembership: ((RegularCatalogItemTarget) -> Unit)? = null,
    hasCatalogForeground: () -> Boolean,
    onNameRequested: (NameDraft) -> Unit
) {
    val target = item.target()
    var metadataDraft by remember(target, selected) { mutableStateOf<CatalogMetadataDraft?>(null) }
    val liveMetadataTarget by rememberUpdatedState(target.takeIf { selected && !busy })
    DisposableEffect(target, selected) {
        onDispose { metadataDraft = null }
    }
    val subtitle = buildList {
        add(item.catalogProvenance(sourceName))
        if (item.metadata.rating > 0) add(ratingLabel(item.metadata.rating))
        if (item.metadata.flag != RegularCatalog.Flag.UNFLAGGED) add(flagLabel(item.metadata.flag))
        if (item.metadata.favorite) add("Favorite")
        item.metadata.colorLabel?.let { add(it.label + " label") }
    }.joinToString(" · ")
    Column(Modifier.fillMaxWidth()) {
        CatalogSelectable(item.metadata.name, selected, !busy, RegularCatalogPanelTags.item(item.id),
            { actions.onSelectItem(item.id) }, subtitle)
        if (selected) {
            val copyName = item.metadata.name.take(RegularCatalog.MAX_NAME_CHARS - 5)
                .dropLastWhile { Character.isHighSurrogate(it) }.trimEnd() + " copy"
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CatalogAction("Open edits", RegularCatalogPanelTags.OPEN_EDITS, !busy,
                    { actions.onOpenItem(target) }, Modifier.weight(1f))
                CatalogAction("Open original source", RegularCatalogPanelTags.OPEN_ORIGINAL, !busy,
                    { actions.onOpenOriginal(target) }, Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CatalogAction("Rename", RegularCatalogPanelTags.RENAME, !busy,
                    {
                        metadataDraft = null
                        onNameRequested(NameDraft(target, NameAction.RENAME, item.metadata.name))
                    }, Modifier.weight(1f))
                CatalogAction("Create virtual copy", RegularCatalogPanelTags.COPY, !busy, {
                    metadataDraft = null
                    onNameRequested(NameDraft(target, NameAction.COPY, copyName))
                }, Modifier.weight(1f))
            }
            if (startSync != null || copyAdjustments != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    startSync?.let { sync ->
                        CatalogAction("Sync adjustments…", RegularCatalogPanelTags.SYNC, !busy,
                            { sync(item) }, Modifier.weight(1f))
                    }
                    copyAdjustments?.let { copy ->
                        CatalogAction("Copy adjustments", RegularCatalogPanelTags.COPY_ADJUSTMENTS, !busy,
                            { copy(item) }, Modifier.weight(1f))
                    }
                }
            }
            pasteAdjustments?.let { paste ->
                CatalogAction("Paste adjustments…", RegularCatalogPanelTags.PASTE_ADJUSTMENTS, !busy, { paste(item) })
            }
            actions.offerCurrentEditsCopy(target)?.let { offer ->
                CatalogAction("Copy current edits", RegularCatalogPanelTags.COPY_CURRENT_EDITS, !busy, {
                    metadataDraft = null
                    onNameRequested(NameDraft(target, NameAction.COPY_CURRENT, copyName, offer))
                })
            }
            startMembership?.let { add ->
                CatalogAction("Add to collection…", RegularCatalogPanelTags.ADD_MEMBERSHIP, !busy, { add(target) })
            }
            if (collection != null && item.id in collection.itemIds) {
                CatalogAction("Remove from collection", RegularCatalogPanelTags.REMOVE_MEMBERSHIP, !busy, {
                    actions.onRemoveFromCollection(target, RegularCatalogCollectionTarget(collection.id, collection.version))
                })
            }
            actions.onSidecar?.let { sidecar ->
                CatalogAction("XMP sidecar…", RegularCatalogPanelTags.XMP_SIDECAR, !busy, { sidecar(target) })
            }
            actions.onEditMetadata?.let { save ->
                CatalogAction("Edit photo details", "regular-catalog-edit-details", !busy, {
                    if (liveMetadataTarget == target && metadataDraft == null) metadataDraft = CatalogMetadataDraft(target)
                })
                metadataDraft?.let { draft ->
                    fun consumeDraft(): Boolean {
                        if (metadataDraft !== draft || liveMetadataTarget != draft.target) return false
                        metadataDraft = null
                        return true
                    }
                    RegularCatalogMetadataForm(item.metadata, !busy, { consumeDraft() }) { metadata ->
                        if (consumeDraft()) save(draft.target, metadata)
                    }
                }
            }
            key(target) {
                var mounted by remember { mutableStateOf(true) }
                DisposableEffect(Unit) { onDispose { mounted = false } }
                fun ownsOriginalAction() = mounted && liveMetadataTarget == target &&
                    metadataDraft == null && hasCatalogForeground()
                actions.onReadOriginalExif?.let { read ->
                    CatalogAction(actions.originalExifLabel, RegularCatalogPanelTags.EXIF_ORIGINAL, !busy, {
                        if (ownsOriginalAction()) read(target)
                    })
                }
                actions.onReadOriginalIptc?.let { read ->
                    CatalogAction(actions.originalIptcLabel, RegularCatalogPanelTags.IPTC_ORIGINAL, !busy, {
                        if (ownsOriginalAction()) read(target)
                    })
                }
                actions.onReadOriginalXmp?.let { read ->
                    CatalogAction(actions.originalXmpLabel, RegularCatalogPanelTags.XMP_ORIGINAL, !busy, {
                        if (ownsOriginalAction()) read(target)
                    })
                }
                actions.onRepairOriginal?.let { repair ->
                    CatalogAction("Repair original link…", RegularCatalogPanelTags.REPAIR_ORIGINAL, !busy, {
                        if (ownsOriginalAction()) repair(target)
                    })
                }
            }
        }
    }
}

@Composable
private fun CatalogSelectable(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    tag: String,
    onClick: () -> Unit,
    subtitle: String? = null
) {
    val highlight = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = .14f) else Color.Transparent
    Column(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).background(highlight)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .testTag(tag).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
        if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun CatalogAction(
    label: String,
    tag: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    TextButton(onClick = onClick, enabled = enabled, modifier = modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag)) {
        Text(label)
    }
}
