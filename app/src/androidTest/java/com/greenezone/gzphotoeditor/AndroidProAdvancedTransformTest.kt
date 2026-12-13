package com.greenezone.gzphotoeditor

import android.app.Activity
import android.app.ActivityManager
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlendMode
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProCanvasSetup
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.editor.NamedProject
import com.greenezone.gzphotoeditor.ui.ProAuthoredGuidesSemanticsKey
import com.greenezone.gzphotoeditor.ui.ProGuideMatch
import com.greenezone.gzphotoeditor.ui.ProGuideMatchSemanticsKey
import com.greenezone.gzphotoeditor.ui.ProViewportSemanticsKey
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import com.greenezone.gzphotoeditor.editor.BrushPoint
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.CropFrame
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EmbeddedProProjectFile
import com.greenezone.gzphotoeditor.editor.ImagePipeline
import com.greenezone.gzphotoeditor.editor.GeometryMath
import com.greenezone.gzphotoeditor.editor.ProCompoundMask
import com.greenezone.gzphotoeditor.editor.ProCompoundSelection
import com.greenezone.gzphotoeditor.editor.ProCubicContour
import com.greenezone.gzphotoeditor.editor.ProCubicNode
import com.greenezone.gzphotoeditor.editor.ProCubicPath
import com.greenezone.gzphotoeditor.editor.ProGeometryPoint
import com.greenezone.gzphotoeditor.editor.ProVectorStyle
import com.greenezone.gzphotoeditor.editor.ProAuthoredSelectionStep
import com.greenezone.gzphotoeditor.editor.ProGroupCompositing
import com.greenezone.gzphotoeditor.editor.ProEffectInstance
import com.greenezone.gzphotoeditor.editor.ProEffectOwner
import com.greenezone.gzphotoeditor.editor.ProEffectScope
import com.greenezone.gzphotoeditor.editor.ProEffectStack
import com.greenezone.gzphotoeditor.editor.ProPixelEffect
import com.greenezone.gzphotoeditor.editor.ProGroupMaskCanvasExtent
import com.greenezone.gzphotoeditor.editor.ProGroupMask
import com.greenezone.gzphotoeditor.editor.ProGroupMaskPlacement
import com.greenezone.gzphotoeditor.editor.ProGroupMaskPixelBase
import com.greenezone.gzphotoeditor.editor.ProImportedPixelMask
import com.greenezone.gzphotoeditor.editor.ProMaskCoverage
import com.greenezone.gzphotoeditor.editor.ProMaskPoint
import com.greenezone.gzphotoeditor.editor.ProMaskStroke
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.ProLayerPrecision
import com.greenezone.gzphotoeditor.editor.ProLayerTree
import com.greenezone.gzphotoeditor.editor.ShapeOverlay
import com.greenezone.gzphotoeditor.editor.ProCanvasExtent
import com.greenezone.gzphotoeditor.editor.ProCanvasExtentChange
import com.greenezone.gzphotoeditor.editor.ProImageGeometry
import com.greenezone.gzphotoeditor.editor.ProImageSize
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerKind
import com.greenezone.gzphotoeditor.editor.ProMaskSource
import com.greenezone.gzphotoeditor.editor.ProMath
import com.greenezone.gzphotoeditor.editor.ProRaster
import com.greenezone.gzphotoeditor.editor.ProPaintedMask
import com.greenezone.gzphotoeditor.editor.ProPaintedMaskAttachment
import com.greenezone.gzphotoeditor.editor.ProMaskArtboardPose
import com.greenezone.gzphotoeditor.editor.ProPaintedMaskProjection
import com.greenezone.gzphotoeditor.editor.ProPrecisionTransform
import com.greenezone.gzphotoeditor.editor.ProSelection
import com.greenezone.gzphotoeditor.editor.ProSelectionKind
import com.greenezone.gzphotoeditor.editor.ProSelectionCombine
import com.greenezone.gzphotoeditor.editor.ProSelectionOperation
import com.greenezone.gzphotoeditor.editor.ProSelectionShape
import com.greenezone.gzphotoeditor.editor.ProToolMath
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.ProBlend
import com.greenezone.gzphotoeditor.editor.ProPrecisionPngRef
import com.greenezone.gzphotoeditor.editor.RegularWorkingProfile
import com.greenezone.gzphotoeditor.editor.withLayerTree
import com.greenezone.gzphotoeditor.editor.withNewLayerId
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class AndroidProAdvancedTransformTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val canvas get() = rule.onNodeWithTag("pro-canvas")
    private val resolver get() = rule.activity.contentResolver

    private class Work(
        val context: Context, val photo: Uri, val name: String, val ownedPhotos: File?
    ) {
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val document = mutableStateOf(ProDocument())
        val session = mutableStateOf(ProWorkspaceSession())
        var output: Uri? = null
        var pickedPhotos = 0
        var outputPickers = 0
    }

    private data class Snapshot(val document: ProDocument, val session: ProWorkspaceSession) {
        val layer get() = document.layers.single()
    }

    @Test fun advancedLayerDraftUsesExactPixelsAndSurvivesNamedReopen() = withWork { work, owned ->
        val source = bytes(work.photo)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
        waitForEditableCanvas()
        val initial = snapshot(work)
        assertNull(initial.layer.advancedPrecision)
        assertEquals(BLUE, canvasPixel(.63f, .69f))

        rule.openProTool("Transform")
        tag("pro-advanced-transform-open")
        setField("scale-x", .5f)
        setField("scale-y", .75f)
        setField("skew-x", .25f)
        setField("pivot-x", .25f)
        rule.waitUntil(15_000) { canvasPixel(.63f, .69f) == RED }
        val draft = snapshot(work)
        assertEquals(initial.document, draft.document)
        assertEquals(initial.session.history, draft.session.history)
        tag("pro-advanced-transform-cancel")
        rule.waitUntil(15_000) { canvasPixel(.63f, .69f) == BLUE }
        assertEquals(initial.document, snapshot(work).document)

        tag("pro-advanced-transform-open")
        setField("scale-x", .5f)
        setField("scale-y", .75f)
        setField("skew-x", .25f)
        setField("pivot-x", .25f)
        tag("pro-advanced-transform-apply")
        rule.waitUntil(15_000) { work.document.value.layers.single().advancedPrecision == POSE }
        val advanced = snapshot(work)
        assertEquals(initial.layer.layerId, advanced.layer.layerId)
        assertEquals(initial.layer.nativePlacementId, advanced.layer.nativePlacementId)
        assertEquals(initial.layer.copy(advancedPrecision = POSE), advanced.layer)
        assertEquals(initial.session.history.undo.size + 1, advanced.session.history.undo.size)
        assertEquals(initial.document, advanced.session.history.undo.last().document)
        assertEquals(initial.session.contentRevision + 1L, advanced.session.contentRevision)
        assertEquals(initial.session.sourceRevision, advanced.session.sourceRevision)

        // Independent affine oracle: x=.5+.5(u-.25)+.1875(v-.5), y=.5+.75(v-.5).
        // At x=.63 the source shifts from its blue half near the top to its red half below.
        val png = exportPng(work, owned, chooseFormat = true)
        assertEquals(BLUE, png[20 * EDGE + 40])
        assertEquals(RED, png[44 * EDGE + 40])
        assertEquals(0, Color.alpha(png[32 * EDGE + 14]))
        // y=.125 is the top edge. Row 9 is inside at y=9.5/64 and maps to red;
        // row 6 is outside at y=6.5/64 and must still be transparent.
        assertEquals(RED, png[9 * EDGE + 32])
        assertEquals(0, Color.alpha(png[6 * EDGE + 32]))
        assertArrayEquals(source, bytes(work.photo))

        history("Undo")
        rule.waitUntil(15_000) { work.document.value == initial.document && canvasPixel(.63f, .69f) == BLUE }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == advanced.document && canvasPixel(.63f, .69f) == RED }
        option("Save project")
        val nameField = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
        nameField.performTextReplacement(work.name)
        nameField.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(work.name)))
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        waitText("Editable Pro project saved")
        rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(advanced.document, saved.content.document)
        val wire = JSONObject(ProStore.encode(saved.content.document))
        assertEquals(20, wire.getInt("version"))
        val invalid = JSONObject(wire.toString())
        invalid.getJSONArray("layers").getJSONObject(0).getJSONObject("advancedPrecision")
            .put("scaleY", "7ff0000000000000")
        assertNull(ProStore.decode(invalid.toString()))

        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == saved.content.document && work.session.value.saveTarget.savedRef == saved.project
        }
        waitForEditableCanvas()
        assertArrayEquals(png, exportPng(work, owned, chooseFormat = true))
        rule.openProTool("Transform")
        tag("pro-advanced-transform-open")
        rule.onNodeWithTag("pro-advanced-transform-apply").assertIsNotEnabled()
        setField("scale-y", 1.25f)
        tag("pro-advanced-transform-apply")
        rule.waitUntil(15_000) { work.document.value.layers.single().advancedPrecision == POSE.copy(scaleY = 1.25) }
        assertArrayEquals(source, bytes(work.photo))
    }

    @Test fun exactAdvancedValuesStageAVisibleProjectionAndSurviveActualNamedOpen() = withWork { work, owned ->
        val source = bytes(work.photo)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
        waitForEditableCanvas()
        val initial = snapshot(work)
        val expected = ProPrecisionTransform(scaleX = .6253125, scaleY = .75, skewX = -.125, pivotX = .375)
        rule.openProTool("Transform")
        tag("pro-advanced-transform-open")

        fun dialogControl(id: String) = rule.onNodeWithTag(id).assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
        fun enter(axis: String) {
            tag("pro-advanced-exact-open")
            waitText("Exact transform value")
            rule.onNodeWithTag("pro-advanced-exact-axis-$axis").performScrollTo()
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }
        fun type(value: String) {
            val input = rule.onNodeWithTag("pro-advanced-exact-value").performScrollTo().assertIsDisplayed()
            input.performSemanticsAction(SemanticsActions.SetText) { assertTrue(it(AnnotatedString(value))) }
            input.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(value)))
        }
        fun set() {
            dialogControl("pro-advanced-exact-set")
            rule.waitUntil(10_000) { rule.onAllNodesWithTag("pro-advanced-exact-set").fetchSemanticsNodes().isEmpty() }
        }

        enter("scale-x")
        rule.onNodeWithTag("pro-advanced-exact-axis-perspective-x").assertExists()
        type("24.999999999999999999")
        rule.onNodeWithTag("pro-advanced-exact-set").assertIsNotEnabled()
        type("62.")
        rule.onNodeWithTag("pro-advanced-exact-set").assertIsNotEnabled()
        assertEquals(initial.document, snapshot(work).document)
        assertEquals(initial.session.history, snapshot(work).session.history)
        type("62.53125")
        set()

        enter("skew-y")
        type("39")
        dialogControl("pro-advanced-exact-cancel")
        enter("scale-y")
        type("75")
        set()
        enter("skew-x")
        type("12,5")
        rule.onNodeWithTag("pro-advanced-exact-sign").performScrollTo()
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.onNodeWithTag("pro-advanced-exact-value").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("-12,5")))
        set()
        enter("pivot-x")
        type("37.5")
        set()
        rule.waitUntil(15_000) { canvasPixel(.57f, .32f) == RED && canvasPixel(.57f, .70f) == BLUE }
        assertEquals(initial.document, snapshot(work).document)
        assertEquals(initial.session.history, snapshot(work).session.history)

        tag("pro-advanced-transform-apply")
        rule.waitUntil(15_000) { work.document.value.layers.single().advancedPrecision == expected }
        val changed = snapshot(work)
        assertEquals(initial.layer.copy(advancedPrecision = expected), changed.layer)
        assertEquals(initial.session.history.undo.size + 1, changed.session.history.undo.size)
        assertEquals(initial.document, changed.session.history.undo.last().document)
        assertEquals(initial.session.contentRevision + 1L, changed.session.contentRevision)
        assertEquals(initial.session.sourceRevision, changed.session.sourceRevision)
        val png = exportPng(work, owned, chooseFormat = true)
        // x = .5 + .6253125(u - .375) - .09375(v - .5), y = .5 + .75(v - .5).
        // At x=36.5/64 the two y centers map to u=.4515 and u=.5265 respectively.
        assertEquals(RED, png[20 * EDGE + 36])
        assertEquals(BLUE, png[44 * EDGE + 36])
        assertEquals(0, Color.alpha(png[32 * EDGE + 8]))
        assertEquals(0, Color.alpha(png[6 * EDGE + 36]))
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == initial.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == changed.document }

        option("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(changed.document, saved.content.document)
        assertEquals(20, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == changed.document && work.session.value.saveTarget.savedRef == saved.project
        }
        assertArrayEquals(png, exportPng(work, owned, chooseFormat = true))
        assertArrayEquals(source, bytes(work.photo))
    }

    @Test fun croppedPhotoPerspectiveUsesTheWarpedHitAndReopensTheNativeOutput() = withWork { work, owned ->
        fun id(index: Int) = "53b89200-0000-4000-8000-" + index.toString().padStart(12, '0')
        val largeSource = ProPixelSize(2000, 2000)
        val affinePhoto = ProImageGeometry.recordImport(
            ProLayer("content://fixture/perspective-detail", layerId = id(6), x = .85f, y = .85f, scale = .4f),
            largeSource, placementId = id(7)
        )
        val magnifiedPhoto = affinePhoto.copy(advancedPrecision = ProPrecisionTransform(
            pivotX = 1.0, pivotY = 1.0, perspectiveX = .25, perspectiveY = .25))
        // The visible corner has divisor .5 and Jacobian [[1200, 400], [400, 1200]].
        // Its largest stretch is 1600 pixels across the normalized source.
        for (preview in listOf(true, false)) {
            assertEquals(520 to 2_000_000L, ProRaster.imageDecodeBudget(affinePhoto, 1000, 1000, preview))
            val (edge, pixels) = ProRaster.imageDecodeBudget(magnifiedPhoto, 1000, 1000, preview)
            assertEquals(if (preview) 3_000_000L else 8_000_000L, pixels)
            val (decodedWidth, decodedHeight) = ImagePipeline.decodeSize(2000, 2000, edge, pixels)
            assertTrue("Decode must cover the corner stretch on both axes", minOf(decodedWidth, decodedHeight) >= 1600)
        }

        val sourceBytes = bytes(work.photo)
        val size = ProPixelSize(EDGE, EDGE)
        val photo = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = "Cropped perspective photo", layerId = id(1), scale = .5f,
                edits = EditDocument(cropFrame = CropFrame(.125f, .25f, .625f, .75f))),
            size, placementId = id(2)
        )
        val witness = ProLayer("", name = "Selection witness", kind = ProLayerKind.SHAPE, x = .08f, y = .08f,
            layerId = id(3), edits = EditDocument(creative = CreativeDocument(shapes =
                listOf(ShapeOverlay(width = .08f, height = .08f, color = Color.GREEN, filled = true)))))
        val initial = ProDocument(listOf(witness, photo), background = ProBackground.TRANSPARENT, canvasSize = size)
        val pose = ProPrecisionTransform(perspectiveX = .25, perspectiveY = -.125)
        assertEquals(ProPixelSize(32, 32), ProImageGeometry.editedSize(size, photo.edits))
        assertTrue(ProLayerPrecision.supportsPerspective(initial, photo))
        val affine = initial.copy(layers = listOf(witness, photo.copy(advancedPrecision = ProPrecisionTransform(scaleX = .75))))
        val oldWire = ProStore.encode(affine)
        val oldRecord = JSONObject(oldWire).getJSONArray("layers").getJSONObject(1).getJSONObject("advancedPrecision")
        assertEquals(20, JSONObject(oldWire).getInt("version"))
        assertEquals(1, oldRecord.getInt("version"))
        assertEquals("3fe8000000000000", oldRecord.getString("scaleX"))
        assertFalse(oldRecord.has("perspectiveX"))
        assertEquals(oldWire, ProStore.encode(requireNotNull(ProStore.decode(oldWire))))
        assertTrue(ProStore.save(work.context, work.name, initial))

        fun openNamed(expected: ProDocument) {
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == expected && work.session.value.saveTarget.savedRef?.name == work.name
            }
            waitForEditableCanvas()
        }
        fun stage() {
            tag("pro-advanced-transform-open")
            setField("perspective-x", .25f)
            tag("pro-advanced-exact-open")
            waitText("Exact transform value")
            tag("pro-advanced-exact-axis-perspective-y")
            rule.onNodeWithTag("pro-advanced-exact-value").performScrollTo()
                .performSemanticsAction(SemanticsActions.SetText) { assertTrue(it(AnnotatedString("-12.5"))) }
            rule.onNodeWithTag("pro-advanced-exact-set").assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            rule.waitUntil(15_000) {
                rule.onAllNodes(hasTestTag("pro-advanced-transform-apply") and isEnabled())
                    .fetchSemanticsNodes().isNotEmpty()
            }
            rule.waitUntil(15_000) { canvasPixel(15.5f / EDGE, 43.5f / EDGE) == RED }
        }

        openNamed(initial)
        rule.openProTool("Layers")
        tag("pro-layer-1")
        rule.openProTool("Transform")
        val before = snapshot(work)
        stage()
        assertEquals(before.document, snapshot(work).document)
        assertEquals(before.session.history, snapshot(work).session.history)
        tag("pro-advanced-transform-cancel")
        rule.waitUntil(15_000) { canvasPixel(15.5f / EDGE, 43.5f / EDGE) != RED }
        assertEquals(before.document, snapshot(work).document)
        assertEquals(before.session.history, snapshot(work).session.history)

        stage()
        tag("pro-advanced-transform-apply")
        rule.waitUntil(15_000) {
            work.document.value.layers[1].advancedPrecision == pose &&
                work.session.value.contentRevision == before.session.contentRevision + 1
        }
        val authored = snapshot(work)
        val layer = photo.copy(advancedPrecision = pose)
        assertEquals(initial.copy(layers = listOf(witness, layer)), authored.document)
        assertEquals(before.session.history.undo.size + 1, authored.session.history.undo.size)
        assertEquals(before.document, authored.session.history.undo.last().document)
        assertEquals(before.session.sourceRevision, authored.session.sourceRevision)

        // Independent projection of the post-crop half-size frame: both coordinates use this divisor.
        val corners = requireNotNull(ProLayerPrecision.projection(layer, EDGE, EDGE)).corners
        for ((index, corner) in listOf(0.0 to 0.0, 1.0 to 0.0, 1.0 to 1.0, 0.0 to 1.0).withIndex()) {
            val (u, v) = corner
            val qx = u - .5
            val qy = v - .5
            val divisor = 1 + .25 * qx - .125 * qy
            assertEquals(32 + 32 * qx / divisor, corners[index].x, 1e-8)
            assertEquals(32 + 32 * qy / divisor, corners[index].y, 1e-8)
        }
        val pixels = exportPng(work, owned, chooseFormat = true)
        fun at(x: Int, y: Int) = pixels[y * EDGE + x]
        assertEquals(RED, at(14, 45))
        assertEquals(0, Color.alpha(at(47, 20)))
        // The x=32 source color boundary lies at .75 in the cropped frame.
        assertEquals(RED, at(35, 32))
        assertEquals(BLUE, at(43, 32))

        val layerMask = ProSelection(kind = ProSelectionKind.RECTANGLE, centerX = .5f, centerY = .5f,
            width = .5f, height = .5f)
        assertFalse(ProMath.valid(authored.document.copy(layers = listOf(witness, layer.copy(mask = layerMask)))))
        val maskedGroup = ProLayerNode.Group(id(4), "Masked group", listOf(ProLayerNode.Layer(id(1))),
            mask = ProGroupMask(id(5), id(4), size))
        val nestedMaskedGroup = ProLayerNode.Group(id(8), "Nested masked group", listOf(maskedGroup))
        val nestedMaskedTree = ProLayerTree(listOf(ProLayerNode.Layer(id(3)), nestedMaskedGroup))
        assertTrue("Two isolated ancestors retain the admitted Group mask",
            ProMath.valid(authored.document.withLayerTree(nestedMaskedTree)))
        val tooDeepMaskedGroup = ProLayerNode.Group(id(9), "Too deep masked group", listOf(nestedMaskedGroup))
        assertFalse("Masked ancestry at depth three remains outside photo perspective admission",
            ProMath.valid(authored.document.withLayerTree(
                ProLayerTree(listOf(ProLayerNode.Layer(id(3)), tooDeepMaskedGroup)))))
        val clippingRun = listOf(ProLayerNode.Layer(id(3)), ProLayerNode.Layer(id(1), clippingBase = id(3)))
        assertTrue(ProMath.valid(authored.document.withLayerTree(ProLayerTree(clippingRun))))
        val nestedClippingRun = ProLayerTree(listOf(ProLayerNode.Group(id(4), "Nested clipping", clippingRun)))
        assertFalse(ProMath.valid(authored.document.withLayerTree(nestedClippingRun)))

        history("Undo")
        rule.waitUntil(15_000) { work.document.value == before.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == authored.document }
        option("Save project")
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(authored.document, saved.content.document)
        val wire = ProStore.encode(saved.content.document)
        assertEquals(93, JSONObject(wire).getInt("version"))
        val record = JSONObject(wire).getJSONArray("layers").getJSONObject(1).getJSONObject("advancedPrecision")
        assertEquals(2, record.getInt("version"))
        assertNull(ProStore.decode(JSONObject(wire).put("version", 92).toString()))
        assertNull(ProStore.decode(JSONObject(oldWire).put("version", 93).toString()))
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        openNamed(authored.document)
        assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = true))
        assertArrayEquals(sourceBytes, bytes(work.photo))

        rule.openProTool("Layers")
        tag("pro-layer-0")
        fun viewport() = canvas.fetchSemanticsNode().config[ProViewportSemanticsKey]
        canvas.performTouchInput {
            val span = minOf(width, height) * .12f
            val delta = Offset(span, 0f)
            down(0, center - delta)
            down(1, center + delta)
            updatePointerTo(0, center - delta * 1.5f)
            updatePointerTo(1, center + delta * 1.5f)
            move()
            up(0)
            up(1)
        }
        rule.waitUntil(15_000) { viewport().zoom in 1.4f..1.6f }
        fun hold(x: Float, y: Float) {
            val view = viewport()
            canvas.performTouchInput {
                val side = minOf(width, height) * view.zoom
                val point = center + Offset((x / EDGE - view.x) * side, (y / EDGE - view.y) * side)
                down(point)
                advanceEventTime(650L)
                up()
            }
        }
        // A point inside the former flat bounds misses, and the expanded edge picks the photo after zoom.
        hold(47.5f, 20.5f)
        assertEquals(0, snapshot(work).session.selectedLayer)
        hold(14.5f, 45.5f)
        rule.waitUntil(15_000) { work.session.value.selectedLayer == 1 }
        assertEquals(authored.document, snapshot(work).document)
    }

    @Test fun photoPerspectiveKeepsAnIndependentMaskOnItsIsolatedParent() =
        verifyPhotoPerspectiveWithIndependentGroupMask(ownedHardMask = false)

    @Test fun photoPerspectiveKeepsItsHardMaskAndIndependentIsolatedParentMask() =
        verifyPhotoPerspectiveWithIndependentGroupMask(ownedHardMask = true)

    @Test fun photoPerspectiveFeatherRetainsIndependentGroupCoverageAndRejectsExcessScratch() =
        verifyPhotoPerspectiveWithIndependentGroupMask(ownedHardMask = true, editFeather = true)

    @Test fun ellipticalPhotoPerspectiveKeepsAnIndependentGroupMaskAndOwnedFeather() =
        verifyPhotoPerspectiveWithIndependentGroupMask(ownedHardMask = true, editFeather = true, ellipse = true)

    @Test fun paintedPhotoMaskProjectsExistingCoverageAndInverseMapsANewStroke() =
        verifyPaintedMaskPerspective(fixed = false)

    @Test fun fixedPaintedMaskKeepsArtboardCoverageWhileThePhotoProjects() =
        verifyPaintedMaskPerspective(fixed = true)

    @Test fun paintedMaskFreezesItsCurrentProjectionAndPaintsAfterThePhotoMoves() =
        verifyPaintedMaskPerspective(fixed = false, freeze = true)

    @Test fun groupedPaintedMaskCanFreezeAndRetainItsCanvasCoverage() =
        verifyPaintedMaskPerspective(fixed = false, grouped = true, freeze = true)

    @Test fun groupedPaintCanFreezeUnderAnIndependentEditableGroupMask() =
        verifyPaintedMaskPerspective(fixed = false, grouped = true, masked = true, freeze = true)

    @Test fun groupedPaintedPhotoMaskProjectsCoverageAndInverseMapsANewStroke() =
        verifyPaintedMaskPerspective(fixed = false, grouped = true)

    @Test fun paintedPerspectivePhotoKeepsASeparateIsolatedGroupMask() =
        verifyPaintedMaskPerspective(fixed = false, grouped = true, masked = true)

    @Test fun paintedPerspectivePhotoKeepsTwoSeparateIsolatedGroupMasks() =
        verifyPaintedMaskPerspective(fixed = false, grouped = true, masked = true, nested = true)

    private fun verifyPaintedMaskPerspective(
        fixed: Boolean, grouped: Boolean = false, masked: Boolean = false, nested: Boolean = false, freeze: Boolean = false
    ) = withWork { work, owned ->
        val artboard = ProPixelSize(128, 128)
        val bytesBefore = bytes(work.photo)
        val opened = ProMaskSource.open(work.context, work.photo, EDGE, EDGE.toLong() * EDGE)
        opened.bitmap.recycle()
        val original = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = "Painted mask photo", layerId = "af161f00-0000-4000-8000-000000000001",
                scale = .5f), opened.source.size, placementId = "af161f00-0000-4000-8000-000000000002")
        val initialStroke = ProMaskStroke(listOf(ProMaskPoint(.1875f, .5f)), .03f, 0)
        val attachment = if (fixed) ProPaintedMaskAttachment(1f, ProMaskArtboardPose.photo(original)) else null
        val strokes = if (freeze) listOf(initialStroke,
            ProMaskStroke(listOf(ProMaskPoint(.02f, .5f)), .08f, 0, hardness = .55f, opacityPercent = 60)
        ) else listOf(initialStroke)
        val mask = ProPaintedMask("af161f00-0000-4000-8000-000000000003", requireNotNull(original.layerId),
            requireNotNull(original.nativePlacementId), opened.source, ProMaskCoverage(strokes),
            attachment = attachment)
        val layer = original.copy(paintedMask = mask)
        val groupId = "af161f00-0000-4000-8000-000000000008"
        val outerId = "af161f00-0000-4000-8000-000000000009"
        fun groupMask(maskId: String, ownerId: String, shape: ProSelectionShape.Rectangle) =
            ProGroupMask(maskId, ownerId, artboard, selection = ProCompoundSelection(
                listOf(ProSelectionOperation(ProSelectionCombine.REPLACE, shape))
            ))
        val group = if (grouped) {
            val aperture = groupMask("af161f00-0000-4000-8000-000000000010", groupId,
                ProSelectionShape.Rectangle(.21875, 0.0, .65625, 1.0)).takeIf { masked }
            ProLayerNode.Group(groupId, "Painted photo group",
                listOf(ProLayerNode.Layer(requireNotNull(layer.layerId))), mask = aperture)
        } else null
        val outer = if (nested) {
            val aperture = groupMask("af161f00-0000-4000-8000-000000000011", outerId,
                ProSelectionShape.Rectangle(0.0, .375, 1.0, .6875))
            ProLayerNode.Group(outerId, "Outer painted group", listOf(requireNotNull(group)), mask = aperture)
        } else null
        val initial = ProDocument(listOf(layer), background = ProBackground.TRANSPARENT, canvasSize = artboard,
            layerTree = (outer ?: group)?.let { ProLayerTree(listOf(it)) })
        assertTrue(ProStore.save(work.context, work.name, initial))
        fun openNamed(expected: ProDocument) {
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) { work.document.value == expected }
            waitForEditableCanvas()
        }
        fun at(png: IntArray, x: Int, y: Int) = png[y * artboard.width + x]
        openNamed(initial)
        val flat = exportPng(work, owned, chooseFormat = true, expectedSize = artboard)
        assertEquals(Color.TRANSPARENT, at(flat, 45, 64))
        assertEquals(RED, at(flat, 41, 64))

        if (grouped) {
            rule.openProTool("Layers")
            tag("pro-layer-0")
        }
        rule.openProTool("Transform")
        tag("pro-advanced-transform-open")
        if (fixed) {
            rule.onNodeWithTag("pro-advanced-scale-x").assertDoesNotExist()
            tag("pro-advanced-exact-open")
            rule.onNodeWithTag("pro-advanced-exact-axis-perspective-x").assertIsDisplayed()
            rule.onNodeWithTag("pro-advanced-exact-axis-scale-x").assertDoesNotExist()
            rule.onNodeWithTag("pro-advanced-exact-cancel").assertIsDisplayed().performTouchInput { click(center) }
        }
        setField("perspective-x", .25f)
        val apply = "pro-advanced-transform-apply"
        rule.waitUntil(15_000) { rule.onAllNodes(hasTestTag(apply) and isEnabled()).fetchSemanticsNodes().size == 1 }
        tag(apply)
        val projected = initial.copy(layers = listOf(layer.copy(advancedPrecision = ProPrecisionTransform(perspectiveX = .25))))
        rule.waitUntil(15_000) { work.document.value == projected }
        val beforeStroke = exportPng(work, owned, chooseFormat = false, expectedSize = artboard)
        // Source-following coverage moves from x=44 to x=42.31. Fixed coverage keeps x=44.
        assertEquals(if (fixed) RED else Color.TRANSPARENT, at(beforeStroke, 41, 64))
        assertEquals(if (fixed) Color.TRANSPARENT else RED, at(beforeStroke, 45, 64))
        assertEquals(BLUE, at(beforeStroke, 77, 75))
        assertEquals(if (masked) 0 else 255, Color.alpha(at(beforeStroke, 88, 64)))
        assertEquals(if (nested) 0 else 255, Color.alpha(at(beforeStroke, 72, 40)))

        if (freeze) {
            verifyFrozenPhotoMask(work, owned, projected, beforeStroke, bytesBefore)
            return@withWork
        }

        rule.openProTool("Mask")
        tag("pro-mask-target-mask")
        tag("pro-mask-brush-mode-conceal")
        rule.onNodeWithTag("pro-mask-brush-radius").performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.03f)) }
        waitForEditableCanvas()
        val view = canvas.fetchSemanticsNode().config[ProViewportSemanticsKey]
        canvas.assertIsDisplayed().performTouchInput {
            val side = minOf(width, height) * view.zoom
            click(center + Offset((77.5f / 128f - view.x) * side, (75.5f / 128f - view.y) * side))
        }
        rule.waitUntil(15_000) { work.document.value.layers.single().paintedMask?.coverage?.strokes?.size == 2 }
        val painted = work.document.value
        val updated = requireNotNull(painted.layers.single().paintedMask)
        val point = updated.coverage.strokes.last().points.single()
        assertEquals(if (fixed) .7109f else .7227f, point.x, .016f)
        assertEquals(if (fixed) .6797f else .6897f, point.y, .016f)
        assertEquals(attachment, updated.attachment)
        assertEquals(initialStroke, updated.coverage.strokes.first())
        val png = exportPng(work, owned, chooseFormat = false, expectedSize = artboard)
        assertEquals(Color.TRANSPARENT, at(png, 77, 75))
        assertEquals(BLUE, at(png, 71, 75))
        assertEquals(Color.TRANSPARENT, at(png, if (fixed) 45 else 41, 64))

        history("Undo")
        rule.waitUntil(15_000) { work.document.value == projected }
        assertArrayEquals(beforeStroke, exportPng(work, owned, chooseFormat = false, expectedSize = artboard))
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == painted }
        option("Save project")
        waitText("Editable Pro project saved")
        val wire = ProStore.encode(painted)
        if (group != null) {
            assertEquals(group, painted.layerTree?.node(group.id))
            assertTrue(ProLayerPrecision.canEditGroupMask(painted, group))
        }
        if (outer != null) {
            assertEquals(outer, painted.layerTree?.node(outer.id))
            assertFalse(ProRaster.supportsProjectedGroupComposition(painted, ProPixelSize(3072, 2048)))
        }
        val version = when {
            masked -> 128
            grouped -> 127
            fixed -> 125
            else -> 124
        }
        assertEquals(version, JSONObject(wire).getInt("version"))
        assertEquals(painted, ProStore.decode(wire))
        assertNull(ProStore.decode(JSONObject(wire).put("version", version - 1).toString()))
        openNamed(painted)
        assertArrayEquals(png, exportPng(work, owned, chooseFormat = false, expectedSize = artboard))
        if (masked) {
            val removed = requireNotNull(outer ?: group)
            rule.openProTool("Layers")
            tag("pro-group-${removed.id}")
            rule.openProTool("Mask")
            tag("pro-group-mask-remove")
            val changed = painted.withLayerTree(ProLayerTree(listOf(removed.copy(mask = null))))
            rule.waitUntil(15_000) { work.document.value == changed }
            val revealed = exportPng(work, owned, chooseFormat = false, expectedSize = artboard)
            val revealX = if (nested) 72 else 88
            val revealY = if (nested) 40 else 64
            assertEquals(0, Color.alpha(at(png, revealX, revealY)))
            assertEquals(255, Color.alpha(at(revealed, revealX, revealY)))
            assertEquals(Color.TRANSPARENT, at(revealed, 77, 75))
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == painted }
            assertArrayEquals(png, exportPng(work, owned, chooseFormat = false, expectedSize = artboard))
        }
        assertArrayEquals(bytesBefore, bytes(work.photo))
    }

    private fun verifyFrozenPhotoMask(
        work: Work, owned: MutableList<Uri>, projected: ProDocument, before: IntArray, originalBytes: ByteArray
    ) {
        val artboard = requireNotNull(projected.canvasSize)
        val originalLayer = projected.layers.single()
        val originalMask = requireNotNull(originalLayer.paintedMask)
        val baseline = snapshot(work)
        val toggle = "pro-mask-link-toggle"
        fun pixel(image: IntArray, x: Int, y: Int) = image[y * artboard.width + x]
        fun png(chooseFormat: Boolean = false) = exportPng(work, owned, chooseFormat, expectedSize = artboard)
        fun maskDeck() {
            rule.openProTool("Mask")
            tag("pro-mask-target-mask")
        }

        val group = projected.layerTree?.roots?.singleOrNull() as? ProLayerNode.Group
        val masked = group?.mask != null
        val linkedVersion = when {
            masked -> 128
            group != null -> 127
            else -> 124
        }
        val linkedWire = ProStore.encode(projected)
        assertEquals(linkedVersion, JSONObject(linkedWire).getInt("version"))
        maskDeck()
        waitText("Mask follows photo")
        tag(toggle)
        waitText("Mask fixed on canvas")
        val frozen = snapshot(work)
        val frozenMask = requireNotNull(frozen.layer.paintedMask)
        assertEquals(originalMask, frozenMask.copy(attachment = null))
        assertEquals(ProPaintedMaskAttachment(artboard.aspect, ProMaskArtboardPose.photo(originalLayer),
            fixedPerspective = originalLayer.advancedPrecision), frozenMask.attachment)
        assertEquals(originalLayer, frozen.layer.copy(paintedMask = originalMask))
        assertEquals(projected.layerTree, frozen.document.layerTree)
        if (group != null) assertTrue(ProLayerPrecision.canEditGroupMask(frozen.document, group))
        assertEquals(baseline.session.history.undo.size + 1, frozen.session.history.undo.size)
        assertEquals(baseline.session.sourceRevision, frozen.session.sourceRevision)
        assertArrayEquals(before, png())

        history("Undo")
        rule.waitUntil(15_000) { work.document.value == projected }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == frozen.document }
        maskDeck()
        tag(toggle)
        rule.waitUntil(15_000) { work.document.value == projected }
        assertArrayEquals(before, png())
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == frozen.document }

        rule.openProTool("Transform")
        waitForEditableCanvas()
        val moveView = canvas.fetchSemanticsNode().config[ProViewportSemanticsKey]
        canvas.performTouchInput {
            val span = minOf(width, height) * moveView.zoom
            val start = center + Offset((.5f - moveView.x) * span, (.5f - moveView.y) * span)
            down(start)
            moveTo(start + Offset(0f, span / 8f))
            up()
        }
        rule.waitUntil(15_000) { kotlin.math.abs(work.document.value.layers.single().y - .625f) < .00002f }
        val moved = snapshot(work)
        assertEquals(frozen.layer.copy(y = moved.layer.y), moved.layer)
        val movedPng = png()
        assertEquals(Color.TRANSPARENT, pixel(movedPng, 41, 64))
        assertEquals(RED, pixel(movedPng, 41, 80))
        assertEquals(BLUE, pixel(movedPng, 77, 75))

        maskDeck()
        rule.onNodeWithTag(toggle).performScrollTo().assertIsDisplayed().assertIsNotEnabled()
        waitText("Restore the photo’s position and perspective to link this mask.")
        // Return the vertical deck to the brush section before scrolling within the mode row.
        rule.onNodeWithTag("pro-mask-toggle").performScrollTo().assertIsDisplayed()
        tag("pro-mask-brush-mode-conceal")
        rule.onNodeWithTag("pro-mask-brush-radius").performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.03f)) }
        waitForEditableCanvas()
        val paintView = canvas.fetchSemanticsNode().config[ProViewportSemanticsKey]
        canvas.assertIsDisplayed().performTouchInput {
            val span = minOf(width, height) * paintView.zoom
            click(center + Offset((77.5f / 128f - paintView.x) * span, (75.5f / 128f - paintView.y) * span))
        }
        rule.waitUntil(15_000) {
            work.document.value.layers.single().paintedMask?.coverage?.strokes?.size ==
                originalMask.coverage.strokes.size + 1
        }
        val painted = snapshot(work)
        val paintedMask = requireNotNull(painted.layer.paintedMask)
        assertEquals(frozenMask, paintedMask.copy(coverage = originalMask.coverage))
        assertEquals(originalMask.coverage.strokes, paintedMask.coverage.strokes.dropLast(1))
        val point = paintedMask.coverage.strokes.last().points.single()
        assertEquals(.7227f, point.x, .016f)
        assertEquals(.6897f, point.y, .016f)
        assertEquals(moved.session.history.undo.size + 1, painted.session.history.undo.size)
        val output = png()
        assertEquals(Color.TRANSPARENT, pixel(output, 41, 64))
        assertEquals(Color.TRANSPARENT, pixel(output, 77, 75))
        assertEquals(BLUE, pixel(output, 71, 75))

        val wire = ProStore.encode(painted.document)
        val version = when {
            masked -> 135
            group != null -> 134
            else -> 132
        }
        assertEquals(projected.layerTree, painted.document.layerTree)
        assertEquals(version, JSONObject(wire).getInt("version"))
        assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
        assertNull(ProStore.decode(JSONObject(wire).put("version", version - 1).toString()))
        assertNull(ProStore.decode(JSONObject(linkedWire).put("version", version).toString()))
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == moved.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == painted.document }
        fun saveAndReopen(expected: ProDocument, pixels: IntArray) {
            option("Save project")
            waitText("Editable Pro project saved")
            assertTrue(work.name.length <= 28)
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(work.name, saved.project.name)
            assertEquals(expected, saved.content.document)
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == expected && work.session.value.saveTarget.savedRef == saved.project
            }
            waitForEditableCanvas()
            assertArrayEquals(pixels, png(chooseFormat = true))
        }
        saveAndReopen(painted.document, output)
        if (masked) {
            val selectedGroup = requireNotNull(group)
            rule.openProTool("Layers")
            tag("pro-group-${selectedGroup.id}")
            rule.openProTool("Mask")
            tag("pro-group-mask-remove")
            val removed = painted.document.withLayerTree(ProLayerTree(listOf(selectedGroup.copy(mask = null))))
            rule.waitUntil(15_000) { work.document.value == removed }
            assertEquals(painted.layer, rule.runOnIdle { work.document.value.layers.single() })
            val revealed = png()
            assertEquals(0, Color.alpha(pixel(output, 88, 80)))
            assertEquals(255, Color.alpha(pixel(revealed, 88, 80)))
            assertEquals(Color.TRANSPARENT, pixel(revealed, 77, 75))
            assertEquals(134, JSONObject(ProStore.encode(removed)).getInt("version"))
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == painted.document }
            assertArrayEquals(output, png())

            rule.openProTool("Layers")
            tag("pro-layer-0")
            rule.openProTool("Transform")
            tag("pro-advanced-transform-open")
            tag("pro-advanced-transform-reset")
            val apply = "pro-advanced-transform-apply"
            rule.waitUntil(15_000) { rule.onAllNodes(hasTestTag(apply) and isEnabled()).fetchSemanticsNodes().size == 1 }
            tag(apply)
            val resetLayer = painted.layer.copy(advancedPrecision = null)
            val reset = painted.document.copy(layers = listOf(resetLayer))
            rule.waitUntil(15_000) { work.document.value == reset }
            assertEquals(paintedMask, resetLayer.paintedMask)
            assertEquals(selectedGroup.mask, (reset.layerTree?.roots?.single() as? ProLayerNode.Group)?.mask)
            val resetWire = ProStore.encode(reset)
            assertEquals(135, JSONObject(resetWire).getInt("version"))
            assertEquals(reset, ProStore.decode(resetWire))
            for (older in listOf(132, 134)) {
                assertNull(ProStore.decode(JSONObject(resetWire).put("version", older).toString()))
            }
            val resetOutput = png()
            assertEquals(Color.TRANSPARENT, pixel(resetOutput, 77, 75))
            assertEquals(0, Color.alpha(pixel(resetOutput, 88, 80)))
            saveAndReopen(reset, resetOutput)
        }
        assertArrayEquals(originalBytes, bytes(work.photo))
    }

    @Test fun photoPerspectiveRetainsTwoIndependentIsolatedGroupMasks() =
        verifyPhotoPerspectiveWithIndependentGroupMask(ownedHardMask = true, nested = true)

    private fun verifyPhotoPerspectiveWithIndependentGroupMask(
        ownedHardMask: Boolean, editFeather: Boolean = false, ellipse: Boolean = false, nested: Boolean = false
    ) = withWork { work, owned ->
        fun id(index: Int) = "53b89200-0000-4000-8000-" + index.toString().padStart(12, '0')
        val original = bytes(work.photo)
        val artboard = ProPixelSize(128, 128)
        val originalPhoto = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = "Masked group photo", layerId = id(101), scale = .5f),
            ProPixelSize(EDGE, EDGE), placementId = id(102)
        )
        val ownedMask = if (ownedHardMask) {
            // Both contours stay inside the photo's authored aperture [32, 96] on both axes.
            val shape = if (ellipse) ProSelectionKind.ELLIPSE else ProSelectionKind.RECTANGLE
            val contour = ProSelection(shape, width = .484375f, height = .25f)
            ProToolMath.applySelection(contour, originalPhoto, 1f)
        } else null
        val photo = originalPhoto.copy(mask = ownedMask)
        val selection = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
            ProSelectionShape.Rectangle(.1875, 0.0, .6875, 1.0))))
        val mask = ProGroupMask(id(103), id(104), artboard, selection = selection)
        val group = ProLayerNode.Group(id(104), "Photo aperture", listOf(ProLayerNode.Layer(id(101))), mask = mask)
        val outer = if (nested) {
            val strip = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
                ProSelectionShape.Rectangle(0.0, .46875, 1.0, .8125))))
            val outerMask = ProGroupMask(id(105), id(106), artboard, selection = strip)
            ProLayerNode.Group(id(106), "Outer strip", listOf(group), mask = outerMask)
        } else null
        val initial = ProDocument(listOf(photo), background = ProBackground.TRANSPARENT,
            canvasSize = artboard, layerTree = ProLayerTree(listOf(outer ?: group)))
        val pose = ProPrecisionTransform(perspectiveX = .25, perspectiveY = -.125)
        val expected = initial.copy(layers = listOf(photo.copy(advancedPrecision = pose)))
        assertTrue(ProLayerPrecision.supportsPerspective(initial, photo))
        assertTrue(ProStore.save(work.context, work.name, initial))

        fun openNamed(document: ProDocument) {
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == document && work.session.value.saveTarget.savedRef?.name == work.name
            }
            waitForEditableCanvas()
        }

        openNamed(initial)
        val flat = exportPng(work, owned, chooseFormat = true, expectedSize = artboard)
        fun at(pixels: IntArray, x: Int, y: Int) = pixels[y * 128 + x]
        val redPoint = if (ellipse) 32 to 67 else 30 to 76
        assertEquals(0, Color.alpha(at(flat, redPoint.first, redPoint.second)))
        rule.openProTool("Layers")
        tag("pro-layer-0")
        rule.openProTool("Transform")
        tag("pro-advanced-transform-open")
        setField("perspective-x", .25f)
        setField("perspective-y", -.125f)
        val apply = "pro-advanced-transform-apply"
        rule.waitUntil(15_000) {
            rule.onAllNodes(hasTestTag(apply) and isEnabled()).fetchSemanticsNodes().size == 1
        }
        tag(apply)
        rule.waitUntil(15_000) { work.document.value == expected }
        val projected = exportPng(work, owned, chooseFormat = false, expectedSize = artboard)
        assertEquals(RED, at(projected, redPoint.first, redPoint.second))
        if (ellipse) {
            // The inverse of this output pixel lands near (41.90, 50.37), inside the bounding box
            // but outside the ellipse centered at (64, 64) with radii (31, 16).
            assertEquals(Color.TRANSPARENT, at(projected, 40, 49))
            assertEquals(121, JSONObject(ProStore.encode(expected)).getInt("version"))
        }
        assertEquals(BLUE, at(projected, 80, 64))
        assertEquals(0, Color.alpha(at(projected, 89, 64)))
        // The parent admits this red source sample, which lies above the authored child rectangle.
        assertEquals(if (ownedHardMask) Color.TRANSPARENT else RED, at(projected, 50, 40))
        if (ownedHardMask) {
            val warped = expected.layers.single()
            assertTrue(ProLayerPrecision.canEditGroupMask(expected, group))
            assertTrue(ProLayerPrecision.canFeatherMask(expected, warped))
        }

        if (outer != null) {
            val native = ProStore.encode(expected)
            assertEquals(123, JSONObject(native).getInt("version"))
            assertEquals(expected, ProStore.decode(native))
            assertNull(ProStore.decode(JSONObject(native).put("version", 122).toString()))
            assertEquals(Color.TRANSPARENT, at(projected, 50, 55))

            rule.openProTool("Mask")
            val warped = expected.layers.single()
            val softened = expected.copy(layers = listOf(warped.copy(
                mask = requireNotNull(warped.mask).copy(feather = .025f))))
            rule.onNodeWithContentDescription("Adjust Feather").performScrollTo().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.025f)) }
            rule.waitUntil(15_000) { work.document.value == softened }
            val feathered = exportPng(work, owned, chooseFormat = false, expectedSize = artboard)
            assertEquals(Color.TRANSPARENT, at(feathered, 50, 55))

            rule.openProTool("Layers")
            tag("pro-group-${outer.id}")
            rule.openProTool("Mask")
            tag("pro-group-mask-remove")
            val removed = softened.withLayerTree(ProLayerTree(listOf(outer.copy(mask = null))))
            rule.waitUntil(15_000) { work.document.value == removed }
            val unmasked = exportPng(work, owned, chooseFormat = false, expectedSize = artboard)
            assertEquals(RED, at(unmasked, 50, 55))
            assertEquals(at(feathered, 80, 64), at(unmasked, 80, 64))
            assertEquals(Color.TRANSPARENT, at(unmasked, 89, 64))
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == softened }
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == expected }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == softened }
            option("Save project")
            waitText("Editable Pro project saved")
            openNamed(softened)
            assertArrayEquals(feathered, exportPng(work, owned, chooseFormat = false, expectedSize = artboard))
            assertArrayEquals(original, bytes(work.photo))
            return@withWork
        }

        if (editFeather) {
            val warped = expected.layers.single()
            val softened = expected.copy(layers = listOf(warped.copy(mask = requireNotNull(warped.mask).copy(feather = .05f))))
            assertTrue(ProRaster.supportsProjectedGroupComposition(softened, artboard))
            assertTrue(ProRaster.supportsProjectedGroupComposition(expected, ProPixelSize(2048, 2048)))
            assertFalse(ProRaster.supportsProjectedGroupComposition(softened, ProPixelSize(2048, 2048)))

            rule.openProTool("Mask")
            val beforeFeather = snapshot(work)
            rule.onNodeWithContentDescription("Adjust Feather").performScrollTo().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.05f)) }
            rule.waitUntil(15_000) { work.document.value == softened }
            assertEquals(beforeFeather.session.history.undo.size + 1, snapshot(work).session.history.undo.size)
            val softPixels = exportPng(work, owned, chooseFormat = false, expectedSize = artboard)
            val upperRight = if (ellipse) 79 to 46 else 80 to 43
            val coordinates = listOf(50 to 43, upperRight, 89 to 64)
            val alphas = perspectiveFeatherReference(coordinates, RectF(33f, 48f, 95f, 80f), ellipse)
            for ((index, point) in coordinates.take(2).withIndex()) {
                val actualAlpha = Color.alpha(at(softPixels, point.first, point.second))
                assertEquals(alphas[index], actualAlpha.toDouble(), 7.0)
                assertTrue(actualAlpha in 12..178)
            }
            assertTrue(Color.red(at(softPixels, 62, 64)) >= 247)
            assertEquals(0, Color.alpha(at(softPixels, 89, 64)))

            rule.openProTool("Layers")
            tag("pro-group-${group.id}")
            rule.openProTool("Mask")
            tag("pro-group-mask-remove")
            val removed = softened.withLayerTree(ProLayerTree(listOf(group.copy(mask = null))))
            rule.waitUntil(15_000) { work.document.value == removed }
            val independent = exportPng(work, owned, chooseFormat = false, expectedSize = artboard)
            assertEquals(at(softPixels, 50, 43), at(independent, 50, 43))
            assertEquals(alphas[2], Color.alpha(at(independent, 89, 64)).toDouble(), 7.0)
            assertTrue(Color.blue(at(independent, 89, 64)) >= 247)
            val featherVersion = if (ellipse) 121 else 115
            assertEquals(featherVersion, JSONObject(ProStore.encode(removed)).getInt("version"))

            history("Undo")
            rule.waitUntil(15_000) { work.document.value == softened }
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == expected }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == softened }
            option("Save project")
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(softened, saved.content.document)
            val native = ProStore.encode(saved.content.document)
            assertEquals(featherVersion, JSONObject(native).getInt("version"))
            if (ellipse) assertNull(ProStore.decode(JSONObject(native).put("version", 115).toString()))
            assertEquals(native, ProStore.encode(requireNotNull(ProStore.decode(native))))
            assertNull(ProStore.decode(JSONObject(native).put("version", 114).toString()))
            assertNull(ProStore.decode(JSONObject(ProStore.encode(expected)).put("version", 115).toString()))
            openNamed(softened)
            assertArrayEquals(softPixels, exportPng(work, owned, chooseFormat = false, expectedSize = artboard))
            assertArrayEquals(original, bytes(work.photo))
            return@withWork
        }

        rule.openProTool("Layers")
        tag("pro-group-${group.id}")
        rule.openProTool("Mask")
        tag("pro-group-mask-invert")
        val inverted = expected.withLayerTree(ProLayerTree(listOf(group.copy(mask = mask.copy(inverted = true)))))
        rule.waitUntil(15_000) { work.document.value == inverted }
        val inverse = exportPng(work, owned, chooseFormat = false, expectedSize = artboard)
        assertEquals(0, Color.alpha(at(inverse, 30, 76)))
        assertEquals(BLUE, at(inverse, 89, 64))
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == expected }
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == initial }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == expected }

        option("Save project")
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(expected, saved.content.document)
        val native = ProStore.encode(saved.content.document)
        assertEquals(if (ownedHardMask) 114 else 111, JSONObject(native).getInt("version"))
        assertEquals(native, ProStore.encode(requireNotNull(ProStore.decode(native))))
        assertNull(ProStore.decode(JSONObject(native).put("version", if (ownedHardMask) 111 else 110).toString()))

        val separate = ProLayer("", name = "Separate group child", kind = ProLayerKind.SHAPE, layerId = id(105),
            edits = EditDocument(creative = CreativeDocument(shapes =
                listOf(ShapeOverlay(width = .1f, height = .1f, color = Color.GREEN, filled = true)))))
        val otherGroup = group.copy(children = listOf(ProLayerNode.Layer(id(105))))
        val unrelated = expected.copy(layers = listOf(separate, expected.layers.single()),
            layerTree = ProLayerTree(listOf(otherGroup, ProLayerNode.Layer(id(101)))))
        val unchangedWire = ProStore.encode(unrelated)
        assertEquals(if (ownedHardMask) 94 else 93, JSONObject(unchangedWire).getInt("version"))
        assertNull(ProStore.decode(JSONObject(unchangedWire).put("version", 111).toString()))
        openNamed(expected)
        assertArrayEquals(projected, exportPng(work, owned, chooseFormat = false, expectedSize = artboard))
        assertArrayEquals(original, bytes(work.photo))
    }

    @Test fun photoPerspectiveKeepsTheIndependentClippingBaseThroughNamedReopen() =
        verifyPhotoPerspectiveInClippingRun(onBase = false)

    @Test fun photoPerspectiveKeepsTheClippedLayerInsideItsWarpedBaseThroughNamedReopen() =
        verifyPhotoPerspectiveInClippingRun(onBase = true)

    @Test fun featheredPerspectiveKeepsAClippedPhotoWithinItsOwnSoftSelection() =
        verifyPhotoPerspectiveInClippingRun(onBase = false, feathered = true)

    @Test fun featheredPerspectiveKeepsTheSoftBaseCoverageOfAClippingRun() =
        verifyPhotoPerspectiveInClippingRun(onBase = true, feathered = true)

    private fun verifyPhotoPerspectiveInClippingRun(onBase: Boolean, feathered: Boolean = false) = withWork { work, owned ->
        val original = bytes(work.photo)
        val baseUri = media("projective-clip-base") { output ->
            val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.GREEN)
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            } finally { bitmap.recycle() }
        }.also { owned += it }
        val baseBytes = bytes(baseUri)
        val artboard = ProPixelSize(128, 128)
        val lower = ProImageGeometry.recordImport(
            ProLayer(baseUri.toString(), name = "Clip base", scale = .5f).withNewLayerId(), ProPixelSize(16, 16)
        )
        val upper = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = "Clipped photo", scale = .5f).withNewLayerId(), ProPixelSize(EDGE, EDGE)
        )
        val lowerId = requireNotNull(lower.layerId)
        val upperId = requireNotNull(upper.layerId)
        val tree = ProLayerTree(listOf(ProLayerNode.Layer(lowerId), ProLayerNode.Layer(upperId, clippingBase = lowerId)))
        val target = if (onBase) 0 else 1
        val layers = listOf(lower, upper).mapIndexed { index, layer ->
            if (!feathered || index != target) layer else layer.copy(mask = ProToolMath.applySelection(
                ProSelection(ProSelectionKind.RECTANGLE, width = .375f, height = .375f, feather = .05f), layer, 1f))
        }
        val initial = ProDocument(layers, background = ProBackground.TRANSPARENT, canvasSize = artboard, layerTree = tree)
        val perspective = ProPrecisionTransform(perspectiveX = .25, perspectiveY = -.125)
        val expected = initial.copy(layers = initial.layers.mapIndexed { index, layer ->
            if (index == target) layer.copy(advancedPrecision = perspective) else layer
        })
        assertTrue(ProLayerPrecision.supportsPerspective(initial, initial.layers[target]))
        assertTrue(ProStore.save(work.context, work.name, initial))

        fun openNamed(expectedDocument: ProDocument) {
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == expectedDocument &&
                    work.session.value.saveTarget.savedRef?.name == work.name
            }
            waitForEditableCanvas()
        }

        openNamed(initial)
        val before = exportPng(work, owned, chooseFormat = true, expectedSize = artboard)
        fun at(pixels: IntArray, x: Int, y: Int) = pixels[y * artboard.width + x]
        if (!feathered) assertEquals(BLUE, at(before, 94, 45))
        assertEquals(Color.TRANSPARENT, at(before, 30, 76))
        rule.openProTool("Layers")
        tag("pro-layer-$target")
        rule.openProTool("Transform")
        tag("pro-advanced-transform-open")
        setField("perspective-x", .25f)
        setField("perspective-y", -.125f)
        val applyTag = "pro-advanced-transform-apply"
        rule.waitUntil(15_000) {
            rule.onAllNodes(hasTestTag(applyTag) and isEnabled()).fetchSemanticsNodes().size == 1
        }
        tag(applyTag)
        rule.waitUntil(15_000) { work.document.value == expected }

        // The fixed base covers [32,96) on both axes. Inverting the photo homography
        // places (94,45) beyond its right edge and (30,76) inside the warped photo.
        val projected = exportPng(work, owned, chooseFormat = false, expectedSize = artboard)
        if (feathered) {
            val edgeCoordinates = listOf(34 to 64, 88 to 64)
            val expectedAlpha = perspectiveFeatherReference(edgeCoordinates)
            edgeCoordinates.zip(expectedAlpha).forEachIndexed { index, (coordinate, alpha) ->
                val (x, y) = coordinate
                val pixel = at(projected, x, y)
                val selectedChannel = if (index == 0) Color.red(pixel) else Color.blue(pixel)
                val otherChannel = if (index == 0) Color.blue(pixel) else Color.red(pixel)
                assertEquals(0, otherChannel)
                if (onBase) {
                    assertEquals(alpha, Color.alpha(pixel).toDouble(), 7.0)
                    assertTrue(selectedChannel >= 247)
                    assertEquals(0, Color.green(pixel))
                } else {
                    assertEquals(255, Color.alpha(pixel))
                    assertEquals(alpha, selectedChannel.toDouble(), 7.0)
                    assertEquals(255.0 - alpha, Color.green(pixel).toDouble(), 7.0)
                }
            }
        } else if (onBase) {
            assertEquals(Color.TRANSPARENT, at(projected, 94, 45))
            assertEquals(Color.GREEN, at(projected, 30, 76))
        } else {
            assertEquals(Color.GREEN, at(projected, 94, 45))
            assertEquals(Color.TRANSPARENT, at(projected, 30, 76))
        }
        val opaqueRedX = if (feathered) 60 else 48
        val opaqueBlueX = if (feathered) 71 else 80
        assertEquals(RED, at(projected, opaqueRedX, 64))
        assertEquals(BLUE, at(projected, opaqueBlueX, 64))
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == initial }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == expected }
        option("Save project")
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(expected, saved.content.document)
        val encoded = ProStore.encode(saved.content.document)
        val version = if (feathered) 110 else 108
        assertEquals(version, JSONObject(encoded).getInt("version"))
        assertNull(ProStore.decode(JSONObject(encoded).put("version", version - 1).toString()))
        openNamed(expected)
        assertArrayEquals(projected, exportPng(work, owned, chooseFormat = false, expectedSize = artboard))
        assertArrayEquals(original, bytes(work.photo))
        assertArrayEquals(baseBytes, bytes(baseUri))
    }

    @Test fun croppedPhotoPerspectiveKeepsItsOwnedHardRectangleAcrossNativeAndPortableReopen() =
        verifyCroppedPhotoPerspectiveWithHardMask(ProSelectionKind.RECTANGLE, expectedNativeVersion = 94)

    @Test fun croppedPhotoPerspectiveKeepsItsOwnedHardEllipseAcrossNativeAndPortableReopen() =
        verifyCroppedPhotoPerspectiveWithHardMask(ProSelectionKind.ELLIPSE, expectedNativeVersion = 107)

    @Test fun croppedPhotoPerspectiveKeepsItsOwnedFreehandAcrossNativeAndPortableReopen() =
        verifyCroppedPhotoPerspectiveWithHardMask(ProSelectionKind.LASSO, expectedNativeVersion = 107)

    private fun verifyCroppedPhotoPerspectiveWithHardMask(kind: ProSelectionKind, expectedNativeVersion: Int) =
        withWork { work, owned ->
            val original = bytes(work.photo)
            val sourceSize = ProPixelSize(EDGE, EDGE)
            val artboard = ProPixelSize(128, 128)
            val photo = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Masked perspective photo", scale = .5f,
                    layerId = "53b89200-0000-4000-8000-000000000081",
                    edits = EditDocument(cropFrame = CropFrame(.125f, .25f, .625f, .75f))),
                sourceSize, placementId = "53b89200-0000-4000-8000-000000000082"
            )
            val sourceMask = when (kind) {
                ProSelectionKind.LASSO -> ProSelection(kind, points = listOf(
                    BrushPoint(.3125f, .3125f), BrushPoint(.6875f, .3125f), BrushPoint(.6875f, .6875f),
                    BrushPoint(.5f, .58f), BrushPoint(.3125f, .6875f)))
                else -> ProSelection(kind, width = .375f, height = .375f)
            }
            val mask = ProToolMath.applySelection(sourceMask, photo, 1f)
            val maskedPhoto = photo.copy(mask = mask)
            val initial = ProDocument(listOf(maskedPhoto), background = ProBackground.TRANSPARENT, canvasSize = artboard)
            val pose = ProPrecisionTransform(perspectiveX = .25, perspectiveY = -.125)
            val warped = maskedPhoto.copy(advancedPrecision = pose)
            val expected = initial.copy(layers = listOf(warped))
            val oldWire = ProStore.encode(initial)
            assertEquals(8, JSONObject(oldWire).getInt("version"))
            assertEquals(oldWire, ProStore.encode(requireNotNull(ProStore.decode(oldWire))))
            val unmaskedWire = ProStore.encode(expected.copy(layers = listOf(warped.copy(mask = null))))
            assertEquals(93, JSONObject(unmaskedWire).getInt("version"))
            assertEquals(unmaskedWire, ProStore.encode(requireNotNull(ProStore.decode(unmaskedWire))))
            val outside = when (kind) {
                ProSelectionKind.LASSO -> mask.copy(points = mask.points.toMutableList().also {
                    it[0] = BrushPoint(.2f, .3125f)
                })
                else -> mask.copy(centerX = .25f)
            }
            for (unsupported in listOf(mask.copy(anchor = null), outside, mask.copy(feather = .21f))) {
                val layer = maskedPhoto.copy(mask = unsupported)
                val document = initial.copy(layers = listOf(layer))
                assertFalse(ProLayerPrecision.supportsPerspective(document, layer))
                assertFalse(ProMath.valid(document.copy(layers = listOf(layer.copy(advancedPrecision = pose)))))
            }
            // Coincident edges remain inside despite the Float storage of both authored values.
            val edgePhoto = photo.copy(scale = .2f)
            val edgeMask = ProToolMath.applySelection(
                ProSelection(ProSelectionKind.RECTANGLE, width = .2f, height = .2f), edgePhoto, 1f)
            val edgeMasked = edgePhoto.copy(mask = edgeMask)
            assertTrue(ProLayerPrecision.supportsPerspective(initial.copy(layers = listOf(edgeMasked)), edgeMasked))
            assertTrue(ProMath.valid(initial.copy(layers = listOf(edgeMasked.copy(advancedPrecision = pose)))))
            val thinSize = ProPixelSize(6, 12_000)
            val thinPhoto = ProImageGeometry.recordImport(photo.copy(edits = EditDocument()), thinSize,
                placementId = requireNotNull(photo.nativePlacementId))
            val thinMask = ProToolMath.applySelection(mask, thinPhoto, thinSize.aspect)
            val thinMasked = thinPhoto.copy(mask = thinMask)
            val thin = initial.copy(layers = listOf(thinMasked), canvasSize = thinSize)
            assertTrue(ProLayerPrecision.supportsPerspective(thin, thinMasked))
            assertTrue(ProMath.valid(thin.copy(layers = listOf(thinMasked.copy(advancedPrecision = pose)))))

            // These old authoring corners would cross the projection horizon on a small photo.
            val smallPhoto = photo.copy(scale = .1f)
            val fullArtboard = ProToolMath.applySelection(
                ProSelection(ProSelectionKind.RECTANGLE, width = 1f, height = 1f), smallPhoto, 1f)
            val smallMasked = smallPhoto.copy(mask = fullArtboard)
            assertFalse(ProLayerPrecision.supportsPerspective(initial.copy(layers = listOf(smallMasked)), smallMasked))
            val horizonPose = ProPrecisionTransform(perspectiveX = .25, perspectiveY = .25)
            assertFalse(ProMath.valid(initial.copy(layers = listOf(smallMasked.copy(advancedPrecision = horizonPose)))))
            assertTrue(ProStore.save(work.context, work.name, initial))

            fun openNamed(document: ProDocument) {
                option("Open project…")
                tapText(work.name, scroll = true)
                rule.waitUntil(15_000) {
                    work.document.value == document && work.session.value.saveTarget.savedRef?.name == work.name
                }
                waitForEditableCanvas()
            }

            openNamed(initial)
            val flat = exportPng(work, owned, chooseFormat = true, expectedSize = artboard)
            fun at(pixels: IntArray, x: Int, y: Int) = pixels[y * artboard.width + x]
            // The ellipse has local radius .375. Inverting the authored homography at
            // these centers puts the red pixel outside (.395) then inside (.356) and
            // the blue pixel inside (.356) then outside (.395). The crop's color
            // boundary is local x=.75, independently of the layer mask.
            val (redX, redY) = when (kind) {
                ProSelectionKind.RECTANGLE -> 38 to 83
                ProSelectionKind.ELLIPSE -> 41 to 75
                ProSelectionKind.LASSO -> 38 to 81
            }
            val (removedBlueX, removedBlueY) = when (kind) {
                ProSelectionKind.RECTANGLE -> 86 to 51
                ProSelectionKind.ELLIPSE -> 85 to 56
                ProSelectionKind.LASSO -> 83 to 41
            }
            assertEquals(0, Color.alpha(at(flat, redX, redY)))
            assertEquals(BLUE, at(flat, removedBlueX, removedBlueY))
            rule.openProTool("Transform")
            val before = snapshot(work)
            tag("pro-advanced-transform-open")
            setField("perspective-x", .25f)
            val applyTag = "pro-advanced-transform-apply"
            fun awaitApply() {
                rule.waitUntil(15_000) {
                    rule.onAllNodes(hasTestTag(applyTag) and isEnabled()).fetchSemanticsNodes().size == 1
                }
            }
            awaitApply()
            val previousApply = requireNotNull(rule.onNodeWithTag(applyTag).performScrollTo()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            val retainedPerspectiveX = requireNotNull(rule.onNodeWithTag("pro-advanced-perspective-x").performScrollTo()
                .fetchSemanticsNode().config[SemanticsActions.SetProgress].action)
            val nextPerspectiveY = requireNotNull(rule.onNodeWithTag("pro-advanced-perspective-y").performScrollTo()
                .fetchSemanticsNode().config[SemanticsActions.SetProgress].action)
            rule.runOnIdle {
                assertTrue(nextPerspectiveY(-.125f))
                assertTrue(retainedPerspectiveX(.125f))
                previousApply()
                assertEquals(before.document, work.document.value)
            }
            assertEquals(before.session.history, snapshot(work).session.history)
            val retainedY = rule.onNodeWithTag("pro-advanced-perspective-y").fetchSemanticsNode()
                .config[SemanticsProperties.ProgressBarRangeInfo].current
            assertEquals(-.125f, retainedY, 0f)
            awaitApply()
            val panelApply = requireNotNull(rule.onNodeWithTag(applyTag).performScrollTo()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            val panelX = requireNotNull(rule.onNodeWithTag("pro-advanced-perspective-x").performScrollTo()
                .fetchSemanticsNode().config[SemanticsActions.SetProgress].action)
            fun enterPerspectiveX() {
                tag("pro-advanced-exact-open")
                waitText("Exact transform value")
                tag("pro-advanced-exact-axis-perspective-x")
                rule.onNodeWithTag("pro-advanced-exact-value").performScrollTo()
                    .performSemanticsAction(SemanticsActions.SetText) { assertTrue(it(AnnotatedString("25"))) }
            }
            enterPerspectiveX()
            rule.runOnIdle {
                panelApply()
                assertEquals(before.document, work.document.value)
                panelX(0f)
            }
            rule.onNodeWithTag("pro-advanced-exact-cancel").assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            awaitApply()
            rule.runOnIdle {
                panelApply()
                assertEquals(before.document, work.document.value)
                panelX(0f)
            }
            val afterCancel = rule.onNodeWithTag("pro-advanced-perspective-x").fetchSemanticsNode()
                .config[SemanticsProperties.ProgressBarRangeInfo].current
            assertEquals(.125f, afterCancel, 0f)
            val unchanged = snapshot(work)
            assertEquals(before.session.history, unchanged.session.history)
            assertEquals(before.session.contentRevision, unchanged.session.contentRevision)
            assertEquals(before.session.sourceRevision, unchanged.session.sourceRevision)
            enterPerspectiveX()
            rule.onNodeWithTag("pro-advanced-exact-set").assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            awaitApply()
            rule.waitUntil(15_000) { canvasPixel((redX + .5f) / 128f, (redY + .5f) / 128f) == RED }
            val exposedApply = requireNotNull(rule.onNodeWithTag(applyTag).performScrollTo()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            tapText("Options")
            waitText("Open project…")
            rule.runOnIdle {
                exposedApply()
                assertEquals(before.document, work.document.value)
            }
            rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Open project…", substring = false).fetchSemanticsNodes().isEmpty()
            }
            tag(applyTag)
            rule.waitUntil(15_000) { work.document.value == expected }
            val authored = snapshot(work)
            assertEquals(before.session.history.undo.size + 1, authored.session.history.undo.size)
            assertEquals(before.document, authored.session.history.undo.last().document)
            assertEquals(before.session.sourceRevision, authored.session.sourceRevision)
            rule.openProTool("Mask")
            waitText("Reset photo perspective to replace this mask.")
            rule.onNodeWithContentDescription("Adjust Feather").assertIsEnabled()
            rule.onNodeWithText("New selection", substring = false).assertIsNotEnabled()

            // The mask occupied local [.125,.875]² before the homogeneous divide.
            // Original columns 8..39 were cropped in, with the red/blue boundary at local .75.
            val projected = exportPng(work, owned, chooseFormat = false, expectedSize = artboard)
            assertEquals(RED, at(projected, redX, redY))
            assertEquals(0, Color.alpha(at(projected, removedBlueX, removedBlueY)))
            assertEquals(RED, at(projected, 62, 64))
            when (kind) {
                ProSelectionKind.RECTANGLE -> assertEquals(BLUE, at(projected, 85, 76))
                ProSelectionKind.ELLIPSE -> {
                    assertEquals(BLUE, at(projected, 82, 58))
                    assertEquals(0, Color.alpha(at(projected, 38, 83)))
                }
                ProSelectionKind.LASSO -> {
                    assertEquals(BLUE, at(projected, 84, 69))
                    // The projected point lies in the open notch of the concave outline.
                    assertEquals(0, Color.alpha(at(projected, 64, 82)))
                }
            }
            assertEquals(0, Color.alpha(at(projected, 95, 66)))

            history("Undo")
            rule.waitUntil(15_000) { work.document.value == initial }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == expected }
            option("Save project")
            waitText("Editable Pro project saved")
            val named = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(expected, named.content.document)
            val nativeWire = ProStore.encode(named.content.document)
            assertEquals(expectedNativeVersion, JSONObject(nativeWire).getInt("version"))
            assertEquals(nativeWire, ProStore.encode(requireNotNull(ProStore.decode(nativeWire))))
            assertNull(ProStore.decode(JSONObject(nativeWire).put("version", expectedNativeVersion - 1).toString()))
            assertNull(ProStore.decode(JSONObject(unmaskedWire).put("version", expectedNativeVersion).toString()))
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            openNamed(expected)
            assertArrayEquals(projected, exportPng(work, owned, chooseFormat = true, expectedSize = artboard))

            assertPortablePerspective(named.content, photo, work.photo, original, projected, artboard)
            assertArrayEquals(original, bytes(work.photo))
        }

    @Test fun photoPerspectiveCarriesItsFeatheredMaskThroughTargetingAndReopen() = withWork { work, owned ->
        fun id(index: Int) = "53b89200-0000-4000-8000-" + index.toString().padStart(12, '0')
        val original = bytes(work.photo)
        val artboard = ProPixelSize(128, 128)
        val photo = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = "Soft aperture", scale = .5f, layerId = id(91),
                edits = EditDocument(cropFrame = CropFrame(.125f, .25f, .625f, .75f))),
            ProPixelSize(EDGE, EDGE), placementId = id(92)
        )
        val selection = ProSelection(ProSelectionKind.RECTANGLE, width = .375f, height = .375f, feather = .05f)
        val mask = ProToolMath.applySelection(selection, photo, 1f)
        val masked = photo.copy(mask = mask)
        val witness = ProLayer("", name = "Selection witness", kind = ProLayerKind.SHAPE, x = .08f, y = .08f,
            layerId = id(93), edits = EditDocument(creative = CreativeDocument(shapes =
                listOf(ShapeOverlay(width = .08f, height = .08f, color = Color.GREEN, filled = true)))))
        val initial = ProDocument(listOf(witness, masked), background = ProBackground.TRANSPARENT, canvasSize = artboard)
        val pose = ProPrecisionTransform(perspectiveX = .25, perspectiveY = -.125)
        val expected = initial.copy(layers = listOf(witness, masked.copy(advancedPrecision = pose)))
        assertTrue(ProLayerPrecision.supportsPerspective(initial, masked))
        val nestedUnclippedGroup = ProLayerNode.Group(id(94), "Outer", listOf(
            ProLayerNode.Group(id(95), "Nested", listOf(ProLayerNode.Layer(id(91))))
        ))
        assertTrue("Two isolated ancestors retain the admitted feathered photo mask",
            ProMath.valid(expected.withLayerTree(
                ProLayerTree(listOf(ProLayerNode.Layer(id(93)), nestedUnclippedGroup)))))
        val unsupportedTrees = listOf(
            ProLayerTree(listOf(ProLayerNode.Group(id(94), "Nested clipping",
                listOf(ProLayerNode.Layer(id(93)), ProLayerNode.Layer(id(91), clippingBase = id(93)))))),
            ProLayerTree(listOf(ProLayerNode.Group(id(94), "Nested clipping",
                listOf(ProLayerNode.Layer(id(91)), ProLayerNode.Layer(id(93), clippingBase = id(91)))))),
            ProLayerTree(listOf(ProLayerNode.Layer(id(93)),
                ProLayerNode.Group(id(96), "Too deep feathered photo", listOf(nestedUnclippedGroup))))
        )
        for (tree in unsupportedTrees) assertFalse(ProMath.valid(expected.withLayerTree(tree)))

        assertTrue(ProStore.save(work.context, work.name, initial))
        fun openNamed(document: ProDocument) {
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == document && work.session.value.saveTarget.savedRef?.name == work.name
            }
            waitForEditableCanvas()
        }

        openNamed(initial)
        rule.openProTool("Layers")
        tag("pro-layer-1")
        rule.openProTool("Transform")
        val before = snapshot(work)
        tag("pro-advanced-transform-open")
        setField("perspective-x", .25f)
        setField("perspective-y", -.125f)
        val applyTag = "pro-advanced-transform-apply"
        rule.waitUntil(15_000) {
            rule.onAllNodes(hasTestTag(applyTag) and isEnabled()).fetchSemanticsNodes().size == 1
        }
        tag(applyTag)
        rule.waitUntil(15_000) { work.document.value == expected }
        val authored = snapshot(work)
        assertEquals(before.session.history.undo.size + 1, authored.session.history.undo.size)
        assertEquals(initial, authored.session.history.undo.last().document)
        assertEquals(before.session.sourceRevision, authored.session.sourceRevision)

        val pixels = exportPng(work, owned, chooseFormat = true, expectedSize = artboard)
        fun pixel(x: Int, y: Int) = pixels[y * artboard.width + x]
        val edgeCoordinates = listOf(34 to 64, 88 to 64)
        edgeCoordinates.zip(perspectiveFeatherReference(edgeCoordinates)).forEachIndexed { index, (coordinate, alpha) ->
            val (x, y) = coordinate
            val actual = pixel(x, y)
            assertTrue("Expected a soft edge at ($x, $y), alpha=${Color.alpha(actual)}",
                Color.alpha(actual) in 12..230)
            assertEquals(alpha, Color.alpha(actual).toDouble(), 7.0)
            assertTrue((if (index == 0) Color.red(actual) else Color.blue(actual)) >= 247)
        }
        assertTrue(Color.blue(pixel(79, 48)) >= 247)
        assertEquals(RED, pixel(62, 64))
        assertEquals(0, Color.alpha(pixel(93, 55)))

        history("Undo")
        rule.waitUntil(15_000) { work.document.value == initial }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == expected }
        option("Save project")
        waitText("Editable Pro project saved")
        val named = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(expected, named.content.document)
        val native = ProStore.encode(named.content.document)
        assertEquals(109, JSONObject(native).getInt("version"))
        assertEquals(native, ProStore.encode(requireNotNull(ProStore.decode(native))))
        assertNull(ProStore.decode(JSONObject(native).put("version", 108).toString()))
        assertNull(ProStore.decode(JSONObject(ProStore.encode(initial)).put("version", 109).toString()))
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        openNamed(expected)
        assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = true, expectedSize = artboard))
        assertPortablePerspective(named.content, photo, work.photo, original, pixels, artboard)
        assertArrayEquals(original, bytes(work.photo))

        rule.openProTool("Layers")
        tag("pro-layer-0")
        fun hold(x: Float, y: Float) {
            val view = canvas.fetchSemanticsNode().config[ProViewportSemanticsKey]
            canvas.performTouchInput {
                val side = minOf(width, height) * view.zoom
                val point = center + Offset((x / 128f - view.x) * side, (y / 128f - view.y) * side)
                down(point)
                advanceEventTime(650L)
                up()
            }
        }
        // Inverse sampling puts the miss outside and the hit inside the authored selection contour.
        // The independent PNG assertions above still measure the visible feather beyond that contour.
        hold(86.5f, 51.5f)
        assertEquals(0, snapshot(work).session.selectedLayer)
        hold(38.5f, 83.5f)
        rule.waitUntil(15_000) { work.session.value.selectedLayer == 1 }
        assertEquals(expected, snapshot(work).document)

        rule.openProTool("Mask")
        waitText("Reset photo perspective to replace this mask.")
        rule.onNodeWithText("New selection", substring = false).assertIsNotEnabled()
        val beforeFeather = snapshot(work)
        rule.onNodeWithContentDescription("Adjust Feather").performScrollTo().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.1f)) }
        val softened = expected.copy(layers = listOf(witness,
            masked.copy(mask = mask.copy(feather = .1f), advancedPrecision = pose)))
        rule.waitUntil(15_000) { work.document.value == softened }
        assertEquals(beforeFeather.session.history.undo.size + 1, snapshot(work).session.history.undo.size)
        val widened = exportPng(work, owned, chooseFormat = false, expectedSize = artboard)
        assertTrue(Color.alpha(widened[64 * 128 + 34]) > Color.alpha(pixel(34, 64)))
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == expected }
        assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = false, expectedSize = artboard))
    }

    private fun perspectiveFeatherReference(
        coordinates: List<Pair<Int, Int>>, bounds: RectF = RectF(40f, 40f, 88f, 88f), ellipse: Boolean = false,
        radius: Float = 6.4f, freehand: Boolean = false
    ): List<Double> {
        val flat = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        return try {
            val outline = Path().apply {
                if (freehand) {
                    // Literal authored pixels, independent of the layer model and production path.
                    moveTo(40f, 40f)
                    lineTo(88f, 40f)
                    lineTo(88f, 88f)
                    lineTo(64f, 72f)
                    lineTo(40f, 88f)
                    close()
                } else if (ellipse) addOval(bounds, Path.Direction.CW) else addRect(bounds, Path.Direction.CW)
            }
            Canvas(flat).drawPath(outline, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                maskFilter = BlurMaskFilter(radius, BlurMaskFilter.Blur.NORMAL)
            })
            coordinates.map { (x, y) ->
                val dx = x + .5 - 64.0
                val dy = y + .5 - 64.0
                val inverseDivisor = 1.0 - (.25 * dx - .125 * dy) / 64.0
                // Undo the homography independently and sample the source at pixel centers.
                val sx = 63.5 + dx / inverseDivisor
                val sy = 63.5 + dy / inverseDivisor
                val left = kotlin.math.floor(sx).toInt()
                val top = kotlin.math.floor(sy).toInt()
                val tx = sx - left
                val ty = sy - top
                fun alpha(ix: Int, iy: Int) = Color.alpha(flat.getPixel(ix, iy))
                val upper = alpha(left, top) * (1 - tx) + alpha(left + 1, top) * tx
                val lower = alpha(left, top + 1) * (1 - tx) + alpha(left + 1, top + 1) * tx
                upper * (1 - ty) + lower * ty
            }
        } finally { flat.recycle() }
    }

    private fun assertPortablePerspective(
        project: ProStore.SavedProject, photo: ProLayer, source: Uri, original: ByteArray,
        projected: IntArray, artboard: ProPixelSize
    ) {
        val portableBytes = ByteArrayOutputStream().also {
            EmbeddedProProjectFile.write(rule.activity, project, photo.layerId, it) {}
        }.toByteArray()
        portableBytes.inputStream().use { stream ->
            EmbeddedProProjectFile.open(rule.activity, stream) {}.use { staged ->
                val reopened = staged.publish {}
                try {
                    reopened.prepareAdoption()
                    assertEquals(photo.layerId, reopened.selectedLayerId)
                    val portablePhoto = reopened.project.document.layers.single { it.layerId == photo.layerId }
                    val portableUri = Uri.parse(portablePhoto.uri)
                    assertNotEquals(source, portableUri)
                    assertArrayEquals(original, bytes(portableUri))
                    fun restoreUri(document: ProDocument) = document.copy(layers = document.layers.map { layer ->
                        if (layer.uri == portablePhoto.uri) layer.copy(uri = photo.uri) else layer
                    })
                    assertEquals(project.document, restoreUri(reopened.project.document))
                    assertEquals(project.resetDocument, restoreUri(reopened.project.resetDocument))
                    val image = ProRaster.renderBoundSources(rule.activity, reopened.project.document,
                        artboard.width, artboard.height, preview = false)
                    try {
                        val pixels = IntArray(projected.size)
                        image.getPixels(pixels, 0, artboard.width, 0, 0, artboard.width, artboard.height)
                        assertArrayEquals(projected, pixels)
                    } finally { image.recycle() }
                } finally { reopened.discardUnadopted() }
            }
        }
    }

    @Test fun actualBodyDragSnapsToAVisibleGuideAndReopensTheSameNativePosition() =
        withOwnedTransformPhotos(::verifyCenterGuideSnap)

    private fun verifyCenterGuideSnap(folder: File) =
        withWork(ownedPhotos = folder) { work, owned ->
            val originalBytes = bytes(work.photo)
            option("New Photo")
            rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
            waitForEditableCanvas()
            val initial = snapshot(work)
            assertEquals(.5f, initial.layer.x, 0f)
            assertEquals(.5f, initial.layer.y, 0f)
            val guide = 1f / 3f
            rule.openProTool("Transform")
            tag("pro-transform-guide-snap")
            rule.onNodeWithTag("pro-transform-guide-snap").assertIsSelected()

            fun match() = canvas.fetchSemanticsNode().config[ProGuideMatchSemanticsKey]
            fun TouchInjectionScope.nearGuide(at: Int): Offset {
                val edge = minOf(width, height).toFloat()
                return center + Offset(-edge / 6f + at.dp.toPx(), 0f)
            }

            canvas.performTouchInput {
                down(center)
                moveTo(nearGuide(6))
            }
            rule.waitUntil(15_000) { match().x == guide && match().y == null }
            rule.waitUntil(15_000) { Color.green(canvasPixel(guide, .13f)) > 190 }
            assertEquals(initial.document, snapshot(work).document)
            assertEquals(initial.session.history, snapshot(work).session.history)

            canvas.performTouchInput { cancel() }
            rule.waitUntil(15_000) { match().x == null }
            val cancelled = snapshot(work)
            assertEquals(initial.document, cancelled.document)
            assertEquals(initial.session.history, cancelled.session.history)
            assertEquals(initial.session.contentRevision, cancelled.session.contentRevision)
            assertEquals(initial.session.sourceRevision, cancelled.session.sourceRevision)

            canvas.performTouchInput {
                down(center)
                moveTo(nearGuide(6))
            }
            rule.waitUntil(15_000) { match().x == guide && match().y == null }
            canvas.performTouchInput { moveTo(nearGuide(10)) }
            rule.waitUntil(15_000) { match().x == guide }
            canvas.performTouchInput { moveTo(nearGuide(15)) }
            rule.waitUntil(15_000) { match().x == null }
            canvas.performTouchInput {
                moveTo(nearGuide(4))
                up()
            }
            rule.waitUntil(15_000) { work.document.value.layers.single().x == guide && match().x == null }
            val snapped = snapshot(work)
            assertEquals(initial.layer.copy(x = guide), snapped.layer)
            assertEquals(initial.session.history.undo.size + 1, snapped.session.history.undo.size)
            assertEquals(initial.document, snapped.session.history.undo.last().document)
            assertEquals(initial.session.contentRevision + 1, snapped.session.contentRevision)
            assertEquals(initial.session.sourceRevision, snapped.session.sourceRevision)

            tapText("X", scroll = true)
            val position = rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
            assertEquals(guide, position.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
            val output = exportPng(work, owned, chooseFormat = true)
            assertEquals(RED, output[32 * EDGE + 10])
            assertEquals(BLUE, output[32 * EDGE + 40])
            assertEquals(0, Color.alpha(output[32 * EDGE + 57]))
            assertTrue(output.all { Color.green(it) == 0 })
            assertArrayEquals(originalBytes, bytes(work.photo))

            history("Undo")
            rule.waitUntil(15_000) { work.document.value == initial.document }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == snapped.document }
            option("Save project")
            val name = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
            name.performTextReplacement(work.name)
            name.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(work.name)))
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(snapped.document, saved.content.document)
            val native = ProStore.encode(saved.content.document)
            assertEquals(JSONObject(ProStore.encode(initial.document)).getInt("version"), JSONObject(native).getInt("version"))
            assertEquals(native, ProStore.encode(requireNotNull(ProStore.decode(native))))

            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == saved.content.document && work.session.value.saveTarget.savedRef == saved.project
            }
            waitForEditableCanvas()
            assertArrayEquals(output, exportPng(work, owned, chooseFormat = true))
            rule.openProTool("Transform")
            rule.onNodeWithTag("pro-transform-guide-snap").performScrollTo().assertIsNotSelected()
            assertArrayEquals(originalBytes, bytes(work.photo))
        }

    @Test fun movingARotatedPhotoSnapsItsProjectedEdgeAndReopensTheExactPng() =
        withOwnedTransformPhotos { folder ->
            val sourceSize = ProPixelSize(48, 24)
            withWork(sourceSize = sourceSize, ownedPhotos = folder) { work, owned ->
                val original = bytes(work.photo)
                val layer = ProImageGeometry.recordImport(
                    ProLayer(work.photo.toString(), name = "Rotated photo", scale = .5f,
                        rotationDegrees = 90f).withNewLayerId(),
                    sourceSize
                )
                val baseline = ProDocument(listOf(layer), background = ProBackground.TRANSPARENT,
                    canvasSize = ProPixelSize(EDGE, EDGE))
                assertTrue(ProStore.save(work.context, work.name, baseline))
                option("Open project…")
                tapText(work.name, scroll = true)
                rule.waitUntil(15_000) { work.document.value == baseline }
                waitForEditableCanvas()
                // The fitted 64×32 photo at scale .5 is 16×32 after rotation.
                verifyRotatedPhotoGuideMove(work, owned, original, BrushPoint(.125f, .5f),
                    ProGuideMatch(x = 0f), chooseFormat = true) { png ->
                    assertEquals(RED, png[24 * EDGE])
                    assertEquals(RED, png[24 * EDGE + 15])
                    assertEquals(BLUE, png[40 * EDGE + 4])
                    assertEquals(Color.TRANSPARENT, png[24 * EDGE + 16])
                    assertEquals(Color.TRANSPARENT, png[14 * EDGE + 4])
                }

                // Its right edge lands on the center line and its bottom edge on the lower third.
                val lowerThird = 2f / 3f
                verifyRotatedPhotoGuideMove(work, owned, original, BrushPoint(24f / EDGE, lowerThird - 16f / EDGE),
                    ProGuideMatch(x = .5f, y = lowerThird), chooseFormat = false) { png ->
                    fun pixel(x: Int, y: Int) = png[y * EDGE + x]
                    assertEquals(Color.TRANSPARENT, pixel(15, 18))
                    assertEquals(RED, pixel(16, 18))
                    assertEquals(RED, pixel(31, 18))
                    assertEquals(Color.TRANSPARENT, pixel(32, 18))
                    assertEquals(Color.TRANSPARENT, pixel(24, 9))
                    assertEquals(BLUE, pixel(24, 41))
                    assertEquals(Color.TRANSPARENT, pixel(24, 44))
                }
            }
        }

    private fun verifyRotatedPhotoGuideMove(
        work: Work, owned: MutableList<Uri>, source: ByteArray, target: BrushPoint, guides: ProGuideMatch,
        chooseFormat: Boolean, checkPixels: (IntArray) -> Unit
    ) {
        val initial = snapshot(work)
        rule.openProTool("Transform")
        tag("pro-transform-guide-snap")
        rule.onNodeWithTag("pro-transform-guide-snap").assertIsSelected()
        val authored = canvas.fetchSemanticsNode().config[ProAuthoredGuidesSemanticsKey]
        assertNull(authored.x)
        assertNull(authored.y)
        fun match() = canvas.fetchSemanticsNode().config[ProGuideMatchSemanticsKey]
        fun TouchInjectionScope.at(x: Float, y: Float): Offset {
            val edge = minOf(width, height).toFloat()
            return center + Offset((x - .5f) * edge, (y - .5f) * edge)
        }
        fun TouchInjectionScope.dragNearGuides() {
            down(at(initial.layer.x, initial.layer.y))
            moveTo(at(target.x, target.y) + Offset(4.dp.toPx(), if (guides.y == null) 0f else -2.dp.toPx()))
        }

        canvas.performTouchInput { dragNearGuides() }
        rule.waitUntil(15_000) { match() == guides }
        assertEquals(initial.document, snapshot(work).document)
        assertEquals(initial.session.history, snapshot(work).session.history)
        canvas.performTouchInput { cancel() }
        rule.waitUntil(15_000) { match() == ProGuideMatch() }
        val cancelled = snapshot(work)
        assertEquals(initial.document, cancelled.document)
        assertEquals(initial.session.history, cancelled.session.history)
        assertEquals(initial.session.contentRevision, cancelled.session.contentRevision)

        canvas.performTouchInput { dragNearGuides() }
        rule.waitUntil(15_000) { match() == guides }
        canvas.performTouchInput { up() }
        rule.waitUntil(15_000) {
            val layer = work.document.value.layers.single()
            kotlin.math.abs(layer.x - target.x) < .0001f && kotlin.math.abs(layer.y - target.y) < .0001f &&
                match() == ProGuideMatch()
        }
        val snapped = snapshot(work)
        assertEquals(target.x, snapped.layer.x, .0001f)
        assertEquals(target.y, snapped.layer.y, .0001f)
        assertEquals(initial.layer, snapped.layer.copy(x = initial.layer.x, y = initial.layer.y))
        assertEquals(initial.session.history.undo.size + 1, snapped.session.history.undo.size)
        assertEquals(initial.document, snapped.session.history.undo.last().document)
        assertEquals(initial.session.contentRevision + 1, snapped.session.contentRevision)
        assertEquals(initial.session.sourceRevision, snapped.session.sourceRevision)
        assertEquals(initial.session.saveTarget, snapped.session.saveTarget)
        assertEquals(initial.session.selectedLayer, snapped.session.selectedLayer)

        val png = exportPng(work, owned, chooseFormat = chooseFormat)
        checkPixels(png)
        assertTrue(png.all { Color.green(it) == 0 })
        assertArrayEquals(source, bytes(work.photo))
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == initial.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == snapped.document }
        option("Save project")
        rule.waitUntil(15_000) {
            val saved = ProStore.loadNamed(work.context, work.name)
            saved != null && saved.content.document == snapped.document && work.session.value.saveTarget.savedRef == saved.project
        }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(snapped.document, saved.content.document)
        assertEquals(JSONObject(ProStore.encode(initial.document)).getInt("version"),
            JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == saved.content.document && work.session.value.saveTarget.savedRef == saved.project
        }
        waitForEditableCanvas()
        assertArrayEquals(png, exportPng(work, owned, chooseFormat = true))
        assertArrayEquals(source, bytes(work.photo))
    }

    @Test fun rotatedPhotoEdgesSnapToAuthoredGuidesWithAnOffsetCenterAndExactNamedReopen() =
        withOwnedTransformPhotos { folder ->
            val sourceSize = ProPixelSize(48, 24)
            withWork(sourceSize = sourceSize, ownedPhotos = folder, ownedSource = true) { work, owned ->
                val original = bytes(work.photo)
                val layer = ProImageGeometry.recordImport(
                    ProLayer(work.photo.toString(), name = "Rotated photo", scale = .5f,
                        rotationDegrees = 90f).withNewLayerId(),
                    sourceSize
                )
                val baseline = ProDocument(listOf(layer), background = ProBackground.TRANSPARENT,
                    canvasSize = ProPixelSize(EDGE, EDGE))
                assertTrue(ProStore.save(work.context, work.name, baseline))
                option("Open project…")
                tapText(work.name, scroll = true)
                rule.waitUntil(15_000) { work.document.value == baseline }
                waitForEditableCanvas()
                rule.openProTool("Transform")
                tag("pro-transform-artboard-rulers")
                tag("pro-transform-guide-snap")
                val initial = snapshot(work)

                val leftGuide = 19f / EDGE
                val bottomGuide = 45f / EDGE
                // The fitted 64×32 photo becomes 32×16 at .5 scale, then 16×32
                // after its right-angle rotation. The projected half extents are 8 and 16.
                val centerX = 27f / EDGE
                val centerY = 29f / EDGE
                fun guides() = canvas.fetchSemanticsNode().config[ProAuthoredGuidesSemanticsKey]
                fun match() = canvas.fetchSemanticsNode().config[ProGuideMatchSemanticsKey]
                fun TouchInjectionScope.at(x: Float, y: Float): Offset {
                    val span = minOf(width, height).toFloat()
                    return center + Offset((x - .5f) * span, (y - .5f) * span)
                }
                canvas.performTouchInput {
                    down(at(0f, .5f) + Offset(12.dp.toPx(), 0f))
                    moveTo(at(leftGuide, .5f))
                    up()
                }
                rule.waitUntil(15_000) { guides().x == leftGuide && guides().y == null }
                canvas.performTouchInput {
                    down(at(.5f, 0f) + Offset(0f, 12.dp.toPx()))
                    moveTo(at(.5f, bottomGuide))
                    up()
                }
                rule.waitUntil(15_000) { guides().x == leftGuide && guides().y == bottomGuide }
                assertEquals(initial.document, snapshot(work).document)
                assertEquals(initial.session.history, snapshot(work).session.history)

                fun TouchInjectionScope.nearEdges() = at(centerX, centerY) + Offset(2.dp.toPx(), -2.dp.toPx())
                canvas.performTouchInput {
                    down(center)
                    moveTo(nearEdges())
                }
                rule.waitUntil(15_000) { match().x == leftGuide && match().y == bottomGuide }
                assertEquals(initial.document, snapshot(work).document)
                canvas.performTouchInput { cancel() }
                rule.waitUntil(15_000) { match().x == null && match().y == null }
                assertEquals(initial.document, snapshot(work).document)
                assertEquals(initial.session.history, snapshot(work).session.history)
                assertEquals(initial.session.contentRevision, snapshot(work).session.contentRevision)
                assertEquals(leftGuide, guides().x)
                assertEquals(bottomGuide, guides().y)

                canvas.performTouchInput {
                    down(center)
                    moveTo(nearEdges())
                }
                rule.waitUntil(15_000) { match().x == leftGuide && match().y == bottomGuide }
                canvas.performTouchInput { up() }
                rule.waitUntil(15_000) {
                    val moved = work.document.value.layers.single()
                    kotlin.math.abs(moved.x - centerX) < .0001f &&
                        kotlin.math.abs(moved.y - centerY) < .0001f && match().x == null && match().y == null
                }
                val moved = snapshot(work)
                assertEquals(centerX, moved.layer.x, .0001f)
                assertEquals(centerY, moved.layer.y, .0001f)
                assertEquals(leftGuide, moved.layer.x - 8f / EDGE, .0001f)
                assertEquals(bottomGuide, moved.layer.y + 16f / EDGE, .0001f)
                assertEquals(initial.layer, moved.layer.copy(x = initial.layer.x, y = initial.layer.y))
                assertEquals(initial.session.history.undo.size + 1, moved.session.history.undo.size)
                assertEquals(initial.document, moved.session.history.undo.last().document)
                assertEquals(initial.session.sourceRevision, moved.session.sourceRevision)

                val png = exportPng(work, owned, chooseFormat = true)
                fun pixel(x: Int, y: Int) = png[y * EDGE + x]
                assertEquals(Color.TRANSPARENT, pixel(18, 20))
                assertEquals(RED, pixel(19, 20))
                assertEquals(RED, pixel(34, 20))
                assertEquals(Color.TRANSPARENT, pixel(35, 20))
                assertEquals(BLUE, pixel(27, 44))
                assertEquals(Color.TRANSPARENT, pixel(27, 45))
                assertTrue(png.all { Color.green(it) == 0 })
                assertArrayEquals(original, bytes(work.photo))

                history("Undo")
                rule.waitUntil(15_000) { work.document.value == initial.document }
                history("Redo")
                rule.waitUntil(15_000) { work.document.value == moved.document }
                option("Save project")
                waitText("Editable Pro project saved")
                val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
                assertEquals(moved.document, saved.content.document)
                assertEquals(JSONObject(ProStore.encode(initial.document)).getInt("version"),
                    JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
                rule.runOnIdle {
                    work.document.value = ProDocument()
                    work.session.value = ProWorkspaceSession()
                    work.generation.intValue++
                }
                waitText("Open a photo or create a canvas from Options.")
                option("Open project…")
                tapText(work.name, scroll = true)
                rule.waitUntil(15_000) {
                    work.document.value == saved.content.document && work.session.value.saveTarget.savedRef == saved.project
                }
                waitForEditableCanvas()
                assertArrayEquals(png, exportPng(work, owned, chooseFormat = true))
                assertArrayEquals(original, bytes(work.photo))
            }
        }

    @Test fun actualRulersFollowTheZoomedCanvasAndStayOutOfTheExport() = withWork { work, owned ->
        val original = bytes(work.photo)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
        waitForEditableCanvas()
        val unadorned = exportPng(work, owned, chooseFormat = true)
        rule.openProTool("Transform")
        val initial = snapshot(work)
        val guideToggle = rule.onNodeWithTag("pro-transform-guide-snap")
        val rulerToggle = rule.onNodeWithTag("pro-transform-artboard-rulers")
        fun viewport() = canvas.fetchSemanticsNode().config[ProViewportSemanticsKey]
        val rail = Color.rgb(37, 46, 59)
        fun railInteriorPixels(): Int {
            val image = canvas.captureToImage()
            val viewport = viewport()
            val extent = minOf(image.width, image.height) * viewport.zoom
            val left = (image.width / 2f - extent * viewport.x).coerceAtLeast(0f)
            val top = (image.height / 2f - extent * viewport.y).coerceAtLeast(0f)
            val density = rule.activity.resources.displayMetrics.density
            val pixels = image.toPixelMap()
            // The ruler sits underneath the 2dp object boundary. Sample within
            // the top rail and beyond the object's outline and the "px" label.
            return (5..9).sumOf { y ->
                (24..32 step 2).count { x ->
                    pixels[(left + x * density).toInt(), (top + y * density).toInt()].toArgb() == rail
                }
            }
        }

        assertEquals(0, railInteriorPixels())
        rulerToggle.performScrollTo().assertIsDisplayed().assertIsNotSelected()
        tag("pro-transform-artboard-rulers")
        rulerToggle.assertIsSelected()
        guideToggle.assertIsNotSelected()
        val status = canvas.fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        assertTrue(status.endsWith("Artboard rulers, 64 by 64 pixels"))
        rule.waitUntil(15_000) { railInteriorPixels() >= 16 }

        canvas.performTouchInput {
            val radius = minOf(width, height) * .12f
            val left = Offset(radius, 0f)
            val pan = Offset(radius * .55f, radius * .25f)
            down(0, center - left)
            down(1, center + left)
            updatePointerTo(0, center - left * 2f)
            updatePointerTo(1, center + left * 2f)
            move()
            updatePointerTo(0, center - left * 2f - pan)
            updatePointerTo(1, center + left * 2f - pan)
            move()
            up(0)
            up(1)
        }
        rule.waitUntil(15_000) {
            val view = viewport()
            view.zoom in 1.9f..2.1f && (view.x > .515f || view.y > .51f)
        }
        rule.waitUntil(15_000) { railInteriorPixels() >= 16 }
        val zoomed = snapshot(work)
        assertEquals(initial.document, zoomed.document)
        assertEquals(initial.session.history, zoomed.session.history)
        assertEquals(initial.session.contentRevision, zoomed.session.contentRevision)

        assertArrayEquals(unadorned, exportPng(work, owned, chooseFormat = false))
        assertArrayEquals(original, bytes(work.photo))
        tag("pro-transform-artboard-rulers")
        rulerToggle.assertIsNotSelected()
        assertEquals(0, railInteriorPixels())
        assertEquals(zoomed.session.history, snapshot(work).session.history)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun rulerCornerSwitchesUnitsAndRetainsThirdsSnappingWithoutChangingExport() =
        withOwnedTransformPhotos { folder ->
            val artboard = ProPixelSize(96, 64)
            withWork(sourceSize = artboard, ownedPhotos = folder, ownedSource = true) { work, owned ->
                val original = bytes(work.photo)
                option("New Photo")
                rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
                waitForEditableCanvas()
                val originalPng = exportPng(work, owned, chooseFormat = true, expectedSize = artboard)
                rule.openProTool("Transform")
                tag("pro-transform-artboard-rulers")
                tag("pro-transform-guide-snap")
                val baseline = snapshot(work)

                fun rulerDescription() = canvas.fetchSemanticsNode().config[SemanticsProperties.StateDescription]
                fun artboardSpan(width: Int, height: Int): Offset {
                    val scale = minOf(width.toFloat() / artboard.width, height.toFloat() / artboard.height)
                    return Offset(artboard.width * scale, artboard.height * scale)
                }
                fun rulerCornerPixels(): List<Int> {
                    val image = canvas.captureToImage()
                    val span = artboardSpan(image.width, image.height)
                    val left = (image.width - span.x) / 2f
                    val top = (image.height - span.y) / 2f
                    val density = rule.activity.resources.displayMetrics.density
                    val pixels = image.toPixelMap()
                    return (3..19).flatMap { y ->
                        (3..30).map { x -> pixels[(left + x * density).toInt(), (top + y * density).toInt()].toArgb() }
                    }
                }

                assertTrue(rulerDescription().endsWith("Artboard rulers, 96 by 64 pixels"))
                val pixelCorner = rulerCornerPixels()
                assertTrue(Color.rgb(37, 46, 59) in pixelCorner)
                canvas.performTouchInput {
                    val span = artboardSpan(width, height)
                    click(center - span / 2f + Offset(12.dp.toPx(), 12.dp.toPx()))
                }
                rule.waitUntil(15_000) { rulerDescription().endsWith("Artboard rulers, 0 to 100 percent on each axis") }
                rule.waitUntil(15_000) { rulerCornerPixels() != pixelCorner }

                val third = 1f / 3f
                fun match() = canvas.fetchSemanticsNode().config[ProGuideMatchSemanticsKey]
                canvas.performTouchInput {
                    val target = center + Offset(-artboardSpan(width, height).x / 6f + 6.dp.toPx(), 0f)
                    down(center)
                    moveTo(target)
                }
                rule.waitUntil(15_000) { match().x == third && match().y == null }
                canvas.performTouchInput { cancel() }
                rule.waitUntil(15_000) { match().x == null && match().y == null }
                assertEquals(baseline.document, snapshot(work).document)
                assertEquals(baseline.session.history, snapshot(work).session.history)
                assertEquals(baseline.session.contentRevision, snapshot(work).session.contentRevision)

                canvas.performTouchInput {
                    val reach = Offset(minOf(width, height) * .12f, 0f)
                    down(0, center - reach)
                    down(1, center + reach)
                    updatePointerTo(0, center - reach * 2f)
                    updatePointerTo(1, center + reach * 2f)
                    move()
                    up(0)
                    up(1)
                }
                rule.waitUntil(15_000) { canvas.fetchSemanticsNode().config[ProViewportSemanticsKey].zoom in 1.9f..2.1f }
                assertTrue(rulerDescription().endsWith("Artboard rulers, 0 to 100 percent on each axis"))
                canvas.performCustomAccessibilityActionWithLabel("Show pixel rulers")
                assertTrue(rulerDescription().endsWith("Artboard rulers, 96 by 64 pixels"))
                rule.onNodeWithTag("pro-transform-guide-snap").assertIsSelected()
                assertEquals(baseline.session.history, snapshot(work).session.history)
                assertArrayEquals(originalPng, exportPng(work, owned, chooseFormat = false, expectedSize = artboard))
                assertArrayEquals(original, bytes(work.photo))
            }
        }

    @OptIn(ExperimentalTestApi::class)
    @Test fun rulerGuidesOwnBothAxesWithoutEditingAndSnapOnlyTheMovedLayer() =
        withOwnedTransformPhotos { folder ->
            withWork(ownedPhotos = folder, ownedSource = true) { work, owned ->
                val original = bytes(work.photo)
                option("New Photo")
                rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
                waitForEditableCanvas()
                rule.openProTool("Transform")
                tag("pro-transform-artboard-rulers")
                tag("pro-transform-guide-snap")
                val baseline = snapshot(work)

                fun guides() = canvas.fetchSemanticsNode().config[ProAuthoredGuidesSemanticsKey]
                fun match() = canvas.fetchSemanticsNode().config[ProGuideMatchSemanticsKey]
                fun TouchInjectionScope.at(x: Float, y: Float): Offset {
                    val span = minOf(width, height).toFloat()
                    return center + Offset((x - .5f) * span, (y - .5f) * span)
                }
                canvas.performTouchInput {
                    down(at(0f, .5f) + Offset(12.dp.toPx(), 0f))
                    moveTo(at(.25f, .5f))
                    up()
                }
                rule.waitUntil(15_000) { guides().x == .25f && guides().y == null }
                canvas.performTouchInput {
                    down(at(.5f, 0f) + Offset(0f, 12.dp.toPx()))
                    moveTo(at(.5f, .75f))
                    up()
                }
                rule.waitUntil(15_000) { guides().x == .25f && guides().y == .75f }
                rule.waitUntil(15_000) {
                    Color.green(canvasPixel(.25f, .57f)) > 120 && Color.green(canvasPixel(.44f, .75f)) > 120
                }
                val authored = guides()
                canvas.performTouchInput {
                    down(at(0f, .5f) + Offset(12.dp.toPx(), 0f))
                    moveTo(at(.40625f, .56f))
                }
                rule.waitUntil(15_000) { Color.green(canvasPixel(.40625f, .56f)) > 120 }
                assertEquals(authored, guides())
                canvas.performTouchInput { cancel() }
                rule.waitUntil(15_000) {
                    guides() == authored && Color.green(canvasPixel(.40625f, .56f)) == 0
                }
                assertEquals(baseline.document, snapshot(work).document)
                assertEquals(baseline.session.history, snapshot(work).session.history)
                assertEquals(baseline.session.contentRevision, snapshot(work).session.contentRevision)

                fun TouchInjectionScope.nearGuides(): Offset = at(.25f, .75f) + Offset(4.dp.toPx(), -4.dp.toPx())
                canvas.performTouchInput {
                    down(center)
                    moveTo(nearGuides())
                }
                rule.waitUntil(15_000) { match().x == .25f && match().y == .75f }
                canvas.performTouchInput { cancel() }
                rule.waitUntil(15_000) { match().x == null && match().y == null }
                assertEquals(baseline.session.history, snapshot(work).session.history)
                canvas.performTouchInput {
                    down(center)
                    moveTo(nearGuides())
                    up()
                }
                rule.waitUntil(15_000) {
                    work.document.value.layers.single().let { it.x == .25f && it.y == .75f }
                }
                val moved = snapshot(work)
                assertEquals(baseline.layer.copy(x = .25f, y = .75f), moved.layer)
                assertEquals(baseline.session.history.undo.size + 1, moved.session.history.undo.size)
                assertEquals(baseline.session.sourceRevision, moved.session.sourceRevision)
                assertEquals(authored, guides())

                val png = exportPng(work, owned, chooseFormat = true)
                assertEquals(RED, png[48 * EDGE + 6])
                assertEquals(BLUE, png[48 * EDGE + 36])
                assertEquals(Color.TRANSPARENT, png[48 * EDGE + 54])
                assertEquals(Color.TRANSPARENT, png[15 * EDGE + 36])
                assertTrue(png.all { Color.green(it) == 0 })
                option("Save project")
                rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
                rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
                val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
                assertEquals(moved.document, saved.content.document)

                val originalOwner = work.session.value.saveTarget.workId
                option("Open project…")
                tapText(work.name, scroll = true)
                rule.waitUntil(15_000) {
                    work.session.value.saveTarget.workId != originalOwner && work.document.value == saved.content.document
                }
                waitForEditableCanvas()
                rule.openProTool("Transform")
                assertNull(guides().x)
                assertNull(guides().y)
                val rulerToggle = rule.onNodeWithTag("pro-transform-artboard-rulers")
                if (!rulerToggle.fetchSemanticsNode().config[SemanticsProperties.Selected]) {
                    tag("pro-transform-artboard-rulers")
                }
                val reopened = snapshot(work)
                canvas.performCustomAccessibilityActionWithLabel("Place vertical guide at layer center")
                assertEquals(.25f, guides().x)
                assertNull(guides().y)
                canvas.performCustomAccessibilityActionWithLabel("Remove vertical guide")
                assertNull(guides().x)
                assertEquals(reopened.document, snapshot(work).document)
                assertEquals(reopened.session.history, snapshot(work).session.history)
                assertArrayEquals(original, bytes(work.photo))
            }
        }

    @Test fun layeredExtentKeepsBothPhotosAtTheirPhysicalPixelsThroughSaveOpenAndReset() =
        verifyLayeredExtent(perspectiveMask = false)

    @Test fun canvasExtentPreservesEveryPixelAndEditableStrokeOnAProjectedPhoto() =
        verifyPaintedCanvasExtent(fixed = false)

    @Test fun canvasExtentKeepsAnEditableFixedPerspectiveMaskAtItsOriginalPixels() =
        verifyPaintedCanvasExtent(fixed = true)

    private fun verifyPaintedCanvasExtent(fixed: Boolean) = withWork { work, owned ->
        val originalSize = ProPixelSize(128, 128)
        val expanded = ProPixelSize(256, 128)
        val originalBytes = bytes(work.photo)
        val opened = ProMaskSource.open(work.context, work.photo, EDGE, EDGE.toLong() * EDGE)
        opened.bitmap.recycle()
        val imported = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = "Projected paint", scale = .5f).withNewLayerId(), opened.source.size)
        val stroke = ProMaskStroke(listOf(ProMaskPoint(.1875f, .5f)), .03f, 0)
        val fixedAttachment = if (fixed) ProPaintedMaskAttachment(1f, ProMaskArtboardPose.photo(imported)) else null
        val mask = ProPaintedMask("af161f00-0000-4000-8000-000000000004", requireNotNull(imported.layerId),
            requireNotNull(imported.nativePlacementId), opened.source, ProMaskCoverage(listOf(stroke)),
            attachment = fixedAttachment)
        val painted = imported.copy(paintedMask = mask, advancedPrecision = ProPrecisionTransform(perspectiveX = .25))
        val base = ProDocument(canvasSize = originalSize, background = ProBackground.TRANSPARENT)
        val initial = base.copy(layers = listOf(painted), sourceCanvasSetup = ProCanvasSetup.from(base))
        val reset = requireNotNull(ProImageGeometry.reset(initial))
        val sourceName = "Painted extent source"
        assertTrue(ProStore.save(work.context, sourceName, initial, reset))

        fun openNamed(name: String, expected: ProDocument) {
            option("Open project…")
            rule.waitUntil(15_000) { rule.onAllNodes(hasText(name) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            tapText(name, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == expected && work.session.value.saveTarget.savedRef?.name == name
            }
            waitForEditableCanvas()
        }
        fun sample(layer: ProLayer, size: ProPixelSize): Pair<Int, Int> {
            val (edge, pixels) = ProRaster.imageDecodeBudget(layer, size.width, size.height, preview = false)
            return ImagePipeline.decodeSize(opened.source.size.width, opened.source.size.height, edge, pixels)
        }
        fun matrix(layer: ProLayer, size: ProPixelSize) =
            requireNotNull(ProLayerPrecision.projection(layer, size.width, size.height)).localToArtboard.matrixValues()

        openNamed(sourceName, initial)
        val originalPixels = exportPng(work, owned, chooseFormat = true, expectedSize = originalSize)
        assertEquals(if (fixed) RED else Color.TRANSPARENT, originalPixels[64 * originalSize.width + 41])
        assertEquals(if (fixed) Color.TRANSPARENT else RED, originalPixels[64 * originalSize.width + 45])
        val previous = snapshot(work)
        rule.openProTool("Canvas")
        tag("pro-layered-canvas-size")
        rule.onNodeWithTag("pro-canvas-width").performTextReplacement(expanded.width.toString())
        rule.onNodeWithTag("pro-canvas-height").performTextReplacement(expanded.height.toString())
        tapText("Apply canvas size")
        rule.waitUntil(15_000) { work.document.value.canvasSize == expanded }
        val after = snapshot(work)
        val moved = after.document.layers.single()
        val expectedMask = mask.copy(attachment = fixedAttachment?.let {
            it.copy(artboardAspect = expanded.aspect, mask = it.mask.copy(x = .25f))
        })
        assertEquals(painted.copy(x = .25f, paintedMask = expectedMask), moved)
        assertEquals(expectedMask, moved.paintedMask)
        assertEquals(previous.session.sourceRevision, after.session.sourceRevision)
        assertEquals(previous.session.history.undo.size + 1, after.session.history.undo.size)
        assertEquals(initial, after.session.history.undo.last().document)
        assertTrue(matrix(painted, originalSize).contentEquals(matrix(moved, expanded)))
        assertEquals(sample(painted, originalSize), sample(moved, expanded))
        val pixels = exportPng(work, owned, chooseFormat = false, expectedSize = expanded)
        for (y in 0 until expanded.height) {
            val expected = IntArray(expanded.width)
            originalPixels.copyInto(expected, 0, y * originalSize.width, (y + 1) * originalSize.width)
            assertArrayEquals("Canvas row $y", expected, pixels.copyOfRange(y * expanded.width, (y + 1) * expanded.width))
        }
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == initial }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == after.document }

        option("Save project as…")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(after.document, saved.content.document)
        assertEquals(reset, saved.content.resetDocument)
        val wire = ProStore.encode(saved.content.document)
        assertEquals(if (fixed) 125 else 124, JSONObject(wire).getInt("version"))
        assertEquals(after.document, ProStore.decode(wire))
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        openNamed(work.name, after.document)
        option("Reset all edits")
        rule.waitUntil(15_000) { work.document.value == reset }
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == after.document }
        assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = true, expectedSize = expanded))
        assertArrayEquals(originalBytes, bytes(work.photo))
    }

    @Test fun canvasExtentKeepsHardPerspectiveMaskAtTheSamePhysicalPixels() =
        verifyLayeredExtent(perspectiveMask = true)

    @Test fun canvasExtentPreservesEditableVectorAndPhotoPixelsTogether() =
        verifyLayeredExtent(perspectiveMask = false, includeVector = true)

    private fun verifyLayeredExtent(perspectiveMask: Boolean, includeVector: Boolean = false) = withWork { work, owned ->
        val mainSource = bytes(work.photo)
        val smallSource = media("extent-neighbor") { output ->
            val bitmap = Bitmap.createBitmap(12, 8, Bitmap.Config.ARGB_8888)
            try {
                val pixels = IntArray(12 * 8) { index -> if (index % 12 < 6) Color.GREEN else Color.YELLOW }
                bitmap.setPixels(pixels, 0, 12, 0, 0, 12, 8)
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            } finally { bitmap.recycle() }
        }.also { owned += it }
        val smallBytes = bytes(smallSource)
        val originalSize = ProPixelSize(64, 64)
        val largeSize = ProPixelSize(96, if (includeVector) 64 else 80)
        val base = ProDocument(canvasSize = originalSize, background = ProBackground.TRANSPARENT)
        val mainPhoto = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = "Main", x = .375f, scale = .75f).withNewLayerId(), originalSize
        )
        val compound = ProCompoundSelection(listOf(
            ProSelectionOperation(ProSelectionCombine.REPLACE,
                ProSelectionShape.Rectangle(4.0 / 64, 10.0 / 64, 44.0 / 64, 50.0 / 64)),
            ProSelectionOperation(ProSelectionCombine.SUBTRACT,
                ProSelectionShape.Rectangle(16.0 / 64, 27.0 / 64, 21.0 / 64, 37.0 / 64))
        ))
        val main = mainPhoto.copy(compoundMask = requireNotNull(ProCompoundMask.attach(compound, mainPhoto, 64, 64)))
        val neighborPhoto = ProImageGeometry.recordImport(
            ProLayer(smallSource.toString(), name = "Neighbor", x = .84375f, y = .75f,
                scale = .1875f, rotationDegrees = 90f).withNewLayerId(), ProPixelSize(12, 8)
        )
        val crop = ProSelection(ProSelectionKind.RECTANGLE, centerX = .84375f, centerY = .75f,
            width = .25f, height = .125f)
        val neighbor = neighborPhoto.copy(mask = ProToolMath.applySelection(crop, neighborPhoto, originalSize.aspect))
        val affinePhoto = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = "Precise photo", x = .75f, y = .125f, scale = .125f).withNewLayerId(),
            originalSize
        ).copy(advancedPrecision = ProPrecisionTransform(scaleX = 1.25, scaleY = .75, skewX = .25))
        val perspectivePhoto = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = "Perspective photo", x = .375f, y = .125f, scale = .125f)
                .withNewLayerId(), originalSize
        )
        val projectedMask = if (perspectiveMask) {
            ProToolMath.applySelection(ProSelection(ProSelectionKind.RECTANGLE, centerX = .375f, centerY = .125f,
                width = .0625f, height = .0625f), perspectivePhoto, originalSize.aspect)
        } else null
        val projectedPhoto = perspectivePhoto.copy(
            mask = projectedMask, advancedPrecision = ProPrecisionTransform(perspectiveX = .25, perspectiveY = -.125)
        )
        val ellipsePhoto = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = "Ellipse photo", x = .375f, y = .875f, scale = .125f).withNewLayerId(),
            originalSize
        )
        val ellipse = ProSelection(ProSelectionKind.ELLIPSE, centerX = .375f, centerY = .875f,
            width = .125f, height = .125f)
        val oval = ellipsePhoto.copy(mask = ProToolMath.applySelection(ellipse, ellipsePhoto, originalSize.aspect))
        val layers = listOf(main, neighbor, affinePhoto, oval, projectedPhoto).toMutableList()
        if (includeVector) layers += vectorBadge(originalSize, .875f, .3125f)
        val group = ProLayerNode.Group("8e200000-0000-4000-8000-000000000077", "Layered photos",
            layers.map { ProLayerNode.Layer(requireNotNull(it.layerId)) }, opacity = .5f)
        val initial = base.copy(layers = layers, sourceCanvasSetup = ProCanvasSetup.from(base),
            layerTree = ProLayerTree(listOf(group)))
        val neutral = requireNotNull(ProImageGeometry.reset(initial))
        val seedName = "Extent source"
        assertTrue(ProStore.save(work.context, seedName, initial, neutral))
        option("Open project…")
        rule.waitUntil(15_000) {
            rule.onAllNodes(hasText(seedName) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        tapText(seedName, scroll = true)
        rule.waitUntil(15_000) { work.document.value == initial && work.session.value.saveTarget.savedRef?.name == seedName }
        waitForEditableCanvas()
        val initialPixels = exportPng(work, owned, chooseFormat = true)
        fun throughGroup(color: Int) = Color.argb(128, Color.red(color), Color.green(color), Color.blue(color))
        assertEquals(throughGroup(RED), initialPixels[32 * 64 + 8])
        assertEquals(throughGroup(BLUE), initialPixels[32 * 64 + 40])
        assertEquals(throughGroup(Color.GREEN), initialPixels[45 * 64 + 54])
        assertEquals(throughGroup(Color.YELLOW), initialPixels[51 * 64 + 54])
        // On the same y row the tilted photo covers both samples on opposite sides of its split.
        assertEquals(throughGroup(RED), initialPixels[8 * 64 + 45])
        assertEquals(throughGroup(BLUE), initialPixels[8 * 64 + 50])
        assertEquals(throughGroup(RED), initialPixels[8 * 64 + 22])
        if (perspectiveMask) {
            // The right edge of the owned rectangle is inside the projected photo.
            assertEquals(throughGroup(BLUE), initialPixels[8 * 64 + 24])
            assertEquals(Color.TRANSPARENT, initialPixels[8 * 64 + 26])
        } else {
            assertEquals(throughGroup(BLUE), initialPixels[8 * 64 + 26])
        }
        assertEquals(throughGroup(RED), initialPixels[56 * 64 + 22])
        assertEquals(throughGroup(BLUE), initialPixels[56 * 64 + 25])
        assertEquals(Color.TRANSPARENT, initialPixels[52 * 64 + 20])
        assertEquals(Color.TRANSPARENT, initialPixels[2 * 64 + 61])
        assertEquals(Color.TRANSPARENT, initialPixels[32 * 64 + 2])
        assertEquals(Color.TRANSPARENT, initialPixels[32 * 64 + 18])
        assertEquals(Color.TRANSPARENT, initialPixels[43 * 64 + 54])
        assertEquals(if (includeVector) throughGroup(Color.CYAN) else Color.TRANSPARENT, initialPixels[20 * 64 + 56])
        assertEquals(Color.TRANSPARENT, initialPixels[14 * 64 + 56])

        rule.openProTool("Canvas")
        rule.onNodeWithTag("pro-image-size").assertDoesNotExist()
        val before = snapshot(work)
        tag("pro-layered-canvas-size")
        val subject = if (includeVector) "layer" else "photo"
        waitText("Keeps each ${subject}’s position and size. The canvas grows or trims at the right and bottom edges.")
        val width = rule.onNodeWithTag("pro-canvas-width")
        val height = rule.onNodeWithTag("pro-canvas-height")
        width.performTextReplacement("40")
        tapText("Apply canvas size")
        waitText("Neighbor would exceed the supported photo placement range.")
        assertEquals(before.document, snapshot(work).document)
        assertEquals(before.session.history, snapshot(work).session.history)

        width.performTextReplacement(largeSize.width.toString())
        height.performTextReplacement(largeSize.height.toString())
        tapText("Apply canvas size")
        rule.waitUntil(15_000) { work.document.value.canvasSize == largeSize }
        val resized = snapshot(work)
        assertEquals(before.session.history.undo.size + 1, resized.session.history.undo.size)
        assertEquals(initial, resized.session.history.undo.last().document)
        assertEquals(before.session.sourceRevision, resized.session.sourceRevision)
        assertEquals(initial.sourceCanvasSetup, resized.document.sourceCanvasSetup)
        assertEquals(initial.layerTree, resized.document.layerTree)
        assertEquals(initial.layers, resized.document.layers.mapIndexed { index, layer ->
            val previous = initial.layers[index]
            layer.copy(x = previous.x, y = previous.y, scale = previous.scale)
        })

        val resizedProjectedPhoto = resized.document.layers.single { it.layerId == projectedPhoto.layerId }
        fun projection(layer: ProLayer, canvas: ProPixelSize) =
            requireNotNull(ProLayerPrecision.projection(layer, canvas.width, canvas.height))
                .localToArtboard.matrixValues()
        fun sampledSize(layer: ProLayer, canvas: ProPixelSize): Pair<Int, Int> {
            val (edge, pixels) = ProRaster.imageDecodeBudget(layer, canvas.width, canvas.height, preview = false)
            return ImagePipeline.decodeSize(originalSize.width, originalSize.height, edge, pixels)
        }
        assertTrue(projection(projectedPhoto, originalSize).contentEquals(projection(resizedProjectedPhoto, largeSize)))
        assertEquals(sampledSize(projectedPhoto, originalSize), sampledSize(resizedProjectedPhoto, largeSize))

        val pixels = exportPng(work, owned, chooseFormat = false, expectedSize = largeSize)
        for (y in 0 until largeSize.height) for (x in 0 until largeSize.width) {
            val expected = if (x < originalSize.width && y < originalSize.height)
                initialPixels[y * originalSize.width + x] else Color.TRANSPARENT
            assertEquals("Physical pixel ($x, $y)", expected, pixels[y * largeSize.width + x])
        }
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == initial }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == resized.document }

        option("Save project as…")
        val saveAsName = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
        saveAsName.performTextReplacement(work.name)
        saveAsName.assertTextContains(work.name, substring = false)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(work.name, saved.project.name)
        assertEquals(resized.document, saved.content.document)
        assertEquals(neutral, saved.content.resetDocument)
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        option("Open project…")
        rule.waitUntil(15_000) {
            rule.onAllNodes(hasText(work.name) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == resized.document && work.session.value.saveTarget.savedRef == saved.project
        }
        assertEquals(listOf(group), work.document.value.layerTree?.roots)
        option("Reset all edits")
        rule.waitUntil(15_000) { work.document.value == neutral }
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == resized.document }
        assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = true, expectedSize = largeSize))
        assertArrayEquals(mainSource, bytes(work.photo))
        assertArrayEquals(smallBytes, bytes(smallSource))
    }

    @Test fun proportionalCanvasExtentPreservesEditableGroupMaskPixelsAndHistory() =
        verifyCanvasExtentWithMasks(changesProportions = false)

    @Test fun canvasExtentChangesProportionsWithEditableGroupMaskPixelsAndHistoryIntact() =
        verifyCanvasExtentWithMasks(changesProportions = true)

    private fun verifyCanvasExtentWithMasks(changesProportions: Boolean) = withWork { work, owned ->
        fun id(index: Int) = "8e200000-0000-4000-8000-" + index.toString().padStart(12, '0')
        val originalSize = ProPixelSize(64, 64)
        val largeSize = if (changesProportions) ProPixelSize(96, 80) else ProPixelSize(128, 128)
        val source = bytes(work.photo)
        val base = ProDocument(canvasSize = originalSize, background = ProBackground.TRANSPARENT)
        val left = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = "Left", x = .25f, scale = .25f).withNewLayerId(), originalSize
        )
        val right = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = "Right", x = .75f, scale = .25f).withNewLayerId(), originalSize
        )
        val vector = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
            ProSelectionShape.Rectangle(.125, .25, .375, .75))))
        val vectorMask = ProGroupMask(id(11), id(10), originalSize, selection = vector,
            coverage = ProMaskCoverage(listOf(ProMaskStroke(listOf(ProMaskPoint(.25f, .5f)), .05f, 0))))
            .withEdgeRefinement(ProAuthoredSelectionStep.FEATHER, 2)
        val plane = ProImportedPixelMask(originalSize, outside = 0, samples = ByteArray(64 * 64) {
            if (it % 64 < 48) 128.toByte() else 255.toByte()
        })
        val importedMask = ProGroupMask(id(21), id(20), originalSize,
            pixelBase = ProGroupMaskPixelBase(0, 0, plane),
            placement = ProGroupMaskPlacement(linked = changesProportions,
                rotationHundredths = if (changesProportions) 9000 else 0))
        val groups = listOf(
            ProLayerNode.Group(id(10), "Vector coverage", listOf(ProLayerNode.Layer(requireNotNull(left.layerId))),
                mask = vectorMask),
            ProLayerNode.Group(id(20), "Imported coverage", listOf(ProLayerNode.Layer(requireNotNull(right.layerId))),
                mask = importedMask)
        )
        val initial = base.copy(layers = listOf(left, right), sourceCanvasSetup = ProCanvasSetup.from(base),
            layerTree = ProLayerTree(groups))
        val neutral = requireNotNull(ProImageGeometry.reset(initial))
        val seed = "Masked extent source"
        assertTrue(ProStore.save(work.context, seed, initial, neutral))
        option("Open project…")
        waitText(seed)
        tapText(seed, scroll = true)
        rule.waitUntil(15_000) { work.document.value == initial && work.session.value.saveTarget.savedRef?.name == seed }
        waitForEditableCanvas()
        val pixels = exportPng(work, owned, chooseFormat = true)
        assertEquals(Color.TRANSPARENT, pixels[32 * 64 + 16])
        assertEquals(RED, pixels[32 * 64 + 11])
        assertEquals(Color.argb(128, 255, 0, 0), pixels[32 * 64 + 44])
        if (changesProportions) {
            assertEquals(128, Color.alpha(pixels[32 * 64 + 52]))
        } else {
            assertEquals(BLUE, pixels[32 * 64 + 52])
        }

        rule.openProTool("Canvas")
        rule.onNodeWithTag("pro-image-size").assertDoesNotExist()
        val before = snapshot(work)
        tag("pro-layered-canvas-size")
        val width = rule.onNodeWithTag("pro-canvas-width")
        val height = rule.onNodeWithTag("pro-canvas-height")
        width.performTextReplacement(largeSize.width.toString())
        height.performTextReplacement(largeSize.height.toString())
        tapText("Apply canvas size")
        rule.waitUntil(15_000) { work.document.value.canvasSize == largeSize }
        val resized = snapshot(work)
        assertEquals(before.session.history.undo.size + 1, resized.session.history.undo.size)
        assertEquals(initial, resized.session.history.undo.last().document)
        assertEquals(before.session.sourceRevision, resized.session.sourceRevision)
        val initialMasks = listOf(vectorMask, importedMask)
        val placedMasks = requireNotNull(resized.document.layerTree).groupMasks
        assertEquals(initialMasks, placedMasks.mapIndexed { index, mask ->
            mask.copy(placement = initialMasks[index].placement)
        })
        for ((index, mask) in placedMasks.withIndex()) {
            val originalMask = initialMasks[index]
            assertEquals(if (changesProportions) 100 else 50, mask.placement.scalePercent)
            assertEquals(originalMask.placement.rotationHundredths, mask.placement.rotationHundredths)
            assertEquals(originalMask.pointAt(.25, .5),
                mask.pointAt(16.0 / largeSize.width, 32.0 / largeSize.height))
        }
        if (changesProportions) {
            val originalPlacement = importedMask.placement
            val resizedPlacement = placedMasks.last().placement
            val translated = requireNotNull(resizedPlacement.translated(8.0 / largeSize.width, 4.0 / largeSize.height))
            assertEquals(originalPlacement.x + .125, translated.x, .000001)
            assertEquals(originalPlacement.y + .0625, translated.y, .000001)
            val wire = JSONObject(ProStore.encode(resized.document))
            assertEquals(122, wire.getInt("version"))
            assertEquals(resized.document, ProStore.decode(wire.toString()))
            wire.put("version", 121)
            assertNull(ProStore.decode(wire.toString()))
            wire.put("version", 122)
            wire.getJSONObject("canvasSize").put("width", 95)
            assertNull(ProStore.decode(wire.toString()))
        }

        val expanded = exportPng(work, owned, chooseFormat = false, expectedSize = largeSize)
        for (y in 0 until largeSize.height) for (x in 0 until largeSize.width) {
            val expected = if (x < 64 && y < 64) pixels[y * 64 + x] else Color.TRANSPARENT
            assertEquals("Physical pixel ($x, $y)", expected, expanded[y * largeSize.width + x])
        }
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == initial }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == resized.document }

        option("Save project as…")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(resized.document, saved.content.document)
        assertEquals(neutral, saved.content.resetDocument)
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        option("Open project…")
        waitText(work.name)
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == resized.document && work.session.value.saveTarget.savedRef == saved.project
        }
        option("Reset all edits")
        rule.waitUntil(15_000) { work.document.value == neutral }
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == resized.document }
        assertArrayEquals(expanded, exportPng(work, owned, chooseFormat = true, expectedSize = largeSize))
        assertArrayEquals(source, bytes(work.photo))
    }

    @Test fun imageSizeEnlargesAFullFramePhotoAndRetainsEditableHistory() =
        withWork(sourceSize = ProPixelSize(64, 64)) { work, owned ->
            val original = bytes(work.photo)
            val size = ProPixelSize(64, 64)
            val larger = ProPixelSize(128, 128)
            val layer = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Full-frame photo").withNewLayerId(), size
            )
            val canvas = ProDocument(layers = listOf(layer), background = ProBackground.TRANSPARENT,
                sourceAspectRatio = size.aspect, canvasSize = size)
            val initial = canvas.copy(sourceCanvasSetup = ProCanvasSetup.from(canvas))
            val seedName = "${work.name} seed"
            assertTrue(ProStore.save(work.context, seedName, initial, initial))
            option("Open project…")
            tapText(seedName, scroll = true)
            rule.waitUntil(15_000) { work.document.value == initial && work.session.value.saveTarget.savedRef?.name == seedName }
            waitForEditableCanvas()

            assertEquals(ProCanvasExtentChange.Declined(
                "These dimensions exceed the full-size export limit on this device."),
                ProImageSize.resize(initial, larger, 12_000))
            val before = snapshot(work)
            rule.openProTool("Canvas")
            tag("pro-image-size")
            rule.onNodeWithTag("pro-image-size-width").performTextReplacement("128")
            rule.onNodeWithTag("pro-image-size-height").performTextReplacement("128")
            tapText("Apply image size")
            val enlarged = initial.copy(canvasSize = larger)
            rule.waitUntil(15_000) { work.document.value == enlarged }
            val resized = snapshot(work)
            assertEquals(before.session.history.undo.size + 1, resized.session.history.undo.size)
            assertEquals(initial, resized.session.history.undo.last().document)
            assertEquals(before.session.sourceRevision, resized.session.sourceRevision)
            assertEquals(layer, resized.document.layers.single())

            val output = exportPng(work, owned, chooseFormat = true, expectedSize = larger)
            assertEquals(RED, output[64 * 128 + 20])
            assertEquals(BLUE, output[64 * 128 + 108])
            for ((x, rightWeight) in listOf(63 to .25, 64 to .75)) {
                val pixel = output[64 * 128 + x]
                fun expected(left: Int, right: Int) = (left * (1.0 - rightWeight) + right * rightWeight).roundToInt()
                assertEquals(255, Color.alpha(pixel))
                assertTrue(kotlin.math.abs(Color.red(pixel) - expected(Color.red(RED), Color.red(BLUE))) <= 1)
                assertTrue(kotlin.math.abs(Color.green(pixel) - expected(Color.green(RED), Color.green(BLUE))) <= 1)
                assertTrue(kotlin.math.abs(Color.blue(pixel) - expected(Color.blue(RED), Color.blue(BLUE))) <= 1)
            }
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == initial }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == enlarged }

            option("Save project as…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(enlarged, saved.content.document)
            assertEquals(initial, saved.content.resetDocument)
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) { work.document.value == enlarged && work.session.value.saveTarget.savedRef == saved.project }
            assertArrayEquals(output, exportPng(work, owned, chooseFormat = true, expectedSize = larger))
            assertArrayEquals(original, bytes(work.photo))
        }

    @Test fun imageSizeDownsamplesThePhotoCompositionWithOriginalsAndHistoryIntact() =
        verifyImageSizeResampling(grouped = false)

    @Test fun imageSizeDownsamplesAnEditablePhotoGroupWithoutChangingItsLayerTree() =
        verifyImageSizeResampling(grouped = true)

    @Test fun imageSizeResamplesTheVisiblePhotoAndKeepsProjectedPaintEditable() =
        verifyPaintedImageSize(singlePhoto = false)

    @Test fun imageSizeResamplesASolePaintedPhotoWithVisibleCoverage() =
        verifyPaintedImageSize(singlePhoto = true)

    @Test fun imageSizeResamplesASolePhotoWithAFixedPaintedMask() =
        verifyPaintedImageSize(singlePhoto = true, fixedPaint = true)

    @Test fun imageSizeEnlargesASourceFollowingPaintedPhoto() =
        verifyPaintedImageSize(singlePhoto = true, enlarge = true)

    @Test fun imageSizeEnlargesAPhotoWithAffineFixedPaint() =
        verifyPaintedImageSize(singlePhoto = true, fixedPaint = true, enlarge = true)

    @Test fun imageSizeEnlargesAGroupWithFrozenPerspectivePaint() =
        verifyPaintedImageSize(singlePhoto = true, enlarge = true, frozenPaint = true)

    private fun verifyPaintedImageSize(
        singlePhoto: Boolean, fixedPaint: Boolean = false, enlarge: Boolean = false, frozenPaint: Boolean = false
    ) = withWork(
        sourceSize = if (singlePhoto) ProPixelSize(256, 256) else ProPixelSize(EDGE, EDGE)
    ) { work, owned ->
        val beforeSize = if (enlarge) ProPixelSize(64, 64) else ProPixelSize(256, 256)
        val afterSize = ProPixelSize(128, 128)
        val sourceBytes = bytes(work.photo)
        val field = if (singlePhoto) null else media("image-size-full-photo") { output ->
            val source = Bitmap.createBitmap(beforeSize.width, beforeSize.height, Bitmap.Config.ARGB_8888)
            try {
                source.eraseColor(Color.GREEN)
                check(source.compress(Bitmap.CompressFormat.PNG, 100, output))
            } finally { source.recycle() }
        }.also { owned += it }
        val fieldBytes = field?.let(::bytes)
        val background = field?.let {
            ProImageGeometry.recordImport(ProLayer(it.toString(), name = "Full-size lower photo").withNewLayerId(), beforeSize)
        }
        val sourceSize = if (singlePhoto) ProPixelSize(256, 256) else ProPixelSize(EDGE, EDGE)
        val original = ProMaskSource.open(work.context, work.photo, sourceSize.edge, sourceSize.pixelCount)
        original.bitmap.recycle()
        val imported = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = "Painted photo", scale = if (singlePhoto) 1f else .5f)
                .withNewLayerId(), original.source.size)
        val stroke = if (singlePhoto && !enlarge) ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), .12f, 0)
            else ProMaskStroke(listOf(ProMaskPoint(.1875f, .5f)), .03f, 0)
        val strokes = if (enlarge) listOf(stroke,
            ProMaskStroke(listOf(ProMaskPoint(.75f, .5f)), .08f, 0, hardness = .55f, opacityPercent = 60))
            else listOf(stroke)
        val perspective = ProPrecisionTransform(perspectiveX = .25)
        val attachment = when {
            frozenPaint -> ProPaintedMaskAttachment(1f, ProMaskArtboardPose.photo(imported),
                fixedPerspective = perspective)
            fixedPaint -> ProPaintedMaskAttachment(1f, ProMaskArtboardPose.photo(imported)
                .copy(x = if (enlarge) .5f else .375f))
            else -> null
        }
        val mask = ProPaintedMask("af161f00-0000-4000-8000-000000000005", requireNotNull(imported.layerId),
            requireNotNull(imported.nativePlacementId), original.source, ProMaskCoverage(strokes),
            attachment = attachment)
        val painted = imported.copy(paintedMask = mask, advancedPrecision = perspective,
            y = if (frozenPaint) .625f else imported.y)
        val tree = if (frozenPaint) {
            val groupId = "af161f00-0000-4000-8000-000000000006"
            val groupMask = ProGroupMask("af161f00-0000-4000-8000-000000000007", groupId, beforeSize,
                selection = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
                    ProSelectionShape.Rectangle(.125, .25, .875, .875)))))
            ProLayerTree(listOf(ProLayerNode.Group(groupId, "Frozen paint group",
                listOf(ProLayerNode.Layer(requireNotNull(painted.layerId))), mask = groupMask)))
        } else null
        val base = ProDocument(canvasSize = beforeSize, background = ProBackground.TRANSPARENT)
        val initial = base.copy(layers = listOfNotNull(background, painted), sourceCanvasSetup = ProCanvasSetup.from(base),
            layerTree = tree)
        val reset = requireNotNull(ProImageGeometry.reset(initial))
        val sourceName = "Image size paint source"
        assertTrue(ProStore.save(work.context, sourceName, initial, reset))

        fun openNamed(name: String, expected: ProDocument) {
            option("Open project…")
            rule.waitUntil(15_000) { rule.onAllNodes(hasText(name) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            tapText(name, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == expected && work.session.value.saveTarget.savedRef?.name == name
            }
            waitForEditableCanvas()
        }
        fun decodedSamples(size: ProPixelSize): Long {
            val sampled = background ?: painted
            val originalSize = requireNotNull(sampled.sourceSize)
            val (edge, pixels) = ProRaster.imageDecodeBudget(sampled, size.width, size.height, preview = false)
            val (width, height) = ImagePipeline.decodeSize(originalSize.width, originalSize.height, edge, pixels)
            return width.toLong() * height
        }
        fun sampledPaintedPhoto(size: ProPixelSize): ProPixelSize {
            var sampled: ProPixelSize? = null
            ProRaster.renderWithLoader(initial.copy(canvasSize = size), size.width, size.height, preview = false) {
                    layer, edge, pixels ->
                ProMaskSource.open(work.context, Uri.parse(layer.uri), edge, pixels, layer.originalIdentity).bitmap.also {
                    if (layer.layerId == painted.layerId) sampled = ProPixelSize(it.width, it.height)
                }
            }.recycle()
            return requireNotNull(sampled)
        }
        openNamed(sourceName, initial)
        exportPng(work, owned, chooseFormat = true, expectedSize = beforeSize)
        val prior = snapshot(work)
        rule.openProTool("Canvas")
        tag("pro-image-size")
        rule.onNodeWithTag("pro-image-size-width").performTextReplacement(afterSize.width.toString())
        rule.onNodeWithTag("pro-image-size-height").performTextReplacement(afterSize.height.toString())
        tapText("Apply image size")
        val expected = initial.copy(canvasSize = afterSize)
        rule.waitUntil(15_000) {
            work.document.value == expected &&
                work.session.value.history.undo.size == prior.session.history.undo.size + 1
        }
        val resized = snapshot(work)
        assertEquals(expected, resized.document)
        assertEquals(mask, resized.document.layers.last().paintedMask)
        assertEquals(tree, resized.document.layerTree)
        if (enlarge) {
            assertEquals(ProPixelSize(100, 100), sampledPaintedPhoto(beforeSize))
            assertEquals(ProPixelSize(199, 199), sampledPaintedPhoto(afterSize))
        } else assertTrue(decodedSamples(afterSize) < decodedSamples(beforeSize))
        assertEquals(prior.session.sourceRevision, resized.session.sourceRevision)
        assertEquals(prior.session.saveTarget, resized.session.saveTarget)
        assertEquals(prior.session.history.undo.size + 1, resized.session.history.undo.size)
        assertEquals(prior.session.history.undo, resized.session.history.undo.dropLast(1))
        assertEquals(initial, resized.session.history.undo.last().document)
        assertTrue(resized.session.history.redo.isEmpty())
        val png = exportPng(work, owned, chooseFormat = false, expectedSize = afterSize)
        if (enlarge) {
            // Inverse projective points at (19.5,64.5) and (25.5,64.5) have distances
            // .00819 and .03296 from the authored .1875,.5 erase center (radius .03).
            // The fixed affine mask instead erases the second point, not the first.
            assertEquals(if (fixedPaint) RED else Color.TRANSPARENT, png[64 * 128 + 19])
            assertEquals(if (fixedPaint) Color.TRANSPARENT else RED, png[64 * 128 + 25])
            // (94.5,64.5) lies within the .044 inner radius of the 60%-opacity stroke.
            assertEquals(Color.argb(102, 0, 0, 255), png[64 * 128 + 94])
            if (frozenPaint) {
                // The photo moved down 1/8 canvas; its frozen projected mask did not.
                assertEquals(RED, png[80 * 128 + 20])
                assertEquals(BLUE, png[80 * 128 + 94])
                assertEquals(Color.TRANSPARENT, png[64 * 128 + 116])
            }
            val wire = ProStore.encode(resized.document)
            val version = if (frozenPaint) 135 else if (fixedPaint) 125 else 124
            assertEquals(version, JSONObject(wire).getInt("version"))
            assertEquals(resized.document, ProStore.decode(wire))
            assertNull(ProStore.decode(JSONObject(wire).put("version", version - 1).toString()))
        } else if (fixedPaint) {
            assertEquals(Color.TRANSPARENT, png[64 * 128 + 48])
            assertEquals(RED, png[64 * 128 + 28])
            assertEquals(BLUE, png[64 * 128 + 88])
        } else if (singlePhoto) {
            assertEquals(Color.TRANSPARENT, png[64 * 128 + 64])
            assertEquals(RED, png[64 * 128 + 40])
            assertEquals(BLUE, png[64 * 128 + 88])
        } else {
            assertEquals(Color.GREEN, png[64 * 128 + 41])
            assertEquals(RED, png[64 * 128 + 45])
            assertEquals(BLUE, png[75 * 128 + 77])
        }
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == initial }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == resized.document }

        option("Save project as…")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(resized.document, saved.content.document)
        assertEquals(reset, saved.content.resetDocument)
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        openNamed(work.name, resized.document)
        assertArrayEquals(png, exportPng(work, owned, chooseFormat = true, expectedSize = afterSize))
        if (field != null) assertArrayEquals(fieldBytes, bytes(field))

        if (singlePhoto && !fixedPaint && !frozenPaint) {
            val conceal = ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), 1f, 0)
            val hidden = initial.copy(layers = listOf(painted.copy(
                paintedMask = mask.copy(coverage = ProMaskCoverage(listOf(conceal))))))
            val hiddenName = "Fully concealed photo"
            assertTrue(ProStore.save(work.context, hiddenName, hidden, reset))
            openNamed(hiddenName, hidden)
            rule.openProTool("Canvas")
            rule.onNodeWithTag("pro-image-size").assertDoesNotExist()
            val hiddenPng = exportPng(work, owned, chooseFormat = false, expectedSize = beforeSize)
            assertTrue(hiddenPng.all { it == Color.TRANSPARENT })
        }
        assertArrayEquals(sourceBytes, bytes(work.photo))
    }

    @Test fun imageSizeResamplesAnUnmaskedPerspectivePhotoWithoutChangingItsPose() =
        verifyImageSizeResampling(grouped = false, perspective = true)

    @Test fun imageSizeEnlargesAnUnmaskedPerspectivePhotoWithoutChangingItsPose() =
        verifyImageSizeResampling(grouped = false, perspective = true, enlarge = true)

    @Test fun imageSizeEnlargesAnIsolatedPerspectivePhotoAndEditableVector() =
        verifyImageSizeResampling(grouped = true, perspective = true, includeVector = true, enlarge = true)

    @Test fun imageSizeEnlargesAProjectedRectangleAndRetainsItsEditableMask() =
        verifyImageSizeResampling(grouped = false, perspective = true, enlarge = true,
            analyticMask = ProSelectionKind.RECTANGLE)

    @Test fun imageSizeEnlargesARootProjectedFreehandAndKeepsItsConcaveMask() =
        verifyImageSizeResampling(grouped = false, perspective = true, enlarge = true,
            analyticMask = ProSelectionKind.LASSO)

    @Test fun imageSizeEnlargesAConcealedRootFreehandAndKeepsItsProjectedMask() =
        verifyImageSizeResampling(grouped = false, perspective = true, enlarge = true,
            analyticMask = ProSelectionKind.LASSO, invertedMask = true)

    @Test fun imageSizeEnlargesAGroupedProjectedEllipseAndEditableVector() =
        verifyImageSizeResampling(grouped = true, perspective = true, includeVector = true, enlarge = true,
            analyticMask = ProSelectionKind.ELLIPSE)

    @Test fun imageSizeEnlargesAGroupedFreehandWithOpacityOnceAndIndependentChildren() =
        verifyImageSizeResampling(grouped = true, perspective = true, includeVector = true, enlarge = true,
            analyticMask = ProSelectionKind.LASSO)

    @Test fun imageSizeEnlargesAConcealedGroupedFreehandAndKeepsItsProjectedMask() =
        verifyImageSizeResampling(grouped = true, perspective = true, includeVector = true, enlarge = true,
            analyticMask = ProSelectionKind.LASSO, invertedMask = true)

    @Test fun imageSizeEnlargesARootProjectedRectangleFeatherWithIndependentAlpha() =
        verifyProjectedFeatherImageSize(inverted = false)

    @Test fun imageSizeEnlargesAConcealedRootRectangleFeatherWithIndependentAlpha() =
        verifyProjectedFeatherImageSize(inverted = true)

    @Test fun imageSizeEnlargesARootProjectedEllipseFeatherWithIndependentAlpha() =
        verifyProjectedFeatherImageSize(inverted = false, kind = ProSelectionKind.ELLIPSE)

    @Test fun imageSizeEnlargesAConcealedRootEllipseFeatherWithIndependentAlpha() =
        verifyProjectedFeatherImageSize(inverted = true, kind = ProSelectionKind.ELLIPSE)

    @Test fun imageSizeEnlargesARootProjectedFreehandFeatherWithIndependentAlpha() =
        verifyProjectedFeatherImageSize(inverted = false, kind = ProSelectionKind.LASSO)

    @Test fun imageSizeEnlargesAConcealedRootFreehandFeatherWithIndependentAlpha() =
        verifyProjectedFeatherImageSize(inverted = true, kind = ProSelectionKind.LASSO)

    @Test fun imageSizeEnlargesAGroupedProjectedRectangleFeatherWithIndependentAlpha() =
        verifyProjectedFeatherImageSize(inverted = false, grouped = true)

    @Test fun imageSizeEnlargesAConcealedGroupedRectangleFeatherWithIndependentAlpha() =
        verifyProjectedFeatherImageSize(inverted = true, grouped = true)

    @Test fun imageSizeEnlargesAGroupedProjectedEllipseFeatherWithIndependentAlpha() =
        verifyProjectedFeatherImageSize(inverted = false, kind = ProSelectionKind.ELLIPSE, grouped = true)

    @Test fun imageSizeEnlargesAConcealedGroupedEllipseFeatherWithIndependentAlpha() =
        verifyProjectedFeatherImageSize(inverted = true, kind = ProSelectionKind.ELLIPSE, grouped = true)

    @Test fun imageSizeEnlargesAParentMaskedRectangleFeatherWithIndependentAlpha() =
        verifyProjectedFeatherImageSize(inverted = false, kind = ProSelectionKind.RECTANGLE,
            owner = FeatherImageSizeOwner.DIRECT_MASKED)

    @Test fun imageSizeEnlargesAConcealedParentMaskedRectangleFeatherWithIndependentAlpha() =
        verifyProjectedFeatherImageSize(inverted = true, kind = ProSelectionKind.RECTANGLE,
            owner = FeatherImageSizeOwner.DIRECT_MASKED)

    @Test fun imageSizeEnlargesAParentMaskedEllipseFeatherWithIndependentAlpha() =
        verifyProjectedFeatherImageSize(inverted = false, kind = ProSelectionKind.ELLIPSE,
            owner = FeatherImageSizeOwner.DIRECT_MASKED)

    @Test fun imageSizeEnlargesAConcealedParentMaskedEllipseFeatherWithIndependentAlpha() =
        verifyProjectedFeatherImageSize(inverted = true, kind = ProSelectionKind.ELLIPSE,
            owner = FeatherImageSizeOwner.DIRECT_MASKED)

    @Test fun imageSizeEnlargesANestedRectangleFeatherWithIndependentAlpha() =
        verifyProjectedFeatherImageSize(inverted = false, kind = ProSelectionKind.RECTANGLE,
            owner = FeatherImageSizeOwner.NESTED)

    @Test fun imageSizeEnlargesAConcealedNestedRectangleFeatherWithIndependentAlpha() =
        verifyProjectedFeatherImageSize(inverted = true, kind = ProSelectionKind.RECTANGLE,
            owner = FeatherImageSizeOwner.NESTED)

    @Test fun imageSizeEnlargesANestedEllipseFeatherWithIndependentAlpha() =
        verifyProjectedFeatherImageSize(inverted = false, kind = ProSelectionKind.ELLIPSE,
            owner = FeatherImageSizeOwner.NESTED)

    @Test fun imageSizeEnlargesAConcealedNestedEllipseFeatherWithIndependentAlpha() =
        verifyProjectedFeatherImageSize(inverted = true, kind = ProSelectionKind.ELLIPSE,
            owner = FeatherImageSizeOwner.NESTED)

    @Test fun imageSizeEnlargesAMaskedNestedRectangleFeatherWithIndependentAlpha() =
        verifyProjectedFeatherImageSize(inverted = false, kind = ProSelectionKind.RECTANGLE,
            owner = FeatherImageSizeOwner.NESTED_MASKED)

    @Test fun imageSizeEnlargesAConcealedMaskedNestedRectangleFeatherWithIndependentAlpha() =
        verifyProjectedFeatherImageSize(inverted = true, kind = ProSelectionKind.RECTANGLE,
            owner = FeatherImageSizeOwner.NESTED_MASKED)

    @Test fun imageSizeEnlargesAMaskedNestedEllipseFeatherWithIndependentAlpha() =
        verifyProjectedFeatherImageSize(inverted = false, kind = ProSelectionKind.ELLIPSE,
            owner = FeatherImageSizeOwner.NESTED_MASKED)

    @Test fun imageSizeEnlargesAConcealedMaskedNestedEllipseFeatherWithIndependentAlpha() =
        verifyProjectedFeatherImageSize(inverted = true, kind = ProSelectionKind.ELLIPSE,
            owner = FeatherImageSizeOwner.NESTED_MASKED)

    @Test fun imageSizeEnlargesAGroupedProjectedFreehandFeatherWithIndependentAlpha() =
        verifyProjectedFeatherImageSize(inverted = false, kind = ProSelectionKind.LASSO,
            grouped = true)

    @Test fun imageSizeEnlargesAConcealedGroupedFreehandFeatherWithIndependentAlpha() =
        verifyProjectedFeatherImageSize(inverted = true, kind = ProSelectionKind.LASSO,
            grouped = true)

    @Test fun imageSizeEnlargesAParentMaskedFreehandFeatherWithIndependentAlpha() =
        verifyProjectedFeatherImageSize(inverted = false, kind = ProSelectionKind.LASSO,
            owner = FeatherImageSizeOwner.DIRECT_MASKED)

    @Test fun imageSizeEnlargesAConcealedParentMaskedFreehandFeatherWithIndependentAlpha() =
        verifyProjectedFeatherImageSize(inverted = true, kind = ProSelectionKind.LASSO,
            owner = FeatherImageSizeOwner.DIRECT_MASKED)

    @Test fun imageSizeEnlargesANestedFreehandFeatherWithIndependentAlpha() =
        verifyProjectedFeatherImageSize(inverted = false, kind = ProSelectionKind.LASSO,
            owner = FeatherImageSizeOwner.NESTED)

    @Test fun imageSizeEnlargesAConcealedNestedFreehandFeatherWithIndependentAlpha() =
        verifyProjectedFeatherImageSize(inverted = true, kind = ProSelectionKind.LASSO,
            owner = FeatherImageSizeOwner.NESTED)

    @Test fun imageSizeEnlargesAMaskedNestedFreehandFeatherWithIndependentAlpha() =
        verifyProjectedFeatherImageSize(inverted = false, kind = ProSelectionKind.LASSO,
            owner = FeatherImageSizeOwner.NESTED_MASKED)

    @Test fun imageSizeEnlargesAConcealedMaskedNestedFreehandFeatherWithIndependentAlpha() =
        verifyProjectedFeatherImageSize(inverted = true, kind = ProSelectionKind.LASSO,
            owner = FeatherImageSizeOwner.NESTED_MASKED)

    @Test fun imageSizeEnlargesAParentMaskedProjectedFreehandWithIndependentChildren() =
        verifyProjectedFeatherImageSize(inverted = false, kind = ProSelectionKind.LASSO,
            owner = FeatherImageSizeOwner.DIRECT_MASKED, feather = 0f)

    @Test fun imageSizeEnlargesAConcealedParentMaskedFreehandWithIndependentChildren() =
        verifyProjectedFeatherImageSize(inverted = true, kind = ProSelectionKind.LASSO,
            owner = FeatherImageSizeOwner.DIRECT_MASKED, feather = 0f)

    @Test fun imageSizeEnlargesANestedProjectedFreehandWithIndependentChildren() =
        verifyProjectedFeatherImageSize(inverted = false, kind = ProSelectionKind.LASSO,
            owner = FeatherImageSizeOwner.NESTED, feather = 0f)

    @Test fun imageSizeEnlargesAConcealedNestedFreehandWithIndependentChildren() =
        verifyProjectedFeatherImageSize(inverted = true, kind = ProSelectionKind.LASSO,
            owner = FeatherImageSizeOwner.NESTED, feather = 0f)

    @Test fun imageSizeEnlargesAMaskedNestedProjectedFreehandWithIndependentChildren() =
        verifyProjectedFeatherImageSize(inverted = false, kind = ProSelectionKind.LASSO,
            owner = FeatherImageSizeOwner.NESTED_MASKED, feather = 0f)

    @Test fun imageSizeEnlargesAConcealedMaskedNestedFreehandWithIndependentChildren() =
        verifyProjectedFeatherImageSize(inverted = true, kind = ProSelectionKind.LASSO,
            owner = FeatherImageSizeOwner.NESTED_MASKED, feather = 0f)

    private enum class FeatherImageSizeOwner { DIRECT_MASKED, NESTED, NESTED_MASKED }

    private fun verifyProjectedFeatherImageSize(
        inverted: Boolean, kind: ProSelectionKind = ProSelectionKind.RECTANGLE, grouped: Boolean = false,
        owner: FeatherImageSizeOwner? = null, feather: Float = .05f
    ) =
        withWork(sourceSize = ProPixelSize(256, 256)) { work, owned ->
            require(owner == null || !grouped)
            val soft = feather > 0f
            require(feather == .05f || feather == 0f && kind == ProSelectionKind.LASSO && owner != null)
            val hasGroup = grouped || owner != null
            val groupedFreehandCase = hasGroup && kind == ProSelectionKind.LASSO
            val nested = owner == FeatherImageSizeOwner.NESTED || owner == FeatherImageSizeOwner.NESTED_MASKED
            val parentMasked = owner == FeatherImageSizeOwner.DIRECT_MASKED ||
                owner == FeatherImageSizeOwner.NESTED_MASKED
            val sourceSize = ProPixelSize(256, 256)
            val artboard = ProPixelSize(64, 64)
            val targetSize = ProPixelSize(128, 128)
            val exportBudget = 1_000_000L
            val originalBytes = bytes(work.photo)
            val original = ProMaskSource.open(work.context, work.photo, sourceSize.edge, sourceSize.pixelCount)
            original.bitmap.recycle()
            val imported = ProImageGeometry.recordImport(ProLayer(work.photo.toString(), name = "Feather photo",
                x = .5f, y = .5f, scale = .5f, originalIdentity = original.source).withNewLayerId(), sourceSize)
            val freehandPoints = listOf(BrushPoint(.3125f, .3125f), BrushPoint(.6875f, .3125f),
                BrushPoint(.6875f, .6875f), BrushPoint(.5f, .5625f), BrushPoint(.3125f, .6875f))
            val mask = ProToolMath.applySelection(ProSelection(kind, width = .375f, height = .375f,
                points = if (kind == ProSelectionKind.LASSO) freehandPoints else emptyList(),
                feather = feather, inverted = inverted), imported, artboard.aspect)
            val pose = ProPrecisionTransform(perspectiveX = .25, perspectiveY = -.125)
            val photo = imported.copy(mask = mask, advancedPrecision = pose)
            val leaf = ProLayerNode.Layer(requireNotNull(photo.layerId))
            val greenSize = ProPixelSize(16, 48)
            val greenUri = if (hasGroup) media("feather-green") { output ->
                val image = Bitmap.createBitmap(greenSize.width, greenSize.height, Bitmap.Config.ARGB_8888)
                try {
                    image.eraseColor(Color.GREEN)
                    check(image.compress(Bitmap.CompressFormat.PNG, 100, output))
                } finally { image.recycle() }
            }.also { owned += it } else null
            val greenBytes = greenUri?.let(::bytes)
            val green = greenUri?.let { uri ->
                val source = ProMaskSource.open(work.context, uri, greenSize.edge, greenSize.pixelCount)
                source.bitmap.recycle()
                ProImageGeometry.recordImport(ProLayer(uri.toString(), name = "Independent green",
                    x = .5f, y = .6875f, scale = .375f, originalIdentity = source.source).withNewLayerId(), greenSize)
            }
            val groupId = "f48a1200-6a2f-47a4-9864-b0378cbe5f7f"
            val innerId = "f48a1200-6a2f-47a4-9864-b0378cbe5f86"
            // Independent artboard apertures, not projections of the photo's owned mask.
            // Soft fixtures retain x=40..96,y=0..100 and outer y=40..108.
            // New hard fixtures use inner x=48..96 and outer y=48..108 so each parent
            // excludes a photo interior, independently of the Freehand's antialiased edge.
            val innerMask = if (parentMasked) ProGroupMask(
                "f48a1200-6a2f-47a4-9864-b0378cbe5f87", if (nested) innerId else groupId, artboard,
                selection = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
                    ProSelectionShape.Rectangle(if (soft) .25 else .3125, 0.0, .6875, .78125)))),
                placement = ProGroupMaskPlacement(x = .0625)) else null
            val outerMask = if (nested && parentMasked) ProGroupMask(
                "f48a1200-6a2f-47a4-9864-b0378cbe5f88", groupId, artboard,
                selection = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
                    ProSelectionShape.Rectangle(0.0, if (soft) .25 else .3125, 1.0, .78125)))),
                placement = ProGroupMaskPlacement(y = .0625)) else null
            val innerGroup = if (nested) ProLayerNode.Group(innerId, "Inner feather", listOf(leaf),
                opacity = .875f, mask = innerMask) else null
            val group = green?.let {
                val greenLeaf = ProLayerNode.Layer(requireNotNull(it.layerId))
                if (nested) ProLayerNode.Group(groupId, "Feather group",
                    listOf(requireNotNull(innerGroup), greenLeaf), opacity = .875f, mask = outerMask)
                else ProLayerNode.Group(groupId, "Feather group", listOf(leaf, greenLeaf),
                    opacity = .75f, mask = innerMask)
            }
            // Each .875 Group rounds to byte 223. A fully covered photo crosses both:
            // round(223*223/255)=195. Green is an outer sibling and crosses only one, giving 223.
            val opacity = if (nested) (223 * 223 + 127) / 255 else if (hasGroup) 191 else 255
            if (nested) assertEquals(195, opacity)
            val roots = ProLayerTree(listOf(group ?: leaf))
            assertEquals(listOfNotNull(outerMask, innerMask), roots.groupMasks)
            val base = ProDocument(background = ProBackground.TRANSPARENT, canvasSize = artboard)
            val initial = base.copy(layers = listOfNotNull(photo, green), layerTree = roots,
                sourceCanvasSetup = ProCanvasSetup.from(base))
            val root = initial.copy(layers = listOf(photo), layerTree = ProLayerTree(listOf(leaf)))
            val expected = initial.copy(canvasSize = targetSize)
            assertNull(requireNotNull(mask.anchor).precision)
            assertEquals(.5f, mask.anchor!!.scale, 0f)
            assertEquals(EditDocument(), photo.edits)

            fun assertEnlargement(document: ProDocument) {
                assertTrue(ProMath.valid(document))
                assertTrue(ProMath.valid(document.copy(canvasSize = targetSize)))
                assertTrue(ProLayerPrecision.supportsPerspective(document,
                    document.layers.single { it.layerId == photo.layerId }))
                val change = ProImageSize.resize(document, targetSize, exportBudget)
                assertTrue(change.toString(), change is ProCanvasExtentChange.Changed)
                assertEquals(document.copy(canvasSize = targetSize),
                    (change as ProCanvasExtentChange.Changed).document)
            }
            assertEnlargement(initial)
            assertEnlargement(initial.copy(layerTree = null))
            if (groupedFreehandCase) {
                for (document in listOf(initial, expected)) {
                    assertTrue(ProLayerPrecision.canFeatherMask(document, photo))
                    for (ownerGroup in listOfNotNull(group, innerGroup)) {
                        assertTrue(ProLayerPrecision.canEditGroupMask(document, ownerGroup))
                    }
                }
            }
            assertTrue(ProImageSize.canResize(initial, exportBudget))
            assertFalse(ProImageSize.canDownsample(initial, exportBudget))
            assertTrue(ProCanvasExtent.supportsLayers(initial, allowProjectedFeatherEnlargement = true))
            if (soft) {
                assertFalse(ProCanvasExtent.supportsLayers(initial))
                assertFalse(ProCanvasExtent.supportsPhotos(initial))
                assertTrue(ProCanvasExtent.resize(initial, targetSize, exportBudget) is ProCanvasExtentChange.Declined)
            }

            // The root contour forms now share admission, while Canvas extent keeps
            // refusing the same valid soft projections. Keep each hard counterpart too.
            val rectangle = mask.copy(kind = ProSelectionKind.RECTANGLE, points = emptyList(), feather = .05f)
            val ellipse = rectangle.copy(kind = ProSelectionKind.ELLIPSE)
            val freehand = rectangle.copy(kind = ProSelectionKind.LASSO, points = freehandPoints)
            for (contour in listOf(rectangle, ellipse, freehand)) {
                val softPhoto = photo.copy(mask = contour)
                val soft = root.copy(layers = listOf(softPhoto))
                assertTrue(ProLayerPrecision.supportsPerspective(soft, softPhoto))
                assertTrue(ProCanvasExtent.supportsLayers(soft, allowProjectedFeatherEnlargement = true))
                assertEnlargement(soft)
                assertFalse(ProCanvasExtent.supportsLayers(soft))
                assertTrue(ProCanvasExtent.resize(soft, targetSize, exportBudget) is ProCanvasExtentChange.Declined)
                assertEnlargement(soft.copy(layers = listOf(softPhoto.copy(mask = contour.copy(feather = 0f)))))
            }
            val directGroup = ProLayerNode.Group("f48a1200-6a2f-47a4-9864-b0378cbe5f80",
                "Guard group", listOf(leaf))
            val outer = ProLayerNode.Group("f48a1200-6a2f-47a4-9864-b0378cbe5f81",
                "Outer feather", listOf(directGroup))
            val groupMask = ProGroupMask("f48a1200-6a2f-47a4-9864-b0378cbe5f82", directGroup.id, artboard,
                ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
                    ProSelectionShape.Rectangle(0.0, 0.0, .75, 1.0)))))
            for (contour in listOf(rectangle, ellipse, freehand)) {
                val softPhoto = photo.copy(mask = contour)
                val direct = root.copy(layers = listOf(softPhoto), layerTree = ProLayerTree(listOf(directGroup)))
                assertTrue(ProCanvasExtent.supportsLayers(direct, allowProjectedFeatherEnlargement = true))
                assertEnlargement(direct)
                assertFalse(ProCanvasExtent.supportsLayers(direct))
                assertTrue(ProCanvasExtent.resize(direct, targetSize, exportBudget) is ProCanvasExtentChange.Declined)
                assertEnlargement(direct.copy(layers = listOf(softPhoto.copy(mask = contour.copy(feather = 0f)))))
                // The former valid masked/nested refusals are now admissions. Preserve each
                // hard counterpart and Canvas extent refusal, and cover either ancestor mask separately.
                val outerGuardMask = groupMask.copy(id = "f48a1200-6a2f-47a4-9864-b0378cbe5f8a",
                    groupId = outer.id)
                val maskedInner = directGroup.copy(mask = groupMask)
                for (graph in listOf(outer, maskedInner, outer.copy(children = listOf(maskedInner)),
                    outer.copy(mask = outerGuardMask),
                    outer.copy(mask = outerGuardMask, children = listOf(maskedInner)))) {
                    val admitted = direct.copy(layerTree = ProLayerTree(listOf(graph)))
                    assertTrue(ProMath.valid(admitted))
                    assertTrue(ProMath.valid(admitted.copy(canvasSize = targetSize)))
                    assertTrue(ProLayerPrecision.supportsPerspective(admitted, softPhoto))
                    assertTrue(ProCanvasExtent.supportsLayers(admitted, allowProjectedFeatherEnlargement = true))
                    assertEnlargement(admitted)
                    assertFalse(ProCanvasExtent.supportsLayers(admitted))
                    assertTrue(ProCanvasExtent.resize(admitted, targetSize, exportBudget) is ProCanvasExtentChange.Declined)
                    assertEnlargement(admitted.copy(layers =
                        listOf(softPhoto.copy(mask = contour.copy(feather = 0f)))))
                }
            }
            val groupedFreehand = root.copy(layers = listOf(photo.copy(mask = freehand)),
                layerTree = ProLayerTree(listOf(directGroup)))
            val passThrough = root.copy(layers = listOf(photo.copy(mask = rectangle)),
                layerTree = ProLayerTree(listOf(directGroup.copy(compositing = ProGroupCompositing.PASS_THROUGH))))
            val third = ProLayerNode.Group("f48a1200-6a2f-47a4-9864-b0378cbe5f83",
                "Third feather group", listOf(outer))
            val tooDeep = root.copy(layers = listOf(photo.copy(mask = rectangle)),
                layerTree = ProLayerTree(listOf(third)))
            // Grouped Freehand Feather is now admitted by the v140 contract above.
            // Pass Through and third-level positive Feather remain outside the native model.
            assertEnlargement(groupedFreehand)
            for (invalid in listOf(passThrough, tooDeep)) {
                assertFalse(ProLayerPrecision.supportsPerspective(invalid, invalid.layers.single()))
                assertFalse(ProMath.valid(invalid))
                assertTrue(ProImageSize.resize(invalid, targetSize, exportBudget) is ProCanvasExtentChange.Declined)
            }
            assertEnlargement(groupedFreehand.copy(layers =
                listOf(photo.copy(mask = freehand.copy(feather = 0f)))))

            val guardPhoto = photo.copy(mask = rectangle)
            val maskedDirect = root.copy(layers = listOf(guardPhoto),
                layerTree = ProLayerTree(listOf(directGroup.copy(mask = groupMask))))
            val fixedMask = groupMask.copy(placement = ProGroupMaskPlacement(
                canvasExtent = ProGroupMaskCanvasExtent(ProPixelSize(32, 32), artboard)))
            val fixedExtent = maskedDirect.copy(layerTree = ProLayerTree(listOf(directGroup.copy(mask = fixedMask))))
            assertTrue(ProMath.valid(fixedExtent))
            assertTrue(ProLayerPrecision.supportsPerspective(fixedExtent, guardPhoto))
            assertTrue(ProCanvasExtent.supportsLayers(fixedExtent, allowProjectedFeatherEnlargement = true))
            // The retained extent records canvas=64². Merely changing the document to 128²
            // would invalidate that reference; Image Size must refuse this valid initial model.
            assertFalse(ProMath.valid(fixedExtent.copy(canvasSize = targetSize)))
            assertEquals(ProCanvasExtentChange.Declined(
                "Image size needs an eligible native photo composition. Group masks need an isolated group " +
                    "with no separate canvas extent. Pass-through groups need full opacity."),
                ProImageSize.resize(fixedExtent, targetSize, exportBudget))
            assertFalse(ProCanvasExtent.supportsLayers(fixedExtent))
            assertTrue(ProCanvasExtent.resize(fixedExtent, targetSize, exportBudget) is ProCanvasExtentChange.Declined)
            assertEnlargement(maskedDirect)
            val effect = ProEffectInstance("f48a1200-6a2f-47a4-9864-b0378cbe5f89", ProPixelEffect.INVERT)
            val effects = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, directGroup.id), listOf(effect))
            val effected = maskedDirect.copy(layerTree =
                ProLayerTree(listOf(directGroup.copy(mask = groupMask, effectStack = effects))))
            assertTrue(ProMath.valid(effected))
            assertTrue(ProMath.valid(effected.copy(canvasSize = targetSize)))
            assertTrue(ProLayerPrecision.supportsPerspective(effected, guardPhoto))
            assertFalse(ProCanvasExtent.supportsLayers(effected, allowProjectedFeatherEnlargement = true))
            assertTrue(ProImageSize.resize(effected, targetSize, exportBudget) is ProCanvasExtentChange.Declined)
            for (blockedGroup in listOf(directGroup.copy(visible = false), directGroup.copy(opacity = 0f))) {
                val blocked = root.copy(layers = listOf(guardPhoto), layerTree = ProLayerTree(listOf(blockedGroup)))
                assertTrue(ProMath.valid(blocked))
                assertTrue(ProMath.valid(blocked.copy(canvasSize = targetSize)))
                assertTrue(ProLayerPrecision.supportsPerspective(blocked, guardPhoto))
                assertTrue(ProCanvasExtent.supportsLayers(blocked, allowProjectedFeatherEnlargement = true))
                assertTrue(ProImageSize.resize(blocked, targetSize, exportBudget) is ProCanvasExtentChange.Declined)
            }
            val other = ProImageGeometry.recordImport(imported.copy(name = "Other guard").withNewLayerId(), sourceSize)
            val otherLeaf = ProLayerNode.Layer(requireNotNull(other.layerId))
            val mixed = root.copy(layers = listOf(photo, other), layerTree = ProLayerTree(listOf(leaf, otherLeaf)))
            val clipped = mixed.copy(layerTree = ProLayerTree(listOf(leaf, otherLeaf.copy(clippingBase = photo.layerId))))
            assertTrue(ProMath.valid(clipped))
            assertTrue(ProMath.valid(clipped.copy(canvasSize = targetSize)))
            assertTrue(ProLayerPrecision.supportsPerspective(clipped, photo))
            assertTrue(ProCanvasExtent.supportsLayers(clipped, allowProjectedFeatherEnlargement = true))
            assertTrue(ProImageSize.resize(clipped, targetSize, exportBudget) is ProCanvasExtentChange.Declined)

            // Separate mask owners keep the existing mixed-composition boundaries.
            // Analytic + painted/compound masks on the same photo would instead be invalid.
            val linkedPaint = ProPaintedMask("f48a1200-6a2f-47a4-9864-b0378cbe5f84", requireNotNull(other.layerId),
                requireNotNull(other.nativePlacementId), original.source,
                ProMaskCoverage(listOf(ProMaskStroke(listOf(ProMaskPoint(.25f, .5f)), .04f, 0))),
                attachment = ProPaintedMaskAttachment(1f, ProMaskArtboardPose.photo(other).copy(x = .625f),
                    linkedPhoto = ProMaskArtboardPose.photo(other)))
            val painted = mixed.copy(layers = listOf(photo, other.copy(paintedMask = linkedPaint)))
            assertTrue(ProMath.valid(painted))
            assertTrue(ProMath.valid(painted.copy(canvasSize = targetSize)))
            assertFalse(ProCanvasExtent.supportsLayers(painted, allowProjectedFeatherEnlargement = true))
            assertTrue(ProImageSize.resize(painted, targetSize, exportBudget) is ProCanvasExtentChange.Declined)
            assertEnlargement(painted.copy(layers = listOf(photo,
                other.copy(paintedMask = linkedPaint.copy(attachment = null)))))
            val compound = requireNotNull(ProCompoundMask.attach(ProCompoundSelection(listOf(
                ProSelectionOperation(ProSelectionCombine.REPLACE,
                    ProSelectionShape.Rectangle(.25, .25, .75, .75)))), other, artboard.width, artboard.height))
            val combined = mixed.copy(layers = listOf(photo, other.copy(compoundMask = compound)))
            assertTrue(ProMath.valid(combined))
            assertTrue(ProMath.valid(combined.copy(canvasSize = targetSize)))
            assertTrue(ProCanvasExtent.supportsLayers(combined, allowProjectedFeatherEnlargement = true))
            assertTrue(ProImageSize.resize(combined, targetSize, exportBudget) is ProCanvasExtentChange.Declined)
            val affine = root.copy(layers = listOf(photo.copy(mask = mask.copy(feather = .05f),
                advancedPrecision = ProPrecisionTransform(skewX = .125))))
            assertTrue(ProMath.valid(affine))
            // This formerly refused affine Feather case now uses the existing native
            // renderer through Image Size, while Canvas extent remains outside its scope.
            assertTrue(ProCanvasExtent.supportsLayers(affine, allowProjectedFeatherEnlargement = true))
            assertFalse(ProCanvasExtent.supportsLayers(affine))
            assertEquals(ProCanvasExtentChange.Changed(affine.copy(canvasSize = targetSize)),
                ProImageSize.resize(affine, targetSize, exportBudget))
            assertTrue(ProMath.valid(expected))
            assertTrue(ProImageSize.downsample(expected, artboard, exportBudget) is ProCanvasExtentChange.Declined)
            assertTrue(ProImageSize.resize(expected, artboard, exportBudget) is ProCanvasExtentChange.Declined)
            assertEquals(ProCanvasExtentChange.Declined("These dimensions exceed the full-size export limit on this device."),
                ProImageSize.resize(initial, targetSize, targetSize.pixelCount - 1))
            assertEquals(ProCanvasExtentChange.Declined("These dimensions exceed the full-size export limit on this device."),
                ProImageSize.resize(initial, targetSize, 0))
            assertEquals(ProCanvasExtentChange.Declined("These dimensions exceed the full-size export limit on this device."),
                ProImageSize.resize(initial, ProPixelSize(4097, 4097), 24_000_000L))

            if (hasGroup) {
                // Each live Isolated ancestor adds a full surface beside photo isolation
                // and the padded Feather tile. T(N)=ceil(67N/80)-floor(13N/80)+4.
                // Direct bytes=8N²+4T(N)²; nested bytes=12N²+4T(N)². Allocate neither limit.
                fun scratchBytes(edge: Int): Long {
                    if (!soft) return (if (nested) 8L else 4L) * edge * edge
                    val tile = kotlin.math.ceil(67.0 * edge / 80).toLong() -
                        kotlin.math.floor(13.0 * edge / 80).toLong() + 4
                    return (if (nested) 12L else 8L) * edge * edge + 4L * tile * tile
                }
                val fits = if (!soft) {
                    if (nested) ProPixelSize(2048, 2048) else ProPixelSize(2896, 2896)
                } else if (nested) ProPixelSize(1557, 1557) else ProPixelSize(1847, 1847)
                val exceeds = ProPixelSize(fits.width + 1, fits.height + 1)
                if (!soft) {
                    assertEquals(if (nested) 33_554_432L else 33_547_264L, scratchBytes(fits.width))
                    assertEquals(if (nested) 33_587_208L else 33_570_436L, scratchBytes(exceeds.width))
                } else if (nested) {
                    assertEquals(33_543_088L, scratchBytes(fits.width))
                    assertEquals(33_588_912L, scratchBytes(exceeds.width))
                } else {
                    assertEquals(33_551_276L, scratchBytes(fits.width))
                    assertEquals(33_590_848L, scratchBytes(exceeds.width))
                }
                val cap = 32L * 1024 * 1024
                assertTrue(scratchBytes(fits.width) <= cap && scratchBytes(exceeds.width) > cap)
                assertTrue(ProMath.valid(initial.copy(canvasSize = fits)))
                assertTrue(ProMath.valid(initial.copy(canvasSize = exceeds)))
                assertTrue(ProRaster.supportsGroupComposition(initial, fits))
                assertFalse(ProRaster.supportsGroupComposition(initial, exceeds))
                val admitted = ProImageSize.resize(initial, fits, 24_000_000L)
                assertTrue(admitted is ProCanvasExtentChange.Changed)
                assertEquals(initial.copy(canvasSize = fits),
                    (admitted as ProCanvasExtentChange.Changed).document)
                assertEquals(ProCanvasExtentChange.Declined("These dimensions exceed the group rendering budget."),
                    ProImageSize.resize(initial, exceeds, 24_000_000L))
            }

            fun assertCanonical(document: ProDocument, version: Int): String {
                val encoded = ProStore.encode(document)
                assertEquals(version, JSONObject(encoded).getInt("version"))
                val decoded = requireNotNull(ProStore.decode(encoded))
                assertEquals(document, decoded)
                assertEquals(encoded, ProStore.encode(decoded))
                return encoded
            }
            fun assertNative(document: ProDocument) {
                val extendedFreehand = groupedFreehandCase && (soft || parentMasked)
                val version = if (extendedFreehand) 140 else if (!soft) 107
                    else if (nested) 123 else if (!hasGroup) 109
                    else if (kind == ProSelectionKind.ELLIPSE) 121 else 115
                val encoded = assertCanonical(document, version)
                if (extendedFreehand) {
                    for (oldVersion in 1..139) {
                        assertNull("Grouped Freehand must not enter old Pro wire " + oldVersion,
                            ProStore.decode(JSONObject(encoded).put("version", oldVersion).toString()))
                    }
                } else {
                    val refusedVersion = if (!soft) 106 else if (nested) 122 else if (!hasGroup) 108
                        else if (kind == ProSelectionKind.ELLIPSE) 115 else 114
                    assertNull(ProStore.decode(JSONObject(encoded).put("version", refusedVersion).toString()))
                }
            }
            assertNative(initial)
            if (groupedFreehandCase) {
                fun withoutParentMasks(nodes: List<ProLayerNode>): List<ProLayerNode> = nodes.map { node ->
                    when (node) {
                        is ProLayerNode.Layer -> node
                        is ProLayerNode.Group -> node.copy(mask = null, children = withoutParentMasks(node.children))
                    }
                }
                val hardPhoto = photo.copy(mask = mask.copy(feather = 0f))
                val legacyRoot = root.copy(layers = listOf(hardPhoto))
                val legacyDirect = legacyRoot.copy(layerTree = ProLayerTree(listOf(directGroup)))
                val legacyNested = legacyRoot.copy(layerTree = ProLayerTree(listOf(outer)))
                for (legacy in listOf(legacyRoot, legacyDirect, legacyNested)) {
                    val encoded = assertCanonical(legacy, 107)
                    assertNull(ProStore.decode(JSONObject(encoded).put("version", 140).toString()))
                    val resizedLegacy = assertCanonical(legacy.copy(canvasSize = targetSize), 107)
                    assertEquals(JSONObject(encoded).put("canvasSize",
                        JSONObject().put("width", 128).put("height", 128)).toString(), resizedLegacy)
                }
                val rootSoft = root.copy(layers = listOf(photo.copy(mask = mask.copy(feather = .05f))))
                val rootSoftWire = assertCanonical(rootSoft, 109)
                assertNull(ProStore.decode(JSONObject(rootSoftWire).put("version", 140).toString()))
                val unmaskedHard = initial.copy(layers = listOfNotNull(hardPhoto, green),
                    layerTree = ProLayerTree(withoutParentMasks(roots.roots)))
                val noFeature = listOf(root, unmaskedHard,
                    initial.copy(layers = listOfNotNull(photo.copy(mask = rectangle), green)),
                    initial.copy(layers = listOfNotNull(photo.copy(advancedPrecision = null), green)))
                for (document in noFeature) {
                    assertTrue(ProMath.valid(document))
                    val wire = ProStore.encode(document)
                    assertNotEquals(140, JSONObject(wire).getInt("version"))
                    assertEquals(document, ProStore.decode(wire))
                    assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
                    assertNull("Version 140 requires its grouped perspective Freehand discriminator",
                        ProStore.decode(JSONObject(wire).put("version", 140).toString()))
                }
            }
            if (groupedFreehandCase) {
                // Hard Freehand keeps its existing valid native forms, while Image Size
                // still refuses a third Isolated owner or any Pass Through ancestor.
                for (graph in listOf(directGroup.copy(compositing = ProGroupCompositing.PASS_THROUGH), third)) {
                    val unsupported = root.copy(layerTree = ProLayerTree(listOf(graph)))
                    assertEquals(!soft, ProMath.valid(unsupported))
                    assertEquals(!soft, ProLayerPrecision.supportsPerspective(unsupported, photo))
                    assertFalse(ProLayerPrecision.canFeatherMask(unsupported, photo))
                    assertFalse(ProLayerPrecision.canEditGroupMask(unsupported, graph))
                    assertTrue(ProImageSize.resize(unsupported, targetSize, exportBudget) is ProCanvasExtentChange.Declined)
                }
                // Native eligibility still requires the original affine anchor and an
                // authored contour contained by the photo; grouping cannot make these valid.
                for (invalidMask in listOf(mask.copy(anchor = null),
                    mask.copy(points = freehandPoints.dropLast(1) + BrushPoint(.9f, .5f)))) {
                    val invalidPhoto = photo.copy(mask = invalidMask)
                    val invalid = initial.copy(layers = listOfNotNull(invalidPhoto, green))
                    assertFalse(ProLayerPrecision.supportsPerspective(invalid, invalidPhoto))
                    assertFalse(ProMath.valid(invalid))
                    assertTrue(ProImageSize.resize(invalid, targetSize, exportBudget) is ProCanvasExtentChange.Declined)
                }
            }
            val neutral = requireNotNull(ProImageGeometry.reset(initial))
            val seedName = "${work.name} seed"
            assertTrue(work.name.length <= 28 && seedName.length <= 28)
            assertTrue(ProStore.save(work.context, seedName, initial, neutral))
            val originalNamed = requireNotNull(ProStore.loadNamed(work.context, seedName))
            option("Open project…")
            tapText(seedName, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == initial && work.session.value.saveTarget.savedRef == originalNamed.project
            }
            waitForEditableCanvas()

            // Make a real, nonempty history prefix, then restore the exact photo and mask.
            val setup = snapshot(work)
            for (visible in listOf(false, true)) {
                rule.openProTool("Layers")
                tag(if (group == null) "pro-layer-0" else "pro-group-" + group.id)
                val prior = snapshot(work)
                tag(if (group == null) "pro-layer-visibility-0" else "pro-group-visibility")
                val edited = if (group == null) initial.copy(layers = listOf(photo.copy(visible = visible)))
                    else initial.copy(layerTree = ProLayerTree(listOf(group.copy(visible = visible))))
                rule.waitUntil(15_000) {
                    val history = work.session.value.history
                    work.document.value == edited &&
                        history.undo.size == prior.session.history.undo.size + 1 &&
                        history.undo.lastOrNull()?.document == prior.document &&
                        history.undo.dropLast(1) == prior.session.history.undo && history.redo.isEmpty()
                }
            }
            val prepared = snapshot(work)
            assertEquals(initial, prepared.document)
            assertEquals(setup.session.history.undo.size + 2, prepared.session.history.undo.size)
            assertEquals(setup.session.history.undo, prepared.session.history.undo.dropLast(2))
            assertEquals(setup.session.contentRevision + 2, prepared.session.contentRevision)
            assertEquals(setup.session.sourceRevision, prepared.session.sourceRevision)
            assertEquals(setup.session.saveTarget, prepared.session.saveTarget)

            fun decodedSamples(document: ProDocument): Map<String, ProPixelSize> {
                val size = requireNotNull(document.canvasSize)
                val sources = initial.layers.associateBy { requireNotNull(it.layerId) }
                val observed = mutableMapOf<String, ProPixelSize>()
                ProRaster.renderWithLoader(document, size.width, size.height, preview = false) { layer, edge, pixels ->
                    val sourceLayer = sources.getValue(requireNotNull(layer.layerId))
                    assertEquals(sourceLayer.uri, layer.uri)
                    assertEquals(sourceLayer.originalIdentity, layer.originalIdentity)
                    val source = ProMaskSource.open(work.context, Uri.parse(layer.uri), edge, pixels, layer.originalIdentity)
                    assertEquals(sourceLayer.originalIdentity, source.source)
                    source.bitmap.also {
                        assertNull(observed.put(requireNotNull(layer.layerId), ProPixelSize(it.width, it.height)))
                    }
                }.recycle()
                return observed
            }
            // Independently bound the target homography [80,-8,28;16,56,28;.25,-.125,.9375].
            // Its minimum divisor is .8125. Derivative numerator maxima are 68,4,8,72,
            // giving ceil(sqrt(80*76)/.8125²)=119; the initial bound is below the 96 minimum.
            val initialSamples = mutableMapOf(requireNotNull(photo.layerId) to ProPixelSize(96, 96))
            green?.let { initialSamples[requireNotNull(it.layerId)] = greenSize }
            assertEquals(initialSamples, decodedSamples(initial))
            val initialPixels = exportPng(work, owned, chooseFormat = true, expectedSize = artboard)
            rule.openProTool("Canvas")
            if (soft) rule.onNodeWithTag("pro-layered-canvas-size").assertDoesNotExist()
            rule.onNodeWithTag("pro-image-size").performScrollTo().assertIsDisplayed().assertIsEnabled()
            val before = snapshot(work)
            assertTrue(before.session.history.undo.isNotEmpty())
            fun assertDraftKeptWork() {
                val cancelled = snapshot(work)
                assertEquals(before.document, cancelled.document)
                assertEquals(before.session.history, cancelled.session.history)
                assertEquals(before.session.contentRevision, cancelled.session.contentRevision)
                assertEquals(before.session.sourceRevision, cancelled.session.sourceRevision)
                assertEquals(before.session.saveTarget, cancelled.session.saveTarget)
            }
            tag("pro-image-size")
            val width = rule.onNodeWithTag("pro-image-size-width")
            val height = rule.onNodeWithTag("pro-image-size-height")
            width.performTextReplacement("128")
            height.performTextReplacement("96")
            tapText("Apply image size")
            waitText("Keep the current width-to-height ratio.")
            assertDraftKeptWork()
            tapText("Cancel")
            assertDraftKeptWork()
            tag("pro-image-size")
            width.performTextReplacement("128")
            height.performTextReplacement("128")
            tapText("Cancel")
            assertDraftKeptWork()

            tag("pro-image-size")
            width.performTextReplacement("128")
            height.performTextReplacement("128")
            tapText("Apply image size")
            rule.waitUntil(15_000) {
                val history = work.session.value.history
                work.document.value == expected &&
                    history.undo.size == before.session.history.undo.size + 1 &&
                    history.undo.lastOrNull()?.document == initial &&
                    history.undo.dropLast(1) == before.session.history.undo && history.redo.isEmpty()
            }
            val resized = snapshot(work)
            assertEquals(expected, resized.document)
            assertSame(before.document.layers, resized.document.layers)
            assertSame(before.document.layerTree, resized.document.layerTree)
            assertEquals(before.session.contentRevision + 1, resized.session.contentRevision)
            assertEquals(before.session.sourceRevision, resized.session.sourceRevision)
            assertEquals(before.session.saveTarget, resized.session.saveTarget)
            assertEquals(initial.sourceCanvasSetup, resized.document.sourceCanvasSetup)
            assertEquals(roots.paintOrder, resized.document.layerTree!!.paintOrder)
            val resizedPhoto = resized.document.layers.single { it.layerId == photo.layerId }
            assertEquals(photo.layerId, resizedPhoto.layerId)
            assertEquals(photo.sourcePlacement, resizedPhoto.sourcePlacement)
            assertEquals(photo.sourceSize, resizedPhoto.sourceSize)
            assertEquals(photo.uri, resizedPhoto.uri)
            assertEquals(photo.originalIdentity, resizedPhoto.originalIdentity)
            assertEquals(pose, resizedPhoto.advancedPrecision)
            assertEquals(mask, resizedPhoto.mask)
            assertEquals(mask.anchor, resizedPhoto.mask!!.anchor)
            assertEquals(feather, resizedPhoto.mask!!.feather, 0f)
            assertEquals(initial.layers, resized.document.layers)
            assertEquals(initial.layers.map { it.layerId }, resized.document.layers.map { it.layerId })
            assertEquals(initial.layers.map { it.sourcePlacement }, resized.document.layers.map { it.sourcePlacement })
            green?.let {
                assertEquals(it, resized.document.layers.single { current -> current.layerId == it.layerId })
                assertEquals(group, resized.document.layerTree!!.roots.single())
            }
            assertEquals(listOfNotNull(outerMask, innerMask), resized.document.layerTree!!.groupMasks)
            for (beforeMask in before.document.layerTree!!.groupMasks) {
                val afterMask = resized.document.layerTree!!.groupMasks.single { it.id == beforeMask.id }
                assertSame(beforeMask, afterMask)
                assertSame(beforeMask.placement, afterMask.placement)
                assertEquals(beforeMask.groupId, afterMask.groupId)
                assertEquals(artboard, afterMask.artboard)
                assertNull(afterMask.placement.canvasExtent)
            }
            innerGroup?.let {
                assertEquals(it, resized.document.layerTree!!.node(it.id))
                assertEquals(listOf(leaf), it.children)
                assertEquals(listOf(it.id, requireNotNull(green?.layerId)),
                    requireNotNull(group).children.map { child -> child.id })
            }
            val targetSamples = initialSamples + (requireNotNull(photo.layerId) to ProPixelSize(119, 119))
            assertEquals(targetSamples, decodedSamples(resized.document))
            assertNative(resized.document)

            val pixels = exportPng(work, owned, chooseFormat = false, expectedSize = targetSize)
            fun reference(points: List<Pair<Int, Int>>, radius: Float = 6.4f, projected: Boolean = true): List<Double> {
                if (projected) return perspectiveFeatherReference(points, ellipse = kind == ProSelectionKind.ELLIPSE,
                    radius = radius, freehand = kind == ProSelectionKind.LASSO)
                require(groupedFreehandCase)
                // Identity after Advanced Transform Reset: authored pixels are unchanged.
                // This literal path is independent of Pro's contour and anchor transforms.
                val flat = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
                return try {
                    val path = Path().apply {
                        moveTo(40f, 40f); lineTo(88f, 40f); lineTo(88f, 88f)
                        lineTo(64f, 72f); lineTo(40f, 88f); close()
                    }
                    Canvas(flat).drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.WHITE
                        maskFilter = BlurMaskFilter(radius, BlurMaskFilter.Blur.NORMAL)
                    })
                    points.map { (x, y) -> Color.alpha(flat.getPixel(x, y)).toDouble() }
                } finally { flat.recycle() }
            }
            fun outputAlpha(coverage: Double): Double {
                val alpha = if (inverted) 255.0 - coverage else coverage
                return if (nested) {
                    val innerAlpha = (alpha * 223 / 255.0).roundToInt()
                    ((innerAlpha * 223 + 127) / 255).toDouble()
                } else alpha * opacity / 255.0
            }
            fun authoredPoint(x: Int, y: Int, projected: Boolean = true): Pair<Double, Double> {
                val dx = x + .5 - 64.0
                val dy = y + .5 - 64.0
                val divisor = if (projected) 1.0 - (.25 * dx - .125 * dy) / 64.0 else 1.0
                assertTrue(divisor >= .25)
                return (64.0 + dx / divisor) to (64.0 + dy / divisor)
            }
            fun insideFreehand(x: Double, y: Double): Boolean =
                x > 40.0 && x < 88.0 && y > 40.0 && y < 72.0 + kotlin.math.abs(x - 64.0) * 2.0 / 3.0
            fun literalPhotoPixel(x: Int, y: Int, projected: Boolean = true): Int {
                val (sx, sy) = authoredPoint(x, y, projected)
                if (sx <= 32.0 || sx >= 96.0 || sy <= 32.0 || sy >= 96.0 ||
                    insideFreehand(sx, sy) == inverted) return Color.TRANSPARENT
                return if (sx < 64.0) Color.RED else Color.BLUE
            }
            fun hardExpectedPixel(x: Int, y: Int, projected: Boolean = true, parents: Boolean = true): Int {
                require(!soft && groupedFreehandCase)
                var photoPixel = literalPhotoPixel(x, y, projected)
                val innerCovered = x + .5 >= 48 && x + .5 < 96 && y + .5 < 100
                if (nested && parentMasked && parents && !innerCovered) photoPixel = Color.TRANSPARENT
                val greenCovered = x + .5 >= 56 && x + .5 < 72 && y + .5 >= 64 && y + .5 < 112
                val color = if (greenCovered) Color.GREEN else photoPixel
                if (color == Color.TRANSPARENT) return color
                if (parentMasked && parents && (if (nested) y + .5 < 48 || y + .5 >= 108 else !innerCovered)) {
                    return Color.TRANSPARENT
                }
                val alpha = if (nested) {
                    if (greenCovered) 223 else 195
                } else 191
                return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
            }
            fun hardContourDistance(x: Double, y: Double): Double {
                val vertices = listOf(40.0 to 40.0, 88.0 to 40.0, 88.0 to 88.0,
                    64.0 to 72.0, 40.0 to 88.0)
                return vertices.indices.minOf { index ->
                    val (ax, ay) = vertices[index]
                    val (bx, by) = vertices[(index + 1) % vertices.size]
                    val dx = bx - ax
                    val dy = by - ay
                    val t = (((x - ax) * dx + (y - ay) * dy) / (dx * dx + dy * dy)).coerceIn(0.0, 1.0)
                    kotlin.math.hypot(x - ax - t * dx, y - ay - t * dy)
                }
            }
            fun assertHardPixels(actual: IntArray, projected: Boolean = true) {
                // Literal H inverse, V boundary and parent apertures: no Pro projection helper.
                // These color/contour probes avoid both the green sibling and clipping edges.
                val red = if (inverted) 50 to 90 else 50 to 58
                val blue = if (inverted) (if (projected) 88 else 90) to 64 else 78 to 54
                val witnesses = listOf(red, blue, 74 to 84, 86 to 50, 62 to 58,
                    64 to 64, 64 to 80, 64 to 99, 64 to 105, 64 to 110, 93 to 55, 0 to 0)
                for (point in listOf(red, blue, 74 to 84, 86 to 50)) {
                    val (sx, sy) = authoredPoint(point.first, point.second, projected)
                    assertTrue(sx in 34.0..94.0 && sy in 34.0..94.0)
                    assertTrue("Hard coverage witness must avoid contour-edge antialiasing",
                        hardContourDistance(sx, sy) > 1.0)
                }
                assertEquals(Color.RED, literalPhotoPixel(red.first, red.second, projected))
                assertEquals(Color.BLUE, literalPhotoPixel(blue.first, blue.second, projected))
                assertEquals(Color.argb(opacity, 255, 0, 0), hardExpectedPixel(red.first, red.second, projected))
                assertEquals(Color.argb(opacity, 0, 0, 255), hardExpectedPixel(blue.first, blue.second, projected))
                val (concaveX, concaveY) = authoredPoint(74, 84, projected)
                assertTrue(concaveX in 40.0..88.0 && concaveY in 40.0..88.0)
                assertFalse(insideFreehand(concaveX, concaveY))
                assertEquals(if (inverted) Color.argb(opacity, 0, 0, 255) else Color.TRANSPARENT,
                    hardExpectedPixel(74, 84, projected))
                for ((x, y) in witnesses) assertEquals("Hard Freehand pixel " + x + "," + y,
                    hardExpectedPixel(x, y, projected), actual[y * 128 + x])
                val overlapY = if (inverted) 80 else 64
                assertNotEquals(Color.TRANSPARENT, literalPhotoPixel(64, overlapY, projected))
                val greenOpacity = if (nested) 223 else 191
                // Compose overlapping children before their shared parent opacity.
                assertEquals(Color.argb(greenOpacity, 0, 255, 0), actual[overlapY * 128 + 64])
                if (nested) {
                    assertEquals(195, (223 * 223 + 127) / 255)
                    assertEquals(247, 223 + (195 * (255 - 223) + 127) / 255)
                    assertEquals(Color.argb(223, 0, 255, 0), actual[105 * 128 + 64])
                    assertEquals(if (parentMasked) Color.TRANSPARENT else Color.argb(223, 0, 255, 0),
                        actual[110 * 128 + 64])
                } else {
                    assertEquals(Color.argb(191, 0, 255, 0), actual[99 * 128 + 64])
                    assertEquals(Color.TRANSPARENT, actual[105 * 128 + 64])
                }
                if (parentMasked) {
                    val excluded = if (inverted) listOf(44 to 90, (if (projected) 88 else 90) to 44)
                        else listOf(44 to 58, 58 to 44)
                    for ((index, point) in excluded.withIndex()) {
                        if (index == 1 && !nested) continue
                        assertNotEquals(Color.TRANSPARENT, literalPhotoPixel(point.first, point.second, projected))
                        assertTrue(Color.alpha(hardExpectedPixel(point.first, point.second, projected, parents = false)) > 0)
                        assertEquals(Color.TRANSPARENT, hardExpectedPixel(point.first, point.second, projected))
                        assertEquals(Color.TRANSPARENT, actual[point.second * 128 + point.first])
                    }
                }
            }
            if (soft) {
                if (groupedFreehandCase && inverted) {
                    // The partial Conceal witness stays inside the photo and both parent
                    // apertures, under the green sibling, and below the literal Freehand V.
                    val (sx, sy) = authoredPoint(64, 80)
                    assertEquals(64.48530805687204, sx, 0.000001)
                    assertEquals(80.01516587677725, sy, 0.000001)
                    assertTrue(sx in 32.0..96.0 && sy in 32.0..96.0)
                    assertFalse(insideFreehand(sx, sy))
                    assertTrue(64.5 in 56.0..72.0 && 80.5 in 64.0..112.0)
                    assertTrue(64.5 in 40.0..96.0 && 80.5 in 40.0..100.0)
                    val inverse = 255.0 - reference(listOf(64 to 80)).single()
                    assertTrue(inverse in 128.0..254.0)
                }
                // Keep the original (34,64) oracle for every old variant. A parent mask
                // excludes that point, so new masked owners use covered (40,64) instead.
                val witnesses = listOf((if (parentMasked) 40 else 34) to 64, 88 to 64)
                val coverage = reference(witnesses)
                val unchangedRadius = reference(witnesses, radius = 3.2f)
                for ((index, point) in witnesses.withIndex()) {
                    // The left authored point is (37.571,64.448), or (42.495,64.458)
                    // for a masked owner; the right is (91.064,64.552). Both stay inside
                    // the photo's 32..96 aperture, admitted by ancestors and outside green.
                    assertTrue("Output alpha must distinguish doubled Feather from an unchanged 3.2px radius",
                        kotlin.math.abs(outputAlpha(coverage[index]) - outputAlpha(unchangedRadius[index])) > 14.0)
                    val pixel = pixels[point.second * targetSize.width + point.first]
                    assertTrue(Color.alpha(pixel) in 12..230)
                    assertEquals(outputAlpha(coverage[index]), Color.alpha(pixel).toDouble(), 7.0)
                    if (index == 0) assertTrue(Color.red(pixel) >= 247)
                    else assertTrue(Color.blue(pixel) >= 247)
                }
                if (kind != ProSelectionKind.RECTANGLE) {
                    val point = if (kind == ProSelectionKind.ELLIPSE) 44 to 44
                        else if (groupedFreehandCase) 74 to 84 else 68 to 80
                    // (44,44) maps to (45.2154,45.2154), outside the circle (r²=1.2252).
                    // (68,80) maps to (68.4350,80.2618), 5.3051px below the polygon's V.
                    // New Group Freehand uses (74,84), outside green x=56..72. It maps to
                    // (74.5103,84.5200), 5.5132px below the V and inside both parent apertures.
                    val shaped = reference(listOf(point)).single()
                    val rectangleAlpha = perspectiveFeatherReference(listOf(point)).single()
                    assertTrue("Contour witness must differ from its Rectangle bounds after Group opacity",
                        kotlin.math.abs(outputAlpha(shaped) - outputAlpha(rectangleAlpha)) > 14.0)
                    assertEquals(outputAlpha(shaped),
                        Color.alpha(pixels[point.second * targetSize.width + point.first]).toDouble(), 7.0)
                }
                // Green starts at y=64, and the Freehand V approaches the center.
                // (62,58) stays deep inside those masks; retain the old root Rectangle
                // (62,64) witness, also deep inside the root Ellipse.
                val redY = if (hasGroup || kind == ProSelectionKind.LASSO) 58 else 64
                assertEquals(if (inverted) Color.TRANSPARENT else Color.argb(opacity, 255, 0, 0),
                    pixels[redY * 128 + 62])
                if (grouped) {
                    // Compose children first, then opacity .75: 191, not the 239 produced
                    // by giving two overlapping opaque children separate .75 opacity.
                    assertEquals(Color.argb(191, 0, 255, 0), pixels[64 * 128 + 64])
                    if (inverted) {
                        // (64,94) maps to (64.4728,92.8384): the photo still contributes
                        // inverse coverage under green, so this overlap also checks opacity once.
                        val overlapY = if (groupedFreehandCase) 80 else 94
                        val inversePhoto = 255.0 - reference(listOf(64 to overlapY)).single()
                        assertTrue(inversePhoto in 128.0..254.0)
                        assertEquals(Color.argb(191, 0, 255, 0), pixels[overlapY * 128 + 64])
                    }
                    // (64,105) maps to photo y=102.458, beyond its aperture. Green owns
                    // x=56..72,y=64..112 and must survive the sibling photo's mask.
                    assertEquals(Color.argb(191, 0, 255, 0), pixels[105 * 128 + 64])
                }
                if (owner != null) {
                    val greenOpacity = if (nested) 223 else 191
                    assertEquals(Color.argb(greenOpacity, 0, 255, 0), pixels[64 * 128 + 64])
                    if (inverted) {
                        val overlapY = if (groupedFreehandCase) 80 else 94
                        val inversePhoto = 255.0 - reference(listOf(64 to overlapY)).single()
                        assertTrue(inversePhoto in 128.0..254.0)
                        assertEquals(Color.argb(greenOpacity, 0, 255, 0), pixels[overlapY * 128 + 64])
                    }
                    if (nested) {
                        assertEquals(223, (.875f * 255).roundToInt())
                        assertEquals(195, (223 * 223 + 127) / 255)
                        // Giving the photo and green their own outer opacity would yield
                        // 223 + round(195*32/255)=247 in the Reveal overlap, not 223.
                        assertEquals(247, 223 + (195 * (255 - 223) + 127) / 255)
                        // Green is outside the inner Group: (64,105) is beyond both the
                        // photo aperture and inner y=100 edge, but inside outer y=108.
                        assertEquals(Color.argb(223, 0, 255, 0), pixels[105 * 128 + 64])
                        assertEquals(if (parentMasked) Color.TRANSPARENT else Color.argb(223, 0, 255, 0),
                            pixels[110 * 128 + 64])
                    } else {
                        // (64,99) maps to photo y=97.259, beyond its 96px edge, while
                        // green still lies inside the direct parent mask's y=100 aperture.
                        assertEquals(Color.argb(191, 0, 255, 0), pixels[99 * 128 + 64])
                        assertEquals(Color.TRANSPARENT, pixels[105 * 128 + 64])
                    }
                    if (parentMasked) {
                        val excluded = if (nested) listOf(34 to 64, 64 to 36) else listOf(34 to 64)
                        val withoutParents = reference(excluded)
                        for ((index, point) in excluded.withIndex()) {
                            // Independently invert the literal photo homography. Both points
                            // belong to the photo: (37.571,64.448) and (64.529,34.879).
                            val dx = point.first + .5 - 64
                            val dy = point.second + .5 - 64
                            val divisor = 1.0 - (.25 * dx - .125 * dy) / 64
                            assertTrue(64 + dx / divisor in 32.0..96.0)
                            assertTrue(64 + dy / divisor in 32.0..96.0)
                            assertTrue("An ancestor aperture must remove a visible photo contribution",
                                outputAlpha(withoutParents[index]) > 7.0)
                            // (34,64) is outside inner x=40 but inside the outer aperture.
                            // (64,36) is inside the inner aperture but outside outer y=40.
                            assertEquals(Color.TRANSPARENT, pixels[point.second * 128 + point.first])
                        }
                    }
                }
                // (93,55) maps to x=97.98, outside the photo and the green sibling.
                assertEquals(Color.TRANSPARENT, pixels[55 * 128 + 93])
                assertEquals(Color.TRANSPARENT, pixels[0])
    
            } else {
                assertHardPixels(pixels)
            }

            history("Undo")
            rule.waitUntil(15_000) {
                work.document.value == initial &&
                    work.session.value.history.undo == before.session.history.undo &&
                    work.session.value.history.redo.singleOrNull()?.document == expected &&
                    work.session.value.contentRevision == resized.session.contentRevision + 1
            }
            assertEquals(before.session.sourceRevision, snapshot(work).session.sourceRevision)
            assertArrayEquals(initialPixels, exportPng(work, owned, chooseFormat = false, expectedSize = artboard))
            history("Redo")
            rule.waitUntil(15_000) {
                work.document.value == expected &&
                    work.session.value.history.undo == resized.session.history.undo &&
                    work.session.value.history.redo.isEmpty() &&
                    work.session.value.contentRevision == resized.session.contentRevision + 2
            }
            assertEquals(before.session.sourceRevision, snapshot(work).session.sourceRevision)
            assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = false, expectedSize = targetSize))

            option("Save project as…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(work.name, saved.project.name)
            assertEquals(expected, saved.content.document)
            assertEquals(neutral, saved.content.resetDocument)
            assertEquals(originalNamed, ProStore.loadNamed(work.context, seedName))
            assertNative(saved.content.document)
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == expected && work.session.value.saveTarget.savedRef == saved.project
            }
            assertEquals(work.name, snapshot(work).session.saveTarget.savedRef!!.name)
            assertEquals(roots, snapshot(work).document.layerTree)
            assertEquals(initial.layers, snapshot(work).document.layers)
            assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = true, expectedSize = targetSize))

            if (grouped && groupedFreehandCase && soft && !inverted) {
                // Exercise the newly admitted authoring route only in direct Freehand Reveal.
                // Move away from .05 before returning so both slider actions must change history.
                waitForEditableCanvas()
                rule.openProTool("Layers")
                tag("pro-layer-0")
                rule.openProTool("Mask")
                val beforeFeather = snapshot(work)
                val hardPhoto = photo.copy(mask = mask.copy(feather = 0f))
                val hard = expected.copy(layers = listOfNotNull(hardPhoto, green))
                rule.onNodeWithContentDescription("Adjust Feather").performScrollTo().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(0f)) }
                rule.waitUntil(15_000) {
                    val history = work.session.value.history
                    work.document.value == hard && history.undo.size == beforeFeather.session.history.undo.size + 1 &&
                        history.undo.dropLast(1) == beforeFeather.session.history.undo &&
                        history.undo.lastOrNull()?.document == expected && history.redo.isEmpty()
                }
                val hardSnapshot = snapshot(work)
                assertEquals(beforeFeather.session.contentRevision + 1, hardSnapshot.session.contentRevision)
                assertEquals(beforeFeather.session.sourceRevision, hardSnapshot.session.sourceRevision)
                assertEquals(beforeFeather.session.saveTarget, hardSnapshot.session.saveTarget)
                assertEquals(roots, hardSnapshot.document.layerTree)
                assertEquals(mask.anchor, hardSnapshot.document.layers.first().mask!!.anchor)
                assertEquals(photo.sourcePlacement, hardSnapshot.document.layers.first().sourcePlacement)
                assertEquals(photo.originalIdentity, hardSnapshot.document.layers.first().originalIdentity)
                assertEquals(green, hardSnapshot.document.layers.last())
                val hardWire = assertCanonical(hard, 107)
                assertNull(ProStore.decode(JSONObject(hardWire).put("version", 140).toString()))
                val hardPixels = exportPng(work, owned, chooseFormat = false, expectedSize = targetSize)
                assertEquals(Color.argb(191, 255, 0, 0), hardPixels[58 * 128 + 50])
                assertEquals(Color.argb(191, 0, 0, 255), hardPixels[54 * 128 + 78])
                assertEquals(Color.TRANSPARENT, hardPixels[84 * 128 + 74])
                assertEquals(Color.argb(191, 0, 255, 0), hardPixels[64 * 128 + 64])
                rule.openProTool("Mask")
                rule.onNodeWithContentDescription("Adjust Feather").performScrollTo().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.05f)) }
                rule.waitUntil(15_000) {
                    val history = work.session.value.history
                    work.document.value == expected && history.undo.size == hardSnapshot.session.history.undo.size + 1 &&
                        history.undo.dropLast(1) == hardSnapshot.session.history.undo &&
                        history.undo.lastOrNull()?.document == hard && history.redo.isEmpty()
                }
                val restored = snapshot(work)
                assertEquals(beforeFeather.session.contentRevision + 2, restored.session.contentRevision)
                assertEquals(beforeFeather.session.sourceRevision, restored.session.sourceRevision)
                assertEquals(beforeFeather.session.saveTarget, restored.session.saveTarget)
                assertEquals(initial.layers, restored.document.layers)
                assertEquals(roots, restored.document.layerTree)
                assertNative(restored.document)
                assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = false, expectedSize = targetSize))
                history("Undo")
                rule.waitUntil(15_000) {
                    work.document.value == hard && work.session.value.history.undo == hardSnapshot.session.history.undo &&
                        work.session.value.history.redo.singleOrNull()?.document == expected
                }
                assertArrayEquals(hardPixels, exportPng(work, owned, chooseFormat = false, expectedSize = targetSize))
                history("Redo")
                rule.waitUntil(15_000) {
                    work.document.value == expected && work.session.value.history.undo == restored.session.history.undo &&
                        work.session.value.history.redo.isEmpty()
                }
                assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = false, expectedSize = targetSize))
                assertEquals(saved, ProStore.loadNamed(work.context, work.name))
            }

            if (groupedFreehandCase) {
                waitForEditableCanvas()
                rule.openProTool("Layers")
                tag("pro-layer-0")
                rule.openProTool("Transform")
                val beforeReset = snapshot(work)
                tag("pro-advanced-transform-open")
                tag("pro-advanced-transform-reset")
                rule.waitUntil(15_000) {
                    rule.onAllNodes(hasTestTag("pro-advanced-transform-apply") and isEnabled())
                        .fetchSemanticsNodes().size == 1
                }
                assertEquals(beforeReset.document, snapshot(work).document)
                assertEquals(beforeReset.session.history, snapshot(work).session.history)
                assertEquals(beforeReset.session.contentRevision, snapshot(work).session.contentRevision)
                assertEquals(beforeReset.session.sourceRevision, snapshot(work).session.sourceRevision)
                tag("pro-advanced-transform-apply")
                val reset = expected.copy(layers = expected.layers.map {
                    if (it.layerId == photo.layerId) it.copy(advancedPrecision = null) else it
                })
                rule.waitUntil(15_000) {
                    val history = work.session.value.history
                    work.document.value == reset && history.undo.size == beforeReset.session.history.undo.size + 1 &&
                        history.undo.dropLast(1) == beforeReset.session.history.undo &&
                        history.undo.lastOrNull()?.document == expected && history.redo.isEmpty()
                }
                val resetSnapshot = snapshot(work)
                val resetPhoto = resetSnapshot.document.layers.single { it.layerId == photo.layerId }
                assertNull(resetPhoto.advancedPrecision)
                assertEquals(mask, resetPhoto.mask)
                assertEquals(mask.anchor, resetPhoto.mask!!.anchor)
                assertNull(requireNotNull(resetPhoto.mask!!.anchor).precision)
                assertEquals(expected.layerTree, resetSnapshot.document.layerTree)
                assertEquals(photo.sourcePlacement, resetPhoto.sourcePlacement)
                assertEquals(photo.originalIdentity, resetPhoto.originalIdentity)
                assertEquals(beforeReset.session.contentRevision + 1, resetSnapshot.session.contentRevision)
                assertEquals(beforeReset.session.sourceRevision, resetSnapshot.session.sourceRevision)
                assertEquals(beforeReset.session.saveTarget, resetSnapshot.session.saveTarget)
                val resetWire = assertCanonical(reset, if (parentMasked) 104 else 49)
                assertNull(ProStore.decode(JSONObject(resetWire).put("version", 140).toString()))
                assertEquals(initialSamples, decodedSamples(reset))
                val resetPixels = exportPng(work, owned, chooseFormat = false, expectedSize = targetSize)
                if (soft) {
                    val resetWitnesses = listOf((if (parentMasked) 40 else 34) to 64, 88 to 64, 74 to 84)
                    val neutralCoverage = reference(resetWitnesses, projected = false)
                    val projectedCoverage = reference(resetWitnesses)
                    assertTrue("Reset must change a visible independently sampled mask contribution",
                        resetWitnesses.indices.any {
                            kotlin.math.abs(outputAlpha(neutralCoverage[it]) - outputAlpha(projectedCoverage[it])) > 14.0
                        })
                    for ((index, point) in resetWitnesses.withIndex()) {
                        val pixel = resetPixels[point.second * 128 + point.first]
                        assertTrue(Color.alpha(pixel) in 12..230)
                        assertEquals(outputAlpha(neutralCoverage[index]), Color.alpha(pixel).toDouble(), 7.0)
                        if (index == 0) assertTrue(Color.red(pixel) >= 247) else assertTrue(Color.blue(pixel) >= 247)
                    }
                    assertEquals(if (inverted) Color.TRANSPARENT else Color.argb(opacity, 255, 0, 0),
                        resetPixels[58 * 128 + 62])
                    val greenOpacity = if (nested) 223 else 191
                    assertEquals(Color.argb(greenOpacity, 0, 255, 0), resetPixels[64 * 128 + 64])
                    assertEquals(if (parentMasked && !nested) Color.TRANSPARENT else Color.argb(greenOpacity, 0, 255, 0),
                        resetPixels[105 * 128 + 64])
                    if (nested) assertEquals(if (parentMasked) Color.TRANSPARENT else Color.argb(223, 0, 255, 0),
                        resetPixels[110 * 128 + 64])
                    if (parentMasked) {
                        val excluded = if (nested) listOf(34 to 64, 64 to 36) else listOf(34 to 64)
                        val withoutParents = reference(excluded, projected = false)
                        for ((index, point) in excluded.withIndex()) {
                            assertTrue(outputAlpha(withoutParents[index]) > 7.0)
                            assertEquals(Color.TRANSPARENT, resetPixels[point.second * 128 + point.first])
                        }
                    }
                } else {
                    assertHardPixels(resetPixels, projected = false)
                    // H maps (86,50) to authored x=89.4024 outside the contour.
                    // Reset maps it to (86.5,50.5), at least 1.5px inside. Both are in the photo.
                    assertNotEquals(hardExpectedPixel(86, 50), hardExpectedPixel(86, 50, projected = false))
                }
                history("Undo")
                rule.waitUntil(15_000) {
                    work.document.value == expected &&
                        work.session.value.history.undo == beforeReset.session.history.undo &&
                        work.session.value.history.redo.singleOrNull()?.document == reset &&
                        work.session.value.contentRevision == resetSnapshot.session.contentRevision + 1
                }
                assertEquals(beforeReset.session.sourceRevision, snapshot(work).session.sourceRevision)
                assertEquals(beforeReset.session.saveTarget, snapshot(work).session.saveTarget)
                assertNative(snapshot(work).document)
                assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = false, expectedSize = targetSize))
                assertEquals(saved, ProStore.loadNamed(work.context, work.name))
            }
            assertEquals(originalNamed, ProStore.loadNamed(work.context, seedName))
            assertArrayEquals(originalBytes, bytes(work.photo))
            greenUri?.let { assertArrayEquals(requireNotNull(greenBytes), bytes(it)) }
        }

    @Test fun imageSizeEnlargesAnAffinePhotoWithIndependentSourceSamples() =
        verifyAffineImageSize()

    @Test fun imageSizeEnlargesAnAffinePhotoThroughFourIsolatedOwners() =
        verifyAffineImageSize(owner = AffineImageSizeOwner.FOUR_LEVELS)

    @Test fun imageSizeEnlargesAnAffineRectangleAuthoredBeforeThePose() =
        verifyAffineImageSize(kind = ProSelectionKind.RECTANGLE)

    @Test fun imageSizeEnlargesAConcealedAffineRectangleAuthoredAtThePose() =
        verifyAffineImageSize(kind = ProSelectionKind.RECTANGLE, inverted = true, anchorAtPose = true)

    @Test fun imageSizeEnlargesAnAffineEllipseAuthoredBeforeThePose() =
        verifyAffineImageSize(kind = ProSelectionKind.ELLIPSE)

    @Test fun imageSizeEnlargesAConcealedAffineEllipseAuthoredAtThePose() =
        verifyAffineImageSize(kind = ProSelectionKind.ELLIPSE, inverted = true, anchorAtPose = true)

    @Test fun imageSizeEnlargesAnAffineFreehandAuthoredBeforeThePose() =
        verifyAffineImageSize(kind = ProSelectionKind.LASSO)

    @Test fun imageSizeEnlargesAConcealedAffineFreehandAuthoredAtThePose() =
        verifyAffineImageSize(kind = ProSelectionKind.LASSO, inverted = true, anchorAtPose = true)

    @Test fun imageSizeEnlargesAParentMaskedAffineRectangleAuthoredAtThePose() =
        verifyAffineImageSize(kind = ProSelectionKind.RECTANGLE, anchorAtPose = true,
            owner = AffineImageSizeOwner.DIRECT_MASKED)

    @Test fun imageSizeEnlargesAConcealedNestedAffineRectangleAuthoredBeforeThePose() =
        verifyAffineImageSize(kind = ProSelectionKind.RECTANGLE, inverted = true,
            owner = AffineImageSizeOwner.NESTED_MASKED)

    @Test fun imageSizeEnlargesAParentMaskedAffineEllipseAuthoredAtThePose() =
        verifyAffineImageSize(kind = ProSelectionKind.ELLIPSE, anchorAtPose = true,
            owner = AffineImageSizeOwner.DIRECT_MASKED)

    @Test fun imageSizeEnlargesAConcealedNestedAffineEllipseAuthoredBeforeThePose() =
        verifyAffineImageSize(kind = ProSelectionKind.ELLIPSE, inverted = true,
            owner = AffineImageSizeOwner.NESTED_MASKED)

    @Test fun imageSizeEnlargesAParentMaskedAffineFreehandAuthoredAtThePose() =
        verifyAffineImageSize(kind = ProSelectionKind.LASSO, anchorAtPose = true,
            owner = AffineImageSizeOwner.DIRECT_MASKED)

    @Test fun imageSizeEnlargesAConcealedNestedAffineFreehandAuthoredBeforeThePose() =
        verifyAffineImageSize(kind = ProSelectionKind.LASSO, inverted = true,
            owner = AffineImageSizeOwner.NESTED_MASKED)

    @Test fun imageSizeEnlargesAnAffineRectangleFeatherAuthoredBeforeThePose() =
        verifyAffineImageSize(kind = ProSelectionKind.RECTANGLE, feather = .05f)

    @Test fun imageSizeEnlargesAConcealedAffineRectangleFeatherAuthoredAtThePose() =
        verifyAffineImageSize(kind = ProSelectionKind.RECTANGLE, inverted = true, anchorAtPose = true, feather = .05f)

    @Test fun imageSizeEnlargesAParentMaskedAffineRectangleFeatherAuthoredAtThePose() =
        verifyAffineImageSize(kind = ProSelectionKind.RECTANGLE, anchorAtPose = true,
            owner = AffineImageSizeOwner.DIRECT_MASKED, feather = .05f)

    @Test fun imageSizeEnlargesAConcealedNestedAffineRectangleFeatherAuthoredBeforeThePose() =
        verifyAffineImageSize(kind = ProSelectionKind.RECTANGLE, inverted = true,
            owner = AffineImageSizeOwner.NESTED_MASKED, feather = .05f)

    @Test fun imageSizeEnlargesAnAffineEllipseFeatherAuthoredBeforeThePose() =
        verifyAffineImageSize(kind = ProSelectionKind.ELLIPSE, feather = .05f)

    @Test fun imageSizeEnlargesAConcealedAffineEllipseFeatherAuthoredAtThePose() =
        verifyAffineImageSize(kind = ProSelectionKind.ELLIPSE, inverted = true, anchorAtPose = true, feather = .05f)

    @Test fun imageSizeEnlargesAParentMaskedAffineEllipseFeatherAuthoredAtThePose() =
        verifyAffineImageSize(kind = ProSelectionKind.ELLIPSE, anchorAtPose = true,
            owner = AffineImageSizeOwner.DIRECT_MASKED, feather = .05f)

    @Test fun imageSizeEnlargesAConcealedNestedAffineEllipseFeatherAuthoredBeforeThePose() =
        verifyAffineImageSize(kind = ProSelectionKind.ELLIPSE, inverted = true,
            owner = AffineImageSizeOwner.NESTED_MASKED, feather = .05f)

    @Test fun imageSizeEnlargesAnAffineFreehandFeatherAuthoredBeforeThePose() =
        verifyAffineImageSize(kind = ProSelectionKind.LASSO, feather = .05f)

    @Test fun imageSizeEnlargesAConcealedAffineFreehandFeatherAuthoredAtThePose() =
        verifyAffineImageSize(kind = ProSelectionKind.LASSO, inverted = true, anchorAtPose = true, feather = .05f)

    @Test fun imageSizeEnlargesAParentMaskedAffineFreehandFeatherAuthoredAtThePose() =
        verifyAffineImageSize(kind = ProSelectionKind.LASSO, anchorAtPose = true,
            owner = AffineImageSizeOwner.DIRECT_MASKED, feather = .05f)

    @Test fun imageSizeEnlargesAConcealedNestedAffineFreehandFeatherAuthoredBeforeThePose() =
        verifyAffineImageSize(kind = ProSelectionKind.LASSO, inverted = true,
            owner = AffineImageSizeOwner.NESTED_MASKED, feather = .05f)

    private enum class AffineImageSizeOwner { ROOT, DIRECT_MASKED, NESTED_MASKED, FOUR_LEVELS }

    private fun verifyAffineImageSize(
        kind: ProSelectionKind? = null, inverted: Boolean = false, anchorAtPose: Boolean = false,
        owner: AffineImageSizeOwner = AffineImageSizeOwner.ROOT, feather: Float = 0f
    ) = withWork(sourceSize = ProPixelSize(256, 256)) { work, owned ->
        fun id(index: Int) = "a44f1000-0000-4000-8000-" + index.toString().padStart(12, '0')
        val soft = feather > 0f
        require(!soft || kind != null && feather == .05f)
        val hasGroup = owner != AffineImageSizeOwner.ROOT
        val nested = owner == AffineImageSizeOwner.NESTED_MASKED
        val maskedOwner = owner == AffineImageSizeOwner.DIRECT_MASKED || nested
        val depth = when (owner) {
            AffineImageSizeOwner.ROOT -> 0
            AffineImageSizeOwner.DIRECT_MASKED -> 1
            AffineImageSizeOwner.NESTED_MASKED -> 2
            AffineImageSizeOwner.FOUR_LEVELS -> 4
        }
        val artboard = ProPixelSize(64, 64)
        val targetSize = ProPixelSize(128, 128)
        val sourceSize = ProPixelSize(256, 256)
        val exportBudget = 1_000_000L
        val originalBytes = bytes(work.photo)
        val original = ProMaskSource.open(work.context, work.photo, sourceSize.edge, sourceSize.pixelCount)
        original.bitmap.recycle()
        val imported = ProImageGeometry.recordImport(ProLayer(work.photo.toString(), name = "Affine photo",
            x = .5f, y = .5f, scale = .5f, originalIdentity = original.source).withNewLayerId(), sourceSize)
        val pose = ProPrecisionTransform(scaleX = 1.5, scaleY = .75, skewX = .25, skewY = -.125)
        val freehand = listOf(BrushPoint(.3125f, .3125f), BrushPoint(.6875f, .3125f),
            BrushPoint(.6875f, .6875f), BrushPoint(.5f, .5625f), BrushPoint(.3125f, .6875f))
        val authoredPhoto = if (anchorAtPose) imported.copy(advancedPrecision = pose) else imported
        val mask = kind?.let {
            ProToolMath.applySelection(ProSelection(it, width = .375f, height = .375f, feather = feather, inverted = inverted,
                points = if (it == ProSelectionKind.LASSO) freehand else emptyList()), authoredPhoto, artboard.aspect)
        }
        val photo = imported.copy(mask = mask, advancedPrecision = pose)
        val leaf = ProLayerNode.Layer(requireNotNull(photo.layerId))
        val greenSize = ProPixelSize(16, 48)
        val greenUri = if (hasGroup) media("affine-green") { output ->
            val image = Bitmap.createBitmap(greenSize.width, greenSize.height, Bitmap.Config.ARGB_8888)
            try {
                image.eraseColor(Color.GREEN)
                check(image.compress(Bitmap.CompressFormat.PNG, 100, output))
            } finally { image.recycle() }
        }.also { owned += it } else null
        val greenBytes = greenUri?.let(::bytes)
        val green = greenUri?.let { uri ->
            val source = ProMaskSource.open(work.context, uri, greenSize.edge, greenSize.pixelCount)
            source.bitmap.recycle()
            ProImageGeometry.recordImport(ProLayer(uri.toString(), name = "Independent green",
                x = .5f, y = .6875f, scale = .375f, originalIdentity = source.source).withNewLayerId(), greenSize)
        }
        // Default-placement parent apertures at 128²: inner x=48..96,y=0..100;
        // outer y=48..108. They are authored independently from the photo's contour.
        val innerMask = if (maskedOwner) ProGroupMask(id(10), if (nested) id(2) else id(1), artboard,
            ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
                ProSelectionShape.Rectangle(.375, 0.0, .75, .78125))))) else null
        val outerMask = if (nested) ProGroupMask(id(11), id(1), artboard,
            ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
                ProSelectionShape.Rectangle(0.0, .375, 1.0, .84375))))) else null
        val innerGroup = if (nested) ProLayerNode.Group(id(2), "Inner affine", listOf(leaf),
            opacity = .875f, mask = innerMask) else null
        val group = if (!hasGroup) null else {
            val greenLeaf = ProLayerNode.Layer(requireNotNull(green?.layerId))
            when (owner) {
                AffineImageSizeOwner.DIRECT_MASKED -> ProLayerNode.Group(id(1), "Affine group",
                    listOf(leaf, greenLeaf), opacity = .75f, mask = innerMask)
                AffineImageSizeOwner.NESTED_MASKED -> ProLayerNode.Group(id(1), "Affine group",
                    listOf(requireNotNull(innerGroup), greenLeaf), opacity = .875f, mask = outerMask)
                AffineImageSizeOwner.FOUR_LEVELS -> {
                    var child: ProLayerNode = leaf
                    for (level in 4 downTo 2) child = ProLayerNode.Group(id(level), "Affine depth " + level,
                        listOf(child), opacity = 1f)
                    ProLayerNode.Group(id(1), "Affine group", listOf(child, greenLeaf), opacity = .875f)
                }
                AffineImageSizeOwner.ROOT -> error("Root has no Group")
            }
        }
        val tree = ProLayerTree(listOf(group ?: leaf))
        val base = ProDocument(background = ProBackground.TRANSPARENT, canvasSize = artboard)
        val initial = base.copy(layers = listOfNotNull(photo, green), layerTree = tree,
            sourceCanvasSetup = ProCanvasSetup.from(base))
        val expected = initial.copy(canvasSize = targetSize)
        val root = initial.copy(layers = listOf(photo), layerTree = ProLayerTree(listOf(leaf)))
        assertEquals(EditDocument(), photo.edits)
        mask?.let {
            assertEquals(if (anchorAtPose) pose else null, requireNotNull(it.anchor).precision)
            assertEquals(.5f, it.anchor!!.scale, 0f)
            assertEquals(feather, it.feather, 0f)
        }

        // Literal oracle, independent of Pro projection/path and current model data:
        // x=96u+12v+10, y=-12u+48v+46. The inverse determinant is 4752.
        fun sourceAt(x: Int, y: Int, affine: Boolean = true): Pair<Double, Double> {
            val px = x + .5
            val py = y + .5
            return if (affine) ((48 * (px - 10) - 12 * (py - 46)) / 4752) to
                ((12 * (px - 10) + 96 * (py - 46)) / 4752)
            else ((px - 32) / 64) to ((py - 32) / 64)
        }
        fun insideContour(contour: ProSelectionKind, x: Double, y: Double): Boolean = when (contour) {
            ProSelectionKind.RECTANGLE -> x > 40 && x < 88 && y > 40 && y < 88
            ProSelectionKind.ELLIPSE -> (x - 64) * (x - 64) + (y - 64) * (y - 64) < 24 * 24
            ProSelectionKind.LASSO -> {
                val points = listOf(40.0 to 40.0, 88.0 to 40.0, 88.0 to 88.0,
                    64.0 to 72.0, 40.0 to 88.0)
                var inside = false
                var previous = points.last()
                for (next in points) {
                    if ((next.second > y) != (previous.second > y) &&
                        x < (previous.first - next.first) * (y - next.second) /
                            (previous.second - next.second) + next.first) inside = !inside
                    previous = next
                }
                inside
            }
        }
        val softReferences = mutableMapOf<Triple<Boolean, Boolean, ProSelectionKind>, IntArray>()
        fun softReference(
            affine: Boolean = true, fixedRadius: Boolean = false,
            contour: ProSelectionKind = requireNotNull(kind)
        ): IntArray = softReferences.getOrPut(Triple(affine, fixedRadius, contour)) {
            // Literal authored pixels and A, independent of model/projection helpers:
            // A maps (x,y) to (1.5x+.1875y-44, -.1875x+.75y+28).
            val mapping = Matrix()
            if (affine != anchorAtPose) {
                val a = Matrix().apply {
                    setValues(floatArrayOf(1.5f, .1875f, -44f, -.1875f, .75f, 28f, 0f, 0f, 1f))
                }
                if (affine) mapping.set(a) else assertTrue(a.invert(mapping))
            }
            val outline = Path().apply {
                when (contour) {
                    ProSelectionKind.RECTANGLE -> addRect(RectF(40f, 40f, 88f, 88f), Path.Direction.CW)
                    ProSelectionKind.ELLIPSE -> addOval(RectF(40f, 40f, 88f, 88f), Path.Direction.CW)
                    ProSelectionKind.LASSO -> {
                        moveTo(40f, 40f); lineTo(88f, 40f); lineTo(88f, 88f)
                        lineTo(64f, 72f); lineTo(40f, 88f); close()
                    }
                }
                transform(mapping)
            }
            val bitmap = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
            try {
                Canvas(bitmap).drawPath(outline, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    maskFilter = BlurMaskFilter(mapping.mapRadius(if (fixedRadius) 3.2f else 6.4f),
                        BlurMaskFilter.Blur.NORMAL)
                })
                IntArray(128 * 128).also { result ->
                    bitmap.getPixels(result, 0, 128, 0, 0, 128, 128)
                    for (index in result.indices) {
                        val coverage = Color.alpha(result[index])
                        result[index] = if (inverted) 255 - coverage else coverage
                    }
                }
            } finally { bitmap.recycle() }
        }

        fun childVisible(x: Int, y: Int, affine: Boolean = true): Boolean {
            val (u, v) = sourceAt(x, y, affine)
            if (u <= 0 || u >= 1 || v <= 0 || v >= 1) return false
            if (kind == null) return true
            if (soft) return softReference(affine)[y * 128 + x] > 0
            val authoredX = if (anchorAtPose) 96 * u + 12 * v + 10 else 32 + 64 * u
            val authoredY = if (anchorAtPose) -12 * u + 48 * v + 46 else 32 + 64 * v
            return insideContour(kind, authoredX, authoredY) != inverted
        }
        fun innerAdmits(x: Int, y: Int) = x + .5 > 48 && x + .5 < 96 && y + .5 > 0 && y + .5 < 100
        fun outerAdmits(y: Int) = y + .5 > 48 && y + .5 < 108
        fun throughOwners(alpha: Int): Int {
            var result = alpha
            // The depth-four case keeps three inner Groups opaque; only the outer is .875.
            repeat(if (owner == AffineImageSizeOwner.FOUR_LEVELS) 1 else depth) {
                val opacity = if (owner == AffineImageSizeOwner.DIRECT_MASKED) 191 else 223
                result = (result * opacity + 127) / 255
            }
            return result
        }
        fun expectedPixel(x: Int, y: Int, affine: Boolean = true): Int {
            // Green occupies x=56..72,y=64..112 and is an outer sibling for nested owners.
            val greenVisible = hasGroup && x + .5 > 56 && x + .5 < 72 && y + .5 > 64 && y + .5 < 112 &&
                (owner != AffineImageSizeOwner.DIRECT_MASKED || innerAdmits(x, y)) &&
                (!nested || outerAdmits(y))
            if (greenVisible) return Color.argb(if (owner == AffineImageSizeOwner.DIRECT_MASKED) 191 else 223,
                0, 255, 0)
            if (!childVisible(x, y, affine) || maskedOwner && !innerAdmits(x, y) || nested && !outerAdmits(y)) {
                return Color.TRANSPARENT
            }
            val red = sourceAt(x, y, affine).first < .5
            val alpha = throughOwners(if (soft) softReference(affine)[y * 128 + x] else 255)
            return if (alpha == 0) Color.TRANSPARENT
                else Color.argb(alpha, if (red) 255 else 0, 0, if (red) 0 else 255)
        }
        fun softWitnesses(affine: Boolean = true): List<Pair<Int, Int>> = buildList {
            // Stay several source pixels away from the photo and color split, and
            // two output pixels away from independently authored hard Group/sibling edges.
            for (y in 8..119) for (x in 8..119) {
                val (u, v) = sourceAt(x, y, affine)
                if (u !in .08.. .92 || v !in .12.. .88 || kotlin.math.abs(u - .5) < .06) continue
                if (maskedOwner && (x < 50 || x > 93 || y > 97)) continue
                if (nested && (y < 50 || y > 105)) continue
                if (hasGroup && x in 54..74 && y in 62..114) continue
                add(x to y)
            }
        }
        fun assertSoftPixels(pixels: IntArray, affine: Boolean = true) {
            val points = softWitnesses(affine)
            assertTrue(points.isNotEmpty())
            val reference = softReference(affine)
            val fixed = softReference(affine, fixedRadius = true)
            val partial = points.filter { (x, y) -> reference[y * 128 + x] in 24..231 }
            assertTrue("Independent soft-edge samples must exist", partial.size >= 12)
            assertTrue(partial.any { (x, y) -> sourceAt(x, y, affine).first < .5 })
            assertTrue(partial.any { (x, y) -> sourceAt(x, y, affine).first > .5 })
            val radiusWitness = partial.maxBy { (x, y) ->
                kotlin.math.abs(throughOwners(reference[y * 128 + x]) - throughOwners(fixed[y * 128 + x]))
            }
            val radiusIndex = radiusWitness.second * 128 + radiusWitness.first
            assertTrue("Scaled Feather must distinguish the unchanged pre-enlargement radius",
                kotlin.math.abs(throughOwners(reference[radiusIndex]) - throughOwners(fixed[radiusIndex])) > 14)
            if (kind != ProSelectionKind.RECTANGLE) {
                val rectangle = softReference(affine, contour = ProSelectionKind.RECTANGLE)
                val shapeWitness = points.maxBy { (x, y) ->
                    kotlin.math.abs(throughOwners(reference[y * 128 + x]) - throughOwners(rectangle[y * 128 + x]))
                }
                val index = shapeWitness.second * 128 + shapeWitness.first
                assertTrue("Independent contour must differ from its rectangular bounds",
                    kotlin.math.abs(throughOwners(reference[index]) - throughOwners(rectangle[index])) > 14)
            }
            for ((x, y) in points) {
                val wanted = expectedPixel(x, y, affine)
                val actual = pixels[y * 128 + x]
                assertEquals("Independent affine Feather alpha " + x + "," + y,
                    Color.alpha(wanted).toDouble(), Color.alpha(actual).toDouble(), 3.0)
                if (Color.alpha(wanted) >= 12) {
                    val red = sourceAt(x, y, affine).first < .5
                    assertTrue(if (red) Color.red(actual) >= 247 else Color.blue(actual) >= 247)
                    assertEquals(0, Color.green(actual))
                    assertEquals(0, if (red) Color.blue(actual) else Color.red(actual))
                }
            }
            assertEquals(Color.TRANSPARENT, pixels[0])
            assertEquals(Color.TRANSPARENT, pixels[64 * 128 + 8])
        }

        fun render(document: ProDocument, sample: (ProLayer, Bitmap) -> Unit = { _, _ -> }): Bitmap {
            val size = requireNotNull(document.canvasSize)
            return ProRaster.renderWithLoader(document, size.width, size.height, preview = false) { layer, edge, pixels ->
                val sourceLayer = initial.layers.single { it.layerId == layer.layerId }
                assertEquals(sourceLayer.uri, layer.uri)
                assertEquals(sourceLayer.originalIdentity, layer.originalIdentity)
                val opened = ProMaskSource.open(work.context, Uri.parse(layer.uri), edge, pixels, layer.originalIdentity)
                assertEquals(sourceLayer.originalIdentity, opened.source)
                opened.bitmap.also { sample(layer, it) }
            }
        }
        fun decodedPixels(document: ProDocument): IntArray {
            val size = requireNotNull(document.canvasSize)
            val rendered = render(document)
            val encoded = ByteArrayOutputStream()
            try { assertTrue(rendered.compress(Bitmap.CompressFormat.PNG, 100, encoded)) }
            finally { rendered.recycle() }
            val data = encoded.toByteArray()
            val decoded = requireNotNull(BitmapFactory.decodeByteArray(data, 0, data.size))
            try {
                assertEquals(size.width, decoded.width)
                assertEquals(size.height, decoded.height)
                return IntArray(size.pixelCount.toInt()).also {
                    decoded.getPixels(it, 0, size.width, 0, 0, size.width, size.height)
                }
            } finally { decoded.recycle() }
        }
        fun decodedSamples(document: ProDocument): Map<String, ProPixelSize> {
            val samples = mutableMapOf<String, ProPixelSize>()
            render(document) { layer, bitmap ->
                assertNull(samples.put(requireNotNull(layer.layerId), ProPixelSize(bitmap.width, bitmap.height)))
            }.recycle()
            return samples
        }
        fun assertEnlargement(document: ProDocument) {
            assertTrue(ProMath.valid(document))
            assertTrue(ProMath.valid(document.copy(canvasSize = targetSize)))
            assertTrue(ProLayerPrecision.supports(document.layers.first()))
            val changed = ProImageSize.resize(document, targetSize, exportBudget)
            assertTrue(changed.toString(), changed is ProCanvasExtentChange.Changed)
            assertEquals(document.copy(canvasSize = targetSize), (changed as ProCanvasExtentChange.Changed).document)
        }
        fun assertNative(document: ProDocument) {
            fun roundTrip(candidate: ProDocument, version: Int, older: Int) {
                assertTrue(ProMath.valid(candidate))
                val encoded = ProStore.encode(candidate)
                assertEquals(version, JSONObject(encoded).getInt("version"))
                val decoded = requireNotNull(ProStore.decode(encoded))
                assertEquals(candidate, decoded)
                assertEquals(encoded, ProStore.encode(decoded))
                assertNull(ProStore.decode(JSONObject(encoded).put("version", older).toString()))
            }
            roundTrip(document, 49, 48)
            // Original custody selects v49. The same affine/anchor model without those
            // optional identities still belongs to v20, including default Group masks.
            roundTrip(document.copy(layers = document.layers.map { it.copy(originalIdentity = null) }), 20, 19)
        }
        assertEnlargement(initial)
        assertEnlargement(root.copy(layerTree = null))
        assertTrue(ProImageSize.canResize(initial, exportBudget))
        assertEquals(!soft, ProCanvasExtent.supportsLayers(initial))
        assertEquals(!soft, ProCanvasExtent.supportsPhotos(initial))
        assertTrue(ProCanvasExtent.supportsLayers(initial, allowProjectedFeatherEnlargement = true))
        if (soft) assertTrue(ProCanvasExtent.resize(initial, targetSize, exportBudget) is ProCanvasExtentChange.Declined)
        assertNative(initial)

        val compositionRefusal = ProCanvasExtentChange.Declined(
            "Image size needs an eligible native photo composition. Group masks need an isolated group " +
                "with no separate canvas extent. Pass-through groups need full opacity.")
        val enlargementRefusal = ProCanvasExtentChange.Declined(
            "Enlarging needs a visible native photo layer and supported Normal photo rendering.")
        fun assertRefused(document: ProDocument, reason: ProCanvasExtentChange.Declined,
            targetValid: Boolean = true) {
            assertTrue(ProMath.valid(document))
            assertEquals(targetValid, ProMath.valid(document.copy(canvasSize = targetSize)))
            assertEquals(reason, ProImageSize.resize(document, targetSize, exportBudget))
        }
        if (kind != null) {
            // Existing reduction excludes an advanced analytic mask. This is an enlargement-only admission.
            assertEquals(compositionRefusal, ProImageSize.downsample(expected, artboard, exportBudget))
            assertEquals(compositionRefusal, ProImageSize.resize(expected, artboard, exportBudget))
        } else {
            val reduced = ProImageSize.downsample(expected, artboard, exportBudget)
            assertTrue(reduced is ProCanvasExtentChange.Changed)
            assertEquals(initial, (reduced as ProCanvasExtentChange.Changed).document)
        }
        if (owner == AffineImageSizeOwner.ROOT && kind == null) {
            // Exercise the shared refusal contract once. Every negative below starts from
            // a valid model; malformed anchors and excess depth are identified separately.
            val rectangle = ProToolMath.applySelection(ProSelection(ProSelectionKind.RECTANGLE,
                width = .375f, height = .375f), imported, artboard.aspect)
            for (shape in ProSelectionKind.entries) {
                val hardMask = rectangle.copy(kind = shape,
                    points = if (shape == ProSelectionKind.LASSO) freehand else emptyList())
                assertEnlargement(root.copy(layers = listOf(photo.copy(mask = hardMask))))
                val soft = root.copy(layers = listOf(photo.copy(mask = hardMask.copy(feather = .05f))))
                // Positive affine Feather is now admitted only by Image Size enlargement.
                assertTrue(ProCanvasExtent.supportsLayers(soft, allowProjectedFeatherEnlargement = true))
                assertFalse(ProCanvasExtent.supportsLayers(soft))
                assertEnlargement(soft)
                assertEquals(compositionRefusal, ProImageSize.downsample(
                    soft.copy(canvasSize = targetSize), artboard, exportBudget))
            }
            // This valid affine contour encloses more than the photo. Requiring the
            // perspective-only enclosure predicate would incorrectly refuse enlargement.
            val outsideMask = ProToolMath.applySelection(ProSelection(ProSelectionKind.RECTANGLE,
                width = .9f, height = .9f), imported, artboard.aspect)
            val outside = root.copy(layers = listOf(photo.copy(mask = outsideMask)))
            assertFalse(ProLayerPrecision.supportsPerspective(outside, outside.layers.single()))
            assertEnlargement(outside)
            val outsidePixels = decodedPixels(outside.copy(canvasSize = targetSize))
            assertEquals(RED, outsidePixels[52 * 128 + 30])
            assertEquals(BLUE, outsidePixels[64 * 128 + 88])
            assertEquals(Color.TRANSPARENT, outsidePixels[64 * 128 + 8])

            val guardGroup = ProLayerNode.Group(id(20), "Guard affine", listOf(leaf))
            val passThrough = guardGroup.copy(compositing = ProGroupCompositing.PASS_THROUGH)
            val passDocument = root.copy(layerTree = ProLayerTree(listOf(passThrough)))
            assertEnlargement(passDocument)
            val passPixels = decodedPixels(passDocument.copy(canvasSize = targetSize))
            for ((x, y) in listOf(40 to 64, 88 to 64, 30 to 52, 73 to 75, 8 to 64)) {
                assertEquals(expectedPixel(x, y), passPixels[y * 128 + x])
            }
            val guardMask = ProGroupMask(id(21), guardGroup.id, artboard,
                ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
                    ProSelectionShape.Rectangle(.375, 0.0, .75, .78125)))))
            for (unsupported in listOf(passThrough.copy(opacity = .5f),
                passThrough.copy(mask = guardMask), guardGroup.copy(visible = false), guardGroup.copy(opacity = 0f))) {
                assertRefused(root.copy(layerTree = ProLayerTree(listOf(unsupported))), compositionRefusal)
            }
            val fixed = guardMask.copy(placement = ProGroupMaskPlacement(
                canvasExtent = ProGroupMaskCanvasExtent(ProPixelSize(32, 32), artboard)))
            val fixedDocument = root.copy(layerTree = ProLayerTree(listOf(guardGroup.copy(mask = fixed))))
            assertTrue(ProCanvasExtent.supportsLayers(fixedDocument))
            // The target model would be invalid because the mask still records canvas=64².
            // Demand the earlier composition refusal, not merely any later Declined result.
            assertRefused(fixedDocument, compositionRefusal, targetValid = false)

            val effect = ProEffectInstance(id(22), ProPixelEffect.INVERT)
            val groupEffects = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, guardGroup.id), listOf(effect))
            assertRefused(root.copy(layerTree = ProLayerTree(listOf(guardGroup.copy(effectStack = groupEffects)))),
                compositionRefusal)
            val photoEffects = ProEffectStack(ProEffectOwner(ProEffectScope.LAYER_CONTENT, leaf.id), listOf(effect))
            assertRefused(root.copy(layers = listOf(photo.copy(effectStack = photoEffects))), compositionRefusal)
            assertRefused(root.copy(layers = listOf(photo.copy(blend = ProBlend.MULTIPLY))), enlargementRefusal)
            assertRefused(root.copy(layers = listOf(photo.copy(visible = false))), enlargementRefusal)
            assertRefused(root.copy(layers = listOf(photo.copy(opacity = 0f))), enlargementRefusal)
            assertRefused(root.copy(layers = listOf(photo.copy(edits =
                EditDocument(cropFrame = CropFrame(.125f, .125f, .875f, .875f))))), compositionRefusal)
            assertRefused(root.copy(layers = listOf(photo.copy(aspect = .75f))), compositionRefusal)

            val paint = ProPaintedMask(id(23), leaf.id, requireNotNull(photo.nativePlacementId), original.source,
                ProMaskCoverage(listOf(ProMaskStroke(listOf(ProMaskPoint(.25f, .5f)), .04f, 0))))
            assertRefused(root.copy(layers = listOf(photo.copy(paintedMask = paint))), compositionRefusal)
            val other = ProImageGeometry.recordImport(imported.copy(name = "Other affine guard").withNewLayerId(), sourceSize)
            val otherLeaf = ProLayerNode.Layer(requireNotNull(other.layerId))
            val mixed = root.copy(layers = listOf(photo, other),
                layerTree = ProLayerTree(listOf(leaf, otherLeaf)))
            assertRefused(mixed.copy(layerTree =
                ProLayerTree(listOf(leaf, otherLeaf.copy(clippingBase = leaf.id)))), compositionRefusal)
            val compound = requireNotNull(ProCompoundMask.attach(ProCompoundSelection(listOf(
                ProSelectionOperation(ProSelectionCombine.REPLACE,
                    ProSelectionShape.Rectangle(.25, .25, .75, .75)))), other, artboard.width, artboard.height))
            assertRefused(mixed.copy(layers = listOf(photo, other.copy(compoundMask = compound))), compositionRefusal)

            // Use a real 16-bit source, not an 8-bit PNG relabeled with a precision reference.
            val precisionUri = media("affine-p16") { output ->
                PrecisionPng16.writeLinearSrgb(16, 16, output) { _, row -> row.fill(.25f) }
            }.also { owned += it }
            val precisionBytes = bytes(precisionUri)
            val precisionFrame = PrecisionPng16.read(precisionBytes.inputStream())
            assertEquals(16, precisionFrame.info.width)
            assertEquals(16, precisionFrame.info.height)
            val precisionSource = ProMaskSource.open(work.context, precisionUri, 16, 256)
            precisionSource.bitmap.recycle()
            val precisionPhoto = ProImageGeometry.recordImport(ProLayer(precisionUri.toString(),
                name = "Precision guard", originalIdentity = precisionSource.source,
                precisionPng16 = ProPrecisionPngRef(precisionSource.source, RegularWorkingProfile.SRGB))
                .withNewLayerId(), ProPixelSize(16, 16)).copy(advancedPrecision = pose)
            assertRefused(root.copy(layers = listOf(precisionPhoto),
                layerTree = ProLayerTree(listOf(ProLayerNode.Layer(requireNotNull(precisionPhoto.layerId))))),
                enlargementRefusal)
            assertArrayEquals(precisionBytes, bytes(precisionUri))

            val invalidAnchor = rectangle.copy(anchor = requireNotNull(rectangle.anchor).copy(
                precision = pose.copy(perspectiveX = .125)))
            val malformed = listOf(root.copy(layers = listOf(photo.copy(mask = invalidAnchor))),
                root.copy(layers = listOf(photo.copy(mask = rectangle, paintedMask = paint))))
            for (invalid in malformed) {
                assertFalse(ProMath.valid(invalid))
                assertEquals(compositionRefusal, ProImageSize.resize(invalid, targetSize, exportBudget))
            }

            // Hard affine photos add no feather tile or isolated photo surface. With
            // full-sized Group surfaces, depth d costs exactly 4*d*N². Allocate neither limit.
            for ((levels, fitsEdge) in listOf(1 to 2896, 2 to 2048, 3 to 1672, 4 to 1448)) {
                var node: ProLayerNode = leaf
                for (level in levels downTo 1) node = ProLayerNode.Group(id(30 + level),
                    "Budget depth " + level, listOf(node))
                val document = root.copy(layerTree = ProLayerTree(listOf(node)))
                val fits = ProPixelSize(fitsEdge, fitsEdge)
                val exceeds = ProPixelSize(fitsEdge + 1, fitsEdge + 1)
                val cap = 32L * 1024 * 1024
                assertTrue(4L * levels * fits.pixelCount <= cap)
                assertTrue(4L * levels * exceeds.pixelCount > cap)
                assertTrue(ProMath.valid(document.copy(canvasSize = fits)))
                assertTrue(ProMath.valid(document.copy(canvasSize = exceeds)))
                assertTrue(ProRaster.supportsGroupComposition(document, fits))
                assertFalse(ProRaster.supportsGroupComposition(document, exceeds))
                assertEquals(ProCanvasExtentChange.Changed(document.copy(canvasSize = fits)),
                    ProImageSize.resize(document, fits, 24_000_000L))
                assertEquals(ProCanvasExtentChange.Declined("These dimensions exceed the group rendering budget."),
                    ProImageSize.resize(document, exceeds, 24_000_000L))
            }
            var tooDeep: ProLayerNode = leaf
            for (level in 5 downTo 1) tooDeep = ProLayerNode.Group(id(40 + level), "Invalid depth", listOf(tooDeep))
            assertTrue(runCatching { ProLayerTree(listOf(tooDeep)) }.isFailure)
            for ((size, budget) in listOf(targetSize to (targetSize.pixelCount - 1),
                targetSize to 0L, ProPixelSize(4097, 4097) to 24_000_000L)) {
                assertEquals(ProCanvasExtentChange.Declined(
                    "These dimensions exceed the full-size export limit on this device."),
                    ProImageSize.resize(root, size, budget))
            }
        }

        if (soft && owner == AffineImageSizeOwner.ROOT && kind == ProSelectionKind.RECTANGLE && !inverted) {
            // Every flat Feather photo adds two full ARGB surfaces, even after pose
            // Reset. Each live Isolated ancestor adds one: 4*(depth+2)*N² bytes.
            val resetAnchor = ProToolMath.applySelection(ProSelection(ProSelectionKind.RECTANGLE,
                width = .375f, height = .375f, feather = .05f), photo, artboard.aspect)
            assertEquals(pose, requireNotNull(resetAnchor.anchor).precision)
            val budgetPhotos = listOf(photo, photo.copy(advancedPrecision = null),
                photo.copy(advancedPrecision = null, mask = resetAnchor))
            for (budgetPhoto in budgetPhotos) {
                for ((levels, fitsEdge) in listOf(1 to 1672, 2 to 1448, 3 to 1295, 4 to 1182)) {
                    var node: ProLayerNode = leaf
                    for (level in levels downTo 1) node = ProLayerNode.Group(id(50 + level),
                        "Soft affine depth " + level, listOf(node))
                    val document = root.copy(layers = listOf(budgetPhoto), layerTree = ProLayerTree(listOf(node)))
                    val fits = ProPixelSize(fitsEdge, fitsEdge)
                    val exceeds = ProPixelSize(fitsEdge + 1, fitsEdge + 1)
                    val cap = 32L * 1024 * 1024
                    assertTrue(4L * (levels + 2) * fits.pixelCount <= cap)
                    assertTrue(4L * (levels + 2) * exceeds.pixelCount > cap)
                    assertTrue(ProMath.valid(document.copy(canvasSize = fits)))
                    assertTrue(ProMath.valid(document.copy(canvasSize = exceeds)))
                    assertTrue(ProRaster.supportsGroupComposition(document, fits))
                    assertFalse(ProRaster.supportsGroupComposition(document, exceeds))
                    assertEquals(ProCanvasExtentChange.Changed(document.copy(canvasSize = fits)),
                        ProImageSize.resize(document, fits, 24_000_000L))
                    assertEquals(ProCanvasExtentChange.Declined("These dimensions exceed the group rendering budget."),
                        ProImageSize.resize(document, exceeds, 24_000_000L))
                }
                val pass = root.copy(layers = listOf(budgetPhoto),
                    layerTree = ProLayerTree(listOf(ProLayerNode.Group(id(60),
                        "Soft affine pass", listOf(leaf), compositing = ProGroupCompositing.PASS_THROUGH))))
                assertEnlargement(pass)
                if (budgetPhoto == photo) assertSoftPixels(decodedPixels(pass.copy(canvasSize = targetSize)))
                assertTrue(ProRaster.supportsGroupComposition(pass, ProPixelSize(2048, 2048)))
                assertFalse(ProRaster.supportsGroupComposition(pass, ProPixelSize(2049, 2049)))
                assertEquals(ProCanvasExtentChange.Declined("These dimensions exceed the group rendering budget."),
                    ProImageSize.resize(pass, ProPixelSize(2049, 2049), 24_000_000L))
            }
        }

        val neutral = requireNotNull(ProImageGeometry.reset(initial))
        assertTrue(neutral.layers.all { it.mask == null && it.advancedPrecision == null })
        val seedName = work.name + " seed"
        assertTrue(work.name.length <= 28 && seedName.length <= 28)
        assertTrue(ProStore.save(work.context, seedName, initial, neutral))
        val seed = requireNotNull(ProStore.loadNamed(work.context, seedName))
        option("Open project…")
        tapText(seedName, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == initial && work.session.value.saveTarget.savedRef == seed.project
        }
        waitForEditableCanvas()

        // A real Hide/Show pair creates a nonempty history prefix and restores exact content.
        val setup = snapshot(work)
        for (visible in listOf(false, true)) {
            rule.openProTool("Layers")
            tag(if (group == null) "pro-layer-0" else "pro-group-" + group.id)
            val prior = snapshot(work)
            tag(if (group == null) "pro-layer-visibility-0" else "pro-group-visibility")
            val edited = if (group == null) initial.copy(layers = listOf(photo.copy(visible = visible)))
                else initial.copy(layerTree = ProLayerTree(listOf(group.copy(visible = visible))))
            rule.waitUntil(15_000) {
                val history = work.session.value.history
                work.document.value == edited &&
                    history.undo.size == prior.session.history.undo.size + 1 &&
                    history.undo.lastOrNull()?.document == prior.document &&
                    history.undo.dropLast(1) == prior.session.history.undo && history.redo.isEmpty()
            }
        }
        val prepared = snapshot(work)
        assertEquals(initial, prepared.document)
        assertEquals(setup.session.history.undo.size + 2, prepared.session.history.undo.size)
        assertEquals(setup.session.history.undo, prepared.session.history.undo.dropLast(2))
        assertEquals(setup.session.contentRevision + 2, prepared.session.contentRevision)
        assertEquals(setup.session.sourceRevision, prepared.session.sourceRevision)
        assertEquals(setup.session.saveTarget, prepared.session.saveTarget)

        // max(1,1.5*(1+.125),.75*(1+.25)) = 1.6875. With the 1.3 sampling
        // multiplier the edges are 70.2 (clamped to 96) and 140.4 (rounded to 140).
        val initialSamples = mutableMapOf(requireNotNull(photo.layerId) to ProPixelSize(96, 96))
        green?.let { initialSamples[requireNotNull(it.layerId)] = greenSize }
        assertEquals(initialSamples, decodedSamples(initial))
        val initialPixels = exportPng(work, owned, chooseFormat = true, expectedSize = artboard)
        rule.openProTool("Canvas")
        if (soft) rule.onNodeWithTag("pro-layered-canvas-size").assertDoesNotExist()
        else rule.onNodeWithTag("pro-layered-canvas-size").performScrollTo().assertIsDisplayed().assertIsEnabled()
        rule.onNodeWithTag("pro-image-size").performScrollTo().assertIsDisplayed().assertIsEnabled()
        val before = snapshot(work)
        assertTrue(before.session.history.undo.isNotEmpty())
        fun assertDraftKeptWork() {
            val current = snapshot(work)
            assertEquals(before.document, current.document)
            assertEquals(before.session.history, current.session.history)
            assertEquals(before.session.contentRevision, current.session.contentRevision)
            assertEquals(before.session.sourceRevision, current.session.sourceRevision)
            assertEquals(before.session.saveTarget, current.session.saveTarget)
        }
        tag("pro-image-size")
        val width = rule.onNodeWithTag("pro-image-size-width")
        val height = rule.onNodeWithTag("pro-image-size-height")
        width.performTextReplacement("128")
        height.performTextReplacement("96")
        tapText("Apply image size")
        waitText("Keep the current width-to-height ratio.")
        assertDraftKeptWork()
        tapText("Cancel")
        assertDraftKeptWork()
        tag("pro-image-size")
        width.performTextReplacement("128")
        height.performTextReplacement("128")
        tapText("Cancel")
        assertDraftKeptWork()
        tag("pro-image-size")
        width.performTextReplacement("128")
        height.performTextReplacement("128")
        tapText("Apply image size")
        rule.waitUntil(15_000) {
            val history = work.session.value.history
            work.document.value == expected &&
                history.undo.size == before.session.history.undo.size + 1 &&
                history.undo.lastOrNull()?.document == initial &&
                history.undo.dropLast(1) == before.session.history.undo && history.redo.isEmpty()
        }
        val resized = snapshot(work)
        assertEquals(expected, resized.document)
        assertSame(before.document.layers, resized.document.layers)
        assertSame(before.document.layerTree, resized.document.layerTree)
        assertEquals(before.session.contentRevision + 1, resized.session.contentRevision)
        assertEquals(before.session.sourceRevision, resized.session.sourceRevision)
        assertEquals(before.session.saveTarget, resized.session.saveTarget)
        assertEquals(initial.sourceCanvasSetup, resized.document.sourceCanvasSetup)
        assertEquals(initial.layers, resized.document.layers)
        assertEquals(tree, resized.document.layerTree)
        assertEquals(tree.paintOrder, resized.document.layerTree!!.paintOrder)
        for (prior in before.document.layers) {
            val current = resized.document.layers.single { it.layerId == prior.layerId }
            assertSame(prior, current)
            assertEquals(prior.layerId, current.layerId)
            assertEquals(prior.uri, current.uri)
            assertEquals(prior.sourceSize, current.sourceSize)
            assertEquals(prior.sourcePlacement, current.sourcePlacement)
            assertEquals(prior.originalIdentity, current.originalIdentity)
            assertSame(prior.mask, current.mask)
            assertSame(prior.mask?.anchor, current.mask?.anchor)
        }
        val resizedPhoto = resized.document.layers.single { it.layerId == photo.layerId }
        assertEquals(pose, resizedPhoto.advancedPrecision)
        assertEquals(mask, resizedPhoto.mask)
        assertEquals(feather, resizedPhoto.mask?.feather ?: 0f, 0f)
        assertEquals(listOfNotNull(outerMask, innerMask), resized.document.layerTree!!.groupMasks)
        for (prior in before.document.layerTree!!.groupMasks) {
            val current = resized.document.layerTree!!.groupMasks.single { it.id == prior.id }
            assertSame(prior, current)
            assertSame(prior.placement, current.placement)
            assertEquals(prior.groupId, current.groupId)
            assertEquals(artboard, current.artboard)
            assertTrue(current.placement.isDefault)
            assertNull(current.placement.canvasExtent)
        }
        innerGroup?.let {
            assertEquals(it, resized.document.layerTree!!.node(it.id))
            assertEquals(listOf(leaf), it.children)
            assertEquals(listOf(it.id, requireNotNull(green?.layerId)), requireNotNull(group).children.map { child -> child.id })
        }
        val targetSamples = initialSamples + (requireNotNull(photo.layerId) to ProPixelSize(140, 140))
        assertEquals(targetSamples, decodedSamples(resized.document))
        assertNative(resized.document)

        val pixels = exportPng(work, owned, chooseFormat = false, expectedSize = targetSize)
        // Exact colors require whole pixels clear of the ellipse edge, not only
        // center-point membership. These ellipse-only substitutions leave at least
        // 1.977 px (at-pose) or 2.059 authored px (before-pose) footprint clearance.
        val witnesses = listOf(40 to 64, 88 to 64, 30 to 52, 73 to 75, 8 to 64,
            43 to 49, 85 to 44, 93 to 49, 72 to 82, 80 to 60, 52 to 60, 64 to 68, 64 to 84,
            64 to 99, 64 to 105, 64 to 110, 42 to 64, 42 to 87, 70 to 42, 0 to 0).map { point ->
            if (kind != ProSelectionKind.ELLIPSE) point
            else if (anchorAtPose) when (point) {
                40 to 64 -> 44 to 64
                88 to 64 -> 90 to 64
                43 to 49 -> 44 to 44
                70 to 42 -> 70 to 44
                else -> point
            } else when (point) {
                43 to 49 -> 37 to 82
                93 to 49 -> 93 to 76
                72 to 82 -> 74 to 83
                else -> point
            }
        }
        if (soft) assertSoftPixels(pixels)
        else for ((x, y) in witnesses) assertEquals("Independent affine pixel " + x + "," + y,
            expectedPixel(x, y), pixels[y * 128 + x])
        if (kind != null && !soft) {
            val point = if (kind == ProSelectionKind.LASSO) {
                if (anchorAtPose) 72 to 82 else 73 to 75
            } else if (kind == ProSelectionKind.ELLIPSE) {
                if (anchorAtPose) 44 to 44 else 37 to 82
            } else 43 to 49
            val (u, v) = sourceAt(point.first, point.second)
            assertTrue(u > 0 && u < 1 && v > 0 && v < 1)
            val authoredX = if (anchorAtPose) point.first + .5 else 32 + 64 * u
            val authoredY = if (anchorAtPose) point.second + .5 else 32 + 64 * v
            assertTrue(insideContour(ProSelectionKind.RECTANGLE, authoredX, authoredY))
            if (kind != ProSelectionKind.RECTANGLE) {
                assertFalse(insideContour(kind, authoredX, authoredY))
                // A Group can exclude the root witness, so use a separately covered
                // right corner with a full pixel inside Rectangle and outside Ellipse.
                val shapePoint = when {
                    owner == AffineImageSizeOwner.DIRECT_MASKED && kind == ProSelectionKind.ELLIPSE -> 85 to 44
                    nested && kind == ProSelectionKind.ELLIPSE -> 93 to 76
                    else -> point
                }
                val (su, sv) = sourceAt(shapePoint.first, shapePoint.second)
                val sx = if (anchorAtPose) shapePoint.first + .5 else 32 + 64 * su
                val sy = if (anchorAtPose) shapePoint.second + .5 else 32 + 64 * sv
                assertTrue(su > 0 && su < 1 && sv > 0 && sv < 1)
                assertTrue(insideContour(ProSelectionKind.RECTANGLE, sx, sy))
                assertFalse(insideContour(kind, sx, sy))
                if (maskedOwner) assertTrue(innerAdmits(shapePoint.first, shapePoint.second))
                if (nested) assertTrue(outerAdmits(shapePoint.second))
                assertEquals(expectedPixel(shapePoint.first, shapePoint.second),
                    pixels[shapePoint.second * 128 + shapePoint.first])
                assertEquals(if (inverted) throughOwners(255) else 0,
                    Color.alpha(pixels[shapePoint.second * 128 + shapePoint.first]))
            }
        }
        if (group != null) {
            val overlap = if (!soft) 64 to if (inverted) 84 else 68
                else (66..97).flatMap { y -> (58..69).map { x -> x to y } }.filter { (x, y) ->
                    val (u, v) = sourceAt(x, y)
                    u in .08.. .92 && v in .12.. .88 && (!maskedOwner || innerAdmits(x, y)) &&
                        (!nested || outerAdmits(y))
                }.maxBy { (x, y) -> softReference()[y * 128 + x] }
            assertTrue(childVisible(overlap.first, overlap.second))
            val greenAlpha = if (owner == AffineImageSizeOwner.DIRECT_MASKED) 191 else 223
            assertEquals(Color.argb(greenAlpha, 0, 255, 0), pixels[overlap.second * 128 + overlap.first])
            val childAlpha = if (soft) softReference()[overlap.second * 128 + overlap.first] else 255
            val wrongPerChild = greenAlpha + (throughOwners(childAlpha) * (255 - greenAlpha) + 127) / 255
            assertTrue(wrongPerChild > greenAlpha)
            if (!soft) assertEquals(if (owner == AffineImageSizeOwner.DIRECT_MASKED) 239 else if (nested) 247 else 251,
                wrongPerChild)
            // The sibling at y=105 is outside the affine photo. The inner mask must
            // not clip that outer sibling; the direct parent's aperture still clips it.
            val beyondPhoto = sourceAt(64, 105)
            assertTrue(beyondPhoto.second > 1)
            assertEquals(if (owner == AffineImageSizeOwner.DIRECT_MASKED) Color.TRANSPARENT
                else Color.argb(223, 0, 255, 0), pixels[105 * 128 + 64])
            if (maskedOwner) {
                val excluded = if (nested) listOf(42 to 87, 70 to 42) else listOf(42 to 64)
                if (nested) {
                    assertFalse(innerAdmits(42, 87))
                    assertTrue(outerAdmits(87))
                    assertTrue(innerAdmits(70, 42))
                    assertFalse(outerAdmits(42))
                } else assertFalse(innerAdmits(42, 64))
                for ((x, y) in excluded) {
                    assertTrue("Parent cut requires an independently visible child", childVisible(x, y))
                    assertTrue(x + .5 < 56 || x + .5 > 72 || y + .5 < 64)
                    assertEquals(Color.TRANSPARENT, pixels[y * 128 + x])
                }
                assertEquals(if (nested) Color.argb(223, 0, 255, 0) else Color.argb(191, 0, 255, 0),
                    pixels[99 * 128 + 64])
                assertEquals(Color.TRANSPARENT, pixels[110 * 128 + 64])
            }
        }

        history("Undo")
        rule.waitUntil(15_000) {
            work.document.value == initial && work.session.value.history.undo == before.session.history.undo &&
                work.session.value.history.redo.singleOrNull()?.document == expected &&
                work.session.value.contentRevision == resized.session.contentRevision + 1
        }
        assertEquals(before.session.sourceRevision, snapshot(work).session.sourceRevision)
        assertArrayEquals(initialPixels, exportPng(work, owned, chooseFormat = false, expectedSize = artboard))
        history("Redo")
        rule.waitUntil(15_000) {
            work.document.value == expected && work.session.value.history.undo == resized.session.history.undo &&
                work.session.value.history.redo.isEmpty() &&
                work.session.value.contentRevision == resized.session.contentRevision + 2
        }
        assertEquals(before.session.sourceRevision, snapshot(work).session.sourceRevision)
        assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = false, expectedSize = targetSize))

        option("Save project as…")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(work.name, saved.project.name)
        assertEquals(expected, saved.content.document)
        assertEquals(neutral, saved.content.resetDocument)
        assertEquals(seed, ProStore.loadNamed(work.context, seedName))
        assertNative(saved.content.document)
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == expected && work.session.value.saveTarget.savedRef == saved.project
        }
        assertEquals(work.name, snapshot(work).session.saveTarget.savedRef!!.name)
        assertEquals(tree, snapshot(work).document.layerTree)
        assertEquals(initial.layers, snapshot(work).document.layers)
        assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = true, expectedSize = targetSize))

        if (anchorAtPose && mask != null) {
            // Reset only the Advanced Transform, not Options / Reset all edits.
            // The authored affine anchor stays, so its mask uses A after the photo returns to I.
            rule.openProTool("Layers")
            tag("pro-layer-0")
            rule.openProTool("Transform")
            val beforeReset = snapshot(work)
            tag("pro-advanced-transform-open")
            tag("pro-advanced-transform-reset")
            rule.waitUntil(15_000) {
                rule.onAllNodes(hasTestTag("pro-advanced-transform-apply") and isEnabled())
                    .fetchSemanticsNodes().size == 1
            }
            assertEquals(beforeReset.document, snapshot(work).document)
            assertEquals(beforeReset.session.history, snapshot(work).session.history)
            tag("pro-advanced-transform-apply")
            val reset = expected.copy(layers = expected.layers.map {
                if (it.layerId == photo.layerId) it.copy(advancedPrecision = null) else it
            })
            rule.waitUntil(15_000) {
                val history = work.session.value.history
                work.document.value == reset && history.undo.size == beforeReset.session.history.undo.size + 1 &&
                    history.undo.dropLast(1) == beforeReset.session.history.undo &&
                    history.undo.lastOrNull()?.document == expected && history.redo.isEmpty()
            }
            val resetSnapshot = snapshot(work)
            val resetPhoto = resetSnapshot.document.layers.single { it.layerId == photo.layerId }
            assertNull(resetPhoto.advancedPrecision)
            assertEquals(mask, resetPhoto.mask)
            assertEquals(pose, requireNotNull(resetPhoto.mask?.anchor).precision)
            assertEquals(expected.layerTree, resetSnapshot.document.layerTree)
            assertEquals(beforeReset.session.contentRevision + 1, resetSnapshot.session.contentRevision)
            assertEquals(beforeReset.session.sourceRevision, resetSnapshot.session.sourceRevision)
            assertEquals(beforeReset.session.saveTarget, resetSnapshot.session.saveTarget)
            assertNative(resetSnapshot.document)
            assertEquals(initialSamples, decodedSamples(resetSnapshot.document))
            val resetPixels = exportPng(work, owned, chooseFormat = false, expectedSize = targetSize)
            // At (82,60), I maps to source (.7890625,.4453125); the retained A anchor
            // reads authored (91.09375,57.90625), safely beyond every contour's right edge.
            val resetWitnesses = listOf(8 to 64, 40 to 64, 52 to 60, 82 to 60, 88 to 64,
                43 to 49, 73 to 75, 72 to 82, 64 to 68, 64 to 84, 42 to 64,
                42 to 87, 70 to 42, 64 to 105, 0 to 0)
            if (soft) {
                assertSoftPixels(resetPixels, affine = false)
                assertTrue((0 until 128 * 128).any { index ->
                    kotlin.math.abs(Color.alpha(expectedPixel(index % 128, index / 128)) -
                        Color.alpha(expectedPixel(index % 128, index / 128, affine = false))) > 14
                })
            } else {
                assertTrue(childVisible(82, 60) != childVisible(82, 60, affine = false))
                for ((x, y) in resetWitnesses) assertEquals("Retained affine anchor after pose Reset " + x + "," + y,
                    expectedPixel(x, y, affine = false), resetPixels[y * 128 + x])
            }
            assertTrue(resetWitnesses.any { (x, y) -> expectedPixel(x, y) != expectedPixel(x, y, affine = false) })
            history("Undo")
            rule.waitUntil(15_000) {
                work.document.value == expected &&
                    work.session.value.history.undo == beforeReset.session.history.undo &&
                    work.session.value.history.redo.singleOrNull()?.document == reset
            }
            assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = false, expectedSize = targetSize))
        }
        assertEquals(saved, ProStore.loadNamed(work.context, work.name))
        assertEquals(seed, ProStore.loadNamed(work.context, seedName))
        assertArrayEquals(originalBytes, bytes(work.photo))
        greenUri?.let { assertArrayEquals(requireNotNull(greenBytes), bytes(it)) }
    }

    private fun vectorBadge(size: ProPixelSize, x: Float, y: Float): ProLayer {
        fun id(index: Int) = "183aa000-0000-4000-8000-" + index.toString().padStart(12, '0')
        val corners = listOf(ProGeometryPoint(.125, .125), ProGeometryPoint(.875, .125),
            ProGeometryPoint(.875, .875), ProGeometryPoint(.125, .875))
        val path = ProCubicPath(id(2), id(1), size,
            listOf(ProCubicContour(id(3), true, corners.mapIndexed { index, point ->
                ProCubicNode(id(4 + index), point)
            })),
            ProVectorStyle(fillArgb = Color.CYAN))
        return ProLayer("", name = "Vector badge", kind = ProLayerKind.SHAPE,
            x = x, y = y, scale = .25f, layerId = id(1), cubicPath = path)
    }

    @Test fun imageSizeResamplesPhotosAndPreservesEditableCubicVectors() =
        verifyImageSizeResampling(grouped = true, includeVector = true)

    @Test fun imageSizeResamplesPhotosThroughEditableGroupMasks() =
        verifyImageSizeResampling(grouped = true, groupMasks = true)

    @Test fun imageSizeEnlargesEditableMaskedPhotosAndCubicVectors() =
        verifyImageSizeResampling(grouped = true, includeVector = true, groupMasks = true, enlarge = true)

    @Test fun imageSizeEnlargesAnEditableAnalyticPhotoMask() =
        verifyImageSizeResampling(grouped = false, enlarge = true, analyticMask = ProSelectionKind.RECTANGLE)

    @Test fun imageSizeDownsamplesAnEditableAnalyticPhotoMask() =
        verifyImageSizeResampling(grouped = false, analyticMask = ProSelectionKind.RECTANGLE)

    @Test fun imageSizeDownsamplesAnEditableEllipticPhotoMask() =
        verifyImageSizeResampling(grouped = false, analyticMask = ProSelectionKind.ELLIPSE)

    private fun verifyImageSizeResampling(
        grouped: Boolean, perspective: Boolean = false, includeVector: Boolean = false,
        groupMasks: Boolean = false, enlarge: Boolean = false, analyticMask: ProSelectionKind? = null,
        invertedMask: Boolean = false
    ) =
        withWork(sourceSize = ProPixelSize(256, 256)) { work, owned ->
            val mainBytes = bytes(work.photo)
            val sourceSize = ProPixelSize(256, 256)
            val groupedFreehand = grouped && analyticMask == ProSelectionKind.LASSO
            val fadedFreehand = groupedFreehand && !invertedMask
            val artboard = if (enlarge) ProPixelSize(64, 64) else sourceSize
            val targetSize = ProPixelSize(128, 128)
            val neighborSize = ProPixelSize(16, 16)
            val neighborUri = media("image-size-neighbor") { output ->
                val image = Bitmap.createBitmap(neighborSize.width, neighborSize.height, Bitmap.Config.ARGB_8888)
                try {
                    val pixels = IntArray(neighborSize.pixelCount.toInt()) { index ->
                        if (index % neighborSize.width < neighborSize.width / 2) Color.GREEN else Color.YELLOW
                    }
                    image.setPixels(pixels, 0, neighborSize.width, 0, 0, neighborSize.width, neighborSize.height)
                    check(image.compress(Bitmap.CompressFormat.PNG, 100, output))
                } finally { image.recycle() }
            }.also { owned += it }
            val neighborBytes = bytes(neighborUri)
            val overlapUri = if (fadedFreehand) media("freehand-overlap") { output ->
                val image = Bitmap.createBitmap(neighborSize.width, neighborSize.height, Bitmap.Config.ARGB_8888)
                try {
                    image.eraseColor(Color.GREEN)
                    check(image.compress(Bitmap.CompressFormat.PNG, 100, output))
                } finally { image.recycle() }
            }.also { owned += it } else null
            val overlapBytes = overlapUri?.let(::bytes)
            val overlap = overlapUri?.let { uri ->
                ProImageGeometry.recordImport(ProLayer(uri.toString(), name = "Independent green",
                    x = .5f, y = .53125f, scale = .125f).withNewLayerId(), neighborSize)
            }
            val original = ProMaskSource.open(work.context, work.photo, sourceSize.edge, sourceSize.pixelCount)
            original.bitmap.recycle()
            val main = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Main", x = .375f, scale = .75f,
                    originalIdentity = original.source).withNewLayerId(), sourceSize
            ).let { layer ->
                val masked = if (analyticMask == ProSelectionKind.LASSO) {
                    layer.copy(mask = ProToolMath.applySelection(ProSelection(analyticMask, points = listOf(
                        BrushPoint(.25f, .25f), BrushPoint(.75f, .25f), BrushPoint(.75f, .75f),
                        BrushPoint(.5f, .55f), BrushPoint(.25f, .75f)
                    ), inverted = invertedMask), layer, artboard.aspect))
                } else if (analyticMask != null) layer.copy(mask = ProToolMath.applySelection(ProSelection(
                    analyticMask, centerX = .5f, centerY = .5f, width = .5f, height = .5f
                ), layer, artboard.aspect)) else layer
                if (perspective) masked.copy(advancedPrecision = ProPrecisionTransform(
                    perspectiveX = .25, perspectiveY = -.125
                )) else masked
            }
            val neighbor = ProImageGeometry.recordImport(
                ProLayer(neighborUri.toString(), name = "Neighbor", x = .8125f, y = .75f,
                    scale = .125f).withNewLayerId(), neighborSize
            )
            val vector = if (includeVector) vectorBadge(artboard, .875f, .1875f) else null
            val base = ProDocument(background = ProBackground.TRANSPARENT, canvasSize = artboard)
            val roots = if (grouped) {
                val mainNode = ProLayerNode.Layer(requireNotNull(main.layerId))
                val neighborNode = ProLayerNode.Layer(requireNotNull(neighbor.layerId))
                val group = ProLayerNode.Group("d08a1200-6a2f-47a4-9864-b0378cbe5f7f", "Photo group",
                    listOfNotNull(mainNode, overlap?.let { ProLayerNode.Layer(requireNotNull(it.layerId)) }),
                    opacity = if (fadedFreehand) .5f else 1f)
                val photoRoot = if (groupMasks) {
                    val outerId = "d08a1200-6a2f-47a4-9864-b0378cbe5f80"
                    val aperture = ProGroupMask("d08a1200-6a2f-47a4-9864-b0378cbe5f81", outerId, artboard,
                        selection = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
                            ProSelectionShape.Rectangle(.125, .25, .6875, .875)))))
                    val paint = ProGroupMask("d08a1200-6a2f-47a4-9864-b0378cbe5f82", group.id, artboard,
                        coverage = ProMaskCoverage(listOf(ProMaskStroke(listOf(ProMaskPoint(.375f, .5f)), .08f, 0))),
                        placement = ProGroupMaskPlacement(linked = true))
                    ProLayerNode.Group(outerId, "Outer mask", listOf(group.copy(mask = paint)), mask = aperture)
                } else group
                val vectorNode = vector?.let { ProLayerNode.Layer(requireNotNull(it.layerId)) }
                ProLayerTree(listOfNotNull(photoRoot, neighborNode, vectorNode))
            } else if (analyticMask == ProSelectionKind.LASSO) {
                ProLayerTree(listOf(ProLayerNode.Layer(requireNotNull(main.layerId)),
                    ProLayerNode.Layer(requireNotNull(neighbor.layerId))))
            } else null
            val initial = base.copy(
                layers = listOfNotNull(main, overlap, neighbor, vector),
                sourceCanvasSetup = ProCanvasSetup.from(base),
                layerTree = roots
            )
            fun nativePhotoAt(size: ProPixelSize): ProDocument {
                val photo = ProImageGeometry.recordImport(
                    ProLayer("content://fixture/image-size").withNewLayerId(), size
                )
                val canvas = ProDocument(layers = listOf(photo), canvasSize = size)
                return canvas.copy(sourceCanvasSetup = ProCanvasSetup.from(canvas))
            }
            val testExportBudget = 1_000_000L
            if (analyticMask == ProSelectionKind.LASSO) {
                assertTrue(enlarge && perspective)
                assertTrue(ProMath.valid(initial))
                assertTrue(ProLayerPrecision.supportsPerspective(initial, main))
                val initialChange = ProImageSize.resize(initial, targetSize, testExportBudget)
                assertTrue(initialChange is ProCanvasExtentChange.Changed)
                assertEquals(initial.copy(canvasSize = targetSize),
                    (initialChange as ProCanvasExtentChange.Changed).document)
                val flat = initial.copy(layers = listOf(main, neighbor), layerTree = null)
                val flatChange = ProImageSize.resize(flat, targetSize, testExportBudget)
                assertTrue(flatChange is ProCanvasExtentChange.Changed)
                assertEquals(flat.copy(canvasSize = targetSize),
                    (flatChange as ProCanvasExtentChange.Changed).document)
                val root = flat.copy(layerTree = ProLayerTree(listOf(
                    ProLayerNode.Layer(requireNotNull(main.layerId)),
                    ProLayerNode.Layer(requireNotNull(neighbor.layerId)))))
                assertTrue(ProImageSize.resize(root, targetSize, testExportBudget) is ProCanvasExtentChange.Changed)

                val group = ProLayerNode.Group("d08a1200-6a2f-47a4-9864-b0378cbe5f83", "Freehand group",
                    listOf(ProLayerNode.Layer(requireNotNull(main.layerId))))
                fun groupedWith(owner: ProLayerNode.Group) = flat.copy(layerTree = ProLayerTree(listOf(owner,
                    ProLayerNode.Layer(requireNotNull(neighbor.layerId)))))
                val direct = groupedWith(group)
                assertTrue(ProMath.valid(direct))
                assertTrue(ProLayerPrecision.supportsPerspective(direct, main))
                val directChange = ProImageSize.resize(direct, targetSize, testExportBudget)
                assertTrue(directChange is ProCanvasExtentChange.Changed)
                assertEquals(direct.copy(canvasSize = targetSize),
                    (directChange as ProCanvasExtentChange.Changed).document)
                // The former nested refusal is now a bounded two-level admission.
                // Its existing native hard form stays canonical 107; Pass Through still refuses enlargement.
                val nested = groupedWith(ProLayerNode.Group("d08a1200-6a2f-47a4-9864-b0378cbe5f84",
                    "Outer Freehand group", listOf(group)))
                assertTrue(ProMath.valid(nested))
                assertTrue(ProLayerPrecision.supportsPerspective(nested, main))
                assertEquals(ProCanvasExtentChange.Changed(nested.copy(canvasSize = targetSize)),
                    ProImageSize.resize(nested, targetSize, testExportBudget))
                val nestedWire = ProStore.encode(nested)
                assertEquals(107, JSONObject(nestedWire).getInt("version"))
                assertEquals(nested, ProStore.decode(nestedWire))
                assertEquals(nestedWire, ProStore.encode(requireNotNull(ProStore.decode(nestedWire))))
                val pass = groupedWith(group.copy(compositing = ProGroupCompositing.PASS_THROUGH))
                assertTrue(ProMath.valid(pass))
                assertTrue(ProLayerPrecision.supportsPerspective(pass, main))
                assertTrue(ProImageSize.resize(pass, targetSize, testExportBudget)
                    is ProCanvasExtentChange.Declined)
                val composition = ProGroupMask("d08a1200-6a2f-47a4-9864-b0378cbe5f85", group.id, artboard,
                    ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
                        ProSelectionShape.Rectangle(0.0, 0.0, .75, 1.0)))))
                val groupMasked = groupedWith(group.copy(mask = composition))
                // An independent parent mask now uses v140 rather than an invalid native form.
                assertTrue(ProMath.valid(groupMasked))
                assertTrue(ProLayerPrecision.supportsPerspective(groupMasked, main))
                assertEquals(ProCanvasExtentChange.Changed(groupMasked.copy(canvasSize = targetSize)),
                    ProImageSize.resize(groupMasked, targetSize, testExportBudget))
                val maskedWire = ProStore.encode(groupMasked)
                assertEquals(140, JSONObject(maskedWire).getInt("version"))
                assertEquals(groupMasked, ProStore.decode(maskedWire))
                assertEquals(maskedWire, ProStore.encode(requireNotNull(ProStore.decode(maskedWire))))
                for (version in 1..139) assertNull(
                    ProStore.decode(JSONObject(maskedWire).put("version", version).toString()))
                val clipped = flat.copy(layerTree = ProLayerTree(listOf(
                    ProLayerNode.Layer(requireNotNull(main.layerId)),
                    ProLayerNode.Layer(requireNotNull(neighbor.layerId), clippingBase = main.layerId))))
                assertTrue(ProMath.valid(clipped))
                assertTrue(ProLayerPrecision.supportsPerspective(clipped, main))
                assertTrue(ProImageSize.resize(clipped, targetSize, testExportBudget) is ProCanvasExtentChange.Declined)
                val mask = requireNotNull(main.mask)
                val rectangle = mask.copy(kind = ProSelectionKind.RECTANGLE, points = emptyList(),
                    centerX = .5f, centerY = .5f, width = .5f, height = .5f)
                for (contour in listOf(mask, rectangle)) {
                    val hardPhoto = main.copy(mask = contour)
                    val hard = root.copy(layers = listOf(hardPhoto, neighbor))
                    assertTrue(ProMath.valid(hard))
                    assertTrue(ProLayerPrecision.supportsPerspective(hard, hardPhoto))
                    assertTrue(ProImageSize.resize(hard, targetSize, testExportBudget) is ProCanvasExtentChange.Changed)
                    // Both root contours now resample with Feather; Canvas extent still
                    // refuses the same valid projections without changing physical sampling.
                    val softPhoto = hardPhoto.copy(mask = contour.copy(feather = .05f))
                    val soft = root.copy(layers = listOf(softPhoto, neighbor))
                    assertTrue(ProMath.valid(soft))
                    assertTrue(ProMath.valid(soft.copy(canvasSize = targetSize)))
                    assertTrue(ProLayerPrecision.supportsPerspective(soft, softPhoto))
                    val softChange = ProImageSize.resize(soft, targetSize, testExportBudget)
                    assertTrue(softChange is ProCanvasExtentChange.Changed)
                    assertEquals(soft.copy(canvasSize = targetSize),
                        (softChange as ProCanvasExtentChange.Changed).document)
                    assertFalse(ProCanvasExtent.supportsLayers(soft))
                    assertTrue(ProCanvasExtent.resize(soft, targetSize, testExportBudget) is ProCanvasExtentChange.Declined)
                }
                val larger = root.copy(canvasSize = sourceSize)
                assertTrue(ProImageSize.downsample(larger, targetSize, testExportBudget) is ProCanvasExtentChange.Declined)
                val unmasked = larger.copy(layers = listOf(main.copy(mask = null), neighbor))
                assertTrue(ProImageSize.downsample(unmasked, targetSize, testExportBudget) is ProCanvasExtentChange.Changed)
                if (groupedFreehand) {
                    // A projected leaf requires one full-artboard isolated scratch. Check
                    // both sides of the actual 32MiB cap without decoding or allocating them.
                    val fits = ProPixelSize(2896, 2896)
                    val exceeds = ProPixelSize(2897, 2897)
                    val cap = 32L * 1024 * 1024
                    assertTrue(fits.pixelCount * 4 <= cap && exceeds.pixelCount * 4 > cap)
                    assertTrue(ProMath.valid(direct.copy(canvasSize = fits)))
                    assertTrue(ProMath.valid(direct.copy(canvasSize = exceeds)))
                    assertTrue(ProRaster.supportsGroupComposition(direct, fits))
                    assertFalse(ProRaster.supportsGroupComposition(direct, exceeds))
                    val admitted = ProImageSize.resize(direct, fits, 24_000_000L)
                    assertTrue(admitted is ProCanvasExtentChange.Changed)
                    assertEquals(direct.copy(canvasSize = fits),
                        (admitted as ProCanvasExtentChange.Changed).document)
                    assertEquals(ProCanvasExtentChange.Declined("These dimensions exceed the group rendering budget."),
                        ProImageSize.resize(direct, exceeds, 24_000_000L))
                    assertEquals(ProCanvasExtentChange.Declined("These dimensions exceed the full-size export limit on this device."),
                        ProImageSize.resize(direct, targetSize, targetSize.pixelCount - 1))
                    assertEquals(ProCanvasExtentChange.Declined("These dimensions exceed the full-size export limit on this device."),
                        ProImageSize.resize(direct, ProPixelSize(4097, 4097), 24_000_000L))
                }
            }
            assertFalse(ProImageSize.canDownsample(nativePhotoAt(ProPixelSize(64, 64)), testExportBudget))
            assertFalse(ProImageSize.canDownsample(nativePhotoAt(ProPixelSize(257, 256)), testExportBudget))
            if (analyticMask != null && !enlarge) {
                fun narrow(x: Float, y: Float, diameter: Float = 2f): ProDocument {
                    val aperture = ProSelection(analyticMask, centerX = x, centerY = y,
                        width = diameter / artboard.width, height = diameter / artboard.height)
                    val ownedMask = ProToolMath.applySelection(aperture, main, artboard.aspect)
                    return initial.copy(layers = listOf(main.copy(mask = ownedMask), neighbor))
                }
                val corner = narrow(10.5f / artboard.width, 41.5f / artboard.height)
                val cornerResize = ProImageSize.downsample(corner, targetSize, testExportBudget)
                assertTrue(cornerResize is ProCanvasExtentChange.Changed)
                assertEquals(corner.copy(canvasSize = targetSize), (cornerResize as ProCanvasExtentChange.Changed).document)
                val outsidePhoto = narrow(.95f, .95f)
                assertTrue(ProImageSize.downsample(outsidePhoto, targetSize, testExportBudget) is ProCanvasExtentChange.Declined)
                if (analyticMask == ProSelectionKind.ELLIPSE) {
                    val onlyBoundsIntersect = narrow(195.3f / artboard.width, 227.3f / artboard.height, 10f)
                    assertTrue(ProImageSize.downsample(onlyBoundsIntersect, targetSize, testExportBudget)
                        is ProCanvasExtentChange.Declined)
                }

                fun dimGroup(rightX: Float): ProDocument {
                    fun dimLayer(x: Float): ProLayer {
                        val layer = ProImageGeometry.recordImport(
                            main.withNewLayerId().copy(opacity = 1f / 255f), sourceSize
                        )
                        return layer.copy(mask = ProToolMath.applySelection(ProSelection(analyticMask,
                            centerX = x, centerY = .5f, width = .2f, height = .2f), layer, artboard.aspect))
                    }
                    val layers = listOf(dimLayer(.2f), dimLayer(rightX))
                    val leaves = layers.map { ProLayerNode.Layer(requireNotNull(it.layerId)) }
                    return initial.copy(layers = layers,
                        layerTree = ProLayerTree(listOf(ProLayerNode.Group(java.util.UUID.randomUUID().toString(),
                            "Dim masked photos", leaves, opacity = .3f))))
                }
                val disjoint = dimGroup(.48f)
                val overlapping = dimGroup(.24f)
                assertTrue(ProMath.valid(disjoint))
                assertTrue(ProMath.valid(overlapping))
                val disjointResult = ProImageSize.downsample(disjoint, targetSize, testExportBudget)
                val overlappingResult = ProImageSize.downsample(overlapping, targetSize, testExportBudget)
                assertTrue(disjointResult.toString(), disjointResult is ProCanvasExtentChange.Declined)
                assertTrue(overlappingResult.toString(), overlappingResult is ProCanvasExtentChange.Changed)
            }
            if (groupMasks) {
                val tree = requireNotNull(roots)
                val outer = tree.roots.first() as ProLayerNode.Group
                val mask = requireNotNull(outer.mask)
                val concealed = requireNotNull(tree.groupMask(outer.id, mask.copy(selection = null, inverted = true)))
                assertFalse(ProImageSize.canDownsample(initial.copy(layerTree = concealed), testExportBudget))
                if (enlarge) {
                    val groupOnly = initial.copy(layers = initial.layers.map { layer ->
                        if (layer.layerId == neighbor.layerId) layer.copy(visible = false) else layer
                    })
                    assertTrue(ProImageSize.resize(groupOnly, targetSize, testExportBudget) is ProCanvasExtentChange.Changed)
                    val corner = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
                        ProSelectionShape.Rectangle(0.0, .1328125, .03125, .1640625))))
                    val narrow = requireNotNull(tree.groupMask(outer.id, mask.copy(selection = corner)))
                    val narrowChange = ProImageSize.resize(groupOnly.copy(layerTree = narrow), targetSize, testExportBudget)
                    assertTrue(narrowChange is ProCanvasExtentChange.Changed)
                    assertEquals(narrow, (narrowChange as ProCanvasExtentChange.Changed).document.layerTree)
                    val hidden = groupOnly.copy(layers = groupOnly.layers.map { layer ->
                        if (layer.kind == ProLayerKind.IMAGE) layer.copy(visible = false) else layer
                    })
                    assertTrue(ProImageSize.resize(hidden, targetSize, testExportBudget) is ProCanvasExtentChange.Declined)
                }
            }

            val neutral = requireNotNull(ProImageGeometry.reset(initial))
            val seedName = "${work.name} seed"
            assertTrue(ProStore.save(work.context, seedName, initial, neutral))
            val originalNamed = requireNotNull(ProStore.loadNamed(work.context, seedName))
            if (groupedFreehand) assertTrue(work.name.length <= 28 && seedName.length <= 28)
            option("Open project…")
            tapText(seedName, scroll = true)
            rule.waitUntil(15_000) { work.document.value == initial && work.session.value.saveTarget.savedRef?.name == seedName }
            waitForEditableCanvas()

            if (groupedFreehand) {
                // Two actual Group visibility edits create a nonempty prefix and restore
                // the exact source before reviewing the Image Size operation.
                val groupId = (requireNotNull(roots).roots.first() as ProLayerNode.Group).id
                val setup = snapshot(work)
                for (visible in listOf(false, true)) {
                    rule.openProTool("Layers")
                    tag("pro-group-" + groupId)
                    val prior = snapshot(work)
                    tag("pro-group-visibility")
                    rule.waitUntil(15_000) {
                        val current = work.document.value.layerTree!!.node(groupId) as ProLayerNode.Group
                        val history = work.session.value.history
                        current.visible == visible &&
                            history.undo.size == prior.session.history.undo.size + 1 &&
                            history.undo.lastOrNull()?.document == prior.document &&
                            history.undo.dropLast(1) == prior.session.history.undo && history.redo.isEmpty()
                    }
                }
                val prepared = snapshot(work)
                assertEquals(initial, prepared.document)
                assertEquals(setup.session.history.undo.size + 2, prepared.session.history.undo.size)
                assertEquals(setup.session.history.undo, prepared.session.history.undo.dropLast(2))
                assertEquals(setup.session.saveTarget, prepared.session.saveTarget)
                assertEquals(setup.session.sourceRevision, prepared.session.sourceRevision)
            }

            fun sourceSamples(document: ProDocument): Map<String, ProPixelSize> {
                val size = requireNotNull(document.canvasSize)
                val samples = mutableMapOf<String, ProPixelSize>()
                ProRaster.renderWithLoader(document, size.width, size.height, preview = false) { layer, edge, pixels ->
                    ProMaskSource.open(work.context, Uri.parse(layer.uri), edge, pixels, layer.originalIdentity).bitmap.also {
                        samples[layer.uri] = ProPixelSize(it.width, it.height)
                    }
                }.recycle()
                return samples
            }

            rule.openProTool("Canvas")
            val before = snapshot(work)
            if (groupedFreehand) assertTrue(before.session.history.undo.isNotEmpty())
            tag("pro-image-size")
            val width = rule.onNodeWithTag("pro-image-size-width")
            val height = rule.onNodeWithTag("pro-image-size-height")
            width.performTextReplacement("128")
            height.performTextReplacement("96")
            tapText("Apply image size")
            waitText("Keep the current width-to-height ratio.")
            tapText("Cancel")
            assertEquals(before.document, snapshot(work).document)
            assertEquals(before.session.history, snapshot(work).session.history)
            if (groupedFreehand) {
                assertEquals(before.session.contentRevision, snapshot(work).session.contentRevision)
                assertEquals(before.session.sourceRevision, snapshot(work).session.sourceRevision)
                assertEquals(before.session.saveTarget, snapshot(work).session.saveTarget)
            }

            if (analyticMask == ProSelectionKind.LASSO) {
                // Cancel a valid enlargement draft as well as the rejected ratio above.
                tag("pro-image-size")
                width.performTextReplacement("128")
                height.performTextReplacement("128")
                tapText("Cancel")
                val cancelled = snapshot(work)
                assertEquals(before.document, cancelled.document)
                assertEquals(before.session.history, cancelled.session.history)
                assertEquals(before.session.contentRevision, cancelled.session.contentRevision)
                assertEquals(before.session.sourceRevision, cancelled.session.sourceRevision)
                assertEquals(before.session.saveTarget, cancelled.session.saveTarget)
            }

            tag("pro-image-size")
            width.performTextReplacement("128")
            height.performTextReplacement("128")
            tapText("Apply image size")
            val expected = initial.copy(canvasSize = targetSize)
            rule.waitUntil(15_000) {
                val history = work.session.value.history
                work.document.value == expected &&
                    history.undo.size == before.session.history.undo.size + 1 &&
                    history.undo.lastOrNull()?.document == initial &&
                    history.undo.dropLast(1) == before.session.history.undo && history.redo.isEmpty()
            }
            val resized = snapshot(work)
            assertEquals(before.session.history.undo.size + 1, resized.session.history.undo.size)
            assertEquals(initial, resized.session.history.undo.last().document)
            assertEquals(before.session.history.undo, resized.session.history.undo.dropLast(1))
            assertTrue(resized.session.history.redo.isEmpty())
            assertEquals(before.session.saveTarget, resized.session.saveTarget)
            assertEquals(before.session.sourceRevision, resized.session.sourceRevision)
            if (analyticMask == ProSelectionKind.LASSO) {
                assertEquals(expected, resized.document)
                assertEquals(initial.layers, resized.document.layers)
                assertEquals(before.session.contentRevision + 1, resized.session.contentRevision)
            }
            if (groupedFreehand) {
                assertSame(before.document.layers, resized.document.layers)
                assertSame(before.document.layerTree, resized.document.layerTree)
                val previousGroup = before.document.layerTree!!.roots.first() as ProLayerNode.Group
                val currentGroup = resized.document.layerTree!!.roots.first() as ProLayerNode.Group
                assertEquals(previousGroup, currentGroup)
                assertEquals(previousGroup.children, currentGroup.children)
                assertEquals(previousGroup.opacity, currentGroup.opacity, 0f)
                assertNull(currentGroup.mask)
                assertEquals(before.document.layerTree!!.paintOrder, resized.document.layerTree!!.paintOrder)
                val currentPhoto = resized.document.layers.first()
                assertEquals(main.layerId, currentPhoto.layerId)
                assertEquals(main.sourcePlacement, currentPhoto.sourcePlacement)
                assertEquals(main.originalIdentity, currentPhoto.originalIdentity)
                assertEquals(main.sourceSize, currentPhoto.sourceSize)
                assertEquals(main.advancedPrecision, currentPhoto.advancedPrecision)
                assertEquals(main.mask, currentPhoto.mask)
                assertEquals(main.mask!!.anchor, currentPhoto.mask!!.anchor)
                assertEquals(main.mask!!.points, currentPhoto.mask!!.points)
                assertEquals(before.document.sourceCanvasSetup, resized.document.sourceCanvasSetup)
                assertEquals(JSONObject(ProStore.encode(initial)).getInt("version"),
                    JSONObject(ProStore.encode(resized.document)).getInt("version"))
            }
            // The projective corner stretch needs 178 samples at 128 × 128 for this pose.
            val targetSamples = if (perspective) ProPixelSize(178, 178) else ProPixelSize(125, 125)
            val beforeSamples = sourceSamples(initial)
            if (enlarge) {
                assertTrue(requireNotNull(beforeSamples[main.uri]).pixelCount < targetSamples.pixelCount)
                assertEquals(neighborSize, beforeSamples[neighbor.uri])
            } else {
                val fullSamples = if (perspective) ProPixelSize(256, 256) else ProPixelSize(250, 250)
                assertEquals(mapOf(main.uri to fullSamples, neighbor.uri to neighborSize), beforeSamples)
            }
            val expectedSamples = mutableMapOf(main.uri to targetSamples, neighbor.uri to neighborSize)
            overlap?.let {
                assertEquals(neighborSize, beforeSamples[it.uri])
                expectedSamples[it.uri] = neighborSize
            }
            assertEquals(expectedSamples, sourceSamples(expected))

            val pixels = exportPng(work, owned, chooseFormat = true, expectedSize = targetSize)
            val expectedRed = if (fadedFreehand) Color.argb(128, 255, 0, 0) else RED
            val expectedBlue = if (fadedFreehand) Color.argb(128, 0, 0, 255) else BLUE
            if (groupMasks) {
                assertEquals(Color.TRANSPARENT, pixels[64 * 128 + 12])
                assertEquals(RED, pixels[64 * 128 + 32])
                assertEquals(Color.TRANSPARENT, pixels[64 * 128 + 48])
            } else if (analyticMask == ProSelectionKind.LASSO) {
                // Invert the authored homography independently at output pixel centers:
                // d = 1 - (.25 * (x + .5 - 48) - .125 * (y + .5 - 64)) / 96.
                // The authored point is (48 + dx/d, 64 + dy/d), in 128-pixel coordinates.
                // Photo bounds before projection are x=0..96, y=16..112; x=48
                // separates red from blue. These witnesses are away from contour edges.
                assertEquals(if (invertedMask) Color.TRANSPARENT else expectedRed, pixels[64 * 128 + 40])
                assertEquals(if (invertedMask) Color.TRANSPARENT else expectedBlue, pixels[48 * 128 + 64])
                // (64,84) maps to (64.773,84.839): deep in the concave notch,
                // with photo coordinates (.675,.717). Conceal reveals the blue source.
                assertEquals(if (invertedMask) expectedBlue else Color.TRANSPARENT, pixels[84 * 128 + 64])
                // (85,34) maps to (91.406,29.854), above the authored y=32 edge.
                // Photo coordinates (.952,.144) remain in the blue source. An unprojected
                // contour would cover that pixel, giving the opposite Conceal result.
                assertEquals(if (invertedMask) expectedBlue else Color.TRANSPARENT, pixels[34 * 128 + 85])
                // (12,64) maps to (15.524,64.457), outside the contour in the red source.
                assertEquals(if (invertedMask) expectedRed else Color.TRANSPARENT, pixels[64 * 128 + 12])
                assertEquals(main.mask, resized.document.layers.first().mask)
                assertEquals(main.advancedPrecision, resized.document.layers.first().advancedPrecision)
            } else if (analyticMask != null) {
                assertEquals(Color.TRANSPARENT, pixels[64 * 128 + 12])
                assertEquals(RED, pixels[64 * 128 + 40])
                assertEquals(Color.TRANSPARENT, pixels[24 * 128 + 80])
                assertEquals(main.mask, resized.document.layers.first().mask)
                if (perspective) {
                    assertEquals(main.advancedPrecision, resized.document.layers.first().advancedPrecision)
                    // At output pixel (36,40), the inverse projective pose gives an authored
                    // point inside the rectangle but outside the ellipse (squared radius > 1.2).
                    assertEquals(if (analyticMask == ProSelectionKind.RECTANGLE) RED else Color.TRANSPARENT,
                        pixels[40 * 128 + 36])
                }
            } else {
                assertEquals(RED, pixels[64 * 128 + 12])
            }
            // The projected Freehand contains (80,64), so Conceal removes this blue sample.
            assertEquals(if (invertedMask) Color.TRANSPARENT else expectedBlue, pixels[64 * 128 + 80])
            if (fadedFreehand) {
                // The independent 16px green child occupies x=56..72, y=60..76.
                // (64,64) also belongs to the projected photo's Reveal contour:
                // composing both opaque children before half Group opacity gives alpha128;
                // half-opacity children composed separately would instead give alpha192.
                assertEquals(Color.argb(128, 0, 255, 0), pixels[64 * 128 + 64])
                // (64,74) maps near (64.998,74.817), outside the photo's concave contour.
                // Its green remains present because that mask belongs only to the photo.
                assertEquals(Color.argb(128, 0, 255, 0), pixels[74 * 128 + 64])
            }
            assertEquals(Color.GREEN, pixels[96 * 128 + 99])
            assertEquals(Color.YELLOW, pixels[96 * 128 + 108])
            assertEquals(Color.TRANSPARENT, pixels[64 * 128 + 100])
            assertEquals(if (includeVector) Color.CYAN else Color.TRANSPARENT, pixels[24 * 128 + 112])
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == initial }
            if (analyticMask == ProSelectionKind.LASSO) {
                rule.waitUntil(15_000) {
                    work.session.value.history.undo == before.session.history.undo &&
                        work.session.value.history.redo.singleOrNull()?.document == expected &&
                        work.session.value.contentRevision == resized.session.contentRevision + 1
                }
                assertEquals(before.session.sourceRevision, snapshot(work).session.sourceRevision)
            }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == expected }
            if (analyticMask == ProSelectionKind.LASSO) {
                rule.waitUntil(15_000) {
                    work.session.value.history.undo == resized.session.history.undo &&
                        work.session.value.history.redo.isEmpty() &&
                        work.session.value.contentRevision == resized.session.contentRevision + 2
                }
                assertEquals(before.session.sourceRevision, snapshot(work).session.sourceRevision)
            }

            option("Save project as…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(expected, saved.content.document)
            assertEquals(roots, saved.content.document.layerTree)
            assertEquals(neutral, saved.content.resetDocument)
            if (groupedFreehand) {
                assertEquals(work.name, saved.project.name)
                assertEquals(originalNamed, ProStore.loadNamed(work.context, seedName))
            }
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) { work.document.value == expected && work.session.value.saveTarget.savedRef == saved.project }
            assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = true, expectedSize = targetSize))
            if (groupedFreehand) {
                assertEquals(roots, snapshot(work).document.layerTree)
                assertEquals(originalNamed, ProStore.loadNamed(work.context, seedName))
            }

            rule.openProTool("Layers")
            tapText("+ Add layer", scroll = true)
            tapText("Shape layer", scroll = true)
            rule.waitUntil(15_000) {
                work.document.value.layers.size == expected.layers.size + 1 &&
                    work.document.value.layers.any { it.kind == ProLayerKind.SHAPE }
            }
            rule.openProTool("Canvas")
            rule.onNodeWithTag("pro-image-size").assertDoesNotExist()
            assertEquals(targetSize, snapshot(work).document.canvasSize)
            assertArrayEquals(mainBytes, bytes(work.photo))
            assertArrayEquals(neighborBytes, bytes(neighborUri))
            overlapUri?.let { assertArrayEquals(requireNotNull(overlapBytes), bytes(it)) }
            if (grouped && !includeVector && !groupMasks) {
                verifyFadedGroupImageSize(work, owned, initial, ::sourceSamples)
            }
        }

    private fun verifyFadedGroupImageSize(
        work: Work, owned: MutableList<Uri>, original: ProDocument,
        sourceSamples: (ProDocument) -> Map<String, ProPixelSize>
    ) {
        val sourceSize = requireNotNull(original.canvasSize)
        val targetSize = ProPixelSize(128, 128)
        val (main, neighbor) = original.layers
        val small = requireNotNull(neighbor.sourceSize)
        val uri = media("image-size-overlap") { output ->
            val bitmap = Bitmap.createBitmap(small.width, small.height, Bitmap.Config.ARGB_8888)
            try {
                val pixels = IntArray(small.pixelCount.toInt()) {
                    if (it % small.width < small.width / 2) Color.GREEN else Color.argb(128, 0, 255, 0)
                }
                bitmap.setPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            } finally { bitmap.recycle() }
        }.also { owned += it }
        val overlap = ProImageGeometry.recordImport(
            ProLayer(uri.toString(), name = "Overlapping photo", scale = .125f).withNewLayerId(), small)
        val roots = requireNotNull(original.layerTree).roots
        val group = roots.first() as ProLayerNode.Group
        val faded = group.copy(opacity = .5f, children = group.children + ProLayerNode.Layer(requireNotNull(overlap.layerId)))
        val initial = original.copy(layers = listOf(main, overlap, neighbor),
            layerTree = ProLayerTree(listOf(faded, roots.last())))
        val sourceBytes = initial.layers.map { Uri.parse(it.uri) }.associateWith(::bytes)
        val neutral = requireNotNull(ProImageGeometry.reset(initial))
        val name = work.name + " fade"
        assertTrue(ProStore.save(work.context, name, initial, neutral))
        fun reopen(expected: ProDocument) {
            val saved = requireNotNull(ProStore.loadNamed(work.context, name))
            assertEquals(expected, saved.content.document)
            assertEquals(neutral, saved.content.resetDocument)
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            option("Open project…")
            tapText(name, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == expected && work.session.value.saveTarget.savedRef == saved.project
            }
            waitForEditableCanvas()
        }
        fun checkPixels(pixels: IntArray, size: ProPixelSize) {
            val factor = size.width / targetSize.width
            fun at(x: Int, y: Int) = pixels[(y * factor) * size.width + x * factor]
            assertEquals(Color.argb(128, 255, 0, 0), at(12, 64))
            assertEquals(Color.argb(128, 0, 0, 255), at(80, 64))
            // Both children cover these pixels. Their composed group contributes half opacity once.
            assertEquals(Color.argb(128, 0, 255, 0), at(60, 64))
            val mix = at(68, 64)
            assertEquals(128, Color.alpha(mix))
            assertEquals(0, Color.red(mix))
            assertTrue(Color.green(mix) in 126..130 && Color.blue(mix) in 125..129)
            assertEquals(Color.GREEN, at(99, 96))
            assertEquals(Color.YELLOW, at(108, 96))
            assertEquals(Color.TRANSPARENT, at(100, 64))
        }
        reopen(initial)
        val priorPixels = exportPng(work, owned, chooseFormat = true, expectedSize = sourceSize)
        checkPixels(priorPixels, sourceSize)
        assertEquals(mapOf(main.uri to ProPixelSize(250, 250), overlap.uri to small, neighbor.uri to small), sourceSamples(initial))

        rule.openProTool("Canvas")
        val before = snapshot(work)
        fun enterSize() {
            rule.onNodeWithTag("pro-image-size-width").performTextReplacement("128")
            rule.onNodeWithTag("pro-image-size-height").performTextReplacement("128")
        }
        tag("pro-image-size")
        enterSize()
        val staleApply = requireNotNull(rule.onNodeWithText("Apply image size", substring = false).fetchSemanticsNode()
            .config[SemanticsActions.OnClick].action)
        tapText("Cancel")
        tag("pro-image-size")
        rule.runOnIdle { staleApply() }
        rule.runOnIdle {
            assertEquals(initial, work.document.value)
            assertEquals(before.session.history, work.session.value.history)
        }
        enterSize()
        tapText("Apply image size")
        val expected = initial.copy(canvasSize = targetSize)
        rule.waitUntil(15_000) { work.document.value == expected }
        val after = snapshot(work)
        assertEquals(before.session.saveTarget, after.session.saveTarget)
        assertEquals(before.session.sourceRevision, after.session.sourceRevision)
        assertEquals(before.session.contentRevision + 1, after.session.contentRevision)
        assertEquals(before.session.selectedLayer, after.session.selectedLayer)
        assertEquals(before.session.history.undo.size + 1, after.session.history.undo.size)
        assertEquals(initial, after.session.history.undo.last().document)
        val wire = ProStore.encode(expected)
        assertEquals(49, JSONObject(wire).getInt("version"))
        assertEquals(expected, ProStore.decode(wire))
        assertEquals(mapOf(main.uri to ProPixelSize(125, 125), overlap.uri to small, neighbor.uri to small), sourceSamples(expected))
        val pixels = exportPng(work, owned, chooseFormat = false, expectedSize = targetSize)
        checkPixels(pixels, targetSize)
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == initial }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == expected }
        option("Save project")
        rule.waitUntil(15_000) {
            val saved = ProStore.loadNamed(work.context, name)
            saved != null && saved.content.document == expected && work.session.value.saveTarget.savedRef == saved.project
        }
        reopen(expected)
        assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = true, expectedSize = targetSize))
        sourceBytes.forEach { (source, payload) -> assertArrayEquals(payload, bytes(source)) }
    }

    @Test fun paintedAndAnalyticMaskBindingsUseTheSameAffineAsPhotoHitTesting() {
        val size = ProPixelSize(EDGE, EDGE)
        val ordinary = ProImageGeometry.recordImport(
            ProLayer("content://fixture/advanced-affine").withNewLayerId(), size
        )
        val advanced = ordinary.copy(advancedPrecision = POSE)
        val hit = requireNotNull(ProMath.canvasToImageNormalized(advanced, EDGE, EDGE, BrushPoint(.625f, .3125f)))
        assertEquals(.59375f, hit.x, .00001f)
        assertEquals(.25f, hit.y, .00001f)
        assertNull(ProMath.canvasToImageNormalized(advanced, EDGE, EDGE, BrushPoint(.20f, .50f)))
        val painted = requireNotNull(ProPaintedMaskProjection(advanced, EDGE, EDGE).pointAt(40f, 20f))
        assertEquals(hit.x, painted.x, .00001f)
        assertEquals(hit.y, painted.y, .00001f)

        val selection = ProSelection(ProSelectionKind.RECTANGLE)
        val authored = ProToolMath.applySelection(selection, advanced, 1f)
        val anchor = requireNotNull(authored.anchor)
        assertEquals(POSE, anchor.precision)
        val same = floatArrayOf(40f, 20f).also {
            ProToolMath.maskTransform(anchor, advanced, EDGE, EDGE).mapPoints(it)
        }
        assertArrayEquals(floatArrayOf(40f, 20f), same, .00001f)
        val afterReset = floatArrayOf(40f, 20f).also {
            ProToolMath.maskTransform(anchor, ordinary, EDGE, EDGE).mapPoints(it)
        }
        assertArrayEquals(floatArrayOf(38f, 16f), afterReset, .00001f)
        val maskOnlyAdvanced = ProDocument(layers = listOf(ordinary.copy(mask = authored)))
        val encoded = ProStore.encode(maskOnlyAdvanced)
        assertEquals(20, JSONObject(encoded).getInt("version"))
        assertEquals(maskOnlyAdvanced, ProStore.decode(encoded))
    }


    @Test fun imageSizeDownsamplesRootRectangleFeatherWithEditablePixelsAndReopen() =
        verifyRootFeatherImageSize(ProSelectionKind.RECTANGLE)

    @Test fun imageSizeDownsamplesRootEllipseFeatherWithEditablePixelsAndReopen() =
        verifyRootFeatherImageSize(ProSelectionKind.ELLIPSE)

    @Test fun imageSizeDownsamplesRootInvertedRectangleFeatherWithEditablePixelsAndReopen() =
        verifyRootFeatherImageSize(ProSelectionKind.RECTANGLE, inverted = true)

    @Test fun imageSizeDownsamplesRootInvertedEllipseFeatherWithEditablePixelsAndReopen() =
        verifyRootFeatherImageSize(ProSelectionKind.ELLIPSE, inverted = true)

    private fun verifyRootFeatherImageSize(kind: ProSelectionKind, inverted: Boolean = false) =
        withWork(sourceSize = ProPixelSize(256, 256)) { work, owned ->
            require(kind == ProSelectionKind.RECTANGLE || kind == ProSelectionKind.ELLIPSE)
            val originalBytes = bytes(work.photo)
            val sourceSize = ProPixelSize(256, 256)
            val targetSize = ProPixelSize(128, 128)
            val original = ProMaskSource.open(work.context, work.photo, sourceSize.edge, sourceSize.pixelCount)
            assertEquals(sourceSize, ProPixelSize(original.bitmap.width, original.bitmap.height))
            original.bitmap.recycle()
            val imported = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Feathered source", x = .375f, scale = .75f,
                    opacity = 128f / 255f, originalIdentity = original.source).withNewLayerId(), sourceSize
            )
            val mask = ProToolMath.applySelection(ProSelection(kind, centerX = .5f, centerY = .5f,
                width = .5f, height = .5f, feather = .05f, inverted = inverted), imported, 1f)
            assertNotNull(mask.anchor)
            val photo = imported.copy(mask = mask)
            val canvas = ProDocument(layers = listOf(photo), background = ProBackground.TRANSPARENT,
                canvasSize = sourceSize, sourceAspectRatio = 1f,
                layerTree = ProLayerTree(listOf(ProLayerNode.Layer(requireNotNull(photo.layerId)))))
            val initial = canvas.copy(sourceCanvasSetup = ProCanvasSetup.from(canvas))
            assertTrue(ProMath.valid(initial))
            val expected = initial.copy(canvasSize = targetSize)
            assertEquals(ProCanvasExtentChange.Changed(expected), ProImageSize.resize(initial, targetSize, 1_000_000L))
            val neutral = requireNotNull(ProImageGeometry.reset(initial))
            val seedName = "${work.name} seed"
            assertTrue(work.name.length <= 28 && seedName.length <= 28)
            assertTrue(ProStore.save(work.context, seedName, initial, neutral))
            val originalNamed = requireNotNull(ProStore.loadNamed(work.context, seedName))
            assertEquals(seedName, originalNamed.project.name)

            fun openNamed(name: String, document: ProDocument) {
                rule.waitUntil(15_000) {
                    rule.onAllNodes(hasText("Options") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                }
                option("Open project…")
                rule.waitUntil(15_000) {
                    rule.onAllNodes(hasText(name) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                }
                tapText(name, scroll = true)
                rule.waitUntil(15_000) {
                    work.document.value == document && work.session.value.saveTarget.savedRef?.name == name
                }
                waitForEditableCanvas()
            }
            waitText("Open a photo or create a canvas from Options.")
            openNamed(seedName, initial)

            fun decoded(document: ProDocument): Pair<ProPixelSize, IntArray> {
                val size = requireNotNull(document.canvasSize)
                val actual = mutableListOf<ProPixelSize>()
                val image = ProRaster.renderWithLoader(document, size.width, size.height, preview = false) { layer, edge, pixels ->
                    assertEquals(photo.uri, layer.uri)
                    assertEquals(photo.originalIdentity, layer.originalIdentity)
                    ProMaskSource.open(work.context, Uri.parse(layer.uri), edge, pixels, layer.originalIdentity).bitmap.also {
                        // This records the decoder's real bitmap, rather than predicting a sampling bound.
                        actual += ProPixelSize(it.width, it.height)
                    }
                }
                try {
                    val colors = IntArray(size.pixelCount.toInt())
                    image.getPixels(colors, 0, size.width, 0, 0, size.width, size.height)
                    return actual.single() to colors
                } finally { image.recycle() }
            }

            // Literal output geometry: photo x=0..96, y=16..112; the source color seam is x=48.
            // The authored mask is x=32..96, y=32..96. No production path or coverage helper is an oracle.
            fun invertedReference(ellipse: Boolean, radius: Float): IntArray {
                val coverage = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
                try {
                    // Draw native inversion on a white field; complementing the positive
                    // alpha would assume the very DST_OUT rounding this route must verify.
                    coverage.eraseColor(Color.WHITE)
                    val outline = Path().apply {
                        val bounds = RectF(32f, 32f, 96f, 96f)
                        if (ellipse) addOval(bounds, Path.Direction.CW) else addRect(bounds, Path.Direction.CW)
                    }
                    Canvas(coverage).drawPath(outline, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.WHITE
                        blendMode = BlendMode.DST_OUT
                        maskFilter = BlurMaskFilter(radius, BlurMaskFilter.Blur.NORMAL)
                    })
                    val result = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
                    try {
                        val output = Canvas(result)
                        val saved = output.saveLayer(0f, 0f, 128f, 128f, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                            alpha = 128
                            blendMode = BlendMode.SRC_OVER
                        })
                        try {
                            // Independent literal opaque photo aperture. Apply the mask
                            // before the final Normal-opacity restore, as native rendering does.
                            output.drawRect(RectF(0f, 16f, 96f, 112f), Paint().apply { color = Color.WHITE })
                            output.drawBitmap(coverage, null, RectF(0f, 0f, 128f, 128f),
                                Paint().apply { blendMode = BlendMode.DST_IN })
                        } finally { output.restoreToCount(saved) }
                        return IntArray(128 * 128) { index ->
                            Color.alpha(result.getPixel(index % 128, index / 128))
                        }
                    } finally { result.recycle() }
                } finally { coverage.recycle() }
            }
            fun reference(ellipse: Boolean, radius: Float = 6.4f): IntArray {
                if (inverted) return invertedReference(ellipse, radius)
                val coverage = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
                try {
                    val path = Path().apply {
                        val bounds = RectF(32f, 32f, 96f, 96f)
                        if (ellipse) addOval(bounds, Path.Direction.CW) else addRect(bounds, Path.Direction.CW)
                    }
                    Canvas(coverage).drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.WHITE
                        maskFilter = BlurMaskFilter(radius, BlurMaskFilter.Blur.NORMAL)
                    })
                    return IntArray(128 * 128) { index ->
                        val x = index % 128
                        val y = index / 128
                        if (x !in 0 until 96 || y !in 16 until 112) 0
                        else (Color.alpha(coverage.getPixel(x, y)) * 128 + 127) / 255
                    }
                } finally { coverage.recycle() }
            }
            val ellipse = kind == ProSelectionKind.ELLIPSE
            val oracle = reference(ellipse)
            val otherShape = reference(!ellipse)
            val unchangedRadius = reference(ellipse, radius = 12.8f)
            val points = listOf(12 to 64, 28 to 64, 31 to 64, 32 to 64, 36 to 64, 44 to 64,
                64 to 64, 38 to 38, 80 to 40, 80 to 64, 100 to 64)
            if (inverted) {
                assertEquals(128, oracle[64 * 128 + 12])
                assertEquals(0, oracle[64 * 128 + 64])
                assertTrue("Inverted Feather partly conceals beyond the contour", oracle[64 * 128 + 28] in 1..127)
                assertTrue("The inverted contour edge remains fractional", oracle[64 * 128 + 32] in 1..127)
                assertEquals(0, oracle[64 * 128 + 100])
            } else {
                assertEquals(0, oracle[64 * 128 + 12])
                assertEquals(128, oracle[64 * 128 + 64])
                assertTrue("Feather spills beyond the contour", oracle[64 * 128 + 28] in 1..127)
                assertTrue("The contour edge remains fractional", oracle[64 * 128 + 32] in 1..127)
            }
            assertTrue("Rectangle and Ellipse must produce different corner coverage",
                kotlin.math.abs(oracle[38 * 128 + 38] - otherShape[38 * 128 + 38]) >= 32)
            assertTrue("The 128px output must not retain the 256px feather radius",
                points.any { (x, y) -> kotlin.math.abs(oracle[y * 128 + x] - unchangedRadius[y * 128 + x]) >= 8 })
            fun assertPixels(pixels: IntArray) {
                assertEquals(128 * 128, pixels.size)
                for ((x, y) in points) {
                    val value = pixels[y * 128 + x]
                    val alpha = oracle[y * 128 + x]
                    assertEquals("Independent Feather alpha at $x,$y", alpha.toDouble(), Color.alpha(value).toDouble(), 1.0)
                    if (alpha == 0) assertEquals(Color.TRANSPARENT, value)
                    else {
                        val color = if (x < 48) RED else BLUE
                        assertEquals("Red at $x,$y", Color.red(color), Color.red(value))
                        assertEquals("Green at $x,$y", Color.green(color), Color.green(value))
                        assertEquals("Blue at $x,$y", Color.blue(color), Color.blue(value))
                    }
                }
            }
            val decodedBefore = decoded(initial)
            assertEquals(ProPixelSize(250, 250), decodedBefore.first)
            rule.openProTool("Canvas")
            rule.waitUntil(15_000) {
                rule.onAllNodes(hasTestTag("pro-image-size") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            val before = snapshot(work)
            tag("pro-image-size")
            rule.onNodeWithTag("pro-image-size-width").performTextReplacement("128")
            rule.onNodeWithTag("pro-image-size-height").performTextReplacement("128")
            tapText("Cancel")
            val cancelled = snapshot(work)
            assertEquals(before.document, cancelled.document)
            assertEquals(before.session.history, cancelled.session.history)
            assertEquals(before.session.contentRevision, cancelled.session.contentRevision)
            assertEquals(before.session.sourceRevision, cancelled.session.sourceRevision)
            assertEquals(before.session.saveTarget, cancelled.session.saveTarget)

            tag("pro-image-size")
            rule.onNodeWithTag("pro-image-size-width").performTextReplacement("128")
            rule.onNodeWithTag("pro-image-size-height").performTextReplacement("128")
            tapText("Apply image size")
            rule.waitUntil(15_000) {
                val history = work.session.value.history
                work.document.value == expected && history.undo.size == before.session.history.undo.size + 1 &&
                    history.undo.lastOrNull()?.document == before.document &&
                    history.undo.dropLast(1) == before.session.history.undo && history.redo.isEmpty()
            }
            val resized = snapshot(work)
            assertEquals(before.session.contentRevision + 1, resized.session.contentRevision)
            assertEquals(before.session.sourceRevision, resized.session.sourceRevision)
            assertEquals(before.session.saveTarget, resized.session.saveTarget)
            assertSame(before.document.layers, resized.document.layers)
            assertSame(before.document.layerTree, resized.document.layerTree)
            assertEquals(photo, resized.layer)
            assertEquals(photo.layerId, resized.layer.layerId)
            assertEquals(photo.sourcePlacement, resized.layer.sourcePlacement)
            assertEquals(photo.sourceSize, resized.layer.sourceSize)
            assertEquals(photo.originalIdentity, resized.layer.originalIdentity)
            assertEquals(mask, resized.layer.mask)
            assertEquals(mask.anchor, resized.layer.mask!!.anchor)
            assertEquals(before.document.sourceCanvasSetup, resized.document.sourceCanvasSetup)
            assertEquals(JSONObject(ProStore.encode(initial)).getInt("version"),
                JSONObject(ProStore.encode(resized.document)).getInt("version"))
            val sampled = decoded(resized.document)
            assertEquals(ProPixelSize(125, 125), sampled.first)
            assertTrue(sampled.first.pixelCount < decodedBefore.first.pixelCount)
            assertPixels(sampled.second)
            val preview = ProRaster.renderBoundSources(work.context, resized.document, 128, 128, preview = true)
            try {
                val previewPixels = IntArray(128 * 128)
                preview.getPixels(previewPixels, 0, 128, 0, 0, 128, 128)
                assertPixels(previewPixels)
            } finally { preview.recycle() }
            val pickerCount = work.outputPickers
            val png = exportPng(work, owned, chooseFormat = true, expectedSize = targetSize)
            assertEquals(pickerCount + 1, work.outputPickers)
            assertPixels(png)
            assertArrayEquals(sampled.second, png)

            history("Undo")
            rule.waitUntil(15_000) { work.document.value == before.document }
            assertEquals(before.session.history.undo, snapshot(work).session.history.undo)
            val undone = decoded(snapshot(work).document)
            assertEquals(decodedBefore.first, undone.first)
            assertArrayEquals(decodedBefore.second, undone.second)
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == expected }
            assertEquals(resized.session.history.undo, snapshot(work).session.history.undo)
            assertEquals(before.session.sourceRevision, snapshot(work).session.sourceRevision)
            val redone = decoded(snapshot(work).document)
            assertEquals(sampled.first, redone.first)
            assertArrayEquals(sampled.second, redone.second)

            option("Save project as…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(work.name, saved.project.name)
            assertEquals(expected, saved.content.document)
            assertEquals(neutral, saved.content.resetDocument)
            assertEquals(originalNamed, ProStore.loadNamed(work.context, seedName))
            rule.runOnIdle { work.mounted.value = false }
            rule.waitForIdle()
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
                work.mounted.value = true
            }
            waitText("Open a photo or create a canvas from Options.")
            openNamed(work.name, expected)
            assertEquals(saved.project, snapshot(work).session.saveTarget.savedRef)
            val reopened = decoded(snapshot(work).document)
            assertEquals(sampled.first, reopened.first)
            assertArrayEquals(sampled.second, reopened.second)
            val reopenedPng = exportPng(work, owned, chooseFormat = true, expectedSize = targetSize)
            assertPixels(reopenedPng)
            assertArrayEquals(png, reopenedPng)

            // The saved mask remains editable after the actual document and UI remount.
            rule.openProTool("Mask")
            val beforeFeather = snapshot(work)
            rule.onNodeWithContentDescription("Adjust Feather").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(0f)) }
            val hard = expected.copy(layers = listOf(photo.copy(mask = mask.copy(feather = 0f))))
            rule.waitUntil(15_000) {
                work.document.value == hard &&
                    work.session.value.history.undo.size == beforeFeather.session.history.undo.size + 1
            }
            val edited = snapshot(work)
            assertEquals(beforeFeather.document, edited.session.history.undo.last().document)
            assertEquals(beforeFeather.session.contentRevision + 1, edited.session.contentRevision)
            assertEquals(beforeFeather.session.sourceRevision, edited.session.sourceRevision)
            assertEquals(beforeFeather.session.saveTarget, edited.session.saveTarget)
            val hardPng = exportPng(work, owned, chooseFormat = false, expectedSize = targetSize)
            if (inverted) {
                assertEquals(128, Color.alpha(hardPng[64 * 128 + 28]))
                assertEquals(0, Color.alpha(hardPng[64 * 128 + 64]))
                assertEquals(if (ellipse) 128 else 0, Color.alpha(hardPng[38 * 128 + 38]))
                assertTrue(Color.alpha(png[64 * 128 + 28]) < Color.alpha(hardPng[64 * 128 + 28]))
            } else {
                assertEquals(0, Color.alpha(hardPng[64 * 128 + 28]))
                assertEquals(128, Color.alpha(hardPng[64 * 128 + 64]))
                assertEquals(if (ellipse) 0 else 128, Color.alpha(hardPng[38 * 128 + 38]))
                assertTrue(Color.alpha(png[64 * 128 + 28]) > Color.alpha(hardPng[64 * 128 + 28]))
            }
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == expected }
            assertEquals(beforeFeather.session.history.undo, snapshot(work).session.history.undo)
            assertEquals(sampled.first, decoded(snapshot(work).document).first)
            assertArrayEquals(png, exportPng(work, owned, chooseFormat = false, expectedSize = targetSize))
            assertEquals(originalNamed, ProStore.loadNamed(work.context, seedName))
            assertEquals(saved, ProStore.loadNamed(work.context, work.name))
            assertArrayEquals(originalBytes, bytes(work.photo))
        }


    @Test
    fun imageSizeMenuFindsAnInvertedFeatherReductionFromA4096Canvas() =
        withWork(sourceSize = ProPixelSize(256, 256)) { work, owned ->
            val sourceSize = ProPixelSize(256, 256)
            val canvasSize = ProPixelSize(4096, 4096)
            val targetSize = ProPixelSize(128, 128)
            val memoryClass = (work.context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).memoryClass
            val exportBudget = GeometryMath.safeExportPixels(memoryClass)
            val effective = canvasSize.within(ProMath.MAX_EXPORT_EDGE, exportBudget)
            val midpoint = ProPixelSize(effective.width / 2, effective.height / 2)
            val originalBytes = bytes(work.photo)
            val source = ProMaskSource.open(work.context, work.photo, sourceSize.edge, sourceSize.pixelCount)
            val identity = source.source
            try { assertEquals(sourceSize, ProPixelSize(source.bitmap.width, source.bitmap.height)) }
            finally { source.bitmap.recycle() }
            val imported = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Large canvas photo", x = .375f, scale = .75f,
                    opacity = 128f / 255f, originalIdentity = identity).withNewLayerId(), sourceSize)
            val mask = ProToolMath.applySelection(ProSelection(ProSelectionKind.ELLIPSE,
                centerX = .5f, centerY = .5f, width = .5f, height = .5f,
                feather = .05f, inverted = true), imported, 1f)
            val photo = imported.copy(mask = mask)
            val canvas = ProDocument(layers = listOf(photo), background = ProBackground.TRANSPARENT,
                canvasSize = canvasSize, sourceAspectRatio = 1f,
                layerTree = ProLayerTree(listOf(ProLayerNode.Layer(requireNotNull(photo.layerId)))))
            val initial = canvas.copy(sourceCanvasSetup = ProCanvasSetup.from(canvas))
            val expected = initial.copy(canvasSize = targetSize)
            assertTrue(ProMath.valid(initial))
            assertNotNull(mask.anchor)
            assertEquals(midpoint, midpoint.within(ProMath.MAX_EXPORT_EDGE, exportBudget))
            assertEquals(ProCanvasExtentChange.Declined(
                "Choose a size that reduces sampling of at least one visible photo."),
                ProImageSize.downsample(initial, midpoint, exportBudget))
            assertEquals(ProCanvasExtentChange.Changed(expected), ProImageSize.resize(initial, targetSize, exportBudget))
            fun sourceAt(size: ProPixelSize): ProPixelSize {
                val (edge, pixels) = ProRaster.imageDecodeBudget(photo, size.width, size.height, preview = false)
                val opened = ProMaskSource.open(work.context, work.photo, edge, pixels, identity)
                return try { ProPixelSize(opened.bitmap.width, opened.bitmap.height) }
                finally { opened.bitmap.recycle() }
            }
            val midpointSample = sourceAt(midpoint)
            assertEquals(sourceSize, midpointSample)
            val neutral = requireNotNull(ProImageGeometry.reset(initial))
            val seedName = "${work.name} seed"
            assertTrue(work.name.length <= 28 && seedName.length <= 28)
            assertTrue(ProStore.save(work.context, seedName, initial, neutral))
            val originalNamed = requireNotNull(ProStore.loadNamed(work.context, seedName))
            assertEquals(seedName, originalNamed.project.name)
            fun openNamed(name: String, document: ProDocument) {
                rule.waitUntil(15_000) {
                    rule.onAllNodes(hasText("Options") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                }
                option("Open project…")
                rule.waitUntil(15_000) {
                    rule.onAllNodes(hasText(name) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                }
                tapText(name, scroll = true)
                rule.waitUntil(15_000) {
                    work.document.value == document && work.session.value.saveTarget.savedRef?.name == name
                }
                waitForEditableCanvas()
            }
            waitText("Open a photo or create a canvas from Options.")
            openNamed(seedName, initial)
            fun points(size: ProPixelSize): List<Pair<Int, Int>> =
                listOf(12 to 64, 28 to 64, 32 to 64, 36 to 64, 44 to 64,
                    64 to 64, 38 to 38, 80 to 40, 80 to 64, 100 to 64).map { (x, y) ->
                    (x * size.width / 128) to (y * size.height / 128)
                }
            fun decoded(document: ProDocument): Pair<ProPixelSize, IntArray> {
                // Match the real export cap. Never retain a 4096-sized pixel array.
                val size = requireNotNull(document.canvasSize).within(ProMath.MAX_EXPORT_EDGE, exportBudget)
                val seen = mutableListOf<ProPixelSize>()
                val image = ProRaster.renderWithLoader(document, size.width, size.height, preview = false) { layer, edge, pixels ->
                    assertEquals(photo.uri, layer.uri)
                    assertEquals(identity, layer.originalIdentity)
                    ProMaskSource.open(work.context, Uri.parse(layer.uri), edge, pixels, identity).bitmap.also {
                        seen += ProPixelSize(it.width, it.height)
                    }
                }
                return try {
                    val values = if (size == targetSize) IntArray(128 * 128).also {
                        image.getPixels(it, 0, 128, 0, 0, 128, 128)
                    } else points(size).map { (x, y) -> image.getPixel(x, y) }.toIntArray()
                    seen.single() to values
                } finally { image.recycle() }
            }
            fun nativeAlpha(size: ProPixelSize, x: Int, y: Int): Int {
                // Literal global photo/ellipse geometry; the integer translation keeps
                // fractional coordinates. A three-radius halo bounds each independent tile.
                val radius = .05f * minOf(size.width, size.height)
                val halo = kotlin.math.ceil(3f * radius).toInt() + 2
                val edge = halo * 2 + 1
                val originX = x - halo
                val originY = y - halo
                val coverage = Bitmap.createBitmap(edge, edge, Bitmap.Config.ARGB_8888)
                try {
                    coverage.eraseColor(Color.WHITE)
                    val outline = Path().apply {
                        addOval(RectF(size.width * .25f, size.height * .25f,
                            size.width * .75f, size.height * .75f), Path.Direction.CW)
                    }
                    Canvas(coverage).apply {
                        translate(-originX.toFloat(), -originY.toFloat())
                        drawPath(outline, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = Color.WHITE
                            blendMode = BlendMode.DST_OUT
                            maskFilter = BlurMaskFilter(radius, BlurMaskFilter.Blur.NORMAL)
                        })
                    }
                    val result = Bitmap.createBitmap(edge, edge, Bitmap.Config.ARGB_8888)
                    try {
                        val output = Canvas(result)
                        val isolated = output.saveLayer(0f, 0f, edge.toFloat(), edge.toFloat(),
                            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { alpha = 128 })
                        try {
                            val placed = output.save()
                            try {
                                output.translate(-originX.toFloat(), -originY.toFloat())
                                output.drawRect(RectF(0f, size.height * .125f,
                                    size.width * .75f, size.height * .875f), Paint().apply { color = Color.WHITE })
                            } finally { output.restoreToCount(placed) }
                            output.drawBitmap(coverage, 0f, 0f, Paint().apply { blendMode = BlendMode.DST_IN })
                        } finally { output.restoreToCount(isolated) }
                        return Color.alpha(result.getPixel(halo, halo))
                    } finally { result.recycle() }
                } finally { coverage.recycle() }
            }
            fun assertPixels(values: IntArray, size: ProPixelSize) {
                val locations = points(size)
                assertEquals(if (size == targetSize) 128 * 128 else locations.size, values.size)
                for ((index, point) in locations.withIndex()) {
                    val (x, y) = point
                    val value = if (size == targetSize) values[y * size.width + x] else values[index]
                    val alpha = nativeAlpha(size, x, y)
                    assertEquals("Independent inverse alpha at ${size.width}:$x,$y",
                        alpha.toDouble(), Color.alpha(value).toDouble(), 1.0)
                    if (alpha == 0) assertEquals(Color.TRANSPARENT, value)
                    else {
                        val color = if (x < size.width * .375f) RED else BLUE
                        assertEquals(Color.red(color), Color.red(value))
                        assertEquals(Color.green(color), Color.green(value))
                        assertEquals(Color.blue(color), Color.blue(value))
                    }
                }
            }
            assertEquals(128, nativeAlpha(targetSize, 12, 64))
            assertEquals(0, nativeAlpha(targetSize, 64, 64))
            assertTrue(nativeAlpha(targetSize, 28, 64) in 1..127)
            assertTrue(nativeAlpha(targetSize, 32, 64) in 1..127)
            val decodedBefore = decoded(initial)
            assertEquals(sourceSize, decodedBefore.first)
            assertPixels(decodedBefore.second, effective)
            rule.openProTool("Canvas")
            rule.waitUntil(15_000) {
                rule.onAllNodes(hasTestTag("pro-image-size") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithText("Image size · 4096 × 4096", substring = false).performScrollTo().assertIsDisplayed()
            val before = snapshot(work)
            fun enterSize() {
                rule.onNodeWithTag("pro-image-size-width").assertIsEnabled().performTextReplacement("128")
                rule.onNodeWithTag("pro-image-size-height").assertIsEnabled().performTextReplacement("128")
            }
            tag("pro-image-size")
            enterSize()
            val staleApply = requireNotNull(rule.onNodeWithText("Apply image size", substring = false)
                .assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            tapText("Cancel")
            val cancelled = snapshot(work)
            assertEquals(before.document, cancelled.document)
            assertEquals(before.session.history, cancelled.session.history)
            assertEquals(before.session.contentRevision, cancelled.session.contentRevision)
            assertEquals(before.session.sourceRevision, cancelled.session.sourceRevision)
            assertEquals(before.session.saveTarget, cancelled.session.saveTarget)
            tag("pro-image-size")
            rule.runOnIdle { staleApply() }
            val stale = snapshot(work)
            assertEquals(before.document, stale.document)
            assertEquals(before.session.history, stale.session.history)
            assertEquals(before.session.contentRevision, stale.session.contentRevision)
            assertEquals(before.session.sourceRevision, stale.session.sourceRevision)
            assertEquals(before.session.saveTarget, stale.session.saveTarget)
            rule.onNodeWithTag("pro-image-size-width").assertTextContains("4096")
            enterSize()
            tapText("Apply image size")
            rule.waitUntil(15_000) {
                val history = work.session.value.history
                work.document.value == expected && history.undo.size == before.session.history.undo.size + 1 &&
                    history.undo.lastOrNull()?.document == before.document &&
                    history.undo.dropLast(1) == before.session.history.undo && history.redo.isEmpty()
            }
            val resized = snapshot(work)
            assertEquals(before.session.contentRevision + 1, resized.session.contentRevision)
            assertEquals(before.session.sourceRevision, resized.session.sourceRevision)
            assertEquals(before.session.saveTarget, resized.session.saveTarget)
            assertSame(before.document.layers, resized.document.layers)
            assertSame(before.document.layerTree, resized.document.layerTree)
            assertEquals(photo, resized.layer)
            assertEquals(mask.anchor, resized.layer.mask!!.anchor)
            assertEquals(before.document.sourceCanvasSetup, resized.document.sourceCanvasSetup)
            assertEquals(JSONObject(ProStore.encode(initial)).getInt("version"),
                JSONObject(ProStore.encode(resized.document)).getInt("version"))
            val sampled = decoded(resized.document)
            android.util.Log.i("GZImageSizeMenu",
                "memoryClass=$memoryClass budget=$exportBudget effective=$effective midpoint=$midpoint " +
                    "decodedInitial=${decodedBefore.first} decodedMidpoint=$midpointSample decodedTarget=${sampled.first}")
            assertEquals(ProPixelSize(125, 125), sampled.first)
            assertTrue(sampled.first.pixelCount < decodedBefore.first.pixelCount)
            assertPixels(sampled.second, targetSize)
            val pickerCount = work.outputPickers
            val png = exportPng(work, owned, chooseFormat = true, expectedSize = targetSize)
            assertEquals(pickerCount + 1, work.outputPickers)
            assertPixels(png, targetSize)
            assertArrayEquals(sampled.second, png)
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == before.document }
            assertEquals(before.session.history.undo, snapshot(work).session.history.undo)
            assertEquals(sourceSize, sourceAt(effective))
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == expected }
            assertEquals(resized.session.history.undo, snapshot(work).session.history.undo)
            assertEquals(before.session.sourceRevision, snapshot(work).session.sourceRevision)
            val redone = decoded(snapshot(work).document)
            assertEquals(sampled.first, redone.first)
            assertArrayEquals(sampled.second, redone.second)
            option("Save project as…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(work.name, saved.project.name)
            assertEquals(expected, saved.content.document)
            assertEquals(neutral, saved.content.resetDocument)
            assertEquals(originalNamed, ProStore.loadNamed(work.context, seedName))
            rule.runOnIdle { work.mounted.value = false }
            rule.waitForIdle()
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
                work.mounted.value = true
            }
            waitText("Open a photo or create a canvas from Options.")
            openNamed(work.name, expected)
            assertEquals(saved.project, snapshot(work).session.saveTarget.savedRef)
            val reopened = decoded(snapshot(work).document)
            assertEquals(sampled.first, reopened.first)
            assertArrayEquals(sampled.second, reopened.second)
            assertPixels(reopened.second, targetSize)
            assertArrayEquals(png, exportPng(work, owned, chooseFormat = true, expectedSize = targetSize))
            assertEquals(originalNamed, ProStore.loadNamed(work.context, seedName))
            assertEquals(saved, ProStore.loadNamed(work.context, work.name))
            assertArrayEquals(originalBytes, bytes(work.photo))
        }

    private fun setField(id: String, value: Float) {
        rule.onNodeWithTag("pro-advanced-$id").performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
        rule.waitForIdle()
    }

    private fun tag(id: String) =
        rule.onNodeWithTag(id).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }

    private fun canvasPixel(x: Float, y: Float): Int {
        val image = canvas.captureToImage()
        val edge = minOf(image.width, image.height).toFloat()
        val pixelX = (image.width / 2f + (x - .5f) * edge).toInt()
        val pixelY = (image.height / 2f + (y - .5f) * edge).toInt()
        return image.toPixelMap()[pixelX, pixelY].toArgb()
    }

    private fun history(label: String) =
        rule.onNodeWithContentDescription(label, substring = false).assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }


    @Test
    fun imageSizeMenuDownsamplesHardInvertedMasksFromA4096Canvas() =
        withWork(sourceSize = ProPixelSize(256, 256)) { work, owned ->
            val sourceSize = ProPixelSize(256, 256)
            val canvasSize = ProPixelSize(4096, 4096)
            val targetSize = ProPixelSize(128, 128)
            val memoryClass = (work.context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).memoryClass
            val exportBudget = GeometryMath.safeExportPixels(memoryClass)
            val effective = canvasSize.within(ProMath.MAX_EXPORT_EDGE, exportBudget)
            val midpoint = ProPixelSize(effective.width / 2, effective.height / 2)
            val originalBytes = bytes(work.photo)
            val source = ProMaskSource.open(work.context, work.photo, sourceSize.edge, sourceSize.pixelCount)
            val identity = source.source
            try {
                assertEquals(sourceSize, ProPixelSize(source.bitmap.width, source.bitmap.height))
                assertEquals(Bitmap.Config.ARGB_8888, source.bitmap.config)
                val pixels = IntArray(256 * 256)
                source.bitmap.getPixels(pixels, 0, 256, 0, 0, 256, 256)
                assertTrue(pixels.all { Color.alpha(it) == 255 })
                assertEquals(RED, pixels[128 * 256 + 64])
                assertEquals(BLUE, pixels[128 * 256 + 192])
            } finally { source.bitmap.recycle() }
            val namedRecords = linkedMapOf<String, NamedProject<ProStore.SavedProject>>()
            fun assertNamedRecords() {
                for ((name, record) in namedRecords) assertEquals(record, ProStore.loadNamed(work.context, name))
            }
            fun blankRemount() {
                rule.runOnIdle { work.mounted.value = false }
                rule.waitForIdle()
                rule.runOnIdle {
                    work.document.value = ProDocument()
                    work.session.value = ProWorkspaceSession()
                    work.generation.intValue++
                    work.mounted.value = true
                }
                waitText("Open a photo or create a canvas from Options.")
            }
            fun openNamed(name: String, document: ProDocument) {
                rule.waitUntil(15_000) {
                    rule.onAllNodes(hasText("Options") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                }
                option("Open project…")
                rule.waitUntil(15_000) {
                    rule.onAllNodes(hasText(name) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                }
                tapText(name, scroll = true)
                rule.waitUntil(15_000) {
                    work.document.value == document && work.session.value.saveTarget.savedRef?.name == name
                }
                waitForEditableCanvas()
            }
            for ((shapeIndex, kind) in listOf(ProSelectionKind.RECTANGLE, ProSelectionKind.ELLIPSE).withIndex()) {
                if (shapeIndex == 0) waitText("Open a photo or create a canvas from Options.") else blankRemount()
                val imported = ProImageGeometry.recordImport(
                    ProLayer(work.photo.toString(), name = "Hard inverse photo", x = .375f, scale = .75f,
                        opacity = 128f / 255f, originalIdentity = identity).withNewLayerId(), sourceSize)
                val mask = ProToolMath.applySelection(ProSelection(kind, centerX = .5f, centerY = .5f,
                    width = .5f, height = .5f, feather = 0f, inverted = true), imported, 1f)
                val photo = imported.copy(mask = mask)
                val canvas = ProDocument(layers = listOf(photo), background = ProBackground.TRANSPARENT,
                    canvasSize = canvasSize, sourceAspectRatio = 1f,
                    layerTree = ProLayerTree(listOf(ProLayerNode.Layer(requireNotNull(photo.layerId)))))
                val initial = canvas.copy(sourceCanvasSetup = ProCanvasSetup.from(canvas))
                val expected = initial.copy(canvasSize = targetSize)
                assertNotNull(mask.anchor)
                assertEquals(0f, mask.feather, 0f)
                assertTrue(mask.inverted)
                for (document in listOf(initial, expected)) {
                    assertTrue(ProMath.valid(document))
                    assertEquals(document, ProStore.decode(ProStore.encode(document)))
                }
                assertEquals(midpoint, midpoint.within(ProMath.MAX_EXPORT_EDGE, exportBudget))
                fun sourceAt(size: ProPixelSize): ProPixelSize {
                    val (edge, pixels) = ProRaster.imageDecodeBudget(photo, size.width, size.height, preview = false)
                    val opened = ProMaskSource.open(work.context, work.photo, edge, pixels, identity)
                    return try { ProPixelSize(opened.bitmap.width, opened.bitmap.height) }
                    finally { opened.bitmap.recycle() }
                }
                val midpointSample = sourceAt(midpoint)
                assertEquals(sourceSize, midpointSample)
                assertEquals(ProCanvasExtentChange.Declined(
                    "Choose a size that reduces sampling of at least one visible photo."),
                    ProImageSize.downsample(initial, midpoint, exportBudget))
                assertEquals(ProCanvasExtentChange.Changed(expected), ProImageSize.resize(initial, targetSize, exportBudget))
                val neutral = requireNotNull(ProImageGeometry.reset(initial))
                val shapeCode = if (kind == ProSelectionKind.RECTANGLE) "R" else "E"
                val seedName = "${work.name} ${shapeCode}0"
                val savedName = "${work.name} ${shapeCode}1"
                assertTrue(seedName.length <= 28 && savedName.length <= 28)
                assertTrue(ProStore.save(work.context, seedName, initial, neutral))
                val originalNamed = requireNotNull(ProStore.loadNamed(work.context, seedName))
                assertEquals(seedName, originalNamed.project.name)
                assertEquals(initial, originalNamed.content.document)
                assertEquals(neutral, originalNamed.content.resetDocument)
                namedRecords[seedName] = originalNamed
                assertNamedRecords()
                openNamed(seedName, initial)

                fun points(size: ProPixelSize): List<Pair<Int, Int>> =
                    listOf(12 to 64, 28 to 64, 32 to 64, 38 to 38, 64 to 64,
                        80 to 40, 80 to 100, 95 to 100, 100 to 64, 12 to 12).map { (x, y) ->
                        (x * size.width / 128) to (y * size.height / 128)
                    }
                fun assertWholePhotoWitness(size: ProPixelSize) {
                    // Literal full-pixel bounds for [0,.125h,.75w,.875h], independent
                    // of ProMath.bounds and the production admission's candidates.
                    val left = 0
                    val top = kotlin.math.ceil(size.height * .125f).toInt()
                    val right = kotlin.math.floor(size.width * .75f).toInt()
                    val bottom = kotlin.math.floor(size.height * .875f).toInt()
                    assertTrue(left < right && top < bottom)
                    val (x, y) = points(size).first()
                    assertTrue(x in left until right && y in top until bottom)
                    if (size == targetSize) assertArrayEquals(intArrayOf(0, 16, 96, 112),
                        intArrayOf(left, top, right, bottom))
                }
                fun decoded(document: ProDocument): Pair<ProPixelSize, IntArray> {
                    // Observe the real capped native grid, retaining only sparse pixels
                    // until the requested 128 px result. No large baseline pixel array.
                    val size = requireNotNull(document.canvasSize).within(ProMath.MAX_EXPORT_EDGE, exportBudget)
                    val seen = mutableListOf<ProPixelSize>()
                    val image = ProRaster.renderWithLoader(document, size.width, size.height, preview = false) { layer, edge, pixels ->
                        assertEquals(photo.uri, layer.uri)
                        assertEquals(identity, layer.originalIdentity)
                        ProMaskSource.open(work.context, Uri.parse(layer.uri), edge, pixels, identity).bitmap.also {
                            seen += ProPixelSize(it.width, it.height)
                        }
                    }
                    return try {
                        val values = if (size == targetSize) IntArray(128 * 128).also {
                            image.getPixels(it, 0, 128, 0, 0, 128, 128)
                        } else points(size).map { (x, y) -> image.getPixel(x, y) }.toIntArray()
                        seen.single() to values
                    } finally { image.recycle() }
                }
                fun nativeAlpha(size: ProPixelSize, inverse: Boolean = true): IntArray {
                    val white = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
                    try {
                        white.eraseColor(Color.WHITE)
                        val outline = Path().apply {
                            val bounds = RectF(size.width * .25f, size.height * .25f,
                                size.width * .75f, size.height * .75f)
                            if (kind == ProSelectionKind.RECTANGLE) addRect(bounds, Path.Direction.CW)
                            else addOval(bounds, Path.Direction.CW)
                        }
                        fun tile(originX: Int, originY: Int, edge: Int): IntArray {
                            val result = Bitmap.createBitmap(edge, edge, Bitmap.Config.ARGB_8888)
                            try {
                                Canvas(result).apply {
                                    // Integer translation preserves the full-grid fractional
                                    // geometry. Hard clipping needs no blur halo or saveLayer.
                                    translate(-originX.toFloat(), -originY.toFloat())
                                    if (inverse) clipOutPath(outline) else clipPath(outline)
                                    drawBitmap(white, null, RectF(0f, size.height * .125f,
                                        size.width * .75f, size.height * .875f),
                                        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                                            alpha = 128
                                            blendMode = BlendMode.SRC_OVER
                                        })
                                }
                                return IntArray(edge * edge).also { values ->
                                    result.getPixels(values, 0, edge, 0, 0, edge, edge)
                                    for (index in values.indices) values[index] = Color.alpha(values[index])
                                }
                            } finally { result.recycle() }
                        }
                        return if (size == targetSize) tile(0, 0, 128)
                        else points(size).map { (x, y) -> tile(x - 1, y - 1, 3)[4] }.toIntArray()
                    } finally { white.recycle() }
                }
                fun assertPixels(values: IntArray, size: ProPixelSize, inverse: Boolean = true) {
                    val reference = nativeAlpha(size, inverse)
                    assertEquals(reference.size, values.size)
                    for (index in values.indices) assertEquals(
                        "$kind independent hard alpha at ${size.width}:$index",
                        reference[index], Color.alpha(values[index]))
                    for ((index, point) in points(size).withIndex()) {
                        val (x, y) = point
                        val offset = if (size == targetSize) y * size.width + x else index
                        val value = values[offset]
                        if (reference[offset] == 0) assertEquals(Color.TRANSPARENT, value)
                        else {
                            // Source samples are opaque; these witnesses avoid its filtered
                            // red/blue seam. Full PNG equality separately retains that seam.
                            val color = if (x < size.width * .375f) RED else BLUE
                            assertEquals(Color.red(color), Color.red(value))
                            assertEquals(Color.green(color), Color.green(value))
                            assertEquals(Color.blue(color), Color.blue(value))
                        }
                    }
                }
                val targetAlpha = nativeAlpha(targetSize)
                assertEquals(128, targetAlpha[64 * 128 + 12])
                assertEquals(0, targetAlpha[64 * 128 + 64])
                assertEquals(0, targetAlpha[64 * 128 + 100])
                assertEquals(128, targetAlpha[100 * 128 + 80])
                assertEquals(if (kind == ProSelectionKind.ELLIPSE) 128 else 0,
                    targetAlpha[38 * 128 + 38])
                assertWholePhotoWitness(effective)
                assertWholePhotoWitness(targetSize)
                val decodedBefore = decoded(initial)
                assertEquals(sourceSize, decodedBefore.first)
                assertPixels(decodedBefore.second, effective)

                rule.openProTool("Canvas")
                rule.waitUntil(15_000) {
                    rule.onAllNodes(hasTestTag("pro-image-size") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                }
                rule.onNodeWithText("Image size · 4096 × 4096", substring = false).performScrollTo().assertIsDisplayed()
                val before = snapshot(work)
                fun enterSize() {
                    rule.onNodeWithTag("pro-image-size-width").assertIsEnabled().performTextReplacement("128")
                    rule.onNodeWithTag("pro-image-size-height").assertIsEnabled().performTextReplacement("128")
                }
                tag("pro-image-size")
                enterSize()
                val staleApply = requireNotNull(rule.onNodeWithText("Apply image size", substring = false)
                    .assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                tapText("Cancel")
                val cancelled = snapshot(work)
                assertEquals(before.document, cancelled.document)
                assertEquals(before.session.history, cancelled.session.history)
                assertEquals(before.session.contentRevision, cancelled.session.contentRevision)
                assertEquals(before.session.sourceRevision, cancelled.session.sourceRevision)
                assertEquals(before.session.saveTarget, cancelled.session.saveTarget)
                tag("pro-image-size")
                rule.runOnIdle { staleApply() }
                val stale = snapshot(work)
                assertEquals(before.document, stale.document)
                assertEquals(before.session.history, stale.session.history)
                assertEquals(before.session.contentRevision, stale.session.contentRevision)
                assertEquals(before.session.sourceRevision, stale.session.sourceRevision)
                assertEquals(before.session.saveTarget, stale.session.saveTarget)
                rule.onNodeWithTag("pro-image-size-width").assertTextContains("4096")
                enterSize()
                tapText("Apply image size")
                rule.waitUntil(15_000) {
                    val history = work.session.value.history
                    work.document.value == expected && history.undo.size == before.session.history.undo.size + 1 &&
                        history.undo.lastOrNull()?.document == before.document &&
                        history.undo.dropLast(1) == before.session.history.undo && history.redo.isEmpty()
                }
                val resized = snapshot(work)
                assertEquals(before.session.contentRevision + 1, resized.session.contentRevision)
                assertEquals(before.session.sourceRevision, resized.session.sourceRevision)
                assertEquals(before.session.saveTarget, resized.session.saveTarget)
                assertSame(before.document.layers, resized.document.layers)
                assertSame(before.document.layerTree, resized.document.layerTree)
                assertEquals(photo, resized.layer)
                assertEquals(mask.anchor, resized.layer.mask!!.anchor)
                assertEquals(0f, resized.layer.mask!!.feather, 0f)
                assertEquals(before.document.sourceCanvasSetup, resized.document.sourceCanvasSetup)
                assertEquals(JSONObject(ProStore.encode(initial)).getInt("version"),
                    JSONObject(ProStore.encode(resized.document)).getInt("version"))
                val sampled = decoded(resized.document)
                android.util.Log.i("GZHardInverseMenu",
                    "kind=$kind memoryClass=$memoryClass budget=$exportBudget effective=$effective midpoint=$midpoint " +
                        "decodedInitial=${decodedBefore.first} decodedMidpoint=$midpointSample decodedTarget=${sampled.first}")
                assertEquals(ProPixelSize(125, 125), sampled.first)
                assertTrue(sampled.first.pixelCount < decodedBefore.first.pixelCount)
                assertPixels(sampled.second, targetSize)
                val pickerCount = work.outputPickers
                val png = exportPng(work, owned, chooseFormat = true, expectedSize = targetSize)
                assertEquals(pickerCount + 1, work.outputPickers)
                assertPixels(png, targetSize)
                assertArrayEquals(sampled.second, png)
                history("Undo")
                rule.waitUntil(15_000) { work.document.value == before.document }
                assertEquals(before.session.history.undo, snapshot(work).session.history.undo)
                assertEquals(sourceSize, sourceAt(effective))
                history("Redo")
                rule.waitUntil(15_000) { work.document.value == expected }
                assertEquals(resized.session.history.undo, snapshot(work).session.history.undo)
                assertEquals(before.session.sourceRevision, snapshot(work).session.sourceRevision)
                val redone = decoded(snapshot(work).document)
                assertEquals(sampled.first, redone.first)
                assertArrayEquals(sampled.second, redone.second)
                option("Save project as…")
                rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(savedName)
                rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == savedName }
                val saved = requireNotNull(ProStore.loadNamed(work.context, savedName))
                assertEquals(savedName, saved.project.name)
                assertEquals(expected, saved.content.document)
                assertEquals(neutral, saved.content.resetDocument)
                namedRecords[savedName] = saved
                assertNamedRecords()
                blankRemount()
                openNamed(savedName, expected)
                assertEquals(saved.project, snapshot(work).session.saveTarget.savedRef)
                val reopened = decoded(snapshot(work).document)
                assertEquals(sampled.first, reopened.first)
                assertArrayEquals(sampled.second, reopened.second)
                assertPixels(reopened.second, targetSize)

                rule.openProTool("Mask")
                val beforeInvert = snapshot(work)
                rule.onNodeWithText("Invert mask", substring = false).performScrollTo()
                    .assertIsDisplayed().assertIsEnabled().assertIsSelected().performTouchInput { click(center) }
                val nonInverted = expected.copy(layers = listOf(photo.copy(mask = mask.copy(inverted = false))))
                rule.waitUntil(15_000) {
                    work.document.value == nonInverted &&
                        work.session.value.history.undo.size == beforeInvert.session.history.undo.size + 1
                }
                val edited = snapshot(work)
                // DockChip exposes Selected only for its positive state.
                assertNull(rule.onNodeWithText("Invert mask", substring = false).fetchSemanticsNode()
                    .config.getOrNull(SemanticsProperties.Selected))
                assertEquals(beforeInvert.document, edited.session.history.undo.last().document)
                assertEquals(beforeInvert.session.contentRevision + 1, edited.session.contentRevision)
                assertEquals(beforeInvert.session.sourceRevision, edited.session.sourceRevision)
                assertEquals(beforeInvert.session.saveTarget, edited.session.saveTarget)
                assertEquals(0f, edited.layer.mask!!.feather, 0f)
                assertEquals(mask.anchor, edited.layer.mask!!.anchor)
                val nonInvertedPixels = decoded(edited.document)
                assertEquals(sampled.first, nonInvertedPixels.first)
                assertPixels(nonInvertedPixels.second, targetSize, inverse = false)
                assertEquals(128, Color.alpha(nonInvertedPixels.second[64 * 128 + 64]))
                assertEquals(0, Color.alpha(nonInvertedPixels.second[64 * 128 + 12]))
                history("Undo")
                rule.waitUntil(15_000) { work.document.value == expected }
                assertEquals(beforeInvert.session.history.undo, snapshot(work).session.history.undo)
                assertArrayEquals(png, exportPng(work, owned, chooseFormat = true, expectedSize = targetSize))
                assertNamedRecords()
                assertArrayEquals(originalBytes, bytes(work.photo))
            }
            assertEquals(4, namedRecords.size)
            assertNamedRecords()
            assertArrayEquals(originalBytes, bytes(work.photo))
        }

    private fun snapshot(work: Work) = rule.runOnIdle { Snapshot(work.document.value, work.session.value) }

    private fun waitForEditableCanvas() = rule.waitUntil(15_000) {
        rule.onAllNodesWithContentDescription("Pro editable composition", substring = false)
            .fetchSemanticsNodes().isNotEmpty()
    }

    private fun tapText(label: String, scroll: Boolean = false) {
        val node = rule.onNodeWithText(label, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun waitText(label: String, substring: Boolean = false) {
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun option(label: String) {
        tapText("Options")
        tapText(label, scroll = true)
    }

    private fun exportPng(
        work: Work, owned: MutableList<Uri>, chooseFormat: Boolean, expectedSize: ProPixelSize = ProPixelSize(EDGE, EDGE)
    ): IntArray {
        val output = media("output", work.ownedPhotos) {
            it.write(byteArrayOf(31, 47, 59, 71))
        }
            .also { if (work.ownedPhotos == null) owned += it }
        rule.runOnIdle { work.output = output }
        option("Export image…")
        if (chooseFormat) {
            tapText("JPEG · JPG  ▾")
            tapText("PNG · Lossless")
        }
        tapText("Save PNG")
        val journal = PendingExportJournal(work.context.filesDir)
        rule.waitUntil(15_000) {
            if (journal.read(ExportWorkspace.PRO) != null) return@waitUntil false
            val png = try {
                bytes(output)
            } catch (_: java.io.FileNotFoundException) {
                return@waitUntil false
            }
            png.size > PNG_END.size && png.takeLast(PNG_END.size) == PNG_END
        }
        waitText("Exported ${expectedSize.width} × ${expectedSize.height}.", substring = true)
        val image = requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream))
        try {
            assertEquals(expectedSize.width, image.width)
            assertEquals(expectedSize.height, image.height)
            return IntArray(expectedSize.pixelCount.toInt()).also {
                image.getPixels(it, 0, expectedSize.width, 0, 0, expectedSize.width, expectedSize.height)
            }
        } finally {
            image.recycle()
        }
    }

    private fun withOwnedTransformPhotos(test: (File) -> Unit) {
        val root = File(rule.activity.filesDir, "collage-package-sources-v1")
        check(root.mkdirs() || root.isDirectory)
        val folder = Files.createTempDirectory(root.toPath(), "pro-photo-edge-snap-").toFile()
        Closeable { check(folder.deleteRecursively()) }.use { test(folder) }
    }

    private fun withWork(
        sourceSize: ProPixelSize = ProPixelSize(EDGE, EDGE),
        ownedPhotos: File? = null,
        ownedSource: Boolean = false,
        test: (Work, MutableList<Uri>) -> Unit
    ) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-advanced-transform-gesture-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var fixture: Work? = null
        val cleanup = Closeable {
            fixture?.let { current ->
                rule.runOnIdle { current.mounted.value = false }
                rule.waitForIdle()
                ProStore.delete(context, current.name)
            }
            owned.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
        cleanup.use {
            val sourceFolder = ownedPhotos.takeIf { ownedSource }
            val photo = media("source", ownedPhotos = sourceFolder, pendingDownload = ownedPhotos != null) { out ->
                val (width, height) = sourceSize
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                try {
                    val pixels = IntArray(width * height) { index -> if (index % width < width / 2) RED else BLUE }
                    bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                } finally {
                    bitmap.recycle()
                }
            }.also { if (sourceFolder == null) owned += it }
            val current = Work(context, photo, "Affine pose " + System.nanoTime().toString().takeLast(10), ownedPhotos)
            val picker = picker(current)
            fixture = current
            rule.setContent {
                if (current.mounted.value) key(current.generation.intValue) {
                    CompositionLocalProvider(LocalContext provides context, LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            ProWorkspaceScreenContent(
                                document = current.document.value, onDocument = { current.document.value = it },
                                onBack = {}, onSwitch = {},
                                session = current.session.value, onSession = { current.session.value = it }
                            )
                        }
                    }
                }
            }
            test(current, owned)
        }
    }

    private fun media(
        role: String, ownedPhotos: File? = null, pendingDownload: Boolean = false,
        write: (OutputStream) -> Unit
    ): Uri {
        if (ownedPhotos != null) {
            val file = File.createTempFile("gz-edge-snap-$role-", ".png", ownedPhotos)
            val activity = rule.activity
            val uri = FileProvider.getUriForFile(activity, activity.packageName + ".nativework", file)
            requireNotNull(resolver.openOutputStream(uri, "wt")).use(write)
            return uri
        }
        val collection = if (pendingDownload) MediaStore.Downloads.EXTERNAL_CONTENT_URI
            else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val uri = requireNotNull(resolver.insert(collection, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-advanced-transform-$role-${System.nanoTime()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use(write)
            if (!pendingDownload) {
                assertEquals(1, resolver.update(uri, ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }, null, null))
            }
            return uri
        } catch (problem: Throwable) {
            resolver.delete(uri, null, null)
            throw problem
        }
    }

    private fun bytes(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun picker(work: Work): ActivityResultRegistryOwner = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                val uri = when (contract) {
                    is ActivityResultContracts.PickVisualMedia -> {
                        check((input as PickVisualMediaRequest).mediaType == ActivityResultContracts.PickVisualMedia.ImageOnly)
                        work.pickedPhotos++
                        work.photo
                    }
                    is ActivityResultContracts.StartActivityForResult -> {
                        val intent = input as Intent
                        check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png")
                        work.outputPickers++
                        requireNotNull(work.output)
                    }
                    else -> error("Unexpected picker contract: $contract")
                }
                dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(uri))
            }
        }
    }

    private companion object {
        const val EDGE = 64
        val RED = Color.RED
        val BLUE = Color.BLUE
        val POSE = ProPrecisionTransform(scaleX = .5, scaleY = .75, skewX = .25, pivotX = .25)
        val PNG_END = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
    }
}
