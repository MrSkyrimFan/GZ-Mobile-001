package com.greenezone.gzphotoeditor

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.util.Log
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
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
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProHistory
import com.greenezone.gzphotoeditor.editor.ProHistoryEntry
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerKind
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.ProLayerTree
import com.greenezone.gzphotoeditor.editor.ProMath
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ShapeOverlay
import com.greenezone.gzphotoeditor.ui.ProViewport
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import com.greenezone.gzphotoeditor.ui.isCheckpointReadyFor
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.semantics.Role

/** One rule owns the Android window. Each comparison uses its own document and composition. */
@RunWith(AndroidJUnit4::class)
class AndroidProLayerListTest {
    private val ui = createAndroidComposeRule<ComponentActivity>()
    private lateinit var driver: Thread
    private var end = 0L
    @Volatile private var fault: Throwable? = null
    @Volatile private var drainEnd = 0L
    @Volatile private var restore = false
    @Volatile private var stage = "rule entry"
    private var origin = "-"
    private var sequence = 0
    private var command = "-"
    // These are the two driver gate observations for one dispatch occurrence.
    // A missing sample says nothing about time spent in Compose or a callback.
    private class GateStamp {
        var checkedAt = -1L
        var passed = false
        override fun toString() = if (checkedAt < 0L) "unsampled" else "at=$checkedAt passed=$passed"
    }
    private class DispatchTimes(val id: String) {
        val admission = GateStamp()
        val afterReturn = GateStamp()
        override fun toString() = "$id admission=[$admission] afterReturn=[$afterReturn]"
    }
    private var lastDispatch: DispatchTimes? = null
    private var registration = "not entered"
    @Volatile private var windowIds = "not sampled"
    private var retirement = "not entered"
    private var complete = false
    private var window: Observation? = null
    private var event = "-"
    @Volatile private var evidence = "-"
    private var body = "not entered"
    private var handback = "not returned"
    private val tail = java.util.ArrayDeque<String>()

    private fun now() = SystemClock.elapsedRealtime()

    private fun keep(line: String) {
        if (tail.size == 24) tail.removeFirst()
        tail.addLast(line)
    }

    @Synchronized private fun rememberFailure(error: Throwable, where: String) {
        val prior = fault
        if (Thread.currentThread() === driver && (driver.isInterrupted ||
                prior !== error && (error is InterruptedException || error.cause is InterruptedException))) {
            restore = true
        }
        if (prior == null) {
            drainEnd = minOf(now() + 15_000, end + 15_000)
            origin = where
            fault = error
        } else if (prior !== error) {
            try {
                if (prior.suppressed.none { it === error }) prior.addSuppressed(error)
            } catch (_: Throwable) { /* Keep the primary even without suppression. */ }
        }
    }

    private fun fail(t: Throwable, where: String = stage): Nothing {
        rememberFailure(t, where)
        throw t
    }

    private fun attempt(where: String, block: () -> Unit) {
        try {
            block()
        } catch (t: ComposeTimeoutException) {
            rememberFailure(t, "$where ComposeTimeout")
        } catch (t: Throwable) {
            rememberFailure(t, where)
        }
    }

    // Time is real, including rule entry, disposal, activity exit and the final handback.
    // A refusal permits only mandatory drain, never another assertion, action or file removal.
    private fun gate(
        label: String, limit: Long = end, drain: Boolean = false, stamp: GateStamp? = null
    ): Long {
        stage = label
        val thread = Thread.currentThread()
        if (thread !== driver && driver.isInterrupted) {
            restore = true
            rememberFailure(InterruptedException("driver at $label"), "driver at $label")
        }
        if (thread.isInterrupted) {
            rememberFailure(InterruptedException(label), "$label interrupt")
            if (drain && thread === driver) {
                restore = true
                Thread.interrupted()
            }
        }
        val time = now()
        stamp?.checkedAt = time
        if (time >= limit && (!drain || fault == null)) {
            rememberFailure(TimeoutException("$label now=$time limit=$limit"), "$label now=$time limit=$limit")
        }
        if (!drain) fault?.let { throw it }
        val cap = if (drain && fault != null) drainEnd else limit
        if (time >= cap) throw TimeoutException("$label now=$time cap=$cap")
        return time
    }

    private fun <T> call(label: String, limit: Long = minOf(end, now() + 10_000L), action: () -> T): T {
        gate("$label before", limit)
        val value = try {
            action()
        } catch (t: ComposeTimeoutException) {
            fail(t, "$label ComposeTimeout")
        } catch (t: Throwable) {
            fail(t, "$label threw during $stage")
        }
        gate("$label returned", limit)
        return value
    }

    private class Sample {
        var reading = "entry"
        var mismatch: String? = null
        var detail = "-"
        var lastTerm = "-"
        private val terms = StringBuilder()

        fun <T> read(name: String, action: () -> T): T {
            reading = "$name pending"
            val value = action()
            reading = "$name returned"
            return value
        }

        fun eq(name: String, expected: Any, actual: Any): Boolean {
            val value = "$name wanted=$expected observed=$actual"
            reading = value
            lastTerm = value
            if (terms.length < 768) terms.append(' ').append(value)
            if (expected != actual && mismatch == null) mismatch = value
            return expected == actual
        }

        // The end of a long owner check must never hide the current mismatch or last term.
        fun summary() = "firstTerm=$mismatch last=$reading test=$lastTerm detail=$detail"
        fun values() = summary() + " operands=$terms"
    }

    private class Observation(val site: String, val deadline: Long) {
        var count = 0
        var state = "no sample"
        var initial = "-"
        var refused = "-"
        var done = "-"
        var current: Sample? = null
        var entered = -1L
        var returned = -1L
        override fun toString() = "$site cap=$deadline n=$count phase=$state start=$entered stop=$returned " +
            "current=" + (current?.summary() ?: "-") + " first=$initial latest=$refused complete=$done"
    }

    private fun settle(label: String, limit: Long = end, predicate: (Sample) -> Boolean) {
        val name = (++sequence).toString() + "/" + label
        val w = Observation(name, minOf(end, limit, now() + 10_000L))
        window = w
        while (true) {
            w.current = null
            w.entered = -1L
            w.returned = -1L
            w.state = if (w.count == 0) "no sample" else "before next sample"
            w.entered = gate("$name before", w.deadline)
            val p = Sample()
            w.current = p
            w.count++
            w.state = "incomplete"
            stage = "$name sample " + w.count
            val ok = try {
                predicate(p)
            } catch (t: ComposeTimeoutException) {
                fail(t, "$stage ComposeTimeout " + p.reading)
            } catch (t: Throwable) {
                fail(t, "$stage threw " + p.reading)
            }
            w.returned = now()
            w.state = (if (ok) "match" else "false") + when {
                w.returned == w.deadline -> " equal"
                w.returned > w.deadline -> " late"
                else -> " early"
            }
            w.done = "#" + w.count + " " + w.state + " at=" + w.returned + " " + p.summary()
            if (!ok) {
                if (w.initial == "-") w.initial = w.done
                w.refused = w.done
            }
            gate("$name after " + w.state, w.deadline)
            if (ok) return
            w.state = "retry sleep"
            val before = gate("$name before sleep", w.deadline)
            Thread.sleep(minOf(20L, w.deadline - before))
            gate("$name after sleep", w.deadline)
        }
    }

