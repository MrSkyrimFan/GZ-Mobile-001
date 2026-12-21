package com.greenezone.gzphotoeditor.ui

import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal enum class VideoGifTab(val title: String) {
    TIMELINE("Timeline"), PLAYBACK("Playback"), ADJUST("Adjust"), LOOKS("Looks"),
    CAPTION("Caption"), CANVAS("Canvas"), OUTPUT("Output colors")
}

private fun timeLabel(ms: Long): String = String.format(Locale.US, "%d:%02d.%02d",
    ms / 60_000, (ms / 1000) % 60, (ms % 1000) / 10)

@Composable
fun VideoGifScreen(
    document: GifDocument,
    onDocument: (GifDocument) -> Unit,
    onBack: () -> Unit,
    onSwitch: (WorkspaceMode) -> Unit,
    onOpenLegacyPhotoProject: (GifDocument) -> Unit
) {
    var session by remember { mutableStateOf(GifWorkspaceSession()) }
    VideoGifScreenContent(
        document = document,
        onDocument = onDocument,
        onBack = onBack,
        onSwitch = onSwitch,
        onOpenLegacyPhotoProject = onOpenLegacyPhotoProject,
        session = session,
        onSession = { session = it }
    )
}

private data class GifVideoCaptionView(val owner: WorkspaceOperationToken, val frame: Int, val tick: Long)

// A frame occurrence is stable within its exact owner and document revision, including repeated source times.
private data class GifVideoPausedView(val owner: WorkspaceOperationToken, val frame: Int, val captionTick: Long?)

// Check-only observation. The live state can only be read on the owning UI thread.
internal val LocalVideoGifOptionsProbe = staticCompositionLocalOf<((VideoGifOptionsProbe) -> Unit)?> { null }

internal data class VideoGifOptionsState(
    val hostView: View,
    val owner: WorkspaceOperationToken,
    val document: GifDocument,
    val request: PendingExport
)

internal class VideoGifOptionsProbe(private var sample: (() -> VideoGifOptionsState?)?) {
    fun read(): VideoGifOptionsState? {
        check(Looper.myLooper() == Looper.getMainLooper())
        return sample?.invoke()
    }

    fun invalidate() {
        check(Looper.myLooper() == Looper.getMainLooper())
        sample = null
    }
}

