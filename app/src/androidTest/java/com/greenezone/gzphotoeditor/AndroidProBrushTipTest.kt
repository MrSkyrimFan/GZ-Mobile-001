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
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.ProCanvasFrame
import com.greenezone.gzphotoeditor.ui.ProViewportSemanticsKey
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
    fun bristlesKeepDirectionalAlphaThroughReplayEraseAndMixedAttachmentWire() {
        val artboard = ProPixelSize(600, 600)
        val layer = ProLayer("", name = "Bristle tests", kind = ProLayerKind.DRAWING).withNewLayerId()
        val stroke = InkStroke(listOf(BrushPoint(.5f, .5f)), color = Color.RED, thickness = .16f)
        val smooth = ProBrushDynamics(ProBrushSettings(flow = 1f, hardness = 1f), listOf(255))
        val grain = smooth.copy(settings = smooth.settings.copy(tip = ProBrushTip.GRAIN))
        val bristles = smooth.copy(settings = smooth.settings.copy(tip = ProBrushTip.BRISTLES))
        fun document(dynamics: ProBrushDynamics) = ProDocument(listOf(layer.withBrushStroke(stroke, dynamics)),
            background = ProBackground.TRANSPARENT, canvasSize = artboard)
        val sourceSize = ProPixelSize(64, 64)
        val imported = ProImageGeometry.recordImport(
            ProLayer("content://fixture/photo", name = "Anchored mask").withNewLayerId(), sourceSize
        )
        val attachment = ProPaintedMaskAttachment(1f, ProMaskArtboardPose(.33f, .61f, .8f, 0f))
        val mask = ProPaintedMask(java.util.UUID.randomUUID().toString(), requireNotNull(imported.layerId),
            requireNotNull(imported.nativePlacementId), ProMaskSourceRef("b".repeat(64), 48L, sourceSize),
            ProMaskCoverage(listOf(ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), .12f, 0))), attachment = attachment)
        val photo = imported.copy(paintedMask = mask)
        val mixed = document(bristles.copy(tilts = listOf(0xff00))).let { it.copy(layers = it.layers + photo) }
        val mixedWire = ProStore.encode(mixed)
        val restored = requireNotNull(ProStore.decode(mixedWire))
        assertEquals(40, JSONObject(mixedWire).getInt("version"))
        assertEquals(mixed, restored)
        assertEquals(attachment, restored.layers[1].paintedMask?.attachment)
        assertEquals(mixedWire, ProStore.encode(restored))
        fun reject(edit: (JSONObject, JSONObject) -> Unit) {
            val root = JSONObject(mixedWire)
            val brush = root.getJSONArray("layers").getJSONObject(0).getJSONArray("brushDynamics").getJSONObject(0)
            edit(root, brush)
            assertNull(ProStore.decode(root.toString()))
        }
        reject { root, _ -> root.put("version", 39) }
        reject { root, _ -> root.put("version", 40.5) }
        reject { _, brush -> brush.put("tip", "GRAIN") }
        reject { _, brush -> brush.remove("tip") }
        reject { _, brush -> brush.put("tip", "bristles") }

        for ((version, previous) in listOf(
            26 to document(smooth), 30 to document(grain), 33 to document(smooth.copy(tilts = listOf(0xff00))),
            39 to mixed.copy(layers = listOf(photo))
        )) {
            val wire = ProStore.encode(previous)
            assertEquals(version, JSONObject(wire).getInt("version"))
            assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
        }

        val raw = document(bristles)
        val decoded = requireNotNull(ProStore.decode(ProStore.encode(raw)))
        val plain = document(smooth)
        val erased = plain.copy(layers = listOf(plain.layers.single().withBrushStroke(stroke.copy(erase = true), bristles)))
        fun image(document: ProDocument, preview: Boolean = false) =
            ProRaster.renderWithLoader(document, artboard.width, artboard.height, preview) { _, _, _ ->
                error("The paint-only fixture has no source URI.")
            }
        val painted = image(decoded)
        val preview = image(raw, true)
        val flat = image(plain)
        val grainFrame = image(document(grain))
        val residual = image(erased)
        try {
            fun colors(bitmap: Bitmap) = listOf(bitmap.getPixel(292, 300), bitmap.getPixel(292, 302),
                bitmap.getPixel(284, 302), bitmap.getPixel(308, 302))
            val pixels = colors(painted)
            val remaining = colors(residual)
            val expectedAlpha = listOf(22, 196, 85, 196)
            for ((index, expected) in expectedAlpha.withIndex()) {
                assertEquals("Bristle dab at sample $index", expected.toDouble(), Color.alpha(pixels[index]).toDouble(), 2.0)
                assertEquals(255, Color.red(pixels[index]))
                assertEquals("Bristle erase at sample $index", (255 - expected).toDouble(),
                    Color.alpha(remaining[index]).toDouble(), 2.0)
            }
            assertEquals(pixels, colors(preview))
            assertEquals(List(4) { Color.RED }, colors(flat))
            assertNotEquals(pixels, colors(grainFrame))
            assertEquals(0, painted.getPixel(250, 300))
            assertEquals(0, residual.getPixel(250, 300))
        } finally {
            listOf(painted, preview, flat, grainFrame, residual).forEach(Bitmap::recycle)
        }
    }

    @Test
    fun actualGrainFingerStrokePreviewsExportsAndReopensAsOneEditableRecipe() =
        actualTexturedFingerStroke(ProBrushTip.GRAIN, 30)

    @Test
    fun actualBristlesFingerStrokeUsesSourceCoordinatesAndReopensAsOneEditableRecipe() =
        actualTexturedFingerStroke(ProBrushTip.BRISTLES, 40)

    private fun actualTexturedFingerStroke(tip: ProBrushTip, expectedVersion: Int) {
        val activity = rule.activity
        val tipName = tip.name.lowercase(Locale.ROOT)
        val directory = Files.createTempDirectory(activity.cacheDir.toPath(), "gz-$tipName-brush-").toFile()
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
        val title = "${tip.label} brush proof"
        val resolver = activity.contentResolver
        val output = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-$tipName-proof-" + System.nanoTime() + ".png")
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
            tapTag("pro-brush-tip-$tipName", scroll = true)
            rule.onNodeWithTag("pro-brush-tip-$tipName").assertIsSelected()
            rule.onNodeWithTag("pro-brush-tip-preview").performScrollTo()
                .assertContentDescriptionEquals("${tip.label} brush tip")
            val expected = String.format(Locale.getDefault(), "Diameter %.1f px at full pressure", 6.144)
            rule.onNodeWithTag("pro-brush-tip-diameter").assertTextEquals(expected)
            val canvas = rule.onNodeWithTag("pro-canvas")
            fun drawSourceStroke(eventSpacingMs: Long, lift: Boolean = true) {
                val viewport = canvas.fetchSemanticsNode().config[ProViewportSemanticsKey]
                canvas.performTouchInput {
                    val frame = ProCanvasFrame(width.toFloat(), height.toFloat(),
                        this@AndroidProBrushTipTest.size.width, this@AndroidProBrushTipTest.size.height, viewport)
                    val start = frame.screen(208f, 256f)
                    down(start)
                    moveTo(frame.screen(256f, 240f), delayMillis = eventSpacingMs)
                    moveTo(frame.screen(280f, 272f), delayMillis = eventSpacingMs)
                    moveTo(frame.screen(304f, 256f), delayMillis = eventSpacingMs)
                    if (lift) up()
                }
            }
            fun visibleStrokeStart(): IntArray {
                val viewport = canvas.fetchSemanticsNode().config[ProViewportSemanticsKey]
                val image = canvas.captureToImage().toPixelMap()
                val frame = ProCanvasFrame(image.width.toFloat(), image.height.toFloat(), size.width, size.height, viewport)
                val start = frame.screen(208f, 256f)
                return IntArray(21 * 21) { index ->
                    image[start.x.toInt() + index % 21 - 10, start.y.toInt() + index / 21 - 10].toArgb()
                }
            }
            val bristleSettings = ProBrushSettings(flow = .45f, hardness = .6f, spacing = .36f,
                stabilization = .5f, tip = ProBrushTip.BRISTLES)
            val normalBristleStroke = if (tip == ProBrushTip.BRISTLES) {
                for ((setting, value) in listOf("Flow" to 45f, "Hardness" to 60f, "Spacing" to 36f,
                    "Stabilization" to 50f)) {
                    rule.onNodeWithContentDescription("Adjust $setting").performScrollTo().assertIsEnabled()
                        .performSemanticsAction(SemanticsActions.SetProgress) { setProgress ->
                            assertTrue(setProgress(value))
                        }
                }
                assertEquals(1f, canvas.fetchSemanticsNode().config[ProViewportSemanticsKey].zoom, .001f)
                drawSourceStroke(eventSpacingMs = 16L)
                rule.waitUntil(15_000) { live.value.layers.single().brushDynamics.size == 1 }
                val normal = rule.runOnIdle { live.value }
                assertEquals(bristleSettings, normal.layers.single().brushDynamics.single().dynamics.settings)
                tapHistory("Undo")
                rule.waitUntil(15_000) { live.value == baseline }

                canvas.performTouchInput {
                    val span = minOf(width, height) * .13f
                    down(0, center - Offset(span, 0f))
                    down(1, center + Offset(span, 0f))
                    updatePointerTo(0, center - Offset(2 * span, 0f))
                    updatePointerTo(1, center + Offset(2 * span, 0f))
                    move()
                    up(0)
                    up(1)
                }
                assertEquals(2f, canvas.fetchSemanticsNode().config[ProViewportSemanticsKey].zoom, .02f)
                val untouched = visibleStrokeStart()
                val historyBeforeCancel = rule.runOnIdle { session.value.history }
                drawSourceStroke(eventSpacingMs = 57L, lift = false)
                rule.waitUntil(15_000) { !untouched.contentEquals(visibleStrokeStart()) }
                canvas.performTouchInput { cancel() }
                rule.waitUntil(15_000) { untouched.contentEquals(visibleStrokeStart()) }
                rule.runOnIdle {
                    assertEquals(baseline, live.value)
                    assertEquals(historyBeforeCancel, session.value.history)
                }
                normal
            } else null
            if (normalBristleStroke != null) drawSourceStroke(eventSpacingMs = 57L)
            else canvas.performTouchInput {
                val span = minOf(width, height) * .19f
                swipe(center - Offset(span, 0f), center + Offset(span, 0f))
            }
            rule.waitUntil(15_000) { live.value.layers.single().brushDynamics.size == 1 }
            val edited = rule.runOnIdle {
                assertEquals(1, session.value.history.undo.size)
                val document = live.value
                val layer = document.layers.single()
                val brush = layer.brushDynamics.single().dynamics
                assertEquals(tip, brush.settings.tip)
                val authored = layer.edits.creative.strokes.single().points
                assertEquals(authored.size, brush.pressures.size)
                if (normalBristleStroke != null) {
                    val normalLayer = normalBristleStroke.layers.single()
                    val normalPoints = normalLayer.edits.creative.strokes.single().points
                    assertEquals(normalLayer.brushDynamics, layer.brushDynamics)
                    assertEquals(normalLayer.edits.creative.strokes.single().thickness,
                        layer.edits.creative.strokes.single().thickness)
                    val expectedPoints = listOf(208f to 256f, 256f to 240f, 280f to 272f, 304f to 256f)
                    for (points in listOf(normalPoints, authored)) {
                        assertEquals(expectedPoints.size, points.size)
                        for ((point, expectedPoint) in points.zip(expectedPoints)) {
                            assertEquals(expectedPoint.first / size.width, point.x, .0001f)
                            assertEquals(expectedPoint.second / size.height, point.y, .0001f)
                        }
                    }
                }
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
                if (normalBristleStroke != null) {
                    val normalOutput = render(normalBristleStroke)
                    try { assertArrayEquals(pixels(normalOutput), decoded) }
                    finally { normalOutput.recycle() }
                }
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
            assertEquals(expectedVersion, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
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
            assertEquals(tip, live.value.layers.single().brushDynamics.single().dynamics.settings.tip)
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
