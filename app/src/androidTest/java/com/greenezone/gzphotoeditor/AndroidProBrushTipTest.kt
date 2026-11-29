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
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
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
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.File
import java.nio.file.Files
import java.util.Locale
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProBrushTipTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val size = ProPixelSize(512, 512)

    @Test
    fun knownDabTextureAndEraserCoverageRoundTripAtTheSameDiameter() {
        val layer = ProLayer("", name = "Grain", kind = ProLayerKind.DRAWING)
        val stroke = InkStroke(listOf(BrushPoint(.5f, .5f)), color = Color.RED, thickness = .16f)
        val smooth = ProBrushDynamics(ProBrushSettings(flow = 1f, hardness = 1f), listOf(255))
        val grain = smooth.copy(settings = smooth.settings.copy(tip = ProBrushTip.GRAIN))
        val legacy = ProDocument(listOf(layer.withBrushStroke(stroke, smooth)),
            background = ProBackground.TRANSPARENT, canvasSize = size)
        val painted = legacy.copy(layers = listOf(layer.withBrushStroke(stroke, grain)))
        val legacyWire = ProStore.encode(legacy)
        assertEquals(26, JSONObject(legacyWire).getInt("version"))
        assertFalse(legacyWire.contains("\"tip\""))
        assertEquals(legacyWire, ProStore.encode(requireNotNull(ProStore.decode(legacyWire))))
        val wire = ProStore.encode(painted)
        assertEquals(30, JSONObject(wire).getInt("version"))
        val decoded = requireNotNull(ProStore.decode(wire))
        assertEquals(painted, decoded)
        assertEquals(wire, ProStore.encode(decoded))
        fun checkCorrupt(mutate: (JSONObject, JSONObject) -> Unit) {
            val root = JSONObject(wire)
            val record = root.getJSONArray("layers").getJSONObject(0).getJSONArray("brushDynamics").getJSONObject(0)
            mutate(root, record)
            assertNull(ProStore.decode(root.toString()))
        }
        checkCorrupt { root, _ -> root.put("version", 29) }
        checkCorrupt { _, data -> data.put("tip", "UNKNOWN") }
        checkCorrupt { _, data -> data.put("tip", "SMOOTH") }
        checkCorrupt { _, data -> data.remove("tip") }

        val erased = legacy.copy(layers = listOf(legacy.layers.single().withBrushStroke(stroke.copy(erase = true), grain)))
        val one = render(decoded)
        val plain = render(legacy)
        val remaining = render(erased)
        try {
            val airy = Color.alpha(one.getPixel(255, 243))
            val dense = Color.alpha(one.getPixel(246, 243))
            assertTrue("sparse cell alpha = " + airy, airy in 8..21)
            assertTrue("dense cell alpha = " + dense, dense >= 249)
            assertEquals(255, Color.red(one.getPixel(246, 243)))
            assertEquals(0, Color.alpha(one.getPixel(200, 243)))
            assertEquals(255, Color.alpha(plain.getPixel(255, 243)))
            assertEquals(255, Color.alpha(plain.getPixel(246, 243)))
            assertTrue(Color.alpha(remaining.getPixel(255, 243)) in 234..247)
            assertTrue(Color.alpha(remaining.getPixel(246, 243)) <= 6)
            assertEquals(0, Color.alpha(remaining.getPixel(200, 243)))
        } finally {
            one.recycle()
            plain.recycle()
            remaining.recycle()
        }
    }

    @Test
    fun actualGrainFingerStrokePreviewsExportsAndReopensAsOneEditableRecipe() {
        val activity = rule.activity
        val directory = Files.createTempDirectory(activity.cacheDir.toPath(), "gz-grain-brush-").toFile()
        val files = File(directory, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = directory
        }
        val baseline = ProDocument(listOf(ProLayer("", name = "Ink", kind = ProLayerKind.DRAWING)),
            background = ProBackground.TRANSPARENT, canvasSize = size)
        val live = mutableStateOf(baseline)
        val session = mutableStateOf(ProWorkspaceSession())
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val title = "Grain brush proof"
        val resolver = activity.contentResolver
        val output = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-grain-proof-" + System.nanoTime() + ".png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        }))
        var composed = false
        try {
            val picker = destination(output)
            rule.setContent {
                if (mounted.value) key(generation.intValue) {
                    CompositionLocalProvider(LocalContext provides context, LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme {
                            ProWorkspaceScreenContent(document = live.value, onDocument = { live.value = it },
                                onBack = {}, onSwitch = {}, session = session.value, onSession = { session.value = it })
                        }
                    }
                }
            }
            composed = true
            rule.openProTool("Paint")
            rule.onNodeWithText("Brush dynamics", substring = false).performScrollTo().performClick()
            rule.onNodeWithTag("pro-brush-tip-smooth").assertIsSelected()
            tapTag("pro-brush-tip-grain", scroll = true)
            rule.onNodeWithTag("pro-brush-tip-grain").assertIsSelected()
            rule.onNodeWithTag("pro-brush-tip-preview").performScrollTo()
                .assertContentDescriptionEquals("Grain brush tip")
            val expected = String.format(Locale.getDefault(), "Diameter %.1f px at full pressure", 6.144)
            rule.onNodeWithTag("pro-brush-tip-diameter").assertTextEquals(expected)
            val canvas = rule.onNodeWithTag("pro-canvas")
            canvas.performTouchInput {
                val span = minOf(width, height) * .19f
                swipe(center - Offset(span, 0f), center + Offset(span, 0f))
            }
            rule.waitUntil(15_000) { live.value.layers.single().brushDynamics.size == 1 }
            val edited = rule.runOnIdle {
                assertEquals(1, session.value.history.undo.size)
                val document = live.value
                val layer = document.layers.single()
                val brush = layer.brushDynamics.single().dynamics
                assertEquals(ProBrushTip.GRAIN, brush.settings.tip)
                assertEquals(layer.edits.creative.strokes.single().points.size, brush.pressures.size)
                assertTrue(brush.pressures.all { it == 255 })
                document
            }
            tapHistory("Undo")
            rule.waitUntil(15_000) { live.value == baseline }
            tapHistory("Redo")
            rule.waitUntil(15_000) { live.value == edited }

            tapTag("workspace-options")
            tapTag("workspace-command-export")
            tapText("JPEG · JPG  ▾")
            tapText("PNG · Lossless")
            tapText("Save PNG")
            waitText("Exported 512 × 512.", substring = true)
            rule.waitUntil(15_000) { PendingExportJournal(context.filesDir).read(ExportWorkspace.PRO) == null }
            val png = requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream))
            val direct = render(edited)
            try {
                val decoded = pixels(png)
                assertArrayEquals(pixels(direct), decoded)
                assertTrue(decoded.any { it ushr 24 > 0 })
                assertEquals(0, png.getPixel(0, 0))
            } finally {
                png.recycle()
                direct.recycle()
            }

            tapTag("workspace-options")
            tapTag("workspace-command-save")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(title)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog())).performClick()
            rule.waitUntil(15_000) { session.value.saveTarget.savedRef?.name == title }
            val saved = requireNotNull(ProStore.loadNamed(context, title))
            assertEquals(edited, saved.content.document)
            assertEquals(30, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
            rule.runOnIdle {
                live.value = ProDocument()
                session.value = ProWorkspaceSession()
                generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            tapTag("workspace-options")
            tapText("Open project…", scroll = true)
            tapText(title, scroll = true)
            rule.waitUntil(15_000) { live.value == edited && session.value.saveTarget.savedRef == saved.project }
            assertEquals(ProBrushTip.GRAIN, live.value.layers.single().brushDynamics.single().dynamics.settings.tip)
        } finally {
            if (composed) {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
            }
            ProStore.delete(context, title)
            resolver.delete(output, null, null)
            directory.deleteRecursively()
        }
    }

    private fun render(document: ProDocument): Bitmap =
        ProRaster.renderWithLoader(document, size.width, size.height, preview = false) { _, _, _ ->
            error("Paint must not open source media.")
        }

    private fun pixels(bitmap: Bitmap): IntArray {
        assertEquals(size.width, bitmap.width)
        assertEquals(size.height, bitmap.height)
        return IntArray(size.pixelCount.toInt()).also { bitmap.getPixels(it, 0, size.width, 0, 0, size.width, size.height) }
    }

    private fun tapTag(tag: String, scroll: Boolean = false) {
        val node = rule.onNodeWithTag(tag)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun tapHistory(label: String) {
        rule.onNodeWithContentDescription(label, substring = false).assertIsEnabled()
            .performTouchInput { click(center) }
    }

    private fun tapText(label: String, scroll: Boolean = false) {
        val node = rule.onNodeWithText(label, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun waitText(label: String, substring: Boolean = false) = rule.waitUntil(15_000) {
        rule.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
    }

    private fun destination(uri: Uri) = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                check(contract is ActivityResultContracts.StartActivityForResult)
                val request = input as Intent
                check(request.action == Intent.ACTION_CREATE_DOCUMENT && request.type == "image/png")
                dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(uri))
            }
        }
    }
}
