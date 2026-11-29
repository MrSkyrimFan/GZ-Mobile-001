package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.UUID

internal object RegularPortablePhotoFile {
    const val MIME = "application/vnd.gzeditor.regular-photo-package"
    private val magic = "GZREGULAR-PHOTO-1\n".toByteArray(Charsets.US_ASCII)
    private val artworkMagic = "GZREGULAR-PHOTO-2\n".toByteArray(Charsets.US_ASCII)
    private val linkedMagic = "GZREGULAR-PHOTO-3\n".toByteArray(Charsets.US_ASCII)
    private const val MAX_ORIGINAL_BYTES = 56L * 1024 * 1024
    private const val MAX_TOTAL_MEDIA_BYTES = 112L * 1024 * 1024
    private const val MAX_ARTWORKS = 82 * StickerOverlay.LIMIT
    private const val MAX_PACKAGE_BYTES =
        MAX_TOTAL_MEDIA_BYTES + RegularPortablePhotoRecipe.MAX_BYTES + MAX_ARTWORKS * 72L + 256
    private const val VAULT_LIMIT = 512L * 1024 * 1024
    private const val STORAGE_RESERVE = 72L * 1024 * 1024
    private const val FOLDER = "regular-package-sources-v1"
    private const val NAME = "original.photo"
    private const val PROOF = "original.sha256"
    private const val URI_ROOT = "regular-package-sources"
    private const val READY_ARTWORK = "artwork.ready"
    private const val ACCEPTED_ARTWORK = "artwork.accepted"
    private val lock = Any()
    private val reservations = mutableMapOf<File, Long>()
    private val publishingArtwork = mutableSetOf<File>()

    data class Fingerprint(val sha: String, val bytes: Long) {
        init { require(NativeWorkFiles.validSha(sha) && bytes in 1L..MAX_ORIGINAL_BYTES) }
    }

    data class LinkedOriginal(
        val recipeSha: String,
        val original: Fingerprint,
        val artwork: Map<String, Long>
    )

    class LinkedOriginalRequired(val link: LinkedOriginal) : IOException("Choose this photo package's exact original.")
    class LinkedOriginalMismatch : IOException("That file does not match this photo package's original.")
    class LinkedPackageChanged : IOException("The photo package changed. Open it again.")

    class Export internal constructor(
        private val file: File, private val sha: String, private val source: Uri
    ) : Closeable {
        fun write(context: Context, uri: Uri, checkActive: () -> Unit) {
            val privateProvider = context.packageName + ".nativework"
            if (uri.authority?.substringAfterLast('@').equals(privateProvider, ignoreCase = true)) {
                throw IOException("Choose a destination outside the app's private files.")
            }
            VerifiedNewDocument.writeBounded(context, uri, "photo package", file.length(), sha,
                file::inputStream, checkActive, MAX_PACKAGE_BYTES, listOf(source))
        }

        override fun close() { file.delete() }
    }

    class Imported internal constructor(
        val recipe: RegularPortablePhotoRecipe,
        val uri: Uri,
        val precision: RegularPrecisionSource.Identity?,
        val original: Fingerprint,
        private val directory: File,
        private val artwork: Set<String>
    ) : Closeable {
        private var installing = false
        private var adopted = false
        private var closed = false

        fun beginInstallation(): Boolean = synchronized(lock) {
            if (closed || adopted || installing) return@synchronized false
            installing = true
            true
        }

        fun previewStickers(context: Context): RegularStickerBitmaps? {
            if (artwork.isEmpty()) return null
            val installed = regularStickerBitmaps(context)
            val stickers = RegularCustomStickerStore(context)
            return RegularStickerBitmaps { layer, checkActive ->
                if (layer.artwork.pack != RegularCustomStickerStore.PACK_ID) {
                    installed.verifyAndRead(layer, checkActive)
                } else {
                    val digest = layer.artworkSha256
                    if (digest !in artwork) throw NativeWorkUnavailable()
                    stickers.previewPackagedBitmap(artworkFile(directory, digest), digest, checkActive)
                }
            }
        }

        fun prepareAdoption() = synchronized(lock) {
            if (artwork.isEmpty()) return@synchronized
            if (directory !in publishingArtwork) throw NativeWorkUnavailable()
            val marker = File(directory, READY_ARTWORK)
            if (!marker.createNewFile()) throw NativeWorkUnavailable()
            try {
                FileOutputStream(marker).use { it.fd.sync() }
                NativeWorkFiles.syncDirectory(directory)
            } catch (failure: Throwable) {
                marker.delete()
                throw failure
            }
        }

        fun adopted() = synchronized(lock) {
            // The durable workspace owns these files even if the optional marker
            // update needs to finish when it next restores the original.
            adopted = true
            try {
                if (artwork.isNotEmpty()) acceptArtwork(directory)
            } catch (_: IOException) {
            } catch (_: SecurityException) {
            } catch (_: android.system.ErrnoException) {
            } finally {
                publishingArtwork.remove(directory)
            }
        }

        fun finishInstallation() = synchronized(lock) {
            installing = false
            close()
        }

        override fun close() = synchronized(lock) {
            if (!installing && !closed) {
                closed = true
                publishingArtwork.remove(directory)
                if (!adopted) remove(directory)
            }
        }
    }

