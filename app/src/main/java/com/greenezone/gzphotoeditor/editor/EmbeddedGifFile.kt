package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.graphics.ImageDecoder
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

/** The normal linked GIF recipe followed by the original media in its exact source-slot order. */
internal object EmbeddedGifFile {
    private val magic = "GZGIF-PACKAGE-1\n".toByteArray(Charsets.US_ASCII)
    private const val MAX_RECIPE_BYTES = 2_500_000
    private const val MAX_MEDIA_BYTES = 768L * 1024 * 1024
    private val maxArchiveBytes = MAX_MEDIA_BYTES + MAX_RECIPE_BYTES + magic.size + Int.SIZE_BYTES
    private const val MAX_VAULT_BYTES = 2 * MAX_MEDIA_BYTES
    private const val RESERVE_BYTES = 72L * 1024 * 1024
    private const val STALE_STAGE_MS = 24L * 60 * 60 * 1000
    private const val DIRECTORY = "gif-package-sources-v1"
    private val lock = Any()
    private val reserved = mutableMapOf<File, Long>()
    private val cleanedExportRoots = mutableSetOf<File>()
    const val MIME = "application/octet-stream"

    internal data class Source(val key: String, val bytes: Long, val sha256: String,
        val extension: String, val photo: ProMaskSourceRef? = null)

    internal class Recipe(val document: GifDocument, val sources: List<Source>) {
        fun install(uris: Map<String, Uri>): GifDocument {
            require(uris.keys == sources.map(Source::key).toSet())
            val clip = document.video
            return if (clip != null) document.copy(video = clip.copy(uri = uris.getValue(clip.uri).toString()))
            else document.withPhotoTrack(GifPhotoTrack(requireNotNull(document.photoTrack).frames.map { frame ->
                frame.copy(uri = uris.getValue(frame.uri).toString())
            }))
        }
        fun fileName(index: Int) = "source-" + (index + 1) + "." + sources[index].extension
    }

    class Export internal constructor(private val file: File, private val bytes: Long,
        private val sha256: String, private val originals: List<Uri>) : Closeable {
        fun write(context: Context, destination: Uri, checkActive: () -> Unit) {
            require(destination.scheme == "content")
            if (destination.authority == context.packageName + ".nativework")
                throw IOException("Choose a document outside the app's original-media storage.")
            VerifiedNewDocument.writeBounded(context, destination, "GIF package", bytes, sha256,
                { file.inputStream() }, checkActive, maxArchiveBytes, protectedOriginals = originals)
        }

        override fun close() { file.delete() }
    }

    class Staged internal constructor(private val folder: File, private val recipe: Recipe) : Closeable {
        fun publish(context: Context, checkActive: () -> Unit): Published {
            val root = checkNotNull(folder.parentFile)
            val output = synchronized(lock) {
                checkActive()
                check(folder in reserved && folder.isDirectory)
                val target = File(root, UUID.randomUUID().toString())
                check(!target.exists())
                Files.move(folder.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                reserved.remove(folder)
                target
            }
            try {
                NativeWorkFiles.syncDirectory(root)
                val addresses = recipe.sources.mapIndexed { index, source ->
                    checkActive()
                    val file = File(output, recipe.fileName(index))
                    require(NativeWorkFiles.regular(file) && file.length() == source.bytes)
                    source.key to sourceUri(context, file)
                }.toMap()
                checkActive()
                val document = recipe.install(addresses)
                check(GifMath.valid(document))
                return Published(document, output, recipe)
            } catch (failure: Throwable) {
                remove(output, recipe)
                throw failure
            }
        }

        override fun close() = synchronized(lock) {
            if (reserved.remove(folder) != null) remove(folder, recipe)
        }
    }

    class Published internal constructor(val document: GifDocument, private val folder: File,
        private val recipe: Recipe) {
        private var adopted = false
        fun adopted() { adopted = true }
        fun discardUnadopted() {
            if (!adopted) remove(folder, recipe)
        }
    }

