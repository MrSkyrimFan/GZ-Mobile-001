package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Oriented photo geometry and the exact provider bytes used to decode it. */
data class ProMaskSourceRef(val sha256: String, val bytes: Long, val size: ProPixelSize) {
    init {
        require(sha256.length == 64 && sha256.all { it in '0'..'9' || it in 'a'..'f' })
        require(bytes in 1..ProMaskSource.MAX_BYTES)
    }
}

internal object ProMaskSource {
    const val MAX_BYTES = 56L * 1024 * 1024

    class Changed : IOException("The photo source changed since this mask was created.")
    class TooLarge : IOException("The photo exceeds the editable mask source budget.")
    class Opened(val bitmap: Bitmap, val source: ProMaskSourceRef)

    internal class Snapshot(
        private val stage: File,
        private val sha: String,
        private val bytes: Long,
        private val expected: ProMaskSourceRef?
    ) : Closeable {
        fun decode(maxEdge: Int, maxPixels: Long, checkActive: () -> Unit): Opened {
            require(maxEdge > 0 && maxPixels > 0)
            lateinit var size: ProPixelSize
            checkActive()
            val bitmap = ImagePipeline.decodeSource(ImageDecoder.createSource(stage), maxEdge, maxPixels) { w, h ->
                size = ProPixelSize(w, h)
                if (expected != null && size != expected.size) throw Changed()
            }
            try {
                checkActive()
                return Opened(bitmap, ProMaskSourceRef(sha, bytes, size))
            } catch (problem: Throwable) {
                bitmap.recycle()
                throw problem
            }
        }

        /** Inspect the same bytes that will supply the ordinary Regular preview. */
        fun requireOrdinarySdrColor(checkActive: () -> Unit) {
            stage.inputStream().use { PrecisionPng16.requireOrdinarySdrColor(it, checkActive) }
        }

        /** Reads the same verified encoded snapshot without premultiplying its pixels. */
        fun readEncoded(maxBytes: Int, checkActive: () -> Unit): ByteArray {
            require(maxBytes > 0)
            if (bytes > maxBytes) throw TooLarge()
            val encoded = ByteArray(bytes.toInt())
            stage.inputStream().use { input ->
                var offset = 0
                while (offset < encoded.size) {
                    checkActive()
                    val count = input.read(encoded, offset, minOf(64 * 1024, encoded.size - offset))
                    if (count <= 0) throw Changed()
                    offset += count
                }
                if (input.read() != -1) throw Changed()
            }
            checkActive()
            return encoded
        }

        override fun close() { stage.delete() }
    }

    /** Decode the exact checked bytes, even if the provider's document can change. */
    fun open(
        context: Context, uri: Uri, maxEdge: Int, maxPixels: Long,
        expected: ProMaskSourceRef? = null, checkActive: () -> Unit = {}
    ): Opened = snapshot(context, uri, expected, checkActive).use {
        it.decode(maxEdge, maxPixels, checkActive)
    }

    fun snapshot(context: Context, uri: Uri, expected: ProMaskSourceRef?, checkActive: () -> Unit): Snapshot {
        require(uri.scheme == "content")
        checkActive()
        val stage = File.createTempFile("pro-mask-source-", ".img", context.cacheDir)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            var count = 0L
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IOException("The photo source cannot be opened.")
            input.use {
                stage.outputStream().use { output ->
                    while (true) {
                        checkActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) throw IOException("The photo source did not supply bytes.")
                        count += read
                        if (count > MAX_BYTES) throw TooLarge()
                        if (expected != null && count > expected.bytes) throw Changed()
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                    }
                }
            }
            if (count == 0L) throw IOException("The photo source is empty.")
            val sha = digest.digest().joinToString("") {
                val byte = it.toInt() and 255
                "0123456789abcdef"[byte ushr 4].toString() + "0123456789abcdef"[byte and 15]
            }
            if (expected != null && (count != expected.bytes || sha != expected.sha256)) throw Changed()
            checkActive()
            return Snapshot(stage, sha, count, expected)
        } catch (problem: Throwable) {
            stage.delete()
            throw problem
        }
    }
}
