package com.greenezone.gzphotoeditor.ui

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.greenezone.gzphotoeditor.editor.CollageAspect
import com.greenezone.gzphotoeditor.editor.CollageBackground
import com.greenezone.gzphotoeditor.editor.CollageCellMode
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollageExportDestination
import com.greenezone.gzphotoeditor.editor.CollageExportStages
import com.greenezone.gzphotoeditor.editor.EmbeddedCollageFile
import com.greenezone.gzphotoeditor.editor.LinkedCollageFile
import com.greenezone.gzphotoeditor.editor.CollageHistory
import com.greenezone.gzphotoeditor.editor.CollageLayout
import com.greenezone.gzphotoeditor.editor.CollageMath
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageQuality
import com.greenezone.gzphotoeditor.editor.CollageRaster
import com.greenezone.gzphotoeditor.editor.CollageSourceSnapshots
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CollageTileRecoveryStore
import com.greenezone.gzphotoeditor.editor.CollageTemplate
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.PendingImageRecipe
import com.greenezone.gzphotoeditor.editor.ExportSizing
import com.greenezone.gzphotoeditor.editor.GeometryMath
import com.greenezone.gzphotoeditor.editor.ImageExportWriter
import com.greenezone.gzphotoeditor.editor.RegularCustomStickerStore
import com.greenezone.gzphotoeditor.editor.inspectExportDocument
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.min

import com.greenezone.gzphotoeditor.editor.NamedProject
import com.greenezone.gzphotoeditor.editor.NamedProjectRef
import com.greenezone.gzphotoeditor.editor.ProjectSaveIntent
import com.greenezone.gzphotoeditor.editor.ProjectSaveResult
import com.greenezone.gzphotoeditor.editor.ProjectSaveFailure
import com.greenezone.gzphotoeditor.editor.requestedName
import com.greenezone.gzphotoeditor.editor.ImagePipeline
import com.greenezone.gzphotoeditor.editor.ProMaskSource
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProLinkGrantLeases
import java.io.IOException
import java.util.UUID

internal enum class CollageSection(val label: String) {
    TEMPLATES("Layouts"), ASPECT("Aspect"), FRAME("Spacing"),
    BACKGROUND("Style"), TILES("Photos"), QUALITY("Quality")
}

internal enum class FrameControl(val title: String, val low: Float, val high: Float) {
    GAP("Spacing", 0f, .08f),
    MARGIN("Outside margin", 0f, .10f),
    ROUND("Corner roundness", 0f, .10f),
    BORDER("Border width", 0f, .025f)
}

internal data class CollageWorkspaceSession(
    val selectedPhoto: Int = 0,
    val history: CollageHistory = CollageHistory(),
    val section: CollageSection = CollageSection.TEMPLATES,
    val control: FrameControl = FrameControl.GAP,
    val toolsVisible: Boolean = true,
    val savedDocument: CollageDocument = CollageDocument(),
    val documentId: String = UUID.randomUUID().toString(),
    val entryDocument: CollageDocument? = null,
    val savedProject: NamedProjectRef? = null,
    val savedHistory: CollageHistory = CollageHistory(),
    val entryHistory: CollageHistory = CollageHistory(),
    val contentRevision: Long = 0,
    val tileRevisions: Map<String, Long> = emptyMap(),
    val toolsExpanded: Boolean = true,
    val recoveredTileVersion: String? = null,
    val recoverySlot: CollageRootRecoveryStore.Slot = CollageRootRecoveryStore.Slot.PRIMARY,
    val preserveOtherRoot: Boolean = false,
    val savedOriginalDocument: CollageDocument? = null
)

private data class CollagePreviewFrame(
    val ownerId: String, val document: CollageDocument, val bitmap: Bitmap
) {
    fun matches(ownerId: String, document: CollageDocument): Boolean =
        this.ownerId == ownerId && this.document == document
}

private data class CollageTileEntry(
    val parentId: String, val tile: CollagePhoto, val sourceRevision: Long
)
data class CollageChildRevision(val editorOwner: String, val revision: Long)

private class MountedCollageChild(restored: CollageChildRecoveryStore.Snapshot?) {
    val checkpoint = CollageChildRecoveryStore.MountedCheckpoint(restored)
    private var closeState: (() -> CollageChildRevision?)? = null

    val registerCloseState: ((() -> CollageChildRevision?)?) -> Unit = { closeState = it }

    fun settledCloseRevision(): CollageChildRevision? = closeState?.invoke()
}

private data class CollageTileSelection(
    val entry: CollageTileEntry, val parentRevision: Long, val session: Any,
    val addPhotosToken: WorkspaceOperationToken?
)
private class MountedCollageTileAction(val target: CollageTileSelection) {
    var mounted = true
}

private data class CollageChildChoice(
    val target: CollageTileSelection, val saved: CollageChildRecoveryStore.Snapshot
)
private data class TileSourceChoice(
    val entry: CollageTileEntry,
    val relinkSelection: Any? = null,
    val operationId: String = UUID.randomUUID().toString()
) {
    val keepEdits: Boolean get() = relinkSelection != null
}

/** The registry key and callback both belong to one immutable picker launch. */
@Composable
private fun CollageAddPhotoPicker(
    token: WorkspaceOperationToken?,
    onResult: (WorkspaceOperationToken, List<Uri>) -> Unit
) {
    if (token == null) return
    key(token.operationId) {
        val launcher = rememberLauncherForActivityResult(
            ActivityResultContracts.PickMultipleVisualMedia(CollageMath.MAX_PHOTOS)
        ) { onResult(token, it) }
        LaunchedEffect(token.operationId) {
            try {
                launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            } catch (_: Exception) { onResult(token, emptyList()) }
        }
    }
}

@Composable
private fun CollageTileSourcePicker(choice: TileSourceChoice?,
    onResult: (TileSourceChoice, Uri?) -> Unit) {
    if (choice == null) return
    key(choice.operationId) {
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) {
            onResult(choice, it)
        }
        LaunchedEffect(choice.operationId) {
            try {
                launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            } catch (_: Exception) { onResult(choice, null) }
        }
    }
}
private data class PreparedTileSource(
    val choice: TileSourceChoice,
    val photo: CollagePhoto,
    val matchesPreviousSource: Boolean
)

private fun prepareCollageSource(
    context: Context,
    uri: Uri,
    expected: ProMaskSourceRef? = null,
    checkActive: () -> Unit
): ProMaskSourceRef? {
    return try {
        val source = ProMaskSource.open(context, uri, 256, 65_536L, expected, checkActive)
        source.bitmap.recycle()
        source.source
    } catch (failure: java.io.IOException) {
        if (expected != null) throw failure
        // A photo outside the bounded identity reader can still use the ordinary
        // Collage import path. Keep its later relink explicitly unverified.
        checkActive()
        ImagePipeline.decode(context.contentResolver, uri, 256, 65_536L).recycle()
        null
    }
}

private sealed interface CollageDestination {
    data object Back : CollageDestination
    data class Switch(val mode: WorkspaceMode) : CollageDestination
    data class Open(val project: NamedProject<CollageDocument>) : CollageDestination
    data class Linked(val document: CollageDocument?, val embedded: EmbeddedCollageFile.Staged? = null) : CollageDestination
    data class Recover(val snapshot: CollageTileRecoveryStore.Snapshot) : CollageDestination
    data class RecoverRoot(val snapshot: CollageRootRecoveryStore.Snapshot,
        val slot: CollageRootRecoveryStore.Slot) : CollageDestination
    data class ResumeChild(val snapshot: CollageChildRecoveryStore.Snapshot) : CollageDestination
}
private data class CollageRootRelink(
    val owner: WorkspaceOperationToken,
    val target: CollageDestination.RecoverRoot,
    val original: CollageRootRecoveryStore.UnavailableOriginal,
    val staged: CollageRootRecoveryStore.Draft? = null,
    val repaired: Set<String> = emptySet(),
    val leases: List<ProLinkGrantLeases.Lease> = emptyList()
)

private data class CollageChildRelink(
    val owner: WorkspaceOperationToken,
    val target: CollageDestination.ResumeChild,
    val sharedOriginal: CollageRootRecoveryStore.UnavailableOriginal? = null
)

private fun savedOriginalPhotoPositions(
    draft: CollageRootRecoveryStore.Draft?,
    original: CollageRootRecoveryStore.UnavailableOriginal
): String? {
    val positions = draft?.document?.photos.orEmpty().mapIndexedNotNull { index, photo ->
        (index + 1).takeIf { photo.uri == original.uri && photo.sourceIdentity == original.identity }
    }
    return when (positions.size) {
        0 -> null
        1 -> "Photo ${positions.single()}"
        else -> "Photos ${positions.dropLast(1).joinToString(", ")} and ${positions.last()}"
    }
}

private const val SAVED_ORIGINAL_WITHOUT_POSITION =
    "The original is used in an earlier saved state or edit history and has no photo position in the saved layout."

@Composable
private fun CollageOriginalRecoveryDialog(
    title: String,
    source: String,
    ownsRequest: () -> Boolean,
    onResult: (Uri?) -> Unit
) {
    var choosing by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), onResult)
    if (!choosing) {
        AlertDialog(
            onDismissRequest = { onResult(null) },
            title = { Text(title) },
            text = { Text(source) },
            confirmButton = { TextButton(onClick = {
                if (!choosing && ownsRequest()) {
                    choosing = true
                    try { picker.launch(arrayOf("image/*")) }
                    catch (_: Exception) { onResult(null) }
                } else if (!choosing) onResult(null)
            }) { Text("Choose original") } },
            dismissButton = { TextButton(onClick = { onResult(null) }) { Text("Cancel") } }
        )
    }
}

private data class CollageCompletedTileTarget(
    val slot: CollageRootRecoveryStore.Slot,
    val snapshot: CollageRootRecoveryStore.Snapshot,
    val restoreMatchingRoot: Boolean
)

private const val LINKED_COLLAGE_CUSTOM_STICKER_REASON = "Custom stickers require Save collage with originals…"

private fun CollageDocument.hasCustomStickers(): Boolean = photos.any { photo ->
    photo.edits.creative.stickers.any { it.artwork.pack == RegularCustomStickerStore.PACK_ID }
}

private data class CollageLinkedTransfer(
    val token: WorkspaceOperationToken,
    val action: CollageFileAction
)
private data class CollageDeparture(
    val token: WorkspaceOperationToken,
    val original: CollageDocument,
    val candidate: CollageDocument,
    val candidateHistory: CollageHistory,
    val destination: CollageDestination,
    val child: CollageTileEntry? = null
)
private data class CollageDeleteRequest(
    val token: WorkspaceOperationToken,
    val document: CollageDocument,
    val child: CollageTileEntry?
)
private data class CollageSaveAttempt(
    val ownerId: String,
    val content: CollageDocument,
    val history: CollageHistory,
    val target: NamedProjectRef?,
    val asCopy: Boolean,
    val departureToken: String?,
    val newNameAfterConflict: String? = null
)

private data class CollageExport(
    val collage: CollageDocument,
    val settings: ExportSettings
) {
    fun encode(): String = PendingImageRecipe(settings, CollageStore.encode(collage)).encode()

    companion object {
        fun decode(pending: PendingExport): CollageExport? {
            val image = PendingImageRecipe.decode(pending.recipe) ?: return null
            return CollageStore.decode(image.payload)?.let { CollageExport(it, image.settings) }
        }
    }
}

@Composable
fun CollageWorkspaceScreen(
    document: CollageDocument,
    onDocument: (CollageDocument) -> Unit,
    onBack: () -> Unit,
    onSwitch: (WorkspaceMode) -> Unit = {}
) {
    var session by remember { mutableStateOf(CollageWorkspaceSession()) }
    CollageWorkspaceScreenContent(document, onDocument, onBack, onSwitch,
        session, { session = it })
}

