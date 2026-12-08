package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProCompoundSelection
import com.greenezone.gzphotoeditor.editor.ProGroupMask
import com.greenezone.gzphotoeditor.editor.ProGroupMaskPixelBase
import com.greenezone.gzphotoeditor.editor.ProGroupMaskPlacement
import com.greenezone.gzphotoeditor.editor.ProImportedPixelMask
import com.greenezone.gzphotoeditor.editor.ProMaskCoverage
import com.greenezone.gzphotoeditor.editor.ProMaskPoint
import com.greenezone.gzphotoeditor.editor.ProMaskStroke
import com.greenezone.gzphotoeditor.editor.ProOraInterop
import com.greenezone.gzphotoeditor.editor.ProOraRejected
import com.greenezone.gzphotoeditor.editor.ProPsdNativeBridge
import com.greenezone.gzphotoeditor.editor.ProPsdRejected
import com.greenezone.gzphotoeditor.editor.ProArrangementResult
import com.greenezone.gzphotoeditor.editor.ProLayerArrangement
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.ProLayerTree
import com.greenezone.gzphotoeditor.editor.ProSelectionCombine
import com.greenezone.gzphotoeditor.editor.ProSelectionOperation
import com.greenezone.gzphotoeditor.editor.ProSelectionShape
import com.greenezone.gzphotoeditor.editor.ProSelectionTile
import com.greenezone.gzphotoeditor.editor.ProCubicContour
import com.greenezone.gzphotoeditor.editor.ProCubicNode
import com.greenezone.gzphotoeditor.editor.ProCubicPath
import com.greenezone.gzphotoeditor.editor.ProGeometryPoint
import com.greenezone.gzphotoeditor.editor.ProImageGeometry
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerKind
import com.greenezone.gzphotoeditor.editor.ProPrecisionTransform
import com.greenezone.gzphotoeditor.editor.ProVectorStyle
import com.greenezone.gzphotoeditor.editor.ShapeOverlay
import com.greenezone.gzphotoeditor.editor.withNewLayerId
import java.util.UUID
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class AndroidProArrangementGestureTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val resolver get() = rule.activity.contentResolver

    private class Work(val context: Context, val photo: Uri, val name: String) {
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val document = mutableStateOf(ProDocument())
        val session = mutableStateOf(ProWorkspaceSession())
        var output: Uri? = null
        var pickedPhotos = 0
        var outputPickers = 0
    }

    private data class Snapshot(val document: ProDocument, val session: ProWorkspaceSession) {
    }

    @Test fun nonadjacentLayerOwnersAlignAndDistributeByTheirRenderedBoundsAndReopen() = withWork { work, owned ->
        val sourceBytes = bytes(work.photo)
        val size = ProPixelSize(EDGE, EDGE)
        val left = rectangle("Left", .125f, .21875f, Color.RED).withNewLayerId()
        val untouched = rectangle("Unselected", .55f, .86f, Color.YELLOW)
        val photo = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = "Skewed photo", x = .390625f, y = .40625f, scale = .25f)
                .withNewLayerId(), size
        ).copy(advancedPrecision = ProPrecisionTransform(scaleX = .5, scaleY = .5, skewX = .25))
        val base = ProLayer("", name = "Cubic", x = .8125f, y = .6875f, scale = .25f, kind = ProLayerKind.SHAPE)
            .withNewLayerId()
        val path = ProCubicPath(id(), requireNotNull(base.layerId), size, listOf(ProCubicContour(id(), true,
            listOf(ProGeometryPoint(0.0, 0.0), ProGeometryPoint(1.0, 0.0), ProGeometryPoint(1.0, 1.0),
                ProGeometryPoint(0.0, 1.0)).map { ProCubicNode(id(), it) })), ProVectorStyle(fillArgb = Color.BLUE))
        val initial = ProDocument(listOf(left, untouched, photo, base.copy(cubicPath = path)),
            background = ProBackground.TRANSPARENT, canvasSize = size)
        assertTrue(ProStore.save(work.context, work.name, initial))
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == initial }
        waitForEditableCanvas()
        val before = snapshot(work)
        val original = exportPng(work, owned, chooseFormat = true)
        val initialBoxes = boxes(original)
        assertTrue(initialBoxes[1].top - initialBoxes[0].top > 10)
        assertTrue(initialBoxes[2].top - initialBoxes[1].top > 10)

        rule.openProTool("Layers")
        tag("pro-group-select")
        tag("pro-layer-0")
        tag("pro-layer-3")
        tag("pro-layer-2")
        rule.onNodeWithTag("pro-group-create").performScrollTo().assertIsDisplayed().assertIsNotEnabled()
        tag("pro-arrange-selection")
        tag("pro-arrange-top")
        rule.waitUntil(15_000) { work.document.value.layers[3].y != initial.layers[3].y }
        val aligned = snapshot(work)
        assertCheckpoint(before, aligned)
        assertEquals(initial.layers[1], aligned.document.layers[1])
        assertNull(aligned.document.layerTree)
        assertEquals(initial.layers.map { it.layerId }, aligned.document.layers.map { it.layerId })
        assertEquals(path, aligned.document.layers.last().cubicPath)
        assertEquals(photo.advancedPrecision, aligned.document.layers[2].advancedPrecision)

        val alignedPixels = exportPng(work, owned, chooseFormat = false)
        val topBoxes = boxes(alignedPixels)
        assertTrue(topBoxes.maxOf { it.top } - topBoxes.minOf { it.top } <= 1)
        assertTrue(abs(topBoxes.first().top - initialBoxes.first().top) <= 1)
        assertEquals(initialBoxes.map { it.left }, topBoxes.map { it.left })
        assertEquals(bounds(original, Color.YELLOW), bounds(alignedPixels, Color.YELLOW))

        val initialFirstGap = topBoxes[1].left - topBoxes[0].right
        val initialSecondGap = topBoxes[2].left - topBoxes[1].right
        assertTrue("The fixture must require a genuine horizontal move", abs(initialFirstGap - initialSecondGap) > 2)
        tag("pro-arrange-horizontal_gaps")
        rule.waitUntil(15_000) { work.document.value.layers[2].x != aligned.document.layers[2].x }
        val distributed = snapshot(work)
        assertCheckpoint(aligned, distributed)
        assertEquals(aligned.document.layers.map { it.y }, distributed.document.layers.map { it.y })
        assertEquals(aligned.document.layers[0], distributed.document.layers[0])
        assertEquals(aligned.document.layers[1], distributed.document.layers[1])
        assertEquals(aligned.document.layers[3], distributed.document.layers[3])
        val finalPixels = exportPng(work, owned, chooseFormat = false)
        val finalBoxes = boxes(finalPixels)
        val firstGap = finalBoxes[1].left - finalBoxes[0].right
        val secondGap = finalBoxes[2].left - finalBoxes[1].right
        assertTrue(firstGap > 0)
        assertTrue(abs(firstGap - secondGap) <= 1)
        assertEquals(topBoxes.first(), finalBoxes.first())
        assertEquals(topBoxes.last(), finalBoxes.last())

        history("Undo")
        rule.waitUntil(15_000) { work.document.value == aligned.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == distributed.document }
        option("Save project")
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(distributed.document, saved.content.document)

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
        assertArrayEquals(finalPixels, exportPng(work, owned, chooseFormat = true))
        assertArrayEquals(sourceBytes, bytes(work.photo))
        assertNull(snapshot(work).document.layers[1].layerId)

        val groupId = id()
        val groupShape = initial.layers.last()
        val other = untouched.withNewLayerId()
        val fixedSelection = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
            ProSelectionShape.Rectangle(.8125, 0.0, 1.0, 1.0))))
        val fixedMask = ProGroupMask(id(), groupId, size, selection = fixedSelection)
        val group = ProLayerNode.Group(groupId, "Fixed mask group",
            listOf(ProLayerNode.Layer(requireNotNull(groupShape.layerId))), opacity = .5f, mask = fixedMask)
        val masked = initial.copy(layers = listOf(left, other, photo, groupShape),
            layerTree = ProLayerTree(listOf(left, other, photo).map {
                ProLayerNode.Layer(requireNotNull(it.layerId))
            } + group))
        val maskedSourceName = "Fixed mask alignment"
        assertTrue(ProStore.save(work.context, maskedSourceName, masked))
        option("Open project…")
        tapText(maskedSourceName, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == masked && work.session.value.saveTarget.savedRef?.name == maskedSourceName
        }
        waitForEditableCanvas()
        val beforeMaskedAlign = snapshot(work)
        val maskedPixels = exportPng(work, owned, chooseFormat = false)
        val maskedBlue = bounds(maskedPixels, Color.BLUE)
        assertEquals(EDGE * 13 / 16, maskedBlue.left)
        assertTrue(maskedBlue.left > initialBoxes.last().left)
        rule.openProTool("Layers")
        tag("pro-group-select")
        tag("pro-layer-0")
        tag("pro-group-$groupId")
        tag("pro-arrange-selection")
        tag("pro-arrange-top")
        rule.waitUntil(15_000) { work.document.value.layers.last().y < groupShape.y }
        val maskedAligned = snapshot(work)
        assertCheckpoint(beforeMaskedAlign, maskedAligned)
        assertEquals(masked.layerTree, maskedAligned.document.layerTree)
        assertEquals(masked.layers.dropLast(1), maskedAligned.document.layers.dropLast(1))
        assertEquals(groupShape, maskedAligned.document.layers.last().copy(y = groupShape.y))
        val renderedMasked = exportPng(work, owned, chooseFormat = false)
        val renderedBlue = bounds(renderedMasked, Color.BLUE)
        val red = bounds(renderedMasked, Color.RED)
        assertTrue(abs(red.top - renderedBlue.top) <= 1)
        assertEquals(maskedBlue.left, renderedBlue.left)
        assertEquals(maskedBlue.right, renderedBlue.right)
        assertEquals(maskedBlue.bottom - maskedBlue.top, renderedBlue.bottom - renderedBlue.top)
        val centerX = (renderedBlue.left + renderedBlue.right) / 2
        val centerY = (renderedBlue.top + renderedBlue.bottom) / 2
        assertEquals(128, Color.alpha(renderedMasked[centerY * EDGE + centerX]))
        assertEquals(Color.TRANSPARENT, renderedMasked[centerY * EDGE + renderedBlue.left - 1])
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == masked }
        assertEquals(masked, ProStore.loadNamed(work.context, maskedSourceName)?.content?.document)
        assertArrayEquals(sourceBytes, bytes(work.photo))
    }

    @Test fun wholeGroupMaskPlacementPreservesVectorAndImportedAlphaAcrossMountedEdits() = withWork { work, owned ->
        for (imported in listOf(false, true)) verifyWholeGroupMaskPlacement(work, owned, imported)
    }

    private fun verifyWholeGroupMaskPlacement(work: Work, owned: MutableList<Uri>, imported: Boolean) {
        val sourceBytes = bytes(work.photo)
        val size = ProPixelSize(EDGE, EDGE)
        val baseAlpha = if (imported) 190 else 255
        val maskSamples = ByteArray(32 * 24) { baseAlpha.toByte() }
        val vector = if (imported) null else ProCompoundSelection(listOf(ProSelectionOperation(
            ProSelectionCombine.REPLACE, ProSelectionShape.Rectangle(72.0 / EDGE, 56.0 / EDGE, 104.0 / EDGE, 80.0 / EDGE)
        )))
        val pixelBase = if (imported) ProGroupMaskPixelBase(72, 56,
            ProImportedPixelMask(ProPixelSize(32, 24), 0, maskSamples)) else null
        val top = rectangle("Top reference", .125f, .3125f, Color.RED).withNewLayerId()
        val bottom = rectangle("Bottom reference", .125f, .75f, Color.BLUE).withNewLayerId()
        val untouched = rectangle("Unrelated", .125f, .53f, Color.YELLOW).withNewLayerId()
        val photo = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = "Group photo", x = .6875f, y = .5625f, scale = .5f)
                .withNewLayerId(), size
        )
        val child = rectangle("Group child", .6875f, .625f, Color.MAGENTA).withNewLayerId()
        val groupId = id()
        val mask = ProGroupMask(id(), groupId, size, selection = vector, pixelBase = pixelBase, density = 192,
            coverage = ProMaskCoverage(listOf(ProMaskStroke(
                listOf(ProMaskPoint(84.5f / EDGE, 68.5f / EDGE)), 4f / EDGE, 0, hardness = 1f))))
        fun node(layer: ProLayer) = ProLayerNode.Layer(requireNotNull(layer.layerId))
        val group = ProLayerNode.Group(groupId, "Editable group", listOf(node(photo), node(child)), mask = mask)
        val initial = ProDocument(listOf(top, bottom, untouched, photo, child), canvasSize = size,
            background = ProBackground.TRANSPARENT, layerTree = ProLayerTree(listOf(node(top), node(bottom), node(untouched), group)))

        fun openNamed(expected: ProDocument) {
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == expected && work.session.value.saveTarget.savedRef?.name == work.name
            }
            waitForEditableCanvas()
        }

        fun groupMask(document: ProDocument = snapshot(work).document): ProGroupMask =
            requireNotNull((document.layerTree?.node(groupId) as? ProLayerNode.Group)?.mask)

        fun openGroupMask() {
            rule.openProTool("Layers")
            tag("pro-group-$groupId")
            rule.openProTool("Mask")
        }

        fun arrange(first: String, second: String, action: String, applied: () -> Boolean) {
            rule.openProTool("Layers")
            tag("pro-group-select")
            tag(first)
            tag(second)
            tag("pro-arrange-selection")
            tag(action)
            rule.waitUntil(15_000) { applied() }
            // Leave Layers through the mounted tool picker after the completed arrangement.
            rule.openProTool("Mask")
        }

        assertTrue(ProStore.save(work.context, work.name, initial))
        openNamed(initial)
        assertTrue(JSONObject(ProStore.encode(initial)).getInt("version") < 104)
        val original = exportPng(work, owned, chooseFormat = true)
        val photoBox = bounds(original, Color.GREEN)
        assertTrue(photoBox.left < 72 && photoBox.right > 108 && photoBox.top < 48 && photoBox.bottom > 88)

        // Evaluate the base and hard paint dab directly at every output pixel center. The backdrop
        // pixels come from the unchanged, disjoint references, independently of the Pro mask sampler.
        fun verifyAlpha(
            label: String, pixels: IntArray, contentDy: Int, maskDx: Int, maskDy: Int,
            scale: Int = 1, rotatedQuarterTurn: Boolean = false
        ) {
            val expected = IntArray(EDGE * EDGE) { offset ->
                val x = offset % EDGE
                val y = offset / EDGE
                if (x !in photoBox.left until photoBox.right ||
                    y - contentDy !in photoBox.top until photoBox.bottom) {
                    if (x < photoBox.left) Color.alpha(original[offset]) else 0
                } else {
                    val center = EDGE / 2.0
                    val dx = (x + .5 - maskDx - center) / scale
                    val dy = (y + .5 - maskDy - center) / scale
                    val localX = center + if (rotatedQuarterTurn) dy else dx
                    val localY = center + if (rotatedQuarterTurn) -dx else dy
                    val brushX = localX - 84.5
                    val brushY = localY - 68.5
                    val paint = if (brushX * brushX + brushY * brushY <= 16) 0 else
                        if (localX >= 72 && localX < 104 && localY >= 56 && localY < 80) baseAlpha else 0
                    255 - ((255 - paint) * 192 + 127) / 255
                }
            }
            assertArrayEquals(label, expected, IntArray(pixels.size) { Color.alpha(pixels[it]) })
            for (position in original.indices) {
                if (position % EDGE < photoBox.left) assertEquals(label, original[position], pixels[position])
            }
        }

        fun openOffset() {
            rule.openProTool("Layers")
            tag("pro-group-$groupId")
            tag("pro-group-offset")
        }

        fun applyOffset() {
            rule.onNodeWithTag("pro-group-offset-apply").assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
        }

        fun offsetInput(axis: String, value: Int) {
            rule.onNodeWithTag("pro-group-offset-$axis").performScrollTo().assertIsDisplayed().performTextReplacement(value.toString())
        }

        verifyAlpha("Legacy mask", original, 0, 0, 0)
        openGroupMask()
        val beforeLink = snapshot(work)
        tag("pro-group-mask-link")
        rule.waitUntil(15_000) { groupMask(work.document.value).placement.linked }
        val linked = snapshot(work)
        assertCheckpoint(beforeLink, linked)
        assertEquals(initial.layers, linked.document.layers)
        assertArrayEquals(original, exportPng(work, owned, chooseFormat = false))

        openOffset()
        val beforeOffset = snapshot(work)
        offsetInput("x", EDGE)
        applyOffset()
        waitText("The selected items cannot reach that arrangement inside the artboard.")
        assertEquals(beforeOffset, snapshot(work))
        offsetInput("x", 0)
        offsetInput("y", -8)
        applyOffset()
        rule.waitUntil(15_000) { work.document.value.layers[3].y == photo.y - 8f / EDGE }
        val offsetLinked = snapshot(work)
        assertCheckpoint(beforeOffset, offsetLinked)
        assertEquals(initial.layers.take(3), offsetLinked.document.layers.take(3))
        assertEquals(child.y - 8f / EDGE, offsetLinked.document.layers[4].y, 0f)
        assertEquals(-8.0 / EDGE, groupMask(offsetLinked.document).placement.y, 0.0)
        verifyAlpha("Direct linked group offset", exportPng(work, owned, chooseFormat = false), -8, 0, -8)
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == linked.document }

        val beforeLinkedArrangement = snapshot(work)
        val linkedDy = bounds(original, Color.RED).top - photoBox.top
        assertTrue(linkedDy < 0)
        arrange("pro-layer-0", "pro-group-$groupId", "pro-arrange-top") { work.document.value.layers[3].y < photo.y }
        val moved = snapshot(work)
        assertCheckpoint(beforeLinkedArrangement, moved)
        assertEquals(linkedDy.toDouble() / EDGE, groupMask(moved.document).placement.y, 0.0)
        assertEquals(initial.layers.take(3), moved.document.layers.take(3))
        for (index in 3..4) {
            val prior = initial.layers[index]
            val shifted = moved.document.layers[index]
            assertEquals(prior.y + linkedDy.toFloat() / EDGE, shifted.y, 0f)
            assertEquals(prior, shifted.copy(y = prior.y))
        }
        val movedPixels = exportPng(work, owned, chooseFormat = false)
        verifyAlpha("Linked whole-group move", movedPixels, linkedDy, 0, linkedDy)

        arrange("pro-layer-3", "pro-layer-4", "pro-arrange-top") {
            work.document.value.layers[4].y < moved.document.layers[4].y
        }
        val childMoved = snapshot(work)
        assertCheckpoint(moved, childMoved)
        assertEquals(moved.document.layers.dropLast(1), childMoved.document.layers.dropLast(1))
        assertEquals(groupMask(moved.document), groupMask(childMoved.document))
        val childPixels = exportPng(work, owned, chooseFormat = false)
        verifyAlpha("Child-only move", childPixels, linkedDy, 0, linkedDy)
        assertTrue("A child moved in the decoded image", !movedPixels.contentEquals(childPixels))

        openGroupMask()
        tag("pro-group-mask-link")
        rule.waitUntil(15_000) { !groupMask(work.document.value).placement.linked }
        val unlinked = snapshot(work)
        assertCheckpoint(childMoved, unlinked)
        assertEquals(childMoved.document.layers, unlinked.document.layers)
        assertArrayEquals(childPixels, exportPng(work, owned, chooseFormat = false))

        openOffset()
        val beforeFixedOffset = snapshot(work)
        offsetInput("y", 8)
        applyOffset()
        rule.waitUntil(15_000) { work.document.value.layers[3].y == photo.y + (linkedDy + 8f) / EDGE }
        val offsetFixed = snapshot(work)
        assertCheckpoint(beforeFixedOffset, offsetFixed)
        assertEquals(groupMask(unlinked.document), groupMask(offsetFixed.document))
        verifyAlpha("Direct fixed group offset", exportPng(work, owned, chooseFormat = false), linkedDy + 8, 0, linkedDy)
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == unlinked.document }

        val beforeFixedArrangement = snapshot(work)
        val fixedDy = bounds(original, Color.BLUE).bottom - photoBox.bottom
        assertTrue(fixedDy > linkedDy)
        arrange("pro-layer-1", "pro-group-$groupId", "pro-arrange-bottom") {
            work.document.value.layers[3].y > unlinked.document.layers[3].y
        }
        val fixed = snapshot(work)
        assertCheckpoint(beforeFixedArrangement, fixed)
        assertEquals(groupMask(unlinked.document), groupMask(fixed.document))
        verifyAlpha("Fixed mask after whole-group move", exportPng(work, owned, chooseFormat = false),
            fixedDy, 0, linkedDy)

        openGroupMask()
        fun stagePosition() {
            tag("pro-group-mask-position")
            rule.onNodeWithTag("pro-group-mask-position-left").performTextReplacement("4")
            rule.onNodeWithTag("pro-group-mask-position-top").performTextReplacement("-4")
        }
        val beforeCancel = snapshot(work)
        stagePosition()
        val apply = rule.onNodeWithTag("pro-group-mask-position-apply").assertIsEnabled()
        val staleApply = requireNotNull(apply.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        tapText("Cancel")
        rule.runOnIdle { staleApply() }
        assertEquals(beforeCancel, snapshot(work))

        stagePosition()
        rule.onNodeWithTag("pro-group-mask-position-apply").assertIsDisplayed().assertIsEnabled().performClick()
        rule.waitUntil(15_000) { groupMask(work.document.value).placement.x == 4.0 / EDGE }
        val positioned = snapshot(work)
        assertCheckpoint(fixed, positioned)
        assertEquals(fixed.document.layers, positioned.document.layers)
        assertEquals(mask, groupMask(positioned.document).copy(placement = mask.placement))
        if (imported) assertArrayEquals(maskSamples, groupMask(positioned.document).pixelBase?.plane?.copySamples())

        val positionedPixels = exportPng(work, owned, chooseFormat = false)
        verifyAlpha("Independently positioned whole mask", positionedPixels, fixedDy, 4, -4)
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == fixed.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == positioned.document }

        val ora = assertThrows(ProOraRejected::class.java) {
            ProOraInterop.prepareExport(work.context, positioned.document, work.name)
        }
        assertTrue(ora.message.orEmpty().contains("linked or positioned group mask"))
        val psd = assertThrows(ProPsdRejected::class.java) {
            ProPsdNativeBridge.prepareExport(work.context, positioned.document, work.name)
        }
        assertTrue(psd.message.orEmpty().contains("linked or positioned group mask"))

        option("Save project")
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(positioned.document, saved.content.document)
        val positionedWire = ProStore.encode(saved.content.document)
        assertEquals(104, JSONObject(positionedWire).getInt("version"))
        openNamed(saved.content.document)
        assertArrayEquals(positionedPixels, exportPng(work, owned, chooseFormat = true))

        openGroupMask()
        val beforeScale = snapshot(work)
        val priorPlacement = groupMask(beforeScale.document).placement
        tag("pro-group-mask-position")
        val scale = rule.onNodeWithTag("pro-group-mask-position-scale").performScrollTo()
        scale.performTextReplacement("401")
        rule.onNodeWithTag("pro-group-mask-position-apply").assertIsNotEnabled()
        scale.performTextReplacement("200")
        rule.onNodeWithTag("pro-group-mask-position-apply").assertIsDisplayed().assertIsEnabled().performClick()
        rule.waitUntil(15_000) { groupMask(work.document.value).placement.scalePercent == 200 }
        val scaled = snapshot(work)
        assertCheckpoint(beforeScale, scaled)
        assertEquals(beforeScale.document.layers, scaled.document.layers)
        assertEquals(priorPlacement.copy(scalePercent = 200), groupMask(scaled.document).placement)
        assertEquals(groupMask(beforeScale.document), groupMask(scaled.document).copy(placement = priorPlacement))

        val scaleOnly = groupMask(scaled.document).copy(placement = ProGroupMaskPlacement(scalePercent = 200))
        val scaleOnlyTree = requireNotNull(scaled.document.layerTree?.groupMask(groupId, scaleOnly))
        val scaleOnlyDocument = scaled.document.copy(layerTree = scaleOnlyTree)
        assertThrows(ProOraRejected::class.java) {
            ProOraInterop.prepareExport(work.context, scaleOnlyDocument, work.name)
        }
        assertThrows(ProPsdRejected::class.java) {
            ProPsdNativeBridge.prepareExport(work.context, scaleOnlyDocument, work.name)
        }

        val scaledPixels = exportPng(work, owned, chooseFormat = false)
        assertFalse(positionedPixels.contentEquals(scaledPixels))
        verifyAlpha("Independently scaled whole mask", scaledPixels, fixedDy, 4, -4, scale = 2)
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == beforeScale.document }
        assertEquals(positionedWire, ProStore.encode(snapshot(work).document))
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == scaled.document }

        option("Save project")
        waitText("Editable Pro project saved")
        val scaledSaved = requireNotNull(ProStore.loadNamed(work.context, work.name)).content.document
        assertEquals(scaled.document, scaledSaved)
        val scaledWire = ProStore.encode(scaledSaved)
        assertEquals(105, JSONObject(scaledWire).getInt("version"))
        assertNull(ProStore.decode(JSONObject(scaledWire).put("version", 104).toString()))
        assertNull(ProStore.decode(JSONObject(positionedWire).put("version", 105).toString()))
        openNamed(scaledSaved)
        assertArrayEquals(scaledPixels, exportPng(work, owned, chooseFormat = true))

        openGroupMask()
        val beforeRotation = snapshot(work)
        val scaledPlacement = groupMask(beforeRotation.document).placement
        tag("pro-group-mask-position")
        val rotation = rule.onNodeWithTag("pro-group-mask-position-rotation").performScrollTo()
        rotation.performTextReplacement("180.01")
        rule.onNodeWithTag("pro-group-mask-position-apply").assertIsNotEnabled()
        rotation.performTextReplacement("90")
        rule.onNodeWithTag("pro-group-mask-position-apply").assertIsDisplayed().assertIsEnabled().performClick()
        rule.waitUntil(15_000) { groupMask(work.document.value).placement.rotationHundredths == 9_000 }
        val rotated = snapshot(work)
        assertCheckpoint(beforeRotation, rotated)
        assertEquals(beforeRotation.document.layers, rotated.document.layers)
        assertEquals(scaledPlacement.copy(rotationHundredths = 9_000), groupMask(rotated.document).placement)
        assertEquals(groupMask(beforeRotation.document),
            groupMask(rotated.document).copy(placement = scaledPlacement))
        val rotatedPixels = exportPng(work, owned, chooseFormat = false)
        assertFalse(scaledPixels.contentEquals(rotatedPixels))
        verifyAlpha("Independently rotated whole mask", rotatedPixels, fixedDy, 4, -4,
            scale = 2, rotatedQuarterTurn = true)

        val rotationOnly = groupMask(rotated.document).copy(placement = ProGroupMaskPlacement(rotationHundredths = 9_025))
        val rotationOnlyTree = requireNotNull(rotated.document.layerTree?.groupMask(groupId, rotationOnly))
        val rotationOnlyDocument = rotated.document.copy(layerTree = rotationOnlyTree)
        assertEquals(rotationOnlyDocument, ProStore.decode(ProStore.encode(rotationOnlyDocument)))
        assertThrows(ProOraRejected::class.java) {
            ProOraInterop.prepareExport(work.context, rotationOnlyDocument, work.name)
        }
        assertThrows(ProPsdRejected::class.java) {
            ProPsdNativeBridge.prepareExport(work.context, rotationOnlyDocument, work.name)
        }

        history("Undo")
        rule.waitUntil(15_000) { work.document.value == beforeRotation.document }
        assertEquals(scaledWire, ProStore.encode(snapshot(work).document))
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == rotated.document }

        option("Save project")
        waitText("Editable Pro project saved")
        val rotatedSaved = requireNotNull(ProStore.loadNamed(work.context, work.name)).content.document
        assertEquals(rotated.document, rotatedSaved)
        val rotatedWire = ProStore.encode(rotatedSaved)
        assertEquals(106, JSONObject(rotatedWire).getInt("version"))
        assertNull(ProStore.decode(JSONObject(rotatedWire).put("version", 105).toString()))
        assertNull(ProStore.decode(JSONObject(scaledWire).put("version", 106).toString()))
        openNamed(rotatedSaved)
        assertArrayEquals(rotatedPixels, exportPng(work, owned, chooseFormat = true))
        assertArrayEquals(sourceBytes, bytes(work.photo))

        verifyNonsquareRotation(rotationOnly, imported)
    }

    @Test fun groupCanvasTransformKeepsLinkedMaskWithContentAndLeavesFixedMaskInPlace() =
        verifyGroupCanvasTransform(nested = false)

    @Test fun nestedGroupTransformsLinkedAndFixedMasksWithoutChangingTheParentOrSibling() =
        verifyGroupCanvasTransform(nested = true)

    private fun verifyGroupCanvasTransform(nested: Boolean) = withWork { work, owned ->
        val sourceBytes = bytes(work.photo)
        val size = ProPixelSize(EDGE, EDGE)
        val reference = rectangle("Outside group", .18f, .18f, Color.RED).withNewLayerId()
        val photo = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = "Group photo", x = .625f, y = .5f, scale = .25f)
                .withNewLayerId(), size
        )
        val child = rectangle("Other group layer", .6875f, .65625f, Color.BLUE).withNewLayerId()
        val groupId = id()
        val mask = ProGroupMask(id(), groupId, size, selection = ProCompoundSelection(listOf(ProSelectionOperation(
            ProSelectionCombine.REPLACE, ProSelectionShape.Rectangle(76.0 / EDGE, 60.0 / EDGE, 84.0 / EDGE, 68.0 / EDGE)
        ))), placement = ProGroupMaskPlacement(linked = true))
        fun node(layer: ProLayer) = ProLayerNode.Layer(requireNotNull(layer.layerId))
        val group = ProLayerNode.Group(groupId, "Transform these layers", listOf(node(photo), node(child)), mask = mask)
        val parent = if (nested) {
            val parentId = id()
            val parentMask = ProGroupMask(id(), parentId, size, selection = ProCompoundSelection(listOf(
                ProSelectionOperation(ProSelectionCombine.REPLACE,
                    ProSelectionShape.Rectangle(0.0, 0.0, 1.0, 96.0 / EDGE))
            )), placement = ProGroupMaskPlacement(linked = true))
            ProLayerNode.Group(parentId, "Parent with its own mask", listOf(node(reference), group), mask = parentMask)
        } else null
        val roots = if (parent != null) listOf(parent) else listOf(node(reference), group)
        val original = ProDocument(listOf(reference, photo, child), canvasSize = size,
            background = ProBackground.TRANSPARENT, layerTree = ProLayerTree(roots))
        if (parent != null) {
            val overlay = rectangle("Outside clip", .5f, .5f, Color.MAGENTA).withNewLayerId()
            val protected = original.copy(layers = original.layers + overlay,
                layerTree = ProLayerTree(listOf(parent, node(overlay).copy(locked = true, clippingBase = parent.id))))
            assertFalse(ProLayerArrangement.canOffsetGroup(protected, groupId))
            assertTrue(ProLayerArrangement.transformGroup(protected, groupId, 8, 0, 100, 0) is
                ProArrangementResult.Declined)
            assertTrue(ProLayerArrangement.transformGroup(protected, groupId, 0, 0, 200, 90) is
                ProArrangementResult.Declined)
        }

        fun openNamed(expected: ProDocument) {
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == expected && work.session.value.saveTarget.savedRef?.name == work.name
            }
            waitForEditableCanvas()
        }

        fun groupMask(document: ProDocument): ProGroupMask =
            requireNotNull((document.layerTree?.node(groupId) as? ProLayerNode.Group)?.mask)

        fun setTransformInput(fieldTag: String, value: String) {
            val field = rule.onNodeWithTag(fieldTag).performScrollTo().assertIsEnabled()
            field.performSemanticsAction(SemanticsActions.SetText) { setText ->
                assertTrue("The mounted $fieldTag field refused $value", setText(AnnotatedString(value)))
            }
            field.assert(hasText(value, substring = false))
        }

        fun openTransform(scaleAndRotate: Boolean = true) {
            rule.openProTool("Layers")
            tag("pro-group-$groupId")
            tag("pro-group-offset")
            if (scaleAndRotate) {
                setTransformInput("pro-group-transform-scale", "200")
                setTransformInput("pro-group-transform-angle", "90")
                rule.onNodeWithTag("pro-group-transform-scale").assert(hasText("200", substring = false))
            }
        }

        fun assertParentUnchanged(document: ProDocument, innerMask: ProGroupMask) {
            if (parent != null) {
                val expected = parent.copy(children = listOf(node(reference), group.copy(mask = innerMask)))
                assertEquals(expected, document.layerTree?.roots?.single())
            }
        }

        fun applyTransform() {
            rule.onNodeWithTag("pro-group-offset-apply").assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.document.value.layers[1].rotationDegrees == 90f }
        }

        assertTrue(ProStore.save(work.context, work.name, original))
        openNamed(original)
        val originalPixels = exportPng(work, owned, chooseFormat = true)
        val outside = originalPixels.map { if (it == Color.GREEN) 0 else it }.toIntArray()
        if (nested) {
            val beforeOffset = snapshot(work)
            openTransform(scaleAndRotate = false)
            setTransformInput("pro-group-offset-x", "8")
            rule.onNodeWithTag("pro-group-offset-apply").assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.document.value.layers[1].x == .6875f }
            val offset = snapshot(work)
            assertCheckpoint(beforeOffset, offset)
            assertEquals(listOf(reference, photo.copy(x = .6875f), child.copy(x = .75f)), offset.document.layers)
            val shifted = mask.copy(placement = mask.placement.copy(x = .0625))
            assertEquals(shifted, groupMask(offset.document))
            assertParentUnchanged(offset.document, shifted)
            val expectedOffset = outside.copyOf()
            for (row in 60 until 68) for (column in 84 until 92) expectedOffset[row * EDGE + column] = Color.GREEN
            assertArrayEquals(expectedOffset, exportPng(work, owned, chooseFormat = false))
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == original }
        }
        val before = snapshot(work)
        openTransform()
        tapText("Cancel")
        val cancelled = snapshot(work)
        assertEquals(before.document, cancelled.document)
        assertEquals(before.session.history, cancelled.session.history)
        assertEquals(before.session.contentRevision, cancelled.session.contentRevision)

        openTransform()
        applyTransform()
        val linked = snapshot(work)
        assertCheckpoint(before, linked)
        val transformedLayers = listOf(reference,
            photo.copy(x = .5f, y = .75f, scale = .5f, rotationDegrees = 90f),
            child.copy(x = .1875f, y = .875f, scale = 2f, rotationDegrees = 90f))
        assertEquals(transformedLayers, linked.document.layers)
        val expectedMask = mask.copy(placement = mask.placement.copy(scalePercent = 200, rotationHundredths = 9_000))
        assertEquals(expectedMask, groupMask(linked.document))
        assertParentUnchanged(linked.document, expectedMask)
        val linkedPixels = exportPng(work, owned, chooseFormat = false)
        val expectedLinked = outside.copyOf()
        val lastLinkedRow = if (nested) 96 else 104
        for (row in 88 until lastLinkedRow) for (column in 56 until 72) expectedLinked[row * EDGE + column] = Color.GREEN
        assertArrayEquals(expectedLinked, linkedPixels)

        history("Undo")
        rule.waitUntil(15_000) { work.document.value == original }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == linked.document }
        option("Save project")
        waitText("Editable Pro project saved")
        assertEquals(linked.document, requireNotNull(ProStore.loadNamed(work.context, work.name)).content.document)

        history("Undo")
        rule.waitUntil(15_000) { work.document.value == original }
        rule.openProTool("Layers")
        tag("pro-group-$groupId")
        rule.openProTool("Mask")
        tag("pro-group-mask-link")
        rule.waitUntil(15_000) { !groupMask(work.document.value).placement.linked }
        val fixedMask = groupMask(work.document.value)
        openTransform()
        applyTransform()
        val fixed = snapshot(work).document
        assertEquals(transformedLayers, fixed.layers)
        assertEquals(fixedMask, groupMask(fixed))
        assertParentUnchanged(fixed, fixedMask)
        // The rotated photo starts at row 64. The fixed mask still spans rows 60–67.
        val expectedFixed = outside.copyOf()
        for (row in 64 until 68) for (column in 76 until 84) expectedFixed[row * EDGE + column] = Color.GREEN
        assertArrayEquals(expectedFixed, exportPng(work, owned, chooseFormat = false))

        openNamed(linked.document)
        assertArrayEquals(linkedPixels, exportPng(work, owned, chooseFormat = true))
        assertParentUnchanged(work.document.value, expectedMask)
        assertArrayEquals(sourceBytes, bytes(work.photo))
    }

    private fun verifyNonsquareRotation(mask: ProGroupMask, imported: Boolean) {
        val size = ProPixelSize(80, 48)
        val selection = if (imported) null else ProCompoundSelection(listOf(ProSelectionOperation(
            ProSelectionCombine.REPLACE, ProSelectionShape.Rectangle(24.0 / 80, 10.0 / 48, 38.0 / 80, 27.0 / 48)
        )))
        val pixelBase = if (imported) ProGroupMaskPixelBase(24, 10,
            ProImportedPixelMask(ProPixelSize(14, 17), 255, ByteArray(14 * 17) { 190.toByte() })) else null
        val rotated = mask.copy(artboard = size, selection = selection, coverage = ProMaskCoverage(),
            pixelBase = pixelBase, density = 255, placement = mask.placement.copy(rotationHundredths = 9_000))
        val sampler = requireNotNull(rotated.samplerFor(rotated.groupId, size))
        val alpha = ByteArray(size.width * size.height)
        sampler.fill(ProSelectionTile(size.width, size.height), alpha)
        val knownAlpha = ByteArray(alpha.size) { offset ->
            val x = offset % size.width + .5
            val y = offset / size.width + .5
            val sourceX = 40 + y - 24
            val sourceY = 24 - (x - 40)
            val inside = sourceX >= 24 && sourceX < 38 && sourceY >= 10 && sourceY < 27
            (if (inside) {
                if (imported) 190 else 255
            } else {
                if (imported) 255 else 0
            }).toByte()
        }
        assertArrayEquals("Quarter turn on a nonsquare artboard", knownAlpha, alpha)
        val point = requireNotNull(sampler.pointAt(45.5, 12.5))
        assertEquals(28.5f / 80, point.x, .000001f)
        assertEquals(18.5f / 48, point.y, .000001f)
    }

    private fun rectangle(name: String, x: Float, y: Float, color: Int) =
        ProLayer("", name = name, x = x, y = y, kind = ProLayerKind.SHAPE,
            edits = EditDocument(creative = CreativeDocument(shapes = listOf(
                ShapeOverlay(width = .125f, height = .125f, color = color, filled = true)
            ))))

    private data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int)

    private fun boxes(pixels: IntArray): List<Box> = listOf(Color.RED, Color.GREEN, Color.BLUE).map { bounds(pixels, it) }

    private fun bounds(pixels: IntArray, color: Int): Box {
        val selected = pixels.indices.filter { Color.alpha(pixels[it]) > 0 &&
            (pixels[it] and 0xffffff) == (color and 0xffffff) }
        assertTrue(selected.isNotEmpty())
        return Box(selected.minOf { it % EDGE }, selected.minOf { it / EDGE },
            selected.maxOf { it % EDGE } + 1, selected.maxOf { it / EDGE } + 1)
    }

    private fun assertCheckpoint(before: Snapshot, after: Snapshot) {
        assertEquals(before.session.history.undo.size + 1, after.session.history.undo.size)
        assertEquals(before.document, after.session.history.undo.last().document)
        assertEquals(before.session.contentRevision + 1L, after.session.contentRevision)
        assertEquals(before.session.sourceRevision, after.session.sourceRevision)
    }

    private fun tag(id: String) =
        rule.onNodeWithTag(id).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }

    private fun id() = UUID.randomUUID().toString()

    private fun history(label: String) =
        rule.onNodeWithContentDescription(label, substring = false).assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }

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

    private fun exportPng(work: Work, owned: MutableList<Uri>, chooseFormat: Boolean): IntArray {
        val output = media("output") { it.write(byteArrayOf(31, 47, 59, 71)) }.also { owned += it }
        rule.runOnIdle { work.output = output }
        option("Export image…")
        if (chooseFormat) {
            tapText("JPEG · JPG  ▾")
            tapText("PNG · Lossless")
        }
        tapText("Save PNG")
        rule.waitUntil(15_000) {
            val png = bytes(output)
            png.size > PNG_END.size && png.takeLast(PNG_END.size) == PNG_END &&
                PendingExportJournal(work.context.filesDir).read(ExportWorkspace.PRO) == null
        }
        waitText("Exported 128 × 128.", substring = true)
        val image = requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream))
        try {
            assertEquals(EDGE, image.width)
            assertEquals(EDGE, image.height)
            return IntArray(EDGE * EDGE).also { image.getPixels(it, 0, EDGE, 0, 0, EDGE, EDGE) }
        } finally {
            image.recycle()
        }
    }

    private fun withWork(test: (Work, MutableList<Uri>) -> Unit) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-arrangement-gesture-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var fixture: Work? = null
        try {
            val photo = media("source") { out ->
                val bitmap = Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(Color.GREEN)
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                } finally {
                    bitmap.recycle()
                }
            }.also { owned += it }
            val current = Work(context, photo, "Arrangement " + System.nanoTime().toString().takeLast(10))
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
        } finally {
            fixture?.let { current ->
                rule.runOnIdle { current.mounted.value = false }
                rule.waitForIdle()
                ProStore.delete(context, current.name)
            }
            owned.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    private fun media(role: String, write: (OutputStream) -> Unit): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-arrangement-$role-${System.nanoTime()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use(write)
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))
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
        const val EDGE = 128
        val PNG_END = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
    }
}