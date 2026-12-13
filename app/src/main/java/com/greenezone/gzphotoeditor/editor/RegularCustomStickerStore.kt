package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.OpenableColumns
import android.system.Os
import android.util.LruCache
import androidx.core.util.AtomicFile
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.Locale
import org.json.JSONObject

/** Exact private PNG/WebP originals. Retirement changes visibility only. */
internal class RegularCustomStickerStore(private val context: Context) {
    private val directory = File(context.filesDir, "regular-custom-stickers-v1")

    class Prepared internal constructor(
        internal val stage: File, val choice: RegularStickerChoice, internal val bytes: Long
    ) : Closeable {
        override fun close() { stage.delete() }
    }

    private data class Record(val choice: RegularStickerChoice, val bytes: Long, val active: Boolean)
    private class ArtworkMismatch(message: String) : IOException(message)

    data class Listing(val active: List<RegularStickerChoice>, val retired: List<RegularStickerChoice>)

    data class RepairTarget internal constructor(val choice: RegularStickerChoice, internal val bytes: Long)

    class PortableArtwork internal constructor(private val file: File, val length: Long) {
        fun source(): InputStream = file.inputStream()
    }

    fun portable(digest: String, checkActive: () -> Unit): PortableArtwork {
        val file = eligibleOriginals(digest).firstOrNull { matches(it, digest, checkActive) }
            ?: throw IOException("The exact custom sticker is unavailable.")
        return PortableArtwork(file, file.length())
    }