    fun create(context: Context, document: GifDocument, checkActive: () -> Unit): Export {
        val encoded = if (document.video == null)
            LinkedGifPhotosFile.create(context, document, checkActive).archiveRecipe()
        else LinkedGifVideoFile.create(context, document, checkActive).archiveRecipe()
        val recipe = readRecipe(encoded, checkActive)
        val originals = document.video?.let { clip -> mapOf(recipe.sources.single().key to Uri.parse(clip.uri)) } ?:
            requireNotNull(recipe.document.photoTrack).frames.zip(document.frames)
                .associate { (frame, uri) -> frame.uri to Uri.parse(uri) }
        val footprint = mediaSize(recipe) + encoded.size + magic.size + Int.SIZE_BYTES
        cleanOldExportStages(context.cacheDir)
        checkSpace(context.cacheDir, footprint)
        val file = File.createTempFile("gif-package-", ".stage", context.cacheDir)
        try {
            val checksum = MessageDigest.getInstance("SHA-256")
            FileOutputStream(file).use { sink ->
                val output = DataOutputStream(DigestOutputStream(sink, checksum).buffered(65_536))
                output.write(magic)
                output.writeInt(encoded.size)
                output.write(encoded)
                for (source in recipe.sources) {
                    checkActive()
                    val input = context.contentResolver.openInputStream(originals.getValue(source.key))
                        ?: throw IOException("An original GIF source cannot be opened.")
                    input.use {
                        transfer(it, output, source, checkActive)
                        verifyEnd(it, checkActive)
                    }
                }
                output.flush()
                sink.fd.sync()
            }
            checkActive()
            if (file.length() != footprint) throw IOException("The GIF package could not be verified.")
            val protected = document.video?.let { listOf(Uri.parse(it.uri)) } ?: document.frames.map(Uri::parse).distinct()
            return Export(file, footprint, checksum.digest().hex(), protected)
        } catch (failure: Throwable) {
            file.delete()
            throw failure
        }
    }

    fun open(context: Context, stream: InputStream, checkActive: () -> Unit): Staged {
        val input = DataInputStream(stream.buffered(65_536))
        checkActive()
        val marker = ByteArray(magic.size).also(input::readFully)
        if (!marker.contentEquals(magic)) throw IOException("Choose a GIF package saved with its originals.")
        val length = input.readInt()
        if (length !in 1..MAX_RECIPE_BYTES) throw IOException("The GIF package recipe is incomplete or too large.")
        val recipe = readRecipe(ByteArray(length).also(input::readFully), checkActive)
        val folder = reserve(context, mediaSize(recipe), checkActive)
        val staged = Staged(folder, recipe)
        try {
            for ((index, source) in recipe.sources.withIndex()) {
                checkActive()
                val file = File(folder, recipe.fileName(index))
                FileOutputStream(file).use { sink ->
                    val buffered = sink.buffered(65_536)
                    transfer(input, buffered, source, checkActive)
                    buffered.flush()
                    sink.fd.sync()
                }
                val photo = source.photo
                if (photo != null) {
                    val bitmap = ImagePipeline.decodeSource(ImageDecoder.createSource(file), 1, 1) { w, h ->
                        if (ProPixelSize(w, h) != photo.size) throw IOException("A packaged photo has different dimensions.")
                    }
                    bitmap.recycle()
                } else {
                    LinkedGifVideoFile.verifyMetadata(context, recipe.document, sourceUri(context, file), checkActive)
                }
            }
            verifyEnd(input, checkActive)
            NativeWorkFiles.syncDirectory(folder)
            return staged
        } catch (failure: Throwable) {
            staged.close()
            throw failure
        }
    }

    private fun readRecipe(encoded: ByteArray, checkActive: () -> Unit): Recipe {
        if (encoded.size !in 1..MAX_RECIPE_BYTES) throw IOException("The GIF package recipe exceeds its limit.")
        val input = encoded.inputStream().buffered()
        return input.use {
            if (LinkedGifPhotosFile.hasPhotoHeader(it)) {
                val photos = LinkedGifPhotosFile.open(it, checkActive)
                Recipe(photos.document, photos.originals.map { slot ->
                    Source(slot.key, slot.source.bytes, slot.source.sha256, "img", slot.source)
                })
            } else {
                val document = LinkedGifVideoFile.open(it, checkActive)
                val clip = checkNotNull(document.video)
                val original = checkNotNull(clip.fingerprint)
                Recipe(document, listOf(Source(clip.uri, original.bytes, original.sha256,
                    if (clip.isGif) "gif" else "video")))
            }
        }
    }

