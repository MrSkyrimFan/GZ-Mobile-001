package com.greenezone.gzphotoeditor.editor

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest

/** Finish encoding locally before asking a document provider for a truncating write stream. */
internal fun writeStagedImage(
    cacheDirectory: File,
    openDestination: () -> OutputStream?,
    checkActive: () -> Unit = {},
    encode: (OutputStream) -> Boolean
) {
    val staged = File.createTempFile("gz-image-", ".tmp", cacheDirectory)
    try {
        checkActive()
        val encoded = staged.outputStream().buffered().use(encode)
        if (!encoded) throw IOException("Image encoder returned no complete image")
        copyStagedImage(staged, openDestination, checkActive)
    } finally {
        staged.delete()
    }
}

/** SAF providers may expose a write-only document. Only caller-owned staging files can be deleted safely. */
internal fun copyStagedImage(
    staged: File,
    openDestination: () -> OutputStream?,
    checkActive: () -> Unit
) {
    staged.inputStream().use { input ->
        val buffer = ByteArray(65_536)
        var count = input.read(buffer)
        if (count < 0) throw IOException("The staged image is empty")
        checkActive()
        // Opening "wt" can truncate an existing document. Finish this copy even if the
        // caller is cancelled after that point. A write-only provider cannot roll it back.
        val destination = openDestination() ?: throw IOException("Export destination unavailable")
        destination.use { output ->
            while (count >= 0) {
                output.write(buffer, 0, count)
                count = input.read(buffer)
            }
        }
    }
}


internal data class ExportDocumentIdentity(
    val uri: Uri,
    val canonical: Uri,
    val fileKey: Pair<Long, Long>?
) {
    fun aliases(other: ExportDocumentIdentity): Boolean =
        uri == other.uri || canonical == other.canonical ||
            fileKey != null && fileKey == other.fileKey ||
            documentKeys().any(other.documentKeys()::contains)

    private fun documentKeys(): List<Pair<String, String>> =
        listOfNotNull(documentKey(uri), documentKey(canonical))

    private fun documentKey(uri: Uri): Pair<String, String>? {
        val authority = uri.authority ?: return null
        val id = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return null
        return authority to id
    }
}

internal fun regularExportFileKey(descriptor: ParcelFileDescriptor): Pair<Long, Long>? {
    val stat = Os.fstat(descriptor.fileDescriptor)
    return if (OsConstants.S_ISREG(stat.st_mode)) stat.st_dev to stat.st_ino else null
}

internal fun inspectExportDocument(resolver: ContentResolver, uri: Uri): ExportDocumentIdentity {
    val canonical = try {
        resolver.canonicalize(uri) ?: uri
    } catch (_: Exception) {
        uri
    }
    val fileKey = try {
        resolver.openFileDescriptor(uri, "r")?.use(::regularExportFileKey)
    } catch (_: Exception) {
        null
    }
    return ExportDocumentIdentity(uri, canonical, fileKey)
}

/** Reject known source aliases before a truncating write, including providers with multiple readable URIs. */
internal fun requireSeparateStagedImageDestination(
    resolver: ContentResolver,
    destination: Uri,
    originalSources: Collection<Uri>
) {
    val target = inspectExportDocument(resolver, destination)
    if (originalSources.any { target.aliases(inspectExportDocument(resolver, it)) }) {
        throw IOException("Export cannot overwrite an original image.")
    }
}

/** Verify that the provider returned exactly the bytes accepted by the staged copy. */
internal fun copyVerifiedStagedImage(
    staged: File,
    openDestination: () -> OutputStream?,
    openReadback: () -> InputStream?,
    checkActive: () -> Unit
) {
    val expectedBytes = staged.length()
    val expected = MessageDigest.getInstance("SHA-256")
    copyStagedImage(staged, { openDestination()?.let { DigestOutputStream(it, expected) } }, checkActive)
    checkActive()

    val readback = openReadback() ?: throw IOException("Could not reopen the export to confirm the saved bytes.")
    readback.use { input ->
        val observed = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65_536)
        var remaining = expectedBytes
        while (remaining > 0) {
            checkActive()
            val count = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
            if (count <= 0) break
            observed.update(buffer, 0, count)
            remaining -= count
        }
        if (remaining != 0L || input.read() != -1 || !observed.digest().contentEquals(expected.digest())) {
            throw IOException("The destination did not return the same bytes as the staged export.")
        }
    }
}
