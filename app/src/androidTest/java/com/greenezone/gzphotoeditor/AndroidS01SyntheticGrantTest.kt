package com.greenezone.gzphotoeditor

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.os.UserHandle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditHistory
import com.greenezone.gzphotoeditor.editor.NativeWorkFailure
import com.greenezone.gzphotoeditor.editor.NativeWorkMode
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.NativeWorkState
import com.greenezone.gzphotoeditor.editor.NativeWorkStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidS01SyntheticGrantTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val automation get() = instrumentation.uiAutomation
    private val source = S01SyntheticDocument
    private val exposure = hasContentDescription("Adjust Exposure", substring = false) and isEnabled()

    @Test
    fun revokedStockGrantRestoresSameRegularDraftFromExactDocument() {
        val appUid = Process.myUid()
        val providerUid = instrumentation.context.applicationInfo.uid
        check(target.packageName == source.APP_PACKAGE && target.applicationInfo.uid == appUid)
        check(instrumentation.context.packageName == source.TEST_PACKAGE && providerUid != appUid)
        check(UserHandle.getUserHandleForUid(providerUid) == Process.myUserHandle())
        check(!hasPersistedRead()) { "S01 entered with a persisted grant for its synthetic document" }
        requireAndroidDenial("before the initial picker")

        val storage = IsolatedStorage(target)
        val store = NativeWorkStore(storage.contextFor(target))
        val retained = firstHost(store, storage)
        val parked = runBlocking {
            val before = required(store.recover())
            val active = requireNotNull(before.active)
            check(required(store.load(active.ref)).state == retained)
            val lease = required(store.prepare(retained))
            try {
                required(store.acknowledge(before.revision, active = null,
                    displaced = lease, route = NativeWorkMode.REGULAR))
            } finally {
                store.release(lease)
            }
        }
        check(parked.active == null && parked.drafts.single().ref.id == retained.id)
        val draft = parked.drafts.single().ref
        check(hasPersistedRead()) { "No persisted stock grant remained after the initial Activity closed" }
        verifyInstalledProvider(providerUid)
        val beforeRevoke = readOriginal()
        verifyOriginal(beforeRevoke)
        val revoked = providerControl(source.REVOKE, appUid, providerUid)
        check(revoked.getInt("length", -1) == source.BYTES && revoked.getString("digest") == source.SHA256)
        check(auditedOpens(revoked).any { it.completedWithin(beforeRevoke.started..beforeRevoke.ended) }) {
            "Provider did not observe the fresh pre-revoke open from the app UID"
        }
        check(!hasPersistedRead()) { "Persisted grant survived exact provider revocation" }
        val denied = requireAndroidDenial("after revocation")

        val publication = AtomicReference<PublicationSamples>(PublicationSamples())
        val recovering = mount(storage) {
            val sampledAt = SystemClock.elapsedRealtimeNanos()
            publication.updateAndGet { it.record(sampledAt) }
        }
        try {
            tap(exact("Options"))
            tap(exact("Open project…"))
            tap(exact("Photo working draft"), reveal = true)
            val recovery = isDialog() and hasAnyDescendant(exact("Working draft needs its original"))
            awaitNode(recovery, "open of the retained draft did not reach its missing-original dialog")
            check(runBlocking { required(store.recover()) } == parked)
            check(runBlocking { required(store.load(draft)).state } == retained)
            check(!hasPersistedRead()) { "The failed draft open reintroduced a read grant" }

            tap(exact("Choose exact original") and hasAnyAncestor(recovery))
            val selectedAt = pickSyntheticDocument("draft recovery")
            awaitStage("the exact recovered Regular owner became durable and mounted") {
                val state = activeState(store)
                when {
                    state == null -> "no acknowledged active work"
                    state.id != retained.id -> "the active work ID differs from the retained draft"
                    state.regular?.uri != source.uri -> "the active source URI differs from the original"
                    state.regular?.history != retained.regular?.history -> "the acknowledged history differs"
                    state != retained -> "the remaining acknowledged Regular state differs"
                    !displayed(exposure) -> "the mounted Exposure control is missing, ambiguous or disabled"
                    !displayed(exact("+1.00")) -> "the mounted value is missing or differs from +1.00"
                    !displayed(hasContentDescription("Undo", substring = false) and isEnabled()) ->
                        "the mounted Undo action is missing, ambiguous or disabled"
                    compose.onAllNodes(recovery).fetchSemanticsNodes().isNotEmpty() ->
                        "the original recovery dialog is still attached"
                    else -> null
                }
            }
            check(runBlocking { required(store.recover()) }.drafts.isEmpty())
            check(hasPersistedRead()) { "Real reselection did not renew the persisted read grant" }
            val opens = auditedOpens(providerControl(source.READ_AUDIT, appUid, providerUid))
            val preceding = auditedOpens(revoked)
            check(opens.take(preceding.size) == preceding) { "Provider audit lost its pre-revocation events" }
            check(opens.none { it.overlaps(denied) }) {
                "A denied fresh open reached the provider from the app UID"
            }
            val recoveryWindow = publication.get().afterSelection(selectedAt)
            check(opens.drop(preceding.size).any { it.completedWithin(recoveryWindow) }) {
                "Provider did not issue a successful target-UID open after selection and before publication"
            }
            // This separate read proves effective access and bytes. Its open cannot enter the earlier audit.
            verifyOriginal(readOriginal())
            check(activeState(store) == retained)
        } catch (first: Throwable) {
            try {
                closeHost(recovering)
            } catch (cleanup: Throwable) {
                first.addSuppressed(cleanup)
            }
            throw first
        }
        closeHost(recovering)
        // The exclusive guest retires its test-only provider, grant and files.
    }

    private fun firstHost(store: NativeWorkStore, storage: IsolatedStorage): NativeWorkState {
        val host = mount(storage)
        val result: NativeWorkState
        try {
            tap(exact("Options"))
            tap(exact("Open 16-bit TIFF…"), reveal = true)
            pickSyntheticDocument("initial TIFF open")
            val initial = awaitActive(store, "settled initial TIFF owner") { state ->
                val regular = state.regular
                when {
                    regular == null -> "the acknowledged state has no Regular owner"
                    regular.uri != source.uri -> "the source URI differs from the selected synthetic document"
                    regular.precisionFormat != RegularPrecisionFormat.TIFF16 -> "the source format differs from TIFF16"
                    regular.precision?.sha256 != source.SHA256 -> "the acknowledged source digest differs"
                    else -> null
                }
            }
            val initialRegular = requireNotNull(initial.regular)
            check(initialRegular.document == EditDocument() && initialRegular.history == EditHistory())
            check(hasPersistedRead()) { "The initial OpenDocument result was not persisted" }
            verifyOriginal(readOriginal())

            compose.onNodeWithTag("photo-tools").performScrollToNode(exact("Light"))
            tap(exact("Light"))
            awaitNode(exposure, "initial Regular Exposure")
            compose.onNode(exposure).assertIsDisplayed().performSemanticsAction(SemanticsActions.SetProgress) {
                check(it(1f)) { "Regular rejected the initial Exposure edit" }
            }
            awaitNode(exact("+1.00"), "visible +1 EV")
            val expectedEdit = initialRegular.document.copy(grade = initialRegular.document.grade.copy(exposure = 1f))
            result = awaitActive(store, "acknowledged same-owner edit/history and viewport") { state ->
                val regular = state.regular
                when {
                    regular == null -> "the acknowledged state has no Regular owner"
                    state.id != initial.id -> "the active work ID differs from the opened work"
                    regular.ownerId != initialRegular.ownerId -> "the Regular owner differs from the opened owner"
                    regular.sourceId != initialRegular.sourceId -> "the active source ID changed"
                    regular.uri != source.uri -> "the active source URI changed"
                    regular.document != expectedEdit -> "the acknowledged edit differs from +1 EV"
                    regular.viewport?.tool != "LIGHT" -> "the acknowledged tool is not Light"
                    regular.history != EditHistory(undo = listOf(initialRegular.document)) ->
                        "the acknowledged history differs from its single neutral predecessor"
                    else -> null
                }
            }
        } catch (first: Throwable) {
            try {
                closeHost(host)
            } catch (cleanup: Throwable) {
                first.addSuppressed(cleanup)
            }
            throw first
        }
        closeHost(host)
        return result
    }

    private fun mount(
        storage: IsolatedStorage,
        beforePublication: suspend () -> Unit = {}
    ): ActivityScenario<ComponentActivity> {
        val host = ActivityScenario.launch(ComponentActivity::class.java)
        try {
            host.onActivity { activity ->
                val local = storage.contextFor(activity)
                activity.setContent {
                    CompositionLocalProvider(LocalContext provides local) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            PhotoEditorScreen(
                                recoverStandaloneRegular = true,
                                beforeNativeOpenPublication = beforePublication
                            )
                        }
                    }
                }
            }
            awaitNode(exact("Options"), "the real Regular Activity's Options")
        } catch (first: Throwable) {
            try {
                closeHost(host)
            } catch (cleanup: Throwable) {
                first.addSuppressed(cleanup)
            }
            throw first
        }
        return host
    }

    private fun closeHost(host: ActivityScenario<ComponentActivity>) {
        host.close()
        assertEquals(Lifecycle.State.DESTROYED, host.state)
    }

    private fun awaitActive(
        store: NativeWorkStore, stage: String, refusal: (NativeWorkState) -> String?
    ): NativeWorkState {
        var accepted: NativeWorkState? = null
        awaitStage(stage) {
            val state = activeState(store) ?: return@awaitStage "no acknowledged active work"
            val reason = refusal(state)
            if (reason == null) accepted = state
            reason
        }
        return requireNotNull(accepted)
    }

    private fun awaitStage(stage: String, sample: () -> String?) {
        awaitAdmission(TimedAdmission(stage), sample)
    }

    private fun awaitAdmission(admission: TimedAdmission, sample: () -> String?) {
        try {
            compose.waitUntil(admission.stage, CHECK_MS) { admission.sample(sample) == null }
        } catch (expiry: ComposeTimeoutException) {
            throw AssertionError(admission.message("wait expired"), expiry)
        }
    }

    private fun activeState(store: NativeWorkStore): NativeWorkState? = runBlocking {
        val ref = required(store.recover()).active?.ref ?: return@runBlocking null
        when (val loaded = store.load(ref)) {
            is NativeWorkResult.Ok -> loaded.value.state
            is NativeWorkResult.Failed -> {
                check(loaded.reason == NativeWorkFailure.STALE) { "Active catalog read failed: ${loaded.reason}" }
                null
            }
        }
    }

    private fun <T> required(result: NativeWorkResult<T>): T = when (result) {
        is NativeWorkResult.Ok -> result.value
        is NativeWorkResult.Failed -> error("Isolated S01 native operation failed: ${result.reason}")
    }

    private fun hasPersistedRead(): Boolean = target.contentResolver.persistedUriPermissions.any {
        it.uri == source.uri && it.isReadPermission
    }

    private data class Read(val started: Long, val ended: Long, val bytes: ByteArray)

    private fun readOriginal(): Read {
        val started = SystemClock.elapsedRealtimeNanos()
        val bytes = requireNotNull(target.contentResolver.openInputStream(source.uri)).use {
            it.readBytes()
        }
        return Read(started, SystemClock.elapsedRealtimeNanos(), bytes)
    }

    private fun verifyOriginal(read: Read) {
        assertEquals(source.BYTES, read.bytes.size)
        assertEquals(source.SHA256, source.digest(read.bytes))
    }

    private fun requireAndroidDenial(stage: String): LongRange {
        val started = SystemClock.elapsedRealtimeNanos()
        val descriptor = try {
            target.contentResolver.openFileDescriptor(source.uri, "r")
        } catch (_: SecurityException) {
            return started..SystemClock.elapsedRealtimeNanos()
        }
        descriptor.use {
            error("$stage: fresh target open returned instead of throwing SecurityException")
        }
    }

    private fun providerControl(operation: String, appUid: Int, providerUid: Int): Bundle {
        val result = requireNotNull(target.contentResolver.call(source.uri, operation, source.ID, null))
        check(result.getString("uri") == source.uri.toString())
        check(result.getInt("callerUid", -1) == appUid && result.getInt("providerUid", -1) == providerUid)
        check(result.getString("providerPackage") == source.TEST_PACKAGE)
        return result
    }

    private fun verifyInstalledProvider(expectedUid: Int) {
        val provider = checkNotNull(target.packageManager.resolveContentProvider(source.AUTHORITY, 0)) {
            "The granted synthetic authority did not resolve from the stock app"
        }
        check(provider.authority == source.AUTHORITY && provider.packageName == source.TEST_PACKAGE &&
            provider.name == S01SyntheticDocumentsProvider::class.java.name &&
            provider.applicationInfo.uid == expectedUid && expectedUid != Process.myUid()) {
            "The granted synthetic authority did not belong to the exact separate instrumentation package and UID"
        }
        check(provider.exported && provider.grantUriPermissions &&
            provider.readPermission == "android.permission.MANAGE_DOCUMENTS" &&
            provider.writePermission == "android.permission.MANAGE_DOCUMENTS") {
            "The installed synthetic provider did not retain its DocumentsUI permission boundary"
        }
    }

    private fun auditedOpens(result: Bundle): List<S01TargetOpen> {
        val started = requireNotNull(result.getLongArray("appOpenStarted"))
        val issued = requireNotNull(result.getLongArray("appOpenIssued"))
        check(started.size == issued.size) { "Provider returned an incomplete open event" }
        return started.indices.map { S01TargetOpen(started[it], issued[it]) }
    }

    private data class PublicationSamples(val first: Long? = null, val count: Int = 0) {
        fun record(at: Long) = PublicationSamples(first ?: at, count + 1)

        fun afterSelection(selectedAt: Long): LongRange {
            check(count == 1) { "Expected one recovery publication callback, observed $count" }
            val beforePublication = requireNotNull(first)
            check(selectedAt < beforePublication) { "Publication callback did not follow the document selection" }
            return (selectedAt + 1)..(beforePublication - 1)
        }
    }

    private class SampleRefusals {
        private var counted = 0
        private var first: String? = null
        private var latest: String? = null

        fun record(reason: String?) {
            counted++
            if (reason != null) {
                if (first == null) first = reason
                latest = reason
            }
        }

        fun firstRefusal(): String? = first

        fun summary(): String =
            "samples=$counted; first refusal=${first ?: "none"}; latest refusal=${latest ?: "none"}"

        fun message(stage: String, outcome: String): String = "$stage: $outcome; ${summary()}"
    }

    private class TimedAdmission(
        val stage: String,
        private val now: () -> Long = SystemClock::elapsedRealtimeNanos
    ) {
        private val cutoff = now() + CHECK_MS * 1_000_000L
        private val refusals = SampleRefusals()

        fun sample(query: () -> String?): String? {
            requireBeforeCutoff("cutoff before sample")
            val reason = query()
            refusals.record(reason)
            val late = if (reason == null) "matching sample finished at or after cutoff"
                else "refusing sample finished at or after cutoff"
            requireBeforeCutoff(late)
            return reason
        }

        fun action(label: String, dispatch: () -> Unit) {
            requireBeforeCutoff("cutoff before $label")
            dispatch()
            requireBeforeCutoff("$label returned at or after cutoff")
        }

        fun message(outcome: String): String = refusals.message(stage, outcome)

        private fun requireBeforeCutoff(outcome: String) {
            if (now() >= cutoff) throw AssertionError(message(outcome))
        }
    }

    private fun exact(label: String): SemanticsMatcher = hasText(label, substring = false)

    private fun displayed(matcher: SemanticsMatcher): Boolean =
        compose.onAllNodes(matcher).fetchSemanticsNodes().size == 1 && compose.onNode(matcher).isDisplayed()

    private fun awaitNode(matcher: SemanticsMatcher, stage: String) {
        awaitStage(stage) { nodeRefusal(matcher) }
    }

    private fun tap(matcher: SemanticsMatcher, reveal: Boolean = false) {
        val admission = TimedAdmission("Regular action $matcher")
        var needsReveal = false
        awaitAdmission(admission) {
            val refusal = actionRefusal(matcher)
            needsReveal = refusal == OFFSCREEN && reveal
            if (needsReveal) null else refusal
        }
        val node = compose.onNode(matcher)
        if (needsReveal) admission.action("the existing reveal") { node.performScrollTo() }
        val finalRefusal = admission.sample { actionRefusal(matcher) }
        if (finalRefusal != null) throw AssertionError(admission.message(finalRefusal))
        admission.action("the one Regular click") { node.performClick() }
    }

    private fun nodeRefusal(matcher: SemanticsMatcher): String? {
        val count = compose.onAllNodes(matcher).fetchSemanticsNodes().size
        if (count != 1) return "expected one node, observed $count"
        return if (compose.onNode(matcher).isDisplayed()) null else OFFSCREEN
    }

    private fun actionRefusal(matcher: SemanticsMatcher): String? {
        val candidates = compose.onAllNodes(matcher).fetchSemanticsNodes()
        if (candidates.size != 1) return "expected one action before checking enablement, observed ${candidates.size}"
        val config = candidates.single().config
        if (config.contains(SemanticsProperties.Disabled)) return "the unique action is disabled"
        if (!config.contains(SemanticsActions.OnClick)) return "the unique node has no click action"
        return if (compose.onNode(matcher).isDisplayed()) null else OFFSCREEN
    }

    private data class PickerClick(val label: String, val invokedAt: Long)

    private class PickerVisit(private val name: String) {
        private var firstEarlier: String? = null

        fun record(step: String, reason: String) {
            if (firstEarlier == null) firstEarlier = "$step: ${reason.substringBefore(';')}"
        }

        fun failure(step: String, reason: String): String {
            val current = "$step: ${reason.substringBefore(';')}"
            val details = reason.substringAfter("; ", "")
            return buildString {
                append("$name/$current")
                firstEarlier?.takeIf { it != current }?.let { append("; earlier $it") }
                if (details.isNotEmpty()) append("; $details")
            }
        }
    }

    private fun pickSyntheticDocument(stage: String): Long {
        val originalFlags = automation.serviceInfo.flags
        var firstFailure: Throwable? = null
        try {
            automation.serviceInfo = automation.serviceInfo.apply {
                flags = originalFlags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
            val cutoff = SystemClock.elapsedRealtime() + CHECK_MS
            val visit = PickerVisit(stage)
            val first = clickPicker(visit, "drawer/entry", cutoff, listOf(source.NAME, source.ROOT_TITLE, "Show roots"))
            val document = when (first.label) {
                source.NAME -> first
                source.ROOT_TITLE -> clickPicker(visit, "exact document", cutoff, listOf(source.NAME))
                "Show roots" -> {
                    clickPicker(visit, "exact provider root", cutoff, listOf(source.ROOT_TITLE))
                    clickPicker(visit, "exact document", cutoff, listOf(source.NAME))
                }
                else -> error(visit.failure("drawer/entry", "stock picker activated an unexpected target"))
            }
            check(document.label == source.NAME) {
                visit.failure("exact document", "stock picker did not activate the exact document")
            }
            return document.invokedAt
        } catch (failure: Throwable) {
            firstFailure = failure
            throw failure
        } finally {
            try {
                automation.serviceInfo = automation.serviceInfo.apply { flags = originalFlags }
            } catch (restoreFailure: Throwable) {
                val original = firstFailure ?: throw restoreFailure
                if (original !== restoreFailure) original.addSuppressed(restoreFailure)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun clickPicker(visit: PickerVisit, step: String, cutoff: Long, labels: List<String>): PickerClick {
        val refusals = SampleRefusals()
        val failure: (String) -> String = { visit.failure(step, it) }
        fun cutoffMessage(outcome: String): String {
            val first = refusals.firstRefusal()?.let { "$it; " }.orEmpty()
            return failure("$first$outcome; ${refusals.summary()}")
        }
        while (SystemClock.elapsedRealtime() < cutoff) {
            // Both result launchers start from a Compose effect after the initiating click.
            compose.mainClock.advanceTimeByFrame()
            if (SystemClock.elapsedRealtime() >= cutoff) {
                error(cutoffMessage("Compose frame finished at or after picker cutoff"))
            }
            var reason: String
            val windows = automation.windows
            try {
                val observed = samplePickerWindows(windows)
                val window = observed.window
                val root = window?.root
                reason = when {
                    window == null -> "initial application has no unique active focused window; $observed"
                    root == null -> "initial focused application has no accessible root; $observed"
                    else -> "initial focused root is not stock DocumentsUI; $observed"
                }
                if (window != null && root != null) {
                    val packageName = root.packageName?.toString()
                    try {
                        if (packageName in STOCK_PICKERS) {
                            val pkg = requireNotNull(packageName)
                            val clicked = tryPickerAction(root, window.id, pkg, labels, cutoff, failure) {
                                reason = "$it; initial $observed"
                            }
                            if (clicked != null) return clicked
                        }
                    } finally {
                        root.recycle()
                    }
                }
            } finally {
                windows.forEach(AccessibilityWindowInfo::recycle)
            }
            refusals.record(reason)
            visit.record(step, reason)
            val left = cutoff - SystemClock.elapsedRealtime()
            if (left <= 0) error(cutoffMessage("accessibility observation reached picker cutoff"))
            SystemClock.sleep(minOf(left, 40L))
        }
        error(cutoffMessage("picker cutoff"))
    }

    private class PickerWindows(
        val window: AccessibilityWindowInfo?,
        private val active: Int,
        private val focused: Int,
        private val activeFocused: Int
    ) {
        override fun toString() = "app windows active=$active focused=$focused activeFocused=$activeFocused"
    }

    private fun samplePickerWindows(windows: List<AccessibilityWindowInfo>): PickerWindows {
        var active = 0
        var focused = 0
        var activeFocused = 0
        var selected: AccessibilityWindowInfo? = null
        for (window in windows) {
            if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val isActive = window.isActive
            val isFocused = window.isFocused
            if (isActive) active++
            if (isFocused) focused++
            if (isActive && isFocused) {
                activeFocused++
                selected = window
            }
        }
        return PickerWindows(selected.takeIf { activeFocused == 1 }, active, focused, activeFocused)
    }

    @Suppress("DEPRECATION")
    private class PickerTarget(
        val label: String,
        val marked: AccessibilityNodeInfo,
        val action: AccessibilityNodeInfo,
        val counts: String
    ) : AutoCloseable {
        override fun close() {
            marked.recycle()
            action.recycle()
        }
    }

    @Suppress("DEPRECATION")
    private fun tryPickerAction(
        root: AccessibilityNodeInfo, windowId: Int, pkg: String, labels: List<String>, cutoff: Long,
        failure: (String) -> String, refuse: (String) -> Unit
    ): PickerClick? {
        val expected = resolvePickerTarget(root, windowId, pkg, labels, failure) { refuse("initial target: $it") }
            ?: return null
        return expected.use {
            val windows = automation.windows
            try {
                val observed = samplePickerWindows(windows)
                val window = observed.window
                if (window == null) {
                    refuse("second sample has no unique active focused application; $observed; " + expected.counts)
                    return null
                }
                if (window.id != windowId) {
                    refuse("second focused window changed; $observed; " + expected.counts)
                    return null
                }
                val front = window.root
                if (front == null) {
                    refuse("second focused window has no accessible root; $observed; " + expected.counts)
                    return null
                }
                try {
                    if (front.windowId != windowId) {
                        refuse("second root window ID changed; $observed; " + expected.counts)
                        return null
                    }
                    if (front.packageName?.toString() != pkg) {
                        refuse("second root package changed; $observed; " + expected.counts)
                        return null
                    }
                    val secondFailure: (String) -> String = { failure("second target: $it; $observed") }
                    val live = resolvePickerTarget(front, windowId, pkg, listOf(expected.label), secondFailure) {
                        error(secondFailure(it))
                    } ?: error(secondFailure("no result"))
                    live.use {
                        check(live.marked == expected.marked) {
                            failure("second target node changed; $observed; " + live.counts)
                        }
                        check(live.action == expected.action) {
                            failure("second ACTION_CLICK owner changed; $observed; " + live.counts)
                        }
                        // The last ancestry traversal can outlast the focus sample that admitted it.
                        requireFinalPickerFocus(front, windowId, pkg, "$observed; " + live.counts, failure)
                        val invokedAt = SystemClock.elapsedRealtimeNanos()
                        check(invokedAt / 1_000_000L < cutoff) {
                            failure("target and focus matched after cutoff")
                        }
                        check(live.action.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                            failure("stock DocumentsUI refused ACTION_CLICK")
                        }
                        check(SystemClock.elapsedRealtime() < cutoff) {
                            failure("stock DocumentsUI returned action acceptance after cutoff")
                        }
                        PickerClick(live.label, invokedAt)
                    }
                } finally {
                    front.recycle()
                }
            } finally {
                windows.forEach(AccessibilityWindowInfo::recycle)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun requireFinalPickerFocus(
        matchingRoot: AccessibilityNodeInfo, windowId: Int, pkg: String, priorCounts: String,
        failure: (String) -> String
    ) {
        // Resolve the root before the final focus sample: an attached old root can
        // still return from a lookup that overlaps a window focus change.
        val root = automation.rootInActiveWindow
        try {
            checkNotNull(root) { failure("final active root is missing; second $priorCounts") }
            check(root == matchingRoot) { failure("final active root identity changed; second $priorCounts") }
            check(root.windowId == windowId) { failure("final active root window ID changed; second $priorCounts") }
            check(root.packageName?.toString() == pkg) {
                failure("final active root package changed; second $priorCounts")
            }
        } finally {
            root?.recycle()
        }
        val windows = automation.windows
        try {
            val observed = samplePickerWindows(windows)
            val focused = checkNotNull(observed.window) {
                failure("final sample has no unique active focused application; $observed; second $priorCounts")
            }
            check(focused.id == windowId) {
                failure("final focused window changed; $observed; second $priorCounts")
            }
        } finally {
            windows.forEach(AccessibilityWindowInfo::recycle)
        }
    }

    @Suppress("DEPRECATION")
    private fun resolvePickerTarget(
        root: AccessibilityNodeInfo, windowId: Int, pkg: String, labels: List<String>,
        failure: (String) -> String, refuse: (String) -> Unit
    ): PickerTarget? {
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        fun collect(current: AccessibilityNodeInfo) {
            for (index in 0 until current.childCount) {
                val child = current.getChild(index) ?: continue
                nodes.add(child)
                collect(child)
            }
        }
        try {
            collect(root)
            val absent = mutableListOf<String>()
            for ((index, label) in labels.withIndex()) {
                var exact = 0
                var owned = 0
                val matches = nodes.filter { node ->
                    if (node.text?.toString() != label && node.contentDescription?.toString() != label) {
                        return@filter false
                    }
                    exact++
                    if (node.packageName?.toString() != pkg || node.windowId != windowId) return@filter false
                    owned++
                    node.isVisibleToUser
                }
                val counts = "target ${index + 1} exact=$exact owned=$owned visible=${matches.size}"
                if (matches.isEmpty()) {
                    val reason = when {
                        exact == 0 -> "exact label missing"
                        owned == 0 -> "exact label outside the owned package or window"
                        else -> "exact owned label hidden"
                    }
                    absent.add("$reason; $counts")
                    continue
                }
                check(matches.size == 1) { failure("duplicate visible exact labels; $counts") }
                val marked = matches.single()
                val action = clickableOwner(marked, root, windowId, pkg) { refuse("$it; $counts") }
                    ?: return null
                return PickerTarget(label, AccessibilityNodeInfo.obtain(marked), action, counts)
            }
            refuse(absent.joinToString(" | "))
            return null
        } finally {
            nodes.forEach(AccessibilityNodeInfo::recycle)
        }
    }

    @Suppress("DEPRECATION")
    private fun clickableOwner(
        marked: AccessibilityNodeInfo, root: AccessibilityNodeInfo, windowId: Int, pkg: String,
        refuse: (String) -> Unit
    ): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = AccessibilityNodeInfo.obtain(marked)
        var atLabel = true
        try {
            while (current != null) {
                val node = current
                val reason = when {
                    node == root -> "no enabled visible ACTION_CLICK owner below the root"
                    !node.isEnabled -> if (atLabel) "matching label is disabled" else "action ancestry is disabled"
                    !node.isVisibleToUser -> if (atLabel) "matching label became hidden" else "action ancestry is hidden"
                    node.packageName?.toString() != pkg -> "action ancestry package changed"
                    node.windowId != windowId -> "action ancestry window ID changed"
                    else -> null
                }
                if (reason != null) {
                    refuse(reason)
                    return null
                }
                if (node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }) {
                    current = null
                    return node
                }
                val parent = node.parent
                current = parent
                node.recycle()
                atLabel = false
            }
            refuse("no enabled visible ACTION_CLICK owner before the ancestry ended")
            return null
        } finally {
            current?.recycle()
        }
    }

    private class IsolatedStorage(target: Context) {
        private val root = Files.createTempDirectory(target.cacheDir.toPath(), "s01-genuine-grant-").toFile()
        private val files = File(root, "files").apply { check(mkdir()) }
        private val cache = File(root, "cache").apply { check(mkdir()) }

        fun contextFor(base: Context): Context = object : ContextWrapper(base) {
            override fun getFilesDir() = files
            override fun getCacheDir() = cache

            override fun getSharedPreferences(name: String, mode: Int) =
                super.getSharedPreferences("${root.name}-$name", mode)
        }
    }

    private companion object {
        const val CHECK_MS = 15_000L
        const val OFFSCREEN = "the unique node is outside the visible viewport"
        val STOCK_PICKERS = setOf("com.android.documentsui", "com.google.android.documentsui")
    }
}