    private data class Frame(
        val node: SemanticsNode, val deck: SemanticsNode?, val rail: SemanticsNode?,
        val screen: Offset, val visible: Rect, val field: Rect, val raw: Rect, val hit: Rect,
        val minimum: Float, val windowId: Int, val pending: Boolean,
        val scene: SemanticsNode, val child: android.view.View
    )

    private class Withdrawal(val cap: Long) {
        val admission = GateStamp()
        val request = GateStamp()
        val afterReturn = GateStamp()
        @Volatile var root = "not sampled"
        @Volatile var identity = "not sampled"
        var input = "not entered"
        var cancellation = "not requested"
        var outstanding = true
        override fun toString() = "cap=$cap admission=[$admission] root=$root identity=$identity " +
            "request=[$request] cancel=$cancellation input=$input afterReturn=[$afterReturn] " +
            "outstanding=$outstanding pointer=unknown"
    }
    private var withdrawal: Withdrawal? = null

    @Volatile private var reveal = "none"

    private val scenes = ArrayList<Scene>()
    private val outer = TestRule { base, _ ->
        object : Statement() {
            override fun evaluate() {
                driver = Thread.currentThread()
                end = now() + 90_000L
                try {
                    attempt("rule") {
                        gate("rule entry")
                        base.evaluate()
                        handback = "inner returned"
                        gate("rule return")
                    }
                    if (!complete) rememberFailure(AssertionError("Incomplete body or owners"), "exit")
                    for (instance in scenes) attempt("scratch release") { instance.release() }
                    handback += " / scratch returned"
                    gate("final handback")
                } catch (t: Throwable) {
                    rememberFailure(t, stage)
                    val cause = fault ?: t
                    try {
                        val report = "primary=$origin stage=$stage end=$end body=$body " +
                            "input=$command lastDispatch=$lastDispatch event=$event close=$retirement scenes="+scenes.size+" " +
                            "automation=[$registration] lastWindowCheck=[$windowIds] " +
                            "withdrawal=$withdrawal handback=$handback wait=$window current=$evidence recent=" + tail.joinToString(" | ") +
                            " completeOperands=" + (window?.current?.values() ?: "-") + " rail=$reveal"
                        // One frozen cause report, numbered parts. Never infer successful log delivery.
                        val parts = report.chunked(900)
                        for ((index, part) in parts.withIndex()) {
                            try {
                                Log.e("LayerList", "first " + (index + 1) + "/" + parts.size + " " + part)
                            } catch (_: Throwable) { /* The remaining parts can still be emitted. */ }
                        }
                        cause.addSuppressed(AssertionError(report))
                    } catch (_: Throwable) { /* Never replace the first fault. */ }
                    throw cause
                } finally {
                    if (restore) Thread.currentThread().interrupt()
                }
            }
        }
    }

    @get:Rule val rules: TestRule = RuleChain.outerRule(outer).around(ui)

