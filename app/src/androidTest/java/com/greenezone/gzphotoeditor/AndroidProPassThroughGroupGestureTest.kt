package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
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
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import com.greenezone.gzphotoeditor.editor.EmbeddedProSources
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

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProCompoundSelection
import com.greenezone.gzphotoeditor.editor.ProGroupCompositing
import com.greenezone.gzphotoeditor.editor.ProGroupBevelLight
import com.greenezone.gzphotoeditor.editor.ProGroupShadow
import com.greenezone.gzphotoeditor.editor.ProGroupStrokeColor
import com.greenezone.gzphotoeditor.editor.ProGroupMask
import com.greenezone.gzphotoeditor.editor.ProImageGeometry
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerKind
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.ProLayerTree
import com.greenezone.gzphotoeditor.editor.ProActionCapture
import com.greenezone.gzphotoeditor.editor.ProActionStep
import com.greenezone.gzphotoeditor.editor.ProEffectActions
import com.greenezone.gzphotoeditor.editor.ProEffectBrightnessRange
import com.greenezone.gzphotoeditor.editor.ProEffectInstance
import com.greenezone.gzphotoeditor.editor.ProEffectOwner
import com.greenezone.gzphotoeditor.editor.ProEffectRangeChannel
import com.greenezone.gzphotoeditor.editor.ProEffectScope
import com.greenezone.gzphotoeditor.editor.ProEffectStack
import com.greenezone.gzphotoeditor.editor.ProMaskCoverage
import com.greenezone.gzphotoeditor.editor.ProMaskPoint
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProMaskStroke
import com.greenezone.gzphotoeditor.editor.ProMath
import com.greenezone.gzphotoeditor.editor.ProPaintedEffectMask
import com.greenezone.gzphotoeditor.editor.ProPixelEffect
import com.greenezone.gzphotoeditor.editor.ProPrecisionTransform
import com.greenezone.gzphotoeditor.editor.ProRaster
import com.greenezone.gzphotoeditor.editor.ProSelection
import com.greenezone.gzphotoeditor.editor.ProSelectionCombine
import com.greenezone.gzphotoeditor.editor.ProSelectionKind
import com.greenezone.gzphotoeditor.editor.ProToolMath
import com.greenezone.gzphotoeditor.editor.ProSelectionOperation
import com.greenezone.gzphotoeditor.editor.ProSelectionShape
import com.greenezone.gzphotoeditor.editor.withNewLayerId
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AndroidProPassThroughGroupGestureTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val canvas get() = rule.onNodeWithTag("pro-canvas")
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
        val group get() = document.layerTree?.roots?.filterIsInstance<ProLayerNode.Group>()?.single()
    }

    @Test fun groupModeUsesTheActualBackdropAndSurvivesNamedReopen() = withWork { work, outputFolder ->
        val source = bytes(work.photo)
        val size = ProPixelSize(EDGE, EDGE)
        val backdrop = ProImageGeometry.recordImport(ProLayer(work.photo.toString(), name = "Backdrop").withNewLayerId(), size)
        val inversion = ProLayer("", name = "Invert inside group", kind = ProLayerKind.ADJUSTMENT,
            effect = ProPixelEffect.INVERT).withNewLayerId()
        val neutral = ProLayer("", name = "Neutral adjustment", kind = ProLayerKind.ADJUSTMENT).withNewLayerId()
        val groupId = UUID.randomUUID().toString()
        val group = ProLayerNode.Group(groupId, "Backdrop adjustment", listOf(
            ProLayerNode.Layer(requireNotNull(inversion.layerId)), ProLayerNode.Layer(requireNotNull(neutral.layerId))
        ))
        val tree = ProLayerTree(listOf(ProLayerNode.Layer(requireNotNull(backdrop.layerId)), group))
        val legacy = ProDocument(listOf(backdrop, inversion, neutral), background = ProBackground.TRANSPARENT,
            canvasSize = size, layerTree = tree)
        val legacyWire = ProStore.encode(legacy)
        assertEquals(10, JSONObject(legacyWire).getInt("version"))
        assertEquals(legacyWire, ProStore.encode(requireNotNull(ProStore.decode(legacyWire))))
        assertTrue(ProStore.save(work.context, work.name, legacy))
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == legacy }
        waitForEditableCanvas()
        assertEquals(BACKDROP, canvasPixel(.5f, .5f))

        rule.openProTool("Layers")
        tag("pro-group-$groupId")
        assertCompositing("Isolated")
        val before = snapshot(work)
        tag("pro-group-compositing")
        rule.waitUntil(15_000) { currentMode(work, groupId) == ProGroupCompositing.PASS_THROUGH &&
            canvasPixel(.5f, .5f) == INVERTED }
        val after = snapshot(work)
        assertCompositing("Pass through")
        assertEquals(before.document.layers, after.document.layers)
        assertEquals(before.session.history.undo.size + 1, after.session.history.undo.size)
        assertEquals(before.document, after.session.history.undo.last().document)
        assertEquals(before.session.contentRevision + 1L, after.session.contentRevision)
        assertEquals(before.session.sourceRevision, after.session.sourceRevision)

        history("Undo")
        rule.waitUntil(15_000) { work.document.value == legacy && canvasPixel(.5f, .5f) == BACKDROP }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == after.document && canvasPixel(.5f, .5f) == INVERTED }
        rule.openProTool("Layers")
        tag("pro-group-$groupId")
        rule.onNodeWithTag("pro-group-opacity").performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.5f)) }
        rule.waitUntil(15_000) {
            (work.document.value.layerTree?.node(groupId) as? ProLayerNode.Group)?.opacity == .5f &&
                canvasPixel(.5f, .5f) == HALF
        }
        val edited = snapshot(work)
        assertEquals(group.children, edited.group?.children)
        assertEquals(ProGroupCompositing.PASS_THROUGH, edited.group?.compositing)
        val rendered = exportPng(work, outputFolder, chooseFormat = true)
        assertEquals(EDGE * EDGE, rendered.size)
        assertTrue(rendered.all { it == HALF })

        option("Save project")
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(edited.document, saved.content.document)
        assertEquals(23, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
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
        assertArrayEquals(rendered, exportPng(work, outputFolder, chooseFormat = true))
        rule.openProTool("Layers")
        tag("pro-group-$groupId")
        assertCompositing("Pass through")
        assertArrayEquals(source, bytes(work.photo))
        assertEquals(0, work.pickedPhotos)
        assertEquals(2, work.outputPickers)
    }

    @Test fun isolatedGroupInvertUsesTheActualEffectsDeckAndSurvivesNamedReopen() = withWork(
        sourcePixel = { index ->
            when (index % EDGE) {
                in 0..11 -> Color.RED
                in 12..23 -> Color.BLUE
                in 24..35 -> Color.argb(128, 255, 0, 0)
                in 36..47 -> Color.TRANSPARENT
                else -> Color.GREEN
            }
        }
    ) { work, outputFolder ->
        val source = bytes(work.photo)
        val size = ProPixelSize(EDGE, EDGE)
        val child = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = "Original stripes").withNewLayerId(), size
        )
        val groupId = UUID.randomUUID().toString()
        val mask = ProGroupMask(UUID.randomUUID().toString(), groupId, size, ProCompoundSelection(listOf(
            ProSelectionOperation(ProSelectionCombine.REPLACE, ProSelectionShape.Rectangle(0.0, 0.0, .75, 1.0))
        )))
        val group = ProLayerNode.Group(groupId, "Masked stripes",
            listOf(ProLayerNode.Layer(requireNotNull(child.layerId))), mask = mask)
        val baseline = ProDocument(listOf(child), background = ProBackground.TRANSPARENT, canvasSize = size,
            layerTree = ProLayerTree(listOf(group)))
        assertTrue(ProStore.save(work.context, work.name, baseline))
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == baseline }
        waitForEditableCanvas()
        rule.waitUntil(15_000) { canvasPixel(.125f, .5f) == Color.RED }

        fun openGroupEffects() {
            rule.openProTool("Layers")
            tag("pro-group-$groupId")
            rule.openProTool("Effects")
            waitText("${group.name} · Effects")
        }
        openGroupEffects()
        val before = snapshot(work)
        waitText("Add Invert")
        tag("pro-group-effect-add")
        rule.waitUntil(15_000) {
            (work.document.value.layerTree?.node(groupId) as? ProLayerNode.Group)?.effectStack != null &&
                canvasPixel(.125f, .5f) == Color.CYAN
        }
        val on = snapshot(work)
        val appliedGroup = requireNotNull(on.group)
        val invert = requireNotNull(appliedGroup.effectStack?.effects?.singleOrNull())
        assertEquals(ProPixelEffect.INVERT, invert.kind)
        assertEquals(.5f, invert.amount, 0f)
        assertEquals(255, invert.strength)
        assertTrue(invert.enabled)
        assertEquals(group, appliedGroup.copy(effectStack = null))
        assertEquals(before.document.layers, on.document.layers)
        assertEquals(before.document, on.session.history.undo.last().document)
        assertEquals(before.session.contentRevision + 1L, on.session.contentRevision)
        assertEquals(before.session.sourceRevision, on.session.sourceRevision)

        waitText("Disable Invert")
        tag("pro-group-effect-toggle")
        rule.waitUntil(15_000) {
            (work.document.value.layerTree?.node(groupId) as? ProLayerNode.Group)
                ?.effectStack?.effects?.singleOrNull()?.enabled == false &&
                canvasPixel(.125f, .5f) == Color.RED
        }
        val off = snapshot(work)
        assertEquals(invert.copy(enabled = false), off.group?.effectStack?.effects?.singleOrNull())
        assertEquals(on.document, off.session.history.undo.last().document)
        waitText("Enable Invert")
        tag("pro-group-effect-toggle")
        rule.waitUntil(15_000) { work.document.value == on.document && canvasPixel(.125f, .5f) == Color.CYAN }

        waitText("Remove Invert")
        tag("pro-group-effect-remove")
        rule.waitUntil(15_000) { work.document.value == baseline && canvasPixel(.125f, .5f) == Color.RED }
        val removed = snapshot(work)
        assertEquals(on.document, removed.session.history.undo.last().document)
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == on.document && canvasPixel(.125f, .5f) == Color.CYAN }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == baseline && canvasPixel(.125f, .5f) == Color.RED }
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == on.document && canvasPixel(.125f, .5f) == Color.CYAN }

        val pixels = exportPng(work, outputFolder, chooseFormat = true)
        fun at(x: Int) = pixels[EDGE / 2 * EDGE + x]
        assertEquals("Red child output becomes cyan", Color.CYAN, at(6))
        assertEquals("Blue child output becomes yellow", Color.YELLOW, at(18))
        assertEquals("The effect preserves partially transparent input alpha", Color.argb(128, 0, 255, 255), at(30))
        assertEquals("Source transparency stays transparent", Color.TRANSPARENT, at(42))
        assertEquals("The mask still hides the formerly opaque green stripe", Color.TRANSPARENT, at(55))

        option("Save project")
        waitText("Editable Pro project saved")
        val named = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(on.document, named.content.document)
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == named.content.document && work.session.value.saveTarget.savedRef == named.project
        }
        assertEquals(invert, snapshot(work).group?.effectStack?.effects?.singleOrNull())
        assertArrayEquals(pixels, exportPng(work, outputFolder, chooseFormat = true))
        openGroupEffects()
        waitText("Disable Invert")
        assertArrayEquals(source, bytes(work.photo))
        assertEquals(0, work.pickedPhotos)
        assertEquals(2, work.outputPickers)
    }

    @Test fun orderedGroupPointEffectsCommitOnlyTheSelectedGroupAndReopenExactPixels() = withWork(
        sourcePixel = { index -> if (index % EDGE < 48) Color.rgb(128, 128, 128) else Color.TRANSPARENT }
    ) { work, outputFolder ->
        val original = bytes(work.photo)
        val size = ProPixelSize(EDGE, EDGE)
        val child = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = "Held gray").withNewLayerId(), size
        )
        val otherChild = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = "Independent sibling").withNewLayerId(), size
        )
        val sibling = ProLayerNode.Group(UUID.randomUUID().toString(), "Sibling",
            listOf(ProLayerNode.Layer(requireNotNull(otherChild.layerId))), visible = false)
        val groupId = UUID.randomUUID().toString()
        val threshold = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.THRESHOLD, amount = .75f)
        val stack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId), listOf(threshold))
        val group = ProLayerNode.Group(groupId, "Ordered gray",
            listOf(ProLayerNode.Layer(requireNotNull(child.layerId))), effectStack = stack)
        val baseline = ProDocument(listOf(otherChild, child), background = ProBackground.TRANSPARENT,
            canvasSize = size, layerTree = ProLayerTree(listOf(sibling, group)))
        assertTrue(ProStore.save(work.context, work.name, baseline))
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == baseline }
        waitForEditableCanvas()
        rule.waitUntil(15_000) { canvasPixel(.125f, .5f) == Color.BLACK }

        fun stackIn(document: ProDocument) =
            (document.layerTree?.node(groupId) as? ProLayerNode.Group)?.effectStack?.effects.orEmpty()
        fun stackNow() = stackIn(work.document.value)
        fun selectAmount() = rule.onNodeWithTag("pro-effects-amount").performScrollTo()
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(Offset(width * .40f, center.y)) }
        fun assertPixels(pixels: IntArray, expected: Int) {
            assertEquals(expected, pixels[EDGE / 2 * EDGE + 6])
            assertEquals(Color.TRANSPARENT, pixels[EDGE / 2 * EDGE + 55])
        }

        fun openOrderedGroupEffects() {
            rule.openProTool("Layers")
            tag("pro-group-$groupId")
            rule.openProTool("Effects")
            waitText("${group.name} · Effects")
        }

        openOrderedGroupEffects()
        tag("pro-effects-add")
        tag("pro-effects-add-invert")
        rule.waitUntil(15_000) {
            stackNow().map { it.kind } == listOf(ProPixelEffect.THRESHOLD, ProPixelEffect.INVERT) &&
                canvasPixel(.125f, .5f) == Color.WHITE
        }
        val added = snapshot(work)
        val invert = stackIn(added.document).last()
        assertEquals(baseline, added.session.history.undo.last().document)
        tag("pro-effect-instance-${invert.id}")
        tag("pro-effects-move-up")
        rule.waitUntil(15_000) { stackNow() == listOf(invert, threshold) && canvasPixel(.125f, .5f) == Color.BLACK }
        val moved = snapshot(work)
        assertEquals(added.document, moved.session.history.undo.last().document)
        assertPixels(exportPng(work, outputFolder, chooseFormat = true), Color.BLACK)

        openOrderedGroupEffects()
        tag("pro-effect-instance-${threshold.id}")
        val beforeSetting = snapshot(work)
        val moveBeforeDraft = requireNotNull(rule.onNodeWithTag("pro-effects-move-up")
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        selectAmount()
        rule.onNodeWithTag("pro-effects-apply-setting").performScrollTo().assertIsDisplayed().assertIsEnabled()
        rule.runOnIdle { moveBeforeDraft() }
        assertEquals(beforeSetting, snapshot(work))
        rule.onNodeWithTag("pro-effects-apply-setting").assertIsDisplayed().assertIsEnabled()
        tag("pro-effects-cancel-setting")
        assertEquals(beforeSetting, snapshot(work))
        selectAmount()
        tag("pro-effects-apply-setting")
        rule.waitUntil(15_000) {
            (stackNow().lastOrNull()?.amount ?: -1f) in .32f..0.48f && canvasPixel(.125f, .5f) == Color.WHITE
        }
        val applied = snapshot(work)
        assertEquals(beforeSetting.document, applied.session.history.undo.last().document)
        assertEquals(beforeSetting.session.contentRevision + 1L, applied.session.contentRevision)
        assertEquals(beforeSetting.session.sourceRevision, applied.session.sourceRevision)
        assertEquals(sibling, applied.document.layerTree?.node(sibling.id))
        assertEquals(baseline.layers, applied.document.layers)
        assertEquals(listOf(invert.id, threshold.id), stackIn(applied.document).map { it.id })
        val appliedPixels = exportPng(work, outputFolder, chooseFormat = false)
        assertPixels(appliedPixels, Color.WHITE)

        option("Save project")
        waitText("Editable Pro project saved")
        val named = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(applied.document, named.content.document)
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == applied.document && work.session.value.saveTarget.savedRef == named.project
        }
        waitForEditableCanvas()
        assertArrayEquals(appliedPixels, exportPng(work, outputFolder, chooseFormat = true))
        assertArrayEquals(original, bytes(work.photo))
    }

    @Test fun groupBrightnessRangeUsesThePreviousEffectAndRestoresTheExactOutput() = withWork(
        sourcePixel = { index ->
            when (index % EDGE) {
                in 0..15 -> Color.rgb(100, 100, 100)
                in 16..27 -> Color.rgb(180, 180, 180)
                in 28..39 -> Color.rgb(24, 24, 24)
                in 40..51 -> Color.rgb(221, 221, 221)
                else -> Color.TRANSPARENT
            }
        }
    ) { work, outputFolder ->
        val original = bytes(work.photo)
        val size = ProPixelSize(EDGE, EDGE)
        val child = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = "Range reference").withNewLayerId(), size
        )
        val groupId = UUID.randomUUID().toString()
        val threshold = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.THRESHOLD)
        val invert = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.INVERT)
        val stack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId), listOf(threshold, invert))
        val group = ProLayerNode.Group(groupId, "Conditional gray",
            listOf(ProLayerNode.Layer(requireNotNull(child.layerId))), effectStack = stack)
        val baseline = ProDocument(listOf(child), background = ProBackground.TRANSPARENT,
            canvasSize = size, layerTree = ProLayerTree(listOf(group)))
        assertTrue(ProStore.save(work.context, work.name, baseline))
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == baseline }
        waitForEditableCanvas()
        rule.waitUntil(15_000) { canvasPixel(.125f, .5f) == Color.WHITE }

        fun openInvertRangeDeck() {
            rule.openProTool("Layers")
            tag("pro-group-$groupId")
            rule.openProTool("Effects")
            waitText("${group.name} · Effects")
            tag("pro-effect-instance-${invert.id}")
        }
        fun currentEffects() = (work.document.value.layerTree?.node(groupId) as? ProLayerNode.Group)
            ?.effectStack?.effects.orEmpty()
        fun assertStripePixels(pixels: IntArray, first: Int, second: Int) {
            val row = EDGE / 2 * EDGE
            assertEquals(first, pixels[row + 8])
            assertEquals(second, pixels[row + 22])
            assertEquals(Color.BLACK, pixels[row + 33])
            assertEquals(Color.WHITE, pixels[row + 45])
            assertEquals(Color.TRANSPARENT, pixels[row + 58])
        }

        openInvertRangeDeck()
        val initial = snapshot(work)
        val moveBeforeRangeDraft = requireNotNull(rule.onNodeWithTag("pro-effects-move-up")
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        tag("pro-effects-brightness-open")
        tag("pro-effects-brightness-cancel")
        assertEquals(initial, snapshot(work))

        tag("pro-effects-brightness-open")
        rule.onNodeWithTag("pro-effects-brightness-apply").performScrollTo().assertIsDisplayed().assertIsEnabled()
        rule.runOnIdle { moveBeforeRangeDraft() }
        assertEquals(initial, snapshot(work))
        tag("pro-effects-brightness-apply")
        val range = ProEffectBrightnessRange(64, 191)
        rule.waitUntil(15_000) {
            currentEffects() == listOf(threshold, invert.copy(brightnessRange = range)) &&
                canvasPixel(.125f, .5f) == Color.BLACK
        }
        val restricted = snapshot(work)
        assertEquals(initial.document, restricted.session.history.undo.last().document)
        assertEquals(initial.session.contentRevision + 1L, restricted.session.contentRevision)
        assertEquals(initial.session.sourceRevision, restricted.session.sourceRevision)
        assertStripePixels(exportPng(work, outputFolder, chooseFormat = true), Color.BLACK, Color.WHITE)

        openInvertRangeDeck()
        tag("pro-effects-move-up")
        rule.waitUntil(15_000) {
            currentEffects() == listOf(invert.copy(brightnessRange = range), threshold) &&
                canvasPixel(.125f, .5f) == Color.WHITE
        }
        val reordered = snapshot(work)
        assertEquals(restricted.document, reordered.session.history.undo.last().document)
        assertEquals(baseline.layers, reordered.document.layers)
        val reorderedPixels = exportPng(work, outputFolder, chooseFormat = false)
        assertStripePixels(reorderedPixels, Color.WHITE, Color.BLACK)

        option("Save project")
        waitText("Editable Pro project saved")
        val named = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(reordered.document, named.content.document)
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == reordered.document && work.session.value.saveTarget.savedRef == named.project
        }
        waitForEditableCanvas()
        assertArrayEquals(reorderedPixels, exportPng(work, outputFolder, chooseFormat = true))
        assertArrayEquals(original, bytes(work.photo))
    }

    @Test fun groupRedRangeUsesThePreviousStageAndKeepsExactPixelsAfterNamedReopen() = withWork(
        sourcePixel = { index ->
            when (index % EDGE) {
                in 0..15 -> Color.rgb(100, 0, 0)
                in 16..31 -> Color.rgb(0, 200, 200)
                in 32..47 -> Color.argb(128, 100, 0, 0)
                else -> Color.TRANSPARENT
            }
        }
    ) { work, outputFolder ->
        val source = bytes(work.photo)
        val size = ProPixelSize(EDGE, EDGE)
        val child = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = "RGB source").withNewLayerId(), size
        )
        val groupId = UUID.randomUUID().toString()
        val threshold = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.THRESHOLD)
        val invert = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.INVERT)
        val owner = ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId)
        val group = ProLayerNode.Group(groupId, "Conditional color",
            listOf(ProLayerNode.Layer(requireNotNull(child.layerId))),
            effectStack = ProEffectStack(owner, listOf(threshold, invert)))
        val baseline = ProDocument(listOf(child), background = ProBackground.TRANSPARENT,
            canvasSize = size, layerTree = ProLayerTree(listOf(group)))
        assertTrue(ProStore.save(work.context, work.name, baseline))
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == baseline }
        waitForEditableCanvas()
        rule.waitUntil(15_000) { canvasPixel(.125f, .5f) == Color.WHITE }

        fun selectGroupInvert() {
            rule.openProTool("Layers")
            tag("pro-group-$groupId")
            rule.openProTool("Effects")
            waitText("${group.name} · Effects")
            tag("pro-effect-instance-${invert.id}")
        }
        fun effectsNow() = (work.document.value.layerTree?.node(groupId) as? ProLayerNode.Group)
            ?.effectStack?.effects.orEmpty()
        fun assertStripes(pixels: IntArray, redResult: Int) {
            val row = EDGE / 2 * EDGE
            // A red 100 sample is in range. A cyan sample is in brightness
            // range but has red 0, so a red restriction must leave it alone.
            assertEquals(redResult, pixels[row + 8])
            assertEquals(Color.WHITE, pixels[row + 24])
            assertEquals((redResult and 0x00ffffff) or 0x80000000.toInt(), pixels[row + 40])
            assertEquals(Color.TRANSPARENT, pixels[row + 56])
        }

        selectGroupInvert()
        val initial = snapshot(work)
        val moveBeforeDraft = requireNotNull(rule.onNodeWithTag("pro-effects-move-up")
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        tag("pro-effects-brightness-open")
        tag("pro-effects-range-channel-blue")
        assertEquals(initial, snapshot(work))
        tag("pro-effects-brightness-cancel")
        assertEquals(initial, snapshot(work))

        tag("pro-effects-brightness-open")
        tag("pro-effects-range-channel-green")
        tag("pro-effects-range-channel-red")
        rule.runOnIdle { moveBeforeDraft() }
        assertEquals(initial, snapshot(work))
        tag("pro-effects-brightness-apply")
        val restricted = invert.copy(brightnessRange = ProEffectBrightnessRange(64, 191,
            channel = ProEffectRangeChannel.RED))
        rule.waitUntil(15_000) {
            effectsNow() == listOf(threshold, restricted) && canvasPixel(.125f, .5f) == Color.BLACK
        }
        val applied = snapshot(work)
        assertEquals(initial.document, applied.session.history.undo.last().document)
        assertEquals(initial.session.contentRevision + 1L, applied.session.contentRevision)
        assertEquals(initial.session.sourceRevision, applied.session.sourceRevision)
        assertEquals(group.copy(effectStack = null), applied.group?.copy(effectStack = null))
        // Threshold produces red 0 or 255. Neither is eligible for Invert.
        assertStripes(exportPng(work, outputFolder, chooseFormat = true), Color.BLACK)

        selectGroupInvert()
        tag("pro-effects-move-up")
        rule.waitUntil(15_000) {
            effectsNow() == listOf(restricted, threshold) && canvasPixel(.125f, .5f) == Color.WHITE
        }
        val reordered = snapshot(work)
        assertEquals(applied.document, reordered.session.history.undo.last().document)
        assertEquals(baseline.layers, reordered.document.layers)
        // With Invert first, the original red 100 becomes light cyan, so
        // Threshold yields white. The unchanged cyan sample still yields white.
        val reorderedPixels = exportPng(work, outputFolder, chooseFormat = false)
        assertStripes(reorderedPixels, Color.WHITE)

        option("Save project")
        waitText("Editable Pro project saved")
        val named = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(reordered.document, named.content.document)
        assertEquals(66, JSONObject(ProStore.encode(named.content.document)).getInt("version"))
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == reordered.document && work.session.value.saveTarget.savedRef == named.project
        }
        waitForEditableCanvas()
        assertArrayEquals(reorderedPixels, exportPng(work, outputFolder, chooseFormat = true))
        selectGroupInvert()
        waitText("Red range · 64–191")
        tag("pro-effects-brightness-open")
        rule.onNodeWithTag("pro-effects-range-channel-red").performScrollTo().assertIsDisplayed().assertIsSelected()
        tag("pro-effects-range-channel-green")
        tag("pro-effects-brightness-cancel")
        waitText("Red range · 64–191")
        assertArrayEquals(source, bytes(work.photo))
    }

    @Test fun groupInsetBevelEditsOrderAndWidthAndReopensExactExport() = withWork(
        sourcePixel = { index ->
            if (index % EDGE < EDGE / 2) Color.TRANSPARENT else Color.rgb(64, 64, 64)
        }
    ) { work, outputFolder ->
        val original = bytes(work.photo)
        val size = ProPixelSize(EDGE, EDGE)
        val child = ProImageGeometry.recordImport(ProLayer(work.photo.toString(), name = "Gray edge").withNewLayerId(), size)
        val groupId = UUID.randomUUID().toString()
        val owner = ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId)
        val invert = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.INVERT)
        val group = ProLayerNode.Group(groupId, "Styled group", listOf(ProLayerNode.Layer(requireNotNull(child.layerId))),
            effectStack = ProEffectStack(owner, listOf(invert)))
        val baseline = ProDocument(listOf(child), background = ProBackground.TRANSPARENT, canvasSize = size,
            layerTree = ProLayerTree(listOf(group)))
        assertTrue(ProStore.save(work.context, work.name, baseline))
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == baseline }
        waitForEditableCanvas()

        fun effects() = (work.document.value.layerTree?.node(groupId) as? ProLayerNode.Group)
            ?.effectStack?.effects.orEmpty()
        fun openEffects() {
            rule.openProTool("Layers")
            tag("pro-group-$groupId")
            rule.openProTool("Effects")
            waitText("Styled group · Effects")
        }
        fun expectEdge(pixels: IntArray, rgb: Int) {
            val row = EDGE / 2 * EDGE
            assertEquals(Color.rgb(rgb, rgb, rgb), pixels[row + EDGE / 2])
            assertEquals(Color.TRANSPARENT, pixels[row + EDGE / 2 - 1])
            assertEquals(Color.rgb(191, 191, 191), pixels[row + EDGE / 2 + 4])
        }

        openEffects()
        tag("pro-effects-add")
        tag("pro-effects-add-inset-bevel")
        rule.waitUntil(15_000) { effects().size == 2 && effects().last().groupInsetBevel }
        val added = snapshot(work)
        val bevel = effects().last()
        assertEquals(baseline, added.session.history.undo.last().document)
        rule.onNodeWithTag("pro-effects-brightness-open").performScrollTo().assertIsEnabled()
        expectEdge(exportPng(work, outputFolder, chooseFormat = true), 213)

        openEffects()
        tag("pro-effect-instance-${bevel.id}")
        tag("pro-effects-move-up")
        rule.waitUntil(15_000) { effects().map { it.id } == listOf(bevel.id, invert.id) }
        val moved = snapshot(work)
        assertEquals(added.document, moved.session.history.undo.last().document)
        tag("pro-effects-add")
        val addBevelBeforeDraft = requireNotNull(rule.onNodeWithTag("pro-effects-add-inset-bevel").performScrollTo()
            .assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        tag("pro-effects-add")
        rule.onNodeWithTag("pro-effects-amount").performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(Offset(width * .75f, center.y)) }
        rule.onNodeWithTag("pro-effects-apply-setting").performScrollTo().assertIsDisplayed().assertIsEnabled()
        rule.runOnIdle { addBevelBeforeDraft() }
        assertEquals(moved, snapshot(work))
        rule.onNodeWithTag("pro-effects-apply-setting").assertIsEnabled()
        tag("pro-effects-apply-setting")
        rule.waitUntil(15_000) { effects().first().amount in .70f..0.80f }
        val styled = snapshot(work)
        assertEquals(moved.document, styled.session.history.undo.last().document)
        assertEquals(moved.session.sourceRevision, styled.session.sourceRevision)
        assertEquals(baseline.layers, styled.document.layers)
        val pixels = exportPng(work, outputFolder, chooseFormat = false)
        expectEdge(pixels, 124)

        option("Save project")
        waitText("Editable Pro project saved")
        val named = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(styled.document, named.content.document)
        assertEquals(69, JSONObject(ProStore.encode(named.content.document)).getInt("version"))
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == styled.document && work.session.value.saveTarget.savedRef == named.project
        }
        waitForEditableCanvas()
        assertArrayEquals(pixels, exportPng(work, outputFolder, chooseFormat = true))
        assertArrayEquals(original, bytes(work.photo))
    }

    @Test fun groupInsetBevelRangeUsesTheIncomingStageAndReopensExactPixels() = withWork(
        sourcePixel = { index ->
            if (index % EDGE < EDGE / 2) Color.TRANSPARENT else Color.rgb(64, 64, 64)
        }
    ) { work, outputFolder ->
        val original = bytes(work.photo)
        val size = ProPixelSize(EDGE, EDGE)
        val child = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = "Gray edge").withNewLayerId(), size)
        val groupId = UUID.randomUUID().toString()
        val owner = ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId)
        val invert = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.INVERT)
        val bevel = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.NONE, groupInsetBevel = true)
        val group = ProLayerNode.Group(groupId, "Conditional group", listOf(ProLayerNode.Layer(requireNotNull(child.layerId))),
            effectStack = ProEffectStack(owner, listOf(invert, bevel)))
        val baseline = ProDocument(listOf(child), background = ProBackground.TRANSPARENT, canvasSize = size,
            layerTree = ProLayerTree(listOf(group)))
        assertTrue(ProStore.save(work.context, work.name, baseline))

        fun openNamed(expected: ProDocument) {
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) { work.document.value == expected }
            waitForEditableCanvas()
        }
        fun openEffects() {
            rule.openProTool("Layers")
            tag("pro-group-$groupId")
            rule.openProTool("Effects")
            waitText("Conditional group · Effects")
            tag("pro-effect-instance-${bevel.id}")
        }
        fun effects() = (work.document.value.layerTree?.node(groupId) as? ProLayerNode.Group)
            ?.effectStack?.effects.orEmpty()
        fun setMinimum() {
            rule.onNodeWithTag("pro-effects-brightness-min").performScrollTo().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(150f)) }
        }
        fun assertEdge(pixels: IntArray, rgb: Int) {
            val offset = (EDGE / 2) * EDGE + EDGE / 2
            assertEquals(Color.rgb(rgb, rgb, rgb), pixels[offset])
            assertEquals(Color.TRANSPARENT, pixels[offset - 1])
            assertEquals(Color.rgb(191, 191, 191), pixels[offset + 4])
        }

        openNamed(baseline)
        openEffects()
        val before = snapshot(work)
        tag("pro-effects-brightness-open")
        setMinimum()
        tag("pro-effects-brightness-cancel")
        assertEquals(before, snapshot(work))
        tag("pro-effects-brightness-open")
        setMinimum()
        tag("pro-effects-brightness-apply")
        val limited = bevel.copy(brightnessRange = ProEffectBrightnessRange(150, 191))
        rule.waitUntil(15_000) { effects() == listOf(invert, limited) }
        val afterRange = snapshot(work)
        assertEquals(before.document, afterRange.session.history.undo.last().document)
        assertEdge(exportPng(work, outputFolder, chooseFormat = true), 213)

        openEffects()
        tag("pro-effects-move-up")
        rule.waitUntil(15_000) { effects() == listOf(limited, invert) }
        val moved = snapshot(work)
        assertEquals(afterRange.document, moved.session.history.undo.last().document)
        assertEquals(before.session.sourceRevision, moved.session.sourceRevision)
        val finalPng = exportPng(work, outputFolder, chooseFormat = false)
        assertEdge(finalPng, 191)

        option("Save project")
        waitText("Editable Pro project saved")
        val named = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(moved.document, named.content.document)
        val wire = JSONObject(ProStore.encode(named.content.document))
        assertEquals(126, wire.getInt("version"))
        assertEquals(moved.document, ProStore.decode(wire.toString()))
        wire.put("version", 125)
        assertNull(ProStore.decode(wire.toString()))
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        openNamed(moved.document)
        assertArrayEquals(finalPng, exportPng(work, outputFolder, chooseFormat = true))
        assertArrayEquals(original, bytes(work.photo))
    }

    @Test fun groupBevelLightIsAnOwnedDraftAndReopensWithReversedEdgeLight() = withWork(
        sourcePixel = { index ->
            val x = index % EDGE
            val y = index / EDGE
            if (x in 16..47 && y in 16..47) HALF else Color.TRANSPARENT
        }
    ) { work, outputFolder ->
        val original = bytes(work.photo)
        val size = ProPixelSize(EDGE, EDGE)
        val child = ProImageGeometry.recordImport(ProLayer(work.photo.toString(), name = "Gray rectangle").withNewLayerId(), size)
        val groupId = UUID.randomUUID().toString()
        val owner = ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId)
        val bevel = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.NONE, groupInsetBevel = true)
        val group = ProLayerNode.Group(groupId, "Lit group", listOf(ProLayerNode.Layer(requireNotNull(child.layerId))),
            effectStack = ProEffectStack(owner, listOf(bevel)))
        val baseline = ProDocument(listOf(child), canvasSize = size, background = ProBackground.TRANSPARENT,
            layerTree = ProLayerTree(listOf(group)))
        val originalWire = ProStore.encode(baseline)
        assertEquals(69, JSONObject(originalWire).getInt("version"))
        assertTrue(ProStore.save(work.context, work.name, baseline))
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == baseline }
        waitForEditableCanvas()

        fun edgePixels(pixels: IntArray, top: Int, bottom: Int) {
            fun gray(value: Int) = Color.rgb(value, value, value)
            // One-pixel radius samples opaque inside, transparent outside, with full strength.
            assertEquals(gray(top), pixels[16 * EDGE + 32])
            assertEquals(gray(bottom), pixels[47 * EDGE + 32])
            assertEquals(gray(172), pixels[32 * EDGE + 16])
            assertEquals(gray(83), pixels[32 * EDGE + 47])
            assertEquals(HALF, pixels[32 * EDGE + 32])
            assertEquals(Color.TRANSPARENT, pixels[15 * EDGE + 32])
        }
        edgePixels(exportPng(work, outputFolder, chooseFormat = true), top = 172, bottom = 83)

        fun openEffects() {
            rule.openProTool("Layers")
            tag("pro-group-$groupId")
            rule.openProTool("Effects")
            waitText("Lit group · Effects")
        }
        fun light() = (work.document.value.layerTree?.node(groupId) as? ProLayerNode.Group)
            ?.effectStack?.effects?.single()?.groupBevelLight
        openEffects()
        val initial = snapshot(work)
        rule.onNodeWithTag("pro-effects-group-light-upper_left").performScrollTo().assertIsDisplayed().assertIsSelected()
        tag("pro-effects-group-light-lower_left")
        rule.onNodeWithTag("pro-effects-group-light-lower_left").assertIsSelected()
        tag("pro-effects-cancel-setting")
        assertEquals(initial, snapshot(work))
        assertEquals(originalWire, ProStore.encode(work.document.value))

        tag("pro-effects-group-light-lower_left")
        tag("pro-effects-apply-setting")
        rule.waitUntil(15_000) { light() == ProGroupBevelLight.LOWER_LEFT }
        val lit = snapshot(work)
        val styled = lit.document.layerTree?.node(groupId) as ProLayerNode.Group
        assertEquals(bevel.copy(groupBevelLight = ProGroupBevelLight.LOWER_LEFT), styled.effectStack?.effects?.single())
        assertEquals(group.children, styled.children)
        assertEquals(baseline.layers, lit.document.layers)
        assertEquals(initial.session.sourceRevision, lit.session.sourceRevision)
        assertEquals(initial.session.history.undo.size + 1, lit.session.history.undo.size)
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == baseline }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == lit.document }

        val png = exportPng(work, outputFolder, chooseFormat = false)
        edgePixels(png, top = 83, bottom = 172)
        option("Save project")
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(lit.document, saved.content.document)
        assertEquals(73, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == lit.document && work.session.value.saveTarget.savedRef == saved.project
        }
        waitForEditableCanvas()
        assertArrayEquals(png, exportPng(work, outputFolder, chooseFormat = true))
        openEffects()
        rule.onNodeWithTag("pro-effects-group-light-lower_left").performScrollTo().assertIsDisplayed().assertIsSelected()
        assertArrayEquals(original, bytes(work.photo))
    }

    @Test fun offsetGroupShadowExpandsAlphaInOrderAndReopensExactPixels() = withWork(
        sourcePixel = { index ->
            val x = index % EDGE
            val y = index / EDGE
            when {
                x in 12..27 && y in 12..27 -> Color.RED
                x in 28..31 && y in 20..25 -> Color.argb(128, 255, 0, 0)
                else -> Color.TRANSPARENT
            }
        }
    ) { work, outputFolder ->
        val original = bytes(work.photo)
        val size = ProPixelSize(EDGE, EDGE)
        fun child(name: String) = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = name).withNewLayerId(), size
        )
        val other = child("Independent sibling")
        val sibling = ProLayerNode.Group(UUID.randomUUID().toString(), "Sibling",
            listOf(ProLayerNode.Layer(requireNotNull(other.layerId))), visible = false)
        val source = child("Original red")
        val groupId = UUID.randomUUID().toString()
        val group = ProLayerNode.Group(groupId, "Shadow group", listOf(ProLayerNode.Layer(requireNotNull(source.layerId))))
        val baseline = ProDocument(listOf(other, source), background = ProBackground.TRANSPARENT,
            canvasSize = size, layerTree = ProLayerTree(listOf(sibling, group)))
        val oldWire = ProStore.encode(baseline)
        assertEquals(oldWire, ProStore.encode(requireNotNull(ProStore.decode(oldWire))))
        assertNull(ProStore.decode(JSONObject(oldWire).put("version", 76).toString()))
        assertTrue(ProStore.save(work.context, work.name, baseline))
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == baseline }
        waitForEditableCanvas()

        fun effects() = (work.document.value.layerTree?.node(groupId) as? ProLayerNode.Group)
            ?.effectStack?.effects.orEmpty()
        fun openEffects() {
            rule.openProTool("Layers")
            tag("pro-group-$groupId")
            rule.openProTool("Effects")
            waitText("Shadow group · Effects")
        }
        fun at(pixels: IntArray, x: Int, y: Int) = pixels[y * EDGE + x]
        fun setProgress(tag: String, value: Float) {
            rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
        }
        openEffects()
        tag("pro-effects-add")
        tag("pro-effects-add-offset-shadow")
        rule.waitUntil(15_000) { effects().singleOrNull()?.groupShadow == true }
        val added = snapshot(work)
        val shadow = effects().single()
        assertEquals(baseline, added.session.history.undo.last().document)
        waitText("8 px", substring = true)
        setProgress("pro-effects-amount", 12f)
        waitText("12 px", substring = true)
        tag("pro-effects-cancel-setting")
        waitText("8 px", substring = true)
        assertEquals(added, snapshot(work))
        setProgress("pro-effects-amount", 6f)
        waitText("6 px", substring = true)
        setProgress("pro-effects-strength", 128f)
        tag("pro-effects-apply-setting")
        val adjusted = shadow.copy(amount = 5f / 23f, strength = 128)
        rule.waitUntil(15_000) { effects().singleOrNull() == adjusted }
        assertEquals(added.document, snapshot(work).session.history.undo.last().document)
        val shadowOnly = exportPng(work, outputFolder, chooseFormat = true)
        assertEquals(Color.RED, at(shadowOnly, 15, 15))
        assertEquals(Color.TRANSPARENT, at(shadowOnly, 7, 7))
        // (32,32) samples opaque (26,26). At (29,22) opaque (23,16) casts behind partial red.
        assertEquals(Color.argb(128, 0, 0, 0), at(shadowOnly, 32, 32))
        assertEquals(Color.argb(192, 170, 0, 0), at(shadowOnly, 29, 22))

        openEffects()
        tag("pro-effects-add")
        rule.onNodeWithTag("pro-effects-add-offset-shadow").assertDoesNotExist()
        tag("pro-effects-add-invert")
        rule.waitUntil(15_000) { effects().size == 2 && effects().last().kind == ProPixelEffect.INVERT }
        val invert = effects().last()
        val ordered = work.document.value
        val invertedShadow = exportPng(work, outputFolder, chooseFormat = false)
        assertEquals(Color.argb(128, 255, 255, 255), at(invertedShadow, 32, 32))
        assertEquals(Color.CYAN, at(invertedShadow, 15, 15))

        openEffects()
        tag("pro-effect-instance-${invert.id}")
        tag("pro-effects-move-up")
        rule.waitUntil(15_000) { effects().map { it.id } == listOf(invert.id, shadow.id) }
        val reordered = snapshot(work)
        val styled = reordered.document.layerTree?.node(groupId) as ProLayerNode.Group
        assertEquals(group.children, styled.children)
        assertEquals(sibling, reordered.document.layerTree?.node(sibling.id))
        assertEquals(baseline.layers, reordered.document.layers)
        assertEquals(added.session.sourceRevision, reordered.session.sourceRevision)
        assertEquals(ordered, reordered.session.history.undo.last().document)
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == ordered }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == reordered.document }

        val pixels = exportPng(work, outputFolder, chooseFormat = false)
        assertEquals(Color.argb(128, 0, 0, 0), at(pixels, 32, 32))
        assertEquals(Color.CYAN, at(pixels, 15, 15))
        assertEquals(Color.TRANSPARENT, at(pixels, 7, 7))
        val wire = ProStore.encode(reordered.document)
        assertEquals(76, JSONObject(wire).getInt("version"))
        assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
        assertNull(ProStore.decode(JSONObject(wire).put("version", 75).toString()))
        val noncanonical = JSONObject(wire)
        noncanonical.getJSONArray("layerTree").getJSONObject(1).getJSONObject("groupEffectStack")
            .getJSONArray("instances").getJSONObject(1).put("amountBits", .5f.toBits())
        assertNull(ProStore.decode(noncanonical.toString()))

        option("Save project")
        waitText("Editable Pro project saved")
        val named = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(reordered.document, named.content.document)
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == reordered.document && work.session.value.saveTarget.savedRef == named.project
        }
        waitForEditableCanvas()
        assertArrayEquals(pixels, exportPng(work, outputFolder, chooseFormat = true))
        openEffects()
        tag("pro-effect-instance-${shadow.id}")
        waitText("6 px", substring = true)
        val beforeSoftness = snapshot(work)
        val distance = "pro-effects-amount"
        val staleDistance = requireNotNull(rule.onNodeWithTag(distance).performScrollTo().assertIsDisplayed()
            .fetchSemanticsNode().config[SemanticsActions.SetProgress].action)
        val softness = "pro-effects-shadow-softness"
        val staleSoftness = requireNotNull(rule.onNodeWithTag(softness).performScrollTo().assertIsDisplayed()
            .fetchSemanticsNode().config[SemanticsActions.SetProgress].action)
        // The instance row scrolls horizontally inside the vertically scrolling Effects deck.
        val stackHeader = rule.onNodeWithTag("pro-effects-target")
        stackHeader.performScrollTo().assertIsDisplayed()
        tag("pro-effect-instance-${invert.id}")
        rule.onNodeWithTag(softness).assertDoesNotExist()
        stackHeader.performScrollTo().assertIsDisplayed()
        tag("pro-effect-instance-${shadow.id}")
        rule.onNodeWithTag(softness).performScrollTo().assertIsDisplayed().assertIsEnabled()
        rule.runOnIdle {
            staleDistance(15f)
            staleSoftness(7f)
        }
        rule.onNodeWithTag("pro-effects-apply-setting").assertDoesNotExist()
        assertEquals(6f, rule.onNodeWithTag(distance).performScrollTo().assertIsDisplayed().fetchSemanticsNode()
            .config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
        assertEquals(0f, rule.onNodeWithTag(softness).fetchSemanticsNode()
            .config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
        assertEquals(beforeSoftness, snapshot(work))

        setProgress(softness, 4f)
        tag("pro-effects-cancel-setting")
        assertEquals(beforeSoftness, snapshot(work))

        setProgress(softness, 2f)
        tag("pro-effects-apply-setting")
        val softShadow = adjusted.copy(groupShadowSoftness = 2)
        rule.waitUntil(15_000) { effects() == listOf(invert, softShadow) }
        val softened = snapshot(work)
        assertEquals(beforeSoftness.document, softened.session.history.undo.last().document)
        assertEquals(beforeSoftness.session.history.undo.size + 1, softened.session.history.undo.size)
        assertEquals(beforeSoftness.session.contentRevision + 1L, softened.session.contentRevision)
        assertEquals(beforeSoftness.session.sourceRevision, softened.session.sourceRevision)
        val softGroup = softened.document.layerTree?.node(groupId) as ProLayerNode.Group
        assertEquals(styled, softGroup.copy(effectStack = styled.effectStack))
        assertEquals(sibling, softened.document.layerTree?.node(sibling.id))

        fun encodedShadow(root: JSONObject): JSONObject = root.getJSONArray("layerTree").getJSONObject(1)
            .getJSONObject("groupEffectStack").getJSONArray("instances").getJSONObject(1)
        val softWire = ProStore.encode(softened.document)
        assertEquals(98, JSONObject(softWire).getInt("version"))
        assertEquals(2, encodedShadow(JSONObject(softWire)).getInt("shadowSoftness"))
        assertFalse(encodedShadow(JSONObject(wire)).has("shadowSoftness"))
        assertEquals(softWire, ProStore.encode(requireNotNull(ProStore.decode(softWire))))
        assertNull(ProStore.decode(JSONObject(softWire).put("version", 97).toString()))
        val missingSoftness = JSONObject(softWire)
        encodedShadow(missingSoftness).remove("shadowSoftness")
        assertNull(ProStore.decode(missingSoftness.toString()))
        for (invalid in listOf(0, 17)) {
            val malformed = JSONObject(softWire)
            encodedShadow(malformed).put("shadowSoftness", invalid)
            assertNull(ProStore.decode(malformed.toString()))
        }

        val budgetSize = ProPixelSize(2048, 2048)
        val parent = ProLayerNode.Group(UUID.randomUUID().toString(), "Budget parent", listOf(styled))
        val nestedHard = reordered.document.copy(canvasSize = budgetSize,
            layerTree = ProLayerTree(listOf(sibling, parent)))
        val nestedSoft = softened.document.copy(canvasSize = budgetSize,
            layerTree = ProLayerTree(listOf(sibling, parent.copy(children = listOf(softGroup)))))
        assertTrue(ProRaster.supportsGroupShadow(budgetSize, 2))
        assertTrue(ProRaster.supportsGroupComposition(nestedHard, budgetSize))
        assertFalse(ProRaster.supportsGroupComposition(nestedSoft, budgetSize))
        assertFalse(ProMath.valid(nestedSoft))

        val softPixels = exportPng(work, outputFolder, chooseFormat = false)
        // At x=24, a 5x5 box sees 5, 3, 2, 1 and 0 solid rows at these output positions.
        assertEquals(Color.argb(128, 0, 0, 0), at(softPixels, 24, 30))
        assertEquals(Color.argb(128, 0, 0, 0), at(pixels, 24, 33))
        assertEquals(Color.argb(77, 0, 0, 0), at(softPixels, 24, 33))
        assertEquals(Color.TRANSPARENT, at(pixels, 24, 34))
        assertEquals(Color.argb(51, 0, 0, 0), at(softPixels, 24, 34))
        assertEquals(Color.argb(26, 0, 0, 0), at(softPixels, 24, 35))
        assertEquals(Color.TRANSPARENT, at(softPixels, 24, 36))
        assertEquals(Color.CYAN, at(softPixels, 15, 15))
        assertEquals(Color.argb(192, 0, 170, 170), at(softPixels, 29, 22))

        option("Save project")
        rule.waitUntil(15_000) {
            val saved = ProStore.loadNamed(work.context, work.name)
            saved != null && saved.content.document == softened.document &&
                work.session.value.saveTarget.savedRef == saved.project
        }
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == softened.document }
        waitForEditableCanvas()
        assertArrayEquals(softPixels, exportPng(work, outputFolder, chooseFormat = true))
        openEffects()
        tag("pro-effect-instance-${shadow.id}")
        val softnessInfo = rule.onNodeWithTag(softness).performScrollTo().assertIsDisplayed()
            .fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(2f, softnessInfo.current, 0f)

        val beforeTint = snapshot(work)
        tag("pro-effects-shadow-cyan")
        tag("pro-effects-cancel-setting")
        assertEquals(beforeTint, snapshot(work))
        tag("pro-effects-shadow-gold")
        tag("pro-effects-apply-setting")
        val gold = softShadow.copy(groupShadowColor = ProGroupStrokeColor.GOLD)
        rule.waitUntil(15_000) { effects() == listOf(invert, gold) }
        val tinted = snapshot(work)
        assertEquals(beforeTint.document, tinted.session.history.undo.last().document)
        assertEquals(beforeTint.session.history.undo.size + 1, tinted.session.history.undo.size)
        assertEquals(beforeTint.session.sourceRevision, tinted.session.sourceRevision)
        assertEquals(sibling, tinted.document.layerTree?.node(sibling.id))
        val goldWire = ProStore.encode(tinted.document)
        assertEquals(120, JSONObject(goldWire).getInt("version"))
        assertEquals("GOLD", encodedShadow(JSONObject(goldWire)).getString("shadowColor"))
        assertEquals(goldWire, ProStore.encode(requireNotNull(ProStore.decode(goldWire))))
        assertNull(ProStore.decode(JSONObject(goldWire).put("version", 98).toString()))
        val missingColor = JSONObject(goldWire)
        encodedShadow(missingColor).remove("shadowColor")
        assertNull(ProStore.decode(missingColor.toString()))

        fun assertGold(pixel: Int, alpha: Int) {
            assertEquals(alpha, Color.alpha(pixel))
            assertEquals(248.0, Color.red(pixel).toDouble(), 3.0)
            assertEquals(203.0, Color.green(pixel).toDouble(), 3.0)
            assertEquals(96.0, Color.blue(pixel).toDouble(), 3.0)
        }
        val goldPixels = exportPng(work, outputFolder, chooseFormat = false)
        assertGold(at(goldPixels, 24, 30), 128)
        assertGold(at(goldPixels, 24, 34), 51)
        assertEquals(Color.CYAN, at(goldPixels, 15, 15))
        val overlap = at(goldPixels, 29, 22)
        assertEquals(192, Color.alpha(overlap))
        assertEquals(83.0, Color.red(overlap).toDouble(), 2.0)
        assertEquals(238.0, Color.green(overlap).toDouble(), 2.0)
        assertEquals(202.0, Color.blue(overlap).toDouble(), 2.0)

        setProgress(softness, 0f)
        tag("pro-effects-apply-setting")
        rule.waitUntil(15_000) { effects() == listOf(invert, gold.copy(groupShadowSoftness = 0)) }
        val hardTint = snapshot(work)
        val hardTintPixels = exportPng(work, outputFolder, chooseFormat = false)
        assertGold(at(hardTintPixels, 32, 32), 128)
        assertEquals(Color.TRANSPARENT, at(hardTintPixels, 24, 34))
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == tinted.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == hardTint.document }
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == tinted.document }

        option("Save project")
        rule.waitUntil(15_000) { ProStore.loadNamed(work.context, work.name)?.content?.document == tinted.document }
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == tinted.document }
        waitForEditableCanvas()
        assertArrayEquals(goldPixels, exportPng(work, outputFolder, chooseFormat = true))
        assertArrayEquals(original, bytes(work.photo))
    }

    @Test fun outerGroupStrokePreservesEditableOrderAndReopensDecodedPixels() = withWork(
        sourcePixel = { index ->
            val x = index % EDGE
            val y = index / EDGE
            when {
                x in 12..27 && y in 12..27 -> Color.RED
                x in 28..31 && y in 20..25 -> Color.argb(128, 255, 0, 0)
                else -> Color.TRANSPARENT
            }
        }
    ) { work, outputFolder ->
        val original = bytes(work.photo)
        val size = ProPixelSize(EDGE, EDGE)
        fun child(name: String) = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = name).withNewLayerId(), size)
        val photo = child("Original")
        val sibling = child("Independent sibling")
        val siblingNode = ProLayerNode.Group(UUID.randomUUID().toString(), "Sibling",
            listOf(ProLayerNode.Layer(requireNotNull(sibling.layerId))), visible = false)
        val groupId = UUID.randomUUID().toString()
        val group = ProLayerNode.Group(groupId, "Stroke group", listOf(ProLayerNode.Layer(requireNotNull(photo.layerId))))
        val baseline = ProDocument(listOf(sibling, photo), background = ProBackground.TRANSPARENT,
            canvasSize = size, layerTree = ProLayerTree(listOf(siblingNode, group)))
        val baselineWire = ProStore.encode(baseline)
        assertTrue(ProStore.save(work.context, work.name, baseline))
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == baseline }
        waitForEditableCanvas()

        fun stack() = (work.document.value.layerTree?.node(groupId) as? ProLayerNode.Group)?.effectStack
        fun effects() = stack()?.effects.orEmpty()
        fun openEffects() {
            rule.openProTool("Layers")
            tag("pro-group-$groupId")
            rule.openProTool("Effects")
            waitText("Stroke group · Effects")
        }
        fun setProgress(tag: String, value: Float) {
            rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
        }
        fun at(pixels: IntArray, x: Int, y: Int) = pixels[y * EDGE + x]

        openEffects()
        tag("pro-effects-add")
        tag("pro-effects-add-outer-stroke")
        rule.waitUntil(15_000) { effects().singleOrNull()?.groupOuterStroke == ProGroupStrokeColor.BLACK }
        val added = snapshot(work)
        val stroke = effects().single()
        assertEquals(baseline, added.session.history.undo.last().document)
        setProgress("pro-effects-amount", 10f)
        waitText("10 px", substring = true)
        tag("pro-effects-stroke-white")
        tag("pro-effects-cancel-setting")
        waitText("4 px", substring = true)
        assertEquals(added, snapshot(work))
        setProgress("pro-effects-amount", 6f)
        waitText("6 px", substring = true)
        setProgress("pro-effects-strength", 128f)
        tag("pro-effects-stroke-white")
        tag("pro-effects-apply-setting")
        val tuned = stroke.copy(amount = 5f / 15f, strength = 128, groupOuterStroke = ProGroupStrokeColor.WHITE)
        rule.waitUntil(15_000) { effects().singleOrNull() == tuned }
        assertEquals(added.document, snapshot(work).session.history.undo.last().document)
        val white = exportPng(work, outputFolder, chooseFormat = true)
        assertEquals(Color.RED, at(white, 15, 15))
        assertEquals(Color.argb(128, 255, 255, 255), at(white, 6, 6))
        assertEquals(Color.TRANSPARENT, at(white, 5, 6))
        assertEquals(Color.TRANSPARENT, at(white, 6, 5))
        assertEquals(Color.argb(128, 255, 255, 255), at(white, 33, 12))
        assertEquals(Color.TRANSPARENT, at(white, 34, 12))
        assertEquals(Color.argb(64, 255, 255, 255), at(white, 37, 25))
        assertEquals(Color.argb(192, 255, 85, 85), at(white, 29, 22))

        openEffects()
        tag("pro-effects-add")
        rule.onNodeWithTag("pro-effects-add-outer-stroke").assertDoesNotExist()
        tag("pro-effects-add-invert")
        rule.waitUntil(15_000) { effects().size == 2 && effects().last().kind == ProPixelEffect.INVERT }
        val invert = effects().last()
        val ordered = work.document.value
        val black = exportPng(work, outputFolder, chooseFormat = false)
        assertEquals(Color.argb(128, 0, 0, 0), at(black, 6, 6))
        assertEquals(Color.CYAN, at(black, 15, 15))

        openEffects()
        tag("pro-effect-instance-${invert.id}")
        tag("pro-effects-move-up")
        rule.waitUntil(15_000) { effects().map { it.id } == listOf(invert.id, stroke.id) }
        val reordered = snapshot(work)
        val styled = reordered.document.layerTree?.node(groupId) as ProLayerNode.Group
        assertEquals(group.children, styled.children)
        assertEquals(siblingNode, reordered.document.layerTree?.node(siblingNode.id))
        assertEquals(baseline.layers, reordered.document.layers)
        assertEquals(added.session.sourceRevision, reordered.session.sourceRevision)
        assertEquals(ordered, reordered.session.history.undo.last().document)
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == ordered }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == reordered.document }

        val finalPixels = exportPng(work, outputFolder, chooseFormat = false)
        assertEquals(Color.argb(128, 255, 255, 255), at(finalPixels, 6, 6))
        assertEquals(Color.CYAN, at(finalPixels, 15, 15))
        val wire = ProStore.encode(reordered.document)
        assertEquals(95, JSONObject(wire).getInt("version"))
        assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
        assertNull(ProStore.decode(JSONObject(wire).put("version", 93).toString()))
        val foreign = JSONObject(wire)
        foreign.getJSONArray("layerTree").getJSONObject(1).getJSONObject("groupEffectStack")
            .getJSONArray("instances").getJSONObject(1).put("strokeColor", "OUT_OF_RANGE")
        assertNull(ProStore.decode(foreign.toString()))
        assertNull(ProStore.decode(JSONObject(baselineWire).put("version", 95).toString()))
        assertEquals(baselineWire, ProStore.encode(baseline))
        val linkedRectangle = ProToolMath.applySelection(
            ProSelection(ProSelectionKind.RECTANGLE, width = .5f, height = .5f), photo, 1f)
        val compound = reordered.document.copy(layers = listOf(sibling,
            photo.copy(mask = linkedRectangle, advancedPrecision = ProPrecisionTransform(perspectiveX = .125))))
        val compoundWire = ProStore.encode(compound)
        assertEquals(95, JSONObject(compoundWire).getInt("version"))
        assertEquals(compound, ProStore.decode(compoundWire))
        assertNull(ProStore.decode(JSONObject(compoundWire).put("version", 94).toString()))

        option("Save project")
        waitText("Editable Pro project saved")
        val named = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(reordered.document, named.content.document)
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == reordered.document && work.session.value.saveTarget.savedRef == named.project
        }
        waitForEditableCanvas()
        assertArrayEquals(finalPixels, exportPng(work, outputFolder, chooseFormat = true))
        assertArrayEquals(original, bytes(work.photo))
    }

    @Test fun groupShadowRangeUsesIncomingDonorsAndReopens() = withWork(
        projectName = "Group Shadow Range",
        sourcePixel = { index ->
            val x = index % EDGE
            val y = index / EDGE
            when {
                x in 12..19 && y in 12..19 -> Color.RED
                x in 32..39 && y in 12..19 -> Color.CYAN
                x in 32..39 && y in 36..43 -> Color.argb(128, 0, 255, 255)
                else -> Color.TRANSPARENT
            }
        }
    ) { work, outputFolder ->
        val original = bytes(work.photo)
        val size = ProPixelSize(EDGE, EDGE)
        val child = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = "Shadow donor").withNewLayerId(), size)
        val groupId = UUID.randomUUID().toString()
        val owner = ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId)
        val invert = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.INVERT)
        val shadow = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.NONE,
            amount = ProGroupShadow.amount(12), groupShadow = true, groupShadowSoftness = 2,
            groupShadowColor = ProGroupStrokeColor.GOLD)
        val group = ProLayerNode.Group(groupId, "Shadow range group",
            listOf(ProLayerNode.Layer(requireNotNull(child.layerId))),
            effectStack = ProEffectStack(owner, listOf(invert, shadow)))
        val baseline = ProDocument(listOf(child), background = ProBackground.TRANSPARENT,
            canvasSize = size, layerTree = ProLayerTree(listOf(group)))
        val legacy = ProStore.encode(baseline)
        assertEquals(120, JSONObject(legacy).getInt("version"))
        assertEquals(legacy, ProStore.encode(requireNotNull(ProStore.decode(legacy))))
        assertTrue(ProEffectActions.capture(baseline, groupId) is ProActionCapture.Ready)
        assertTrue(ProStore.save(work.context, work.name, baseline))

        fun effects() = (work.document.value.layerTree?.node(groupId) as? ProLayerNode.Group)
            ?.effectStack?.effects.orEmpty()
        fun openEffects() {
            rule.openProTool("Layers")
            tag("pro-group-$groupId")
            rule.openProTool("Effects")
            waitText("Shadow range group · Effects")
            tag("pro-effect-instance-${shadow.id}")
        }

        fun setProgress(tag: String, value: Float) {
            rule.onNodeWithTag(tag).performScrollTo().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
        }

        fun pixel(pixels: IntArray, x: Int, y: Int) = pixels[y * EDGE + x]
        fun assertGold(pixel: Int, alpha: Int) {
            assertEquals(alpha, Color.alpha(pixel))
            assertEquals(248.0, Color.red(pixel).toDouble(), 3.0)
            assertEquals(203.0, Color.green(pixel).toDouble(), 3.0)
            assertEquals(96.0, Color.blue(pixel).toDouble(), 3.0)
        }

        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == baseline }
        waitForEditableCanvas()
        openEffects()
        tag("pro-effects-brightness-open")
        setProgress("pro-effects-brightness-min", 48f)
        setProgress("pro-effects-brightness-max", 64f)
        tag("pro-effects-brightness-apply")
        val brightnessShadow = shadow.copy(brightnessRange = ProEffectBrightnessRange(48, 64))
        rule.waitUntil(15_000) { effects() == listOf(invert, brightnessShadow) }
        val brightness = exportPng(work, outputFolder, chooseFormat = true)
        assertEquals(Color.TRANSPARENT, pixel(brightness, 27, 27))
        assertGold(pixel(brightness, 47, 27), 255)

        openEffects()
        val before = snapshot(work)
        tag("pro-effects-brightness-open")
        tag("pro-effects-range-channel-red")
        setProgress("pro-effects-brightness-max", 255f)
        setProgress("pro-effects-brightness-min", 224f)
        tag("pro-effects-brightness-apply")
        val rangedShadow = shadow.copy(brightnessRange =
            ProEffectBrightnessRange(224, 255, channel = ProEffectRangeChannel.RED))
        rule.waitUntil(15_000) {
            effects() == listOf(invert, rangedShadow) &&
                work.session.value.history.undo.lastOrNull()?.document == before.document
        }
        val ranged = snapshot(work)
        assertEquals(before.session.history.undo.size + 1, ranged.session.history.undo.size)
        assertEquals(before.session.sourceRevision, ranged.session.sourceRevision)
        assertEquals(before.document.layers, ranged.document.layers)
        val action = ProEffectActions.capture(ranged.document, groupId) as ProActionCapture.Ready
        assertEquals(ProEffectScope.GROUP_OUTPUT, action.pattern.scope)
        assertEquals(2, action.pattern.effects.size)
        assertEquals(invert, action.pattern.effects[0].instantiate(invert.id))
        assertEquals(rangedShadow, action.pattern.effects[1].instantiate(rangedShadow.id))

        val soft = exportPng(work, outputFolder, chooseFormat = false)
        // Invert made the original red cyan and the original cyan red before either could cast a shadow.
        assertEquals(Color.CYAN, pixel(soft, 15, 15))
        assertEquals(Color.RED, pixel(soft, 35, 15))
        assertEquals(Color.TRANSPARENT, pixel(soft, 27, 27))
        assertGold(pixel(soft, 47, 27), 255)
        assertGold(pixel(soft, 43, 27), 102)
        assertGold(pixel(soft, 47, 51), 128)

        openEffects()
        setProgress("pro-effects-shadow-softness", 0f)
        tag("pro-effects-apply-setting")
        rule.waitUntil(15_000) { effects() == listOf(invert, rangedShadow.copy(groupShadowSoftness = 0)) }
        val hard = exportPng(work, outputFolder, chooseFormat = false)
        assertEquals(Color.TRANSPARENT, pixel(hard, 27, 27))
        assertEquals(Color.TRANSPARENT, pixel(hard, 43, 27))
        assertGold(pixel(hard, 47, 27), 255)
        assertGold(pixel(hard, 47, 51), 128)
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == ranged.document }

        val wire = ProStore.encode(ranged.document)
        assertEquals(133, JSONObject(wire).getInt("version"))
        assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
        assertNull(ProStore.decode(JSONObject(wire).put("version", 132).toString()))
        assertNull(ProStore.decode(JSONObject(legacy).put("version", 133).toString()))
        option("Save project")
        waitText("Editable Pro project saved")
        val named = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(ranged.document, named.content.document)
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == ranged.document && work.session.value.saveTarget.savedRef == named.project
        }
        waitForEditableCanvas()
        assertArrayEquals(soft, exportPng(work, outputFolder, chooseFormat = true))
        assertArrayEquals(original, bytes(work.photo))
    }

    @Test fun groupStrokeRangeUsesIncomingColorsAndKeepsGroupMask() = withWork(
        projectName = "Group Stroke Range",
        sourcePixel = { index ->
            val x = index % EDGE
            val y = index / EDGE
            when {
                x in 12..19 && y in 12..19 -> Color.RED
                x in 32..39 && y in 12..19 -> Color.CYAN
                x in 12..19 && y in 32..39 -> Color.argb(128, 255, 0, 0)
                x in 32..39 && y in 32..39 -> Color.rgb(208, 20, 20)
                x in 43..46 && y in 48..55 -> Color.RED
                else -> Color.TRANSPARENT
            }
        }
    ) { work, outputFolder ->
        val original = bytes(work.photo)
        val size = ProPixelSize(EDGE, EDGE)
        val child = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = "Original colors").withNewLayerId(), size)
        val groupId = UUID.randomUUID().toString()
        val owner = ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId)
        val mask = ProGroupMask(UUID.randomUUID().toString(), groupId, size, ProCompoundSelection(listOf(
            ProSelectionOperation(ProSelectionCombine.REPLACE, ProSelectionShape.Rectangle(0.0, 0.0, .75, 1.0))
        )))
        val stroke = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.NONE, amount = 3f / 15f,
            groupOuterStroke = ProGroupStrokeColor.BLACK)
        val invert = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.INVERT)
        val group = ProLayerNode.Group(groupId, "Stroke group", listOf(ProLayerNode.Layer(requireNotNull(child.layerId))),
            mask = mask, effectStack = ProEffectStack(owner, listOf(stroke, invert)))
        val baseline = ProDocument(listOf(child), background = ProBackground.TRANSPARENT, canvasSize = size,
            layerTree = ProLayerTree(listOf(group)))
        val legacy = ProStore.encode(baseline)
        assertEquals(95, JSONObject(legacy).getInt("version"))
        assertEquals(legacy, ProStore.encode(requireNotNull(ProStore.decode(legacy))))
        assertTrue(ProStore.save(work.context, work.name, baseline))

        fun effects() = (work.document.value.layerTree?.node(groupId) as? ProLayerNode.Group)
            ?.effectStack?.effects.orEmpty()
        fun openEffects() {
            rule.openProTool("Layers")
            tag("pro-group-$groupId")
            rule.openProTool("Effects")
            waitText("Stroke group · Effects")
            tag("pro-effect-instance-${stroke.id}")
        }
        fun setRange() {
            tag("pro-effects-brightness-open")
            tag("pro-effects-range-channel-red")
            for ((setting, value) in listOf("max" to 255f, "min" to 224f, "softness" to 32f)) {
                rule.onNodeWithTag("pro-effects-brightness-$setting").performScrollTo().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
            }
        }
        fun at(pixels: IntArray, x: Int, y: Int) = pixels[y * EDGE + x]

        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == baseline }
        waitForEditableCanvas()
        openEffects()

        val before = snapshot(work)
        setRange()
        tag("pro-effects-brightness-cancel")
        assertEquals(before, snapshot(work))

        setRange()
        tag("pro-effects-brightness-apply")
        val range = ProEffectBrightnessRange(224, 255, 32, ProEffectRangeChannel.RED)
        val limited = stroke.copy(brightnessRange = range)
        rule.waitUntil(15_000) {
            effects() == listOf(limited, invert) &&
                work.session.value.history.undo.lastOrNull()?.document == before.document
        }
        val restricted = snapshot(work)
        assertEquals(before.session.history.undo.size + 1, restricted.session.history.undo.size)
        val strokeFirst = exportPng(work, outputFolder, chooseFormat = true)
        assertEquals(Color.WHITE, at(strokeFirst, 8, 15))
        assertEquals(Color.TRANSPARENT, at(strokeFirst, 28, 15))
        assertEquals(Color.argb(128, 255, 255, 255), at(strokeFirst, 8, 35))
        assertEquals(Color.argb(128, 255, 255, 255), at(strokeFirst, 28, 35))
        assertEquals(Color.WHITE, at(strokeFirst, 47, 51))
        assertEquals(Color.TRANSPARENT, at(strokeFirst, 48, 51))

        openEffects()
        tag("pro-effects-brightness-open")
        tag("pro-effects-brightness-clear")
        rule.waitUntil(15_000) { work.document.value == baseline }
        assertEquals(legacy, ProStore.encode(work.document.value))
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == restricted.document }
        openEffects()
        tag("pro-effects-move-down")
        rule.waitUntil(15_000) {
            effects() == listOf(invert, limited) &&
                work.session.value.history.undo.lastOrNull()?.document == restricted.document
        }
        val reordered = snapshot(work)
        val styled = requireNotNull(reordered.document.layerTree?.node(groupId) as? ProLayerNode.Group)
        assertEquals(group, styled.copy(effectStack = group.effectStack))
        assertEquals(before.document.layers, reordered.document.layers)
        assertEquals(before.session.sourceRevision, reordered.session.sourceRevision)
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == restricted.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == reordered.document }

        val finalPixels = exportPng(work, outputFolder, chooseFormat = false)
        assertEquals(Color.TRANSPARENT, at(finalPixels, 8, 15))
        assertEquals(Color.BLACK, at(finalPixels, 28, 15))
        assertEquals(Color.CYAN, at(finalPixels, 14, 15))
        assertEquals(Color.RED, at(finalPixels, 35, 15))

        val wire = ProStore.encode(reordered.document)
        assertEquals(130, JSONObject(wire).getInt("version"))
        assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
        assertNull(ProStore.decode(JSONObject(wire).put("version", 129).toString()))
        assertNull(ProStore.decode(JSONObject(legacy).put("version", 130).toString()))

        option("Save project")
        waitText("Editable Pro project saved")
        val named = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(reordered.document, named.content.document)
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == reordered.document && work.session.value.saveTarget.savedRef == named.project
        }
        waitForEditableCanvas()
        assertArrayEquals(finalPixels, exportPng(work, outputFolder, chooseFormat = true))
        assertArrayEquals(original, bytes(work.photo))
    }

    @Test fun nestedGroupStrokeRefusalPreservesHistoryAndNativeExport() = withWork { work, outputFolder ->
        val original = bytes(work.photo)
        val size = ProPixelSize(2000, 2000)
        val photo = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = "Original", scale = .5f).withNewLayerId(),
            ProPixelSize(EDGE, EDGE)
        )
        val innerId = UUID.randomUUID().toString()
        val owner = ProEffectOwner(ProEffectScope.GROUP_OUTPUT, innerId)
        val stroke = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.NONE, amount = 0f,
            enabled = false, groupOuterStroke = ProGroupStrokeColor.BLACK)
        val inner = ProLayerNode.Group(innerId, "Inner group", listOf(ProLayerNode.Layer(requireNotNull(photo.layerId))),
            effectStack = ProEffectStack(owner, listOf(stroke)))
        val outer = ProLayerNode.Group(UUID.randomUUID().toString(), "Outer group", listOf(inner))
        val baseline = ProDocument(listOf(photo), background = ProBackground.TRANSPARENT,
            canvasSize = size, layerTree = ProLayerTree(listOf(outer)))
        assertTrue(ProStore.save(work.context, work.name, baseline))
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == baseline }
        waitForEditableCanvas()
        rule.openProTool("Layers")
        tag("pro-group-$innerId")
        rule.openProTool("Effects")
        waitText("Inner group · Effects")

        val budgetRefusal = "This group composition exceeds the current rendering budget."
        val beforeEnable = snapshot(work)
        tag("pro-group-effect-toggle")
        waitText(budgetRefusal)
        assertEquals(beforeEnable.document, snapshot(work).document)
        assertEquals(beforeEnable.session.history, snapshot(work).session.history)
        assertEquals(beforeEnable.session.contentRevision, snapshot(work).session.contentRevision)

        tag("pro-group-effect-remove")
        rule.waitUntil(15_000) {
            (work.document.value.layerTree?.node(innerId) as? ProLayerNode.Group)?.effectStack == null
        }
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText(budgetRefusal, substring = false).fetchSemanticsNodes().isEmpty()
        }
        val beforeAdd = snapshot(work)
        tag("pro-effects-add")
        tag("pro-effects-add-outer-stroke")
        waitText(budgetRefusal)
        val afterAdd = snapshot(work)
        assertEquals(beforeAdd.document, afterAdd.document)
        assertEquals(beforeAdd.session.history, afterAdd.session.history)
        assertEquals(beforeAdd.session.contentRevision, afterAdd.session.contentRevision)
        assertEquals(baseline, ProStore.load(work.context, work.name))
        assertArrayEquals(original, bytes(work.photo))

        val pixels = exportPng(work, outputFolder, chooseFormat = true, edge = size.width)
        assertEquals(BACKDROP, pixels[1000 * size.width + 1000])
        assertEquals(Color.TRANSPARENT, pixels[0])
    }

    @Test fun v73GroupLightIsStrictAndCoexistsWithV72GroupAndFilterFlow() {
        fun id() = UUID.randomUUID().toString()
        val size = ProPixelSize(64, 64)
        val child = ProImageGeometry.recordImport(ProLayer("content://test/group-light-source", name = "Original")
            .withNewLayerId(), size)
        val childId = requireNotNull(child.layerId)
        val placement = requireNotNull(child.sourcePlacement)
        val groupId = id()
        val bevel = ProEffectInstance(id(), ProPixelEffect.NONE, groupInsetBevel = true, enabled = false)
        val invert = ProEffectInstance(id(), ProPixelEffect.INVERT)
        val owner = ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId)
        val stroke = ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), .125f, 0, flowPercent = 50)
        val coverage = ProMaskCoverage(listOf(stroke))
        val filterId = id()
        val filter = ProPaintedEffectMask(id(), filterId, childId, placement.id, ProMaskSourceRef("ab".repeat(32), 72, size),
            coverage)
        val filterEffect = ProEffectInstance(filterId, ProPixelEffect.INVERT, maskId = filter.id, paintedMask = filter)
        val filtered = child.copy(effectStack = ProEffectStack(ProEffectOwner(ProEffectScope.LAYER_CONTENT, childId),
            listOf(filterEffect)))
        val groupMask = ProGroupMask(id(), groupId, size, coverage = coverage)
        fun document(light: ProGroupBevelLight, flow: Boolean): ProDocument {
            val group = ProLayerNode.Group(groupId, "Group light wire", listOf(ProLayerNode.Layer(childId)),
                mask = groupMask.takeIf { flow },
                effectStack = ProEffectStack(owner, listOf(bevel.copy(groupBevelLight = light), invert)))
            return ProDocument(listOf(if (flow) filtered else child), canvasSize = size,
                layerTree = ProLayerTree(listOf(group)))
        }
        fun effect(wire: JSONObject, index: Int = 0) = wire.getJSONArray("layerTree").getJSONObject(0)
            .getJSONObject("groupEffectStack").getJSONArray("instances").getJSONObject(index)

        val ordinary = ProStore.encode(document(ProGroupBevelLight.UPPER_LEFT, flow = false))
        val priorFlow = ProStore.encode(document(ProGroupBevelLight.UPPER_LEFT, flow = true))
        assertEquals(69, JSONObject(ordinary).getInt("version"))
        assertEquals(72, JSONObject(priorFlow).getInt("version"))
        for (prior in listOf(ordinary, priorFlow)) {
            assertFalse(effect(JSONObject(prior)).has("bevelLight"))
            assertEquals(prior, ProStore.encode(requireNotNull(ProStore.decode(prior))))
            assertNull(ProStore.decode(JSONObject(prior).put("version", 73).toString()))
        }

        for (light in ProGroupBevelLight.entries.filter { it != ProGroupBevelLight.UPPER_LEFT }) {
            val authored = document(light, flow = true)
            val wire = ProStore.encode(authored)
            val encoded = JSONObject(wire)
            assertEquals(73, encoded.getInt("version"))
            assertEquals(light.name, effect(encoded).getString("bevelLight"))
            assertEquals(authored, ProStore.decode(wire))
            assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
            val oldVersion = JSONObject(wire).put("version", 72)
            assertNull(ProStore.decode(oldVersion.toString()))
            effect(oldVersion).remove("bevelLight")
            assertEquals(priorFlow, oldVersion.toString())
            for (invalid in listOf("unknown", "UPPER_LEFT", 3, JSONObject.NULL)) {
                val modified = JSONObject(wire)
                effect(modified).put("bevelLight", invalid)
                assertNull(ProStore.decode(modified.toString()))
            }
            val wrongEffect = JSONObject(wire)
            effect(wrongEffect, 1).put("bevelLight", light.name)
            assertNull(ProStore.decode(wrongEffect.toString()))
        }
    }

    @Test fun groupBevelV69RetainsDisabledStyleAndExistingPointRangeAndRefusesInvalidOwnership() {
        val child = ProLayer("content://test/group-bevel-source", name = "Original").withNewLayerId()
        val groupId = UUID.randomUUID().toString()
        val owner = ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId)
        val bevel = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.NONE,
            amount = .625f, strength = 173, enabled = false, groupInsetBevel = true)
        val range = ProEffectBrightnessRange(32, 224, softness = 5, channel = ProEffectRangeChannel.RED)
        val invert = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.INVERT, brightnessRange = range)
        val group = ProLayerNode.Group(groupId, "Bevel wire", listOf(ProLayerNode.Layer(requireNotNull(child.layerId))))
        fun document(vararg effects: ProEffectInstance) = ProDocument(listOf(child), canvasSize = ProPixelSize(64, 64),
            layerTree = ProLayerTree(listOf(group.copy(effectStack = ProEffectStack(owner, effects.toList())))))
        fun stack(wire: JSONObject) = wire.getJSONArray("layerTree").getJSONObject(0).getJSONObject("groupEffectStack")
        fun effect(wire: JSONObject, index: Int) = stack(wire).getJSONArray("instances").getJSONObject(index)

        val legacy = document(invert)
        val legacyBytes = ProStore.encode(legacy)
        assertEquals(66, JSONObject(legacyBytes).getInt("version"))
        val styled = document(bevel, invert)
        val wire = ProStore.encode(styled)
        val encoded = JSONObject(wire)
        assertEquals(69, encoded.getInt("version"))
        assertEquals(groupId, stack(encoded).getString("owner"))
        val record = effect(encoded, 0)
        assertEquals(setOf("id", "kind", "amountBits", "strength", "enabled"), record.keys().asSequence().toSet())
        assertEquals("GROUP_INSET_BEVEL", record.getString("kind"))
        assertEquals(bevel.amount.toBits(), record.getInt("amountBits"))
        assertEquals(173, record.getInt("strength"))
        assertFalse(record.getBoolean("enabled"))
        assertEquals("RED", effect(encoded, 1).getJSONObject("brightnessRange").getString("channel"))
        assertEquals(styled, ProStore.decode(wire))
        assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
        val named = requireNotNull(ProStore.decodeProject(ProStore.encodeProject(styled, legacy).toString(Charsets.UTF_8)))
        assertEquals(styled, named.document)
        assertEquals(legacyBytes, ProStore.encode(named.resetDocument))

        for (older in 63..68) assertNull(ProStore.decode(JSONObject(wire).put("version", older).toString()))
        assertNull(ProStore.decode(JSONObject(legacyBytes).put("version", 69).toString()))
        assertNull(ProStore.decode(JSONObject(wire).also {
            stack(it).put("owner", UUID.randomUUID().toString())
        }.toString()))
        assertNull(ProStore.decode(JSONObject(wire).also { effect(it, 0).put("id", invert.id) }.toString()))
        assertNull(ProStore.decode(JSONObject(wire).also {
            effect(it, 0).put("brightnessRange", effect(it, 1).getJSONObject("brightnessRange"))
        }.toString()))
        assertNull(ProStore.decode(JSONObject(wire).also { effect(it, 0).put("bevelSource", JSONObject()) }.toString()))
        assertThrows(IllegalArgumentException::class.java) {
            ProEffectStack(ProEffectOwner(ProEffectScope.LAYER_CONTENT, requireNotNull(child.layerId)), listOf(bevel))
        }
    }

    @Test fun groupRgbWireRequiresVersion66AndRetainsLegacyV63V64AndV65Bytes() {
        val child = ProLayer("content://test/group-rgb-source", name = "Original").withNewLayerId()
        val groupId = UUID.randomUUID().toString()
        val owner = ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId)
        val invert = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.INVERT)
        val threshold = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.THRESHOLD, amount = .75f)
        val posterize = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.POSTERIZE, enabled = false)
        val group = ProLayerNode.Group(groupId, "RGB wire",
            listOf(ProLayerNode.Layer(requireNotNull(child.layerId))))
        fun document(vararg effects: ProEffectInstance) = ProDocument(listOf(child), canvasSize = ProPixelSize(64, 64),
            layerTree = ProLayerTree(listOf(group.copy(effectStack = ProEffectStack(owner, effects.toList())))))
        fun wireGroup(wire: JSONObject) = wire.getJSONArray("layerTree").getJSONObject(0)
        fun channelRange(wire: JSONObject, index: Int) = wireGroup(wire).getJSONObject("groupEffectStack")
            .getJSONArray("instances").getJSONObject(index).getJSONObject("brightnessRange")

        val brightness = ProEffectBrightnessRange(64, 191, softness = 8)
        val originalV63 = document(invert)
        val originalV64 = document(threshold, invert)
        val originalV65 = document(threshold, invert.copy(brightnessRange = brightness))
        listOf(originalV63, originalV64, originalV65).forEachIndexed { index, expected ->
            val oldWire = ProStore.encode(expected)
            assertEquals(63 + index, JSONObject(oldWire).getInt("version"))
            val decoded = requireNotNull(ProStore.decode(oldWire))
            assertEquals(expected, decoded)
            assertEquals(oldWire, ProStore.encode(decoded))
            assertNull(ProStore.decode(JSONObject(oldWire).put("version", 66).toString()))
        }
        assertFalse(channelRange(JSONObject(ProStore.encode(originalV65)), 1).has("channel"))

        val channels = listOf(ProEffectRangeChannel.RED, ProEffectRangeChannel.GREEN, ProEffectRangeChannel.BLUE)
        val rgb = document(
            invert.copy(brightnessRange = brightness.copy(channel = channels[0])),
            threshold.copy(brightnessRange = brightness.copy(channel = channels[1])),
            posterize.copy(brightnessRange = brightness.copy(channel = channels[2]))
        )
        val wire = ProStore.encode(rgb)
        val encoded = JSONObject(wire)
        assertEquals(66, encoded.getInt("version"))
        assertEquals(groupId, wireGroup(encoded).getJSONObject("groupEffectStack").getString("owner"))
        channels.forEachIndexed { index, channel ->
            assertEquals(channel.name, channelRange(encoded, index).getString("channel"))
        }
        assertEquals(rgb, ProStore.decode(wire))
        assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
        val resetWire = ProStore.encode(originalV65)
        val project = requireNotNull(
            ProStore.decodeProject(ProStore.encodeProject(rgb, originalV65).toString(Charsets.UTF_8))
        )
        assertEquals(rgb, project.document)
        assertEquals(resetWire, ProStore.encode(project.resetDocument))
        for (older in 63..65) {
            assertNull(ProStore.decode(JSONObject(wire).put("version", older).toString()))
        }
        val explicitBrightness = JSONObject(wire).also { channelRange(it, 0).put("channel", "BRIGHTNESS") }
        val invalidChannel = JSONObject(wire).also { channelRange(it, 1).put("channel", "ALPHA") }
        val invertedBounds = JSONObject(wire).also { channelRange(it, 2).put("minimum", 192) }
        assertNull(ProStore.decode(explicitBrightness.toString()))
        assertNull(ProStore.decode(invalidChannel.toString()))
        assertNull(ProStore.decode(invertedBounds.toString()))
    }

    private fun currentMode(work: Work, id: String): ProGroupCompositing? =
        (work.document.value.layerTree?.node(id) as? ProLayerNode.Group)?.compositing

    private fun assertCompositing(label: String) {
        rule.onNodeWithTag("pro-group-compositing").performScrollTo().assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, label))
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

    private fun exportPng(work: Work, outputFolder: File, chooseFormat: Boolean, edge: Int = EDGE): IntArray {
        val output = ownedPng(outputFolder, "output") { it.write(byteArrayOf(31, 47, 59, 71)) }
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
        waitText("Exported $edge × $edge.", substring = true)
        val image = requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream))
        try {
            assertEquals(edge, image.width)
            assertEquals(edge, image.height)
            return IntArray(edge * edge).also { image.getPixels(it, 0, edge, 0, 0, edge, edge) }
        } finally {
            image.recycle()
        }
    }

    private fun withWork(
        sourcePixel: (Int) -> Int = { BACKDROP }, projectName: String? = null, test: (Work, File) -> Unit
    ) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-pass-through-group-gesture-").toFile()
        var outputFolder: File? = null
        var fixture: Work? = null
        var testFailure: Throwable? = null
        try {
            // These are ordinary picker fixtures. The Pro package root requires canonical original fingerprints.
            val fixtureRoot = File(activity.filesDir, "collage-package-sources-v1")
            check(fixtureRoot.isDirectory || fixtureRoot.mkdirs())
            val mediaFolder = Files.createTempDirectory(fixtureRoot.toPath(), "gesture-test-").toFile()
            outputFolder = mediaFolder
            val files = File(folder, "files").apply { check(mkdir()) }
            val context = object : ContextWrapper(activity) {
                override fun getFilesDir() = files
                override fun getCacheDir() = folder
            }
            val photo = ownedPng(mediaFolder, "source") { out ->
                val bitmap = Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.setPixels(IntArray(EDGE * EDGE, sourcePixel), 0, EDGE, 0, 0, EDGE, EDGE)
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                } finally {
                    bitmap.recycle()
                }
            }
            check(EmbeddedProSources.proof(context, photo) == null) {
                "The fixture must enter Pro as an ordinary resolver source."
            }
            val current = Work(context, photo,
                projectName ?: "Pass through group " + System.nanoTime().toString().takeLast(10))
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
            test(current, mediaFolder)
        } catch (problem: Throwable) {
            testFailure = problem
            throw problem
        } finally {
            val cleanup = runCatching {
                try {
                    fixture?.let { current ->
                        rule.runOnIdle { current.mounted.value = false }
                        rule.waitForIdle()
                        ProStore.delete(current.context, current.name)
                    }
                } finally {
                    try {
                        check(folder.deleteRecursively())
                    } finally {
                        outputFolder?.let { check(it.deleteRecursively()) }
                    }
                }
            }.exceptionOrNull()
            if (cleanup != null) {
                val primary = testFailure
                if (primary == null) throw cleanup
                primary.addSuppressed(cleanup)
            }
        }
    }

    private fun ownedPng(folder: File, role: String, write: (OutputStream) -> Unit): Uri {
        val file = File.createTempFile(role + "-", ".png", folder)
        file.outputStream().use(write)
        val activity = rule.activity
        val uri = FileProvider.getUriForFile(activity, activity.packageName + ".nativework", file)
        val length = requireNotNull(resolver.openAssetFileDescriptor(uri, "r")).use { it.length }
        check(length == file.length() && length > 0L)
        return uri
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
        val BACKDROP = Color.rgb(64, 64, 64)
        val INVERTED = Color.rgb(191, 191, 191)
        val HALF = Color.rgb(128, 128, 128)
        val PNG_END = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
    }
}
