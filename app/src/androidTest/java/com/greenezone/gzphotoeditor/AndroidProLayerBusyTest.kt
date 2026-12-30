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
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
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
import com.greenezone.gzphotoeditor.editor.ProMath
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ShapeOverlay
import com.greenezone.gzphotoeditor.ui.ProViewport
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
import com.greenezone.gzphotoeditor.ui.ProViewportSemanticsKey
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.isPopup
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.NamedProjectRef
import com.greenezone.gzphotoeditor.editor.ProjectKind
import com.greenezone.gzphotoeditor.editor.ProjectSaveFailure
import com.greenezone.gzphotoeditor.editor.ProjectSaveIntent
import com.greenezone.gzphotoeditor.editor.ProjectSaveResult
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.ui.ProNamedSaveOutcome
import com.greenezone.gzphotoeditor.ui.saved
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout

/** One rule owns the Android window. Each comparison uses its own document and composition. */
@RunWith(AndroidJUnit4::class)
class AndroidProLayerBusyTest {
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
    @Volatile private var lockEvidence = "not observed"
    // Separate from the driver's stage and the latest writer counters. The
    // deadline is elapsed time. No clock marks the instant the wrapper returned.
    private class WriterWait(val scene: String, val cap: Long) {
        @Volatile var point = "admission"
        @Volatile var started: Long? = null
        @Volatile var wrapper = "not entered"
        @Volatile var body = "not entered"
        @Volatile var passedActive = false
        @Volatile var rejectGateReturned: Long? = null
        @Volatile var rejected = false
        @Volatile var failure: Throwable? = null

        override fun toString(): String {
            val type = when (failure) {
                null -> "none observed"
                is kotlinx.coroutines.TimeoutCancellationException -> "timeout cancellation"
                is java.util.concurrent.CancellationException -> "cancellation"
                is InterruptedException -> "interrupt"
                is TimeoutException -> "deadline"
                else -> "other"
            }
            return "$scene writer=$point cap=$cap holdStart=$started wait=$wrapper " +
                "await=$body activePassed=$passedActive rejectGateReturned=$rejectGateReturned " +
                "rejectionConstructed=$rejected thrown=$type"
        }
    }
    @Volatile private var firstWait: WriterWait? = null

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
    private fun gate(
        label: String, limit: Long = end, drain: Boolean = false, stamp: ((Long) -> Unit)? = null
    ): Long {
        stage = label
        val thread = Thread.currentThread()
        if (thread.isInterrupted || (!drain && driver.isInterrupted)) {
            rememberFailure(InterruptedException(label), "$label interrupt")
            if (drain && thread === driver) {
                restore = true
                Thread.interrupted()
            }
        }
        val time = now()
        stamp?.invoke(time)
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
        var enclosing = "-"
        var titleChecks = 0
        var writerCut: WriterCut? = null
        var nativeInput: InputCut? = null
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
        fun summary() = "firstTerm=$mismatch last=$reading test=$lastTerm detail=$detail" +
            " enclosing=$enclosing confirmedTitleChecks=$titleChecks" +
            (writerCut?.let { " $it" } ?: "")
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
                fail(t, "$stage ComposeTimeout enclosing=" + p.enclosing + " " + p.reading)
            } catch (t: Throwable) {
                fail(t, "$stage threw enclosing=" + p.enclosing + " " + p.reading)
            }
            w.returned = now()
            // This records only sample completion after recycling, never the platform call time.
            p.nativeInput?.returned = w.returned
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
    private data class Projection(
        val window: Offset, val screen: Offset, val visible: Rect, val scale: Float, val fontScale: Float,
        val viewport: Rect, val deck: Rect, val reverseY: Boolean, val reverseX: Boolean,
        val progress: Rect?, val caption: Rect?, val spinner: Rect?
    )
    private class Landing(
        val projection: Projection, val root: android.view.View, val row: LayoutInfo?,
        val receiver: SemanticsNode, val column: SemanticsNode, val rail: SemanticsNode?,
        val parts: List<SemanticsNode>, val disabled: List<Boolean>,
        val paint: Rect, val hit: Rect, val input: Rect?, val direct: Rect,
        val peers: List<Rect>, val boxes: List<Rect>, val windowBox: Rect,
        val draw: Long, val pending: Boolean
    )
    @Volatile private var route = "no landing"

    // Uptime from the attached hierarchy's last draw start. It never
    // replaces the elapsed deadline, and says nothing about presentation.
    private class DrawPair(private val held: Boolean) {
        private var previous = 0L
        private var mark = 0L
        private var first = 0L
        fun observe(draw: Long, pending: Boolean, arrived: Boolean): String {
            check(!held || draw >= previous) { "draw order previous=$previous actual=$draw" }
            previous = draw
            return when {
                held && draw <= 0L -> "no draw"
                held && mark == 0L -> { mark = draw; "watermark" }
                held && draw == mark -> "await newer"
                !arrived -> "in transit"
                !held && pending -> { first = 0L; "pending" }
                first == 0L -> { first = if (held) draw else 1L; "anchor" }
                held && draw == first -> "same draw"
                else -> "pair"
            }
        }
        override fun toString() = "held=$held mark=$mark anchor=$first sample=$previous"
    }

    private class Travel(val dy: Float, val dx: Float) {
        private var y = 0f
        private var x = 0f
        fun advance(nextY: Float, nextX: Float): Boolean {
            fun along(old: Float, next: Float, goal: Float) =
                next.isFinite() && next in minOf(old, goal)..maxOf(old, goal)
            check(along(y, nextY, dy) && along(x, nextX, dx)) {
                "travel Y $y to $nextY of $dy X $x to $nextX of $dx"
            }
            y = nextY
            x = nextX
            return y == dy && x == dx
        }
    }
    @Volatile private var heldReport = "no held read"
    @Volatile private var movement = "no reveal"

    // Only a verified first input return ends the reveal. Retain the exact interaction
    // and its original matcher for every later inspection, including a held release.
    private inner class FirstInput(val cap: Long) {
        lateinit var node: SemanticsNodeInteraction
        @Volatile var returnedAt: Long? = null
        fun active(): Long = if (returnedAt == null) cap else end
    }

    private class InputCut(val site: String, val limit: Long, val outer: Long) {
        var admission: Long? = null
        var returned: Long? = null
        override fun toString(): String {
            val at = returned
            return "$site cap=$limit admissionGate=" + (admission ?: "unknown") +
                (if (at == null) " returnObservation=unknown"
                else " returnObservation=$at remaining=${limit - at} outerLeft=${outer - at}")
        }
    }

    private class WriterCut(val scene: String, val limit: Long, val outer: Long) {
        var eligible: Long? = null
        var inventory: Long? = null
        var owner: Long? = null
        private fun mark(at: Long?) = if (at == null) "unknown"
            else "$at remaining=${limit - at} outerLeft=${outer - at}"
        override fun toString() = "$scene cap=$limit eligible=${mark(eligible)} inventory=${mark(inventory)} owner=${mark(owner)}"
    }

