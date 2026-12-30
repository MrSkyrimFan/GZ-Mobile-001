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
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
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
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditHistory
import com.greenezone.gzphotoeditor.editor.NamedProject
import com.greenezone.gzphotoeditor.editor.PhotoProjectFiles
import com.greenezone.gzphotoeditor.editor.ProjectKind
import com.greenezone.gzphotoeditor.editor.ProjectSaveFailure
import com.greenezone.gzphotoeditor.editor.ProjectSaveIntent
import com.greenezone.gzphotoeditor.editor.ProjectSaveResult
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.SavedProject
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

/** One standalone ordinary owner. The only named write is the initial generated seed. */
@RunWith(AndroidJUnit4::class)
class AndroidRegularNamedTest {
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
    private fun now() = SystemClock.elapsedRealtime()
    private fun cap() = minOf(end, now() + 10_000L)

    @Synchronized private fun record(t: Throwable, where: String) {
        val prior = primary
        if (driver.isInterrupted) {
            restoreInterrupt = true
        }
        if (prior == null) {
            drain = minOf(end + 15_000L, now() + 15_000L)
            first = "$where step=$step site=$site phase=$phase input=$dispatch writer=$writerTrace wait=$window"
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

    private fun gate(label: String, until: Long = end, closing: Boolean = false): Long {
        site = label
        val thread = Thread.currentThread()
        val driverFlag = driver.isInterrupted
        if (driverFlag || thread.isInterrupted) {
            if (driverFlag) restoreInterrupt = true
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

    private inner class Probe(val label: String, val until: Long) {
        private var count = 0
        private var initial = "-"
        private var latestRefusal = "-"
        private var last = "-"
        private var visibility = ""
        private var current = "not entered"
        private var read = "none"
        private var mismatch: String? = null
        fun publish() {
            window = "$label cap=$until n=$count first=$initial latestRefusal=$latestRefusal " +
                "last=$last current=$current read=$read"
        }
        fun enter() {
            current = "no entry"
            read = "-"
            mismatch = null
            visibility = ""
            publish()
            val t = gate("$label entry", until)
            count++
            current = "incomplete from $t"
            publish()
        }
        fun at(term: String) { read = term; publish() }
        // Log the evaluated clause only. Never format a source, identity, token or record.
        inline fun <T> reading(term: String, get: () -> T): T {
            at("$term pending")
            try {
                return get()
            } catch (t: ComposeTimeoutException) {
                failedRead("$term ComposeTimeout")
                throw t
            } catch (t: Throwable) {
                failedRead("$term threw")
                throw t
            }
        }
        private fun failedRead(detail: String) {
            try { at(detail) } catch (_: Throwable) { /* Preserve the original failure. */ }
        }
        inline fun clause(term: String, get: () -> Boolean): Boolean =
            eq(term, true, reading(term, get))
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
            publish()
            gate("$label sample returned", until)
        }
    }

    private fun await(label: String, until: Long = cap(), test: (Probe) -> Boolean) {
        val p = Probe(label, until)
        observe(label) {
            while (true) {
                p.enter()
                val ok = test(p)
                p.finish(ok)
                if (ok) break
                val before = gate("$label pause", until)
                try { Thread.sleep(minOf(20L, until - before)) }
                catch (interrupted: InterruptedException) {
                    if (Thread.currentThread() === driver) restoreInterrupt = true
                    throw interrupted
                }
                gate("$label resume", until)
            }
        }
    }

    private val family = SupervisorJob()
    private val stopped = CountDownLatch(1)
    init { family.invokeOnCompletion { stopped.countDown() } }

    // Only the scoped timeouts below run inside this bridge. No detached child or
    // arbitrary parent may deliver its failure through runBlocking's own exit.
    private fun <T> driverBridge(
        label: String, context: kotlin.coroutines.CoroutineContext, action: suspend () -> T
    ): T {
        val outcome: Result<T> = try {
            runBlocking(context) {
                // Preserve the first observed failure even if a separate driver
                // interruption subsequently prevents transfer of this result.
                try {
                    Result.success(observe(label) { action() })
                } catch (failure: Throwable) {
                    Result.failure<T>(failure)
                }
            }
        } catch (interrupted: InterruptedException) {
            if (Thread.currentThread() === driver) restoreInterrupt = true
            throw interrupted
        }
        // A propagated exception, even InterruptedException, leaves here intact.
        return outcome.getOrThrow()
    }

    private fun <T> storage(label: String, until: Long, action: suspend () -> T): T = observe(label) {
        val before = gate(label, until)
        val result = driverBridge(label, family) { withTimeout(until - before) { action() } }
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
                        val report = "first=$first total=$end phase=$phase current=$window step=$step " +
                            "input=$dispatch close=$close joined=$joined body=$complete writer=$writerTrace"
                        val chunks = report.chunked(850)
                        chunks.forEachIndexed { i, part ->
                            try { Log.e("RegularNamed", "first " + (i + 1) + "/" + chunks.size + " " + part) }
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
    private val uri = Uri.parse("content://named-$sourceId.invalid/gray.png")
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
            check(mode == "r" && uri == this@AndroidRegularNamedTest.uri && sourceReader == null && progress == 5)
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
        val privateData = child("data")
        val endpoint = ContentResolver.wrap(Source())
        val preferences = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) {
            _, method, _ ->
            observe("isolated preferences") {
                check(method.name == "getAll")
                emptyMap<String, Any>()
            }
        } as SharedPreferences
        context = object : ContextWrapper(activity) {
            override fun getDataDir() = privateData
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
        check(context.applicationContext === context && context.filesDir == work &&
            context.dataDir == privateData && context.cacheDir == temp &&
            context.noBackupFilesDir == privateFiles && context.contentResolver === endpoint)
        check(Files.notExists(File(context.dataDir, "shared_prefs").toPath(), NOFOLLOW_LINKS))
        store = NativeWorkStore(context)
    }

    private val name = "Reset proof"
    private val edited = EditDocument(quarterTurns = 1)
    private val neutral = EditDocument()
    private lateinit var named: NamedProject<SavedProject>
    private lateinit var generation: String
    private lateinit var dirty: NativeRegularState
    private lateinit var cleanRoot: NativeWorkCatalog
    private var dirtyRoot: NativeWorkCatalog? = null
    private val writerLock = Any()
    private val release = CountDownLatch(1)
    private var sealedWriter = false
    private var requested = false
    private var admitted = false
    private var released = false
    private var arrivals = 0
    private var exits = 0
    private var returned: ProjectSaveResult? = null
    private val refusal = ProjectSaveResult.Rejected(ProjectSaveFailure.STORAGE_FAILURE)
    @Volatile private var writerTrace = "no request"

    // The ordinary callback has no owner ID, revision or source-proof argument.
    // Never delegate a named write. Accept one exact Update only in the direct Save window.
    private fun writer(actual: Context, intent: ProjectSaveIntent, image: Uri, doc: EditDocument): ProjectSaveResult =
        observe("named writer") {
            val until = cap()
            synchronized(writerLock) { arrivals++ }
            try {
                synchronized(writerLock) {
                    val version = intent == ProjectSaveIntent.Update(named.project)
                    writerTrace = "entries=$arrivals sealed=$sealedWriter permitted=$requested prior=$admitted " +
                        "context=${actual === context} update=$version uri=${image == uri} edits=${doc == neutral}"
                    gate("writer admission", until)
                    check(!sealedWriter && requested && !admitted && !released && arrivals == 1 && exits == 0)
                    check(actual === context && version && image == uri && doc == dirty.document)
                    check(Looper.myLooper() !== Looper.getMainLooper())
                    admitted = true
                }
                val start = gate("writer hold", until)
                writerTrace += " waiting from=$start limit=$until"
                val ok = release.await(until - start, TimeUnit.MILLISECONDS)
                writerTrace += " released=$ok"
                gate("writer released", until)
                synchronized(writerLock) {
                    check(ok && !sealedWriter && released && arrivals == 1 && exits == 0)
                    gate("writer result", until)
                    returned = refusal
                    writerTrace += " controlled refusal"
                    refusal
                }
            } catch (t: Throwable) {
                record(t, "writer")
                throw t
            } finally {
                synchronized(writerLock) { exits++ }
            }
        }

    private enum class Stage { BEFORE, HELD, REFUSED }

    private fun writerAt(p: Probe, stage: Stage): Boolean = synchronized(writerLock) {
        val started = stage != Stage.BEFORE
        val done = stage == Stage.REFUSED
        p.eq("sealed writer", false, sealedWriter) &&
            p.eq("requested", started, requested) &&
            p.eq("writer entries", if (started) 1 else 0, arrivals) &&
            p.eq("writer admission", started, admitted) &&
            p.eq("writer release", done, released) &&
            p.eq("hold count", if (done) 0L else 1L, release.count) &&
            p.eq("callback exits", if (done) 1 else 0, exits) &&
            p.eq("writer result", true, if (done) returned === refusal else returned == null)
    }

    private fun issueRequest(until: Long) = synchronized(writerLock) {
        check(!sealedWriter && !requested && !admitted && !released && arrivals == 0 && exits == 0)
        gate("direct authorization", until)
        requested = true
        writerTrace = "direct authorized, entry unknown"
    }

    private fun releaseHeld(until: Long) = synchronized(writerLock) {
        check(!sealedWriter && requested && admitted && !released && arrivals == 1 && exits == 0)
        gate("return controlled refusal", until)
        released = true
        release.countDown()
    }

    private fun state(value: NativeRegularState) = NativeWorkState(rootId, NativeWorkMode.REGULAR, value, null, null)

    private fun setup() {
        val until = cap()
        gate("setup", until)
        activity = ui.activity
        gate("activity acquired", until)
        bytes = makeGray()
        isolate(until)
        val proof = ProMaskSourceRef(digest(bytes), bytes.size.toLong(), ProPixelSize(64, 64))
        storage("seed", until) {
            pinned()
            gate("isolated name", until)
            val saved = ProjectStore.saveNamed(context, ProjectSaveIntent.Create(name), uri, edited,
                ordinaryOriginalProof = proof)
            check(saved is ProjectSaveResult.Saved && saved.project.kind == ProjectKind.PHOTO &&
                saved.project.name == name)
            named = NamedProject(saved.project, SavedProject(name, uri, edited, ordinaryOriginalProof = proof))
            gate("isolated name returned", until)
            check(ProjectStore.loadNamed(context, saved.project) == named)
            val row = checkNotNull(PhotoProjectFiles.readIndex(context)).single()
            check(row.project == saved.project && row.readable)
            generation = checkNotNull(row.generation)
            seed = NativeRegularState(ownerId, sourceId, 0L, 1L, uri,
                document = edited, entry = edited, clean = edited, reset = neutral,
                history = EditHistory(), savedRef = saved.project, ordinaryOriginalProof = proof)
            dirty = seed.copy(contentRevision = 2L, document = neutral, history = EditHistory(undo = listOf(edited)))
            gate("seed work", until)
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
                    cleanRoot = published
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
                    CompositionLocalProvider(LocalContext provides this@AndroidRegularNamedTest.context) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            DisposableEffect(Unit) {
                                observe("attached") { check(++mounts == 1 && disposals == 0) }
                                onDispose { observe("disposed") { check(++disposals == 1) } }
                            }
                            Box(Modifier.fillMaxSize().testTag(tag), propagateMinConstraints = true) {
                                PhotoEditorScreen(recoverStandaloneRegular = true, savePhotoProject = ::writer,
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
    private val owned get() = hasAnyAncestor(hasTestTag(tag))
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
        reading("coordinates")
        val coordinates = layout.coordinates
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
        val horizontalDecor = (node.root as View).rootView
        reading("decor width")
        val decorWidth = horizontalDecor.width
        terms += "<=$decorWidth"
        if (!(right <= decorWidth)) return p.measured(terms, false)
        reading("bottom")
        val bottom = bounds.bottom
        terms += " bottom=$bottom"
        reading("height window")
        val verticalDecor = (node.root as View).rootView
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
                        enabled: Boolean = true): SemanticsNode? {
        val item = one(p, nodes, name, matcher) ?: return null
        if (!p.eq("$name enabled", enabled, SemanticsProperties.Disabled !in item.config)) return null
        if (enabled && !p.eq("$name action", true, item.config.getOrNull(SemanticsActions.OnClick)?.action != null))
            return null
        return item
    }

    private enum class Scene { MAIN, MENU, RESET, COPY, HELD, REJECTION }
    private val Scene.stage: Stage get() = when (this) {
        Scene.HELD -> Stage.HELD
        Scene.REJECTION -> Stage.REFUSED
        else -> Stage.BEFORE
    }
    private val header = owned and hasAnyAncestor(hasTestTag("workspace-header")) and hasTestTag("workspace-options")
    private val dialog = hasAnyAncestor(isDialog())
    private fun command(id: String, label: String) = hasAnyAncestor(isPopup()) and
        hasTestTag("workspace-command-" + id) and hasText(label, substring = false)
    private val reset = command("reset", "Reset all edits…")
    private val save = command("save", "Save project")
    private val copy = command("save_as", "Save project as…")
    private val confirm = dialog and hasText("Reset")
    private val cancel = dialog and hasText("Cancel")
    private val all = SemanticsMatcher("all mounted nodes") { true }

    private fun live(p: Probe, expected: NativeRegularState, scene: Scene): Boolean {
        p.at("mounted activity")
        if (!p.eq("installed stages", stages.size, progress) || !p.eq("mounts", 1, mounts) ||
            !p.eq("disposals", 0, disposals) || !p.eq("registrations", 1, registrations) ||
            !p.eq("removals", 0, removals) || !p.eq("running", true, runner?.isActive) ||
            !p.eq("activity resumed", true, activity.lifecycle.currentState == Lifecycle.State.RESUMED) ||
            !p.eq("active content", true, activity.findViewById<ViewGroup>(android.R.id.content) === host) ||
            !p.eq("single view", 1, host.childCount) || !p.eq("same view", true, host.getChildAt(0) === view) ||
            !p.clause("view attached") { view.isAttachedToWindow } ||
            !p.clause("view parent") { view.parent === host } ||
            !p.clause("stored token present") { token != null } ||
            !p.clause("view token") { token === view.windowToken } ||
            !p.clause("host token") { token === host.windowToken } ||
            !p.eq("shown", true, view.isShown)) return false
        p.at("live close state")
        val current = checkNotNull(revision).invoke()
        // An empty response in a save form or while busy has no current owner evidence.
        if (scene == Scene.HELD || scene == Scene.COPY) {
            if (!p.eq("close state unavailable", true, current == null)) return false
        } else if (!p.eq("settled", true, current != null) ||
            !p.eq("editor identity", true, current?.editorOwner == ownerId) ||
            !p.eq("live revision", expected.contentRevision, current?.revision)) return false
        return p.eq("pending", false, engine?.hasPendingWork)
    }

    private fun scene(p: Probe, nodes: List<SemanticsNode>, expected: NativeRegularState, where: Scene): Boolean {
        if (!live(p, expected, where)) return false
        p.at("current roots")
        val tagged = nodes.filter { hasTestTag(tag).matches(it) }
        if (!p.eq("tagged root", 1, tagged.size)) return false
        val child = p.reading("child root") { tagged.single().root as? View }
            ?: return p.eq("child View present", true, false)
        if (!p.clause("child parent") { child.parent === view } ||
            !p.clause("child shown") { child.isShown } ||
            !p.clause("child attached") { child.isAttachedToWindow } ||
            !p.eq("child count", 1, p.reading("child count") { view.childCount }) ||
            !p.clause("child at zero") { view.getChildAt(0) === child } ||
            !p.clause("child token") { child.windowToken === token }) return false
        val popup = nodes.filter { isPopup().matches(it) }
        val form = nodes.filter { isDialog().matches(it) }
        val menu = where == Scene.MENU
        val modal = where == Scene.COPY || where == Scene.RESET || where == Scene.REJECTION
        if (!p.eq("popups", if (menu) 1 else 0, popup.size) ||
            !p.eq("dialogs", if (modal) 1 else 0, form.size)) return false
        val overlay = p.reading("overlay root") { (popup + form).singleOrNull()?.root as? View }
        val active = (if (menu || modal) overlay else child)
            ?: return p.eq("current View present", true, false)
        if (!p.clause("window attached") { active.isAttachedToWindow } ||
            !p.clause("window focused") { active.hasWindowFocus() } ||
            !p.clause("window shown") { active.isShown } ||
            !p.clause("window relation") { (active !== child) == (menu || modal) } ||
            !p.eq("other roots", 0, nodes.count { it.root !== child && it.root !== overlay }) ||
            !p.eq("success notices", 0, nodes.count { hasText("Project saved on your phone").matches(it) })) return false
        fun text(label: String) = one(p, nodes, label, dialog and hasText(label)) != null
        return when (where) {
            Scene.MAIN, Scene.HELD -> control(p, nodes, "Options", header) != null &&
                control(p, nodes, "Undo", arrow("Undo"), where == Scene.MAIN && expected == dirty) != null &&
                control(p, nodes, "Redo", arrow("Redo"), false) != null
            Scene.RESET -> text("Reset all edits?") &&
                text("Reset edits on the current photo input. The input stays available and you can undo the reset.") &&
                control(p, nodes, "confirm", confirm) != null && control(p, nodes, "Cancel", cancel) != null
            Scene.COPY -> {
                if (!text("Save editable project") ||
                    !text("Stores your edits and a local reference to this photo. Keep the original photo available."))
                    return false
                val field = one(p, nodes, "Name", dialog and hasSetTextAction()) ?: return false
                p.at("editable Name")
                p.clause("Name enabled") { SemanticsProperties.Disabled !in field.config } &&
                    p.clause("Name SetText") { field.config.getOrNull(SemanticsActions.SetText)?.action != null } &&
                    p.eq("Name length", 0, field.config.getOrNull(SemanticsProperties.EditableText)?.text?.length) &&
                    p.eq("field error", false, SemanticsProperties.Error in field.config) &&
                    control(p, nodes, "form Save", dialog and hasText("Save"), false) != null &&
                    control(p, nodes, "Cancel", cancel) != null
            }
            Scene.REJECTION -> text("Project was not saved") &&
                text("Could not save project (storage failure). Your edits remain open.") &&
                control(p, nodes, "Retry", dialog and hasText("Retry")) != null &&
                control(p, nodes, "Save as", dialog and hasText("Save as…")) != null &&
                control(p, nodes, "Cancel", cancel) != null
            Scene.MENU -> true
        }
    }

    private fun documentCode(d: EditDocument): String = when (d) {
        edited -> "edited"
        neutral -> "neutral"
        else -> "other"
    }

    private fun checkpoint(p: Probe, wanted: NativeRegularState, where: Scene,
                           sample: (List<SemanticsNode>) -> Boolean): Boolean {
        if (!writerAt(p, where.stage)) return false
        p.at("named and active records")
        val (refreshed, record) = storage("read records", p.until) {
            pinned()
            gate("named read", p.until)
            check(p.clause("named record") { ProjectStore.loadNamed(context, named.project) == named })
            val index = p.reading("named index read") { PhotoProjectFiles.readIndex(context) }
            val rows = p.reading("named index present") { checkNotNull(index) }
            val row = p.reading("named index single") { rows.single() }
            check(p.clause("named row readable") { row.readable } &&
                p.clause("named row project") { row.project == named.project } &&
                p.clause("named row generation") { row.generation == generation })
            p.at("named and active records")
            gate("read active", p.until)
            val catalog = store.recover().valueOrFail("recover")
            val ref = checkNotNull(catalog.active).ref
            check(p.clause("active identity") { ref.id == rootId } &&
                p.clause("active route") { catalog.route == NativeWorkMode.REGULAR } &&
                p.clause("drafts empty") { catalog.drafts.isEmpty() } &&
                p.clause("retired owners empty") { catalog.retiredOwnerIds.isEmpty() })
            p.at("named and active records")
            gate("load active", p.until)
            val result = store.load(ref)
            when {
                result is NativeWorkResult.Failed && result.reason.name == "STALE" -> catalog to null
                else -> catalog to result.valueOrFail("load")
            }
        }
        if (!p.eq("current record", true, record != null)) return false
        val loaded = checkNotNull(record)
        val item = checkNotNull(loaded.state.regular)
        val pinnedRoot = dirtyRoot
        if (wanted == seed) check(p.eq("same seed catalog", true, refreshed == cleanRoot))
        if (pinnedRoot != null) check(p.eq("same dirty catalog", true, refreshed == pinnedRoot))
        if (!p.eq("current ref", true, loaded.ref == refreshed.active?.ref) ||
            !p.eq("standalone", true, loaded.state == state(item)) ||
            !p.eq("owner", true, item.ownerId == ownerId) ||
            !p.clause("source URI") { item.uri == uri } ||
            !p.clause("source ID") { item.sourceId == sourceId } ||
            !p.clause("original proof") { item.ordinaryOriginalProof == seed.ordinaryOriginalProof } ||
            !p.eq("source revision", 0L, item.sourceRevision) ||
            !p.eq("named version", true, item.savedRef == named.project) ||
            !p.eq("clean", "edited", documentCode(item.clean)) ||
            !p.eq("revision", wanted.contentRevision, item.contentRevision) ||
            !p.eq("edits", documentCode(wanted.document), documentCode(item.document)) ||
            !p.eq("Undo", wanted.history.undo.map(::documentCode), item.history.undo.map(::documentCode)) ||
            !p.eq("Redo", wanted.history.redo.map(::documentCode), item.history.redo.map(::documentCode)) ||
            !p.eq("full state", true, item == wanted)) return false
        p.at("all roots")
        val nodes = ui.onAllNodes(all).fetchSemanticsNodes()
        val labels = if (where == Scene.COPY) ui.onAllNodes(dialog and hasText("Name"),
            useUnmergedTree = true).fetchSemanticsNodes() else emptyList()
        p.at("main admission")
        val matched = ui.runOnUiThread {
            observe("Main state") {
                gate("current screen", p.until)
                scene(p, nodes, wanted, where) &&
                    (where != Scene.COPY || (p.eq("Name labels", 1, labels.size) &&
                        p.eq("Name root", true, labels.single().root === nodes.single { isDialog().matches(it) }.root) &&
                        p.eq("Name visible", true, visible(p, labels.single(), "Name label")))) &&
                    sample(nodes)
            }
        }
        if (!matched) return false
        p.at("active confirmation")
        val after = storage("confirm state", p.until) { store.recover().valueOrFail("confirm") }
        if (!p.eq("unchanged catalog", true, refreshed == after) || !writerAt(p, where.stage)) return false
        if (wanted == dirty && pinnedRoot == null) {
            check(where == Scene.MAIN)
            check(p.clause("Reset revision advanced") { refreshed.revision > cleanRoot.revision } &&
                p.clause("Reset ref changed") { loaded.ref != cleanRoot.active?.ref } &&
                p.clause("Reset ref revision") { loaded.ref.revision == refreshed.revision })
            dirtyRoot = refreshed
        }
        return true
    }

    private fun current(label: String, expected: NativeRegularState, where: Scene, until: Long = cap()) =
        await(label, until) { p -> checkpoint(p, expected, where) { true } }

    private var outstanding: SemanticsNode? = null
    private var outstandingMatcher: SemanticsMatcher? = null
    private var outstandingToken: android.os.IBinder? = null
    private fun same(a: SemanticsNode, b: SemanticsNode) =
        a.root === b.root && a.id == b.id && a.layoutInfo === b.layoutInfo

    private fun tap(label: String, at: Scene, target: SemanticsMatcher, expected: NativeRegularState,
                    direct: Boolean = false) {
        step = label
        val until = cap()
        dispatch = "$label not entered"
        if (at == Scene.MENU) {
            await("menu before $label", until) { p -> checkpoint(p, expected, at) { nodes ->
                val matches = nodes.filter { target.matches(it) }
                p.eq("menu target", 1, matches.size) &&
                    p.eq("enabled", true, SemanticsProperties.Disabled !in matches.single().config)
            } }
            gate("reveal $label", until)
            dispatch = "$label reveal pending"
            ui.onNode(target).performScrollTo()
            dispatch = "$label reveal returned"
            gate("revealed $label", until)
        }
        var prepared: SemanticsNode? = null
        var windowToken: android.os.IBinder? = null
        await("ready $label", until) { p -> checkpoint(p, expected, at) { nodes ->
            if (at == Scene.MENU && expected == dirty) {
                if (control(p, nodes, "direct", save) == null || control(p, nodes, "copy", copy) == null)
                    return@checkpoint false
            }
            val item = control(p, nodes, label, target) ?: return@checkpoint false
            p.at("window token")
            windowToken = (item.root as View).windowToken
            prepared = item
            p.eq("token present", true, windowToken != null)
        } }
        val original = checkNotNull(prepared)
        val originalWindow = checkNotNull(windowToken)
        val probe = Probe("transfer $label", until)
        probe.enter()
        val checked = target and SemanticsMatcher("current $label") { node ->
            check(probe.eq("receiver", true, same(node, original)) &&
                probe.eq("window", true, (node.root as View).windowToken === originalWindow) &&
                probe.eq("enabled", true, SemanticsProperties.Disabled !in node.config) &&
                probe.eq("action", true, node.config.getOrNull(SemanticsActions.OnClick)?.action != null) &&
                probe.eq("current placement", true, visible(probe, node, label)))
            true
        }
        observe("touch $label") {
            dispatch = "$label resolving"
            ui.onNode(checked).performTouchInput {
                observe("queue $label") {
                    check(outstanding == null)
                    check(writerAt(probe, Stage.BEFORE))
                    probe.finish(true)
                    gate("touch admission $label", until)
                    if (direct) issueRequest(until)
                    outstanding = original
                    outstandingMatcher = target
                    outstandingToken = originalWindow
                    dispatch = "$label click entered"
                    click(center)
                    dispatch = "$label click queued"
                }
            }
            dispatch = "$label touch returned"
            gate("touch return $label", until)
            outstanding = null
            outstandingMatcher = null
            outstandingToken = null
        }
    }

    private fun withdraw() {
        val original = outstanding ?: return
        val match = checkNotNull(outstandingMatcher)
        val limit = minOf(now() + 10_000L, if (primary == null) end else drain)
        fun permitted(label: String) {
            check(gate(label, closing = true) < limit)
        }
        permitted("withdraw admission")
        val targets = ui.onAllNodes(match).fetchSemanticsNodes()
        check(targets.size == 1 && same(targets.single(), original))
        ui.runOnUiThread {
            observe("withdraw owner") {
                permitted("withdraw owner")
                check(mounts == 1 && disposals == 0 && registrations == 1 && removals == 0 &&
                    view.parent === host && host.childCount == 1 && host.getChildAt(0) === view &&
                    activity.findViewById<ViewGroup>(android.R.id.content) === host &&
                    token != null && view.windowToken === token && host.windowToken === token)
            }
        }
        permitted("withdraw lookup")
        ui.onNode(match and SemanticsMatcher("exact outstanding root") { node ->
            check(same(original, node) && node.layoutInfo.coordinates.isAttached &&
                outstandingToken != null && (node.root as View).windowToken === outstandingToken)
            true
        }).performTouchInput {
            observe("withdraw request") {
                permitted("withdraw")
                dispatch += " cancel requested"
                cancel()
                dispatch += " cancel queued"
            }
        }
        dispatch += " cancel returned"
        permitted("withdraw return")
        outstanding = null
    }

    private fun actions() {
        step = "settled named edit"
        current(step, seed, Scene.MAIN)
        tap("Reset Options", Scene.MAIN, header, seed)
        tap("Reset command", Scene.MENU, reset, seed)
        tap("confirm Reset", Scene.RESET, confirm, seed)
        current("dirty Reset", dirty, Scene.MAIN)
        tap("copy Options", Scene.MAIN, header, dirty)
        tap("Save As", Scene.MENU, copy, dirty)
        tap("Cancel before submit", Scene.COPY, cancel, dirty)
        current("Copy canceled", dirty, Scene.MAIN)
        tap("direct Options", Scene.MAIN, header, dirty)
        tap("Save project", Scene.MENU, save, dirty, direct = true)
        step = "direct writer held"
        val limit = cap()
        current(step, dirty, Scene.HELD, limit)
        releaseHeld(limit)
        step = "refusal handback"
        current(step, dirty, Scene.REJECTION)
        gate("route returned")
    }

    private fun shutdown() {
        close = "entered"
        synchronized(writerLock) { sealedWriter = true }
        // Mandatory release never authorizes a result after sealing.
        release.countDown()
        duty("withdraw unresolved touch") { withdraw() }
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
                    if (Thread.currentThread() === driver) restoreInterrupt = true
                    record(interrupted, "join interrupted")
                }
            }
            check(family.isCompleted && runner?.isCompleted == true &&
                engine?.currentState?.value == Recomposer.State.ShutDown)
            gate("joined", closing = true)
            joined = true
        }
        if (joined) duty("writer retirement") {
            synchronized(writerLock) {
                close += " requested=$requested admitted=$admitted entries=$arrivals exits=$exits"
                check(sealedWriter && arrivals == exits && arrivals == (if (requested) 1 else 0))
                check(!requested || admitted)
                if (primary == null) {
                    check(requested && released && returned === refusal && outstanding == null)
                }
            }
        }
        if (joined && ::store.isInitialized) duty("retired handles") {
            val before = gate("retired handles", closing = true)
            val limit = minOf(before + 10_000L, if (primary == null) end else drain)
            val handles = driverBridge("retired handles", kotlin.coroutines.EmptyCoroutineContext) {
                withTimeout(limit - before) { store.outstandingStageLeasesForTest() }
            }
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
        val photos = "work/gz-photo-projects-v2"
        val identity = "work/named-project-identities"
        val keyName = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8))
        val originals = setOf("$photos/index.json", "$photos/cutover", "$photos/records/$generation.raw",
            "$identity/photo/$keyName.id")
        val directories = setOf("", "work", "private", "temp", "data", "work/gz_pro_projects", photos,
            "$photos/records", identity, "$identity/photo",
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
                check(name == catalog || name in originals || byHash.matches(name))
                val id = key(f, false)
                check(f.length() in 1L..1_048_576L)
                val sha = digest(f.readBytes())
                if (byHash.matches(name)) check(f.nameWithoutExtension == sha)
                if (name == "$photos/records/$generation.raw") check(sha == named.project.version)
                if (name == "$identity/photo/$keyName.id") check(sha == digest(named.project.id.toByteArray(Charsets.UTF_8)))
                result += Entry(f, id, false, sha)
            }
        }
        scan(directory, "")
        check((originals + catalog).all { expected -> result.any { it.file == File(directory, expected) } })
        return result
    }

    private fun retire() {
        try {
            if (primary != null) return
            gate("release before")
            synchronized(writerLock) {
                check(sealedWriter && requested && admitted && released && arrivals == 1 && exits == 1 &&
                    returned === refusal && outstanding == null)
            }
            check(complete && joined && disposals == 1 && revision == null && removals == 1)
            checkSource()
            gate("final named proof")
            check(ProjectStore.loadNamed(context, named.project) == named)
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
    fun dirtyStandaloneResetCancelsCopyBeforeHeldUpdate() {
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
}
