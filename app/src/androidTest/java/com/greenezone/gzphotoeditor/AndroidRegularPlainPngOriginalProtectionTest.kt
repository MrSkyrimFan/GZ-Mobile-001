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
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.ui.CompletedPhotoExport
import com.greenezone.gzphotoeditor.ui.PhotoExportController
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileDescriptor
import java.io.FileNotFoundException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.Adler32
import java.util.zip.CRC32
import java.util.zip.Inflater
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith

/** Direct controller and journal callbacks. No registration, picker UI, external document or grant. */
@RunWith(AndroidJUnit4::class)
class AndroidRegularPlainPngOriginalProtectionTest {
    private val source = Uri.parse("content://plain.generated.invalid/source")
    private val owner = UUID.randomUUID().toString()
    private val document = EditDocument()
    private val signature = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
    private val header = ByteBuffer.allocate(13).putInt(4).putInt(2)
        .put(16).put(6).put(0).put(0).put(0).array()
    private val words = intArrayOf(
        0, 32769, 65535, 0, 1, 256, 257, 1, 2222, 5555, 44444, 32768, 65535, 13, 23, 65535,
        60001, 12345, 39393, 32767, 987, 42998, 6, 65534, 4095, 3855, 99, 32769, 90, 8123, 32, 241
    )
    private lateinit var original: ByteArray
    private lateinit var altered: ByteArray
    private val sentinel = ByteArray(1024) { (it * 13 + 75).toByte() }

    private enum class Step(val reason: String?) {
        EARLY("The 16-bit PNG original no longer matches the opened photo. Open it again."),
        UNAVAILABLE("Cannot verify the 16-bit PNG original. Reopen it from a readable regular file."),
        UNSUITABLE("Choose a different destination that supports reading and writing a regular file."),
        ALIAS("Export destination cannot overwrite the original."),
        LATE("The 16-bit PNG original no longer matches the opened photo. Open it again."),
        SIBLING(null);

        val target: Uri get() = Uri.parse("content://plain.generated.invalid/" + name)
    }

