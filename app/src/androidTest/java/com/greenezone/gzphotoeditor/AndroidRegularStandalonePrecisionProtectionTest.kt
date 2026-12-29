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
import android.os.ParcelFileDescriptor
import android.os.SystemClock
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
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.PrecisionWorkingProfiles
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.editor.RegularTiffSource
import com.greenezone.gzphotoeditor.editor.RegularWorkingProfile
import com.greenezone.gzphotoeditor.ui.CompletedPhotoExport
import com.greenezone.gzphotoeditor.ui.PhotoExportController
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileDescriptor
import java.io.FileNotFoundException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater
import kotlin.math.pow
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
class AndroidRegularStandalonePrecisionProtectionTest {
    @Test fun sharpenedPngRefusesOriginalBehindDistinctProbeAndRetries() =
        exercise(Case.DIVERGENT)

    @Test fun tiffToPngRejectsChangedOriginalAtDecodeAndRetriesUnsharpened() =
        exercise(Case.STALE)

    @Test fun sharpenedTiffToPngRejectsEqualByteRebindOnWriterOpenAndRetries() =
        exercise(Case.REBIND)

    @Test fun sharpenedTiffToPngCancelsAfterVerificationBeforeCopyAndRetries() =
        exercise(Case.CANCEL)

    @Test fun assignedPngRejectsSameKeyMutationAfterStageAndRetries() =
        exercise(Case.ASSIGNED)

    private enum class Case(val format: RegularPrecisionFormat, val sharp: Boolean) {
        DIVERGENT(RegularPrecisionFormat.PNG16, true),
        STALE(RegularPrecisionFormat.TIFF16, false),
        REBIND(RegularPrecisionFormat.TIFF16, true),
        CANCEL(RegularPrecisionFormat.TIFF16, true),
        ASSIGNED(RegularPrecisionFormat.PNG16, false)
    }

    private data class Open(
        val uri: Uri, val mode: String, val key: Pair<Long, Long>?, val fd: FileDescriptor
    )

    // Only disposable files under this test's private root. No registration, grants or system provider.
    private class Documents(root: File, val scenario: Case, private val workEnd: Long) : ContentProvider() {
        val original = image(scenario, 16_384)
        val changed = image(scenario, 16_385)
        val a = File(root, "source").apply { writeBytes(original) }
        val b = File(root, "b.png").apply { writeBytes(previous) }
        val c = File(root, "c.png").apply { writeBytes(sibling) }
        val twin = File(root, "twin").apply { writeBytes(original) }
        val aKey = key(a)
        val bKey = key(b)
        val cKey = key(c)
        val twinKey = key(twin)
        val attempts = CopyOnWriteArrayList<Pair<Uri, String>>()
        val opens = CopyOnWriteArrayList<Open>()
        val resolver: ContentResolver = ContentResolver.wrap(this)
        val failures = CopyOnWriteArrayList<Throwable>()
        @Volatile var beforeOpen: ((Uri, String) -> Unit)? = null
        @Volatile private var mutated = false
        @Volatile private var current = a

        init {
            assertEquals(4, setOf(aKey, bKey, cKey, twinKey).size)
            assertEquals(original.size, changed.size)
            assertFalse(original.contentEquals(changed))
        }

        fun changeBytes(change: Boolean) {
            check(current == a && change != mutated && opens.none { it.fd.valid() })
            checkFiles()
            RandomAccessFile(a, "rw").use {
                val stat = Os.fstat(it.fd)
                assertEquals(aKey, stat.st_dev to stat.st_ino)
                assertEquals(original.size.toLong(), it.length())
                ensureTime(workEnd, "source test mutation")
                it.write(if (change) changed else original)
                it.fd.sync()
            }
            mutated = change
            checkFiles()
            ensureTime(workEnd, "source test mutation complete")
        }

        fun restore() {
            finishAfterJoin()
            val altered = scenario == Case.STALE || scenario == Case.ASSIGNED
            assertEquals(altered, mutated)
            assertEquals(if (scenario == Case.REBIND) twin else a, current)
            checkFiles()
            if (altered) changeBytes(false)
            ensureTime(workEnd, "source restoration")
            current = a
            checkFiles()
        }

        fun finishAfterJoin() {
            check(opens.none { it.fd.valid() })
        }

