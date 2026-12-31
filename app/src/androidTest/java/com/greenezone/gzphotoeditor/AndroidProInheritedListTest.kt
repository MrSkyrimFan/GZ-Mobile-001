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
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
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

/** A closed list starts on B. Group selection can keep the very same numeric layer. */
@RunWith(AndroidJUnit4::class)
class AndroidProInheritedListTest {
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
    @Volatile private var receipt = "no input"
    private var body = "not entered"
    private var handback = "not returned"
    private val tail = java.util.ArrayDeque<String>()

    private fun now() = SystemClock.elapsedRealtime()

    private fun keep(line: String) {
        if (tail.size == 24) tail.removeFirst()
        tail.addLast(line)
    }

    @Synchronized private fun rememberFailure(error: Throwable, where: String) {
        if (driver.isInterrupted) restore = true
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
        if (driver.isInterrupted || thread.isInterrupted) {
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
        val limit = minOf(end, now() + 10_000L)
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

        fun <T> operand(name: String, action: () -> T): T = try {
            read(name, action)
        } catch (t: ComposeTimeoutException) {
            reading = "$name ComposeTimeout"
            throw t
        } catch (t: Throwable) {
            reading = "$name threw"
            throw t
        }

        fun clause(name: String, action: () -> Boolean) = eq(name, true, operand(name, action))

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
            pause(minOf(20L, w.deadline - before))
            gate("$name after sleep", w.deadline)
        }
    }

    private fun pause(duration: Long) {
        try {
            Thread.sleep(duration)
        } catch (interrupted: InterruptedException) {
            if (Thread.currentThread() === driver) restore = true
            throw interrupted
        }
    }

