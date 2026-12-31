package com.greenezone.gzphotoeditor

import android.app.UiAutomation
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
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
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProBlend
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProHistory
import com.greenezone.gzphotoeditor.editor.ProHistoryEntry
import com.greenezone.gzphotoeditor.editor.ProSaveTarget
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerKind
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.ProLayerTree
import com.greenezone.gzphotoeditor.editor.ProMath
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ShapeOverlay
import com.greenezone.gzphotoeditor.ui.ProCheckpointBinding
import com.greenezone.gzphotoeditor.ui.ProViewport
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import com.greenezone.gzphotoeditor.ui.isCheckpointReadyFor
import com.greenezone.gzphotoeditor.ui.nativeOwnerKey
import java.io.File
import java.io.FileDescriptor
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.IdentityHashMap
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil
import kotlin.math.floor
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

/** One native header Undo with passive opacity checks before and after. */
@RunWith(AndroidJUnit4::class)
class AndroidProLayerOpacityInheritedUndoTest {
    private companion object {
        const val SLIDER_TAG = "pro-layer-opacity"
        const val TAG_EXTRA = "androidx.compose.ui.semantics.testTag"
        const val ID_EXTRA = "androidx.compose.ui.semantics.id"
        const val LOCAL_MS = 10_000L
        // The frozen external handback allowance is 120 s. This rule owns the 90 s inner deadline.
        const val OUTER_MS = 90_000L
        const val DRAIN_MS = 15_000L
        const val BASE_VALUE = .5f
        const val MAX_NATIVE_NODES = 1024
    }

    private val ui = createAndroidComposeRule<ComponentActivity>()
    private val parent = SupervisorJob()
    private val stopped = CountDownLatch(1)
    private var engine: Recomposer? = null
    private var runner: Job? = null
    private lateinit var driver: Thread
    private lateinit var activity: ComponentActivity
    private lateinit var host: ViewGroup
    private lateinit var view: ComposeView
    private var windowToken: IBinder? = null
    private var mounts = 0
    private var disposals = 0
    private var joined = false
    private var complete = false
    private var end = 0L
    private var drain = 0L
    @Volatile private var first: Throwable? = null
    @Volatile private var firstSite = ""
    @Volatile private var restoreInterrupt = false
    @Volatile private var phase = "not entered"
    @Volatile private var action = "not entered"
    @Volatile private var requestEntered = false
    @Volatile private var result: ProDocument? = null
    private val publications = AtomicInteger()
    private var scratch: File? = null
    private var pin: FileDescriptor? = null
    private var acquiredPin: FileDescriptor? = null
    private var pinClose = PinClose.NEVER_ENTERED
    private var scratchId: StructStat? = null
    private val surfaceWaits = arrayOfNulls<WaitReport>(SurfaceWait.values().size)
    private var activeSurfaceWait: WaitReport? = null
    private val joinReport = JoinReport()
    private val mountBaseline = Terms()
    private val publicationDocument = Terms()

    private val mountTag = "opacity-s6-undo-" + UUID.randomUUID().toString()
    private val aId = "00000000-0000-4000-8000-000000000001"
    private val baseId = "00000000-0000-4000-8000-000000000002"
    private val bId = "00000000-0000-4000-8000-000000000003"
    private val pairId = "00000000-0000-4000-8000-000000000004"
    private val a = shape(aId, "A", Color.rgb(32, 128, 224), .18f)
        .copy(x = .17f, blend = ProBlend.SCREEN, opacity = .75f)
    private val base = shape(baseId, "Base", Color.rgb(96, 160, 64), .42f)
    private val b = shape(bId, "B", Color.rgb(204, 80, 144), .22f).copy(opacity = BASE_VALUE)
    private fun hierarchy(locked: Boolean) = ProLayerTree(listOf(
        ProLayerNode.Layer(aId),
        ProLayerNode.Group(pairId, "Pair", listOf(ProLayerNode.Layer(baseId), ProLayerNode.Layer(bId)),
            locked = locked)
    ))

    private val lockedTree = hierarchy(true)
    private val unlockedTree = hierarchy(false)
    private val locked = ProDocument(
        listOf(a, base, b), background = ProBackground.BLACK,
        canvasSize = ProPixelSize(256, 256), layerTree = lockedTree
    )
    private val unlocked = locked.copy(layerTree = unlockedTree)
    private val target = ProSaveTarget()
    private val undoEntry = ProHistoryEntry(locked, locked, 2, target)
    private val redoEntry = ProHistoryEntry(unlocked, locked, 2, target)
    private val seed = ProWorkspaceSession(
        documentEstablished = true, selectedLayer = 2, layerPropertiesOpen = true,
        resetDocument = locked, entryDocument = locked, saveTarget = target,
        history = ProHistory(undo = listOf(undoEntry)), contentRevision = 1L
    )
    private val document = mutableStateOf(unlocked, referentialEqualityPolicy())
    private val session = mutableStateOf(seed)
    private val opacityTag = hasTestTag(SLIDER_TAG)
    private val deckTag = hasTestTag("pro-active-deck")
    private val bTitle = hasTestTag("pro-layer-properties-target") and hasText("B", substring = false)
    private var beforeCheckpoint: ProCheckpointBinding? = null


    init {
        parent.invokeOnCompletion { stopped.countDown() }
    }

    private fun shape(id: String, name: String, color: Int, size: Float) = ProLayer(
        "", name = name, layerId = id, kind = ProLayerKind.SHAPE,
        edits = EditDocument(creative = CreativeDocument(shapes = listOf(
            ShapeOverlay(color = color, filled = true, width = size, height = size)
        )))
    )


    // Main publishes immutable diagnostic facts. A driver cut holds one history head,
    // so a Main callback that writes later cannot change the captured evidence.
    private object Unavailable

    private data class Operand(val name: String, val expected: String, val actual: Any?) {
        fun render() = "$name expected=$expected actual=${if (actual === Unavailable) "unavailable" else actual}"
    }

    private class Sample(val name: String, val expected: String) {
        @Volatile var actual: Any? = Unavailable

        fun capture() = Operand(name, expected, actual)
    }

    private class MainFact(val key: String, val value: Any?, val previous: MainFact?) {
        fun values(): Map<String, Any?> {
            val result = mutableMapOf<String, Any?>()
            var point: MainFact? = this
            while (point != null) {
                if (point.key !in result) {
                    val value = point.value
                    result[point.key] = if (value is Sample) value.capture() else value
                }
                point = point.previous
            }
            return result
        }
    }

    private class MainTrace {
        @Volatile var latest: MainFact? = null
            private set

        fun scope(prefix: String): (String, Any?) -> Unit = { key, value ->
            latest = MainFact("$prefix.$key", value, latest)
        }
    }

    private data class GateFacts(
        val site: String?, val elapsed: Long?, val cap: Long?,
        val passed: Boolean, val interruptObserved: Boolean, val prior: Throwable?
    ) {
        fun render(completionKnown: Boolean = true): String {
            val outcome = when {
                site == null -> "not reached"
                prior != null && !completionKnown -> "recorded first sampled at $site; propagation unavailable"
                prior is InterruptedException -> "propagated recorded interruption at $site"
                prior != null -> "propagated recorded non-interrupt failure at $site"
                elapsed == null || cap == null -> "entered $site; strict comparison unavailable"
                passed -> "passed $site at=$elapsed cap=$cap"
                elapsed >= cap -> "$site at=$elapsed cap=$cap; outside strict cap, return unavailable"
                else -> "$site at=$elapsed cap=$cap; return unavailable"
            }
            return "$outcome, interruptObserved=$interruptObserved"
        }
    }

