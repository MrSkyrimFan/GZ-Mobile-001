package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.system.ErrnoException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** App-private catalog custody. Only the atomically published file is authoritative. */
internal class RegularCatalogStore(
    context: Context,
    private val syncPublishedDirectory: (File) -> Unit = NativeWorkFiles::syncDirectory
) {
    data class Snapshot(val catalog: RegularCatalog, val identity: RegularCatalogCodec.Identity?)
    data class UnreadableIdentity(val byteLength: Long, val sha256: String)

    enum class Failure { STALE, CORRUPT, STORAGE, PUBLICATION_UNVERIFIED }

    sealed interface Result {
        data class Ok(val value: Snapshot) : Result
        data class Failed(
            val reason: Failure,
            val attemptedIdentity: RegularCatalogCodec.Identity? = null,
            val unreadable: UnreadableIdentity? = null
        ) : Result
    }

    private val root = File(context.filesDir, DIRECTORY_NAME)
    private val base = File(root, PUBLISHED_FILE_NAME).toPath()
    private val stage = File(root, STAGE_FILE_NAME).toPath()
    private val lock = File(root, LOCK_FILE_NAME).toPath()

    suspend fun load(): Result = readWithLock {}

    /** Reads the raw identity only when the Catalog offers an explicit recovery. */
    suspend fun loadForRecovery(): Result = readWithLock(includeUnreadable = true) {}

    /**
     * Verifies the published snapshot and excludes catalog writers until the caller's
     * adoption returns. The callback runs on IO. Keep it to the durable write and
     * avoid catalog re-entry, UI dispatch, or display state installation under the lease.
     */
    suspend fun withVerifiedSnapshot(adopt: suspend (Snapshot) -> Unit): Result = readWithLock(adopt = adopt)

    private suspend fun readWithLock(
        includeUnreadable: Boolean = false, adopt: suspend (Snapshot) -> Unit
    ): Result = locked {
        val context = currentCoroutineContext()
        cleanupStage()
        val snapshot = try {
            readPublished(checkActive = { context.ensureActive() })
        } catch (_: RegularCatalogCodec.Malformed) {
            if (!includeUnreadable) return@locked Result.Failed(Failure.CORRUPT)
            val unreadable = rawPublishedIdentity { context.ensureActive() }
                ?: return@locked Result.Failed(Failure.STORAGE)
            return@locked Result.Failed(Failure.CORRUPT, unreadable = unreadable)
        }
        adopt(snapshot)
        Result.Ok(snapshot)
    }

    /**
     * Replaces the exact expected snapshot. A null identity means an unpublished catalog.
     * Cancellation is checked before the rename. After the rename, read back the store if
     * a caller misses its receipt or a publication check cannot complete.
     */
    suspend fun commit(
        expected: RegularCatalogCodec.Identity?,
        catalog: RegularCatalog,
        checkActive: () -> Unit = {}
    ): Result = commitReviewed(expected, catalog, checkActive)

    suspend fun restoreBackup(
        expected: RegularCatalogCodec.Identity?,
        catalog: RegularCatalog,
        verifyBackup: suspend () -> Boolean,
        checkActive: () -> Unit
    ): Result = commitReviewed(expected, catalog, checkActive) {
        if (!verifyBackup()) throw RegularCatalogCodec.Stale()
    }

    private suspend fun commitReviewed(
        expected: RegularCatalogCodec.Identity?,
        catalog: RegularCatalog,
        checkActive: () -> Unit,
        beforeReplace: suspend () -> Unit = {}
    ): Result = locked {
        val check = publicationCheck(checkActive)
        check()
        val current = try {
            readPublished(checkActive = check).identity
        } catch (_: RegularCatalogCodec.Malformed) {
            return@locked Result.Failed(Failure.CORRUPT)
        }
        if (current != expected) return@locked Result.Failed(Failure.STALE)
        publish(catalog, check, beforeReplace)
    }

    /** Replaces only the reviewed unreadable file after retaining a distinct durable copy of its bytes. */
    suspend fun recoverUnreadable(
        expected: UnreadableIdentity,
        catalog: RegularCatalog,
        verifyBackup: suspend () -> Boolean,
        checkActive: () -> Unit
    ): Result = locked {
        val check = publicationCheck(checkActive)
        try {
            readPublished(checkActive = check)
            return@locked Result.Failed(Failure.STALE)
        } catch (_: RegularCatalogCodec.Malformed) {
            val current = try { rawPublishedIdentity(check) } catch (_: RegularCatalogCodec.Stale) { null }
            if (current != expected) return@locked Result.Failed(Failure.STALE)
        }
        publish(catalog, check) {
            check()
            preserveUnreadable(expected, check)
            if (!verifyBackup() || rawPublishedIdentity(check) != expected) throw RegularCatalogCodec.Stale()
        }
    }

    private suspend fun publicationCheck(checkActive: () -> Unit): () -> Unit {
        val context = currentCoroutineContext()
        return {
            context.ensureActive()
            checkActive()
            context.ensureActive()
        }
    }

    private suspend fun publish(
        catalog: RegularCatalog,
        check: () -> Unit,
        beforeReplace: suspend () -> Unit = {}
    ): Result {
        var identity: RegularCatalogCodec.Identity? = null
        var durableIdentity: RegularCatalogCodec.Identity? = null
        var moved = false
        var stageCreated = false
        return try {
            // A previous owner may have stopped after staging, before publication.
            if (Files.isRegularFile(stage, LinkOption.NOFOLLOW_LINKS)) Files.delete(stage)
            Files.createFile(stage)
            stageCreated = true
            identity = FileOutputStream(stage.toFile()).use { output ->
                val written = RegularCatalogCodec.write(catalog, output, check)
                output.fd.sync()
                written
            }
            read(stage.toFile(), identity, check)

            // Make the private catalog directory entry durable before its first publication.
            NativeWorkFiles.syncDirectory(requireNotNull(root.parentFile))
            try {
                beforeReplace()
            } catch (_: RegularCatalogCodec.Stale) {
                return Result.Failed(Failure.STALE)
            }
            withContext(NonCancellable) {
                check()
                Files.move(stage, base, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                moved = true
                syncPublishedDirectory(root)
                durableIdentity = identity
                val published = readPublished(expected = identity)
                if (published.identity != identity) throw IOException("The catalog publication could not be verified.")
                Result.Ok(published)
            }
        } catch (_: IOException) {
            publicationFailure(moved, durableIdentity)
        } catch (_: ErrnoException) {
            publicationFailure(moved, durableIdentity)
        } catch (_: SecurityException) {
            publicationFailure(moved, durableIdentity)
        } finally {
            if (stageCreated) cleanupStage()
        }
    }

    private fun rawPublishedIdentity(check: () -> Unit): UnreadableIdentity? =
        if (Files.notExists(base, LinkOption.NOFOLLOW_LINKS)) null else transferRaw(base, check)

    private fun transferRaw(path: Path, check: () -> Unit, output: OutputStream? = null): UnreadableIdentity {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("The catalog bytes are not in an app-private file.")
        }
        return FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { file ->
            val input = Channels.newInputStream(file)
            val expectedLength = file.size()
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(16 * 1024)
            var length = 0L
            while (true) {
                check()
                val count = input.read(buffer)
                if (count < 0) break
                length += count
                if (length > expectedLength) throw RegularCatalogCodec.Stale()
                digest.update(buffer, 0, count)
                output?.write(buffer, 0, count)
            }
            if (length != expectedLength || file.size() != expectedLength) throw RegularCatalogCodec.Stale()
            UnreadableIdentity(length, digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) })
        }
    }

    private fun preserveUnreadable(expected: UnreadableIdentity, check: () -> Unit) {
        val directory = Files.createTempDirectory(root.toPath(), UNREADABLE_DIR_PREFIX).toFile()
        val copyStage = File(directory, STAGE_FILE_NAME).toPath()
        val retained = File(directory, PUBLISHED_FILE_NAME).toPath()
        try {
            FileOutputStream(copyStage.toFile()).use { output ->
                if (transferRaw(base, check, output) != expected) throw RegularCatalogCodec.Stale()
                output.fd.sync()
            }
            if (transferRaw(copyStage, check) != expected) throw IOException("The unreadable copy failed verification.")
            check()
            Files.move(copyStage, retained, StandardCopyOption.ATOMIC_MOVE)
            NativeWorkFiles.syncDirectory(directory)
            NativeWorkFiles.syncDirectory(root)
        } finally {
            Files.deleteIfExists(copyStage)
        }
    }

    private fun readPublished(
        expected: RegularCatalogCodec.Identity? = null,
        checkActive: () -> Unit = {}
    ): Snapshot {
        checkActive()
        if (Files.notExists(base, LinkOption.NOFOLLOW_LINKS)) {
            if (expected != null) throw IOException("The published catalog is unavailable.")
            return Snapshot(RegularCatalog.empty(), null)
        }
        if (!Files.isRegularFile(base, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("The published catalog is not an app-private file.")
        }
        val decoded = read(base.toFile(), expected, checkActive)
        return Snapshot(decoded.catalog, decoded.identity)
    }

    private fun read(
        file: File,
        expected: RegularCatalogCodec.Identity?,
        checkActive: () -> Unit
    ): RegularCatalogCodec.Decoded = file.inputStream().use { input ->
        val size = input.channel.size()
        if (size !in 1L..RegularCatalogCodec.MAX_WIRE_BYTES) {
            throw RegularCatalogCodec.Malformed("Invalid catalog file size.")
        }
        val decoded = RegularCatalogCodec.read(input, expected, checkActive)
        if (input.channel.size() != size || decoded.identity.byteLength != size) {
            throw RegularCatalogCodec.Malformed("Catalog file length changed during the read.")
        }
        decoded
    }

    private suspend fun locked(action: suspend () -> Result): Result = withContext(Dispatchers.IO) {
        processLock.withLock {
            var completed: Result? = null
            try {
                val directory = root.toPath()
                Files.createDirectories(directory)
                if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) ||
                    (!Files.notExists(lock, LinkOption.NOFOLLOW_LINKS) &&
                        !Files.isRegularFile(lock, LinkOption.NOFOLLOW_LINKS))) {
                    return@withLock Result.Failed(Failure.STORAGE)
                }
                FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS).use { file ->
                    runInterruptible { file.lock() }.use {
                        currentCoroutineContext().ensureActive()
                        action().also { completed = it }
                    }
                }
            } catch (_: IOException) {
                completed ?: Result.Failed(Failure.STORAGE)
            } catch (_: ErrnoException) {
                completed ?: Result.Failed(Failure.STORAGE)
            } catch (_: SecurityException) {
                completed ?: Result.Failed(Failure.STORAGE)
            }
        }
    }

    private fun cleanupStage() {
        try {
            if (Files.isRegularFile(stage, LinkOption.NOFOLLOW_LINKS)) Files.deleteIfExists(stage)
        } catch (_: IOException) {
            // An unpublished file can be retried on a subsequent open.
        } catch (_: SecurityException) {
            // An unreadable stage has no authority over the published catalog.
        }
    }

    private fun publicationFailure(moved: Boolean, identity: RegularCatalogCodec.Identity?): Result.Failed =
        if (moved) Result.Failed(Failure.PUBLICATION_UNVERIFIED, identity) else Result.Failed(Failure.STORAGE)

    companion object {
        const val DIRECTORY_NAME = "regular-catalog"
        const val PUBLISHED_FILE_NAME = "catalog.bin"
        const val STAGE_FILE_NAME = "catalog.stage"
        const val UNREADABLE_DIR_PREFIX = "unread-"
        private const val LOCK_FILE_NAME = "catalog.lock"
        private val processLock = Mutex()
    }
}
