package com.greenezone.gzphotoeditor.ui

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ImagePipeline
import com.greenezone.gzphotoeditor.editor.Looks
import com.greenezone.gzphotoeditor.editor.PhotoGeometry
import kotlinx.coroutines.CancellationException
import com.greenezone.gzphotoeditor.editor.RegularDevelopSource
import com.greenezone.gzphotoeditor.editor.RegularHdrLinearSource
import com.greenezone.gzphotoeditor.editor.developedHdrPreview
import com.greenezone.gzphotoeditor.editor.RegularOutputProof
import com.greenezone.gzphotoeditor.editor.developedP3Bitmap
import com.greenezone.gzphotoeditor.editor.developedProxy
import com.greenezone.gzphotoeditor.editor.regularStickerBitmaps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

internal data class PreviewStamp(
    val source: Bitmap, val edits: EditDocument, val proof: RegularOutputProof? = null,
    val wideGamut: Boolean = false, val hdr: Boolean = false
)

internal data class CropPreview(val source: Bitmap, val edits: EditDocument, val bitmap: Bitmap)

internal class RegularPhotoPreviewState {
    var processed by mutableStateOf<Bitmap?>(null)
    var processedStamp by mutableStateOf<PreviewStamp?>(null)
    var beforeStamp by mutableStateOf<Pair<Bitmap, PhotoGeometry>?>(null)
    var cropPreview by mutableStateOf<CropPreview?>(null)
    var beforeImage by mutableStateOf<Bitmap?>(null)
    var precisionBefore by mutableStateOf<Pair<PreviewStamp, Bitmap>?>(null)
    var filterThumbs by mutableStateOf<List<Bitmap>>(emptyList())
    var quickSource by mutableStateOf<Bitmap?>(null)
}

/** A fallback original has no rendered stamp. Read the display mode from the bitmap we selected. */
internal data class PrecisionPreviewFrame(val bitmap: Bitmap, val stamp: PreviewStamp?)

internal fun RegularPhotoPreviewState.selectPrecisionFrame(
    target: PreviewStamp, edited: EditDocument, before: Boolean
): PrecisionPreviewFrame {
    val fallback = PrecisionPreviewFrame(target.source, null)
    if (before) {
        precisionBefore?.let { (stamp, bitmap) ->
            if (stamp == target) return PrecisionPreviewFrame(bitmap, stamp)
        }
        if (target.edits == EditDocument() && !target.wideGamut && !target.hdr) return fallback
    }
    val stamp = processedStamp ?: return fallback
    val bitmap = processed ?: return fallback
    if (stamp.source !== target.source || stamp.proof != target.proof ||
        stamp.wideGamut != target.wideGamut || stamp.hdr != target.hdr) return fallback
    // Keep the matching geometry during neutral preparation, never a clipping overlay.
    // Ordinary SDR sliders may continue showing the last frame while their edit renders.
    if ((before || target.wideGamut || target.hdr) && stamp.edits != edited) return fallback
    return PrecisionPreviewFrame(bitmap, stamp)
}

