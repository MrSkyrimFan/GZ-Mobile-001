package com.greenezone.gzphotoeditor

import android.content.ContextWrapper
import android.graphics.Color
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerKind
import com.greenezone.gzphotoeditor.editor.ProMath
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ShapeKind
import com.greenezone.gzphotoeditor.editor.ShapeOverlay
import com.greenezone.gzphotoeditor.editor.withNewLayerId
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProOpacityTouchTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val slider get() = rule.onNodeWithTag("pro-layer-opacity")

    @Test
    fun measuredPhysicalOpacityDragCommitsOnlyItsSelectedLayerOnce() {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-opacity-touch-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        fun shape(name: String, color: Int) = ProLayer(
            uri = "", name = name, kind = ProLayerKind.SHAPE,
            edits = EditDocument(creative = CreativeDocument(shapes = listOf(
                ShapeOverlay(kind = ShapeKind.RECTANGLE, color = color, filled = true)
            )))
        ).withNewLayerId()
        val target = shape("Zero opacity shape", Color.RED).copy(opacity = 0f)
        val sibling = shape("Protected sibling", Color.BLUE).copy(x = .2f, y = .2f, scale = .2f)
        val initial = ProDocument(listOf(target, sibling), canvasSize = ProPixelSize(64, 64))
        assertTrue(ProMath.valid(initial))
        var mounted by mutableStateOf(true)
        var document by mutableStateOf(initial)
        var session by mutableStateOf(ProWorkspaceSession(
            documentEstablished = true, selectedLayer = 0, resetDocument = initial
        ))
        var phase = "mount"
        var pointerDown = false
        var coordinates = "not measured"

        fun details(): String {
            val state = rule.runOnIdle { document to session }
            val node = rule.onAllNodesWithTag("pro-layer-opacity").fetchSemanticsNodes().singleOrNull()
            val bounds = node?.let {
                val origin = it.positionInRoot
                val full = Rect(origin.x, origin.y, origin.x + it.size.width, origin.y + it.size.height)
                val progress = it.config[SemanticsProperties.ProgressBarRangeInfo]
                val description = if (it.config.contains(SemanticsProperties.StateDescription)) {
                    it.config[SemanticsProperties.StateDescription]
                } else "<absent>"
                val inner = it.layoutInfo.coordinates
                val innerPosition = inner.positionInRoot()
                val innerFull = Rect(innerPosition.x, innerPosition.y,
                    innerPosition.x + inner.size.width, innerPosition.y + inner.size.height)
                "full=$full clipped=${it.boundsInRoot} inner=$innerFull " +
                    "innerClipped=${inner.boundsInRoot()} progress=$progress state=$description"
            } ?: "slider absent"
            val current = state.first.layers.getOrNull(state.second.selectedLayer)
            val metrics = activity.resources.displayMetrics
            return "phase=$phase $bounds $coordinates density=${metrics.density} " +
                "densityDpi=${metrics.densityDpi} modelOpacity=${current?.opacity} " +
                "opacityBits=${current?.opacity?.toRawBits()} selected=${state.second.selectedLayer} " +
                "layerId=${current?.layerId} workId=${state.second.saveTarget.workId} " +
                "ownerId=${state.second.ownerId} contentRevision=${state.second.contentRevision} " +
                "sourceRevision=${state.second.sourceRevision} undo=${state.second.history.undo.size} " +
                "redo=${state.second.history.redo.size}"
        }

        fun record() { Log.i("ProOpacityTouch", details()) }

        try {
            rule.setContent {
                if (mounted) CompositionLocalProvider(LocalContext provides context) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        ProWorkspaceScreenContent(
                            document = document, onDocument = { document = it },
                            onBack = {}, onSwitch = {}, session = session, onSession = { session = it }
                        )
                    }
                }
            }
            rule.waitUntil(15_000) {
                rule.onAllNodesWithContentDescription("Pro editable composition", substring = false)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            rule.openProTool("Transform")
            rule.onNodeWithTag("pro-transform-opacity-help").performScrollTo().assertIsDisplayed()
                .assertTextEquals("This layer has 0% opacity. Open Layer properties and raise Opacity to use Transform.")
            rule.onNodeWithText("Precise transform", substring = false).performScrollTo().assertIsNotEnabled()
            rule.onNodeWithText("Layer properties", substring = false).performScrollTo().assertIsDisplayed()
                .assertIsEnabled().performTouchInput { click(center) }

            phase = "measure"
            slider.performScrollTo().assertIsDisplayed().assertIsEnabled()
            val node = slider.fetchSemanticsNode()
            val origin = node.positionInRoot
            val full = Rect(origin.x, origin.y, origin.x + node.size.width, origin.y + node.size.height)
            val visible = node.boundsInRoot
            assertTrue("Nonempty physical Slider", full.width > 2f && full.height > 2f)
            assertEquals("Full left edge visible", full.left, visible.left, 1f)
            assertEquals("Full right edge visible", full.right, visible.right, 1f)
            assertEquals("Full top edge visible", full.top, visible.top, 1f)
            assertEquals("Full bottom edge visible", full.bottom, visible.bottom, 1f)
            assertEquals(0f, node.config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
            assertEquals(0f..1f, node.config[SemanticsProperties.ProgressBarRangeInfo].range)

            // Material3 expands semantics beyond the pointer-input contents. Measure both.
            val inner = node.layoutInfo.coordinates
            assertTrue("Slider input layout is attached", inner.isAttached)
            val innerOrigin = inner.positionInRoot()
            val innerFull = Rect(innerOrigin.x, innerOrigin.y,
                innerOrigin.x + inner.size.width, innerOrigin.y + inner.size.height)
            val innerVisible = inner.boundsInRoot()
            val rootBounds = inner.findRootCoordinates().boundsInRoot()
            assertTrue("Nonempty Slider input contents", innerFull.width > 2f && innerFull.height > 2f)
            assertEquals("Input left edge visible", innerFull.left, innerVisible.left, 1f)
            assertEquals("Input right edge visible", innerFull.right, innerVisible.right, 1f)
            assertEquals("Input top edge visible", innerFull.top, innerVisible.top, 1f)
            assertEquals("Input bottom edge visible", innerFull.bottom, innerVisible.bottom, 1f)

            // DOWN must enter actual contents. A distinct held move checks the uncommitted draft.
            val startRoot = Offset(innerFull.left + innerFull.width * .25f, innerFull.center.y)
            val middleRoot = innerFull.center
            // Keep the declared right-edge endpoint as a bounded in-window drag overshoot.
            val endRoot = Offset(full.right - 1f, innerFull.center.y)
            for (point in listOf(startRoot, middleRoot)) {
                assertTrue("DOWN and held move enter actual input contents: $point in $innerVisible",
                    innerVisible.contains(point))
            }
            for (point in listOf(startRoot, middleRoot, endRoot)) {
                assertTrue("Measured physical point is reachable: $point in $visible", visible.contains(point))
                assertTrue("Physical point stays in the composition root: $point in $rootBounds",
                    rootBounds.contains(point))
            }
            val start = startRoot - visible.topLeft
            val middle = middleRoot - visible.topLeft
            val endpoint = endRoot - visible.topLeft
            coordinates = "root=[$startRoot,$middleRoot,$endRoot] local=[$start,$middle,$endpoint] " +
                "measuredInput=$innerFull inputVisible=$innerVisible rootBounds=$rootBounds"
            val before = rule.runOnIdle { document to session }
            assertEquals(initial, before.first)
            assertEquals(0, before.second.selectedLayer)
            assertEquals(target.layerId, before.first.layers[before.second.selectedLayer].layerId)
            record()

            phase = "held intermediate"
            slider.performTouchInput {
                down(start)
                pointerDown = true
                moveTo(middle, delayMillis = 200)
            }
            rule.waitUntil(15_000) {
                val value = slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
                value > 0f && value < 1f
            }
            record()
            assertEquals("A held physical gesture changes only the preview draft", before,
                rule.runOnIdle { document to session })
            assertEquals(sibling, rule.runOnIdle { document.layers.last() })
            val held = slider.assertIsDisplayed().assertIsEnabled().fetchSemanticsNode()
            assertEquals("Physical control remains at the measured position", visible, held.boundsInRoot)
            assertEquals(node.positionInRoot, held.positionInRoot)
            assertEquals(node.size, held.size)
            val heldInner = held.layoutInfo.coordinates
            assertTrue("Held Slider input layout remains attached", heldInner.isAttached)
            assertEquals(innerOrigin, heldInner.positionInRoot())
            assertEquals(inner.size, heldInner.size)
            assertEquals(innerVisible, heldInner.boundsInRoot())

            phase = "released endpoint"
            slider.performTouchInput {
                moveTo(endpoint, delayMillis = 200)
                up()
            }
            pointerDown = false
            rule.waitUntil(15_000) {
                document.layers.first().opacity == 1f &&
                    session.history.undo.size == before.second.history.undo.size + 1
            }
            record()
            val revised = rule.runOnIdle { document to session }
            assertEquals(initial.copy(layers = listOf(target.copy(opacity = 1f), sibling)), revised.first)
            assertEquals(before.first, revised.second.history.undo.last().document)
            assertEquals(before.second.history.undo, revised.second.history.undo.dropLast(1))
            assertTrue(revised.second.history.redo.isEmpty())
            assertEquals(before.second.contentRevision + 1L, revised.second.contentRevision)
            assertEquals(before.second.sourceRevision, revised.second.sourceRevision)
            assertEquals(before.second.selectedLayer, revised.second.selectedLayer)
            assertEquals(before.second.ownerId, revised.second.ownerId)
            assertEquals(before.second.saveTarget, revised.second.saveTarget)

            phase = "transform and history"
            rule.openProTool("Transform")
            rule.onNodeWithTag("pro-transform-opacity-help").assertDoesNotExist()
            rule.onNodeWithText("Precise transform", substring = false).performScrollTo().assertIsEnabled()
            rule.onNodeWithContentDescription("Undo", substring = false).assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            rule.waitUntil(15_000) { document == initial }
            rule.onNodeWithTag("pro-transform-opacity-help").performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("Precise transform", substring = false).performScrollTo().assertIsNotEnabled()
            assertEquals(before.second.history.undo, rule.runOnIdle { session.history.undo })
            assertEquals(revised.first, rule.runOnIdle { session.history.redo.last().document })
            rule.onNodeWithContentDescription("Redo", substring = false).assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            rule.waitUntil(15_000) { document == revised.first }
            rule.onNodeWithTag("pro-transform-opacity-help").assertDoesNotExist()
            rule.onNodeWithText("Precise transform", substring = false).performScrollTo().assertIsEnabled()
            assertEquals(revised.second.history, rule.runOnIdle { session.history })
            assertEquals(sibling, rule.runOnIdle { document.layers.last() })
            assertEquals(before.second.ownerId, rule.runOnIdle { session.ownerId })
            assertEquals(before.second.saveTarget, rule.runOnIdle { session.saveTarget })
            assertEquals(before.second.sourceRevision, rule.runOnIdle { session.sourceRevision })
            phase = "complete"
            record()
        } catch (error: Throwable) {
            val diagnostic = runCatching { details() }.getOrElse { "phase=$phase diagnostics unavailable: $it" }
            Log.e("ProOpacityTouch", diagnostic, error)
            throw AssertionError("Measured physical opacity failure: $diagnostic").apply { initCause(error) }
        } finally {
            if (pointerDown) runCatching { slider.performTouchInput { cancel() } }
            rule.runOnIdle { mounted = false }
            rule.waitForIdle()
            check(folder.deleteRecursively())
        }
    }
}
