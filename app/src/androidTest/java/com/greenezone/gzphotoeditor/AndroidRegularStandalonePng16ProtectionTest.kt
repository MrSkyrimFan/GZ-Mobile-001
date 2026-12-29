package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.activity.result.ActivityResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.ui.CompletedPhotoExport
import com.greenezone.gzphotoeditor.ui.PhotoExportController
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileDescriptor
import java.io.FileNotFoundException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularStandalonePng16ProtectionTest {
    @Test fun distinctReadButOriginalWriterRefusesThenColdRetryUsesOnlyTheNewSibling() =
        exercise(Fault.DIVERGENT) {
            val failed = refuse(destination, "cannot overwrite the original")
            with(docs) {
                assertTrace(source to "r", destination to "r", destination to "rw",
                    keys = listOf(aKey, bKey, aKey))
            }
            retryOnSibling(failed)
            with(docs) {
                assertTrace(source to "r", fresh to "r", fresh to "rw", source to "r",
                    keys = listOf(aKey, cKey, cKey, aKey))
            }
        }

    @Test fun sameUriNeverOpensAFile() = exercise {
        refuse(source, "cannot overwrite the original")
        docs.assertTrace(keys = emptyList())
    }

    @Test fun readableAliasStopsBeforeWriterOpen() = exercise {
        refuse(alias, "cannot overwrite the original")
        docs.assertTrace(source to "r", alias to "r", keys = listOf(docs.aKey, docs.aKey))
    }

    @Test fun sameInodeSameLengthDifferentPixelsAfterStagingFailDigest() = exercise(Fault.MUTATE) {
        refuse(destination, "no longer matches")
        with(docs) {
            assertTrace(source to "r", destination to "r", destination to "rw", source to "r",
                keys = listOf(aKey, bKey, bKey, aKey))
        }
    }

    @Test fun identicalBytesOnReboundOriginalFailFileKey() = exercise(Fault.REBIND) {
        refuse(destination, "no longer matches")
        with(docs) {
            assertTrace(source to "r", destination to "r", destination to "rw", source to "r",
                keys = listOf(aKey, bKey, bKey, twinKey))
        }
    }

    @Test fun mismatchedIndependentWriterDoesNotOverwriteEitherSibling() = exercise(Fault.DIFFERENT_SIBLING) {
        refuse(destination, "different destination")
        with(docs) {
            assertTrace(source to "r", destination to "r", destination to "rw", keys = listOf(aKey, bKey, cKey))
        }
    }

    @Test fun deniedRwIsNotAnAliasProofAndNeverFallsBackToTruncation() = exercise(Fault.DENY_RW) {
        refuse(destination, "different destination")
        docs.assertTrace(source to "r", destination to "r", destination to "rw",
            keys = listOf(docs.aKey, docs.bKey))
    }

    @Test fun readOnlyDescriptorReturnedForRwStopsBeforeCopying() = exercise(Fault.READ_ONLY) {
        refuse(destination, "different destination")
        docs.assertTrace(source to "r", destination to "r", destination to "rw",
            keys = listOf(docs.aKey, docs.bKey, docs.bKey))
    }

    @Test fun independentAppendSiblingPreservesOrReplacesAllBytesAccordingToApi() = exercise(Fault.APPEND) {
        docs.prepareAppendSibling()
        if (Build.VERSION.SDK_INT == 29) {
            replaceAppendSibling()
            with(docs) {
                assertTrace(source to "r", fresh to "r", fresh to "rw", source to "r",
                    keys = listOf(aKey, cKey, cKey, aKey))
            }
        } else {
            check(Build.VERSION.SDK_INT >= 30)
            refuse(fresh, "different destination")
            with(docs) {
                assertTrace(source to "r", fresh to "r", fresh to "rw", keys = listOf(aKey, cKey, cKey))
            }
        }
        docs.assertAppendHandedOver()
    }

    @Test fun writeOnlyDescriptorReturnedForRwStopsBeforeCopying() = exercise(Fault.WRITE_ONLY) {
        refuse(destination, "different destination")
        docs.assertTrace(source to "r", destination to "r", destination to "rw",
            keys = listOf(docs.aKey, docs.bKey, docs.bKey))
    }

    @Test fun streamOnlyOriginalGivesSourceGuidanceAndDoesNotOpenDestination() = exercise(Fault.SOURCE_PIPE) {
        refuse(destination, "readable regular file")
        docs.assertTrace(source to "r", keys = listOf(null))
    }

    @Test fun nonRegularWriterGivesDestinationGuidanceAndCloses() = exercise(Fault.WRITER_PIPE) {
        refuse(destination, "different destination")
        docs.assertTrace(source to "r", destination to "r", destination to "rw",
            keys = listOf(docs.aKey, docs.bKey, null))
    }

    @Test fun noSeparateReadProbeStillRequiresVerifiedRwAndRecheck() = exercise(Fault.DENY_PROBE) {
        withoutProbe()
        with(docs) {
            assertTrace(source to "r", destination to "r", destination to "rw", source to "r",
                keys = listOf(aKey, bKey, aKey))
        }
    }

    @Test fun cancellationAfterProofPreservesPreparingAndAllowsColdRetry() = exercise(Fault.CANCEL) {
        val retained = interrupt()
        with(docs) {
            assertTrace(source to "r", destination to "r", destination to "rw", source to "r",
                keys = listOf(aKey, bKey, bKey, aKey))
        }
        retryOnSibling(retained)
        with(docs) {
            assertTrace(source to "r", fresh to "r", fresh to "rw", source to "r",
                keys = listOf(aKey, cKey, cKey, aKey))
        }
    }

    @Test fun supersededPreparingClaimCannotTruncateOrRetireTheNewAttempt() = exercise(Fault.SUPERSEDE) {
        interrupt()
        with(docs) {
            assertTrace(source to "r", destination to "r", destination to "rw", source to "r",
                keys = listOf(aKey, bKey, bKey, aKey))
        }
    }

    private enum class Fault {
        NONE, DIVERGENT, DIFFERENT_SIBLING, MUTATE, REBIND, DENY_RW, READ_ONLY, WRITE_ONLY, APPEND,
        SOURCE_PIPE, WRITER_PIPE, DENY_PROBE, CANCEL, SUPERSEDE
    }

    private data class Open(
        val uri: Uri, val mode: String, val key: Pair<Long, Long>?, val fd: FileDescriptor
    )

    // Only disposable files under this test's private root. No registration, grants or system provider.
    private class Documents(root: File, val fault: Fault) : ContentProvider() {
        val a = File(root, "a.png").apply { writeBytes(original) }
        val b = File(root, "b.png").apply { writeBytes(previous) }
        val c = File(root, "c.png").apply {
            writeBytes(if (fault == Fault.APPEND) sibling.copyOf(sibling.size - 1) else sibling)
        }
        val twin = File(root, "twin.png").apply { writeBytes(original) }
        val aKey = key(a)
        val bKey = key(b)
        val cKey = key(c)
        val twinKey = key(twin)
        val attempts = CopyOnWriteArrayList<Pair<Uri, String>>()
        val opens = CopyOnWriteArrayList<Open>()
        val resolver: ContentResolver = ContentResolver.wrap(this)
        @Volatile var armed = false
        @Volatile var current = a

        init {
            assertEquals(4, setOf(aKey, bKey, cKey, twinKey).size)
        }

        private var prepared: ParcelFileDescriptor? = null
        private var appendFd: FileDescriptor? = null
        @Volatile private var issuedAppend = false
        @Volatile private var readOnlyFd: FileDescriptor? = null
        @Volatile var readOnlyEvidence: String = "not handed over"
            private set

        // A private fixture setup step, before the picker result. Start one byte short.
        // Prove append on the exact handle to be handed over, even on API 29 without F_GETFL.
        fun prepareAppendSibling() {
            check(fault == Fault.APPEND && prepared == null && opens.isEmpty() && attempts.isEmpty())
            val prefix = sibling.copyOf(sibling.size - 1)
            assertArrayEquals(prefix, c.readBytes())
            val handle = ParcelFileDescriptor.open(c,
                ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_APPEND)
            prepared = handle
            val fd = handle.fileDescriptor
            appendFd = fd
            val stat = Os.fstat(fd)
            assertEquals(cKey, stat.st_dev to stat.st_ino)
            assertEquals(prefix.size.toLong(), stat.st_size)
            assertEquals(0L, Os.lseek(fd, 0L, OsConstants.SEEK_SET))
            assertEquals(1, Os.write(fd, sibling, prefix.size, 1))
            assertEquals(sibling.size.toLong(), Os.lseek(fd, 0L, OsConstants.SEEK_CUR))
            assertArrayEquals(sibling, c.readBytes())
            assertEquals(0L, Os.lseek(fd, 0L, OsConstants.SEEK_SET))
            val one = ByteArray(1)
            assertEquals(1, Os.pread(fd, one, 0, 1, 0L))
            assertEquals(sibling[0], one[0])
            if (Build.VERSION.SDK_INT >= 30) {
                val flags = Os.fcntlInt(fd, OsConstants.F_GETFL, 0)
                assertEquals(OsConstants.O_RDWR, flags and OsConstants.O_ACCMODE)
                assertTrue((flags and OsConstants.O_APPEND) != 0)
            }
        }

        fun assertAppendHandedOver() {
            val fd = requireNotNull(appendFd)
            assertTrue(issuedAppend)
            assertTrue(opens.single { it.mode == "rw" }.fd === fd)
            assertFalse(fd.valid())
        }

        fun assertReadOnlyHandedOver() {
            val fd = requireNotNull(readOnlyFd) { "No actual MODE_READ_ONLY writer observed" }
            assertTrue(opens.single { it.mode == "rw" }.fd === fd)
            assertFalse(fd.valid())
        }

        fun finishAfterJoin() {
            // A provider result handed to the controller must have been closed by it.
            if (!issuedAppend) prepared?.close()
            check(appendFd?.valid() != true && readOnlyFd?.valid() != true && opens.none { it.fd.valid() })
        }

        override fun onCreate() = true

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            attempts.add(uri to mode)
            val writing = when (mode) {
                "r" -> false
                "rw" -> true
                else -> throw FileNotFoundException("Unexpected mode $mode")
            }
            val target = when (uri) {
                source -> if (!writing) current else throw FileNotFoundException("Read only")
                alias -> a
                destination -> {
                    if (!writing && fault == Fault.DENY_PROBE) throw SecurityException("No probe")
                    if (writing) when (fault) {
                        Fault.DIVERGENT -> a
                        Fault.DIFFERENT_SIBLING -> c
                        Fault.DENY_RW -> throw FileNotFoundException("No rw")
                        Fault.MUTATE -> b.also { a.writeBytes(changed) }
                        Fault.REBIND -> b.also { current = twin }
                        else -> b
                    } else b
                }
                fresh -> c
                else -> throw FileNotFoundException("Unexpected URI $uri")
            }
            val descriptor = when {
                uri == source && armed && fault == Fault.SOURCE_PIPE -> {
                    val pipe = ParcelFileDescriptor.createPipe()
                    ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { it.write(original) }
                    pipe[0]
                }
                uri == destination && writing && fault == Fault.WRITER_PIPE -> {
                    val pipe = ParcelFileDescriptor.createPipe()
                    pipe[0].close()
                    pipe[1]
                }
                uri == fresh && writing && fault == Fault.APPEND -> {
                    check(!issuedAppend)
                    requireNotNull(prepared)
                }
                !writing || (uri == destination && fault == Fault.READ_ONLY) ->
                    ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_READ_ONLY)
                uri == destination && fault == Fault.WRITE_ONLY ->
                    ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_WRITE_ONLY)
                else -> ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_READ_WRITE)
            }
            try {
                val fd = descriptor.fileDescriptor
                val stat = Os.fstat(fd)
                val actual = if (OsConstants.S_ISREG(stat.st_mode)) stat.st_dev to stat.st_ino else null
                if (writing && uri == destination && fault == Fault.READ_ONLY) {
                    check(actual == bKey && stat.st_size == previous.size.toLong())
                    val one = ByteArray(1)
                    check(Os.pread(fd, one, 0, 1, 0L) == 1 && one[0] == previous[0])
                    readOnlyEvidence = if (Build.VERSION.SDK_INT >= 30) {
                        val flags = Os.fcntlInt(fd, OsConstants.F_GETFL, 0)
                        check((flags and OsConstants.O_ACCMODE) == OsConstants.O_RDONLY)
                        "F_GETFL read-only"
                    } else {
                        // Diagnostic only. Let the real controller decide on this same descriptor.
                        try {
                            val result = Os.pwrite(fd, ByteArray(1), 0, 0, 0L)
                            "MODE_READ_ONLY zero-count returned $result"
                        } catch (failure: ErrnoException) {
                            "MODE_READ_ONLY zero-count errno=${failure.errno}"
                        }
                    }
                    readOnlyFd = fd
                }
                opens.add(Open(uri, mode, actual, fd))
                if (descriptor === prepared) issuedAppend = true
                return descriptor
            } catch (failure: Throwable) {
                try { descriptor.close() } catch (close: Throwable) { failure.addSuppressed(close) }
                throw failure
            }
        }

        fun assertTrace(vararg expected: Pair<Uri, String>, keys: List<Pair<Long, Long>?>) {
            assertEquals(expected.toList(), attempts.toList())
            assertEquals(keys, opens.map { it.key })
            assertTrue("Descriptor left open: $opens", opens.none { it.fd.valid() })
        }

        fun resetTrace() {
            assertTrue(opens.none { it.fd.valid() })
            attempts.clear()
            opens.clear()
        }

        fun checkFiles(delivered: File? = null) {
            assertEquals(aKey, key(a))
            assertEquals(bKey, key(b))
            assertEquals(cKey, key(c))
            assertEquals(twinKey, key(twin))
            assertArrayEquals(if (fault == Fault.MUTATE) changed else original, a.readBytes())
            assertArrayEquals(original, twin.readBytes())
            assertEquals(if (fault == Fault.REBIND) twin else a, current)
            if (delivered != b) assertArrayEquals(previous, b.readBytes())
            if (delivered != c) assertArrayEquals(sibling, c.readBytes())
        }

        override fun getType(uri: Uri): String = "image/png"
        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?
        ): Cursor? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
        override fun update(uri: Uri, values: ContentValues?, selection: String?,
            selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
            throw UnsupportedOperationException()
    }

    private class Fixture(
        base: Context, private val root: File, fault: Fault, private val workEnd: Long
    ) {
        private val rootKey = key(root)
        val docs = Documents(root, fault)
        private val cache = File(root, "stage").apply { check(mkdir()) }
        private val prior = File(cache, "gz-image-prior.tmp").apply { writeBytes(previous) }
        private val isolated = object : ContextWrapper(base) {
            override fun getContentResolver(): ContentResolver = docs.resolver
            override fun getCacheDir(): File = cache
        }
        private val journal = PendingExportJournal(root)
        private val other = journal.begin(ExportWorkspace.PRO, "image/png", "other.png", "other")
        private val records = File(root, "pending-exports")
        private val photo = File(records, "PHOTO.json")
        private val pro = File(records, "PRO.json")
        private val recordKey = key(records)
        private val cacheKey = key(cache)
        private val priorKey = key(prior)
        private val proKey = key(pro)
        private val originalPro = pro.readBytes()
        private val ownerId = UUID.randomUUID().toString()
        private val proof = requireNotNull(docs.resolver.openInputStream(source)).use {
            (RegularPrecisionSource.openForPicker(it) as RegularPrecisionSource.OpenResult.Opened).source.identity
        }
        private val recipe = PhotoExportRequest(
            source, ExportSettings(format = ImageExportFormat.PNG, background = ExportBackground.TRANSPARENT),
            edits, proof
        )
        private val events = CopyOnWriteArrayList<String>()
        private val reports = CopyOnWriteArrayList<String>()
        private val completions = CopyOnWriteArrayList<CompletedPhotoExport>()
        private val failures = CopyOnWriteArrayList<Throwable>()
        private val failureHandler = CoroutineExceptionHandler { _, cause -> failures.add(cause) }
        private var job = SupervisorJob()
        private var terminalObserved = false
        private var expectedPhoto: PendingExport? = null
        private var delivered: File? = null
        private var joined = false
        private fun controller(restore: Boolean) = PhotoExportController(
            isolated, CoroutineScope(job + Dispatchers.Main.immediate + failureHandler), PendingExportJournal(root),
            restore, onExportStage = ::stage, onRegularPngFirstWrite = null,
            onCompletion = { completions.add(it) }, report = { reports.add(it) }
        )
        private var live = controller(false)
        private val first: PendingExport
        private var verified: PendingExport? = null
        private var closed: PendingExport? = null
        private var replacement: PendingExport? = null
        private var staged: ByteArray? = null
        private var untouchedAtAdmission = false
        private var writerClosedAtReturn = false

        init {
            docs.assertTrace(source to "r", keys = listOf(docs.aKey))
            docs.resetTrace()
            docs.armed = true
            assertNull(proof.assignedSourceProfile)
            assertEquals(original.size.toLong(), proof.byteLength)
            assertEquals(original.size, changed.size)
            assertFalse(original.contentEquals(changed))
            live.requestPrecision(source, proof, edits, nativeOwnerId = ownerId)
            first = current()
            assertEquals(PendingExportPhase.PICKING, first.phase)
            assertEquals(ownerId, first.nativeOwnerId)
            assertEquals(recipe, PhotoExportRequest.decode(first))
            assertEquals(first.id, live.launchId)
            live.consumeLaunch(first.id)
        }

        private fun current() = requireNotNull(journal.read(ExportWorkspace.PHOTO))

        private fun stage(event: String) {
            events.add(event)
            when (event) {
                "Stage complete; opening destination" -> {
                    val file = requireNotNull(cache.listFiles()).single { it != prior }
                    staged = file.readBytes()
                }
                "Standalone PNG original and writer verified" -> {
                    val record = current()
                    verified = record
                    val writer = docs.opens.single { it.mode == "rw" }
                    untouchedAtAdmission = writer.fd.valid() && previous.contentEquals(docs.b.readBytes()) &&
                        sibling.contentEquals(docs.c.readBytes())
                    if (record.id == first.id) when (docs.fault) {
                        Fault.CANCEL -> job.cancel()
                        Fault.SUPERSEDE -> replacement = journal.retryPhotoRecovery(record)
                        else -> Unit
                    }
                }
                "Destination write closed" -> {
                    closed = current()
                    writerClosedAtReturn = docs.opens.none { it.fd.valid() }
                }
            }
        }

        private suspend fun deliver(picking: PendingExport, uri: Uri) {
            val deliveryEnd = minOf(workEnd, SystemClock.elapsedRealtime() + 15_000L)
            val result = picked(uri)
            ensureTime(deliveryEnd, "picker result")
            live.onResult(picking, result)
            failures.firstOrNull()?.let { throw it }
            val done = withTimeoutOrNull(remaining(deliveryEnd, "delivery")) {
                job.children.toList().joinAll()
                true
            }
            failures.firstOrNull()?.let { throw it }
            assertTrue("Export did not finish: $events / $reports / ${docs.attempts}", done == true)
            ensureTime(deliveryEnd, "delivery return")
            check(job.children.none()) { "Delivery owner still has live work" }
            assertFalse(live.inProgress.value)
            assertClean()
            ensureTime(deliveryEnd, "delivery verified")
        }

        fun assertClean() {
            assertEquals(listOf(prior), requireNotNull(cache.listFiles()).toList())
            assertArrayEquals(previous, prior.readBytes())
            assertEquals(other, journal.read(ExportWorkspace.PRO))
            assertTrue("Open descriptor: ${docs.opens}", docs.opens.none { it.fd.valid() })
        }

        private fun noSuccess() {
            assertFalse(events.contains("Completion acknowledged"))
            assertFalse(events.contains("Destination write closed"))
            assertFalse(reports.any { it.startsWith("Saved ") })
            assertTrue(completions.isEmpty())
            assertNull(live.completedMessage(ownerId, source, edits))
            assertNull(closed)
            docs.checkFiles()
        }

        suspend fun refuse(uri: Uri, reason: String): PendingExport {
            deliver(first, uri)
            if (docs.fault == Fault.READ_ONLY || docs.fault == Fault.APPEND) {
                if (docs.fault == Fault.READ_ONLY) docs.assertReadOnlyHandedOver()
                else docs.assertAppendHandedOver()
                val phase = journal.read(ExportWorkspace.PHOTO)?.phase
                val mode = if (docs.fault == Fault.READ_ONLY) docs.readOnlyEvidence else "observed append"
                val detail = "API ${Build.VERSION.SDK_INT} ${docs.fault} $mode " +
                    "proof=${verified?.phase} journal=$phase closed=${closed?.phase} events=$events"
                assertNull("First unmet: unsuitable descriptor reached final writer proof. $detail", verified)
                assertEquals("First unmet: refusal did not stay before COPYING. $detail",
                    PendingExportPhase.RETRY, phase)
            }
            noSuccess()
            val failed = current()
            assertEquals(first.copy(phase = PendingExportPhase.RETRY, destination = uri.toString()), failed)
            assertEquals(failed, live.pending)
            assertTrue(live.recoveryVisible)
            assertEquals(recipe, PhotoExportRequest.decode(failed))
            assertTrue(reports.toString(), reports.last().contains(reason))
            assertEquals(reports.last(), live.recoveryFailure(failed))
            assertNull(verified)
            if (uri != source && docs.fault != Fault.SOURCE_PIPE) {
                assertKnownOutput(requireNotNull(staged))
            } else {
                assertNull(staged)
            }
            expectedPhoto = failed
            terminalObserved = true
            return failed
        }

        private fun admission(picking: PendingExport, uri: Uri) {
            assertEquals(picking.copy(phase = PendingExportPhase.PREPARING, destination = uri.toString()), verified)
            assertTrue(untouchedAtAdmission)
            assertKnownOutput(requireNotNull(staged))
        }

        suspend fun interrupt(): PendingExport {
            deliver(first, destination)
            admission(first, destination)
            noSuccess()
            assertTrue(reports.none { it.startsWith("Export failed:") })
            val retained = current()
            if (docs.fault == Fault.CANCEL) {
                assertTrue(job.isCancelled)
                assertEquals(verified, retained)
            } else {
                assertNotEquals(first.id, retained.id)
                assertEquals(replacement, retained)
                assertEquals(first.copy(id = retained.id), retained)
            }
            expectedPhoto = retained
            terminalObserved = true
            return retained
        }

        suspend fun retryOnSibling(retained: PendingExport) {
            joinOwner(minOf(workEnd, SystemClock.elapsedRealtime() + 5_000L), "first controller")
            docs.resetTrace()
            events.clear()
            reports.clear()
            verified = null
            staged = null
            untouchedAtAdmission = false
            job = SupervisorJob()
            joined = false
            terminalObserved = false
            live = controller(true)
            assertEquals(retained.id, live.initialRecoveryId)
            assertEquals(ownerId, live.recoveredOwnerId)
            assertEquals(recipe, live.recoveredRequest)
            assertEquals(retained, live.pending)
            assertTrue(live.recoveryVisible)
            assertTrue(live.takeRecoveryAction(requireNotNull(live.recoveryId), retained))
            live.retry(retained)
            val next = current()
            assertNotEquals(first.id, next.id)
            assertEquals(first.copy(id = next.id), next)
            assertEquals(next.id, live.launchId)
            assertFalse(live.recoveryVisible)
            live.consumeLaunch(next.id)
            // Old callbacks and actions must not claim or retire the restored request.
            live.onResult(first, picked(destination))
            live.onLaunchFailed(first, FileNotFoundException("stale"))
            live.discard(retained)
            live.retry(retained)
            assertEquals(next, current())
            assertEquals(next, live.pending)
            assertTrue(events.isEmpty() && reports.isEmpty() && docs.attempts.isEmpty())
            succeed(next, fresh, docs.c)
        }

        suspend fun withoutProbe() = succeed(first, destination, docs.b)

        suspend fun replaceAppendSibling() {
            check(docs.fault == Fault.APPEND && Build.VERSION.SDK_INT == 29)
            succeed(first, fresh, docs.c)
        }

        private suspend fun succeed(picking: PendingExport, uri: Uri, file: File) {
            deliver(picking, uri)
            admission(picking, uri)
            assertEquals(requireNotNull(verified).copy(phase = PendingExportPhase.COPYING), closed)
            assertTrue(writerClosedAtReturn)
            assertEquals(1, events.count { it == "Completion acknowledged" })
            val expected = "Saved 3 × 1 · 16-bit PNG • Original unchanged"
            val receipt = completions.single()
            val newer = edits.copy(grade = Grade(exposure = .5f))
            assertTrue(reports.none { it.startsWith("Saved ") || it.startsWith("Export failed:") })
            assertEquals(expected, receipt.currentMessage(ownerId, source, edits))
            assertNull(receipt.currentMessage(ownerId, source, newer))
            assertEquals(expected, live.completedMessage(ownerId, source, edits))
            assertNull(live.completedMessage(ownerId, source, newer))
            assertNull(live.completedMessage(UUID.randomUUID().toString(), source, edits))
            assertNull(live.completedMessage(ownerId, alias, edits))
            assertNull(live.pending)
            assertFalse(live.recoveryVisible)
            assertNull(journal.read(ExportWorkspace.PHOTO))
            live.onResult(picking, picked(alias))
            assertEquals(1, completions.size)
            assertNull(journal.read(ExportWorkspace.PHOTO))
            docs.checkFiles(file)
            val output = file.readBytes()
            assertArrayEquals(requireNotNull(staged), output)
            assertKnownOutput(output)
            expectedPhoto = null
            delivered = file
            terminalObserved = true
        }

        private suspend fun joinOwner(deadline: Long, label: String) {
            val owner = job
            owner.cancel()
            val drained = withTimeoutOrNull(remaining(deadline, label)) {
                owner.join()
                true
            }
            failures.firstOrNull()?.let { throw it }
            ensureTime(deadline, label)
            check(drained == true && owner.isCompleted && owner.children.none() && !live.inProgress.value) {
                "Owner retirement incomplete for $label"
            }
            check(docs.opens.none { it.fd.valid() }) { "Unclosed provider descriptor for $label" }
            ensureTime(deadline, "$label joined")
            joined = true
        }

        suspend fun finish(deadline: Long) {
            joinOwner(deadline, "final controller")
            docs.finishAfterJoin()
            ensureTime(deadline, "descriptor retirement")
        }

        fun retire(deadline: Long) {
            fun ready(label: String) {
                ensureTime(deadline, label)
                check(joined && terminalObserved && failures.isEmpty() && job.isCompleted &&
                    job.children.none() && docs.opens.none { it.fd.valid() })
                ensureTime(deadline, label)
            }
            fun directory(dir: File, expected: Pair<Long, Long>, children: List<File>) {
                val stat = Os.lstat(dir.path)
                check(OsConstants.S_ISDIR(stat.st_mode) && (stat.st_dev to stat.st_ino) == expected)
                check(requireNotNull(dir.listFiles()).toSet() == children.toSet())
            }
            fun regular(file: File, expected: Pair<Long, Long>) {
                val stat = Os.lstat(file.path)
                check(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink.toLong() == 1L &&
                    (stat.st_dev to stat.st_ino) == expected)
            }

            ready("retirement admission")
            val images = listOf(docs.a to docs.aKey, docs.b to docs.bKey,
                docs.c to docs.cKey, docs.twin to docs.twinKey)
            val pending = expectedPhoto
            val journals = if (pending == null) listOf(pro) else listOf(photo, pro)
            directory(root, rootKey, images.map { it.first } + listOf(cache, records))
            directory(cache, cacheKey, listOf(prior))
            directory(records, recordKey, journals)
            val pins = listOfNotNull(if (pending != null) photo to key(photo) else null,
                pro to proKey, prior to priorKey) + images
            for ((file, pin) in pins) regular(file, pin)
            assertClean()
            assertArrayEquals(originalPro, pro.readBytes())
            assertEquals(pending, journal.readPhotoRecovery())
            docs.checkFiles(delivered)
            delivered?.let { assertArrayEquals(requireNotNull(staged), it.readBytes()) }
            directory(records, recordKey, journals)

            // Remove only the verified inventory after successful, complete retirement.
            // Remove each request before its inputs. An error stops the remaining removals.
            for ((file, pin) in pins) {
                ready("before file removal")
                regular(file, pin)
                val path = file.toPath()
                ready("file removal")
                Files.delete(path)
                ready("after file removal")
                check(Files.notExists(file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
            }
            for ((dir, pin) in listOf(records to recordKey, cache to cacheKey, root to rootKey)) {
                ready("before directory removal")
                directory(dir, pin, emptyList())
                val path = dir.toPath()
                ready("directory removal")
                Files.delete(path)
                ready("after directory removal")
                check(Files.notExists(dir.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
            }
            ready("retirement complete")
        }
    }

    private fun exercise(fault: Fault = Fault.NONE, checkCase: suspend Fixture.() -> Unit) {
        val start = SystemClock.elapsedRealtime()
        val workEnd = start + 45_000L
        var end = workEnd + 15_000L
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "gz-s01-").toFile()
        val completed = runBlocking {
            withTimeout(remaining(workEnd, "start")) {
                withContext(Dispatchers.Main) {
                    ensureTime(workEnd, "main dispatch")
                    val fixture = Fixture(base, root, fault, workEnd)
                    var primary: Throwable? = null
                    try {
                        ensureTime(workEnd, "fixture constructed")
                        fixture.checkCase()
                        fixture.assertClean()
                        ensureTime(workEnd, "case complete")
                        fixture
                    } catch (failure: Throwable) {
                        primary = failure
                        throw failure
                    } finally {
                        try {
                            end = minOf(end, SystemClock.elapsedRealtime() + 15_000L)
                            withContext(NonCancellable) {
                                fixture.finish(minOf(end, SystemClock.elapsedRealtime() + 10_000L))
                            }
                        } catch (failure: Throwable) {
                            val first = primary ?: throw failure
                            if (first !== failure) first.addSuppressed(failure)
                        }
                    }
                }
            }
        }
        // An interruption, missing terminal observation or failed join never authorizes deletion.
        completed.retire(end)
        ensureTime(end, "retirement return")
    }

    private companion object {
        fun remaining(deadline: Long, phase: String): Long {
            val left = deadline - SystemClock.elapsedRealtime()
            check(!Thread.currentThread().isInterrupted && left > 0L) {
                "Late or interrupted at $phase, leftMs=$left"
            }
            return left
        }

        fun ensureTime(deadline: Long, phase: String) {
            remaining(deadline, phase)
        }

        val source = Uri.parse("content://gz-s01/source")
        val alias = Uri.parse("content://gz-s01/alias")
        val destination = Uri.parse("content://gz-s01/d")
        val fresh = Uri.parse("content://gz-s01/c")
        val signature = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
        val original = fixturePng(32_768)
        val changed = fixturePng(32_769)
        val previous = ByteArray(513) { (it + 7).toByte() }
        val sibling = ByteArray(769) { (it + 17).toByte() }
        val edits = EditDocument(grade = Grade(exposure = 1f))

        fun key(file: File) = Os.stat(file.path).let { it.st_dev to it.st_ino }

        // Keep the independent tagged +1 EV vector from AndroidRegularPrecisionExportTest.
        private fun picked(uri: Uri) = ActivityResult(Activity.RESULT_OK, Intent().setData(uri))

        private fun fixturePng(firstRed: Int): ByteArray {
            val samples = intArrayOf(
                firstRed, 0, 65_535, 0,
                32_769, 1, 2_047, 32_769,
                32_770, 2_048, 65_535, 65_535
            )
            val raw = ByteArrayOutputStream()
            DataOutputStream(raw).use { writer ->
                writer.writeByte(0)
                for (sample in samples) writer.writeShort(sample)
            }
            val encoded = ByteArrayOutputStream()
            val compressor = Deflater(Deflater.NO_COMPRESSION)
            try {
                DeflaterOutputStream(encoded, compressor).use { it.write(raw.toByteArray()) }
            } finally {
                compressor.end()
            }
            val png = ByteArrayOutputStream()
            DataOutputStream(png).use { writer ->
                writer.write(signature)
                val header = ByteArrayOutputStream()
                DataOutputStream(header).use {
                    it.writeInt(3)
                    it.writeInt(1)
                    it.write(byteArrayOf(16, 6, 0, 0, 0))
                }
                writeChunk(writer, "IHDR", header.toByteArray())
                writeChunk(writer, "sRGB", byteArrayOf(2))
                writeChunk(writer, "IDAT", encoded.toByteArray())
                writeChunk(writer, "IEND", byteArrayOf())
            }
            return png.toByteArray()
        }

        private fun writeChunk(writer: DataOutputStream, name: String, body: ByteArray) {
            val type = name.toByteArray(Charsets.US_ASCII)
            writer.writeInt(body.size)
            writer.write(type)
            writer.write(body)
            writer.writeInt(CRC32().apply { update(type); update(body) }.value.toInt())
        }

        /** Independent binary reader. Android Bitmap would quantize the values being asserted. */
        private fun assertKnownOutput(bytes: ByteArray) {
            val image = ByteArrayOutputStream()
            val seen = mutableListOf<String>()
            DataInputStream(bytes.inputStream()).use { reader ->
                assertArrayEquals(signature, ByteArray(8).also { reader.readFully(it) })
                while (true) {
                    val length = reader.readInt()
                    assertTrue(length in 0..1_024)
                    val type = ByteArray(4).also { reader.readFully(it) }
                    val body = ByteArray(length).also { reader.readFully(it) }
                    assertEquals(CRC32().apply { update(type); update(body) }.value.toInt(), reader.readInt())
                    val name = String(type, Charsets.US_ASCII)
                    seen += name
                    when (name) {
                        "IHDR" -> DataInputStream(body.inputStream()).use {
                            assertEquals(13, body.size)
                            assertEquals(3, it.readInt())
                            assertEquals(1, it.readInt())
                            assertArrayEquals(byteArrayOf(16, 6, 0, 0, 0), ByteArray(5).also { b -> it.readFully(b) })
                        }
                        "sRGB" -> assertArrayEquals(byteArrayOf(2), body)
                        "gAMA" -> DataInputStream(body.inputStream()).use {
                            assertEquals(4, body.size)
                            assertEquals(45_455, it.readInt())
                        }
                        "IDAT" -> image.write(body)
                        "IEND" -> {
                            assertEquals(0, body.size)
                            assertEquals(-1, reader.read())
                            break
                        }
                        else -> error("Unexpected precision output chunk: $name")
                    }
                }
            }
            assertEquals(listOf("IHDR", "sRGB", "gAMA", "IDAT", "IEND"), seen)
            DataInputStream(InflaterInputStream(image.toByteArray().inputStream())).use { pixels ->
                assertEquals(0, pixels.readUnsignedByte())
                assertArrayEquals(intArrayOf(
                    44_947, 0, 65_535, 0,
                    44_948, 2, 3_893, 32_769,
                    44_950, 3_894, 65_535, 65_535
                ), IntArray(12) { pixels.readUnsignedShort() })
                assertEquals(-1, pixels.read())
            }
        }
    }
}
