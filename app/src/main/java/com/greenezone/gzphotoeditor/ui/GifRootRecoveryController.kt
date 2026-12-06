package com.greenezone.gzphotoeditor.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** All routes in the mounted GIF workspace share one writer and its last exact acknowledgement. */
internal class GifRootRecoveryController(private val context: Context) {
    private val publication = Mutex()
    private var checkpoint by mutableStateOf<GifRootRecoveryStore.Capture?>(null)
    private var attachment by mutableStateOf<GifRootRecoveryStore.Snapshot?>(null)
    private var acknowledged by mutableStateOf<GifRootRecoveryStore.Snapshot?>(null)

    var unableToKeep by mutableStateOf(false)
        private set

    fun offer(next: GifRootRecoveryStore.Capture?) {
        checkpoint = next
    }

    fun attach(exact: GifRootRecoveryStore.Snapshot) {
        checkpoint = null
        attachment = exact
        acknowledged = exact
    }

    suspend fun run() {
        var expected = try {
            publication.withLock {
                withContext(Dispatchers.IO) { GifRootRecoveryStore.read(context) }
                    .also { acknowledged = it }
            }
        } catch (canceled: CancellationException) {
            throw canceled
        } catch (_: Exception) {
            unableToKeep = true
            return
        }
        var attachedVersion: String? = null
        snapshotFlow { attachment to checkpoint }.collect {
            publication.withLock {
                // A capture can be superseded while the worker waits for a recovery decision.
                val attached = attachment
                if (attached != null && attached.version != attachedVersion) {
                    expected = attached
                    attachedVersion = attached.version
                }
                val capture = checkpoint ?: return@withLock
                try {
                    expected = withContext(Dispatchers.IO) {
                        val current = currentCoroutineContext()
                        val bound = GifRootRecoveryStore.bind(context, capture, expected.draft) { current.ensureActive() }
                        GifRootRecoveryStore.publish(context, expected, bound) { current.ensureActive() }
                    }
                    acknowledged = expected
                    unableToKeep = false
                } catch (canceled: CancellationException) { throw canceled }
                catch (_: Exception) { unableToKeep = true }
            }
        }
    }

    suspend fun recover(onVerified: (GifRootRecoveryStore.Snapshot) -> Unit) {
        publication.withLock {
            val saved = withContext(Dispatchers.IO) {
                val current = currentCoroutineContext()
                val snapshot = GifRootRecoveryStore.read(context)
                snapshot.draft?.let { GifRootRecoveryStore.verify(context, it) { current.ensureActive() } }
                check(GifRootRecoveryStore.read(context).version == snapshot.version) { "The saved GIF work changed." }
                snapshot
            }
            onVerified(saved)
        }
    }

    fun discard(ownerId: String, guard: () -> Boolean): Boolean {
        val retirement = try {
            GifRootRecoveryStore.retire(context, ownerId, acknowledged?.version)
        } catch (_: Exception) { return false }
        var committed = false
        try {
            committed = guard()
            if (committed) retirement?.let(::retired)
            return committed
        } finally {
            if (!committed && retirement != null) {
                if (runCatching { GifRootRecoveryStore.undoRetirement(context, retirement) }.isFailure)
                    unableToKeep = true
            }
        }
    }

    fun retired(record: GifRootRecoveryStore.Retirement) {
        attach(GifRootRecoveryStore.Snapshot(null, record.version))
    }

    suspend fun retireForDelete(ownerId: String, safe: suspend () -> Boolean): Boolean {
        val expected = acknowledged?.version
        var retired: GifRootRecoveryStore.Retirement? = null
        var accepted = false
        try {
            withContext(Dispatchers.IO) {
                retired = GifRootRecoveryStore.retire(context, ownerId, expected)
            }
            accepted = safe()
            if (accepted) retired?.let(::retired)
            return accepted
        } finally {
            val receipt = retired
            if (!accepted && receipt != null) {
                val rollback = withContext(NonCancellable + Dispatchers.IO) {
                    runCatching { GifRootRecoveryStore.undoRetirement(context, receipt) }
                }
                if (rollback.isFailure) unableToKeep = true
            }
        }
    }
}
