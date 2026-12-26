package com.greenezone.gzphotoeditor

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect as AndroidRect
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.view.Display
import android.view.InputDevice
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityNodeInfo
import android.view.Window
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.requiredWidth
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.graphics.HardwareRendererCompat
import com.greenezone.gzphotoeditor.editor.NativeWorkStore
import com.greenezone.gzphotoeditor.editor.ProLayerKind
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.editor.ProjectSaveIntent
import com.greenezone.gzphotoeditor.ui.EditorMint
import com.greenezone.gzphotoeditor.ui.EditorWhite
import com.greenezone.gzphotoeditor.ui.HeldProHistoryObserver
import com.greenezone.gzphotoeditor.ui.HeldProHistoryRead
import com.greenezone.gzphotoeditor.ui.HeldProHistorySnapshot
import com.greenezone.gzphotoeditor.ui.LocalRegularEmptyProBackReadiness
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidU1ReviewProSaveTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun canceledInlineProSaveAcknowledgesOnlyItsCapturedRevisionAndReusesTheNamedTarget() {
        val initialActivity = rule.activity
        val initialOrientation = rule.runOnUiThread { initialActivity.resources.configuration.orientation }
        rule.runOnIdle { initialActivity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        var observedRotation: String? = null
        try {
            rule.waitUntil("The fresh Activity reaches landscape", 5_000) {
                val current = rule.activity
                val orientation = current.resources.configuration.orientation
                val fresh = initialOrientation == Configuration.ORIENTATION_LANDSCAPE || current !== initialActivity
                observedRotation = "orientation=$orientation fresh=$fresh"
                orientation == Configuration.ORIENTATION_LANDSCAPE && fresh
            }
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError("Expected fresh landscape Activity; observed " + (observedRotation ?: "no sample"), timeout)
        }
        val activity = rule.activity
        val root = Files.createTempDirectory(activity.cacheDir.toPath(), "u1r-held-pro-save-").toFile()
        val files = File(root, "files").apply { check(mkdir()) }
        val data = File(root, "data").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir(): File = files
            override fun getDataDir(): File = data
        }
        val nativeStore = NativeWorkStore(context)
        val mounted = mutableStateOf(true)
        val entered = CompletableDeferred<Pair<ProjectSaveIntent, Job>>()
        val release = CompletableDeferred<Unit>()
        var primaryFailure: Throwable? = null
        val historyObservation = HeldLayersObservation()
        val seedInput = SeedInput()
        var observedProMount: Any? = null
        val observeHistory = HeldProHistoryObserver { mount, readiness ->
            observedProMount = mount
            historyObservation.receive(mount, readiness as? HeldProHistoryRead)
        }
        val name = "Pro held " + System.nanoTime().toString().takeLast(10)
        try {
            rule.setContent {
                if (mounted.value) {
                    val density = LocalDensity.current
                    CompositionLocalProvider(
                        LocalContext provides context,
                        LocalDensity provides Density(density.density, 2f),
                        LocalRegularEmptyProBackReadiness provides observeHistory
                    ) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            Box(Modifier.requiredWidth(320.dp).fillMaxHeight().testTag(HeldLayersViewport)
                                .onGloballyPositioned { seedInput.coordinates = it }
                                .pointerInput(seedInput) {
                                    awaitPointerEventScope {
                                        while (true) seedInput.observe(awaitPointerEvent(PointerEventPass.Initial))
                                    }
                                }
                            ) {
                                PhotoEditorScreen(beforeInlineWorkspaceSave = { intent ->
                                    val saveJob = checkNotNull(currentCoroutineContext()[Job])
                                    check(entered.complete(intent to saveJob)) { "Unexpected second inline Save entry" }
                                    release.await()
                                })
                            }
                        }
                    }
                }
            }
            chooseWorkspace("Photo editing Pro")
            waitForText("Photo Pro ▾")
            tapText("Options")
            tapText("New Canvas")
            rule.waitUntil(15_000) {
                rule.onAllNodes(hasTestTag("workspace-tools") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            rule.openProTool("Layers")
            val seedCutoff = SeedCutoff()
            val seedOwner = awaitSeed(seedCutoff, "Layers seed owner") {
                val viewport = rule.onAllNodesWithTag(HeldLayersViewport, useUnmergedTree = true).fetchSemanticsNodes()
                if (viewport.size != 1) return@awaitSeed SeedRead.refused("fixture viewport count=" + viewport.size)
                val root = viewport.single().root as? ViewRootForTest
                    ?: return@awaitSeed SeedRead.refused("fixture viewport has no Android Compose root")
                rule.runOnUiThread { readSeedOwner(activity, root, observedProMount) }
            }
            fun seed(
                visit: Int, kind: String, activeTool: String, toolContext: String, priorList: SemanticsNode? = null
            ): SemanticsNode {
                val list = reachSeedAction(seedOwner, seedCutoff, "+ Add layer", null, seedInput,
                    addVisit = visit, priorAddList = priorList) { observedProMount }
                reachSeedAction(seedOwner, seedCutoff, kind, list.deck, seedInput) { observedProMount }
                returnSeedLayers(seedOwner, seedCutoff, activeTool, toolContext, seedInput) { observedProMount }
                return list.deck
            }
            val shapeList = seed(1, "Shape layer", "pro-tool-style", "Shapes")
            val appliedShape = awaitSeedLayer(seedOwner, seedCutoff, historyObservation, 1, ProLayerKind.SHAPE) {
                observedProMount
            }
            rule.onNodeWithText("Layers · Shape layer 1 · Shape", substring = false).assertIsDisplayed()
            seed(2, "Adjustment layer", "pro-tool-grade", "Adjustments", priorList = shapeList)
            val appliedAdjustment = awaitSeedLayer(seedOwner, seedCutoff, historyObservation, 2,
                ProLayerKind.ADJUSTMENT, prior = appliedShape) { observedProMount }
            val shapeRow = rule.onNodeWithTag(HeldShapeRow)
            shapeRow.performScrollTo().assertIsDisplayed().assertIsNotSelected()
            fun layerVisibility(action: String) = rule.onNode(
                hasTestTag("pro-layer-visibility-0") and
                    hasContentDescription("$action Shape layer 1", substring = false)
            )

            val leasesBefore = runBlocking { nativeStore.outstandingStageLeasesForTest() }
            val source = rule.runOnUiThread { historyObservation.requireCurrent("Layer seed").snapshot }
            assertEquals("Seed layer count", 2, source.document.layers.size)
            val (shape, adjustment) = source.document.layers
            assertEquals("Original Shape target", ProLayerKind.SHAPE, shape.kind)
            assertEquals("Second seed layer", ProLayerKind.ADJUSTMENT, adjustment.kind)
            val shapeId = checkNotNull(shape.layerId) { "Seed Shape layer has no stable ID" }
            val adjustmentId = checkNotNull(adjustment.layerId) { "Seed Adjustment layer has no stable ID" }
            assertNotEquals("Seed layer identities", shapeId, adjustmentId)
            assertEquals("Seed selection before Save", adjustmentId, source.selectedLayerId)
            check(source.ownerId == appliedAdjustment.ownerId && source.workId == appliedAdjustment.workId) {
                "The seeded owner changed before the captured Create"
            }
            assertEquals("Applied Shape ID", appliedShape.selectedLayerId, shapeId)
            assertEquals("Applied Adjustment ID", appliedAdjustment.selectedLayerId, adjustmentId)
            val switchTitle = "Switch to Photo editing?"
            chooseWorkspace("Photo editing")
            rule.onNodeWithText(switchTitle, substring = false).assertIsDisplayed()
            tapText("Save current work")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
            tapText("Save current work")
            rule.waitUntil(15_000) { entered.isCompleted }
            val (create, saveJob) = runBlocking { entered.await() }
            assertEquals(ProjectSaveIntent.Create(name), create)
            fun requireHeld() {
                requireLiveCreate("Held Create", release.isCompleted, saveJob.isActive)
                assertEquals("Original Create stage lease still held", leasesBefore + 1,
                    runBlocking { nativeStore.outstandingStageLeasesForTest() })
                assertNull("The captured Create must stay unpublished", ProStore.loadNamed(context, name))
            }
            requireHeld()

            tapText("Cancel")
            rule.onNodeWithText(switchTitle, substring = false).assertDoesNotExist()
            rule.onNodeWithText("Photo Pro ▾", substring = false).assertIsDisplayed()
            val composeRoot = requireNotNull(shapeRow.fetchSemanticsNode().root as? ViewRootForTest)
            fun liveSample(phase: String, visibility: HeldVisibility = HeldVisibility.Visible): HeldLayersSample {
                requireLiveCreate(phase, release.isCompleted, saveJob.isActive)
                return sampleHeldLayers(phase, activity, composeRoot, historyObservation, visibility)
            }
            fun sample(phase: String): HeldLayersSample = rule.runOnUiThread { liveSample(phase) }
            fun capture(phase: String): Pair<HeldLayersSample, HeldTitleCrop> {
                requireHeld()
                val beforeImage = sample("$phase before render")
                val pixels = captureHeldTitleFromShapeRow(phase, beforeImage) {
                    liveSample("$phase at PixelCopy request")
                }
                requireHeld()
                val afterImage = sample("$phase after render")
                checkSameHeldLayersSurface(phase, beforeImage, afterImage)
                assertEquals("$phase applied session through render",
                    beforeImage.observation.snapshot, afterImage.observation.snapshot)
                assertEquals("$phase visible selection through render", beforeImage.selected, afterImage.selected)
                return afterImage to pixels
            }

            val (before, beforeInk) = capture("Before selection")
            val prior = before.observation.snapshot
            check(source.ownerId == prior.ownerId && source.workId == prior.workId) {
                "Before touch the held editor no longer owns the captured Create"
            }
            check(source.document === prior.document) { "The held editor does not have the captured Create document" }
            assertEquals("Still-held Create content revision", source.contentRevision, prior.contentRevision)
            assertEquals("Still-held Create source revision", source.sourceRevision, prior.sourceRevision)
            assertEquals("Still-held Create Reset", source.resetDocument, prior.resetDocument)
            assertEquals("Still-held Create Undo baseline", source.undo, prior.undo)
            assertEquals("Still-held Create Redo baseline", source.redo, prior.redo)
            requireSelectionStart(before, adjustmentId)

            requireHeld()
            val atTouch = touchHeldLayer(seedInput, before, HeldLayerTouch.Select) { liveSample(it) }

            val (after, afterInk) = capture("After selection")
            requireSelectionResult(atTouch, after, shapeId)
            val changedTitleCores = requireHeldTitleInkTransition(
                beforeInk, afterInk, EditorWhite.toArgb(), EditorMint.toArgb())

            requireHeld()
            touchHeldLayer(seedInput, after, HeldLayerTouch.Hide) { liveSample(it) }
            val showAction = layerVisibility("Show").fetchSemanticsNode()
            val hidden = rule.runOnUiThread { liveSample("After Hide", HeldVisibility.Hidden) }
            requireHeldHideResult(after, hidden, showAction, shapeId)
            rule.onNodeWithContentDescription("Undo").assertIsEnabled()

            release.complete(Unit)
            rule.waitUntil(15_000) {
                ProStore.loadNamed(context, name) != null &&
                    runBlocking { nativeStore.outstandingStageLeasesForTest() } == leasesBefore
            }
            val firstSave = requireNotNull(ProStore.loadNamed(context, name))
            val captured = firstSave.content.document
            assertEquals(name, firstSave.project.name)
            assertEquals(listOf(name), ProStore.names(context))
            assertEquals("The held Create publishes the captured two-layer document", source.document, captured)
            assertTrue("The inline Save must publish the earlier visible Shape revision", captured.layers[0].visible)
            assertEquals("Adjustment layer in the first named file", adjustment, captured.layers[1])
            rule.onNodeWithText("Photo Pro ▾", substring = false).assertIsDisplayed()
            layerVisibility("Show").assertIsDisplayed()
            rule.onNodeWithText(switchTitle, substring = false).assertDoesNotExist()

            // The later edit remains live. Undo reaches exactly the clean saved revision.
            rule.onNodeWithContentDescription("Undo").performTouchInput { click(center) }
            layerVisibility("Hide").assertIsDisplayed()
            tapText("Options")
            rule.onNodeWithText("Save project", substring = false).assertIsNotEnabled()
            rule.onNodeWithText("Already saved.", substring = false).assertIsDisplayed()
            tapText("Save project as…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).assert(hasText("$name copy"))
            tapText("Cancel")

            rule.onNodeWithContentDescription("Redo").performTouchInput { click(center) }
            layerVisibility("Show").assertIsDisplayed()
            tapText("Options")
            rule.onNodeWithText("Save project", substring = false).assertIsEnabled()
            assertEquals("Undo and Redo leave the exact first named version intact",
                firstSave, ProStore.loadNamed(context, name))
            tapText("Save project")
            rule.onNodeWithText("Save Pro project", substring = false).assertDoesNotExist()
            waitForText("Editable Pro project saved")
            val updated = requireNotNull(ProStore.loadNamed(context, name))
            assertEquals(firstSave.project.id, updated.project.id)
            assertNotEquals(firstSave.project.version, updated.project.version)
            assertEquals(captured.copy(layers = listOf(captured.layers[0].copy(visible = false), adjustment)),
                updated.content.document)
            assertEquals(listOf(name), ProStore.names(context))
            rule.onNodeWithText("Photo Pro ▾", substring = false).assertIsDisplayed()
            reportSyntheticTitleCrop("before", beforeInk, changedTitleCores)
            reportSyntheticTitleCrop("after", afterInk, changedTitleCores)
        } catch (problem: Throwable) {
            primaryFailure = problem
            throw problem
        } finally {
            if (!release.isCompleted) release.cancel()
            try {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
                val retiredLeases = runBlocking { nativeStore.outstandingStageLeasesForTest() }
                check(retiredLeases == 0) {
                    "Retain the private fixture root while a stage lease survives; expected=0 observed=$retiredLeases"
                }
                check(root.deleteRecursively()) { "Could not retire the private held-Save fixture root" }
            } catch (cleanup: Throwable) {
                val first = primaryFailure
                if (first == null) throw cleanup
                if (first !== cleanup) first.addSuppressed(cleanup)
            }
        }
    }


    private class HeldLayersObservation {
        private var token: Any? = null
        private var latest: HeldProHistoryRead? = null
        private var delivery = 0L

        fun receive(mount: Any, read: HeldProHistoryRead?) {
            if (read == null) {
                if (token === mount) latest = null
                return
            }
            if (read.mountToken !== mount) {
                latest = null
                return
            }
            token = mount
            latest = read
            delivery++
        }

        fun current(): ObservedHeldLayers? {
            val read = latest ?: return null
            val snapshot = read.current() ?: return null
            return ObservedHeldLayers(read, snapshot, delivery)
        }

        fun requireCurrent(phase: String): ObservedHeldLayers {
            val read = checkNotNull(latest) { "$phase has no applied Layers callback" }
            val snapshot = checkNotNull(read.current()) { "$phase rejected a stale or detached Layers callback" }
            return ObservedHeldLayers(read, snapshot, delivery)
        }
    }

    private class SeedCutoff {
        private val deadline = System.nanoTime() + 15_000_000_000L
        fun remaining(): Long = deadline - System.nanoTime()
        fun check(phase: String) {
            check(remaining() > 0) { "$phase exceeded the shared 15 s layer seed cutoff" }
        }
    }

    private class SeedRead<T>(val value: T?, val reason: String) {
        companion object {
            fun <T> ready(value: T) = SeedRead(value, "ready")
            fun <T> refused(reason: String) = SeedRead<T>(null, reason)
        }
    }

    private fun <T : Any> awaitSeed(cutoff: SeedCutoff, phase: String, sample: () -> SeedRead<T>): T {
        var first: String? = null
        var latest: String? = null
        var accepted: T? = null
        fun evidence() = "$phase: first refusal=" + (first ?: "none") + "; last=" + (latest ?: "no sample")
        val remainingMillis = cutoff.remaining() / 1_000_000L
        check(remainingMillis > 0) { evidence() }
        try {
            rule.waitUntil(remainingMillis) {
                cutoff.check(evidence())
                val observed = sample()
                latest = observed.reason
                if (observed.value == null && first == null) first = observed.reason
                cutoff.check(evidence())
                accepted = observed.value
                accepted != null
            }
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError(evidence(), timeout)
        }
        cutoff.check(evidence())
        return requireNotNull(accepted)
    }

    private data class DeckSwipe(val from: Offset, val to: Offset, val required: Float, val slop: Float)

    private class SeedNativeStream(private val phase: String) {
        private data class NativePointer(val id: Int, val deviceId: Int, val downTime: Long)

        private var nativePointer: NativePointer? = null
        private var lastNativeEventTime = Long.MIN_VALUE

        // PointerEvent may report an up-like, already consumed release when Compose cancels.
        // Read raw Android fields on this callback only and retain the immutable stream identity.
        fun raw(event: MotionEvent?, expectedAction: Int) {
            val native = checkNotNull(event) { "$phase received a synthetic event without raw Android input" }
            val action = native.actionMasked
            check(action != MotionEvent.ACTION_CANCEL) { "$phase received raw Android CANCEL" }
            check(action == expectedAction) {
                "$phase raw Android action differs: expected=$expectedAction observed=$action"
            }
            check(native.source == InputDevice.SOURCE_TOUCHSCREEN && native.pointerCount == 1 && native.actionIndex == 0) {
                "$phase raw touchscreen stream differs: source=${native.source} count=${native.pointerCount} index=${native.actionIndex}"
            }
            val observed = NativePointer(native.getPointerId(0), native.deviceId, native.downTime)
            if (expectedAction == MotionEvent.ACTION_DOWN) {
                check(nativePointer == null) { "$phase raw DOWN repeated" }
                nativePointer = observed
            } else check(observed == nativePointer) { "$phase raw Android pointer or gesture lifetime changed" }
            check(native.eventTime >= native.downTime && native.eventTime >= lastNativeEventTime) {
                "$phase raw Android event time regressed"
            }
            lastNativeEventTime = native.eventTime
        }
    }

    private class SeedDrag(val plan: DeckSwipe) {
        private val stream = SeedNativeStream("Add reveal")
        private var lastY = plan.from.y

        fun raw(event: MotionEvent?, expectedAction: Int) = stream.raw(event, expectedAction)

        fun motion(point: Offset) {
            check(point.x == plan.from.x && point.y >= plan.to.y && point.y <= lastY) {
                "Deck reveal left the measured vertical path: observed=$point previousY=$lastY; $plan"
            }
            lastY = point.y
        }

        fun release(point: Offset) {
            check(point == plan.to && lastY == plan.to.y) {
                "Deck reveal UP did not follow complete measured motion: observed=$point previousY=$lastY; $plan"
            }
        }
    }

    private class SeedNativeTap(private val phase: String) {
        private val stream = SeedNativeStream(phase)
        private var start: Offset? = null

        fun down(event: MotionEvent?, point: Offset) {
            stream.raw(event, MotionEvent.ACTION_DOWN)
            start = point
        }

        fun stationary(point: Offset) {
            check(point == start) { "$phase moved away from raw DOWN: expected=$start actual=$point" }
        }

        fun next(event: MotionEvent?, point: Offset, up: Boolean) {
            stream.raw(event, if (up) MotionEvent.ACTION_UP else MotionEvent.ACTION_MOVE)
            stationary(point)
        }
    }

    private class SeedTouch(
        val drag: SeedDrag? = null,
        val rawTap: SeedNativeTap? = null,
        val verifyStationaryMove: Boolean = false,
        val verify: (Offset) -> Unit
    ) {
        var pointer: PointerId? = null
        var completed = false
        var failure: Throwable? = null
    }

    private class SeedInput {
        var coordinates: LayoutCoordinates? = null
        var armed: SeedTouch? = null

        fun observe(event: PointerEvent) {
            val touch = armed ?: return
            if (touch.failure == null) {
                try {
                    val change = event.changes.singleOrNull()
                        ?: error("The seeded action has a foreign or duplicate pointer")
                    val coords = checkNotNull(coordinates) { "The seeded Activity input viewport is unplaced" }
                    check(coords.isAttached) { "The seeded Activity input viewport detached" }
                    val point = coords.localToRoot(change.position)
                    if (touch.pointer == null) {
                        check(change.changedToDownIgnoreConsumed()) { "The seeded action has no fresh DOWN" }
                        val drag = touch.drag
                        if (drag != null) {
                            drag.raw(event.motionEvent, MotionEvent.ACTION_DOWN)
                            check(point == drag.plan.from) {
                                "Deck reveal DOWN is outside its measured start: observed=$point; ${drag.plan}"
                            }
                        } else touch.rawTap?.down(event.motionEvent, point)
                        touch.verify(point)
                        touch.pointer = change.id
                    } else {
                        check(!touch.completed && change.id == touch.pointer) {
                            "The seeded action lost its original pointer before UP"
                        }
                        val up = change.changedToUpIgnoreConsumed()
                        val drag = touch.drag
                        if (drag != null) {
                            drag.raw(event.motionEvent, if (up) MotionEvent.ACTION_UP else MotionEvent.ACTION_MOVE)
                            change.historical.forEach { drag.motion(coords.localToRoot(it.position)) }
                            if (up) drag.release(point) else {
                                check(change.pressed) { "Deck reveal lost its down pointer before UP" }
                                drag.motion(point)
                            }
                            touch.verify(point)
                        } else {
                            val tap = touch.rawTap
                            if (tap != null) {
                                check(up || change.pressed) { "Owned tap lost its down pointer before UP" }
                                change.historical.forEach { tap.stationary(coords.localToRoot(it.position)) }
                                tap.next(event.motionEvent, point, up)
                            } else check(up) { "The seeded action had an unexpected motion event" }
                            // click() enqueues a stationary MOVE between the two raw endpoints.
                            if (up || touch.verifyStationaryMove) touch.verify(point)
                        }
                        if (up) touch.completed = true
                    }
                } catch (problem: Throwable) {
                    touch.failure = problem
                }
            }
            if (touch.failure != null) event.changes.forEach { it.consume() }
        }
    }

    private data class SeedOwner(
        val activity: ComponentActivity,
        val window: Window,
        val token: IBinder,
        val root: ViewRootForTest,
        val mount: Any,
        val header: SemanticsNode,
        val viewport: SemanticsNode
    )

    private data class SeedMeasure(
        val deck: SemanticsNode,
        val heading: SemanticsNode?,
        val action: SemanticsNode,
        val title: SemanticsNode,
        val row: Rect,
        val label: Rect,
        val viewport: Rect,
        val visible: Boolean,
        val scrollValue: Float?,
        val scrollMax: Float?,
        val visibilityRefusal: String?,
        val frame: LayersFrame?,
        val fit: LayersTarget?,
        val nestedPeer: Rect?,
        val nestedPeerPlaced: Rect?
    ) {
        fun refusal() = if (frame != null) "$visibilityRefusal; $frame; $fit"
            else "target does not fully fit: action=$row label=$label viewport=$viewport"
    }

    private fun sameSeedNode(first: SemanticsNode, second: SemanticsNode): Boolean =
        first.root === second.root && first.id == second.id && first.layoutInfo === second.layoutInfo

    private fun placedSeedNode(node: SemanticsNode, root: ViewRootForTest): Boolean =
        node.root === root && node.layoutInfo.isAttached && node.layoutInfo.isPlaced &&
            !node.layoutInfo.isDeactivated && node.layoutInfo.coordinates.isAttached

    private fun seedNodes(root: ViewRootForTest): List<SemanticsNode> =
        root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false, skipDeactivatedNodes = true)

    private fun seedDescends(node: SemanticsNode, ancestor: SemanticsNode): Boolean =
        generateSequence(node) { it.parent }.any { sameSeedNode(it, ancestor) }

    private fun <T> SeedRead<T>.requireReady(): T = checkNotNull(value) { reason }

    private fun readSeedOwner(
        activity: ComponentActivity, root: ViewRootForTest, mount: Any?, requireLayers: Boolean = true
    ): SeedRead<SeedOwner> {
        check(Looper.myLooper() === Looper.getMainLooper()) { "The Layers sample is not on Main" }
        check(rule.activity === activity) { "The seed Activity changed" }
        val window = activity.window
        val decor = window.decorView
        val view = root.view
        check(view.rootView === decor) { "The seed Compose root belongs to a foreign decor" }
        check(decor.isAttachedToWindow) { "The seed Activity decor detached" }
        check(view.isAttachedToWindow) { "The seed Compose root detached" }
        if (!decor.hasWindowFocus()) return SeedRead.refused("seed Activity decor lacks focus")
        if (!view.hasWindowFocus()) return SeedRead.refused("seed Compose root lacks focus")
        if (root.hasPendingMeasureOrLayout) return SeedRead.refused("seed root has pending measure or layout")
        val orientation = activity.resources.configuration.orientation
        check(orientation == Configuration.ORIENTATION_LANDSCAPE) { "The seed Activity orientation=$orientation" }
        val display = view.display?.displayId
        check(display == Display.DEFAULT_DISPLAY) { "The seed Compose display=$display" }
        check(view.matrix.isIdentity) { "The seed Compose root is transformed" }
        check(decor.matrix.isIdentity) { "The seed decor is transformed" }
        val token = checkNotNull(decor.windowToken) { "The seed Activity window token is absent" }
        check(view.windowToken === token) { "The seed Compose window token differs" }
        if (mount == null) return SeedRead.refused("the keyed Pro mount has not applied")
        val nodes = seedNodes(root)
        val headers = nodes.filter(hasTestTag("workspace-header")::matches)
        val viewports = nodes.filter(hasTestTag(HeldLayersViewport)::matches)
        val tab = nodes.filter(hasTestTag("pro-tool-layers")::matches)
        check(headers.size <= 1) { "The seed workspace header count=" + headers.size }
        check(viewports.size <= 1) { "The seed compact viewport count=" + viewports.size }
        check(tab.size <= 1) { "The seed Layers tab count=" + tab.size }
        val header = headers.singleOrNull() ?: return SeedRead.refused("the keyed Pro header is absent")
        val viewport = viewports.singleOrNull() ?: return SeedRead.refused("the compact seed viewport is absent")
        if (!placedSeedNode(header, root)) return SeedRead.refused("the keyed Pro header is unplaced")
        if (!placedSeedNode(viewport, root)) return SeedRead.refused("the compact seed viewport is unplaced")
        if (requireLayers) {
            val layers = tab.singleOrNull() ?: return SeedRead.refused("the Layers tab is absent")
            if (!placedSeedNode(layers, root)) return SeedRead.refused("the Layers tab is unplaced")
            if (!isSelected().matches(layers)) return SeedRead.refused("the current deck is not selected Layers")
        }
        val compactPx = (320f * view.resources.displayMetrics.density).roundToInt().toFloat()
        check(viewport.boundsInRoot.width == compactPx) { "seed compact width expected=$compactPx actual=" + viewport.boundsInRoot.width }
        return SeedRead.ready(SeedOwner(activity, window, token, root, mount, header, viewport))
    }

    private fun requireSameSeedOwner(expected: SeedOwner, actual: SeedOwner) {
        check(expected.mount === actual.mount && expected.root === actual.root && expected.window === actual.window &&
            expected.token === actual.token && sameSeedNode(expected.header, actual.header) &&
            sameSeedNode(expected.viewport, actual.viewport)) { "The keyed Layers owner, window or viewport changed" }
    }

    private fun seedWhole(node: SemanticsNode): Rect {
        val coords = node.layoutInfo.coordinates
        val start = coords.localToRoot(Offset.Zero)
        val width = coords.size.width.toFloat()
        val height = coords.size.height.toFloat()
        val whole = Rect(start, androidx.compose.ui.geometry.Size(width, height))
        check(start.x.isFinite() && start.y.isFinite() && !whole.isEmpty &&
            coords.localToRoot(Offset(width, 0f)) == whole.topRight &&
            coords.localToRoot(Offset(0f, height)) == whole.bottomLeft &&
            coords.localToRoot(Offset(width, height)) == whole.bottomRight) {
            "The seed target is empty or not a translated rectangle"
        }
        return whole
    }

    private fun seedContains(outer: Rect, inner: Rect): Boolean =
        !outer.isEmpty && !inner.isEmpty && outer.left <= inner.left && outer.top <= inner.top &&
            outer.right >= inner.right && outer.bottom >= inner.bottom

    private data class LayersWindow(val insetFrame: Rect, val visibleFrame: Rect, val origin: Offset) {
        val safe: Rect get() = insetFrame.intersect(visibleFrame)
    }

    private data class LayersFrame(
        val uncutDeck: Rect,
        val placedDeck: Rect,
        val uncutFixture: Rect,
        val placedFixture: Rect,
        val window: LayersWindow,
        val configurationHeightDp: Int,
        val density: Float
    ) {
        val usable: Rect get() = placedDeck.intersect(placedFixture).intersect(window.safe)
        val minimumHit: Float get() = 48f * density
    }

    private data class LayersTarget(
        val action: Rect,
        val placedAction: Rect,
        val label: Rect,
        val placedLabel: Rect,
        val hit: Rect
    )

    private fun readLayersWindow(root: ViewRootForTest, window: Window): LayersWindow {
        val view = root.view
        val decor = window.decorView
        val insets = checkNotNull(ViewCompat.getRootWindowInsets(view)) { "Layers window insets are absent" }
            .getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val decorLocation = IntArray(2).also(decor::getLocationOnScreen)
        val location = IntArray(2).also(view::getLocationOnScreen)
        val origin = Offset(location[0].toFloat(), location[1].toFloat())
        val visible = AndroidRect().also(view::getWindowVisibleDisplayFrame)
        val insetFrame = Rect(
            (decorLocation[0] + insets.left).toFloat(), (decorLocation[1] + insets.top).toFloat(),
            (decorLocation[0] + decor.width - insets.right).toFloat(),
            (decorLocation[1] + decor.height - insets.bottom).toFloat()
        ).translate(-origin)
        val visibleFrame = Rect(visible.left.toFloat(), visible.top.toFloat(),
            visible.right.toFloat(), visible.bottom.toFloat()).translate(-origin)
        return LayersWindow(insetFrame, visibleFrame, origin)
    }

    private fun readLayersFrame(
        root: ViewRootForTest, viewport: SemanticsNode, deck: SemanticsNode, window: LayersWindow
    ): LayersFrame {
        val resources = root.view.resources
        // The scroll semantics coordinator owns the outer viewport. The layout-info
        // coordinator can describe the inner content that verticalScroll places at -offset.
        val outerDeck = Rect(deck.positionInRoot, androidx.compose.ui.geometry.Size(
            deck.size.width.toFloat(), deck.size.height.toFloat()
        ))
        check(!outerDeck.isEmpty && outerDeck.left.isFinite() && outerDeck.top.isFinite() &&
            outerDeck.right.isFinite() && outerDeck.bottom.isFinite()) {
            "Layers outer deck invalid: " + fitRect(outerDeck)
        }
        return LayersFrame(outerDeck, deck.boundsInRoot, seedWhole(viewport), viewport.boundsInRoot,
            window, resources.configuration.screenHeightDp, resources.displayMetrics.density)
    }

    private fun fitRect(bounds: Rect): String = "[${bounds.left},${bounds.top},${bounds.right},${bounds.bottom}]"

    private fun changedFitRect(name: String, expected: Rect, actual: Rect): String? =
        if (expected == actual) null else "$name expected=${fitRect(expected)} actual=${fitRect(actual)}"

    private fun changedLayersFrame(expected: LayersFrame, actual: LayersFrame): String? =
        changedFitRect("outer deck", expected.uncutDeck, actual.uncutDeck)
            ?: changedFitRect("clipped deck", expected.placedDeck, actual.placedDeck)
            ?: changedFitRect("outer fixture", expected.uncutFixture, actual.uncutFixture)
            ?: changedFitRect("clipped fixture", expected.placedFixture, actual.placedFixture)
            ?: changedFitRect("inset window", expected.window.insetFrame, actual.window.insetFrame)
            ?: changedFitRect("visible window", expected.window.visibleFrame, actual.window.visibleFrame)
            ?: when {
                expected.window.origin != actual.window.origin ->
                    "window origin expected=${expected.window.origin} actual=${actual.window.origin}"
                expected.configurationHeightDp != actual.configurationHeightDp ->
                    "configuration height dp expected=${expected.configurationHeightDp} actual=${actual.configurationHeightDp}"
                expected.density != actual.density -> "density expected=${expected.density} actual=${actual.density}"
                else -> null
            }

    private fun layerCapacityRefusal(frame: LayersFrame, target: LayersTarget): String? {
        if (target.hit.width < frame.minimumHit || target.hit.height < frame.minimumHit) {
            return "effective hit below minimum=${frame.minimumHit} px"
        }
        val width = maxOf(target.action.right, target.hit.right) - minOf(target.action.left, target.hit.left)
        val height = maxOf(target.action.bottom, target.hit.bottom) - minOf(target.action.top, target.hit.top)
        val bounds = listOf(
            "uncut deck" to frame.uncutDeck, "uncut fixture" to frame.uncutFixture,
            "inset-safe window" to frame.window.insetFrame, "visible window" to frame.window.visibleFrame,
            "placed fixture" to frame.placedFixture, "placed deck" to frame.placedDeck,
            "usable intersection" to frame.usable
        )
        return bounds.firstNotNullOfOrNull { (name, bounds) ->
            when {
                width > bounds.width -> "whole action and hit wider than $name"
                height > bounds.height -> "whole action and hit taller than $name"
                else -> null
            }
        }
    }

    private fun layerFitRefusal(frame: LayersFrame, target: LayersTarget): String? {
        layerCapacityRefusal(frame, target)?.let { return it }
        if (!seedContains(target.action, target.label)) return "label outside whole action"
        if (!seedContains(target.placedAction, target.action)) return "action clipped by its placed bounds"
        if (!seedContains(target.placedLabel, target.label)) return "label clipped by its placed bounds"
        if (!seedContains(target.hit, target.label)) return "effective hit excludes the label"
        val bounds = listOf(
            "uncut deck" to frame.uncutDeck, "uncut fixture" to frame.uncutFixture,
            "inset-safe window" to frame.window.insetFrame, "visible window" to frame.window.visibleFrame,
            "placed fixture" to frame.placedFixture, "placed deck" to frame.placedDeck
        )
        return bounds.firstNotNullOfOrNull { (name, bounds) ->
            when {
                !seedContains(bounds, target.action) -> "whole action outside $name"
                !seedContains(bounds, target.hit) -> "effective hit outside $name"
                else -> null
            }
        }
    }

    private fun checkLayerFit(phase: String, frame: LayersFrame, target: LayersTarget) {
        val refusal = layerFitRefusal(frame, target)
        check(refusal == null) { "$phase: $refusal; $frame; $target" }
    }

    private fun reportLayerFit(phase: String, frame: LayersFrame, target: LayersTarget) {
        Log.i("GzHeldProFit", "$phase: fitted; $frame; $target")
    }

    private fun measureSeedAction(
        owner: SeedOwner, label: String, previousDeck: SemanticsNode?, liveMount: Any?
    ): SeedRead<SeedMeasure> {
        check(liveMount === owner.mount) { "$label no longer owns the keyed Pro mount" }
        val actual = readSeedOwner(owner.activity, owner.root, liveMount)
        val current = actual.value ?: return SeedRead.refused(actual.reason)
        requireSameSeedOwner(owner, current)
        val nodes = seedNodes(current.root)
        val decks = nodes.filter(hasTestTag("pro-active-deck")::matches)
        check(decks.size <= 1) { "$label active deck count=" + decks.size }
        val deck = decks.singleOrNull() ?: return SeedRead.refused("the single Layers deck is absent")
        if (!placedSeedNode(deck, current.root)) return SeedRead.refused("the current Layers deck is unplaced")
        if (previousDeck != null && sameSeedNode(previousDeck, deck)) return SeedRead.refused("Add has not remounted the Layers deck")
        val scoped = nodes.filter { seedDescends(it, deck) }
        val headings = scoped.filter(hasText("Add a layer", substring = false)::matches)
        check(headings.size <= 1) { "$label Add heading count=" + headings.size }
        val heading = headings.singleOrNull()
        if (previousDeck != null && heading == null) return SeedRead.refused("the fresh Layers Add heading is absent")
        if (previousDeck == null && heading != null) return SeedRead.refused("the layer list is still showing Add")
        if (heading != null && !placedSeedNode(heading, current.root)) return SeedRead.refused("the Add heading is unplaced")
        val labels = scoped.filter(hasText(label, substring = false)::matches)
        check(labels.size <= 1) { "$label current deck count=" + labels.size }
        val title = labels.singleOrNull() ?: return SeedRead.refused("$label is absent from the owned deck")
        val action = generateSequence(title) { it.parent }.takeWhile { !sameSeedNode(it, deck) }
            .firstOrNull(hasClickAction()::matches) ?: return SeedRead.refused("$label has no owned action")
        if (!isEnabled().matches(action)) return SeedRead.refused("$label is disabled")
        if (!placedSeedNode(title, current.root) || !placedSeedNode(action, current.root)) {
            return SeedRead.refused("$label action or label is unplaced")
        }
        val range = deck.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
        val measure = seedTarget(current, deck, heading, action, title, range, layerDeck = true)
        if (previousDeck != null) return SeedRead.ready(measure)
        val peers = scoped.filter(hasTestTag("pro-tool-strip")::matches)
        check(peers.size <= 1) { "Add deck nested peer strip count=" + peers.size }
        val strip = peers.singleOrNull()?.takeIf { placedSeedNode(it, current.root) }
        return SeedRead.ready(measure.copy(nestedPeer = strip?.let(::seedWhole),
            nestedPeerPlaced = strip?.boundsInRoot))
    }

    private fun seedTarget(
        owner: SeedOwner, container: SemanticsNode, heading: SemanticsNode?, action: SemanticsNode,
        title: SemanticsNode, range: ScrollAxisRange?, layerDeck: Boolean = false
    ): SeedMeasure {
        val row = seedWhole(action)
        val text = seedWhole(title)
        val window = readLayersWindow(owner.root, owner.window)
        val frame = if (layerDeck) readLayersFrame(owner.root, owner.viewport, container, window) else null
        val viewport = frame?.usable ?: window.safe.intersect(owner.viewport.boundsInRoot)
            .intersect(container.boundsInRoot)
        val target = LayersTarget(row, action.boundsInRoot, text, title.boundsInRoot, action.touchBoundsInRoot)
        val refusal = frame?.let { layerFitRefusal(it, target) }
        val visible = if (frame != null) refusal == null else {
            check(seedContains(row, text)) { "Seed label escaped its action row=$row label=$text" }
            seedContains(viewport, row) && seedContains(target.placedAction, row) &&
                seedContains(target.placedLabel, text) && seedContains(viewport, target.hit) &&
                seedContains(target.hit, text)
        }
        val scroll = range?.takeUnless { it.reverseScrolling }?.value?.invoke()
        val maximum = range?.takeUnless { it.reverseScrolling }?.maxValue?.invoke()
        return SeedMeasure(container, heading, action, title, row, text, viewport, visible, scroll, maximum,
            refusal, frame, if (frame != null) target else null, nestedPeer = null, nestedPeerPlaced = null)
    }

    private fun sameSeedSlot(before: SeedMeasure, after: SeedMeasure): Boolean =
        sameSeedNode(before.deck, after.deck) && sameSeedNode(before.action, after.action) &&
            sameSeedNode(before.title, after.title) && before.viewport == after.viewport &&
            if (before.heading == null || after.heading == null) before.heading == after.heading
            else sameSeedNode(before.heading, after.heading)

    private fun seedRevealDistance(label: String, sample: SeedMeasure, forAdd: Boolean = false): Float {
        val row = sample.row
        val viewport = sample.viewport
        val frame = requireNotNull(sample.frame)
        val current = requireNotNull(sample.fit)
        // Compose clips touchBoundsInRoot. These stock TextButtons already measure at least
        // the 48dp minimum in both dimensions, so the whole action needs no touch padding.
        check(current.action.width >= frame.minimumHit && current.action.height >= frame.minimumHit) {
            "$label uncut action cannot establish a whole minimum hit before reveal; $frame; $current"
        }
        check(current.hit.isEmpty || seedContains(current.action, current.hit)) {
            "$label placed hit extends beyond the uncut TextButton; $frame; $current"
        }
        check(seedContains(current.action, current.label)) {
            "$label uncut label escaped its TextButton; $frame; $current"
        }
        val fit = current.copy(hit = current.action)
        val capacity = layerCapacityRefusal(frame, fit)
        check(capacity == null) { "$label cannot reveal: $capacity; $frame; $current" }
        check(!viewport.isEmpty && viewport.left <= minOf(row.left, fit.hit.left) &&
            viewport.right >= maxOf(row.right, fit.hit.right)) {
            "$label horizontal fit failed: " + sample.refusal()
        }
        check(!seedContains(viewport, row) || forAdd && !seedContains(viewport, current.hit)) {
            "$label original row cannot be revealed: " + sample.refusal()
        }
        val offset = checkNotNull(sample.scrollValue) { "$label deck has no vertical scroll range; " + sample.refusal() }
        val maximum = checkNotNull(sample.scrollMax) { "$label deck has no vertical endpoint; " + sample.refusal() }
        check(offset.isFinite() && maximum.isFinite() && offset >= 0f && offset <= maximum &&
            maximum < Int.MAX_VALUE.toFloat()) { "$label invalid or unmeasured scroll offset=$offset maximum=$maximum" }
        val first = maxOf(ceil(maxOf(row.bottom, fit.hit.bottom) - viewport.bottom), ceil(-offset))
        val last = minOf(floor(minOf(row.top, fit.hit.top) - viewport.top), floor(maximum - offset))
        check(first <= last) {
            "$label vertical endpoint offset=$offset maximum=$maximum; " + sample.refusal()
        }
        return if (first > 0f) first else last.also { check(it < 0f) { "$label reveal distance is zero" } }
    }

    private fun reachSeedAction(
        owner: SeedOwner, cutoff: SeedCutoff, label: String, previousDeck: SemanticsNode?,
        input: SeedInput, addVisit: Int? = null, priorAddList: SemanticsNode? = null, liveMount: () -> Any?
    ): SeedMeasure {
        fun measure(): SeedRead<SeedMeasure> {
            val observation = measureSeedAction(owner, label, previousDeck, liveMount())
            val observed = observation.value ?: return observation
            if (previousDeck == null && priorAddList != null && sameSeedNode(priorAddList, observed.deck)) {
                return SeedRead.refused("The keyed second Add list has not replaced the first visit")
            }
            return observation
        }
        fun admittedStart(): SeedRead<SeedMeasure> {
            val read = measure()
            val observed = read.value ?: return read
            if (previousDeck != null || observed.visible) return read
            val refusal = firstItemRevealRefusal(observed) ?: discoverableDeckRefusal(owner, observed.deck)
            return if (refusal == null) read else SeedRead.refused("$refusal; " + observed.refusal())
        }
        val original = awaitSeed(cutoff, label) { rule.runOnUiThread { admittedStart() } }
        if (previousDeck == null) requireFreshAddOffset(original)
        val admitted = if (original.visible) original else {
            val before = if (previousDeck == null) {
                revealAddWithDeckSwipe(owner, cutoff, original, input, liveMount, ::admittedStart)
            } else rule.runOnUiThread {
                val fresh = measure().requireReady()
                check(sameSeedSlot(original, fresh) && original.row == fresh.row && original.label == fresh.label) {
                    "$label scope or geometry changed before reveal"
                }
                val distance = seedRevealDistance(label, fresh)
                val scroll = checkNotNull(fresh.deck.config.getOrNull(SemanticsActions.ScrollBy)?.action) {
                    "$label owns no supported deck ScrollBy"
                }
                cutoff.check("$label reveal dispatch")
                check(scroll(0f, distance)) { "$label deck refused the one vertical reveal" }
                fresh
            }
            val offset = checkNotNull(before.scrollValue)
            awaitSeed(cutoff, "$label after vertical reveal") {
                rule.runOnUiThread {
                    val read = measure()
                    val after = read.value ?: return@runOnUiThread read
                    if (previousDeck == null) {
                        val identity = changedSeedTargetIdentity(before, after)
                        check(identity == null) { "Add after reveal: $identity" }
                        val frame = changedLayersFrame(requireNotNull(before.frame), requireNotNull(after.frame))
                        check(frame == null) { "Add after reveal: $frame" }
                    } else check(sameSeedSlot(before, after)) { "$label surface, target or deck changed through reveal" }
                    val value = checkNotNull(after.scrollValue) { "$label deck lost its scroll observation" }
                    val progress = value - offset
                    val expectedDirection = if (previousDeck == null || before.row.bottom > before.viewport.bottom) 1f else -1f
                    if (progress * expectedDirection <= 0f) {
                        return@runOnUiThread SeedRead.refused("no forward deck movement: before=$offset actual=$value")
                    }
                    check(before.row.translate(Offset(0f, -progress)) == after.row &&
                        before.label.translate(Offset(0f, -progress)) == after.label) {
                        "$label row or label did not follow the measured deck movement=$progress"
                    }
                    if (previousDeck == null) {
                        val peer = before.nestedPeer?.translate(Offset(0f, -progress))
                        check(peer == after.nestedPeer) {
                            "Add after reveal peer dy=$progress expected=${peer?.let(::fitRect)} " +
                                "actual=${after.nestedPeer?.let(::fitRect)}"
                        }
                    }
                    if (!after.visible) {
                        val detail = if (previousDeck == null) compactTargetFit(after) else after.refusal()
                        SeedRead.refused("moved but still refuses: $detail")
                    } else SeedRead.ready(after)
                }
            }
        }

        val revealed = addVisit != null && !original.visible
        val movement = if (revealed) {
            (requireNotNull(admitted.scrollValue) - requireNotNull(original.scrollValue)).also {
                check(it.isFinite() && it > 0f) { "Add reach progress is not a finite forward distance" }
            }
        } else 0f
        val result = touchSeedAction(owner, cutoff, label, admitted, input, rawAddVisit = addVisit) {
            val observation = measure()
            val fresh = observation.value
            if (previousDeck == null && fresh != null && fresh.scrollValue != admitted.scrollValue) {
                SeedRead.refused("Add offset changed after fit: admitted=${admitted.scrollValue} actual=${fresh.scrollValue}")
            } else observation
        }
        if (addVisit != null) {
            val mode = if (revealed) "revealed" else "direct"
            Log.i("GzHeldProFit", "Add reach visit=$addVisit mode=$mode movementPx=$movement")
        }
        return result
    }

    private fun requireFreshAddOffset(sample: SeedMeasure) {
        check(sample.scrollValue == null || sample.scrollValue == 0f) {
            "Fresh Add list has a nonzero vertical offset=${sample.scrollValue}; ${sample.refusal()}"
        }
    }

    private fun planDeckSwipe(viewport: Rect, strip: Rect?, required: Float, slop: Float): DeckSwipe {
        check(required.isFinite() && required > 0f && slop.isFinite() && slop > 0f) {
            "Add reveal cannot measure positive motion: required=$required actualSlop=$slop"
        }
        val top = ceil(viewport.top)
        val bottom = ceil(viewport.bottom) - 1f
        val x = floor(viewport.center.x)
        val distance = ceil(required + slop)
        val physicalPath = bottom - top
        check(physicalPath >= distance) {
            "Add reveal physical path too short: available=$physicalPath required=$required slop=$slop viewport=$viewport"
        }
        val from = Offset(x, bottom)
        val to = Offset(x, bottom - distance)
        check(viewport.contains(from) && viewport.contains(to)) {
            "Add reveal endpoints are outside the usable deck: from=$from to=$to viewport=$viewport"
        }
        if (strip != null) check(from.y >= strip.bottom) {
            "Add reveal has no visible deck body below its peer strip: from=$from peer=$strip viewport=$viewport"
        }
        return DeckSwipe(from, to, required, slop)
    }

    private fun firstItemRevealRefusal(sample: SeedMeasure): String? {
        val frame = requireNotNull(sample.frame)
        val peer = sample.nestedPeer ?: return "Add reveal has no placed first-item peer strip in this deck"
        if (peer.top != frame.uncutDeck.top || peer.left != frame.uncutDeck.left ||
            peer.right != frame.uncutDeck.right || peer.bottom > sample.row.top) {
            return "Add reveal peer does not precede the target as a full-width first item: peer=$peer"
        }
        val placedPeer = requireNotNull(sample.nestedPeerPlaced)
        if (!seedContains(placedPeer, peer) || !seedContains(frame.usable, peer)) {
            return "Add reveal first-item peer strip is clipped: whole=$peer placed=$placedPeer"
        }
        val offset = sample.scrollValue ?: return "Add reveal has no forward vertical offset"
        val maximum = sample.scrollMax ?: return "Add reveal has no forward vertical limit"
        if (offset != 0f) return "Add reveal fresh deck is not at its initial offset=$offset"
        if (!maximum.isFinite() || maximum <= offset || maximum >= Int.MAX_VALUE.toFloat()) {
            return "Add reveal forward room absent or unmeasured: offset=$offset maximum=$maximum"
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun discoverableDeckRefusal(owner: SeedOwner, deck: SemanticsNode): String? {
        val provider = owner.root.view.accessibilityNodeProvider
            ?: return "Add reveal has no attached native accessibility provider"
        val node = provider.createAccessibilityNodeInfo(deck.id)
            ?: return "Add reveal deck is not exposed by its attached native accessibility provider"
        return try {
            when {
                !node.isVisibleToUser -> "Add reveal native deck is not visible"
                !node.isScrollable -> "Add reveal native deck has no scrollable role"
                node.actionList.none { it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id } ->
                    "Add reveal native deck does not offer the forward vertical accessibility action"
                else -> null
            }
        } finally {
            node.recycle()
        }
    }

    private fun checkLiveRevealFrame(expected: LayersFrame, actual: LayersFrame, point: Offset) {
        val change = changedLayersFrame(expected, actual)
        check(change == null) { "Add reveal pointer: $change" }
        check(actual.usable.contains(point)) {
            "Add reveal pointer=$point outside usable=${fitRect(actual.usable)}"
        }
    }

    private fun revealAddWithDeckSwipe(
        owner: SeedOwner, cutoff: SeedCutoff, original: SeedMeasure, input: SeedInput,
        liveMount: () -> Any?, measure: () -> SeedRead<SeedMeasure>
    ): SeedMeasure {
        val (before, ticket) = rule.runOnUiThread {
            cutoff.check("Add reveal preparation")
            val current = measure().requireReady()
            requireFreshAddOffset(current)
            check(sameSeedSlot(original, current) && original.fit == current.fit &&
                original.frame == current.frame && original.nestedPeer == current.nestedPeer &&
                original.nestedPeerPlaced == current.nestedPeerPlaced && !current.visible) {
                "Add scope or geometry changed before reveal: ${current.refusal()}"
            }
            val required = seedRevealDistance("+ Add layer", current, forAdd = true)
            // The current admittedStart sample proved an offered Android forward action.
            // AndroidViewConfiguration, used by Compose verticalScroll, reads this same scaled touch slop.
            val slop = ViewConfiguration.get(owner.root.view.context).scaledTouchSlop.toFloat()
            val plan = planDeckSwipe(current.viewport, current.nestedPeer, required, slop)
            val frame = requireNotNull(current.frame)
            val fitProof = requireNotNull(current.fit)
            var actualDown = false
            val proof = SeedTouch(SeedDrag(plan)) { point ->
                cutoff.check("Add reveal pointer delivery")
                val view = owner.root.view
                val decor = owner.window.decorView
                check(liveMount() === owner.mount && owner.activity.window === owner.window) {
                    "Add reveal lost its original Pro mount or Window"
                }
                check(view.isAttachedToWindow && decor.isAttachedToWindow && view.rootView === decor) {
                    "Add reveal lost its attached Activity and Compose root"
                }
                check(view.windowToken === owner.token && decor.windowToken === owner.token &&
                    view.hasWindowFocus() && decor.hasWindowFocus()) { "Add reveal window identity or focus changed" }
                check(placedSeedNode(current.deck, owner.root) && placedSeedNode(owner.viewport, owner.root)) {
                    "Add reveal deck or fixture detached before delivery"
                }
                val live = readLayersFrame(owner.root, owner.viewport, current.deck,
                    readLayersWindow(owner.root, owner.window))
                checkLiveRevealFrame(frame, live, point)
                if (!actualDown) {
                    val fresh = measure().requireReady()
                    requireFreshAddOffset(fresh)
                    check(sameSeedSlot(current, fresh) && fresh.fit == fitProof && fresh.frame == frame &&
                        fresh.nestedPeer == current.nestedPeer && fresh.nestedPeerPlaced == current.nestedPeerPlaced) {
                        "Add reveal DOWN no longer matches the measured target: ${fresh.refusal()}"
                    }
                    actualDown = true
                }
            }
            armLayersTouch(input, proof)
            current to proof
        }
        val plan = requireNotNull(ticket.drag).plan
        deliverOwnedLayersTouch(input, ticket, "Add reveal") {
            Log.i("GzHeldProFit", "Add reveal $plan; " + before.refusal())
            rule.onNode(SemanticsMatcher("same discoverable Add deck") {
                cutoff.remaining() > 0 && sameSeedNode(it, before.deck) &&
                    placedSeedNode(it, owner.root) && it.boundsInRoot == requireNotNull(before.frame).placedDeck
            }, useUnmergedTree = true).performTouchInput {
                cutoff.check("Add reveal touch enqueue")
                val origin = requireNotNull(before.frame).placedDeck.topLeft
                swipeWithVelocity(plan.from - origin, plan.to - origin, endVelocity = 0f)
            }
        }
        return before
    }

    private data class SeedStrip(val node: SemanticsNode, val offset: Float?, val target: SeedMeasure?)

    private fun readSeedStrip(owner: SeedOwner, mount: Any?, toolContext: String): SeedRead<SeedStrip> {
        check(mount === owner.mount) { "The keyed Pro mount changed before returning to Layers" }
        val actual = readSeedOwner(owner.activity, owner.root, mount, requireLayers = false)
        val current = actual.value ?: return SeedRead.refused(actual.reason)
        requireSameSeedOwner(owner, current)
        val nodes = seedNodes(current.root)
        val footers = nodes.filter(hasTestTag("workspace-tools-bar")::matches)
        if (footers.size != 1) return SeedRead.refused("Layers return footer count expected=1 actual=" + footers.size)
        val footer = footers.single()
        if (!placedSeedNode(footer, current.root)) return SeedRead.refused("Layers return footer placed=false")
        // The footer observes the same section as the selected strip peer even after index 0
        // positioning removes that peer from the horizontal LazyRow composition.
        val context = nodes.filter { node ->
            seedDescends(node, footer) && placedSeedNode(node, current.root) &&
                !node.boundsInRoot.isEmpty &&
                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text.startsWith("$toolContext · ") } == true
        }
        if (context.size != 1) {
            return SeedRead.refused("Layers return active-tool context count expected=1 actual=" + context.size)
        }
        val strips = nodes.filter(hasTestTag("pro-tool-strip")::matches)
        check(strips.size <= 1) { "The Pro tool strip count=" + strips.size }
        val strip = strips.singleOrNull() ?: return SeedRead.refused("the current Pro tool strip is absent")
        if (!placedSeedNode(strip, current.root)) return SeedRead.refused("the current Pro tool strip is unplaced")
        val range = strip.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange)
        val offset = range?.takeUnless { it.reverseScrolling }?.value?.invoke()
        val tabs = nodes.filter { seedDescends(it, strip) && hasTestTag("pro-tool-layers").matches(it) }
        check(tabs.size <= 1) { "The current Layers return tab count=" + tabs.size }
        val tab = tabs.singleOrNull() ?: return SeedRead.ready(SeedStrip(strip, offset, null))
        val titles = nodes.filter { seedDescends(it, tab) && hasText("Layers", substring = false).matches(it) }
        check(titles.size <= 1) { "The current Layers return label count=" + titles.size }
        val title = titles.singleOrNull() ?: return SeedRead.refused("the owned Layers tab label is absent")
        if (!placedSeedNode(tab, current.root) || !placedSeedNode(title, current.root)) {
            return SeedRead.refused("the Layers return tab or label is unplaced")
        }
        if (!isEnabled().matches(tab) || !hasClickAction().matches(tab)) {
            return SeedRead.refused("the Layers return tab is not an enabled action")
        }
        if (isSelected().matches(tab)) return SeedRead.refused("the added layer's tool selection has not replaced Layers")
        return SeedRead.ready(SeedStrip(strip, offset, seedTarget(current, strip, null, tab, title, range, layerDeck = true)))
    }

    private fun returnSeedLayers(
        owner: SeedOwner, cutoff: SeedCutoff, activeTool: String, toolContext: String,
        input: SeedInput, liveMount: () -> Any?
    ) {
        fun read() = readSeedStrip(owner, liveMount(), toolContext)
        fun readAfterToolPlacement(): SeedRead<SeedStrip> {
            val measured = read()
            val strip = measured.value ?: return measured
            val peers = seedNodes(owner.root).filter {
                seedDescends(it, strip.node) && hasTestTag(activeTool).matches(it)
            }
            check(peers.size <= 1) { "The active seed peer count=" + peers.size }
            val peer = peers.singleOrNull() ?: return SeedRead.refused("the active seed peer is not yet composed")
            if (!placedSeedNode(peer, owner.root) || !isSelected().matches(peer)) {
                return SeedRead.refused("the active seed peer is not yet placed and selected")
            }
            val whole = seedWhole(peer)
            val usable = readLayersWindow(owner.root, owner.window).safe
                .intersect(owner.viewport.boundsInRoot).intersect(strip.node.boundsInRoot)
            if (!seedContains(usable, whole) || !seedContains(peer.boundsInRoot, whole)) {
                return SeedRead.refused("active seed peer clipped: whole=${fitRect(whole)} usable=${fitRect(usable)}")
            }
            return SeedRead.ready(strip)
        }
        val start = awaitSeed(cutoff, "owned Pro strip after active tool placement") {
            rule.runOnUiThread { readAfterToolPlacement() }
        }
        val before = start.target
        val admitted = if (before?.visible == true) before else {
            val (alreadyFitted, originalOffset) = rule.runOnUiThread {
                val fresh = readAfterToolPlacement().requireReady()
                check(sameSeedNode(start.node, fresh.node)) { "The Pro strip changed before Layers positioning" }
                val fitted = fresh.target?.takeIf { it.visible }
                if (fitted != null) return@runOnUiThread fitted to null
                val offset = checkNotNull(fresh.offset) { "The Pro strip has no horizontal position" }
                check(offset.isFinite() && offset > 0f) { "Layers is clipped at the strip start: offset=$offset" }
                val position = checkNotNull(fresh.node.config.getOrNull(SemanticsActions.ScrollToIndex)?.action) {
                    "The Pro strip owns no supported positioning action"
                }
                cutoff.check("position existing Layers tab")
                check(position(0)) { "The Pro strip refused its first Layers index" }
                null to offset
            }
            alreadyFitted ?: awaitSeed(cutoff, "visible Layers return") {
                rule.runOnUiThread {
                    val read = read()
                    val strip = read.value ?: return@runOnUiThread SeedRead.refused(read.reason)
                    check(sameSeedNode(strip.node, start.node)) { "The Pro strip was replaced during Layers positioning" }
                    val target = strip.target
                    val at = strip.offset
                    when {
                        at == null || at >= requireNotNull(originalOffset) ->
                            SeedRead.refused("Layers index-0 progress: before=$originalOffset actual=$at")
                        target == null -> SeedRead.refused("Layers tab absent after index-0 positioning")
                        !target.visible -> SeedRead.refused("Layers after index-0: " + compactTargetFit(target))
                        else -> SeedRead.ready(target)
                    }
                }
            }
        }
        touchCurrentLayersReturn(owner, cutoff, admitted, input, ::read)
    }

    private fun changedSeedTargetIdentity(first: SeedMeasure, next: SeedMeasure): String? {
        for ((name, pair) in listOf("strip" to (first.deck to next.deck),
            "action" to (first.action to next.action), "label" to (first.title to next.title))) {
            val (a, b) = pair
            if (!sameSeedNode(a, b)) {
                return "$name id expected=${a.id} actual=${b.id} sameRoot=${a.root === b.root} " +
                    "sameLayout=${a.layoutInfo === b.layoutInfo}"
            }
        }
        return null
    }

    private fun compactTargetFit(target: SeedMeasure): String {
        val reason = target.visibilityRefusal ?: "Layers return fit absent"
        return compactLayerFit(reason, requireNotNull(target.frame), requireNotNull(target.fit))
    }

    private fun compactLayerFit(reason: String, frame: LayersFrame, fit: LayersTarget): String {
        val envelope = Rect(minOf(fit.action.left, fit.hit.left), minOf(fit.action.top, fit.hit.top),
            maxOf(fit.action.right, fit.hit.right), maxOf(fit.action.bottom, fit.hit.bottom))
        val actual = when {
            reason.startsWith("whole action and hit") -> envelope
            reason.startsWith("effective hit below") || reason.startsWith("effective hit outside") -> fit.hit
            reason.startsWith("label") || reason.startsWith("effective hit excludes") -> fit.label
            else -> fit.action
        }
        val limit = when {
            reason.endsWith("uncut deck") -> frame.uncutDeck
            reason.endsWith("uncut fixture") -> frame.uncutFixture
            reason.endsWith("inset-safe window") -> frame.window.insetFrame
            reason.endsWith("visible window") -> frame.window.visibleFrame
            reason.endsWith("placed fixture") -> frame.placedFixture
            reason.endsWith("placed deck") -> frame.placedDeck
            reason == "label outside whole action" -> fit.action
            reason == "action clipped by its placed bounds" -> fit.placedAction
            reason == "label clipped by its placed bounds" -> fit.placedLabel
            reason == "effective hit excludes the label" -> fit.hit
            else -> frame.usable
        }
        return "$reason actual=${fitRect(actual)} limit=${fitRect(limit)}"
    }

    private fun changedLayersReturn(dispatch: SeedMeasure, current: SeedMeasure): String? {
        val before = requireNotNull(dispatch.fit)
        val after = requireNotNull(current.fit)
        return changedLayersFrame(requireNotNull(dispatch.frame), requireNotNull(current.frame))
            ?: changedFitRect("action", before.action, after.action)
            ?: changedFitRect("placed action", before.placedAction, after.placedAction)
            ?: changedFitRect("label", before.label, after.label)
            ?: changedFitRect("placed label", before.placedLabel, after.placedLabel)
            ?: changedFitRect("hit", before.hit, after.hit)
            ?: if (dispatch.scrollValue != current.scrollValue) {
                "horizontal offset expected=${dispatch.scrollValue} actual=${current.scrollValue}"
            } else null
    }

    private fun currentLayersReturn(
        owner: SeedOwner, cutoff: SeedCutoff, admitted: SeedMeasure, read: () -> SeedRead<SeedStrip>
    ): SeedMeasure {
        cutoff.check("Layers return current sample")
        val strip = read().requireReady()
        val current = checkNotNull(strip.target) { "Layers return owned target count expected=1 actual=0" }
        val identity = changedSeedTargetIdentity(admitted, current)
        check(identity == null) { "Layers return: $identity" }
        check(current.visible) { "Layers return: " + compactTargetFit(current) }
        val view = owner.root.view
        check(view.isShown) { "Layers return native root shown=false" }
        val bounds = AndroidRect()
        check(view.getLocalVisibleRect(bounds)) { "Layers return native root visible=false" }
        val native = Rect(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat())
        val target = requireNotNull(current.fit)
        for ((name, rect) in listOf("action" to target.action, "label" to target.label, "hit" to target.hit)) {
            check(seedContains(native, rect)) {
                "Layers return $name actual=${fitRect(rect)} outside native visible=${fitRect(native)}"
            }
        }
        cutoff.check("Layers return fitted sample")
        return current
    }

    private fun touchCurrentLayersReturn(
        owner: SeedOwner, cutoff: SeedCutoff, admitted: SeedMeasure, input: SeedInput, read: () -> SeedRead<SeedStrip>
    ) {
        var dispatch: SeedMeasure? = null
        val ticket = SeedTouch(rawTap = SeedNativeTap("Layers return tap")) { point ->
            val planned = requireNotNull(dispatch)
            val current = currentLayersReturn(owner, cutoff, admitted, read)
            val change = changedLayersReturn(planned, current)
            check(change == null) { "Layers return pointer: $change" }
            val fit = requireNotNull(current.fit)
            check(fit.action.contains(point) && fit.hit.contains(point) && current.viewport.contains(point)) {
                "Layers return point=$point action=${fitRect(fit.action)} hit=${fitRect(fit.hit)}"
            }
        }
        deliverOwnedLayersTouch(input, ticket, "Layers return") {
            rule.onNode(SemanticsMatcher("owned Layers return input viewport") { node ->
                sameSeedNode(node, owner.viewport)
            }, useUnmergedTree = true).performTouchInput {
                val local = rule.runOnUiThread {
                    val fit = currentLayersReturn(owner, cutoff, admitted, read)
                    dispatch = fit
                    val fixture = requireNotNull(fit.frame).placedFixture
                    armLayersTouch(input, ticket)
                    fit.row.center - fixture.topLeft
                }
                cutoff.check("Layers return touch enqueue")
                click(local)
            }
        }
    }

    private fun touchSeedAction(
        owner: SeedOwner, cutoff: SeedCutoff, label: String, admitted: SeedMeasure, input: SeedInput,
        rawAddVisit: Int? = null, measure: () -> SeedRead<SeedMeasure>
    ): SeedMeasure {
        fun fittedNow(): SeedMeasure {
            cutoff.check("$label fresh touch sample")
            val fresh = measure().requireReady()
            check(sameSeedSlot(admitted, fresh)) { "$label lost its owned action or viewport" }
            check(fresh.visible) { "$label lost its fitted action: " + fresh.refusal() }
            cutoff.check("$label current touch sample")
            return fresh
        }

        val (dispatch, ticket) = rule.runOnUiThread {
            val fitted = fittedNow()
            val proof = SeedTouch(rawTap = rawAddVisit?.let { SeedNativeTap("Add visit $it tap") }) { point ->
                val fresh = fittedNow()
                check(fitted.row == fresh.row && fitted.label == fresh.label &&
                    fitted.scrollValue == fresh.scrollValue && fitted.fit == fresh.fit && fitted.frame == fresh.frame) {
                    "$label geometry changed after the touch was armed: " + fresh.refusal()
                }
                check(fresh.row.contains(point) && fresh.viewport.contains(point) &&
                    (fresh.fit?.hit ?: fresh.action.touchBoundsInRoot).contains(point)) {
                    "$label touch point=$point is outside the admitted target: " + fresh.refusal()
                }
            }
            armLayersTouch(input, proof)
            fitted to proof
        }
        deliverOwnedLayersTouch(input, ticket, label) {
            dispatch.frame?.let { reportLayerFit(label, it, requireNotNull(dispatch.fit)) }
            rule.onNode(SemanticsMatcher("same measured seed action $label") {
                cutoff.remaining() > 0 && sameSeedNode(it, dispatch.action) && placedSeedNode(it, owner.root) &&
                    isEnabled().matches(it) && hasClickAction().matches(it) && it.boundsInRoot == dispatch.row
            }, useUnmergedTree = true).assertIsDisplayed().performTouchInput {
                cutoff.check("$label touch enqueue")
                click(center)
            }
        }
        return dispatch
    }

    private fun armLayersTouch(input: SeedInput, ticket: SeedTouch) {
        check(input.armed == null) { "A previous Layers touch is still armed" }
        input.armed = ticket
    }

    private fun deliverOwnedLayersTouch(input: SeedInput, ticket: SeedTouch, phase: String, action: () -> Unit) {
        var failure: Throwable? = null
        try {
            action()
        } catch (problem: Throwable) {
            failure = problem
        } finally {
            try {
                rule.runOnUiThread { if (input.armed === ticket) input.armed = null }
            } catch (cleanup: Throwable) {
                val first = ticket.failure ?: failure
                if (first == null) failure = cleanup
                else if (first !== cleanup) first.addSuppressed(cleanup)
            }
        }
        ticket.failure?.let { first ->
            failure?.takeIf { it !== first }?.let(first::addSuppressed)
            throw first
        }
        failure?.let { throw it }
        check(ticket.completed) { "$phase has no accepted owned DOWN and UP" }
    }

    private fun awaitSeedLayer(
        owner: SeedOwner, cutoff: SeedCutoff, history: HeldLayersObservation, count: Int, kind: ProLayerKind,
        prior: HeldProHistorySnapshot? = null, liveMount: () -> Any?
    ): HeldProHistorySnapshot = awaitSeed(cutoff, "applied $kind seed") {
        rule.runOnUiThread {
            check(liveMount() === owner.mount) { "Seed owner replaced before the $kind publication" }
            val mounted = readSeedOwner(owner.activity, owner.root, liveMount())
            val current = mounted.value ?: return@runOnUiThread SeedRead.refused(mounted.reason)
            requireSameSeedOwner(owner, current)
            val observed = history.current() ?: return@runOnUiThread SeedRead.refused("no applied unique Layers leaf yet")
            check(observed.read.mountToken === owner.mount && observed.read.host === owner.root.view) {
                "Applied seed observation comes from a different mount"
            }
            val snapshot = observed.snapshot
            val layers = snapshot.document.layers
            if (layers.size != count) return@runOnUiThread SeedRead.refused("layer count expected=$count actual=" + layers.size)
            val added = layers.last()
            check(added.kind == kind) { "Applied seed kind expected=$kind actual=" + added.kind }
            val id = checkNotNull(added.layerId) { "The applied seed has no stable ID" }
            check(layers.count { it.layerId == id } == 1 && snapshot.selectedLayerId == id) {
                "The applied seed selection does not have the new unique ID"
            }
            if (prior != null) {
                check(snapshot.ownerId == prior.ownerId && snapshot.workId == prior.workId &&
                    snapshot.sourceRevision == prior.sourceRevision + 1 && snapshot.contentRevision == prior.contentRevision + 1) {
                    "Adjustment publication changed the seed owner or did not append one source/content revision"
                }
                check(layers.first() == prior.document.layers.single() && prior.selectedLayerId != id) {
                    "Adjustment publication replaced the recorded Shape or reused its ID"
                }
            }
            SeedRead.ready(snapshot)
        }
    }

    private data class ObservedHeldLayers(
        val read: HeldProHistoryRead,
        val snapshot: HeldProHistorySnapshot,
        val delivery: Long
    )

    private data class HeldLayersSample(
        val observation: ObservedHeldLayers,
        val window: Window,
        val windowToken: IBinder,
        val windowExtent: IntRect,
        val visibleWindow: Rect,
        val screenOrigin: Offset,
        val viewportNode: SemanticsNode,
        val deckNode: SemanticsNode,
        val rowNode: SemanticsNode,
        val selected: Boolean,
        val title: HeldTitleProjection,
        val visibilityNode: SemanticsNode,
        val frame: LayersFrame,
        val rowFit: LayersTarget,
        val visibilityFit: LayersTarget
    )

    private enum class HeldVisibility(val command: String, val label: String) {
        Visible("Hide", "Visible"),
        Hidden("Show", "Hidden")
    }

    @Suppress("DEPRECATION")
    private fun sampleHeldLayers(
        phase: String, activity: ComponentActivity, root: ViewRootForTest, history: HeldLayersObservation,
        expectedVisibility: HeldVisibility
    ): HeldLayersSample {
        val observed = history.requireCurrent(phase)
        val window = activity.window
        val decor = window.decorView
        val view = root.view
        check(rule.activity === activity) { "$phase Activity changed" }
        val orientation = activity.resources.configuration.orientation
        check(orientation == Configuration.ORIENTATION_LANDSCAPE) {
            "$phase expected landscape, observed orientation=$orientation"
        }
        check(observed.read.host === view && view.rootView === decor) { "$phase does not observe the measured Activity root" }
        check(decor.isAttachedToWindow && view.isAttachedToWindow) { "$phase Activity or Compose root detached" }
        check(decor.hasWindowFocus() && view.hasWindowFocus()) { "$phase Activity or Compose root lacks focus" }
        check(decor.matrix.isIdentity && view.matrix.isIdentity) { "$phase has a transformed input root" }
        val token = checkNotNull(decor.windowToken) { "$phase has no Activity window token" }
        check(view.windowToken == token) { "$phase Compose and Activity window tokens differ" }
        assertEquals("$phase default display", Display.DEFAULT_DISPLAY, view.display?.displayId)

        val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true, skipDeactivatedNodes = true)
        fun single(tag: String): SemanticsNode {
            val candidates = nodes.filter(hasTestTag(tag)::matches)
            check(candidates.size == 1) { "$phase $tag count expected=1 observed=" + candidates.size }
            val node = candidates.single()
            check(placedSeedNode(node, root)) { "$phase $tag is outside the placed Activity root" }
            return node
        }
        val viewport = single(HeldLayersViewport)
        val deck = single("pro-active-deck")
        val row = single(HeldShapeRow)
        val visibility = single("pro-layer-visibility-0")
        check(seedDescends(row, deck)) { "$phase Shape row is outside the active Layers deck" }
        check(seedDescends(visibility, deck)) { "$phase Shape visibility is outside the active Layers deck" }
        val density = view.resources.displayMetrics.density
        assertEquals("$phase compact width px", (320f * density).roundToInt().toFloat(), viewport.boundsInRoot.width, 0f)
        check(hasClickAction().matches(row) && isEnabled().matches(row)) { "$phase Shape row is not an enabled action" }
        val command = expectedVisibility.command
        check(hasContentDescription("$command $HeldShapeTitle", substring = false).matches(visibility)) {
            "$phase expected the owned $command action"
        }

        // The tagged selectable is outside its padding. LayoutInfo.coordinates is the inner layout.
        val rowBounds = heldSemanticWhole(row)
        val visibilityBounds = heldSemanticWhole(visibility)
        check(!rowBounds.overlaps(visibilityBounds)) {
            "$phase action overlap: Shape=${fitRect(rowBounds)} Hide=${fitRect(visibilityBounds)}"
        }

        val measuredWindow = readLayersWindow(root, window)
        val frame = readLayersFrame(root, viewport, deck, measuredWindow)
        val labels = seedNodes(root)
        val title = ownedHeldLabel(phase, root, labels, row, HeldShapeTitle, "Shape title")
        val buttonLabel = ownedHeldLabel(phase, root, labels, visibility, expectedVisibility.label, "$command label")
        val placedRow = row.boundsInRoot
        val titleProjection = heldTitleProjection(phase, root, rowBounds, placedRow, title)
        val rowFit = LayersTarget(rowBounds, placedRow, titleProjection.rootTitle,
            titleProjection.placedTitle, row.touchBoundsInRoot)
        val visibilityFit = LayersTarget(visibilityBounds, visibility.boundsInRoot, heldSemanticWhole(buttonLabel),
            buttonLabel.boundsInRoot, visibility.touchBoundsInRoot)
        val rowInnerHeight = row.layoutInfo.coordinates.size.height
        val rowRefusal = layerFitRefusal(frame, rowFit)
        check(rowRefusal == null) {
            "$phase Shape: " + compactLayerFit(requireNotNull(rowRefusal), frame, rowFit) +
                " innerHeight=$rowInnerHeight"
        }
        check(seedContains(visibilityFit.placedAction, visibilityFit.action)) {
            "$phase $command clipped: whole=${fitRect(visibilityFit.action)} placed=${fitRect(visibilityFit.placedAction)}"
        }
        check(seedContains(frame.usable, visibilityFit.action)) {
            "$phase $command outside deck: whole=${fitRect(visibilityFit.action)} usable=${fitRect(frame.usable)}"
        }
        check(!rowFit.hit.overlaps(visibilityFit.hit)) {
            "$phase hit overlap: Shape=${fitRect(rowFit.hit)} $command=${fitRect(visibilityFit.hit)}"
        }
        requireHeldLabelLayout("$phase Shape title", title, HeldShapeTitle, rowFit, frame)
        requireHeldLabelLayout("$phase $command label", buttonLabel, expectedVisibility.label, visibilityFit, frame)
        val decorInWindow = IntArray(2).also(decor::getLocationInWindow)
        assertEquals("$phase Window decor origin x", 0, decorInWindow[0])
        assertEquals("$phase Window decor origin y", 0, decorInWindow[1])
        val windowExtent = IntRect(0, 0, decor.width, decor.height)
        return HeldLayersSample(observed, window, token, windowExtent, measuredWindow.safe, measuredWindow.origin,
            viewport, deck, row, isSelected().matches(row), titleProjection, visibility, frame, rowFit, visibilityFit)
    }

    private fun checkHeldLayerContains(label: String, outer: Rect, inner: Rect) {
        assertTrue("$label outer=$outer inner=$inner", !inner.isEmpty &&
            outer.left <= inner.left && outer.top <= inner.top && outer.right >= inner.right && outer.bottom >= inner.bottom)
    }

    private fun checkSameHeldLayersOwner(phase: String, before: HeldLayersSample, after: HeldLayersSample) {
        val left = before.observation.read
        val right = after.observation.read
        check(left.mountToken === right.mountToken && left.host === right.host && left.generation == right.generation) {
            "$phase held Layers mount changed"
        }
        check(before.window === after.window) { "$phase Activity Window changed" }
        assertEquals("$phase Activity window", before.windowToken, after.windowToken)
        val prior = before.observation.snapshot
        val next = after.observation.snapshot
        check(prior.ownerId == next.ownerId && prior.workId == next.workId) { "$phase held workspace owner changed" }
    }

    private fun checkSameHeldLayersSurface(phase: String, before: HeldLayersSample, after: HeldLayersSample) {
        checkSameHeldLayersOwner(phase, before, after)
        assertEquals("$phase Window extent", before.windowExtent, after.windowExtent)
        assertEquals("$phase safe Activity viewport", before.visibleWindow, after.visibleWindow)
        assertEquals("$phase Activity screen origin", before.screenOrigin, after.screenOrigin)
        fun sameNode(role: String, expected: SemanticsNode, actual: SemanticsNode) {
            check(sameSeedNode(expected, actual)) {
                "$phase $role identity: expected=${expected.id} actual=${actual.id}" +
                    " sameRoot=${expected.root === actual.root} sameLayout=${expected.layoutInfo === actual.layoutInfo}"
            }
        }
        sameNode("viewport", before.viewportNode, after.viewportNode)
        sameNode("deck", before.deckNode, after.deckNode)
        sameNode("Shape", before.rowNode, after.rowNode)
        sameNode("Hide", before.visibilityNode, after.visibilityNode)
        val change = changedLayersFrame(before.frame, after.frame)
            ?: changedHeldLayerTarget("Shape", before.rowFit, after.rowFit)
            ?: changedHeldLayerTarget("Hide", before.visibilityFit, after.visibilityFit)
            ?: changedFitRect("title projection", before.title.rootTitle, after.title.rootTitle)
        check(change == null) { "$phase $change" }
        check(before.title == after.title) { "$phase owned title or Window projection changed" }
        val prior = before.observation.snapshot
        val next = after.observation.snapshot
        assertEquals("$phase content revision", prior.contentRevision, next.contentRevision)
        assertEquals("$phase source revision", prior.sourceRevision, next.sourceRevision)
        check(prior.document === next.document) { "$phase applied document identity changed" }
        assertEquals("$phase Reset", prior.resetDocument, next.resetDocument)
    }

    private fun changedHeldLayerTarget(role: String, expected: LayersTarget, actual: LayersTarget): String? =
        changedFitRect("$role uncut", expected.action, actual.action)
            ?: changedFitRect("$role placed", expected.placedAction, actual.placedAction)
            ?: changedFitRect("$role hit", expected.hit, actual.hit)
            ?: changedFitRect("$role label", expected.label, actual.label)
            ?: changedFitRect("$role placed label", expected.placedLabel, actual.placedLabel)

    private fun requireLiveCreate(phase: String, released: Boolean, saveActive: Boolean) {
        check(!released) { "$phase observed a released Create" }
        check(saveActive) { "$phase observed the captured Create job inactive" }
    }

    private enum class HeldLayerTouch(val phase: String) {
        Select("Held Shape selection"), Hide("Held Shape visibility");

        fun target(sample: HeldLayersSample): LayersTarget = when (this) {
            Select -> sample.rowFit
            Hide -> sample.visibilityFit
        }
    }

    private data class HeldLayerDispatch(val sample: HeldLayersSample, val point: Offset)

    private fun touchHeldLayer(
        input: SeedInput, expected: HeldLayersSample, action: HeldLayerTouch, read: (String) -> HeldLayersSample
    ): HeldLayersSample {
        val phase = action.phase
        fun current(boundary: String): HeldLayersSample {
            val live = read(boundary)
            checkSameHeldLayersSurface(boundary, expected, live)
            check(expected.selected == live.selected) {
                "$boundary Shape selected expected=${expected.selected} actual=${live.selected}"
            }
            check(expected.observation.snapshot == live.observation.snapshot) {
                "$boundary applied owner or ordered history changed"
            }
            if (action == HeldLayerTouch.Hide) checkHeldVisibilityFit(boundary, live)
            return live
        }
        var dispatch: HeldLayerDispatch? = null
        val ticket = SeedTouch(rawTap = SeedNativeTap(phase), verifyStationaryMove = true) { point ->
            val planned = requireNotNull(dispatch)
            val live = current("$phase pointer")
            check(point == planned.point) { "$phase pointer: expected=${planned.point} actual=$point" }
            checkHeldLayerPoint(phase, live.frame, action.target(live), point)
        }
        deliverOwnedLayersTouch(input, ticket, phase) {
            rule.onNode(SemanticsMatcher("owned held Layers input viewport") {
                sameSeedNode(it, expected.viewportNode)
            }, useUnmergedTree = true).performTouchInput {
                val local = rule.runOnUiThread {
                    val live = current("$phase dispatch")
                    val fit = action.target(live)
                    val point = fit.action.center
                    checkHeldLayerPoint(phase, live.frame, fit, point)
                    reportLayerFit(phase, live.frame, fit)
                    dispatch = HeldLayerDispatch(live, point)
                    armLayersTouch(input, ticket)
                    point - live.frame.placedFixture.topLeft
                }
                click(local)
            }
        }
        return requireNotNull(dispatch).sample
    }

    private fun checkHeldLayerPoint(phase: String, frame: LayersFrame, target: LayersTarget, point: Offset) {
        check(target.action.contains(point)) { "$phase point=$point uncut=${fitRect(target.action)}" }
        check(target.placedAction.contains(point)) { "$phase point=$point placed=${fitRect(target.placedAction)}" }
        check(target.hit.contains(point)) { "$phase point=$point hit=${fitRect(target.hit)}" }
        check(frame.usable.contains(point)) { "$phase point=$point usable=${fitRect(frame.usable)}" }
    }

    private fun requireSelectionStart(sample: HeldLayersSample, expected: String) {
        check(!sample.selected) { "The Shape row was already selected before touch" }
        assertEquals("Previously selected Adjustment layer", expected, sample.observation.snapshot.selectedLayerId)
    }

    private fun requireSelectionResult(
        before: HeldLayersSample, after: HeldLayersSample, target: String
    ) {
        checkSameHeldLayersSurface("Held selection", before, after)
        check(after.observation.delivery > before.observation.delivery) {
            "Selection had no fresh applied-session callback"
        }
        val prior = before.observation.snapshot
        val next = after.observation.snapshot
        requireSelectionIdentity(after, target)
        assertEquals("Selection preserves exact ordered Undo", prior.undo, next.undo)
        assertEquals("Selection preserves exact ordered Redo", prior.redo, next.redo)
    }

    private fun checkHeldVisibilityFit(phase: String, sample: HeldLayersSample) {
        check(hasClickAction().matches(sample.visibilityNode)) { "$phase visibility click action absent" }
        check(isEnabled().matches(sample.visibilityNode)) { "$phase visibility enabled=false" }
        val refusal = layerFitRefusal(sample.frame, sample.visibilityFit)
        check(refusal == null) {
            "$phase visibility: " + compactLayerFit(requireNotNull(refusal), sample.frame, sample.visibilityFit)
        }
    }

    private fun requireHeldHideResult(
        before: HeldLayersSample, after: HeldLayersSample, showAction: SemanticsNode, target: String
    ) {
        val phase = "After Hide"
        checkSameHeldLayersOwner(phase, before, after)
        check(sameSeedNode(showAction, after.visibilityNode)) { "$phase fitted Show action replaced" }
        check(after.observation.delivery > before.observation.delivery) { "$phase had no fresh applied-session callback" }
        requireSelectionIdentity(after, target)
        val shape = after.observation.snapshot.document.layers.singleOrNull { it.layerId == target }
        check(shape?.visible == false && shape.kind == ProLayerKind.SHAPE) { "$phase owned Shape is not hidden" }
        checkHeldVisibilityFit(phase, after)
    }

    private fun requireSelectionIdentity(sample: HeldLayersSample, expected: String) {
        assertEquals("Selected Shape ID", expected, sample.observation.snapshot.selectedLayerId)
        check(sample.selected) { "The live Shape row did not display selection" }
    }

    private data class HeldTitleProjection(
        val nodeId: Int,
        val originInWindow: IntOffset,
        val rowInWindow: IntRect,
        val titleInWindow: IntRect,
        val rootTitle: Rect,
        val placedTitle: Rect
    )

    private data class HeldTitleCrop(val projection: HeldTitleProjection, val argb: IntArray)

    private fun heldSemanticWhole(node: SemanticsNode): Rect {
        val start = node.positionInRoot
        val whole = Rect(start, androidx.compose.ui.geometry.Size(node.size.width.toFloat(), node.size.height.toFloat()))
        check(!whole.isEmpty && whole.left.isFinite() && whole.top.isFinite() &&
            whole.right.isFinite() && whole.bottom.isFinite()) { "Held action or label bounds invalid: ${fitRect(whole)}" }
        return whole
    }

    private fun ownedHeldLabel(
        phase: String, root: ViewRootForTest, nodes: List<SemanticsNode>,
        action: SemanticsNode, text: String, role: String
    ): SemanticsNode {
        val owned = nodes.filter { candidate ->
            hasText(text, substring = false).matches(candidate) &&
                generateSequence(candidate.parent) { it.parent }.any { sameSeedNode(it, action) }
        }
        check(owned.size == 1) { "$phase $role count expected=1 observed=${owned.size}" }
        return owned.single().also {
            check(placedSeedNode(it, root)) { "$phase $role is outside the placed Activity root" }
        }
    }

    private fun requireHeldLabelLayout(
        phase: String, node: SemanticsNode, expected: String, fit: LayersTarget, frame: LayersFrame
    ) {
        // Get the live renderer result from the same placed, unmerged Text node used for geometry.
        val action = checkNotNull(node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action) {
            "$phase text layout action absent"
        }
        val layouts = mutableListOf<TextLayoutResult>()
        check(action(layouts)) { "$phase text layout action returned false" }
        check(layouts.size == 1) { "$phase text layout result count expected=1 actual=${layouts.size}" }
        val layout = layouts.single()
        val input = layout.layoutInput
        val actual = input.text.text
        check(actual == expected) { "$phase layout text differs: expectedLength=${expected.length} actualLength=${actual.length}" }
        val size = layout.size
        val placed = node.size
        check(size == placed) { "$phase layout size=$size currentTextSize=$placed" }
        check(input.density.density == frame.density) {
            "$phase layout density=${input.density.density} currentDensity=${frame.density}"
        }
        check(input.density.fontScale == 2f) { "$phase layout fontScale=${input.density.fontScale} expected=2.0" }
        check(layout.lineCount > 0) { "$phase text layout has no lines" }
        for (line in 0 until layout.lineCount) {
            check(!layout.isLineEllipsized(line)) { "$phase ellipsized line=$line layout=$size" }
        }
        check(!layout.didOverflowWidth) {
            "$phase text overflow width layoutWidth=${size.width} paragraphWidth=${layout.multiParagraph.width}" +
                " offeredWidth=${input.constraints.minWidth}..${input.constraints.maxWidth}"
        }
        check(!layout.didOverflowHeight) {
            val paragraph = layout.multiParagraph
            "$phase text overflow height layoutHeight=${size.height} paragraphHeight=${paragraph.height}" +
                " offeredHeight=${input.constraints.minHeight}..${input.constraints.maxHeight}" +
                " exceededMaxLines=${paragraph.didExceedMaxLines}"
        }
        val last = layout.lineCount - 1
        val logicalEnd = layout.getLineEnd(last)
        val visibleEnd = layout.getLineEnd(last, visibleEnd = true)
        check(logicalEnd == expected.length && visibleEnd == expected.length) {
            "$phase final line end expected=${expected.length} logical=$logicalEnd visible=$visibleEnd line=$last"
        }
        for (line in 0 until layout.lineCount) {
            val bounds = Rect(layout.getLineLeft(line), layout.getLineTop(line),
                layout.getLineRight(line), layout.getLineBottom(line))
            val inRoot = bounds.translate(fit.label.topLeft)
            check(seedContains(fit.placedLabel, inRoot)) {
                "$phase line=$line actual=${fitRect(inRoot)} placedText=${fitRect(fit.placedLabel)}"
            }
            check(seedContains(fit.action, inRoot)) {
                "$phase line=$line actual=${fitRect(inRoot)} action=${fitRect(fit.action)}"
            }
            check(seedContains(frame.usable, inRoot)) {
                "$phase line=$line actual=${fitRect(inRoot)} usable=${fitRect(frame.usable)}"
            }
        }
        check(seedContains(fit.placedLabel, fit.label)) {
            "$phase whole text=${fitRect(fit.label)} placed=${fitRect(fit.placedLabel)}"
        }
    }

    private fun heldTitleProjection(
        phase: String, root: ViewRootForTest, rowBounds: Rect, placedRow: Rect, title: SemanticsNode
    ): HeldTitleProjection {
        val whole = heldSemanticWhole(title)
        val placed = title.boundsInRoot
        checkHeldLayerContains("$phase unclipped Shape title", placed, whole)
        checkHeldLayerContains("$phase Shape title inside the owned row", rowBounds, whole)
        val origin = IntArray(2).also(root.view::getLocationInWindow)
        val offset = IntOffset(origin[0], origin[1])
        // Compose UI Test rounds each edge in root space, then offsets by the actual Window origin.
        val rowPixels = heldWindowPixels(placedRow, offset)
        val titlePixels = heldWindowPixels(placed, offset)
        check(titlePixels.width > 2 && titlePixels.height > 2) {
            "$phase Shape title has no interior pixels: title=$titlePixels"
        }
        check(rowPixels.left <= titlePixels.left && rowPixels.top <= titlePixels.top &&
            rowPixels.right >= titlePixels.right && rowPixels.bottom >= titlePixels.bottom) {
            "$phase PixelCopy row=$rowPixels does not enclose title=$titlePixels"
        }
        return HeldTitleProjection(title.id, offset, rowPixels, titlePixels, whole, placed)
    }

    private fun heldWindowPixels(bounds: Rect, offset: IntOffset) = IntRect(
        bounds.left.roundToInt() + offset.x,
        bounds.top.roundToInt() + offset.y,
        bounds.right.roundToInt() + offset.x,
        bounds.bottom.roundToInt() + offset.y
    )

    private fun titlePixelsInsideRow(projection: HeldTitleProjection): IntRect {
        val row = projection.rowInWindow
        val title = projection.titleInWindow
        return IntRect(title.left - row.left, title.top - row.top, title.right - row.left, title.bottom - row.top)
    }

    private fun completeHeldPixelCopyRect(
        projection: HeldTitleProjection, windowExtent: IntRect
    ): IntRect {
        val row = projection.rowInWindow
        val title = projection.titleInWindow
        check(row.width > 0 && row.height > 0) { "PixelCopy row extent is empty: $row" }
        check(windowExtent.left <= row.left && windowExtent.top <= row.top &&
            windowExtent.right >= row.right && windowExtent.bottom >= row.bottom) {
            "PixelCopy row=$row is outside Window=$windowExtent"
        }
        check(title.width > 2 && title.height > 2 && title.width.toLong() * title.height <= MaxTitlePixels) {
            "PixelCopy title extent is invalid or oversized: $title"
        }
        check(row.left <= title.left && row.top <= title.top && row.right >= title.right && row.bottom >= title.bottom) {
            "PixelCopy row=$row does not enclose title=$title"
        }
        return row
    }

    private fun captureHeldTitleFromShapeRow(
        phase: String, expected: HeldLayersSample, sampleForRequest: () -> HeldLayersSample
    ): HeldTitleCrop {
        val handler = Handler(Looper.getMainLooper())
        val captureGate = Any()
        var ended = false
        val frameBegan = CountDownLatch(1)
        val copyDone = CountDownLatch(1)
        val requestTime = AtomicLong(0L)
        val result = AtomicReference<Result<HeldTitleCrop>?>(null)
        fun finish(outcome: Result<HeldTitleCrop>) {
            if (result.compareAndSet(null, outcome)) copyDone.countDown()
        }
        fun retire(image: Bitmap, outcome: Result<HeldTitleCrop>): Result<HeldTitleCrop> {
            val recycled = runCatching { image.recycle() }
            return if (outcome.isFailure) outcome else recycled.map { outcome.getOrThrow() }
        }

        val window = expected.window
        val drawStart = System.nanoTime()
        val frameCallback = Runnable {
            if (synchronized(captureGate) { ended }) return@Runnable
            try {
                check(Looper.myLooper() === Looper.getMainLooper()) { "$phase frame callback is not on Main" }
                val live = sampleForRequest()
                checkSameHeldLayersSurface("$phase PixelCopy request", expected, live)
                assertEquals("$phase applied owner and history at PixelCopy request",
                    expected.observation.snapshot, live.observation.snapshot)
                assertEquals("$phase selection at PixelCopy request", expected.selected, live.selected)
                val projection = live.title
                val requested = completeHeldPixelCopyRect(projection, live.windowExtent)
                // Android offsets its mutable Rect for surface insets. Keep the measured rectangle immutable.
                val sourceRect = AndroidRect(requested.left, requested.top, requested.right, requested.bottom)
                val image = Bitmap.createBitmap(requested.width, requested.height, Bitmap.Config.ARGB_8888)
                val now = System.nanoTime()
                requestTime.set(now)
                frameBegan.countDown()
                synchronized(captureGate) {
                    try {
                        val dispatchTime = System.nanoTime()
                        check(!ended && dispatchTime - drawStart < HeldDrawNanos) {
                            "$phase exact Window request exceeded the existing draw allowance or was canceled"
                        }
                        check(dispatchTime - now < HeldCopyNanos) {
                            "$phase exact Window request exceeded the existing copy allowance before submission"
                        }
                        // Cancel and the public call share this boundary. A submitted bitmap belongs to its listener.
                        PixelCopy.request(live.window, sourceRect, image, { status ->
                            synchronized(captureGate) {
                                val outcome = runCatching {
                                    check(!ended && System.nanoTime() - now < HeldCopyNanos) {
                                        "$phase PixelCopy result arrived after the existing copy allowance"
                                    }
                                    check(status == PixelCopy.SUCCESS) { "$phase Window PixelCopy status=$status" }
                                    assertEquals("$phase copied row width", requested.width, image.width)
                                    assertEquals("$phase copied row height", requested.height, image.height)
                                    val title = titlePixelsInsideRow(projection)
                                    val pixels = IntArray(title.width * title.height)
                                    image.getPixels(pixels, 0, title.width, title.left, title.top, title.width, title.height)
                                    HeldTitleCrop(projection, pixels)
                                }
                                finish(retire(image, outcome).mapCatching {
                                    check(System.nanoTime() - now < HeldCopyNanos) {
                                        "$phase PixelCopy listener finished after the existing copy allowance"
                                    }
                                    it
                                })
                            }
                        }, handler)
                    } catch (failure: Throwable) {
                        finish(retire(image, Result.failure(failure)))
                        return@synchronized
                    }
                    if (System.nanoTime() - now >= HeldCopyNanos) {
                        finish(Result.failure(AssertionError("$phase PixelCopy request returned after the existing copy allowance")))
                    }
                }
            } catch (failure: Throwable) {
                finish(Result.failure(failure))
                frameBegan.countDown()
            }
        }
        var tree: ViewTreeObserver? = null
        val wasDrawingEnabled = HardwareRendererCompat.isDrawingEnabled()
        val outcome = runCatching {
            if (!wasDrawingEnabled) HardwareRendererCompat.setDrawingEnabled(true)
            rule.runOnUiThread {
                val decor = window.decorView
                check(decor.isHardwareAccelerated) { "$phase mapped Window cannot commit an accelerated frame" }
                val viewTree = decor.viewTreeObserver
                check(viewTree.isAlive) { "$phase has no live Window draw observer" }
                tree = viewTree
                viewTree.registerFrameCommitCallback(frameCallback)
                decor.invalidate()
            }
            try {
                rule.waitUntil("$phase registered Window frame is committed", HeldDrawMillis) {
                    frameBegan.count == 0L
                }
            } catch (timeout: ComposeTimeoutException) {
                throw AssertionError("$phase registered Window frame did not submit a PixelCopy request", timeout)
            }
            val ready = result.get()
            if (ready != null) {
                ready.getOrThrow()
            } else {
                val left = HeldCopyNanos - (System.nanoTime() - requestTime.get())
                check(left > 0 && copyDone.await(left, TimeUnit.NANOSECONDS)) {
                    "$phase Window PixelCopy completion was absent"
                }
                checkNotNull(result.get()) { "$phase Window PixelCopy completion was absent" }.getOrThrow()
            }
        }
        val drawRetirement = runCatching {
            synchronized(captureGate) { ended = true }
            val registeredTree = tree
            if (frameBegan.count != 0L && registeredTree != null) handler.post {
                if (registeredTree.isAlive) registeredTree.unregisterFrameCommitCallback(frameCallback)
            }
        }
        val rendererRestore = runCatching {
            if (!wasDrawingEnabled) HardwareRendererCompat.setDrawingEnabled(false)
        }
        val crop = outcome.getOrThrow()
        drawRetirement.getOrThrow()
        rendererRestore.getOrThrow()
        check(System.nanoTime() - requestTime.get() < HeldCopyNanos) {
            "$phase PixelCopy capture returned after the existing copy allowance"
        }
        return crop
    }

    private fun requireHeldTitleInkTransition(
        before: HeldTitleCrop, after: HeldTitleCrop, white: Int, mint: Int
    ): Int {
        assertEquals("Registered Shape title projection", before.projection, after.projection)
        check(white != mint && (white ushr 24) == 255 && (mint ushr 24) == 255) {
            "Expected two distinct opaque title colors"
        }
        val width = before.projection.titleInWindow.width
        val height = before.projection.titleInWindow.height
        check(width > 2 && height > 2 && width.toLong() * height <= MaxTitlePixels) { "Invalid title crop dimensions" }
        assertEquals("Before title pixels", width * height, before.argb.size)
        assertEquals("After title pixels", width * height, after.argb.size)
        fun isCore(pixels: IntArray, index: Int, color: Int): Boolean =
            pixels[index] == color && pixels[index - 1] == color && pixels[index + 1] == color &&
                pixels[index - width] == color && pixels[index + width] == color

        var oldCores = 0
        var wrongOldCores = 0
        var newCores = 0
        var unrelatedNewCores = 0
        for (y in 1 until height - 1) {
            for (x in 1 until width - 1) {
                val at = y * width + x
                val oldCore = isCore(before.argb, at, white)
                val newCore = isCore(after.argb, at, mint)
                if (oldCore) {
                    oldCores++
                    if (!newCore) wrongOldCores++
                }
                if (newCore) {
                    newCores++
                    if (!oldCore) unrelatedNewCores++
                }
            }
        }
        check(oldCores > 0) { "The actual unselected Shape title has no opaque EditorWhite ink cores" }
        check(wrongOldCores == 0) {
            "Shape title is missing EditorWhite-to-EditorMint cores: expected=$oldCores wrong=$wrongOldCores"
        }
        check(newCores > 0) { "The actual selected Shape title has no opaque EditorMint ink cores" }
        check(unrelatedNewCores == 0) {
            "Selected Shape title has unrelated EditorMint cores: expected=0 observed=$unrelatedNewCores"
        }
        return oldCores
    }

    private fun reportSyntheticTitleCrop(phase: String, crop: HeldTitleCrop, cores: Int) {
        val projection = crop.projection
        val window = projection.titleInWindow
        val image = Bitmap.createBitmap(crop.argb, window.width, window.height, Bitmap.Config.ARGB_8888)
        val bytes = try {
            ByteArrayOutputStream().use {
                check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) { "Could not encode the synthetic title crop" }
                it.toByteArray()
            }
        } finally {
            image.recycle()
        }
        check(bytes.size <= MaxTitlePngBytes) { "Synthetic title PNG exceeds the evidence byte bound: " + bytes.size }
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
        val chunks = Base64.encodeToString(bytes, Base64.NO_WRAP).chunked(1800)
        Log.i(HeldTitleEvidenceTag, "$phase title bytes=" + bytes.size + " sha256=$sha cores=$cores " +
            "originInWindow=" + projection.originInWindow + " rowInWindow=" + projection.rowInWindow +
            " titleInWindow=$window width=" + window.width + " height=" + window.height + " chunks=" + chunks.size)
        chunks.forEachIndexed { index, data ->
            Log.i(HeldTitleEvidenceTag, "$phase title chunk " + (index + 1) + "/" + chunks.size + " " + data)
        }
    }

    private companion object {
        const val HeldLayersViewport = "held-pro-landscape-viewport"
        const val HeldShapeRow = "pro-layer-0"
        const val HeldShapeTitle = "Shape layer 1"
        const val HeldTitleEvidenceTag = "GzHeldProTitle"
        const val HeldDrawMillis = 2_000L
        const val HeldDrawNanos = 2_000_000_000L
        const val HeldCopyNanos = 1_000_000_000L
        const val MaxTitlePixels = 65_536L
        const val MaxTitlePngBytes = 65_536
    }

    private fun chooseWorkspace(label: String) {
        rule.onNodeWithContentDescription("Choose editing workspace").performTouchInput { click(center) }
        tapText(label)
    }

    private fun waitForText(label: String) {
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText(label, substring = false).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun tapText(label: String, scroll: Boolean = false) {
        val node = rule.onNodeWithText(label, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().performTouchInput { click(center) }
    }
}