    fun validatePackaged(file: File, digest: String, length: Long, checkActive: () -> Unit) {
        verify(file, digest, length, checkActive)
        inspectContainer(file, checkActive)
        val bitmap = decode(file, thumbnail = false, checkActive = checkActive)
        try {
            if (!mixedCoverage(bitmap, checkActive)) {
                throw IOException("A packaged sticker lacks visible pixels and transparency.")
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun eligibleOriginals(digest: String): Sequence<File> = sequence {
        val local = original(digest)
        if (isFile(local)) yield(local)
        yieldAll(EmbeddedCollageFile.packagedArtworkCandidates(context, digest))
        yieldAll(EmbeddedProSources.packagedArtworkCandidates(context, digest))
        yieldAll(RegularPortablePhotoFile.packagedArtworkCandidates(context, digest))
    }

    private fun matches(file: File, digest: String, checkActive: () -> Unit): Boolean = try {
        verify(file, digest, null, checkActive)
        true
    } catch (_: IOException) {
        false
    }

    /** Copies a borrowed provider stream once. Only app-private staging files are written. */
    fun prepare(uri: Uri, checkActive: () -> Unit): Prepared {
        require(uri.scheme == "content" && !uri.authority.isNullOrBlank())
        synchronized(guard) { NativeWorkFiles.mkdir(directory) }
        checkActive()
        val stage = File.createTempFile("stage-", ".part", directory)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException("The sticker file is unavailable.")
            var bytes = 0L
            input.use { supplied ->
                FileOutputStream(stage).use { output ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        checkActive()
                        val read = supplied.read(buffer, 0, minOf(buffer.size.toLong(), MAX_ENCODED - bytes + 1).toInt())
                        if (read < 0) break
                        if (read == 0) throw IOException("The sticker source did not supply bytes.")
                        bytes += read
                        if (bytes > MAX_ENCODED) throw IOException("Sticker files support up to 8 MiB.")
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                    }
                    output.fd.sync()
                }
            }
            inspectContainer(stage, checkActive)
            val bitmap = decode(stage, thumbnail = false, checkActive = checkActive)
            val width: Int
            val height: Int
            try {
                width = bitmap.width
                height = bitmap.height
                if (!mixedCoverage(bitmap, checkActive)) {
                    throw IOException("Choose a sticker with visible pixels and a transparent background.")
                }
            } finally { bitmap.recycle() }
            val sha = hex(digest.digest())
            val label = try {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
            } catch (_: SecurityException) { null }
            catch (_: IllegalArgumentException) { null }
            val name = label?.filterNot(Char::isISOControl)?.trim()?.take(80)?.takeIf(String::isNotEmpty) ?: "Custom sticker"
            checkActive()
            return Prepared(stage, RegularStickerChoice(RegularStickerRef(PACK_ID, sha), sha, name, width, height, CATEGORY), bytes)
        } catch (failure: Throwable) {
            stage.delete()
            throw failure
        }
    }

    /** Publish exact bytes before the picker commits its receiving owner. */
    fun retain(prepared: Prepared, checkActive: () -> Unit) = synchronized(guard) {
        checkActive()
        val sha = prepared.choice.sha256
        val file = original(sha)
        val existing = try {
            Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            null
        }
        if (existing != null) {
            if (!existing.isRegularFile) throw IOException("The exact custom sticker is unavailable.")
            try {
                verify(file, sha, prepared.bytes, checkActive)
                return@synchronized
            } catch (_: ArtworkMismatch) {
                // The staged copy must independently match this slot before atomic replacement.
            }
        }
        val otherOriginals = directory.listFiles()?.filter { it != file && it.name.endsWith(".art") && isFile(it) }
            ?: throw IOException("Custom sticker storage is unavailable.")
        if (otherOriginals.size >= MAX_COUNT || otherOriginals.sumOf { it.length() } > MAX_STORED - prepared.bytes) {
            throw IOException("The private custom sticker storage limit has been reached.")
        }
        verify(prepared.stage, sha, prepared.bytes, checkActive)
        checkActive()
        Os.rename(prepared.stage.path, file.path)
        NativeWorkFiles.syncDirectory(directory)
    }

    fun repairTarget(choice: RegularStickerChoice, checkActive: () -> Unit): RepairTarget? = synchronized(guard) {
        checkActive()
        if (choice.ref.pack != PACK_ID || choice.ref.artwork != choice.sha256) return@synchronized null
        val record = read(choice.ref.artwork)?.takeIf { it.active && it.choice == choice } ?: return@synchronized null
        if (eligibleOriginals(choice.sha256).any {
                it.length() == record.bytes && matches(it, choice.sha256, checkActive)
            }) return@synchronized null
        RepairTarget(record.choice, record.bytes)
    }

    /** The exact active asset may be repaired without adding it to a photo or changing library metadata. */
    fun repairExact(target: RepairTarget, prepared: Prepared, checkActive: () -> Unit): Boolean = synchronized(guard) {
        if (repairTarget(target.choice, checkActive) != target) return@synchronized false
        if (prepared.choice.sha256 != target.choice.sha256 || prepared.bytes != target.bytes) {
            throw IOException("The selected file is not the exact original sticker.")
        }
        retain(prepared, checkActive)
        true
    }

    /** The owner calls this immediately after the guarded insertion accepts the artwork. */
    fun show(prepared: Prepared): RegularStickerChoice = synchronized(guard) {
        val key = prepared.choice.sha256
        val file = original(key)
        require(isFile(file) && file.length() == prepared.bytes)
        val previous = read(key)
        val record = previous?.copy(active = true) ?: Record(prepared.choice, prepared.bytes, active = true)
        if (previous != record) write(record)
        record.choice
    }

    fun list(): List<RegularStickerChoice> = listing().active

    fun listing(): Listing = synchronized(guard) {
        if (!directory.exists()) return@synchronized Listing(emptyList(), emptyList())
        val names = directory.list() ?: throw IOException("Custom sticker storage is unavailable.")
        val (active, retired) = names.asSequence().filter { it.endsWith(".json") }.take(MAX_COUNT)
            .mapNotNull { read(it.removeSuffix(".json")) }
            .sortedBy { it.choice.name.lowercase(Locale.ROOT) }
            .partition { it.active }
        Listing(active.map { it.choice }, retired.map { it.choice })
    }

    fun retire(ref: RegularStickerRef): Boolean = synchronized(guard) {
        require(ref.pack == PACK_ID)
        val current = read(ref.artwork) ?: return@synchronized false
        if (current.active) write(current.copy(active = false))
        true
    }

    fun restore(ref: RegularStickerRef, checkActive: () -> Unit): Boolean = synchronized(guard) {
        require(ref.pack == PACK_ID)
        val current = read(ref.artwork) ?: return@synchronized false
        verify(original(ref.artwork), ref.artwork, current.bytes, checkActive)
        checkActive()
        if (!current.active) write(current.copy(active = true))
        true
    }

    /** The actual project reference works after retirement and after the provider grant disappears. */
    fun bitmap(ref: RegularStickerRef, digest: String, thumbnail: Boolean, checkActive: () -> Unit): Bitmap {
        require(ref.pack == PACK_ID && ref.artwork == digest)
        checkActive()
        for (file in eligibleOriginals(ref.artwork)) {
            checkActive()
            exactBitmap(file, digest, thumbnail, checkActive)?.let { return it }
        }
        throw IOException("The exact custom sticker is unavailable.")
    }

    internal fun previewPackagedBitmap(file: File, digest: String, checkActive: () -> Unit): Bitmap =
        exactBitmap(file, digest, false, checkActive)
            ?: throw IOException("The exact packaged sticker is unavailable.")

    private fun exactBitmap(file: File, digest: String, thumbnail: Boolean, checkActive: () -> Unit): Bitmap? {
        val key = Triple(file.absolutePath, digest, thumbnail)
        cache.get(key)?.let { return it }
        if (!matches(file, digest, checkActive)) return null
        return decode(file, thumbnail, checkActive).also { cache.put(key, it) }
    }

    private fun original(id: String): File {
        require(id.matches(hash))
        return File(directory, id + ".art")
    }

    private fun recordFile(id: String): AtomicFile {
        require(id.matches(hash))
        return AtomicFile(File(directory, id + ".json"))
    }

    private fun read(id: String): Record? {
        if (!id.matches(hash)) return null
        val index = recordFile(id)
        if (!index.baseFile.exists()) return null
        val bytes = index.openRead().use { source ->
            val bounded = ByteArray(1_025)
            var count = 0
            while (count < bounded.size) {
                val read = source.read(bounded, count, bounded.size - count)
                if (read < 0) break
                if (read == 0) throw IOException("A custom sticker record is incomplete.")
                count += read
            }
            require(count in 1..1_024)
            bounded.copyOf(count)
        }
        val objectValue = JSONObject(String(bytes, Charsets.UTF_8))
        val name = objectValue.getString("name")
        val width = objectValue.getInt("width")
        val height = objectValue.getInt("height")
        val length = objectValue.getLong("bytes")
        require(objectValue.length() == 6 && objectValue.getInt("version") == 1 && name.length in 1..80 &&
            validDimensions(width, height) && length in 1..MAX_ENCODED)
        return Record(RegularStickerChoice(RegularStickerRef(PACK_ID, id), id, name, width, height, CATEGORY),
            length, objectValue.getBoolean("active"))
    }

    private fun write(record: Record) {
        val data = JSONObject().put("version", 1).put("name", record.choice.name)
            .put("width", record.choice.width).put("height", record.choice.height)
            .put("bytes", record.bytes).put("active", record.active).toString().toByteArray(Charsets.UTF_8)
        require(data.size <= 1_024)
        val file = recordFile(record.choice.ref.artwork)
        val output = file.startWrite()
        try {
            output.write(data)
            file.finishWrite(output)
        } catch (failure: Throwable) {
            file.failWrite(output)
            throw failure
        }
        NativeWorkFiles.syncDirectory(directory)
        check(read(record.choice.ref.artwork) == record)
    }

    private fun decode(file: File, thumbnail: Boolean, checkActive: () -> Unit): Bitmap {
        checkActive()
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            val width = info.size.width
            val height = info.size.height
            if (!validDimensions(width, height) || info.isAnimated) {
                throw IOException("Use a static sticker up to 2,048 pixels per side and two megapixels.")
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            if (thumbnail && maxOf(width, height) > 96) {
                val ratio = 96f / maxOf(width, height)
                decoder.setTargetSize((width * ratio).toInt().coerceAtLeast(1), (height * ratio).toInt().coerceAtLeast(1))
            }
        }
        try {
            checkActive()
            return bitmap
        } catch (failure: Throwable) {
            bitmap.recycle()
            throw failure
        }
    }

    private fun inspectContainer(file: File, checkActive: () -> Unit) = RandomAccessFile(file, "r").use { input ->
        val length = input.length()
        if (length !in 24..MAX_ENCODED) throw IOException("The sticker file is incomplete.")
        when (input.readInt()) {
            0x89504E47.toInt() -> {
                require(input.readInt() == 0x0D0A1A0A)
                var ended = false
                while (input.filePointer + 12 <= length) {
                    checkActive()
                    val count = input.readInt()
                    val kind = input.readInt()
                    require(count >= 0 && count.toLong() + 4 <= length - input.filePointer)
                    if (kind == 0x6163544c) throw IOException("Animated PNG stickers are not supported.")
                    input.seek(input.filePointer + count + 4)
                    if (kind == 0x49454e44) {
                        ended = count == 0 && input.filePointer == length
                        break
                    }
                }
                require(ended)
            }
            0x52494646 -> {
                require(Integer.toUnsignedLong(Integer.reverseBytes(input.readInt())) + 8 == length &&
                    input.readInt() == 0x57454250)
                while (input.filePointer + 8 <= length) {
                    checkActive()
                    val kind = input.readInt()
                    val count = Integer.toUnsignedLong(Integer.reverseBytes(input.readInt()))
                    require(count + (count and 1) <= length - input.filePointer)
                    if (kind == 0x414e494d || kind == 0x414e4d46) throw IOException("Animated WebP stickers are not supported.")
                    input.seek(input.filePointer + count + (count and 1))
                }
                require(input.filePointer == length)
            }
            else -> throw IOException("Choose a transparent PNG or WebP image.")
        }
    }

    private fun mixedCoverage(bitmap: Bitmap, checkActive: () -> Unit): Boolean {
        if (!bitmap.hasAlpha()) return false
        var visible = false
        var transparent = false
        val row = IntArray(bitmap.width)
        for (y in 0 until bitmap.height) {
            checkActive()
            bitmap.getPixels(row, 0, row.size, 0, y, row.size, 1)
            for (pixel in row) {
                val alpha = pixel ushr 24
                visible = visible || alpha > 0
                transparent = transparent || alpha < 255
                if (visible && transparent) return true
            }
        }
        return false
    }

    private fun verify(file: File, digest: String, length: Long?, checkActive: () -> Unit) {
        if (!isFile(file)) throw IOException("The exact custom sticker is unavailable.")
        val fileLength = Files.size(file.toPath())
        if (fileLength !in 1..MAX_ENCODED || (length != null && fileLength != length)) {
            throw ArtworkMismatch("The exact custom sticker is unavailable.")
        }
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(32 * 1024)
            var total = 0L
            while (true) {
                checkActive()
                val count = input.read(buffer)
                if (count < 0) break
                if (count == 0) throw IOException("The custom sticker stream ended unexpectedly.")
                total += count
                if (total > MAX_ENCODED) throw IOException("The custom sticker exceeds its exact byte limit.")
                md.update(buffer, 0, count)
            }
            if (total != fileLength || total != Files.size(file.toPath())) {
                throw IOException("The custom sticker changed.")
            }
        }
        if (hex(md.digest()) != digest) throw ArtworkMismatch("The custom sticker failed its exact digest.")
    }

    private fun isFile(file: File) = Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)

    companion object {
        const val PACK_ID = "custom-rgba-v1"
        const val CATEGORY = "Custom"
        internal const val MAX_ENCODED = 8L * 1024 * 1024
        private const val MAX_STORED = 128L * 1024 * 1024
        private const val MAX_COUNT = 128
        private val hash = Regex("[0-9a-f]{64}")
        private val guard = Any()
        private val cache = object : LruCache<Triple<String, String, Boolean>, Bitmap>(12 * 1024 * 1024) {
            override fun sizeOf(key: Triple<String, String, Boolean>, value: Bitmap) = value.allocationByteCount
        }
        private fun validDimensions(w: Int, h: Int) = w in 1..2_048 && h in 1..2_048 && w.toLong() * h <= 2_000_000L
        private fun hex(data: ByteArray): String = data.joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
    }
}
