package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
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
    class OriginalAvailable(val sourceId: UUID) : IOException("The original is available again. Its existing link was kept.")

    suspend fun inspect(uri: Uri, current: RegularCatalog? = null): Restore = io { check ->
        val archive = readArchive(uri, null, check)
        Restore(archive, inspectLinks(archive.catalog, current, check))
    }

    suspend fun verifyArchive(uri: Uri, expected: RegularCatalogCodec.Identity): Boolean = io { check ->
        try {
            readArchive(uri, expected, check)
            true
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    private fun readArchive(
        uri: Uri, expected: RegularCatalogCodec.Identity?, check: () -> Unit
    ): RegularCatalogCodec.Decoded {
        require(uri.scheme == "content")
        return (resolver.openInputStream(uri) ?: throw IOException("The backup document is unavailable."))
            .use { RegularCatalogCodec.read(it, expected, check) }
    }

    suspend fun inspectMissingLinks(catalog: RegularCatalog): List<Link> = io { check ->
        inspectLinks(catalog, null, check).filter { it.uri == null }
    }

    suspend fun inspectMissingLink(source: RegularCatalog.SourceAsset, name: String): Link? = io { check ->
        val original = Uri.parse(source.uri)
        val available = hasDurableAccess(original, persistedReadBookmarks()) &&
            matches(source, original, ByteArray(BUFFER_BYTES), check)
        if (available) null else Link(source, name, null)
    }

    private fun inspectLinks(
        catalog: RegularCatalog,
        current: RegularCatalog?,
        checkActive: () -> Unit
    ): List<Link> {
        val snapshot = catalog.dehydrate()
        val names = snapshot.items.groupBy { it.sourceAssetId }.mapValues { (_, items) ->
            items.first().metadata.name
        }
        val buffer = ByteArray(BUFFER_BYTES)
        val bookmarks = persistedReadBookmarks()
        return snapshot.sources.map { source ->
            // An older backup can still point at the location the live catalog repaired.
            val liveUri = matchingCurrentSource(current, source)?.uri?.takeIf { it != source.uri }
            val linked = liveUri?.let { verifiedUri(source, it, bookmarks, buffer, checkActive) }
                ?: verifiedUri(source, source.uri, bookmarks, buffer, checkActive)
            Link(source, names.getValue(source.id), linked)
        }
    }

    private fun matchingCurrentSource(catalog: RegularCatalog?, archived: RegularCatalog.SourceAsset) =
        catalog?.sourceAsset(archived.id)?.takeIf { it.copy(uri = archived.uri) == archived }

    private fun verifiedUri(
        source: RegularCatalog.SourceAsset, value: String, bookmarks: Set<Uri>, buffer: ByteArray,
        checkActive: () -> Unit
    ): Uri? = Uri.parse(value).takeIf { hasDurableAccess(it, bookmarks) && matches(source, it, buffer, checkActive) }

    suspend fun relink(link: Link, uri: Uri): Link = io { check ->
        val normalized = uri.normalizeScheme()
        if (!matches(link.source, normalized, ByteArray(BUFFER_BYTES), check)) throw MissingSource(link.source.id)
        link.copy(uri = normalized, picked = true)
    }

    suspend fun prepareRestore(
        current: RegularCatalog, restore: Restore, keepMissing: Boolean = false
    ): RegularCatalog = io { check ->
        val archive = restore.archive.catalog
        val sourceIds = restore.links.mapTo(HashSet()) { it.source.id }
        if (sourceIds.size != archive.sourceCount || sourceIds.size != restore.links.size) {
            throw RegularCatalogBackup.Conflict()
        }
        val priorLocations = mutableMapOf<UUID, String>()
        val missingLocations = mutableMapOf<UUID, String>()
        val bookmarks = persistedReadBookmarks()
        val buffer = ByteArray(BUFFER_BYTES)
        val resolved = restore.links.mapNotNull { link ->
            check()
            if (archive.sourceAsset(link.source.id) != link.source) throw RegularCatalogBackup.Conflict()
            val live = matchingCurrentSource(current, link.source)
            if (live != null && live.uri != link.source.uri) priorLocations[live.id] = live.uri
            val selected = link.uri
            if (selected == null) {
                if (!keepMissing) throw MissingSource(link.source.id)
                // Keep an existing catalog's last known location for the later verified relink.
                priorLocations[link.source.id]?.let { missingLocations[link.source.id] = it }
                return@mapNotNull null
            }

            // The current link may have become readable again while the review was open.
            val retained = live?.uri?.takeIf { it != selected.toString() }
                ?.let { verifiedUri(link.source, it, bookmarks, buffer, check) }
            if (retained == null) link to selected else link.copy(uri = retained, picked = false) to retained
        }
        val relinks = resolved.filter { (link, uri) -> uri.toString() != link.source.uri }
            .associate { (link, uri) -> link.source.id to uri.toString() }
        val merged = RegularCatalogBackup.merge(current, archive, relinks + missingLocations, priorLocations, check)
        verifyResolvedLinks(resolved, check)
        merged
    }

    suspend fun prepareLiveRepair(current: RegularCatalog, links: List<Link>): RegularCatalog = io { check ->
        val sourceIds = links.mapTo(HashSet()) { it.source.id }
        if (links.isEmpty() || sourceIds.size != links.size) throw RegularCatalogBackup.Conflict()
        val resolved = links.map { link ->
            check()
            if (!link.picked || current.sourceAsset(link.source.id) != link.source) {
                throw RegularCatalogBackup.Conflict()
            }
            link to (link.uri ?: throw MissingSource(link.source.id))
        }
        val relinks = resolved.filter { (link, uri) -> uri.toString() != link.source.uri }
            .associate { (link, uri) -> link.source.id to uri.toString() }
        val repaired = RegularCatalogBackup.merge(current, current, relinks, checkActive = check)

        val buffer = ByteArray(BUFFER_BYTES)
        val bookmarks = persistedReadBookmarks()
        for ((link, replacement) in resolved) {
            val original = Uri.parse(link.source.uri)
            if (replacement != original && hasDurableAccess(original, bookmarks) &&
                matches(link.source, original, buffer, check)) {
                throw OriginalAvailable(link.source.id)
            }
        }
        verifyResolvedLinks(resolved, check)
        repaired
    }

    private fun verifyResolvedLinks(resolved: List<Pair<Link, Uri>>, checkActive: () -> Unit) {
        val buffer = ByteArray(BUFFER_BYTES)
        val distinctSources = resolved.distinctBy { (link, uri) ->
            val source = link.source
            source.copy(id = UUID(0, 0), uri = uri.toString())
        }
        fun verifySources() {
            for ((link, uri) in distinctSources) {
                if (!matches(link.source, uri, buffer, checkActive)) throw MissingSource(link.source.id)
            }
        }
        verifySources()
        var bookmarks = persistedReadBookmarks()
        val retained = mutableListOf<Uri>()
        try {
            for ((uri, links) in resolved.groupBy { (_, uri) -> uri }) {
                checkActive()
                if (hasDurableAccess(uri, bookmarks)) continue
                if (links.any { (link, _) -> link.picked }) {
                    try {
                        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        retained += uri
                    } catch (_: SecurityException) { }
                    bookmarks = persistedReadBookmarks()
                }
                if (uri !in bookmarks) throw MissingBookmark(links.first().first.source.id)
            }
            // A provider's grant can change bytes already verified for another link.
            if (retained.isNotEmpty()) verifySources()
            checkActive()
        } catch (failure: Throwable) {
            for (uri in retained) {
                try {
                    resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (release: SecurityException) {
                    failure.addSuppressed(release)
                }
            }
            throw failure
        }
    }

    suspend fun publish(catalog: RegularCatalog, uri: Uri, editorSource: Uri?): RegularCatalogCodec.Identity = io { check ->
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
            RegularCatalogDocumentWriter(context).publish(catalog, uri, editorSource,
                identity.byteLength, sha, { stage.inputStream() }, check)
            identity
        } finally {
            stage.delete()
        }
    }

    private fun persistedReadBookmarks(): Set<Uri> =
        resolver.persistedUriPermissions.filter { it.isReadPermission }.mapTo(HashSet()) { it.uri }

    private fun hasDurableAccess(uri: Uri, bookmarks: Set<Uri>): Boolean =
        !DocumentsContract.isDocumentUri(context, uri) || uri in bookmarks

    private fun matches(
        source: RegularCatalog.SourceAsset, uri: Uri, buffer: ByteArray, checkActive: () -> Unit
    ): Boolean {
        checkActive()
        if (uri.scheme != "content" || source.byteLength !in 1L..maxSourceBytes) return false
        return try {
            resolver.openInputStream(uri)?.use { input ->
                if (source.precisionFormat != null) {
                    source.openPrecision(input, checkActive)
                    true
                } else RegularCatalogSourceBytes.matches(input, source.sha256, source.byteLength, buffer, checkActive)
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
