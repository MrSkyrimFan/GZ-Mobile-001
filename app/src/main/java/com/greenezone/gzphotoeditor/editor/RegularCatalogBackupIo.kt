package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible

/** A link-only GZRC archive. Original and replacement documents are always opened read-only. */
internal class RegularCatalogBackupIo(private val context: Context, private val maxSourceBytes: Long) {
    private val resolver = context.contentResolver

    data class Link(val source: RegularCatalog.SourceAsset, val name: String, val uri: Uri?, val picked: Boolean = false)
    data class Restore(val archive: RegularCatalogCodec.Decoded, val links: List<Link>) {
        val complete: Boolean get() = links.all { it.uri != null }
    }

    class MissingSource(val sourceId: UUID) : IOException("A backup photo is missing or has different bytes.")
    class MissingBookmark(val sourceId: UUID) : IOException("This provider did not grant lasting read access. Choose another copy.")
    class UnsafeDestination : IOException("Choose a new, empty document for the backup.")
    class UnverifiedDestination : IOException("Backup output could not be verified. Choose a new file to retry.")

    suspend fun inspect(uri: Uri): Restore = io { check ->
        require(uri.scheme == "content")
        val archive = (resolver.openInputStream(uri) ?: throw IOException("The backup document is unavailable."))
            .use { RegularCatalogCodec.read(it, checkActive = check) }
        val snapshot = archive.catalog.dehydrate()
        val names = snapshot.items.groupBy { it.sourceAssetId }.mapValues { (_, items) ->
            items.first().metadata.name
        }
        val buffer = ByteArray(BUFFER_BYTES)
        val bookmarks = persistedReadBookmarks()
        val links = snapshot.sources.map { source ->
            val archived = Uri.parse(source.uri)
            val linked = archived.takeIf { uri ->
                (!DocumentsContract.isDocumentUri(context, uri) || uri in bookmarks) &&
                    matches(source, uri, buffer, check)
            }
            Link(source, names.getValue(source.id), linked)
        }
        Restore(archive, links)
    }

    suspend fun relink(link: Link, uri: Uri): Link = io { check ->
        val normalized = uri.normalizeScheme()
        if (!matches(link.source, normalized, ByteArray(BUFFER_BYTES), check)) throw MissingSource(link.source.id)
        link.copy(uri = normalized, picked = true)
    }

    suspend fun prepareRestore(current: RegularCatalog, restore: Restore): RegularCatalog = io { check ->
        val resolved = restore.links.map { link -> link to (link.uri ?: throw MissingSource(link.source.id)) }
        val relinks = resolved.filter { (link, uri) -> uri.toString() != link.source.uri }
            .associate { (link, uri) -> link.source.id to uri.toString() }
        val merged = RegularCatalogBackup.merge(current, restore.archive.catalog, relinks, check)
        val buffer = ByteArray(BUFFER_BYTES)
        for ((link, uri) in resolved.distinctBy { (link, uri) -> Triple(uri, link.source.sha256, link.source.byteLength) }) {
            if (!matches(link.source, uri, buffer, check)) throw MissingSource(link.source.id)
        }
        var bookmarks = persistedReadBookmarks()
        for ((uri, links) in resolved.groupBy { (_, uri) -> uri }) {
            check()
            if (!DocumentsContract.isDocumentUri(context, uri) || uri in bookmarks) continue
            if (links.any { (link, _) -> link.picked }) {
                try {
                    resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: SecurityException) { }
                bookmarks = persistedReadBookmarks()
            }
            if (uri !in bookmarks) throw MissingBookmark(links.first().first.source.id)
        }
        merged
    }