@Composable
internal fun RenderRegularPhotoPreview(
    state: RegularPhotoPreviewState,
    original: Bitmap?,
    previewEdits: EditDocument,
    cropTab: Boolean,
    liveGesture: Boolean,
    painting: Boolean,
    renderWhilePainting: Boolean,
    currentDocument: () -> EditDocument,
    onError: (String) -> Unit
) {
    val context = LocalContext.current
    val stickers = remember(context) { regularStickerBitmaps(context) }
    val documentState = rememberUpdatedState(currentDocument)
    val errorHandler by rememberUpdatedState(onError)
    LaunchedEffect(original) {
        val input = original ?: run { state.quickSource = null; return@LaunchedEffect }
        val small = withContext(Dispatchers.Default) {
            val scale = minOf(1f, 660f / maxOf(input.width, input.height))
            if (scale >= 1f) input
            else Bitmap.createScaledBitmap(input,
                (input.width * scale).roundToInt().coerceAtLeast(1),
                (input.height * scale).roundToInt().coerceAtLeast(1), true)
        }
        state.quickSource = small
    }

    LaunchedEffect(original, state.quickSource, painting, renderWhilePainting) {
        val fast = state.quickSource ?: return@LaunchedEffect
        if (!painting || !renderWhilePainting) return@LaunchedEffect
        try {
            // Complete the current frame, then render the newest pointer position.
            snapshotFlow { documentState.value() }.conflate().collect { edits ->
                state.processed = withContext(Dispatchers.Default) {
                    val running = currentCoroutineContext()
                    ImagePipeline.renderWithStickers(fast, edits, stickers) { running.ensureActive() }
                }
                state.processedStamp = original?.let { PreviewStamp(it, edits) }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            errorHandler("Preview error: " + (error.message ?: "unexpected error"))
        }
    }

    LaunchedEffect(original, if (painting) null else previewEdits, liveGesture, state.quickSource, painting, cropTab) {
        if (!cropTab) state.cropPreview = null
        val input = original ?: run { state.processed = null; state.cropPreview = null; return@LaunchedEffect }
        if (painting) return@LaunchedEffect
        delay(if (liveGesture) 20L else 45L)
        try {
            val fast = state.quickSource
            if (fast != null && fast !== input && (!cropTab || liveGesture)) {
                val preview = withContext(Dispatchers.Default) {
                    val running = currentCoroutineContext()
                    ImagePipeline.renderWithStickers(fast, previewEdits, stickers) { running.ensureActive() }
                }
                state.processed = preview
                state.processedStamp = PreviewStamp(input, previewEdits)
            }
            if (!liveGesture || fast == null || fast === input) {
                if (fast != null && fast !== input && !cropTab) delay(140L)
                val quality = withContext(Dispatchers.Default) {
                    val running = currentCoroutineContext()
                    ImagePipeline.renderWithStickers(input, previewEdits, stickers) { running.ensureActive() }
                }
                state.processed = quality
                state.processedStamp = PreviewStamp(input, previewEdits)
                if (cropTab) state.cropPreview = CropPreview(input, previewEdits, quality)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            errorHandler("Preview error: " + (error.message ?: "unexpected error"))
        }
    }

    // Keep before/after geometry identical; compute outside the UI thread.
    LaunchedEffect(original, previewEdits.quarterTurns, previewEdits.mirrored,
        previewEdits.flipVertical, previewEdits.crop, previewEdits.cropFrame, previewEdits.cropCenterX,
        previewEdits.cropCenterY, previewEdits.straightenDegrees, previewEdits.cropFrameRatioLocked) {
        val input = original ?: run { state.beforeImage = null; return@LaunchedEffect }
        try {
            val result = withContext(Dispatchers.Default) {
                ImagePipeline.geometry(input, previewEdits)
            }
            state.beforeImage = result
            state.beforeStamp = input to PhotoGeometry.from(previewEdits)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            state.beforeImage = input
            state.beforeStamp = null
        }
    }

    LaunchedEffect(original) {
        val input = original ?: run { state.filterThumbs = emptyList(); return@LaunchedEffect }
        try {
            val created = withContext(Dispatchers.Default) {
                val working = currentCoroutineContext()
                val longest = maxOf(input.width, input.height)
                val sizeFactor = 128f / longest.coerceAtLeast(1)
                val width = (input.width * sizeFactor).roundToInt().coerceAtLeast(1)
                val height = (input.height * sizeFactor).roundToInt().coerceAtLeast(1)
                val thumbnail = Bitmap.createScaledBitmap(input, width, height, true)
                listOf(thumbnail) + Looks.all.map { look ->
                    working.ensureActive()
                    ImagePipeline.render(thumbnail, EditDocument(grade = look.grade)) {
                        working.ensureActive()
                    }
                }
            }
            state.filterThumbs = created
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            state.filterThumbs = emptyList()
        }
    }
}

/** Regenerates the active Android preview directly from the native precision samples. */
@Composable
internal fun RenderRegularPrecisionPreview(
    state: RegularPhotoPreviewState,
    original: Bitmap,
    source: RegularDevelopSource,
    document: EditDocument,
    proof: RegularOutputProof?,
    wideGamut: Boolean = false,
    hdr: Boolean = false,
    before: Boolean = false,
    onWidePreviewFailure: () -> Unit = {},
    onHdrPreviewFailure: () -> Unit = {},
    onError: (String) -> Unit
) {
    val scratch = LocalContext.current.cacheDir
    val report by rememberUpdatedState(onError)
    val fallback by rememberUpdatedState(onWidePreviewFailure)
    val hdrFallback by rememberUpdatedState(onHdrPreviewFailure)
    LaunchedEffect(original, source, document, proof, wideGamut, hdr, before, scratch) {
        val stamp = PreviewStamp(original, document, proof, wideGamut, hdr)
        val currentStamp = if (before) state.precisionBefore?.first else state.processedStamp
        if (currentStamp == stamp) return@LaunchedEffect
        var unowned: Bitmap? = null
        try {
            val result = if (document == EditDocument() && proof == null && !wideGamut && !hdr) original
            else withContext(Dispatchers.Default) {
                val job = currentCoroutineContext()
                val check = { job.ensureActive() }
                val bitmap = when {
                    hdr && Build.VERSION.SDK_INT >= 34 && source is RegularHdrLinearSource ->
                        source.developedHdrPreview(ImagePipeline.PREVIEW_MAX_EDGE, document, scratch, check)
                    wideGamut -> source.developedP3Bitmap(ImagePipeline.PREVIEW_MAX_EDGE, document, proof, scratch, check)
                    else -> {
                        val proxy = source.developedProxy(ImagePipeline.PREVIEW_MAX_EDGE, document, check, proof, scratch)
                        Bitmap.createBitmap(proxy.straightArgb, proxy.width, proxy.height, Bitmap.Config.ARGB_8888)
                    }
                }
                bitmap.also { unowned = it }
            }
            currentCoroutineContext().ensureActive()
            if (before) {
                state.precisionBefore = stamp to result
            } else {
                state.processed = result
                state.processedStamp = stamp
            }
            unowned = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: OutOfMemoryError) {
            currentCoroutineContext().ensureActive()
            if (hdr) {
                hdrFallback()
                report("There is not enough memory for the HDR preview. Showing SDR.")
            } else if (wideGamut) {
                fallback()
                report("There is not enough memory for a Display P3 preview. Showing sRGB.")
            } else report("There is not enough memory to show the precision preview.")
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            if (hdr) {
                hdrFallback()
                report("Could not show the HDR preview. Showing SDR.")
            } else if (wideGamut) {
                fallback()
                report("Could not show the Display P3 preview. Showing sRGB.")
            } else report(error.message ?: "The precision preview could not be updated.")
        } finally {
            unowned?.recycle()
        }
    }
}
