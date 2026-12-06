package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.security.MessageDigest

data class GifVideoFingerprint(val sha256: String, val bytes: Long) {
    init {
        require(sha256.matches(HEX_SHA256) && bytes in 1L..MAX_BYTES)
    }

    companion object {
        internal const val MAX_BYTES = 512L * 1024 * 1024
        private val HEX_SHA256 = Regex("[0-9a-f]{64}")
    }
}

internal object GifVerifiedVideo {
    class Changed : IOException("This file differs from the remembered GIF source.")

    class Snapshot(
        private val file: File,
        val uri: Uri,
        val fingerprint: GifVideoFingerprint
    ) : Closeable {
        override fun close() { file.delete() }
    }

    private const val DIRECTORY = "gif-source-snapshots-v1"
    private const val RESERVE_BYTES = 72L * 1024 * 1024
    private const val ORPHAN_AGE_MS = 24L * 60 * 60 * 1000
    private const val PREFIX = "gz-verified-"
    private val cleanupLock = Any()
    private val cleaned = mutableSetOf<File>()

    fun retainReadGrant(context: Context, uri: Uri) {
        try {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            // The provider may grant read access for the current session.
        }
    }

    /**
     * Resolve the declared input once. The reader and encoder open the same private bytes
     * that were fingerprinted, even if a provider subsequently substitutes the URI.
     */
    fun snapshot(
        context: Context, uri: Uri, gif: Boolean, expected: GifVideoFingerprint?,
        checkActive: () -> Unit
    ): Snapshot {
        require(uri.scheme == "content")
        val app = context.applicationContext
        val root = File(app.cacheDir, DIRECTORY)
        if (!root.isDirectory && !root.mkdirs() && !root.isDirectory) throw IOException("Cannot prepare source storage.")
        removeOldCopies(root)
        val available = root.usableSpace - RESERVE_BYTES
        if (available <= 0 || (expected != null && expected.bytes > available)) {
            throw IOException("There is not enough free storage to verify the source.")
        }
        val limit = minOf(available, GifVideoFingerprint.MAX_BYTES, expected?.bytes ?: Long.MAX_VALUE)
        val file = File.createTempFile(PREFIX, if (gif) ".gif" else ".mp4", root)
        try {
            val actual = file.outputStream().buffered(65_536).use { output ->
                readFingerprint(context, uri, limit, checkActive, {
                    when {
                        expected != null -> Changed()
                        available < GifVideoFingerprint.MAX_BYTES ->
                            IOException("There is not enough free storage to verify the source.")
                        else -> IOException("Source verification supports files up to 512 MB.")
                    }
                }, output::write)
            }
            if (expected != null && expected != actual) throw Changed()
            val resolved = FileProvider.getUriForFile(app, app.packageName + ".nativework", file)
            return Snapshot(file, resolved, actual)
        } catch (failure: Throwable) {
            file.delete()
            throw failure
        }
    }

    /** Checks a known locator without allocating another private media copy. */
    fun verify(context: Context, uri: Uri, expected: GifVideoFingerprint, checkActive: () -> Unit) {
        require(uri.scheme == "content")
        val actual = readFingerprint(context, uri, expected.bytes, checkActive, { Changed() }) { _, _, _ -> }
        if (actual != expected) throw Changed()
    }

    private inline fun readFingerprint(
        context: Context, uri: Uri, limit: Long, checkActive: () -> Unit,
        limitExceeded: () -> IOException, copy: (ByteArray, Int, Int) -> Unit
    ): GifVideoFingerprint {
        val checksum = MessageDigest.getInstance("SHA-256")
        var total = 0L
        val source = context.contentResolver.openInputStream(uri) ?: throw IOException("The source is unavailable.")
        source.use { input ->
            val buffer = ByteArray(65_536)
            while (true) {
                checkActive()
                val size = input.read(buffer)
                if (size < 0) break
                if (size == 0) throw IOException("The source did not return data.")
                total += size
                if (total > limit) throw limitExceeded()
                copy(buffer, 0, size)
                checksum.update(buffer, 0, size)
            }
        }
        checkActive()
        if (total == 0L) throw IOException("The source file is empty.")
        return GifVideoFingerprint(checksum.digest().joinToString("") { "%02x".format(it.toInt() and 255) }, total)
    }

    private fun removeOldCopies(root: File) = synchronized(cleanupLock) {
        if (cleaned.add(root)) {
            val cutoff = System.currentTimeMillis() - ORPHAN_AGE_MS
            root.listFiles()?.forEach { file ->
                if (file.name.startsWith(PREFIX) && file.isFile && file.lastModified() < cutoff) file.delete()
            }
        }
    }
}
