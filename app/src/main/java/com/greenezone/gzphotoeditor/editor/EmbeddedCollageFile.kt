package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.ByteArrayInputStream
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
import java.security.MessageDigest
import java.util.UUID

/** A sealed editable Collage recipe followed by length-bounded originals in recipe order. */
internal object EmbeddedCollageFile {
    private val magic = "GZCOLLAGE-EMBEDDED-1\n".toByteArray(Charsets.US_ASCII)
    private val artworkMagic = "GZCOLLAGE-EMBEDDED-2\n".toByteArray(Charsets.US_ASCII)
    private const val MAX_RECIPE_BYTES = CollageStore.MAX_BYTES + 96
    private const val MAX_ORIGINAL_BYTES = 128L * 1024 * 1024
    private const val MAX_VAULT_BYTES = 512L * 1024 * 1024
    private const val STORAGE_RESERVE = 72L * 1024 * 1024
    private const val FOLDER = "collage-package-sources-v1"
    private const val URI_ROOT = "collage-package-sources"
    private const val FOLDER_MAX_AGE_MS = 24L * 60 * 60 * 1000
    private val lock = Any()
    private val reservations = mutableMapOf<File, Long>()
    private val publishing = mutableSetOf<File>()

    class Export internal constructor(
        private val file: File, private val bytes: Long, private val sha256: String
    ) : java.io.Closeable {
        fun write(context: Context, uri: Uri, originals: List<Uri>, checkActive: () -> Unit) =
            VerifiedNewDocument.write(context, uri, "collage package", bytes, sha256, file::inputStream,
                checkActive, protectedOriginals = originals)

        override fun close() { file.delete() }
    }

    class Staged internal constructor(
        private val root: File,
        private val pending: File,
        private val recipe: LinkedCollageFile.Opened,
        private val names: Map<String, String>
    ) : java.io.Closeable {
        fun publish(context: Context, checkActive: () -> Unit): Published {
            val output = synchronized(lock) {
                checkActive()
                val destination = File(root, UUID.randomUUID().toString())
                if (destination.exists() || !Files.isDirectory(pending.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    throw IOException("The checked collage originals are unavailable.")
                }
                Files.move(pending.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
                reservations.remove(pending)
                publishing.add(destination)
                destination
            }
            var returned = false
            try {
                NativeWorkFiles.syncDirectory(root)
                val resolver = context.contentResolver
                val sources = names.mapValues { (_, filename) ->
                    val file = File(output, filename)
                    val uri = FileProvider.getUriForFile(context, context.packageName + ".nativework", file)
                    check(requireSource(context, uri))
                    resolver.openFileDescriptor(uri, "r")?.close()
                        ?: throw IOException("A copied original could not be opened.")
                    uri
                }
                val document = LinkedCollageFile.resolved(context, recipe, sources, checkActive)
                return Published(document, output).also { returned = true }
            } finally {
                if (!returned) synchronized(lock) {
                    publishing.remove(output)
                    removeBatch(output)
                }
            }
        }

        override fun close() = synchronized(lock) {
            reservations.remove(pending)
            removeBatch(pending)
        }
    }

    class Published internal constructor(val document: CollageDocument, private val folder: File) {
        fun adopted() = synchronized(lock) { publishing.remove(folder) }

        fun discardUnadopted() = synchronized(lock) {
            if (publishing.remove(folder)) removeBatch(folder)
        }
    }

    /** Recognize an atomically published original, never a pending archive entry or derived render. */
    fun requireSource(context: Context, uri: Uri): Boolean {
        val segments = uri.pathSegments
        if (uri.authority != context.packageName + ".nativework" || segments.firstOrNull() != URI_ROOT) return false
        if (uri.scheme != "content" || uri.query != null || uri.fragment != null || segments.size != 3) {
            throw NativeWorkUnavailable()
        }
        val id = segments[1]
        val filename = segments[2]
        val digest = filename.removeSuffix(".img")
        if (runCatching { UUID.fromString(id).toString() }.getOrNull() != id ||
            filename != "$digest.img" || !NativeWorkFiles.validSha(digest) ||
            uri.encodedPath != "/$URI_ROOT/$id/$filename") throw NativeWorkUnavailable()
        val root = File(context.filesDir, FOLDER)
        val folder = File(root, id)
        val file = File(folder, filename)
        if (!Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS) ||
            !Files.isDirectory(folder.toPath(), LinkOption.NOFOLLOW_LINKS) ||
            !NativeWorkFiles.regular(file) || file.length() !in 1L..ProMaskSource.MAX_BYTES) throw NativeWorkUnavailable()
        return true
    }

    fun packagedArtworkCandidates(context: Context, digest: String): List<File> = synchronized(lock) {
        require(NativeWorkFiles.validSha(digest))
        val root = File(context.filesDir, FOLDER)
        if (!Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS)) return@synchronized emptyList()
        root.listFiles().orEmpty().asSequence()
            .filter { it !in publishing && isOwnedBatch(it) }
            .map { File(it, "$digest.sticker") }
            .filter { NativeWorkFiles.regular(it) && it.length() in 1L..RegularCustomStickerStore.MAX_ENCODED }
            .toList()
    }

