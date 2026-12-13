package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** A photo GIF project binds each editable frame to an exact original without recording provider addresses. */
internal object LinkedGifPhotosFile {
    private val magic = "GZGIF-LINK-PHOTOS-1\n".toByteArray(Charsets.US_ASCII)
    private const val URL_ROOT = "content://com.greenezone.gzphotoeditor.gif-linked/photo/"
    private const val MAX_RECIPE_BYTES = 2_400_000
    private const val DIGEST_BYTES = 32
    private val capacity = magic.size + DIGEST_BYTES + MAX_RECIPE_BYTES

    class Prepared internal constructor(private val bytes: ByteArray, private val originals: List<Uri>) {
        internal fun archiveRecipe(): ByteArray = bytes.copyOf()

        fun write(context: Context, destination: Uri, checkActive: () -> Unit) {
            require(destination.scheme == "content")
            if (destination.authority == context.packageName + ".nativework")
                throw IOException("Choose a document outside the app's original-media storage.")
            VerifiedNewDocument.write(context, destination, "linked GIF project", bytes.size.toLong(),
                NativeWorkFiles.digest(bytes), { bytes.inputStream() }, checkActive, protectedOriginals = originals)
        }
    }

    data class Original(val key: String, val source: ProMaskSourceRef, val frameCount: Int)
    data class Opened(val document: GifDocument, val originals: List<Original>)

    fun create(context: Context, document: GifDocument, checkActive: () -> Unit): Prepared {
        require(GifMath.valid(document) && document.video == null)
        if (document.photoTrack == null && document.delayMs % 10 != 0) {
            throw IOException("Open Timing → Set individual holds to keep this GIF's exact holds in a linked project.")
        }
        val track = document.photoTrack ?: GifPhotoTrack.fromLegacy(document.frames, document.delayMs) {
            UUID.randomUUID().toString()
        }
        val references = mutableMapOf<Uri, ProMaskSourceRef>()
        val keys = mutableMapOf<ProMaskSourceRef, String>()
        val portable = track.frames.map { frame ->
            checkActive()
            val uri = Uri.parse(frame.uri)
            val identity = references.getOrPut(uri) { verify(context, uri, frame.sourceIdentity, checkActive) }
            if (frame.sourceIdentity != null && frame.sourceIdentity != identity) throw ProMaskSource.Changed()
            val key = keys.getOrPut(identity) { URL_ROOT + (keys.size + 1) }
            frame.copy(uri = key, sourceIdentity = identity)
        }
        val recipe = GifStore.encode(document.withPhotoTrack(GifPhotoTrack(portable))).toByteArray(Charsets.UTF_8)
        if (recipe.size !in 1..MAX_RECIPE_BYTES) throw IOException("The photo GIF timeline is too large to package.")
        return Prepared(magic + digest(recipe) + recipe, references.keys.toList())
    }

    fun hasPhotoHeader(input: java.io.BufferedInputStream): Boolean {
        input.mark(magic.size + 1)
        return try {
            magic.all { input.read() == (it.toInt() and 255) }
        } finally {
            input.reset()
        }
    }

