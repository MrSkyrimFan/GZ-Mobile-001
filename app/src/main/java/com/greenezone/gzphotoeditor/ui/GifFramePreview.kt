package com.greenezone.gzphotoeditor.ui

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditedVideoPreviewReader
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifEncoder
import com.greenezone.gzphotoeditor.editor.GifFrameReader
import com.greenezone.gzphotoeditor.editor.GifMath
import com.greenezone.gzphotoeditor.editor.GifPreviewClock
import com.greenezone.gzphotoeditor.editor.GifPreviewDiagnostics
import com.greenezone.gzphotoeditor.editor.GifDiagnosticKind
import com.greenezone.gzphotoeditor.editor.GifDiagnosticStage
import com.greenezone.gzphotoeditor.editor.GifPreviewRoute
import com.greenezone.gzphotoeditor.editor.GifVideoMath
import com.greenezone.gzphotoeditor.editor.ImagePipeline
import com.greenezone.gzphotoeditor.editor.afterBitmapCodecFailure
import com.greenezone.gzphotoeditor.editor.collectPausedGifFrameRequests
import com.greenezone.gzphotoeditor.editor.previewRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

private data class PreviewFrame(val index: Int, val bitmap: Bitmap)

// Recovery tests can hold a decoded still before it is installed without replacing the reader.
internal val LocalGifPausedFramePresentationGate = staticCompositionLocalOf<(suspend (Int) -> Unit)?> { null }

