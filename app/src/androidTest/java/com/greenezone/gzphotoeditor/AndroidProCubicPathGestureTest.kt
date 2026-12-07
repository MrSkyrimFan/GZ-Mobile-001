package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProCubicPathGestureTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val canvas get() = rule.onNodeWithTag("pro-canvas")
    private val resolver get() = rule.activity.contentResolver

    private class Work(val context: Context, val name: String) {
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val document = mutableStateOf(ProDocument())
        val session = mutableStateOf(ProWorkspaceSession())
        var destination: Uri? = null
        var outputPickers = 0
    }

    private data class Snapshot(val document: ProDocument, val session: ProWorkspaceSession) {
        val layer get() = document.layers.single()
        val path get() = checkNotNull(layer.cubicPath)
        val first get() = path.contours.single().nodes.first()
    }

    @Test fun blankCanvasCubicEditsRealPixelsAndReopensAsTheSameEditablePath() = withWork { work, owned ->
        option("New Canvas")
        rule.waitUntil(15_000) { work.document.value.canvasSize != null }
        assertTrue(snapshot(work).document.layers.isEmpty())
        rule.openProTool("Canvas")
        tag("pro-blank-canvas-size")
        val edgeText = EDGE.toString()
        for (tag in listOf("pro-canvas-width", "pro-canvas-height")) {
            val field = rule.onNode(hasTestTag(tag) and hasAnyAncestor(isDialog()))
            field.assertIsDisplayed().assertIsEnabled().performSemanticsAction(SemanticsActions.SetText) {
                assertTrue(it(AnnotatedString(edgeText)))
            }
            field.assertTextContains(edgeText, substring = false)
        }
        rule.onNode(hasText("Apply canvas size", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.document.value.canvasSize == ProPixelSize(EDGE, EDGE) }
        text("Transparent", scroll = true)
        rule.waitUntil(15_000) { work.document.value.background == ProBackground.TRANSPARENT }
        val blank = snapshot(work).document
        assertEquals(16, JSONObject(ProStore.encode(blank)).getInt("version"))
        assertTrue(blank.layers.isEmpty())

        rule.openProTool("Layers")
        text("+ Add layer", scroll = true)
        tag("pro-add-cubic-path")
        val initial = snapshot(work)
        assertEquals(ProLayerKind.SHAPE, initial.layer.kind)
        assertEquals("", initial.layer.uri)
        assertEquals(initial.layer.layerId, initial.path.layerId)
        assertEquals(ProPixelSize(EDGE, EDGE), initial.path.referenceSize)
        assertFalse(initial.path.contours.single().closed)
        assertEquals(ProGeometryPoint(.10, .05), initial.first.outgoing)

        val before = export(work, owned, chooseFormat = true)
        // For the initial cubic, local y at t=.5 is .225, so center x=64 and artboard y=41.12.
        assertEquals(STROKE, before[41 * EDGE + 64])
        assertEquals(0, before[60 * EDGE + 64])

        tag("pro-cubic-edit-nodes")
        val first = initial.first.id
        rule.onNodeWithTag("pro-cubic-node-$first").assertIsSelected()
        tag("pro-cubic-part-outgoing")
        clickFramePoint(.10f, .65f)
        rule.waitUntil(15_000) { work.document.value.layers.single().cubicPath != initial.path }
        val bent = snapshot(work)
        assertCheckpoint(initial, bent)
        assertEquals(initial.path.id, bent.path.id)
        assertEquals(initial.first.id, bent.first.id)
        assertEquals(initial.first.anchor, bent.first.anchor)
        assertEquals(initial.path.contours.single().nodes.last(), bent.path.contours.single().nodes.last())
        val control = checkNotNull(bent.first.outgoing)
        assertEquals(.10, control.x, .02)
        assertEquals(.65, control.y, .02)
        val moved = export(work, owned, chooseFormat = false)
        // Moving just the first outgoing handle by .60 adds .225 to the midpoint y.
        assertEquals(STROKE, moved[60 * EDGE + 64])
        assertEquals(0, moved[41 * EDGE + 64])

        history("Undo")
        rule.waitUntil(15_000) { work.document.value == initial.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == bent.document }

        tag("pro-cubic-closed")
        tag("pro-cubic-fill")
        val filled = snapshot(work)
        assertTrue(filled.path.contours.single().closed)
        assertEquals(FILL, filled.path.style.fillArgb)
        val savedPixels = export(work, owned, chooseFormat = false)
        assertEquals(FILL, savedPixels[72 * EDGE + 64])
        assertEquals(0, Color.alpha(savedPixels[10 * EDGE + 10]))

        option("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(work.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        waitText("Editable Pro project saved")
        val saved = checkNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(filled.document, saved.content.document)
        val wire = JSONObject(ProStore.encode(saved.content.document))
        assertEquals(18, wire.getInt("version"))
        assertEquals(filled.path.id, wire.getJSONArray("layers").getJSONObject(0)
            .getJSONObject("cubicPath").getString("id"))
        val invalidOwner = JSONObject(wire.toString())
        invalidOwner.getJSONArray("layers").getJSONObject(0).getJSONObject("cubicPath")
            .put("layer", "16000000-0000-4000-8000-000000000001")
        assertNull(ProStore.decode(invalidOwner.toString()))

        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        text(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == saved.content.document && work.session.value.saveTarget.savedRef == saved.project
        }
        assertArrayEquals(savedPixels, export(work, owned, chooseFormat = true))
        val reopened = snapshot(work)
        rule.openProTool("Shapes")
        tag("pro-cubic-edit-nodes")
        rule.onNodeWithTag("pro-cubic-node-$first").assertIsSelected()
        tag("pro-cubic-part-outgoing")
        moveFramePoint(.10f, .65f, .25f, .16f)
        rule.waitUntil(15_000) { work.document.value.layers.single().cubicPath != reopened.path }
        val editedAgain = snapshot(work)
        assertCheckpoint(reopened, editedAgain)
        assertEquals(reopened.path.id, editedAgain.path.id)
        assertEquals(first, editedAgain.first.id)
        val revised = checkNotNull(editedAgain.first.outgoing)
        assertEquals(.25, revised.x, .02)
        assertEquals(.16, revised.y, .02)
        assertEquals(filled.path.style, editedAgain.path.style)
        assertTrue(work.outputPickers >= 4)
    }

    @Test fun vectorGradientFollowsTheClosedPathThroughActualExportAndNamedOpen() = withWork { work, owned ->
        val size = ProPixelSize(EDGE, EDGE)
        fun id(n: Int) = "be172000-0000-4000-8000-" + n.toString().padStart(12, '0')
        fun point(n: Int, x: Int, y: Int) = ProCubicNode(id(n), ProGeometryPoint(x / 128.0, y / 128.0))
        val contour = ProCubicContour(id(3), true,
            listOf(point(11, 24, 24), point(12, 104, 24), point(13, 104, 104), point(14, 24, 104)))
        val stroke = ProVectorStroke(Color.GREEN, 2.0)
        val path = ProCubicPath(id(2), id(1), size, listOf(contour), ProVectorStyle(fillArgb = Color.RED, stroke = stroke))
        val layer = ProLayer("", name = "Gradient path", scale = (1.0 / .65).toFloat(), kind = ProLayerKind.SHAPE,
            layerId = id(1), cubicPath = path)
        val initial = ProDocument(listOf(layer), background = ProBackground.TRANSPARENT, canvasSize = size)
        val sourceName = "Solid path fixture"
        assertTrue(ProStore.save(work.context, sourceName, initial))
        assertEquals(18, JSONObject(ProStore.encode(initial)).getInt("version"))
        option("Open project…")
        waitText(sourceName)
        text(sourceName, scroll = true)
        rule.waitUntil(15_000) { work.document.value == initial && work.session.value.saveTarget.savedRef?.name == sourceName }
        rule.openProTool("Shapes")
        val before = snapshot(work)

        fun fadeEnd() {
            tag("pro-gradient-end")
            rule.onNodeWithTag("pro-gradient-opacity").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(0f)) }
        }
        tag("pro-cubic-gradient-fill")
        rule.onNodeWithTag("pro-gradient-preview").assertExists()
        fadeEnd()
        tag("pro-gradient-cancel")
        val canceled = snapshot(work)
        assertEquals(before.document, canceled.document)
        assertEquals(before.session.history, canceled.session.history)

        tag("pro-cubic-gradient-fill")
        tag("pro-gradient-vertical")
        fadeEnd()
        tag("pro-gradient-apply")
        rule.waitUntil(15_000) { work.document.value.layers.single().cubicPath?.style?.gradientFill != null }
        val authored = snapshot(work)
        assertCheckpoint(before, authored)
        val gradient = requireNotNull(authored.path.style.gradientFill)
        assertEquals(Color.RED, gradient.startArgb)
        assertEquals(0, Color.alpha(gradient.endArgb))
        assertEquals(90, gradient.angleDegrees)
        assertNull(authored.path.style.fillArgb)
        assertEquals(stroke, authored.path.style.stroke)
        assertEquals(path.contours, authored.path.contours)
        assertEquals(path.id, authored.path.id)
        assertEquals(path.layerId, authored.path.layerId)

        history("Undo")
        rule.waitUntil(15_000) { work.document.value == before.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == authored.document }
        val png = export(work, owned, chooseFormat = true)
        fun verifyPixel(x: Int, y: Int, expectedAlpha: Int, pixels: IntArray) {
            val actual = pixels[y * EDGE + x]
            assertTrue("Gradient alpha at ($x, $y)", kotlin.math.abs(Color.alpha(actual) - expectedAlpha) <= 3)
            assertEquals(255, Color.red(actual))
            assertEquals(0, Color.blue(actual))
        }
        verifyPixel(64, 32, 228, png)
        verifyPixel(64, 64, 126, png)
        verifyPixel(64, 96, 24, png)
        assertEquals(Color.GREEN, png[64 * EDGE + 24])
        assertEquals(0, png[10 * EDGE + 10])

        option("Save project as…")
        val saveAsName = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
        saveAsName.performTextReplacement(work.name)
        saveAsName.assertTextContains(work.name, substring = false)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(work.name, saved.project.name)
        assertEquals(authored.document, saved.content.document)
        assertEquals(41, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        waitText(work.name)
        text(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == authored.document && work.session.value.saveTarget.savedRef == saved.project
        }
        assertArrayEquals(png, export(work, owned, chooseFormat = true))
        rule.openProTool("Shapes")
        val reopened = snapshot(work)
        tag("pro-cubic-gradient-fill")
        tag("pro-gradient-horizontal")
        tag("pro-gradient-apply")
        rule.waitUntil(15_000) { work.document.value.layers.single().cubicPath?.style?.gradientFill?.angleDegrees == 0 }
        val revised = snapshot(work)
        assertCheckpoint(reopened, revised)
        assertEquals(gradient.copy(angleDegrees = 0), revised.path.style.gradientFill)
        val horizontal = export(work, owned, chooseFormat = false)
        verifyPixel(32, 64, 228, horizontal)
        verifyPixel(96, 64, 24, horizontal)
        assertEquals(authored.document, ProStore.loadNamed(work.context, work.name)?.content?.document)
        verifyFirstStyledCutout(work, owned, revised, horizontal, sourceName, initial)
    }

    private fun verifyFirstStyledCutout(
        work: Work, owned: MutableList<Uri>, before: Snapshot, priorPixels: IntArray,
        sourceName: String, original: ProDocument
    ) {
        rule.openProTool("Shapes")
        val opener = "pro-cubic-difference-open"
        val retiredOpen = requireNotNull(rule.onNodeWithTag(opener).performScrollTo().assertIsDisplayed()
            .assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        tag(opener)
        tag("pro-cubic-difference-cancel")
        rule.runOnIdle { retiredOpen() }
        rule.onNodeWithTag("pro-cubic-difference-apply").assertDoesNotExist()
        assertEquals(before.document, snapshot(work).document)
        assertEquals(before.session.history, snapshot(work).session.history)

        tag("pro-cubic-stroke-style")
        tag("pro-cubic-stroke-dashed")
        tag("pro-cubic-stroke-apply")
        val styled = snapshot(work)
        assertCheckpoint(before, styled)
        val stroke = requireNotNull(before.path.style.stroke).copy(dash = ProVectorDash(listOf(6.0, 4.0)))
        assertEquals(before.path.withStyle(before.path.style.copy(stroke = stroke)), styled.path)

        tag(opener)
        tag("pro-cubic-difference-apply")
        val cutout = snapshot(work)
        assertCheckpoint(styled, cutout)
        val outer = styled.path.contours.single()
        assertEquals(2, cutout.path.contours.size)
        assertEquals(outer, cutout.path.contours.first())
        assertEquals(styled.path.id, cutout.path.id)
        assertEquals(styled.path.layerId, cutout.path.layerId)
        assertEquals(styled.path.style, cutout.path.style)
        assertEquals(ProCubicBoolean(ProCubicBooleanKind.DIFFERENCE, outer.id, cutout.path.contours.last().id),
            cutout.path.booleanOperation)
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == styled.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == cutout.document }

        val pixels = export(work, owned, chooseFormat = false)
        // The 24..104 rectangle seeds an oval centered at (64,64), with 20 px radii.
        assertTrue(Color.alpha(priorPixels[64 * EDGE + 64]) > 0)
        assertEquals(0, pixels[64 * EDGE + 64])
        for (x in listOf(32, 96)) assertEquals(priorPixels[64 * EDGE + x], pixels[64 * EDGE + x])
        val topStroke = (30..98).map { x -> pixels[23 * EDGE + x] }
        assertTrue("Dashed outer edge", topStroke.count { it == Color.GREEN } >= 20)
        assertTrue("Gaps outside the fill", topStroke.count { it == 0 } >= 12)

        val prior = requireNotNull(cutout.session.saveTarget.savedRef)
        option("Save project")
        rule.waitUntil(15_000) {
            work.session.value.saveTarget.savedRef?.let { it.id == prior.id && it.version != prior.version } == true
        }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(cutout.document, saved.content.document)
        assertEquals(92, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
        assertEquals(original, ProStore.loadNamed(work.context, sourceName)?.content?.document)
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        waitText(work.name)
        text(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == cutout.document && work.session.value.saveTarget.savedRef == saved.project }
        assertArrayEquals(pixels, export(work, owned, chooseFormat = true))
    }

    @Test fun mixingASolidFillChangesOnlyTheEditableBooleanPathColor() = withWork { work, owned ->
        val initial = solidCutoutFixture("Solid path")
        val path = requireNotNull(initial.layers.single().cubicPath)
        val sourceName = "Original solid cutout"
        val sourceNative = ProStore.encode(initial)
        assertEquals(67, JSONObject(sourceNative).getInt("version"))
        assertTrue(ProStore.save(work.context, sourceName, initial))
        option("Open project…")
        text(sourceName, scroll = true)
        rule.waitUntil(15_000) { work.document.value == initial && work.session.value.saveTarget.savedRef?.name == sourceName }
        rule.openProTool("Shapes")
        val before = snapshot(work)

        fun setOpacity(alpha: Float) {
            rule.onNodeWithTag("pro-cubic-fill-opacity").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(alpha)) }
        }
        tag("pro-cubic-fill-color")
        rule.onNodeWithTag("pro-cubic-fill-apply").performScrollTo().assertIsDisplayed().assertIsNotEnabled()
        setOpacity(64f)
        tag("pro-cubic-fill-cancel")
        assertEquals(before.document, snapshot(work).document)
        assertEquals(before.session.history, snapshot(work).session.history)

        tag("pro-cubic-fill-color")
        text("Mix color", scroll = true)
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("FF00FF")
        text("Use color")
        setOpacity(128f)
        val color = 0x80ff00ff.toInt()
        assertEquals(before.document, snapshot(work).document)
        tag("pro-cubic-fill-apply")
        rule.waitUntil(15_000) { work.document.value.layers.single().cubicPath?.style?.fillArgb == color }
        val authored = snapshot(work)
        assertCheckpoint(before, authored)
        assertEquals(path.withStyle(path.style.copy(fillArgb = color)), authored.path)
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == before.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == authored.document }

        val png = export(work, owned, chooseFormat = true)
        assertEquals(color, png[64 * EDGE + 32])
        assertEquals(0, png[64 * EDGE + 64])
        assertEquals(Color.GREEN, png[64 * EDGE + 16])
        assertEquals(0, png[8 * EDGE + 8])

        option("Save project as…")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(authored.document, saved.content.document)
        assertEquals(67, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
        val original = requireNotNull(ProStore.loadNamed(work.context, sourceName))
        assertEquals(sourceNative, ProStore.encode(original.content.document))
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        text(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == authored.document && work.session.value.saveTarget.savedRef == saved.project
        }
        assertArrayEquals(png, export(work, owned, chooseFormat = true))
    }

    @Test fun gradientFillKeepsAnEditableBooleanCutoutThroughExportAndNamedReopen() = withWork { work, owned ->
        val initial = solidCutoutFixture("Gradient cutout")
        val path = requireNotNull(initial.layers.single().cubicPath)
        val sourceName = "Original gradient cutout"
        val sourceNative = ProStore.encode(initial)
        assertEquals(67, JSONObject(sourceNative).getInt("version"))
        assertTrue(ProStore.save(work.context, sourceName, initial))
        option("Open project…")
        text(sourceName, scroll = true)
        rule.waitUntil(15_000) { work.document.value == initial && work.session.value.saveTarget.savedRef?.name == sourceName }
        rule.openProTool("Shapes")
        val before = snapshot(work)
        tag("pro-cubic-gradient-fill")
        tag("pro-gradient-vertical")
        tag("pro-gradient-cancel")
        assertEquals(before.document, snapshot(work).document)
        assertEquals(before.session.history, snapshot(work).session.history)

        tag("pro-cubic-gradient-fill")
        tag("pro-gradient-vertical")
        tag("pro-gradient-end")
        tag("pro-gradient-color")
        text("Mix color", scroll = true)
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("0000FF")
        text("Use color")
        assertEquals(before.document, snapshot(work).document)
        tag("pro-gradient-apply")
        val gradient = ProBackdropGradient(Color.RED, Color.BLUE, 90)
        rule.waitUntil(15_000) { work.document.value.layers.single().cubicPath?.style?.gradientFill == gradient }
        val authored = snapshot(work)
        assertCheckpoint(before, authored)
        assertEquals(path.withStyle(path.style.copy(fillArgb = null, gradientFill = gradient)), authored.path)
        tag("pro-cubic-difference-open")
        tag("pro-cubic-difference-cancel")
        assertEquals(authored.document, snapshot(work).document)
        assertEquals(authored.session.history, snapshot(work).session.history)
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == before.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == authored.document }

        // The cutout's retained outer bounds are y=16..112. These output pixel centers
        // sample three points on the red-to-blue ramp well away from both outlines.
        val png = export(work, owned, chooseFormat = true)
        for ((y, red, blue) in listOf(Triple(24, 232, 23), Triple(64, 126, 129), Triple(104, 20, 235))) {
            val actual = png[y * EDGE + 32]
            assertEquals(255, Color.alpha(actual))
            assertTrue("Red at y=$y", kotlin.math.abs(Color.red(actual) - red) <= 2)
            assertEquals(0, Color.green(actual))
            assertTrue("Blue at y=$y", kotlin.math.abs(Color.blue(actual) - blue) <= 2)
        }
        assertEquals(0, png[64 * EDGE + 64])
        assertEquals(Color.GREEN, png[64 * EDGE + 16])
        assertEquals(0, png[8 * EDGE + 8])

        option("Save project as…")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(authored.document, saved.content.document)
        assertEquals(82, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
        val original = requireNotNull(ProStore.loadNamed(work.context, sourceName))
        assertEquals(sourceNative, ProStore.encode(original.content.document))

        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        text(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == authored.document && work.session.value.saveTarget.savedRef == saved.project
        }
        assertArrayEquals(png, export(work, owned, chooseFormat = true))
        rule.openProTool("Shapes")
        val reopened = snapshot(work)
        tag("pro-cubic-gradient-fill")
        tag("pro-gradient-horizontal")
        tag("pro-gradient-cancel")
        assertEquals(reopened.document, snapshot(work).document)
        assertEquals(reopened.session.history, snapshot(work).session.history)
    }

    @Test fun dashedStrokeFollowsTheEditableUnionBoundaryThroughNamedReopen() = withWork { work, owned ->
        val fixture = solidCutoutFixture("Dashed union")
        val layer = fixture.layers.single()
        val cutout = requireNotNull(layer.cubicPath)
        val (outer, inner) = cutout.contours
        // Extend the inner outline beyond the right edge of the outer outline to make two swallowed seams.
        val extended = ProCubicContour(inner.id, inner.closed, inner.nodes.map { node ->
            if (node.anchor.x <= .5) node
            else node.copy(anchor = ProGeometryPoint(120.0 / EDGE, node.anchor.y))
        })
        val path = ProCubicPath(cutout.id, cutout.layerId, cutout.referenceSize, listOf(outer, extended), cutout.style,
            ProCubicBoolean(ProCubicBooleanKind.UNION, outer.id, extended.id))
        val initial = fixture.copy(layers = listOf(layer.copy(cubicPath = path)))
        val sourceName = "Original solid union"
        val sourceNative = ProStore.encode(initial)
        assertEquals(68, JSONObject(sourceNative).getInt("version"))
        assertTrue(ProStore.save(work.context, sourceName, initial))
        option("Open project…")
        text(sourceName, scroll = true)
        rule.waitUntil(15_000) { work.document.value == initial && work.session.value.saveTarget.savedRef?.name == sourceName }
        rule.openProTool("Shapes")
        val before = snapshot(work)

        fun setStrokeValue(field: String, value: Float) {
            rule.onNodeWithTag("pro-cubic-stroke-$field").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
        }
        fun stageDash() {
            tag("pro-cubic-stroke-style")
            tag("pro-cubic-stroke-dashed")
            setStrokeValue("dash-1", 12f)
            setStrokeValue("gap-1", 8f)
            setStrokeValue("phase", 6f)
        }
        stageDash()
        tag("pro-cubic-stroke-cancel")
        assertEquals(before.document, snapshot(work).document)
        assertEquals(before.session.history, snapshot(work).session.history)

        stageDash()
        val dash = ProVectorDash(listOf(12.0, 8.0), 6.0)
        val expected = requireNotNull(path.withStyle(path.style.copy(stroke = requireNotNull(path.style.stroke).copy(dash = dash))))
        assertEquals(before.document, snapshot(work).document)
        tag("pro-cubic-stroke-apply")
        rule.waitUntil(15_000) {
            work.document.value.layers.single().cubicPath == expected &&
                work.session.value.history.undo.size == before.session.history.undo.size + 1
        }
        val authored = snapshot(work)
        assertCheckpoint(before, authored)
        assertEquals(initial.copy(layers = listOf(layer.copy(cubicPath = expected))), authored.document)
        tag("pro-cubic-difference-open")
        tag("pro-cubic-difference-cancel")
        assertEquals(authored.document, snapshot(work).document)
        assertEquals(authored.session.history, snapshot(work).session.history)

        history("Undo")
        rule.waitUntil(15_000) { work.document.value == before.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == authored.document }

        val png = export(work, owned, chooseFormat = true)
        fun at(x: Int, y: Int) = png[y * EDGE + x]
        val edge = (20..108).map { x -> at(x, 15) }
        assertTrue("The boundary must contain dashes", edge.count { it == Color.GREEN } >= 24)
        assertTrue("The boundary must contain gaps", edge.count { it == 0 } >= 16)
        for (y in 52..76) {
            assertEquals("The right operand's interior seam at y=$y", Color.RED, at(48, y))
            assertEquals("The left operand's interior seam at y=$y", Color.RED, at(112, y))
        }
        assertEquals(Color.RED, at(116, 64))
        assertEquals(0, at(8, 8))

        option("Save project as…")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(authored.document, saved.content.document)
        assertEquals(92, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
        assertEquals(sourceNative, ProStore.encode(requireNotNull(ProStore.loadNamed(work.context, sourceName)).content.document))

        fun reopen(document: ProDocument, project: NamedProjectRef) {
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            waitText(project.name)
            text(project.name, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == document && work.session.value.saveTarget.savedRef == project
            }
        }
        reopen(authored.document, saved.project)
        assertArrayEquals(png, export(work, owned, chooseFormat = true))
        rule.openProTool("Shapes")
        val reopened = snapshot(work)
        tag("pro-cubic-stroke-style")
        rule.onNodeWithTag("pro-cubic-stroke-dashed").performScrollTo().assertIsSelected()
        setStrokeValue("phase", 10f)
        tag("pro-cubic-stroke-cancel")
        assertEquals(reopened.document, snapshot(work).document)
        assertEquals(reopened.session.history, snapshot(work).session.history)

        tag("pro-cubic-difference-clear")
        val separate = snapshot(work)
        assertCheckpoint(reopened, separate)
        assertNull(separate.path.booleanOperation)
        assertEquals(listOf(outer, extended), separate.path.contours)
        assertEquals(expected.style, separate.path.style)

        tag("pro-cubic-gradient-fill")
        tag("pro-gradient-vertical")
        tag("pro-gradient-end")
        tag("pro-gradient-color")
        text("Mix color", scroll = true)
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("0000FF")
        text("Use color")
        tag("pro-gradient-apply")
        val styled = snapshot(work)
        assertCheckpoint(separate, styled)
        val style = expected.style.copy(fillArgb = null, gradientFill = ProBackdropGradient(Color.RED, Color.BLUE, 90))
        assertEquals(separate.path.withStyle(style), styled.path)

        tag("pro-cubic-difference-open")
        tag("pro-cubic-boolean-intersect")
        assertEquals(styled.document, snapshot(work).document)
        assertEquals(styled.session.history, snapshot(work).session.history)
        tag("pro-cubic-difference-apply")
        val intersection = snapshot(work)
        assertCheckpoint(styled, intersection)
        val operation = ProCubicBoolean(ProCubicBooleanKind.INTERSECT, outer.id, extended.id)
        val result = ProCubicPath(path.id, path.layerId, path.referenceSize, listOf(outer, extended), style, operation)
        assertEquals(styled.document.copy(layers = listOf(styled.layer.copy(cubicPath = result))), intersection.document)
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == styled.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == intersection.document }

        option("Save project")
        waitText("Editable Pro project saved")
        val updated = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(saved.project.id, updated.project.id)
        assertNotEquals(saved.project.version, updated.project.version)
        assertEquals(intersection.document, updated.content.document)
        assertEquals(92, JSONObject(ProStore.encode(updated.content.document)).getInt("version"))
        assertEquals(sourceNative, ProStore.encode(requireNotNull(ProStore.loadNamed(work.context, sourceName)).content.document))
        reopen(intersection.document, updated.project)

        // At native scale the rectangles overlap at x=48..112, y=48..80. The vertical
        // ramp spans just those 32 pixels. The green stroke is centered on that boundary.
        val overlap = export(work, owned, chooseFormat = true)
        for ((y, red, blue) in listOf(Triple(52, 219, 36), Triple(64, 124, 131), Triple(76, 28, 227))) {
            val actual = overlap[y * EDGE + 72]
            assertEquals(255, Color.alpha(actual))
            assertTrue("Intersection red at y=$y", kotlin.math.abs(Color.red(actual) - red) <= 2)
            assertEquals(0, Color.green(actual))
            assertTrue("Intersection blue at y=$y", kotlin.math.abs(Color.blue(actual) - blue) <= 2)
        }
        assertEquals(0, overlap[64 * EDGE + 32])
        assertEquals(0, overlap[64 * EDGE + 116])
        assertEquals(0, overlap[28 * EDGE + 72])
        val overlapEdge = (52..108).map { x -> overlap[47 * EDGE + x] }
        assertTrue("Green dashes on the intersection", overlapEdge.count { it == Color.GREEN } >= 20)
        assertTrue("Transparent gaps on the intersection", overlapEdge.count { it == 0 } >= 10)
    }

    @Test fun subtractingTwoRectanglesMakesAnEditableHoleAndKeepsUnrelatedLayers() = withWork { work, owned ->
        fun id(index: Int) = "c77c9300-0000-4000-8000-" + index.toString().padStart(12, '0')
        fun rectangle(index: Int, name: String, x: Float, y: Float, edge: Float, color: Int) =
            ProLayer(
                "", name = name, x = x, y = y, kind = ProLayerKind.SHAPE, layerId = id(index),
                edits = EditDocument(creative = CreativeDocument(shapes = listOf(
                    ShapeOverlay(kind = ShapeKind.RECTANGLE, color = color, width = edge, height = edge, filled = true)
                )))
            )
        val bystander = rectangle(1, "Blue corner", .125f, .125f, .125f, Color.BLUE)
        val lower = rectangle(2, "Red outer", .5f, .5f, .5f, Color.RED)
        val upper = rectangle(3, "Green center", .5f, .5f, .25f, Color.GREEN)
        val initial = ProDocument(listOf(bystander, lower, upper), background = ProBackground.TRANSPARENT,
            canvasSize = ProPixelSize(EDGE, EDGE))
        val sourceName = "Shape Boolean source"
        assertTrue(ProStore.save(work.context, sourceName, initial))
        option("Open project…")
        text(sourceName, scroll = true)
        rule.waitUntil(15_000) { work.document.value == initial && work.session.value.saveTarget.savedRef?.name == sourceName }
        rule.openProTool("Layers")
        val original = snapshot(work)

        tag("pro-group-select")
        tag("pro-layer-0")
        tag("pro-layer-2")
        tag("pro-rectangle-boolean-open")
        rule.onNodeWithTag("pro-rectangle-boolean-apply").assertDoesNotExist()
        tag("pro-rectangle-boolean-cancel")
        assertEquals(original.document, snapshot(work).document)
        assertEquals(original.session.history, snapshot(work).session.history)

        tag("pro-layer-0")
        tag("pro-layer-1")
        rule.onNodeWithTag("pro-layer-0").assertIsOff()
        rule.onNodeWithTag("pro-layer-1").assertIsOn()
        rule.onNodeWithTag("pro-layer-2").assertIsOn()
        tag("pro-rectangle-boolean-open")
        waitText("Bottom · Red outer")
        waitText("Top · Green center")
        tag("pro-rectangle-boolean-intersect")
        tag("pro-rectangle-boolean-cancel")
        assertEquals(original.session.history, snapshot(work).session.history)
        tag("pro-rectangle-boolean-open")
        tag("pro-rectangle-boolean-subtract")
        tag("pro-rectangle-boolean-apply")
        rule.waitUntil(15_000) { work.document.value.layers.size == 2 && work.document.value.layers.last().cubicPath != null }
        val authored = snapshot(work)
        // Removing a layer advances the ordered source-list generation even when both URIs are empty.
        assertCheckpoint(original, authored, sourceRevisionDelta = 1L)
        assertTrue(authored.document.layers.all { it.uri.isEmpty() })
        assertEquals(listOf(id(1), id(2)), authored.document.layerTree?.paintOrder)
        assertEquals(bystander, authored.document.layers.first())
        val result = authored.document.layers.last()
        assertEquals(lower.layerId, result.layerId)
        assertEquals(lower.name, result.name)
        assertEquals(lower.x, result.x, 0f)
        assertEquals(lower.y, result.y, 0f)
        val path = requireNotNull(result.cubicPath)
        assertEquals(result.layerId, path.layerId)
        assertEquals(ProVectorStyle(fillArgb = Color.RED, fillRule = ProVectorFillRule.EVEN_ODD), path.style)
        assertEquals(listOf(4, 4), path.contours.map { it.nodes.size })
        assertTrue(path.contours.all { it.closed })
        assertEquals(id(2), authored.document.layers[authored.session.selectedLayer].layerId)

        history("Undo")
        rule.waitUntil(15_000) { work.document.value == original.document }
        assertEquals(upper, snapshot(work).document.layers.last())
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == authored.document }
        val png = export(work, owned, chooseFormat = true)
        fun at(x: Int, y: Int) = png[y * EDGE + x]
        assertEquals(Color.BLUE, at(16, 16))
        assertEquals(0, at(25, 16))
        assertEquals(Color.RED, at(36, 64))
        assertEquals(Color.RED, at(64, 85))
        assertEquals(0, at(64, 64))
        assertEquals(0, at(100, 64))
        assertEquals(initial, ProStore.loadNamed(work.context, sourceName)?.content?.document)

        option("Save project as…")
        val name = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
        name.performTextReplacement(work.name)
        name.assertTextContains(work.name, substring = false)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(authored.document, saved.content.document)
        assertEquals(18, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        text(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == authored.document && work.session.value.saveTarget.savedRef == saved.project
        }
        assertArrayEquals(png, export(work, owned, chooseFormat = true))
        rule.openProTool("Layers")
        tag("pro-layer-1")
        rule.openProTool("Shapes")
        tag("pro-cubic-edit-nodes")
        val node = path.contours.first().nodes.first()
        tag("pro-cubic-node-${node.id}")
        val reopened = snapshot(work)
        moveFramePoint(node.anchor.x.toFloat(), node.anchor.y.toFloat(),
            (node.anchor.x + .08).toFloat(), node.anchor.y.toFloat())
        rule.waitUntil(15_000) { work.document.value.layers.last().cubicPath != path }
        val editedSnapshot = snapshot(work)
        assertCheckpoint(reopened, editedSnapshot)
        val edited = requireNotNull(editedSnapshot.document.layers.last().cubicPath)
        assertEquals(path.id, edited.id)
        assertEquals(node.id, edited.contours.first().nodes.first().id)
        assertEquals(node.anchor.x + .08, edited.contours.first().nodes.first().anchor.x, .03)
        assertEquals(path.contours.last(), edited.contours.last())
        assertEquals(authored.document, ProStore.loadNamed(work.context, work.name)?.content?.document)
    }

    @Test fun cubicCutoutKeepsBothEditableOperandsThroughHistoryAndNamedOpen() = withWork { work, owned ->
        fun id(n: Int) = "a163dcae-9b0b-4744-918b-" + n.toString().padStart(12, '0')
        fun point(x: Double, y: Double) = ProGeometryPoint(x, y)
        val radius = .375
        val tangent = radius * .5522847498307936
        val outer = ProCubicContour(id(3), true, listOf(
            ProCubicNode(id(11), point(.875, .5), point(.875, .5 - tangent), point(.875, .5 + tangent)),
            ProCubicNode(id(12), point(.5, .875), point(.5 + tangent, .875), point(.5 - tangent, .875)),
            ProCubicNode(id(13), point(.125, .5), point(.125, .5 + tangent), point(.125, .5 - tangent)),
            ProCubicNode(id(14), point(.5, .125), point(.5 - tangent, .125), point(.5 + tangent, .125))
        ))
        val size = ProPixelSize(EDGE, EDGE)
        val path = ProCubicPath(id(2), id(1), size, listOf(outer),
            ProVectorStyle(fillArgb = Color.RED, stroke = ProVectorStroke(Color.GREEN, 2.0)))
        val target = ProLayer("", name = "Editable oval", kind = ProLayerKind.SHAPE, layerId = id(1), cubicPath = path)
        val bystander = ProLayer("", name = "Blue corner", x = .125f, y = .125f,
            kind = ProLayerKind.SHAPE, layerId = id(4), edits = EditDocument(creative = CreativeDocument(shapes =
                listOf(ShapeOverlay(kind = ShapeKind.RECTANGLE, color = Color.BLUE, width = .125f, height = .125f,
                    filled = true)))))
        val initial = ProDocument(listOf(bystander, target), background = ProBackground.TRANSPARENT, canvasSize = size)
        val sourceName = "Original editable oval"
        assertTrue(ProStore.save(work.context, sourceName, initial))
        option("Open project…")
        text(sourceName, scroll = true)
        rule.waitUntil(15_000) { work.document.value == initial && work.session.value.saveTarget.savedRef?.name == sourceName }

        fun selectPath() {
            rule.openProTool("Layers")
            tag("pro-layer-1")
            rule.openProTool("Shapes")
        }
        selectPath()
        val before = snapshot(work)
        tag("pro-cubic-edit-nodes")
        val nodeTag = "pro-cubic-node-${id(12)}"
        tag(nodeTag)
        tag("pro-cubic-difference-open")
        rule.onNodeWithTag("pro-cubic-difference-keep-${outer.id}").assertIsSelected()
        val keepNew = rule.onNodeWithText("Keep new outline", substring = false)
        keepNew.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        keepNew.assertIsSelected()
        tag("pro-cubic-difference-cancel")
        rule.onNodeWithTag(nodeTag).assertIsSelected()
        assertEquals(initial, snapshot(work).document)
        assertEquals(before.session.history, snapshot(work).session.history)
        tag("pro-cubic-difference-open")
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.onNodeWithTag("pro-cubic-difference-apply").assertDoesNotExist()
        rule.onNodeWithTag(nodeTag).assertIsSelected()

        tag("pro-cubic-difference-open")
        lateinit var departedApply: () -> Boolean
        rule.onNodeWithTag("pro-cubic-difference-apply")
            .performSemanticsAction(SemanticsActions.OnClick) { departedApply = it }
        rule.openProTool("Layers")
        tag("pro-layer-0")
        val departed = snapshot(work)
        rule.runOnIdle { departedApply() }
        assertEquals(initial, snapshot(work).document)
        assertEquals(departed.session.history, snapshot(work).session.history)

        selectPath()
        val applyBefore = snapshot(work)
        tag("pro-cubic-difference-open")
        tag("pro-cubic-difference-apply")
        rule.waitUntil(15_000) { work.document.value.layers[1].cubicPath?.booleanOperation != null }
        val applied = snapshot(work)
        assertCheckpoint(applyBefore, applied)
        assertEquals(bystander, applied.document.layers.first())
        val difference = requireNotNull(applied.document.layers[1].cubicPath)
        val cut = difference.contours.last()
        assertEquals(path.id, difference.id)
        assertEquals(path.layerId, difference.layerId)
        assertEquals(path.style, difference.style)
        assertEquals(outer, difference.contours.first())
        assertEquals(4, cut.nodes.size)
        assertTrue(cut.closed && cut.nodes.all { it.incoming != null && it.outgoing != null })
        assertEquals(ProCubicBoolean(ProCubicBooleanKind.DIFFERENCE, outer.id, cut.id), difference.booleanOperation)
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == initial }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == applied.document }

        // The two concentric outlines have projected radii of about 31 and 16 pixels.
        // Sample well within the cutter, between the boundaries and outside the original.
        fun verifyAlpha(pixels: IntArray) {
            assertEquals(0, pixels[64 * EDGE + 64])
            assertEquals(Color.RED, pixels[64 * EDGE + 87])
            assertEquals(0, pixels[64 * EDGE + 18])
        }
        val originalPixels = export(work, owned, chooseFormat = true)
        verifyAlpha(originalPixels)
        option("Save project as…")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(applied.document, saved.content.document)
        assertEquals(67, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
        assertEquals(initial, ProStore.loadNamed(work.context, sourceName)?.content?.document)

        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        text(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == applied.document && work.session.value.saveTarget.savedRef == saved.project
        }
        val reopenedPixels = export(work, owned, chooseFormat = true)
        verifyAlpha(reopenedPixels)
        assertArrayEquals(originalPixels, reopenedPixels)

        selectPath()
        tag("pro-cubic-edit-nodes")
        tag("pro-cubic-contour-${cut.id}")
        val cutterNode = cut.nodes.first()
        rule.onNodeWithTag("pro-cubic-node-${cutterNode.id}").assertIsSelected()
        val editBefore = snapshot(work)
        moveFramePoint(cutterNode.anchor.x.toFloat(), cutterNode.anchor.y.toFloat(),
            (cutterNode.anchor.x + .08).toFloat(), cutterNode.anchor.y.toFloat())
        rule.waitUntil(15_000) { work.document.value.layers[1].cubicPath != difference }
        val edited = snapshot(work)
        assertCheckpoint(editBefore, edited)
        val revised = requireNotNull(edited.document.layers[1].cubicPath)
        assertEquals(difference.booleanOperation, revised.booleanOperation)
        assertEquals(outer, revised.contours.first())
        assertEquals(cut.nodes.map { it.id }, revised.contours.last().nodes.map { it.id })
        assertEquals(cutterNode.anchor.x + .08, revised.contours.last().nodes.first().anchor.x, .03)
        assertEquals(applied.document, ProStore.loadNamed(work.context, work.name)?.content?.document)
    }

    @Test fun cubicUnionUsesTheInlineOwnerAndReopensBothEditableOutlines() = withWork { work, owned ->
        fun id(n: Int) = "20af4bcd-b344-4745-86d0-" + n.toString().padStart(12, '0')
        fun point(x: Double, y: Double) = ProGeometryPoint(x, y)
        val tangent = .375 * .5522847498307936
        val outer = ProCubicContour(id(3), true, listOf(
            ProCubicNode(id(11), point(.875, .5), point(.875, .5 - tangent), point(.875, .5 + tangent)),
            ProCubicNode(id(12), point(.5, .875), point(.5 + tangent, .875), point(.5 - tangent, .875)),
            ProCubicNode(id(13), point(.125, .5), point(.125, .5 + tangent), point(.125, .5 - tangent)),
            ProCubicNode(id(14), point(.5, .125), point(.5 - tangent, .125), point(.5 + tangent, .125))
        ))
        val size = ProPixelSize(EDGE, EDGE)
        val path = ProCubicPath(id(2), id(1), size, listOf(outer),
            ProVectorStyle(fillArgb = Color.RED, stroke = ProVectorStroke(Color.GREEN, 2.0)))
        val target = ProLayer("", name = "Editable oval", kind = ProLayerKind.SHAPE, layerId = id(1), cubicPath = path)
        val bystander = ProLayer("", name = "Blue corner", x = .125f, y = .125f,
            kind = ProLayerKind.SHAPE, layerId = id(4), edits = EditDocument(creative = CreativeDocument(shapes =
                listOf(ShapeOverlay(kind = ShapeKind.RECTANGLE, color = Color.BLUE, width = .125f, height = .125f,
                    filled = true)))))
        val initial = ProDocument(listOf(bystander, target), background = ProBackground.TRANSPARENT, canvasSize = size)
        val sourceName = "Original union oval"
        assertTrue(ProStore.save(work.context, sourceName, initial))
        option("Open project…")
        text(sourceName, scroll = true)
        rule.waitUntil(15_000) { work.document.value == initial && work.session.value.saveTarget.savedRef?.name == sourceName }

        fun selectPath() {
            rule.openProTool("Layers")
            tag("pro-layer-1")
            rule.openProTool("Shapes")
        }
        fun stageUnion() {
            tag("pro-cubic-difference-open")
            tag("pro-cubic-boolean-union")
            rule.onNodeWithTag("pro-cubic-boolean-union").assertIsSelected()
        }
        selectPath()
        val before = snapshot(work)
        tag("pro-cubic-edit-nodes")
        val selectedNode = "pro-cubic-node-${id(12)}"
        tag(selectedNode)
        stageUnion()
        tag("pro-cubic-difference-cancel")
        rule.onNodeWithTag(selectedNode).assertIsSelected()
        assertEquals(initial, snapshot(work).document)
        assertEquals(before.session.history, snapshot(work).session.history)

        stageUnion()
        lateinit var departedApply: () -> Boolean
        rule.onNodeWithTag("pro-cubic-difference-apply")
            .performSemanticsAction(SemanticsActions.OnClick) { departedApply = it }
        rule.openProTool("Layers")
        tag("pro-layer-0")
        val departed = snapshot(work)
        rule.runOnIdle { departedApply() }
        assertEquals(initial, snapshot(work).document)
        assertEquals(departed.session.history, snapshot(work).session.history)

        selectPath()
        val applyBefore = snapshot(work)
        stageUnion()
        tag("pro-cubic-difference-apply")
        rule.waitUntil(15_000) {
            work.document.value.layers[1].cubicPath?.booleanOperation?.kind == ProCubicBooleanKind.UNION
        }
        val applied = snapshot(work)
        assertCheckpoint(applyBefore, applied)
        val union = requireNotNull(applied.document.layers[1].cubicPath)
        val secondOutline = union.contours.last()
        assertEquals(bystander, applied.document.layers.first())
        assertEquals(path.id, union.id)
        assertEquals(path.style, union.style)
        assertEquals(outer, union.contours.first())
        assertEquals(ProCubicBoolean(ProCubicBooleanKind.UNION, outer.id, secondOutline.id), union.booleanOperation)
        assertEquals(4, secondOutline.nodes.size)
        assertTrue(secondOutline.closed && secondOutline.nodes.all { it.incoming != null && it.outgoing != null })
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == initial }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == applied.document }

        // The first oval ends on the centerline near x=95. The new oval extends near x=106.
        fun verifyPixels(pixels: IntArray) {
            assertEquals(Color.RED, pixels[64 * EDGE + 64])
            assertEquals(Color.RED, pixels[64 * EDGE + 95])
            assertEquals(Color.RED, pixels[64 * EDGE + 101])
            assertEquals(0, pixels[64 * EDGE + 114])
        }
        val pixels = export(work, owned, chooseFormat = true)
        verifyPixels(pixels)
        option("Save project as…")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
        val named = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(applied.document, named.content.document)
        assertEquals(68, JSONObject(ProStore.encode(named.content.document)).getInt("version"))

        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        text(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == applied.document && work.session.value.saveTarget.savedRef == named.project
        }
        val reopened = export(work, owned, chooseFormat = true)
        verifyPixels(reopened)
        assertArrayEquals(pixels, reopened)
        selectPath()
        tag("pro-cubic-edit-nodes")
        tag("pro-cubic-contour-${secondOutline.id}")
        val node = secondOutline.nodes[1]
        tag("pro-cubic-node-${node.id}")
        val editBefore = snapshot(work)
        moveFramePoint(node.anchor.x.toFloat(), node.anchor.y.toFloat(),
            node.anchor.x.toFloat(), (node.anchor.y + .06).toFloat())
        rule.waitUntil(15_000) { work.document.value.layers[1].cubicPath != union }
        val edited = snapshot(work)
        assertCheckpoint(editBefore, edited)
        val revised = requireNotNull(edited.document.layers[1].cubicPath)
        assertEquals(union.booleanOperation, revised.booleanOperation)
        assertEquals(outer, revised.contours.first())
        assertEquals(secondOutline.nodes.map { it.id }, revised.contours.last().nodes.map { it.id })
        assertEquals(node.anchor.y + .06, revised.contours.last().nodes[1].anchor.y, .03)
        assertEquals(initial, ProStore.loadNamed(work.context, sourceName)?.content?.document)
        assertEquals(applied.document, ProStore.loadNamed(work.context, work.name)?.content?.document)

        history("Undo")
        rule.waitUntil(15_000) { work.document.value == applied.document }
        val addBefore = snapshot(work)
        fun captureAdd(): () -> Boolean {
            lateinit var action: () -> Boolean
            rule.onNodeWithTag("pro-cubic-difference-add").performSemanticsAction(SemanticsActions.OnClick) {
                action = it
            }
            return action
        }
        fun assertAddWasIgnored() {
            rule.onNodeWithTag("pro-cubic-difference-apply").assertDoesNotExist()
            assertEquals(addBefore.session.history, snapshot(work).session.history)
            assertEquals(addBefore.document, snapshot(work).document)
        }
        val styleCoveredAdd = captureAdd()
        tag("pro-cubic-stroke-style")
        rule.runOnIdle { styleCoveredAdd() }
        tag("pro-cubic-stroke-cancel")
        assertAddWasIgnored()
        val exportCoveredAdd = captureAdd()
        option("Export image…")
        val closeExport = rule.onNode(hasText("Cancel", substring = false) and hasAnyAncestor(isDialog()))
        closeExport.assertIsDisplayed()
        rule.runOnIdle { exportCoveredAdd() }
        closeExport.performTouchInput { click(center) }
        assertAddWasIgnored()
        val cancelledAdd = captureAdd()
        tag("pro-cubic-difference-add")
        rule.onNodeWithTag("pro-cubic-boolean-union").assertIsSelected()
        tag("pro-cubic-difference-cancel")
        rule.runOnIdle { cancelledAdd() }
        assertAddWasIgnored()
        tag("pro-cubic-difference-add")
        tag("pro-cubic-difference-apply")
        rule.waitUntil(15_000) { work.document.value.layers.last().cubicPath?.contours?.size == 3 }
        val addedState = snapshot(work)
        assertCheckpoint(addBefore, addedState)
        val addedPath = requireNotNull(addedState.document.layers.last().cubicPath)
        assertEquals(union.contours, addedPath.contours.take(2))
        assertEquals(union.booleanOperation, addedPath.booleanOperation)
        assertTrue(addedPath.contours.last().closed)
        assertEquals(4, addedPath.contours.last().nodes.size)
        assertEquals(96, JSONObject(ProStore.encode(addedState.document)).getInt("version"))
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == applied.document }

        fun rectangle(number: Int, left: Int, top: Int, right: Int, bottom: Int): ProCubicContour =
            ProCubicContour(id(number), true, listOf(left to top, right to top, right to bottom, left to bottom)
                .mapIndexed { index, (x, y) -> ProCubicNode(id(number + index + 1), point(x / EDGE.toDouble(), y / EDGE.toDouble())) })
        val contours = listOf(rectangle(30, 16, 24, 64, 64), rectangle(40, 48, 16, 96, 56), rectangle(50, 40, 48, 88, 96))
        val three = ProCubicPath(path.id, path.layerId, size, contours,
            ProVectorStyle(fillArgb = Color.RED, fillRule = ProVectorFillRule.EVEN_ODD,
                stroke = ProVectorStroke(Color.GREEN, 4.0, join = ProVectorJoin.BEVEL)))
        val originalThree = initial.copy(layers = listOf(bystander, target.copy(cubicPath = three)))
        val threeSource = "Three source outlines"
        assertTrue(ProStore.save(work.context, threeSource, originalThree))
        option("Open project…")
        text(threeSource, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == originalThree && work.session.value.saveTarget.savedRef?.name == threeSource
        }
        selectPath()
        val beforeThree = snapshot(work)
        stageUnion()
        tag("pro-cubic-difference-apply")
        rule.waitUntil(15_000) {
            work.document.value.layers[1].cubicPath?.booleanOperation?.kind == ProCubicBooleanKind.UNION
        }
        val united = snapshot(work)
        assertCheckpoint(beforeThree, united)
        val unitedPath = requireNotNull(united.document.layers.last().cubicPath)
        assertEquals(contours, unitedPath.contours)
        assertEquals(three.style, unitedPath.style)
        assertEquals(bystander, united.document.layers.first())
        assertEquals(96, JSONObject(ProStore.encode(united.document)).getInt("version"))
        // The centered layer maps each path-local pixel p to artboard pixel 22.4 + 0.65p.
        val onlyOne = listOf(38 to 48, 77 to 42, 69 to 74)
        val common = 59 to 56
        val unionPixels = export(work, owned, chooseFormat = false)
        for ((x, y) in onlyOne + common) assertEquals(Color.RED, unionPixels[y * EDGE + x])
        assertEquals(0, unionPixels[90 * EDGE + 110])

        tag("pro-cubic-difference-open")
        tag("pro-cubic-boolean-intersect")
        tag("pro-cubic-difference-apply")
        rule.waitUntil(15_000) {
            work.document.value.layers.last().cubicPath?.booleanOperation?.kind == ProCubicBooleanKind.INTERSECT
        }
        val intersection = snapshot(work)
        assertCheckpoint(united, intersection)
        assertEquals(contours, intersection.document.layers.last().cubicPath?.contours)
        val intersectedPixels = export(work, owned, chooseFormat = false)
        assertEquals(Color.RED, intersectedPixels[common.second * EDGE + common.first])
        for ((x, y) in onlyOne) assertEquals(0, intersectedPixels[y * EDGE + x])
        assertEquals(Color.BLUE, intersectedPixels[16 * EDGE + 16])
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == united.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == intersection.document }

        val resultName = "Three outline result"
        option("Save project as…")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(resultName)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == resultName }
        val saved = requireNotNull(ProStore.loadNamed(work.context, resultName))
        assertEquals(intersection.document, saved.content.document)
        val multiWire = JSONObject(ProStore.encode(saved.content.document))
        assertEquals(96, multiWire.getInt("version"))
        val vector = multiWire.getJSONArray("layers").getJSONObject(1).getJSONObject("cubicPath")
        assertEquals(8, vector.getInt("version"))
        assertNull(ProStore.decode(JSONObject(multiWire.toString()).put("version", 92).toString()))
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        text(resultName, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == intersection.document && work.session.value.saveTarget.savedRef == saved.project
        }
        assertArrayEquals(intersectedPixels, export(work, owned, chooseFormat = true))
        selectPath()
        tag("pro-cubic-edit-nodes")
        val remove = rule.onNodeWithTag("pro-cubic-remove-outline")
        val beforeRemoval = snapshot(work)
        lateinit var staleRemove: () -> Boolean
        remove.performSemanticsAction(SemanticsActions.OnClick) { staleRemove = it }
        tag("pro-cubic-contour-${contours[1].id}")
        rule.runOnIdle { staleRemove() }
        assertEquals(beforeRemoval.session.history, snapshot(work).session.history)
        assertEquals(beforeRemoval.document, snapshot(work).document)

        tag("pro-cubic-contour-${contours.first().id}")
        tag("pro-cubic-remove-outline")
        rule.waitUntil(15_000) { work.document.value.layers.last().cubicPath?.contours?.size == 2 }
        val removed = snapshot(work)
        assertCheckpoint(beforeRemoval, removed)
        val two = requireNotNull(removed.document.layers.last().cubicPath)
        assertEquals(contours.drop(1), two.contours)
        assertEquals(ProCubicBoolean(ProCubicBooleanKind.INTERSECT, contours[1].id, contours[2].id), two.booleanOperation)
        assertEquals(three.style, two.style)
        assertEquals(bystander, removed.document.layers.first())
        rule.onNodeWithTag("pro-cubic-contour-${contours[1].id}").assertIsSelected()
        val removedPixels = export(work, owned, chooseFormat = false)
        assertEquals(0, intersectedPixels[56 * EDGE + 72])
        assertEquals(Color.RED, removedPixels[56 * EDGE + 72])
        assertEquals(Color.RED, removedPixels[common.second * EDGE + common.first])
        assertEquals(Color.BLUE, removedPixels[16 * EDGE + 16])

        history("Undo")
        rule.waitUntil(15_000) { work.document.value == intersection.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == removed.document }
        val editedName = "Two outlines after removal"
        option("Save project as…")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(editedName)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == editedName }
        val savedTwo = requireNotNull(ProStore.loadNamed(work.context, editedName))
        assertEquals(removed.document, savedTwo.content.document)
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        text(editedName, scroll = true)
        rule.waitUntil(15_000) { work.document.value == removed.document && work.session.value.saveTarget.savedRef == savedTwo.project }
        assertArrayEquals(removedPixels, export(work, owned, chooseFormat = true))

        selectPath()
        tag("pro-cubic-edit-nodes")
        tag("pro-cubic-contour-${contours[1].id}")
        val beforeSingle = snapshot(work)
        tag("pro-cubic-remove-outline")
        rule.waitUntil(15_000) { work.document.value.layers.last().cubicPath?.contours?.size == 1 }
        val single = snapshot(work)
        assertCheckpoint(beforeSingle, single)
        val survivor = requireNotNull(single.document.layers.last().cubicPath)
        assertNull(survivor.booleanOperation)
        assertEquals(two.id, survivor.id)
        assertEquals(two.layerId, survivor.layerId)
        assertEquals(two.referenceSize, survivor.referenceSize)
        assertEquals(listOf(contours.last()), survivor.contours)
        assertEquals(two.style, survivor.style)
        assertEquals(removed.document.layers.last().copy(cubicPath = survivor), single.document.layers.last())
        assertEquals(bystander, single.document.layers.first())
        rule.onNodeWithTag("pro-cubic-node-${contours.last().nodes.first().id}").assertIsSelected()
        remove.assertDoesNotExist()

        val singlePixels = export(work, owned, chooseFormat = false)
        assertEquals(0, removedPixels[74 * EDGE + 69])
        assertEquals(Color.RED, singlePixels[74 * EDGE + 69])
        assertEquals(Color.GREEN, singlePixels[53 * EDGE + 70])
        assertEquals(0, singlePixels[42 * EDGE + 77])
        assertEquals(Color.BLUE, singlePixels[16 * EDGE + 16])

        history("Undo")
        rule.waitUntil(15_000) { work.document.value == removed.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == single.document }

        val singleName = "One remaining outline"
        option("Save project as…")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(singleName)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == singleName }
        val savedSingle = requireNotNull(ProStore.loadNamed(work.context, singleName))
        assertEquals(single.document, savedSingle.content.document)
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        text(singleName, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == single.document && work.session.value.saveTarget.savedRef == savedSingle.project
        }
        assertArrayEquals(singlePixels, export(work, owned, chooseFormat = true))
        assertEquals(removed.document, ProStore.loadNamed(work.context, editedName)?.content?.document)
        assertEquals(intersection.document, ProStore.loadNamed(work.context, resultName)?.content?.document)
        assertEquals(originalThree, ProStore.loadNamed(work.context, threeSource)?.content?.document)
    }

    @Test fun intersectingDisjointCubicOutlinesReopensAsAStillEditableTransparentLayer() =
        withWork { work, owned -> verifyOverlapBoolean(work, owned, disjoint = true) }

    @Test fun excludingCubicOverlapUsesTheInlineOwnerAndReopensBothEditableOutlines() =
        withWork { work, owned -> verifyOverlapBoolean(work, owned, disjoint = false) }

    private fun verifyOverlapBoolean(work: Work, owned: MutableList<Uri>, disjoint: Boolean) {
        fun id(n: Int) = "20af4bcd-b345-4745-86d0-" + n.toString().padStart(12, '0')
        fun point(x: Double, y: Double) = ProGeometryPoint(x, y)
        val radius = if (disjoint) .14 else .25
        val tangent = .5522847498307936 * radius
        fun oval(index: Int, x: Double): ProCubicContour {
            val edge = index * 10
            return ProCubicContour(id(index), true, listOf(
                ProCubicNode(id(edge), point(x + radius, .5),
                    point(x + radius, .5 - tangent), point(x + radius, .5 + tangent)),
                ProCubicNode(id(edge + 1), point(x, .5 + radius),
                    point(x + tangent, .5 + radius), point(x - tangent, .5 + radius)),
                ProCubicNode(id(edge + 2), point(x - radius, .5),
                    point(x - radius, .5 + tangent), point(x - radius, .5 - tangent)),
                ProCubicNode(id(edge + 3), point(x, .5 - radius),
                    point(x - tangent, .5 - radius), point(x + tangent, .5 - radius))
            ))
        }
        val first = oval(3, .34)
        val second = oval(4, .66)
        val size = ProPixelSize(EDGE, EDGE)
        val path = ProCubicPath(id(2), id(1), size, listOf(first, second),
            ProVectorStyle(fillArgb = Color.RED, stroke = ProVectorStroke(Color.GREEN, 2.0)))
        val layer = ProLayer("", name = "Editable oval pair", kind = ProLayerKind.SHAPE, layerId = id(1), cubicPath = path)
        val initial = ProDocument(listOf(layer), background = ProBackground.TRANSPARENT, canvasSize = size)
        val sourceName = "Original editable oval pair"
        assertTrue(ProStore.save(work.context, sourceName, initial))
        option("Open project…")
        text(sourceName, scroll = true)
        rule.waitUntil(15_000) { work.document.value == initial && work.session.value.saveTarget.savedRef?.name == sourceName }

        fun selectPath() {
            rule.openProTool("Layers")
            tag("pro-layer-0")
            rule.openProTool("Shapes")
        }
        fun stage(kind: ProCubicBooleanKind) {
            tag("pro-cubic-difference-open")
            val action = if (kind == ProCubicBooleanKind.INTERSECT) "intersect" else "xor"
            tag("pro-cubic-boolean-${action}")
            rule.onNodeWithTag("pro-cubic-boolean-${action}").assertIsSelected()
        }
        fun apply(kind: ProCubicBooleanKind): Snapshot {
            val before = snapshot(work)
            stage(kind)
            tag("pro-cubic-difference-apply")
            rule.waitUntil(15_000) { work.document.value.layers.single().cubicPath?.booleanOperation?.kind == kind }
            return snapshot(work).also {
                assertCheckpoint(before, it)
                assertEquals(path.contours, it.path.contours)
                assertEquals(path.style, it.path.style)
                assertEquals(ProCubicBoolean(kind, first.id, second.id), it.path.booleanOperation)
            }
        }
        selectPath()
        val kind = if (disjoint) ProCubicBooleanKind.INTERSECT else ProCubicBooleanKind.XOR
        val before = snapshot(work)
        stage(kind)
        tag("pro-cubic-difference-cancel")
        assertEquals(before.document, snapshot(work).document)
        assertEquals(before.session.history, snapshot(work).session.history)

        val undoTarget = if (disjoint) initial else {
            stage(kind)
            lateinit var departedApply: () -> Boolean
            rule.onNodeWithTag("pro-cubic-difference-apply")
                .performSemanticsAction(SemanticsActions.OnClick) { departedApply = it }
            rule.openProTool("Layers")
            val departed = snapshot(work)
            rule.runOnIdle { departedApply() }
            assertEquals(initial, snapshot(work).document)
            assertEquals(departed.session.history, snapshot(work).session.history)
            tag("pro-layer-0")
            rule.openProTool("Shapes")
            val intersected = apply(ProCubicBooleanKind.INTERSECT)
            val overlap = export(work, owned, chooseFormat = true, pendingDownload = true)
            assertEquals(Color.RED, overlap[64 * EDGE + 64])
            assertEquals(0, overlap[64 * EDGE + 45])
            assertEquals(0, overlap[64 * EDGE + 83])
            selectPath()
            intersected.document
        }
        val applied = apply(kind)
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == undoTarget }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == applied.document }

        val pixels = export(work, owned, chooseFormat = disjoint, pendingDownload = true)
        if (disjoint) {
            assertTrue(pixels.all { it == 0 })
        } else {
            assertEquals(Color.RED, pixels[64 * EDGE + 45])
            assertEquals(0, pixels[64 * EDGE + 64])
            assertEquals(Color.RED, pixels[64 * EDGE + 83])
            // The centered 83.2px path frame projects local x=.09 to artboard x=29.888.
            assertEquals(Color.RED, pixels[64 * EDGE + 36])
            assertEquals(0, pixels[64 * EDGE + 24])
        }
        option("Save project as…")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
        val named = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(applied.document, named.content.document)
        assertEquals(70, JSONObject(ProStore.encode(named.content.document)).getInt("version"))

        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        text(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == applied.document && work.session.value.saveTarget.savedRef == named.project
        }
        assertArrayEquals(pixels, export(work, owned, chooseFormat = true, pendingDownload = true))
        selectPath()
        tag("pro-cubic-edit-nodes")
        tag("pro-cubic-contour-${first.id}")
        rule.onNodeWithTag("pro-cubic-node-${first.nodes.first().id}").assertIsSelected()
        tag("pro-cubic-contour-${second.id}")
        val node = second.nodes.first()
        rule.onNodeWithTag("pro-cubic-node-${node.id}").assertIsSelected()
        val editBefore = snapshot(work)
        moveFramePoint(node.anchor.x.toFloat(), node.anchor.y.toFloat(),
            (node.anchor.x + .06).toFloat(), node.anchor.y.toFloat())
        rule.waitUntil(15_000) { work.document.value.layers.single().cubicPath != applied.path }
        val edited = snapshot(work)
        assertCheckpoint(editBefore, edited)
        assertEquals(first, edited.path.contours.first())
        assertEquals(second.nodes.map { it.id }, edited.path.contours.last().nodes.map { it.id })
        assertEquals(node.anchor.x + .06, edited.path.contours.last().nodes.first().anchor.x, .03)
        assertEquals(applied.path.booleanOperation, edited.path.booleanOperation)
        assertEquals(initial, ProStore.loadNamed(work.context, sourceName)?.content?.document)
        assertEquals(applied.document, ProStore.loadNamed(work.context, work.name)?.content?.document)
    }

    @Test fun reversingTheChosenContourAndChangingItsFillRuleSurviveNamedOpen() = withWork { work, owned ->
        fun id(n: Int) = "33f19200-0000-4000-8000-" + n.toString().padStart(12, '0')
        fun rectangle(n: Int, name: String, x: Float, y: Float, edge: Float, color: Int) =
            ProLayer("", name = name, x = x, y = y, kind = ProLayerKind.SHAPE, layerId = id(n),
                edits = EditDocument(creative = CreativeDocument(shapes = listOf(
                    ShapeOverlay(kind = ShapeKind.RECTANGLE, color = color, width = edge, height = edge, filled = true)
                ))))
        val bystander = rectangle(1, "Blue corner", .125f, .125f, .125f, Color.BLUE)
        val lower = rectangle(2, "Red outer", .5f, .5f, .5f, Color.RED)
        val upper = rectangle(3, "Green center", .5f, .5f, .25f, Color.GREEN)
        val original = ProDocument(listOf(bystander, lower, upper), background = ProBackground.TRANSPARENT,
            canvasSize = ProPixelSize(EDGE, EDGE))
        val sourceName = "Contour seed"
        assertTrue(ProStore.save(work.context, sourceName, original))
        option("Open project…")
        text(sourceName, scroll = true)
        rule.waitUntil(15_000) { work.document.value == original && work.session.value.saveTarget.savedRef?.name == sourceName }
        rule.openProTool("Layers")
        tag("pro-group-select")
        tag("pro-layer-1")
        tag("pro-layer-2")
        tag("pro-rectangle-boolean-open")
        waitText("Bottom · Red outer")
        waitText("Top · Green center")
        tag("pro-rectangle-boolean-subtract")
        tag("pro-rectangle-boolean-apply")
        rule.waitUntil(15_000) { work.document.value.layers.lastOrNull()?.cubicPath?.contours?.size == 2 }
        val cut = snapshot(work)
        val path = requireNotNull(cut.document.layers.last().cubicPath)
        assertEquals(ProVectorFillRule.EVEN_ODD, path.style.fillRule)
        fun signedArea(contour: ProCubicContour): Double =
            contour.nodes.indices.sumOf { index ->
                val p = contour.nodes[index].anchor
                val q = contour.nodes[(index + 1) % contour.nodes.size].anchor
                p.x * q.y - q.x * p.y
            } / 2
        val inner = path.contours.minBy { kotlin.math.abs(signedArea(it)) }
        val outer = path.contours.single { it.id != inner.id }
        assertTrue(signedArea(inner) * signedArea(outer) < 0.0)
        val before = export(work, owned, chooseFormat = true)
        assertEquals(0, before[64 * EDGE + 64])

        rule.openProTool("Shapes")
        tag("pro-cubic-edit-nodes")
        tag("pro-cubic-contour-${inner.id}")
        tag("pro-cubic-contour-reverse")
        rule.waitUntil(15_000) { work.document.value.layers.last().cubicPath != path }
        val reversed = snapshot(work)
        assertCheckpoint(cut, reversed)
        val affected = requireNotNull(reversed.document.layers.last().cubicPath)
        val afterInner = affected.contours.single { it.id == inner.id }
        assertEquals(path.id, affected.id)
        assertEquals(path.layerId, affected.layerId)
        assertEquals(path.style, affected.style)
        assertEquals(outer, affected.contours.single { it.id == outer.id })
        assertEquals(-signedArea(inner), signedArea(afterInner), 1e-12)
        assertEquals(listOf(inner.nodes.first().id) + inner.nodes.drop(1).asReversed().map { it.id },
            afterInner.nodes.map { it.id })
        assertArrayEquals(before, export(work, owned, chooseFormat = false))

        tag("pro-cubic-fill-rule-nonzero")
        rule.waitUntil(15_000) {
            work.document.value.layers.last().cubicPath?.style?.fillRule == ProVectorFillRule.NONZERO
        }
        val filled = snapshot(work)
        assertCheckpoint(reversed, filled)
        val result = requireNotNull(filled.document.layers.last().cubicPath)
        assertEquals(affected.contours, result.contours)
        assertEquals(affected.style.copy(fillRule = ProVectorFillRule.NONZERO), result.style)
        assertEquals(bystander, filled.document.layers.first())
        val png = export(work, owned, chooseFormat = false)
        assertEquals(Color.RED, png[64 * EDGE + 64])
        assertEquals(Color.RED, png[64 * EDGE + 36])
        assertEquals(Color.BLUE, png[16 * EDGE + 16])
        assertEquals(0, png[64 * EDGE + 100])
        val changed = png.indices.filter { png[it] != before[it] }
        assertTrue(changed.isNotEmpty())
        assertTrue(changed.all { it % EDGE in 48 until 80 && it / EDGE in 48 until 80 })
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == reversed.document }
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == cut.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == reversed.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == filled.document }

        option("Save project as…")
        val name = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
        name.performTextReplacement(work.name)
        name.assertTextContains(work.name, substring = false)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(filled.document, saved.content.document)
        val native = ProStore.encode(saved.content.document)
        assertEquals(18, JSONObject(native).getInt("version"))
        assertEquals(native, ProStore.encode(requireNotNull(ProStore.decode(native))))
        assertEquals(original, ProStore.loadNamed(work.context, sourceName)?.content?.document)

        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        text(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == filled.document && work.session.value.saveTarget.savedRef == saved.project
        }
        assertArrayEquals(png, export(work, owned, chooseFormat = true))
    }

    @Test fun authoredVectorPerspectiveMatchesIndependentPixelsAndInverseEditingAfterOpen() =
        withWork { work, owned ->
            fun id(n: Int) = "892db6f2-4d61-44b9-a689-" + n.toString().padStart(12, '0')
            val color = Color.MAGENTA
            val nodes = listOf(
                ProCubicNode(id(4), ProGeometryPoint(.2, .2)),
                ProCubicNode(id(5), ProGeometryPoint(.8, .2)),
                ProCubicNode(id(6), ProGeometryPoint(.8, .8)),
                ProCubicNode(id(7), ProGeometryPoint(.2, .8))
            )
            val size = ProPixelSize(EDGE, EDGE)
            val path = ProCubicPath(id(2), id(1), size, listOf(ProCubicContour(id(3), true, nodes)),
                ProVectorStyle(fillArgb = color))
            val layer = ProLayer(uri = "", name = "Vector card", kind = ProLayerKind.SHAPE,
                layerId = id(1), cubicPath = path, scale = (1.0 / .65).toFloat())
            val initial = ProDocument(listOf(layer), background = ProBackground.TRANSPARENT, canvasSize = size)
            val affine = initial.copy(layers = listOf(layer.copy(advancedPrecision = ProPrecisionTransform(skewX = .1))))
            val affineBytes = ProStore.encode(affine)
            fun record(root: JSONObject) = root.getJSONArray("layers").getJSONObject(0)
                .getJSONObject("advancedPrecision")
            assertEquals(20, JSONObject(affineBytes).getInt("version"))
            assertEquals(1, record(JSONObject(affineBytes)).getInt("version"))
            assertFalse(record(JSONObject(affineBytes)).has("perspectiveX"))
            assertEquals(affineBytes, ProStore.encode(requireNotNull(ProStore.decode(affineBytes))))

            val sourceName = "Vector perspective source"
            assertTrue(ProStore.save(work.context, sourceName, initial))
            option("Open project…")
            text(sourceName, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == initial && work.session.value.saveTarget.savedRef?.name == sourceName
            }
            val before = snapshot(work)
            val unwarped = export(work, owned, chooseFormat = true)
            fun at(pixels: IntArray, x: Int, y: Int) = pixels[y * EDGE + x]
            assertEquals(color, at(unwarped, 101, 35))
            assertEquals(0, at(unwarped, 23, 90))
            assertEquals(color, at(unwarped, 90, 26))
            assertEquals(0, at(unwarped, 28, 104))

            fun changeAxes() {
                for ((axis, value) in listOf("x" to .25f, "y" to -.125f)) {
                    rule.onNodeWithTag("pro-advanced-perspective-$axis").performScrollTo()
                        .assertIsDisplayed().assertIsEnabled().performSemanticsAction(SemanticsActions.SetProgress) {
                            assertTrue(it(value))
                        }
                }
            }
            fun open() {
                rule.openProTool("Transform")
                tag("pro-advanced-transform-open")
            }
            open()
            changeAxes()
            tag("pro-advanced-transform-cancel")
            assertEquals(before.document, snapshot(work).document)
            assertEquals(before.session.history, snapshot(work).session.history)
            open()
            changeAxes()
            rule.waitUntil(15_000) {
                rule.onAllNodes(hasTestTag("pro-advanced-transform-apply") and isEnabled())
                    .fetchSemanticsNodes().isNotEmpty()
            }
            tag("pro-advanced-transform-apply")
            val authored = ProPrecisionTransform(perspectiveX = .25, perspectiveY = -.125)
            rule.waitUntil(15_000) { work.document.value.layers.single().advancedPrecision == authored }
            val edited = snapshot(work)
            assertCheckpoint(before, edited)
            assertEquals(layer.copy(advancedPrecision = authored), edited.layer)
            assertEquals(path, edited.path)
            val pixels = export(work, owned, chooseFormat = false)
            // Independent homogeneous corners are (24.10,24.10), (98.52,29.48),
            // (101.01,101.01), and (20.73,107.27) at this 128px artboard.
            assertEquals(0, at(pixels, 101, 35))
            assertEquals(color, at(pixels, 23, 90))
            assertEquals(0, at(pixels, 90, 26))
            assertEquals(color, at(pixels, 28, 104))
            assertEquals(color, at(pixels, 64, 64))
            assertEquals(0, at(pixels, 12, 12))

            history("Undo")
            rule.waitUntil(15_000) { work.document.value == initial }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == edited.document }
            option("Save project as…")
            val name = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
            name.performTextReplacement(work.name)
            name.assertTextContains(work.name, substring = false)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(edited.document, saved.content.document)
            val native = ProStore.encode(saved.content.document)
            assertEquals(45, JSONObject(native).getInt("version"))
            assertEquals(2, record(JSONObject(native)).getInt("version"))
            assertEquals(native, ProStore.encode(requireNotNull(ProStore.decode(native))))
            assertNull(ProStore.decode(JSONObject(native).put("version", 20).toString()))
            assertNull(ProStore.decode(JSONObject(affineBytes).put("version", 45).toString()))
            val neutral = JSONObject(native)
            record(neutral).put("perspectiveX", "0000000000000000").put("perspectiveY", "0000000000000000")
            assertNull(ProStore.decode(neutral.toString()))
            val badAxis = JSONObject(native)
            record(badAxis).put("perspectiveX", "7ff8000000000000")
            assertNull(ProStore.decode(badAxis.toString()))
            val linkedRecipe = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
                ProSelectionShape.Rectangle(.3, .3, .7, .7))))
            val mask = requireNotNull(ProCompoundMask.attach(linkedRecipe, layer, EDGE, EDGE))
            val masked = initial.copy(layers = listOf(layer.copy(compoundMask = mask)))
            val maskedWire = ProStore.encode(masked)
            assertEquals(masked, ProStore.decode(maskedWire))
            val illegalPair = JSONObject(maskedWire).put("version", 45)
            illegalPair.getJSONArray("layers").getJSONObject(0)
                .put("advancedPrecision", record(JSONObject(native)))
            assertNull(ProStore.decode(illegalPair.toString()))

            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            text(work.name, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == edited.document && work.session.value.saveTarget.savedRef == saved.project
            }
            assertArrayEquals(pixels, export(work, owned, chooseFormat = true))
            val protected = snapshot(work)
            rule.openProTool("Select")
            text("Combine shapes", scroll = true)
            canvas.performTouchInput {
                val edge = minOf(width, height) * .2f
                swipe(center - Offset(edge, edge), center + Offset(edge, edge), durationMillis = 350)
            }
            text("Apply linked mask", scroll = true)
            waitText("Reset vector perspective to attach a linked selection. Your draft is still available.")
            assertEquals(protected.document, snapshot(work).document)
            assertEquals(protected.session.history, snapshot(work).session.history)
            rule.onNodeWithText("Apply linked mask").assertIsEnabled()

            rule.openProTool("Shapes")
            tag("pro-cubic-edit-nodes")
            val reopened = snapshot(work)
            val localX = .34f
            val localY = .29f
            val divisor = 1f + .25f * (localX - .5f) - .125f * (localY - .5f)
            canvas.performTouchInput {
                val screenEdge = minOf(width, height).toFloat()
                click(center + Offset((localX - .5f) * screenEdge / divisor,
                    (localY - .5f) * screenEdge / divisor))
            }
            rule.waitUntil(15_000) { work.document.value.layers.single().cubicPath != path }
            val moved = snapshot(work)
            assertCheckpoint(reopened, moved)
            assertEquals(authored, moved.layer.advancedPrecision)
            assertEquals(id(4), moved.first.id)
            assertEquals(localX.toDouble(), moved.first.anchor.x, .025)
            assertEquals(localY.toDouble(), moved.first.anchor.y, .025)
            assertEquals(nodes.drop(1), moved.path.contours.single().nodes.drop(1))
            assertEquals(edited.document, ProStore.loadNamed(work.context, work.name)?.content?.document)
        }

    private fun clickFramePoint(x: Float, y: Float) {
        canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            click(center + Offset((x - .5f) * .65f * edge, (y - .5f) * .65f * edge))
        }
    }

    private fun moveFramePoint(x0: Float, y0: Float, x1: Float, y1: Float) {
        canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            swipe(center + Offset((x0 - .5f) * .65f * edge, (y0 - .5f) * .65f * edge),
                center + Offset((x1 - .5f) * .65f * edge, (y1 - .5f) * .65f * edge),
                durationMillis = 420)
        }
    }

    private fun solidCutoutFixture(layerName: String): ProDocument {
        val size = ProPixelSize(EDGE, EDGE)
        fun id(n: Int) = "cf439100-0000-4000-8000-" + n.toString().padStart(12, '0')
        fun rectangle(index: Int, near: Int, far: Int): ProCubicContour {
            val corners = listOf(near to near, far to near, far to far, near to far)
            return ProCubicContour(id(index), true, corners.mapIndexed { node, (x, y) ->
                ProCubicNode(id(index * 10 + node), ProGeometryPoint(x.toDouble() / EDGE, y.toDouble() / EDGE))
            })
        }
        val outer = rectangle(3, 16, 112)
        val inner = rectangle(4, 48, 80)
        val path = ProCubicPath(id(2), id(1), size, listOf(outer, inner),
            ProVectorStyle(fillArgb = Color.RED, stroke = ProVectorStroke(Color.GREEN, 2.0)),
            ProCubicBoolean(ProCubicBooleanKind.DIFFERENCE, outer.id, inner.id))
        val layer = ProLayer("", name = layerName, scale = (1.0 / .65).toFloat(), kind = ProLayerKind.SHAPE,
            layerId = id(1), cubicPath = path)
        return ProDocument(listOf(layer), background = ProBackground.TRANSPARENT, canvasSize = size)
    }

    private fun snapshot(work: Work) = rule.runOnIdle { Snapshot(work.document.value, work.session.value) }

    private fun assertCheckpoint(before: Snapshot, after: Snapshot, sourceRevisionDelta: Long = 0L) {
        assertEquals(before.session.history.undo.size + 1, after.session.history.undo.size)
        assertEquals(before.document, after.session.history.undo.last().document)
        assertEquals(before.session.contentRevision + 1L, after.session.contentRevision)
        assertEquals(before.session.sourceRevision + sourceRevisionDelta, after.session.sourceRevision)
        assertTrue(after.session.history.redo.isEmpty())
    }

    private fun history(label: String) {
        rule.onNodeWithContentDescription(label, substring = false).assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
    }

    private fun tag(tag: String) {
        rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
    }

    private fun text(label: String, scroll: Boolean = false) {
        val node = rule.onNodeWithText(label, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun waitText(label: String) {
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText(label, substring = false).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun option(label: String) {
        text("Options")
        text(label, scroll = true)
    }

    private fun export(
        work: Work, owned: MutableList<Uri>, chooseFormat: Boolean, pendingDownload: Boolean = false
    ): IntArray {
        val collection = if (pendingDownload) MediaStore.Downloads.EXTERNAL_CONTENT_URI
            else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val destination = checkNotNull(resolver.insert(collection,
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-cubic-output-${System.nanoTime()}.png")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            })).also { owned += it }
        checkNotNull(resolver.openOutputStream(destination)).use { it.write(byteArrayOf(31, 47, 59, 71)) }
        if (!pendingDownload) {
            resolver.update(destination, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        }
        rule.runOnIdle { work.destination = destination }
        option("Export image…")
        if (chooseFormat) {
            text("JPEG · JPG  ▾")
            text("PNG · Lossless")
        }
        text("Save PNG")
        rule.waitUntil(15_000) {
            val bytes = checkNotNull(resolver.openInputStream(destination)).use { it.readBytes() }
            bytes.size > PNG_END.size && bytes.takeLast(PNG_END.size) == PNG_END &&
                PendingExportJournal(work.context.filesDir).read(ExportWorkspace.PRO) == null
        }
        val image = checkNotNull(resolver.openInputStream(destination)?.use(BitmapFactory::decodeStream))
        try {
            assertEquals(EDGE, image.width)
            assertEquals(EDGE, image.height)
            return IntArray(EDGE * EDGE).also { image.getPixels(it, 0, EDGE, 0, 0, EDGE, EDGE) }
        } finally { image.recycle() }
    }

    private fun withWork(test: (Work, MutableList<Uri>) -> Unit) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-cubic-gesture-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        val work = Work(context, "Cubic path " + System.nanoTime().toString().takeLast(10))
        val owned = mutableListOf<Uri>()
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
                ) {
                    check(contract is ActivityResultContracts.StartActivityForResult)
                    val intent = input as Intent
                    check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png")
                    work.outputPickers++
                    dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(checkNotNull(work.destination)))
                }
            }
        }
        try {
            rule.setContent {
                if (work.mounted.value) key(work.generation.intValue) {
                    CompositionLocalProvider(LocalContext provides context, LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            ProWorkspaceScreenContent(
                                document = work.document.value, onDocument = { work.document.value = it },
                                onBack = {}, onSwitch = {},
                                session = work.session.value, onSession = { work.session.value = it }
                            )
                        }
                    }
                }
            }
            test(work, owned)
        } finally {
            rule.runOnIdle { work.mounted.value = false }
            rule.waitForIdle()
            ProStore.delete(context, work.name)
            owned.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    private companion object {
        const val EDGE = 128
        val STROKE = 0xff056d71.toInt()
        val FILL = 0xff8ad5c0.toInt()
        val PNG_END = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
    }
}
