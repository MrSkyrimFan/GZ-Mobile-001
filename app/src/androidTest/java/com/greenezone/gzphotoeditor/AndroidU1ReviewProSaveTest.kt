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
import android.view.PixelCopy
import android.view.ViewTreeObserver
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
        val entered = CompletableDeferred<ProjectSaveIntent>()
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
                                    check(entered.complete(intent)) { "Unexpected second inline Save entry" }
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
            fun seed(kind: String, activeTool: String) {
                val list = reachSeedAction(seedOwner, seedCutoff, "+ Add layer", null, seedInput) { observedProMount }
                reachSeedAction(seedOwner, seedCutoff, kind, list.deck, seedInput) { observedProMount }
                returnSeedLayers(seedOwner, seedCutoff, activeTool, seedInput) { observedProMount }
            }
            seed("Shape layer", "pro-tool-style")
            val appliedShape = awaitSeedLayer(seedOwner, seedCutoff, historyObservation, 1, ProLayerKind.SHAPE) {
                observedProMount
            }
            rule.onNodeWithText("Layers · Shape layer 1 · Shape", substring = false).assertIsDisplayed()
            seed("Adjustment layer", "pro-tool-grade")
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
            val create = runBlocking { entered.await() }
            assertEquals(ProjectSaveIntent.Create(name), create)
            fun requireHeld() {
                check(!release.isCompleted) { "The captured Create was already released" }
                assertEquals("Original Create stage lease still held", leasesBefore + 1,
                    runBlocking { nativeStore.outstandingStageLeasesForTest() })
                assertNull("The captured Create must stay unpublished", ProStore.loadNamed(context, name))
            }
            requireHeld()

            tapText("Cancel")
            rule.onNodeWithText(switchTitle, substring = false).assertDoesNotExist()
            rule.onNodeWithText("Photo Pro ▾", substring = false).assertIsDisplayed()
            val composeRoot = requireNotNull(shapeRow.fetchSemanticsNode().root as? ViewRootForTest)
            fun sample(phase: String): HeldLayersSample = rule.runOnUiThread {
                requireLiveCreate(phase, release.isCompleted)
                sampleHeldLayers(phase, activity, composeRoot, historyObservation)
            }
            fun capture(phase: String): Pair<HeldLayersSample, HeldTitleCrop> {
                requireHeld()
                val beforeImage = sample("$phase before render")
                val pixels = captureHeldTitleFromShapeRow(phase, beforeImage) {
                    requireLiveCreate("$phase at PixelCopy request", release.isCompleted)
                    sampleHeldLayers("$phase at PixelCopy request", activity, composeRoot, historyObservation)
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
            val atTouch = sample("Before selection dispatch")
            checkSameHeldLayersSurface("Before selection dispatch", before, atTouch)
            requireSelectionStart(atTouch, adjustmentId)
            assertEquals("Actual pre-touch session", prior, atTouch.observation.snapshot)
            rule.onNode(hasTestTag(HeldShapeRow) and SemanticsMatcher("same measured unselected Shape row") {
                it.root === composeRoot && it.id == atTouch.rowId && it.positionInRoot == atTouch.row.topLeft &&
                    it.boundsInRoot == atTouch.row && hasClickAction().matches(it) && isEnabled().matches(it) &&
                    !isSelected().matches(it)
            }).performTouchInput { click(center) }

            val (after, afterInk) = capture("After selection")
            requireSelectionResult(atTouch, after, shapeId)
            val changedTitleCores = requireHeldTitleInkTransition(
                beforeInk, afterInk, EditorWhite.toArgb(), EditorMint.toArgb())

            layerVisibility("Hide").performScrollTo().assertIsDisplayed().performTouchInput { click(center) }
            layerVisibility("Show").assertIsDisplayed()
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

    private class SeedTouch(val verify: (Offset) -> Unit) {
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
                    if (touch.pointer == null) {
                        check(change.changedToDownIgnoreConsumed()) { "The seeded action has no fresh DOWN" }
                        touch.verify(coords.localToRoot(change.position))
                        touch.pointer = change.id
                    } else {
                        check(!touch.completed && change.id == touch.pointer && change.changedToUpIgnoreConsumed()) {
                            "The seeded action lost its original pointer before UP"
                        }
                        touch.verify(coords.localToRoot(change.position))
                        touch.completed = true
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
        val scrollMax: Float?
    )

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

    private fun safeSeedViewport(owner: SeedOwner, deck: SemanticsNode): Rect {
        val view = owner.root.view
        val decor = owner.window.decorView
        val insets = checkNotNull(ViewCompat.getRootWindowInsets(view)) { "Seed window insets are absent" }
            .getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val decorLocation = IntArray(2).also(decor::getLocationOnScreen)
        val origin = IntArray(2).also(view::getLocationOnScreen)
        val screen = AndroidRect().also(view::getWindowVisibleDisplayFrame)
        val safe = Rect(
            (decorLocation[0] + insets.left).toFloat(), (decorLocation[1] + insets.top).toFloat(),
            (decorLocation[0] + decor.width - insets.right).toFloat(),
            (decorLocation[1] + decor.height - insets.bottom).toFloat()
        ).intersect(Rect(screen.left.toFloat(), screen.top.toFloat(), screen.right.toFloat(), screen.bottom.toFloat()))
            .translate(-Offset(origin[0].toFloat(), origin[1].toFloat()))
        return safe.intersect(owner.viewport.boundsInRoot).intersect(deck.boundsInRoot)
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
        return SeedRead.ready(seedTarget(current, deck, heading, action, title, range))
    }

    private fun seedTarget(
        owner: SeedOwner, container: SemanticsNode, heading: SemanticsNode?, action: SemanticsNode,
        title: SemanticsNode, range: ScrollAxisRange?
    ): SeedMeasure {
        val row = seedWhole(action)
        val text = seedWhole(title)
        val viewport = safeSeedViewport(owner, container)
        check(seedContains(row, text)) { "Seed label escaped its action row=$row label=$text" }
        val visible = seedContains(viewport, row) && seedContains(action.boundsInRoot, row) &&
            seedContains(title.boundsInRoot, text) && seedContains(viewport, action.touchBoundsInRoot) &&
            seedContains(action.touchBoundsInRoot, text)
        val scroll = range?.takeUnless { it.reverseScrolling }?.value?.invoke()
        val maximum = range?.takeUnless { it.reverseScrolling }?.maxValue?.invoke()
        return SeedMeasure(container, heading, action, title, row, text, viewport, visible, scroll, maximum)
    }

    private fun sameSeedSlot(before: SeedMeasure, after: SeedMeasure): Boolean =
        sameSeedNode(before.deck, after.deck) && sameSeedNode(before.action, after.action) &&
            sameSeedNode(before.title, after.title) && before.viewport == after.viewport &&
            if (before.heading == null || after.heading == null) before.heading == after.heading
            else sameSeedNode(before.heading, after.heading)

    private fun seedRevealDistance(label: String, sample: SeedMeasure): Float {
        val row = sample.row
        val viewport = sample.viewport
        check(!viewport.isEmpty && viewport.left <= row.left && viewport.right >= row.right) {
            "$label horizontal fit failed: row=$row deck=$viewport"
        }
        check(row.height <= viewport.height) { "$label is taller than its usable deck: row=$row deck=$viewport" }
        check(!seedContains(viewport, row)) { "$label is clipped within the usable deck: row=$row deck=$viewport" }
        val offset = checkNotNull(sample.scrollValue) { "$label deck has no forward vertical scroll range" }
        val maximum = checkNotNull(sample.scrollMax) { "$label deck has no vertical endpoint" }
        check(offset.isFinite() && maximum.isFinite() && offset >= 0f && offset <= maximum &&
            maximum < Int.MAX_VALUE.toFloat()) { "$label invalid or unmeasured scroll offset=$offset maximum=$maximum" }
        val first = maxOf(ceil(row.bottom - viewport.bottom), ceil(-offset))
        val last = minOf(floor(row.top - viewport.top), floor(maximum - offset))
        check(first <= last) { "$label vertical endpoint cannot reveal row=$row deck=$viewport offset=$offset maximum=$maximum" }
        return if (first > 0f) first else last.also { check(it < 0f) { "$label reveal distance is zero" } }
    }

    private fun reachSeedAction(
        owner: SeedOwner, cutoff: SeedCutoff, label: String, previousDeck: SemanticsNode?,
        input: SeedInput, liveMount: () -> Any?
    ): SeedMeasure {
        fun measure() = measureSeedAction(owner, label, previousDeck, liveMount())
        val original = awaitSeed(cutoff, label) { rule.runOnUiThread { measure() } }
        val admitted = if (original.visible) original else {
            check(previousDeck != null) { "$label layer-list action is clipped: row=" + original.row + " deck=" + original.viewport }
            val before = rule.runOnUiThread {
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
                    check(sameSeedSlot(before, after)) { "$label surface, target or deck changed through reveal" }
                    val value = checkNotNull(after.scrollValue) { "$label deck lost its scroll observation" }
                    val progress = value - offset
                    val expectedDirection = if (before.row.bottom > before.viewport.bottom) 1f else -1f
                    if (progress * expectedDirection <= 0f) {
                        return@runOnUiThread SeedRead.refused("no forward deck movement: before=$offset actual=$value")
                    }
                    check(before.row.translate(Offset(0f, -progress)) == after.row &&
                        before.label.translate(Offset(0f, -progress)) == after.label) {
                        "$label row or label did not follow the measured deck movement=$progress"
                    }
                    if (!after.visible) SeedRead.refused("moved but still clipped: row=" + after.row + " deck=" + after.viewport)
                    else SeedRead.ready(after)
                }
            }
        }

        return touchSeedAction(owner, cutoff, label, admitted, input, ::measure)
    }

    private data class SeedStrip(val node: SemanticsNode, val offset: Float?, val target: SeedMeasure?)

    private fun readSeedStrip(owner: SeedOwner, mount: Any?): SeedRead<SeedStrip> {
        check(mount === owner.mount) { "The keyed Pro mount changed before returning to Layers" }
        val actual = readSeedOwner(owner.activity, owner.root, mount, requireLayers = false)
        val current = actual.value ?: return SeedRead.refused(actual.reason)
        requireSameSeedOwner(owner, current)
        val nodes = seedNodes(current.root)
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
        return SeedRead.ready(SeedStrip(strip, offset, seedTarget(current, strip, null, tab, title, range)))
    }

    private fun returnSeedLayers(
        owner: SeedOwner, cutoff: SeedCutoff, activeTool: String, input: SeedInput, liveMount: () -> Any?
    ) {
        fun read() = readSeedStrip(owner, liveMount())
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
            val usable = safeSeedViewport(owner, strip.node)
            if (!seedContains(usable, whole) || !seedContains(peer.boundsInRoot, whole)) {
                return SeedRead.refused("the active seed peer is still clipped: peer=$whole strip=$usable")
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
                    if (at != null && at < requireNotNull(originalOffset) && target?.visible == true) SeedRead.ready(target)
                    else SeedRead.refused("no fitted Layers return after positioning: before=$originalOffset actual=$at")
                }
            }
        }
        touchSeedAction(owner, cutoff, "return to Layers", admitted, input) {
            val read = read()
            val target = read.value?.target ?: return@touchSeedAction SeedRead.refused(
                if (read.value == null) read.reason else "the Layers return target disappeared"
            )
            SeedRead.ready(target)
        }
    }

    private fun touchSeedAction(
        owner: SeedOwner, cutoff: SeedCutoff, label: String, admitted: SeedMeasure, input: SeedInput,
        measure: () -> SeedRead<SeedMeasure>
    ): SeedMeasure {
        fun fittedNow(): SeedMeasure {
            cutoff.check("$label fresh touch sample")
            val fresh = measure().requireReady()
            check(sameSeedSlot(admitted, fresh) && fresh.visible) { "$label lost its fully visible owned action" }
            cutoff.check("$label current touch sample")
            return fresh
        }

        val (dispatch, ticket) = rule.runOnUiThread {
            val fitted = fittedNow()
            val proof = SeedTouch { point ->
                val fresh = fittedNow()
                check(fitted.row == fresh.row && fitted.label == fresh.label &&
                    fitted.scrollValue == fresh.scrollValue) { "$label geometry changed after the touch was armed" }
                check(fresh.row.contains(point) && fresh.viewport.contains(point) &&
                    fresh.action.touchBoundsInRoot.contains(point)) { "$label touch point=$point is outside the admitted target" }
            }
            check(input.armed == null) { "A previous seed touch is still armed" }
            input.armed = proof
            fitted to proof
        }
        var failure: Throwable? = null
        try {
            rule.onNode(SemanticsMatcher("same measured seed action $label") {
                cutoff.remaining() > 0 && sameSeedNode(it, dispatch.action) && placedSeedNode(it, owner.root) &&
                    isEnabled().matches(it) && hasClickAction().matches(it) && it.boundsInRoot == dispatch.row
            }, useUnmergedTree = true).assertIsDisplayed().performTouchInput {
                cutoff.check("$label touch enqueue")
                click(center)
            }
        } catch (problem: Throwable) {
            failure = problem
        } finally {
            rule.runOnUiThread { input.armed = null }
        }
        ticket.failure?.let { first ->
            failure?.takeIf { it !== first }?.let(first::addSuppressed)
            throw first
        }
        failure?.let { throw it }
        check(ticket.completed) { "$label has no accepted owned DOWN and UP" }
        return dispatch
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
        val rowId: Int,
        val row: Rect,
        val visibility: Rect,
        val deck: Rect,
        val selected: Boolean,
        val title: HeldTitleProjection
    )

    @Suppress("DEPRECATION")
    private fun sampleHeldLayers(
        phase: String, activity: ComponentActivity, root: ViewRootForTest, history: HeldLayersObservation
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
            check(node.root === root && node.layoutInfo.isAttached && node.layoutInfo.isPlaced) {
                "$phase $tag is outside the placed Activity root"
            }
            return node
        }
        val viewport = single(HeldLayersViewport)
        val deck = single("pro-active-deck")
        val row = single(HeldShapeRow)
        val visibility = single("pro-layer-visibility-0")
        val density = view.resources.displayMetrics.density
        assertEquals("$phase compact width px", (320f * density).roundToInt().toFloat(), viewport.boundsInRoot.width, 0f)
        check(hasClickAction().matches(row) && isEnabled().matches(row)) { "$phase Shape row is not an enabled action" }
        check(hasContentDescription("Hide Shape layer 1", substring = false).matches(visibility)) {
            "$phase visibility sibling is not owned by the visible Shape layer"
        }

        fun whole(node: SemanticsNode): Rect {
            val position = node.positionInRoot
            return Rect(position.x, position.y, position.x + node.size.width, position.y + node.size.height)
        }
        val rowBounds = whole(row)
        val visibilityBounds = whole(visibility)
        val minimum = 48f * density
        assertTrue("$phase row minimum=$minimum px observed=$rowBounds",
            rowBounds.width >= minimum && rowBounds.height >= minimum)
        checkHeldLayerContains("$phase unclipped Shape row", row.boundsInRoot, rowBounds)
        checkHeldLayerContains("$phase unclipped visibility", visibility.boundsInRoot, visibilityBounds)
        val usableDeck = deck.boundsInRoot.intersect(viewport.boundsInRoot)
        checkHeldLayerContains("$phase active deck row", usableDeck, rowBounds)
        checkHeldLayerContains("$phase active deck visibility", usableDeck, visibilityBounds)
        check(!rowBounds.overlaps(visibilityBounds)) { "$phase Shape row and visibility overlap" }

        val insets = checkNotNull(ViewCompat.getRootWindowInsets(view)) { "$phase has no current window insets" }
            .getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val decorLocation = IntArray(2).also(decor::getLocationOnScreen)
        val screen = AndroidRect().also(view::getWindowVisibleDisplayFrame)
        val safe = Rect(
            (decorLocation[0] + insets.left).toFloat(),
            (decorLocation[1] + insets.top).toFloat(),
            (decorLocation[0] + decor.width - insets.right).toFloat(),
            (decorLocation[1] + decor.height - insets.bottom).toFloat()
        ).intersect(Rect(screen.left.toFloat(), screen.top.toFloat(), screen.right.toFloat(), screen.bottom.toFloat()))
        val origin = IntArray(2).also(view::getLocationOnScreen)
        val screenOffset = Offset(origin[0].toFloat(), origin[1].toFloat())
        checkHeldLayerContains("$phase safe Activity touch region", safe, rowBounds.translate(screenOffset))
        checkHeldLayerContains("$phase safe Activity visibility region", safe, visibilityBounds.translate(screenOffset))
        val titleProjection = heldTitleProjection(phase, root, row, rowBounds)
        val decorInWindow = IntArray(2).also(decor::getLocationInWindow)
        assertEquals("$phase Window decor origin x", 0, decorInWindow[0])
        assertEquals("$phase Window decor origin y", 0, decorInWindow[1])
        val windowExtent = IntRect(0, 0, decor.width, decor.height)
        return HeldLayersSample(observed, window, token, windowExtent, safe.translate(-screenOffset), screenOffset, row.id,
            rowBounds, visibilityBounds, deck.boundsInRoot, isSelected().matches(row), titleProjection)
    }

    private fun checkHeldLayerContains(label: String, outer: Rect, inner: Rect) {
        assertTrue("$label outer=$outer inner=$inner", !inner.isEmpty &&
            outer.left <= inner.left && outer.top <= inner.top && outer.right >= inner.right && outer.bottom >= inner.bottom)
    }

    private fun checkSameHeldLayersSurface(phase: String, before: HeldLayersSample, after: HeldLayersSample) {
        val left = before.observation.read
        val right = after.observation.read
        check(left.mountToken === right.mountToken && left.host === right.host && left.generation == right.generation) {
            "$phase held Layers mount changed"
        }
        check(before.window === after.window) { "$phase Activity Window changed" }
        assertEquals("$phase Activity window", before.windowToken, after.windowToken)
        assertEquals("$phase Window extent", before.windowExtent, after.windowExtent)
        assertEquals("$phase safe Activity viewport", before.visibleWindow, after.visibleWindow)
        assertEquals("$phase Activity screen origin", before.screenOrigin, after.screenOrigin)
        assertEquals("$phase Shape row semantic identity", before.rowId, after.rowId)
        assertEquals("$phase Shape row bounds", before.row, after.row)
        assertEquals("$phase Shape visibility bounds", before.visibility, after.visibility)
        assertEquals("$phase active deck bounds", before.deck, after.deck)
        assertEquals("$phase owned title and PixelCopy projection", before.title, after.title)
        val prior = before.observation.snapshot
        val next = after.observation.snapshot
        check(prior.ownerId == next.ownerId && prior.workId == next.workId) { "$phase held workspace owner changed" }
        assertEquals("$phase content revision", prior.contentRevision, next.contentRevision)
        assertEquals("$phase source revision", prior.sourceRevision, next.sourceRevision)
        check(prior.document === next.document) { "$phase applied document identity changed" }
        assertEquals("$phase Reset", prior.resetDocument, next.resetDocument)
    }

    private fun requireLiveCreate(phase: String, released: Boolean) {
        check(!released) { "$phase observed a released Create" }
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
        assertEquals("One real row touch selected the Shape ID", target, next.selectedLayerId)
        check(after.selected) { "The live Shape row did not display selection" }
        assertEquals("Selection preserves exact ordered Undo", prior.undo, next.undo)
        assertEquals("Selection preserves exact ordered Redo", prior.redo, next.redo)
    }

    private data class HeldTitleProjection(
        val nodeId: Int,
        val originInWindow: IntOffset,
        val rowInWindow: IntRect,
        val titleInWindow: IntRect
    )

    private data class HeldTitleCrop(val projection: HeldTitleProjection, val argb: IntArray)

    private fun heldTitleProjection(
        phase: String, root: ViewRootForTest, row: SemanticsNode, rowBounds: Rect
    ): HeldTitleProjection {
        val unmerged = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false, skipDeactivatedNodes = true)
        val shapeTitles = unmerged.filter { candidate ->
            hasText(HeldShapeTitle, substring = false).matches(candidate) &&
                generateSequence(candidate.parent) { it.parent }.any { it.id == row.id }
        }
        check(shapeTitles.size == 1) { "$phase owned Shape title count expected=1 observed=" + shapeTitles.size }
        val title = shapeTitles.single()
        check(title.root === root && title.layoutInfo.isAttached && title.layoutInfo.isPlaced) {
            "$phase Shape title is outside the placed Activity root"
        }
        val start = title.positionInRoot
        val whole = Rect(start.x, start.y, start.x + title.size.width, start.y + title.size.height)
        checkHeldLayerContains("$phase unclipped Shape title", title.boundsInRoot, whole)
        checkHeldLayerContains("$phase Shape title inside the owned row", rowBounds, whole)
        val origin = IntArray(2).also(root.view::getLocationInWindow)
        val offset = IntOffset(origin[0], origin[1])
        // Compose UI Test rounds each edge in root space, then offsets by the actual Window origin.
        val rowPixels = heldWindowPixels(row.boundsInRoot, offset)
        val titlePixels = heldWindowPixels(title.boundsInRoot, offset)
        check(titlePixels.width > 2 && titlePixels.height > 2) {
            "$phase Shape title has no interior pixels: title=$titlePixels"
        }
        check(rowPixels.left <= titlePixels.left && rowPixels.top <= titlePixels.top &&
            rowPixels.right >= titlePixels.right && rowPixels.bottom >= titlePixels.bottom) {
            "$phase PixelCopy row=$rowPixels does not enclose title=$titlePixels"
        }
        return HeldTitleProjection(title.id, offset, rowPixels, titlePixels)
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
