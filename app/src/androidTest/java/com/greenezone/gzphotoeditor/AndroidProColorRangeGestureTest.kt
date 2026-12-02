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
import android.provider.MediaStore
import android.util.Log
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProColorRangeOperation
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProSampledSelectionMetric
import com.greenezone.gzphotoeditor.editor.ProSampledSelectionMode
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProColorRangeGestureTest {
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
        var pickedMultiplePhotos = 0
        var outputPickers = 0
    }

    private data class Snapshot(val document: ProDocument, val session: ProWorkspaceSession) {
        val layer get() = document.layers.single()
        val mask get() = requireNotNull(layer.paintedMask)
        val range get() = requireNotNull(mask.colorRange)
    }

    @Test fun realColorRangeAddsSubtractsUpdatesThresholdAndReopensAsEditableMask() = withWork { work, owned ->
        val source = bytes(work.photo)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
        waitForEditableCanvas()
        val original = snapshot(work)
        assertEquals(Color.GREEN, canvasPixel(.75f, .25f))

        rule.openProTool("Select")
        tag("pro-color-range-open")
        waitText("Tap the photo to sample an area.")
        tolerance(0f)
        sample(.25f, .25f)
        waitText("1024 pixels selected · 1/8 samples")
        sample(.75f, .25f)
        waitText("3072 pixels selected · 2/8 samples")
        tapText("Subtract samples", scroll = true)
        sample(.75f, .75f)
        waitText("1024 pixels selected · 3/8 samples")
        val draft = snapshot(work)
        assertEquals(original.document, draft.document)
        assertEquals(original.session.history, draft.session.history)

        tapText("Result", scroll = true)
        rule.waitUntil(15_000) { canvasPixel(.25f, .25f) == Color.RED && canvasPixel(.75f, .25f) != Color.GREEN }
        tag("pro-color-range-apply")
        rule.waitUntil(15_000) { work.document.value.layers.single().paintedMask?.colorRange != null }
        val applied = snapshot(work)
        assertEquals(original.layer.layerId, applied.mask.layerId)
        assertEquals(original.layer.nativePlacementId, applied.mask.placementId)
        assertEquals(ProPixelSize(EDGE, EDGE), applied.mask.source.size)
        val sha = MessageDigest.getInstance("SHA-256").digest(source).joinToString("") { "%02x".format(it) }
        assertEquals(sha, applied.mask.source.sha256)
        assertEquals(source.size.toLong(), applied.mask.source.bytes)
        assertEquals(0, applied.range.settings.tolerance)
        assertEquals(listOf(ProColorRangeOperation.ADD, ProColorRangeOperation.ADD, ProColorRangeOperation.SUBTRACT),
            applied.range.picks.map { it.operation })
        assertEquals(1024, applied.range.selectedPixels)
        assertEquals(original.session.history.undo.size + 1, applied.session.history.undo.size)
        assertEquals(original.document, applied.session.history.undo.last().document)
        assertEquals(original.session.contentRevision + 1L, applied.session.contentRevision)
        assertEquals(original.session.sourceRevision, applied.session.sourceRevision)

        val png = exportPng(work, owned, chooseFormat = true)
        for (row in 0 until EDGE) for (column in 0 until EDGE) {
            val expected = if (row < EDGE / 2 && column < EDGE / 2) Color.RED else 0
            assertEquals("PNG pixel ($column, $row)", expected, png[row * EDGE + column])
        }
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == original.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == applied.document }
        option("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(work.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(applied.document, saved.content.document)
        val wire = JSONObject(ProStore.encode(saved.content.document))
        assertEquals(21, wire.getInt("version"))
        val invalid = JSONObject(wire.toString())
        invalid.getJSONArray("layers").getJSONObject(0).getJSONObject("paintedMask")
            .getJSONObject("colorRange").getJSONArray("picks").getJSONArray(0).put(2, "SUBTRACT")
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
        assertEquals(applied.mask.id, snapshot(work).mask.id)
        rule.openProTool("Select")
        tag("pro-color-range-open")
        waitText("1024 pixels selected · 3/8 samples")
        tolerance(100f)
        waitText("0 pixels selected · 3/8 samples")
        tag("pro-color-range-close")
        assertEquals(applied.document, snapshot(work).document)
        assertArrayEquals(source, bytes(work.photo))
        assertEquals(1, work.pickedPhotos)
        assertEquals(2, work.outputPickers)
    }

    @Test fun connectedLuminanceIntersectionAndVisibleInverseStayEditableAfterNamedOpen() =
        withWork(sourcePixel = { luminanceStripe(it % EDGE) }) { work, owned ->
            val bytesBefore = bytes(work.photo)
            option("New Photo")
            rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
            waitForEditableCanvas()
            val original = snapshot(work)
            rule.openProTool("Select")

            fun draft() {
                tag("pro-color-range-open")
                waitText("Tap the photo to sample an area.")
                tapText("Luminance", scroll = true)
                tapText("Connected", scroll = true)
                tolerance(32f)
                sample(.12f, .45f)
                waitText("2048 pixels selected · 1/8 samples")
                tapText("Intersect samples", scroll = true)
                sample(.6f, .45f)
                waitText("1024 pixels selected · 2/8 samples")
                tapText("Invert visible selection", scroll = true)
                waitText("2816 pixels selected · 2/8 samples")
            }

            draft()
            tapText("Result", scroll = true)
            rule.waitUntil(15_000) {
                canvasPixel(.12f, .45f) == luminanceStripe(7) &&
                    canvasPixel(.37f, .45f) != luminanceStripe(23)
            }
            assertEquals(original.document, snapshot(work).document)
            assertEquals(original.session.history, snapshot(work).session.history)
            tag("pro-color-range-close")
            rule.waitUntil(15_000) { canvasPixel(.37f, .45f) == luminanceStripe(23) }
            assertEquals(original.document, snapshot(work).document)
            assertEquals(original.session.history, snapshot(work).session.history)

            draft()
            tag("pro-color-range-apply")
            rule.waitUntil(15_000) { work.document.value.layers.single().paintedMask?.colorRange != null }
            val applied = snapshot(work)
            assertEquals(original.layer.layerId, applied.mask.layerId)
            assertEquals(original.layer.nativePlacementId, applied.mask.placementId)
            assertEquals(ProPixelSize(EDGE, EDGE), applied.mask.source.size)
            assertEquals(bytesBefore.size.toLong(), applied.mask.source.bytes)
            val digest = MessageDigest.getInstance("SHA-256").digest(bytesBefore).joinToString("") { "%02x".format(it) }
            assertEquals(digest, applied.mask.source.sha256)
            assertTrue(applied.range.settings.inverted)
            assertEquals(ProSampledSelectionMetric.LUMINANCE, applied.range.settings.metric)
            assertEquals(ProSampledSelectionMode.CONTIGUOUS, applied.range.settings.mode)
            assertEquals(32, applied.range.settings.tolerance)
            assertEquals(listOf(ProColorRangeOperation.ADD, ProColorRangeOperation.INTERSECT),
                applied.range.picks.map { it.operation })
            assertEquals(2816, applied.range.selectedPixels)
            assertEquals(original.session.history.undo.size + 1, applied.session.history.undo.size)
            assertEquals(original.document, applied.session.history.undo.last().document)
            assertEquals(original.session.sourceRevision, applied.session.sourceRevision)
            assertEquals(original.session.contentRevision + 1L, applied.session.contentRevision)
            val pixels = exportPng(work, owned, chooseFormat = true)
            for (row in 0 until EDGE) for (column in 0 until EDGE) {
                val expected = if (column in 16..31) 0 else luminanceStripe(column)
                assertEquals("PNG pixel ($column, $row)", expected, pixels[row * EDGE + column])
            }
            assertEquals(128, Color.alpha(pixels[32 * EDGE + 62]))
            assertArrayEquals(bytesBefore, bytes(work.photo))
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == original.document }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == applied.document }

            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(work.name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(applied.document, saved.content.document)
            val wire = ProStore.encode(saved.content.document)
            assertEquals(35, JSONObject(wire).getInt("version"))
            assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
            fun invalid(change: (JSONObject, JSONObject) -> Unit) {
                val root = JSONObject(wire)
                val range = root.getJSONArray("layers").getJSONObject(0).getJSONObject("paintedMask")
                    .getJSONObject("colorRange")
                change(root, range)
                assertNull(ProStore.decode(root.toString()))
            }
            invalid { root, _ -> root.put("version", 21) }
            invalid { _, range -> range.put("version", 1).remove("inverted") }
            invalid { _, range -> range.put("inverted", "true") }
            invalid { _, range -> range.getJSONArray("picks").getJSONArray(0).put(2, "INTERSECT") }
            invalid { _, range ->
                range.put("inverted", false).getJSONArray("picks").getJSONArray(1).put(2, "SUBTRACT")
            }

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
            assertEquals(applied.mask.id, snapshot(work).mask.id)
            assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = true))
            rule.openProTool("Select")
            tag("pro-color-range-open")
            waitText("2816 pixels selected · 2/8 samples")
            tolerance(0f)
            waitText("3840 pixels selected · 2/8 samples")
            tag("pro-color-range-close")
            assertEquals(applied.document, snapshot(work).document)
            assertArrayEquals(bytesBefore, bytes(work.photo))
        }

    @Test fun namedConnectedColorRangeVerifiesItsOriginalBeforeRecallAndAppliesOnlyOnRequest() =
        withWork(sourcePixel = { luminanceStripe(it % EDGE) }) { work, owned ->
            val originalBytes = bytes(work.photo)
            val digest = MessageDigest.getInstance("SHA-256").digest(originalBytes).joinToString("") { "%02x".format(it) }
            option("New Photo")
            rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
            waitForEditableCanvas()
            val before = snapshot(work)
            rule.openProTool("Select")
            tag("pro-color-range-open")
            waitText("Tap the photo to sample an area.")
            tapText("Luminance", scroll = true)
            tapText("Connected", scroll = true)
            tolerance(32f)
            sample(.12f, .45f)
            waitText("2048 pixels selected · 1/8 samples")
            tag("pro-color-range-saved-ranges")
            tag("pro-saved-color-ranges-save")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("Connected low tones")
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.document.value.savedColorRanges.ranges.size == 1 }
            val savedRecipeState = snapshot(work)
            val range = savedRecipeState.document.savedColorRanges.ranges.single()
            assertEquals("Connected low tones", range.name)
            assertEquals(before.layer.layerId, range.layerId)
            assertEquals(before.layer.nativePlacementId, range.placementId)
            assertEquals(digest, range.source.sha256)
            assertEquals(originalBytes.size.toLong(), range.source.bytes)
            assertEquals(ProPixelSize(EDGE, EDGE), range.source.size)
            assertEquals(ProSampledSelectionMetric.LUMINANCE, range.settings.metric)
            assertEquals(ProSampledSelectionMode.CONTIGUOUS, range.settings.mode)
            assertEquals(32, range.settings.tolerance)
            assertEquals(before.document.layers, savedRecipeState.document.layers)
            assertEquals(before.session.history.undo.size + 1, savedRecipeState.session.history.undo.size)
            assertEquals(before.document, savedRecipeState.session.history.undo.last().document)

            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(savedRecipeState.document, saved.content.document)
            assertEquals(55, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))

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
            val cold = snapshot(work)
            rule.openProTool("Select")
            tag("pro-color-range-open")
            waitText("Tap the photo to sample an area.")
            sample(.63f, .45f)
            waitText("1024 pixels selected · 1/8 samples")
            tapText("Result", scroll = true)
            rule.waitUntil(15_000) { canvasPixel(.63f, .45f) == luminanceStripe(40) &&
                canvasPixel(.12f, .45f) != luminanceStripe(7) }
            tag("pro-color-range-saved-ranges")
            val recall = "pro-color-range-recall-${range.id}"
            try {
                requireNotNull(resolver.openOutputStream(work.photo, "wt")).use {
                    it.write(originalBytes + byteArrayOf(0x38))
                }
                tag(recall)
                waitText("The original photo could not be verified. The current range was kept.")
                assertEquals(cold.document, snapshot(work).document)
                assertEquals(cold.session.history, snapshot(work).session.history)
            } finally {
                requireNotNull(resolver.openOutputStream(work.photo, "wt")).use { it.write(originalBytes) }
            }
            tag("pro-saved-color-ranges-back")
            waitText("1024 pixels selected · 1/8 samples")
            tag("pro-color-range-saved-ranges")
            tag(recall)
            waitText("2048 pixels selected · 1/8 samples")
            assertEquals(cold.document, snapshot(work).document)
            assertEquals(cold.session.history, snapshot(work).session.history)
            tag("pro-color-range-apply")
            rule.waitUntil(15_000) { work.document.value.layers.single().paintedMask?.colorRange != null }
            val applied = snapshot(work)
            assertEquals(range.settings, applied.range.settings)
            assertEquals(range.picks, applied.range.picks)
            assertEquals(range.source, applied.mask.source)
            assertEquals(cold.document, applied.session.history.undo.last().document)
            assertEquals(cold.session.history.undo.size + 1, applied.session.history.undo.size)
            val output = exportPng(work, owned, chooseFormat = true)
            for (row in 0 until EDGE) for (column in 0 until EDGE) {
                val expected = if (column < 32) luminanceStripe(column) else 0
                assertEquals("PNG pixel ($column, $row)", expected, output[row * EDGE + column])
            }
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == cold.document }

            rule.openProTool("Layers")
            tapText("+ Add layer", scroll = true)
            tapText("Add Photo", scroll = true)
            rule.waitUntil(15_000) { work.document.value.layers.size == 2 }
            assertEquals(1, work.pickedPhotos)
            assertEquals(1, work.pickedMultiplePhotos)
            val duplicate = work.document.value.layers.last()
            assertEquals(cold.layer.uri, duplicate.uri)
            assertNotEquals(range.layerId, duplicate.layerId)
            assertNotEquals(range.placementId, duplicate.nativePlacementId)
            rule.openProTool("Layers")
            tag("pro-layer-1")
            rule.openProTool("Select")
            tag("pro-color-range-open")
            waitText("Tap the photo to sample an area.")
            tag("pro-color-range-saved-ranges")
            rule.onNodeWithTag(recall).performScrollTo().assertIsDisplayed().assertIsNotEnabled()
            tag("pro-saved-color-ranges-back")
            tag("pro-color-range-close")

            val beforeDelete = snapshot(work)
            tag("pro-saved-color-ranges")
            tag("pro-color-range-delete-${range.id}")
            rule.waitUntil(15_000) { work.document.value.savedColorRanges.ranges.isEmpty() }
            val afterDelete = snapshot(work)
            assertEquals(beforeDelete.document.layers, afterDelete.document.layers)
            assertEquals(beforeDelete.document, afterDelete.session.history.undo.last().document)
            assertEquals(beforeDelete.session.history.undo.size + 1, afterDelete.session.history.undo.size)
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == beforeDelete.document }
            assertEquals(saved.content.document, ProStore.loadNamed(work.context, work.name)?.content?.document)
            assertArrayEquals(originalBytes, bytes(work.photo))
        }

    @Test fun actualColorRangeFeatherPreviewsAndCancelsThenAppliesReopensAndClearsOneEdgeEdit() =
        withWork(sourcePixel = { index ->
            when (index % EDGE) {
                in 0..30 -> Color.RED
                31 -> Color.argb(128, 255, 0, 0)
                33 -> 0
                else -> Color.BLUE
            }
        }) { work, owned ->
            val originalBytes = bytes(work.photo)
            option("New Photo")
            rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
            waitForEditableCanvas()
            rule.openProTool("Select")
            tag("pro-color-range-open")
            waitText("Tap the photo to sample an area.")
            tolerance(0f)
            sample(.20f, .5f)
            waitText("2048 pixels selected · 1/8 samples")
            tag("pro-color-range-apply")
            rule.waitUntil(15_000) { work.document.value.layers.single().paintedMask?.colorRange != null }
            val initial = snapshot(work)
            val rawBits = initial.range.copyCoverage()
            fun openRefinement() {
                rule.openProTool("Mask")
                tag("pro-mask-target-mask")
                tag("pro-color-range-refine-open")
            }
            fun applyRefinement() {
                val button = rule.onNodeWithTag("pro-color-range-refine-apply").performScrollTo().assertIsDisplayed()
                rule.waitUntil(15_000) { runCatching { button.assertIsEnabled() }.isSuccess }
                button.performTouchInput { click(center) }
            }
            val edgeX = 32.5f / EDGE
            fun blueAtEdge() = Color.blue(canvasPixel(edgeX, .5f))
            openRefinement()
            val backdrop = Color.rgb(8, 11, 16)
            var baselinePixel = Color.TRANSPARENT
            var firstFeatherBlue = -1
            try {
                rule.waitUntil(15_000) {
                    val frame = canvas.captureToImage().toPixelMap()
                    baselinePixel = canvasPixel(frame, edgeX, .5f)
                    baselinePixel == backdrop && canvasPixel(frame, .25f, .5f) == Color.RED &&
                        canvasPixel(frame, .75f, .5f) == backdrop
                }
                tag("pro-color-range-refine-feather")
                rule.waitUntil(15_000) {
                    firstFeatherBlue = blueAtEdge()
                    firstFeatherBlue > Color.blue(baselinePixel) + 30
                }
            } finally {
                Log.i("GZProColorRangeProof", "featherMaskedBaselineBlue=${Color.blue(baselinePixel)} " +
                    "lastFirstFeatherBlue=$firstFeatherBlue")
            }
            val beforeBlue = Color.blue(baselinePixel)
            assertEquals(initial.document, snapshot(work).document)
            tag("pro-color-range-refine-before")
            rule.waitUntil(15_000) { blueAtEdge() == beforeBlue }
            rule.onNodeWithTag("pro-color-range-refine-apply").performScrollTo().assertIsNotEnabled()
            tag("pro-color-range-refine-after")
            rule.waitUntil(15_000) { blueAtEdge() > beforeBlue + 30 }
            tag("pro-color-range-refine-cancel")
            rule.waitUntil(15_000) { blueAtEdge() == beforeBlue }
            assertEquals(initial.document, snapshot(work).document)
            assertEquals(initial.session.history, snapshot(work).session.history)

            openRefinement()
            tag("pro-color-range-refine-feather")
            rule.waitUntil(15_000) { blueAtEdge() > beforeBlue + 30 }
            applyRefinement()
            rule.waitUntil(15_000) { work.document.value.layers.single().paintedMask?.colorRangeRefinement != null }
            val applied = snapshot(work)
            assertEquals("FEATHER", applied.mask.colorRangeRefinement?.operation?.name)
            assertEquals(1, applied.mask.colorRangeRefinement?.radiusPx)
            assertEquals(initial.mask.id, applied.mask.id)
            assertEquals(initial.mask.source, applied.mask.source)
            assertArrayEquals(rawBits, applied.range.copyCoverage())
            assertEquals(initial.document, applied.session.history.undo.last().document)
            assertEquals(initial.session.history.undo.size + 1, applied.session.history.undo.size)

            val finalPixels = exportPng(work, owned, chooseFormat = true)
            for (y in 0 until EDGE) for (x in 0 until EDGE) {
                var sum = 0
                for (dy in -1..1) for (dx in -1..1) {
                    if (x + dx in 0..31 && y + dy in 0 until EDGE) {
                        sum += (2 - kotlin.math.abs(dx)) * (2 - kotlin.math.abs(dy))
                    }
                }
                val coverage = (255 * sum + 8) / 16
                val base = when (x) { 31 -> 128; 33 -> 0; else -> 255 }
                val expected = (base * coverage + 127) / 255
                val actual = Color.alpha(finalPixels[y * EDGE + x])
                assertTrue("Expected alpha $expected at ($x,$y), got $actual",
                    kotlin.math.abs(expected - actual) <= if (expected in 1..254) 1 else 0)
            }
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == initial.document }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == applied.document }

            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(applied.document, saved.content.document)
            assertEquals(56, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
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
            assertArrayEquals(finalPixels, exportPng(work, owned, chooseFormat = true))
            val reopened = snapshot(work)
            openRefinement()
            tag("pro-color-range-refine-clear")
            rule.waitUntil(15_000) { blueAtEdge() == beforeBlue }
            applyRefinement()
            rule.waitUntil(15_000) { work.document.value == initial.document }
            val cleared = snapshot(work)
            assertArrayEquals(rawBits, cleared.range.copyCoverage())
            assertEquals(reopened.document, cleared.session.history.undo.last().document)
            assertEquals(reopened.session.history.undo.size + 1, cleared.session.history.undo.size)
            assertEquals(ProStore.encode(initial.document), ProStore.encode(cleared.document))
            assertArrayEquals(originalBytes, bytes(work.photo))
        }

    @Test fun threeMegapixelLuminanceKeepsExactIslandsThroughSavedRecallReopenAndPng() =
        withWork(sourceEdge = LARGE_EDGE, sourcePixel = { index ->
            when {
                index % LARGE_EDGE == LARGE_EDGE / 2 -> Color.TRANSPARENT
                index / LARGE_EDGE == LARGE_EDGE / 2 -> Color.argb(128, 102, 102, 102)
                else -> Color.rgb(102, 102, 102)
            }
        }) { work, owned ->
            val originalBytes = bytes(work.photo)
            val opaque = Color.rgb(102, 102, 102)
            val translucent = Color.argb(128, 102, 102, 102)
            val split = LARGE_EDGE / 2

            fun openRange() {
                rule.openProTool("Select")
                tag("pro-color-range-open")
                waitText("Tap the photo to sample an area.")
            }

            fun reopen(saved: ProDocument) {
                rule.runOnIdle {
                    work.document.value = ProDocument()
                    work.session.value = ProWorkspaceSession()
                    work.generation.intValue++
                }
                waitText("Open a photo or create a canvas from Options.")
                option("Open project…")
                tapText(work.name, scroll = true)
                rule.waitUntil(15_000) {
                    work.document.value == saved && work.session.value.saveTarget.savedRef?.name == work.name
                }
                waitForEditableCanvas()
            }

            option("New Photo")
            rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
            waitForEditableCanvas()
            val imported = snapshot(work)
            assertEquals(ProPixelSize(LARGE_EDGE, LARGE_EDGE), imported.layer.sourceSize)

            openRange()
            tapText("Luminance", scroll = true)
            tapText("All matching", scroll = true)
            tolerance(0f)
            sample(.12f, .45f)
            waitText("${(LARGE_EDGE - 1) * LARGE_EDGE} pixels selected · 1/8 samples")
            tag("pro-color-range-apply")
            rule.waitUntil(15_000) { work.document.value.layers.single().paintedMask?.colorRange != null }
            assertEquals(ProSampledSelectionMode.GLOBAL, snapshot(work).range.settings.mode)
            withExportedPng(work, owned, chooseFormat = true, edge = LARGE_EDGE) { image ->
                assertEquals(opaque, image.getPixel(100, 100))
                assertEquals(opaque, image.getPixel(LARGE_EDGE - 100, 100))
                assertEquals(Color.TRANSPARENT, image.getPixel(split, 100))
                assertEquals(translucent, image.getPixel(LARGE_EDGE - 100, split))
            }
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == imported.document }

            openRange()
            tapText("Luminance", scroll = true)
            tapText("Connected", scroll = true)
            tolerance(0f)
            sample(.12f, .45f)
            waitText("${split * LARGE_EDGE} pixels selected · 1/8 samples")
            tag("pro-color-range-saved-ranges")
            tag("pro-saved-color-ranges-save")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("Near full left island")
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.document.value.savedColorRanges.ranges.size == 1 }
            val savedRange = snapshot(work).document.savedColorRanges.ranges.single()
            assertEquals(imported.layer.layerId, savedRange.layerId)
            assertEquals(imported.layer.nativePlacementId, savedRange.placementId)
            assertEquals(ProPixelSize(LARGE_EDGE, LARGE_EDGE), savedRange.source.size)
            assertEquals(ProSampledSelectionMetric.LUMINANCE, savedRange.settings.metric)
            assertEquals(ProSampledSelectionMode.CONTIGUOUS, savedRange.settings.mode)

            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
            val savedRecipe = requireNotNull(ProStore.loadNamed(work.context, work.name)).content.document
            assertNull(savedRecipe.layers.single().paintedMask)
            val recipeWire = JSONObject(ProStore.encode(savedRecipe))
            assertEquals(83, recipeWire.getInt("version"))
            assertNull(ProStore.decode(recipeWire.put("version", 55).toString()))
            reopen(savedRecipe)

            openRange()
            tag("pro-color-range-saved-ranges")
            tag("pro-color-range-recall-${savedRange.id}")
            waitText("${split * LARGE_EDGE} pixels selected · 1/8 samples")
            assertEquals(savedRecipe, snapshot(work).document)
            tag("pro-color-range-apply")
            rule.waitUntil(15_000) { work.document.value.layers.single().paintedMask?.colorRange != null }
            val applied = snapshot(work)
            assertEquals(savedRange.source, applied.mask.source)
            assertEquals(savedRange.picks, applied.range.picks)
            assertEquals(savedRange.settings, applied.range.settings)
            assertEquals(savedRecipe, applied.session.history.undo.last().document)
            val maskOnlyWire = JSONObject(ProStore.encode(applied.document.copy(
                savedColorRanges = imported.document.savedColorRanges
            )))
            assertEquals(83, maskOnlyWire.getInt("version"))
            assertNull(ProStore.decode(maskOnlyWire.put("version", 21).toString()))
            val ordinaryWire = JSONObject(ProStore.encode(imported.document))
            assertNull(ProStore.decode(ordinaryWire.put("version", 83).toString()))

            option("Save project")
            waitText("Editable Pro project saved")
            val savedMask = requireNotNull(ProStore.loadNamed(work.context, work.name)).content.document
            assertEquals(applied.document, savedMask)
            reopen(savedMask)
            assertEquals(applied.mask.id, snapshot(work).mask.id)
            withExportedPng(work, owned, chooseFormat = true, edge = LARGE_EDGE) { image ->
                assertEquals(opaque, image.getPixel(100, 100))
                assertEquals(translucent, image.getPixel(100, split))
                assertEquals(opaque, image.getPixel(split - 1, LARGE_EDGE - 1))
                assertEquals(Color.TRANSPARENT, image.getPixel(split, 100))
                assertEquals(Color.TRANSPARENT, image.getPixel(split + 1, 100))
                assertEquals(Color.TRANSPARENT, image.getPixel(LARGE_EDGE - 100, split))
            }
            assertArrayEquals(originalBytes, bytes(work.photo))
            assertEquals(1, work.pickedPhotos)
            assertEquals(2, work.outputPickers)
        }

    @Test fun largeNamedColorRangeRefinesOriginalPixelsAndReopensWithExactEdgeAlpha() =
        withWork(sourceEdge = LARGE_EDGE, sourcePixel = { index ->
            when (index % LARGE_EDGE) {
                in 0 until (REFINEMENT_EDGE - 1) -> Color.RED
                REFINEMENT_EDGE - 1 -> Color.argb(128, 255, 0, 0)
                REFINEMENT_EDGE + 1 -> Color.TRANSPARENT
                else -> Color.BLUE
            }
        }) { work, owned ->
            val originalBytes = bytes(work.photo)
            val seam = REFINEMENT_EDGE

            fun openRefinement() {
                rule.openProTool("Mask")
                tag("pro-mask-target-mask")
                tag("pro-color-range-refine-open")
            }

            fun readyApply(): SemanticsNodeInteraction {
                val button = rule.onNodeWithTag("pro-color-range-refine-apply").performScrollTo().assertIsDisplayed()
                rule.waitUntil(15_000) { runCatching { button.assertIsEnabled() }.isSuccess }
                return button
            }

            option("New Photo")
            rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
            waitForEditableCanvas()
            rule.openProTool("Select")
            tag("pro-color-range-open")
            waitText("Tap the photo to sample an area.")
            tapText("Luminance", scroll = true)
            tolerance(0f)
            sample(.20f, .5f)
            val rangeStatus = "${seam * LARGE_EDGE} pixels selected · 1/8 samples"
            waitText(rangeStatus)
            tag("pro-color-range-saved-ranges")
            tag("pro-saved-color-ranges-save")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("Red edge")
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.document.value.savedColorRanges.ranges.size == 1 }
            val savedRange = snapshot(work).document.savedColorRanges.ranges.single()
            tag("pro-color-range-open")
            waitText("Tap the photo to sample an area.")
            tag("pro-color-range-saved-ranges")
            tag("pro-color-range-recall-${savedRange.id}")
            waitText(rangeStatus)
            tag("pro-color-range-apply")
            rule.waitUntil(15_000) { work.document.value.layers.single().paintedMask?.colorRange != null }
            val hard = snapshot(work)
            val originalBits = hard.range.copyCoverage()
            val hardWire = JSONObject(ProStore.encode(hard.document))
            assertEquals(83, hardWire.getInt("version"))
            assertNull(ProStore.decode(hardWire.put("version", 84).toString()))

            openRefinement()
            tag("pro-color-range-refine-grow")
            rule.onNodeWithTag("pro-color-range-refine-radius").performScrollTo()
                .assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(8f)) }
            readyApply().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.document.value.layers.single().paintedMask?.colorRangeRefinement?.radiusPx == 8 }
            val grown = snapshot(work)
            assertEquals("GROW", grown.mask.colorRangeRefinement?.operation?.name)
            withExportedPng(work, owned, chooseFormat = true, edge = LARGE_EDGE) { image ->
                assertEquals(128, Color.alpha(image.getPixel(seam - 1, seam)))
                assertEquals(Color.BLUE, image.getPixel(seam, seam))
                assertEquals(0, Color.alpha(image.getPixel(seam + 1, seam)))
                assertEquals(Color.BLUE, image.getPixel(seam + 7, seam))
                assertEquals(0, Color.alpha(image.getPixel(seam + 8, seam)))
            }
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == hard.document }

            openRefinement()
            tag("pro-color-range-refine-shrink")
            readyApply().performTouchInput { click(center) }
            rule.waitUntil(15_000) {
                work.document.value.layers.single().paintedMask?.colorRangeRefinement?.operation?.name == "SHRINK"
            }
            withExportedPng(work, owned, chooseFormat = false, edge = LARGE_EDGE) { image ->
                assertEquals(Color.RED, image.getPixel(seam - 2, seam))
                assertEquals(0, Color.alpha(image.getPixel(seam - 1, seam)))
                assertEquals(0, Color.alpha(image.getPixel(seam, seam)))
            }
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == hard.document }

            openRefinement()
            tag("pro-color-range-refine-feather")
            readyApply()
            tag("pro-color-range-refine-before")
            rule.onNodeWithTag("pro-color-range-refine-apply").performScrollTo().assertIsNotEnabled()
            tag("pro-color-range-refine-after")
            readyApply()
            tag("pro-color-range-refine-cancel")
            assertEquals(hard.document, snapshot(work).document)

            openRefinement()
            tag("pro-color-range-refine-feather")
            val apply = readyApply()
            try {
                requireNotNull(resolver.openOutputStream(work.photo, "wt")).use {
                    it.write(originalBytes + byteArrayOf(0x38))
                }
                apply.performTouchInput { click(center) }
                waitText("Could not verify the original photo. The mask was kept.")
                assertEquals(hard.document, snapshot(work).document)
                assertEquals(hard.session.history.undo.size, snapshot(work).session.history.undo.size)
            } finally {
                requireNotNull(resolver.openOutputStream(work.photo, "wt")).use { it.write(originalBytes) }
            }
            readyApply().performTouchInput { click(center) }
            rule.waitUntil(15_000) {
                work.document.value.layers.single().paintedMask?.colorRangeRefinement?.operation?.name == "FEATHER"
            }
            val refined = snapshot(work)
            assertEquals(1, refined.mask.colorRangeRefinement?.radiusPx)
            assertEquals(hard.mask.id, refined.mask.id)
            assertEquals(savedRange.source, refined.mask.source)
            assertArrayEquals(originalBits, refined.range.copyCoverage())
            assertEquals(hard.document, refined.session.history.undo.last().document)
            assertEquals(hard.session.history.undo.size + 1, refined.session.history.undo.size)

            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(refined.document, saved.content.document)
            val wire = JSONObject(ProStore.encode(saved.content.document))
            assertEquals(84, wire.getInt("version"))
            assertNull(ProStore.decode(wire.put("version", 83).toString()))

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
            withExportedPng(work, owned, chooseFormat = true, edge = LARGE_EDGE) { image ->
                assertEquals(255, Color.alpha(image.getPixel(seam - 2, seam)))
                assertEquals(96, Color.alpha(image.getPixel(seam - 1, seam)))
                assertEquals(64, Color.alpha(image.getPixel(seam, seam)))
                assertEquals(0, Color.alpha(image.getPixel(seam + 1, seam)))
                assertEquals(0, Color.alpha(image.getPixel(seam + 2, seam)))
            }
            assertArrayEquals(originalBytes, bytes(work.photo))
            assertEquals(3, work.outputPickers)
        }

    private fun luminanceStripe(column: Int): Int = when (column) {
        in 0..15 -> Color.rgb(32, 32, 32)
        in 16..31, in 48..55 -> Color.rgb(102, 102, 102)
        in 32..47 -> Color.rgb(175, 175, 175)
        in 56..59 -> 0
        else -> Color.argb(128, 102, 102, 102)
    }

    private fun sample(x: Float, y: Float) {
        canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            click(center + Offset((x - .5f) * edge, (y - .5f) * edge))
        }
    }

    private fun tolerance(value: Float) {
        rule.onNodeWithTag("pro-color-range-tolerance").performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
        rule.waitForIdle()
    }

    private fun tag(id: String) =
        rule.onNodeWithTag(id).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }

    private fun canvasPixel(x: Float, y: Float): Int =
        canvasPixel(canvas.captureToImage().toPixelMap(), x, y)

    private fun canvasPixel(pixels: PixelMap, x: Float, y: Float): Int {
        val edge = minOf(pixels.width, pixels.height).toFloat()
        val pixelX = (pixels.width / 2f + (x - .5f) * edge).toInt()
        val pixelY = (pixels.height / 2f + (y - .5f) * edge).toInt()
        return pixels[pixelX, pixelY].toArgb()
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

    private fun exportPng(work: Work, owned: MutableList<Uri>, chooseFormat: Boolean): IntArray =
        withExportedPng(work, owned, chooseFormat, EDGE) { image ->
            IntArray(EDGE * EDGE).also { image.getPixels(it, 0, EDGE, 0, 0, EDGE, EDGE) }
        }

    private fun <T> withExportedPng(
        work: Work, owned: MutableList<Uri>, chooseFormat: Boolean, edge: Int, verify: (Bitmap) -> T
    ): T {
        val output = media("output") { it.write(byteArrayOf(31, 47, 59, 71)) }.also { owned += it }
        rule.runOnIdle { work.output = output }
        val success = rule.onAllNodesWithText("Exported $edge × $edge.", substring = true)
        val previousSuccessVisible = success.fetchSemanticsNodes().isNotEmpty()
        val exporting = rule.onAllNodesWithText("Exporting editable composition…", substring = false)
        var observedCurrentProgress = false
        var acknowledged = false
        option("Export image…")
        if (chooseFormat) {
            tapText("JPEG · JPG  ▾")
            tapText("PNG · Lossless")
        }
        tapText("Save PNG")
        rule.waitUntil(if (edge == EDGE) 15_000 else 30_000) {
            // The notice is transient. Observe it before the provider and journal read.
            if (!acknowledged) {
                if (previousSuccessVisible && !observedCurrentProgress) {
                    observedCurrentProgress = exporting.fetchSemanticsNodes().isNotEmpty()
                }
                if (!previousSuccessVisible || observedCurrentProgress) {
                    acknowledged = success.fetchSemanticsNodes().isNotEmpty()
                }
            }
            val png = bytes(output)
            png.size > PNG_END.size && png.takeLast(PNG_END.size) == PNG_END &&
                PendingExportJournal(work.context.filesDir).read(ExportWorkspace.PRO) == null
        }
        if (!acknowledged) rule.waitUntil(15_000) { success.fetchSemanticsNodes().isNotEmpty() }
        val image = requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream))
        try {
            assertEquals(edge, image.width)
            assertEquals(edge, image.height)
            return verify(image)
        } finally {
            image.recycle()
        }
    }

    private fun withWork(
        sourcePixel: (Int) -> Int = { index ->
            when {
                index % EDGE >= EDGE / 2 -> Color.GREEN
                index / EDGE < EDGE / 2 -> Color.RED
                else -> Color.BLUE
            }
        },
        sourceEdge: Int = EDGE,
        test: (Work, MutableList<Uri>) -> Unit
    ) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-color-range-gesture-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var fixture: Work? = null
        try {
            val photo = media("source") { out ->
                val bitmap = Bitmap.createBitmap(sourceEdge, sourceEdge, Bitmap.Config.ARGB_8888)
                try {
                    val pixels = IntArray(sourceEdge * sourceEdge, sourcePixel)
                    bitmap.setPixels(pixels, 0, sourceEdge, 0, 0, sourceEdge, sourceEdge)
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                } finally {
                    bitmap.recycle()
                }
            }.also { owned += it }
            val current = Work(context, photo, "Color range " + System.nanoTime().toString().takeLast(10))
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
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-color-range-$role-${System.nanoTime()}.png")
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
                val result = when (contract) {
                    is ActivityResultContracts.PickVisualMedia -> {
                        check((input as PickVisualMediaRequest).mediaType == ActivityResultContracts.PickVisualMedia.ImageOnly)
                        work.pickedPhotos++
                        Intent().setData(work.photo)
                    }
                    is ActivityResultContracts.PickMultipleVisualMedia -> {
                        check((input as PickVisualMediaRequest).mediaType == ActivityResultContracts.PickVisualMedia.ImageOnly)
                        work.pickedMultiplePhotos++
                        Intent().apply { clipData = ClipData.newRawUri("Photo", work.photo) }
                    }
                    is ActivityResultContracts.StartActivityForResult -> {
                        val intent = input as Intent
                        check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png")
                        work.outputPickers++
                        Intent().setData(requireNotNull(work.output))
                    }
                    else -> error("Unexpected picker contract: $contract")
                }
                dispatchResult(requestCode, Activity.RESULT_OK, result)
            }
        }
    }

    private companion object {
        const val EDGE = 64
        const val LARGE_EDGE = 1_728
        const val REFINEMENT_EDGE = 768
        val PNG_END = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
    }
}