    private fun isOwnedBatch(folder: File): Boolean =
        Files.isDirectory(folder.toPath(), LinkOption.NOFOLLOW_LINKS) &&
            runCatching { UUID.fromString(folder.name).toString() }.getOrNull() == folder.name

    private fun artworkIds(document: CollageDocument): List<String> =
        document.photos.asSequence().flatMap { it.edits.creative.stickers.asSequence() }
            .filter { it.artwork.pack == RegularCustomStickerStore.PACK_ID }
            .map(StickerOverlay::artworkSha256).distinct().sorted().toList()

    fun create(context: Context, document: CollageDocument, checkActive: () -> Unit): Export {
        val ids = artworkIds(document)
        if (ids.size > 128) throw IOException("This collage includes too many different custom stickers.")
        val artworkStore = RegularCustomStickerStore(context)
        val art = ids.associateWith { artworkStore.portable(it, checkActive) }
        val includesArtwork = art.isNotEmpty()
        val payload = LinkedCollageFile.create(context, document, includesArtwork, checkActive)
        val recipe = decodeRecipe(context, payload, includesArtwork, checkActive)
        val originals = recipe.document.photos.zip(document.photos).associate { (portable, photo) ->
            portable.uri to Uri.parse(photo.uri)
        }
        val total = mediaBytes(recipe, art.values.sumOf { it.length })
        val overhead = payload.size + magic.size + 4L + art.size * Long.SIZE_BYTES
        if (context.cacheDir.usableSpace - STORAGE_RESERVE < total + overhead) {
            throw IOException("There is not enough free storage to prepare the collage package.")
        }
        val export = File.createTempFile("collage-package-", ".stage", context.cacheDir)
        try {
            val fileDigest = MessageDigest.getInstance("SHA-256")
            FileOutputStream(export).use { file ->
                val output = DataOutputStream(java.security.DigestOutputStream(file, fileDigest).buffered(65_536))
                output.write(if (includesArtwork) artworkMagic else magic)
                output.writeInt(payload.size)
                output.write(payload)
                for (original in art.values) output.writeLong(original.length)
                for (link in recipe.links) {
                    checkActive()
                    val input = context.contentResolver.openInputStream(originals.getValue(link.key))
                        ?: throw IOException("An original photo could not be opened.")
                    input.use {
                        transfer(it, output, link.expected.bytes, link.expected.sha256, checkActive)
                        if (it.read() != -1) throw IOException("An original photo changed during package preparation.")
                    }
                }
                for ((sha, original) in art) original.source().use {
                    transfer(it, output, original.length, sha, checkActive)
                    if (it.read() != -1) throw IOException("An original sticker changed during package preparation.")
                }
                output.flush()
                file.fd.sync()
            }
            checkActive()
            return Export(export, export.length(), hex(fileDigest.digest()))
        } catch (failure: Throwable) {
            export.delete()
            throw failure
        }
    }

    fun open(context: Context, stream: InputStream, checkActive: () -> Unit): Staged =
        open(context, stream, RegularBundledTypeface::verify, checkActive)

    internal fun open(
        context: Context, stream: InputStream, verifyTypeface: (TextFont, Boolean, Boolean) -> Unit, checkActive: () -> Unit
    ): Staged {
        val input = DataInputStream(stream.buffered(65_536))
        checkActive()
        val header = ByteArray(magic.size)
        input.readFully(header)
        val includesArtwork = header.contentEquals(artworkMagic)
        if (!includesArtwork && !header.contentEquals(magic))
            throw IOException("Choose a collage package created by GZ Editor Pro.")
        val size = input.readInt()
        if (size !in 1..MAX_RECIPE_BYTES) throw IOException("The collage package recipe is too large.")
        val payload = ByteArray(size)
        input.readFully(payload)
        val recipe = decodeRecipe(context, payload, includesArtwork, checkActive, verifyTypeface)
        val ids = artworkIds(recipe.document)
        if (includesArtwork != ids.isNotEmpty() || ids.size > 128) {
            throw IOException("The collage package sticker list is invalid.")
        }
        val art = ids.associateWith {
            input.readLong().also { count ->
                if (count !in 1L..RegularCustomStickerStore.MAX_ENCODED)
                    throw IOException("A packaged sticker exceeds its byte limit.")
            }
        }
        val total = mediaBytes(recipe, art.values.sum())
        val root = File(context.filesDir, FOLDER)
        val batch = openBatch(root, total, checkActive)
        try {
            val names = recipe.links.associate { link ->
                checkActive()
                val filename = link.expected.sha256 + ".img"
                val file = File(batch, filename)
                FileOutputStream(file).use { output ->
                    transfer(input, output, link.expected.bytes, link.expected.sha256, checkActive)
                    output.fd.sync()
                }
                val proof = android.graphics.ImageDecoder.createSource(file)
                var dimensions: ProPixelSize? = null
                val image = ImagePipeline.decodeSource(proof, 256, 65_536L) { width, height ->
                    dimensions = ProPixelSize(width, height)
                }
                image.recycle()
                if (dimensions != link.expected.size) throw IOException("A packaged original has different dimensions.")
                link.key to filename
            }
            val artworkStore = RegularCustomStickerStore(context)
            for ((sha, count) in art) {
                checkActive()
                val file = File(batch, "$sha.sticker")
                FileOutputStream(file).use { output ->
                    transfer(input, output, count, sha, checkActive)
                    output.fd.sync()
                }
                artworkStore.validatePackaged(file, sha, count, checkActive)
            }
            if (input.read() != -1) throw IOException("The collage package contains unexpected data.")
            NativeWorkFiles.syncDirectory(batch)
            checkActive()
            return Staged(root, batch, recipe, names)
        } catch (failure: Throwable) {
            synchronized(lock) {
                reservations.remove(batch)
                removeBatch(batch)
            }
            throw failure
        }
    }

