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
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProBlend
import com.greenezone.gzphotoeditor.editor.ProDocument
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

/** A fresh, editable layer and one connected Android progress request. */
@RunWith(AndroidJUnit4::class)
class AndroidProLayerOpacityNativeTest {
    private companion object {
        const val SLIDER_TAG = "pro-layer-opacity"
        const val TAG_EXTRA = "androidx.compose.ui.semantics.testTag"
        const val ID_EXTRA = "androidx.compose.ui.semantics.id"
        const val LOCAL_MS = 10_000L
        const val OUTER_MS = 90_000L
        const val DRAIN_MS = 15_000L
        const val BASE_VALUE = .5f
        const val TARGET_VALUE = .625f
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

    private val mountTag = "opacity-native-" + UUID.randomUUID().toString()
    private val aId = "00000000-0000-4000-8000-000000000001"
    private val baseId = "00000000-0000-4000-8000-000000000002"
    private val bId = "00000000-0000-4000-8000-000000000003"
    private val pairId = "00000000-0000-4000-8000-000000000004"
    private val a = shape(aId, "A", Color.rgb(32, 128, 224), .18f)
        .copy(x = .17f, blend = ProBlend.SCREEN, opacity = .75f)
    private val base = shape(baseId, "Base", Color.rgb(96, 160, 64), .42f)
    private val b = shape(bId, "B", Color.rgb(204, 80, 144), .22f).copy(opacity = BASE_VALUE)
    private val tree = ProLayerTree(listOf(
        ProLayerNode.Layer(aId),
        ProLayerNode.Group(pairId, "Pair", listOf(ProLayerNode.Layer(baseId), ProLayerNode.Layer(bId)), locked = false)
    ))
    private val initial = ProDocument(
        listOf(a, base, b), background = ProBackground.BLACK,
        canvasSize = ProPixelSize(256, 256), layerTree = tree
    )
    private val expected = initial.copy(layers = listOf(a, base, b.copy(opacity = TARGET_VALUE)))
    private val seed = ProWorkspaceSession(
        documentEstablished = true, selectedLayer = 2, layerPropertiesOpen = true,
        resetDocument = initial, entryDocument = initial
    )
    private val document = mutableStateOf(initial, referentialEqualityPolicy())
    private val session = mutableStateOf(seed)
    private val opacityTag = hasTestTag(SLIDER_TAG)
    private val deckTag = hasTestTag("pro-active-deck")
    private val bTitle = hasTestTag("pro-layer-properties-target") and hasText("B", substring = false)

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

    private enum class SurfaceWait { INITIAL, PRE_ACTION, POST_ACTION, FINAL }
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
                            " mountBaseline=[${mountBaseline.last}] publicationDocument=[${publicationDocument.last}]" +
                            " waits={$waits} join={${joinReport.describe()}}"
                        Log.e("ProOpacityNative", detail)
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
        val folder = Files.createTempDirectory(dir.toPath(), "opacity-native-").toFile()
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
        check(ProMath.valid(initial) && ProMath.valid(expected) && tree.canEdit(bId))
        check(tree.paintOrder == listOf(aId, baseId, bId) &&
            tree.node(bId).let { node -> node is ProLayerNode.Layer && node.clippingBase == null })
        check(mountBaseline.holds("initial layer 2 is exact B") { initial.layers[2] === b } &&
            mountBaseline.read("B opacity", "$BASE_VALUE") { b.opacity } == BASE_VALUE &&
            mountBaseline.read("B blend", "NORMAL") { b.blend } == ProBlend.NORMAL)
        check(seed.sourceRevision == 0L && seed.contentRevision == 0L &&
            seed.history.undo.isEmpty() && seed.history.redo.isEmpty() && seed.settledContext == null)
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

    private fun publication(next: ProDocument) = observe("registered document publication") {
        val count = publications.incrementAndGet()
        check(requestEntered && !retiring && count == 1) { "Uncommissioned or duplicate document publication" }
        gate("publication admission", actionLimit)
        check(Looper.myLooper() === Looper.getMainLooper() && mounts == 1 && disposals == 0)
        check(publicationDocument.holds("current document is D0") { document.value === initial } &&
            publicationDocument.holds("next is distinct from D0") { next !== initial } &&
            publicationDocument.holds("next equals exact expected document") { next == expected })
        check(next.layers[0] === a && next.layers[1] === base &&
            next.layers[2] !== b && next.layers[2].layerId == bId && next.layerTree === tree)
        check(next.layers.map { it.uri } == initial.layers.map { it.uri })
        result = next
        document.value = next
        gate("publication returned", actionLimit)
        Unit
    }

    private data class Surface(
        val root: SemanticsNode,
        val deck: SemanticsNode,
        val slider: SemanticsNode,
        val child: View,
        val token: IBinder,
        val windowId: Int,
        val screen: Rect
    )

    private fun same(a: SemanticsNode, b: SemanticsNode): Boolean =
        a.root === b.root && a.id == b.id && a.layoutInfo === b.layoutInfo

    private fun belongs(node: SemanticsNode, ancestor: SemanticsNode): Boolean =
        generateSequence(node.parent) { it.parent }.any { same(it, ancestor) }

    private fun sameSurface(a: Surface, b: Surface): Boolean =
        same(a.root, b.root) && same(a.deck, b.deck) && same(a.slider, b.slider) &&
            a.child === b.child && a.token === b.token && a.windowId == b.windowId && a.screen == b.screen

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

        term.last = "expected document selection result=unavailable"
        val wanted = if (changed) checkNotNull(result) else initial
        val expectedCount = if (changed) 1 else 0
        check(term.read("publications", "$expectedCount") { publications.get() } == expectedCount &&
            term.holds("published document is expected referent") { document.value === wanted })
        term.last = "session read result=unavailable"
        val current = session.value
        check(term.holds("document established") { current.documentEstablished } &&
            owner.operand("ownerMatches", "true") { current.ownerId == seed.ownerId } &&
            owner.operand("nativeOwnerMatches", "true") { current.nativeOwnerKey() == seed.nativeOwnerKey() } &&
            term.holds("session save target matches") { current.saveTarget == seed.saveTarget })
        check(term.holds("section matches seed") { current.section == seed.section } &&
            term.holds("layer properties open") { current.layerPropertiesOpen } &&
            term.holds("panel expanded") { current.panelExpanded } &&
            term.holds("chrome visible") { current.chromeVisible } &&
            term.holds("viewport matches") { current.viewport == ProViewport() } &&
            term.read("selected layer", "2") { current.selectedLayer } == 2)
        check(term.holds("entry is D0") { current.entryDocument === initial } &&
            term.holds("reset is D0") { current.resetDocument === initial } &&
            term.read("source revision", "0") { current.sourceRevision } == 0L)
        check(term.holds("selected document layer is B") { wanted.layers[2].layerId == bId } &&
            term.holds("document tree is expected referent") { wanted.layerTree === tree } &&
            term.holds("B editable") { tree.canEdit(bId) })
        // The open panel does not publish a retained view context. Record only
        // the existing paired checkpoint result, not a private draft or reason.
        val checkpoint = owner.operand("checkpoint", "true") { current.isCheckpointReadyFor(wanted) }
        if (!checkpoint) return false
        val pending = owner.operand("pending", "false") { checkNotNull(engine).hasPendingWork }
        if (pending) return false
        owner.result = "checking history"
        check(term.read("content revision", "$expectedCount") { current.contentRevision } == expectedCount.toLong() &&
            term.holds("Redo empty") { current.history.redo.isEmpty() })
        if (changed) {
            term.last = "single Undo entry result=unavailable"
            val undo = current.history.undo.single()
            check(term.holds("Undo entry matches D0 and original selection and target") {
                undo == ProHistoryEntry(initial, initial, 2, seed.saveTarget)
            } && term.holds("Undo document is D0") { undo.document === initial } &&
                term.holds("Undo reset is D0") { undo.resetDocument === initial })
        } else {
            check(term.holds("Undo empty") { current.history.undo.isEmpty() } &&
                term.holds("document B is original referent") { wanted.layers[2] === b } &&
                term.holds("no registered result yet") { result == null })
        }
        owner.result = "accepted"
        return true
    }