    private class GateReport {
        @Volatile var site: String? = null
        @Volatile var elapsed: Long? = null
        @Volatile var cap: Long? = null
        @Volatile var passed = false
        @Volatile var interruptObserved = false
        @Volatile var prior: Throwable? = null

        fun capture() = GateFacts(site, elapsed, cap, passed, interruptObserved, prior)
    }

    private data class CallFacts(
        val admission: GateFacts, val bodyEntered: Boolean,
        val bodyReturnedAt: Long?, val returned: GateFacts
    ) {
        fun render(completionKnown: Boolean = true): String {
            val body = when {
                bodyReturnedAt != null -> "returned at=$bodyReturnedAt"
                bodyEntered -> "entered; return unavailable"
                else -> "not entered"
            }
            return "admission=[${admission.render(completionKnown)}], body=$body, " +
                "return=[${returned.render(completionKnown)}]"
        }
    }

    private class CallReport(val preserveAfterRecord: (() -> Unit)? = null) {
        val admission = GateReport()
        val returned = GateReport()
        @Volatile var bodyEntered = false
        @Volatile var bodyReturnedAt: Long? = null

        fun capture() = CallFacts(admission.capture(), bodyEntered, bodyReturnedAt, returned.capture())
    }

    private class Terms(private val note: ((Any?) -> Unit)? = null) {
        @Volatile private var latest: Any? = "not reached"
        var last: String
            get() = render()
            set(value) {
                latest = value
                note?.invoke(value)
            }

        fun <T> read(name: String, expected: String, sample: () -> T): T {
            val pending = Sample(name, expected)
            latest = pending
            note?.invoke(pending)
            // Preserve the raw operand before the caller applies the original check.
            val actual = sample()
            pending.actual = actual
            return actual
        }

        fun holds(name: String, sample: () -> Boolean): Boolean = read(name, "true", sample)

        fun render(): String {
            val value = latest
            return if (value is Sample) value.capture().render() else value.toString()
        }
    }

    private class OwnerReport(private val note: (String, Any?) -> Unit) {
        val terms = Terms { note("term", it) }
        var result = "not reached"
            set(value) {
                field = value
                note("result", value)
            }

        fun operand(key: String, expected: String, read: () -> Boolean): Boolean {
            val sample = Sample(key, expected)
            note(key, sample)
            val actual = read()
            sample.actual = actual
            return actual
        }
    }

    private enum class SurfaceWait { INITIAL, PRE_ACTION, POST_ACTION }
    private enum class WaitStop { THREW_INTERRUPTION, THREW_FAILURE }
    private enum class MainProvenance { DRIVER_RECEIPT, ENCLOSING_BODY_RETURN_ONLY, EARLIER_UNAVAILABLE }

    private object ReportRender {
        fun owner(facts: Map<String, Any?>, key: String): String {
            val checkpoint = facts["$key.checkpoint"] as? Operand
            val pending = facts["$key.pending"] as? Operand
            val result = when {
                checkpoint?.actual == false -> "checkpoint refused"
                pending?.actual == true -> "pending work refused"
                else -> facts["$key.result"] ?: "unavailable at cut"
            }
            val pendingText = if (checkpoint?.actual == false) "skipped" else pending?.render() ?: "unavailable at cut"
            return "result=$result, checkpoint=${checkpoint?.render() ?: "unavailable at cut"}, pending=$pendingText, " +
                listOf("ownerMatches", "nativeOwnerMatches", "term").joinToString(", ") { name ->
                    "$name=${format(facts["$key.$name"])}"
                }
        }

        fun format(value: Any?, completionKnown: Boolean = true) = when (value) {
            is Operand -> value.render()
            is GateFacts -> value.render(completionKnown)
            is CallFacts -> value.render(completionKnown)
            null -> "unavailable at cut"
            else -> value.toString()
        }
    }

    private class CompletedMain(
        private val trace: MainFact?, private val admission: GateFacts, private val window: CallFacts
    ) {
        private var snapshot: Map<String, Any?>? = null

        // The synchronous body has already returned, so its samples have no later writer.
        fun values(): Map<String, Any?> {
            val saved = snapshot
            if (saved != null) return saved
            val captured = trace?.values().orEmpty() + mapOf("admission" to admission, "window" to window)
            snapshot = captured
            return captured
        }
    }

    private data class RefusalFacts(val occurrence: Int, val main: CompletedMain) {
        fun render() = "#$occurrence first=[${ReportRender.owner(main.values(), "first")}]"
    }

    private data class AttemptFacts(
        val occurrence: Int,
        val inventory: CallFacts,
        val main: CallFacts,
        val mainProvenance: MainProvenance,
        val knownMain: CompletedMain?,
        val mainAfterRecord: Map<String, Any?>?,
        val observed: String,
        val sampleReturn: GateFacts,
        val interval: GateFacts,
        val pause: String
    ) {
        private fun mainDetails(facts: Map<String, Any?>, completionKnown: Boolean): String {
            fun fact(name: String) = ReportRender.format(facts[name], completionKnown)
            return "mainAdmission=[${fact("admission")}] mainPhase=${fact("main.phase")} " +
                "first=[${ReportRender.owner(facts, "first")}] geometry=${fact("geometry.term")} " +
                "window=[${fact("window")}] second=[${ReportRender.owner(facts, "second")}]"
        }

        fun render(): String {
            val known = if (knownMain == null) "unavailable" else mainDetails(knownMain.values(), completionKnown = true)
            val later = mainAfterRecord?.let {
                " mainPostRecord=[arrival before record unknown; ${mainDetails(it, completionKnown = false)}]"
            } ?: ""
            return "occurrence #$occurrence inventory=[${inventory.render()}] main=[${main.render()}] " +
                "mainKnown=$mainProvenance [$known]$later observed=$observed " +
                "sampleReturn=[${sampleReturn.render()}] interval=[${interval.render()}] pause=$pause"
        }
    }

    private class AttemptReport(private val occurrence: Int) {
        private val mainTrace = MainTrace()
        private val mainNote = mainTrace.scope("main")
        private val geometryNote = mainTrace.scope("geometry")
        val inventory = CallReport(preserveAfterRecord = ::preserveAfterRecord)
        val main = CallReport(preserveAfterRecord = ::preserveAfterRecord)
        val mainAdmission = GateReport()
        val firstOwner = OwnerReport(mainTrace.scope("first"))
        val secondOwner = OwnerReport(mainTrace.scope("second"))
        val geometryTerms = Terms { geometryNote("term", it) }
        val window = CallReport()
        val sampleReturn = GateReport()
        val interval = GateReport()
        var mainPhase = "not entered"
            set(value) {
                field = value
                mainNote("phase", value)
            }
        var observed = "unavailable"
        var pause = "not reached"
        private var recordedFaultFacts: AttemptFacts? = null
        private var recordedFaultCaptured = false
        private var completedMain: CompletedMain? = null