@Composable
internal fun CollageWorkspaceScreenContent(
    document: CollageDocument,
    onDocument: (CollageDocument) -> Unit,
    onBack: () -> Unit,
    onSwitch: (WorkspaceMode) -> Unit,
    session: CollageWorkspaceSession,
    onSession: (CollageWorkspaceSession) -> Unit,
    onTrySwitch: ((WorkspaceMode, () -> Boolean) -> Boolean)? = null,
    beforePreviewRender: suspend () -> Unit = {},
    beforeCompletedTileWrite: suspend () -> Unit = {}
) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val scope = rememberCoroutineScope()
    val rootRecoveryMutation = remember(context) { Mutex() }
    val latestDocument by rememberUpdatedState(document)
    var documentId by remember { mutableStateOf(session.documentId) }
    var contentRevision by remember { mutableStateOf(session.contentRevision) }
    var tileRevisions by remember { mutableStateOf(session.tileRevisions) }
    var recoveredTileVersion by remember { mutableStateOf(session.recoveredTileVersion) }
    var selected by remember { mutableIntStateOf(session.selectedPhoto.coerceIn(
        0, document.photos.lastIndex.coerceAtLeast(0))) }
    var tileSelection by remember { mutableStateOf(Any()) }
    var history by remember { mutableStateOf(session.history) }
    var entryDocument by remember { mutableStateOf(session.entryDocument
        ?: session.savedDocument.takeIf { it.photos.isNotEmpty() } ?: document) }
    var entryHistory by remember { mutableStateOf(session.entryHistory) }
    var savedProject by remember { mutableStateOf(session.savedProject) }
    var savedDocument by remember { mutableStateOf(session.savedDocument) }
    var savedOriginalDocument by remember { mutableStateOf(session.savedOriginalDocument) }
    var savedHistory by remember { mutableStateOf(session.savedHistory) }
    var layoutGestureStart by remember { mutableStateOf<CollageDocument?>(null) }
    var layoutGestureLatest by remember { mutableStateOf<CollageDocument?>(null) }
    var layoutAdjustmentGeneration by remember { mutableIntStateOf(0) }
    var section by remember { mutableStateOf(session.section) }
    var control by remember { mutableStateOf(session.control) }
    var toolsVisible by remember { mutableStateOf(session.toolsVisible) }
    var toolsExpanded by remember { mutableStateOf(session.toolsExpanded) }
    var toolsMenuOpen by remember { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }
    var showHelp by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<CollagePreviewFrame?>(null) }
    val presentedPreview by rememberUpdatedState(preview)
    var missingTileId by remember { mutableStateOf<String?>(null) }
    var tileSourceChoice by remember { mutableStateOf<TileSourceChoice?>(null) }
    var replaceConfirmation by remember { mutableStateOf<TileSourceChoice?>(null) }
    var preparedRelink by remember { mutableStateOf<PreparedTileSource?>(null) }
    var validatingRelink by remember { mutableStateOf<PreparedTileSource?>(null) }
    var notice by remember { mutableStateOf("") }
    var conflictNotice by remember { mutableStateOf<String?>(null) }
    var rendering by remember { mutableStateOf(false) }
    var renderGeneration by remember { mutableIntStateOf(0) }
    var exporting by remember { mutableStateOf(false) }
    var loadingProject by remember { mutableStateOf(false) }
    var preparingSources by remember { mutableStateOf(false) }
    var writingProject by remember { mutableStateOf(false) }
    var deletingWork by remember { mutableStateOf(false) }
    var recoveringTileEdit by remember { mutableStateOf(false) }
    var rootRecoveryFailed by remember { mutableStateOf(false) }
    var recoverySlot by remember { mutableStateOf(session.recoverySlot) }
    var preserveOtherRoot by remember { mutableStateOf(session.preserveOtherRoot) }
    var rootChoices by remember { mutableStateOf<List<CollageDestination.RecoverRoot>>(emptyList()) }
    var rootRelink by remember { mutableStateOf<CollageRootRelink?>(null) }
    var childRelink by remember { mutableStateOf<CollageChildRelink?>(null) }
    val rootRelinkGrants = remember { ProLinkGrantLeases() }
    DisposableEffect(rootRelinkGrants) {
        onDispose { rootRelink?.leases?.forEach(ProLinkGrantLeases.Lease::close) }
    }
    var attachedRootVersion by remember { mutableStateOf<String?>(null) }
    var acknowledgedRootVersion by remember { mutableStateOf<String?>(null) }
    var acknowledgedRoot by remember { mutableStateOf<CollageRootRecoveryStore.Snapshot?>(null) }
    var publishingTileEdit by remember { mutableStateOf(false) }
    var keepingTileDraft by remember { mutableStateOf(false) }
    var deleteWorkRequest by remember { mutableStateOf<CollageDeleteRequest?>(null) }
    var deleteWorkError by remember { mutableStateOf<String?>(null) }
    var editingTile by remember { mutableStateOf<CollageTileEntry?>(null) }
    var childWork by remember { mutableStateOf<CollageChildPhotoState?>(null) }
    var observedChild by remember { mutableStateOf<CollageChildRevision?>(null) }
    var restoredChild by remember { mutableStateOf<CollageChildRecoveryStore.Snapshot?>(null) }
    val mountedChild = remember(editingTile) {
        editingTile?.let { MountedCollageChild(restoredChild) }
    }
    val mountedCheckpoint = mountedChild?.checkpoint
    var acknowledgedChild by remember { mutableStateOf<CollageChildRecoveryStore.Snapshot?>(null) }
    var childChoice by remember { mutableStateOf<CollageChildChoice?>(null) }
    var pendingDeparture by remember { mutableStateOf<CollageDeparture?>(null) }
    var committingDeparture by remember { mutableStateOf(false) }
    var showDeparture by remember { mutableStateOf(false) }
    var saveAttempt by remember { mutableStateOf<CollageSaveAttempt?>(null) }
    var saveIntent by remember { mutableStateOf<ProjectSaveIntent?>(null) }
    var saveConfirmation by remember { mutableStateOf(false) }
    var saveCollision by remember { mutableStateOf<NamedProjectRef?>(null) }
    var changedSaveName by remember { mutableStateOf<String?>(null) }
    var naming by remember { mutableStateOf("") }
    var saveError by remember { mutableStateOf<String?>(null) }
    var saveFailure by remember { mutableStateOf<ProjectSaveFailure?>(null) }
    var savedList by remember { mutableStateOf(false) }
    var savedNames by remember { mutableStateOf<List<String>>(emptyList()) }
    var savedChoice by remember { mutableStateOf<String?>(null) }
    var projectOpenError by remember { mutableStateOf<String?>(null) }
    var deleteChoice by remember { mutableStateOf<NamedProjectRef?>(null) }
    var mediaToken by remember { mutableStateOf<WorkspaceOperationToken?>(null) }
    var showExport by remember { mutableStateOf(false) }
    var linkedTransfer by remember { mutableStateOf<CollageLinkedTransfer?>(null) }
    val exportJournal = remember(context) { PendingExportJournal(context.filesDir) }
    val exportStages = remember(exportJournal) { CollageExportStages(context.filesDir, exportJournal) }
    LaunchedEffect(exportStages) {
        withContext(Dispatchers.IO) { exportJournal.reconcileCollageStages(exportStages::reconcile) }
    }
    val recoveredExport = remember { exportJournal.read(ExportWorkspace.COLLAGE) }
    var exportSettings by remember {
        mutableStateOf(recoveredExport?.let(CollageExport::decode)?.settings ?: ExportSettings())
    }
    var pendingExport by remember { mutableStateOf(recoveredExport) }
    var exportLaunchId by remember { mutableStateOf<String?>(null) }
    var showExportRecovery by remember { mutableStateOf(recoveredExport != null) }
    var exportRecoveryError by remember { mutableStateOf<String?>(null) }

    fun busy() = committingDeparture || exporting || loadingProject || preparingSources || validatingRelink != null ||
        writingProject || deletingWork || recoveringTileEdit || publishingTileEdit || keepingTileDraft ||
            linkedTransfer != null ||
            rootRelink != null || childRelink != null

    fun endTileSelection() {
        tileSelection = Any()
        preparedRelink = null
        validatingRelink = null
    }

    fun selectPhoto(index: Int, newSession: Boolean = false) {
        if (selected == index && !newSession) return
        selected = index
        endTileSelection()
    }

    fun hasCurrentWork() = latestDocument.photos.isNotEmpty() || savedProject != null ||
        history.undo.isNotEmpty() || history.redo.isNotEmpty()
    fun baseline() = if (savedProject != null) savedDocument else entryDocument
    fun baselineHistory() = (if (savedProject != null) savedHistory else entryHistory).copy(redo = emptyList())
    fun dirty(value: CollageDocument = latestDocument) = value != baseline() || savedOriginalDocument != null

    fun captureSession(value: CollageDocument) = CollageWorkspaceSession(
            selectedPhoto = selected.coerceIn(0, value.photos.lastIndex.coerceAtLeast(0)),
            history = history, section = section, control = control, toolsVisible = toolsVisible,
            savedDocument = savedDocument, documentId = documentId, entryDocument = entryDocument,
            savedProject = savedProject, savedHistory = savedHistory, entryHistory = entryHistory,
            contentRevision = contentRevision, tileRevisions = tileRevisions, toolsExpanded = toolsExpanded,
            recoveredTileVersion = recoveredTileVersion, recoverySlot = recoverySlot,
            preserveOtherRoot = preserveOtherRoot, savedOriginalDocument = savedOriginalDocument
        )

    fun recoverySession(value: CollageDocument) = captureSession(value).copy(
        recoverySlot = CollageRootRecoveryStore.Slot.PRIMARY, preserveOtherRoot = false)

    fun persistSession(value: CollageDocument = latestDocument) = onSession(captureSession(value))

    fun recordTileChanges(before: CollageDocument, after: CollageDocument, forceId: String? = null) {
        val beforeById = before.photos.associateBy { it.id }
        val afterById = after.photos.associateBy { it.id }
        val changed = (beforeById.keys + afterById.keys).filter {
            beforeById[it] != afterById[it] || it == forceId
        }
        if (changed.isNotEmpty()) {
            val next = tileRevisions.toMutableMap()
            changed.forEach { next[it] = (next[it] ?: 0L) + 1L }
            tileRevisions = next
        }
    }

    fun commit(next: CollageDocument, forceSourceId: String? = null) {
        if (busy()) return
        val before = latestDocument
        history = history.checkpoint(before, next)
        if (before != next || forceSourceId != null) contentRevision++
        recordTileChanges(before, next, forceSourceId)
        onDocument(next)
        layoutGestureStart = null
        layoutGestureLatest = null
    }

    fun changeLayout(layout: CollageLayout) { commit(latestDocument.copy(layout = layout)) }
    fun slideLayout(layout: CollageLayout) {
        if (busy()) return
        if (layoutGestureStart == null) layoutGestureStart = latestDocument
        val next = latestDocument.copy(layout = layout)
        layoutGestureLatest = next
        onDocument(next)
    }
    fun finishLayout() {
        layoutGestureStart?.let { start ->
            val next = layoutGestureLatest ?: latestDocument
            history = history.checkpoint(start, next)
            if (start != next) contentRevision++
        }
        layoutGestureStart = null
        layoutGestureLatest = null
    }
    fun cancelLayout(): Boolean {
        val start = layoutGestureStart ?: return false
        // Back can cancel the edit while the slider still owns the pointer stream.
        layoutAdjustmentGeneration++
        onDocument(start)
        layoutGestureStart = null
        layoutGestureLatest = null
        notice = "Unfinished adjustment canceled."
        return true
    }

    fun moveSelectionTo(next: CollageDocument) {
        val selectedId = latestDocument.photos.getOrNull(selected)?.id
        val index = next.photos.indexOfFirst { it.id == selectedId }
        selectPhoto(if (index >= 0) index else selected.coerceIn(0, next.photos.lastIndex.coerceAtLeast(0)))
    }
    fun undoCollage() {
        if (busy() || cancelLayout()) return
        history.undo(latestDocument)?.let { (previous, nextHistory) ->
            recordTileChanges(latestDocument, previous)
            contentRevision++
            history = nextHistory
            moveSelectionTo(previous)
            onDocument(previous)
        }
    }
    fun redoCollage() {
        if (busy() || cancelLayout()) return
        history.redo(latestDocument)?.let { (next, nextHistory) ->
            recordTileChanges(latestDocument, next)
            contentRevision++
            history = nextHistory
            moveSelectionTo(next)
            onDocument(next)
        }
    }

    fun tileEntry(): CollageTileEntry? = latestDocument.photos.getOrNull(selected)?.let {
        CollageTileEntry(documentId, it, tileRevisions[it.id] ?: 0L)
    }
    fun resolveTile(entry: CollageTileEntry, edited: CollagePhoto?): CollageDocument? {
        val current = latestDocument
        val index = current.photos.indexOfFirst { it.id == entry.tile.id }
        if (entry.parentId != documentId || index < 0 || current.photos[index] != entry.tile ||
            (tileRevisions[entry.tile.id] ?: 0L) != entry.sourceRevision) return null
        if (edited == null) return current
        return current.copy(photos = current.photos.toMutableList().apply {
            this[index] = edited.copy(id = entry.tile.id)
        })
    }

    fun valid(departure: CollageDeparture): Boolean =
        departure.token.ownerId == documentId &&
            departure.token.contentRevision == contentRevision &&
            departure.original == latestDocument &&
            (departure.child == null || departure.child === editingTile)

    fun clearDeparture() {
        (pendingDeparture?.destination as? CollageDestination.Linked)?.embedded?.close()
        pendingDeparture = null
        showDeparture = false
    }

    fun adoptProject(next: CollageDocument, reference: NamedProjectRef? = null,
        recoveredTileId: String? = null, recoveryVersion: String? = null, linkedDraft: Boolean = false) {
        recordTileChanges(latestDocument, next)
        if (recoverySlot != CollageRootRecoveryStore.Slot.PRIMARY) {
            attachedRootVersion = null
            acknowledgedRootVersion = null
            acknowledgedRoot = null
        }
        recoverySlot = CollageRootRecoveryStore.Slot.PRIMARY
        preserveOtherRoot = false
        documentId = UUID.randomUUID().toString()
        contentRevision = 0
        tileRevisions = emptyMap()
        entryDocument = if (recoveredTileId == null && !linkedDraft) next else CollageDocument()
        entryHistory = CollageHistory()
        recoveredTileVersion = recoveryVersion
        savedProject = reference
        savedDocument = if (reference != null) next else CollageDocument()
        savedOriginalDocument = null
        savedHistory = CollageHistory()
        history = CollageHistory()
        selectPhoto(next.photos.indexOfFirst { it.id == recoveredTileId }.coerceAtLeast(0), newSession = true)
        editingTile = null
        childWork = null
        observedChild = null
        restoredChild = null
        acknowledgedChild = null
        layoutGestureStart = null
        layoutGestureLatest = null
        preview = null
        missingTileId = null
        savedList = false
        toolsVisible = true
        toolsExpanded = true
        toolsMenuOpen = false
        section = if (recoveredTileId == null) CollageSection.TEMPLATES else CollageSection.TILES
        control = FrameControl.GAP
        onDocument(next)
        persistSession(next)
    }

    fun restoreWholeRoot(snapshot: CollageRootRecoveryStore.Snapshot, slot: CollageRootRecoveryStore.Slot,
        writeFrom: String? = snapshot.version) {
        val recovered = checkNotNull(snapshot.draft)
        val restored = recovered.session
        adoptProject(recovered.document, restored.savedProject)
        documentId = restored.documentId
        contentRevision = restored.contentRevision
        tileRevisions = restored.tileRevisions
        recoveredTileVersion = restored.recoveredTileVersion
        entryDocument = checkNotNull(restored.entryDocument)
        entryHistory = restored.entryHistory
        savedHistory = restored.savedHistory
        savedDocument = restored.savedDocument
        savedOriginalDocument = restored.savedOriginalDocument
        history = restored.history
        selectPhoto(restored.selectedPhoto)
        section = restored.section
        control = restored.control
        toolsVisible = restored.toolsVisible
        toolsExpanded = restored.toolsExpanded
        recoverySlot = slot
        preserveOtherRoot = true
        attachedRootVersion = writeFrom
        acknowledgedRootVersion = writeFrom
        persistSession(recovered.document)
        acknowledgedRoot = snapshot
    }

    fun mountRestoredChild(snapshot: CollageChildRecoveryStore.Snapshot) {
        val work = checkNotNull(snapshot.draft)
        val tile = work.parent.document.photos.single { it.id == work.anchor.tileId }
        restoredChild = snapshot
        acknowledgedChild = snapshot
        observedChild = CollageChildRevision(work.child.editorOwner, work.child.revision)
        editingTile = CollageTileEntry(work.anchor.parentId, tile, work.anchor.tileRevision)
    }

    fun restoreChild(snapshot: CollageChildRecoveryStore.Snapshot, parent: CollageChildRecoveryStore.VerifiedParent) {
        restoreWholeRoot(parent.restored, parent.slot, parent.writeFrom)
        mountRestoredChild(snapshot)
    }

    fun retireMountedChild(entry: CollageTileEntry, initial: CollageChildRecoveryStore.Snapshot?,
        editorOwner: String?): CollageChildRecoveryStore.Retirement? {
        val exact = initial ?: if (editorOwner != null) CollageChildRecoveryStore.read(context) else null
        val child = exact?.draft ?: return null
        if (child.anchor.parentId != entry.parentId || child.anchor.tileId != entry.tile.id ||
            child.anchor.tileRevision != entry.sourceRevision ||
            (editorOwner != null && child.child.editorOwner != editorOwner)) return null
        return CollageChildRecoveryStore.retire(context, child.anchor, exact.version)
    }

    fun locateCompletedTileTarget(recovered: CollageTileRecoveryStore.Draft, discardedOwner: String?,
        checkActive: () -> Unit): CollageCompletedTileTarget {
        val copies = CollageRootRecoveryStore.Slot.entries.associateWith { CollageRootRecoveryStore.read(context, it) }
        val free = copies.entries.firstOrNull { (_, snapshot) ->
            val owner = snapshot.draft?.session?.documentId
            owner == null || owner == discardedOwner
        }
        if (free != null) return CollageCompletedTileTarget(free.key, free.value, restoreMatchingRoot = false)
        val matching = copies.entries.firstOrNull { (_, snapshot) ->
            val draft = snapshot.draft
            draft != null && draft.session.documentId == recovered.ownerId && draft.document == recovered.document
        } ?: throw CollageRootRecoveryStore.RecoveryCopiesOccupied()
        checkNotNull(matching.value.draft).verify(context, checkActive)
        check(CollageRootRecoveryStore.read(context, matching.key).version == matching.value.version)
        return CollageCompletedTileTarget(matching.key, matching.value, restoreMatchingRoot = true)
    }

    suspend fun completeDeparture(departure: CollageDeparture, resolved: CollageDocument,
        resolvedHistory: CollageHistory, discard: Boolean = false, recoveryVerified: Boolean = false,
        embeddedDocument: CollageDocument? = null, childParent: CollageChildRecoveryStore.VerifiedParent? = null,
        rebasedChild: CollageChildRecoveryStore.Snapshot? = null, completedTileTarget: CollageCompletedTileTarget? = null, onCommitted: () -> Unit = {}) {
        if (committingDeparture || pendingDeparture !== departure) return
        val destination = departure.destination
        val sourceRecovery = destination is CollageDestination.Recover ||
            destination is CollageDestination.RecoverRoot || destination is CollageDestination.ResumeChild ||
            destination is CollageDestination.Linked
        if (sourceRecovery && !recoveryVerified) {
            if (recoveringTileEdit || pendingDeparture?.token != departure.token || !valid(departure)) return
            recoveringTileEdit = true
            val canResumeColdReorder = destination is CollageDestination.ResumeChild && !hasCurrentWork()
            scope.launch {
                val acquired = mutableListOf<Uri>()
                var published: EmbeddedCollageFile.Published? = null
                var recoveredParent: CollageChildRecoveryStore.VerifiedParent? = null
                var recoveredChild: CollageChildRecoveryStore.Snapshot? = null
                var tileTarget: CollageCompletedTileTarget? = null
                var committed = false
                try {
                    withContext(Dispatchers.IO) {
                        val coroutine = currentCoroutineContext()
                        when (destination) {
                            is CollageDestination.Recover -> {
                                val tile = checkNotNull(destination.snapshot.draft)
                                tile.verifySources(context) { coroutine.ensureActive() }
                                tileTarget = locateCompletedTileTarget(tile,
                                    departure.token.ownerId.takeIf { discard }) { coroutine.ensureActive() }
                                check(CollageTileRecoveryStore.read(context).version == destination.snapshot.version)
                            }
                            is CollageDestination.RecoverRoot -> {
                                checkNotNull(destination.snapshot.draft).verify(context) { coroutine.ensureActive() }
                                check(CollageRootRecoveryStore.read(context, destination.slot).version ==
                                    destination.snapshot.version)
                            }
                            is CollageDestination.ResumeChild -> {
                                val reordered = if (canResumeColdReorder) {
                                    CollageChildRecoveryStore.rebaseReorderedParent(context, destination.snapshot) {
                                        coroutine.ensureActive()
                                    }
                                } else null
                                if (reordered == null) {
                                    val verified = CollageChildRecoveryStore.verify(context,
                                        checkNotNull(destination.snapshot.draft)) { coroutine.ensureActive() }
                                    check(CollageChildRecoveryStore.read(context).version == destination.snapshot.version)
                                    recoveredParent = CollageChildRecoveryStore.finishParentRelink(
                                        context, destination.snapshot, verified) { coroutine.ensureActive() }
                                } else {
                                    recoveredParent = reordered.parent
                                    recoveredChild = reordered.child
                                }
                            }
                            is CollageDestination.Linked -> {
                                val staged = destination.embedded
                                if (staged == null) LinkedCollageFile.authorizeRestore(context,
                                    checkNotNull(destination.document), acquired) { coroutine.ensureActive() }
                                else published = staged.publish(context) { coroutine.ensureActive() }
                            }
                            else -> error("Invalid collage recovery destination.")
                        }
                    }
                    if (pendingDeparture?.token == departure.token && valid(departure)) {
                        completeDeparture(departure, resolved, resolvedHistory, discard, recoveryVerified = true,
                            embeddedDocument = published?.document, childParent = recoveredParent,
                            rebasedChild = recoveredChild, completedTileTarget = tileTarget, onCommitted = {
                                published?.adopted()
                                committed = true
                            })
                    }
                } catch (canceled: CancellationException) { throw canceled }
                catch (failure: Exception) {
                    if (pendingDeparture?.token == departure.token && valid(departure)) {
                        clearDeparture()
                        if (failure is CollageRootRecoveryStore.UnavailableOriginal &&
                            destination is CollageDestination.RecoverRoot && !hasCurrentWork() &&
                            destination.snapshot.canRelink(failure, allowNamed = true)) {
                            notice = ""
                            rootRelink = CollageRootRelink(departure.token, destination, failure)
                            return@launch
                        }
                        if (destination is CollageDestination.ResumeChild && !hasCurrentWork()) {
                            val shared = (failure as? CollageRootRecoveryStore.UnavailableOriginal)?.takeIf {
                                CollageChildRecoveryStore.canRelinkShared(destination.snapshot, it)
                            }
                            val separate = failure is CollageChildRecoveryStore.UnavailableChildOriginal
                            if (shared != null || separate) {
                                notice = ""
                                childRelink = CollageChildRelink(departure.token, destination, shared)
                                return@launch
                            }
                        }
                        val blockedOriginal = failure as? CollageRootRecoveryStore.UnavailableOriginal
                        val blockedRoot = when (destination) {
                            is CollageDestination.RecoverRoot -> destination.snapshot.draft
                            is CollageDestination.ResumeChild -> destination.snapshot.draft?.parent
                            else -> null
                        }
                        conflictNotice = if (blockedOriginal != null && blockedRoot != null &&
                            savedOriginalPhotoPositions(blockedRoot, blockedOriginal) == null) {
                            "$SAVED_ORIGINAL_WITHOUT_POSITION Your current collage is unchanged."
                        } else if (failure is CollageRootRecoveryStore.RecoveryCopiesOccupied) {
                            "Both collage recovery copies are occupied. Open one under Recover collage, save it if needed, then delete its working copy to free a place."
                        } else if (destination is CollageDestination.Linked) {
                            if (destination.embedded == null) "An original photo changed. Your current collage is still open."
                            else "Could not keep the package originals. Your current collage is still open."
                        } else if (destination is CollageDestination.ResumeChild) {
                            "The tile draft or its source no longer matches the saved parent. Your current collage is unchanged."
                        } else if (destination is CollageDestination.RecoverRoot) {
                            "The recovery copy, a named save or an original photo changed. Your current collage is unchanged."
                        } else "The last tile edit or one of its original photos is unavailable. Your current collage is unchanged."
                    }
                } finally {
                    try {
                        if (!committed && (acquired.isNotEmpty() || published != null)) {
                            withContext(Dispatchers.IO + NonCancellable) {
                                published?.discardUnadopted()
                                LinkedCollageFile.releaseRestoreGrants(context, acquired)
                            }
                        }
                    } finally {
                        recoveringTileEdit = false
                    }
                }
            }
            return
        }
        var failureMessage: String? = null
        val commitPrepared: () -> Boolean = commitPrepared@ {
            if (pendingDeparture?.token != departure.token || !valid(departure)) {
                failureMessage = "The collage changed while this action was pending. Your current work is still open."
                return@commitPrepared false
            }
            var retired: CollageRootRecoveryStore.Retirement? = null
            if (discard || destination is CollageDestination.Open || sourceRecovery || departure.child != null) {
                var retiredChild: CollageChildRecoveryStore.Retirement? = null
                try {
                    if (discard || resolved == baseline()) {
                        departure.child?.let {
                            retiredChild = retireMountedChild(it, acknowledgedChild, observedChild?.editorOwner)
                        }
                    }
                    if (discard || destination is CollageDestination.Open || sourceRecovery) {
                        val recoveredOwner = when (destination) {
                            is CollageDestination.RecoverRoot -> destination.snapshot.draft?.session?.documentId
                            is CollageDestination.ResumeChild -> destination.snapshot.draft?.anchor?.parentId
                            else -> null
                        }
                        if (discard && recoveredOwner != documentId) {
                            retired = CollageRootRecoveryStore.discardOwned(context, documentId, acknowledgedRootVersion,
                                recoverySlot)
                        }
                        // Export retry owns its immutable recipe independently. Only
                        // suppress native restoration of this departing document.
                        val pending = exportJournal.read(ExportWorkspace.COLLAGE)
                        if (pending != null && (pending.nativeOwnerId ?: pending.id) == documentId) {
                            val retained = exportJournal.suppressNativeRestore(pending, documentId)
                            if (retained == null) throw IOException("The export recovery request changed.")
                            pendingExport = retained
                        }
                        if (discard && destination !is CollageDestination.Recover &&
                            !(destination is CollageDestination.ResumeChild && recoveredOwner == documentId))
                            CollageTileRecoveryStore.discardOwned(context, documentId, recoveredTileVersion)
                    }
                    retired?.let {
                        attachedRootVersion = it.version
                        acknowledgedRootVersion = it.version
                    }
                } catch (_: Exception) {
                    val rootRolledBack = retired?.let {
                        runCatching { CollageRootRecoveryStore.undoRetirement(context, it) }.isSuccess
                    } ?: true
                    val childRolledBack = retiredChild?.let {
                        runCatching { CollageChildRecoveryStore.undoRetirement(context, it) }.isSuccess
                    } ?: true
                    failureMessage = if (rootRolledBack && childRolledBack)
                        "Could not update local recovery. Your collage and unapplied tile edits are still open."
                    else "Local recovery could not be restored. Your collage is still open. Save it before leaving."
                    return@commitPrepared false
                }
            }
            clearDeparture()
            when (destination) {
                is CollageDestination.Linked -> {
                    adoptProject(checkNotNull(embeddedDocument ?: destination.document), linkedDraft = true)
                    notice = if (destination.embedded == null) "Linked collage opened" else "Collage package opened"
                }
                is CollageDestination.Open -> {
                    adoptProject(destination.project.content, destination.project.project)
                    notice = "Saved collage opened"
                }
                is CollageDestination.Recover -> {
                    val recovered = checkNotNull(destination.snapshot.draft)
                    val target = checkNotNull(completedTileTarget)
                    if (target.restoreMatchingRoot) restoreWholeRoot(target.snapshot, target.slot)
                    else {
                        adoptProject(recovered.document, recoveredTileId = recovered.selectedTileId,
                            recoveryVersion = destination.snapshot.version)
                        val initialVersion = retired?.takeIf { it.slot == target.slot }?.version ?: target.snapshot.version
                        recoverySlot = target.slot
                        preserveOtherRoot = true
                        attachedRootVersion = initialVersion
                        acknowledgedRootVersion = initialVersion
                        acknowledgedRoot = null
                        persistSession(recovered.document)
                    }
                    notice = "Last tile edit recovered"
                }
                is CollageDestination.RecoverRoot -> {
                    restoreWholeRoot(destination.snapshot, destination.slot)
                    notice = "Collage recovered"
                }
                is CollageDestination.ResumeChild -> restoreChild(rebasedChild ?: destination.snapshot, checkNotNull(childParent))
                CollageDestination.Back, is CollageDestination.Switch -> {
                    recordTileChanges(latestDocument, resolved)
                    if (latestDocument != resolved) contentRevision++
                    history = resolvedHistory
                    moveSelectionTo(resolved)
                    onDocument(resolved)
                    editingTile = null
                    childWork = null
                    observedChild = null
                    restoredChild = null
                    acknowledgedChild = null
                    persistSession(resolved)
                }
            }
            true
        }
        committingDeparture = true
        try {
            rootRecoveryMutation.withLock {
                // Publication acknowledges the on-disk revision before retirement can read it.
                if (pendingDeparture !== departure) return@withLock
                val accepted = if (destination is CollageDestination.Switch) {
                    try {
                        onTrySwitch?.invoke(destination.mode, commitPrepared) ?: run {
                            if (commitPrepared()) { onSwitch(destination.mode); true } else false
                        }
                    } catch (_: Exception) { false }
                } else commitPrepared()
                if (!accepted) {
                    clearDeparture()
                    conflictNotice = failureMessage ?:
                        "The workspace could not be opened. Your collage and unapplied tile edits are still open."
                } else {
                    onCommitted()
                    if (destination == CollageDestination.Back) onBack()
                }
            }
        } finally {
            committingDeparture = false
        }
    }

    fun requestDeparture(destination: CollageDestination, candidate: CollageDocument = latestDocument,
        child: CollageTileEntry? = null) {
        if (busy() || pendingDeparture != null || saveAttempt != null) return
        if (cancelLayout()) return
        val departure = CollageDeparture(WorkspaceOperationToken(documentId, contentRevision),
            latestDocument, candidate, history.checkpoint(latestDocument, candidate), destination, child)
        pendingDeparture = departure
        menuExpanded = false
        if (dirty(candidate)) showDeparture = true
        else scope.launch { completeDeparture(departure, candidate, departure.candidateHistory) }
    }

    fun startLinkedTransfer(action: CollageFileAction) {
        if (busy() || pendingDeparture != null || saveAttempt != null || editingTile != null) return
        if (action is LinkedCollageAction.Save && action.document.hasCustomStickers()) {
            notice = LINKED_COLLAGE_CUSTOM_STICKER_REASON
            return
        }
        if (cancelLayout()) return
        savedList = false
        linkedTransfer = CollageLinkedTransfer(WorkspaceOperationToken(documentId, contentRevision), action)
    }

    fun validDelete(request: CollageDeleteRequest): Boolean =
        request.token.ownerId == documentId && request.token.contentRevision == contentRevision &&
            request.document == latestDocument && request.child === editingTile &&
            (request.child == null || resolveTile(request.child, null) != null)

    fun requestDeleteWork(child: CollageTileEntry? = null) {
        if (busy() || pendingDeparture != null || saveAttempt != null || deleteWorkRequest != null ||
            !hasCurrentWork() || child !== editingTile || cancelLayout()) return
        val request = CollageDeleteRequest(WorkspaceOperationToken(documentId, contentRevision),
            latestDocument, child)
        if (!validDelete(request)) return
        deleteWorkError = null
        deleteWorkRequest = request
    }

    fun confirmDeleteWork(request: CollageDeleteRequest) {
        if (busy() || deleteWorkRequest != request) return
        if (!validDelete(request)) {
            deleteWorkError = "The collage changed. Cancel and choose Delete again."
            return
        }
        deletingWork = true
        val ownerId = request.token.ownerId
        val visibleRequest = pendingExport
        val editRecoveryVersion = recoveredTileVersion
        val slot = recoverySlot
        scope.launch {
            try {
                rootRecoveryMutation.withLock {
                    if (!validDelete(request) || slot != recoverySlot) {
                        deleteWorkError = "The collage changed. Cancel and choose Delete again."
                        return@withLock
                    }
                    // A checkpoint already writing on IO may acknowledge a newer owned version.
                    val rootVersion = acknowledgedRootVersion
                    var retired: CollageRootRecoveryStore.Retirement? = null
                    var retiredChild: CollageChildRecoveryStore.Retirement? = null
                    var committed = false
                    try {
                        val retained = withContext(Dispatchers.IO) {
                            retired = CollageRootRecoveryStore.discardOwned(context, ownerId, rootVersion, slot)
                            val child = CollageChildRecoveryStore.read(context)
                            val anchor = child.draft?.anchor
                            if (anchor != null && anchor.parentId == ownerId) {
                                retiredChild = CollageChildRecoveryStore.retire(context, anchor, child.version)
                            }
                            val current = exportJournal.read(ExportWorkspace.COLLAGE)
                            check(current != null || visibleRequest == null) { "The export request is unavailable." }
                            val result = if (current == null || (current.nativeOwnerId ?: current.id) != ownerId) current
                            else {
                                val settled = if (current.phase == PendingExportPhase.PICKING) {
                                    checkNotNull(exportJournal.failed(current))
                                } else current
                                checkNotNull(exportJournal.suppressNativeRestore(settled, ownerId))
                            }
                            CollageTileRecoveryStore.discardOwned(context, ownerId, editRecoveryVersion)
                            result
                        }
                        pendingExport = retained
                        if (!validDelete(request)) {
                            deleteWorkError = "The collage changed. Cancel and choose Delete again."
                            return@withLock
                        }
                        mediaToken = null
                        tileSourceChoice = null
                        replaceConfirmation = null
                        preparedRelink = null
                        validatingRelink = null
                        exportLaunchId = null
                        showExport = false
                        showExportRecovery = false
                        clearDeparture()
                        deleteWorkRequest = null
                        adoptProject(CollageDocument())
                        retired?.takeIf { it.slot == recoverySlot }?.let {
                            attachedRootVersion = it.version
                            acknowledgedRootVersion = it.version
                        }
                        committed = true
                        notice = "Collage deleted."
                    } catch (canceled: CancellationException) { throw canceled }
                    catch (_: Exception) {
                        deleteWorkError = "Could not update local recovery. Try Delete again."
                    } finally {
                        if (!committed && (retired != null || retiredChild != null)) {
                            val rolledBack = withContext(NonCancellable + Dispatchers.IO) {
                                val root = runCatching { retired?.let { CollageRootRecoveryStore.undoRetirement(context, it) } }
                                val tile = runCatching { retiredChild?.let { CollageChildRecoveryStore.undoRetirement(context, it) } }
                                root.isSuccess && tile.isSuccess
                            }
                            if (!rolledBack) deleteWorkError = "Local recovery could not be restored. Your collage is still open."
                        }
                    }
                }
            } finally {
                deletingWork = false
            }
        }
    }

    fun resetAllEdits() {
        if (busy() || latestDocument.photos.isEmpty() || cancelLayout()) return
        val next = latestDocument.resetEdits()
        if (next != latestDocument) commit(next)
    }

    fun requestBack() {
        if (menuExpanded) { menuExpanded = false; return }
        if (toolsMenuOpen) { toolsMenuOpen = false; return }
        if (cancelLayout()) return
        if (!toolsVisible && latestDocument.photos.isNotEmpty()) { toolsVisible = true; return }
        if (busy()) { notice = "Finish the current operation before leaving."; return }
        requestDeparture(CollageDestination.Back)
    }
    fun requestSwitch(mode: WorkspaceMode) {
        if (mode != WorkspaceMode.COLLAGE) requestDeparture(CollageDestination.Switch(mode))
    }

    fun cancelSave() {
        if (writingProject) return
        saveAttempt = null
        saveIntent = null
        saveConfirmation = false
        saveCollision = null
        changedSaveName = null
        saveError = null
        saveFailure = null
        clearDeparture()
    }

    fun performSave(intent: ProjectSaveIntent) {
        val attempt = saveAttempt ?: return
        if (writingProject || attempt.ownerId != documentId || changedSaveName != null) return
        val changedName = attempt.newNameAfterConflict
        if (changedName != null) {
            if (intent !is ProjectSaveIntent.Create) return
            if (CollageStore.normalizedName(intent.name) == CollageStore.normalizedName(changedName)) {
                saveError = "Enter a new name for this collage."
                return
            }
        }
        val targetToOpen = (pendingDeparture?.destination as? CollageDestination.Open)?.project?.project
        if (intent is ProjectSaveIntent.Replace && targetToOpen != null &&
            intent.expected.id == targetToOpen.id && attempt.target?.id != targetToOpen.id) {
            saveCollision = null
            saveIntent = null
            saveError = "Choose a different name from the collage you are opening."
            return
        }
        saveIntent = intent
        saveConfirmation = false
        saveCollision = null
        saveError = null
        saveFailure = null
        writingProject = true
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    CollageStore.saveNamed(context, intent, attempt.content)
                }
                if (attempt.ownerId != documentId || saveAttempt !== attempt) return@launch
                when (result) {
                    is ProjectSaveResult.Saved -> {
                        savedProject = result.project
                        savedDocument = attempt.content
                        savedOriginalDocument = null
                        savedHistory = attempt.history
                        saveAttempt = null
                        saveIntent = null
                        notice = "Collage project saved"
                        persistSession()
                        val pending = pendingDeparture
                        if (pending != null && pending.token.operationId == attempt.departureToken) {
                            val target = pending.destination as? CollageDestination.Open
                            val refreshed = if (target?.project?.project?.id == result.project.id)
                                pending.copy(destination = CollageDestination.Open(
                                    NamedProject(result.project, attempt.content))) else pending
                            if (refreshed !== pending) pendingDeparture = refreshed
                            completeDeparture(refreshed, attempt.content, attempt.history)
                        }
                    }
                    is ProjectSaveResult.Exists -> {
                        if (attempt.newNameAfterConflict != null) {
                            saveIntent = null
                            saveError = "That name is already in use. Choose a new name."
                        } else if (attempt.asCopy && result.project.id == attempt.target?.id) {
                            saveIntent = null
                            saveError = "Save as needs a different name from this project's current name."
                        } else saveCollision = result.project
                    }
                    is ProjectSaveResult.Rejected -> {
                        saveFailure = result.reason
                        saveError = when (result.reason) {
                            ProjectSaveFailure.FULL -> "All 12 saved collage slots are full. Free a slot in Saved collages " +
                                "before saving a new project. Your current edits are still open."
                            ProjectSaveFailure.TOO_LARGE -> "This collage is too large to save. Return to the collage " +
                                "to simplify its edits or remove a photo before saving again."
                            ProjectSaveFailure.TARGET_CHANGED -> {
                                changedSaveName = intent.requestedName
                                saveIntent = null
                                null
                            }
                            ProjectSaveFailure.INVALID_NAME -> {
                                saveIntent = null
                                "Enter a project name."
                            }
                            ProjectSaveFailure.INVALID_DOCUMENT -> if (!CollageMath.validCount(attempt.content.photos.size)) {
                                "Keep one to twenty photos in the collage before saving again."
                            } else {
                                "A tile uses a photo reference that cannot be saved. Replace it with a local photo before saving again."
                            }
                            ProjectSaveFailure.STORAGE_FAILURE -> "Could not save the collage. Your edits are still open. Check local storage and retry."
                        }
                    }
                }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                if (attempt.ownerId == documentId) saveError = "Could not save the collage. Your edits are still open."
            } finally { writingProject = false }
        }
    }

    fun beginSave(asCopy: Boolean = false, departure: CollageDeparture? = null) {
        if (busy() || saveAttempt != null || cancelLayout()) return
        val content = departure?.candidate ?: latestDocument
        if (!CollageMath.validCount(content.photos.size)) {
            notice = "Add at least one photo before saving this collage."
            return
        }
        showDeparture = false
        naming = if (asCopy) "" else savedProject?.name.orEmpty()
        changedSaveName = null
        saveError = null
        saveFailure = null
        val attempt = CollageSaveAttempt(documentId, content,
            departure?.candidateHistory ?: history, savedProject, asCopy, departure?.token?.operationId)
        saveAttempt = attempt
        saveIntent = if (!asCopy && attempt.target != null) ProjectSaveIntent.Update(attempt.target) else null
        if (saveIntent != null) {
            if (departure != null) performSave(saveIntent!!) else saveConfirmation = true
        }
    }

    fun requestProjects() {
        if (busy()) return
        loadingProject = true
        val owner = documentId
        scope.launch {
            try {
                val names = withContext(Dispatchers.IO) { CollageStore.names(context) }
                if (owner == documentId) {
                    savedNames = names
                    savedChoice = null
                    projectOpenError = null
                    savedList = true
                }
            } catch (canceled: CancellationException) { throw canceled }
            catch (_: Exception) { notice = "Saved collages could not be listed. Your work is unchanged." }
            finally { loadingProject = false }
        }
    }
    fun requestOpen(name: String) {
        if (busy()) return
        val token = WorkspaceOperationToken(documentId, contentRevision)
        loadingProject = true
        scope.launch {
            val candidate = try {
                withContext(Dispatchers.IO) { CollageStore.loadNamed(context, name) }
            } catch (canceled: CancellationException) { throw canceled }
            catch (_: Exception) { null }
            loadingProject = false
            if (token.ownerId != documentId || token.contentRevision != contentRevision) return@launch
            if (candidate == null) projectOpenError = "This saved collage could not be opened. Your current work is unchanged."
            else {
                savedList = false
                requestDeparture(CollageDestination.Open(candidate))
            }
        }
    }
    fun chooseRoot(choice: CollageDestination.RecoverRoot) {
        rootChoices = emptyList()
        val recovered = checkNotNull(choice.snapshot.draft)
        if (recovered.document == latestDocument && recovered.session == recoverySession(latestDocument))
            notice = "That collage is already open."
        else requestDeparture(choice)
    }

    fun retainReadPermission(uri: Uri) {
        try { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        catch (_: SecurityException) { }
    }

    fun relinkRoot(request: CollageRootRelink, uri: Uri?) {
        if (rootRelink !== request) return
        rootRelink = null
        fun ownsRequest() = request.owner.ownerId == documentId &&
            request.owner.contentRevision == contentRevision && !hasCurrentWork()
        if (uri == null || !ownsRequest()) {
            request.leases.forEach(ProLinkGrantLeases.Lease::close)
            if (uri == null && ownsRequest()) notice = "Original selection canceled. You can recover this collage again."
            return
        }
        val target = request.target
        val leases = request.leases.toMutableList()
        recoveringTileEdit = true
        scope.launch {
            var next: CollageRootRelink? = null
            var blockedWithoutPosition = false
            try {
                rootRecoveryMutation.withLock {
                    val adopted = withContext(Dispatchers.IO) {
                        val job = currentCoroutineContext()
                        check(CollageRootRecoveryStore.read(context, target.slot).version == target.snapshot.version)
                        val pending = target.snapshot.copy(draft = request.staged ?: target.snapshot.draft)
                        val rebound = pending.rebinding(request.original, uri, allowNamed = true)
                        val owner = rebound.session.documentId
                        fun checkTileRecovery() {
                            if (CollageChildRecoveryStore.read(context).draft?.anchor?.parentId == owner ||
                                CollageTileRecoveryStore.read(context).draft?.ownerId == owner) {
                                throw CollageRootRecoveryStore.RelinkHasPendingTile()
                            }
                        }
                        checkTileRecovery()
                        val mode = Intent.FLAG_GRANT_READ_URI_PERMISSION
                        val selected = uri.toString()
                        rootRelinkGrants.hold(selected, alreadyHeld = {
                            resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
                        }, acquire = { retainReadPermission(uri) },
                            release = { runCatching { resolver.releasePersistableUriPermission(uri, mode) } })
                            ?.let(leases::add)
                        try {
                            if (rebound.session.savedProject != null) {
                                check(uri.authority == context.packageName + ".nativework" ||
                                    resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission })
                            }
                            rebound.verify(context, selected to request.original.identity) { job.ensureActive() }
                        } catch (failure: CollageRootRecoveryStore.UnavailableOriginal) {
                            if (failure.uri != selected && failure.uri !in request.repaired) {
                                if (pending.copy(draft = rebound).canRelink(failure, allowNamed = true)) {
                                    next = request.copy(
                                        owner = WorkspaceOperationToken(request.owner.ownerId, request.owner.contentRevision),
                                        original = failure, staged = rebound, repaired = request.repaired + selected,
                                        leases = leases.toList()
                                    )
                                } else {
                                    blockedWithoutPosition = savedOriginalPhotoPositions(rebound, failure) == null
                                }
                            }
                            throw failure
                        }
                        checkTileRecovery()
                        CollageRootRecoveryStore.publish(context, target.snapshot, rebound, target.slot,
                            preserveOtherOwner = true) { job.ensureActive() }.also {
                            leases.forEach(ProLinkGrantLeases.Lease::adopted)
                        }
                    }
                    restoreWholeRoot(adopted, target.slot)
                    notice = "Collage recovered"
                }
            } catch (canceled: CancellationException) { throw canceled }
            catch (tile: CollageRootRecoveryStore.RelinkHasPendingTile) {
                notice = tile.message.orEmpty()
            } catch (_: Exception) {
                val further = next
                if (further != null && ownsRequest()) {
                    currentCoroutineContext().ensureActive()
                    notice = ""
                    rootRelink = further
                } else notice = if (blockedWithoutPosition) {
                    "$SAVED_ORIGINAL_WITHOUT_POSITION The collage recovery copy is unchanged."
                } else "Could not verify the original photo. The collage recovery copy is unchanged."
            } finally {
                if (next == null || rootRelink !== next) leases.forEach(ProLinkGrantLeases.Lease::close)
                recoveringTileEdit = false
            }
        }
    }

    fun relinkChild(request: CollageChildRelink, uri: Uri?) {
        if (childRelink !== request) return
        childRelink = null
        fun ownsRequest(): Boolean =
            request.owner.ownerId == documentId && request.owner.contentRevision == contentRevision && !hasCurrentWork()
        if (!ownsRequest()) return
        if (uri == null) {
            notice = "Original selection canceled. Your tile editing draft is unchanged."
            return
        }
        recoveringTileEdit = true
        scope.launch {
            var sharedDraftKept = false
            try {
                rootRecoveryMutation.withLock {
                    if (!ownsRequest()) return@withLock
                    val (published, parent) = withContext(Dispatchers.IO) {
                        val job = currentCoroutineContext()
                        val original = request.target.snapshot
                        val shared = request.sharedOriginal
                        val rebound = if (shared == null) CollageChildRecoveryStore.relinkingOriginal(original, uri)
                            else CollageChildRecoveryStore.relinkingSharedOriginal(context, original, shared, uri) {
                                job.ensureActive()
                            }
                        val mode = Intent.FLAG_GRANT_READ_URI_PERMISSION
                        val grant = rootRelinkGrants.hold(uri.toString(), alreadyHeld = {
                            resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
                        }, acquire = { retainReadPermission(uri) },
                            release = { runCatching { resolver.releasePersistableUriPermission(uri, mode) } })
                        try {
                            if (rebound.parentRelink != null || rebound.child.savedOriginalUri != null) {
                                check(uri.authority == context.packageName + ".nativework" ||
                                    resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission })
                            }
                            val verified = CollageChildRecoveryStore.verify(context, rebound) { job.ensureActive() }
                            val kept = CollageChildRecoveryStore.publish(context, original.version, rebound) {
                                job.ensureActive()
                            }
                            grant?.adopted()
                            sharedDraftKept = rebound.parentRelink != null
                            val parent = CollageChildRecoveryStore.finishParentRelink(context, kept, verified) {
                                job.ensureActive()
                            }
                            kept to parent
                        } finally { grant?.close() }
                    }
                    if (ownsRequest()) {
                        restoreChild(published, parent)
                        notice = "Original relinked. Tile edits restored."
                    }
                }
            } catch (canceled: CancellationException) { throw canceled }
            catch (_: Exception) {
                notice = if (sharedDraftKept) "The relinked draft was kept. Resume tile editing to finish recovery."
                    else "Could not verify the original photo. Your tile editing draft is unchanged."
            } finally { recoveringTileEdit = false }
        }
    }

    fun requestRootRecovery() {
        if (busy() || pendingDeparture != null || saveAttempt != null || cancelLayout()) return
        menuExpanded = false
        val token = WorkspaceOperationToken(documentId, contentRevision)
        recoveringTileEdit = true
        scope.launch {
            val available = try {
                withContext(Dispatchers.IO) {
                    val reads = CollageRootRecoveryStore.Slot.entries.map { slot ->
                        runCatching { CollageDestination.RecoverRoot(CollageRootRecoveryStore.read(context, slot), slot) }
                    }
                    val choices = reads.mapNotNull { it.getOrNull()?.takeIf { choice -> choice.snapshot.draft != null } }
                    if (choices.isEmpty()) reads.forEach { it.getOrThrow() }
                    choices
                }
            } catch (canceled: CancellationException) { throw canceled }
            catch (_: Exception) {
                conflictNotice = "Collage recovery is unavailable. Your current collage is unchanged."
                return@launch
            } finally { recoveringTileEdit = false }
            if (token.ownerId != documentId || token.contentRevision != contentRevision) return@launch
            when (available.size) {
                0 -> notice = if (rootRecoveryFailed) "The current collage could not be kept for recovery."
                    else "No complete collage to recover."
                1 -> chooseRoot(available.single())
                else -> rootChoices = available
            }
        }
    }

    childRelink?.let { request ->
        key(request.owner.operationId) {
            val saved = checkNotNull(request.target.snapshot.draft)
            val parent = saved.parent.takeIf { it.session.documentId == saved.anchor.parentId }
            val shared = request.sharedOriginal
            val source = if (shared != null) {
                val positions = savedOriginalPhotoPositions(parent, shared)
                if (positions == null) SAVED_ORIGINAL_WITHOUT_POSITION
                else "The requested original is used by $positions in the saved collage and by the saved tile edit."
            } else {
                val index = parent?.document?.photos?.indexOfFirst { it.id == saved.anchor.tileId } ?: -1
                val tile = if (index >= 0) " for Photo ${index + 1}" else ""
                "The saved tile edit$tile needs its original. The collage’s originals were already checked."
            }
            CollageOriginalRecoveryDialog("Locate an original to resume tile editing", source,
                ownsRequest = {
                    childRelink === request && request.owner.ownerId == documentId &&
                        request.owner.contentRevision == contentRevision && !hasCurrentWork()
                }) { relinkChild(request, it) }
        }
    }

    rootRelink?.let { request ->
        key(request.owner.operationId) {
            val positions = savedOriginalPhotoPositions(request.staged ?: request.target.snapshot.draft, request.original)
            val source = if (positions == null) SAVED_ORIGINAL_WITHOUT_POSITION
                else "The requested original is used by $positions in the saved collage."
            val title = if (request.staged == null) "Locate an original to recover the collage" else "Locate the next original"
            CollageOriginalRecoveryDialog(title, source,
                ownsRequest = {
                    rootRelink === request && request.owner.ownerId == documentId &&
                        request.owner.contentRevision == contentRevision && !hasCurrentWork()
                }) { relinkRoot(request, it) }
        }
    }

    fun startChild(entry: CollageTileEntry) {
        if (resolveTile(entry, null) == null) return
        childWork = null
        observedChild = null
        restoredChild = null
        acknowledgedChild = null
        editingTile = entry
    }

    fun ownsTileSelection(target: CollageTileSelection): Boolean =
        target.session === tileSelection && target.parentRevision == contentRevision && tileEntry() == target.entry

    fun canUseTileControls(): Boolean =
        editingTile == null && section == CollageSection.TILES &&
            toolsVisible && toolsExpanded && !menuExpanded && !toolsMenuOpen && !showHelp && !savedList &&
            saveAttempt == null && conflictNotice == null && pendingDeparture == null && !showExport &&
            !showExportRecovery && deleteWorkRequest == null && replaceConfirmation == null && preparedRelink == null &&
            childChoice == null && rootChoices.isEmpty() && tileSourceChoice == null

    fun canUseSelectedTileActions(target: CollageTileSelection): Boolean =
        ownsTileSelection(target) && canUseTileControls()

    fun selectDisplayedPhoto(tileId: String, ownerId: String, revision: Long) {
        if (busy() || !canUseTileControls() || documentId != ownerId || contentRevision != revision) return
        val index = latestDocument.photos.indexOfFirst { it.id == tileId }
        if (index >= 0) selectPhoto(index)
    }

    fun requestEditingTile(action: MountedCollageTileAction) {
        val target = action.target
        // Bind fresh Edit to the outstanding picker shown with the selected tile.
        fun canStart() = action.mounted && target.addPhotosToken === mediaToken && canUseSelectedTileActions(target)
        if (busy() || !canStart() || cancelLayout()) return
        recoveringTileEdit = true
        scope.launch {
            try {
                val existing = withContext(Dispatchers.IO) { CollageChildRecoveryStore.available(context) }
                if (!canStart()) return@launch
                if (existing.draft != null) childChoice = CollageChildChoice(target, existing)
                else startChild(target.entry)
            } catch (canceled: CancellationException) { throw canceled }
            catch (_: Exception) {
                if (canStart()) {
                    startChild(target.entry)
                    notice = "The saved tile recovery copy could not be read."
                }
            } finally { recoveringTileEdit = false }
        }
    }

    fun removeSelectedTile(action: MountedCollageTileAction) {
        val target = action.target
        if (busy() || !action.mounted || target.addPhotosToken != null || mediaToken != null ||
            !canUseSelectedTileActions(target) || cancelLayout()) return
        val current = latestDocument
        val next = current.copy(photos = current.photos.filterNot { it.id == target.entry.tile.id })
        commit(next)
        selectPhoto(selected.coerceIn(0, next.photos.lastIndex.coerceAtLeast(0)), newSession = true)
    }

    fun moveSelectedTile(action: MountedCollageTileAction, offset: Int) {
        val target = action.target
        if (busy() || !action.mounted || target.addPhotosToken !== mediaToken ||
            !canUseSelectedTileActions(target)) return
        val current = latestDocument
        val from = current.photos.indexOfFirst { it.id == target.entry.tile.id }
        val to = from + offset
        if (from !in current.photos.indices || to !in current.photos.indices) return
        commit(current.copy(photos = CollageMath.move(current.photos, from, to)))
        selectPhoto(to)
    }

    fun discardPriorChild(choice: CollageChildChoice) {
        if (busy() || childChoice !== choice || !ownsTileSelection(choice.target)) return
        val exact = choice.saved
        val older = exact.draft ?: return
        recoveringTileEdit = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    checkNotNull(CollageChildRecoveryStore.retire(context, older.anchor, exact.version))
                }
                if (childChoice === choice) {
                    childChoice = null
                    if (canUseSelectedTileActions(choice.target)) startChild(choice.target.entry)
                }
            } catch (canceled: CancellationException) { throw canceled }
            catch (_: Exception) { conflictNotice = "The saved draft changed. Your current collage is unchanged." }
            finally { recoveringTileEdit = false }
        }
    }

    fun requestResumeChild(snapshot: CollageChildRecoveryStore.Snapshot) {
        if (busy() || editingTile != null || pendingDeparture != null || saveAttempt != null || cancelLayout()) return
        val saved = snapshot.draft ?: return
        val live = CollageRootRecoveryStore.Draft(latestDocument, recoverySession(latestDocument))
        val sameDocument = live.session.contentRevision == saved.parent.session.contentRevision &&
            live.document == saved.parent.document
        val rebindSavedParent = saved.anchor.parentId == documentId && saved.parentRelink == null &&
            sameDocument && !CollageChildRecoveryStore.hasSameSavedBinding(saved, live)
        if (!rebindSavedParent && (saved.anchor.parentId != documentId || saved.parentRelink != null || sameDocument)) {
            requestDeparture(CollageDestination.ResumeChild(snapshot))
            return
        }
        val conflict = "The tile draft or its source no longer matches the saved parent. Your current collage is unchanged."
        val canResume = if (rebindSavedParent) CollageChildRecoveryStore.canResumeAfterSaveAs(saved, live)
            else CollageChildRecoveryStore.canResumeOnReorderedParent(saved, live)
        if (!canResume) {
            conflictNotice = conflict
            return
        }
        val parent = acknowledgedRoot?.takeIf { it.draft == live && it.version != null }
        if (parent == null) {
            conflictNotice = "Wait for the current collage to be kept, then choose Resume tile editing again."
            return
        }
        val slot = recoverySlot
        recoveringTileEdit = true
        scope.launch {
            try {
                rootRecoveryMutation.withLock {
                    fun stillOwnsParent() = recoverySlot == slot && acknowledgedRoot == parent &&
                        live == CollageRootRecoveryStore.Draft(latestDocument, recoverySession(latestDocument)) &&
                        editingTile == null && pendingDeparture == null
                    check(stillOwnsParent())
                    val recovered = withContext(Dispatchers.IO) {
                        val task = currentCoroutineContext()
                        if (rebindSavedParent) {
                            checkNotNull(CollageChildRecoveryStore.rebindSavedParent(context, snapshot, slot, parent) {
                                task.ensureActive()
                            })
                        } else {
                            checkNotNull(CollageChildRecoveryStore.rebaseReorderedParent(context, snapshot, slot to parent) {
                                task.ensureActive()
                            }).child
                        }
                    }
                    if (stillOwnsParent()) mountRestoredChild(recovered)
                    else conflictNotice = conflict
                }
            } catch (canceled: CancellationException) { throw canceled }
            catch (_: Exception) { conflictNotice = conflict }
            finally { recoveringTileEdit = false }
        }
    }

    fun requestChildRecovery() {
        if (busy() || editingTile != null || pendingDeparture != null || saveAttempt != null || cancelLayout()) return
        menuExpanded = false
        val token = WorkspaceOperationToken(documentId, contentRevision)
        recoveringTileEdit = true
        scope.launch {
            val snapshot = try {
                withContext(Dispatchers.IO) { CollageChildRecoveryStore.available(context) }
            } catch (canceled: CancellationException) { throw canceled }
            catch (_: Exception) {
                conflictNotice = "The tile editing draft is unavailable. Your current collage is unchanged."
                return@launch
            } finally { recoveringTileEdit = false }
            if (token.ownerId != documentId || token.contentRevision != contentRevision) return@launch
            if (snapshot.draft == null) notice = "No tile editing draft to resume."
            else requestResumeChild(snapshot)
        }
    }

    fun requestTileRecovery() {
        if (busy() || pendingDeparture != null || saveAttempt != null || cancelLayout()) return
        menuExpanded = false
        val token = WorkspaceOperationToken(documentId, contentRevision)
        recoveringTileEdit = true
        scope.launch {
            val snapshot = try {
                withContext(Dispatchers.IO) { CollageTileRecoveryStore.read(context) }
            } catch (canceled: CancellationException) { throw canceled }
            catch (_: Exception) {
                conflictNotice = "The last tile edit or one of its original photos is unavailable. Your current collage is unchanged."
                return@launch
            } finally {
                recoveringTileEdit = false
            }
            if (token.ownerId != documentId || token.contentRevision != contentRevision) return@launch
            val recovered = snapshot.draft
            if (recovered == null) notice = "No completed tile edit to recover."
            else if (recovered.document == latestDocument &&
                (recovered.ownerId == documentId || snapshot.version == recoveredTileVersion)) {
                selectPhoto(latestDocument.photos.indexOfFirst { it.id == recovered.selectedTileId })
                section = CollageSection.TILES
                notice = "That tile edit is already open."
            } else requestDeparture(CollageDestination.Recover(snapshot))
        }
    }

    fun requestDelete(name: String) {
        if (busy()) return
        loadingProject = true
        val owner = documentId
        scope.launch {
            try {
                val target = withContext(Dispatchers.IO) { CollageStore.loadNamed(context, name)?.project }
                if (owner != documentId) return@launch
                if (target == null) projectOpenError = "The saved collage could not be identified safely."
                else { savedList = false; deleteChoice = target }
            } catch (canceled: CancellationException) { throw canceled }
            catch (_: Exception) { projectOpenError = "The saved collage could not be identified safely." }
            finally { loadingProject = false }
        }
    }

    fun addPhotos(uris: List<Uri>, token: WorkspaceOperationToken) {
        if (uris.isEmpty() || token.ownerId != documentId || token.contentRevision != contentRevision) return
        val remaining = CollageMath.MAX_PHOTOS - latestDocument.photos.size
        if (remaining <= 0) { notice = "A collage supports up to twenty photos."; return }
        preparingSources = true
        scope.launch {
            try {
                val chosen = uris.take(remaining)
                chosen.forEach { retainReadPermission(it) }
                val added = withContext(Dispatchers.IO) {
                    val job = currentCoroutineContext()
                    chosen.map { uri ->
                        val identity = prepareCollageSource(context, uri) { job.ensureActive() }
                        CollagePhoto(uri.toString(), sourceIdentity = identity)
                    }
                }
                preparingSources = false
                if (token.ownerId != documentId || token.contentRevision != contentRevision) return@launch
                val before = latestDocument
                commit(before.copy(photos = before.photos + added))
                selectPhoto(before.photos.size)
                notice = if (uris.size > remaining) {
                    val skipped = uris.size - added.size
                    val addedPhotos = if (added.size == 1) "1 photo" else "${added.size} photos"
                    val skippedPhotos = if (skipped == 1) "1 photo" else "$skipped photos"
                    "Added $addedPhotos. Skipped $skippedPhotos because the collage reached its " +
                        "${CollageMath.MAX_PHOTOS}-photo limit."
                } else (before.photos.size + added.size).toString() + " photos in collage"
            } catch (canceled: CancellationException) { throw canceled }
            catch (_: OutOfMemoryError) { notice = "Not enough memory to open these photos. Your collage is unchanged." }
            catch (_: Exception) { notice = "A selected photo could not be opened. Your collage is unchanged." }
            finally { preparingSources = false }
        }
    }

    CollageAddPhotoPicker(mediaToken) { token, uris ->
        if (mediaToken?.operationId == token.operationId) {
            mediaToken = null
            if (editingTile == null && childChoice == null &&
                pendingDeparture?.destination !is CollageDestination.ResumeChild) {
                addPhotos(uris, token)
            }
        }
    }
    fun ownsRelinkSelection(choice: TileSourceChoice): Boolean =
        choice.relinkSelection == null || (choice.relinkSelection === tileSelection && tileEntry() == choice.entry)

    CollageTileSourcePicker(tileSourceChoice) { choice, uri ->
        // An obsolete null, duplicate or late result cannot consume a newer choice.
        if (tileSourceChoice?.operationId == choice.operationId) {
            tileSourceChoice = null
            if (uri != null && ownsRelinkSelection(choice) && resolveTile(choice.entry, null) != null) {
                preparingSources = true
                scope.launch {
                    try {
                        retainReadPermission(uri)
                        val prepared = withContext(Dispatchers.IO) {
                            val job = currentCoroutineContext()
                            val checkActive = { job.ensureActive() }
                            val old = choice.entry.tile
                            val expected = if (choice.keepEdits) old.sourceIdentity ?: try {
                                val original = ProMaskSource.open(context, Uri.parse(old.uri), 256, 65_536L,
                                    checkActive = checkActive)
                                original.bitmap.recycle()
                                original.source
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { null } else null
                            val identity = prepareCollageSource(context, uri, expected, checkActive)
                            // Confirmation may establish a working source without verifying its historical predecessor.
                            PreparedTileSource(choice, old.copy(uri = uri.toString(),
                                edits = if (choice.keepEdits) old.edits else EditDocument(),
                                sourceIdentity = identity),
                                matchesPreviousSource = expected != null)
                        }
                        preparingSources = false
                        if (!ownsRelinkSelection(choice) || resolveTile(choice.entry, null) == null) {
                            conflictNotice = "The selected tile changed. Its current source and edits were preserved."
                            return@launch
                        }
                        if (choice.keepEdits) preparedRelink = prepared
                        else resolveTile(choice.entry, prepared.photo)?.let {
                            commit(it, forceSourceId = prepared.photo.id)
                            notice = "Photo replaced; its old adjustments were cleared."
                        }
                    } catch (canceled: CancellationException) { throw canceled }
                    catch (_: ProMaskSource.Changed) {
                        notice = "This file differs from the tile's source. Use Replace for a different photo."
                    }
                    catch (_: OutOfMemoryError) { notice = "Not enough memory to open that photo. The tile is unchanged." }
                    catch (_: Exception) { notice = "That photo could not be opened. The original tile and edits are unchanged." }
                    finally { preparingSources = false }
                }
            }
        }
    }
    fun dismissRelink(prepared: PreparedTileSource) {
        if (preparedRelink !== prepared) return
        preparedRelink = null
        if (validatingRelink === prepared) validatingRelink = null
    }

    val relinkRequest = validatingRelink
    LaunchedEffect(relinkRequest) {
        val prepared = relinkRequest ?: return@LaunchedEffect
        if (validatingRelink !== prepared || preparedRelink !== prepared) return@LaunchedEffect
        val failure = try {
            withContext(Dispatchers.IO) {
                val job = currentCoroutineContext()
                prepareCollageSource(context, Uri.parse(prepared.photo.uri), prepared.photo.sourceIdentity) {
                    job.ensureActive()
                }
            }
            null
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: ProMaskSource.Changed) { "The file changed while confirming. Choose the tile source again." }
        catch (_: OutOfMemoryError) { "Not enough memory to verify that photo. The tile is unchanged." }
        catch (_: Exception) { "That photo could not be verified. The tile and its edits are unchanged." }

        currentCoroutineContext().ensureActive()
        if (validatingRelink !== prepared || preparedRelink !== prepared) return@LaunchedEffect
        val next = resolveTile(prepared.choice.entry, prepared.photo.takeIf { failure == null })
        dismissRelink(prepared)
        if (next == null || !ownsRelinkSelection(prepared.choice) || busy()) {
            conflictNotice = "The tile changed. Its existing source and edits were preserved."
        } else if (failure != null) notice = failure
        else {
            commit(next, forceSourceId = prepared.photo.id)
            notice = if (prepared.matchesPreviousSource) "Source relinked. Tile edits are kept."
                else "Source relinked with its adjustments. Check that the photo and edit alignment match."
        }
    }

    fun launchTileSource(choice: TileSourceChoice) {
        if (busy() || tileSourceChoice != null || !ownsRelinkSelection(choice) ||
            resolveTile(choice.entry, null) == null) return
        tileSourceChoice = choice
    }
    fun canRelink(entry: CollageTileEntry): Boolean =
        entry.tile.sourceIdentity != null || missingTileId == entry.tile.id

    fun requestRelink(entry: CollageTileEntry, revision: Long, selection: Any) {
        if (editingTile != null || section != CollageSection.TILES || !toolsVisible || !toolsExpanded ||
            menuExpanded || toolsMenuOpen || showHelp || savedList || saveAttempt != null || conflictNotice != null ||
            pendingDeparture != null || showExport || showExportRecovery || deleteWorkRequest != null ||
            replaceConfirmation != null || preparedRelink != null || childChoice != null || rootChoices.isNotEmpty() ||
            mediaToken != null || layoutGestureStart != null ||
            contentRevision != revision || !canRelink(entry)) return
        launchTileSource(TileSourceChoice(entry, relinkSelection = selection))
    }

    fun requestReplace(action: MountedCollageTileAction) {
        val target = action.target
        if (busy() || !action.mounted || target.addPhotosToken != null || mediaToken != null ||
            !canUseSelectedTileActions(target)) return
        replaceConfirmation = TileSourceChoice(target.entry)
    }
    fun openMulti() {
        if (busy() || mediaToken != null || cancelLayout()) return
        if (latestDocument.photos.size >= CollageMath.MAX_PHOTOS) {
            notice = "Maximum of twenty photos reached."
            return
        }
        mediaToken = WorkspaceOperationToken(documentId, contentRevision)
    }

    fun finishChild() {
        editingTile = null
        childWork = null
        observedChild = null
        restoredChild = null
        acknowledgedChild = null
    }

    fun checkpointToKeep(
        entry: CollageTileEntry, revision: CollageChildRevision
    ): CollageChildRecoveryStore.Snapshot? {
        if (editingTile !== entry || busy() || pendingDeparture != null || observedChild != revision ||
            resolveTile(entry, null) == null) return null
        val checkpoint = acknowledgedChild ?: return null
        val draft = checkpoint.draft ?: return null
        val anchor = draft.anchor
        val parent = acknowledgedRoot ?: return null
        if (checkpoint.version == null || draft.child != childWork ||
            draft.child.editorOwner != revision.editorOwner || draft.child.revision != revision.revision ||
            anchor.parentId != entry.parentId || anchor.tileId != entry.tile.id ||
            anchor.tileRevision != entry.sourceRevision || anchor.parentVersion != parent.version ||
            draft.parent != parent.draft ||
            draft.parent != CollageRootRecoveryStore.Draft(latestDocument, recoverySession(latestDocument))) return null
        return checkpoint
    }

    fun keepChildDraft(entry: CollageTileEntry, revision: CollageChildRevision): Boolean {
        val checkpoint = checkpointToKeep(entry, revision) ?: return false
        val parent = acknowledgedRoot ?: return false
        val parentDraft = parent.draft ?: return false
        val mounted = mountedChild?.checkpoint ?: return false
        val slot = recoverySlot
        keepingTileDraft = true
        scope.launch {
            var acquired = false
            var kept = false
            try {
                rootRecoveryMutation.withLock {
                    withContext(Dispatchers.IO) {
                        check(CollageRootRecoveryStore.read(context, slot) == parent)
                        CollageChildRecoveryStore.pauseMountedDraft(context, mounted, checkpoint)
                        acquired = true
                    }
                    check(editingTile === entry && resolveTile(entry, null) != null && observedChild == revision &&
                        acknowledgedChild == checkpoint && acknowledgedRoot == parent && recoverySlot == slot &&
                        parentDraft.document == latestDocument && parentDraft.session == recoverySession(latestDocument) &&
                        pendingDeparture == null)
                    finishChild()
                    kept = true
                    notice = "Tile draft kept. Choose Resume tile editing to continue."
                }
            } catch (canceled: CancellationException) { throw canceled }
            catch (_: Exception) {
                conflictNotice = "Could not keep the current tile draft. Your edits are still open."
            } finally {
                try {
                    if (acquired && !kept) withContext(NonCancellable + Dispatchers.IO) {
                        CollageChildRecoveryStore.resumeMountedDraft(mounted, checkpoint)
                    }
                } finally { keepingTileDraft = false }
            }
        }
        return true
    }

    fun closeChild(entry: CollageTileEntry) {
        if (editingTile !== entry || busy() || pendingDeparture != null) return
        val mounted = mountedChild ?: return
        val liveAtCancel = mounted.settledCloseRevision() ?: return
        // The persisted draft can belong to a photo deliberately replaced inside this tile.
        val confirmed = observedChild
        if (confirmed == null) {
            finishChild()
            return
        }
        val checkpointOwner = mounted.checkpoint
        recoveringTileEdit = true
        scope.launch {
            var retired: CollageChildRecoveryStore.Retirement? = null
            var committed = false
            try {
                withContext(Dispatchers.IO) {
                    retired = CollageChildRecoveryStore.retireMounted(context, checkpointOwner, entry.parentId,
                        entry.tile.id, entry.sourceRevision, confirmed.editorOwner, confirmed.revision)
                }
                if (editingTile === entry && pendingDeparture == null) {
                    if (observedChild == confirmed && mounted.settledCloseRevision() == liveAtCancel) {
                        finishChild()
                        committed = true
                    } else conflictNotice = "The tile changed while closing. Your edits are still open."
                }
            } catch (canceled: CancellationException) { throw canceled }
            catch (_: Exception) {
                conflictNotice = "Could not close the tile draft. Your edits are still open."
            } finally {
                try {
                    if (!committed) withContext(NonCancellable + Dispatchers.IO) {
                        runCatching { CollageChildRecoveryStore.undoMountedRetirement(context, checkpointOwner, retired) }
                    }
                } finally { recoveringTileEdit = false }
            }
        }
    }

    fun applyCompletedTile(entry: CollageTileEntry, edited: CollagePhoto?) {
        // An unchanged tile can be opened again by a different child editor.
        if (editingTile !== entry || busy() || pendingDeparture != null) return
        val next = resolveTile(entry, edited)
        if (next == null) {
            conflictNotice = "This tile changed elsewhere. Your unapplied photo edits remain open; no other tile was changed."
            return
        }
        fun install() {
            commit(next)
            selectPhoto(next.photos.indexOfFirst { it.id == entry.tile.id }.coerceAtLeast(0))
            finishChild()
        }
        if (next == latestDocument) {
            closeChild(entry)
            return
        }
        if (next.photos.any { it.sourceIdentity == null }) {
            install()
            return
        }
        val token = WorkspaceOperationToken(documentId, contentRevision)
        val original = acknowledgedChild
        val confirmed = observedChild
        val checkpointOwner = mountedChild?.checkpoint
        publishingTileEdit = true
        scope.launch {
            var retired: CollageChildRecoveryStore.Retirement? = null
            var installed = false
            try {
                withContext(Dispatchers.IO) {
                    val coroutine = currentCoroutineContext()
                    beforeCompletedTileWrite()
                    val previous = CollageTileRecoveryStore.read(context)
                    val childFence = original?.draft?.anchor
                    if (childFence != null && childFence.parentId == entry.parentId && childFence.tileId == entry.tile.id) {
                        val last = previous.draft
                        check(previous.version == childFence.completedTileVersion || last == null ||
                            last.ownerId != entry.parentId || last.selectedTileId != entry.tile.id)
                    }
                    val draft = CollageTileRecoveryStore.Draft(token.ownerId, entry.tile.id, next)
                    CollageTileRecoveryStore.publish(context, previous, draft) { coroutine.ensureActive() }
                    // The completed record is durable first. Its version independently
                    // fences this now-applied child from ever replacing it after a stop.
                    retired = runCatching {
                        if (checkpointOwner != null && confirmed != null) {
                            CollageChildRecoveryStore.retireMounted(context, checkpointOwner, entry.parentId,
                                entry.tile.id, entry.sourceRevision, confirmed.editorOwner, confirmed.revision)
                        } else retireMountedChild(entry, original, confirmed?.editorOwner)
                    }.getOrNull()
                }
                publishingTileEdit = false
                if (!busy() && token.ownerId == documentId && token.contentRevision == contentRevision &&
                    editingTile === entry && resolveTile(entry, edited) == next) {
                    install()
                    installed = true
                }
            } catch (canceled: CancellationException) { throw canceled }
            catch (_: Exception) {
                conflictNotice = "Could not retain the completed tile edit. Your photo edits are still open. Choose Done to retry."
            } finally {
                try {
                    if (!installed) withContext(NonCancellable + Dispatchers.IO) {
                        runCatching {
                            if (checkpointOwner != null && confirmed != null) {
                                CollageChildRecoveryStore.undoMountedRetirement(context, checkpointOwner, retired)
                            } else retired?.let { CollageChildRecoveryStore.undoRetirement(context, it) }
                        }
                    }
                } finally { publishingTileEdit = false }
            }
        }
    }

    editingTile?.let { entry ->
        PhotoEditorScreen(
            initialCollagePhoto = entry.tile,
            onDoneCollagePhoto = { applyCompletedTile(entry, it) },
            onCancelCollagePhoto = { closeChild(entry) },
            restoredCollageChild = restoredChild?.draft?.child,
            registerCollageChildCloseState = mountedChild?.registerCloseState,
            canKeepCollageChildDraft = { checkpointToKeep(entry, it) != null },
            onKeepCollageChildDraft = { keepChildDraft(entry, it) },
            collageTilePublishing = {
                editingTile === entry && (publishingTileEdit || keepingTileDraft || pendingDeparture?.child === entry)
            },
            onCollageChildCheckpoint = {
                if (editingTile === entry) {
                    childWork = it
                    if (it != null) observedChild = CollageChildRevision(it.editorOwner, it.revision)
                }
            },
            onDeleteCollageWork = { requestDeleteWork(entry) },
            onRequestCollageWorkspace = { mode, edited ->
                if (editingTile === entry && !busy() && pendingDeparture == null) {
                    val next = resolveTile(entry, edited)
                    if (next == null) conflictNotice = "This tile changed elsewhere. Your unapplied photo edits remain open."
                    else if (mode == WorkspaceMode.COLLAGE) applyCompletedTile(entry, edited)
                    else requestDeparture(CollageDestination.Switch(mode), next, entry)
                }
            }
        )
    }
    BackHandler(enabled = editingTile == null) { requestBack() }

    fun retainExportForRetry(pending: PendingExport, message: String) {
        notice = message
        exportRecoveryError = message
        try {
            pendingExport = exportJournal.failed(pending)
        } catch (_: Exception) {
            pendingExport = exportJournal.read(ExportWorkspace.COLLAGE)
        }
        showExportRecovery = pendingExport != null
    }

    fun runExport(uri: Uri, request: CollageExport, pending: PendingExport) {
        if (request.collage.photos.any { it.uri == uri.toString() }) {
            retainExportForRetry(pending, "Export destination cannot overwrite a source photo.")
            return
        }
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val budget = GeometryMath.safeExportPixels(manager.memoryClass)
        scope.launch {
            exporting = true
            showExportRecovery = false
            exportRecoveryError = null
            notice = "Exporting collage…"
            try {
                val destination = withContext(Dispatchers.IO) {
                    CollageExportDestination(
                        inspectExportDocument(resolver, uri),
                        request.collage.photos.map { it.uri }.distinct().map {
                            inspectExportDocument(resolver, Uri.parse(it))
                        },
                        pending.uncertainDestinations.distinct().map {
                            inspectExportDocument(resolver, Uri.parse(it))
                        }
                    )
                }
                val refusal = destination.initialRefusal()
                if (refusal != null) {
                    retainExportForRetry(pending, refusal)
                    return@launch
                }
                val retained = withContext(Dispatchers.IO) {
                    exportStages.read(pending) { ensureActive() }
                }
                val stage = retained ?: withContext(Dispatchers.Default) {
                    val (width, height) = CollageMath.outputSize(
                        request.collage.layout,
                        request.collage.layout.quality.maxEdge,
                        budget
                    )
                    val frame = currentCoroutineContext()
                    val rendered = CollageSourceSnapshots(context).use { sources ->
                        sources.render(request.collage, width, height, preview = false) { frame.ensureActive() }
                    }
                    try {
                        val target = ExportSizing.layout(rendered, request.settings)
                        try {
                            val (outputWidth, outputHeight) = ImageExportWriter.outputDimensions(target, request.settings)
                            withContext(Dispatchers.IO) {
                                exportStages.write(pending, outputWidth, outputHeight, { ensureActive() }) { stream ->
                                    ImageExportWriter.write(target, request.settings, stream)
                                }
                            }
                        } finally {
                            if (target !== rendered) target.recycle()
                        }
                    } finally {
                        rendered.recycle()
                    }
                }
                withContext(Dispatchers.IO) {
                    exportStages.publishToDestination(
                        pending, stage, resolver, destination, checkActive = { ensureActive() }
                    )
                }
                pendingExport = null
                notice = "Collage saved • ${stage.width} × ${stage.height} • No watermark"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                retainExportForRetry(pending, "Export failed: " + (error.message ?: "unavailable photo"))
            } catch (_: OutOfMemoryError) {
                retainExportForRetry(pending, "There is not enough memory for this collage export.")
            } finally {
                exporting = false
            }
        }
    }

    RecoverableExportPicker(
        pending = pendingExport,
        launchId = exportLaunchId,
        onLaunch = { if (exportLaunchId == it) exportLaunchId = null },
        onLaunchFailed = { pending, error ->
            retainExportForRetry(pending, error.message ?: "Could not open the destination picker")
        },
        onResult = resultReceived@ { pending, result ->
            if (deletingWork) return@resultReceived
            try {
                val active = exportJournal.read(ExportWorkspace.COLLAGE)
                if (active == null || active.id != pending.id || active.phase != PendingExportPhase.PICKING) {
                    return@resultReceived
                }
                if (result.resultCode != Activity.RESULT_OK) {
                    if (exportJournal.cancelPicker(pending)) {
                        exportStages.delete(pending)
                        pendingExport = null
                        showExportRecovery = false
                        notice = "Collage export canceled"
                    }
                } else {
                    val uri = result.data?.data
                    val request = CollageExport.decode(pending)
                    if (uri == null || request == null) {
                        retainExportForRetry(pending, "The export destination or collage could not be restored.")
                    } else {
                        val claimed = exportJournal.claim(pending, uri)
                        if (claimed != null) {
                            pendingExport = claimed
                            runExport(uri, request, claimed)
                        }
                    }
                }
            } catch (error: Exception) {
                retainExportForRetry(pending, error.message ?: "Could not start the collage export")
            }
        }
    )
    fun askToSave() {
        if (busy() || cancelLayout()) return
        val snapshot = latestDocument
        if (!CollageMath.validCount(snapshot.photos.size)) return
        showExport = false
        if (pendingExport != null) {
            showExportRecovery = true
            return
        }
        val settings = exportSettings
        try {
            val pending = exportJournal.begin(ExportWorkspace.COLLAGE, settings.format.mime,
                "GZEditorPro_Collage." + settings.format.extension, CollageExport(snapshot, settings).encode(),
                nativeOwnerId = documentId)
            pendingExport = pending
            exportLaunchId = pending.id
        } catch (error: Exception) {
            notice = "Could not prepare collage export: " + (error.message ?: "local storage failed")
        }
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var previewSourceEpoch by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycle) {
        var paused = false
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) paused = true
            if (event == Lifecycle.Event.ON_RESUME && paused) {
                paused = false
                previewSourceEpoch++
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            endTileSelection()
        }
    }
    val ordinaryCheckpoint = contentRevision > 0L || document != entryDocument ||
        editingTile != null && childWork != null
    val checkpoint: CollageRootRecoveryStore.Draft? = if (layoutGestureStart == null && pendingDeparture == null &&
        !deletingWork && !writingProject && !recoveringTileEdit && !publishingTileEdit && !keepingTileDraft) {
        val draft = CollageRootRecoveryStore.Draft(document, recoverySession(document))
        if (ordinaryCheckpoint || CollageChildRecoveryStore.mayCheckpointSavedParent(acknowledgedRoot, draft)) {
            draft
        } else null
    } else null
    val currentCheckpoint by rememberUpdatedState(checkpoint?.let { it to ordinaryCheckpoint })
    val keepOtherRoot by rememberUpdatedState(preserveOtherRoot)
    val slot = recoverySlot
    LaunchedEffect(context, slot) {
        var expected = rootRecoveryMutation.withLock {
            val owner = documentId
            val snapshot = try {
                withContext(Dispatchers.IO) { CollageRootRecoveryStore.read(context, slot) }
            } catch (canceled: CancellationException) { throw canceled }
            catch (_: Exception) {
                rootRecoveryFailed = true
                return@LaunchedEffect
            }
            if (slot != recoverySlot) return@LaunchedEffect
            if (owner == documentId && attachedRootVersion == null) {
                acknowledgedRootVersion = snapshot.version
                acknowledgedRoot = snapshot
            }
            snapshot
        }
        var observedAttachment: String? = null
        snapshotFlow { attachedRootVersion to currentCheckpoint }.collect { (attachment, checkpoint) ->
            rootRecoveryMutation.withLock {
                if (slot != recoverySlot || attachment != attachedRootVersion) return@withLock
                if (attachment != null && attachment != observedAttachment) {
                    expected = CollageRootRecoveryStore.Snapshot(null, attachment)
                    observedAttachment = attachment
                }
                if (checkpoint == null || checkpoint != currentCheckpoint || deletingWork) return@withLock
                val (draft, ordinary) = checkpoint
                if (draft.session.documentId != documentId) return@withLock
                try {
                    val preserveOther = keepOtherRoot
                    val published = withContext(Dispatchers.IO) {
                        val coroutine = currentCoroutineContext()
                        if (ordinary) {
                            CollageRootRecoveryStore.publish(context, expected, draft, slot, preserveOther) {
                                coroutine.ensureActive()
                            }
                        } else {
                            CollageChildRecoveryStore.checkpointSavedParent(context, expected, draft, slot) {
                                coroutine.ensureActive()
                            }
                        }
                    } ?: return@withLock
                    expected = published
                    if (slot == recoverySlot && attachment == attachedRootVersion &&
                        draft.session.documentId == documentId) {
                        acknowledgedRootVersion = expected.version
                        acknowledgedRoot = expected
                        rootRecoveryFailed = false
                    }
                } catch (canceled: CancellationException) { throw canceled }
                catch (_: Exception) { rootRecoveryFailed = true }
            }
        }
    }

    val child = editingTile
    if (child != null && mountedCheckpoint != null) {
        val recoveredParent = acknowledgedRoot?.takeIf { it.draft != null && it.draft == checkpoint }
            ?: restoredChild?.draft?.takeIf { checkpoint == it.parent }?.let {
                CollageRootRecoveryStore.Snapshot(it.parent, it.anchor.parentVersion)
            }
        KeepCollageChildCheckpoint(
            recoveredParent, child.parentId, child.tile.id, child.sourceRevision,
            childWork.takeIf { !publishingTileEdit && !recoveringTileEdit && !keepingTileDraft && pendingDeparture == null },
            restoredChild, mountedCheckpoint
        ) { acknowledgedChild = it }
    }

    val verifiedSources = document.photos.mapNotNull { photo ->
        photo.sourceIdentity?.let { photo.uri to it }
    }.toSet()
    val previewSources = remember(context, documentId, verifiedSources, previewSourceEpoch) {
        CollageSourceSnapshots(context)
    }
    DisposableEffect(previewSources) { onDispose { previewSources.close() } }
    val previewOwnerId = documentId
    LaunchedEffect(document, previewSources) {
        renderGeneration += 1
        val generation = renderGeneration
        if (document.photos.isEmpty()) {
            preview = null
            missingTileId = null
            rendering = false
            savedNames = withContext(Dispatchers.IO) { CollageStore.names(context) }
            return@LaunchedEffect
        }
        rendering = true
        try {
            delay(125L)
            beforePreviewRender()
            val (width, height) = CollageMath.outputSize(document.layout, 960, 1_300_000L)
            val value = withContext(Dispatchers.Default) {
                val job = currentCoroutineContext()
                previewSources.render(document, width, height, preview = true) { job.ensureActive() }
            }
            preview = CollagePreviewFrame(previewOwnerId, document, value)
            missingTileId = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: CollageRaster.MissingPhoto) {
            preview = null
            missingTileId = document.photos.getOrNull(error.position)?.id
            selectPhoto(error.position)
            section = CollageSection.TILES
            toolsVisible = true
            toolsExpanded = true
            notice = "Photo " + (error.position + 1) +
                " is inaccessible. Relink its source or replace the tile."
        } catch (error: Exception) {
            preview = null
            missingTileId = null
            toolsVisible = true
            notice = "Cannot render collage: " + (error.message ?: "missing source photo")
        } finally {
            if (renderGeneration == generation) rendering = false
        }
    }

    if (editingTile == null) {
        Box(Modifier.fillMaxSize().background(Color(0xFF080B10)), contentAlignment = Alignment.Center) {
            val shown = preview
            if (document.photos.isEmpty()) {
                Column(horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(15.dp),
                    modifier = Modifier.padding(horizontal = 28.dp)) {
                    Text("Collage", color = EditorWhite, fontSize = 27.sp, fontWeight = FontWeight.SemiBold)
                    Text("Combine 1–20 photos and edit each one.", color = EditorMuted, fontSize = 13.sp)
                    Text("Use Options to add photos or open a saved project.", color = EditorMuted, fontSize = 13.sp)
                }
            } else if (shown != null) {
                val bitmap = shown.bitmap
                Image(bitmap = bitmap.asImageBitmap(), contentDescription = "Photo collage preview",
                    modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                Canvas(Modifier.fillMaxSize()
                    .semantics {
                        contentDescription = "Collage canvas. Tap to hide or show tools."
                        stateDescription = if (toolsVisible) "Editing controls shown" else "Editing controls hidden"
                        onClick(label = if (toolsVisible) "Hide editing controls" else "Show editing controls") {
                            toolsVisible = !toolsVisible
                            true
                        }
                    }
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            val frame = presentedPreview ?: return@awaitEachGesture
                            if (currentEvent.changes.size != 1 || preview !== frame) return@awaitEachGesture

                            val startSize = size
                            val startDocument = latestDocument
                            val startOwner = documentId
                            val startRevision = contentRevision
                            val hit = if (frame.matches(startOwner, startDocument)) {
                                val frameBitmap = frame.bitmap
                                val factor = min(startSize.width.toFloat() / frameBitmap.width,
                                    startSize.height.toFloat() / frameBitmap.height)
                                val width = frameBitmap.width * factor
                                val height = frameBitmap.height * factor
                                val left = (startSize.width - width) / 2f
                                val top = (startSize.height - height) / 2f
                                CollageMath.select((down.position.x - left) / width,
                                    (down.position.y - top) / height, frame.document.photos.size, frame.document.layout)
                            } else -1
                            down.consume()

                            do {
                                val pointer = awaitPointerEvent().changes.singleOrNull()
                                    ?: return@awaitEachGesture
                                if (pointer.id != down.id || pointer.isConsumed ||
                                    size != startSize || documentId != startOwner || contentRevision != startRevision ||
                                    latestDocument != startDocument || presentedPreview !== frame || preview !== frame ||
                                    pointer.position.x !in 0f..startSize.width.toFloat() ||
                                    pointer.position.y !in 0f..startSize.height.toFloat() ||
                                    (pointer.position - down.position).getDistance() > viewConfiguration.touchSlop
                                ) return@awaitEachGesture
                                pointer.consume()
                            } while (pointer.pressed)

                            if (hit >= 0) selectPhoto(hit)
                            toolsVisible = !toolsVisible
                        }
                    }) {
                    if (shown.matches(documentId, document) && selected in shown.document.photos.indices) {
                        val factor = min(size.width / bitmap.width, size.height / bitmap.height)
                        val width = bitmap.width * factor
                        val height = bitmap.height * factor
                        val left = (size.width - width) / 2f
                        val top = (size.height - height) / 2f
                        val cell = CollageMath.innerFrames(shown.document.photos.size, shown.document.layout)[selected]
                        drawRect(EditorMint, Offset(left + cell.left * width, top + cell.top * height),
                            Size(cell.width * width, cell.height * height), style = Stroke(3f))
                    }
                }
            }
            val chrome = toolsVisible || document.photos.isEmpty()
            if (chrome) {
                val canSave = CollageMath.validCount(document.photos.size)
                val linkedSaveUnavailable = when {
                    !canSave -> "Add at least one photo before saving."
                    document.hasCustomStickers() -> LINKED_COLLAGE_CUSTOM_STICKER_REASON
                    else -> null
                }
                val commands = listOf(
                    WorkspaceCommand(WorkspaceCommandId.OPEN_MEDIA, "Add photos…",
                        !busy() && document.photos.size < CollageMath.MAX_PHOTOS,
                        if (document.photos.size >= CollageMath.MAX_PHOTOS) "Maximum of twenty photos reached." else null,
                        ::openMulti),
                    WorkspaceCommand(WorkspaceCommandId.OPEN_PROJECT, "Open project…", !busy(),
                        onInvoke = ::requestProjects),
                    WorkspaceCommand(WorkspaceCommandId.RECOVER_COLLAGE, "Recover collage…", !busy(),
                        onInvoke = ::requestRootRecovery),
                    WorkspaceCommand(WorkspaceCommandId.RECOVER_COLLAGE_TILE, "Recover last tile edit…", !busy(),
                        onInvoke = ::requestTileRecovery),
                    WorkspaceCommand(WorkspaceCommandId.RESUME_COLLAGE_CHILD, "Resume tile editing…", !busy(),
                        onInvoke = ::requestChildRecovery),
                    WorkspaceCommand(WorkspaceCommandId.SAVE, "Save project",
                        !busy() && canSave && (savedProject == null || dirty()),
                        if (!canSave) "Add at least one photo before saving." else if (savedProject != null && !dirty())
                            "Already saved." else null) { beginSave() },
                    WorkspaceCommand(WorkspaceCommandId.SAVE_AS, "Save project as…", !busy() && canSave,
                        if (!canSave) "Add at least one photo before saving." else null) { beginSave(asCopy = true) },
                    WorkspaceCommand(WorkspaceCommandId.EXPORT, "Export image…",
                        !busy() && (canSave || pendingExport != null),
                        if (!canSave && pendingExport == null) "Add at least one photo before exporting." else null) {
                        if (!cancelLayout()) {
                            if (pendingExport != null) showExportRecovery = true else showExport = true
                        }
                    },
                    WorkspaceCommand(WorkspaceCommandId.EXPORT_ALTERNATE, "Save linked collage file…",
                        !busy() && linkedSaveUnavailable == null, linkedSaveUnavailable) {
                        startLinkedTransfer(LinkedCollageAction.Save(latestDocument))
                    },
                    WorkspaceCommand(WorkspaceCommandId.EXPORT_EMBEDDED_COLLAGE, "Save collage with originals…",
                        !busy() && canSave, if (!canSave) "Add at least one photo before saving." else null) {
                        startLinkedTransfer(EmbeddedCollageAction.Save(latestDocument))
                    },
                    WorkspaceCommand(WorkspaceCommandId.RESET, "Reset all edits", !busy() && canSave,
                        if (!canSave) "Add photos to reset edits." else null, ::resetAllEdits),
                    WorkspaceCommand(WorkspaceCommandId.DELETE, "Delete", !busy() && hasCurrentWork(),
                        if (!hasCurrentWork()) "No active collage to delete." else null) { requestDeleteWork() },
                    WorkspaceCommand(WorkspaceCommandId.HELP, "Help", !busy()) { showHelp = true }
                )
                val hasPhotos = document.photos.isNotEmpty()
                val controlsVisible = hasPhotos && toolsExpanded
                val safeDrawing = WindowInsets.safeDrawing
                val horizontalInsets = safeDrawing.only(WindowInsetsSides.Horizontal)
                Column(Modifier.fillMaxSize()) {
                    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()
                        .windowInsetsPadding(safeDrawing.only(WindowInsetsSides.Top))) {
                        // The unweighted Tools row and bottom inset are measured before this area.
                        // Reserve room for the scrollable controls before measuring the header.
                        val reservedControlsHeight = if (controlsVisible) minOf(96.dp, maxHeight / 2f) else 0.dp
                        val headerMaxHeight = maxHeight - reservedControlsHeight
                        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
                            Column(Modifier.fillMaxWidth().windowInsetsPadding(horizontalInsets)
                                .heightIn(max = headerMaxHeight).verticalScroll(rememberScrollState())) {
                                EditorWorkspaceHeader(
                                    workspace = WorkspaceMode.COLLAGE, commands = commands,
                                    canUndo = history.undo.isNotEmpty() && !busy(),
                                    canRedo = history.redo.isNotEmpty() && !busy(),
                                    onUndo = ::undoCollage, onRedo = ::redoCollage,
                                    onChooseWorkspace = ::requestSwitch,
                                    menuExpanded = menuExpanded, onMenuExpandedChange = { menuExpanded = it },
                                    enabled = !busy(), onBack = ::requestBack
                                )
                                if (notice.isNotBlank()) Text(notice, color = EditorMuted, fontSize = 11.sp,
                                    modifier = Modifier.fillMaxWidth().background(EditorSurface).padding(horizontal = 12.dp))
                            }
                            if (controlsVisible) {
                                val displayedEntry = tileEntry()
                                val relinkEntry = displayedEntry?.takeIf(::canRelink)
                                val displayedOwner = documentId
                                val displayedRevision = contentRevision
                                val displayedSelection = tileSelection
                                val controlsScroll = rememberScrollState()
                                LaunchedEffect(section) { controlsScroll.scrollTo(0) }
                                val controlsEnabled = !busy()
                                val displayedLayoutGeneration = layoutAdjustmentGeneration
                                Column(Modifier.weight(1f, fill = false).fillMaxWidth()
                                    .background(EditorSurface).testTag("collage-controls-dock")
                                    .windowInsetsPadding(horizontalInsets).verticalScroll(controlsScroll)) {
                                    CollageControls(
                                        document = document, selected = selected, section = section, control = control,
                                        enabled = controlsEnabled, adjustmentGeneration = displayedLayoutGeneration,
                                        onLayout = { if (layoutAdjustmentGeneration == displayedLayoutGeneration) changeLayout(it) },
                                        onSlideLayout = { if (layoutAdjustmentGeneration == displayedLayoutGeneration) slideLayout(it) },
                                        onLayoutFinished = {
                                            if (layoutAdjustmentGeneration == displayedLayoutGeneration) finishLayout()
                                        },
                                        onControl = { control = it },
                                        onSelect = { selectDisplayedPhoto(it, displayedOwner, displayedRevision) },
                                        onReplace = ::requestReplace,
                                        relinkMissing = relinkEntry?.tile?.id?.let { it == missingTileId } == true,
                                        onRelink = relinkEntry?.let { entry ->
                                            { requestRelink(entry, displayedRevision, displayedSelection) }
                                        },
                                        tileTarget = displayedEntry?.let {
                                            CollageTileSelection(it, displayedRevision, displayedSelection, mediaToken)
                                        },
                                        onEdit = ::requestEditingTile,
                                        onMove = ::moveSelectedTile,
                                        onRemove = ::removeSelectedTile
                                    )
                                    CollageSectionStrip(section, controlsEnabled, onSection = { section = it })
                                }
                            }
                        }
                    }
                    Column(Modifier.fillMaxWidth().background(EditorSurface)
                        .windowInsetsPadding(safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                        .then(if (controlsVisible) Modifier.padding(top = 6.dp)
                            else Modifier.testTag("collage-controls-dock")),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (!hasPhotos) Text("© 2026 Greenezone Software LLC", color = EditorMuted,
                            fontSize = 10.sp, modifier = Modifier.padding(start = 16.dp, top = 7.dp))
                        Box {
                            WorkspaceToolsBar(expanded = controlsVisible,
                                onOpenTools = { toolsMenuOpen = true },
                                onToggleExpanded = { toolsExpanded = !toolsExpanded },
                                target = if (hasPhotos) section.label else "Add photos to edit",
                                enabled = hasPhotos && !busy())
                            DropdownMenu(expanded = toolsMenuOpen,
                                onDismissRequest = { toolsMenuOpen = false }) {
                                CollageSection.entries.forEach { choice ->
                                    DropdownMenuItem(text = { Text(choice.label) }, onClick = {
                                        section = choice
                                        toolsExpanded = true
                                        toolsMenuOpen = false
                                    })
                                }
                            }
                        }
                    }
                }
            } else {
                TextButton(onClick = { toolsVisible = true },
                    modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding()) {
                    Text("Show tools", color = EditorMint)
                }
            }
            if (rendering || busy()) {
                Row(Modifier.align(Alignment.Center).background(Color(0xDB19222B), RoundedCornerShape(14.dp))
                    .padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(21.dp), color = EditorMint, strokeWidth = 2.dp)
                    Text(if (exporting) " Exporting…" else if (writingProject) " Saving project…"
                        else if (preparingSources || loadingProject || recoveringTileEdit) " Opening…" else " Updating…",
                        color = EditorWhite, fontSize = 12.sp)
                }
            }
        }
    }

    deleteWorkRequest?.let { request ->
        WorkspaceDeleteDialog(
            message = if (request.child != null)
                "Delete this collage and its pending photo edits? Your original photos and saved projects stay on your phone."
            else "Delete this collage? Your original photos and saved projects stay on your phone.",
            onConfirm = { confirmDeleteWork(request) },
            onCancel = { if (!deletingWork) deleteWorkRequest = null },
            busy = deletingWork,
            error = deleteWorkError
        )
    }

    val departure = pendingDeparture
    if (showDeparture && departure != null && saveAttempt == null) {
        WorkspaceDepartureDialog(
            title = "Keep your collage edits?",
            message = if (savedProject != null)
                "Save changes to “${savedProject!!.name}”, discard only the unsaved changes, or cancel."
                else "Save an editable collage, discard the unsaved changes, or cancel.",
            saveEnabled = !committingDeparture && !recoveringTileEdit &&
                CollageMath.validCount(departure.candidate.photos.size),
            saveDisabledReason = if (!CollageMath.validCount(departure.candidate.photos.size))
                "Add at least one photo before saving this collage." else null,
            onSave = { beginSave(departure = departure) },
            onDiscard = {
                val saved = baseline()
                val savedHistory = baselineHistory()
                scope.launch { completeDeparture(departure, saved, savedHistory, discard = true) }
            },
            onCancel = ::clearDeparture
        )
    }

    if (publishingTileEdit) {
        AlertDialog(onDismissRequest = {}, title = { Text("Applying tile edit…") },
            text = { Text("Keeping the editable collage available if the app closes.") },
            confirmButton = {})
    }

    val attempt = saveAttempt
    val collision = saveCollision
    val changedName = changedSaveName
    if (writingProject && attempt != null) {
        AlertDialog(onDismissRequest = {}, title = { Text("Saving collage…") },
            text = { Text("Publishing the editable project. Your current work stays open until saving finishes.") },
            confirmButton = {})
    } else if (attempt != null && collision != null) {
        AlertDialog(onDismissRequest = ::cancelSave,
            title = { Text("Replace saved collage?") },
            text = { Text("Replace “${collision.name}” with this collage? Other saved projects and source photos stay unchanged.") },
            confirmButton = { TextButton(onClick = { performSave(ProjectSaveIntent.Replace(collision)) }) { Text("Replace") } },
            dismissButton = { Row {
                TextButton(onClick = ::cancelSave) { Text("Cancel") }
                TextButton(onClick = {
                    saveCollision = null; saveIntent = null; saveError = null
                }) { Text("Choose another name") }
            } })
    } else if (attempt != null && saveConfirmation) {
        AlertDialog(onDismissRequest = ::cancelSave,
            title = { Text("Save collage changes?") },
            text = { Text("Update the editable project “${attempt.target?.name.orEmpty()}” with the current collage.") },
            confirmButton = { TextButton(onClick = { saveIntent?.let(::performSave) }) { Text("Save") } },
            dismissButton = { TextButton(onClick = ::cancelSave) { Text("Cancel") } })
    } else if (attempt != null && changedName != null) {
        AlertDialog(
            onDismissRequest = ::cancelSave,
            title = { Text("Collage not saved") },
            text = {
                Text("That saved collage changed or is no longer available. Your current edits are still open. " +
                    "Save under a new name to keep them separately.")
            },
            confirmButton = {
                TextButton(onClick = {
                    if (!writingProject && saveAttempt === attempt && attempt.ownerId == documentId &&
                        changedSaveName == changedName) {
                        saveAttempt = attempt.copy(asCopy = true, newNameAfterConflict = changedName)
                        naming = ""
                        changedSaveName = null
                    }
                }) { Text("Save as") }
            },
            dismissButton = { TextButton(onClick = ::cancelSave) { Text("Cancel") } },
        )
    } else if (attempt != null && saveIntent != null && saveError != null) {
        val retryIntent = saveIntent?.takeIf { saveFailure == ProjectSaveFailure.STORAGE_FAILURE }
        AlertDialog(onDismissRequest = ::cancelSave, title = { Text("Collage not saved") },
            text = { Text(saveError.orEmpty()) },
            confirmButton = {
                if (retryIntent == null) {
                    TextButton(onClick = ::cancelSave) { Text("Back to collage") }
                } else {
                    TextButton(onClick = {
                        if (saveAttempt === attempt && saveIntent == retryIntent &&
                            saveFailure == ProjectSaveFailure.STORAGE_FAILURE) {
                            performSave(retryIntent)
                        }
                    }) { Text("Retry") }
                }
            },
            dismissButton = {
                if (retryIntent != null) TextButton(onClick = ::cancelSave) { Text("Cancel") }
            })
    } else if (attempt != null) {
        SaveNameDialog(
            title = if (attempt.asCopy) "Save collage as" else "Save editable collage",
            description = "All tile edits and photo references stay on this device. Keep the original photos available.",
            name = naming, onName = { naming = it; saveError = null; saveIntent = null },
            error = saveError, onSave = { performSave(ProjectSaveIntent.Create(naming)) },
            onDismiss = ::cancelSave
        )
    }

    if (savedList) {
        AlertDialog(onDismissRequest = { if (!loadingProject) savedList = false },
            title = { Text("Saved collages", color = EditorWhite) },
            text = {
                Column(Modifier.heightIn(max = 350.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    projectOpenError?.let { Text(it, color = EditorWhite) }
                    if (savedNames.isEmpty()) Text("No collages saved yet.", color = EditorMuted)
                    savedNames.forEach { name ->
                        DockChip(name, savedChoice == name, !loadingProject) { savedChoice = name }
                    }
                    Text("Portable files restore the layout and applied edits. Undo starts with new edits.",
                        color = EditorMuted)
                    TextButton(enabled = !loadingProject, onClick = { startLinkedTransfer(LinkedCollageAction.Open) }) {
                        Text("Open linked collage file…")
                    }
                    TextButton(enabled = !loadingProject, onClick = { startLinkedTransfer(EmbeddedCollageAction.Open) }) {
                        Text("Open collage with originals…")
                    }
                }
            },
            confirmButton = { TextButton(enabled = savedChoice != null && !loadingProject,
                onClick = { savedChoice?.let(::requestOpen) }) { Text("Open", color = EditorMint) } },
            dismissButton = { Row {
                TextButton(enabled = savedChoice != null && !loadingProject,
                    onClick = { savedChoice?.let(::requestDelete) }) { Text("Delete saved project", color = EditorMuted) }
                TextButton(enabled = !loadingProject, onClick = { savedList = false }) { Text("Cancel", color = EditorMuted) }
            } })
    }

    val pendingPackage = (pendingDeparture?.destination as? CollageDestination.Linked)?.embedded
    DisposableEffect(pendingPackage) {
        onDispose { pendingPackage?.close() }
    }

    linkedTransfer?.let { transfer ->
        key(transfer) {
            fun owns(): Boolean = linkedTransfer === transfer && documentId == transfer.token.ownerId &&
                contentRevision == transfer.token.contentRevision
            val finish = { message: String? ->
                if (linkedTransfer === transfer) {
                    linkedTransfer = null
                    if (message != null) notice = message
                }
            }
            when (val action = transfer.action) {
                is LinkedCollageAction -> LinkedCollageFileFlow(context, action, ::owns,
                    onOpened = { linked ->
                        if (owns()) {
                            linkedTransfer = null
                            requestDeparture(CollageDestination.Linked(linked))
                        }
                    }, onFinished = finish)
                is EmbeddedCollageAction -> EmbeddedCollageFileFlow(context, action, ::owns,
                    onOpened = { staged ->
                        if (!owns()) false
                        else {
                            linkedTransfer = null
                            requestDeparture(CollageDestination.Linked(null, staged))
                            (pendingDeparture?.destination as? CollageDestination.Linked)?.embedded === staged
                        }
                    }, onFinished = finish)
            }
        }
    }

    deleteChoice?.let { target ->
        fun returnToProjects() { deleteChoice = null; savedList = true }
        AlertDialog(onDismissRequest = { if (!writingProject) returnToProjects() },
            title = { Text("Delete saved collage?") },
            text = { Text("Delete “${target.name}” from saved collages. Your open collage and original photos stay on your phone.") },
            confirmButton = { TextButton(enabled = !writingProject, onClick = {
                if (!writingProject) {
                    writingProject = true
                    scope.launch {
                        try {
                            val removed = withContext(Dispatchers.IO) { CollageStore.deleteNamed(context, target) }
                            if (removed) {
                                if (savedProject?.id == target.id) {
                                    savedProject = null
                                    savedDocument = CollageDocument()
                                    savedOriginalDocument = null
                                    savedHistory = CollageHistory()
                                }
                                savedNames = withContext(Dispatchers.IO) { CollageStore.names(context) }
                                savedChoice = null
                                notice = "Saved collage deleted."
                            } else projectOpenError = "The saved collage changed or could not be deleted."
                            returnToProjects()
                        } catch (canceled: CancellationException) { throw canceled }
                        catch (_: Exception) {
                            projectOpenError = "The saved collage could not be deleted."
                            returnToProjects()
                        } finally { writingProject = false }
                    }
                }
            }) { Text("Delete collage") } },
            dismissButton = { TextButton(enabled = !writingProject, onClick = ::returnToProjects) { Text("Cancel") } })
    }

    replaceConfirmation?.let { choice ->
        fun dismissConfirmation(): Boolean {
            if (replaceConfirmation !== choice) return false
            replaceConfirmation = null
            return true
        }
        AlertDialog(onDismissRequest = { dismissConfirmation() },
            title = { Text("Replace selected photo?") },
            text = { Text("Choose a new source for this tile. Its current photo edits will reset; Undo can restore the complete old tile.") },
            confirmButton = { TextButton(onClick = {
                if (dismissConfirmation()) launchTileSource(choice)
            }) { Text("Choose photo") } },
            dismissButton = { TextButton(onClick = { dismissConfirmation() }) { Text("Cancel") } })
    }
    preparedRelink?.let { prepared ->
        val checking = validatingRelink === prepared
        AlertDialog(onDismissRequest = { dismissRelink(prepared) },
            title = { Text("Confirm tile source") },
            text = { Text(when {
                checking -> "Checking the selected source…"
                prepared.matchesPreviousSource ->
                    "The file matches the tile's source bytes exactly. The selected tile keeps its edits."
                else -> "We could not compare the previous source bytes. Confirm the same photo and framing to keep the tile edits."
            }) },
            confirmButton = { TextButton(enabled = !busy(), onClick = {
                if (!busy() && preparedRelink === prepared && ownsRelinkSelection(prepared.choice)) {
                    validatingRelink = prepared
                }
            }) { Text("Use this source") } },
            dismissButton = { TextButton(onClick = { dismissRelink(prepared) }) { Text("Cancel") } })
    }
    if (rootChoices.isNotEmpty()) {
        AlertDialog(onDismissRequest = { rootChoices = emptyList() },
            title = { Text("Recover a collage") },
            text = { Column {
                rootChoices.forEach { choice ->
                    val label = if (choice.slot == CollageRootRecoveryStore.Slot.PRIMARY) "Recent collage"
                        else "Collage from resumed tile"
                    TextButton(onClick = { chooseRoot(choice) }) {
                        Text(choice.snapshot.draft?.session?.savedProject?.name?.let { "$label · $it" } ?: label)
                    }
                }
            } },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { rootChoices = emptyList() }) { Text("Cancel") } })
    }
    childChoice?.let { choice ->
        val target = choice.target.entry
        val selectedIndex = if (target.parentId == documentId) {
            latestDocument.photos.indexOfFirst { it.id == target.tile.id }
        } else -1
        val selectedTile = if (selectedIndex >= 0) "Photo ${selectedIndex + 1}" else "Tile in the current collage"

        val saved = checkNotNull(choice.saved.draft)
        val savedParent = saved.parent.takeIf { it.session.documentId == saved.anchor.parentId }
        val savedIndex = savedParent?.document?.photos?.indexOfFirst { it.id == saved.anchor.tileId } ?: -1
        val savedTile = if (savedIndex >= 0) "Photo ${savedIndex + 1}" else "Tile"
        val savedOwner = when {
            saved.anchor.parentId != target.parentId ->
                savedParent?.session?.savedProject?.name?.let { " in “$it”" } ?: " in another collage"
            savedIndex < 0 -> " in the saved collage"
            latestDocument.photos.getOrNull(savedIndex)?.id != saved.anchor.tileId -> " in the saved photo order"
            else -> ""
        }

        fun dismissChoice() {
            if (!busy() && childChoice === choice) childChoice = null
        }
        AlertDialog(onDismissRequest = ::dismissChoice,
            title = { Text("An unfinished tile is saved") },
            text = {
                Column(Modifier.heightIn(max = 350.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Selected for editing: $selectedTile")
                    Text("Saved draft: $savedTile$savedOwner")
                    Text("Discard draft removes only the unapplied draft for $savedTile$savedOwner " +
                        "and opens the selected tile. Separately saved photo projects stay intact.")
                }
            },
            confirmButton = {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(enabled = !busy(), onClick = ::dismissChoice) { Text("Cancel") }
                    TextButton(enabled = !busy(), onClick = { discardPriorChild(choice) }) { Text("Discard draft") }
                    TextButton(enabled = !busy(), onClick = {
                        if (!busy() && childChoice === choice && ownsTileSelection(choice.target)) {
                            childChoice = null
                            requestResumeChild(choice.saved)
                        }
                    }) { Text("Resume saved draft") }
                }
            })
    }
    conflictNotice?.let { message ->
        AlertDialog(onDismissRequest = { conflictNotice = null }, title = { Text("Work preserved") },
            text = { Text(message) }, confirmButton = {
                TextButton(onClick = { conflictNotice = null }) { Text("Keep editing") }
            })
    }
    if (showHelp) {
        AlertDialog(onDismissRequest = { showHelp = false }, title = { Text("Collage help") },
            text = { Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Use Options to add photos, open, save or export a collage. Save keeps an editable project; Export creates a finished image. Keep source photos available.")
                Text("A free tap selects the photo under it and hides or shows the controls. Tapping a margin only toggles the controls. Editing guides remain visible.")
                Text("Choose a photo in Photos, then Edit selected. Done applies only that tile; Cancel keeps the parent's tile unchanged. A separately saved photo project does not apply the tile.")
                Text("Recover collage opens the last completed collage with its edit history when the original photos are still available.")
                Text("Recover last tile edit opens the last completed tile change and its collage if the original photos can be verified.")
                Text("Resume tile editing opens an unfinished tile draft. Choose Done to apply it to the collage.")
                Text("Relink points a tile to the same photo at another location and keeps its edits. You can also relink a missing original. Replace chooses a new photo and resets the tile's edits.")
            } }, confirmButton = { TextButton(onClick = { showHelp = false }) { Text("Close") } })
    }

    val recovery = pendingExport
    if (editingTile == null && showExportRecovery && recovery != null && !exporting) {
        val canRecover = remember(recovery.id) { CollageExport.decode(recovery) != null }
        val guidance = "Retry export keeps the saved settings. To change size or quality, " +
            "choose Discard request and start a new export."
        RecoverableExportDialog(
            request = recovery,
            onRetry = {
                try {
                    val retry = exportJournal.retry(recovery)
                    pendingExport = retry
                    showExportRecovery = false
                    exportLaunchId = retry.id
                } catch (error: Exception) {
                    notice = error.message ?: "Could not retry collage export"
                }
            },
            onDiscard = {
                try {
                    check(exportJournal.discard(recovery)) { "The collage export request changed." }
                    exportStages.delete(recovery)
                    pendingExport = null
                    showExportRecovery = false
                } catch (error: Exception) {
                    notice = error.message ?: "Could not clear the collage export request"
                }
            },
            onDismiss = { showExportRecovery = false },
            unavailable = if (canRecover) null
                else "The saved collage export recipe could not be read. Choose Discard request, then start a new export.",
            failure = if (canRecover) {
                exportRecoveryError?.let { "$it\n\n$guidance" } ?: guidance
            } else exportRecoveryError
        )
    }
    if (editingTile == null && showExport) {
        ExportDialog(
            settings = exportSettings,
            onSettings = { exportSettings = it },
            onSave = ::askToSave,
            onDismiss = { showExport = false }
        )
    }
}

