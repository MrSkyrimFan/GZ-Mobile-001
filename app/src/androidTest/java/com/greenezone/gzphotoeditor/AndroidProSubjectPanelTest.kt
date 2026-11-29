package com.greenezone.gzphotoeditor

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerKind
import com.greenezone.gzphotoeditor.editor.ProSubjectHintKind
import com.greenezone.gzphotoeditor.ui.ProSubjectPanel
import com.greenezone.gzphotoeditor.ui.ProSubjectPanelState
import com.greenezone.gzphotoeditor.ui.ProSubjectPreview
import com.greenezone.gzphotoeditor.ui.ProSubjectProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProSubjectPanelTest {
    @get:Rule val rule = createComposeRule()
    private val image = ProLayer(uri = "content://subject-test/one", name = "Garden photo",
        layerId = "16000000-0000-4000-8000-000000000001")
    private val imageId = checkNotNull(image.layerId)

    @Test
    fun keepAndRemoveSelectTheGuideAndOnlyReadyPreviewCanBeAppliedToTheDisplayedImage() {
        val actions = mutableListOf<Pair<String, String>>()
        var state by mutableStateOf(ProSubjectPanelState(imageId))
        rule.setContent {
            Host {
                ProSubjectPanel(
                    image, state, true, null,
                    onHint = { id, kind ->
                        actions += id to kind.name
                        state = state.copy(hint = kind)
                    },
                    onUndoGuide = { actions += it to "undo" },
                    onClearGuides = { actions += it to "clear" },
                    onRun = {
                        actions += it to "run"
                        state = state.copy(progress = ProSubjectProgress.RUNNING)
                    },
                    onCancel = { actions += it to "cancel" },
                    onPreview = { id, beforeAfter ->
                        actions += id to beforeAfter.name
                        state = state.copy(preview = beforeAfter)
                    },
                    onApply = { actions += it to "apply" }
                )
            }
        }
        subject("target").assertTextContains("Garden photo · Image")
        subject("keep").assertIsSelected()
        subject("remove").assertIsNotSelected()
        subject("run").assertIsNotEnabled()
        subject("status").assertTextContains("Use Keep to mark part of the subject.")
        subject("apply").assertDoesNotExist()

        touch("remove")
        subject("remove").assertIsSelected()
        touch("keep")
        rule.runOnIdle { state = state.copy(keepCount = 1) }
        subject("status").assertTextContains("Use Remove to mark part of the background.")
        subject("run").assertIsNotEnabled()
        rule.runOnIdle { state = state.copy(keepCount = 1, removeCount = 1, canRun = true) }
        touch("undo-guide")
        touch("clear-guides")
        touch("run")
        subject("status").assertTextContains("Finding the subject…")
        subject("keep").assertIsNotEnabled()
        subject("apply").assertDoesNotExist()

        rule.runOnIdle {
            state = state.copy(progress = ProSubjectProgress.READY, preview = ProSubjectPreview.AFTER, canApply = true)
        }
        subject("after").assertIsSelected()
        touch("before")
        subject("before").assertIsSelected()
        touch("after")
        touch("apply")
        rule.runOnIdle {
            assertEquals(listOf("REMOVE", "KEEP", "undo", "clear", "run", "BEFORE", "AFTER", "apply")
                .map { imageId to it }, actions)
        }
    }

    @Test
    fun stalePreviewCannotBeAppliedAndOnlyItsNamedRunningWorkCanBeCancelled() {
        var cancelled: String? = null
        var runTarget: String? = null
        var applyCalls = 0
        var active by mutableStateOf(true)
        var state by mutableStateOf(ProSubjectPanelState(
            imageId, keepCount = 2, removeCount = 1, progress = ProSubjectProgress.OUTDATED
        ))
        rule.setContent {
            Host {
                ProSubjectPanel(
                    image, state, active, null,
                    onHint = { _, _ -> },
                    onUndoGuide = {},
                    onClearGuides = {},
                    onRun = {
                        runTarget = it
                        active = false
                        state = state.copy(progress = ProSubjectProgress.RUNNING)
                    },
                    onCancel = {
                        cancelled = it
                        active = true
                        state = state.copy(progress = ProSubjectProgress.OUTDATED)
                    },
                    onPreview = { _, _ -> },
                    onApply = { applyCalls++ }
                )
            }
        }
        subject("run").assertTextContains("Update preview")
        subject("before").assertDoesNotExist()
        subject("after").assertDoesNotExist()
        subject("apply").assertDoesNotExist()
        touch("run")
        subject("remove").assertIsNotEnabled()
        subject("undo-guide").assertIsNotEnabled()
        subject("run").assertDoesNotExist()
        touch("cancel")
        subject("run").assertIsEnabled()
        subject("cancel").assertDoesNotExist()
        rule.runOnIdle {
            assertEquals(imageId, runTarget)
            assertEquals(imageId, cancelled)
            assertEquals(0, applyCalls)
        }
    }

    @Test
    fun switchingToAnotherImageOrShapeNeverShowsTheOldTargetsPreviewOrActions() {
        var target by mutableStateOf(image)
        var state by mutableStateOf(ProSubjectPanelState(
            imageId, keepCount = 1, removeCount = 1, progress = ProSubjectProgress.READY,
            preview = ProSubjectPreview.AFTER
        ))
        val applied = mutableListOf<String>()
        rule.setContent {
            Host {
                ProSubjectPanel(
                    target, state, true, null,
                    onHint = { _, _ -> }, onUndoGuide = {}, onClearGuides = {}, onRun = {},
                    onCancel = {}, onPreview = { _, _ -> }, onApply = { applied += it }
                )
            }
        }
        subject("apply").assertIsEnabled()
        val nextId = "16000000-0000-4000-8000-000000000002"
        rule.runOnIdle { target = target.copy(name = "Beach photo", layerId = nextId) }
        subject("target").assertTextContains("Beach photo · Image")
        subject("after").assertDoesNotExist()
        subject("apply").assertDoesNotExist()
        subject("keep").assertDoesNotExist()
        rule.runOnIdle { state = state.copy(layerId = nextId) }
        touch("apply")
        rule.runOnIdle { target = target.copy(kind = ProLayerKind.SHAPE) }
        subject("status").assertTextContains("Select an image layer to cut out its subject.")
        subject("apply").assertDoesNotExist()
        rule.runOnIdle { assertEquals(listOf(nextId), applied) }
    }

    @Test
    fun narrowDeckAtDoubleTextScaleKeepsReachableNonOverlappingActualTouchTargets() {
        val taps = mutableListOf<String>()
        rule.setContent {
            Host(fontScale = 2f) {
                ProSubjectPanel(
                    image,
                    ProSubjectPanelState(
                        imageId, keepCount = 1, removeCount = 1, progress = ProSubjectProgress.READY,
                        canApply = true
                    ),
                    true, null,
                    onHint = { _, kind -> taps += kind.name },
                    onUndoGuide = {}, onClearGuides = {}, onRun = {}, onCancel = {},
                    onPreview = { _, view -> taps += view.name },
                    onApply = { taps += it }
                )
            }
        }
        val density = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
        fun checkPair(left: String, right: String) {
            val l = subject(left).performScrollTo().assertIsDisplayed().fetchSemanticsNode()
            val r = subject(right).performScrollTo().assertIsDisplayed().fetchSemanticsNode()
            for (node in listOf(l, r)) {
                assertTrue(node.size.width / density >= 47.5f)
                assertTrue(node.size.height / density >= 47.5f)
            }
            assertTrue(l.boundsInRoot.right <= r.boundsInRoot.left)
        }
        checkPair("keep", "remove")
        checkPair("before", "after")
        touch("keep")
        touch("after")
        touch("apply")
        rule.runOnIdle { assertEquals(listOf("KEEP", "AFTER", imageId), taps) }
    }

    private fun subject(tag: String) = rule.onNodeWithTag("pro-subject-$tag")

    private fun touch(tag: String) {
        subject(tag).performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    @Composable
    private fun Host(fontScale: Float = 1f, content: @Composable () -> Unit) {
        val density = LocalDensity.current.density
        CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Box(Modifier.width(320.dp).verticalScroll(rememberScrollState())) { content() }
            }
        }
    }
}