    private inner class Scene(private val scenario: String) {
        private var contact: Frame? = null
        private var joined = false
        private var serial = 0
        private val parent = SupervisorJob()
        private val stopped = CountDownLatch(1)
        private var engine: Recomposer? = null
        private var runner: Job? = null
        private lateinit var activity: ComponentActivity
        private lateinit var view: ComposeView
        private lateinit var host: ViewGroup
        private var token: android.os.IBinder? = null
        private val attached = AtomicBoolean()
        private val disposed = AtomicBoolean()
        private val rootTag = UUID.randomUUID().toString()
        private val scratch = Scratch()

        init {
            parent.invokeOnCompletion { stopped.countDown() }
        }


        // No image URI, media store or external grant. Only a private, empty, generated root is eligible.
        private inner class Scratch {
            private lateinit var folder: File
            private lateinit var original: android.system.StructStat
            private var pin: java.io.FileDescriptor? = null

            fun create(): Context {
                val directory = activity.noBackupFilesDir
                gate("create private scratch")
                folder = Files.createTempDirectory(directory.toPath(), "layer-").toFile()
                gate("created private scratch")
                check(folder.canonicalFile.parentFile == directory.canonicalFile)
                original = Os.lstat(folder.path)
                gate("acquire directory pin")
                pin = Os.open(folder.path, OsConstants.O_NOFOLLOW or
                    OsConstants.O_RDONLY or OsConstants.O_CLOEXEC, 0)
                verify()
                return object : ContextWrapper(activity) {
                    override fun getFilesDir() = folder
                    override fun getCacheDir() = folder
                    override fun getNoBackupFilesDir() = folder
                    override fun getApplicationContext(): Context = this
                }
            }

            private fun verify() {
                for (actual in listOf(Os.lstat(folder.path), Os.fstat(checkNotNull(pin)))) {
                    check(OsConstants.S_ISDIR(actual.st_mode))
                    check(original.st_dev == actual.st_dev && original.st_ino == actual.st_ino)
                }
                check(checkNotNull(folder.list()).isEmpty()) { "Unexpected scratch inventory" }
            }

            fun release() {
                try {
                    if (fault != null) return
                    check(complete && joined && disposed.get() && !attached.get() && contact == null)
                    gate("retirement custody")
                    verify()
                    gate("empty directory removal")
                    retirement = "unlink admitted"
                    Files.delete(folder.toPath())
                    retirement = "unlink returned"
                    gate("after unlink")
                    check(Files.notExists(folder.toPath(), NOFOLLOW_LINKS))
                    retirement = "absence observed"
                } catch (t: Throwable) {
                    rememberFailure(t, "scratch $retirement")
                } finally {
                    attempt("close directory pin") {
                        pin?.let { Os.close(it) }
                        pin = null
                    }
                }
            }
        }

        private val aid = "00000000-0000-4000-8000-000000000001"
        private val baseId = "00000000-0000-4000-8000-000000000002"
        private val bid = "00000000-0000-4000-8000-000000000003"
        private val gid = "00000000-0000-4000-8000-000000000004"
        private fun shape(id: String, name: String, color: Int, size: Float) = ProLayer(
            "", name = name, layerId = id, kind = ProLayerKind.SHAPE,
            edits = EditDocument(creative = CreativeDocument(shapes = listOf(
                ShapeOverlay(color = color, filled = true, width = size, height = size))))
        )


        private val flat = scenario == "F"
        private val locked = scenario == "L"
        private val a = shape(aid, "A", Color.rgb(32, 128, 224), .18f).copy(opacity = .5f)
        private val b = shape(bid, "B", Color.rgb(204, 80, 144), .22f).copy(opacity = .625f)
        private val c = shape(baseId, "C", Color.rgb(96, 160, 64), .42f).copy(opacity = .75f)
        private fun layout(moved: Boolean): ProLayerTree? {
            if (flat) return null
            val second = ProLayerNode.Layer(bid)
            val third = ProLayerNode.Layer(baseId, locked = locked)
            return ProLayerTree(listOf(ProLayerNode.Layer(aid), ProLayerNode.Group(gid, "G",
                if (moved) listOf(third, second) else listOf(second, third))))
        }

        @Volatile private var permitted = 0
        private lateinit var initial: ProDocument
        private lateinit var seed: ProWorkspaceSession
        private lateinit var expected: ProDocument
        private val documents = ArrayList<ProDocument>()
        private var history = ProHistory()
        private var target = 0
        private var open = false
        private val document = mutableStateOf(ProDocument(), referentialEqualityPolicy())
        private val session = mutableStateOf(ProWorkspaceSession())
        private var mountCount = 0
        private var disposeCount = 0

        private fun entry(d: ProDocument) = ProHistoryEntry(d, initial, target, seed.saveTarget)

        private fun callback(site: String, block: () -> Unit) {
            try {
                check(Looper.myLooper() === Looper.getMainLooper())
                block()
            } catch (t: Throwable) {
                rememberFailure(t, "$site during $stage")
                throw t
            }
        }

        private fun mount() {
            activity = ui.activity
            val privateContext = scratch.create()
            call("mount") {
                ui.runOnUiThread {
                    callback("install") {
                        gate("mount on Main")
                        host = checkNotNull(activity.findViewById<ViewGroup>(android.R.id.content))
                        check(host.childCount == 0)
                        val context = AndroidUiDispatcher.Main + parent + CoroutineExceptionHandler { _, t ->
                            rememberFailure(t, "composition during $stage")
                        }
                        val composition = Recomposer(context)
                        engine = composition
                        runner = CoroutineScope(context).launch { composition.runRecomposeAndApplyChanges() }
                        view = ComposeView(activity)
                        view.setParentCompositionContext(composition)
                        view.setContent {
                            CompositionLocalProvider(LocalContext provides privateContext) {
                                MaterialTheme(colorScheme = darkColorScheme()) {
                                    DisposableEffect(Unit) {
                                        callback("mounted") {
                                            mountCount++
                                            check(mountCount == 1 && !disposed.get() && attached.compareAndSet(false, true))
                                        }
                                        onDispose {
                                            callback("disposed") {
                                                disposeCount++
                                                check(disposeCount == 1 && attached.compareAndSet(true, false))
                                                disposed.set(true)
                                            }
                                        }
                                    }
                                    Box(Modifier.fillMaxSize().testTag(rootTag), propagateMinConstraints = true) {
                                        ProWorkspaceScreenContent(
                                            document = document.value,
                                            session = session.value,
                                            onDocument = { next ->
                                                callback("publish") {
                                                    check(attached.get() && !disposed.get())
                                                    check(documents.size < permitted) {
                                                        "$event publications allowed=$permitted actual=" + (documents.size + 1)
                                                    }
                                                    documents.add(next)
                                                    document.value = next
                                                }
                                            },
                                            onSession = { next ->
                                                callback("session") {
                                                    check(next.ownerId == seed.ownerId && next.saveTarget == seed.saveTarget)
                                                    session.value = next
                                                }
                                            },
                                            onBack = { rememberFailure(AssertionError("Back"), "unexpected navigation") },
                                            onSwitch = { rememberFailure(AssertionError("Switch"), "unexpected navigation") }
                                        )
                                    }
                                }
                            }
                        }
                        gate("attach content")
                        activity.setContentView(view)
                        token = checkNotNull(view.windowToken)
                    }
                }
            }
        }

        private fun owner(p: Sample, focus: Boolean = true): Boolean =
            p.eq("mounts", 1, mountCount) && p.eq("disposals", 0, disposeCount) &&
                p.eq("attached", true, attached.get()) && p.eq("parent", true, parent.isActive) &&
                p.eq("runner", true, runner?.isActive == true) &&
                p.eq("current host", true, activity.findViewById<ViewGroup>(android.R.id.content) === host) &&
                p.eq("child count", 1, host.childCount) && p.eq("child", true, host.getChildAt(0) === view) &&
                p.eq("view parent", true, view.parent === host) && p.eq("window", true, view.isAttachedToWindow) &&
                p.eq("token", true, token != null && token === view.windowToken && token === host.windowToken) &&
                p.eq("shown", true, view.isShown) && p.eq("finishing", false, activity.isFinishing) &&
                p.eq("destroyed", false, activity.isDestroyed) &&
                p.eq("activity", Lifecycle.State.RESUMED, activity.lifecycle.currentState) &&
                (!focus || p.eq("focus", true, view.hasWindowFocus()))

        // Never use the retained view context as evidence of the active selection.
        private fun matches(p: Sample, d: ProDocument, s: ProWorkspaceSession, count: Int): Boolean {
            val liveLayer = d.layers.getOrNull(s.selectedLayer)
            val want = expected.layers[target]
            return p.eq("writes", serial, count) && p.eq("owner", true, s.ownerId == seed.ownerId) &&
                p.eq("work", true, s.saveTarget == seed.saveTarget) &&
                p.eq("revision", seed.contentRevision + serial, s.contentRevision) &&
                p.eq("source", seed.sourceRevision, s.sourceRevision) &&
                p.eq("established", true, s.documentEstablished) && p.eq("section", true, s.section == seed.section) &&
                p.eq("panel", open, s.layerPropertiesOpen) && p.eq("chrome", true, s.chromeVisible) &&
                p.eq("expanded", true, s.panelExpanded) && p.eq("viewport", true, s.viewport == ProViewport()) &&
                p.eq("selection", target, s.selectedLayer) &&
                p.eq("layer present", true, liveLayer != null) &&
                p.eq("layer ID", true, liveLayer?.layerId == want.layerId) &&
                p.eq("layer reference", true, liveLayer === want) &&
                p.eq("document reference", true, d === expected) && p.eq("reset", true, s.resetDocument === initial) &&
                p.eq("undo", history.undo.size, s.history.undo.size) && p.eq("redo", history.redo.size, s.history.redo.size) &&
                p.eq("stack values", true, s.history == history) &&
                p.eq("stack objects", true, (s.history.undo + s.history.redo).zip(history.undo + history.redo)
                    .all { (observed, saved) -> observed.document === saved.document && observed.resetDocument === initial }) &&
                p.eq("tree", true, d.layerTree == expected.layerTree) &&
                p.eq("composed", true, s.isCheckpointReadyFor(d))
        }

        private fun settled(label: String) {
            settle(label) { p ->
                p.read("Main/$label") {
                    ui.runOnUiThread {
                        check(documents.size <= serial) { "publication count wanted=$serial actual=" + documents.size }
                        owner(p) && matches(p, document.value, session.value, documents.size) &&
                            p.eq("pending", false, checkNotNull(engine).hasPendingWork)
                    }
                }
            }
        }

        private fun published(label: String): ProDocument {
            settle(label) { p ->
                p.read("Main/$label") {
                    ui.runOnUiThread {
                        val count = documents.size
                        check(count <= serial + 1) { "extra writes expected=" + (serial + 1) + " actual=$count" }
                        owner(p) && p.eq("writes", serial + 1, count)
                    }
                }
            }
            return call("read $label") { ui.runOnUiThread { documents[serial] } }
        }

        private val owned get() = hasAnyAncestor(hasTestTag(rootTag))
        private val deck get() = owned and hasAnyAncestor(hasTestTag("pro-active-deck"))
        private val list get() = deck and hasAnyAncestor(hasTestTag("pro-layer-list"))
        private val behind = "↓ Behind"
        private val above = "↑ Above"
        private val props = "Layer properties"
        private val back = "Layer list"
        private var activeWindow = -1
        private var activeChild: android.view.View? = null
        private lateinit var sceneAutomation: android.app.UiAutomation

        // Establish accessibility before this scene's first census, on its original landing clock.
        private fun prepareWindow(cap: Long) {
            if (::sceneAutomation.isInitialized) return
            registration = "$event before cap=$cap"
            check(Thread.currentThread() === driver && Looper.myLooper() !== Looper.getMainLooper())
            val start = gate("window automation before", cap)
            registration = "$event admitted=$start cap=$cap no return"
            val service: android.app.UiAutomation? = try {
                InstrumentationRegistry.getInstrumentation().uiAutomation
            } catch (t: Throwable) {
                registration = "$event threw admitted=$start cap=$cap"
                fail(t, "window automation")
            }
            registration = "$event returned admitted=$start cap=$cap present=${service != null}"
            val time = gate("window automation returned", cap)
            sceneAutomation = checkNotNull(service) { "Missing window automation" }
            registration += " checked=$time"
        }

        private fun readWindow(p: Sample, role: String, source: android.view.View): Int {
            windowIds += " $role=reading"
            val info = checkNotNull(p.read("$role info") { source.createAccessibilityNodeInfo() }) {
                windowIds += " absent"
                "Missing $role window info"
            }
            return try {
                val value = p.read("$role window ID") { info.windowId }
                windowIds += " returned=$value"
                value
            } catch (t: Throwable) {
                fail(t, "read $role window ID")
            } finally {
                attempt("release $role window") { info.recycle() }
            }
        }

        private fun raw(n: SemanticsNode): Rect {
            val pt = n.positionInRoot
            return Rect(pt.x, pt.y, pt.x + n.size.width, pt.y + n.size.height)
        }
        private fun placed(n: SemanticsNode) = n.layoutInfo.coordinates.isAttached && n.layoutInfo.isPlaced
        private fun same(a: SemanticsNode?, b: SemanticsNode?) =
            if (a == null || b == null) a == null && b == null
            else a.id == b.id && a.layoutInfo === b.layoutInfo && placed(b)

        private fun all(root: SemanticsNode): List<SemanticsNode> {
            val result = arrayListOf(root)
            var i = 0
            while (i < result.size) {
                check(result.size <= 1024) { "Excessive inventory" }
                result.addAll(result[i++].children)
            }
            return result
        }

        private fun need(p: Sample, term: String, wanted: Any, seen: Any) {
            if (!p.eq(term, wanted, seen)) {
                evidence = "$event " + p.values()
                error(evidence)
            }
        }

        private fun one(p: Sample, name: String, nodes: List<SemanticsNode>,
                        matcher: SemanticsMatcher): SemanticsNode {
            val found = nodes.filter { matcher.matches(it) }
            need(p, name, 1, found.size)
            return found.single()
        }

        private fun guard(p: Sample): Boolean {
            need(p, "Main", true, Looper.myLooper() === Looper.getMainLooper())
            check(owner(p) && matches(p, document.value, session.value, documents.size)) { p.values() }
            return checkNotNull(engine).hasPendingWork
        }

        private fun inspect(p: Sample, node: SemanticsNode, label: String, enabled: Boolean?,
                            prior: Frame? = null, strict: Boolean = false): Frame {
            windowIds = "$event $label not sampled"
            val pending = guard(p)
            val parents = generateSequence(node.parent) { it.parent }.toList()
            val scene = one(p, "root", parents, hasTestTag(rootTag))
            val vertical = parents.filter { SemanticsProperties.VerticalScrollAxisRange in it.config }
            val horizontal = parents.filter { SemanticsProperties.HorizontalScrollAxisRange in it.config }
            val header = label == "Undo" || label == "Redo"
            need(p, "vertical", if (header) 0 else 1, vertical.size)
            need(p, "rail", if (label == props) 1 else 0, horizontal.size)
            val v = vertical.singleOrNull()
            val h = horizontal.singleOrNull()
            if (v != null) need(p, "deck", true, hasTestTag("pro-active-deck").matches(v))
            if (h != null) {
                need(p, "nested", true, parents.indexOf(h) < parents.indexOf(checkNotNull(v)))
                val children = all(h).filter { SemanticsActions.OnClick in it.config }
                need(p, "rail size", 3, children.size)
                for (name in listOf("+ Add layer", props, "Fit canvas")) one(p, name, children, hasText(name))
            }
            if (prior != null) {
                need(p, "receiver", true, same(node, prior.node))
                need(p, "same scroll owners", true, same(v, prior.deck) && same(h, prior.rail))
            }
            if (enabled != null) {
                need(p, "$label enabled", enabled, SemanticsProperties.Disabled !in node.config)
                need(p, "click", true, node.config.getOrNull(SemanticsActions.OnClick)?.action != null)
            }
            val child = scene.root as? android.view.View ?: error("No Android owner")
            need(p, "owner", true, child.parent === view && view.childCount == 1 &&
                view.getChildAt(0) === child && child.isAttachedToWindow && child.isShown &&
                child.windowToken === token && child.hasWindowFocus() && node.root === scene.root)
            need(p, "same child", true, activeChild == null || activeChild === child)
            windowIds = "$event $label pinned=${if (activeWindow < 0) "none" else activeWindow.toString()}"
            val id = readWindow(p, "child", child)
            fault?.let { throw it }
            need(p, "registered window", true, id >= 0)
            if (activeWindow == -1) activeWindow = id
            need(p, "window", activeWindow, id)
            val hostId = readWindow(p, "ComposeView", view)
            fault?.let { throw it }
            need(p, "registered ComposeView", true, hostId >= 0)
            need(p, "same ComposeView window", id, hostId)
            if (activeChild == null) activeChild = child
            val pos = IntArray(2)
            child.getLocationInWindow(pos)
            val offset = Offset(pos[0].toFloat(), pos[1].toFloat())
            child.getLocationOnScreen(pos)
            val screen = Offset(pos[0].toFloat(), pos[1].toFloat())
            val local = android.graphics.Rect()
            val display = android.graphics.Rect()
            need(p, "host visible", true, child.getLocalVisibleRect(local))
            child.getWindowVisibleDisplayFrame(display)
            fun box(r: android.graphics.Rect) =
                Rect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat())
            val visible = box(local).intersect(box(display).translate(Offset.Zero - screen))
            val scale = child.resources.displayMetrics.density
            for (item in listOfNotNull(scene, v, h, node)) {
                need(p, "placed", true, placed(item))
                need(p, "density", scale, item.layoutInfo.density.density)
                need(p, "window point", item.positionInRoot + offset, item.positionInWindow)
                need(p, "screen point", item.positionInRoot + screen, item.positionOnScreen)
            }
            val viewport = (v?.boundsInRoot ?: scene.boundsInRoot).intersect(visible)
            val field = if (h == null) viewport else {
                val row = raw(h)
                Rect(maxOf(viewport.left, row.left), viewport.top, minOf(viewport.right, row.right), viewport.bottom)
            }
            val area = raw(node)
            val hit = node.touchBoundsInRoot.intersect(field)
            val min = if (enabled == null) 0f else (48f * scale).roundToInt().toFloat()
            p.detail = "$event $label paint=$area field=$field hit=$hit expectedMinimum=$min"
            need(p, "positive", true, !area.isEmpty && !field.isEmpty)
            if (prior != null) {
                need(p, "stable frame", prior.field, field)
                need(p, "display", prior.visible, visible)
                need(p, "origin", prior.screen, screen)
                need(p, "dimensions", prior.raw.size, area.size)
                need(p, "minimum", prior.minimum, min)
            }
            if (strict) {
                need(p, "stable paint", checkNotNull(prior).raw, area)
                need(p, "stable touch", prior.hit, hit)
                need(p, "full viewport", area, area.intersect(field))
                need(p, "full root", area, node.boundsInRoot)
                need(p, "full window", area.translate(offset), node.boundsInWindow)
                if (h != null) need(p, "full rail", area, area.intersect(h.boundsInRoot))
                if (enabled != null) {
                    need(p, "full contact", true, hit.contains(area.center) && hit.width >= min && hit.height >= min)
                    for (peer in all(scene)) {
                        if (same(node, peer) || SemanticsActions.OnClick !in peer.config &&
                            SemanticsActions.SetProgress !in peer.config) continue
                        val other = peer.touchBoundsInRoot.intersect(visible)
                        need(p, "peer=${peer.id} area=$other", false, !other.isEmpty && hit.overlaps(other))
                    }
                }
            }
            val busy = guard(p) || pending
            if (strict) need(p, "pending", false, busy)
            return Frame(node, v, h, screen, visible, field, area, hit, min, id, busy, scene, child)
        }

