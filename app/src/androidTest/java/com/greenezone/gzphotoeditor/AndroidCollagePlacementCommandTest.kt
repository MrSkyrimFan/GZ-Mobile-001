package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.util.Log
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.CollageRootRecoveryStore
import com.greenezone.gzphotoeditor.ui.CollageSection
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceSession
import java.io.DataInputStream
import java.io.File
import java.io.FileDescriptor
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidCollagePlacementCommandTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private companion object {
        const val RIGHT = "Move right"
        const val ACTIONS = "collage-tile-actions"
        const val PHOTOS = "collage-photos"
        const val SECTIONS = "collage-sections"
        const val PREVIEW = "Photo collage preview"
        const val LOG = "GzCollageRight"
    }

    private val automation by lazy { requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation) }
    private var reached = "setup"
    private var observed = "no observation"

    private var workEnd = 0L
    private lateinit var caller: Thread
    private val failure = AtomicReference<Throwable?>()

    // Observation only. This independent reference records ordinary main-thread assignments.
    // An assignment returning does not prove that a child snapshot can already see it.
    private val published = AtomicReference<Lifetime?>()
    private val sequence = AtomicLong()
    private data class Clear(val reason: String, val ns: Long)

    private fun ownerTrace(
        event: String, life: Lifetime? = null, sample: Lifetime? = null, fault: String? = null,
        winner: Throwable? = null, winningLine: Int = 0
    ) {
        // Never substitute a diagnostic exception for the assertion or a prior failure.
        // Only fixed labels, monotonic time, instance ordinals and direct identity comparisons.
        var winnerSeq = 0L
        var generation = 0
        var captured = 0
        try {
            val n = sequence.incrementAndGet()
            val now = SystemClock.elapsedRealtimeNanos()
            val current = published.get()
            winnerSeq = n
            generation = current?.generation ?: 0
            captured = life?.generation ?: 0
            val clear = life?.firstClear?.get()
            val sampled = event == "CHILD" || event == "DRAIN_SAMPLE"
            val id = if (sampled) sample?.generation ?: 0 else -1
            val status = fault ?: if (failure.get() == null) "NONE" else "LATCHED"
            Log.i("GzRightOwner", "event=$event seq=$n ns=$now " +
                "main=${Looper.myLooper() === Looper.getMainLooper()} caller=${Thread.currentThread() === caller} " +
                "captured=$captured current=$generation sample=$id " +
                "same=${sampled && life != null && sample === life} owns=${life != null && current === life} " +
                "assignedNs=${life?.firstAssignment?.get() ?: 0L} clear=${clear?.reason ?: "NONE"} " +
                "clearNs=${clear?.ns ?: 0L} failure=$status")
        } catch (_: Throwable) {
            // Missing observations give no evidence about ordering.
        }
        if (winner != null) firstReport(winner, event, winningLine, life, sample, winnerSeq, generation, captured)
    }

    // Coordinates below refer to b1787fee. A location is the operation that threw,
    // not a preceding successful step. No stack, message, owner ID or view is logged.
    private class Origin(val problem: Throwable, val operation: String, val line: Int, val fields: String) {
        @Volatile var outer = 0
        @Volatile var nested = 0L
        @Volatile var member = 0
    }
    private val origins = java.util.concurrent.atomic.AtomicReferenceArray<Origin>(8)

    private inline fun remember(problem: Throwable, operation: String, line: Int, fields: () -> String) {
        try {
            if (failure.get() != null) return
            val outer = if (Thread.currentThread() === caller) callingLine else 0
            val nested = if (Thread.currentThread() === caller) activePath else 0L
            val member = if (Thread.currentThread() === caller) activeMember else 0
            // Keep the innermost observed boundary for this exact object. If space is
            // exhausted or another thread wins the slot, leave the comparison unknown.
            for (i in 0 until origins.length()) {
                val old = origins.get(i)
                if (old?.problem === problem) {
                    if (old.outer == 0 && outer != 0) {
                        old.outer = outer
                        if (old.nested == 0L) old.nested = nested
                        if (old.member == 0) old.member = member
                    }
                    return
                }
                if (old == null && origins.compareAndSet(i, null,
                    Origin(problem, operation, line, fields()).also { it.outer = outer; it.nested = nested; it.member = member })) return
            }
        } catch (_: Throwable) { /* Never compete with the original exception. */ }
    }

    private fun direct(term: String = "NONE", expected: String = "NA", actual: String = "NA") =
        "state=DIRECT samples=0 match=NA term=$term expected=$expected actual=$actual first=NONE last=NONE" +
            " firstExpected=NA firstActual=NA firstSample=NA lastExpected=NA lastActual=NA lastSample=NA"

    private fun directOrigin(t: Throwable, operation: String, line: Int) {
        remember(t, operation, line) { direct() }
    }

    // Active original call chain only. Four decimal digits per coordinate.
    private var activePath = 0L
    private var activeMember = 0

    private inline fun <T> nested(line: Int, member: Int = 0, body: () -> T): T {
        val previous = activePath
        val prior = activeMember
        activePath = if (previous in 0L..99_999_999_999L) previous * 10_000 + line else -1L
        if (member > 0) activeMember = member
        try { return body() }
        catch (t: Throwable) {
            directOrigin(t, "NESTED", line)
            throw t
        } finally {
            activePath = previous
            activeMember = prior
        }
    }

    private class Terms {
        var name = "NONE"
        var outcome = "THREW"
        inline fun test(label: String, evaluate: () -> Boolean): Boolean {
            name = label
            outcome = "THREW"
            val matched = evaluate()
            outcome = if (matched) "TRUE" else "FALSE"
            return matched
        }
    }

    private inline fun clauses(line: Int, operation: String, read: (Terms) -> Boolean,
                               checkValue: (Boolean) -> Unit) {
        val c = Terms()
        try { checkValue(read(c)) }
        catch (t: Throwable) {
            remember(t, operation, line) { direct(c.name, "TRUE", c.outcome) }
            throw t
        }
    }

    private inline fun <T> at(line: Int, operation: String, body: () -> T): T {
        try { return body() } catch (t: Throwable) {
            directOrigin(t, operation, line)
            throw t
        }
    }

    private var callingLine = 0 // Caller only, never the last completed operation.

    private inline fun <T> call(line: Int, operation: String, body: () -> T): T {
        val enclosing = callingLine
        callingLine = line
        try { return at(line, operation, body) }
        finally { callingLine = enclosing }
    }

    // Record operand evaluation separately. A throwing refresh is not a false refresh.
    private inline fun <T> evaluated(line: Int, operation: String, required: String, read: () -> T): T {
        try { return read() } catch (t: Throwable) {
            remember(t, operation, line) { direct("EVALUATION", required, "THREW") }
            throw t
        }
    }

    private inline fun compare(line: Int, operation: String, read: () -> Boolean, required: Boolean = true,
                               checkValue: (Boolean) -> Unit) {
        val target = if (required) "TRUE" else "FALSE"
        val value = evaluated(line, operation, target, read)
        try { checkValue(value) } catch (t: Throwable) {
            remember(t, operation, line) { direct("REQUIRED", target, if (value) "TRUE" else "FALSE") }
            throw t
        }
    }

    private inline fun exactCount(line: Int, operation: String, expected: Int, read: () -> Int) {
        val actual = evaluated(line, operation, "COUNT", read)
        try { assertEquals(expected, actual) } catch (t: Throwable) {
            remember(t, operation, line) { direct("COUNT", expected.toString(), actual.toString()) }
            throw t
        }
    }

    // The operands may contain documents, IDs, paths or bytes. Keep the existing
    // comparison exactly once and report only the check's outcome or a failed read.
    private inline fun <T> comparePrivate(
        line: Int, operation: String, required: String, read: () -> T, assertion: (T) -> Unit
    ) {
        val actual = evaluated(line, operation, required, read)
        try { assertion(actual) } catch (t: Throwable) {
            remember(t, operation, line) {
                direct("COMPARISON", required, if (t is AssertionError) "ASSERTION" else "THREW")
            }
            throw t
        }
    }

    private fun kind(t: Throwable?): String = when (t) {
        null -> "NONE"
        is ComposeTimeoutException -> "COMPOSE_TIMEOUT"
        is InterruptedException -> "INTERRUPT"
        is CancellationException -> "CANCEL"
        is AssertionError -> "ASSERTION"
        is IllegalStateException -> "STATE"
        is IllegalArgumentException -> "ARGUMENT"
        is NoSuchElementException -> "MISSING"
        is java.io.IOException -> "IO"
        is SecurityException -> "SECURITY"
        is Error -> "ERROR"
        else -> "OTHER"
    }

    private fun firstReport(t: Throwable, site: String, line: Int, life: Lifetime?, sample: Lifetime?,
                            winnerSeq: Long, generation: Int, capturedOrdinal: Int) {
        try {
            val at = (0 until origins.length()).firstNotNullOfOrNull { origins.get(it)?.takeIf { o -> o.problem === t } }
            val child = site == "CHILD"
            val op = if (child) "CHILD_OWNER" else at?.operation ?: site
            val where = if (child) 1245 else at?.line ?: line
            val data = if (child) direct("IDENTITY", "SAME",
                if (sample == null) "ABSENT" else if (sample === life) "SAME" else "DIFFERENT")
                else at?.fields ?: direct()
            val cause = try { kind(t.cause) } catch (_: Throwable) { "UNKNOWN" }
            val outer = at?.outer?.takeIf { it > 0 }?.toString() ?: "NA"
            val seq = if (winnerSeq > 0) winnerSeq.toString() else "NA"
            val current = if (winnerSeq == 0L) "NA" else generation.toString()
            val captured = if (capturedOrdinal > 0) capturedOrdinal.toString() else "NA"
            val nested = at?.nested?.takeIf { it > 0L }?.let { p ->
                val digits = p.toString()
                digits.padStart((digits.length + 3) / 4 * 4, '0').chunked(4)
                    .joinToString("_") { it.toInt().toString() }
            } ?: "NA"
            val member = at?.member?.takeIf { it > 0 }?.toString() ?: "NA"
            Log.i("GzRightFirst", "site=$site op=$op line=$where type=${kind(t)} cause=$cause $data " +
                "outer=$outer winnerSeq=$seq generation=$current captured=$captured nested=$nested member=$member")
        } catch (_: Throwable) { /* A missing record cannot change the winner or permit recovery. */ }
    }

    private fun note(
        t: Throwable, site: String = "GUARD", life: Lifetime? = null, sample: Lifetime? = null,
        line: Int = 0
    ): Throwable {
        if (t is InterruptedException) Thread.currentThread().interrupt()
        if (failure.compareAndSet(null, t)) {
            ownerTrace(site, life, sample, "FIRST", t, line)
            return t
        }
        val prior = requireNotNull(failure.get())
        if (prior !== t && t.cause !== prior && prior.suppressed.none { it === t }) prior.addSuppressed(t)
        ownerTrace(site, life, sample, if (prior === t) "SAME" else "SECONDARY")
        return prior
    }

    private fun remaining(end: Long, sample: WaitSample? = null, boundary: WaitSample? = sample): Long {
        val callerReady = !caller.isInterrupted
        val ready = callerReady && !Thread.currentThread().isInterrupted
        if (!ready) boundary?.stop = if (!callerReady) "CALLER_INTERRUPT" else "THREAD_INTERRUPT"
        try { check(ready) { "interrupted after $reached" } }
        catch (t: Throwable) {
            if (boundary == null) remember(t, "ACTIVE", 153) {
                direct(if (!callerReady) "CALLER_READY" else "THREAD_READY", "TRUE", "FALSE")
            }
            throw t
        }
        val now = SystemClock.elapsedRealtime()
        sample?.checked(now)
        val left = end - now
        boundary?.gateAt = now
        boundary?.stop = if (left > 0L) "OK" else "EXPIRED"
        try { check(left > 0L) { "expired after $reached" } }
        catch (t: Throwable) {
            if (boundary == null) remember(t, "ACTIVE", 157) { direct("REMAINING", "POSITIVE", left.toString()) }
            throw t
        }
        return left
    }

    private fun active(end: Long = workEnd, sample: WaitSample? = null, boundary: WaitSample? = sample) {
        failure.get()?.let { throw it }
        remaining(end, sample, boundary)
    }

    // The screen and the picker can catch a callback exception. Latch it before control
    // returns to either of them. The immediate caller still gets the original throwable.
    private inline fun <T> guard(
        site: String = "GUARD", life: Lifetime? = null, line: Int = 0, action: () -> T
    ): T {
        return try { action() } catch (t: Throwable) {
            note(t, site, life, line = line)
            throw t
        }
    }

    // These checks run on the UI thread. Keep evidence local to this evaluation.
    // Missing values stay unknown, including every operand skipped by short-circuit.
    private fun checkMount(line: Int, operation: String, life: Lifetime?, host: () -> Host,
                           assertion: (Boolean) -> Unit) {
        var ownerMatch: Boolean? = null
        var mounts: Int? = null
        var disposals: Int? = null
        var viewPresent: Boolean? = null
        try {
            assertion((life == null || (mounted.value === life).also { ownerMatch = it }) &&
                host().mounts.also { mounts = it } == 1 &&
                host().disposals.also { disposals = it } == 0 &&
                (life == null || (host().view != null).also { viewPresent = it }))
        } catch (t: Throwable) {
            remember(t, operation, line) {
                fun value(result: Boolean?) = when (result) { true -> "TRUE"; false -> "FALSE"; null -> "NA" }
                val failed = when {
                    life != null && ownerMatch != true ->
                        direct("MOUNTED_OWNER", "TRUE", if (ownerMatch == null) "THREW" else "FALSE")
                    mounts != 1 -> direct("MOUNTS", "1", mounts?.toString() ?: "THREW")
                    disposals != 0 -> direct("DISPOSALS", "0", disposals?.toString() ?: "THREW")
                    life != null && viewPresent != true ->
                        direct("VIEW_PRESENT", "TRUE", if (viewPresent == null) "THREW" else "FALSE")
                    else -> direct("ASSERTION", "TRUE", "THREW")
                }
                failed + " ownerMatch=" + value(ownerMatch) + " mounts=" + (mounts ?: "NA") +
                    " disposals=" + (disposals ?: "NA") + " viewPresent=" + value(viewPresent)
            }
            throw t
        }
    }

    private inline fun callback(life: Lifetime, line: Int, action: () -> Unit): Unit = guard(line = line) {
        active()
        check(Looper.myLooper() === Looper.getMainLooper())
        checkMount(line, "CALLBACK_OWNER", life, { life.host }) {
            check(it) { "Callback outside the mounted collage owner" }
        }
        action()
        active()
    }

    // Only stable labels, counts, comparison results and rectangles cross this boundary.
    // A new attempt must never inherit the preceding sample's result or operands.
    private class WaitSample(val label: String, var end: Long? = null,
                             val line: Int = 0, val operation: String = "WAIT") {
        var start: Long? = null
        private var samples = 0
        private var decision: Boolean? = null
        private var operand = "not sampled"
        private var lastComplete = "none"
        private var firstRefusal: String? = null
        private var lastRefusal = "none"
        private var checkedAt: Long? = null

        // Keep references to the current comparison only, with no extra query. Raw
        // values, including native inventory strings, never cross the log boundary.
        private var role = ""
        private var wanted: String? = null
        private var found: String? = null
        private var firstRole = ""
        private var firstWanted: String? = null
        private var firstFound: String? = null
        private var firstSample: Int? = null
        private var lastWanted: String? = null
        private var lastFound: String? = null
        private var lastSample: Int? = null
        private var lastRole = ""

        private fun token(name: String) = when (name) {
            "predicate" -> "PREDICATE"
            "preview nodes" -> "PREVIEW_NODES"
            "updating markers" -> "UPDATING_MARKERS"
            "preview enabled Options" -> "PREVIEW_ENABLED_OPTIONS"
            "enabled menu matches" -> "ENABLED_MENU_MATCHES"
            "dialog title matches" -> "DIALOG_TITLE_MATCHES"
            "native window root" -> "NATIVE_WINDOW_ROOT"
            "native scan" -> "NATIVE_SCAN"
            "durable root" -> "DURABLE_ROOT"
            "draft" -> "DRAFT"
            "root version present" -> "ROOT_VERSION_PRESENT"
            "saved name" -> "SAVED_NAME"
            "Save notice" -> "SAVE_NOTICE"
            "Save enabled Options" -> "SAVE_ENABLED_OPTIONS"
            "Back idle" -> "BACK_IDLE"
            "Back callbacks" -> "BACK_CALLBACKS"
            "Back disposals" -> "BACK_DISPOSALS"
            "Back view absent" -> "BACK_VIEW_ABSENT"
            "picker idle" -> "PICKER_IDLE"
            "picker code present" -> "PICKER_CODE_PRESENT"
            "pending request" -> "PENDING_REQUEST"
            "delivery length" -> "DELIVERY_LENGTH"
            "delivery notice" -> "DELIVERY_NOTICE"
            "delivery enabled Options" -> "DELIVERY_ENABLED_OPTIONS"
            "blank message" -> "BLANK_MESSAGE"
            "recovered project" -> "RECOVERED_PROJECT"
            "recovered document" -> "RECOVERED_DOCUMENT"
            "recovered document matches" -> "RECOVERED_DOCUMENT_MATCHES"
            "disposal latch" -> "DISPOSAL_LATCH"
            "latch returned" -> "LATCH_RETURNED"
            "join block" -> "JOIN_BLOCK"
            "composer join" -> "COMPOSER_JOIN"
            "runner join" -> "RUNNER_JOIN"
            "parent join" -> "PARENT_JOIN"
            "join return" -> "JOIN_RETURN"
            "aggregate at join return" -> "AGGREGATE_AT_JOIN_RETURN"
            "aggregate at composer join" -> "AGGREGATE_AT_COMPOSER_JOIN"
            "aggregate at runner join" -> "AGGREGATE_AT_RUNNER_JOIN"
            "aggregate at parent join" -> "AGGREGATE_AT_PARENT_JOIN"
            "aggregate at join block" -> "AGGREGATE_AT_JOIN_BLOCK"
            else -> "NONE"
        }

        // Only the fixture's fixed refusal grammar is projected. Native window
        // numbers, node IDs, arbitrary text and uncontrolled suffixes are omitted.
        companion object {
            fun scanResult(value: String): String {
                val reason = value.substringBefore(" last=")
                fun boxes(): String {
                    val matches = Regex("""Rect\((-?[0-9]{1,10}), (-?[0-9]{1,10}) - (-?[0-9]{1,10}), (-?[0-9]{1,10})\)""")
                        .findAll(reason.take(256)).take(2)
                    return matches.joinToString("") { m -> "_" + m.groupValues.drop(1).joinToString("_") }
                }
                return when {
                    reason.startsWith("window expected=") -> "WINDOW_MISMATCH"
                    reason.startsWith("same package ") -> "PACKAGE_MISMATCH"
                    reason.startsWith("caption count ") ->
                        "CAPTION_COUNT_" + (reason.substringAfter("actual=").toIntOrNull()?.toString() ?: "NA")
                    reason.startsWith("peer=") && " touch=" in reason -> "TOUCH_OVERLAP" + boxes()
                    reason.startsWith("peer=") && " visual=" in reason -> "VISUAL_OVERLAP" + boxes()
                    reason.startsWith("native=") && " Compose peer=" in reason -> "COMPOSE_OVERLAP" + boxes()
                    reason.startsWith("native=") && "aligned visual=" in reason -> "VISUAL_ALIGNMENT" + boxes()
                    reason.startsWith("native=") && "aligned touch=" in reason -> "TOUCH_ALIGNMENT" + boxes()
                    reason.startsWith("native=") && " width " in reason -> "WIDTH" + boxes()
                    reason.startsWith("native=") && " height " in reason -> "HEIGHT" + boxes()
                    reason.startsWith("native=") && " row=" in reason -> "ROW" + boxes()
                    reason.startsWith("native=") && " viewport=" in reason -> "VIEWPORT" + boxes()
                    reason.startsWith("native=") && " caption=" in reason -> "CAPTION" + boxes()
                    reason.startsWith("child[") -> "MISSING_CHILD"
                    reason.startsWith("candidate enabled expected=true actual=false") -> "DISABLED"
                    reason.startsWith("candidate enabled expected=false actual=true") -> "ENABLED"
                    reason.startsWith("candidate clickable ") -> "NOT_CLICKABLE"
                    reason.startsWith("candidate visible ") -> "NOT_VISIBLE"
                    reason.startsWith("action expected=") -> "NO_ACTION"
                    reason.startsWith("caption expected=") -> "NO_CAPTION"
                    reason.startsWith("click rect ") -> "EMPTY_CLICK" + boxes()
                    reason.endsWith(" disjoint=true") -> "DISJOINT"
                    else -> "REFUSED"
                }
            }
        }

        private fun scalar(role: String, value: String?): String = when (value) {
            "true" -> "TRUE"
            "false" -> "FALSE"
            "exact" -> "EXACT"
            "absent" -> "ABSENT"
            "present" -> "PRESENT"
            "different" -> "DIFFERENT"
            "same" -> "SAME"
            null -> "NA"
            else -> when {
                role == "draft" && value.startsWith("different(") -> {
                    val fields = Regex("""different\(rev=(null|-?[0-9]{1,19}),selected=(null|-?[0-9]{1,10}),undo=(null|[0-9]{1,10}),redo=(null|[0-9]{1,10})\)""")
                        .matchEntire(value)
                    if (fields == null) "DIFFERENT"
                    else "DIFFERENT_" + fields.groupValues.drop(1).joinToString("_") { if (it == "null") "NA" else it }
                }
                role == "pending request" && value.startsWith("present(") -> "PRESENT"
                role == "delivery length" && value.startsWith(">") ->
                    value.drop(1).toLongOrNull()?.let { "GT_$it" } ?: "NA"
                role == "native scan" && value == "one complete disjoint action" -> "DISJOINT"
                role == "native scan" -> scanResult(value)
                token(role) == "NONE" -> "NA"
                else -> value.toLongOrNull()?.toString() ?: "NA"
            }
        }

        var phase = "ENTER"
        var stop = "UNCHECKED"
        var gateAt: Long? = null
        var posted: Boolean? = null

        fun enter(value: String) {
            phase = value
            gateAt = null
            stop = "UNCHECKED"
        }

        fun report(): String {
            val cutoff = end
            val checked = checkedAt
            val state = when {
                samples == 0 -> "NO_SAMPLE"
                decision == null -> "INCOMPLETE"
                checked == null || cutoff == null -> "UNCHECKED"
                checked >= cutoff -> "LATE"
                else -> "IN_TIME"
            }
            val match = when (decision) { true -> "TRUE"; false -> "FALSE"; null -> "NA" }
            val target = scalar(role, wanted)
            val result = scalar(role, found)
            return "state=$state samples=$samples match=$match term=${token(role)} expected=$target actual=$result " +
                "first=${token(firstRole)} last=${token(lastRole)} " +
                "firstExpected=${scalar(firstRole, firstWanted)} firstActual=${scalar(firstRole, firstFound)} " +
                "firstSample=${firstSample ?: "NA"} lastExpected=${scalar(lastRole, lastWanted)} " +
                "lastActual=${scalar(lastRole, lastFound)} lastSample=${lastSample ?: "NA"}" +
                    (" phase=$phase stop=$stop atMs=" + (gateAt ?: "NA") +
                        " posted=" + when (posted) { true -> "TRUE"; false -> "FALSE"; null -> "NA" } +
                        " sampleAt=" + (checked ?: "NA") + " cutoff=" + (cutoff ?: "NA"))
        }

        fun begin(site: String) {
            samples++
            decision = null
            checkedAt = null
            pending(site)
        }

        fun pending(site: String) {
            role = site
            wanted = null
            found = null
            operand = "$site result=not sampled"
        }

        fun term(name: String, expected: String, actual: String, ok: Boolean): Boolean {
            role = name
            wanted = expected
            found = actual
            operand = "$name expected=$expected actual=$actual"
            if (!ok) {
                if (firstRole.isEmpty()) {
                    firstRole = name
                    firstWanted = expected
                    firstFound = actual
                    firstSample = samples
                }
                lastRole = name
                lastWanted = expected
                lastFound = actual
                lastSample = samples
                lastRefusal = "#$samples $operand"
                if (firstRefusal == null) firstRefusal = lastRefusal
            }
            return ok
        }

        fun count(name: String, actual: Int, expected: Int = 1) =
            term(name, expected.toString(), actual.toString(), actual == expected)

        fun finish(ok: Boolean): Boolean {
            decision = ok
            lastComplete = "#$samples matched=$ok $operand"
            return ok
        }

        fun checked(now: Long) {
            if (decision != null && checkedAt == null) checkedAt = now
        }

        fun describe(after: String, now: Long): String {
            val cutoff = end
            val sampled = checkedAt
            val status = when {
                samples == 0 -> "no sample"
                decision == null -> "incomplete"
                sampled == null || cutoff == null -> "clock unchecked"
                sampled >= cutoff -> "late"
                else -> "in time"
            }
            return "After $after, expected $label, samples=$samples matched=${decision ?: "unknown"} " +
                "sample=$status operand=$operand lastComplete=$lastComplete " +
                "firstRefusal=${firstRefusal ?: "none"} lastRefusal=$lastRefusal " +
                "elapsedMs=${start?.let { now - it }} cutoff=$cutoff checkedAt=$sampled " +
                "now=$now expired=${cutoff?.let { now >= it }}"
        }
    }

    private fun identified(sample: WaitSample, cause: Throwable): Throwable {
        remember(cause, sample.operation, sample.line) { sample.report() }
        return cause
    }

    private fun waitFailure(sample: WaitSample, cause: Throwable): Throwable {
        val detail = sample.describe(reached, SystemClock.elapsedRealtime())
        if (sample.start == null) {
            cause.addSuppressed(AssertionError(detail))
            return identified(sample, cause)
        }
        if (cause is InterruptedException || cause is CancellationException || failure.get() != null) {
            val prior = note(identified(sample, cause))
            prior.addSuppressed(AssertionError(detail))
            return prior
        }
        return identified(sample, AssertionError(detail, cause))
    }

    private fun await(label: String, limit: Long = 20_000, line: Int = 0,
                      operation: String = "WAIT", predicate: WaitSample.() -> Boolean) {
        val sample = WaitSample(label, line = line, operation = operation)
        try {
            active(boundary = sample)
            val start = SystemClock.elapsedRealtime()
            val end = min(workEnd, start + limit)
            sample.start = start
            sample.end = end
            sample.enter("RULE_BUDGET")
            val budget = remaining(end, boundary = sample)
            sample.enter("RULE")
            rule.waitUntil(budget) {
                sample.enter("BEFORE_SAMPLE")
                active(end, boundary = sample)
                sample.enter("PREDICATE")
                sample.begin("predicate")
                val matched = sample.finish(sample.predicate())
                sample.enter("SAMPLE_RETURN")
                active(end, sample)
                sample.enter("RULE")
                matched
            }
            sample.enter("WAIT_RETURN")
            active(end, boundary = sample)
        } catch (cause: ComposeTimeoutException) {
            throw waitFailure(sample, cause)
        } catch (cause: Throwable) {
            throw waitFailure(sample, cause)
        }
        reached = label
    }

    private class Host(initial: CollageDocument, seed: CollageWorkspaceSession) {
        var document by mutableStateOf(initial)
        var session by mutableStateOf(seed)
        val publications = mutableListOf<CollageDocument>()
        val acknowledgments = mutableListOf<CollageWorkspaceSession>()
        var view: View? = null
        var mounts = 0
        var disposals = 0
        var backs = 0
    }

    // Capture the platform launch, inspect the still-pending recipe, then return one private URI.
    private inner class Destination(private val life: Lifetime) : ActivityResultRegistryOwner {
        var launches = 0
        var code: Int? = null
        var delivered = false
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ): Unit = callback(life, 306) {
                launches++
                check(launches == 1 && contract is ActivityResultContracts.StartActivityForResult)
                val intent = input as Intent
                assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                assertTrue(intent.hasCategory(Intent.CATEGORY_OPENABLE))
                assertEquals("image/png", intent.type)
                assertEquals("GZEditorPro_Collage.png", intent.getStringExtra(Intent.EXTRA_TITLE))
                code = requestCode
            }
        }

        fun deliver(uri: Uri): Unit = callback(life, 318) {
            check(!delivered && launches == 1)
            delivered = true
            check(activityResultRegistry.dispatchResult(requireNotNull(code), Activity.RESULT_OK, Intent().setData(uri)))
        }
    }

    private fun directory(file: File): File {
        active()
        check(file.mkdir())
        pin(file, directory = true)
        return file
    }

    private inner class PrivateStorage(base: Context, root: File) : ContextWrapper(base) {
        private val work = directory(File(root, "work"))
        private val cache = directory(File(root, "cache"))
        init {
            directory(File(work, "gz_collages"))
            directory(File(directory(File(work, "named-project-identities")), "collage"))
            directory(File(work, "pending-exports"))
            directory(File(work, "pending-collage-stages"))
        }
        override fun getFilesDir() = work
        override fun getCacheDir() = cache
    }

    private data class Original(val file: File, val uri: Uri, val raw: ByteArray, val identity: ProMaskSourceRef)

    private fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

    private data class Pin(val directory: Boolean, val id: Pair<Long, Long>, val fd: FileDescriptor)
    private val pins = linkedMapOf<File, Pin>()
    private val descriptors = mutableListOf<FileDescriptor>()

    private fun stamp(file: File): Pair<Long, Long> = Os.lstat(file.path).let { it.st_dev to it.st_ino }

    private fun verify(file: File): Pin {
        val saved = pins.getValue(file)
        check(file.canonicalFile == file)
        var stat = 0
        for (s in listOf(
            evaluated(359, "PATH_STAT", "AVAILABLE") { Os.lstat(file.path) },
            evaluated(359, "FD_STAT", "AVAILABLE") { Os.fstat(saved.fd) }
        )) {
            stat++
            compare(360, if (stat == 1) "PATH_KEY" else "FD_KEY", { saved.id == (s.st_dev to s.st_ino) }) { check(it) }
            if (saved.directory) compare(361, if (stat == 1) "PATH_DIR" else "FD_DIR", { OsConstants.S_ISDIR(s.st_mode) }) { check(it) }
            else clauses(362, if (stat == 1) "PATH_FILE" else "FD_FILE", { c ->
                c.test("REGULAR") { OsConstants.S_ISREG(s.st_mode) } && c.test("LINKS") { s.st_nlink == 1L }
            }) { check(it) }
        }
        return saved
    }

    // Retain the descriptor, including across unlink, so inode reuse cannot mimic ownership.
    private fun pin(file: File, directory: Boolean = false) {
        clauses(369, "PIN", { c ->
            c.test("NEW") { file !in pins } &&
            c.test("CANONICAL") { file.canonicalFile == file }
        }) { check(it) }
        val id = stamp(file)
        clauses(371, "PIN", { c ->
            c.test("VALID") { id.second > 0 } &&
            c.test("UNIQUE") { pins.values.none { it.id == id } }
        }) { check(it) }
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
        descriptors.add(fd)
        pins[file] = Pin(directory, id, fd)
        verify(file)
    }

    private fun bytes(file: File, limit: Long = 12_000_000L): ByteArray {
        val p = verify(file)
        check(!p.directory)
        val size = Os.fstat(p.fd).st_size
        check(size in 1L..limit)
        val buffer = ByteArray(size.toInt())
        var n = 0
        while (n < buffer.size) {
            val count = Os.pread(p.fd, buffer, n, buffer.size - n, n.toLong())
            check(count > 0)
            n += count
        }
        check(Os.pread(p.fd, ByteArray(1), 0, 1, size) == 0)
        check(Os.fstat(verify(file).fd).st_size == size)
        return buffer
    }

    private fun exactDirectory(dir: File, children: Set<File>) {
        nested(396) { check(verify(dir).directory) }
        Files.newDirectoryStream(dir.toPath()).use { stream ->
            val seen = stream.iterator().asSequence().take(children.size + 1).map { it.toFile() }.toList()
            clauses(399, "INVENTORY", { c ->
                c.test("COUNT") { seen.size == children.size } &&
                c.test("MEMBERS") { seen.toSet() == children }
            }) { check(it) { "unrecognized inventory" } }
        }
        nested(401) { verify(dir) }
    }

    private fun noSiblings(file: File) {
        for (prefix in listOf("", ".save-previous", ".save-pending")) {
            for (suffix in listOf("", ".new", ".bak")) {
                if (prefix.isNotEmpty() || suffix.isNotEmpty())
                    check(Files.notExists(File(file.path + prefix + suffix).toPath(), NOFOLLOW_LINKS))
            }
        }
    }

    private fun rootFile(context: Context) = File(context.filesDir, CollageRootRecoveryStore.Slot.PRIMARY.fileName)
    private var rootVersion: String? = null

    private fun readRoot(context: Context) = synchronized(CollageRootRecoveryStore) {
        val file = rootFile(context)
        verify(context.filesDir)
        noSiblings(file)
        active()
        CollageRootRecoveryStore.read(context)
    }

    private fun pinRoot(context: Context, version: String) {
        val file = rootFile(context)
        verify(context.filesDir)
        noSiblings(file)
        if (version != rootVersion) {
            // Only advance on a new, asserted complete checkpoint or the owned retirement.
            if (rootVersion != null) check(Os.fstat(requireNotNull(pins.remove(file)).fd).st_nlink == 0L)
            pin(file)
            rootVersion = version
        }
        check(sha(bytes(file)) == version)
        noSiblings(file)
        active()
    }

    private fun uri(file: File): Uri {
        val activity = rule.activity
        return FileProvider.getUriForFile(activity, activity.packageName + ".nativework", file)
    }

    private fun original(folder: File, name: String, colors: List<Int>): Original {
        val file = File(folder, name)
        active()
        check(file.createNewFile())
        pin(file)
        val bmp = Bitmap.createBitmap(128, 216, Bitmap.Config.ARGB_8888)
        try {
            for (y in 0 until 216) for (x in 0 until 128) bmp.setPixel(x, y, colors[2 * (y / 108) + x / 64])
            verify(file)
            active()
            file.outputStream().use { check(bmp.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bmp.recycle()
        }
        val raw = bytes(file)
        return Original(file, uri(file), raw, ProMaskSourceRef(sha(raw), raw.size.toLong(), ProPixelSize(128, 216)))
    }

    private fun preserved(vararg originals: Original) {
        var sourceNumber = 0
        for (item in originals) nested(463, ++sourceNumber) {
            at(464, "ORIGINAL_MEMBER") { assertArrayEquals(item.raw, bytes(item.file)) }
            val provider = at(465, "ORIGINAL_MEMBER") { requireNotNull(rule.activity.contentResolver.openInputStream(item.uri)) }
            provider.use {
                val copy = ByteArray(item.raw.size)
                at(468, "ORIGINAL_MEMBER") { DataInputStream(it).readFully(copy) }
                at(469, "ORIGINAL_MEMBER") { check(it.read() == -1) }
                at(470, "ORIGINAL_MEMBER") { assertArrayEquals(item.raw, copy) }
            }
            at(472, "ORIGINAL_MEMBER") { verify(item.file) }
            active()
        }
    }

    // Top left, top right, bottom left, bottom right. Expectations do not use the editor renderer.
    private val independent = listOf(Color.CYAN, Color.MAGENTA, Color.WHITE, Color.DKGRAY)
    private val shared = listOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW)
    private val horizontal = listOf(Color.GREEN, Color.RED, Color.YELLOW, Color.BLUE)
    private val vertical = listOf(Color.BLUE, Color.YELLOW, Color.RED, Color.GREEN)
    private val beforePixels = listOf(vertical, horizontal, independent)
    private val afterPixels = listOf(vertical, independent, horizontal)

    private fun checkRegions(
        expected: List<List<Int>>, w: Int, h: Int, preview: Boolean, read: (Int, Int) -> Int
    ) {
        // Standard landscape, no margin, frame or gutter, three equal 16:27 tiles.
        val scale = min(w / 16f, h / 9f)
        val left = (w - 16f * scale) / 2f
        val top = (h - 9f * scale) / 2f
        val tolerance = if (preview) 4 else 0
        for (i in 0..2) for (q in 0..3) {
            val x = (left + (i + if (q % 2 == 0) .25f else .75f) * 16f * scale / 3f).roundToInt()
            val y = (top + (if (q < 2) .37f else .63f) * 9f * scale).roundToInt()
            val want = expected[i][q]
            for (dy in -2..2) for (dx in -2..2) {
                val got = read(x + dx, y + dy)
                for (shift in listOf(0, 8, 16, 24)) {
                    val delta = abs(((want ushr shift) and 255) - ((got ushr shift) and 255))
                    try { assertTrue("preview=$preview tile=$i quadrant=$q at ${x + dx},${y + dy} " +
                        "expected=${want.toUInt().toString(16)} actual=${got.toUInt().toString(16)}", delta <= tolerance)
                    } catch (t: Throwable) {
                        remember(t, if (preview) "PREVIEW_PIXELS" else "PNG_PIXELS", 501) {
                            direct("MAX_DELTA", tolerance.toString(), delta.toString())
                        }
                        throw t
                    }
                }
            }
        }
    }

    private fun preview(expected: List<List<Int>>) {
        await("settled ordinary preview", line = 509, operation = "PREVIEW") {
            pending("preview nodes")
            if (!count("preview nodes", rule.onAllNodesWithContentDescription(PREVIEW)
                    .fetchSemanticsNodes().size)) return@await false
            pending("updating markers")
            val updating = rule.onAllNodesWithText(" Updating…").fetchSemanticsNodes()
            if (!term("updating markers", "0", updating.size.toString(), updating.isEmpty())) return@await false
            pending("preview enabled Options")
            count("preview enabled Options",
                rule.onAllNodes(hasTestTag("workspace-options") and isEnabled()).fetchSemanticsNodes().size)
        }
        val image = at(520, "PIXELS") { rule.onNodeWithContentDescription(PREVIEW).assertIsDisplayed().captureToImage() }
        val map = at(521, "PIXELS") { image.toPixelMap() }
        at(522, "PIXELS") { checkRegions(expected, image.width, image.height, true) { x, y -> map[x, y].toArgb() } }
    }

    private fun tap(node: SemanticsNodeInteraction) {
        at(526, "TOUCH") { node.assertIsDisplayed().assertIsEnabled().performTouchInput { active(); click(center) } }
        active()
    }

    private fun chip(row: String, label: String): SemanticsNodeInteraction {
        val text = hasText(label, substring = false)
        active()
        at(533, "TOUCH") { rule.onNodeWithTag(row).performScrollToNode(text) }
        active()
        return at(535, "TOUCH") { rule.onNode(text and hasAnyAncestor(hasTestTag(row))).performScrollTo().assertIsDisplayed() }
    }

    private fun selection(index: Int) {
        val photo = "Photo ${index + 1}"
        nested(540) { at(540, "SELECTION") { chip(PHOTOS, photo).assertIsSelected().assertIsEnabled() } }
        at(541, "SELECTION") { rule.onAllNodes(isSelected() and hasAnyAncestor(hasTestTag(PHOTOS))).assertCountEquals(1) }
        at(542, "SELECTION") { rule.onAllNodes(isSelected() and hasAnyAncestor(hasTestTag(SECTIONS))).assertCountEquals(1) }
        at(543, "SELECTION") { rule.onNode(hasText("Photos") and isSelected() and hasAnyAncestor(hasTestTag(SECTIONS))).assertIsDisplayed() }
        at(544, "SELECTION") { rule.onAllNodesWithTag("collage-controls-dock").assertCountEquals(1) }
        at(545, "SELECTION") { rule.onAllNodesWithTag(ACTIONS).assertCountEquals(1) }
    }

    private fun chooseSecond() {
        nested(549) { at(549, "SELECTION") { tap(chip(SECTIONS, "Photos")) } }
        nested(550) { at(550, "SELECTION") { tap(chip(PHOTOS, "Photo 2")) } }
        nested(551) { selection(1) }
    }

    private fun option(label: String) {
        tap(rule.onNodeWithTag("workspace-options"))
        val item = hasText(label) and hasClickAction()
        await("enabled Options item $label", line = 557, operation = "MENU") {
            pending("enabled menu matches")
            count("enabled menu matches", rule.onAllNodes(item and isEnabled()).fetchSemanticsNodes().size)
        }
        tap(rule.onNode(item).performScrollTo())
    }

    private fun dialogButton(label: String) = rule.onNode(
        hasText(label, substring = false) and hasClickAction() and hasAnyAncestor(isDialog())
    )

    private fun dialog(title: String) {
        val match = hasText(title) and hasAnyAncestor(isDialog())
        await(title, line = 570, operation = "TITLE") {
            pending("dialog title matches")
            count("dialog title matches", rule.onAllNodes(match).fetchSemanticsNodes().size)
        }
        rule.onNode(match).assertIsDisplayed()
    }

    private data class Frame(
        val window: Int, val pkg: String, val bounds: Rect, val minimum: Int,
        val actionId: Int, val textId: Int, val rowId: Int,
        val touch: Rect, val caption: Rect, val row: Rect, val visible: Rect, val neighbors: List<Rect>,
        val view: View, val root: View, val token: android.os.IBinder
    ) {
        override fun toString() = "window=$window action=$actionId text=$textId bounds=$bounds touch=$touch min=$minimum"
    }

    // A node is owned from a successful acquisition to exactly one release attempt.
    // API 29 pools it. API 33+ keeps recycle() as a no-op. Never retry a failed release.
    @Suppress("DEPRECATION")
    private fun releaseNode(node: AccessibilityNodeInfo) {
        try { node.recycle() } catch (t: Throwable) { note(t, line = 590) }
    }

    private fun frame(host: Host, enabled: Boolean): Frame {
        val chip = at(594, "FRAME") { rule.onNode(hasText(RIGHT) and hasClickAction() and hasAnyAncestor(hasTestTag(ACTIONS)))
            .assertIsDisplayed() }
        at(596, "FRAME_STATE") { if (enabled) chip.assertIsEnabled() else chip.assertIsNotEnabled() }
        at(597, "FRAME") { rule.onAllNodesWithText(RIGHT, substring = false).assertCountEquals(1) }
        val label = at(598, "FRAME") { rule.onNodeWithText(RIGHT, substring = false, useUnmergedTree = true).assertIsDisplayed() }
        val textId = at(599, "FRAME") { label.fetchSemanticsNode().id }
        val layouts = mutableListOf<TextLayoutResult>()
        at(601, "FRAME") { label.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { query -> assertTrue(query(layouts)) } }
        val layout = at(602, "FRAME") { layouts.single() }
        val width = layout.size.width
        val height = layout.size.height
        val horizontal = layout.didOverflowWidth
        val vertical = layout.didOverflowHeight
        val visual = layout.hasVisualOverflow
        val state = "$RIGHT width=$width height=$height " +
            "actual didOverflowWidth=$horizontal didOverflowHeight=$vertical hasVisualOverflow=$visual " +
            "expected didOverflowWidth=false didOverflowHeight=false hasVisualOverflow=false"
        at(611, "FRAME") { assertEquals(RIGHT, layout.layoutInput.text.text) }
        exactCount(612, "LINES", 1) { layout.lineCount }
        compare(613, "OVERFLOW", { horizontal }, false) { assertFalse("Width. $state", it) }
        compare(614, "OVERFLOW", { vertical }, false) { assertFalse("Height. $state", it) }
        compare(615, "OVERFLOW", { visual }, false) { assertFalse("Visual. $state", it) }
        at(616, "FRAME") { assertFalse(layout.isLineEllipsized(0)) }
        exactCount(617, "LINE_START", 0) { layout.getLineStart(0) }
        exactCount(618, "LINE_END", RIGHT.length) { layout.getLineEnd(0, visibleEnd = true) }

        val target = at(620, "FRAME") { chip.fetchSemanticsNode() }
        val glyphs = at(621, "FRAME") { label.fetchSemanticsNode() }
        val deck = at(622, "FRAME") { rule.onNodeWithTag(ACTIONS).fetchSemanticsNode() }
        val actions = at(623, "FRAME") { rule.onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag(ACTIONS))).fetchSemanticsNodes() }
        val activity = rule.activity
        return rule.runOnIdle {
            val view = at(626, "FRAME") { checkNotNull(host.view) { "Missing mounted $RIGHT view" } }
            val root = activity.window.decorView.rootView
            val token = at(628, "FRAME") { checkNotNull(view.windowToken) { "Unattached $RIGHT view" } }
            val owner = at(629, "FRAME") { owners.single { it.host === host } }
            fun live(edge: String, pass: Int) {
                active()
                clauses(632, when (pass) { 1 -> "OWNER_BOUNDS"; 2 -> "OWNER_LOOKUP"; else -> "OWNER_RETURN" }, { c ->
                    c.test("MOUNTED_OWNER") { mounted.value === owner } &&
                    c.test("HOST_VIEW") { host.view === view }
                }) { check(it) { "$edge owner changed" } }
                clauses(633, when (pass) { 1 -> "MOUNTED_BOUNDS"; 2 -> "MOUNTED_LOOKUP"; else -> "MOUNTED_RETURN" }, { c ->
                    c.test("MOUNTS") { host.mounts == 1 } &&
                    c.test("DISPOSALS") { host.disposals == 0 }
                }) { check(it) { "$edge ended owner" } }
                val attached = view.isAttachedToWindow
                val shown = view.isShown
                val focused = view.hasWindowFocus()
                clauses(637, when (pass) { 1 -> "VISIBLE_BOUNDS"; 2 -> "VISIBLE_LOOKUP"; else -> "VISIBLE_RETURN" }, { c ->
                    c.test("ATTACHED") { attached } &&
                    c.test("SHOWN") { shown } &&
                    c.test("FOCUS") { focused }
                }) { check(it) {
                    "$edge attached=$attached shown=$shown focused=$focused expected all true"
                } }
                clauses(640, when (pass) { 1 -> "ROOT_BOUNDS"; 2 -> "ROOT_LOOKUP"; else -> "ROOT_RETURN" }, { c ->
                    c.test("VIEW_ROOT") { view.rootView === root } &&
                    c.test("DECOR_ROOT") { root === activity.window.decorView.rootView }
                }) { check(it) { "$edge root changed" } }
                clauses(641, when (pass) { 1 -> "TOKEN_BOUNDS"; 2 -> "TOKEN_LOOKUP"; else -> "TOKEN_RETURN" }, { c ->
                    c.test("VIEW_TOKEN") { view.windowToken === token } &&
                    c.test("ROOT_TOKEN") { root.windowToken === token }
                }) { check(it) { "$edge token changed" } }
            }
            live("before bounds", 1)
            val xy = IntArray(2).also { view.getLocationOnScreen(it) }
            val window = IntArray(2).also { view.getLocationInWindow(it) }
            val minimum = (48f * view.resources.displayMetrics.density).roundToInt()
            check(minimum > 0)
            var ancestor: View? = view
            while (ancestor != null) {
                check(ancestor.matrix.isIdentity) { "$RIGHT transformed view" }
                ancestor = ancestor.parent as? View
            }
            val visible = Rect()
            check(view.getLocalVisibleRect(visible)) { "$RIGHT has no visible viewport" }
            visible.offset(xy[0], xy[1])
            fun project(r: androidx.compose.ui.geometry.Rect): Rect {
                check(r.left.isFinite() && r.top.isFinite() && r.right.isFinite() && r.bottom.isFinite()) {
                    "$RIGHT nonfinite coordinates"
                }
                return Rect(r.left.roundToInt(), r.top.roundToInt(), r.right.roundToInt(), r.bottom.roundToInt())
                    .apply { offset(xy[0], xy[1]) }
            }
            fun visualBounds(node: SemanticsNode): Rect {
                check(node.root === view) { "$RIGHT wrong Compose view" }
                val bounds = project(node.boundsInRoot)
                val position = node.positionOnScreen
                val raw = Rect(position.x.roundToInt(), position.y.roundToInt(),
                    position.x.roundToInt() + node.size.width, position.y.roundToInt() + node.size.height)
                val inWindow = node.boundsInWindow
                val fromWindow = Rect(inWindow.left.roundToInt(), inWindow.top.roundToInt(),
                    inWindow.right.roundToInt(), inWindow.bottom.roundToInt()).apply {
                    offset(xy[0] - window[0], xy[1] - window[1])
                }
                clauses(674, "CLIPPING", { c ->
                    c.test("RAW") { bounds == raw } &&
                    c.test("WINDOW") { bounds == fromWindow } &&
                    c.test("VISIBLE") { visible.contains(bounds) }
                }) { check(it) {
                    "$RIGHT clipping or transform visual=$bounds raw=$raw window=$fromWindow visible=$visible"
                } }
                return bounds
            }
            clauses(679, "TEXT_OWNER", { c ->
                c.test("GLYPH") { glyphs.id == textId } &&
                c.test("GLYPH_PARENT") { glyphs.parent?.id == target.id }
            }) { check(it) { "$RIGHT changed text owner" } }
            compare(680, "ACTION_OWNER", { actions.single { it.id == target.id }.root === view }) { check(it) { "$RIGHT changed action owner" } }
            compare(681, "ROW_OWNER", { deck.root === view }) { check(it) { "$RIGHT row replaced" } }
            val box = target.boundsInRoot
            val ink = glyphs.boundsInRoot
            val row = deck.boundsInRoot
            assertTrue(ink.left >= box.left - 1 && ink.right <= box.right + 1 &&
                ink.top >= box.top - 1 && ink.bottom <= box.bottom + 1)
            assertTrue(ink.width + 1 >= layout.size.width && ink.height + 1 >= layout.size.height)
            assertTrue(box.width + 1 >= target.size.width && box.height + 1 >= target.size.height)
            assertTrue(box.left >= row.left - 1 && box.right <= row.right + 1 &&
                box.top >= row.top - 1 && box.bottom <= row.bottom + 1)
            val screen = visualBounds(target)
            val caption = visualBounds(glyphs)
            val touch = project(target.touchBoundsInRoot)
            val rowScreen = project(row)
            clauses(695, "SCREEN_MIN", { c ->
                c.test("WIDTH") { screen.width() >= minimum } &&
                c.test("HEIGHT") { screen.height() >= minimum }
            }) { check(it) }
            clauses(696, "TOUCH_MIN", { c ->
                c.test("WIDTH") { touch.width() >= minimum } &&
                c.test("HEIGHT") { touch.height() >= minimum }
            }) { check(it) { "$RIGHT touch=$touch min=$minimum" } }
            clauses(697, "CAPTION", { c ->
                c.test("SCREEN") { screen.contains(caption) } &&
                c.test("TOUCH") { touch.contains(caption) } &&
                c.test("ALIGNMENT") { aligned(screen, touch) }
            }) { check(it) {
                "$RIGHT visual=$screen touch=$touch caption=$caption"
            } }
            clauses(700, "ROW", { c ->
                c.test("SCREEN") { rowScreen.contains(screen) } &&
                c.test("TOUCH") { rowScreen.contains(touch) } &&
                c.test("VIEWPORT") { visible.contains(touch) }
            }) { check(it) {
                "$RIGHT clipped action row=$rowScreen touch=$touch visible=$visible"
            } }
            val neighbors = mutableListOf<Rect>()
            actions.filter { it.id != target.id }.forEach { peer ->
                check(peer.root === view) { "$RIGHT foreign neighbor" }
                val visualPeer = peer.boundsInRoot
                val touchPeer = peer.touchBoundsInRoot
                for (other in listOf(visualPeer, touchPeer)) {
                    if (other.isEmpty) continue
                    val visualDetail = "tile peer=$other visual=$box expected overlap=false actual=true"
                    compare(710, "VISUAL_PEER", { box.overlaps(other) }, false) { assertFalse(visualDetail, it) }
                    val actionTouch = target.touchBoundsInRoot
                    val touchDetail = "touch peer=$other target=$actionTouch expected overlap=false actual=true"
                    compare(712, "TOUCH_PEER", { actionTouch.overlaps(other) }, false) { assertFalse(touchDetail, it) }
                    neighbors += project(other)
                }
            }
            live("before window lookup", 2)
            val info: AccessibilityNodeInfo? = guard(line = 718) { view.createAccessibilityNodeInfo() }
            val node = checkNotNull(info) { "Missing $RIGHT view node" }
            val id = try {
                guard(line = 721) {
                    val value = node.windowId
                    check(value >= 0) { "$RIGHT window=$value expected nonnegative" }
                    value
                }
            } finally {
                releaseNode(node)
            }
            live("after window lookup", 3)
            Frame(id, view.context.packageName, screen, minimum, target.id, glyphs.id, deck.id,
                touch, caption, rowScreen, visible, neighbors, view, root, token)
        }
    }

    private fun aligned(a: Rect, b: Rect) = abs(a.left - b.left) <= 1 && abs(a.right - b.right) <= 1 &&
        abs(a.top - b.top) <= 1 && abs(a.bottom - b.bottom) <= 1

    private fun Frame.owns(rect: Rect, refuse: (String) -> Unit = {}): Boolean {
        fun reject(detail: String): Boolean {
            refuse("native=$rect $detail")
            return false
        }
        if (!aligned(rect, bounds)) return reject("expected aligned visual=$bounds tolerance=1 actual=false")
        if (!aligned(rect, touch)) return reject("expected aligned touch=$touch tolerance=1 actual=false")
        val w = rect.width()
        if (w < minimum) return reject("width expected>=$minimum actual=$w")
        val h = rect.height()
        if (h < minimum) return reject("height expected>=$minimum actual=$h")
        if (!row.contains(rect)) return reject("row=$row expected contains=true actual=false")
        if (!visible.contains(rect)) return reject("viewport=$visible expected contains=true actual=false")
        if (!rect.contains(caption)) return reject("caption=$caption expected contained=true actual=false")
        val peer = neighbors.firstOrNull { Rect.intersects(rect, it) }
        if (peer != null) return reject("Compose peer=$peer expected overlap=false actual=true")
        return true
    }

    private fun AccessibilityNodeInfo.advertisesClick() =
        actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }

    // Require one caption and one route. A native action cannot gain its own
    // caption between the traversal and dispatch, or lose its sole text child.
    private class NativeRoute(
        val root: AccessibilityNodeInfo, val action: AccessibilityNodeInfo,
        val label: AccessibilityNodeInfo, val neighbors: List<Rect>
    ) {
        val direct = action === label
        val text = label.text?.toString() == RIGHT
    }

    private fun AccessibilityNodeInfo.emptyCaption(c: Terms) =
        c.test("EMPTY_TEXT") { text.isNullOrEmpty() } && c.test("EMPTY_DESCRIPTION") { contentDescription.isNullOrEmpty() }

    private fun NativeRoute.captionMatches(node: AccessibilityNodeInfo, c: Terms): Boolean =
        if (text) c.test("TEXT") { node.text?.toString() == RIGHT } &&
            c.test("EMPTY_DESCRIPTION") { node.contentDescription.isNullOrEmpty() }
        else c.test("DESCRIPTION") { node.contentDescription?.toString() == RIGHT } &&
            c.test("EMPTY_TEXT") { node.text.isNullOrEmpty() }

    private fun Frame.visibleNode(node: AccessibilityNodeInfo, c: Terms) =
        c.test("VISIBLE") { node.isVisibleToUser } && c.test("WINDOW") { node.windowId == window } &&
            c.test("PACKAGE") { node.packageName?.toString() == pkg }

    private fun NativeRoute.actionBounds(
        node: AccessibilityNodeInfo, frame: Frame, enabled: Boolean
    ): Rect {
        clauses(782, "ACTION_STATE", { c ->
            frame.visibleNode(node, c) &&
            c.test("ENABLED") { node.isEnabled == enabled } &&
            c.test("CLICKABLE") { node.isClickable }
        }) { check(it) {
            "$RIGHT wrong visibility, action or enabled state"
        } }
        if (enabled) compare(785, "NATIVE_GUARD", { node.advertisesClick() }) { check(it) { "$RIGHT missing native click" } }
        if (direct) {
            clauses(787, "DIRECT_CAPTION", { c ->
                captionMatches(node, c) &&
                c.test("CHILD_COUNT") { node.childCount == 0 }
            }) { check(it) { "$RIGHT changed direct caption" } }
        } else {
            clauses(789, "LABEL", { c ->
                node.emptyCaption(c) &&
                c.test("CHILD_COUNT") { node.childCount == 1 }
            }) { check(it) { "$RIGHT changed label route" } }
        }
        val rect = Rect().also { node.getBoundsInScreen(it) }
        var reason = "native bounds"
        compare(793, "ACTION_BOUNDS", { frame.owns(rect) { reason = it } }) { check(it) { "$RIGHT $reason" } }
        val peer = neighbors.firstOrNull { Rect.intersects(rect, it) }
        compare(795, "ACTION_CLEAR", { peer == null }) { check(it) { "$RIGHT native=$rect peer=$peer expected overlap=false actual=true" } }
        return rect
    }

    private fun NativeRoute.checkLabel(child: AccessibilityNodeInfo, frame: Frame, actual: Rect) {
        clauses(800, "TEXT_NODE", { c ->
            c.test("MEMBER") { child == label } &&
            frame.visibleNode(child, c) &&
            captionMatches(child, c)
        }) { check(it) {
            "$RIGHT missing, replaced or hidden caption"
        } }
        clauses(803, "TEXT_CHILD", { c ->
            c.test("LEAF") { child.childCount == 0 } &&
            c.test("NONCLICKABLE") { !child.isClickable } &&
            c.test("NO_CLICK") { !child.advertisesClick() }
        }) { check(it) {
            "$RIGHT competing or nested child action"
        } }
        val textBounds = Rect().also { child.getBoundsInScreen(it) }
        clauses(807, "TEXT_BOUNDS", { c ->
            c.test("CONTAINED") { actual.contains(textBounds) } &&
            c.test("ALIGNED") { aligned(textBounds, frame.caption) }
        }) { check(it) { "$RIGHT misplaced text child" } }
    }

    // One bounded pass. In the final pass refresh every entry before sampling
    // its geometry, labels and children, even if the cache returned an old handle.
    private fun nativeScan(
        root: AccessibilityNodeInfo, frame: Frame, enabled: Boolean, last: Boolean,
        retained: MutableSet<AccessibilityNodeInfo>
    ): NativeRoute? {
        val seen = java.util.Collections.newSetFromMap(
            java.util.IdentityHashMap<AccessibilityNodeInfo, Boolean>(384))
        seen.add(root)
        try {
            val ids = mutableSetOf<AccessibilityNodeInfo>()
            val clicks = mutableListOf<Pair<AccessibilityNodeInfo, Rect>>()
            var hit: AccessibilityNodeInfo? = null
            var caption: AccessibilityNodeInfo? = null
            var labels = 0
            var incomplete: String? = null
            fun missing(reason: String) {
                if (incomplete == null) incomplete = reason
            }
            fun walk(node: AccessibilityNodeInfo, parent: AccessibilityNodeInfo?, depth: Int,
                     parentReason: String = "eligible parent expected=true actual=false") {
                active()
                at(832, "NATIVE_GUARD") { check(depth <= 48 && seen.size <= 384) { "$RIGHT incomplete native inventory" } }
                if (last) compare(833, "NATIVE_GUARD", { node.refresh() }) { check(it) { "$RIGHT stale native inventory" } }
                at(834, "NATIVE_GUARD") { check(ids.add(node)) { "$RIGHT repeated logical node" } }
                val window = node.windowId
                if (window != frame.window) {
                    missing("window expected=${frame.window} actual=$window")
                    return
                }
                if (node.packageName?.toString() != frame.pkg) {
                    missing("same package expected=true actual=false")
                    return
                }
                val rect = Rect().also { node.getBoundsInScreen(it) }
                val visible = node.isVisibleToUser
                val clickable = node.isClickable || node.advertisesClick()
                if (visible && clickable) {
                    if (rect.isEmpty) missing("click rect expected=nonempty actual=$rect")
                    clicks += node to rect
                }
                var reason = "candidate visible expected=true actual=$visible"
                val eligible = visible && node.isClickable.also {
                    if (!it) reason = "candidate clickable expected=true actual=false"
                } && frame.owns(rect) { reason = it } && node.isEnabled.let {
                    if (it != enabled) reason = "candidate enabled expected=$enabled actual=$it"
                    it == enabled
                }
                if (visible) {
                    val text = node.text?.toString() == RIGHT
                    val description = node.contentDescription?.toString() == RIGHT
                    if (text || description) {
                        labels += if (text && description) 2 else 1
                        caption = node
                        hit = when {
                            eligible -> node
                            !clickable -> parent
                            else -> null
                        }
                        if (hit == null) missing(if (clickable) reason else parentReason)
                    }
                }
                val children = node.childCount
                at(873, "NATIVE_GUARD") { check(children in 0..384) { "$RIGHT invalid child count" } }
                for (i in 0 until children) {
                    active()
                    val child = node.getChild(i)
                    if (child == null) missing("child[$i] expected=present actual=absent") else {
                        at(878, "NATIVE_GUARD") { check(seen.add(child)) { "Repeated native node instance" } }
                        walk(child, if (eligible) node else null, depth + 1, reason)
                    }
                }
            }
            walk(root, null, 0)
            val summary = "last=$last nodes=${seen.size} labels=$labels hit=${hit != null}"
            fun refused(reason: String): NativeRoute? {
                observed = "$reason $summary"
                return null
            }
            incomplete?.let { return refused(it) }
            if (labels != 1) return refused("caption count expected=1 actual=$labels")
            val action = hit ?: return refused("action expected=present actual=absent")
            val label = caption ?: return refused("caption expected=present actual=absent")
            val others = clicks.filter { it.first !== action }.map { it.second }
            for (peer in others) {
                if (Rect.intersects(peer, frame.touch))
                    return refused("peer=$peer touch=${frame.touch} expected overlap=false actual=true")
                if (Rect.intersects(peer, frame.bounds))
                    return refused("peer=$peer visual=${frame.bounds} expected overlap=false actual=true")
            }
            observed = "$summary disjoint=true"
            val route = NativeRoute(root, action, label, others)
            val rect = route.actionBounds(action, frame, enabled)
            if (!route.direct) route.checkLabel(label, frame, rect)
            retained.add(root)
            retained.add(action)
            retained.add(label)
            return route
        } catch (t: Throwable) {
            throw note(t, line = 909)
        } finally {
            seen.forEach { if (it !in retained) releaseNode(it) }
        }
    }

    private fun dispatchBounds(
        action: AccessibilityNodeInfo, route: NativeRoute, frame: Frame, enabled: Boolean,
        retained: MutableSet<AccessibilityNodeInfo>
    ): Rect {
        clauses(919, "SAME_HANDLE", { c ->
            c.test("ACTION_REFRESH") { action.refresh() } &&
            c.test("SAME_ACTION") { action == route.action }
        }) { check(it) { "$RIGHT changed dispatch handle" } }
        val actual = nested(920) { route.actionBounds(action, frame, enabled) }
        if (!route.direct) {
            val child = checkNotNull(action.getChild(0)) { "$RIGHT missing text child" }
            retained.add(child)
            clauses(924, "TEXT_REFRESH", { c ->
                c.test("DISTINCT_CHILD") { child !== action } &&
                c.test("CHILD_REFRESH") { child.refresh() }
            }) { check(it) { "$RIGHT stale text child" } }
            nested(925) { route.checkLabel(child, frame, actual) }
            val owner = checkNotNull(child.parent) { "$RIGHT detached text child" }
            retained.add(owner)
            clauses(928, "TEXT_PARENT", { c ->
                c.test("DISTINCT_PARENT") { owner !== child } &&
                c.test("PARENT_REFRESH") { owner.refresh() } &&
                c.test("PARENT_MEMBER") { owner == action }
            }) { check(it) { "$RIGHT foreign text owner" } }
            nested(929) { compare(929, "PARENT_BOUNDS", { route.actionBounds(owner, frame, enabled) == actual }) { check(it) { "$RIGHT changed text owner" } } }
        }
        return actual
    }

    @Suppress("DEPRECATION")
    private fun nativeRight(host: Host, enabled: Boolean): Boolean {
        val owner = owners.single { it.host === host }
        at(937, "LIVE") { owner.live(rendered = true) }
        val service = automation
        nested(939) { at(939, "NATIVE") { chip(ACTIONS, RIGHT) } }
        val expected = nested(940) { at(940, "NATIVE") { frame(host, enabled) } }
        val retained = java.util.Collections.newSetFromMap(
            java.util.IdentityHashMap<AccessibilityNodeInfo, Boolean>(8))
        val result = try {
            var acquired: NativeRoute? = null
            await("one native $RIGHT, enabled=$enabled", line = 945, operation = "NATIVE") {
                pending("native window root")
                val root = service.rootInActiveWindow
                    ?: return@await term("native window root", "present", "absent", false)
                pending("native scan")
                acquired = nested(950) { nativeScan(root, expected, enabled, false, retained) }
                term("native scan", "one complete disjoint action", observed, acquired != null)
            }
            val first = requireNotNull(acquired)
            val node = first.action
            compare(955, "REFRESH", { node.refresh() }) { check(it) { "$RIGHT disconnected action" } }
            nested(956) { at(956, "NATIVE") { first.actionBounds(node, expected, enabled) } }
            val current = nested(957) { at(957, "NATIVE") { frame(host, enabled) } }
            compare(958, "SAME_VIEW", { expected.view === current.view }) { check(it) { "$RIGHT view replaced" } }
            compare(959, "SAME_ROOT", { expected.root === current.root }) { check(it) { "$RIGHT decor root replaced" } }
            compare(960, "SAME_TOKEN", { expected.token === current.token }) { check(it) { "$RIGHT window token replaced" } }
            at(961, "NATIVE") { assertEquals(expected, current) }
            active()
            val root = at(963, "NATIVE") { checkNotNull(service.rootInActiveWindow) { "$RIGHT lost native window" } }
            val finalRoute = nested(964) { at(964, "FINAL_SCAN") { nativeScan(root, current, enabled, true, retained) } }
            val last = try {
                checkNotNull(finalRoute) { "$RIGHT incomplete final inventory $observed" }
            } catch (t: Throwable) {
                // A null return, unlike a throwing traversal, has assigned its own refusal.
                remember(t, "FINAL_SCAN", 964) { direct("NATIVE_SCAN", "DISJOINT", WaitSample.scanResult(observed)) }
                throw t
            }
            clauses(967, "SAME_ROUTE", { c ->
                c.test("ROOT") { first.root == last.root } &&
                c.test("ACTION") { first.action == last.action } &&
                c.test("LABEL") { first.label == last.label }
            }) { check(it) {
                "$RIGHT native identities changed"
            } }
            clauses(970, "SAME_CAPTION", { c ->
                c.test("DIRECT") { first.direct == last.direct } &&
                c.test("TEXT") { first.text == last.text }
            }) { check(it) { "$RIGHT caption changed route" } }
            rule.runOnUiThread {
                active()
                val view = current.view
                clauses(974, "OWNER", { c ->
                    c.test("MOUNTED_OWNER") { mounted.value === owner } &&
                    c.test("HOST_VIEW") { host.view === view }
                }) { check(it) { "$RIGHT owner changed" } }
                checkMount(975, "MOUNTED", null, { host }) { check(it) { "$RIGHT owner ended" } }
                clauses(976, "VISIBLE", { c ->
                    c.test("ATTACHED") { view.isAttachedToWindow } &&
                    c.test("SHOWN") { view.isShown } &&
                    c.test("FOCUS") { view.hasWindowFocus() }
                }) { check(it) { "$RIGHT lost focus" } }
                clauses(977, "FOCUS", { c ->
                    c.test("ROOT") { view.rootView === current.root } &&
                    c.test("VIEW_TOKEN") { view.windowToken === current.token } &&
                    c.test("ROOT_TOKEN") { current.root.windowToken === current.token }
                }) { check(it) { "$RIGHT changed focused root" } }
            }
            active()
            val actual = at(981, "NATIVE") { dispatchBounds(node, last, current, enabled, retained) }
            val peer = first.neighbors.firstOrNull { Rect.intersects(actual, it) }
            compare(983, "DISPATCH_CLEAR", { peer == null }) { check(it) { "$RIGHT dispatch=$actual original peer=$peer expected overlap=false actual=true" } }
            val advertised = node.advertisesClick()
            // Exactly one dispatch outside the polling predicate. No retry and no Compose click fallback.
            active()
            val accepted = at(987, "NATIVE") { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
            active()
            Log.i(LOG, "Android $RIGHT window=${expected.window} bounds=$actual min=${expected.minimum} " +
                "enabled=$enabled advertised=$advertised accepted=$accepted")
            accepted
        } catch (t: Throwable) {
            throw note(t, line = 993)
        } finally {
            retained.forEach { releaseNode(it) }
        }
        active()
        return result
    }

    private fun checkpoint(
        storage: Context, producer: Host, expected: CollageWorkspaceSession,
        current: CollageDocument, events: List<CollageDocument>, phase: String
    ): CollageRootRecoveryStore.Snapshot {
        val want = CollageRootRecoveryStore.Draft(current, expected)
        // The screen does not call onSession for every command. Observe its own durable checkpoint.
        await("$phase root rev=${expected.contentRevision} tile=${expected.selectedPhoto}", line = 1007, operation = "CHECKPOINT") {
            pending("durable root")
            val root = readRoot(storage)
            val draft = root.draft
            val same = draft == want
            val s = draft?.session
            if (!term("draft", "exact", when {
                    draft == null -> "absent"
                    same -> "exact"
                    else -> "different(rev=${s?.contentRevision},selected=${s?.selectedPhoto}," +
                        "undo=${s?.history?.undo?.size},redo=${s?.history?.redo?.size})"
                }, same)) return@await false
            val versioned = root.version != null
            term("root version present", "true", versioned.toString(), versioned)
        }
        at(1022, "CHECKPOINT_IDLE") { rule.runOnIdle {
            at(1023, "CHECKPOINT") { assertEquals(current, producer.document) }
            at(1024, "CHECKPOINT") { assertEquals(events, producer.publications) }
            exactCount(1025, "MOUNTS", 1) { producer.mounts }
            exactCount(1026, "DISPOSALS", 0) { producer.disposals }
        } }
        val snapshot = at(1028, "CHECKPOINT") { readRoot(storage) }
        at(1029, "CHECKPOINT") { assertEquals(want, snapshot.draft) }
        at(1030, "CHECKPOINT") { pinRoot(storage, requireNotNull(snapshot.version)) }
        if (expected.section == CollageSection.TILES) selection(expected.selectedPhoto)
        val undo = at(1032, "CHECKPOINT") { rule.onNodeWithContentDescription("Undo").assertIsDisplayed() }
        val redo = at(1033, "CHECKPOINT") { rule.onNodeWithContentDescription("Redo").assertIsDisplayed() }
        at(1034, "UNDO_STATE") { if (expected.history.undo.isEmpty()) undo.assertIsNotEnabled() else undo.assertIsEnabled() }
        at(1035, "REDO_STATE") { if (expected.history.redo.isEmpty()) redo.assertIsNotEnabled() else redo.assertIsEnabled() }
        return snapshot
    }

    private fun namedBytes(storage: Context, ref: NamedProjectRef, expected: CollageDocument): ByteArray {
        val key = Base64.getUrlEncoder().withoutPadding().encodeToString(ref.name.toByteArray(Charsets.UTF_8))
        val file = File(storage.filesDir, "gz_collages/$key.gzc")
        val sidecar = File(storage.filesDir, "named-project-identities/collage/$key.id")
        fun raw(): ByteArray {
            verify(storage.filesDir)
            verify(requireNotNull(sidecar.parentFile?.parentFile))
            var member = 0
            for (path in listOf(file, sidecar)) nested(1046, ++member) {
                exactDirectory(requireNotNull(path.parentFile), setOf(path))
                noSiblings(path)
                if (path !in pins) pin(path)
            }
            at(1051, "NAMED_MEMBER") { assertEquals(ref.id, bytes(sidecar, 64).toString(Charsets.UTF_8)) }
            return bytes(file).also { assertEquals(ref.version, sha(it)) }
        }
        // Inspect the actual generation and ID before any load that can perform recovery.
        val saved = nested(1055) { raw() }
        val json = JSONObject(saved.toString(Charsets.UTF_8))
        assertEquals(2, json.getInt("version"))
        assertEquals("SIDE_BY_SIDE", json.getString("template"))
        assertEquals("LANDSCAPE", json.getString("aspect"))
        val rows = json.getJSONArray("photos")
        assertEquals(3, rows.length())
        for (i in 0..2) nested(1062, i + 1) {
            val row = rows.getJSONObject(i)
            val item = expected.photos[i]
            at(1065, "NAMED_MEMBER") { assertEquals(item.id, row.getString("id")) }
            at(1066, "NAMED_MEMBER") { assertEquals(item.uri, row.getString("uri")) }
            val source = row.getJSONObject("sourceIdentity")
            val identity = requireNotNull(item.sourceIdentity)
            at(1069, "NAMED_MEMBER") { assertEquals(identity.sha256, source.getString("sha256")) }
            at(1070, "NAMED_MEMBER") { assertEquals(identity.bytes, source.getLong("bytes")) }
            at(1071, "NAMED_MEMBER") { assertEquals(128, source.getInt("width")) }
            at(1072, "NAMED_MEMBER") { assertEquals(216, source.getInt("height")) }
            val edits = row.getString("edits").lines()
            at(1074, "NAMED_MEMBER") { assertEquals("horizontalFlip=${i == 2}", edits.single { it.startsWith("horizontalFlip=") }) }
            at(1075, "NAMED_MEMBER") { assertEquals("verticalFlip=${i == 0}", edits.single { it.startsWith("verticalFlip=") }) }
        }
        nested(1077) { assertArrayEquals(saved, raw()) }
        active()
        at(1079, "NAMED_MEMBER") { assertEquals(NamedProject(ref, expected), CollageStore.loadNamed(storage, ref.name)) }
        nested(1080) { assertArrayEquals(saved, raw()) }
        return saved
    }

    private fun save(name: String, producer: Host): NamedProjectRef {
        at(1085, "SAVE") { option("Save project") }
        at(1086, "SAVE") { dialog("Save editable collage") }
        val field = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
        at(1088, "SAVE") { field.assertIsDisplayed().assertIsEnabled() }
        active()
        at(1090, "SAVE") { field.performTextReplacement(name) }
        at(1091, "SAVE") { field.assertTextContains(name, substring = false) }
        at(1092, "SAVE") { tap(dialogButton("Save")) }
        await("producer Save acknowledgment", line = 1093, operation = "SAVE") {
            pending("saved name")
            val project = producer.session.savedProject
            val named = project?.name == name
            if (!term("saved name", "same", if (named) "same" else if (project == null) "absent" else "different",
                    named)) return@await false
            pending("Save notice")
            if (!count("Save notice", rule.onAllNodesWithText("Collage project saved")
                    .fetchSemanticsNodes().size)) return@await false
            pending("Save enabled Options")
            count("Save enabled Options",
                rule.onAllNodes(hasTestTag("workspace-options") and isEnabled()).fetchSemanticsNodes().size)
        }
        return rule.runOnIdle {
            requireNotNull(producer.session.savedProject).also {
                assertEquals(ProjectKind.COLLAGE, it.kind)
                assertEquals(it.id, UUID.fromString(it.id).toString())
            }
        }
    }

    private fun finishHost(host: Host, publications: List<CollageDocument>, expectedSession: CollageWorkspaceSession) {
        tap(rule.onNodeWithContentDescription("Back"))
        await("Back acknowledged and previous composition disposed", line = 1116, operation = "BACK") {
            pending("Back idle")
            rule.runOnIdle {
                if (!count("Back callbacks", host.backs)) return@runOnIdle false
                if (!count("Back disposals", host.disposals)) return@runOnIdle false
                val detached = host.view == null
                term("Back view absent", "true", detached.toString(), detached)
            }
        }
        rule.onNodeWithContentDescription(PREVIEW).assertDoesNotExist()
        rule.onNodeWithTag("workspace-options").assertDoesNotExist()
        rule.runOnIdle {
            // Clean Back echoes the resolved work once before notifying the parent.
            assertEquals(publications + host.document, host.publications)
            assertEquals(expectedSession, host.session)
            assertEquals(expectedSession, host.acknowledgments.last())
            assertEquals(1, host.mounts)
        }
    }

    private fun export(
        storage: Context, picker: Destination, owner: String, output: File,
        sentinel: ByteArray, expected: CollageDocument, saved: ByteArray
    ): String {
        val journal = PendingExportJournal(storage.filesDir)
        assertNull(journal.read(ExportWorkspace.COLLAGE))
        assertArrayEquals(sentinel, bytes(output))
        option("Export image…")
        dialog("Export image")
        tap(rule.onNodeWithText("JPEG · JPG  ▾").performScrollTo())
        tap(rule.onNodeWithText("PNG · Lossless"))
        tap(dialogButton("Save PNG"))
        await("one held PNG create-document launch", line = 1148, operation = "PICKER") {
            pending("picker idle")
            val held = rule.runOnIdle { picker.code != null }
            term("picker code present", "true", held.toString(), held)
        }
        val picking = requireNotNull(journal.read(ExportWorkspace.COLLAGE))
        assertEquals(PendingExportPhase.PICKING, picking.phase)
        assertEquals(ExportWorkspace.COLLAGE, picking.workspace)
        assertEquals(owner, picking.nativeOwnerId)
        assertEquals("image/png", picking.mime)
        assertEquals("GZEditorPro_Collage.png", picking.filename)
        val recipe = requireNotNull(PendingImageRecipe.decode(picking.recipe))
        assertEquals(ImageExportFormat.PNG, recipe.settings.format)
        assertEquals(SocialPreset.ORIGINAL, recipe.settings.preset)
        assertNull(recipe.settings.customSize)
        assertArrayEquals(saved, recipe.payload.toByteArray(Charsets.UTF_8))
        assertEquals(expected, CollageStore.decode(recipe.payload))
        assertArrayEquals(sentinel, bytes(output))
        val dest = uri(output)
        assertFalse(expected.photos.any { it.uri == dest.toString() })
        rule.runOnIdle {
            verify(output)
            active()
            picker.deliver(dest)
        }
        await("verified destination and retired request", 45_000, line = 1173, operation = "DELIVERY") {
            pending("pending request")
            val request = journal.read(ExportWorkspace.COLLAGE)
            val diagnosticSize = output.length()
            val absent = request == null
            if (!term("pending request", "absent", if (absent) "absent" else
                    "present(phase=${request?.phase},diagnosticBytes=$diagnosticSize)", absent))
                return@await false
            pending("delivery length")
            val size = output.length()
            if (!term("delivery length", ">${sentinel.size}", size.toString(), size > sentinel.size))
                return@await false
            pending("delivery notice")
            if (!count("delivery notice", rule.onAllNodesWithText("Collage saved • 1600 × 900 • No watermark")
                    .fetchSemanticsNodes().size)) return@await false
            pending("delivery enabled Options")
            count("delivery enabled Options",
                rule.onAllNodes(hasTestTag("workspace-options") and isEnabled()).fetchSemanticsNodes().size)
        }
        assertEquals(1, picker.launches)
        assertTrue(picker.delivered)
        val stages = File(storage.filesDir, "pending-collage-stages")
        assertTrue(requireNotNull(stages.list()).isEmpty())
        assertNull(journal.read(ExportWorkspace.COLLAGE))
        val png = bytes(output)
        val provider = requireNotNull(storage.contentResolver.openInputStream(dest))
        provider.use {
            val copy = ByteArray(png.size)
            DataInputStream(it).readFully(copy)
            check(it.read() == -1)
            assertArrayEquals(png, copy)
        }
        verify(output)
        active()
        val info = BitmapFactory.Options()
        val decoded = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size, info))
        try {
            assertEquals("image/png", info.outMimeType)
            assertEquals(1600, decoded.width)
            assertEquals(900, decoded.height)
            checkRegions(afterPixels, decoded.width, decoded.height, false, decoded::getPixel)
        } finally {
            decoded.recycle()
        }
        val digest = sha(png)
        Log.i(LOG, "PNG owner=$owner request=${picking.id} bytes=${png.size} sha256=$digest")
        return digest
    }

    // The rule owns only the outer AndroidView. Its ambient jobs never stand in for the
    // editor. Each editor has a dedicated effect tree and an independent frame driver.
    private inner class Lifetime(val host: Host, val generation: Int) : IdlingResource {
        val firstAssignment = AtomicLong()
        val firstClear = AtomicReference<Clear?>()

        fun assign() {
            mounted.value = this
            firstAssignment.compareAndSet(0L, SystemClock.elapsedRealtimeNanos())
            published.compareAndSet(null, this)
            ownerTrace("ASSIGN", this)
        }

        fun clear(reason: String) {
            mounted.value = null
            firstClear.compareAndSet(null, Clear(reason, SystemClock.elapsedRealtimeNanos()))
            published.compareAndSet(this, null)
            ownerTrace("CLEAR", this)
        }

        fun checkChild() {
            val sample = guard("CHILD_READ", this, 1243) { mounted.value }
            try {
                check(sample === this)
            } catch (problem: Throwable) {
                note(problem, "CHILD", this, sample)
                throw problem
            }
            ownerTrace("CHILD", this, sample)
        }

        // A delayed registry callback from the producer must never be attributed to the adopter.
        val picker: Destination = Destination(this)
        private val parent = Job()
        private val context = AndroidUiDispatcher.Main + parent + CoroutineExceptionHandler { _, t -> note(t, line = 1256) }
        private val composer = Recomposer(context)
        private val runner = CoroutineScope(context).launch { composer.runRecomposeAndApplyChanges() }
        private var childView: ComposeView? = null
        private var effects: Job? = null
        private val previews = mutableSetOf<Job>()
        private var joined = false
        private var registered = false
        private var attempted = false
        override val isIdleNow: Boolean get() = guard(line = 1265) { !composer.hasPendingWork }

        init {
            parent.invokeOnCompletion { if (it != null && it !is CancellationException) note(it, line = 1268) }
        }

        fun register() = guard(line = 1271) {
            rule.registerIdlingResource(this)
            registered = true
        }

        fun attach(view: ComposeView) {
            check(childView == null)
            childView = view
            view.setParentCompositionContext(composer)
        }

        private fun contains(root: Job, job: Job, depth: Int = 0): Boolean =
            root === job || (depth < 12 && root.children.any { contains(it, job, depth + 1) })

        fun bind(scope: Job) = guard(line = 1285) {
            active()
            clauses(1287, "BIND", { c ->
                c.test("UNBOUND") { effects == null } &&
                c.test("ACTIVE") { scope.isActive } &&
                c.test("PARENT") { scope !== parent } &&
                c.test("RUNNER") { scope !== runner }
            }) { check(it) }
            // Identify this scope's own effect ancestor while it is live. Never
            // infer membership from a job count or from the surrounding rule.
            effects = at(1290, "EFFECTS") { parent.children.single { it !== runner && contains(it, scope) } }
        }

        fun rendering(job: Job): Unit = guard(line = 1293) {
            active()
            clauses(1295, "RENDER", { c ->
                c.test("ACTIVE") { job.isActive } &&
                c.test("EFFECTS") { job !== effects } &&
                c.test("DESCENDANT") { contains(requireNotNull(effects), job) }
            }) { check(it) }
            previews.add(job)
            Unit
        }

        fun live(rendered: Boolean) {
            active()
            rule.runOnIdle {
                val view = at(1303, "LIVE") { requireNotNull(host.view) }
                clauses(1304, "LIVE", { c ->
                    c.test("UNJOINED") { !joined } &&
                    c.test("PARENT") { parent.isActive } &&
                    c.test("RUNNER") { runner.isActive } &&
                    c.test("EFFECTS") { requireNotNull(effects).isActive }
                }) { check(it) }
                clauses(1305, "ATTACHED", { c ->
                    c.test("MOUNTS") { host.mounts == 1 } &&
                    c.test("DISPOSALS") { host.disposals == 0 } &&
                    c.test("ATTACHED") { view.isAttachedToWindow }
                }) { check(it) }
                clauses(1306, "SAME_WINDOW", { c ->
                    c.test("PARENT") { view.parent === childView } &&
                    c.test("TOKEN") { view.windowToken === childView?.windowToken }
                }) { check(it) }
                if (rendered) compare(1307, "RENDERED", { previews.isNotEmpty() }) { check(it) }
            }
            active()
        }

        fun drain(end: Long, finalDrain: Boolean = false) {
            if (attempted) return
            attempted = true
            ownerTrace("DRAIN_START", this)
            val done = CountDownLatch(1)
            val disposal = WaitSample("owner $generation disposal final=$finalDrain", end, 1331, "DISPOSAL")
            try {
                disposal.enter("POST")
                val posted = Handler(Looper.getMainLooper()).post {
                    try {
                        val sample = mounted.value
                        ownerTrace("DRAIN_SAMPLE", this, sample)
                        if (sample === this) clear(if (finalDrain) "FINAL_DRAIN" else "WORK_DRAIN")
                        at(1324, "DRAIN") { childView?.disposeComposition() }
                    } catch (t: Throwable) { note(t, "DRAIN_MAIN", this, line = 1325) }
                    finally { done.countDown() }
                }
                disposal.posted = posted
                disposal.enter(if (posted) "POST_BUDGET" else "POST_REFUSED")
                check(posted) { "disposal post expected=true actual=false" }
                val budget = remaining(end, boundary = disposal)
                disposal.enter("LATCH")
                disposal.begin("disposal latch")
                val returned = done.await(budget, TimeUnit.MILLISECONDS)
                disposal.enter("LATCH_RETURN")
                val released = disposal.finish(disposal.term("latch returned", "true", returned.toString(), returned))
                if (!released) disposal.checked(SystemClock.elapsedRealtime())
                check(released) {
                    "disposal timeout"
                }
                remaining(end, disposal)
            } catch (t: Throwable) {
                note(identified(disposal, t), "DRAIN_WAIT", this, line = 1339).addSuppressed(
                    AssertionError(disposal.describe(reached, SystemClock.elapsedRealtime())))
            }
            finally {
                try { composer.cancel() } catch (t: Throwable) { note(t, "DRAIN_COMPOSER", this, line = 1343) }
                try { parent.cancel() } catch (t: Throwable) { note(t, "DRAIN_PARENT", this, line = 1344) }
            }
            val joins = WaitSample("owner $generation editor join final=$finalDrain", end, 1352, "JOIN")
            try {
                runBlocking {
                    joins.enter("JOIN_BUDGET")
                    val budget = remaining(end, boundary = joins)
                    var step = "join block"
                    joins.enter("JOIN")
                    joins.begin(step)
                    val returned = withTimeoutOrNull(budget) {
                        step = "composer join"
                        joins.pending(step)
                        composer.join()
                        step = "runner join"
                        joins.pending(step)
                        runner.join()
                        step = "parent join"
                        joins.pending(step)
                        parent.join()
                        step = "join return"
                        joins.pending(step)
                        true
                    } == true
                    joins.enter("JOIN_RETURN")
                    val complete = joins.finish(joins.term("aggregate at $step", "true", returned.toString(), returned))
                    if (!complete) joins.checked(SystemClock.elapsedRealtime())
                    check(complete) {
                        "editor drain timed out"
                    }
                }
                joins.enter("BLOCK_RETURN")
                remaining(end, joins)
                joins.enter("LATCH_COUNT")
                val count = done.count
                at(1374, "DRAIN") { check(count == 0L) { "disposal latch after join expected=0 actual=$count" } }
                joined = true
                joins.enter("COMPLETION")
                at(1376, "DRAIN") { completed() }
                ownerTrace("JOINED", this)
            } catch (t: Throwable) {
                note(identified(joins, t), "DRAIN_JOIN", this, line = 1379).addSuppressed(
                    AssertionError(joins.describe(reached, SystemClock.elapsedRealtime())))
            }
            finally {
                if (registered) {
                    registered = false
                    try { rule.unregisterIdlingResource(this) } catch (t: Throwable) { note(t, "DRAIN_UNREGISTER", this, line = 1385) }
                }
            }
        }

        fun completed() {
            clauses(1391, "DRAIN", { c ->
                c.test("JOINED") { joined } &&
                c.test("PARENT") { parent.isCompleted } &&
                c.test("RUNNER") { runner.isCompleted } &&
                c.test("EFFECTS") { requireNotNull(effects).isCompleted }
            }) { check(it) }
            clauses(1392, "DRAIN", { c ->
                c.test("NO_CHILDREN") { parent.children.none() } &&
                c.test("PREVIEWS") { previews.isNotEmpty() } &&
                c.test("COMPLETED") { previews.all { it.isCompleted } }
            }) { check(it) }
            clauses(1393, "DRAIN", { c ->
                c.test("NO_COMPOSITION") { childView?.hasComposition == false } &&
                c.test("DISPOSALS") { host.disposals == 1 } &&
                c.test("MOUNTS") { host.mounts == 1 } &&
                c.test("NO_VIEW") { host.view == null }
            }) { check(it) }
        }
    }

    private val mounted = mutableStateOf<Lifetime?>(null)
    private val owners = mutableListOf<Lifetime>()

    private fun mount(host: Host): Lifetime {
        active()
        owners.forEach { it.completed() }
        val next = Lifetime(host, owners.size + 1)
        owners.add(next)
        next.register()
        rule.runOnIdle {
            active()
            check(mounted.value == null)
            next.assign()
        }
        return next
    }

    private fun joined(lifetime: Lifetime, storage: Context) {
        lifetime.drain(workEnd)
        active()
        exactDirectory(storage.cacheDir, emptySet())
        active()
    }

    private fun cleanup(base: File, root: File, expected: Map<File, String>, end: Long) {
        val files = expected.toMutableMap()
        val dirs = pins.filterValues { it.directory }.keys.filter { it != base }.toMutableSet()
        check(pins.keys == files.keys + dirs + base)
        clauses(1425, "ROOT", { c ->
            c.test("PARENT") { root.parentFile == base } &&
            c.test("PREFIX") { root.name.startsWith("placement-") } &&
            c.test("OWNED") { root in dirs }
        }) { check(it) }
        check((files.keys + dirs).all { it.toPath().startsWith(root.toPath()) })
        fun ready() {
            clauses(1428, "READY", { c ->
                c.test("OWNERS") { owners.size == 2 } &&
                c.test("UNMOUNTED") { mounted.value == null }
            }) { check(it) }
            owners.forEach { it.completed() }
            verify(base)
            active(end)
        }
        fun inventory() {
            ready()
            val entries = files.keys + dirs
            var directory = 0
            for (dir in dirs) nested(1436, ++directory) {
                exactDirectory(dir, entries.filter { it.parentFile == dir }.toSet())
            }
            var member = 0
            for ((file, hash) in files) nested(1437, ++member) {
                compare(1437, "INVENTORY", { sha(bytes(file)) == hash }) { check(it) }
            }
            ready()
        }
        // Tombstone, named recipe and identity precede output and both original dependencies.
        for (file in files.keys.toList() + dirs.sortedByDescending { it.path.length }) {
            inventory()
            if (file in files) check(sha(bytes(file)) == files.getValue(file))
            else exactDirectory(file, emptySet())
            ready()
            val pin = verify(file)
            active(end)
            Files.delete(file.toPath())
            clauses(1449, "REMOVAL", { c ->
                c.test("ABSENT") { Files.notExists(file.toPath(), NOFOLLOW_LINKS) } &&
                c.test("UNLINKED") { Os.fstat(pin.fd).st_nlink == 0L }
            }) { check(it) }
            files.remove(file)
            dirs.remove(file)
            active(end)
        }
        clauses(1454, "RETIRED", { c ->
            c.test("FILES") { files.isEmpty() } &&
            c.test("DIRECTORIES") { dirs.isEmpty() } &&
            c.test("ABSENT") { Files.notExists(root.toPath(), NOFOLLOW_LINKS) }
        }) { check(it) }
        ready()
    }

    @Test(timeout = 220_000L)
    fun nativeRightMovesOnlyTheSelectedPlacementThroughHistoryNamedReopenAndPng() {
        caller = Thread.currentThread()
        workEnd = SystemClock.elapsedRealtime() + 180_000L
        var primary: Throwable? = null
        var retirement: (() -> Unit)? = null
        var drainEnd = workEnd
        try {
            call(1466, "SETUP") { active() }
            val activity = call(1467, "SETUP") { rule.activity }
            val base = call(1468, "SETUP") { File(activity.filesDir.canonicalFile, "collage-package-sources-v1") }
            call(1469, "SETUP") { check(base.mkdir() || Files.isDirectory(base.toPath(), NOFOLLOW_LINKS)) }
            call(1470, "SETUP") { pin(base, directory = true) }
            call(1471, "SETUP") { active() }
            val folder = call(1472, "SETUP") { Files.createTempDirectory(base.toPath(), "placement-").toFile() }
            call(1473, "SETUP") { pin(folder, directory = true) }
            val work = call(1474, "SETUP") { PrivateStorage(activity, folder) }
            val anchor = call(1475, "SETUP") { original(folder, "anchor.png", independent) }
            val repeat = call(1476, "SETUP") { original(folder, "shared.png", shared) }
            val out = File(folder, "result.png")
            val sentinel = byteArrayOf(19, 47, 81, 103)
            call(1479, "SETUP") { active() }
            call(1480, "SETUP") { check(out.createNewFile()) }
            call(1481, "SETUP") { pin(out) }
            call(1482, "SETUP") { verify(out) }
            call(1483, "SETUP") { active() }
            call(1484, "SETUP") { out.writeBytes(sentinel) }
            call(1485, "SETUP") { exactCount(1485, "FILES", 3) { setOf(
                nested(1485, 1) { stamp(anchor.file) },
                nested(1485, 2) { stamp(repeat.file) },
                nested(1485, 3) { stamp(out) }
            ).size } }
            call(1486, "SETUP") { assertNotEquals(anchor.uri, repeat.uri) }
            call(1487, "SETUP") { assertNotEquals(anchor.identity, repeat.identity) }
            var fileNumber = 0
            val fileIds = call(1488, "SETUP") { listOf(anchor.file, repeat.file, out).associateWith { file ->
                nested(1488, ++fileNumber) { stamp(file) }
            } }
            val c = CollagePhoto(anchor.uri.toString(), id = UUID.randomUUID().toString(),
                sourceIdentity = anchor.identity)
            val a = CollagePhoto(repeat.uri.toString(), EditDocument(mirrored = true),
                UUID.randomUUID().toString(), repeat.identity)
            val b = CollagePhoto(repeat.uri.toString(), EditDocument(flipVertical = true),
                UUID.randomUUID().toString(), repeat.identity)
            call(1495, "SETUP") { exactCount(1495, "PLACEMENTS", 3) { setOf(c.id, a.id, b.id).size } }
            call(1496, "SETUP") { assertEquals(a.uri, b.uri) }
            call(1497, "SETUP") { assertEquals(a.sourceIdentity, b.sourceIdentity) }
            call(1498, "SETUP") { assertNotEquals(a.edits, b.edits) }
            val layout = CollageLayout(template = CollageTemplate.SIDE_BY_SIDE, aspect = CollageAspect.LANDSCAPE,
                gap = 0f, margin = 0f, cornerRadius = 0f, border = 0f, quality = CollageQuality.STANDARD)
            // A is the second occurrence. Looking up the first matching URI would incorrectly move B.
            val original = CollageDocument(listOf(b, a, c), layout)
            val moved = CollageDocument(listOf(b, c, a), layout)
            val seed = CollageWorkspaceSession(entryDocument = original, contentRevision = 7L,
                tileRevisions = mapOf(c.id to 1L, a.id to 2L, b.id to 3L))
            val producer = Host(original, seed)
            val name = "Right " + UUID.randomUUID().toString().take(8)
            call(1508, "SETUP") { assertTrue(CollageStore.names(work).isEmpty()) }
            call(1509, "SETUP") { assertNull(PendingExportJournal(work.filesDir).read(ExportWorkspace.COLLAGE)) }
            call(1510, "SETUP") { assertNull(readRoot(work).version) }
            call(1511, "SETUP") { preserved(anchor, repeat) }

            rule.setContent {
                mounted.value?.let { life ->
                    key(life) {
                        AndroidView(modifier = Modifier.fillMaxSize(), factory = { context ->
                            guard(line = 1517) {
                                ComposeView(context).apply {
                                    ownerTrace("FACTORY", life)
                                    life.attach(this)
                                    setContent {
                                        val host = life.host
                                        val view = LocalView.current
                                        val composition = rememberCoroutineScope()
                                        DisposableEffect(host) {
                                            life.checkChild()
                                            guard("BIND", life, 1527) {
                                                life.bind(requireNotNull(composition.coroutineContext[Job]))
                                                host.view = view
                                                host.mounts++
                                            }
                                            onDispose {
                                                guard("DISPOSE", life, 1533) {
                                                    clauses(1534, "CALLBACK_OWNER", { c ->
                                                        c.test("MOUNTS") { host.mounts == 1 } &&
                                                        c.test("DISPOSALS") { host.disposals == 0 } &&
                                                        c.test("VIEW") { host.view === view }
                                                    }) { check(it) }
                                                    host.disposals++
                                                    host.view = null
                                                    ownerTrace("DISPOSE", life)
                                                }
                                            }
                                        }
                                        CompositionLocalProvider(LocalContext provides work,
                                            LocalActivityResultRegistryOwner provides life.picker) {
                                            MaterialTheme {
                                                CollageWorkspaceScreenContent(
                                                    document = host.document, onDocument = {
                                                        callback(life, 1546) {
                                                            compare(1547, "CALLBACK_OWNER", { mounted.value === life }) { check(it) }
                                                            host.publications.add(it)
                                                            host.document = it
                                                        }
                                                    },
                                                    session = host.session, onSession = {
                                                        callback(life, 1553) {
                                                            compare(1554, "CALLBACK_OWNER", { mounted.value === life }) { check(it) }
                                                            host.acknowledgments.add(it)
                                                            host.session = it
                                                        }
                                                    },
                                                    onBack = {
                                                        callback(life, 1560) {
                                                            compare(1561, "CALLBACK_OWNER", { mounted.value === life }) { check(it) }
                                                            host.backs++
                                                            life.clear("BACK")
                                                        }
                                                    },
                                                    onSwitch = { callback(life, 1566) { error("unexpected workspace switch") } },
                                                    beforePreviewRender = {
                                                        callback(life, 1568) {
                                                            life.rendering(requireNotNull(currentCoroutineContext()[Job]))
                                                        }
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        })
                    }
                }
            }
            val jobs = call(1582, "MOUNT") { mount(producer) }
            call(1583, "CHECK") { checkpoint(work, producer, seed, original, emptyList(), "populated") }
            call(1584, "CHECK") { preview(beforePixels) }
            call(1585, "CHECK") { jobs.live(rendered = true) }
            call(1586, "CHECK") { chooseSecond() }
            val selected = seed.copy(section = CollageSection.TILES, selectedPhoto = 1)
            call(1588, "CHECK") { checkpoint(work, producer, selected, original, emptyList(), "Photo 2 selected") }
            call(1589, "ORIGINAL") { preserved(anchor, repeat) }

            // One enabled native action. Neither the expected order nor the stacks call production move/history.
            call(1592, "ENABLED") { compare(1592, "ACTIVATED", { nativeRight(producer, enabled = true) }) {
                assertTrue("native right activation refused", it)
            } }
            val right = selected.copy(selectedPhoto = 2, contentRevision = 8L,
                history = CollageHistory(undo = listOf(original)))
            val edge = call(1595, "CHECK") { checkpoint(work, producer, right, moved, listOf(moved), "right") }
            call(1596, "CHECK") { preview(afterPixels) }
            call(1597, "ORIGINAL") { preserved(anchor, repeat) }

            // A new Android node at the last slot. A handled return alone says nothing about mutation.
            val disabledResult = call(1600, "DISABLED") { nativeRight(producer, enabled = false) }
            call(1601, "CHECK") { assertEquals(edge, checkpoint(work, producer, right, moved, listOf(moved), "disabled attempt")) }
            call(1602, "CHECK") { preview(afterPixels) }
            call(1603, "ORIGINAL") { preserved(anchor, repeat) }
            call(1604, "CHECK") { tap(rule.onNodeWithContentDescription("Undo")) }
            val undo = selected.copy(contentRevision = 9L, history = CollageHistory(redo = listOf(moved)))
            call(1606, "CHECK") { checkpoint(work, producer, undo, original, listOf(moved, original), "Undo") }
            call(1607, "CHECK") { preview(beforePixels) }
            call(1608, "ORIGINAL") { preserved(anchor, repeat) }
            call(1609, "CHECK") { tap(rule.onNodeWithContentDescription("Redo")) }
            val redo = right.copy(contentRevision = 10L)
            val events = listOf(moved, original, moved)
            val redone = call(1612, "CHECK") { checkpoint(work, producer, redo, moved, events, "Redo") }
            call(1613, "CHECK") { preview(afterPixels) }
            call(1614, "ORIGINAL") { preserved(anchor, repeat) }
            call(1615, "CHECK") { assertTrue(producer.acknowledgments.isEmpty()) }
            Log.i(LOG, "COMMAND owner=${seed.documentId} selected=${a.id} sibling=${b.id} anchor=${c.id} " +
                "revision=7,8,8,9,10 disabledResult=$disabledResult root=${redone.version}")

            call(1619, "SAVE") { exactDirectory(File(work.filesDir, "gz_collages"), emptySet()) }
            call(1620, "SAVE") { exactDirectory(File(work.filesDir, "named-project-identities/collage"), emptySet()) }
            val ref = call(1621, "SAVE") { save(name, producer) }
            val frozen = call(1622, "SAVE") { namedBytes(work, ref, moved) }
            val saved = redo.copy(savedProject = ref, savedDocument = moved, savedHistory = redo.history)
            val finalRoot = call(1624, "SAVE") { checkpoint(work, producer, saved, moved, events, "Save") }
            call(1625, "SAVE") { assertEquals(listOf(saved), producer.acknowledgments) }
            call(1626, "ORIGINAL") { preserved(anchor, repeat) }
            call(1627, "SAVE") { exactCount(1627, "LAUNCHES", 0) { jobs.picker.launches } }
            call(1628, "SAVE") { finishHost(producer, events, saved) }
            call(1629, "SAVE") { joined(jobs, work) }
            call(1630, "SAVE") { exactCount(1630, "LAUNCHES", 0) { jobs.picker.launches } }
            call(1631, "SAVE") { assertEquals(listOf(saved, saved), producer.acknowledgments) }
            call(1632, "SAVE") { pinRoot(work, requireNotNull(finalRoot.version)) }
            call(1633, "SAVE") { assertEquals(finalRoot, readRoot(work)) }
            call(1634, "SAVE") { assertArrayEquals(frozen, namedBytes(work, ref, moved)) }
            // Retire only this isolated recovery generation. Named reopen must stand on its own.
            call(1636, "STORAGE") { jobs.completed() }
            var entryNumber = 0
            for ((dir, entry) in pins) {
                if (entry.directory && dir != base) {
                    entryNumber++
                    call(1639, "INVENTORY") {
                        nested(1639, entryNumber) { exactDirectory(dir, pins.keys.filter { it.parentFile == dir }.toSet()) }
                    }
                }
            }
            call(1642, "ORIGINAL") { preserved(anchor, repeat) }
            call(1643, "STORAGE") { assertArrayEquals(sentinel, bytes(out)) }
            call(1644, "STORAGE") { pinRoot(work, requireNotNull(finalRoot.version)) }
            call(1645, "RETIRE_CHECK") { active() }
            val retired = call(1646, "STORAGE") { requireNotNull(CollageRootRecoveryStore.discardOwned(work, seed.documentId,
                requireNotNull(finalRoot.version))) }
            call(1648, "STORAGE") { assertEquals(finalRoot, retired.previous) }
            call(1649, "STORAGE") { pinRoot(work, retired.version) }
            val emptyRoot = call(1650, "STORAGE") { readRoot(work) }
            call(1651, "STORAGE") { assertNull(emptyRoot.draft) }
            call(1652, "STORAGE") { assertEquals(retired.version, emptyRoot.version) }
            call(1653, "STORAGE") { assertArrayEquals(frozen, namedBytes(work, ref, moved)) }

            val blank = call(1655, "BLANK") { CollageWorkspaceSession() }
            val receiver = call(1656, "BLANK") { Host(CollageDocument(), blank) }
            call(1657, "BLANK_OWNER") {
                val previous = seed.documentId
                comparePrivate(1657, "BLANK_OWNER", "DIFFERENT", { blank.documentId }) { assertNotEquals(previous, it) }
            }
            val fresh = call(1658, "MOUNT") { mount(receiver) }
            call(1659, "BLANK_PICKER") {
                val previous = jobs.picker
                comparePrivate(1659, "BLANK_PICKER", "DISTINCT", { fresh.picker }) { assertNotSame(previous, it) }
            }
            val emptyText = "Use Options to add photos or open a saved project."
            call(1661, "BLANK") { await("independent blank receiver", line = 1661, operation = "BLANK") {
                pending("blank message")
                count("blank message", rule.onAllNodesWithText(emptyText).fetchSemanticsNodes().size)
            } }
            call(1665, "REOPEN") { rule.onNodeWithText(emptyText).assertIsDisplayed() }
            call(1666, "REOPEN") { rule.onNodeWithContentDescription(PREVIEW).assertDoesNotExist() }
            call(1667, "REOPEN") { rule.onNodeWithContentDescription("Undo").assertIsNotEnabled() }
            call(1668, "REOPEN") { rule.onNodeWithContentDescription("Redo").assertIsNotEnabled() }
            call(1669, "BLANK_IDLE") { rule.runOnIdle {
                comparePrivate(1670, "BLANK_SESSION", "SAME", { receiver.session }) { assertEquals(blank, it) }
                val empty = CollageDocument()
                comparePrivate(1671, "BLANK_DOCUMENT", "SAME", { receiver.document }) { assertEquals(empty, it) }
                clauses(1672, "BLANK_HISTORY", { c ->
                    c.test("PUBLICATIONS") { receiver.publications.isEmpty() } &&
                    c.test("ACKNOWLEDGMENTS") { receiver.acknowledgments.isEmpty() }
                }) { assertTrue(it) }
                exactCount(1673, "MOUNTS", 1) { receiver.mounts }
            } }
            call(1675, "BLANK_LIVE") { fresh.live(rendered = false) }
            call(1676, "STORAGE") { assertArrayEquals(frozen, namedBytes(work, ref, moved)) }
            call(1677, "REOPEN") { option("Open project…") }
            call(1678, "REOPEN") { dialog("Saved collages") }
            call(1679, "REOPEN") { dialogButton("Open").assertIsNotEnabled() }
            call(1680, "REOPEN") { tap(dialogButton(name).performScrollTo()) }
            call(1681, "REOPEN") { dialogButton(name).assertIsSelected() }
            call(1682, "STORAGE") { assertTrue(receiver.publications.isEmpty()) }
            call(1683, "STORAGE") { assertArrayEquals(frozen, namedBytes(work, ref, moved)) }
            call(1684, "REOPEN") { tap(dialogButton("Open")) }
            call(1685, "REOPEN") { await("fresh named adoption", line = 1685, operation = "REOPEN") {
                pending("recovered project")
                val project = receiver.session.savedProject
                val same = project == ref
                if (!term("recovered project", "same",
                        if (same) "same" else if (project == null) "absent" else "different", same))
                    return@await false
                pending("recovered document")
                val adopted = receiver.document == moved
                term("recovered document matches", "true", adopted.toString(), adopted)
            } }
            val newOwner = call(1696, "ADOPT_OWNER") { rule.runOnIdle { receiver.session.documentId } }
            call(1697, "ADOPT_OWNER") {
                exactCount(1697, "DISTINCT_OWNERS", 3) { setOf(seed.documentId, blank.documentId, newOwner).size }
            }
            val reopened = call(1698, "ADOPT_SESSION") { CollageWorkspaceSession(documentId = newOwner, entryDocument = moved,
                savedDocument = moved, savedProject = ref) }
            call(1700, "ADOPT_IDLE") { rule.runOnIdle {
                val publications = listOf(moved)
                comparePrivate(1701, "ADOPT_HISTORY", "SAME", { receiver.publications }) { assertEquals(publications, it) }
                val acknowledgments = listOf(reopened)
                comparePrivate(1702, "ADOPT_ACK", "SAME", { receiver.acknowledgments }) { assertEquals(acknowledgments, it) }
                comparePrivate(1703, "ADOPT_SESSION", "SAME", { receiver.session }) { assertEquals(reopened, it) }
                val order = listOf(b, c, a)
                comparePrivate(1704, "ADOPT_ORDER", "SAME", { receiver.document.photos }) { assertEquals(order, it) }
            } }
            call(1706, "REOPEN") { rule.onNodeWithContentDescription("Undo").assertIsNotEnabled() }
            call(1707, "REOPEN") { rule.onNodeWithContentDescription("Redo").assertIsNotEnabled() }
            call(1708, "REOPEN") { preview(afterPixels) }
            call(1709, "REOPEN") { fresh.live(rendered = true) }
            call(1710, "ADOPT_RAW") {
                comparePrivate(1710, "ADOPT_RAW", "SAME", { namedBytes(work, ref, moved) }) { assertArrayEquals(frozen, it) }
            }
            call(1711, "ORIGINAL") { preserved(anchor, repeat) }
            call(1712, "REOPEN") { tap(chip(SECTIONS, "Photos")) }
            call(1713, "REOPEN") { selection(0) }
            call(1714, "REOPEN") { tap(chip(PHOTOS, "Photo 3")) }
            call(1715, "REOPEN") { selection(2) }
            call(1716, "REOPEN") { chip(ACTIONS, RIGHT).assertIsNotEnabled() }
            call(1717, "ADOPT_PLACEMENT") {
                comparePrivate(1717, "ADOPT_PLACEMENT", "SAME", { receiver.document.photos[2] }) { assertEquals(a, it) }
            }
            val outputDigest = call(1718, "EXPORT") { export(work, fresh.picker, newOwner, out, sentinel, moved, frozen) }
            call(1719, "EXPORT") { assertEquals(moved, receiver.document) }
            call(1720, "EXPORT") { selection(2) }
            call(1721, "EXPORT") { finishHost(receiver, listOf(moved), reopened.copy(section = CollageSection.TILES, selectedPhoto = 2)) }
            call(1722, "EXPORT") { joined(fresh, work) }
            call(1723, "EXPORT") { exactCount(1723, "LAUNCHES", 0) { jobs.picker.launches } }
            call(1724, "EXPORT") { exactCount(1724, "LAUNCHES", 1) { fresh.picker.launches } }
            call(1725, "EXPORT") { assertTrue(fresh.picker.delivered) }
            call(1726, "EXPORT") { assertEquals(events + moved, producer.publications) }
            call(1727, "EXPORT") { assertEquals(moved, producer.document) }
            call(1728, "EXPORT") { assertEquals(saved, producer.session) }
            call(1729, "EXPORT") { assertEquals(listOf(saved, saved), producer.acknowledgments) }
            call(1730, "EXPORT") { exactCount(1730, "ACKS", 2) { receiver.acknowledgments.size } }
            call(1731, "EXPORT") { pinRoot(work, retired.version) }
            call(1732, "EXPORT") { assertEquals(emptyRoot, readRoot(work)) }
            call(1733, "EXPORT") { assertArrayEquals(frozen, namedBytes(work, ref, moved)) }
            call(1734, "EXPORT") { preserved(anchor, repeat) }
            call(1735, "EXPORT") { assertNull(PendingExportJournal(work.filesDir).read(ExportWorkspace.COLLAGE)) }
            val key = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8))
            call(1737, "ORIGINAL") {
                var stampNumber = 0
                fileIds.forEach { (file, id) ->
                    stampNumber++
                    nested(1737, stampNumber) {
                        comparePrivate(1737, "FILE_STAMP", "SAME", { stamp(file) }) { assertEquals(id, it) }
                    }
                }
            }
            val owned = linkedMapOf(
                rootFile(work) to retired.version,
                File(work.filesDir, "gz_collages/$key.gzc") to ref.version,
                File(work.filesDir, "named-project-identities/collage/$key.id") to sha(ref.id.toByteArray()),
                out to outputDigest, anchor.file to anchor.identity.sha256, repeat.file to repeat.identity.sha256
            )
            Log.i(LOG, "ROUND_TRIP producer=${seed.documentId} blank=${blank.documentId} " +
                "opened=$newOwner id=${ref.id} version=${ref.version} output=${owned[out]}")
            retirement = { cleanup(base, folder, owned, drainEnd) }
            call(1747, "FINAL_CHECK") { active() }
        } catch (problem: Throwable) {
            primary = note(problem, "CALLER", line = 1749)
            throw requireNotNull(primary)
        } finally {
            drainEnd = min(workEnd, SystemClock.elapsedRealtime()) + 30_000L
            try {
                for (owner in owners) {
                    try { owner.drain(drainEnd, finalDrain = true) } catch (problem: Throwable) { note(problem, "DRAIN", owner, line = 1755) }
                }
                nested(1757) { active(workEnd) }
                nested(1758) { active(drainEnd) }
                nested(1759) { requireNotNull(retirement).invoke() }
            } catch (problem: Throwable) { note(problem, "TEARDOWN", line = 1760) }
            finally {
                for (fd in descriptors.asReversed()) {
                    try { Os.close(fd) } catch (problem: Throwable) { note(problem, "CLOSE", line = 1763) }
                }
            }
            if (primary == null) {
                try { nested(1766) { active(drainEnd) } } catch (problem: Throwable) {
                    if (failure.get() == null) note(problem, "FINAL", line = 1766)
                    throw problem
                }
            }
        }
    }
}
