package com.greenezone.gzphotoeditor

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Rect as AndroidRect
import android.os.Bundle
import android.os.IBinder
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.os.UserHandle
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.isPopupLayout
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditHistory
import com.greenezone.gzphotoeditor.editor.NativeRegularViewport
import com.greenezone.gzphotoeditor.editor.NativeWorkFailure
import com.greenezone.gzphotoeditor.editor.NativeWorkMode
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.NativeWorkState
import com.greenezone.gzphotoeditor.editor.NativeWorkStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import com.greenezone.gzphotoeditor.ui.RegularCanvasViewportKey
import java.io.File
import java.nio.file.Files
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt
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
    private val options = hasTestTag("workspace-options") and exact("Options")
    private val canvas = hasContentDescription("Photo editing canvas. Tap to hide or show tools.", substring = false)
    private val exposure = hasContentDescription("Adjust Exposure", substring = false)
    private val canonicalViewport = NativeRegularViewport(tool = "LOOKS", zoom = 1f, panX = 0f, panY = 0f)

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
            tap(recovering, options, RegularWindow.PHOTO)
            tap(recovering, hasTestTag("workspace-command-open_project") and exact("Open project…"),
                RegularWindow.OPTIONS)
            tap(recovering, exact("Photo working draft") and hasAnyAncestor(isDialog()),
                RegularWindow.DIALOG, reveal = true)
            val recovery = isDialog() and hasAnyDescendant(exact("Working draft needs its original"))
            val originalDialog = awaitMounted(recovering, recovery, RegularWindow.DIALOG,
                "open of the retained draft reached its missing-original dialog")
            check(runBlocking { required(store.recover()) } == parked)
            check(runBlocking { required(store.load(draft)).state } == retained)
            check(!hasPersistedRead()) { "The failed draft open reintroduced a read grant" }

            tap(recovering, exact("Choose exact original") and hasAnyAncestor(recovery),
                RegularWindow.DIALOG, window = originalDialog.view)
            val selectedAt = pickSyntheticDocument("draft recovery")
            awaitStage("the exact recovered Regular owner became durable and mounted") {
                val published = publication.get()
                if (published.count != 1 || (published.first ?: 0L) <= selectedAt) {
                    return@awaitStage "expected one publication callback after selection, count=${published.count}, " +
                        "followedSelection=${(published.first ?: 0L) > selectedAt}"
                }
                if (compose.runOnUiThread { originalDialog.view.isAttachedToWindow }) {
                    return@awaitStage "the original recovery dialog is still attached"
                }
                var restoredView: View? = null
                developRefusal(recovering, 1f, "+1.00") { restoredView = it.view }
                    ?.let { return@awaitStage it }
                val undo = readMounted(recovering, hasContentDescription("Undo", substring = false),
                    RegularWindow.PHOTO, click = true, window = requireNotNull(restoredView))
                if (undo.refusal != null) return@awaitStage "recovered Undo: ${undo.refusal}"
                // This Activity began without a Photo canvas and adopted only this checked publication.
                val state = activeState(store)
                when {
                    state == null -> "no acknowledged active work"
                    state.id != retained.id -> "the active work ID differs from the retained draft"
                    state.regular?.uri != source.uri -> "the active source URI differs from the original"
                    state.regular?.history != retained.regular?.history -> "the acknowledged history differs"
                    state != retained -> "the remaining acknowledged Regular state differs"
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
            tap(host, options, RegularWindow.PHOTO)
            tap(host, hasTestTag("workspace-command-open_tertiary_media") and exact("Open 16-bit TIFF…"),
                RegularWindow.OPTIONS, reveal = true)
            pickSyntheticDocument("initial TIFF open")
            val initial = awaitActive(store, "settled initial TIFF owner") { state ->
                val regular = state.regular
                when {
                    regular == null -> "the acknowledged state has no Regular owner"
                    regular.uri != source.uri -> "the source URI differs from the selected synthetic document"
                    regular.precisionFormat != RegularPrecisionFormat.TIFF16 -> "the source format differs from TIFF16"
                    regular.precision?.sha256 != source.SHA256 -> "the acknowledged source digest differs"
                    regular.viewport != null -> "the initial durable viewport is not canonical"
                    else -> null
                }
            }
            val initialRegular = requireNotNull(initial.regular)
            check(initialRegular.document == EditDocument() && initialRegular.history == EditHistory())
            check(hasPersistedRead()) { "The initial OpenDocument result was not persisted" }
            verifyOriginal(readOriginal())

            setInitialExposure(host)
            awaitStage("visible +1 EV") { developRefusal(host, 1f, "+1.00") }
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
                    regular.viewport != null ->
                        "expected canonical durable viewport (null), observed tool=${regular.viewport?.tool}"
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
    ): RegularHost {
        val scenario = ActivityScenario.launch(ComponentActivity::class.java)
        var activity: ComponentActivity? = null
        try {
            scenario.onActivity { mounted ->
                activity = mounted
                val local = storage.contextFor(mounted)
                mounted.setContent {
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
            val host = RegularHost(scenario, requireNotNull(activity))
            val admission = TimedAdmission("fresh Regular Activity's Options")
            awaitAdmission(admission) {
                val seen = readMounted(host, options, RegularWindow.PHOTO, click = true)
                seen.refusal?.let { return@awaitAdmission it }
                val view = requireNotNull(seen.target).view
                val oldCanvas = compose.onAllNodes(canvas).fetchSemanticsNodes().any {
                    (it.root as? ViewRootForTest)?.view === view
                }
                if (oldCanvas) "the clean Activity already shows a Photo canvas" else null
            }
            return host
        } catch (first: Throwable) {
            try {
                closeScenario(scenario)
            } catch (cleanup: Throwable) {
                first.addSuppressed(cleanup)
            }
            throw first
        }
    }

    private fun closeHost(host: RegularHost) = closeScenario(host.scenario)

    private fun closeScenario(scenario: ActivityScenario<ComponentActivity>) {
        scenario.close()
        assertEquals(Lifecycle.State.DESTROYED, scenario.state)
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

        fun beforeDelivery(label: String) = requireBeforeCutoff("cutoff before $label delivery")
    }

    private fun exact(label: String): SemanticsMatcher = hasText(label, substring = false)

    private data class RegularHost(
        val scenario: ActivityScenario<ComponentActivity>,
        val activity: ComponentActivity
    )

    private enum class RegularWindow { PHOTO, OPTIONS, DIALOG }

    private data class MountedTarget(
        val node: SemanticsNode, val view: View, val decor: View, val activityDecor: View,
        val token: IBinder?, val applicationToken: IBinder?
    ) {
        fun exactIdentity() = SemanticsMatcher("same mounted Regular node") {
            it.root === node.root && it.id == node.id
        }

        fun ownsAttachedRoot(host: RegularHost): Boolean =
            (node.root as? ViewRootForTest)?.view === view && view.isAttachedToWindow &&
                token != null && view.windowToken === token && view.applicationWindowToken === applicationToken &&
                view.rootView === decor && host.activity.window.decorView === activityDecor
    }

    private data class MountedSample(val target: MountedTarget?, val refusal: String?)

    private fun regularWindowRefusal(host: RegularHost, view: View, kind: RegularWindow): String? {
        val activity = host.activity
        if (activity.lifecycle.currentState != Lifecycle.State.RESUMED) return "Regular Activity is not resumed"
        val owner = generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<ComponentActivity>().firstOrNull()
        if (owner !== activity) return "target belongs to a different Activity"
        if (!view.isAttachedToWindow || view.windowToken == null) return "target Android root is detached"
        if (!view.isShown) return "target Android root is not shown"
        if (!view.hasWindowFocus()) return "target Android root lost window focus"
        val mountedRoot = view.rootView
        val activityRoot = activity.window.decorView
        return when (kind) {
            RegularWindow.PHOTO -> when {
                mountedRoot !== activityRoot -> "target is outside the Regular Photo window"
                activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0 ->
                    "the Regular Photo window is not touchable"
                else -> null
            }
            RegularWindow.OPTIONS -> when {
                !isPopupLayout(mountedRoot) -> "target is outside the owned Options popup"
                mountedRoot.applicationWindowToken != activityRoot.windowToken ->
                    "Options popup application window differs from the Regular Activity"
                ((mountedRoot.layoutParams as? WindowManager.LayoutParams)?.flags ?: 0) and
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0 -> "the Regular Options popup is not touchable"
                else -> null
            }
            RegularWindow.DIALOG -> {
                val dialog = generateSequence(view.parent) { it.parent }
                    .filterIsInstance<DialogWindowProvider>().firstOrNull()?.window
                when {
                    dialog == null || dialog === activity.window || dialog.decorView !== mountedRoot ->
                        "target is outside the owned Compose dialog window"
                    dialog.attributes.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0 ->
                        "the Regular dialog is not touchable"
                    else -> null
                }
            }
        }
    }

    private fun readMounted(
        host: RegularHost, matcher: SemanticsMatcher, kind: RegularWindow,
        click: Boolean = false, window: View? = null
    ): MountedSample {
        val candidates = compose.onAllNodes(matcher).fetchSemanticsNodes()
        if (candidates.size != 1) return MountedSample(null, "expected one target, observed ${candidates.size}")
        val node = candidates.single()
        val view = (node.root as? ViewRootForTest)?.view
            ?: return MountedSample(null, "target has no mounted Android root")
        val sameNode = SemanticsMatcher("same mounted Regular node") { it.root === node.root && it.id == node.id }
        val displayed = compose.onNode(matcher and sameNode).isDisplayed()
        return compose.runOnUiThread {
            val target = MountedTarget(node, view, view.rootView, host.activity.window.decorView,
                view.windowToken, view.applicationWindowToken)
            val refusal = regularWindowRefusal(host, view, kind) ?: when {
                window != null && view !== window -> "target Android root changed from admission"
                click && node.config.contains(SemanticsProperties.Disabled) -> "the unique action is disabled"
                click && node.config.getOrNull(SemanticsActions.OnClick)?.action == null ->
                    "the unique target has no click action"
                !displayed -> OFFSCREEN
                else -> null
            }
            MountedSample(target, refusal)
        }
    }

    /** Only called on the UI thread immediately before dispatch to an already admitted root. */
    private fun liveMounted(
        host: RegularHost, expected: MountedTarget, kind: RegularWindow, nodes: List<SemanticsNode>,
        matcher: SemanticsMatcher, click: Boolean = false
    ): MountedSample {
        regularWindowRefusal(host, expected.view, kind)?.let { return MountedSample(null, it) }
        if (!expected.ownsAttachedRoot(host)) return MountedSample(null, "the admitted Regular window changed")
        val candidates = nodes.filter(matcher::matches)
        val node = candidates.singleOrNull()
            ?: return MountedSample(null, "expected one live target, observed ${candidates.size}")
        val refusal = when {
            node.root !== expected.node.root -> "the live target belongs to another Compose root"
            click && node.config.contains(SemanticsProperties.Disabled) -> "the live action is disabled"
            click && node.config.getOrNull(SemanticsActions.OnClick)?.action == null -> "the live click is absent"
            !node.layoutInfo.isAttached || !node.layoutInfo.isPlaced || node.boundsInWindow.isEmpty -> OFFSCREEN
            else -> null
        }
        return MountedSample(expected.copy(node = node), refusal)
    }

    private fun awaitMounted(
        host: RegularHost, matcher: SemanticsMatcher, kind: RegularWindow, stage: String
    ): MountedTarget {
        var target: MountedTarget? = null
        awaitStage(stage) {
            val seen = readMounted(host, matcher, kind)
            if (seen.refusal == null) target = seen.target
            seen.refusal
        }
        return requireNotNull(target)
    }

    private fun tap(
        host: RegularHost, matcher: SemanticsMatcher, kind: RegularWindow,
        reveal: Boolean = false, window: View? = null
    ) {
        val admission = TimedAdmission("Regular action $matcher")
        var target: MountedTarget? = null
        var needsReveal = false
        awaitAdmission(admission) {
            val seen = readMounted(host, matcher, kind, click = true, window = window)
            needsReveal = seen.refusal == OFFSCREEN && reveal
            if (seen.refusal == null || needsReveal) {
                target = seen.target
                null
            } else seen.refusal
        }
        val expected = requireNotNull(target)
        val node = compose.onNode(matcher and expected.exactIdentity())
        if (needsReveal) admission.action("the existing reveal") { node.performScrollTo() }
        compose.runOnUiThread {
            deliverOwnedRegularTap(host, expected, kind, matcher, admission)
        }
    }

    private data class TouchPosition(
        val bounds: Rect, val viewport: AndroidRect, val center: Offset, val screenX: Int, val screenY: Int
    )

    private fun deliverOwnedRegularTap(
        host: RegularHost, expected: MountedTarget, kind: RegularWindow, matcher: SemanticsMatcher,
        admission: TimedAdmission
    ) {
        val root = expected.node.root as ViewRootForTest
        val view = expected.view
        fun admit(step: String, pinned: TouchPosition? = null): TouchPosition {
            var position: TouchPosition? = null
            val refusal = admission.sample {
                val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true, skipDeactivatedNodes = true)
                val seen = liveMounted(host, expected, kind, nodes, matcher, click = true)
                seen.refusal?.let { return@sample it }
                val node = requireNotNull(seen.target).node
                if (!expected.exactIdentity().matches(node)) return@sample "the unique action moved before $step"
                val bounds = node.boundsInRoot
                if (bounds.isEmpty || !bounds.left.isFinite() || !bounds.top.isFinite() ||
                    !bounds.right.isFinite() || !bounds.bottom.isFinite()) {
                    return@sample "nonempty finite touch bounds expected; observed=$bounds"
                }
                val viewport = AndroidRect()
                if (!view.getLocalVisibleRect(viewport)) return@sample "the owned touch viewport is not visible"
                val center = Offset(bounds.left + bounds.width.roundToInt() / 2f,
                    bounds.top + bounds.height.roundToInt() / 2f)
                if (!bounds.contains(center) || center.x < viewport.left || center.y < viewport.top ||
                    center.x >= viewport.right || center.y >= viewport.bottom) {
                    return@sample "$step center=$center outside bounds=$bounds or viewport=$viewport"
                }
                val origin = IntArray(2)
                view.getLocationOnScreen(origin)
                val live = TouchPosition(bounds, viewport, center, origin[0], origin[1])
                if (pinned != null && live != pinned) {
                    return@sample "$step touch bounds/viewport/origin changed; expected=$pinned observed=$live"
                }
                position = live
                null
            }
            if (refusal != null) throw AssertionError(admission.message("$step refused: $refusal"))
            return requireNotNull(position)
        }

        val initial = admit("DOWN")
        val downTime = SystemClock.uptimeMillis()
        var detached = false
        var downMayHaveReached = false
        var primary: Throwable? = null
        val attachment = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) { detached = true }
        }
        fun send(action: Int, step: String) {
            admission.action(step) {
                val handled = dispatchRegularTouch(view, initial, action, downTime) {
                    check(!detached) { admission.message("the owned touch root detached before $step") }
                    admit(step, initial)
                    admission.beforeDelivery(step)
                    if (action == MotionEvent.ACTION_DOWN) downMayHaveReached = true
                }
                if (handled && action == MotionEvent.ACTION_UP) downMayHaveReached = false
                check(handled) { admission.message("the owned Regular window refused $step") }
            }
        }
        try {
            view.addOnAttachStateChangeListener(attachment)
            send(MotionEvent.ACTION_DOWN, "DOWN")
            send(MotionEvent.ACTION_UP, "UP")
        } catch (failure: Throwable) {
            primary = failure
            if (downMayHaveReached && !detached && expected.ownsAttachedRoot(host)) {
                preserveTouchFailure(failure) {
                    dispatchRegularTouch(view, initial, MotionEvent.ACTION_CANCEL, downTime)
                }
            }
            throw failure
        } finally {
            preserveTouchFailure(primary) { view.removeOnAttachStateChangeListener(attachment) }
        }
    }

    private fun dispatchRegularTouch(
        view: View, position: TouchPosition, action: Int, downTime: Long, beforeDispatch: () -> Unit = {}
    ): Boolean {
        val pointer = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
        val coordinate = MotionEvent.PointerCoords().apply {
            x = position.screenX + position.center.x
            y = position.screenY + position.center.y
        }
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1,
            arrayOf(pointer), arrayOf(coordinate), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        var primary: Throwable? = null
        try {
            event.offsetLocation(-position.screenX.toFloat(), -position.screenY.toFloat())
            beforeDispatch()
            return view.dispatchTouchEvent(event)
        } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            preserveTouchFailure(primary) { event.recycle() }
        }
    }

    private fun preserveTouchFailure(primary: Throwable?, cleanup: () -> Unit) {
        try {
            cleanup()
        } catch (failure: Throwable) {
            if (primary == null) throw failure
            if (primary !== failure) primary.addSuppressed(failure)
        }
    }

    private fun developRefusal(
        host: RegularHost, ev: Float, rendered: String,
        read: (SemanticsMatcher, View?) -> MountedSample = { matcher, window ->
            readMounted(host, matcher, RegularWindow.PHOTO, window = window)
        },
        onMatch: (MountedTarget) -> Unit = {}
    ): String? {
        val photo = read(canvas, null)
        photo.refusal?.let { return "Regular Photo canvas: $it" }
        val mounted = requireNotNull(photo.target)
        val viewport = mounted.node.config.getOrNull(RegularCanvasViewportKey)
        if (viewport != canonicalViewport) {
            return "expected canonical LOOKS/1x/default Exposure viewport, observed " +
                "tool=${viewport?.tool}, zoom=${viewport?.zoom}, precisionControl=${viewport?.precisionControl?.name}"
        }
        val tools = read(hasTestTag("regular-develop-tools"), mounted.view)
        tools.refusal?.let { return "native Develop tools: $it" }
        val summary = read(exact(rendered) and
            hasAnyAncestor(hasTestTag("regular-adjustment-summary")), mounted.view)
        summary.refusal?.let { return "rendered Exposure $rendered: $it" }
        val slider = read(exposure, mounted.view)
        slider.refusal?.let { return "Develop Exposure slider: $it" }
        val control = requireNotNull(slider.target)
        val config = control.node.config
        if (config.contains(SemanticsProperties.Disabled)) return "Develop Exposure slider is disabled"
        if (config.getOrNull(SemanticsActions.SetProgress)?.action == null) {
            return "Develop Exposure slider has no SetProgress"
        }
        val progress = config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)
        if (progress == null || progress.current != ev || progress.range != (-2f..2f)) {
            return "expected Develop Exposure=$ev range=-2.0..2.0, observed value=${progress?.current}, " +
                "range=${progress?.range}"
        }
        onMatch(control)
        return null
    }

    private fun setInitialExposure(host: RegularHost) {
        val admission = TimedAdmission("initial native Develop Exposure on the selected TIFF")
        var slider: MountedTarget? = null
        awaitAdmission(admission) { developRefusal(host, 0f, "+0.00") { slider = it } }
        val target = requireNotNull(slider)
        compose.runOnUiThread {
            val root = target.node.root as ViewRootForTest
            var delivered: MountedTarget? = null
            val refusal = admission.sample {
                val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true, skipDeactivatedNodes = true)
                developRefusal(host, 0f, "+0.00", read = { matcher, window ->
                    if (window != null && window !== target.view) MountedSample(null, "Develop root changed at delivery")
                    else liveMounted(host, target, RegularWindow.PHOTO, nodes, matcher)
                }) { delivered = it } ?: if (delivered?.node?.let(target.exactIdentity()::matches) != true) {
                    "Develop Exposure node changed at delivery"
                } else null
            }
            if (refusal != null) throw AssertionError(admission.message(refusal))
            val edit = requireNotNull(delivered).node.config.getOrNull(SemanticsActions.SetProgress)?.action
                ?: throw AssertionError(admission.message("the live slider did not offer SetProgress"))
            admission.action("the single +1 EV edit") {
                admission.beforeDelivery("SetProgress")
                check(edit(1f)) { "Regular rejected the initial Exposure edit" }
            }
        }
    }

    private data class PickerClick(val label: String, val invokedAt: Long)

    private class PickerVisit(
        private val name: String,
        private val expectedFlags: Int,
        private val effectiveVisitFlags: Int,
    ) {
        private var firstEarlier: String? = null

        fun record(step: String, reason: String) {
            if (firstEarlier == null) firstEarlier = "$step: ${reason.substringBefore(';')}"
        }

        fun failure(step: String, reason: String): String {
            val current = "$step: ${reason.substringBefore(';')}"
            val details = reason.substringAfter("; ", "")
            return buildString {
                append("$name/$current")
                val operand = details.substringBefore("; ")
                val hasAncestry = operand.startsWith("ids=")
                if (operand.isNotEmpty() && !hasAncestry) append("; $operand")
                append("; visit-config flags expected=$expectedFlags effective=$effectiveVisitFlags")
                if (hasAncestry) append("; $operand")
                val remaining = details.substringAfter("; ", "")
                if (remaining.isNotEmpty()) append("; $remaining")
                firstEarlier?.takeIf { it != current }?.let { append("; earlier $it") }
            }
        }
    }

    private fun pickSyntheticDocument(stage: String): Long {
        val originalFlags = automation.serviceInfo.flags
        var firstFailure: Throwable? = null
        try {
            val expectedFlags = originalFlags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            automation.serviceInfo = automation.serviceInfo.apply { flags = expectedFlags }
            val cutoff = SystemClock.elapsedRealtime() + CHECK_MS
            val visit = PickerVisit(stage, expectedFlags, automation.serviceInfo.flags)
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
        val counts: String,
        val rootsList: AccessibilityNodeInfo? = null,
        val rootActionPending: Boolean = false,
        val navigationToolbar: AccessibilityNodeInfo? = null,
    ) : AutoCloseable {
        override fun close() {
            marked.recycle()
            action.recycle()
            rootsList?.recycle()
            navigationToolbar?.recycle()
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
            if (expected.rootActionPending) {
                refuse("initial target: stock roots-list row has no native ACTION_CLICK; " + expected.counts)
                return null
            }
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
                    val secondLabels = if (expected.label == "Show roots") labels else listOf(expected.label)
                    val live = resolvePickerTarget(front, windowId, pkg, secondLabels, secondFailure) {
                        error(secondFailure(it))
                    } ?: error(secondFailure("no result"))
                    live.use {
                        check(live.label == expected.label) {
                            failure("second picker target kind changed; $observed; " + live.counts)
                        }
                        check(live.rootsList == expected.rootsList) {
                            failure("second registered roots list identity changed; $observed; " + live.counts)
                        }
                        check(live.navigationToolbar == expected.navigationToolbar) {
                            failure("second navigation toolbar identity changed; $observed; " + live.counts)
                        }
                        check(live.marked == expected.marked) {
                            failure("second target node changed; $observed; " + live.counts)
                        }
                        check(live.action == expected.action) {
                            failure("second ACTION_CLICK owner changed; $observed; " + live.counts)
                        }
                        // Traversal can outlast focus. Finish the window reads before the targeted refreshes.
                        requireFinalPickerFocus(front, windowId, pkg, "$observed; " + live.counts, failure)
                        if (live.rootActionPending) {
                            refuse("second target: stock roots-list row has no native ACTION_CLICK; $observed; " + live.counts)
                            return null
                        }
                        if (live.navigationToolbar != null) {
                            check(live.navigationToolbar.refresh()) {
                                failure("final Show roots toolbar refresh failed; $observed; " + live.counts)
                            }
                        }
                        check(live.action.refresh()) {
                            failure("final native action refresh failed; $observed; " + live.counts)
                        }
                        check(live.marked.refresh()) {
                            failure("final canonical title refresh failed; $observed; " + live.counts)
                        }
                        val markedWindow = live.marked.windowId
                        check(markedWindow == windowId) {
                            failure("final title window changed: expected=$windowId observed=$markedWindow; " + live.counts)
                        }
                        check(live.marked.packageName?.toString() == pkg) {
                            failure("final title package changed; $observed; " + live.counts)
                        }
                        check(live.marked.isVisibleToUser) {
                            failure("final title is hidden; $observed; " + live.counts)
                        }
                        check(live.marked.isEnabled) {
                            failure("final title is disabled; $observed; " + live.counts)
                        }
                        if (expected.label == "Show roots") {
                            val toolbar = live.navigationToolbar
                            val navigationRefusal = showRootsIdentityRefusal(live.marked, toolbar)
                                ?: showRootsOwnerRefusal(live.marked, requireNotNull(toolbar), windowId, pkg)
                            check(navigationRefusal == null) {
                                val path = listOfNotNull(live.marked, toolbar)
                                failure("final $navigationRefusal; ${pickerPathOperands(path, windowId, pkg)}; $observed")
                            }
                        }
                        check(pickerTitle(live.marked) == expected.label) {
                            failure("canonical title changed after final refresh; $observed; " + live.counts)
                        }
                        check(offeredPickerClick(live.action, windowId, pkg)) {
                            failure("final owned native ACTION_CLICK is unavailable; $observed; " + live.counts)
                        }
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
        val parents = IdentityHashMap<AccessibilityNodeInfo, AccessibilityNodeInfo>()
        fun collect(current: AccessibilityNodeInfo) {
            for (index in 0 until current.childCount) {
                val child = current.getChild(index) ?: continue
                nodes.add(child)
                parents[child] = current
                collect(child)
            }
        }
        try {
            collect(root)
            val absent = mutableListOf<String>()
            for ((index, label) in labels.withIndex()) {
                var exact = 0
                var owned = 0
                var foreignVisible = 0
                val matches = nodes.filter { node ->
                    if (pickerTitle(node) != label) {
                        return@filter false
                    }
                    exact++
                    if (node.packageName?.toString() != pkg || node.windowId != windowId) {
                        if (node.isVisibleToUser) foreignVisible++
                        return@filter false
                    }
                    owned++
                    node.isVisibleToUser
                }
                val counts = "target ${index + 1} exact=$exact owned=$owned visible=${matches.size}"
                if (label == source.ROOT_TITLE) {
                    check(foreignVisible == 0) {
                        failure("visible registered root title belongs to a foreign window or package; $counts")
                    }
                    if (matches.isNotEmpty()) {
                        val selected = resolveStockRootRow(matches, parents, root, windowId, pkg, counts, failure) {
                            absent.add(it)
                        }
                        if (selected != null) return selected
                        continue
                    }
                }
                if (label == "Show roots") {
                    check(foreignVisible == 0) {
                        failure("visible Show roots belongs to a foreign window or package; $counts")
                    }
                    if (matches.isNotEmpty()) {
                        check(matches.size == 1) { failure("duplicate visible Show roots actions; $counts") }
                        return resolveStockShowRoots(matches.single(), parents, root, nodes, windowId, pkg, counts,
                            failure, refuse)
                    }
                }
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
                val path = stockPickerPath(marked, parents, root)
                check(path.none { it.hasStockId("apps_group") || it.hasStockId("apps_row") } &&
                    path.none { it.className?.toString() == "android.widget.HorizontalScrollView" }) {
                    failure("exact document matched a stock Recents strip item; ${pickerPathOperands(path, windowId, pkg)}; $counts")
                }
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
    private fun resolveStockRootRow(
        matches: List<AccessibilityNodeInfo>,
        parents: IdentityHashMap<AccessibilityNodeInfo, AccessibilityNodeInfo>,
        root: AccessibilityNodeInfo, windowId: Int, pkg: String, counts: String,
        failure: (String) -> String, noRow: (String) -> Unit,
    ): PickerTarget? {
        val inList = mutableListOf<List<AccessibilityNodeInfo>>()
        var toolbar = 0
        var breadcrumb = 0
        var recents: List<AccessibilityNodeInfo>? = null
        for (match in matches) {
            val path = stockPickerPath(match, parents, root)
            val listIndex = path.indexOfFirst { it.hasStockId("roots_list") }
            if (listIndex > 0) {
                check(path.none { it.hasStockId("apps_group") || it.hasStockId("apps_row") ||
                    it.className?.toString() == "android.widget.HorizontalScrollView" }) {
                    failure("stock roots list crossed a Recents strip; ${pickerPathOperands(path, windowId, pkg)}; $counts")
                }
                inList.add(path.take(listIndex + 1))
                continue
            }
            if (path.any { it.hasStockId("apps_group") || it.hasStockId("apps_row") } ||
                hasRecentsStripScaffolding(path)) {
                val refusal = recentsStripRefusal(path, windowId, pkg)
                check(refusal == null) {
                    failure("$refusal; ${pickerPathOperands(path, windowId, pkg)}; $counts")
                }
                check(recents == null) {
                    failure("multiple exact Recents strip items; ${pickerPathOperands(path, windowId, pkg)}; $counts")
                }
                recents = path
                continue
            }
            val toolbarTitle = match.viewIdResourceName == null && path.getOrNull(1)?.hasStockId("toolbar") == true
            val horizontal = path.indexOfFirst { it.hasStockId("horizontal_breadcrumb") }
            val header = path.indexOfFirst { it.hasStockId("directory_header") }
            val breadcrumbTitle = match.hasStockId("breadcrumb_text") && horizontal > 0 && header > horizontal
            val chrome = when {
                toolbarTitle -> path.take(2)
                breadcrumbTitle -> path.take(header + 1)
                else -> emptyList()
            }
            check(listIndex < 0 && chrome.isNotEmpty() && match.className?.toString() == "android.widget.TextView" &&
                match.text?.toString() == source.ROOT_TITLE) {
                failure("unrecognized stock root title; ${pickerPathOperands(path, windowId, pkg)}; $counts")
            }
            val foreignDepth = chrome.indexOfFirst { it.windowId != windowId || it.packageName?.toString() != pkg }
            check(foreignDepth < 0) {
                failure("stock root chrome is foreign at depth=$foreignDepth; ${pickerPathOperands(chrome, windowId, pkg)}; $counts")
            }
            val hiddenDepth = chrome.indexOfFirst { !it.isVisibleToUser }
            check(hiddenDepth < 0) {
                failure("stock root chrome is hidden at depth=$hiddenDepth; ${pickerPathOperands(chrome, windowId, pkg)}; $counts")
            }
            val actionDepth = chrome.indexOfFirst(::hasNativePickerClick)
            check(actionDepth < 0) {
                failure("stock root chrome offers a native action at depth=$actionDepth; ${pickerPathOperands(chrome, windowId, pkg)}; $counts")
            }
            if (toolbarTitle) toolbar++ else breadcrumb++
        }
        if (inList.isEmpty()) {
            if (recents != null) {
                noRow("registered title only on stock navigation surfaces; " +
                    "${pickerPathOperands(recents, windowId, pkg)}; $counts toolbar=$toolbar breadcrumb=$breadcrumb recents=1")
            } else {
                noRow("registered title only in stock chrome; $counts toolbar=$toolbar breadcrumb=$breadcrumb")
            }
            return null
        }

        val scopes = inList.map { it.last() }.distinct()
        val rows = inList.map { it[it.lastIndex - 1] }.distinct()
        val details = buildString {
            append("$counts toolbar=$toolbar inList=${inList.size} lists=${scopes.size} rows=${rows.size}")
            if (breadcrumb > 0) append(" breadcrumb=$breadcrumb")
            if (recents != null) append(" recents=1")
        }
        check(scopes.size == 1 && rows.size == 1) {
            failure("multiple stock roots lists or matching in-list rows before enablement; $details")
        }
        val list = scopes.single()
        val row = rows.single()
        val titles = inList.map { it.first() }.filter { it.viewIdResourceName == "android:id/title" }.distinct()
        check(titles.size == 1) {
            failure("expected one actual stock roots-list title, observed ${titles.size}; $details")
        }
        var rootActionPending = false
        for (path in inList) {
            for (node in path) {
                check(node.windowId == windowId && node.packageName?.toString() == pkg) {
                    failure("root row or its label ancestry is foreign; $details")
                }
                check(node.isVisibleToUser && node.isEnabled) {
                    failure("root row or its label ancestry is hidden or disabled; $details")
                }
            }
            val action = path.dropLast(1).firstOrNull {
                it.actionList.any { offered -> offered.id == AccessibilityNodeInfo.ACTION_CLICK }
            }
            if (action == null) {
                rootActionPending = true
            } else {
                check(action == row) {
                    failure("exact root label advertises a different native ACTION_CLICK; $details")
                }
            }
        }
        return PickerTarget(
            source.ROOT_TITLE, AccessibilityNodeInfo.obtain(titles.single()),
            AccessibilityNodeInfo.obtain(row), details, AccessibilityNodeInfo.obtain(list), rootActionPending
        )
    }

    private fun hasRecentsStripScaffolding(path: List<AccessibilityNodeInfo>): Boolean =
        path.getOrNull(3)?.className?.toString() == "android.widget.HorizontalScrollView" &&
            path.getOrNull(1)?.className?.toString() == "android.widget.LinearLayout" &&
            path.getOrNull(2)?.className?.toString() == "android.widget.LinearLayout"

    private fun recentsStripRefusal(
        path: List<AccessibilityNodeInfo>, windowId: Int, pkg: String,
    ): String? {
        val strip = path.take(6)
        if (strip.size != 6) return "stock Recents strip ancestry incomplete"
        val title = strip[0]
        if (title.viewIdResourceName != "android:id/title" ||
            title.className?.toString() != "android.widget.TextView" ||
            title.text?.toString() != source.ROOT_TITLE
        ) return "stock Recents title identity mismatch"
        val sdk = Build.VERSION.SDK_INT
        val item = strip[1]
        val mismatch = recentsAncestorRefusal(item, 1, null, "LinearLayout", pkg)
            ?: recentsAncestorRefusal(strip[2], 2, "apps_group", "LinearLayout", pkg)
            ?: recentsAncestorRefusal(strip[3], 3, null, "HorizontalScrollView", pkg)
            ?: recentsAncestorRefusal(strip[4], 4, "apps_row", "LinearLayout", pkg)
            ?: when (sdk) {
                29 -> recentsAncestorRefusal(strip[5], 5, null, "LinearLayout", pkg)
                35 -> recentsAncestorRefusal(strip[5], 5, "directory_header", "LinearLayout", pkg)
                else -> "Recents d5 SDK expected=29/35 observed=$sdk"
            }
        if (mismatch != null) return mismatch
        val foreign = strip.indexOfFirst { it.windowId != windowId || it.packageName?.toString() != pkg }
        if (foreign >= 0) return "stock Recents strip is foreign at depth=$foreign"
        val unavailable = strip.indexOfFirst { !it.isVisibleToUser || !it.isEnabled }
        if (unavailable >= 0) return "stock Recents strip is hidden or disabled at depth=$unavailable"
        if (!hasNativePickerClick(item)) return "stock Recents item has no native ACTION_CLICK"
        val competing = strip.indices.firstOrNull { it != 1 && hasNativePickerClick(strip[it]) }
        if (competing != null) return "stock Recents strip has competing ACTION_CLICK at depth=$competing"
        // This action launches a suggested app. It is never a document or a provider-root action.
        return null
    }

    private fun recentsAncestorRefusal(
        node: AccessibilityNodeInfo, depth: Int, expectedId: String?, expectedClass: String, pkg: String,
    ): String? {
        val id = node.viewIdResourceName
        if (id != expectedId?.let { "$pkg:id/$it" }) {
            val observed = when (id) {
                null -> "no-id"
                "$pkg:id/apps_group" -> "apps_group"
                "$pkg:id/apps_row" -> "apps_row"
                "$pkg:id/directory_header" -> "directory_header"
                else -> "other-id"
            }
            return "Recents d$depth id expected=${expectedId ?: "no-id"} observed=$observed"
        }
        val className = node.className?.toString()
        if (className == "android.widget.$expectedClass") return null
        val observed = when (className) {
            "android.widget.FrameLayout" -> "FrameLayout"
            "android.widget.HorizontalScrollView" -> "HorizontalScrollView"
            "android.widget.LinearLayout" -> "LinearLayout"
            "android.widget.RelativeLayout" -> "RelativeLayout"
            null -> "absent"
            else -> "other"
        }
        return "Recents d$depth class expected=$expectedClass observed=$observed"
    }

    @Suppress("DEPRECATION")
    private fun resolveStockShowRoots(
        marked: AccessibilityNodeInfo, parents: IdentityHashMap<AccessibilityNodeInfo, AccessibilityNodeInfo>,
        root: AccessibilityNodeInfo, nodes: List<AccessibilityNodeInfo>, windowId: Int, pkg: String, counts: String,
        failure: (String) -> String, refuse: (String) -> Unit,
    ): PickerTarget? {
        val path = stockPickerPath(marked, parents, root)
        val toolbar = path.getOrNull(1)
        val identityRefusal = showRootsIdentityRefusal(marked, toolbar)
        check(identityRefusal == null) {
            failure("$identityRefusal; ${pickerPathOperands(path, windowId, pkg)}; $counts")
        }
        val navigationToolbar = requireNotNull(toolbar)
        val details = "$counts ${pickerPathOperands(path.take(2), windowId, pkg)}"
        val drawerVisible = nodes.any { node -> node.isVisibleToUser &&
            (node.hasStockId("drawer_roots") || node.hasStockId("roots_toolbar") || node.hasStockId("roots_list")) }
        val reason = if (drawerVisible) "stock drawer surface already visible while Show roots offered"
            else showRootsOwnerRefusal(marked, navigationToolbar, windowId, pkg)
        if (reason != null) {
            refuse("$reason; $details drawerVisible=$drawerVisible")
            return null
        }
        return PickerTarget("Show roots", AccessibilityNodeInfo.obtain(marked), AccessibilityNodeInfo.obtain(marked),
            "$details drawerVisible=false", navigationToolbar = AccessibilityNodeInfo.obtain(navigationToolbar))
    }

    private fun showRootsIdentityRefusal(marked: AccessibilityNodeInfo, toolbar: AccessibilityNodeInfo?): String? = when {
        toolbar?.hasStockId("toolbar") != true -> "Show roots navigation toolbar identity changed"
        marked.viewIdResourceName != null -> "Show roots navigation button has an unexpected resource identity"
        marked.className?.toString() != "android.widget.ImageButton" -> "Show roots navigation button class changed"
        marked.contentDescription?.toString() != "Show roots" ->
            "Show roots content description match expected=true observed=false"
        else -> null
    }

    private fun showRootsOwnerRefusal(
        marked: AccessibilityNodeInfo, toolbar: AccessibilityNodeInfo, windowId: Int, pkg: String,
    ): String? = when {
        toolbar.windowId != windowId || toolbar.packageName?.toString() != pkg -> "Show roots toolbar is foreign"
        !toolbar.isVisibleToUser -> "Show roots toolbar is hidden"
        !toolbar.isEnabled || !marked.isEnabled -> "Show roots is disabled"
        hasNativePickerClick(toolbar) -> "Show roots toolbar offers a competing native action"
        !offeredPickerClick(marked, windowId, pkg) -> "Show roots button has no owned native ACTION_CLICK"
        else -> null
    }

    private fun stockPickerPath(
        marked: AccessibilityNodeInfo, parents: IdentityHashMap<AccessibilityNodeInfo, AccessibilityNodeInfo>,
        root: AccessibilityNodeInfo,
    ): List<AccessibilityNodeInfo> = generateSequence(marked) { parents[it] }.takeWhile { it !== root }.toList()

    private fun pickerPathOperands(path: List<AccessibilityNodeInfo>, windowId: Int, pkg: String): String {
        val leaf = path.first()
        val ids = path.take(6).joinToString("/") { node ->
            when {
                node.viewIdResourceName == null -> "no-id"
                node.viewIdResourceName == "android:id/title" -> "android-title"
                else -> STOCK_PATH_IDS.firstOrNull { node.hasStockId(it) } ?: "other-id"
            }
        }
        val leafClass = when (leaf.className?.toString()) {
            "android.widget.TextView" -> "TextView"
            "android.widget.ImageButton" -> "ImageButton"
            else -> "other"
        }
        return "ids=$ids class=$leafClass depth=${path.size} " +
            "owned=${path.all { it.windowId == windowId && it.packageName?.toString() == pkg }} " +
            "visible=${leaf.isVisibleToUser} enabled=${leaf.isEnabled} click=${hasNativePickerClick(leaf)}"
    }

    private fun hasNativePickerClick(node: AccessibilityNodeInfo): Boolean =
        node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }

    private fun AccessibilityNodeInfo.hasStockId(name: String): Boolean =
        viewIdResourceName == "com.android.documentsui:id/$name" ||
            viewIdResourceName == "com.google.android.documentsui:id/$name"

    private fun pickerTitle(node: AccessibilityNodeInfo): String? =
        node.text?.toString()?.takeIf(String::isNotBlank) ?: node.contentDescription?.toString()

    private fun offeredPickerClick(node: AccessibilityNodeInfo, windowId: Int, pkg: String): Boolean =
        node.isEnabled && node.isVisibleToUser && node.windowId == windowId &&
            node.packageName?.toString() == pkg && node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }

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
        val STOCK_PATH_IDS = listOf("toolbar", "roots_toolbar", "roots_list", "drawer_roots", "container_roots",
            "breadcrumb_text", "horizontal_breadcrumb", "directory_header", "apps_group", "apps_row")
        const val OFFSCREEN = "the unique node is outside the visible viewport"
        val STOCK_PICKERS = setOf("com.android.documentsui", "com.google.android.documentsui")
    }
}
