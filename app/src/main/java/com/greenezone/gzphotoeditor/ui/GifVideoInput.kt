package com.greenezone.gzphotoeditor.ui

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.staticCompositionLocalOf
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditedVideoPreviewReader
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifFrameReader
import com.greenezone.gzphotoeditor.editor.GifPreviewRoute
import com.greenezone.gzphotoeditor.editor.GifVideoClip
import com.greenezone.gzphotoeditor.editor.GifVideoMath
import com.greenezone.gzphotoeditor.editor.VideoGifSource
import java.io.IOException
import kotlinx.coroutines.CancellationException

internal data class GifVideoReaderRequest(
    val clip: GifVideoClip,
    val route: GifPreviewRoute,
    val playing: Boolean = false,
    val allowScaledBatches: Boolean = false,
    val reversePreviewWindow: EditedVideoPreviewReader.ReversePreviewWindow? = null
)

internal fun interface GifVideoReaders {
    fun open(context: Context, request: GifVideoReaderRequest, checkActive: () -> Unit): GifFrameReader

    fun inspect(context: Context, uri: Uri, checkActive: () -> Unit): GifDocument =
        VideoGifSource.document(context, uri, checkActive)
}

internal val DefaultGifVideoReaders = GifVideoReaders { context, request, checkActive ->
    checkActive()
    if (request.route == GifPreviewRoute.BITMAP_CODEC) {
        EditedVideoPreviewReader.open(context, request.clip,
            prefetchReverseFrames = request.playing,
            reversePreviewWindow = request.reversePreviewWindow, checkActive = checkActive)
    } else {
        VideoGifSource.open(context, request.clip,
            batchFrames = request.playing && !request.clip.pingPong,
            allowScaledBatches = request.allowScaledBatches)
    }
}

// Admission and preview use the same immutable reader policy. The default
// inspection reads real source metadata and forwards its cancellation checks.
internal val LocalGifVideoReaders = staticCompositionLocalOf { DefaultGifVideoReaders }

internal fun GifDocument.canTryFirstVideoCodec(playing: Boolean, time: Long): Boolean {
    val clip = video ?: return false
    return !playing && !clip.isGif && clip.sourceTimesMs.isNotEmpty() &&
        !clip.reverse && !clip.pingPong && clip.segments == null && !clip.hasFrameHolds &&
        edits == EditDocument() && timedCaptions == null &&
        time == GifVideoMath.frameTimesMs(clip).firstOrNull()
}

/** A picker must not retire its current owner until ordinary video can show a picture.
 * GIF admission retains its separately qualified frame-table and compressed-data checks. */
internal fun openGifVideoInput(
    context: Context,
    uri: Uri,
    readers: GifVideoReaders,
    checkActive: () -> Unit
): GifDocument {
    val fresh = readers.inspect(context, uri, checkActive)
    val clip = requireNotNull(fresh.video)
    checkActive()
    if (clip.isGif) return fresh
    val time = GifVideoMath.frameTimesMs(clip).firstOrNull()
        ?: throw IOException("The video has no first frame.")

    fun sample(route: GifPreviewRoute) {
        readers.open(context, GifVideoReaderRequest(clip, route), checkActive).use { reader ->
            checkActive()
            val bitmap = reader.frame(time, 480)
            try {
                // Android frame acquisition may finish after the user cancels.
                checkActive()
                if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0)
                    throw IOException("The first video frame is unavailable.")
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        }
        checkActive()
    }

    try {
        sample(GifPreviewRoute.BITMAP_RETRIEVER)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failed: Exception) {
        checkActive()
        if (!fresh.canTryFirstVideoCodec(playing = false, time = time)) throw failed
        try {
            sample(GifPreviewRoute.BITMAP_CODEC)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (fallback: Exception) {
            fallback.addSuppressed(failed)
            throw fallback
        }
    }
    checkActive()
    return fresh
}
