package com.greenezone.gzphotoeditor.editor

import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Reviews distinct registered originals against the actual provider bytes. */
internal object RegularCatalogDuplicates {
    data class Group(val itemIds: List<UUID>)

    data class Report(val groups: List<Group>, val unavailableSources: Int)

    private data class Fingerprint(val sha256: String, val byteLength: Long)

    private data class Candidate(val itemId: UUID, val source: RegularCatalog.SourceAsset)

    private val scanGate = Mutex()

    suspend fun scan(
        catalog: RegularCatalog,
        maxSourceBytes: Long,
        open: (uri: String) -> InputStream?
    ): Report = scanGate.withLock {
        val coroutine = currentCoroutineContext()
        runInterruptible(Dispatchers.IO) {
            scanFiles(catalog, maxSourceBytes, open) { coroutine.ensureActive() }
        }
    }

    private fun scanFiles(
        catalog: RegularCatalog,
        maxSourceBytes: Long,
        open: (uri: String) -> InputStream?,
        checkActive: () -> Unit
    ): Report {
        val recorded = catalog.query().asSequence()
            .filterNot { it.origin is RegularCatalog.ItemOrigin.VirtualCopy }
            .map { Candidate(it.id, checkNotNull(catalog.sourceAsset(it.sourceAssetId))) }
            .groupBy { Fingerprint(it.source.sha256, it.source.byteLength) }
        val groups = mutableListOf<Group>()
        var unavailable = 0
        val buffer = ByteArray(64 * 1024)
        for ((identity, entries) in recorded) {
            checkActive()
            val distinct = entries.distinctBy { it.source.uri }
            if (distinct.size < 2) continue
            if (identity.byteLength !in 1L..maxSourceBytes) {
                unavailable += distinct.size
                continue
            }
            val verified = distinct.mapNotNull { candidate ->
                checkActive()
                val matched = try {
                    open(candidate.source.uri)?.use {
                        RegularCatalogSourceBytes.matches(it, identity.sha256, identity.byteLength, buffer, checkActive)
                    } == true
                } catch (_: IOException) {
                    false
                } catch (_: SecurityException) {
                    false
                }
                if (matched) candidate.itemId else {
                    unavailable++
                    null
                }
            }
            if (verified.size >= 2) groups += Group(verified)
        }
        return Report(groups, unavailable)
    }

}

/** Checks the exact encoded stream through EOF without retaining photo bytes. */
internal object RegularCatalogSourceBytes {
    fun matches(
        input: InputStream,
        sha256: String,
        byteLength: Long,
        buffer: ByteArray,
        checkActive: () -> Unit
    ): Boolean {
        require(byteLength > 0 && buffer.isNotEmpty())
        val digest = MessageDigest.getInstance("SHA-256")
        var remaining = byteLength
        while (remaining > 0L) {
            checkActive()
            val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (count <= 0) return false
            digest.update(buffer, 0, count)
            remaining -= count
        }
        checkActive()
        if (input.read() != -1) return false
        val hex = "0123456789abcdef"
        val actual = buildString(64) {
            for (value in digest.digest()) {
                val unsigned = value.toInt() and 255
                append(hex[unsigned ushr 4])
                append(hex[unsigned and 15])
            }
        }
        return actual == sha256
    }
}