    private enum class Aim { ROW_B, ROW_PAIR, UNLOCK, LEAF, PROPERTIES, HEADING, MODE, OPACITY }
    private class Touch(val name: String, val aim: Aim, val original: SemanticsNode,
                        val point: Offset, val until: Long, val inspect: () -> Unit) {
        var id: PointerId? = null
        var pressed = false
        var released = false
    }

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
    private var selectedMethod: String? = null
    private val outer = TestRule { base, description ->
        object : Statement() {
            override fun evaluate() {
                driver = Thread.currentThread()
                end = now() + 90_000L
                try {
                    attempt("rule") {
                        gate("rule entry")
                        selectedMethod = description.methodName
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
                            "handback=$handback wait=$window receipt=$receipt recent=" + tail.joinToString(" | ") +
                            " completeOperands=" + (window?.current?.values() ?: "-") + " rail=$reveal"
                        // One frozen cause report, numbered parts. Never infer successful log delivery.
                        val parts = report.chunked(900)
                        for ((index, part) in parts.withIndex()) {
                            try {
                                Log.e("InheritedList", "first " + (index + 1) + "/" + parts.size + " " + part)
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
        @Volatile private var contact: Touch? = null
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
                    override fun getDataDir() = folder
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
        private var history = ProHistory()
        private val target = 2
        private var open = false
        private var pair = false
        @Volatile private var allowPanel = false
        @Volatile private var allowWrite = false
        private var observedContacts = 0
        private var panelObserved = false
        private val document = mutableStateOf(ProDocument(), referentialEqualityPolicy())
        private val session = mutableStateOf(ProWorkspaceSession())
        // W961 fixes the default session section at LAYERS.
        private val layersSection = session.value.section
        private var mountCount = 0
        private var disposeCount = 0

        private fun entry(d: ProDocument) = ProHistoryEntry(d, initial, target, seed.saveTarget)

        private fun callback(site: String, proof: Sample? = null, block: () -> Unit) {
            try {
                check(Looper.myLooper() === Looper.getMainLooper())
                block()
            } catch (t: Throwable) {
                val detail = if (proof == null || proof.reading == "entry") "" else " history=" + proof.reading
                rememberFailure(t, "$site during $stage$detail")
                throw t
            }
        }

        private fun checkHistory(p: Sample, held: ProHistory) {
            check(p.clause("Redo empty") { held.redo.isEmpty() })
            val count = p.operand("Undo count") { held.undo.size }
            val wanted = p.operand("document count") { documents.size }
            check(p.eq("Undo count", wanted, count))
            if (p.operand("publication present") { documents.isNotEmpty() }) {
                val prior = p.operand("single Undo") { held.undo.single() }
                check(p.clause("Undo entry value") { prior == entry(initial) } &&
                    p.clause("Undo document identity") { prior.document === initial } &&
                    p.clause("Undo reset identity") { prior.resetDocument === initial })
            }
            p.reading = "entry"
        }

        // Passive root observation. Never consume input or equate Initial with
        // a private click callback, hit test priority or continuous ownership.
        private fun Modifier.observeInput() = pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val touch = contact ?: continue
                    if (fault != null) continue
                    try {
                        val c = event.changes.single()
                        receipt = touch.name + " event=" + event.type + " expected=" + touch.point +
                            " actual=" + c.position + " prior=" + c.previousPressed + " pressed=" + c.pressed
                        gate(touch.name + " surface", touch.until)
                        check(c.position == touch.point) { receipt }
                        touch.inspect()
                        when (event.type) {
                            PointerEventType.Press -> {
                                check(!touch.pressed && !touch.released && !c.previousPressed && c.pressed)
                                touch.pressed = true
                                touch.id = c.id
                            }
                            PointerEventType.Release -> {
                                check(touch.pressed && !touch.released && c.previousPressed && !c.pressed &&
                                    touch.id == c.id)
                                touch.released = true
                                observedContacts++
                                gate(touch.name + " release authority", touch.until)
                                if (touch.aim == Aim.UNLOCK) {
                                    check(pair && serial == 0 && observedContacts == 4)
                                    allowWrite = true
                                } else if (touch.aim == Aim.PROPERTIES && serial == 1) {
                                    check(!pair && observedContacts == 6)
                                    allowPanel = true
                                }
                            }
                            else -> error("Unexpected event $receipt")
                        }
                        gate(touch.name + " surface returned", touch.until)
                    } catch (t: ComposeTimeoutException) {
                        rememberFailure(t, "surface ComposeTimeout $receipt")
                    } catch (t: Throwable) {
                        rememberFailure(t, "surface $receipt")
                    }
                }
            }
        }

        private fun mount() {
            activity = call("activity") { ui.activity }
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
                                    Box(Modifier.fillMaxSize().testTag(rootTag).observeInput(), propagateMinConstraints = true) {
                                        ProWorkspaceScreenContent(
                                            document = document.value,
                                            session = session.value,
                                            onDocument = { next ->
                                                callback("publish") {
                                                    check(attached.get() && !disposed.get())
                                                    documents.add(next)
                                                    check(allowWrite && documents.size == 1) {
                                                        "unexpected arrival #${documents.size} allowed=$allowWrite"
                                                    }
                                                    check(next == initial.copy(layerTree = layout(false, false)))
                                                    check(next.layers[0] === a && next.layers[1] === plate &&
                                                        next.layers[2] === b)
                                                    allowWrite = false
                                                    document.value = next
                                                }
                                            },
                                            onSession = { next ->
                                                val proof = Sample()
                                                callback("session", proof) {
                                                    check(next.ownerId == seed.ownerId && next.saveTarget == seed.saveTarget)
                                                    check(next.selectedLayer == 2) { "selected=${next.selectedLayer}" }
                                                    check(!next.layerPropertiesOpen || allowPanel) { "early properties" }
                                                    check(!panelObserved || next.layerPropertiesOpen) { "panel closed" }
                                                    if (next.layerPropertiesOpen) panelObserved = true
                                                    check(next.resetDocument === initial && next.entryDocument === initial)
                                                    check(next.sourceRevision == seed.sourceRevision)
                                                    check(next.section == layersSection && next.panelExpanded &&
                                                        next.chromeVisible && next.viewport == ProViewport())
                                                    check(next.contentRevision == documents.size.toLong()) {
                                                        "revision wanted=${documents.size} actual=${next.contentRevision}"
                                                    }
                                                    val held = next.history
                                                    checkHistory(proof, held)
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

        private fun owner(p: Sample): Boolean =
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
                p.eq("focus", true, view.hasWindowFocus())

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
                p.eq("entry", true, s.entryDocument === initial) &&
                p.eq("all layer references", true, d.layers.size == 3 &&
                    d.layers[0] === a && d.layers[1] === plate && d.layers[2] === b) &&
                p.eq("undo", history.undo.size, s.history.undo.size) && p.eq("redo", history.redo.size, s.history.redo.size) &&
                p.eq("stack values", true, s.history == history) &&
                p.eq("stack objects", true, (s.history.undo + s.history.redo).zip(history.undo + history.redo)
                    .all { (observed, saved) -> observed.document === saved.document &&
                        observed.resetDocument === saved.resetDocument }) &&
                p.eq("tree", true, d.layerTree == expected.layerTree) &&
                p.eq("composed", true, s.isCheckpointReadyFor(d))
        }

        private val owned get() = hasAnyAncestor(hasTestTag(rootTag))
        private val deck get() = owned and hasAnyAncestor(hasTestTag("pro-active-deck"))
        private val slider get() = deck and hasTestTag("pro-layer-opacity")
        private val layerB get() = deck and hasTestTag("pro-layer-2")
        private val parentRow get() = deck and hasTestTag("pro-group-$gid")
        private val leafLock get() = deck and hasTestTag("pro-layer-lock")
        private val groupLock get() = deck and hasTestTag("pro-group-lock")
        private val heading get() = deck and hasTestTag("pro-layer-properties-target")
        private val mode get() = deck and hasText("Blend mode: Normal")
        private val properties get() = deck and hasText("Layer properties")
        private val root get() = hasTestTag(rootTag)
        private val columnMatch get() = owned and hasTestTag("pro-active-deck")
        private val anyNode = SemanticsMatcher("all represented roots and nodes") { true }
        private fun same(a: SemanticsNode, b: SemanticsNode) =
            a.id == b.id && a.layoutInfo === b.layoutInfo && a.root === b.root
        private fun placed(n: SemanticsNode) = n.layoutInfo.coordinates.isAttached && n.layoutInfo.isPlaced

        private fun children(rootNode: SemanticsNode): List<SemanticsNode> {
            val all = rootNode.children.toMutableList()
            var i = 0
            while (i < all.size) {
                check(all.size <= 2048) { "Unexpected semantics population" }
                all.addAll(all[i++].children)
            }
            return all
        }

        private fun overlay(n: SemanticsNode) = isPopup().matches(n) || isDialog().matches(n) ||
            hasTestTag("pro-blend-menu").matches(n)

        private fun hosted(n: SemanticsNode): Boolean {
            val child = n.root as? android.view.View ?: return false
            return view.childCount == 1 && view.getChildAt(0) === child && child.parent === view &&
                child.isAttachedToWindow && child.isShown && child.hasWindowFocus() &&
                token != null && token === child.windowToken
        }

        // Only the joint sample reports individual hosted and placed operands.
        private fun jointHierarchy(p: Sample, n: SemanticsNode): Boolean {
            val child = p.operand("scene root View") { n.root as? android.view.View }
                ?: return p.eq("scene View present", true, false)
            return p.eq("scene host child count", 1, p.operand("scene host child count") { view.childCount }) &&
                p.clause("scene child at zero") { view.getChildAt(0) === child } &&
                p.clause("scene parent") { child.parent === view } &&
                p.clause("scene child attached") { child.isAttachedToWindow } &&
                p.clause("scene child shown") { child.isShown } &&
                p.clause("scene child focus") { child.hasWindowFocus() } &&
                p.clause("scene token present") { token != null } &&
                p.clause("scene child token") { token === child.windowToken } &&
                p.clause("scene coordinates attached") { n.layoutInfo.coordinates.isAttached } &&
                p.clause("scene layout placed") { n.layoutInfo.isPlaced }
        }

        // A single fresh merged inventory must corroborate the session. In particular
        // selectedLayer == 2 cannot distinguish the Pair surface from B.
        private fun surface(p: Sample, nodes: List<SemanticsNode>): Boolean {
            fun hits(m: SemanticsMatcher) = nodes.filter { m.matches(it) }
            val c = hits(columnMatch)
            val bRows = hits(layerB)
            val groups = hits(parentRow)
            val list = hits(deck and hasTestTag("pro-layer-list"))
            val title = hits(heading)
            val back = hits(deck and hasText("Layer list"))
            val opacity = hits(slider)
            val leaf = hits(leafLock)
            val edit = hits(properties)
            val group = hits(groupLock)
            val select = SemanticsProperties.Selected
            fun selected(rows: List<SemanticsNode>) = rows.singleOrNull()?.config?.getOrNull(select)
            val currentB = selected(bRows)
            val currentPair = selected(groups)
            val panel = session.value.layerPropertiesOpen
            lockEvidence = "wantedPanel=$open panel=$panel list=${list.size} title=${title.size} " +
                "back=${back.size} opacity=${opacity.size} B=${bRows.size}/$currentB " +
                "Pair=${groups.size}/$currentPair wantPair=$pair lock=${leaf.size} " +
                "properties=${edit.size} groupLock=${group.size} writes=$serial/${documents.size}"
            p.detail = lockEvidence
            fun flag(n: SemanticsNode, key: String, enabled: Boolean, click: Boolean = true): Boolean {
                val available = SemanticsProperties.Disabled !in n.config
                val callable = n.config.getOrNull(SemanticsActions.OnClick)?.action != null
                p.detail += " $key=$enabled/$available callable=$callable"
                return p.eq("$key enabled", enabled, available) &&
                    (!click || !enabled || p.eq("$key callable", true, callable))
            }
            val listCount = if (open) 0 else 1
            val panelCount = 1 - listCount
            if (!p.eq("deck", 1, c.size) ||
                !p.eq("list", listCount, list.size) || !p.eq("B rows", listCount, bRows.size) ||
                !p.eq("Pair rows", listCount, groups.size) || !p.eq("title", panelCount, title.size) ||
                !p.eq("back", panelCount, back.size) || !p.eq("slider", panelCount, opacity.size) ||
                !p.eq("leaf lock", if (pair) 0 else listCount, leaf.size) ||
                !p.eq("immediate entry", if (pair) 0 else listCount, edit.size) ||
                !p.eq("group lock", if (pair) 1 else 0, group.size) ||
                !p.eq("session panel", open, panel)) return false
            if (open) {
                val modes = hits(mode)
                val values = hits(deck and hasText("Layer opacity · 50%"))
                val reasons = nodes.filter { deck.matches(it) }.flatMap {
                    it.config.getOrNull(SemanticsProperties.Text).orEmpty()
                }.count { text ->
                    val s = text.text.lowercase()
                    "lock" in s || "operation" in s || "busy" in s || "unavailable" in s
                }
                val knob = opacity.single()
                val range = knob.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)
                val percent = knob.config.getOrNull(SemanticsProperties.StateDescription)
                val safePercent = when {
                    percent == null -> "absent"
                    percent.matches(Regex("[0-9]{1,3}%")) -> percent
                    else -> "other"
                }
                p.detail += " range=${range?.range} value=${range?.current} percent=$safePercent"
                return p.eq("B name", true, hasText("B").matches(title.single())) &&
                    p.eq("mode Normal", 1, modes.size) && p.eq("visible percentage label", 1, values.size) &&
                    p.eq("unavailable reasons", 0, reasons) && flag(modes.single(), "Normal", true) &&
                    flag(knob, "opacity", true, false) &&
                    p.eq("slider action", true, knob.config.getOrNull(SemanticsActions.SetProgress)?.action != null) &&
                    p.eq("slider range", 0f..1f, range?.range ?: "absent") &&
                    p.eq("slider value", .5f, range?.current ?: "absent") && p.eq("percent", "50%", safePercent)
            }
            val hierarchy = children(list.single())
            val radios = hierarchy.filter { it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton }
            val row = bRows.single()
            val selectedGroup = groups.single()
            val locked = serial == 0
            val summary = "Shape · Normal · 50%" + if (locked) " · Locked by group" else ""
            if (!p.eq("radio count", 4, radios.size) ||
                !p.eq("B radio", 1, radios.count { same(it, row) }) ||
                !p.eq("Pair radio", 1, radios.count { same(it, selectedGroup) }) ||
                !p.eq("selected count", 1, radios.count { it.config.getOrNull(select) == true }) ||
                !p.eq("B active", !pair, currentB ?: "absent") ||
                !p.eq("Pair active", pair, currentPair ?: "absent") ||
                !p.eq("Pair name", true, hasText("Pair").matches(selectedGroup)) ||
                !p.eq("B name", true, hasText("B").matches(row)) ||
                !p.eq("reason $summary", true, hasText(summary).matches(row)) ||
                !flag(row, "B", true) || !flag(selectedGroup, "Pair", true)) return false
            if (pair) {
                val caption = if (locked) "Unlock group" else "Lock group"
                val slot = hits(deck and hasTestTag("pro-selected-group"))
                return p.eq("selected group", 1, slot.size) &&
                    p.eq("Pair title", 1, children(slot.single()).count { hasText("Pair").matches(it) }) &&
                    p.eq(caption, true, hasText(caption).matches(group.single())) &&
                    p.eq("group receiver", true, hasAnyAncestor(hasTestTag("pro-selected-group")).matches(group.single())) &&
                    flag(group.single(), "group lock", true)
            }
            val add = hits(deck and hasText("+ Add layer"))
            val fit = hits(deck and hasText("Fit canvas"))
            val clips = hits(deck and hasTestTag("pro-layer-clip"))
            return p.eq("selected group", 0, hits(deck and hasTestTag("pro-selected-group")).size) &&
                p.eq("leaf caption", true, hasText("Lock layer").matches(leaf.single())) &&
                flag(leaf.single(), "Lock", !locked) && flag(edit.single(), "properties", !locked) &&
                p.eq("Add", 1, add.size) && flag(add.single(), "Add", true) &&
                p.eq("Fit", 1, fit.size) && flag(fit.single(), "Fit", true) &&
                p.eq("Clip", if (locked) 0 else 1, clips.size) &&
                (locked || (p.eq("Clip caption", true, hasText("Clip to layer below").matches(clips.single())) &&
                    flag(clips.single(), "Clip", true)))
        }

        private fun state(label: String, unchanged: Boolean = false) {
            settle(label) { p ->
                val inventory = p.read("root census") { ui.onAllNodes(anyNode).fetchSemanticsNodes() }
                p.read("joint sample") {
                    ui.runOnUiThread {
                        gate("$label current owner", checkNotNull(window).deadline)
                        if (!owner(p)) return@runOnUiThread false
                        val roots = inventory.filter { root.matches(it) }
                        if (!p.eq("scene", 1, roots.size)) return@runOnUiThread false
                        val scene = roots.single()
                        val current = p.read("live scene") { children(scene) }
                        val s = session.value
                        val doc = document.value
                        val total = documents.size
                        val surfaceOK = p.read("current controls") { surface(p, current) }
                        val modelOK = matches(p, doc, s, total)
                        val hierarchyOK = jointHierarchy(p, scene) &&
                            p.eq("other root", 0, inventory.count { it.root !== scene.root }) &&
                            p.eq("overlay", 0, inventory.count(::overlay) + current.count(::overlay))
                        if (unchanged) check(modelOK && surfaceOK && hierarchyOK) { p.values() }
                        check(total <= serial) { "writes wanted=$serial actual=$total" }
                        surfaceOK && modelOK && hierarchyOK &&
                            p.eq("pending", false, checkNotNull(engine).hasPendingWork) && owner(p)
                    }
                }
            }
            keep("$label $lockEvidence")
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

        // The two list rails are horizontal children of the scrolling deck.
        // The radios, group FlowRow and properties controls have only the outer axis.
        private fun land(
            label: String, aim: Aim, enabled: Boolean, press: Boolean = false
        ) {
            val match = when (aim) {
                Aim.LEAF -> leafLock
                Aim.PROPERTIES -> properties
                Aim.ROW_B -> layerB
                Aim.ROW_PAIR -> parentRow
                Aim.UNLOCK -> groupLock and hasText("Unlock group")
                Aim.HEADING -> heading and hasText("B")
                Aim.MODE -> mode
                Aim.OPACITY -> slider
            }
            val leaf = aim == Aim.LEAF
            val railAim = leaf || aim == Aim.PROPERTIES
            val passive = aim == Aim.HEADING || aim == Aim.OPACITY
            check(!press || !passive)
            val role = aim.name
            val limit = minOf(end, now() + 10_000L)
            val beforeDocument = expected
            val beforeTarget = target
            val beforeRevision = serial
            val beforeHistory = history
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
                requireValue("list or opened panel", aim in listOf(Aim.HEADING, Aim.MODE, Aim.OPACITY), open)
                requireValue("expected document", true, expected === beforeDocument)
                requireValue("expected target", beforeTarget, target)
                requireValue("expected revision", beforeRevision, serial)
                requireValue("expected history", true, history === beforeHistory)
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
            fun action(n: SemanticsNode) = SemanticsActions.OnClick in n.config ||
                SemanticsActions.OnLongClick in n.config || SemanticsActions.SetProgress in n.config ||
                SemanticsProperties.Disabled in n.config
            fun unique(nodes: List<SemanticsNode>, part: String): SemanticsNode {
                requireValue(part, 1, nodes.size)
                return nodes.single()
            }
            // No rule dispatch inside a matcher. Resolve both axes again from the current button.
            fun inspect(
                node: SemanticsNode, column: SemanticsNode, prior: RailSample? = null,
                dy: Float = 0f, dx: Float = 0f, landed: Boolean = false,
                motion: RailMotion? = null, earlierPending: Boolean = false, atSurface: Boolean = false
            ): RailSample {
                // Invoked on Main, either explicitly or inside TestOwner's selector
                // transform. Never call a rule method from a selector.
                val pendingAtEntry = mainOwner(observing = motion != null || atSurface)
                sample.detail = "pending before=$earlierPending atEntry=$pendingAtEntry"
                val parents = generateSequence(node.parent) { it.parent }.toList()
                val rails = parents.filter { SemanticsProperties.HorizontalScrollAxisRange in it.config }
                requireValue("horizontal owners", if (railAim) 1 else 0, rails.size)
                val row = if (railAim) rails.single() else node
                val vertical = unique(parents.filter { SemanticsProperties.VerticalScrollAxisRange in it.config },
                    "vertical owners")
                val sceneRoot = unique(parents.filter { root.matches(it) }, "scene root")
                requireValue("root placed", true, placed(sceneRoot))
                requireValue("current deck", true, same(column, vertical) && columnMatch.matches(vertical))
                val current = children(sceneRoot)
                requireValue("one deck", 1, current.count { columnMatch.matches(it) })
                requireValue("one command", 1, current.count { match.matches(it) })
                requireValue("receiver live", true, same(current.single { match.matches(it) }, node))
                requireValue("current overlay", 0, current.count(::overlay))
                requireValue("root origin", Offset.Zero, sceneRoot.positionInRoot)
                requireValue("current policy", true, surface(sample, current))
                if (railAim) requireValue("inner then outer", true, parents.indexOf(row) < parents.indexOf(vertical))
                val axes = if (railAim) listOf(vertical, row) else listOf(vertical)
                requireValue("scroll actions", true, axes.all {
                    it.config.getOrNull(SemanticsActions.ScrollBy)?.action != null
                })
                requireValue("placed", true, placed(row) && placed(node) && placed(vertical))
                val inventory = if (railAim) children(row) else listOf(node)
                val actions = if (railAim) inventory.filter(::action) else inventory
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
                    // W8698–8724,11215–23. This generated B and its preceding Base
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
                } else if (railAim) {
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
                    railAim && row.config[SemanticsProperties.HorizontalScrollAxisRange].reverseScrolling,
                    vertical.config[SemanticsProperties.VerticalScrollAxisRange].reverseScrolling)
                val minimum = if (aim == Aim.HEADING) 1f else projection.minimum
                val direct = if (railAim) {
                    val coordinates = row.layoutInfo.coordinates
                    coordinates.boundsInParent().translate(
                        coordinates.parentLayoutCoordinates?.positionInRoot() ?: Offset.Zero)
                } else viewport
                val clip = if (railAim) rail.intersect(viewport) else viewport
                val hit = if (aim == Aim.HEADING) node.boundsInRoot else node.touchBoundsInRoot.intersect(clip)
                val boxes = actions.map(::raw)
                frame = "ids=${node.id}/${row.id}/${vertical.id} paint=$paint rail=$rail viewport=$viewport " +
                    "hit=$hit window=$windowBox direct=$direct min=$minimum dy=$dy dx=$dx $projection"
                // A rail outside the vertical viewport is an initial reveal candidate.
                requireValue("nonempty", true, !paint.isEmpty && !rail.isEmpty && !viewport.isEmpty)
                requireValue("horizontal viewport", true, clip.width > 0f)
                requireValue("available", enabled, SemanticsProperties.Disabled !in node.config)
                if (enabled && !passive) requireValue("command", true,
                    node.config.getOrNull(SemanticsActions.OnClick)?.action != null)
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
                val pendingAtExit = mainOwner(observing = motion != null || atSurface)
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
                    if (press) {
                        requireValue("full touch", node.touchBoundsInRoot, hit)
                        // Include all represented actions, even outside the deck.
                        for (other in current) {
                            if (!action(other) || same(node, other)) continue
                            val area = other.touchBoundsInRoot
                            requireValue("touch overlap ${other.id} area=$area", true,
                                area.isEmpty || !hit.overlaps(area))
                            requireValue("competing center ${other.id}", false,
                                area.contains(paint.center))
                        }
                    }
                }
                if (motion == null && !atSurface) mainOwner()
                return RailSample(node, row, vertical, sceneRoot, actions, roles, boxes, paint, rail, viewport,
                    columnBox, columnWindow, windowBox, hit, projection, direct, childView)
            }
            fun observe(
                where: String, prior: RailSample?, motion: RailMotion, landed: Boolean
            ): RailSample {
                sample = Sample()
                frame = "no frame"
                motionPhase = "$where before owner"
                val inventory = within("$where merged inventory") {
                    ui.onAllNodes(anyNode).fetchSemanticsNodes()
                }
                val result = within("$where geometry") {
                    ui.runOnUiThread {
                        timely("$where geometry admission")
                        val scene = unique(inventory.filter { root.matches(it) }, "mount")
                        requireValue("other roots", 0, inventory.count { it.root !== scene.root })
                        requireValue("popup or dialog", 0, inventory.count(::overlay))
                        val current = children(scene)
                        val column = unique(current.filter { columnMatch.matches(it) }, "deck")
                        val button = unique(current.filter { match.matches(it) }, "button")
                        val measured = inspect(button, column, prior, motion.dy, motion.dx, landed, motion)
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
                        pause(minOf(20L, limit - before))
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
                val timing = DispatchTimes(id)
                lastDispatch = timing
                within("$name owner") { ui.runOnUiThread { mainOwner() } }
                within(name) {
                    gate("$name admission", limit, stamp = timing.admission)
                    timing.admission.passed = true
                    command = "$id admitted, no observed return"
                    body()
                    command = "$id returned"
                    gate(command, limit, stamp = timing.afterReturn)
                    timing.afterReturn.passed = true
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
                val minimum = if (aim == Aim.HEADING) 1f else original.projection.minimum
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
                requireValue("supported horizontal motion", true, railAim || dx == 0f)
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
                    // Recheck all roots and the actual receiver, then resolve it
                    // again within performTouchInput. No repeat after a lost return.
                    val all = within("before input") { ui.onAllNodes(anyNode).fetchSemanticsNodes() }
                    within("final inventory") {
                        ui.runOnUiThread {
                            timely("final sample")
                            requireValue("same current root", true, same(ready.sceneRoot,
                                unique(all.filter { root.matches(it) }, "scene at input")))
                            requireValue("foreign root", 0, all.count { it.root !== ready.sceneRoot.root })
                            requireValue("new overlay", 0, all.count(::overlay))
                            inspect(unique(all.filter { match.matches(it) }, "receiver at input"),
                                ready.column, ready, landed = true)
                        }
                    }
                    val touch = Touch(label, aim, ready.button, ready.paint.center, limit) {
                        val live = children(ready.sceneRoot)
                        val receiver = unique(live.filter { match.matches(it) }, "surface target")
                        val deckNow = unique(live.filter { columnMatch.matches(it) }, "surface deck")
                        inspect(receiver, deckNow, ready, landed = true, atSurface = true)
                    }
                    issue(label) {
                        receipt = "$label resolving"
                        control.performTouchInput {
                            try {
                                timely("center")
                                check(contact == null)
                                contact = touch
                                receipt = "$label queue at ${touch.point}"
                                click(touch.point - ready.paint.topLeft)
                                receipt = "$label queued"
                            } catch (t: ComposeTimeoutException) {
                                fail(t, "$label queue ComposeTimeout")
                            } catch (t: Throwable) {
                                fail(t, "$label queue")
                            }
                        }
                        receipt += " input returned"
                    }
                    within("surface handback") {
                        ui.runOnUiThread {
                            timely("surface transfer")
                            requireValue("same request", true, contact === touch)
                            requireValue("press", true, touch.pressed)
                            requireValue("release", true, touch.released)
                            check(owner(sample)) { sample.values() }
                        }
                    }
                    timely("acknowledge surface return")
                    contact = null
                    keep(receipt)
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

        // A failed queue or flush can leave an uncertain prefix. Withdrawal
        // uses only identity and ownership, never the failed business gate.
        private fun withdraw(touch: Touch) {
            val limit = minOf(now() + 10_000L, if (fault == null) end else drainEnd)
            fun permit(site: String) {
                val t = gate(site, drain = true)
                check(t < limit) { "$site at=$t cap=$limit" }
            }
            val original = touch.original
            val match = owned and SemanticsMatcher("original contact only") { it.id == original.id }
            permit("withdraw lookup")
            val nodes = ui.onAllNodes(match).fetchSemanticsNodes()
            check(nodes.size == 1 && same(original, nodes.single())) { "withdraw count=${nodes.size}" }
            permit("withdraw receiver")
            ui.onNode(match and SemanticsMatcher("same live withdrawal owner") { n ->
                permit("withdraw transfer")
                check(Looper.myLooper() === Looper.getMainLooper())
                check(same(original, n) && placed(n) && hosted(n))
                check(contact === touch && view.parent === host && host.childCount == 1 &&
                    host.getChildAt(0) === view && token != null && token === host.windowToken &&
                    token === view.windowToken && activity.findViewById<ViewGroup>(android.R.id.content) === host)
                true
            }).performTouchInput {
                try {
                    permit("withdraw input")
                    receipt += " cancel requested"
                    cancel()
                    receipt += " cancel queued"
                } catch (t: ComposeTimeoutException) {
                    fail(t, "cancel queue ComposeTimeout")
                } catch (t: Throwable) {
                    fail(t, "cancel queue")
                }
            }
            receipt += " cancel returned"
            permit("withdraw returned")
            contact = null
        }

        private fun close() {
            retirement = "draining $scenario"
            attempt("drain start") { gate(retirement, drain = true) }
            contact?.let { touch ->
                attempt("cancel unresolved contact") { withdraw(touch) }
                if (contact != null) retirement += " unresolved contact"
            }
            if (::view.isInitialized) attempt("dispose on Main") {
                val limit = minOf(now() + 10_000L, if (fault == null) end else drainEnd)
                fun timely(where: String) {
                    val t = gate(where, drain = true)
                    check(t < limit) { "$where at=$t cap=$limit" }
                }
                timely("drain UI")
                ui.runOnUiThread {
                    attempt("dispose") {
                        timely("dispose admission")
                        view.disposeComposition()
                        timely("dispose returned")
                    }
                    attempt("owned detach") {
                        check(view.parent === host && host.childCount == 1 && host.getChildAt(0) === view)
                        check(host === activity.findViewById<ViewGroup>(android.R.id.content))
                        check(token != null && view.windowToken === token && host.windowToken === token)
                        timely("detach admission")
                        host.removeView(view)
                        timely("detach returned")
                        check(!view.hasComposition && !view.isAttachedToWindow && view.parent == null)
                        check(host.childCount == 0 && disposed.get() && !attached.get())
                    }
                }
                timely("drain UI returned")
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
                        if (Thread.currentThread() === driver) restore = true
                        rememberFailure(t, "interrupted $retirement")
                    }
                }
                val done = parent.isCompleted
                val job = runner?.isCompleted
                val shut = engine?.currentState?.value == Recomposer.State.ShutDown
                retirement += " parent=$done child=$job engine=$shut disposed=$disposeCount"
                check(done && job == true && shut && disposeCount == 1) { retirement }
                check(gate("joined", drain = true) < local) { "late join return $retirement" }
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

        private fun seedB() {
            val tree = layout(false, true)
            initial = ProDocument(listOf(a, plate, b), background = ProBackground.BLACK,
                canvasSize = ProPixelSize(256, 256), layerTree = tree)
            seed = ProWorkspaceSession(documentEstablished = true, selectedLayer = 2,
                resetDocument = initial, entryDocument = initial)
            document.value = initial
            session.value = seed
            expected = initial
            val child = tree.node(bid) as ProLayerNode.Layer
            val group = tree.node(gid) as ProLayerNode.Group
            check(selectedMethod == "inheritedBRecoversOnlyAfterUnlockingPairAndReselectingB")
            check(ProMath.valid(initial) && initial.layerTree === tree && tree.paintOrder == listOf(aid, baseId, bid))
            check(group.name == "Pair" && group.locked && !child.locked && child.clippingBase == null &&
                group.children.map { it.id } == listOf(baseId, bid) && !tree.canEdit(bid) &&
                !tree.canChangeLock(bid) && tree.canChangeLock(gid))
            check(seed.selectedLayer == target && seed.contentRevision == 0L && seed.sourceRevision == 0L &&
                seed.documentEstablished && seed.section == layersSection && !seed.layerPropertiesOpen &&
                seed.panelExpanded && seed.chromeVisible && seed.viewport == ProViewport() &&
                seed.history.undo.isEmpty() && seed.history.redo.isEmpty() &&
                seed.resetDocument === initial && seed.entryDocument === initial && seed.settledContext == null)
            check(initial.layers[0] === a && a.name == "A" && a.blend == ProBlend.SCREEN && a.opacity == .75f &&
                initial.layers[1] === plate && initial.layers[target] === b && b.name == "B" &&
                b.blend == ProBlend.NORMAL && b.opacity == .5f)
            check(!complete && scenes.singleOrNull() === this && documents.isEmpty() && serial == 0)
        }

        private fun recover() {
            state("S0 closed inherited B")
            land("S0 selected B and group reason", Aim.ROW_B, enabled = true)
            land("S1 disabled leaf Lock", Aim.LEAF, enabled = false, press = true)
            state("S1 no leaf transition", unchanged = true)
            land("S2 disabled properties", Aim.PROPERTIES, enabled = false, press = true)
            state("S2 no properties transition", unchanged = true)
            land("S3 select Pair", Aim.ROW_PAIR, enabled = true, press = true)
            pair = true
            state("S3 Pair selected and B clear")
            land("S3 active Pair", Aim.ROW_PAIR, enabled = true)
            land("S4 unlock Pair", Aim.UNLOCK, enabled = true, press = true)
            val actual = published("S4 exact group unlock")
            allowWrite = false
            val next = initial.copy(layerTree = layout(false, false))
            check(actual !== initial && actual == next && actual.layers.indices.all {
                actual.layers[it] === initial.layers[it]
            })
            val unlocked = checkNotNull(actual.layerTree)
            check(unlocked.canChangeLock(bid) && unlocked.canEdit(bid))
            history = ProHistory(listOf(entry(initial)), emptyList())
            expected = actual
            serial = 1
            state("S4 unlocked Pair still selected")
            land("S5 reselect B", Aim.ROW_B, enabled = true, press = true)
            pair = false
            state("S5 B selected and Pair clear")
            land("S5 unlocked B summary", Aim.ROW_B, enabled = true)
            land("S5 enabled Lock and Clip", Aim.LEAF, enabled = true)
            land("S6 enabled properties", Aim.PROPERTIES, enabled = true, press = true)
            open = true
            state("S6 reopened exact document and B")
            land("S6 B title", Aim.HEADING, enabled = true)
            land("S6 enabled Normal", Aim.MODE, enabled = true)
            land("S6 enabled opacity", Aim.OPACITY, enabled = true)
            state("S6 final without later edit", unchanged = true)
            call("final contact and history") {
                ui.runOnUiThread {
                    check(observedContacts == 6 && contact == null) { "contacts wanted=6 actual=$observedContacts" }
                    check(documents.single() === actual && document.value === actual)
                    val saved = session.value.history
                    val prior = saved.undo.single()
                    check(saved.redo.isEmpty() && prior == entry(initial) && prior.document === initial &&
                        prior.resetDocument === initial)
                }
            }
        }

        fun runCase() {
            try {
                gate("$scenario setup")
                seedB()
                mount()
                recover()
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
    fun inheritedBRecoversOnlyAfterUnlockingPairAndReselectingB() {
        check(Thread.currentThread() === driver && Looper.myLooper() !== Looper.getMainLooper())
        gate("begin inherited list")
        body = "inherited B"
        val instance = Scene(body)
        scenes.add(instance)
        instance.runCase()
        gate("returned inherited list")
        body = "closed"
        complete = true
        gate("method return")
    }
}