        private fun issue(label: String, cap: Long, block: () -> Unit) {
            val id = (++sequence).toString() + "/" + event + "/" + label
            val times = DispatchTimes(id)
            lastDispatch = times
            command = "$id before"
            gate(command, cap, stamp = times.admission)
            times.admission.passed = true
            command = "$id admitted, no return"
            try { block() }
            catch (t: ComposeTimeoutException) { fail(t, "$id ComposeTimeout") }
            catch (t: Throwable) { fail(t, "$id threw at $stage") }
            command = "$id returned"
            gate(command, cap, stamp = times.afterReturn)
            times.afterReturn.passed = true
            keep(command)
        }

        private fun census(p: Sample, matcher: SemanticsMatcher, label: String, enabled: Boolean?,
                           cap: Long, prior: Frame? = null, strict: Boolean = false): Frame {
            gate("census $label", cap)
            val nodes = p.read("all roots") {
                ui.onAllNodes(SemanticsMatcher("all mounted nodes") { true }).fetchSemanticsNodes()
            }
            gate("census returned $label", cap)
            return p.read("sample $label") {
                ui.runOnUiThread {
                    gate("sample Main $label", cap)
                    val root = one(p, "owner count", nodes, hasTestTag(rootTag))
                    need(p, "foreign root", false, nodes.any { it.root !== root.root })
                    need(p, "overlays", 0, nodes.count { (isPopup() or isDialog()).matches(it) })
                    val node = one(p, label, nodes, matcher)
                    inspect(p, node, label, enabled, prior, strict)
                }
            }
        }

