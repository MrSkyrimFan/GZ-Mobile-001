package com.greenezone.gzphotoeditor.ui

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import androidx.activity.result.ActivityResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.AndroidUiDispatcher
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.GifDiagnosticKind
import com.greenezone.gzphotoeditor.editor.GifDiagnosticStage
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifEncoder
import com.greenezone.gzphotoeditor.editor.GifExportGuard
import com.greenezone.gzphotoeditor.editor.GifPreviewDiagnostics
import com.greenezone.gzphotoeditor.editor.GifStore
import com.greenezone.gzphotoeditor.editor.GifVideoMath
import com.greenezone.gzphotoeditor.editor.GifPhotoPixelPins
import com.greenezone.gzphotoeditor.editor.GifPhotoSource
import com.greenezone.gzphotoeditor.editor.GifVerifiedVideo
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.editor.NamedProjectRef
import com.greenezone.gzphotoeditor.editor.ProjectKind
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.VideoGifSource
import com.greenezone.gzphotoeditor.editor.ExportDocumentIdentity
import com.greenezone.gzphotoeditor.editor.copyVerifiedStagedImage
import com.greenezone.gzphotoeditor.editor.inspectExportDocument
import com.greenezone.gzphotoeditor.editor.regularExportFileKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.OutputStream
import android.util.Log
import com.greenezone.gzphotoeditor.editor.GifMath

internal data class PendingGifRecipe(
    val document: GifDocument,
    val savedName: String?,
    val savedProject: NamedProjectRef? = null
) {
    fun encode(): String = JSONObject().apply {
        put("document", GifStore.encode(document))
        if (savedName != null) put("savedName", savedName)
        savedProject?.let { project ->
            put("savedProject", JSONObject().apply {
                put("kind", project.kind.name)
                put("id", project.id)
                put("name", project.name)
                put("version", project.version)
            })
        }
    }.toString()

    companion object {
        fun decode(value: String): PendingGifRecipe? = try {
            val json = JSONObject(value)
            GifStore.decode(json.getString("document"))?.let { document ->
                val name = json.optString("savedName").takeIf { it.isNotBlank() }
                // The optional target must never make an otherwise usable captured
                // export unreadable. Name-only and malformed metadata stay detached.
                val project = runCatching {
                    json.optJSONObject("savedProject")?.let { target ->
                        NamedProjectRef(ProjectKind.valueOf(target.getString("kind")),
                            target.getString("id"), target.getString("name"), target.getString("version"))
                            .takeIf { it.kind == ProjectKind.GIF && it.name == name &&
                                java.util.UUID.fromString(it.id).toString() == it.id &&
                                Regex("[0-9a-f]{64}").matches(it.version) }
                    }
                }.getOrNull()
                PendingGifRecipe(document, name, project)
            }
        } catch (_: Exception) { null }
    }
}

@Composable
internal fun rememberGifExport(
    video: Boolean,
    nativeOwnerId: String,
    videoReaderOwner: Mutex? = null,
    onNotice: (String) -> Unit,
    onSaved: (Uri, GifDocument) -> Unit,
    initiallyShowRecovery: Boolean = true
): GifExportOperation {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latestNotice by rememberUpdatedState(onNotice)
    val latestSaved by rememberUpdatedState(onSaved)
    val preparation = LocalGifPreviewPreparation.current
    val operation = remember(context, video, videoReaderOwner, scope, preparation) {
        GifExportOperation(context, scope, video, videoReaderOwner,
            { latestNotice(it) }, { uri, document -> latestSaved(uri, document) },
            initiallyShowRecovery, nativeOwnerId, preparation)
    }
    LaunchedEffect(operation, nativeOwnerId, initiallyShowRecovery) {
        if (initiallyShowRecovery) operation.reconnectPreview(nativeOwnerId)
    }
    return operation
}

private const val GIF_RETRY_SETTINGS_GUIDANCE =
    "Retry export uses the saved settings. To reduce the size, discard this request, choose a smaller canvas and start a new export."

@Composable
internal fun GifExportRecovery(operation: GifExportOperation, showReview: Boolean = true) {
    val picking = operation.request?.takeUnless { it.reviewGifBeforeSaving }
    RecoverableExportPicker(picking, operation.launchId, operation::launched,
        operation::launchFailed, operation::receive)
    if (!showReview) return
    val stage = operation.stagedPreview
    if (stage != null) {
        StagedGifPreviewDialog(stage, onSave = { operation.savePreview(stage) },
            onClose = { operation.closePreview(stage) })
    }
    val request = operation.request
    if (stage == null && request != null && operation.recoveryOpen) {
        val recoverable = remember(request.id) { PendingGifRecipe.decode(request.recipe) != null }
        RecoverableExportDialog(request, operation::retry, operation::discard,
            onDismiss = { operation.recoveryOpen = false },
            unavailable = if (recoverable) null else "The previous GIF recipe could not be restored.",
            failure = if (!recoverable || operation.recoveryFailure?.endsWith(GIF_RETRY_SETTINGS_GUIDANCE) == true) {
                operation.recoveryFailure
            } else listOfNotNull(operation.recoveryFailure, GIF_RETRY_SETTINGS_GUIDANCE).joinToString("\n\n"))
    }
}

internal data class StagedGifPreview(val requestId: String, val file: File)