@Composable
internal fun GifFramePreview(
    document: GifDocument,
    operationId: Long,
    playing: Boolean,
    startFrame: Int,
    editedCodecFailed: AtomicBoolean,
    readerOwner: Mutex,
    onFrame: (Int) -> Unit = {},
    onEnd: (Int) -> Unit,
    onError: (String) -> Unit,
    modifier: Modifier = Modifier,
    inspectedCaptionTick: Long? = null,
    onPlaybackFrame: (Int, Long?) -> Unit = { frame, _ -> onFrame(frame) },
    onPausedFrameSettled: (Int, Long?) -> Unit = { _, _ -> }
) {
    val clip = document.video ?: return
    val context = LocalContext.current
    val videoReaders = LocalGifVideoReaders.current
    var shown by remember(operationId, clip.uri) { mutableStateOf<PreviewFrame?>(null) }
    val requestedFrame by rememberUpdatedState(startFrame)
    val captionPlan = remember(document) { document.captionSchedule() }
    val reportFrame by rememberUpdatedState(onPlaybackFrame)
    val reportPausedFrame by rememberUpdatedState(onPausedFrameSettled)
    val beforePausedPresentation = LocalGifPausedFramePresentationGate.current
    val reportEnd by rememberUpdatedState(onEnd)
    val reportError by rememberUpdatedState(onError)
    val cache = remember(document) {
        object : LruCache<Any, Bitmap>(12 * 1024 * 1024) {
            override fun sizeOf(key: Any, value: Bitmap) = value.allocationByteCount
        }
    }
    val reversePreviewWindow = remember(
        operationId, clip.uri, clip.startMs, clip.endMs, clip.reverse, clip.isGif,
        clip.width, clip.height, clip.displayWidth, clip.displayHeight, clip.sourceTimesMs
    ) {
        if (clip.reverse && !clip.isGif) EditedVideoPreviewReader.ReversePreviewWindow() else null
    }
    // A still from a different reverse range cannot supply its neighboring frames.
    val sourceCache = remember(operationId, clip.uri, clip.displayWidth, clip.displayHeight, reversePreviewWindow) {
        object : LruCache<Long, Bitmap>(4 * 1024 * 1024) {
            override fun sizeOf(key: Long, value: Bitmap) = value.allocationByteCount
        }
    }
    var nativeFailed by remember(operationId, clip.uri) { mutableStateOf(false) }
    var resumeFrom by remember(document, playing) { mutableStateOf<Int?>(null) }
    val generationCounter = remember(operationId) { AtomicLong() }
    val activeGeneration = remember(operationId) { AtomicLong() }
    val prepareReverseStill = !clip.pingPong && !playing && startFrame == 0 && reversePreviewWindow != null &&
        clip.sourceTimesMs.isNotEmpty()
    val generation = remember(operationId, clip.uri, document, playing, nativeFailed, prepareReverseStill,
        inspectedCaptionTick) {
        generationCounter.incrementAndGet()
    }
    val pausedRequests = remember(operationId, generation) { MutableStateFlow(startFrame) }
    // Publish the committed seek directly so a newer request survives a superseded still.
    SideEffect {
        if (!playing) pausedRequests.value = startFrame
    }
    val preferredRoute = remember(document, playing, nativeFailed, prepareReverseStill) {
        if (prepareReverseStill) GifPreviewRoute.BITMAP_CODEC
        else document.previewRoute(playing, nativeFailed)
    }
    val route = remember(operationId, generation) {
        preferredRoute.afterBitmapCodecFailure(editedCodecFailed.get())
    }
    DisposableEffect(operationId, generation) {
        activeGeneration.set(generation)
        onDispose {
            activeGeneration.compareAndSet(generation, 0L)
            GifPreviewDiagnostics.record(operationId, generation,
                GifDiagnosticStage.G7_LIFECYCLE, GifDiagnosticKind.PREVIEW_CLOSED, route)
        }
    }
    LaunchedEffect(operationId, generation, route) {
        GifPreviewDiagnostics.record(operationId, generation,
            if (playing) GifDiagnosticStage.G2_PLAY else GifDiagnosticStage.G4_SEEK,
            GifDiagnosticKind.PREVIEW_ROUTE_SELECTED, route)
    }
    if (route == GifPreviewRoute.NATIVE_SOURCE ||
            route == GifPreviewRoute.SCHEDULED_CODEC) {
        val frameCount = GifVideoMath.frameCount(clip)
        val continuousFrame: (Int) -> Unit = { frame ->
            if (activeGeneration.get() == generation) {
                GifPreviewDiagnostics.record(operationId, generation,
                    GifDiagnosticStage.G3_CONTINUOUS_PLAY, GifDiagnosticKind.FRAME_SETTLED,
                    route, frameIndex = frame, frameCount = frameCount)
                reportFrame(frame, null)
            } else {
                GifPreviewDiagnostics.record(operationId, generation,
                    GifDiagnosticStage.G3_CONTINUOUS_PLAY,
                    GifDiagnosticKind.STALE_FRAME_DISCARDED, route,
                    frameIndex = frame, frameCount = frameCount)
            }
        }
        val continuousEnd: (Int) -> Unit = { frame ->
            if (activeGeneration.get() == generation) {
                GifPreviewDiagnostics.record(operationId, generation,
                    GifDiagnosticStage.G3_CONTINUOUS_PLAY, GifDiagnosticKind.PLAYBACK_ENDED,
                    route, frameIndex = frame, frameCount = frameCount)
                reportEnd(frame)
            }
        }
        val fallback: (Int) -> Unit = { frame ->
            if (activeGeneration.get() == generation) {
                GifPreviewDiagnostics.record(operationId, generation,
                    GifDiagnosticStage.G2_PLAY, GifDiagnosticKind.FALLBACK_STARTED,
                    route, frameIndex = frame, frameCount = frameCount)
                resumeFrom = frame
                nativeFailed = true
            }
        }
        if (route == GifPreviewRoute.NATIVE_SOURCE) {
            NativeGifPlayback(clip, startFrame, document.loopCount,
                continuousFrame, continuousEnd, fallback, modifier)
        } else {
            ScheduledGifPlayback(clip, startFrame, document.loopCount,
                continuousFrame, continuousEnd, fallback, modifier)
        }
        return
    }
    LaunchedEffect(operationId, generation, document, playing) {
        try {
            // A continuous drag should only spend decoding time on the newest still.
            if (!playing) delay(32)
            withContext(Dispatchers.IO) {
                readerOwner.withLock {
                    val times = GifVideoMath.frameTimesMs(clip)
                    val (width, height) = GifMath.dimensions(document, maxEdge = 480)
                    val neutral = document.edits == EditDocument()
                    // Keep the export's exact grade cache within this owned preview effect.
                    val colors = ImagePipeline.GifColors.forGrade(document.edits.grade)
                    var reader: GifFrameReader? = null
                    // Reread after taking ownership in case the previous reader failed
                    // while this effect was queued behind it.
                    var bitmapRoute = route.afterBitmapCodecFailure(editedCodecFailed.get())
                    val playbackJob = currentCoroutineContext()
                    fun checkCurrent() {
                        playbackJob.ensureActive()
                        if (activeGeneration.get() != generation)
                            throw CancellationException("Superseded GIF preview generation")
                    }
                    fun openReader(): GifFrameReader {
                        bitmapRoute = bitmapRoute.afterBitmapCodecFailure(editedCodecFailed.get())
                        val opened = videoReaders.open(context, GifVideoReaderRequest(
                            clip, bitmapRoute, playing = playing,
                            allowScaledBatches = playing && preferredRoute == GifPreviewRoute.BITMAP_CODEC,
                            reversePreviewWindow = reversePreviewWindow), ::checkCurrent)
                        reader = opened
                        GifPreviewDiagnostics.record(operationId, generation,
                            GifDiagnosticStage.G7_LIFECYCLE, GifDiagnosticKind.READER_OPENED, bitmapRoute)
                        return opened
                    }
                    fun closeReader() {
                        val opened = reader ?: return
                        reader = null
                        try { opened.close() } finally {
                            GifPreviewDiagnostics.record(operationId, generation,
                                GifDiagnosticStage.G7_LIFECYCLE, GifDiagnosticKind.READER_CLOSED, bitmapRoute)
                        }
                    }
                    fun readFrame(time: Long): Bitmap {
                        checkCurrent()
                        return try {
                            (reader ?: openReader()).frame(time, 480)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            checkCurrent()
                            val fallback = when {
                                bitmapRoute == GifPreviewRoute.BITMAP_CODEC -> GifPreviewRoute.BITMAP_RETRIEVER
                                bitmapRoute == GifPreviewRoute.BITMAP_RETRIEVER && !editedCodecFailed.get() &&
                                    document.canTryFirstVideoCodec(playing, time) -> GifPreviewRoute.BITMAP_CODEC
                                else -> throw error
                            }
                            GifPreviewDiagnostics.record(operationId, generation,
                                GifDiagnosticStage.G2_PLAY, GifDiagnosticKind.FALLBACK_STARTED, bitmapRoute,
                                failure = error)
                            if (bitmapRoute == GifPreviewRoute.BITMAP_CODEC) editedCodecFailed.set(true)
                            closeReader()
                            bitmapRoute = fallback
                            GifPreviewDiagnostics.record(operationId, generation,
                                GifDiagnosticStage.G2_PLAY, GifDiagnosticKind.PREVIEW_ROUTE_SELECTED, bitmapRoute)
                            try {
                                openReader().frame(time, 480)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failed: Exception) {
                                if (fallback == GifPreviewRoute.BITMAP_CODEC) editedCodecFailed.set(true)
                                failed.addSuppressed(error)
                                throw failed
                            }
                        }
                    }
                    try {
                        suspend fun decode(
                            index: Int, warmDecoder: Boolean = false, atTick: Long? = inspectedCaptionTick
                        ): PreviewFrame {
                            checkCurrent()
                            val startedAt = System.nanoTime()
                            val cue = captionPlan?.let { timeline ->
                                if (atTick == null) timeline.periodParts(index).first().appearance
                                else timeline.partAt(atTick)?.takeIf { it.sourceIndex == index }?.appearance
                            }
                            val key: Any = if (cue == null) index else index to cue
                            val cached = if (warmDecoder) null else cache.get(key)
                            if (cached != null) {
                                if (activeGeneration.get() != generation) {
                                    GifPreviewDiagnostics.record(operationId, generation,
                                        if (playing) GifDiagnosticStage.G3_CONTINUOUS_PLAY
                                        else GifDiagnosticStage.G4_SEEK,
                                        GifDiagnosticKind.STALE_FRAME_DISCARDED, bitmapRoute,
                                        frameIndex = index, frameCount = times.size)
                                    throw CancellationException("Superseded GIF preview generation")
                                }
                                GifPreviewDiagnostics.record(operationId, generation,
                                    if (playing) GifDiagnosticStage.G3_CONTINUOUS_PLAY
                                    else GifDiagnosticStage.G4_SEEK,
                                    GifDiagnosticKind.FRAME_SETTLED, bitmapRoute,
                                    frameIndex = index, frameCount = times.size,
                                    latencyNanos = System.nanoTime() - startedAt)
                                return PreviewFrame(index, cached)
                            }
                            val time = times[index]
                            // A grade slider edits the same source sample. Reuse the decoded
                            // still instead of reopening/seeking the video on every move.
                            val reusable = !playing
                            val source = (if (reusable) sourceCache.get(time) else null) ?: readFrame(time).also {
                                try { checkCurrent() } catch (cancelled: CancellationException) {
                                    it.recycle()
                                    throw cancelled
                                }
                                if (reusable) sourceCache.put(time, it)
                            }
                            val result = if (neutral && cue == null && source.width == width && source.height == height) source
                                else try {
                                    GifEncoder.renderCaptionFrame(source, document, maxEdge = 480,
                                        cancel = ::checkCurrent, appearance = cue, colors = colors)
                                } finally {
                                    if (!reusable) source.recycle()
                                }
                            if (activeGeneration.get() != generation) {
                                if ((!reusable || result !== source) && !result.isRecycled) result.recycle()
                                GifPreviewDiagnostics.record(operationId, generation,
                                    if (playing) GifDiagnosticStage.G3_CONTINUOUS_PLAY
                                    else GifDiagnosticStage.G4_SEEK,
                                    GifDiagnosticKind.STALE_FRAME_DISCARDED, bitmapRoute,
                                    frameIndex = index, frameCount = times.size)
                                throw CancellationException("Superseded GIF preview generation")
                            }
                            cache.put(key, result)
                            GifPreviewDiagnostics.record(operationId, generation,
                                if (playing) GifDiagnosticStage.G3_CONTINUOUS_PLAY
                                else GifDiagnosticStage.G4_SEEK,
                                GifDiagnosticKind.FRAME_SETTLED, bitmapRoute,
                                frameIndex = index, frameCount = times.size,
                                latencyNanos = System.nanoTime() - startedAt)
                            return PreviewFrame(index, result)
                        }
                        if (!playing) {
                            pausedRequests.collectPausedGifFrameRequests(
                                decode = { request -> decode(request.coerceIn(times.indices)) },
                                closeReader = ::closeReader,
                                onFailure = { request, error ->
                                    withContext(Dispatchers.Main.immediate) {
                                        if (requestedFrame == request && activeGeneration.get() == generation) {
                                            GifPreviewDiagnostics.record(operationId, generation,
                                                GifDiagnosticStage.G4_SEEK, GifDiagnosticKind.PREVIEW_FAILED,
                                                bitmapRoute, failure = error)
                                            shown = null
                                            reportError(error.message ?: "Cannot decode the selected frame")
                                        }
                                    }
                                },
                                onFrame = { request, frame ->
                                    beforePausedPresentation?.invoke(frame.index)
                                    withContext(Dispatchers.Main.immediate) {
                                        if (requestedFrame == request && activeGeneration.get() == generation) {
                                            shown = frame
                                            reportPausedFrame(frame.index, inspectedCaptionTick)
                                        } else {
                                            GifPreviewDiagnostics.record(operationId, generation,
                                                GifDiagnosticStage.G4_SEEK,
                                                GifDiagnosticKind.STALE_FRAME_DISCARDED, bitmapRoute,
                                                frameIndex = frame.index, frameCount = times.size)
                                        }
                                    }
                                }
                            )
                        } else {
                            suspend fun present(frame: PreviewFrame, captionTick: Long? = null) =
                                withContext(Dispatchers.Main.immediate) {
                                    if (activeGeneration.get() == generation) {
                                        shown = frame
                                        reportFrame(frame.index, captionTick)
                                    } else {
                                        GifPreviewDiagnostics.record(operationId, generation,
                                            GifDiagnosticStage.G3_CONTINUOUS_PLAY,
                                            GifDiagnosticKind.STALE_FRAME_DISCARDED, bitmapRoute,
                                            frameIndex = frame.index, frameCount = times.size)
                                    }
                                }
                            val first = (resumeFrom ?: requestedFrame).coerceIn(times.indices)
                            if (captionPlan != null) {
                                val period = captionPlan.duration * 10L
                                val initial = inspectedCaptionTick?.let(captionPlan::partAt)
                                    ?.takeIf { it.sourceIndex == first } ?: captionPlan.periodParts(first).first()
                                var position = initial.start * 10L
                                present(decode(first, warmDecoder = bitmapRoute == GifPreviewRoute.BITMAP_CODEC,
                                    atTick = initial.start), initial.start)
                                val origin = SystemClock.uptimeMillis() - position
                                val end = if (document.loopCount == 0) Long.MAX_VALUE
                                    else period * (document.loopCount.coerceAtLeast(0) + 1L)
                                var settled = initial
                                while (position < end) {
                                    val next = position - position % period + (settled.start + settled.delay) * 10L
                                    if (next >= end) break
                                    position = maxOf(next, SystemClock.uptimeMillis() - origin).coerceAtMost(end - 1)
                                    settled = requireNotNull(captionPlan.partAt(position % period / 10L))
                                    val frame = decode(settled.sourceIndex, atTick = settled.start)
                                    delay((origin + position - SystemClock.uptimeMillis()).coerceAtLeast(0))
                                    present(frame, settled.start)
                                }
                                if (end != Long.MAX_VALUE) {
                                    delay((origin + end - SystemClock.uptimeMillis()).coerceAtLeast(0))
                                }
                            } else {
                                val clock = GifPreviewClock(GifVideoMath.frameDelaysMs(clip))
                                // Prepare the reader before starting the playback clock.
                                present(decode(first, warmDecoder = bitmapRoute == GifPreviewRoute.BITMAP_CODEC))
                                var position = clock.startOf(first)
                                val origin = SystemClock.uptimeMillis() - position
                                val end = clock.endTime(document.loopCount)
                                while (true) {
                                    val next = clock.nextBoundary(position)
                                    if (next >= end) break
                                    // Slow decoders may skip overdue preview samples. Export keeps every frame.
                                    position = maxOf(next, SystemClock.uptimeMillis() - origin).coerceAtMost(end - 1)
                                    val frame = decode(clock.frameAt(position))
                                    delay((origin + position - SystemClock.uptimeMillis()).coerceAtLeast(0))
                                    present(frame)
                                }
                                delay((origin + end - SystemClock.uptimeMillis()).coerceAtLeast(0))
                            }
                            withContext(Dispatchers.Main.immediate) {
                                if (activeGeneration.get() == generation) {
                                    GifPreviewDiagnostics.record(operationId, generation,
                                        GifDiagnosticStage.G3_CONTINUOUS_PLAY,
                                        GifDiagnosticKind.PLAYBACK_ENDED, bitmapRoute,
                                        frameIndex = times.lastIndex, frameCount = times.size)
                                    reportEnd(times.lastIndex)
                                }
                            }
                        }
                    } finally {
                        closeReader()
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (activeGeneration.get() != generation) return@LaunchedEffect
            GifPreviewDiagnostics.record(operationId, generation,
                GifDiagnosticStage.G2_PLAY, GifDiagnosticKind.PREVIEW_FAILED,
                route, failure = error)
            shown = null
            reportError(error.message ?: "Cannot decode the selected frame")
        } catch (error: OutOfMemoryError) {
            if (activeGeneration.get() != generation) return@LaunchedEffect
            sourceCache.evictAll()
            GifPreviewDiagnostics.record(operationId, generation,
                GifDiagnosticStage.G2_PLAY, GifDiagnosticKind.PREVIEW_FAILED,
                route, failure = error)
            cache.evictAll()
            shown = null
            reportError("There is not enough memory to preview this source")
        }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        val frame = shown
        if (frame != null) {
            Image(frame.bitmap.asImageBitmap(), "GIF preview, frame ${frame.index + 1}",
                modifier = Modifier.matchParentSize().testTag("gif-frame"), contentScale = ContentScale.Fit)
        } else {
            CircularProgressIndicator(color = EditorMint)
        }
    }
}
