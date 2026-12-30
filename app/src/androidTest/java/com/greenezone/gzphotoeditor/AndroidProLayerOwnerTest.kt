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
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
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
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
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
    private var retirement = "not entered"
    private var complete = false
    private var window: Observation? = null
    private var lockEvidence = "not observed"
    private var directThumb = "no direct read"
    private var body = "not entered"
    private var handback = "not returned"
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
    private fun gate(label: String, limit: Long = end, drain: Boolean = false): Long {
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
                            "input=$command lock=$lockEvidence close=$retirement scenes="+scenes.size+" " +
                            "handback=$handback wait=$window lastDirectThumb=$directThumb recent=" + tail.joinToString(" | ") +
                            " completeOperands=" + (window?.current?.values() ?: "-")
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
            live("$id owner", focus = !popup)
            gate("$id admission")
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
            gate(command)
            keep(command)
        }

        private fun touch(name: String, node: SemanticsNodeInteraction, enabled: Boolean = true,
                          popup: Boolean = false) {
            call("$name eligibility") {
                if (enabled) node.assertIsEnabled() else node.assertIsNotEnabled()
                node.assertIsDisplayed()
            }
            dispatch(name, popup) {
                node.performTouchInput {
                    gate("$name center")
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

        private fun header(undo: Boolean) {
            val label = if (undo) "Undo" else "Redo"
            val from = if (undo) history.undo else history.redo
            val to = from.last()
            val prior = entry(expected)
            settled("before $label")
            menuAbsent()
            val matcher = owned and hasAnyAncestor(hasTestTag("workspace-header")) and hasContentDescription(label)
            touch(label, show(label, matcher, scroll = false))
            val emitted = published(label)
            check(emitted === to.document) { "$label did not publish the exact recorded document" }
            history = if (undo) ProHistory(from.dropLast(1), history.redo + prior)
                else ProHistory(history.undo + prior, from.dropLast(1))
            expected = emitted
            serial++
            settled("after $label")
        }

        private var retained: (() -> Boolean)? = null
        private var bound: ProDocument? = null
        private var boundIndex = -1
        private var boundRevision = -1

        private fun choose(choice: ProBlend, retain: ProBlend? = null) {
            val label = choice.label
            settled("before mode $label")
            menuAbsent()
            touch("mode choices", show("mode", mode))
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
            touch("open properties", show("properties", properties))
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
            val lock = show("leaf permission", deck and hasTestTag("pro-layer-lock") and hasText(lockText))
            if (group) lock.assertIsNotEnabled() else lock.assertIsEnabled()
            val property = show("entry permission", properties)
            if (group || leaf) property.assertIsNotEnabled() else property.assertIsEnabled()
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
            touch("unlock", show("unlock", deck and hasTestTag("pro-layer-lock") and hasText("Unlock layer")))
            acceptEdit(initial.copy(layerTree = layout(false, false)), published("unlock tree only"))
            check(history.undo.size == 1 && history.redo.isEmpty())
            val unlocked = expected
            list(false, false)
            openPanel()
            policy(false, false)
            preview("B unlocked")
            header(true)
            check(expected === initial && expected.layers[2] === b)
            check(history.undo.isEmpty() && history.redo.single().document === unlocked)
            guards(retainedA = false)
            refuseInput(true, false)
            check(serial == 2)
            header(false)
            check(expected === unlocked && expected.layers[2] === b)
            check(history.undo.single().document === initial && history.redo.isEmpty())
            policy(false, false)
            preview("B redo")
            check(serial == 3)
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
    fun liveLayerOwnerAndTreeHistory() {
        check(Thread.currentThread() === driver && Looper.myLooper() !== Looper.getMainLooper())
        for (name in listOf("opacity", "mode", "same B", "leaf", "parent", "both")) {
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
