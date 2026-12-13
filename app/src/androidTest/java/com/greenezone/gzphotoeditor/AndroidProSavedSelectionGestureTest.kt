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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProAuthoredSelectionRefinement
import com.greenezone.gzphotoeditor.editor.ProAuthoredSelectionStep
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProCompoundMask
import com.greenezone.gzphotoeditor.editor.ProCompoundSelection
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProGroupMask
import com.greenezone.gzphotoeditor.editor.ProImageGeometry
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.ProLayerTree
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProSavedSelections
import com.greenezone.gzphotoeditor.editor.ProSelectionCombine
import com.greenezone.gzphotoeditor.editor.ProSelectionCoverageCombination
import com.greenezone.gzphotoeditor.editor.ProSelectionCoverageStep
import com.greenezone.gzphotoeditor.editor.ProSelectionOperation
import com.greenezone.gzphotoeditor.editor.ProSelectionShape
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.editor.withNewLayerId
import com.greenezone.gzphotoeditor.ui.ProViewportSemanticsKey
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProSavedSelectionGestureTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val canvas get() = rule.onNodeWithTag("pro-canvas")
    private val resolver get() = rule.activity.contentResolver

    private class Work(val context: Context, val photo: Uri, val output: Uri, val project: String) {
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val document = mutableStateOf(ProDocument())
        val session = mutableStateOf(ProWorkspaceSession())
        var selectedPhotos = 0
        var destinations = 0
    }

    private data class Snapshot(val document: ProDocument, val session: ProWorkspaceSession)


    @Test fun savedSelectionGuidanceMatchesClearAndReplacementHistory() = withWork { work ->
        val originalBytes = bytes(work.photo)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
        waitForCanvas()
        rule.openProTool("Select")
        tap("Combine shapes", scroll = true)
        drawRectangle(.2f, .2f, .8f, .8f)
        tap("Saved selections", scroll = true)
        rule.onNodeWithTag("pro-saved-selection-save-help").performScrollTo().assertIsDisplayed()
            .assertTextEquals("Saving clears the active selection. Recall the saved selection to select it again.")
        val beforeSave = snapshot(work)
        tap("Save current selection", scroll = true)
        rule.onNodeWithText("Save this selection in the editable project and clear the active selection. Use Recall to select it again.")
            .assertIsDisplayed()
        enterNameAndSave("Clear guidance")
        waitText("Selection saved. Active selection cleared.")
        val savedSelection = snapshot(work)
        assertCheckpoint(beforeSave, savedSelection)
        assertEquals(beforeSave.document.layers, savedSelection.document.layers)
        val channel = savedSelection.document.savedSelections.channels.single()
        assertEquals("Clear guidance", channel.name)
        assertGestureBounds(channel.selection.operations.single().shape as ProSelectionShape.Rectangle, .2, .8)
        rule.onNodeWithText("Save current selection", substring = false).performScrollTo().assertIsNotEnabled()
        tapChannel(channel.name)
        rule.onNodeWithText("Replace from current selection", substring = false).performScrollTo().assertIsNotEnabled()

        tap("Recall", scroll = true)
        waitText("Saved selection recalled.")
        tap("Saved selections", scroll = true)
        tapChannel(channel.name)
        rule.onNodeWithTag("pro-saved-selection-replace-help").performScrollTo().assertIsDisplayed()
            .assertTextEquals("Replacing clears the active selection, even when the saved shape is unchanged.")
        val beforeIdentical = snapshot(work)
        tap("Replace from current selection", scroll = true)
        waitText("Saved selection replaced. Active selection cleared.")
        assertEquals("An identical replacement clears only the active selection", beforeIdentical, snapshot(work))
        rule.onNodeWithText("Save current selection", substring = false).performScrollTo().assertIsNotEnabled()
        rule.onNodeWithText("Replace from current selection", substring = false).performScrollTo().assertIsNotEnabled()
        rule.onNodeWithTag("pro-saved-selection-replace-help").assertDoesNotExist()

        tap("Back to selection", scroll = true)
        drawRectangle(.3f, .3f, .7f, .7f)
        tap("Saved selections", scroll = true)
        tapChannel(channel.name)
        val beforeReplace = snapshot(work)
        tap("Replace from current selection", scroll = true)
        waitText("Saved selection replaced. Active selection cleared.")
        val replaced = snapshot(work)
        assertCheckpoint(beforeReplace, replaced)
        assertEquals(beforeReplace.document.layers, replaced.document.layers)
        val updated = replaced.document.savedSelections.channels.single()
        assertEquals(channel.id, updated.id)
        assertEquals(channel.name, updated.name)
        assertNotEquals(channel.selection, updated.selection)
        assertGestureBounds(updated.selection.operations.single().shape as ProSelectionShape.Rectangle, .3, .7)
        rule.onNodeWithText("Save current selection", substring = false).performScrollTo().assertIsNotEnabled()
        rule.onNodeWithContentDescription("Undo", substring = false).assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.document.value == beforeReplace.document }
        assertEquals(beforeReplace.session.history.undo, snapshot(work).session.history.undo)
        assertEquals(replaced.document, snapshot(work).session.history.redo.single().document)
        rule.onNodeWithContentDescription("Redo", substring = false).assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.document.value == replaced.document }
        assertEquals(replaced.session.history, snapshot(work).session.history)

        option("Save project")
        enterNameAndSave(work.project)
        waitText("Editable Pro project saved")
        val named = requireNotNull(ProStore.loadNamed(work.context, work.project))
        assertEquals(work.project, named.project.name)
        assertEquals(replaced.document, named.content.document)
        rule.runOnIdle { work.mounted.value = false }
        rule.waitForIdle()
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
            work.mounted.value = true
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tap(named.project.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == named.content.document &&
                work.session.value.saveTarget.savedRef == named.project
        }
        waitForCanvas()
        rule.openProTool("Select")
        tap("Saved selections", scroll = true)
        tapChannel(channel.name)
        tap("Recall", scroll = true)
        waitText("Saved selection recalled.")
        tap("Saved selections", scroll = true)
        tapChannel(channel.name)
        rule.onNodeWithText("Replace from current selection", substring = false).performScrollTo().assertIsEnabled()
        assertEquals(updated, snapshot(work).document.savedSelections.channels.single())
        val recalled = snapshot(work)
        val untouchedOutput = bytes(work.output)
        option("Export image…")
        waitText("Apply or clear the current selection before leaving Photo Pro.")
        rule.onNode(isDialog()).assertDoesNotExist()
        rule.onNodeWithText("JPEG · JPG  ▾", substring = false).assertDoesNotExist()
        assertEquals("Refused export keeps the complete settled work", recalled, snapshot(work))
        assertEquals(named, ProStore.loadNamed(work.context, work.project))
        assertArrayEquals(originalBytes, bytes(work.photo))
        assertArrayEquals(untouchedOutput, bytes(work.output))
        assertNull(PendingExportJournal(work.context.filesDir).read(ExportWorkspace.PRO))
        rule.runOnIdle {
            assertEquals(1, work.selectedPhotos)
            assertEquals(0, work.destinations)
        }

        tap("Back to selection", scroll = true)
        tap("Discard shapes", scroll = true)
        rule.onNodeWithText("Apply linked mask", substring = false).performScrollTo().assertIsNotEnabled()
        rule.onNodeWithText("Discard shapes", substring = false).performScrollTo().assertIsNotEnabled()
        rule.onNodeWithText("Single shape", substring = false).performScrollTo().assertIsEnabled()
        tap("Saved selections", scroll = true)
        tapChannel(channel.name)
        rule.onNodeWithText("Save current selection", substring = false).performScrollTo().assertIsNotEnabled()
        rule.onNodeWithText("Replace from current selection", substring = false).performScrollTo().assertIsNotEnabled()
        assertEquals("Discard clears only the transient selection", recalled, snapshot(work))
        assertEquals(updated, snapshot(work).document.savedSelections.channels.single())
        assertEquals(named, ProStore.loadNamed(work.context, work.project))
        assertArrayEquals(originalBytes, bytes(work.photo))
        assertArrayEquals(untouchedOutput, bytes(work.output))
        assertNull(PendingExportJournal(work.context.filesDir).read(ExportWorkspace.PRO))
        rule.runOnIdle {
            assertEquals(1, work.selectedPhotos)
            assertEquals(0, work.destinations)
        }

        assertTrue("Saved selections do not alter the unmasked photo's decoded output",
            exportPng(work).all { it == Color.BLUE })
        assertEquals(recalled, snapshot(work))
        assertEquals(named, ProStore.loadNamed(work.context, work.project))
        assertArrayEquals(originalBytes, bytes(work.photo))
        rule.runOnIdle {
            assertEquals(1, work.selectedPhotos)
            assertEquals(1, work.destinations)
        }
    }

    @Test fun invertsFeatheredCoverageAfterRefinementAndKeepsItsAuthoredEdgeAfterNamedReopen() =
        withWork(useOwnedPngs = true) { work ->
            val source = bytes(work.photo)
            val size = ProPixelSize(EDGE, EDGE)
            val layer = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Feather target", scale = 1.25f).withNewLayerId(), size)
            val geometric = ProCompoundSelection(listOf(
                ProSelectionOperation(ProSelectionCombine.REPLACE, ProSelectionShape.Rectangle(0.0, .25, .5, .75)),
                ProSelectionOperation.invertArtboard(), ProSelectionOperation.invertArtboard()
            ))
            val channels = requireNotNull(ProSavedSelections().save(UUID.randomUUID().toString(), "Feather seed", geometric))
            val baseline = ProDocument(listOf(layer), background = ProBackground.TRANSPARENT, canvasSize = size,
                savedSelections = channels)
            val priorWire = ProStore.encode(baseline)
            assertEquals(79, JSONObject(priorWire).getInt("version"))
            assertEquals(priorWire, ProStore.encode(requireNotNull(ProStore.decode(priorWire))))
            assertTrue(ProStore.save(work.context, work.project, baseline))

            fun openNamed(expected: ProDocument) {
                val saved = requireNotNull(ProStore.loadNamed(work.context, work.project))
                assertEquals(expected, saved.content.document)
                option("Open project…")
                tap(work.project, scroll = true)
                rule.waitUntil(15_000) {
                    work.document.value == expected && work.session.value.saveTarget.savedRef == saved.project
                }
                waitForCanvas()
            }
            fun reopen(expected: ProDocument) {
                rule.runOnIdle {
                    work.document.value = ProDocument()
                    work.session.value = ProWorkspaceSession()
                    work.generation.intValue++
                }
                waitText("Open a photo or create a canvas from Options.")
                openNamed(expected)
            }
            fun recall(name: String) {
                tap("Saved selections", scroll = true)
                tapChannel(name)
                tap("Recall", scroll = true)
                waitText("Saved selection recalled.")
            }
            fun action(id: String) = rule.onNodeWithTag("pro-selection-refinement-$id").performScrollTo()
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            fun invert() = tap("Invert selection", scroll = true)
            fun exportFreshPng(chooseFormat: Boolean = true): IntArray {
                requireNotNull(resolver.openOutputStream(work.output, "wt")).use { it.write(1) }
                return exportPng(work, chooseFormat)
            }

            openNamed(baseline)
            rule.openProTool("Select")
            recall("Feather seed")
            val beforeRefine = snapshot(work)
            action("open")
            action("feather")
            rule.onNodeWithTag("pro-selection-refinement-radius").performScrollTo().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(1f)) }
            waitText("Radius 1 px on the 64 × 64 artboard")
            action("preview")
            rule.waitUntil(15_000) {
                rule.onAllNodes(hasTestTag("pro-selection-refinement-apply") and isEnabled())
                    .fetchSemanticsNodes().isNotEmpty()
            }
            action("apply")
            invert()
            drawRectangle(.65f, .25f, .83f, .60f)
            waitText("Undo the inversion after refinement before adding shapes.")
            tap("Undo selection step", scroll = true)
            action("open")
            rule.onNodeWithTag("pro-selection-refinement-feather").assertIsSelected()
            waitText("Radius 1 px on the 64 × 64 artboard")
            tap("Back to selection", scroll = true)
            invert()
            invert()
            tap("Undo selection step", scroll = true)
            assertEquals(beforeRefine.document, snapshot(work).document)
            assertEquals(beforeRefine.session.history, snapshot(work).session.history)

            tap("Saved selections", scroll = true)
            tap("Save current selection", scroll = true)
            enterNameAndSave("Feather then invert")
            rule.waitUntil(15_000) { work.document.value.savedSelections.channels.size == 2 }
            val savedChannel = snapshot(work)
            assertCheckpoint(beforeRefine, savedChannel)
            val inverse = savedChannel.document.savedSelections.channels.last().selection
            assertEquals(geometric.operations, inverse.operations.dropLast(1))
            assertEquals(ProSelectionCombine.INVERT_REFINED, inverse.operations.last().mode)
            assertEquals(1, requireNotNull(inverse.refinement).radiusPx)
            option("Save project")
            waitText("Editable Pro project saved")
            val wire = ProStore.encode(savedChannel.document)
            assertEquals(80, JSONObject(wire).getInt("version"))
            assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
            val downgraded = JSONObject(wire).put("version", 79)
            val ops = downgraded.getJSONObject("savedSelections").getJSONArray("channels").getJSONObject(1)
                .getJSONArray("operations")
            assertEquals("INVERT_REFINED", ops.getJSONObject(3).getString("mode"))
            assertEquals(1, ops.getJSONObject(3).length())
            assertNull(ProStore.decode(downgraded.toString()))
            ops.remove(3)
            assertNotNull(ProStore.decode(downgraded.toString()))
            assertNull(ProStore.decode(downgraded.put("version", 80).toString()))

            reopen(savedChannel.document)
            rule.openProTool("Select")
            recall("Feather then invert")
            tap("Apply linked mask", scroll = true)
            rule.waitUntil(15_000) { work.document.value.layers.single().compoundMask?.selection == inverse }
            val applied = snapshot(work)
            val mask = requireNotNull(applied.document.layers.single().compoundMask)
            assertEquals(layer.layerId, mask.attachment.layerId)
            assertEquals(layer.nativePlacementId, mask.attachment.placementId)

            // Radius one has separable weights [1, 2, 1]. Pad the raw rectangle with zero.
            fun expected(x: Int, y: Int): Int {
                if (x !in 0 until EDGE || y !in 0 until EDGE) return 0
                var weight = 0
                for (dy in -1..1) for (dx in -1..1) {
                    if (x + dx in 0..31 && y + dy in 16..47) {
                        weight += (2 - kotlin.math.abs(dx)) * (2 - kotlin.math.abs(dy))
                    }
                }
                return 255 - (weight * 255 + 8) / 16
            }
            fun assertAlpha(png: IntArray, shift: Int) {
                for (y in 0 until EDGE) for (x in 0 until EDGE) {
                    assertEquals("Alpha at ($x,$y), linked shift $shift", expected(x - shift, y),
                        Color.alpha(png[y * EDGE + x]))
                }
            }

            val png = exportFreshPng()
            assertEquals(listOf(64, 0, 64, 191, 255),
                listOf(0, 1, 31, 32, 33).map { Color.alpha(png[32 * EDGE + it]) })
            assertAlpha(png, shift = 0)
            rule.openProTool("Transform")
            tap("Precise transform", scroll = true)
            val x = rule.onNode(hasText("X position (%)") and hasSetTextAction() and hasAnyAncestor(isDialog()))
            x.performTextClearance()
            x.performTextInput("51.5625")
            rule.onNode(hasText("Apply") and hasAnyAncestor(isDialog())).assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.document.value.layers.single().x == .515625f }
            val moved = snapshot(work)
            assertCheckpoint(applied, moved)
            assertEquals(mask, moved.document.layers.single().compoundMask)
            val shifted = exportFreshPng(chooseFormat = false)
            assertAlpha(shifted, shift = 1)
            assertEquals(0, Color.alpha(shifted[32 * EDGE]))
            assertEquals(64, Color.alpha(shifted[32 * EDGE + 1]))
            option("Save project")
            waitText("Editable Pro project saved")
            reopen(moved.document)
            assertArrayEquals(shifted, exportFreshPng())
            assertArrayEquals(source, bytes(work.photo))
        }

    @Test fun invertsTheOwnedCompoundSelectionThroughRecallIntersectUndoAndNamedReopen() =
        withWork(useOwnedPngs = true) { work ->
            val bytesBefore = bytes(work.photo)
            val size = ProPixelSize(EDGE, EDGE)
            val target = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Selection target").withNewLayerId(), size)
            val other = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Other photo", visible = false).withNewLayerId(), size)
            val baseline = ProDocument(listOf(other, target), background = ProBackground.TRANSPARENT, canvasSize = size)
            assertTrue(ProStore.save(work.context, work.project, baseline))
            option("Open project…")
            tap(work.project, scroll = true)
            rule.waitUntil(15_000) { work.document.value == baseline }
            waitForCanvas()

            fun selectLayer(index: Int) {
                rule.openProTool("Layers")
                rule.onNodeWithTag("pro-layer-$index").performScrollTo().assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                rule.openProTool("Select")
            }
            fun expectOverlay(outside: Boolean, ring: Boolean, hole: Boolean) {
                rule.waitUntil(15_000) {
                    val frame = canvas.fetchSemanticsNode().config[ProViewportSemanticsKey]
                    val image = canvas.captureToImage()
                    val pixels = image.toPixelMap()
                    val edge = minOf(image.width, image.height) * frame.zoom
                    fun tinted(pixel: Int): Boolean {
                        val norm = (pixel + .5f) / EDGE
                        val x = (image.width / 2f + (norm - frame.x) * edge).toInt()
                        val y = (image.height / 2f + (norm - frame.y) * edge).toInt()
                        return Color.red(pixels[x, y].toArgb()) > 15
                    }
                    tinted(4) == outside && tinted(18) == ring && tinted(32) == hole
                }
            }
            fun invert() = tap("Invert selection", scroll = true)
            fun recall() {
                tap("Saved selections", scroll = true)
                tapChannel("Inverted opening")
                tap("Recall", scroll = true)
                waitText("Saved selection recalled.")
            }
            fun reopen(expected: ProDocument) {
                val saved = requireNotNull(ProStore.loadNamed(work.context, work.project))
                assertEquals(expected, saved.content.document)
                rule.runOnIdle {
                    work.document.value = ProDocument()
                    work.session.value = ProWorkspaceSession()
                    work.generation.intValue++
                }
                waitText("Open a photo or create a canvas from Options.")
                option("Open project…")
                tap(work.project, scroll = true)
                rule.waitUntil(15_000) {
                    work.document.value == expected && work.session.value.saveTarget.savedRef == saved.project
                }
                waitForCanvas()
            }

            selectLayer(1)
            val before = snapshot(work)
            tap("Combine shapes", scroll = true)
            drawRectangle(.2f, .2f, .8f, .8f)
            tap("Subtract", scroll = true)
            drawRectangle(.4f, .4f, .6f, .6f)
            expectOverlay(outside = false, ring = true, hole = false)
            invert()
            expectOverlay(outside = true, ring = false, hole = true)
            // Invert must leave the pending Subtract mode in place for the next actual gesture.
            drawRectangle(.03f, .03f, .13f, .13f)
            expectOverlay(outside = false, ring = false, hole = true)
            tap("Undo selection step", scroll = true)
            expectOverlay(outside = true, ring = false, hole = true)
            invert()
            expectOverlay(outside = false, ring = true, hole = false)
            tap("Undo selection step", scroll = true)
            expectOverlay(outside = true, ring = false, hole = true)
            assertEquals(before.document, snapshot(work).document)
            assertEquals(before.session.history, snapshot(work).session.history)

            tap("Saved selections", scroll = true)
            tap("Save current selection", scroll = true)
            enterNameAndSave("Inverted opening")
            rule.waitUntil(15_000) { work.document.value.savedSelections.channels.size == 1 }
            val authored = snapshot(work)
            assertCheckpoint(before, authored)
            val channel = authored.document.savedSelections.channels.single()
            assertEquals(listOf(ProSelectionCombine.REPLACE, ProSelectionCombine.SUBTRACT, ProSelectionCombine.INVERT),
                channel.selection.operations.map { it.mode })
            val outer = channel.selection.operations[0].shape as ProSelectionShape.Rectangle
            val hole = channel.selection.operations[1].shape as ProSelectionShape.Rectangle

            selectLayer(0)
            rule.onNodeWithTag("pro-selection-invert").assertDoesNotExist()
            assertEquals(authored.document, snapshot(work).document)
            option("Save project")
            waitText("Editable Pro project saved")
            val wire = ProStore.encode(authored.document)
            assertEquals(79, JSONObject(wire).getInt("version"))
            assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
            val downgraded = JSONObject(wire).put("version", 12)
            val operations = downgraded.getJSONObject("savedSelections").getJSONArray("channels").getJSONObject(0)
                .getJSONArray("operations")
            assertEquals(1, operations.getJSONObject(2).length())
            assertNull(ProStore.decode(downgraded.toString()))
            operations.remove(2)
            assertNotNull(ProStore.decode(downgraded.toString()))
            assertNull(ProStore.decode(downgraded.put("version", 79).toString()))

            reopen(authored.document)
            selectLayer(1)
            recall()
            expectOverlay(outside = true, ring = false, hole = true)
            tap("Intersect", scroll = true)
            drawRectangle(.3f, .3f, .7f, .7f)
            expectOverlay(outside = false, ring = false, hole = true)
            tap("Undo selection step", scroll = true)
            expectOverlay(outside = true, ring = false, hole = true)
            val recalled = snapshot(work)
            tap("Apply linked mask", scroll = true)
            rule.waitUntil(15_000) { work.document.value.layers[1].compoundMask != null }
            val applied = snapshot(work)
            assertCheckpoint(recalled, applied)
            assertEquals(other, applied.document.layers[0])
            val masked = applied.document.layers[1]
            val mask = requireNotNull(masked.compoundMask)
            assertEquals(target, masked.copy(compoundMask = null))
            assertEquals(target.layerId, mask.attachment.layerId)
            assertEquals(target.nativePlacementId, mask.attachment.placementId)
            assertEquals(channel.selection, mask.selection)
            val pixels = exportPng(work)
            assertEquals(Color.BLUE, pixels[4 * EDGE + 4])
            assertEquals(0, Color.alpha(pixels[18 * EDGE + 18]))
            assertEquals(Color.BLUE, pixels[32 * EDGE + 32])
            assertCoverage(pixels, outer, hole, inverted = true)

            option("Save project")
            waitText("Editable Pro project saved")
            reopen(applied.document)
            requireNotNull(resolver.openOutputStream(work.output, "wt")).use { it.write(1) }
            assertArrayEquals(pixels, exportPng(work))
            assertArrayEquals(bytesBefore, bytes(work.photo))
        }

    @Test fun physicalSelectionSurvivesNamedSaveAndRecallAppliesItsExactMaskPixels() = withWork { work ->
        val originalBytes = bytes(work.photo)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
        waitForCanvas()
        val initial = snapshot(work)
        assertTrue(initial.document.savedSelections.channels.isEmpty())
        assertNull(initial.document.layers.single().compoundMask)

        rule.openProTool("Select")
        tap("Combine shapes", scroll = true)
        drawRectangle(.2f, .2f, .8f, .8f)
        tap("Subtract", scroll = true)
        drawRectangle(.4f, .4f, .6f, .6f)
        assertEquals(initial.document, snapshot(work).document)
        assertEquals(initial.session.history, snapshot(work).session.history)

        tap("Saved selections", scroll = true)
        tap("Save current selection", scroll = true)
        enterNameAndSave("Subject with opening")
        rule.waitUntil(15_000) {
            work.document.value.savedSelections.channels.singleOrNull()?.name == "Subject with opening"
        }
        val created = snapshot(work)
        assertCheckpoint(initial, created)
        assertEquals(initial.document.layers, created.document.layers)
        val channel = created.document.savedSelections.channels.single()
        assertEquals(channel.id, UUID.fromString(channel.id).toString())
        assertEquals(listOf(ProSelectionCombine.REPLACE, ProSelectionCombine.SUBTRACT),
            channel.selection.operations.map { it.mode })
        val outer = channel.selection.operations[0].shape as ProSelectionShape.Rectangle
        val hole = channel.selection.operations[1].shape as ProSelectionShape.Rectangle
        assertGestureBounds(outer, .2, .8)
        assertGestureBounds(hole, .4, .6)

        tapChannel("Subject with opening")
        tap("Rename selection", scroll = true)
        enterNameAndSave("Subject and cutout")
        rule.waitUntil(15_000) {
            work.document.value.savedSelections.channels.singleOrNull()?.name == "Subject and cutout"
        }
        val renamed = snapshot(work)
        assertCheckpoint(created, renamed)
        assertEquals(created.document.layers, renamed.document.layers)
        assertEquals(channel.copy(name = "Subject and cutout"), renamed.document.savedSelections.channels.single())

        option("Save project")
        enterNameAndSave(work.project)
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.project))
        assertEquals(renamed.document, saved.content.document)
        val file = requireNotNull(File(work.context.filesDir, "gz_pro_projects").listFiles())
            .single { it.isFile && it.extension == "gzpro" }
        val wire = JSONObject(file.readText(Charsets.UTF_8))
        assertEquals(12, wire.getInt("version"))
        assertFalse(wire.getJSONArray("layers").getJSONObject(0).has("compoundMask"))
        val channels = wire.getJSONObject("savedSelections")
        assertEquals(1, channels.getInt("version"))
        assertEquals(1, channels.getJSONArray("channels").length())
        val storedChannel = channels.getJSONArray("channels").getJSONObject(0)
        assertEquals(channel.id, storedChannel.getString("id"))
        assertEquals("Subject and cutout", storedChannel.getString("name"))
        assertEquals(2, storedChannel.getJSONArray("operations").length())

        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tap(work.project, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == saved.content.document && work.session.value.saveTarget.savedRef == saved.project
        }
        waitForCanvas()
        val reopened = snapshot(work)
        assertEquals(renamed.document.savedSelections, reopened.document.savedSelections)

        rule.openProTool("Select")
        tap("Combine shapes", scroll = true)
        tap("Saved selections", scroll = true)
        tapChannel("Subject and cutout")
        tap("Recall", scroll = true)
        waitText("Apply linked mask")
        val recalled = snapshot(work)
        assertEquals(reopened.document, recalled.document)
        assertEquals(reopened.session.history, recalled.session.history)
        assertEquals(reopened.session.contentRevision, recalled.session.contentRevision)

        tap("Apply linked mask", scroll = true)
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.compoundMask != null }
        val applied = snapshot(work)
        assertCheckpoint(reopened, applied)
        assertEquals(reopened.document.savedSelections, applied.document.savedSelections)
        val layer = applied.document.layers.single()
        val mask = requireNotNull(layer.compoundMask)
        assertEquals(reopened.document.layers.single(), layer.copy(compoundMask = null))
        assertEquals(channel.selection, mask.selection)
        assertEquals(layer.layerId, mask.attachment.layerId)
        assertEquals(layer.nativePlacementId, mask.attachment.placementId)
        assertEquals(work.photo.toString(), layer.uri)

        val pixels = exportPng(work)
        assertEquals(0, Color.alpha(pixels[6 * EDGE + 6]))
        assertEquals(Color.BLUE, pixels[18 * EDGE + 18])
        assertEquals(0, Color.alpha(pixels[32 * EDGE + 32]))
        assertEquals(Color.BLUE, pixels[43 * EDGE + 43])
        assertCoverage(pixels, outer, hole)
        assertEquals(saved, ProStore.loadNamed(work.context, work.project))
        assertArrayEquals(originalBytes, bytes(work.photo))
        rule.runOnIdle {
            assertEquals(1, work.selectedPhotos)
            assertEquals(1, work.destinations)
        }
    }

    @Test fun concavePolygonReopensAsTheSameChannelAndAppliesItsExactSourceMask() = withWork { work ->
        val originalBytes = bytes(work.photo)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
        waitForCanvas()
        rule.openProTool("Select")
        tap("Combine shapes", scroll = true)
        drawRectangle(.14f, .14f, .86f, .86f)
        val baseline = snapshot(work)
        val finish = rule.onNodeWithTag("pro-polygon-finish")
        val vertexCount = rule.onNodeWithTag("pro-polygon-vertex-count")
        fun viewport() = canvas.fetchSemanticsNode().config[ProViewportSemanticsKey]
        fun vertex(x: Float, y: Float) = tapPolygonVertex(x, y)
        tap("Polygon", scroll = true)
        vertexCount.assertTextEquals("0 vertices")
        finish.assertIsNotEnabled()
        vertex(.23f, .23f)
        vertex(.77f, .77f)
        vertex(.23f, .77f)
        vertex(.77f, .23f)
        vertexCount.assertTextEquals("4 vertices")
        tap("Finish polygon", scroll = true)
        waitText("The edges must form an area without crossing or overlapping.")
        assertEquals(baseline, snapshot(work))
        tap("Undo vertex", scroll = true)
        vertexCount.assertTextEquals("3 vertices")
        tap("Cancel polygon", scroll = true)
        rule.onNodeWithText("Apply linked mask").assertIsEnabled()

        tap("Polygon", scroll = true)
        val collapseTools = rule.onNodeWithContentDescription("Collapse tools")
        val expandTools = rule.onNodeWithContentDescription("Expand tools")
        collapseTools.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        expandTools.assertIsDisplayed()
        vertexCount.assertDoesNotExist()
        vertex(.5f, .5f)
        expandTools.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        collapseTools.assertIsDisplayed()
        vertexCount.assertTextEquals("0 vertices")
        assertEquals(baseline.document, snapshot(work).document)

        canvas.performTouchInput {
            val radius = minOf(width, height) * .14f
            val spread = Offset(radius, 0f)
            val pan = Offset(radius * .35f, radius * .28f)
            down(0, center - spread)
            down(1, center + spread)
            updatePointerTo(0, center - spread * 1.5f)
            updatePointerTo(1, center + spread * 1.5f)
            move()
            updatePointerTo(0, center - spread * 1.5f - pan)
            updatePointerTo(1, center + spread * 1.5f - pan)
            move()
            up(0)
            up(1)
        }
        rule.waitUntil(15_000) {
            val moved = viewport()
            moved.zoom in 1.45f..1.55f && (moved.x > .51f || moved.y > .51f)
        }
        vertexCount.assertTextEquals("0 vertices")
        val expected = listOf(.23f to .23f, .77f to .23f, .77f to .46f, .46f to .46f, .46f to .77f, .23f to .77f)
        expected.forEach { (x, y) -> vertex(x, y) }
        vertexCount.assertTextEquals("6 vertices")
        val displayed = canvas.captureToImage()
        val visible = displayed.toPixelMap()
        val amber = Color.rgb(250, 224, 130)
        assertTrue((0 until displayed.height).any { y ->
            (0 until displayed.width).any { x -> visible[x, y].toArgb() == amber }
        })
        tap("Finish polygon", scroll = true)
        finish.assertDoesNotExist()
        assertEquals(baseline.document, snapshot(work).document)
        assertEquals(baseline.session.history, snapshot(work).session.history)
        tap("Saved selections", scroll = true)
        tap("Save current selection", scroll = true)
        val name = "Concave vertex selection"
        enterNameAndSave(name)
        rule.waitUntil(15_000) { work.document.value.savedSelections.channels.singleOrNull()?.name == name }
        val stored = snapshot(work)
        assertCheckpoint(baseline, stored)
        val channel = stored.document.savedSelections.channels.single()
        assertEquals(baseline.document.layers, stored.document.layers)
        assertEquals(listOf(ProSelectionCombine.REPLACE, ProSelectionCombine.REPLACE),
            channel.selection.operations.map { it.mode })
        assertTrue(channel.selection.operations.first().shape is ProSelectionShape.Rectangle)
        val shape = channel.selection.operations.last().shape as ProSelectionShape.Lasso
        assertEquals(expected.size, shape.points.size)
        expected.zip(shape.points).forEach { (wanted, actual) ->
            assertEquals(wanted.first.toDouble(), actual.x, .025)
            assertEquals(wanted.second.toDouble(), actual.y, .025)
        }

        option("Save project")
        enterNameAndSave(work.project)
        rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.project }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.project))
        assertEquals(stored.document, saved.content.document)
        assertEquals(12, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tap(work.project, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == stored.document && work.session.value.saveTarget.savedRef == saved.project
        }
        waitForCanvas()
        rule.openProTool("Select")
        tap("Combine shapes", scroll = true)
        tap("Saved selections", scroll = true)
        tapChannel(name)
        tap("Recall", scroll = true)
        val recalled = snapshot(work)
        assertEquals(channel, recalled.document.savedSelections.channels.single())
        tap("Apply linked mask", scroll = true)
        rule.waitUntil(15_000) { work.document.value.layers.single().compoundMask != null }
        val applied = snapshot(work)
        assertCheckpoint(recalled, applied)
        val layer = applied.document.layers.single()
        val mask = requireNotNull(layer.compoundMask)
        assertEquals(channel.selection, mask.selection)
        assertEquals(layer.layerId, mask.attachment.layerId)
        assertEquals(layer.nativePlacementId, mask.attachment.placementId)
        assertEquals(work.photo.toString(), layer.uri)

        val pixels = exportPng(work)
        assertEquals(Color.BLUE, pixels[20 * EDGE + 20])
        assertEquals(Color.BLUE, pixels[20 * EDGE + 42])
        assertEquals(Color.BLUE, pixels[42 * EDGE + 20])
        assertEquals(0, Color.alpha(pixels[42 * EDGE + 42]))
        assertEquals(0, Color.alpha(pixels[8 * EDGE + 8]))
        assertEquals(saved, ProStore.loadNamed(work.context, work.project))
        assertArrayEquals(originalBytes, bytes(work.photo))
    }

    @Test fun combinesASavedChannelAsOneEditableOperandWithExactMaskPixelsAndNamedReopen() =
        withWork(useOwnedPngs = true) { work ->
            val originalBytes = bytes(work.photo)
            val size = ProPixelSize(EDGE, EDGE)
            val target = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Selection target").withNewLayerId(), size)
            val sibling = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Other photo", visible = false).withNewLayerId(), size)
            val baseline = ProDocument(listOf(sibling, target), background = ProBackground.TRANSPARENT, canvasSize = size)
            assertTrue(ProStore.save(work.context, work.project, baseline))
            option("Open project…")
            tap(work.project, scroll = true)
            rule.waitUntil(15_000) { work.document.value == baseline }
            waitForCanvas()
            rule.openProTool("Layers")
            rule.onNodeWithTag("pro-layer-1").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            rule.openProTool("Select")

            tap("Combine shapes", scroll = true)
            drawRectangle(.24f, .21f, .83f, .79f)
            tap("Subtract", scroll = true)
            drawRectangle(.42f, .39f, .61f, .61f)
            tap("Saved selections", scroll = true)
            tap("Save current selection", scroll = true)
            enterNameAndSave("Ring channel")
            rule.waitUntil(15_000) {
                work.document.value.savedSelections.channels.singleOrNull()?.name == "Ring channel"
            }
            val saved = snapshot(work)
            val channel = saved.document.savedSelections.channels.single()
            assertEquals(listOf(ProSelectionCombine.REPLACE, ProSelectionCombine.SUBTRACT),
                channel.selection.operations.map { it.mode })
            tap("Back to selection", scroll = true)
            tap("Replace", scroll = true)
            drawRectangle(.10f, .13f, .68f, .71f)

            fun combine(label: String) {
                tap("Saved selections", scroll = true)
                tapChannel("Ring channel")
                tap(label, scroll = true)
            }
            fun expectOverlay(activeOnly: Boolean, channelOnly: Boolean, overlap: Boolean, hole: Boolean) {
                rule.waitUntil(15_000) {
                    val viewport = canvas.fetchSemanticsNode().config[ProViewportSemanticsKey]
                    val image = canvas.captureToImage()
                    val pixels = image.toPixelMap()
                    val edge = minOf(image.width, image.height) * viewport.zoom
                    fun tinted(x: Float, y: Float): Boolean {
                        val column = (image.width / 2f + (x - viewport.x) * edge).toInt()
                        val row = (image.height / 2f + (y - viewport.y) * edge).toInt()
                        return Color.red(pixels[column, row].toArgb()) > 15
                    }
                    tinted(.17f, .30f) == activeOnly && tinted(.75f, .30f) == channelOnly &&
                        tinted(.32f, .30f) == overlap && tinted(.50f, .50f) == hole
                }
            }
            expectOverlay(activeOnly = true, channelOnly = false, overlap = true, hole = true)
            combine("Add to selection")
            expectOverlay(activeOnly = true, channelOnly = true, overlap = true, hole = true)
            tap("Undo selection step", scroll = true)
            expectOverlay(activeOnly = true, channelOnly = false, overlap = true, hole = true)
            combine("Subtract from selection")
            expectOverlay(activeOnly = true, channelOnly = false, overlap = false, hole = true)
            tap("Undo selection step", scroll = true)
            expectOverlay(activeOnly = true, channelOnly = false, overlap = true, hole = true)
            combine("Intersect selection")
            expectOverlay(activeOnly = false, channelOnly = false, overlap = true, hole = false)
            assertEquals(saved.document, snapshot(work).document)
            assertEquals(saved.session.history, snapshot(work).session.history)

            tap("Apply linked mask", scroll = true)
            rule.waitUntil(15_000) { work.document.value.layers[1].compoundMask != null }
            val applied = snapshot(work)
            assertCheckpoint(saved, applied)
            assertEquals(sibling, applied.document.layers[0])
            assertEquals(saved.document.savedSelections, applied.document.savedSelections)
            val layer = applied.document.layers[1]
            val mask = requireNotNull(layer.compoundMask)
            assertEquals(target, layer.copy(compoundMask = null))
            assertEquals(target.layerId, mask.attachment.layerId)
            assertEquals(target.nativePlacementId, mask.attachment.placementId)
            assertEquals(2, mask.selection.operations.size)
            assertEquals(ProSelectionCombine.INTERSECT, mask.selection.operations.last().mode)
            assertEquals(channel.selection, (mask.selection.operations.last().shape as ProSelectionShape.Group).selection)

            val left = mask.selection.operations.first().shape as ProSelectionShape.Rectangle
            val outer = channel.selection.operations.first().shape as ProSelectionShape.Rectangle
            val hole = channel.selection.operations.last().shape as ProSelectionShape.Rectangle
            val pixels = exportPng(work)
            fun inside(rect: ProSelectionShape.Rectangle, u: Double, v: Double) =
                u >= rect.left && u < rect.right && v >= rect.top && v < rect.bottom
            for (y in 0 until EDGE) for (x in 0 until EDGE) {
                var selected = 0
                for (dy in 0..7) for (dx in 0..7) {
                    val u = (x + (dx + .5) / 8) / EDGE
                    val v = (y + (dy + .5) / 8) / EDGE
                    if (inside(left, u, v) && inside(outer, u, v) && !inside(hole, u, v)) selected++
                }
                assertEquals("Grouped intersection alpha at ($x,$y)", (selected * 255 + 32) / 64,
                    Color.alpha(pixels[y * EDGE + x]))
            }

            option("Save project")
            waitText("Editable Pro project saved")
            val reopened = requireNotNull(ProStore.loadNamed(work.context, work.project))
            assertEquals(applied.document, reopened.content.document)
            val wire = ProStore.encode(reopened.content.document)
            assertEquals(85, JSONObject(wire).getInt("version"))
            assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
            assertNull(ProStore.decode(JSONObject(wire).put("version", 84).toString()))
            assertNull(ProStore.decode(JSONObject(ProStore.encode(saved.document)).put("version", 85).toString()))
            val nestedWire = JSONObject(wire)
            val groupedStep = nestedWire.getJSONArray("layers").getJSONObject(1).getJSONObject("compoundMask")
                .getJSONArray("operations").getJSONObject(1)
            val operand = groupedStep.getJSONObject("shape").getJSONArray("operations")
            operand.put(JSONObject(groupedStep.toString()))
            assertNull(ProStore.decode(nestedWire.toString()))
            val groupedChannel = requireNotNull(saved.document.savedSelections.save(
                UUID.randomUUID().toString(), "Clipped ring", mask.selection))
            val channelOnly = saved.document.copy(savedSelections = groupedChannel)
            val channelWire = ProStore.encode(channelOnly)
            assertEquals(85, JSONObject(channelWire).getInt("version"))
            assertEquals(channelOnly, ProStore.decode(channelWire))
            assertNull(ProStore.decode(JSONObject(channelWire).put("version", 84).toString()))

            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            tap(work.project, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == applied.document && work.session.value.saveTarget.savedRef == reopened.project
            }
            waitForCanvas()
            requireNotNull(resolver.openOutputStream(work.output, "wt")).use { it.write(1) }
            assertArrayEquals(pixels, exportPng(work))
            assertArrayEquals(originalBytes, bytes(work.photo))
        }

    @Test fun combinesRefinedSavedChannelsAndReopensTheExactFractionalMask() =
        withWork(useOwnedPngs = true) { work ->
            val original = bytes(work.photo)
            val size = ProPixelSize(EDGE, EDGE)
            val feather = ProAuthoredSelectionRefinement(size, ProAuthoredSelectionStep.FEATHER, 1)
            fun recipe(start: Int, end: Int) = ProCompoundSelection(listOf(
                ProSelectionOperation(ProSelectionCombine.REPLACE,
                    ProSelectionShape.Rectangle(start / 64.0, .125, end / 64.0, .875))
            ), feather)
            val left = recipe(8, 32)
            val right = recipe(32, 56)
            val leftChannel = requireNotNull(ProSavedSelections().save(UUID.randomUUID().toString(), "Soft left", left))
            val channels = requireNotNull(leftChannel.save(UUID.randomUUID().toString(), "Soft right", right))
            val sibling = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Sibling", visible = false).withNewLayerId(), size)
            val target = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Soft target").withNewLayerId(), size)
            val baseline = ProDocument(listOf(sibling, target), background = ProBackground.TRANSPARENT,
                canvasSize = size, savedSelections = channels)
            assertTrue(ProStore.save(work.context, work.project, baseline))

            fun open(expected: ProDocument) {
                val saved = requireNotNull(ProStore.loadNamed(work.context, work.project))
                assertEquals(expected, saved.content.document)
                option("Open project…")
                tap(work.project, scroll = true)
                rule.waitUntil(15_000) {
                    work.document.value == expected && work.session.value.saveTarget.savedRef == saved.project
                }
                waitForCanvas()
                rule.openProTool("Layers")
                rule.onNodeWithTag("pro-layer-1").performScrollTo().assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                rule.openProTool("Select")
            }
            fun selectChannel(name: String) {
                tap("Saved selections", scroll = true)
                tapChannel(name)
            }

            open(baseline)
            val before = snapshot(work)
            selectChannel("Soft left")
            tap("Recall", scroll = true)
            waitText("Saved selection recalled.")
            selectChannel("Soft right")
            tap("Add to selection", scroll = true)
            tap("Undo selection step", scroll = true)
            selectChannel("Soft right")
            tap("Subtract from selection", scroll = true)
            assertEquals(before.document, snapshot(work).document)
            assertEquals(before.session.history, snapshot(work).session.history)

            tap("Saved selections", scroll = true)
            tap("Save current selection", scroll = true)
            enterNameAndSave("Soft difference")
            rule.waitUntil(15_000) { work.document.value.savedSelections.channels.size == 3 }
            val saved = snapshot(work)
            assertCheckpoint(before, saved)
            assertEquals(channels.channels, saved.document.savedSelections.channels.take(2))
            val combined = saved.document.savedSelections.channels.last().selection
            assertEquals(left, combined.undoStep())
            val subtraction = combined.coverageSteps.single() as ProSelectionCoverageCombination
            assertEquals(right, subtraction.operand)
            assertEquals(ProSelectionCombine.SUBTRACT, subtraction.mode)

            option("Save project")
            waitText("Editable Pro project saved")
            val wire = ProStore.encode(saved.document)
            assertEquals(86, JSONObject(wire).getInt("version"))
            assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
            assertNull(ProStore.decode(JSONObject(wire).put("version", 85).toString()))
            assertNull(ProStore.decode(JSONObject(ProStore.encode(baseline)).put("version", 86).toString()))
            val nested = JSONObject(wire)
            val tail = nested.getJSONObject("savedSelections").getJSONArray("channels").getJSONObject(2)
                .getJSONArray("operations").getJSONObject(1)
            tail.getJSONObject("shape").getJSONArray("operations").put(JSONObject(tail.toString()))
            assertNull(ProStore.decode(nested.toString()))

            val groupId = UUID.randomUUID().toString()
            val group = ProLayerNode.Group(groupId, "Soft group",
                listOf(ProLayerNode.Layer(requireNotNull(target.layerId))),
                mask = ProGroupMask(UUID.randomUUID().toString(), groupId, size, selection = combined))
            val groupOnly = baseline.copy(layerTree = ProLayerTree(
                listOf(ProLayerNode.Layer(requireNotNull(sibling.layerId)), group)))
            val groupWire = ProStore.encode(groupOnly)
            assertEquals(86, JSONObject(groupWire).getInt("version"))
            assertEquals(groupOnly, ProStore.decode(groupWire))
            assertNull(ProStore.decode(JSONObject(groupWire).put("version", 85).toString()))

            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            open(saved.document)
            val beforeApply = snapshot(work)
            selectChannel("Soft left")
            tap("Recall", scroll = true)
            selectChannel("Soft difference")
            rule.onNodeWithText("Add to selection", substring = false).assertIsEnabled()
            tap("Recall", scroll = true)
            tap("Apply linked mask", scroll = true)
            rule.waitUntil(15_000) { work.document.value.layers[1].compoundMask?.selection == combined }
            val applied = snapshot(work)
            assertCheckpoint(beforeApply, applied)
            assertEquals(sibling, applied.document.layers[0])
            assertEquals(target, applied.document.layers[1].copy(compoundMask = null))
            assertEquals(saved.document.savedSelections, applied.document.savedSelections)

            val maskOnly = applied.document.copy(savedSelections = channels)
            val maskWire = ProStore.encode(maskOnly)
            assertEquals(86, JSONObject(maskWire).getInt("version"))
            assertEquals(maskOnly, ProStore.decode(maskWire))
            assertNull(ProStore.decode(JSONObject(maskWire).put("version", 85).toString()))
            val pixels = exportPng(work)
            fun feathered(x: Int, y: Int, columns: IntRange): Int {
                var weight = 0
                for (dy in -1..1) for (dx in -1..1) {
                    if (x + dx in columns && y + dy in 8..55) {
                        weight += (2 - kotlin.math.abs(dx)) * (2 - kotlin.math.abs(dy))
                    }
                }
                return (weight * 255 + 8) / 16
            }
            assertEquals(127, Color.alpha(pixels[32 * EDGE + 31]))
            assertEquals(0, Color.alpha(pixels[32 * EDGE + 32]))
            for (y in 0 until EDGE) for (x in 0 until EDGE) {
                val expected = (feathered(x, y, 8..31) - feathered(x, y, 32..55)).coerceAtLeast(0)
                assertEquals("Refined-channel alpha at ($x,$y)", expected, Color.alpha(pixels[y * EDGE + x]))
            }
            assertArrayEquals(original, bytes(work.photo))
        }

    @Test fun reusesAndInvertsCombinedSavedCoverageThroughNamedReopen() =
        withWork(useOwnedPngs = true) { work ->
            val original = bytes(work.photo)
            val size = ProPixelSize(EDGE, EDGE)
            val feather = ProAuthoredSelectionRefinement(size, ProAuthoredSelectionStep.FEATHER, 1)
            fun recipe(start: Int, end: Int) = ProCompoundSelection(listOf(
                ProSelectionOperation(ProSelectionCombine.REPLACE,
                    ProSelectionShape.Rectangle(start / 64.0, .125, end / 64.0, .875))
            ), feather)
            val left = recipe(8, 32)
            val right = recipe(32, 56)
            val difference = requireNotNull(left.combineSaved(right, ProSelectionCombine.SUBTRACT))
            val channels = requireNotNull(requireNotNull(ProSavedSelections().save(
                UUID.randomUUID().toString(), "Soft right", right)).save(
                UUID.randomUUID().toString(), "Soft difference", difference))
            val sibling = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Sibling", visible = false).withNewLayerId(), size)
            val target = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Inverse target").withNewLayerId(), size)
            val baseline = ProDocument(listOf(sibling, target), background = ProBackground.TRANSPARENT,
                canvasSize = size, savedSelections = channels)
            val oldWire = ProStore.encode(baseline)
            assertEquals(86, JSONObject(oldWire).getInt("version"))
            assertEquals(oldWire, ProStore.encode(requireNotNull(ProStore.decode(oldWire))))
            assertTrue(ProStore.save(work.context, work.project, baseline))

            fun open(expected: ProDocument) {
                val named = requireNotNull(ProStore.loadNamed(work.context, work.project))
                assertEquals(expected, named.content.document)
                option("Open project…")
                tap(work.project, scroll = true)
                rule.waitUntil(15_000) {
                    work.document.value == expected && work.session.value.saveTarget.savedRef == named.project
                }
                waitForCanvas()
                rule.openProTool("Layers")
                rule.onNodeWithTag("pro-layer-1").performScrollTo().assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                rule.openProTool("Select")
            }
            fun selectChannel(name: String) {
                tap("Saved selections", scroll = true)
                tapChannel(name)
            }

            open(baseline)
            val before = snapshot(work)
            selectChannel("Soft right")
            tap("Recall", scroll = true)
            selectChannel("Soft difference")
            tap("Add to selection", scroll = true)
            tap("Invert selection", scroll = true)
            tap("Undo selection step", scroll = true)
            tap("Invert selection", scroll = true)
            val draft = snapshot(work)
            assertEquals(before.document, draft.document)
            assertEquals(before.session.history, draft.session.history)
            assertEquals(before.session.contentRevision, draft.session.contentRevision)

            tap("Saved selections", scroll = true)
            tap("Save current selection", scroll = true)
            enterNameAndSave("Combined inverse")
            rule.waitUntil(15_000) { work.document.value.savedSelections.channels.size == 3 }
            val saved = snapshot(work)
            assertCheckpoint(before, saved)
            assertEquals(channels.channels, saved.document.savedSelections.channels.take(2))
            val channel = saved.document.savedSelections.channels.last()
            val result = channel.selection
            assertEquals(right.operations, result.operations)
            assertEquals(right.refinement, result.refinement)
            val addition = result.coverageSteps.first() as ProSelectionCoverageCombination
            assertEquals(ProSelectionCombine.ADD, addition.mode)
            assertEquals(difference, addition.operand)
            assertEquals(ProSelectionCoverageStep.Invert, result.coverageSteps.last())
            assertEquals(2, result.coverageDepth)

            fun assertExtended(document: ProDocument): String {
                val wire = ProStore.encode(document)
                assertEquals(87, JSONObject(wire).getInt("version"))
                assertEquals(document, ProStore.decode(wire))
                assertNull(ProStore.decode(JSONObject(wire).put("version", 86).toString()))
                return wire
            }
            fun documentWith(recipe: ProCompoundSelection) = saved.document.copy(savedSelections =
                requireNotNull(saved.document.savedSelections.replace(channel.id, recipe)))
            val wire = assertExtended(saved.document)
            assertExtended(documentWith(result.undoStep()))
            assertExtended(documentWith(requireNotNull(difference.invertStep())))
            assertNull(ProStore.decode(JSONObject(oldWire).put("version", 87).toString()))
            val excessiveDepth = JSONObject(wire)
            val outer = excessiveDepth.getJSONObject("savedSelections").getJSONArray("channels").getJSONObject(2)
                .getJSONArray("operations").getJSONObject(1).getJSONObject("shape").getJSONArray("operations")
            val inner = outer.getJSONObject(1)
            inner.getJSONObject("shape").getJSONArray("operations").put(JSONObject(inner.toString()))
            assertNull(ProStore.decode(excessiveDepth.toString()))

            option("Save project")
            waitText("Editable Pro project saved")
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            open(saved.document)
            val beforeApply = snapshot(work)
            selectChannel("Soft right")
            tap("Recall", scroll = true)
            selectChannel("Combined inverse")
            waitText("This channel is too deeply combined to use here. Recall it to edit or apply it.")
            rule.onNodeWithText("Add to selection", substring = false).assertDoesNotExist()
            tap("Recall", scroll = true)
            tap("Apply linked mask", scroll = true)
            rule.waitUntil(15_000) { work.document.value.layers[1].compoundMask?.selection == result }
            val applied = snapshot(work)
            assertCheckpoint(beforeApply, applied)
            assertEquals(sibling, applied.document.layers[0])
            assertEquals(target, applied.document.layers[1].copy(compoundMask = null))
            assertEquals(saved.document.savedSelections, applied.document.savedSelections)
            assertExtended(applied.document.copy(savedSelections = channels))

            val groupId = UUID.randomUUID().toString()
            val group = ProLayerNode.Group(groupId, "Inverse group",
                listOf(ProLayerNode.Layer(requireNotNull(target.layerId))),
                mask = ProGroupMask(UUID.randomUUID().toString(), groupId, size, selection = result))
            assertExtended(baseline.copy(layerTree = ProLayerTree(
                listOf(ProLayerNode.Layer(requireNotNull(sibling.layerId)), group))))

            val pixels = exportPng(work)
            fun feathered(x: Int, y: Int, columns: IntRange): Int {
                var weight = 0
                for (dy in -1..1) for (dx in -1..1) {
                    if (x + dx in columns && y + dy in 8..55) {
                        weight += (2 - kotlin.math.abs(dx)) * (2 - kotlin.math.abs(dy))
                    }
                }
                return (weight * 255 + 8) / 16
            }
            assertEquals(128, Color.alpha(pixels[32 * EDGE + 31]))
            assertEquals(64, Color.alpha(pixels[32 * EDGE + 32]))
            for (y in 0 until EDGE) for (x in 0 until EDGE) {
                val a = feathered(x, y, 8..31)
                val b = feathered(x, y, 32..55)
                val expected = 255 - maxOf(b, (a - b).coerceAtLeast(0))
                assertEquals("Reused inverted alpha at ($x,$y)", expected, Color.alpha(pixels[y * EDGE + x]))
            }
            assertArrayEquals(original, bytes(work.photo))
        }

    @Test fun feathersSavedChannelCombinationAndReopensTheEditableExactMask() =
        withWork(useOwnedPngs = true) { work ->
            val original = bytes(work.photo)
            val size = ProPixelSize(EDGE, EDGE)
            val radiusOne = ProAuthoredSelectionRefinement(size, ProAuthoredSelectionStep.FEATHER, 1)
            fun recipe(start: Int, end: Int) = ProCompoundSelection(listOf(
                ProSelectionOperation(ProSelectionCombine.REPLACE,
                    ProSelectionShape.Rectangle(start / 64.0, .125, end / 64.0, .875))
            ), radiusOne)
            val left = recipe(8, 32)
            val right = recipe(32, 56)
            val leftChannel = requireNotNull(ProSavedSelections().save(UUID.randomUUID().toString(), "Soft left", left))
            val channels = requireNotNull(leftChannel.save(UUID.randomUUID().toString(), "Soft right", right))
            val sibling = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Sibling", visible = false).withNewLayerId(), size)
            val target = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Refinement target").withNewLayerId(), size)
            val baseline = ProDocument(listOf(sibling, target), background = ProBackground.TRANSPARENT,
                canvasSize = size, savedSelections = channels)
            val previousWire = ProStore.encode(baseline)
            assertEquals(previousWire, ProStore.encode(requireNotNull(ProStore.decode(previousWire))))
            assertTrue(ProStore.save(work.context, work.project, baseline))

            fun open(expected: ProDocument) {
                val named = requireNotNull(ProStore.loadNamed(work.context, work.project))
                assertEquals(expected, named.content.document)
                option("Open project…")
                tap(work.project, scroll = true)
                rule.waitUntil(15_000) {
                    work.document.value == expected && work.session.value.saveTarget.savedRef == named.project
                }
                waitForCanvas()
                rule.openProTool("Layers")
                rule.onNodeWithTag("pro-layer-1").performScrollTo().assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                rule.openProTool("Select")
            }
            fun selectChannel(name: String) {
                tap("Saved selections", scroll = true)
                tapChannel(name)
            }
            fun control(id: String) = rule.onNodeWithTag("pro-selection-refinement-$id")
            fun press(id: String) = control(id).performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            fun radius(px: Int) {
                control("radius").performScrollTo().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(px.toFloat())) }
                waitText("Radius $px px on the 64 × 64 artboard")
            }
            fun preview() {
                press("preview")
                rule.waitUntil(15_000) {
                    rule.onAllNodes(hasTestTag("pro-selection-refinement-apply") and isEnabled())
                        .fetchSemanticsNodes().isNotEmpty()
                }
            }
            fun applyFeather() {
                press("open")
                control("feather").assertIsSelected()
                control("grow").assertIsEnabled()
                control("shrink").assertIsEnabled()
                radius(1)
                preview()
                press("apply")
                waitText("Selection refined.")
            }

            open(baseline)
            val before = snapshot(work)
            selectChannel("Soft left")
            tap("Recall", scroll = true)
            selectChannel("Soft right")
            tap("Subtract from selection", scroll = true)
            applyFeather()
            tap("Undo selection step", scroll = true)
            press("open")
            waitText("Radius 4 px on the 64 × 64 artboard")
            tap("Back to selection", scroll = true)
            applyFeather()
            val draft = snapshot(work)
            assertEquals(before.document, draft.document)
            assertEquals(before.session.history, draft.session.history)
            assertEquals(before.session.contentRevision, draft.session.contentRevision)

            tap("Saved selections", scroll = true)
            tap("Save current selection", scroll = true)
            enterNameAndSave("Feathered difference")
            rule.waitUntil(15_000) { work.document.value.savedSelections.channels.size == 3 }
            val saved = snapshot(work)
            assertCheckpoint(before, saved)
            assertEquals(channels.channels, saved.document.savedSelections.channels.take(2))
            val combined = requireNotNull(left.combineSaved(right, ProSelectionCombine.SUBTRACT))
            val feathered = saved.document.savedSelections.channels.last().selection
            assertEquals(combined, feathered.undoStep())
            assertEquals(radiusOne, feathered.terminalCoverageRefinement)

            fun assertCurrentWire(document: ProDocument): String {
                val wire = ProStore.encode(document)
                assertEquals(88, JSONObject(wire).getInt("version"))
                assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
                assertNull(ProStore.decode(JSONObject(wire).put("version", 87).toString()))
                return wire
            }
            val wire = assertCurrentWire(saved.document)
            assertNull(ProStore.decode(JSONObject(previousWire).put("version", 88).toString()))
            val malformed = JSONObject(wire)
            malformed.getJSONObject("savedSelections").getJSONArray("channels").getJSONObject(2)
                .getJSONArray("operations").getJSONObject(2).getJSONObject("refinement").put("step", "GROW")
            assertNull(ProStore.decode(malformed.toString()))
            val groupId = UUID.randomUUID().toString()
            val group = ProLayerNode.Group(groupId, "Refined group",
                listOf(ProLayerNode.Layer(requireNotNull(target.layerId))),
                mask = ProGroupMask(UUID.randomUUID().toString(), groupId, size, selection = feathered))
            assertCurrentWire(baseline.copy(layerTree = ProLayerTree(
                listOf(ProLayerNode.Layer(requireNotNull(sibling.layerId)), group))))

            option("Save project")
            waitText("Editable Pro project saved")
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            open(saved.document)
            val beforeApply = snapshot(work)
            selectChannel("Feathered difference")
            tap("Recall", scroll = true)
            press("open")
            waitText("Radius 1 px on the 64 × 64 artboard")
            radius(2)
            preview()
            press("revert")
            control("apply").assertIsNotEnabled()
            tap("Back to selection", scroll = true)
            tap("Apply linked mask", scroll = true)
            rule.waitUntil(15_000) { work.document.value.layers[1].compoundMask?.selection == feathered }
            val applied = snapshot(work)
            assertCheckpoint(beforeApply, applied)
            assertEquals(sibling, applied.document.layers[0])
            assertEquals(target, applied.document.layers[1].copy(compoundMask = null))
            assertEquals(saved.document.savedSelections, applied.document.savedSelections)
            assertCurrentWire(applied.document.copy(savedSelections = channels))

            val pixels = exportPng(work)
            fun tent(x: Int, y: Int, alpha: (Int, Int) -> Int): Int {
                if (x !in 0 until EDGE || y !in 0 until EDGE) return 0
                var sum = 0
                for (dy in -1..1) for (dx in -1..1) {
                    sum += (2 - kotlin.math.abs(dx)) * (2 - kotlin.math.abs(dy)) * alpha(x + dx, y + dy)
                }
                return (sum + 8) / 16
            }
            fun difference(x: Int, y: Int): Int {
                val a = tent(x, y) { px, py -> if (px in 8..31 && py in 8..55) 255 else 0 }
                val b = tent(x, y) { px, py -> if (px in 32..55 && py in 8..55) 255 else 0 }
                return (a - b).coerceAtLeast(0)
            }
            assertEquals(0, difference(32, 32))
            assertEquals(32, Color.alpha(pixels[32 * EDGE + 32]))
            for (y in 0 until EDGE) for (x in 0 until EDGE) {
                assertEquals("Feathered combination alpha at ($x,$y)", tent(x, y, ::difference),
                    Color.alpha(pixels[y * EDGE + x]))
            }
            assertArrayEquals(original, bytes(work.photo))
        }

    @Test fun growsAndShrinksComposedSavedChannelsThroughNamedReopen() =
        withWork(useOwnedPngs = true) { work ->
            val original = bytes(work.photo)
            val size = ProPixelSize(EDGE, EDGE)
            val feather = ProAuthoredSelectionRefinement(size, ProAuthoredSelectionStep.FEATHER, 1)
            fun recipe(start: Int, end: Int) = ProCompoundSelection(listOf(
                ProSelectionOperation(ProSelectionCombine.REPLACE,
                    ProSelectionShape.Rectangle(start / 64.0, .125, end / 64.0, .875))
            ), feather)
            val left = recipe(8, 32)
            val right = recipe(32, 56)
            val first = requireNotNull(ProSavedSelections().save(UUID.randomUUID().toString(), "Soft left", left))
            val channels = requireNotNull(first.save(UUID.randomUUID().toString(), "Soft right", right))
            val sibling = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Sibling", visible = false).withNewLayerId(), size)
            val target = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Grow and Shrink target").withNewLayerId(), size)
            val baseline = ProDocument(listOf(sibling, target), background = ProBackground.TRANSPARENT,
                canvasSize = size, savedSelections = channels)
            val combined = requireNotNull(left.combineSaved(right, ProSelectionCombine.SUBTRACT))
            val oldRecipe = requireNotNull(combined.refineCoverage(feather))
            val oldProject = baseline.copy(savedSelections = requireNotNull(
                channels.save(UUID.randomUUID().toString(), "Earlier feather", oldRecipe)))
            val oldWire = ProStore.encode(oldProject)
            assertEquals(88, JSONObject(oldWire).getInt("version"))
            assertEquals(oldWire, ProStore.encode(requireNotNull(ProStore.decode(oldWire))))
            assertNull(ProStore.decode(JSONObject(oldWire).put("version", 89).toString()))
            assertTrue(ProStore.save(work.context, work.project, baseline))

            fun open(expected: ProDocument) {
                val named = requireNotNull(ProStore.loadNamed(work.context, work.project))
                assertEquals(expected, named.content.document)
                option("Open project…")
                tap(work.project, scroll = true)
                rule.waitUntil(15_000) {
                    work.document.value == expected && work.session.value.saveTarget.savedRef == named.project
                }
                waitForCanvas()
                rule.openProTool("Layers")
                rule.onNodeWithTag("pro-layer-1").performScrollTo().assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                rule.openProTool("Select")
            }
            fun selectChannel(name: String) {
                tap("Saved selections", scroll = true)
                tapChannel(name)
            }
            fun control(id: String) = rule.onNodeWithTag("pro-selection-refinement-$id")
            fun press(id: String) = control(id).performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            fun author(kind: ProAuthoredSelectionStep, name: String): ProCompoundSelection {
                val before = snapshot(work)
                selectChannel("Soft left")
                tap("Recall", scroll = true)
                selectChannel("Soft right")
                tap("Subtract from selection", scroll = true)
                press("open")
                press(kind.name.lowercase())
                control(kind.name.lowercase()).assertIsSelected()
                control("radius").performScrollTo().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(1f)) }
                waitText("Radius 1 px on the 64 × 64 artboard")
                press("preview")
                rule.waitUntil(15_000) {
                    rule.onAllNodes(hasTestTag("pro-selection-refinement-apply") and isEnabled())
                        .fetchSemanticsNodes().isNotEmpty()
                }
                press("apply")
                waitText("Selection refined.")
                val draft = snapshot(work)
                assertEquals(before.document, draft.document)
                assertEquals(before.session.history, draft.session.history)
                tap("Saved selections", scroll = true)
                tap("Save current selection", scroll = true)
                enterNameAndSave(name)
                rule.waitUntil(15_000) { work.document.value.savedSelections.channels.any { it.name == name } }
                val saved = snapshot(work)
                assertCheckpoint(before, saved)
                val selection = saved.document.savedSelections.channels.last().selection
                assertEquals(feather.copy(step = kind), selection.terminalCoverageRefinement)
                assertEquals(combined, selection.undoStep())
                tap("Back to selection", scroll = true)
                return selection
            }

            open(baseline)
            val grown = author(ProAuthoredSelectionStep.GROW, "Grown difference")
            val shrunk = author(ProAuthoredSelectionStep.SHRINK, "Shrunk difference")
            val saved = snapshot(work)
            assertEquals(channels.channels, saved.document.savedSelections.channels.take(2))
            fun assertCurrentWire(document: ProDocument): String {
                val wire = ProStore.encode(document)
                assertEquals(89, JSONObject(wire).getInt("version"))
                assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
                assertNull(ProStore.decode(JSONObject(wire).put("version", 88).toString()))
                return wire
            }
            val wire = assertCurrentWire(saved.document)
            val wrongMarker = JSONObject(wire)
            wrongMarker.getJSONObject("savedSelections").getJSONArray("channels").getJSONObject(2)
                .getJSONArray("operations").getJSONObject(2).put("mode", "FEATHER_COVERAGE")
            assertNull(ProStore.decode(wrongMarker.toString()))
            val groupId = UUID.randomUUID().toString()
            val group = ProLayerNode.Group(groupId, "Refined group",
                listOf(ProLayerNode.Layer(requireNotNull(target.layerId))),
                mask = ProGroupMask(UUID.randomUUID().toString(), groupId, size, selection = shrunk))
            assertCurrentWire(baseline.copy(layerTree = ProLayerTree(
                listOf(ProLayerNode.Layer(requireNotNull(sibling.layerId)), group))))

            option("Save project")
            waitText("Editable Pro project saved")
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            open(saved.document)

            fun exportChannel(name: String, selection: ProCompoundSelection, chooseFormat: Boolean): IntArray {
                val before = snapshot(work)
                selectChannel(name)
                tap("Recall", scroll = true)
                press("open")
                val step = requireNotNull(selection.terminalCoverageRefinement).step
                control(step.name.lowercase()).assertIsSelected()
                waitText("Radius 1 px on the 64 × 64 artboard")
                tap("Back to selection", scroll = true)
                tap("Apply linked mask", scroll = true)
                rule.waitUntil(15_000) { work.document.value.layers[1].compoundMask?.selection == selection }
                val result = snapshot(work)
                assertCheckpoint(before, result)
                assertEquals(sibling, result.document.layers[0])
                assertEquals(target, result.document.layers[1].copy(compoundMask = null))
                assertEquals(saved.document.savedSelections, result.document.savedSelections)
                assertCurrentWire(result.document.copy(savedSelections = channels))
                requireNotNull(resolver.openOutputStream(work.output, "wt")).use { it.write(1) }
                return exportPng(work, chooseFormat)
            }
            val growPng = exportChannel("Grown difference", grown, chooseFormat = true)
            rule.openProTool("Select")
            val shrinkPng = exportChannel("Shrunk difference", shrunk, chooseFormat = false)
            fun initial(x: Int, y: Int, columns: IntRange): Int {
                if (x !in 0 until EDGE || y !in 0 until EDGE) return 0
                var weight = 0
                for (dy in -1..1) for (dx in -1..1) {
                    if (x + dx in columns && y + dy in 8..55) {
                        weight += (2 - kotlin.math.abs(dx)) * (2 - kotlin.math.abs(dy))
                    }
                }
                return (weight * 255 + 8) / 16
            }
            fun difference(x: Int, y: Int): Int =
                (initial(x, y, 8..31) - initial(x, y, 32..55)).coerceAtLeast(0)
            assertEquals(127, Color.alpha(growPng[32 * EDGE + 32]))
            assertEquals(127, Color.alpha(shrinkPng[32 * EDGE + 30]))
            for (y in 0 until EDGE) for (x in 0 until EDGE) {
                val cross = listOf(difference(x, y), difference(x - 1, y), difference(x + 1, y),
                    difference(x, y - 1), difference(x, y + 1))
                val index = y * EDGE + x
                assertEquals("Grown composition alpha at ($x,$y)", cross.max(), Color.alpha(growPng[index]))
                assertEquals("Shrunk composition alpha at ($x,$y)", cross.min(), Color.alpha(shrinkPng[index]))
            }
            assertArrayEquals(original, bytes(work.photo))
        }

    @Test fun drawsOrderedRectanglesOnCombinedSavedCoverageAndReopensExactMask() =
        verifyComposedShapes(ComposedGeometry.RECTANGLES)

    @Test fun drawsEllipseAndFreehandOnCombinedSavedCoverageAndReopensExactMask() =
        verifyComposedShapes(ComposedGeometry.ELLIPSE_AND_FREEHAND)

    @Test fun drawsOrderedConcavePolygonsOnCombinedSavedCoverageAndReopensExactMask() =
        verifyComposedShapes(ComposedGeometry.POLYGONS)

    private enum class ComposedGeometry { RECTANGLES, ELLIPSE_AND_FREEHAND, POLYGONS }

    private fun verifyComposedShapes(geometry: ComposedGeometry) =
        withWork(useOwnedPngs = true) { work ->
            val original = bytes(work.photo)
            val size = ProPixelSize(EDGE, EDGE)
            val feather = ProAuthoredSelectionRefinement(size, ProAuthoredSelectionStep.FEATHER, 1)
            fun recipe(start: Int, end: Int) = ProCompoundSelection(listOf(
                ProSelectionOperation(ProSelectionCombine.REPLACE,
                    ProSelectionShape.Rectangle(start / 64.0, .125, end / 64.0, .875))
            ), feather)
            val left = recipe(8, 32)
            val right = recipe(32, 56)
            val first = requireNotNull(ProSavedSelections().save(UUID.randomUUID().toString(), "Soft left", left))
            val channels = requireNotNull(first.save(UUID.randomUUID().toString(), "Soft right", right))
            val sibling = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Sibling", visible = false).withNewLayerId(), size)
            val target = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Rectangle target").withNewLayerId(), size)
            val baseline = ProDocument(listOf(sibling, target), background = ProBackground.TRANSPARENT,
                canvasSize = size, savedSelections = channels)
            assertTrue(ProStore.save(work.context, work.project, baseline))

            fun open(expected: ProDocument) {
                val named = requireNotNull(ProStore.loadNamed(work.context, work.project))
                assertEquals(expected, named.content.document)
                option("Open project…")
                tap(work.project, scroll = true)
                rule.waitUntil(15_000) {
                    work.document.value == expected && work.session.value.saveTarget.savedRef == named.project
                }
                waitForCanvas()
                rule.openProTool("Layers")
                rule.onNodeWithTag("pro-layer-1").performScrollTo().assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                rule.openProTool("Select")
            }
            fun selectChannel(name: String) {
                tap("Saved selections", scroll = true)
                tapChannel(name)
            }

            fun tapSelectionAction(label: String) {
                val action = hasText(label, substring = false)
                // Reveal the action row vertically before scrolling to its chip horizontally.
                rule.onNode(hasScrollAction() and hasAnyDescendant(action) and
                    hasAnyAncestor(hasTestTag("pro-active-deck"))).performScrollTo()
                tap(label, scroll = true)
            }

            open(baseline)
            val before = snapshot(work)
            selectChannel("Soft left")
            tap("Recall", scroll = true)
            selectChannel("Soft right")
            tap("Subtract from selection", scroll = true)
            val freehandPath = listOf(.39f to .42f, .55f to .42f, .55f to .58f,
                .47f to .58f, .47f to .49f, .39f to .49f)
            val polygonPaths = listOf(
                listOf(.43f to .22f, .80f to .22f, .80f to .50f,
                    .64f to .50f, .64f to .75f, .43f to .75f),
                freehandPath,
                listOf(.10f to .10f, .86f to .10f, .86f to .37f,
                    .74f to .37f, .74f to .86f, .10f to .86f)
            )
            if (geometry == ComposedGeometry.POLYGONS) {
                listOf("Add", "Subtract", "Intersect").zip(polygonPaths).forEach { (mode, points) ->
                    tap(mode, scroll = true)
                    drawPolygon(points)
                }
            } else {
                val usesFreehand = geometry == ComposedGeometry.ELLIPSE_AND_FREEHAND
                if (usesFreehand) tap("Ellipse", scroll = true)
                tap("Add", scroll = true)
                drawRectangle(.43f, .22f, .80f, .75f)
                tap("Subtract", scroll = true)
                if (usesFreehand) {
                    tap("Freehand", scroll = true)
                    canvas.performTouchInput {
                        val edge = minOf(width, height).toFloat()
                        val points = freehandPath.map { (x, y) -> center + Offset((x - .5f) * edge, (y - .5f) * edge) }
                        down(0, points.first())
                        points.drop(1).forEach { point ->
                            updatePointerTo(0, point)
                            move()
                        }
                        up(0)
                    }
                    tap("Rectangle", scroll = true)
                } else drawRectangle(.39f, .42f, .55f, .58f)
                tap("Intersect", scroll = true)
                drawRectangle(.65f, .65f, .69f, .69f)
                tapSelectionAction("Undo selection step")
                drawRectangle(.10f, .10f, .86f, .86f)
            }
            val draft = snapshot(work)
            assertEquals(before.document, draft.document)
            assertEquals(before.session.history, draft.session.history)
            assertEquals(before.session.contentRevision, draft.session.contentRevision)

            tap("Saved selections", scroll = true)
            tap("Save current selection", scroll = true)
            val channelName = if (geometry == ComposedGeometry.POLYGONS) "Polygon edits" else "Rectangle edits"
            enterNameAndSave(channelName)
            rule.waitUntil(15_000) { work.document.value.savedSelections.channels.size == 3 }
            val saved = snapshot(work)
            assertCheckpoint(before, saved)
            assertEquals(channels.channels, saved.document.savedSelections.channels.take(2))
            val recorded = saved.document.savedSelections.channels.last()
            val steps = recorded.selection.coverageSteps.map { it as ProSelectionCoverageCombination }
            assertEquals(listOf(ProSelectionCombine.SUBTRACT, ProSelectionCombine.ADD, ProSelectionCombine.SUBTRACT,
                ProSelectionCombine.INTERSECT), steps.map { it.mode })
            assertEquals(left.operations, recorded.selection.operations)
            assertEquals(feather, recorded.selection.refinement)
            assertEquals(right, steps.first().operand)
            val shapes = steps.drop(1).map {
                assertNull(it.operand.refinement)
                assertTrue(it.operand.coverageSteps.isEmpty())
                val operation = it.operand.operations.single()
                assertEquals(ProSelectionCombine.REPLACE, operation.mode)
                operation.shape
            }
            fun assertBounds(actual: List<Double>, expected: List<Double>) {
                for ((observed, wanted) in actual.zip(expected)) assertEquals(wanted, observed, .03)
            }
            fun assertRectangle(shape: ProSelectionShape, bounds: List<Double>) {
                val rectangle = shape as ProSelectionShape.Rectangle
                assertBounds(listOf(rectangle.left, rectangle.top, rectangle.right, rectangle.bottom), bounds)
            }
            when (geometry) {
                ComposedGeometry.RECTANGLES -> {
                    assertRectangle(shapes[0], listOf(.43, .22, .80, .75))
                    assertRectangle(shapes[1], listOf(.39, .42, .55, .58))
                    assertRectangle(shapes[2], listOf(.10, .10, .86, .86))
                }
                ComposedGeometry.ELLIPSE_AND_FREEHAND -> {
                    val ellipse = shapes[0] as ProSelectionShape.Ellipse
                    assertBounds(listOf(ellipse.left, ellipse.top, ellipse.right, ellipse.bottom), listOf(.43, .22, .80, .75))
                    val lasso = shapes[1] as ProSelectionShape.Lasso
                    assertTrue(lasso.points.size in freehandPath.size..ProCompoundSelection.MAX_LASSO_POINTS)
                    for ((x, y) in freehandPath) {
                        assertTrue("Freehand vertex near ($x,$y)", lasso.points.any {
                            kotlin.math.abs(it.x - x) < .03 && kotlin.math.abs(it.y - y) < .03
                        })
                    }
                    assertRectangle(shapes[2], listOf(.10, .10, .86, .86))
                }
                ComposedGeometry.POLYGONS -> {
                    shapes.zip(polygonPaths).forEach { (shape, expected) ->
                        val points = (shape as ProSelectionShape.Lasso).points
                        assertEquals(expected.size, points.size)
                        expected.zip(points).forEach { (wanted, actual) ->
                            assertEquals(wanted.first.toDouble(), actual.x, .025)
                            assertEquals(wanted.second.toDouble(), actual.y, .025)
                        }
                    }
                }
            }
            val wire = ProStore.encode(saved.document)
            assertEquals(86, JSONObject(wire).getInt("version"))
            assertEquals(saved.document, ProStore.decode(wire))
            option("Save project")
            waitText("Editable Pro project saved")

            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            open(saved.document)
            val reopened = snapshot(work)
            selectChannel(recorded.name)
            tap("Recall", scroll = true)
            tapSelectionAction("Apply linked mask")
            rule.waitUntil(15_000) { work.document.value.layers[1].compoundMask?.selection == recorded.selection }
            val masked = snapshot(work)
            assertCheckpoint(reopened, masked)
            assertEquals(sibling, masked.document.layers[0])
            assertEquals(target, masked.document.layers[1].copy(compoundMask = null))
            assertEquals(saved.document.savedSelections, masked.document.savedSelections)

            val png = exportPng(work)
            fun initialAlpha(x: Int, y: Int, columns: IntRange): Int {
                var weight = 0
                for (dy in -1..1) for (dx in -1..1) {
                    if (x + dx in columns && y + dy in 8..55) {
                        weight += (2 - kotlin.math.abs(dx)) * (2 - kotlin.math.abs(dy))
                    }
                }
                return (weight * 255 + 8) / 16
            }
            fun shapeAlpha(shape: ProSelectionShape, x: Int, y: Int): Int {
                var count = 0
                for (row in 0..7) for (column in 0..7) {
                    val u = (x + (2 * column + 1) / 16.0) / EDGE
                    val v = (y + (2 * row + 1) / 16.0) / EDGE
                    val inside = when (shape) {
                        is ProSelectionShape.Rectangle ->
                            u >= shape.left && u < shape.right && v >= shape.top && v < shape.bottom
                        is ProSelectionShape.Ellipse -> {
                            val dx = (2 * u - shape.left - shape.right) / (shape.right - shape.left)
                            val dy = (2 * v - shape.top - shape.bottom) / (shape.bottom - shape.top)
                            val distance = dx * dx + dy * dy
                            distance < 1.0 || (distance == 1.0 && dx < 0.0)
                        }
                        is ProSelectionShape.Lasso -> {
                            // The fixture is a simple concave polygon, so an odd ray crossing means inside.
                            var crossings = 0
                            for (i in shape.points.indices) {
                                val a = shape.points[i]
                                val b = shape.points[(i + 1) % shape.points.size]
                                if ((a.y > v) != (b.y > v) &&
                                    u < a.x + (v - a.y) * (b.x - a.x) / (b.y - a.y)) crossings++
                            }
                            crossings % 2 == 1
                        }
                        is ProSelectionShape.Group -> error("Unexpected grouped manual operand")
                    }
                    if (inside) count++
                }
                return (count * 255 + 32) / 64
            }
            for (y in 0 until EDGE) for (x in 0 until EDGE) {
                val composed = (initialAlpha(x, y, 8..31) - initialAlpha(x, y, 32..55)).coerceAtLeast(0)
                val added = maxOf(composed, shapeAlpha(shapes[0], x, y))
                val subtracted = (added - shapeAlpha(shapes[1], x, y)).coerceAtLeast(0)
                val expected = minOf(subtracted, shapeAlpha(shapes[2], x, y))
                assertEquals("Ordered manual coverage at ($x,$y)", expected, Color.alpha(png[y * EDGE + x]))
            }
            assertEquals(127, Color.alpha(png[11 * EDGE + 31]))
            assertEquals(255, Color.alpha(png[20 * EDGE + 44]))
            assertEquals(0, Color.alpha(png[32 * EDGE + 31]))
            if (geometry == ComposedGeometry.POLYGONS) {
                assertEquals("Concave Add notch stays clear", 0, Color.alpha(png[42 * EDGE + 44]))
                assertEquals("Concave Subtract notch stays filled", 255, Color.alpha(png[35 * EDGE + 28]))
                assertEquals("Concave Intersect clips the added arm", 0, Color.alpha(png[29 * EDGE + 50]))
            }
            assertArrayEquals(original, bytes(work.photo))
        }

    @Test fun inspectsTransformedLinkedMaskWithoutChangingNamedOutput() =
        withWork(useOwnedPngs = true) { work ->
            val size = ProPixelSize(EDGE, EDGE)
            val original = bytes(work.photo)
            val selection = ProCompoundSelection(listOf(
                ProSelectionOperation(ProSelectionCombine.REPLACE,
                    ProSelectionShape.Rectangle(.25, .25, .50, .75))
            ), ProAuthoredSelectionRefinement(size, ProAuthoredSelectionStep.FEATHER, 1))
            val sibling = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Hidden sibling", visible = false).withNewLayerId(), size)
            val photo = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Linked target").withNewLayerId(), size)
            val mask = requireNotNull(ProCompoundMask.attach(selection, photo, EDGE, EDGE))
            val moved = photo.copy(x = .625f, compoundMask = mask)
            val document = ProDocument(listOf(sibling, moved), background = ProBackground.BLACK, canvasSize = size)
            assertTrue(ProStore.save(work.context, work.project, document))

            fun selectLayer(index: Int) {
                rule.openProTool("Layers")
                rule.onNodeWithTag("pro-layer-$index").performScrollTo().assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
            }
            fun open() {
                val named = requireNotNull(ProStore.loadNamed(work.context, work.project))
                assertEquals(document, named.content.document)
                option("Open project…")
                tap(work.project, scroll = true)
                rule.waitUntil(15_000) {
                    work.document.value == document && work.session.value.saveTarget.savedRef == named.project
                }
                waitForCanvas()
                selectLayer(1)
                rule.openProTool("Mask")
            }
            fun view(mode: String) {
                val control = hasTestTag("pro-mask-view-$mode")
                rule.onNode(hasScrollAction() and hasAnyDescendant(control) and
                    hasAnyAncestor(hasTestTag("pro-active-deck"))).performScrollTo()
                rule.onNode(control).performScrollTo().assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
            }
            fun awaitSamples(columns: List<Int>, matches: (List<Int>) -> Boolean) {
                rule.waitUntil(15_000) {
                    val viewport = canvas.fetchSemanticsNode().config[ProViewportSemanticsKey]
                    val image = canvas.captureToImage()
                    val pixels = image.toPixelMap()
                    val edge = minOf(image.width, image.height) * viewport.zoom
                    val y = (image.height / 2f + ((32.5f / EDGE) - viewport.y) * edge).toInt()
                    matches(columns.map { x ->
                        val column = (image.width / 2f + (((x + .5f) / EDGE) - viewport.x) * edge).toInt()
                        pixels[column, y].toArgb()
                    })
                }
            }
            fun gray(color: Int, expected: Int) =
                listOf(Color.red(color), Color.green(color), Color.blue(color)).all {
                    kotlin.math.abs(it - expected) <= 12
                }

            open()
            val before = snapshot(work)
            val ordinary = exportPng(work)
            assertEquals(Color.BLUE, ordinary[32 * EDGE + 31])
            assertEquals(Color.rgb(0, 0, 191), ordinary[32 * EDGE + 39])
            assertEquals(Color.BLACK, ordinary[32 * EDGE + 43])

            view("mask_only")
            rule.onNodeWithTag("pro-mask-view-mask_only").assertIsSelected()
            // At the shifted right edge, Feather's native [1, 2, 1] weights give 191 then 64.
            awaitSamples(listOf(20, 31, 39, 40, 43)) { pixels ->
                pixels.zip(listOf(0, 255, 191, 64, 0)).all { (color, expected) -> gray(color, expected) }
            }
            view("overlay")
            rule.onNodeWithTag("pro-mask-view-overlay").assertIsSelected()
            awaitSamples(listOf(31, 43)) { (keep, hidden) ->
                keep == Color.BLUE &&
                    kotlin.math.abs(Color.red(hidden) - 138) <= 2 &&
                    kotlin.math.abs(Color.green(hidden) - 31) <= 2 &&
                    kotlin.math.abs(Color.blue(hidden) - 34) <= 2
            }
            assertEquals(before.document, snapshot(work).document)
            assertEquals(before.session.history, snapshot(work).session.history)
            assertEquals(before.session.contentRevision, snapshot(work).session.contentRevision)
            requireNotNull(resolver.openOutputStream(work.output, "wt")).use { it.write(1) }
            assertArrayEquals(ordinary, exportPng(work, chooseFormat = false))
            view("composite")
            awaitSamples(listOf(31, 43)) { (keep, hidden) -> keep == Color.BLUE && hidden == Color.BLACK }
            view("overlay")
            awaitSamples(listOf(43)) { Color.red(it.single()) > 100 }

            selectLayer(0)
            rule.openProTool("Mask")
            rule.onNodeWithTag("pro-compound-mask-remove").assertDoesNotExist()
            selectLayer(1)
            rule.openProTool("Mask")
            rule.onNodeWithTag("pro-mask-view-composite").assertIsSelected()
            awaitSamples(listOf(31, 43)) { (keep, hidden) -> keep == Color.BLUE && hidden == Color.BLACK }
            val remove = rule.onNodeWithTag("pro-compound-mask-remove")
            remove.performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.document.value.layers[1].compoundMask == null }
            rule.onNodeWithContentDescription("Undo").assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.document.value == document }
            val restored = snapshot(work)
            assertEquals(mask, restored.document.layers[1].compoundMask)
            val named = requireNotNull(ProStore.loadNamed(work.context, work.project))
            assertEquals(document, named.content.document)
            assertEquals(before.session.saveTarget.savedRef, named.project)
            assertEquals(named.project, restored.session.saveTarget.savedRef)
            tap("Options")
            rule.onNodeWithTag("workspace-command-save").performScrollTo().assertIsDisplayed()
                .assertIsNotEnabled().assert(hasText("Already saved.", substring = false))
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")

            open()
            rule.onNodeWithTag("pro-mask-view-composite").assertIsSelected()
            view("mask_only")
            awaitSamples(listOf(31, 39, 40, 43)) { pixels ->
                pixels.zip(listOf(255, 191, 64, 0)).all { (color, expected) -> gray(color, expected) }
            }
            assertEquals(document, snapshot(work).document)
            requireNotNull(resolver.openOutputStream(work.output, "wt")).use { it.write(1) }
            assertArrayEquals(ordinary, exportPng(work))
            assertArrayEquals(original, bytes(work.photo))
        }

    private fun snapshot(work: Work) = rule.runOnIdle { Snapshot(work.document.value, work.session.value) }

    private fun assertCheckpoint(before: Snapshot, after: Snapshot) {
        assertEquals(before.session.history.undo.size + 1, after.session.history.undo.size)
        assertEquals(before.document, after.session.history.undo.last().document)
        assertTrue(after.session.history.redo.isEmpty())
        assertEquals(before.session.contentRevision + 1L, after.session.contentRevision)
        assertEquals(before.session.sourceRevision, after.session.sourceRevision)
    }

    private fun assertGestureBounds(rect: ProSelectionShape.Rectangle, start: Double, end: Double) {
        assertEquals(start, rect.left, .025)
        assertEquals(start, rect.top, .025)
        assertEquals(end, rect.right, .025)
        assertEquals(end, rect.bottom, .025)
    }

    private fun assertCoverage(
        pixels: IntArray, outer: ProSelectionShape.Rectangle, hole: ProSelectionShape.Rectangle, inverted: Boolean = false
    ) {
        fun contains(rect: ProSelectionShape.Rectangle, x: Double, y: Double): Boolean =
            x >= rect.left && x < rect.right && y >= rect.top && y < rect.bottom
        for (y in 0 until EDGE) for (x in 0 until EDGE) {
            var count = 0
            for (row in 0..7) for (column in 0..7) {
                val u = (x + (2 * column + 1) / 16.0) / EDGE
                val v = (y + (2 * row + 1) / 16.0) / EDGE
                val selected = contains(outer, u, v) && !contains(hole, u, v)
                if (selected != inverted) count++
            }
            assertEquals("Saved and recalled selection coverage at ($x,$y)",
                (count * 255 + 32) / 64, Color.alpha(pixels[y * EDGE + x]))
        }
    }

    private fun drawRectangle(fromX: Float, fromY: Float, toX: Float, toY: Float) {
        waitForCanvas()
        canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            swipe(center + Offset((fromX - .5f) * edge, (fromY - .5f) * edge),
                center + Offset((toX - .5f) * edge, (toY - .5f) * edge), durationMillis = 350)
        }
    }

    private fun drawPolygon(points: List<Pair<Float, Float>>) {
        waitForCanvas()
        tap("Polygon", scroll = true)
        val vertexCount = rule.onNodeWithTag("pro-polygon-vertex-count")
        vertexCount.assertTextEquals("0 vertices")
        points.forEach { (x, y) -> tapPolygonVertex(x, y) }
        vertexCount.assertTextEquals("${points.size} vertices")
        tap("Finish polygon", scroll = true)
        rule.onNodeWithTag("pro-polygon-finish").assertDoesNotExist()
    }

    private fun tapPolygonVertex(x: Float, y: Float) {
        val frame = canvas.fetchSemanticsNode().config[ProViewportSemanticsKey]
        canvas.performTouchInput {
            val edge = minOf(width, height) * frame.zoom
            click(center + Offset((x - frame.x) * edge, (y - frame.y) * edge))
        }
    }

    private fun waitForCanvas() = rule.waitUntil(15_000) {
        rule.onAllNodesWithContentDescription("Pro editable composition", substring = false)
            .fetchSemanticsNodes().isNotEmpty()
    }

    private fun enterNameAndSave(name: String) {
        val field = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
        field.performTextClearance()
        field.performTextInput(name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun tapChannel(name: String) {
        rule.onNode(hasText(name, substring = false) and hasClickAction()).performScrollTo()
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun tap(label: String, scroll: Boolean = false) {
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
        tap("Options")
        tap(label, scroll = true)
    }

    private fun exportPng(work: Work, chooseFormat: Boolean = true): IntArray {
        option("Export image…")
        if (chooseFormat) {
            tap("JPEG · JPG  ▾", scroll = true)
            tap("PNG · Lossless")
        }
        tap("Save PNG")
        rule.waitUntil(15_000) {
            val png = bytes(work.output)
            png.size > PNG_END.size && png.takeLast(PNG_END.size) == PNG_END &&
                PendingExportJournal(work.context.filesDir).read(ExportWorkspace.PRO) == null
        }
        waitText("Exported 64 × 64.", substring = true)
        val image = requireNotNull(resolver.openInputStream(work.output)?.use(BitmapFactory::decodeStream))
        try {
            assertEquals(EDGE, image.width)
            assertEquals(EDGE, image.height)
            return IntArray(EDGE * EDGE).also { image.getPixels(it, 0, EDGE, 0, 0, EDGE, EDGE) }
        } finally {
            image.recycle()
        }
    }

    private fun withWork(useOwnedPngs: Boolean = false, test: (Work) -> Unit) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-saved-selection-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var fixture: Work? = null
        var pngFolder: File? = null
        try {
            if (useOwnedPngs) {
                val root = File(activity.filesDir, "collage-package-sources-v1")
                check(root.isDirectory || root.mkdirs())
                pngFolder = Files.createTempDirectory(root.toPath(), "gz-pro-selection-").toFile()
            }
            fun png(role: String, write: (OutputStream) -> Unit): Uri {
                val ownedFolder = pngFolder ?: return media(role, write).also { owned += it }
                val file = File.createTempFile("gz-selection-$role-", ".png", ownedFolder)
                val uri = FileProvider.getUriForFile(activity, activity.packageName + ".nativework", file)
                requireNotNull(resolver.openOutputStream(uri, "wt")).use(write)
                return uri
            }
            val photo = png("source") { out ->
                val bitmap = Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(Color.BLUE)
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                } finally {
                    bitmap.recycle()
                }
            }
            val output = png("output") { it.write(byteArrayOf(31, 47, 59, 71)) }
            val current = Work(context, photo, output, "Saved selections " + System.nanoTime().toString().takeLast(10))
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
            test(current)
        } finally {
            fixture?.let { current ->
                rule.runOnIdle { current.mounted.value = false }
                rule.waitForIdle()
                ProStore.delete(context, current.project)
            }
            owned.forEach { resolver.delete(it, null, null) }
            pngFolder?.let { check(it.deleteRecursively()) }
            folder.deleteRecursively()
        }
    }

    private fun media(role: String, write: (OutputStream) -> Unit): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-pro-channel-$role-${System.nanoTime()}.png")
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
                        work.selectedPhotos++
                        work.photo
                    }
                    is ActivityResultContracts.StartActivityForResult -> {
                        val intent = input as Intent
                        check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png")
                        work.destinations++
                        work.output
                    }
                    else -> error("Unexpected picker contract: $contract")
                }
                dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(uri))
            }
        }
    }

    private companion object {
        const val EDGE = 64
        val PNG_END = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
    }
}
