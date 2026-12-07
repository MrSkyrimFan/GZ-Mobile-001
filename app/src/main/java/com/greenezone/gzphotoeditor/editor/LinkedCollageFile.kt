package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.MessageDigest

/** A portable Collage recipe with exact source fingerprints and no device-local URI strings. */
internal object LinkedCollageFile {
    private val magic = "GZCOLLAGE-LINK-1\n".toByteArray(Charsets.US_ASCII)
    private const val DIGEST_BYTES = 32
    private const val PLACEHOLDER = "content://com.greenezone.gzphotoeditor.collage-linked/source/"
    const val MIME = "application/octet-stream"
    private val maximumSize = CollageStore.MAX_BYTES + DIGEST_BYTES + magic.size

    data class Link(val key: String, val expected: ProMaskSourceRef, val tileCount: Int)
    data class Opened(val document: CollageDocument, val links: List<Link>)

    fun create(context: Context, original: CollageDocument, checkActive: () -> Unit): ByteArray =
        create(context, original, includesArtwork = false, checkActive = checkActive)

    fun create(context: Context, original: CollageDocument, includesArtwork: Boolean, checkActive: () -> Unit): ByteArray {
        validateArtwork(context, original, includesArtwork)
        val fingerprints = mutableMapOf<String, ProMaskSourceRef>()
        val labels = mutableMapOf<ProMaskSourceRef, String>()
        val captured = original.copy(photos = original.photos.map { photo ->
            checkActive()
            val proof = fingerprints[photo.uri] ?: verifyPhoto(context, Uri.parse(photo.uri),
                photo.sourceIdentity, checkActive).also { fingerprints[photo.uri] = it }
            if (photo.sourceIdentity != null && photo.sourceIdentity != proof) {
                throw IOException("One collage source no longer matches its saved identity.")
            }
            val key = labels.getOrPut(proof) { PLACEHOLDER + (labels.size + 1) }
            photo.copy(uri = key, sourceIdentity = proof)
        })
        val payload = CollageStore.encode(captured).toByteArray(Charsets.UTF_8)
        return magic + digest(payload) + payload
    }

    fun open(context: Context, stream: InputStream, checkActive: () -> Unit): Opened =
        open(context, stream, includesArtwork = false, checkActive = checkActive)

    fun open(context: Context, stream: InputStream, includesArtwork: Boolean, checkActive: () -> Unit): Opened =
        readRecipe(context, stream, includesArtwork, RegularBundledTypeface::verifyNotoNaskhArabic, checkActive)