internal class GifExportOperation(
    private val context: Context,
    private val scope: CoroutineScope,
    private val video: Boolean,
    private val videoReaderOwner: Mutex?,
    private val onNotice: (String) -> Unit,
    private val onSaved: (Uri, GifDocument) -> Unit,
    initiallyShowRecovery: Boolean,
    initialOwnerId: String,
    private val preparation: GifPreviewPreparation
) {
    private val journal = PendingExportJournal(context.filesDir)
    private val stages = GifExportStages(context.cacheDir, journal)
    private val resolver = context.contentResolver
    private val recoveredVideoReaderOwner = videoReaderOwner ?: preparation.videoReaderOwner
    private var job: Job? = null
    private var ownedPreview by mutableStateOf<GifPreviewWork?>(null)
    private var diagnosticId: Long? = null
    private var cancellationRequested = false
    private var timing: GifExportTiming? = null
    private var publishingStart by mutableStateOf(false)
    private var startAcknowledgedAt: Long? = null
    var visibleCompletion by mutableStateOf(0L)
        private set
    var uiAcknowledgement by mutableStateOf(0L)
        private set

    var request by mutableStateOf(readRequest())
        private set
    var launchId by mutableStateOf<String?>(null)
        private set
    var stagedPreview by mutableStateOf(request?.takeIf {
        initiallyShowRecovery && (it.belongsTo(initialOwnerId) || !it.restoreNativeDraft)
    }?.let(::retainedPreview))
        private set
    var recoveryOpen by mutableStateOf(initiallyShowRecovery && request != null && stagedPreview == null &&
        request?.let { it.canPreparePrivatePreview() && it.belongsTo(initialOwnerId) } != true)
    var recoveryFailure by mutableStateOf<String?>(null)
        private set
    private var earlyProgress: VideoGifProgressView? = null
    private var requestedPaintAt: Long? = null
    private class StartProgress(val sequence: Long, val draw: CompletableDeferred<Unit> = CompletableDeferred())
    private var startProgress: StartProgress? = null
    private var firstProgressLayoutAt: Long? = null
    private var firstProgressDrawAt: Long? = null

    internal fun attachEarlyProgress(view: VideoGifProgressView) {
        earlyProgress = view
        view.bind(::noteStartProgressLayout) { noteStartProgressDraw("native") }
    }

    internal fun detachEarlyProgress(view: VideoGifProgressView) {
        if (earlyProgress === view) earlyProgress = null
    }

    internal fun finishEarlyProgress() {
        noteStartProgressLayout()
        noteStartProgressDraw("compose")
        val view = earlyProgress ?: return
        val request = requestedPaintAt
        if (view.visibility == android.view.View.VISIBLE) view.post {
            if (requestedPaintAt == request) view.render(false)
        }
    }

    private fun noteStartProgressLayout() {
        val start = requestedPaintAt ?: return
        if (firstProgressLayoutAt != null) return
        val now = System.nanoTime()
        firstProgressLayoutAt = now
        timing?.add("startProgressLayout", now - start)
    }

    private fun noteStartProgressDraw(source: String) {
        val start = requestedPaintAt ?: return
        if (firstProgressDrawAt != null) return
        val now = System.nanoTime()
        firstProgressDrawAt = now
        timing?.add("startProgressDraw", now - start)
        traceStartHandoff("progress-draw-$source")
        startProgress?.draw?.complete(Unit)
    }

    internal fun noteStartAcknowledgementEffect(sequence: Long) {
        traceStartHandoff("effect-entry", sequence)
    }

    internal suspend fun awaitAcknowledgementFrame(sequence: Long) {
        val operation = startProgress?.takeIf { it.sequence == sequence }
        if (operation == null) {
            withFrameNanos { }
            return
        }
        // A native or Compose draw can resume the waiter directly on the UI thread.
        // The next Android frame is independent of the editor's recomposition backlog.
        withContext(AndroidUiDispatcher.Main + Dispatchers.Main.immediate) {
            operation.draw.await()
            withFrameNanos { }
        }
    }

    internal fun noteStartAcknowledgementFrame(sequence: Long) {
        traceStartHandoff("frame-resumed", sequence)
    }

    private fun traceStartHandoff(phase: String, sequence: Long? = startProgress?.sequence) {
        if (sequence == null || sequence != startProgress?.sequence ||
            !Log.isLoggable("GzGifStartHandoff", Log.DEBUG)) return
        Log.d("GzGifStartHandoff",
            "operation=$sequence phase=$phase bootNanos=" + SystemClock.elapsedRealtimeNanos())
    }

    var active by mutableStateOf(stagedPreview != null)
        private set
    var committing by mutableStateOf(false)
        private set
    var videoFrameProgress by mutableFloatStateOf(0f)
        private set
    var progress by mutableStateOf(if (stagedPreview == null) "" else "Review GIF preview")
        private set
    val canCancel get() = !publishingStart && !committing && !cancellationRequested

    fun preparingPreviewForDeparture(ownerId: String): String? =
        ownedPreview?.request?.id?.takeIf {
            active && stagedPreview == null && ownedPreview?.result?.isActive == true &&
                canLeavePrivatePreview(ownerId, it)
        }

    fun canLeavePrivatePreview(ownerId: String, previewId: String): Boolean =
        canCancel && request?.let {
            it.id == previewId && it.belongsTo(ownerId) && it.canPreparePrivatePreview()
        } == true

    init {
        journal.reconcileGifStages(stages::reconcile)
    }

    // Export recovery owns its captured recipe independently of the current native route.
    private fun readRequest(): PendingExport? = journal.read(ExportWorkspace.GIF)

    suspend fun reconnectPreview(ownerId: String) {
        if (active || cancellationRequested) return
        val pending = request?.takeIf { it.canPreparePrivatePreview() && it.belongsTo(ownerId) } ?: return
        val current = withContext(Dispatchers.IO) { readRequest() }
        if (active || request != pending || cancellationRequested) return
        request = current
        if (current == null) {
            recoveryOpen = false
            return
        }
        val preview = retainedPreview(current)
        if (preview != null && current == pending) {
            showPreview(preview)
            return
        }
        val document = withContext(Dispatchers.IO) {
            current.takeIf { it == pending }?.verifiedPrivatePreviewDocument()
        }
        if (active || request != current || cancellationRequested) return
        if (document == null) {
            recoveryOpen = true
        } else {
            prepareOrChooseDestination(current, document)
        }
    }

    fun suppressNativeRestore(ownerId: String, privatePreviewId: String? = null): Boolean {
        val pending = request ?: return true
        if (!pending.belongsTo(ownerId)) return true
        if (cancellationRequested || active &&
            (privatePreviewId == null || !canLeavePrivatePreview(ownerId, privatePreviewId))
        ) return false
        return try {
            val suppressed = journal.suppressNativeRestore(pending, ownerId)
                ?: throw IOException("The retained GIF export changed. Try again.")
            request = suppressed
            true
        } catch (error: Exception) {
            onNotice("Could not discard these edits safely. " + error.message.orEmpty())
            false
        }
    }

    fun deleteUnavailableReason(ownerId: String): String? = when {
        publishingStart -> "Wait for the GIF request to open."
        committing -> "Wait for the GIF to finish copying to its destination."
        cancellationRequested -> "Wait for GIF preparation to stop."
        active && request?.let { (it.nativeOwnerId ?: it.id) == ownerId } != true ->
            "Finish or cancel the other GIF export first."
        else -> null
    }

    /** Settle owned work while retaining any completed stage and its export recipe. */
    suspend fun stopForNativeDelete(ownerId: String): Boolean {
        if (deleteUnavailableReason(ownerId) != null) return false
        val visible = request
        val owned = visible?.takeIf { (it.nativeOwnerId ?: it.id) == ownerId }
        if (owned == null) return true
        val wasActive = active
        stagedPreview = null
        cancellationRequested = true
        try {
            if (wasActive) {
                launchId = null
                awaitPreparationStop(requestPreparationStop())
            }
            request = withContext(Dispatchers.IO) {
                val current = readRequest()?.takeIf {
                    it.id == owned.id && (it.nativeOwnerId ?: it.id) == ownerId
                } ?: throw IOException("The retained GIF export changed.")
                val settled = when (current.phase) {
                    PendingExportPhase.PICKING, PendingExportPhase.PREPARING ->
                        journal.failed(current) ?: throw IOException("The GIF request could not be settled.")
                    else -> current
                }
                journal.suppressNativeRestore(settled, ownerId)
                    ?: throw IOException("Local GIF recovery could not be updated.")
            }
            launchId = null
            recoveryOpen = false
            return true
        } catch (canceled: CancellationException) {
            throw canceled
        } catch (_: Exception) {
            request = readRequest() ?: visible
            return false
        } finally {
            active = false
            cancellationRequested = false
        }
    }

    private fun retainedPreview(pending: PendingExport): StagedGifPreview? {
        if (!pending.reviewGifBeforeSaving || pending.phase != PendingExportPhase.PICKING) return null
        return stages.completedFile(pending)?.let { StagedGifPreview(pending.id, it) }
    }

    private fun showPreview(preview: StagedGifPreview) {
        recoveryOpen = false
        active = true
        progress = "Review GIF preview"
        stagedPreview = preview
    }

    fun showRetainedExport(): Boolean {
        val pending = request ?: return false
        if (active || cancellationRequested) return false
        val preview = retainedPreview(pending)
        if (preview == null) recoveryOpen = true else showPreview(preview)
        return true
    }

    fun start(recipe: PendingGifRecipe, operationId: Long? = null, nativeOwnerId: String? = null,
              previewEncoded: Boolean = false) {
        if (active || cancellationRequested || preparation.isRunning(context.filesDir)) return
        val requestedAt = System.nanoTime()
        requestedPaintAt = requestedAt
        startProgress = if (recipe.document.video != null && !previewEncoded) {
            StartProgress(uiAcknowledgement + 1)
        } else null
        traceStartHandoff("start-request")
        videoFrameProgress = 0f
        firstProgressLayoutAt = null
        firstProgressDrawAt = null
        diagnosticId = operationId
        timing = null
        startAcknowledgedAt = null
        publishingStart = true
        active = true
        progress = if (previewEncoded) "Preparing encoded preview…" else "Preparing GIF…"
        earlyProgress?.render(true, progress)
        onNotice("")
        uiAcknowledgement++
        job = scope.launch {
            val published = try {
                // Give visible progress a frame before opening the journal or starting the decoder.
                withFrameNanos { }
                val publicationStarted = System.nanoTime()
                withContext(Dispatchers.IO) {
                    val prior = readRequest()
                    if (prior != null) Triple(prior, false, 0L)
                    else {
                        val filename = if (recipe.document.video != null) "GZEditorPro.gif" else "GZEditorPro_Animation.gif"
                        val created = journal.begin(ExportWorkspace.GIF, "image/gif", filename,
                            recipe.encode(), nativeOwnerId = nativeOwnerId, reviewGifBeforeSaving = previewEncoded)
                        Triple(created, true, System.nanoTime() - publicationStarted)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                request = withContext(Dispatchers.IO) { readRequest() }
                active = false
                recoveryOpen = request != null
                onNotice("GIF export could not start. " + error.message.orEmpty())
                return@launch
            } finally {
                publishingStart = false
                if (job === coroutineContext[Job]) job = null
            }

            val (pending, created, publicationTime) = published
            request = pending
            if (!created) {
                active = false
                recoveryOpen = true
                return@launch
            }
            timing = GifExportTiming(pending.id, recipe.document, requestedAt).also { item ->
                item.add("requestPublication", publicationTime)
                firstProgressLayoutAt?.let { item.add("startProgressLayout", it - requestedAt) }
                firstProgressDrawAt?.let { item.add("startProgressDraw", it - requestedAt) }
                startAcknowledgedAt?.let { item.add("startUiAcknowledgement", it - requestedAt) }
            }
            prepareOrChooseDestination(pending, recipe.document)
        }
    }

    fun retry() {
        val requestedAt = System.nanoTime()
        val prior = request ?: return
        if (active || cancellationRequested || preparation.isRunning(context.filesDir)) return
        startProgress = null
        active = true
        // A verified journal publication has one commit point. Do not cancel the
        // old attempt during publication and accidentally leave its new ID outstanding.
        committing = true
        videoFrameProgress = 0f
        progress = "Preparing GIF retry…"
        recoveryFailure = null
        job = scope.launch(Dispatchers.Main.immediate) {
            val (next, document) = try {
                withContext(Dispatchers.IO) {
                    val recipe = requireNotNull(PendingGifRecipe.decode(prior.recipe)) {
                        "Saved GIF edits are unavailable."
                    }
                    journal.retry(prior) to recipe.document
                }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (error: Exception) {
                request = withContext(Dispatchers.IO) { readRequest() } ?: prior
                active = false
                recoveryOpen = true
                val message = "GIF export could not start a retry. ${error.message.orEmpty()}"
                recoveryFailure = message
                onNotice(message)
                return@launch
            } finally {
                committing = false
                if (job === coroutineContext[Job]) job = null
            }
            request = next
            timing = GifExportTiming(next.id, document, requestedAt)
            uiAcknowledgement++
            recoveryOpen = false
            prepareOrChooseDestination(next, document)
        }
    }

    private fun prepareOrChooseDestination(pending: PendingExport, document: GifDocument) {
        active = true
        onNotice("")
        trace(GifDiagnosticKind.EXPORT_STARTED, document)
        if (document.video == null && !pending.reviewGifBeforeSaving) {
            askDestination(pending)
            return
        }
        progress = if (pending.reviewGifBeforeSaving) "Preparing encoded preview…" else "Preparing GIF…"
        val queued = System.nanoTime()
        val owned = if (pending.canPreparePrivatePreview() && document.hasVerifiedGifOriginals()) {
            preparation.startOrJoin(context, pending, timing) ?: run {
                request = readRequest()
                active = false
                recoveryOpen = request != null
                onNotice("Wait for the current GIF preparation to stop.")
                return
            }
        } else null
        ownedPreview = owned
        job = scope.launch {
            val progressReader = owned?.let { work ->
                launch {
                    work.frames.collect { frame ->
                        frame?.let { (index, count) -> reportProgress(pending, index, count) }
                    }
                }
            }
            timing?.add("queue", System.nanoTime() - queued)
            try {
                val file = if (owned == null) prepareStage(pending, document) else owned.result.await().getOrThrow()
                trace(GifDiagnosticKind.EXPORT_STAGED, document)
                if (request?.id == pending.id && !cancellationRequested) {
                    if (pending.reviewGifBeforeSaving) {
                        showPreview(StagedGifPreview(pending.id, file))
                    } else askDestination(pending)
                }
            } catch (cancelled: CancellationException) {
                if (!currentCoroutineContext().isActive) throw cancelled
                // Another mount can stop the shared work while this observer stays mounted.
                if (!cancellationRequested && request?.id == pending.id) {
                    request = readRequest()
                    active = false
                    recoveryOpen = request != null
                }
            } catch (error: Exception) {
                fail(pending, error, alreadySettled = owned != null)
            } catch (error: OutOfMemoryError) {
                fail(pending, error, alreadySettled = owned != null)
            } finally {
                progressReader?.cancel()
                if (ownedPreview === owned) ownedPreview = null
                if (job === coroutineContext[Job]) job = null
            }
        }
    }

    fun savePreview(preview: StagedGifPreview) {
        val pending = request ?: return
        if (stagedPreview != preview || pending.id != preview.requestId || committing || cancellationRequested) return
        committing = true
        job = scope.launch {
            try {
                val ready = withContext(Dispatchers.IO) {
                    if (stages.completedFile(pending) != preview.file) {
                        throw IOException("The staged GIF is unavailable. Retry to prepare the preview again.")
                    }
                    journal.confirmGifPreview(pending) ?: throw IOException("The GIF preview changed. Try again.")
                }
                request = ready
                stagedPreview = null
                askDestination(ready)
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (error: Exception) {
                fail(pending, error)
            } finally {
                committing = false
                if (job === coroutineContext[Job]) job = null
            }
        }
    }

    fun closePreview(preview: StagedGifPreview) {
        if (stagedPreview == preview) cancel()
    }

    private fun askDestination(pending: PendingExport) {
        progress = "Choose where to save your GIF"
        timing?.takeIf { it.id == pending.id }?.let { item ->
            val requested = System.nanoTime()
            item.pickerRequestedAt = requested
            item.add("startToPickerRequest", requested - item.started)
        }
        launchId = pending.id
    }

    fun launched(id: String) {
        if (launchId == id) launchId = null
    }

    private fun canReceiveDestination(expected: PendingExport): Boolean =
        !cancellationRequested && request?.let {
            it.id == expected.id && it.phase == PendingExportPhase.PICKING && !it.reviewGifBeforeSaving
        } == true

    fun launchFailed(expected: PendingExport, error: Exception) {
        if (canReceiveDestination(expected)) fail(expected, error)
    }

    fun receive(expected: PendingExport, result: ActivityResult) {
        if (!canReceiveDestination(expected)) return
        timing?.takeIf { it.id == expected.id }?.let { item ->
            item.pickerRequestedAt?.let { item.add("pickerDwell", System.nanoTime() - it) }
            item.pickerRequestedAt = null
        }
        val destination = result.data?.data?.takeIf { result.resultCode == Activity.RESULT_OK }
        val claimed = try {
            if (destination == null) {
                if (result.resultCode == Activity.RESULT_OK) {
                    fail(expected, IOException("The picker did not return a destination."))
                    return
                }
                if (journal.cancelPicker(expected)) {
                    clearRequest(expected)
                    trace(GifDiagnosticKind.EXPORT_DESTINATION_CANCELLED)
                    onNotice("GIF export cancelled")
                }
                return
            }
            journal.claim(expected, destination) ?: return
        } catch (error: Exception) {
            fail(expected, error)
            return
        }
        request = claimed
        recoveryOpen = false
        active = true
        progress = if (video) "Saving GIF…" else "Encoding GIF on your phone…"
        val queued = System.nanoTime()
        job = scope.launch {
            timing?.add("queue", System.nanoTime() - queued)
            try {
                val doc = requireNotNull(PendingGifRecipe.decode(claimed.recipe)) {
                    "Saved GIF edits are unavailable."
                }.document
                val (chosen, original, previous) = withContext(Dispatchers.IO) {
                    val originalUris = (listOfNotNull(doc.video?.uri) + doc.frames).distinct()
                    val originals = originalUris.map { inspectExportDocument(resolver, Uri.parse(it)) }
                    val earlier = claimed.uncertainDestinations.map { inspectExportDocument(resolver, Uri.parse(it)) }
                    val target = inspectExportDocument(resolver, destination)
                    requireDistinctGifDestination(target, originals, earlier)
                    Triple(target, originals, earlier)
                }
                val staged = prepareStage(claimed, doc)
                committing = true
                progress = "Saving GIF…"
                withContext(Dispatchers.IO) {
                    val copy = currentCoroutineContext()
                    val transferAt = System.nanoTime()
                    copyVerifiedStagedImage(staged, openDestination = {
                        val measurement = timing
                        val writer = if (measurement != null) measurement.measure("providerOpen") {
                            resolver.openFileDescriptor(destination, "rw")
                        } else resolver.openFileDescriptor(destination, "rw")
                        val opened = writer ?: throw IOException("Choose Files or another destination that can verify the GIF.")
                        try {
                            val key = regularExportFileKey(opened)
                                ?: throw IOException("Choose a regular destination document to preserve your originals.")
                            val actual = chosen.copy(fileKey = key)
                            requireDistinctGifDestination(actual, original, previous)
                            if (chosen.fileKey != null && chosen.fileKey != key) {
                                throw IOException("The destination changed before it could be written.")
                            }
                            Os.lseek(opened.fileDescriptor, 0L, OsConstants.SEEK_SET)
                            journal.copying(claimed)
                            Os.ftruncate(opened.fileDescriptor, 0L)
                            val stream = ParcelFileDescriptor.AutoCloseOutputStream(opened)
                            measurement?.wrap(stream, "provider") ?: stream
                        } catch (error: Throwable) {
                            runCatching { opened.close() }.exceptionOrNull()?.let(error::addSuppressed)
                            throw error
                        }
                    }, openReadback = {
                        resolver.openInputStream(destination)
                    }, checkActive = { copy.ensureActive() })
                    timing?.add("copyTotal", System.nanoTime() - transferAt)
                    if (!journal.discard(claimed)) {
                        throw IOException("The GIF export request changed before its saved file could be acknowledged.")
                    }
                }
                clearRequest(claimed)
                trace(GifDiagnosticKind.EXPORT_COMPLETED, doc)
                timing?.completed = System.nanoTime()
                timing?.report("written")
                onSaved(destination, doc)
                visibleCompletion++
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                fail(claimed, error)
            } catch (error: OutOfMemoryError) {
                fail(claimed, error)
            } finally {
                if (job === coroutineContext[Job]) job = null
            }
        }
    }

    private fun requireDistinctGifDestination(
        destination: ExportDocumentIdentity,
        originals: List<ExportDocumentIdentity>,
        previous: List<ExportDocumentIdentity>
    ) {
        fun cannotDistinguish(source: ExportDocumentIdentity): Boolean =
            destination.aliases(source) || source.fileKey == null &&
                source.canonical.authority?.substringAfterLast('@').equals(
                    destination.canonical.authority?.substringAfterLast('@'), ignoreCase = true
                )
        if (previous.any(::cannotDistinguish)) {
            throw IOException("Choose a different destination. The earlier GIF export may be incomplete.")
        }
        if (originals.any(::cannotDistinguish)) {
            throw IOException("Choose a separate destination to keep the original. A new filename alone may not be enough.")
        }
    }

    private fun showStopping() {
        timing?.cancelRequested = System.nanoTime()
        startProgress = null
        uiAcknowledgement++
        progress = "Stopping GIF preparation…"
    }

    private fun requestPreparationStop(): Job? {
        showStopping()
        return (ownedPreview?.result ?: job).also { it?.cancel() }
    }

    private suspend fun awaitPreparationStop(stopping: Job?) {
        // Keep active ownership and staging files until the decoder releases them.
        stopping?.join()
        timing?.cancelRequested?.let { timing?.add("cancelWorkerStop", System.nanoTime() - it) }
        timing?.report("stopped")
    }

    fun cancel() {
        if (!canCancel) return
        val pending = request ?: return
        stagedPreview = null
        cancellationRequested = true
        val owned = ownedPreview
        if (owned != null && owned.request.id == pending.id) {
            showStopping()
            val stopping = preparation.cancel(context, owned)
            scope.launch {
                try {
                    val cleared = stopping.await()
                    awaitPreparationStop(owned.result)
                    if (cleared) {
                        clearRequest(pending)
                        trace(GifDiagnosticKind.EXPORT_CANCELLED)
                        onNotice("GIF export cancelled")
                    } else {
                        request = readRequest()
                        active = false
                        recoveryOpen = request != null
                        onNotice("The retained GIF export changed. Try again.")
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    cancellationRequested = false
                    fail(pending, error)
                } finally {
                    cancellationRequested = false
                }
            }
            return
        }
        val stopping = requestPreparationStop()
        scope.launch {
            awaitPreparationStop(stopping)
            if (request?.id != pending.id) return@launch
            try {
                if (!journal.discard(pending)) {
                    cancellationRequested = false
                    active = false
                    recoveryOpen = true
                    onNotice("GIF work stopped; resolve the retained export before starting another.")
                    return@launch
                }
                clearRequest(pending)
                trace(GifDiagnosticKind.EXPORT_CANCELLED)
                onNotice("GIF export cancelled")
            } catch (error: Exception) {
                cancellationRequested = false
                fail(pending, error)
            }
        }
    }

    fun discard() {
        if (active || cancellationRequested) return
        val pending = request ?: return
        try {
            if (journal.discard(pending)) clearRequest(pending)
        } catch (error: Exception) {
            onNotice("Could not discard the GIF export. ${error.message.orEmpty()}")
        }
    }

    private fun clearRequest(previous: PendingExport) {
        stages.delete(previous)
        request = null
        launchId = null
        stagedPreview = null
        recoveryOpen = false
        recoveryFailure = null
        committing = false
        active = false
        cancellationRequested = false
    }

    private fun fail(previous: PendingExport, error: Throwable, alreadySettled: Boolean = false) {
        if (request?.id != previous.id || cancellationRequested) return
        stagedPreview = null
        request = try {
            if (alreadySettled) readRequest() else journal.failed(previous) ?: readRequest()
        } catch (_: Exception) {
            readRequest()
        }
        timing?.report("failed")
        trace(GifDiagnosticKind.EXPORT_FAILED, error = error)
        val copyMayBeIncomplete = request?.phase == PendingExportPhase.DESTINATION_UNCERTAIN
        val explanation = when {
            copyMayBeIncomplete -> "The destination may contain an incomplete GIF. Retry with a new destination."
            error is OutOfMemoryError -> "Not enough memory to export. $GIF_RETRY_SETTINGS_GUIDANCE"
            else -> error.message.orEmpty()
        }
        recoveryFailure = "GIF export failed. $explanation"
        onNotice(requireNotNull(recoveryFailure))
        active = false
        committing = false
        launchId = null
        recoveryOpen = request != null
    }

    private suspend fun prepareStage(pending: PendingExport, document: GifDocument): File =
        withContext(Dispatchers.IO) {
            encodeGifStage(context, stages, pending, document, recoveredVideoReaderOwner, timing) { index, count ->
                scope.launch { reportProgress(pending, index, count) }
            }
        }

    private fun reportProgress(pending: PendingExport, index: Int, count: Int) {
        if (request?.id == pending.id && active && !committing && !cancellationRequested && stagedPreview == null) {
            videoFrameProgress = index.toFloat() / count
            progress = "Writing frame $index of $count…"
        }
    }

    fun acknowledgeVisibleState() {
        if (publishingStart) {
            startAcknowledgedAt = System.nanoTime()
            return
        }
        timing?.let { item ->
            val start = item.cancelRequested ?: item.started
            item.add(if (item.cancelRequested == null) "startUiAcknowledgement" else "cancelUiAcknowledgement", System.nanoTime() - start)
            if (item.cancelRequested != null) item.report("cancel-visible")
        }
    }

    fun acknowledgeCompletion() {
        timing?.let { item ->
            item.completed?.let { item.add("completionUi", System.nanoTime() - it) }
            item.completed = null
            item.report("visible")
        }
    }

    private fun trace(kind: GifDiagnosticKind, doc: GifDocument? = null, error: Throwable? = null) {
        diagnosticId?.let { id ->
            GifPreviewDiagnostics.record(id, stage = GifDiagnosticStage.G6_EXPORT, kind = kind,
                frameCount = doc?.video?.let(GifVideoMath::frameCount), failure = error)
        }
    }
}

private fun PendingExport.belongsTo(ownerId: String) = (nativeOwnerId ?: id) == ownerId

// Native draft disposition is independent of the immutable export recipe and stage.
private fun PendingExport.samePrivateWork(other: PendingExport) =
    copy(restoreNativeDraft = other.restoreNativeDraft) == other

private fun PendingExport.canPreparePrivatePreview(): Boolean =
    reviewGifBeforeSaving && phase == PendingExportPhase.PICKING && destination == null

private fun GifDocument.hasVerifiedGifOriginals(): Boolean =
    video?.let { it.fingerprint != null }
        ?: (photoTrack?.frames?.takeIf { it.isNotEmpty() }?.all { it.sourceIdentity != null } == true)

private fun PendingExport.verifiedPrivatePreviewDocument(): GifDocument? =
    if (canPreparePrivatePreview()) {
        PendingGifRecipe.decode(recipe)?.document?.takeIf { it.hasVerifiedGifOriginals() }
    } else null

internal class GifPreviewWork(
    val request: PendingExport,
    val frames: MutableStateFlow<Pair<Int, Int>?>,
    val result: Deferred<Result<File>>
)

internal val applicationGifPreviewPreparation = GifPreviewPreparation()
internal val LocalGifPreviewPreparation = staticCompositionLocalOf { applicationGifPreviewPreparation }

/** Main-thread ownership survives editor disposal. The journal is authoritative after process loss. */
internal class GifPreviewPreparation(private val encoderDispatcher: CoroutineDispatcher = Dispatchers.IO) {
    val videoReaderOwner = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val active = mutableMapOf<File, GifPreviewWork>()

    fun isRunning(filesDir: File): Boolean = active.containsKey(filesDir)

    fun resume(context: Context) {
        val app = context.applicationContext
        scope.launch {
            val pending = withContext(Dispatchers.IO) {
                val journal = PendingExportJournal(app.filesDir)
                journal.read(ExportWorkspace.GIF)?.takeIf {
                    it.canPreparePrivatePreview() &&
                        GifExportStages(app.cacheDir, journal).completedFile(it) == null &&
                        it.verifiedPrivatePreviewDocument() != null
                }
            } ?: return@launch
            startOrJoin(app, pending)
        }
    }

    fun startOrJoin(context: Context, pending: PendingExport, timing: GifExportTiming? = null): GifPreviewWork? {
        val filesDir = context.filesDir
        active[filesDir]?.let { running ->
            return running.takeIf { it.request.samePrivateWork(pending) }
        }
        val app = context.applicationContext
        val cacheDir = context.cacheDir
        val journal = PendingExportJournal(filesDir)
        val frames = MutableStateFlow<Pair<Int, Int>?>(null)
        val result = scope.async(start = CoroutineStart.LAZY) {
            try {
                Result.success(withContext(encoderDispatcher) {
                    if (journal.read(ExportWorkspace.GIF)?.samePrivateWork(pending) != true) {
                        throw IOException("The GIF preview request changed.")
                    }
                    val document = pending.verifiedPrivatePreviewDocument()
                        ?: throw IOException("The original media could not be verified for background preparation.")
                    encodeGifStage(app, GifExportStages(cacheDir, journal), pending, document,
                        videoReaderOwner, timing) { index, count -> frames.value = index to count }
                })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                settleFailure(journal, pending, error)
            } catch (error: OutOfMemoryError) {
                settleFailure(journal, pending, error)
            } finally {
                active.remove(filesDir)
            }
        }
        return GifPreviewWork(pending, frames, result).also {
            active[filesDir] = it
            result.start()
        }
    }

    fun cancel(context: Context, work: GifPreviewWork): Deferred<Boolean> {
        val journal = PendingExportJournal(context.filesDir)
        val stages = GifExportStages(context.cacheDir, journal)
        return scope.async {
            // Persist the stop before interrupting the worker so a relaunch cannot restart it.
            val retained = try {
                withContext(Dispatchers.IO) { journal.pauseGifPreview(work.request) }
            } finally {
                work.result.cancelAndJoin()
            }
            withContext(Dispatchers.IO) {
                if (retained == null || !journal.discard(retained)) return@withContext false
                stages.delete(retained)
                true
            }
        }
    }

    private suspend fun settleFailure(
        journal: PendingExportJournal, pending: PendingExport, error: Throwable
    ): Result<File> {
        withContext(Dispatchers.IO) {
            runCatching { journal.pauseGifPreview(pending) }.exceptionOrNull()?.let(error::addSuppressed)
        }
        return Result.failure(error)
    }
}

private suspend fun encodeGifStage(
    context: Context,
    stages: GifExportStages,
    pending: PendingExport,
    document: GifDocument,
    videoReaderOwner: Mutex,
    timing: GifExportTiming?,
    onProgress: (Int, Int) -> Unit
): File {
    val encode = currentCoroutineContext()
    return stages.prepare(pending, timing) { file ->
        val video = document.video
        if (video != null) {
            // Both passes of automatic shared color read the same immutable encoded source.
            val source = if (video.fingerprint != null || document.encodingPalette.sharedAdaptive) {
                val measurement = timing?.takeIf { it.id == pending.id }
                val verifyingAt = System.nanoTime()
                try {
                    GifVerifiedVideo.snapshot(context, Uri.parse(video.uri), video.isGif, video.fingerprint) {
                        encode.ensureActive()
                    }
                } finally {
                    measurement?.add("sourceVerification", System.nanoTime() - verifyingAt)
                }
            } else null
            try {
                val resolved = source?.let {
                    document.copy(video = video.copy(uri = it.uri.toString(), fingerprint = null))
                } ?: document
                val quota = GifExportGuard.maxTemporaryBytes(context.cacheDir.usableSpace)
                if (quota < GifExportGuard.MIN_EXPORT_BYTES) {
                    throw IOException("Not enough free storage to safely create a GIF. Free at least 72 MB.")
                }
                val waiting = System.nanoTime()
                videoReaderOwner.withLock {
                    timing?.add("mutexWait", System.nanoTime() - waiting)
                    val fileStream = file.outputStream()
                    val measured = timing?.wrap(fileStream, "stage") ?: fileStream
                    val writingAt = System.nanoTime()
                    GifExportGuard.limit(measured, quota).buffered(65_536).use { stream ->
                        VideoGifSource.write(context, resolved, stream, cancel = { encode.ensureActive() },
                            onProgress = { index, count ->
                                if (index == count || index % 8 == 0) {
                                    onProgress(index, count)
                                }
                            })
                    }
                    timing?.add("pipelineTotal", System.nanoTime() - writingAt)
                }
            } finally {
                source?.close()
            }
        } else {
            val fileStream = file.outputStream()
            val measured = timing?.wrap(fileStream, "stage") ?: fileStream
            val writingAt = System.nanoTime()
            val sourcePins = if (document.encodingPalette.sharedAdaptive) mutableMapOf<String, ProMaskSourceRef>()
                else null
            val pixelPins = GifPhotoPixelPins(document)
            measured.buffered(65_536).use { stream ->
                GifEncoder.write(stream, document, cancel = { encode.ensureActive() }) { index ->
                    val source = GifPhotoSource.decode(context, document, index,
                        document.size.maxEdge * 2, 1_100_000L, sourcePins) { encode.ensureActive() }
                    try {
                        pixelPins.check(document.frames[index], source) { encode.ensureActive() }
                        source
                    } catch (failure: Throwable) {
                        source.recycle()
                        throw failure
                    }
                }
            }
            timing?.add("pipelineTotal", System.nanoTime() - writingAt)
        }
    }
}

private class GifExportStages(cacheDirectory: File, private val journal: PendingExportJournal) {
    private val folder = File(cacheDirectory, "gz-gif-export").also { it.mkdirs() }
    private val owned = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.(gif|part)")

    private fun complete(request: PendingExport) = File(folder, request.stageKey + ".gif")
    private fun partial(request: PendingExport) = File(folder, request.id + ".part")
    private fun File.isCompleteStage() = isFile && length() > 0L

    fun completedFile(request: PendingExport): File? = complete(request).takeIf { it.isCompleteStage() }

    suspend fun prepare(request: PendingExport, timing: GifExportTiming?, encode: suspend (File) -> Unit): File {
        val completed = complete(request)
        if (completed.isCompleteStage()) {
            timing?.bytes = completed.length()
            return completed
        }
        val staged = partial(request)
        try {
            encode(staged)
            val encoder = currentCoroutineContext()
            val finalizing = System.nanoTime()
            journal.publishGifStage(request) {
                encoder.ensureActive()
                if (!completed.isCompleteStage() &&
                    (staged.length() == 0L || !staged.renameTo(completed))) {
                    throw IOException("Could not prepare the GIF for saving")
                }
            }
            timing?.add("stageFinalize", System.nanoTime() - finalizing)
            timing?.bytes = completed.length()
            return completed
        } finally {
            staged.delete()
        }
    }

    fun delete(request: PendingExport) {
        partial(request).delete()
        complete(request).delete()
    }

    fun reconcile(active: PendingExport?) {
        val retained = active?.let { setOf(complete(it).name, partial(it).name) }.orEmpty()
        folder.listFiles()?.forEach { file ->
            if (file.isFile && owned.matches(file.name) && file.name !in retained) file.delete()
        }
    }
}

/** One bounded operation record; no source URI/name, media payload, file path or network reporting. */
internal class GifExportTiming(val id: String, document: GifDocument, val started: Long) {
    var pickerRequestedAt: Long? = null
    var cancelRequested: Long? = null
    var completed: Long? = null
    var bytes = 0L
    private val dimensions = GifMath.dimensions(document)
    private val frames = GifMath.outputFrameCount(document)
    private val nanos = linkedMapOf<String, Long>()
    @Synchronized fun add(stage: String, elapsed: Long) {
        nanos[stage] = (nanos[stage] ?: 0L) + elapsed.coerceAtLeast(0)
    }
    fun <T> measure(stage: String, block: () -> T): T {
        val start = System.nanoTime()
        try { return block() } finally { add(stage, System.nanoTime() - start) }
    }
    fun wrap(destination: OutputStream, prefix: String): OutputStream = object : OutputStream() {
        override fun write(value: Int) = measure(prefix + "Write") { destination.write(value) }
        override fun write(buffer: ByteArray, offset: Int, length: Int) =
            measure(prefix + "Write") { destination.write(buffer, offset, length) }
        override fun flush() = measure(prefix + "Flush") { destination.flush() }
        override fun close() = measure(prefix + "Close") { destination.close() }
    }
    @Synchronized fun report(outcome: String) {
        fun duration(name: String) = nanos[name] ?: 0L
        val localIo = duration("stageWrite") + duration("stageFlush") + duration("stageClose")
        val providerIo = duration("providerOpen") + duration("providerWrite") +
            duration("providerFlush") + duration("providerClose")
        val fields = nanos.entries.joinToString(" ") { it.key + "Ms=" + it.value / 1_000_000 }
        Log.d("GzGifJobStage", "outcome=" + outcome + " frames=" + frames +
            " canvas=" + dimensions.first + "x" + dimensions.second + " bytes=" + bytes + " " + fields +
            " pipelineWithoutLocalIoMs=" + (duration("pipelineTotal") - localIo).coerceAtLeast(0) / 1_000_000 +
            " copyOtherMs=" + (duration("copyTotal") - providerIo).coerceAtLeast(0) / 1_000_000)
    }
}