        // One signed motion per clipped axis. Acceptance means queued, never landed.
        private fun land(label: String, matcher: SemanticsMatcher, enabled: Boolean?, cap: Long): Frame {
            prepareWindow(cap)
            var current: Frame? = null
            fun settlePosition(start: Frame?, dx: Float = 0f, dy: Float = 0f) {
                var prior: Frame? = null
                settle("$event $label dx=$dx dy=$dy", cap) { p ->
                    val earlier = prior
                    val frame = census(p, matcher, label, enabled, cap, earlier ?: start)
                    val r = frame.raw
                    val old = earlier ?: start
                    val x = if (old == null) 0f else old.raw.left - r.left
                    val y = if (old == null) 0f else old.raw.top - r.top
                    val rx = if (start == null) 0f else start.raw.left - r.left
                    val ry = if (start == null) 0f else start.raw.top - r.top
                    val aligned = (dx == 0f || rx != 0f && r.left >= frame.field.left && r.right <= frame.field.right) &&
                        (dy == 0f || ry != 0f && r.top >= frame.field.top && r.bottom <= frame.field.bottom)
                    p.detail += " step=$x,$y moved=$rx,$ry pending=${frame.pending} aligned=$aligned"
                    reveal = p.detail
                    need(p, "signed movement", true,
                        (x == 0f || x * dx > 0f) && (y == 0f || y * dy > 0f))
                    prior = frame
                    current = frame
                    p.eq("pending", false, frame.pending) && p.eq("landed", true, aligned) &&
                        p.eq("stable", true, earlier != null && !earlier.pending && x == 0f && y == 0f &&
                            frame.hit == earlier.hit)
                }
            }
            settlePosition(null)
            for (horizontal in listOf(false, true)) {
                val before = checkNotNull(current)
                val r = before.raw
                val v = before.field
                val padding = maxOf(0f, (before.minimum - (if (horizontal) r.width else r.height)) / 2f)
                val lo = if (horizontal) r.left - v.left else r.top - v.top
                val hi = if (horizontal) r.right - v.right else r.bottom - v.bottom
                val contact = if (horizontal) before.hit.width else before.hit.height
                val delta = when {
                    lo >= 0f && hi <= 0f && contact >= before.minimum -> continue
                    lo < padding -> kotlin.math.floor(lo - padding)
                    hi > -padding -> kotlin.math.ceil(hi + padding)
                    else -> continue
                }
                val receiver = checkNotNull(if (horizontal) before.rail else before.deck) { "No axis for $reveal" }
                val p = Sample()
                val axis = owned and SemanticsMatcher("same axis") { node ->
                    if (node.id != receiver.id) false else {
                        gate("scroll recipient", cap)
                        need(p, "scroll identity", true, same(receiver, node))
                        val button = one(p, label, all(node), matcher)
                        val prior = inspect(p, button, label, enabled, before)
                        need(p, "before motion", before.raw, prior.raw)
                        need(p, "queued", false, prior.pending)
                        true
                    }
                }
                issue("scroll $label horizontal=$horizontal by=$delta", cap) {
                    ui.onNode(axis).performSemanticsAction(SemanticsActions.ScrollBy) { scroll ->
                        need(p, "pending", false, guard(p))
                        val reverse = if (horizontal)
                            receiver.config[SemanticsProperties.HorizontalScrollAxisRange].reverseScrolling !=
                                (receiver.layoutInfo.layoutDirection == LayoutDirection.Rtl)
                        else receiver.config[SemanticsProperties.VerticalScrollAxisRange].reverseScrolling
                        val signed = if (reverse) -delta else delta
                        gate("ScrollBy $label", cap)
                        val accepted = if (horizontal) scroll(signed, 0f) else scroll(0f, signed)
                        reveal += " ScrollBy returned=$accepted"
                        need(p, "accepted", true, accepted)
                    }
                }
                if (horizontal) settlePosition(before, dx = delta) else settlePosition(before, dy = delta)
            }
            return call("full $label", cap) {
                census(Sample(), matcher, label, enabled, cap, checkNotNull(current), true)
            }
        }

        private fun touch(label: String, matcher: SemanticsMatcher, enabled: Boolean, publish: Boolean = false) {
            val cap = minOf(end, now() + 10_000L)
            val frame = land(label, matcher, enabled, cap)
            var resolved = frame
            val node = ui.onNode(matcher and SemanticsMatcher("same current recipient") {
                gate("receiver $label", cap)
                resolved = inspect(Sample(), it, label, enabled, frame, true)
                true
            })
            call("$label current", cap) {
                node.assertIsDisplayed()
                if (enabled) node.assertIsEnabled() else node.assertIsNotEnabled()
            }
            issue("touch $label", cap) {
                node.performTouchInput {
                    try {
                        gate("$label touch entry", cap)
                        if (publish) permitted = serial + 1
                        contact = resolved
                        click(center)
                    } catch (t: ComposeTimeoutException) {
                        fail(t, "$event $label touch body ComposeTimeout")
                    } catch (t: Throwable) {
                        // Framework disposal can throw again while flushing this input.
                        rememberFailure(t, "$event $label touch body")
                        throw t
                    }
                }
                contact = null
            }
        }

        private fun anchor(frame: Frame): android.graphics.Rect {
            val box = frame.hit.translate(frame.screen)
            return android.graphics.Rect(box.left.roundToInt(), box.top.roundToInt(),
                box.right.roundToInt(), box.bottom.roundToInt())
        }