        private fun capture(afterRecord: Boolean): AttemptFacts {
            val enclosing = main.capture()
            val provenance = when {
                observed != "unavailable" -> MainProvenance.DRIVER_RECEIPT
                enclosing.bodyReturnedAt != null -> MainProvenance.ENCLOSING_BODY_RETURN_ONLY
                else -> MainProvenance.EARLIER_UNAVAILABLE
            }
            // An already-returned synchronous Main body has finished writing this attempt.
            // Without that return, a history read after record cannot date those facts.
            val completed = provenance != MainProvenance.EARLIER_UNAVAILABLE
            return AttemptFacts(occurrence, inventory.capture(), enclosing, provenance,
                if (completed) confirmedMain() else null,
                if (!completed && afterRecord) mainFactsAfterRecord() else null,
                observed, sampleReturn.capture(), interval.capture(), pause)
        }

        fun preserveAfterRecord() {
            if (recordedFaultCaptured) return
            recordedFaultCaptured = true
            try {
                recordedFaultFacts = capture(afterRecord = true)
            } catch (_: Throwable) {
                // Diagnostic capture cannot replace an existing failure.
            }
        }

        private fun confirmedMain(): CompletedMain {
            val saved = completedMain
            if (saved != null) return saved
            val captured = CompletedMain(mainTrace.latest, mainAdmission.capture(), window.capture())
            completedMain = captured
            return captured
        }

        private fun mainFactsAfterRecord(): Map<String, Any?> {
            val snapshot = mainTrace.latest?.values().orEmpty()
            return snapshot + mapOf("admission" to mainAdmission.capture(), "window" to window.capture())
        }

        fun refusal() = RefusalFacts(occurrence, confirmedMain())

        fun facts() = if (recordedFaultCaptured) recordedFaultFacts else capture(afterRecord = false)
    }

    private class WaitReport(private val wait: SurfaceWait, private val changed: Boolean) {
        private var count = 0
        private var latest: AttemptReport? = null
        private var firstRefusal: AttemptReport? = null
        private var latestRefusal: AttemptReport? = null
        private var stopKind: WaitStop? = null

        fun begin() = AttemptReport(++count).also { latest = it }

        fun refused(attempt: AttemptReport) {
            if (firstRefusal == null) firstRefusal = attempt
            latestRefusal = attempt
        }

        fun endingAfterRecord(failure: Throwable) {
            stopKind = if (failure is InterruptedException) WaitStop.THREW_INTERRUPTION else WaitStop.THREW_FAILURE
            latest?.preserveAfterRecord()
        }

        fun describe(): String {
            val newest = latest?.facts()?.render() ?: if (stopKind == null) "not entered" else "unavailable at cut"
            val stop = stopKind?.let { " stop=$it effect=unknown" } ?: ""
            return "$wait changed=$changed firstDriverRefusal=${firstRefusal?.refusal()?.render() ?: "none"} " +
                "latestDriverRefusal=${latestRefusal?.refusal()?.render() ?: "none"} newest=$newest$stop"
        }
    }

    private class JoinReport {
        var iteration = 0
        var admission = GateReport()
        var awaited: Boolean? = null
        var latchDone: Boolean? = null
        var latchReturnedAt: Long? = null
        var latchLimit: Long? = null
        var lastInterruptedIteration: Int? = null
        val terms = Terms()
        val returned = GateReport()

        fun begin() {
            iteration++
            admission = GateReport()
            awaited = null
            latchDone = null
            latchReturnedAt = null
            latchLimit = null
        }

        private fun latchResult(): String {
            val done = latchDone ?: return "unavailable"
            val sample = latchReturnedAt ?: return "unavailable"
            val cap = latchLimit ?: return "unavailable"
            val comparison = when {
                !done -> "skipped"
                sample < cap -> "before cap"
                sample == cap -> "equal to cap"
                else -> "after cap"
            }
            return "done=$done at=$sample cap=$cap timeComparison=$comparison"
        }

        fun describe() = "iteration=$iteration admission=[${admission.capture().render()}] " +
            "awaited=$awaited latch=${latchResult()} lastInterruptedIteration=$lastInterruptedIteration " +
            "term=${terms.render()} return=[${returned.capture().render()}]"
    }

    private fun finishWaitAfterRecord(failure: Throwable) {
        val wait = activeSurfaceWait ?: return
        wait.endingAfterRecord(failure)
        activeSurfaceWait = null
    }

    private fun now() = SystemClock.elapsedRealtime()
    private fun cap() = minOf(end, now() + LOCAL_MS)

    @Synchronized private fun record(failure: Throwable, site: String) {
        if (driver.isInterrupted) restoreInterrupt = true
        val saved = first
        if (saved == null) {
            firstSite = site
            drain = minOf(end + DRAIN_MS, now() + DRAIN_MS)
            first = failure
        } else if (failure !== saved) {
            try {
                if (saved.suppressed.none { it === failure }) saved.addSuppressed(failure)
            } catch (_: Throwable) {
                // The original fault remains primary.
            }
        }
    }

    private fun gate(
        site: String, limit: Long = end, closing: Boolean = false, report: GateReport? = null
    ): Long {
        phase = site
        report?.site = site
        val current = Thread.currentThread()
        val driverInterrupted = driver.isInterrupted
        if (driverInterrupted || current.isInterrupted) {
            if (driverInterrupted) restoreInterrupt = true
            record(InterruptedException(site), site)
            if (closing && current === driver) Thread.interrupted()
            report?.interruptObserved = true
        }
        val time = now()
        if (!closing) {
            val prior = first
            report?.prior = prior
            prior?.let { throw it }
        }
        val effective = if (closing && first != null) minOf(limit, drain) else limit
        report?.elapsed = time
        report?.cap = effective
        if (time >= effective) throw TimeoutException(site + " at=" + time + " cap=" + effective)
        report?.passed = true
        return time
    }

    private inline fun <T> observe(site: String, report: CallReport? = null, body: () -> T): T {
        try {
            return body()
        } catch (failure: Throwable) {
            record(failure, site + " phase=" + phase)
            report?.preserveAfterRecord?.invoke()
            if (site == "owned body") finishWaitAfterRecord(failure)
            throw failure
        }
    }

    private fun <T> call(site: String, limit: Long, report: CallReport? = null, body: () -> T): T = observe(site, report) {
        gate(site + " entered", limit, report = report?.admission)
        report?.bodyEntered = true
        val value = body()
        val returned = now()
        report?.bodyReturnedAt = returned
        phase = site + " returned at=" + returned
        gate(phase, limit, report = report?.returned)
        value
    }

    private fun duty(site: String, body: () -> Unit) {
        try { observe(site, body = body) } catch (_: Throwable) { /* Continue independent mandatory release. */ }
    }

