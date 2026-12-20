package com.greenezone.gzphotoeditor.editor

import android.content.Context
import androidx.core.util.AtomicFile
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.FilterInputStream
import java.nio.channels.Channels
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import java.util.UUID

enum class ProjectKind { PHOTO, COLLAGE, PRO, GIF }

/** Identity is independent of the display name; version is exact stored-byte custody. */
data class NamedProjectRef(
    val kind: ProjectKind,
    val id: String,
    val name: String,
    val version: String
)

sealed interface ProjectSaveIntent {
    data class Create(val name: String) : ProjectSaveIntent
    data class Update(val expected: NamedProjectRef) : ProjectSaveIntent
    data class Replace(val expected: NamedProjectRef) : ProjectSaveIntent
}

sealed interface ProjectSaveResult {
    data class Saved(val project: NamedProjectRef) : ProjectSaveResult
    data class Exists(val project: NamedProjectRef) : ProjectSaveResult
    data class Rejected(val reason: ProjectSaveFailure) : ProjectSaveResult
}

enum class ProjectSaveFailure {
    INVALID_NAME, INVALID_DOCUMENT, FULL, TOO_LARGE, TARGET_CHANGED, STORAGE_FAILURE
}

data class NamedProject<T>(val project: NamedProjectRef, val content: T)

internal val ProjectSaveIntent.requestedName: String
    get() = when (this) {
        is ProjectSaveIntent.Create -> name
        is ProjectSaveIntent.Update -> expected.name
        is ProjectSaveIntent.Replace -> expected.name
    }

internal val ProjectSaveIntent.expectedProject: NamedProjectRef?
    get() = when (this) {
        is ProjectSaveIntent.Create -> null
        is ProjectSaveIntent.Update -> expected
        is ProjectSaveIntent.Replace -> expected
    }

/**
 * B1 bookkeeping only: existing payload formats/quotas/names are unchanged.
 *
 * A UUID is reserved and read back BEFORE a payload is published. A reservation
 * does not establish an active UI target: only a verified payload save returns
 * Saved. Missing payloads always receive a new UUID, even if a failed write or
 * interrupted deletion left a sidecar. Existing payloads retain their UUID.
 *
 * Callers hold their store lock across identity, validation and payload IO.
 */
internal object NamedProjectIdentity {
    private fun file(
        context: Context, kind: ProjectKind, name: String, createDirectory: Boolean = true
    ): File {
        val directory = File(context.filesDir,
            "named-project-identities/" + kind.name.lowercase(Locale.ROOT))
        if (createDirectory && !directory.isDirectory && !directory.mkdirs())
            throw IOException("Project identity directory is unavailable")
        val key = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(name.toByteArray(Charsets.UTF_8))
        return File(directory, "$key.id")
    }

    private fun canonicalId(raw: String): String {
        return try {
            val id = UUID.fromString(raw).toString()
            if (id != raw) throw IOException("Invalid project identity")
            id
        } catch (failure: IllegalArgumentException) {
            throw IOException("Invalid project identity", failure)
        }
    }

    private fun readId(base: File): String {
        return AtomicFile(base).openRead().use { input ->
            if (input.channel.size() !in 1L..64L) throw IOException("Invalid project identity size")
            canonicalId(input.bufferedReader(Charsets.UTF_8).readText())
        }
    }

    fun reserve(context: Context, kind: ProjectKind, name: String, payloadExists: Boolean): String {
        val base = file(context, kind, name)
        if (payloadExists && (base.exists() || File(base.path + ".bak").exists())) return readId(base)
        val id = UUID.randomUUID().toString()
        val atomic = AtomicFile(base)
        val stream = atomic.startWrite()
        try {
            stream.write(id.toByteArray(Charsets.UTF_8))
            stream.fd.sync()
            atomic.finishWrite(stream)
        } catch (failure: Throwable) {
            atomic.failWrite(stream)
            throw failure
        }
        if (readId(base) != id) throw IOException("Project identity publication failed")
        return id
    }

    fun reference(context: Context, kind: ProjectKind, name: String, version: String): NamedProjectRef =
        NamedProjectRef(kind, reserve(context, kind, name, payloadExists = true), name, version)

