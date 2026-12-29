package com.greenezone.gzphotoeditor

import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Rect as ScreenRect
import android.os.Bundle
import android.view.View
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import android.app.Activity
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileDescriptor
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

/** Ordinary photo editor, one enabled native Split. All backing data is private to this attempt. */
@RunWith(AndroidJUnit4::class)
class AndroidGifSplitHoldCommandTest {
    private val ui = createAndroidComposeRule<ComponentActivity>()
    private val tag = UUID.randomUUID().toString()
    private val name = "Split-" + tag.take(16)
    private val key = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray())
    private val project = "files/gz_gif_projects/$key.gzgif"
    private val sidecar = "files/named-project-identities/gif/$key.id"
    private val draft = "files/gz_gif_last_root"
    private val journal = "files/pending-exports/GIF.json"
    private val output = "data/delivered.gif"
    private val sentinel = byteArrayOf(12, 0, 94, -3)
    private val colors = mapOf("green" to Color.GREEN, "red" to Color.RED, "blue" to Color.BLUE)
    private val originals = linkedMapOf<String, ByteArray>()
    private val paths = linkedMapOf<Uri, String>()
    private val directories = listOf("", "files", "cache", "data", "files/gz_gif_projects",
        "files/named-project-identities", "files/named-project-identities/gif",
        "files/pending-exports", "cache/gz-gif-export")
    private val pins = java.util.concurrent.ConcurrentHashMap<String, Pin>()
    private val faults = AtomicReference<Throwable?>()
    private val ports = Ports()
    private lateinit var root: File
    private lateinit var saved: NamedProjectRef
    private lateinit var publishedBytes: ByteArray
    private lateinit var firstRoot: ByteArray
    private lateinit var lastRoot: ByteArray
    private lateinit var delivered: ByteArray
    @Volatile private var started = 0
    @Volatile private var retired = 0
    @Volatile private var phase = "before launch"
    @Volatile private var until = 0L
    @Volatile private var abandon = false
    @Volatile private var supervisor: Thread? = null
    @Volatile private var drained = 0
    private var anchor: Pin? = null

    private fun now() = SystemClock.elapsedRealtime()
    @Volatile private var waitEvidence = "no wait"
    @Volatile private var nativeEvidence = "no native sample"
    @Volatile private var retirement = "not started"
    @Volatile private var supervision = "not started"

    private class Samples(val stop: Long) {
        var attempts = 0
        var completed = 0
        var first = "none"
        var latest = "none"
        var last = "none"
        var term = "sample expected=completed actual=unobserved"
        var state = "no sample"
        var tick: Long? = null
        var resultTick: Long? = null
        var timingResult = false
        fun clock(time: Long) {
            tick = time
            if (timingResult) resultTick = time
        }
        fun begin() {
            attempts++
            term = "sample expected=completed actual=incomplete"
            state = "incomplete"
            tick = null
            timingResult = false
        }
        fun test(key: String, expected: Any, actual: Any?, ok: Boolean = actual == expected): Boolean {
            term = "$key expected=$expected actual=$actual"
            return ok
        }
        inline fun observe(key: String, expected: Any, actual: () -> Any?): Boolean {
            term = "$key expected=$expected actual=incomplete"
            return test(key, expected, actual())
        }
        fun complete(ok: Boolean) {
            completed++
            resultTick = null
            timingResult = true
            state = if (ok) "match" else "false"
            last = "#$completed $state $term"
            if (!ok) {
                latest = last
                if (completed == 1) first = last
            }
        }
        fun report(): String {
            val edge = resultTick?.let {
                when {
                    it == stop -> "at-cutoff"
                    it > stop -> "after-cutoff"
                    else -> "before-cutoff"
                }
            } ?: "unobserved"
            return "attempts=$attempts completed=$completed result=$state $term " +
                "stop=$stop tick=$tick lastResultTick=$resultTick $edge first=$first latest=$latest last=$last"
        }
    }

    private fun active(end: Long, samples: Samples? = null) {
        faults.get()?.let { throw it }
        if (Thread.currentThread().isInterrupted || supervisor?.isInterrupted == true)
            throw InterruptedException(phase)
        var checkedAt: Long? = null
        check(!abandon && now().also {
            checkedAt = it
            samples?.clock(it)
        } < end) {
            "Expired at $phase expected<$end actual=$checkedAt"
        }
        faults.get()?.let { throw it }
        if (Thread.currentThread().isInterrupted || supervisor?.isInterrupted == true)
            throw InterruptedException(phase)
    }
    private fun budget(samples: Samples? = null): Long {
        active(until, samples)
        return (until - now().also { samples?.clock(it) }).also { check(it > 0) { "Expired at $phase remaining expected>0 actual=$it" } }
    }

    private fun await(label: String, sample: (Samples) -> Boolean) {
        phase = "mount=$started $label"
        val stop = minOf(until, now() + 12_000)
        val log = Samples(stop)
        fun publish() { waitEvidence = "mount=$started $label ${log.report()}" }
        fun note(t: Throwable) {
            publish()
            t.addSuppressed(IllegalStateException("Wait $waitEvidence"))
        }
        publish()
        try {
            while (now().also { log.tick = it } < stop) {
                budget(log)
                log.begin()
                publish()
                val ok = sample(log)
                log.complete(ok)
                budget(log)
                if (ok) {
                    check(now().also { log.clock(it) } < stop) { "Late $label at sample ${log.completed}" }
                    publish()
                    return
                }
                log.timingResult = false
                publish()
                Thread.sleep(24)
            }
            error("$label never matched, samples=${log.completed}")
        } catch (t: ComposeTimeoutException) {
            note(t)
            throw t
        } catch (t: Throwable) {
            note(t)
            throw t
        }
    }

    private fun requireState(key: String, actual: Boolean, expected: Boolean = true) {
        check(actual == expected) { "$key expected=$expected actual=$actual" }
    }
    private fun requireCount(key: String, actual: Int, expected: Int) {
        check(actual == expected) { "$key expected=$expected actual=$actual" }
    }
    private fun requireRetired() {
        requireCount("mounts started", started, 2)
        requireCount("mounts retired", retired, 2)
        requireCount("mounts drained", drained, 2)
    }

    private fun record(t: Throwable): Throwable {
        if (faults.compareAndSet(null, t)) return t
        val prior = checkNotNull(faults.get())
        if (prior !== t && t.cause !== prior) prior.addSuppressed(t)
        return prior
    }

    // The editor can consume a provider or application exception as a failed operation.
    // Latch it here before returning control to that caller.
    private inline fun <T> supplied(action: () -> T): T {
        try {
            budget()
            return action().also { budget() }
        } catch (t: Throwable) {
            record(t)
            if (t is InterruptedException) Thread.currentThread().interrupt()
            throw t
        }
    }

    // Include launch, framework idleness, both mounts, Activity teardown and cleanup.
    // A timed-out writer is never followed by another operation on the same files.
    @get:Rule val attempt = TestRule { base, description ->
        object : Statement() {
            override fun evaluate() {
                supervisor = Thread.currentThread()
                val start = now()
                val deadline = start + 150_000
                fun supervise(end: Long, action: () -> Unit) {
                    val worker = Thread({
                        try {
                            active(end)
                            action()
                            active(end)
                        } catch (t: Throwable) {
                            record(t)
                            if (t is InterruptedException) Thread.currentThread().interrupt()
                        } finally {
                            if (Thread.currentThread().isInterrupted) record(InterruptedException(phase))
                        }
                    }, "split-" + tag.take(8))
                    fun waitFor(limit: Long) {
                        supervision = "worker limit=$limit no sample"
                        var waits = 0
                        while (worker.isAlive) {
                            val left = limit - now()
                            supervision = "worker limit=$limit left=$left joins=$waits alive expected=false actual=true"
                            if (left <= 0) return
                            worker.join(left.coerceAtMost(200))
                            waits++
                        }
                        supervision = "worker limit=$limit joins=$waits alive expected=false actual=false"
                    }
                    active(end)
                    worker.start()
                    var interrupted = false
                    try {
                        waitFor(end)
                    } catch (t: InterruptedException) {
                        abandon = true
                        interrupted = true
                        record(t)
                    }
                    var stopped = "interrupted wait expected=false actual=true"
                    if (interrupted || Thread.currentThread().isInterrupted.also {
                            stopped = "thread interrupted expected=false actual=$it"
                        } || worker.isAlive.also { stopped = "worker alive expected=false actual=$it" } ||
                        now().also { stopped = "worker return expected<$end actual=$it" } >= end) {
                        abandon = true
                        if (Thread.currentThread().isInterrupted) record(InterruptedException(phase))
                        record(AssertionError("Attempt stopped at $phase $stopped $supervision retain $tag"))
                        worker.interrupt()
                        try {
                            waitFor(minOf(deadline, now() + 5_000))
                        } catch (t: InterruptedException) {
                            interrupted = true
                            record(t)
                        } finally {
                            if (interrupted) Thread.currentThread().interrupt()
                        }
                        record(IllegalStateException("Stopped worker joined=${!worker.isAlive}"))
                    }
                    active(end)
                    requireState("worker alive", worker.isAlive, false)
                    active(end)
                }
                until = start + 115_000
                try {
                    supervise(start + 130_000) {
                        try {
                            ui.apply(base, description).evaluate()
                            active(start + 130_000)
                            requireRetired()
                        } catch (t: Throwable) {
                            val first = record(t)
                            if (started == drained) try { closePins() } catch (close: Throwable) { record(close) }
                            throw first
                        }
                    }
                    active(start + 130_000)
                    requireRetired()
                    phase = "reference-safe cleanup"
                    until = deadline - 5_000
                    supervise(until) {
                        try { clean() } catch (t: Throwable) {
                            throw record(t)
                        } finally {
                            try { closePins() } catch (t: Throwable) { throw record(t) }
                        }
                        budget()
                    }
                    active(until)
                    active(deadline)
                } catch (t: Throwable) {
                    val first = record(t)
                    if (t is InterruptedException || first is InterruptedException) Thread.currentThread().interrupt()
                    first.addSuppressed(IllegalStateException("phase=$phase retired=$retired retain any residue for $tag " +
                        "wait=[$waitEvidence] native=[$nativeEvidence] retirement=[$retirement] supervisor=[$supervision]"))
                    throw first
                }
            }
        }
    }

    private fun uuid(s: String) {
        val id = UUID.fromString(s)
        check(id.toString() == s && id != UUID(0L, 0L))
    }

    private fun sha(data: ByteArray) = MessageDigest.getInstance("SHA-256")
        .digest(data).joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun path(s: String) = if (s.isEmpty()) root else File(root, s)
    private fun identity(stat: StructStat) = stat.st_dev to stat.st_ino
    private fun uri(s: String) = Uri.parse("content://gz.split.$tag/$s")

    // A held descriptor prevents inode reuse. Recheck the name, type, link count
    // and descriptor before every read and unlink. Never recurse to delete.
    private inner class Pin(val relative: String, val fd: FileDescriptor, val dir: Boolean,
        val file: File = path(relative)) {
        val id = identity(Os.fstat(fd)).also { check(it.first > 0L && it.second > 0L) }
        private var fixed: Pair<Long, String>? = null
        fun freeze() {
            val st = Os.fstat(fd)
            fixed = st.st_size to "${st.st_ctim.tv_sec}.${st.st_ctim.tv_nsec}"
        }
        fun verify() {
            val f = file
            check(f.absoluteFile == f.canonicalFile)
            for (st in listOf(Os.fstat(fd), Os.lstat(f.path))) {
                check(identity(st) == id)
                fixed?.let {
                    check(it == (st.st_size to "${st.st_ctim.tv_sec}.${st.st_ctim.tv_nsec}"))
                }
                if (dir) check(OsConstants.S_ISDIR(st.st_mode) && st.st_nlink > 0L)
                else check(OsConstants.S_ISREG(st.st_mode) && st.st_nlink == 1L)
            }
        }
        fun removed() {
            val st = Os.fstat(fd)
            check(identity(st) == id && st.st_nlink == 0L)
            check(if (dir) OsConstants.S_ISDIR(st.st_mode) else OsConstants.S_ISREG(st.st_mode))
            check(Files.notExists(file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
        }
        fun read(): ByteArray {
            check(!dir)
            verify()
            val n = Os.fstat(fd).st_size
            check(n in 1L..4_194_304L)
            val data = ByteArray(n.toInt())
            var used = 0
            while (used < data.size) {
                budget()
                val got = Os.pread(fd, data, used, data.size - used, used.toLong())
                check(got > 0)
                used += got
            }
            check(Os.fstat(fd).st_size == n)
            verify()
            return data
        }
    }

    private fun openPin(s: String, f: File, dir: Boolean, create: Boolean): Pin {
        budget()
        check(f.absoluteFile == f.canonicalFile)
        val before = if (create) null else Os.lstat(f.path).also {
            check(if (dir) OsConstants.S_ISDIR(it.st_mode) else OsConstants.S_ISREG(it.st_mode))
        }
        val mode = if (create) OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_RDWR
            else OsConstants.O_RDONLY
        val fd = Os.open(f.path, mode or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK or OsConstants.O_CLOEXEC, 384)
        try {
            val p = Pin(s, fd, dir, f)
            p.verify()
            if (before != null) check(identity(before) == p.id)
            check(p.id != anchor?.id && pins.values.none { it.id == p.id })
            budget()
            return p
        } catch (t: Throwable) {
            record(t)
            try { Os.close(fd) } catch (close: Throwable) { record(close) }
            throw t
        }
    }

    private fun pin(s: String, dir: Boolean = false, create: ByteArray? = null): Pin {
        budget()
        check(!pins.containsKey(s) && (!dir || create == null))
        val p = openPin(s, path(s), dir, create != null)
        pins[s] = p
        val fd = p.fd
        if (create != null) {
            var pos = 0
            while (pos < create.size) {
                budget()
                val n = Os.write(fd, create, pos, create.size - pos)
                check(n > 0)
                pos += n
            }
            Os.fsync(fd)
            assertArrayEquals(create, p.read())
        }
        if (!dir && s != output) p.freeze()
        return p
    }

    private fun setup() {
        phase = "exclusive empty tree"
        val parent = ui.activity.noBackupFilesDir.canonicalFile
        anchor = openPin("parent", parent, dir = true, create = false)
        root = File(parent, "split-$tag")
        for (s in directories) {
            checkNotNull(anchor).verify()
            budget()
            Files.createDirectory(path(s).toPath())
            pin(s, dir = true)
        }
        for ((label, color) in colors) {
            val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            val bytes = try {
                bitmap.eraseColor(color)
                ByteArrayOutputStream().also { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                    .toByteArray()
            } finally {
                bitmap.recycle()
            }
            val s = "data/$label.png"
            pin(s, create = bytes)
            originals[s] = bytes
            paths[uri(s)] = s
        }
        pin(output, create = sentinel)
        paths[uri(output)] = output
        inventory()
    }

    private fun inventory() {
        budget()
        checkNotNull(anchor).verify()
        val entries = pins.keys.toSet()
        pins.values.forEach { it.verify() }
        for (dir in directories) {
            val children = checkNotNull(path(dir).list()).toSet()
            val expected = entries.filter {
                it.isNotEmpty() && it.substringBeforeLast('/', "") == dir
            }.map { it.substringAfterLast('/') }.toSet()
            assertEquals("Direct inventory at $dir", expected, children)
        }
        originals.forEach { (s, bytes) -> assertArrayEquals(bytes, pins.getValue(s).read()) }
        if (::publishedBytes.isInitialized) {
            assertArrayEquals(publishedBytes, pins.getValue(project).read())
            assertArrayEquals(saved.id.toByteArray(), pins.getValue(sidecar).read())
        }
        assertArrayEquals(if (::delivered.isInitialized) delivered else sentinel, pins.getValue(output).read())
    }

    private fun closePins() {
        var first: Throwable? = null
        for (pin in pins.values.toList() + listOfNotNull(anchor)) try {
            Os.close(pin.fd)
        } catch (t: Throwable) {
            first?.addSuppressed(t) ?: run { first = t }
        }
        first?.let { throw it }
    }

    private fun clean() {
        val parent = checkNotNull(anchor)
        val reserved = File(parent.file, "split-$tag")
        val order = listOf(draft, project, sidecar, output) + originals.keys + directories.asReversed()
        val owned = pins.toMap()
        check(order.size == order.toSet().size && owned.keys == order.toSet())
        check(owned.keys.all { owned.getValue(it).relative == it })
        check((owned.values + parent).map { it.id }.distinct().size == owned.size + 1)
        fun remaining(cut: Int) {
            budget()
            requireRetired()
            ports.closed()
            check(parent.dir && root == reserved && root.absoluteFile == root.canonicalFile)
            parent.verify()
            check(pins.toMap() == owned)
            val present = order.drop(cut).toSet()
            for ((i, s) in order.withIndex()) {
                budget()
                val pin = owned.getValue(s)
                check(pin.file == path(s) && pin.dir == (s in directories))
                if (i < cut) {
                    pin.removed()
                    continue
                }
                pin.verify()
                if (pin.dir) {
                    val children = present.filter { it.isNotEmpty() && it.substringBeforeLast('/', "") == s }
                        .map { it.substringAfterLast('/') }.toSet()
                    assertEquals("Remaining at $s", children, checkNotNull(pin.file.list()).toSet())
                } else {
                    val expected = when (s) {
                        draft -> lastRoot
                        project -> publishedBytes
                        sidecar -> saved.id.toByteArray()
                        output -> delivered
                        else -> originals.getValue(s)
                    }
                    assertArrayEquals(expected, pin.read())
                }
                pin.verify()
            }
            parent.verify()
            budget()
        }
        inventory()
        remaining(0)
        for ((i, s) in order.withIndex()) {
            phase = "cleanup before removal index=$i"
            val pin = owned.getValue(s)
            if (pin.dir) check(checkNotNull(pin.file.list()).isEmpty())
            if (s.isNotEmpty()) owned.getValue(s.substringBeforeLast('/', "")).verify()
            else parent.verify()
            pin.verify()
            budget()
            Files.delete(pin.file.toPath())
            phase = "cleanup returned removal index=$i"
            budget()
            remaining(i + 1)
        }
        budget()
    }

    // Private, unregistered resolver. No MediaStore, exported authority or persisted grants.
    private inner class Ports : ContentProvider() {
        private val descriptors = mutableListOf<FileDescriptor>()
        private val reads = mutableListOf<String>()
        private var writer: FileDescriptor? = null
        private var writeCount = 0
        private var readbacks = 0
        private var approved: JSONObject? = null
        private var staged: ByteArray? = null

        override fun onCreate() = supplied { true }
        override fun getType(uri: Uri) = supplied { if (paths.getValue(uri) == output) "image/gif" else "image/png" }
        override fun canonicalize(uri: Uri) = supplied { uri.also { paths.getValue(it) } }
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?): Cursor = supplied { error("Unexpected query") }
        override fun insert(uri: Uri, values: ContentValues?): Uri = supplied { error("Unexpected insert") }
        override fun update(uri: Uri, values: ContentValues?, selection: String?,
            selectionArgs: Array<out String>?): Int = supplied { error("Unexpected update") }
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
            supplied { error("Unexpected delete") }

        @Synchronized fun allow(request: JSONObject) {
            check(approved == null && writer == null)
            approved = request
            reads.clear()
        }

        private fun checkRequest(expected: String): String {
            val request = checkNotNull(approved)
            val active = JSONObject(bounded(journal).decodeToString())
            assertEquals(expected, active.getString("phase"))
            assertEquals(uri(output).toString(), active.getString("destination"))
            for (k in listOf("id", "recipe", "nativeOwnerId", "workspace", "mime", "filename")) {
                assertEquals(k, request.get(k), active.get(k))
            }
            return active.getString("id")
        }

        @Synchronized override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            try {
                budget()
                val s = paths.getValue(uri)
                val pin = pins.getValue(s)
                pin.verify()
                if (s != output) {
                    check(mode == "r")
                    reads += s
                } else if (mode == "rw") {
                    check(writeCount == 0 && writer == null)
                    val id = checkRequest("PREPARING")
                    assertArrayEquals(sentinel, pin.read())
                    check(reads.containsAll(originals.keys))
                    staged = bounded("cache/gz-gif-export/$id.gif")
                } else {
                    check(mode == "r" && approved != null)
                    writer?.let {
                        check(!it.valid())
                        checkRequest("COPYING")
                        assertArrayEquals(checkNotNull(staged), pin.read())
                        readbacks++
                    }
                }
                val pfd = ParcelFileDescriptor.open(path(s), if (mode == "rw")
                    ParcelFileDescriptor.MODE_READ_WRITE else ParcelFileDescriptor.MODE_READ_ONLY)
                try {
                    val fd = pfd.fileDescriptor
                    check(identity(Os.fstat(fd)) == pin.id)
                    descriptors += fd
                    if (mode == "rw") {
                        writer = fd
                        writeCount++
                    }
                    budget()
                    return pfd
                } catch (t: Throwable) {
                    record(t)
                    try { pfd.close() } catch (closing: Throwable) { record(closing) }
                    throw t
                }
            } catch (t: Throwable) {
                record(t)
                if (t is InterruptedException) Thread.currentThread().interrupt()
                throw t
            }
        }

        @Synchronized fun closed() {
            requireState("descriptors present", descriptors.isNotEmpty())
            requireState("all descriptors closed", descriptors.none { it.valid() })
        }

        @Synchronized fun delivery(): ByteArray {
            closed()
            check(writeCount == 1 && readbacks == 1 && !checkNotNull(writer).valid())
            return checkNotNull(staged)
        }
    }

    private fun bounded(s: String): ByteArray {
        budget()
        val f = path(s)
        val stat = Os.lstat(f.path)
        check(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink == 1L && stat.st_size in 1L..4_194_304L)
        return f.inputStream().use { input ->
            check(identity(Os.fstat(input.fd)) == identity(stat))
            val bytes = ByteArray(stat.st_size.toInt())
            java.io.DataInputStream(input).readFully(bytes)
            check(input.read() == -1 && identity(Os.lstat(f.path)) == identity(stat))
            bytes
        }
    }

    private inner class Picker(private val ready: () -> Boolean) : ActivityResultRegistryOwner {
        @Volatile var code: Int? = null
        @Volatile var sent = false
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                input: I, options: ActivityOptionsCompat?) {
                supplied {
                    check(ready() && retired == 1 && code == null && !sent)
                    val intent = input as Intent
                    check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/gif")
                    check(intent.hasCategory(Intent.CATEGORY_OPENABLE))
                    check(intent.getStringExtra(Intent.EXTRA_TITLE) == "GZEditorPro_Animation.gif")
                    code = requestCode
                    Unit
                }
            }
        }
        fun deliver() = supplied {
            check(ready() && !sent && retired == 1)
            sent = true
            check(activityResultRegistry.dispatchResult(checkNotNull(code), Activity.RESULT_OK,
                Intent().setData(uri(output))))
        }
    }

    private inner class Mount(initial: GifDocument) {
        val ordinal = started + 1
        val owner = GifDocumentIdentity(entryDocument = initial)
        val picker = Picker { canReceive() }
        val documents = mutableListOf<GifDocument>()
        val sessions = mutableListOf<GifWorkspaceSession>()
        private var doc by mutableStateOf(initial)
        private var session by mutableStateOf(GifWorkspaceSession(route = GifWorkspaceRoute.PHOTOS,
            identity = owner, identities = mapOf(owner.ownerId to owner), offerExportRecoveryOnEntry = false))
        private val family = Job()
        private val context = ui.runOnUiThread { AndroidUiDispatcher.Main } + family + CoroutineExceptionHandler { _, t -> record(t) }
        private val engine = Recomposer(context)
        private lateinit var runner: Job
        private lateinit var view: ComposeView
        @Volatile private var witness: Job? = null
        @Volatile private var disposed = false
        @Volatile private var exited = false

        private fun canReceive() = started == 2 && !disposed && !exited && witness?.isActive == true

        fun start() {
            started++
            ui.runOnUiThread {
                val activity = ui.activity
                val local = object : ContextWrapper(activity) {
                    private val port = ContentResolver.wrap(ports)
                    override fun getApplicationContext(): Context = this
                    override fun getFilesDir() = path("files")
                    override fun getCacheDir() = path("cache")
                    override fun getContentResolver(): ContentResolver = port
                }
                runner = CoroutineScope(context).launch(start = CoroutineStart.UNDISPATCHED) {
                    engine.runRecomposeAndApplyChanges()
                }
                view = ComposeView(activity)
                view.setParentCompositionContext(engine)
                view.setContent {
                    LaunchedEffect(Unit) {
                        check(witness == null)
                        witness = currentCoroutineContext().job
                        try { awaitCancellation() } finally { exited = true }
                    }
                    DisposableEffect(Unit) { onDispose { disposed = true } }
                    CompositionLocalProvider(LocalContext provides local,
                        LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme {
                            GifMakerScreenContent(document = doc, onDocument = { next ->
                                supplied {
                                    check(!disposed)
                                    documents.add(next)
                                    doc = next
                                }
                            }, onBack = { supplied { error("Unexpected departure") } },
                                onSwitch = { supplied { error("Unexpected workspace switch") } },
                                session = session, onSession = { next ->
                                    supplied {
                                        check(!disposed)
                                        if (retired == 0) {
                                            check(sessions.isEmpty() && next.savedName == name)
                                            pin(project)
                                            pin(sidecar)
                                        }
                                        sessions.add(next)
                                        session = next
                                    }
                                })
                        }
                    }
                }
                activity.setContentView(view)
            }
            await("mounted effect owner=$ordinal") { log -> log.test("witness active", true, witness?.isActive) }
            fun contains(job: Job): Boolean = job === witness || job.children.any { contains(it) }
            requireState("family contains witness", contains(family))
            requireState("runner active", runner.isActive)
            requireState("disposed", disposed, false)
            requireState("exited", exited, false)
        }

        // Both native observations precede the first publication on this owner.
        fun verifySplitHost(host: View, seed: GifDocument) {
            assertEquals("Split producer", listOf(1, 0, 0), listOf(started, retired, drained))
            assertEquals("Split disposal", listOf(false, false), listOf(disposed, exited))
            assertEquals("Split jobs", listOf(true, true, true),
                listOf(family.isActive, runner.isActive, witness?.isActive))
            check(host.parent === view) { "Wrong Split composition parent" }
            assertTrue("Split composition", view.hasComposition)
            assertTrue("Split mount attached", view.isAttachedToWindow)
            check(doc === seed && session.identity === owner && documents.isEmpty() && sessions.isEmpty())
        }

        fun retire() {
            val joinedBy = minOf(until + 10_000, now() + 10_000)
            val previous = phase
            var done = "none"
            fun step(operation: String) {
                phase = "retire owner=$ordinal $operation"
                retirement = "$phase limit=$joinedBy last=$done after=$previous"
            }
            var interrupted = false
            var proven = true
            fun failed(t: Throwable, observation: String) {
                proven = false
                if (t is InterruptedException) interrupted = true
                record(t)
                t.addSuppressed(IllegalStateException("Retirement failed $retirement $observation"))
            }
            // Signal checks are observations. A pre-call signal does not skip the body.
            fun signals(site: String, body: String) {
                val at = "site=$site body=$body"
                if (Thread.interrupted()) failed(InterruptedException("Editor retirement"),
                    "$at worker interrupted expected=false actual=true")
                if (supervisor?.isInterrupted == true) failed(InterruptedException("Supervisor stopped"),
                    "$at supervisor interrupted expected=false actual=true")
                var actual = "abandoned"
                if (abandon || now().also { actual = it.toString() } >= joinedBy)
                    failed(AssertionError("Late editor retirement expected<$joinedBy actual=$actual"),
                        "$at " + if (actual == "abandoned") "abandoned expected=false actual=true"
                        else "time expected<$joinedBy actual=$actual")
            }
            fun guard(operation: String, body: () -> Unit) {
                step(operation)
                signals("before", "not-yet-entered")
                val outcome = try {
                    body()
                    done = operation
                    "returned"
                } catch (t: ComposeTimeoutException) {
                    failed(t, "site=body operation=$operation expected=returned actual=threw origin=unknown")
                    "threw"
                } catch (t: Throwable) {
                    failed(t, "site=body operation=$operation expected=returned actual=threw origin=unknown")
                    "threw"
                }
                step(operation)
                signals("after", outcome)
            }
            guard("dispose composition") {
                ui.runOnUiThread {
                    if (::view.isInitialized) {
                        try { view.disposeComposition() } catch (t: Throwable) {
                            record(t)
                            throw t
                        } finally {
                            try { (view.parent as? ViewGroup)?.removeView(view) } catch (t: Throwable) {
                                record(t)
                                throw t
                            }
                        }
                    }
                }
            }
            guard("cancel engine") { engine.cancel() }
            guard("cancel family") { family.cancel() }
            guard("join and verify") {
                runBlocking {
                    val left = joinedBy - now()
                    check(left > 0) { "Join remaining expected>0 actual=$left" }
                    withTimeout(left) {
                        step("engine.join")
                        engine.join()
                        done = "engine.join"
                        step("family.join")
                        family.join()
                        done = "family.join"
                        step("await timeout scope return")
                    }
                    step("await runBlocking return")
                }
                step("completion checks")
                now().let { check(it < joinedBy) { "Join return expected<$joinedBy actual=$it" } }
                requireState("family completed", family.isCompleted)
                requireState("no children", family.children.none())
                requireState("runner completed", runner.isCompleted)
                requireState("witness completed", checkNotNull(witness) {
                    "Witness present expected=true actual=false"
                }.isCompleted)
                requireState("disposed", disposed)
                requireState("effect exited", exited)
                done = "completion checks"
                step("verify detachment")
                var detail = "detachment not sampled"
                check(ui.runOnUiThread {
                    !view.isAttachedToWindow.also { detail = "attached expected=false actual=$it" } &&
                        !view.hasComposition.also { detail = "composition expected=false actual=$it" } &&
                        (view.parent == null).also { detail = "no parent expected=true actual=$it" }
                }) { detail }
                now().let { check(it < joinedBy) { "Detach return expected<$joinedBy actual=$it" } }
                done = "verify detachment"
                step("verify descriptors")
                ports.closed()
            }
            step("final signals")
            signals("final", "no-call")
            step("final checks")
            if (interrupted) Thread.currentThread().interrupt()
            if (proven) drained++
            active(joinedBy)
            requireState("retirement proven", proven)
            requireCount("drained vs started", drained, started)
            requireCount("next retirement vs started", retired + 1, started)
            active(joinedBy)
            retired++
            retirement = "retired owner=$ordinal after=$previous"
        }

        fun observed() = ui.runOnUiThread { documents.toList() }
        fun receipt(): GifWorkspaceSession {
            await("one session receipt owner=$ordinal") { log ->
                log.test("session present", true, ui.runOnUiThread { sessions.isNotEmpty() })
            }
            return ui.runOnUiThread { sessions.single() }
        }
    }

    private fun mounted(m: Mount, work: () -> Unit) {
        try {
            m.start()
            work()
            budget()
        } catch (t: Throwable) {
            record(t)
            if (t is InterruptedException) Thread.currentThread().interrupt()
        } finally {
            try { m.retire() } catch (t: Throwable) {
                if (t is InterruptedException) Thread.currentThread().interrupt()
                throw record(t)
            }
        }
        budget()
    }

    private fun visible(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        await(matcher.description) { log ->
            val nodes = ui.onAllNodes(matcher).fetchSemanticsNodes()
            val size = nodes.size
            check(size <= 1) { "Ambiguous ${matcher.description} expected<=1 actual=$size" }
            log.test("node count", 1, nodes.size)
        }
        return ui.onNode(matcher)
    }

    private fun reveal(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        val target = visible(matcher)
        target.performScrollTo()
        await("visible ${matcher.description}") { log -> log.test("displayed", true, target.isDisplayed()) }
        return target.assertIsDisplayed()
    }

    private fun chip(text: String) = reveal(hasText(text) and hasClickAction())
    private fun press(label: String) {
        budget()
        chip(label).assertIsEnabled().performClick()
    }

    private fun chosen(n: Int, hold: Int) {
        await("selection $n") { log ->
            val count = ui.onAllNodes(hasText("Photo $n") and isSelected()).fetchSemanticsNodes().size
            log.test("selected node count", 1, count)
        }
        chip("Photo $n").assertIsSelected()
        press("Timing")
        reveal(hasText("Photo $n hold: $hold ms"))
        press("Photos")
        chip("Photo $n").assertIsSelected()
    }

    private fun preview(expected: Int) {
        val picture = visible(hasContentDescription("Animated GIF frame preview"))
        val play = visible(hasText("▶ Play"))
        var sample = 0
        await("rendered preview expected=$expected") { log ->
            val frame = picture.fetchSemanticsNode().boundsInRoot
            val top = ui.onNodeWithTag("workspace-header").fetchSemanticsNode().boundsInRoot.bottom
            val bottom = play.fetchSemanticsNode().boundsInRoot.top
            val safeTop = maxOf(top, frame.center.y - frame.width * .45f)
            val safeEnd = minOf(bottom, frame.center.y + frame.width * .45f)
            check(safeEnd > safeTop + 4) { "Preview bottom expected>${safeTop + 4} actual=$safeEnd" }
            val image = picture.captureToImage().asAndroidBitmap()
            val y = ((safeTop + safeEnd) / 2 - frame.top).roundToInt()
            sample = image.getPixel(image.width / 2, y)
            log.test("pixel", expected, sample)
        }
        assertEquals(expected, sample)
    }

    private fun command(id: String) {
        budget()
        ui.onNodeWithTag("workspace-options").assertIsEnabled().performClick()
        reveal(hasTestTag("workspace-command-$id")).assertIsEnabled().performClick()
    }

    private fun history(undo: Boolean, redo: Boolean) {
        for ((label, expected) in listOf("Undo" to undo, "Redo" to redo)) {
            val control = visible(hasContentDescription(label)).assertIsDisplayed()
            if (expected) control.assertIsEnabled() else control.assertIsNotEnabled()
        }
    }

    private fun step(label: String) {
        budget()
        ui.onNodeWithContentDescription(label).assertIsEnabled().performClick()
    }

    private fun sequence(m: Mount, vararg expected: GifDocument) {
        await("document publication ${expected.size} owner=${m.ordinal}") { log ->
            val count = m.observed().size
            log.test("documents", ">=${expected.size}", count, count >= expected.size)
        }
        assertEquals(expected.toList(), m.observed())
    }

    private data class Contact(
        val text: String, val enabled: Boolean,
        val id: Int, val layout: LayoutInfo, val click: () -> Boolean,
        val textId: Int, val textLayout: LayoutInfo,
        val visual: Rect, val caption: Rect, val touch: Rect, val screen: ScreenRect
    )

    private data class Surface(val id: Int, val layout: LayoutInfo, val box: Rect)
    private data class PreviewSurface(val surface: Surface, val touch: Rect, val show: () -> Boolean)

    private data class Strip(
        val root: ViewRootForTest, val host: View, val minPx: Int,
        val row: LayoutInfo, val deck: LayoutInfo, val rowBox: Rect, val deckBox: Rect,
        val selection: Surface, val history: List<Surface>, val preview: PreviewSurface,
        val buttons: List<Contact>
    ) {
        fun requireSame(other: Strip) {
            check(root === other.root) { "Split root changed" }
            check(host === other.host) { "Split host changed" }
            check(row === other.row) { "Split row changed" }
            check(deck === other.deck) { "Split deck changed" }
            check(selection.layout === other.selection.layout) { "Selection layout expected=same actual=changed" }
            check(history.zip(other.history).all { (a, b) -> a.layout === b.layout }) {
                "History layouts expected=same actual=changed"
            }
            check(preview.surface.layout === other.preview.surface.layout) { "Preview layout expected=same actual=changed" }
            check(preview.show === other.preview.show) { "Preview action expected=same actual=changed" }
            for ((a, b) in buttons.zip(other.buttons)) {
                check(a.layout === b.layout) { "${a.text} receiver expected=same actual=changed" }
                check(a.textLayout === b.textLayout) { "${a.text} caption expected=same actual=changed" }
                check(a.click === b.click) { "${a.text} command expected=same actual=changed" }
                check(a == b) {
                    "${a.text} expected=${a.id}/${a.textId}/${a.enabled}/${a.visual}/${a.caption}/${a.touch}/${a.screen} " +
                        "actual=${b.id}/${b.textId}/${b.enabled}/${b.visual}/${b.caption}/${b.touch}/${b.screen}"
                }
            }
            check(this == other) {
                "Strip expected=$minPx/$rowBox/$deckBox/${selection.id}/${selection.box}/${preview.touch} " +
                    "history=${history.map { it.id to it.box }} preview=${preview.surface.id}/${preview.surface.box} " +
                    "actual=${other.minPx}/${other.rowBox}/${other.deckBox}/${other.selection.id}/" +
                    "${other.selection.box}/${other.preview.touch} history=${other.history.map { it.id to it.box }} " +
                    "preview=${other.preview.surface.id}/${other.preview.surface.box}"
            }
        }
    }

    private fun Rect.covers(r: Rect) =
        !isEmpty && !r.isEmpty && left <= r.left && top <= r.top && right >= r.right && bottom >= r.bottom

    // One Main-side read of the actual root, scroll viewports, button layouts and touch bounds.
    private fun strip(
        mount: Mount, seed: GifDocument, target: SemanticsNodeInteraction, enabled: Boolean,
        owner: NativeWorkspaceControlWindow
    ): Strip {
        budget()
        val fetched = target.assertIsDisplayed().fetchSemanticsNode()
        return ui.runOnUiThread {
            val root = checkNotNull(fetched.root as? ViewRootForTest)
            val host = root.view
            val decor = owner.decor
            mount.verifySplitHost(host, seed)
            check(host.rootView === decor) { "Split decor changed" }
            check(host.windowToken === checkNotNull(owner.token)) { "Split token changed" }
            check(host.isAttachedToWindow && host.hasWindowFocus() && host.isShown)
            check(root.isLifecycleInResumedState && !root.hasPendingMeasureOrLayout)
            val density = root.density.density
            check(density.isFinite() && density > 0f && density == host.resources.displayMetrics.density)
            val minimum = density * 48f
            val loc = IntArray(2).also { host.getLocationOnScreen(it) }
            val local = IntArray(2).also { host.getLocationInWindow(it) }
            check(loc[0] - local[0] == owner.x && loc[1] - local[1] == owner.y)
            val origin = Offset(loc[0].toFloat(), loc[1].toFloat())
            val window = Offset(local[0].toFloat(), local[1].toFloat())
            val viewport = ScreenRect()
            check(host.getLocalVisibleRect(viewport))
            val viewBox = Rect(viewport.left.toFloat(), viewport.top.toFloat(),
                viewport.right.toFloat(), viewport.bottom.toFloat())
            val raw = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
            val merged = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
            val rootBox = root.semanticsOwner.rootSemanticsNode.boundsInRoot
            val selected = if (enabled) 3 else 1
            fun SemanticsNode.names() = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
            val selection = merged.single {
                it.config.getOrNull(SemanticsProperties.Selected) == true && it.names().any { s -> s.startsWith("Photo ") }
            }
            check(selection.names() == listOf("Photo $selected") &&
                !selection.config.contains(SemanticsProperties.Disabled))
            val receiver = raw.single { it.id == fetched.id }
            check(receiver.layoutInfo === fetched.layoutInfo)
            check(receiver.boundsInWindow == fetched.boundsInWindow)
            fun parents(n: SemanticsNode) = generateSequence(n.parent) { it.parent }
            val row = parents(receiver).first { it.config.contains(SemanticsProperties.HorizontalScrollAxisRange) }
            val deck = parents(row).first { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }
            val rowBox = row.boundsInRoot
            val deckBox = deck.boundsInRoot
            val coordinates = receiver.layoutInfo.coordinates.findRootCoordinates()
            fun visual(node: SemanticsNode): Rect {
                check(node.root === root) { "Wrong root id=${node.id}" }
                check(node.layoutInfo.coordinates.isAttached) { "Detached id=${node.id}" }
                check(node.layoutInfo.isPlaced) { "Unplaced id=${node.id}" }
                val p = node.positionInRoot
                val measured = Rect(p.x, p.y, p.x + node.size.width, p.y + node.size.height)
                check(!measured.isEmpty) { "Expected nonempty visual actual=$measured" }
                val clipped = node.boundsInRoot
                check(measured == clipped) { "Root bounds expected=$measured actual=$clipped" }
                val inWindow = node.boundsInWindow
                check(inWindow == measured.translate(window)) {
                    "Window bounds expected=${measured.translate(window)} actual=$inWindow"
                }
                val onScreen = node.positionOnScreen
                check(onScreen == p + origin) { "Screen position expected=${p + origin} actual=$onScreen" }
                return measured
            }
            val history = listOf("Undo", "Redo").map { label ->
                val h = merged.single { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf(label) }
                check(h.config.contains(SemanticsProperties.Disabled)) { "$label became available" }
                Surface(h.id, h.layoutInfo, visual(h))
            }
            // The image has its own tap detector and a show-controls command. Its semantics
            // rectangle crosses the deck. This records that overlap, not pointer routing.
            val image = raw.single {
                it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("Animated GIF frame preview")
            }
            val show = checkNotNull(image.config.getOrNull(SemanticsActions.CustomActions)).single()
            check(show.label == "Show editing controls" && !image.config.contains(SemanticsActions.OnClick) &&
                !image.config.contains(SemanticsActions.OnLongClick) &&
                !image.config.contains(SemanticsProperties.Disabled))
            check(raw.single { node -> node.config.getOrNull(SemanticsActions.CustomActions)
                .orEmpty().any { it.label == show.label } }.id == image.id)
            val preview = PreviewSurface(Surface(image.id, image.layoutInfo, visual(image)),
                image.touchBoundsInRoot, show.action)
            fun SemanticsNode.activates() = config.contains(SemanticsActions.OnClick) ||
                config.contains(SemanticsActions.OnLongClick) || config.contains(SemanticsActions.CustomActions)
            val names = listOf("Duplicate photo", "Split hold", "Set trim start")
            val contacts = names.mapIndexed { i, text ->
                val button = merged.single { text in it.names() }
                val action = raw.single { it.id == button.id }
                val caption = raw.single { text in it.names() ||
                    text in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
                check(text !in caption.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty())
                val on = i != 1 || enabled
                check(button.names() == listOf(text) && caption.names() == listOf(text))
                check(action.id != image.id && action.layoutInfo !== image.layoutInfo)
                check(!action.config.contains(SemanticsActions.OnLongClick) &&
                    !action.config.contains(SemanticsActions.CustomActions) && !caption.activates())
                check(action.layoutInfo === button.layoutInfo && (i != 1 || action.id == receiver.id))
                check(action.config.getOrNull(SemanticsProperties.Role) == Role.Button)
                check(action.config.contains(SemanticsProperties.Disabled) == !on)
                val click = checkNotNull(action.config.getOrNull(SemanticsActions.OnClick)?.action)
                check(parents(caption).first { it.config.contains(SemanticsActions.OnClick) }.id == action.id)
                check(parents(action).first { it.config.contains(SemanticsProperties.HorizontalScrollAxisRange) }.id == row.id)
                val box = visual(action)
                val ink = visual(caption)
                check(box.covers(ink)) { "$text caption expected inside=$box actual=$ink" }
                val hit = action.touchBoundsInRoot
                val dx = maxOf(0f, (minimum - box.width) / 2f)
                val dy = maxOf(0f, (minimum - box.height) / 2f)
                val full = Rect(box.left - dx, box.top - dy, box.right + dx, box.bottom + dy)
                check(hit == full) { "$text visual=$box full target=$full measured=$hit" }
                val mergedHit = button.touchBoundsInRoot
                check(hit == mergedHit) { "$text merged target expected=$hit actual=$mergedHit" }
                check(hit.covers(box)) { "$text visual expected inside=$hit actual=$box" }
                check(listOf(rootBox, viewBox, rowBox, deckBox).all { it.covers(hit) }) {
                    "$text touch=$hit outside root=$rootBox view=$viewBox row=$rowBox deck=$deckBox"
                }
                // Accept only an integral translation confirmed at the actual target corners.
                fun project(x: Float, y: Float): Offset {
                    val p = Offset(x.roundToInt().toFloat(), y.roundToInt().toFloat())
                    val corner = coordinates.localToWindow(p)
                    check(corner == p + window) { "$text window expected=${p + window} actual=$corner" }
                    val s = coordinates.localToScreen(p)
                    check(s == p + origin) { "$text screen expected=${p + origin} actual=$s" }
                    return s
                }
                val start = project(hit.left, hit.top)
                val end = project(hit.right, hit.bottom)
                val screen = ScreenRect(start.x.toInt(), start.y.toInt(), end.x.toInt(), end.y.toInt())
                check(screen.width() >= minimum.roundToInt() && screen.height() >= minimum.roundToInt()) {
                    "$text target expected minimum=${minimum.roundToInt()} actual=$screen"
                }
                check(preview.touch.covers(hit)) { "$text target expected inside preview touch=${preview.touch} actual=$hit" }
                check(preview.surface.box.covers(hit)) {
                    "$text target expected inside preview=${preview.surface.box} actual=$hit"
                }
                val lineage = parents(action).map { it.id }.toSet()
                check(image.id !in lineage && parents(image).none { it.id == action.id })
                for (other in raw) {
                    if (other.id == action.id || other.id == caption.id || other.id == image.id) continue
                    if (other.id in lineage && !other.activates()) continue
                    if (other.activates()) {
                        check(other.layoutInfo.isPlaced) { "$text peer placed expected=true actual=false" }
                        check(other.layoutInfo.coordinates.isAttached) {
                            "$text peer attached expected=true actual=false"
                        }
                    }
                    if (!other.layoutInfo.isPlaced || !other.layoutInfo.coordinates.isAttached) continue
                    val peer = other.touchBoundsInRoot
                    check(peer.isEmpty || !hit.overlaps(peer)) {
                        "$text overlap expected=false actual=true hit=$hit peer=${other.id} bounds=$peer"
                    }
                }
                Contact(text, on, action.id, action.layoutInfo, click, caption.id, caption.layoutInfo,
                    box, ink, hit, screen)
            }
            val middle = contacts[1].touch
            val neighbors = raw.filter { it.config.contains(SemanticsActions.OnClick) &&
                it.layoutInfo.isPlaced && it.layoutInfo.coordinates.isAttached &&
                it.touchBoundsInRoot.let { r -> !r.isEmpty && r.top < middle.bottom && r.bottom > middle.top }
            }.sortedBy { it.touchBoundsInRoot.left }.map { it.id }
            val at = neighbors.indexOf(receiver.id)
            check(at > 0 && at + 1 < neighbors.size &&
                neighbors.subList(at - 1, at + 2) == contacts.map { it.id }) {
                "Split neighbors expected=${contacts.map { it.id }} actual=$neighbors index=$at"
            }
            Strip(root, host, minimum.roundToInt(), row.layoutInfo, deck.layoutInfo, rowBox,
                deckBox, Surface(selection.id, selection.layoutInfo, selection.boundsInRoot), history, preview, contacts)
        }.also { budget() }
    }

    private inline fun <T> ownRead(release: () -> Unit, read: () -> T): T {
        var failure: Throwable? = null
        try {
            return read()
        } catch (t: Throwable) {
            failure = t
            throw t
        } finally {
            try { release() } catch (cleanup: Throwable) {
                val prior = failure ?: throw cleanup
                if (prior !== cleanup) prior.addSuppressed(cleanup)
            }
        }
    }

    private data class NativePair(
        val action: AccessibilityNodeInfo, val caption: AccessibilityNodeInfo, val captionBox: ScreenRect
    )

    private data class NativeSample(
        val contacts: List<NativePair>, val image: AccessibilityNodeInfo,
        val imageBox: ScreenRect, val show: Int, val overlaps: List<Boolean>
    )

    @Suppress("DEPRECATION")
    private inner class NativeRead(val root: AccessibilityNodeInfo) : java.io.Closeable {
        private val nodes = mutableListOf(root)
        private val parents = mutableListOf(-1)

        override fun close() {
            var first: Throwable? = null
            for (node in nodes) try { node.recycle() } catch (t: Throwable) {
                val prior = first
                if (prior == null) first = t else if (prior !== t) prior.addSuppressed(t)
            }
            first?.let { throw it }
        }

        private fun AccessibilityNodeInfo.rect() = ScreenRect().also { getBoundsInScreen(it) }
        private fun AccessibilityNodeInfo.named(label: String) =
            text?.toString() == label || contentDescription?.toString() == label
        private fun AccessibilityNodeInfo.offered() = actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }

        private fun AccessibilityNodeInfo.extraActivation() = isLongClickable || actionList.any {
            it.id == AccessibilityNodeInfo.ACTION_LONG_CLICK || it.id ushr 24 == 0x7f
        }

        // The standard predicate single owns traversal and its exception. Forward
        // each step once so a failed read cannot look like normal exhaustion.
        private fun <T> nativeSingle(
            site: String, source: () -> Iterable<T>, matches: (T) -> Boolean
        ): T {
            var step = "source"
            var tested = 0
            var first = -1
            var second = -1
            try {
                val entries = source()
                val forwarded = Iterable<T> {
                    step = "iterator"
                    val cursor = entries.iterator()
                    object : Iterator<T> {
                        override fun hasNext(): Boolean {
                            step = "hasNext"
                            val more = cursor.hasNext()
                            if (!more) step = "exhausted"
                            return more
                        }

                        override fun next(): T {
                            step = "next"
                            return cursor.next()
                        }
                    }
                }
                return forwarded.single {
                    step = "predicate"
                    val hit = matches(it)
                    if (hit) {
                        if (first < 0) first = tested else second = tested
                    }
                    tested++
                    step = "decision"
                    hit
                }
            } catch (t: Throwable) {
                val actual = when {
                    second >= 0 -> ">=2"
                    step == "exhausted" && first < 0 -> "0"
                    else -> "incomplete"
                }
                t.addSuppressed(IllegalStateException(
                    "native $site expected=1 actual=$actual step=$step tested=$tested " +
                        "firstIndex=$first secondIndex=$second"))
                throw t
            }
        }

        fun focused(owner: NativeWorkspaceControlWindow) {
            val current = checkNotNull(root.window) { "No native application window" }
            ownRead({ current.recycle() }) {
                requireCount("native window", current.id, owner.window)
                requireState("native window active", current.isActive)
                requireState("native focus", current.isFocused)
                requireCount("native window type", current.type, AccessibilityWindowInfo.TYPE_APPLICATION)
                requireCount("native root window", root.windowId, owner.window)
                requireState("native root package matches", root.packageName?.toString() == owner.activity.packageName)
            }
        }

        fun read(owner: NativeWorkspaceControlWindow, strip: Strip): NativeSample {
            fun valid(n: AccessibilityNodeInfo) {
                requireCount("native node window", n.windowId, owner.window)
                requireState("native node package matches", n.packageName?.toString() == owner.activity.packageName)
            }
            fun bind(n: AccessibilityNodeInfo, id: Int) {
                val key = "androidx.compose.ui.semantics.id"
                check(key in n.availableExtraData) { "No native semantics key for $id" }
                check(n.refreshWithExtraData(key, Bundle())) { "Native refresh failed id=$id" }
                valid(n)
                requireState("native semantics key present for $id", n.extras.containsKey(key))
                requireCount("native source", n.extras.getInt(key, -1), id)
            }
            check(root.refresh())
            focused(owner)
            var index = 0
            while (index < nodes.size) {
                budget()
                val n = nodes[index]
                valid(n)
                val count = n.childCount
                check(count in 0..(1024 - nodes.size))
                repeat(count) { child ->
                    val item = checkNotNull(n.getChild(child))
                    nodes.add(item)
                    parents.add(index)
                    check(item.refresh()) { "Detached native child" }
                    valid(item)
                }
                index++
            }
            fun chain(i: Int) = generateSequence(i) { parents[it].takeIf { p -> p >= 0 } }
            check(nodes.distinct().size == nodes.size) { "Repeated native node" }
            val imageLabel = "Animated GIF frame preview"
            val image = nativeSingle("preview initial", { nodes }) { it.named(imageLabel) }
            fun showId(sample: String): Int {
                requireState("preview $sample enabled", image.isEnabled)
                requireState("preview $sample visible", image.isVisibleToUser)
                requireState("preview $sample empty", image.rect().isEmpty, false)
                requireState("preview $sample clickable", image.isClickable, false)
                requireState("preview $sample long clickable", image.isLongClickable, false)
                requireState("preview $sample offers click", image.offered(), false)
                requireState("preview $sample no long click", image.actionList.none { it.id == AccessibilityNodeInfo.ACTION_LONG_CLICK })
                val show = nativeSingle("preview $sample action", { image.actionList }) {
                    it.label != null || it.id ushr 24 == 0x7f
                }
                requireState("preview $sample action label matches", show.label?.toString() == "Show editing controls")
                requireState("preview $sample action same owner",
                    nativeSingle("preview $sample action owner", { nodes }) { n ->
                        n.actionList.any { it.label?.toString() == "Show editing controls" }
                    } === image)
                return show.id
            }
            val imageBox = image.rect()
            val show = showId("initial")
            bind(image, strip.preview.surface.id)
            requireState("preview rebound same node",
                nativeSingle("preview rebound", { nodes }) { it.named(imageLabel) } === image)
            val rebound = image.rect()
            check(rebound == imageBox) { "preview rebound expected=$imageBox actual=$rebound" }
            requireCount("preview rebound action", showId("rebound"), show)
            var buttonIndex = -1
            val read = strip.buttons.map { button ->
                buttonIndex++
                val label = nativeSingle("button[$buttonIndex] label", { nodes.indices }) {
                    nodes[it].named(button.text)
                }
                val caption = nodes[label]
                val path = chain(label).toList()
                val hit = nativeSingle("button[$buttonIndex] path", { path }) {
                    val n = nodes[it]
                    n.isClickable || n.offered() || (!n.isEnabled && n.rect() == button.screen)
                }
                val action = nodes[hit]
                check(image !== action && image !== caption && nodes.indexOf(image) !in path)
                fun validate() {
                    requireState("${button.text} extra activation", action.extraActivation(), false)
                    requireState("${button.text} caption activation", caption.extraActivation(), false)
                    requireState("${button.text} visible", action.isVisibleToUser)
                    requireState("${button.text} clickable", action.isClickable)
                    requireState("${button.text} enabled", action.isEnabled, button.enabled)
                    requireState("${button.text} click offered", action.offered(), button.enabled)
                    val actual = action.rect()
                    check(actual == button.screen && actual.width() >= strip.minPx && actual.height() >= strip.minPx) {
                        "${button.text} visual=${button.visual} touch=${button.touch} projected=${button.screen} " +
                            "native=$actual minimum=${strip.minPx}"
                    }
                    check((caption.text?.toString() == button.text) !=
                        (caption.contentDescription?.toString() == button.text))
                    requireState("${button.text} caption visible", caption.isVisibleToUser)
                    requireState("${button.text} caption matches", caption.named(button.text))
                    requireState("${button.text} empty caption", caption.rect().isEmpty, false)
                    val ink = caption.rect()
                    check(actual.contains(ink)) { "${button.text} caption expected inside=$actual actual=$ink" }
                }
                validate()
                val before = caption.rect()
                bind(action, button.id)
                if (label != hit) bind(caption, button.textId) else check(button.id == button.textId)
                validate()
                val refreshed = caption.rect()
                check(refreshed == before) { "${button.text} caption expected=$before actual=$refreshed" }
                for (i in path.dropLast(1)) {
                    val parent = checkNotNull(nodes[i].parent)
                    ownRead({ parent.recycle() }) {
                        valid(parent)
                        check(parent == nodes[parents[i]]) { "Native caption or owner moved" }
                    }
                }
                val reboundLabel = nativeSingle("button[$buttonIndex] rebound label", { nodes.indices }) {
                    nodes[it].named(button.text)
                }
                check(reboundLabel == label) {
                    "button[$buttonIndex] rebound label index expected=$label actual=$reboundLabel"
                }
                for ((i, other) in nodes.withIndex()) {
                    if (other === image || other === action) continue
                    val competing = other.isClickable || other.offered() || other.extraActivation()
                    if (i in path) {
                        requireState("${button.text} native caption or parent $i competes", competing, false)
                        continue
                    }
                    if (!other.isVisibleToUser && !competing) continue
                    if (hit in chain(i)) {
                        requireState("${button.text} owned native action $i competes", competing, false)
                        continue
                    }
                    val expected = button.screen
                    val peer = other.rect()
                    check(!ScreenRect.intersects(expected, peer)) {
                        "${button.text} native overlap expected=false actual=true hit=$expected " +
                            "peer=$i bounds=$peer competing=$competing"
                    }
                }
                NativePair(action, caption, before)
            }
            check(read.map { it.action }.distinct().size == 3)
            check(read.map { it.caption }.distinct().size == 3)
            return NativeSample(read, image, imageBox, show,
                strip.buttons.map { ScreenRect.intersects(imageBox, it.screen) })
        }
    }

    // One bounded setup. A missing initial window may register. Once bound, never reselect a
    // different action or retry a rejected dispatch. Compare fresh full inventories before use.
    @Suppress("DEPRECATION")
    private fun splitAction(mount: Mount, seed: GifDocument, target: SemanticsNodeInteraction, enabled: Boolean) {
        budget()
        val route = "native Split hold owner=${mount.ordinal} enabled=$enabled"
        phase = route
        nativeEvidence = "$route no sample"
        val activity = ui.activity
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.uiAutomation
        val service = checkNotNull(automation.serviceInfo)
        val old = service.flags
        val interactive = old or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        val end = SystemClock.uptimeMillis() + 5_000L
        fun window(prior: NativeWorkspaceControlWindow?): NativeWorkspaceControlWindow {
            check(ui.activity === activity)
            return ui.runOnUiThread {
                val decor = activity.window.decorView
                requireState("finishing", activity.isFinishing, false)
                requireState("destroyed", activity.isDestroyed, false)
                requireState("decor attached", decor.isAttachedToWindow)
                requireState("decor focused", decor.hasWindowFocus())
                requireState("decor shown", decor.isShown)
                val token = checkNotNull(decor.windowToken)
                val s = IntArray(2).also { decor.getLocationOnScreen(it) }
                val w = IntArray(2).also { decor.getLocationInWindow(it) }
                val node = checkNotNull(decor.createAccessibilityNodeInfo())
                val id = ownRead({ node.recycle() }) { node.windowId }
                val sample = NativeWorkspaceControlWindow(activity, decor, id, s[0] - w[0], s[1] - w[1], token)
                if (prior != null) {
                    requireState("same decor", prior.decor === decor)
                    requireState("same token", prior.token === token)
                    requireCount("window x", sample.x, prior.x)
                    requireCount("window y", sample.y, prior.y)
                    check(prior.window < 0 || prior.window == id) {
                        "Split window expected=${prior.window} actual=$id"
                    }
                }
                sample
            }
        }
        var failure: Throwable? = null
        fun onTime() {
            budget()
            SystemClock.uptimeMillis().let {
                check(it < end) { "Native Split observation expired expected<$end actual=$it" }
            }
        }
        try {
            if (interactive != old) {
                service.flags = interactive
                automation.serviceInfo = service
            }
            phase = "$route initial window"
            var bound = window(null)
            phase = "$route initial geometry"
            val frame = strip(mount, seed, target, enabled, bound)
            var first: String? = null
            var last = "no sample"
            var count = 0
            var tick = 0L
            fun nativeStep(step: String) {
                phase = "$route $step"
                nativeEvidence = "$phase completedRoots=$count first=$first latestRefusal=$last limit=$end loopTick=$tick"
            }
            while (SystemClock.uptimeMillis().also { tick = it } < end) {
                nativeStep("before root sample ${count + 1}")
                budget()
                nativeStep("window sample ${count + 1} incomplete")
                val owner = window(bound)
                nativeStep("root sample ${count + 1} incomplete")
                val root = if (owner.window < 0) null else {
                    bound = owner
                    automation.rootInActiveWindow
                }
                count++
                if (root == null) {
                    last = if (owner.window < 0) "#$count window expected>=0 actual=${owner.window}"
                        else "#$count window=${owner.window} active root expected=present actual=null"
                    if (first == null) first = last
                    nativeStep("root refused")
                    SystemClock.sleep(32)
                    continue
                }
                NativeRead(root).use { before ->
                    nativeStep("root present window=${owner.window} before geometry")
                    frame.requireSame(strip(mount, seed, target, enabled, owner))
                    nativeStep("first native read")
                    val contacts = before.read(owner, frame)
                    nativeStep("first geometry return")
                    frame.requireSame(strip(mount, seed, target, enabled, owner))
                    window(owner)
                    onTime()
                    nativeStep("second root")
                    val next = if (enabled) checkNotNull(automation.rootInActiveWindow) {
                        "Enabled second root expected=present actual=null"
                    } else {
                        var acquired: AccessibilityNodeInfo? = null
                        try {
                            await("$route disabled second root") { log ->
                                log.observe("second root present", true) {
                                    acquired = automation.rootInActiveWindow
                                    acquired != null
                                }
                            }
                            checkNotNull(acquired)
                        } catch (t: Throwable) {
                            try { acquired?.recycle() } catch (cleanup: Throwable) {
                                if (cleanup !== t) t.addSuppressed(cleanup)
                            }
                            throw t
                        }
                    }
                    NativeRead(next).use { after ->
                        nativeStep("compare second root")
                        requireState("same native root", before.root == after.root)
                        nativeStep("refreshed native read")
                        val refreshed = after.read(owner, frame)
                        check(contacts == refreshed) {
                            fun firstDifference(): String {
                                val a = contacts.contacts
                                val b = refreshed.contacts
                                if (a.size != b.size) return "contacts.size expected=${a.size} actual=${b.size}"
                                for (i in a.indices) {
                                    val first = a[i]
                                    val other = b[i]
                                    if (first.action != other.action) return "contacts[$i].action expected=same actual=different"
                                    if (first.caption != other.caption) return "contacts[$i].caption expected=same actual=different"
                                    if (first.captionBox != other.captionBox) return "contacts[$i].captionBox expected=${first.captionBox} actual=${other.captionBox}"
                                }
                                if (contacts.image != refreshed.image) return "image expected=same actual=different"
                                if (contacts.imageBox != refreshed.imageBox) return "imageBox expected=${contacts.imageBox} actual=${refreshed.imageBox}"
                                if (contacts.show != refreshed.show) return "show expected=${contacts.show} actual=${refreshed.show}"
                                val x = contacts.overlaps
                                val y = refreshed.overlaps
                                if (x.size != y.size) return "overlaps.size expected=${x.size} actual=${y.size}"
                                for (i in x.indices) if (x[i] != y[i]) return "overlaps[$i] expected=${x[i]} actual=${y[i]}"
                                return "unresolved"
                            }
                            "Native contacts expected=unchanged actual=changed first=${firstDifference()} " +
                                "caption expected=${contacts.contacts.map { it.captionBox }} " +
                                "actual=${refreshed.contacts.map { it.captionBox }} " +
                                "preview expected=${contacts.imageBox}/${contacts.show}/${contacts.overlaps} " +
                                "actual=${refreshed.imageBox}/${refreshed.show}/${refreshed.overlaps}"
                        }
                        nativeStep("refreshed geometry")
                        frame.requireSame(strip(mount, seed, target, enabled, owner))
                        nativeStep("last root")
                        val latest = checkNotNull(automation.rootInActiveWindow) {
                            "Last root expected=present actual=null"
                        }
                        NativeRead(latest).use { active ->
                            requireState("last root unchanged", active.root == before.root)
                            active.focused(owner)
                        }
                        nativeStep("final host")
                        window(owner)
                        phase = "$route native action"
                        if (enabled) onTime() else budget()
                        val accepted = refreshed.contacts[1].action.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        check(accepted == enabled) { "Native Split expected=$enabled actual=$accepted" }
                        budget()
                    }
                    if (!enabled) {
                        nativeStep("disabled geometry after native action")
                        target.assertIsNotEnabled()
                        frame.requireSame(strip(mount, seed, target, false, owner))
                        window(owner)
                        phase = "$route disabled center touch"
                        budget()
                        target.performTouchInput { click() }
                        phase = "$route disabled touch idle"
                        ui.waitForIdle()
                        budget()
                        nativeStep("disabled geometry after touch")
                        frame.requireSame(strip(mount, seed, target.assertIsNotEnabled(), false, owner))
                        window(owner)
                        budget()
                    }
                }
                return
            }
            nativeStep("expired")
            error("Native deadline, samples=$count first=$first last=$last expected<$end actual=$tick")
        } catch (t: ComposeTimeoutException) {
            failure = t
            t.addSuppressed(IllegalStateException("phase=$phase native=[$nativeEvidence] wait=[$waitEvidence]"))
            throw t
        } catch (t: Throwable) {
            failure = t
            t.addSuppressed(IllegalStateException("phase=$phase native=[$nativeEvidence] wait=[$waitEvidence]"))
            throw t
        } finally {
            if (interactive != old) try {
                service.flags = old
                automation.serviceInfo = service
            } catch (cleanup: Throwable) {
                val prior = failure ?: throw cleanup
                if (prior !== cleanup) prior.addSuppressed(cleanup)
            }
        }
    }

    private fun frame(color: String, hold: Int): GifPhotoFrame {
        val s = "data/$color.png"
        val bytes = originals.getValue(s)
        return GifPhotoFrame(UUID.randomUUID().toString(), uri(s).toString(), hold,
            ProMaskSourceRef(sha(bytes), bytes.size.toLong(), ProPixelSize(32, 32)))
    }

    private fun document(frames: List<GifPhotoFrame>) = GifDocument(frames.map { it.uri },
        size = GifSize.SMALL, photoTrack = GifPhotoTrack(frames))

    // Independent field oracle. Do not ask the production codec to validate its own output.
    private fun recipe(raw: String, expected: GifDocument) {
        val json = JSONObject(raw)
        assertEquals(8, json.length())
        assertEquals(10, json.get("version"))
        assertEquals(350, json.get("delayMs"))
        assertEquals("SMALL", json.get("size"))
        assertEquals("FIT", json.get("fit"))
        assertEquals("SQUARE", json.get("aspect"))
        assertEquals(true, json.get("forever"))
        val timeline = json.getJSONObject("photoTrack")
        assertEquals(3, timeline.length())
        assertEquals("FORWARD", timeline.get("direction"))
        assertEquals(100, timeline.get("speed"))
        val locators = json.getJSONArray("frames")
        val items = timeline.getJSONArray("frames")
        assertEquals(expected.frames.size, locators.length())
        assertEquals(locators.length(), items.length())
        for ((i, f) in checkNotNull(expected.photoTrack).frames.withIndex()) {
            assertEquals(f.uri, locators.get(i))
            val row = items.getJSONObject(i)
            assertEquals(4, row.length())
            assertEquals(f.id, row.get("id"))
            assertEquals(f.uri, row.get("uri"))
            assertEquals(f.holdMs, row.get("holdMs"))
            val source = row.getJSONObject("source")
            val data = originals.getValue(paths.getValue(Uri.parse(f.uri)))
            assertEquals(4, source.length())
            assertEquals(sha(data), source.get("sha256"))
            assertEquals(data.size, source.get("bytes"))
            assertEquals(32, source.get("width"))
            assertEquals(32, source.get("height"))
        }
    }

    private fun checkpoint(owner: String, revision: Long, position: Int, active: GifDocument,
        before: Boolean, selected: String): ByteArray {
        var raw: ByteArray? = null
        await("published draft owner=$owner rev=$revision index=$position") { log ->
            synchronized(GifRootRecoveryStore) {
                if (!log.observe("draft exists", true) { path(draft).exists() }) return@synchronized false
                log.term = "draft identity expected=readable actual=incomplete"
                val data = bounded(draft)
                val json = JSONObject(data.decodeToString())
                val row = json.getJSONArray("identity").getJSONObject(json.getInt("owner"))
                if (!log.observe("owner matches", true) { row.getString("id") == owner } ||
                    !log.observe("revision", revision) { json.getLong("revision") } ||
                    !log.observe("photo", position) { json.getInt("photo") } ||
                    !log.observe("FRAMES tool", true) { json.getString("tool") == "FRAMES" } ||
                    !log.observe("project matches", true) { row.optString("project") == saved.id }) return@synchronized false
                log.term = "draft pin expected=verified actual=incomplete"
                if (!before) {
                    val prior = pins.getValue(draft)
                    check(Os.fstat(prior.fd).st_nlink == 0L)
                    check(pins.remove(draft, prior))
                    Os.close(prior.fd)
                }
                assertArrayEquals(data, pin(draft).read())
                raw = data
                log.term = "draft pin expected=verified actual=verified"
                true
            }
        }
        val bytes = checkNotNull(raw)
        val json = JSONObject(bytes.decodeToString())
        assertEquals("PHOTOS", json.getString("route"))
        val identities = json.getJSONArray("identity")
        val current = identities.getJSONObject(json.getInt("owner"))
        assertEquals(name, current.getString("name"))
        assertEquals(saved.version, current.getString("version"))
        val recipes = json.getJSONArray("recipes")
        recipe(recipes.getString(json.getInt("active")), active)
        val named = publishedBytes.decodeToString()
        assertEquals(named, recipes.getString(current.getInt("saved")))
        val undo = json.getJSONArray("undo")
        val redo = json.getJSONArray("redo")
        assertEquals(if (before) 0 else 2, undo.length())
        assertEquals(if (before) 1 else 0, redo.length())
        if (!before) assertEquals("", recipes.getString(undo.getJSONObject(0).getInt("doc")))
        val history = if (before) redo.getJSONObject(0) else undo.getJSONObject(1)
        assertEquals(named, recipes.getString(history.getInt("doc")))
        assertEquals(selected, history.getString("selected"))
        assertEquals(owner, identities.getJSONObject(history.getInt("owner")).getString("id"))
        val sources = json.getJSONArray("sources")
        val remaining = originals.keys.toMutableSet()
        assertEquals(remaining.size, sources.length())
        for (i in 0 until sources.length()) {
            val source = sources.getJSONObject(i)
            val locator = paths.getValue(Uri.parse(source.getString("uri")))
            check(remaining.remove(locator))
            val data = originals.getValue(locator)
            assertEquals(owner, source.getString("owner"))
            assertEquals(sha(data), source.getString("sha256"))
            assertEquals(data.size, source.getInt("bytes"))
        }
        assertTrue(remaining.isEmpty())
        return bytes
    }

    private fun save(m: Mount, seed: GifDocument, split: GifDocument, id: String) {
        check(checkNotNull(path("files/gz_gif_projects").list()).isEmpty())
        check(checkNotNull(path("files/named-project-identities/gif").list()).isEmpty())
        command("save")
        visible(hasText("Save GIF project")).assertIsDisplayed()
        visible(hasSetTextAction()).performTextReplacement(name)
        visible(hasText("Save") and hasClickAction()).assertIsEnabled().performClick()
        val session = m.receipt()
        val identity = checkNotNull(session.identity)
        saved = checkNotNull(identity.project)
        uuid(saved.id)
        assertEquals(name, saved.name)
        assertEquals(ProjectKind.GIF, saved.kind)
        assertEquals(m.owner.copy(project = saved, savedDocument = split), identity)
        assertEquals(name, session.savedName)
        assertEquals(3L, session.contentRevision)
        assertEquals(2, session.photoIndex)
        assertEquals(listOf(GifProjectSnapshot(seed, null, GifWorkspaceRoute.PHOTOS, m.owner, id)),
            session.history.undo)
        assertTrue(session.history.redo.isEmpty())
        publishedBytes = pins.getValue(project).read()
        assertEquals(sha(publishedBytes), saved.version)
        assertArrayEquals(saved.id.toByteArray(), pins.getValue(sidecar).read())
        recipe(publishedBytes.decodeToString(), split)
        visible(hasText("GIF project saved")).assertIsDisplayed()
    }

    private fun export(m: Mount, owner: String, moved: GifDocument) {
        command("export")
        await("single create-document launch owner=${m.ordinal}") { log ->
            log.test("picker code present", true, m.picker.code != null)
        }
        val picking = JSONObject(bounded(journal).decodeToString())
        uuid(picking.getString("id"))
        assertEquals("PICKING", picking.getString("phase"))
        assertEquals("GIF", picking.getString("workspace"))
        assertEquals(owner, picking.getString("nativeOwnerId"))
        assertEquals("image/gif", picking.getString("mime"))
        assertEquals("GZEditorPro_Animation.gif", picking.getString("filename"))
        check(!picking.has("destination") && !picking.has("stageId") &&
            !picking.optBoolean("reviewGifBeforeSaving"))
        val payload = JSONObject(picking.getString("recipe"))
        assertEquals(name, payload.getString("savedName"))
        val ref = payload.getJSONObject("savedProject")
        assertEquals("GIF", ref.getString("kind"))
        assertEquals(name, ref.getString("name"))
        assertEquals(saved.id, ref.getString("id"))
        assertEquals(saved.version, ref.getString("version"))
        recipe(payload.getString("document"), moved)
        assertArrayEquals(sentinel, pins.getValue(output).read())
        check(checkNotNull(path("cache/gz-gif-export").list()).isEmpty())
        ports.allow(picking)
        ui.runOnUiThread { m.picker.deliver() }
        visible(hasText("GIF exported · 5 frames · no watermark")).assertIsDisplayed()
        check(m.picker.sent)
    }

    @Test fun nativeSplitOfOddRepeatedVisitSurvivesNamedOpenAndSeparatedDelivery() {
        setup()
        val a = frame("green", 199)
        val b = frame("red", 129)
        val c = frame("green", 353)
        val d = frame("blue", 207)
        val original = listOf(a, b, c, d)
        assertEquals(4, original.map { it.id }.distinct().size)
        assertEquals(a.uri, c.uri)
        val seed = document(original)
        val producer = Mount(seed)
        lateinit var split: GifDocument
        lateinit var moved: GifDocument
        lateinit var right: GifPhotoFrame
        mounted(producer) {
            chosen(1, 199)
            preview(Color.GREEN)
            history(false, false)
            reveal(hasText("Split hold needs at least 200 ms (two 100 ms photos)."))
            splitAction(producer, seed, chip("Split hold").assertIsNotEnabled(), enabled = false)
            chosen(1, 199)
            sequence(producer)
            history(false, false)
            press("Photo 2")
            chosen(2, 129)
            preview(Color.RED)
            press("Photo 3")
            chosen(3, 353)
            preview(Color.GREEN)
            sequence(producer)
            val target = chip("Split hold").assertIsEnabled()
            check(budget() > 6_000) { "Insufficient time for native dispatch" }
            splitAction(producer, seed, target, enabled = true)
            budget()
            await("one native split owner=${producer.ordinal}") { log ->
                log.test("document present", true, producer.observed().isNotEmpty())
            }
            val actual = checkNotNull(producer.observed().single().photoTrack).frames
            assertEquals(5, actual.size)
            val fresh = actual[3].id
            uuid(fresh)
            assertEquals(4, UUID.fromString(fresh).version())
            check(original.none { it.id == fresh })
            val left = c.copy(holdMs = 176)
            right = c.copy(id = fresh, holdMs = 177)
            split = document(listOf(a, b, left, right, d))
            moved = document(listOf(a, b, left, d, right))
            assertEquals(888, actual.sumOf { it.holdMs })
            sequence(producer, split)
            chosen(3, 176)
            chip("Split hold").assertIsNotEnabled()
            history(true, false)
            step("Undo")
            sequence(producer, split, seed)
            chosen(3, 353)
            history(false, true)
            step("Redo")
            sequence(producer, split, seed, split)
            chosen(3, 176)
            history(true, false)
            save(producer, seed, split, c.id)
            // Deliberately leave the root pointing at the unsplit document.
            step("Undo")
            sequence(producer, split, seed, split, seed)
            chosen(3, 353)
            history(false, true)
            firstRoot = checkpoint(producer.owner.ownerId, 4, 2, seed, true, c.id)
            check(producer.picker.code == null)
        }
        check(retired == 1)
        sequence(producer, split, seed, split, seed)
        assertEquals(saved, producer.receipt().identity?.project)
        assertArrayEquals(firstRoot, pins.getValue(draft).read())
        inventory()
        val blank = GifDocument()
        val receiver = Mount(blank)
        check(receiver.owner.ownerId != producer.owner.ownerId)
        mounted(receiver) {
            visible(hasText("Photo sequence")).assertIsDisplayed()
            history(false, false)
            sequence(receiver)
            check(ui.runOnUiThread { receiver.sessions.isEmpty() })
            assertArrayEquals(firstRoot, pins.getValue(draft).read())
            inventory()
            command("open_project")
            visible(hasText("Saved GIF projects")).assertIsDisplayed()
            val open = visible(hasText(name) and hasClickAction()).assertIsDisplayed()
            inventory()
            assertArrayEquals(firstRoot, pins.getValue(draft).read())
            open.assertIsEnabled().performClick()
            sequence(receiver, split)
            val restored = receiver.receipt()
            val owner = checkNotNull(restored.identity)
            uuid(owner.ownerId)
            check(owner.ownerId !in setOf(producer.owner.ownerId, receiver.owner.ownerId))
            assertEquals(saved, owner.project)
            assertEquals(name, restored.savedName)
            assertEquals(split, owner.entryDocument)
            assertEquals(split, owner.savedDocument)
            assertEquals(1L, restored.contentRevision)
            assertEquals(0, restored.photoIndex)
            assertEquals(listOf(GifProjectSnapshot(blank, null, GifWorkspaceRoute.PHOTOS, receiver.owner)),
                restored.history.undo)
            assertTrue(restored.history.redo.isEmpty())
            check(receiver.observed().single() !== producer.observed().first())
            chosen(1, 199)
            preview(Color.GREEN)
            press("Photo 3")
            chosen(3, 176)
            press("Photo 4")
            chosen(4, 177)
            press("Later →")
            sequence(receiver, split, moved)
            chosen(5, 177)
            history(true, false)
            step("Undo")
            sequence(receiver, split, moved, split)
            chosen(4, 177)
            history(true, true)
            step("Redo")
            sequence(receiver, split, moved, split, moved)
            chosen(5, 177)
            history(true, false)
            lastRoot = checkpoint(owner.ownerId, 4, 4, moved, false, right.id)
            export(receiver, owner.ownerId, moved)
            sequence(receiver, split, moved, split, moved)
            assertEquals(restored, receiver.receipt())
        }
        check(retired == 2)
        sequence(producer, split, seed, split, seed)
        sequence(receiver, split, moved, split, moved)
        assertEquals(saved, receiver.receipt().identity?.project)
        assertArrayEquals(lastRoot, pins.getValue(draft).read())
        pins.getValue(output).freeze()
        delivered = pins.getValue(output).read()
        assertArrayEquals(ports.delivery(), delivered)
        inventory()
        decode(delivered)
        budget()
    }

    // Independent reader for the exact opaque, full-canvas GIF89a fixture. Decode
    // every raster index, including dictionary growth and the next-code case.
    private fun pixels(block: ByteArray, table: IntArray, color: Int, frame: Int): Int {
        val dictionary = arrayOfNulls<ByteArray>(4096)
        repeat(256) { dictionary[it] = byteArrayOf(it.toByte()) }
        var bit = 0
        var width = 9
        var next = 258
        var previous: ByteArray? = null
        var count = 0
        var first = -1
        var clears = 0
        while (true) {
            budget()
            check(bit + width <= block.size * 8)
            var code = 0
            repeat(width) { shift ->
                val b = (block[bit / 8].toInt() ushr (bit % 8)) and 1
                code = code or (b shl shift)
                bit++
            }
            if (code == 256) {
                clears++
                width = 9
                next = 258
                previous = null
                continue
            }
            check(clears > 0)
            if (code == 257) break
            val prior = previous
            val run = when {
                code < next -> checkNotNull(dictionary[code])
                code == next && prior != null -> prior + prior[0]
                else -> error("Bad GIF code $code at $frame")
            }
            check(run.size <= 320 * 320 - count)
            for (v in run) {
                val index = v.toInt() and 255
                if (first < 0) first = index
                if (color != table[index]) assertEquals("frame $frame pixel $count", color, table[index])
                count++
            }
            if (prior != null && next < 4096) {
                dictionary[next++] = prior + run[0]
                if (next == (1 shl width) && width < 12) width++
            }
            previous = run
        }
        check((bit + 7) / 8 == block.size && count == 320 * 320)
        return first
    }

    private fun decode(data: ByteArray, controlsOnly: Boolean = false) {
        phase = "independent delivered GIF"
        var offset = 0
        fun octet(): Int = data[offset++].toInt() and 255
        fun word(): Int = octet() or (octet() shl 8)
        fun expect(value: Int) = assertEquals("at $offset", value, octet())
        fun literal(s: String) = s.forEach { expect(it.code) }
        literal("GIF89a")
        assertEquals(320, word())
        assertEquals(320, word())
        expect(0xf0)
        repeat(8) { expect(0) } // background, aspect, two blank global entries
        expect(0x21)
        expect(0xff)
        expect(11)
        literal("NETSCAPE2.0")
        expect(3)
        expect(1)
        assertEquals(0, word())
        expect(0)
        // The adjacent halves before movement look identical to one 353 ms visit.
        // After movement the five visible boundaries are 199,328,504,711,888 ms.
        val expected = intArrayOf(Color.GREEN, Color.RED, Color.GREEN, Color.BLUE, Color.GREEN)
        val delays = intArrayOf(20, 13, 17, 21, 18)
        var elapsed = 0
        val controls = mutableListOf<Int>()
        val colorsAt = mutableListOf<Int>()
        for (i in expected.indices) {
            expect(0x21)
            expect(0xf9)
            expect(4)
            expect(4) // retain, no transparency
            controls.add(offset)
            val delay = word()
            assertEquals("delay $i", delays[i], delay)
            elapsed += delay
            expect(0)
            expect(0)
            expect(0x2c)
            assertEquals(0, word())
            assertEquals(0, word())
            assertEquals(320, word())
            assertEquals(320, word())
            expect(0x87)
            val palette = offset
            val table = IntArray(256) { Color.rgb(octet(), octet(), octet()) }
            expect(8)
            val block = ByteArrayOutputStream()
            while (true) {
                val n = octet()
                if (n == 0) break
                check(offset + n <= data.size && block.size() + n <= 320 * 320 * 2)
                block.write(data, offset, n)
                offset += n
            }
            val index = pixels(block.toByteArray(), table, expected[i], i)
            colorsAt.add(palette + 3 * index)
        }
        expect(0x3b)
        assertEquals(data.size, offset)
        assertEquals(89, elapsed)
        assertEquals(5, controls.size)
        assertEquals(5, colorsAt.size)
        if (controlsOnly) return
        fun refuseChange(prefix: String, alter: (ByteArray) -> Unit) {
            val bad = data.copyOf().also(alter)
            try {
                decode(bad, controlsOnly = true)
            } catch (t: AssertionError) {
                if (!t.message.orEmpty().startsWith(prefix)) throw t
                return
            }
            error("Missed $prefix control")
        }
        // A swapped 176/177 pair shifts the 504 ms boundary past the half tick.
        refuseChange("delay 2") { it[controls[2]] = 18; it[controls[3]] = 20 }
        refuseChange("frame 4 pixel 0") { it[colorsAt[4]] = -1 }
    }
}