    private val outer = TestRule { inner, _ ->
        object : Statement() {
            override fun evaluate() {
                driver = Thread.currentThread()
                end = now() + OUTER_MS
                try {
                    duty("inner rule") {
                        gate("inner rule entry")
                        inner.evaluate()
                        gate("inner rule returned")
                    }
                    try {
                        if (first == null) {
                            observe("scratch retirement") {
                                check(complete && joined && publications.get() == 1)
                                removeScratch()
                            }
                        }
                    } finally {
                        closePin()
                    }
                    if (first == null) {
                        Log.i("ProOpacityS6Undo", "enabled=$enabledOpacity inherited=$inheritedOpacity " +
                            "undoEnteredAt=$undoEnteredAt undoReturnedAt=$undoReturnedAt undoAccepted=$undoAccepted " +
                            "publications=${publications.get()} joined=$joined pinClose=$pinClose")
                    }
                    gate("outer handback")
                } catch (failure: Throwable) {
                    record(failure, phase)
                    val primary = checkNotNull(first)
                    val report = "first=" + firstSite + " phase=" + phase + " action=" + action +
                        " publications=" + publications.get() + " joined=" + joined + " body=" + complete +
                        " pinClose=" + pinClose
                    try {
                        val waits = SurfaceWait.values().joinToString(" | ") { wait ->
                            surfaceWaits[wait.ordinal]?.describe() ?: "$wait not entered"
                        }
                        val detail = report + " expectedMount=$mountTag" +
                            " enabled=$enabledOpacity inherited=$inheritedOpacity" +
                            " undoEnteredAt=$undoEnteredAt undoReturnedAt=$undoReturnedAt undoAccepted=$undoAccepted" +
                            " mountBaseline=[${mountBaseline.last}] publicationDocument=[${publicationDocument.last}]" +
                            " waits={$waits} join={${joinReport.describe()}}"
                        Log.e("ProOpacityS6Undo", detail)
                        primary.addSuppressed(AssertionError(detail))
                    } catch (_: Throwable) { /* Keep the first observed fault. */ }
                    throw primary
                } finally {
                    if (restoreInterrupt) driver.interrupt()
                }
            }
        }
    }

    @get:Rule val rules: TestRule = RuleChain.outerRule(outer).around(ui)

    private fun privateContext(limit: Long): Context {
        val dir = activity.noBackupFilesDir
        gate("scratch creation", limit)
        val folder = Files.createTempDirectory(dir.toPath(), "opacity-s6-undo-").toFile()
        scratch = folder
        gate("scratch created", limit)
        check(folder.canonicalFile.parentFile == dir.canonicalFile)
        scratchId = Os.lstat(folder.path)
        gate("pin scratch", limit)
        val descriptor = Os.open(folder.path, OsConstants.O_NOFOLLOW or OsConstants.O_RDONLY or OsConstants.O_CLOEXEC, 0)
        // Retain custody of the returned descriptor before verifying the directory.
        pin = descriptor
        acquiredPin = descriptor
        checkScratch()
        gate("scratch verified", limit)
        return object : ContextWrapper(activity) {
            override fun getDataDir() = folder
            override fun getFilesDir() = folder
            override fun getCacheDir() = folder
            override fun getNoBackupFilesDir() = folder
            override fun getApplicationContext(): Context = this
        }
    }

    private fun checkScratch() {
        val folder = checkNotNull(scratch)
        val original = checkNotNull(scratchId)
        val descriptor = checkNotNull(pin)
        for (actual in listOf(Os.lstat(folder.path), Os.fstat(descriptor))) {
            check(OsConstants.S_ISDIR(actual.st_mode))
            check(actual.st_dev == original.st_dev && actual.st_ino == original.st_ino)
        }
        check(checkNotNull(folder.list()).isEmpty()) { "Unexpected generated scratch inventory" }
    }

    private fun removeScratch() {
        gate("scratch retirement admission")
        checkScratch()
        val folder = checkNotNull(scratch)
        gate("scratch unlink")
        Files.delete(folder.toPath())
        gate("scratch unlink returned")
        check(Files.notExists(folder.toPath(), NOFOLLOW_LINKS))
    }

    private enum class PinClose { NEVER_ENTERED, ENTERED_OUTCOME_UNKNOWN, RETURNED_SUCCESS }

    private fun closePin() {
        val descriptor = pin ?: return
        duty("scratch pin release") {
            check(pinClose == PinClose.NEVER_ENTERED && acquiredPin === descriptor) {
                "No proved never-entered close for the captured scratch pin"
            }
            val localLimit = now() + LOCAL_MS
            var limit = minOf(localLimit, end)
            var site = "scratch pin release"
            if (first == null) {
                try {
                    gate("$site admission", limit, closing = true)
                } catch (timeout: TimeoutException) {
                    // This gate can fail before the syscall. Keep that fault even if release succeeds.
                    record(timeout, "$site admission")
                }
            }
            if (first != null) {
                site = "scratch pin failure-only release"
                limit = minOf(localLimit, drain)
                gate("$site admission", limit, closing = true)
            }
            pinClose = PinClose.ENTERED_OUTCOME_UNKNOWN
            Os.close(descriptor)
            pinClose = PinClose.RETURNED_SUCCESS
            pin = null
            acquiredPin = null
            gate("$site returned", limit, closing = true)
        }
    }

    private fun mount(limit: Long) {
        activity = call("activity", limit) { ui.activity }
        mountBaseline.last = "generated locked and unlocked owner documents"
        check(ProMath.valid(unlocked) && ProMath.valid(locked) && unlocked !== locked &&
            unlocked.copy(layerTree = lockedTree) == locked)
        for ((tree, pairLocked) in listOf(unlockedTree to false, lockedTree to true)) {
            check(tree.paintOrder == listOf(aId, baseId, bId))
            val pair = tree.node(pairId)
            val leaf = tree.node(bId)
            check(pair is ProLayerNode.Group && pair.name == "Pair" && pair.locked == pairLocked &&
                pair.children.map { it.id } == listOf(baseId, bId) &&
                pair.children[1] === leaf && leaf is ProLayerNode.Layer && !leaf.locked &&
                leaf.clippingBase == null && tree.canEdit(bId) == !pairLocked &&
                tree.canChangeLock(bId) == !pairLocked)
        }
        check(locked.layers[0] === a && locked.layers[1] === base && locked.layers[2] === b &&
            unlocked.layers.indices.all { unlocked.layers[it] === locked.layers[it] } &&
            b.layerId == bId && b.visible && b.blend == ProBlend.NORMAL &&
            b.opacity.toRawBits() == BASE_VALUE.toRawBits())
        mountBaseline.last = "fresh open B session and exact seeded history"
        check(seed.sourceRevision == 0L && seed.contentRevision == 1L &&
            seed.selectedLayer == 2 && seed.layerPropertiesOpen && seed.panelExpanded &&
            seed.chromeVisible && seed.viewport == ProViewport() && seed.nextWorkId == 1L &&
            seed.saveTarget === target && seed.resetDocument === locked && seed.entryDocument === locked &&
            seed.history.undo.single() === undoEntry && seed.history.redo.isEmpty() &&
            seed.settledContext == null && seed.settledContextDocument == null && seed.checkpointBinding == null)
        val scratchContext = privateContext(limit)
        call("owned mount", limit) {
            ui.runOnUiThread {
                observe("install composition") {
                    gate("install on Main", limit)
                    host = checkNotNull(activity.findViewById<ViewGroup>(android.R.id.content))
                    check(host.childCount == 0)
                    val context = AndroidUiDispatcher.Main + parent + CoroutineExceptionHandler { _, failure ->
                        record(failure, "owned recomposer")
                    }
                    val recomposer = Recomposer(context)
                    engine = recomposer
                    runner = CoroutineScope(context).launch { recomposer.runRecomposeAndApplyChanges() }
                    view = ComposeView(activity)
                    view.setParentCompositionContext(recomposer)
                    view.setContent {
                        CompositionLocalProvider(LocalContext provides scratchContext) {
                            MaterialTheme(colorScheme = darkColorScheme()) {
                                DisposableEffect(Unit) {
                                    observe("mounted") { check(++mounts == 1 && disposals == 0) }
                                    onDispose { observe("disposed") { check(++disposals == 1) } }
                                }
                                Box(Modifier.fillMaxSize().testTag(mountTag), propagateMinConstraints = true) {
                                    ProWorkspaceScreenContent(
                                        document = document.value,
                                        session = session.value,
                                        onDocument = ::publication,
                                        onSession = { session.value = it },
                                        onBack = { observe("unexpected Back") { error("Unexpected navigation") } },
                                        onSwitch = { observe("unexpected switch") { error("Unexpected navigation") } }
                                    )
                                }
                            }
                        }
                    }
                    gate("attach content", limit)
                    activity.setContentView(view)
                    windowToken = checkNotNull(view.windowToken)
                }
            }
        }
    }