@Composable
private fun CollageDockChip(title: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    DockChip(title, selected, enabled, bindAccessibilityAction = false,
        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp), onClick = onClick)
}

@Composable
private fun CollageTileActionChip(
    label: String,
    target: CollageTileSelection?,
    enabled: Boolean,
    onAction: (MountedCollageTileAction) -> Unit
) {
    val action = remember(target) { target?.let(::MountedCollageTileAction) }
    DisposableEffect(action) { onDispose { action?.mounted = false } }
    key(action) {
        CollageDockChip(label, false, enabled && action != null) {
            action?.let(onAction)
        }
    }
}

@Composable
private fun CollageControls(
    document: CollageDocument,
    selected: Int,
    section: CollageSection,
    control: FrameControl,
    enabled: Boolean,
    adjustmentGeneration: Int,
    onLayout: (CollageLayout) -> Unit,
    onSlideLayout: (CollageLayout) -> Unit,
    onLayoutFinished: () -> Unit,
    onControl: (FrameControl) -> Unit,
    onSelect: (String) -> Unit,
    onReplace: (MountedCollageTileAction) -> Unit,
    relinkMissing: Boolean,
    onRelink: (() -> Unit)?,
    tileTarget: CollageTileSelection?,
    onEdit: (MountedCollageTileAction) -> Unit,
    onMove: (MountedCollageTileAction, Int) -> Unit,
    onRemove: (MountedCollageTileAction) -> Unit
) {
    val layout = document.layout
    when (section) {
        CollageSection.TEMPLATES -> {
            LazyRow(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("collage-layouts"),
                contentPadding = PaddingValues(horizontal = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(CollageTemplate.entries) { kind ->
                    CollageDockChip(kind.label, kind == layout.template, enabled) {
                        onLayout(layout.copy(template = kind))
                    }
                }
            }
            Text("Tap once to select a photo and hide or show tools.",
                color = EditorMuted, fontSize = 11.sp,
                modifier = Modifier.padding(horizontal = 13.dp, vertical = 5.dp))
        }
        CollageSection.ASPECT -> {
            LazyRow(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("collage-aspects"),
                contentPadding = PaddingValues(horizontal = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(CollageAspect.entries) { aspect ->
                    CollageDockChip(aspect.label, aspect == layout.aspect, enabled) {
                        onLayout(layout.copy(aspect = aspect))
                    }
                }
            }
            Text("Choose your collage's final canvas shape.",
                color = EditorMuted, fontSize = 11.sp,
                modifier = Modifier.padding(horizontal = 13.dp, vertical = 5.dp))
        }
        CollageSection.FRAME -> {
            LazyRow(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("collage-frame-controls"),
                contentPadding = PaddingValues(horizontal = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(FrameControl.entries) { item ->
                    CollageDockChip(item.title, control == item, enabled) { onControl(item) }
                }
            }
            val value = when (control) {
                FrameControl.GAP -> layout.gap
                FrameControl.MARGIN -> layout.margin
                FrameControl.ROUND -> layout.cornerRadius
                FrameControl.BORDER -> layout.border
            }
            fun update(v: Float) = when (control) {
                FrameControl.GAP -> layout.copy(gap = v)
                FrameControl.MARGIN -> layout.copy(margin = v)
                FrameControl.ROUND -> layout.copy(cornerRadius = v)
                FrameControl.BORDER -> layout.copy(border = v)
            }
            key(adjustmentGeneration) {
                SingleAdjustment(
                    title = control.title,
                    value = value,
                    low = control.low,
                    high = control.high,
                    enabled = enabled,
                    onReset = { onLayout(update(0f)) },
                    onChange = { onSlideLayout(update(it)) },
                    onFinished = onLayoutFinished
                )
            }
        }
        CollageSection.BACKGROUND -> {
            LazyRow(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("collage-backgrounds"),
                contentPadding = PaddingValues(horizontal = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(CollageBackground.entries) { bg ->
                    CollageDockChip(bg.label, bg == layout.background, enabled) {
                        onLayout(layout.copy(background = bg))
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CollageCellMode.entries.forEach { mode ->
                    CollageDockChip(mode.label, mode == layout.cellMode, enabled) {
                        onLayout(layout.copy(cellMode = mode))
                    }
                }
            }
        }
        CollageSection.TILES -> {
            LazyRow(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("collage-photos"),
                contentPadding = PaddingValues(horizontal = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(document.photos, key = { _, photo -> photo.id }) { index, photo ->
                    CollageDockChip("Photo " + (index + 1), selected == index, enabled) {
                        onSelect(photo.id)
                    }
                }
            }
            LazyRow(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("collage-tile-actions"),
                contentPadding = PaddingValues(horizontal = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item { CollageTileActionChip("Edit selected", tileTarget, enabled, onEdit) }
                if (onRelink != null && relinkMissing) {
                    item {
                        key(document.photos.getOrNull(selected)) {
                            CollageDockChip("Relink source", false, enabled, onRelink)
                        }
                    }
                }
                item {
                    CollageTileActionChip("Replace", tileTarget,
                        enabled && tileTarget != null && tileTarget.addPhotosToken == null, onReplace)
                }
                item {
                    CollageTileActionChip("Move left", tileTarget, enabled && selected > 0) { onMove(it, -1) }
                }
                item {
                    CollageTileActionChip("Move right", tileTarget, enabled && selected < document.photos.lastIndex) {
                        onMove(it, 1)
                    }
                }
                item {
                    CollageTileActionChip("Remove photo", tileTarget,
                        enabled && tileTarget != null && tileTarget.addPhotosToken == null, onRemove)
                }
                if (onRelink != null && !relinkMissing) {
                    item {
                        key(document.photos.getOrNull(selected)) {
                            CollageDockChip("Relink source", false, enabled, onRelink)
                        }
                    }
                }
            }
        }
        CollageSection.QUALITY -> {
            LazyRow(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("collage-quality-presets"),
                contentPadding = PaddingValues(horizontal = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(CollageQuality.entries) { q ->
                    CollageDockChip(q.label, q == layout.quality, enabled) {
                        onLayout(layout.copy(quality = q))
                    }
                }
            }
            Text("Large exports automatically respect phone memory limits.",
                color = EditorMuted, fontSize = 11.sp,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
        }
    }
}

@Composable
private fun CollageSectionStrip(section: CollageSection, enabled: Boolean, onSection: (CollageSection) -> Unit) {
    LazyRow(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("collage-sections"),
        contentPadding = PaddingValues(horizontal = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        items(CollageSection.entries) { item ->
            CollageDockChip(item.label, item == section, enabled) { onSection(item) }
        }
    }
}
