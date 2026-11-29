package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri

/** Reinspection may change display geometry for a copy. The saved timeline and editor intent stay intact. */
internal fun correctedLegacyGifFraming(document: GifDocument, inspected: GifVideoClip): GifDocument? {
    val saved = document.video ?: return null
    if (saved.isGif || saved.hasCorrectedGeometry || inspected.isGif || !inspected.hasCorrectedGeometry ||
        saved.uri != inspected.uri || saved.width != inspected.width || saved.height != inspected.height ||
        saved.durationMs != inspected.durationMs || saved.sourceTimesMs.isEmpty() ||
        saved.sourceTimesMs != inspected.sourceTimesMs) return null
    val corrected = saved.copy(displayWidth = inspected.displayWidth, displayHeight = inspected.displayHeight)
    return document.copy(video = corrected).takeIf(GifMath::valid)
}

internal class GifFramingImages(val before: Bitmap, val after: Bitmap) : AutoCloseable {
    override fun close() {
        before.recycle()
        after.recycle()
    }
}

internal fun previewGifFraming(
    context: Context, original: GifDocument, corrected: GifDocument, frame: Int,
    inspectedCaptionTick: Long? = null, checkActive: () -> Unit
): GifFramingImages {
    val originalClip = requireNotNull(original.video)
    val correctedClip = requireNotNull(corrected.video)
    val schedule = GifVideoMath.frameTimesMs(originalClip)
    val index = frame.coerceIn(schedule.indices)
    val time = schedule[index]
    val appearance = original.captionSchedule()?.let { captions ->
        val inspected = inspectedCaptionTick?.let(captions::partAt)?.takeIf { it.sourceIndex == index }
        (inspected ?: captions.periodParts(index).firstOrNull())?.appearance
    }
    fun render(document: GifDocument, clip: GifVideoClip): Bitmap {
        checkActive()
        val source = VideoGifSource.preview(context, clip, time, 320)
        return try {
            GifEncoder.renderCaptionFrame(source, document, maxEdge = 320, cancel = checkActive, appearance = appearance)
        } finally {
            source.recycle()
        }
    }
    val before = render(original, originalClip)
    try {
        return GifFramingImages(before, render(corrected, correctedClip))
    } catch (failed: Throwable) {
        before.recycle()
        throw failed
    }
}

internal fun inspectLegacyGifFraming(context: Context, document: GifDocument): GifDocument? {
    val saved = document.video ?: return null
    return correctedLegacyGifFraming(document, VideoGifSource.inspect(context, Uri.parse(saved.uri)))
}