    private val inputCuts = ArrayList<InputCut>()
    private val writerWindows = ArrayList<Observation>()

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
                    if (!complete || scenes.size != 2 || scenes.any { !it.canRetire() }) rememberFailure(AssertionError("Incomplete body or owners"), "exit")
                    for (instance in scenes) attempt("scratch release") { instance.release() }
                    handback += " / scratch returned"
                    gate("final handback")
                } catch (t: Throwable) {
                    rememberFailure(t, stage)
                    val cause = fault ?: t
                    try {
                        val report = "primary=$origin stage=$stage end=$end body=$body " +
                            "input=$command writer=$lockEvidence close=$retirement scenes="+scenes.size+" " +
                            "handback=$handback wait=$window lastDirectThumb=$directThumb recent=" + tail.joinToString(" | ") +
                            " completeOperands=" + (window?.current?.values() ?: "-") + " landing=$route" +
                            " frames=$heldReport motion=$movement" +
                            " firstWait=$firstWait writerErrorIsPrimary=" + (firstWait?.failure === cause) +
                            " unreached times unknown inputCuts=$inputCuts writerWindows=$writerWindows"
                        // One frozen cause report, numbered parts. Never infer successful log delivery.
                        val parts = report.chunked(900)
                        for ((index, part) in parts.withIndex()) {
                            try {
                                Log.e("LayerBusy", "first " + (index + 1) + "/" + parts.size + " " + part)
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


        private val name = "Busy " + UUID.randomUUID().toString().take(16)
        private lateinit var storage: Context
        private lateinit var prior: NamedProjectRef
        private lateinit var dirty: ProDocument
        private val admission = Any()
        @Volatile private var closing = false
        @Volatile private var requested = 0
        @Volatile private var acknowledged = false
        @Volatile private var written: NamedProjectRef? = null
        @Volatile private var returnedRef: NamedProjectRef? = null
        private lateinit var wantedRef: NamedProjectRef
        private val starts = AtomicInteger()
        private val finishes = AtomicInteger()
        private val inFlight = AtomicBoolean()
        private val entered = AtomicBoolean()
        private val resume = CompletableDeferred<Unit>()
        private var firstIntent: ProjectSaveIntent? = null
        private var firstOwner: ProWorkspaceSession? = null
        private var savedIntent: ProjectSaveIntent? = null
        private var savedOwner: ProWorkspaceSession? = null
        private val propertyStart = scenario == "properties"

        private inner class Pin(val file: File, val directory: Boolean, val bytes: ByteArray?) {
            private val before = Os.lstat(file.path)
            private val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_CLOEXEC or
                OsConstants.O_NOFOLLOW, 0)
            var removed = false
                private set

            private fun checkKey(s: android.system.StructStat) {
                check(s.st_dev == before.st_dev && s.st_ino == before.st_ino &&
                    s.st_uid == android.os.Process.myUid()) { "Owner changed" }
                if (directory) check(OsConstants.S_ISDIR(s.st_mode))
                else check(OsConstants.S_ISREG(s.st_mode) && s.st_size == checkNotNull(bytes).size.toLong())
            }

            fun present() {
                check(!removed && file.canonicalFile == file)
                val byName = Os.lstat(file.path)
                val held = Os.fstat(fd)
                checkKey(byName)
                checkKey(held)
                if (!directory) {
                    check(byName.st_nlink == 1L && held.st_nlink == 1L)
                    check(file.readBytes().contentEquals(checkNotNull(bytes))) { "Wrong named bytes" }
                }
            }

            fun detached() {
                val old = Os.fstat(fd)
                checkKey(old)
                check(old.st_nlink == 0L)
                removed = true
            }

            fun close() = Os.close(fd)
        }

        // No preexisting project, cache, media or URI. One namespace per generated owner.
        private inner class Scratch {
            private lateinit var root: File
            private lateinit var payload: File
            private lateinit var id: File
            private val pins = ArrayList<Pin>()
            private lateinit var record: Pin

            private fun bind(file: File, bytes: ByteArray? = null): Pin {
                gate("pin private entry")
                val p = Pin(file, bytes == null, bytes)
                pins.add(p)
                p.present()
                return p
            }

            private fun inventory() {
                val live = pins.filterNot { it.removed }
                check(live.map { it.file }.distinct().size == live.size)
                for (p in live) {
                    p.present()
                    if (p.directory) {
                        val actual = checkNotNull(p.file.listFiles()).toSet()
                        val want = live.map { it.file }.filter { it.parentFile == p.file }.toSet()
                        check(actual == want) { "Private inventory expected=" + want.size +
                            " actual=" + actual.size + " wrong=" + (actual - want).size }
                    }
                }
            }

            fun create(): Context {
                val parent = activity.noBackupFilesDir.canonicalFile
                gate("new owner")
                root = Files.createTempDirectory(parent.toPath(), "busy-").toFile()
                check(root.canonicalFile.parentFile == parent)
                bind(root)
                val data = File(root, "gz_pro_projects")
                val ids = File(root, "named-project-identities")
                val types = File(ids, "pro")
                for (dir in listOf(data, ids, types)) {
                    inventory()
                    gate("create directory")
                    check(dir.mkdir())
                    bind(dir)
                }
                val key = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray())
                payload = File(data, "$key.gzpro")
                id = File(types, "$key.id")
                inventory()
                return object : ContextWrapper(activity) {
                    override fun getFilesDir() = root
                    override fun getCacheDir() = root
                    override fun getNoBackupFilesDir() = root
                    override fun getApplicationContext(): Context = this
                }
            }

            fun accept(ref: NamedProjectRef, d: ProDocument, first: Boolean) {
                check(ref.kind == ProjectKind.PRO && ref.name == name)
                val bytes = ProStore.encodeProject(d, initial)
                check(ref.version == NamedProjectIdentity.version(bytes))
                if (first) {
                    check(UUID.fromString(ref.id).toString() == ref.id)
                    bind(id, ref.id.toByteArray())
                } else {
                    check(ref.id == prior.id && ref.version != prior.version)
                    // The writer must actually replace the original file.
                    record.detached()
                }
                record = bind(payload, bytes)
                verify(ref, d)
            }

            fun verify(ref: NamedProjectRef, d: ProDocument) {
                inventory()
                check(ref.name == name && ref.id == prior.id)
                check(record.bytes!!.contentEquals(ProStore.encodeProject(d, initial)))
                check(ref.version == NamedProjectIdentity.version(checkNotNull(record.bytes)))
                gate("load verified record")
                val loaded = checkNotNull(ProStore.loadNamed(storage, name))
                check(loaded.project == ref && loaded.content == ProStore.SavedProject(d, initial))
                inventory()
                gate("record checked")
            }

            fun release() {
                if (inFlight.get() || (starts.get() > 0 && !joined)) return
                try {
                    if (fault != null) return
                    check(complete && canRetire())
                    gate("confirm final inventory")
                    verify(checkNotNull(written), dirty)
                    for (pin in pins.asReversed().filterNot { it.removed }) {
                        inventory()
                        if (pin.directory) check(checkNotNull(pin.file.list()).isEmpty())
                        check(canRetire())
                        gate("admit owned removal")
                        Files.delete(pin.file.toPath())
                        gate("owned removal returned")
                        check(Files.notExists(pin.file.toPath(), NOFOLLOW_LINKS))
                        pin.detached()
                        inventory()
                        gate("owned removal confirmed")
                    }
                    check(pins.all { it.removed })
                } catch (t: Throwable) {
                    rememberFailure(t, "private retirement $stage")
                } finally {
                    for (pin in pins.asReversed()) attempt("pin close") { pin.close() }
                }
            }
        }

        private val aid = "00000000-0000-4000-8000-000000000001"
        private val bid = "00000000-0000-4000-8000-000000000003"
        private fun shape(id: String, name: String, color: Int, size: Float) = ProLayer(
            "", name = name, layerId = id, kind = ProLayerKind.SHAPE,
            edits = EditDocument(creative = CreativeDocument(shapes = listOf(
                ShapeOverlay(color = color, filled = true, width = size, height = size))))
        )

        private val a = shape(aid, "A", Color.rgb(96, 160, 64), .42f)
        private val b = shape(bid, "B", Color.rgb(204, 80, 144), .22f).copy(opacity = 0f)
        private lateinit var initial: ProDocument
        private lateinit var seed: ProWorkspaceSession
        private lateinit var expected: ProDocument
        private val documents = ArrayList<ProDocument>()
        private var history = ProHistory()
        private var target = 0
        private var open = false
        @Volatile private var trackPanel = false
        @Volatile private var trackB = false
        @Volatile private var permitted = 0
        private val document = mutableStateOf(ProDocument(), referentialEqualityPolicy())
        private val session = mutableStateOf(ProWorkspaceSession())
        private var mountCount = 0
        private var disposeCount = 0

        private val boundTarget get() = if (!acknowledged) seed.saveTarget
            else seed.saveTarget.copy(savedRef = checkNotNull(written))

        private fun entry(d: ProDocument) = ProHistoryEntry(d, initial, target, boundTarget)

        private fun prepare() {
            dirty = ProDocument(listOf(a, b), background = ProBackground.BLACK,
                canvasSize = ProPixelSize(256, 256))
            initial = dirty.copy(layers = listOf(a, b.copy(opacity = .5f)))
            val future = dirty.copy(layers = listOf(a, b.copy(opacity = .375f)))
            check(listOf(initial, dirty, future).all { ProMath.valid(it) && it.layerTree == null })
            check(a.visible && b.visible && a.layerId != b.layerId && a.opacity == 1f && b.opacity == 0f)
            gate("publish clean project")
            val result = ProStore.saveNamed(storage, ProjectSaveIntent.Create(name), initial, initial)
            check(result is ProjectSaveResult.Saved) { "Clean publication unavailable" }
            prior = result.project
            scratch.accept(prior, initial, true)
            wantedRef = prior.copy(version = NamedProjectIdentity.version(ProStore.encodeProject(dirty, initial)))
            check(wantedRef.kind == ProjectKind.PRO && wantedRef.name == name && wantedRef.version != prior.version)
            val start = ProWorkspaceSession(documentEstablished = true, selectedLayer = 0,
                resetDocument = initial, entryDocument = initial, contentRevision = 3L).saved(initial, prior)
            history = ProHistory(listOf(ProHistoryEntry(initial, initial, 1, start.saveTarget)),
                listOf(ProHistoryEntry(future, initial, 1, start.saveTarget)))
            seed = start.copy(history = history)
            check(seed.isDirty(dirty) && !seed.isDirty(initial))
            expected = dirty
            document.value = dirty
            session.value = seed
        }

        private fun writerState(): String =
            "$scenario requested=$requested started=${starts.get()} active=${inFlight.get()} " +
                "finished=${finishes.get()} entered=${entered.get()} released=${resume.isCompleted}" +
                " closing=$closing acknowledged=$acknowledged written=${written != null} returned=${returnedRef != null}" +
                " sameCapture=${savedIntent != null && firstIntent === savedIntent && firstOwner === savedOwner}"

        // Record the verified writer result only after the inner save and its
        // finally have actually returned to this caller, never on file presence.
        private suspend fun returnedSave(intent: ProjectSaveIntent, captured: ProDocument,
                                         snapshot: ProWorkspaceSession): ProNamedSaveOutcome {
            try {
                val outcome = save(intent, captured, snapshot)
                val result = outcome.result
                if (result is ProjectSaveResult.Saved) {
                    gate("writer handback")
                    check(requested == 2 && starts.get() == 2 && finishes.get() == 2 && !inFlight.get())
                    check(result.project === written && result.project == wantedRef && returnedRef == null)
                    currentCoroutineContext().ensureActive()
                    synchronized(admission) {
                        check(!closing && attached.get() && !disposed.get() && parent.isActive)
                        gate("writer receipt")
                        returnedRef = result.project
                    }
                }
                return outcome
            } catch (t: Throwable) {
                rememberFailure(t, "writer handback")
                throw t
            }
        }

        private suspend fun save(intent: ProjectSaveIntent, captured: ProDocument,
                                 snapshot: ProWorkspaceSession): ProNamedSaveOutcome {
            var admitted = false
            val trace = WriterWait(scenario, end)
            try {
                val index = synchronized(admission) {
                    gate("writer admission")
                    check(!closing && attached.get() && !disposed.get() && parent.isActive)
                    check(inFlight.compareAndSet(false, true))
                    admitted = true
                    starts.incrementAndGet()
                }
                lockEvidence = writerState()
                trace.point = "capture"
                check(index == requested && index in 1..2)
                check(intent is ProjectSaveIntent.Update && intent.expected == prior)
                check(captured === dirty && captured.layers[0] === a && captured.layers[1] === b)
                check(snapshot.isDirty(captured) && snapshot.saveTarget.savedRef == prior)
                val p = Sample()
                check(matches(p, captured, snapshot, 0)) { p.values() }
                check(snapshot.selectedLayer == 1 && snapshot.layerPropertiesOpen == propertyStart)
                if (index == 1) {
                    firstIntent = intent
                    firstOwner = snapshot
                    savedIntent = intent
                    savedOwner = snapshot
                    firstWait = trace
                    check(entered.compareAndSet(false, true))
                    lockEvidence = writerState()
                    trace.point = "hold gate"
                    val start = gate("hold Update")
                    trace.started = start
                    trace.point = "withTimeout"
                    trace.wrapper = "pending"
                    withTimeout(end - start) {
                        trace.body = "entered, return unobserved"
                        resume.await()
                        trace.body = "returned"
                    }
                    trace.wrapper = "returned"
                    trace.point = "post-wait active"
                    currentCoroutineContext().ensureActive()
                    trace.passedActive = true
                    trace.point = "reject gate"
                    trace.rejectGateReturned = gate("reject held Update")
                    trace.point = "reject guard"
                    check(requested == 1 && !closing)
                    trace.point = "construct refusal"
                    val refusal = ProNamedSaveOutcome(ProjectSaveResult.Rejected(ProjectSaveFailure.STORAGE_FAILURE))
                    trace.rejected = true
                    trace.point = "return refusal"
                    return refusal
                }
                trace.point = "retry capture"
                check(firstIntent === intent && firstOwner === snapshot && finishes.get() == 1)
                check(resume.isCompleted && !resume.isCancelled && !acknowledged && written == null)
                scratch.verify(prior, initial)
                currentCoroutineContext().ensureActive()
                synchronized(admission) {
                    check(!closing && attached.get() && parent.isActive && !disposed.get())
                    gate("retry Update")
                }
                trace.point = "retry store"
                val result = ProStore.saveNamed(storage, intent, captured, snapshot.resetDocument)
                trace.point = "retry handback"
                gate("retry returned")
                check(result is ProjectSaveResult.Saved) { "Update did not publish" }
                scratch.accept(result.project, dirty, false)
                currentCoroutineContext().ensureActive()
                check(!closing && attached.get() && !disposed.get())
                gate("publish receipt")
                written = result.project
                return ProNamedSaveOutcome(result)
            } catch (t: Throwable) {
                trace.failure = t
                if (trace.wrapper == "pending") trace.wrapper = "threw"
                rememberFailure(t, "captured Update " + trace.point)
                throw t
            } finally {
                if (admitted) {
                    finishes.incrementAndGet()
                    inFlight.set(false)
                    lockEvidence = writerState()
                }
            }
        }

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
            storage = scratch.create()
            call("generated owner") { prepare() }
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
                            CompositionLocalProvider(LocalContext provides storage) {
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
                                            saveCapturedProject = ::returnedSave,
                                            onDocument = { next ->
                                                callback("publish") {
                                                    check(attached.get() && !disposed.get())
                                                    check(documents.size < permitted) { "Unrequested document" }
                                                    documents.add(next)
                                                    document.value = next
                                                }
                                            },
                                            onSession = { next ->
                                                callback("session") {
                                                    check(attached.get() && !disposed.get() && next.ownerId == seed.ownerId)
                                                    val ref = returnedRef
                                                    check(next.saveTarget == seed.saveTarget ||
                                                        (ref != null && next.saveTarget == seed.saveTarget.copy(savedRef = ref)))
                                                    if (acknowledged) check(next.saveTarget.savedRef == ref)
                                                    if (trackB && permitted == 0) {
                                                        val old = seed.history
                                                        val want = ProHistory(
                                                            old.undo.map { it.copy(saveTarget = next.saveTarget) },
                                                            old.redo.map { it.copy(saveTarget = next.saveTarget) })
                                                        check(next.history == want)
                                                        check((next.history.undo + next.history.redo)
                                                            .zip(old.undo + old.redo).all { (x, y) ->
                                                                x.document === y.document && x.resetDocument === initial
                                                            })
                                                        check(next.contentRevision == seed.contentRevision &&
                                                            next.sourceRevision == seed.sourceRevision)
                                                        check(next.resetDocument === initial && document.value === dirty)
                                                    }
                                                    if (trackPanel) check(next.layerPropertiesOpen == propertyStart) { "Panel closed" }
                                                    if (trackB) check(next.selectedLayer == 1) { "B deselected" }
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
                p.eq("work", true, s.saveTarget == boundTarget) &&
                p.eq("baseline", true, s.baselines[s.saveTarget.workId]?.cleanDocument ===
                    (if (acknowledged) dirty else initial)) &&
                p.eq("entry", true, s.entryDocument === initial) &&
                p.eq("dirty", !acknowledged || d != dirty, s.isDirty(d)) &&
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

        private val owned get() = hasAnyAncestor(hasTestTag(rootTag))
        private val vertical get() = owned and hasTestTag("pro-active-deck") and
            SemanticsMatcher("Layers vertical owner") {
                SemanticsProperties.VerticalScrollAxisRange in it.config && SemanticsActions.ScrollBy in it.config
            }
        private val deck get() = owned and hasAnyAncestor(vertical)
        private val slider get() = deck and hasTestTag("pro-layer-opacity")
        private val menu = hasTestTag("pro-blend-menu")
        private val board get() = owned and hasTestTag("pro-canvas")
        private val mode get() = deck and hasText("Blend mode: " + expected.layers[target].blend.label)
        private val properties get() = deck and hasText("Layer properties")

        private fun raw(n: SemanticsNode): Rect {
            val pt = n.positionInRoot
            return Rect(pt.x, pt.y, pt.x + n.size.width, pt.y + n.size.height)
        }
        private fun placed(n: SemanticsNode) = n.layoutInfo.isPlaced && n.layoutInfo.coordinates.isAttached
        private fun sameNode(a: SemanticsNode, b: SemanticsNode) =
            a.id == b.id && a.layoutInfo === b.layoutInfo && placed(b)

        private fun full(name: String, node: SemanticsNodeInteraction): Int {
            val targetNode = node.assertIsDisplayed().fetchSemanticsNode()
            return ui.runOnUiThread {
                check(placed(targetNode))
                val box = raw(targetNode)
                val visible = targetNode.boundsInRoot
                check(!box.isEmpty && box == visible) { "$name wanted=$box visible=$visible" }
                targetNode.id
            }
        }

        private fun descendants(parent: SemanticsNode): List<SemanticsNode> {
            val nodes = parent.children.toMutableList()
            var i = 0
            while (i < nodes.size) {
                check(nodes.size <= 1024) { "Unexpected deck traversal" }
                nodes.addAll(nodes[i++].children)
            }
            return nodes
        }

        private fun ancestors(info: LayoutInfo): List<LayoutInfo> {
            val chain = generateSequence(info) { it.parentInfo }.take(129).toList()
            check(chain.size <= 128 && chain.all { it.isAttached && it.isPlaced })
            return chain
        }

        // LayoutInfo.coordinates is the inner coordinator. Walk its modifiers
        // up to but not into the parent layout to include actual Row padding.
        private fun measured(info: LayoutInfo): Rect {
            var at = info.coordinates
            val parentCoordinates = checkNotNull(at.parentLayoutCoordinates)
            var hops = 0
            while (true) {
                hops++
                check(at.isAttached && hops <= 64)
                val next = checkNotNull(at.parentCoordinates)
                if (next === parentCoordinates) break
                at = next
            }
            val start = at.positionInRoot()
            val box = Rect(start.x, start.y, start.x + at.size.width, start.y + at.size.height)
            check(at.size.width == info.width && at.size.height == info.height &&
                !box.isEmpty && at.boundsInRoot() == box) { "Missing full measured layout $box" }
            return box
        }

        private fun inspect(
            name: String, n: SemanticsNode, enabled: Boolean, horizontal: Boolean, range: Boolean,
            busy: Boolean, passive: Boolean, priorSample: Landing?, dy: Float, dx: Float, use: Boolean
        ): Landing {
            check(Looper.myLooper() === Looper.getMainLooper())
            val p = Sample()
            fun demand(term: String, wanted: Any, got: Any) {
                check(p.eq(term, wanted, got)) { "$name " + p.values() }
            }
            fun liveScene() {
                check(owner(p) && matches(p, document.value, session.value, documents.size)) { p.values() }
                if (busy) holding(name)
            }
            liveScene()
            val stamp = view.drawingTime
            val path = generateSequence(n.parent) { it.parent }.toList()
            val rootNode = path.single { hasTestTag(rootTag).matches(it) }
            val column = path.single { SemanticsProperties.VerticalScrollAxisRange in it.config }
            val rows = path.filter { SemanticsProperties.HorizontalScrollAxisRange in it.config }
            demand("horizontal count", if (horizontal) 1 else 0, rows.size)
            val rail = rows.singleOrNull()
            demand("vertical deck", true, vertical.matches(column))
            demand("attached route", true, placed(n) && path.all(::placed))
            demand("axis order", true, rail == null || path.indexOf(rail) < path.indexOf(column))
            val axisNodes = path.filter { SemanticsActions.ScrollBy in it.config }
            demand("exact scroll owners", listOfNotNull(rail, column).map { it.id }, axisNodes.map { it.id })
            demand("scroll available", true, axisNodes.all { it.config[SemanticsActions.ScrollBy].action != null })
            if (!passive) demand("enabled", enabled, SemanticsProperties.Disabled !in n.config)
            if (enabled && !passive) demand("action", true, if (range)
                n.config.getOrNull(SemanticsActions.SetProgress)?.action != null
                else n.config.getOrNull(SemanticsActions.OnClick)?.action != null)

            val child = rootNode.root as? android.view.View ?: error("No Android root")
            demand("hosted root", true, child.parent === view && view.childCount == 1 &&
                view.getChildAt(0) === child && child.isAttachedToWindow && child.isShown &&
                child.windowToken === token && child.hasWindowFocus() && n.root === rootNode.root)
            val position = IntArray(2)
            child.getLocationInWindow(position)
            val win = Offset(position[0].toFloat(), position[1].toFloat())
            child.getLocationOnScreen(position)
            val screen = Offset(position[0].toFloat(), position[1].toFloat())
            val local = android.graphics.Rect()
            demand("visible host", true, child.getLocalVisibleRect(local))
            val display = android.graphics.Rect()
            child.getWindowVisibleDisplayFrame(display)
            fun box(r: android.graphics.Rect) =
                Rect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat())
            val visible = box(local).translate(screen).intersect(box(display))
            demand("screen clip", false, visible.isEmpty)
            val density = n.layoutInfo.density
            val scale = density.density
            demand("positive density", true, scale.isFinite() && scale > 0f)
            demand("display density", child.resources.displayMetrics.density, scale)
            fun frame(part: SemanticsNode) {
                demand("placed ${part.id}", true, placed(part) && part.root === rootNode.root)
                demand("density ${part.id}", scale, part.layoutInfo.density.density)
                demand("window ${part.id}", part.positionInRoot + win, part.positionInWindow)
                demand("screen ${part.id}", part.positionInRoot + screen, part.positionOnScreen)
            }
            fun onScreen(term: String, box: Rect) =
                demand(term, box.translate(screen), box.translate(screen).intersect(visible))
            val scene = raw(rootNode)
            val viewport = column.boundsInRoot
            demand("viewport", false, viewport.isEmpty)
            demand("full deck", raw(column), viewport)
            demand("window deck", viewport.translate(win), column.boundsInWindow)
            demand("scene viewport", viewport, viewport.intersect(scene))
            val recorded = mutableListOf(rootNode, column)
            if (rail != null) recorded.add(rail)
            val all = descendants(rootNode)
            val status = all.filter { hasText(saving).matches(it) }
            val wheels = all.filter {
                it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) === ProgressBarRangeInfo.Indeterminate
            }
            demand("Saving project", if (busy) 1 else 0, status.size)
            demand("indeterminate", if (busy) 1 else 0, wheels.size)
            var row: LayoutInfo? = null
            var overlay: Rect? = null
            var ink: Rect? = null
            var wheel: Rect? = null
            if (busy) {
                val caption = status.single()
                val spinner = wheels.single()
                recorded.add(caption)
                recorded.add(spinner)
                val spinChain = ancestors(spinner.layoutInfo)
                val common = ancestors(caption.layoutInfo).first { a -> spinChain.any { it === a } }
                val parentInfo = checkNotNull(common.parentInfo)
                demand("same frame", true, ancestors(parentInfo).any { it === rootNode.layoutInfo })
                demand("progress is a sibling", true, common !== rootNode.layoutInfo &&
                    ancestors(column.layoutInfo).any { it === parentInfo } &&
                    ancestors(column.layoutInfo).none { it === common })
                val frameBox = measured(parentInfo)
                demand("outer frame", scene, frameBox)
                val bounds = measured(common)
                val label = raw(caption)
                val circle = raw(spinner)
                demand("visible caption", label, caption.boundsInRoot)
                demand("visible spinner", circle, spinner.boundsInRoot)
                demand("distinct content", true, !circle.isEmpty && !label.isEmpty && !circle.overlaps(label))
                demand("inside progress", true, bounds.intersect(scene) == bounds &&
                    bounds.intersect(label) == label && bounds.intersect(circle) == circle)
                demand("centered progress", frameBox.topLeft + Offset(
                    ((frameBox.width - bounds.width) / 2f).roundToInt().toFloat(),
                    ((frameBox.height - bounds.height) / 2f).roundToInt().toFloat()), bounds.topLeft)
                onScreen("full progress", bounds)
                row = common
                overlay = bounds
                ink = label
                wheel = circle
                fun countHere(label: String, match: SemanticsMatcher, want: Int) =
                    demand(label, want, all.count { match.matches(it) })
                fun heldNode(label: String, match: SemanticsMatcher): SemanticsNode {
                    val found = all.filter { match.matches(it) }
                    demand("$label count", 1, found.size)
                    return found.single().also { recorded.add(it) }
                }
                fun disabled(label: String, match: SemanticsMatcher): SemanticsNode =
                    heldNode(label, match).also { demand("$label disabled", true, SemanticsProperties.Disabled in it.config) }
                countHere("opening", hasText(wrong), 0)
                countHere("success", hasText(success), 0)
                countHere("locked", deck and hasText("Locked", substring = true), 0)
                countHere("reason", deck and hasText(busyReason), if (propertyStart) 1 else 0)
                if (propertyStart) {
                    heldNode("reason", deck and hasText(busyReason))
                    heldNode("target B", deck and hasTestTag("pro-layer-properties-target") and hasText("B"))
                    disabled("return", deck and hasText("Layer list"))
                    disabled("mode", mode)
                    val thumb = disabled("opacity", slider).config
                    val info = thumb[SemanticsProperties.ProgressBarRangeInfo]
                    demand("opacity domain", 0f..1f, info.range)
                    demand("opacity", 0f, info.current)
                    demand("opacity label", "0%", percentToken(thumb.getOrNull(SemanticsProperties.StateDescription)))
                } else {
                    demand("B", true, disabled("B", rowB).config[SemanticsProperties.Selected])
                    demand("A", false, disabled("A", rowA).config[SemanticsProperties.Selected])
                    disabled("properties", properties)
                }
            }
            val reverseY = column.config[SemanticsProperties.VerticalScrollAxisRange].reverseScrolling
            val reverseX = if (rail == null) false else
                rail.config[SemanticsProperties.HorizontalScrollAxisRange].reverseScrolling !=
                    (rail.layoutInfo.layoutDirection == LayoutDirection.Rtl)
            val projection = Projection(win, screen, visible, scale, density.fontScale, viewport, raw(column),
                reverseY, reverseX, overlay, ink, wheel)
            val paint = raw(n)
            val direct = if (rail == null) viewport else {
                val c = rail.layoutInfo.coordinates
                c.boundsInParent().translate(c.parentLayoutCoordinates?.positionInRoot() ?: Offset.Zero)
            }
            val clip = if (rail == null) viewport else raw(rail).intersect(viewport)
            val hit = n.touchBoundsInRoot.intersect(clip)
            val input = if (range) {
                val c = n.layoutInfo.coordinates
                val start = c.positionInRoot()
                Rect(start.x, start.y, start.x + c.size.width, start.y + c.size.height)
            } else null
            val minimum = kotlin.math.floor(48f * scale + .5f)
            route = "$name use=$use paint=$paint hit=$hit min=$minimum inner=$input axis=$direct " +
                "dy=$dy dx=$dx frame=$projection"
            val controls = descendants(column).filter { part ->
                SemanticsActions.OnClick in part.config || SemanticsActions.SetProgress in part.config ||
                    SemanticsProperties.Disabled in part.config ||
                    SemanticsProperties.ProgressBarRangeInfo in part.config
            }
            demand("receiver count", if (passive) 0 else 1, controls.count { sameNode(n, it) })
            if (rail != null) {
                val members = descendants(rail).filter { x -> controls.any { sameNode(it, x) } }
                demand("command rail", 3, members.size)
                val add = members.single { hasText("+ Add layer").matches(it) }
                val fit = members.single { hasText("Fit canvas").matches(it) }
                demand("distinct peers", true, !sameNode(add, fit) && !sameNode(add, n) && !sameNode(fit, n))
                for (peer in listOf(add, fit)) {
                    demand("rail peer enabled", enabled, SemanticsProperties.Disabled !in peer.config)
                    if (enabled) demand("rail peer action", true,
                        peer.config.getOrNull(SemanticsActions.OnClick)?.action != null)
                }
            }
            if (rowA.matches(n) || rowB.matches(n)) {
                val index = if (rowA.matches(n)) 0 else 1
                val visibility = controls.single { hasTestTag("pro-layer-visibility-$index").matches(it) }
                demand("row peer", true, !sameNode(visibility, n) && hasContentDescription(
                    if (index == 0) "Hide A" else "Hide B").matches(visibility))
                demand("row peer enabled", enabled, SemanticsProperties.Disabled !in visibility.config)
                demand("selection", index == target, n.config[SemanticsProperties.Selected])
            }
            recorded.addAll(controls)
            recorded.forEach(::frame)
            val flags = recorded.map { SemanticsProperties.Disabled in it.config }
            val boxes = controls.map(::raw)
            val peers = controls.map { it.touchBoundsInRoot.intersect(viewport) }
            frame(n)
            val windowBox = n.boundsInWindow
            if (priorSample != null) {
                val old = priorSample
                demand("projection", old.projection, projection)
                demand("same root and progress", true, old.root === child && old.row === row)
                demand("same command", true, sameNode(old.receiver, n))
                demand("parts", old.parts.size, recorded.size)
                for (i in recorded.indices) demand("part $i", true, sameNode(old.parts[i], recorded[i]))
                demand("all permissions", old.disabled, flags)
                val shiftY = old.paint.top - paint.top
                val shiftX = old.paint.left - paint.left
                fun directed(want: Float, got: Float) = if (want == 0f) got == 0f else want * got >= 0f
                demand("Y requested=$dy observed=$shiftY", true, directed(dy, shiftY))
                demand("X requested=$dx observed=$shiftX", true, directed(dx, shiftX))
                for ((i, item) in controls.withIndex()) {
                    val movesX = rail != null && generateSequence(item.parent) { it.parent }.any { sameNode(it, rail) }
                    val shift = Offset(if (movesX) -shiftX else 0f, -shiftY)
                    demand("part displacement $i", old.boxes[i].translate(shift), boxes[i])
                }
                if (shiftY == 0f && shiftX == 0f) {
                    demand("direct", old.direct, direct)
                    demand("window", old.windowBox, windowBox)
                    demand("hit", old.hit, hit)
                    demand("track", true, old.input == input)
                    demand("peer hits", old.peers, peers)
                }
            }
            if (use) {
                demand("full paint", paint, n.boundsInRoot.intersect(clip))
                demand("direct viewport", paint, paint.intersect(direct))
                demand("whole window", paint.translate(win), windowBox)
                demand("positive", true, !paint.isEmpty && minimum > 0f)
                if (!passive) demand("full hit", true, hit.width >= minimum && hit.height >= minimum &&
                    hit.intersect(paint) == paint)
                onScreen("paint", paint)
                if (!passive) onScreen("hit", hit)
                if (input != null) {
                    demand("track clip", input, n.layoutInfo.coordinates.boundsInRoot().intersect(clip))
                    demand("track size", true, input.width > 240f && input.height > 16f)
                    onScreen("track", input)
                    for (f in listOf(.05f, .375f, .75f)) {
                        val point = Offset(input.left + f * input.width, input.center.y)
                        demand("track $f", true, paint.contains(point) && input.contains(point) && hit.contains(point))
                    }
                }
                for (i in controls.indices) {
                    if (!passive && !sameNode(n, controls[i])) demand("peer $i hit=${peers[i]}", true,
                        peers[i].isEmpty || !peers[i].overlaps(hit))
                }
                demand("Saving Row clear", true, overlay == null || !overlay.overlaps(if (passive) paint else hit))
            }
            liveScene()
            val pending = checkNotNull(engine).hasPendingWork
            if (busy) {
                demand("same draw interval", stamp, view.drawingTime)
                demand("same draw root", stamp, child.drawingTime)
            }
            return Landing(projection, child, row, n, column, rail, recorded, flags,
                paint, hit, input, direct, peers, boxes, windowBox, stamp, pending)
        }

        // Each receipt belongs to one concrete mounted control. The selector
        // transform runs on Main and never invokes a test rule recursively.
        private fun landed(
            name: String, match: SemanticsMatcher, enabled: Boolean,
            horizontal: Boolean = false, range: Boolean = false, passive: Boolean = false
        ): FirstInput {
            val busy = !enabled
            val cap = minOf(end, now() + 10_000L)
            val first = FirstInput(cap)
            val startDoc = expected
            val startIndex = target
            val startHistory = history
            val startRevision = serial
            fun gateHere(where: String) {
                gate("$name $where", first.active())
                check(expected === startDoc && startIndex == target && startHistory === history &&
                    startRevision == serial) { "Rebound control at $where" }
                if (busy) holding(where)
            }
            fun <T> timed(where: String, body: () -> T): T {
                gateHere("$where before")
                val result = call("$name $where", body)
                gateHere("$where returned")
                return result
            }
            fun sample(where: String, before: Landing? = null, dy: Float = 0f,
                       dx: Float = 0f, use: Boolean = false): Landing {
                clearAtInput("$name $where", cap)
                var measured: Landing? = null
                val current = match and SemanticsMatcher("current $where owner") { n ->
                    gateHere("$where Main")
                    check(measured == null) { "Repeated $where receiver" }
                    val sampled = inspect(name, n, enabled, horizontal, range, busy, passive, before, dy, dx, use)
                    measured = sampled
                    route += " draw=${sampled.draw} pending=${sampled.pending} hit=${sampled.hit}"
                    gateHere("$where Main checked")
                    true
                }
                timed("$where unique") { ui.onNode(current).fetchSemanticsNode() }
                return checkNotNull(measured)
            }
            fun awaitAxis(label: String, from: Landing, dy: Float = 0f, dx: Float = 0f): Landing {
                val journey = Travel(dy, dx)
                val pair = DrawPair(busy)
                var previous = from
                // First observation is a watermark only. The exact command and
                // its peers must match even if the scroll has not started yet.
                if (busy) pair.observe(from.draw, from.pending, false)
                movement = "$name $label wanted=($dy,$dx) $pair no return"
                settle("$name $label", cap) { p ->
                    val earlier = previous
                    val fromState = if (busy) writerState() else "idle route"
                    p.detail = "$label wanted=($dy,$dx) $pair before=$fromState"
                    movement = "$name " + p.detail + " projection pending"
                    val current = p.read("current projection") { sample(label, earlier, dy, dx) }
                    val y = from.paint.top - current.paint.top
                    val x = from.paint.left - current.paint.left
                    p.detail += " actual=($y,$x) draw=${current.draw} pending=${current.pending} " +
                        "hit=${current.hit} progress=${current.projection.progress}"
                    movement = "$name " + p.detail
                    val arrived = journey.advance(y, x)
                    val state = pair.observe(current.draw, current.pending, arrived)
                    val decision = movement + " state=$state"
                    movement = "$decision after=unobserved"
                    p.detail = movement
                    previous = current
                    gateHere("$label validated")
                    val after = if (busy) writerState() else "idle route"
                    movement = "$decision after=$after"
                    p.detail = movement
                    p.eq("landed", "pair", state)
                }
                gateHere("$label accepted")
                return previous
            }
            fun move(origin: Landing, x: Boolean, delta: Float) {
                val axis = if (x) checkNotNull(origin.rail) else origin.column
                val reverse = if (x) origin.projection.reverseX else origin.projection.reverseY
                val signed = if (reverse) -delta else delta
                val direction = if (x) "horizontal" else "vertical"
                val which = owned and SemanticsMatcher("$direction command owner") { current ->
                    if (current.id != axis.id) false else {
                        gateHere("scroll receiver")
                        check(sameNode(axis, current))
                        val control = descendants(current).single { match.matches(it) }
                        inspect(name, control, enabled, horizontal, range, busy, passive, origin, 0f, 0f, false)
                        gateHere("scroll verified")
                        true
                    }
                }
                timed("$direction move $signed") {
                    dispatch("$name $direction") {
                        gateHere("before scroll")
                        ui.onNode(which).performSemanticsAction(SemanticsActions.ScrollBy) { scroll ->
                            gateHere("scroll issue")
                            val accepted = if (x) scroll(signed, 0f) else scroll(0f, signed)
                            check(accepted) { "Rejected $direction $signed" }
                            gateHere("scroll returned")
                        }
                    }
                }
                timed("$direction idle") { ui.waitForIdle() }
            }
            val initial = sample("initial")
            val frame = initial.projection
            val viewport = frame.viewport
            val min = kotlin.math.floor(48f * frame.scale + .5f)
            val pad = if (passive) 0f else maxOf(0f, (min - initial.paint.height) / 2f)
            val top = initial.paint.top - pad
            val bottom = initial.paint.bottom + pad
            val blocked = frame.progress
            val crosses = blocked != null && (horizontal ||
                initial.paint.left < blocked.right && initial.paint.right > blocked.left)
            val lower = if (crosses) maxOf(viewport.top, checkNotNull(blocked).bottom) else viewport.top
            val already = top >= viewport.top && bottom <= viewport.bottom &&
                (!crosses || blocked == null || bottom <= blocked.top || top >= blocked.bottom)
            val dy = when {
                already -> 0f
                top < lower -> kotlin.math.floor(top - lower)
                bottom > viewport.bottom -> kotlin.math.ceil(bottom - viewport.bottom)
                else -> 0f
            }
            if (dy != 0f) move(initial, false, dy)
            val raised = if (dy == 0f) sample("vertical", initial)
                else awaitAxis("vertical", initial, dy = dy)
            check(raised.paint.top >= viewport.top && raised.paint.bottom <= viewport.bottom)
            val left = raised.paint.left - raised.direct.left
            val right = raised.paint.right - raised.direct.right
            val dx = when {
                !horizontal -> 0f
                left < 0f && right < 0f -> maxOf(left, right)
                left > 0f && right > 0f -> minOf(left, right)
                else -> 0f
            }
            if (dx != 0f) move(raised, true, dx)
            val stable = if (busy || dx != 0f) awaitAxis("horizontal", raised, dx = dx) else raised
            val landedSample = sample("landed", stable, use = true)
            val ready = sample("pre-use", landedSample, use = true)
            val node = ui.onNode(match and SemanticsMatcher("current unobscured command") { current ->
                if (closing) {
                    // Only mandatory cancellation may reuse this handle during drain.
                    check(sameNode(ready.receiver, current) && current.root === ready.receiver.root)
                } else {
                    gateHere("action entry")
                    inspect(name, current, enabled, horizontal, range, busy, passive, ready, 0f, 0f, true)
                    gateHere("action checked")
                }
                true
            })
            timed("visible") { node.assertIsDisplayed() }
            if (!passive) timed("permission") { if (enabled) node.assertIsEnabled() else node.assertIsNotEnabled() }
            keep("$name signed reveal requested dy=$dy dx=$dx")
            gateHere("landing exit")
            first.node = node
            return first
        }

        private fun clearAtInput(where: String, cap: Long = end) {
            gate("$where overlay entry", cap)
            val overlays = call("$where overlays") { count(isPopup() or isDialog()) }
            check(overlays == 0) { "$where popup/dialog count expected=0 observed=$overlays" }
            gate("$where overlay return", cap)
        }

        private fun propertiesButton(enabled: Boolean): FirstInput {
            val button = landed("properties", properties, enabled, horizontal = true)
            if (enabled) settled("same selection after two-axis reveal")
            else heldFrames("same selection after two-axis reveal")
            return button
        }

        private fun show(name: String, matcher: SemanticsMatcher, scroll: Boolean = true,
                         popup: Boolean = false): SemanticsNodeInteraction {
            val node = ui.onNode(matcher)
            if (scroll) dispatch("scroll $name", popup) { node.performScrollTo() }
            call("display $name") { full(name, node) }
            return node
        }

        private fun dispatch(
            name: String, popup: Boolean = false, initial: FirstInput? = null,
            release: FirstInput? = null, action: () -> Unit
        ) {
            val id = (++sequence).toString() + "/" + name
            command = "$id before"
            if (initial != null) check(initial.returnedAt == null && release == null)
            if (release != null) check(release.returnedAt != null && contact === release.node)
            val limit = initial?.cap ?: end
            val timing = if (initial != null || release != null)
                InputCut("$scenario $id", limit, end).also { inputCuts.add(it) } else null
            live("$id owner", focus = !popup)
            gate("$id admission", limit, stamp = { timing?.admission = it })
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
            val at = gate(command, limit, stamp = { timing?.returned = it })
            keep(command)
            initial?.returnedAt = at
        }

        private fun touch(name: String, initial: FirstInput, enabled: Boolean = true) =
            touch(name, initial.node, enabled, initial = initial)

        private fun touch(name: String, node: SemanticsNodeInteraction, enabled: Boolean = true,
                          popup: Boolean = false, initial: FirstInput? = null) {
            call("$name eligibility") {
                if (enabled) node.assertIsEnabled() else node.assertIsNotEnabled()
                full(name, node)
            }
            dispatch(name, popup, initial = initial) {
                if (!popup) clearAtInput(name, initial?.cap ?: end)
                node.performTouchInput {
                    if (!enabled) holding("$name at touch")
                    gate("$name center", initial?.cap ?: end)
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
            permitted = serial + 1
            touch(label, show(label, matcher, scroll = false))
            val emitted = published(label)
            check(emitted === to.document) { "$label did not publish the exact recorded document" }
            history = if (undo) ProHistory(from.dropLast(1), history.redo + prior)
                else ProHistory(history.undo + prior, from.dropLast(1))
            expected = emitted
            serial++
            settled("after $label")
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
        private fun measure(knob: SemanticsNodeInteraction): Track = call("measure slider") {
            val n = knob.fetchSemanticsNode()
            ui.runOnUiThread {
                check(placed(n))
                val visible = n.boundsInRoot
                check(visible == raw(n) && !visible.isEmpty) { "Clipped slider ${raw(n)} vs $visible" }
                val inner = n.layoutInfo.coordinates
                val start = inner.positionInRoot()
                val input = Rect(start.x, start.y, start.x + inner.size.width, start.y + inner.size.height)
                val box = inner.boundsInRoot()
                check(box == input && box.width > 240f && box.height > 16f) {
                    "Slider input wanted=$input actual=$box"
                }
                Track(visible, box)
            }
        }

        private fun count(m: SemanticsMatcher) = ui.onAllNodes(m).fetchSemanticsNodes().size
        private val dialog get() = hasAnyAncestor(isDialog())
        private val choice get() = hasAnyAncestor(menu)
        private val rowA get() = deck and hasTestTag("pro-layer-0") and hasText("A") and
            hasText("Shape · Normal · 100%")
        private val rowB get() = deck and hasTestTag("pro-layer-1") and hasText("B") and
            hasText("Shape · Normal · 0%")
        private val saving = "Saving project…"
        private val wrong = "Opening images…"
        private val busyReason = "Finish the current operation to change this layer."
        private val failure = "Could not save. Check available storage and retry."
        private val success = "Editable Pro project saved"
        private var staleRow: (() -> Boolean)? = null
        private var staleOpen: (() -> Boolean)? = null
        private var staleMode: (() -> Boolean)? = null
        private var staleOpacity: ((Float) -> Boolean)? = null
        private var activeWindow = -1

        private fun anchored(p: Sample, node: SemanticsNodeInteraction): Pair<Int, android.graphics.Rect> {
            clearAtInput("native anchor", checkNotNull(window).deadline)
            val n = p.read("Compose target") { node.fetchSemanticsNode() }
            return p.read("window anchor") {
                ui.runOnUiThread {
                    check(owner(p)) { p.values() }
                    val box = n.boundsInRoot
                    val child = n.root as? android.view.View ?: error("No platform root")
                    check(placed(n) && box == raw(n) && box.width > 2 && box.height > 2) {
                        "Clipped command wanted=" + raw(n) + " actual=" + box
                    }
                    check(child.parent === view && child === view.getChildAt(0) && view.childCount == 1 &&
                        child.windowToken === token && child.hasWindowFocus() && child.isShown)
                    val pos = IntArray(2)
                    child.getLocationOnScreen(pos)
                    check(n.positionOnScreen == box.topLeft + Offset(pos[0].toFloat(), pos[1].toFloat()))
                    val handle = checkNotNull(view.createAccessibilityNodeInfo())
                    val id = try { handle.windowId } catch (t: Throwable) {
                        fail(t, "window ID")
                    } finally { attempt("release window info") { handle.recycle() } }
                    check(id >= 0)
                    if (activeWindow == -1) activeWindow = id
                    check(activeWindow == id)
                    id to android.graphics.Rect(pos[0] + box.left.roundToInt(), pos[1] + box.top.roundToInt(),
                        pos[0] + box.right.roundToInt(), pos[1] + box.bottom.roundToInt())
                }
            }
        }

        private fun same(a: android.graphics.Rect, b: android.graphics.Rect): Boolean = a == b

        // Exactly one current platform peer. No action or partial inventory may be retried.
        private fun native(label: String, input: FirstInput, enable: Boolean, range: Boolean = false) {
            val node = input.node
            if (enable) node.assertIsEnabled() else node.assertIsNotEnabled()
            node.assertIsDisplayed()
            val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
            val action = if (range) AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id
                else AccessibilityNodeInfo.ACTION_CLICK
            val args = if (range) Bundle().apply {
                putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, .75f)
            } else null
            // Native is terminal for this interaction. On a new receiver both deadlines apply.
            settle("native $label enabled=$enable", input.active()) { p ->
                val before = anchored(p, node)
                val handles = ArrayList<AccessibilityNodeInfo>()
                try {
                    val root = p.read("native root") { automation.rootInActiveWindow }
                    if (!p.eq("root", true, root != null)) return@settle false
                    handles.add(checkNotNull(root))
                    if (!p.eq("window", before.first, root.windowId)) return@settle false
                    var i = 0
                    val candidates = ArrayList<Int>()
                    val parents = arrayListOf(-1)
                    fun named(h: AccessibilityNodeInfo): Boolean {
                        val text = h.text?.toString().orEmpty()
                        return if (range) h.contentDescription?.toString() == label
                        else text == label || (label == "A" && text == "A\nShape · Normal · 100%")
                    }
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
                        if (range) peer.rangeInfo != null
                        else peer.isClickable || peer.actionList.any { it.id == action } ||
                            (!peer.isEnabled && same(bounds(peer), before.second))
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
                        !p.eq("id", before.first, h.windowId) || !p.eq("bounds", true, same(before.second, actual)) ||
                        !p.eq("native enabled", enable, h.isEnabled) ||
                        !p.eq("advertised", enable, h.actionList.any { it.id == action })) return@settle false
                    if (range && !p.eq("native range", true, h.rangeInfo?.current == 0f)) return@settle false
                    val after = anchored(p, node)
                    check(after == before) { "Changed owner or geometry" }
                    if (!enable) holding("native $label")
                    val w = checkNotNull(window)
                    // Use the same sample's return clock even on equality or late completion.
                    val cut = InputCut("$scenario native $label sample", w.deadline, end)
                    inputCuts.add(cut)
                    p.nativeInput = cut
                    gate("native action $label", w.deadline, stamp = { cut.admission = it })
                    command = "native $label admitted"
                    val result = p.read("invoke $label") { h.performAction(action, args) }
                    command = "native $label returned=$result"
                    if (!enable) holding("native $label returned")
                    keep(command)
                    check(p.eq("native handled", enable, result)) { p.values() }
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

        private fun holding(where: String) {
            lockEvidence = writerState()
            check(requested == 1 && starts.get() == 1 && finishes.get() == 0 &&
                entered.get() && !closing && inFlight.get() && !resume.isCompleted && written == null &&
                !acknowledged && returnedRef == null && firstOwner != null && firstOwner === savedOwner &&
                firstIntent != null && firstIntent === savedIntent && expected === dirty && history === seed.history &&
                target == 1 && open == propertyStart && serial == 0 &&
                firstOwner?.selectedLayer == 1 && firstOwner?.layerPropertiesOpen == propertyStart) {
                "Lost held Update at $where $lockEvidence"
            }
        }

        private fun clearOverlay(p: Sample): Boolean {
            val choices = p.read("Blend popup") { count(menu) }
            check(p.eq("unexpected Blend", 0, choices)) { p.values() }
            return p.eq("popup count", 0, p.read("popups") { count(isPopup()) })
        }

        // The private Recomposer may still have pending work. Sample it, but
        // do not attribute the pending bit to a specific animation. A draw time
        // from before the hold can only be the watermark, never the first vote.
        private fun heldFrames(where: String) {
            val pair = DrawPair(true)
            val cap = minOf(end, now() + 10_000L)
            var previous: Landing? = null
            var firstRead = "none"
            val receipt = writerState()
            heldReport = "$where no sample entry=$receipt"
            settle("$where held", cap) { p ->
                holding("$where before")
                val prior = previous
                val entry = writerState()
                val contactAtEntry = contact
                heldReport = "$where $pair current=incomplete before=$entry firstRead=$firstRead"
                clearAtInput("$where before", cap)
                var seen: Landing? = null
                val receiver = if (propertyStart) slider else rowB
                val checkFrame = receiver and SemanticsMatcher("live held owner") { node ->
                    gate("held Main entry", cap)
                    check(seen == null) { "Ambiguous held receiver" }
                    val current = inspect(where, node, false, false, propertyStart,
                        true, false, prior, 0f, 0f, false)
                    p.detail = "draw=${current.draw} pending=${current.pending} " +
                        "receiver=${current.receiver.id} progress=${current.projection.progress}"
                    seen = current
                    gate("held Main return", cap)
                    true
                }
                p.read("held hierarchy") { ui.onNode(checkFrame).fetchSemanticsNode() }
                gate("held hierarchy returned", cap)
                clearAtInput("$where after", cap)
                holding("$where after")
                val current = checkNotNull(seen)
                check(contact === contactAtEntry) { "Contact changed during hold" }
                val state = pair.observe(current.draw, current.pending, true)
                previous = current
                heldReport = "$where $state $pair " + p.detail + " before=$entry after=" + writerState()
                if (state == "anchor") firstRead = heldReport
                heldReport += " firstRead=$firstRead"
                p.detail = heldReport
                p.eq("fresh held readings", "pair", state)
            }
            holding("$where eligible")
            keep(heldReport)
            gate("$where held exit", cap)
        }

        private fun held(where: String) {
            holding(where)
            heldFrames(where)
            call("held UI $where") {
                val p = Sample()
                check(clearOverlay(p) && p.eq("dialogs", 0, count(isDialog()))) { p.values() }
                ui.onNode(owned and hasText(saving)).assertIsDisplayed()
                check(count(hasText(wrong) or staleForm) == 0 && count(hasText(success)) == 0)
                check(count(deck and hasText("Locked", substring = true)) == 0)
                check(count(deck and hasText(busyReason)) == if (propertyStart) 1 else 0)
                if (propertyStart) {
                    check(count(deck and hasTestTag("pro-layer-properties-target") and hasText("B")) == 1)
                    ui.onNode(mode).assertIsNotEnabled()
                    val thumb = ui.onNode(slider).assertIsNotEnabled()
                    check(progress(thumb) == 0f)
                } else {
                    ui.onNode(rowB).assertIsSelected().assertIsNotEnabled()
                    ui.onNode(rowA).assertIsNotEnabled()
                    ui.onNode(properties).assertIsNotEnabled()
                }
            }
            holding(where)
        }

        private fun stale(label: String, action: () -> Boolean) {
            held("before $label")
            dispatch("retained $label") {
                ui.runOnUiThread {
                    val p = Sample()
                    check(owner(p) && matches(p, document.value, session.value, documents.size)) { p.values() }
                    holding(label)
                    gate("retained $label")
                    val reported = action()
                    keep("direct $label returned=$reported")
                    gate("retained $label returned")
                    holding("retained $label returned")
                    check(matches(p, document.value, session.value, documents.size)) { p.values() }
                }
            }
            held("after $label")
        }

        private fun row(index: Int): FirstInput =
            landed(if (index == 0) "row A" else "row B", if (index == 0) rowA else rowB,
                enabled = !(requested == 1 && !resume.isCompleted))

        private fun selectB() {
            check(!open && target == 0 && expected === dirty)
            row(0).node.assertIsEnabled().assertIsSelected()
            val ready = row(1)
            ready.node.assertIsEnabled()
            check(!ready.node.fetchSemanticsNode().config[SemanticsProperties.Selected])
            touch("zero B", ready)
            target = 1
            settled("zero B selected")
            row(1).node.assertIsEnabled().assertIsSelected()
            show("B still visible", deck and hasTestTag("pro-layer-visibility-1") and
                hasContentDescription("Hide B")).assertIsEnabled()
        }

        private fun panel() {
            touch("open properties", propertiesButton(true))
            open = true
            settled("open B properties")
            show("properties target", deck and hasTestTag("pro-layer-properties-target") and hasText("B"))
            show("zero guidance", deck and hasText("Raise this layer's opacity to preview blending."))
            check(progress(show("opacity", slider).assertIsEnabled()) == 0f)
        }

        private fun popup(retain: Boolean) {
            settle("Normal and Multiply") { p ->
                p.eq("menus", 1, p.read("menu") { count(menu) }) &&
                    p.eq("Normal", 1, p.read("Normal") { count(choice and hasText("Normal")) }) &&
                    p.eq("Multiply", 1, p.read("Multiply") { count(choice and hasText("Multiply")) })
            }
            if (retain) {
                val item = show("Multiply", choice and hasText("Multiply"), false, true)
                staleMode = checkNotNull(item.assertIsEnabled().fetchSemanticsNode()
                    .config[SemanticsActions.OnClick].action)
            }
            val normal = show("Normal", choice and hasText("Normal"), false, true)
            touch("reselect Normal", normal.assertIsSelected(), popup = true)
            settle("menu exit") { p ->
                p.eq("menus", 0, p.read("menu count") { count(menu) }) &&
                    p.read("owner") { ui.runOnUiThread { owner(p) } }
            }
            settled("Normal unchanged")
        }

        private fun arm() {
            settled("named dirty A")
            selectB()
            if (propertyStart) {
                panel()
                staleOpacity = checkNotNull(landed("enabled slider", slider, true, range = true).node.assertIsEnabled()
                    .fetchSemanticsNode().config[SemanticsActions.SetProgress].action)
                val button = landed("enabled mode", mode, true)
                button.node.assertIsEnabled()
                staleOpen = checkNotNull(button.node.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                touch("open choices", button)
                popup(true)
            } else {
                staleRow = checkNotNull(row(0).node.assertIsEnabled().fetchSemanticsNode()
                    .config[SemanticsActions.OnClick].action)
            }
            settled("capture before Update")
            check(!acknowledged && requested == 0 && serial == 0 && history == seed.history)
            trackB = true
            trackPanel = true
            scratch.verify(prior, initial)
            val options = owned and hasTestTag("workspace-options")
            touch("Options", show("Options", options, false))
            val saveButton = hasAnyAncestor(isPopup()) and hasTestTag("workspace-command-save") and
                hasText("Save project")
            val button = show("Save project", saveButton, popup = true)
            requested = 1
            touch("Save project", button, popup = true)
            settle("held named Update") { p ->
                val observation = checkNotNull(window)
                if (observation.count == 1) writerWindows.add(observation)
                val cut = WriterCut(scenario, observation.deadline, end)
                p.writerCut = cut
                p.detail = writerState()
                p.eq("captured", true, entered.get()) && p.eq("starts", 1, starts.get()) &&
                    p.eq("in flight", true, inFlight.get()) && p.eq("finished", 0, finishes.get()) &&
                    p.eq("release", false, resume.isCompleted) && heldInventory(p, cut)
            }
            held("writer entered")
            scratch.verify(prior, initial)
        }

        private fun heldInventory(p: Sample, cut: WriterCut): Boolean {
            // These three elapsed observations are diagnostic only. The original sample
            // return and postcheck still decide timeliness under the same absolute limit.
            cut.eligible = now()
            val roles = listOf(menu, isPopup(), isDialog(), owned and hasText(saving))
            val totals = IntArray(roles.size)
            val errors = arrayOfNulls<Throwable>(roles.size)
            val census = SemanticsMatcher("all held Update roots") { node ->
                check(Looper.myLooper() === Looper.getMainLooper())
                // Count independently across roots. Resolve predicate errors only when
                // the original short-circuit order would reach their respective role.
                for (i in roles.indices) {
                    if (errors[i] == null) {
                        try {
                            if (roles[i].matches(node)) totals[i]++
                        } catch (t: Throwable) {
                            errors[i] = t
                        }
                    }
                }
                true
            }
            p.read("complete merged inventory") { ui.onAllNodes(census).fetchSemanticsNodes() }
            cut.inventory = now()
            fun observed(i: Int, name: String): Int = p.read(name) {
                errors[i]?.let { throw it }
                totals[i]
            }
            check(p.eq("unexpected Blend", 0, observed(0, "Blend popup"))) { p.values() }
            if (!p.eq("popup count", 0, observed(1, "popups")) ||
                !p.eq("dialogs", 0, observed(2, "dialogs")) ||
                !p.eq("Saving project", 1, observed(3, "progress"))) return false
            val current = p.read("owner") { ui.runOnUiThread { owner(p) } }
            cut.owner = now()
            return current
        }

        private fun testList() {
            val first = this.row(0)
            val row = first.node.assertIsNotEnabled()
            check(!row.fetchSemanticsNode().config[SemanticsProperties.Selected])
            dispatch("hold disabled A", initial = first) {
                clearAtInput("hold disabled A", first.cap)
                row.performTouchInput {
                    holding("down A")
                    gate("A down", first.cap)
                    contact = row
                    down(center)
                }
            }
            held("A contact")
            dispatch("release disabled A", release = first) {
                clearAtInput("release disabled A")
                row.performTouchInput {
                    holding("up A")
                    gate("A up")
                    up()
                }
                contact = null
            }
            held("A touch")
            native("A", first, false)
            held("A native")
            stale("select A", checkNotNull(staleRow))
            staleRow = null
            touch("disabled properties", propertiesButton(false), false)
            held("disabled properties")
        }

        private fun testProperties() {
            touch("disabled list return", landed("return", deck and hasText("Layer list"), false), false)
            held("disabled list return")
            landed("operation reason", deck and hasText(busyReason), false, passive = true)
            val blend = landed("disabled mode", mode, false)
            touch("disabled mode", blend, false)
            held("mode touch")
            native("Blend mode: Normal", blend, false)
            held("mode native")
            stale("B Multiply", checkNotNull(staleMode))
            staleMode = null
            drag(false)
            held("disabled opacity")
            native("Layer opacity", landed("disabled slider", slider, false, range = true), false, range = true)
            held("opacity native")
            val action = checkNotNull(staleOpacity)
            stale("B opacity") { action(.75f) }
            staleOpacity = null
            // The popup can be latent during busy. Never dismiss it to manufacture a clean retry.
            stale("B choices", checkNotNull(staleOpen))
            staleOpen = null
        }

        // One merged-tree pass per existing observation. Count Text entries, not matching nodes.
        // In particular, a field value or a bare reason plus a second instruction cannot qualify.
        private val fixedFailure = "$failure The name is fixed here. To choose another, cancel and use Save project as."
        private val pendingFailure = "$failure The project name is fixed for this save."
        private val pendingSave = "$saving The project name is fixed for this save."
        private val staleForm get() = hasText(failure) or hasText(fixedFailure) or hasText(pendingFailure) or
            hasText(pendingSave) or hasText("Save Pro project")
        private var firstDialog: SemanticsNode? = null
        private var firstSubmit: SemanticsNode? = null

        private fun visibleInDialog(n: SemanticsNode): Boolean {
            val window = n.root as? android.view.View ?: return false
            if (!placed(n) || n.boundsInWindow.isEmpty || !window.isAttachedToWindow ||
                !window.isShown || !window.hasWindowFocus() || window.findViewTreeLifecycleOwner() !== activity ||
                generateSequence(n.layoutInfo) { it.parentInfo }.any { !it.isPlaced }) return false
            val clip = android.graphics.Rect()
            if (!window.getGlobalVisibleRect(clip)) return false
            val origin = IntArray(2)
            window.getLocationInWindow(origin)
            val box = n.boundsInRoot.translate(Offset(origin[0].toFloat(), origin[1].toFloat()))
            return !box.intersect(Rect(clip.left.toFloat(), clip.top.toFloat(),
                clip.right.toFloat(), clip.bottom.toFloat())).isEmpty
        }

        private fun fixedForm(p: Sample): Boolean {
            var sheet: SemanticsNode? = null
            var submit: SemanticsNode? = null
            var sheets = 0
            var popups = 0
            var menus = 0
            var title = 0
            var description = 0
            var bare = 0
            var pending = 0
            var progress = 0
            var completed = 0
            var labels = 0
            var fields = 0
            var saves = 0
            var cancels = 0
            var named = false
            var disabled = false
            var label = false
            var saveActive = false
            var cancelActive = false
            var visible = true
            var current = true
            var ownedForm = false
            var dialogHost: android.view.View? = null
            var formHost: android.view.View? = null
            fun recipient(n: SemanticsNode) {
                val hostView = n.root as? android.view.View
                if (formHost == null) formHost = hostView
                current = current && hostView != null && hostView === formHost
                visible = visible && visibleInDialog(n)
            }
            val probe = SemanticsMatcher("current fixed Update form") { n ->
                check(Looper.myLooper() === Looper.getMainLooper())
                val config = n.config
                val items = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
                if (isPopup().matches(n)) popups++
                if (menu.matches(n)) menus++
                if (isDialog().matches(n)) {
                    sheets++
                    sheet = n
                    dialogHost = n.root as? android.view.View
                    current = current && (firstDialog?.let { n.root === it.root && sameNode(it, n) } != false)
                    ownedForm = visibleInDialog(n) && !view.hasWindowFocus() && owner(p, false) &&
                        matches(p, document.value, session.value, documents.size)
                }
                val inside = dialog.matches(n)
                val field = SemanticsProperties.EditableText in config
                val button = config.getOrNull(SemanticsProperties.Role) == Role.Button
                val hasTitle = items.count { it == "Save Pro project" }
                val hasFailure = items.count { it == fixedFailure }
                title += hasTitle
                description += hasFailure
                if (hasText(failure).matches(n)) bare++
                if (hasText(pendingFailure).matches(n)) pending++
                if (hasText(saving).matches(n) || hasText(pendingSave).matches(n)) progress++
                if (hasText(success).matches(n)) completed++
                if (hasTitle + hasFailure > 0) {
                    current = current && inside && !field && !button
                    recipient(n)
                }
                if (inside) {
                    val saveCount = items.count { it == "Save" }
                    val cancelCount = items.count { it == "Cancel" }
                    val nameCount = items.count { it == "Name" }
                    labels += nameCount
                    saves += saveCount
                    cancels += cancelCount
                    if (field || saveCount + cancelCount > 0) {
                        recipient(n)
                    }
                    if (field) {
                        fields++
                        named = config[SemanticsProperties.EditableText].text == name &&
                            config.getOrNull(SemanticsProperties.InputText)?.text == name
                        disabled = SemanticsProperties.Disabled in config &&
                            config.getOrNull(SemanticsProperties.IsEditable) == false
                        label = nameCount == 1
                    }
                    if (saveCount + cancelCount > 0) {
                        val active = button && !field && items.size == 1 &&
                            SemanticsProperties.Disabled !in config &&
                            config.getOrNull(SemanticsActions.OnClick)?.action != null
                        if (saveCount > 0) {
                            submit = n
                            saveActive = active
                            current = current && (firstSubmit?.let { n.root === it.root && sameNode(it, n) } != false)
                        }
                        if (cancelCount > 0) cancelActive = active
                    }
                }
                true
            }
            p.read("fixed form inventory") { ui.onAllNodes(probe).fetchSemanticsNodes() }
            val root = sheet
            val button = submit
            p.detail = writerState() + " title=$title settled=$description bare=$bare exporting=$pending" +
                " saving=$progress success=$completed fields=$fields label=$labels exact=$named" +
                " disabled=$disabled save=$saves/$saveActive cancel=$cancels/$cancelActive visible=$visible"
            check(p.eq("unexpected Blend", 0, menus)) { p.values() }
            if (!p.eq("dialogs", 1, sheets) || root == null) return false
            if (firstDialog == null) firstDialog = root
            check(p.eq("same form and recipients", true, current && (formHost == null || formHost === dialogHost))) {
                p.values()
            }
            val ok = p.eq("popup count", 0, popups) && p.eq("title", 1, title) &&
                p.eq("combined reason", 1, description) && p.eq("bare", 0, bare) &&
                p.eq("exporting", 0, pending) && p.eq("saving", 0, progress) &&
                p.eq("success", 0, completed) && p.eq("fields", 1, fields) &&
                p.eq("Name", 1, labels) && p.eq("field label", true, label) &&
                p.eq("exact name", true, named) && p.eq("fixed", true, disabled) &&
                p.eq("Save", 1, saves) && p.eq("Save enabled button", true, saveActive) &&
                p.eq("Cancel", 1, cancels) && p.eq("Cancel enabled button", true, cancelActive) &&
                p.eq("shown", true, visible) && p.eq("current owner", true, ownedForm) &&
                p.eq("unwritten", true, written == null && returnedRef == null)
            if (ok && firstSubmit == null) firstSubmit = checkNotNull(button)
            return ok
        }

        private fun refuseAndRetry() {
            check(name.length == 21 && name == prior.name)
            held("last held sample")
            scratch.verify(prior, initial)
            holding("before release")
            gate("release refused Update")
            check(resume.complete(Unit))
            settle("storage refusal") { p ->
                p.detail = writerState()
                clearOverlay(p) && p.eq("starts", 1, starts.get()) &&
                    p.eq("returned", 1, finishes.get()) && p.eq("in flight", false, inFlight.get()) &&
                    fixedForm(p)
            }
            val retained = checkNotNull(firstSubmit)
            val retry = dialog and hasText("Save") and SemanticsMatcher("same available Save button") { n ->
                n.root === retained.root && sameNode(retained, n) &&
                    n.config.getOrNull(SemanticsProperties.Role) == Role.Button &&
                    n.config.getOrNull(SemanticsActions.OnClick)?.action != null &&
                    SemanticsProperties.Disabled !in n.config && visibleInDialog(n)
            }
            fun refused() {
                call("existing refused form") {
                    val p = Sample()
                    check(fixedForm(p)) { p.values() }
                    ui.onNode(retry).assertIsDisplayed().assertIsEnabled()
                }
            }
            refused()
            scratch.verify(prior, initial)
            refused()
            requested = 2
            val button = ui.onNode(retry).assertIsDisplayed().assertIsEnabled()
            dispatch("same form Save", popup = true) {
                val p = Sample()
                check(fixedForm(p)) { p.values() }
                button.performTouchInput {
                    gate("same form Save press")
                    contact = button
                    click(center)
                }
                contact = null
            }
            var observed: NamedProjectRef? = null
            var titleProofs = 0
            settle("Update acknowledgment") { p ->
                p.titleChecks = titleProofs
                p.enclosing = "matcher"
                // Capture the completed handback before matching the notice.
                // The subsequent display query must never repair a premature hit.
                fun proven(ref: NamedProjectRef?): NamedProjectRef {
                    val started = starts.get()
                    val finished = finishes.get()
                    val active = inFlight.get()
                    val record = written
                    p.detail = "started=$started finished=$finished active=$active returned=" +
                        (ref != null) + " expectedVersion=" + (ref == wantedRef) +
                        " exactWrite=" + (ref != null && record === ref)
                    check(p.eq("starts", 2, started) && p.eq("finishes", 2, finished) &&
                        p.eq("in flight", false, active) && p.eq("returned expected project", true, ref == wantedRef) &&
                        p.eq("written", true, record === ref) &&
                        p.eq("same publication", true, observed == null || observed === ref)) { p.values() }
                    return checkNotNull(ref)
                }
                val positive = SemanticsMatcher("owned success after writer return") { node ->
                    val cut = returnedRef
                    if (!hasText(success).matches(node)) false else {
                        observed = proven(cut)
                        val texts = node.config.getOrNull(SemanticsProperties.Text).orEmpty()
                        check(p.eq("success text items", 1, texts.count { it.text == success })) { p.values() }
                        titleProofs++
                        p.titleChecks = titleProofs
                        check(owned.matches(node)) { "Success outside current scene" }
                        true
                    }
                }
                p.enclosing = "scan"
                val notices = p.read("notices") { count(positive) }
                p.enclosing = "count"
                check(p.eq("unique success", true, notices <= 1)) { "success count=$notices" }
                if (notices == 1) {
                    p.enclosing = "display"
                    p.read("shown success") { ui.onNode(positive).assertIsDisplayed() }
                }
                p.enclosing = "retained"
                val ref = observed?.let { proven(returnedRef) }
                if (ref == null) p.detail = writerState()
                p.enclosing = "overlay and notice"
                clearOverlay(p) && p.eq("dialogs", 0, p.read("closed") { this.count(isDialog()) }) &&
                    p.eq("notice observed", true, ref != null) && p.read("live receipt") {
                        p.enclosing = "live"
                        ui.runOnUiThread {
                            check(proven(returnedRef) === ref)
                            val s = session.value
                            val current = s.saveTarget.savedRef
                            check(current == prior || current == ref) { "Unrelated binding after success" }
                            owner(p) && p.eq("ref", true, current == ref) &&
                                p.eq("current", true, document.value === dirty) &&
                                p.eq("clean", false, s.isDirty(dirty))
                        }
                    }
            }
            check(observed != null && observed === returnedRef && written === observed && observed == wantedRef)
            acknowledged = true
            history = ProHistory(history.undo.map { it.copy(saveTarget = boundTarget) },
                history.redo.map { it.copy(saveTarget = boundTarget) })
            settled("both original stacks rebound")
            menuAbsent()
            scratch.verify(checkNotNull(written), dirty)
            val clear = Sample()
            check(clear.eq("stale form or dialog", 0, count(staleForm or isDialog())) &&
                clear.eq("workspace progress", 0, count(hasText(saving))) &&
                clear.eq("busy reason", 0, count(hasText(busyReason)))) { clear.values() }
            trackPanel = false
            trackB = false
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
                ui.runOnUiThread {
                    val measured = n.boundsInRoot
                    val child = n.root as? android.view.View ?: error("No canvas root")
                    check(placed(n) && measured.width > 64 && measured.height > 64 && raw(n) == measured) {
                        "Canvas wanted=" + raw(n) + " actual=" + measured
                    }
                    check(child.parent === view && child === view.getChildAt(0) && view.childCount == 1 &&
                        child.windowToken === token && child.hasWindowFocus() && child.isShown)
                    val pos = IntArray(2)
                    child.getLocationOnScreen(pos)
                    val onScreen = measured.translate(Offset(pos[0].toFloat(), pos[1].toFloat()))
                    check(n.positionOnScreen == onScreen.topLeft)
                    val local = android.graphics.Rect()
                    check(child.getLocalVisibleRect(local) && measured.left >= local.left &&
                        measured.top >= local.top && measured.right <= local.right && measured.bottom <= local.bottom)
                    val display = android.graphics.Rect()
                    child.getWindowVisibleDisplayFrame(display)
                    check(onScreen.left >= display.left && onScreen.top >= display.top &&
                        onScreen.right <= display.right && onScreen.bottom <= display.bottom)
                    measured
                }
            }
        }

        private fun preview(label: String, value: Float = expected.layers[1].opacity,
                            blend: ProBlend = expected.layers[1].blend) {
            val area = canvasBox()
            val side = minOf(area.width, area.height)
            val checkB = color(Color.rgb(204, 80, 144), Color.rgb(96, 160, 64), value, blend == ProBlend.MULTIPLY)
            val checkA = Color.rgb(96, 160, 64)
            val x = area.center.x.toInt()
            val y = area.center.y.toInt()
            val left = (area.center.x - .16f * side).toInt()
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

        private fun drag(allowed: Boolean) {
            val first = landed("B drag", slider, allowed, range = true)
            val knob = first.node
            if (allowed) knob.assertIsEnabled() else knob.assertIsNotEnabled()
            val track = measure(knob)
            val full = track.semantic
            val inner = track.input
            val start = Offset(inner.left + .05f * inner.width, inner.center.y)
            val midway = Offset(inner.left + .375f * inner.width, start.y)
            val finish = Offset(inner.left + .75f * inner.width, start.y)
            for (point in listOf(start, midway, finish)) check(full.contains(point) && inner.contains(point))
            check(call("initial range") { progress(knob) } == 0f)
            if (allowed) settled("before drag") else heldFrames("before drag")
            dispatch("B drag held", initial = first) {
                clearAtInput("B drag held", first.cap)
                knob.performTouchInput {
                    if (!allowed) holding("disabled press")
                    gate("slider down", first.cap)
                    contact = knob
                    down(start - full.topLeft)
                    gate("slider move one", first.cap)
                    moveTo(midway - full.topLeft, delayMillis = 180)
                    gate("slider move two", first.cap)
                    moveTo(finish - full.topLeft, delayMillis = 180)
                }
            }
            var held = Float.NaN
            settle("held B range") { p ->
                val v = p.read("thumb") { progress(knob, p) }
                held = v
                if (allowed) p.eq("range .65..85 observed=$v", true, v in 0.65f..0.85f)
                else p.eq("refused range", 0f, v)
            }
            check(track == measure(knob))
            if (allowed) settled("held document unchanged") else heldFrames("held document unchanged")
            if (allowed) preview("held preview", held) else this.held("disabled progress pressed")
            check(track == measure(knob))
            check(call("stable thumb") { progress(knob) } == held)
            if (allowed) permitted = serial + 1
            dispatch("release B", release = first) {
                clearAtInput("release B")
                knob.performTouchInput {
                    if (!allowed) holding("disabled release")
                    gate("slider up")
                    up()
                }
                contact = null
            }
            if (allowed) acceptOpacity(held) else {
                heldFrames("no opacity edit")
                check(progress(knob) == 0f)
            }
        }

        private fun acceptOpacity(value: Float) {
            val actual = published("B opacity")
            check(value in 0.65f..0.85f && expected === dirty && actual !== dirty &&
                actual == dirty.copy(layers = listOf(a, b.copy(opacity = value))) &&
                actual.layers[0] === a && actual.layers[1].layerId == bid) { "Unrelated edit" }
            history = ProHistory(history.undo + entry(expected), emptyList())
            expected = actual
            serial++
            settled("B only")
            check(progress(show("B edited", slider)) == value)
            preview("B visible")
        }

        private fun healthy() {
            if (open) {
                touch("layer list", landed("list", deck and hasText("Layer list"), true))
                open = false
                settled("list returned")
            }
            row(1).node.assertIsEnabled().assertIsSelected()
            native("A", row(0), true)
            target = 0
            settled("native A selected")
            selectB()
            panel()
            preview("zero B exposes A")
            native("Blend mode: Normal", landed("open Blend", mode, true), true)
            popup(false)
            if (propertyStart) {
                val ready = landed("fresh B range", slider, true, range = true)
                check(progress(ready.node) == 0f)
                permitted = serial + 1
                native("Layer opacity", ready, true, range = true)
                acceptOpacity(.75f)
            } else drag(true)
            val edited = expected
            header(true)
            check(expected === dirty && !session.value.isDirty(expected))
            check(progress(show("B undone", slider)) == 0f)
            preview("Undo restores A")
            header(false)
            check(expected === edited && session.value.isDirty(expected))
            check(progress(show("B redone", slider)) == edited.layers[1].opacity)
            preview("Redo restores B")
            scratch.verify(checkNotNull(written), dirty)
        }

        fun canRetire() = joined && closing && contact == null && !attached.get() && disposed.get() &&
            parent.isCompleted && runner?.isCompleted == true && !inFlight.get() && acknowledged &&
            requested == 2 && starts.get() == 2 && finishes.get() == 2

        private fun close() {
            retirement = "draining $scenario"
            attempt("drain start") { gate(retirement, drain = true) }
            synchronized(admission) { closing = true }
            if (!resume.isCompleted) attempt("abort unreturned Update") { resume.cancel() }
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
                check(starts.get() == finishes.get() && !inFlight.get()) { writerState() }
                gate("joined", drain = true)
                joined = true
            }
            if (fault == null) {
                gate("final owner")
                val p = Sample()
                check(matches(p, document.value, session.value, documents.size)) { p.values() }
                check(disposed.get() && !attached.get() && contact == null && joined)
                check(canRetire())
                gate("scene exit")
            }
        }

        fun release() = scratch.release()

        fun runCase() {
            try {
                gate("$scenario setup")
                mount()
                arm()
                if (propertyStart) testProperties() else testList()
                refuseAndRetry()
                healthy()
                settled("final owner")
                check(serial == 3 && history.undo.size == 2 && history.redo.isEmpty())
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
    fun heldNamedUpdateKeepsZeroLayerAndRestoresEditingAfterRetry() {
        check(Thread.currentThread() === driver && Looper.myLooper() !== Looper.getMainLooper())
        for (name in listOf("list", "properties")) {
            gate("begin $name")
            body = name
            lockEvidence = "$name no writer yet"
            firstWait = null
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
