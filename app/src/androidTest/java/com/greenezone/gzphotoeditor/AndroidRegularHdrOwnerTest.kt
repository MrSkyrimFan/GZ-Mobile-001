package com.greenezone.gzphotoeditor

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.ViewGroup
import android.system.Os
import android.system.OsConstants
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.DevelopControl
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditHistory
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeRegularViewport
import com.greenezone.gzphotoeditor.editor.NativeWorkCatalog
import com.greenezone.gzphotoeditor.editor.NativeWorkFailure
import com.greenezone.gzphotoeditor.editor.NativeWorkFiles
import com.greenezone.gzphotoeditor.editor.NativeWorkMode
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.NativeWorkState
import com.greenezone.gzphotoeditor.editor.NativeWorkRef
import com.greenezone.gzphotoeditor.editor.NativeWorkStore
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularHdrAlignment
import com.greenezone.gzphotoeditor.editor.RegularHdrDevelop
import com.greenezone.gzphotoeditor.editor.RegularHdrMerge
import com.greenezone.gzphotoeditor.editor.RegularHdrSource
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionToneEdits
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularHdrOwnerTest {
    @get:Rule val compose = createEmptyComposeRule()

    private var hardEnd = 0L
    private val end get() = hardEnd - 45_000L

    private fun receipt(phase: String) {
        Log.i("GzHdrOwner", phase)
    }

    private fun timely(phase: String, cutoff: Long = end): Long {
        val remaining = cutoff - SystemClock.elapsedRealtime()
        check(remaining > 0L) { "Late result at $phase" }
        return remaining
    }

    private val failure = AtomicReference<Throwable?>()

    private fun record(problem: Throwable) {
        if (failure.compareAndSet(null, problem)) return
        val first = checkNotNull(failure.get())
        if (first !== problem && first.suppressed.none { it === problem }) first.addSuppressed(problem)
    }

    private fun checkFailure() {
        failure.get()?.let { throw it }
    }

    private fun attempt(body: () -> Unit) {
        try { body() } catch (problem: Throwable) { record(problem) }
    }

    @Test fun editedHdrRevisionRetiresAtTwentyFourDraftsAndParksAtTwentyThree() {
        // Three launches, 49 seeded roots, five revisions, one named save/open and two writers.
        // All actions share 465 seconds. Reserve 45 more to drain, verify and retire.
        // The launcher retains its outer limit for uninterruptible Android framework calls.
        hardEnd = SystemClock.elapsedRealtime() + 510_000L
        check(NativeWorkFiles.MAX_DRAFTS == 24)
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val vault = Vault(target)
        attempt {
            vault.acquire()
            for (count in listOf(24, 23)) {
                timely("Start $count")
                receipt("Seed $count")
                exercise(target, vault, count)
            }
        }
        if (!vault.retained) attempt { vault.finish() }
        attempt { timely("Owner retirement", hardEnd) }
        checkFailure()
        receipt("Three hosts drained and fixtures retired")
    }

    // Only the fresh, empty vault may enter the production writer. Never claim a pre-existing file.
    private inner class Vault(private val target: Context) {
        private val root = File(target.filesDir, "regular-hdr-v1")
        private val created = Files.notExists(root.toPath(), LinkOption.NOFOLLOW_LINKS)
        private val lock = File(root, "owner-test")
        private val master = File(root, UUID.randomUUID().toString() + ".gzhdr")
        private var rootKey: Pair<Long, Long>? = null
        private var lockKey: Pair<Long, Long>? = null
        var retained = false
        private val originals = mutableMapOf<File, Pair<Pair<Long, Long>, ByteArray>>()
        lateinit var source: RegularHdrSource
        lateinit var uri: Uri
        private lateinit var revised: ByteArray

        fun acquire() {
            timely("Acquire vault")
            if (created) Files.createDirectory(root.toPath())
            rootKey = key(root, directory = true)
            check(entries().isEmpty()) { "Occupied HDR storage, no merge permitted" }
            timely("Reserve empty HDR storage")
            Files.createDirectory(lock.toPath())
            lockKey = key(lock, directory = true)
            check(entries() == setOf(lock)) { "HDR ownership changed during reservation" }

            val plates = listOf(plate(-1.0, 3, -2), plate(0.0, 0, 0))
            val offsets = listOf(RegularHdrAlignment.Offset(3, -2), RegularHdrAlignment.Offset(0, 0))
            val initial = RegularHdrDevelop.prepare(plates, reference = 1,
                motionProtection = RegularHdrMerge.MotionProtection.BALANCED,
                manualOffsets = offsets, checkActive = {})
            uri = writeOwned(master, encoded(initial))
            source = master.inputStream().use { RegularHdrSource.open(it) }
            check(NativeWorkFiles(target).ownsHdrSourceUri(uri))
            check(source.recipe.crop == RegularHdrAlignment.Crop(0, 2, 61, 62))
            revised = encoded(RegularHdrDevelop.revise(source.recipe,
                listOf(plates.first().copy(stops = -.75), plates.last()), RegularHdrMerge.MotionProtection.STRONG))
            verify()
        }

        private fun key(file: File, directory: Boolean = false): Pair<Long, Long> {
            val stat = Os.lstat(file.absolutePath)
            if (directory) check(OsConstants.S_ISDIR(stat.st_mode))
            else check(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink.toLong() == 1L)
            return stat.st_dev to stat.st_ino
        }

        private fun entries() = checkNotNull(root.listFiles()).toSet()

        private fun writeOwned(file: File, bytes: ByteArray): Uri {
            timely("Create private input")
            Files.write(file.toPath(), bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
            originals[file] = key(file) to bytes
            val uri = address(file)
            check(checkNotNull(target.contentResolver.openInputStream(uri)).use { it.readBytes() }.contentEquals(bytes))
            return uri
        }

        fun address(file: File): Uri =
            FileProvider.getUriForFile(target, target.packageName + ".hdrmerge", file)

        private fun plate(stops: Double, dx: Int, dy: Int): RegularHdrDevelop.Bracket {
            val encoded = ByteArrayOutputStream()
            PrecisionPng16.writeLinearSrgb(64, 64, encoded, fillRow = { y, row ->
                for (x in 0 until 64) {
                    val rx = x - dx
                    val ry = y - dy
                    val hash = (rx * 73 + ry * 197 + rx * ry * 23) xor (rx * 17 + ry * 31)
                    val signal = if (rx in 30..33 && ry in 26..30) 1.25f else .14f + (hash and 127) * .004f
                    val red = if (stops < 0) signal * .5f else signal
                    row[x * 3] = red
                    row[x * 3 + 1] = red * .85f
                    row[x * 3 + 2] = red * .70f
                }
            })
            val bytes = encoded.toByteArray()
            val input = writeOwned(File(lock, "plate-$dx.png"), bytes)
            return RegularHdrDevelop.Bracket(input.toString(), stops, bytes.inputStream().use {
                RegularHdrDevelop.openBracket(it, bytes.size.toLong())
            })
        }

        private fun encoded(work: RegularHdrDevelop.Prepared): ByteArray =
            ByteArrayOutputStream().also { RegularHdrSource.write(it, work.recipe, work.plan) }.toByteArray()

        fun verify(extra: File? = null) {
            check(key(root, true) == rootKey && key(lock, true) == lockKey)
            check(entries() == setOfNotNull(lock, master, extra)) { "Unexpected HDR file or missing stage" }
            check(checkNotNull(lock.listFiles()).toSet() == originals.keys - master)
            for ((file, proof) in originals) {
                check(key(file) == proof.first)
                check(file.length() == proof.second.size.toLong() && file.readBytes().contentEquals(proof.second))
            }
        }

        // prepareHdr resolves applicationContext under hdrWriter before its directory scan.
        // A pre-existing part file must never reach that scan, even after a late owner change.
        fun assertReservation() {
            check(key(root, true) == rootKey && key(lock, true) == lockKey)
            check(entries().none { it.name.startsWith("stage-") && it.name.endsWith(".part") }) {
                "A second HDR producer has occupied the reservation"
            }
        }

        fun stage(): Pair<File, Pair<Long, Long>> {
            val file = (entries() - lock - master).single()
            verify(file)
            val id = key(file)
            check(NativeWorkFiles(target).ownsHdrSourceUri(address(file)))
            check(file.length() == revised.size.toLong() && file.readBytes().contentEquals(revised))
            return file to id
        }

        fun removeAdopted(receipt: Pair<File, Pair<Long, Long>>) {
            check(stage() == receipt)
            timely("Retire adopted stage", hardEnd)
            Files.delete(receipt.first.toPath())
            verify()
        }

        fun finish() {
            if (rootKey == null) return
            check(key(root, true) == rootKey)
            if (lockKey != null) {
                check(key(lock, true) == lockKey)
                for ((file, proof) in originals) {
                    check(key(file) == proof.first && file.length() == proof.second.size.toLong())
                    check(file.readBytes().contentEquals(proof.second))
                    timely("Retire input", hardEnd)
                    Files.delete(file.toPath())
                }
                check(key(lock, true) == lockKey)
                timely("Retire reservation", hardEnd)
                Files.delete(lock.toPath())
            }
            if (created) {
                check(key(root, true) == rootKey && entries().isEmpty())
                timely("Retire vault", hardEnd)
                Files.delete(root.toPath())
            }
        }
    }

    private fun <T> NativeWorkResult<T>.ok(): T = when (this) {
        is NativeWorkResult.Ok -> value
        is NativeWorkResult.Failed -> error("Native fixture failed: $reason")
    }

    private data class Seed(val initial: NativeWorkState, val drafts: Map<NativeWorkRef, NativeWorkState>)

    private suspend fun seed(store: NativeWorkStore, vault: Vault, count: Int): Seed {
        val drafts = mutableMapOf<NativeWorkRef, NativeWorkState>()
        var catalog = store.recover().ok()
        check(catalog == NativeWorkCatalog())
        fun root(): NativeWorkState {
            val id = UUID.randomUUID().toString()
            val clean = EditDocument()
            val photo = NativeRegularState(id, id, 0L, 1L, vault.uri, clean, clean, clean, clean,
                EditHistory(), null, vault.source.identity, RegularPrecisionFormat.HDR_FLOAT,
                viewport = NativeRegularViewport("LOOKS", 1f, 0f, 0f, precisionControl = DevelopControl.HIGHLIGHTS))
            return NativeWorkState(id, NativeWorkMode.REGULAR, photo, null, null)
        }
        repeat(count) {
            val draft = store.prepare(root()).ok()
            try {
                catalog = store.acknowledge(catalog.revision, active = null,
                    displaced = draft, route = NativeWorkMode.REGULAR).ok()
                drafts[catalog.drafts.last().ref] = draft.state
            } finally { store.release(draft) }
        }
        check(catalog.drafts.map { it.ref.id }.distinct().size == count)
        val initial = root()
        val active = store.prepare(initial).ok()
        try {
            check(store.acknowledge(catalog.revision, active).ok().active?.ref?.id == initial.id)
        } finally { store.release(active) }
        return Seed(initial, drafts)
    }

    private data class Boundary(
        val job: Job, val owner: Job, val catalog: NativeWorkCatalog, val active: NativeWorkState, val leases: Int,
        val stage: Pair<File, Pair<Long, Long>>
    )

    private fun <T> bounded(cutoff: Long, phase: () -> String, work: suspend () -> T): T {
        try {
            val result = runBlocking { withTimeout(cutoff - SystemClock.elapsedRealtime()) { work() } }
            check(SystemClock.elapsedRealtime() < cutoff) { "Late result at ${phase()}" }
            return result
        } catch (timeout: TimeoutCancellationException) {
            timeout.addSuppressed(AssertionError("Suspended at ${phase()}"))
            throw timeout
        }
    }

    private fun <T> main(block: () -> T): T {
        var outcome: Result<T>? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { outcome = runCatching { block() } }
        return checkNotNull(outcome).getOrThrow()
    }

    private fun ownerOf(root: Job, child: Job): Job? {
        val children = root.children.toList()
        if (children.any { it === child }) return root
        for (branch in children) ownerOf(branch, child)?.let { return it }
        return null
    }

    // Keep the Android frame clock and runner. Intercept only a brand-new direct child
    // of the screen scope observed in a real publication, inside one synchronous action.
    private data class Ticket(val job: Job, val context: CoroutineContext, val block: Runnable)

    private inner class Gate(private val delegate: CoroutineDispatcher, private val thread: Thread) :
        CoroutineDispatcher() {
        private var owner: Job? = null
        private var existing = emptyList<Job>()
        private val held = mutableListOf<Ticket>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (Thread.currentThread() === thread) {
                val child = context[Job]
                if (child != null && owner?.children?.any { it === child } == true &&
                    existing.none { it === child }) {
                    held += Ticket(child, context, block)
                    return
                }
            }
            delegate.dispatch(context, block)
        }

        fun transfer(scope: Job, early: Boolean, adopt: () -> Boolean, inspect: () -> Unit): Job {
            var captured: Job? = null
            try {
                val child = main {
                    check(Thread.currentThread() === thread && scope.isActive && owner == null && held.isEmpty())
                    existing = scope.children.toList()
                    timely("Invoke retained Adopt")
                    owner = scope
                    try { check(adopt()) } finally {
                        owner = null
                        existing = emptyList()
                    }
                    held.single().job
                }
                check(child.isActive && scope.children.any { it === child })
                inspect()
                timely("Release held load")
                if (early) {
                    child.cancel()
                    check(child.isCancelled && !child.isCompleted)
                }
                captured = child
            } catch (problem: Throwable) {
                record(problem)
            } finally {
                main {
                    for (ticket in held) {
                        if (captured == null) attempt { ticket.job.cancel() }
                        attempt { delegate.dispatch(ticket.context, ticket.block) }
                    }
                    held.clear()
                }
            }
            checkFailure()
            return checkNotNull(captured)
        }
    }

    private inner class Host(val fixture: RegularDngWorkspace, val vault: Vault, private val root: File,
        private val named: Boolean = false) {
        val storage = object : ContextWrapper(fixture.storage) {
            override fun getDataDir(): File = root
            override fun getApplicationContext(): Context = this
        }
        val pickers = RegularDngPickers()
        val store = NativeWorkStore(storage)
        val boundary = AtomicReference<Boundary?>()
        val barrier = AtomicReference<CompletableDeferred<Unit>?>()
        val restored = java.util.concurrent.CopyOnWriteArrayList<String>()
        private val parent = SupervisorJob()
        private val environment = AndroidUiDispatcher.Main + parent +
            CoroutineExceptionHandler { _, cause -> record(cause) }
        private val gate = Gate(environment[ContinuationInterceptor] as CoroutineDispatcher, main { Thread.currentThread() })
        private val engine = Recomposer(environment + gate)
        private lateinit var runner: Job
        private lateinit var view: ComposeView
        var stopped = false
            private set
        var drained = false
            private set

        init {
            check(storage.filesDir == File(root, "files") && storage.cacheDir == File(root, "cache"))
            check(storage.dataDir == root && storage.applicationContext === storage)
            check(Files.notExists(File(root, "shared_prefs").toPath(), LinkOption.NOFOLLOW_LINKS))
            for (file in listOf(storage.filesDir, storage.cacheDir)) {
                check(Files.isDirectory(file.toPath(), LinkOption.NOFOLLOW_LINKS) && file.canonicalFile == file)
            }
        }

        fun start() = main {
            timely("Start owner runner")
            runner = CoroutineScope(environment).launch(start = CoroutineStart.UNDISPATCHED) {
                engine.runRecomposeAndApplyChanges()
            }
            left("Started owner runner")
        }

        fun attach(activity: ComponentActivity) {
            timely("Attach editor")
            // Only the HDR writer needs the real provider root. Project and native readers
            // see private files, cache, preferences and a private legacy data directory.
            val app = object : ContextWrapper(activity.applicationContext) {
                override fun getApplicationContext(): Context = this
                override fun getDataDir(): File = root
                override fun getCacheDir(): File = storage.cacheDir
                override fun getSharedPreferences(name: String, mode: Int) = storage.getSharedPreferences(name, mode)
            }
            val context = object : ContextWrapper(activity) {
                override fun getApplicationContext(): Context {
                    vault.assertReservation()
                    return app
                }
                override fun getDataDir(): File = root
                override fun getFilesDir(): File = storage.filesDir
                override fun getCacheDir(): File = storage.cacheDir
                override fun getSharedPreferences(name: String, mode: Int) = storage.getSharedPreferences(name, mode)
            }
            check(context.dataDir == root) { "Activity data escaped workspace" }
            check(app.dataDir == root) { "Application data escaped workspace" }
            check(context.filesDir == storage.filesDir) { "Editor files escaped workspace" }
            check(context.cacheDir == storage.cacheDir && app.cacheDir == storage.cacheDir)
            view = ComposeView(activity)
            view.setParentCompositionContext(engine)
            activity.setContentView(view)
            view.setContent {
                CompositionLocalProvider(LocalContext provides context, LocalActivityResultRegistryOwner provides pickers) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        PhotoEditorScreen(recoverStandaloneRegular = true, onNativeRestoreStage = { restored.add(it) },
                            onNativeExportStage = fixture.onNativeExportStage,
                            beforeNativeOpenPublication = {
                                try {
                                    val job = currentCoroutineContext().job
                                    val owner = checkNotNull(ownerOf(parent, job))
                                    val catalog = store.recover().ok()
                                    val active = store.load(checkNotNull(catalog.active).ref).ok().state
                                    val seen = Boundary(job, owner, catalog, active, store.outstandingStageLeasesForTest(),
                                        withContext(Dispatchers.IO) { vault.stage() })
                                    val expected = if (named) 1 else 2
                                    check(seen.leases == expected) { "Publication leases=${seen.leases}/$expected" }
                                    check(boundary.compareAndSet(null, seen)) { "Repeated publication" }
                                    barrier.get()?.await()
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (problem: Throwable) {
                                    record(problem)
                                    throw problem
                                }
                            })
                    }
                }
            }
        }

        fun left(phase: String): Long {
            checkFailure()
            val state = engine.currentState.value
            check(runner.isActive && parent.isActive &&
                (state == Recomposer.State.Idle || state == Recomposer.State.PendingWork)) {
                "$phase recomposer=$state runner=${runner.isActive} owner=${parent.isActive}"
            }
            return timely(phase)
        }

        fun transfer(owner: Job, early: Boolean, adopt: () -> Boolean, inspect: () -> Unit): Job {
            left("Take Adopt")
            return gate.transfer(owner, early, adopt, inspect)
        }

        // A suspended publication can animate until the test releases it.
        fun frames(phase: String) {
            left(phase)
            bounded(end, { "$phase private frames" }) {
                withContext(AndroidUiDispatcher.Main) {
                    left(phase)
                    Snapshot.sendApplyNotifications()
                    val first = withFrameNanos { it }
                    check(withFrameNanos { it } > first)
                }
            }
            left(phase)
        }

        fun settled(phase: String) {
            frames(phase)
            bounded(end, { "$phase idle" }) { engine.awaitIdle() }
            left(phase)
        }

        fun waitFor(phase: String, sample: () -> Pair<Boolean, String>) {
            var first: String? = null
            var last = "no sample"
            try {
                compose.waitUntil(left(phase)) {
                    frames("$phase $last")
                    val (matched, observed) = sample()
                    if (!matched && first == null) first = observed
                    last = observed
                    left("$phase $last")
                    matched
                }
            } catch (timeout: ComposeTimeoutException) {
                timeout.addSuppressed(AssertionError("$phase first=$first last=$last"))
                throw timeout
            }
            left("$phase $last")
        }

        fun mounted() {
            waitFor("Attached owner frame") {
                bounded(end, { "Owner layout" }) {
                    withContext(AndroidUiDispatcher.Main) {
                        left("Owner layout")
                        (view.isAttachedToWindow && view.hasComposition && view.isLaidOut &&
                            view.isShown && view.width > 0 && view.height > 0) to
                            "attached=${view.isAttachedToWindow} composed=${view.hasComposition} " +
                            "shown=${view.isShown} layout=${view.isLaidOut} size=${view.width}x${view.height}"
                    }
                }
            }
        }

        fun stop() {
            check(!stopped)
            stopped = true
            val started = ::runner.isInitialized
            if (started) attempt { check(runner.isActive) { "Runner ended before shutdown" } }
            if (::view.isInitialized) {
                attempt { main { (view.parent as? ViewGroup)?.removeView(view) } }
                attempt { main { view.disposeComposition() } }
                attempt { main { check(!view.isAttachedToWindow && !view.hasComposition) } }
            }
            attempt { engine.cancel() }
            attempt { parent.cancel() }
            attempt {
                var phase = "Recomposer shutdown"
                bounded(hardEnd, { phase }) {
                    engine.join()
                    phase = "Composition runner"
                    if (started) runner.join()
                    phase = "Owner children"
                    parent.join()
                    phase = "Publication job"
                    boundary.get()?.job?.join()
                    phase = "Lease retirement"
                    check(store.outstandingStageLeasesForTest() == 0)
                }
                check(parent.isCompleted && parent.children.none() && (!started || runner.isCompleted))
                check(engine.currentState.value == Recomposer.State.ShutDown)
                if (::view.isInitialized) main { check(!view.isAttachedToWindow && !view.hasComposition) }
                timely("Host drained", hardEnd)
                drained = true
            }
        }
    }

    private fun exercise(target: Context, vault: Vault, count: Int) {
        val cache = target.cacheDir.canonicalFile
        timely("Create $count workspace")
        val root = Files.createTempDirectory(cache.toPath(), "r07-hdr-owner-").toFile()
        fun identity(): Pair<Long, Long> {
            check(root.parentFile == cache && root.canonicalFile == root)
            val stat = Os.lstat(root.absolutePath)
            check(OsConstants.S_ISDIR(stat.st_mode))
            return stat.st_dev to stat.st_ino
        }
        val acquired = identity()
        var workspace: RegularDngWorkspace? = null
        var mounted = false
        var verified: Boundary? = null
        vault.retained = true
        attempt {
            val fixture = RegularDngWorkspace(target, root)
            workspace = fixture
            timely("Launch $count")
            fun visit(host: Host, phase: String, prepare: () -> Unit, run: () -> Unit) {
                try {
                    host.start()
                    check(identity() == acquired)
                    prepare()
                    host.left("Start $phase")
                    ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                        try {
                            host.left("Launched $phase")
                            scenario.onActivity { activity ->
                                attempt {
                                    host.left("Mount $phase")
                                    mounted = true
                                    host.attach(activity)
                                }
                            }
                            checkFailure()
                            host.mounted()
                            receipt("Mounted $phase")
                            run()
                        } catch (problem: Throwable) {
                            record(problem)
                        } finally {
                            host.stop()
                        }
                    }
                } catch (problem: Throwable) {
                    record(problem)
                    if (!host.stopped) host.stop()
                }
                checkFailure()
                timely("Closed $phase", hardEnd)
                check(host.drained) { "Host did not drain at $phase" }
                check(identity() == acquired)
                receipt("Drained $phase")
            }

            val host = Host(fixture, vault, root)
            lateinit var seeded: Seed
            lateinit var seen: Boundary
            visit(host, "$count drafts", {
                seeded = bounded(end, { "Seed $count drafts" }) { seed(host.store, vault, count) }
            }) {
                seen = drive(host, seeded.initial, count)
            }
            check(seen.job.isCompleted) { "Physical adoption job incomplete" }
            check(seen.owner.isCompleted) { "Publication scope incomplete" }
            check(!seen.job.isCancelled) { "Physical adoption was cancelled" }
            val (catalog, adopted) = bounded(end, { "Verify owner and $count drafts" }) {
                verifyEnd(host.store, vault, seen, seeded.drafts)
            }
            if (count == 23) {
                timely("Begin named host")
                val next = Host(fixture, vault, root, named = true)
                lateinit var delivery: HdrNamedDelivery
                visit(next, "Named HDR", {
                    check(fixture.onNativeExportStage == null)
                    check(next.pickers !== host.pickers && next.store !== host.store)
                    delivery = HdrNamedDelivery(compose, next.pickers, next.storage, target, next.store,
                        next::left, next::frames)
                    fixture.onNativeExportStage = delivery.onExportStage
                }) {
                    awaitEditor(next, "Adjust Exposure")
                    check(committed(next, adopted, "Restored revised owner") == catalog)
                    check(next.boundary.get() == null && vault.stage() == seen.stage)
                    next.left("Enter named delivery")
                    receipt("Revised owner restored")
                    delivery.verify(adopted)
                    next.waitFor("Named Open completed") {
                        val job = next.boundary.get()?.job
                        (job?.isCompleted == true) to "entered=${job != null} complete=${job?.isCompleted}"
                    }
                    val open = checkNotNull(next.boundary.get())
                    check(open.owner.isActive && !open.job.isCancelled) { "Named Open did not complete normally" }
                    check(open.leases == 1) { "Named Open leases=${open.leases}" }
                    next.settled("Named deliveries verified")
                }
                val open = checkNotNull(next.boundary.get())
                check(open.owner.isCompleted) { "Named scope did not drain" }
                check(open.job.isCompleted && !open.job.isCancelled) { "Named publication did not drain normally" }
                bounded(hardEnd, { "Recheck named owner and parked drafts" }) {
                    verifyNamed(next, catalog, adopted, seen, open, seeded.drafts)
                }
                check(identity() == acquired)
                checkFailure()
                timely("Retire named outputs", hardEnd)
                delivery.retire()
                fixture.onNativeExportStage = null
                check(vault.stage() == seen.stage)
                timely("Named outputs retired", hardEnd)
                receipt("Named owner, PQ and SDR verified and outputs retired")
            }
            verified = seen
        }
        // Before mount no producer has escaped. After mount require a complete result and drain.
        if (!mounted || verified != null) attempt {
            val fixture = workspace
            if (fixture == null) {
                check(identity() == acquired)
                timely("Retire unused workspace", hardEnd)
                for (name in listOf("files", "cache")) {
                    val file = File(root, name)
                    if (Files.isDirectory(file.toPath(), LinkOption.NOFOLLOW_LINKS)) Files.delete(file.toPath())
                }
                Files.delete(root.toPath())
            } else {
                bounded(hardEnd, { "Retire $count leases" }) { check(fixture.store.outstandingStageLeasesForTest() == 0) }
                check(identity() == acquired)
                check(root.walkTopDown().onFail { _, error -> throw error }.none { Files.isSymbolicLink(it.toPath()) })
                timely("Retire $count workspace", hardEnd)
                fixture.close()
            }
            check(Files.notExists(root.toPath(), LinkOption.NOFOLLOW_LINKS))
            if (verified != null && count == 23) vault.removeAdopted(checkNotNull(verified).stage)
            vault.verify()
            vault.retained = false
            timely("Retired $count workspace", hardEnd)
            receipt("Retired $count workspace")
        }
        checkFailure()
    }

    private fun committed(host: Host, intended: NativeWorkState, phase: String,
        prior: NativeWorkCatalog? = null): NativeWorkCatalog {
        val store = host.store
        val expected = checkNotNull(intended.regular)
        var matched: NativeWorkCatalog? = null
        host.waitFor(phase) {
            val (catalog, actual, leases) = bounded(end, { "Read $phase" }) {
                val catalog = store.recover().ok()
                val loaded = when (val result = store.load(checkNotNull(catalog.active).ref)) {
                    is NativeWorkResult.Ok -> result.value.state
                    is NativeWorkResult.Failed -> {
                        check(result.reason == NativeWorkFailure.STALE)
                        null
                    }
                }
                Triple(catalog, loaded, if (prior == null) null else store.outstandingStageLeasesForTest())
            }
            if (prior != null) {
                check(catalog.drafts == prior.drafts) { "$phase parked drafts changed" }
                if (catalog != prior) check(catalog.revision == prior.revision + 1L) {
                    "$phase catalog=${catalog.revision} expected=${prior.revision + 1L}"
                }
                check(leases != null && leases in 0..1) { "$phase leases=$leases" }
            }
            val same = actual == intended && (prior == null || catalog != prior && leases == 0)
            if (same) matched = catalog
            val state = actual?.regular
            same to "catalog=${catalog.revision} leases=$leases loaded=${state != null} " +
                "owner=${actual?.id == intended.id} doc=${state?.document == expected.document} " +
                "revision=${state?.contentRevision}/${expected.contentRevision} history=${state?.history == expected.history} " +
                "viewport=${state?.viewport == expected.viewport}"
        }
        return checkNotNull(matched)
    }

    private fun tap(host: Host, label: String, tag: Boolean = true, scroll: Boolean = false) {
        val node = if (tag) compose.onNodeWithTag(label) else compose.onNodeWithText(label, substring = false)
        val match = if (tag) hasTestTag(label) else hasText(label, substring = false)
        host.waitFor(label) {
            val enabled = compose.onAllNodes(match and isEnabled()).fetchSemanticsNodes().size
            (enabled == 1) to "enabled=$enabled"
        }
        if (scroll) {
            host.left("Scroll $label")
            node.performScrollTo()
            host.frames("Scrolled $label")
        }
        host.waitFor("Visible $label") {
            val visible = node.isDisplayed()
            visible to "visible=$visible"
        }
        node.assertIsEnabled().assertIsDisplayed()
        host.left("Touch $label")
        node.performTouchInput { click(center) }
        host.frames("Touched $label")
    }

    private fun selected(host: Host, label: String) {
        host.waitFor("Selected $label") {
            val nodes = compose.onAllNodes(hasText(label, substring = false)).fetchSemanticsNodes()
            val value = nodes.singleOrNull()?.config?.getOrNull(SemanticsProperties.Selected)
            (value == true) to "count=${nodes.size} selected=$value"
        }
        compose.onNodeWithText(label, substring = false).assertIsSelected()
        host.left("Confirmed $label")
    }

    private val motion = "regular-hdr-motion-open"
    private val adopt = "regular-hdr-motion-adopt"

    private fun render(host: Host): Pair<File, Pair<Long, Long>> {
        val preview = "regular-hdr-motion-preview"
        tap(host, motion, scroll = true)
        selected(host, "Balanced")
        tap(host, "Strong", tag = false, scroll = true)
        selected(host, "Strong")
        tap(host, "regular-hdr-bracket-exposures", scroll = true)
        val field = "regular-hdr-bracket-exposure-0"
        host.waitFor("Short bracket field") {
            val enabled = compose.onAllNodes(hasTestTag(field) and isEnabled()).fetchSemanticsNodes().size
            (enabled == 1) to "enabled=$enabled"
        }
        val short = compose.onNodeWithTag(field)
        short.performScrollTo()
        host.frames("Show short stop")
        short.assertIsEnabled().assertIsDisplayed()
        host.left("Edit short stop")
        short.performTextReplacement("-0.75")
        host.frames("Set exposure")
        short.performImeAction()
        host.frames("Finish exposure")
        host.vault.verify()
        host.left("Start render")
        tap(host, "regular-hdr-motion-preview-action")
        val image = compose.onNodeWithTag(preview)
        host.waitFor("Revised preview") {
            val errors = compose.onAllNodesWithTag("regular-hdr-motion-status").fetchSemanticsNodes().size
            check(errors == 0) { "HDR preview status count=$errors" }
            val previews = compose.onAllNodesWithTag(preview).fetchSemanticsNodes().size
            (previews == 1) to "previews=$previews"
        }
        image.performScrollTo()
        host.waitFor("Unclipped preview") {
            val node = image.fetchSemanticsNode()
            val shown = node.boundsInRoot
            val size = node.size
            (size.width >= 61 && size.height >= 62 && shown.width + 1f >= size.width &&
                shown.height + 1f >= size.height) to "size=$size shown=$shown"
        }
        val size = image.assertIsDisplayed().fetchSemanticsNode().size
        host.left("Capture preview")
        val capture = image.captureToImage()
        try {
            host.left("Captured preview")
            val pixels = capture.toPixelMap()
            check(size.width == pixels.width && size.height == pixels.height)
            val fit = min(pixels.width / 61f, pixels.height / 62f)
            check(fit >= 1f)
            val rw = (61 * fit).roundToInt()
            val rh = (62 * fit).roundToInt()
            val ox = ((pixels.width - rw) / 2f).roundToInt()
            val oy = ((pixels.height - rh) / 2f).roundToInt()
            val high = pixels[ox + 63 * rw / 122, oy + 53 * rh / 124]
            assertEquals(207.0, high.red * 255.0, 2.0)
            assertEquals(193.0, high.green * 255.0, 2.0)
            assertEquals(177.0, high.blue * 255.0, 2.0)
            // The highlight alone is also possible with -1 EV global compensation.
            val transition = pixels[ox + 18 * rw / 61, oy + 23 * rh / 62]
            assertEquals(184.0, transition.red * 255.0, 2.0)
            assertEquals(171.0, transition.green * 255.0, 2.0)
            assertEquals(157.0, transition.blue * 255.0, 2.0)
        } catch (problem: Throwable) {
            record(problem)
        } finally {
            attempt { capture.asAndroidBitmap().recycle() }
        }
        host.left("Verify stage")
        val stage = host.vault.stage()
        host.waitFor("Adopt available") {
            val ready = compose.onAllNodes(hasTestTag(adopt) and isEnabled()).fetchSemanticsNodes().size
            val visible = compose.onNodeWithTag(adopt).isDisplayed()
            (ready == 1 && visible) to "enabled=$ready visible=$visible"
        }
        return stage
    }

    private fun awaitEditor(host: Host, label: String) {
        val slider = compose.onNodeWithContentDescription(label, substring = false)
        val stages = listOf("Store recovery started", "Store recovered", "Active record load started",
            "Active record loaded", "Photo preparation started", "Photo prepared", "Work installed", "Editor marked ready")
        host.waitFor("HDR mounted $label") {
            val ready = host.restored.filter { it in stages }
            check(stages.take(ready.size) == ready) { "Unexpected restore order $ready" }
            val shown = slider.isDisplayed()
            val enabled = compose.onAllNodes(hasContentDescription(label) and isEnabled())
                .fetchSemanticsNodes().size
            (ready == stages && shown && enabled == 1) to "restore=$ready shown=$shown enabled=$enabled"
        }
        host.settled("Ready $label")
    }

    private fun drive(host: Host, initial: NativeWorkState, count: Int): Boundary {
        val prior = checkNotNull(initial.regular)
        val slider = compose.onNodeWithContentDescription("Adjust Highlights", substring = false)
        awaitEditor(host, "Adjust Highlights")
        fun highlights(expected: Float, enabled: Boolean) {
            host.waitFor("Highlights $expected") {
                val value = slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
                val matches = compose.onAllNodes(hasContentDescription("Adjust Highlights") and isEnabled())
                    .fetchSemanticsNodes().size
                (value == expected && matches == (if (enabled) 1 else 0)) to "value=$value enabled=$matches/$enabled"
            }
        }
        highlights(0f, true)
        slider.assertIsDisplayed().assertIsEnabled()
        host.left("Highlights drag")
        slider.performTouchInput { swipe(center, Offset(1f, center.y), durationMillis = 360) }
        highlights(-.75f, true)
        val document = prior.document.copy(precisionTone = RegularPrecisionToneEdits(highlightsEv = -.75f))
        val edited = prior.copy(document = document, contentRevision = prior.contentRevision + 1,
            history = prior.history.checkpoint(prior.document, document))
        var intended = initial.copy(regular = edited)
        var before = committed(host, intended, "Durable Highlights")
        check(before.drafts.size == count)
        host.vault.verify()
        receipt("Verified Highlights $count")

        fun publication(stage: Pair<File, Pair<Long, Long>>, paused: Boolean): Boundary {
            host.waitFor("Publication paused=$paused") {
                val seen = host.boundary.get()
                val job = seen?.job
                (job != null && (if (paused) job.isActive else job.isCompleted)) to
                    "entered=${job != null} active=${job?.isActive} complete=${job?.isCompleted}"
            }
            val seen = checkNotNull(host.boundary.get())
            check(!seen.job.isCancelled && seen.owner.isActive)
            check(seen.leases == 2) { "Expected two prepared roots, found ${seen.leases}" }
            check(seen.stage == stage) { "Wrong revised master" }
            check(seen.catalog == before && seen.active == intended) { "Wrong outgoing state" }
            if (paused) check(host.vault.stage() == stage)
            host.left("Checked publication")
            return seen
        }

        fun retired(stage: Pair<File, Pair<Long, Long>>, job: Job, cancelled: Boolean, phase: String,
            checkpointPending: Boolean = false) {
            bounded(end, { "$phase load" }) { job.join() }
            check(job.isCompleted && job.isCancelled == cancelled)
            host.frames("$phase completion")
            check(Files.notExists(stage.first.toPath(), LinkOption.NOFOLLOW_LINKS))
            host.vault.verify()
            if (!checkpointPending) bounded(end, { "$phase leases" }) {
                check(host.store.outstandingStageLeasesForTest() == 0)
            }
            host.left("$phase retired")
        }

        if (count == 23) {
            // Capture the semantic actions while enabled. Use actual touches to learn the
            // undo/redo pair, then exercise the retained callbacks during a later busy interval.
            fun captureHistory(label: String): () -> Boolean {
                val node = compose.onNodeWithContentDescription(label, substring = false)
                host.waitFor("Enabled $label") {
                    val enabled = compose.onAllNodes(hasContentDescription(label) and isEnabled())
                        .fetchSemanticsNodes().size
                    (enabled == 1) to "enabled=$enabled"
                }
                val action = node.assertIsDisplayed().assertIsEnabled().fetchSemanticsNode()
                    .config[SemanticsActions.OnClick].action
                host.left("Touch $label")
                node.performTouchInput { click(center) }
                return checkNotNull(action)
            }
            val undo = captureHistory("Undo")
            highlights(0f, true)
            val redo = captureHistory("Redo")
            highlights(-.75f, true)
            fun revised(delta: Long) = initial.copy(regular = edited.copy(contentRevision = edited.contentRevision + delta))
            intended = revised(2L)
            val fresh = committed(host, intended, "Physical Undo and Redo")
            check(fresh.drafts == before.drafts)
            before = fresh
            val stage = render(host)
            val release = CompletableDeferred<Unit>()
            check(host.barrier.compareAndSet(null, release))
            tap(host, adopt)
            val stale = publication(stage, paused = true)
            fun deliver(action: () -> Boolean, name: String, expected: Float) {
                main {
                    host.left("Retained $name")
                    check(stale.job.isActive && !release.isCompleted && action())
                }
                highlights(expected, false)
            }
            deliver(undo, "Undo", 0f)
            deliver(redo, "Redo", -.75f)
            check(host.vault.stage() == stage)
            bounded(end, { "Suspended publication leases" }) { check(host.store.outstandingStageLeasesForTest() == 2) }
            host.left("Release stale publication")
            check(release.complete(Unit))
            retired(stage, stale.job, cancelled = false, phase = "Equal document later revision",
                checkpointPending = true)
            highlights(-.75f, true)
            check(host.boundary.compareAndSet(stale, null) && host.barrier.compareAndSet(release, null))
            intended = revised(4L)
            val later = committed(host, intended, "Checkpoint retained Undo and Redo", before)
            host.settled("Retained checkpoint")
            bounded(end, { "Settled checkpoint" }) {
                check(host.store.recover().ok() == later) { "Checkpoint changed while settling" }
                val leases = host.store.outstandingStageLeasesForTest()
                check(leases == 0) { "Settled checkpoint leases=$leases" }
            }
            check(later.drafts == before.drafts && later.revision == before.revision + 1L)
            before = later
            receipt("Retained Undo Redo same document revision plus two retired")
        }

        // A separate, ungated touch exercises the full refusal or successful adoption.
        val stage = render(host)
        tap(host, adopt)
        val seen = publication(stage, paused = false)
        val full = "Working drafts are full. Free a draft slot before opening a revised copy. Your HDR merge is unchanged."
        if (count == 24) {
            host.waitFor("Full working drafts explanation") {
                val title = compose.onNodeWithText("Could not open the work", substring = false).isDisplayed()
                val reason = compose.onNodeWithText(full, substring = false).isDisplayed()
                (title && reason) to "title=$title reason=$reason"
            }
            retired(stage, seen.job, cancelled = false, phase = "Full drafts")
            tap(host, "OK", tag = false)
            host.waitFor("Refusal dismissed") {
                val remaining = compose.onAllNodes(hasText(full, substring = false)).fetchSemanticsNodes().size
                val visible = slider.isDisplayed()
                (remaining == 0 && visible) to "remaining=$remaining visible=$visible"
            }
            highlights(-.75f, true)
            check(committed(host, intended, "Refusal preserved owner") == before)
            receipt("Full drafts refused and recovered")
        } else {
            host.waitFor("Revised owner controls") {
                val enabled = compose.onAllNodes(hasContentDescription("Adjust Exposure") and isEnabled())
                    .fetchSemanticsNodes().size
                (enabled == 1) to "enabled=$enabled"
            }
            compose.onNodeWithText(full, substring = false).assertDoesNotExist()
            check(host.vault.stage() == stage)
            receipt("Revised owner mounted")
        }
        tap(host, motion, scroll = true)
        selected(host, if (count == 24) "Balanced" else "Strong")
        tap(host, "regular-hdr-motion-cancel")
        host.waitFor("Returned to editor") {
            val open = compose.onAllNodes(hasTestTag(motion) and isEnabled()).fetchSemanticsNodes().size
            val dialog = compose.onAllNodesWithTag("regular-hdr-motion-cancel").fetchSemanticsNodes().size
            (open == 1 && dialog == 0) to "open=$open dialog=$dialog"
        }
        host.settled("Returned to editor")

        if (count == 24) {
            check(host.boundary.compareAndSet(seen, null))
            for (early in listOf(false, true)) {
                val phase = if (early) "Before entry" else "After entry"
                val candidate = render(host)
                val action = checkNotNull(compose.onNodeWithTag(adopt).assertIsEnabled().assertIsDisplayed()
                    .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                val blocked = CompletableDeferred<Unit>()
                check(host.barrier.compareAndSet(null, blocked))
                val load = host.transfer(seen.owner, early, action) {
                    // The preview is already surrendered. Drain the dialog's disposal while
                    // the one new screen continuation is still held, then check its exact file.
                    host.waitFor("$phase dialog surrendered") {
                        val remaining = compose.onAllNodesWithTag(adopt).fetchSemanticsNodes().size
                        (remaining == 0) to "remaining=$remaining"
                    }
                    check(host.boundary.get() == null && host.vault.stage() == candidate)
                    bounded(end, { "$phase held leases" }) { check(host.store.outstandingStageLeasesForTest() == 0) }
                }
                if (!early) {
                    val entered = publication(candidate, paused = true)
                    check(entered.job === load && entered.owner === seen.owner)
                    host.left("Cancel entered load")
                    load.cancel()
                    retired(candidate, load, cancelled = true, phase = phase)
                    check(host.boundary.compareAndSet(entered, null))
                    highlights(-.75f, true)
                } else {
                    retired(candidate, load, cancelled = true, phase = phase)
                    check(host.boundary.get() == null)
                }
                check(host.barrier.compareAndSet(blocked, null))
                blocked.cancel()
                check(seen.owner.isActive && committed(host, intended, "$phase preserved owner") == before)
                receipt("$phase cancellation retired")
            }
            // This host ends here. The cancelled body never reset its pending departure.
        }
        host.left("Verified owner actions $count")
        return seen
    }

    private suspend fun verifyEnd(store: NativeWorkStore, vault: Vault, seen: Boundary,
        drafts: Map<NativeWorkRef, NativeWorkState>): Pair<NativeWorkCatalog, NativeWorkState> {
        val count = drafts.size
        check(seen.catalog.drafts.map { it.ref } == drafts.keys.toList())
        for ((ref, state) in drafts) check(store.load(ref).ok().state == state) { "Seeded draft changed" }
        check(store.outstandingStageLeasesForTest() == 0)
        val after = store.recover().ok()
        val active = store.load(checkNotNull(after.active).ref).ok().state
        check(after.drafts.take(count) == seen.catalog.drafts) { "Previous draft references changed" }
        if (count == 24) {
            check(after == seen.catalog) { "Refused adoption changed catalog" }
            check(active == seen.active) { "Refused adoption changed owner or edits" }
            check(Files.notExists(seen.stage.first.toPath(), LinkOption.NOFOLLOW_LINKS))
            vault.verify()
        } else {
            check(after.revision == seen.catalog.revision + 1 && after.drafts.size == 24)
            val parked = after.drafts.last().ref
            check(parked.id == seen.active.id && parked.revision == after.revision)
            check(store.load(parked).ok().state == seen.active) { "Parked document or history changed" }
            val prior = checkNotNull(seen.active.regular)
            check(active.id != prior.ownerId)
            check(vault.stage() == seen.stage)
            val file = seen.stage.first
            val revised = file.inputStream().use { RegularHdrSource.open(it) }
            check(revised.recipe.motionProtection == RegularHdrMerge.MotionProtection.STRONG)
            check(revised.recipe.inputs == vault.source.recipe.inputs.mapIndexed { index, plate ->
                if (index == 0) plate.copy(stops = -.75) else plate
            })
            val copy = NativeRegularState(active.id, active.id, 0L, prior.contentRevision + 1,
                vault.address(file), prior.document, prior.document, prior.document, EditDocument(),
                EditHistory(), null, revised.identity, RegularPrecisionFormat.HDR_FLOAT)
            check(active == NativeWorkState(active.id, NativeWorkMode.REGULAR, copy, null, null)) {
                "Adopted owner, retained Highlights, revision or baseline mismatch"
            }
        }
        return after to active
    }

    private suspend fun verifyNamed(host: Host, prior: NativeWorkCatalog, adopted: NativeWorkState,
        seen: Boundary, open: Boundary, drafts: Map<NativeWorkRef, NativeWorkState>) {
        val store = host.store
        check(open.stage == seen.stage && host.vault.stage() == seen.stage)
        val saved = checkNotNull(open.active.regular)
        val ref = checkNotNull(saved.savedRef)
        check(open.active == adopted.copy(regular = checkNotNull(adopted.regular).copy(savedRef = ref))) {
            "Save altered adopted work"
        }
        check(open.catalog.revision == prior.revision + 1L && open.catalog.drafts == prior.drafts)
        val savedRoot = checkNotNull(open.catalog.active).ref
        check(savedRoot.id == adopted.id && savedRoot.revision == open.catalog.revision)
        val after = store.recover().ok()
        check(after.revision == open.catalog.revision + 1L) { "Expected one named publication" }
        check(after.drafts == prior.drafts && after.drafts.size == 24)
        val active = checkNotNull(after.active).ref
        check(active.revision == after.revision && active.id != savedRoot.id)
        val current = store.load(active).ok().state
        val owner = checkNotNull(current.regular).ownerId
        check(owner != saved.ownerId && owner != active.id) { "Named owner failed to rotate independently" }
        check(current == open.active.copy(id = active.id, regular = saved.copy(ownerId = owner))) {
            "Named reopen changed source, history, edit or baseline"
        }
        for ((draft, state) in drafts) check(store.load(draft).ok().state == state)
        check(store.load(after.drafts.last().ref).ok().state == seen.active)
        val named = checkNotNull(ProjectStore.loadNamed(host.storage, ref))
        check(named.project == ref && named.content.linkedWork != null)
        check(named.content.image == saved.uri && named.content.document == saved.document)
        check(store.recover().ok() == after && store.outstandingStageLeasesForTest() == 0)
    }
}
