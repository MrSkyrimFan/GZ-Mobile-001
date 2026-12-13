package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.system.ErrnoException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Per-job private journal. This store never opens a provider or deletes encoded output stages. */
internal class RegularBatchExportStore(
    context: Context,
    private val jobId: UUID,
    private val onPublicationBoundary: (Boundary) -> Unit = {}
) {
    enum class Boundary { STAGE_VERIFIED, AUTHORITY_MOVED }
    enum class Failure { STALE, INVALID_SUCCESSOR, CORRUPT, STORAGE, PUBLICATION_UNVERIFIED }

    data class Snapshot(val job: RegularBatchExport?, val identity: RegularBatchExportCodec.Identity?)

    sealed interface Result {
        data class Ok(val snapshot: Snapshot) : Result
        data class Failed(
            val reason: Failure,
            val attemptedIdentity: RegularBatchExportCodec.Identity? = null
        ) : Result
    }

    private val files = context.filesDir
    private val jobs = File(files, DIRECTORY_NAME)
    private val root = File(jobs, jobId.toString())
    private val published = File(root, PUBLISHED_FILE_NAME).toPath()
    private val stage = File(root, STAGE_FILE_NAME).toPath()
    private val lock = File(root, LOCK_FILE_NAME).toPath()

    init {
        require(jobId.mostSignificantBits != 0L || jobId.leastSignificantBits != 0L)
    }

    suspend fun load(): Result = locked {
        val coroutine = currentCoroutineContext()
        val current = readPublished { coroutine.ensureActive() }
        // An unreadable authority cannot authorize cleanup of related files.
        cleanupStage()
        Result.Ok(current)
    }

    /** Keep a short destination authorization ordered with writers to this exact revision. */
    suspend fun withCurrentSnapshot(expected: RegularBatchExportCodec.Identity, action: () -> Unit): Result {
        var authorization: kotlin.Result<Unit>? = null
        val result = locked {
            val coroutine = currentCoroutineContext()
            val current = readPublished { coroutine.ensureActive() }
            if (current.identity != expected) return@locked Result.Failed(Failure.STALE)
            coroutine.ensureActive()
            authorization = runCatching(action)
            Result.Ok(current)
        }
        authorization?.getOrThrow()
        return result
    }

    /** Null expects a fresh job. Repeating an already acknowledged exact revision is a read-only no-op. */
    suspend fun commit(
        expected: RegularBatchExportCodec.Identity?,
        next: RegularBatchExport,
        checkActive: () -> Unit = {}
    ): Result = update(expected, checkActive) { next }

    /** Call only after the preceding copy owner has stopped. A copying record becomes uncertain. */
    suspend fun recoverInterrupted(
        expected: RegularBatchExportCodec.Identity,
        checkActive: () -> Unit = {}
    ): Result = update(expected, checkActive) { current ->
        current?.let {
            (it.recoverAfterInterruption(it.revision) as? RegularBatchExport.Update.Accepted)?.job
        }
    }

    private suspend fun update(
        expected: RegularBatchExportCodec.Identity?,
        checkActive: () -> Unit,
        next: (RegularBatchExport?) -> RegularBatchExport?
    ): Result = locked {
        val coroutine = currentCoroutineContext()
        val check = {
            coroutine.ensureActive()
            checkActive()
            coroutine.ensureActive()
        }
        val previous = readPublished(checkActive = check)
        if (previous.identity != expected) return@locked Result.Failed(Failure.STALE)
        val candidate = next(previous.job) ?: return@locked Result.Failed(Failure.INVALID_SUCCESSOR)
        if (candidate.jobId != jobId) return@locked Result.Failed(Failure.INVALID_SUCCESSOR)
        if (candidate.snapshot == previous.job?.snapshot) return@locked Result.Ok(previous)
        val valid = previous.job?.let { isSuccessor(it, candidate) } ?: isInitial(candidate)
        if (!valid) return@locked Result.Failed(Failure.INVALID_SUCCESSOR)
        publish(candidate, check)
    }

    private suspend fun publish(job: RegularBatchExport, check: () -> Unit): Result {
        var attempted: RegularBatchExportCodec.Identity? = null
        var moved = false
        var created = false
        return try {
            check()
            cleanupStage()
            Files.createFile(stage)
            created = true
            val identity = FileOutputStream(stage.toFile()).use { output ->
                val written = RegularBatchExportCodec.write(job, output, check)
                output.fd.sync()
                written
            }
            attempted = identity
            val staged = read(stage, identity, check)
            if (staged.job.snapshot != job.snapshot) throw IOException("Staged batch readback differs.")
            onPublicationBoundary(Boundary.STAGE_VERIFIED)
            NativeWorkFiles.syncDirectory(files)
            NativeWorkFiles.syncDirectory(jobs)
            withContext(NonCancellable) {
                check()
                Files.move(stage, published, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                moved = true
                NativeWorkFiles.syncDirectory(root)
                onPublicationBoundary(Boundary.AUTHORITY_MOVED)
                val verified = readPublished(identity) {}
                if (verified.job?.snapshot != job.snapshot) throw IOException("Published batch readback differs.")
                Result.Ok(verified)
            }
        } catch (_: IOException) {
            publicationFailure(moved, attempted)
        } catch (_: ErrnoException) {
            publicationFailure(moved, attempted)
        } catch (_: SecurityException) {
            publicationFailure(moved, attempted)
        } finally {
            if (created) cleanupStage()
        }
    }

    private fun readPublished(
        expected: RegularBatchExportCodec.Identity? = null,
        checkActive: () -> Unit
    ): Snapshot {
        checkActive()
        if (Files.notExists(published, LinkOption.NOFOLLOW_LINKS)) {
            if (expected != null) throw IOException("Published batch journal is missing.")
            return Snapshot(null, null)
        }
        val value = read(published, expected, checkActive)
        return Snapshot(value.job, value.identity)
    }

    private fun read(
        path: Path, expected: RegularBatchExportCodec.Identity?, checkActive: () -> Unit
    ): RegularBatchExportCodec.Decoded {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw RegularBatchExportCodec.Malformed("Batch authority is not a private regular file.")
        }
        return path.toFile().inputStream().use { stream ->
            val size = stream.channel.size()
            if (size !in 1L..RegularBatchExportCodec.MAX_WIRE_BYTES) {
                throw RegularBatchExportCodec.Malformed("Invalid batch journal size.")
            }
            val decoded = RegularBatchExportCodec.read(stream, expected, checkActive)
            if (stream.channel.size() != size || decoded.identity.byteLength != size || decoded.job.jobId != jobId) {
                throw RegularBatchExportCodec.Malformed("Batch journal size or owner differs.")
            }
            decoded
        }
    }

    private suspend fun locked(action: suspend () -> Result): Result = withContext(Dispatchers.IO) {
        processLock.withLock {
            var completed: Result? = null
            try {
                ensureDirectory(jobs.toPath())
                ensureDirectory(root.toPath())
                if (!Files.notExists(lock, LinkOption.NOFOLLOW_LINKS) &&
                    !Files.isRegularFile(lock, LinkOption.NOFOLLOW_LINKS)) {
                    return@withLock Result.Failed(Failure.STORAGE)
                }
                FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS).use { channel ->
                    runInterruptible { channel.lock() }.use {
                        currentCoroutineContext().ensureActive()
                        action().also { completed = it }
                    }
                }
            } catch (_: RegularBatchExportCodec.Malformed) {
                completed ?: Result.Failed(Failure.CORRUPT)
            } catch (_: IOException) {
                completed ?: Result.Failed(Failure.STORAGE)
            } catch (_: ErrnoException) {
                completed ?: Result.Failed(Failure.STORAGE)
            } catch (_: SecurityException) {
                completed ?: Result.Failed(Failure.STORAGE)
            }
        }
    }

    private fun ensureDirectory(directory: Path) {
        if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) {
            try {
                Files.createDirectory(directory)
            } catch (_: FileAlreadyExistsException) {
                // A concurrent process can create this directory before the file lock exists.
            }
        }
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Batch journal directory is unavailable.")
        }
    }

    private fun cleanupStage() {
        try {
            if (Files.isRegularFile(stage, LinkOption.NOFOLLOW_LINKS)) Files.deleteIfExists(stage)
        } catch (_: IOException) {
            // A stale unacknowledged stage has no authority over the journal.
        } catch (_: SecurityException) {
            // The same stage name will fail closed if it cannot be safely replaced.
        }
    }

    private fun isInitial(job: RegularBatchExport): Boolean = job.revision == 0L &&
        job.status == RegularBatchExport.JobStatus.ACTIVE &&
        job.items.all { item -> item.outputs.all { it.phase == RegularBatchExport.Phase.PLANNED } }

    private fun isSuccessor(before: RegularBatchExport, after: RegularBatchExport): Boolean {
        if (before.revision == Long.MAX_VALUE || after.revision != before.revision + 1 ||
            before.snapshot.rendering != after.snapshot.rendering || before.items.size != after.items.size ||
            before.snapshot.copy(revision = after.revision) == after.snapshot) return false
        val canceledFreshCopy = before.status == RegularBatchExport.JobStatus.CANCELED &&
            after.status == RegularBatchExport.JobStatus.CANCEL_REQUESTED
        if (before.status != after.status && when (before.status) {
            RegularBatchExport.JobStatus.ACTIVE -> false
            RegularBatchExport.JobStatus.CANCEL_REQUESTED -> after.status != RegularBatchExport.JobStatus.CANCELED
            RegularBatchExport.JobStatus.CANCELED -> after.status != RegularBatchExport.JobStatus.ACTIVE &&
                !canceledFreshCopy
        }) return false
        val staysActive = before.status == RegularBatchExport.JobStatus.ACTIVE &&
            after.status == RegularBatchExport.JobStatus.ACTIVE
        val staysCanceled = before.status == RegularBatchExport.JobStatus.CANCELED &&
            after.status == RegularBatchExport.JobStatus.CANCELED
        var changedRows = 0
        var planChanged = false
        var outputSkipped = false
        val preservesRows = before.items.indices.all { i ->
            val old = before.items[i]
            val next = after.items[i]
            old.copy(outputs = emptyList()) == next.copy(outputs = emptyList()) &&
                old.outputs.size == next.outputs.size && old.outputs.indices.all { j ->
                    val previous = old.outputs[j]
                    val replacement = next.outputs[j]
                    if (previous != replacement) changedRows++
                    if (previous.plan != replacement.plan) planChanged = true
                    if (previous.phase != RegularBatchExport.Phase.SKIPPED &&
                        replacement.phase == RegularBatchExport.Phase.SKIPPED) outputSkipped = true
                    val preservesCanceledRows = !canceledFreshCopy || previous == replacement ||
                        (previous.phase == RegularBatchExport.Phase.UNCERTAIN &&
                            replacement == previous.copy(
                                phase = RegularBatchExport.Phase.COPYING, attempts = replacement.attempts
                            ) && previous.currentAttempt?.destination?.scopeUri !=
                            replacement.currentAttempt?.destination?.scopeUri)
                    preservesCanceledRows && preservesOutput(previous, replacement, staysActive, staysCanceled)
                }
        }
        if (canceledFreshCopy) {
            return preservesRows && changedRows == 1 && before.snapshot.copy(
                revision = after.revision, status = after.status, items = after.items
            ) == after.snapshot
        }
        if (!preservesRows || (!planChanged && !outputSkipped)) return preservesRows
        return changedRows == 1 &&
            before.snapshot.copy(revision = after.revision, items = after.items) == after.snapshot
    }

    private fun preservesOutput(
        before: RegularBatchExport.Output, after: RegularBatchExport.Output, staysActive: Boolean, staysCanceled: Boolean
    ): Boolean {
        if (before.phase != RegularBatchExport.Phase.SKIPPED && after.phase == RegularBatchExport.Phase.SKIPPED) {
            val reservation = after.skippedDestinationSetup
            return if (reservation == null) {
                staysActive && before.canSkipFailedPreparation &&
                    after == before.copy(phase = RegularBatchExport.Phase.SKIPPED)
            } else {
                (staysActive || staysCanceled) && before.canSkipUnconfirmedDestination &&
                    after == before.copy(phase = RegularBatchExport.Phase.SKIPPED, skippedDestinationSetup = reservation)
            }
        }
        if (before.plan != after.plan) {
            if (!staysActive || !before.canRedirectStage) return false
            val original = before.plan
            val next = after.plan
            val expected = if (original.scopeUri != next.scopeUri) {
                original.copy(scopeUri = next.scopeUri)
            } else {
                if (next.basenameOverride == null || next.matchesFileName(original.fileName)) return false
                original.copy(basenameOverride = next.basenameOverride)
            }
            return after == before.copy(plan = expected)
        }
        if (before.phase == after.phase) return before == after
        if (before.phase == RegularBatchExport.Phase.STAGED && after.phase == RegularBatchExport.Phase.PLANNED) {
            // Regeneration may clear only the unpublished stage. A provider attempt
            // or any additional recipe or evidence change keeps this edge closed.
            return staysActive && before.stage != null && before.attempts.isEmpty() &&
                before.plan.basenameOverride == null &&
                after == before.copy(phase = RegularBatchExport.Phase.PLANNED, stage = null)
        }
        val reachable = when (before.phase) {
            RegularBatchExport.Phase.PLANNED -> after.phase in setOf(
                RegularBatchExport.Phase.STAGED, RegularBatchExport.Phase.FAILED, RegularBatchExport.Phase.CANCELED)
            RegularBatchExport.Phase.STAGED -> after.phase == RegularBatchExport.Phase.COPYING ||
                after.phase == RegularBatchExport.Phase.CANCELED
            RegularBatchExport.Phase.COPYING -> after.phase == RegularBatchExport.Phase.UNCERTAIN ||
                after.phase == RegularBatchExport.Phase.VERIFIED
            RegularBatchExport.Phase.UNCERTAIN -> after.phase == RegularBatchExport.Phase.COPYING ||
                after.phase == RegularBatchExport.Phase.VERIFIED
            RegularBatchExport.Phase.FAILED -> after.phase == RegularBatchExport.Phase.PLANNED
            RegularBatchExport.Phase.CANCELED -> after.phase ==
                if (before.stage == null) RegularBatchExport.Phase.PLANNED else RegularBatchExport.Phase.STAGED
            RegularBatchExport.Phase.VERIFIED, RegularBatchExport.Phase.SKIPPED -> false
        }
        if (!reachable || (before.stage != null && before.stage != after.stage)) return false
        val preceding = before.attempts
        if (after.attempts.size !in preceding.size..preceding.size + 1 ||
            preceding.indices.any { preceding[it] != after.attempts[it] }) return false
        if (after.attempts.size > preceding.size) {
            return after.phase == RegularBatchExport.Phase.COPYING &&
                (before.phase == RegularBatchExport.Phase.STAGED || before.phase == RegularBatchExport.Phase.UNCERTAIN)
        }
        return after.phase != RegularBatchExport.Phase.COPYING || before.phase == RegularBatchExport.Phase.COPYING
    }

    private fun publicationFailure(
        moved: Boolean, identity: RegularBatchExportCodec.Identity?
    ): Result.Failed = if (moved) Result.Failed(Failure.PUBLICATION_UNVERIFIED, identity)
        else Result.Failed(Failure.STORAGE)

    companion object {
        const val DIRECTORY_NAME = "regular-batch-jobs"
        const val PUBLISHED_FILE_NAME = "journal.bin"
        const val STAGE_FILE_NAME = "journal.stage"
        private const val LOCK_FILE_NAME = "journal.lock"
        private val processLock = Mutex()
    }
}
