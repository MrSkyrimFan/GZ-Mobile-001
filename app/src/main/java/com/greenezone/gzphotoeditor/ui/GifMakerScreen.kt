package com.greenezone.gzphotoeditor.ui

import android.content.ContentResolver
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.key
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick as onAccessibilityClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.LocalGifStockPickerDiagnostics
import com.greenezone.gzphotoeditor.MainActivity
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.GifAspect
import com.greenezone.gzphotoeditor.editor.GifCaptionSchedule
import com.greenezone.gzphotoeditor.editor.GifCaptionStack
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifEncoder
import com.greenezone.gzphotoeditor.editor.GifFit
import com.greenezone.gzphotoeditor.editor.GifMath
import com.greenezone.gzphotoeditor.editor.adoptLinkedGifSources
import com.greenezone.gzphotoeditor.editor.GifSize
import com.greenezone.gzphotoeditor.editor.GifVideoClip
import com.greenezone.gzphotoeditor.editor.GifVideoFingerprint
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.GifVideoMath
import com.greenezone.gzphotoeditor.editor.GifStore
import com.greenezone.gzphotoeditor.editor.ProMaskSource
import com.greenezone.gzphotoeditor.editor.GifPhotoFrame
import com.greenezone.gzphotoeditor.editor.GifPhotoSource
import com.greenezone.gzphotoeditor.editor.GifPhotoTrack
import com.greenezone.gzphotoeditor.editor.GifPhotoDirection
import com.greenezone.gzphotoeditor.editor.NamedProjectRef
import com.greenezone.gzphotoeditor.editor.GifUndoStack
import com.greenezone.gzphotoeditor.editor.ImagePipeline
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

internal enum class GifTool(val label: String) {
    FRAMES("Photos"), TIMING("Timing"), SIZE("Canvas"), CAPTIONS("Captions"), OUTPUT("Output colors")
}

@Composable
private fun GifPhotoActionButton(
    mounted: AtomicBoolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) = key(mounted) {
    fun dispatch(): Boolean {
        if (!enabled || !mounted.get()) return false
        onClick()
        return true
    }

    // Bind the semantics action to this mounted frame instead of the button's latest onClick.
    val accessibility = if (enabled) Modifier.semantics { onAccessibilityClick { dispatch() } } else Modifier
    TextButton(onClick = { dispatch() }, enabled = enabled, modifier = modifier.then(accessibility), content = content)
}

internal const val GIF_SOURCE_CHECK_CANCELING = "Canceling source check…"
internal const val GIF_SOURCE_CHECK_CANCELED = "Source check canceled."

internal class GifSourceCheck(private val scope: CoroutineScope) {
    var job by mutableStateOf<Job?>(null)
        private set
    var cancelRequested by mutableStateOf(false)
        private set

    fun start(onSettled: (Boolean) -> Unit, check: suspend CoroutineScope.() -> Unit) {
        val worker = scope.launch(block = check)
        job = worker
        // The observer waits for the IO child and shares the composition lifetime.
        scope.launch {
            worker.join()
            if (job !== worker) return@launch
            val canceled = cancelRequested
            job = null
            cancelRequested = false
            onSettled(canceled)
        }
    }

    fun cancel(worker: Job? = job): Boolean {
        if (worker == null || worker !== job) return false
        if (!worker.isCompleted && !cancelRequested) {
            cancelRequested = true
            worker.cancel()
        }
        return true
    }
}

internal enum class GifWorkspaceRoute { VIDEO, PHOTOS }

internal data class GifDocumentIdentity(
    val ownerId: String = java.util.UUID.randomUUID().toString(),
    val entryDocument: GifDocument,
    val project: NamedProjectRef? = null,
    val savedDocument: GifDocument? = null,
    val videoRelinks: List<GifVideoRelink> = emptyList(),
    val photoRelinks: Map<String, GifPhotoRelink> = emptyMap()
) {
    init {
        require(videoRelinks.size <= MAX_VIDEO_RELINKS)
        val aliases = videoRelinks.flatMap { binding -> binding.replaced.map { binding.isGif to it } }
        require(aliases.size == aliases.toSet().size)
    }

    val baseline: GifDocument get() = savedDocument ?: entryDocument

    fun readable(document: GifDocument): GifDocument {
        val clip = document.video
        if (clip != null) {
            val rebound = resolveVideo(clip)
            return if (rebound == clip) document else document.copy(video = rebound)
        }
        val track = document.photoTrack ?: return document
        if (photoRelinks.isEmpty()) return document
        val frames = track.frames.map { photoRelinks[it.id]?.resolve(it) ?: it }
        return if (frames == track.frames) document else document.withPhotoTrack(GifPhotoTrack(frames))
    }

    private fun resolveVideo(clip: GifVideoClip): GifVideoClip =
        videoRelinks.firstOrNull { it.matches(clip) }?.resolve(clip) ?: clip

    fun rebindingVideo(current: GifDocument, next: GifVideoClip, retained: List<GifDocument>): GifDocumentIdentity {
        val before = checkNotNull(current.video)
        val fingerprint = checkNotNull(before.fingerprint)
        require(next.copy(uri = before.uri) == before)
        val existing = keepingCurrentLocators(current)
        val clips = retained.mapNotNull { it.video }
        fun matches(clip: GifVideoClip): Boolean =
            clip.uri == before.uri && clip.isGif == before.isGif &&
                (clip.fingerprint == null || clip.fingerprint == fingerprint)

        val previousUris = clips.mapNotNull { clip ->
            clip.uri.takeIf { matches(existing.resolveVideo(clip)) }
        }.toSet() + before.uri - next.uri
        val nextBinding = previousUris.takeIf { it.isNotEmpty() }?.let {
            GifVideoRelink(next.uri, fingerprint, before.isGif, it)
        }
        val retainedBindings = existing.videoRelinks.filterNot {
            it.uri == before.uri && it.isGif == before.isGif && it.fingerprint == fingerprint
        }
        val rebound = existing.copy(videoRelinks = retainedBindings + listOfNotNull(nextBinding))
        check(rebound.resolveVideo(next) == next && clips.all { clip ->
            val readable = existing.resolveVideo(clip)
            val expected = if (matches(readable)) readable.copy(uri = next.uri, fingerprint = fingerprint) else readable
            rebound.resolveVideo(clip) == expected
        }) { "This replacement would change another original needed by the GIF history." }
        return rebound
    }

    fun keepingCurrentLocators(document: GifDocument): GifDocumentIdentity {
        if (readable(document) == document) return this
        val retainedPhotos = photoRelinks.toMutableMap()
        document.photoTrack?.frames?.forEach { frame ->
            val binding = retainedPhotos[frame.id]
            if (binding != null && binding.resolve(frame) != frame) retainedPhotos.remove(frame.id)
        }
        val clip = document.video
        val retainedVideo = if (clip == null) videoRelinks else videoRelinks.mapNotNull { binding ->
            if (!binding.matches(clip)) binding
            else (binding.replaced - clip.uri).takeIf { it.isNotEmpty() }?.let { binding.copy(replaced = it) }
        }
        return copy(videoRelinks = retainedVideo, photoRelinks = retainedPhotos)
    }

    companion object {
        const val MAX_VIDEO_RELINKS = 64
    }
}

internal data class GifPhotoRelink(
    val uri: String,
    val source: ProMaskSourceRef,
    val replaced: Set<String>
) {
    init {
        require(uri.startsWith("content://") && uri.length in 11..4096 && uri !in replaced)
        require(replaced.isNotEmpty() && replaced.size <= 64 &&
            replaced.all { it.startsWith("content://") && it.length in 11..4096 })
    }

    fun resolve(frame: GifPhotoFrame): GifPhotoFrame {
        if (frame.uri !in replaced || (frame.sourceIdentity != null && frame.sourceIdentity != source)) return frame
        return frame.copy(uri = uri, sourceIdentity = source)
    }
}

internal data class GifVideoRelink(
    val uri: String,
    val fingerprint: GifVideoFingerprint,
    val isGif: Boolean,
    val replaced: Set<String>
) {
    init {
        require(uri.startsWith("content://") && uri.length <= 4096 && uri !in replaced)
        require(replaced.isNotEmpty() && replaced.size <= 64 &&
            replaced.all { it.startsWith("content://") && it.length <= 4096 })
    }

    fun matches(clip: GifVideoClip): Boolean =
        clip.uri in replaced && clip.isGif == isGif && (clip.fingerprint == null || clip.fingerprint == fingerprint)

    fun resolve(clip: GifVideoClip): GifVideoClip =
        if (matches(clip)) clip.copy(uri = uri, fingerprint = fingerprint) else clip
}

internal data class GifProjectSnapshot(
    val document: GifDocument,
    val savedName: String?,
    val route: GifWorkspaceRoute,
    val identity: GifDocumentIdentity? = null,
    val selectedPhotoId: String? = null
)

internal fun GifUndoStack<GifProjectSnapshot>.withoutSavedProject(name: String): GifUndoStack<GifProjectSnapshot> {
    fun detach(snapshot: GifProjectSnapshot): GifProjectSnapshot =
        if (snapshot.savedName == name) snapshot.copy(savedName = null,
            identity = snapshot.identity?.copy(project = null, savedDocument = null)) else snapshot
    return copy(undo = undo.map(::detach), redo = redo.map(::detach))
}

internal data class GifWorkspaceSession(
    val route: GifWorkspaceRoute? = null,
    val photoTool: GifTool = GifTool.FRAMES,
    val photoIndex: Int = 0,
    val history: GifUndoStack<GifProjectSnapshot> = GifUndoStack(),
    val savedName: String? = null,
    val videoTab: VideoGifTab = VideoGifTab.TIMELINE,
    val videoSeek: Int = 0,
    val videoPosition: Int = 0,
    val videoCollapsed: Boolean = false,
    val identity: GifDocumentIdentity? = null,
    val identities: Map<String, GifDocumentIdentity> = emptyMap(),
    val photoChromeVisible: Boolean = true,
    val videoChromeVisible: Boolean = true,
    val photoToolsExpanded: Boolean = true,
    val offerExportRecoveryOnEntry: Boolean = true,
    val contentRevision: Long = 0L,
    val videoCaptionTick: Long? = null,
    val photoCaptionTick: Long? = null
)

private data class GifPhotoPreviewRequest(
    val owner: WorkspaceOperationToken,
    val document: GifDocument,
    val index: Int,
    val appearance: GifCaptionStack?,
    val verificationRetry: Int
)

