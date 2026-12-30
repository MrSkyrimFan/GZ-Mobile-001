package com.greenezone.gzphotoeditor

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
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
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.positionInRoot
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
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.NativeProViewTarget
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProBlend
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
import com.greenezone.gzphotoeditor.ui.ProViewportSemanticsKey
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import com.greenezone.gzphotoeditor.ui.isCheckpointReadyFor
import com.greenezone.gzphotoeditor.ui.isDirty
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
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

/** One rule owns the Android window. Each comparison uses its own document and composition. */
@RunWith(AndroidJUnit4::class)
class AndroidProLayerOwnerTest {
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
    private var retirement = "not entered"
    private var complete = false
    private var window: Observation? = null
    private var lockEvidence = "not observed"
    private var directThumb = "no direct read"
    private var body = "not entered"
    private var handback = "not returned"
    @Volatile private var openerTrace = "not captured"
    @Volatile private var overlayTrace = "not sampled"
    private class Opener(
        val action: () -> Boolean,
        val receiver: SemanticsNode,
        val root: android.view.View,
        val unlocked: ProDocument,
        val session: ProWorkspaceSession,
        val claimed: AtomicBoolean = AtomicBoolean()
    )
    private val tail = java.util.ArrayDeque<String>()

    private fun now() = SystemClock.elapsedRealtime()

    private fun keep(line: String) {
        if (tail.size == 24) tail.removeFirst()
        tail.addLast(line)
    }