    private fun decodeRecipe(
        context: Context, bytes: ByteArray, includesArtwork: Boolean, checkActive: () -> Unit,
        verifyTypeface: ((TextFont, Boolean, Boolean) -> Unit)? = null
    ): LinkedCollageFile.Opened {
        require(bytes.size in 1..MAX_RECIPE_BYTES)
        val recipe = ByteArrayInputStream(bytes).use {
            LinkedCollageFile.readRecipe(context, it, includesArtwork, verifyTypeface, checkActive)
        }
        if (recipe.links.isEmpty() || recipe.links.map { it.expected.sha256 }.toSet().size != recipe.links.size) {
            throw IOException("The collage package original list is inconsistent.")
        }
        return recipe
    }

    private fun mediaBytes(recipe: LinkedCollageFile.Opened, artwork: Long): Long {
        val total = recipe.links.sumOf { it.expected.bytes } + artwork
        if (total > MAX_ORIGINAL_BYTES) throw IOException("Collage packages support up to 128 MB of unique originals.")
        return total
    }

    private fun openBatch(root: File, total: Long, checkActive: () -> Unit): File = synchronized(lock) {
        checkActive()
        NativeWorkFiles.mkdir(root)
        if (!Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("The collage source folder is unavailable.")
        }
        NativeWorkFiles.syncDirectory(checkNotNull(root.parentFile))
        val children = root.listFiles() ?: throw IOException("The collage source folder could not be read.")
        var used = reservations.values.sum()
        val cutoff = System.currentTimeMillis() - FOLDER_MAX_AGE_MS
        for (folder in children) {
            if (folder in reservations || !Files.isDirectory(folder.toPath(), LinkOption.NOFOLLOW_LINKS)) continue
            if (folder.name.startsWith("stage-") &&
                runCatching { UUID.fromString(folder.name.removePrefix("stage-")).toString() }.getOrNull() ==
                    folder.name.removePrefix("stage-") && folder.lastModified() < cutoff) removeBatch(folder)
            else used += requireNotNull(folder.listFiles()).filter { NativeWorkFiles.regular(it) }.sumOf(File::length)
        }
        if (used > MAX_VAULT_BYTES - total || root.usableSpace - STORAGE_RESERVE - reservations.values.sum() < total) {
            throw IOException("There is not enough storage to keep the collage originals.")
        }
        val pending = File(root, "stage-" + UUID.randomUUID())
        if (!pending.mkdir()) throw IOException("Could not prepare storage for the collage originals.")
        reservations[pending] = total
        pending
    }

    private fun transfer(
        input: InputStream, output: OutputStream, bytes: Long, sha256: String, checkActive: () -> Unit
    ) {
        val buffer = ByteArray(65_536)
        val digest = MessageDigest.getInstance("SHA-256")
        var remaining = bytes
        while (remaining > 0) {
            checkActive()
            val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (count <= 0) throw IOException("A collage original is incomplete.")
            output.write(buffer, 0, count)
            digest.update(buffer, 0, count)
            remaining -= count
        }
        if (hex(digest.digest()) != sha256) throw IOException("A collage original does not match the recipe.")
    }

    private fun removeBatch(folder: File) {
        if (!Files.isDirectory(folder.toPath(), LinkOption.NOFOLLOW_LINKS)) return
        folder.listFiles()?.forEach { file ->
            if (NativeWorkFiles.regular(file) && file.extension in setOf("img", "sticker") &&
                NativeWorkFiles.validSha(file.nameWithoutExtension)) file.delete()
        }
        folder.delete()
    }

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") {
        val value = it.toInt() and 255
        "0123456789abcdef"[value ushr 4].toString() + "0123456789abcdef"[value and 15]
    }
}