@Composable
internal fun VideoGifScreenContent(
    document: GifDocument,
    onDocument: (GifDocument) -> Unit,
    onBack: () -> Unit,
    onSwitch: (WorkspaceMode) -> Unit,
    onOpenLegacyPhotoProject: (GifDocument) -> Unit,
    session: GifWorkspaceSession,
    onSession: (GifWorkspaceSession) -> Unit,
    rootRecovery: GifRootRecoveryController? = null,
    onRecoverRoot: ((GifRootRecoveryStore.Snapshot) -> Unit)? = null
) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val scope = rememberCoroutineScope()
    DisposableEffect(rootRecovery) {
        onDispose { rootRecovery?.cancelPendingRelink() }
    }
    val clip = document.video
    val initialDiagnosticOperation = remember {
        GifPreviewDiagnostics.nextOperationId()
    }
    var diagnosticOperation by remember {
        mutableLongStateOf(initialDiagnosticOperation)
    }
    LaunchedEffect(initialDiagnosticOperation) {
        GifPreviewDiagnostics.record(initialDiagnosticOperation,
            stage = GifDiagnosticStage.G0_SOURCE_PICKED,
            kind = GifDiagnosticKind.OPERATION_STARTED)
    }
    // Preview and export share decoder ownership. Export first unmounts preview.
    val videoReaderOwner = LocalGifPreviewPreparation.current.videoReaderOwner
    val videoReaders = LocalGifVideoReaders.current
    val editedCodecFailed = remember(diagnosticOperation, clip?.uri) { AtomicBoolean() }
    val latestDiagnosticOperation by rememberUpdatedState(diagnosticOperation)
    DisposableEffect(Unit) {
        onDispose {
            GifPreviewDiagnostics.record(latestDiagnosticOperation,
                stage = GifDiagnosticStage.G7_LIFECYCLE,
                kind = GifDiagnosticKind.SCREEN_CLOSED)
        }
    }
    var tab by remember { mutableStateOf(session.videoTab) }
    var playing by remember { mutableStateOf(false) }
    var seek by remember { mutableIntStateOf(session.videoSeek) }
    var position by remember { mutableIntStateOf(session.videoPosition) }
    var busy by remember { mutableStateOf(false) }
    val sourceOpen = remember(scope) { GifSourceCheck(scope) }
    var sourceCheck by remember { mutableStateOf<Job?>(null) }
    var verifiedPreview by remember(clip?.uri, clip?.fingerprint) {
        mutableStateOf<GifVerifiedVideo.Snapshot?>(null)
    }
    var verificationVisible by remember(clip?.uri, clip?.fingerprint) { mutableStateOf(false) }
    var previewVerificationRetry by remember { mutableIntStateOf(0) }
    var notice by remember { mutableStateOf("") }
    var lastExport by remember { mutableStateOf<Uri?>(null) }
    var outputPreview by remember { mutableStateOf<Uri?>(null) }
    val custody = remember { GifDocumentCustody(document, session) }
    val gifExport = rememberGifExport(video = true, nativeOwnerId = custody.identity.ownerId,
        videoReaderOwner = videoReaderOwner,
        onNotice = { notice = it }, onSaved = { uri, _ ->
            lastExport = uri
            notice = "GIF saved"
        }, initiallyShowRecovery = session.offerExportRecoveryOnEntry)
    // Observe the request from the mounted effect without rebuilding it with the editor.
    LaunchedEffect(gifExport) {
        snapshotFlow { gifExport.uiAcknowledgement }.collectLatest { sequence ->
            if (sequence == 0L) return@collectLatest
            gifExport.noteStartAcknowledgementEffect(sequence)
            gifExport.awaitAcknowledgementFrame(sequence)
            if (sequence != gifExport.uiAcknowledgement) return@collectLatest
            gifExport.noteStartAcknowledgementFrame(sequence)
            gifExport.acknowledgeVisibleState()
        }
    }
    LaunchedEffect(gifExport.visibleCompletion) {
        if (gifExport.visibleCompletion > 0) {
            withFrameNanos { }
            gifExport.acknowledgeCompletion()
        }
    }
    val exporting = gifExport.active
    val committingExport = gifExport.committing
    val sourceFingerprint = clip?.fingerprint
    LaunchedEffect(clip?.uri, sourceFingerprint, exporting, previewVerificationRetry) {
        val source = clip ?: return@LaunchedEffect
        val fingerprint = sourceFingerprint ?: return@LaunchedEffect
        if (exporting) return@LaunchedEffect
        verificationVisible = true
        var owned: GifVerifiedVideo.Snapshot? = null
        try {
            val prepared = withContext(Dispatchers.IO) {
                val loading = coroutineContext
                GifVerifiedVideo.snapshot(context, Uri.parse(source.uri), source.isGif, fingerprint) {
                    loading.ensureActive()
                }.also { owned = it }
            }
            verifiedPreview = prepared
            verificationVisible = false
            awaitCancellation()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            playing = false
            notice = "The remembered source is unavailable. Relink it from Options."
        } finally {
            if (verifiedPreview === owned) verifiedPreview = null
            verificationVisible = false
            // Export cancels this verifier on the UI path. Retire its private file without
            // blocking the progress frame, and do not let cancellation skip cleanup.
            if (owned != null) withContext(NonCancellable + Dispatchers.IO) { owned?.close() }
        }
    }
    val departure = remember { GifDepartureGate(custody) }
    val deletion = remember(custody, gifExport, rootRecovery) { GifWorkDeletion(custody, gifExport, rootRecovery) }
    var saveCapture by remember { mutableStateOf<GifSaveCapture?>(null) }
    var framingOffer by remember { mutableStateOf<GifFramingOffer?>(null) }
    var mediaPick by remember { mutableStateOf<GifMediaPickRequest?>(null) }
    var recoveryMedia by remember { mutableStateOf<GifRootRecoveryStore.MissingOriginal?>(null) }
    var recoveryReview by remember { mutableStateOf<WorkspaceOperationToken?>(null) }
    var linkedTransfer by remember { mutableStateOf<LinkedGifFileTransfer?>(null) }
    var packageTransfer by remember { mutableStateOf<GifPackageTransfer?>(null) }
    var history by remember { mutableStateOf(session.history) }
    val savedName = custody.savedName
    fun editingAvailable() = !busy && !departure.pending && recoveryReview == null && saveCapture == null && mediaPick == null &&
        framingOffer == null && linkedTransfer == null && packageTransfer == null && deletion.target == null && !deletion.working
    val enabled = editingAvailable() && !exporting
    val deleteUnavailable = when {
        clip == null && history.undo.isEmpty() && history.redo.isEmpty() && savedName == null ->
            "No active GIF work to delete."
        !editingAvailable() -> "Wait for the current operation to finish."
        else -> gifExport.deleteUnavailableReason(custody.identity.ownerId)
    }
    var dragStart by remember { mutableStateOf<GifProjectSnapshot?>(null) }
    var dragLatest by remember { mutableStateOf<GifDocument?>(null) }
    var showMenu by remember { mutableStateOf(false) }
    var showHelp by remember { mutableStateOf(false) }
    var showSaved by remember { mutableStateOf(false) }
    var savedNames by remember { mutableStateOf(emptyList<String>()) }
    var collapsed by remember { mutableStateOf(session.videoCollapsed) }
    var toolsMenuOpen by remember { mutableStateOf(false) }
    var chromeVisible by remember { mutableStateOf(session.videoChromeVisible) }
    val recoveredCaptionView = remember {
        session.videoCaptionTick?.takeIf { tick ->
            session.route == GifWorkspaceRoute.VIDEO && session.identity?.ownerId == custody.identity.ownerId &&
                session.contentRevision == custody.revision && session.videoPosition == session.videoSeek &&
                GifRootRecoveryStore.isInteriorVideoCaptionTick(document, session.videoSeek, tick)
        }?.let { GifVideoCaptionView(custody.token(), session.videoSeek, it) }
    }
    var inspectedCaption by remember { mutableStateOf(recoveredCaptionView) }
    var acknowledgedVideoView by remember {
        val savedFrame = session.videoSeek
        val recovered = document.video?.takeIf {
            it.fingerprint != null && session.route == GifWorkspaceRoute.VIDEO &&
                session.identity?.ownerId == custody.identity.ownerId &&
                session.contentRevision == custody.revision && session.videoPosition == savedFrame &&
                savedFrame in it.schedule.times.indices
        }?.let { GifVideoPausedView(custody.token(), savedFrame, recoveredCaptionView?.tick) }
        mutableStateOf(recovered)
    }
    var playbackCaptionTick by remember(diagnosticOperation, document, custody.identity.ownerId, playing) {
        mutableStateOf<Long?>(null)
    }

    fun currentCaptionTick(): Long? = inspectedCaption?.takeIf {
        custody.matches(it.owner) && custody.current === document && it.frame == seek
    }?.tick

    val inspectedCaptionTick = currentCaptionTick()
    fun pauseAt(frame: Int, captionTick: Long? = null, captionOwner: WorkspaceOperationToken? = null) {
        if (captionOwner != null && !custody.matches(captionOwner)) return
        inspectedCaption = captionTick?.let { GifVideoCaptionView(captionOwner ?: custody.token(), frame, it) }
        playbackCaptionTick = null
        playing = false
        seek = frame
        position = frame
    }
    fun snapshot(
        current: GifDocument = custody.current,
        name: String? = custody.savedName,
        route: GifWorkspaceRoute = if (current.frames.isNotEmpty() && current.video == null)
            GifWorkspaceRoute.PHOTOS else GifWorkspaceRoute.VIDEO
    ) = GifProjectSnapshot(current, name, route, custody.identity)

    fun captureVideoSession(
        route: GifWorkspaceRoute = GifWorkspaceRoute.VIDEO,
        forRecovery: Boolean = false
    ): GifWorkspaceSession {
        // Recovery retains the last settled occurrence while a new seek is being decoded.
        val view = acknowledgedVideoView?.takeIf {
            route == GifWorkspaceRoute.VIDEO && (forRecovery || it.captionTick != null) &&
                custody.matches(it.owner) && custody.current === document
        }
        return custody.retain(session.copy(
            route = route,
            videoTab = tab,
            videoSeek = view?.frame ?: seek,
            videoPosition = view?.frame ?: position,
            videoCaptionTick = view?.captionTick,
            photoCaptionTick = null,
            history = history,
            savedName = custody.savedName,
            videoCollapsed = collapsed,
            videoChromeVisible = chromeVisible,
            offerExportRecoveryOnEntry = true
        ), history)
    }

    fun persistVideoSession(route: GifWorkspaceRoute = GifWorkspaceRoute.VIDEO) =
        onSession(captureVideoSession(route))

    if (rootRecovery != null) {
        val rootCheckpoint = if (enabled && dragStart == null && !playing && custody.revision > 0 &&
            custody.current.video != null && GifMath.valid(custody.current)) {
            GifRootRecoveryStore.Capture(custody.current, captureVideoSession(forRecovery = true), custody.revision)
        } else null
        SideEffect { rootRecovery.offer(rootCheckpoint) }
    }

    fun applySnapshot(next: GifProjectSnapshot, frame: Int) {
        pauseAt(frame)
        dragStart = null
        dragLatest = null
        custody.restore(next)
        if (next.route == GifWorkspaceRoute.PHOTOS) {
            persistVideoSession(next.route)
            onOpenLegacyPhotoProject(custody.current)
        } else onDocument(custody.current)
    }

    fun commit(next: GifDocument, frame: Int = position, nextName: String? = custody.savedName,
               identity: GifDocumentIdentity = custody.identity) {
        val updated = snapshot(next, nextName).copy(identity = identity)
        history = history.checkpoint(snapshot(), updated)
        GifPreviewDiagnostics.record(diagnosticOperation,
            stage = GifDiagnosticStage.G5_EDIT,
            kind = GifDiagnosticKind.DOCUMENT_COMMITTED,
            frameIndex = frame.coerceAtLeast(0),
            frameCount = next.video?.let { GifVideoMath.frameCount(it) })
        applySnapshot(updated, frame)
    }

    fun slide(next: GifDocument, frame: Int = position) {
        if (dragStart == null) dragStart = snapshot()
        dragLatest = next
        custody.record(next)
        pauseAt(frame)
        GifPreviewDiagnostics.record(diagnosticOperation,
            stage = GifDiagnosticStage.G5_EDIT,
            kind = GifDiagnosticKind.DOCUMENT_SLID,
            frameIndex = frame.coerceAtLeast(0),
            frameCount = next.video?.let { GifVideoMath.frameCount(it) })
        onDocument(next)
    }
    fun finishSlide() {
        val start = dragStart
        val end = dragLatest
        if (start != null && end != null) {
            history = history.checkpoint(start, snapshot(end))
            GifPreviewDiagnostics.record(diagnosticOperation,
                stage = GifDiagnosticStage.G5_EDIT,
                kind = GifDiagnosticKind.SLIDE_FINISHED)
        }
        dragStart = null
        dragLatest = null
    }
    fun restore(entry: Pair<GifProjectSnapshot, GifUndoStack<GifProjectSnapshot>>?) {
        if (entry == null) return
        history = entry.second
        applySnapshot(entry.first, 0)
    }
    fun discardWorking(keepRecoveryCopy: Boolean = false, privatePreviewId: String? = null): Boolean {
        val owner = custody.identity.ownerId
        val allowed = if (keepRecoveryCopy || rootRecovery == null) gifExport.suppressNativeRestore(owner, privatePreviewId)
            else rootRecovery.discard(owner) { gifExport.suppressNativeRestore(owner, privatePreviewId) }
        if (!allowed) {
            notice = "Could not update local GIF recovery. Your edits are still open."
            return false
        }
        val baseline = custody.identity.baseline
        custody.discardSourceRelinks()
        history = GifUndoStack()
        applySnapshot(snapshot(baseline), 0)
        return true
    }
    fun beginSave(saveAs: Boolean = false) {
        val previewId = departure.privatePreviewId
        if (exporting && (previewId == null || !gifExport.canLeavePrivatePreview(custody.identity.ownerId, previewId))) return
        if (!GifMath.valid(custody.current) || busy || saveCapture != null) return
        pauseAt(position)
        finishSlide()
        saveCapture = GifSaveCapture(departure.saveToken(), custody.current, custody.identity.project, saveAs)
        departure.beginSave()
    }
    fun compareDisplayFraming() {
        if (!enabled || custody.identity.project == null) return
        finishSlide()
        val captionTick = currentCaptionTick()
        pauseAt(position, captionTick)
        val captured = custody.current
        val token = custody.token()
        val frame = position
        busy = true
        scope.launch {
            var pendingImages: GifFramingImages? = null
            try {
                val prepared = withContext(Dispatchers.IO) {
                    val operation = coroutineContext
                    videoReaderOwner.withLock {
                        val originalVideo = captured.video ?: return@withLock null
                        fun compare(lease: GifVerifiedVideo.Snapshot): GifFramingOffer? {
                            val input = captured.copy(video = originalVideo.copy(uri = lease.uri.toString(), fingerprint = null))
                            val corrected = inspectLegacyGifFraming(context, input) ?: return null
                            val images = previewGifFraming(context, input, corrected, frame, captionTick) {
                                operation.ensureActive()
                            }
                            pendingImages = images
                            return GifFramingOffer(token, captured, corrected.copy(video = corrected.video?.copy(
                                uri = originalVideo.uri, fingerprint = lease.fingerprint)), images)
                        }
                        val fingerprint = originalVideo.fingerprint
                        if (fingerprint == null) {
                            GifVerifiedVideo.snapshot(context, Uri.parse(originalVideo.uri), originalVideo.isGif, null) {
                                operation.ensureActive()
                            }.use(::compare)
                        } else {
                            verifiedPreview?.takeIf { it.fingerprint == fingerprint }?.let(::compare)
                        }
                    }
                }
                if (custody.matches(token)) {
                    if (prepared == null) notice = "This source has no verified display correction for the saved timeline."
                    else {
                        framingOffer = prepared
                        pendingImages = null
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notice = "The original GIF project source could not be checked."
            } catch (_: OutOfMemoryError) {
                notice = "There is not enough memory to compare this framing."
            } finally {
                pendingImages?.close()
                busy = false
            }
        }
    }

    fun requestCommand(action: () -> Unit) {
        if (!enabled) return
        finishSlide()
        pauseAt(position)
        departure.request(action = action)
    }

    fun performRootRecoveryRequest(allowOlderCopy: Boolean = false) {
        finishSlide()
        pauseAt(position)
        departure.request {
            val recovery = rootRecovery ?: return@request
            val apply = onRecoverRoot ?: return@request
            busy = true
            scope.launch {
                try {
                    recovery.recover { saved ->
                        if (saved.draft == null) {
                            notice = if (recovery.unableToKeep) "The current GIF could not be kept for recovery."
                                else "No complete GIF project to recover."
                        } else if (recovery.unableToKeep && !allowOlderCopy) {
                            notice = "The latest recovery save failed. An older copy may be available. Choose Recover GIF project again to review it. Your GIF is still open."
                        } else departure.complete({ discardWorking(keepRecoveryCopy = true) }) { apply(saved) }
                    }
                } catch (canceled: CancellationException) { throw canceled }
                catch (missing: GifRootRecoveryStore.MissingOriginal) {
                    if (custody.current == GifDocument() && history.undo.isEmpty() && history.redo.isEmpty()) {
                        notice = missing.message.orEmpty()
                        recoveryMedia = missing
                        mediaPick = GifMediaPickRequest(departure.saveToken(), missing.picker)
                    } else notice = "The recovery original is unavailable. Your current GIF is still open."
                } catch (_: Exception) {
                    notice = "Could not verify the recovery copy, a named project or an original source. Your GIF is still open."
                } finally {
                    busy = false
                    if (recoveryMedia == null) departure.cancel()
                }
            }
        }
    }

    fun recoverRoot() {
        if (!enabled) return
        finishSlide()
        pauseAt(position)
        if (rootRecovery?.unableToKeep == true) recoveryReview = custody.token()
        else performRootRecoveryRequest()
    }

    fun relinkRecovery(missing: GifRootRecoveryStore.MissingOriginal, uri: Uri?) {
        val recovery = checkNotNull(rootRecovery)
        val apply = checkNotNull(onRecoverRoot)
        if (uri == null) {
            recovery.cancelPendingRelink()
            departure.cancel()
            notice = "Original selection canceled. You can recover this project again."
            return
        }
        busy = true
        sourceCheck = scope.launch {
            try {
                recovery.relinkOriginal(missing, uri) { saved ->
                    departure.complete({ discardWorking(keepRecoveryCopy = true) }) { apply(saved) }
                }
            } catch (canceled: CancellationException) { throw canceled }
            catch (next: GifRootRecoveryStore.MissingOriginal) {
                notice = next.photoFrame?.let { "Locate the original for frame $it to finish recovering this GIF project." }
                    ?: "Locate the next original file to finish recovering this GIF project."
                recoveryMedia = next
                mediaPick = GifMediaPickRequest(custody.token(), next.picker)
            } catch (_: Exception) {
                notice = "Could not verify the original file. The recovery copy is unchanged."
            } finally {
                busy = false
                sourceCheck = null
                if (recoveryMedia == null) departure.cancel()
            }
        }
    }

    fun startLinkedFile(action: LinkedGifVideoAction) {
        if (!enabled) return
        finishSlide()
        pauseAt(position)
        showSaved = false
        linkedTransfer = LinkedGifFileTransfer(custody.token(), action)
    }

    fun startPackageFile(action: GifPackageAction) {
        if (!enabled) return
        finishSlide()
        pauseAt(position)
        showSaved = false
        packageTransfer = GifPackageTransfer(custody.token(), action)
    }

    fun adoptProjectFile(expected: WorkspaceOperationToken, packaged: Boolean,
        load: suspend ((GifDocument) -> Boolean) -> Unit) {
        if (!custody.matches(expected) || busy || exporting) return
        departure.request {
            busy = true
            scope.launch {
                try {
                    load { document ->
                        custody.matches(expected) && departure.complete({ discardWorking() }) {
                            commit(document, 0, nextName = null, identity = GifDocumentIdentity(entryDocument = GifDocument()))
                            lastExport = null
                            collapsed = false
                            chromeVisible = true
                            tab = VideoGifTab.TIMELINE
                            if (document.video != null) persistVideoSession()
                            notice = if (packaged) "GIF package opened" else "Linked GIF project opened"
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (custody.matches(expected)) {
                        notice = if (packaged) "The GIF package or its originals could not be verified. Your current edits are unchanged."
                            else "The original media could not be verified. Your current edits are unchanged."
                    }
                } finally {
                    busy = false
                    departure.cancel()
                }
            }
        }
    }

    fun openSource(uri: Uri) {
        if (busy || exporting) return
        val openingOperation = GifPreviewDiagnostics.nextOperationId()
        diagnosticOperation = openingOperation
        GifPreviewDiagnostics.record(openingOperation,
            stage = GifDiagnosticStage.G0_SOURCE_PICKED,
            kind = GifDiagnosticKind.OPERATION_STARTED)
        GifPreviewDiagnostics.record(openingOperation,
            stage = GifDiagnosticStage.G0_SOURCE_PICKED,
            kind = GifDiagnosticKind.SOURCE_OPEN_STARTED)
        busy = true
        pauseAt(position)
        notice = ""
        sourceOpen.start(onSettled = { canceled ->
            busy = false
            departure.cancel()
            if (canceled) notice = GIF_SOURCE_CHECK_CANCELED
        }) {
            try {
                try {
                    resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: SecurityException) {
                    // Some providers grant access only for this session.
                }
                val fresh = withContext(Dispatchers.IO) {
                    val loading = coroutineContext
                    videoReaderOwner.withLock {
                        openGifVideoInput(context, uri, videoReaders) { loading.ensureActive() }
                    }
                }
                val openedClip = requireNotNull(fresh.video)
                GifPreviewDiagnostics.record(openingOperation,
                    stage = GifDiagnosticStage.G1_SOURCE_OPEN,
                    kind = GifDiagnosticKind.SOURCE_OPEN_SUCCEEDED,
                    frameCount = GifVideoMath.frameCount(openedClip),
                    width = openedClip.width,
                    height = openedClip.height,
                    durationMs = openedClip.durationMs)
                if (!departure.complete({ discardWorking() }) {
                    commit(fresh, 0, nextName = null, identity = custody.fresh(fresh))
                    lastExport = null
                    collapsed = false
                    chromeVisible = true
                    tab = VideoGifTab.TIMELINE
                    persistVideoSession()
                } && notice.isBlank()) notice = "The source was not opened because this operation is no longer current."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                ensureActive()
                GifPreviewDiagnostics.record(openingOperation,
                    stage = GifDiagnosticStage.G1_SOURCE_OPEN,
                    kind = GifDiagnosticKind.SOURCE_OPEN_FAILED,
                    failure = error)
                notice = error.message ?: "Cannot open this source."
            } catch (error: OutOfMemoryError) {
                ensureActive()
                GifPreviewDiagnostics.record(openingOperation,
                    stage = GifDiagnosticStage.G1_SOURCE_OPEN,
                    kind = GifDiagnosticKind.SOURCE_OPEN_FAILED,
                    failure = error)
                notice = "There is not enough memory to open this source."
            }
        }
    }
    fun checkRememberedSource(request: WorkspaceOperationToken, uri: Uri, relink: Boolean) {
        val captured = custody.current
        val source = captured.video ?: return
        val fingerprint = source.fingerprint
        if (!custody.matches(request) || sourceCheck != null || (relink != (fingerprint != null)) ||
            (!relink && uri.toString() != source.uri)) return
        pauseAt(position)
        finishSlide()
        busy = true
        notice = if (relink) "Checking the replacement source…" else "Remembering the current source…"
        sourceCheck = scope.launch {
            try {
                val identity = withContext(Dispatchers.IO) {
                    val loading = coroutineContext
                    GifVerifiedVideo.retainReadGrant(context, uri)
                    GifVerifiedVideo.snapshot(context, uri, source.isGif, fingerprint) { loading.ensureActive() }.use {
                        if (!relink) {
                            val inspected = VideoGifSource.inspect(context, it.uri) { loading.ensureActive() }
                            // Legacy projects have no owned display pair until framing is explicitly adopted.
                            val displayMatches = !source.hasCorrectedGeometry ||
                                (inspected.displayWidth == source.displayWidth &&
                                    inspected.displayHeight == source.displayHeight)
                            check(inspected.isGif == source.isGif && inspected.width == source.width &&
                                inspected.height == source.height && inspected.durationMs == source.durationMs &&
                                inspected.sourceTimesMs == source.sourceTimesMs && displayMatches) {
                                "The source timing or geometry changed since this edit was opened."
                            }
                        }
                        it.fingerprint
                    }
                }
                if (!custody.matches(request) || custody.current !== captured) return@launch
                val next = source.copy(uri = uri.toString(), fingerprint = identity)
                if (next != source) {
                    if (relink) custody.rebindVideo(next, history)
                    commit(captured.copy(video = next), position)
                    persistVideoSession()
                } else if (relink && verifiedPreview == null) {
                    // A restored locator can pass verification without changing the saved clip.
                    previewVerificationRetry++
                }
                notice = if (relink) "Original source relinked. Timing and edits are kept."
                    else "Current source remembered. Save the project to keep its fingerprint."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: GifVerifiedVideo.Changed) {
                notice = "This file differs from the remembered source. Your edits are unchanged."
            } catch (failure: Exception) {
                notice = (failure.message ?: "Could not verify the file.") + " Your edits are unchanged."
            } catch (_: OutOfMemoryError) {
                notice = "There is not enough memory to check the source. Your edits are unchanged."
            } finally {
                busy = false
                sourceCheck = null
            }
        }
    }

    fun chooseRememberedSource() {
        val source = custody.current.video ?: return
        if (!enabled) return
        val request = custody.token()
        if (source.fingerprint == null) checkRememberedSource(request, Uri.parse(source.uri), relink = false)
        else mediaPick = GifMediaPickRequest(request,
            if (source.isGif) GifMediaPickKind.RELINK_GIF else GifMediaPickKind.RELINK_VIDEO)
    }

    fun choosePhotoSequence() {
        mediaPick = GifMediaPickRequest(departure.saveToken(), GifMediaPickKind.NEW_PHOTO_SEQUENCE)
    }
    fun chooseVideo() { mediaPick = GifMediaPickRequest(departure.saveToken(), GifMediaPickKind.VIDEO) }
    fun chooseGif() { mediaPick = GifMediaPickRequest(departure.saveToken(), GifMediaPickKind.GIF) }
    fun openProjects() {
        savedNames = GifStore.names(context)
        showSaved = true
    }

    fun editSegment(
        action: GifSegmentAction, captured: GifDocument, owner: WorkspaceOperationToken,
        expectedFrame: Int, expectedSegment: String?
    ) {
        val original = captured.video ?: return
        if (!enabled || playing || !custody.matches(owner) || custody.current !== captured ||
            expectedFrame != position || original.schedule.segments?.getOrNull(expectedFrame) != expectedSegment) return
        val moment = GifVideoMath.frameTimesMs(original).getOrNull(expectedFrame) ?: return
        val holdAction = action == GifSegmentAction.TOGGLE_FRAME_HOLD
        if (holdAction && (tab != VideoGifTab.TIMELINE || !chromeVisible || collapsed)) return
        val span = original.endMs - original.startMs
        val activeHolds = original.segments?.items?.firstOrNull { it.id == expectedSegment }?.frameHolds
            ?: original.frameHolds
        val held = activeHolds?.items?.any { it.sourceTimeMs == moment } == true
        var selected = expectedSegment
        var frameOwner = expectedSegment
        val duplicateId = if (action == GifSegmentAction.DUPLICATE)
            java.util.UUID.randomUUID().toString() else null
        val updated = if (holdAction && original.segments == null) {
            if (!held && span < GifVideoSegments.MIN_SPAN_MS) return
            val holds = GifVideoFrameHolds.edit(activeHolds, moment, GifVideoFrameHolds.DEFAULT_TICKS.takeUnless { held })
                ?: return
            original.copy(frameHolds = GifVideoFrameHolds.from(holds))
        } else {
            val track = original.segments ?: if (action == GifSegmentAction.SPLIT &&
                span >= GifVideoSegments.MIN_SPAN_MS * 2) {
                GifVideoSegments(listOf(GifVideoSegment(java.util.UUID.randomUUID().toString(),
                    original.startMs, original.endMs, original.frameHolds)))
            } else return
            val active = expectedSegment ?: track.items.first().id
            selected = active
            frameOwner = active
            val next = when (action) {
                GifSegmentAction.SPLIT -> {
                    val rightId = java.util.UUID.randomUUID().toString()
                    if (held) frameOwner = rightId
                    track.split(active, moment, rightId)
                }
                GifSegmentAction.DUPLICATE -> track.duplicate(active, requireNotNull(duplicateId))
                GifSegmentAction.EARLIER -> track.move(active, -1)
                GifSegmentAction.LATER -> track.move(active, 1)
                GifSegmentAction.REMOVE -> track.remove(active)
                GifSegmentAction.TRIM_START, GifSegmentAction.TRIM_END -> {
                    val segment = track.items.firstOrNull { it.id == active } ?: return
                    if (action == GifSegmentAction.TRIM_START) track.trim(active, moment, segment.endMs)
                    else track.trim(active, segment.startMs, moment)
                }
                GifSegmentAction.TOGGLE_FRAME_HOLD ->
                    track.withFrameHold(active, moment, GifVideoFrameHolds.DEFAULT_TICKS.takeUnless { held })
            } ?: return
            original.copy(segments = next, frameHolds = null)
        }
        val edited = captured.copy(video = updated)
        if (!GifMath.valid(edited)) {
            notice = "This edit would exceed the GIF timeline budget or move beyond a caption's range."
            return
        }
        if (captured.timedCaptions != null && action.changesSegmentVisits &&
            !preservesSegmentOverlays(captured, edited, duplicateId?.let { it to requireNotNull(selected) })
        ) {
            notice = when (action) {
                GifSegmentAction.DUPLICATE -> "Duplicating this segment would change a timed overlay's frame appearance."
                GifSegmentAction.REMOVE -> "Removing this segment would change a timed overlay on a remaining frame."
                else -> "Moving this segment would change a timed overlay's frame appearance."
            }
            return
        }
        val schedule = updated.schedule
        val frame = when {
            action.trimsSegment -> {
                val wasReturning = original.isReturnVisit(expectedFrame)
                schedule.times.indices.filter { schedule.segments?.get(it) == expectedSegment }
                    .minWithOrNull(compareBy<Int> { abs(schedule.times[it] - moment) }
                        .thenBy { if (updated.isReturnVisit(it) == wasReturning) 0 else 1 })
            }
            holdAction || held -> {
                val wasReturning = original.isReturnVisit(expectedFrame)
                val visits = schedule.times.indices.asSequence().filter {
                    schedule.segments?.get(it) == frameOwner && schedule.times[it] == moment
                }
                visits.firstOrNull { updated.isReturnVisit(it) == wasReturning } ?: visits.firstOrNull()
            }
            else -> null
        }
        val nextFrame = frame ?: selected?.let { schedule.segments?.indexOf(it) }?.takeIf { it >= 0 } ?: 0
        finishSlide()
        commit(edited, nextFrame)
        persistVideoSession()
    }

    fun editSourceFrame(action: GifSourceFrameAction, captured: GifDocument, owner: WorkspaceOperationToken, frame: Int) {
        if (!enabled || !custody.matches(owner) || custody.current !== captured) return
        val original = captured.video ?: return
        val updated = when (action) {
            GifSourceFrameAction.DUPLICATE -> original.withDuplicatedGifFrame(frame)
            GifSourceFrameAction.REMOVE -> original.withoutSourceFrame(frame)
            GifSourceFrameAction.MOVE_EARLIER, GifSourceFrameAction.MOVE_LATER ->
                original.withMovedSourceFrame(frame, action.offset)
        }
        if (updated == null) {
            notice = when (action) {
                GifSourceFrameAction.DUPLICATE -> "This frame cannot be duplicated at the current timing or segment limits."
                GifSourceFrameAction.REMOVE -> "Removing this frame would change the remaining timing or exceed the segment limits."
                GifSourceFrameAction.MOVE_EARLIER, GifSourceFrameAction.MOVE_LATER ->
                    "Moving this frame would change the existing timing or exceed the segment limits."
            }
            return
        }
        val edited = captured.copy(video = updated)
        val nextFrame = when (action) {
            GifSourceFrameAction.DUPLICATE -> frame + 1
            GifSourceFrameAction.REMOVE -> frame.coerceAtMost(updated.schedule.times.lastIndex)
            GifSourceFrameAction.MOVE_EARLIER, GifSourceFrameAction.MOVE_LATER -> frame + action.offset
        }
        if (captured.timedCaptions != null) {
            val before = requireNotNull(captured.captionSchedule())
            val after = requireNotNull(edited.captionSchedule())
            val keepsAppearances = when (action) {
                GifSourceFrameAction.REMOVE -> before.preservesSurvivingAppearances(frame, after)
                GifSourceFrameAction.DUPLICATE -> after.preservesSurvivingAppearances(frame + 1, before) &&
                    before.periodParts(frame).map { it.delay to it.appearance } ==
                    after.periodParts(frame + 1).map { it.delay to it.appearance }
                GifSourceFrameAction.MOVE_EARLIER, GifSourceFrameAction.MOVE_LATER ->
                    before.preservesAdjacentMove(minOf(frame, nextFrame), after)
            }
            if (!keepsAppearances) {
                notice = when (action) {
                    GifSourceFrameAction.REMOVE -> "Removing this frame would change a timed overlay on a remaining frame."
                    GifSourceFrameAction.DUPLICATE -> "Duplicating this frame would change a timed overlay's frame appearance."
                    GifSourceFrameAction.MOVE_EARLIER, GifSourceFrameAction.MOVE_LATER ->
                        "Moving this frame would change a timed overlay's frame appearance."
                }
                return
            }
        }
        finishSlide()
        commit(edited, nextFrame)
        persistVideoSession()
    }

    fun trimTimeline(ownerId: String, requestedMs: Long, movingEnd: Boolean) {
        if (!enabled || custody.identity.ownerId != ownerId || tab != VideoGifTab.TIMELINE) return
        val live = custody.current
        val current = live.video?.takeIf { it.segments == null } ?: return
        val gestureHolds = if (dragStart == null) current.frameHolds else dragStart?.document?.video?.frameHolds
        val trimmed = GifVideoMath.trimWithinFrameBudget(current, requestedMs, movingEnd, gestureHolds)
        if (trimmed == current) return
        val index = if (movingEnd != trimmed.reverse) GifVideoMath.frameCount(trimmed) - 1 else 0
        slide(live.copy(video = trimmed), index)
    }

    fun resetAllEdits() {
        if (!enabled || custody.current.video == null) return
        finishSlide()
        pauseAt(position)
        val next = custody.current.resetGifEdits()
        if (next == null) notice = "The original source timing is unavailable. Your edits are unchanged."
        else if (next != custody.current) commit(next, 0)
    }

    fun deleteWork() {
        if (deleteUnavailable != null) return
        finishSlide()
        pauseAt(position)
        deletion.request()
    }

    fun finishDelete() {
        val empty = GifDocument()
        history = GifUndoStack()
        mediaPick = null
        departure.cancel()
        lastExport = null
        chromeVisible = true
        collapsed = false
        toolsMenuOpen = false
        tab = VideoGifTab.TIMELINE
        applySnapshot(snapshot(empty, name = null).copy(identity = custody.fresh(empty)), 0)
        persistVideoSession()
        notice = "GIF work deleted."
    }

    fun startExport(previewEncoded: Boolean = false) {
        if (!enabled || gifExport.showRetainedExport() || !GifMath.valid(document)) return
        pauseAt(position)
        gifExport.start(PendingGifRecipe(document, savedName, custody.identity.project),
            diagnosticOperation, custody.identity.ownerId, previewEncoded = previewEncoded)
    }

    fun finishVideoRouteExit() {
        finishSlide()
        val frameCount = document.video?.let { GifVideoMath.frameCount(it) } ?: 0
        acknowledgedVideoView = null
        pauseAt(position.coerceIn(0, (frameCount - 1).coerceAtLeast(0)))
        GifPreviewDiagnostics.record(diagnosticOperation,
            stage = GifDiagnosticStage.G7_LIFECYCLE,
            kind = GifDiagnosticKind.ROUTE_CLOSED,
            frameIndex = position.coerceAtLeast(0),
            frameCount = frameCount)
    }

    fun openPhotoSequence(uris: List<Uri>) {
        if (busy || exporting) return
        busy = true
        scope.launch {
            try {
                val fresh = prepareGifPhotoSequence(resolver, uris)
                departure.complete({ discardWorking() }) {
                    finishVideoRouteExit()
                    lastExport = null
                    commit(fresh, 0, nextName = null, identity = custody.fresh(fresh))
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failed: Exception) { notice = failed.message ?: "Could not open this photo sequence." }
            catch (_: OutOfMemoryError) { notice = "There is not enough memory to open this photo sequence." }
            finally { busy = false; departure.cancel() }
        }
    }

    fun leave(action: () -> Unit) {
        departure.complete({ discardWorking() }) {
            finishVideoRouteExit()
            persistVideoSession()
            action()
        }
    }
    fun leaveWhilePreparingPreview() {
        if (!editingAvailable()) return
        val owner = custody.identity.ownerId
        val previewId = gifExport.preparingPreviewForDeparture(owner) ?: return
        departure.request(privatePreviewId = previewId) {
            if (!gifExport.canLeavePrivatePreview(owner, previewId) && gifExport.active) {
                departure.cancel()
                notice = "The GIF export changed. Try leaving again."
            } else {
                departure.complete({ discardWorking(privatePreviewId = previewId) }) {
                    finishVideoRouteExit()
                    persistVideoSession()
                    onBack()
                }
            }
        }
    }
    fun requestBack() {
        if (showMenu) { showMenu = false; return }
        if (toolsMenuOpen) { toolsMenuOpen = false; return }
        if (linkedTransfer != null || packageTransfer != null) return
        if (dragStart != null) {
            val before = requireNotNull(dragStart)
            applySnapshot(before, position)
            return
        }
        if (committingExport) { notice = "Saving GIF; keep this workspace open until copying finishes."; return }
        if (exporting) { notice = "Finish or cancel the GIF export before leaving."; return }
        if (sourceOpen.cancel()) return
        sourceCheck?.let { it.cancel(); notice = "Source check canceled."; return }
        if (busy) { notice = "Wait for the source to finish opening."; return }
        requestCommand { leave(onBack) }
    }
    fun requestSwitch(mode: WorkspaceMode) {
        if (mode == WorkspaceMode.GIF) return
        requestCommand { leave { onSwitch(mode) } }
    }

    BackHandler { requestBack() }

    val count = remember(clip) { clip?.let { GifVideoMath.frameCount(it) } ?: 0 }
    val time = remember(clip) { clip?.let { GifVideoMath.frameTimesMs(it) }.orEmpty() }
    val activeFrame = position.coerceIn(0, (count - 1).coerceAtLeast(0))
    val previewSuspended = busy || exporting || deletion.working || (sourceFingerprint != null && verifiedPreview == null)
    val previewOwner = remember(custody.identity.ownerId, custody.revision) { custody.token() }
    var settledStill by remember(diagnosticOperation, document, custody.identity.ownerId, custody.revision,
        playing, previewSuspended, verifiedPreview) {
        mutableStateOf<Pair<Int, Long?>?>(null)
    }
    fun canEditSettledTimelineFrame(frame: Int): Boolean =
        tab == VideoGifTab.TIMELINE && chromeVisible && !collapsed && !playing && frame == position &&
            frame == seek && settledStill == (frame to currentCaptionTick()) && editingAvailable() &&
            dragStart == null && !gifExport.active && !(gifExport.recoveryOpen && gifExport.request != null) &&
            !showMenu && !toolsMenuOpen && !showSaved && !showHelp && outputPreview == null

    val setEdits: (EditDocument) -> Unit = { commit(document.copy(edits = it)) }
    val slideEdits: (EditDocument) -> Unit = { slide(document.copy(edits = it)) }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xFF080B10))
        .windowInsetsPadding(WindowInsets.safeDrawing)) {
        val compactHeight = maxHeight < 420.dp
        val deckHeight = maxHeight * if (compactHeight) .42f else .38f
        VideoGifWorkspaceLayout(content = {
            val optionsObserver = LocalVideoGifOptionsProbe.current
            if (optionsObserver != null && showMenu && chromeVisible && clip != null) {
                val host = LocalView.current
                val owner = remember(custody.identity.ownerId, custody.revision) { custody.token() }
                val probe = remember(host, owner, custody, gifExport) {
                    VideoGifOptionsProbe {
                        val request = gifExport.request
                        if (!host.isAttachedToWindow || !showMenu || !chromeVisible ||
                            !custody.matches(owner) || !gifExport.active || !gifExport.committing ||
                            request == null || request.nativeOwnerId != owner.ownerId
                        ) null else VideoGifOptionsState(host, owner, custody.current, request)
                    }
                }
                DisposableEffect(optionsObserver, probe) {
                    optionsObserver(probe)
                    onDispose { probe.invalidate() }
                }
            }
            if (chromeVisible || clip == null) EditorWorkspaceHeader(
                workspace = WorkspaceMode.GIF,
                commands = listOfNotNull(
                        WorkspaceCommand(WorkspaceCommandId.NEW, "New photo sequence", enabled) {
                            requestCommand(::choosePhotoSequence)
                        },
                        WorkspaceCommand(WorkspaceCommandId.OPEN_MEDIA, "Open video…", enabled) { requestCommand(::chooseVideo) },
                        WorkspaceCommand(WorkspaceCommandId.OPEN_SECONDARY_MEDIA, "Open GIF…", enabled) { requestCommand(::chooseGif) },
                    WorkspaceCommand(WorkspaceCommandId.OPEN_PROJECT, "Open project…", enabled,
                        if (enabled) null else "Finish the current operation first") { openProjects() },
                    WorkspaceCommand(WorkspaceCommandId.OPEN_EMBEDDED_GIF, "Open GIF package…", enabled) {
                        startPackageFile(GifPackageAction.Open)
                    },
                    if (rootRecovery != null) WorkspaceCommand(WorkspaceCommandId.RECOVER_GIF,
                        "Recover GIF project…", enabled, onInvoke = ::recoverRoot) else null,
                    if (clip != null) WorkspaceCommand(WorkspaceCommandId.VERIFY_GIF_SOURCE,
                        if (clip.fingerprint == null) "Remember this source…" else "Relink original media…",
                        enabled, onInvoke = ::chooseRememberedSource) else null,
                    if (savedName != null && clip != null && !clip.isGif && !clip.hasCorrectedGeometry &&
                        clip.sourceTimesMs.isNotEmpty()) {
                        WorkspaceCommand(WorkspaceCommandId.REVIEW_FRAMING, "Compare display framing…", enabled,
                            onInvoke = ::compareDisplayFraming)
                    } else null,
                    WorkspaceCommand(WorkspaceCommandId.SAVE, "Save project", enabled && GifMath.valid(document),
                        if (!GifMath.valid(document)) "Open a supported source before saving" else null) { beginSave() },
                    WorkspaceCommand(WorkspaceCommandId.SAVE_AS, "Save project as…", enabled && GifMath.valid(document),
                        if (!GifMath.valid(document)) "Open a supported source before saving" else null) { beginSave(true) },
                    WorkspaceCommand(WorkspaceCommandId.EXPORT, "Export GIF…",
                        enabled && (GifMath.valid(document) || gifExport.request != null),
                        if (!GifMath.valid(document) && gifExport.request == null)
                            "Open a supported source before exporting." else null) { startExport() },
                    if (clip != null) WorkspaceCommand(WorkspaceCommandId.EXPORT_ALTERNATE,
                        "Save linked GIF project…", enabled && clip.fingerprint != null,
                        if (clip.fingerprint == null) "Remember this source before saving a linked project." else null) {
                            startLinkedFile(LinkedGifVideoAction.Save(custody.current))
                        } else null,
                    if (clip != null) WorkspaceCommand(WorkspaceCommandId.EXPORT_EMBEDDED_GIF,
                        "Save GIF project with originals…", enabled && clip.fingerprint != null,
                        if (clip.fingerprint == null) "Remember this source before saving a GIF package." else null) {
                        startPackageFile(GifPackageAction.Save(custody.current))
                    } else null,
                    lastExport?.let { uri ->
                        WorkspaceCommand(WorkspaceCommandId.PREVIEW_OUTPUT, "Preview saved GIF", enabled) {
                            pauseAt(position)
                            outputPreview = uri
                        }
                    },
                    WorkspaceCommand(WorkspaceCommandId.RESET, "Reset all edits", enabled && clip != null,
                        if (clip == null) "Open a source to reset edits." else null, ::resetAllEdits),
                    WorkspaceCommand(WorkspaceCommandId.DELETE, "Delete", deleteUnavailable == null,
                        deleteUnavailable, ::deleteWork),
                    WorkspaceCommand(WorkspaceCommandId.HELP, "Help") { pauseAt(position); showHelp = true }
                ),
                allowWhileBusy = if (deleteUnavailable == null) setOf(WorkspaceCommandId.DELETE) else emptySet(),
                canUndo = enabled && history.undo.isNotEmpty(), canRedo = enabled && history.redo.isNotEmpty(),
                onUndo = { restore(history.undo(snapshot())) }, onRedo = { restore(history.redo(snapshot())) },
                onChooseWorkspace = ::requestSwitch, menuExpanded = showMenu,
                onMenuExpandedChange = { showMenu = it }, enabled = enabled, onBack = ::requestBack,
                animateOptionsDismissal = !exporting, hideOptionsWindowForExport = true)

            if (notice.isNotBlank()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(notice, color = EditorWhite, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    // The success text is published before finally clears exporting.
                    // Do not expose a clickable link until openSource() can accept it.
                    if (enabled && lastExport != null && notice == "GIF saved") TextButton(onClick = {
                        lastExport?.let { uri -> requestCommand { openSource(uri) } }
                    }) { Text("Edit saved GIF", color = EditorMint) }
                    TextButton(onClick = { notice = "" }) { Text("Dismiss", color = EditorMuted) }
                }
                if (enabled && lastExport != null && notice == "GIF saved") {
                    Text("Edit saved GIF opens the rendered animation as a new source. Save the project to keep editable settings.",
                        color = EditorMuted, fontSize = 12.sp,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp))
                }
            }
            if (clip == null) {
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Select one video to turn into a GIF", color = EditorWhite,
                        fontWeight = FontWeight.Bold, fontSize = 22.sp)
                    Text("Use Options to open a video, GIF or saved project.", color = EditorMuted)
                    Text("© 2026 Greenezone Software LLC", color = EditorMuted, fontSize = 12.sp)
                }
            } else {
                if (previewSuspended) {
                    // Suspend decoding, frame caches and thumbnail bitmaps while
                    // replacing the source or encoding output, particularly on
                    // low-memory Android 10 devices.
                    Box(Modifier.weight(1f).fillMaxWidth())
                } else {
                    val exactPreview = verifiedPreview?.let { lease ->
                        document.copy(video = clip.copy(uri = lease.uri.toString(), fingerprint = null))
                    } ?: document
                    GifFramePreview(exactPreview, diagnosticOperation, playing, seek,
                        editedCodecFailed = editedCodecFailed, readerOwner = videoReaderOwner,
                        inspectedCaptionTick = inspectedCaptionTick,
                        onPlaybackFrame = { frame, tick ->
                            if (playing && custody.matches(previewOwner)) {
                                position = frame
                                playbackCaptionTick = tick
                            }
                        },
                        onEnd = { frame ->
                            if (playing && custody.matches(previewOwner)) {
                                pauseAt(frame, playbackCaptionTick.takeIf { position == frame })
                            }
                        },
                        onError = {
                            settledStill = null
                            playing = false
                            notice = "Preview unavailable. $it"
                        },
                        onPausedFrameSettled = { frame, tick ->
                            val requested = seek.coerceIn(0, (count - 1).coerceAtLeast(0))
                            val verified = sourceFingerprint != null && verifiedPreview?.fingerprint == sourceFingerprint
                            if ((sourceFingerprint == null || verified) && !playing &&
                                custody.matches(previewOwner) && custody.current === document &&
                                frame == requested && tick == currentCaptionTick()) {
                                settledStill = frame to tick
                                if (verified) {
                                    val captionTick = tick?.takeIf {
                                        GifRootRecoveryStore.isInteriorVideoCaptionTick(document, frame, it)
                                    }
                                    acknowledgedVideoView = GifVideoPausedView(previewOwner, frame, captionTick)
                                }
                            }
                        },
                        modifier = Modifier.weight(1f).fillMaxWidth()
                            .pointerInput(Unit) { detectTapGestures(onTap = { chromeVisible = !chromeVisible }) }
                            .semantics {
                                customActions = listOf(CustomAccessibilityAction("Show editing controls") {
                                    chromeVisible = true; true
                                })
                            })
                }
                if (chromeVisible) {
                    val controls = Modifier.fillMaxWidth().background(EditorSurface)
                    val controlsViewport = if (compactHeight) {
                        controls.heightIn(max = deckHeight).verticalScroll(rememberScrollState())
                    } else controls
                    Column(controlsViewport, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) {
                            TextButton(enabled = enabled && count > 1 && (sourceFingerprint == null || verifiedPreview != null), onClick = {
                                if (playing) {
                                    pauseAt(position, playbackCaptionTick.takeIf { custody.matches(previewOwner) })
                                } else {
                                    seek = if (activeFrame == count - 1) 0 else activeFrame
                                    playing = true
                                }
                            }) { Text(if (playing) "Pause" else "Play", color = EditorMint) }
                            FilterChip(selected = clip.reverse, enabled = enabled && count > 1,
                                onClick = {
                                    if (clip.pingPong && custody.current !== document) return@FilterChip
                                    val resume = playing
                                    val anchor = if (clip.pingPong) position else activeFrame
                                    val index = GifVideoMath.reverseStartFrame(clip, anchor, resume)
                                    commit(document.copy(video = clip.copy(reverse = !clip.reverse)), index)
                                    playing = resume
                                },
                                label = { Text("Reverse") })
                        }
                        if (!collapsed) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                val (w, h) = GifMath.dimensions(document)
                                Text("${w} × ${h}  ·  ${timeLabel(time.getOrElse(activeFrame) { 0L })}",
                                    fontSize = 12.sp, color = EditorMuted, modifier = Modifier.weight(1f))

                            }
                            GifOptions {
                                VideoGifTab.entries.forEach { item ->
                                    DockChip(item.title, tab == item, enabled) { tab = item }
                                }
                            }
                            val panel = Modifier.fillMaxWidth()
                            val panelViewport = if (compactHeight) panel
                                else panel.heightIn(max = deckHeight).verticalScroll(rememberScrollState())
                            Column(panelViewport.padding(vertical = 5.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                when (tab) {
                                    VideoGifTab.TIMELINE -> {
                                        val segmentOwner = custody.token()
                                        val timelineOwner = segmentOwner.ownerId
                                        // Replace input nodes when the project owner changes, even if the timeline looks identical.
                                        key(timelineOwner) {
                                            GifTimeline(clip, activeFrame, count, enabled, canEditSegments = !playing,
                                                canEditSettledFrame = canEditSettledTimelineFrame(activeFrame),
                                                onSourceFrameAction = { action, frame ->
                                                    if (canEditSettledTimelineFrame(frame)) {
                                                        editSourceFrame(action, document, segmentOwner, frame)
                                                    }
                                                },
                                                onSeek = { if (custody.identity.ownerId == timelineOwner) pauseAt(it) },
                                                onTrim = { requested, end -> trimTimeline(timelineOwner, requested, end) },
                                                onFinish = { if (custody.identity.ownerId == timelineOwner) finishSlide() },
                                                onSegmentAction = { action, frame, segment ->
                                                    if (!action.requiresSettledFrame || canEditSettledTimelineFrame(frame)) {
                                                        editSegment(action, document, segmentOwner, frame, segment)
                                                    }
                                                })
                                        }
                                    }
                                    VideoGifTab.PLAYBACK -> {
                                        GifOptions {
                                            GifVideoMath.FRAME_RATES.forEach { fps ->
                                                DockChip(
                                                    if (fps == 0) "Source timing" else "$fps FPS",
                                                    clip.fps == fps,
                                                    enabled && GifVideoMath.fitsFrameBudget(clip, fps)
                                                ) {
                                                    commit(document.copy(video = clip.copy(fps = fps)), 0)
                                                }
                                            }
                                        }
                                        GifOptions {
                                            GifVideoMath.SPEEDS.forEach { speed ->
                                                val next = clip.copy(speedPercent = speed)
                                                val fits = !clip.hasFrameHolds || GifVideoMath.fitsFrameBudget(next)
                                                DockChip("${speed}%", clip.speedPercent == speed, enabled && fits) {
                                                    commit(document.copy(video = next))
                                                }
                                            }
                                        }
                                        GifOptions {
                                            val ping = clip.copy(pingPong = !clip.pingPong)
                                            DockChip("Ping-pong", clip.pingPong,
                                                enabled && GifVideoMath.fitsFrameBudget(ping)) {
                                                if (custody.current === document) commit(document.copy(video = ping), 0)
                                            }
                                            GifLoopControls(document, enabled, clip.loopCount.takeIf { it > 0 }) { next ->
                                                if (custody.current === document && next != document) commit(next)
                                            }
                                        }
                                    }
                                    VideoGifTab.ADJUST -> GradeAdjustmentDeck(document.edits, enabled, setEdits, slideEdits, ::finishSlide)
                                    VideoGifTab.LOOKS -> GifLooksDeck(document.edits, enabled, setEdits)
                                    VideoGifTab.CAPTION -> {
                                        GifCaptionDeck(document.edits, enabled, setEdits, slideEdits, ::finishSlide)
                                        val schedule = remember(document) { document.captionSchedule(includeEmpty = true) }
                                        val requestedStill = seek.coerceIn(0, (count - 1).coerceAtLeast(0))
                                        // Seeking updates the requested cursor before the still is published.
                                        val playhead = if (!playing && settledStill == (requestedStill to inspectedCaptionTick)) {
                                            schedule?.previewPart(requestedStill, inspectedCaptionTick)
                                        } else null
                                        val captionOwner = remember(custody.identity.ownerId, custody.revision) { custody.token() }
                                        fun canUseCaption() = tab == VideoGifTab.CAPTION && chromeVisible && !collapsed &&
                                            editingAvailable() && !gifExport.active &&
                                            !(gifExport.recoveryOpen && gifExport.request != null) &&
                                            !showMenu && !toolsMenuOpen && !showSaved && !showHelp &&
                                            outputPreview == null && custody.matches(captionOwner) &&
                                            custody.current === document

                                        GifTimedCaptionDeck(document.timedCaptions, schedule?.duration ?: 0L, enabled,
                                            ownerId = captionOwner.ownerId, playhead = playhead,
                                            canCommit = ::canUseCaption,
                                            onCommit = { next ->
                                                if (custody.matches(captionOwner) && custody.current === document) {
                                                    finishSlide()
                                                    if (custody.matches(captionOwner) && custody.current === document) {
                                                        commit(document.copy(timedCaptions = next))
                                                    }
                                                }
                                            },
                                            canInspectKey = { caption, key ->
                                                schedule?.partForKey(caption, key) != null
                                            },
                                            onInspect = { cue, key ->
                                                if (canUseCaption()) {
                                                    val selection = schedule?.let {
                                                        if (key == null) it.firstPartFor(cue.id) else it.partForKey(cue, key)
                                                    }
                                                    selection?.let { part ->
                                                        pauseAt(part.sourceIndex, part.start, captionOwner)
                                                    }
                                                }
                                            })
                                    }
                                    VideoGifTab.OUTPUT -> GifOutputColorDeck(
                                        document.encodingPalette, enabled && GifMath.valid(document),
                                        onColors = { next -> commit(document.copy(encodingPalette = next)) },
                                        onPreview = { startExport(previewEncoded = true) })
                                    VideoGifTab.CANVAS -> {
                                        GifOptions {
                                            GifSize.entries.forEach { size ->
                                                DockChip(size.label, document.size == size, enabled) { commit(document.copy(size = size)) }
                                            }
                                        }
                                        GifOptions {
                                            GifAspect.entries.forEach { aspect ->
                                                DockChip(aspect.label, document.aspect == aspect, enabled) { commit(document.copy(aspect = aspect)) }
                                            }
                                        }
                                        GifOptions {
                                            GifFit.entries.forEach { fit ->
                                                DockChip(fit.label, document.fit == fit, enabled) { commit(document.copy(fit = fit)) }
                                            }
                                        }
                                        val edits = document.edits
                                        GifOptions {
                                            DockChip("Rotate 90°", false, enabled) {
                                                setEdits(edits.copy(quarterTurns = (edits.quarterTurns + 1) % 4))
                                            }
                                            DockChip("Mirror", edits.mirrored, enabled) { setEdits(edits.copy(mirrored = !edits.mirrored)) }
                                            DockChip("Flip vertical", edits.flipVertical, enabled) { setEdits(edits.copy(flipVertical = !edits.flipVertical)) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }, footer = {
            if (chromeVisible || clip == null) Box(Modifier.fillMaxWidth().background(EditorSurface)) {
                WorkspaceToolsBar(expanded = clip != null && !collapsed,
                    onOpenTools = { toolsMenuOpen = true },
                    onToggleExpanded = { collapsed = !collapsed },
                    target = if (clip == null) "Open a source to edit" else tab.title,
                    enabled = enabled && clip != null)
                DropdownMenu(expanded = toolsMenuOpen, onDismissRequest = { toolsMenuOpen = false }) {
                    VideoGifTab.entries.forEach { choice ->
                        DropdownMenuItem(text = { Text(choice.title) }, onClick = {
                            tab = choice
                            collapsed = false
                            toolsMenuOpen = false
                        })
                    }
                }
            }
        })
        VideoGifProgress(gifExport, Modifier.align(Alignment.Center))
        if (busy || exporting || verificationVisible) Column(
            Modifier.align(Alignment.Center).background(EditorSurface).padding(14.dp)
                .then(if (exporting) Modifier.drawWithContent {
                    drawContent()
                    gifExport.finishEarlyProgress()
                } else Modifier),
            horizontalAlignment = Alignment.CenterHorizontally) {
            if (exporting) {
                LinearProgressIndicator(
                    progress = { gifExport.videoFrameProgress },
                    modifier = Modifier.width(120.dp),
                    color = EditorMint
                )
            } else CircularProgressIndicator(color = EditorMint)
            Text(when {
                exporting -> gifExport.progress
                sourceOpen.cancelRequested -> GIF_SOURCE_CHECK_CANCELING
                sourceOpen.job != null || sourceCheck != null || verificationVisible -> "Checking source…"
                else -> "Opening source…"
            }, color = EditorWhite, modifier = if (sourceOpen.job != null) {
                Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            } else Modifier)
            sourceOpen.job?.let { checking ->
                TextButton(onClick = { sourceOpen.cancel(checking) }, enabled = !sourceOpen.cancelRequested) {
                    Text("Cancel source check", color = if (sourceOpen.cancelRequested) EditorMuted else EditorMint)
                }
            }
            sourceCheck?.let { checking ->
                TextButton(onClick = { checking.cancel(); notice = "Source check canceled." }) {
                    Text("Cancel source check", color = EditorMint)
                }
            }
            if (exporting) {
                TextButton(enabled = gifExport.canCancel, onClick = gifExport::cancel) {
                    Text("Cancel export", color = if (gifExport.canCancel) EditorMint else EditorMuted)
                }
                if (gifExport.preparingPreviewForDeparture(custody.identity.ownerId) != null && editingAvailable()) {
                    TextButton(onClick = ::leaveWhilePreparingPreview) {
                        Text("Continue in background", color = EditorMint)
                    }
                }
            }
        }
    }
    GifMediaPicker(mediaPick) { expected, selected ->
        if (mediaPick?.token?.operationId == expected.token.operationId && custody.matches(expected.token)) {
            mediaPick = null
            val missing = recoveryMedia
            recoveryMedia = null
            when {
                missing != null -> relinkRecovery(missing, selected.singleOrNull())
                expected.kind == GifMediaPickKind.RELINK_PHOTO -> Unit
                expected.kind == GifMediaPickKind.RELINK_GIF || expected.kind == GifMediaPickKind.RELINK_VIDEO ->
                    selected.singleOrNull()?.let { checkRememberedSource(expected.token, it, relink = true) }
                selected.isEmpty() -> departure.cancel()
                expected.kind == GifMediaPickKind.NEW_PHOTO_SEQUENCE -> openPhotoSequence(selected)
                else -> openSource(selected.first())
            }
        }
    }
    linkedTransfer?.let { transfer ->
        key(transfer.token.operationId) {
            fun ownsFile() = linkedTransfer === transfer && custody.matches(transfer.token)
            LinkedGifVideoFileFlow(context, transfer.action, ::ownsFile,
                onOpen = { next ->
                    if (ownsFile()) {
                        linkedTransfer = null
                        adoptProjectFile(transfer.token, packaged = false) { commit ->
                            adoptLinkedGifSources(context, next) { commit(next) }
                        }
                    }
                }, onFinish = { message ->
                    if (linkedTransfer === transfer) {
                        linkedTransfer = null
                        if (message != null) notice = message
                    }
                })
        }
    }
    LaunchedEffect(packageTransfer, custody.identity.ownerId, custody.revision) {
        packageTransfer?.let { transfer ->
            if (!custody.matches(transfer.token) && packageTransfer === transfer) packageTransfer = null
        }
    }
    packageTransfer?.let { transfer ->
        key(transfer.token.operationId) {
            fun ownsPackage() = packageTransfer === transfer && custody.matches(transfer.token)
            GifPackageFileFlow(context, transfer.action, ::ownsPackage, onOpen = { uri ->
                if (ownsPackage()) {
                    packageTransfer = null
                    adoptProjectFile(transfer.token, packaged = true) { commit ->
                        adoptGifPackage(context, uri, commit)
                    }
                }
            }, onFinish = { message ->
                if (packageTransfer === transfer) {
                    packageTransfer = null
                    if (message != null) notice = message
                }
            })
        }
    }
    GifExportRecovery(gifExport, showReview = departure.privatePreviewId == null)
    outputPreview?.let { SavedGifPreviewDialog(it) { outputPreview = null } }
    deletion.target?.let { expected ->
        WorkspaceDeleteDialog(
            message = "Delete this GIF work? Your source media and saved projects stay on your phone.",
            onConfirm = { scope.launch { deletion.confirm(expected, ::finishDelete) } },
            onCancel = deletion::cancel,
            busy = deletion.working,
            error = deletion.error
        )
    }
    if (showHelp) GifHelpDialog { showHelp = false }
    recoveryReview?.let { review ->
        fun cancelReview() { if (recoveryReview === review) recoveryReview = null }
        AlertDialog(
            onDismissRequest = ::cancelReview,
            title = { Text("Recover an older copy?") },
            text = { Text("The latest recovery save failed. An older copy may be available. Recovering it will replace your current work.") },
            confirmButton = {
                TextButton(onClick = {
                    if (recoveryReview === review) {
                        recoveryReview = null
                        if (custody.matches(review) && !gifExport.active && editingAvailable()) {
                            performRootRecoveryRequest(allowOlderCopy = true)
                        }
                    }
                }) { Text("Continue") }
            },
            dismissButton = { TextButton(onClick = ::cancelReview) { Text("Cancel") } })
    }
    if (departure.dialogOpen) WorkspaceDepartureDialog(
        message = if (departure.privatePreviewId != null) {
            "Save your project edits before leaving? The captured GIF preview will keep preparing."
        } else "Save the current GIF project before leaving these edits?",
        saveEnabled = GifMath.valid(custody.current),
        saveDisabledReason = if (GifMath.valid(custody.current)) null else "Open a supported source before saving",
        onSave = { beginSave() }, onDiscard = departure::discard, onCancel = departure::cancel)
    framingOffer?.let { offer ->
        GifFramingDialog(offer, onAdopt = {
            if (custody.matches(offer.token)) {
                saveCapture = GifSaveCapture(offer.token, offer.corrected, null, saveAs = true, createOnly = true)
            }
            framingOffer = null
        }, onDismiss = { framingOffer = null })
    }
    saveCapture?.let { capture ->
        GifProjectSaveDialog(capture, onSaved = { project ->
            saveCapture = null
            if (capture.createOnly) {
                if (custody.matches(capture.token)) {
                    commit(capture.document, position, project.name, custody.fresh(capture.document, project))
                    lastExport = null
                    persistVideoSession()
                    notice = "Corrected copy saved"
                } else {
                    notice = "The corrected copy was saved. Your current project stayed open."
                }
            } else {
                val currentRevision = custody.saved(capture.token, project, capture.document)
                persistVideoSession()
                notice = "Project saved"
                if (currentRevision) departure.saved(capture.token)
                else { departure.cancel(); notice = "The captured project was saved; newer edits are still here." }
            }
        }, onDismiss = { saveCapture = null; departure.cancel() })
    }
    if (showSaved) GifSavedProjectsDialog(
        names = savedNames,
        enabled = enabled,
        onOpen = { name ->
            showSaved = false
            requestCommand {
            busy = true
            scope.launch {
                try {
                    val saved = withContext(Dispatchers.IO) { GifStore.loadNamed(context, name) }
                    if (saved == null) notice = "Could not read the saved project or its source file."
                    else departure.complete({ discardWorking() }) {
                        if (saved.content.video == null) finishVideoRouteExit() else finishSlide()
                        commit(saved.content, 0, nextName = saved.project.name,
                            identity = custody.fresh(saved.content, saved.project))
                        lastExport = null
                        persistVideoSession(if (saved.content.video == null) GifWorkspaceRoute.PHOTOS else GifWorkspaceRoute.VIDEO)
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failed: Exception) { notice = "Could not open this GIF project. " + failed.message.orEmpty() }
                finally { busy = false; departure.cancel() }
            }
            }
        },
        onIdentifyDelete = { name ->
            withContext(Dispatchers.IO) { GifStore.identifyNamedDelete(context, name) }
        },
        onDelete = { expected ->
            val deleted = withContext(Dispatchers.IO) { GifStore.deleteNamed(context, expected) }
            deleted.also {
                if (deleted) {
                    finishSlide()
                    custody.detach(expected.project.name)
                    history = history.withoutSavedProject(expected.project.name)
                    savedNames = GifStore.names(context)
                    persistVideoSession()
                }
            }
        },
        onDismiss = { showSaved = false; departure.cancel() },
        onOpenLinked = { startLinkedFile(LinkedGifVideoAction.Open) }
    )

}

/** Reserve the measured footer before the editor can use the remaining space. */
@Composable
private fun VideoGifWorkspaceLayout(content: @Composable ColumnScope.() -> Unit, footer: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxWidth(), content = content)
        footer()
    }
}

private enum class GifSourceFrameAction(val offset: Int = 0) {
    DUPLICATE, REMOVE, MOVE_EARLIER(-1), MOVE_LATER(1)
}

private enum class GifSegmentAction {
    SPLIT, DUPLICATE, EARLIER, LATER, REMOVE, TOGGLE_FRAME_HOLD, TRIM_START, TRIM_END;

    val trimsSegment: Boolean get() = this == TRIM_START || this == TRIM_END
    val requiresSettledFrame: Boolean get() = trimsSegment || this == TOGGLE_FRAME_HOLD
    val changesSegmentVisits: Boolean get() =
        this == DUPLICATE || this == EARLIER || this == LATER || this == REMOVE
}

private fun preservesSegmentOverlays(
    previous: GifDocument,
    replacement: GifDocument,
    copiedSegment: Pair<String, String>?
): Boolean {
    val before = requireNotNull(previous.video).schedule
    val after = requireNotNull(replacement.video).schedule
    val beforeIds = before.segments ?: return false
    val afterIds = after.segments ?: return false
    val beforeOverlays = requireNotNull(previous.captionSchedule())
    val afterOverlays = requireNotNull(replacement.captionSchedule())
    val beforeFrames = beforeIds.indices.groupBy(beforeIds::get)
    val afterFrames = afterIds.indices.groupBy(afterIds::get)

    // Segment IDs retain the source visit order, including a returning ping-pong visit.
    for ((id, frames) in afterFrames) {
        val oldId = copiedSegment?.takeIf { it.first == id }?.second ?: id
        val originals = beforeFrames[oldId] ?: return false
        if (originals.size != frames.size) return false
        for ((visit, frame) in frames.withIndex()) {
            val originalFrame = originals[visit]
            if (before.times[originalFrame] != after.times[frame]) return false
            val beforeParts = beforeOverlays.periodParts(originalFrame)
            val afterParts = afterOverlays.periodParts(frame)
            if (beforeParts.size != afterParts.size || beforeParts.indices.any { part ->
                    beforeParts[part].delay != afterParts[part].delay ||
                        beforeParts[part].appearance != afterParts[part].appearance
                }) return false
        }
    }
    return true
}

private fun GifVideoClip.isReturnVisit(frame: Int): Boolean {
    val count = schedule.times.size
    return pingPong && count > 2 && frame >= (count + 2) / 2
}

@Composable
private fun GifTimeline(clip: GifVideoClip, index: Int, count: Int, enabled: Boolean, canEditSegments: Boolean,
    canEditSettledFrame: Boolean, onSourceFrameAction: (GifSourceFrameAction, Int) -> Unit, onSeek: (Int) -> Unit,
    onTrim: (Long, Boolean) -> Unit, onFinish: () -> Unit,
    onSegmentAction: (GifSegmentAction, Int, String?) -> Unit) {
    fun label(value: String): Modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)
        .semantics { contentDescription = value }
    Text("Frame ${index + 1} of $count", Modifier.padding(start = 14.dp), color = EditorWhite, fontSize = 12.sp)
    Slider(value = index.toFloat(), valueRange = 0f..(count - 1).coerceAtLeast(1).toFloat(),
        enabled = enabled && count > 1, modifier = label("Scrub GIF frames"),
        onValueChange = { onSeek(it.roundToInt().coerceIn(0, count - 1)) })
    val track = clip.segments
    val selected = clip.schedule.segments?.getOrNull(index)
    val sourceTime = clip.schedule.times.getOrNull(index)
    val holds = (track?.items?.firstOrNull { it.id == selected }?.frameHolds ?: clip.frameHolds)?.items.orEmpty()
    val hold = holds.firstOrNull { it.sourceTimeMs == sourceTime }
    if (sourceTime != null && (hold != null || clip.endMs - clip.startMs >= GifVideoSegments.MIN_SPAN_MS)) {
        TextButton(enabled = enabled && canEditSettledFrame && (hold != null || holds.size < GifVideoFrameHolds.LIMIT),
            onClick = { onSegmentAction(GifSegmentAction.TOGGLE_FRAME_HOLD, index, selected) }) {
            Text(if (hold == null) "Hold frame +${GifVideoFrameHolds.DEFAULT_TICKS * 10} ms" else "Clear frame hold")
        }
    }
    if (clip.canDuplicateGifFrame || clip.canRemoveSourceFrame) key(clip, index) {
        val mounted = remember { AtomicBoolean() }
        DisposableEffect(mounted) {
            mounted.set(true)
            onDispose { mounted.set(false) }
        }
        GifOptions {
            if (clip.canDuplicateGifFrame) {
                TextButton(enabled = enabled && canEditSettledFrame, onClick = {
                    if (mounted.get()) onSourceFrameAction(GifSourceFrameAction.DUPLICATE, index)
                }) { Text("Duplicate frame") }
            }
            if (clip.canRemoveSourceFrame) {
                TextButton(enabled = enabled && canEditSettledFrame && count > 1, onClick = {
                    if (mounted.get() && count > 1) onSourceFrameAction(GifSourceFrameAction.REMOVE, index)
                }) { Text("Remove frame") }
                TextButton(enabled = enabled && canEditSettledFrame && index > 0, onClick = {
                    if (mounted.get() && index > 0) onSourceFrameAction(GifSourceFrameAction.MOVE_EARLIER, index)
                }) { Text("Move frame earlier") }
                TextButton(enabled = enabled && canEditSettledFrame && index < count - 1, onClick = {
                    if (mounted.get() && index < count - 1) onSourceFrameAction(GifSourceFrameAction.MOVE_LATER, index)
                }) { Text("Move frame later") }
            }
        }
    }
    if (track != null) {
        GifSegmentDeck(clip, track, index, enabled, canEditSegments, canEditSettledFrame, onSeek, onSegmentAction)
        return
    }
    Text("Trim  ${timeLabel(clip.startMs)} – ${timeLabel(clip.endMs)}", Modifier.padding(start = 14.dp),
        color = EditorWhite, fontSize = 12.sp)
    val maxSpan = GifVideoMath.maxTrimDurationMs(clip)
    if (maxSpan < clip.durationMs) {
        Text("Maximum trim at this frame rate: ${timeLabel(maxSpan)}",
            Modifier.padding(start = 14.dp), color = EditorMuted, fontSize = 12.sp)
    }
    RangeSlider(value = clip.startMs.toFloat()..clip.endMs.toFloat(),
        onValueChange = { range ->
            val movingEnd = range.start == clip.startMs.toFloat()
            val requested = if (movingEnd) range.endInclusive else range.start
            onTrim(requested.roundToLong(), movingEnd)
        }, onValueChangeFinished = onFinish, valueRange = 0f..clip.durationMs.toFloat(),
        enabled = enabled, modifier = label("Trim start and end"))
    val cursor = GifVideoMath.frameTimesMs(clip).getOrNull(index)
    val min = GifVideoSegments.MIN_SPAN_MS
    TextButton(enabled = enabled && canEditSegments && cursor != null &&
        cursor in (clip.startMs + min)..(clip.endMs - min),
        onClick = { onSegmentAction(GifSegmentAction.SPLIT, index, null) }) { Text("Split at playhead") }
}

@Composable
private fun GifSegmentDeck(
    clip: GifVideoClip, track: GifVideoSegments, frame: Int, available: Boolean, canEdit: Boolean,
    canTrim: Boolean, onSeek: (Int) -> Unit, onAction: (GifSegmentAction, Int, String?) -> Unit
) {
    val identities = clip.schedule.segments ?: return
    val id = identities.getOrNull(frame) ?: return
    val position = track.items.indexOfFirst { it.id == id }
    val active = track.items.getOrNull(position) ?: return
    val moment = GifVideoMath.frameTimesMs(clip)[frame]
    val min = GifVideoSegments.MIN_SPAN_MS
    GifOptions {
        track.items.forEachIndexed { index, segment ->
            DockChip("Segment " + (index + 1), segment.id == id, available) {
                identities.indexOf(segment.id).takeIf { it >= 0 }?.let(onSeek)
            }
        }
    }
    Text("Source " + timeLabel(active.startMs) + " – " + timeLabel(active.endMs), color = EditorMuted,
        fontSize = 12.sp, modifier = Modifier.padding(start = 14.dp))
    GifOptions {
        DockChip("Split at playhead", false,
            available && canEdit && track.items.size < GifVideoSegments.LIMIT &&
                moment in (active.startMs + min)..(active.endMs - min)) { onAction(GifSegmentAction.SPLIT, frame, id) }
        DockChip("Duplicate segment", false, available && canEdit && track.items.size < GifVideoSegments.LIMIT) {
            onAction(GifSegmentAction.DUPLICATE, frame, id)
        }
        DockChip("Earlier", false, available && canEdit && position > 0) { onAction(GifSegmentAction.EARLIER, frame, id) }
        DockChip("Later", false, available && canEdit && position < track.items.lastIndex) { onAction(GifSegmentAction.LATER, frame, id) }
        DockChip("Remove segment", false, available && canEdit && track.items.size > 1) { onAction(GifSegmentAction.REMOVE, frame, id) }
    }
    GifOptions {
        key(active, frame, moment) {
            val mountedTrim = remember { AtomicBoolean() }
            DisposableEffect(mountedTrim) {
                mountedTrim.set(true)
                onDispose { mountedTrim.set(false) }
            }
            fun trim(action: GifSegmentAction) {
                if (mountedTrim.get()) onAction(action, frame, id)
            }
            DockChip("Start segment here", false, canTrim && moment > active.startMs && active.endMs - moment >= min) {
                trim(GifSegmentAction.TRIM_START)
            }
            DockChip("End segment before here", false, canTrim && moment - active.startMs >= min) {
                trim(GifSegmentAction.TRIM_END)
            }
        }
    }
}
