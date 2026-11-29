package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.ColorBand
import com.greenezone.gzphotoeditor.editor.ColorMix
import com.greenezone.gzphotoeditor.editor.RegularPrecisionColorMixerEdits

private enum class MixerAxis(val label: String, val scale: Float, val suffix: String) {
    HUE("Hue", 30f, "°"),
    SATURATION("Saturation", 100f, "%"),
    LUMINANCE("Luminance", 1f, " EV");

    fun read(edit: ColorMix): Float = when (this) {
        HUE -> edit.hue
        SATURATION -> edit.saturation
        LUMINANCE -> edit.luminance
    }

    fun update(edit: ColorMix, amount: Float): ColorMix = when (this) {
        HUE -> edit.copy(hue = amount)
        SATURATION -> edit.copy(saturation = amount)
        LUMINANCE -> edit.copy(luminance = amount)
    }
}

@Composable
internal fun RegularPrecisionColorMixerControls(
    mixer: RegularPrecisionColorMixerEdits,
    enabled: Boolean,
    isActive: () -> Boolean,
    onCancel: () -> Unit,
    onCommit: (RegularPrecisionColorMixerEdits) -> Unit,
    onSlide: (RegularPrecisionColorMixerEdits) -> Unit,
    onFinish: () -> Unit
) {
    var band by remember { mutableStateOf(ColorBand.RED) }
    var axis by remember { mutableStateOf(MixerAxis.HUE) }
    var generation by remember { mutableIntStateOf(0) }
    var mounted by remember { mutableStateOf(true) }

    DisposableEffect(Unit) { onDispose { mounted = false } }
    val liveEnabled by rememberUpdatedState(enabled)
    val liveActive by rememberUpdatedState(isActive)
    val selectedBand = band
    val selectedAxis = axis
    val capturedGeneration = generation
    val selected = mixer.bands[selectedBand.ordinal]

    fun ownsControl() = mounted && liveEnabled && liveActive() && generation == capturedGeneration

    fun recipe(value: Float): RegularPrecisionColorMixerEdits {
        val normalized = if (value == 0f) 0f else value / selectedAxis.scale
        return mixer.withBand(selectedBand, selectedAxis.update(selected, normalized))
    }

    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp)
            .testTag("regular-color-mixer-bands"),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        for (option in ColorBand.entries) {
            DockChip(option.label, option == selectedBand, enabled) {
                if (ownsControl() && option != selectedBand) {
                    onCancel()
                    generation++
                    band = option
                }
            }
        }
    }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp)
            .testTag("regular-color-mixer-axes"),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        for (option in MixerAxis.entries) {
            DockChip(option.label, option == selectedAxis, enabled) {
                if (ownsControl() && option != selectedAxis) {
                    onCancel()
                    generation++
                    axis = option
                }
            }
        }
    }
    key(capturedGeneration) {
        SingleAdjustment(
            title = "${selectedBand.label} ${selectedAxis.label.lowercase(java.util.Locale.ROOT)}",
            value = selectedAxis.read(selected) * selectedAxis.scale,
            low = -selectedAxis.scale,
            high = selectedAxis.scale,
            valueSuffix = selectedAxis.suffix,
            enabled = enabled,
            onReset = { if (ownsControl()) onCommit(recipe(0f)) },
            onChange = { if (ownsControl()) onSlide(recipe(it)) },
            onFinished = { if (ownsControl()) onFinish() }
        )
    }
}