        // The disabled center attempt and returned native refusal are distinct observations.
        // On an enabled move dispatch just once, by the native owner.
        private fun native(label: String, enable: Boolean) {
            val cap = minOf(end, now() + 10_000L)
            val matcher = deck and hasText(label)
            val frame = land(label, matcher, enable, cap)
            val automation = call("automation", cap) { InstrumentationRegistry.getInstrumentation().uiAutomation }
            check(automation === sceneAutomation) { "Changed window automation" }
            val action = AccessibilityNodeInfo.ACTION_CLICK
            settle("$event native $label enabled=$enable", cap) { p ->
                val currentFrame = census(p, matcher, label, enable, cap, frame, true)
                val before = currentFrame.windowId to anchor(currentFrame)
                val handles = ArrayList<AccessibilityNodeInfo>()
                try {
                    gate("native root admission", cap)
                    val root = p.read("native root") { automation.rootInActiveWindow }
                    if (!p.eq("root", true, root != null)) return@settle false
                    handles.add(checkNotNull(root))
                    if (!p.eq("window", before.first, root.windowId)) return@settle false
                    var i = 0
                    val candidates = ArrayList<Int>()
                    val parents = arrayListOf(-1)
                    fun named(h: AccessibilityNodeInfo) = h.text?.toString() == label
                    while (i < handles.size) {
                        check(handles.size <= 1024) { "Native inventory too large" }
                        val h = handles[i++]
                        gate("native traversal", checkNotNull(window).deadline)
                        if (!p.eq("tree window", before.first, h.windowId) ||
                            !p.eq("app", true, h.packageName?.toString() == activity.packageName)) return@settle false
                        if (h.isVisibleToUser && named(h)) candidates.add(i - 1)
                        val size = p.read("children $i") { h.childCount }
                        check(size in 0..(1024 - handles.size))
                        for (j in 0 until size) {
                            val child = p.read("child $i/$j") { h.getChild(j) }
                            if (!p.eq("child present", true, child != null)) return@settle false
                            handles.add(checkNotNull(child))
                            parents.add(i - 1)
                        }
                    }
                    if (!p.eq("native matches", 1, candidates.size)) return@settle false
                    val captionIndex = candidates.single()
                    val caption = handles[captionIndex]
                    fun bounds(peer: AccessibilityNodeInfo) = android.graphics.Rect().also {
                        peer.getBoundsInScreen(it)
                    }
                    val path = generateSequence(captionIndex) { parents[it].takeIf { index -> index >= 0 } }
                    val owners = path.filter { k ->
                        val peer = handles[k]
                        peer.isClickable || peer.actionList.any { it.id == action } ||
                            (!peer.isEnabled && bounds(peer) == before.second)
                    }.toList()
                    if (!p.eq("owners", 1, owners.size)) return@settle false
                    val ownerIndex = owners.single()
                    val h = handles[ownerIndex]
                    val oldBox = bounds(h)
                    val oldLabel = bounds(caption)
                    if (!p.eq("refresh", true, p.read("action refresh") { h.refresh() }) ||
                        (caption !== h && !p.eq("caption refresh", true,
                            p.read("label refresh") { caption.refresh() }))) return@settle false
                    val current = p.read("current active root") { automation.rootInActiveWindow }
                    if (current != null) handles.add(current)
                    if (!p.eq("same root", true, current == root)) return@settle false
                    val ink = bounds(caption)
                    if (!p.eq("caption ID", before.first, caption.windowId) ||
                        !p.eq("caption visible", true, caption.isVisibleToUser) ||
                        !p.eq("stable caption", true, oldLabel == ink && !ink.isEmpty) ||
                        !p.eq("stable action", true, oldBox == bounds(h) && oldBox.contains(ink)) ||
                        !p.eq("same app", true, listOf(caption, h).all {
                            it.packageName?.toString() == activity.packageName
                        })) return@settle false
                    var k = captionIndex
                    while (k != ownerIndex) {
                        val actualParent = p.read("action ancestry $k") { handles[k].parent }
                        if (actualParent != null) handles.add(actualParent)
                        k = parents[k]
                        if (!p.eq("ancestor", true, actualParent == handles[k])) return@settle false
                    }
                    val actual = android.graphics.Rect()
                    h.getBoundsInScreen(actual)
                    p.detail = "wanted=${before.second} actual=$actual"
                    if (!p.eq("refreshed role", true, named(caption) && (h === caption || !named(h))) || !p.eq("visible", true, h.isVisibleToUser) ||
                        !p.eq("id", before.first, h.windowId) || !p.eq("bounds", true, before.second == actual) ||
                        !p.eq("native enabled", enable, h.isEnabled) ||
                        !p.eq("advertised", enable, h.actionList.any { it.id == action })) return@settle false
                    for (index in parents.indices) {
                        if (index == ownerIndex) continue
                        val peer = handles[index]
                        if (!peer.isVisibleToUser || (!peer.isClickable && peer.actionList.none { it.id == action })) continue
                        need(p, "competing native $index", false,
                            android.graphics.Rect.intersects(actual, bounds(peer)))
                    }
                    val after = census(p, matcher, label, enable, cap, frame, true)
                    need(p, "native anchor", actual, anchor(after))
                    gate("native action $label", cap)
                    command = "$event native $label admitted, no return"
                    if (enable) permitted = serial + 1
                    val result = p.read("invoke $label") { h.performAction(action) }
                    command = "$event native $label returned=$result"
                    keep(command)
                    need(p, "native handled", enable, result)
                    true
                } catch (t: ComposeTimeoutException) {
                    fail(t, "native ComposeTimeout " + p.reading)
                } catch (t: Throwable) {
                    fail(t, "native " + p.reading)
                } finally {
                    for (h in handles.asReversed()) attempt("native recycle") { h.recycle() }
                }
            }
        }

        private fun percentToken(actual: String?): String {
            if (actual == null) return "missing"
            if (actual.length !in 2..4 || actual.last() != '%') return "invalid"
            val digits = actual.dropLast(1)
            if (!digits.all { it in '0'..'9' }) return "invalid"
            val number = digits.toInt()
            return if (number in 0..100 && number.toString() == digits) "$number%" else "invalid"
        }

        private fun rowMatcher(index: Int) = list and hasTestTag("pro-layer-$index")

