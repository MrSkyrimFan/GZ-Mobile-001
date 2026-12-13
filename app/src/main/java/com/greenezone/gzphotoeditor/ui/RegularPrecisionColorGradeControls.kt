package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import com.greenezone.gzphotoeditor.editor.RegularPrecisionColorGradeEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionGradeRgb

private enum class GradeBand(val label: String) {
    SHADOWS("Shadows"), MIDTONES("Midtones"), HIGHLIGHTS("Highlights")
}

private enum class GradeChannel(val label: String) {
    RED("Red"), GREEN("Green"), BLUE("Blue")
}

@Composable
internal fun RegularPrecisionColorGradeControls(
    grade: RegularPrecisionColorGradeEdits,
    enabled: Boolean,
    isActive: () -> Boolean,
    onCancel: () -> Unit,
    onCommit: (RegularPrecisionColorGradeEdits) -> Unit,
    onSlide: (RegularPrecisionColorGradeEdits) -> Unit,
    onFinish: () -> Unit
) {
    var band by remember { mutableStateOf(GradeBand.SHADOWS) }
    var channel by remember { mutableStateOf(GradeChannel.RED) }
    var generation by remember { mutableIntStateOf(0) }
    var mounted by remember { mutableStateOf(true) }
    DisposableEffect(Unit) { onDispose { mounted = false } }
    val liveEnabled by rememberUpdatedState(enabled)
    val liveActive by rememberUpdatedState(isActive)
    val liveGrade by rememberUpdatedState(grade)
    val hasGrade = !grade.isNeutral
    val selectedBand = band
    val selectedChannel = channel
    val capturedGeneration = generation
    val selected = when (selectedBand) {
        GradeBand.SHADOWS -> grade.shadows
        GradeBand.MIDTONES -> grade.midtones
        GradeBand.HIGHLIGHTS -> grade.highlights
    }
    val current = when (selectedChannel) {
        GradeChannel.RED -> selected.red
        GradeChannel.GREEN -> selected.green
        GradeChannel.BLUE -> selected.blue
    }
    fun ownsControl() = mounted && liveEnabled && liveActive() && generation == capturedGeneration

    fun recipe(raw: Float): RegularPrecisionColorGradeEdits {
        val value = if (raw == 0f) 0f else raw
        val changed: RegularPrecisionGradeRgb = when (selectedChannel) {
            GradeChannel.RED -> selected.copy(red = value)
            GradeChannel.GREEN -> selected.copy(green = value)
            GradeChannel.BLUE -> selected.copy(blue = value)
        }
        return when (selectedBand) {
            GradeBand.SHADOWS -> grade.copy(shadows = changed)
            GradeBand.MIDTONES -> grade.copy(midtones = changed)
            GradeBand.HIGHLIGHTS -> grade.copy(highlights = changed)
        }
    }

    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp)
        .testTag("regular-color-grade-bands"),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (option in GradeBand.entries) {
            DockChip(option.label, option == selectedBand, enabled) {
                if (ownsControl() && option != selectedBand) {
                    onCancel()
                    generation++
                    band = option
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp)
        .testTag("regular-color-grade-channels"),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (option in GradeChannel.entries) {
            DockChip(option.label, option == selectedChannel, enabled) {
                if (ownsControl() && option != selectedChannel) {
                    onCancel()
                    generation++
                    channel = option
                }
            }
        }
        DockChip("Reset color grade", selected = false, enabled = enabled && hasGrade) {
            if (hasGrade && ownsControl() && liveGrade == grade) {
                onCommit(RegularPrecisionColorGradeEdits.NEUTRAL)
            }
        }
    }
    key(capturedGeneration) {
        SingleAdjustment(
            title = "${selectedBand.label} ${selectedChannel.label.lowercase(java.util.Locale.ROOT)}",
            value = current, low = -1f, high = 1f, valueSuffix = " EV", enabled = enabled,
            onReset = { if (ownsControl()) onCommit(recipe(0f)) },
            onChange = { if (ownsControl()) onSlide(recipe(it)) },
            onFinished = { if (ownsControl()) onFinish() }
        )
    }
}
