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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.boundsInWindow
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
    private var complete = false
    private var joined = false

    private enum class LooksPlacementPhase { INITIAL_LOOKS, LIGHT, RETURNED_LOOKS }

    private data class LooksCount(val wanted: Int, val merged: Int, val raw: Int)

    private data class LooksCounts(
        val save: LooksCount? = null,
        val lookFiles: LooksCount? = null,
        val toolsRail: LooksCount? = null,
        val looksRail: LooksCount? = null
    )

    private data class LooksPlacementSample(
        val requested: Int,
        val cap: Long,
        val enteredAt: Long?,
        val reached: String,
        val firstMismatch: String?,
        val counts: LooksCounts,
        val localCensus: Boolean?,
        val confirmationRequested: Boolean,
        val bracketMatched: Boolean?,
        val finishedAt: Long?,
        val sampleOk: Boolean?,
        val timing: String?,
        val returnGateAt: Long?
    )

    private data class LooksPlacementPhaseReport(
        val current: LooksPlacementSample,
        val priorReturned: LooksPlacementSample?,
        val firstMismatch: LooksPlacementSample?
    )

    private data class LooksPlacementReport(
        val initialLooks: LooksPlacementPhaseReport? = null,
        val light: LooksPlacementPhaseReport? = null,
        val returnedLooks: LooksPlacementPhaseReport? = null
    )

    @Volatile private var looksPlacementReport: LooksPlacementReport? = null
    private var firstLooksPlacementReport: LooksPlacementReport? = null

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
            val placementAtFirst = looksPlacementReport
            primary = t
            firstLooksPlacementReport = placementAtFirst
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

    private fun gate(label: String, until: Long = end, closing: Boolean = false): Long {
        site = label
        val thread = Thread.currentThread()
        if (driver.isInterrupted || thread.isInterrupted) {
            if (driver.isInterrupted) restoreInterrupt = true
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
    private inner class Probe(
        val label: String,
        val until: Long,
        private val looksPhase: LooksPlacementPhase? = null
    ) {
        private var count = 0
        private var initial = "-"
        private var latestRefusal = "-"
        private var last = "-"
        private var visibility = ""
        private var current = "not entered"
        private var read = "none"
        private var mismatch: String? = null
        private var looksRequested = 0
        private var looksEnteredAt: Long? = null
        private var looksCounts: LooksCounts? = null
        private var looksCensus: Boolean? = null
        private var looksConfirmationRequested = false
        private var looksBracket: Boolean? = null
        private var looksFinishedAt: Long? = null
        private var looksSampleOk: Boolean? = null
        private var looksTiming: String? = null
        private var looksReturnGateAt: Long? = null
        private var priorLooksReturned: LooksPlacementSample? = null
        private var firstLooksMismatch: LooksPlacementSample? = null

        private fun publishLooks() {
            val phase = looksPhase ?: return
            val counts = looksCounts ?: return
            val currentSample = LooksPlacementSample(
                looksRequested, until, looksEnteredAt, read, mismatch, counts,
                looksCensus, looksConfirmationRequested, looksBracket, looksFinishedAt,
                looksSampleOk, looksTiming, looksReturnGateAt
            )
            if (firstLooksMismatch == null && mismatch != null) firstLooksMismatch = currentSample
            val evidence = LooksPlacementPhaseReport(currentSample, priorLooksReturned, firstLooksMismatch)
            val report = looksPlacementReport ?: LooksPlacementReport()
            looksPlacementReport = when (phase) {
                LooksPlacementPhase.INITIAL_LOOKS -> report.copy(initialLooks = evidence)
                LooksPlacementPhase.LIGHT -> report.copy(light = evidence)
                LooksPlacementPhase.RETURNED_LOOKS -> report.copy(returnedLooks = evidence)
            }
            if (looksReturnGateAt != null) priorLooksReturned = currentSample
        }

        fun publish() {
            window = "$label cap=$until n=$count first=$initial latestRefusal=$latestRefusal " +
                "last=$last current=$current read=$read"
            publishLooks()
        }
        fun enter() {
            current = "no entry"
            read = "-"
            mismatch = null
            visibility = ""
            if (looksPhase != null) {
                looksRequested = count + 1
                looksEnteredAt = null
                looksCounts = LooksCounts()
                looksCensus = null
                looksConfirmationRequested = false
                looksBracket = null
                looksFinishedAt = null
                looksSampleOk = null
                looksTiming = null
                looksReturnGateAt = null
            }
            publish()
            val t = gate("$label entry", until)
            count++
            current = "incomplete from $t"
            if (looksPhase != null) looksEnteredAt = t
            publish()
        }

        fun looksCount(label: String, name: String, wanted: Int, merged: Int, raw: Int): Boolean {
            val counts = looksCounts
            if (counts != null) {
                val fact = LooksCount(wanted, merged, raw)
                looksCounts = when (name) {
                    "Save my look" -> counts.copy(save = fact)
                    "Look files…" -> counts.copy(lookFiles = fact)
                    "photo-tools" -> counts.copy(toolsRail = fact)
                    "regular-look-tiles" -> counts.copy(looksRail = fact)
                    else -> counts
                }
            }
            return eq(label, listOf(wanted, wanted), listOf(merged, raw))
        }

        fun looksCensusReturned(value: Boolean) {
            if (looksPhase == null) return
            looksCensus = value
            publishLooks()
        }

        fun looksConfirmationRequested() {
            if (looksPhase == null) return
            looksConfirmationRequested = true
            publishLooks()
        }

        fun looksBracketReturned(matched: Boolean) {
            if (looksPhase == null) return
            looksBracket = matched
            publishLooks()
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
        fun finish(ok: Boolean) {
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
            if (looksPhase != null) {
                looksFinishedAt = t
                looksSampleOk = ok
                looksTiming = disposition
            }
            publish()
            val returned = gate("$label sample returned", until)
            if (looksPhase != null) {
                looksReturnGateAt = returned
                publishLooks()
            }
        }
    }

    private fun await(
        label: String, until: Long = cap(), looksPhase: LooksPlacementPhase? = null, test: (Probe) -> Boolean
    ) {
        val p = Probe(label, until, looksPhase)
        observe(label) {
            while (true) {
                p.enter()
                val ok = test(p)
                p.finish(ok)
                if (ok) break
                val before = gate("$label pause", until)
                Thread.sleep(minOf(20L, until - before))
                gate("$label resume", until)
            }
        }
    }

    private val family = SupervisorJob()
    private val stopped = CountDownLatch(1)
    init { family.invokeOnCompletion { stopped.countDown() } }

    private fun <T> storage(label: String, until: Long, action: suspend () -> T): T = observe(label) {
        val before = gate(label, until)
        val result = runBlocking(family) { withTimeout(until - before) { action() } }
        gate("$label returned", until)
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
                        val looksReport = looksPlacementReport
                        val report = "first=$first total=$end phase=$phase current=$window step=$step " +
                            "input=$dispatch close=$close joined=$joined body=$complete" +
                            (if (looksReport == null) ""
                            else " looksAtFirst=$firstLooksPlacementReport looksFinal=$looksReport")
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

    private fun setup() {
        val until = cap()
        gate("setup", until)
        activity = ui.activity
        gate("activity acquired", until)
        bytes = makeGray()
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

    private data class Expected(val number: Long, val doc: EditDocument, val history: EditHistory)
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

    private fun live(p: Probe, expected: Expected): Boolean {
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
            p.eq("pending", false, engine?.hasPendingWork)
    }

    private fun home(p: Probe, nodes: List<SemanticsNode>, expected: Expected, tab: String): Boolean {
        if (!live(p, expected)) return false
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
                gate("sample Main", p.until)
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

    private fun probeRecord(
        p: Probe, expected: Expected, tab: String, inspect: (List<SemanticsNode>) -> Boolean = { true }
    ): Boolean {
        // Recover to an active reference, read its immutable record, then bracket the live UI with that reference.
        p.at("active record")
        val (catalog, actual) = storage("load working", p.until) {
            val before = store.recover().valueOrFail("recover")
            val ref = checkNotNull(before.active).ref
            check(before.route == NativeWorkMode.REGULAR && ref.id == rootId &&
                before.retiredOwnerIds.isEmpty() && before.drafts.isEmpty())
            gate("read current", p.until)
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
            !p.eq("stored revision", expected.number, item.contentRevision) ||
            !p.eq("document", codeOf(expected.doc), codeOf(item.document)) ||
            !p.eq("undo", expected.history.undo.map(::codeOf), item.history.undo.map(::codeOf)) ||
            !p.eq("redo", expected.history.redo.map(::codeOf), item.history.redo.map(::codeOf)) ||
            !p.eq("full record", true, item == seed.copy(document = expected.doc, history = expected.history,
                contentRevision = expected.number, viewport = item.viewport))) return false
        if (!screen(p, expected, tab, inspect)) return false
        p.at("active readback")
        p.looksConfirmationRequested()
        val after = storage("confirm working", p.until) { store.recover().valueOrFail("confirm") }
        val matches = catalog == after
        p.looksBracketReturned(matches)
        return p.eq("stable reference", true, matches)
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
                      selected: Boolean? = null, auto: Boolean = false, unselectedTab: Boolean = false): Long {
        val until = cap()
        dispatch = "$step $label not entered"
        var receiver: SemanticsNode? = null
        await("ready $label", until) { p ->
            screen(p, before, tab) { nodes ->
                receiver = control(p, nodes, label, matcher, selected = selected)
                val current = receiver
                current != null &&
                    (!unselectedTab || p.eq("target tab selected", false,
                        current.config.getOrNull(SemanticsProperties.Selected) == true)) &&
                    (!auto || p.eq("prior Auto outcomes", emptyList<Int>(), outcome(nodes, label)))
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
                            if (unselectedTab && !current.eq("entry target tab selected", false,
                                    it.config.getOrNull(SemanticsProperties.Selected) == true)) return@let false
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
                     preset: String, changed: Boolean) {
        step = id
        val tab = if (command == white) "Color" else "Light"
        val wanted = command + if (changed) " applied" else " made no changes."
        check((before != after) == changed)
        click(tab, tool(tab), before, looks)
        stable(before, tab)
        val until = click(command, owned and hasText(command), before, tab, auto = true)
        // A contradictory command result is decisive. Never navigate to obtain a later replacement.
        await("new $command notice", until) { p ->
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

    private fun captionText(node: SemanticsNode, caption: String): Boolean =
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == caption }

    private fun hasClick(node: SemanticsNode): Boolean =
        node.config.getOrNull(SemanticsActions.OnClick)?.action != null

    private fun samePlacementNode(left: SemanticsNode, right: SemanticsNode): Boolean =
        left.root === right.root && left.id == right.id && left.layoutInfo === right.layoutInfo

    private fun captionReceivers(
        p: Probe, merged: List<SemanticsNode>, raw: List<SemanticsNode>, caption: String, wanted: Int
    ): List<SemanticsNode>? {
        p.at("$caption merged action census")
        val exposed = merged.filter { captionText(it, caption) && hasClick(it) }
        p.at("$caption raw text and action census")
        val rawOwners = raw.filter { captionText(it, caption) }.map { text ->
            generateSequence(text) { it.parent }.firstOrNull(::hasClick)
        }
        val actions = rawOwners.filterNotNull().distinctBy { it.id }
        if (!p.eq("$caption current action attachment", true, (exposed + actions).all {
                it.layoutInfo.isAttached && !it.layoutInfo.isDeactivated
            })) return null
        if (!p.looksCount("$caption action counts merged/raw", caption, wanted, exposed.size, actions.size) ||
            !p.eq("$caption raw orphan count", 0, rawOwners.count { it == null }) ||
            !p.eq("$caption merged/raw identity", true, exposed.all { action ->
                actions.count { samePlacementNode(action, it) } == 1
            })) return null
        return exposed
    }

    private fun placementRail(
        p: Probe, merged: List<SemanticsNode>, raw: List<SemanticsNode>, railTag: String, wanted: Int
    ): List<SemanticsNode>? {
        p.at("$railTag current merged/raw anchors")
        val label = hasTestTag(railTag)
        val anchors = merged.filter { label.matches(it) }
        val exactRaw = raw.filter { label.matches(it) }
        if (!p.looksCount("$railTag anchor counts merged/raw", railTag, wanted, anchors.size, exactRaw.size)) return null
        if (wanted == 0) return anchors
        val anchor = anchors.single()
        if (!p.eq("$railTag merged/raw identity", true, samePlacementNode(anchor, exactRaw.single())) ||
            !p.eq("$railTag active placed rail", true, anchor.layoutInfo.isAttached &&
                anchor.layoutInfo.isPlaced && !anchor.layoutInfo.isDeactivated) ||
            !p.eq("$railTag horizontal range", true,
                anchor.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange) != null) ||
            !p.eq("$railTag scroll action present", true,
                anchor.config.getOrNull(SemanticsActions.ScrollToIndex)?.action != null)) return null
        return anchors
    }

    private fun layoutPath(layout: LayoutInfo): Sequence<LayoutInfo> =
        generateSequence(layout) { it.parentInfo }

    private fun branchInDeck(layout: LayoutInfo, deck: LayoutInfo): LayoutInfo? =
        layoutPath(layout).takeWhile { it !== deck }.lastOrNull()?.takeIf { it.parentInfo === deck }

    private fun placementBounds(p: Probe, label: String, layout: LayoutInfo): Rect? {
        p.at("$label layout before bounds")
        if (!p.eq("$label active attached placed", true,
                layout.isAttached && layout.isPlaced && !layout.isDeactivated)) return null
        val coordinates = layout.coordinates
        if (!p.eq("$label coordinates attached", true, coordinates.isAttached)) return null
        p.at("$label unclipped window bounds")
        val bounds = coordinates.boundsInWindow(clipBounds = false)
        return bounds.takeIf {
            p.eq("$label finite positive bounds", true, bounds.left.isFinite() && bounds.top.isFinite() &&
                bounds.right.isFinite() && bounds.bottom.isFinite() &&
                bounds.width > 0f && bounds.height > 0f)
        }
    }

    @Suppress("DEPRECATION")
    private fun shownPlacementAction(p: Probe, label: String, node: SemanticsNode, raw: List<SemanticsNode>): Boolean {
        p.at("$label semantic exposure")
        val rawAction = raw.single { samePlacementNode(node, it) }
        val rawLabels = raw.filter { entry ->
            captionText(entry, label) && generateSequence(entry) { it.parent }
                .firstOrNull(::hasClick)?.let { samePlacementNode(it, rawAction) } == true
        }
        val hidden = (listOf(rawAction) + rawLabels).any { entry ->
            generateSequence(entry) { it.parent }.any {
                SemanticsProperties.HideFromAccessibility in it.config ||
                    SemanticsProperties.InvisibleToUser in it.config
            }
        }
        return p.eq("$label semantically hidden", false, hidden) &&
            p.eq("$label enabled", true, SemanticsProperties.Disabled !in node.config) &&
            p.eq("$label full exposure", true, visible(p, node, label))
    }

    private fun looksPlacement(
        p: Probe, expected: Expected, tab: String, nodes: List<SemanticsNode>
    ): Boolean {
        val root = checkNotNull(nodes.single { hasTestTag(tag).matches(it) }.root)
        p.at("current owned merged semantics")
        val merged = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true, skipDeactivatedNodes = true)
        p.at("current owned unmerged semantics")
        val raw = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false, skipDeactivatedNodes = true)
        if (!p.eq("current raw root", true, raw.all { it.root === root }) ||
            !home(p, merged, expected, tab)) return false
        val wanted = if (tab == looks) 1 else 0
        val save = captionReceivers(p, merged, raw, "Save my look", wanted) ?: return false
        val files = captionReceivers(p, merged, raw, "Look files…", wanted) ?: return false
        val tools = placementRail(p, merged, raw, "photo-tools", 1)?.single() ?: return false
        val tiles = placementRail(p, merged, raw, "regular-look-tiles", wanted) ?: return false
        val otherTab = if (tab == looks) "Light" else looks
        p.at("other tab current selection")
        val other = merged.filter { tool(otherTab).matches(it) }
        if (!p.eq("other tab count", 1, other.size) ||
            !p.eq("other tab selected", false,
                other.single().config.getOrNull(SemanticsProperties.Selected) == true)) return false
        if (wanted == 0) {
            if (!p.eq("Light Auto tone raw caption count", 1, raw.count { captionText(it, tone) })) return false
            val autoTone = captionReceivers(p, merged, raw, tone, 1)?.single() ?: return false
            val toolsLayout = tools.layoutInfo
            val deck = toolsLayout.parentInfo
            if (!p.eq("Light Auto tone separate owned dock child", true, owned.matches(autoTone) &&
                    deck != null && autoTone.layoutInfo.parentInfo === deck &&
                    !samePlacementNode(autoTone, tools))) return false
            val toneBounds = placementBounds(p, tone, autoTone.layoutInfo) ?: return false
            val toolsBounds = placementBounds(p, "tools rail", toolsLayout) ?: return false
            return p.eq("Light Auto tone above tools rail", true, toneBounds.bottom <= toolsBounds.top) &&
                shownPlacementAction(p, tone, autoTone, raw)
        }

        val saveNode = save.single()
        val filesNode = files.single()
        if (!p.eq("Look files current tag", true, hasTestTag("regular-look-files").matches(filesNode)) ||
            !p.eq("distinct command receivers", true, !samePlacementNode(saveNode, filesNode))) return false
        val commandRow = saveNode.layoutInfo.parentInfo
        if (!p.eq("shared command row", true, commandRow != null &&
                commandRow === filesNode.layoutInfo.parentInfo)) return false
        checkNotNull(commandRow)
        val tileLayout = tiles.single().layoutInfo
        val toolsLayout = tools.layoutInfo
        p.at("current deck ancestry")
        val deck = layoutPath(tileLayout).firstOrNull { candidate ->
            layoutPath(toolsLayout).any { it === candidate }
        }
        if (!p.eq("current rail deck present", true, deck != null)) return false
        checkNotNull(deck)
        val commandBranch = branchInDeck(commandRow, deck)
        val tilesBranch = branchInDeck(tileLayout, deck)
        val toolsBranch = branchInDeck(toolsLayout, deck)
        if (!p.eq("three separate deck branches", true, commandBranch != null && tilesBranch != null &&
                toolsBranch != null && commandBranch !== tilesBranch && commandBranch !== toolsBranch &&
                tilesBranch !== toolsBranch)) return false
        val rowBounds = placementBounds(p, "command row", commandRow) ?: return false
        val tilesBounds = placementBounds(p, "Looks rail", tileLayout) ?: return false
        val toolsBounds = placementBounds(p, "tools rail", toolsLayout) ?: return false
        return p.eq("command row above Looks rail", true, rowBounds.bottom <= tilesBounds.top) &&
            p.eq("Looks rail above tools rail", true, tilesBounds.bottom <= toolsBounds.top) &&
            shownPlacementAction(p, "Save my look", saveNode, raw) &&
            shownPlacementAction(p, "Look files…", filesNode, raw)
    }

    private fun stableLooksPlacement(expected: Expected, tab: String, phase: LooksPlacementPhase) {
        await("current $tab placement", looksPhase = phase) { p ->
            var placement: Boolean? = null
            val stable = probeRecord(p, expected, tab) { nodes ->
                val result = looksPlacement(p, expected, tab, nodes)
                placement = result
                p.looksCensusReturned(result)
                true
            }
            if (!stable) return@await false
            val matched = checkNotNull(placement)
            if (!matched) {
                p.finish(false)
                error("Wrong placement in settled $tab")
            }
            true
        }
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
    fun ordinaryGoldenLooksPlacementStaysInLooksAcrossLightAndReturn() {
        try {
            observe("Golden Looks placement body") {
                check(Thread.currentThread() === driver && Looper.myLooper() !== Looper.getMainLooper())
                setup()
                val blank = Expected(1, n, EditHistory())
                val first = Expected(2, v, EditHistory(listOf(n), emptyList()))
                val goldenState = Expected(3, g, EditHistory(listOf(n, v), emptyList()))
                step = "installed"
                await("ordered restore") { p -> ui.runOnUiThread { live(p, blank) } }
                stable(blank)
                checkSource()
                look("S01", vintage, blank, first)
                look("S02", golden, first, goldenState)
                step = "Golden Looks initial"
                stableLooksPlacement(goldenState, looks, LooksPlacementPhase.INITIAL_LOOKS)
                step = "Golden Light"
                click("Light", tool("Light"), goldenState, looks, unselectedTab = true)
                stableLooksPlacement(goldenState, "Light", LooksPlacementPhase.LIGHT)
                step = "Golden Looks return"
                click(looks, tool(looks), goldenState, "Light", unselectedTab = true)
                stableLooksPlacement(goldenState, looks, LooksPlacementPhase.RETURNED_LOOKS)
                gate("Golden Looks placement complete")
                complete = true
            }
        } finally {
            shutdown()
        }
        gate("test body handback")
    }
}
