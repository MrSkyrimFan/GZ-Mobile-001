package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.CancellationSignal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference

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

    /** Cancel the active descriptor read as well as checking the caller's coroutine between chunks. */
    class ReadCancellation {
        private val signal = CancellationSignal()
        private val input = AtomicReference<InputStream?>()

        fun open(context: Context, uri: Uri): InputStream? {
            val descriptor = context.contentResolver.openAssetFileDescriptor(uri, "r", signal) ?: return null
            val stream = try { descriptor.createInputStream() }
            catch (failure: Throwable) {
                descriptor.close()
                throw failure
            }
            input.set(stream)
            if (signal.isCanceled) {
                input.getAndSet(null)?.close()
                signal.throwIfCanceled()
            }
            return stream
        }

        suspend fun <T> run(block: suspend () -> T): T = coroutineScope {
            val worker = async(Dispatchers.IO) { block() }
            try {
                worker.await()
            } finally {
                if (!worker.isCompleted) withContext(NonCancellable + Dispatchers.IO) {
                    runCatching { signal.cancel() }
                    runCatching { input.getAndSet(null)?.close() }
                }
            }
        }
    }

    internal class Snapshot(
        private val stage: File,
        private val sha: String,
        private val bytes: Long,
        private val expected: ProMaskSourceRef?,
        private val typedTiff: ProPrecisionPngRef?
    ) : Closeable {
        fun decode(maxEdge: Int, maxPixels: Long, checkActive: () -> Unit): Opened {
            require(maxEdge > 0 && maxPixels > 0)
            typedTiff?.let { return decodeTiff(it, maxEdge, maxPixels, checkActive) }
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

        private fun decodeTiff(
            reference: ProPrecisionPngRef, maxEdge: Int, maxPixels: Long, checkActive: () -> Unit
        ): Opened {
            val source = try {
                stage.inputStream().use {
                    RegularTiffSource.open(it, ProPrecisionBridge.typedIdentity(reference), checkActive)
                }
            } catch (_: RegularTiffSource.SourceChanged) {
                throw Changed()
            }
            if (source.inputWorkingProfile() != reference.inputProfile) throw Changed()
            val size = reference.source.size
            val (width, height) = ImagePipeline.decodeSize(size.width, size.height, maxEdge, maxPixels)
            val shorter = minOf(size.width, size.height)
            var edge = minOf(maxOf(width, height).toLong(), maxPixels).toInt()
            // Keep the decoder's rounded short side inside the caller's pixel limit.
            while (edge.toLong() * ((shorter * edge + size.edge / 2) / size.edge).coerceAtLeast(1) > maxPixels) {
                edge--
            }
            val proxy = source.displayProxy(edge, exposureEv = 0f, cancelCheck = checkActive)
            return Opened(Bitmap.createBitmap(proxy.straightArgb, proxy.width, proxy.height, Bitmap.Config.ARGB_8888),
                reference.source)
        }

        /** Inspect the same bytes that will supply the ordinary Regular preview. */
        fun requireOrdinarySdrColor(checkActive: () -> Unit) {
            if (typedTiff != null) {
                // The staged hash matches an admitted SDR TIFF original. Decode verifies its identity and profile.
                checkActive()
            } else stage.inputStream().use { PrecisionPng16.requireOrdinarySdrColor(it, checkActive) }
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

    fun open(
        context: Context, layer: ProLayer, maxEdge: Int, maxPixels: Long,
        expected: ProMaskSourceRef? = layer.boundPhotoSource(), checkActive: () -> Unit = {}
    ): Opened = snapshot(context, layer, expected, checkActive).use {
        it.decode(maxEdge, maxPixels, checkActive)
    }

    fun open(
        context: Context, layer: ProLayer, maxEdge: Int, maxPixels: Long,
        expected: ProMaskSourceRef?, readCancellation: ReadCancellation, checkActive: () -> Unit
    ): Opened = snapshotLayer(context, layer, expected, checkActive, readCancellation).use {
        it.decode(maxEdge, maxPixels, checkActive)
    }

    fun verify(
        context: Context, layer: ProLayer, expected: ProMaskSourceRef? = layer.boundPhotoSource(),
        checkActive: () -> Unit = {}
    ): ProMaskSourceRef = snapshot(context, layer, expected, checkActive).use {
        val reference = layer.precisionPng16?.takeIf { typed -> typed.isTiffSource }
        if (reference != null) reference.source else {
            val image = it.decode(1, 1, checkActive)
            image.bitmap.recycle()
            image.source
        }
    }

    fun snapshot(
        context: Context, layer: ProLayer, expected: ProMaskSourceRef?, checkActive: () -> Unit
    ): Snapshot = snapshotLayer(context, layer, expected, checkActive, null)

    private fun snapshotLayer(
        context: Context, layer: ProLayer, expected: ProMaskSourceRef?, checkActive: () -> Unit,
        readCancellation: ReadCancellation?
    ): Snapshot {
        val typed = layer.precisionPng16?.takeIf { it.isTiffSource }
        if (typed != null && expected != null && typed.source != expected) throw Changed()
        return snapshot(context, Uri.parse(layer.uri), typed?.source ?: expected, typed, checkActive, readCancellation)
    }

    fun snapshot(context: Context, uri: Uri, expected: ProMaskSourceRef?, checkActive: () -> Unit): Snapshot =
        snapshot(context, uri, expected, null, checkActive)

    private fun snapshot(
        context: Context, uri: Uri, expected: ProMaskSourceRef?,
        typedTiff: ProPrecisionPngRef?, checkActive: () -> Unit, readCancellation: ReadCancellation? = null
    ): Snapshot {
        require(uri.scheme == "content")
        checkActive()
        val stage = File.createTempFile("pro-mask-source-", ".img", context.cacheDir)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            var count = 0L
            val input = (if (readCancellation == null) context.contentResolver.openInputStream(uri)
                else readCancellation.open(context, uri)) ?: throw IOException("The photo source cannot be opened.")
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
            return Snapshot(stage, sha, count, expected, typedTiff)
        } catch (problem: Throwable) {
            stage.delete()
            throw problem
        }
    }
}
