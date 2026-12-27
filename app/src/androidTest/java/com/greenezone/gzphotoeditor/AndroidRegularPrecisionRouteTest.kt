package com.greenezone.gzphotoeditor

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect as WindowRect
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.provider.MediaStore
import android.util.Log
import android.view.PixelCopy
import android.view.View
import android.view.ViewOverlay
import android.view.ViewTreeObserver
import android.view.Window
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.text.Paragraph
import androidx.compose.ui.text.ParagraphIntrinsics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.resolveDefaults
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.DevelopControl
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditDocumentCodec
import com.greenezone.gzphotoeditor.editor.EditHistory
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.NativeRegularDevelopTarget
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeRegularViewport
import com.greenezone.gzphotoeditor.editor.NativeWorkCatalog
import com.greenezone.gzphotoeditor.editor.NativeWorkFailure
import com.greenezone.gzphotoeditor.editor.NativeWorkLoaded
import com.greenezone.gzphotoeditor.editor.NativeWorkMode
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.NativeWorkState
import com.greenezone.gzphotoeditor.editor.NativeWorkStore
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingImageRecipe
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.ProjectSaveIntent
import com.greenezone.gzphotoeditor.editor.ProjectSaveResult
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularDetailEdits
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.RegularDevelopSource
import com.greenezone.gzphotoeditor.editor.RegularPortablePhotoRecipe
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.editor.RegularPerspectiveEdits
import com.greenezone.gzphotoeditor.ui.EditTab
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularPrecisionRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val target get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun compactOrdinaryAndNativeAdjustmentsKeepReachableResetAutoToneAndUndo() {
        runCompactRoute(measureLooks = false)
    }

    @Test fun ordinaryLooksMeasuresDisjointHardwareWindowBeforeTouch() {
        val receipt = checkNotNull(runCompactRoute(measureLooks = true))
        receipt.reportBeforeSelectorReturn()
    }

    private fun runCompactRoute(measureLooks: Boolean): CompactLooksReceipt? {
        var looksReceipt: CompactLooksReceipt? = null
        for (native in if (measureLooks) listOf(false) else listOf(false, true)) {
            val route = if (native) "Native" else "Ordinary"
            val custody = CompactRetirement(target, route) { remainingMillis, ready ->
                compose.waitUntil(remainingMillis) { ready() }
            }
            try {
                val fixture = WorkspaceFixture(custody.target, custody)
                val bytes = compactToneSource(if (native) 16 else 8)
                val source = fixture.createMedia("compact-tone", bytes)
                val identity = if (native) RegularPrecisionSource.Identity(sha256(bytes), bytes.size.toLong(), 16, 16)
                    else null
                val pickers = EditorPickers()
                custody.launch().let { host ->
                    val hostTag = "compact-adjustment-host"
                    val controlsTag = "regular-compact-controls"
                    val summary = hasTestTag("regular-adjustment-summary")
                    class ChipHost(
                        val style: androidx.compose.ui.text.TextStyle,
                        val direction: androidx.compose.ui.unit.LayoutDirection,
                        val resolver: androidx.compose.ui.text.font.FontFamily.Resolver,
                        val density: Density
                    )
                    lateinit var chipHost: ChipHost
                    var mountedDensity = 0f
                    var mountedFontScale = 0f
                    lateinit var activity: MainActivity
                    var looksAttachment: CompactProbeAttachment? = null
                    custody.install(host) { originalActivity ->
                        activity = originalActivity
                        val storage = fixture.contextFor(activity)
                        activity.setContent {
                            val density = LocalDensity.current.density
                            CompositionLocalProvider(LocalContext provides storage,
                                LocalActivityResultRegistryOwner provides pickers,
                                LocalDensity provides Density(density, fontScale = 2f)) {
                                val actualDensity = LocalDensity.current
                                SideEffect {
                                    mountedDensity = actualDensity.density
                                    mountedFontScale = actualDensity.fontScale
                                }
                                MaterialTheme(colorScheme = darkColorScheme()) {
                                    val inherited = ChipHost(
                                        androidx.compose.material3.LocalTextStyle.current,
                                        androidx.compose.ui.platform.LocalLayoutDirection.current,
                                        androidx.compose.ui.platform.LocalFontFamilyResolver.current,
                                        LocalDensity.current
                                    )
                                    SideEffect { chipHost = inherited }
                                    val hostModifier = Modifier.requiredSize(320.dp, 360.dp).testTag(hostTag)
                                    val mountedHostModifier = if (measureLooks) {
                                        val composeView = LocalView.current
                                        hostModifier.onGloballyPositioned { coordinates ->
                                            looksAttachment = CompactProbeAttachment(composeView, coordinates)
                                        }
                                    } else hostModifier
                                    Box(mountedHostModifier) {
                                        PhotoEditorScreen(recoverStandaloneRegular = true, producerLifetime = custody.lifetime)
                                    }
                                }
                            }
                        }
                    }

                    val compactNode = compose.onNodeWithTag(hostTag, useUnmergedTree = true).fetchSemanticsNode()
                    fun ownsNode(node: SemanticsNode) = node.id == compactNode.id &&
                        node.layoutInfo === compactNode.layoutInfo && node.layoutInfo.coordinates.isAttached
                    val compactOwner = hasTestTag(hostTag) and SemanticsMatcher("original compact host") { node -> ownsNode(node) }
                    fun currentHost(): Boolean {
                        val nodes = compose.onAllNodes(hasTestTag(hostTag), useUnmergedTree = true).fetchSemanticsNodes()
                        return nodes.size == 1 && ownsNode(nodes.single())
                    }

                    class Observation(val phase: String) {
                        private val started = System.nanoTime()
                        private var first: String? = null
                        private var latestRefusal: String? = null
                        private var last: String? = null
                        private var samples = 0
                        private fun elapsed() = System.nanoTime() - started
                        fun deadlineNs() = started + 15_000_000_000L
                        fun context() = "$route $phase samples=$samples first refusal=" +
                            (first ?: "none") + ", latest refusal=" + (latestRefusal ?: "none") +
                            ", last=" + (last ?: "no sample") + ", elapsedNs=" + elapsed()
                        fun timely(point: String) {
                            if (elapsed() >= 15_000_000_000L) throw AssertionError("Late $route $phase at $point")
                        }
                        fun observe(match: Boolean, terms: String): Boolean {
                            samples++
                            last = "match=$match $terms"
                            if (!match) {
                                if (first == null) first = last
                                latestRefusal = last
                            }
                            timely("sample $samples")
                            return match
                        }
                        fun returned() {
                            timely("return")
                            check(samples != 0) { "$route $phase returned without an observation" }
                        }
                    }
                    fun <T> bounded(phase: String, read: (Observation) -> T): T {
                        val observation = Observation(phase)
                        try {
                            val result = read(observation)
                            observation.returned()
                            return result
                        } catch (failure: Throwable) {
                            failure.addSuppressed(AssertionError(observation.context()))
                            throw failure
                        }
                    }
                    fun awaitUi(phase: String, read: () -> Pair<Boolean, String>) {
                        bounded(phase) { observation ->
                            compose.waitUntil(15_000) {
                                observation.timely("before UI sample")
                                val (match, terms) = read()
                                observation.observe(match, terms)
                            }
                        }
                    }
                    fun observedState(
                        phase: String,
                        definitive: (NativeRegularState) -> Boolean = { false },
                        read: (NativeRegularState) -> Pair<Boolean, String>
                    ): NativeRegularState = bounded(phase) { observation ->
                        awaitRegular(fixture.store) { sample ->
                            val (match, terms) = read(sample)
                            val accepted = observation.observe(match, terms)
                            if (!accepted && definitive(sample)) throw AssertionError("Wrong $phase at publication: $terms")
                            accepted
                        }
                    }
                    fun documentTerms(expected: EditDocument, actual: EditDocument) =
                        "documentEqual=${expected == actual}, expected/actual exposure=${expected.grade.exposure}/${actual.grade.exposure}" +
                            ", contrast=${expected.grade.contrast}/${actual.grade.contrast}" +
                            ", highlights=${expected.grade.highlights}/${actual.grade.highlights}" +
                            ", shadows=${expected.grade.shadows}/${actual.grade.shadows}" +
                            ", precisionToneEqual=${expected.precisionTone == actual.precisionTone}" +
                            ", shadowsEv=${expected.precisionTone.shadowsEv}/${actual.precisionTone.shadowsEv}" +
                            ", mirror=${expected.mirrored}/${actual.mirrored}"

                    fun status(label: String) {
                        // The transient notice belongs to the compact host, outside the action controls.
                        val notice = hasText(label, substring = false) and hasAnyAncestor(compactOwner) and
                            !hasAnyAncestor(hasTestTag(controlsTag)) and !hasAnyAncestor(hasClickAction()) and
                            !hasClickAction() and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult)
                        awaitUi("status $label") {
                            val count = compose.onAllNodes(notice, useUnmergedTree = true).fetchSemanticsNodes().size
                            val attached = currentHost()
                            (attached && count == 1) to "currentHost=$attached, exact notices expected=1 actual=$count"
                        }
                    }

                    val open = if (native) "Open 16-bit PNG…" else "New Photo"
                    compose.onNodeWithTag("workspace-options").assertIsDisplayed().assertIsEnabled()
                        .performTouchInput { click(center) }
                    val command = compose.onNodeWithText(open, substring = false)
                    if (!command.isDisplayed()) command.performScrollTo()
                    command.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    bounded("$open photo result") { observation ->
                        var delivered = false
                        compose.waitUntil(15_000) {
                            observation.timely("before picker")
                            val sameHost = currentHost()
                            host.onActivity { current ->
                                val mounted = sameHost && compactNode.layoutInfo.coordinates.isAttached
                                val same = current === activity
                                val attached = current.window.decorView.isAttachedToWindow
                                val live = !current.isFinishing && !current.isDestroyed
                                val focused = current.hasWindowFocus()
                                val ready = pickers.photoReady
                                val launches = pickers.photoLaunches
                                val original = pickers.originalReady
                                val calibration = pickers.calibrationReady
                                val destination = pickers.destinationReady
                                val destinations = pickers.destinationLaunches
                                val rival = original || calibration || destination || destinations != 0
                                val match = mounted && same && attached && live && focused && ready &&
                                    launches == 1 && !rival && !delivered
                                val terms = "currentHost=$mounted sameActivity=$same attached=$attached live=$live focused=$focused " +
                                    "photoReady=$ready launches=$launches/1 original=$original calibration=$calibration " +
                                    "destination=$destination destinationLaunches=$destinations/0 delivered=$delivered"
                                observation.observe(match, terms)
                                check(!rival && launches <= 1 && !delivered) { "Conflicting picker: $terms" }
                                if (match) {
                                    observation.timely("before photo delivery")
                                    delivered = true
                                    pickers.deliverPhoto(source)
                                    observation.timely("after photo delivery")
                                    val pending = pickers.photoReady
                                    val total = pickers.photoLaunches
                                    val extraOriginal = pickers.originalReady
                                    val extraCalibration = pickers.calibrationReady
                                    val extraDestination = pickers.destinationReady
                                    val destinationCount = pickers.destinationLaunches
                                    val consumed = !pending && total == 1 && !extraOriginal && !extraCalibration &&
                                        !extraDestination && destinationCount == 0
                                    check(observation.observe(consumed,
                                        "delivered=true pending=$pending launches=$total/1 original=$extraOriginal " +
                                            "calibration=$extraCalibration destination=$extraDestination count=$destinationCount/0")) {
                                        "Expected the sole photo result to be consumed"
                                    }
                                }
                            }
                            observation.timely("picker UI return")
                            delivered
                        }
                    }
                    status("Media opened")
                    val initial = observedState("initial media", definitive = { it.uri == source }) { sample ->
                        val uri = sample.uri == source
                        val precision = sample.precision == identity
                        val expected = EditDocument()
                        val owner = sample.ownerId.isNotBlank() && sample.sourceId == sample.ownerId
                        val entry = sample.entry == expected
                        val clean = sample.clean == expected
                        val reset = sample.reset == expected
                        val history = sample.history == EditHistory()
                        val unsaved = sample.savedRef == null
                        val png = sample.precisionFormat == RegularPrecisionFormat.PNG16
                        val proof = sample.ordinaryOriginalProof != null
                        val valid = uri && owner && sample.sourceRevision == 0L && sample.contentRevision == 1L &&
                            entry && clean && reset && history && unsaved && precision && png && (!native || !proof) &&
                            sample.document == expected
                        valid to ("uriEqual=$uri nonblankOwnerIsSource=$owner sourceRevision=${sample.sourceRevision}/0 " +
                            "contentRevision=${sample.contentRevision}/1 entryDefault=$entry cleanDefault=$clean " +
                            "resetDefault=$reset emptyHistory=$history undo=${sample.history.undo.size}/0 " +
                            "redo=${sample.history.redo.size}/0 unsaved=$unsaved formatPNG16=$png " +
                            "ordinaryProofPresent=$proof precisionEqual=$precision expected/actual precision present=" +
                            "${identity != null}/${sample.precision != null} " + documentTerms(expected, sample.document))
                    }

                    val compact = compose.onNodeWithTag(hostTag).fetchSemanticsNode().boundsInRoot
                    val (density, fontScale) = compose.runOnIdle { mountedDensity to mountedFontScale }
                    val expectedHost = chipHost
                    assertEquals("$route width", 320f * density, compact.width, 1f)
                    assertEquals("$route height", 360f * density, compact.height, 1f)
                    assertEquals("$route font scale", 2f, fontScale, 0f)
                    val minTouch = 48f * density

                    fun measuredArea(label: String, node: SemanticsNode, requireUnclipped: Boolean): Rect {
                        val controls = compose.onNodeWithTag(controlsTag).fetchSemanticsNode().boundsInRoot
                        val header = compose.onNodeWithTag("workspace-header").fetchSemanticsNode().boundsInRoot
                        val tools = compose.onNodeWithTag("workspace-tools-bar").fetchSemanticsNode().boundsInRoot
                        assertFalse("$route Controls overlap the header", controls.overlaps(header))
                        assertFalse("$route Controls overlap the Tools bar", controls.overlaps(tools))
                        val scrollParents = generateSequence(node.parent) { it.parent }
                            .filter {
                                SemanticsProperties.HorizontalScrollAxisRange in it.config ||
                                    SemanticsProperties.VerticalScrollAxisRange in it.config
                            }.toList()
                        val hit = scrollParents.fold(node.touchBoundsInRoot.intersect(compact).intersect(controls)) {
                                area, parent ->
                            val clip = parent.boundsInRoot
                            val horizontal = SemanticsProperties.HorizontalScrollAxisRange in parent.config
                            val vertical = SemanticsProperties.VerticalScrollAxisRange in parent.config
                            area.intersect(Rect(
                                if (horizontal) clip.left else area.left, if (vertical) clip.top else area.top,
                                if (horizontal) clip.right else area.right, if (vertical) clip.bottom else area.bottom
                            ))
                        }
                        val visual = node.boundsInRoot
                        assertTrue("$route $label measured ${node.size}; clipped=$visual, touch=${node.touchBoundsInRoot}, " +
                            "reachable=$hit, controls=$controls", node.size.width + 1f >= minTouch &&
                            node.size.height + 1f >= minTouch && hit.width + 1f >= minTouch &&
                            hit.height + 1f >= minTouch && hit.contains(visual.center))
                        if (requireUnclipped) {
                            val origin = node.positionInRoot
                            val measured = Rect(origin.x, origin.y,
                                origin.x + node.size.width, origin.y + node.size.height)
                            val visible = measured.intersect(visual).intersect(hit)
                            assertTrue("$route $label measured=$measured, visible=$visible, controls=$controls",
                                visible.width + 1f >= measured.width &&
                                    visible.height + 1f >= measured.height && visible.contains(measured.center))
                            return visible
                        }
                        return hit
                    }

                    fun reachable(
                        label: String,
                        target: SemanticsNodeInteraction,
                        requireUnclipped: Boolean = false
                    ): Rect {
                        target.performScrollTo().assertIsDisplayed().assertIsEnabled()
                        return measuredArea(label, target.fetchSemanticsNode(), requireUnclipped)
                    }

                    fun pointer(label: String, target: SemanticsNodeInteraction) {
                        val hit = reachable(label, target)
                        compose.onRoot().performTouchInput { click(Offset(hit.center.x, hit.bottom - 4f * density)) }
                    }

                    fun readable(text: String, container: SemanticsMatcher = summary, verifyValueInk: Boolean = false) {
                        val node = compose.onNode(hasText(text, substring = false) and hasAnyAncestor(container),
                            useUnmergedTree = true).performScrollTo().assertIsDisplayed()
                        val mounted = node.fetchSemanticsNode()
                        val hostNode = compose.onNodeWithTag(hostTag)
                        val hostBounds = hostNode.fetchSemanticsNode().boundsInRoot
                        val dockBounds = compose.onNodeWithTag(controlsTag).fetchSemanticsNode().boundsInRoot
                        val origin = mounted.positionInRoot
                        val measured = Rect(origin.x, origin.y, origin.x + mounted.size.width, origin.y + mounted.size.height)
                        val visible = mounted.boundsInRoot.intersect(hostBounds).intersect(dockBounds)
                        assertTrue("$route $text layout must be visible in the controls: measured=$measured visible=$visible",
                            !visible.isEmpty && visible.left <= measured.left + 1f &&
                                visible.top <= measured.top + 1f && visible.right >= measured.right - 1f &&
                                visible.bottom >= measured.bottom - 1f)
                        if (verifyValueInk) {
                            val layouts = mutableListOf<TextLayoutResult>()
                            node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
                                assertTrue("$route $text supplies the mounted text style", it(layouts))
                            }
                            assertCompactValueInk(route, text, layouts.single(), origin, visible, hostBounds,
                                hostNode.captureToImage().toPixelMap())
                        }
                    }

                    fun revision(previous: NativeRegularState, expected: EditDocument): NativeRegularState {
                        val next = observedState("content revision from ${previous.contentRevision}", definitive = {
                            it.ownerId == initial.ownerId && it.contentRevision == previous.contentRevision + 1
                        }) { sample ->
                            val owner = sample.ownerId == initial.ownerId
                            val revision = previous.contentRevision + 1
                            (owner && sample.contentRevision == revision && sample.document == expected) to
                                ("sameInitialOwner=$owner expected/actual revision=$revision/${sample.contentRevision} " +
                                    documentTerms(expected, sample.document))
                        }
                        assertTrue("The source URI changed", initial.uri == next.uri)
                        assertEquals(initial.sourceId, next.sourceId)
                        assertEquals(initial.sourceRevision, next.sourceRevision)
                        assertEquals(initial.precision, next.precision)
                        assertEquals(initial.precisionFormat, next.precisionFormat)
                        assertEquals(initial.ordinaryOriginalProof, next.ordinaryOriginalProof)
                        assertEquals(initial.savedRef, next.savedRef)
                        assertEquals(initial.entry, next.entry)
                        assertEquals(initial.clean, next.clean)
                        assertEquals(initial.reset, next.reset)
                        return next
                    }

                    fun selectedNode(node: SemanticsNode) =
                        SemanticsProperties.Selected in node.config && node.config[SemanticsProperties.Selected]

                    fun exclusive(
                        rail: SemanticsMatcher, item: SemanticsMatcher, unmerged: Boolean
                    ): Pair<Boolean, String> {
                        // Off-screen lazy items may be absent. Check every currently mounted action.
                        val rows = compose.onAllNodes(rail, useUnmergedTree = unmerged).fetchSemanticsNodes().size
                        val actions = compose.onAllNodes(hasClickAction() and hasAnyAncestor(rail),
                            useUnmergedTree = unmerged).fetchSemanticsNodes()
                        val targets = actions.filter { item.matches(it) }
                        val chosen = targets.singleOrNull()
                        val enabled = chosen != null && SemanticsProperties.Disabled !in chosen.config
                        val selected = chosen != null && selectedNode(chosen)
                        val peers = actions.filter { it.id != chosen?.id }
                        val selectedPeers = peers.count { selectedNode(it) }
                        val valid = rows == 1 && enabled && selected && peers.isNotEmpty() && selectedPeers == 0
                        return valid to ("rails=$rows/1 matches=${targets.size}/1 selected=$selected enabled=$enabled " +
                            "peers=${peers.size} selectedPeers=$selectedPeers/0")
                    }

                    if (!native) {
                        val strip = hasTestTag("photo-tools") and hasAnyAncestor(compactOwner)
                        val dock = hasTestTag(controlsTag) and hasAnyAncestor(compactOwner)
                        fun revealTab(tab: EditTab): SemanticsNodeInteraction {
                            compose.onNode(strip).performScrollTo().performScrollToIndex(tab.ordinal)
                            return compose.onNode(hasText(tab.title, substring = false) and hasClickAction() and
                                hasAnyAncestor(strip)).performScrollTo().assertIsDisplayed().assertIsEnabled()
                        }
                        fun scrollRange() = compose.onNode(dock).fetchSemanticsNode()
                            .config[SemanticsProperties.VerticalScrollAxisRange]

                        revealTab(EditTab.LIGHT).performTouchInput { click(center) }.assertIsSelected()
                        val color = revealTab(EditTab.COLOR)
                        val scrolled = scrollRange()
                        assertTrue("Light must be scrolled to reach Color", scrolled.value() > 0f)
                        color.performTouchInput { click(center) }

                        // Check the new dock before any helper scrolls it. Both tools have overflow,
                        // so merely clamping the old offset cannot account for a reset to zero.
                        val whiteBalance = hasText("Auto white balance", substring = false) and hasAnyAncestor(dock)
                        val colorTop = compose.onNode(whiteBalance)
                        awaitUi("Color opens at top") {
                            val range = scrollRange()
                            val maximum = range.maxValue()
                            val offset = range.value()
                            val (chosen, tabs) = exclusive(strip, hasText(EditTab.COLOR.title, substring = false), false)
                            val matches = compose.onAllNodes(whiteBalance).fetchSemanticsNodes()
                            val command = matches.singleOrNull()
                            val visible = command != null && colorTop.isDisplayed()
                            val enabled = command != null && SemanticsProperties.Disabled !in command.config
                            val actionable = command != null && hasClickAction().matches(command)
                            val attached = currentHost()
                            (attached && chosen && maximum > 0f && offset == 0f && visible && enabled && actionable) to
                                ("currentHost=$attached max=$maximum (>0) offset=$offset (=0) $tabs " +
                                    "Auto white balance matches=${matches.size}/1 visible=$visible enabled=$enabled click=$actionable")
                        }
                        colorTop.assertIsDisplayed().assertIsEnabled()
                        revealTab(EditTab.LIGHT).performTouchInput { click(center) }.assertIsSelected()
                    }
                    val slider = compose.onNodeWithContentDescription("Adjust Exposure", substring = false)
                    val controls = hasTestTag(controlsTag)
                    val reset = compose.onNode(hasText("Reset", substring = false) and hasClickAction() and
                        hasAnyAncestor(controls))
                    val auto = if (native) compose.onNodeWithTag("regular-develop-auto-tone")
                        else compose.onNode(hasText("Auto tone", substring = false) and hasClickAction() and
                            hasAnyAncestor(controls))
                    val undo = compose.onNodeWithContentDescription("Undo")
                    readable("Exposure")
                    readable("+0.00", verifyValueInk = true)
                    reachable("Exposure slider", slider, requireUnclipped = true)
                    slider.performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(1f)) }
                    val exposedDocument = initial.document.copy(grade = initial.document.grade.copy(exposure = 1f))
                    val exposed = revision(initial, exposedDocument)
                    assertEquals(initial.history.undo + initial.document, exposed.history.undo)
                    assertTrue(exposed.history.redo.isEmpty())
                    readable("+1.00", verifyValueInk = true)

                    readable("Reset", controls)
                    pointer("Reset", reset)
                    val resetState = revision(exposed, initial.document)
                    assertEquals(exposed.history.undo + exposed.document, resetState.history.undo)
                    assertTrue(resetState.history.redo.isEmpty())

                    if (!native) {
                        val header = hasTestTag("workspace-header")
                        val headerBounds = compose.onNode(header).fetchSemanticsNode().boundsInRoot.intersect(compact)
                        val exactUndo = compose.onNode(hasContentDescription("Undo", substring = false) and
                            hasAnyAncestor(header)).performScrollTo().assertIsDisplayed().assertIsEnabled()
                        val undoNode = exactUndo.fetchSemanticsNode()
                        assertEquals(undoNode.id, undo.fetchSemanticsNode().id)
                        val undoHit = undoNode.touchBoundsInRoot.intersect(headerBounds)
                        val tap = undoNode.boundsInRoot.center
                        assertTrue("Ordinary Undo needs a reachable 48dp target in $headerBounds; hit=$undoHit",
                            undoHit.width + 1f >= minTouch && undoHit.height + 1f >= minTouch && undoHit.contains(tap))
                        val redo = compose.onNode(hasContentDescription("Redo", substring = false) and
                            hasAnyAncestor(header))
                        if (redo.isDisplayed()) {
                            val redoHit = redo.fetchSemanticsNode().touchBoundsInRoot.intersect(headerBounds)
                            assertFalse("Ordinary Undo must stay clear of visible Redo $redoHit", undoHit.overlaps(redoHit))
                        }
                    }

                    undo.performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    val restored = revision(resetState, exposedDocument)
                    assertEquals(exposed.history.undo, restored.history.undo)
                    assertEquals(listOf(resetState.document), restored.history.redo)
                    undo.performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    val neutral = revision(restored, initial.document)
                    assertEquals(initial.history.undo, neutral.history.undo)
                    assertEquals(2, neutral.history.redo.size)

                    fun exposure() = slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
                    fun exactBranch(phase: String, expected: NativeRegularState) {
                        val first = observedState(phase) { sample ->
                            true to "first state equal=${sample == expected} sameOwner=${sample.ownerId == expected.ownerId}"
                        }
                        assertEquals(phase, expected, first)
                        assertPrecisionSourceBytes(source, bytes)
                    }
                    if (!native) {
                        val redo = compose.onNodeWithContentDescription("Redo", substring = false)
                        reachable("Neutral Exposure", slider, requireUnclipped = true)
                        val beforeReset = slider.fetchSemanticsNode()
                        val retained = requireNotNull(beforeReset.config[SemanticsActions.SetProgress].action)
                        pointer("Neutral Reset", reset)
                        compose.runOnIdle { retained(.625f) }
                        assertEquals("Retired progress after neutral Reset", 0f, exposure(), 0f)
                        assertNotEquals("Reset must retire the previous slider", beforeReset.id, slider.fetchSemanticsNode().id)
                        undo.assertIsNotEnabled()
                        redo.assertIsEnabled()
                        assertEquals(listOf(resetState.document, exposedDocument), neutral.history.redo)
                        exactBranch("Neutral Reset retained both Redos", neutral)
                    }

                    val sliderBounds = reachable("Exposure slider", slider, requireUnclipped = true)
                    // Start inside the upper edge, above the painted thumb and track.
                    val edgeY = sliderBounds.top + 4f * density
                    compose.onRoot().performTouchInput {
                        swipe(
                            start = Offset(sliderBounds.center.x, edgeY),
                            end = Offset(sliderBounds.right - 2f * density, edgeY),
                            durationMillis = 600L
                        )
                    }
                    val edgeDocument = initial.document.copy(grade = initial.document.grade.copy(exposure = 2f))
                    val edge = revision(neutral, edgeDocument)
                    assertEquals(neutral.history.undo + neutral.document, edge.history.undo)
                    assertTrue(edge.history.redo.isEmpty())
                    if (!native) {
                        fun returnToMaximum(phase: String, retired: ((Float) -> Boolean)?): (Float) -> Boolean {
                            val receiver = slider.performScrollTo().assertIsDisplayed().assertIsEnabled().fetchSemanticsNode()
                            val area = measuredArea(phase, receiver, requireUnclipped = true)
                            val action = requireNotNull(receiver.config[SemanticsActions.SetProgress].action)
                            // Material can expand semantics beyond the layout that receives DOWN.
                            val layout = receiver.layoutInfo
                            val input = layout.coordinates
                            assertTrue("$phase detached input", input.isAttached)
                            val origin = input.positionInRoot()
                            val size = input.size
                            val full = Rect(origin.x, origin.y, origin.x + size.width, origin.y + size.height)
                            val clipped = input.boundsInRoot()
                            val window = input.findRootCoordinates().boundsInRoot()
                            val visible = full.intersect(clipped).intersect(area).intersect(window)
                            assertTrue("$phase input=$full clipped=$clipped reachable=$visible",
                                full.width > 2f && full.height > 2f &&
                                    visible.width + 1f >= full.width && visible.height + 1f >= full.height)
                            val start = Offset(full.left + full.width * .875f, full.center.y)
                            val nearer = Offset(full.left + full.width * .75f, full.center.y)
                            val middle = full.center
                            for (point in listOf(start, nearer, middle)) {
                                assertTrue("$phase input point $point outside $visible",
                                    full.contains(point) && visible.contains(point))
                            }
                            // Only the captured return may overshoot the input within the visible control.
                            val end = Offset(area.right - 2f * density, middle.y)
                            assertTrue("$phase return $end outside $area or $window", area.contains(end) && window.contains(end))

                            fun checkHeldReceiver() {
                                val current = slider.assertIsDisplayed().assertIsEnabled().fetchSemanticsNode()
                                assertEquals("$phase changed receiver during drag", receiver.id, current.id)
                                assertTrue("$phase replaced input layout", current.layoutInfo === layout)
                                val heldInput = current.layoutInfo.coordinates
                                assertTrue("$phase replaced input coordinates", heldInput === input)
                                assertTrue("$phase detached held input", input.isAttached && heldInput.isAttached)
                                assertEquals("$phase moved input", origin, heldInput.positionInRoot())
                                assertEquals("$phase resized input", size, heldInput.size)
                                assertEquals("$phase clipped input", clipped, heldInput.boundsInRoot())
                                assertEquals("$phase changed root", window, heldInput.findRootCoordinates().boundsInRoot())
                                assertEquals("$phase changed reach", area, measuredArea(phase, current, requireUnclipped = true))
                            }

                            val root = compose.onRoot()
                            var held = false
                            try {
                                root.performTouchInput {
                                    down(start)
                                    held = true
                                    moveTo(nearer, delayMillis = 64L)
                                    moveTo(middle, delayMillis = 64L)
                                }
                                val inward = exposure()
                                assertTrue("$phase expected a live interior value, got $inward", inward > -1f && inward < 1.5f)
                                undo.assertIsNotEnabled()
                                if (retired != null) {
                                    compose.runOnIdle { retired(-1.5f) }
                                    assertEquals("$phase retired progress changed the held draft", inward, exposure(), 0f)
                                    undo.assertIsNotEnabled()
                                }
                                checkHeldReceiver()
                                root.performTouchInput { moveTo(end, delayMillis = 96L) }
                                assertEquals("$phase maximum before release", 2f, exposure(), 0f)
                                checkHeldReceiver()
                                undo.assertIsNotEnabled()
                                root.performTouchInput {
                                    up()
                                    held = false
                                }
                            } catch (failure: Throwable) {
                                if (held) try {
                                    root.performTouchInput { cancel() }
                                } catch (cleanup: Throwable) {
                                    if (cleanup !== failure) failure.addSuppressed(cleanup)
                                }
                                throw failure
                            }
                            assertNotEquals("$phase receiver survived release", receiver.id, slider.fetchSemanticsNode().id)
                            assertEquals("$phase maximum after release", 2f, exposure(), 0f)
                            undo.assertIsEnabled()
                            exactBranch(phase, edge)
                            return action
                        }
                        val retired = returnToMaximum("Return to maximum", null)
                        compose.runOnIdle { retired(.625f) }
                        assertEquals("Retired progress after release", 2f, exposure(), 0f)
                        exactBranch("Released drag kept the original checkpoint", edge)
                        returnToMaximum("Next held drag", retired)
                    }
                    undo.performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    val afterEdgeUndo = revision(edge, initial.document)
                    assertEquals(neutral.history.undo, afterEdgeUndo.history.undo)
                    assertEquals(listOf(edgeDocument), afterEdgeUndo.history.redo)

                    readable("Auto tone", controls)
                    pointer("Auto tone", auto)
                    status("Auto tone applied")
                    val expectedAuto = if (native) initial.document.copy(
                        grade = initial.document.grade.copy(exposure = .45f),
                        precisionTone = initial.document.precisionTone.copy(shadowsEv = .12f)
                    ) else initial.document.copy(grade = initial.document.grade.copy(
                        exposure = (ln(1.35f.toDouble()) / ln(2.0)).toFloat(), contrast = .35f, shadows = .11f
                    ))
                    val toned = revision(afterEdgeUndo, expectedAuto)
                    assertEquals(afterEdgeUndo.history.undo + afterEdgeUndo.document, toned.history.undo)
                    assertTrue(toned.history.redo.isEmpty())
                    assertPrecisionSourceBytes(source, bytes)
                    if (!native) {
                        val toolsStrip = hasTestTag("photo-tools")
                        val detailTab = compose.onNode(hasText("Detail", substring = false) and hasClickAction() and
                            hasAnyAncestor(toolsStrip))
                        compose.onNode(toolsStrip).performScrollTo().performScrollToIndex(EditTab.DETAIL.ordinal)
                        detailTab.performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                        detailTab.assertIsSelected()

                        val defaultChoice = "Clarity"
                        val adjacent = "Sharpen threshold"
                        val label = "Noise reduction"
                        val horizontalScroll = SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange)
                        fun textInChip(value: String) = hasText(value, substring = false)
                        val detailRail = horizontalScroll and hasAnyAncestor(controls) and hasAnyAncestor(compactOwner) and hasAnyDescendant(
                            textInChip(defaultChoice) or textInChip(adjacent) or textInChip(label)
                        )
                        fun chipWith(value: String) = hasClickAction() and hasAnyDescendant(textInChip(value)) and
                            hasAnyAncestor(detailRail)

                        fun awaitSelection(value: String) {
                            awaitUi("Detail selection $value") {
                                val (chosen, summary) = exclusive(detailRail, chipWith(value), true)
                                val attached = currentHost()
                                (attached && chosen) to "currentHost=$attached $summary"
                            }
                        }
                        awaitSelection(defaultChoice)
                        val detail = observedState("Detail default") { state ->
                            val owner = state.ownerId == toned.ownerId
                            val view = state.viewport
                            val tool = view?.tool
                            val target = view?.developTarget
                            (owner && view != null && tool == EditTab.DETAIL.name && target == null) to
                                "sameTonedOwner=$owner viewportPresent=${view != null} tool=$tool/DETAIL developTarget=$target/null"
                        }
                        assertEquals(toned, detail.copy(viewport = toned.viewport))
                        val rail = compose.onNode(detailRail, useUnmergedTree = true)
                        val chip = compose.onNode(chipWith(label), useUnmergedTree = true)
                        val sibling = compose.onNode(chipWith(adjacent), useUnmergedTree = true)
                        rail.performScrollTo().performScrollToNode(chipWith(label))
                        chip.assertIsDisplayed().assertIsEnabled().assert(!isSelected())
                        sibling.assertIsDisplayed().assert(!isSelected())
                        val chipNode = chip.fetchSemanticsNode()
                        val siblingNode = sibling.fetchSemanticsNode()
                        val originalDock = compose.onNodeWithTag(controlsTag).fetchSemanticsNode()
                        val originalRail = rail.fetchSemanticsNode()
                        val dockBounds = originalDock.boundsInRoot
                        val rowBounds = originalRail.boundsInRoot

                        fun scrollClip(node: SemanticsNode, area: Rect): Rect =
                            generateSequence(node.parent) { it.parent }.fold(area) { visible, parent ->
                                val clip = parent.boundsInRoot
                                val horizontal = SemanticsProperties.HorizontalScrollAxisRange in parent.config
                                val vertical = SemanticsProperties.VerticalScrollAxisRange in parent.config
                                visible.intersect(Rect(
                                    if (horizontal) clip.left else visible.left,
                                    if (vertical) clip.top else visible.top,
                                    if (horizontal) clip.right else visible.right,
                                    if (vertical) clip.bottom else visible.bottom
                                ))
                            }

                        fun clearNeighbors(
                            railOwner: SemanticsMatcher, unmerged: Boolean, receiver: SemanticsNode,
                            clip: Rect, targetHit: Rect, touch: Offset
                        ): Pair<Boolean, String> {
                            val peers = compose.onAllNodes(hasClickAction() and hasAnyAncestor(railOwner),
                                useUnmergedTree = unmerged).fetchSemanticsNodes().filter { it.id != receiver.id }
                            val occupied = peers.map { other ->
                                other.id to scrollClip(other, other.touchBoundsInRoot.intersect(clip))
                            }.filterNot { it.second.isEmpty }
                            val blockers = occupied.filter { (_, area) -> area.overlaps(targetHit) || area.contains(touch) }
                            return blockers.isEmpty() to "peers=${peers.size} visible=${occupied.size} blocking=$blockers"
                        }

                        val viewport = compact.intersect(dockBounds)
                        val hit = scrollClip(chipNode, chipNode.touchBoundsInRoot.intersect(viewport))
                        val siblingHit = scrollClip(siblingNode, siblingNode.touchBoundsInRoot.intersect(viewport))
                        assertFalse("Ordinary $adjacent must have a visible effective touch area", siblingHit.isEmpty)
                        assertTrue("Ordinary $label needs a reachable 48dp target; hit=$hit row=$rowBounds",
                            hit.width + 1f >= minTouch && hit.height + 1f >= minTouch)
                        assertFalse("Ordinary $label and $adjacent effective hit bounds overlap: $hit and $siblingHit",
                            hit.overlaps(siblingHit))
                        val root = compose.onRoot()
                        val originalRoot = root.fetchSemanticsNode()
                        val rootBounds = originalRoot.boundsInRoot
                        val painted = chipNode.boundsInRoot.intersect(viewport).intersect(rowBounds)
                        assertFalse("Ordinary $label has no visible painted bounds", painted.isEmpty)
                        val above = (minOf(hit.bottom, painted.top) - hit.top).coerceAtLeast(0f)
                        val below = (hit.bottom - maxOf(hit.top, painted.bottom)).coerceAtLeast(0f)
                        val usesExtension = maxOf(above, below) > 0f
                        val paintedHit = hit.intersect(painted)
                        val y = if (usesExtension) {
                            if (above >= below) hit.top + above / 2f else hit.bottom - below / 2f
                        } else {
                            assertTrue("Ordinary $label below 48dp painted height needs usable vertical touch extension",
                                painted.height >= minTouch && !paintedHit.isEmpty)
                            paintedHit.top + minOf(4f * density, paintedHit.height / 2f)
                        }
                        val point = Offset(hit.center.x, y)
                        fun strictlyInside(bounds: Rect): Boolean = point.x > bounds.left && point.x < bounds.right &&
                            point.y > bounds.top && point.y < bounds.bottom
                        assertTrue("Ordinary $label edge tap $point must stay strictly inside the target and viewport",
                            strictlyInside(hit) && strictlyInside(compact) && strictlyInside(rootBounds) &&
                                !siblingHit.contains(point) && point.x > painted.left && point.x < painted.right)
                        assertTrue("Ordinary $label edge tap $point does not prove the required vertical touch edge",
                            if (usesExtension) !painted.contains(point) else strictlyInside(paintedHit))

                        val labelText = compose.onNode(textInChip(label) and hasAnyAncestor(chipWith(label)) and
                            SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
                            .assertIsDisplayed()
                        val labelNode = labelText.fetchSemanticsNode()
                        val origin = labelNode.positionInRoot
                        val visible = scrollClip(labelNode,
                            labelNode.boundsInRoot.intersect(chipNode.boundsInRoot).intersect(rowBounds).intersect(viewport))
                        assertFalse("Ordinary $label must have a visible label clip", visible.isEmpty)
                        val layouts = mutableListOf<TextLayoutResult>()
                        labelText.performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
                            assertTrue("Ordinary $label must expose its mounted text layout", it(layouts))
                        }
                        val mounted = layouts.single()
                        val input = mounted.layoutInput
                        assertEquals(label, input.text.text)
                        assertEquals(1, mounted.lineCount)
                        assertEquals(label.length, mounted.getLineEnd(0))
                        assertEquals(label.length, mounted.getLineEnd(0, visibleEnd = true))
                        val style = resolveDefaults(input.style, input.layoutDirection)
                        val foreground = style.color
                        assertTrue(foreground != ComposeColor.Unspecified && foreground.alpha == 1f)
                        val placedWidth = labelNode.size.width
                        assertTrue("Ordinary $label must have a placed text width", placedWidth > 0)
                        // Rebuild at the placed width and leave the vertical constraint unbounded for the ink oracle.
                        val intrinsics = ParagraphIntrinsics(label, style, density = input.density,
                            fontFamilyResolver = input.fontFamilyResolver)
                        val reference = Paragraph(intrinsics, Constraints(maxWidth = placedWidth),
                            maxLines = 1, overflow = TextOverflow.Clip)
                        assertEquals(1, reference.lineCount)
                        assertFalse(reference.isLineEllipsized(0))
                        assertEquals(label.length, reference.getLineEnd(0))
                        assertEquals(label.length, reference.getLineEnd(0, visibleEnd = true))

                        val hostNode = compose.onNodeWithTag(hostTag)
                        val captureBounds = hostNode.fetchSemanticsNode().boundsInRoot
                        val captured = hostNode.captureToImage().toPixelMap()
                        val captureOrigin = IntOffset(captureBounds.left.roundToInt(), captureBounds.top.roundToInt())
                        val pad = 4
                        val anchor = IntOffset(floor(origin.x).toInt(), floor(origin.y).toInt())
                        val referenceOrigin = Offset(pad + origin.x - anchor.x, pad + origin.y - anchor.y)
                        val referenceImage = ImageBitmap(ceil(reference.width).toInt() + pad * 2 + 1,
                            ceil(reference.height).toInt() + pad * 2 + 1)
                        val canvas = Canvas(referenceImage)
                        canvas.translate(referenceOrigin.x, referenceOrigin.y)
                        reference.paint(canvas, color = ComposeColor.White, shadow = null, textDecoration = null,
                            drawStyle = null)
                        val ink = referenceImage.toPixelMap()

                        fun seesInk(point: IntOffset): Boolean {
                            for (dy in -1..1) for (dx in -1..1) {
                                val x = point.x + dx
                                val y = point.y + dy
                                val captureX = x - captureOrigin.x
                                val captureY = y - captureOrigin.y
                                if (!visible.contains(Offset(x + .5f, y + .5f)) ||
                                    captureX !in 0 until captured.width || captureY !in 0 until captured.height) continue
                                val actual = captured[captureX, captureY]
                                if (abs(actual.red - foreground.red) <= .20f &&
                                    abs(actual.green - foreground.green) <= .20f &&
                                    abs(actual.blue - foreground.blue) <= .20f) return true
                            }
                            return false
                        }

                        fun inkFailure(
                            index: Int,
                            referencePoint: IntOffset,
                            rootPoint: IntOffset,
                            reason: String
                        ): AssertionError {
                            val capturedPoint = rootPoint - captureOrigin
                            val capturedCenter = if (visible.contains(Offset(rootPoint.x + .5f, rootPoint.y + .5f)) &&
                                capturedPoint.x in 0 until captured.width &&
                                capturedPoint.y in 0 until captured.height
                            ) {
                                captured[capturedPoint.x, capturedPoint.y].toString()
                            } else "absent"
                            val constraints = mounted.layoutInput.constraints
                            return AssertionError(
                                "Ordinary $label character $index: $reason. Reference pixel=$referencePoint, " +
                                    "root pixel=$rootPoint, visible clip=$visible, capture origin=$captureOrigin, " +
                                    "captured pixel=$capturedPoint, bitmap bounds=[0, 0, " +
                                    "${captured.width}, ${captured.height}), captured center=$capturedCenter, " +
                                    "foreground=$foreground, mounted height=${mounted.size.height}, " +
                                    "mounted min/max height=${constraints.minHeight}/${constraints.maxHeight}, " +
                                    "didOverflowHeight=${mounted.didOverflowHeight}"
                            )
                        }

                        for (index in label.indices.filterNot { label[it].isWhitespace() }) {
                            val glyph = reference.getBoundingBox(index)
                            var sawReferenceInk = false
                            for (x in 0 until ink.width) {
                                val center = x + .5f - referenceOrigin.x
                                if ((index > 0 && center < glyph.left) ||
                                    (index < label.lastIndex && center >= glyph.right)) continue
                                for (y in 0 until ink.height) {
                                    if (ink[x, y].alpha < .80f) continue
                                    sawReferenceInk = true
                                    val expected = IntOffset(anchor.x + x - pad, anchor.y + y - pad)
                                    if (!visible.contains(Offset(expected.x + .5f, expected.y + .5f))) {
                                        throw inkFailure(index, IntOffset(x, y), expected,
                                            "reference center is outside the visible clip")
                                    }
                                    if (!seesInk(expected)) {
                                        throw inkFailure(index, IntOffset(x, y), expected,
                                            "in-clip reference has no captured foreground match")
                                    }
                                }
                            }
                            assertTrue("Ordinary $label character $index needs reference ink", sawReferenceInk)
                        }

                        bounded("$label contact after ink") { wait ->
                            compose.waitForIdle()
                            wait.timely("after ink idle")
                            val currentLabel = labelText.fetchSemanticsNode()
                            val currentRow = rail.fetchSemanticsNode()
                            val currentDock = compose.onNodeWithTag(controlsTag).fetchSemanticsNode()
                            val currentRoot = root.fetchSemanticsNode()
                            val currentChip = chip.fetchSemanticsNode()
                            val currentSibling = sibling.fetchSemanticsNode()
                            val mountedOwner = currentHost()
                            val currentViewport = compact.intersect(currentDock.boundsInRoot)
                            val currentHit = scrollClip(currentChip, currentChip.touchBoundsInRoot.intersect(currentViewport))
                            val nextHit = scrollClip(currentSibling, currentSibling.touchBoundsInRoot.intersect(currentViewport))
                            val currentPaint = currentChip.boundsInRoot.intersect(currentViewport).intersect(currentRow.boundsInRoot)
                            val currentInk = scrollClip(currentLabel, currentLabel.boundsInRoot.intersect(currentPaint))
                            val same = currentChip.id == chipNode.id && currentChip.layoutInfo === chipNode.layoutInfo &&
                                currentChip.layoutInfo.coordinates.isAttached && currentSibling.id == siblingNode.id &&
                                currentSibling.layoutInfo.coordinates.isAttached && currentRow.id == originalRail.id &&
                                currentDock.id == originalDock.id && currentRoot.id == originalRoot.id &&
                                currentLabel.id == labelNode.id && currentLabel.layoutInfo === labelNode.layoutInfo &&
                                currentLabel.layoutInfo.coordinates.isAttached
                            val ready = SemanticsProperties.Disabled !in currentChip.config &&
                                !selectedNode(currentChip) && !selectedNode(currentSibling)
                            val (clear, neighbors) = clearNeighbors(detailRail, true, currentChip, currentViewport, currentHit, point)
                            val valid = mountedOwner && same && ready && clear && currentRoot.boundsInRoot == rootBounds &&
                                currentRow.boundsInRoot == rowBounds && currentDock.boundsInRoot == dockBounds &&
                                currentHit == hit && nextHit == siblingHit && currentPaint == painted &&
                                currentInk == visible && currentLabel.positionInRoot == origin && currentHit.contains(point)
                            check(wait.observe(valid, "owner=$mountedOwner same=$same ready=$ready hit=$hit/$currentHit " +
                                "adjacent=$siblingHit/$nextHit paint=$painted/$currentPaint ink=$visible/$currentInk " +
                                "point=$point $neighbors")) { "Changed $label contact after ink" }
                            wait.timely("before edge tap")
                            root.performTouchInput { click(point - rootBounds.topLeft) }
                        }
                        awaitSelection(label)
                        chip.assertIsDisplayed().assertIsSelected()
                        sibling.assertIsDisplayed().assert(!isSelected())
                        val selectedSummary = summary and hasAnyAncestor(controls)
                        compose.onAllNodes(selectedSummary).assertCountEquals(1)
                        readable(label, selectedSummary)
                        readable("+0.00", selectedSummary)
                        val noiseSlider = compose.onNode(hasContentDescription("Adjust Noise reduction", substring = false)
                            and hasAnyAncestor(controls)).performScrollTo().assertIsDisplayed().assertIsEnabled()
                        compose.onAllNodes(hasContentDescription("Adjust Sharpen threshold", substring = false) and
                            hasAnyAncestor(controls)).assertCountEquals(0)
                        val range = noiseSlider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
                        assertEquals(0f, range.current, 0f)
                        assertEquals(0f, range.range.start, 0f)
                        assertEquals(1f, range.range.endInclusive, 0f)
                        val afterViewport = requireNotNull(detail.viewport)
                            .copy(developTarget = NativeRegularDevelopTarget.Slider(label))
                        fun exactView(phase: String, expected: NativeRegularState): NativeRegularState {
                            val state = observedState(phase) { sample ->
                                val owner = sample.ownerId == expected.ownerId
                                val view = sample.viewport
                                val wanted = expected.viewport
                                (owner && view == wanted) to ("sameOwner=$owner viewportEqual=${view == wanted} " +
                                    "expected/actual viewport=$wanted/$view tool=${wanted?.tool}/${view?.tool} " +
                                    "developTarget=${wanted?.developTarget}/${view?.developTarget}")
                            }
                            assertEquals(phase, expected, state)
                            return state
                        }
                        val selected = exactView("Noise reduction", detail.copy(viewport = afterViewport))
                        assertPrecisionSourceBytes(source, bytes)

                        val propertyRow = "regular-property-choices"
                        val tabs = listOf("Looks", "Light", "Color", "Mix", "Grading", "Detail", "Effects",
                            "Curves", "Blur & cover", "Text", "Draw", "Shapes", "Crop", "Stickers", "Frames")
                        assertEquals(tabs, EditTab.entries.map { it.title })
                        val properties = mapOf(
                            EditTab.LIGHT to listOf("Exposure", "Contrast", "Highlights", "Shadows", "Whites", "Blacks", "Gamma"),
                            EditTab.COLOR to listOf("Saturation", "Vibrance", "Temperature", "Tint", "Hue",
                                "Red balance", "Green balance", "Blue balance"),
                            EditTab.GRADE to listOf("Shadow red", "Shadow green", "Shadow blue", "Midtone red",
                                "Midtone green", "Midtone blue", "Highlight red", "Highlight green", "Highlight blue"),
                            EditTab.DETAIL to listOf("Clarity", "Texture", "Sharpen", "Sharpen threshold", "Noise reduction"),
                            EditTab.EFFECTS to listOf("Fade", "Vignette", "Grain", "Edge lightening")
                        )

                        val viewportKey = com.greenezone.gzphotoeditor.ui.RegularCanvasViewportKey
                        fun currentView() = compose.onNode(SemanticsMatcher.keyIsDefined(viewportKey) and
                            hasAnyAncestor(compactOwner), useUnmergedTree = true)
                            .fetchSemanticsNode().config[viewportKey]

                        fun sameTheme() = chipHost.resolver === expectedHost.resolver &&
                            chipHost.direction == expectedHost.direction && chipHost.style == expectedHost.style &&
                            chipHost.density == expectedHost.density

                        fun labelReference(
                            phase: String, title: String, chosen: Boolean, text: SemanticsNode,
                            layout: TextLayoutResult, visible: Rect, wait: Observation
                        ): Paragraph {
                            val input = layout.layoutInput
                            val measured = layout.multiParagraph
                            val size = text.size
                            val limits = input.constraints
                            val widthOverflow = layout.didOverflowWidth
                            val heightOverflow = layout.didOverflowHeight
                            val exceeded = measured.didExceedMaxLines
                            val literal = input.text == androidx.compose.ui.text.AnnotatedString(title)
                            val color = ComposeColor(if (chosen) 0xFFF2F5F6.toInt() else 0xFFB1BBC4.toInt())
                            val weight = if (chosen) androidx.compose.ui.text.font.FontWeight.Bold
                                else androidx.compose.ui.text.font.FontWeight.Medium
                            val inherited = expectedHost.style.copy(
                                color = color, fontSize = 13.sp, fontWeight = weight, lineHeight = 16.sp
                            )
                            val style = resolveDefaults(inherited, expectedHost.direction)
                            val actualStyle = resolveDefaults(input.style, input.layoutDirection)
                            val transform = style.textGeometricTransform
                            val identityTransform = transform != null && transform.scaleX == 1f && transform.skewX == 0f
                            val sameTransform = identityTransform && actualStyle.textGeometricTransform == transform
                            val sameFamily = actualStyle.fontFamily == style.fontFamily
                            val sameSpacing = actualStyle.letterSpacing == style.letterSpacing
                            val sameDirection = input.layoutDirection == expectedHost.direction &&
                                actualStyle.textDirection == style.textDirection
                            val sameResolver = input.fontFamilyResolver === expectedHost.resolver
                            val sameUnits = actualStyle.fontSize == 13.sp && actualStyle.lineHeight == 16.sp
                            val styled = actualStyle == style && sameTransform && sameFamily && sameSpacing && sameDirection &&
                                sameResolver && sameUnits && actualStyle.color == color && actualStyle.fontWeight == weight &&
                                input.density.density == density && input.density.fontScale == fontScale &&
                                input.softWrap && input.maxLines == Int.MAX_VALUE && input.overflow == TextOverflow.Clip
                            val constrained = size.width in limits.minWidth..limits.maxWidth &&
                                size.height in limits.minHeight..limits.maxHeight
                            val placed = size.width > 0 && size.height > 0 && size == layout.size &&
                                measured.width == size.width.toFloat() && ceil(measured.height).toInt() == size.height
                            val origin = text.positionInRoot
                            val box = Rect(origin.x, origin.y, origin.x + size.width, origin.y + size.height)
                            val unclipped = box == visible
                            val valid = literal && styled && constrained && placed && unclipped &&
                                !widthOverflow && !heightOverflow && !exceeded
                            check(wait.observe(valid, "$phase literal=$literal styled=$styled widthOverflow=$widthOverflow " +
                                "units=$sameUnits family=$sameFamily spacing=$sameSpacing transform=$sameTransform " +
                                "direction=$sameDirection resolver=$sameResolver heightOverflow=$heightOverflow exceeded=$exceeded input=$limits constrained=$constrained " +
                                "paragraph=${measured.width}x${measured.height} lines=${measured.lineCount} " +
                                "layout=${layout.size} placed=$size box=$box visible=$visible unclipped=$unclipped")) {
                                "Invalid placed label $phase"
                            }
                            // A parent's maximum may exceed the placed width. Do not inherit the height or line cap.
                            val intrinsics = ParagraphIntrinsics(title, style, density = expectedHost.density,
                                fontFamilyResolver = expectedHost.resolver)
                            val full = Paragraph(intrinsics, Constraints(maxWidth = size.width),
                                maxLines = Int.MAX_VALUE, overflow = TextOverflow.Clip)
                            val fresh = !intrinsics.hasStaleResolvedFonts && !measured.intrinsics.hasStaleResolvedFonts
                            val equal = fresh && !full.didExceedMaxLines && full.lineCount > 0 &&
                                full.lineCount == measured.lineCount && full.width == measured.width &&
                                full.height == measured.height && full.firstBaseline == layout.firstBaseline &&
                                full.lastBaseline == layout.lastBaseline
                            check(wait.observe(equal, "$phase fresh=$fresh reference=${full.width}x${full.height} " +
                                "lines=${full.lineCount}/${measured.lineCount} exceeded=${full.didExceedMaxLines} " +
                                "baselines=${full.firstBaseline}/${layout.firstBaseline}..${full.lastBaseline}/${layout.lastBaseline}"))
                            var next = 0
                            for (line in 0 until full.lineCount) {
                                val start = measured.getLineStart(line)
                                val end = measured.getLineEnd(line)
                                val shown = measured.getLineEnd(line, visibleEnd = true)
                                val lastLine = line == full.lineCount - 1
                                val complete = start == next && shown > start && end in shown..title.length &&
                                    if (lastLine) end == title.length && shown == end
                                    else title.substring(shown, end).all { it == ' ' }
                                val sameRange = start == full.getLineStart(line) && end == full.getLineEnd(line) &&
                                    shown == full.getLineEnd(line, visibleEnd = true)
                                val ellipsis = measured.isLineEllipsized(line) || full.isLineEllipsized(line)
                                val sameLine = measured.getLineBaseline(line) == full.getLineBaseline(line) &&
                                    measured.getLineTop(line) == full.getLineTop(line) &&
                                    measured.getLineBottom(line) == full.getLineBottom(line) &&
                                    measured.getLineLeft(line) == full.getLineLeft(line) &&
                                    measured.getLineRight(line) == full.getLineRight(line)
                                check(wait.observe(complete && sameRange && sameLine && !ellipsis,
                                    "$phase line=$line expected=$next..${full.getLineEnd(line)} visible=${full.getLineEnd(line, true)} " +
                                    "actual=$start..$end visible=$shown ellipsis=$ellipsis sameLine=$sameLine " +
                                    "baseline=${full.getLineBaseline(line)}/${measured.getLineBaseline(line)}"))
                                next = end
                            }
                            return full
                        }

                        fun registeredInk(
                            phase: String, full: Paragraph, chosen: Boolean, origin: Offset, clip: Rect, chipArea: Rect,
                            shot: PixelMap, captureOrigin: IntOffset, wait: Observation
                        ) {
                            val fill = if (chosen) 0xFF345548.toInt() else 0xFF292F3C.toInt()
                            val color = if (chosen) 0xFFF2F5F6.toInt() else 0xFFB1BBC4.toInt()
                            val pad = 4
                            val anchor = IntOffset(floor(origin.x).toInt(), floor(origin.y).toInt())
                            val local = Offset(pad + origin.x - anchor.x, pad + origin.y - anchor.y)
                            val mask = ImageBitmap(ceil(full.width).toInt() + 2 * pad + 1,
                                ceil(full.height).toInt() + 2 * pad + 1)
                            val painter = Canvas(mask)
                            painter.translate(local.x, local.y)
                            // Shape the complete run, including ligatures. Never assign an ink quota per code unit.
                            full.paint(painter, color = ComposeColor.White, shadow = null, textDecoration = null, drawStyle = null)
                            val pixels = mask.toPixelMap()
                            val supported = IntArray(full.lineCount)
                            val opaque = IntArray(full.lineCount)
                            val right = IntArray(full.lineCount) { -1 }
                            val bottom = IntArray(full.lineCount) { -1 }
                            var background = 0
                            fun channel(under: Int, over: Int, actual: Int, alpha: Int): Boolean {
                                // Keep the reviewed 255-based envelope. Other rasterizers remain inconclusive.
                                val source = over * alpha
                                val behind = under * (255 - alpha)
                                val low = source / 255 + behind / 255
                                val high = (source + 254) / 255 + (behind + 254) / 255
                                return actual in under..over && actual in low..high
                            }
                            fun alphaAt(x: Int, y: Int) = (pixels[x, y].alpha * 255f).roundToInt()
                            fun lineAt(y: Int) = full.getLineForVerticalPosition((y + .5f - local.y).coerceIn(0f, full.height))
                            fun rootPoint(x: Int, y: Int) = IntOffset(anchor.x + x - pad, anchor.y + y - pad)
                            fun issue(x: Int, y: Int, effectiveClip: Rect, erased: IntOffset?): String? {
                                val at = rootPoint(x, y)
                                val cx = at.x - captureOrigin.x
                                val cy = at.y - captureOrigin.y
                                val center = Offset(at.x + .5f, at.y + .5f)
                                val alpha = alphaAt(x, y)
                                val inside = chipArea.contains(center) && (alpha == 0 || effectiveClip.contains(center))
                                val truncated = alpha != 0 &&
                                    (x == 0 || y == 0 || x == pixels.width - 1 || y == pixels.height - 1)
                                if (truncated) return "inconclusive mask boundary"
                                if (!inside) return "clip"
                                if (cx !in 0 until shot.width || cy !in 0 until shot.height) return "missing capture"
                                // An isolated single-pixel view. Neither the host image nor the reference is writable here.
                                val actual = if (at == erased) fill else shot[cx, cy].toArgb()
                                if (alpha == 0) return if (actual == fill) null else "unexpected foreground"
                                if (actual == fill) return "indistinguishable from fill"
                                val agrees = Color.alpha(actual) == 255 &&
                                    channel(Color.red(fill), Color.red(color), Color.red(actual), alpha) &&
                                    channel(Color.green(fill), Color.green(color), Color.green(actual), alpha) &&
                                    channel(Color.blue(fill), Color.blue(color), Color.blue(actual), alpha)
                                return if (agrees) null else "inconclusive foreground mismatch"
                            }
                            // Compare the complete, unmodified shot before any negative controls.
                            for (y in 0 until pixels.height) {
                                val line = lineAt(y)
                                for (x in 0 until pixels.width) {
                                    val alpha = alphaAt(x, y)
                                    val reason = issue(x, y, clip, null)
                                    if (reason != null) {
                                        val at = rootPoint(x, y)
                                        val cx = at.x - captureOrigin.x
                                        val cy = at.y - captureOrigin.y
                                        val actual = if (cx in 0 until shot.width && cy in 0 until shot.height)
                                            shot[cx, cy].toArgb() else null
                                        wait.observe(false, "$phase $reason line=$line alpha=$alpha at=$at capture=$cx,$cy " +
                                            "clip=$clip hit=$chipArea image=${shot.width}x${shot.height} origin=$origin " +
                                            "fill=$fill foreground=$color actual=$actual")
                                        error("Unproven label $phase at $at")
                                    }
                                    if (alpha == 0) {
                                        background++
                                    } else {
                                        supported[line]++
                                        if (alpha == 255) opaque[line]++
                                        right[line] = maxOf(right[line], x)
                                        bottom[line] = maxOf(bottom[line], y)
                                    }
                                }
                            }
                            check(wait.observe(background > 0 && supported.all { it > 0 } && opaque.all { it > 0 },
                                "$phase fill=$background ink=${supported.toList()} solid=${opaque.toList()} " +
                                    "right=${right.toList()} bottom=${bottom.toList()}"))

                            // Exercise every supported extremal pixel, including a faint fringe on any one line.
                            val rightCuts = IntArray(full.lineCount)
                            val bottomCuts = IntArray(full.lineCount)
                            for (y in 0 until pixels.height) {
                                val line = lineAt(y)
                                for (x in 0..right[line]) {
                                    if (x != right[line] && y != bottom[line] || alphaAt(x, y) == 0) continue
                                    val at = rootPoint(x, y)
                                    val loss = issue(x, y, clip, at)
                                    check(loss == "indistinguishable from fill") {
                                        "$phase failed capture control at $at alpha=${alphaAt(x, y)} reason=$loss"
                                    }
                                    if (x == right[line]) {
                                        val cut = Rect(clip.left, clip.top, at.x + .5f, clip.bottom)
                                        val reason = issue(x, y, cut, null)
                                        check(reason == "clip") { "$phase failed right clip control at $at reason=$reason" }
                                        rightCuts[line]++
                                    }
                                    if (y == bottom[line]) {
                                        val cut = Rect(clip.left, clip.top, clip.right, at.y + .5f)
                                        val reason = issue(x, y, cut, null)
                                        check(reason == "clip") { "$phase failed bottom clip control at $at reason=$reason" }
                                        bottomCuts[line]++
                                    }
                                    check(issue(x, y, clip, null) == null) { "$phase changed intact capture at $at" }
                                }
                            }
                            check(rightCuts.all { it > 0 } && bottomCuts.all { it > 0 }) { "$phase missing edge controls" }
                            wait.timely("$phase registered edge controls")
                        }

                        fun railAction(
                            tag: String, index: Int, title: String, byAccess: Boolean,
                            enabled: Boolean = true, alreadySelected: Boolean = false
                        ): SemanticsNodeInteraction = bounded("$tag[$index] $title access=$byAccess enabled=$enabled selected=$alreadySelected") { budget ->
                            val priorView = currentView()
                            if (tag == "photo-tools" && index == EditTab.LOOKS.ordinal) {
                                val noise = NativeRegularViewport("DETAIL", 1f, 0f, 0f,
                                    developTarget = NativeRegularDevelopTarget.Slider("Noise reduction"))
                                check(budget.observe(priorView == noise, "before Looks expected=$noise actual=$priorView"))
                            }
                            val railTag = hasTestTag(tag) and hasAnyAncestor(compactOwner)
                            val row = compose.onNode(railTag)
                            row.performScrollTo().performScrollToIndex(index)
                            val match = hasText(title, substring = false) and hasAnyAncestor(railTag)
                            val control = compose.onNode(match).performScrollTo().assertIsDisplayed()
                            if (enabled) control.assertIsEnabled() else control.assertIsNotEnabled()
                            if (alreadySelected) control.assertIsSelected() else control.assert(!isSelected())
                            val node = control.fetchSemanticsNode()
                            val receiverId = node.id
                            val receiverLayout = node.layoutInfo
                            val frameNode = compose.onNodeWithTag(controlsTag).fetchSemanticsNode()
                            val rowNode = row.fetchSemanticsNode()
                            val frame = frameNode.boundsInRoot.intersect(compact)
                            val railClip = rowNode.boundsInRoot.intersect(frame)
                            val area = scrollClip(node, node.touchBoundsInRoot.intersect(railClip))
                            assertTrue("$tag $title visible hit=$area row=$railClip dock=$frame",
                                area.width + 1f >= minTouch && area.height + 1f >= minTouch)
                            val others = compose.onAllNodes(hasClickAction() and hasAnyAncestor(railTag))
                                .fetchSemanticsNodes().filter { it.id != node.id }
                            for (other in others) {
                                val neighbor = scrollClip(other, other.touchBoundsInRoot.intersect(railClip))
                                if (!neighbor.isEmpty) assertFalse("$tag $title hit=$area overlaps $neighbor",
                                    area.overlaps(neighbor))
                            }
                            val leaf = compose.onNode(match and
                                SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
                            val textNode = leaf.assertIsDisplayed().fetchSemanticsNode()
                            val hadClick = hasClickAction().matches(node)
                            val origin = textNode.positionInRoot
                            val edgeTap = Offset(area.center.x, area.top + 4f * density)
                            val expectedBounds = node.boundsInRoot
                            val expectedWindow = node.boundsInWindow
                            // LayoutInfo is inside the padding. Keep it pinned independently of the clickable box.
                            val innerBox = receiverLayout.coordinates.boundsInRoot()
                            fun outerBox(target: SemanticsNode): Rect {
                                val p = target.positionInRoot
                                val size = target.size
                                return Rect(p.x, p.y, p.x + size.width, p.y + size.height)
                            }
                            val outer = outerBox(node)
                            val windowTap = expectedWindow.topLeft + (edgeTap - outer.topLeft)
                            fun insideChip(point: Offset): Boolean {
                                if (!outer.contains(point)) return false
                                val radius = minOf(14f * density, outer.width / 2f, outer.height / 2f)
                                val dx = maxOf(0f, outer.left + radius - point.x, point.x - (outer.right - radius))
                                val dy = maxOf(0f, outer.top + radius - point.y, point.y - (outer.bottom - radius))
                                return dx * dx + dy * dy <= radius * radius
                            }
                            fun coordinates(r: Rect) = "[${r.left},${r.top},${r.right},${r.bottom}]"
                            val expectedRail = rowNode.boundsInRoot
                            val expectedFrame = frameNode.boundsInRoot
                            // Text layout must fit. A glyph can extend into padding, but never outside chip paint.
                            val chipPaint = rootBounds.intersect(compact).intersect(frame).intersect(railClip)
                                .intersect(expectedBounds).intersect(outer).intersect(area)
                            val textArea = scrollClip(textNode, textNode.boundsInRoot.intersect(chipPaint))
                            val paintClip = scrollClip(textNode, chipPaint)
                            val phase = "$tag[$index] $title native=$byAccess enabled=$enabled selected=$alreadySelected"
                            var probeWindow: Window? = null
                            val decor = compose.runOnIdle {
                                val ownerWindow = activity.window
                                if (measureLooks) probeWindow = ownerWindow
                                ownerWindow.decorView
                            }
                            val window = compose.runOnIdle { requireNotNull(decor.windowToken) }
                            fun focused() = compose.runOnIdle {
                                sameTheme() && !activity.isFinishing && !activity.isDestroyed && activity.window.decorView === decor &&
                                    decor.windowToken === window && decor.isAttachedToWindow && decor.isShown && decor.hasWindowFocus()
                            }
                            fun same(live: SemanticsNode, first: SemanticsNode) = live.id == first.id &&
                                live.layoutInfo === first.layoutInfo && live.layoutInfo.coordinates.isAttached &&
                                live.layoutInfo.isPlaced
                            fun belongs(child: SemanticsNode, parent: SemanticsNode) =
                                generateSequence(child.parent) { it.parent }.any { same(it, parent) }
                            fun labelLayout(): TextLayoutResult {
                                val reads = mutableListOf<TextLayoutResult>()
                                leaf.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { read -> assertTrue(read(reads)) }
                                return reads.single()
                            }
                            val initial = labelLayout()
                            val peerBounds = others.associate { it.id to scrollClip(it, it.touchBoundsInRoot.intersect(railClip)) }
                            fun receiverProblem(candidate: SemanticsNode): String? {
                                val observedId = candidate.id
                                if (observedId != receiverId) return "id expected=$receiverId observed=$observedId"
                                val layout = candidate.layoutInfo
                                if (layout !== receiverLayout) return "layout identity expected=same observed=replaced"
                                val inner = layout.coordinates
                                if (!inner.isAttached) return "attached expected=true observed=false"
                                if (!layout.isPlaced) return "placed expected=true observed=false"
                                val config = candidate.config
                                val available = SemanticsProperties.Disabled !in config
                                val canClick = SemanticsActions.OnClick in config
                                if (available != enabled) return "enabled expected=$enabled observed=$available"
                                val selectedNow = SemanticsProperties.Selected in config && config[SemanticsProperties.Selected]
                                if (selectedNow != alreadySelected) return "selected expected=$alreadySelected observed=$selectedNow"
                                if (hadClick != canClick) return "click availability expected=$hadClick observed=$canClick"
                                if (enabled && !canClick) return "click required expected=true observed=false"
                                if (enabled && config[SemanticsActions.OnClick].action == null)
                                    return "click callback expected=present observed=null"
                                val visible = candidate.boundsInRoot
                                if (visible != expectedBounds)
                                    return "root expected=${coordinates(expectedBounds)} observed=${coordinates(visible)}"
                                val windowBounds = candidate.boundsInWindow
                                if (windowBounds != expectedWindow)
                                    return "window expected=${coordinates(expectedWindow)} observed=${coordinates(windowBounds)}"
                                val innerNow = inner.boundsInRoot()
                                if (innerNow != innerBox)
                                    return "inner expected=${coordinates(innerBox)} observed=${coordinates(innerNow)}"
                                val paint = outerBox(candidate)
                                if (paint != outer) return "outer expected=${coordinates(outer)} observed=${coordinates(paint)}"
                                if (visible != paint) return "paint expected=${coordinates(paint)} visible=${coordinates(visible)}"
                                if (windowBounds.size != paint.size)
                                    return "window extent paint=${coordinates(paint)} window=${coordinates(windowBounds)}"
                                if (!insideChip(edgeTap))
                                    return "rounded chip=${coordinates(paint)} excludes edge=${edgeTap.x},${edgeTap.y}"
                                if (!windowBounds.contains(windowTap))
                                    return "window=${coordinates(windowBounds)} excludes edge=${windowTap.x},${windowTap.y}"
                                val hit = scrollClip(candidate, candidate.touchBoundsInRoot.intersect(railClip))
                                if (hit != area) return "hit expected=${coordinates(area)} observed=${coordinates(hit)}"
                                val effective = hit.intersect(paint).intersect(compact).intersect(rootBounds)
                                val minimum = minTouch.roundToInt()
                                if (effective.width < minimum || effective.height < minimum)
                                    return "minimum=$minimum effective=${coordinates(effective)}"
                                if (!effective.contains(edgeTap))
                                    return "effective=${coordinates(effective)} excludes edge=${edgeTap.x},${edgeTap.y}"
                                fun membership(part: String, expected: SemanticsNode): String? {
                                    val ownerId = expected.id
                                    val path = mutableListOf<Int>()
                                    for (parent in generateSequence(candidate.parent) { it.parent }) {
                                        val id = parent.id
                                        path.add(id)
                                        if (id != ownerId) continue
                                        val ownerLayout = parent.layoutInfo
                                        if (ownerLayout !== expected.layoutInfo) return "$part id=$id layout replaced"
                                        if (!ownerLayout.coordinates.isAttached) return "$part id=$id detached"
                                        if (!ownerLayout.isPlaced) return "$part id=$id unplaced"
                                        return null
                                    }
                                    return "$part expected ancestor=$ownerId observed=$path"
                                }
                                return membership("rail", rowNode) ?: membership("frame", frameNode)
                                    ?: membership("host", compactNode)
                            }
                            fun registered(step: String): TextLayoutResult {
                                val layout = labelLayout()
                                val text = leaf.fetchSemanticsNode()
                                val now = control.fetchSemanticsNode()
                                val nowRow = row.fetchSemanticsNode()
                                val nowFrame = compose.onNodeWithTag(controlsTag).fetchSemanticsNode()
                                val nowRoot = root.fetchSemanticsNode()
                                val hostNow = hostNode.fetchSemanticsNode()
                                val ownerProblem = when {
                                    !currentHost() -> "original compact host not unique or replaced"
                                    !focused() -> "theme, Activity or focused window changed"
                                    !ownsNode(hostNow) -> "merged host expected=${compactNode.id} observed=${hostNow.id} or layout changed"
                                    else -> {
                                        val outerHost = hostNow.boundsInRoot
                                        if (outerHost == compact) null else
                                            "host expected=${coordinates(compact)} observed=${coordinates(outerHost)}"
                                    }
                                }
                                val owner = ownerProblem == null
                                val action = generateSequence(text.parent) { it.parent }.firstOrNull {
                                    it.id == now.id || SemanticsActions.OnClick in it.config
                                }
                                val bound = action != null && same(action, now) && belongs(text, nowRow) &&
                                    belongs(text, nowFrame) && belongs(text, hostNow) && belongs(text, nowRoot)
                                val sameView = currentView() == priorView
                                val liveFrame = nowFrame.boundsInRoot.intersect(compact)
                                val liveClip = nowRow.boundsInRoot.intersect(liveFrame)
                                val hit = scrollClip(now, now.touchBoundsInRoot.intersect(liveClip))
                                val visible = now.boundsInRoot
                                val currentPaint = nowRoot.boundsInRoot.intersect(hostNow.boundsInRoot)
                                    .intersect(liveFrame).intersect(liveClip).intersect(visible).intersect(outer).intersect(hit)
                                val visibleText = scrollClip(text, text.boundsInRoot.intersect(currentPaint))
                                val livePaint = scrollClip(text, currentPaint)
                                val hostStyle = layout.layoutInput.fontFamilyResolver === expectedHost.resolver &&
                                    layout.layoutInput.layoutDirection == expectedHost.direction
                                val stableLayout = hostStyle && livePaint == paintClip && same(text, textNode) && text.positionInRoot == origin && visibleText == textArea &&
                                    layout.size == initial.size && layout.multiParagraph === initial.multiParagraph &&
                                    layout.layoutInput == initial.layoutInput && !layout.multiParagraph.intrinsics.hasStaleResolvedFonts &&
                                    layout.layoutInput.fontFamilyResolver === initial.layoutInput.fontFamilyResolver
                                val stableRail = same(nowFrame, frameNode) && same(nowRow, rowNode) && same(nowRoot, originalRoot) &&
                                    nowRoot.boundsInRoot == rootBounds && nowFrame.boundsInRoot == expectedFrame &&
                                    nowRow.boundsInRoot == expectedRail && frame == liveFrame && liveClip == railClip &&
                                    hit == area && hit.contains(edgeTap)
                                val neighbors = compose.onAllNodes(hasClickAction() and hasAnyAncestor(railTag))
                                    .fetchSemanticsNodes().filter { it.id != now.id }
                                val peers = neighbors.size == peerBounds.size && neighbors.all { other ->
                                    val old = others.singleOrNull { it.id == other.id }
                                    val bounds = scrollClip(other, other.touchBoundsInRoot.intersect(liveClip))
                                    old != null && same(other, old) && peerBounds[other.id] == bounds &&
                                        (bounds.isEmpty || !bounds.overlaps(hit) && !bounds.contains(edgeTap))
                                }
                                val (clear, terms) = clearNeighbors(railTag, true, now, liveClip, hit, edgeTap)
                                val problem = receiverProblem(now)
                                val receiver = problem == null
                                val valid = owner && receiver && bound && sameView && stableRail && stableLayout && peers && clear
                                check(budget.observe(valid, "$phase $step owner=$owner receiver=$receiver id=${node.id}/${now.id} " +
                                    "ownerIssue=${ownerProblem ?: "none"} firstReceiverMismatch=${problem ?: "none"} action=${action?.id} bound=$bound sameView=$sameView " +
                                    "theme=$hostStyle layout=$stableLayout box=$textArea/$visibleText paint=$paintClip/$livePaint " +
                                    "rail=$stableRail $railClip/$liveClip frame=$frame/$liveFrame hit=$area/$hit peers=$peers $terms")) {
                                    "Changed mounted control $phase $step firstReceiverMismatch=${problem ?: "none"}"
                                }
                                return layout
                            }
                            fun contact(step: String) {
                                val layout = registered("$step before")
                                val full = labelReference("$phase $step", title, alreadySelected, textNode, layout, textArea, budget)
                                // registeredInk samples a four-pixel padded mask. Its extreme pixel centers
                                // bound the entire mask because the rounded chip is convex.
                                val x = floor(origin.x)
                                val y = floor(origin.y)
                                for (px in listOf(x - 3.5f, x + ceil(full.width) + 4.5f)) {
                                    for (py in listOf(y - 3.5f, y + ceil(full.height) + 4.5f)) {
                                        check(insideChip(Offset(px, py))) {
                                            "$phase $step mask at $px,$py outside rounded paint ${coordinates(outer)}"
                                        }
                                    }
                                }
                                if (measureLooks) {
                                    check(!native && step == "initial" && tag == "photo-tools" &&
                                        index == EditTab.LOOKS.ordinal && title == "Looks" &&
                                        !byAccess && enabled && !alreadySelected)
                                    val seed = compactLooksSeed(full, origin, paintClip, chipPaint, expectedWindow, compact)
                                    val nodes = listOf(originalRoot, compactNode, frameNode, rowNode, node, textNode)
                                    looksReceipt = CompactLooksMeasurement(
                                        activity, checkNotNull(probeWindow), decor, window, nodes,
                                        { looksAttachment }, seed, budget.deadlineNs()
                                    ).measure()
                                    return
                                }
                                val shot = hostNode.captureToImage().toPixelMap()
                                registered("$step captured")
                                check(shot.width == compact.width.roundToInt() && shot.height == compact.height.roundToInt())
                                registeredInk("$phase $step", full, alreadySelected, origin, paintClip, chipPaint,
                                    shot, IntOffset(compact.left.roundToInt(), compact.top.roundToInt()), budget)
                                registered("$step after ink")
                            }
                            contact("initial")
                            if (measureLooks) return@bounded control
                            val anchor = if (byAccess || !enabled) {
                                check(receiverLayout.coordinates.isAttached && receiverLayout.isPlaced) {
                                    "Unplaced native contact $phase"
                                }
                                budget.timely("before native contact capture")
                                requireNotNull(NativeWorkspaceControlAnchor.capture(
                                    activity, receiverId, receiverLayout, expectedWindow
                                )) { "Missing focused contact window $phase" }
                            } else null
                            compose.waitForIdle()
                            budget.timely("pre-action idle")
                            contact("refreshed")
                            if (byAccess || !enabled) {
                                // Throw on every matching replacement instead of filtering duplicates out of the query.
                                val pinned = compose.onNode(match and SemanticsMatcher("same mounted $phase") { candidate ->
                                    val problem = receiverProblem(candidate)
                                    check(problem == null) { "Native target $phase firstReceiverMismatch=$problem" }
                                    budget.timely("native anchor")
                                    true
                                })
                                budget.timely("before native action")
                                nativeWorkspaceControlWithContact(activity, pinned, title, enabled,
                                    anchor = requireNotNull(anchor), beforeClick = { budget.timely("native click") },
                                    click = enabled && !alreadySelected, selected = alreadySelected)
                                budget.timely("native return")
                            }
                            if ((!byAccess || !enabled) && !alreadySelected) {
                                if (!enabled) contact("after native refusal")
                                budget.timely("before edge tap")
                                root.performTouchInput {
                                    budget.timely("inside edge tap")
                                    click(edgeTap - rootBounds.topLeft)
                                }
                            }
                            compose.waitForIdle()
                            budget.timely("post-action idle")
                            // Switching tabs may scroll the new deck and replace its nodes.
                            val freshControl = compose.onNode(match)
                            val result = freshControl.fetchSemanticsNode()
                            val active = currentHost() && focused()
                            val actionable = hasClickAction().matches(result)
                            val available = SemanticsProperties.Disabled !in result.config
                            val selectedNow = selectedNode(result)
                            val view = currentView()
                            val expected = when (tag) {
                                "photo-tools" -> {
                                    val tab = EditTab.entries[index]
                                    NativeRegularViewport(tab.name, 1f, 0f, 0f, draw = if (tab == EditTab.DRAW)
                                        com.greenezone.gzphotoeditor.editor.NativeRegularDrawState(-1, .012f, 1f, false, null) else null)
                                }
                                propertyRow -> NativeRegularViewport(priorView.tool, 1f, 0f, 0f,
                                    developTarget = if (index == 0) null else NativeRegularDevelopTarget.Slider(title))
                                else -> priorView
                            }
                            val looks = if (tag == "photo-tools" && index == EditTab.LOOKS.ordinal) {
                                val tiles = compose.onAllNodesWithTag("regular-look-tiles").fetchSemanticsNodes()
                                val tileRail = tiles.singleOrNull()
                                tileRail != null && tileRail.layoutInfo.coordinates.isAttached && tileRail.layoutInfo.isPlaced &&
                                    belongs(tileRail, compose.onNodeWithTag(controlsTag).fetchSemanticsNode()) &&
                                    belongs(tileRail, compactNode) && horizontalScroll.matches(tileRail)
                            } else true
                            val unique = if (tag == "photo-tools" || tag == propertyRow) {
                                val peers = compose.onAllNodes(hasAnyAncestor(railTag)).fetchSemanticsNodes()
                                peers.filter { selectedNode(it) }.singleOrNull()?.id == result.id
                            } else true
                            val logical = view == expected && looks && unique
                            val accepted = active && result.layoutInfo.coordinates.isAttached && logical &&
                                available == enabled && actionable == hadClick && selectedNow == (enabled || alreadySelected)
                            check(budget.observe(accepted, "result host=$active enabled=$available click=$actionable " +
                                "selected=$selectedNow exclusive=$unique looks=$looks logical=$logical " +
                                "prior=$priorView expected=$expected current=$view")) { "Wrong result $phase" }
                            freshControl
                        }

                        fun assertSlider(name: String) {
                            val active = hasAnyAncestor(controls) and
                                SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
                            compose.onAllNodes(active).assertCountEquals(1)
                            compose.onNode(active and hasContentDescription("Adjust " + name, substring = false))
                                .performScrollTo().assertIsDisplayed().assertIsEnabled()
                        }

                        if (measureLooks) {
                            railAction("photo-tools", EditTab.LOOKS.ordinal, "Looks", byAccess = false)
                            return checkNotNull(looksReceipt)
                        }
                        for ((index, title) in tabs.withIndex()) {
                            val tab = EditTab.entries[index]
                            val tabNode = railAction("photo-tools", index, title, byAccess = index % 2 == 1)
                            tabNode.assertIsSelected()
                            assertEquals(title, tab.name, currentView().tool)
                            val choices = properties[tab]
                            if (choices != null) {
                                compose.onAllNodesWithTag(propertyRow).assertCountEquals(1)
                                for ((i, choice) in choices.withIndex()) {
                                    val button = railAction(propertyRow, i, choice, byAccess = i % 2 == 0,
                                        alreadySelected = i == 0)
                                    button.assertIsSelected()
                                    val chosen = if (i == 0) null else NativeRegularDevelopTarget.Slider(choice)
                                    assertEquals(choice, chosen, currentView().developTarget)
                                    assertSlider(choice)
                                }
                            } else {
                                compose.onNodeWithTag(propertyRow).assertDoesNotExist()
                                when (tab) {
                                    EditTab.LOOKS -> compose.onNodeWithTag("regular-look-tiles").assertExists()
                                    EditTab.MIXER -> assertSlider("Red hue")
                                    EditTab.CURVES -> compose.onNodeWithTag("regular-curve-channels").assertExists()
                                    EditTab.PRIVACY -> compose.onNodeWithTag("privacy-edits").assertExists()
                                    EditTab.TEXT -> compose.onNodeWithTag("regular-text-layers").assertExists()
                                    EditTab.DRAW -> {
                                        val draw = currentView()
                                        railAction("regular-draw-actions", 2, "Remove last stroke", byAccess = false,
                                            enabled = false).assertIsNotEnabled()
                                        assertEquals(draw, currentView())
                                        assertSlider("Brush thickness")
                                    }
                                    EditTab.SHAPES -> compose.onNodeWithTag("regular-shape-layers").assertExists()
                                    EditTab.CROP -> compose.onNodeWithTag("crop-transforms").assertExists()
                                    EditTab.STICKERS -> compose.onNodeWithTag("regular-sticker-layers").assertExists()
                                    EditTab.FRAMES -> compose.onNodeWithTag("regular-frame-controls").assertExists()
                                    else -> error("Missing ordinary controls for $title")
                                }
                            }
                            val view = currentView()
                            assertEquals(title, tab.name, view.tool)
                            val settled = if (tab == EditTab.LOOKS) null else view
                            exactView(title, selected.copy(viewport = settled))
                        }

                        railAction("photo-tools", 12, "Crop", byAccess = false).assertIsSelected()
                        val crop = exactView("Crop before flip", selected.copy(viewport = afterViewport.copy(
                            tool = "CROP", developTarget = null)))
                        val flip = railAction("crop-transforms", 4, "Flip horizontal", byAccess = true)
                        val flipped = revision(crop, crop.document.copy(mirrored = true))
                        assertEquals(crop.copy(contentRevision = crop.contentRevision + 1,
                            document = crop.document.copy(mirrored = true),
                            history = EditHistory(undo = crop.history.undo + crop.document)), flipped)
                        flip.performScrollTo().assertIsSelected()
                        nativeWorkspaceControl(activity, flip, "Flip horizontal", enabled = true, selected = true)
                        undo.performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                        val unflipped = revision(flipped, crop.document)
                        assertEquals(crop.copy(contentRevision = flipped.contentRevision + 1,
                            history = crop.history.copy(redo = listOf(flipped.document))), unflipped)
                        flip.performScrollTo().assert(!isSelected())
                        assertPrecisionSourceBytes(source, bytes)
                    }
                }
            } catch (failure: Throwable) {
                custody.unwind(failure)
            } finally {
                custody.finish()
            }
        }
        return null
    }

    private class CompactProbeAttachment(val view: View, val editor: LayoutCoordinates)

    private class CompactLooksSeed(
        val patch: WindowRect, val sample: IntOffset, val expectedArgb: Int, val chipWindow: Rect,
        val labelOrigin: Offset, val terms: String
    )

    private class CompactLooksReceipt(
        private val report: String,
        private val detachedMarker: Boolean,
        private val removalRemainingNs: Long,
        private val transitionRemainingNs: Long,
        private val deadlineNs: Long
    ) {
        fun reportBeforeSelectorReturn() {
            // The original fixture's finally has completed before the selector reaches this point.
            val evidence = "markerDetached=$detachedMarker removalRemainingNs=$removalRemainingNs " +
                "transitionRemainingNs=$transitionRemainingNs"
            check(deadlineNs - System.nanoTime() > 0L) {
                "Ordinary Looks selector reached its deadline before reporting; $evidence"
            }
            Log.i("GzCompactLooksMeasure", "PROVISIONAL observation=$report $evidence")
            check(deadlineNs - System.nanoTime() > 0L) {
                "Ordinary Looks selector reached its deadline before return; $evidence"
            }
        }
    }

    private fun compactLooksSeed(
        paragraph: Paragraph, origin: Offset, clip: Rect, hit: Rect, chipWindow: Rect, compact: Rect
    ): CompactLooksSeed {
        val sdk = Build.VERSION.SDK_INT
        val (sample, expectedAlpha, expectedArgb) = when (sdk) {
            29 -> Triple(IntOffset(196, 463), 174, -8484975)
            35 -> Triple(IntOffset(194, 529), 177, -8353645)
            else -> error("No retained Ordinary Looks operand for API $sdk")
        }
        val expectedOrigin = Offset(67f, if (sdk == 29) 449f else 515f)
        val expectedClip = if (sdk == 29) Rect(28f, 419f, 308f, 564f) else Rect(28f, 485f, 303f, 630f)
        check(compact == Rect(0f, 0f, 880f, 990f) && origin == expectedOrigin &&
            clip == expectedClip && hit == expectedClip) {
            "Ordinary Looks geometry differs: API=$sdk host=$compact origin=$origin clip=$clip hit=$hit"
        }
        val left = floor(origin.x).toInt() - 4
        val top = floor(origin.y).toInt() - 4
        val width = ceil(paragraph.width).toInt() + 9
        val height = ceil(paragraph.height).toInt() + 9
        val patch = WindowRect(left, top, left + width, top + height)
        check(WindowRect(0, 0, 880, 990).contains(patch) && patch.contains(sample.x, sample.y))
        val mask = ImageBitmap(width, height)
        val canvas = Canvas(mask)
        canvas.translate(origin.x - left, origin.y - top)
        paragraph.paint(canvas, color = ComposeColor.White, shadow = null, textDecoration = null, drawStyle = null)
        val maskPixels = mask.toPixelMap()
        for (y in 0 until height) for (x in 0 until width) {
            if (maskPixels[x, y].alpha == 0f) continue
            val center = Offset(left + x + .5f, top + y + .5f)
            check(x > 0 && y > 0 && x < width - 1 && y < height - 1 && clip.contains(center) && hit.contains(center)) {
                "Ordinary Looks paragraph footprint is clipped at $center"
            }
        }
        val alpha = (maskPixels[sample.x - left, sample.y - top].alpha * 255f).roundToInt()
        check(alpha == expectedAlpha) { "Ordinary Looks mask differs: API=$sdk point=$sample alpha=$alpha" }
        return CompactLooksSeed(patch, sample, expectedArgb, chipWindow, origin, "API=$sdk sample=$sample alpha=$alpha")
    }

    // Created and read on main. No new layout or semantics node is installed in the editor.
    private class CompactProbeNode(private val node: SemanticsNode) {
        private val layout = node.layoutInfo
        private val coordinates = layout.coordinates
        private val size = coordinates.size
        private val origin = coordinates.localToWindow(Offset.Zero)
        private val window = node.boundsInWindow
        private val root = node.boundsInRoot
        private val position = node.positionInRoot
        val rootCoordinates = coordinates.findRootCoordinates()

        fun windowBounds(): Rect {
            check(layout.isPlaced && node.layoutInfo === layout && layout.coordinates === coordinates &&
                coordinates.isAttached && coordinates.findRootCoordinates() === rootCoordinates &&
                coordinates.size == size && node.boundsInWindow == window &&
                node.boundsInRoot == root && node.positionInRoot == position &&
                coordinates.localToWindow(Offset.Zero) == origin &&
                coordinates.localToWindow(Offset(1f, 0f)) == origin + Offset(1f, 0f) &&
                coordinates.localToWindow(Offset(0f, 1f)) == origin + Offset(0f, 1f) &&
                coordinates.localToWindow(Offset(size.width.toFloat(), size.height.toFloat())) ==
                origin + Offset(size.width.toFloat(), size.height.toFloat())) {
                "Ordinary Looks probe node moved, detached or transformed: id=${node.id}"
            }
            return window
        }
    }

    private class CompactLooksMeasurement(
        private val activity: MainActivity,
        private val window: Window,
        private val decor: View,
        private val token: IBinder,
        private val sourceNodes: List<SemanticsNode>,
        private val currentAttachment: () -> CompactProbeAttachment?,
        private val seed: CompactLooksSeed,
        private val deadlineNs: Long
    ) {
        private data class Geometry(
            val decor: WindowRect, val visible: WindowRect, val root: WindowRect, val host: WindowRect
        )

        private enum class Phase { Start, Baseline, Commit, Marked }

        private sealed interface Status
        private data object Capturing : Status
        private class Closing(val outcome: Result<String>) : Status
        private class Finished(
            val outcome: Result<String>, val removal: RemovalReceipt?, val retirementFailure: Throwable?
        ) : Status {
            @Volatile var transitionRemainingNs: Long? = null
        }
        private class RemovalReceipt(val detachedMarker: Boolean, val remainingNs: Long)

        private val handler = Handler(Looper.getMainLooper())
        private val done = CountDownLatch(1)
        private val status = AtomicReference<Status>(Capturing)
        private val captureCutoffNs = deadlineNs - minOf(500_000_000L, remaining().coerceAtLeast(0L) / 4)
        private lateinit var nodes: List<CompactProbeNode>
        private lateinit var attachment: CompactProbeAttachment
        @Volatile private var phase = Phase.Start
        private var drawable: CompactProbeMarker? = null
        private var markerOverlay: ViewOverlay? = null
        private var commitObserver: ViewTreeObserver? = null
        private var commitCallback: Runnable? = null

        private fun remaining() = deadlineNs - System.nanoTime()
        private fun captureRemaining() = captureCutoffNs - System.nanoTime()

        fun measure(): CompactLooksReceipt {
            check(Looper.myLooper() !== handler.looper)
            check(handler.post { guarded(Phase.Start) { start() } }) { "Looks probe UI post failed" }
            val signalled = try {
                if (done.await(captureRemaining().coerceAtLeast(0L), TimeUnit.NANOSECONDS)) {
                    true
                } else {
                    cancel(AssertionError("Ordinary Looks capture cutoff at $phase"))
                    done.await(remaining().coerceAtLeast(0L), TimeUnit.NANOSECONDS)
                }
            } catch (failure: InterruptedException) {
                cancel(failure)
                val finished = sealWithoutReceipt(failure)
                Thread.currentThread().interrupt()
                verifyFinished(finished)
                throw failure
            }
            val finished = status.get() as? Finished
                ?: sealWithoutReceipt(AssertionError("Ordinary Looks deadline at $phase"))
            verifyFinished(finished)
            val report = finished.outcome.getOrThrow()
            val removal = checkNotNull(finished.removal)
            val transitionRemainingNs = finished.transitionRemainingNs
            check(signalled && transitionRemainingNs != null && transitionRemainingNs > 0L) {
                "Ordinary Looks terminal transition was not proved before its deadline: signalled=$signalled " +
                    "transitionRemainingNs=$transitionRemainingNs markerDetached=${removal.detachedMarker} " +
                    "removalRemainingNs=${removal.remainingNs}"
            }
            check(!report.startsWith("FIT ") || removal.detachedMarker) {
                "Ordinary Looks FIT has no verified overlay removal"
            }
            val receipt = CompactLooksReceipt(
                report, removal.detachedMarker, removal.remainingNs, transitionRemainingNs, deadlineNs
            )
            check(remaining() > 0L) {
                "Ordinary Looks receipt reached the caller after its deadline: markerDetached=${removal.detachedMarker} " +
                    "removalRemainingNs=${removal.remainingNs} transitionRemainingNs=$transitionRemainingNs"
            }
            return receipt
        }

        private fun verifyFinished(finished: Finished) {
            val first = finished.outcome.exceptionOrNull()
            val retirementFailure = finished.retirementFailure
            if (first != null) {
                if (retirementFailure != null) first.addSuppressed(retirementFailure)
                finished.removal?.let {
                    first.addSuppressed(AssertionError(
                        "Ordinary Looks removal receipt markerDetached=${it.detachedMarker} remainingNs=${it.remainingNs}"
                    ))
                }
                throw first
            }
            if (retirementFailure != null) throw retirementFailure
        }

        private fun sealWithoutReceipt(failure: Throwable): Finished {
            while (true) {
                val current = status.get()
                if (current is Finished) return current
                val outcome = (current as? Closing)?.outcome ?: Result.failure(failure)
                val finished = Finished(outcome, null,
                    AssertionError("Ordinary Looks overlay removal unresolved: no in-budget main-thread receipt"))
                if (status.compareAndSet(current, finished)) return finished
            }
        }

        private fun cancel(failure: Throwable) {
            val closing = Closing(Result.failure(failure))
            if (!status.compareAndSet(Capturing, closing)) return
            if (!handler.post { retire(closing) }) {
                sealWithoutReceipt(failure)
                done.countDown()
            }
        }

        private fun guarded(expected: Phase, action: () -> Unit) {
            if (status.get() !== Capturing) return
            try {
                check(captureRemaining() > 0L) { "Ordinary Looks callback was late at $expected" }
                check(phase == expected) { "Unexpected Looks callback: $expected while $phase" }
                action()
            } catch (failure: Throwable) {
                finish(Result.failure(failure))
            }
        }

        private fun finish(outcome: Result<String>) {
            val timely = if (outcome.isSuccess && captureRemaining() <= 0L) {
                Result.failure(AssertionError("Ordinary Looks capture finished after its cutoff at $phase"))
            } else outcome
            val closing = Closing(timely)
            if (status.compareAndSet(Capturing, closing)) retire(closing)
        }

        private fun retire(closing: Closing) {
            var receipt: RemovalReceipt? = null
            var failure: Throwable? = null
            try {
                val detached = removeMarker()
                val timeLeft = remaining()
                check(timeLeft > 0L) { "Ordinary Looks overlay removal unresolved: receipt after deadline" }
                receipt = RemovalReceipt(detached, timeLeft)
            } catch (cleanup: Throwable) {
                failure = AssertionError("Ordinary Looks overlay removal unresolved: no verified in-budget receipt", cleanup)
            }
            val finished = Finished(closing.outcome, receipt, failure)
            if (status.compareAndSet(closing, finished)) {
                // Published status is provisional until this observation, which follows the CAS.
                finished.transitionRemainingNs = remaining()
                done.countDown()
            }
        }

        private fun removeMarker(): Boolean {
            val observer = commitObserver
            val callback = commitCallback
            val marker = drawable
            commitCallback = null
            commitObserver = null
            try {
                if (observer != null && observer.isAlive && callback != null) {
                    observer.unregisterFrameCommitCallback(callback)
                }
            } finally {
                if (marker != null) {
                    checkNotNull(markerOverlay).remove(marker)
                    check(marker.callback == null) { "Ordinary Looks overlay removal unresolved: marker remains attached" }
                    drawable = null
                    markerOverlay = null
                }
            }
            return marker != null
        }

        private fun integral(rect: Rect): WindowRect {
            val value = WindowRect(
                rect.left.roundToInt(), rect.top.roundToInt(), rect.right.roundToInt(), rect.bottom.roundToInt()
            )
            check(rect == Rect(value.left.toFloat(), value.top.toFloat(), value.right.toFloat(), value.bottom.toFloat())) {
                "Fractional Ordinary Looks window bounds $rect"
            }
            return value
        }

        private fun geometry(): Geometry {
            check(activity.window === window && window.decorView === decor && decor.windowToken === token &&
                decor.isAttachedToWindow && decor.isShown && decor.hasWindowFocus() &&
                !activity.isDestroyed && !activity.isFinishing && decor.matrix.isIdentity) {
                "Ordinary Looks focused window changed or was transformed"
            }
            val inWindow = IntArray(2).also(decor::getLocationInWindow)
            val onScreen = IntArray(2).also(decor::getLocationOnScreen)
            val physical = WindowRect(inWindow[0], inWindow[1], inWindow[0] + decor.width, inWindow[1] + decor.height)
            val visible = WindowRect()
            check(decor.getLocalVisibleRect(visible)) { "Ordinary Looks decor has no visible area" }
            visible.offset(inWindow[0], inWindow[1])
            val unobscured = WindowRect().also(decor::getWindowVisibleDisplayFrame)
            unobscured.offset(inWindow[0] - onScreen[0], inWindow[1] - onScreen[1])
            check(visible.intersect(physical) && visible.intersect(unobscured)) { "Looks visible window is empty" }
            val bounds = nodes.map { it.windowBounds() }
            val root = integral(bounds[0])
            val host = integral(bounds[1])
            val live = checkNotNull(currentAttachment()) { "Ordinary Looks has no registered Compose host" }
            val owner = live.view
            val ancestry = generateSequence(owner) { it.parent as? View }.takeWhile { it !== decor }.toList()
            check(owner === attachment.view && live.editor === attachment.editor && owner.isAttachedToWindow &&
                owner.isShown && owner.hasWindowFocus() && owner.rootView === decor.rootView &&
                ancestry.lastOrNull()?.parent === decor && ancestry.all { it.windowToken === token && it.matrix.isIdentity }) {
                "Ordinary Looks registered Compose View does not belong to the focused window"
            }
            val rootCoordinates = nodes[0].rootCoordinates
            val composeOrigin = IntArray(2).also(owner::getLocationInWindow)
            val composeBounds = WindowRect(composeOrigin[0], composeOrigin[1],
                composeOrigin[0] + owner.width, composeOrigin[1] + owner.height)
            check(live.editor.isAttached && live.editor.findRootCoordinates() === rootCoordinates &&
                nodes.all { it.rootCoordinates === rootCoordinates } &&
                live.editor.boundsInRoot() == Rect(0f, 0f, 880f, 990f) &&
                integral(live.editor.boundsInWindow()) == host && composeBounds == root &&
                rootCoordinates.localToWindow(Offset.Zero) == Offset(root.left.toFloat(), root.top.toFloat())) {
                "Ordinary Looks Compose root or registered host does not match its Android View"
            }
            check(host.width() == 880 && host.height() == 990 && root.left == host.left && root.top == host.top &&
                root.contains(host) && visible.contains(host)) {
                "Ordinary Looks editor is clipped or displaced: decor=$physical visible=$visible root=$root host=$host"
            }
            return Geometry(physical, visible, root, host)
        }

        private fun start() {
            check(sourceNodes[4].boundsInWindow == seed.chipWindow &&
                sourceNodes[5].positionInRoot == seed.labelOrigin) { "Ordinary Looks contact moved before measurement" }
            attachment = checkNotNull(currentAttachment()) { "Ordinary Looks host was never placed" }
            nodes = sourceNodes.map(::CompactProbeNode)
            val measured = geometry()
            val visible = measured.visible
            val host = measured.host
            val width = seed.patch.width()
            val height = seed.patch.height() + 4
            val strips = listOf(
                WindowRect(visible.left, visible.top, visible.right, host.top),
                WindowRect(visible.left, host.bottom, visible.right, visible.bottom),
                WindowRect(visible.left, visible.top, host.left, visible.bottom),
                WindowRect(host.right, visible.top, visible.right, visible.bottom)
            )
            val terms = "${seed.terms} decor=${measured.decor} visible=$visible root=${measured.root} host=$host " +
                "footprint=${width}x$height strips=${strips.map { "${it.width()}x${it.height()}" }}"
            val strip = strips.firstOrNull { it.width() >= width && it.height() >= height }
            val spare = strip?.let { WindowRect(it.left, it.top, it.left + width, it.top + height) }
            val patch = WindowRect(seed.patch).also { it.offset(host.left, host.top) }
            check(host.contains(patch))
            val baselineBounds = if (spare == null) host else visible
            phase = Phase.Baseline
            copy(baselineBounds, Phase.Baseline) { before ->
                check(geometry() == measured) { "Ordinary Looks window changed during baseline capture" }
                val baseline = pixelsIn(before, baselineBounds, patch)
                val sampleIndex = (seed.sample.y - seed.patch.top) * seed.patch.width() +
                    seed.sample.x - seed.patch.left
                val actual = baseline[sampleIndex]
                check(actual == seed.expectedArgb) {
                    "Ordinary Looks baseline pixel differs: ${seed.terms} expected=${seed.expectedArgb} actual=$actual"
                }
                if (spare == null) {
                    finish(Result.success("NO_FIT $terms ARGB=$actual"))
                    return@copy
                }
                check(visible.contains(spare) && !WindowRect.intersects(host, spare))
                val marker = CompactProbeMarker(spare, measured.decor, UUID.randomUUID().leastSignificantBits.toInt())
                check(marker.colorsAreAbsent(before, visible)) { "Fresh marker already present in the baseline" }
                val overlay = decor.overlay
                check(status.get() === Capturing && captureRemaining() > 0L) {
                    "Ordinary Looks overlay installation missed its deadline"
                }
                markerOverlay = overlay
                drawable = marker
                overlay.add(marker)
                check(marker.callback != null) { "Ordinary Looks overlay was not attached" }
                val observer = decor.viewTreeObserver
                check(observer.isAlive)
                phase = Phase.Commit
                val callback = Runnable {
                    // All ownership reads stay on main, including when the render callback originates off-main.
                    handler.post {
                        guarded(Phase.Commit) {
                            check(marker.hardwareDrawn && geometry() == measured) {
                                "Ordinary Looks hardware draw or focused geometry was not verified"
                            }
                            phase = Phase.Marked
                            copy(visible, Phase.Marked) { after ->
                                check(geometry() == measured) { "Ordinary Looks window changed during marked capture" }
                                comparePatch(baseline, pixelsIn(after, visible, patch), patch)
                                check(marker.colorsArePresent(after, visible)) { "Wrong, missing or clipped fresh marker" }
                                finish(Result.success("FIT $terms ARGB=$actual spare=$spare hardware=true targetEqual=true"))
                            }
                        }
                    }
                }
                commitObserver = observer
                commitCallback = callback
                observer.registerFrameCommitCallback(callback)
                decor.postInvalidateOnAnimation()
            }
        }

        private fun copy(bounds: WindowRect, expected: Phase, read: (Bitmap) -> Unit) {
            check(captureRemaining() > 0L && status.get() === Capturing)
            val pixels = Bitmap.createBitmap(bounds.width(), bounds.height(), Bitmap.Config.ARGB_8888)
            try {
                check(captureRemaining() > 0L && status.get() === Capturing)
                PixelCopy.request(window, WindowRect(bounds), pixels, { status ->
                    try {
                        guarded(expected) {
                            check(status == PixelCopy.SUCCESS) { "Ordinary Looks PixelCopy status=$status at $expected" }
                            read(pixels)
                        }
                    } finally {
                        pixels.recycle()
                    }
                }, handler)
            } catch (failure: Throwable) {
                pixels.recycle()
                throw failure
            }
        }

        private fun pixelsIn(bitmap: Bitmap, copyBounds: WindowRect, patch: WindowRect): IntArray {
            check(copyBounds.contains(patch))
            val pixels = IntArray(patch.width() * patch.height())
            bitmap.getPixels(pixels, 0, patch.width(), patch.left - copyBounds.left, patch.top - copyBounds.top,
                patch.width(), patch.height())
            return pixels
        }

        private fun comparePatch(baseline: IntArray, marked: IntArray, patch: WindowRect) {
            val first = baseline.indices.firstOrNull { baseline[it] != marked[it] }
            check(first == null) {
                val index = checkNotNull(first)
                "Ordinary Looks target changed at ${patch.left + index % patch.width()},${patch.top + index / patch.width()} " +
                    "baseline=${baseline[index]} marked=${marked[index]}"
            }
        }
    }

    private class CompactProbeMarker(spare: WindowRect, decor: WindowRect, nonce: Int) : Drawable() {
        private val points = listOf(
            IntOffset(spare.left, spare.top), IntOffset(spare.right - 3, spare.top),
            IntOffset(spare.left, spare.bottom - 3), IntOffset(spare.right - 3, spare.bottom - 3)
        )
        private val colors = listOf(0x1172AD, 0xE5963B, 0x27CA64, 0xB447E0)
            .map { 0xFF000000.toInt() or (it xor (nonce and 0x00FFFFFF)) }
        private val left = decor.left
        private val top = decor.top
        private val paint = Paint()
        @Volatile var hardwareDrawn = false
            private set

        init {
            check(spare.width() >= 6 && spare.height() >= 6 && colors.distinct().size == points.size)
            setBounds(spare.left - left, spare.top - top, spare.right - left, spare.bottom - top)
        }

        override fun draw(canvas: android.graphics.Canvas) {
            val clip = WindowRect()
            if (!canvas.isHardwareAccelerated || !canvas.getClipBounds(clip) || !clip.contains(bounds)) return
            val saved = canvas.save()
            try {
                if (!canvas.clipRect(bounds)) return
                points.forEachIndexed { index, point ->
                    paint.color = colors[index]
                    val x = (point.x - left).toFloat()
                    val y = (point.y - top).toFloat()
                    canvas.drawRect(x, y, x + 3f, y + 3f, paint)
                }
                hardwareDrawn = true
            } finally {
                canvas.restoreToCount(saved)
            }
        }

        private fun cornerMatches(bitmap: Bitmap, visible: WindowRect, index: Int): Boolean {
            val point = points[index]
            return (0..2).all { y ->
                (0..2).all { x ->
                    bitmap.getPixel(point.x + x - visible.left, point.y + y - visible.top) == colors[index]
                }
            }
        }

        fun colorsAreAbsent(bitmap: Bitmap, visible: WindowRect) =
            points.indices.none { cornerMatches(bitmap, visible, it) }

        fun colorsArePresent(bitmap: Bitmap, visible: WindowRect) =
            points.indices.all { cornerMatches(bitmap, visible, it) }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Suppress("DEPRECATION")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    private fun assertCompactValueInk(
        route: String,
        value: String,
        mountedLayout: TextLayoutResult,
        origin: Offset,
        visible: Rect,
        hostBounds: Rect,
        captured: PixelMap
    ) {
        // Read the mounted style, but measure a fresh, naturally wide paragraph.
        // The semantics paragraph itself can be wider than the measured Text.
        val input = mountedLayout.layoutInput
        assertEquals(value, input.text.text)
        val style = resolveDefaults(input.style, input.layoutDirection)
        val foreground = style.color
        assertTrue("$route $value must have an opaque text color", foreground != ComposeColor.Unspecified &&
            foreground.alpha == 1f)
        val intrinsics = ParagraphIntrinsics(value, style, density = input.density,
            fontFamilyResolver = input.fontFamilyResolver)
        val paragraph = Paragraph(intrinsics, Constraints(maxWidth = ceil(intrinsics.maxIntrinsicWidth).toInt()),
            maxLines = 1, overflow = TextOverflow.Clip)
        assertEquals("$route reference value must be one complete line", 1, paragraph.lineCount)
        assertFalse("$route reference value was ellipsized", paragraph.isLineEllipsized(0))
        assertEquals(value.length, paragraph.getLineEnd(0, visibleEnd = true))

        val pad = 4
        val anchor = IntOffset(floor(origin.x).toInt(), floor(origin.y).toInt())
        val referenceOrigin = Offset(pad + origin.x - anchor.x, pad + origin.y - anchor.y)
        val reference = ImageBitmap(ceil(paragraph.width).toInt() + pad * 2 + 1,
            ceil(paragraph.height).toInt() + pad * 2 + 1)
        val canvas = Canvas(reference)
        canvas.translate(referenceOrigin.x, referenceOrigin.y)
        paragraph.paint(canvas, color = ComposeColor.White, shadow = null, textDecoration = null, drawStyle = null)
        val ink = reference.toPixelMap()
        // captureToImage crops on rounded boundsInRoot edges.
        val captureOrigin = IntOffset(hostBounds.left.roundToInt(), hostBounds.top.roundToInt())

        fun seesInk(point: IntOffset, rightExclusive: Int = Int.MAX_VALUE): Boolean {
            // A one-pixel neighborhood allows for antialiasing differences between canvas and window.
            for (dy in -1..1) for (dx in -1..1) {
                val x = point.x + dx
                val y = point.y + dy
                val captureX = x - captureOrigin.x
                val captureY = y - captureOrigin.y
                if (x >= rightExclusive || !visible.contains(Offset(x + .5f, y + .5f)) ||
                    captureX !in 0 until captured.width || captureY !in 0 until captured.height) continue
                val actual = captured[captureX, captureY]
                if (abs(actual.red - foreground.red) <= .20f && abs(actual.green - foreground.green) <= .20f &&
                    abs(actual.blue - foreground.blue) <= .20f) return true
            }
            return false
        }

        val referenceGlyphs = value.indices.map { index ->
            val advance = paragraph.getBoundingBox(index)
            buildList {
                for (x in 0 until ink.width) {
                    val center = x + .5f - referenceOrigin.x
                    // The first and last characters also own any ink beyond their caret advances.
                    if ((index > 0 && center < advance.left) ||
                        (index < value.lastIndex && center >= advance.right)) continue
                    for (y in 0 until ink.height) {
                        if (ink[x, y].alpha >= .80f) add(IntOffset(anchor.x + x - pad, anchor.y + y - pad))
                    }
                }
            }
        }
        for ((index, glyph) in referenceGlyphs.withIndex()) {
            val label = "$route $value character $index (${value[index]})"
            assertTrue("$label has no reference ink", glyph.isNotEmpty())
            val clipped = glyph.firstOrNull { !visible.contains(Offset(it.x + .5f, it.y + .5f)) }
            assertNull("$label reference ink outside visible bounds $visible", clipped)
            val missing = glyph.firstOrNull { !seesInk(it) }
            assertNull("$label is missing rendered ink; visible=$visible foreground=$foreground", missing)
        }
        if (value == "+0.00") {
            val digit = referenceGlyphs.last()
            val left = digit.minOf { it.x }
            val right = digit.maxOf { it.x }
            val crop = left + (right - left) / 2
            assertTrue("$route final digit must have ink on both sides of the controlled crop", left < crop && crop < right)
            assertTrue("$route ink comparison accepted a cropped final digit", digit.any { !seesInk(it, crop) })
        }
    }

    @Test fun precisionEntryExposureHistoryNamedReopenAndExportKeepTheExactSource() {
        when (val phase = InstrumentationRegistry.getArguments().getString("precisionProcessPhase")) {
            "seed" -> return seedPrecisionProcess()
            "reopen" -> return reopenPrecisionProcess()
            null -> Unit
            else -> error("Unknown precisionProcessPhase: $phase")
        }
        WorkspaceFixture(target).use { fixture ->
            val original = sourcePng(16)
            val regularPng = sourcePng(8)
            val source = fixture.createMedia("source", original)
            val ordinary = fixture.createMedia("ordinary", regularPng)
            val destination = fixture.createMedia("output", SENTINEL)
            val identity = RegularPrecisionSource.Identity(sha256(original), original.size.toLong(), 3, 1)
            val pickers = EditorPickers()
            val exportTag = "workspace-command-export"
            val exportDetail = "16-bit PNG. For TIFF, use Export 16-bit TIFF."
            val detailInExport = hasText(exportDetail, substring = false) and hasAnyAncestor(hasTestTag(exportTag))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val isolatedContext = fixture.contextFor(activity)
                    activity.setContent {
                        CompositionLocalProvider(
                            LocalContext provides isolatedContext,
                            LocalActivityResultRegistryOwner provides pickers
                        ) {
                            MaterialTheme(colorScheme = darkColorScheme()) {
                                PhotoEditorScreen(recoverStandaloneRegular = true)
                            }
                        }
                    }
                }

                openPhoto("Open 16-bit PNG…", pickers, source)
                waitText("Media opened")
                exposureValue("+0.00")
                compose.onNodeWithTag("photo-tools").assertDoesNotExist()

                compose.onNodeWithContentDescription("Adjust Exposure", substring = false)
                    .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(1f)) }
                exposureValue("+1.00")
                compose.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
                exposureValue("+0.00")
                compose.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
                exposureValue("+1.00")

                tap("Options")
                tap("Save project")
                waitText("Save editable project")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(PROJECT)
                tap("Save")
                waitText("Project saved on your phone")
                val saved = requireNotNull(ProjectStore.loadNamed(fixture.storage, PROJECT))
                val manifest = requireNotNull(saved.content.linkedWork) {
                    "A native precision Save must carry its typed manifest."
                }
                assertEquals(source, saved.content.image)
                assertEquals(EXPOSURE, saved.content.document)
                val named = runBlocking {
                    when (val result = fixture.store.loadNamed(manifest, saved.project)) {
                        is NativeWorkResult.Ok -> result.value
                        is NativeWorkResult.Failed -> error("The precision project could not reopen: " + result.reason)
                    }
                }
                val namedRegular = requireNotNull(named.regular)
                assertEquals(identity, namedRegular.precision)
                assertEquals(saved.project, namedRegular.savedRef)
                assertEquals(EXPOSURE, namedRegular.clean)
                assertEquals(listOf(EditDocument()), namedRegular.history.undo)
                assertTrue(namedRegular.history.redo.isEmpty())
                val savedWorking = awaitRegular(fixture.store) {
                    it.savedRef == saved.project && it.clean == EXPOSURE
                }

                openPhoto("Open 16-bit PNG…", pickers, null)
                exposureValue("+1.00")
                val refusal = compose.onNodeWithText(
                    "Could not open photo: Only 16-bit RGB, RGBA or explicit sRGB grayscale PNG is supported.",
                    substring = false
                )
                openPhoto("Open 16-bit PNG…", pickers, ordinary)
                try {
                    compose.waitUntil("the typed picker rejects the 8-bit PNG", 15_000) { refusal.isDisplayed() }
                } catch (timeout: ComposeTimeoutException) {
                    val notices = compose.onAllNodesWithText("Could not open photo:", substring = true)
                        .fetchSemanticsNodes().flatMap { it.config[SemanticsProperties.Text] }.map { it.text }
                    timeout.addSuppressed(AssertionError("Visible typed-open notices: $notices"))
                    throw timeout
                }
                exposureValue("+1.00")
                val afterRejected = awaitRegular(fixture.store) { it.savedRef == saved.project }
                assertEquals(savedWorking, afterRejected)
                assertArrayEquals(original, fixture.read(source))

                // Leave the precision editor through the ordinary photo route, then reopen the named work.
                openPhoto("New Photo", pickers, ordinary)
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isNotEmpty()
                }
                val ordinaryWork = awaitRegular(fixture.store) { it.uri == ordinary }
                assertNull(ordinaryWork.precision)
                assertEquals(EditDocument(), ordinaryWork.document)

                tap("Options")
                compose.onNodeWithTag(exportTag).performScrollTo().assertIsDisplayed().assertIsEnabled()
                compose.onNodeWithText(exportDetail, substring = false, useUnmergedTree = true).assertDoesNotExist()
                compose.onNodeWithTag("workspace-command-open_project").performScrollTo()
                tap("Open project…")
                waitText(PROJECT)
                compose.onNodeWithText(PROJECT, substring = false).performScrollTo().performClick()
                tap("Open project")
                exposureValue("+1.00")
                compose.onNodeWithTag("photo-tools").assertDoesNotExist()
                val reopened = awaitRegular(fixture.store) {
                    it.savedRef == saved.project && it.precision == identity
                }
                assertNotEquals(savedWorking.ownerId, reopened.ownerId)
                assertNotEquals(ordinaryWork.ownerId, reopened.ownerId)
                assertEquals(source, reopened.uri)
                assertEquals(EXPOSURE, reopened.document)
                assertEquals(listOf(EditDocument()), reopened.history.undo)

                tap("Options")
                val export = compose.onNodeWithTag(exportTag).performScrollTo().assertIsDisplayed().assertIsEnabled()
                compose.onNode(detailInExport, useUnmergedTree = true).assertIsDisplayed()
                compose.onNodeWithTag("workspace-command-export_alternate").performScrollTo().assertIsDisplayed()
                    .assertIsEnabled().assertTextContains("Export 16-bit TIFF…")
                compose.runOnIdle {
                    assertFalse(pickers.destinationReady)
                    assertEquals(0, pickers.destinationLaunches)
                }
                export.performScrollTo()
                tap("Export image…")
                compose.waitUntil(15_000) { pickers.destinationReady }
                assertArrayEquals(SENTINEL, fixture.read(destination))
                compose.runOnIdle { pickers.deliverDestination(destination) }
                waitText("Saved 3 × 1 · 16-bit PNG", substring = true)
                assertPrecisionOutput(fixture.read(destination))
                assertNull(PendingExportJournal(fixture.storage.filesDir).read(ExportWorkspace.PHOTO))
                assertArrayEquals(original, fixture.read(source))
                assertArrayEquals(regularPng, fixture.read(ordinary))
                compose.runOnIdle {
                    assertEquals(4, pickers.photoLaunches)
                    assertEquals(1, pickers.destinationLaunches)
                }
            }
        }
    }

    @Test fun managedWorkingDraftRelinksOnlyTheOriginalAndKeepsItsNamedBaseline() {
        for (format in listOf(RegularPrecisionFormat.PNG16, RegularPrecisionFormat.TIFF16)) {
            WorkspaceFixture(target).use { fixture ->
                val isTiff = format == RegularPrecisionFormat.TIFF16
                fun typedBytes(exposure: Float): ByteArray {
                    if (!isTiff) return sourcePng(16, intent = if (exposure == 0f) 2 else 1)
                    val source = RegularPrecisionSource.open(sourcePng(16).inputStream())
                    return ByteArrayOutputStream().also {
                        source.writeTiff(it, PrecisionTiff16.ColorSpace.DISPLAY_P3, exposure)
                    }.toByteArray()
                }
                val bytes = typedBytes(0f)
                val changed = typedBytes(-1f)
                val mime = if (isTiff) "image/tiff" else "image/png"
                val original = fixture.createMedia("draft-original", bytes, mime)
                val alias = fixture.createMedia("draft-alias", bytes, mime)
                val wrong = fixture.createMedia("different-draft-source", changed, mime)
                val outgoing = fixture.createMedia("outgoing-photo", sourcePng(8))
                fun sourceIdentity(content: ByteArray) =
                    RegularDevelopSource.open(content.inputStream(), format, expected = null, cancelCheck = {}).identity
                val identity = sourceIdentity(bytes)
                val changedIdentity = sourceIdentity(changed)
                assertEquals(identity.width, changedIdentity.width)
                assertEquals(identity.height, changedIdentity.height)
                assertEquals(identity.byteLength, changedIdentity.byteLength)
                assertNotEquals(identity.sha256, changedIdentity.sha256)

                val neutral = EditDocument()
                val draft = NativeRegularState(
                    ownerId = "managed-draft-owner", sourceId = "managed-draft-original", sourceRevision = 3,
                    contentRevision = 8, uri = original, document = EXPOSURE, entry = neutral, clean = neutral,
                    reset = neutral, history = EditHistory(undo = listOf(neutral)), savedRef = null,
                    precision = identity, precisionFormat = format
                )
                val other = draft.copy(ownerId = "outgoing-owner", sourceId = "outgoing-original",
                    sourceRevision = 0, contentRevision = 0, uri = outgoing, document = neutral,
                    history = EditHistory(), precision = null, precisionFormat = RegularPrecisionFormat.PNG16)
                fun state(photo: NativeRegularState) =
                    NativeWorkState(photo.ownerId, NativeWorkMode.REGULAR, photo, pro = null, link = null)
                fun <T> required(result: NativeWorkResult<T>): T = when (result) {
                    is NativeWorkResult.Ok -> result.value
                    is NativeWorkResult.Failed -> error("Could not prepare working-draft fixture: ${result.reason}")
                }
                val projectName = "Managed working draft"
                val (started, savedDraft) = runBlocking {
                    val namedLease = required(fixture.store.prepare(state(draft.copy(document = neutral,
                        history = EditHistory()))))
                    val saved = try {
                        fixture.store.saveNamed(ProjectSaveIntent.Create(projectName), namedLease) as ProjectSaveResult.Saved
                    } finally {
                        fixture.store.release(namedLease)
                    }
                    val retained = draft.copy(savedRef = saved.project)
                    val activeLease = required(fixture.store.prepare(state(other)))
                    val draftLease = required(fixture.store.prepare(state(retained)))
                    try {
                        required(fixture.store.acknowledge(0, activeLease, draftLease)) to retained
                    } finally {
                        fixture.store.release(activeLease)
                        fixture.store.release(draftLease)
                    }
                }
                val originalProject = requireNotNull(ProjectStore.loadNamed(fixture.storage, projectName))
                assertEquals(original, originalProject.content.image)
                assertEquals(neutral, originalProject.content.document)
                fixture.remove(original)

                val pickers = EditorPickers()
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    scenario.onActivity { activity ->
                        val isolatedContext = fixture.contextFor(activity)
                        activity.setContent {
                            CompositionLocalProvider(
                                LocalContext provides isolatedContext,
                                LocalActivityResultRegistryOwner provides pickers
                            ) {
                                MaterialTheme(colorScheme = darkColorScheme()) {
                                    PhotoEditorScreen(recoverStandaloneRegular = true)
                                }
                            }
                        }
                    }
                    assertEquals(other, awaitRegular(fixture.store) { it.ownerId == other.ownerId })
                    compose.waitUntil(15_000) {
                        compose.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isNotEmpty()
                    }
                    tap("Options")
                    tap("Open project…")
                    waitText("Photo working draft")
                    compose.onNodeWithText("Photo working draft", substring = false).performScrollTo().performClick()
                    waitText("Working draft needs its original")

                    fun choose(uri: Uri?) {
                        tap("Choose exact original")
                        compose.waitUntil(15_000) { pickers.originalReady }
                        compose.runOnIdle { pickers.deliverOriginal(uri) }
                    }
                    choose(null)
                    waitText("Choose exact original")
                    choose(wrong)
                    waitText("The file could not be verified as the exact original.", substring = true)
                    val refused = runBlocking { required(fixture.store.recover()) }
                    assertEquals(started, refused)
                    assertEquals(originalProject, ProjectStore.loadNamed(fixture.storage, projectName))
                    assertArrayEquals(changed, fixture.read(wrong))

                    choose(alias)
                    waitText("Original relinked. Working draft restored.")
                    val restored = awaitRegular(fixture.store) { it.uri == alias }
                    assertEquals(savedDraft.copy(uri = alias), restored)
                    assertEquals(originalProject, ProjectStore.loadNamed(fixture.storage, projectName))
                    val reopened = runBlocking { required(fixture.store.recover()) }
                    assertEquals(savedDraft.ownerId, reopened.active?.ref?.id)
                    assertEquals(other.ownerId, reopened.drafts.single().ref.id)
                    exposureValue("+1.00")
                    compose.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
                    exposureValue("+0.00")
                    assertArrayEquals(bytes, fixture.read(alias))
                    assertArrayEquals(sourcePng(8), fixture.read(outgoing))
                }
            }
        }
    }

    @Test fun ordinaryWorkingDraftRejectsChangedOriginalAndReattachesExactAlternate() {
        WorkspaceFixture(target).use { fixture ->
            val originalBytes = ordinaryDraftPng(red = 48)
            val changedBytes = ordinaryDraftPng(red = 208)
            val outgoingBytes = ordinaryDraftPng(red = 112)
            val sourceSize = ProPixelSize(5, 4)
            fun proof(bytes: ByteArray) = ProMaskSourceRef(
                NamedProjectIdentity.version(bytes), bytes.size.toLong(), sourceSize
            )
            val originalProof = proof(originalBytes)
            assertEquals(originalBytes.size, changedBytes.size)
            assertNotEquals(originalProof.sha256, proof(changedBytes).sha256)
            fun assertDecodes(bytes: ByteArray, red: Int) {
                val image = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                try {
                    assertEquals(sourceSize.width, image.width)
                    assertEquals(sourceSize.height, image.height)
                    assertEquals(Color.rgb(red, 64, 96), image.getPixel(2, 1))
                } finally { image.recycle() }
            }
            assertDecodes(originalBytes, 48)
            assertDecodes(changedBytes, 208)

            val original = fixture.createMedia("ordinary-draft-source", originalBytes)
            val alias = fixture.createMedia("ordinary-draft-alternate", originalBytes)
            val outgoing = fixture.createMedia("ordinary-draft-current", outgoingBytes)
            assertNotEquals(original, alias)
            assertArrayEquals(originalBytes, fixture.read(original))
            assertArrayEquals(originalBytes, fixture.read(alias))
            val projectName = "Ordinary working draft"
            val neutral = EditDocument()
            val edited = neutral.copy(grade = Grade(exposure = 1f))

            fun <T> required(result: NativeWorkResult<T>): T = when (result) {
                is NativeWorkResult.Ok -> result.value
                is NativeWorkResult.Failed -> error("Could not prepare ordinary working-draft fixture: ${result.reason}")
            }
            fun mount(scenario: ActivityScenario<MainActivity>, pickers: EditorPickers) {
                scenario.onActivity { activity ->
                    val isolatedContext = fixture.contextFor(activity)
                    activity.setContent {
                        CompositionLocalProvider(
                            LocalContext provides isolatedContext,
                            LocalActivityResultRegistryOwner provides pickers
                        ) {
                            MaterialTheme(colorScheme = darkColorScheme()) {
                                PhotoEditorScreen(recoverStandaloneRegular = true)
                            }
                        }
                    }
                }
            }
            fun catalog() = runBlocking { required(fixture.store.recover()) }
            val seedPickers = EditorPickers()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                mount(scenario, seedPickers)
                waitText("Choose Options → New Photo to begin.")
                openPhoto("New Photo", seedPickers, original)
                val opened = awaitRegular(fixture.store) {
                    it.uri == original && it.ordinaryOriginalProof == originalProof
                }
                assertNull(opened.precision)
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isNotEmpty()
                }

                tap("Options")
                tap("Save project")
                waitText("Save editable project")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(projectName)
                tap("Save")
                waitText("Project saved on your phone")
                val saved = requireNotNull(ProjectStore.loadNamed(fixture.storage, projectName))
                assertEquals(original, saved.content.image)
                assertEquals(neutral, saved.content.document)
                awaitRegular(fixture.store) {
                    it.ownerId == opened.ownerId && it.savedRef == saved.project && it.clean == neutral
                }

                compose.onNodeWithTag("photo-tools").performScrollToNode(hasText("Light", substring = false))
                tap("Light")
                awaitMountedExposure(opened.ownerId)
                compose.onNodeWithContentDescription("Adjust Exposure", substring = false)
                    .assertIsEnabled().performSemanticsAction(SemanticsActions.SetProgress) { set ->
                        assertTrue(set(1f))
                    }
                exposureValue("+1.00")
                val acknowledged = awaitRegular(fixture.store) {
                    it.ownerId == opened.ownerId && it.document == edited && it.viewport?.tool == "LIGHT"
                }
                assertEquals(originalProof, acknowledged.ordinaryOriginalProof)
                assertEquals(saved.project, acknowledged.savedRef)
                assertEquals(neutral, acknowledged.clean)
                assertEquals(EditHistory(undo = listOf(neutral)), acknowledged.history)
            }

            val priorNamed = requireNotNull(ProjectStore.loadNamed(fixture.storage, projectName))
            val beforePark = catalog()
            val retainedState = runBlocking {
                required(fixture.store.load(requireNotNull(beforePark.active).ref)).state
            }
            val retained = requireNotNull(retainedState.regular)
            assertEquals(original, retained.uri)
            assertEquals(originalProof, retained.ordinaryOriginalProof)
            assertEquals(edited, retained.document)
            assertEquals(EditHistory(undo = listOf(neutral)), retained.history)
            val other = NativeRegularState(
                ownerId = "ordinary-outgoing-owner", sourceId = "ordinary-outgoing-source",
                sourceRevision = 0, contentRevision = 0, uri = outgoing,
                document = neutral, entry = neutral, clean = neutral, reset = neutral,
                history = EditHistory(), savedRef = null
            )
            val started = runBlocking {
                val next = NativeWorkState(other.ownerId, NativeWorkMode.REGULAR, other, pro = null, link = null)
                val activeLease = required(fixture.store.prepare(next))
                try {
                    val draftLease = required(fixture.store.prepare(retainedState))
                    try {
                        required(fixture.store.acknowledge(beforePark.revision, activeLease, draftLease))
                    } finally {
                        fixture.store.release(draftLease)
                    }
                } finally {
                    fixture.store.release(activeLease)
                }
            }
            assertEquals(other.ownerId, started.active?.ref?.id)
            val draftRef = started.drafts.single().ref
            assertEquals(retained.ownerId, draftRef.id)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            val originalJournal = journal.read(ExportWorkspace.PHOTO)
            fixture.replaceOwnedMedia(original, changedBytes)
            assertArrayEquals(changedBytes, fixture.read(original))
            assertDecodes(fixture.read(original), 208)

            val pickers = EditorPickers(ordinaryOriginalMime = arrayOf("image/*", "application/octet-stream"))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                mount(scenario, pickers)
                assertEquals(other, awaitRegular(fixture.store) { it.ownerId == other.ownerId })
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isNotEmpty()
                }
                tap("Options")
                tap("Open project…")
                waitText("Photo working draft")
                compose.onNodeWithText("Photo working draft", substring = false).performScrollTo()
                    .assertIsEnabled().performClick()
                waitText("Working draft needs its original")

                val chooseExactOriginal = hasText("Choose exact original", substring = false) and isEnabled()
                fun awaitChoose() {
                    compose.waitUntil(15_000) {
                        compose.onAllNodes(chooseExactOriginal).fetchSemanticsNodes().size == 1
                    }
                }
                fun choose(uri: Uri?) {
                    awaitChoose()
                    compose.onNode(chooseExactOriginal).assertIsDisplayed().performClick()
                    compose.waitUntil(15_000) { pickers.originalReady }
                    compose.runOnIdle { pickers.deliverOriginal(uri) }
                }
                fun assertPreserved() {
                    assertEquals(started, catalog())
                    assertEquals(retainedState, runBlocking { required(fixture.store.load(draftRef)).state })
                    assertEquals(originalJournal, journal.read(ExportWorkspace.PHOTO))
                    assertEquals(priorNamed, ProjectStore.loadNamed(fixture.storage, projectName))
                    assertArrayEquals(outgoingBytes, fixture.read(outgoing))
                    assertArrayEquals(changedBytes, fixture.read(original))
                }

                choose(null)
                awaitChoose()
                assertPreserved()
                choose(original)
                waitText("The file could not be verified as the exact original.", substring = true)
                awaitChoose()
                assertPreserved()

                choose(alias)
                waitText("Original relinked. Working draft restored.")
                val restored = awaitRegular(fixture.store) { it.ownerId == retained.ownerId && it.uri == alias }
                assertEquals(retained.copy(uri = alias), restored)
                awaitMountedExposure(retained.ownerId)
                exposureValue("+1.00")
                compose.onNodeWithContentDescription("Undo").assertIsEnabled()
                val reopened = catalog()
                assertEquals(retained.ownerId, reopened.active?.ref?.id)
                val preservedCurrent = reopened.drafts.single().ref
                assertEquals(other.ownerId, preservedCurrent.id)
                assertEquals(other, runBlocking { required(fixture.store.load(preservedCurrent)).state.regular })
                assertEquals(priorNamed, ProjectStore.loadNamed(fixture.storage, projectName))
                assertEquals(originalJournal, journal.read(ExportWorkspace.PHOTO))
                assertArrayEquals(originalBytes, fixture.read(alias))
                assertArrayEquals(changedBytes, fixture.read(original))
                assertArrayEquals(outgoingBytes, fixture.read(outgoing))
            }

            fixture.remove(original)
            fixture.remove(alias)
            fixture.remove(outgoing)
        }
    }

    @Test fun opticalCorrectionSurvivesNativeUndoNamedReopenAndSixteenBitExport() {
        WorkspaceFixture(target).use { fixture ->
            val original = sourcePng(16)
            val ordinary = fixture.createMedia("ordinary", sourcePng(8))
            val source = fixture.createMedia("lens-source", original)
            val destination = fixture.createMedia("lens-output", SENTINEL)
            val pickers = EditorPickers()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        CompositionLocalProvider(
                            LocalContext provides fixture.contextFor(activity),
                            LocalActivityResultRegistryOwner provides pickers
                        ) {
                            MaterialTheme(colorScheme = darkColorScheme()) {
                                PhotoEditorScreen(recoverStandaloneRegular = true)
                            }
                        }
                    }
                }

                openPhoto("Open 16-bit PNG…", pickers, source)
                exposureValue("+0.00")
                compose.onNodeWithText("Vignette", substring = false).performScrollTo().performClick()
                compose.onNodeWithContentDescription("Adjust Vignette", substring = false)
                    .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(1f)) }
                val corrected = awaitRegular(fixture.store) { it.document.precisionLens.edgeLight == 1f }
                assertEquals(0f, corrected.document.grade.exposure, 0f)
                assertEquals(listOf(EditDocument()), corrected.history.undo)
                compose.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
                awaitRegular(fixture.store) { it.document.precisionLens.isNeutral && it.history.redo.isNotEmpty() }
                compose.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
                awaitRegular(fixture.store) { it.document == corrected.document }

                val project = "Lens correction fixture"
                tap("Options")
                tap("Save project")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(project)
                tap("Save")
                waitText("Project saved on your phone")
                val saved = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
                assertEquals(corrected.document, saved.content.document)
                openPhoto("New Photo", pickers, ordinary)
                awaitRegular(fixture.store) { it.uri == ordinary }
                tap("Options")
                tap("Open project…")
                compose.onNodeWithText(project, substring = false).performScrollTo().performClick()
                tap("Open project")
                val reopened = awaitRegular(fixture.store) { it.savedRef == saved.project && it.uri == source }
                assertEquals(corrected.precision, reopened.precision)
                assertEquals(corrected.document, reopened.document)
                assertNotEquals(corrected.ownerId, reopened.ownerId)

                tap("Options")
                tap("Export image…")
                compose.waitUntil(15_000) { pickers.destinationReady }
                assertArrayEquals(SENTINEL, fixture.read(destination))
                compose.runOnIdle { pickers.deliverDestination(destination) }
                waitText("Saved 3 × 1 · 16-bit PNG", substring = true)
                // The green reference is unchanged at the centre. The final pixel's
                // linear light is divided by 1 + .25 × (2 / 3)², then encoded as sRGB16.
                assertPrecisionOutput(fixture.read(destination), intArrayOf(
                    0, 0, 0, 0, 32_769, 1, 2_047, 32_769, 31_208, 1_843, 62_565, 65_535
                ), intent = 0)
                assertNull(PendingExportJournal(fixture.storage.filesDir).read(ExportWorkspace.PHOTO))
                assertArrayEquals(original, fixture.read(source))
            }
        }
    }

    @Test fun highBitDetailStaysEditableAndExportsKnownAlphaWeightedSixteenBitPixels() {
        WorkspaceFixture(target).use { fixture ->
            val original = sourcePng(16)
            val ordinary = fixture.createMedia("ordinary", sourcePng(8))
            val source = fixture.createMedia("detail-source", original)
            val destination = fixture.createMedia("detail-output", SENTINEL)
            val pickers = EditorPickers()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        CompositionLocalProvider(
                            LocalContext provides fixture.contextFor(activity),
                            LocalActivityResultRegistryOwner provides pickers
                        ) {
                            MaterialTheme(colorScheme = darkColorScheme()) {
                                PhotoEditorScreen(recoverStandaloneRegular = true)
                            }
                        }
                    }
                }

                openPhoto("Open 16-bit PNG…", pickers, source)
                exposureValue("+0.00")
                compose.onNodeWithText("Sharpen", substring = false).performScrollTo().performClick()
                compose.onNodeWithContentDescription("Adjust Sharpen", substring = false)
                    .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(1f)) }
                val detailed = awaitRegular(fixture.store) { it.document.precisionDetail.sharpen == 1f }
                assertEquals(listOf(EditDocument()), detailed.history.undo)
                compose.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
                awaitRegular(fixture.store) { it.document.precisionDetail.isNeutral && it.history.redo.isNotEmpty() }
                compose.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
                awaitRegular(fixture.store) { it.document == detailed.document }

                val project = "Detail processing fixture"
                tap("Options")
                tap("Save project")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(project)
                tap("Save")
                waitText("Project saved on your phone")
                val saved = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
                assertEquals(detailed.document, saved.content.document)
                openPhoto("New Photo", pickers, ordinary)
                awaitRegular(fixture.store) { it.uri == ordinary }
                tap("Options")
                tap("Open project…")
                compose.onNodeWithText(project, substring = false).performScrollTo().performClick()
                tap("Open project")
                val reopened = awaitRegular(fixture.store) { it.savedRef == saved.project && it.uri == source }
                assertEquals(detailed.precision, reopened.precision)
                assertEquals(detailed.document, reopened.document)
                assertNotEquals(detailed.ownerId, reopened.ownerId)

                tap("Options")
                waitText("Export image…")
                compose.onNodeWithText("Export image…", substring = false)
                    .performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
                compose.waitUntil(15_000) { pickers.destinationReady }
                val journal = PendingExportJournal(fixture.storage.filesDir)
                val frozen = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                assertEquals(detailed.document, requireNotNull(PhotoExportRequest.decode(frozen)).edits)
                assertArrayEquals(SENTINEL, fixture.read(destination))
                compose.runOnIdle { pickers.deliverDestination(destination) }
                waitText("Saved 3 × 1 · 16-bit PNG", substring = true)
                // The transparent first pixel contributes no luminance. The two
                // remaining neighbours contribute with .72 times straight alpha.
                assertPrecisionOutput(fixture.read(destination), intArrayOf(
                    32_768, 0, 65_535, 0, 30_758, 0, 0, 32_769, 33_586, 8_117, 65_535, 65_535
                ), intent = 0)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                assertArrayEquals(original, fixture.read(source))
            }
        }
    }

    @Test fun nativeTextureKeepsSignedMidFrequencyAndAlphaThroughNamedReopen() {
        val original = texturePatchPng16()
        val identity = RegularPrecisionSource.Identity(sha256(original), original.size.toLong(), 5, 5)
        val neutral = EditDocument()
        val positive = neutral.copy(precisionDetail = RegularDetailEdits(texture = 1f))
        val negative = neutral.copy(precisionDetail = RegularDetailEdits(texture = -1f))
        val project = "Native Texture"
        RegularDngWorkspace(target).use { fixture ->
            val source = fixture.png("texture-source", original)
            val ordinary = fixture.png("texture-ordinary", sourcePng(8))
            val enhanced = fixture.png("texture-enhanced", SENTINEL)
            val neutralOutput = fixture.png("texture-reset", SENTINEL)
            val softened = fixture.png("texture-softened", SENTINEL)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            fixture.withEditor(compose) { editor ->
                editor.openPrecisionPng(source, scrollToCommand = true)
                val mounted = editor.awaitRegular { it.uri == source && it.precision == identity }
                assertEquals(RegularPrecisionFormat.PNG16, mounted.precisionFormat)
                assertEquals(neutral, mounted.document)
                editor.exposureValue("+0.00")

                val texture = compose.onNode(hasText("Texture", substring = false) and
                    hasAnyAncestor(hasTestTag("regular-develop-tools")))
                texture.performScrollTo().assertIsDisplayed().assertIsEnabled()
                    .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
                    .performClick().assertIsSelected()
                val slider = compose.onNodeWithContentDescription("Adjust Texture", substring = false)
                fun textureValue(value: String) {
                    editor.waitText(value, substring = false)
                    compose.onNodeWithText(value, substring = false).assertIsDisplayed()
                    slider.assertIsDisplayed().assertIsEnabled().assertContentDescriptionEquals("Adjust Texture")
                }

                fun adjust(amount: Float, document: EditDocument): NativeRegularState {
                    slider.assertIsDisplayed().assertIsEnabled()
                        .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(amount)) }
                    return editor.awaitRegular { it.ownerId == mounted.ownerId && it.document == document }
                }

                fun export(destination: Uri, state: NativeRegularState, center: Int) {
                    editor.sendExport(destination) {
                        assertArrayEquals(SENTINEL, fixture.read(destination))
                        val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                        val recipe = requireNotNull(PhotoExportRequest.decode(pending))
                        assertEquals(state.ownerId, pending.nativeOwnerId)
                        assertEquals(identity, recipe.precision)
                        assertEquals(RegularPrecisionFormat.PNG16, recipe.precisionFormat)
                        assertEquals(state.document, recipe.edits)
                    }
                    editor.waitText("Saved 5 × 5 · 16-bit PNG", substring = true)
                    val pixels = readPrecisionOutput(fixture.read(destination), intent = 0, width = 5, height = 5)
                    for (channel in 0..2) {
                        assertEquals("center RGB channel $channel", center.toDouble(),
                            pixels[48 + channel].toDouble(), if (center == 49_152) 0.0 else 1.0)
                    }
                    for (y in 0..4) for (x in 0..4) {
                        val expectedAlpha = when {
                            x == 1 && y == 1 -> 0
                            x == 2 && y == 2 -> 32_769
                            else -> 65_535
                        }
                        assertEquals("straight alpha at $x,$y", expectedAlpha, pixels[(y * 5 + x) * 4 + 3])
                    }
                    assertNull(journal.read(ExportWorkspace.PHOTO))
                    assertArrayEquals(original, fixture.read(source))
                }

                val raised = adjust(1f, positive)
                assertEquals(listOf(neutral), raised.history.undo)
                textureValue("+1.00")
                export(enhanced, raised, 56_185)

                val lowered = adjust(-1f, negative)
                assertEquals(listOf(neutral, positive), lowered.history.undo)
                textureValue("-1.00")
                compose.onNode(hasText("Reset", substring = false) and hasClickAction())
                    .assertIsDisplayed().assertIsEnabled().performClick()
                val reset = editor.awaitRegular { it.ownerId == mounted.ownerId && it.document == neutral }
                assertTrue(reset.document.precisionDetail.isNeutral)
                assertEquals(listOf(neutral, positive, negative), reset.history.undo)
                textureValue("+0.00")
                export(neutralOutput, reset, 49_152)

                editor.undo()
                editor.awaitRegular { it.ownerId == mounted.ownerId && it.document == negative }
                editor.redo()
                editor.awaitRegular { it.ownerId == mounted.ownerId && it.document == neutral }
                editor.undo()
                val toSave = editor.awaitRegular { it.ownerId == mounted.ownerId && it.document == negative }
                editor.saveProject(project, scrollToCommand = true)
                val saved = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
                assertEquals(project, saved.project.name)
                assertEquals(source, saved.content.image)
                assertEquals(negative, saved.content.document)
                val savedWorking = editor.awaitRegular {
                    it.ownerId == toSave.ownerId && it.savedRef == saved.project && it.clean == negative
                }

                editor.openOrdinary(ordinary, scrollToCommand = true)
                val other = editor.awaitRegular { it.uri == ordinary && it.precision == null }
                editor.openProject(saved.project.name, scrollToCommand = true)
                val reopened = editor.awaitRegular {
                    it.ownerId != savedWorking.ownerId && it.ownerId != other.ownerId &&
                        it.savedRef == saved.project && it.uri == source && it.precision == identity
                }
                assertEquals(negative, reopened.document)
                assertEquals(negative, reopened.clean)
                assertEquals(savedWorking.history, reopened.history)
                export(softened, reopened, 40_474)
                editor.assertLaunchCounts(dng = 0, ordinary = 2, destination = 3)
            }
        }
    }

    @Test fun uprightKeepsTheVerifiedSourceAndExportsTheReopenedProjectiveGrid() {
        verifyPerspectiveGrid(horizontal = false)
    }

    @Test fun horizontalUprightKeepsTheVerifiedSourceAndExportsTheTransposedGrid() {
        verifyPerspectiveGrid(horizontal = true)
    }

    private fun verifyPerspectiveGrid(horizontal: Boolean) {
        WorkspaceFixture(target).use { fixture ->
            val original = perspectiveGridPng(horizontal)
            val source = fixture.createMedia("upright-source", original)
            val destination = fixture.createMedia("upright-output", SENTINEL)
            val digest = RegularPrecisionSource.Identity(sha256(original), original.size.toLong(), 5, 5)
            val perspective = if (horizontal) RegularPerspectiveEdits(horizontal = 1f)
                else RegularPerspectiveEdits(vertical = 1f)
            val recipe = EditDocument(precisionPerspective = perspective)
            val tool = if (horizontal) "Horizontal Upright" else "Upright"
            val adjustment = if (horizontal) "Adjust Horizontal perspective" else "Adjust Vertical perspective"
            val name = "Perspective grid"
            lateinit var savedState: NativeRegularState
            withPerspectiveEditor(fixture) { pickers ->
                openPhoto("Open 16-bit PNG…", pickers, source)
                val entry = awaitRegular(fixture.store) { it.uri == source && it.precision == digest }
                exposureValue("+0.00")
                compose.onNodeWithText(tool, substring = false).performScrollTo().assertIsDisplayed().performClick()
                compose.onNodeWithContentDescription(adjustment, substring = false)
                    .assertIsDisplayed().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(1f)) }
                val corrected = awaitRegular(fixture.store) { it.ownerId == entry.ownerId && it.document == recipe }
                assertEquals(entry.document, corrected.history.undo.last())
                assertEquals(digest, corrected.precision)
                compose.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
                awaitRegular(fixture.store) { it.ownerId == entry.ownerId && it.document == entry.document }
                compose.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
                awaitRegular(fixture.store) { it.ownerId == entry.ownerId && it.document == recipe }

                tap("Options")
                tap("Save project")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(name)
                tap("Save")
                waitText("Project saved on your phone")
                val project = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                assertEquals(recipe, project.content.document)
                savedState = awaitRegular(fixture.store) {
                    it.ownerId == entry.ownerId && it.uri == source && it.savedRef == project.project &&
                        it.precision == digest && it.document == recipe && it.clean == recipe
                }
            }
            withPerspectiveEditor(fixture) { pickers ->
                val restored = awaitRegular(fixture.store) {
                    it.ownerId == savedState.ownerId && it.uri == source && it.savedRef == savedState.savedRef &&
                        it.precision == digest && it.document == recipe && it.clean == recipe
                }
                exposureValue("+0.00")
                tap("Options")
                tap("Open project…")
                compose.onNodeWithText(name, substring = false).performScrollTo().performClick()
                tap("Open project")
                val reopened = awaitRegular(fixture.store) {
                    it.ownerId != restored.ownerId && it.uri == source && it.savedRef == savedState.savedRef &&
                        it.precision == digest && it.document == recipe && it.clean == recipe
                }
                awaitMountedExposure(reopened.ownerId)
                exposureValue("+0.00")
                val exposure = hasContentDescription("Adjust Exposure", substring = false)
                val adjustedRecipe = recipe.copy(grade = recipe.grade.copy(exposure = 0.25f))
                compose.onNode(exposure).assertIsDisplayed().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(0.25f)) }
                val adjusted = awaitRegular(fixture.store) {
                    it.ownerId == reopened.ownerId && it.uri == source && it.savedRef == savedState.savedRef &&
                        it.precision == digest && it.document == adjustedRecipe && it.clean == recipe
                }
                assertEquals(recipe, adjusted.history.undo.last())
                exposureValue("+0.25")
                expectPerspectiveComparisonPixel(horizontal, exposure = .25)
                compose.onNodeWithText("Before", substring = false).assertIsEnabled()
                    .performTouchInput { click(center) }
                compose.onNodeWithText("Edited", substring = false).assertIsDisplayed()
                expectPerspectiveComparisonPixel(horizontal, exposure = 0.0)
                compose.onNodeWithText("Edited", substring = false).assertIsEnabled()
                    .performTouchInput { click(center) }
                expectPerspectiveComparisonPixel(horizontal, exposure = .25)
                val compared = awaitRegular(fixture.store) { it.ownerId == adjusted.ownerId }
                assertEquals(adjusted.document, compared.document)
                assertEquals(adjusted.history, compared.history)
                assertEquals(adjusted.contentRevision, compared.contentRevision)
                assertEquals(adjusted.precision, compared.precision)
                compose.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
                awaitRegular(fixture.store) {
                    it.ownerId == reopened.ownerId && it.uri == source && it.savedRef == savedState.savedRef &&
                        it.precision == digest && it.document == recipe && it.clean == recipe
                }
                exposureValue("+0.00")

                tap("Options")
                tap("Export image…")
                compose.waitUntil(15_000) { pickers.destinationReady }
                val journal = PendingExportJournal(fixture.storage.filesDir)
                val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                val request = requireNotNull(PhotoExportRequest.decode(pending))
                assertEquals(recipe, request.edits)
                assertEquals(digest, request.precision)
                val pendingImage = requireNotNull(PendingImageRecipe.decode(pending.recipe))
                val neutralPerspective = JSONObject(pendingImage.payload).put("perspective", "0")
                assertNull(PhotoExportRequest.decode(pending.copy(
                    recipe = pendingImage.copy(payload = neutralPerspective.toString()).encode()
                )))
                assertArrayEquals(SENTINEL, fixture.read(destination))
                compose.runOnIdle { pickers.deliverDestination(destination) }
                waitText("Saved 5 × 5 · 16-bit PNG", substring = true)
                // For vertical correction the first output row draws half a source row.
                // The last two rows mix adjacent columns in linear light.
                // Horizontal correction transposes that independent oracle and input.
                val vertical = intArrayOf(
                    65_535, 0, 32_769, 16_384, 65_535, 0, 32_769, 32_768, 0, 65_535, 32_769, 32_768,
                    0, 0, 32_769, 32_768, 0, 0, 32_769, 16_384,
                    65_535, 0, 32_769, 50_972, 65_535, 0, 32_769, 65_535, 0, 65_535, 32_769, 65_535,
                    0, 0, 32_769, 65_535, 0, 0, 32_769, 50_972,
                    65_535, 0, 32_769, 65_535, 65_535, 0, 32_769, 65_535, 0, 65_535, 32_769, 65_535,
                    0, 0, 32_769, 65_535, 0, 0, 32_769, 65_535,
                    65_535, 0, 32_769, 65_535, 62_843, 21_853, 32_769, 65_535, 0, 65_535, 32_769, 65_535,
                    0, 21_853, 32_769, 65_535, 0, 0, 32_769, 65_535,
                    65_535, 0, 32_769, 65_535, 60_477, 29_167, 32_769, 65_535, 0, 65_535, 32_769, 65_535,
                    0, 29_167, 32_769, 65_535, 0, 0, 32_769, 65_535
                )
                val expected = if (!horizontal) vertical else IntArray(vertical.size) { i ->
                    val pixel = i / 4
                    vertical[(pixel % 5 * 5 + pixel / 5) * 4 + i % 4]
                }
                assertPrecisionOutput(fixture.read(destination), expected, intent = 0, width = 5, height = 5)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                assertArrayEquals(original, fixture.read(source))
            }
        }
    }

    private fun expectPerspectiveComparisonPixel(horizontal: Boolean, exposure: Double) {
        // The tilted grid mixes green into this originally red-only column. Its blue is constant.
        fun expectedCode(originalCode: Int): Int {
            val encoded = originalCode / 65_535.0
            val developed = ((encoded + .055) / 1.055).pow(2.4) * 2.0.pow(exposure)
            return ((1.055 * developed.pow(1.0 / 2.4) - .055) * 255).roundToInt()
        }
        val green = expectedCode(29_167)
        val blue = expectedCode(32_769)
        val position = if (horizontal) 4 to 1 else 1 to 4
        awaitGridPixels(listOf(position), "aligned green $green and blue $blue at EV $exposure",
            hideChrome = !horizontal) { pixels ->
            val sample = pixels.single()
            abs(Color.green(sample) - green) <= 3 && abs(Color.blue(sample) - blue) <= 3
        }
    }

    private fun awaitGridPixels(
        cells: List<Pair<Int, Int>>,
        expected: String,
        hideChrome: Boolean = true,
        matches: (List<Int>) -> Boolean
    ): List<Int> {
        val canvas = compose.onNodeWithContentDescription("Photo editing canvas. Tap to hide or show tools.")
        var actual = emptyList<Int>()
        // Capture the photo without overlapping Develop chrome at the bottom sample.
        if (hideChrome) canvas.performSemanticsAction(SemanticsActions.OnClick) { it() }
        try {
            compose.waitUntil(15_000) {
                val node = canvas.fetchSemanticsNode()
                val side = minOf(node.size.width, node.size.height).toFloat()
                val clip = node.boundsInRoot
                val left = node.positionInRoot.x + (node.size.width - side) / 2f - clip.left
                val top = node.positionInRoot.y + (node.size.height - side) / 2f - clip.top
                val coordinates = cells.map { (column, row) ->
                    (left + side * (column + .5f) / 5f).roundToInt() to
                        (top + side * (row + .5f) / 5f).roundToInt()
                }
                val capture = canvas.captureToImage()
                if (coordinates.any { (x, y) -> x !in 0 until capture.width || y !in 0 until capture.height }) {
                    return@waitUntil false
                }
                val pixels = capture.toPixelMap()
                actual = coordinates.map { (x, y) -> pixels[x, y].toArgb() }
                matches(actual)
            }
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError("Expected $expected, sampled ${actual.map { Integer.toHexString(it) }}", timeout)
        } finally {
            if (hideChrome) canvas.performSemanticsAction(SemanticsActions.OnClick) { it() }
        }
        return actual
    }

    private fun withPerspectiveEditor(fixture: WorkspaceFixture, test: (EditorPickers) -> Unit) {
        val pickers = EditorPickers()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    CompositionLocalProvider(
                        LocalContext provides fixture.contextFor(activity),
                        LocalActivityResultRegistryOwner provides pickers
                    ) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            PhotoEditorScreen(recoverStandaloneRegular = true)
                        }
                    }
                }
            }
            test(pickers)
        }
    }

    @Test fun outputProofChangesOnlyTheScreenAndKeepsTheNativeExportRecipe() {
        WorkspaceFixture(target).use { fixture ->
            val original = sourcePng(16)
            val source = fixture.createMedia("proof-source", original)
            val destination = fixture.createMedia("proof-output", SENTINEL)
            val pickers = EditorPickers()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        CompositionLocalProvider(
                            LocalContext provides fixture.contextFor(activity),
                            LocalActivityResultRegistryOwner provides pickers
                        ) {
                            MaterialTheme(colorScheme = darkColorScheme()) {
                                PhotoEditorScreen(recoverStandaloneRegular = true)
                            }
                        }
                    }
                }

                openPhoto("Open 16-bit PNG…", pickers, source)
                val identity = RegularPrecisionSource.Identity(sha256(original), original.size.toLong(), 3, 1)
                val baseline = awaitRegular(fixture.store) {
                    it.uri == source && it.precision == identity && it.document == EditDocument()
                }
                awaitMountedExposure(baseline.ownerId)
                exposureValue("+0.00")
                fun proofChoice(label: String) {
                    compose.onNodeWithText(label, substring = false).performScrollTo()
                        .assertIsDisplayed().performClick()
                }
                proofChoice("Proof")
                proofChoice("Display P3")
                waitText("Output proof · Display P3")
                proofChoice("Mark clipping")
                waitText("Output proof · Display P3")
                proofChoice("sRGB")
                waitText("Output proof · sRGB")
                assertEquals(baseline, awaitRegular(fixture.store) { it.uri == source })

                tap("Options")
                tap("Export image…")
                compose.waitUntil(15_000) { pickers.destinationReady }
                val journal = PendingExportJournal(fixture.storage.filesDir)
                val request = requireNotNull(PhotoExportRequest.decode(requireNotNull(journal.read(ExportWorkspace.PHOTO))))
                assertEquals(EditDocument(), request.edits)
                assertNull(request.tiffColorSpace)
                compose.runOnIdle { pickers.deliverDestination(destination) }
                waitText("Saved 3 × 1 · 16-bit PNG", substring = true)
                assertPrecisionOutput(fixture.read(destination), intArrayOf(
                    32_768, 0, 65_535, 0, 32_769, 1, 2_047, 32_769, 32_770, 2_048, 65_535, 65_535
                ))
                proofChoice("Off")
                compose.onNodeWithTag("regular-output-proof-state").assertDoesNotExist()
                assertEquals(baseline, awaitRegular(fixture.store) { it.uri == source })
                assertArrayEquals(original, fixture.read(source))
            }
        }
    }

    @Test fun calibratedLensUsesTheVerifiedPhotoLatticeAndSurvivesNamedReopenAndExport() {
        WorkspaceFixture(target).use { fixture ->
            val photo = perspectiveGridPng(horizontal = false, alpha = 32_769)
            val source = fixture.createMedia("calibrated-lens-source", photo)
            val photoIdentity = RegularPrecisionSource.Identity(sha256(photo), photo.size.toLong(), 5, 5)
            val profileBytes = pinholeCalibration()
            val profile = fixture.createCalibration(profileBytes)
            val wrongSize = fixture.createCalibration(pinholeCalibration(width = 6))
            val fisheye = fixture.createCalibration(pinholeCalibration(fisheye = 1))
            // At the farthest corner, the normalized radius squared is 2, so 3 × 2 × .15 = .9.
            // The profile passes the warp limit with no remaining radial correction for the two controls.
            val limitedProfileBytes = pinholeCalibration(
                cameraMatrix = "2.5, 0, 2, 0, 2.5, 2, 0, 0, 1",
                coefficients = "0.15, 0, 0, 0, 0"
            )
            val limitedProfile = fixture.createCalibration(limitedProfileBytes)
            val destination = fixture.createMedia("calibrated-lens-output", SENTINEL)
            val vignetteDestination = fixture.createMedia("calibrated-vignette-output", SENTINEL)
            val project = "Calibrated lens fixture"
            val vignetteProject = "Calibrated vignette"
            lateinit var corrected: EditDocument
            val lightViewport = NativeRegularViewport(tool = "LOOKS", zoom = 1f, panX = 0f, panY = 0f,
                precisionControl = DevelopControl.LIGHT)
            val rejection = "Could not open calibration. Use a supported pinhole OpenCV JSON calibration " +
                "for the developed 5 × 5 pixel grid."
            val fringeUnavailable = "This profile has no remaining safe fringe adjustment."
            val distortionUnavailable = "This profile has no remaining safe distortion adjustment."

            fun calibrationText(label: String): SemanticsNodeInteraction {
                waitText(label)
                val node = compose.onNodeWithText(label, substring = false)
                if (!node.isDisplayed()) node.performScrollTo()
                return node.assertIsDisplayed()
            }

            withPerspectiveEditor(fixture) { pickers ->
                openPhoto("Open 16-bit PNG…", pickers, source)
                exposureValue("+0.00")
                val opened = awaitRegular(fixture.store) { it.uri == source && it.precision == photoIdentity }
                developChoice("Vignette")
                compose.onNode(hasText("Vignette", substring = false) and
                    hasAnyAncestor(hasTestTag("regular-develop-tools"))).assertIsSelected()
                compose.onNodeWithContentDescription("Adjust Vignette", substring = false)
                    .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(.5f)) }
                val manualEdits = opened.document.copy(
                    precisionLens = opened.document.precisionLens.copy(edgeLight = .5f)
                )
                // The Vignette viewport can publish after its edit. Compare the full settled state.
                val manual = awaitRegular(fixture.store) {
                    it.ownerId == opened.ownerId && it.document == manualEdits && it.viewport == lightViewport
                }

                developChoice("Lens calibration")
                calibrationText("Pinhole OpenCV JSON must match the developed 5 × 5 pixel grid.")
                chooseCalibration(pickers, null)
                assertEquals(manual, awaitRegular(fixture.store) { it.ownerId == opened.ownerId })
                chooseCalibration(pickers, wrongSize)
                calibrationText(rejection)
                compose.onNodeWithText("Apply calibration", substring = false).assertDoesNotExist()
                assertEquals(manual, awaitRegular(fixture.store) { it.ownerId == opened.ownerId })
                chooseCalibration(pickers, fisheye)
                calibrationText(rejection)
                assertEquals(manual, awaitRegular(fixture.store) { it.ownerId == opened.ownerId })

                chooseCalibration(pickers, profile)
                waitText("Apply lens calibration?")
                val applyCalibration = compose.onNode(
                    hasText("Apply calibration", substring = false) and hasAnyAncestor(isDialog())
                )
                val cancelCalibration = compose.onNode(
                    hasText("Cancel", substring = false) and hasAnyAncestor(isDialog())
                )
                val retiredApply = requireNotNull(applyCalibration.assertIsDisplayed().assertIsEnabled()
                    .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                val retiredCancel = requireNotNull(cancelCalibration.assertIsDisplayed().assertIsEnabled()
                    .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                cancelCalibration.performTouchInput { click() }
                compose.onNodeWithText("Apply lens calibration?", substring = false).assertDoesNotExist()
                compose.runOnIdle { retiredApply() }
                compose.onNodeWithTag("regular-lens-calibration-active").assertDoesNotExist()
                assertEquals(manual, awaitRegular(fixture.store) { it.ownerId == opened.ownerId })

                chooseCalibration(pickers, profile)
                waitText("Apply lens calibration?")
                compose.runOnIdle { retiredApply() }
                applyCalibration.assertIsDisplayed().assertIsEnabled()
                compose.onNodeWithTag("regular-lens-calibration-active").assertDoesNotExist()
                compose.runOnIdle { retiredCancel() }
                applyCalibration.assertIsDisplayed().assertIsEnabled()
                assertEquals(manual, awaitRegular(fixture.store) { it.ownerId == opened.ownerId })
                applyCalibration.performTouchInput { click() }
                waitText("Calibration active · 5 × 5")
                calibrationText("Use Red/Blue fringe with calibration").assertIsEnabled()
                calibrationText("Use Distortion with calibration").assertIsEnabled()
                compose.onNodeWithText(fringeUnavailable, substring = false).assertDoesNotExist()
                compose.onNodeWithText(distortionUnavailable, substring = false).assertDoesNotExist()
                val edited = awaitRegular(fixture.store) {
                    it.ownerId == opened.ownerId && it.document.precisionLens.calibrationProfile != null &&
                        it.viewport == lightViewport
                }
                val applied = requireNotNull(edited.document.precisionLens.calibrationProfile)
                assertEquals(sha256(profileBytes), applied.sha256)
                assertEquals(5, applied.width)
                assertEquals(5, applied.height)
                assertEquals(6.0, applied.focalX, 0.0)
                assertEquals(1.5, applied.centerY, 0.0)
                corrected = edited.document
                assertFalse(corrected.precisionLens.useVignetteWithCalibration)
                assertEquals(opened.ownerId, edited.ownerId)
                assertEquals(photoIdentity, edited.precision)
                assertEquals(manual.document, corrected.copy(
                    precisionLens = corrected.precisionLens.copy(calibrationProfile = null)))
                assertEquals(manual.history.undo + manual.document, edited.history.undo)
                assertThrows(IllegalArgumentException::class.java) { edited.copy(precision = null) }
                assertThrows(IllegalArgumentException::class.java) {
                    manual.copy(precision = null, history = manual.history.copy(redo = listOf(corrected)))
                }

                compose.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
                awaitRegular(fixture.store) { it.document == manual.document }
                compose.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
                waitText("Calibration active · 5 × 5")
                awaitRegular(fixture.store) { it.document == corrected }

                tap("Options")
                tap("Save project")
                waitText("Save editable project")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(project)
                tap("Save")
                waitText("Project saved on your phone")
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
                assertEquals(source, named.content.image)
                assertEquals(corrected, named.content.document)
                val manifest = requireNotNull(named.content.linkedWork)
                val savedState = runBlocking {
                    when (val loaded = fixture.store.loadNamed(manifest, named.project)) {
                        is NativeWorkResult.Ok -> requireNotNull(loaded.value.regular)
                        is NativeWorkResult.Failed -> error("Calibrated lens recipe did not reopen: " + loaded.reason)
                    }
                }
                assertEquals(photoIdentity, savedState.precision)
                assertEquals(edited.history.undo, savedState.history.undo)
                assertEquals(lightViewport, savedState.viewport)
                awaitRegular(fixture.store) {
                    it.savedRef == named.project && it.document == corrected && it.viewport == lightViewport
                }
            }

            withPerspectiveEditor(fixture) { pickers ->
                val recovered = awaitRegular(fixture.store) {
                    it.document == corrected && it.savedRef != null && it.viewport == lightViewport
                }
                val restoredVignette = compose.onNodeWithContentDescription("Adjust Vignette", substring = false)
                compose.waitUntil(15_000) { restoredVignette.isDisplayed() }
                restoredVignette.assertIsNotEnabled()
                tap("Options")
                tap("Open project…")
                compose.onNodeWithText(project, substring = false).performScrollTo().assertIsDisplayed().performClick()
                tap("Open project")
                val namedWithLight = awaitRegular(fixture.store) {
                    it.ownerId != recovered.ownerId && it.document == corrected && it.viewport == lightViewport
                }
                assertEquals(photoIdentity, namedWithLight.precision)
                assertEquals(recovered.savedRef, namedWithLight.savedRef)

                val opticalCells = listOf(0 to 4, 1 to 4)
                val neutralOptical = awaitGridPixels(opticalCells, "lens-corrected green mixing") { pixels ->
                    Color.green(pixels[1]) - Color.green(pixels[0]) >= 10
                }.last()
                compose.onNodeWithText("Exposure", substring = false).performScrollTo()
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                awaitMountedExposure(namedWithLight.ownerId)
                exposureValue("+0.00")
                var reopened = awaitRegular(fixture.store) { it.ownerId == namedWithLight.ownerId && it.viewport == null }
                assertEquals(namedWithLight.copy(viewport = null), reopened)
                compose.onNodeWithContentDescription("Adjust Exposure", substring = false)
                    .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(.25f)) }
                val brighter = corrected.copy(grade = corrected.grade.copy(exposure = .25f))
                val exposed = awaitRegular(fixture.store) {
                    it.ownerId == reopened.ownerId && it.document == brighter && it.viewport == null
                }
                awaitGridPixels(opticalCells, "brighter lens-corrected sample") { pixels ->
                    Color.blue(pixels[1]) - Color.blue(neutralOptical) >= 3
                }
                compose.onNodeWithText("Before", substring = false).assertIsEnabled().performTouchInput { click(center) }
                awaitGridPixels(opticalCells, "neutral lens-corrected sample at the same coordinate") { pixels ->
                    abs(Color.green(pixels[1]) - Color.green(neutralOptical)) <= 2 &&
                        abs(Color.blue(pixels[1]) - Color.blue(neutralOptical)) <= 2
                }
                compose.onNodeWithText("Edited", substring = false).assertIsEnabled().performTouchInput { click(center) }
                assertEquals(exposed, awaitRegular(fixture.store) { it.ownerId == exposed.ownerId })
                compose.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
                val restoredGeometry = awaitRegular(fixture.store) {
                    it.ownerId == reopened.ownerId && it.document == corrected && it.viewport == null
                }
                assertEquals(reopened.history.undo, restoredGeometry.history.undo)
                assertEquals(listOf(brighter), restoredGeometry.history.redo)
                reopened = restoredGeometry

                tap("Options")
                tap("Export image…")
                compose.waitUntil(15_000) { pickers.destinationReady }
                val journal = PendingExportJournal(fixture.storage.filesDir)
                val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                val request = requireNotNull(PhotoExportRequest.decode(pending))
                assertEquals(corrected, request.edits)
                assertEquals(photoIdentity, request.precision)
                val wire = requireNotNull(PendingImageRecipe.decode(pending.recipe))
                val offSize = JSONObject(wire.payload).apply { getJSONObject("precisionSource").put("width", 6) }
                val corruptSize = wire.copy(payload = offSize.toString()).encode()
                assertNull(PhotoExportRequest.decode(pending.copy(recipe = corruptSize)))
                val offFormat = JSONObject(wire.payload).put("precisionSchema", "focus-stack-to-srgb-png16-v1")
                val corruptFormat = wire.copy(payload = offFormat.toString()).encode()
                assertNull(PhotoExportRequest.decode(pending.copy(recipe = corruptFormat)))
                val ordinaryWire = JSONObject().put("source", source.toString()).put("edits",
                    EditDocumentCodec.encode(corrected))
                assertNull(PhotoExportRequest.decode(pending.copy(recipe = wire.copy(payload = ordinaryWire.toString()).encode())))
                assertArrayEquals(SENTINEL, fixture.read(destination))
                compose.runOnIdle { pickers.deliverDestination(destination) }
                waitText("Saved 5 × 5 · 16-bit PNG", substring = true)
                // Independent integer pixel-center Brown–Conrady inverse map with
                // the fixture's own linear-light bilinear taps and sRGB transfer.
                assertPrecisionOutput(fixture.read(destination), intArrayOf(
                    65535, 0, 32769, 32769, 65114, 8266, 32769, 32769, 1829, 65473, 32769, 32769, 0, 10725, 32769, 32769, 0, 0, 32769, 32769,
                    65535, 0, 32769, 32769, 65423, 3230, 32769, 32769, 203, 65528, 32769, 32769, 0, 5810, 32769, 32769, 0, 0, 32769, 32769,
                    65535, 0, 32769, 32769, 65516, 569, 32769, 32769, 203, 65528, 32769, 32769, 0, 4094, 32769, 32769, 0, 0, 32769, 32769,
                    65535, 0, 32769, 32769, 65392, 3977, 32769, 32769, 1829, 65473, 32769, 32769, 0, 7820, 32769, 32769, 0, 0, 32769, 32769,
                    65535, 0, 32769, 32769, 65066, 8802, 32769, 32769, 4598, 65362, 32769, 32769, 0, 12915, 32769, 32769, 0, 0, 32769, 32769
                ), intent = 0, width = 5, height = 5)
                assertNull(journal.read(ExportWorkspace.PHOTO))

                val vignetteToggle = compose.onNodeWithText("Use Vignette with calibration", substring = false)
                developChoice("Lens calibration")
                waitText("Calibration active · 5 × 5")
                val staleEnable = requireNotNull(vignetteToggle.assertIsDisplayed().assertIsEnabled()
                    .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                developChoice("Vignette")
                val slider = compose.onNodeWithContentDescription("Adjust Vignette", substring = false)
                slider.assertIsDisplayed().assertIsNotEnabled()
                val reopenedWithLight = reopened.copy(viewport = lightViewport)
                assertEquals(reopenedWithLight, awaitRegular(fixture.store) {
                    it.ownerId == reopened.ownerId && it.viewport == lightViewport
                })
                compose.runOnIdle { staleEnable() }
                slider.assertIsDisplayed().assertIsNotEnabled()
                assertEquals(reopenedWithLight, awaitRegular(fixture.store) { it.ownerId == reopened.ownerId })

                developChoice("Lens calibration")
                compose.runOnIdle { staleEnable() }
                assertEquals(reopenedWithLight, awaitRegular(fixture.store) { it.ownerId == reopened.ownerId })
                vignetteToggle.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                val withVignette = corrected.copy(precisionLens = corrected.precisionLens.copy(useVignetteWithCalibration = true))
                val combined = awaitRegular(fixture.store) { it.ownerId == reopened.ownerId && it.document == withVignette }
                assertEquals(reopened.history.undo + corrected, combined.history.undo)
                assertEquals(photoIdentity, combined.precision)
                compose.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
                awaitRegular(fixture.store) { it.ownerId == reopened.ownerId && it.document == corrected }
                compose.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
                awaitRegular(fixture.store) { it.ownerId == reopened.ownerId && it.document == withVignette }
                developChoice("Vignette")
                slider.assertIsDisplayed().assertIsEnabled()

                tap("Options")
                compose.onNodeWithTag("workspace-command-save_as").performScrollTo()
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                waitText("Save editable project")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(vignetteProject)
                tap("Save")
                waitText("Project saved on your phone")
                compose.waitUntil(15_000) {
                    ProjectStore.loadNamed(fixture.storage, vignetteProject)?.content?.document == withVignette
                }
                val vignetteNamed = requireNotNull(ProjectStore.loadNamed(fixture.storage, vignetteProject))
                assertEquals(withVignette, vignetteNamed.content.document)
                assertEquals(corrected, ProjectStore.loadNamed(fixture.storage, project)?.content?.document)
                val vignetteSaved = awaitRegular(fixture.store) {
                    it.ownerId == reopened.ownerId && it.savedRef == vignetteNamed.project && it.clean == withVignette
                }
                tap("Options")
                tap("Open project…")
                compose.onNodeWithText(vignetteNamed.project.name, substring = false).performScrollTo()
                    .assertIsDisplayed().performTouchInput { click(center) }
                tap("Open project")
                val vignetteReopened = awaitRegular(fixture.store) {
                    it.ownerId != vignetteSaved.ownerId && it.savedRef == vignetteSaved.savedRef &&
                        it.document == withVignette && it.precision == photoIdentity && it.uri == source
                }
                tap("Options")
                tap("Export image…")
                compose.waitUntil(15_000) { pickers.destinationReady }
                val combinedPending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                val combinedRequest = requireNotNull(PhotoExportRequest.decode(combinedPending))
                assertEquals(vignetteReopened.ownerId, combinedPending.nativeOwnerId)
                assertEquals(vignetteReopened.precision, combinedRequest.precision)
                assertEquals(withVignette, combinedRequest.edits)
                assertArrayEquals(SENTINEL, fixture.read(vignetteDestination))
                compose.runOnIdle { pickers.deliverDestination(vignetteDestination) }
                waitText("Saved 5 × 5 · 16-bit PNG", substring = true)
                compose.waitUntil(15_000) { journal.read(ExportWorkspace.PHOTO) == null }
                // Independent pinhole and bilinear reference divided by 1 + .25 * r² / max(r²).
                // The warped color bands stay in the same positions and alpha stays straight.
                assertPrecisionOutput(fixture.read(vignetteDestination), intArrayOf(
                    62989, 0, 31430, 32769, 63593, 8003, 31964, 32769, 1755, 64294, 32148, 32769, 0, 10408, 31964, 32769, 0, 0, 31430, 32769,
                    63963, 0, 31942, 32769, 64921, 3180, 32504, 32769, 202, 65394, 32698, 32769, 0, 5742, 32504, 32769, 0, 0, 31942, 32769,
                    63963, 0, 31942, 32769, 65012, 559, 32504, 32769, 202, 65394, 32698, 32769, 0, 4038, 32504, 32769, 0, 0, 31942, 32769,
                    62989, 0, 31430, 32769, 63865, 3809, 31964, 32769, 1755, 64294, 32148, 32769, 0, 7567, 31964, 32769, 0, 0, 31430, 32769,
                    61176, 0, 30476, 32769, 61653, 8186, 30961, 32769, 4228, 62251, 31129, 32769, 0, 12094, 30961, 32769, 0, 0, 30476, 32769
                ), intent = 0, width = 5, height = 5)

                val field = "precision.calibratedVignette=1"
                val encoded = EditDocumentCodec.encode(withVignette)
                assertEquals(withVignette, EditDocumentCodec.decode(encoded))
                assertEquals(corrected, EditDocumentCodec.decode(encoded.replace("$field\n", "")))
                assertNull(EditDocumentCodec.decode(encoded.replace(field, "precision.calibratedVignette=0")))
                assertNull(EditDocumentCodec.decode("$encoded\n$field"))
                assertNull(EditDocumentCodec.decode(EditDocumentCodec.encode(EditDocument()) + "\n$field"))

                developChoice("Lens calibration")
                waitText("Calibration active · 5 × 5")
                tap("Remove calibration")
                val removed = awaitRegular(fixture.store) { it.ownerId == vignetteReopened.ownerId &&
                    it.document.precisionLens.calibrationProfile == null }
                assertEquals(.5f, removed.document.precisionLens.edgeLight, 0f)
                assertFalse(removed.document.precisionLens.useVignetteWithCalibration)

                chooseCalibration(pickers, limitedProfile)
                waitText("Apply lens calibration?")
                tap("Apply calibration")
                val limitedDigest = sha256(limitedProfileBytes)
                val limited = awaitRegular(fixture.store) {
                    it.ownerId == removed.ownerId && it.document.precisionLens.calibrationProfile?.sha256 == limitedDigest
                }
                val limitedLens = limited.document.precisionLens
                assertEquals(removed.precision, limited.precision)
                assertEquals(removed.document, limited.document.copy(
                    precisionLens = limitedLens.copy(calibrationProfile = null)))
                assertEquals(removed.history.undo + removed.document, limited.history.undo)
                assertFalse(limitedLens.calibratedFringeAvailable)
                assertFalse(limitedLens.calibratedDistortionAvailable)
                calibrationText("Use Vignette with calibration").assertIsEnabled()
                calibrationText("Use Red/Blue fringe with calibration").assertIsNotEnabled()
                calibrationText("Use Distortion with calibration").assertIsNotEnabled()
                calibrationText(fringeUnavailable)
                calibrationText(distortionUnavailable)
                assertEquals(limited, awaitRegular(fixture.store) { it.ownerId == removed.ownerId })
            }
            assertArrayEquals(photo, fixture.read(source))
            assertArrayEquals(profileBytes, fixture.read(profile))
            assertArrayEquals(limitedProfileBytes, fixture.read(limitedProfile))
        }
    }

    @Test fun manualDistortionAndFringeExportExactColorEdgeWithoutCalibration() {
        WorkspaceFixture(target).use { fixture ->
            val original = perspectiveGridPng(horizontal = false, alpha = 32_769, blueBand = true)
            val source = fixture.createMedia("manual-optics-source", original)
            val output = fixture.createMedia("manual-optics-export", SENTINEL)
            val identity = RegularPrecisionSource.Identity(sha256(original), original.size.toLong(), 5, 5)
            val project = "Manual lens color edges"
            lateinit var saved: NativeRegularState

            withPerspectiveEditor(fixture) { pickers ->
                openPhoto("Open 16-bit PNG…", pickers, source)
                val opened = awaitRegular(fixture.store) { it.uri == source && it.precision == identity }
                awaitMountedExposure(opened.ownerId)
                fun setOptics(label: String, value: Float) {
                    developChoice(label)
                    compose.onNodeWithContentDescription("Adjust $label", substring = false)
                        .assertIsDisplayed().assertIsEnabled()
                        .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(value)) }
                }
                val manual = opened.document.precisionLens
                val distortion = opened.document.copy(precisionLens = manual.copy(distortion = -.5f))
                setOptics("Distortion", -.5f)
                val warped = awaitRegular(fixture.store) { it.ownerId == opened.ownerId && it.document == distortion }
                assertEquals(opened.history.undo + opened.document, warped.history.undo)
                val red = distortion.copy(precisionLens = distortion.precisionLens.copy(redShift = 1f))
                setOptics("Red fringe", 1f)
                val redShifted = awaitRegular(fixture.store) { it.ownerId == opened.ownerId && it.document == red }
                assertEquals(warped.history.undo + warped.document, redShifted.history.undo)
                val expected = red.copy(precisionLens = red.precisionLens.copy(blueShift = -1f))
                setOptics("Blue fringe", -1f)
                val corrected = awaitRegular(fixture.store) { it.ownerId == opened.ownerId && it.document == expected }
                assertEquals(redShifted.history.undo + redShifted.document, corrected.history.undo)
                assertEquals(identity, corrected.precision)
                assertNull(corrected.document.precisionLens.calibrationProfile)

                compose.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
                awaitRegular(fixture.store) { it.ownerId == opened.ownerId && it.document == red &&
                    it.history.redo == listOf(expected) }
                compose.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
                awaitRegular(fixture.store) { it.ownerId == opened.ownerId && it.document == expected &&
                    it.history == corrected.history }
                developChoice("Exposure")
                awaitMountedExposure(opened.ownerId)

                tap("Options")
                tap("Save project")
                waitText("Save editable project")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(project)
                tap("Save")
                waitText("Project saved on your phone")
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
                assertEquals(project, named.project.name)
                assertEquals(source, named.content.image)
                assertEquals(expected, named.content.document)
                saved = awaitRegular(fixture.store) { it.ownerId == opened.ownerId && it.savedRef == named.project &&
                    it.document == expected && it.clean == expected }
            }

            withPerspectiveEditor(fixture) { pickers ->
                val recovered = awaitRegular(fixture.store) { it.ownerId == saved.ownerId &&
                    it.savedRef == saved.savedRef && it.uri == source && it.document == saved.document }
                awaitMountedExposure(recovered.ownerId)
                tap("Options")
                tap("Open project…")
                compose.onNodeWithText(project, substring = false).performScrollTo().assertIsDisplayed().performClick()
                tap("Open project")
                val reopened = awaitRegular(fixture.store) { it.ownerId != recovered.ownerId &&
                    it.savedRef == saved.savedRef && it.uri == source && it.precision == identity &&
                    it.document == saved.document }
                awaitMountedExposure(reopened.ownerId)

                tap("Options")
                tap("Export image…")
                compose.waitUntil(15_000) { pickers.destinationReady }
                val journal = PendingExportJournal(fixture.storage.filesDir)
                val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                val request = requireNotNull(PhotoExportRequest.decode(pending))
                assertEquals(reopened.ownerId, pending.nativeOwnerId)
                assertEquals(identity, request.precision)
                assertEquals(reopened.document, request.edits)
                assertArrayEquals(SENTINEL, fixture.read(output))
                compose.runOnIdle { pickers.deliverDestination(output) }
                waitText("Saved 5 × 5 · 16-bit PNG", substring = true)
                // Independently pull the RGB bands using radial coefficients (-.028, -.040, -.052),
                // interpolate in linear light, then encode sRGB without changing alpha.
                assertPrecisionOutput(fixture.read(output), intArrayOf(
                    65535, 0, 0, 32769, 64885, 12872, 0, 32769, 0, 65535, 0, 32769, 0, 12872, 64322, 32769, 0, 0, 65535, 32769,
                    65535, 0, 0, 32769, 65276, 7643, 0, 32769, 0, 65535, 0, 32769, 0, 7643, 65053, 32769, 0, 0, 65535, 32769,
                    65535, 0, 0, 32769, 65406, 4822, 0, 32769, 0, 65535, 0, 32769, 0, 4822, 65295, 32769, 0, 0, 65535, 32769,
                    65535, 0, 0, 32769, 65276, 7643, 0, 32769, 0, 65535, 0, 32769, 0, 7643, 65053, 32769, 0, 0, 65535, 32769,
                    65535, 0, 0, 32769, 64885, 12872, 0, 32769, 0, 65535, 0, 32769, 0, 12872, 64322, 32769, 0, 0, 65535, 32769
                ), intent = 0, width = 5, height = 5)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                assertEquals(reopened, awaitRegular(fixture.store) { it.ownerId == reopened.ownerId })
                assertArrayEquals(original, fixture.read(source))
            }
        }
    }

    @Test fun calibratedFringeKeepsProfileVignetteAndStraightAlphaThroughNamedReopenAndExport() =
        verifyCalibratedOptics(manualDistortion = false)

    @Test fun calibratedDistortionKeepsManualFringeVignetteAndExactNamedExport() =
        verifyCalibratedOptics(manualDistortion = true)

    private fun verifyCalibratedOptics(manualDistortion: Boolean) {
        WorkspaceFixture(target).use { fixture ->
            val original = perspectiveGridPng(horizontal = false, alpha = 32_769, blueBand = true)
            val source = fixture.createMedia("fringe-source", original)
            val profileBytes = pinholeCalibration()
            val profile = fixture.createCalibration(profileBytes)
            val dormantDestination = fixture.createMedia("fringe-dormant", SENTINEL)
            val activeDestination = fixture.createMedia("fringe-active", SENTINEL)
            val identity = RegularPrecisionSource.Identity(sha256(original), original.size.toLong(), 5, 5)
            val project = "Calibrated fringe fixture"
            withPerspectiveEditor(fixture) { pickers ->
                openPhoto("Open 16-bit PNG…", pickers, source)
                val opened = awaitRegular(fixture.store) { it.uri == source && it.precision == identity }
                awaitMountedExposure(opened.ownerId)
                fun setOptics(label: String, value: Float) {
                    developChoice(label)
                    compose.onNodeWithContentDescription("Adjust $label", substring = false)
                        .assertIsEnabled().performSemanticsAction(SemanticsActions.SetProgress) { set ->
                            assertTrue(set(value))
                        }
                }
                setOptics("Red fringe", 1f)
                setOptics("Blue fringe", -1f)
                setOptics("Vignette", .5f)
                if (manualDistortion) setOptics("Distortion", .5f)
                val manual = awaitRegular(fixture.store) { it.ownerId == opened.ownerId &&
                    it.document.precisionLens.redShift == 1f && it.document.precisionLens.blueShift == -1f &&
                    it.document.precisionLens.edgeLight == .5f &&
                    it.document.precisionLens.distortion == (if (manualDistortion) .5f else 0f) }

                developChoice("Lens calibration")
                chooseCalibration(pickers, profile)
                tap("Apply calibration")
                waitText("Calibration active · 5 × 5")
                tap("Use Vignette with calibration")
                val dormant = awaitRegular(fixture.store) {
                    it.ownerId == opened.ownerId && it.document.precisionLens.useVignetteWithCalibration
                }
                val calibrated = requireNotNull(dormant.document.precisionLens.calibrationProfile)
                assertEquals(sha256(profileBytes), calibrated.sha256)
                assertEquals(manual.document.precisionLens.copy(
                    calibrationProfile = calibrated, useVignetteWithCalibration = true
                ), dormant.document.precisionLens)
                developChoice("Red fringe")
                compose.onNodeWithContentDescription("Adjust Red fringe", substring = false).assertIsNotEnabled()
                waitText("Enable Red/Blue fringe in Lens calibration.")
                if (manualDistortion) {
                    developChoice("Distortion")
                    compose.onNodeWithContentDescription("Adjust Distortion", substring = false).assertIsNotEnabled()
                    waitText("Enable Distortion in Lens calibration.")
                }

                val journal = PendingExportJournal(fixture.storage.filesDir)
                fun export(state: NativeRegularState, destination: Uri, expectedPixels: IntArray) {
                    tap("Options")
                    tap("Export image…")
                    compose.waitUntil(15_000) { pickers.destinationReady }
                    val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(pending))
                    assertEquals(state.ownerId, pending.nativeOwnerId)
                    assertEquals(source, request.source)
                    assertEquals(identity, request.precision)
                    assertEquals(state.document, request.edits)
                    if (state.document.precisionLens.useFringeWithCalibration) {
                        val wire = requireNotNull(PendingImageRecipe.decode(pending.recipe))
                        val badFlag = JSONObject(wire.payload).put("calibratedFringe", false)
                        assertNull(PhotoExportRequest.decode(pending.copy(recipe = wire.copy(payload = badFlag.toString()).encode())))
                        val missingProfile = JSONObject(wire.payload).apply {
                            remove("lensCalibration")
                            remove("calibratedVignette")
                        }
                        assertNull(PhotoExportRequest.decode(
                            pending.copy(recipe = wire.copy(payload = missingProfile.toString()).encode())
                        ))
                    }
                    if (state.document.precisionLens.useDistortionWithCalibration) {
                        val wire = requireNotNull(PendingImageRecipe.decode(pending.recipe))
                        val malformed = JSONObject(wire.payload).put("calibratedDistortion", false)
                        assertNull(PhotoExportRequest.decode(pending.copy(
                            recipe = wire.copy(payload = malformed.toString()).encode())))
                    }
                    assertArrayEquals(SENTINEL, fixture.read(destination))
                    compose.runOnIdle { pickers.deliverDestination(destination) }
                    waitText("Saved 5 × 5 · 16-bit PNG", substring = true)
                    compose.waitUntil(15_000) { journal.read(ExportWorkspace.PHOTO) == null }
                    assertPrecisionOutput(fixture.read(destination), expectedPixels, intent = 0, width = 5, height = 5)
                }
                // Independent pinhole inverse map, linear-light bilinear taps and green coverage.
                export(dormant, dormantDestination, intArrayOf(
                    62989, 0, 0, 32769, 63593, 8003, 0, 32769, 1755, 64294, 0, 32769, 0, 10408, 63356, 32769, 0, 0, 62989, 32769,
                    63963, 0, 0, 32769, 64921, 3180, 0, 32769, 202, 65394, 0, 32769, 0, 5742, 64792, 32769, 0, 0, 63963, 32769,
                    63963, 0, 0, 32769, 65012, 559, 0, 32769, 202, 65394, 0, 32769, 0, 4038, 64884, 32769, 0, 0, 63963, 32769,
                    62989, 0, 0, 32769, 63865, 3809, 0, 32769, 1755, 64294, 0, 32769, 0, 7567, 63629, 32769, 0, 0, 62989, 32769,
                    61176, 0, 0, 32769, 61653, 8186, 0, 32769, 4228, 62251, 0, 32769, 0, 12094, 61209, 32769, 0, 0, 61176, 32769
                ))

                developChoice("Lens calibration")
                tap("Use Red/Blue fringe with calibration")
                val withFringe = dormant.document.copy(precisionLens =
                    dormant.document.precisionLens.copy(useFringeWithCalibration = true))
                val fringe = awaitRegular(fixture.store) { it.ownerId == dormant.ownerId && it.document == withFringe }
                val previous = if (manualDistortion) fringe else dormant
                val expected = withFringe.copy(precisionLens =
                    withFringe.precisionLens.copy(useDistortionWithCalibration = manualDistortion))
                val active = if (manualDistortion) {
                    waitText("Use Distortion with calibration")
                    val distortion = compose.onNodeWithText("Use Distortion with calibration", substring = false)
                    if (!distortion.isDisplayed()) distortion.performScrollTo()
                    distortion.assertIsEnabled().performClick()
                    awaitRegular(fixture.store) { it.ownerId == fringe.ownerId && it.document == expected }
                } else fringe
                assertEquals(previous.history.undo + previous.document, active.history.undo)
                if (manualDistortion) {
                    developChoice("Distortion")
                    compose.onNodeWithContentDescription("Adjust Distortion", substring = false).assertIsEnabled()
                }
                developChoice("Red fringe")
                compose.onNodeWithContentDescription("Adjust Red fringe", substring = false).assertIsEnabled()
                developChoice("Blue fringe")
                compose.onNodeWithContentDescription("Adjust Blue fringe", substring = false).assertIsEnabled()
                compose.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
                awaitRegular(fixture.store) { it.ownerId == active.ownerId && it.document == previous.document }
                compose.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
                awaitRegular(fixture.store) { it.ownerId == active.ownerId && it.document == expected }

                tap("Options")
                tap("Save project")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(project)
                tap("Save")
                waitText("Project saved on your phone")
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
                val saved = awaitRegular(fixture.store) { it.savedRef == named.project && it.clean == expected }
                assertEquals(source, named.content.image)
                assertEquals(expected, named.content.document)
                val portable = RegularPortablePhotoRecipe(expected, EditDocument(), saved.history,
                    RegularPrecisionFormat.PNG16, identity.width, identity.height)
                assertEquals(portable, RegularPortablePhotoRecipe.decode(portable.encode {}, {}))
                val field = "precision.calibratedFringe=1"
                val encoded = EditDocumentCodec.encode(expected)
                assertEquals(expected, EditDocumentCodec.decode(encoded))
                assertEquals(expected.copy(precisionLens = expected.precisionLens.copy(useFringeWithCalibration = false)),
                    EditDocumentCodec.decode(encoded.replace("$field\n", "")))
                if (manualDistortion) {
                    val distortionField = "precision.calibratedDistortion=1"
                    assertEquals(withFringe, EditDocumentCodec.decode(encoded.replace("$distortionField\n", "")))
                    assertNull(EditDocumentCodec.decode(encoded.replace(distortionField, "precision.calibratedDistortion=0")))
                }
                assertNull(EditDocumentCodec.decode(encoded.replace(field, "precision.calibratedFringe=0")))
                assertNull(EditDocumentCodec.decode(EditDocumentCodec.encode(EditDocument()) + "\n$field"))

                tap("Options")
                tap("Open project…")
                compose.onNodeWithText(project, substring = false).performScrollTo().assertIsDisplayed().performClick()
                tap("Open project")
                val reopened = awaitRegular(fixture.store) { it.ownerId != saved.ownerId &&
                    it.savedRef == named.project && it.document == expected && it.precision == identity && it.uri == source }
                awaitMountedExposure(reopened.ownerId)
                // Independent pinhole render with manual radial and channel residuals, and straight alpha.
                val expectedPixels = if (manualDistortion) intArrayOf(
                    62989, 0, 0, 32769, 63766, 6259, 0, 32769, 1755, 64294, 0, 32769, 0, 9125, 63450, 32769, 0, 0, 62989, 32769,
                    63963, 0, 0, 32769, 64977, 1964, 0, 32769, 202, 65394, 0, 32769, 0, 4996, 64822, 32769, 0, 0, 63963, 32769,
                    63963, 0, 0, 32769, 65031, 0, 0, 32769, 202, 65394, 0, 32769, 0, 3008, 64914, 32769, 0, 0, 63963, 32769,
                    62989, 0, 0, 32769, 64005, 205, 0, 32769, 1755, 64294, 0, 32769, 0, 5704, 63723, 32769, 0, 0, 62989, 32769,
                    61176, 0, 0, 32769, 62051, 3672, 0, 32769, 4228, 62251, 0, 32769, 0, 9556, 61426, 32769, 0, 0, 61176, 32769
                ) else intArrayOf(
                    62989, 0, 0, 32769, 63633, 8003, 0, 32769, 1755, 64294, 0, 32769, 0, 10408, 63315, 32769, 0, 0, 62989, 32769,
                    63963, 0, 0, 32769, 64934, 3180, 0, 32769, 202, 65394, 0, 32769, 0, 5742, 64779, 32769, 0, 0, 63963, 32769,
                    63963, 0, 0, 32769, 65025, 559, 0, 32769, 202, 65394, 0, 32769, 0, 4038, 64871, 32769, 0, 0, 63963, 32769,
                    62989, 0, 0, 32769, 63905, 3809, 0, 32769, 1755, 64294, 0, 32769, 0, 7567, 63589, 32769, 0, 0, 62989, 32769,
                    61176, 0, 0, 32769, 61745, 8186, 0, 32769, 4228, 62251, 0, 32769, 0, 12094, 61116, 32769, 0, 0, 61176, 32769
                )
                export(reopened, activeDestination, expectedPixels)
            }
            assertArrayEquals(original, fixture.read(source))
            assertArrayEquals(profileBytes, fixture.read(profile))
        }
    }

    private fun developChoice(label: String) =
        compose.onNodeWithText(label, substring = false).performScrollTo().assertIsDisplayed().performClick()

    private fun chooseCalibration(pickers: EditorPickers, result: Uri?) {
        waitText("Open calibration…")
        compose.onNodeWithText("Open calibration…", substring = false).assertIsDisplayed()
            .assertIsEnabled().performTouchInput { click() }
        compose.waitUntil(15_000) { pickers.calibrationReady }
        compose.runOnIdle { pickers.deliverCalibration(result) }
    }

    private fun pinholeCalibration(
        width: Int = 5,
        fisheye: Int = 0,
        cameraMatrix: String = "6, 0, 2, 0, 5, 1.5, 0, 0, 1",
        coefficients: String = "-0.12, 0.015, 0.008, -0.004, -0.001"
    ) = """
        {
          "image_width": $width,
          "image_height": 5,
          "fisheye_model": $fisheye,
          "camera_matrix": {"type_id": "opencv-matrix", "rows": 3, "cols": 3, "dt": "d",
              "data": [$cameraMatrix]},
          "distortion_coefficients": {"rows": 1, "cols": 5, "dt": "d",
              "data": [$coefficients]}
        }
    """.trimIndent().toByteArray(Charsets.UTF_8)

    private data class PrecisionCheckpoint(val catalog: NativeWorkCatalog, val work: NativeWorkLoaded) {
        val regular: NativeRegularState get() = requireNotNull(work.state.regular)
    }

    private val processReceipt get() = File(target.filesDir, "r04-precision-process-receipt.json")

    private fun seedPrecisionProcess() {
        val store = NativeWorkStore(target)
        assertFalse("Run the seed phase on a fresh disposable install", store.hasRecoveryRecord())
        assertFalse(processReceipt.exists())
        val original = sourcePng(16)
        val identity = RegularPrecisionSource.Identity(sha256(original), original.size.toLong(), 3, 1)
        val uri = createProcessSource(original)
        val seedPid = Process.myPid()
        val clean = EditDocument()
        val stronger = EditDocument(grade = Grade(exposure = 1.5f))
        var seeded = false
        try {
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                host.onActivity { assertEquals(seedPid, Process.myPid()) }
                waitText("Choose Options → New Photo to begin.")
                openProcessSource(uri)
                exposureValue("+0.00")
                val opened = awaitPrecisionCheckpoint(store, uri, identity, clean, emptyList(), emptyList())

                setProcessExposure(1f, "+1.00")
                val first = awaitPrecisionCheckpoint(store, uri, identity, EXPOSURE,
                    listOf(clean), emptyList(), previous = opened)

                setProcessExposure(1.5f, "+1.50")
                val second = awaitPrecisionCheckpoint(store, uri, identity, stronger,
                    listOf(clean, EXPOSURE), emptyList(), previous = first)

                compose.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
                exposureValue("+1.00")
                compose.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled()
                val undone = awaitPrecisionCheckpoint(store, uri, identity, EXPOSURE,
                    listOf(clean), listOf(stronger), previous = second)
                assertPrecisionSourceBytes(uri, original)
                val expected = JSONObject()
                    .put("pid", seedPid)
                    .put("uri", uri.toString())
                    .put("sha256", identity.sha256)
                    .put("bytes", identity.byteLength)
                    .put("width", identity.width)
                    .put("height", identity.height)
                    .put("root", undone.work.ref.id)
                    .put("rootRevision", undone.work.ref.revision)
                    .put("catalogRevision", undone.catalog.revision)
                    .put("owner", undone.regular.ownerId)
                    .put("source", undone.regular.sourceId)
                    .put("sourceRevision", undone.regular.sourceRevision)
                    .put("contentRevision", undone.regular.contentRevision)
                    .put("firstEditRevision", first.work.ref.revision)
                    .put("secondEditRevision", second.work.ref.revision)
                FileOutputStream(processReceipt).use {
                    it.write(expected.toString().toByteArray(Charsets.UTF_8))
                    it.fd.sync()
                }
                Log.i(PROCESS_TAG, "seed pid=$seedPid firstRevision=${first.work.ref.revision}" +
                    " secondRevision=${second.work.ref.revision} generation=${undone.work.ref.revision}" +
                    " sourceSha=${identity.sha256} exposure=+1.00 undo=1 redo=1")
            }
            seeded = true
        } finally {
            if (!seeded) {
                processReceipt.delete()
                target.contentResolver.delete(uri, null, null)
            }
        }
    }

    private fun reopenPrecisionProcess() {
        assertTrue("Run seed before the external force-stop", processReceipt.isFile &&
            processReceipt.length() in 1L..4_096L)
        val expected = JSONObject(processReceipt.readText(Charsets.UTF_8))
        val seedPid = expected.getInt("pid")
        val pid = Process.myPid()
        assertNotEquals("Precision recovery must run in a fresh process", seedPid, pid)
        val uri = Uri.parse(expected.getString("uri"))
        val original = sourcePng(16)
        val identity = RegularPrecisionSource.Identity(sha256(original), original.size.toLong(), 3, 1)
        assertEquals(identity, RegularPrecisionSource.Identity(
            expected.getString("sha256"), expected.getLong("bytes"),
            expected.getInt("width"), expected.getInt("height")
        ))
        val store = NativeWorkStore(target)
        val clean = EditDocument()
        val stronger = EditDocument(grade = Grade(exposure = 1.5f))
        ActivityScenario.launch(MainActivity::class.java).use { host ->
            host.onActivity { assertEquals(pid, Process.myPid()) }
            exposureValue("+1.00")
            compose.onNodeWithTag("photo-tools").assertDoesNotExist()
            compose.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled()
            compose.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled()
            val reopened = awaitPrecisionCheckpoint(store, uri, identity, EXPOSURE,
                listOf(clean), listOf(stronger))
            assertEquals(expected.getString("root"), reopened.work.ref.id)
            assertEquals(expected.getLong("rootRevision"), reopened.work.ref.revision)
            assertEquals(expected.getLong("catalogRevision"), reopened.catalog.revision)
            assertEquals(expected.getString("owner"), reopened.regular.ownerId)
            assertEquals(expected.getString("source"), reopened.regular.sourceId)
            assertEquals(expected.getLong("sourceRevision"), reopened.regular.sourceRevision)
            assertEquals(expected.getLong("contentRevision"), reopened.regular.contentRevision)
            assertTrue(expected.getLong("firstEditRevision") < expected.getLong("secondEditRevision"))
            assertTrue(expected.getLong("secondEditRevision") < reopened.work.ref.revision)
            assertPrecisionSourceBytes(uri, original)

            compose.onNodeWithContentDescription("Redo", substring = false).performClick()
            exposureValue("+1.50")
            compose.onNodeWithContentDescription("Redo", substring = false).assertIsNotEnabled()
            val redone = awaitPrecisionCheckpoint(store, uri, identity, stronger,
                listOf(clean, EXPOSURE), emptyList(), previous = reopened)
            assertEquals(redone, readPrecisionCheckpoint(store))
            assertPrecisionSourceBytes(uri, original)
            Log.i(PROCESS_TAG, "reopen seedPid=$seedPid pid=$pid generation=${reopened.work.ref.revision}" +
                " redoGeneration=${redone.work.ref.revision} sourceSha=${identity.sha256}" +
                " exactRestoredRoot=true exactTypedSource=true exposure=+1.50 undo=2 redo=0")

            host.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            waitText("Unsaved changes")
            tap("Discard")
            waitText("Choose Options → New Photo to begin.")
            val closed = runBlocking { recoverCatalog(store) }
            assertNull(closed.active)
            assertNull(closed.route)
            assertTrue(closed.revision > redone.catalog.revision)
            assertEquals(redone.catalog.drafts, closed.drafts)
            assertEquals(redone.catalog.retiredOwnerIds, closed.retiredOwnerIds)
            assertPrecisionSourceBytes(uri, original)
        }
        assertEquals(1, target.contentResolver.delete(uri, null, null))
        assertTrue(processReceipt.delete())
    }

    private fun setProcessExposure(exposure: Float, label: String) {
        compose.onNodeWithContentDescription("Adjust Exposure", substring = false)
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(exposure)) }
        exposureValue(label)
    }

    private fun openProcessSource(uri: Uri) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val expected = ActivityResultContracts.PickVisualMedia().createIntent(
            target, PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        )
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                if (expected.filterEquals(intent)) Instrumentation.ActivityResult(
                    Activity.RESULT_OK, Intent().setData(uri)
                ) else null
        }
        instrumentation.addMonitor(monitor)
        try {
            tap("Options")
            tap("Open 16-bit PNG…")
            waitText("Media opened")
            assertEquals("Only the actual image picker intent may be intercepted", 1, monitor.hits)
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    private suspend fun recoverCatalog(store: NativeWorkStore): NativeWorkCatalog = when (val result = store.recover()) {
        is NativeWorkResult.Ok -> result.value
        is NativeWorkResult.Failed -> error("Native precision catalog failed: " + result.reason)
    }

    private fun readPrecisionCheckpoint(store: NativeWorkStore): PrecisionCheckpoint? = runBlocking {
        val catalog = recoverCatalog(store)
        val active = catalog.active ?: return@runBlocking null
        when (val loaded = store.load(active.ref)) {
            is NativeWorkResult.Ok -> PrecisionCheckpoint(catalog, loaded.value)
            is NativeWorkResult.Failed -> {
                check(loaded.reason == NativeWorkFailure.STALE) { "Native precision work failed: " + loaded.reason }
                null
            }
        }
    }

    private fun awaitPrecisionCheckpoint(
        store: NativeWorkStore, uri: Uri, identity: RegularPrecisionSource.Identity, document: EditDocument,
        undo: List<EditDocument>, redo: List<EditDocument>, previous: PrecisionCheckpoint? = null
    ): PrecisionCheckpoint {
        var acknowledged: PrecisionCheckpoint? = null
        compose.waitUntil(15_000) {
            val current = readPrecisionCheckpoint(store)
            val photo = current?.work?.state?.regular
            if (current != null && photo != null && photo.uri == uri && photo.document == document &&
                photo.history.undo == undo && photo.history.redo == redo &&
                current.work.ref.revision > (previous?.work?.ref?.revision ?: 0L)) {
                acknowledged = current
            }
            acknowledged != null
        }
        val checkpoint = requireNotNull(acknowledged)
        val state = checkpoint.work.state
        val photo = checkpoint.regular
        assertEquals(NativeWorkMode.REGULAR, checkpoint.catalog.route)
        assertEquals(NativeWorkMode.REGULAR, state.mode)
        assertEquals(checkpoint.work.ref, checkpoint.catalog.active?.ref)
        assertEquals(checkpoint.work.ref.revision, checkpoint.catalog.revision)
        assertEquals(checkpoint.work.ref.id, state.id)
        assertTrue(checkpoint.catalog.drafts.isEmpty())
        assertNull(state.pro)
        assertNull(state.link)
        assertTrue(photo.ownerId.isNotBlank())
        assertTrue(photo.sourceId.isNotBlank())
        assertEquals(identity, photo.precision)
        assertEquals(EditDocument(), photo.entry)
        assertEquals(EditDocument(), photo.clean)
        assertEquals(EditDocument(), photo.reset)
        assertNull(photo.savedRef)
        if (previous != null) {
            assertEquals(previous.work.ref.id, checkpoint.work.ref.id)
            assertEquals(previous.regular.ownerId, photo.ownerId)
            assertEquals(previous.regular.sourceId, photo.sourceId)
            assertEquals(previous.regular.sourceRevision, photo.sourceRevision)
            assertEquals(previous.regular.contentRevision + 1L, photo.contentRevision)
        }
        return checkpoint
    }

    private fun createProcessSource(original: ByteArray): Uri {
        val resolver = target.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-r04-process-" + UUID.randomUUID() + ".png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(original) }
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))
            return uri
        } catch (failure: Throwable) {
            resolver.delete(uri, null, null)
            throw failure
        }
    }

    private fun assertPrecisionSourceBytes(uri: Uri, expected: ByteArray) {
        DataInputStream(requireNotNull(target.contentResolver.openInputStream(uri))).use { source ->
            val actual = ByteArray(expected.size)
            source.readFully(actual)
            assertEquals(-1, source.read())
            assertArrayEquals(expected, actual)
        }
    }

    private fun openPhoto(command: String, pickers: EditorPickers, result: Uri?) {
        tap("Options")
        tap(command)
        compose.waitUntil(15_000) { pickers.photoReady }
        compose.runOnIdle { pickers.deliverPhoto(result) }
    }

    private fun awaitMountedExposure(ownerId: String) {
        // Durable publication can precede release of the mounted editor lease.
        val exposure = hasContentDescription("Adjust Exposure", substring = false) and isEnabled()
        val header = hasContentDescription("Choose editing workspace", substring = false) and isEnabled()
        var openDialogClosed = false
        var headerReady = false
        var exposureReady = false
        try {
            compose.waitUntil("the mounted Exposure control for Regular owner $ownerId", 15_000) {
                openDialogClosed = compose.onAllNodesWithText("Open project", substring = false)
                    .fetchSemanticsNodes().isEmpty()
                headerReady = compose.onAllNodes(header).fetchSemanticsNodes().isNotEmpty()
                exposureReady = compose.onAllNodes(exposure).fetchSemanticsNodes().isNotEmpty()
                openDialogClosed && headerReady && exposureReady
            }
        } catch (timeout: ComposeTimeoutException) {
            val dialogs = compose.onAllNodes(isDialog()).fetchSemanticsNodes().size
            throw AssertionError(
                "Regular owner $ownerId readiness openClosed=$openDialogClosed headerEnabled=$headerReady " +
                    "exposureEnabled=$exposureReady dialogs=$dialogs",
                timeout
            )
        }
    }

    private fun exposureValue(value: String) {
        waitText(value)
        compose.onNodeWithContentDescription("Adjust Exposure", substring = false)
            .assertIsDisplayed().assertIsEnabled()
    }

    private fun tap(label: String) {
        waitText(label)
        compose.onNodeWithText(label, substring = false).assertIsDisplayed().performClick()
    }

    private fun waitText(label: String, substring: Boolean = false) {
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitRegular(store: NativeWorkStore, predicate: (NativeRegularState) -> Boolean): NativeRegularState {
        var matched: NativeRegularState? = null
        compose.waitUntil(15_000) {
            val state = runBlocking {
                val catalog = when (val recovered = store.recover()) {
                    is NativeWorkResult.Ok -> recovered.value
                    is NativeWorkResult.Failed -> error("The isolated native catalog could not be read: " + recovered.reason)
                }
                val ref = catalog.active?.ref ?: return@runBlocking null
                when (val loaded = store.load(ref)) {
                    is NativeWorkResult.Ok -> loaded.value.state.regular
                    is NativeWorkResult.Failed -> {
                        check(loaded.reason == NativeWorkFailure.STALE)
                        null // The editor published a newer exact revision after reading the catalog.
                    }
                }
            }
            matched = state?.takeIf(predicate)
            matched != null
        }
        return requireNotNull(matched)
    }

    private class EditorPickers(private val ordinaryOriginalMime: Array<String>? = null) : ActivityResultRegistryOwner {
        @Volatile private var photoCode: Int? = null
        @Volatile private var destinationCode: Int? = null
        @Volatile private var calibrationCode: Int? = null
        @Volatile private var originalCode: Int? = null
        val originalReady: Boolean get() = originalCode != null
        val calibrationReady: Boolean get() = calibrationCode != null
        val photoReady: Boolean get() = photoCode != null
        val destinationReady: Boolean get() = destinationCode != null
        var photoLaunches = 0
            private set
        var destinationLaunches = 0
            private set

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
                options: ActivityOptionsCompat?
            ) {
                when (contract) {
                    is ActivityResultContracts.PickVisualMedia -> {
                        check(photoCode == null)
                        photoLaunches++
                        photoCode = requestCode
                    }
                    is ActivityResultContracts.OpenDocument -> {
                        val types = input as Array<*>
                        if ("application/json" in types) {
                            check(calibrationCode == null)
                            calibrationCode = requestCode
                        } else {
                            val ordinaryMime = ordinaryOriginalMime
                            if (ordinaryMime == null) {
                                assertTrue("image/png" in types || "image/tiff" in types)
                            } else {
                                assertArrayEquals(ordinaryMime, types)
                                val intent = contract.createIntent(InstrumentationRegistry.getInstrumentation().targetContext,
                                    ordinaryMime)
                                assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
                                assertArrayEquals(ordinaryMime, intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES))
                            }
                            check(originalCode == null)
                            originalCode = requestCode
                        }
                    }
                    is ActivityResultContracts.StartActivityForResult -> {
                        val intent = input as Intent
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                        assertTrue(intent.hasCategory(Intent.CATEGORY_OPENABLE))
                        assertEquals("image/png", intent.type)
                        assertEquals("GZEditorPro_16bit.png", intent.getStringExtra(Intent.EXTRA_TITLE))
                        check(destinationCode == null)
                        destinationLaunches++
                        destinationCode = requestCode
                    }
                    else -> error("Unexpected activity result contract: " + contract.javaClass.name)
                }
            }
        }

        fun deliverPhoto(uri: Uri?) {
            val code = requireNotNull(photoCode)
            photoCode = null
            val status = if (uri == null) Activity.RESULT_CANCELED else Activity.RESULT_OK
            activityResultRegistry.dispatchResult(code, status, uri?.let { Intent().setData(it) })
        }

        fun deliverOriginal(uri: Uri?) {
            val code = requireNotNull(originalCode)
            originalCode = null
            val status = if (uri == null) Activity.RESULT_CANCELED else Activity.RESULT_OK
            activityResultRegistry.dispatchResult(code, status, uri?.let { Intent().setData(it) })
        }

        fun deliverCalibration(uri: Uri?) {
            val code = requireNotNull(calibrationCode)
            calibrationCode = null
            val status = if (uri == null) Activity.RESULT_CANCELED else Activity.RESULT_OK
            activityResultRegistry.dispatchResult(code, status, uri?.let { Intent().setData(it) })
        }

        fun deliverDestination(uri: Uri) {
            val code = requireNotNull(destinationCode)
            destinationCode = null
            activityResultRegistry.dispatchResult(code, Activity.RESULT_OK, Intent().setData(uri))
        }
    }

    // Only the compact route opts in. This owner exists before the first constructor effect.
    private class CompactRetirement(
        val target: Context,
        private val route: String,
        private val awaitProgress: (Long, () -> Boolean) -> Unit
    ) {
        val lifetime = com.greenezone.gzphotoeditor.ui.PhotoEditorProducerLifetime()
        var rootPath: java.nio.file.Path? = null
        val prefs = Collections.synchronizedSet(mutableSetOf<String>())
        private var resolver: android.content.ContentResolver? = null
        private var inserting = false
        private var media: Uri? = null
        private var writerOpen = false
        private var launchStarted = false
        private var host: ActivityScenario<MainActivity>? = null
        private var exposing = false
        private var installed = false
        private var started: Long? = null
        private val limit = 15_000_000_000L
        private var first: Throwable? = null

        fun launch(): ActivityScenario<MainActivity> {
            launchStarted = true
            return ActivityScenario.launch(MainActivity::class.java).also { host = it }
        }

        fun install(owner: ActivityScenario<MainActivity>, content: (MainActivity) -> Unit) {
            check(owner === host)
            exposing = true
            owner.onActivity { content(it) }
            installed = true
        }

        fun createSource(
            provider: android.content.ContentResolver, collection: Uri, values: ContentValues, bytes: ByteArray
        ): Uri {
            check(resolver == null)
            resolver = provider
            inserting = true
            media = provider.insert(collection, values)
            inserting = false
            val uri = requireNotNull(media) { "Compact insert returned no URI" }
            writerOpen = true
            val stream = provider.openOutputStream(uri, "wt")
            if (stream == null) {
                writerOpen = false
                error("Compact output stream absent")
            }
            try {
                stream.write(bytes)
            } catch (failure: Throwable) {
                unwind(failure)
                measured("failed write close") {
                    stream.close()
                    writerOpen = false
                }
                throw failure
            }
            stream.close()
            writerOpen = false
            return uri
        }

        // Producer completions may carry the same throwable through several cancellation paths.
        private fun contains(root: Throwable, target: Throwable): Boolean {
            val seen = java.util.IdentityHashMap<Throwable, Unit>()
            val stack = java.util.ArrayDeque<Throwable>()
            stack.addLast(root)
            while (!stack.isEmpty()) {
                val item = stack.removeLast()
                if (item === target) return true
                if (seen.put(item, Unit) != null) continue
                item.cause?.let(stack::addLast)
                item.suppressed.forEach(stack::addLast)
            }
            return false
        }

        private fun record(error: Throwable) {
            val prior = first
            if (prior == null) {
                first = error
                return
            }
            val seen = java.util.IdentityHashMap<Throwable, Unit>()
            val pending = java.util.ArrayDeque<Throwable>()
            pending.addLast(error)
            while (!pending.isEmpty()) {
                val item = pending.removeLast()
                if (seen.put(item, Unit) != null || contains(prior, item)) continue
                if (contains(item, prior)) {
                    // The wrapper would introduce a cycle. Keep its independent branches.
                    item.suppressed.reversed().forEach(pending::addLast)
                    item.cause?.let(pending::addLast)
                } else {
                    prior.addSuppressed(item)
                }
            }
        }

        fun unwind(error: Throwable) {
            if (started == null) started = System.nanoTime()
            record(error)
        }

        private fun elapsed() = System.nanoTime() - checkNotNull(started)
        private fun refuse(reason: String) = record(AssertionError("$route compact retirement $reason"))

        private fun <T : Any> measured(step: String, call: () -> T): T? {
            val before = elapsed()
            if (before >= limit) {
                refuse("$step not admitted elapsedNs=$before")
                return null
            }
            val result = try {
                call()
            } catch (failure: Throwable) {
                val returned = elapsed()
                record(failure)
                refuse("$step threw ${failure.javaClass.simpleName} elapsedNs=$returned late=${returned >= limit}")
                return null
            }
            val returned = elapsed()
            val outcome = when (result) {
                is com.greenezone.gzphotoeditor.ui.PhotoEditorProducerLifetime.Settlement -> {
                    result.failures.forEach(::record)
                    "terminal failures=${result.failures.size}"
                }
                is Unit -> "returned"
                else -> result.toString()
            }
            if (returned >= limit) {
                refuse("$step late result=$outcome elapsedNs=$returned")
                return null
            }
            return result
        }

        private fun settled(): Boolean {
            val scenario = host
            if (scenario == null && launchStarted) {
                refuse("launch did not return an Activity owner")
                return false
            }
            if (scenario != null && measured("Activity close") { scenario.close() } == null) return false
            val state = measured("producer state") { lifetime.state() } ?: return false
            if (!exposing) {
                if (!state.mounted && !state.sealed && state.pendingJobs == 0) return true
                refuse("unexpected exposure $state")
                return false
            }
            if (!state.mounted) {
                refuse("missing committed editor installed=$installed $state")
                return false
            }
            // Activity closure can leave a producer continuation queued on this rule's scheduler.
            data class ProgressSample(
                val index: Int,
                val beforeNs: Long,
                val returnedNs: Long,
                val state: com.greenezone.gzphotoeditor.ui.PhotoEditorProducerLifetime.State
            )
            var callbacks = 0
            var reads = 0
            var completed = 0
            var lastStartNs: Long? = null
            var firstRefusal: ProgressSample? = null
            var latestRefusal: ProgressSample? = null
            var lastCompleted: ProgressSample? = null
            val ready = measured("producer progress") {
                var last: com.greenezone.gzphotoeditor.ui.PhotoEditorProducerLifetime.State? = null
                val left = limit - elapsed()
                check(left > 0L) { "No time remaining for producer progress" }
                awaitProgress((left + 999_999L) / 1_000_000L) {
                    val before = elapsed()
                    callbacks++
                    lastStartNs = before
                    check(before < limit) { "Producer sample not admitted elapsedNs=$before last=$last" }
                    reads++
                    val sample = lifetime.state()
                    val returned = elapsed()
                    completed++
                    val observation = ProgressSample(completed, before, returned, sample)
                    lastCompleted = observation
                    var accepted = false
                    try {
                        check(returned < limit) { "Producer sample late elapsedNs=$returned state=$sample" }
                        check(sample.mounted) { "Producer mount lost $sample" }
                        last = sample
                        accepted = sample.sealed && sample.pendingJobs == 0
                        accepted
                    } finally {
                        if (!accepted) {
                            if (firstRefusal == null) firstRefusal = observation
                            latestRefusal = observation
                        }
                    }
                }
                val observed = last
                check(observed != null && observed.mounted && observed.sealed && observed.pendingJobs == 0) {
                    "Producer progress returned without readiness last=$observed"
                }
                observed
            }
            if (ready == null) {
                // measured already retained the original failure and the exact return time.
                refuse(
                    "producer progress initial=$state callbacks=$callbacks reads=$reads completed=$completed " +
                        "noSample=${lastCompleted == null} lastStartNs=$lastStartNs " +
                        "firstRefusal=$firstRefusal latestRefusal=$latestRefusal lastCompleted=$lastCompleted"
                )
                return false
            }
            val terminal = measured("producer settlement") {
                runBlocking {
                    val left = limit - elapsed()
                    check(left > 0L) { "No time remaining for editor producers" }
                    kotlinx.coroutines.withTimeoutOrNull((left + 999_999L) / 1_000_000L) {
                        check(elapsed() < limit) { "Editor settlement started late" }
                        lifetime.awaitSettlement()
                    } ?: error("Editor settlement timed out after $ready")
                }
            }
            if (terminal == null) return false
            val end = measured("terminal state") { lifetime.state() } ?: return false
            if (installed && end.mounted && end.sealed && end.pendingJobs == 0) return true
            refuse("incomplete exposure installed=$installed $end")
            return false
        }

        private fun retire() {
            if (!settled()) return
            if (inserting || writerOpen) {
                refuse("media unresolved inserting=$inserting writerOpen=$writerOpen")
                return
            }
            media?.let { uri ->
                val rows = measured("source delete") { checkNotNull(resolver).delete(uri, null, null) }
                if (rows != null && rows != 1) refuse("source delete expected=1 observed=$rows")
            }
            val names = synchronized(prefs) { prefs.toList() }
            names.forEachIndexed { index, name ->
                if (measured("preference $index delete") { target.deleteSharedPreferences(name) } == false)
                    refuse("preference $index delete expected=true observed=false")
            }
            rootPath?.let { path ->
                if (measured("fixture root delete") { path.toFile().deleteRecursively() } == false)
                    refuse("fixture root delete expected=true observed=false")
                val absent = measured("fixture root absence") {
                    Files.notExists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                }
                if (absent == false) refuse("fixture root absence expected=true observed=false")
            }
        }

        fun finish() {
            if (started == null) started = System.nanoTime()
            try {
                retire()
            } catch (failure: Throwable) {
                record(failure)
            }
            first?.let { throw it }
        }
    }

    private class WorkspaceFixture(
        private val target: Context, private val compact: CompactRetirement? = null
    ) : Closeable {
        private val root = Files.createTempDirectory(target.cacheDir.toPath(), "r04-route-")
            .also { compact?.rootPath = it }.toFile()
        private val files = File(root, "files").apply { check(mkdir()) }
        private val cache = File(root, "cache").apply { check(mkdir()) }
        private val prefs = compact?.prefs ?: Collections.synchronizedSet(mutableSetOf<String>())
        private val resolver = target.contentResolver
        private val ownedMedia = mutableListOf<Uri>()
        val storage = contextFor(target)
        val store = NativeWorkStore(storage)

        fun contextFor(base: Context): Context = object : ContextWrapper(base) {
            override fun getFilesDir(): File = files
            override fun getCacheDir(): File = cache
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val scoped = root.name + "-" + name
                prefs += scoped
                return super.getSharedPreferences(scoped, mode)
            }
        }

        fun createMedia(role: String, bytes: ByteArray, mime: String = "image/png"): Uri {
            val values = ContentValues().apply {
                val extension = if (mime == "image/tiff") ".tiff" else ".png"
                put(MediaStore.Images.Media.DISPLAY_NAME, "gz-r04-" + role + "-" + UUID.randomUUID() + extension)
                put(MediaStore.Images.Media.MIME_TYPE, mime)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val collection = if (mime == "image/tiff") MediaStore.Downloads.EXTERNAL_CONTENT_URI
                else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            if (compact != null) return compact.createSource(resolver, collection, values, bytes)
            val uri = requireNotNull(resolver.insert(collection, values))
            ownedMedia += uri
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            return uri
        }

        fun replaceOwnedMedia(uri: Uri, bytes: ByteArray) {
            check(uri in ownedMedia)
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
        }

        fun remove(uri: Uri) {
            assertEquals(1, resolver.delete(uri, null, null))
            check(ownedMedia.remove(uri))
        }

        fun createCalibration(bytes: ByteArray): Uri {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, "gz-lens-" + UUID.randomUUID() + ".json")
                put(MediaStore.Downloads.MIME_TYPE, "application/json")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
            ownedMedia += uri
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            return uri
        }

        fun read(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

        override fun close() {
            ownedMedia.forEach { resolver.delete(it, null, null) }
            synchronized(prefs) { prefs.forEach { target.deleteSharedPreferences(it) } }
            root.deleteRecursively()
        }
    }

    private fun texturePatchPng16(): ByteArray {
        val header = ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).use {
                it.writeInt(5)
                it.writeInt(5)
                it.write(byteArrayOf(16, 6, 0, 0, 0))
            }
        }
        val compressed = ByteArrayOutputStream()
        DataOutputStream(DeflaterOutputStream(compressed)).use { rows ->
            for (y in 0..4) {
                rows.writeByte(0)
                for (x in 0..4) {
                    val transparent = x == 1 && y == 1
                    val gray = when {
                        transparent -> 65_535
                        x in 1..3 && y in 1..3 -> 49_152
                        else -> 32_768
                    }
                    repeat(3) { rows.writeShort(gray) }
                    rows.writeShort(when {
                        transparent -> 0
                        x == 2 && y == 2 -> 32_769
                        else -> 65_535
                    })
                }
            }
        }
        return ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).use { png ->
                png.write(SIGNATURE)
                chunk(png, "IHDR", header.toByteArray())
                chunk(png, "sRGB", byteArrayOf(0))
                chunk(png, "IDAT", compressed.toByteArray())
                chunk(png, "IEND", ByteArray(0))
            }
        }.toByteArray()
    }

    private fun perspectiveGridPng(horizontal: Boolean, alpha: Int = 65_535, blueBand: Boolean = false): ByteArray {
        val header = ByteArrayOutputStream()
        DataOutputStream(header).use {
            it.writeInt(5)
            it.writeInt(5)
            it.write(byteArrayOf(16, 6, 0, 0, 0))
        }
        val compressed = ByteArrayOutputStream()
        DataOutputStream(DeflaterOutputStream(compressed)).use {
            for (y in 0..4) {
                it.writeByte(0)
                for (x in 0..4) {
                    val band = if (horizontal) y else x
                    it.writeShort(if (band < 2) 65_535 else 0)
                    it.writeShort(if (band == 2) 65_535 else 0)
                    it.writeShort(if (blueBand) (if (band >= 3) 65_535 else 0) else 32_769)
                    it.writeShort(alpha)
                }
            }
        }
        return ByteArrayOutputStream().also { png ->
            DataOutputStream(png).use {
                it.write(SIGNATURE)
                chunk(it, "IHDR", header.toByteArray())
                chunk(it, "sRGB", byteArrayOf(2))
                chunk(it, "IDAT", compressed.toByteArray())
                chunk(it, "IEND", byteArrayOf())
            }
        }.toByteArray()
    }

    private fun ordinaryDraftPng(red: Int): ByteArray {
        val header = ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).use {
                it.writeInt(5)
                it.writeInt(4)
                it.write(byteArrayOf(8, 6, 0, 0, 0))
            }
        }
        // Stored Deflate blocks keep the byte length fixed when the decoded samples change.
        val compressed = ByteArrayOutputStream()
        val deflater = Deflater(Deflater.NO_COMPRESSION)
        try {
            DataOutputStream(DeflaterOutputStream(compressed, deflater)).use {
                repeat(4) { _ ->
                    it.writeByte(0)
                    repeat(5) { _ ->
                        it.writeByte(red)
                        it.writeByte(64)
                        it.writeByte(96)
                        it.writeByte(255)
                    }
                }
            }
        } finally { deflater.end() }
        return ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).use {
                it.write(SIGNATURE)
                chunk(it, "IHDR", header.toByteArray())
                chunk(it, "sRGB", byteArrayOf(2))
                chunk(it, "IDAT", compressed.toByteArray())
                chunk(it, "IEND", byteArrayOf())
            }
        }.toByteArray()
    }

    private fun compactToneSource(depth: Int): ByteArray {
        val edge = 16
        // Four equally weighted opaque gray bands give fixed low, middle and high percentiles.
        val bands = intArrayOf(16, 32, 64, 160)
        val header = ByteArrayOutputStream()
        DataOutputStream(header).use {
            it.writeInt(edge)
            it.writeInt(edge)
            it.write(byteArrayOf(depth.toByte(), 2, 0, 0, 0))
        }
        val compressed = ByteArrayOutputStream()
        DataOutputStream(DeflaterOutputStream(compressed)).use { output ->
            repeat(edge) {
                output.writeByte(0)
                for (x in 0 until edge) {
                    val gray = bands[x / 4]
                    repeat(3) {
                        if (depth == 16) output.writeShort(gray * 257) else output.writeByte(gray)
                    }
                }
            }
        }
        return ByteArrayOutputStream().also {
            DataOutputStream(it).use { png ->
                png.write(SIGNATURE)
                chunk(png, "IHDR", header.toByteArray())
                chunk(png, "sRGB", byteArrayOf(0))
                chunk(png, "IDAT", compressed.toByteArray())
                chunk(png, "IEND", byteArrayOf())
            }
        }.toByteArray()
    }

    private fun sourcePng(depth: Int, intent: Byte = 2): ByteArray {
        val samples = intArrayOf(
            32_768, 0, 65_535, 0,
            32_769, 1, 2_047, 32_769,
            32_770, 2_048, 65_535, 65_535
        )
        val header = ByteArrayOutputStream()
        DataOutputStream(header).use {
            it.writeInt(3)
            it.writeInt(1)
            it.write(byteArrayOf(depth.toByte(), 6, 0, 0, 0))
        }
        val compressed = ByteArrayOutputStream()
        DataOutputStream(DeflaterOutputStream(compressed)).use {
            it.writeByte(0)
            for (sample in samples) {
                if (depth == 16) it.writeShort(sample) else it.writeByte(sample ushr 8)
            }
        }
        val png = ByteArrayOutputStream()
        DataOutputStream(png).use {
            it.write(SIGNATURE)
            chunk(it, "IHDR", header.toByteArray())
            chunk(it, "sRGB", byteArrayOf(intent))
            chunk(it, "IDAT", compressed.toByteArray())
            chunk(it, "IEND", byteArrayOf())
        }
        return png.toByteArray()
    }

    private fun chunk(writer: DataOutputStream, name: String, body: ByteArray) {
        val type = name.toByteArray(Charsets.US_ASCII)
        writer.writeInt(body.size)
        writer.write(type)
        writer.write(body)
        writer.writeInt(CRC32().apply { update(type); update(body) }.value.toInt())
    }

    private fun assertPrecisionOutput(
        bytes: ByteArray,
        expected: IntArray = intArrayOf(
            44_947, 0, 65_535, 0, 44_948, 2, 3_893, 32_769, 44_950, 3_894, 65_535, 65_535
        ),
        intent: Byte = 2,
        width: Int = 3,
        height: Int = 1
    ) {
        val actual = readPrecisionOutput(bytes, intent, width, height)
        assertEquals(actual.size, expected.size)
        val stride = width * 4
        for (row in 0 until height) {
            val start = row * stride
            assertArrayEquals("PNG16 row $row", expected.copyOfRange(start, start + stride),
                actual.copyOfRange(start, start + stride))
        }
    }

    private fun readPrecisionOutput(bytes: ByteArray, intent: Byte, width: Int, height: Int): IntArray {
        val compressed = ByteArrayOutputStream()
        val chunks = mutableListOf<String>()
        DataInputStream(bytes.inputStream()).use { reader ->
            assertArrayEquals(SIGNATURE, ByteArray(8).also { reader.readFully(it) })
            while (true) {
                val size = reader.readInt()
                assertTrue(size in 0..1_024)
                val kind = ByteArray(4).also { reader.readFully(it) }
                val data = ByteArray(size).also { reader.readFully(it) }
                assertEquals(CRC32().apply { update(kind); update(data) }.value.toInt(), reader.readInt())
                val name = String(kind, Charsets.US_ASCII)
                chunks += name
                when (name) {
                    "IHDR" -> DataInputStream(data.inputStream()).use {
                        assertEquals(width, it.readInt())
                        assertEquals(height, it.readInt())
                        assertArrayEquals(byteArrayOf(16, 6, 0, 0, 0), ByteArray(5).also { b -> it.readFully(b) })
                    }
                    "sRGB" -> assertArrayEquals(byteArrayOf(intent), data)
                    "gAMA" -> DataInputStream(data.inputStream()).use { assertEquals(45_455, it.readInt()) }
                    "IDAT" -> compressed.write(data)
                    "IEND" -> {
                        assertEquals(0, size)
                        assertEquals(-1, reader.read())
                        break
                    }
                    else -> error("Unexpected chunk " + name)
                }
            }
        }
        assertEquals(listOf("IHDR", "sRGB", "gAMA", "IDAT", "IEND"), chunks)
        return DataInputStream(InflaterInputStream(compressed.toByteArray().inputStream())).use { pixels ->
            val rowSamples = width * 4
            val result = IntArray(rowSamples * height)
            for (row in 0 until height) {
                assertEquals(0, pixels.readUnsignedByte())
                for (column in 0 until rowSamples) result[row * rowSamples + column] = pixels.readUnsignedShort()
            }
            assertEquals(-1, pixels.read())
            result
        }
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private companion object {
        const val PROCESS_TAG = "GzR04PrecisionProcess"
        const val PROJECT = "Precision route fixture"
        val EXPOSURE = EditDocument(grade = Grade(exposure = 1f))
        val SENTINEL = byteArrayOf(11, 21, 31, 41)
        val SIGNATURE = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
    }
}