    @Volatile private var retiring = false
    @Volatile private var actionLimit = 0L

    private fun publication(next: ProDocument) = observe("registered Undo publication") {
        val count = publications.incrementAndGet()
        check(requestEntered && !retiring && count == 1) { "Uncommissioned or duplicate document publication" }
        gate("publication admission", actionLimit)
        check(Looper.myLooper() === Looper.getMainLooper() && mounts == 1 && disposals == 0)
        check(publicationDocument.holds("published exact prior locked object") { next === locked } &&
            document.value === unlocked && next.layerTree === lockedTree && next.layers[2] === b &&
            next.layers[0] === a && next.layers[1] === base &&
            next.layers.map { it.uri } == unlocked.layers.map { it.uri })
        result = next
        document.value = next
        gate("publication returned", actionLimit)
        Unit
    }

    private data class Surface(
        val root: SemanticsNode,
        val deck: SemanticsNode,
        val slider: SemanticsNode,
        val undo: SemanticsNode,
        val child: View,
        val token: IBinder,
        val windowId: Int,
        val sliderScreen: Rect,
        val undoScreen: Rect,
        val checkpoint: ProCheckpointBinding,
    )

    private fun same(a: SemanticsNode, b: SemanticsNode): Boolean =
        a.root === b.root && a.id == b.id && a.layoutInfo === b.layoutInfo

    private fun belongs(node: SemanticsNode, ancestor: SemanticsNode): Boolean =
        generateSequence(node.parent) { it.parent }.any { same(it, ancestor) }

    private fun sameMount(a: Surface, b: Surface): Boolean =
        same(a.root, b.root) && same(a.deck, b.deck) && same(a.slider, b.slider) &&
            a.child === b.child && a.token === b.token && a.windowId == b.windowId

    private fun checkOwner(changed: Boolean, owner: OwnerReport): Boolean {
        val term = owner.terms
        owner.result = "checking hard owner terms"
        check(term.holds("on Main") { Looper.myLooper() === Looper.getMainLooper() })
        check(term.read("mounts", "1") { mounts } == 1 &&
            term.read("disposals", "0") { disposals } == 0 &&
            term.holds("parent active") { parent.isActive } &&
            term.read("runner active", "true") { runner?.isActive } == true)
        check(term.read("lifecycle", "RESUMED") { activity.lifecycle.currentState } == Lifecycle.State.RESUMED &&
            !term.read("activity finishing", "false") { activity.isFinishing } &&
            !term.read("activity destroyed", "false") { activity.isDestroyed })
        check(term.holds("exact activity host") { activity.findViewById<ViewGroup>(android.R.id.content) === host } &&
            term.read("host child count", "1") { host.childCount } == 1 &&
            term.holds("exact mounted view at child zero") { host.getChildAt(0) === view } &&
            term.holds("view parent is host") { view.parent === host })
        check(term.holds("view attached") { view.isAttachedToWindow } &&
            term.holds("view shown") { view.isShown } &&
            term.holds("view focused") { view.hasWindowFocus() } &&
            term.holds("mount token present") { windowToken != null } &&
            term.holds("view token matches") { view.windowToken === windowToken } &&
            term.holds("host token matches") { host.windowToken === windowToken })

        val wanted = if (changed) locked else unlocked
        val wantedCount = if (changed) 1 else 0
        check(term.read("publications", "$wantedCount") { publications.get() } == wantedCount &&
            term.holds("exact mounted document") { document.value === wanted } &&
            term.holds("exact registered result") { result === (if (changed) locked else null) })
        val current = session.value
        check(term.holds("same fresh unnamed owner and work") {
            current.ownerId == seed.ownerId && current.nativeOwnerKey() == seed.nativeOwnerKey() &&
                current.saveTarget === target && current.nextWorkId == 1L
        })
        check(term.holds("same open B Properties") {
            current.documentEstablished && current.section == seed.section &&
                current.layerPropertiesOpen && current.panelExpanded && current.chromeVisible &&
                current.viewport == ProViewport() && current.transform == seed.transform &&
                current.selectedLayer == 2 && wanted.layers[2] === b &&
                wanted.layers[0] === a && wanted.layers[1] === base
        })
        check(term.holds("same original and source") {
            current.entryDocument === locked && current.resetDocument === locked &&
                current.sourceRevision == 0L && wanted.layerTree === (if (changed) lockedTree else unlockedTree)
        })
        if (!owner.operand("checkpoint", "true") { current.isCheckpointReadyFor(wanted) }) return false
        if (owner.operand("pending", "false") { checkNotNull(engine).hasPendingWork }) return false
        owner.result = "checking history"
        val revision = if (changed) 2L else 1L
        check(term.read("content revision", "$revision") { current.contentRevision } == revision)
        val binding = checkNotNull(current.checkpointBinding)
        check(current.baselines[target.workId]?.entryDocument === locked)
        val history = current.history
        val observed = if (changed) {
            check(history.undo.isEmpty() && binding !== checkNotNull(beforeCheckpoint))
            history.redo.single()
        } else {
            check(history.redo.isEmpty())
            history.undo.single().also { check(it === undoEntry) }
        }
        check(term.holds("exact history document/reset/selection/target") {
            observed.document === (if (changed) redoEntry.document else undoEntry.document) &&
                observed.resetDocument === locked && observed.selectedLayer == 2 &&
                observed.saveTarget === target
        })
        owner.result = "accepted"
        return true
    }

    @Suppress("DEPRECATION")
    private fun visible(node: SemanticsNode): Boolean =
        node.layoutInfo.coordinates.isAttached && node.layoutInfo.isPlaced &&
            SemanticsProperties.HideFromAccessibility !in node.config &&
            SemanticsProperties.InvisibleToUser !in node.config &&
            node.boundsInWindow.let { it.isFinite && !it.isEmpty }

