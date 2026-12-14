package com.greenezone.gzphotoeditor.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.greenezone.gzphotoeditor.editor.ProLinkGrantLeases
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
    private val relinkGrants = ProLinkGrantLeases()
    private var pendingRelink: RelinkAttempt? = null

    private class RelinkAttempt(val original: GifRootRecoveryStore.Snapshot, initial: GifRootRecoveryStore.Draft) {
        var staged = initial
        val repaired = mutableSetOf<GifRootRecoveryStore.SourceKey>()
        val leases = mutableListOf<ProLinkGrantLeases.Lease>()
    }

    fun cancelPendingRelink() {
        val attempt = pendingRelink
        pendingRelink = null
        attempt?.leases?.forEach(ProLinkGrantLeases.Lease::close)
    }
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

    internal enum class PendingNativeRestore { ABSENT, RESTORED, HELD }

    /** A frozen export does not replace newer acknowledged native editing work. */
    suspend fun restorePendingNative(ownerId: String,
        onVerified: (GifRootRecoveryStore.Snapshot) -> Unit
    ): PendingNativeRestore = publication.withLock {
        val restored = withContext(Dispatchers.IO) {
            val current = currentCoroutineContext()
            val saved = GifRootRecoveryStore.read(context)
            val draft = saved.draft
            when {
                draft == null && saved.version == null -> PendingNativeRestore.ABSENT to null
                draft == null || draft.capture.session.identity?.ownerId != ownerId ->
                    PendingNativeRestore.HELD to null
                else -> {
                    GifRootRecoveryStore.verify(context, draft) { current.ensureActive() }
                    check(GifRootRecoveryStore.read(context).version == saved.version) {
                        "The saved GIF work changed."
                    }
                    PendingNativeRestore.RESTORED to saved
                }
            }
        }
        restored.second?.let(onVerified)
        restored.first
    }

    suspend fun recover(onVerified: (GifRootRecoveryStore.Snapshot) -> Unit) {
        publication.withLock {
            cancelPendingRelink()
            val saved = withContext(Dispatchers.IO) {
                val current = currentCoroutineContext()
                val snapshot = GifRootRecoveryStore.read(context)
                try {
                    snapshot.draft?.let { GifRootRecoveryStore.verify(context, it) { current.ensureActive() } }
                } catch (unavailable: GifRootRecoveryStore.SourceUnavailable) {
                    throw GifRootRecoveryStore.missingOriginal(snapshot, unavailable) ?: unavailable
                }
                check(GifRootRecoveryStore.read(context).version == snapshot.version) { "The saved GIF work changed." }
                snapshot
            }
            onVerified(saved)
        }
    }

    suspend fun relinkOriginal(missing: GifRootRecoveryStore.MissingOriginal, uri: Uri,
        onVerified: (GifRootRecoveryStore.Snapshot) -> Unit
    ) {
        publication.withLock {
            val previous = pendingRelink
            val attempt = previous ?: withContext(Dispatchers.IO) {
                val snapshot = GifRootRecoveryStore.read(context)
                RelinkAttempt(snapshot, checkNotNull(snapshot.draft))
            }
            // The running coroutine owns grants until it publishes or returns to another picker.
            pendingRelink = null
            try {
                val saved = withContext(Dispatchers.IO) {
                    val current = currentCoroutineContext()
                    if (previous != null) {
                        check(GifRootRecoveryStore.read(context).version == attempt.original.version) {
                            "The saved GIF work changed."
                        }
                    }
                    val staged = attempt.original.copy(draft = attempt.staged)
                    val rebound = GifRootRecoveryStore.replaceMissingOriginal(staged, missing, uri)
                    val resolver = context.contentResolver
                    val mode = Intent.FLAG_GRANT_READ_URI_PERMISSION
                    relinkGrants.hold(uri.toString(), alreadyHeld = {
                        resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
                    }, acquire = {
                        try { resolver.takePersistableUriPermission(uri, mode) }
                        catch (_: SecurityException) { /* Some providers only grant session access. */ }
                    }, release = { runCatching { resolver.releasePersistableUriPermission(uri, mode) } })
                        ?.let(attempt.leases::add)
                    val selected = GifRootRecoveryStore.SourceKey(missing.source.ownerId, uri.toString())
                    try {
                        GifRootRecoveryStore.verify(context, rebound, selected) { current.ensureActive() }
                    } catch (unavailable: GifRootRecoveryStore.SourceUnavailable) {
                        if (unavailable.source == selected || unavailable.source in attempt.repaired) throw unavailable
                        val next = GifRootRecoveryStore.missingOriginal(staged.copy(draft = rebound), unavailable)
                            ?: throw unavailable
                        attempt.staged = rebound
                        attempt.repaired += selected
                        throw next
                    }
                    GifRootRecoveryStore.publish(context, attempt.original, rebound) { current.ensureActive() }
                        .also { attempt.leases.forEach(ProLinkGrantLeases.Lease::adopted) }
                }
                onVerified(saved)
            } catch (next: GifRootRecoveryStore.MissingOriginal) {
                currentCoroutineContext().ensureActive()
                pendingRelink = attempt
                throw next
            } finally {
                if (pendingRelink !== attempt) attempt.leases.forEach(ProLinkGrantLeases.Lease::close)
            }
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
