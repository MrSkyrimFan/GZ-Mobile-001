package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/** Copy a checked package into a new regular provider document, then verify the same inode. */
internal object VerifiedNewDocument {
    fun write(
        context: Context, uri: Uri, label: String, bytes: Long, sha256: String,
        source: () -> InputStream, checkActive: () -> Unit, protectedOriginals: List<Uri> = emptyList(),
        onWriting: () -> Unit = {}
    ) = writeBounded(context, uri, label, bytes, sha256, source, checkActive,
        160L * 1024 * 1024, protectedOriginals, onWriting)

    internal fun writeBounded(
        context: Context, uri: Uri, label: String, bytes: Long, sha256: String,
        source: () -> InputStream, checkActive: () -> Unit, maximumBytes: Long,
        protectedOriginals: List<Uri> = emptyList(), onWriting: () -> Unit = {}
    ) {
        require(maximumBytes in 1L..(1024L * 1024 * 1024))
        require(uri.scheme == "content" && bytes in 1L..maximumBytes && NativeWorkFiles.validSha(sha256))
        val resolver = context.contentResolver
        fun checkedEmpty(descriptor: ParcelFileDescriptor): Pair<Long, Long> {
            val stat = Os.fstat(descriptor.fileDescriptor)
            if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size != 0L) {
                throw IOException("Choose a new, empty document for the $label.")
            }
            return stat.st_dev to stat.st_ino
        }
        fun copyAndCheck(input: InputStream, output: java.io.OutputStream? = null): Boolean {
            val proof = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(65_536)
            var remaining = bytes
            while (remaining > 0) {
                checkActive()
                val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (count <= 0) return false
                proof.update(buffer, 0, count)
                output?.write(buffer, 0, count)
                remaining -= count
            }
            return input.read() == -1 && proof.digest().hex() == sha256
        }
        checkActive()
        val before = resolver.openFileDescriptor(uri, "r")?.use(::checkedEmpty)
            ?: throw IOException("The new $label destination could not be checked.")
        fun canonical(value: Uri): Uri =
            runCatching { resolver.canonicalize(value) }.getOrNull() ?: value

        val canonicalDestination = canonical(uri)
        for (original in protectedOriginals.distinct()) {
            checkActive()
            require(original.scheme == "content")
            val originalFile = try {
                resolver.openFileDescriptor(original, "r")?.use { descriptor ->
                    val stat = Os.fstat(descriptor.fileDescriptor)
                    if (OsConstants.S_ISREG(stat.st_mode)) stat.st_dev to stat.st_ino else null
                }
            } catch (_: Exception) {
                null
            }
            if (uri == original || canonicalDestination == canonical(original) || originalFile == before) {
                throw IOException("The destination matches an original source file.")
            }
        }

        checkActive()
        onWriting()
        val target = resolver.openFileDescriptor(uri, "rw")
            ?: throw IOException("The new $label destination could not be opened.")
        target.use {
            if (checkedEmpty(it) != before) throw IOException("The $label destination changed before writing.")
            ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(it.fileDescriptor)).use { output ->
                if (!source().use { input -> copyAndCheck(input, output) }) {
                    throw IOException("The prepared $label changed before it could be written.")
                }
                output.flush()
                it.fileDescriptor.sync()
            }
        }
        checkActive()
        val readDescriptor = resolver.openFileDescriptor(uri, "r")
            ?: throw IOException("The $label destination could not be reopened.")
        val observed = ParcelFileDescriptor.AutoCloseInputStream(readDescriptor).use { input ->
            val stat = Os.fstat(readDescriptor.fileDescriptor)
            if (!OsConstants.S_ISREG(stat.st_mode) || before != (stat.st_dev to stat.st_ino) ||
                stat.st_size != bytes) throw IOException("The $label destination changed during readback.")
            copyAndCheck(input)
        }
        if (!observed) throw IOException("The $label write could not be verified.")
    }

    private fun ByteArray.hex(): String = joinToString("") {
        val value = it.toInt() and 255
        "0123456789abcdef"[value ushr 4].toString() + "0123456789abcdef"[value and 15]
    }
}