    private fun headerControl(
        inventory: List<SemanticsNode>, header: SemanticsNode, name: String, enabled: Boolean,
    ): SemanticsNode {
        val owner = inventory.single { belongs(it, header) &&
            it.config.getOrNull(SemanticsProperties.ContentDescription)?.singleOrNull() == name }
        check(visible(owner) && owner.config.getOrNull(SemanticsProperties.Role) == Role.Button)
        check((SemanticsProperties.Disabled !in owner.config) == enabled)
        if (enabled) check(owner.config.getOrNull(SemanticsActions.OnClick)?.action != null)
        return owner
    }

    private fun observeSurface(changed: Boolean, limit: Long, attempt: AttemptReport): Surface? {
        val inventory = call("Compose inventory", limit, attempt.inventory) {
            ui.onAllNodes(SemanticsMatcher("mounted semantics") { true }, useUnmergedTree = true)
                .fetchSemanticsNodes()
        }
        return call("Compose owner and screen bounds", limit, attempt.main) {
            ui.runOnUiThread {
                attempt.mainPhase = "Main admission"
                gate("inspect Compose scene on Main", limit, report = attempt.mainAdmission)
                attempt.mainPhase = "first owner"
                if (!checkOwner(changed, attempt.firstOwner)) {
                    attempt.mainPhase = "first owner not settled; geometry and second owner skipped"
                    return@runOnUiThread null
                }
                val checkpoint = checkNotNull(session.value.checkpointBinding)
                val term = attempt.geometryTerms
                attempt.mainPhase = "geometry and semantics"
                term.last = "unique mounted root, deck, and header"
                val root = inventory.single { hasTestTag(mountTag).matches(it) }
                check(inventory.all { it.root === root.root && !isPopup().matches(it) && !isDialog().matches(it) })
                val deck = inventory.single { deckTag.matches(it) && belongs(it, root) }
                val header = inventory.single { hasTestTag("workspace-header").matches(it) && belongs(it, root) }
                val undo = headerControl(inventory, header, "Undo", !changed)
                headerControl(inventory, header, "Redo", changed)
                val deckNodes = inventory.filter { belongs(it, deck) }
                check(deckNodes.none { hasTestTag("pro-selected-group").matches(it) })
                val title = deckNodes.single { bTitle.matches(it) }
                val slider = inventory.single { opacityTag.matches(it) }
                check(belongs(slider, deck))
                val label = deckNodes.single { hasText("Layer opacity · 50%", substring = false).matches(it) }
                val normal = deckNodes.single { hasText("Blend mode: Normal", substring = false).matches(it) }
                term.last = "visible same-deck title, label, mode and reason"
                check(listOf(root, deck, header, title, slider, label, normal).all(::visible))
                val reasons = deckNodes.filter { hasText("Locked by group", substring = false).matches(it) }
                if (changed) check(visible(reasons.single())) else check(reasons.isEmpty())
                check(deckNodes.none {
                    hasText("This layer is locked.", substring = false).matches(it) ||
                        hasText("This layer is unavailable for editing.", substring = false).matches(it) ||
                        hasText("Finish the current operation to change this layer.", substring = false).matches(it)
                })
                term.last = "current Slider effective state and range"
                check((SemanticsProperties.Disabled in slider.config) == changed &&
                    slider.config.getOrNull(SemanticsProperties.ContentDescription)?.singleOrNull() == "Layer opacity" &&
                    slider.config.getOrNull(SemanticsProperties.StateDescription) == "50%")
                if (!changed) check(slider.config.getOrNull(SemanticsActions.SetProgress)?.action != null)
                val range = checkNotNull(slider.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo))
                check(range.range == 0f..1f && range.current.toRawBits() == BASE_VALUE.toRawBits() && range.steps == 0)

                val child = root.root as View
                val token = checkNotNull(windowToken)
                check(view.childCount == 1 && view.getChildAt(0) === child && child.parent === view &&
                    child.isAttachedToWindow && child.isShown && child.hasWindowFocus() && child.windowToken === token)
                attempt.mainPhase = "native host window"
                val windowId = call("host window ID", limit, attempt.window) {
                    val info = checkNotNull(child.createAccessibilityNodeInfo())
                    try { info.windowId } finally { info.recycle() }
                }
                check(windowId >= 0)
                attempt.mainPhase = "screen projection"
                val sliderScreen = screenBounds(slider, child)
                val undoScreen = screenBounds(undo, child)
                attempt.mainPhase = "second owner"
                check(checkOwner(changed, attempt.secondOwner) &&
                    session.value.checkpointBinding === checkpoint) { "Owner or checkpoint changed within sample" }
                attempt.mainPhase = "matched Surface formed on Main"
                Surface(root, deck, slider, undo, child, token, windowId, sliderScreen, undoScreen, checkpoint)
            }
        }
    }

    private fun screenBounds(node: SemanticsNode, child: View): Rect {
        val origin = IntArray(2)
        child.getLocationOnScreen(origin)
        val bounds = node.boundsInRoot
        check(bounds.isFinite && !bounds.isEmpty)
        val rect = Rect(
            floor(bounds.left + origin[0]).toInt(), floor(bounds.top + origin[1]).toInt(),
            ceil(bounds.right + origin[0]).toInt(), ceil(bounds.bottom + origin[1]).toInt()
        )
        val visible = Rect()
        check(child.getLocalVisibleRect(visible))
        visible.offset(origin[0], origin[1])
        val display = Rect()
        child.getWindowVisibleDisplayFrame(display)
        check(!rect.isEmpty && visible.contains(rect) && display.contains(rect))
        return rect
    }

    private fun settledSurface(wait: SurfaceWait, changed: Boolean, limit: Long): Surface {
        val report = WaitReport(wait, changed)
        surfaceWaits[wait.ordinal] = report
        activeSurfaceWait = report
        while (true) {
            val attempt = report.begin()
            val observed = observeSurface(changed, limit, attempt)
            attempt.observed = if (observed == null) {
                report.refused(attempt)
                "null returned to driver"
            } else {
                "matched Surface returned to driver"
            }
            gate("Compose sample returned", limit, report = attempt.sampleReturn)
            if (observed != null) {
                activeSurfaceWait = null
                return observed
            }
            val before = gate("passive settle interval", limit, report = attempt.interval)
            try {
                observe("passive settle interval") {
                    try {
                        attempt.pause = "entered; return unavailable"
                        Thread.sleep(minOf(20L, limit - before))
                        attempt.pause = "returned"
                    } catch (interrupted: InterruptedException) {
                        if (Thread.currentThread() === driver) restoreInterrupt = true
                        throw interrupted
                    }
                }
            } catch (interrupted: InterruptedException) {
                // The passive observe call has already recorded this exact sleep failure.
                attempt.pause = "sleep threw InterruptedException"
                throw interrupted
            }
        }
    }

    private enum class NativeTarget { OPACITY, UNDO }

    private data class NativeEntry(val node: AccessibilityNodeInfo, val parent: Int)
    private data class NativeReceiver(val root: AccessibilityNodeInfo, val node: AccessibilityNodeInfo)
    private data class NativeOpacity(
        val id: Int,
        val tag: String,
        val name: String,
        val projectedState: String,
        val enabled: Boolean,
        val rangeType: Int,
        val minBits: Int,
        val maxBits: Int,
        val currentBits: Int,
        val actionIds: List<Int>,
        val descriptionChild: Boolean,
        val api: Int,
    )

    private val nativeHandles = IdentityHashMap<AccessibilityNodeInfo, Boolean>()
    private var enabledOpacity: NativeOpacity? = null
    private var inheritedOpacity: NativeOpacity? = null
    @Volatile private var undoEnteredAt: Long? = null
    @Volatile private var undoReturnedAt: Long? = null
    @Volatile private var undoAccepted: Boolean? = null

    private fun nodeCall(site: String, limit: Long, obtain: () -> AccessibilityNodeInfo?): AccessibilityNodeInfo =
        call(site, limit) {
            val acquired = checkNotNull(obtain()) { "Missing " + site }
            nativeHandles[acquired] = true
            acquired
        }

    private fun requireWindow(node: AccessibilityNodeInfo, surface: Surface) {
        check(node.windowId == surface.windowId && node.packageName?.toString() == activity.packageName)
    }

    private fun <T> readExtra(
        node: AccessibilityNodeInfo, key: String, limit: Long, typed: (Any?) -> T,
    ): T = call("native extra-data refresh $key", limit) {
        check(key in node.availableExtraData) { "Unadvertised native identity extra $key" }
        check(node.refreshWithExtraData(key, Bundle())) { "Native identity refresh refused for $key" }
        val extras = node.extras
        check(extras.containsKey(key)) { "Missing returned native identity extra $key" }
        typed(extras.get(key))
    }

    private fun readTag(node: AccessibilityNodeInfo, limit: Long): String =
        readExtra(node, TAG_EXTRA, limit) { checkNotNull(it as? String) { "Returned native tag is not a String" } }

    private fun readId(node: AccessibilityNodeInfo, limit: Long): Int =
        readExtra(node, ID_EXTRA, limit) { checkNotNull(it as? Int) { "Returned native ID is not an Int" } }

    private fun nativeBounds(node: AccessibilityNodeInfo): Rect = Rect().also { node.getBoundsInScreen(it) }

    private fun requireConnected(
        queue: List<NativeEntry>, index: Int, surface: Surface, limit: Long,
    ) {
        var offset = index
        var current = queue[index].node
        requireWindow(current, surface)
        while (queue[offset].parent >= 0) {
            val previous = current
            val parent = nodeCall("native connected ancestor", limit) { previous.parent }
            offset = queue[offset].parent
            check(parent == queue[offset].node) { "Native receiver ancestry changed" }
            requireWindow(parent, surface)
            current = parent
        }
        check(offset == 0 && current == queue.first().node)
    }

    private fun nativeName(
        node: AccessibilityNodeInfo, surface: Surface, expected: String, limit: Long,
    ): Pair<String, Boolean> {
        val own = node.contentDescription?.toString()
        if (!own.isNullOrEmpty()) {
            check(own == expected) { "Wrong native receiver name" }
            return checkNotNull(own) to false
        }

        val childCount = node.childCount
        check(childCount in 1..MAX_NATIVE_NODES) { "Missing native receiver name" }
        val descriptions = ArrayList<AccessibilityNodeInfo>()
        for (index in 0 until childCount) {
            val child = nodeCall("native description child", limit) { node.getChild(index) }
            requireWindow(child, surface)
            check(call("refresh description child", limit) { child.refresh() })
            requireWindow(child, surface)
            if (!child.contentDescription.isNullOrEmpty()) descriptions += child
        }
        val named = descriptions.single()
        val parent = nodeCall("current description parent", limit) { named.parent }
        requireWindow(parent, surface)
        check(parent == node && named.isVisibleToUser &&
            named.contentDescription?.toString() == expected && !named.isClickable && !named.isLongClickable &&
            !named.isEditable && !named.isScrollable && named.text.isNullOrEmpty() && named.rangeInfo == null)
        // The provider can expose focus and text traversal even for a descriptive child.
        val descriptionActions = setOf(
            AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS,
            AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS,
            AccessibilityNodeInfo.ACTION_SET_SELECTION,
            AccessibilityNodeInfo.ACTION_NEXT_AT_MOVEMENT_GRANULARITY,
            AccessibilityNodeInfo.ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY,
        )
        check(named.actionList.all { it.id in descriptionActions }) { "Interactive native name substitute" }
        return expected to true
    }

    private fun boundNative(
        automation: UiAutomation, surface: Surface, kind: NativeTarget, changed: Boolean, limit: Long,
    ): NativeReceiver {
        val root = nodeCall("active native root", limit) { automation.rootInActiveWindow }
        val compose = if (kind == NativeTarget.OPACITY) surface.slider else surface.undo
        val screen = if (kind == NativeTarget.OPACITY) surface.sliderScreen else surface.undoScreen
        val queue = arrayListOf(NativeEntry(root, -1))
        var matched = -1
        var cursor = 0
        while (cursor < queue.size) {
            gate("native tree entry", limit)
            val node = queue[cursor].node
            requireWindow(node, surface)
            val matches = when (kind) {
                NativeTarget.OPACITY -> TAG_EXTRA in node.availableExtraData && readTag(node, limit) == SLIDER_TAG
                NativeTarget.UNDO -> ID_EXTRA in node.availableExtraData && nativeBounds(node) == screen &&
                    readId(node, limit) == compose.id
            }
            if (matches) {
                check(matched == -1) { "Multiple matching native receivers" }
                matched = cursor
            }
            val children = call("native child count", limit) { node.childCount }
            check(children in 0..(MAX_NATIVE_NODES - queue.size)) { "Native tree limit" }
            for (index in 0 until children) {
                val child = nodeCall("native child", limit) { node.getChild(index) }
                queue.add(NativeEntry(child, cursor))
            }
            cursor++
        }
        check(matched >= 0) { "Missing connected native receiver" }
        val node = queue[matched].node
        check(call("current native receiver refresh", limit) { node.refresh() })
        val tag = if (kind == NativeTarget.OPACITY) readTag(node, limit) else null
        if (kind == NativeTarget.OPACITY) check(tag == SLIDER_TAG)
        val id = readId(node, limit)
        check(id == compose.id) { "Current native semantics ID differs from the Compose owner" }
        requireWindow(node, surface)
        check(node.isVisibleToUser && nativeBounds(node) == screen) { "Native visible bounds differ from owner" }
        requireConnected(queue, matched, surface, limit)
        val currentRoot = nodeCall("recheck active native root", limit) { automation.rootInActiveWindow }
        requireWindow(currentRoot, surface)
        check(currentRoot == root)
        val (name, onChild) = nativeName(node, surface, if (kind == NativeTarget.OPACITY) "Layer opacity" else "Undo", limit)
        val actions = node.actionList.map { it.id }
        if (kind == NativeTarget.OPACITY) {
            val api = Build.VERSION.SDK_INT
            val projected = when (api) {
                29 -> AccessibilityNodeInfoCompat.wrap(node).stateDescription
                35 -> node.stateDescription
                else -> error("Unqualified state-description API")
            }?.toString()
            check(projected == "50%") { "Missing or wrong projected native percent" }
            val range = checkNotNull(node.rangeInfo) { "Missing native opacity range" }
            val progress = AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id
            check(node.className?.toString() == "android.widget.SeekBar" &&
                range.type == AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_FLOAT &&
                range.min.toRawBits() == 0f.toRawBits() && range.max.toRawBits() == 1f.toRawBits() &&
                range.current.toRawBits() == BASE_VALUE.toRawBits()) { "Wrong native role or opacity range" }
            check(node.isEnabled == !changed && actions.count { it == progress } == (if (changed) 0 else 1)) {
                "Wrong current native enabled/progress availability"
            }
            val facts = NativeOpacity(id, checkNotNull(tag), name, checkNotNull(projected), node.isEnabled, range.type,
                range.min.toRawBits(), range.max.toRawBits(), range.current.toRawBits(), actions, onChild, api)
            if (changed) inheritedOpacity = facts else enabledOpacity = facts
        } else {
            check(node.isEnabled && node.isClickable && actions.count { it == AccessibilityNodeInfo.ACTION_CLICK } == 1)
        }
        gate("current native $kind returned", limit)
        return NativeReceiver(root, node)
    }

    private fun releaseNativeHandles() {
        val limit = minOf(now() + LOCAL_MS, if (first == null) end else drain)
        for (handle in nativeHandles.keys.toList()) {
            duty("release native handle") {
                gate("native handle release admission", limit, closing = true)
                handle.recycle()
                nativeHandles.remove(handle)
                gate("native handle release returned", limit, closing = true)
            }
        }
    }

    private fun requestUndo(binding: NativeReceiver, limit: Long) = observe("native Undo request") {
        check(Thread.currentThread() === driver && Looper.myLooper() !== Looper.getMainLooper())
        check(!requestEntered && publications.get() == 0 && result == null && !retiring)
        gate("native Undo admitted", limit)
        action = "Undo admitted; entry unobserved"
        actionLimit = limit
        undoEnteredAt = gate("native Undo ingress", limit)
        requestEntered = true
        action = "one native Undo entered; return unobserved"
        val accepted = binding.node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val returned = now()
        undoReturnedAt = returned
        undoAccepted = accepted
        action = "one native Undo returned=$accepted at=$returned"
        gate("native Undo returned", limit)
        check(accepted) { "Native Undo returned false" }
        check(publications.get() == 1 && result === locked) { "Undo returned without the exact registered history effect" }
    }

    private fun route() {
        check(Thread.currentThread() === driver && Looper.myLooper() !== Looper.getMainLooper())
        val automation = call("window automation", cap()) {
            checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation)
        }
        val beforeLimit = cap()
        try {
            val before = settledSurface(SurfaceWait.INITIAL, changed = false, limit = beforeLimit)
            val originalSlider = boundNative(automation, before, NativeTarget.OPACITY, false, beforeLimit)
            val actionDeadline = cap()
            val eligible = settledSurface(SurfaceWait.PRE_ACTION, changed = false, limit = actionDeadline)
            check(sameMount(before, eligible) && same(before.undo, eligible.undo) &&
                before.sliderScreen == eligible.sliderScreen && before.undoScreen == eligible.undoScreen)
            beforeCheckpoint = eligible.checkpoint
            val undo = boundNative(automation, eligible, NativeTarget.UNDO, false, actionDeadline)
            check(undo.root == originalSlider.root && undo.node != originalSlider.node)
            requestUndo(undo, actionDeadline)

            val afterLimit = cap()
            val after = settledSurface(SurfaceWait.POST_ACTION, changed = true, limit = afterLimit)
            check(sameMount(eligible, after) && after.checkpoint !== eligible.checkpoint)
            val inheritedSlider = boundNative(automation, after, NativeTarget.OPACITY, true, afterLimit)
            check(inheritedSlider.root == originalSlider.root && inheritedSlider.node == originalSlider.node)
            check(checkNotNull(enabledOpacity).id == checkNotNull(inheritedOpacity).id &&
                undoEnteredAt != null && undoReturnedAt != null && undoAccepted == true &&
                publications.get() == 1 && result === locked)
            gate("exact inherited Undo handback", afterLimit)
        } catch (failure: Throwable) {
            record(failure, "owned Undo route phase=" + phase)
            finishWaitAfterRecord(failure)
            throw failure
        } finally {
            releaseNativeHandles()
        }
    }

    private fun closeScene() {
        retiring = true
        val releaseLimit = minOf(now() + LOCAL_MS, if (first == null) end else drain)
        if (::view.isInitialized) duty("retire mounted scene") {
            gate("Main retirement admission", releaseLimit, closing = true)
            ui.runOnUiThread {
                duty("dispose composition") {
                    gate("dispose admission", releaseLimit, closing = true)
                    view.disposeComposition()
                    gate("dispose returned", releaseLimit, closing = true)
                }
                duty("detach exact view") {
                    check(activity.findViewById<ViewGroup>(android.R.id.content) === host &&
                        host.childCount == 1 && host.getChildAt(0) === view && view.parent === host &&
                        windowToken != null && view.windowToken === windowToken && host.windowToken === windowToken)
                    gate("detach admission", releaseLimit, closing = true)
                    host.removeView(view)
                    gate("detach returned", releaseLimit, closing = true)
                    check(!view.hasComposition && !view.isAttachedToWindow && view.parent == null &&
                        host.childCount == 0 && mounts == 1 && disposals == 1)
                }
            }
            gate("Main retirement returned", releaseLimit, closing = true)
        }
        duty("cancel recomposer") { engine?.cancel() }
        duty("cancel owned parent") { parent.cancel() }
        duty("join owned composition") {
            val local = now() + LOCAL_MS
            while (true) {
                joinReport.begin()
                val limit = minOf(local, if (first == null) end else drain)
                joinReport.latchLimit = limit
                val before = gate("join admission", limit, closing = true, report = joinReport.admission)
                try {
                    val alreadyDone = stopped.count == 0L
                    joinReport.awaited = !alreadyDone
                    val done = alreadyDone || stopped.await(limit - before, TimeUnit.MILLISECONDS)
                    val returned = now()
                    joinReport.latchDone = done
                    joinReport.latchReturnedAt = returned
                    phase = "join returned=" + done + " at=" + returned + " cap=" + limit
                    check(done && returned < limit) { phase }
                    break
                } catch (interrupted: InterruptedException) {
                    restoreInterrupt = true
                    record(interrupted, "join interrupted")
                    joinReport.lastInterruptedIteration = joinReport.iteration
                }
            }
            val term = joinReport.terms
            check(term.holds("parent completed") { parent.isCompleted } &&
                term.read("runner completed", "true") { runner?.isCompleted } == true &&
                term.read("recomposer state", "ShutDown") { engine?.currentState?.value } == Recomposer.State.ShutDown &&
                term.read("mounts", "1") { mounts } == 1 &&
                term.read("disposals", "1") { disposals } == 1 &&
                term.holds("native handles empty") { nativeHandles.isEmpty() })
            gate("joined owner", minOf(local, if (first == null) end else drain), closing = true,
                report = joinReport.returned)
            joined = true
        }
    }

    @Test
    fun nativeUndoKeepsBPropertiesAndShowsInheritedOpacityDisabled() {
        try {
            observe("owned body") {
                check(Build.VERSION.SDK_INT == 29 || Build.VERSION.SDK_INT == 35)
                check(Thread.currentThread() === driver && Looper.myLooper() !== Looper.getMainLooper())
                mount(cap())
                route()
                complete = true
            }
        } finally {
            closeScene()
        }
        gate("test handback")
    }
}
