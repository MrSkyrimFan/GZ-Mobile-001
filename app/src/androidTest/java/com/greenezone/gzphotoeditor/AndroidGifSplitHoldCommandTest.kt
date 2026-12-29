package com.greenezone.gzphotoeditor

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
    private fun active(end: Long) {
        faults.get()?.let { throw it }
        if (Thread.currentThread().isInterrupted || supervisor?.isInterrupted == true)
            throw InterruptedException(phase)
        check(!abandon && now() < end) { "Expired at $phase" }
        faults.get()?.let { throw it }
        if (Thread.currentThread().isInterrupted || supervisor?.isInterrupted == true)
            throw InterruptedException(phase)
    }
    private fun budget(): Long {
        active(until)
        return (until - now()).also { check(it > 0) { "Expired at $phase" } }
    }

    private fun await(label: String, sample: () -> Boolean) {
        phase = label
        val stop = minOf(until, now() + 12_000)
        var count = 0
        while (now() < stop) {
            budget()
            val ok = sample()
            count++
            budget()
            if (ok) {
                check(now() < stop) { "Late $label at sample $count" }
                return
            }
            Thread.sleep(24)
        }
        error("$label never matched, samples=$count")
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
                        while (worker.isAlive) {
                            val left = limit - now()
                            if (left <= 0) return
                            worker.join(left.coerceAtMost(200))
                        }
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
                    if (interrupted || Thread.currentThread().isInterrupted || worker.isAlive || now() >= end) {
                        abandon = true
                        if (Thread.currentThread().isInterrupted) record(InterruptedException(phase))
                        record(AssertionError("Attempt stopped at $phase, retain $tag"))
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
                    check(!worker.isAlive)
                    active(end)
                }
                until = start + 115_000
                try {
                    supervise(start + 130_000) {
                        try {
                            ui.apply(base, description).evaluate()
                            active(start + 130_000)
                            check(started == 2 && retired == 2 && drained == 2)
                        } catch (t: Throwable) {
                            val first = record(t)
                            if (started == drained) try { closePins() } catch (close: Throwable) { record(close) }
                            throw first
                        }
                    }
                    active(start + 130_000)
                    check(started == 2 && retired == 2 && drained == 2)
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
                    first.addSuppressed(IllegalStateException("phase=$phase retired=$retired retain any residue for $tag"))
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
            check(started == 2 && retired == 2 && drained == 2)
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
            val pin = owned.getValue(s)
            if (pin.dir) check(checkNotNull(pin.file.list()).isEmpty())
            if (s.isNotEmpty()) owned.getValue(s.substringBeforeLast('/', "")).verify()
            else parent.verify()
            pin.verify()
            budget()
            Files.delete(pin.file.toPath())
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
            check(descriptors.isNotEmpty() && descriptors.none { it.valid() })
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
            await("mounted effect for ${owner.ownerId}") { witness?.isActive == true }
            fun contains(job: Job): Boolean = job === witness || job.children.any { contains(it) }
            check(contains(family) && runner.isActive && !disposed && !exited)
        }

        fun retire() {
            val joinedBy = minOf(until + 10_000, now() + 10_000)
            var interrupted = false
            var proven = true
            fun failed(t: Throwable) {
                proven = false
                if (t is InterruptedException) interrupted = true
                record(t)
            }
            // Remember a stop even if a later join returns immediately or clears the flag.
            fun signals() {
                if (Thread.interrupted()) failed(InterruptedException("Editor retirement"))
                if (supervisor?.isInterrupted == true) failed(InterruptedException("Supervisor stopped"))
                if (abandon || now() >= joinedBy) failed(AssertionError("Late editor retirement"))
            }
            fun guard(body: () -> Unit) {
                signals()
                try { body() } catch (t: Throwable) { failed(t) }
                signals()
            }
            guard {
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
            guard { engine.cancel() }
            guard { family.cancel() }
            guard {
                runBlocking {
                    val left = joinedBy - now()
                    check(left > 0)
                    withTimeout(left) {
                        engine.join()
                        family.join()
                    }
                }
                check(now() < joinedBy && family.isCompleted && family.children.none())
                check(runner.isCompleted && checkNotNull(witness).isCompleted && disposed && exited)
                check(ui.runOnUiThread {
                    !view.isAttachedToWindow && !view.hasComposition && view.parent == null
                })
                check(now() < joinedBy)
                ports.closed()
            }
            signals()
            if (interrupted) Thread.currentThread().interrupt()
            if (proven) drained++
            active(joinedBy)
            check(proven && drained == started && retired + 1 == started)
            active(joinedBy)
            retired++
        }

        fun observed() = ui.runOnUiThread { documents.toList() }
        fun receipt(): GifWorkspaceSession {
            await("one session receipt") { ui.runOnUiThread { sessions.isNotEmpty() } }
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
        await(matcher.description) {
            val nodes = ui.onAllNodes(matcher).fetchSemanticsNodes()
            check(nodes.size <= 1) { "Ambiguous ${matcher.description}" }
            nodes.size == 1
        }
        return ui.onNode(matcher)
    }

    private fun reveal(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        val target = visible(matcher)
        target.performScrollTo()
        await("visible ${matcher.description}") { target.isDisplayed() }
        return target.assertIsDisplayed()
    }

    private fun chip(text: String) = reveal(hasText(text) and hasClickAction())
    private fun press(label: String) {
        budget()
        chip(label).assertIsEnabled().performClick()
    }

    private fun chosen(n: Int, hold: Int) {
        await("selection $n") {
            ui.onAllNodes(hasText("Photo $n") and isSelected()).fetchSemanticsNodes().size == 1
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
        await("rendered preview expected=$expected") {
            val frame = picture.fetchSemanticsNode().boundsInRoot
            val top = ui.onNodeWithTag("workspace-header").fetchSemanticsNode().boundsInRoot.bottom
            val bottom = play.fetchSemanticsNode().boundsInRoot.top
            val safeTop = maxOf(top, frame.center.y - frame.width * .45f)
            val safeEnd = minOf(bottom, frame.center.y + frame.width * .45f)
            check(safeEnd > safeTop + 4)
            val image = picture.captureToImage().asAndroidBitmap()
            val y = ((safeTop + safeEnd) / 2 - frame.top).roundToInt()
            sample = image.getPixel(image.width / 2, y)
            sample == expected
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
        await("document publication ${expected.size}") { m.observed().size >= expected.size }
        assertEquals(expected.toList(), m.observed())
    }

    // No click is advertised on the disabled control. Challenge the actual virtual
    // target as well as its touch surface, then require no publication or history.
    @Suppress("DEPRECATION")
    private fun refuse(target: SemanticsNodeInteraction) {
        nativeWorkspaceControl(ui.activity, target, "Split hold", enabled = false)
        val box = target.fetchSemanticsNode().boundsInWindow
        val activity = ui.activity
        val receiver = target.fetchSemanticsNode().id
        val (window, offset) = ui.runOnUiThread {
            val decor = activity.window.decorView
            check(decor.hasWindowFocus() && decor.isShown)
            val a = IntArray(2)
            val b = IntArray(2)
            decor.getLocationOnScreen(a)
            decor.getLocationInWindow(b)
            val node = decor.createAccessibilityNodeInfo()
            try { node.windowId to (a[0] - b[0] to a[1] - b[1]) } finally { node.recycle() }
        }
        check(window >= 0)
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val tree = mutableListOf<AccessibilityNodeInfo>()
        val parents = mutableListOf<Int>()
        try {
            await("disabled Split hold window root") {
                val first = automation.rootInActiveWindow ?: return@await false
                tree.add(first)
                parents.add(-1)
                true
            }
            var i = 0
            while (i < tree.size) {
                budget()
                check(tree.size < 1024)
                val node = tree[i++]
                check(node.windowId == window && node.packageName?.toString() == activity.packageName)
                repeat(node.childCount) {
                    tree.add(checkNotNull(node.getChild(it)))
                    parents.add(i - 1)
                }
            }
            fun exact(node: AccessibilityNodeInfo): Boolean {
                val actual = android.graphics.Rect().also { node.getBoundsInScreen(it) }
                return node.isVisibleToUser && !node.isEnabled && node.windowId == window &&
                    node.actionList.none { it.id == AccessibilityNodeInfo.ACTION_CLICK } &&
                    abs(actual.left - offset.first - box.left.roundToInt()) <= 1 &&
                    abs(actual.top - offset.second - box.top.roundToInt()) <= 1 &&
                    abs(actual.right - offset.first - box.right.roundToInt()) <= 1 &&
                    abs(actual.bottom - offset.second - box.bottom.roundToInt()) <= 1
            }
            fun label(n: AccessibilityNodeInfo) = n.text?.toString() == "Split hold" ||
                n.contentDescription?.toString() == "Split hold"
            val index = tree.indices.single { label(tree[it]) && tree[it].isVisibleToUser }
            val chain = generateSequence(index) { parents[it].takeIf { parent -> parent >= 0 } }
            val hit = tree[chain.single { exact(tree[it]) }]
            val caption = tree[index]
            check(hit.refresh() && exact(hit) && caption.refresh() && label(caption) && caption.isVisibleToUser)
            val same = target.assertIsNotEnabled().fetchSemanticsNode()
            check(same.id == receiver && same.boundsInWindow == box)
            budget()
            check(!hit.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        } finally {
            tree.forEach { it.recycle() }
        }
        target.assertIsNotEnabled().performTouchInput { click() }
        ui.waitForIdle()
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
        await("published draft owner=$owner rev=$revision index=$position") {
            synchronized(GifRootRecoveryStore) {
                if (!path(draft).exists()) return@synchronized false
                val data = bounded(draft)
                val json = JSONObject(data.decodeToString())
                val row = json.getJSONArray("identity").getJSONObject(json.getInt("owner"))
                if (row.getString("id") != owner || json.getLong("revision") != revision ||
                    json.getInt("photo") != position || json.getString("tool") != "FRAMES" ||
                    row.optString("project") != saved.id) return@synchronized false
                if (!before) {
                    val prior = pins.getValue(draft)
                    check(Os.fstat(prior.fd).st_nlink == 0L)
                    check(pins.remove(draft, prior))
                    Os.close(prior.fd)
                }
                assertArrayEquals(data, pin(draft).read())
                raw = data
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
        await("single create-document launch") { m.picker.code != null }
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
            refuse(chip("Split hold").assertIsNotEnabled())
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
            nativeWorkspaceControl(ui.activity, target, "Split hold", enabled = true, click = true)
            budget()
            await("one native split") { producer.observed().isNotEmpty() }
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