    private fun mediaSize(recipe: Recipe): Long {
        val size = recipe.sources.sumOf(Source::bytes)
        if (size !in 1..MAX_MEDIA_BYTES) throw IOException("GIF packages support up to 768 MiB of originals.")
        return size
    }

    private fun reserve(context: Context, bytes: Long, checkActive: () -> Unit): File = synchronized(lock) {
        checkActive()
        val root = File(context.filesDir, DIRECTORY)
        NativeWorkFiles.mkdir(root)
        require(Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS))
        NativeWorkFiles.syncDirectory(context.filesDir)
        val inProgress = reserved.values.sum()
        val cutoff = System.currentTimeMillis() - STALE_STAGE_MS
        var retained = inProgress
        for (batch in root.listFiles() ?: throw IOException("The GIF package storage is unavailable.")) {
            if (batch in reserved || !Files.isDirectory(batch.toPath(), LinkOption.NOFOLLOW_LINKS)) continue
            val media = batch.listFiles() ?: throw IOException("A stored GIF project source cannot be read.")
            val temporary = batch.name.removePrefix("stage-")
            if (temporary != batch.name && validId(temporary) && batch.lastModified() < cutoff &&
                media.all { NativeWorkFiles.regular(it) && it.name.matches(Regex("source-[1-9][0-9]*\\.(img|gif|video)")) }) {
                media.forEach(File::delete)
                batch.delete()
            }
            if (batch.exists()) retained += media.filter(NativeWorkFiles::regular).sumOf(File::length)
        }
        if (retained > MAX_VAULT_BYTES - bytes) throw IOException("There is not enough room to keep another GIF package.")
        checkSpace(root, bytes + inProgress)
        val folder = File(root, "stage-" + UUID.randomUUID())
        if (!folder.mkdir()) throw IOException("Cannot prepare storage for the GIF package.")
        reserved[folder] = bytes
        folder
    }

    private fun transfer(input: InputStream, output: OutputStream, source: Source, checkActive: () -> Unit) {
        val buffer = ByteArray(65_536)
        val digest = MessageDigest.getInstance("SHA-256")
        var remaining = source.bytes
        while (remaining > 0) {
            checkActive()
            val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (count <= 0) throw IOException("An original in this GIF package is incomplete.")
            output.write(buffer, 0, count)
            digest.update(buffer, 0, count)
            remaining -= count
        }
        if (digest.digest().hex() != source.sha256) throw IOException("An original in this GIF package has changed.")
    }

    private fun verifyEnd(input: InputStream, checkActive: () -> Unit) {
        checkActive()
        if (input.read() != -1) throw IOException("The GIF package contains unexpected data.")
    }

    private fun cleanOldExportStages(root: File) = synchronized(lock) {
        if (cleanedExportRoots.add(root)) {
            val cutoff = System.currentTimeMillis() - STALE_STAGE_MS
            root.listFiles()?.filter { file ->
                NativeWorkFiles.regular(file) && file.name.matches(Regex("gif-package-[0-9]+\\.stage")) &&
                    file.lastModified() < cutoff
            }?.forEach(File::delete)
        }
    }

    private fun checkSpace(folder: File, bytes: Long) {
        if (folder.usableSpace - RESERVE_BYTES < bytes) throw IOException("There is not enough free storage for the GIF package.")
    }

    private fun sourceUri(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, context.packageName + ".nativework", file)

    private fun remove(folder: File, recipe: Recipe) {
        recipe.sources.indices.forEach { File(folder, recipe.fileName(it)).delete() }
        folder.delete()
    }

    private fun validId(value: String) = runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 255) }
}
