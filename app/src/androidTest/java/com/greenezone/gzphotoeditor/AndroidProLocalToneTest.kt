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
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString

@RunWith(AndroidJUnit4::class)
class AndroidProLocalToneTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val canvas get() = rule.onNodeWithTag("pro-canvas")
    private val resolver get() = rule.activity.contentResolver

    private class Work(val context: Context, val photo: Uri, val name: String) {
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val document = mutableStateOf(ProDocument())
        val session = mutableStateOf(ProWorkspaceSession())
        var output: Uri? = null
        var photoChoice: Uri = photo
    }

    private data class Snapshot(val document: ProDocument, val session: ProWorkspaceSession) {
        val layer get() = document.layers.single()
    }

    @Test fun actualDodgeAndBurnStrokesPreviewCancelRepeatAndRemainEditableAfterNamedOpen() = withWork { work, owned ->
        val source = bytes(work.photo)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
        waitForEditableCanvas()
        val initial = snapshot(work)
        rule.openProTool("Repair")
        tag("pro-local-tone-open")
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText("Tap or drag to lighten or darken midtones on the photo.").fetchSemanticsNodes().isNotEmpty()
        }
        fun setSlider(tag: String, value: Float) {
            rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
        }
        fun paint() {
            canvas.performTouchInput {
                val edge = minOf(width, height).toFloat()
                swipe(center + Offset(-.19f * edge, 0f), center + Offset(.15f * edge, 0f), 300L)
            }
            waitText("Tonal preview ready.")
        }
        val before = Color.red(canvasPixel(.36f, .5f))
        paint()
        rule.waitUntil(15_000) { Color.red(canvasPixel(.36f, .5f)) > before + 15 }
        assertEquals(initial.document, snapshot(work).document)
        assertEquals(initial.session.history, snapshot(work).session.history)
        tag("pro-local-tone-compare")
        rule.waitUntil(15_000) { Color.red(canvasPixel(.36f, .5f)) == before }
        rule.onNodeWithTag("pro-local-tone-apply").assertIsNotEnabled()
        tag("pro-local-tone-compare")
        waitText("Tonal preview ready.")
        tag("pro-local-tone-cancel")
        assertEquals(initial.document, snapshot(work).document)
        assertEquals(initial.session.history, snapshot(work).session.history)

        setSlider("pro-local-tone-strength", 75f)
        paint()
        tag("pro-local-tone-apply")
        rule.waitUntil(15_000) { work.document.value.layers.single().localTone?.strokes?.size == 1 }
        val first = snapshot(work)
        val firstStroke = requireNotNull(first.layer.localTone).strokes.single()
        assertEquals(ProLocalToneKind.DODGE, firstStroke.kind)
        assertEquals(75, firstStroke.strength)
        assertEquals(initial.session.history.undo.size + 1, first.session.history.undo.size)

        tag("pro-local-tone-mode-burn")
        setSlider("pro-local-tone-strength", 25f)
        paint()
        tag("pro-local-tone-apply")
        rule.waitUntil(15_000) { work.document.value.layers.single().localTone?.strokes?.size == 2 }
        val second = snapshot(work)
        val installed = requireNotNull(second.layer.localTone)
        val secondStroke = installed.strokes.last()
        assertEquals(firstStroke, installed.strokes.first())
        assertEquals(ProLocalToneKind.BURN, secondStroke.kind)
        assertEquals(25, secondStroke.strength)
        assertEquals(initial.layer.layerId, installed.layerId)
        assertEquals(initial.layer.nativePlacementId, installed.placementId)
        assertEquals(initial.layer.sourceSize, installed.source.size)
        assertEquals(source.size.toLong(), installed.source.bytes)
        assertEquals(MessageDigest.getInstance("SHA-256").digest(source).joinToString("") { "%02x".format(it) },
            installed.source.sha256)
        assertEquals(initial.layer.copy(localTone = installed), second.layer)
        assertEquals(first.session.history.undo.size + 1, second.session.history.undo.size)
        assertEquals(first.document, second.session.history.undo.last().document)
        assertEquals(initial.session.sourceRevision, second.session.sourceRevision)

        val output = exportPng(work, owned, chooseFormat = true)
        assertEquals(Color.rgb(125, 125, 125), output[32 * EDGE + 23])
        assertEquals(128, Color.alpha(output[32 * EDGE + 32]))
        assertEquals(125.0, Color.red(output[32 * EDGE + 32]).toDouble(), 1.0)
        assertEquals(GRAY, output[3 * EDGE + 23])
        assertArrayEquals(source, bytes(work.photo))
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == first.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == second.document }
        option("Save project")
        val field = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
        field.performTextReplacement(work.name)
        field.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(work.name)))
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(second.document, saved.content.document)
        val native = ProStore.encode(saved.content.document)
        assertEquals(38, JSONObject(native).getInt("version"))
        assertEquals(native, ProStore.encode(requireNotNull(ProStore.decode(native))))
        fun reject(change: (JSONObject, JSONObject) -> Unit) {
            val root = JSONObject(native)
            val layer = root.getJSONArray("layers").getJSONObject(0)
            change(root, layer)
            assertNull(ProStore.decode(root.toString()))
        }
        reject { root, _ -> root.put("version", 37) }
        reject { _, layer -> layer.remove("localTone") }
        reject { _, layer -> layer.getJSONObject("localTone").put("placement", "mismatched") }
        reject { _, layer -> layer.getJSONObject("localTone").getJSONArray("strokes").getJSONObject(0)
            .put("strength", 1.5) }
        reject { _, layer ->
            val strokes = layer.getJSONObject("localTone").getJSONArray("strokes")
            strokes.getJSONObject(1).put("id", strokes.getJSONObject(0).getString("id"))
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

        val replacement = media("wrong-source") { stream ->
            val bitmap = Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.BLUE)
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
            } finally { bitmap.recycle() }
        }.also(owned::add)
        val wrongBytes = bytes(replacement)
        val reopened = snapshot(work)
        rule.runOnIdle { work.photoChoice = replacement }
        rule.openProTool("Layers")
        tapText("Replace image", scroll = true)
        waitText("These Dodge & burn strokes belong to the original photo. Add a new image layer for a different photo.",
            substring = false)
        assertEquals(reopened.document, snapshot(work).document)
        assertEquals(reopened.session.history, snapshot(work).session.history)
        assertArrayEquals(wrongBytes, bytes(replacement))

        rule.openProTool("Repair")
        tag("pro-local-tone-open")
        waitText("Tap or drag to lighten or darken midtones on the photo.")
        tag("pro-local-tone-stroke-${firstStroke.id}")
        setSlider("pro-local-tone-stroke-strength", 5f)
        waitText("Tonal preview ready.")
        tag("pro-local-tone-apply")
        rule.waitUntil(15_000) { work.document.value.layers.single().localTone?.strokes?.firstOrNull()?.strength == 5 }
        val revised = snapshot(work)
        val strokes = requireNotNull(revised.layer.localTone).strokes
        assertEquals(listOf(firstStroke.copy(strength = 5), secondStroke), strokes)
        val revisedPixels = exportPng(work, owned, chooseFormat = false)
        assertEquals(Color.rgb(84, 84, 84), revisedPixels[32 * EDGE + 23])
        assertEquals(128, Color.alpha(revisedPixels[32 * EDGE + 32]))

        tag("pro-local-tone-stroke-${secondStroke.id}")
        tag("pro-local-tone-remove")
        waitText("Tonal preview ready.")
        tag("pro-local-tone-apply")
        rule.waitUntil(15_000) { work.document.value.layers.single().localTone?.strokes?.size == 1 }
        val remaining = requireNotNull(snapshot(work).layer.localTone).strokes.single()
        assertEquals(firstStroke.copy(strength = 5), remaining)
        val removed = exportPng(work, owned, chooseFormat = false)
        assertEquals(Color.rgb(99, 99, 99), removed[32 * EDGE + 23])
        assertEquals(128, Color.alpha(removed[32 * EDGE + 32]))
        assertArrayEquals(source, bytes(work.photo))
    }

    @Test fun nativeLocalSharpenKeepsTheOriginalLatticeAndAnEditableOrderedStroke() =
        withWork(sourceBitmap = ::sharpenBitmap) { work, owned ->
            val originalBytes = bytes(work.photo)
            option("New Photo")
            rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
            waitForEditableCanvas()
            val initial = snapshot(work)
            fun open() {
                rule.openProTool("Repair")
                if (rule.onAllNodesWithTag("pro-local-tone-panel").fetchSemanticsNodes().isEmpty()) {
                    tag("pro-local-tone-open")
                }
                rule.waitUntil(15_000) {
                    rule.onAllNodes(hasTestTag("pro-local-tone-mode-sharpen") and isEnabled())
                        .fetchSemanticsNodes().isNotEmpty()
                }
            }
            fun set(tag: String, value: Float) {
                rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
            }
            fun paint() {
                canvas.performTouchInput {
                    val edge = minOf(width, height).toFloat()
                    val offset = (.5f / EDGE) * edge
                    click(center + Offset(offset, offset))
                }
                waitText("Tonal preview ready.")
            }

            open()
            set("pro-local-tone-strength", 100f)
            paint()
            tag("pro-local-tone-apply")
            rule.waitUntil(15_000) { work.document.value.layers.single().localTone?.strokes?.size == 1 }
            val first = snapshot(work)
            val dodge = requireNotNull(first.layer.localTone).strokes.single()
            assertEquals(ProLocalToneKind.DODGE, dodge.kind)
            assertEquals(100, dodge.strength)
            val oldWire = ProStore.encode(first.document)
            assertEquals(38, JSONObject(oldWire).getInt("version"))
            assertEquals(oldWire, ProStore.encode(requireNotNull(ProStore.decode(oldWire))))

            tag("pro-local-tone-mode-sharpen")
            paint()
            tag("pro-local-tone-compare")
            waitText("Showing the layer before this edit.")
            rule.onNodeWithTag("pro-local-tone-apply").assertIsNotEnabled()
            tag("pro-local-tone-compare")
            waitText("Tonal preview ready.")
            tag("pro-local-tone-cancel")
            val canceled = snapshot(work)
            assertEquals(first.document, canceled.document)
            assertEquals(first.session.history, canceled.session.history)
            assertEquals(first.session.contentRevision, canceled.session.contentRevision)
            paint()
            tag("pro-local-tone-apply")
            rule.waitUntil(15_000) { work.document.value.layers.single().localTone?.strokes?.size == 2 }
            val installed = snapshot(work)
            val recipe = requireNotNull(installed.layer.localTone)
            val sharpen = recipe.strokes.last()
            assertEquals(dodge, recipe.strokes.first())
            assertEquals(ProLocalToneKind.SHARPEN, sharpen.kind)
            assertEquals(100, sharpen.strength)
            assertEquals(initial.layer.layerId, recipe.layerId)
            assertEquals(initial.layer.nativePlacementId, recipe.placementId)
            assertEquals(first.session.history.undo.size + 1, installed.session.history.undo.size)
            assertEquals(first.document, installed.session.history.undo.last().document)
            assertEquals(first.session.sourceRevision, installed.session.sourceRevision)

            fun gray(value: Int) = Color.rgb(value, value, value)
            fun at(pixels: IntArray, x: Int, y: Int) = pixels[y * EDGE + x]
            val pixels = exportPng(work, owned, chooseFormat = true)
            // Root row 32 crosses the native tone tile seam, reading the 180 spike in row 31.
            // The 150 center becomes 212 from Dodge and gains 28 from the pre-tone high pass.
            assertEquals(gray(240), at(pixels, 32, 32))
            assertEquals(gray(255), at(pixels, 32, 31))
            assertEquals(gray(155), at(pixels, 32, 33))
            assertEquals(gray(100), at(pixels, 3, 3))
            assertEquals(128, Color.alpha(at(pixels, 8, 8)))
            assertArrayEquals(originalBytes, bytes(work.photo))

            history("Undo")
            rule.waitUntil(15_000) { work.document.value == first.document }
            assertEquals(oldWire, ProStore.encode(work.document.value))
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == installed.document }
            option("Save project")
            val name = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
            name.performTextReplacement(work.name)
            name.assertTextContains(work.name, substring = false)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(installed.document, saved.content.document)
            val native = ProStore.encode(saved.content.document)
            fun nested(json: JSONObject) = json.getJSONArray("layers").getJSONObject(0).getJSONObject("localTone")
            assertEquals(46, JSONObject(native).getInt("version"))
            assertEquals(2, nested(JSONObject(native)).getInt("version"))
            assertEquals(1, nested(JSONObject(oldWire)).getInt("version"))
            assertEquals(native, ProStore.encode(requireNotNull(ProStore.decode(native))))
            assertNull(ProStore.decode(JSONObject(native).put("version", 45).toString()))
            assertNull(ProStore.decode(JSONObject(oldWire).put("version", 46).toString()))
            val wrongNested = JSONObject(native)
            nested(wrongNested).put("version", 1)
            assertNull(ProStore.decode(wrongNested.toString()))

            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == installed.document && work.session.value.saveTarget.savedRef == saved.project
            }
            assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = true))
            open()
            tag("pro-local-tone-stroke-${sharpen.id}")
            set("pro-local-tone-stroke-strength", 50f)
            waitText("Tonal preview ready.")
            tag("pro-local-tone-apply")
            rule.waitUntil(15_000) {
                work.document.value.layers.single().localTone?.strokes?.last()?.strength == 50
            }
            val revised = requireNotNull(snapshot(work).layer.localTone)
            assertEquals(listOf(dodge, sharpen.copy(strength = 50)), revised.strokes)
            assertEquals(gray(226), at(exportPng(work, owned, chooseFormat = false), 32, 32))

            open()
            tag("pro-local-tone-stroke-${sharpen.id}")
            tag("pro-local-tone-remove")
            waitText("Tonal preview ready.")
            tag("pro-local-tone-apply")
            rule.waitUntil(15_000) { work.document.value == first.document }
            assertEquals(oldWire, ProStore.encode(work.document.value))
            assertEquals(installed.document, ProStore.loadNamed(work.context, work.name)?.content?.document)
            assertArrayEquals(originalBytes, bytes(work.photo))
        }

    @Test fun sharpenRequestsNativeDecodeEvenWhenPreviewBudgetWouldDownsample() {
        val size = ProPixelSize(257, 65)
        val pixels = size.pixelCount
        val layer = ProImageGeometry.recordImport(
            ProLayer("content://fixture/native-sharpen", name = "Native grid").withNewLayerId(), size)
        val source = ProMaskSourceRef("e".repeat(64), 515L, size)
        val owner = requireNotNull(layer.layerId)
        val placement = requireNotNull(layer.nativePlacementId)
        val stroke = ProLocalToneStroke(UUID.randomUUID().toString(), ProLocalToneKind.SHARPEN, 100,
            ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), .1f, 255))
        val sourceLayer = layer.copy(localTone = ProLocalToneRecord(owner, placement, source, listOf(stroke)))
        val doc = ProDocument(listOf(sourceLayer), background = ProBackground.TRANSPARENT, canvasSize = size)
        var asked = 0
        fun originalBitmap() =
            Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.CYAN) }
        val image = ProRaster.renderWithLoader(doc, 32, 8, preview = true) { actual, edge, budget ->
            assertEquals(sourceLayer, actual)
            assertEquals(size.edge, edge)
            assertEquals(pixels, budget)
            asked++
            originalBitmap()
        }
        try {
            assertEquals(1, asked)
            assertEquals(Color.CYAN, image.getPixel(16, 4))
        } finally { image.recycle() }

        for ((before, after) in listOf(layer to sourceLayer, sourceLayer to layer)) {
            val comparison = requireNotNull(ProLocalSharpenComparison.capture(before, after))
            val beforeAndAfter = listOf(before, after).map { frame ->
                val rendered = ProRaster.renderWithLoader(
                    doc.copy(layers = listOf(frame)), 32, 8, preview = true, sharpenComparison = comparison
                ) { actual, edge, budget ->
                    assertEquals(frame, actual)
                    assertEquals(size.edge, edge)
                    assertEquals(pixels, budget)
                    asked++
                    originalBitmap()
                }
                try { rendered.getPixel(16, 4) } finally { rendered.recycle() }
            }
            assertEquals(listOf(Color.CYAN, Color.CYAN), beforeAndAfter)
        }
        assertEquals(5, asked)
        val capture = requireNotNull(ProLocalSharpenComparison.capture(layer, sourceLayer))
        assertNull(capture.sourceFor(layer.copy(uri = "content://fixture/replaced")))
        assertNull(capture.sourceFor(layer.copy(sourceSize = ProPixelSize(257, 64))))
        assertNull(ProLocalSharpenComparison.capture(layer, sourceLayer.copy(layerId = UUID.randomUUID().toString())))
    }

    @Test fun nativeLocalBlurChangesOnlyTheOwnedBrushAndRemainsEditableAfterNamedOpen() =
        withWork(sourceBitmap = ::blurBitmap) { work, owned ->
            val original = bytes(work.photo)
            option("New Photo")
            rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
            waitForEditableCanvas()
            val initial = snapshot(work)
            fun openBlur() {
                rule.openProTool("Repair")
                if (rule.onAllNodesWithTag("pro-local-tone-panel").fetchSemanticsNodes().isEmpty()) {
                    tag("pro-local-tone-open")
                }
                rule.waitUntil(15_000) {
                    rule.onAllNodes(hasTestTag("pro-local-tone-mode-blur") and isEnabled())
                        .fetchSemanticsNodes().isNotEmpty()
                }
            }
            fun set(tag: String, value: Float) {
                rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
            }
            fun paint() {
                canvas.performTouchInput {
                    val offset = (.5f / EDGE) * minOf(width, height)
                    click(center + Offset(offset, offset))
                }
                waitText("Tonal preview ready.")
            }

            openBlur()
            tag("pro-local-tone-mode-blur")
            set("pro-local-tone-strength", 100f)
            paint()
            tag("pro-local-tone-compare")
            waitText("Showing the layer before this edit.")
            rule.onNodeWithTag("pro-local-tone-apply").assertIsNotEnabled()
            tag("pro-local-tone-compare")
            waitText("Tonal preview ready.")
            tag("pro-local-tone-cancel")
            assertEquals(initial.document, snapshot(work).document)
            assertEquals(initial.session.history, snapshot(work).session.history)

            paint()
            tag("pro-local-tone-apply")
            rule.waitUntil(15_000) { work.document.value.layers.single().localTone?.strokes?.size == 1 }
            val applied = snapshot(work)
            val record = requireNotNull(applied.layer.localTone)
            val stroke = record.strokes.single()
            assertEquals(ProLocalToneKind.BLUR, stroke.kind)
            assertEquals(100, stroke.strength)
            assertEquals(initial.layer.layerId, record.layerId)
            assertEquals(initial.layer.nativePlacementId, record.placementId)
            assertEquals(initial.layer.sourceSize, record.source.size)
            assertEquals(initial.document, applied.session.history.undo.last().document)
            assertEquals(initial.session.history.undo.size + 1, applied.session.history.undo.size)
            assertEquals(initial.session.sourceRevision, applied.session.sourceRevision)
            val pixels = exportPng(work, owned, chooseFormat = true)
            // Center gets 4/16 of the 224 sample and 2/16 of the 160 sample from across row seam 31/32.
            assertEquals(Color.rgb(136, 136, 136), pixels[32 * EDGE + 32])
            assertEquals(Color.rgb(128, 128, 128), pixels[31 * EDGE + 32])
            assertEquals(Color.rgb(112, 112, 112), pixels[33 * EDGE + 32])
            assertEquals(Color.rgb(96, 96, 96), pixels[7 * EDGE + 7])
            assertEquals(128, Color.alpha(pixels[8 * EDGE + 8]))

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
            assertEquals(51, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == applied.document && work.session.value.saveTarget.savedRef == saved.project
            }
            assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = true))
            openBlur()
            tag("pro-local-tone-stroke-${stroke.id}")
            set("pro-local-tone-stroke-strength", 50f)
            waitText("Tonal preview ready.")
            tag("pro-local-tone-apply")
            rule.waitUntil(15_000) { work.document.value.layers.single().localTone?.strokes?.single()?.strength == 50 }
            assertEquals(listOf(stroke.copy(strength = 50)), snapshot(work).layer.localTone?.strokes)
            val revised = exportPng(work, owned, chooseFormat = false)
            assertEquals(Color.rgb(180, 180, 180), revised[32 * EDGE + 32])
            assertEquals(saved, ProStore.loadNamed(work.context, work.name))
            assertArrayEquals(original, bytes(work.photo))
        }

    @Test fun blurNativeWirePreservesPriorSharpAndRegionalWarpAndForcesACommonSourceGrid() {
        val size = ProPixelSize(257, 65)
        val source = ProMaskSourceRef("c".repeat(64), 1024L, size)
        val layer = ProImageGeometry.recordImport(
            ProLayer("content://fixture/blur-grid").withNewLayerId(), size)
        val other = ProImageGeometry.recordImport(
            ProLayer("content://fixture/warp-region").withNewLayerId(), size)
        val id = requireNotNull(layer.layerId)
        val placement = requireNotNull(layer.nativePlacementId)
        val cover = ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), .12f, 255)
        val sharpen = ProLocalToneStroke(UUID.randomUUID().toString(), ProLocalToneKind.SHARPEN, 65, cover)
        val blur = ProLocalToneStroke(UUID.randomUUID().toString(), ProLocalToneKind.BLUR, 70, cover)
        val warp = ProLiquifyRecord(requireNotNull(other.layerId), requireNotNull(other.nativePlacementId),
            source, listOf(ProLiquifyStroke(UUID.randomUUID().toString(), .14f, 70,
                listOf(ProMaskPoint(.45f, .5f), ProMaskPoint(.55f, .5f)),
                ProLiquifyMode.PUSH, ProLiquifyRegion(39, 12, 201, 51))))
        val base = ProDocument(listOf(layer), background = ProBackground.TRANSPARENT, canvasSize = size)
        fun layerWith(vararg strokes: ProLocalToneStroke) =
            layer.copy(localTone = ProLocalToneRecord(id, placement, source, strokes.toList()))
        val old = base.copy(layers = listOf(layerWith(sharpen)))
        val prior = old.copy(layers = old.layers + other.copy(liquify = warp))
        val blurred = layerWith(sharpen, blur)
        val installed = prior.copy(layers = listOf(blurred, prior.layers.last()))
        val wires = listOf(old to 46, prior to 50, installed to 51)
        for ((document, version) in wires) {
            val wire = ProStore.encode(document)
            assertEquals(version, JSONObject(wire).getInt("version"))
            assertEquals(document, ProStore.decode(wire))
            assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
        }
        fun tone(root: JSONObject) = root.getJSONArray("layers").getJSONObject(0).getJSONObject("localTone")
        val wire = ProStore.encode(installed)
        assertEquals(3, tone(JSONObject(wire)).getInt("version"))
        assertNull(ProStore.decode(JSONObject(wire).put("version", 50).toString()))
        assertNull(ProStore.decode(JSONObject(ProStore.encode(prior)).put("version", 51).toString()))
        val oldNested = JSONObject(wire)
        tone(oldNested).put("version", 2)
        assertNull(ProStore.decode(oldNested.toString()))
        val missingBlur = JSONObject(wire)
        tone(missingBlur).getJSONArray("strokes").remove(1)
        assertNull(ProStore.decode(missingBlur.toString()))

        val onlyBlur = layerWith(blur)
        var reads = 0
        for ((before, after) in listOf(layer to onlyBlur, onlyBlur to layer)) {
            val comparison = requireNotNull(ProLocalSharpenComparison.capture(before, after))
            assertEquals(source, comparison.sourceFor(before))
            assertEquals(source, comparison.sourceFor(after))
            for (frame in listOf(before, after)) {
                val rendered = ProRaster.renderWithLoader(base.copy(layers = listOf(frame)), 32, 8,
                    preview = true, sharpenComparison = comparison) { actual, edge, pixels ->
                    assertEquals(frame, actual)
                    assertEquals(size.edge, edge)
                    assertEquals(size.pixelCount, pixels)
                    reads++
                    Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888).apply {
                        eraseColor(Color.GREEN)
                    }
                }
                try { assertEquals(Color.GREEN, rendered.getPixel(16, 4)) } finally { rendered.recycle() }
            }
        }
        assertEquals(4, reads)
    }

    @Test fun nativeLocalGrainKeepsExactAlphaAndSupportThroughHistoryAndNamedReopen() =
        withWork(sourceBitmap = ::grainBitmap) { work, owned ->
            val original = bytes(work.photo)
            option("New Photo")
            rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
            waitForEditableCanvas()
            val initial = snapshot(work)
            val baseline = exportPng(work, owned, chooseFormat = true)

            fun openGrain() {
                rule.openProTool("Repair")
                if (rule.onAllNodesWithTag("pro-local-tone-panel").fetchSemanticsNodes().isEmpty()) {
                    tag("pro-local-tone-open")
                }
                rule.waitUntil(15_000) {
                    rule.onAllNodes(hasTestTag("pro-local-tone-mode-grain") and isEnabled())
                        .fetchSemanticsNodes().isNotEmpty()
                }
            }
            fun set(tag: String, value: Float) {
                rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
            }
            fun paint() {
                canvas.performTouchInput {
                    val offset = (.5f / EDGE) * minOf(width, height)
                    click(center + Offset(offset, offset))
                }
                waitText("Tonal preview ready.")
            }

            openGrain()
            tag("pro-local-tone-mode-grain")
            set("pro-local-tone-radius", .12f)
            set("pro-local-tone-strength", 100f)
            paint()
            tag("pro-local-tone-cancel")
            assertEquals(initial.document, snapshot(work).document)
            assertEquals(initial.session.history, snapshot(work).session.history)
            assertArrayEquals(original, bytes(work.photo))

            paint()
            tag("pro-local-tone-apply")
            rule.waitUntil(15_000) {
                work.document.value.layers.single().localTone?.strokes?.size == 1 &&
                    work.session.value.history.undo.size == initial.session.history.undo.size + 1 &&
                    work.session.value.history.undo.lastOrNull()?.document == initial.document
            }
            val applied = snapshot(work)
            val record = requireNotNull(applied.layer.localTone)
            val stroke = record.strokes.single()
            assertEquals(ProLocalToneKind.GRAIN, stroke.kind)
            assertEquals(100, stroke.strength)
            assertEquals(initial.layer.layerId, record.layerId)
            assertEquals(initial.layer.nativePlacementId, record.placementId)
            assertEquals(ProPixelSize(EDGE, EDGE), record.source.size)
            assertEquals(original.size.toLong(), record.source.bytes)
            assertEquals(MessageDigest.getInstance("SHA-256").digest(original).joinToString("") { "%02x".format(it) },
                record.source.sha256)
            assertEquals(initial.document, applied.session.history.undo.last().document)
            assertEquals(initial.session.history.undo.size + 1, applied.session.history.undo.size)
            assertEquals(initial.session.sourceRevision, applied.session.sourceRevision)

            val point = stroke.cover.points.single()
            val seed = requireNotNull(stroke.grainSeed)
            val operation = UUID.fromString(stroke.id)
            assertEquals(java.lang.Long.toUnsignedString(operation.mostSignificantBits xor operation.leastSignificantBits, 16)
                .padStart(16, '0'), seed)
            val pixels = exportPng(work, owned, chooseFormat = false)
            assertEquals(128, Color.alpha(pixels[32 * EDGE + 31]))
            assertEquals(0, pixels[32 * EDGE + 33])
            var changed = 0
            var outside = 0
            for (y in 0 until EDGE) for (x in 0 until EDGE) {
                val index = y * EDGE + x
                assertEquals("alpha at ($x, $y)", Color.alpha(baseline[index]), Color.alpha(pixels[index]))
                val dx = (x + .5) / EDGE - point.x
                val dy = (y + .5) / EDGE - point.y
                val distance = kotlin.math.hypot(dx, dy)
                if (distance > stroke.cover.radius + .001) {
                    outside++
                    assertEquals("outside the brush at ($x, $y)", baseline[index], pixels[index])
                }
                if (x in 30..34 && y in 30..34 && Color.alpha(baseline[index]) == 255) {
                    assertTrue("inside the solid brush radius at ($x, $y)", distance < stroke.cover.radius * .75)
                    val expected = grainPixelOracle(baseline[index], x, y, seed, strength = 100)
                    assertEquals("native sample ($x, $y)", expected, pixels[index])
                    if (expected != baseline[index]) changed++
                }
            }
            assertTrue("independent native texture changed several opaque samples", changed > 4)
            assertTrue("outside-brush witness count", outside > 3700)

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
            assertEquals(59, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == applied.document && work.session.value.saveTarget.savedRef == saved.project
            }
            assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = true))

            openGrain()
            tag("pro-local-tone-stroke-${stroke.id}")
            set("pro-local-tone-stroke-strength", 50f)
            waitText("Tonal preview ready.")
            tag("pro-local-tone-apply")
            rule.waitUntil(15_000) { work.document.value.layers.single().localTone?.strokes?.single()?.strength == 50 }
            assertEquals(listOf(stroke.copy(strength = 50)), snapshot(work).layer.localTone?.strokes)
            val revised = exportPng(work, owned, chooseFormat = false)
            for (y in 30..34) for (x in 30..34) {
                val index = y * EDGE + x
                if (Color.alpha(baseline[index]) == 255)
                    assertEquals("revised native sample ($x, $y)",
                        grainPixelOracle(baseline[index], x, y, seed, strength = 50), revised[index])
            }
            assertEquals(saved, ProStore.loadNamed(work.context, work.name))
            assertArrayEquals(original, bytes(work.photo))
        }

    @Test fun grainV59KeepsOlderSourceAndGroupPressureWireAndRejectsForgedRecipes() {
        val size = ProPixelSize(EDGE, EDGE)
        val layer = ProImageGeometry.recordImport(
            ProLayer("content://fixture/verified-grain").withNewLayerId(), size)
        val layerId = requireNotNull(layer.layerId)
        val placement = requireNotNull(layer.nativePlacementId)
        val source = ProMaskSourceRef("ab".repeat(32), 1024L, size)
        val brush = ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), .125f, 0, pressureSamples = listOf(128))
        val photo = layer.copy(paintedMask = ProPaintedMask(UUID.randomUUID().toString(), layerId,
            placement, source, ProMaskCoverage(listOf(brush))))
        val groupId = UUID.randomUUID().toString()
        val ordinary = ProGroupMask(UUID.randomUUID().toString(), groupId, size)
        val pressure = requireNotNull(ordinary.append(brush))
        val local = ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), .12f, 255)
        val strokes = ProLocalToneKind.entries.filterNot { it == ProLocalToneKind.GRAIN }.map { kind ->
            ProLocalToneStroke(UUID.randomUUID().toString(), kind, 65, local)
        }
        val grain = ProLocalToneStroke("11111111-1111-4111-8111-111111111111", ProLocalToneKind.GRAIN, 100, local)
        fun document(mask: ProGroupMask, plan: List<ProLocalToneStroke>) =
            ProDocument(layers = listOf(photo.copy(localTone = ProLocalToneRecord(layerId, placement, source, plan))),
                canvasSize = size, layerTree = ProLayerTree(listOf(ProLayerNode.Group(groupId, "Pressure",
                    listOf(ProLayerNode.Layer(layerId)), mask = mask))))
        fun tonal(root: JSONObject) = root.getJSONArray("layers").getJSONObject(0).getJSONObject("localTone")
        fun effect(root: JSONObject, index: Int) = tonal(root).getJSONArray("strokes").getJSONObject(index)
        fun corrupted(data: String, change: (JSONObject) -> Unit) =
            JSONObject(data).apply(change).toString()

        val withoutGroupPressure = document(ordinary, strokes)
        val withGroupPressure = document(pressure, strokes)
        val withGrain = document(pressure, strokes + grain)
        val v57 = ProStore.encode(withoutGroupPressure)
        val v58 = ProStore.encode(withGroupPressure)
        val v59 = ProStore.encode(withGrain)
        for ((version, wire) in listOf(57 to v57, 58 to v58, 59 to v59)) {
            val raw = JSONObject(wire)
            assertEquals(version, raw.getInt("version"))
            assertEquals(if (version == 59) 4 else 3, tonal(raw).getInt("version"))
            assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
        }
        assertEquals("9000000000005000", effect(JSONObject(v59), strokes.size).getString("grainSeed"))
        assertEquals(withGrain, ProStore.decode(v59))
        val duplicate = withGrain.layers.single().withNewLayerId()
        val copy = requireNotNull(duplicate.localTone).strokes.last()
        assertNotEquals(grain.id, copy.id)
        assertEquals(grain.grainSeed, copy.grainSeed)

        val projectWire = ProStore.encodeProject(withGrain, withoutGroupPressure).toString(Charsets.UTF_8)
        val project = requireNotNull(ProStore.decodeProject(projectWire))
        assertEquals(withGrain, project.document)
        assertEquals(withoutGroupPressure, project.resetDocument)
        assertNull(ProStore.decodeProject(corrupted(projectWire) {
            it.put("resetDocument", JSONObject().put("empty", true).put("version", 59))
        }))
        assertNull(ProStore.decode(corrupted(v59) { it.put("version", 58) }))
        assertNull(ProStore.decode(corrupted(v59) { tonal(it).put("version", 3) }))
        assertNull(ProStore.decode(corrupted(v58) { it.put("version", 59) }))
        assertNull(ProStore.decode(corrupted(v58) {
            it.put("version", 59)
            tonal(it).put("version", 4)
        }))
        assertNull(ProStore.decode(corrupted(v59) { effect(it, strokes.size).remove("grainSeed") }))
        assertNull(ProStore.decode(corrupted(v59) { effect(it, strokes.size).put("grainSeed", "F000000000005000") }))
        assertNull(ProStore.decode(corrupted(v59) { effect(it, 0).put("grainSeed", "9000000000005000") }))
    }

    private fun grainBitmap(): Bitmap = Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888).apply {
        val pixels = IntArray(EDGE * EDGE) { index ->
            when (index) {
                32 * EDGE + 31 -> Color.argb(128, 112, 96, 80)
                32 * EDGE + 33 -> Color.TRANSPARENT
                else -> Color.rgb(126, 100, 76)
            }
        }
        setPixels(pixels, 0, EDGE, 0, 0, EDGE, EDGE)
    }

    private fun grainPixelOracle(input: Int, x: Int, y: Int, seed: String, strength: Int): Int {
        fun hex(value: String) = java.math.BigInteger(value, 16)
        val modulus = java.math.BigInteger.ONE.shiftLeft(64)
        val coord = java.math.BigInteger.valueOf(x.toLong()).shiftLeft(32).add(java.math.BigInteger.valueOf(y.toLong()))
        var sample = hex(seed).xor(coord)
        sample = sample.xor(sample.shiftRight(30)).multiply(hex("bf58476d1ce4e5b9")).mod(modulus)
        sample = sample.xor(sample.shiftRight(27)).multiply(hex("94d049bb133111eb")).mod(modulus)
        sample = sample.xor(sample.shiftRight(31))
        val twoBytes = sample.shiftRight(48).toInt()
        val signed = (twoBytes / 256 - twoBytes % 256) * 24.0 * strength / (255 * 100)
        val delta = (kotlin.math.sign(signed) * kotlin.math.floor(kotlin.math.abs(signed) + .5)).toInt()
        return Color.argb(Color.alpha(input), Color.red(input) + delta,
            Color.green(input) + delta, Color.blue(input) + delta)
    }

    private fun blurBitmap(): Bitmap = Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888).apply {
        val pixels = IntArray(EDGE * EDGE) { i ->
            val gray = when (i) {
                31 * EDGE + 32 -> 160
                32 * EDGE + 32 -> 224
                else -> 96
            }
            Color.argb(if (i == 8 * EDGE + 8) 128 else 255, gray, gray, gray)
        }
        setPixels(pixels, 0, EDGE, 0, 0, EDGE, EDGE)
    }

    private fun sharpenBitmap(): Bitmap = Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888).apply {
        val pixels = IntArray(EDGE * EDGE) { i ->
            val gray = when (i) {
                31 * EDGE + 32 -> 180
                32 * EDGE + 32 -> 150
                else -> 100
            }
            Color.argb(if (i == 8 * EDGE + 8) 128 else 255, gray, gray, gray)
        }
        setPixels(pixels, 0, EDGE, 0, 0, EDGE, EDGE)
    }

    @Test fun tonalReplayUsesOneCoverageBeforeEffectsAndKeepsNativeMatteItsOwnRecipe() {
        val size = ProPixelSize(EDGE, EDGE)
        val layer = ProImageGeometry.recordImport(
            ProLayer("content://fixture/local-tone", name = "Tonal source").withNewLayerId(), size)
        val id = requireNotNull(layer.layerId)
        val placement = requireNotNull(layer.nativePlacementId)
        val source = ProMaskSourceRef("4".repeat(64), 501L, size)
        val coverage = ProMaskStroke(listOf(ProMaskPoint(.3f, .5f), ProMaskPoint(.66f, .5f)), .12f, 255, 1f)
        val dodge = ProLocalToneStroke(UUID.randomUUID().toString(), ProLocalToneKind.DODGE, 75, coverage)
        val burn = ProLocalToneStroke(UUID.randomUUID().toString(), ProLocalToneKind.BURN, 25, coverage)
        val base = ProDocument(listOf(layer), background = ProBackground.TRANSPARENT, canvasSize = size)
        fun program(strokes: List<ProLocalToneStroke>) = ProLocalToneRecord(id, placement, source, strokes)
        fun render(input: ProLayer, preview: Boolean = false): IntArray {
            val result = ProRaster.renderWithLoader(base.copy(layers = listOf(input)), EDGE, EDGE, preview = preview) {
                    _, _, _ -> tonalBitmap()
            }
            return try { IntArray(EDGE * EDGE).also { result.getPixels(it, 0, EDGE, 0, 0, EDGE, EDGE) } }
            finally { result.recycle() }
        }
        val complete = layer.copy(localTone = program(listOf(dodge, burn)))
        val pixels = render(complete)
        assertEquals(Color.rgb(125, 125, 125), pixels[31 * EDGE + 23])
        assertEquals(Color.rgb(125, 125, 125), pixels[32 * EDGE + 23])
        assertArrayEquals(pixels, render(complete, preview = true))
        assertEquals(Color.rgb(122, 122, 122), render(layer.copy(localTone = program(listOf(burn, dodge))))[32 * EDGE + 23])
        assertEquals(128, Color.alpha(pixels[32 * EDGE + 32]))
        assertEquals(GRAY, pixels[2 * EDGE + 23])

        val cutoff = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.THRESHOLD, amount = .46f)
        val effects = ProEffectStack(requireNotNull(layer.effectOwner()), listOf(cutoff))
        assertEquals(Color.WHITE, render(complete.copy(effectStack = effects))[32 * EDGE + 23])
        assertEquals(Color.BLACK, render(layer.copy(effectStack = effects))[32 * EDGE + 23])

        val matteBasis = ProSubjectBasis(id, placement, source)
        val guide = ProSubjectHint(UUID.randomUUID().toString(), ProSubjectHintKind.KEEP,
            listOf(ProMaskPoint(.5f, .5f)), .03f)
        val matte = ProSubjectMatte(ProSubjectMask.restore(matteBasis, size, ByteArray(EDGE * EDGE) { 128.toByte() }),
            ProSubjectGuidance(matteBasis, listOf(guide)), opacity = ProSubjectOpacity(100))
        val painted = ProPaintedMask(UUID.randomUUID().toString(), id, placement, source, subject = matte)
        val legacy = base.copy(layers = listOf(layer.copy(paintedMask = painted, effectStack = effects)))
        val legacyWire = ProStore.encode(legacy)
        assertEquals(37, JSONObject(legacyWire).getInt("version"))
        assertEquals(legacyWire, ProStore.encode(requireNotNull(ProStore.decode(legacyWire))))
        val all = legacy.copy(layers = listOf(legacy.layers.single().copy(localTone = complete.localTone)))
        val exact = ProStore.encode(all)
        assertEquals(38, JSONObject(exact).getInt("version"))
        assertEquals(all, ProStore.decode(exact))
        assertEquals(exact, ProStore.encode(requireNotNull(ProStore.decode(exact))))
        assertTrue(ProMath.valid(all))
        val remapped = complete.withNewLayerId()
        val remappedProgram = requireNotNull(remapped.localTone)
        assertEquals(remapped.layerId, remappedProgram.layerId)
        assertEquals(requireNotNull(complete.localTone).strokes.map { it.cover }, remappedProgram.strokes.map { it.cover })
        assertTrue(remappedProgram.strokes.map { it.id }.intersect(listOf(dodge.id, burn.id).toSet()).isEmpty())
    }


    @Test fun tonalPointLimitGuidanceDistinguishesPhotoAndProjectWithoutChangingWork() = withWork { work, _ ->
        val original = bytes(work.photo)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
        waitForEditableCanvas()
        val imported = snapshot(work).document
        val photo = imported.layers.single()
        val opened = ProMaskSource.open(work.context, work.photo, 1, 1, null) {}
        val source = try { opened.source } finally { opened.bitmap.recycle() }

        fun toned(layer: ProLayer, count: Int, strokeCount: Int = 0): ProLayer {
            val lengths = if (strokeCount > 0) List(strokeCount) { 1 } else
                buildList { var remaining = count; while (remaining > 0) {
                    val take = minOf(96, remaining); add(take); remaining -= take
                } }
            val strokes = lengths.map { length ->
                ProLocalToneStroke(UUID.randomUUID().toString(), ProLocalToneKind.DODGE, 50,
                    ProMaskStroke(List(length) { index ->
                        ProMaskPoint(.25f + (index % 12) * .025f, .25f + (index / 12) * .025f)
                    }, .07f, 255, hardness = .75f))
            }
            return layer.copy(localTone = ProLocalToneRecord(requireNotNull(layer.layerId),
                requireNotNull(layer.nativePlacementId), source, strokes))
        }
        fun checkRefusal(layers: List<ProLayer>, expected: String) {
            val document = imported.copy(layers = layers)
            assertTrue(ProMath.valid(document))
            rule.runOnIdle {
                work.document.value = document
                work.session.value = ProWorkspaceSession(documentEstablished = true,
                    selectedLayer = layers.lastIndex, entryDocument = document,
                    resetDocument = document)
                work.generation.intValue++
            }
            waitForEditableCanvas()
            rule.openProTool("Repair")
            tag("pro-local-tone-open")
            waitText("Tap or drag to lighten or darken midtones on the photo.")
            val settled = snapshot(work)
            canvas.performTouchInput { click(center) }
            waitText(expected)
            assertEquals(settled, snapshot(work))
            assertEquals(document, snapshot(work).document)
            rule.onNodeWithTag("pro-local-tone-apply").assertDoesNotExist()
            assertArrayEquals(original, bytes(work.photo))
        }

        checkRefusal(listOf(toned(photo, 320)),
            "This photo has reached its Dodge & burn point limit (320). " +
                "Remove a stroke from this photo to add another.")
        fun independentPhoto() = ProImageGeometry.recordImport(photo.withNewLayerId(), source.size)
        val fullPhotos = List(3) { toned(independentPhoto(), 320) }
        checkRefusal(fullPhotos + independentPhoto(),
            "This project has reached its Dodge & burn point limit (960). " +
                "Remove a stroke from a photo in this project to add another.")
        checkRefusal(listOf(toned(photo, 8, strokeCount = 8)),
            "This photo has reached its stroke limit. Remove a stroke to add another.")
        assertArrayEquals(original, bytes(work.photo))
    }

    private fun tonalBitmap(): Bitmap =
        Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888).apply {
            val pixels = IntArray(EDGE * EDGE) {
                if (it % EDGE in 29..35) Color.argb(128, 96, 96, 96) else GRAY
            }
            setPixels(pixels, 0, EDGE, 0, 0, EDGE, EDGE)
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

    private fun withWork(sourceBitmap: () -> Bitmap = { tonalBitmap() }, test: (Work, MutableList<Uri>) -> Unit) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-local-tone-gesture-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var fixture: Work? = null
        try {
            val photo = media("source") { out ->
                val bitmap = sourceBitmap()
                try { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) }
                finally { bitmap.recycle() }
            }.also { owned += it }
            val current = Work(context, photo, "Dodge burn " + System.nanoTime().toString().takeLast(10))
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
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-local-tone-$role-${System.nanoTime()}.png")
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
                        work.photoChoice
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