    @Synchronized private fun rememberFailure(error: Throwable, where: String) {
        if (error is InterruptedException || error.cause is InterruptedException) {
            if (Thread.currentThread() === driver) restore = true
        }
        val prior = fault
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

    private fun <T> call(label: String, action: () -> T): T {
        gate("$label before")
        val value = try {
            action()
        } catch (t: ComposeTimeoutException) {
            fail(t, "$label ComposeTimeout")
        } catch (t: Throwable) {
            fail(t, "$label threw during $stage")
        }
        gate("$label returned")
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

        // The end of a long owner check must never hide the thumb, sampled pixels or last term.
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

    private fun settle(label: String, predicate: (Sample) -> Boolean) {
        val name = (++sequence).toString() + "/" + label
        val w = Observation(name, minOf(end, now() + 10_000L))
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
    private data class Track(val semantic: Rect, val input: Rect)

    // A reveal can move only along the admitted axis. Retain identity as well as the
    // measured rectangles: a fresh node may have exactly the same paint or caption.
    private data class RailFrame(
        val windowOrigin: Offset, val screenOrigin: Offset, val visible: Rect,
        val density: Float, val fontScale: Float, val rtl: Boolean,
        val reverseX: Boolean, val reverseY: Boolean
    ) {
        val minimum = kotlin.math.floor(48f * density + .5f)
    }

    private class RailSample(
        val button: SemanticsNode, val row: SemanticsNode, val column: SemanticsNode,
        val sceneRoot: SemanticsNode, val actions: List<SemanticsNode>, val roles: List<Int>, val boxes: List<Rect>,
        val paint: Rect, val rail: Rect, val viewport: Rect, val columnBox: Rect,
        val columnWindow: Rect, val windowBox: Rect, val hit: Rect,
        val projection: RailFrame, val direct: Rect, val rootView: android.view.View
    )

    // One owner, one physical axis, at most one accepted issue. Coordinates
    // are differences between consecutive samples, never delivery receipts.
    private class RailMotion(val baseline: Boolean, val dy: Float, val dx: Float) {
        private var consumed = 0f
        private var precedingY = 0f
        private var quiet = false
        var pinned = false
            private set
        var state = "no sample"
            private set

        fun advance(
            y: Float, x: Float, pending: Boolean, full: Boolean,
            pastY: Boolean, pastX: Boolean
        ): String {
            state = when {
                !y.isFinite() || !x.isFinite() -> "reject nonfinite"
                pinned && (y != 0f || x != 0f) -> "reject drift"
                baseline && x != 0f -> "reject baseline x"
                baseline && precedingY * y < 0f -> "reject baseline reversal"
                !baseline && dy == 0f && y != 0f -> "reject row y"
                !baseline && dx == 0f && x != 0f -> "reject button x"
                dy * y < 0f || dx * x < 0f -> "reject opposite"
                pastY || pastX -> "reject beyond viewport"
                else -> {
                    // A selection reveal can precede this rail. Only while still
                    // awaiting its first idle baseline can a vertical offset settle.
                    if (baseline && y != 0f) precedingY = y
                    if (!baseline) consumed += if (dy != 0f) y else x
                    val result = when {
                        pending -> "pending"
                        (dy != 0f || dx != 0f) && consumed == 0f -> "queued"
                        !full -> "incomplete"
                        !quiet -> "anchor"
                        else -> "land"
                    }
                    quiet = result == "anchor" || result == "land"
                    if (quiet) pinned = true
                    result
                }
            }
            return state
        }
    }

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
                            "input=$command lastDispatch=$lastDispatch lock=$lockEvidence close=$retirement scenes="+scenes.size+" " +
                            "opener=$openerTrace overlay=$overlayTrace " +
                            "handback=$handback wait=$window lastDirectThumb=$directThumb recent=" + tail.joinToString(" | ") +
                            " completeOperands=" + (window?.current?.values() ?: "-") + " rail=$reveal"
                        // One frozen cause report, numbered parts. Never infer successful log delivery.
                        val parts = report.chunked(900)
                        for ((index, part) in parts.withIndex()) {
                            try {
                                Log.e("LayerOwner", "first " + (index + 1) + "/" + parts.size + " " + part)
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
        private var contact: SemanticsNodeInteraction? = null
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

        private val a = shape(aid, "A", Color.rgb(32, 128, 224), .18f)
            .copy(x = .17f, blend = ProBlend.SCREEN, opacity = .75f)
        private val plate = shape(baseId, "Base", Color.rgb(96, 160, 64), .42f)
        private val b = shape(bid, "B", Color.rgb(204, 80, 144), .22f).copy(opacity = .5f)
        private fun layout(leaf: Boolean, group: Boolean) = ProLayerTree(listOf(
            ProLayerNode.Layer(aid),
            ProLayerNode.Group(gid, "Pair", listOf(ProLayerNode.Layer(baseId),
                ProLayerNode.Layer(bid, locked = leaf)), locked = group)
        ))

        private lateinit var initial: ProDocument
        private lateinit var seed: ProWorkspaceSession
        private lateinit var expected: ProDocument
        private val documents = ArrayList<ProDocument>()
        @Volatile private var allowedWrites = Int.MAX_VALUE
        private var history = ProHistory()
        private var target = 0
        private var open = false
        private var trackPanel = false
        private var trackB = false
        private var pinB = false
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
                                                    if (pinB) check(next.layers.getOrNull(2) === b)
                                                    check(documents.size < allowedWrites) {
                                                        "publication ceiling=$allowedWrites attempted=" + (documents.size + 1)
                                                    }
                                                    documents.add(next)
                                                    document.value = next
                                                }
                                            },
                                            onSession = { next ->
                                                callback("session") {
                                                    check(next.ownerId == seed.ownerId && next.saveTarget == seed.saveTarget)
                                                    if (trackPanel) check(next.layerPropertiesOpen) { "Panel closed" }
                                                    if (trackB) check(next.selectedLayer == 2) { "B deselected" }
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

        private fun live(label: String, focus: Boolean = true) {
            val p = Sample()
            call(label) { ui.runOnUiThread { check(owner(p, focus)) { p.values() } } }
        }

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
                    .all { (observed, saved) -> observed.document === saved.document }) &&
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

        private fun acceptEdit(next: ProDocument, actual: ProDocument) {
            check(next != expected && actual == next) { "wrong edit or unchanged document" }
            check(actual !== expected && actual.layers[1] === plate)
            if (pinB) check(actual.layers[2] === b)
            history = ProHistory(history.undo + entry(expected), emptyList())
            expected = actual
            serial++
            settled("edit $serial")
        }

        private val owned get() = hasAnyAncestor(hasTestTag(rootTag))
        private val deck get() = owned and hasAnyAncestor(hasTestTag("pro-active-deck"))
        private val slider get() = deck and hasTestTag("pro-layer-opacity")
        private val menu = hasTestTag("pro-blend-menu")
        private val board get() = owned and hasTestTag("pro-canvas")
        private val mode get() = deck and hasText("Blend mode: " + expected.layers[target].blend.label)
        private val properties get() = deck and hasText("Layer properties")

        // W8658 and W11185 each put their controls inside a horizontal scroll owner.
        // A child performScrollTo cannot establish that this owner's row is visible in W11225.
        private fun railButton(
            label: String, match: SemanticsMatcher, leaf: Boolean, enabled: Boolean, press: Boolean
        ) {
            val limit = minOf(end, now() + 10_000L)
            val root = hasTestTag(rootTag)
            val columnMatch = owned and hasTestTag("pro-active-deck")
            val beforeDocument = expected
            val beforeTarget = target
            val beforeRevision = serial
            val beforeHistory = history
            val role = if (leaf) "leaf" else "properties"
            val key = "$scenario/$label/$role/press=$press"
            var first = "no completed geometry"
            var last = "none"
            var step = "start"
            var frame = "none"
            var sample = Sample()
            var attemptState = "no entry"
            var firstReturn = "none"
            var latestReturn = "none"
            var motionPhase = "no observation"
            var firstWaiting = "none"
            var lastWaiting = "none"
            var lastMotion = "none"
            fun stamp(where: String) {
                step = where
                reveal = "$key step=$step limit=$limit action=$attemptState firstReturn=$firstReturn " +
                    "latestReturn=$latestReturn phase=$motionPhase firstWaiting=$firstWaiting " +
                    "lastWaiting=$lastWaiting lastMotion=$lastMotion first=$first last=$last frame=$frame " +
                    sample.summary()
            }
            fun timely(where: String) {
                stamp(where)
                if (Thread.currentThread() !== driver && driver.isInterrupted) {
                    restore = true
                    rememberFailure(InterruptedException("$key driver at $where"), "$key driver at $where")
                }
                gate("$key $where", limit)
            }
            // Dispatch and sample only on the driver. Classify a late *return* before
            // its gate throws. A thrown operation is never a completed observation.
            fun <T> within(where: String, body: () -> T): T {
                attemptState = "$where not entered"
                timely("$where before")
                check(Thread.currentThread() === driver && Looper.myLooper() !== Looper.getMainLooper())
                attemptState = "$where entered no return"
                stamp(where)
                val value = try {
                    body()
                } catch (t: ComposeTimeoutException) {
                    fail(t, "$key $where no return ComposeTimeout during $step")
                } catch (t: Throwable) {
                    fail(t, "$key $where no return during $step")
                }
                val time = now()
                val disposition = if (time < limit) "early" else if (time == limit) "equal" else "late"
                attemptState = "$where returned $disposition at=$time"
                if (firstReturn == "none") firstReturn = attemptState
                latestReturn = attemptState
                timely(attemptState)
                return value
            }
            fun requireValue(term: String, expectedValue: Any, actualValue: Any) {
                if (!sample.eq(term, expectedValue, actualValue)) {
                    stamp(step)
                    error(reveal)
                }
            }
            fun identity() {
                requireValue("expected document", true, expected === beforeDocument)
                requireValue("expected target", beforeTarget, target)
                requireValue("expected revision", beforeRevision, serial)
                requireValue("expected history", true, history === beforeHistory)
                requireValue("list open", false, open)
                requireValue("attached", true, attached.get() && !disposed.get() && parent.isActive)
                if (!matches(sample, document.value, session.value, documents.size)) {
                    stamp(step)
                    error(reveal)
                }
            }
            fun mainOwner(observing: Boolean = false): Boolean {
                requireValue("Main", true, Looper.myLooper() === Looper.getMainLooper())
                if (!owner(sample)) {
                    stamp(step)
                    error(reveal)
                }
                identity()
                val pending = checkNotNull(engine).hasPendingWork
                if (!observing) requireValue("pending", false, pending)
                return pending
            }
            fun raw(n: SemanticsNode): Rect {
                val pt = n.positionInRoot
                return Rect(pt.x, pt.y, pt.x + n.size.width, pt.y + n.size.height)
            }
            fun placed(n: SemanticsNode) = n.layoutInfo.coordinates.isAttached && n.layoutInfo.isPlaced
            fun same(a: SemanticsNode, b: SemanticsNode) =
                a.id == b.id && a.layoutInfo === b.layoutInfo && placed(b)
            fun children(parent: SemanticsNode): List<SemanticsNode> {
                val all = parent.children.toMutableList()
                var i = 0
                while (i < all.size) {
                    check(all.size <= 1024) { "Unbounded command ancestry" }
                    all.addAll(all[i++].children)
                }
                return all
            }
            fun action(n: SemanticsNode) = SemanticsActions.OnClick in n.config ||
                SemanticsProperties.Disabled in n.config
            fun unique(nodes: List<SemanticsNode>, part: String): SemanticsNode {
                requireValue(part, 1, nodes.size)
                return nodes.single()
            }
            // No rule dispatch inside a matcher. Resolve both axes again from the current button.
            fun inspect(
                node: SemanticsNode, column: SemanticsNode, prior: RailSample? = null,
                dy: Float = 0f, dx: Float = 0f, landed: Boolean = false,
                motion: RailMotion? = null, earlierPending: Boolean = false
            ): RailSample {
                // Invoked on Main, either explicitly or inside TestOwner's selector
                // transform. Never call a rule method from a selector.
                val pendingAtEntry = mainOwner(observing = motion != null)
                sample.detail = "pending before=$earlierPending atEntry=$pendingAtEntry"
                val parents = generateSequence(node.parent) { it.parent }.toList()
                val row = unique(parents.filter { SemanticsProperties.HorizontalScrollAxisRange in it.config },
                    "horizontal owners")
                val vertical = unique(parents.filter { SemanticsProperties.VerticalScrollAxisRange in it.config },
                    "vertical owners")
                val sceneRoot = unique(parents.filter { root.matches(it) }, "scene root")
                requireValue("root placed", true, placed(sceneRoot))
                requireValue("current deck", true, same(column, vertical) && columnMatch.matches(vertical))
                requireValue("inner then outer", true, parents.indexOf(row) < parents.indexOf(vertical))
                requireValue("both scroll actions", true, listOf(vertical, row).all {
                    SemanticsActions.ScrollBy in it.config && it.config[SemanticsActions.ScrollBy].action != null
                })
                requireValue("placed", true, placed(row) && placed(node))
                val inventory = children(row)
                val actions = inventory.filter(::action)
                val peers = actions.filterNot { same(node, it) }
                requireValue("command on rail", 1, actions.count { same(node, it) })
                requireValue("rail placed", true, actions.all(::placed))
                if (leaf) {
                    requireValue("keyed lock", true, hasTestTag("pro-layer-lock").matches(node))
                    requireValue("B index", 2, target)
                    val tree = checkNotNull(expected.layerTree)
                    val child = tree.node(bid) as ProLayerNode.Layer
                    val group = tree.node(gid) as ProLayerNode.Group
                    requireValue("B above Base", true, expected.layers[1] === plate &&
                        expected.layers[2].layerId == bid && child.clippingBase == null &&
                        group.children.map { it.id } == listOf(baseId, bid))
                    requireValue("lock authority", !group.locked, enabled)
                    requireValue("lock text", true,
                        hasText(if (child.locked) "Unlock layer" else "Lock layer").matches(node))
                    // W8687-8703,11193. This generated B and its preceding Base
                    // are both ordinary shapes. B has no clipping to release.
                    val offersClip = !child.locked && !group.locked
                    val count = if (offersClip) 1 else 0
                    requireValue("clip count", count, peers.size)
                    requireValue("clip tags", count, inventory.count { hasTestTag("pro-layer-clip").matches(it) })
                    requireValue("clip labels", count, inventory.count { hasText("Clip to layer below").matches(it) })
                    if (offersClip) {
                        val clip = hasTestTag("pro-layer-clip") and hasText("Clip to layer below")
                        requireValue("clip peer", true, clip.matches(peers.single()))
                    }
                } else {
                    requireValue("properties peers", 2, peers.size)
                    val add = unique(inventory.filter { hasText("+ Add layer").matches(it) }, "Add peer")
                    val fit = unique(inventory.filter { hasText("Fit canvas").matches(it) }, "Fit peer")
                    requireValue("distinct peers", true, !same(add, fit) &&
                        peers.any { same(add, it) } && peers.any { same(fit, it) })
                }
                for ((i, peer) in peers.withIndex()) {
                    requireValue("peer $i enabled", true, SemanticsProperties.Disabled !in peer.config)
                    requireValue("peer $i action", true,
                        peer.config.getOrNull(SemanticsActions.OnClick)?.action != null)
                }
                val roles = actions.map {
                    when {
                        same(node, it) -> 0
                        leaf -> 1
                        hasText("+ Add layer").matches(it) -> 2
                        else -> 3
                    }
                }
                val paint = raw(node)
                val rail = raw(row)
                val viewport = vertical.boundsInRoot
                val columnBox = raw(vertical)
                val columnWindow = vertical.boundsInWindow
                val windowBox = node.boundsInWindow
                val childView = sceneRoot.root as? android.view.View ?: error("missing Android root")
                requireValue("hosted root", true, childView.parent === view && view.childCount == 1 &&
                    view.getChildAt(0) === childView && childView.isAttachedToWindow && childView.isShown &&
                    childView.windowToken === token && childView.hasWindowFocus() && node.root === sceneRoot.root)
                val location = IntArray(2)
                childView.getLocationInWindow(location)
                val windowOrigin = Offset(location[0].toFloat(), location[1].toFloat())
                childView.getLocationOnScreen(location)
                val screenOrigin = Offset(location[0].toFloat(), location[1].toFloat())
                val local = android.graphics.Rect()
                requireValue("visible host", true, childView.getLocalVisibleRect(local))
                val display = android.graphics.Rect()
                childView.getWindowVisibleDisplayFrame(display)
                fun box(r: android.graphics.Rect) =
                    Rect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat())
                val visible = box(local).translate(screenOrigin).intersect(box(display))
                requireValue("screen clip", false, visible.isEmpty)
                val density = node.layoutInfo.density
                val scale = density.density
                requireValue("positive density", true, scale.isFinite() && scale > 0f)
                requireValue("display density", childView.resources.displayMetrics.density, scale)
                for (part in listOf(sceneRoot, vertical, row, node)) {
                    requireValue("density ${part.id}", scale, part.layoutInfo.density.density)
                    requireValue("window ${part.id}", part.positionInRoot + windowOrigin, part.positionInWindow)
                    requireValue("screen ${part.id}", part.positionInRoot + screenOrigin, part.positionOnScreen)
                }
                val projection = RailFrame(windowOrigin, screenOrigin, visible, scale, density.fontScale,
                    row.layoutInfo.layoutDirection == LayoutDirection.Rtl,
                    row.config[SemanticsProperties.HorizontalScrollAxisRange].reverseScrolling,
                    vertical.config[SemanticsProperties.VerticalScrollAxisRange].reverseScrolling)
                val minimum = projection.minimum
                // Direct horizontal viewport in root coordinates, as in Actions.kt 103-107.
                val coordinates = row.layoutInfo.coordinates
                val direct = coordinates.boundsInParent().translate(
                    coordinates.parentLayoutCoordinates?.positionInRoot() ?: Offset.Zero)
                val clip = rail.intersect(viewport)
                val hit = node.touchBoundsInRoot.intersect(clip)
                val boxes = actions.map(::raw)
                frame = "ids=${node.id}/${row.id}/${vertical.id} paint=$paint rail=$rail viewport=$viewport " +
                    "hit=$hit window=$windowBox direct=$direct min=$minimum dy=$dy dx=$dx $projection"
                // A rail outside the vertical viewport is an initial reveal candidate.
                requireValue("nonempty", true, !paint.isEmpty && !rail.isEmpty && !viewport.isEmpty)
                requireValue("horizontal viewport", true, clip.width > 0f)
                requireValue("available", enabled, SemanticsProperties.Disabled !in node.config)
                if (enabled) requireValue("command", true, SemanticsActions.OnClick in node.config &&
                    node.config[SemanticsActions.OnClick].action != null)
                var actualY = 0f
                var actualX = 0f
                if (prior != null) {
                    requireValue("root identity", true, same(prior.sceneRoot, sceneRoot))
                    requireValue("root view", true, prior.rootView === childView)
                    requireValue("projection", prior.projection, projection)
                    if (dy == 0f && (motion == null || !motion.baseline || motion.pinned)) {
                        requireValue("direct left", prior.direct.left, direct.left)
                        requireValue("direct right", prior.direct.right, direct.right)
                    }
                    requireValue("receiver", true, same(prior.button, node))
                    requireValue("same row", true, same(prior.row, row))
                    requireValue("same deck", true, same(prior.column, vertical))
                    requireValue("deck frame", prior.columnBox, columnBox)
                    requireValue("viewport", prior.viewport, viewport)
                    requireValue("deck window", prior.columnWindow, columnWindow)
                    requireValue("row dimensions", prior.rail.size, rail.size)
                    requireValue("row x", prior.rail.left, rail.left)
                    // Requested physical deltas are not receipts. A clamped scroll
                    // can succeed only with measured progress and a full landing.
                    actualY = prior.rail.top - rail.top
                    actualX = prior.paint.left - paint.left
                    sample.detail += " y=$actualY x=$actualX pinned=" + (motion?.pinned ?: true)
                    if (motion == null) {
                        requireValue("stable row y", 0f, actualY)
                        requireValue("stable button x", 0f, actualX)
                    }
                    requireValue("action count", prior.actions.size, actions.size)
                    requireValue("receiver roles", prior.roles, roles)
                    for (i in actions.indices) {
                        requireValue("action $i", true, same(prior.actions[i], actions[i]))
                        val old = prior.boxes[i]
                        requireValue("size $i", old.size, boxes[i].size)
                        requireValue("x $i", old.left - actualX, boxes[i].left)
                        requireValue("y $i", old.top - actualY, boxes[i].top)
                    }
                    if (motion == null || motion.pinned || (!motion.baseline && dy == 0f && dx == 0f)) {
                        requireValue("stable direct", prior.direct, direct)
                        requireValue("stable touch", prior.hit, hit)
                        requireValue("stable window", prior.windowBox, windowBox)
                    }
                }
                val pendingAtExit = mainOwner(observing = motion != null)
                val pending = earlierPending || pendingAtEntry || pendingAtExit
                val aligned = paint.top >= viewport.top && paint.bottom <= viewport.bottom &&
                    !direct.isEmpty && (!landed || (paint.left >= direct.left && paint.right <= direct.right &&
                        paint.intersect(clip) == paint && hit.width >= minimum && hit.height >= minimum))
                val pastY = (dy < 0f && paint.bottom > viewport.bottom) ||
                    (dy > 0f && paint.top < viewport.top)
                val pastX = (dx < 0f && paint.right > direct.right) ||
                    (dx > 0f && paint.left < direct.left)
                val eligible = motion?.baseline == true || aligned
                val state = motion?.advance(actualY, actualX, pending, eligible, pastY, pastX) ?: "strict"
                val detail = "dy=$dy dx=$dx measuredY=$actualY measuredX=$actualX " +
                    "pending expected=false observed=$earlierPending/$pendingAtEntry/$pendingAtExit " +
                    "geometry expected=" + (if (motion?.baseline == true) "baseline" else "full") +
                    " observed=$eligible pastY=$pastY pastX=$pastX expected=stable observed=$state"
                sample.detail = detail
                frame += " $detail"
                requireValue("same axis and direction", true, !state.startsWith("reject"))
                if (landed && (motion == null || state == "anchor" || state == "land")) {
                    requireValue("direct viewport", false, direct.isEmpty)
                    requireValue("visible paint", paint, node.boundsInRoot.intersect(clip))
                    requireValue("direct paint", paint, paint.intersect(direct))
                    requireValue("window paint", paint.translate(windowOrigin), windowBox)
                    requireValue("screen paint", paint.translate(screenOrigin),
                        paint.translate(screenOrigin).intersect(visible))
                    requireValue("screen hit", hit.translate(screenOrigin),
                        hit.translate(screenOrigin).intersect(visible))
                    requireValue("window size", paint.size, windowBox.size)
                    requireValue("window origin", paint.topLeft - viewport.topLeft,
                        windowBox.topLeft - columnWindow.topLeft)
                    requireValue("full hit width", true, hit.width >= minimum)
                    requireValue("full hit height", true, hit.height >= minimum)
                    requireValue("center", true, hit.contains(paint.center))
                    // Offscreen neighbors remain part of the roster. Only their visible
                    // contact area can obstruct this landing. Include the adjacent rail.
                    for (other in children(vertical)) {
                        if (!action(other) || same(node, other)) continue
                        val area = other.touchBoundsInRoot.intersect(viewport)
                        requireValue("competing ${other.id} area=$area", true, area.isEmpty || !hit.overlaps(area))
                    }
                }
                if (motion == null) mainOwner()
                return RailSample(node, row, vertical, sceneRoot, actions, roles, boxes, paint, rail, viewport,
                    columnBox, columnWindow, windowBox, hit, projection, direct, childView)
            }
            fun observe(
                where: String, prior: RailSample?, motion: RailMotion, landed: Boolean
            ): RailSample {
                sample = Sample()
                frame = "no frame"
                motionPhase = "$where before owner"
                val pending = within("$where owner") {
                    ui.runOnUiThread {
                        timely("$where owner admission")
                        val value = mainOwner(observing = true)
                        sample.detail = "pending expected=false before=$value"
                        value
                    }
                }
                motionPhase = "$where incomplete pendingBefore=$pending"
                requireValue("popup or dialog", 0, within("$where overlay census") {
                    ui.onAllNodes(isPopup() or isDialog()).fetchSemanticsNodes().size
                })
                val column = unique(within("$where deck census") {
                    ui.onAllNodes(columnMatch).fetchSemanticsNodes()
                }, "deck")
                val button = unique(within("$where button census") {
                    ui.onAllNodes(match).fetchSemanticsNodes()
                }, "button")
                val result = within("$where geometry") {
                    ui.runOnUiThread {
                        timely("$where geometry admission")
                        val measured = inspect(button, column, prior, motion.dy, motion.dx, landed, motion, pending)
                        last = "$where $frame"
                        if (first == "no completed geometry") first = last
                        motionPhase = "$where complete state=" + motion.state
                        lastMotion = "$motionPhase $frame"
                        if (motion.state != "land" && motion.state != "anchor") {
                            if (firstWaiting == "none") firstWaiting = lastMotion
                            lastWaiting = lastMotion
                        }
                        measured
                    }
                }
                timely("$where returned")
                return result
            }
            // waitForIdle is a rule boundary only. The mounted Recomposer has
            // its own clock. Poll the same receiver without issuing any input.
            fun settleMotion(
                name: String, original: RailSample? = null, dy: Float = 0f,
                dx: Float = 0f, landed: Boolean = false
            ): RailSample {
                val motion = RailMotion(original == null, dy, dx)
                var previous = original
                var count = 0
                while (true) {
                    count++
                    val where = "$name #$count"
                    val measured = observe(where, previous, motion, landed)
                    timely("$where observation returned " + motion.state)
                    if (motion.state == "land") return measured
                    previous = measured
                    motionPhase = "$where await next after " + motion.state
                    within("$where passive interval") {
                        val before = gate("$where interval", limit)
                        Thread.sleep(minOf(20L, limit - before))
                    }
                }
            }
            fun bound(sampled: RailSample) = ui.onNode(
                match and SemanticsMatcher("same mounted Layer command") { current ->
                    // Pinned TestOwner runs its selector transform on Main.
                    timely("receiver admission")
                    inspect(current, sampled.column, sampled, landed = true)
                    timely("receiver verified")
                    true
                }
            )
            fun issue(name: String, body: () -> Unit) {
                val id = (++sequence).toString() + "/" + name
                command = "$id before"
                within("$name owner") { ui.runOnUiThread { mainOwner() } }
                within(name) {
                    timely("$name admission")
                    command = "$id admitted, no observed return"
                    body()
                    command = "$id returned"
                }
                keep(command)
            }
            // Exactly one ScrollBy on the verified axis if needed. Do not
            // assume consumption, retry a short scroll, or scroll the peer.
            fun move(origin: RailSample, horizontal: Boolean, requested: Float) {
                val raw = if (horizontal) origin.row else origin.column
                val projected = origin.projection
                val reversed = if (horizontal) projected.reverseX != projected.rtl else projected.reverseY
                val signed = if (reversed) -requested else requested
                val axis = if (horizontal) "horizontal" else "vertical"
                val axisMatch = owned and SemanticsMatcher("same $axis owner") { current ->
                    if (current.id != raw.id) false else {
                        timely("$axis receiver")
                        mainOwner()
                        requireValue("$axis receiver", true, same(raw, current))
                        val button = unique(children(current).filter { match.matches(it) }, "rail command")
                        inspect(button, origin.column, origin)
                        timely("$axis verified")
                        true
                    }
                }
                issue("$label $axis signed=$signed") {
                    ui.onNode(axisMatch).performSemanticsAction(SemanticsActions.ScrollBy) { scroll ->
                        mainOwner()
                        timely("$axis issue")
                        val accepted = sample.read("$axis ScrollBy") {
                            if (horizontal) scroll(signed, 0f) else scroll(0f, signed)
                        }
                        requireValue("$axis accepted", true, accepted)
                        timely("$axis returned")
                    }
                }
            }
            try {
                within("initial idle") { ui.waitForIdle() }
                val original = settleMotion("initial")
                val minimum = original.projection.minimum
                val padding = maxOf(0f, (minimum - original.paint.height) / 2f)
                val top = minOf(original.rail.top, original.paint.top - padding)
                val bottom = maxOf(original.rail.bottom, original.paint.bottom + padding)
                val viewport = original.viewport
                val verticallyReady = original.paint.top >= viewport.top &&
                    original.paint.bottom <= viewport.bottom && original.hit.height >= minimum
                requireValue("fits vertically", true, verticallyReady || bottom - top <= viewport.height)
                val dy = when {
                    verticallyReady -> 0f
                    top < viewport.top -> kotlin.math.floor(top - viewport.top)
                    bottom > viewport.bottom -> kotlin.math.ceil(bottom - viewport.bottom)
                    else -> 0f
                }
                if (dy != 0f) {
                    move(original, false, dy)
                    within("vertical idle") { ui.waitForIdle() }
                }
                val raised = settleMotion("vertical", original, dy = dy)
                requireValue("vertical top", true, raised.paint.top >= viewport.top)
                requireValue("vertical bottom", true, raised.paint.bottom <= viewport.bottom)
                requireValue("horizontal direct viewport", false, raised.direct.isEmpty)
                val left = raised.paint.left - raised.direct.left
                val right = raised.paint.right - raised.direct.right
                val dx = when {
                    left < 0f && right < 0f -> maxOf(left, right)
                    left > 0f && right > 0f -> minOf(left, right)
                    else -> 0f
                }
                if (dx != 0f) {
                    move(raised, true, dx)
                    within("horizontal idle") { ui.waitForIdle() }
                }
                val ready = settleMotion("landed", raised, dx = dx, landed = true)
                val control = bound(ready)
                within("eligibility display") { control.assertIsDisplayed() }
                within("eligibility permission") {
                    if (enabled) control.assertIsEnabled() else control.assertIsNotEnabled()
                }
                if (press) {
                    requireValue("enabled for input", true, enabled)
                    within("touch enabled") { control.assertIsEnabled() }
                    within("touch displayed") { control.assertIsDisplayed() }
                    issue(label) {
                        control.performTouchInput {
                            timely("center")
                            contact = control
                            click(center)
                        }
                        contact = null
                    }
                }
                timely(if (press) "touch returned" else "permission returned")
                keep("$key dy=$dy dx=$dx returned")
                timely("rail return")
            } catch (t: ComposeTimeoutException) {
                stamp(step)
                fail(t, "$key ComposeTimeout at $step")
            } catch (t: Throwable) {
                stamp(step)
                fail(t, "$key at $step")
            }
        }

        private fun show(name: String, matcher: SemanticsMatcher, scroll: Boolean = true,
                         popup: Boolean = false): SemanticsNodeInteraction {
            val node = ui.onNode(matcher)
            if (scroll) dispatch("scroll $name", popup) { node.performScrollTo() }
            call("display $name") { node.assertIsDisplayed() }
            return node
        }

        private fun dispatch(name: String, popup: Boolean = false, action: () -> Unit) {
            val id = (++sequence).toString() + "/" + name
            command = "$id before"
            val timing = DispatchTimes(id)
            lastDispatch = timing
            live("$id owner", focus = !popup)
            gate("$id admission", stamp = timing.admission)
            timing.admission.passed = true
            command = "$id admitted"
            try {
                action()
            } catch (t: ComposeTimeoutException) {
                command = "$id no return ComposeTimeout"
                fail(t, command)
            } catch (t: Throwable) {
                command = "$id no return"
                fail(t, command)
            }
            command = "$id returned"
            gate(command, stamp = timing.afterReturn)
            timing.afterReturn.passed = true
            keep(command)
        }

        private fun touch(name: String, node: SemanticsNodeInteraction, enabled: Boolean = true,
                          popup: Boolean = false, inputLimit: Long = end, admitRedo: Boolean = false) {
            call("$name eligibility") {
                if (enabled) node.assertIsEnabled() else node.assertIsNotEnabled()
                node.assertIsDisplayed()
            }
            dispatch(name, popup) {
                node.performTouchInput {
                    gate("$name center", inputLimit)
                    if (admitRedo) {
                        check(allowedWrites == 2 && serial == 2)
                        allowedWrites = 3
                    }
                    contact = node
                    click(center)
                }
                contact = null
            }
        }

        private fun menuAbsent() {
            val count = call("popup inventory") { ui.onAllNodes(menu).fetchSemanticsNodes().size }
            check(count == 0) { "mode popups expected=0 actual=$count" }
        }

        // This is one census of registered semantics, not a claim about an unseen popup or focus.
        private fun overlay(site: String, fresh: SemanticsNode? = null) {
            val expectedCount = if (fresh == null) 0 else 1
            overlayTrace = "$site wanted Blend/popup=$expectedCount dialog=0 incomplete"
            call("$site overlay") {
                val popup = isPopup()
                val dialog = isDialog()
                val nodes = ui.onAllNodes(menu or popup or dialog).fetchSemanticsNodes()
                val menus = nodes.filter { menu.matches(it) }
                val windows = nodes.filter { popup.matches(it) }
                val dialogs = nodes.count { dialog.matches(it) }
                overlayTrace = "$site wanted Blend/popup=$expectedCount dialog=0 " +
                    "actual=${menus.size}/${windows.size}/$dialogs"
                check(menus.size == expectedCount && windows.size == expectedCount && dialogs == 0) {
                    overlayTrace
                }
                if (fresh != null) ui.runOnUiThread {
                    val root = checkNotNull(fresh.root)
                    check(menus.single().root === root && windows.single().root === root) {
                        "Normal and Blend popup must share a root"
                    }
                }
            }
        }

        private fun openerOwner(node: SemanticsNode, locked: Boolean): android.view.View {
            val state = Sample()
            check(owner(state) && matches(state, document.value, session.value, documents.size)) { state.values() }
            check(target == 2 && expected.layers[2] === b && open && b.opacity == .5f && b.blend == ProBlend.NORMAL)
            val root = node.root as? android.view.View ?: error("B opener lost Android root")
            check(root.parent === view && view.childCount == 1 && view.getChildAt(0) === root &&
                root.isAttachedToWindow && root.isShown && root.windowToken === token && root.hasWindowFocus())
            check(node.layoutInfo.isPlaced && node.layoutInfo.coordinates.isAttached && mode.matches(node))
            val disabled = SemanticsProperties.Disabled in node.config
            check(disabled == locked) { "B opener disabled expected=$locked actual=$disabled" }
            return root
        }

        private fun captureOpener(unlocked: ProDocument): Opener {
            openerTrace = "r1 capture incomplete"
            overlay("before r1 capture")
            val button = show("r1 Normal", mode)
            settled("r1 B opener")
            val node = call("r1 enabled Normal") { button.assertIsEnabled().assertIsDisplayed().fetchSemanticsNode() }
            val held = call("capture r1 B opener") {
                ui.runOnUiThread {
                    gate("capture on Main")
                    val root = openerOwner(node, locked = false)
                    check(serial == 1 && expected === unlocked && history.undo.single().document === initial &&
                        history.redo.isEmpty())
                    val action = checkNotNull(node.config.getOrNull(SemanticsActions.OnClick)?.action)
                    Opener(action, node, root, unlocked, session.value)
                }
            }
            openerTrace = "r1 captured"
            overlay("r1 captured")
            return held
        }

        private fun challengeOpener(held: Opener) {
            val label = "r1 opener on r2 locked B"
            overlay("r2 before retained")
            val locked = call("current r2 mode") { ui.onNode(mode).assertIsNotEnabled().fetchSemanticsNode() }
            val limit = minOf(end, now() + 10_000L)
            openerTrace = "r2 before admission limit=$limit"
            var reported: Boolean? = null
            dispatch(label) {
                openerTrace = "r2 admitted limit=$limit"
                ui.runOnUiThread {
                    callback(label) {
                        openerTrace = "r2 Main entry limit=$limit"
                        gate("$label Main entry", limit)
                        fun verify() {
                            check(openerOwner(locked, true) === held.root)
                            val current = session.value
                            check(serial == 2 && expected === initial && history.undo.isEmpty() &&
                                history.redo.single().document === held.unlocked)
                            check(current.ownerId == held.session.ownerId && current.saveTarget == held.session.saveTarget &&
                                current.sourceRevision == held.session.sourceRevision &&
                                current.contentRevision == held.session.contentRevision + 1)
                        }
                        verify()
                        val sameNode = held.receiver.id == locked.id && held.receiver.layoutInfo === locked.layoutInfo
                        if (driver.isInterrupted) throw InterruptedException("driver before retained opener")
                        gate("$label claim", limit)
                        check(held.claimed.compareAndSet(false, true))
                        val claim = "r2 claimed sameNode=$sameNode limit=$limit"
                        openerTrace = "$claim return unknown"
                        try {
                            reported = held.action()
                        } catch (t: ComposeTimeoutException) {
                            openerTrace = "$claim threw ComposeTimeout"
                            throw t
                        } catch (t: Throwable) {
                            openerTrace = "$claim threw"
                            throw t
                        }
                        openerTrace = "$claim reported=$reported Main check pending"
                        gate("$label callback returned", limit)
                        verify()
                        openerTrace = "$claim reported=$reported Main checked"
                    }
                }
            }
            openerTrace += " dispatch returned"
            gate("$label caller returned", limit)
            check(held.claimed.get() && reported != null)
            keep(openerTrace)
            overlay("r2 returned")
            settled("r2 after retained")
            check(serial == 2 && expected === initial && history.undo.isEmpty() &&
                history.redo.single().document === held.unlocked)
        }

        private fun header(undo: Boolean, probeRedo: Boolean = false) {
            val label = if (undo) "Undo" else "Redo"
            val from = if (undo) history.undo else history.redo
            val to = from.last()
            val prior = entry(expected)
            settled("before $label")
            menuAbsent()
            val matcher = owned and hasAnyAncestor(hasTestTag("workspace-header")) and hasContentDescription(label)
            if (probeRedo) {
                check(!undo && serial == 2 && allowedWrites == 2)
                overlay("r2 before Redo")
            }
            touch(label, show(label, matcher, scroll = false), admitRedo = probeRedo)
            if (probeRedo) overlay("Redo input returned")
            val emitted = published(label)
            check(emitted === to.document) { "$label did not publish the exact recorded document" }
            history = if (undo) ProHistory(from.dropLast(1), history.redo + prior)
                else ProHistory(history.undo + prior, from.dropLast(1))
            expected = emitted
            serial++
            if (probeRedo) overlay("Redo published")
            settled("after $label")
            if (probeRedo) overlay("Redo settled")
        }

        private var retained: (() -> Boolean)? = null
        private var bound: ProDocument? = null
        private var boundIndex = -1
        private var boundRevision = -1

        private fun choose(choice: ProBlend, retain: ProBlend? = null, fresh: Boolean = false) {
            val label = choice.label
            settled("before mode $label")
            menuAbsent()
            val opener = show("mode", mode)
            if (fresh) {
                check(serial == 3 && choice == ProBlend.NORMAL && expected.layers[2] === b)
                overlay("r3 before fresh touch")
            }
            touch("mode choices", opener)
            val option = hasAnyAncestor(menu) and hasText(label)
            settle("mode popup $label") { p ->
                p.eq("menus", 1, p.read("popup count") { ui.onAllNodes(menu).fetchSemanticsNodes().size }) &&
                    p.eq("items", 1, p.read("item count") { ui.onAllNodes(option).fetchSemanticsNodes().size })
            }
            val item = show("mode $label", option, scroll = false, popup = true)
            if (expected.layers[target].blend == choice) call("current mode") { item.assertIsSelected() }
            if (retain != null) {
                check(retained == null && expected.layers[target].blend == choice && retain != choice)
                val alt = show("retain " + retain.label, hasAnyAncestor(menu) and hasText(retain.label),
                    scroll = false, popup = true)
                retained = call("retain displayed choice") {
                    checkNotNull(alt.assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                }
                boundIndex = target
                bound = expected
                boundRevision = serial
            }
            if (fresh) overlay("fresh Normal", call("selected item") { item.fetchSemanticsNode() })
            touch("choose $label", item, popup = true)
            settle("dismiss $label") { p ->
                p.eq("menus", 0, p.read("popup count") { ui.onAllNodes(menu).fetchSemanticsNodes().size }) &&
                    p.read("owner") { ui.runOnUiThread { owner(p) } }
            }
            if (expected.layers[target].blend != choice) {
                val next = expected.copy(layers = expected.layers.mapIndexed { i, layer ->
                    if (i == target) layer.copy(blend = choice) else layer
                })
                acceptEdit(next, published("mode $label"))
            } else settled("reselected current mode")
            show("chosen mode", mode)
        }

        // Retained semantics is a direct challenge. Its return value alone never attests a handler.
        private fun challenge(fromA: Boolean) {
            val name = if (fromA) "A Multiply on B" else "B Screen during departure"
            val callback = checkNotNull(retained)
            check(boundIndex == (if (fromA) 0 else 2) && target == 2)
            check(bound === expected && boundRevision == serial && open)
            val state = Sample()
            dispatch(name, popup = !fromA) {
                ui.runOnUiThread {
                    check(owner(state, focus = fromA)) { state.values() }
                    if (!fromA) check(!view.hasWindowFocus())
                    check(matches(state, document.value, session.value, documents.size)) { state.values() }
                    gate("$name on Main")
                    val result = callback()
                    keep("$name returned=$result")
                    gate("$name callback returned")
                    check(matches(state, document.value, session.value, documents.size)) { state.values() }
                }
            }
            retained = null
            bound = null
            menuAbsent()
        }

        private fun label() {
            val layer = expected.layers[target]
            val name = layer.name
            val heading = seed.section.title + " · " + name + " · " + layer.kind.label
            show("layer name", deck and hasTestTag("pro-layer-properties-target") and hasText(name))
            val footer = owned and hasAnyAncestor(hasTestTag("workspace-tools-bar")) and hasText(heading)
            val node = show("layer type", footer, scroll = false)
            val results = mutableListOf<TextLayoutResult>()
            call("footer layout") {
                node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { get ->
                    check(get(results)) { "No footer result" }
                }
            }
            check(results.size == 1) { "footer layouts expected=1 actual=" + results.size }
            val layout = results.single()
            check(layout.layoutInput.text.text == heading)
            check(layout.lineCount == 1) { "footer lines=" + layout.lineCount }
            check(!layout.isLineEllipsized(0)) { "Truncated target type" }
            check(layout.getLineStart(0) == 0 && layout.getLineEnd(0) == heading.length)
            val bounds = call("footer bounds") { node.fetchSemanticsNode().boundsInRoot }
            check(layout.getLineLeft(0) >= 0 && layout.getLineRight(0) <= bounds.width &&
                layout.getLineTop(0) >= 0 && layout.getLineBottom(0) <= bounds.height) {
                "Footer line outside displayed bounds $bounds"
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

        private fun progress(node: SemanticsNodeInteraction, sample: Sample? = null): Float {
            fun record(safe: String) {
                if (sample == null) directThumb = "$stage $safe" else sample.detail = safe
            }
            record("thumb expected=0..1 actual=pending")
            val config = node.fetchSemanticsNode().config
            val info = SemanticsProperties.ProgressBarRangeInfo
            val description = SemanticsProperties.StateDescription
            record("thumb expected=0..1 actual=" + if (info in config) "reading" else "missing")
            val range = config[info]
            val domain = range.range
            val current = range.current
            val measured = "domain expected=0..1 actual=" + domain.start + ".." + domain.endInclusive +
                " value=$current"
            record(measured)
            check(domain == 0f..1f) { measured }
            check(current.isFinite() && current in 0f..1f) { measured }
            val percent = (current * 100).roundToInt().toString() + "%"
            val wanted = "$measured percentage expected=$percent actual="
            record(wanted + if (description in config) "reading" else "missing")
            val actual = config[description]
            val safe = percentToken(actual)
            record(wanted + safe)
            check(actual == percent) { wanted + safe }
            return current
        }

        private fun policy(leaf: Boolean, group: Boolean) {
            lockEvidence = "pending at $scenario write=$serial leaf=$leaf parent=$group"
            val editable = !leaf && !group
            val cause = if (group) "group" else if (leaf) "leaf" else "none"
            val tree = checkNotNull(expected.layerTree)
            check((tree.node(bid) as ProLayerNode.Layer).locked == leaf)
            check((tree.node(gid) as ProLayerNode.Group).locked == group)
            check(tree.canChangeLock(bid) == !group && tree.canEdit(bid) == editable)
            settled("current B before $cause")
            check(target == 2 && open)
            label()
            val modeNode = show("B mode", mode)
            val modeEnabled = call("B mode flags") {
                !modeNode.fetchSemanticsNode().config.contains(SemanticsProperties.Disabled)
            }
            val pct = (expected.layers[2].opacity * 100).roundToInt()
            show("B percentage", deck and hasText("Layer opacity · $pct%"))
            val knob = show("B opacity", slider)
            val sliderEnabled = call("B opacity flags") {
                !knob.fetchSemanticsNode().config.contains(SemanticsProperties.Disabled)
            }
            val range = call("B range") { progress(knob) }
            check(range == expected.layers[2].opacity) { "opacity expected=" + expected.layers[2].opacity + " actual=$range" }
            val details = call("deck explanations") {
                ui.onAllNodes(deck, useUnmergedTree = true).fetchSemanticsNodes().flatMap { node ->
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
                }
            }
            val reasons = details.filter { "lock" in it.lowercase() }
            val busy = details.any { "operation" in it.lowercase() || "busy" in it.lowercase() ||
                "unavailable" in it.lowercase() }
            val reason = when (reasons.singleOrNull()?.trim()?.removeSuffix(".")) {
                "Locked by group" -> "group"
                "This layer is locked" -> "leaf"
                else -> if (reasons.isEmpty()) "none" else "ambiguous"
            }
            settled("B after policy $cause")
            lockEvidence = "B serial=$serial want=$editable/$cause actualMode=$modeEnabled " +
                "actualOpacity=$sliderEnabled reason=$reason busy=$busy"
            keep(lockEvidence)
            check(modeEnabled == editable && sliderEnabled == editable && reason == cause && !busy) { lockEvidence }
            if (!editable) {
                show("lock explanation", deck and hasText(reasons.single()))
                modeNode.assertIsNotEnabled()
                knob.assertIsNotEnabled()
            } else {
                modeNode.assertIsEnabled()
                knob.assertIsEnabled()
            }
            menuAbsent()
            settled("policy $cause")
        }

        private fun openPanel() {
            railButton("open properties", properties, leaf = false, enabled = true, press = true)
            open = true
            settled("open Layer properties")
            call("observe open panel") { ui.runOnUiThread { trackPanel = true } }
            label()
            menuAbsent()
        }

        private fun list(leaf: Boolean, group: Boolean) {
            if (open) {
                call("return to list") { ui.runOnUiThread { trackPanel = false } }
                touch("layer list", show("list", deck and hasText("Layer list")))
                open = false
                settled("list returned")
            }
            val bRow = deck and hasTestTag("pro-layer-2") and hasText("B")
            val summary = "Shape · Normal · 50%" + when {
                group -> " · Locked by group"
                leaf -> " · Locked"
                else -> ""
            }
            show("selected B", bRow and hasText(summary)).assertIsSelected().assertIsEnabled()
            val lockText = if (leaf) "Unlock layer" else "Lock layer"
            railButton("leaf permission", deck and hasTestTag("pro-layer-lock") and hasText(lockText),
                leaf = true, enabled = !group, press = false)
            railButton("entry permission", properties, leaf = false, enabled = !group && !leaf, press = false)
            settled("B list actions")
        }

        // This is a software view sample in the measured root, not a presented-frame receipt.
        private fun color(upper: Int, lower: Int, amount: Float, multiply: Boolean): Int {
            val coverage = (255 * amount).roundToInt() / 255.0
            fun channel(s: Int, d: Int) = ((1.0 - coverage) * d +
                coverage * (if (multiply) s * d / 255.0 else s.toDouble())).roundToInt()
            return Color.rgb(channel(Color.red(upper), Color.red(lower)),
                channel(Color.green(upper), Color.green(lower)), channel(Color.blue(upper), Color.blue(lower)))
        }

        private fun canvasBox(): Rect {
            val node = show("canvas", board, scroll = false)
            return call("canvas full size") {
                val n = node.fetchSemanticsNode()
                check(n.config[ProViewportSemanticsKey] == ProViewport())
                check(n.config[SemanticsProperties.ContentDescription] == listOf("Pro editable composition"))
                val measured = n.boundsInRoot
                check(measured.width > 64 && measured.height > 64)
                check((measured.topLeft - n.positionInRoot).getDistance() <= 1f)
                check(abs(measured.width - n.size.width) <= 1 && abs(measured.height - n.size.height) <= 1)
                measured
            }
        }

        private fun preview(label: String, value: Float = expected.layers[2].opacity,
                            blend: ProBlend = expected.layers[2].blend, opacityA: Float = .75f) {
            val area = canvasBox()
            val side = minOf(area.width, area.height)
            val checkB = color(Color.rgb(204, 80, 144), Color.rgb(96, 160, 64), value, blend == ProBlend.MULTIPLY)
            val checkA = color(Color.rgb(32, 128, 224), Color.BLACK, opacityA, false)
            val x = area.center.x.toInt()
            val y = area.center.y.toInt()
            val left = (area.center.x - .33f * side).toInt()
            check(left > 1 && x > left && y > 1)
            val strip = Bitmap.createBitmap(x - left + 1, 1, Bitmap.Config.ARGB_8888)
            try {
                settle("$label pixels") { p ->
                    p.read("sample Main") {
                        ui.runOnUiThread {
                            if (!owner(p) || !matches(p, document.value, session.value, documents.size))
                                return@runOnUiThread false
                            val width = view.width
                            p.detail = "A=$checkA B=$checkB maxDelta=3 requiredX>$x actualWidth=$width"
                            check(x < width) { p.detail }
                            val height = view.height
                            p.detail += " requiredY>$y actualHeight=$height"
                            check(y < height) { p.detail }
                            strip.eraseColor(Color.TRANSPARENT)
                            p.read("software draw") {
                                val canvas = Canvas(strip)
                                canvas.translate(-left.toFloat(), -y.toFloat())
                                view.draw(canvas)
                            }
                            val observedA = p.read("A") { strip.getPixel(0, 0) }
                            p.detail += " sampledA=$observedA"
                            val observedB = p.read("B") { strip.getPixel(x - left, 0) }
                            p.detail += " sampledB=$observedB"
                            fun near(role: String, want: Int, actual: Int): Boolean {
                                val delta = maxOf(abs(Color.red(actual) - Color.red(want)),
                                    abs(Color.green(actual) - Color.green(want)), abs(Color.blue(actual) - Color.blue(want)))
                                p.detail += " $role.maxDelta=$delta"
                                return p.eq("$role alpha", 255, Color.alpha(actual)) &&
                                    p.eq("$role RGB maxDelta<=3 expected=$want actual=$actual", true, delta <= 3)
                            }
                            near("B", checkB, observedB) && near("A", checkA, observedA)
                        }
                    }
                }
                check(canvasBox() == area) { "Canvas moved across preview" }
            } catch (t: ComposeTimeoutException) {
                fail(t, "preview ComposeTimeout $stage")
            } catch (t: Throwable) {
                fail(t)
            } finally {
                attempt("recycle private sample") { strip.recycle() }
            }
        }

        private fun prepareHistory() {
            // Seed both stacks by actual settled controls, with A as the only target.
            choose(ProBlend.SCREEN)
            choose(ProBlend.MULTIPLY)
            header(true)
            check(history.undo.size == 1 && history.redo.size == 1)
            check(expected.layers[0] == a && expected.layers[2] === b)
        }

        private fun pendingDeparture() {
            // The painted, interactive surface is the prompt. The deck beneath it is semantics only.
            // This distinguishes the pending-departure guard, without inferring the busy flag.
            val title = hasAnyAncestor(isDialog()) and hasText("Unsaved Pro changes")
            val cancel = hasAnyAncestor(isDialog()) and hasText("Cancel")
            val newCanvas = hasTestTag("workspace-command-new") and hasText("New Canvas")
            val reason = "Finish the current operation to change this layer."
            val changed = expected
            check(changed.layers[2] == b.copy(blend = ProBlend.MULTIPLY))
            check(changed.layers[2] != initial.layers[2] && serial == 4)
            settled("dirty B before New Canvas")
            call("verify dirty B") {
                ui.runOnUiThread {
                    check(document.value === changed && session.value.isDirty(changed))
                }
            }
            touch("Options", show("Options", owned and hasTestTag("workspace-options"), scroll = false))
            touch("New Canvas", show("New Canvas", newCanvas, popup = true), popup = true)

            fun inspect(where: String) {
                settle("departure $where") { p ->
                    p.eq("dialog", 1, p.read("dialogs") { ui.onAllNodes(isDialog()).fetchSemanticsNodes().size }) &&
                        p.eq("prompt", 1, p.read("title") { ui.onAllNodes(title).fetchSemanticsNodes().size }) &&
                        p.eq("Options item", 0, p.read("menu") { ui.onAllNodes(newCanvas).fetchSemanticsNodes().size }) &&
                        p.read("underlying B") {
                            ui.runOnUiThread {
                                val d = document.value
                                val s = session.value
                                owner(p, focus = false) && p.eq("base window focused", false, view.hasWindowFocus()) &&
                                    matches(p, d, s, documents.size) && p.eq("dirty", true, s.isDirty(d))
                            }
                        }
                }
                call("dialog $where") {
                    ui.onNode(title).assertIsDisplayed()
                    ui.onNode(cancel).assertIsDisplayed().assertIsEnabled()
                }
                call("underlying deck $where") {
                    // Inspect a single returned deck collection. Do not claim foreground visibility.
                    val nodes = ui.onAllNodes(deck).fetchSemanticsNodes()
                    val modes = nodes.filter { mode.matches(it) }
                    val thumbs = nodes.filter { slider.matches(it) }
                    val targets = nodes.count {
                        hasTestTag("pro-layer-properties-target").matches(it) && hasText("B").matches(it)
                    }
                    val reasonCount = nodes.count { hasText(reason).matches(it) }
                    val locks = nodes.count { hasText("lock", substring = true, ignoreCase = true).matches(it) }
                    val p = Sample()
                    check(p.eq("B names", 1, targets) && p.eq("mode nodes", 1, modes.size) &&
                        p.eq("slider nodes", 1, thumbs.size) &&
                        p.eq("operation reason", 1, reasonCount) && p.eq("lock labels", 0, locks)) { p.values() }
                    val modeConfig = modes.single().config
                    val thumb = thumbs.single().config
                    val observed = thumb.getOrNull(SemanticsProperties.ProgressBarRangeInfo)
                    val domain = observed?.range
                    val value = observed?.current
                    val percentage = percentToken(thumb.getOrNull(SemanticsProperties.StateDescription))
                    val values = "range=" + (if (domain == null) "missing" else "${domain.start}..${domain.endInclusive}") +
                        " current=" + (value ?: "missing") + " percent=" + percentage
                    directThumb = "$stage B expected range=0.0..1.0 current=0.5 percent=50% actual $values"
                    check(p.eq("mode disabled", true, SemanticsProperties.Disabled in modeConfig) &&
                        p.eq("slider disabled", true, SemanticsProperties.Disabled in thumb) &&
                        p.eq("B domain", 0f..1f, domain ?: "missing") &&
                        p.eq("B current", .5f, value ?: "missing") &&
                        p.eq("B percentage", "50%", percentage)) {
                        p.values()
                    }
                    keep("pending guard $where B under dialog, operation reason and disabled pair")
                }
            }

            inspect("before retained input")
            challenge(fromA = false)
            inspect("after retained input")
            touch("departure Cancel", ui.onNode(cancel), popup = true)
            settled("B after Cancel")
            call("dialog dismissed") { check(ui.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()) }
            policy(false, false)
            preview("reacquired Multiply after Cancel")
            check(expected === changed)
        }

        // The enabled Undo here is a semantic action while the A pointer is still down.
        // Its actual result must be cancellation of A's preview with both history sides intact.
        private fun interruptA(knob: SemanticsNodeInteraction) {
            check(target == 0 && open && history.undo.size == 1 && history.redo.size == 1)
            val before = expected
            val left = measure(knob)
            val full = left.semantic
            val input = left.input
            val y = input.center.y
            fun point(fraction: Float): Offset {
                val p = Offset(input.left + fraction * input.width, y)
                check(input.contains(p) && full.contains(p))
                return p - full.topLeft
            }
            val start = point(.75f)
            val mid = point(.5f)
            val finish = point(.25f)
            settled("A before draft")
            preview("A before draft")
            dispatch("A opacity down") {
                knob.performTouchInput {
                    gate("A down")
                    contact = knob
                    down(start)
                    moveTo(mid, delayMillis = 180)
                    moveTo(finish, delayMillis = 180)
                }
            }
            var held = Float.NaN
            settle("unfinished A") { p ->
                val value = p.read("held A") { progress(knob, p) }
                held = value
                p.eq("A interval .18..32 observed=$value", true, value in 0.18f..0.32f)
            }
            check(left == measure(knob))
            settled("A held with both stacks")
            preview("A changed only in preview", opacityA = held)
            check(call("A stable draft") { progress(knob) } == held)
            val action = owned and hasAnyAncestor(hasTestTag("workspace-header")) and hasContentDescription("Undo")
            val undo = show("Undo while A down", action, scroll = false)
            call("Undo eligible") { undo.assertIsEnabled() }
            var accepted = false
            dispatch("Undo while A held") {
                undo.performSemanticsAction(SemanticsActions.OnClick) { click ->
                    gate("activate Undo while held")
                    accepted = click()
                }
            }
            check(accepted) { "Undo action while A held did not report acceptance" }
            fun restored(phase: String) {
                settle("A restored $phase") { p ->
                    val value = p.read("restored A") { progress(knob, p) }
                    p.eq("A opacity", .75f, value)
                }
                check(left == measure(knob))
                settled("unchanged checkpoints $phase")
                preview("A original $phase")
                check(expected === before && serial == 3 && history.undo.size == 1 && history.redo.size == 1)
            }
            restored("before up")
            dispatch("late A release") {
                knob.performTouchInput {
                    gate("late A up")
                    up()
                }
                contact = null
            }
            restored("after up")
        }

        private fun retarget(withHistory: Boolean) {
            settled("initial A")
            show("selected A", deck and hasTestTag("pro-layer-0") and hasText("A")).assertIsSelected()
            openPanel()
            if (withHistory) {
                prepareHistory()
                if (scenario == "mode") {
                    // Same revision and document from here through the B hold.
                    choose(ProBlend.SCREEN, retain = ProBlend.MULTIPLY)
                }
            }
            show("A mode", mode).assertIsEnabled()
            val knob = show("A opacity", slider).assertIsEnabled()
            check(call("A readout") { progress(knob) } == .75f)
            if (scenario == "opacity") interruptA(knob)
            preview("before hold")
            menuAbsent()
            val area = canvasBox()
            val tap = show("B hold target", board, scroll = false)
            settled("A before hold")
            dispatch("stationary canvas B") {
                tap.performTouchInput {
                    gate("stationary hold")
                    contact = tap
                    longClick(center)
                }
                contact = null
            }
            target = 2
            settled("live selection B")
            check(area == canvasBox())
            call("pin selection") {
                ui.runOnUiThread {
                    trackB = true
                    val s = session.value
                    val retained = s.settledContext?.target
                    keep("retained A=" + (retained == NativeProViewTarget.Leaf(aid)) + " live B=" +
                        (s.selectedLayer == 2 && document.value.layers[s.selectedLayer] === b))
                }
            }
            preview("B after hold")
        }

        private fun measure(knob: SemanticsNodeInteraction): Track = call("measure slider") {
            val n = knob.fetchSemanticsNode()
            fun full(label: String, origin: Offset, width: Int, height: Int, box: Rect) {
                check(width > 2 && height > 2 && (origin - box.topLeft).getDistance() <= 1f &&
                    abs(box.width - width) <= 1f && abs(box.height - height) <= 1f) {
                    "$label origin=$origin w=$width h=$height visible=$box"
                }
            }
            val visible = n.boundsInRoot
            full("semantic", n.positionInRoot, n.size.width, n.size.height, visible)
            val inner = n.layoutInfo.coordinates
            check(inner.isAttached)
            val box = inner.boundsInRoot()
            full("input", inner.positionInRoot(), inner.size.width, inner.size.height, box)
            check(box.width > 240f && box.height > 16f)
            Track(visible, box)
        }

        private fun drag(allowed: Boolean) {
            val knob = show("B drag", slider)
            if (allowed) knob.assertIsEnabled() else knob.assertIsNotEnabled()
            val track = measure(knob)
            val full = track.semantic
            val inner = track.input
            val start = inner.center
            val midway = Offset(inner.left + .375f * inner.width, start.y)
            val finish = Offset(inner.left + .25f * inner.width, start.y)
            for (point in listOf(start, midway, finish)) check(full.contains(point) && inner.contains(point))
            check(call("initial range") { progress(knob) } == .5f)
            settled("before drag")
            dispatch("B drag held") {
                knob.performTouchInput {
                    gate("slider down")
                    contact = knob
                    down(start - full.topLeft)
                    moveTo(midway - full.topLeft, delayMillis = 180)
                    moveTo(finish - full.topLeft, delayMillis = 180)
                }
            }
            var held = Float.NaN
            settle("held B range") { p ->
                val v = p.read("thumb") { progress(knob, p) }
                held = v
                if (allowed) p.eq("range .18..32 observed=$v", true, v in 0.18f..0.32f)
                else p.eq("refused range", .5f, v)
            }
            check(track == measure(knob))
            settled("held document unchanged")
            preview("held preview", held)
            check(track == measure(knob))
            check(call("stable thumb") { progress(knob) } == held)
            dispatch("release B") {
                knob.performTouchInput {
                    gate("slider up")
                    up()
                }
                contact = null
            }
            if (allowed) {
                val next = expected.copy(layers = expected.layers.take(2) + b.copy(opacity = held))
                acceptEdit(next, published("B opacity"))
                check(history.redo.isEmpty())
                check(expected.layers[0] === next.layers[0])
                policy(false, false)
                preview("committed B", held)
            } else {
                settled("after refused drag")
                preview("no observed draft")
            }
        }

        private fun refuseInput(leaf: Boolean, group: Boolean) {
            policy(leaf, group)
            touch("disabled mode", show("disabled mode", mode), enabled = false)
            menuAbsent()
            settled("rejected mode")
            drag(false)
            policy(leaf, group)
        }

        private fun lockCase(leaf: Boolean, group: Boolean) {
            retarget(false)
            guards(retainedA = true)
            refuseInput(leaf, group)
            list(leaf, group)
            if (group) {
                call("allow explicit group selection") { ui.runOnUiThread { trackB = false } }
                val parentRow = deck and hasTestTag("pro-group-$gid")
                touch("select group", show("group", parentRow))
                show("selected group", parentRow).assertIsSelected()
                touch("unlock group", show("unlock group", deck and hasTestTag("pro-group-lock") and
                    hasText("Unlock group")))
                acceptEdit(expected.copy(layerTree = layout(leaf, false)), published("group unlock"))
                touch("reselect B", show("leaf", deck and hasTestTag("pro-layer-2")))
                settled("B after group unlock")
                list(leaf, false)
                if (!leaf) {
                    openPanel()
                    policy(false, false)
                }
            }
        }

        private fun sameB() {
            settled("initial locked B")
            list(true, false)
            railButton("unlock", deck and hasTestTag("pro-layer-lock") and hasText("Unlock layer"),
                leaf = true, enabled = true, press = true)
            acceptEdit(initial.copy(layerTree = layout(false, false)), published("unlock tree only"))
            check(history.undo.size == 1 && history.redo.isEmpty())
            val unlocked = expected
            list(false, false)
            openPanel()
            policy(false, false)
            preview("B unlocked")
            val held = captureOpener(unlocked)
            allowedWrites = 2
            header(true)
            check(expected === initial && expected.layers[2] === b)
            check(history.undo.isEmpty() && history.redo.single().document === unlocked)
            guards(retainedA = false)
            refuseInput(true, false)
            check(serial == 2)
            challengeOpener(held)
            header(false, probeRedo = true)
            check(expected === unlocked && expected.layers[2] === b)
            check(history.undo.single().document === initial && history.redo.isEmpty())
            policy(false, false)
            preview("B redo")
            check(serial == 3)
            overlay("r3 before fresh open")
            choose(ProBlend.NORMAL, fresh = true)
            overlay("r3 after reselect")
            settled("r3 fresh menu dismissed")
            check(serial == 3 && expected === unlocked && expected.layers[2] === b)
            check(history.undo.single().document === initial && history.redo.isEmpty())
        }

        private fun editCase(changeMode: Boolean) {
            retarget(true)
            policy(false, false)
            guards(retainedA = false)
            val start = expected
            if (changeMode) {
                check(expected.layers[0].blend == ProBlend.SCREEN && expected.layers[2].blend == ProBlend.NORMAL)
                challenge(fromA = true)
                settled("A action refused on B")
                policy(false, false)
                preview("A action left B unchanged")
                choose(ProBlend.MULTIPLY)
                check(expected.layers[2] == b.copy(blend = ProBlend.MULTIPLY))
                policy(false, false)
                preview("Multiply")
                choose(ProBlend.MULTIPLY, retain = ProBlend.SCREEN)
                preview("no-op")
                pendingDeparture()
            } else drag(true)
            check(serial == 4 && history.undo.size == 2 && history.redo.isEmpty())
            val edited = expected
            header(true)
            check(expected === start)
            policy(false, false)
            preview("B undone")
            header(false)
            check(expected === edited)
            policy(false, false)
            preview("B redone")
        }

        private fun guards(retainedA: Boolean) {
            // Counterfactuals use copies only. No synthetic state is published back to the workspace.
            call("binding controls") {
                ui.runOnUiThread {
                    val d = document.value
                    val s = session.value
                    check(matches(Sample(), d, s, documents.size))
                    check(s.isCheckpointReadyFor(d))
                    val wrong = s.copy(selectedLayer = 0)
                    check(wrong.isCheckpointReadyFor(d))
                    check(!matches(Sample(), d, wrong, documents.size))
                    check(!matches(Sample(), d, s.copy(ownerId = "other"), documents.size))
                    val twin = d.copy(layers = d.layers.take(2) + d.layers[2].copy())
                    check(twin == d && twin !== d && twin.layers[2] !== d.layers[2])
                    check(!matches(Sample(), twin, s, documents.size))
                    if (s.history != ProHistory()) {
                        val empty = s.copy(history = ProHistory())
                        check(empty.isCheckpointReadyFor(d))
                        check(!matches(Sample(), d, empty, documents.size))
                    }
                    if (retainedA) {
                        check(s.settledContext?.target == NativeProViewTarget.Leaf(aid))
                        check(s.settledContextDocument === d)
                        check(s.selectedLayer == 2 && d.layers[2] === b)
                    }
                }
            }
        }

        private fun close() {
            retirement = "draining $scenario"
            attempt("drain start") { gate(retirement, drain = true) }
            contact?.let { node ->
                attempt("cancel outstanding input") {
                    gate("cancel input", drain = true)
                    node.performTouchInput { cancel() }
                    contact = null
                    gate("cancel input returned", drain = true)
                }
            }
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
                val same = scenario == "same B"
                val healthy = scenario == "mode" || scenario == "opacity"
                val direct = same || scenario == "leaf" || scenario == "both"
                val group = scenario == "parent" || scenario == "both"
                val firstA = if (healthy) a.copy(blend = ProBlend.NORMAL) else a
                initial = ProDocument(listOf(firstA, plate, b), background = ProBackground.BLACK,
                    canvasSize = ProPixelSize(256, 256), layerTree = layout(direct, group))
                check(ProMath.valid(initial))
                target = if (same) 2 else 0
                seed = ProWorkspaceSession(documentEstablished = true, selectedLayer = target,
                    resetDocument = initial, entryDocument = initial)
                document.value = initial
                session.value = seed
                expected = initial
                trackB = same
                pinB = !healthy
                mount()
                when {
                    same -> sameB()
                    healthy -> editCase(scenario == "mode")
                    else -> lockCase(direct, group)
                }
                settled("$scenario final owner")
                check(retained == null && bound == null)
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
    fun sameLayerBRelocksOnUndoAndUnlocksOnRedo() {
        check(Thread.currentThread() === driver && Looper.myLooper() !== Looper.getMainLooper())
        for (name in listOf("same B")) {
            gate("begin $name")
            body = name
            lockEvidence = "$name policy not yet observed"
            window = null
            directThumb = "no direct read"
            val instance = Scene(name)
            scenes.add(instance)
            instance.runCase()
            gate("returned $name")
        }
        body = "all closed"
        complete = true
        gate("method return")
    }
}
