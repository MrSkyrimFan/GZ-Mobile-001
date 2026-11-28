package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.system.ErrnoException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** App-private catalog custody. Only the atomically published file is authoritative. */
internal class RegularCatalogStore(context: Context) {
    data class Snapshot(val catalog: RegularCatalog, val identity: RegularCatalogCodec.Identity?)

    enum class Failure { STALE, CORRUPT, STORAGE, PUBLICATION_UNVERIFIED }

    sealed interface Result {
        data class Ok(val value: Snapshot) : Result
        data class Failed(
            val reason: Failure,
            val attemptedIdentity: RegularCatalogCodec.Identity? = null
        ) : Result
    }

    private val root = File(context.filesDir, DIRECTORY_NAME)
    private val base = File(root, PUBLISHED_FILE_NAME).toPath()
    private val stage = File(root, STAGE_FILE_NAME).toPath()
    private val lock = File(root, LOCK_FILE_NAME).toPath()

    suspend fun load(): Result = readWithLock {}

    /**
     * Verifies the published snapshot and excludes catalog writers until the caller's
     * adoption returns. The callback runs on the caller's dispatcher. It must not
     * re-enter a catalog store, and must acquire any secondary store after this lease.
     */
    suspend fun withVerifiedSnapshot(adopt: suspend (Snapshot) -> Unit): Result {
        val caller = currentCoroutineContext().minusKey(Job)
        return readWithLock { snapshot -> withContext(caller) { adopt(snapshot) } }
    }

    private suspend fun readWithLock(adopt: suspend (Snapshot) -> Unit): Result = locked {
        val context = currentCoroutineContext()
        cleanupStage()
        val snapshot = try {
            readPublished(checkActive = { context.ensureActive() })
        } catch (_: RegularCatalogCodec.Malformed) {
            return@locked Result.Failed(Failure.CORRUPT)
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
    ): Result = locked {
        val context = currentCoroutineContext()
        val check = {
            context.ensureActive()
            checkActive()
            context.ensureActive()
        }
        check()
        val current = try {
            readPublished(checkActive = check).identity
        } catch (_: RegularCatalogCodec.Malformed) {
            return@locked Result.Failed(Failure.CORRUPT)
        }
        if (current != expected) return@locked Result.Failed(Failure.STALE)

        var identity: RegularCatalogCodec.Identity? = null
        var moved = false
        var stageCreated = false
        try {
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
            withContext(NonCancellable) {
                check()
                Files.move(stage, base, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                moved = true
                NativeWorkFiles.syncDirectory(root)
                val published = readPublished(expected = identity)
                if (published.identity != identity) throw IOException("The catalog publication could not be verified.")
                Result.Ok(published)
            }
        } catch (_: IOException) {
            publicationFailure(moved, identity)
        } catch (_: ErrnoException) {
            publicationFailure(moved, identity)
        } catch (_: SecurityException) {
            publicationFailure(moved, identity)
        } finally {
            if (stageCreated) cleanupStage()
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
        private const val LOCK_FILE_NAME = "catalog.lock"
        private val processLock = Mutex()
    }
}
