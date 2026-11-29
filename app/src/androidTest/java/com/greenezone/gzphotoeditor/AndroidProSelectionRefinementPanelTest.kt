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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProSelectionRefinementKind
import com.greenezone.gzphotoeditor.ui.ProSelectionRefinementPanel
import com.greenezone.gzphotoeditor.ui.ProSelectionRefinementPanelState
import com.greenezone.gzphotoeditor.ui.ProSelectionRefinementSpec
import com.greenezone.gzphotoeditor.ui.ProSelectionRefinementTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProSelectionRefinementPanelTest {
    @get:Rule val rule = createComposeRule()

    private val target = ProSelectionRefinementTarget(
        "70000000-0000-4000-8000-000000000001", 3L,
        "70000000-0000-4000-8000-000000000002", 17L, 4L, ProPixelSize(4032, 3024), 11L
    )

    @Test
    fun operationAndNativePixelRadiusMustMatchThePreviewBeforeItCanBeApplied() {
        val changes = mutableListOf<Pair<ProSelectionRefinementTarget, ProSelectionRefinementSpec>>()
        val previews = mutableListOf<Pair<ProSelectionRefinementTarget, ProSelectionRefinementSpec>>()
        val applied = mutableListOf<Pair<ProSelectionRefinementTarget, ProSelectionRefinementSpec>>()
        var state by mutableStateOf(ProSelectionRefinementPanelState(target))
        rule.setContent {
            Host {
                ProSelectionRefinementPanel(
                    target, "Travel photo", state, true, null,
                    onChange = { owner, spec ->
                        changes += owner to spec
                        state = state.copy(spec = spec)
                    },
                    onPreview = { owner, spec ->
                        previews += owner to spec
                        state = state.copy(previewed = spec)
                    },
                    onApply = { owner, spec -> applied += owner to spec },
                    onRevert = { state = state.copy(previewed = null) }
                )
            }
        }
        control("target").assertTextContains("Travel photo · Selection")
        control("grow").assertIsSelected()
        control("apply").assertIsNotEnabled()
        control("revert").assertIsNotEnabled()
        touch("shrink")
        control("shrink").assertIsSelected()
        control("grow").assertIsNotSelected()
        setRadius(9)
        control("units").assertTextContains("Radius 9 px on the 4032 × 3024 artboard")
        control("radius").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "9 px"))
        touch("preview")
        control("apply").assertIsEnabled()
        rule.runOnIdle { assertTrue(applied.isEmpty()) }

        touch("feather")
        control("apply").assertIsNotEnabled()
        control("status").assertTextContains("Preview again to see the new settings.")
        setRadius(16)
        touch("preview")
        touch("apply")
        val shrink = ProSelectionRefinementSpec(ProSelectionRefinementKind.SHRINK, 9)
        val feather = ProSelectionRefinementSpec(ProSelectionRefinementKind.FEATHER, 16)
        rule.runOnIdle {
            assertEquals(listOf(
                target to shrink.copy(radiusPx = 4), target to shrink,
                target to feather.copy(radiusPx = 9), target to feather
            ), changes)
            assertEquals(listOf(target to shrink, target to feather), previews)
            assertEquals(listOf(target to feather), applied)
        }
    }

    @Test
    fun revertRemainsReachableDuringOwnedPreviewAndRebindSuppressesOldSelectionActions() {
        var activeTarget by mutableStateOf(target)
        var state by mutableStateOf(ProSelectionRefinementPanelState(target))
        var enabled by mutableStateOf(true)
        val reverted = mutableListOf<ProSelectionRefinementTarget>()
        val applied = mutableListOf<ProSelectionRefinementTarget>()
        rule.setContent {
            Host {
                ProSelectionRefinementPanel(
                    activeTarget, "Flower", state, enabled, null,
                    onChange = { _, spec -> state = state.copy(spec = spec) },
                    onPreview = { _, _ ->
                        state = state.copy(rendering = true)
                        enabled = false
                    },
                    onApply = { owner, _ -> applied += owner },
                    onRevert = { owner ->
                        reverted += owner
                        enabled = true
                        state = state.copy(rendering = false, previewed = null)
                    }
                )
            }
        }
        touch("preview")
        control("status").assertTextContains("Preparing the refinement preview…")
        control("grow").assertIsNotEnabled()
        control("radius").assertIsNotEnabled()
        control("preview").assertIsNotEnabled()
        control("apply").assertIsNotEnabled()
        touch("revert")
        control("preview").assertIsEnabled()
        control("apply").assertIsNotEnabled()

        rule.runOnIdle { state = state.copy(previewed = state.spec) }
        control("apply").assertIsEnabled()
        touch("revert")
        control("apply").assertIsNotEnabled()
        rule.runOnIdle {
            state = state.copy(previewed = state.spec)
            activeTarget = target.copy(selectionRevision = target.selectionRevision + 1L)
        }
        control("apply").assertDoesNotExist()
        control("revert").assertDoesNotExist()
        control("status").assertTextContains("Draw a selection on an editable layer first.")
        rule.runOnIdle { state = ProSelectionRefinementPanelState(activeTarget) }
        control("apply").assertIsNotEnabled()
        control("preview").assertIsEnabled()
        rule.runOnIdle {
            assertEquals(listOf(target, target), reverted)
            assertTrue(applied.isEmpty())
        }
    }

    @Test
    fun narrowAtDoubleTextKeepsThreeDistinctOperationTargetsAndExactRadiusLimits() {
        val changes = mutableListOf<ProSelectionRefinementSpec>()
        var state by mutableStateOf(ProSelectionRefinementPanelState(target))
        rule.setContent {
            Host(fontScale = 2f) {
                ProSelectionRefinementPanel(
                    target, "Garden image", state, true, null,
                    onChange = { _, spec ->
                        changes += spec
                        state = state.copy(spec = spec)
                    },
                    onPreview = { _, spec -> state = state.copy(previewed = spec) },
                    onApply = { _, _ -> },
                    onRevert = { state = state.copy(previewed = null) }
                )
            }
        }
        val density = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
        val buttons = listOf("grow", "shrink", "feather").map {
            control(it).performScrollTo().assertIsDisplayed().fetchSemanticsNode()
        }
        for (node in buttons) {
            assertTrue(node.size.width / density >= 47.5f)
            assertTrue(node.size.height / density >= 47.5f)
        }
        assertTrue(buttons[0].boundsInRoot.right <= buttons[1].boundsInRoot.left)
        assertTrue(buttons[1].boundsInRoot.right <= buttons[2].boundsInRoot.left)
        touch("feather")
        setRadius(1)
        setRadius(16)
        touch("preview")
        control("apply").performScrollTo().assertIsDisplayed().assertIsEnabled()
        rule.runOnIdle { assertEquals(listOf(4, 1, 16), changes.map { it.radiusPx }) }
    }

    private fun setRadius(value: Int) {
        control("radius").performScrollTo().assertIsEnabled().performSemanticsAction(SemanticsActions.SetProgress) {
            assertTrue(it(value.toFloat()))
        }
    }

    private fun touch(tag: String) {
        control(tag).performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun control(tag: String) = rule.onNodeWithTag("pro-selection-refinement-$tag")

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