        private fun checkList(p: Sample, node: SemanticsNode, moved: Boolean) {
            val scene = one(p, "scope", generateSequence(node.parent) { it.parent }.toList(), hasTestTag(rootTag))
            val nodes = all(scene)
            val rows = nodes.filter { list.matches(it) && it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton }
            need(p, "selectable count", if (flat) 3 else 4, rows.size)
            val groups = rows.filter { hasTestTag("pro-group-$gid").matches(it) }
            need(p, "group headers", if (flat) 0 else 1, groups.size)
            if (!flat) {
                val group = groups.single()
                need(p, "unselected G", false, group.config[SemanticsProperties.Selected])
                need(p, "group name", true, hasText("G").matches(group))
                val tree = checkNotNull(expected.layerTree)
                val g = tree.node(gid) as ProLayerNode.Group
                need(p, "unlocked G", false, g.locked)
                need(p, "siblings", true, g.children.map { it.id } ==
                    if (moved) listOf(baseId, bid) else listOf(bid, baseId))
                need(p, "editable B", true, tree.canEdit(bid))
                need(p, "C lock", locked, (tree.node(baseId) as ProLayerNode.Layer).locked)
            }
            val visibleOrder = when {
                !moved -> "CBA"
                flat -> "CAB"
                else -> "BCA"
            }
            val order = expected.layers.mapIndexed { index, layer ->
                val row = one(p, "row $index", rows, rowMatcher(index))
                need(p, "selectable $index", false, SemanticsProperties.Disabled in row.config)
                need(p, "row $index placed", true, placed(row))
                val name = layer.name
                val visible = one(p, "$name visibility", nodes, list and hasTestTag("pro-layer-visibility-$index"))
                need(p, "lock $name", locked && layer === c, SemanticsProperties.Disabled in visible.config)
                need(p, "visible $name", true, hasContentDescription("Hide $name").matches(visible))
                need(p, "selected $name", layer === b, row.config[SemanticsProperties.Selected])
                val terms = row.config[SemanticsProperties.Text].map { it.text }
                need(p, "row fields", 2, terms.size)
                need(p, "row $index identity", true, terms[0] == name)
                val pct = if (layer === b) "63%" else if (layer === a) "50%" else "75%"
                val suffix = if (locked && layer === c) " · Locked" else ""
                val measured = terms[1].removeSuffix(suffix).substringAfterLast(" · ")
                need(p, "$name percentage at $index", pct, percentToken(measured))
                need(p, "metadata $index", true, terms[1] == "Shape · Normal · $pct$suffix")
                raw(row) to name
            }.sortedBy { it.first.top }
            need(p, "separate rows", true, order.zipWithNext().all { it.first.first.bottom <= it.second.first.top })
            need(p, "leaf order", visibleOrder, order.joinToString("") { it.second })
            val rank = if (!moved) 1 else if (flat) 2 else 0
            need(p, "visible B rank", rank, order.indexOfFirst { it.second == "B" })
            need(p, "B document index", if (!moved) 1 else if (flat) 0 else 2, target)
            evidence = "$event order=$visibleOrder rank=$rank index=$target B=63% A=50% serial=$serial"
        }

        private fun properties() {
            touch(props, deck and hasText(props), true)
            open = true
            settled("$event properties")
            val name = deck and hasTestTag("pro-layer-properties-target") and hasText("B")
            val opacity = deck and hasText("Layer opacity · 63%")
            val slider = deck and hasTestTag("pro-layer-opacity")
            land("B name", name, null, minOf(end, now() + 10_000L))
            land("B readout", opacity, null, minOf(end, now() + 10_000L))
            val cap = minOf(end, now() + 10_000L)
            val frame = land("B slider", slider, null, cap)
            call("$event B slider", cap) {
                ui.runOnUiThread {
                    val p = Sample()
                    val nodes = all(generateSequence(frame.node.parent) { it.parent }.first { hasTestTag(rootTag).matches(it) })
                    val thumb = one(p, "slider", nodes, slider)
                    inspect(p, thumb, "B slider", null, frame, true)
                    one(p, "active B", nodes, name)
                    one(p, "percentage", nodes, opacity)
                    need(p, "editable", false, SemanticsProperties.Disabled in thumb.config)
                    need(p, "change supported", true, thumb.config.getOrNull(SemanticsActions.SetProgress)?.action != null)
                    val info = thumb.config[SemanticsProperties.ProgressBarRangeInfo]
                    need(p, "range", 0f..1f, info.range)
                    need(p, "current", .625f, info.current)
                    need(p, "thumb", "63%", percentToken(thumb.config.getOrNull(SemanticsProperties.StateDescription)))
                }
            }
            touch(back, deck and hasText(back), true)
            open = false
            settled("$event list")
        }

        private fun snapshot(id: String, moved: Boolean, down: Boolean, up: Boolean) {
            event = id
            evidence = "no observations"
            settled("$id entry")
            check(expected.layerTree == layout(moved) && expected.layers[target] === b)
            check(serial == when (id) {
                "G0", "G1", "L0", "L1", "F0" -> 0
                "G2", "F1" -> 1
                "G3", "F2" -> 2
                "G4", "F3" -> 3
                else -> error("unknown observation")
            })
            check(expected.layers[1] === (if (!moved) b else if (flat) a else c))
            check(a.opacity == .5f && b.opacity == .625f && c.opacity == .75f)
            properties()
            val aIndex = if (flat && moved) 1 else 0
            val neighborCap = minOf(end, now() + 10_000L)
            val neighbor = land("A neighbor", rowMatcher(aIndex), true, neighborCap)
            call("A visible 50%", neighborCap) {
                ui.runOnUiThread {
                    val p = Sample()
                    inspect(p, neighbor.node, "A neighbor", true, neighbor, true)
                    need(p, "A 50%", true, hasText("A").matches(neighbor.node) &&
                        hasText("Shape · Normal · 50%").matches(neighbor.node))
                }
            }
            val cap = minOf(end, now() + 10_000L)
            val row = land("B current", rowMatcher(target), true, cap)
            call("$event visible B", cap) {
                ui.runOnUiThread {
                    val p = Sample()
                    inspect(p, row.node, "B current", true, row, true)
                    checkList(p, row.node, moved)
                }
            }
            land(behind, deck and hasText(behind), down, minOf(end, now() + 10_000L))
            land(above, deck and hasText(above), up, minOf(end, now() + 10_000L))
            settled("$id returned")
            keep("$evidence Behind=$down Above=$up")
        }

        private fun refusal(label: String) {
            val before = call("before $label") { ui.runOnUiThread { session.value } }
            touch(label, deck and hasText(label), false)
            settled("$event disabled center returned")
            native(label, false)
            settled("$event native refusal returned")
            call("after $label") {
                ui.runOnUiThread {
                    val after = session.value
                    check(before == after && document.value === initial && documents.isEmpty() && permitted == 0)
                }
            }
        }

        private fun move(label: String) {
            val before = entry(expected)
            val order = if (flat) listOf(b, a, c) else listOf(a, c, b)
            val wanted = initial.copy(layers = order, layerTree = layout(true))
            native(label, true)
            val actual = published("$event $label")
            check(actual == wanted && actual !== initial && actual.layers.indices.all { actual.layers[it] === order[it] }) {
                "$event wrong publication after $label"
            }
            history = ProHistory(listOf(before), emptyList())
            target = if (flat) 0 else 2
            expected = actual
            serial++
            settled("$event accepted")
        }

        private fun header(undo: Boolean) {
            val label = if (undo) "Undo" else "Redo"
            val from = if (undo) history.undo else history.redo
            val to = from.last()
            val prior = entry(expected)
            settled("before $label")
            val matcher = owned and hasAnyAncestor(hasTestTag("workspace-header")) and hasContentDescription(label)
            touch(label, matcher, true, publish = true)
            val emitted = published(label)
            check(emitted === to.document) { "$label did not publish the exact recorded document" }
            history = if (undo) ProHistory(from.dropLast(1), history.redo + prior)
                else ProHistory(history.undo + prior, from.dropLast(1))
            target = to.selectedLayer
            expected = emitted
            serial++
            settled("after $label")
        }