    private fun generate(change: Boolean): ByteArray {
        // An uncompressed zlib block keeps both valid files exactly the same length.
        val raw = ByteBuffer.allocate(66).apply {
            words.forEachIndexed { i, v ->
                if (i % 16 == 0) put(0)
                putShort((if (i == 18 && change) v xor 1 else v).toShort())
            }
        }.array()
        val len = raw.size
        val packed = ByteBuffer.allocate(len + 11).put(0x78).put(1).put(1)
            .put(len.toByte()).put(0).put(len.inv().toByte()).put(-1).put(raw)
            .putInt(Adler32().apply { update(raw) }.value.toInt()).array()
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            fun chunk(name: String, body: ByteArray) {
                val tag = name.toByteArray(Charsets.US_ASCII)
                out.writeInt(body.size)
                out.write(tag)
                out.write(body)
                out.writeInt(CRC32().apply { update(tag); update(body) }.value.toInt())
            }
            out.write(signature)
            chunk("IHDR", header)
            chunk("sRGB", byteArrayOf(0))
            chunk("IDAT", packed)
            chunk("IEND", byteArrayOf())
        }
        return bytes.toByteArray()
    }

    // Parse this tiny unfiltered RGBA16 stream directly. The encoder adds gAMA to the source.
    private fun verifyPng(bytes: ByteArray, delivered: Boolean, change: Boolean = false) {
        check(bytes.size in 1..4096)
        val input = DataInputStream(ByteArrayInputStream(bytes))
        fun take(n: Int) = ByteArray(n).also { input.readFully(it) }
        fun chunk(name: String): ByteArray {
            val length = input.readInt()
            check(length in 0..4096) { name + " length " + length }
            val tag = take(4)
            check(tag.contentEquals(name.toByteArray(Charsets.US_ASCII))) { "Expected chunk " + name }
            val body = take(length)
            check(input.readInt() == CRC32().apply { update(tag); update(body) }.value.toInt()) {
                "Bad CRC for " + name
            }
            return body
        }
        check(take(8).contentEquals(signature))
        check(chunk("IHDR").contentEquals(header))
        check(chunk("sRGB").contentEquals(byteArrayOf(0)))
        if (delivered) check(chunk("gAMA").contentEquals(ByteBuffer.allocate(4).putInt(45455).array()))
        val packed = chunk("IDAT")
        check(chunk("IEND").isEmpty())
        check(input.read() == -1)
        val scan = ByteArray(67)
        var count = 0
        val z = Inflater()
        try {
            z.setInput(packed)
            while (!z.finished()) {
                val n = z.inflate(scan, count, scan.size - count)
                check(n > 0 || z.finished()) { "Incomplete zlib stream at " + count }
                count += n
                check(count <= 66) { "Surplus scan bytes " + count }
            }
            check(z.remaining == 0)
        } finally {
            z.end()
        }
        check(count == 66) { "Expected 66 inflated bytes, saw " + count }
        val decoded = ByteBuffer.wrap(scan, 0, count)
        words.forEachIndexed { i, v ->
            if (i % 16 == 0) check(decoded.get().toInt() == 0)
            val expected = if (change && i == 18) v xor 1 else v
            val actual = decoded.short.toInt() and 65535
            check(expected == actual) { "RGBA word " + i + " expected " + expected + " actual " + actual }
        }
        check(!decoded.hasRemaining())
    }

    private fun identity(bytes: ByteArray): RegularPrecisionSource.Identity {
        val hex = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
            (it.toInt() and 255).toString(16).padStart(2, '0')
        }
        val expected = RegularPrecisionSource.Identity(hex, bytes.size.toLong(), 4, 2)
        val opened = bytes.inputStream().use { RegularPrecisionSource.openForPicker(it) }
        check(opened is RegularPrecisionSource.OpenResult.Opened)
        check(opened.source.identity == expected)
        return expected
    }

    private val first = AtomicReference<Throwable?>()
    @Volatile private var phase = "setup"
    @Volatile private var lastEvent = "none"
    private var actionEnd = 0L
    private var live: CompletableJob? = null
    private var interrupted = false

    private fun keep(t: Throwable) {
        if (first.compareAndSet(null, t)) {
            t.addSuppressed(AssertionError("Plain PNG first fault at " + phase + ", last event " + lastEvent))
        } else {
            val prior = checkNotNull(first.get())
            if (prior !== t && prior.suppressed.none { it === t }) prior.addSuppressed(t)
        }
    }

    private fun remaining(end: Long, event: String): Long {
        if (Thread.currentThread().isInterrupted) throw InterruptedException(event)
        val left = end - SystemClock.elapsedRealtime()
        check(left > 0L) { phase + " " + event + " remainingMs=" + left }
        return left
    }

    // A controller can catch an exception from an observer. Keep the actual first failure separately.
    private fun <T> observe(label: String, body: () -> T): T {
        try {
            first.get()?.let { throw it }
            remaining(actionEnd, label)
            val result = body()
            remaining(actionEnd, "return " + label)
            return result
        } catch (t: Throwable) {
            keep(t)
            throw t
        }
    }

    private data class Key(val dev: Long, val ino: Long)

    private fun key(path: File, directory: Boolean): Key {
        val stat = Os.lstat(path.absolutePath)
        if (directory) check(OsConstants.S_ISDIR(stat.st_mode))
        else {
            check(OsConstants.S_ISREG(stat.st_mode))
            check(stat.st_nlink == 1L)
        }
        return Key(stat.st_dev, stat.st_ino)
    }

    private fun bounded(path: File): ByteArray {
        val size = path.length()
        check(size in 1L..4096L)
        return path.inputStream().use { input ->
            val bytes = ByteArray(size.toInt())
            DataInputStream(input).readFully(bytes)
            check(input.read() == -1)
            bytes
        }
    }

    private inner class Area(base: Context) {
        val root = File(base.cacheDir, "plain-" + UUID.randomUUID())
        val stages = File(root, "stages")
        val records = File(root, "pending-exports")
        val originalFile = File(root, "source.png")
        val targets = Step.values().associateWith { File(root, it.name + ".png") }
        val data = listOf(originalFile) + targets.values
        val keys = mutableMapOf<File, Key>()
        val expected = mutableMapOf<File, ByteArray>()
        val descriptors = mutableListOf<FileDescriptor>()

        fun start() {
            for (dir in listOf(root, stages, records)) {
                remaining(actionEnd, "before mkdir " + dir.name)
                check(dir.mkdir())
                remaining(actionEnd, "after mkdir " + dir.name)
                keys[dir] = key(dir, true)
            }
            data.forEach { file ->
                remaining(actionEnd, "before create " + file.name)
                check(file.createNewFile())
                remaining(actionEnd, "after create " + file.name)
                keys[file] = key(file, false)
                val input = if (file == originalFile) original else sentinel
                remaining(actionEnd, "before initial open " + file.name)
                file.outputStream().use { out ->
                    remaining(actionEnd, "before initial write " + file.name)
                    out.write(input)
                    remaining(actionEnd, "after initial write " + file.name)
                }
                remaining(actionEnd, "after initial close " + file.name)
                expected[file] = input
            }
            check(keys.values.toSet().size == keys.size)
            inventory()
        }

        fun verifyFiles() {
            expected.forEach { (file, bytes) ->
                check(key(file, false) == keys.getValue(file))
                check(bounded(file).contentEquals(bytes)) { phase + " private bytes " + file.name }
            }
        }

        fun inventory() {
            check(key(root, true) == keys.getValue(root))
            check(root.listFiles()?.toSet() == keys.keys - root)
            for (dir in listOf(stages, records)) {
                if (dir in keys) {
                    check(key(dir, true) == keys.getValue(dir))
                    check(dir.listFiles()?.isEmpty() == true) { phase + " residual " + dir.name }
                }
            }
            verifyFiles()
            check(descriptors.none { it.valid() }) { phase + " live file descriptor" }
        }

        fun replace(bytes: ByteArray) {
            val operation = if (bytes === original) "restore" else "change"
            remaining(actionEnd, "before " + operation + " verification")
            verifyFiles()
            check(bytes.size == original.size)
            remaining(actionEnd, "before " + operation + " open")
            RandomAccessFile(originalFile, "rw").use {
                remaining(actionEnd, "after " + operation + " open")
                check(it.length() == bytes.size.toLong())
                remaining(actionEnd, "before " + operation + " seek")
                it.seek(0L)
                remaining(actionEnd, "before " + operation + " write")
                it.write(bytes)
                remaining(actionEnd, "before " + operation + " sync")
                it.fd.sync()
                remaining(actionEnd, "after " + operation + " sync")
            }
            remaining(actionEnd, "after " + operation + " close")
            expected[originalFile] = bytes
            verifyFiles()
        }

        fun retire(end: Long) {
            // Only after final journal absence and positive joins. Stop at the first unknown prefix.
            for (file in data + listOf(stages, records, root)) {
                remaining(end, "before inventory")
                inventory()
                remaining(end, "before unlink")
                Files.delete(file.toPath())
                remaining(end, "after unlink")
                check(Files.notExists(file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
                check(keys.remove(file) != null)
                expected.remove(file)
                if (file != root) inventory()
                remaining(end, "verified unlink")
            }
            check(keys.isEmpty())
        }
    }

    private inner class Attempt(
        val step: Step,
        val area: Area,
        val journal: PendingExportJournal
    ) : ContentProvider() {
        lateinit var picking: PendingExport
        var stage: ByteArray? = null
        val events = mutableListOf<String>()
        val reports = mutableListOf<String>()
        val completions = mutableListOf<CompletedPhotoExport>()
        var writer: FileDescriptor? = null
        private var sourceReads = 0
        private val target = area.targets.getValue(step)

        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = unexpected()
        override fun getType(uri: Uri): String = observe("type query") {
            check(uri == source || uri == step.target)
            assertPhase(PendingExportPhase.PREPARING)
            "image/png"
        }
        override fun insert(uri: Uri, values: ContentValues?): Uri? = unexpected()
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = unexpected()
        override fun update(uri: Uri, values: ContentValues?, selection: String?,
            selectionArgs: Array<out String>?): Int = unexpected()

        private fun unexpected(): Nothing = observe("unexpected operation") {
            error("Unexpected provider operation")
        }

        fun record(state: PendingExportPhase) =
            picking.copy(phase = state, destination = step.target.toString())

        private fun assertPhase(state: PendingExportPhase) {
            val found = journal.read(ExportWorkspace.PHOTO)
            check(found == record(state)) {
                phase + " expected " + state + " actual " + found?.phase +
                    " sameId=" + (found?.id == picking.id)
            }
        }

        fun event(label: String): Unit = observe(label) {
            lastEvent = label.substringBefore(":")
            events.add(label)
            when (label) {
                "Completion acknowledged" -> check(journal.readPhotoRecovery() == null)
                "Destination write closed" -> {
                    assertPhase(PendingExportPhase.COPYING)
                    check(step == Step.SIBLING)
                    check(!checkNotNull(writer).valid())
                    check(area.descriptors.none { it.valid() })
                    check(bounded(target).contentEquals(checkNotNull(stage)))
                }
                else -> assertPhase(PendingExportPhase.PREPARING)
            }
            if (label == "Standalone PNG original and writer verified") {
                check(step == Step.SIBLING)
                check(checkNotNull(writer).valid())
                area.verifyFiles()
            }
        }

        private fun observeStage() {
            check(stage == null)
            val file = checkNotNull(area.stages.listFiles()).single()
            check(file.name.startsWith("gz-image-") && file.name.endsWith(".tmp"))
            check(key(area.stages, true) == area.keys.getValue(area.stages))
            check(key(file, false) !in area.keys.values)
            val bytes = bounded(file)
            verifyPng(bytes, delivered = true)
            check(!bytes.contentEquals(original))
            stage = bytes
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            // Intentional availability and mode refusals are the only expected provider errors.
            val file = observe("open " + mode) {
                assertPhase(PendingExportPhase.PREPARING)
                area.verifyFiles()
                when (uri) {
                    source -> {
                        check(mode == "r")
                        events.add("source r")
                        sourceReads++
                        if (sourceReads > 1) check(checkNotNull(writer).valid())
                        if (step == Step.UNAVAILABLE) null else area.originalFile
                    }
                    step.target -> {
                        events.add("target " + mode)
                        when (mode) {
                            "r" -> {
                                observeStage()
                                target
                            }
                            "rw" -> {
                                check(stage != null)
                                check(area.descriptors.none { it.valid() })
                                when (step) {
                                    Step.ALIAS -> area.originalFile
                                    Step.UNSUITABLE -> null
                                    else -> target
                                }
                            }
                            else -> error("Unexpected destination mode " + mode)
                        }
                    }
                    else -> error("Result belongs to another attempt")
                }
            } ?: throw FileNotFoundException("Generated refusal")
            var acquired: ParcelFileDescriptor? = null
            try {
                return observe("descriptor handoff") {
                    val flags = if (mode == "r") ParcelFileDescriptor.MODE_READ_ONLY
                        else ParcelFileDescriptor.MODE_READ_WRITE
                    val pfd = ParcelFileDescriptor.open(file, flags)
                    acquired = pfd
                    val fd = pfd.fileDescriptor
                    area.descriptors.add(fd)
                    val stat = Os.fstat(fd)
                    check(OsConstants.S_ISREG(stat.st_mode))
                    val id = Key(stat.st_dev, stat.st_ino)
                    check(id == area.keys.getValue(file))
                    if (mode == "rw") {
                        check(writer == null)
                        writer = fd
                        check((id == area.keys.getValue(area.originalFile)) == (step == Step.ALIAS))
                        if (step == Step.LATE) {
                            area.replace(altered)
                            events.add("same-key change")
                        }
                    }
                    pfd
                }
            } catch (failure: Throwable) {
                try { acquired?.close() } catch (close: Throwable) {
                    if (failure !== close) failure.addSuppressed(close)
                }
                throw failure
            }
        }

        fun checkOrder() {
            val sequence = mutableListOf("Destination claimed", "Precision source open and decode started", "source r")
            if (step != Step.EARLY && step != Step.UNAVAILABLE) {
                sequence.addAll(listOf("Precision source decoded and verified", "Develop and encode started",
                    "Develop and encode finished", "Stage complete; opening destination", "target r", "target rw"))
                if (step == Step.LATE) sequence.add("same-key change")
                if (step == Step.LATE || step == Step.SIBLING) sequence.add("source r")
            }
            if (step == Step.SIBLING) sequence.addAll(listOf("Standalone PNG original and writer verified",
                "Destination write closed", "Completion acknowledged"))
            else sequence.add("Writer failed: IOException")
            val i = sequence.indices.firstOrNull { sequence[it] != events.getOrNull(it) } ?: sequence.size
            check(sequence == events) {
                phase + " event " + i + " expected " + sequence.getOrNull(i) + " actual " + events.getOrNull(i)
            }
            check(area.descriptors.none { it.valid() })
            check(area.stages.listFiles()?.isEmpty() == true)
        }
    }

    private suspend fun attempt(
        base: Context, area: Area, step: Step, expected: PhotoExportRequest,
        prior: PendingExport?, spent: MutableList<PendingExport>, seen: MutableSet<String>
    ): PendingExport? {
        phase = step.name + " new owner"
        lastEvent = "none"
        remaining(actionEnd, "start")
        check(live == null)
        val journal = PendingExportJournal(area.root)
        check(journal.readPhotoRecovery() == prior)
        val probe = Attempt(step, area, journal)
        val wrapped = ContentResolver.wrap(probe)
        val testContext = object : ContextWrapper(base) {
            override fun getContentResolver(): ContentResolver = wrapped
            override fun getCacheDir(): File = area.stages
        }
        val job = SupervisorJob()
        live = job
        val scope = CoroutineScope(job + Dispatchers.Main.immediate +
            CoroutineExceptionHandler { _, failure -> keep(failure) })
        val controller = withContext(Dispatchers.Main.immediate) {
            observe("recover") {
                val c = PhotoExportController(testContext, scope, journal, restorePending = true,
                    onExportStage = { label -> probe.event(label) },
                    onRegularPngFirstWrite = { _, _, _ -> observe("ordinary route") { error("Ordinary writer") } },
                    onCompletion = { completed ->
                        observe("completion") {
                            check(journal.readPhotoRecovery() == null)
                            check(area.descriptors.none { it.valid() })
                            probe.completions.add(completed)
                        }
                    },
                    report = { message -> observe("report") { probe.reports.add(message) } })
                check(c.pending == prior)
                check(c.initialRecoveryId == prior?.id)
                if (prior == null) {
                    check(!c.recoveryVisible)
                    c.requestPrecision(source, checkNotNull(expected.precision), document, nativeOwnerId = owner)
                } else {
                    check(c.nativeRecoveryExpected)
                    check(c.recoveredOwnerId == owner)
                    check(c.recoveredRequest == expected)
                    check(c.recoveryFailure(prior) == null)
                    val token = checkNotNull(c.recoveryId)
                    check(c.takeRecoveryAction(token, prior))
                    check(!c.takeRecoveryAction(token, prior))
                    c.retry(prior)
                }
                val claim = checkNotNull(c.pending)
                check(seen.add(claim.id))
                check(claim == PendingExport(ExportWorkspace.PHOTO, claim.id, PendingExportPhase.PICKING,
                    "image/png", "GZEditorPro_16bit.png", expected.encode(), nativeOwnerId = owner))
                check(PhotoExportRequest.decode(claim) == expected)
                check(claim == journal.readPhotoRecovery())
                check(!c.recoveryVisible)
                check(c.launchId == claim.id)
                c.consumeLaunch(claim.id)
                check(c.launchId == null)
                probe.picking = claim
                c
            }
        }
        val pick = probe.picking
        phase = step.name + " picker result"
        if (step == Step.EARLY) area.replace(altered)
        withContext(Dispatchers.Main.immediate) {
            observe("result") {
                for (stale in spent) {
                    check(stale.phase == PendingExportPhase.PICKING && stale.id != pick.id)
                    controller.onResult(stale, ActivityResult(Activity.RESULT_OK, Intent().setData(Step.ALIAS.target)))
                    check(controller.pending == pick)
                    check(!controller.inProgress.value)
                    check(journal.readPhotoRecovery() == pick)
                    check(probe.events.isEmpty())
                    check(probe.reports.isEmpty())
                    check(probe.completions.isEmpty())
                    check(!controller.recoveryVisible)
                }
                remaining(actionEnd, "dispatch")
                controller.onResult(pick, ActivityResult(Activity.RESULT_OK, Intent().setData(step.target)))
            }
        }
        phase = step.name + " writer join"
        check(job.complete())
        job.join()
        remaining(actionEnd, "joined")
        first.get()?.let { throw it }
        check(job.isCompleted && !job.isCancelled)
        check(job.children.none())
        live = null
        phase = step.name + " return"
        probe.checkOrder()
        val current = journal.readPhotoRecovery()
        withContext(Dispatchers.Main.immediate) {
            observe("settled controller") {
                check(!controller.inProgress.value)
                check(controller.pending == current)
                val reason = step.reason
                if (reason != null) {
                    val failed = probe.record(PendingExportPhase.RETRY)
                    check(current == failed) { step.name + " expected RETRY actual " + current?.phase }
                    check(controller.recoveryVisible)
                    val observedReason = controller.recoveryFailure(failed)
                    val expectedMessage = "Export failed: " + reason
                    check(observedReason == expectedMessage) {
                        val actual = Step.values().firstOrNull {
                            it.reason != null && observedReason == "Export failed: " + it.reason
                        }
                        step.name + " first reason expected " + reason + " observed " +
                            (actual?.reason ?: if (observedReason == null) "absent" else "different")
                    }
                    check(probe.reports == listOf("Exporting image…", "Export failed: " + reason))
                    check(controller.completedMessage(owner, source, document) == null)
                    check(probe.completions.isEmpty())
                } else {
                    check(current == null)
                    check(!controller.recoveryVisible)
                    check(probe.reports == listOf("Exporting image…"))
                    val success = "Saved 4 × 2 · 16-bit PNG • Original unchanged"
                    val receipt = probe.completions.single()
                    check(receipt.currentMessage(owner, source, document) == success)
                    check(controller.completedMessage(owner, source, document) == success)
                    check(receipt.currentMessage("other", source, document) == null)
                    check(receipt.currentMessage(owner, step.target, document) == null)
                    val different = document.copy(grade = document.grade.copy(exposure = 1f))
                    check(receipt.currentMessage(owner, source, different) == null)
                    controller.onResult(pick, ActivityResult(Activity.RESULT_OK, Intent().setData(Step.ALIAS.target)))
                    check(journal.readPhotoRecovery() == null)
                    check(controller.pending == null)
                    check(probe.completions.size == 1)
                    probe.checkOrder()
                }
            }
        }
        if (step == Step.SIBLING) {
            val bytes = bounded(area.targets.getValue(step))
            check(bytes.contentEquals(checkNotNull(probe.stage)))
            verifyPng(bytes, delivered = true)
            area.expected[area.targets.getValue(step)] = bytes
        }
        val changed = step == Step.EARLY || step == Step.LATE
        check(bounded(area.originalFile).contentEquals(if (changed) altered else original))
        area.verifyFiles()
        if (changed) area.replace(original)
        if (current != null) spent.add(pick)
        remaining(actionEnd, "return attempt")
        return current
    }

    @Test
    fun plainPngRefusesChangedOrUnavailableSourceAndUnsafeWriterBeforeFrozenRetry() {
        val start = SystemClock.elapsedRealtime()
        actionEnd = start + 45_000L
        var owned: Area? = null
        var verified = false
        try {
            val base = InstrumentationRegistry.getInstrumentation().targetContext
            val area = Area(base)
            owned = area
            original = generate(false)
            altered = generate(true)
            verifyPng(original, delivered = false)
            verifyPng(altered, delivered = false, change = true)
            val pin = identity(original)
            check(pin != identity(altered))
            check(original.size == altered.size)
            val recipe = PhotoExportRequest(source, ExportSettings(
                format = ImageExportFormat.PNG, background = ExportBackground.TRANSPARENT
            ), document, pin)
            area.start()
            val spent = mutableListOf<PendingExport>()
            var prior: PendingExport? = null
            val ids = mutableSetOf<String>()
            runBlocking {
                withTimeout(remaining(actionEnd, "attempt sequence")) {
                    for (step in Step.values()) {
                        val next = attempt(base, area, step, recipe, prior, spent, ids)
                        if (step == Step.SIBLING) check(next == null)
                        else prior = checkNotNull(next)
                    }
                }
            }
            check(ids.size == 6)
            check(spent.size == 5)
            check(PendingExportJournal(area.root).readPhotoRecovery() == null)
            area.inventory()
            remaining(actionEnd, "closed output verified")
            verified = true
        } catch (failure: Throwable) {
            if (failure is InterruptedException) interrupted = true
            keep(failure)
        } finally {
            val end = minOf(start + 60_000L, SystemClock.elapsedRealtime() + 15_000L)
            if (Thread.interrupted()) {
                interrupted = true
                keep(InterruptedException("Interrupted entering drain"))
            }
            try {
                val outstanding = live
                if (outstanding != null) {
                    outstanding.cancel()
                    runBlocking { withTimeout(remaining(end, "drain")) { outstanding.join() } }
                    check(outstanding.isCompleted && outstanding.children.none())
                    live = null
                }
                remaining(end, "after drain")
                // Never remove evidence of an unsuccessful or uncertain request.
                if (verified && first.get() == null) {
                    check(live == null)
                    val area = checkNotNull(owned)
                    check(PendingExportJournal(area.root).readPhotoRecovery() == null)
                    area.retire(end)
                }
                remaining(end, "retirement return")
            } catch (failure: Throwable) {
                if (failure is InterruptedException) interrupted = true
                keep(failure)
            } finally {
                if (interrupted) Thread.currentThread().interrupt()
            }
            first.get()?.let { throw it }
            remaining(end, "final return")
        }
    }
}