    private fun observeSurface(changed: Boolean, limit: Long, attempt: AttemptReport): Surface? {
        val value = if (changed) TARGET_VALUE else BASE_VALUE
        val percent = if (changed) "63%" else "50%"
        val inventory = call("Compose inventory", limit, attempt.inventory) {
            ui.onAllNodes(SemanticsMatcher("mounted semantics") { true }).fetchSemanticsNodes()
        }
        return call("Compose owner and screen bounds", limit, attempt.main) {
            ui.runOnUiThread {
                attempt.mainPhase = "Main admission"
                gate("inspect Compose scene on Main", limit, report = attempt.mainAdmission)
                attempt.mainPhase = "first owner"
                if (!checkOwner(changed, attempt.firstOwner)) {
                    attempt.mainPhase = "first owner returned false; geometry and second owner skipped"
                    return@runOnUiThread null
                }
                attempt.mainPhase = "geometry and semantics"
                val term = attempt.geometryTerms
                term.last = "mounted root result=unavailable"
                val root = inventory.single { hasTestTag(mountTag).matches(it) }
                term.last = "root inventory and popup/dialog check"
                check(inventory.all { it.root === root.root && !isPopup().matches(it) && !isDialog().matches(it) })
                term.last = "owned deck result=unavailable"
                val deck = inventory.single { deckTag.matches(it) && belongs(it, root) }
                term.last = "owned B title result=unavailable"
                val title = inventory.single { bTitle.matches(it) && belongs(it, deck) }
                term.last = "slider result=unavailable"
                val slider = inventory.single { opacityTag.matches(it) }
                term.last = "owned opacity label expected=$percent actual=unavailable"
                val label = inventory.single { hasText("Layer opacity · " + percent, substring = false).matches(it) &&
                    belongs(it, deck) }
                term.last = "slider ancestry check"
                check(belongs(slider, deck))
                val roles = listOf("root", "deck", "slider", "title", "label")
                for ((index, node) in listOf(root, deck, slider, title, label).withIndex()) {
                    val role = roles[index]
                    check(term.holds("$role attached") { node.layoutInfo.coordinates.isAttached } &&
                        term.holds("$role placed") { node.layoutInfo.isPlaced } &&
                        term.holds("$role bounds nonempty") { !node.boundsInRoot.isEmpty })
                }
                term.last = "slider enablement and SetProgress check"
                check(SemanticsProperties.Disabled !in slider.config &&
                    slider.config.getOrNull(SemanticsActions.SetProgress)?.action != null)
                term.last = "progress range result=unavailable"
                val range = checkNotNull(slider.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo))
                check(term.holds("slider range is 0..1") { range.range == 0f..1f } &&
                    term.read("slider progress", "$value") { range.current } == value &&
                    term.read("slider steps", "0") { range.steps } == 0)
                term.last = "slider state description expected=$percent actual=unavailable"
                check(slider.config.getOrNull(SemanticsProperties.StateDescription) == percent)
                term.last = "root View cast result=unavailable"
                val child = root.root as View
                term.last = "mount token result=unavailable"
                val token = checkNotNull(windowToken)
                term.last = "mounted child and window token check"
                check(view.childCount == 1 && view.getChildAt(0) === child && child.parent === view &&
                    child.isAttachedToWindow && child.isShown && child.hasWindowFocus() && child.windowToken === token)
                attempt.mainPhase = "native host window"
                val windowId = call("host window ID", limit, attempt.window) {
                    val info = checkNotNull(child.createAccessibilityNodeInfo())
                    try { info.windowId } finally { info.recycle() }
                }
                attempt.mainPhase = "screen projection"
                term.last = "native window ID and visible rectangle check"
                check(windowId >= 0)
                val visible = Rect()
                check(child.getLocalVisibleRect(visible))
                val origin = IntArray(2)
                term.last = "screen origin result=unavailable"
                child.getLocationOnScreen(origin)
                visible.offset(origin[0], origin[1])
                val display = Rect()
                term.last = "display frame result=unavailable"
                child.getWindowVisibleDisplayFrame(display)
                term.last = "slider root bounds result=unavailable"
                val bounds = slider.boundsInRoot
                term.last = "finite slider bounds check"
                check(bounds.left.isFinite() && bounds.top.isFinite() &&
                    bounds.right.isFinite() && bounds.bottom.isFinite())
                val screen = Rect(
                    floor(bounds.left + origin[0]).toInt(), floor(bounds.top + origin[1]).toInt(),
                    ceil(bounds.right + origin[0]).toInt(), ceil(bounds.bottom + origin[1]).toInt()
                )
                term.last = "screen rectangle containment check"
                check(!screen.isEmpty && visible.contains(screen) && display.contains(screen))
                attempt.mainPhase = "second owner"
                check(checkOwner(changed, attempt.secondOwner)) { "Owner or settlement changed within Compose sample" }
                attempt.mainPhase = "forming matched Surface"
                Surface(root, deck, slider, child, token, windowId, screen).also {
                    attempt.mainPhase = "matched Surface formed on Main"
                }
            }
        }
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

