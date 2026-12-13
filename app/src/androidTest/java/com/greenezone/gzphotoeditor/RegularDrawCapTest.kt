package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.BrushPoint
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.InkStroke
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.ui.RegularCanvasViewportKey
import com.greenezone.gzphotoeditor.ui.imageSpace
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RegularDrawCapTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun finalBrushStrokeSurvivesTheCapAndNamedReopen() {
        val background = Color.rgb(19, 37, 71)
        val original = solidSource(background)
        val positions = List(STROKE_LIMIT - 1) { index ->
            (8 + (index % 16) * 9) to (10 + (index / 16) * 9)
        }
        val retained = positions.map { (x, y) ->
            InkStroke(
                points = listOf(BrushPoint(x.toFloat() / WIDTH, y.toFloat() / HEIGHT),
                    BrushPoint((x + 4).toFloat() / WIDTH, y.toFloat() / HEIGHT)),
                color = Color.GREEN, thickness = .025f, opacity = 1f
            )
        }
        val seeded = EditDocument(creative = CreativeDocument(strokes = retained))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val seedName = "Draw cap seed"
        val resultName = "Draw cap result"
        val sentinel = byteArrayOf(13, 25, 47)

        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.png("draw-cap-source", original)
            val destination = fixture.png("draw-cap-result", sentinel)
            assertTrue(ProjectStore.save(fixture.storage, seedName, source, seeded))
            val seed = requireNotNull(ProjectStore.loadNamed(fixture.storage, seedName))
            assertEquals(seedName, seed.project.name)
            assertEquals(seeded, seed.content.document)

            lateinit var checkpoint: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openProject(seedName, restoredPhoto = true)
                val opened = editor.awaitRegular {
                    it.uri == source && it.precision == null && it.savedRef == seed.project && it.document == seeded
                }
                assertTrue(opened.history.undo.isEmpty())
                assertTrue(opened.history.redo.isEmpty())

                val tools = compose.onNodeWithTag("photo-tools")
                val draw = hasText("Draw", substring = false) and hasClickAction()
                compose.waitUntil(15_000) { tools.isDisplayed() && canvas().isDisplayed() }
                tools.performScrollToNode(draw)
                val drawChip = compose.onNode(draw and hasAnyAncestor(hasTestTag("photo-tools")))
                drawChip.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                drawChip.assertIsSelected()

                val brush = compose.onNode(hasText("Brush", substring = false) and hasClickAction() and
                    hasAnyAncestor(hasTestTag("regular-draw-actions")))
                val thickness = compose.onNode(hasContentDescription("Adjust Brush thickness", substring = false) and isEnabled())
                compose.waitUntil(15_000) { thickness.isDisplayed() }
                brush.assertIsDisplayed().assertIsEnabled().assertIsSelected()
                thickness.assertIsDisplayed().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(BRUSH_WIDTH)) }
                assertEquals(BRUSH_WIDTH,
                    thickness.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
                tapExposedDrawCanvas(showChrome = false)
                tools.assertDoesNotExist()

                drag(ACCEPTED_Y)
                val completed = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.uri == source && it.document.creative.strokes.size == STROKE_LIMIT
                }
                val added = completed.document.creative.strokes.last()
                assertEquals(Color.WHITE, added.color)
                assertEquals(BRUSH_WIDTH, added.thickness, 0f)
                assertEquals(1f, added.opacity, 0f)
                assertFalse(added.erase)
                assertEquals(START_X, added.points.first().x, .005f)
                assertEquals(ACCEPTED_Y, added.points.first().y, .005f)
                assertEquals(END_X, added.points.last().x, .005f)
                assertEquals(ACCEPTED_Y, added.points.last().y, .005f)
                assertEquals(seeded.copy(creative = seeded.creative.copy(strokes = retained + added)), completed.document)
                assertEquals(opened.contentRevision + 1, completed.contentRevision)
                assertEquals(listOf(seeded), completed.history.undo)
                assertTrue(completed.history.redo.isEmpty())

                drag(REFUSED_Y)
                tapExposedDrawCanvas(showChrome = true)
                tools.assertIsDisplayed()
                val capNotice = "Drawing layer limit reached. Clear some strokes first."
                editor.waitText(capNotice)
                compose.onNodeWithText(capNotice, substring = false).assertIsDisplayed()
                val refused = editor.awaitRegular { it.ownerId == completed.ownerId && it.uri == source }
                assertEquals("Refused stroke changed the revision", completed.contentRevision, refused.contentRevision)
                assertEquals("Refused stroke changed the document", completed.document, refused.document)
                assertEquals("Refused stroke changed the history", completed.history, refused.history)

                // Saving before Undo verifies the live result as well as the acknowledged checkpoint.
                editor.openMountedPhotoOption("Save project as…")
                editor.waitText("Save editable project")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(resultName)
                compose.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                editor.waitText("Project saved on your phone")
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, resultName))
                assertEquals(resultName, named.project.name)
                assertEquals(source, named.content.image)
                assertEquals(completed.document, named.content.document)
                val saved = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == named.project }
                assertEquals(completed.contentRevision, saved.contentRevision)
                assertEquals(completed.document, saved.document)
                assertEquals(completed.document, saved.clean)
                assertEquals(completed.history, saved.history)
                assertEquals(source, saved.uri)
                assertEquals(opened.sourceId, saved.sourceId)
                assertEquals(opened.sourceRevision, saved.sourceRevision)

                editor.undo()
                val undone = editor.awaitRegular { it.ownerId == saved.ownerId && it.document == seeded }
                assertTrue(undone.history.undo.isEmpty())
                assertEquals(listOf(completed.document), undone.history.redo)
                editor.redo()
                checkpoint = editor.awaitRegular {
                    it.ownerId == saved.ownerId && it.savedRef == named.project && it.document == completed.document
                }
                assertEquals(undone.contentRevision + 1, checkpoint.contentRevision)
                assertEquals(completed.history, checkpoint.history)
            }

            fixture.withEditor(compose) { editor ->
                val cold = editor.awaitRegular {
                    it.ownerId == checkpoint.ownerId && it.savedRef == checkpoint.savedRef &&
                        it.uri == source && it.document == checkpoint.document
                }
                assertEquals(checkpoint.history, cold.history)
                assertEquals(checkpoint.clean, cold.clean)
                editor.openProject(resultName, restoredPhoto = true)
                editor.awaitRegular {
                    it.ownerId != cold.ownerId && it.savedRef == cold.savedRef &&
                        it.uri == source && it.document == checkpoint.document
                }
                editor.waitText("Project restored")
                editor.sendOrdinaryPng(destination) { assertArrayEquals(sentinel, fixture.read(destination)) }
                editor.waitText("Saved ${WIDTH} × ${HEIGHT}", substring = true)
            }

            val output = fixture.read(destination)
            val png = requireNotNull(BitmapFactory.decodeByteArray(output, 0, output.size))
            try {
                assertEquals(WIDTH, png.width)
                assertEquals(HEIGHT, png.height)
                positions.forEachIndexed { index, (x, y) ->
                    assertEquals("Retained stroke " + (index + 1), Color.GREEN, png.getPixel(x + 2, y))
                }
                val acceptedRow = (ACCEPTED_Y * HEIGHT).toInt()
                assertEquals(Color.WHITE, png.getPixel(185, acceptedRow))
                assertEquals(Color.WHITE, png.getPixel(210, acceptedRow))
                val refusedRow = (REFUSED_Y * HEIGHT).toInt()
                for (x in 166..223) {
                    assertEquals("Refused stroke at x=" + x, background, png.getPixel(x, refusedRow))
                }
            } finally {
                png.recycle()
            }
            assertEquals(seed, ProjectStore.loadNamed(fixture.storage, seedName))
            assertArrayEquals(original, fixture.read(source))
        }
    }

    private fun canvas() = compose.onNodeWithContentDescription(
        "Photo editing canvas. Tap to hide or show tools.", substring = false
    )

    private fun tapExposedDrawCanvas(showChrome: Boolean) {
        val target = canvas().assertIsDisplayed()
        val node = target.fetchSemanticsNode()
        val visible = node.boundsInRoot
        val origin = node.positionInRoot
        val fit = imageSpace(node.size.width.toFloat(), node.size.height.toFloat(), WIDTH, HEIGHT)
        val image = Rect(
            left = origin.x + fit.left,
            top = origin.y + fit.top,
            right = origin.x + fit.left + fit.w,
            bottom = origin.y + fit.top + fit.h
        )
        val header = if (showChrome) null else compose.onNodeWithTag("workspace-header")
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val actions = if (showChrome) null else compose.onNodeWithTag("regular-draw-actions")
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val restoreNoticeBottom = if (showChrome) null else compose.onAllNodesWithText("Project restored", substring = false)
            .fetchSemanticsNodes().maxOfOrNull { it.boundsInRoot.bottom }
        val exposed = Rect(
            left = maxOf(image.left, visible.left),
            top = maxOf(image.top, visible.top, header?.bottom ?: visible.top, restoreNoticeBottom ?: visible.top),
            right = minOf(image.right, visible.right),
            bottom = minOf(image.bottom, visible.bottom, actions?.top ?: visible.bottom)
        )
        // Use an off-center interior point so this checks a different part of the exposed image.
        val rootTap = Offset(exposed.left + exposed.width * .3f, exposed.top + exposed.height * .4f)
        val localTap = rootTap - origin
        val view = node.config[RegularCanvasViewportKey]
        val measurements = "showChrome=$showChrome, canvas=$visible at $origin, image=$image, " +
            "header=$header, restoreNoticeBottom=$restoreNoticeBottom, drawActions=$actions, " +
            "exposed=$exposed, rootTap=$rootTap, localTap=$localTap, viewport=$view"
        assertTrue("No exposed fitted Draw image with an interior touch point. $measurements",
            exposed.width >= 4f && exposed.height >= 4f)
        assertEquals(measurements, "DRAW", view.tool)
        assertEquals(measurements, 1f, view.zoom, 0f)
        assertEquals(measurements, 0f, view.panX, 0f)
        assertEquals(measurements, 0f, view.panY, 0f)
        val brush = requireNotNull(view.draw) { "No mounted Draw state. $measurements" }
        assertFalse(measurements, brush.eraser)
        assertNull(measurements, brush.strokeMode)
        assertEquals(measurements, Color.WHITE, brush.color)
        assertEquals(measurements, BRUSH_WIDTH, brush.thickness, 0f)
        assertEquals(measurements, 1f, brush.opacity, 0f)
        try {
            target.performTouchInput { click(localTap) }
            compose.waitUntil(15_000) {
                if (showChrome) compose.onNodeWithTag("photo-tools").isDisplayed()
                else compose.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isEmpty()
            }
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError("Physical Draw canvas tap did not toggle the controls. $measurements", timeout)
        }
    }

    private fun drag(y: Float) {
        val target = canvas().assertIsDisplayed()
        val size = target.fetchSemanticsNode().size
        val scale = minOf(size.width.toFloat() / WIDTH, size.height.toFloat() / HEIGHT)
        val fittedWidth = WIDTH * scale
        val fittedHeight = HEIGHT * scale
        val left = (size.width - fittedWidth) / 2f
        val top = (size.height - fittedHeight) / 2f
        fun point(x: Float) = Offset(left + fittedWidth * x, top + fittedHeight * y)
        target.performTouchInput {
            down(point(START_X))
            moveTo(point(.75f), delayMillis = 90)
            moveTo(point(END_X), delayMillis = 90)
            up()
        }
    }

    private fun solidSource(color: Int): ByteArray {
        val source = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        try {
            source.eraseColor(color)
            return ByteArrayOutputStream().also { assertTrue(source.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                .toByteArray()
        } finally {
            source.recycle()
        }
    }

    private companion object {
        const val WIDTH = 256
        const val HEIGHT = 128
        const val STROKE_LIMIT = 160
        const val BRUSH_WIDTH = .05f
        const val START_X = .66f
        const val END_X = .86f
        const val ACCEPTED_Y = .625f
        const val REFUSED_Y = .82f
    }
}
