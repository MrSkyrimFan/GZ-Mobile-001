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

    private val seenSecondaryFailures = java.util.IdentityHashMap<Throwable, Unit>()
    private val checkedDriverCauses = java.util.IdentityHashMap<Throwable, Unit>()

    @Synchronized private fun claimFault(t: Throwable, where: String, composeTimeout: Boolean) {
        val prior = primary
        if (prior == null) {
            primary = t
            // Keep deadline initialization under the same lock. A failed clock leaves drain closed.
            try { drain = minOf(end + 15_000L, now() + 15_000L) } catch (_: Throwable) { }
            firstLooksPlacementReport = looksPlacementReport
            try {
                val label = if (composeTimeout) "$where ComposeTimeout" else where
                first = "$label step=$step site=$site phase=$phase input=$dispatch wait=$window"
            } catch (_: Throwable) { /* The exact primary is already stored. */ }
        } else if (prior !== t) {
            try {
                if (seenSecondaryFailures.put(t, Unit) == null && prior.suppressed.none { it === t }) {
                    prior.addSuppressed(t)
                }
            } catch (_: Throwable) { /* The original remains primary. */ }
        }
    }

    @Synchronized private fun firstDriverCause(t: Throwable): Boolean =
        checkedDriverCauses.put(t, Unit) == null

    @Synchronized private fun failureDeadline(): Long = if (primary == null) end else drain

    private fun record(t: Throwable, where: String, composeTimeout: Boolean = false) {
        claimFault(t, where, composeTimeout)
        try {
            if (::driver.isInitialized && Thread.currentThread() === driver &&
                (driver.isInterrupted || t is InterruptedException ||
                    firstDriverCause(t) && t.cause is InterruptedException)) {
                restoreInterrupt = true
            }
        } catch (_: Throwable) { /* A failing cause probe cannot replace the original. */ }
    }

    private inline fun <T> observe(label: String, body: () -> T): T {
        try {
            return body()
        } catch (t: ComposeTimeoutException) {
            record(t, label, composeTimeout = true)
            throw t
        } catch (t: Throwable) {
            record(t, label)
            throw t
        }
    }

    private fun duty(label: String, action: () -> Unit) {
        try { observe(label, action) } catch (_: Throwable) { /* Continue independent release. */ }
    }

    private data class ClosingBudget(val failed: Boolean, val limit: Long)

    @Synchronized private fun closingBudget(until: Long): ClosingBudget =
        if (primary == null) ClosingBudget(false, until) else ClosingBudget(true, drain)

    private fun fixedCut(label: String, limit: Long): Long {
        site = label
        val at = now()
        if (at >= limit) throw TimeoutException("$label at=$at limit=$limit")
        return at
    }

    private fun gate(label: String, until: Long = end, closing: Boolean = false): Long {
        site = label
        val thread = Thread.currentThread()
        if (driver.isInterrupted || thread.isInterrupted) {
            if (driver.isInterrupted) restoreInterrupt = true
            record(InterruptedException(label), label)
            if (closing && thread === driver) Thread.interrupted()
        }
        if (closing) {
            val budget = closingBudget(until)
            val at = now()
            if (budget.failed) {
                if (at >= budget.limit) throw TimeoutException("drain ended at=$at limit=${budget.limit}")
                return at
            }
            if (primary == null) {
                if (at < budget.limit) return at
                record(TimeoutException("$label at=$at limit=${budget.limit}"), label)
            }
            // A first fault can arrive after the healthy snapshot, including during now().
            val drainLimit = failureDeadline()
            return fixedCut("$label failure drain", drainLimit)
        }
        primary?.let { throw it }
        val at = now()
        if (at >= until) {
            record(TimeoutException("$label at=$at limit=$until"), label)
            throw checkNotNull(primary)
        }
        primary?.let { throw it }
        return at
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
        gate(label, until)
        val result = runBlocking(family) {
            val consumedAt = gate("$label storage budget", until)
            withTimeout(until - consumedAt) {
                gate("$label storage invocation", until)
                action()
            }
        }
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
                    gate("read acknowledged seed", until)
                    check(store.load(ref).valueOrFail("read seed").state == state(seed))
                    gate("confirm acknowledged seed", until)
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

    private fun live(p: Probe, expected: Expected, readRevision: (() -> CollageChildRevision?)? = null): Boolean {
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
        val current = if (readRevision == null) revision?.invoke() else readRevision()
        if (readRevision != null) gate("Frame passive revision follow-through", p.until)
        return p.eq("settled", true, current != null) &&
            p.eq("editor identity", true, current?.editorOwner == ownerId) &&
            p.eq("live revision", expected.number, current?.revision) &&
            p.eq("pending", false, engine?.hasPendingWork)
    }

    private fun home(
        p: Probe, nodes: List<SemanticsNode>, expected: Expected, tab: String,
        deckWitness: (() -> Boolean)? = null,
        readRevision: (() -> CollageChildRevision?)? = null,
    ): Boolean {
        if (!live(p, expected, readRevision)) return false
        if (readRevision != null) gate("Frame independent scene reads", p.until)
        val roots = nodes.filter { hasTestTag(tag).matches(it) }
        if (!p.eq("tagged roots", 1, roots.size)) return false
        val child = roots.single().root as? View
        return p.eq("actual child", true, child != null && child.parent === view &&
            view.childCount == 1 && view.getChildAt(0) === child && child.isAttachedToWindow &&
            child.windowToken === token && child.isShown) &&
            p.eq("foreign roots", 0, nodes.count { it.root !== child }) &&
            p.eq("overlays", 0, nodes.count { (isPopup() or isDialog()).matches(it) }) &&
            (deckWitness?.invoke() ?: (control(p, nodes, tab, tool(tab), selected = true) != null)) &&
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
        p: Probe, expected: Expected, tab: String, frameWitness: FrameDeckProof? = null,
        inspect: (List<SemanticsNode>) -> Boolean = { true },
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
        val visible = if (frameWitness == null) screen(p, expected, tab, inspect)
            else frameScreen(p, expected, tab, frameWitness, inspect)
        if (!visible) return false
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
                    close = "dispose prepared, entry unobserved"
                    gate("dispose", closing = true)
                    view.disposeComposition()
                    val returned = now()
                    close = "dispose returned at=$returned"
                    gate("after disposal", closing = true)
                }
                duty("detach") {
                    gate("detach owner read", closing = true)
                    check(view.parent === host && host.childCount == 1 && host.getChildAt(0) === view)
                    check(host === activity.findViewById<ViewGroup>(android.R.id.content))
                    check(token != null && token === view.windowToken && token === host.windowToken)
                    close = "detach prepared, entry unobserved"
                    gate("detach", closing = true)
                    host.removeView(view)
                    val returned = now()
                    close = "detach returned at=$returned"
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
                gate("join", closing = true)
                close = "join prepared, wait entry unobserved"
                val limit = minOf(local, failureDeadline())
                try {
                    val start = fixedCut("join wait", limit)
                    val done = stopped.await(limit - start, TimeUnit.MILLISECONDS)
                    val after = now()
                    close = "join start=$start limit=$limit returned=$done at=$after"
                    if (!done || after >= limit) throw TimeoutException(close)
                    break
                } catch (interrupted: InterruptedException) {
                    record(interrupted, "join interrupted")
                }
            }
            gate("join terminal reads", closing = true)
            check(family.isCompleted && runner?.isCompleted == true &&
                engine?.currentState?.value == Recomposer.State.ShutDown)
            gate("joined", closing = true)
            joined = true
        }
        if (joined && ::store.isInitialized) duty("retired handles") {
            val local = gate("retired handles", closing = true) + 10_000L
            close = "lease query prepared, entry unobserved"
            val limit = minOf(local, failureDeadline())
            fixedCut("lease bridge", limit)
            val handles = runBlocking {
                val consumedAt = fixedCut("lease wait budget", limit)
                withTimeout(limit - consumedAt) {
                    fixedCut("lease query invocation", limit)
                    store.outstandingStageLeasesForTest()
                }
            }
            val returned = now()
            close = "lease query returned at=$returned cap=$limit leases=$handles"
            if (returned >= limit) throw TimeoutException(close)
            check(handles == 0)
            fixedCut("retired handles source read", limit)
            checkSource()
            fixedCut("retired handles source returned", limit)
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
                val path = f.toPath()
                close += " removal prepared, entry unobserved"
                val admitted = gate("remove $index")
                try {
                    Files.delete(path)
                } catch (t: Throwable) {
                    record(t, "scratch prefix")
                    try { close += " admitted=$admitted removal threw" } catch (_: Throwable) { }
                    throw t
                }
                val returned = now()
                close += " admitted=$admitted returned=$returned"
                gate("removed $index")
                check(Files.notExists(path, NOFOLLOW_LINKS))
                close += " absent"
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

    private enum class FrameSelection { ABSENT, SELECTED, ANY }

    private enum class FrameCall { ROOTS, MAIN, MAIN_ENTRY, REVISION, BRIDGE, ACTION }

    private val frameCalls = linkedMapOf<FrameCall, String>()

    @Synchronized
    private fun frameMark(kind: FrameCall, value: String) {
        frameCalls[kind] = value
        dispatch = "$step " + frameCalls.entries.joinToString(" ") { (call, detail) -> "$call=$detail" }
    }

    @Synchronized
    private fun frameStage(phase: String) {
        frameCalls.clear()
        step = phase
        dispatch = "$phase no action entered"
    }

    private fun <T> frameInvoke(
        kind: FrameCall, label: String, until: Long, describe: (T) -> String, invoke: () -> T,
    ): T {
        frameMark(kind, "$label prepared entry and return unobserved")
        val entry = gate("$label admission", until)
        val result = try {
            invoke()
        } catch (t: Throwable) {
            record(t, label)
            try {
                val at = now()
                val outcome = if (t is InterruptedException) "interrupted" else "threw"
                frameMark(kind, "$label admitted=$entry $outcome at=$at cap=$until")
            } catch (_: Throwable) { /* Optional formatting cannot replace the recorded fault. */ }
            throw t
        }
        val returned = now()
        frameMark(kind, "$label admitted=$entry returned=$returned result=${describe(result)} cap=$until")
        gate("$label return", until)
        return result
    }

    private fun frameMainEntry(label: String, until: Long) {
        val arrived = now()
        frameMark(FrameCall.MAIN_ENTRY, "$label arrived=$arrived cap=$until admission unobserved")
        gate(label, until)
    }

    private fun frameRevision(p: Probe): CollageChildRevision? {
        val read = revision
        if (read == null) {
            frameMark(FrameCall.REVISION, "settled revision callable absent, entry skipped")
            return null
        }
        return frameInvoke(FrameCall.REVISION, "settled revision", p.until,
            { if (it == null) "null" else "present" }, read)
    }

    private enum class FrameDeckProof { VISIBLE_LOOKS, REVEALED_LOOKS, FRAME_DEFAULT, FRAME_COLOR }

    @Suppress("DEPRECATION")
    private fun frameNodeExposed(p: Probe, label: String, node: SemanticsNode): Boolean =
        p.eq("$label current placement", true, node.layoutInfo.isAttached &&
            node.layoutInfo.isPlaced && !node.layoutInfo.isDeactivated) &&
            p.eq("$label hidden", false, generateSequence(node) { it.parent }.any {
                SemanticsProperties.HideFromAccessibility in it.config ||
                    SemanticsProperties.InvisibleToUser in it.config
            }) &&
            p.eq("$label disabled", false, SemanticsProperties.Disabled in node.config)

    private fun frameDeck(
        p: Probe, nodes: List<SemanticsNode>, tab: String, witness: FrameDeckProof,
    ): Boolean {
        val canvasMatcher = owned and hasContentDescription("Photo editing canvas. Tap to hide or show tools.")
        val canvas = one(p, nodes, "current ordinary canvas", canvasMatcher) ?: return false
        if (!frameNodeExposed(p, "current ordinary canvas", canvas)) return false
        val viewport = canvas.config.getOrNull(com.greenezone.gzphotoeditor.ui.RegularCanvasViewportKey)
        val looksDeck = witness == FrameDeckProof.VISIBLE_LOOKS || witness == FrameDeckProof.REVEALED_LOOKS
        val expectedTab = if (looksDeck) com.greenezone.gzphotoeditor.ui.EditTab.LOOKS
            else com.greenezone.gzphotoeditor.ui.EditTab.FRAMES
        val expectedProperty = if (witness == FrameDeckProof.FRAME_COLOR) {
            com.greenezone.gzphotoeditor.editor.RegularFrameControl.COLOR
        } else null
        if (!p.eq("witness requested tool", expectedTab.title, tab) ||
            !p.eq("current live canvas tool", expectedTab.name, viewport?.tool) ||
            !p.eq("current live canvas Frame property", expectedProperty, viewport?.frameControl)) return false

        val currentRailTag = if (looksDeck) "regular-look-tiles" else "regular-frame-controls"
        val competingTag = if (looksDeck) "regular-frame-controls" else "regular-look-tiles"
        if (!p.eq("competing deck", 0, nodes.count { hasTestTag(competingTag).matches(it) })) return false
        val railMatcher = owned and hasTestTag(currentRailTag)
        val rail = one(p, nodes, "current $currentRailTag", railMatcher) ?: return false
        if (!frameNodeExposed(p, currentRailTag, rail)) return false

        if (looksDeck) {
            if (!p.eq("competing Frame palette", 0,
                    nodes.count { hasTestTag("regular-frame-colors").matches(it) })) return false
            // Native restore installs a supplied document and sets activeLook to "custom".
            // The neutral document/history are checked independently; No look is an enabled
            // unselected member of this specific Looks deck on this route.
            val noLook = control(p, nodes, none, tile(none), selected = false) ?: return false
            val parentRail = generateSequence(noLook.parent) { it.parent }.firstOrNull(railMatcher::matches)
            if (!frameNodeExposed(p, none, noLook) ||
                !p.eq("No look belongs to current rail", true,
                    parentRail != null && samePlacementNode(parentRail, rail))) return false
        } else {
            val paletteTag = hasTestTag("regular-frame-colors")
            if (witness == FrameDeckProof.FRAME_COLOR) {
                val palette = one(p, nodes, "current Frame Color palette", owned and paletteTag) ?: return false
                if (!frameNodeExposed(p, "current Frame Color palette", palette)) return false
            } else if (!p.eq("unexpected Frame Color palette", 0, nodes.count(paletteTag::matches))) return false
        }

        if (witness != FrameDeckProof.REVEALED_LOOKS) {
            return control(p, nodes, tab, tool(tab), selected = true) != null
        }
        val oldChips = nodes.filter(tool(looks)::matches)
        if (!p.eq("previous Looks chip unique or absent", true, oldChips.size <= 1)) return false
        val toolRail = owned and hasAnyAncestor(hasTestTag("photo-tools"))
        if (!p.eq("contradictory selected tool", 0, nodes.count {
                toolRail.matches(it) && !tool(looks).matches(it) &&
                    it.config.getOrNull(SemanticsProperties.Selected) == true
            })) return false
        val oldChip = oldChips.singleOrNull() ?: return true
        val hidden = generateSequence(oldChip) { it.parent }.any {
            SemanticsProperties.HideFromAccessibility in it.config ||
                SemanticsProperties.InvisibleToUser in it.config
        }
        return p.eq("present Looks chip selected", true, oldChip.config.getOrNull(SemanticsProperties.Selected)) &&
            p.eq("present Looks chip hidden", false, hidden) &&
            p.eq("present Looks chip disabled", false, SemanticsProperties.Disabled in oldChip.config)
    }

    private fun frameScreen(
        p: Probe, expected: Expected, tab: String, witness: FrameDeckProof,
        inspect: (List<SemanticsNode>) -> Boolean,
    ): Boolean {
        p.at("all roots outside action callback")
        val query = ui.onAllNodes(SemanticsMatcher("mounted") { true })
        val all = frameInvoke(FrameCall.ROOTS, "all roots", p.until, { "nodes=${it.size}" }) {
            query.fetchSemanticsNodes()
        }
        p.at("independent Main sample")
        return frameInvoke(FrameCall.MAIN, "independent Main sample", p.until, Boolean::toString) {
            ui.runOnUiThread {
                frameMainEntry("Frame all-root Main recipient", p.until)
                observe("Frame all-root sample") {
                    home(p, all, expected, tab, deckWitness = { frameDeck(p, all, tab, witness) }) {
                        frameRevision(p)
                    } && inspect(all)
                }
            }
        }
    }

    private fun frameScene(
        p: Probe, node: SemanticsNode, scene: SemanticsNode, nodes: List<SemanticsNode>,
        expected: Expected, tab: String, witness: FrameDeckProof,
    ): Boolean {
        p.at("current action host")
        if (!live(p, expected) { frameRevision(p) }) return false
        gate("Frame local scene reads", p.until)
        val child = scene.root as? View
        return p.eq("current scene tag", true, hasTestTag(tag).matches(scene)) &&
            p.eq("current scene child/window", true, child != null && child === node.root &&
                child.parent === view && view.childCount == 1 && view.getChildAt(0) === child &&
                child.isAttachedToWindow && child.windowToken === token && child.isShown) &&
            p.eq("current scene subtree root", true, nodes.all { it.root === child }) &&
            p.eq("current scene descendant overlays", 0, nodes.count { (isPopup() or isDialog()).matches(it) }) &&
            frameDeck(p, nodes, tab, witness) &&
            control(p, nodes, "Undo", arrow("Undo"), expected.history.undo.isNotEmpty()) != null &&
            control(p, nodes, "Redo", arrow("Redo"), expected.history.redo.isNotEmpty()) != null
    }

    private data class FrameInput(
        val label: String,
        val matcher: SemanticsMatcher,
        val selected: FrameSelection = FrameSelection.ANY,
        val rail: SemanticsMatcher? = null,
        val position: Int? = null,
    )

    private fun frameReceiver(p: Probe, nodes: List<SemanticsNode>, input: FrameInput): SemanticsNode? {
        val node = control(p, nodes, input.label, input.matcher) ?: return null
        if (input.selected == FrameSelection.ANY) return node
        val flag = node.config.getOrNull(SemanticsProperties.Selected)
        val observed = when (flag) {
            null -> FrameSelection.ABSENT.name
            true -> FrameSelection.SELECTED.name
            false -> "EXPLICIT_FALSE"
        }
        return node.takeIf { p.eq("current ${input.label} selection", input.selected.name, observed) }
    }

    private fun frameRail(p: Probe, nodes: List<SemanticsNode>, matcher: SemanticsMatcher): SemanticsNode? {
        val node = one(p, nodes, "current Frame rail", matcher) ?: return null
        return node.takeIf {
            p.eq("Frame rail horizontal", true,
                it.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange) != null) &&
                p.eq("Frame rail current scroll action", true,
                    it.config.getOrNull(SemanticsActions.ScrollToIndex)?.action != null)
        }
    }

    private fun frameTransfer(
        label: String, first: SemanticsNode, matcher: SemanticsMatcher, before: Expected, tab: String,
        until: Long, witness: FrameDeckProof, validate: (Probe, List<SemanticsNode>) -> SemanticsNode?,
        actionAt: (SemanticsNode) -> Any?,
        deliver: (SemanticsMatcher, (Any, () -> Boolean) -> Unit) -> Unit,
    ) {
        var fresh: SemanticsNode? = null
        var entered = false
        var handled = false
        val exact = matcher and SemanticsMatcher("same $label") { candidate ->
            samePlacementNode(candidate, first).also { if (it) fresh = candidate }
        }
        frameMark(FrameCall.ACTION, "$label callback entry skipped until transfer resolves")
        observe("Frame transfer $label") {
            frameInvoke(FrameCall.BRIDGE, "$label transfer", until, { "normal" }) {
                deliver(exact) { actual, invoke ->
                    frameMainEntry("Frame stock callback Main recipient", until)
                    observe("Frame callback $label") {
                        val p = Probe("current $label", until)
                        p.enter()
                        gate("Frame stock callback scene entry", until)
                        val node = checkNotNull(fresh)
                        val scene = generateSequence(node.parent) { it.parent }
                            .single { hasTestTag(tag).matches(it) }
                        val nodes = arrayListOf(scene)
                        var cursor = 0
                        while (cursor < nodes.size) {
                            check(nodes.size < 2048)
                            nodes.addAll(nodes[cursor++].children)
                        }
                        val current = if (frameScene(p, node, scene, nodes, before, tab, witness)) {
                            validate(p, nodes)
                        } else null
                        val safe = p.eq("$label sampled current receiver and callable", true,
                            current != null && samePlacementNode(current, node) && actionAt(current) === actual)
                        p.finish(safe)
                        check(safe && !entered)
                        entered = true
                        val returned = frameInvoke(FrameCall.ACTION, "$label selected callback", until,
                            Boolean::toString, invoke)
                        check(returned)
                        handled = true
                    }
                }
            }
            check(entered && handled)
        }
    }

    private fun frameStep(
        phase: String, input: FrameInput, before: Expected, fromTab: String, after: Expected, toTab: String,
        beforeDeck: FrameDeckProof, afterDeck: FrameDeckProof,
        inspect: (Probe, List<SemanticsNode>) -> Boolean = { _, _ -> true },
    ) {
        frameStage(phase)
        val until = cap()
        var reveal: SemanticsNode? = null
        var originalTarget: SemanticsNode? = null
        await("$phase original current record", until) { p ->
            probeRecord(p, before, fromTab, frameWitness = beforeDeck) { nodes ->
                reveal = null
                val matching = nodes.filter(input.matcher::matches)
                check(p.eq("${input.label} unique or absent", true, matching.size <= 1))
                val node = matching.singleOrNull()
                originalTarget = node
                if (node != null && visible(p, node, input.label)) {
                    frameReceiver(p, nodes, input) != null
                } else {
                    val rail = input.rail ?: return@probeRecord false
                    reveal = frameRail(p, nodes, rail)
                    reveal != null
                }
            }
        }
        reveal?.let { railNode ->
            val matcher = checkNotNull(input.rail)
            val position = checkNotNull(input.position)
            frameTransfer("reveal ${input.label}", railNode, matcher, before, fromTab, until, beforeDeck,
                { p, nodes -> frameRail(p, nodes, matcher) },
                { node -> node.config.getOrNull(SemanticsActions.ScrollToIndex)?.action },
            ) { exact, consume ->
                ui.onNode(exact).performSemanticsAction(SemanticsActions.ScrollToIndex) { move ->
                    consume(move) { move(position) }
                }
            }
        }
        val readyDeck = if (reveal != null && beforeDeck == FrameDeckProof.VISIBLE_LOOKS &&
            afterDeck == FrameDeckProof.FRAME_DEFAULT && input.label == "Frames") {
            FrameDeckProof.REVEALED_LOOKS
        } else beforeDeck
        var exposed: SemanticsNode? = null
        await("$phase exact current receiver", until) { p ->
            probeRecord(p, before, fromTab, frameWitness = readyDeck) { nodes ->
                val hits = nodes.filter(input.matcher::matches)
                check(p.eq("${input.label} after reveal unique or absent", true, hits.size <= 1))
                val target = frameReceiver(p, nodes, input)
                if (target == null) return@probeRecord false
                originalTarget?.let { check(p.eq("${input.label} did not retarget", true, samePlacementNode(it, target))) }
                reveal?.let { firstRail ->
                    val currentRail = frameRail(p, nodes, checkNotNull(input.rail)) ?: return@probeRecord false
                    check(p.eq("${input.label} same rail after reveal", true, samePlacementNode(firstRail, currentRail)))
                }
                exposed = target
                true
            }
        }
        frameTransfer(input.label, checkNotNull(exposed), input.matcher, before, fromTab, until, readyDeck,
            { p, nodes -> frameReceiver(p, nodes, input) },
            { node -> node.config.getOrNull(SemanticsActions.OnClick)?.action },
        ) { exact, consume ->
            ui.onNode(exact).performSemanticsAction(SemanticsActions.OnClick) { click ->
                consume(click, click)
            }
        }
        await("$phase independent publication", until) { p ->
            probeRecord(p, after, toTab, frameWitness = afterDeck) { nodes -> inspect(p, nodes) }
        }
    }

    @Test
    fun restoredRegularFrameCommitsOnlyPaletteRedAndReplaysWhite() {
        try {
            observe("restored Regular Frame body") {
                check(Thread.currentThread() === driver && Looper.myLooper() !== Looper.getMainLooper())
                setup()
                val frames = "Frames"
                val plain = Expected(1, n, EditHistory())
                val whiteFrame = com.greenezone.gzphotoeditor.editor.RegularFrame(
                    color = -1, opacity = 1f, width = .03f, inset = 0f, cornerRadius = 0f, id = null)
                val w = n.copy(creative = n.creative.copy(frame = whiteFrame))
                val r = w.copy(creative = w.creative.copy(frame = whiteFrame.copy(color = 0xFFFF4F5A.toInt())))
                val white = Expected(2, w, EditHistory(listOf(n), emptyList()))
                val red = Expected(3, r, EditHistory(listOf(n, w), emptyList()))
                val undo = Expected(4, w, EditHistory(listOf(n), listOf(r)))
                val redo = Expected(5, r, EditHistory(listOf(n, w), emptyList()))
                val tools = owned and hasTestTag("photo-tools")
                val controls = owned and hasTestTag("regular-frame-controls")
                val colors = owned and hasTestTag("regular-frame-colors")
                fun controlLabel(label: String) = owned and hasAnyAncestor(controls) and hasText(label)
                fun swatch(label: String, selected: FrameSelection, position: Int) = FrameInput(
                    label, owned and hasAnyAncestor(colors) and hasText(label), selected, colors, position)
                val color = FrameInput("Color", controlLabel("Color"), FrameSelection.ABSENT, controls,
                    com.greenezone.gzphotoeditor.editor.RegularFrameControl.COLOR.ordinal)
                val currentWhite = swatch("White", FrameSelection.SELECTED, 0)
                val availableRed = swatch("Red", FrameSelection.ABSENT, 2)
                val selectedRed = availableRed.copy(selected = FrameSelection.SELECTED)
                frameStage("Frame initial restore")
                val initialLimit = cap()
                await("Frame ordered restore", initialLimit) { p ->
                    frameInvoke(FrameCall.MAIN, "initial restore Main", p.until, Boolean::toString) {
                        ui.runOnUiThread {
                            frameMainEntry("Frame initial restore Main recipient", p.until)
                            live(p, plain) { frameRevision(p) }
                        }
                    }
                }
                await("Frame initial full record", initialLimit) { p ->
                    probeRecord(p, plain, looks, frameWitness = FrameDeckProof.VISIBLE_LOOKS)
                }
                checkSource()
                frameStep("Frame tab", FrameInput(frames, tool(frames), FrameSelection.ABSENT, tools,
                    com.greenezone.gzphotoeditor.ui.EditTab.FRAMES.ordinal), plain, looks, plain, frames,
                    FrameDeckProof.VISIBLE_LOOKS, FrameDeckProof.FRAME_DEFAULT)
                frameStep("default White", FrameInput("+ Add frame", controlLabel("+ Add frame"), rail = controls,
                    position = 0), plain, frames, white, frames,
                    FrameDeckProof.FRAME_DEFAULT, FrameDeckProof.FRAME_DEFAULT)
                frameStep("Color property only", color, white, frames, white, frames,
                    FrameDeckProof.FRAME_DEFAULT, FrameDeckProof.FRAME_COLOR) { p, nodes ->
                    frameReceiver(p, nodes, color.copy(selected = FrameSelection.SELECTED)) != null
                }
                frameStep("already-current White", currentWhite, white, frames, white, frames,
                    FrameDeckProof.FRAME_COLOR, FrameDeckProof.FRAME_COLOR) { p, nodes ->
                    frameReceiver(p, nodes, currentWhite) != null
                }
                frameStep("palette Red", availableRed, white, frames, red, frames,
                    FrameDeckProof.FRAME_COLOR, FrameDeckProof.FRAME_COLOR) { p, nodes ->
                    frameReceiver(p, nodes, selectedRed) != null
                }
                frameStep("Frame Undo", FrameInput("Undo", arrow("Undo")), red, frames, undo, frames,
                    FrameDeckProof.FRAME_COLOR, FrameDeckProof.FRAME_COLOR)
                frameStep("Frame Redo", FrameInput("Redo", arrow("Redo")), undo, frames, redo, frames,
                    FrameDeckProof.FRAME_COLOR, FrameDeckProof.FRAME_COLOR)
                gate("Frame body complete")
                complete = true
            }
        } finally {
            shutdown()
        }
        gate("Frame body handback")
    }
}