private data class GifPhotoPausedView(
    val owner: WorkspaceOperationToken,
    val document: GifDocument,
    val index: Int,
    val tick: Long?
)

/** Native save state is outside Undo: undoing an edit cannot undo a completed publication. */
internal class GifDocumentCustody(initial: GifDocument, session: GifWorkspaceSession) {
    var current by mutableStateOf(initial)
        private set
    var identity by mutableStateOf(session.identity ?: GifDocumentIdentity(entryDocument = initial))
        private set
    private var identities = session.identities + (identity.ownerId to identity)
    var revision by mutableStateOf(session.contentRevision)
        private set
    val dirty get() = current != identity.baseline
    val savedName get() = identity.project?.name
    fun token() = WorkspaceOperationToken(identity.ownerId, revision)
    fun matches(token: WorkspaceOperationToken) =
        token.ownerId == identity.ownerId && token.contentRevision == revision
    fun record(document: GifDocument) {
        if (current != document) { current = document; revision++ }
    }
    fun restore(snapshot: GifProjectSnapshot) {
        val next = snapshot.identity ?: GifDocumentIdentity(entryDocument = snapshot.document)
        identity = identities[next.ownerId] ?: next
        identities = identities + (identity.ownerId to identity)
        record(snapshot.document)
    }

    fun rebindVideo(next: GifVideoClip, history: GifUndoStack<GifProjectSnapshot>) {
        identity = identity.rebindingVideo(current, next, retainedDocuments(history))
        identities = identities + (identity.ownerId to identity)
    }

    fun rebindPhoto(before: GifPhotoFrame, next: GifDocument, history: GifUndoStack<GifProjectSnapshot>) {
        val newFrame = checkNotNull(next.photoTrack?.frames?.firstOrNull { it.id == before.id })
        val original = checkNotNull(before.sourceIdentity)
        require(newFrame.copy(uri = before.uri) == before)
        val retainedFrames = retainedDocuments(history).flatMap { it.photoTrack?.frames.orEmpty() }
        val retainedIds = retainedFrames.mapTo(HashSet()) { it.id }
        val existing = identity.photoRelinks.filterKeys { it in retainedIds }
        val currentBinding = identity.keepingCurrentLocators(current).photoRelinks[before.id]
        val previousUris = retainedFrames.asSequence().filter { it.id == before.id }.mapNotNull { frame ->
            val readable = currentBinding?.resolve(frame) ?: frame
            frame.uri.takeIf { readable.uri == before.uri &&
                (readable.sourceIdentity == null || readable.sourceIdentity == original) }
        }.toSet() + before.uri - newFrame.uri
        val bindings = if (previousUris.isEmpty()) existing - before.id
            else existing + (before.id to GifPhotoRelink(newFrame.uri, original, previousUris))
        identity = identity.copy(photoRelinks = bindings)
        identities = identities + (identity.ownerId to identity)
    }

    private fun retainedDocuments(history: GifUndoStack<GifProjectSnapshot>) =
        listOfNotNull(identity.entryDocument, identity.savedDocument) +
            (history.undo + history.redo).filter { it.identity?.ownerId == identity.ownerId }.map { it.document }

    fun discardSourceRelinks() {
        identity = identity.keepingCurrentLocators(identity.baseline)
        identities = identities + (identity.ownerId to identity)
    }

    fun fresh(document: GifDocument, project: NamedProjectRef? = null): GifDocumentIdentity =
        GifDocumentIdentity(entryDocument = document, project = project,
            savedDocument = document.takeIf { project != null })
    fun saved(token: WorkspaceOperationToken, project: NamedProjectRef, document: GifDocument): Boolean {
        val prior = identities[token.ownerId] ?: return false
        val updated = prior.copy(project = project, savedDocument = document)
        // Several native work owners may have opened the same named project.
        // Publication advances that project's baseline/version for all of them,
        // while preserving each owner's entry state and current editable content.
        identities = identities.mapValues { (owner, item) ->
            when {
                owner == updated.ownerId -> updated
                item.project?.id == project.id -> item.copy(project = project, savedDocument = document)
                else -> item
            }
        }
        identity = identities.getValue(identity.ownerId)
        return matches(token)
    }
    fun detach(name: String) {
        identities = identities.mapValues { (_, item) ->
            if (item.project?.name == name) item.copy(project = null, savedDocument = null) else item
        }
        identity = identities.getValue(identity.ownerId)
    }
    fun retain(session: GifWorkspaceSession, history: GifUndoStack<GifProjectSnapshot>): GifWorkspaceSession {
        val retainedIds = (history.undo + history.redo).mapNotNull { it.identity?.ownerId }.toSet() + identity.ownerId
        identities = identities.filterKeys { it in retainedIds }
        return session.copy(identity = identity, identities = identities, savedName = savedName,
            contentRevision = revision)
    }
}

internal fun GifDocument.resetGifEdits(): GifDocument? {
    val clip = video ?: return GifDocument(frames = frames).let { reset ->
        photoTrack?.let { track ->
            reset.withPhotoTrack(GifPhotoTrack(track.frames.map { it.copy(holdMs = reset.delayMs) }))
        } ?: reset
    }
    val sourceClip = clip.copy(startMs = 0, endMs = clip.durationMs, fps = 0,
        speedPercent = 100, reverse = false, pingPong = false, segments = null, frameHolds = null)
    if (!GifVideoMath.valid(sourceClip)) return null
    return GifDocument(video = sourceClip, forever = sourceClip.loopCount == 0,
        repeatCount = sourceClip.loopCount.takeIf { it > 0 })
}

internal class GifWorkDeletion(
    private val custody: GifDocumentCustody,
    private val export: GifExportOperation,
    private val recovery: GifRootRecoveryController? = null
) {
    var target by mutableStateOf<WorkspaceOperationToken?>(null)
        private set
    var working by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun request() {
        if (target != null || export.deleteUnavailableReason(custody.identity.ownerId) != null) return
        error = null
        target = custody.token()
    }

    fun cancel() {
        if (!working) target = null
    }

    suspend fun confirm(expected: WorkspaceOperationToken, onDeleted: () -> Unit) {
        if (working || target != expected) return
        if (!custody.matches(expected)) {
            error = "The GIF work changed. Cancel and choose Delete again."
            return
        }
        working = true
        try {
            val ready: suspend () -> Boolean = {
                export.stopForNativeDelete(expected.ownerId) && custody.matches(expected)
            }
            val canDelete = recovery?.retireForDelete(expected.ownerId, ready) ?: ready()
            when {
                !custody.matches(expected) -> error = "The GIF work changed. Cancel and choose Delete again."
                !canDelete -> error = export.deleteUnavailableReason(expected.ownerId)
                    ?: "Could not update local GIF recovery. Try Delete again."
                else -> {
                    target = null
                    onDeleted()
                }
            }
        } catch (canceled: CancellationException) { throw canceled }
        catch (_: Exception) {
            error = "Could not update local GIF recovery. Try Delete again."
        } finally {
            working = false
        }
    }
}

/** A replacement's discard stays provisional until its target is usable. */
internal class GifDepartureGate(private val custody: GifDocumentCustody) {
    private data class Request(
        val token: WorkspaceOperationToken,
        val action: () -> Unit,
        val privatePreviewId: String?,
        val discard: Boolean = false
    )
    private var request by mutableStateOf<Request?>(null)
    var dialogOpen by mutableStateOf(false)
        private set
    val pending get() = request != null
    val requestToken get() = request?.token
    val privatePreviewId get() = request?.privatePreviewId
    fun request(privatePreviewId: String? = null, action: () -> Unit) {
        if (request != null) return
        request = Request(custody.token(), action, privatePreviewId)
        if (custody.dirty) dialogOpen = true else action()
    }
    fun discard() {
        val prior = request ?: return
        request = prior.copy(discard = true)
        dialogOpen = false
        prior.action()
    }
    fun beginSave() { dialogOpen = false }
    fun saved(token: WorkspaceOperationToken) {
        val next = request ?: return
        if (next.token.operationId == token.operationId && custody.matches(token)) next.action()
        else cancel()
    }
    fun saveToken(): WorkspaceOperationToken = request?.token ?: custody.token()
    fun cancel() { request = null; dialogOpen = false }
    fun complete(discard: () -> Boolean, action: () -> Unit): Boolean {
        val pending = request ?: return false
        if (!custody.matches(pending.token)) { cancel(); return false }
        if (pending.discard && !discard()) { cancel(); return false }
        cancel()
        action()
        return true
    }
}

internal enum class GifMediaPickKind { VIDEO, GIF, PHOTOS, NEW_PHOTO_SEQUENCE, RELINK_PHOTO, RELINK_VIDEO, RELINK_GIF }
internal data class GifMediaPickRequest(
    val token: WorkspaceOperationToken, val kind: GifMediaPickKind, val photoId: String? = null
)

/** Validate the full sequence before the departure gate can discard or replace current work. */
internal suspend fun prepareGifPhotoSequence(resolver: ContentResolver, uris: List<Uri>): GifDocument =
    withContext(Dispatchers.IO) {
        require(uris.size in 2..GifMath.MAX_FRAMES) { "Choose 2–20 photos for the sequence." }
        val job = currentCoroutineContext()
        val frames = uris.mapIndexed { index, uri ->
            job.ensureActive()
            require(uri.scheme == "content") { "Choose photos from a readable media provider." }
            try {
                resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
                // The Android picker may supply a temporary read grant.
            }
            try {
                ImagePipeline.decode(resolver, uri, 160, 25_600L).recycle()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                throw IllegalArgumentException("Photo ${index + 1} could not be read. Your current work is unchanged.", failure)
            }
            uri.toString()
        }
        job.ensureActive()
        GifDocument(frames = frames).also { require(GifMath.valid(it)) }
    }

