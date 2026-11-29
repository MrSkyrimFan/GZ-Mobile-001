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
import com.greenezone.gzphotoeditor.editor.RegularPrecisionChannelCurvesEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionCurveEdits

private enum class ComponentCurveChannel(val label: String) {
    RED("Red channel"), GREEN("Green channel"), BLUE("Blue channel");

    fun read(curves: RegularPrecisionChannelCurvesEdits) = when (this) {
        RED -> curves.red
        GREEN -> curves.green
        BLUE -> curves.blue
    }

    fun set(curves: RegularPrecisionChannelCurvesEdits, value: RegularPrecisionCurveEdits) = when (this) {
        RED -> curves.copy(red = value)
        GREEN -> curves.copy(green = value)
        BLUE -> curves.copy(blue = value)
    }
}

@Composable
internal fun RegularComponentCurveControls(
    curves: RegularPrecisionChannelCurvesEdits,
    enabled: Boolean,
    isActive: () -> Boolean,
    onCancel: () -> Unit,
    onCommit: (RegularPrecisionChannelCurvesEdits) -> Unit,
    onSlide: (RegularPrecisionChannelCurvesEdits) -> Unit,
    onFinish: () -> Unit
) {
    var channel by remember { mutableStateOf(ComponentCurveChannel.RED) }
    var generation by remember { mutableIntStateOf(0) }
    var mounted by remember { mutableStateOf(true) }
    DisposableEffect(Unit) { onDispose { mounted = false } }
    val liveEnabled by rememberUpdatedState(enabled)
    val liveActive by rememberUpdatedState(isActive)
    val selected = channel
    val capturedGeneration = generation
    fun ownsChannel() = mounted && liveEnabled && liveActive() &&
        channel == selected && generation == capturedGeneration

    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp)
            .testTag("regular-component-curve-channels"),
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        for (option in ComponentCurveChannel.entries) {
            DockChip(option.label, option == selected, enabled) {
                if (ownsChannel() && option != selected) {
                    onCancel()
                    generation += 1
                    channel = option
                }
            }
        }
    }
    key(capturedGeneration) {
        RegularMasterCurveControls(
            curve = selected.read(curves),
            enabled = enabled,
            isActive = ::ownsChannel,
            onCancel = onCancel,
            onCommit = { onCommit(selected.set(curves, it)) },
            onSlide = { onSlide(selected.set(curves, it)) },
            onFinish = onFinish,
            tagPrefix = "regular-component-curve"
        )
    }
}
