package com.greenezone.gzphotoeditor

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.CancellationSignal
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.util.Log
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditHistory
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeWorkCatalog
import com.greenezone.gzphotoeditor.editor.NativeWorkMode
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.NativeWorkState
import com.greenezone.gzphotoeditor.editor.NativeWorkStore
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.ui.CollageChildRevision
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileDescriptor
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

/** One standalone ordinary owner. Only the initial blank edit is supplied to native recovery. */
@RunWith(AndroidJUnit4::class)
class AndroidRegularAutoTest {
    private val ui = createAndroidComposeRule<ComponentActivity>()
    private lateinit var driver: Thread
    private var end = 0L
    @Volatile private var restoreInterrupt = false
    @Volatile private var drain = 0L
    @Volatile private var primary: Throwable? = null
    @Volatile private var site = "rule"
    @Volatile private var step = "seed"
    @Volatile private var dispatch = "not entered"
    @Volatile private var window = "no sample"
    @Volatile private var phase = "no entry"
    @Volatile private var first = ""
    @Volatile private var close = "not started"
    @Volatile private var wbEvidence: WbAdmission? = null
    private var complete = false
    private var joined = false
    private fun now() = SystemClock.elapsedRealtime()
    private fun cap() = minOf(end, now() + 10_000L)

    @Synchronized private fun record(t: Throwable, where: String) {
        val prior = primary
        if (Thread.currentThread() === driver && (driver.isInterrupted ||
                prior !== t && (t is InterruptedException || t.cause is InterruptedException))) {
            restoreInterrupt = true
        }
        if (prior == null) {
            drain = minOf(end + 15_000L, now() + 15_000L)
            first = "$where step=$step site=$site phase=$phase input=$dispatch wait=$window"
            primary = t
        } else if (prior !== t) {
            try {
                if (prior.suppressed.none { it === t }) prior.addSuppressed(t)
            } catch (_: Throwable) { /* The original remains primary. */ }
        }
    }

    private inline fun <T> observe(label: String, body: () -> T): T {
        try {
            return body()
        } catch (t: ComposeTimeoutException) {
            record(t, "$label ComposeTimeout")
            throw t
        } catch (t: Throwable) {
            record(t, label)
            throw t
        }
    }

    private fun duty(label: String, action: () -> Unit) {
        try { observe(label, action) } catch (_: Throwable) { /* Continue independent release. */ }
    }

    private fun gate(
        label: String, until: Long = end, closing: Boolean = false, retainDriverSample: Boolean = false
    ): Long {
        site = label
        val thread = Thread.currentThread()
        val driverInterrupted = driver.isInterrupted
        if (driverInterrupted || thread.isInterrupted) {
            if (if (retainDriverSample) driverInterrupted else driver.isInterrupted) restoreInterrupt = true
            record(InterruptedException(label), label)
            if (closing && thread === driver) Thread.interrupted()
        }
        val t = now()
        if (t >= until && (!closing || primary == null)) {
            record(TimeoutException("$label at=$t limit=$until"), label)
        }
        if (!closing) primary?.let { throw it }
        if (closing && primary != null && t >= drain) throw TimeoutException("drain ended")
        return t
    }

    // Only bounded terms, counts, clock readings and equality outcomes go into the report.
    private inner class Probe(val label: String, val until: Long, val retainDriverSample: Boolean = false) {
        private var count = 0
        private var initial = "-"
        private var latestRefusal = "-"
        private var last = "-"
        private var visibility = ""
        private var current = "not entered"
        private var read = "none"
        private var mismatch: String? = null
        fun summary() = "$label cap=$until n=$count first=$initial latestRefusal=$latestRefusal " +
            "last=$last current=$current read=$read"

        fun publish() { window = summary() }
        fun enter() {
            current = "no entry"
            read = "-"
            mismatch = null
            visibility = ""
            publish()
            val t = gate("$label entry", until, retainDriverSample = retainDriverSample)
            count++
            current = "incomplete from $t"
            publish()
        }
        fun at(term: String) { read = term; publish() }
        // The existing aggregate consumes the details. A cropped tile can request a reveal.
        fun measured(terms: String, result: Boolean): Boolean {
            visibility = " [$terms visible=$result]"
            at(visibility)
            return result
        }
        fun eq(term: String, expected: Any?, actual: Any?): Boolean {
            read = "$term wanted=$expected seen=$actual$visibility"
            visibility = ""
            if (expected != actual && mismatch == null) mismatch = read
            publish()
            return expected == actual
        }
        fun finish(ok: Boolean, completed: ((Long) -> Unit)? = null) {
            val t = now()
            val disposition = when {
                t < until -> "early"
                t == until -> "equal"
                else -> "late"
            }
            current = "#$count ok=$ok $disposition at=$t " + (mismatch ?: read)
            last = current
            if (!ok) {
                if (initial == "-") initial = current
                latestRefusal = current
            }
            publish()
            completed?.invoke(t)
            gate("$label sample returned", until, retainDriverSample = retainDriverSample)
        }
    }

    private fun await(
        label: String, until: Long = cap(), retainDriverSample: Boolean = false, test: (Probe) -> Boolean
    ) {
        val p = Probe(label, until, retainDriverSample)
        observe(label) {
            while (true) {
                p.enter()
                val ok = test(p)
                p.finish(ok)
                if (ok) break
                val before = gate("$label pause", until, retainDriverSample = retainDriverSample)
                Thread.sleep(minOf(20L, until - before))
                gate("$label resume", until, retainDriverSample = retainDriverSample)
            }
        }
    }

    private val family = SupervisorJob()
    private val stopped = CountDownLatch(1)
    init { family.invokeOnCompletion { stopped.countDown() } }

    private fun <T> storage(
        label: String, until: Long, retainDriverSample: Boolean = false, action: suspend () -> T
    ): T = observe(label) {
        val before = gate(label, until, retainDriverSample = retainDriverSample)
        val result = runBlocking(family) { withTimeout(until - before) { action() } }
        gate("$label returned", until, retainDriverSample = retainDriverSample)
        result
    }

    private fun <T> NativeWorkResult<T>.valueOrFail(label: String): T = when (this) {
        is NativeWorkResult.Ok -> value
        is NativeWorkResult.Failed -> error("$label failed $reason")
    }

