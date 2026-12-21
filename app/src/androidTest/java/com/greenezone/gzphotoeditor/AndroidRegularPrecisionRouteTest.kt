package com.greenezone.gzphotoeditor

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Process
import android.provider.MediaStore
import android.util.Log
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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
        for (native in listOf(false, true)) {
            val route = if (native) "Native" else "Ordinary"
            WorkspaceFixture(target).use { fixture ->
                val bytes = compactToneSource(if (native) 16 else 8)
                val source = fixture.createMedia("compact-tone", bytes)
                val identity = if (native) RegularPrecisionSource.Identity(sha256(bytes), bytes.size.toLong(), 16, 16)
                    else null
                val pickers = EditorPickers()
                ActivityScenario.launch(MainActivity::class.java).use { host ->
                    val hostTag = "compact-adjustment-host"
                    val controlsTag = "regular-compact-controls"
                    val summary = hasTestTag("regular-adjustment-summary")
                    var mountedDensity = 0f
                    var mountedFontScale = 0f
                    host.onActivity { activity ->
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
                                    Box(Modifier.requiredSize(320.dp, 360.dp).testTag(hostTag)) {
                                        PhotoEditorScreen(recoverStandaloneRegular = true)
                                    }
                                }
                            }
                        }
                    }

                    val open = if (native) "Open 16-bit PNG…" else "New Photo"
                    compose.onNodeWithTag("workspace-options").assertIsDisplayed().assertIsEnabled()
                        .performTouchInput { click(center) }
                    val command = compose.onNodeWithText(open, substring = false)
                    if (!command.isDisplayed()) command.performScrollTo()
                    command.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    compose.waitUntil(15_000) { pickers.photoReady }
                    compose.runOnIdle { pickers.deliverPhoto(source) }
                    val initial = awaitRegular(fixture.store) {
                        it.uri == source && it.precision == identity && it.document == EditDocument()
                    }
                    waitText("Media opened")

                    val compact = compose.onNodeWithTag(hostTag).fetchSemanticsNode().boundsInRoot
                    val (density, fontScale) = compose.runOnIdle { mountedDensity to mountedFontScale }
                    assertEquals("$route width", 320f * density, compact.width, 1f)
                    assertEquals("$route height", 360f * density, compact.height, 1f)
                    assertEquals("$route font scale", 2f, fontScale, 0f)
                    val minTouch = 48f * density

                    fun reachable(
                        label: String,
                        target: SemanticsNodeInteraction,
                        requireUnclipped: Boolean = false
                    ): Rect {
                        target.performScrollTo().assertIsDisplayed().assertIsEnabled()
                        val node = target.fetchSemanticsNode()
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
                        val next = awaitRegular(fixture.store) {
                            it.ownerId == initial.ownerId && it.contentRevision == previous.contentRevision + 1 &&
                                it.document == expected
                        }
                        assertEquals(initial.uri, next.uri)
                        assertEquals(initial.sourceId, next.sourceId)
                        assertEquals(initial.sourceRevision, next.sourceRevision)
                        assertEquals(initial.precision, next.precision)
                        assertEquals(initial.precisionFormat, next.precisionFormat)
                        assertEquals(initial.ordinaryOriginalProof, next.ordinaryOriginalProof)
                        assertEquals(initial.savedRef, next.savedRef)
                        assertEquals(initial.entry, next.entry)
                        assertEquals(initial.clean, next.clean)
                        return next
                    }

                    if (!native) {
                        val strip = hasTestTag("photo-tools")
                        val dock = hasTestTag(controlsTag)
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
                        val colorTop = compose.onNode(hasText("Auto white balance", substring = false) and
                            hasAnyAncestor(dock))
                        compose.waitUntil("the Color controls open at the top", 15_000) {
                            val range = scrollRange()
                            range.maxValue() > 0f && range.value() == 0f && colorTop.isDisplayed()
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
                    undo.performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    val afterEdgeUndo = revision(edge, initial.document)
                    assertEquals(neutral.history.undo, afterEdgeUndo.history.undo)
                    assertEquals(listOf(edgeDocument), afterEdgeUndo.history.redo)

                    readable("Auto tone", controls)
                    pointer("Auto tone", auto)
                    waitText("Auto tone applied")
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
                        val detailRail = horizontalScroll and hasAnyAncestor(controls) and hasAnyDescendant(
                            textInChip(defaultChoice) or textInChip(adjacent) or textInChip(label)
                        )
                        fun chipWith(value: String) = hasClickAction() and hasAnyDescendant(textInChip(value)) and
                            hasAnyAncestor(detailRail)

                        compose.waitUntil(15_000) {
                            val selected = compose.onAllNodes(chipWith(defaultChoice) and isSelected(), useUnmergedTree = true)
                            selected.fetchSemanticsNodes().size == 1
                        }
                        val detail = awaitRegular(fixture.store) { state ->
                            state.ownerId == toned.ownerId && state.viewport?.let {
                                it.tool == EditTab.DETAIL.name && it.developTarget == null
                            } == true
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
                        val dockBounds = compose.onNodeWithTag(controlsTag).fetchSemanticsNode().boundsInRoot
                        val rowBounds = rail.fetchSemanticsNode().boundsInRoot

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

                        val viewport = compact.intersect(dockBounds)
                        val hit = scrollClip(chipNode, chipNode.touchBoundsInRoot.intersect(viewport))
                        val siblingHit = scrollClip(siblingNode, siblingNode.touchBoundsInRoot.intersect(viewport))
                        assertFalse("Ordinary $adjacent must have a visible effective touch area", siblingHit.isEmpty)
                        assertTrue("Ordinary $label needs a reachable 48dp target; hit=$hit row=$rowBounds",
                            hit.width + 1f >= minTouch && hit.height + 1f >= minTouch)
                        assertFalse("Ordinary $label and $adjacent effective hit bounds overlap: $hit and $siblingHit",
                            hit.overlaps(siblingHit))
                        val root = compose.onRoot()
                        val rootBounds = root.fetchSemanticsNode().boundsInRoot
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

                        root.performTouchInput { click(point - rootBounds.topLeft) }
                        compose.waitUntil(15_000) {
                            compose.onAllNodes(chipWith(label) and isSelected(), useUnmergedTree = true)
                                .fetchSemanticsNodes().size == 1
                        }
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
                        val selected = awaitRegular(fixture.store) {
                            it.ownerId == detail.ownerId && it.viewport == afterViewport
                        }
                        assertEquals(detail.copy(viewport = afterViewport), selected)
                        assertPrecisionSourceBytes(source, bytes)
                    }
                }
            }
        }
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

            run {
                val activeFixture = WorkspaceFixture(target)
                val source = activeFixture.createMedia("ordinary-active-source", originalBytes)
                val exact = activeFixture.createMedia("ordinary-active-alternate", originalBytes)
                assertNotEquals(source, exact)
                val name = "Active ordinary draft"
                fun mountActive(
                    scenario: ActivityScenario<MainActivity>,
                    pickers: EditorPickers,
                    beforePublication: suspend () -> Unit = {}
                ) {
                    scenario.onActivity { activity ->
                        val isolatedContext = activeFixture.contextFor(activity)
                        activity.setContent {
                            CompositionLocalProvider(
                                LocalContext provides isolatedContext,
                                LocalActivityResultRegistryOwner provides pickers
                            ) {
                                MaterialTheme(colorScheme = darkColorScheme()) {
                                    PhotoEditorScreen(
                                        recoverStandaloneRegular = true,
                                        beforeNativeOpenPublication = beforePublication
                                    )
                                }
                            }
                        }
                    }
                }
                val seedPicker = EditorPickers()
                val (saved, activeDraft) = ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    mountActive(scenario, seedPicker)
                    waitText("Choose Options → New Photo to begin.")
                    openPhoto("New Photo", seedPicker, source)
                    val entry = awaitRegular(activeFixture.store) {
                        it.uri == source && it.ordinaryOriginalProof == originalProof && it.precision == null
                    }
                    compose.waitUntil(15_000) {
                        compose.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().size == 1
                    }
                    tap("Options")
                    tap("Save project")
                    waitText("Save editable project")
                    val nameField = hasSetTextAction() and hasAnyAncestor(isDialog())
                    compose.onNode(nameField).assertIsDisplayed().assertIsEnabled().performTextReplacement(name)
                    val exactName = SemanticsMatcher.expectValue(
                        SemanticsProperties.EditableText, androidx.compose.ui.text.AnnotatedString(name)
                    )
                    compose.waitUntil(15_000) {
                        compose.onAllNodes(nameField and exactName).fetchSemanticsNodes().size == 1
                    }
                    compose.onNode(nameField).assert(exactName)
                    val save = hasText("Save", substring = false) and hasAnyAncestor(isDialog())
                    compose.onNode(save).assertIsDisplayed().assertIsEnabled().performClick()
                    waitText("Project saved on your phone")
                    val named = requireNotNull(ProjectStore.loadNamed(activeFixture.storage, name))
                    assertEquals(source, named.content.image)
                    assertEquals(neutral, named.content.document)
                    awaitRegular(activeFixture.store) {
                        it.ownerId == entry.ownerId && it.savedRef == named.project && it.clean == neutral
                    }
                    compose.onNodeWithTag("photo-tools").performScrollToNode(hasText("Light", substring = false))
                    tap("Light")
                    awaitMountedExposure(entry.ownerId)
                    compose.onNodeWithContentDescription("Adjust Exposure", substring = false)
                        .assertIsEnabled().performSemanticsAction(SemanticsActions.SetProgress) { set ->
                            assertTrue(set(1f))
                        }
                    exposureValue("+1.00")
                    val acknowledged = awaitRegular(activeFixture.store) {
                        it.ownerId == entry.ownerId && it.document == edited && it.viewport?.tool == "LIGHT"
                    }
                    assertEquals(originalProof, acknowledged.ordinaryOriginalProof)
                    assertEquals(named.project, acknowledged.savedRef)
                    assertEquals(neutral, acknowledged.clean)
                    assertEquals(EditHistory(undo = listOf(neutral)), acknowledged.history)
                    named to acknowledged
                }

                val files = activeFixture.storage.filesDir
                val workRoot = File(files, "native-work-v1")
                val catalogFile = File(workRoot, "catalog.json")
                fun rawNamed(): Map<String, List<Byte>> {
                    val directory = File(files, "gz-photo-projects-v2")
                    return directory.walkTopDown().filter { it.isFile }
                        .associate { it.relativeTo(directory).invariantSeparatorsPath to it.readBytes().toList() }
                        .also { check(it.isNotEmpty()) }
                }
                fun rawCatalog(): Map<String, List<Byte>?> =
                    listOf("", ".bak", ".new", ".save-pending", ".save-pending.bak", ".save-pending.new",
                        ".save-previous", ".save-previous.bak").associateWith { suffix ->
                        File(catalogFile.path + suffix).takeIf { it.isFile }?.readBytes()?.toList()
                    }.also { check(it[""]?.isNotEmpty() == true) }

                fun rawSource() {
                    assertArrayEquals(changedBytes, activeFixture.read(source))
                    assertArrayEquals(originalBytes, activeFixture.read(exact))
                }

                data class RawActive(
                    val catalog: Map<String, List<Byte>?>,
                    val catalogRevision: Long,
                    val activeRevision: Long,
                    val manifestKey: String,
                    val manifest: List<Byte>,
                    val records: Map<String, List<Byte>>
                )
                fun rawActive(): RawActive {
                    val catalog = rawCatalog()
                    val index = JSONObject(String(requireNotNull(catalog[""]).toByteArray(), Charsets.UTF_8))
                    val active = index.getJSONObject("active")
                    val key = active.getString("manifest")
                    val contentAddress = Regex("[0-9a-f]{64}")
                    check(key.matches(contentAddress))
                    val manifest = File(workRoot, "manifests/$key.json").readBytes()
                    assertEquals(key, NamedProjectIdentity.version(manifest))
                    val manifestObject = JSONObject(String(manifest, Charsets.UTF_8))
                    assertEquals(0, manifestObject.getJSONArray("derivatives").length())
                    val recordList = manifestObject.getJSONArray("records")
                    val recordKeys = List(recordList.length()) { offset ->
                        val digest = recordList.get(offset)
                        check(digest is String && digest.matches(contentAddress))
                        digest
                    }
                    check(recordKeys.isNotEmpty() && recordKeys.toSet().size == recordKeys.size)
                    val records = recordKeys.associateWith { digest ->
                        val file = File(workRoot, "records/$digest.raw")
                        check(file.isFile) { "A committed ordinary checkpoint record is absent" }
                        val bytes = file.readBytes()
                        assertEquals(digest, NamedProjectIdentity.version(bytes))
                        bytes.toList()
                    }
                    return RawActive(catalog, index.getLong("revision"),
                        active.getLong("revision"), key, manifest.toList(), records)
                }

                val originalAuthority = rawActive()
                val oldNamedBytes = rawNamed()
                val activeCatalog = runBlocking { required(activeFixture.store.recover()) }
                val originalRef = requireNotNull(activeCatalog.active).ref
                val originalWork = runBlocking { required(activeFixture.store.load(originalRef)).state }
                assertEquals(activeDraft, originalWork.regular)
                assertEquals(activeCatalog.revision, originalAuthority.catalogRevision)
                assertEquals(originalRef.revision, originalAuthority.activeRevision)
                assertEquals(originalAuthority, rawActive())
                assertEquals(oldNamedBytes, rawNamed())
                assertArrayEquals(originalBytes, activeFixture.read(source))
                activeFixture.replaceOwnedMedia(source, changedBytes)
                rawSource()
                assertDecodes(activeFixture.read(source), 208)

                val recoveryTitle = "Working photo needs its original"
                val chooseExact = hasText("Choose exact original", substring = false)
                fun awaitChoice() {
                    waitText(recoveryTitle)
                    compose.waitUntil(15_000) { compose.onAllNodes(chooseExact).fetchSemanticsNodes().size == 1 }
                    compose.onNode(chooseExact).assertIsDisplayed().assertIsEnabled()
                }
                fun chooseActive(pickers: EditorPickers, result: Uri?) {
                    awaitChoice()
                    compose.onNode(chooseExact).performClick()
                    compose.waitUntil(15_000) { pickers.originalReady }
                    compose.runOnIdle { pickers.deliverOriginal(result) }
                }
                fun assertPreserved(expected: RawActive) {
                    assertEquals(expected, rawActive())
                    assertEquals(oldNamedBytes, rawNamed())
                    rawSource()
                }

                suspend fun capturePublication(job: java.util.concurrent.atomic.AtomicReference<kotlinx.coroutines.Job>) {
                    val operation = checkNotNull(kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job])
                    check(job.compareAndSet(null, operation))
                }
                fun awaitRelinkOutcome(
                    job: java.util.concurrent.atomic.AtomicReference<kotlinx.coroutines.Job>, notice: String
                ) {
                    compose.waitUntil(15_000) {
                        job.get()?.isCompleted == true &&
                            compose.onAllNodesWithText(notice, substring = false).fetchSemanticsNodes().size == 1
                    }
                    check(job.get()?.isCancelled == false)
                    compose.onNodeWithText(notice, substring = false).assertIsDisplayed()
                }

                val stalePublication = java.util.concurrent.atomic.AtomicReference<kotlinx.coroutines.Job>()
                val pausedPickers = EditorPickers(ordinaryOriginalMime = arrayOf("image/*", "application/octet-stream"))
                val (competing, competingAuthority) = ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    val permission = kotlinx.coroutines.CompletableDeferred<Unit>()
                    try {
                        mountActive(scenario, pausedPickers) {
                            capturePublication(stalePublication)
                            permission.await()
                        }
                        awaitChoice()
                        assertPreserved(originalAuthority)
                        chooseActive(pausedPickers, null)
                        awaitChoice()
                        assertNull(stalePublication.get())
                        assertPreserved(originalAuthority)
                        chooseActive(pausedPickers, source)
                        waitText("The file could not be verified as the exact original. The working photo is unchanged.")
                        awaitChoice()
                        assertNull(stalePublication.get())
                        assertPreserved(originalAuthority)

                        chooseActive(pausedPickers, exact)
                        compose.waitUntil(15_000) { stalePublication.get() != null }
                        val heldPublication = checkNotNull(stalePublication.get())
                        check(heldPublication.isActive)
                        assertPreserved(originalAuthority)
                        val competingCatalog = runBlocking {
                            val lease = required(activeFixture.store.prepare(originalWork))
                            try {
                                required(activeFixture.store.acknowledge(activeCatalog.revision, lease, null))
                            } finally {
                                activeFixture.store.release(lease)
                            }
                        }
                        val competingRef = requireNotNull(competingCatalog.active).ref
                        assertEquals(originalRef.id, competingRef.id)
                        assertNotEquals(originalRef, competingRef)
                        assertTrue(competingCatalog.revision > activeCatalog.revision)
                        val competingAuthority = rawActive()
                        assertEquals(competingCatalog.revision, competingAuthority.catalogRevision)
                        assertEquals(competingRef.revision, competingAuthority.activeRevision)
                        assertNotEquals(originalAuthority, competingAuthority)
                        assertPreserved(competingAuthority)
                        check(heldPublication.isActive)
                        check(permission.complete(Unit))
                        awaitRelinkOutcome(stalePublication, "This working photo changed. Reopen the editor to try again.")
                        assertPreserved(competingAuthority)
                        assertEquals(originalWork, runBlocking { required(activeFixture.store.load(competingRef)).state })
                        competingCatalog to competingAuthority
                    } finally {
                        permission.cancel()
                    }
                }

                val freshPublication = java.util.concurrent.atomic.AtomicReference<kotlinx.coroutines.Job>()
                val currentPickers = EditorPickers(ordinaryOriginalMime = arrayOf("image/*", "application/octet-stream"))
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    mountActive(scenario, currentPickers) { capturePublication(freshPublication) }
                    awaitChoice()
                    assertPreserved(competingAuthority)
                    chooseActive(currentPickers, exact)
                    awaitRelinkOutcome(freshPublication, "Original relinked. Working photo restored.")
                    val repairedAuthority = rawActive()
                    assertNotEquals(competingAuthority, repairedAuthority)
                    assertEquals(oldNamedBytes, rawNamed())
                    rawSource()
                    val recovered = awaitRegular(activeFixture.store) {
                        it.ownerId == activeDraft.ownerId && it.uri == exact
                    }
                    assertEquals(activeDraft.copy(uri = exact), recovered)
                    awaitMountedExposure(activeDraft.ownerId)
                    exposureValue("+1.00")
                    compose.onNodeWithContentDescription("Undo").assertIsEnabled()
                    val repairedCatalog = runBlocking { required(activeFixture.store.recover()) }
                    assertEquals(originalRef.id, repairedCatalog.active?.ref?.id)
                    assertEquals(competing.drafts, repairedCatalog.drafts)
                    assertTrue(repairedCatalog.revision > competing.revision)
                    assertEquals(saved, ProjectStore.loadNamed(activeFixture.storage, name))
                    assertEquals(oldNamedBytes, rawNamed())
                    rawSource()

                    tap("Options")
                    tap("Save project")
                    waitText("Project saved on your phone")
                    val updatedBytes = rawNamed()
                    assertNotEquals(oldNamedBytes, updatedBytes)
                    rawSource()
                    val updated = requireNotNull(ProjectStore.loadNamed(activeFixture.storage, name))
                    assertEquals(saved.project.id, updated.project.id)
                    assertEquals(exact, updated.content.image)
                    assertEquals(edited, updated.content.document)
                    awaitRegular(activeFixture.store) {
                        it.ownerId == activeDraft.ownerId && it.uri == exact &&
                            it.savedRef == updated.project && it.clean == edited
                    }
                    assertEquals(updatedBytes, rawNamed())
                    rawSource()
                }

                // A failure can leave a late picker result or native resource release in flight.
                // Only the completed path takes custody back from both observed relink operations.
                check(stalePublication.get()?.isCompleted == true && freshPublication.get()?.isCompleted == true)
                activeFixture.close()
            }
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

    private class WorkspaceFixture(private val target: Context) : Closeable {
        private val root = Files.createTempDirectory(target.cacheDir.toPath(), "r04-route-").toFile()
        private val files = File(root, "files").apply { check(mkdir()) }
        private val cache = File(root, "cache").apply { check(mkdir()) }
        private val prefs = Collections.synchronizedSet(mutableSetOf<String>())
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