    fun create(
        context: Context, source: Uri, recipe: RegularPortablePhotoRecipe,
        expectedOriginal: Fingerprint, withOriginal: Boolean = true, checkActive: () -> Unit
    ): Export {
        require(source.scheme == "content")
        recipe.precisionProof(expectedOriginal.sha, expectedOriginal.bytes)
        val cache = context.cacheDir
        recipe.validateBundledArtwork(context, checkActive)
        val recipeBytes = recipe.encode(checkActive)
        val store = RegularCustomStickerStore(context)
        val art = recipe.customArtworkIds().associateWith { store.portable(it, checkActive) }
        val artworkBytes = art.values.sumOf { it.length }
        if (art.size > MAX_ARTWORKS || expectedOriginal.bytes + artworkBytes > MAX_TOTAL_MEDIA_BYTES) throw NativeWorkLimit()
        val requiredSpace = (if (withOriginal) 2 * expectedOriginal.bytes else 0L) +
            artworkBytes + recipeBytes.size + art.size * 72L + 256
        if (cache.usableSpace - STORAGE_RESERVE < requiredSpace) {
            throw IOException("Not enough free space to prepare this photo package.")
        }
        val captured = if (withOriginal) File.createTempFile("regular-original-", ".part", cache) else null
        var archive: File? = null
        try {
            val exact = requireNotNull(context.contentResolver.openInputStream(source)).use { input ->
                if (captured == null) capture(input, null, expectedOriginal.bytes, checkActive)
                else captured.outputStream().buffered(65_536).use { output ->
                    capture(input, output, expectedOriginal.bytes, checkActive)
                }
            }
            if (exact != expectedOriginal) {
                throw IOException("The original changed after opening. Reopen the intended photo to create its package.")
            }
            val path = File.createTempFile("regular-package-", ".part", cache).also { archive = it }
            val hash = MessageDigest.getInstance("SHA-256")
            FileOutputStream(path).use { raw ->
                val out = DataOutputStream(DigestOutputStream(raw, hash).buffered(65_536))
                out.write(when {
                    !withOriginal -> linkedMagic
                    art.isEmpty() -> magic
                    else -> artworkMagic
                })
                out.writeInt(recipeBytes.size)
                out.write(NativeWorkFiles.digest(recipeBytes).toByteArray(Charsets.US_ASCII))
                out.write(recipeBytes)
                out.writeLong(exact.bytes)
                out.write(exact.sha.toByteArray(Charsets.US_ASCII))
                if (!withOriginal || art.isNotEmpty()) {
                    out.writeInt(art.size)
                    for ((sha, entry) in art) {
                        out.write(sha.toByteArray(Charsets.US_ASCII))
                        out.writeLong(entry.length)
                    }
                }
                captured?.inputStream()?.use { input ->
                    if (copyExact(input, out, exact.bytes, checkActive) != exact.sha || input.read() != -1) {
                        throw IOException("The captured original changed before packaging.")
                    }
                }
                for ((sha, entry) in art) {
                    entry.source().use { input ->
                        if (copyExact(input, out, entry.length, checkActive) != sha || input.read() != -1) {
                            throw IOException("A custom sticker changed before the photo package was written.")
                        }
                    }
                }
                out.flush()
                raw.fd.sync()
            }
            checkActive()
            return Export(path, hash.digest().hex(), source).also { archive = null }
        } finally {
            captured?.delete()
            archive?.delete()
        }
    }