    private data class NativeEntry(val node: AccessibilityNodeInfo, val parent: Int)
    private data class NativeReceiver(val root: AccessibilityNodeInfo, val node: AccessibilityNodeInfo)
    private val nativeHandles = IdentityHashMap<AccessibilityNodeInfo, Boolean>()

    private fun nodeCall(site: String, limit: Long, obtain: () -> AccessibilityNodeInfo?): AccessibilityNodeInfo =
        call(site, limit) {
            val acquired = checkNotNull(obtain()) { "Missing " + site }
            nativeHandles[acquired] = true
            acquired
        }

    private fun checkNativeWindow(node: AccessibilityNodeInfo, surface: Surface) {
        check(node.windowId == surface.windowId && node.packageName?.toString() == activity.packageName)
    }

    private fun refreshExtra(node: AccessibilityNodeInfo, key: String, limit: Long): Bundle =
        call("native extra-data refresh", limit) {
            check(node.availableExtraData.contains(key)) { "Unadvertised native identity extra" }
            check(node.refreshWithExtraData(key, Bundle())) { "Native identity refresh refused" }
            val extras = node.extras
            check(extras.containsKey(key)) { "Missing returned native identity extra" }
            if (key == ID_EXTRA) {
                check(extras.get(key) is Int) { "Native semantic ID is not an integer" }
            }
            extras
        }

