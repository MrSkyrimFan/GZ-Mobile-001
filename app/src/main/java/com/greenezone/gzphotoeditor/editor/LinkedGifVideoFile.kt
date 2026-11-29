package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest

/** Portable video/GIF timeline with an exact original fingerprint and no provider address. */
internal object LinkedGifVideoFile {
    private val header = "GZGIF-LINK-VIDEO-1\n".toByteArray(Charsets.US_ASCII)
    private const val PLACEHOLDER = "content://com.greenezone.gzphotoeditor.gif-linked/media"
    private const val DIGEST_BYTES = 32
    private const val MAX_RECIPE_BYTES = 2_400_000
    const val MIME = "application/octet-stream"

    class Prepared internal constructor(private val bytes: ByteArray, private val original: Uri) {
        internal fun archiveRecipe(): ByteArray = bytes.copyOf()

        fun copyTo(context: Context, uri: Uri, checkActive: () -> Unit) {
            require(uri.scheme == "content")
            if (uri.authority == context.packageName + ".nativework")
                throw IOException("Choose a document outside the app's original-media storage.")
            VerifiedNewDocument.write(context, uri, "linked GIF project", bytes.size.toLong(),
                NativeWorkFiles.digest(bytes), { bytes.inputStream() }, checkActive, protectedOriginals = listOf(original))
        }
    }

    fun create(context: Context, document: GifDocument, checkActive: () -> Unit): Prepared {
        val clip = requireNotNull(document.video)
        val uri = Uri.parse(clip.uri)
        verify(context, document, uri, checkActive)
        val recipe = GifStore.encode(document.copy(video = clip.copy(uri = PLACEHOLDER))).toByteArray(Charsets.UTF_8)
        if (recipe.size !in 1..MAX_RECIPE_BYTES) throw IOException("This GIF recipe is too large to package.")
        return Prepared(header + digest(recipe) + recipe, uri)
    }

    fun open(input: InputStream, checkActive: () -> Unit): GifDocument {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(32_768)
        val limit = MAX_RECIPE_BYTES + header.size + DIGEST_BYTES
        while (true) {
            checkActive()
            val read = input.read(buffer, 0, minOf(buffer.size, limit - output.size() + 1))
            if (read < 0) break
            if (read == 0 || output.size() + read > limit) throw IOException("The linked GIF project is incomplete or too large.")
            output.write(buffer, 0, read)
        }
        val encoded = output.toByteArray()
        val payloadStart = header.size + DIGEST_BYTES
        if (encoded.size <= payloadStart || !encoded.copyOfRange(0, header.size).contentEquals(header)) {
            throw IOException("Choose a linked GIF project created by GZ Editor Pro.")
        }
        val recipe = encoded.copyOfRange(payloadStart, encoded.size)
        if (!MessageDigest.isEqual(encoded.copyOfRange(header.size, payloadStart), digest(recipe)))
            throw IOException("The linked GIF project is incomplete or changed.")
        val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(recipe)).toString()
        val document = GifStore.decode(text) ?: throw IOException("The linked GIF timeline could not be read.")
        val clip = document.video
        if (clip?.uri != PLACEHOLDER || clip.fingerprint == null || GifStore.encode(document) != text) {
            throw IOException("The linked GIF project does not identify its original media.")
        }
        return document
    }

    fun matching(context: Context, document: GifDocument, uri: Uri, checkActive: () -> Unit): GifDocument {
        val clip = requireNotNull(document.video)
        require(clip.uri == PLACEHOLDER)
        verify(context, document, uri, checkActive)
        return document.copy(video = clip.copy(uri = uri.toString()))
    }

    /** Recheck only the captured source, and acquire an explicit durable SAF grant if required. */
    fun authorize(context: Context, document: GifDocument, acquired: MutableList<Uri>, checkActive: () -> Unit) {
        val uri = Uri.parse(requireNotNull(document.video).uri)
        verify(context, document, uri, checkActive)
        if (!DocumentsContract.isDocumentUri(context, uri)) return
        checkActive()
        val resolver = context.contentResolver
        if (resolver.persistedUriPermissions.none { it.uri == uri && it.isReadPermission }) {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            acquired += uri
        }
        if (resolver.persistedUriPermissions.none { it.uri == uri && it.isReadPermission })
            throw IOException("The original could not be kept available for this project.")
    }

    fun release(context: Context, acquired: List<Uri>) {
        for (uri in acquired) try {
            context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) { }
    }

    private fun verify(context: Context, document: GifDocument, uri: Uri, checkActive: () -> Unit) {
        val clip = requireNotNull(document.video)
        val expected = clip.fingerprint ?: throw IOException("Remember the original source before saving a linked GIF project.")
        require(uri.scheme == "content" && uri.authority?.isNotBlank() == true && uri.toString() != PLACEHOLDER)
        GifVerifiedVideo.snapshot(context, uri, clip.isGif, expected, checkActive).use { original ->
            verifyMetadata(context, document, original.uri, checkActive)
        }
    }

    /** The caller owns this private, already byte-verified original for the duration of inspection. */
    internal fun verifyMetadata(context: Context, document: GifDocument, uri: Uri, checkActive: () -> Unit) {
        val clip = requireNotNull(document.video)
        checkActive()
        val inspected = VideoGifSource.inspect(context, uri)
        checkActive()
        if (clip.isGif != inspected.isGif || clip.width != inspected.width || clip.height != inspected.height ||
            clip.durationMs != inspected.durationMs || clip.sourceTimesMs != inspected.sourceTimesMs ||
            (clip.hasCorrectedGeometry && (clip.displayWidth != inspected.displayWidth ||
                clip.displayHeight != inspected.displayHeight))) {
            throw IOException("The GIF timeline does not match the original media.")
        }
    }

    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
}
