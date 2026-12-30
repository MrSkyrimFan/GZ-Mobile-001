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
import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.compose.ui.semantics.Role
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ImagePipeline
import com.greenezone.gzphotoeditor.editor.PhotoGeometry
import com.greenezone.gzphotoeditor.editor.PhotoGeometryPlan
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProHistory
import com.greenezone.gzphotoeditor.editor.ProHistoryEntry
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProMaskCoverage
import com.greenezone.gzphotoeditor.editor.ProMaskPoint
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProMaskStroke
import com.greenezone.gzphotoeditor.editor.ProMath
import com.greenezone.gzphotoeditor.editor.ProPaintedMask
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProRaster
import com.greenezone.gzphotoeditor.editor.ProSourcePlacement
import com.greenezone.gzphotoeditor.ui.ProCanvasFrame
import com.greenezone.gzphotoeditor.ui.ProEditableMaskTarget
import com.greenezone.gzphotoeditor.ui.ProSection
import com.greenezone.gzphotoeditor.ui.ProViewportSemanticsKey
import com.greenezone.gzphotoeditor.ui.QueriedMaskFooter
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

/** One rule owns the Android window. Each comparison uses its own document and composition. */
@RunWith(AndroidJUnit4::class)
class AndroidProMaskTargetTest {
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
        // A transported throwable carries no evidence of the driver's interrupt status.
        if (Thread.currentThread() === driver && driver.isInterrupted) restore = true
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
        val thread = Thread.currentThread()
        if (thread === driver || Looper.myLooper() === Looper.getMainLooper()) stage = label
        if (thread !== driver && driver.isInterrupted) {
            restore = true
            rememberFailure(InterruptedException("driver at $label"), "driver at $label")
        }
        if (thread.isInterrupted) {
            if (thread === driver) restore = true
            rememberFailure(InterruptedException(label), "$label interrupt")
            if (drain && thread === driver) Thread.interrupted()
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
            w.state = "sleep entered"
            try {
                Thread.sleep(minOf(20L, w.deadline - before))
            } catch (t: InterruptedException) {
                if (Thread.currentThread() === driver) restore = true
                throw t
            }
            w.state = "sleep returned"
            gate("$name after sleep", w.deadline)
        }
    }

    private data class Frame(
        val node: SemanticsNode, val deck: SemanticsNode?, val rail: SemanticsNode?,
        val screen: Offset, val visible: Rect, val field: Rect, val raw: Rect, val hit: Rect,
        val minimum: Float, val pending: Boolean,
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

    @Volatile private var basis = "not evaluated"
    @Volatile private var query = "not evaluated"
    @Volatile private var custody = "not entered"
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
                    if (!complete || scenes.size != 2) rememberFailure(AssertionError("Incomplete body or owners"), "exit")
                    if (fault == null) attempt("all returning owners") {
                        for (instance in scenes) instance.preflight()
                    }
                    for (instance in scenes) attempt("scratch release") { instance.release() }
                    handback += " / scratch returned"
                    gate("final handback")
                } catch (t: Throwable) {
                    rememberFailure(t, stage)
                    val cause = fault ?: t
                    try {
                        val report = "primary=$origin stage=$stage end=$end body=$body " +
                            "input=$command lastDispatch=$lastDispatch event=$event close=$retirement scenes="+scenes.size+" " +
                            "basis=[$basis] footer=[$query] tickets=[$custody] " +
                            "withdrawal=$withdrawal handback=$handback wait=$window current=$evidence recent=" + tail.joinToString(" | ") +
                            " completeOperands=" + (window?.current?.values() ?: "-") + " rail=$reveal"
                        // One frozen cause report, numbered parts. Never infer successful log delivery.
                        val parts = report.chunked(900)
                        for ((index, part) in parts.withIndex()) {
                            try {
                                Log.e("MaskTarget", "first " + (index + 1) + "/" + parts.size + " " + part)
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
        private var terminal = false
        private var activeChild: android.view.View? = null
        private var endpoint: MaskSourceReaders? = null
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

        private inner class Scratch {
            private lateinit var folder: File
            private lateinit var original: android.system.StructStat
            private var pin: java.io.FileDescriptor? = null

            fun create(bytes: ByteArray): Context {
                val directory = activity.noBackupFilesDir
                gate("create private scratch")
                folder = Files.createTempDirectory(directory.toPath(), "mask-").toFile()
                gate("created private scratch")
                check(folder.canonicalFile.parentFile == directory.canonicalFile)
                original = Os.lstat(folder.path)
                gate("acquire directory pin")
                pin = Os.open(folder.path, OsConstants.O_NOFOLLOW or
                    OsConstants.O_RDONLY or OsConstants.O_CLOEXEC, 0)
                verify()
                gate("reader creation")
                val source = MaskSourceReaders(bytes, folder, checkNotNull(pin),
                    { label -> gate("$scenario/$label"); Unit }, ::rememberFailure)
                endpoint = source
                return object : ContextWrapper(activity) {
                    override fun getContentResolver() = source.resolver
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
                    check(complete && terminal && joined && disposed.get() && !attached.get() && contact == null)
                    gate("retirement custody")
                    verifyReaders("final")
                    verify()
                    gate("empty directory removal")
                    retirement = "$scenario unlink admitted"
                    Files.delete(folder.toPath())
                    retirement = "$scenario unlink returned"
                    gate("after unlink")
                    check(Files.notExists(folder.toPath(), NOFOLLOW_LINKS))
                    retirement = "$scenario absence observed"
                } catch (t: Throwable) {
                    rememberFailure(t, "scratch $retirement")
                } finally {
                    attempt("close directory pin") {
                        pin?.let { Os.close(it); check(!it.valid()) }
                        pin = null
                    }
                }
            }
        }

        @Volatile private var permitted = 0
        private lateinit var initial: ProDocument
        private lateinit var seed: ProWorkspaceSession
        private lateinit var expected: ProDocument
        private val documents = ArrayList<ProDocument>()
        private var history = ProHistory()
        private val document = mutableStateOf(ProDocument(), referentialEqualityPolicy())
        private val session = mutableStateOf(ProWorkspaceSession())
        private var mountCount = 0
        private var disposeCount = 0

        private val imageSize = ProPixelSize(256, 256)
        private val layerName = "Content"
        private val point = ProMaskPoint(Float.fromBits(0x3effffff), Float.fromBits(0x3effffff))
        private var chrome = true
        private var expanded = true
        private var mask = false
        private val owned = hasAnyAncestor(hasTestTag(rootTag))
        private var pinned: ProWorkspaceSession? = null
        private lateinit var changed: ProDocument
        private lateinit var source: ProMaskSourceRef

        private fun entry(d: ProDocument) = ProHistoryEntry(d, initial, 0, seed.saveTarget)

        private fun verifyReaders(site: String) {
            custody = "$scenario/$site verifying joined=$joined"
            checkNotNull(endpoint).verify(joined, parent, checkNotNull(runner), checkNotNull(engine))
            custody = "$scenario/$site verified"
        }

        private fun generated(): ByteArray {
            val bytes = java.io.ByteArrayOutputStream()
            val image = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
            try {
                image.eraseColor(Color.rgb(60, 120, 180))
                check(image.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            } catch (t: Throwable) {
                fail(t, "generated PNG")
            } finally {
                attempt("release generated input") { image.recycle() }
            }
            gate("source ready")
            return bytes.toByteArray().also { check(it.size in 1..4096) }
        }

        // Empty full coverage is eligible for one ordinary dab. The oracle never
        // reads a stroke to choose its expected coordinates or its history.
        private fun initialize(bytes: ByteArray) {
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
            source = ProMaskSourceRef(digest, bytes.size.toLong(), imageSize)
            val layerId = UUID.randomUUID().toString()
            val pose = ProSourcePlacement(UUID.randomUUID().toString(), .5f, .5f, 1f)
            val painted = ProPaintedMask(UUID.randomUUID().toString(), layerId, pose.id, source)
            val layer = ProLayer(checkNotNull(endpoint).uri.toString(), name = layerName,
                sourceSize = imageSize, sourcePlacement = pose, layerId = layerId, paintedMask = painted)
            initial = ProDocument(listOf(layer), canvasSize = imageSize)
            val expectedStroke = ProMaskStroke(listOf(point), .05f, 0, .75f, 100, null, flowPercent = null)
            val edited = painted.copy(coverage = ProMaskCoverage(listOf(expectedStroke)))
            changed = initial.copy(layers = listOf(layer.copy(paintedMask = edited)))
            val prior = initial.copy(layers = listOf(layer.copy(opacity = .75f)))
            val future = initial.copy(layers = listOf(layer.copy(opacity = .5f)))
            check(listOf(initial, changed, prior, future).all { ProMath.valid(it) })
            seed = ProWorkspaceSession(documentEstablished = true, selectedLayer = 0,
                resetDocument = initial, entryDocument = initial, section = ProSection.MASK)
            history = ProHistory(listOf(entry(prior)), listOf(entry(future)))
            seed = seed.copy(history = history)
            expected = initial
            document.value = initial
            session.value = seed
            check(scenes.none { other -> other !== this &&
                (other.seed.ownerId == seed.ownerId || other.endpoint?.uri == endpoint?.uri) })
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
            val bytes = call("generated input") { generated() }
            val privateContext = call("private root") { scratch.create(bytes) }
            check(privateContext.contentResolver === checkNotNull(endpoint).resolver)
            call("initial owner") { initialize(bytes) }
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
                                                    check(scenario == "M")
                                                    when (documents.size) {
                                                        0 -> check(next == changed) { "M1 entire predicted edit differs" }
                                                        1 -> check(next === initial) { "Undo did not restore the original" }
                                                        else -> error("Unexpected publication")
                                                    }
                                                    documents.add(next)
                                                    document.value = next
                                                }
                                            },
                                            onSession = { next ->
                                                callback("session") {
                                                    check(next.ownerId == seed.ownerId && next.saveTarget == seed.saveTarget)
                                                    check(next.sourceRevision == seed.sourceRevision)
                                                    check(next.contentRevision in seed.contentRevision..(seed.contentRevision + permitted))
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
        private fun matches(p: Sample, d: ProDocument, s: ProWorkspaceSession, count: Int): Boolean {
            val liveLayer = d.layers.getOrNull(s.selectedLayer)
            val want = expected.layers[0]
            return p.eq("writes", serial, count) && p.eq("owner", true, s.ownerId == seed.ownerId) &&
                p.eq("work", true, s.saveTarget == seed.saveTarget) &&
                p.eq("revision", seed.contentRevision + serial, s.contentRevision) &&
                p.eq("source", seed.sourceRevision, s.sourceRevision) &&
                p.eq("established", true, s.documentEstablished) && p.eq("section", true, s.section == seed.section) &&
                p.eq("panel", false, s.layerPropertiesOpen) && p.eq("chrome", chrome, s.chromeVisible) &&
                p.eq("expanded", expanded, s.panelExpanded) && p.eq("viewport", true, s.viewport == ProViewport()) &&
                p.eq("selection", 0, s.selectedLayer) &&
                p.eq("layer present", true, liveLayer != null) &&
                p.eq("layer ID", true, liveLayer?.layerId == want.layerId) &&
                p.eq("layer reference", true, liveLayer === want) &&
                p.eq("publication link", true, serial == 0 || documents.lastOrNull() === d) &&
                p.eq("document reference", true, d === expected) &&
                p.eq("whole document", true, d == (if (serial == 1) changed else initial)) && p.eq("reset", true, s.resetDocument === initial) &&
                p.eq("undo", history.undo.size, s.history.undo.size) && p.eq("redo", history.redo.size, s.history.redo.size) &&
                p.eq("stack values", true, s.history == history) &&
                p.eq("Redo edit", true, serial != 2 || (s.history.redo.singleOrNull()?.document === documents.firstOrNull() &&
                    s.history.redo.singleOrNull()?.document == changed)) &&
                p.eq("stack objects", true, (s.history.undo + s.history.redo).zip(history.undo + history.redo)
                    .all { (observed, saved) -> observed.document === saved.document && observed.resetDocument === initial }) &&
                p.eq("tree", true, d.layerTree == expected.layerTree) &&
                p.eq("composed", true, s.isCheckpointReadyFor(d))
        }
        private fun liveRadio(p: Sample): Boolean {
            if (!chrome || !expanded) return true
            val root = view.getChildAt(0) as? androidx.compose.ui.node.RootForTest
            if (!p.eq("child root", true, root != null)) return false
            val nodes = all(checkNotNull(root).semanticsOwner.rootSemanticsNode)
            for ((name, value) in listOf("content" to !mask, "mask" to mask)) {
                val tag = "pro-mask-target-" + name
                val choices = nodes.filter { hasTestTag(tag).matches(it) }
                if (!p.eq("$tag count", 1, choices.size)) return false
                val selected = choices.single().config.getOrNull(SemanticsProperties.Selected)
                if (!p.eq("$tag selected", value, selected ?: "absent")) return false
            }
            return true
        }

        private fun settled(label: String) {
            pinned = null
            settle("$scenario $label settled") { p ->
                p.read("Main/$label") {
                    ui.runOnUiThread {
                        val n = documents.size
                        val s = session.value
                        val d = document.value
                        val ok = owner(p) && matches(p, d, s, n) && liveRadio(p) &&
                            p.eq("pending", false, checkNotNull(engine).hasPendingWork)
                        if (ok) pinned = s
                        ok
                    }
                }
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
            val prior = checkNotNull(pinned)
            need(p, "settled revision", prior.contentRevision, session.value.contentRevision)
            need(p, "settled reference", true, prior.isCheckpointReadyFor(document.value))
            return checkNotNull(engine).hasPendingWork
        }

        private fun precontact(p: Sample, canvas: SemanticsNode) {
            // Independent fixed prediction. No measured stroke, private bitmap, internal
            // receipt of the pointer or later preview participates in this calculation.
            basis = "$event begin"
            val d = document.value
            need(p, "precontact D", true, d === initial && serial == 0)
            val layer = d.layers.single()
            val painted = checkNotNull(layer.paintedMask)
            need(p, "source", true, painted.source == source && source.size == imageSize &&
                layer.sourceSize == imageSize && layer.uri == checkNotNull(endpoint).uri.toString())
            need(p, "placement", true, layer.visible && layer.opacity == 1f && layer.aspect == 1f &&
                layer.x == .5f && layer.y == .5f && layer.scale == 1f && layer.rotationDegrees == 0f &&
                layer.sourcePlacement == ProSourcePlacement(painted.placementId, .5f, .5f, 1f) &&
                layer.layerId == painted.layerId && layer.edits == EditDocument() && layer.advancedPrecision == null)
            need(p, "ordinary", true, d.canvasSize == imageSize && d.layerTree == null &&
                painted.enabled && painted.density == 255 && painted.attachment == null &&
                painted.coverage.strokes.isEmpty() && layer.mask == null && layer.compoundMask == null)
            val viewport = checkNotNull(canvas.config.getOrNull(ProViewportSemanticsKey))
            need(p, "centered", ProViewport(), viewport)
            // The unchanged zoom chooses edge 940. Even the smallest memory class
            // permits 1,200,000 pixels. Project in the editor's grid, never screen px.
            val grid = ProMath.dimensions(d, 940, 1_200_000L)
            need(p, "preview grid", 940 to 940, grid)
            val size = canvas.size
            val w = size.width.toFloat()
            val h = size.height.toFloat()
            val frame = ProCanvasFrame(w, h, grid.first, grid.second, viewport)
            val center = Offset(w / 2f, h / 2f)
            val fitted = Rect(frame.left, frame.top, frame.left + frame.w, frame.top + frame.h)
            basis = "$event canvas=$size fitted=$fitted request=$center"
            need(p, "finite positive", true, w > 0f && h > 0f && frame.scale.isFinite() && frame.scale > 0f)
            need(p, "center inside", true, fitted.contains(center))
            val normalized = frame.point(center)
            need(p, "input x bits", 0x3f000000, normalized.x.toRawBits())
            need(p, "input y bits", 0x3f000000, normalized.y.toRawBits())
            val x = normalized.x * grid.first
            val y = normalized.y * grid.second
            need(p, "projection x", 470f, x)
            need(p, "projection y", 470f, y)
            val budget = ProRaster.imageDecodeBudget(layer, 940, 940, preview = true)
            val decoded = ImagePipeline.decodeSize(source.size.width, source.size.height, budget.first, budget.second)
            basis += " decode=$decoded"
            need(p, "decode", 256 to 256, decoded)
            val plan = PhotoGeometryPlan(decoded.first, decoded.second, PhotoGeometry.from(layer.edits))
            val neutral = PhotoGeometryPlan(256, 256, PhotoGeometry.from(EditDocument()))
            need(p, "edit", 256 to 256, plan.width to plan.height)
            need(p, "neutral basis", true, plan.projectFrom(neutral).fromAuthoring.isIdentity)
            val bounds = ProMath.bounds(layer, 940, 940)
            need(p, "frame", Rect(0f, 0f, 940f, 940f), Rect(bounds.left, bounds.top, bounds.right, bounds.bottom))

            // Standalone public Matrix reference only. A platform-specific inverse
            // yielding another word is a refusal, never an alternate expected edit.
            val scale = 940f / 256f
            need(p, "scale", 0x406b0000, scale.toRawBits())
            val inverse = Matrix()
            need(p, "inverse available", true, Matrix().apply { setScale(scale, scale) }.invert(inverse))
            val entries = FloatArray(9).also { inverse.getValues(it) }
            basis += " matrix=" + entries.joinToString(",") { it.toRawBits().toString(16) }
            for (i in entries.indices) {
                when (i) {
                    Matrix.MSCALE_X, Matrix.MSCALE_Y -> need(p, "inverse[$i]", 0x3e8b7034, entries[i].toRawBits())
                    Matrix.MPERSP_2 -> need(p, "homogeneous", 1f, entries[i])
                    else -> need(p, "zero[$i]", true, entries[i] == 0f)
                }
            }
            fun projected(value: Float, index: Int) =
                (entries[index].toDouble() / 256.0 * value.toDouble()).toFloat().toRawBits()
            need(p, "reference x", 0x3effffff, projected(x, Matrix.MSCALE_X))
            need(p, "reference y", 0x3effffff, projected(y, Matrix.MSCALE_Y))
            val calculated = checkNotNull(ProRaster.maskPreviewProjection(layer, 940, 940,
                usePhotoMaskPlacement = true).pointAt(x, y))
            need(p, "predicted sample x", 0x3effffff, calculated.x.toRawBits())
            need(p, "predicted sample y", 0x3effffff, calculated.y.toRawBits())
            basis += " calculated=3effffff,3effffff"
        }

        private fun label(node: SemanticsNode, literal: String): Boolean =
            node.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == literal

        private fun requireAction(p: Sample, n: SemanticsNode, site: String, enabled: Boolean) {
            need(p, "$site available", enabled, SemanticsProperties.Disabled !in n.config)
            need(p, "$site click", true, n.config.getOrNull(SemanticsActions.OnClick)?.action != null)
        }

        private fun controls(p: Sample, scene: SemanticsNode, viewport: Rect) {
            val nodes = all(scene)
            fun tagged(tag: String) = one(p, tag, nodes, hasTestTag(tag))
            fun headerAction(tag: String, name: String) = one(p, name, nodes,
                hasContentDescription(name) and hasAnyAncestor(hasTestTag(tag)))
            fun visible(name: String, n: SemanticsNode) {
                need(p, "$name placed", true, placed(n))
                val paint = raw(n)
                need(p, "$name positive", true, !paint.isEmpty)
                need(p, "$name visible", paint, n.boundsInRoot.intersect(viewport))
                for (peer in nodes) {
                    if (same(peer, n) || !actionable(peer)) continue
                    val other = peer.touchBoundsInRoot.intersect(viewport)
                    need(p, "$name peer=${peer.id} area=$other", false, !other.isEmpty && other.overlaps(paint))
                }
            }
            val canvas = tagged("pro-canvas")
            need(p, "canvas editable", true, canvas.config.getOrNull(SemanticsProperties.ContentDescription) ==
                listOf("Pro editable composition"))
            need(p, "viewport", true, canvas.config.getOrNull(ProViewportSemanticsKey) == ProViewport())
            need(p, "controls label", true, canvas.config.getOrNull(SemanticsActions.OnClick)?.label ==
                if (chrome) "Hide controls" else "Show controls")
            need(p, "ruler actions", 0, canvas.config.getOrNull(SemanticsActions.CustomActions)?.size ?: 0)
            requireAction(p, canvas, "canvas", true)
            for (t in listOf("workspace-header", "workspace-tools-bar", "pro-active-deck", "pro-tool-strip",
                "pro-editable-mask-panel", "pro-mask-target-content", "pro-mask-target-mask")) {
                val show = chrome && (expanded || t.startsWith("workspace-"))
                need(p, t, if (show) 1 else 0, nodes.count { hasTestTag(t).matches(it) })
            }
            if (!chrome) {
                visible("C1 canvas", canvas)
                return
            }
            val header = tagged("workspace-header")
            val headerNodes = all(header)
            visible("header", one(p, "header title", headerNodes, hasText("GZ Editor Pro")))
            val undo = headerAction("workspace-header", "Undo")
            val redo = headerAction("workspace-header", "Redo")
            requireAction(p, undo, "Undo", history.undo.isNotEmpty())
            requireAction(p, redo, "Redo", history.redo.isNotEmpty())
            val toggle = headerAction("workspace-tools-bar", if (expanded) "Collapse tools" else "Expand tools")
            requireAction(p, toggle, "toggle", true)
            if (expanded) {
                val panel = tagged("pro-editable-mask-panel")
                need(p, "deck", true, hasAnyAncestor(hasTestTag("pro-active-deck")).matches(panel))
                fun inPanel(tag: String): SemanticsNode {
                    val n = tagged(tag)
                    need(p, "$tag panel", true, hasAnyAncestor(hasTestTag("pro-editable-mask-panel")).matches(n))
                    return n
                }
                val title = inPanel("pro-mask-layer-name")
                need(p, "title", true, label(title, layerName + " · Image"))
                visible("layer title", title)
                fun radio(tag: String, text: String, enabled: Boolean, selected: Boolean) {
                    val item = inPanel("pro-mask-$tag")
                    need(p, "$tag label", true, label(item, text))
                    need(p, "$tag radio", true, item.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton)
                    requireAction(p, item, tag, enabled)
                    need(p, "$tag selected", selected, item.config.getOrNull(SemanticsProperties.Selected) ?: "absent")
                    if (tag.startsWith("target-")) visible(tag, item)
                }
                radio("target-content", "Content", true, !mask)
                radio("target-mask", "Mask", true, mask)
                radio("view-composite", "Composite", mask, true)
                radio("view-overlay", "Overlay", mask, false)
                radio("view-mask_only", "Mask only", mask, false)
                val toggleMask = inPanel("pro-mask-toggle")
                requireAction(p, toggleMask, "mask toggle", true)
                need(p, "mask enabled", true, label(toggleMask, "Disable mask"))
                val children = all(panel)
                need(p, "inspection reason", if (mask) 0 else 1,
                    children.count { label(it, "Select Mask to inspect or paint.") })
                need(p, "paint refusal", 0, children.count { label(it, "Show the image layer to paint its mask.") ||
                    label(it, "Finish the current operation first.") || label(it, "Enable the mask to paint.") })
                need(p, "brush options", if (mask) 3 else 0, nodes.count {
                    it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("pro-mask-brush-mode-") == true })
                if (mask) {
                    radio("brush-mode-conceal", "Conceal", true, true)
                    radio("brush-mode-reveal", "Reveal", true, false)
                    radio("brush-mode-partial", "Partial coverage", true, false)
                }
                return
            }
            val arm = if (mask) ProEditableMaskTarget.MASK else ProEditableMaskTarget.CONTENT
            query = "$event read entered $arm"
            val read = p.read("direct and exposed footer") {
                QueriedMaskFooter(view, checkNotNull(scene.root), checkNotNull(token),
                    expected, checkNotNull(pinned), arm).read(document.value, session.value)
            }
            query = "$event $read"
            need(p, "recipient", arm, read.exposedRecipient)
            need(p, "recipient gap", "none", read.recipientGap ?: "none")
            need(p, "section gap", "none", read.sectionGap ?: "none")
            val intact = if (mask) 18 else 21
            need(p, "section end >=$intact actual=${read.lineEndExclusive}", true, read.lineEndExclusive >= intact)
            need(p, "width", false, read.didOverflowWidth)
            need(p, "height", false, read.didOverflowHeight)
            need(p, "visual overflow", false, read.hasVisualOverflow)
            val bar = tagged("workspace-tools-bar")
            visible("footer", bar.children[1])
        }

        private fun actionable(n: SemanticsNode): Boolean =
            SemanticsActions.OnClick in n.config || SemanticsActions.SetProgress in n.config ||
                SemanticsActions.OnLongClick in n.config || SemanticsActions.CustomActions in n.config

        private fun awaitReady() {
            settle("$scenario editable Composite") { p ->
                val nodes = p.read("all mounted owners") {
                    ui.onAllNodes(SemanticsMatcher("registration") { true }).fetchSemanticsNodes()
                }
                p.read("current canvas") {
                    ui.runOnUiThread {
                        val canvas = nodes.filter { hasTestTag("pro-canvas").matches(it) }
                        val roots = nodes.filter { hasTestTag(rootTag).matches(it) }
                        p.detail = "roots=" + roots.size + " canvas=" + canvas.size
                        owner(p) && p.eq("owned root", 1, roots.size) && p.eq("canvas", 1, canvas.size) &&
                            p.eq("owner", true, canvas.single().root === view.getChildAt(0)) &&
                            p.eq("editable", true, canvas.single().config.getOrNull(
                                SemanticsProperties.ContentDescription) == listOf("Pro editable composition")) &&
                            p.eq("preparing", 0, nodes.count { label(it, "Preparing preview…") }) &&
                            p.eq("pending", false, checkNotNull(engine).hasPendingWork)
                    }
                }
            }
        }

        @Suppress("DEPRECATION")
        private fun inspect(p: Sample, node: SemanticsNode, label: String, enabled: Boolean?,
                            prior: Frame? = null, strict: Boolean = false): Frame {
            val pending = guard(p)
            val parents = generateSequence(node.parent) { it.parent }.toList()
            val scene = one(p, "root", parents, hasTestTag(rootTag))
            for (current in listOf(node) + parents) {
                need(p, "exposed", true, !current.layoutInfo.isDeactivated &&
                    SemanticsProperties.HideFromAccessibility !in current.config &&
                    SemanticsProperties.InvisibleToUser !in current.config)
            }
            val vertical = parents.filter { SemanticsProperties.VerticalScrollAxisRange in it.config }
            val horizontal = parents.filter { SemanticsProperties.HorizontalScrollAxisRange in it.config }
            val pick = label == "Content" || label == "Mask"
            need(p, "vertical", if (pick) 1 else 0, vertical.size)
            need(p, "rail", if (pick) 1 else 0, horizontal.size)
            val v = vertical.singleOrNull()
            val h = horizontal.singleOrNull()
            if (v != null) need(p, "deck", true, hasTestTag("pro-active-deck").matches(v))
            if (h != null) {
                need(p, "nested", true, parents.indexOf(h) < parents.indexOf(checkNotNull(v)))
                val row = all(h).filter { SemanticsActions.OnClick in it.config }
                need(p, "recipient count", 2, row.size)
                for (key in listOf("content", "mask")) one(p, key, row, hasTestTag("pro-mask-target-$key"))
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
            val currentRoot = checkNotNull(scene.root).semanticsOwner.rootSemanticsNode
            val current = all(currentRoot)
            need(p, "live scene", true, same(scene, one(p, "live root", current, hasTestTag(rootTag))))
            need(p, "live layout", 1, current.count { same(node, it) })
            need(p, "exclusive content", true, current.none { other ->
                other.root !== scene.root ||
                    (!same(other, scene) && !hasAnyAncestor(hasTestTag(rootTag)).matches(other) && actionable(other))
            })
            need(p, "overlays", 0, current.count { (isDialog() or isPopup()).matches(it) })
            need(p, "progress", 0, current.count { n ->
                SemanticsProperties.ProgressBarRangeInfo in n.config && SemanticsActions.SetProgress !in n.config
            })
            var ancestor: android.view.View? = child
            while (ancestor != null) {
                val item = ancestor
                need(p, "opaque", 1f, item.alpha)
                need(p, "axis mapping", true, item.matrix.isIdentity)
                ancestor = item.parent as? android.view.View
            }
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
            need(p, "measured width", node.size.width.toFloat(), area.width)
            need(p, "measured height", node.size.height.toFloat(), area.height)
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
                need(p, "stable scene", true, same(scene, prior.scene) && prior.child === child)
                need(p, "stable touch", prior.hit, hit)
                need(p, "full viewport", area, area.intersect(field))
                need(p, "full root", area, node.boundsInRoot)
                need(p, "full window", area.translate(offset), node.boundsInWindow)
                if (h != null) need(p, "full rail", area, area.intersect(h.boundsInRoot))
                if (enabled != null) {
                    need(p, "full contact", true, hit.contains(area.center) && hit.width >= min && hit.height >= min)
                    for (peer in all(scene)) {
                        if (same(node, peer) || !actionable(peer)) continue
                        val other = peer.touchBoundsInRoot.intersect(visible)
                        need(p, "peer=${peer.id} area=$other", false, !other.isEmpty && hit.overlaps(other))
                    }
                }
                controls(p, scene, visible)
                if (label == "Canvas" && chrome && !expanded && serial == 0) precontact(p, node)
            }
            val busy = guard(p) || pending
            if (strict) need(p, "pending", false, busy)
            return Frame(node, v, h, screen, visible, field, area, hit, min, busy, scene, child)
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

        private fun selector(label: String) = owned and when (label) {
            "Content" -> hasTestTag("pro-mask-target-content")
            "Mask" -> hasTestTag("pro-mask-target-mask")
            "Canvas" -> hasTestTag("pro-canvas")
            "Collapse tools", "Expand tools" ->
                hasContentDescription(label) and hasAnyAncestor(hasTestTag("workspace-tools-bar"))
            "Undo" -> hasContentDescription("Undo") and hasAnyAncestor(hasTestTag("workspace-header"))
            else -> error("Unsupported receiver")
        }

        // The same operator that checks current eligibility resolves the actual
        // invocation. No UI recursion on Main, retry of a command or native Hide.
        private fun touch(label: String) {
            val cap = minOf(end, now() + 10_000L)
            val matcher = selector(label)
            val frame = land(label, matcher, true, cap)
            var resolved = frame
            val node = ui.onNode(matcher and SemanticsMatcher("same current recipient") {
                gate("receiver $label", cap)
                val p = Sample()
                resolved = p.read("receiver $label") { inspect(p, it, label, true, frame, true) }
                gate("receiver $label returned", cap)
                true
            })
            call("$label current", cap) {
                node.assertIsDisplayed()
                node.assertIsEnabled()
            }
            val publication = when {
                label == "Canvas" && scenario == "M" && mask && serial == 0 -> 1
                label == "Undo" && scenario == "M" && serial == 1 -> 2
                else -> serial
            }
            issue("touch $label", cap) {
                node.performTouchInput {
                    try {
                        val point = Offset(resolved.raw.width / 2f, resolved.raw.height / 2f)
                        check(resolved.hit.contains(point + resolved.raw.topLeft))
                        gate("$label touch entry", cap)
                        permitted = publication
                        contact = resolved
                        command += " click entered"
                        click(point)
                        command += " click returned awaiting flush"
                    } catch (t: ComposeTimeoutException) {
                        fail(t, "$event $label touch body ComposeTimeout")
                    } catch (t: Throwable) {
                        rememberFailure(t, "$event $label touch body")
                        throw t
                    }
                }
                contact = null
            }
            if (publication == 1 && serial == 0) {
                // The only accepted M1 is the independently constructed D*.
                history = ProHistory(history.undo + entry(initial), emptyList())
                serial = 1
                settle("M1 publication") { p ->
                    p.read("published D*") {
                        ui.runOnUiThread {
                            val seen = documents.singleOrNull()
                            val ok = owner(p) && p.eq("M1 count", 1, documents.size) &&
                                p.eq("M1 entire recipe", true, seen == changed) &&
                                p.eq("M1 published identity", true, document.value === seen)
                            if (ok) expected = checkNotNull(seen)
                            ok
                        }
                    }
                }
            } else if (publication == 2 && serial == 1) {
                // Preserve the published D* identity as well as the predicted value.
                check(expected == changed)
                history = ProHistory(seed.history.undo, listOf(entry(expected)))
                expected = initial
                serial = 2
                mask = false
            } else when (label) {
                "Mask" -> mask = true
                "Content" -> mask = false
                "Collapse tools" -> expanded = false
                "Expand tools" -> expanded = true
                "Canvas" -> {
                    check(!mask && scenario == "C" && serial == 0)
                    chrome = false
                }
                else -> error("Unexpected command")
            }
            settled("after $label")
        }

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
                        check(attached.get() && !disposed.get() && token != null && child === activeChild)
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
                    val returned = count == 0L || try {
                        stopped.await(cap - before, TimeUnit.MILLISECONDS)
                    } catch (t: InterruptedException) {
                        if (Thread.currentThread() === driver) restore = true
                        rememberFailure(t, "interrupted $retirement")
                        continue
                    }
                    val after = now()
                    retirement += " returned=$returned after=$after"
                    if (after >= cap || !returned) throw TimeoutException(retirement)
                    break
                }
                val done = parent.isCompleted
                val job = runner?.isCompleted
                val shut = engine?.currentState?.value == Recomposer.State.ShutDown
                retirement += " parent=$done child=$job engine=$shut disposed=$disposeCount"
                check(done && job == true && shut && disposeCount == 1) { retirement }
                gate("joined", drain = true)
                joined = true
            }
            // Seal once after even a failed join attempt. The latch by itself
            // cannot authorize ticket checks, continued work or scratch removal.
            endpoint?.let { source ->
                attempt("seal") {
                    custody = "$scenario seal entered"
                    source.seal()
                    custody = "$scenario seal returned"
                }
            }
            if (fault == null) {
                verifyReaders("joined")
                gate("final owner")
                val p = Sample()
                check(matches(p, document.value, session.value, documents.size)) { p.values() }
                check(disposed.get() && !attached.get() && contact == null && joined)
                gate("scene exit")
                terminal = true
            }
        }

        fun preflight() {
            gate("$scenario all owners before retirement")
            check(complete && terminal && joined && disposed.get() && !attached.get() && contact == null)
            verifyReaders("both returned")
        }

        fun release() = scratch.release()

        private fun observe(label: String) {
            val cap = minOf(end, now() + 10_000L)
            land(label, selector(label), true, cap)
            gate("final $event sample returned", cap)
        }

        fun runCase() {
            try {
                mount()
                settled("initial")
                awaitReady()
                when (scenario) {
                    "C" -> {
                        event = "C0 Mask"
                        touch("Mask")
                        event = "C0 Content"
                        touch("Content")
                        event = "C0 collapse"
                        touch("Collapse tools")
                        event = "C0 center"
                        touch("Canvas")
                        event = "C1 hidden chrome"
                        observe("Canvas")
                        check(serial == 0 && !chrome && !expanded && !mask)
                    }
                    "M" -> {
                        event = "M0 initial Content"
                        touch("Content")
                        event = "M0 Mask"
                        touch("Mask")
                        event = "M0 collapse"
                        touch("Collapse tools")
                        event = "M0 center"
                        touch("Canvas")
                        event = "M1 Undo"
                        touch("Undo")
                        event = "U1 collapsed Content"
                        touch("Expand tools")
                        event = "U2 expanded Content"
                        observe("Content")
                        check(serial == 2 && chrome && expanded && !mask)
                    }
                    else -> error("Unknown scene")
                }
                gate("body returned $scenario")
            } catch (t: ComposeTimeoutException) {
                rememberFailure(t, "$event ComposeTimeout")
            } catch (t: Throwable) {
                rememberFailure(t, "$event during $stage")
            } finally {
                attempt("close $scenario") { close() }
            }
            fault?.let { throw it }
            check(terminal)
        }
    }

    @Test
    fun collapsedMaskTargetSeparatesChromeFromConcealAndUndo() {
        for (name in listOf("C", "M")) {
            runScene(name)
        }
        complete = true
        gate("method return")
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
        query = "not evaluated"
        basis = "not evaluated"
        custody = "$name starting"
        val instance = Scene(name)
        scenes.add(instance)
        instance.runCase()
        gate("returned $name")
        body = "$name closed"
    }
}
