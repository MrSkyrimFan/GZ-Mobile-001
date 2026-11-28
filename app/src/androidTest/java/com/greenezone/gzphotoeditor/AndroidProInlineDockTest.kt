package com.greenezone.gzphotoeditor

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.CurveChannel
import com.greenezone.gzphotoeditor.editor.CurveMath
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerKind
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProInlineDockTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun fixture(): ProDocument =
        ProDocument(layers = listOf(
            ProLayer("", name = "Lower adjustment", kind = ProLayerKind.ADJUSTMENT),
            ProLayer("", name = "Upper adjustment", kind = ProLayerKind.ADJUSTMENT)
        ), canvasSize = ProPixelSize(64, 64), background = ProBackground.WHITE)

    private fun mount(initial: ProDocument, narrow: Boolean):
        Pair<androidx.compose.runtime.MutableState<ProDocument>,
            androidx.compose.runtime.MutableState<ProWorkspaceSession>> {
        val document = mutableStateOf(initial)
        val session = mutableStateOf(ProWorkspaceSession(panelExpanded = false))
        rule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, if (narrow) 2f else density.fontScale)) {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    Box(if (narrow) Modifier.requiredWidth(320.dp).fillMaxHeight() else Modifier.fillMaxHeight()) {
                        ProWorkspaceScreenContent(
                            document = document.value, onDocument = { document.value = it },
                            onBack = {}, onSwitch = {}, session = session.value, onSession = { session.value = it }
                        )
                    }
                }
            }
        }
        return document to session
    }

    private fun screenshot(name: String) {
        val folder = File(rule.activity.filesDir, "pre-video-a-ui").apply { check(isDirectory || mkdirs()) }
        val image = rule.onRoot().captureToImage().asAndroidBitmap()
        File(folder, name).outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    @Test fun toolsExpandsInlineAndPeerAndLayerTapsDoNotEditContent() {
        val initial = fixture()
        val (document, session) = mount(initial, narrow = false)
        val tools = rule.onNodeWithTag("workspace-tools")
        val before = tools.fetchSemanticsNode().boundsInWindow
        rule.onNodeWithTag("pro-tool-strip").assertDoesNotExist()
        tools.performTouchInput { click(center) }
        tools.performTouchInput { click(center) }
        val strip = rule.onNodeWithTag("pro-tool-strip")
        strip.assertIsDisplayed()
        assertEquals(before, tools.fetchSemanticsNode().boundsInWindow)
        rule.onAllNodes(isDialog()).assertCountEquals(0)
        rule.onAllNodesWithTag("pro-active-deck").assertCountEquals(1)
        rule.onNodeWithTag("pro-layer-1").performScrollTo().assertIsNotSelected()
            .performTouchInput { click(center) }
        rule.onNodeWithTag("pro-layer-1").assertIsSelected()
        assertEquals(1, rule.runOnIdle { session.value.selectedLayer })
        screenshot("pro-inline-layers.png")
        rule.openProTool("Blend")
        rule.onAllNodesWithTag("pro-layer-opacity").assertCountEquals(1)
        rule.onNodeWithTag("pro-layer-properties-target")
            .assertTextEquals("Upper adjustment")
        screenshot("pro-layer-properties.png")
        rule.openProTool("Canvas")
        rule.onNodeWithTag("pro-tool-canvas").assertIsSelected()
        rule.onNodeWithTag("pro-layer-opacity").assertDoesNotExist()
        rule.onAllNodesWithTag("pro-active-deck").assertCountEquals(1)
        rule.onAllNodes(isDialog()).assertCountEquals(0)
        assertEquals(initial, rule.runOnIdle { document.value })
        assertTrue(rule.runOnIdle { session.value.history.undo.isEmpty() })
        rule.onNodeWithContentDescription("Collapse tools").performTouchInput { click(center) }
        strip.assertDoesNotExist()
        assertEquals(before, tools.fetchSemanticsNode().boundsInWindow)
    }

    @Test fun changingAdjustmentControlInvalidatesThePreviousSliderCallback() {
        val initial = fixture()
        val (document, session) = mount(initial, narrow = false)
        rule.openProTool("Adjustments")
        val slider = rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress) and
            hasAnyAncestor(hasTestTag("pro-active-deck"))).performScrollTo()
        val previous = requireNotNull(slider.fetchSemanticsNode().config[SemanticsActions.SetProgress].action)
        rule.onNodeWithText("Contrast", substring = false).performScrollTo().performTouchInput { click(center) }
        rule.runOnIdle {
            previous(0.55f)
            assertEquals(initial, document.value)
            assertTrue(session.value.history.undo.isEmpty())
        }
        slider.performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(0.55f) }
        rule.runOnIdle {
            assertEquals(0f, document.value.layers.first().edits.grade.exposure, 0f)
            assertEquals(0.55f, document.value.layers.first().edits.grade.contrast, .001f)
            assertEquals(initial.layers.last(), document.value.layers.last())
            assertEquals(1, session.value.history.undo.size)
        }
    }

    @Test fun changingInlineLayerInvalidatesThePreviousLayerAction() {
        val initial = fixture()
        val (document, session) = mount(initial, narrow = false)
        rule.openProTool("Layers")
        val duplicate = rule.onNodeWithText("Duplicate", substring = false).performScrollTo()
        val previous = requireNotNull(duplicate.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        rule.onNodeWithTag("pro-layer-1").performScrollTo().performTouchInput { click(center) }
        rule.onNodeWithTag("pro-layer-1").assertIsSelected()
        rule.runOnIdle {
            previous()
            assertEquals(initial, document.value)
            assertTrue(session.value.history.undo.isEmpty())
        }
        duplicate.performScrollTo().performTouchInput { click(center) }
        rule.runOnIdle {
            assertEquals(
                initial.layers.map { it.name } + "Upper adjustment copy",
                document.value.layers.map { it.name }
            )
            assertEquals(initial.layers, document.value.layers.take(2))
            assertEquals(1, session.value.history.undo.size)
        }
    }

    @Test fun changingCurveChannelAndKnotInvalidatesThePreviousSlider() {
        val initial = fixture()
        val (document, session) = mount(initial, narrow = false)
        rule.openProTool("Adjustments")
        rule.onNodeWithText("Curves", substring = false).performScrollTo().performTouchInput { click(center) }
        val slider = rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress) and
            hasAnyAncestor(hasTestTag("pro-active-deck"))).performScrollTo()
        val previous = requireNotNull(slider.fetchSemanticsNode().config[SemanticsActions.SetProgress].action)
        rule.onNodeWithText("Red", substring = false).performScrollTo().performTouchInput { click(center) }
        rule.onNodeWithText("Shadows", substring = false).performScrollTo().performTouchInput { click(center) }
        rule.runOnIdle {
            previous(0.36f)
            assertEquals(initial, document.value)
            assertTrue(session.value.history.undo.isEmpty())
        }
        slider.performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(0.36f) }
        rule.runOnIdle {
            val untouched = initial.layers.first().edits.grade
            val changed = document.value.layers.first().edits.grade
            assertEquals(
                CurveMath.get(untouched, CurveChannel.MASTER),
                CurveMath.get(changed, CurveChannel.MASTER)
            )
            assertEquals(0.36f, CurveMath.get(changed, CurveChannel.RED).values[1], .001f)
            assertEquals(initial.layers.last(), document.value.layers.last())
            assertEquals(1, session.value.history.undo.size)
        }
    }

    @Test fun staleCanvasActionCannotRestoreOlderLayerState() {
        val initial = fixture()
        val (document, session) = mount(initial, narrow = false)
        rule.openProTool("Canvas")
        val black = rule.onNodeWithText("Black", substring = false).performScrollTo()
        val previous = requireNotNull(black.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        rule.openProTool("Layers")
        rule.onNodeWithTag("pro-layer-visibility-1").performScrollTo()
            .performTouchInput { click(center) }
        val newer = rule.runOnIdle {
            assertFalse(document.value.layers.last().visible)
            assertEquals(1, session.value.history.undo.size)
            document.value
        }
        rule.runOnIdle {
            previous()
            assertEquals(newer, document.value)
            assertEquals(1, session.value.history.undo.size)
        }
        rule.openProTool("Canvas")
        black.performScrollTo().performTouchInput { click(center) }
        rule.runOnIdle {
            assertEquals(newer.copy(background = ProBackground.BLACK), document.value)
            assertEquals(2, session.value.history.undo.size)
        }
    }

    @Test fun leavingInlineAddRevokesThePreviousCreationAction() {
        val initial = fixture()
        val (document, session) = mount(initial, narrow = false)
        rule.openProTool("Layers")
        val add = rule.onNodeWithText("+ Add layer", substring = false).performScrollTo()
        add.performTouchInput { click(center) }
        val adjustment = rule.onNodeWithText("Adjustment layer", substring = false).performScrollTo()
        val previous = requireNotNull(adjustment.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        rule.openProTool("Canvas")
        rule.runOnIdle {
            previous()
            assertEquals(initial, document.value)
            assertTrue(session.value.history.undo.isEmpty())
        }
        rule.openProTool("Layers")
        add.performScrollTo().performTouchInput { click(center) }
        adjustment.performScrollTo().performTouchInput { click(center) }
        rule.runOnIdle {
            assertEquals(initial.layers, document.value.layers.take(2))
            assertEquals(ProLayerKind.ADJUSTMENT, document.value.layers.last().kind)
            assertEquals(3, document.value.layers.size)
            assertEquals(1, session.value.history.undo.size)
        }
    }

    @Test fun changingTransformAxisRevokesThePreviousSlider() {
        val (document, session) = mount(fixture(), narrow = false)
        rule.openProTool("Layers")
        rule.onNodeWithText("+ Add layer", substring = false).performScrollTo()
            .performTouchInput { click(center) }
        rule.onNodeWithText("Shape layer", substring = false).performScrollTo()
            .performTouchInput { click(center) }
        rule.openProTool("Transform")
        val slider = rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress) and
            hasAnyAncestor(hasTestTag("pro-active-deck"))).performScrollTo()
        val previous = requireNotNull(slider.fetchSemanticsNode().config[SemanticsActions.SetProgress].action)
        val initial = rule.runOnIdle { document.value }
        rule.onNodeWithText("X", substring = false).performScrollTo().performTouchInput { click(center) }
        rule.runOnIdle {
            previous(.7f)
            assertEquals(initial, document.value)
            assertEquals(1, session.value.history.undo.size)
        }
        slider.performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(.7f) }
        rule.runOnIdle {
            assertEquals(initial.layers.last().scale, document.value.layers.last().scale, 0f)
            assertEquals(.7f, document.value.layers.last().x, .001f)
            assertEquals(initial.layers.dropLast(1), document.value.layers.dropLast(1))
            assertEquals(2, session.value.history.undo.size)
        }
    }

    @Test fun activeProDeckAndInlineRowsRemainReachableInNarrowLargeTextLandscape() {
        rule.runOnIdle { rule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        rule.waitUntil(5_000) {
            rule.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        }
        val initial = fixture()
        val (document, session) = mount(initial, narrow = true)
        val density = rule.activity.resources.displayMetrics.density
        val tools = rule.onNodeWithTag("workspace-tools")
        val start = tools.fetchSemanticsNode().boundsInWindow
        tools.performTouchInput { click(center) }
        val row = rule.onNodeWithTag("pro-layer-1").performScrollTo()
        screenshot("pro-inline-landscape-layers.png")
        val rowBounds = row.fetchSemanticsNode().boundsInWindow
        val visibility = rule.onNodeWithTag("pro-layer-visibility-1").performScrollTo()
        val visibilityBounds = visibility.fetchSemanticsNode().boundsInWindow
        val minimum = 48 * density
        val deckBounds = rule.onNodeWithTag("pro-active-deck").fetchSemanticsNode().boundsInWindow
        assertTrue("Layer row $rowBounds in deck $deckBounds: minimum $minimum px",
            rowBounds.width + 1 >= minimum && rowBounds.height + 1 >= minimum)
        assertTrue("Visibility $visibilityBounds in deck $deckBounds: minimum $minimum px",
            visibilityBounds.width + 1 >= minimum && visibilityBounds.height + 1 >= minimum)
        assertFalse(rowBounds.overlaps(visibilityBounds))
        row.performScrollTo().assertIsDisplayed().performTouchInput { click(center) }
        row.assertIsSelected()
        rule.openProTool("Canvas")
        val canvasTool = rule.onNodeWithTag("pro-tool-canvas")
        canvasTool.assertIsSelected().assertIsDisplayed()
        assertTrue(canvasTool.fetchSemanticsNode().boundsInWindow.height + 1 >= 48 * density)
        rule.onNodeWithTag("pro-active-deck").performTouchInput { swipeUp() }
        rule.onNodeWithTag("pro-canvas-backgrounds").performScrollTo()
        rule.onNodeWithText("Black", substring = false).assertIsDisplayed().performTouchInput { click(center) }
        assertEquals(ProBackground.BLACK, rule.runOnIdle { document.value.background })
        assertEquals(1, rule.runOnIdle { session.value.history.undo.size })
        rule.onNodeWithTag("pro-canvas").assertIsDisplayed()
        val toggle = rule.onNodeWithContentDescription("Collapse tools")
        toggle.assertIsDisplayed()
        assertTrue(toggle.fetchSemanticsNode().boundsInWindow.height + 1 >= 48 * density)
        screenshot("pro-inline-landscape-large-text.png")
        assertTrue(start.height + 1 >= 48 * density)
        assertEquals(start, tools.fetchSemanticsNode().boundsInWindow)
    }
}