        override fun onCreate() = true

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = try {
            attempts.add(uri to mode)
            val writing = when (mode) {
                "r" -> false
                "rw" -> true
                else -> throw FileNotFoundException("Unexpected mode")
            }
            beforeOpen?.invoke(uri, mode)
            val target = when (uri) {
                source -> current.also { check(!writing) }
                destination -> {
                    if (writing && scenario == Case.REBIND) current = twin
                    if (writing && scenario == Case.DIVERGENT) a else b
                }
                fresh -> c
                else -> throw FileNotFoundException("Unexpected document")
            }
            val descriptor = ParcelFileDescriptor.open(target,
                if (writing) ParcelFileDescriptor.MODE_READ_WRITE else ParcelFileDescriptor.MODE_READ_ONLY)
            try {
                val fd = descriptor.fileDescriptor
                val stat = Os.fstat(fd)
                check(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink.toLong() == 1L)
                opens.add(Open(uri, mode, stat.st_dev to stat.st_ino, fd))
                descriptor
            } catch (failure: Throwable) {
                try { descriptor.close() } catch (close: Throwable) { failure.addSuppressed(close) }
                throw failure
            }
        } catch (failure: Throwable) {
            failures.add(failure)
            throw failure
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
            assertArrayEquals(if (mutated) changed else original, a.readBytes())
            assertArrayEquals(original, twin.readBytes())
            assertArrayEquals(previous, b.readBytes())
            if (delivered != c) assertArrayEquals(sibling, c.readBytes())
        }

