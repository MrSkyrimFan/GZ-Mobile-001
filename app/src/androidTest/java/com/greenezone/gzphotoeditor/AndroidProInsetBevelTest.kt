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
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.roundToInt
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString

@RunWith(AndroidJUnit4::class)
class AndroidProInsetBevelTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val canvas get() = rule.onNodeWithTag("pro-canvas")
    private val resolver get() = rule.activity.contentResolver

    private class Work(val context: Context, val photo: Uri, val name: String) {
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val document = mutableStateOf(ProDocument())
        val session = mutableStateOf(ProWorkspaceSession())
        var output: Uri? = null
    }

    private data class Snapshot(val document: ProDocument, val session: ProWorkspaceSession) {
        val layer get() = document.layers.single()
    }

    @Test fun orderedBevelPreservesPartialAlphaAndUsesOneHaloAcrossTilesAndMasks() {
        val width = 530
        val height = 66
        val sourceSize = ProPixelSize(width, height)
        val sourceRef = ProMaskSourceRef("a".repeat(64), 42L, sourceSize)
        val base = ProImageGeometry.recordImport(
            ProLayer("content://fixture/bevel", name = "Bevel image").withNewLayerId(), sourceSize)
        val owner = requireNotNull(base.effectOwner())
        val bevel = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.NONE, amount = 1f,
            insetBevel = ProInsetBevel(requireNotNull(base.nativePlacementId), sourceRef))
        val threshold = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.THRESHOLD, amount = .42f)
        fun document(effects: List<ProEffectInstance>) = ProDocument(
            listOf(base.copy(effectStack = ProEffectStack(owner, effects))),
            background = ProBackground.TRANSPARENT, canvasSize = sourceSize)
        val plain = ProDocument(listOf(base), background = ProBackground.TRANSPARENT, canvasSize = sourceSize)
        val original = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val colors = IntArray(width * height) { index ->
            val x = index % width
            val y = index / width
            val alpha = when {
                x < 8 || x in 508..520 && y in 29..36 -> 0
                x < 506 -> 128
                else -> 255
            }
            Color.argb(alpha, 96, 96, 96)
        }
        original.setPixels(colors, 0, width, 0, 0, width, height)
        fun render(doc: ProDocument, preview: Boolean = false): IntArray {
            val bitmap = ProRaster.renderWithLoader(doc, width, height, preview = preview) { _, _, _ ->
                requireNotNull(original.copy(Bitmap.Config.ARGB_8888, false))
            }
            return try {
                IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height) }
            } finally { bitmap.recycle() }
        }
        val ruled = document(listOf(bevel))
        val before = render(plain)
        try {
            val output = render(ruled)
            assertArrayEquals(output, render(ruled, preview = true))
            for (index in before.indices) assertEquals(Color.alpha(before[index]), Color.alpha(output[index]))
            assertEquals(0, output[20 * width + 4])
            assertEquals(before[20 * width + 60], output[20 * width + 60])
            assertEquals(128, Color.alpha(output[18 * width + 10]))
            assertEquals(117.0, Color.red(output[18 * width + 10]).toDouble(), 1.0)
            // Native 5 px width probes at 2, 3, 4 and 5 px. The transparent hole crosses both render tile boundaries.
            for (y in 25..41) for (x in 504..524) {
                val index = y * width + x
                if (Color.alpha(before[index]) == 0) continue
                fun sourceAlpha(column: Int, row: Int) = Color.alpha(colors[row * width + column])
                var difference = 0
                for (distance in listOf(2, 3, 4, 5)) {
                    difference += sourceAlpha(x + distance, y + distance) - sourceAlpha(x - distance, y - distance)
                }
                val gain = difference * .35 / 1020
                val originalRed = Color.red(before[index])
                val available = if (gain > 0) 255 - originalRed else originalRed
                val change = gain * available
                assertEquals("Halo pixel ($x, $y)", (originalRed + change).roundToInt().toDouble(),
                    Color.red(output[index]).toDouble(), 1.0)
            }
            val mask = ProPaintedEffectMask(UUID.randomUUID().toString(), bevel.id, owner.id,
                requireNotNull(base.nativePlacementId), sourceRef,
                ProMaskCoverage(listOf(ProMaskStroke(listOf(ProMaskPoint(10.5f / width, 18.5f / height)), .06f, 0))))
            val masked = render(document(listOf(bevel.copy(maskId = mask.id, paintedMask = mask))))
            assertEquals(before[18 * width + 10], masked[18 * width + 10])
            assertEquals(output[26 * width + 512], masked[26 * width + 512])
            val bevelFirst = render(document(listOf(bevel, threshold)))
            val thresholdFirst = render(document(listOf(threshold, bevel)))
            assertEquals(255, Color.red(bevelFirst[18 * width + 10]))
            assertTrue(Color.red(thresholdFirst[18 * width + 10]) in 30..38)
            assertEquals(128, Color.alpha(thresholdFirst[18 * width + 10]))
            val native = ProStore.encode(ruled)
            assertEquals(36, JSONObject(native).getInt("version"))
            assertEquals(ruled, ProStore.decode(native))
            assertEquals(native, ProStore.encode(requireNotNull(ProStore.decode(native))))
            val legacy = ProStore.encode(document(listOf(threshold)))
            assertEquals(15, JSONObject(legacy).getInt("version"))
            assertEquals(legacy, ProStore.encode(requireNotNull(ProStore.decode(legacy))))
            assertTrue(ProEffectActions.capture(ruled, owner.id) is ProActionCapture.Declined)
            val action = ProEffectAction(UUID.randomUUID().toString(), "Plain threshold",
                ProEffectActionPattern(owner.scope, listOf(ProPortableEffect(ProPixelEffect.THRESHOLD, .42f, 255, true))))
            assertTrue(ProEffectActions.preflight(ruled, setOf(owner.id), action) is ProActionPreflight.Declined)
            val missingHalo = requireNotNull(ruled.layers.single().effectStack?.samplerFor(owner))
            val sentinel = intArrayOf(1234)
            assertFalse(missingHalo.fill(ProEffectTile(0, 0, 1, 1), intArrayOf(GRAY), sentinel))
            assertArrayEquals(intArrayOf(1234), sentinel)
        } finally { original.recycle() }
    }

    @Test fun sourceOwnedBevelPreviewsCancelsAndReopensFromARealProject() = withWork { work, owned ->
        val source = bytes(work.photo)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
        waitForEditableCanvas()
        val initial = snapshot(work)
        assertEquals(GRAY, canvasPixel(.17f, .50f))
        rule.openProTool("Effects")
        tapText("Effect stack", scroll = true)
        fun beginBevel() {
            tag("pro-effects-add")
            tag("pro-effects-add-inset-bevel")
            waitText("Bevel preview ready.")
            rule.onNodeWithTag("pro-effects-bevel-width").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(1f)) }
            rule.waitForIdle()
            waitText("Bevel preview ready.")
            rule.waitUntil(15_000) { Color.red(canvasPixel(.17f, .5f)) > 110 }
        }
        beginBevel()
        assertEquals(initial.document, snapshot(work).document)
        assertEquals(initial.session.history, snapshot(work).session.history)
        tag("pro-effects-bevel-cancel")
        rule.waitUntil(15_000) { canvasPixel(.17f, .50f) == GRAY }
        assertEquals(initial.document, snapshot(work).document)
        assertEquals(initial.session.history, snapshot(work).session.history)

        beginBevel()
        requireNotNull(resolver.openOutputStream(work.photo, "wt")).use { it.write(source + byteArrayOf(42)) }
        try {
            tag("pro-effects-bevel-apply")
            waitText("Could not verify the original photo. The bevel draft is still open.")
            assertEquals(initial.document, snapshot(work).document)
            assertEquals(initial.session.history, snapshot(work).session.history)
        } finally {
            requireNotNull(resolver.openOutputStream(work.photo, "wt")).use { it.write(source) }
        }
        tag("pro-effects-bevel-apply")
        rule.waitUntil(15_000) { work.document.value.layers.single().effectStack?.effects?.singleOrNull()?.insetBevel != null }
        val applied = snapshot(work)
        val effect = requireNotNull(applied.layer.effectStack).effects.single()
        val bevel = requireNotNull(effect.insetBevel)
        assertEquals(initial.layer.layerId, applied.layer.layerId)
        assertEquals(initial.layer.nativePlacementId, bevel.placementId)
        assertEquals(initial.layer.sourceSize, bevel.source.size)
        assertEquals(source.size.toLong(), bevel.source.bytes)
        assertEquals(MessageDigest.getInstance("SHA-256").digest(source).joinToString("") { "%02x".format(it) },
            bevel.source.sha256)
        assertEquals(1f, effect.amount, 0f)
        assertEquals(initial.layer.copy(effectStack = applied.layer.effectStack), applied.layer)
        assertEquals(initial.session.history.undo.size + 1, applied.session.history.undo.size)
        assertEquals(initial.document, applied.session.history.undo.last().document)
        assertEquals(initial.session.contentRevision + 1, applied.session.contentRevision)
        assertEquals(initial.session.sourceRevision, applied.session.sourceRevision)

        val output = exportPng(work, owned, chooseFormat = true)
        assertEquals(Color.rgb(124, 124, 124), output[32 * EDGE + 11])
        assertEquals(Color.rgb(79, 79, 79), output[32 * EDGE + 52])
        assertEquals(GRAY, output[32 * EDGE + 32])
        assertEquals(0, output[32 * EDGE + 4])
        assertArrayEquals(source, bytes(work.photo))
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == initial.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == applied.document }
        option("Save project")
        val field = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
        field.performTextReplacement(work.name)
        field.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(work.name)))
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(applied.document, saved.content.document)
        val wire = ProStore.encode(saved.content.document)
        assertEquals(36, JSONObject(wire).getInt("version"))
        fun reject(change: (JSONObject, JSONObject, JSONObject) -> Unit) {
            val root = JSONObject(wire)
            val stack = root.getJSONArray("layers").getJSONObject(0).getJSONObject("effectStack")
            change(root, stack, stack.getJSONArray("instances").getJSONObject(0))
            assertNull(ProStore.decode(root.toString()))
        }
        reject { root, _, _ -> root.put("version", 35) }
        reject { _, stack, _ -> stack.put("version", 1) }
        reject { _, _, item -> item.getJSONObject("bevelSource").put("placement", "foreign-placement") }
        reject { _, _, item ->
            item.put("kind", "THRESHOLD").remove("bevelSource")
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
        assertArrayEquals(output, exportPng(work, owned, chooseFormat = true))
        rule.openProTool("Effects")
        tapText("Effect stack", scroll = true)
        rule.onNodeWithTag("pro-effects-amount").performScrollTo()
            .assertIsDisplayed().assertIsEnabled().performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.25f)) }
        rule.waitUntil(15_000) {
            work.document.value.layers.single().effectStack?.effects?.singleOrNull()?.amount == .25f
        }
        val changed = requireNotNull(snapshot(work).layer.effectStack).effects.single()
        assertEquals(effect.copy(amount = .25f), changed)
        val narrower = exportPng(work, owned, chooseFormat = false)
        assertEquals(GRAY, narrower[32 * EDGE + 11])
        assertEquals(GRAY, narrower[32 * EDGE + 52])
        assertEquals(0, narrower[32 * EDGE + 4])
        assertArrayEquals(source, bytes(work.photo))
    }

    @Test fun displacementReadsPreviousEffectsAcrossTilesAndScalesPhotoPixels() =
        verifyDisplacementSampling(ProDisplacementAxis.HORIZONTAL)

    @Test fun verticalDisplacementReadsAcrossRowTilesAndScalesPhotoPixels() =
        verifyDisplacementSampling(ProDisplacementAxis.VERTICAL)

    private fun verifyDisplacementSampling(axis: ProDisplacementAxis) {
        val vertical = axis == ProDisplacementAxis.VERTICAL
        val width = if (vertical) 128 else 1040
        val height = if (vertical) 1040 else 128
        val seamEdge = if (vertical) 1015 else 1023
        val size = ProPixelSize(width, height)
        val source = ProMaskSourceRef("a".repeat(64), 42L, size)
        val layer = ProImageGeometry.recordImport(
            ProLayer("content://fixture/displacement").withNewLayerId(), size)
        val owner = requireNotNull(layer.effectOwner())
        val placement = requireNotNull(layer.nativePlacementId)
        val displacement = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.NONE, amount = 1f / 16f,
            displacement = ProDisplacement(placement, source, axis))
        val threshold = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.THRESHOLD, amount = .4f)

        fun gray(value: Int) = Color.rgb(value, value, value)
        fun pixel(x: Int, y: Int): Int = if (y < 64) {
            if (x == seamEdge) gray(128) else Color.BLACK
        } else when (x) {
            1018, 1019 -> if (y == 96) Color.argb(173, 255, 255, 255) else Color.WHITE
            1034, 1035 -> gray(79)
            else -> gray(20)
        }
        fun document(vararg effects: ProEffectInstance) = ProDocument(
            listOf(layer.copy(effectStack = ProEffectStack(owner, effects.toList()))),
            background = ProBackground.TRANSPARENT, canvasSize = size)
        fun sample(doc: ProDocument, x: Int, y: Int, scale: Int = 1): Int {
            val w = width / scale
            val h = height / scale
            val render = ProRaster.renderWithLoader(doc, w, h, preview = scale != 1) { _, _, _ ->
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { input ->
                    val pixels = IntArray(w * h) { i ->
                        val column = (i % w) * scale
                        val row = (i / w) * scale
                        if (vertical) pixel(row, column) else pixel(column, row)
                    }
                    input.setPixels(pixels, 0, w, 0, 0, w, h)
                }
            }
            return try { if (vertical) render.getPixel(y, x) else render.getPixel(x, y) }
            finally { render.recycle() }
        }
        val ordered = document(threshold, displacement)
        // The seam pixel maps 128/255 of a pixel into opaque black in the next tile.
        // The prior threshold makes it white. Reordering thresholds the interpolated gray 64.
        assertEquals(gray(127), sample(ordered, seamEdge, 32))
        assertEquals(Color.BLACK, sample(document(displacement, threshold), seamEdge, 32))
        assertEquals(Color.BLACK, sample(ordered, seamEdge + 1, 32))
        val anchor = if (vertical) ProMaskPoint(32.5f / width, (seamEdge + .5f) / height)
            else ProMaskPoint((seamEdge + .5f) / width, 32.5f / height)
        val mask = ProPaintedEffectMask(UUID.randomUUID().toString(), displacement.id, owner.id, placement,
            source, ProMaskCoverage(listOf(ProMaskStroke(listOf(anchor), .06f, 0))))
        assertEquals(Color.WHITE, sample(document(threshold, displacement.copy(maskId = mask.id, paintedMask = mask)),
            seamEdge, 32))

        val long = document(displacement.copy(amount = 1f))
        // The same paired source witness lands 16 px away at native scale and 8 px away in a half-size preview.
        assertEquals(gray(79), sample(long, 1018, 100))
        assertEquals(gray(79), sample(long, 509, 50, scale = 2))
        assertEquals(173, Color.alpha(sample(long, 1018, 96)))
        // A fully transparent tap contributes the destination RGB even when hidden RGB bits are present.
        val prior = intArrayOf(Color.RED, 0x0000ff00)
        val colors = IntArray(2)
        val taps = if (vertical) ProEffectTile(0, 0, 1, 2) else ProEffectTile(0, 0, 2, 1)
        fillProDisplacedRgb(taps, intArrayOf(gray(128), 0), prior, colors, 1f, axis) {}
        assertEquals(Color.RED and 0xFFFFFF, colors[0] and 0xFFFFFF)

        assertTrue(ProEffectActions.capture(ordered, owner.id) is ProActionCapture.Declined)
        val action = ProEffectAction(UUID.randomUUID().toString(), "Point threshold",
            ProEffectActionPattern(owner.scope, listOf(ProPortableEffect(ProPixelEffect.THRESHOLD, .4f, 255, true))))
        assertTrue(ProEffectActions.preflight(ordered, setOf(owner.id), action) is ProActionPreflight.Declined)
        val wire = ProStore.encode(ordered)
        val version = if (vertical) 119 else 62
        assertEquals(version, JSONObject(wire).getInt("version"))
        assertEquals(ordered, ProStore.decode(wire))
        assertNull(ProStore.decode(JSONObject(wire).put("version", version - 1).toString()))
    }

    @Test fun sourceOwnedDisplacementReordersUndoesAndReopensFromARealProject() =
        verifyOwnedDisplacement(ProDisplacementAxis.HORIZONTAL)

    @Test fun verticalDisplacementReordersUndoesAndReopensFromARealProject() =
        verifyOwnedDisplacement(ProDisplacementAxis.VERTICAL)

    private fun verifyOwnedDisplacement(axis: ProDisplacementAxis) =
        withWork(sourcePixel = { index ->
            val coordinate = if (axis == ProDisplacementAxis.VERTICAL) index / EDGE else index % EDGE
            val value = when (coordinate) {
                30 -> 104
                36 -> 80
                37 -> 160
                else -> 20
            }
            Color.rgb(value, value, value)
        }) { work, owned ->
            val original = bytes(work.photo)
            option("New Photo")
            rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
            waitForEditableCanvas()
            rule.openProTool("Effects")
            tapText("Effect stack", scroll = true)
            tag("pro-effects-add")
            tag("pro-effects-add-threshold")
            rule.waitUntil(15_000) {
                work.document.value.layers.single().effectStack?.effects?.singleOrNull()?.kind == ProPixelEffect.THRESHOLD &&
                    work.session.value.history.undo.lastOrNull()?.document?.layers?.singleOrNull()?.effectStack == null &&
                    work.session.value.history.undo.isNotEmpty()
            }
            val initial = snapshot(work)
            tag("pro-effects-add")
            val vertical = axis == ProDisplacementAxis.VERTICAL
            tag(if (vertical) "pro-effects-add-vertical-displacement" else "pro-effects-add-displacement")
            waitText("Displacement preview ready.")
            assertEquals(initial.document, snapshot(work).document)
            rule.onNodeWithTag("pro-effects-displacement-width").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(1f)) }
            waitText("Displacement preview ready.")
            tag("pro-effects-displacement-apply")
            rule.waitUntil(15_000) {
                work.document.value.layers.single().effectStack?.effects?.lastOrNull()?.displacement != null &&
                    work.session.value.history.undo.lastOrNull()?.document == initial.document
            }
            val applied = snapshot(work)
            val effect = requireNotNull(applied.layer.effectStack).effects.last()
            val binding = requireNotNull(effect.displacement)
            assertEquals(axis, binding.axis)
            assertEquals(1f, effect.amount, 0f)
            assertEquals(initial.layer.nativePlacementId, binding.placementId)
            assertEquals(initial.layer.layerId, applied.layer.layerId)
            assertEquals(initial.session.sourceRevision, applied.session.sourceRevision)
            assertEquals(MessageDigest.getInstance("SHA-256").digest(original).joinToString("") { "%02x".format(it) },
                binding.source.sha256)
            val originalOrder = exportPng(work, owned, chooseFormat = true)
            val mixed = Color.rgb(134, 134, 134)
            val sample = if (vertical) 30 * EDGE + 32 else 32 * EDGE + 30
            assertEquals(mixed, originalOrder[sample])
            tag("pro-effects-move-up")
            rule.waitUntil(15_000) {
                work.document.value.layers.single().effectStack?.effects?.firstOrNull()?.id == effect.id &&
                    work.session.value.history.undo.lastOrNull()?.document == applied.document
            }
            val reordered = snapshot(work)
            val newOrder = exportPng(work, owned, chooseFormat = false)
            assertEquals(Color.BLACK, newOrder[sample])
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == applied.document }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == reordered.document }
            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(reordered.document, saved.content.document)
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
            assertArrayEquals(newOrder, exportPng(work, owned, chooseFormat = true))
            assertArrayEquals(original, bytes(work.photo))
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
        waitText("Exported 64 × 64.", substring = true)
        val image = requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream))
        try {
            assertEquals(EDGE, image.width)
            assertEquals(EDGE, image.height)
            return IntArray(EDGE * EDGE).also { image.getPixels(it, 0, EDGE, 0, 0, EDGE, EDGE) }
        } finally {
            image.recycle()
        }
    }

    private fun withWork(sourcePixel: ((Int) -> Int)? = null, test: (Work, MutableList<Uri>) -> Unit) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-inset-bevel-gesture-").toFile()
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
                    val pixels = IntArray(EDGE * EDGE) { index ->
                        sourcePixel?.invoke(index) ?: if (index % EDGE in 8..55) GRAY else 0
                    }
                    bitmap.setPixels(pixels, 0, EDGE, 0, 0, EDGE, EDGE)
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                } finally {
                    bitmap.recycle()
                }
            }.also { owned += it }
            val current = Work(context, photo, "Inset bevel " + System.nanoTime().toString().takeLast(10))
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
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-inset-bevel-$role-${System.nanoTime()}.png")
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
                        work.photo
                    }
                    is ActivityResultContracts.StartActivityForResult -> {
                        val intent = input as Intent
                        check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png")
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
        val GRAY = Color.rgb(96, 96, 96)
        val PNG_END = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
    }
}