    fun open(context: Context, source: Uri, checkActive: () -> Unit): Imported {
        require(source.scheme == "content")
        return requireNotNull(context.contentResolver.openInputStream(source)).use { stream ->
            open(context, stream, checkActive)
        }
    }

    fun open(context: Context, stream: InputStream, checkActive: () -> Unit): Imported =
        read(context, stream, null, null, checkActive)

    fun openLinked(
        context: Context, packageUri: Uri, originalUri: Uri, expectedLink: LinkedOriginal, checkActive: () -> Unit
    ): Imported {
        require(packageUri.scheme == "content" && originalUri.scheme == "content")
        return requireNotNull(context.contentResolver.openInputStream(packageUri)).use { stream ->
            read(context, stream, originalUri, expectedLink, checkActive)
        }
    }

    private fun read(
        context: Context, stream: InputStream, linkedUri: Uri?, expectedLink: LinkedOriginal?, checkActive: () -> Unit
    ): Imported {
        val input = DataInputStream(stream.buffered(65_536))
        checkActive()
        val header = input.readBytesExactly(magic.size)
        val linked = header.contentEquals(linkedMagic)
        val containsArtwork = header.contentEquals(artworkMagic)
        if (!linked && !containsArtwork && !header.contentEquals(magic)) {
            throw IOException("This is not a supported Regular photo package.")
        }
        if (!linked && expectedLink != null) throw LinkedPackageChanged()
        val count = input.readInt()
        if (count !in 1..RegularPortablePhotoRecipe.MAX_BYTES) throw IOException("The photo recipe exceeds its budget.")
        val recipeHash = input.readSha()
        val recipeBytes = ByteArray(count)
        var offset = 0
        while (offset < recipeBytes.size) {
            checkActive()
            val chunk = minOf(65_536, recipeBytes.size - offset)
            input.readFully(recipeBytes, offset, chunk)
            offset += chunk
        }
        if (NativeWorkFiles.digest(recipeBytes) != recipeHash) throw IOException("The photo recipe checksum changed.")
        val recipe = RegularPortablePhotoRecipe.decode(recipeBytes, checkActive)
        recipe.validateBundledArtwork(context, checkActive)
        val bytes = input.readLong()
        if (bytes !in 1L..MAX_ORIGINAL_BYTES) throw IOException("The original exceeds the photo package byte budget.")
        val expected = input.readSha()
        val proof = recipe.precisionProof(expected, bytes)
        val artworkIds = recipe.customArtworkIds()
        val artwork = linkedMapOf<String, Long>()
        if (containsArtwork || linked) {
            val artworkCount = input.readInt()
            if (artworkCount !in 0..MAX_ARTWORKS || artworkCount != artworkIds.size ||
                containsArtwork && artworkCount == 0) throw NativeWorkUnavailable()
            for (id in artworkIds) {
                checkActive()
                if (input.readSha() != id) throw NativeWorkUnavailable()
                val size = input.readLong()
                if (size !in 1L..RegularCustomStickerStore.MAX_ENCODED) throw NativeWorkUnavailable()
                artwork[id] = size
            }
        } else if (artworkIds.isNotEmpty()) throw NativeWorkUnavailable()
        val mediaBytes = bytes + artwork.values.sum()
        if (mediaBytes > MAX_TOTAL_MEDIA_BYTES) throw NativeWorkLimit()
        if (linked) {
            val link = LinkedOriginal(recipeHash, Fingerprint(expected, bytes), artwork.toMap())
            if (linkedUri == null) throw LinkedOriginalRequired(link)
            if (link != expectedLink) throw LinkedPackageChanged()
        }
        val app = context.applicationContext
        val root = File(app.filesDir, FOLDER)
        val staging = reserve(root, mediaBytes, checkActive)
        var final: File? = null
        try {
            val stagedOriginal = File(staging, NAME)
            FileOutputStream(stagedOriginal).use { raw ->
                val output = raw.buffered(65_536)
                if (linkedUri == null) {
                    if (copyExact(input, output, bytes, checkActive) != expected) {
                        throw IOException("The package original checksum changed.")
                    }
                } else {
                    val exact = context.contentResolver.openInputStream(linkedUri)?.use { original ->
                        capture(original, output, bytes, checkActive)
                    }
                    if (exact != Fingerprint(expected, bytes)) throw LinkedOriginalMismatch()
                }
                output.flush()
                raw.fd.sync()
            }
            val stickerStore = RegularCustomStickerStore(app)
            for ((id, countBytes) in artwork) {
                checkActive()
                val destination = artworkFile(staging, id)
                FileOutputStream(destination).use { raw ->
                    val output = raw.buffered(65_536)
                    if (copyExact(input, output, countBytes, checkActive) != id) {
                        throw IOException("A packaged sticker checksum changed.")
                    }
                    output.flush()
                    raw.fd.sync()
                }
                stickerStore.validatePackaged(destination, id, countBytes, checkActive)
            }
            if (input.read() != -1) throw IOException("The package contains unexpected trailing bytes.")
            FileOutputStream(File(staging, PROOF)).use { metadata ->
                metadata.write((expected + "\n" + bytes + "\n" + recipe.width + "\n" + recipe.height + "\n")
                    .toByteArray(Charsets.US_ASCII))
                metadata.fd.sync()
            }
            NativeWorkFiles.syncDirectory(staging)
            checkActive()
            val output = synchronized(lock) {
                val target = File(root, UUID.randomUUID().toString())
                if (target.exists()) throw IOException("A new photo package could not be allocated.")
                Files.move(staging.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                reservations.remove(staging)
                if (artwork.isNotEmpty()) publishingArtwork.add(target)
                target
            }.also { final = it }
            NativeWorkFiles.syncDirectory(root)
            val original = File(output, NAME)
            val uri = FileProvider.getUriForFile(app, app.packageName + ".nativework", original)
            checkActive()
            return Imported(recipe, uri, proof, Fingerprint(expected, bytes), output, artwork.keys.toSet()).also { final = null }
        } finally {
            synchronized(lock) {
                reservations.remove(staging)
                remove(staging)
                final?.let { unpublished ->
                    publishingArtwork.remove(unpublished)
                    remove(unpublished)
                }
            }
        }
    }

    fun retainedRasterProof(context: Context, uri: Uri): ProMaskSourceRef? {
        val segments = uri.pathSegments
        if (uri.authority != context.packageName + ".nativework" || segments.firstOrNull() != URI_ROOT) return null
        val id = segments.getOrNull(1) ?: throw NativeWorkUnavailable()
        if (uri.scheme != "content" || segments.size != 3 || uri.encodedPath != "/$URI_ROOT/$id/$NAME" ||
            uri.query != null || uri.fragment != null || UUID.fromString(id).toString() != id) throw NativeWorkUnavailable()
        val root = File(context.applicationContext.filesDir, FOLDER)
        val directory = File(root, id)
        val marker = File(directory, PROOF)
        val image = File(directory, NAME)
        if (!Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS) ||
            !Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS) ||
            !NativeWorkFiles.regular(marker) || marker.length() !in 71L..90L ||
            !NativeWorkFiles.regular(image)) throw NativeWorkUnavailable()
        val lines = marker.readLines(Charsets.US_ASCII)
        if (lines.size != 4) throw NativeWorkUnavailable()
        val bytes = lines[1].toLongOrNull()?.takeIf { it.toString() == lines[1] }
            ?: throw NativeWorkUnavailable()
        if (image.length() != bytes) throw NativeWorkUnavailable()
        val width = lines[2].toIntOrNull()?.takeIf { it in 1..65_535 && it.toString() == lines[2] }
            ?: throw NativeWorkUnavailable()
        val height = lines[3].toIntOrNull()?.takeIf { it in 1..65_535 && it.toString() == lines[3] }
            ?: throw NativeWorkUnavailable()
        return ProMaskSourceRef(lines[0], bytes, ProPixelSize(width, height))
    }

    /** Only call for a recovered, durable native workspace referring to its private original. */
    fun restoreAcceptedArtwork(context: Context, uri: Uri) = synchronized(lock) {
        if (retainedRasterProof(context, uri) == null) return@synchronized
        val directory = File(context.applicationContext.filesDir, "$FOLDER/${uri.pathSegments[1]}")
        if (directory !in publishingArtwork) acceptArtwork(directory)
    }

    private fun acceptArtwork(directory: File) {
        val ready = File(directory, READY_ARTWORK)
        if (!NativeWorkFiles.regular(ready) || ready.length() != 0L) return
        val accepted = File(directory, ACCEPTED_ARTWORK)
        Files.move(ready.toPath(), accepted.toPath(), StandardCopyOption.ATOMIC_MOVE)
        NativeWorkFiles.syncDirectory(directory)
    }

    fun packagedArtworkCandidates(context: Context, digest: String): List<File> = synchronized(lock) {
        if (!NativeWorkFiles.validSha(digest)) return@synchronized emptyList()
        val root = File(context.applicationContext.filesDir, FOLDER)
        if (!Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS)) return@synchronized emptyList()
        root.listFiles().orEmpty().asSequence().filter { folder ->
            folder !in publishingArtwork &&
                Files.isDirectory(folder.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                runCatching { UUID.fromString(folder.name).toString() == folder.name }.getOrDefault(false) &&
                NativeWorkFiles.regular(File(folder, ACCEPTED_ARTWORK)) && File(folder, ACCEPTED_ARTWORK).length() == 0L
        }.map { artworkFile(it, digest) }
            .filter { NativeWorkFiles.regular(it) && it.length() in 1L..RegularCustomStickerStore.MAX_ENCODED }
            .toList()
    }

    private fun artworkFile(folder: File, digest: String) = File(folder, "$digest.sticker")

    private fun reserve(root: File, bytes: Long, checkActive: () -> Unit): File = synchronized(lock) {
        checkActive()
        NativeWorkFiles.mkdir(root)
        if (!Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS)) throw NativeWorkUnavailable()
        NativeWorkFiles.syncDirectory(checkNotNull(root.parentFile))
        val existing = root.listFiles() ?: throw NativeWorkUnavailable()
        var stored = 0L
        for (folder in existing) {
            if (!Files.isDirectory(folder.toPath(), LinkOption.NOFOLLOW_LINKS)) continue
            if (folder in reservations) {
                stored += requireNotNull(reservations[folder])
            } else if (folder.name.startsWith(".pending-") &&
                folder.lastModified() < System.currentTimeMillis() - 24L * 60 * 60 * 1000) {
                remove(folder)
            } else {
                stored += folder.listFiles().orEmpty().asSequence()
                    .filter { NativeWorkFiles.regular(it) }.sumOf { it.length() }
            }
            if (stored > VAULT_LIMIT - bytes) throw NativeWorkLimit()
        }
        if (root.usableSpace - STORAGE_RESERVE < bytes) throw IOException("Not enough free space to retain the original.")
        Files.createTempDirectory(root.toPath(), ".pending-").toFile().also { reservations[it] = bytes }
    }

    private fun remove(folder: File) {
        if (!Files.isDirectory(folder.toPath(), LinkOption.NOFOLLOW_LINKS)) return
        File(folder, NAME).delete()
        File(folder, PROOF).delete()
        File(folder, READY_ARTWORK).delete()
        File(folder, ACCEPTED_ARTWORK).delete()
        folder.listFiles().orEmpty().filter {
            it.name.endsWith(".sticker") && NativeWorkFiles.validSha(it.name.removeSuffix(".sticker"))
        }.forEach { it.delete() }
        folder.delete()
    }

    private fun capture(input: InputStream, output: OutputStream?, maximum: Long,
        checkActive: () -> Unit): Fingerprint {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65_536)
        var total = 0L
        while (true) {
            checkActive()
            val count = input.read(buffer)
            if (count == -1) break
            if (count == 0) throw IOException("The original failed to supply photo bytes.")
            total += count
            if (total > maximum) {
                throw IOException("The original changed after opening. Reopen the intended photo to create its package.")
            }
            hash.update(buffer, 0, count)
            output?.write(buffer, 0, count)
        }
        if (total == 0L) throw IOException("The original photo is empty.")
        return Fingerprint(hash.digest().hex(), total)
    }

    private fun copyExact(input: InputStream, output: OutputStream, size: Long, checkActive: () -> Unit): String {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65_536)
        var remaining = size
        while (remaining > 0L) {
            checkActive()
            val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (count <= 0) throw IOException("The photo package ended before its exact original.")
            hash.update(buffer, 0, count)
            output.write(buffer, 0, count)
            remaining -= count
        }
        return hash.digest().hex()
    }

    private fun DataInputStream.readBytesExactly(count: Int) = ByteArray(count).also(::readFully)

    private fun DataInputStream.readSha() = readBytesExactly(64).toString(Charsets.US_ASCII).also {
        require(NativeWorkFiles.validSha(it)) { "Invalid photo package checksum." }
    }

    private fun ByteArray.hex(): String = joinToString("") {
        val value = it.toInt() and 255
        "0123456789abcdef"[value ushr 4].toString() + "0123456789abcdef"[value and 15]
    }
}