    fun open(input: InputStream, checkActive: () -> Unit): Opened {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(32_768)
        while (true) {
            checkActive()
            val read = input.read(buffer, 0, minOf(buffer.size, capacity - output.size() + 1))
            if (read < 0) break
            if (read == 0 || output.size() + read > capacity) throw IOException("The linked GIF project is incomplete or too large.")
            output.write(buffer, 0, read)
        }
        val encoded = output.toByteArray()
        val at = magic.size + DIGEST_BYTES
        if (encoded.size <= at || !encoded.copyOfRange(0, magic.size).contentEquals(magic))
            throw IOException("Choose a linked photo GIF project created by GZ Editor Pro.")
        val recipe = encoded.copyOfRange(at, encoded.size)
        if (!MessageDigest.isEqual(encoded.copyOfRange(magic.size, at), digest(recipe)))
            throw IOException("The linked GIF project is incomplete or changed.")
        val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(recipe)).toString()
        val document = GifStore.decode(text) ?: throw IOException("The linked GIF timeline could not be read.")
        val track = document.photoTrack
        if (document.video != null || track == null || GifStore.encode(document) != text) {
            throw IOException("The linked GIF file does not describe a photo timeline.")
        }
        val originals = track.frames.groupBy(GifPhotoFrame::uri).entries.mapIndexed { index, (key, frames) ->
            val reference = frames.first().sourceIdentity
            if (key != URL_ROOT + (index + 1) || reference == null ||
                frames.any { it.sourceIdentity != reference }) {
                throw IOException("The linked GIF originals could not be validated.")
            }
            Original(key, reference, frames.size)
        }
        if (originals.distinctBy(Original::source).size != originals.size)
            throw IOException("The linked GIF originals contain duplicate identities.")
        return Opened(document, originals)
    }

    /** Match multiple provider selections to the stable source slots independently of picker ordering. */
    fun match(context: Context, opened: Opened, uris: List<Uri>, checkActive: () -> Unit): Map<String, Uri> {
        require(uris.size in 1..GifMath.MAX_FRAMES)
        val originals = opened.originals.associateBy(Original::source)
        val matching = linkedMapOf<String, Uri>()
        for (uri in uris.distinct()) {
            checkActive()
            val source = try { verify(context, uri, null, checkActive) }
                catch (cancelled: java.util.concurrent.CancellationException) { throw cancelled }
                catch (_: Exception) { continue }
            val expected = originals[source] ?: continue
            matching.putIfAbsent(expected.key, uri)
        }
        return matching
    }

    fun resolve(context: Context, opened: Opened, sources: Map<String, Uri>, checkActive: () -> Unit): GifDocument {
        if (opened.originals.map(Original::key).toSet() != sources.keys)
            throw IOException("Choose every matching original photo before opening the GIF.")
        for (link in opened.originals) verify(context, sources.getValue(link.key), link.source, checkActive)
        return opened.document.withPhotoTrack(GifPhotoTrack(requireNotNull(opened.document.photoTrack).frames.map { frame ->
            frame.copy(uri = sources.getValue(frame.uri).toString())
        }))
    }

    fun authorize(context: Context, document: GifDocument, acquired: MutableList<Uri>, checkActive: () -> Unit) {
        val resolver = context.contentResolver
        for (frame in requireNotNull(document.photoTrack).frames.distinctBy { it.uri to it.sourceIdentity }) {
            val uri = Uri.parse(frame.uri)
            verify(context, uri, checkNotNull(frame.sourceIdentity), checkActive)
            if (!DocumentsContract.isDocumentUri(context, uri)) continue
            if (resolver.persistedUriPermissions.none { it.uri == uri && it.isReadPermission }) {
                resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                acquired += uri
            }
            if (resolver.persistedUriPermissions.none { it.uri == uri && it.isReadPermission })
                throw IOException("An original photo could not be kept available.")
        }
    }

    private fun verify(context: Context, uri: Uri, expected: ProMaskSourceRef?, checkActive: () -> Unit): ProMaskSourceRef {
        require(uri.scheme == "content" && uri.authority?.isNotBlank() == true && !uri.toString().startsWith(URL_ROOT))
        val source = ProMaskSource.open(context, uri, 1, 1, expected, checkActive)
        return try { source.source } finally { source.bitmap.recycle() }
    }

    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
}

/** Retain source access only after the caller's existing departure transaction commits. */
internal suspend fun adoptLinkedGifSources(
    context: Context, document: GifDocument, commit: () -> Boolean
) {
    val acquired = mutableListOf<Uri>()
    var adopted = false
    try {
        withContext(Dispatchers.IO) {
            if (document.video == null) LinkedGifPhotosFile.authorize(context, document, acquired) { ensureActive() }
            else LinkedGifVideoFile.authorize(context, document, acquired) { ensureActive() }
        }
        adopted = commit()
    } finally {
        if (!adopted && acquired.isNotEmpty()) withContext(Dispatchers.IO + NonCancellable) {
            LinkedGifVideoFile.release(context, acquired)
        }
    }
}