    /** Read an already published identity. The caller holds its named store lock and owns the payload digest. */
    fun existingReference(context: Context, kind: ProjectKind, name: String, version: String): NamedProjectRef? {
        if (version.length != 64 || version.any { it !in '0'..'9' && it !in 'a'..'f' }) return null
        return try {
            val base = file(context, kind, name, createDirectory = false)
            if (!Files.isRegularFile(base.toPath(), LinkOption.NOFOLLOW_LINKS) ||
                !Files.notExists(File(base.path + ".bak").toPath(), LinkOption.NOFOLLOW_LINKS) ||
                !Files.notExists(File(base.path + ".new").toPath(), LinkOption.NOFOLLOW_LINKS)
            ) return null
            val id = DataInputStream(base.inputStream()).use { input ->
                val bytes = ByteArray(36)
                input.readFully(bytes)
                if (input.read() != -1) return null
                canonicalId(bytes.toString(Charsets.UTF_8))
            }
            NamedProjectRef(kind, id, name, version)
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    /** Existing legacy callers may delete by name; any later create still gets a new UUID. */
    fun forget(context: Context, kind: ProjectKind, name: String) {
        try { AtomicFile(file(context, kind, name)).delete() } catch (_: Exception) { }
    }

    fun authorize(kind: ProjectKind, intent: ProjectSaveIntent, current: NamedProjectRef?): ProjectSaveResult? =
        when (intent) {
            is ProjectSaveIntent.Create -> current?.let { ProjectSaveResult.Exists(it) }
            is ProjectSaveIntent.Update, is ProjectSaveIntent.Replace -> {
                val expected = intent.expectedProject!!
                if (expected.kind != kind || current == null || expected != current)
                    ProjectSaveResult.Rejected(ProjectSaveFailure.TARGET_CHANGED)
                else null
            }
        }

    fun version(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }

    data class ReadPayload<T>(val content: T, val version: String)

    /** Opt-in validation of complete bounded bytes before permitting AtomicFile recovery. */
    class PayloadValidation(val maxBytes: Long, val isValid: (ByteArray) -> Boolean) {
        init {
            require(maxBytes in 1L..Int.MAX_VALUE.toLong())
        }
    }

    fun <T> readPayload(base: File, maxBytes: Long, parse: (InputStream, Long) -> T?): ReadPayload<T>? {
        recoverPublication(base, maxBytes)
        return readRawPayload(base, maxBytes, parse = parse)
    }

    fun <T> readPayload(base: File, validation: PayloadValidation,
        parse: (InputStream, Long) -> T?): ReadPayload<T>? {
        val selected = recoverValidatedPublication(base, validation) ?: return null
        return readSelection(base, selected.version, validation.maxBytes, parse)
    }

    private fun <T> readRawPayload(base: File, maxBytes: Long, recoverAtomic: Boolean = true,
        parse: (InputStream, Long) -> T?): ReadPayload<T>? {
        val backup = File(base.path + ".bak")
        val staging = File(base.path + ".new")
        if (!recoverAtomic) {
            val backupExists = existsRaw(backup)
            val authoritative = if (backupExists) backup else base
            val noFollow = LinkOption.NOFOLLOW_LINKS
            if ((existsRaw(base) && !Files.isRegularFile(base.toPath(), noFollow)) ||
                !Files.isRegularFile(authoritative.toPath(), noFollow) || Files.isSymbolicLink(staging.toPath()) ||
                (backupExists && existsRaw(staging) && !Files.isRegularFile(staging.toPath(), noFollow))
            ) return null
            return Files.newByteChannel(authoritative.toPath(), StandardOpenOption.READ, noFollow).use { channel ->
                readPayloadStream(Channels.newInputStream(channel), channel::size, maxBytes, parse)
            }
        }
        if ((base.exists() && !base.isFile) || (backup.exists() && !backup.isFile)) return null
        val authoritative = if (backup.exists()) backup else base
        if (!authoritative.isFile || authoritative.length() !in 1L..maxBytes) return null
        // Keep an intact base readable in the presence of a non-file staging
        // path without letting AtomicFile remove it. A backup makes that state ambiguous.
        val obstructedStage = staging.exists() && !staging.isFile
        if (obstructedStage && backup.exists()) return null
        val source = if (obstructedStage) base.inputStream() else AtomicFile(base).openRead()
        return source.use { input -> readPayloadStream(input, input.channel::size, maxBytes, parse) }
    }

    private fun <T> readPayloadStream(input: InputStream, size: () -> Long, maxBytes: Long,
        parse: (InputStream, Long) -> T?): ReadPayload<T>? {
        val length = size()
        if (length !in 1L..maxBytes) return null
        val digest = MessageDigest.getInstance("SHA-256")
        val hashed = DigestInputStream(input, digest)
        val bounded = object : FilterInputStream(hashed) {
            private var remaining = length
            override fun read(): Int {
                val next = hashed.read()
                if (remaining == 0L) {
                    if (next != -1) throw IOException("Project grew while reading")
                    return -1
                }
                if (next == -1) throw IOException("Truncated project")
                remaining--
                return next
            }
            override fun read(buffer: ByteArray, offset: Int, count: Int): Int {
                if (count == 0) return 0
                if (remaining == 0L) return read()
                val amount = hashed.read(buffer, offset, minOf(count.toLong(), remaining).toInt())
                if (amount <= 0) throw IOException("Truncated project")
                remaining -= amount
                return amount
            }
            // The outer use owns the stream, even when a parser closes its reader.
            override fun close() = Unit
        }
        val content = parse(bounded, length) ?: return null
        // A parser may stop early. Complete the bounded digest without retaining bytes.
        val buffer = ByteArray(8192)
        while (bounded.read(buffer) >= 0) { }
        if (size() != length) throw IOException("Project changed while reading")
        return ReadPayload(content, hex(digest.digest()))
    }

    private fun probePayload(base: File, validation: PayloadValidation,
        expectedVersion: String? = null): ReadPayload<ByteArray>? {
        val selected = readRawPayload(base, validation.maxBytes, recoverAtomic = false) { input, length ->
            ByteArray(length.toInt()).also { DataInputStream(input).readFully(it) }
        } ?: return null
        if (expectedVersion != null && selected.version != expectedVersion) return null
        return selected.takeIf { validation.isValid(it.content) }
    }

    private fun requireRawSelection(base: File, version: String, maxBytes: Long) {
        if (rawFileVersion(base, maxBytes, recoverAtomic = false) != version) {
            throw IOException("The selected project bytes changed")
        }
    }

    private fun <T> readSelection(base: File, version: String, maxBytes: Long,
        parse: (InputStream, Long) -> T?): ReadPayload<T> {
        requireRawSelection(base, version, maxBytes)
        val opened = readRawPayload(base, maxBytes, parse = parse)
            ?: throw IOException("The selected project could not be opened")
        if (opened.version != version) throw IOException("The selected project bytes changed")
        return opened
    }

    fun fileVersion(base: File, maxBytes: Long): String? {
        recoverPublication(base, maxBytes)
        return rawFileVersion(base, maxBytes)
    }

    private fun rawFileVersion(base: File, maxBytes: Long, recoverAtomic: Boolean = true): String? =
        readRawPayload(base, maxBytes, recoverAtomic) { input, length ->
            val buffer = ByteArray(8192)
            var remaining = length
            while (remaining > 0) {
                val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (count <= 0) throw IOException("Truncated project")
                remaining -= count
            }
            if (input.read() != -1) throw IOException("Project grew while reading")
            true
        }?.version

    fun verify(base: File, bytes: ByteArray, maxBytes: Long) {
        if (rawFileVersion(base, maxBytes) != version(bytes))
            throw IOException("Project publication could not be verified")
    }

    fun verify(base: File, bytes: ByteArray, validation: PayloadValidation) {
        if (probePayload(base, validation, version(bytes)) == null)
            throw IOException("Project publication could not be verified")
    }

    private const val PENDING_SUFFIX = ".save-pending"
    private const val PREVIOUS_SUFFIX = ".save-previous"
    private data class Publication(val previous: String?, val next: String)

    fun hasPendingPublication(base: File): Boolean {
        val marker = File(base.path + PENDING_SUFFIX)
        return marker.exists() || File(marker.path + ".bak").exists()
    }

    private fun removeAtomic(base: File) {
        AtomicFile(base).delete()
        if (base.exists() || File(base.path + ".bak").exists() || File(base.path + ".new").exists())
            throw IOException("Could not remove project transaction metadata")
    }

    private fun writeAtomic(base: File, bytes: ByteArray) {
        val atomic = AtomicFile(base)
        val stream = atomic.startWrite()
        try {
            stream.write(bytes)
            stream.fd.sync()
            atomic.finishWrite(stream)
        } catch (failure: Throwable) {
            atomic.failWrite(stream)
            throw failure
        }
    }

    private fun writeMarker(base: File, publication: Publication) {
        val marker = File(base.path + PENDING_SUFFIX)
        val bytes = JSONObject().put("version", 1)
            .put("previous", publication.previous ?: "")
            .put("next", publication.next).toString().toByteArray(Charsets.UTF_8)
        writeAtomic(marker, bytes)
        verify(marker, bytes, 1024)
    }

    private fun readMarker(base: File, recoverAtomic: Boolean = true): Publication {
        val marker = File(base.path + PENDING_SUFFIX)
        val loaded = readRawPayload(marker, 1024, recoverAtomic) { input, _ ->
            JSONObject(input.bufferedReader(Charsets.UTF_8).readText())
        }?.content ?: throw IOException("Project transaction marker is unavailable")
        if (loaded.optInt("version", -1) != 1) throw IOException("Unknown project transaction")
        val previous = loaded.getString("previous").takeIf { it.isNotEmpty() }
        val next = loaded.getString("next")
        val hash = Regex("[0-9a-f]{64}")
        if ((previous != null && !hash.matches(previous)) || !hash.matches(next))
            throw IOException("Invalid project transaction hashes")
        return Publication(previous, next)
    }

    private fun copyVerified(source: File, destination: File, maxBytes: Long): String {
        val expected = rawFileVersion(source, maxBytes)
            ?: throw IOException("Healthy project recovery bytes are unavailable")
        val atomic = AtomicFile(destination)
        val output = atomic.startWrite()
        try {
            val copied = readRawPayload(source, maxBytes) { input, _ ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
                true
            } ?: throw IOException("Could not read project recovery bytes")
            if (copied.version != expected) throw IOException("Project changed while preserving recovery")
            output.fd.sync()
            atomic.finishWrite(output)
        } catch (failure: Throwable) {
            atomic.failWrite(output)
            throw failure
        }
        if (rawFileVersion(destination, maxBytes) != expected)
            throw IOException("Project recovery copy could not be verified")
        return expected
    }

    private fun rollbackPublication(base: File, publication: Publication, maxBytes: Long) {
        val previous = File(base.path + PREVIOUS_SUFFIX)
        // Re-establish the marker if commit-marker removal failed ambiguously.
        // Loads must not expose the replacement until rollback is completed.
        if (!hasPendingPublication(base)) writeMarker(base, publication)
        if (publication.previous == null) {
            removeAtomic(base)
        } else if (rawFileVersion(base, maxBytes) != publication.previous) {
            // A rejected startWrite may leave the verified old payload untouched.
            // Do not rewrite it through the same blocked staging path: only a
            // payload that actually changed needs restoration from the old copy.
            if (rawFileVersion(previous, maxBytes) != publication.previous)
                throw IOException("The previous healthy project is not available for recovery")
            val restored = copyVerified(previous, base, maxBytes)
            if (restored != publication.previous) throw IOException("Project rollback did not match")
        }
        removeAtomic(File(base.path + PENDING_SUFFIX))
        // After marker removal the restored old state is authoritative. Cleanup
        // failure cannot change that outcome or turn it into a failed publication.
        try { removeAtomic(previous) } catch (_: Exception) { }
    }

    private fun writeVerifiedCopy(destination: File, selected: ReadPayload<ByteArray>, maxBytes: Long) {
        writeAtomic(destination, selected.content)
        requireRawSelection(destination, selected.version, maxBytes)
    }

    private fun existsRaw(file: File): Boolean = !Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS)

    private fun hasPayload(base: File): Boolean = existsRaw(base) || existsRaw(File(base.path + ".bak"))

    private fun recoverValidatedPublication(base: File, validation: PayloadValidation): ReadPayload<ByteArray>? {
        val marker = File(base.path + PENDING_SUFFIX)
        if (hasPayload(marker)) {
            return rollbackValidatedPublication(base, readMarker(base, recoverAtomic = false), validation)
        }
        val selected = probePayload(base, validation)
        if (hasPayload(marker)) throw IOException("The project transaction changed while reading")
        if (selected != null || !hasPayload(base)) cleanAbandonedPublication(base)
        return selected
    }

    private fun rollbackValidatedPublication(base: File, publication: Publication,
        validation: PayloadValidation, restoreMarkerIfMissing: Boolean = false): ReadPayload<ByteArray>? {
        val previous = File(base.path + PREVIOUS_SUFFIX)
        val marker = File(base.path + PENDING_SUFFIX)
        // The marker's previous digest selects authority before the codec runs.
        val retained = publication.previous?.let { expected -> probePayload(base, validation, expected) }
        val selected = publication.previous?.let { expected ->
            retained ?: probePayload(previous, validation, expected)
                ?: throw IOException("The previous healthy project is not available for recovery")
        }
        if (hasPayload(marker)) {
            if (readMarker(base, recoverAtomic = false) != publication)
                throw IOException("The project rollback marker changed")
        } else if (restoreMarkerIfMissing) {
            writeMarker(base, publication)
        } else {
            throw IOException("The project rollback marker is unavailable")
        }
        when {
            selected == null -> removeAtomic(base)
            retained == null -> writeVerifiedCopy(base, selected, validation.maxBytes)
            else -> readSelection(base, selected.version, validation.maxBytes) { _, _ -> true }
        }
        removeAtomic(marker)
        try { removeAtomic(previous) } catch (_: Exception) { }
        return selected
    }

    /**
     * The existing native format stays at base. The bounded previous-byte copy
     * remains recoverable until the new bytes have passed validation AND the
     * durable pending marker has been removed. A failed validation restores old
     * bytes; an interrupted rollback remains marked and is retried before reads.
     *
     * verifyPublished is injectable only for a bounded publication-failure test.
     */
    fun publish(base: File, bytes: ByteArray, maxBytes: Long,
        verifyPublished: (File, ByteArray, Long) -> Unit = ::verify): String =
        publish(base, bytes, maxBytes, validation = null) { verifyPublished(base, bytes, maxBytes) }

    fun publish(base: File, bytes: ByteArray, validation: PayloadValidation,
        verifyPublished: (File, ByteArray, PayloadValidation) -> Unit = ::verify): String =
        publish(base, bytes, validation.maxBytes, validation) { verifyPublished(base, bytes, validation) }

    private fun publish(base: File, bytes: ByteArray, maxBytes: Long, validation: PayloadValidation?,
        verifyPublished: () -> Unit): String {
        if (bytes.isEmpty() || bytes.size.toLong() > maxBytes)
            throw IOException("Project exceeds its publication bound")
        if (validation != null && !validation.isValid(bytes))
            throw IOException("The project bytes could not be verified before publication")
        // Validate before recovery or hash/copy reads: AtomicFile can otherwise
        // remove an empty non-file staging path while merely opening the base.
        for (path in listOf(base, File(base.path + ".bak"), File(base.path + ".new"))) {
            val invalid = if (validation == null) path.exists() && !path.isFile
                else existsRaw(path) && !Files.isRegularFile(path.toPath(), LinkOption.NOFOLLOW_LINKS)
            if (invalid) throw IOException("Project publication path is not a regular file")
        }
        val previous = File(base.path + PREVIOUS_SUFFIX)
        val selected = if (validation == null) {
            recoverPublication(base, maxBytes)
            null
        } else recoverValidatedPublication(base, validation)
        val previousVersion = when {
            selected != null -> {
                requireRawSelection(base, selected.version, maxBytes)
                writeVerifiedCopy(previous, selected, maxBytes)
                selected.version
            }
            validation != null && hasPayload(base) ->
                throw IOException("The previous healthy project is not available for publication")
            validation == null && (base.exists() || File(base.path + ".bak").exists()) ->
                copyVerified(base, previous, maxBytes)
            else -> {
                try { removeAtomic(previous) } catch (_: Exception) { }
                null
            }
        }
        val publication = Publication(previousVersion, version(bytes))
        try {
            writeMarker(base, publication)
            writeAtomic(base, bytes)
            verifyPublished()
            // This is the success commit point. No fallible payload/identity
            // reads are performed after it to create an acknowledgement.
            removeAtomic(File(base.path + PENDING_SUFFIX))
        } catch (failure: Throwable) {
            try {
                if (validation == null) {
                    rollbackPublication(base, publication, maxBytes)
                } else {
                    rollbackValidatedPublication(base, publication, validation, restoreMarkerIfMissing = true)
                }
            } catch (rollbackFailure: Throwable) {
                failure.addSuppressed(rollbackFailure)
                // Keep both the marker and verified previous copy for recovery.
            }
            throw failure
        }
        try { removeAtomic(previous) } catch (_: Exception) { }
        return publication.next
    }

    fun recoverPublication(base: File, maxBytes: Long) {
        if (hasPendingPublication(base)) {
            rollbackPublication(base, readMarker(base), maxBytes)
        } else cleanAbandonedPublication(base)
    }

    private fun cleanAbandonedPublication(base: File) {
        // A crash before marker publication never touched the native file.
        try { removeAtomic(File(base.path + PREVIOUS_SUFFIX)) } catch (_: Exception) { }
        try { removeAtomic(File(base.path + PENDING_SUFFIX)) } catch (_: Exception) { }
    }

    /** Listing remains metadata-only; an unresolved record stays counted/listed. */
    fun recoverDirectory(directory: File, extension: String, maxBytes: Long) {
        directory.listFiles()?.mapNotNull { file ->
            val marker = file.name.removeSuffix(".bak")
            if (!marker.endsWith(extension + PENDING_SUFFIX)) null
            else File(directory, marker.removeSuffix(PENDING_SUFFIX))
        }?.distinctBy { it.path }?.forEach { base ->
            try { recoverPublication(base, maxBytes) } catch (_: Exception) { }
        }
    }
}