    suspend fun publish(catalog: RegularCatalog, uri: Uri, editorSource: Uri?): RegularCatalogCodec.Identity = io { check ->
        val destination = uri.normalizeScheme()
        require(destination.scheme == "content")
        val protected = (catalog.dehydrate().sources.map { Uri.parse(it.uri).normalizeScheme() } +
            listOfNotNull(editorSource?.normalizeScheme())).distinct()
        val targetDocumentId = documentId(destination)
        if (destination in protected || (targetDocumentId != null && protected.any { documentId(it) == targetDocumentId }))
            throw UnsafeDestination()

        val stage = File.createTempFile("regular-catalog-backup-", ".gzrc", context.cacheDir)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val identity = FileOutputStream(stage).use { file ->
                val output = DigestOutputStream(file, digest)
                RegularCatalogCodec.write(catalog, output, check).also {
                    output.flush()
                    file.fd.sync()
                }
            }
            val sha = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            val buffer = ByteArray(BUFFER_BYTES)
            if (!stage.inputStream().use { RegularCatalogSourceBytes.matches(it, sha, identity.byteLength, buffer, check) })
                throw IOException("The staged catalog backup could not be verified.")

            check()
            // Reject existing bytes and aliases before requesting any writable handle.
            val prior = (resolver.openFileDescriptor(destination, "r") ?: throw UnsafeDestination()).use { readable ->
                val stat = emptyFile(readable)
                if (protected.any { source ->
                        check()
                        sourceStat(source)?.let { sameFile(stat, it) } == true
                    }) throw UnsafeDestination()
                stat
            }
            check()
            val descriptor = resolver.openFileDescriptor(destination, "rw") ?: throw UnsafeDestination()
            descriptor.use { target ->
                // Verify the non-truncating writable handle is that same empty file.
                if (!sameFile(prior, emptyFile(target))) throw UnsafeDestination()
                val fd = target.fileDescriptor
                try {
                    ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(fd)).use { output ->
                        stage.inputStream().use { input ->
                            while (true) {
                                check()
                                val count = input.read(buffer)
                                if (count < 0) break
                                if (count == 0) throw IOException("The backup stage did not provide bytes.")
                                output.write(buffer, 0, count)
                            }
                        }
                        output.flush()
                        fd.sync()
                    }
                } catch (problem: IOException) {
                    throw UnverifiedDestination().apply { initCause(problem) }
                }
            }
            check()
            val readback = resolver.openInputStream(destination)?.use {
                RegularCatalogSourceBytes.matches(it, sha, identity.byteLength, buffer, check)
            }
            if (readback != true) throw UnverifiedDestination()
            identity
        } finally {
            stage.delete()
        }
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

    private fun persistedReadBookmarks(): Set<Uri> =
        resolver.persistedUriPermissions.filter { it.isReadPermission }.mapTo(HashSet()) { it.uri }

    private fun documentId(uri: Uri): Pair<String, String>? =
        if (DocumentsContract.isDocumentUri(context, uri)) {
            uri.authority?.let { it to DocumentsContract.getDocumentId(uri) }
        } else null

    private fun sourceStat(uri: Uri): StructStat? = try {
        resolver.openFileDescriptor(uri, "r")?.use { Os.fstat(it.fileDescriptor) }
    } catch (_: IOException) { null }
    catch (_: SecurityException) { null }
    catch (_: ErrnoException) { null }

    private fun matches(
        source: RegularCatalog.SourceAsset, uri: Uri, buffer: ByteArray, checkActive: () -> Unit
    ): Boolean {
        checkActive()
        if (uri.scheme != "content" || source.byteLength !in 1L..maxSourceBytes) return false
        return try {
            resolver.openInputStream(uri)?.use {
                RegularCatalogSourceBytes.matches(it, source.sha256, source.byteLength, buffer, checkActive)
            } == true
        } catch (_: IOException) { false }
        catch (_: SecurityException) { false }
    }

    private suspend fun <T> io(block: (() -> Unit) -> T): T {
        val coroutine = currentCoroutineContext()
        return runInterruptible(Dispatchers.IO) { block { coroutine.ensureActive() } }
    }

    companion object {
        const val MIME = "application/vnd.greenezone.catalog"
        const val NAME = "GZ Editor Pro Catalog Backup.gzrc"
        private const val BUFFER_BYTES = 64 * 1024
    }
}
