package com.greenezone.gzphotoeditor

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import androidx.compose.runtime.Recomposer
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Job

// Test-only source prerequisite, no mounted test or platform registration.
// One instance per generated scene. The caller supplies the existing work gate
// (including the original clock and fault latch) and synchronized first-error
// recorder. Use only as the private context's resolver. No worker or dispatcher
// is created here. Only the synchronous ProMaskSource.snapshot read path.
// Android 10/15 r1: ContentResolver 1103-05/1423-25, 1387/1721,
// AssetFileDescriptor 162/170, ParcelFileDescriptor 873-909/970-1006.
internal class MaskSourceReaders(
    generated: ByteArray,
    private val cache: File,
    private val pin: FileDescriptor,
    private val gate: (String) -> Unit,
    private val record: (Throwable, String) -> Unit
) {
    private val bytes = generated.copyOf().also { require(it.size in 1..4096) }
    val uri: Uri = Uri.parse("content://mask-" + UUID.randomUUID() + ".invalid/swatch.png")
    private val lock = Any()
    private val original = Os.fstat(pin)
    private val tickets = ArrayList<Ticket>()
    private var calls = 0
    private var sealed = false
    @Volatile private var failed = false

    private class Ticket(val reader: FileDescriptor, val writer: FileDescriptor) {
        val claimed = AtomicBoolean()
        var used = 0
        var eof = false
        var closed = false
    }

    private fun note(t: Throwable, label: String) {
        failed = true
        record(t, label)
    }

    private inline fun <T> observing(label: String, block: () -> T): T {
        var entered = false
        try {
            synchronized(lock) {
                check(!sealed && !failed) { "Reader admission closed" }
                calls++
                entered = true
            }
            gate("$label entry")
            val result = block()
            gate("$label return")
            return result
        } catch (t: Throwable) {
            note(t, label)
            throw t
        } finally {
            if (entered) synchronized(lock) { calls-- }
        }
    }

    private fun discardHandle(handle: ParcelFileDescriptor) {
        try {
            if (handle.fileDescriptor.valid()) handle.close()
            check(!handle.fileDescriptor.valid())
        } catch (t: Throwable) {
            note(t, "untransferred handle")
        }
    }

    // One AutoCloseInputStream owns this exact PFD. A positive byte count
    // is not EOF. Read errors are latched even if the renderer catches them.
    private inner class Observed(
        handle: ParcelFileDescriptor,
        private val ticket: Ticket
    ) : ParcelFileDescriptor.AutoCloseInputStream(handle) {
        private val closing = AtomicBoolean()

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 255
        }

        override fun read(b: ByteArray): Int = read(b, 0, b.size)

        private fun pull(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len)

        @Synchronized override fun read(b: ByteArray, off: Int, len: Int): Int =
            observing("generated read") {
                check(!closing.get() && !ticket.eof && ticket.reader.valid())
                val n = pull(b, off, len)
                if (n == -1) {
                    check(ticket.used == bytes.size) { "Premature EOF" }
                    ticket.eof = true
                } else {
                    check(n > 0 && n <= bytes.size - ticket.used)
                    for (i in 0 until n) check(b[off+i] == bytes[ticket.used+i])
                    ticket.used += n
                }
                n
            }

        @Synchronized override fun close() {
            if (!closing.compareAndSet(false, true)) return
            // Mandatory release even on cancellation, expiry, failed read or seal.
            try {
                super.close()
            } catch (t: Throwable) {
                note(t, "generated stream close")
                throw t
            }
            observing("generated read completion") {
                check(!ticket.reader.valid() && ticket.eof && ticket.used == bytes.size)
                ticket.closed = true
            }
        }
    }

    private fun asset(handle: ParcelFileDescriptor, t: Ticket): AssetFileDescriptor =
        object : AssetFileDescriptor(handle, 0L, AssetFileDescriptor.UNKNOWN_LENGTH) {
            override fun createInputStream(): FileInputStream {
                if (!t.claimed.compareAndSet(false, true)) {
                    val repeated = IllegalStateException("Repeated stream claim")
                    note(repeated, "stream claim")
                    throw repeated
                }
                try {
                    return observing("stream claim") {
                        check(t.reader.valid() && !t.writer.valid())
                        Observed(handle, t)
                    }
                } catch (problem: Throwable) {
                    discardHandle(handle)
                    throw problem
                }
            }
        }

    private inner class Endpoint : ContentProvider() {
        override fun onCreate() = true
        private fun reject(): Nothing = observing("unexpected source request") { error("Unexpected request") }
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                           selectionArgs: Array<out String>?, sortOrder: String?): Cursor = reject()
        override fun insert(uri: Uri, values: ContentValues?): Uri = reject()
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = reject()
        override fun update(uri: Uri, values: ContentValues?, selection: String?,
                            selectionArgs: Array<out String>?): Int = reject()
        override fun getType(uri: Uri): String = reject()
        override fun openAssetFile(uri: Uri, mode: String) = openAssetFile(uri, mode, null)
        override fun openAssetFile(uri: Uri, mode: String, signal: CancellationSignal?): AssetFileDescriptor {
            var allocated: Array<ParcelFileDescriptor>? = null
            try {
                return observing("generated open") {
                    check(uri == this@MaskSourceReaders.uri && mode == "r")
                    signal?.throwIfCanceled()
                    val pipe = ParcelFileDescriptor.createPipe()
                    allocated = pipe
                    val t = Ticket(pipe[0].fileDescriptor, pipe[1].fileDescriptor)
                    synchronized(lock) {
                        check(!sealed && !failed)
                        tickets.add(t)
                    }
                    // Retain the Auto precedent: a single bounded write into a
                    // fresh empty pipe, closed before any reader receives it.
                    ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { it.write(bytes) }
                    check(!t.writer.valid() && t.reader.valid())
                    signal?.throwIfCanceled()
                    asset(pipe[0], t)
                }
            } catch (problem: Throwable) {
                allocated?.let { discardHandle(it[1]); discardHandle(it[0]) }
                throw problem
            }
        }
    }

    val resolver: ContentResolver = ContentResolver.wrap(Endpoint())

    private fun verifyCache() {
        for (st in listOf(Os.lstat(cache.path), Os.fstat(pin))) {
            check(OsConstants.S_ISDIR(st.st_mode))
            check(st.st_dev == original.st_dev && st.st_ino == original.st_ino)
        }
        check(checkNotNull(cache.list()).isEmpty()) { "Source stage remains" }
    }

    init { verifyCache() }

    // Exactly once on the driver after disposal and the existing timed join
    // attempt, even on failure. Never wait with lock held. A failed seal stays
    // sealed. This rejects unfinished calls and any subsequent new admission.
    fun seal() {
        try {
            synchronized(lock) {
                check(!sealed)
                sealed = true
                check(calls == 0)
            }
        } catch (t: Throwable) {
            note(t, "reader seal")
            throw t
        }
    }

    // No unlink or authorization here. Caller must still prove scene and rule
    // return, exact pin and empty inventory at removal and post-unlink absence.
    // Recheck before retirement. Joined is only J1152 after strict timed await
    // and gate, never merely cancellation, a count, or one returned renderer.
    fun verify(joined: Boolean, family: Job, runner: Job, engine: Recomposer) {
        try {
            gate("reader custody")
            check(joined && family.isCompleted && runner.isCompleted &&
                engine.currentState.value == Recomposer.State.ShutDown)
            synchronized(lock) {
                check(sealed && !failed && calls == 0 && tickets.isNotEmpty())
                for (t in tickets) {
                    check(t.claimed.get() && t.eof && t.used == bytes.size && t.closed)
                    check(!t.reader.valid() && !t.writer.valid())
                }
            }
            verifyCache()
            check(!failed)
            gate("reader custody returned")
        } catch (t: Throwable) {
            note(t, "reader custody")
            throw t
        }
    }
}
