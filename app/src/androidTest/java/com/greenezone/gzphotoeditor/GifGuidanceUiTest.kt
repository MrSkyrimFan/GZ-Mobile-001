package com.greenezone.gzphotoeditor

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.GifCaptionAppearanceKey
import com.greenezone.gzphotoeditor.editor.GifCaptionAppearanceKeys
import com.greenezone.gzphotoeditor.editor.GifCaptionPlacement
import com.greenezone.gzphotoeditor.editor.GifCaptionSchedule
import com.greenezone.gzphotoeditor.editor.GifCaptionTone
import com.greenezone.gzphotoeditor.editor.GifColorBarSize
import com.greenezone.gzphotoeditor.editor.GifEncodingPalette
import com.greenezone.gzphotoeditor.editor.GifPaletteStyle
import com.greenezone.gzphotoeditor.editor.GifTimedCaption
import com.greenezone.gzphotoeditor.editor.GifTimedCaptions
import com.greenezone.gzphotoeditor.editor.GifTimedOverlayKind
import com.greenezone.gzphotoeditor.ui.GifOutputColorDeck
import com.greenezone.gzphotoeditor.ui.GifTimedCaptionDeck
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GifGuidanceUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun paletteGuidanceMatchesTheExistingResetRules() {
        val initial = GifEncodingPalette(GifPaletteStyle.STABLE_RGB, orderedDither = true, sharedTable = true)
        val current = mutableStateOf(initial)
        val changes = mutableListOf<GifEncodingPalette>()
        var previews = 0
        rule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        GifOutputColorDeck(current.value, enabled = true, onColors = {
                            changes += it
                            current.value = it
                        }, onPreview = { previews++ })
                    }
                }
            }
        }
        show("Changing palette resets the color table to Per frame and turns dither off.")
        tap("Stable colors")
        rule.runOnIdle { assertEquals(initial, current.value); assertTrue(changes.isEmpty()) }
        tap("Automatic")
        rule.runOnIdle { assertEquals(GifEncodingPalette(), current.value) }
        rule.onNodeWithText("Per frame · 256 entries", substring = false).performScrollTo().assertIsSelected()
        rule.onNodeWithText("Diffusion", substring = false).assertDoesNotExist()

        tap("Shared · 256 entries")
        tap("Diffusion")
        val shared = GifEncodingPalette(sharedTable = true, diffusionDither = true)
        rule.runOnIdle { assertEquals(shared, current.value) }
        show("Choosing Per frame turns Diffusion off.")
        tap("Per frame · 256 entries")
        rule.runOnIdle { assertEquals(GifEncodingPalette(), current.value) }
        rule.onNodeWithText("Diffusion", substring = false).assertDoesNotExist()
        rule.onNodeWithText("Choosing Per frame turns Diffusion off.", substring = false).assertDoesNotExist()

        tap("Stable colors")
        tap("Diffusion")
        tap("Shared · 256 entries")
        rule.onNodeWithText("Choosing Per frame turns Diffusion off.", substring = false).assertDoesNotExist()
        tap("Per frame")
        rule.runOnIdle {
            assertEquals(GifEncodingPalette(GifPaletteStyle.STABLE_RGB, diffusionDither = true), current.value)
        }
        rule.onNodeWithText("Diffusion", substring = false).performScrollTo().assertIsSelected()
        tap("Grayscale")
        rule.runOnIdle { assertEquals(GifEncodingPalette(GifPaletteStyle.GRAYSCALE), current.value) }
        rule.onNodeWithText("Per frame", substring = false).performScrollTo().assertIsSelected()
        rule.onNodeWithText("Diffusion", substring = false).assertDoesNotExist()
        tap("Preview encoded GIF")
        rule.runOnIdle {
            assertEquals(1, previews)
            assertEquals(GifEncodingPalette(GifPaletteStyle.GRAYSCALE), current.value)
            assertEquals(9, changes.size)
        }
    }

    @Test fun keyGuidanceMatchesDimensionsAndFrameEligibility() {
        val cue = GifTimedCaption(UUID.randomUUID().toString(), "", 0, 100,
            appearanceKeys = GifCaptionAppearanceKeys(listOf(
                GifCaptionAppearanceKey(20, GifCaptionPlacement.CENTER, GifCaptionTone.GOLD),
                GifCaptionAppearanceKey(60, GifCaptionPlacement.TOP, GifCaptionTone.CYAN)
            )), kind = GifTimedOverlayKind.COLOR_BAR, colorBarSize = GifColorBarSize(70, 10))
        val initial = GifTimedCaptions(listOf(cue))
        val track = mutableStateOf<GifTimedCaptions?>(initial)
        fun part(tick: Long) = GifCaptionSchedule.Part(0, tick, 2, null)
        val playhead = mutableStateOf<GifCaptionSchedule.Part?>(part(0))
        val publications = mutableListOf<GifTimedCaptions?>()
        val owner = UUID.randomUUID().toString()
        rule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        GifTimedCaptionDeck(track.value, duration = 200, enabled = true, ownerId = owner,
                            playhead = playhead.value, canCommit = { true }, onCommit = {
                                publications += it
                                track.value = it
                            }, canInspectKey = { _, _ -> true }, onInspect = { _, _ -> })
                    }
                }
            }
        }
        tag("gif-edit-timed-overlay-" + cue.id)
        rule.onAllNodesWithText("Leave both dimensions blank to keep the size, or enter both.", substring = false)
            .onFirst().performScrollTo().assertIsDisplayed()
        val apply = rule.onNodeWithTag("gif-timed-caption-apply")
        apply.assertIsEnabled()
        field("gif-key-bar-width-0", "60")
        apply.assertIsNotEnabled()
        show("Enter both dimensions. Width 5–95%, height 4–30%.")
        show("Complete or correct the existing appearance keys first.")
        field("gif-key-bar-width-0", "")
        apply.assertIsEnabled()
        field("gif-key-bar-height-0", "16")
        apply.assertIsNotEnabled()
        field("gif-key-bar-width-0", "60")
        apply.assertIsEnabled()
        rule.runOnIdle { assertEquals(initial, track.value); assertTrue(publications.isEmpty()) }
        apply.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        val originalKeys = requireNotNull(cue.appearanceKeys).items
        val sizedCue = cue.copy(appearanceKeys = GifCaptionAppearanceKeys(listOf(
            originalKeys[0].copy(colorBarSize = GifColorBarSize(60, 16)),
            originalKeys[1]
        )))
        val sized = GifTimedCaptions(listOf(sizedCue))
        rule.runOnIdle {
            assertEquals(sized, track.value)
            assertEquals(listOf(sized), publications)
        }

        tag("gif-edit-timed-overlay-" + cue.id)
        val addAtFrame = rule.onNodeWithTag("gif-add-caption-key-at-frame")
        show("Extend the range or choose a frame at least 0.02 seconds inside both ends.")
        addAtFrame.performScrollTo().assertIsNotEnabled()
        rule.runOnIdle { playhead.value = null }
        show("Pause and wait for the output frame before adding a key.")
        addAtFrame.performScrollTo().assertIsNotEnabled()
        rule.runOnIdle { playhead.value = part(99) }
        show("Extend the range or choose a frame at least 0.02 seconds inside both ends.")
        addAtFrame.performScrollTo().assertIsNotEnabled()
        rule.runOnIdle { playhead.value = part(21) }
        show("Choose a frame at least 0.02 seconds from every existing key.")
        addAtFrame.performScrollTo().assertIsNotEnabled()
        rule.runOnIdle { playhead.value = part(22) }
        addAtFrame.performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        show("Choose a frame at least 0.02 seconds from every existing key.")
        addAtFrame.performScrollTo().assertIsNotEnabled()
        assertEquals("0.22", rule.onNodeWithTag("gif-appearance-key-time-1").performScrollTo()
            .fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        tap("Cancel", scroll = false)
        rule.runOnIdle { assertEquals(sized, track.value); assertEquals(listOf(sized), publications) }

        val capped = GifTimedCaptions(listOf(sizedCue.copy(appearanceKeys = GifCaptionAppearanceKeys(
            List(GifCaptionAppearanceKeys.LIMIT) { index ->
                GifCaptionAppearanceKey((index + 1) * 10L, GifCaptionPlacement.CENTER, GifCaptionTone.GOLD)
            }
        ))))
        rule.runOnIdle { track.value = capped; playhead.value = part(95) }
        tag("gif-edit-timed-overlay-" + cue.id)
        show("Maximum 8 appearance keys. Remove a key to add another.")
        rule.onNodeWithTag("gif-add-caption-appearance-key").performScrollTo().assertIsNotEnabled()
        addAtFrame.performScrollTo().assertIsNotEnabled()
        tap("Remove key 8")
        addAtFrame.performScrollTo().assertIsDisplayed().assertIsEnabled()
        rule.onNodeWithText("Maximum 8 appearance keys. Remove a key to add another.", substring = false)
            .assertDoesNotExist()
        tap("Cancel", scroll = false)
        rule.runOnIdle { assertEquals(capped, track.value); assertEquals(listOf(sized), publications) }
    }

    private fun show(text: String) =
        rule.onNodeWithText(text, substring = false).performScrollTo().assertIsDisplayed()

    private fun tap(text: String, scroll: Boolean = true) {
        val node = rule.onNodeWithText(text, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun tag(id: String) =
        rule.onNodeWithTag(id).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }

    private fun field(id: String, value: String) =
        rule.onNodeWithTag(id).performScrollTo().assertIsDisplayed().assertIsEnabled().performTextReplacement(value)
}