    internal fun readRecipe(
        context: Context, stream: InputStream, includesArtwork: Boolean,
        verifyTypeface: ((Boolean, Boolean) -> Unit)?, checkActive: () -> Unit
    ): Opened {
        val bytes = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(32_768)
        while (true) {
            checkActive()
            val count = stream.read(buffer, 0, minOf(buffer.size, maximumSize - bytes.size() + 1))
            if (count < 0) break
            if (count == 0) throw IOException("The linked collage file did not supply bytes.")
            if (bytes.size() + count > maximumSize) throw IOException("The linked collage file is too large.")
            bytes.write(buffer, 0, count)
        }
        val raw = bytes.toByteArray()
        val payloadAt = magic.size + DIGEST_BYTES
        if (raw.size <= payloadAt || !raw.copyOfRange(0, magic.size).contentEquals(magic)) {
            throw IOException("Choose a linked collage file created by GZ Editor Pro.")
        }
        val payload = raw.copyOfRange(payloadAt, raw.size)
        if (!MessageDigest.isEqual(raw.copyOfRange(magic.size, payloadAt), digest(payload))) {
            throw IOException("The linked collage file is incomplete or changed.")
        }
        val decoded = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(payload)).toString()
        val document = CollageStore.decode(decoded) ?: throw IOException("The linked collage recipe could not be read.")
        validateArtwork(context, document, includesArtwork)
        val byKey = document.photos.groupBy { it.uri }
        val links = byKey.entries.mapIndexed { index, (key, photos) ->
            val proof = photos.first().sourceIdentity
            if (key != PLACEHOLDER + (index + 1) || proof == null || photos.any { it.sourceIdentity != proof }) {
                throw IOException("The linked collage source inventory is invalid.")
            }
            Link(key, proof, photos.size)
        }
        if (links.map { it.expected }.toSet().size != links.size) {
            throw IOException("The linked collage contains duplicate source identities.")
        }
        if (verifyTypeface != null) {
            verifyPortableFonts(document.photos.asSequence().map { it.edits }, verifyTypeface, checkActive)
        }
        return Opened(document, links)
    }

    fun verifyPhoto(context: Context, uri: Uri, expected: ProMaskSourceRef?, checkActive: () -> Unit): ProMaskSourceRef {
        require(uri.scheme == "content" && uri.authority?.isNotBlank() == true && !uri.toString().startsWith(PLACEHOLDER))
        val original = ProMaskSource.open(context, uri, 256, 65_536L, expected, checkActive)
        original.bitmap.recycle()
        return original.source
    }

    fun resolved(context: Context, opened: Opened, sources: Map<String, Uri>, checkActive: () -> Unit): CollageDocument {
        if (sources.keys != opened.links.map { it.key }.toSet()) throw IOException("Choose each original photo to open the collage.")
        for (link in opened.links) verifyPhoto(context, sources.getValue(link.key), link.expected, checkActive)
        return opened.document.copy(photos = opened.document.photos.map { photo ->
            photo.copy(uri = sources.getValue(photo.uri).toString())
        })
    }

    fun authorizeRestore(
        context: Context, document: CollageDocument, acquired: MutableList<Uri>, checkActive: () -> Unit
    ) {
        val resolver = context.contentResolver
        verifyDuringRestore(document, verify = { uri, proof ->
            verifyPhoto(context, uri, proof, checkActive)
        }, retainGrants = { uris ->
            val needed = uris.filter { DocumentsContract.isDocumentUri(context, it) }
            val initialGrantCount = acquired.size
            for (uri in needed) {
                checkActive()
                if (resolver.persistedUriPermissions.none { it.isReadPermission && it.uri == uri }) {
                    resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    acquired += uri
                }
            }
            val readable = resolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri }.toSet()
            if (!readable.containsAll(needed)) throw IOException("An original photo could not be kept available.")
            acquired.size != initialGrantCount
        })
        checkActive()
    }

    internal fun verifyDuringRestore(
        document: CollageDocument,
        verify: (Uri, ProMaskSourceRef) -> Unit,
        retainGrants: (Set<Uri>) -> Boolean
    ) {
        val originals = document.photos.map { Uri.parse(it.uri) to checkNotNull(it.sourceIdentity) }.distinct()
        originals.forEach { (uri, proof) -> verify(uri, proof) }
        if (retainGrants(originals.mapTo(mutableSetOf()) { it.first })) {
            // A later grant can change an original that passed an earlier check.
            originals.forEach { (uri, proof) -> verify(uri, proof) }
        }
    }

    fun releaseRestoreGrants(context: Context, acquired: List<Uri>) {
        for (uri in acquired) try {
            context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) { }
    }

    fun writeFresh(context: Context, uri: Uri, bytes: ByteArray, originals: List<Uri>, checkActive: () -> Unit) {
        require(bytes.size in 1..maximumSize)
        VerifiedNewDocument.write(context, uri, "linked collage", bytes.size.toLong(),
            NativeWorkFiles.digest(bytes), { bytes.inputStream() }, checkActive, protectedOriginals = originals)
    }

    private fun validateArtwork(context: Context, document: CollageDocument, includesArtwork: Boolean) {
        val artwork = document.photos.flatMap { it.edits.creative.stickers }
        if (artwork.isEmpty()) return
        val library = RegularStickerLibrary.load(context)
        if (artwork.any { sticker ->
                when (sticker.artwork.pack) {
                    RegularStickerLibrary.PACK_ID -> library.entry(sticker.artwork)?.sha256 != sticker.artworkSha256
                    RegularCustomStickerStore.PACK_ID -> !includesArtwork || sticker.artwork.artwork != sticker.artworkSha256
                    else -> true
                }
            }) {
            throw IOException("This linked collage requires artwork outside the installed sticker pack.")
        }
    }

    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
}
