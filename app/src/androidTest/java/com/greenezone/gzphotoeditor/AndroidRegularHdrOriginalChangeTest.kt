package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResult
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performTouchInput
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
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
import com.greenezone.gzphotoeditor.editor.RegularHdrPqSource
import com.greenezone.gzphotoeditor.editor.RegularHdrWhitePoint
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.ui.CompletedPhotoExport
import com.greenezone.gzphotoeditor.ui.PhotoExportController
import com.greenezone.gzphotoeditor.ui.PhotoExportDialogs
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.Adler32
import java.util.zip.CRC32
import java.util.zip.Inflater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularHdrOriginalChangeTest {
    @get:Rule val compose = createEmptyComposeRule()

    private companion object {
        const val SIDE = 48
        const val STAGED = "Stage complete; opening destination"
        const val FAILURE = "Export failed: The HDR original changed while preparing export. Open the photo again."
        const val RETAINED = "Your export settings and edits were kept. Choose a destination to try again."
    }

    private enum class Route(val low: Int, val high: Int, val first: Int, val second: Int, val label: String) {
        PQ(28123, 42212, 32524, 47115, "HDR PQ · 16-bit PNG"),
        SDR(30234, 42200, 43336, 64441, "Tone-mapped SDR · 16-bit PNG")
    }

    private val target get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val format = RegularPrecisionFormat.REC2020_PQ_PNG16
    private val edits = EditDocument(grade = Grade(exposure = 1f))
    private val stages = CopyOnWriteArrayList<String>()
    private var deadline = 0L
    @Volatile private var phase = "Start"
    @Volatile private var attempt = 0
    @Volatile private var route = Route.PQ

    private fun checkTime() {
        check(SystemClock.elapsedRealtime() < deadline) { "Original check exceeded its action budget" }
    }

    private fun mark(label: String) {
        phase = label
        checkTime()
    }

    private fun expect(term: String, expected: Int, actual: Int) {
        check(expected == actual) { "$term expected=$expected actual=$actual" }
    }

    @Test fun changedPqOriginalRefusesBothRoutesAndRestoredRetryDelivers() {
        deadline = SystemClock.elapsedRealtime() + 120_000L
        try {
            runBlocking {
                withTimeout(120_000L) {
                    for (next in Route.entries) {
                        route = next
                        attempt = 0
                        stages.clear()
                        mark("Acquire")
                        Custody().use { files -> exercise(files) }
                    }
                }
            }
            mark("Both retired")
        } catch (failure: Throwable) {
            val left = deadline - SystemClock.elapsedRealtime()
            val last = stages.lastOrNull() ?: "none"
            val count = stages.size
            failure.addSuppressed(AssertionError(
                "Original $route try=$attempt phase=$phase count=$count last=$last leftMs=$left"
            ))
            throw failure
        }
    }

    // Keep descriptors pinned through unlink. A pre-existing file cannot become a writable operand.
    private class Pin(val path: File, val directory: Boolean, fresh: Boolean) : Closeable {
        private val fd = when {
            directory -> {
                if (fresh) check(path.mkdir()) { "Directory acquisition failed" }
                val prior = Os.lstat(path.path)
                check(OsConstants.S_ISDIR(prior.st_mode)) { "Expected a directory" }
                val opened = Os.open(path.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or
                    OsConstants.O_NONBLOCK, 0)
                try {
                    val pinned = Os.fstat(opened)
                    check(OsConstants.S_ISDIR(pinned.st_mode)) { "Opened a non-directory" }
                    check(pinned.st_dev == prior.st_dev && pinned.st_ino == prior.st_ino) {
                        "Directory replaced during open"
                    }
                    val current = Os.lstat(path.path)
                    check(OsConstants.S_ISDIR(current.st_mode) &&
                        current.st_dev == pinned.st_dev && current.st_ino == pinned.st_ino) {
                        "Directory changed after open"
                    }
                    opened
                } catch (failure: Throwable) {
                    try {
                        Os.close(opened)
                    } catch (closeFailure: Throwable) {
                        if (failure !== closeFailure) failure.addSuppressed(closeFailure)
                    }
                    throw failure
                }
            }
            fresh -> Os.open(path.path, OsConstants.O_RDWR or OsConstants.O_CREAT or
                OsConstants.O_EXCL or OsConstants.O_NOFOLLOW, 384)
            else -> Os.open(path.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW, 0)
        }

        fun same(other: StructStat): Boolean {
            val stat = Os.fstat(fd)
            return stat.st_dev == other.st_dev && stat.st_ino == other.st_ino
        }

        fun verify() {
            val actual = Os.lstat(path.path)
            check(same(actual) && if (directory) OsConstants.S_ISDIR(actual.st_mode)
                else OsConstants.S_ISREG(actual.st_mode) && actual.st_nlink == 1L) { "Lost pinned entry" }
        }

        fun entries(): List<File> {
            check(directory)
            verify()
            return checkNotNull(path.listFiles()).toList()
        }

        fun exact(vararg children: Pin) {
            val actual = entries()
            check(actual.size == children.size && actual.toSet() == children.map { it.path }.toSet()) {
                "Unexpected private inventory"
            }
            children.forEach { it.verify() }
        }

        fun bytes(retired: Boolean = false): ByteArray {
            check(!directory)
            if (retired) absent() else verify()
            val size = Os.fstat(fd).st_size
            check(size in 1L..65536L)
            val result = ByteArray(size.toInt())
            check(Os.pread(fd, result, 0, result.size, 0L) == result.size)
            check(Os.pread(fd, ByteArray(1), 0, 1, size) == 0)
            return result
        }

        fun replace(old: ByteArray?, value: ByteArray) {
            check(!directory && value.size in 1..65536)
            verify()
            if (old == null) check(Os.fstat(fd).st_size == 0L)
            else check(old.size == value.size && bytes().contentEquals(old))
            check(Os.pwrite(fd, value, 0, value.size, 0L) == value.size)
            Os.fsync(fd)
            check(bytes().contentEquals(value))
        }

        private fun absent() {
            check(Files.notExists(path.toPath(), LinkOption.NOFOLLOW_LINKS) && Os.fstat(fd).st_nlink == 0L) {
                "Pinned entry did not retire"
            }
        }

        fun retire(expected: ByteArray? = null) {
            if (directory) exact() else check(bytes().contentEquals(checkNotNull(expected)))
            check(path.delete()) { "Could not release verified entry" }
            absent()
        }

        override fun close() = Os.close(fd)
    }

    private class Custody : Closeable {
        private val held = mutableListOf<Pin>()
        fun keep(path: File, directory: Boolean = false, fresh: Boolean = true): Pin {
            val pin = Pin(path, directory, fresh)
            held.add(pin)
            pin.verify()
            return pin
        }

        override fun close() {
            var failure: Throwable? = null
            for (pin in held.asReversed()) try {
                pin.close()
            } catch (problem: Throwable) {
                val primary = failure
                if (primary == null) failure = problem else if (primary !== problem) primary.addSuppressed(problem)
            }
            failure?.let { throw it }
        }
    }

    private fun location(pin: Pin): Uri =
        FileProvider.getUriForFile(target, target.packageName + ".focusstack", pin.path).also { uri ->
            checkNotNull(target.contentResolver.openFileDescriptor(uri, "r")).use {
                check(pin.same(Os.fstat(it.fileDescriptor))) { "Provider resolved a different entry" }
            }
        }

    // Full-range neutral PQ checker. One stored DEFLATE block makes the alternate equally long.
    private fun picture(swap: Boolean): ByteArray {
        val raw = ByteBuffer.allocate(SIDE * (1 + SIDE * 6))
        repeat(SIDE) { y ->
            raw.put(0)
            repeat(SIDE) { x ->
                val lower = (x < SIDE / 2) == (y < SIDE / 2)
                val sample = if (lower != swap) route.low else route.high
                repeat(3) { raw.putShort(sample.toShort()) }
            }
        }
        val data = raw.array()
        val n = data.size
        val zlib = ByteBuffer.allocate(n + 11)
            .put(0x78).put(1).put(1)
            .put(n.toByte()).put((n ushr 8).toByte())
            .put(n.inv().toByte()).put((n.inv() ushr 8).toByte())
            .put(data).putInt(Adler32().apply { update(data) }.value.toInt()).array()
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use { out ->
            out.writeLong(0x89504e470d0a1a0aUL.toLong())
            fun chunk(type: String, payload: ByteArray) {
                val name = type.toByteArray(Charsets.US_ASCII)
                out.writeInt(payload.size)
                out.write(name)
                out.write(payload)
                out.writeInt(CRC32().apply { update(name); update(payload) }.value.toInt())
            }
            chunk("IHDR", ByteBuffer.allocate(13).putInt(SIDE).putInt(SIDE)
                .put(byteArrayOf(16, 2, 0, 0, 0)).array())
            chunk("cICP", byteArrayOf(9, 16, 0, 1))
            chunk("IDAT", zlib)
            chunk("IEND", byteArrayOf())
        }
        return output.toByteArray()
    }

    // Endpoints derived from ST 2084 at the two encoded input codes, +1 EV, then either
    // PQ or the neutral 4x curve followed by the sRGB transfer. Check every channel.
    private fun verifyOutput(bytes: ByteArray) {
        val data = ByteArrayOutputStream()
        DataInputStream(bytes.inputStream()).use { stream ->
            check(stream.readLong() == 0x89504e470d0a1a0aUL.toLong())
            fun chunk(name: String): ByteArray {
                val size = stream.readInt()
                check(size in 0..(stream.available() - 8))
                val type = ByteArray(4).also(stream::readFully)
                check(type.contentEquals(name.toByteArray(Charsets.US_ASCII)))
                val payload = ByteArray(size).also(stream::readFully)
                val crc = CRC32().apply { update(type); update(payload) }
                check(crc.value.toInt() == stream.readInt())
                return payload
            }
            check(chunk("IHDR").contentEquals(ByteBuffer.allocate(13).putInt(SIDE).putInt(SIDE)
                .put(byteArrayOf(16, 2, 0, 0, 0)).array()))
            if (route == Route.PQ) check(chunk("cICP").contentEquals(byteArrayOf(9, 16, 0, 1)))
            else {
                check(chunk("sRGB").contentEquals(byteArrayOf(0)))
                check(chunk("gAMA").contentEquals(ByteBuffer.allocate(4).putInt(45455).array()))
            }
            do { data.write(chunk("IDAT")) } while (stream.available() > 12)
            check(chunk("IEND").isEmpty() && stream.read() == -1)
        }
        val size = SIDE * (1 + 6 * SIDE)
        val raw = ByteArray(size + 1)
        val z = Inflater()
        try {
            z.setInput(data.toByteArray())
            var used = 0
            while (!z.finished()) {
                val count = z.inflate(raw, used, raw.size - used)
                check(count > 0 || z.finished())
                used += count
                check(used <= size)
            }
            check(used == size && z.remaining == 0)
        } finally {
            z.end()
        }
        val rows = ByteBuffer.wrap(raw, 0, size)
        repeat(SIDE) { y ->
            check(rows.get().toInt() == 0)
            repeat(SIDE) { x ->
                val expected = if ((x < SIDE / 2) == (y < SIDE / 2)) route.first else route.second
                repeat(3) { channel ->
                    val code = rows.short.toInt() and 65535
                    check(code == expected) { "Pixel $x,$y channel $channel got $code expected $expected" }
                }
            }
        }
        check(!rows.hasRemaining())
    }

    private suspend fun exercise(files: Custody) = coroutineScope {
        val parent = File(target.filesDir, "regular-focus-v1")
        val newParent = Files.notExists(parent.toPath(), LinkOption.NOFOLLOW_LINKS)
        val base = files.keep(parent, directory = true, fresh = newParent)
        val id = UUID.randomUUID().toString()
        val box = files.keep(File(parent, "pq-recheck-$id"), directory = true)
        box.exact()
        val work = files.keep(File(box.path, "work-$id"), directory = true)
        work.exact()
        val cache = files.keep(File(work.path, "cache"), directory = true)
        val pending = files.keep(File(work.path, "pending-exports"), directory = true)
        val source = files.keep(File(box.path, "master-$id.png"))
        val untouched = files.keep(File(box.path, "first-$id.png"))
        val delivered = files.keep(File(box.path, "retry-$id.png"))
        val original = picture(false)
        val changed = picture(true)
        check(original.size == changed.size && !original.contentEquals(changed))
        val firstSeed = "first-$id".toByteArray()
        val nextSeed = "other-$id".toByteArray()
        source.replace(null, original)
        untouched.replace(null, firstSeed)
        delivered.replace(null, nextSeed)
        val uri = location(source)
        val first = location(untouched)
        val next = location(delivered)
        check(setOf(uri, first, next).size == 3)
        val context = object : ContextWrapper(target) {
            override fun getFilesDir(): File = work.path
            override fun getCacheDir(): File = cache.path
        }
        fun readSource() = checkNotNull(target.contentResolver.openInputStream(uri)).use {
            RegularHdrPqSource.open(it, null, ::checkTime).identity
        }
        val identity = readSource()
        val alternate = changed.inputStream().use { RegularHdrPqSource.open(it, null) {}.identity }
        expect("Original width", SIDE, identity.width)
        expect("Original height", SIDE, identity.height)
        expect("Changed width", SIDE, alternate.width)
        expect("Changed height", SIDE, alternate.height)
        check(identity.byteLength == original.size.toLong() && alternate.byteLength == identity.byteLength &&
            identity.sha256 != alternate.sha256)
        val ownerId = UUID.randomUUID().toString()
        check(ownerId != id)
        val expected = PhotoExportRequest(uri,
            ExportSettings(format = ImageExportFormat.PNG, background = ExportBackground.TRANSPARENT),
            edits, identity, format, hdrPqOutput = route == Route.PQ,
            hdrWhitePoint = RegularHdrWhitePoint.FOUR.takeIf { route == Route.SDR })
        val journal = PendingExportJournal(work.path)
        val observer = PendingExportJournal(work.path)
        val notices = CopyOnWriteArrayList<String>()
        val completions = CopyOnWriteArrayList<CompletedPhotoExport>()
        val mounts = CopyOnWriteArrayList<Boolean>()
        val common = listOf("Destination claimed", "Precision source open and decode started",
            "Precision source decoded and verified", "Develop and encode started", "Develop and encode finished", STAGED)
        val failurePath = common + "Writer failed: IOException"
        val successPath = common + listOf("Destination write closed", "Completion acknowledged")
        val claims = mutableListOf<PendingExport>()
        val captures = mutableListOf<Pair<Pin, ByteArray>>()

        fun tree() {
            if (newParent) base.exact(box) else base.verify()
            box.exact(work, source, untouched, delivered)
            work.exact(cache, pending)
        }
        fun initial() {
            tree()
            cache.exact()
            pending.exact()
            check(journal.readPhotoRecovery() == null && observer.readPhotoRecovery() == null)
            check(untouched.bytes().contentEquals(firstSeed))
            check(source.bytes().contentEquals(original))
        }
        initial()
        fun observe(event: String) {
            try {
                stages.add(event)
                checkTime()
                if (event != STAGED) return
                check(attempt in 1..2) { "Stage without attempt" }
                expect("Prior stages", attempt - 1, captures.size)
                expect("Claims", attempt, claims.size)
                check(stages.toList() == (if (attempt == 1) common else failurePath + common))
                tree()
                check(observer.readPhotoRecovery() == claims.last())
                check(untouched.bytes().contentEquals(firstSeed) && delivered.bytes().contentEquals(nextSeed))
                check(source.bytes().contentEquals(original) && readSource() == identity)
                val file = cache.entries().single()
                check(file.name.startsWith("gz-image-") && file.name.endsWith(".tmp"))
                val stage = files.keep(file, fresh = false)
                val bytes = stage.bytes()
                verifyOutput(bytes)
                captures.add(stage to bytes)
                if (attempt == 1) {
                    checkTime()
                    source.replace(original, changed)
                    check(readSource() == alternate)
                } else check(bytes.contentEquals(captures.first().second))
                checkTime()
            } catch (cause: Throwable) {
                // A fixture fault must never be translated into the controller's expected refusal.
                throw AssertionError("Stage observation failed", cause)
            }
        }

        val parentJob = currentCoroutineContext().job
        // The controller's launches are children of this case. No new Job or detached writer.
        val scope = CoroutineScope(currentCoroutineContext() + Dispatchers.Main.immediate)
        val owner = withContext(Dispatchers.Main.immediate) {
            PhotoExportController(context, scope, journal, restorePending = false,
                onExportStage = ::observe, onRegularPngFirstWrite = null,
                onCompletion = { completions.add(it) }, report = { notices.add(it) })
        }
        suspend fun submit(picking: PendingExport, destination: Uri) {
            mark("Check picker")
            check(attempt == claims.size + 1 && attempt in 1..2)
            check(picking.workspace == ExportWorkspace.PHOTO && picking.phase == PendingExportPhase.PICKING &&
                picking.nativeOwnerId == ownerId && picking.restoreNativeDraft && picking.destination == null &&
                picking.mime == "image/png" && PhotoExportRequest.decode(picking) == expected)
            check(observer.readPhotoRecovery() == picking)
            claims.add(picking.copy(phase = PendingExportPhase.PREPARING, destination = destination.toString()))
            withContext(Dispatchers.Main.immediate) {
                check(owner.launchId == picking.id) { "Missing or stale picker" }
                check(owner.pending == picking) { "Picker lost pending request" }
                check(!owner.inProgress.value) { "Unexpected live writer" }
                owner.consumeLaunch(picking.id)
                mark("Supply destination")
                owner.onResult(picking, ActivityResult(Activity.RESULT_OK, Intent().setData(destination)))
            }
            mark("Drain current writer")
            parentJob.children.toList().joinAll()
            currentCoroutineContext().ensureActive()
            check(parentJob.children.none())
            mark("Check writer return")
            withContext(Dispatchers.Main.immediate) {
                check(!owner.inProgress.value && owner.launchId == null)
            }
            check(captures.size == attempt)
            val (pin, bytes) = captures.last()
            check(pin.bytes(retired = true).contentEquals(bytes))
            tree()
            cache.exact()
            check(untouched.bytes().contentEquals(firstSeed)) { "First destination changed" }
        }

        val saved = "Saved 48 × 48 · " + route.label + " • Original unchanged"
        val expectedNotices = listOf("Exporting image…", FAILURE, "Exporting image…")
        suspend fun settled() {
            check(parentJob.children.none() && stages.toList() == failurePath + successPath)
            check(notices.toList() == expectedNotices && completions.size == 1)
            val completion = completions.single()
            check(completion.currentMessage(ownerId, uri, edits) == saved &&
                completion.currentMessage(id, uri, edits) == null &&
                completion.currentMessage(ownerId, first, edits) == null &&
                completion.currentMessage(ownerId, uri, EditDocument()) == null)
            withContext(Dispatchers.Main.immediate) {
                check(owner.pending == null && owner.launchId == null && !owner.inProgress.value &&
                    !owner.recoveryVisible && owner.completedMessage(ownerId, uri, edits) == saved)
            }
            initial()
            check(readSource() == identity)
            val bytes = delivered.bytes()
            check(captures.size == 2 && captures.all { (_, encoded) -> bytes.contentEquals(encoded) })
            verifyOutput(bytes)
        }

        mark("Mount production recovery")
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    MaterialTheme {
                        DisposableEffect(owner) {
                            mounts.add(true)
                            onDispose { mounts.add(false) }
                        }
                        PhotoExportDialogs(owner, uri, SIDE to SIDE, edits, false, "", ownerId)
                    }
                }
            }
            mark("Await initial host idle")
            compose.awaitIdle()
            mark("Initial host ready")
            check(mounts.toList() == listOf(true))
            attempt = 1
            val picking = withContext(Dispatchers.Main.immediate) {
                mark("Request original size")
                if (route == Route.PQ) owner.requestHdrPqPng(uri, identity, edits, ownerId, format)
                else owner.requestHdrSdr(uri, identity, edits, ownerId, RegularHdrWhitePoint.FOUR,
                    format, PrecisionTiff16.ColorSpace.SRGB, ImageExportFormat.PNG)
                checkNotNull(owner.pending)
            }
            submit(picking, first)
            mark("Verify refusal")
            check(stages.toList() == failurePath && completions.isEmpty() &&
                notices.toList() == expectedNotices.take(2)) { "Expected original-change refusal before copy" }
            // A failed COPYING claim becomes DESTINATION_UNCERTAIN, never RETRY.
            val retained = claims.single().copy(phase = PendingExportPhase.RETRY)
            check(observer.readPhotoRecovery() == retained && journal.readPhotoRecovery() == retained)
            check(source.bytes().contentEquals(changed) && readSource() == alternate)
            check(delivered.bytes().contentEquals(nextSeed))
            withContext(Dispatchers.Main.immediate) {
                check(owner.pending == retained && owner.recoveryVisible &&
                    owner.recoveryFailure(retained) == FAILURE && owner.completedMessage(ownerId, uri, edits) == null)
            }
            mark("Await refusal idle")
            compose.awaitIdle()
            mark("Observe recovery")
            compose.onNode(isDialog()).assertExists()
            compose.onNode(hasText("Resume export")).assertIsDisplayed()
            compose.onNode(hasText(FAILURE + "\n\n" + RETAINED)).assertIsDisplayed()
            val retry = compose.onNode(hasText("Retry export") and hasClickAction())
            retry.assertIsDisplayed().assertIsEnabled()
            mark("Restore owned original")
            tree()
            source.replace(changed, original)
            check(readSource() == identity && observer.readPhotoRecovery() == retained)
            check(untouched.bytes().contentEquals(firstSeed) && delivered.bytes().contentEquals(nextSeed))
            mark("Retry")
            retry.assertIsDisplayed().assertIsEnabled().performTouchInput {
                mark("Inject retry")
                click(center)
            }
            mark("Await retry dismissal")
            compose.awaitIdle()
            mark("Check fresh picker")
            compose.onNode(isDialog()).assertDoesNotExist()
            val fresh = withContext(Dispatchers.Main.immediate) {
                check(!owner.recoveryVisible && owner.recoveryFailure(retained) == null)
                checkNotNull(owner.pending)
            }
            check(fresh.id != picking.id && fresh == picking.copy(id = fresh.id))
            attempt = 2
            submit(fresh, next)
            mark("Await completed host idle")
            compose.awaitIdle()
            mark("Verify restored delivery")
            compose.onNode(isDialog()).assertDoesNotExist()
            check(mounts.toList() == listOf(true))
            settled()
            mark("Close host")
        }
        mark("Host closed")
        check(mounts.toList() == listOf(true, false))
        settled()
        currentCoroutineContext().ensureActive()
        mark("Retire verified workspace")
        pending.retire()
        cache.retire()
        work.retire()
        box.exact(source, untouched, delivered)
        delivered.retire(captures.last().second)
        untouched.retire(firstSeed)
        source.retire(original)
        box.retire()
        if (newParent) base.retire() else base.verify()
        mark("Case retired")
    }
}
