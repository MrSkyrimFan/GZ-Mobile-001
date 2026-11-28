package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProHistoryEntry
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerKind
import com.greenezone.gzphotoeditor.editor.ShapeOverlay
import com.greenezone.gzphotoeditor.ui.ProCanvasFrame
import com.greenezone.gzphotoeditor.ui.ProObjectGeometry
import com.greenezone.gzphotoeditor.ui.ProSection
import com.greenezone.gzphotoeditor.ui.ProViewportSemanticsKey
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProObjectInteractionTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private var document by mutableStateOf(ProDocument())
    private var session by mutableStateOf(ProWorkspaceSession())
    private val canvas get() = rule.onNodeWithTag("pro-canvas")
    private val touchRadius get() = rule.activity.resources.displayMetrics.density * 24f

    @Test fun newShapeHandlesAndPrecisionKeepOneHistoryStepEachWithRealPixels() {
        val backdrop = shape("Red backdrop", Color.RED, .92f, .82f)
        open(ProDocument(layers = listOf(backdrop)), selected = 0, section = ProSection.LAYERS)
        tap("+ Add layer", scroll = true)
        tap("Shape layer")
        rule.runOnIdle {
            assertEquals(ProSection.STYLE, session.section)
            assertEquals(1, session.selectedLayer)
            assertEquals(ProLayerKind.SHAPE, document.layers[1].kind)
        }
        tap("Filled", scroll = true)
        zoomAndPan()

        val beforeResize = rule.runOnIdle { document }
        val resizeHistory = rule.runOnIdle { session.history }
        val created = beforeResize.layers[1]
        val fill = created.edits.creative.shapes.single().color
        val projection = frame()
        val startGeometry = objectFrame(created, projection)
        val resize = requireNotNull(startGeometry.resize).position
        val rotate = requireNotNull(startGeometry.rotate).position
        canvas.performTouchInput { click(resize) }
        canvas.performTouchInput { click(rotate) }
        rule.onNodeWithTag("workspace-tools").assertIsDisplayed()
        rule.runOnIdle {
            assertEquals(beforeResize, document)
            assertEquals(resizeHistory, session.history)
            assertTrue(session.chromeVisible)
        }

        val smaller = created.copy(scale = .64f)
        val reduced = objectFrame(smaller, projection)
        val topGuide = (reduced.corners[0] + reduced.corners[1]) / 2f
        val sample = imagePoint(projection, created.x + .155f, created.y)
        waitForPixel(sample, fill)
        val sinceInput = SystemClock.elapsedRealtime()
        canvas.performTouchInput {
            down(0, resize)
            moveTo(0, startGeometry.center + (resize - startGeometry.center) * .64f)
        }
        observeGuideAndPixels(sinceInput, topGuide, sample, Color.RED)
        rule.runOnIdle {
            assertEquals("A held resize must stay out of the saved document", beforeResize, document)
            assertEquals(resizeHistory, session.history)
        }
        canvas.performTouchInput { up(0) }

        val resizedDocument = rule.runOnIdle {
            val resized = document.layers[1]
            assertEquals(.64f, resized.scale, .002f)
            assertEquals(created.copy(scale = resized.scale), resized)
            assertEquals(backdrop, document.layers[0])
            assertEquals(resizeHistory.undo.size + 1, session.history.undo.size)
            assertTrue(session.history.redo.isEmpty())
            assertEquals(ProSection.STYLE, session.section)
            document
        }
        historyButton("Undo")
        rule.runOnIdle { assertEquals(beforeResize, document) }
        historyButton("Redo")
        rule.runOnIdle { assertEquals(resizedDocument, document) }

        val beforeRotate = frame()
        val resized = resizedDocument.layers[1]
        val rotationGeometry = objectFrame(resized, beforeRotate)
        val rotation = requireNotNull(rotationGeometry.rotate).position
        val destination = rotationGeometry.center + rotateBy(rotation - rotationGeometry.center, 60f)
        assertTrue(destination.x in 0f..beforeRotate.width && destination.y in 0f..beforeRotate.height)
        val rotationPixel = imagePoint(beforeRotate, resized.x + .113f, resized.y)
        waitForPixel(rotationPixel, fill)
        val rotateHistory = rule.runOnIdle { session.history.undo.size }
        canvas.performTouchInput { swipe(rotation, destination) }
        waitForPixel(rotationPixel, Color.RED)

        val rotatedDocument = rule.runOnIdle {
            val rotated = document.layers[1]
            assertEquals(60f, rotated.rotationDegrees, .5f)
            assertEquals(resized.copy(rotationDegrees = rotated.rotationDegrees), rotated)
            assertEquals(backdrop, document.layers[0])
            assertEquals(rotateHistory + 1, session.history.undo.size)
            assertTrue(session.chromeVisible)
            document
        }

        tap("Precise transform", scroll = true)
        tap("Apply")
        rule.runOnIdle {
            assertEquals(rotatedDocument, document)
            assertEquals(rotateHistory + 1, session.history.undo.size)
        }

        tap("Precise transform", scroll = true)
        input("X position (%)", "56")
        tap("Apply")
        val newXDocument = rule.runOnIdle {
            val adjusted = document.layers[1]
            assertEquals(.56f, adjusted.x, .0001f)
            // Exact comparison catches rounding applied to untouched fields.
            assertEquals(rotatedDocument.layers[1].copy(x = adjusted.x), adjusted)
            assertEquals(rotateHistory + 2, session.history.undo.size)
            document
        }

        tap("Precise transform", scroll = true)
        input("X position (%)", "58")
        input("Y position (%)", "46")
        input("Scale (%)", "79")
        input("Rotation (°)", "-35")
        tap("Apply")
        val preciseDocument = rule.runOnIdle {
            val precise = document.layers[1]
            assertEquals(.58f, precise.x, .0001f)
            assertEquals(.46f, precise.y, .0001f)
            assertEquals(.79f, precise.scale, .0001f)
            assertEquals(-35f, precise.rotationDegrees, .0001f)
            assertEquals(newXDocument.layers[1].copy(x = precise.x, y = precise.y,
                scale = precise.scale, rotationDegrees = precise.rotationDegrees), precise)
            assertEquals(backdrop, document.layers[0])
            assertEquals(rotateHistory + 3, session.history.undo.size)
            document
        }
        historyButton("Undo")
        rule.runOnIdle { assertEquals(newXDocument, document) }
        historyButton("Redo")
        rule.runOnIdle { assertEquals(preciseDocument, document) }
    }

    @Test fun secondPointerAndLatePlatformCancelNeverOverwriteNewerWorkOrHistory() {
        val bottom = shape("Independent red", Color.RED, .94f, .82f)
        val selected = shape("Selected blue", Color.BLUE, .30f, .22f).copy(rotationDegrees = 28f)
        val original = ProDocument(layers = listOf(bottom, selected))
        open(original, selected = 1, section = ProSection.STYLE)
        val baseline = rule.runOnIdle { session }
        val projection = frame()
        val center = objectFrame(selected, projection).center
        val destination = center + Offset(projection.w * .23f, 0f)
        val oldCenter = imagePoint(projection, selected.x, selected.y)
        waitForPixel(oldCenter, Color.BLUE)

        // Hold a real, visible draft before a second finger cancels it.
        canvas.performTouchInput {
            down(0, center)
            moveTo(0, destination)
        }
        waitForPixel(oldCenter, Color.RED)
        rule.runOnIdle {
            assertSame(original, document)
            assertEquals(baseline.history, session.history)
        }
        canvas.performTouchInput {
            down(1, center - Offset(0f, 25f))
            up(1)
            up(0)
        }
        waitForPixel(oldCenter, Color.BLUE)
        rule.runOnIdle {
            assertSame(original, document)
            assertEquals(baseline.history, session.history)
            assertTrue(session.chromeVisible)
        }

        // Hold the same draft, then install a newer document and history
        // through the actual composable's host. Cancel only after that frame.
        canvas.performTouchInput {
            down(0, center)
            moveTo(0, destination)
        }
        waitForPixel(oldCenter, Color.RED)
        val nextBottom = shape("Newer independent green", Color.GREEN, .94f, .82f)
        val newer = original.copy(layers = listOf(nextBottom, selected))
        val authoritative = rule.runOnIdle {
            val current = session
            val past = ProHistoryEntry(original, current.resetDocument, 1, current.saveTarget)
            val next = ProHistoryEntry(newer, current.resetDocument, 1, current.saveTarget)
            val edited = current.copy(contentRevision = current.contentRevision + 1,
                history = current.history.checkpoint(past, next))
            document = newer
            session = edited
            edited
        }
        val exposed = imagePoint(projection, .22f, .50f)
        waitForPixel(exposed, Color.GREEN)
        canvas.performTouchInput { cancel() }

        rule.runOnIdle {
            assertSame(newer, document)
            assertEquals(authoritative.contentRevision, session.contentRevision)
            assertEquals(authoritative.history, session.history)
            assertEquals(1, session.selectedLayer)
            assertTrue(session.chromeVisible)
        }
        waitForPixel(oldCenter, Color.BLUE)
        waitForPixel(exposed, Color.GREEN)
        historyButton("Undo")
        rule.runOnIdle { assertEquals(original, document) }
        historyButton("Redo")
        rule.runOnIdle { assertEquals(newer, document) }
    }

    private fun open(initial: ProDocument, selected: Int, section: ProSection) {
        document = initial
        session = ProWorkspaceSession(documentEstablished = true, selectedLayer = selected,
            section = section, resetDocument = initial)
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                ProWorkspaceScreenContent(
                    document = document, onDocument = { document = it },
                    onBack = {}, onSwitch = {}, session = session, onSession = { session = it }
                )
            }
        }
        rule.onNodeWithContentDescription("Pro editable composition").assertIsDisplayed()
    }

    private fun shape(name: String, color: Int, width: Float, height: Float) = ProLayer(
        uri = "", name = name, kind = ProLayerKind.SHAPE,
        edits = EditDocument(creative = CreativeDocument(shapes = listOf(
            ShapeOverlay(color = color, filled = true, width = width, height = height)
        )))
    )

    private fun zoomAndPan() {
        canvas.performTouchInput {
            val span = minOf(width, height) * .13f
            val shift = Offset(span * .26f, span * .22f)
            down(0, center - Offset(span, 0f))
            down(1, center + Offset(span, 0f))
            updatePointerTo(0, center + shift - Offset(span * 1.45f, 0f))
            updatePointerTo(1, center + shift + Offset(span * 1.45f, 0f))
            move()
            up(1)
            up(0)
        }
        val view = canvas.fetchSemanticsNode().config[ProViewportSemanticsKey]
        assertTrue(view.zoom in 1.4f..1.5f)
        assertTrue(abs(view.x - .5f) > .01f || abs(view.y - .5f) > .01f)
    }

    private fun frame(): ProCanvasFrame {
        val node = canvas.fetchSemanticsNode()
        // These fixtures use a square artboard. Its exact raster edge cancels from
        // the screen projection, including after a zoom-triggered preview resize.
        return ProCanvasFrame(node.size.width.toFloat(), node.size.height.toFloat(), 1000, 1000,
            node.config[ProViewportSemanticsKey])
    }

    private fun objectFrame(layer: ProLayer, projection: ProCanvasFrame) =
        requireNotNull(ProObjectGeometry.project(layer, projection, touchRadius))

    private fun imagePoint(frame: ProCanvasFrame, x: Float, y: Float) =
        frame.screen(x * frame.imageWidth, y * frame.imageHeight)

    private fun rotateBy(point: Offset, degrees: Float): Offset {
        val angle = degrees * (PI.toFloat() / 180f)
        return Offset(point.x * cos(angle) - point.y * sin(angle),
            point.x * sin(angle) + point.y * cos(angle))
    }

    private fun tap(label: String, scroll: Boolean = false) {
        val node = rule.onNodeWithText(label, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().performTouchInput { click(center) }
    }

    private fun input(label: String, text: String) {
        rule.onNode(hasText(label, substring = false) and hasSetTextAction())
            .performTextReplacement(text)
    }

    private fun historyButton(description: String) {
        rule.onNodeWithContentDescription(description).assertIsEnabled().performTouchInput { click(center) }
    }

    private fun waitForPixel(point: Offset, expected: Int) {
        var sampled = 0
        try {
            rule.waitUntil(15_000) {
                val image = canvas.captureToImage().asAndroidBitmap()
                try {
                    sampled = sample(image, point)
                    nearColor(sampled, expected)
                } finally { image.recycle() }
            }
        } catch (failure: ComposeTimeoutException) {
            throw AssertionError("Expected pixel at $point: " +
                "wanted=${expected.toUInt().toString(16)} observed=${sampled.toUInt().toString(16)}", failure)
        }
    }

    private fun observeGuideAndPixels(since: Long, guide: Offset, pixel: Offset, expected: Int) {
        var guideAt: Long? = null
        var pixelsAt: Long? = null
        rule.waitUntil(15_000) {
            val image = canvas.captureToImage().asAndroidBitmap()
            try {
                val elapsed = SystemClock.elapsedRealtime() - since
                if (guideAt == null && (-4..4).any { dy -> (-4..4).any { dx ->
                    nearColor(sample(image, guide + Offset(dx.toFloat(), dy.toFloat())), 0xFF96E5C2.toInt())
                } }) guideAt = elapsed
                if (pixelsAt == null && nearColor(sample(image, pixel), expected)) pixelsAt = elapsed
                guideAt != null && pixelsAt != null
            } finally { image.recycle() }
        }
        Log.i("GzProObjectTiming", "resize dispatch→guide=${guideAt}ms dispatch→correct-pixels=${pixelsAt}ms emulator observation")
    }

    private fun sample(bitmap: Bitmap, point: Offset) =
        bitmap.getPixel(point.x.roundToInt(), point.y.roundToInt())

    private fun nearColor(actual: Int, expected: Int) =
        abs(Color.red(actual) - Color.red(expected)) <= 3 &&
            abs(Color.green(actual) - Color.green(expected)) <= 3 &&
            abs(Color.blue(actual) - Color.blue(expected)) <= 3
}