    private fun matchingNativeNode(node: AccessibilityNodeInfo, surface: Surface, value: Float, limit: Long) {
        val actionId = AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id
        call("refreshed native role and action", limit) {
            checkNativeWindow(node, surface)
            check(node.isVisibleToUser && node.isEnabled && node.className?.toString() == "android.widget.SeekBar")
            check(node.actionList.count { it.id == actionId } == 1) { "Missing native progress action" }
            val range = checkNotNull(node.rangeInfo)
            check(range.type == AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_FLOAT &&
                range.min == 0f && range.max == 1f && range.current == value)
            val bounds = Rect().also { node.getBoundsInScreen(it) }
            check(!bounds.isEmpty && bounds == surface.screen) { "Native bounds differ from the mounted slider" }
        }
    }

    private fun activeNative(
        automation: UiAutomation, surface: Surface, value: Float, limit: Long
    ): NativeReceiver {
        val root = nodeCall("active native root", limit) { automation.rootInActiveWindow }
        checkNativeWindow(root, surface)
        val queue = arrayListOf(NativeEntry(root, -1))
        var match = -1
        var cursor = 0
        while (cursor < queue.size) {
            val entry = queue[cursor]
            val node = entry.node
            gate("native tree entry", limit)
            checkNativeWindow(node, surface)
            if (node.availableExtraData.contains(TAG_EXTRA)) {
                val tag = refreshExtra(node, TAG_EXTRA, limit).getCharSequence(TAG_EXTRA)?.toString()
                if (tag == SLIDER_TAG) {
                    check(match == -1) { "Multiple active Opacity nodes" }
                    check(refreshExtra(node, ID_EXTRA, limit).getInt(ID_EXTRA) == surface.slider.id) {
                        "Native semantic ID differs from the mounted Opacity node"
                    }
                    match = cursor
                }
            }
            val children = call("native child count", limit) { node.childCount }
            check(children in 0..(MAX_NATIVE_NODES - queue.size)) { "Native tree limit" }
            for (index in 0 until children) {
                val child = nodeCall("native child", limit) { node.getChild(index) }
                queue.add(NativeEntry(child, cursor))
            }
            cursor++
        }
        check(match >= 0) { "No connected native Opacity node with returned identity" }
        var previous = match
        while (queue[previous].parent != -1) {
            val actualParent = nodeCall("native ancestor", limit) { queue[previous].node.parent }
            previous = queue[previous].parent
            check(actualParent == queue[previous].node) { "Native target ancestry changed" }
            checkNativeWindow(actualParent, surface)
        }
        val selected = queue[match].node
        recheckNative(automation, NativeReceiver(root, selected), surface, value, limit)
        return NativeReceiver(root, selected)
    }

