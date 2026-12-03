package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Base64
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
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
import com.greenezone.gzphotoeditor.editor.ProColorRangeMask
import com.greenezone.gzphotoeditor.editor.ProColorRangeOperation
import com.greenezone.gzphotoeditor.editor.ProColorRangePick
import com.greenezone.gzphotoeditor.editor.ProColorRangeRefinement
import com.greenezone.gzphotoeditor.editor.ProColorRangeRefinementOperation
import com.greenezone.gzphotoeditor.editor.ProColorRangeSettings
import com.greenezone.gzphotoeditor.editor.ProCompoundMask
import com.greenezone.gzphotoeditor.editor.ProCompoundSelection
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProHistoryEntry
import com.greenezone.gzphotoeditor.editor.ProImageGeometry
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.ProLayerTree
import com.greenezone.gzphotoeditor.editor.ProPaintedMask
import com.greenezone.gzphotoeditor.editor.ProPixelEffect
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProRaster
import com.greenezone.gzphotoeditor.editor.ProSavedSelections
import com.greenezone.gzphotoeditor.editor.ProSelectionCombine
import com.greenezone.gzphotoeditor.editor.ProSelectionOperation
import com.greenezone.gzphotoeditor.editor.ProSelectionShape
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.editor.withNewLayerId
import com.greenezone.gzphotoeditor.editor.withPhotoLink
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.Closeable
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.util.UUID
import kotlin.math.hypot
import kotlin.math.roundToInt
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProPaintedMaskGestureTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val canvas get() = rule.onNodeWithTag("pro-canvas")
    private val resolver get() = rule.activity.contentResolver

    private class Fixture(val context: Context, val source: Uri, output: Uri, val name: String) {
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val document = mutableStateOf(ProDocument())
        val session = mutableStateOf(ProWorkspaceSession())
        val additionalMedia = mutableListOf<Uri>()
        val chosenPhotos = mutableListOf<Uri>()
        val chosenMultiplePhotos = mutableListOf<Uri>()
        var nextPhoto = source
        var nextOutput = output
        @Volatile var departures = 0
    }

    @Test fun realContentAndMaskTapsAndDragExportAndUndoTheCorrectPixels() = withFixture { fixture ->
        val created = createMask(fixture)
        val baseline = rule.runOnIdle { fixture.document.value to fixture.session.value.history }
        tapTag("pro-mask-target-content")
        rule.onNodeWithTag("pro-mask-target-content").assertIsSelected()
        rule.onNodeWithTag("pro-mask-view-overlay").assertIsNotEnabled()
        dab(.5f, .5f)
        rule.onNodeWithTag("workspace-tools").assertDoesNotExist()
        dab(.5f, .5f)
        rule.onNodeWithTag("workspace-tools").assertIsDisplayed()
        rule.runOnIdle {
            assertEquals(baseline.first, fixture.document.value)
            assertEquals(baseline.second, fixture.session.value.history)
        }

        tapTag("pro-mask-target-mask")
        rule.onNodeWithTag("pro-mask-target-mask").assertIsSelected()
        setProgress("pro-mask-brush-radius", .075f)
        tapTag("pro-mask-adjust-softness")
        setProgress("pro-mask-brush-softness", .5f)
        dab(.5f, .5f)
        rule.onNodeWithTag("workspace-tools").assertIsDisplayed()
        rule.runOnIdle {
            val mask = mask(fixture)
            assertEquals(created.id, mask.id)
            assertEquals(1, mask.coverage.strokes.size)
            assertEquals(1, mask.coverage.strokes.single().points.size)
            assertEquals(.075f, mask.coverage.strokes.single().radius, .00001f)
            assertEquals(.5f, mask.coverage.strokes.single().hardness, .00001f)
            assertEquals(0, mask.coverage.strokes.single().target)
            assertEquals(baseline.second.undo.size + 1, fixture.session.value.history.undo.size)
        }

        canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            swipe(center + Offset(-.22f * edge, -.18f * edge),
                center + Offset(.22f * edge, -.18f * edge), durationMillis = 300)
        }
        val concealed = rule.runOnIdle {
            val mask = mask(fixture)
            assertEquals(2, mask.coverage.strokes.size)
            assertTrue(mask.coverage.strokes.last().points.size > 1)
            assertEquals(baseline.second.undo.size + 2, fixture.session.value.history.undo.size)
            mask
        }

        exportPng(fixture) { bitmap ->
            assertEquals(0, Color.alpha(bitmap.getPixel(32, 32)))
            assertEquals(0, Color.alpha(bitmap.getPixel(32, 20)))
            assertEquals(Color.BLUE, bitmap.getPixel(13, 47))
        }

        tapTag("pro-mask-brush-mode-reveal")
        dab(.5f, .5f)
        rule.runOnIdle {
            assertEquals(concealed.id, mask(fixture).id)
            assertEquals(255, mask(fixture).coverage.strokes.last().target)
            assertEquals(baseline.second.undo.size + 3, fixture.session.value.history.undo.size)
        }
        awaitCanvasSamples { center, outside -> isBlue(center) && isBlue(outside) }
        rule.onNodeWithContentDescription("Undo", substring = false).performTouchInput { click(center) }
        rule.runOnIdle {
            assertEquals(concealed, mask(fixture))
            assertEquals(baseline.second.undo.size + 2, fixture.session.value.history.undo.size)
        }
        awaitCanvasSamples { center, outside -> isDark(center) && isBlue(outside) }
    }

    @Test fun maskInspectionPixelsAndPaintedIdentitySurviveActualNamedOpen() = withFixture { fixture ->
        val created = createMask(fixture)
        dab(.5f, .5f)
        tapTag("pro-mask-view-mask_only")
        rule.onNodeWithTag("pro-mask-view-mask_only").assertIsSelected()
        awaitCanvasSamples { center, outside ->
            Color.red(center) <= 3 && Color.green(center) <= 3 && Color.blue(center) <= 3 &&
                Color.red(outside) >= 252 && Color.green(outside) >= 252 && Color.blue(outside) >= 252
        }
        tapTag("pro-mask-view-overlay")
        rule.onNodeWithTag("pro-mask-view-overlay").assertIsSelected()
        awaitCanvasSamples { center, outside ->
            Color.red(center) > 100 && Color.green(center) < 95 && Color.blue(center) < 95 && isBlue(outside)
        }

        option("Save project")
        rule.onNode(hasSetTextAction()).performTextInput(fixture.name)
        tapText("Save")
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(fixture.context, fixture.name))
        val savedMask = requireNotNull(saved.content.document.layers.single().paintedMask)
        assertEquals(created.id, savedMask.id)
        assertEquals(1, savedMask.coverage.strokes.size)

        rule.runOnIdle {
            fixture.document.value = ProDocument()
            fixture.session.value = ProWorkspaceSession()
            fixture.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        waitText(fixture.name)
        tapText(fixture.name, scroll = true)
        rule.waitUntil(15_000) {
            fixture.document.value == saved.content.document && fixture.session.value.saveTarget.savedRef == saved.project
        }
        waitForEditableCanvas()
        rule.openProTool("Mask")
        rule.onNodeWithTag("pro-mask-target-content").assertIsSelected()
        tapTag("pro-mask-target-mask")
        tapTag("pro-mask-brush-mode-partial")
        tapTag("pro-mask-adjust-coverage")
        setProgress("pro-mask-brush-coverage", 96f)
        dab(.7f, .7f)
        rule.runOnIdle {
            val amended = mask(fixture)
            assertEquals(savedMask.id, amended.id)
            assertEquals(savedMask.coverage.strokes, amended.coverage.strokes.dropLast(1))
            assertEquals(96, amended.coverage.strokes.last().target)
        }
        assertEquals(saved, ProStore.loadNamed(fixture.context, fixture.name))

        exportPng(fixture) { bitmap ->
            assertEquals(0, Color.alpha(bitmap.getPixel(32, 32)))
            assertEquals(96f, Color.alpha(bitmap.getPixel(44, 44)).toFloat(), 1f)
            assertEquals(Color.BLUE, bitmap.getPixel(13, 47))
        }
    }

    @Test fun paintsARecalledBooleanLinkedMaskAndReopensItsExactPixels() = withFixture { fixture ->
        val size = ProPixelSize(64, 64)
        val original = bytes(fixture.source)
        val siblingUri = media("gz-boolean-mask-sibling") { output ->
            val image = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
            try {
                image.eraseColor(Color.RED)
                check(image.compress(Bitmap.CompressFormat.PNG, 100, output))
            } finally {
                image.recycle()
            }
        }.also { fixture.additionalMedia += it }
        val siblingBytes = bytes(siblingUri)
        val sibling = ProImageGeometry.recordImport(
            ProLayer(siblingUri.toString(), name = "Sibling", visible = false).withNewLayerId(), size)
        val target = ProImageGeometry.recordImport(
            ProLayer(fixture.source.toString(), name = "Paint target").withNewLayerId(), size)
        val feather = ProAuthoredSelectionRefinement(size, ProAuthoredSelectionStep.FEATHER, 1)
        fun selection(left: Double, right: Double) = ProCompoundSelection(listOf(
            ProSelectionOperation(ProSelectionCombine.REPLACE, ProSelectionShape.Rectangle(left, .125, right, .875))
        ), feather)
        val combined = requireNotNull(selection(.125, .5).combineSaved(selection(.5, .875), ProSelectionCombine.SUBTRACT))
        val channel = "Feathered channel difference"
        val channels = requireNotNull(ProSavedSelections().save(UUID.randomUUID().toString(), channel, combined))
        val baseline = ProDocument(listOf(sibling, target), background = ProBackground.TRANSPARENT,
            canvasSize = size, savedSelections = channels)
        assertTrue(ProStore.save(fixture.context, fixture.name, baseline))

        fun openNamed(expected: ProDocument) {
            val named = requireNotNull(ProStore.loadNamed(fixture.context, fixture.name))
            assertEquals(expected, named.content.document)
            option("Open project…")
            tapText(fixture.name, scroll = true)
            rule.waitUntil(15_000) {
                fixture.document.value == expected && fixture.session.value.saveTarget.savedRef == named.project
            }
            waitForEditableCanvas()
        }

        fun exportPixels(choosePng: Boolean, fresh: Boolean): IntArray {
            if (fresh) {
                val output = media("gz-boolean-mask-output") { it.write(byteArrayOf(31, 47, 59, 71)) }
                    .also { fixture.additionalMedia += it }
                rule.runOnIdle { fixture.nextOutput = output }
            }
            var pixels = IntArray(0)
            exportPng(fixture, choosePng = choosePng, awaitPublication = true) { pixels = bitmapPixels(it) }
            return pixels
        }

        fun alpha(pixels: IntArray, x: Int, y: Int) = Color.alpha(pixels[y * size.width + x])
        fun feathered(x: Int, y: Int, columns: IntRange): Int {
            var weight = 0
            for (dy in -1..1) for (dx in -1..1) {
                if (x + dx in columns && y + dy in 8..55) {
                    weight += (2 - kotlin.math.abs(dx)) * (2 - kotlin.math.abs(dy))
                }
            }
            return (weight * 255 + 8) / 16
        }

        openNamed(baseline)
        rule.openProTool("Layers")
        tapTag("pro-layer-1")
        rule.openProTool("Select")
        tapText("Saved selections", scroll = true)
        rule.onNode(hasText(channel, substring = false) and hasClickAction()).performScrollTo()
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        tapText("Recall", scroll = true)
        val apply = hasText("Apply linked mask", substring = false)
        rule.onNode(hasScrollAction() and hasAnyDescendant(apply) and
            hasAnyAncestor(hasTestTag("pro-active-deck"))).performScrollTo()
        tapText("Apply linked mask", scroll = true)
        rule.waitUntil(15_000) { fixture.document.value.layers[1].compoundMask?.selection == combined }
        val linked = rule.runOnIdle { requireNotNull(fixture.document.value.layers[1].compoundMask) }

        val before = exportPixels(choosePng = true, fresh = false)
        for (y in 0 until size.height) for (x in 0 until size.width) {
            val expected = (feathered(x, y, 8..31) - feathered(x, y, 32..55)).coerceAtLeast(0)
            assertEquals("Unpainted Boolean source alpha at ($x,$y)", expected, alpha(before, x, y))
        }
        assertEquals(127, alpha(before, 31, 32))
        assertEquals(255, alpha(before, 16, 32))
        assertEquals(0, alpha(before, 48, 32))

        rule.openProTool("Mask")
        tapText("Paint mask", scroll = true)
        rule.waitUntil(15_000) { fixture.document.value.layers[1].paintedMask?.linkedSelection == linked }
        val converted = rule.runOnIdle { fixture.document.value }
        val painted = requireNotNull(converted.layers[1].paintedMask)
        assertNull(converted.layers[1].compoundMask)
        assertEquals(target.layerId, painted.layerId)
        assertEquals(target.nativePlacementId, painted.placementId)
        assertEquals(size, painted.source.size)
        assertTrue(painted.coverage.strokes.isEmpty())
        rule.onNodeWithTag("pro-mask-target-mask").assertIsSelected()
        assertArrayEquals(before, exportPixels(choosePng = false, fresh = true))

        // The original photo frame spans x=16..48. The authored selection includes x=12.
        val smaller = target.copy(scale = .5f)
        val overhanging = requireNotNull(ProCompoundMask.attach(combined, smaller, size.width, size.height))
        val fixed = requireNotNull(painted.copy(linkedSelection = overhanging)
            .withPhotoLink(smaller, baseline.canvasAspectRatio, linked = false))
        val moved = smaller.copy(x = .25f, paintedMask = fixed)
        val movedDocument = ProDocument(listOf(moved), background = ProBackground.TRANSPARENT, canvasSize = size)
        val fixedOutput = ProRaster.renderOutput(fixture.context, movedDocument, size, preview = false)
        try {
            assertEquals("Original exterior reappears under the moved photo", Color.BLUE, fixedOutput.getPixel(12, 32))
            assertEquals("Fixed coverage stays at its authored position", Color.BLUE, fixedOutput.getPixel(24, 32))
            assertEquals("Outside the authored coverage stays clear", 0, Color.alpha(fixedOutput.getPixel(4, 32)))
        } finally {
            fixedOutput.recycle()
        }

        rule.onNodeWithTag("pro-mask-target-mask").assertIsSelected()
        setProgress("pro-mask-brush-radius", .075f)
        tapTag("pro-mask-adjust-softness")
        setProgress("pro-mask-brush-softness", 0f)
        tapTag("pro-mask-brush-mode-conceal")
        dab(.25f, .5f)
        rule.waitUntil(15_000) { fixture.document.value.layers[1].paintedMask?.coverage?.strokes?.size == 1 }
        val concealed = rule.runOnIdle { fixture.document.value }
        tapTag("pro-mask-brush-mode-reveal")
        dab(.75f, .5f)
        rule.waitUntil(15_000) { fixture.document.value.layers[1].paintedMask?.coverage?.strokes?.size == 2 }
        val edited = rule.runOnIdle { fixture.document.value }
        val editedMask = requireNotNull(edited.layers[1].paintedMask)
        assertEquals(painted.id, editedMask.id)
        assertEquals(linked, editedMask.linkedSelection)
        assertEquals(listOf(0, 255), editedMask.coverage.strokes.map { it.target })
        assertEquals(sibling, edited.layers[0])
        assertEquals(target.uri, edited.layers[1].uri)
        assertEquals(channels, edited.savedSelections)
        val wire = ProStore.encode(edited)
        assertEquals(90, JSONObject(wire).getInt("version"))
        assertEquals(edited, ProStore.decode(wire))
        assertNull(ProStore.decode(JSONObject(wire).put("version", 89).toString()))
        val reducedLinked = edited.copy(layers = listOf(edited.layers[0],
            edited.layers[1].copy(paintedMask = editedMask.copy(density = 73))))
        val reducedWire = ProStore.encode(reducedLinked)
        assertEquals(101, JSONObject(reducedWire).getInt("version"))
        assertEquals(reducedLinked, ProStore.decode(reducedWire))

        fun history(action: String, expected: ProDocument) {
            rule.onNodeWithContentDescription(action, substring = false)
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { fixture.document.value == expected }
        }
        history("Undo", concealed)
        history("Undo", converted)
        history("Redo", concealed)
        history("Redo", edited)

        val paintedPixels = exportPixels(choosePng = false, fresh = true)
        assertEquals(0, alpha(paintedPixels, 16, 32))
        assertEquals(Color.BLUE, paintedPixels[32 * size.width + 48])
        assertEquals(127, alpha(paintedPixels, 31, 32))
        assertEquals(before[16 * size.width + 16], paintedPixels[16 * size.width + 16])
        assertEquals(before[16 * size.width + 48], paintedPixels[16 * size.width + 48])

        option("Save project")
        waitText("Editable Pro project saved")
        rule.runOnIdle {
            fixture.document.value = ProDocument()
            fixture.session.value = ProWorkspaceSession()
            fixture.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        openNamed(edited)
        assertArrayEquals(paintedPixels, exportPixels(choosePng = true, fresh = true))
        assertArrayEquals(original, bytes(fixture.source))
        assertArrayEquals(siblingBytes, bytes(siblingUri))
    }

    @Test fun photoMaskBrushOpacityIsIndependentOfTargetAndSurvivesNamedOpen() =
        withFixture(sourceColor = { x -> when {
            x < 32 -> Color.BLUE
            x < 56 -> Color.argb(128, 0, 0, 255)
            else -> Color.TRANSPARENT
        } }) { fixture ->
            val baseline = createMask(fixture)
            setProgress("pro-mask-brush-radius", .075f)
            tapMaskRowChoice("pro-mask-adjust-softness")
            setProgress("pro-mask-brush-softness", 0f)
            tapMaskRowChoice("pro-mask-brush-mode-partial")
            tapMaskRowChoice("pro-mask-adjust-coverage")
            setProgress("pro-mask-brush-coverage", 80f)
            dab(.3125f, .4375f)
            dab(.6875f, .4375f)
            setProgress("pro-mask-brush-coverage", 128f)
            dab(.3125f, .75f)
            val before = rule.runOnIdle { fixture.document.value to fixture.session.value.history }
            tapMaskRowChoice("pro-mask-brush-mode-reveal")
            tapMaskRowChoice("pro-mask-adjust-opacity")
            setProgress("pro-mask-brush-opacity", 50f)
            rule.runOnIdle {
                assertEquals(before.first, fixture.document.value)
                assertEquals(before.second, fixture.session.value.history)
            }
            canvas.performTouchInput {
                val edge = minOf(width, height).toFloat()
                swipe(center + Offset(-.1875f * edge, -.0625f * edge),
                    center + Offset(.4375f * edge, -.0625f * edge), durationMillis = 320)
            }
            val drawn = rule.runOnIdle {
                val mask = mask(fixture)
                assertEquals(baseline.id, mask.id)
                assertEquals(listOf(80, 80, 128, 255), mask.coverage.strokes.map { it.target })
                assertEquals(listOf(100, 100, 100, 50), mask.coverage.strokes.map { it.opacityPercent })
                assertTrue(mask.coverage.strokes.last().points.size > 2)
                assertEquals(before.second.undo.size + 1, fixture.session.value.history.undo.size)
                mask
            }
            dab(.3125f, .4375f)
            val twice = rule.runOnIdle {
                val mask = mask(fixture)
                assertEquals(drawn.coverage.strokes, mask.coverage.strokes.dropLast(1))
                assertEquals(50, mask.coverage.strokes.last().opacityPercent)
                assertEquals(before.second.undo.size + 2, fixture.session.value.history.undo.size)
                mask
            }
            rule.onNodeWithContentDescription("Undo", substring = false).performTouchInput { click(center) }
            rule.runOnIdle { assertEquals(drawn, mask(fixture)) }
            rule.onNodeWithContentDescription("Redo", substring = false).performTouchInput { click(center) }
            rule.runOnIdle { assertEquals(twice, mask(fixture)) }

            fun checkOutput(image: Bitmap, leftAlpha: Int) {
                assertEquals(leftAlpha, Color.alpha(image.getPixel(20, 28)))
                assertEquals(84, Color.alpha(image.getPixel(43, 28)))
                assertEquals(128, Color.alpha(image.getPixel(20, 48)))
                assertEquals(Color.BLUE, image.getPixel(20, 57))
                assertEquals(128, Color.alpha(image.getPixel(45, 57)))
                assertEquals(0, Color.alpha(image.getPixel(60, 28)))
            }

            exportPng(fixture) { checkOutput(it, 212) }
            option("Save project")
            val name = rule.onNode(hasSetTextAction())
            name.performTextReplacement(fixture.name)
            name.assertTextContains(fixture.name, substring = false)
            tapText("Save")
            rule.waitUntil(15_000) { fixture.session.value.saveTarget.savedRef?.name == fixture.name }
            val saved = requireNotNull(ProStore.loadNamed(fixture.context, fixture.name))
            assertEquals(twice, saved.content.document.layers.single().paintedMask)
            rule.runOnIdle {
                fixture.document.value = ProDocument()
                fixture.session.value = ProWorkspaceSession()
                fixture.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            waitText(fixture.name)
            tapText(fixture.name, scroll = true)
            rule.waitUntil(15_000) {
                fixture.document.value == saved.content.document && fixture.session.value.saveTarget.savedRef == saved.project
            }
            waitForEditableCanvas()
            rule.openProTool("Mask")
            tapMaskRowChoice("pro-mask-target-mask")
            tapMaskRowChoice("pro-mask-adjust-opacity")
            setProgress("pro-mask-brush-opacity", 50f)
            dab(.3125f, .4375f)
            rule.runOnIdle {
                val continued = mask(fixture)
                assertEquals(twice.id, continued.id)
                assertEquals(twice.coverage.strokes, continued.coverage.strokes.dropLast(1))
                assertEquals(0, continued.coverage.strokes.last().target)
                assertEquals(50, continued.coverage.strokes.last().opacityPercent)
            }
            exportPng(fixture) { checkOutput(it, 106) }
            assertEquals(saved, ProStore.loadNamed(fixture.context, fixture.name))
            verifyPhotoMaskDensity(fixture)
        }

    private fun verifyPhotoMaskDensity(fixture: Fixture) {
        val (before, session) = rule.runOnIdle { fixture.document.value to fixture.session.value }
        val photo = before.layers.single()
        val originalMask = requireNotNull(photo.paintedMask)
        assertEquals(255, originalMask.density)
        assertEquals(48, JSONObject(ProStore.encode(before)).getInt("version"))
        val slider = rule.onNodeWithTag("pro-mask-density")
        fun showDensity() {
            if (rule.onAllNodesWithTag("pro-mask-density").fetchSemanticsNodes().isEmpty()) {
                tapMaskRowChoice("pro-mask-density-open")
            }
        }
        showDensity()
        val oldSet = requireNotNull(slider.performScrollTo().fetchSemanticsNode()
            .config[SemanticsActions.SetProgress].action)
        tapMaskRowChoice("pro-mask-target-content")
        slider.assertDoesNotExist()
        tapMaskRowChoice("pro-mask-target-mask")
        showDensity()
        rule.runOnIdle { oldSet(84f) }
        rule.runOnIdle {
            assertEquals(before, fixture.document.value)
            assertEquals(session.history, fixture.session.value.history)
        }

        val coveredSet = requireNotNull(slider.performScrollTo().fetchSemanticsNode()
            .config[SemanticsActions.SetProgress].action)
        option("Export image…")
        waitText("Export image")
        rule.runOnIdle {
            coveredSet(180f)
            assertEquals(before, fixture.document.value)
            assertEquals(session.history, fixture.session.value.history)
        }
        rule.onNode(hasText("Cancel", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }

        slider.performScrollTo().assertIsEnabled().performTouchInput {
            down(Offset(width * .85f, center.y))
            moveTo(center, delayMillis = 140)
        }
        rule.runOnIdle {
            assertEquals(before, fixture.document.value)
            assertEquals(session.history, fixture.session.value.history)
        }
        slider.performTouchInput { up() }
        rule.waitUntil(15_000) { mask(fixture).density in 100..155 }
        rule.runOnIdle {
            assertEquals(session.history.undo.size + 1, fixture.session.value.history.undo.size)
            assertEquals(before, fixture.session.value.history.undo.last().document)
        }
        rule.onNodeWithContentDescription("Undo", substring = false).performTouchInput { click(center) }
        rule.waitUntil(15_000) { fixture.document.value == before }
        tapMaskRowChoice("pro-mask-target-mask")
        showDensity()
        setProgress("pro-mask-density", 0f)
        rule.waitUntil(15_000) { mask(fixture) == originalMask.copy(density = 0) }
        val revealed = rule.runOnIdle { fixture.document.value }
        val unmasked = ProRaster.renderOutput(fixture.context, revealed, ProPixelSize(64, 64), preview = false)
        try {
            assertEquals(Color.BLUE, unmasked.getPixel(20, 28))
            assertEquals(128, Color.alpha(unmasked.getPixel(43, 28)))
            assertEquals(0, Color.alpha(unmasked.getPixel(60, 28)))
        } finally { unmasked.recycle() }

        val beforePartial = rule.runOnIdle { fixture.session.value }
        setProgress("pro-mask-density", 128f)
        rule.waitUntil(15_000) { mask(fixture).density == 128 }
        val edited = rule.runOnIdle {
            val document = fixture.document.value
            assertEquals(before.copy(layers = listOf(photo.copy(paintedMask = originalMask.copy(density = 128)))), document)
            assertEquals(beforePartial.contentRevision + 1, fixture.session.value.contentRevision)
            assertEquals(beforePartial.sourceRevision, fixture.session.value.sourceRevision)
            assertEquals(beforePartial.history.undo.size + 1, fixture.session.value.history.undo.size)
            assertEquals(revealed, fixture.session.value.history.undo.last().document)
            document
        }
        tapMaskRowChoice("pro-mask-view-mask_only")
        rule.waitUntil(15_000) {
            val plane = canvas.captureToImage().asAndroidBitmap()
            try {
                val edge = minOf(plane.width, plane.height)
                val x = (plane.width / 2f + (20.5f / 64 - .5f) * edge).toInt()
                val y = (plane.height / 2f + (48.5f / 64 - .5f) * edge).toInt()
                val pixel = plane.getPixel(x, y)
                Color.red(pixel) in 189..193 && Color.green(pixel) == Color.red(pixel) && Color.blue(pixel) == Color.red(pixel)
            } finally { plane.recycle() }
        }
        verifyMaskUndo(fixture, edited) { fixture.document.value == revealed }

        fun verifyPixels(image: Bitmap) {
            // At full density these coverages are 106, 168 and 128. The middle source pixel is half transparent.
            assertEquals(180, Color.alpha(image.getPixel(20, 28)))
            assertEquals(106, Color.alpha(image.getPixel(43, 28)))
            assertEquals(191, Color.alpha(image.getPixel(20, 48)))
            assertEquals(Color.BLUE, image.getPixel(20, 57))
            assertEquals(128, Color.alpha(image.getPixel(45, 57)))
            assertEquals(0, Color.alpha(image.getPixel(60, 28)))
        }
        withOwnedMaskFlowFiles("photo-mask-density-") { newOutput, _ ->
            rule.runOnIdle { fixture.nextOutput = newOutput() }
            var firstPixels = IntArray(0)
            exportPng(fixture, choosePng = false, awaitPublication = true) {
                verifyPixels(it)
                firstPixels = bitmapPixels(it)
            }
            val oldRef = rule.runOnIdle { fixture.session.value.saveTarget.savedRef }
            option("Save project")
            rule.waitUntil(15_000) {
                fixture.session.value.saveTarget.savedRef?.let { it.name == fixture.name && it != oldRef } == true
            }
            val saved = requireNotNull(ProStore.loadNamed(fixture.context, fixture.name))
            assertEquals(edited, saved.content.document)
            val file = File(fixture.context.filesDir, "gz_pro_projects").listFiles().orEmpty().single { it.extension == "gzpro" }
            val payload = file.readBytes()
            val native = JSONObject(payload.toString(Charsets.UTF_8))
            assertEquals(101, native.getInt("version"))
            assertEquals(128, native.getJSONArray("layers").getJSONObject(0).getJSONObject("paintedMask").getInt("density"))
            assertArrayEquals(ProStore.encodeProject(edited, saved.content.resetDocument), payload)
            rule.runOnIdle {
                fixture.document.value = ProDocument()
                fixture.session.value = ProWorkspaceSession()
                fixture.generation.intValue++
                fixture.nextOutput = newOutput()
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            waitText(fixture.name)
            tapText(fixture.name, scroll = true)
            rule.waitUntil(15_000) {
                fixture.document.value == edited && fixture.session.value.saveTarget.savedRef == saved.project
            }
            exportPng(fixture, awaitPublication = true) {
                verifyPixels(it)
                assertArrayEquals(firstPixels, bitmapPixels(it))
            }
            assertArrayEquals(payload, file.readBytes())
        }
    }

    @Test fun photoMaskFlowBuildsPartialCoverageThroughCancelUndoAndNamedReopen() {
        withOwnedMaskFlowFiles("photo-mask-flow-") { pngOutput, _ ->
            withFixture(ownedOutput = pngOutput) { fixture ->
                val baseline = createMask(fixture)
                val original = bytes(fixture.source)
                val initial = rule.runOnIdle { fixture.document.value to fixture.session.value.history }
                val initialWire = ProStore.encode(initial.first)
                setProgress("pro-mask-brush-radius", .125f)
                tapTag("pro-mask-adjust-softness")
                setProgress("pro-mask-brush-softness", 0f)
                tapTag("pro-mask-brush-mode-partial")
                tapTag("pro-mask-adjust-coverage")
                setProgress("pro-mask-brush-coverage", 63f)
                tapTag("pro-mask-adjust-flow")
                rule.onNodeWithTag("pro-mask-flow-continuous").assertIsSelected()
                tapTag("pro-mask-flow-build-up")
                setProgress("pro-mask-brush-flow", 75f)
                setProgress("pro-mask-brush-flow", 50f)

                awaitCanvasSamples { center, _ -> center == Color.BLUE }
                canvas.performTouchInput {
                    val edge = minOf(width, height).toFloat()
                    down(center)
                    moveTo(center + Offset(.14f * edge, 0f), delayMillis = 100)
                }
                awaitCanvasSamples { center, _ -> center != Color.BLUE }
                canvas.performTouchInput { cancel() }
                awaitCanvasSamples { center, _ -> center == Color.BLUE }
                rule.runOnIdle {
                    assertEquals(baseline, mask(fixture))
                    assertEquals(initial.second, fixture.session.value.history)
                    assertEquals(initialWire, ProStore.encode(fixture.document.value))
                }

                dab(18f / 64, .5f)
                val afterTap = rule.runOnIdle { mask(fixture) }
                assertEquals(50, afterTap.coverage.strokes.single().flowPercent)
                canvas.performTouchInput {
                    val edge = minOf(width, height).toFloat()
                    swipe(center + Offset((38f / 64 - .5f) * edge, 0f),
                        center + Offset((47f / 64 - .5f) * edge, 0f), durationMillis = 320)
                }
                val edited = rule.runOnIdle {
                    val mask = mask(fixture)
                    assertEquals(baseline.id, mask.id)
                    assertEquals(afterTap.coverage.strokes, mask.coverage.strokes.dropLast(1))
                    assertEquals(listOf(50, 50), mask.coverage.strokes.map { it.flowPercent })
                    assertEquals(listOf(63, 63), mask.coverage.strokes.map { it.target })
                    assertEquals(initial.second.undo.size + 2, fixture.session.value.history.undo.size)
                    fixture.document.value
                }
                rule.onNodeWithContentDescription("Undo", substring = false).performTouchInput { click(center) }
                rule.runOnIdle { assertEquals(afterTap, mask(fixture)) }
                rule.onNodeWithContentDescription("Redo", substring = false).performTouchInput { click(center) }
                rule.runOnIdle { assertEquals(edited, fixture.document.value) }

                fun verify(image: Bitmap) {
                    // Four dabs at x=38,42,46,47 all cover the second sample; each deposits half of the remainder.
                    assertEquals(159, Color.alpha(image.getPixel(18, 32)))
                    assertEquals(75, Color.alpha(image.getPixel(42, 32)))
                    assertEquals(Color.BLUE, image.getPixel(32, 53))
                }
                exportPng(fixture, awaitPublication = true, verify = ::verify)
                option("Save project")
                rule.onNode(hasSetTextAction()).performTextReplacement(fixture.name)
                tapText("Save")
                rule.waitUntil(15_000) { fixture.session.value.saveTarget.savedRef?.name == fixture.name }
                val saved = requireNotNull(ProStore.loadNamed(fixture.context, fixture.name))
                assertEquals(edited, saved.content.document)
                assertEquals(71, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
                rule.runOnIdle {
                    fixture.document.value = ProDocument()
                    fixture.session.value = ProWorkspaceSession()
                    fixture.generation.intValue++
                    fixture.nextOutput = pngOutput()
                }
                waitText("Open a photo or create a canvas from Options.")
                option("Open project…")
                waitText(fixture.name)
                tapText(fixture.name, scroll = true)
                rule.waitUntil(15_000) {
                    fixture.document.value == edited && fixture.session.value.saveTarget.savedRef == saved.project
                }
                exportPng(fixture, awaitPublication = true, verify = ::verify)
                assertArrayEquals(original, bytes(fixture.source))
            }
        }
    }

    @Test fun replacePaintedPhotoRejectsDifferentBytesAndRebindsAnExactCopy() = withFixture { fixture ->
        val originalBytes = bytes(fixture.source)
        val changed = media("gz-mask-painted-changed") { stream ->
            val image = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            try {
                image.eraseColor(Color.GREEN)
                check(image.compress(Bitmap.CompressFormat.PNG, 100, stream))
            } finally {
                image.recycle()
            }
        }.also { fixture.additionalMedia += it }
        val changedBytes = bytes(changed)
        assertFalse(originalBytes.contentEquals(changedBytes))
        val changedSize = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(changedBytes, 0, changedBytes.size, changedSize)
        assertEquals(64 to 64, changedSize.outWidth to changedSize.outHeight)
        val exactCopy = media("gz-mask-painted-identical") { it.write(originalBytes) }
            .also { fixture.additionalMedia += it }
        assertNotEquals(fixture.source, exactCopy)
        assertArrayEquals(originalBytes, bytes(exactCopy))
        val reboundOutput = media("gz-mask-painted-rebound-output") { it.write(byteArrayOf(53, 59, 61)) }
            .also { fixture.additionalMedia += it }

        val created = createMask(fixture)
        dab(.5f, .5f)
        option("Save project")
        rule.onNode(hasSetTextAction()).performTextInput(fixture.name)
        tapText("Save")
        waitText("Editable Pro project saved")
        val named = requireNotNull(ProStore.loadNamed(fixture.context, fixture.name))
        val (before, session) = rule.runOnIdle { fixture.document.value to fixture.session.value }
        val layer = before.layers.single()
        val placement = requireNotNull(layer.sourcePlacement)
        val painted = requireNotNull(layer.paintedMask)
        assertEquals(created.id, painted.id)
        assertEquals(1, painted.coverage.strokes.size)
        assertEquals(before, named.content.document)
        assertEquals(named.project, session.saveTarget.savedRef)

        var beforePixels = IntArray(0)
        exportPng(fixture) { bitmap ->
            assertEquals(0, Color.alpha(bitmap.getPixel(32, 32)))
            assertEquals(Color.BLUE, bitmap.getPixel(13, 47))
            beforePixels = bitmapPixels(bitmap)
        }
        rule.openProTool("Layers")
        rule.runOnIdle { fixture.nextPhoto = changed }
        tapText("Replace image", scroll = true)
        waitText("This mask belongs to the original photo. Add a new image layer for a different photo.")
        rule.runOnIdle {
            val after = fixture.session.value
            assertEquals(before, fixture.document.value)
            assertEquals(session.history, after.history)
            assertEquals(session.saveTarget, after.saveTarget)
            assertEquals(session.contentRevision, after.contentRevision)
            assertEquals(session.sourceRevision, after.sourceRevision)
            assertEquals(listOf(fixture.source, changed), fixture.chosenPhotos)
        }
        assertArrayEquals(originalBytes, bytes(fixture.source))

        rule.runOnIdle { fixture.nextPhoto = exactCopy }
        tapText("Replace image", scroll = true)
        waitText("Source replaced. Layer edits preserved.")
        rule.runOnIdle {
            val document = fixture.document.value
            val rebound = document.layers.single()
            val newPlacement = requireNotNull(rebound.sourcePlacement)
            assertNotEquals(placement.id, newPlacement.id)
            val expectedLayer = layer.copy(
                uri = exactCopy.toString(), sourcePlacement = placement.copy(id = newPlacement.id),
                paintedMask = painted.copy(placementId = newPlacement.id)
            )
            assertEquals(before.copy(layers = listOf(expectedLayer)), document)
            val updated = fixture.session.value
            assertEquals(session.saveTarget, updated.saveTarget)
            assertEquals(session.contentRevision + 1L, updated.contentRevision)
            assertEquals(session.sourceRevision + 1L, updated.sourceRevision)
            assertEquals(session.selectedLayer, updated.selectedLayer)
            assertEquals(session.resetDocument, updated.resetDocument)
            val prior = ProHistoryEntry(before, session.resetDocument, session.selectedLayer, session.saveTarget)
            assertEquals(session.history.undo + prior, updated.history.undo)
            assertTrue(updated.history.redo.isEmpty())
            assertEquals(listOf(fixture.source, changed, exactCopy), fixture.chosenPhotos)
            fixture.nextOutput = reboundOutput
        }
        assertEquals(named, ProStore.loadNamed(fixture.context, fixture.name))
        exportPng(fixture, choosePng = false) { bitmap ->
            assertArrayEquals("An exact source rebind must preserve every decoded PNG pixel", beforePixels, bitmapPixels(bitmap))
        }
        assertArrayEquals(originalBytes, bytes(fixture.source))
        assertArrayEquals(originalBytes, bytes(exactCopy))
        assertArrayEquals(changedBytes, bytes(changed))
    }

    private fun bitmapPixels(bitmap: Bitmap) = IntArray(bitmap.width * bitmap.height).also {
        bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }

    @Test fun stylusMaskStrengthReplaysAcrossOriginalPixelsAndKeepsFingerAndFullPressureLegacy() =
        withFixture { fixture ->
            val original = bytes(fixture.source)
            val initialMask = createMask(fixture)
            val initial = rule.runOnIdle { fixture.document.value to fixture.session.value }
            fun awaitCommittedStroke(count: Int) {
                // The document callback precedes the composed session/history callback.
                rule.waitUntil(15_000) {
                    mask(fixture).coverage.strokes.size == count &&
                        fixture.session.value.history.undo.size == initial.second.history.undo.size + count
                }
            }
            setProgress("pro-mask-brush-radius", .06f)
            tapTag("pro-mask-brush-mode-conceal")
            tapTag("pro-mask-pen-pressure")
            rule.onNodeWithTag("pro-mask-pen-pressure").assertIsSelected()

            stylus(listOf(Triple(.50f, .25f, 0)))
            rule.waitForIdle()
            assertEquals(initialMask, mask(fixture))
            assertEquals(initial.second.history, fixture.session.value.history)
            stylus(listOf(
                Triple(.16f, .50f, 64),
                Triple(.34f, .50f, 64),
                Triple(.66f, .50f, 192),
                Triple(.84f, .50f, 192)
            ))
            awaitCommittedStroke(1)
            val authored = requireNotNull(mask(fixture).coverage.strokes.single().pressureSamples)
            assertEquals(64, authored.first())
            assertEquals(192, authored.last())
            assertEquals(initial.first, fixture.session.value.history.undo.last().document)
            assertEquals(initial.second.history.undo.size + 1, fixture.session.value.history.undo.size)
            dab(.50f, .75f)
            awaitCommittedStroke(2)
            assertNull(mask(fixture).coverage.strokes.last().pressureSamples)
            stylus(listOf(Triple(.50f, .25f, 255)))
            awaitCommittedStroke(3)
            assertNull(mask(fixture).coverage.strokes.last().pressureSamples)
            val beforeHold = fixture.session.value.history
            val canvasBounds = canvas.fetchSemanticsNode().boundsInRoot
            // Compose drops a MOVE when its position is unchanged, even if pressure has risen.
            // Move one physical pixel, still below Android's touch slop, to deliver the pen sample.
            val edge = minOf(canvasBounds.width, canvasBounds.height)
            assertTrue(android.view.ViewConfiguration.get(rule.activity).scaledTouchSlop > 1)
            val onePixel = 1f / edge
            stylus(listOf(Triple(.80f, .25f, 0), Triple(.80f + onePixel, .25f, 192)))
            awaitCommittedStroke(4)
            val raised = mask(fixture).coverage.strokes.last()
            assertEquals(1, raised.points.size)
            assertEquals(listOf(192), raised.pressureSamples)
            assertEquals(beforeHold.undo.size + 1, fixture.session.value.history.undo.size)
            val painted = fixture.document.value
            assertEquals(initialMask.id, mask(fixture).id)
            assertEquals(initialMask.source, mask(fixture).source)

            fun verify(bitmap: Bitmap) {
                val positions = listOf(Triple(16, 32, 191), Triple(48, 32, 63),
                    Triple(32, 48, 0), Triple(32, 16, 0), Triple(51, 16, 63), Triple(8, 8, 255))
                for ((x, y, expected) in positions) {
                    val actual = Color.alpha(bitmap.getPixel(x, y))
                    assertTrue("expected alpha $expected at ($x,$y), got $actual",
                        kotlin.math.abs(expected - actual) <= if (expected in 1..254) 1 else 0)
                }
            }
            exportPng(fixture, verify = ::verify)
            val wire = ProStore.encode(painted)
            fun strokes(root: JSONObject) = root.getJSONArray("layers").getJSONObject(0)
                .getJSONObject("paintedMask").getJSONArray("strokes")
            assertEquals(57, JSONObject(wire).getInt("version"))
            assertEquals(painted, ProStore.decode(wire))
            assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
            assertFalse(strokes(JSONObject(wire)).getJSONObject(1).has("pressure"))
            assertFalse(strokes(JSONObject(wire)).getJSONObject(2).has("pressure"))
            assertNull(ProStore.decode(JSONObject(wire).put("version", 9).toString()))
            val forcedFull = JSONObject(wire)
            strokes(forcedFull).getJSONObject(0).put("pressure",
                Base64.encodeToString(ByteArray(authored.size) { 0xff.toByte() }, Base64.NO_WRAP))
            assertNull(ProStore.decode(forcedFull.toString()))
            val forcedZero = JSONObject(wire)
            strokes(forcedZero).getJSONObject(0).put("pressure",
                Base64.encodeToString(ByteArray(authored.size), Base64.NO_WRAP))
            assertNull(ProStore.decode(forcedZero.toString()))
            val persistedMask = mask(fixture)
            val nativeSize = persistedMask.source.size
            val sampled = ProColorRangeMask(nativeSize, ProColorRangeSettings(),
                listOf(ProColorRangePick(2, 2, ProColorRangeOperation.ADD)),
                ByteArray(ProColorRangeMask.byteCount(nativeSize)) { 0xff.toByte() })
            val feather = ProColorRangeRefinement(ProColorRangeRefinementOperation.FEATHER, 1)
            val group = ProLayerNode.Group(UUID.randomUUID().toString(), "Hidden photo",
                listOf(ProLayerNode.Layer(persistedMask.layerId)), visible = false)
            val tree = ProLayerTree(listOf(group))
            fun withTypedGroup(document: ProDocument): ProDocument {
                val layer = document.layers.single()
                return document.copy(layerTree = tree, layers = listOf(layer.copy(
                    paintedMask = requireNotNull(layer.paintedMask).copy(colorRange = sampled, colorRangeRefinement = feather)
                )))
            }
            val mixed = withTypedGroup(painted)
            val v56Reset = withTypedGroup(initial.first)
            assertEquals(56, JSONObject(ProStore.encode(v56Reset)).getInt("version"))
            assertEquals(57, JSONObject(ProStore.encode(mixed)).getInt("version"))
            val combined = requireNotNull(ProStore.decodeProject(
                ProStore.encodeProject(mixed, v56Reset).toString(Charsets.UTF_8)))
            assertEquals(mixed, combined.document)
            assertEquals(v56Reset, combined.resetDocument)
            assertEquals(ProStore.encode(v56Reset), ProStore.encode(combined.resetDocument))
            val malformedReset = JSONObject(ProStore.encodeProject(painted, initial.first).toString(Charsets.UTF_8))
            val reset = JSONObject(wire).put("version", 9)
            malformedReset.put("resetDocument", reset)
            assertNull(ProStore.decodeProject(malformedReset.toString()))

            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(fixture.name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { fixture.session.value.saveTarget.savedRef?.name == fixture.name }
            val saved = requireNotNull(ProStore.loadNamed(fixture.context, fixture.name))
            assertEquals(painted, saved.content.document)
            rule.runOnIdle {
                fixture.document.value = ProDocument()
                fixture.session.value = ProWorkspaceSession()
                fixture.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            tapText(fixture.name, scroll = true)
            rule.waitUntil(15_000) { fixture.document.value == painted &&
                fixture.session.value.saveTarget.savedRef == saved.project }
            assertEquals(authored, mask(fixture).coverage.strokes.first().pressureSamples)
            exportPng(fixture, verify = ::verify)
            assertArrayEquals(original, bytes(fixture.source))
        }

    @Test fun narrowLargeTextLoadedGroupMaskKeepsFlowAndBackReachable() =
        withOwnedMaskFlowFiles("narrow-group-mask-") { pngOutput, sourcePhoto ->
            withFixture(ownedOutput = pngOutput, ownedSource = sourcePhoto(Color.BLUE), narrowLargeText = true) { fixture ->
                val lowerBytes = bytes(fixture.source)
                val upper = sourcePhoto(Color.argb(128, 255, 0, 0))
                val upperBytes = bytes(upper)
                option("New Photo")
                rule.waitUntil(15_000) { fixture.document.value.layers.singleOrNull()?.uri == fixture.source.toString() }
                waitForEditableCanvas()

                val host = rule.onNodeWithTag("narrow-pro-mask-host").assertIsDisplayed().fetchSemanticsNode()
                val density = host.layoutInfo.density
                assertEquals(2f, density.fontScale, 0f)
                assertEquals(320f * density.density, host.boundsInRoot.width, 1f)
                rule.runOnIdle { fixture.nextPhoto = upper }
                rule.openProTool("Layers")
                tapText("+ Add layer", scroll = true)
                tapText("Add Photo", scroll = true)
                rule.waitUntil(15_000) { fixture.document.value.layers.size == 2 }
                waitForEditableCanvas()
                val leaves = rule.runOnIdle {
                    assertEquals(listOf(fixture.source), fixture.chosenPhotos)
                    assertEquals(listOf(upper), fixture.chosenMultiplePhotos)
                    fixture.document.value.layers
                }
                tapTag("pro-group-select")
                tapTag("pro-layer-1")
                tapTag("pro-layer-0")
                tapTag("pro-group-create")
                fun group() = fixture.document.value.layerTree?.roots?.singleOrNull() as? ProLayerNode.Group
                rule.waitUntil(15_000) { group() != null }
                val groupId = requireNotNull(group()).id

                rule.openProTool("Mask")
                rule.onNodeWithTag("pro-group-mask-panel").performScrollTo().assertIsDisplayed()
                rule.onNodeWithTag("pro-layer-0").assertDoesNotExist()
                tapTag("pro-group-mask-create")
                rule.waitUntil(15_000) { group()?.mask != null }
                val masked = requireNotNull(group()?.mask)
                assertEquals(groupId, masked.groupId)
                tapTag("pro-group-mask-paint")

                val buildUp = rule.onNodeWithTag("pro-mask-flow-build-up")
                buildUp.onParent().performScrollTo()
                val flowBounds = buildUp.performScrollTo().assertIsDisplayed().assertIsEnabled()
                    .fetchSemanticsNode().boundsInRoot
                assertTrue("Build up must keep a usable touch target",
                    flowBounds.width + 1f >= 48f * density.density && flowBounds.height + 1f >= 48f * density.density)
                chooseMaskBuildUp()
                val beforeStroke = rule.runOnIdle { fixture.session.value.history }
                dab(.5f, .5f)
                rule.waitUntil(15_000) {
                    group()?.mask?.coverage?.strokes?.size == 1 &&
                        fixture.session.value.history.undo.size == beforeStroke.undo.size + 1
                }
                val authored = rule.runOnIdle {
                    val currentGroup = requireNotNull(group())
                    val currentMask = requireNotNull(currentGroup.mask)
                    val stroke = currentMask.coverage.strokes.single()
                    assertEquals(groupId, currentGroup.id)
                    assertEquals(masked.id, currentMask.id)
                    assertEquals(50, stroke.flowPercent)
                    assertEquals(0, stroke.target)
                    assertEquals(leaves, fixture.document.value.layers)
                    assertEquals(leaves.map { it.layerId }, currentGroup.children.map { it.id })
                    fixture.document.value to fixture.session.value.history
                }

                tapTag("pro-group-mask-paint")
                rule.onNodeWithTag("pro-mask-flow-build-up").assertDoesNotExist()
                rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
                rule.onNodeWithText("Unsaved Pro changes", substring = false).assertIsDisplayed()
                rule.onNode(hasText("Cancel", substring = false) and hasAnyAncestor(isDialog()))
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                rule.runOnIdle {
                    assertEquals(0, fixture.departures)
                    assertEquals(authored, fixture.document.value to fixture.session.value.history)
                }

                option("Save project")
                rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(fixture.name)
                rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                rule.waitUntil(15_000) { fixture.session.value.saveTarget.savedRef?.name == fixture.name }
                assertEquals(authored.first, ProStore.loadNamed(fixture.context, fixture.name)?.content?.document)
                rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
                rule.waitUntil(15_000) { fixture.departures == 1 }
                rule.onNodeWithText("Unsaved Pro changes", substring = false).assertDoesNotExist()
                assertArrayEquals(lowerBytes, bytes(fixture.source))
                assertArrayEquals(upperBytes, bytes(upper))
            }
        }

    @Test fun groupMaskBrushSoftnessIsOwnedAndReopensWithTheSameAlpha() =
        withOwnedMaskFlowFiles("group-mask-softness-") { pngOutput, sourcePhoto ->
            withFixture(ownedOutput = pngOutput, ownedSource = sourcePhoto(Color.BLUE), narrowLargeText = true) { fixture ->
                val lowerBytes = bytes(fixture.source)
                val upper = sourcePhoto(Color.argb(128, 255, 0, 0))
                val upperBytes = bytes(upper)
                option("New Photo")
                rule.waitUntil(15_000) { fixture.document.value.layers.singleOrNull()?.uri == fixture.source.toString() }
                waitForEditableCanvas()
                val host = rule.onNodeWithTag("narrow-pro-mask-host").assertIsDisplayed().fetchSemanticsNode()
                assertEquals(2f, host.layoutInfo.density.fontScale, 0f)
                assertEquals(320f * host.layoutInfo.density.density, host.boundsInRoot.width, 1f)
                rule.runOnIdle { fixture.nextPhoto = upper }
                rule.openProTool("Layers")
                tapText("+ Add layer", scroll = true)
                tapText("Add Photo", scroll = true)
                rule.waitUntil(15_000) { fixture.document.value.layers.size == 2 }
                waitForEditableCanvas()
                rule.runOnIdle {
                    assertEquals(listOf(fixture.source), fixture.chosenPhotos)
                    assertEquals(listOf(upper), fixture.chosenMultiplePhotos)
                }
                tapTag("pro-group-select")
                tapTag("pro-layer-1")
                tapTag("pro-layer-0")
                tapTag("pro-group-create")
                fun group() = fixture.document.value.layerTree?.roots?.singleOrNull() as? ProLayerNode.Group
                rule.waitUntil(15_000) { group() != null }
                val owner = requireNotNull(group())
                fun groupMask() = requireNotNull(group()?.mask)
                rule.openProTool("Mask")
                tapTag("pro-group-mask-create")
                rule.waitUntil(15_000) { group()?.mask != null }
                val baseline = rule.runOnIdle { fixture.document.value to fixture.session.value.history }
                val oldWire = ProStore.encode(baseline.first)
                val version = JSONObject(oldWire).getInt("version")
                val maskId = groupMask().id
                val removeMask = rule.onNodeWithTag("pro-group-mask-remove").performScrollTo()
                    .assertIsDisplayed().assertIsEnabled()
                val retainedRemove = requireNotNull(removeMask.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                option("Help")
                rule.onNodeWithText("Photo Pro help").assertIsDisplayed()
                rule.runOnIdle {
                    retainedRemove()
                    assertEquals(baseline, fixture.document.value to fixture.session.value.history)
                }
                tapText("Close")
                removeMask.performScrollTo().assertIsDisplayed().assertIsEnabled()
                rule.runOnIdle {
                    retainedRemove()
                    assertEquals(baseline, fixture.document.value to fixture.session.value.history)
                }
                tapTag("pro-group-mask-paint")

                fun slider(label: String) = rule.onNodeWithContentDescription("Adjust $label", substring = false)
                    .performScrollTo().assertIsDisplayed().assertIsEnabled()
                fun chooseBrushMode(mode: String) {
                    val action = rule.onNodeWithTag("pro-group-mask-paint-$mode")
                    // The brush row scrolls horizontally inside the vertically scrolling Mask deck.
                    action.onParent().performScrollTo()
                    action.performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    action.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Selected"))
                }
                chooseBrushMode("partial")
                slider("Brush coverage")
                val buildUp = rule.onNodeWithTag("pro-mask-flow-build-up")
                buildUp.onParent().performScrollTo()
                buildUp.performScrollTo().assertIsDisplayed().assertIsEnabled()
                rule.onNodeWithTag("pro-group-mask-pen-pressure").performScrollTo().assertIsDisplayed().assertIsEnabled()
                chooseBrushMode("conceal")
                slider("Brush size").performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(12.5f)) }
                slider("Brush softness").performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(50f)) }
                rule.runOnIdle {
                    assertEquals(baseline, fixture.document.value to fixture.session.value.history)
                }

                fun purple(color: Int): Boolean = Color.alpha(color) == 255 && Color.red(color) in 125..131 &&
                    Color.green(color) == 0 && Color.blue(color) in 124..130

                awaitCanvasSamples { middle, outside -> purple(middle) && purple(outside) }
                canvas.performTouchInput {
                    val edge = minOf(width, height).toFloat()
                    down(center)
                    moveTo(center + Offset(.14f * edge, 0f), delayMillis = 100)
                }
                awaitCanvasSamples { middle, outside -> !purple(middle) && purple(outside) }
                canvas.performTouchInput { cancel() }
                awaitCanvasSamples { middle, outside -> purple(middle) && purple(outside) }
                rule.runOnIdle {
                    assertEquals(baseline, fixture.document.value to fixture.session.value.history)
                    assertEquals(oldWire, ProStore.encode(fixture.document.value))
                }

                dab(.5f, .5f)
                rule.waitUntil(15_000) { groupMask().coverage.strokes.size == 1 }
                val edited = rule.runOnIdle {
                    assertEquals(owner.id, group()?.id)
                    assertEquals(owner.children, group()?.children)
                    assertEquals(maskId, groupMask().id)
                    assertEquals(baseline.first.layers, fixture.document.value.layers)
                    assertEquals(baseline.second.undo.size + 1, fixture.session.value.history.undo.size)
                    assertEquals(baseline.first, fixture.session.value.history.undo.last().document)
                    fixture.document.value
                }
                val stroke = groupMask().coverage.strokes.single()
                assertEquals(0, stroke.target)
                assertEquals(.125f, stroke.radius, 0f)
                assertEquals(.5f, stroke.hardness, 0f)
                assertNull(stroke.flowPercent)
                assertNull(stroke.pressureSamples)
                val point = stroke.points.single()
                assertTrue(point.x in .49f..0.51f && point.y in .49f..0.51f)
                verifyMaskUndo(fixture, edited) { fixture.document.value == baseline.first }
                verifyMaskNamedExport(fixture, edited, pngOutput, expectedVersion = version) { image ->
                    assertEquals(64, image.width)
                    assertEquals(64, image.height)
                    var core = 0
                    var annulus = 0
                    var exterior = 0
                    for (y in 0 until 64) for (x in 0 until 64) {
                        // Radius is eight source pixels. The half-hard dab keeps a linear
                        // falloff from four to eight pixels at each pixel's full-size center.
                        val distance = hypot(x + .5 - point.x * 64.0, y + .5 - point.y * 64.0)
                        val expected = (255.0 * ((distance - 4.0) / 4.0).coerceIn(0.0, 1.0)).roundToInt()
                        val pixel = image.getPixel(x, y)
                        assertEquals("Alpha at ($x,$y)", expected, Color.alpha(pixel))
                        when (expected) {
                            0 -> core++
                            255 -> {
                                exterior++
                                assertTrue("Composited color at ($x,$y)", purple(pixel))
                            }
                            else -> annulus++
                        }
                    }
                    assertTrue(core > 0 && annulus > 0 && exterior > 0)
                }
                assertArrayEquals(lowerBytes, bytes(fixture.source))
                assertArrayEquals(upperBytes, bytes(upper))
            }
        }

    @Test fun groupMaskFlowAccumulatesOnTheCompositedGroupAndSurvivesNamedReopen() =
        withOwnedMaskFlowFiles("group-mask-flow-") { pngOutput, sourcePhoto ->
            withFixture(ownedOutput = pngOutput, ownedSource = sourcePhoto(Color.BLUE)) { fixture ->
                val red = sourcePhoto(Color.argb(128, 255, 0, 0))
                val redBytes = bytes(red)
                option("New Photo")
                rule.waitUntil(15_000) { fixture.document.value.layers.singleOrNull()?.uri == fixture.source.toString() }
                waitForEditableCanvas()
                rule.runOnIdle { fixture.nextPhoto = red }
                rule.openProTool("Layers")
                tapText("+ Add layer", scroll = true)
                tapText("Add Photo", scroll = true)
                rule.waitUntil(15_000) { fixture.document.value.layers.size == 2 }
                waitForEditableCanvas()
                rule.runOnIdle {
                    assertEquals(listOf(fixture.source), fixture.chosenPhotos)
                    assertEquals(listOf(red), fixture.chosenMultiplePhotos)
                }
                tapTag("pro-group-select")
                tapTag("pro-layer-1")
                tapTag("pro-layer-0")
                tapTag("pro-group-create")
                rule.waitUntil(15_000) { fixture.document.value.layerTree?.roots?.singleOrNull() is ProLayerNode.Group }
                fun group() = requireNotNull(fixture.document.value.layerTree).roots.single() as ProLayerNode.Group
                fun groupMask() = requireNotNull(group().mask)
                rule.openProTool("Mask")
                tapTag("pro-group-mask-create")
                rule.waitUntil(15_000) { group().mask != null }
                tapTag("pro-group-mask-paint")
                rule.onNodeWithContentDescription("Adjust Brush size", substring = false)
                    .performScrollTo().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { update -> assertTrue(update(12.5f)) }
                val initial = rule.runOnIdle { fixture.document.value to fixture.session.value.history }
                val maskId = groupMask().id
                chooseMaskBuildUp()
                paintFlowSamples { count ->
                    groupMask().coverage.strokes.size == count &&
                        fixture.session.value.history.undo.size == initial.second.undo.size + count
                }
                val authored = rule.runOnIdle {
                    assertEquals(initial.first.layers, fixture.document.value.layers)
                    assertEquals(maskId, groupMask().id)
                    assertEquals(listOf(50, 50), groupMask().coverage.strokes.map { it.flowPercent })
                    assertTrue(groupMask().coverage.strokes.all { it.target == 0 && it.opacityPercent == 100 })
                    fixture.document.value
                }
                val wire = JSONObject(ProStore.encode(authored))
                assertEquals(72, wire.getInt("version"))
                val maskWire = wire.getJSONArray("layerTree").getJSONObject(0).getJSONObject("mask")
                assertEquals(4, maskWire.getInt("version"))
                assertEquals(authored, ProStore.decode(wire.toString()))
                maskWire.put("version", 3)
                assertNull(ProStore.decode(wire.toString()))
                verifyMaskUndo(fixture, authored) { groupMask().coverage.strokes.size == 1 }
                verifyMaskNamedExport(fixture, authored, pngOutput) { image ->
                    // The two source layers compose to opaque purple, then one and four dabs
                    // leave 255 * .5 and 255 * .5^4 of that composited group's alpha.
                    assertEquals(128, Color.alpha(image.getPixel(18, 32)))
                    assertEquals(16, Color.alpha(image.getPixel(42, 32)))
                    val outside = image.getPixel(32, 53)
                    assertEquals(255, Color.alpha(outside))
                    assertTrue(Color.red(outside) in 125..131)
                    assertEquals(0, Color.green(outside))
                    assertTrue(Color.blue(outside) in 124..130)
                }
                assertArrayEquals(redBytes, bytes(red))
            }
        }

    @Test fun filterMaskFlowAccumulatesSelectedEffectCoverageAndSurvivesNamedReopen() =
        withOwnedMaskFlowFiles("filter-mask-flow-") { pngOutput, sourcePhoto ->
            withFixture(ownedOutput = pngOutput, ownedSource = sourcePhoto(Color.BLUE)) { fixture ->
                option("New Photo")
                rule.waitUntil(15_000) { fixture.document.value.layers.singleOrNull()?.uri == fixture.source.toString() }
                waitForEditableCanvas()
                rule.runOnIdle { assertEquals(listOf(fixture.source), fixture.chosenPhotos) }
                rule.openProTool("Effects")
                tapTag("pro-ordered-effects-open")
                tapTag("pro-effects-add")
                tapTag("pro-effects-add-threshold")
                setProgress("pro-effects-amount", .75f)
                fun effect() = requireNotNull(fixture.document.value.layers.single().effectStack).effects.single()
                rule.waitUntil(15_000) { effect().amount == .75f }
                tapTag("pro-effect-mask-open")
                rule.waitUntil(15_000) { effect().paintedMask != null }
                fun filterMask() = requireNotNull(effect().paintedMask)
                setProgress("pro-effect-mask-radius", .125f)
                setProgress("pro-effect-mask-softness", .5f)
                setProgress("pro-effect-mask-softness", 0f)
                val initial = rule.runOnIdle { effect() to fixture.session.value.history }
                chooseMaskBuildUp()
                paintFlowSamples { count ->
                    filterMask().coverage.strokes.size == count &&
                        fixture.session.value.history.undo.size == initial.second.undo.size + count
                }
                val authored = rule.runOnIdle {
                    assertEquals(initial.first, effect().copy(paintedMask = initial.first.paintedMask))
                    assertEquals(listOf(50, 50), filterMask().coverage.strokes.map { it.flowPercent })
                    assertTrue(filterMask().coverage.strokes.all { it.target == 0 && it.hardness == 1f && it.radius == .125f })
                    assertNull(fixture.document.value.layers.single().paintedMask)
                    fixture.document.value
                }
                val wire = JSONObject(ProStore.encode(authored))
                assertEquals(72, wire.getInt("version"))
                assertEquals(authored, ProStore.decode(wire.toString()))
                wire.put("version", 71)
                assertNull(ProStore.decode(wire.toString()))
                tapTag("pro-effect-mask-view-mask_only")
                rule.waitUntil(15_000) {
                    val image = canvas.captureToImage().asAndroidBitmap()
                    try {
                        val edge = minOf(image.width, image.height)
                        fun gray(x: Int) = image.getPixel(image.width / 2 + (x - 32) * edge / 64, image.height / 2)
                        gray(18) == Color.rgb(128, 128, 128) &&
                            gray(42) == Color.rgb(16, 16, 16) && gray(56) == Color.WHITE
                    } finally {
                        image.recycle()
                    }
                }
                verifyMaskUndo(fixture, authored) { filterMask().coverage.strokes.size == 1 }
                verifyMaskNamedExport(fixture, authored, pngOutput) { image ->
                    // A fully applied threshold is black. The complementary blue values
                    // show one and four half-strength dabs without altering the source alpha.
                    for ((x, y, blue) in listOf(Triple(18, 32, 127), Triple(42, 32, 239), Triple(32, 53, 0))) {
                        val pixel = image.getPixel(x, y)
                        assertEquals(255, Color.alpha(pixel))
                        assertEquals(0, Color.red(pixel))
                        assertEquals(0, Color.green(pixel))
                        assertTrue("Wrong blue at ($x,$y): expected $blue, got ${Color.blue(pixel)}",
                            kotlin.math.abs(Color.blue(pixel) - blue) <= 1)
                    }
                }
            }
        }

    @Test fun groupPressureUsesOnlyTheGroupMaskAndSurvivesUndoAndNamedOpen() = withFixture { fixture ->
        val blueBytes = bytes(fixture.source)
        val red = media("gz-group-pressure-upper") { stream ->
            val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.argb(128, 255, 0, 0))
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
            } finally {
                bitmap.recycle()
            }
        }.also { fixture.additionalMedia += it }
        val redBytes = bytes(red)
        option("New Photo")
        rule.waitUntil(15_000) { fixture.document.value.layers.size == 1 }
        waitForEditableCanvas()
        rule.runOnIdle { fixture.nextPhoto = red }
        rule.openProTool("Layers")
        tapText("+ Add layer", scroll = true)
        tapText("Add Photo", scroll = true)
        rule.waitUntil(15_000) { fixture.document.value.layers.size == 2 }
        waitForEditableCanvas()
        rule.runOnIdle {
            assertEquals(listOf(fixture.source), fixture.chosenPhotos)
            assertEquals(listOf(red), fixture.chosenMultiplePhotos)
        }
        tapTag("pro-group-select")
        tapTag("pro-layer-1")
        tapTag("pro-layer-0")
        tapTag("pro-group-create")
        rule.waitUntil(15_000) { fixture.document.value.layerTree?.roots?.singleOrNull() is ProLayerNode.Group }

        fun group(document: ProDocument = fixture.document.value) =
            requireNotNull(document.layerTree).roots.single() as ProLayerNode.Group
        fun groupMask() = requireNotNull(group().mask)

        rule.openProTool("Mask")
        tapTag("pro-group-mask-create")
        rule.waitUntil(15_000) { group().mask != null }
        tapTag("pro-group-mask-paint")
        rule.onNodeWithTag("pro-group-mask-pen-pressure").assertIsNotSelected()
        val created = rule.runOnIdle { fixture.document.value to fixture.session.value }
        fun awaitStroke(count: Int) {
            rule.waitUntil(15_000) {
                groupMask().coverage.strokes.size == count &&
                    fixture.session.value.history.undo.size == created.second.history.undo.size + count
            }
        }

        stylus(listOf(Triple(.50f, .80f, 64)))
        awaitStroke(1)
        assertNull(groupMask().coverage.strokes.single().pressureSamples)
        val ordinary = fixture.document.value
        assertEquals(13, JSONObject(ProStore.encode(ordinary)).getInt("version"))

        tapTag("pro-group-mask-pen-pressure")
        rule.onNodeWithTag("pro-group-mask-pen-pressure").assertIsSelected()
        val beforeZero = rule.runOnIdle { fixture.document.value to fixture.session.value.history }
        stylus(listOf(Triple(.14f, .14f, 0)))
        rule.runOnIdle { assertEquals(beforeZero, fixture.document.value to fixture.session.value.history) }
        stylus(listOf(
            Triple(.16f, .50f, 64), Triple(.34f, .50f, 64),
            Triple(.66f, .50f, 192), Triple(.84f, .50f, 192)
        ))
        awaitStroke(2)
        val pressure = requireNotNull(groupMask().coverage.strokes[1].pressureSamples)
        assertEquals(64, pressure.first())
        assertEquals(192, pressure.last())
        assertEquals(ordinary, fixture.session.value.history.undo.last().document)

        dab(.50f, .25f)
        awaitStroke(3)
        assertNull(groupMask().coverage.strokes.last().pressureSamples)
        stylus(listOf(Triple(.25f, .25f, 255)))
        awaitStroke(4)
        assertNull(groupMask().coverage.strokes.last().pressureSamples)
        val beforeRaised = rule.runOnIdle { fixture.document.value to fixture.session.value }
        val area = canvas.fetchSemanticsNode().boundsInRoot
        assertTrue(android.view.ViewConfiguration.get(rule.activity).scaledTouchSlop > 1)
        val onePixel = 1f / minOf(area.width, area.height)
        stylus(listOf(Triple(.80f, .25f, 0), Triple(.80f + onePixel, .25f, 192)))
        awaitStroke(5)
        val raised = groupMask().coverage.strokes.last()
        assertEquals(1, raised.points.size)
        assertEquals(listOf(192), raised.pressureSamples)
        val authored = rule.runOnIdle { fixture.document.value to fixture.session.value }
        assertEquals(beforeRaised.first, authored.second.history.undo.last().document)
        assertEquals(created.first.layers, authored.first.layers)
        assertEquals(created.second.sourceRevision, authored.second.sourceRevision)
        assertEquals(group(created.first).id, group(authored.first).id)
        assertEquals(group(created.first).mask?.id, groupMask().id)
        assertEquals(ProPixelSize(64, 64), groupMask().artboard)
        assertEquals(58, JSONObject(ProStore.encode(authored.first)).getInt("version"))

        fun history(description: String) {
            rule.onNodeWithContentDescription(description, substring = false)
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }
        fun separateOutput() {
            val uri = media("gz-group-pressure-output") { it.write(byteArrayOf(31, 47, 59, 71)) }
                .also { fixture.additionalMedia += it }
            rule.runOnIdle { fixture.nextOutput = uri }
        }
        fun verify(bitmap: Bitmap, raisedAlpha: Int) {
            // The upper half-alpha red and opaque lower blue first compose to one opaque purple.
            // Group-mask alpha is applied once after that compositing.
            for ((x, y, alpha) in listOf(
                Triple(16, 32, 191), Triple(48, 32, 63), Triple(51, 16, raisedAlpha), Triple(9, 9, 255),
                Triple(32, 51, 0), Triple(32, 16, 0), Triple(16, 16, 0)
            )) {
                val actual = bitmap.getPixel(x, y)
                assertTrue("Wrong alpha at ($x,$y): expected $alpha, got ${Color.alpha(actual)}",
                    kotlin.math.abs(Color.alpha(actual) - alpha) <= if (alpha in 1..254) 1 else 0)
                if (alpha > 0) {
                    assertTrue(kotlin.math.abs(Color.red(actual) - 128) <= 3)
                    assertEquals(0, Color.green(actual))
                    assertTrue(kotlin.math.abs(Color.blue(actual) - 127) <= 3)
                }
            }
        }

        history("Undo")
        rule.waitUntil(15_000) { fixture.document.value == beforeRaised.first }
        exportPng(fixture, awaitPublication = true) { verify(it, 255) }
        history("Redo")
        rule.waitUntil(15_000) { fixture.document.value == authored.first }
        separateOutput()
        var pixels = IntArray(0)
        exportPng(fixture, choosePng = false, awaitPublication = true) { bitmap ->
            verify(bitmap, 63)
            pixels = bitmapPixels(bitmap)
        }

        option("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(fixture.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { fixture.session.value.saveTarget.savedRef?.name == fixture.name }
        val saved = requireNotNull(ProStore.loadNamed(fixture.context, fixture.name))
        assertEquals(authored.first, saved.content.document)
        rule.runOnIdle {
            fixture.document.value = ProDocument()
            fixture.session.value = ProWorkspaceSession()
            fixture.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(fixture.name, scroll = true)
        rule.waitUntil(15_000) {
            fixture.document.value == authored.first && fixture.session.value.saveTarget.savedRef == saved.project
        }
        assertEquals(pressure, groupMask().coverage.strokes[1].pressureSamples)
        assertEquals(listOf(192), groupMask().coverage.strokes.last().pressureSamples)
        separateOutput()
        exportPng(fixture, awaitPublication = true) { bitmap ->
            verify(bitmap, 63)
            assertArrayEquals(pixels, bitmapPixels(bitmap))
        }
        assertArrayEquals(blueBytes, bytes(fixture.source))
        assertArrayEquals(redBytes, bytes(red))
    }

    @Test fun filterPressureOnlyChangesTheSelectedEffectAndSurvivesNamedOpen() = withFixture { fixture ->
        val originalBytes = bytes(fixture.source)
        option("New Photo")
        rule.waitUntil(15_000) { fixture.document.value.layers.singleOrNull()?.uri == fixture.source.toString() }
        waitForEditableCanvas()
        rule.openProTool("Effects")
        tapTag("pro-ordered-effects-open")
        tapTag("pro-effects-add")
        tapTag("pro-effects-add-threshold")
        setProgress("pro-effects-amount", .75f)
        rule.waitUntil(15_000) {
            fixture.document.value.layers.single().effectStack?.effects?.singleOrNull()?.amount == .75f
        }
        tapTag("pro-effect-mask-open")
        fun effect(document: ProDocument = fixture.document.value) =
            requireNotNull(document.layers.single().effectStack).effects.single()
        fun mask() = requireNotNull(effect().paintedMask)
        rule.waitUntil(15_000) { effect().paintedMask != null }
        rule.onNodeWithTag("pro-effect-mask-pen-pressure").assertIsNotSelected()
        val created = rule.runOnIdle { fixture.document.value to fixture.session.value }
        assertEquals(ProPixelEffect.THRESHOLD, effect().kind)
        fun awaitStrokes(count: Int) = rule.waitUntil(15_000) {
            mask().coverage.strokes.size == count &&
                fixture.session.value.history.undo.size == created.second.history.undo.size + count
        }

        stylus(listOf(Triple(.50f, .80f, 64)))
        awaitStrokes(1)
        assertNull(mask().coverage.strokes.single().pressureSamples)
        val legacyVersion = JSONObject(ProStore.encode(fixture.document.value)).getInt("version")
        assertTrue(legacyVersion < 60)
        tapTag("pro-effect-mask-pen-pressure")
        rule.onNodeWithTag("pro-effect-mask-pen-pressure").assertIsSelected()
        val beforeZero = rule.runOnIdle { fixture.document.value to fixture.session.value.history }
        stylus(listOf(Triple(.13f, .15f, 0)))
        rule.runOnIdle { assertEquals(beforeZero, fixture.document.value to fixture.session.value.history) }
        stylus(listOf(
            Triple(.16f, .50f, 64), Triple(.34f, .50f, 64),
            Triple(.66f, .50f, 192), Triple(.84f, .50f, 192)
        ))
        awaitStrokes(2)
        val pressure = requireNotNull(mask().coverage.strokes.last().pressureSamples)
        assertEquals(64, pressure.first())
        assertEquals(192, pressure.last())
        assertEquals(beforeZero.first, fixture.session.value.history.undo.last().document)

        val area = canvas.fetchSemanticsNode().boundsInRoot
        assertTrue(android.view.ViewConfiguration.get(rule.activity).scaledTouchSlop > 1)
        val onePixel = 1f / minOf(area.width, area.height)
        stylus(listOf(Triple(.80f, .25f, 0), Triple(.80f + onePixel, .25f, 192)))
        awaitStrokes(3)
        assertEquals(listOf(192), mask().coverage.strokes.last().pressureSamples)
        val authored = rule.runOnIdle { fixture.document.value to fixture.session.value }
        assertEquals(created.second.sourceRevision, authored.second.sourceRevision)
        val baselineEffect = effect(created.first)
        assertEquals(baselineEffect, effect().copy(paintedMask = baselineEffect.paintedMask))
        assertNull(authored.first.layers.single().paintedMask)
        val wire = ProStore.encode(authored.first)
        assertEquals(60, JSONObject(wire).getInt("version"))
        assertEquals(authored.first, ProStore.decode(wire))
        assertNull(ProStore.decode(JSONObject(wire).put("version", legacyVersion).toString()))
        assertNull(ProStore.decode(JSONObject(ProStore.encode(beforeZero.first)).put("version", 60).toString()))
        val oversize = JSONObject(wire)
        // Keep the owner and encoded pressure samples exact. This one physical stroke
        // exceeds its replay budget even though the rest of the document fits.
        oversize.getJSONArray("layers").getJSONObject(0).getJSONObject("effectStack")
            .getJSONArray("instances").getJSONObject(0).getJSONObject("filterMask")
            .getJSONArray("strokes").getJSONObject(1).put("radius", .00002)
        assertNull(ProStore.decode(oversize.toString()))

        fun history(description: String) {
            rule.onNodeWithContentDescription(description, substring = false)
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }
        history("Undo")
        rule.waitUntil(15_000) {
            mask().coverage.strokes.size == 2 && fixture.session.value.history.redo.isNotEmpty()
        }
        history("Redo")
        rule.waitUntil(15_000) { fixture.document.value == authored.first && fixture.session.value.history.redo.isEmpty() }

        fun verify(bitmap: Bitmap) {
            // Threshold is black at this value. Conceal mixes it with the exact opaque blue input.
            for ((x, y, blue) in listOf(
                Triple(16, 32, 64), Triple(48, 32, 192), Triple(51, 16, 192), Triple(9, 9, 0), Triple(32, 51, 255)
            )) {
                val pixel = bitmap.getPixel(x, y)
                assertEquals(255, Color.alpha(pixel))
                assertEquals(0, Color.red(pixel))
                assertEquals(0, Color.green(pixel))
                assertTrue("Wrong pressure result at ($x,$y): expected $blue, got ${Color.blue(pixel)}",
                    kotlin.math.abs(Color.blue(pixel) - blue) <= 1)
            }
        }
        var expectedPixels = IntArray(0)
        exportPng(fixture, awaitPublication = true) {
            verify(it)
            expectedPixels = bitmapPixels(it)
        }

        option("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(fixture.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { fixture.session.value.saveTarget.savedRef?.name == fixture.name }
        val saved = requireNotNull(ProStore.loadNamed(fixture.context, fixture.name))
        assertEquals(authored.first, saved.content.document)
        rule.runOnIdle {
            fixture.document.value = ProDocument()
            fixture.session.value = ProWorkspaceSession()
            fixture.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(fixture.name, scroll = true)
        rule.waitUntil(15_000) {
            fixture.document.value == authored.first && fixture.session.value.saveTarget.savedRef == saved.project
        }
        val output = media("gz-filter-pressure-output") { it.write(byteArrayOf(31, 47, 59, 71)) }
            .also { fixture.additionalMedia += it }
        rule.runOnIdle { fixture.nextOutput = output }
        exportPng(fixture, awaitPublication = true) {
            verify(it)
            assertArrayEquals(expectedPixels, bitmapPixels(it))
        }
        assertArrayEquals(originalBytes, bytes(fixture.source))
    }

    private fun stylus(samples: List<Triple<Float, Float, Int>>) {
        val area = canvas.fetchSemanticsNode().boundsInRoot
        val edge = minOf(area.width, area.height)
        val origin = rule.runOnIdle {
            IntArray(2).also {
                rule.activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0).getLocationInWindow(it)
            }
        }
        val start = (SystemClock.uptimeMillis() - samples.size * 24L).coerceAtLeast(0L)
        var eventIndex = 0
        fun dispatch(action: Int, sample: Triple<Float, Float, Int>) {
            val (x, y, pressure) = sample
            val eventTime = start + eventIndex++ * 24L
            rule.runOnIdle {
                val properties = MotionEvent.PointerProperties().apply {
                    id = 0
                    toolType = MotionEvent.TOOL_TYPE_STYLUS
                }
                val coordinates = MotionEvent.PointerCoords().apply {
                    this.x = origin[0] + area.center.x + (x - .5f) * edge
                    this.y = origin[1] + area.center.y + (y - .5f) * edge
                    this.pressure = if (action == MotionEvent.ACTION_UP) 0f else pressure / 255f
                    size = 1f
                }
                val event = MotionEvent.obtain(start, eventTime, action, 1, arrayOf(properties),
                    arrayOf(coordinates), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
                try { assertTrue(rule.activity.dispatchTouchEvent(event)) } finally { event.recycle() }
            }
        }
        dispatch(MotionEvent.ACTION_DOWN, samples.first())
        for (sample in samples.drop(1)) dispatch(MotionEvent.ACTION_MOVE, sample)
        dispatch(MotionEvent.ACTION_UP, samples.last())
    }

    private fun withOwnedMaskFlowFiles(prefix: String, test: (() -> Uri, (Int) -> Uri) -> Unit) {
        val activity = rule.activity
        val root = File(activity.filesDir, "collage-package-sources-v1")
        check(root.mkdirs() || root.isDirectory)
        val folder = Files.createTempDirectory(root.toPath(), prefix).toFile()
        fun providerUri(file: File): Uri =
            FileProvider.getUriForFile(activity, activity.packageName + ".nativework", file)

        fun pngOutput(): Uri {
            val file = File.createTempFile("gz-flow-output-", ".png", folder)
            file.writeBytes(byteArrayOf(31, 47, 59, 71))
            return providerUri(file)
        }

        fun sourcePhoto(color: Int): Uri {
            val file = File.createTempFile("gz-flow-source-", ".png", folder)
            val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(color)
                file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                bitmap.recycle()
            }
            return providerUri(file)
        }

        Closeable { check(folder.deleteRecursively()) { "Could not remove owned mask-flow PNG files." } }.use {
            test(::pngOutput, ::sourcePhoto)
        }
    }

    private fun chooseMaskBuildUp() {
        val buildUp = rule.onNodeWithTag("pro-mask-flow-build-up")
        // Scroll the deck to the horizontal choice row before scrolling within that row.
        buildUp.onParent().performScrollTo()
        rule.onNodeWithTag("pro-mask-flow-continuous").performScrollTo().assertIsDisplayed().assertIsSelected()
        tapTag("pro-mask-flow-build-up")
        setProgress("pro-mask-brush-flow", 75f)
        setProgress("pro-mask-brush-flow", 50f)
    }

    private fun paintFlowSamples(isCommitted: (Int) -> Boolean) {
        dab(18f / 64, .5f)
        rule.waitUntil(15_000) { isCommitted(1) }
        canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            swipe(center + Offset((38f / 64 - .5f) * edge, 0f),
                center + Offset((47f / 64 - .5f) * edge, 0f), durationMillis = 320)
        }
        rule.waitUntil(15_000) { isCommitted(2) }
    }

    private fun verifyMaskUndo(fixture: Fixture, edited: ProDocument, isUndone: () -> Boolean) {
        rule.onNodeWithContentDescription("Undo", substring = false)
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { isUndone() && fixture.session.value.history.redo.isNotEmpty() }
        rule.onNodeWithContentDescription("Redo", substring = false)
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { fixture.document.value == edited && fixture.session.value.history.redo.isEmpty() }
    }

    private fun verifyMaskNamedExport(
        fixture: Fixture, edited: ProDocument, newOutput: () -> Uri, expectedVersion: Int = 72,
        verify: (Bitmap) -> Unit
    ) {
        var firstPixels = IntArray(0)
        exportPng(fixture, awaitPublication = true) {
            verify(it)
            firstPixels = bitmapPixels(it)
        }
        option("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(fixture.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { fixture.session.value.saveTarget.savedRef?.name == fixture.name }
        val saved = requireNotNull(ProStore.loadNamed(fixture.context, fixture.name))
        assertEquals(edited, saved.content.document)
        assertEquals(expectedVersion, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
        rule.runOnIdle {
            fixture.document.value = ProDocument()
            fixture.session.value = ProWorkspaceSession()
            fixture.generation.intValue++
            fixture.nextOutput = newOutput()
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(fixture.name, scroll = true)
        rule.waitUntil(15_000) {
            fixture.document.value == edited && fixture.session.value.saveTarget.savedRef == saved.project
        }
        exportPng(fixture, awaitPublication = true) {
            verify(it)
            assertArrayEquals(firstPixels, bitmapPixels(it))
        }
    }

    private fun createMask(fixture: Fixture): ProPaintedMask {
        option("New Photo")
        rule.waitUntil(15_000) { fixture.document.value.layers.singleOrNull()?.uri == fixture.source.toString() }
        waitForEditableCanvas()
        rule.openProTool("Mask")
        tapTag("pro-mask-create")
        rule.waitUntil(15_000) { fixture.document.value.layers.single().paintedMask != null }
        rule.onNodeWithTag("pro-mask-target-mask").assertIsSelected()
        return rule.runOnIdle {
            val layer = fixture.document.value.layers.single()
            val mask = requireNotNull(layer.paintedMask)
            assertEquals(layer.layerId, mask.layerId)
            assertEquals(layer.nativePlacementId, mask.placementId)
            assertEquals(layer.sourceSize, mask.source.size)
            assertTrue(mask.coverage.strokes.isEmpty())
            mask
        }
    }

    private fun waitForEditableCanvas() {
        rule.waitUntil(15_000) {
            rule.onAllNodesWithContentDescription("Pro editable composition", substring = false)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun mask(fixture: Fixture): ProPaintedMask =
        requireNotNull(fixture.document.value.layers.single().paintedMask)

    private fun dab(x: Float, y: Float) {
        canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            click(center + Offset((x - .5f) * edge, (y - .5f) * edge))
        }
    }

    private fun awaitCanvasSamples(assertion: (center: Int, outside: Int) -> Boolean) {
        rule.waitUntil(15_000) {
            val image = canvas.captureToImage().asAndroidBitmap()
            try {
                val edge = minOf(image.width, image.height)
                val p = image.getPixel(image.width / 2, image.height / 2)
                val q = image.getPixel(image.width / 2 - edge / 4, image.height / 2 + edge / 4)
                assertion(p, q)
            } finally {
                image.recycle()
            }
        }
    }

    private fun isBlue(color: Int): Boolean =
        Color.blue(color) >= 230 && Color.red(color) <= 24 && Color.green(color) <= 24

    private fun isDark(color: Int): Boolean =
        Color.red(color) <= 40 && Color.green(color) <= 40 && Color.blue(color) <= 40

    private fun setProgress(tag: String, value: Float) {
        rule.onNodeWithTag(tag).performScrollTo().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.SetProgress) { update -> assertTrue(update(value)) }
    }

    private fun option(label: String) {
        tapText("Options")
        tapText(label, scroll = true)
    }

    private fun tapText(label: String, scroll: Boolean = false) {
        val target = rule.onNodeWithText(label, substring = false)
        if (scroll) target.performScrollTo()
        target.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun tapMaskRowChoice(tag: String) {
        val choice = rule.onNodeWithTag(tag)
        // Mount the horizontally scrolling row within the vertical Mask deck before touching its chip.
        choice.onParent().performScrollTo()
        choice.performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
    }

    private fun tapTag(tag: String) {
        rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
    }

    private fun waitText(label: String, substring: Boolean = false) {
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun exportPng(
        fixture: Fixture, choosePng: Boolean = true, awaitPublication: Boolean = false,
        verify: (Bitmap) -> Unit
    ) {
        val output = rule.runOnIdle { fixture.nextOutput }
        option("Export image…")
        if (choosePng) {
            tapText("JPEG · JPG  ▾")
            tapText("PNG · Lossless")
        }
        tapText("Save PNG")
        if (awaitPublication) {
            val end = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
            val journal = PendingExportJournal(fixture.context.filesDir)
            // The previous successful export can leave the same notice visible.
            rule.waitUntil(15_000) {
                val current = runCatching { bytes(output) }.getOrNull()
                current != null && current.size > end.size && current.takeLast(end.size) == end &&
                    journal.read(ExportWorkspace.PRO) == null
            }
        }
        waitText("Exported 64 × 64.", substring = true)
        val bitmap = requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream))
        try {
            assertEquals(64, bitmap.width)
            assertEquals(64, bitmap.height)
            verify(bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    private fun withFixture(
        sourceColor: ((Int) -> Int)? = null, ownedOutput: (() -> Uri)? = null,
        ownedSource: Uri? = null, narrowLargeText: Boolean = false, test: (Fixture) -> Unit
    ) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-mask-gesture-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        val source = ownedSource ?: media("gz-mask-painted-source", pendingDownload = ownedOutput != null) { output ->
            val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            try {
                if (sourceColor == null) bitmap.eraseColor(Color.BLUE)
                else bitmap.setPixels(IntArray(64 * 64) { index -> sourceColor(index % 64) }, 0, 64, 0, 0, 64, 64)
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            } finally {
                bitmap.recycle()
            }
        }
        var output: Uri? = null
        var fixture: Fixture? = null
        try {
            val originalBytes = bytes(source)
            val destination = ownedOutput?.invoke()
                ?: media("gz-mask-painted-output") { it.write(byteArrayOf(31, 47, 59, 71)) }.also { output = it }
            val current = Fixture(context, source, destination, "Painted mask " + System.nanoTime().toString().takeLast(12))
            val picker = imageRoutes(current)
            fixture = current
            rule.setContent {
                if (current.mounted.value) key(current.generation.intValue) {
                    CompositionLocalProvider(LocalContext provides context, LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            val editor: @Composable () -> Unit = {
                                ProWorkspaceScreenContent(
                                    document = current.document.value, onDocument = { current.document.value = it },
                                    onBack = { current.departures++ }, onSwitch = {},
                                    session = current.session.value, onSession = { current.session.value = it }
                                )
                            }
                            if (narrowLargeText) {
                                val density = LocalDensity.current.density
                                CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 2f)) {
                                    Box(Modifier.requiredWidth(320.dp).testTag("narrow-pro-mask-host")) { editor() }
                                }
                            } else {
                                editor()
                            }
                        }
                    }
                }
            }
            test(current)
            assertArrayEquals(originalBytes, bytes(source))
        } finally {
            fixture?.let { owned ->
                rule.runOnIdle { owned.mounted.value = false }
                rule.waitForIdle()
                ProStore.delete(context, owned.name)
                owned.additionalMedia.forEach { resolver.delete(it, null, null) }
            }
            output?.let { resolver.delete(it, null, null) }
            if (ownedSource == null) resolver.delete(source, null, null)
            folder.deleteRecursively()
        }
    }

    private fun media(title: String, pendingDownload: Boolean = false, write: (OutputStream) -> Unit): Uri {
        val collection = if (pendingDownload) MediaStore.Downloads.EXTERNAL_CONTENT_URI
            else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val uri = requireNotNull(resolver.insert(collection, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "$title-${System.nanoTime()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use(write)
            if (!pendingDownload) assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))
            return uri
        } catch (error: Throwable) {
            resolver.delete(uri, null, null)
            throw error
        }
    }

    private fun bytes(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun imageRoutes(fixture: Fixture): ActivityResultRegistryOwner = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                if (contract is ActivityResultContracts.PickMultipleVisualMedia) {
                    check((input as PickVisualMediaRequest).mediaType == ActivityResultContracts.PickVisualMedia.ImageOnly)
                    val selected = fixture.nextPhoto.also { fixture.chosenMultiplePhotos += it }
                    dispatchResult(requestCode, Activity.RESULT_OK, Intent().apply {
                        clipData = ClipData.newRawUri("Group pressure source", selected)
                    })
                    return
                }
                val result = when (contract) {
                    is ActivityResultContracts.PickVisualMedia -> {
                        check((input as PickVisualMediaRequest).mediaType == ActivityResultContracts.PickVisualMedia.ImageOnly)
                        fixture.nextPhoto.also { fixture.chosenPhotos += it }
                    }
                    is ActivityResultContracts.StartActivityForResult -> {
                        val intent = input as Intent
                        check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png")
                        fixture.nextOutput
                    }
                    else -> error("Unexpected picker contract: $contract")
                }
                dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(result))
            }
        }
    }
}