/** Each request has a distinct registry key, so a late old picker result cannot satisfy a newer request. */
@Composable
internal fun GifMediaPicker(request: GifMediaPickRequest?, onResult: (GifMediaPickRequest, List<Uri>) -> Unit) {
    if (request == null) return
    key(request.token.operationId) {
        val stockPhotoSequence = request.kind == GifMediaPickKind.NEW_PHOTO_SEQUENCE
        val activity = if (stockPhotoSequence) LocalActivity.current else null
        val diagnosticLookup = if (stockPhotoSequence) LocalGifStockPickerDiagnostics.current else null
        val observation = (activity as? MainActivity)?.gifStockPickerObservation
        val video = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) {
            onResult(request, listOfNotNull(it))
        }
        val gif = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
            onResult(request, listOfNotNull(it))
        }
        val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(GifMath.MAX_FRAMES)) {
            observation?.registered(request.token, it.size)
            onResult(request, it)
        }
        LaunchedEffect(request.token.operationId) {
            val diagnostics = diagnosticLookup?.invoke(activity)
            try {
                when (request.kind) {
                    GifMediaPickKind.VIDEO -> video.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                    GifMediaPickKind.GIF, GifMediaPickKind.RELINK_GIF -> gif.launch(arrayOf("image/gif"))
                    GifMediaPickKind.RELINK_VIDEO -> gif.launch(arrayOf("video/*"))
                    GifMediaPickKind.RELINK_PHOTO -> gif.launch(arrayOf("image/*"))
                    GifMediaPickKind.PHOTOS, GifMediaPickKind.NEW_PHOTO_SEQUENCE -> {
                        val input = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        val start = {
                            if (observation == null) photos.launch(input)
                            else observation.launch(request.token) { photos.launch(input) }
                        }
                        if (diagnostics == null) start()
                        else diagnostics.observer.observeLauncher(
                            request.token, diagnostics.activityBinding, observation === diagnostics.observer, start
                        )
                    }
                }
            } catch (failure: Exception) {
                diagnostics?.observer?.launcherCaught(failure)
                onResult(request, emptyList())
            }
        }
    }
}

@Composable
fun GifMakerScreen(
    document: GifDocument,
    onDocument: (GifDocument) -> Unit,
    onBack: () -> Unit,
    onSwitch: (WorkspaceMode) -> Unit
) {
    var session by remember { mutableStateOf(GifWorkspaceSession()) }
    GifMakerScreenContent(
        document = document,
        onDocument = onDocument,
        onBack = onBack,
        onSwitch = onSwitch,
        session = session,
        onSession = { session = it }
    )
}

@Composable
internal fun GifMakerScreenContent(
    document: GifDocument,
    onDocument: (GifDocument) -> Unit,
    onBack: () -> Unit,
    onSwitch: (WorkspaceMode) -> Unit,
    session: GifWorkspaceSession,
    onSession: (GifWorkspaceSession) -> Unit
) {
    val context = LocalContext.current
    val recovery = remember(context) { GifRootRecoveryController(context) }
    var generation by remember { mutableIntStateOf(0) }
    LaunchedEffect(recovery) { recovery.run() }
    key(generation) {
        GifMakerRouteContent(document, onDocument, onBack, onSwitch, session, onSession, recovery) { snapshot ->
            val capture = GifRootRecoveryStore.forMount(checkNotNull(snapshot.draft).capture)
            recovery.attach(snapshot)
            onDocument(capture.document)
            onSession(capture.session)
            generation++
        }
    }
}