        // click() can fail before DOWN or during a later flush. Never infer a pointer
        // from entry, and never replay the business selector or another click.
        private fun withdraw(held: Frame) {
            val w = Withdrawal(drainEnd)
            withdrawal = w
            check(fault != null && contact === held)
            gate("cancel input", drain = true, stamp = w.admission)
            w.admission.passed = true
            val tag = hasTestTag(rootTag)
            val receiver = ui.onNode(SemanticsMatcher("original input receiver only") { current ->
                val root = tag.matches(current)
                if (current.id != held.node.id && !root) false else {
                    gate("cancel identity", drain = true)
                    check(Looper.myLooper() === Looper.getMainLooper())
                    if (root) {
                        w.root = "checking"
                        check(same(held.scene, current) && current.root === held.child)
                        w.root = "matched"
                        false
                    } else {
                        w.identity = "checking receiver and layout"
                        check(same(held.node, current) && current.root === held.child)
                        val scene = generateSequence(current.parent) { it.parent }.single { tag.matches(it) }
                        check(same(held.scene, scene) && scene.root === held.child)
                        w.identity = "checking attached owner"
                        val child = held.child
                        check(attached.get() && !disposed.get() && token != null && activeWindow == held.windowId)
                        check(activity.findViewById<ViewGroup>(android.R.id.content) === host)
                        check(view.parent === host && host.childCount == 1 && host.getChildAt(0) === view)
                        check(child.parent === view && view.childCount == 1 && view.getChildAt(0) === child)
                        check(child.isAttachedToWindow && view.isAttachedToWindow &&
                            child.windowToken === token && view.windowToken === token && host.windowToken === token)
                        val currentOwner = session.value
                        check(currentOwner.ownerId == seed.ownerId && currentOwner.saveTarget == seed.saveTarget)
                        gate("cancel identity returned", drain = true)
                        w.identity = "matched receiver"
                        true
                    }
                }
            })
            w.input = "entered no return"
            try {
                receiver.performTouchInput {
                    try {
                        check(contact === held && w.identity == "matched receiver" && !w.request.passed)
                        gate("cancel request", drain = true, stamp = w.request)
                        w.request.passed = true
                        w.cancellation = "requested no return"
                        cancel()
                        w.cancellation = "returned"
                    } catch (t: Throwable) {
                        if (w.request.passed) w.cancellation = "threw"
                        // The enclosing flush can also fail. Keep both under the initial fault.
                        rememberFailure(t, "cancel request")
                        throw t
                    }
                }
                w.input = "returned"
            } catch (t: Throwable) {
                w.input = "threw"
                throw t
            }
            gate("cancel input returned", drain = true, stamp = w.afterReturn)
            w.afterReturn.passed = true
            check(w.request.passed && w.cancellation == "returned" && contact === held)
            contact = null
            w.outstanding = false
        }

        private fun close() {
            retirement = "draining $scenario"
            attempt("drain start") { gate(retirement, drain = true) }
            contact?.let { held -> attempt("cancel outstanding input") { withdraw(held) } }
            if (::view.isInitialized) attempt("dispose on Main") {
                gate("drain UI", drain = true)
                ui.runOnUiThread {
                    attempt("dispose") {
                        gate("dispose admission", drain = true)
                        view.disposeComposition()
                        gate("dispose returned", drain = true)
                    }
                    attempt("owned detach") {
                        check(view.parent === host && host.childCount == 1 && host.getChildAt(0) === view)
                        check(host === activity.findViewById<ViewGroup>(android.R.id.content))
                        check(token != null && view.windowToken === token && host.windowToken === token)
                        gate("detach admission", drain = true)
                        host.removeView(view)
                        gate("detach returned", drain = true)
                        check(!view.hasComposition && !view.isAttachedToWindow && view.parent == null)
                        check(host.childCount == 0 && disposed.get() && !attached.get())
                    }
                }
                gate("drain UI returned", drain = true)
            }
            attempt("cancel recomposer") { engine?.cancel() }
            attempt("cancel parent") { parent.cancel() }
            attempt("join") {
                val local = now() + 10_000L
                while (true) {
                    val before = gate("join entry", drain = true)
                    val cap = minOf(if (fault == null) end else drainEnd, local)
                    val count = stopped.count
                    retirement = "$scenario before=$before cap=$cap latch=$count"
                    if (before >= cap) throw TimeoutException(retirement)
                    try {
                        val returned = count == 0L || stopped.await(cap - before, TimeUnit.MILLISECONDS)
                        val after = now()
                        retirement += " returned=$returned after=$after"
                        if (after >= cap || !returned) throw TimeoutException(retirement)
                        break
                    } catch (t: InterruptedException) {
                        rememberFailure(t, "interrupted $retirement")
                    }
                }
                val done = parent.isCompleted
                val job = runner?.isCompleted
                val shut = engine?.currentState?.value == Recomposer.State.ShutDown
                retirement += " parent=$done child=$job engine=$shut disposed=$disposeCount"
                check(done && job == true && shut && disposeCount == 1) { retirement }
                gate("joined", drain = true)
                joined = true
            }
            if (fault == null) {
                gate("final owner")
                val p = Sample()
                check(matches(p, document.value, session.value, documents.size)) { p.values() }
                check(disposed.get() && !attached.get() && contact == null && joined)
                gate("scene exit")
            }
        }

        fun release() = scratch.release()

        fun runCase() {
            try {
                gate("$scenario setup")
                check(scenario == "G" || scenario == "L" || scenario == "F")
                initial = ProDocument(listOf(a, b, c), background = ProBackground.BLACK,
                    canvasSize = ProPixelSize(256, 256), layerTree = layout(false))
                check(ProMath.valid(initial))
                target = 1
                seed = ProWorkspaceSession(documentEstablished = true, selectedLayer = target,
                    resetDocument = initial, entryDocument = initial)
                document.value = initial
                session.value = seed
                expected = initial
                mount()
                when (scenario) {
                    "G" -> {
                        snapshot("G0", false, false, true)
                        event = "G1"
                        refusal(behind)
                        snapshot("G1", false, false, true)
                        event = "G2"
                        move(above)
                        snapshot("G2", true, true, false)
                        event = "G3"
                        header(true)
                        snapshot("G3", false, false, true)
                        event = "G4"
                        header(false)
                        snapshot("G4", true, true, false)
                    }
                    "L" -> {
                        snapshot("L0", false, false, false)
                        event = "L1"
                        refusal(above)
                        snapshot("L1", false, false, false)
                    }
                    "F" -> {
                        snapshot("F0", false, true, true)
                        event = "F1"
                        move(behind)
                        snapshot("F1", true, false, true)
                        event = "F2"
                        header(true)
                        snapshot("F2", false, true, true)
                        event = "F3"
                        header(false)
                        snapshot("F3", true, false, true)
                    }
                }
                check(serial == (if (locked) 0 else 3))
                settled("$scenario final owner")
                gate("$scenario body")
            } catch (t: ComposeTimeoutException) {
                rememberFailure(t, "$scenario ComposeTimeout $stage")
            } catch (t: Throwable) {
                rememberFailure(t, "$scenario $stage")
            } finally {
                attempt("mandatory closure $scenario") { close() }
            }
            gate("$scenario closed")
            check(joined)
            keep("$scenario verified writes=$serial")
        }
    }

    @Test
    fun groupedBRefusesBehindThenMovesAboveWithUndoRedo() {
        runScene("G")
    }

    @Test
    fun groupedBRefusesAboveLockedC() {
        runScene("L")
    }

    @Test
    fun flatBMovesBehindAWithUndoRedo() {
        runScene("F")
    }

    private fun runScene(name: String) {
        check(Thread.currentThread() === driver && Looper.myLooper() !== Looper.getMainLooper())
        gate("begin $name")
        body = name
        event = "$name mount"
        window = null
        evidence = "none"
        command = "no input"
        lastDispatch = null
        reveal = "none"
        val instance = Scene(name)
        scenes.add(instance)
        instance.runCase()
        gate("returned $name")
        body = "all closed"
        complete = true
        gate("method return")
    }
}