    private val outer = TestRule { base, _ ->
        object : Statement() {
            override fun evaluate() {
                driver = Thread.currentThread()
                end = now() + 90_000L
                try {
                    duty("rule") {
                        gate("rule entry")
                        base.evaluate()
                        gate("rule returned")
                    }
                    if (!complete || !joined) record(AssertionError("Incomplete handback"), "rule exit")
                    duty("scratch release") { retire() }
                    gate("final handback")
                } catch (t: Throwable) {
                    record(t, site)
                    val error = primary ?: t
                    try {
                        val report = "first=$first total=$end phase=$phase current=$window step=$step " +
                            "input=$dispatch close=$close joined=$joined body=$complete" +
                            (wbEvidence?.summary() ?: "")
                        val chunks = report.chunked(850)
                        chunks.forEachIndexed { i, part ->
                            try { Log.e("RegularAuto", "first " + (i + 1) + "/" + chunks.size + " " + part) }
                            catch (_: Throwable) { /* Best effort only. */ }
                        }
                        error.addSuppressed(AssertionError(report))
                    } catch (_: Throwable) { /* No replacement. */ }
                    throw error
                } finally {
                    if (restoreInterrupt) Thread.currentThread().interrupt()
                }
            }
        }
    }

    @get:Rule val rules: TestRule = RuleChain.outerRule(outer).around(ui)

    private val ownerId = UUID.randomUUID().toString()
    private val rootId = UUID.randomUUID().toString()
    private val sourceId = UUID.randomUUID().toString()
    private val uri = Uri.parse("content://auto-$sourceId.invalid/gray.png")
    private val tag = UUID.randomUUID().toString()
    private lateinit var seed: NativeRegularState
    private lateinit var store: NativeWorkStore
    private lateinit var context: Context
    private lateinit var bytes: ByteArray
    private lateinit var activity: ComponentActivity
    private lateinit var view: ComposeView
    private lateinit var host: ViewGroup
    private var token: android.os.IBinder? = null
    private var engine: Recomposer? = null
    private var runner: Job? = null
    private var mounts = 0
    private var disposals = 0
    private var registrations = 0
    private var removals = 0
    private var revision: (() -> CollageChildRevision?)? = null
    private val stages = listOf("Store recovery started", "Store recovered", "Active record load started",
        "Active record loaded", "Photo preparation started", "Photo prepared", "Work installed", "Editor marked ready")
    @Volatile private var progress = 0
    @Volatile private var sourceReader: FileDescriptor? = null
    @Volatile private var sourceWriter: FileDescriptor? = null
    @Volatile private var sourceReturned = false

