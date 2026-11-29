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
