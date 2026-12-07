package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri

/** Reads a verified frame from the same byte snapshot used to check its identity. */
internal object GifPhotoSource {
    fun verify(context: Context, uri: Uri, expected: ProMaskSourceRef?, checkActive: () -> Unit): ProMaskSourceRef {
        require(uri.scheme == "content")
        try {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            // This provider may only offer a temporary read grant.
        }
        val decoded = ProMaskSource.open(context, uri, 1, 1, expected, checkActive)
        return try { decoded.source } finally { decoded.bitmap.recycle() }
    }

    fun decode(
        context: Context, document: GifDocument, index: Int,
        maxEdge: Int, maxPixels: Long, checkActive: () -> Unit
    ): Bitmap = decode(context, document, index, maxEdge, maxPixels, null, checkActive)

    fun decode(
        context: Context, document: GifDocument, index: Int, maxEdge: Int, maxPixels: Long,
        operationPins: MutableMap<String, ProMaskSourceRef>?, checkActive: () -> Unit
    ): Bitmap {
        val locator = document.frames[index]
        val uri = Uri.parse(locator)
        val declared = document.photoTrack?.frames?.getOrNull(index)?.sourceIdentity
        val pinned = operationPins?.get(locator)
        if (declared != null && pinned != null && declared != pinned) throw ProMaskSource.Changed()
        val expected = declared ?: pinned
        if (expected == null && operationPins == null) {
            return ImagePipeline.decode(context.contentResolver, uri, maxEdge, maxPixels)
        }
        val opened = ProMaskSource.open(context, uri, maxEdge, maxPixels, expected, checkActive)
        // Remember a legacy frame's first exact decode only for this two-pass export.
        operationPins?.put(locator, opened.source)
        return opened.bitmap
    }
}
