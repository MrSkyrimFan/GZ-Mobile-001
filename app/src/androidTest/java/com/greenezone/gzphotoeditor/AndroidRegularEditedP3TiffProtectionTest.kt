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
import com.greenezone.gzphotoeditor.editor.EditHistory
import com.greenezone.gzphotoeditor.editor.RegularPrecisionChannelCurvesEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionCurveEdits
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.PendingImageRecipe
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.PrecisionWorkingProfiles
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.editor.RegularTiffSource
import com.greenezone.gzphotoeditor.ui.CompletedPhotoExport
import com.greenezone.gzphotoeditor.ui.PhotoExportController
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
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
import java.util.zip.Inflater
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
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularEditedP3TiffProtectionTest {
    @Test fun editedP3TiffLateMutationRefusesThenFrozenRetryPreservesOwner() = exercise()

    private data class Open(
        val uri: Uri, val mode: String, val key: Pair<Long, Long>?, val fd: FileDescriptor
    )

    // Only disposable files under this test's private root. No registration, grants or system provider.
    private class Documents(root: File, private val workEnd: Long) : ContentProvider() {
        val original = chart()
        // Only the first red word changes, 200 to 201, on the same file.
        val changed = original.copyOf().also { bytes ->
            val offset = bytes.size - STRIP_BYTES
            check((bytes[offset].toInt() and 255) == 200 && bytes[offset + 1].toInt() == 0)
            bytes[offset] = 201.toByte()
        }
        val a = File(root, "source").apply { writeBytes(original) }
        val b = File(root, "b.png").apply { writeBytes(previous) }
        val c = File(root, "c.png").apply { writeBytes(sibling) }
        val aKey = key(a)
        val bKey = key(b)
        val cKey = key(c)
        val attempts = CopyOnWriteArrayList<Pair<Uri, String>>()
        val opens = CopyOnWriteArrayList<Open>()
        val resolver: ContentResolver = ContentResolver.wrap(this)
        val failures = CopyOnWriteArrayList<Throwable>()
        @Volatile var beforeOpen: ((Uri, String) -> Unit)? = null
        @Volatile var mutated = false
            private set
        @Volatile var beforeMutation: (() -> Long)? = null

        init {
            assertEquals(3, setOf(aKey, bKey, cKey).size)
            assertEquals(original.size, changed.size)
            assertFalse(original.contentEquals(changed))
        }

        private fun changeBytes(change: Boolean, deadline: Long) {
            check(change != mutated && opens.none { it.fd.valid() })
            checkFiles()
            RandomAccessFile(a, "rw").use {
                val stat = Os.fstat(it.fd)
                assertEquals(aKey, stat.st_dev to stat.st_ino)
                assertEquals(original.size.toLong(), it.length())
                it.seek(original.size.toLong() - STRIP_BYTES)
                ensureTime(deadline, "source mutation")
                it.write(if (change) 201 else 200)
                it.fd.sync()
            }
            mutated = change
            checkFiles()
            ensureTime(deadline, "source mutation complete")
        }

        fun restore() {
            finishAfterJoin()
            check(mutated)
            changeBytes(false, workEnd)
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
                source -> a.also { check(!writing) }
                destination -> b
                fresh -> c
                else -> throw FileNotFoundException("Unexpected document")
            }
            val descriptor = ParcelFileDescriptor.open(target,
                if (writing) ParcelFileDescriptor.MODE_READ_WRITE else ParcelFileDescriptor.MODE_READ_ONLY)
            try {
                val fd = descriptor.fileDescriptor
                val stat = Os.fstat(fd)
                check(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink.toLong() == 1L)
                if (writing && uri == destination) {
                    check((stat.st_dev to stat.st_ino) == bKey && fd.valid())
                    changeBytes(true, requireNotNull(beforeMutation).invoke())
                    check(fd.valid())
                }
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

        fun assertBeforeMutation() {
            assertFalse(mutated)
            assertEquals(listOf(source to "r", destination to "r", destination to "rw"), attempts.toList())
            assertEquals(listOf(aKey, bKey), opens.map { it.key })
            check(opens.none { it.fd.valid() })
            checkFiles()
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
            assertArrayEquals(if (mutated) changed else original, a.readBytes())
            assertArrayEquals(previous, b.readBytes())
            if (delivered != c) assertArrayEquals(sibling, c.readBytes())
        }

        override fun getType(uri: Uri): String = if (uri == source) "image/tiff" else "image/png"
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
        base: Context, private val root: File, private val workEnd: Long
    ) {
        private val rootKey = key(root)
        val docs = Documents(root, workEnd)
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
        // Controller scope. Use the actual committed documents and history without a mounted editor.
        private val baseEdit = EditDocument()
        private val exposed = baseEdit.copy(grade = Grade(exposure = 1f))
        private fun curve(q: Float, m: Float, t: Float) = exposed.copy(
            precisionComponentCurves = RegularPrecisionChannelCurvesEdits(
                red = RegularPrecisionCurveEdits(quarter = q, midpoint = m, threeQuarters = t)
            )
        )
        private val quarter = curve(.5f, .5f, .75f)
        private val upper = curve(.5f, .5f, 1f)
        private val edits = curve(.5f, 1f, 1f)
        private val history = EditHistory().checkpoint(baseEdit, exposed).checkpoint(exposed, quarter)
            .checkpoint(quarter, upper).checkpoint(upper, edits)
        private val proof = requireNotNull(docs.resolver.openInputStream(source)).use {
            val decoded = (RegularTiffSource.openForPicker(it) {} as RegularPrecisionSource.OpenResult.Opened)
                .source as RegularTiffSource
            assertEquals(RegularPrecisionFormat.TIFF16, decoded.format)
            assertEquals(PrecisionTiff16.ColorSpace.DISPLAY_P3, decoded.colorSpace)
            decoded.identity
        }
        private val recipe = PhotoExportRequest(
            source, ExportSettings(format = ImageExportFormat.PNG, background = ExportBackground.TRANSPARENT),
            edits, proof, precisionFormat = RegularPrecisionFormat.TIFF16, sharpenPngOutput = false
        )

        private fun assertOwner(record: PendingExport) {
            assertEquals(ownerId, record.nativeOwnerId)
            assertEquals(recipe.encode(), record.recipe)
            val wire = JSONObject(requireNotNull(PendingImageRecipe.decode(record.recipe)).payload)
            assertEquals(4, wire.length())
            assertEquals("icc-tiff16-to-srgb-png16-v1", wire.getString("precisionSchema"))
            assertEquals(1065353216, wire.getInt("exposureBits"))
            assertEquals("1056964608,1065353216,1065353216|-|-", wire.getString("componentCurves"))
            val original = wire.getJSONObject("precisionSource")
            assertEquals(5, original.length())
            assertEquals(source.toString(), original.getString("uri"))
            assertEquals(proof.sha256, original.getString("sha256"))
            assertEquals(docs.original.size.toLong(), original.getLong("bytes"))
            assertEquals(7, original.getInt("width"))
            assertEquals(3, original.getInt("height"))
            val captured = requireNotNull(PhotoExportRequest.decode(record))
            assertEquals(recipe, captured)
            assertFalse(captured.sharpenPngOutput)
            assertEquals(listOf(baseEdit, exposed, quarter, upper), history.undo)
            assertTrue(history.redo.isEmpty())
            val (priorEdit, undone) = requireNotNull(history.undo(captured.edits))
            assertEquals(upper, priorEdit)
            assertEquals(edits to history, undone.redo(priorEdit))
        }

        private val events = CopyOnWriteArrayList<String>()
        private val reports = CopyOnWriteArrayList<String>()
        private val completions = CopyOnWriteArrayList<CompletedPhotoExport>()
        private val failures = docs.failures
        fun firstFailure(failure: Throwable): Throwable {
            failures.add(failure)
            val first = failures.first()
            if (first !== failure) first.addSuppressed(failure)
            return first
        }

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
            assertEquals(RegularPrecisionSource.Identity(digest, docs.original.size.toLong(), 7, 3), proof)
            ensureTime(workEnd, "freeze request")
            live.requestPrecision(source, proof, edits, nativeOwnerId = ownerId,
                format = RegularPrecisionFormat.TIFF16, sharpenPngOutput = false)
            first = current()
            assertEquals(PendingExportPhase.PICKING, first.phase)
            assertOwner(first)
            assertEquals(first.id, live.launchId)
            live.consumeLaunch(first.id)
            docs.beforeOpen = ::observeOpen
            docs.beforeMutation = {
                ensureTime(deliveryEnd, "pre-mutation")
                assertEquals(prefix, events.toList())
                assertKnownOutput(requireNotNull(staged))
                assertEquals(first.copy(phase = PendingExportPhase.PREPARING,
                    destination = destination.toString()), current())
                docs.assertBeforeMutation()
                ensureTime(deliveryEnd, "opening independent writer")
                deliveryEnd
            }
        }

        private fun current() = requireNotNull(journal.read(ExportWorkspace.PHOTO))

        private fun observeOpen(uri: Uri, mode: String) {
            ensureTime(deliveryEnd, "provider open")
            val record = current()
            assertEquals(PendingExportPhase.PREPARING, record.phase)
            assertOwner(record)
            docs.checkFiles()
            if (uri != source) assertEquals(record.destination, uri.toString())
            if (uri == source && docs.opens.isNotEmpty()) {
                check(mode == "r" && late == null)
                val writer = docs.opens.single { it.mode == "rw" }
                assertEquals(record.id == first.id, docs.mutated)
                val expectedKey = if (record.id == first.id) docs.bKey else docs.cKey
                assertEquals(expectedKey, writer.key)
                val stat = Os.fstat(writer.fd)
                assertEquals(expectedKey, stat.st_dev to stat.st_ino)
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
                        assertEquals(prefix, events.toList())
                        val record = current()
                        assertOwner(record)
                        assertEquals(PendingExportPhase.PREPARING, record.phase)
                        docs.assertTrace(source to "r", keys = listOf(docs.aKey))
                        docs.checkFiles()
                        assertFalse(docs.mutated)
                        val stat = Os.lstat(file.path)
                        check(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink.toLong() == 1L)
                        check(stat.st_size in 1L..8192L)
                        val bytes = file.readBytes()
                        assertEquals(stat.st_size, bytes.size.toLong())
                        assertKnownOutput(bytes)
                        staged = bytes
                    }
                    "Standalone PNG original and writer verified" -> {
                        val record = current()
                        assertEquals(late, record)
                        assertTrue(docs.opens.single { it.mode == "rw" }.fd.valid())
                        docs.checkFiles()
                        verified = record
                        assertFalse(docs.mutated)
                        assertNotEquals(first.id, record.id)
                    }
                    "Destination write closed" -> {
                        closed = current()
                        writerClosedAtReturn = docs.opens.none { it.fd.valid() }
                        check(writerClosedAtReturn)
                        assertArrayEquals(requireNotNull(staged), docs.c.readBytes())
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
            deliver(first, destination)
            noSuccess()
            val preparing = first.copy(phase = PendingExportPhase.PREPARING, destination = destination.toString())
            val retained = current()
            assertOwner(retained)
            assertKnownOutput(requireNotNull(staged))
            docs.assertTrace(source to "r", destination to "r", destination to "rw", source to "r",
                keys = listOf(docs.aKey, docs.bKey, docs.bKey, docs.aKey))
            assertTrue(docs.mutated)
            assertEquals(preparing, late)
            assertEquals(prefix + "Writer failed: IOException", events.toList())
            assertNull(verified)
            assertEquals(preparing.copy(phase = PendingExportPhase.RETRY), retained)
            assertEquals(retained, live.pending)
            assertTrue(live.recoveryVisible)
            val reason = "Export failed: The 16-bit TIFF original no longer matches the opened photo. Open it again."
            assertEquals(reason, reports.last())
            assertEquals(reason, live.recoveryFailure(retained))
            retryOnSibling(retained)
        }

        private suspend fun retryOnSibling(retained: PendingExport) {
            joinOwner(minOf(workEnd, SystemClock.elapsedRealtime() + 5_000L), "first controller")
            assertEquals(retained, current())
            ensureTime(workEnd, "restore admitted")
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
            assertOwner(next)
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
            docs.assertTrace(source to "r", uri to "r", uri to "rw", source to "r",
                keys = listOf(docs.aKey, docs.cKey, docs.cKey, docs.aKey))
            assertEquals(preparing, verified)
            val admitted = prefix + marker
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
            assertNull(live.completedMessage(ownerId, source, upper))
            assertNull(live.completedMessage(ownerId, source, exposed))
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
            assertOwner(picking)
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
            val images = listOf(docs.a to docs.aKey, docs.b to docs.bKey, docs.c to docs.cKey)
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
            for ((index, pair) in pins.withIndex()) {
                val (file, pin) = pair
                ready("before file removal")
                val left = pins.drop(index).map { it.first }
                directory(root, rootKey, left.filter { it.parentFile == root } + listOf(cache, records))
                directory(cache, cacheKey, left.filter { it.parentFile == cache })
                directory(records, recordKey, left.filter { it.parentFile == records })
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

    private fun exercise() {
        try {
            verifiedDelivery()
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw interrupted
        }
    }

    private fun verifiedDelivery() {
        val start = SystemClock.elapsedRealtime()
        val workEnd = start + 45_000L
        var end = workEnd + 15_000L
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "gz-s01-edited-p3-").toFile()
        val completed = runBlocking {
            withTimeout(remaining(workEnd, "start")) {
                withContext(Dispatchers.Main) {
                    ensureTime(workEnd, "main dispatch")
                    val fixture = Fixture(base, root, workEnd)
                    var primary: Throwable? = null
                    try {
                        ensureTime(workEnd, "fixture constructed")
                        fixture.runCase()
                        fixture.assertClean()
                        ensureTime(workEnd, "case complete")
                        fixture
                    } catch (failure: Throwable) {
                        val earliest = fixture.firstFailure(failure)
                        primary = earliest
                        throw earliest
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

        val source = Uri.parse("content://gz-s01-edited-p3/source")
        val alias = Uri.parse("content://gz-s01-edited-p3/alias")
        val destination = Uri.parse("content://gz-s01-edited-p3/d")
        val fresh = Uri.parse("content://gz-s01-edited-p3/c")
        val signature = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
        val previous = ByteArray(513) { (it + 7).toByte() }
        val sibling = ByteArray(769) { (it + 17).toByte() }

        fun key(file: File) = Os.lstat(file.path).let {
            check(OsConstants.S_ISDIR(it.st_mode) ||
                (OsConstants.S_ISREG(it.st_mode) && it.st_nlink.toLong() == 1L))
            it.st_dev to it.st_ino
        }

        private fun picked(uri: Uri) = ActivityResult(Activity.RESULT_OK, Intent().setData(uri))

        const val marker = "Standalone PNG original and writer verified"
        val prefix = listOf("Destination claimed", "Precision source open and decode started",
            "Precision source decoded and verified", "Develop and encode started",
            "Develop and encode finished", "Stage complete; opening destination")

        private const val STRIP_BYTES = 7 * 3 * 4 * 2

        // Hand-build the strip and directory. Use only ICC metadata from the working profile.
        private fun chart(): ByteArray {
            val icc = PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.DISPLAY_P3)
            val data = ByteBuffer.wrap(icc).order(ByteOrder.BIG_ENDIAN)
            check(icc.size in 132..65_536 && icc.size % 4 == 0 && data.getInt(0) == icc.size)
            val entries = data.getInt(128)
            check(entries in 3..64 && 132 + 12 * entries <= icc.size)
            fun verifyPrimary(tag: String, x: Double, y: Double, z: Double) {
                val entry = (0 until entries).single {
                    String(icc, 132 + it * 12, 4, Charsets.US_ASCII) == tag
                }
                val offset = data.getInt(136 + entry * 12)
                check(data.getInt(140 + entry * 12) == 20 && offset in 0..icc.size - 20)
                assertEquals("XYZ ", String(icc, offset, 4, Charsets.US_ASCII))
                doubleArrayOf(x, y, z).forEachIndexed { i, expected ->
                    assertEquals(expected, data.getInt(offset + 8 + 4 * i) / 65536.0, .001)
                }
            }
            verifyPrimary("rXYZ", .515146, .241200, -.001050)
            verifyPrimary("gXYZ", .292010, .692223, .041878)
            verifyPrimary("bXYZ", .157139, .066577, .784276)

            val bits = 8 + 2 + 13 * 12 + 4
            val profile = bits + 8
            val pixels = profile + icc.size
            val out = ByteBuffer.allocate(pixels + STRIP_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            fun entry(tag: Int, type: Int, count: Int, value: Int) {
                out.putShort(tag.toShort()).putShort(type.toShort()).putInt(count).putInt(value)
            }
            out.putShort(0x4949).putShort(42).putInt(8).putShort(13)
            entry(256, 4, 1, 7)
            entry(257, 4, 1, 3)
            entry(258, 3, 4, bits)
            entry(259, 3, 1, 1)
            entry(262, 3, 1, 2)
            entry(273, 4, 1, pixels)
            entry(274, 3, 1, 1)
            entry(277, 3, 1, 4)
            entry(278, 4, 1, 3)
            entry(279, 4, 1, STRIP_BYTES)
            entry(284, 3, 1, 1)
            entry(338, 3, 1, 2) // Unassociated alpha.
            entry(34675, 7, icc.size, profile)
            out.putInt(0)
            check(out.position() == bits)
            repeat(4) { out.putShort(16) }
            out.put(icc)
            check(out.position() == pixels)
            repeat(3) {
                for (x in 0..6) {
                    val gray = if (x >= 5) 32768 else 200
                    out.putShort((if (x in 2..4) 400 else gray).toShort())
                    out.putShort(gray.toShort()).putShort(gray.toShort()).putShort(32768.toShort())
                }
            }
            check(!out.hasRemaining())
            return out.array()
        }

        /** Independent binary reader. Android Bitmap would quantize the values being asserted. */
        private fun assertKnownOutput(bytes: ByteArray) {
            check(bytes.size in 1..8192)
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
                            assertArrayEquals(byteArrayOf(16, 6, 0, 0, 0), ByteArray(5).also { b -> it.readFully(b) })
                        }
                        "sRGB" -> assertArrayEquals(byteArrayOf(0), body)
                        "gAMA" -> DataInputStream(body.inputStream()).use {
                            assertEquals(4, body.size)
                            assertEquals(45_455, it.readInt())
                        }
                        "IDAT" -> { check(length > 0); image.write(body) }
                        "IEND" -> {
                            assertEquals(0, body.size)
                            assertEquals(-1, reader.read())
                            break
                        }
                        else -> error("Unexpected precision output chunk: $name")
                    }
                }
            }
            check(seen.size >= 5)
            assertEquals(listOf("IHDR", "sRGB", "gAMA") + List(seen.size - 4) { "IDAT" } + "IEND", seen)
            val raw = ByteArray(172)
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
                assertEquals(171, count)
                assertEquals(0, inflater.remaining)
            } finally {
                inflater.end()
            }
            // D65 Display P3 -> linear sRGB, red maps to 2R in the first segment,
            // then +1 EV and IEC sRGB transfer. Allow one code for Float arithmetic.
            val low = intArrayOf(800, 400, 400)
            val middle = intArrayOf(1780, 383, 392)
            val high = intArrayOf(61204, 44947, 44947)
            val expected = arrayOf(low, low, middle, middle, middle, high, high)
            DataInputStream(raw.inputStream(0, 171)).use { pixels ->
                repeat(3) { y ->
                    assertEquals(0, pixels.readUnsignedByte())
                    for (x in expected.indices) {
                        repeat(3) { channel ->
                            val wanted = expected[x][channel]
                            val actual = pixels.readUnsignedShort()
                            assertTrue("x=$x y=$y c=$channel expected=$wanted actual=$actual",
                                kotlin.math.abs(actual - wanted) <= 1)
                        }
                        assertEquals(32768, pixels.readUnsignedShort())
                    }
                }
                assertEquals(-1, pixels.read())
            }
        }
    }
}
