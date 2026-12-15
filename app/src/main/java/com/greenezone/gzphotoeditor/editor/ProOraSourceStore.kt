package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.net.Uri
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.core.content.FileProvider
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID

/** Durable original layer PNGs for both named standalone and managed Pro work. */
internal class ProOraSourceStore(private val context: Context) {
    private val root = File(context.filesDir, FOLDER)

    class Batch internal constructor(
        val uris: Map<String, Uri>,
        private val directory: File?
    ) {
        /** This transaction was never installed into a live document or named save. */
        fun discardUnadopted() {
            directory?.let(::deleteBatch)
        }
    }

    fun stage(assets: List<ProOraImportAsset>, checkActive: () -> Unit): Batch = synchronized(lock) {
        if (assets.isEmpty()) return@synchronized Batch(emptyMap(), null)
        require(assets.size <= ProMath.MAX_LAYERS && assets.map { it.path }.toSet().size == assets.size)
        val byDigest = assets.distinctBy { it.source.sha256 }
        if (byDigest.sumOf { it.source.bytes } > ProOraLimits.MAX_ARCHIVE_BYTES) throw NativeWorkLimit()
        checkActive()
        NativeWorkFiles.mkdir(root)
        require(Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS))
        val usage = requireNotNull(root.listFiles()).filter { directory ->
            Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS)
        }.sumOf { directory -> requireNotNull(directory.listFiles()).filter { NativeWorkFiles.regular(it) }.sumOf(File::length) }
        if (usage > MAX_VAULT_BYTES - byDigest.sumOf { it.source.bytes }) {
            throw ProOraRejected("The app's OpenRaster source storage is full.")
        }
        val id = UUID.randomUUID().toString()
        val partial = File(root, "stage-$id")
        val output = File(root, id)
        if (output.exists() || !partial.mkdir()) throw NativeWorkUnavailable()
        var moved = false
        var success = false
        try {
            for (asset in byDigest) {
                checkActive()
                val reference = asset.source
                require(NativeWorkFiles.validSha(reference.sha256))
                require(reference.bytes == asset.png.byteCount.toLong() && reference.size == asset.png.size)
                val file = File(partial, reference.sha256 + ".png")
                FileOutputStream(file).use { stream ->
                    asset.png.writeTo(stream)
                    stream.fd.sync()
                }
                verify(file, reference.sha256, reference.bytes)
            }
            checkActive()
            NativeWorkFiles.syncDirectory(partial)
            Files.move(partial.toPath(), output.toPath(), StandardCopyOption.ATOMIC_MOVE)
            moved = true
            NativeWorkFiles.syncDirectory(root)
            val mapped = LinkedHashMap<String, Uri>()
            for (asset in assets) {
                checkActive()
                val file = File(output, asset.source.sha256 + ".png")
                verify(file, asset.source.sha256, asset.source.bytes)
                val uri = FileProvider.getUriForFile(context, authority(context), file)
                requireSource(context, uri)
                mapped[asset.path] = uri
            }
            val result = Batch(Collections.unmodifiableMap(mapped), output)
            success = true
            result
        } finally {
            deleteBatch(partial)
            if (moved && !success) deleteBatch(output)
        }
    }

    companion object {
        private const val FOLDER = "ora-sources-v1"
        private const val URI_ROOT = "ora-sources"
        private const val MAX_VAULT_BYTES = 192L * 1024 * 1024
        private val lock = Any()

        private fun authority(context: Context) = context.packageName + ".nativework"

        /** Return true only for an exact app-owned FileProvider canonical source path. */
        fun requireSource(context: Context, uri: Uri): Boolean = managedSource(context, uri) != null

        /** Authenticate a managed layer before named publication without keeping its encoded bytes. */
        fun verifySource(
            context: Context, uri: Uri, expected: ProMaskSourceRef? = null, checkActive: () -> Unit = {}
        ): Boolean {
            val source = managedSource(context, uri) ?: return false
            authenticate(context, source, expected, output = null, checkActive = checkActive)
            return true
        }

        /** Decode and inspect the returned private snapshot with use; it owns its temporary file. */
        fun snapshot(
            context: Context, uri: Uri, expected: ProMaskSourceRef? = null, checkActive: () -> Unit = {}
        ): ProMaskSource.Snapshot? {
            val source = managedSource(context, uri) ?: return null
            checkActive()
            val stage = File.createTempFile("pro-ora-source-", ".png", context.cacheDir)
            try {
                val bytes = stage.outputStream().use { output ->
                    authenticate(context, source, expected, output, checkActive)
                }
                return ProMaskSource.Snapshot(stage, source.sha256, bytes, expected, typedTiff = null)
            } catch (problem: Throwable) {
                stage.delete()
                throw problem
            }
        }

        private data class ManagedSource(val file: File, val sha256: String)

        private fun managedSource(context: Context, uri: Uri): ManagedSource? {
            val segments = uri.pathSegments
            if (uri.authority != authority(context) || segments.firstOrNull() != URI_ROOT) return null
            if (uri.scheme != "content" || segments.size != 3 || uri.query != null || uri.fragment != null) {
                throw NativeWorkUnavailable()
            }
            val id = segments[1]
            val filename = segments[2]
            val sha = filename.removeSuffix(".png")
            if (runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false).not() ||
                filename != "$sha.png" || !NativeWorkFiles.validSha(sha) ||
                uri.encodedPath != "/$URI_ROOT/$id/$filename") throw NativeWorkUnavailable()
            val root = File(context.filesDir, FOLDER)
            val folder = File(root, id)
            val file = File(folder, filename)
            if (!Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS) ||
                !Files.isDirectory(folder.toPath(), LinkOption.NOFOLLOW_LINKS) ||
                !NativeWorkFiles.regular(file) || file.length() !in 1L..ProOraLimits.MAX_ENTRY_BYTES.toLong()) {
                throw NativeWorkUnavailable()
            }
            return ManagedSource(file, sha)
        }

        private fun authenticate(
            context: Context, source: ManagedSource, expected: ProMaskSourceRef?,
            output: OutputStream?, checkActive: () -> Unit
        ): Long {
            checkActive()
            if (expected != null && expected.sha256 != source.sha256) throw ProMaskSource.Changed()
            val filesDir = context.filesDir
            val canonical = File(filesDir.canonicalFile, source.file.relativeTo(filesDir).path)
            if (source.file.canonicalFile != canonical) throw NativeWorkUnavailable()

            val flags = OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or
                OsConstants.O_NONBLOCK or OsConstants.O_CLOEXEC
            val maxBytes = ProOraLimits.MAX_ENTRY_BYTES.toLong()
            // Hash the same descriptor bytes copied into the private decode snapshot.
            return try {
                val descriptor = Os.open(canonical.path, flags, 0)
                Closeable { Os.close(descriptor) }.use {
                    val stat = Os.fstat(descriptor)
                    if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size !in 1L..maxBytes) {
                        throw NativeWorkUnavailable()
                    }
                    if (expected != null && expected.bytes != stat.st_size) throw ProMaskSource.Changed()

                    val digest = MessageDigest.getInstance("SHA-256")
                    val buffer = ByteArray(16_384)
                    var bytes = 0L
                    while (true) {
                        checkActive()
                        // Allow one extra byte to detect growth without streaming an oversized file.
                        val length = minOf(buffer.size.toLong(), stat.st_size - bytes + 1).toInt()
                        val read = Os.read(descriptor, buffer, 0, length)
                        if (read == 0) break
                        bytes += read
                        if (bytes > stat.st_size) throw ProMaskSource.Changed()
                        digest.update(buffer, 0, read)
                        output?.write(buffer, 0, read)
                    }
                    val sha = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
                    if (bytes != stat.st_size || sha != source.sha256) throw ProMaskSource.Changed()
                    checkActive()
                    bytes
                }
            } catch (error: ErrnoException) {
                throw NativeWorkUnavailable().apply { initCause(error) }
            }
        }

        private fun verify(file: File, sha: String, byteCount: Long) {
            if (!NativeWorkFiles.regular(file) || file.length() != byteCount ||
                NativeWorkFiles.digest(file, ProOraLimits.MAX_ENTRY_BYTES.toLong()) != sha) {
                throw NativeWorkUnavailable()
            }
        }

        private fun deleteBatch(directory: File) {
            if (!Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) return
            directory.listFiles()?.forEach { file ->
                if (file.name.endsWith(".png") && NativeWorkFiles.validSha(file.name.removeSuffix(".png"))) {
                    file.delete()
                }
            }
            directory.delete()
        }
    }
}