@Composable
private fun GifMakerRouteContent(
    document: GifDocument,
    onDocument: (GifDocument) -> Unit,
    onBack: () -> Unit,
    onSwitch: (WorkspaceMode) -> Unit,
    session: GifWorkspaceSession,
    onSession: (GifWorkspaceSession) -> Unit,
    rootRecovery: GifRootRecoveryController,
    onRecoverRoot: (GifRootRecoveryStore.Snapshot) -> Unit
) {
    val context = LocalContext.current
    val recoveredExport = remember(context) {
        PendingExportJournal(context.filesDir).read(ExportWorkspace.GIF)?.takeIf { it.restoreNativeDraft }
    }
    val recovery = remember(recoveredExport) { recoveredExport?.let { PendingGifRecipe.decode(it.recipe) } }
    var restored by remember { mutableStateOf(recovery == null || session.route != null) }
    var pendingNativeHeld by remember { mutableStateOf(false) }
    if (!restored && recovery != null) {
        if (pendingNativeHeld) {
            AlertDialog(
                onDismissRequest = { restored = true },
                title = { Text("GIF edits need recovery") },
                text = { Text("Your previous export can be resumed separately. To review saved editing work, " +
                    "choose Recover GIF project in Options.") },
                confirmButton = {
                    TextButton(onClick = { restored = true }) { Text("Continue", color = EditorMint) }
                }
            )
        }
        LaunchedEffect(recovery) {
            val route = if (recovery.document.video == null) GifWorkspaceRoute.PHOTOS else GifWorkspaceRoute.VIDEO
            val pending = requireNotNull(recoveredExport)
            if (recovery.document.video?.fingerprint != null ||
                (recovery.document.video == null &&
                    recovery.document.photoTrack?.frames?.all { it.sourceIdentity != null } == true)
            ) {
                val native = try {
                    rootRecovery.restorePendingNative(pending.nativeOwnerId ?: pending.id, onRecoverRoot)
                } catch (canceled: CancellationException) {
                    throw canceled
                } catch (_: Exception) {
                    GifRootRecoveryController.PendingNativeRestore.HELD
                }
                when (native) {
                    GifRootRecoveryController.PendingNativeRestore.RESTORED -> return@LaunchedEffect
                    GifRootRecoveryController.PendingNativeRestore.HELD -> {
                        pendingNativeHeld = true
                        return@LaunchedEffect
                    }
                    GifRootRecoveryController.PendingNativeRestore.ABSENT -> Unit
                }
            }
            // A display name cannot identify a saved target. Only the exact
            // captured kind/UUID/name/version may restore its Update association.
            val named = recovery.savedProject?.let { expected ->
                withContext(Dispatchers.IO) {
                    GifStore.loadNamed(context, expected.name)?.takeIf { it.project == expected }
                }
            }
            val identity = GifDocumentIdentity(ownerId = pending.nativeOwnerId ?: pending.id,
                entryDocument = named?.content ?: GifDocument(),
                project = named?.project, savedDocument = named?.content)
            onDocument(recovery.document)
            onSession(session.copy(route = route, savedName = named?.project?.name,
                identity = identity, identities = mapOf(identity.ownerId to identity),
                videoCaptionTick = null, photoCaptionTick = null))
            restored = true
        }
        return
    }

    var photoSequenceOnly by remember {
        mutableStateOf(when (session.route) {
            GifWorkspaceRoute.PHOTOS -> true
            GifWorkspaceRoute.VIDEO -> false
            null -> document.frames.isNotEmpty() && document.video == null
        })
    }
    if (!photoSequenceOnly) {
        VideoGifScreenContent(
            document = document,
            onDocument = onDocument,
            onBack = onBack,
            onSwitch = onSwitch,
            onOpenLegacyPhotoProject = { saved ->
                onDocument(saved)
                photoSequenceOnly = true
            },
            session = session,
            onSession = onSession,
            rootRecovery = rootRecovery,
            onRecoverRoot = onRecoverRoot
        )
        return
    }

    val resolver = context.contentResolver
    val scope = rememberCoroutineScope()
    val videoReaders = LocalGifVideoReaders.current
    val videoReaderOwner = LocalGifPreviewPreparation.current.videoReaderOwner
    val custody = remember { GifDocumentCustody(document, session) }
    val photoViewOwner = remember(custody.identity.ownerId, custody.revision) { custody.token() }
    var tool by remember { mutableStateOf(session.photoTool) }
    var index by remember {
        mutableIntStateOf(session.photoIndex.coerceIn(
            0, document.frames.lastIndex.coerceAtLeast(0)
        ))
    }
    var playing by remember { mutableStateOf(false) }
    val recoveredPhotoView = remember {
        if (session.route == GifWorkspaceRoute.PHOTOS && session.identity?.ownerId == photoViewOwner.ownerId &&
            session.contentRevision == photoViewOwner.contentRevision && session.photoIndex == index &&
            document.photoTrack?.frames?.getOrNull(index)?.sourceIdentity != null) {
            val tick = session.photoCaptionTick?.takeIf {
                GifRootRecoveryStore.isNonDefaultPhotoCaptionTick(document, index, it)
            }
            GifPhotoPausedView(photoViewOwner, document, index, tick)
        } else null
    }
    var captionTick by remember(document, photoViewOwner) {
        mutableStateOf(recoveredPhotoView?.takeIf { it.owner === photoViewOwner }?.tick)
    }
    var acknowledgedPhotoView by remember { mutableStateOf(recoveredPhotoView) }
    var trimStartId by remember { mutableStateOf<String?>(null) }
    var photoPreview by remember { mutableStateOf<Pair<GifPhotoPreviewRequest, Bitmap>?>(null) }
    var photoVerificationRetry by remember { mutableIntStateOf(0) }
    var notice by remember { mutableStateOf("") }
    var lastSavedGif by remember { mutableStateOf<Uri?>(null) }
    var outputPreview by remember { mutableStateOf<Uri?>(null) }
    val gifExport = rememberGifExport(video = false, nativeOwnerId = custody.identity.ownerId,
        onNotice = { notice = it },
        onSaved = { destination, doc ->
            lastSavedGif = destination
            notice = "GIF exported · " + GifMath.outputFrameCount(doc) + " frames · no watermark"
        })
    LaunchedEffect(gifExport.uiAcknowledgement) {
        if (gifExport.uiAcknowledgement > 0) {
            withFrameNanos { }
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
    var history by remember { mutableStateOf(session.history) }
    val departure = remember { GifDepartureGate(custody) }
    val pickerActivity = LocalActivity.current
    val stockPickerDiagnosticLookup = LocalGifStockPickerDiagnostics.current
    val deletion = remember(custody, gifExport, rootRecovery) { GifWorkDeletion(custody, gifExport, rootRecovery) }
    val savedName = custody.savedName
    var saveCapture by remember { mutableStateOf<GifSaveCapture?>(null) }
    var menuExpanded by remember { mutableStateOf(false) }
    var chromeVisible by remember { mutableStateOf(session.photoChromeVisible) }
    var toolsExpanded by remember { mutableStateOf(session.photoToolsExpanded) }
    var toolsMenuOpen by remember { mutableStateOf(false) }
    var mediaPick by remember { mutableStateOf<GifMediaPickRequest?>(null) }
    var linkedTransfer by remember { mutableStateOf<LinkedGifFileTransfer?>(null) }
    var packageTransfer by remember { mutableStateOf<GifPackageTransfer?>(null) }
    var timingStart by remember { mutableStateOf<GifProjectSnapshot?>(null) }
    var timingLatest by remember { mutableStateOf<GifDocument?>(null) }
    var helpOpen by remember { mutableStateOf(false) }
    var projectsOpen by remember { mutableStateOf(false) }
    var openingProject by remember { mutableStateOf(false) }
    val sourceOpen = remember(scope) { GifSourceCheck(scope) }
    var photoSourceJob by remember { mutableStateOf<Job?>(null) }
    var recoveryReview by remember { mutableStateOf<WorkspaceOperationToken?>(null) }
    var savedNames by remember { mutableStateOf<List<String>>(emptyList()) }
    fun editingAvailable() = !openingProject && saveCapture == null && !departure.pending && recoveryReview == null &&
        mediaPick == null && linkedTransfer == null && packageTransfer == null && deletion.target == null && !deletion.working
    val enabled = !exporting && editingAvailable()
    fun photoDeckAvailable(expectedTool: GifTool) = tool == expectedTool && chromeVisible && toolsExpanded &&
        editingAvailable() && !gifExport.active && !(gifExport.recoveryOpen && gifExport.request != null) &&
        !menuExpanded && !toolsMenuOpen && !projectsOpen && !helpOpen && outputPreview == null

    val deleteUnavailable = when {
        document.frames.isEmpty() && history.undo.isEmpty() && history.redo.isEmpty() && savedName == null ->
            "No active GIF work to delete."
        !editingAvailable() -> "Wait for the current operation to finish."
        else -> gifExport.deleteUnavailableReason(custody.identity.ownerId)
    }

    fun snapshot(
        current: GifDocument = custody.current,
        name: String? = custody.savedName
    ) = GifProjectSnapshot(current, name,
        if (current.video == null) GifWorkspaceRoute.PHOTOS else GifWorkspaceRoute.VIDEO, custody.identity,
        selectedPhotoId = current.photoTrack?.frames?.getOrNull(index)?.id)

    fun settledPhotoView() = acknowledgedPhotoView?.takeIf {
        it.owner === photoViewOwner && custody.matches(it.owner) &&
            it.document === document && custody.current === it.document
    }

    fun previousRecoveryPhotoIndex(current: GifDocument): Int? {
        val previous = acknowledgedPhotoView?.takeIf { it.owner.ownerId == custody.identity.ownerId } ?: return null
        val photo = previous.document.photoTrack?.frames?.getOrNull(previous.index) ?: return null
        val identity = photo.sourceIdentity ?: return null
        return current.photoTrack?.frames?.indexOfFirst {
            it.id == photo.id && it.uri == photo.uri && it.sourceIdentity == identity
        }?.takeIf { it >= 0 }
    }

    fun capturePhotoSession(
        route: GifWorkspaceRoute = GifWorkspaceRoute.PHOTOS,
        forRecovery: Boolean = false
    ): GifWorkspaceSession {
        val view = settledPhotoView()?.takeIf {
            route == GifWorkspaceRoute.PHOTOS && (forRecovery || it.index == index)
        }
        // Keep edits independently of the render. Carry an older photo only when the exact frame
        // still exists in this owner, and retain a caption tick only for the exact rendered revision.
        val previousIndex = if (forRecovery && route == GifWorkspaceRoute.PHOTOS && view == null) {
            previousRecoveryPhotoIndex(custody.current)
        } else null
        return custody.retain(session.copy(
            route = route,
            photoTool = tool,
            photoIndex = view?.index ?: previousIndex ?: index.coerceIn(0, document.frames.lastIndex.coerceAtLeast(0)),
            videoCaptionTick = null,
            photoCaptionTick = view?.tick,
            history = history,
            savedName = custody.savedName,
            photoChromeVisible = chromeVisible,
            photoToolsExpanded = toolsExpanded
        ), history)
    }

    fun persistPhotoSession(route: GifWorkspaceRoute = GifWorkspaceRoute.PHOTOS) =
        onSession(capturePhotoSession(route))

    val verifiedPreviewRequested = document.photoTrack?.frames?.getOrNull(index)?.sourceIdentity != null
    val rootCheckpoint = if (enabled && timingStart == null && !playing && custody.revision > 0 &&
        custody.current.video == null && custody.current.photoTrack != null &&
        GifMath.validForRecovery(custody.current)) {
        GifRootRecoveryStore.Capture(custody.current, capturePhotoSession(forRecovery = true), custody.revision)
    } else null
    SideEffect { rootRecovery.offer(rootCheckpoint) }

    fun applySnapshot(next: GifProjectSnapshot) {
        timingStart = null
        timingLatest = null
        custody.restore(next)
        val restored = custody.current
        onDocument(restored)
        val frames = restored.photoTrack?.frames
        val selected = next.selectedPhotoId?.let { id -> frames?.indexOfFirst { it.id == id } } ?: -1
        index = selected.takeIf { it >= 0 } ?: index.coerceAtMost(restored.frames.lastIndex).coerceAtLeast(0)
        trimStartId = trimStartId?.takeIf { id -> frames?.any { it.id == id } == true }
        if (next.route == GifWorkspaceRoute.VIDEO) {
            playing = false
            persistPhotoSession(GifWorkspaceRoute.VIDEO)
            photoSequenceOnly = false
        }
    }

    fun commit(next: GifDocument, nextName: String? = custody.savedName,
               identity: GifDocumentIdentity = custody.identity) {
        val before = snapshot()
        if (identity.ownerId != before.identity?.ownerId) lastSavedGif = null
        val retainedPhoto = before.selectedPhotoId?.takeIf { id -> next.photoTrack?.frames?.any { it.id == id } == true }
        val updated = snapshot(next, nextName).let { it.copy(identity = identity,
            selectedPhotoId = retainedPhoto ?: it.selectedPhotoId) }
        history = history.checkpoint(before, updated)
        applySnapshot(updated)
    }

    fun restore(entry: Pair<GifProjectSnapshot, GifUndoStack<GifProjectSnapshot>>?) {
        if (entry == null) return
        playing = false
        history = entry.second
        applySnapshot(entry.first)
    }
    fun add(uris: List<Uri>) {
        val remaining = GifMath.MAX_FRAMES - document.frames.size
        if (remaining <= 0) { notice = "Twenty photos maximum."; return }
        val accepted = uris.take(remaining).map { uri ->
            try {
                resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
                // Some providers only grant temporary URI access.
            }
            uri.toString()
        }
        if (accepted.isNotEmpty()) {
            var next = document.copy(frames = document.frames + accepted)
            val track = document.photoTrack
            if (track != null) {
                val composed = accepted.fold<String, GifPhotoTrack?>(track) { before, uri ->
                    before?.append(java.util.UUID.randomUUID().toString(), uri, document.delayMs)
                }
                if (composed == null) {
                    notice = "The selected photos could not be added to this sequence."
                    return
                }
                next = document.withPhotoTrack(composed)
            }
            commit(next)
            val skipped = uris.size - accepted.size
            val addedLabel = if (accepted.size == 1) "photo" else "photos"
            val skippedLabel = if (skipped == 1) "photo" else "photos"
            notice = "Added " + accepted.size + " " + addedLabel +
                if (skipped > 0) " · skipped " + skipped + " " + skippedLabel + " (20 maximum)." else "."
        }
    }

    fun finishPhotoTiming() {
        timingStart?.let { start ->
            history = history.checkpoint(start, snapshot(timingLatest ?: document))
        }
        timingStart = null
        timingLatest = null
    }

    fun prepareLegacyPhotoTrack(): GifPhotoTrack? = try {
        GifPhotoTrack.fromLegacy(document.frames, document.delayMs) { java.util.UUID.randomUUID().toString() }
    } catch (_: IllegalArgumentException) {
        notice = "This sequence has a source that cannot be used for individual timing."
        null
    }

    fun adoptPhotoTrack() {
        if (!enabled || document.photoTrack != null || document.frames.size < 2 || custody.current !== document) return
        val track = prepareLegacyPhotoTrack() ?: return
        playing = false
        commit(document.withPhotoTrack(track))
    }

    fun verifyAllPhotoOriginals() {
        val captured = custody.current
        val track = captured.photoTrack ?: return
        if (!enabled || photoSourceJob != null || captured !== document ||
            track.frames.none { it.sourceIdentity == null }) return
        val authority = custody.token()
        playing = false
        finishPhotoTiming()
        openingProject = true
        notice = "Checking the original photos…"
        photoSourceJob = scope.launch {
            try {
                val verified = withContext(Dispatchers.IO) {
                    val operation = currentCoroutineContext()
                    val identities = track.frames.groupBy { it.uri }.mapValues { (path, frames) ->
                        val expected = frames.mapNotNull { it.sourceIdentity }.distinct()
                        check(expected.size <= 1) { "Different originals share the same source." }
                        val decoded = ProMaskSource.open(context, Uri.parse(path), 1, 1,
                            expected.singleOrNull()) { operation.ensureActive() }
                        try { decoded.source } finally { decoded.bitmap.recycle() }
                    }
                    GifPhotoTrack(track.frames.map { it.copy(sourceIdentity = identities.getValue(it.uri)) })
                }
                if (custody.matches(authority) && custody.current === captured) {
                    commit(captured.withPhotoTrack(verified))
                    notice = "Original photos verified"
                }
            } catch (canceled: CancellationException) { throw canceled }
            catch (_: Exception) {
                if (custody.matches(authority)) notice = "An original photo could not be verified. Your GIF is unchanged."
            } finally {
                openingProject = false
                photoSourceJob = null
            }
        }
    }

    val displayedPhotoOwner = custody.identity.ownerId
    val displayedPhotoRevision = custody.revision
    val displayedPhotoIndex = index
    fun canEditDisplayedPhoto() = enabled && photoDeckAvailable(GifTool.FRAMES) && timingStart == null &&
        custody.current === document && custody.identity.ownerId == displayedPhotoOwner &&
        custody.revision == displayedPhotoRevision && index == displayedPhotoIndex && index in document.frames.indices

    fun hasEditableLegacyPhoto() = document.photoTrack == null && index in document.frames.indices &&
        GifMath.validForRecovery(document)

    fun editCurrentPhoto(insert: Boolean = false, transform: (GifPhotoTrack, Int, String) -> GifPhotoTrack?) {
        if (!canEditDisplayedPhoto() || insert && document.frames.size >= GifMath.MAX_FRAMES) return
        val track = document.photoTrack ?: run {
            if (!insert || !hasEditableLegacyPhoto()) return
            prepareLegacyPhotoTrack() ?: return
        }
        val selected = track.frames.getOrNull(index) ?: return
        val next = transform(track, index, selected.id) ?: return
        if (next == track) return
        playing = false
        commit(document.withPhotoTrack(next))
    }

    fun trimDisplayedPhotos(expectedStart: String) {
        if (trimStartId != expectedStart || !canEditDisplayedPhoto()) return
        val track = document.photoTrack ?: return
        val first = track.frames.indexOfFirst { it.id == expectedStart }
        val selected = track.frames.getOrNull(index) ?: return
        if (first < 0) return
        val next = track.trim(expectedStart, selected.id)
        if (next == null) {
            notice = "Trim end is before Photo " + (first + 1) + ". Start kept at Photo " + (first + 1) + "."
            return
        }
        if (next == track) {
            notice = "This range already includes every photo. Trim start kept."
            return
        }
        val range = if (first == index) "Photo " + (first + 1)
            else "Photos " + (first + 1) + "–" + (index + 1)
        val count = next.frames.size
        playing = false
        commit(document.withPhotoTrack(next))
        trimStartId = null
        notice = "Kept " + range + " (" + count + (if (count == 1) " photo)." else " photos).")
    }

    fun moveDisplayedPhoto(offset: Int) {
        val destination = index + offset
        if (destination !in document.frames.indices) return
        if (document.photoTrack != null) {
            editCurrentPhoto { track, _, id -> track.moveTo(id, destination) }
        } else if (canEditDisplayedPhoto()) {
            playing = false
            commit(document.copy(frames = GifMath.move(document.frames, index, destination)))
            index = destination
        }
    }

    fun removeDisplayedPhoto() {
        if (document.photoTrack != null) {
            editCurrentPhoto { track, _, id -> track.remove(id) }
        } else if (canEditDisplayedPhoto()) {
            playing = false
            commit(document.copy(frames = document.frames.filterIndexed { i, _ -> i != index }))
        }
    }

    fun checkPhotoSource(request: WorkspaceOperationToken, uri: Uri, photoId: String?) {
        val captured = custody.current
        val track = try {
            captured.photoTrack ?: GifPhotoTrack.fromLegacy(captured.frames, captured.delayMs) {
                java.util.UUID.randomUUID().toString()
            }
        } catch (_: IllegalArgumentException) {
            notice = "This photo sequence has an unsupported source."
            return
        }
        val frame = if (photoId == null) track.frames.getOrNull(index) else track.frames.find { it.id == photoId }
        if (frame == null || !custody.matches(request) || photoSourceJob != null) return
        val expected = frame.sourceIdentity
        if (photoId != null && expected == null) return
        if (photoId == null && uri.toString() != frame.uri) return
        playing = false
        finishPhotoTiming()
        openingProject = true
        notice = if (expected == null) "Checking the original photo…" else "Checking the selected replacement…"
        photoSourceJob = scope.launch {
            try {
                val identity = withContext(Dispatchers.IO) {
                    val render = currentCoroutineContext()
                    GifPhotoSource.verify(context, uri, expected) { render.ensureActive() }
                }
                if (!custody.matches(request) || custody.current !== captured) return@launch
                val updated = track.withVerifiedSource(frame.id, uri.toString(), identity)
                    ?: error("The checked photo no longer matches this frame")
                if (updated != track) {
                    val next = captured.withPhotoTrack(updated)
                    if (photoId != null) custody.rebindPhoto(frame, next, history)
                    commit(next)
                    persistPhotoSession()
                } else if (photoPreview == null) {
                    // The same original can return at its existing locator without an authored edit.
                    photoVerificationRetry++
                }
                notice = if (expected == null) "Original photo verified."
                    else "Original photo relinked. Frame timing is kept."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notice = if (expected == null) "Could not verify the original photo. No edits changed."
                    else "This file could not be verified as the original photo. No edits changed."
            } catch (_: OutOfMemoryError) {
                notice = "There is not enough memory to check this photo. No edits changed."
            } finally {
                openingProject = false
                photoSourceJob = null
            }
        }
    }

    fun choosePhotoSource() {
        if (!canEditDisplayedPhoto() || !GifMath.validForRecovery(document)) return
        val uri = document.frames.getOrNull(index) ?: return
        val frame = document.photoTrack?.frames?.getOrNull(index)
        playing = false
        if (frame?.sourceIdentity != null) {
            mediaPick = GifMediaPickRequest(custody.token(), GifMediaPickKind.RELINK_PHOTO, frame.id)
        } else {
            checkPhotoSource(custody.token(), Uri.parse(uri), null)
        }
    }

    fun discardWorking(keepRecoveryCopy: Boolean = false, privatePreviewId: String? = null): Boolean {
        val owner = custody.identity.ownerId
        val allowed = if (keepRecoveryCopy) gifExport.suppressNativeRestore(owner, privatePreviewId)
            else rootRecovery.discard(owner) { gifExport.suppressNativeRestore(owner, privatePreviewId) }
        if (!allowed) {
            notice = "Could not update local GIF recovery. Your edits are still open."
            return false
        }
        custody.discardSourceRelinks()
        history = GifUndoStack()
        applySnapshot(snapshot(custody.identity.baseline))
        return true
    }
    fun beginSave(saveAs: Boolean = false) {
        val previewId = departure.privatePreviewId
        if (exporting && (previewId == null || !gifExport.canLeavePrivatePreview(custody.identity.ownerId, previewId))) return
        if (!GifMath.valid(custody.current) || openingProject || saveCapture != null) return
        playing = false
        finishPhotoTiming()
        saveCapture = GifSaveCapture(departure.saveToken(), custody.current, custody.identity.project, saveAs)
        departure.beginSave()
    }
    fun requestCommand(action: () -> Unit) {
        if (!enabled) return
        playing = false
        finishPhotoTiming()
        departure.request(action = action)
    }
    fun performRootRecoveryRequest(allowOlderCopy: Boolean = false) {
        playing = false
        finishPhotoTiming()
        departure.request {
            openingProject = true
            scope.launch {
                try {
                    rootRecovery.recover { saved ->
                        if (saved.draft == null) {
                            notice = if (rootRecovery.unableToKeep) "The current GIF could not be kept for recovery."
                                else "No complete GIF project to recover."
                        } else if (rootRecovery.unableToKeep && !allowOlderCopy) {
                            // A publication already in progress can fail after the command was chosen.
                            notice = "The latest recovery save failed. An older copy may be available. " +
                                "Choose Recover GIF project again to review it. Your GIF is still open."
                        } else departure.complete({ discardWorking(keepRecoveryCopy = true) }) { onRecoverRoot(saved) }
                    }
                } catch (canceled: CancellationException) { throw canceled }
                catch (_: Exception) {
                    notice = "Could not verify the recovery copy, a named project or an original source. Your GIF is still open."
                } finally {
                    openingProject = false
                    departure.cancel()
                }
            }
        }
    }
    fun recoverRoot() {
        if (!enabled) return
        playing = false
        finishPhotoTiming()
        if (rootRecovery.unableToKeep) recoveryReview = custody.token()
        else performRootRecoveryRequest()
    }

    fun startLinkedFile(action: LinkedGifVideoAction) {
        if (!enabled) return
        playing = false
        finishPhotoTiming()
        projectsOpen = false
        linkedTransfer = LinkedGifFileTransfer(custody.token(), action)
    }

    fun startPackageFile(action: GifPackageAction) {
        if (!enabled) return
        playing = false
        finishPhotoTiming()
        projectsOpen = false
        packageTransfer = GifPackageTransfer(custody.token(), action)
    }

    fun adoptProjectFile(expected: WorkspaceOperationToken, packaged: Boolean,
        load: suspend ((GifDocument) -> Boolean) -> Unit) {
        if (!custody.matches(expected) || openingProject || exporting) return
        departure.request {
            openingProject = true
            scope.launch {
                try {
                    load { next ->
                        custody.matches(expected) && departure.complete({ discardWorking() }) {
                            index = 0
                            commit(next, nextName = null, identity = GifDocumentIdentity(entryDocument = GifDocument()))
                            if (next.video == null) persistPhotoSession()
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
                    openingProject = false
                    departure.cancel()
                }
            }
        }
    }

    fun leave(action: () -> Unit) {
        departure.complete({ discardWorking() }) {
            playing = false
            persistPhotoSession()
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
                    playing = false
                    persistPhotoSession()
                    onBack()
                }
            }
        }
    }
    fun requestPhotoBack() {
        if (menuExpanded) { menuExpanded = false; return }
        if (toolsMenuOpen) { toolsMenuOpen = false; return }
        if (linkedTransfer != null || packageTransfer != null) return
        if (timingStart != null) { applySnapshot(requireNotNull(timingStart)); return }
        if (exporting) { notice = "Finish or cancel the GIF export before leaving."; return }
        if (sourceOpen.cancel()) return
        photoSourceJob?.let {
            it.cancel()
            notice = "Photo check canceled."
            return
        }
        requestCommand { leave(onBack) }
    }
    fun requestSwitch(mode: WorkspaceMode) {
        if (mode != WorkspaceMode.GIF) requestCommand { leave { onSwitch(mode) } }
    }
    BackHandler { requestPhotoBack() }
    fun importPhotos() {
        if (!enabled || mediaPick != null) return
        if (document.frames.size == GifMath.MAX_FRAMES) notice = "Maximum of 20 frames."
        else mediaPick = GifMediaPickRequest(custody.token(), GifMediaPickKind.PHOTOS)
    }
    fun openPhotoSequence(uris: List<Uri>) {
        openingProject = true
        scope.launch {
            try {
                val fresh = prepareGifPhotoSequence(resolver, uris)
                departure.complete({ discardWorking() }) {
                    commit(fresh, null, custody.fresh(fresh))
                    index = 0
                    notice = "Photo sequence opened · ${fresh.frames.size} frames"
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failed: Exception) { notice = failed.message ?: "Could not open this photo sequence." }
            catch (_: OutOfMemoryError) { notice = "There is not enough memory to open this photo sequence." }
            finally { openingProject = false; departure.cancel() }
        }
    }

    fun openSource(uri: Uri) {
        openingProject = true
        notice = ""
        sourceOpen.start(onSettled = { canceled ->
            openingProject = false
            departure.cancel()
            if (canceled) notice = GIF_SOURCE_CHECK_CANCELED
        }) {
            try {
                try { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                catch (_: SecurityException) { /* Some providers grant only session access. */ }
                val fresh = withContext(Dispatchers.IO) {
                    val loading = currentCoroutineContext()
                    videoReaderOwner.withLock {
                        openGifVideoInput(context, uri, videoReaders) { loading.ensureActive() }
                    }
                }
                departure.complete({ discardWorking() }) {
                    commit(fresh, null, custody.fresh(fresh))
                    persistPhotoSession(GifWorkspaceRoute.VIDEO)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                ensureActive()
                notice = "Could not open this source. " + failed.message.orEmpty()
            } catch (_: OutOfMemoryError) {
                ensureActive()
                notice = "There is not enough memory to open this source."
            }
        }
    }
    fun choosePhotoSequence() {
        val request = GifMediaPickRequest(departure.saveToken(), GifMediaPickKind.NEW_PHOTO_SEQUENCE)
        mediaPick = request
        stockPickerDiagnosticLookup?.invoke(pickerActivity)?.observer?.observeSubmission(request.token)
    }
    fun requestPhotoSequence() {
        val observer = stockPickerDiagnosticLookup?.invoke(pickerActivity)?.observer
        val previous = if (observer == null) null else departure.requestToken
        requestCommand(::choosePhotoSequence)
        observer?.observeDeparture(previous, departure.requestToken, enabled)
    }
    fun chooseVideo() { mediaPick = GifMediaPickRequest(departure.saveToken(), GifMediaPickKind.VIDEO) }
    fun chooseGif() { mediaPick = GifMediaPickRequest(departure.saveToken(), GifMediaPickKind.GIF) }
    fun openProjects() { savedNames = GifStore.names(context); projectsOpen = true }
    fun resetAllEdits() {
        if (!enabled || custody.current.frames.isEmpty()) return
        playing = false
        finishPhotoTiming()
        val next = custody.current.resetGifEdits()
        if (next != null && next != custody.current) commit(next)
    }

    fun deleteWork() {
        if (deleteUnavailable != null) return
        playing = false
        finishPhotoTiming()
        deletion.request()
    }

    fun finishDelete() {
        lastSavedGif = null
        outputPreview = null
        val empty = GifDocument()
        history = GifUndoStack()
        val fresh = GifProjectSnapshot(empty, null, GifWorkspaceRoute.VIDEO, custody.fresh(empty))
        custody.restore(fresh)
        mediaPick = null
        departure.cancel()
        onDocument(empty)
        onSession(custody.retain(GifWorkspaceSession(route = GifWorkspaceRoute.VIDEO,
            offerExportRecoveryOnEntry = false), history))
        photoSequenceOnly = false
    }

    fun startExport(previewEncoded: Boolean = false) {
        if (gifExport.showRetainedExport()) return
        if (!GifMath.valid(document)) {
            notice = "Choose at least two photos before exporting."
            return
        }
        playing = false
        gifExport.start(PendingGifRecipe(document, savedName, custody.identity.project),
            nativeOwnerId = custody.identity.ownerId, previewEncoded = previewEncoded)
    }

    val timed = remember(document) { document.captionSchedule() }
    val playbackPositions = remember(document.frames, document.photoTrack, document.photoDirection,
        document.photoSpeedPercent) {
        val track = document.photoTrack
        val plan = document.photoPlayback()
        if (track == null || plan == null) document.frames.indices.toList()
        else {
            val positions = track.frames.mapIndexed { position, item -> item.id to position }.toMap()
            plan.map { positions.getValue(it.frame.id) }
        }
    }
    val requestedCaptionTick = captionTick
    val displayedCue = timed?.let {
        if (requestedCaptionTick != null) it.partAt(requestedCaptionTick)?.appearance
        else {
            val firstOccurrence = playbackPositions.indexOf(index)
            if (firstOccurrence < 0) null else it.periodParts(firstOccurrence).first().appearance
        }
    }
    val previewIndex = index
    val previewRequest = remember(photoViewOwner, document, previewIndex, displayedCue, photoVerificationRetry) {
        GifPhotoPreviewRequest(photoViewOwner, document, previewIndex, displayedCue, photoVerificationRetry)
    }
    LaunchedEffect(previewRequest) {
        val (owner, requestedDocument, requestedIndex, appearance) = previewRequest
        if (requestedIndex !in requestedDocument.frames.indices) { photoPreview = null; return@LaunchedEffect }
        fun stillCurrent() = custody.matches(owner) && custody.current === requestedDocument && index == requestedIndex &&
            photoVerificationRetry == previewRequest.verificationRetry
        try {
            val frame = withContext(Dispatchers.Default) {
                val decoding = currentCoroutineContext()
                val source = GifPhotoSource.decode(context, requestedDocument, requestedIndex,
                    requestedDocument.size.maxEdge * 2, 1_100_000L) { decoding.ensureActive() }
                try {
                    GifEncoder.renderCaptionFrame(source, requestedDocument, appearance = appearance)
                } finally {
                    if (!source.isRecycled) source.recycle()
                }
            }
            if (stillCurrent()) photoPreview = previewRequest to frame else frame.recycle()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (stillCurrent()) {
                photoPreview = null
                playing = false
                val verified = requestedDocument.photoTrack?.frames?.getOrNull(requestedIndex)?.sourceIdentity != null
                notice = if (verified) "Photo ${requestedIndex + 1} unavailable. Relink its original source."
                    else "Photo ${requestedIndex + 1} unavailable. Remove or replace it."
            }
        }
    }
    LaunchedEffect(playing, document.frames, document.delayMs, document.forever,
        document.photoTrack, document.photoDirection, document.photoSpeedPercent, document.repeatCount, timed) {
        if (!playing || document.frames.size < 2) return@LaunchedEffect
        if (timed != null) {
            val selectedPart = captionTick?.let(timed::partAt)
                ?.takeIf { playbackPositions.getOrNull(it.sourceIndex) == index }
            var occurrence = selectedPart?.sourceIndex ?: playbackPositions.indexOf(index).coerceAtLeast(0)
            var firstPartTick = selectedPart?.start ?: 0L
            var remainingLoops = document.repeatCount ?: 0
            while (playing) {
                index = playbackPositions[occurrence]
                for (part in timed.periodParts(occurrence)) {
                    if (part.start < firstPartTick) continue
                    captionTick = part.start
                    delay(part.delay * 10L)
                }
                firstPartTick = 0L
                occurrence++
                if (occurrence == playbackPositions.size) {
                    if (document.forever || remainingLoops > 0) {
                        occurrence = 0
                        if (!document.forever) remainingLoops--
                    } else playing = false
                }
            }
            return@LaunchedEffect
        }
        val plan = document.photoPlayback()
        if (plan == null) {
            var remainingLoops = document.repeatCount ?: 0
            while (playing) {
                delay(GifCaptionSchedule.toTicks(document.delayMs) * 10L)
                if (index >= document.frames.lastIndex) {
                    if (document.forever || remainingLoops > 0) {
                        index = 0
                        if (!document.forever) remainingLoops--
                    } else playing = false
                } else index++
            }
        } else {
            val track = requireNotNull(document.photoTrack)
            val positions = track.frames.mapIndexed { position, frame -> frame.id to position }.toMap()
            val start = track.frames.getOrNull(index)?.id
            var occurrence = plan.indexOfFirst { it.frame.id == start }.coerceAtLeast(0)
            var outputTick = plan.take(occurrence).sumOf { it.delayCentiseconds.toLong() }
            var remainingLoops = document.repeatCount ?: 0
            while (playing) {
                val frame = plan[occurrence]
                index = positions.getValue(frame.frame.id)
                // Ping-pong can visit the same photo at more than one output time.
                captionTick = outputTick
                delay(frame.delayCentiseconds * 10L)
                outputTick += frame.delayCentiseconds
                occurrence++
                if (occurrence == plan.size) {
                    if (document.forever || remainingLoops > 0) {
                        occurrence = 0
                        outputTick = 0L
                        if (!document.forever) remainingLoops--
                    } else playing = false
                }
            }
        }
    }
    LaunchedEffect(notice) {
        if (notice.isNotBlank()) {
            delay(5500L)
            notice = ""
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xFF080B10)),
        contentAlignment = Alignment.Center) {
        val deckHeight = maxHeight * .38f
        val preview = photoPreview?.takeIf { it.first.owner.ownerId == photoViewOwner.ownerId }?.second
        if (preview != null) {
            Image(bitmap = preview.asImageBitmap(),
                contentDescription = "Animated GIF frame preview",
                modifier = Modifier.fillMaxSize()
                    .pointerInput(Unit) { detectTapGestures(onTap = { chromeVisible = !chromeVisible }) }
                    .semantics {
                        customActions = listOf(CustomAccessibilityAction("Show editing controls") {
                            chromeVisible = true; true
                        })
                    }, contentScale = ContentScale.Fit)
            if (!playing && verifiedPreviewRequested && photoPreview?.first === previewRequest) {
                SideEffect {
                    if (!playing && custody.matches(previewRequest.owner) &&
                        custody.current === previewRequest.document && index == previewRequest.index &&
                        captionTick == requestedCaptionTick && photoPreview?.first === previewRequest) {
                        val tick = requestedCaptionTick?.takeIf {
                            GifRootRecoveryStore.isNonDefaultPhotoCaptionTick(document, previewIndex, it)
                        }
                        acknowledgedPhotoView = GifPhotoPausedView(previewRequest.owner, previewRequest.document,
                            previewRequest.index, tick)
                    }
                }
            }
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Photo sequence", color = EditorWhite, fontSize = 26.sp,
                    fontWeight = FontWeight.Bold)
                Text("Use Options to add photos or open a source or saved project.", color = EditorMuted,
                    fontSize = 13.sp)
                Text("© 2026 Greenezone Software LLC", color = EditorMuted, fontSize = 12.sp)
            }
        }

        if (chromeVisible || document.frames.isEmpty()) Column(Modifier.align(Alignment.TopCenter).fillMaxWidth()
            .background(Color(0xEA121820)).windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
            EditorWorkspaceHeader(
                workspace = WorkspaceMode.GIF,
                commands = listOfNotNull(
                        WorkspaceCommand(WorkspaceCommandId.NEW, "New photo sequence", enabled) {
                            requestPhotoSequence()
                        },
                        WorkspaceCommand(WorkspaceCommandId.OPEN_MEDIA, "Open video…", enabled) { requestCommand(::chooseVideo) },
                        WorkspaceCommand(WorkspaceCommandId.OPEN_SECONDARY_MEDIA, "Open GIF…", enabled) { requestCommand(::chooseGif) },
                        WorkspaceCommand(WorkspaceCommandId.ADD_PHOTOS, "Add photos…",
                            enabled && document.frames.size < GifMath.MAX_FRAMES,
                            if (document.frames.size >= GifMath.MAX_FRAMES) "Twenty photos maximum." else null, ::importPhotos),
                    WorkspaceCommand(WorkspaceCommandId.OPEN_PROJECT, "Open project…", enabled,
                        if (enabled) null else "Finish the current operation first") { openProjects() },
                    WorkspaceCommand(WorkspaceCommandId.OPEN_EMBEDDED_GIF, "Open GIF package…", enabled) {
                        startPackageFile(GifPackageAction.Open)
                    },
                    WorkspaceCommand(WorkspaceCommandId.RECOVER_GIF, "Recover GIF project…", enabled,
                        onInvoke = ::recoverRoot),
                    WorkspaceCommand(WorkspaceCommandId.SAVE, "Save project", enabled && GifMath.valid(document),
                        if (!GifMath.valid(document)) "Choose at least two photos before saving" else null) { beginSave() },
                    WorkspaceCommand(WorkspaceCommandId.SAVE_AS, "Save project as…", enabled && GifMath.valid(document),
                        if (!GifMath.valid(document)) "Choose at least two photos before saving" else null) { beginSave(true) },
                    WorkspaceCommand(WorkspaceCommandId.EXPORT, "Export GIF…",
                        enabled && (GifMath.valid(document) || gifExport.request != null),
                        if (!GifMath.valid(document) && gifExport.request == null)
                            "Choose at least two photos before exporting." else null) { startExport() },
                    WorkspaceCommand(WorkspaceCommandId.EXPORT_ALTERNATE,
                        "Save linked GIF project…", enabled && GifMath.valid(document),
                        if (!GifMath.valid(document)) "Choose at least two photos before saving." else null) {
                            startLinkedFile(LinkedGifVideoAction.Save(custody.current))
                        },
                    WorkspaceCommand(WorkspaceCommandId.EXPORT_EMBEDDED_GIF, "Save GIF project with originals…",
                        enabled && GifMath.valid(document),
                        if (!GifMath.valid(document)) "Choose at least two photos before saving." else null) {
                        startPackageFile(GifPackageAction.Save(custody.current))
                    },
                    lastSavedGif?.let { uri ->
                        WorkspaceCommand(WorkspaceCommandId.PREVIEW_OUTPUT, "Preview saved GIF", enabled) {
                            playing = false
                            outputPreview = uri
                        }
                    },
                    WorkspaceCommand(WorkspaceCommandId.RESET, "Reset all edits", enabled && document.frames.isNotEmpty(),
                        if (document.frames.isEmpty()) "Add photos to reset edits." else null, ::resetAllEdits),
                    WorkspaceCommand(WorkspaceCommandId.DELETE, "Delete", deleteUnavailable == null,
                        deleteUnavailable, ::deleteWork),
                    WorkspaceCommand(WorkspaceCommandId.HELP, "Help") { playing = false; helpOpen = true }
                ),
                allowWhileBusy = if (deleteUnavailable == null) setOf(WorkspaceCommandId.DELETE) else emptySet(),
                canUndo = enabled && history.undo.isNotEmpty(), canRedo = enabled && history.redo.isNotEmpty(),
                onUndo = { restore(history.undo(snapshot())) }, onRedo = { restore(history.redo(snapshot())) },
                onChooseWorkspace = ::requestSwitch, menuExpanded = menuExpanded,
                onMenuExpandedChange = { menuExpanded = it }, enabled = enabled, onBack = ::requestPhotoBack)
            if (notice.isNotBlank()) Text(notice, color = EditorMuted, fontSize = 12.sp,
                modifier = Modifier.padding(start = 9.dp, bottom = 5.dp), maxLines = 2)
        }

        if (chromeVisible || document.frames.isEmpty()) {
            val hasPhotos = document.frames.isNotEmpty()
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(EditorSurface)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(
                    WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)),
                verticalArrangement = Arrangement.spacedBy(5.dp)) {
                if (hasPhotos) TextButton(enabled = enabled && document.frames.size >= 2,
                    onClick = { playing = !playing }, modifier = Modifier.padding(start = 6.dp)) {
                    Text(if (playing) "Pause" else "▶ Play", color = EditorMint)
                }
                if (hasPhotos && toolsExpanded) Column(Modifier.fillMaxWidth()
                    .heightIn(max = deckHeight).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(Modifier.horizontalScroll(rememberScrollState())
                        .padding(horizontal = 9.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        GifTool.entries.forEach { option ->
                            DockChip(option.label, tool == option, enabled = enabled) { tool = option }
                        }
                    }
                    when (tool) {
                        GifTool.FRAMES -> {
                            val photoActionsMounted = remember(displayedPhotoOwner, displayedPhotoRevision, displayedPhotoIndex) {
                                AtomicBoolean()
                            }
                            DisposableEffect(photoActionsMounted) {
                                photoActionsMounted.set(true)
                                onDispose { photoActionsMounted.set(false) }
                            }
                            Row(Modifier.horizontalScroll(rememberScrollState())
                                .padding(horizontal = 9.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                document.frames.forEachIndexed { n, _ ->
                                    DockChip("Photo " + (n + 1), n == index, enabled = enabled) {
                                        playing = false
                                        captionTick = null
                                        index = n
                                    }
                                }
                            }
                            Row(Modifier.horizontalScroll(rememberScrollState())
                                .padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                GifPhotoActionButton(photoActionsMounted, index > 0 && enabled,
                                    onClick = { moveDisplayedPhoto(-1) }) { Text("← Earlier", color = EditorWhite) }
                                GifPhotoActionButton(photoActionsMounted, index < document.frames.lastIndex && enabled,
                                    onClick = { moveDisplayedPhoto(1) }) { Text("Later →", color = EditorWhite) }
                                GifPhotoActionButton(photoActionsMounted, enabled, onClick = ::removeDisplayedPhoto) {
                                    Text("Remove photo", color = Color(0xFFFFA2A2))
                                }
                            }
                            val selectedFrame = document.photoTrack?.frames?.getOrNull(index)
                            if (index in document.frames.indices) {
                                GifPhotoActionButton(photoActionsMounted, enabled, onClick = ::choosePhotoSource,
                                    modifier = Modifier.padding(horizontal = 8.dp)) {
                                    Text(if (selectedFrame?.sourceIdentity == null) "Verify original photo"
                                        else "Relink original photo…")
                                }
                            }
                            if (document.photoTrack?.frames?.any { it.sourceIdentity == null } == true) {
                                TextButton(enabled = enabled, onClick = ::verifyAllPhotoOriginals,
                                    modifier = Modifier.padding(horizontal = 8.dp)) {
                                    Text("Verify all originals")
                                }
                            }
                            val selectedHold = selectedFrame?.holdMs ?: document.delayMs.takeIf { hasEditableLegacyPhoto() }
                            if (selectedHold != null) {
                                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    val canInsert = enabled && timingStart == null && document.frames.size < GifMath.MAX_FRAMES
                                    GifPhotoActionButton(photoActionsMounted, canInsert, onClick = {
                                        editCurrentPhoto(insert = true) { track, _, id ->
                                            track.duplicate(id, java.util.UUID.randomUUID().toString())
                                        }
                                    }) { Text("Duplicate photo") }
                                    GifPhotoActionButton(photoActionsMounted,
                                        canInsert && selectedHold >= 2 * GifPhotoTrack.MIN_HOLD_MS, onClick = {
                                            editCurrentPhoto(insert = true) { track, position, id ->
                                                track.splitHold(id, track.frames[position].holdMs / 2,
                                                    java.util.UUID.randomUUID().toString())
                                            }
                                        }) { Text("Split hold") }
                                    if (selectedFrame != null) {
                                        val displayedTrimStart = trimStartId
                                        GifPhotoActionButton(photoActionsMounted, enabled, onClick = {
                                            if (canEditDisplayedPhoto()) trimStartId = selectedFrame.id
                                        }) {
                                            Text(if (displayedTrimStart == selectedFrame.id) "Trim start set" else "Set trim start")
                                        }
                                        GifPhotoActionButton(photoActionsMounted, enabled && displayedTrimStart != null, onClick = {
                                            if (displayedTrimStart != null) trimDisplayedPhotos(displayedTrimStart)
                                        }) { Text("Keep through this photo") }
                                    }
                                }
                                val splitUnavailable = when {
                                    document.frames.size >= GifMath.MAX_FRAMES ->
                                        "Split hold needs a free photo slot (20 maximum)."
                                    selectedHold < 2 * GifPhotoTrack.MIN_HOLD_MS ->
                                        "Split hold needs at least 200 ms (two 100 ms photos)."
                                    else -> null
                                }
                                if (splitUnavailable != null) Text(splitUnavailable, color = EditorMuted,
                                    fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp))
                                val first = document.photoTrack?.frames?.indexOfFirst { it.id == trimStartId } ?: -1
                                if (first >= 0) {
                                    val range = when {
                                        index < first -> "Trim start: Photo " + (first + 1) +
                                            ". Choose Photo " + (first + 1) + " or later."
                                        index == first -> "Trim range: Photo " + (first + 1) + " only"
                                        else -> "Trim range: Photos " + (first + 1) + "–" + (index + 1) +
                                            " (" + (index - first + 1) + " photos)"
                                    }
                                    Text(range, color = EditorMuted, fontSize = 12.sp,
                                        modifier = Modifier.padding(horizontal = 16.dp))
                                }
                            }
                        }
                        GifTool.TIMING -> {
                            val track = document.photoTrack
                            val selectedFrame = track?.frames?.getOrNull(index)
                            if (track == null) TextButton(enabled = enabled && document.frames.size >= 2,
                                onClick = ::adoptPhotoTrack) { Text("Set individual holds") }
                            val hold = selectedFrame?.holdMs ?: document.delayMs
                            val label = if (selectedFrame == null) "Frame duration" else "Photo ${index + 1} hold"
                            Text("$label: $hold ms", color = EditorWhite,
                                modifier = Modifier.padding(start = 16.dp), fontSize = 13.sp)
                            Slider(value = hold.toFloat(), valueRange = 100f..1500f,
                                enabled = enabled,
                                onValueChange = { next ->
                                    if (timingStart == null) timingStart = snapshot()
                                    val current = custody.current
                                    val duration = (next.toInt() / 10) * 10
                                    val changed = if (selectedFrame == null) current.copy(delayMs = duration)
                                    else {
                                        val editedTrack = current.photoTrack?.withHold(selectedFrame.id, duration)
                                            ?: return@Slider
                                        current.withPhotoTrack(editedTrack)
                                    }
                                    timingLatest = changed
                                    custody.record(changed)
                                    onDocument(changed)
                                },
                                onValueChangeFinished = ::finishPhotoTiming,
                                modifier = Modifier.fillMaxWidth()
                                    .padding(horizontal = 14.dp)
                                    .semantics {
                                        contentDescription = "Photo GIF frame duration"
                                    })
                            if (track != null) {
                                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    GifPhotoDirection.entries.forEach { direction ->
                                        val directionLabel = when (direction) {
                                            GifPhotoDirection.FORWARD -> "Forward"
                                            GifPhotoDirection.REVERSE -> "Reverse"
                                            GifPhotoDirection.PING_PONG -> "Ping-pong"
                                            GifPhotoDirection.REVERSE_PING_PONG -> "Reverse ping-pong"
                                        }
                                        DockChip(directionLabel, direction == document.photoDirection, enabled) {
                                            if (custody.current === document) {
                                                playing = false
                                                commit(document.copy(photoDirection = direction))
                                            }
                                        }
                                    }
                                }
                                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    GifVideoMath.SPEEDS.forEach { speed ->
                                        DockChip("$speed%", speed == document.photoSpeedPercent, enabled) {
                                            if (custody.current === document) {
                                                playing = false
                                                commit(document.copy(photoSpeedPercent = speed))
                                            }
                                        }
                                    }
                                }
                            }
                            GifOptions {
                                GifLoopControls(document, enabled) { next ->
                                    if (custody.current === document && next != document) {
                                        playing = false
                                        finishPhotoTiming()
                                        if (custody.current === document) commit(next)
                                    }
                                }
                            }
                        }
                        GifTool.CAPTIONS -> {
                            val schedule = timed ?: remember(document) { document.captionSchedule(includeEmpty = true) }
                            val playhead = if (!playing && photoPreview?.first === previewRequest) {
                                schedule?.let {
                                    val inspected = captionTick?.let(it::partAt)
                                        ?.takeIf { part -> playbackPositions.getOrNull(part.sourceIndex) == previewIndex }
                                    inspected ?: it.previewPart(playbackPositions.indexOf(previewIndex))
                                }
                            } else null
                            val captionOwner = remember(custody.identity.ownerId, custody.revision) { custody.token() }
                            GifTimedCaptionDeck(document.timedCaptions, schedule?.duration ?: 0L,
                                enabled && document.frames.size >= 2, ownerId = captionOwner.ownerId,
                                playhead = playhead,
                                canCommit = {
                                    photoDeckAvailable(GifTool.CAPTIONS) && custody.matches(captionOwner) &&
                                        custody.current === document
                                },
                                onCommit = { next ->
                                    if (custody.matches(captionOwner) && custody.current === document) {
                                        playing = false
                                        finishPhotoTiming()
                                        if (custody.matches(captionOwner) && custody.current === document) {
                                            commit(document.copy(timedCaptions = next))
                                        }
                                    }
                                },
                                canInspectKey = { caption, key -> timed?.partForKey(caption, key) != null },
                                onInspect = { cue, key ->
                                    val selection = timed?.let {
                                        if (key == null) it.firstPartFor(cue.id) else it.partForKey(cue, key)
                                    }
                                    selection?.let { part ->
                                        playing = false
                                        captionTick = part.start
                                        index = playbackPositions[part.sourceIndex]
                                    }
                                })
                        }
                        GifTool.OUTPUT -> GifOutputColorDeck(document.encodingPalette, enabled && GifMath.valid(document),
                            onColors = { next -> commit(document.copy(encodingPalette = next)) },
                            onPreview = { startExport(previewEncoded = true) })
                        GifTool.SIZE -> {
                            Row(Modifier.horizontalScroll(rememberScrollState())
                                .padding(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                GifSize.entries.filter { it != GifSize.SOURCE }.forEach {
                                    DockChip(it.label, document.size == it, enabled = enabled) {
                                        commit(document.copy(size = it))
                                    }
                                }
                            }
                            Row(Modifier.horizontalScroll(rememberScrollState())
                                .padding(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                GifAspect.entries.filter { it != GifAspect.SOURCE }.forEach {
                                    DockChip(it.label, document.aspect == it, enabled = enabled) {
                                        commit(document.copy(aspect = it))
                                    }
                                }
                            }
                            Row(Modifier.horizontalScroll(rememberScrollState())
                                .padding(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                GifFit.entries.forEach {
                                    DockChip(it.label, document.fit == it, enabled = enabled) {
                                        commit(document.copy(fit = it))
                                    }
                                }
                            }
                        }

                    }
                }
                Box {
                    WorkspaceToolsBar(expanded = hasPhotos && toolsExpanded,
                        onOpenTools = { toolsMenuOpen = true },
                        onToggleExpanded = { toolsExpanded = !toolsExpanded },
                        target = if (hasPhotos) tool.label else "Add photos to edit",
                        enabled = enabled && hasPhotos)
                    DropdownMenu(expanded = toolsMenuOpen, onDismissRequest = { toolsMenuOpen = false }) {
                        GifTool.entries.forEach { choice ->
                            DropdownMenuItem(text = { Text(choice.label) }, onClick = {
                                tool = choice
                                toolsExpanded = true
                                toolsMenuOpen = false
                            })
                        }
                    }
                }
            }
        }
        if (!chromeVisible && document.frames.isNotEmpty() && notice == GIF_SOURCE_CHECK_CANCELED) {
            Text(notice, color = EditorWhite, modifier = Modifier.align(Alignment.TopCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                .background(EditorSurface).padding(9.dp)
                .semantics { liveRegion = LiveRegionMode.Polite })
        }
        sourceOpen.job?.let { checking ->
            Column(Modifier.align(Alignment.Center)
                .background(EditorSurface).padding(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = EditorMint)
                Text(if (sourceOpen.cancelRequested) GIF_SOURCE_CHECK_CANCELING else "Checking source…",
                    color = EditorWhite, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                TextButton(onClick = { sourceOpen.cancel(checking) }, enabled = !sourceOpen.cancelRequested) {
                    Text("Cancel source check", color = if (sourceOpen.cancelRequested) EditorMuted else EditorMint)
                }
            }
        }
        if (exporting) {
            Row(Modifier.align(Alignment.Center)
                .background(Color(0xDF20252E), RoundedCornerShape(14.dp))
                .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(color = EditorMint, modifier = Modifier.padding(end = 12.dp))
                Column {
                    Text(gifExport.progress.ifBlank { "Preparing GIF…" }, color = EditorWhite)
                    TextButton(onClick = gifExport::cancel, enabled = gifExport.canCancel) {
                        Text("Cancel export", color = EditorMint)
                    }
                    if (gifExport.preparingPreviewForDeparture(custody.identity.ownerId) != null && editingAvailable()) {
                        TextButton(onClick = ::leaveWhilePreparingPreview) {
                            Text("Continue in background", color = EditorMint)
                        }
                    }
                }
            }
        }
    }

    val pickerOwner = pickerActivity as? MainActivity
    GifMediaPicker(mediaPick) { expected, selected ->
        if (mediaPick?.token?.operationId == expected.token.operationId && custody.matches(expected.token)) {
            if (expected.kind == GifMediaPickKind.NEW_PHOTO_SEQUENCE) {
                pickerOwner?.gifStockPickerObservation?.owned(expected.token)
            }
            mediaPick = null
            when {
                expected.kind == GifMediaPickKind.PHOTOS -> add(selected)
                expected.kind == GifMediaPickKind.RELINK_PHOTO -> selected.singleOrNull()?.let {
                    checkPhotoSource(expected.token, it, expected.photoId)
                }
                expected.kind == GifMediaPickKind.RELINK_VIDEO || expected.kind == GifMediaPickKind.RELINK_GIF -> Unit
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
    recoveryReview?.let { expected ->
        fun dismissReview() {
            if (recoveryReview === expected) recoveryReview = null
        }
        AlertDialog(
            onDismissRequest = ::dismissReview,
            title = { Text("Recover an older copy?") },
            text = { Text("The latest recovery save failed. An older copy may be available. " +
                "Recovering it will replace your current work.") },
            confirmButton = {
                TextButton(onClick = {
                    if (recoveryReview === expected) {
                        recoveryReview = null
                        if (custody.matches(expected) && !gifExport.active && editingAvailable())
                            performRootRecoveryRequest(allowOlderCopy = true)
                        else notice = "Could not continue recovery for the current GIF. Your edits are still open."
                    }
                }) { Text("Continue") }
            },
            dismissButton = { TextButton(onClick = ::dismissReview) { Text("Cancel") } }
        )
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
    if (helpOpen) GifHelpDialog { helpOpen = false }
    if (departure.dialogOpen) WorkspaceDepartureDialog(
        message = if (departure.privatePreviewId != null) {
            "Save your project edits before leaving? The captured GIF preview will keep preparing."
        } else "Save the current photo GIF project before leaving these edits?",
        saveEnabled = GifMath.valid(custody.current),
        saveDisabledReason = if (GifMath.valid(custody.current)) null else "Choose at least two photos before saving",
        onSave = { beginSave() }, onDiscard = departure::discard, onCancel = departure::cancel)
    saveCapture?.let { capture ->
        GifProjectSaveDialog(capture, onSaved = { project ->
            val currentRevision = custody.saved(capture.token, project, capture.document)
            saveCapture = null
            persistPhotoSession()
            notice = "GIF project saved"
            if (currentRevision) departure.saved(capture.token)
            else { departure.cancel(); notice = "The captured project was saved; newer edits are still here." }
        }, onDismiss = { saveCapture = null; departure.cancel() })
    }
    if (projectsOpen) GifSavedProjectsDialog(
        names = savedNames,
        enabled = enabled,
        onOpen = { name ->
            projectsOpen = false
            requestCommand {
            openingProject = true
            scope.launch {
                try {
                    val saved = withContext(Dispatchers.IO) { GifStore.loadNamed(context, name) }
                    projectsOpen = false
                    if (saved == null) notice = "Could not read the saved project or its source file."
                    else departure.complete({ discardWorking() }) {
                        playing = false
                        index = 0
                        commit(saved.content, saved.project.name, custody.fresh(saved.content, saved.project))
                        persistPhotoSession(if (saved.content.video == null) GifWorkspaceRoute.PHOTOS else GifWorkspaceRoute.VIDEO)
                        notice = "GIF project opened"
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failed: Exception) { notice = "Could not open this GIF project. " + failed.message.orEmpty() }
                finally { openingProject = false; departure.cancel() }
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
                    finishPhotoTiming()
                    custody.detach(expected.project.name)
                    history = history.withoutSavedProject(expected.project.name)
                    savedNames = GifStore.names(context)
                    persistPhotoSession()
                }
            }
        },
        onDismiss = { projectsOpen = false; departure.cancel() },
        onOpenLinked = { startLinkedFile(LinkedGifVideoAction.Open) }
    )

}