    private fun recheckNative(
        automation: UiAutomation, binding: NativeReceiver, surface: Surface, value: Float, limit: Long
    ) {
        check(call("native target refresh", limit) { binding.node.refresh() })
        check(refreshExtra(binding.node, TAG_EXTRA, limit).getCharSequence(TAG_EXTRA)?.toString() == SLIDER_TAG)
        check(refreshExtra(binding.node, ID_EXTRA, limit).getInt(ID_EXTRA) == surface.slider.id)
        matchingNativeNode(binding.node, surface, value, limit)
        val active = nodeCall("recheck active native root", limit) { automation.rootInActiveWindow }
        checkNativeWindow(active, surface)
        check(active == binding.root) { "Active native root changed" }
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

    private fun requestProgress(binding: NativeReceiver, limit: Long) = observe("native progress request") {
        check(Thread.currentThread() === driver && Looper.myLooper() !== Looper.getMainLooper())
        check(!requestEntered && publications.get() == 0 && result == null && !retiring)
        val progress = AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id
        val arguments = Bundle().apply {
            putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, TARGET_VALUE)
        }
        gate("native progress admitted", limit)
        action = "platform request admitted; ingress unobserved"
        Log.i("ProOpacityNative", action)
        gate("native progress ingress", limit)
        actionLimit = limit
        requestEntered = true
        action = "one platform request entered; return unobserved"
        val accepted = binding.node.performAction(progress, arguments)
        val returnedAt = now()
        action = "one platform request returned " + accepted + " at=" + returnedAt
        gate("native progress return at=" + returnedAt, limit)
        check(accepted) { "Native progress returned false" }
        check(publications.get() == 1 && result != null) { "No exact registered B effect after native return" }
    }

    private fun route() {
        check(Thread.currentThread() === driver && Looper.myLooper() !== Looper.getMainLooper())
        val automation = call("window automation", cap()) {
            checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation)
        }
        val initialSurface = settledSurface(SurfaceWait.INITIAL, changed = false, limit = cap())
        val limit = cap()
        try {
            val before = activeNative(automation, initialSurface, BASE_VALUE, limit)
            val current = settledSurface(SurfaceWait.PRE_ACTION, changed = false, limit = limit)
            check(sameSurface(initialSurface, current)) { "Compose receiver changed before action" }
            recheckNative(automation, before, current, BASE_VALUE, limit)
            requestProgress(before, limit)
            val handback = cap()
            val after = settledSurface(SurfaceWait.POST_ACTION, changed = true, limit = handback)
            check(sameSurface(current, after)) { "Compose receiver changed during progress request" }
            val updated = activeNative(automation, after, TARGET_VALUE, handback)
            check(updated.root == before.root && updated.node == before.node) {
                "Native receiver changed during progress request"
            }
            val finalSurface = settledSurface(SurfaceWait.FINAL, changed = true, limit = handback)
            check(sameSurface(after, finalSurface) && publications.get() == 1)
            recheckNative(automation, updated, finalSurface, TARGET_VALUE, handback)
            gate("owned progress handback", handback)
        } catch (failure: Throwable) {
            record(failure, "owned native route phase=" + phase)
            finishWaitAfterRecord(failure)
            throw failure
        } finally {
            releaseNativeHandles()
        }
        check(nativeHandles.isEmpty())
        gate("owned native handles released")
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
    fun nativeProgressCommitsOnlyEditableBOpacityAndOneUndo() {
        try {
            observe("owned body") {
                check(Build.VERSION.SDK_INT >= 26)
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
