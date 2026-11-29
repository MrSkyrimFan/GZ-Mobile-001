package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.IOException
import java.io.InputStream

/** Writes a verified catalog document only through a checked new provider file. */
internal class RegularCatalogDocumentWriter(private val context: Context) {
    private val resolver = context.contentResolver

    class UnsafeDestination : IOException("Choose a new, empty document.")
    class UnverifiedDestination : IOException("The written document could not be verified.")

    fun publish(
        catalog: RegularCatalog,
        uri: Uri,
        editorSource: Uri?,
        byteLength: Long,
        sha256: String,
        openPayload: () -> InputStream,
        checkActive: () -> Unit
    ) {
        require(byteLength in 1L..RegularCatalogCodec.MAX_WIRE_BYTES)
        val destination = uri.normalizeScheme()
        require(destination.scheme == "content")
        val protected = (catalog.dehydrate().sources.map { Uri.parse(it.uri).normalizeScheme() } +
            listOfNotNull(editorSource?.normalizeScheme())).distinct()
        val targetDocumentId = documentId(destination)
        if (destination in protected || (targetDocumentId != null && protected.any { documentId(it) == targetDocumentId }))
            throw UnsafeDestination()

        val buffer = ByteArray(64 * 1024)
        if (!openPayload().use { RegularCatalogSourceBytes.matches(it, sha256, byteLength, buffer, checkActive) })
            throw IOException("The staged catalog document could not be verified.")

        checkActive()
        // Reject existing bytes and aliases before requesting any writable handle.
        val prior = (resolver.openFileDescriptor(destination, "r") ?: throw UnsafeDestination()).use { readable ->
            val stat = emptyFile(readable)
            if (protected.any { source ->
                    checkActive()
                    sourceStat(source)?.let { sameFile(stat, it) } == true
                }) throw UnsafeDestination()
            stat
        }
        checkActive()
        val descriptor = resolver.openFileDescriptor(destination, "rw") ?: throw UnsafeDestination()
        descriptor.use { target ->
            // Verify the non-truncating writable handle is that same empty file.
            if (!sameFile(prior, emptyFile(target))) throw UnsafeDestination()
            val fd = target.fileDescriptor
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(fd)).use { output ->
                    openPayload().use { input ->
                        var remaining = byteLength
                        while (remaining > 0L) {
                            checkActive()
                            val count = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                            if (count <= 0) throw IOException("The catalog document ended before its verified length.")
                            output.write(buffer, 0, count)
                            remaining -= count
                        }
                        if (input.read() != -1) throw IOException("The catalog document exceeded its verified length.")
                    }
                    output.flush()
                    fd.sync()
                }
            } catch (problem: IOException) {
                throw UnverifiedDestination().apply { initCause(problem) }
            }
        }
        checkActive()
        val readback = resolver.openInputStream(destination)?.use {
            RegularCatalogSourceBytes.matches(it, sha256, byteLength, buffer, checkActive)
        }
        if (readback != true) throw UnverifiedDestination()
    }

    private fun emptyFile(descriptor: ParcelFileDescriptor): StructStat {
        val fd = descriptor.fileDescriptor
        val stat = Os.fstat(fd)
        if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size != 0L ||
            Os.lseek(fd, 0L, OsConstants.SEEK_SET) != 0L ||
            Os.read(fd, ByteArray(1), 0, 1) != 0 || Os.fstat(fd).st_size != 0L) throw UnsafeDestination()
        return stat
    }

    private fun sameFile(first: StructStat, second: StructStat): Boolean =
        first.st_dev == second.st_dev && first.st_ino == second.st_ino

    private fun documentId(uri: Uri): Pair<String, String>? =
        if (DocumentsContract.isDocumentUri(context, uri)) {
            uri.authority?.let { it to DocumentsContract.getDocumentId(uri) }
        } else null

    private fun sourceStat(uri: Uri): StructStat? = try {
        resolver.openFileDescriptor(uri, "r")?.use { Os.fstat(it.fileDescriptor) }
    } catch (_: IOException) { null }
    catch (_: SecurityException) { null }
    catch (_: ErrnoException) { null }
}