        override fun getType(uri: Uri): String =
            if (uri == source && scenario.format == RegularPrecisionFormat.TIFF16) "image/tiff" else "image/png"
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
        base: Context, private val root: File, private val scenario: Case, private val workEnd: Long
    ) {
        private val rootKey = key(root)
        val docs = Documents(root, scenario, workEnd)
        private val cache = File(root, "stage").apply { check(mkdir()) }
        private val prior = File(cache, "gz-image-prior.tmp").apply { writeBytes(previous) }
        private val isolated = object : ContextWrapper(base) {
            override fun getContentResolver(): ContentResolver = docs.resolver
            override fun getCacheDir(): File = cache
        }
        private val journal = PendingExportJournal(root)
        private val other = journal.begin(ExportWorkspace.PRO, "image/png", "other.png", "other")
        private val records = File(root, "pending-exports")
        private val pro = File(records, "PRO.json")
        private val recordKey = key(records)
        private val cacheKey = key(cache)
        private val priorKey = key(prior)
        private val proKey = key(pro)
        private val originalPro = pro.readBytes()
        private val ownerId = UUID.randomUUID().toString()
        private val proof = requireNotNull(docs.resolver.openInputStream(source)).use {
            val opened = if (scenario.format == RegularPrecisionFormat.TIFF16) {
                RegularTiffSource.openForPicker(it) {}
            } else RegularPrecisionSource.openForPicker(it)
            if (scenario == Case.ASSIGNED) {
                (opened as RegularPrecisionSource.OpenResult.AssignmentRequired).assign(RegularWorkingProfile.SRGB)
            } else {
                (opened as RegularPrecisionSource.OpenResult.Opened).source.also { decoded ->
                    assertEquals(scenario.format, decoded.format)
                }.identity
            }
        }
        private val recipe = PhotoExportRequest(
            source, ExportSettings(format = ImageExportFormat.PNG, background = ExportBackground.TRANSPARENT),
            edits, proof, precisionFormat = scenario.format, sharpenPngOutput = scenario.sharp
        )
        private val events = CopyOnWriteArrayList<String>()
        private val reports = CopyOnWriteArrayList<String>()
        private val completions = CopyOnWriteArrayList<CompletedPhotoExport>()
        private val failures = docs.failures
        private val failureHandler = CoroutineExceptionHandler { _, cause -> failures.add(cause) }
        private var job = SupervisorJob()
        private var terminalObserved = false
        private var delivered: File? = null
        private var joined = false
        private fun controller(restore: Boolean) = PhotoExportController(
            isolated, CoroutineScope(job + Dispatchers.Main.immediate + failureHandler), PendingExportJournal(root),
            restore, onExportStage = ::stage, onRegularPngFirstWrite = null,
            onCompletion = { receipt ->
                try {
                    ensureTime(deliveryEnd, "completion")
                    completions.add(receipt)
                    ensureTime(deliveryEnd, "completion return")
                } catch (failure: Throwable) {
                    failures.add(failure)
                    throw failure
                }
            }, report = { reports.add(it) }
        )
        private var live = controller(false)
        private val first: PendingExport
        private var verified: PendingExport? = null
        private var closed: PendingExport? = null
        private var late: PendingExport? = null
        private var staged: ByteArray? = null
        private var writerClosedAtReturn = false

        init {
            docs.assertTrace(source to "r", keys = listOf(docs.aKey))
            docs.resetTrace()
            val digest = MessageDigest.getInstance("SHA-256").digest(docs.original)
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            assertEquals(RegularPrecisionSource.Identity(digest, docs.original.size.toLong(), 7, 3,
                if (scenario == Case.ASSIGNED) RegularWorkingProfile.SRGB else null), proof)
            ensureTime(workEnd, "freeze request")
            live.requestPrecision(source, proof, edits, nativeOwnerId = ownerId,
                format = scenario.format, sharpenPngOutput = scenario.sharp)
            first = current()
            assertEquals(PendingExportPhase.PICKING, first.phase)
            assertEquals(ownerId, first.nativeOwnerId)
            assertEquals(recipe, PhotoExportRequest.decode(first))
            assertEquals(first.id, live.launchId)
            live.consumeLaunch(first.id)
            docs.beforeOpen = ::observeOpen
        }

        private fun current() = requireNotNull(journal.read(ExportWorkspace.PHOTO))

        // Assigned PNG verifies through the existing protected writer, without the standalone
        // probe or marker. Observe the second source open while the real writer is still live.
        private fun observeOpen(uri: Uri, mode: String) {
            ensureTime(deliveryEnd, "provider open")
            val record = current()
            assertEquals(PendingExportPhase.PREPARING, record.phase)
            assertEquals(ownerId, record.nativeOwnerId)
            assertEquals(recipe, PhotoExportRequest.decode(record))
            docs.checkFiles()
            if (uri != source) assertEquals(record.destination, uri.toString())
            if (uri == source && docs.opens.isNotEmpty()) {
                check(mode == "r" && late == null)
                val writer = docs.opens.single { it.mode == "rw" }
                assertEquals(record.destination, writer.uri.toString())
                assertTrue(writer.fd.valid())
                late = record
            }
            ensureTime(deliveryEnd, "provider return")
        }

        @Volatile private var deliveryEnd = 0L

        private fun stage(event: String) {
            try {
                ensureTime(deliveryEnd, "stage")
                events.add(event)
                when (event) {
                    "Stage complete; opening destination" -> {
                        val file = requireNotNull(cache.listFiles()).single { it != prior }
                        staged = file.readBytes()
                        if (scenario == Case.ASSIGNED && current().id == first.id) docs.changeBytes(true)
                    }
                    "Standalone PNG original and writer verified" -> {
                        val record = current()
                        assertEquals(late, record)
                        assertTrue(docs.opens.single { it.mode == "rw" }.fd.valid())
                        docs.checkFiles()
                        verified = record
                        if (scenario == Case.CANCEL && record.id == first.id) job.cancel()
                    }
                    "Destination write closed" -> {
                        closed = current()
                        writerClosedAtReturn = docs.opens.none { it.fd.valid() }
                    }
                }
                ensureTime(deliveryEnd, "stage return")
            } catch (failure: Throwable) {
                failures.add(failure)
                throw failure
            }
        }

        private suspend fun deliver(picking: PendingExport, uri: Uri) {
            deliveryEnd = minOf(workEnd, SystemClock.elapsedRealtime() + 15_000L)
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

        suspend fun runCase() {
            if (scenario == Case.STALE) docs.changeBytes(true)
            deliver(first, destination)
            noSuccess()
            val preparing = first.copy(phase = PendingExportPhase.PREPARING, destination = destination.toString())
            val retained = current()
            assertEquals(recipe, PhotoExportRequest.decode(retained))
            if (scenario == Case.STALE) {
                docs.assertTrace(source to "r", keys = listOf(docs.aKey))
                assertNull(staged)
                assertNull(late)
            } else {
                assertKnownOutput(requireNotNull(staged), scenario.sharp)
                when (scenario) {
                    Case.DIVERGENT -> {
                        docs.assertTrace(source to "r", destination to "r", destination to "rw",
                            keys = listOf(docs.aKey, docs.bKey, docs.aKey))
                        assertNull(late)
                    }
                    Case.ASSIGNED -> {
                        docs.assertTrace(source to "r", destination to "rw", source to "r",
                            keys = listOf(docs.aKey, docs.bKey, docs.aKey))
                        assertEquals(preparing, late)
                    }
                    else -> {
                        docs.assertTrace(source to "r", destination to "r", destination to "rw", source to "r",
                            keys = listOf(docs.aKey, docs.bKey, docs.bKey,
                                if (scenario == Case.REBIND) docs.twinKey else docs.aKey))
                        assertEquals(preparing, late)
                    }
                }
            }
            if (scenario == Case.CANCEL) {
                assertEquals(prefix + marker, events.toList())
                assertEquals(preparing, verified)
                assertEquals(preparing, retained)
                assertTrue(job.isCancelled)
                assertTrue(reports.none { it.startsWith("Export failed:") })
            } else {
                val firstEvents = if (scenario == Case.STALE) prefix.take(2) else prefix
                assertEquals(firstEvents + "Writer failed: IOException", events.toList())
                assertNull(verified)
                assertEquals(preparing.copy(phase = PendingExportPhase.RETRY), retained)
                assertEquals(retained, live.pending)
                assertTrue(live.recoveryVisible)
                val reason = when (scenario) {
                    Case.DIVERGENT -> "Export destination cannot overwrite the original."
                    Case.ASSIGNED -> "The assigned original changed while preparing export. Open the photo again."
                    else -> "The 16-bit TIFF original no longer matches the opened photo. Open it again."
                }
                assertEquals("Export failed: " + reason, reports.last())
                assertEquals(reports.last(), live.recoveryFailure(retained))
            }
            retryOnSibling(retained)
        }

        private suspend fun retryOnSibling(retained: PendingExport) {
            joinOwner(minOf(workEnd, SystemClock.elapsedRealtime() + 5_000L), "first controller")
            docs.restore()
            docs.resetTrace()
            events.clear()
            reports.clear()
            verified = null
            staged = null
            late = null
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
            ensureTime(workEnd, "recovered retry")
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
            assertEquals(recipe, PhotoExportRequest.decode(next))
            docs.checkFiles()
            succeed(next, fresh, docs.c)
        }

        private suspend fun succeed(picking: PendingExport, uri: Uri, file: File) {
            deliver(picking, uri)
            val preparing = picking.copy(phase = PendingExportPhase.PREPARING, destination = uri.toString())
            assertEquals(preparing, late)
            val admitted = if (scenario == Case.ASSIGNED) {
                docs.assertTrace(source to "r", uri to "rw", source to "r",
                    keys = listOf(docs.aKey, docs.cKey, docs.aKey))
                assertNull(verified)
                prefix
            } else {
                docs.assertTrace(source to "r", uri to "r", uri to "rw", source to "r",
                    keys = listOf(docs.aKey, docs.cKey, docs.cKey, docs.aKey))
                assertEquals(preparing, verified)
                prefix + marker
            }
            assertEquals(admitted + listOf("Destination write closed", "Completion acknowledged"), events.toList())
            assertEquals(preparing.copy(phase = PendingExportPhase.COPYING), closed)
            assertTrue(writerClosedAtReturn)
            assertEquals(1, events.count { it == "Completion acknowledged" })
            val expected = "Saved 7 × 3 · 16-bit PNG • Original unchanged"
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
            assertKnownOutput(output, scenario.sharp)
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
            val journals = listOf(pro)
            directory(root, rootKey, images.map { it.first } + listOf(cache, records))
            directory(cache, cacheKey, listOf(prior))
            directory(records, recordKey, journals)
            val pins = listOf(pro to proKey, prior to priorKey) + images
            for ((file, pin) in pins) regular(file, pin)
            assertClean()
            assertArrayEquals(originalPro, pro.readBytes())
            assertNull(journal.readPhotoRecovery())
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

    private fun exercise(scenario: Case) {
        val start = SystemClock.elapsedRealtime()
        val workEnd = start + 45_000L
        var end = workEnd + 15_000L
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "gz-s01-precision-").toFile()
        val completed = runBlocking {
            withTimeout(remaining(workEnd, "start")) {
                withContext(Dispatchers.Main) {
                    ensureTime(workEnd, "main dispatch")
                    val fixture = Fixture(base, root, scenario, workEnd)
                    var primary: Throwable? = null
                    try {
                        ensureTime(workEnd, "fixture constructed")
                        fixture.runCase()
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

        val source = Uri.parse("content://gz-s01-precision/source")
        val alias = Uri.parse("content://gz-s01-precision/alias")
        val destination = Uri.parse("content://gz-s01-precision/d")
        val fresh = Uri.parse("content://gz-s01-precision/c")
        val signature = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
        val previous = ByteArray(513) { (it + 7).toByte() }
        val sibling = ByteArray(769) { (it + 17).toByte() }
        val edits = EditDocument()

        fun key(file: File) = Os.stat(file.path).let { it.st_dev to it.st_ino }

        private fun picked(uri: Uri) = ActivityResult(Activity.RESULT_OK, Intent().setData(uri))

        const val marker = "Standalone PNG original and writer verified"
        val prefix = listOf("Destination claimed", "Precision source open and decode started",
            "Precision source decoded and verified", "Develop and encode started",
            "Develop and encode finished", "Stage complete; opening destination")

        // Same opaque step in either source format. The drift variant changes only the first red.
        private fun image(scenario: Case, firstRed: Int): ByteArray {
            fun code(y: Int, sample: Int) = when {
                y == 0 && sample == 0 -> firstRed
                sample < 9 -> 16_384
                else -> 29_491
            }
            if (scenario.format == RegularPrecisionFormat.TIFF16) {
                val bytes = ByteArrayOutputStream()
                val space = PrecisionTiff16.ColorSpace.SRGB
                PrecisionTiff16.writeLinearRgb(7, 3, bytes, space, PrecisionWorkingProfiles.bytes(space)) { y, row ->
                    for (i in row.indices) row[i] = ((code(y, i) / 65_535.0 + .055) / 1.055).pow(2.4).toFloat()
                }
                val tiff = bytes.toByteArray()
                // Single uncompressed RGB strip. Confirm every encoded component independently.
                val strip = ByteBuffer.wrap(tiff, tiff.size - 126, 126).order(ByteOrder.LITTLE_ENDIAN)
                repeat(3) { y -> repeat(21) { i -> assertEquals(code(y, i), strip.short.toInt() and 65_535) } }
                return tiff
            }
            val raw = ByteArrayOutputStream()
            DataOutputStream(raw).use { writer ->
                repeat(3) { y ->
                    writer.writeByte(0)
                    repeat(21) { i -> writer.writeShort(code(y, i)) }
                }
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
                    it.writeInt(7)
                    it.writeInt(3)
                    it.write(byteArrayOf(16, 2, 0, 0, 0))
                }
                writeChunk(writer, "IHDR", header.toByteArray())
                if (scenario != Case.ASSIGNED) writeChunk(writer, "sRGB", byteArrayOf(0))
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
        private fun assertKnownOutput(bytes: ByteArray, sharp: Boolean) {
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
                            assertEquals(7, it.readInt())
                            assertEquals(3, it.readInt())
                            assertArrayEquals(byteArrayOf(16, 2, 0, 0, 0), ByteArray(5).also { b -> it.readFully(b) })
                        }
                        "sRGB" -> assertArrayEquals(byteArrayOf(0), body)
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
            val raw = ByteArray(130)
            val inflater = Inflater()
            try {
                inflater.setInput(image.toByteArray())
                var count = 0
                while (!inflater.finished()) {
                    check(count < raw.size)
                    val n = inflater.inflate(raw, count, raw.size - count)
                    check(n > 0 || inflater.finished())
                    count += n
                }
                assertEquals(129, count)
                assertEquals(0, inflater.remaining)
            } finally {
                inflater.end()
            }
            // Equal rows and channels reduce the linear-light correction at x=2/3 to
            // minus/plus one eighth of the linear step. Encoded-space gives 14746/31129.
            val expected = if (sharp) intArrayOf(16_384, 16_384, 13_682, 30_671, 29_491, 29_491, 29_491)
                else intArrayOf(16_384, 16_384, 16_384, 29_491, 29_491, 29_491, 29_491)
            DataInputStream(raw.inputStream(0, 129)).use { pixels ->
                repeat(3) { y ->
                    assertEquals(0, pixels.readUnsignedByte())
                    for (x in expected.indices) repeat(3) { channel ->
                        assertEquals("x=$x y=$y channel=$channel", expected[x], pixels.readUnsignedShort())
                    }
                }
                assertEquals(-1, pixels.read())
            }
        }
    }
}
