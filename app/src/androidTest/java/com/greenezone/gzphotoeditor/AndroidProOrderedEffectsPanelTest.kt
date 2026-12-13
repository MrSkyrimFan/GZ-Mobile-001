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
import com.greenezone.gzphotoeditor.editor.ProEffectInstance
import com.greenezone.gzphotoeditor.editor.ProEffectOwner
import com.greenezone.gzphotoeditor.editor.ProEffectScope
import com.greenezone.gzphotoeditor.editor.ProEffectStack
import com.greenezone.gzphotoeditor.editor.ProPixelEffect
import com.greenezone.gzphotoeditor.ui.ProOrderedEffectSetting
import com.greenezone.gzphotoeditor.ui.ProOrderedEffectTarget
import com.greenezone.gzphotoeditor.ui.ProOrderedEffectsPanel
import com.greenezone.gzphotoeditor.ui.ProOrderedEffectsTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProOrderedEffectsPanelTest {
    @get:Rule val rule = createComposeRule()

    private val owner = ProEffectOwner(ProEffectScope.LAYER_CONTENT, id(1))
    private val target = ProOrderedEffectsTarget(id(2), 9L, owner, 17L, 5L)
    private val threshold = ProEffectInstance(id(11), ProPixelEffect.THRESHOLD)
    private val invert = ProEffectInstance(id(12), ProPixelEffect.INVERT)

    @Test
    fun addSelectStrengthAndAmountEditOnlyTheirOwnedEffect() {
        var stack by mutableStateOf(ProEffectStack(owner))
        var selectedId by mutableStateOf<String?>(null)
        val additions = mutableListOf<Pair<ProOrderedEffectsTarget, ProPixelEffect>>()
        val selections = mutableListOf<ProOrderedEffectTarget>()
        val finished = mutableListOf<Pair<ProOrderedEffectTarget, ProOrderedEffectSetting>>()
        rule.setContent {
            Host {
                ProOrderedEffectsPanel(
                    target, "Garden photo", stack, selectedId, true, true, null,
                    onAdd = { layer, kind ->
                        additions += layer to kind
                        val item = if (kind == ProPixelEffect.THRESHOLD) threshold else invert
                        stack = checkNotNull(stack.append(item))
                        selectedId = item.id
                    },
                    onSelect = {
                        selections += it
                        selectedId = it.effectId
                    },
                    onEnabled = { _, _ -> },
                    onStrength = { effect, strength ->
                        val old = stack.effects.single { it.id == effect.effectId }
                        assertEquals(target, effect.layer)
                        stack = checkNotNull(stack.replace(old.copy(strength = strength)))
                    },
                    onAmount = { effect, amount ->
                        val old = stack.effects.single { it.id == effect.effectId }
                        assertEquals(target, effect.layer)
                        stack = checkNotNull(stack.replace(old.copy(amount = amount)))
                    },
                    onValueFinished = { effect, setting -> finished += effect to setting },
                    onMoveBefore = { _, _ -> },
                    onRemove = {}
                )
            }
        }
        control("target").assertTextContains("Garden photo · Effects")
        control("selected").assertDoesNotExist()
        touch("add")
        control("add-none").assertDoesNotExist()
        control("add-grayscale").assertExists()
        control("add-posterize").assertExists()
        touch("add-threshold")
        control("selected").assertTextContains("Threshold")
        instance(threshold.id).assertIsSelected()
        setValue("strength", 102f)
        control("strength-value").assertTextContains("Effect strength · 40%")
        setValue("amount", .75f)
        control("amount-value").assertTextContains("Threshold amount · 191")

        touch("add")
        touch("add-invert")
        instance(invert.id).assertIsSelected()
        control("selected").assertTextContains("Invert colors")
        control("amount").assertDoesNotExist()
        touchInstance(threshold.id)
        instance(threshold.id).assertIsSelected()
        control("amount-value").assertTextContains("Threshold amount · 191")
        rule.runOnIdle {
            assertEquals(listOf(target to ProPixelEffect.THRESHOLD, target to ProPixelEffect.INVERT), additions)
            val selected = ProOrderedEffectTarget(target, threshold.id)
            assertEquals(listOf(selected), selections)
            assertEquals(listOf(selected to ProOrderedEffectSetting.STRENGTH,
                selected to ProOrderedEffectSetting.AMOUNT), finished)
            assertEquals(listOf(threshold.copy(strength = 102, amount = .75f), invert), stack.effects)
        }
    }

    @Test
    fun duplicateKindsKeepDistinctStableRowsThroughMovesToggleAndRemoval() {
        val first = invert
        val second = invert.copy(id = id(13))
        val last = threshold
        var stack by mutableStateOf(ProEffectStack(owner, listOf(first, second, last)))
        var selected by mutableStateOf(second.id)
        val moves = mutableListOf<Pair<ProOrderedEffectTarget, String?>>()
        val toggles = mutableListOf<Pair<ProOrderedEffectTarget, Boolean>>()
        val removed = mutableListOf<ProOrderedEffectTarget>()
        rule.setContent {
            Host {
                ProOrderedEffectsPanel(
                    target, "Garden photo", stack, selected, true, true, null,
                    onAdd = { _, _ -> }, onSelect = { selected = it.effectId },
                    onEnabled = { effect, enabled ->
                        toggles += effect to enabled
                        val old = stack.effects.single { it.id == effect.effectId }
                        stack = checkNotNull(stack.replace(old.copy(enabled = enabled)))
                    },
                    onStrength = { _, _ -> }, onAmount = { _, _ -> }, onValueFinished = { _, _ -> },
                    onMoveBefore = { effect, peer ->
                        moves += effect to peer
                        stack = checkNotNull(stack.moveBefore(effect.effectId, peer))
                    },
                    onRemove = {
                        removed += it
                        stack = checkNotNull(stack.remove(it.effectId))
                    }
                )
            }
        }
        instance(second.id).assertIsSelected().assertTextContains("2. Invert colors")
        instance(first.id).assertIsNotSelected().assertIsEnabled()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "On"))
        touch("move-up")
        control("move-up").assertIsNotEnabled()
        instance(second.id).assertIsSelected().assertTextContains("1. Invert colors")
        touch("move-down")
        touch("move-down")
        control("move-down").assertIsNotEnabled()
        instance(second.id).assertIsSelected().assertTextContains("3. Invert colors")
        touch("enabled")
        instance(second.id).assertTextContains("3. Invert colors · Off").assertIsEnabled()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Off"))
        touchInstance(first.id)
        instance(first.id).assertIsSelected()
        touchInstance(second.id)
        instance(second.id).assertIsSelected().assertIsEnabled()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Off"))
        control("enabled").assertTextContains("Enable effect")
        touch("enabled")
        instance(second.id).assertIsEnabled()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "On"))
        touch("remove")
        instance(second.id).assertDoesNotExist()
        control("selected").assertDoesNotExist()
        rule.runOnIdle {
            val expected = ProOrderedEffectTarget(target, second.id)
            assertEquals(listOf(expected to first.id, expected to last.id, expected to null), moves)
            assertEquals(listOf(expected to false, expected to true), toggles)
            assertEquals(listOf(expected), removed)
            assertEquals(listOf(first, last), stack.effects)
        }
    }

    @Test
    fun busyOldOwnerAndMissingSelectionNeverExposeAnEditableReplacement() {
        var current by mutableStateOf(target)
        var stack by mutableStateOf(ProEffectStack(owner, listOf(threshold)))
        var enabled by mutableStateOf(true)
        var selectedId by mutableStateOf(threshold.id)
        val commands = mutableListOf<ProOrderedEffectTarget>()
        rule.setContent {
            Host {
                ProOrderedEffectsPanel(
                    current, "Target image", stack, selectedId, enabled, true, null,
                    onAdd = { _, _ -> }, onSelect = { commands += it },
                    onEnabled = { effect, _ -> commands += effect }, onStrength = { effect, _ -> commands += effect },
                    onAmount = { effect, _ -> commands += effect }, onValueFinished = { effect, _ -> commands += effect },
                    onMoveBefore = { effect, _ -> commands += effect }, onRemove = { commands += it }
                )
            }
        }
        rule.runOnIdle { enabled = false }
        control("add").assertIsNotEnabled()
        control("strength").assertIsNotEnabled()
        control("amount").assertIsNotEnabled()
        instance(threshold.id).assertIsNotEnabled()
        rule.runOnIdle {
            enabled = true
            current = target.copy(owner = owner.copy(id = id(3)), contentRevision = 18)
        }
        control("status").assertTextContains("Choose an image or adjustment layer to edit its effects.")
        control("add").assertDoesNotExist()
        control("remove").assertDoesNotExist()
        rule.runOnIdle { stack = ProEffectStack(current.owner, listOf(invert)) }
        control("selected").assertDoesNotExist()
        control("strength").assertDoesNotExist()
        touchInstance(invert.id)
        rule.runOnIdle { assertEquals(listOf(ProOrderedEffectTarget(current, invert.id)), commands) }
    }

    @Test
    fun narrowLargeTextKeepsMoveTargetsSeparatedAndPosterizeAmountReachable() {
        val posterize = ProEffectInstance(id(14), ProPixelEffect.POSTERIZE, .5f)
        var stack by mutableStateOf(ProEffectStack(owner, listOf(invert, posterize, threshold)))
        val moves = mutableListOf<Pair<ProOrderedEffectTarget, String?>>()
        rule.setContent {
            Host(fontScale = 2f) {
                ProOrderedEffectsPanel(
                    target, "Portrait image", stack, posterize.id, true, true, null,
                    onAdd = { _, _ -> }, onSelect = {}, onEnabled = { _, _ -> }, onStrength = { _, _ -> },
                    onAmount = { effect, amount ->
                        assertEquals(posterize.id, effect.effectId)
                        stack = checkNotNull(stack.replace(posterize.copy(amount = amount)))
                    },
                    onValueFinished = { _, _ -> },
                    onMoveBefore = { effect, peer -> moves += effect to peer },
                    onRemove = {}
                )
            }
        }
        control("amount-value").assertTextContains("Posterize amount · 5 levels")
        setValue("amount", 1f)
        control("amount-value").assertTextContains("Posterize amount · 8 levels")
        val up = control("move-up").performScrollTo().assertIsDisplayed().fetchSemanticsNode()
        val down = control("move-down").performScrollTo().assertIsDisplayed().fetchSemanticsNode()
        val density = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
        for (button in listOf(up, down)) {
            assertTrue(button.size.width / density >= 47.5f)
            assertTrue(button.size.height / density >= 47.5f)
        }
        assertTrue(up.boundsInRoot.right <= down.boundsInRoot.left)
        touch("move-up")
        touch("move-down")
        rule.runOnIdle {
            assertEquals(listOf(ProOrderedEffectTarget(target, posterize.id) to invert.id,
                ProOrderedEffectTarget(target, posterize.id) to null), moves)
        }
    }

    private fun setValue(tag: String, value: Float) {
        control(tag).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
    }

    private fun touch(tag: String) {
        control(tag).performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun touchInstance(id: String) {
        control("order").performScrollTo()
        instance(id).performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun control(tag: String) = rule.onNodeWithTag("pro-effects-$tag")
    private fun instance(id: String) = rule.onNodeWithTag("pro-effect-instance-$id")

    @Composable
    private fun Host(fontScale: Float = 1f, content: @Composable () -> Unit) {
        val density = LocalDensity.current.density
        CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Box(Modifier.width(320.dp).verticalScroll(rememberScrollState())) { content() }
            }
        }
    }

    private fun id(value: Int): String = "70000000-0000-4000-8000-" + value.toString().padStart(12, '0')
}