    private fun digest(data: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun makeGray(): ByteArray {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.rgb(128, 128, 128))
            val out = ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
            return out.toByteArray().also { check(it.size in 1..4096) }
        } finally { bitmap.recycle() }
    }

    private fun releaseReferenceBitmap(bitmap: Bitmap, label: String, until: Long) {
        duty(label) {
            gate("$label admission", until, closing = true)
            bitmap.recycle()
            gate("$label returned", until, closing = true)
        }
    }

    private fun makeTintedReference(until: Long): ByteArray = observe("tinted reference") {
        gate("reference allocation", until)
        val pixels = IntArray(64 * 64) { Color.BLACK }
        val colored = Color.rgb(120, 128, 148)
        for (row in 0 until 6) pixels.fill(colored, row * 64, row * 64 + 10)
        val bitmap = Bitmap.createBitmap(pixels, 64, 64, Bitmap.Config.ARGB_8888)
        val encoded = try {
            observe("encode reference") {
                gate("reference bitmap returned", until)
                val out = object : ByteArrayOutputStream(4096) {
                    override fun write(value: Int) {
                        observe("bounded PNG byte") { check(size() < 4096) }
                        super.write(value)
                    }

                    override fun write(buffer: ByteArray, offset: Int, length: Int) {
                        observe("bounded PNG block") { check(length in 0..(4096 - size())) }
                        super.write(buffer, offset, length)
                    }
                }
                gate("reference encode admission", until)
                val compressed = bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                gate("reference encode returned", until)
                check(compressed && out.size() in 1..4096)
                out.toByteArray()
            }
        } finally {
            releaseReferenceBitmap(bitmap, "encoded reference bitmap recycle", until)
        }

        val options = BitmapFactory.Options().apply {
            inScaled = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        gate("reference decode admission", until)
        val decoded = BitmapFactory.decodeByteArray(encoded, 0, encoded.size, options)
        try {
            observe("compare decoded reference pixels") {
                gate("reference decode returned", until)
                val image = checkNotNull(decoded)
                check(image.width == 64 && image.height == 64)
                val decodedPixels = IntArray(64 * 64)
                gate("reference pixel read admission", until)
                image.getPixels(decodedPixels, 0, 64, 0, 0, 64, 64)
                gate("reference pixel read returned", until)
                for (index in decodedPixels.indices) {
                    val expected = if (index % 64 < 10 && index / 64 < 6) 0xff788094.toInt() else 0xff000000.toInt()
                    check(decodedPixels[index] == expected) { "Reference pixel mismatch at index=$index" }
                }
                gate("reference comparison returned", until)
            }
        } finally {
            if (decoded != null) releaseReferenceBitmap(decoded, "decoded reference bitmap recycle", until)
        }
        gate("verified reference returned", until)
        encoded
    }

    // The wrapped resolver never delegates. One tiny PNG fits in the empty pipe before transfer.
    private inner class Source : ContentProvider() {
        override fun onCreate() = true
        private fun reject(): Nothing = observe("unexpected endpoint request") { error("endpoint refused") }
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                           selectionArgs: Array<out String>?, sortOrder: String?): Cursor = reject()
        override fun insert(uri: Uri, values: ContentValues?): Uri = reject()
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = reject()
        override fun update(uri: Uri, values: ContentValues?, selection: String?,
                            selectionArgs: Array<out String>?): Int = reject()
        override fun getType(uri: Uri): String = reject()
        override fun openAssetFile(uri: Uri, mode: String) = openAssetFile(uri, mode, null)
        @Synchronized override fun openAssetFile(
            uri: Uri, mode: String, signal: CancellationSignal?
        ): AssetFileDescriptor = observe("source transfer") {
            gate("source entry")
            check(mode == "r" && uri == this@AndroidRegularAutoTest.uri && sourceReader == null && progress == 5)
            signal?.throwIfCanceled()
            val pipe = ParcelFileDescriptor.createPipe()
            var sent = false
            try {
                sourceReader = pipe[0].fileDescriptor
                sourceWriter = pipe[1].fileDescriptor
                ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use {
                    gate("source write")
                    it.write(bytes)
                }
                check(sourceWriter?.valid() == false)
                signal?.throwIfCanceled()
                val result = AssetFileDescriptor(pipe[0], 0L, AssetFileDescriptor.UNKNOWN_LENGTH)
                gate("source return")
                sourceReturned = true
                sent = true
                result
            } catch (t: Throwable) {
                record(t, "source open")
                throw t
            } finally {
                if (!sent) {
                    duty("pipe writer") { if (pipe[1].fileDescriptor.valid()) pipe[1].close() }
                    duty("pipe reader") { pipe[0].close() }
                }
            }
        }
    }

    private val registration: ((() -> CollageChildRevision?)?) -> Unit = { provider ->
        observe("registration") {
            check(Looper.myLooper() === Looper.getMainLooper())
            if (provider != null) {
                check(revision == null && ++registrations == 1)
            } else {
                check(revision != null && ++removals == 1)
            }
            revision = provider
        }
    }

    private val installation: (String) -> Unit = { name ->
        observe("installation") {
            check(Looper.myLooper() === Looper.getMainLooper())
            val found = stages.indexOf(name)
            phase = "stage wanted=$progress actual=$found"
            check(found >= 0 && found == progress)
            if (found == 5) checkSource()
            progress++
        }
    }

    private fun checkSource() {
        check(sourceReturned && sourceReader?.valid() == false && sourceWriter?.valid() == false) {
            "Source return=$sourceReturned readerValid=" + sourceReader?.valid() + " writerValid=" + sourceWriter?.valid()
        }
        check(checkNotNull(context.cacheDir.list()).isEmpty()) { "Stage remained" }
    }

    private lateinit var directory: File
    private var directoryPin: FileDescriptor? = null
    private data class Key(val dev: Long, val ino: Long)
    private lateinit var original: Key
    private fun key(path: File, folder: Boolean): Key {
        val s = Os.lstat(path.path)
        check(if (folder) OsConstants.S_ISDIR(s.st_mode)
              else OsConstants.S_ISREG(s.st_mode) && s.st_nlink.toLong() == 1L)
        return Key(s.st_dev, s.st_ino)
    }
    private fun pinned() {
        check(key(directory, true) == original)
        val s = Os.fstat(checkNotNull(directoryPin))
        check(original == Key(s.st_dev, s.st_ino))
    }

    private fun isolate(until: Long) {
        val base = activity.noBackupFilesDir
        gate("private root", until)
        directory = Files.createTempDirectory(base.toPath(), "ordinary-").toFile()
        check(directory.canonicalFile.parentFile == base.canonicalFile)
        original = key(directory, true)
        gate("acquire pin", until)
        directoryPin = Os.open(directory.path, OsConstants.O_RDONLY or OsConstants.O_CLOEXEC or
            OsConstants.O_NOFOLLOW, 0)
        pinned()
        check(checkNotNull(directory.list()).isEmpty())
        fun child(name: String): File = File(directory, name).also {
            gate("create $name", until)
            check(it.mkdir())
        }
        val work = child("work")
        val temp = child("temp")
        val privateFiles = child("private")
        val endpoint = ContentResolver.wrap(Source())
        val preferences = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) {
            _, method, _ ->
            observe("isolated preferences") {
                check(method.name == "getAll")
                emptyMap<String, Any>()
            }
        } as SharedPreferences
        context = object : ContextWrapper(activity) {
            override fun getFilesDir() = work
            override fun getCacheDir() = temp
            override fun getNoBackupFilesDir() = privateFiles
            override fun getApplicationContext(): Context = this
            override fun getContentResolver(): ContentResolver = endpoint
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                observe("preference namespace") {
                    check(name == "gzphotoeditor.saved_looks.v1" && mode == Context.MODE_PRIVATE)
                    preferences
                }
        }
        store = NativeWorkStore(context)
    }

    private val n = EditDocument()
    private val v = n.copy(grade = Grade(saturation = -.23f, fade = .32f, grain = .20f, vignette = .16f))
    private val g = n.copy(grade = Grade(temperature = .34f, contrast = .13f, vibrance = .22f, highlights = -.14f))
    private val w = n.copy(grade = Grade(contrast = .13f, vibrance = .22f, highlights = -.14f))
    private val t = n.copy(grade = Grade(temperature = .34f, vibrance = .22f))
    private fun state(value: NativeRegularState) = NativeWorkState(rootId, NativeWorkMode.REGULAR, value, null, null)

    private fun setup(source: ((Long) -> ByteArray)? = null) {
        val until = cap()
        gate("setup", until)
        activity = ui.activity
        gate("activity acquired", until)
        bytes = source?.invoke(until) ?: makeGray()
        isolate(until)
        val proof = ProMaskSourceRef(digest(bytes), bytes.size.toLong(), ProPixelSize(64, 64))
        seed = NativeRegularState(ownerId, sourceId, 0L, 1L, uri, n, n, n, n, EditHistory(), null,
            ordinaryOriginalProof = proof)
        storage("seed", until) {
            val blank = store.recover().valueOrFail("empty")
            check(blank == NativeWorkCatalog())
            gate("prepare", until)
            val handle = store.prepare(state(seed)).valueOrFail("prepare")
            try {
                observe("initial acknowledgement") {
                    gate("acknowledge", until)
                    val published = store.acknowledge(blank.revision, handle).valueOrFail("acknowledge")
                    gate("acknowledged", until)
                    check(published.revision == blank.revision + 1)
                    val ref = checkNotNull(published.active).ref
                    check(ref.id == rootId && ref.revision == published.revision)
                    check(store.load(ref).valueOrFail("read seed").state == state(seed))
                    check(store.recover().valueOrFail("confirm seed") == published)
                }
            } finally {
                withContext(NonCancellable) { store.release(handle) }
            }
            check(store.outstandingStageLeasesForTest() == 0)
        }
        gate("before mount", until)
        ui.runOnUiThread {
            observe("mount") {
                gate("mount on Main", until)
                host = checkNotNull(activity.findViewById<ViewGroup>(android.R.id.content))
                check(host.childCount == 0)
                val ctx = AndroidUiDispatcher.Main + family + CoroutineExceptionHandler { _, error ->
                    record(error, "composition")
                }
                val composer = Recomposer(ctx)
                engine = composer
                runner = CoroutineScope(ctx).launch { composer.runRecomposeAndApplyChanges() }
                view = ComposeView(activity)
                view.setParentCompositionContext(composer)
                view.setContent {
                    CompositionLocalProvider(LocalContext provides this@AndroidRegularAutoTest.context) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            DisposableEffect(Unit) {
                                observe("attached") { check(++mounts == 1 && disposals == 0) }
                                onDispose { observe("disposed") { check(++disposals == 1) } }
                            }
                            Box(Modifier.fillMaxSize().testTag(tag), propagateMinConstraints = true) {
                                PhotoEditorScreen(recoverStandaloneRegular = true,
                                    onNativeRestoreStage = installation, registerCollageChildCloseState = registration)
                            }
                        }
                    }
                }
                gate("attach", until)
                activity.setContentView(view)
                token = checkNotNull(view.windowToken)
            }
        }
        gate("mount returned", until)
    }

    private data class Expected(
        val number: Long,
        val doc: EditDocument,
        val history: EditHistory,
        val verifyWhiteBalanceBits: Boolean = false
    )
    private val looks = "Looks"
    private val vintage = "Preset look Vintage"
    private val golden = "Preset look Golden"
    private val none = "No look"
    private val white = "Auto white balance"
    private val tone = "Auto tone"
    private val notices = listOf(white, tone).flatMap { listOf("$it made no changes.", "$it applied") }
    private val owned get() = hasAnyAncestor(hasTestTag(tag))
    private fun tool(name: String) = owned and hasAnyAncestor(hasTestTag("photo-tools")) and hasText(name)
    private fun tile(name: String) = owned and hasAnyAncestor(hasTestTag("regular-look-tiles")) and
        hasContentDescription(name)
    private fun arrow(name: String) = owned and hasAnyAncestor(hasTestTag("workspace-header")) and
        hasContentDescription(name)

    private fun visible(p: Probe, node: SemanticsNode, role: String): Boolean {
        var terms = role
        fun reading(part: String) = p.at("$terms pending=$part")
        reading("bounds")
        val bounds = node.boundsInWindow
        reading("size")
        val size = node.size
        reading("width")
        val width = size.width
        terms += " width=$width>0"
        if (!(width > 0)) return p.measured(terms, false)
        reading("height")
        val height = size.height
        terms += " height=$height>0"
        if (!(height > 0)) return p.measured(terms, false)
        reading("layout for placement")
        val layout = node.layoutInfo
        reading("placement")
        val placed = layout.isPlaced
        terms += " placed=$placed==true"
        if (!placed) return p.measured(terms, false)
        reading("layout for coordinates")
        val owner = node.layoutInfo
        reading("coordinates")
        val coordinates = owner.coordinates
        reading("attachment")
        val attached = coordinates.isAttached
        terms += " attached=$attached==true"
        if (!attached) return p.measured(terms, false)
        reading("bounds width")
        val actualWidth = bounds.width
        terms += " width=$actualWidth"
        reading("expected width")
        val expectedWidth = size.width.toFloat()
        terms += "==$expectedWidth"
        if (!(actualWidth == expectedWidth)) return p.measured(terms, false)
        reading("bounds height")
        val actualHeight = bounds.height
        terms += " height=$actualHeight"
        reading("expected height")
        val expectedHeight = size.height.toFloat()
        terms += "==$expectedHeight"
        if (!(actualHeight == expectedHeight)) return p.measured(terms, false)
        reading("left")
        val left = bounds.left
        terms += " left=$left>=0"
        if (!(left >= 0f)) return p.measured(terms, false)
        reading("top")
        val top = bounds.top
        terms += " top=$top>=0"
        if (!(top >= 0f)) return p.measured(terms, false)
        reading("right")
        val right = bounds.right
        terms += " right=$right"
        reading("width window")
        val horizontal = activity.window
        reading("width decor")
        val horizontalDecor = horizontal.decorView
        reading("decor width")
        val decorWidth = horizontalDecor.width
        terms += "<=$decorWidth"
        if (!(right <= decorWidth)) return p.measured(terms, false)
        reading("bottom")
        val bottom = bounds.bottom
        terms += " bottom=$bottom"
        reading("height window")
        val vertical = activity.window
        reading("height decor")
        val verticalDecor = vertical.decorView
        reading("decor height")
        val decorHeight = verticalDecor.height
        terms += "<=$decorHeight"
        return p.measured(terms, bottom <= decorHeight)
    }

    private fun one(p: Probe, nodes: List<SemanticsNode>, name: String, matcher: SemanticsMatcher): SemanticsNode? {
        p.at("$name count")
        val seen = nodes.filter { matcher.matches(it) }
        if (!p.eq("$name count", 1, seen.size)) return null
        val item = seen.single()
        p.at("$name visible")
        return item.takeIf { p.eq("$name visible", true, visible(p, it, name)) }
    }

    private fun control(p: Probe, nodes: List<SemanticsNode>, name: String, matcher: SemanticsMatcher,
                        enabled: Boolean = true, selected: Boolean? = null): SemanticsNode? {
        val item = one(p, nodes, name, matcher) ?: return null
        if (!p.eq("$name enabled", enabled, SemanticsProperties.Disabled !in item.config)) return null
        if (selected != null && !p.eq("$name selected", selected,
                item.config.getOrNull(SemanticsProperties.Selected))) return null
        if (enabled && !p.eq("$name action", true, item.config.getOrNull(SemanticsActions.OnClick)?.action != null))
            return null
        return item
    }

    private fun live(p: Probe, expected: Expected, pending: ((Boolean?) -> Unit)? = null): Boolean {
        p.at("mounted activity")
        if (!p.eq("installed stages", stages.size, progress) || !p.eq("mounts", 1, mounts) ||
            !p.eq("disposals", 0, disposals) || !p.eq("registrations", 1, registrations) ||
            !p.eq("removals", 0, removals) || !p.eq("running", true, runner?.isActive) ||
            !p.eq("activity resumed", true, activity.lifecycle.currentState == Lifecycle.State.RESUMED) ||
            !p.eq("active content", true, activity.findViewById<ViewGroup>(android.R.id.content) === host) ||
            !p.eq("single view", 1, host.childCount) || !p.eq("same view", true, host.getChildAt(0) === view) ||
            !p.eq("attached", true, view.isAttachedToWindow && view.parent === host) ||
            !p.eq("same token", true, token != null && token === view.windowToken && token === host.windowToken) ||
            !p.eq("focus", true, view.isShown && view.hasWindowFocus())) return false
        p.at("live close state")
        val current = revision?.invoke()
        return p.eq("settled", true, current != null) &&
            p.eq("editor identity", true, current?.editorOwner == ownerId) &&
            p.eq("live revision", expected.number, current?.revision) &&
            p.eq("pending", false, (engine?.hasPendingWork).also { pending?.invoke(it) })
    }

    private fun home(
        p: Probe, nodes: List<SemanticsNode>, expected: Expected, tab: String, pending: ((Boolean?) -> Unit)? = null
    ): Boolean {
        if (!live(p, expected, pending)) return false
        val roots = nodes.filter { hasTestTag(tag).matches(it) }
        if (!p.eq("tagged roots", 1, roots.size)) return false
        val child = roots.single().root as? View
        return p.eq("actual child", true, child != null && child.parent === view &&
            view.childCount == 1 && view.getChildAt(0) === child && child.isAttachedToWindow &&
            child.windowToken === token && child.isShown) &&
            p.eq("foreign roots", 0, nodes.count { it.root !== child }) &&
            p.eq("overlays", 0, nodes.count { (isPopup() or isDialog()).matches(it) }) &&
            control(p, nodes, tab, tool(tab), selected = true) != null &&
            control(p, nodes, "Undo", arrow("Undo"), expected.history.undo.isNotEmpty()) != null &&
            control(p, nodes, "Redo", arrow("Redo"), expected.history.redo.isNotEmpty()) != null
    }

    private fun screen(p: Probe, expected: Expected, tab: String,
                       test: (List<SemanticsNode>) -> Boolean): Boolean {
        p.at("roots")
        val nodes = ui.onAllNodes(SemanticsMatcher("mounted") { true }).fetchSemanticsNodes()
        p.at("Main read")
        return ui.runOnUiThread {
            observe("Main read") {
                gate("sample Main", p.until, retainDriverSample = p.retainDriverSample)
                home(p, nodes, expected, tab) && test(nodes)
            }
        }
    }

    private fun codeOf(doc: EditDocument): String = when (doc) {
        n -> "N"
        v -> "V"
        g -> "G"
        w -> "W"
        t -> "T"
        else -> "other"
    }

    private fun whiteBalanceBits(grade: Grade): Pair<String, String> {
        val temperature = Integer.toHexString(grade.temperature.toRawBits()).padStart(8, '0')
        val tint = Integer.toHexString(grade.tint.toRawBits()).padStart(8, '0')
        return temperature to tint
    }

    private fun probeRecord(
        p: Probe, expected: Expected, tab: String, inspect: ((List<SemanticsNode>) -> Boolean)? = null
    ): Boolean {
        // Recover to an active reference, read its immutable record, then bracket the live UI with that reference.
        p.at("active record")
        val (catalog, actual) = storage("load working", p.until, p.retainDriverSample) {
            val before = store.recover().valueOrFail("recover")
            val ref = checkNotNull(before.active).ref
            check(before.route == NativeWorkMode.REGULAR && ref.id == rootId &&
                before.retiredOwnerIds.isEmpty() && before.drafts.isEmpty())
            gate("read current", p.until, retainDriverSample = p.retainDriverSample)
            val result = store.load(ref)
            when {
                result is NativeWorkResult.Failed && result.reason.name == "STALE" -> before to null
                else -> before to result.valueOrFail("load")
            }
        }
        if (!p.eq("readable current", true, actual != null)) return false
        val loaded = checkNotNull(actual)
        check(loaded.ref == catalog.active?.ref)
        val item = checkNotNull(loaded.state.regular)
        if (!p.eq("same native identity", true, loaded.state == state(item)) ||
            !p.eq("same owner", true, item.ownerId == ownerId) ||
            !p.eq("same source", true, item.sourceId == sourceId && item.uri == uri &&
                item.ordinaryOriginalProof == seed.ordinaryOriginalProof) ||
            !p.eq("source revision", 0L, item.sourceRevision) ||
            !p.eq("stored revision", expected.number, item.contentRevision)) return false
        if (expected.verifyWhiteBalanceBits) {
            p.at("stored white balance Temperature/Tint bits")
            val wantedGrade = expected.doc.grade
            val actualGrade = item.document.grade
            val wantedBits = whiteBalanceBits(wantedGrade)
            val actualBits = whiteBalanceBits(actualGrade)
            if (!p.eq("stored white balance Temperature/Tint bits", wantedBits, actualBits)) return false
        }
        if (!p.eq("document", codeOf(expected.doc), codeOf(item.document)) ||
            !p.eq("undo", expected.history.undo.map(::codeOf), item.history.undo.map(::codeOf)) ||
            !p.eq("redo", expected.history.redo.map(::codeOf), item.history.redo.map(::codeOf)) ||
            !p.eq("full record", true, item == seed.copy(document = expected.doc, history = expected.history,
                contentRevision = expected.number, viewport = item.viewport))) return false
        if (!screen(p, expected, tab) { inspect?.invoke(it) ?: true }) return false
        p.at("active readback")
        val after = storage("confirm working", p.until, p.retainDriverSample) { store.recover().valueOrFail("confirm") }
        return p.eq("stable reference", true, catalog == after)
    }

    private fun stable(expected: Expected, tab: String = looks) {
        await("current record $tab") { p -> probeRecord(p, expected, tab) }
    }

    private fun outcome(nodes: List<SemanticsNode>, command: String): List<Int> =
        notices.flatMapIndexed { i, title ->
            if (title.startsWith(command + " ")) nodes.filter { (owned and hasText(title)).matches(it) }.map { i }
            else emptyList()
        }

    private fun click(label: String, matcher: SemanticsMatcher, before: Expected, tab: String,
                      selected: Boolean? = null, auto: Boolean = false): Long {
        val until = cap()
        dispatch = "$step $label not entered"
        var receiver: SemanticsNode? = null
        await("ready $label", until) { p ->
            screen(p, before, tab) { nodes ->
                receiver = control(p, nodes, label, matcher, selected = selected)
                receiver != null && (!auto || p.eq("prior Auto outcomes", emptyList<Int>(), outcome(nodes, label)))
            }
        }
        val firstNode = checkNotNull(receiver)
        var invoked = false
        var returned = false
        var limit = until
        val current = Probe("current $label", until)
        current.enter()
        observe("transfer $label") {
            dispatch = "$step $label resolving"
            var fresh: SemanticsNode? = null
            ui.onNode(matcher and SemanticsMatcher("same $label") { node ->
                val same = node.id == firstNode.id && node.layoutInfo === firstNode.layoutInfo &&
                    node.root === firstNode.root
                if (same) fresh = node
                same
            }).performSemanticsAction(SemanticsActions.OnClick) { invoke ->
                observe("invoke $label") {
                    check(!invoked)
                    val node = checkNotNull(fresh)
                    val scene = generateSequence(node.parent) { it.parent }.single { hasTestTag(tag).matches(it) }
                    val nodes = arrayListOf(scene)
                    var i = 0
                    while (i < nodes.size) {
                        check(nodes.size < 2048)
                        nodes.addAll(nodes[i++].children)
                    }
                    val same = home(current, nodes, before, tab) &&
                        control(current, nodes, label, matcher, selected = selected)?.let {
                            current.at("receiver layout candidate")
                            val layout = it.layoutInfo
                            current.at("receiver layout target")
                            if (!current.eq("receiver layout identity", true, layout === node.layoutInfo))
                                return@let false
                            current.at("receiver layout=true ID candidate")
                            val id = it.id
                            current.at("receiver layout=true ID target")
                            if (!current.eq("receiver layout=true ID equality", true, id == node.id))
                                return@let false
                            current.at("receiver layout=true ID=true root candidate")
                            val root = it.root
                            current.at("receiver layout=true ID=true root target")
                            current.eq("receiver layout=true ID=true root identity", true, root === node.root)
                        } == true &&
                        (!auto || current.eq("at entry Auto outcomes", emptyList<Int>(), outcome(nodes, label)))
                    current.finish(same)
                    check(same)
                    val admission = gate("dispatch $label", until)
                    if (auto) limit = minOf(until, admission + 4_500L)
                    invoked = true
                    dispatch = "$step $label admitted=$admission cap=$limit no return"
                    val handled = invoke()
                    dispatch = "$step $label callback returned=$handled"
                    gate("callback return $label", limit)
                    check(handled)
                    returned = true
                }
            }
            dispatch += " transfer returned"
            gate("transfer return $label", limit)
            check(invoked && returned)
        }
        return limit
    }

    private data class WbReceiver(val id: Int, val layout: LayoutInfo, val root: RootForTest) {
        fun matches(node: SemanticsNode) = node.id == id && node.layoutInfo === layout && node.root === root
    }

    private inner class WbAttempt(val number: Int, val probe: Probe) {
        var stage = "not entered"
        var validation = false
        var pendingReached = false
        var pending: Boolean? = null
        var sampleAt: Long? = null
        var ready = false
        var admission: Long? = null
        var actionLimit: Long? = null
        var enteredCall = false
        var handled: Boolean? = null
        var bridgeAt: Long? = null
        var deferrable = false
        fun pendingSummary() = "#$number finishAt=${sampleAt ?: "unknown"}"
        fun summary(): String {
            val value = if (pendingReached) pending?.toString() ?: "unknown" else "skipped"
            return "#$number stage=$stage validation=$validation pending=$value sampleAt=$sampleAt ready=$ready " +
                "admission=$admission limit=$actionLimit call=$enteredCall handled=$handled bridgeAt=$bridgeAt " +
                probe.summary()
        }
    }

    private inner class WbAdmission(val deadline: Long) {
        var current: WbAttempt? = null
        var attempts = 0
        var pendingCount = 0
        var firstPending: WbAttempt? = null
        var latestPending: WbAttempt? = null
        var lastCompleted: WbAttempt? = null
        var admittedAt: Long? = null
        var deferredBridges = 0
        var priorBracket: Probe? = null
        var lastAcceptedBracket: Probe? = null

        fun recordPending(attempt: WbAttempt, value: Boolean?) {
            attempt.pendingReached = true
            attempt.pending = value
            if (value == true) {
                pendingCount++
                if (firstPending == null) firstPending = attempt
                latestPending = attempt
            }
        }

        fun summary() = " wbEntry{D=$deadline attempts=$attempts pendingCount=$pendingCount " +
            "firstPending=${firstPending?.pendingSummary()} latestPending=${latestPending?.pendingSummary()} " +
            "lastCompleted=${lastCompleted?.summary()} current=${current?.summary()} " +
            "deferredBridges=$deferredBridges spentAt=$admittedAt bracket=${priorBracket?.summary()} " +
            "lastAcceptedBracket=${lastAcceptedBracket?.summary()}}"
    }

    private fun admitWhiteBalance(operation: WbAdmission, attempt: WbAttempt, label: String) {
        val entry = "dispatch $label"
        site = entry
        val thread = Thread.currentThread()
        check(Looper.myLooper() === Looper.getMainLooper())
        var observedDriverInterrupt = false
        var observedMainInterrupt = false
        var rejectedTime: Long? = null
        val accepted = synchronized(this) {
            observedDriverInterrupt = driver.isInterrupted
            observedMainInterrupt = thread.isInterrupted
            if (observedDriverInterrupt || observedMainInterrupt || primary != null ||
                operation.current !== attempt || operation.admittedAt != null || !attempt.validation ||
                attempt.deferrable || !attempt.ready || attempt.sampleAt == null ||
                !attempt.pendingReached || attempt.pending != false || attempt.enteredCall
            ) {
                false
            } else {
                val time = now()
                if (time >= operation.deadline) {
                    rejectedTime = time
                    false
                } else {
                    operation.admittedAt = time
                    attempt.admission = time
                    attempt.actionLimit = minOf(operation.deadline, time + 4_500L)
                    true
                }
            }
        }
        if (accepted) return
        if (observedDriverInterrupt) restoreInterrupt = true
        if (observedDriverInterrupt || observedMainInterrupt) throw InterruptedException(entry)
        primary?.let { throw it }
        rejectedTime?.let { throw TimeoutException("$entry at=$it limit=${operation.deadline}") }
        error("White balance entry is no longer eligible")
    }

    private fun wbAction(
        p: Probe, nodes: List<SemanticsNode>, original: WbReceiver, matcher: SemanticsMatcher,
        supplied: (() -> Boolean)? = null
    ): Boolean {
        val recipient = one(p, nodes, white, matcher) ?: return false
        if (!p.eq("WB receiver ID", original.id, recipient.id) ||
            !p.eq("WB receiver layout", true, recipient.layoutInfo === original.layout) ||
            !p.eq("WB receiver root", true, recipient.root === original.root)) return false
        p.at("WB current merged configuration")
        val config = recipient.config
        if (!p.eq("WB receiver enabled", true, SemanticsProperties.Disabled !in config)) return false
        val action = config.getOrNull(SemanticsActions.OnClick)?.action
        return p.eq("WB receiver action", true, action != null) &&
            (supplied == null || p.eq("WB delivered action identity", true, action === supplied)) &&
            p.eq("WB prior outcomes", emptyList<Int>(), outcome(nodes, white))
    }

    private fun clickFinalWhiteBalance(before: Expected, tab: String): Long {
        check(Thread.currentThread() === driver && Looper.myLooper() !== Looper.getMainLooper())
        val until = cap()
        val matcher = owned and hasText(white)
        val operation = WbAdmission(until)
        wbEvidence = operation
        dispatch = "$step $white not entered"
        var fixed: WbReceiver? = null
        await("ready $white", until, retainDriverSample = true) { p ->
            screen(p, before, tab) { nodes ->
                val node = control(p, nodes, white, matcher) ?: return@screen false
                val root = node.root
                if (!p.eq("WB original nonnull root", true, root != null) ||
                    !p.eq("prior Auto outcomes", emptyList<Int>(), outcome(nodes, white))
                ) return@screen false
                fixed = WbReceiver(node.id, node.layoutInfo, checkNotNull(root))
                true
            }
        }
        val original = checkNotNull(fixed)
        while (true) {
            if (operation.deferredBridges > 0) {
                val fresh = Probe("WB replacement record", until, retainDriverSample = true)
                operation.priorBracket = fresh
                observe("WB replacement record") {
                    fresh.enter()
                    val same = probeRecord(fresh, before, tab) { wbAction(fresh, it, original, matcher) }
                    fresh.finish(same)
                    check(same)
                    operation.lastAcceptedBracket = fresh
                }
            }
            val validation = Probe("current $white", until, retainDriverSample = true)
            val attempt = WbAttempt(++operation.attempts, validation)
            operation.current = attempt
            observe("transfer $white") {
                validation.enter()
                gate("WB stock fetch", until, retainDriverSample = true)
                attempt.stage = "stock resolving"
                dispatch = "$step $white resolving"
                ui.onNode(matcher and SemanticsMatcher("same $white", original::matches))
                    .performSemanticsAction(SemanticsActions.OnClick) { supplied ->
                        observe("invoke $white") validate@ {
                            check(!attempt.validation && operation.current === attempt && operation.admittedAt == null)
                            attempt.validation = true
                            attempt.stage = "validation entered"
                            gate("WB validation entry", until, retainDriverSample = true)
                            validation.at("WB current merged scene")
                            val nodes = original.root.semanticsOwner.getAllSemanticsNodes(
                                mergingEnabled = true, skipDeactivatedNodes = true
                            )
                            check(nodes.size < 2048)
                            val ready = home(validation, nodes, before, tab) {
                                operation.recordPending(attempt, it)
                            } && wbAction(validation, nodes, original, matcher, supplied)
                            validation.finish(ready) {
                                attempt.sampleAt = it
                                operation.lastCompleted = attempt
                            }
                            if (attempt.pendingReached && attempt.pending == true) {
                                check(!ready && operation.admittedAt == null && !attempt.enteredCall)
                                attempt.deferrable = true
                                attempt.stage = "pending, callback skipped"
                                return@validate
                            }
                            check(ready)
                            attempt.ready = true
                            admitWhiteBalance(operation, attempt, white)
                            attempt.enteredCall = true
                            val handled = supplied()
                            attempt.handled = handled
                            dispatch = "$step $white callback returned=$handled"
                            gate("callback return $white", checkNotNull(attempt.actionLimit), retainDriverSample = true)
                            check(handled)
                        }
                    }
                attempt.stage = if (attempt.validation) "stock returned" else "stock returned without validation"
                dispatch += " transfer returned"
                val bridgeAt = gate("transfer return $white", attempt.actionLimit ?: until, retainDriverSample = true)
                attempt.bridgeAt = bridgeAt
                check(attempt.validation)
                if (!attempt.deferrable) {
                    check(attempt.enteredCall && attempt.handled == true)
                    return checkNotNull(attempt.actionLimit)
                }
                check(operation.admittedAt == null && !attempt.enteredCall && attempt.handled == null)
                operation.deferredBridges++
            }
            observe("WB readiness pause") {
                val before = gate("WB readiness pause", until, retainDriverSample = true)
                attempt.stage = "pause entered"
                Thread.sleep(minOf(20L, until - before))
                attempt.stage = "pause returned"
                gate("WB readiness resume", until, retainDriverSample = true)
            }
        }
    }

    private fun revealTile(name: String, before: Expected, selected: Boolean? = null) {
        val until = cap()
        val index = when (name) { vintage -> 25; golden -> 2; none -> 0; else -> error("tile") }
        val matcher = tile(name)
        val rail = owned and hasTestTag("regular-look-tiles")
        var axis: SemanticsNode? = null
        var scroll = false
        await("$name inventory", until) { p ->
            screen(p, before, looks) { nodes ->
                axis = one(p, nodes, "look rail", rail)
                val hits = nodes.filter { matcher.matches(it) }
                scroll = hits.isEmpty() || hits.size == 1 && !visible(p, hits.single(), "reveal tile")
                axis != null && p.eq("unique or absent", true, hits.size <= 1)
            }
        }
        if (scroll) {
            val original = checkNotNull(axis)
            var invoked = false
            dispatch = "$step reveal $name no entry"
            observe("reveal $name") {
                ui.onNode(rail and SemanticsMatcher("current rail") {
                    it.id == original.id && it.layoutInfo === original.layoutInfo && it.root === original.root
                }).performSemanticsAction(SemanticsActions.ScrollToIndex) { move ->
                    observe("reveal callback") {
                        val p = Probe("rail $name", until)
                        p.enter()
                        val ok = live(p, before)
                        p.finish(ok)
                        check(ok && !invoked)
                        gate("reveal $name", until)
                        invoked = true
                        dispatch = "$step reveal $name no return"
                        val accepted = move(index)
                        dispatch = "$step reveal $name returned=$accepted"
                        gate("reveal returned", until)
                        check(accepted)
                    }
                }
                gate("reveal transfer returned", until)
                check(invoked)
            }
        }
        await("tile $name", until) { p ->
            screen(p, before, looks) { control(p, it, name, matcher, selected = selected) != null }
        }
    }

    private fun look(id: String, name: String, before: Expected, after: Expected) {
        step = id
        revealTile(name, before, false)
        click(name, tile(name), before, looks, selected = false)
        stable(after)
        revealTile(name, after, true)
    }

    private fun history(id: String, name: String, before: Expected, after: Expected, probe: String) {
        step = id
        click(name, arrow(name), before, looks)
        stable(after)
        revealTile(probe, after, false)
    }

    private fun auto(id: String, command: String, before: Expected, after: Expected,
                     preset: String, changed: Boolean, finalAdmission: Boolean = false) {
        step = id
        val tab = if (command == white) "Color" else "Light"
        val wanted = command + if (changed) " applied" else " made no changes."
        check((before != after) == changed)
        click(tab, tool(tab), before, looks)
        stable(before, tab)
        val until = if (finalAdmission) clickFinalWhiteBalance(before, tab)
            else click(command, owned and hasText(command), before, tab, auto = true)
        // A contradictory command result is decisive. Never navigate to obtain a later replacement.
        await("new $command notice", until, retainDriverSample = finalAdmission) { p ->
            screen(p, after, tab) { nodes ->
                val actual = outcome(nodes, command)
                val right = p.eq("notice", listOf(wanted), actual.map { notices[it] })
                if (actual.isNotEmpty() && !right) {
                    p.finish(false)
                    error("Wrong or repeated Auto result")
                }
                right && one(p, nodes, "new message", owned and hasText(wanted)) != null
            }
        }
        stable(after, tab)
        click(looks, tool(looks), after, tab)
        revealTile(preset, after, !changed)
        if (changed) revealTile(none, after, false)
        stable(after)
    }

    private fun actions() {
        val blank = Expected(1, n, EditHistory())
        val first = Expected(2, v, EditHistory(listOf(n), emptyList()))
        val second = Expected(3, g, EditHistory(listOf(n, v), emptyList()))
        val both = Expected(4, v, EditHistory(listOf(n), listOf(g)))
        val redo = Expected(5, g, EditHistory(listOf(n, v), emptyList()))
        val wb = Expected(6, w, EditHistory(listOf(n, v, g), emptyList()))
        val again = Expected(7, g, EditHistory(listOf(n, v), listOf(w)))
        val last = Expected(8, t, EditHistory(listOf(n, v, g), emptyList()))
        step = "installed"
        await("ordered restore") { p -> ui.runOnUiThread { live(p, blank) } }
        stable(blank)
        checkSource()
        look("S01", vintage, blank, first)
        look("S02", golden, first, second)
        history("S03", "Undo", second, both, vintage)
        look("S04", vintage, both, both)
        auto("S05", white, both, both, vintage, false)
        auto("S06", tone, both, both, vintage, false)
        history("S07", "Redo", both, redo, golden)
        look("S08", golden, redo, redo)
        auto("S09", white, redo, wb, golden, true)
        history("S10", "Undo", wb, again, golden)
        look("S11", golden, again, again)
        auto("S12", tone, again, last, golden, true)
        gate("ordered actions complete")
    }

    private fun shutdown() {
        close = "entered"
        duty("drain entry") { gate("drain entry", closing = true) }
        if (::view.isInitialized) duty("owner release") {
            gate("Main release admission", closing = true)
            ui.runOnUiThread {
                duty("dispose") {
                    gate("dispose", closing = true)
                    close = "dispose no return"
                    view.disposeComposition()
                    close = "dispose returned"
                    gate("after disposal", closing = true)
                }
                duty("detach") {
                    check(view.parent === host && host.childCount == 1 && host.getChildAt(0) === view)
                    check(host === activity.findViewById<ViewGroup>(android.R.id.content))
                    check(token != null && token === view.windowToken && token === host.windowToken)
                    gate("detach", closing = true)
                    close = "detach no return"
                    host.removeView(view)
                    close = "detach returned"
                    gate("after detach", closing = true)
                    check(!view.hasComposition && !view.isAttachedToWindow && view.parent == null && host.childCount == 0)
                    check(mounts == 1 && disposals == 1 && registrations == 1 && removals == 1 && revision == null)
                }
            }
            gate("Main release returned", closing = true)
        }
        duty("cancel composer") { engine?.cancel() }
        duty("cancel family") { family.cancel() }
        duty("join") {
            val local = now() + 10_000L
            while (true) {
                val start = gate("join", closing = true)
                val limit = minOf(local, if (primary == null) end else drain)
                close = "join start=$start limit=$limit"
                if (start >= limit) throw TimeoutException(close)
                try {
                    val done = stopped.await(limit - start, TimeUnit.MILLISECONDS)
                    val after = now()
                    close += " returned=$done at=$after"
                    if (!done || after >= limit) throw TimeoutException(close)
                    break
                } catch (interrupted: InterruptedException) {
                    record(interrupted, "join interrupted")
                }
            }
            check(family.isCompleted && runner?.isCompleted == true &&
                engine?.currentState?.value == Recomposer.State.ShutDown)
            gate("joined", closing = true)
            joined = true
        }
        if (joined && ::store.isInitialized) duty("retired handles") {
            val before = gate("retired handles", closing = true)
            val limit = minOf(before + 10_000L, if (primary == null) end else drain)
            val handles = runBlocking { withTimeout(limit - before) { store.outstandingStageLeasesForTest() } }
            close += " leases=$handles"
            check(handles == 0)
            checkSource()
            check(now() < limit)
            gate("handles checked", closing = true)
        }
    }

    private data class Entry(val file: File, val id: Key, val folder: Boolean, val sha: String?)
    private fun inventory(): List<Entry> {
        pinned()
        val directories = setOf("", "work", "private", "temp", "work/gz_pro_projects", "work/gz-photo-projects-v2",
            "work/native-work-v1", "work/native-work-v1/manifests", "work/native-work-v1/records")
        val catalog = "work/native-work-v1/catalog.json"
        val byHash = Regex("work/native-work-v1/(records/[0-9a-f]{64}[.]raw|manifests/[0-9a-f]{64}[.]json)")
        val result = mutableListOf<Entry>()
        fun scan(f: File, name: String) {
            gate("inventory")
            check(result.size < 128)
            if (name in directories) {
                val id = key(f, true)
                for (child in checkNotNull(f.listFiles()).sortedBy { it.name }) {
                    scan(child, if (name.isEmpty()) child.name else "$name/" + child.name)
                }
                result += Entry(f, id, true, null)
            } else {
                check(name == catalog || byHash.matches(name))
                val id = key(f, false)
                check(f.length() in 1L..1_048_576L)
                val sha = digest(f.readBytes())
                if (name != catalog) check(f.nameWithoutExtension == sha)
                result += Entry(f, id, false, sha)
            }
        }
        scan(directory, "")
        check(result.any { it.file == File(directory, catalog) })
        return result
    }

    private fun retire() {
        try {
            if (primary != null) return
            gate("release before")
            check(complete && joined && disposals == 1 && revision == null && removals == 1)
            checkSource()
            gate("private scratch")
            val items = inventory()
            check(inventory() == items)
            val left = items.map { it.file }.toMutableSet()
            for ((index, item) in items.withIndex()) {
                close = "item $index of " + items.size
                gate("retirement prefix")
                pinned()
                val f = item.file
                if (f != directory) {
                    val parent = checkNotNull(f.parentFile)
                    check(key(parent, true) == items.single { it.file == parent }.id)
                    check(checkNotNull(parent.listFiles()).toSet() == left.filter { it.parentFile == parent }.toSet())
                }
                check(key(f, item.folder) == item.id)
                if (item.folder) check(checkNotNull(f.list()).isEmpty())
                else check(f.length() in 1L..1_048_576L && digest(f.readBytes()) == item.sha)
                check(key(f, item.folder) == item.id)
                gate("remove $index")
                close += " admitted"
                Files.delete(f.toPath())
                close += " returned"
                gate("removed $index")
                check(Files.notExists(f.toPath(), NOFOLLOW_LINKS))
                check(left.remove(f))
            }
            check(left.isEmpty())
            close += " verified absent"
        } catch (t: Throwable) {
            record(t, "scratch prefix")
            throw t
        } finally {
            duty("release pin") { directoryPin?.let { Os.close(it) }; directoryPin = null }
        }
    }

    @Test
    fun ordinaryAutoPreservesVintageAndChangesGolden() {
        try {
            observe("ordered body") {
                check(Thread.currentThread() === driver && Looper.myLooper() !== Looper.getMainLooper())
                setup()
                actions()
                complete = true
            }
        } finally {
            shutdown()
        }
        gate("test body handback")
    }

    @Test
    fun ordinaryAutoWhiteBalanceAppliesExactNonzeroGoldenGrade() {
        try {
            observe("nonzero white balance body") {
                check(Thread.currentThread() === driver && Looper.myLooper() !== Looper.getMainLooper())
                setup(::makeTintedReference)
                val blank = Expected(1, n, EditHistory())
                val first = Expected(2, v, EditHistory(listOf(n), emptyList()))
                val second = Expected(3, g, EditHistory(listOf(n, v), emptyList()))
                val graded = g.copy(grade = g.grade.copy(
                    temperature = Float.fromBits(0x3e60e0e4),
                    tint = Float.fromBits(0x3d90908a)
                ))
                val corrected = Expected(4, graded, EditHistory(listOf(n, v, g), emptyList()),
                    verifyWhiteBalanceBits = true)
                step = "installed"
                await("ordered restore") { p -> ui.runOnUiThread { live(p, blank) } }
                stable(blank)
                checkSource()
                look("S01", vintage, blank, first)
                look("S02", golden, first, second)
                auto("WB", white, second, corrected, golden, true, finalAdmission = true)
                gate("ordered actions complete")
                complete = true
            }
        } finally {
            shutdown()
        }
        gate("test body handback")
    }
}
