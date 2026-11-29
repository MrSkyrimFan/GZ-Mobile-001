package com.greenezone.gzphotoeditor

import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import com.greenezone.gzphotoeditor.ui.proPenTilt
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlin.math.PI

@RunWith(AndroidJUnit4::class)
class AndroidProStylusTiltTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val size = ProPixelSize(256, 256)

    @Test fun realAndroidEventMetadataAcceptsOnlyTheOwnedSupportedPenAxes() {
        val halfPi = (PI / 2).toFloat()
        val readAxes: (Int) -> Boolean = { it == MotionEvent.AXIS_TILT || it == MotionEvent.AXIS_ORIENTATION }
        val pen = MotionEvent.TOOL_TYPE_STYLUS
        event(pen, halfPi, halfPi).useEvent {
            assertEquals(0xff00, proPenTilt(it, pen, readAxes))
            assertEquals(0, proPenTilt(it, pen) { axis -> axis == MotionEvent.AXIS_TILT })
            assertEquals(0, proPenTilt(it, pen) { axis -> axis == MotionEvent.AXIS_ORIENTATION })
            assertEquals(0, proPenTilt(it, MotionEvent.TOOL_TYPE_ERASER, readAxes))
        }
        event(MotionEvent.TOOL_TYPE_FINGER, halfPi, halfPi).useEvent {
            assertEquals(0, proPenTilt(it, MotionEvent.TOOL_TYPE_FINGER, readAxes))
            assertEquals(0, proPenTilt(it, pen, readAxes))
        }
        event(pen, halfPi, halfPi, pointers = 2, action = MotionEvent.ACTION_MOVE).useEvent {
            assertEquals(0, proPenTilt(it, pen, readAxes))
        }
        event(pen, halfPi, halfPi, action = MotionEvent.ACTION_UP).useEvent {
            assertEquals(0, proPenTilt(it, pen, readAxes))
        }
        event(pen, 0f, halfPi).useEvent { assertEquals(0, proPenTilt(it, pen, readAxes)) }
        event(MotionEvent.TOOL_TYPE_ERASER, halfPi, 0f).useEvent {
            assertEquals(0xff80, proPenTilt(it, MotionEvent.TOOL_TYPE_ERASER, readAxes))
        }
    }

    @Test fun orientedDabsAndEraserHaveKnownPixelsAndDeterministicNativeReplay() {
        val layer = ProLayer("", name = "Tilt ink", kind = ProLayerKind.DRAWING)
        val stroke = InkStroke(listOf(BrushPoint(.5f, .5f)), color = Color.RED, thickness = .16f)
        val round = ProBrushDynamics(ProBrushSettings(flow = 1f, hardness = 1f), listOf(255))
        fun document(record: ProBrushDynamics) = ProDocument(listOf(layer.withBrushStroke(stroke, record)),
            background = ProBackground.TRANSPARENT, canvasSize = size)
        val horizontal = document(round.copy(tilts = listOf(0xff00)))
        val vertical = document(round.copy(tilts = listOf(0xff80)))
        val wire = ProStore.encode(horizontal)
        val decoded = requireNotNull(ProStore.decode(wire))
        assertEquals(33, JSONObject(wire).getInt("version"))
        assertEquals("/wA", record(JSONObject(wire)).getString("tiltSamples"))
        assertEquals(horizontal, decoded)
        assertEquals(wire, ProStore.encode(decoded))
        assertEquals(horizontal.layers.single(), horizontal.layers.single().keepBrushStrokes(1))
        assertTrue(horizontal.layers.single().keepBrushStrokes(0).brushDynamics.isEmpty())
        fun reject(change: (JSONObject, JSONObject) -> Unit) {
            val objectValue = JSONObject(wire)
            change(objectValue, record(objectValue))
            assertNull(ProStore.decode(objectValue.toString()))
        }
        reject { root, _ -> root.put("version", 32) }
        reject { root, _ -> root.put("version", 33.5) }
        reject { _, data -> data.remove("tiltSamples") }
        reject { _, data -> data.put("tiltSamples", "AAA") } // All neutral is the old wire.
        reject { _, data -> data.put("tiltSamples", "AAE") } // An axis on a neutral sample is invalid.
        reject { _, data -> data.put("tiltSamples", "/wB") }
        reject { _, data -> data.put("tiltSamples", "/wA=") }
        reject { _, data -> data.put("tiltSamples", "/wD/AA") }

        for ((version, prior) in listOf(
            26 to document(round), 30 to document(round.copy(settings = round.settings.copy(tip = ProBrushTip.GRAIN)))
        )) {
            val old = ProStore.encode(prior)
            assertEquals(version, JSONObject(old).getInt("version"))
            assertFalse(record(JSONObject(old)).has("tiltSamples"))
            assertEquals(old, ProStore.encode(requireNotNull(ProStore.decode(old))))
        }

        val standard = document(round)
        val erased = standard.copy(layers = listOf(standard.layers.single().withBrushStroke(
            stroke.copy(erase = true), round.copy(tilts = listOf(0xff00)))))
        val x = render(decoded)
        val y = render(vertical)
        val eraser = render(erased)
        val preview = render(horizontal, preview = true)
        var png: Bitmap? = null
        try {
            assertEquals(Color.RED, x.getPixel(144, 128))
            assertEquals(0, Color.alpha(x.getPixel(128, 144)))
            assertEquals(Color.RED, y.getPixel(128, 144))
            assertEquals(0, Color.alpha(y.getPixel(144, 128)))
            assertEquals(Color.RED, x.getPixel(128, 128))
            assertEquals(0, Color.alpha(x.getPixel(148, 148)))
            assertEquals(0, Color.alpha(eraser.getPixel(144, 128)))
            assertEquals(Color.RED, eraser.getPixel(128, 144))
            assertArrayEquals(pixels(x), pixels(preview))
            val encoded = ByteArrayOutputStream().use {
                check(x.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            }
            val reopened = requireNotNull(BitmapFactory.decodeByteArray(encoded, 0, encoded.size))
            png = reopened
            assertArrayEquals(pixels(x), pixels(reopened))
        } finally {
            listOf(x, y, eraser, preview).forEach(Bitmap::recycle)
            png?.recycle()
        }
    }

    @Test fun actualFingerWithTiltSelectedKeepsRoundPressureFallbackAndNamedReopen() {
        val activity = rule.activity
        val directory = Files.createTempDirectory(activity.cacheDir.toPath(), "gz-stylus-finger-").toFile()
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = directory
            override fun getCacheDir() = directory
        }
        val baseline = ProDocument(listOf(ProLayer("", name = "Finger ink", kind = ProLayerKind.DRAWING)),
            background = ProBackground.TRANSPARENT, canvasSize = size)
        val live = mutableStateOf(baseline)
        val session = mutableStateOf(ProWorkspaceSession())
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val title = "Pen option finger proof"
        try {
            rule.setContent {
                if (mounted.value) key(generation.intValue) {
                    CompositionLocalProvider(LocalContext provides context) {
                        MaterialTheme {
                            ProWorkspaceScreenContent(document = live.value, onDocument = { live.value = it },
                                onBack = {}, onSwitch = {}, session = session.value, onSession = { session.value = it })
                        }
                    }
                }
            }
            rule.openProTool("Paint")
            rule.onNodeWithText("Brush dynamics", substring = false).performScrollTo().performClick()
            rule.onNodeWithText("Stylus pressure", substring = false).performScrollTo().performClick()
            val tilt = rule.onNodeWithTag("pro-brush-stylus-tilt")
            tilt.performScrollTo()
            tilt.assertIsNotSelected().assertIsEnabled().performTouchInput { click(center) }
            tilt.assertIsSelected()
            rule.onNodeWithTag("pro-canvas").performTouchInput {
                val span = minOf(width, height) * .19f
                swipe(center - Offset(span, 0f), center + Offset(span, 0f))
            }
            rule.waitUntil(15_000) { live.value.layers.single().brushDynamics.size == 1 }
            val edit = rule.runOnIdle {
                assertEquals(1, session.value.history.undo.size)
                val captured = live.value.layers.single().brushDynamics.single().dynamics
                assertTrue(captured.settings.pressure)
                assertTrue(captured.pressures.size > 1 && captured.pressures.all { it == 255 })
                assertTrue(captured.tilts.isEmpty())
                assertEquals(26, JSONObject(ProStore.encode(live.value)).getInt("version"))
                live.value
            }
            rule.onNodeWithContentDescription("Undo").performClick()
            rule.waitUntil(15_000) { live.value == baseline }
            rule.onNodeWithContentDescription("Redo").performClick()
            rule.waitUntil(15_000) { live.value == edit }
            rule.onNodeWithTag("workspace-options").performClick()
            rule.onNodeWithTag("workspace-command-save").performClick()
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(title)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog())).performClick()
            rule.waitUntil(15_000) { session.value.saveTarget.savedRef?.name == title }
            val saved = requireNotNull(ProStore.loadNamed(context, title))
            assertEquals(edit, saved.content.document)
            rule.runOnIdle {
                live.value = ProDocument()
                session.value = ProWorkspaceSession()
                generation.intValue++
            }
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Open a photo or create a canvas from Options.").fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithTag("workspace-options").performTouchInput { click(center) }
            rule.onNodeWithText("Open project…", substring = false).performScrollTo().performTouchInput { click(center) }
            rule.onNodeWithText(title, substring = false).performScrollTo().performTouchInput { click(center) }
            rule.waitUntil(15_000) { live.value == edit && session.value.saveTarget.savedRef == saved.project }
            assertTrue(live.value.layers.single().brushDynamics.single().dynamics.tilts.isEmpty())
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            ProStore.delete(context, title)
            directory.deleteRecursively()
        }
    }

    private fun record(root: JSONObject) =
        root.getJSONArray("layers").getJSONObject(0).getJSONArray("brushDynamics").getJSONObject(0)

    private fun render(document: ProDocument, preview: Boolean = false): Bitmap =
        ProRaster.renderWithLoader(document, size.width, size.height, preview = preview) { _, _, _ ->
            error("Drawing artboard must not load photo assets")
        }

    private fun pixels(bitmap: Bitmap): IntArray {
        assertEquals(size.width, bitmap.width)
        assertEquals(size.height, bitmap.height)
        return IntArray(size.width * size.height).also {
            bitmap.getPixels(it, 0, size.width, 0, 0, size.width, size.height)
        }
    }

    private fun event(tool: Int, tilt: Float, orientation: Float, pointers: Int = 1,
                      action: Int = MotionEvent.ACTION_DOWN): MotionEvent =
        MotionEvent.obtain(0L, 1L, action, pointers,
            Array(pointers) { index -> MotionEvent.PointerProperties().apply {
                id = 11 + index
                toolType = tool
            } },
            Array(pointers) { MotionEvent.PointerCoords().apply {
                x = 16f
                y = 32f
                pressure = .4f
                this.orientation = orientation
                setAxisValue(MotionEvent.AXIS_TILT, tilt)
            } },
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)

    private inline fun MotionEvent.useEvent(block: (MotionEvent) -> Unit) {
        try { block(this) } finally { recycle() }
    }
}
