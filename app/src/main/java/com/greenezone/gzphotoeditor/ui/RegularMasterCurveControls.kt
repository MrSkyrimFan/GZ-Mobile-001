package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.RegularPrecisionCurveEdits

private enum class MasterCurveKnot(val inputLabel: String, val outputLabel: String, val index: Int) {
    QUARTER("25% input", "25% output", 1),
    MIDPOINT("50% input", "50% output", 2),
    THREE_QUARTERS("75% input", "75% output", 3)
}

@Composable
internal fun RegularMasterCurveControls(
    curve: RegularPrecisionCurveEdits,
    enabled: Boolean,
    isActive: () -> Boolean,
    onCancel: () -> Unit,
    onCommit: (RegularPrecisionCurveEdits) -> Unit,
    onSlide: (RegularPrecisionCurveEdits) -> Unit,
    onFinish: () -> Unit,
    tagPrefix: String = "regular-master-curve"
) {
    var knot by remember { mutableStateOf(MasterCurveKnot.MIDPOINT) }
    var revision by remember { mutableIntStateOf(0) }
    var mounted by remember { mutableStateOf(true) }
    DisposableEffect(Unit) { onDispose { mounted = false } }
    val liveEnabled by rememberUpdatedState(enabled)
    val liveActive by rememberUpdatedState(isActive)
    val capturedRevision = revision
    val activeKnot = knot
    val points = curve.points()
    val minimum = points.values[activeKnot.index - 1]
    val maximum = points.values[activeKnot.index + 1]
    val canMove = minimum < maximum
    fun ownsControl() = mounted && liveEnabled && liveActive() && revision == capturedRevision

    fun changed(value: Float): RegularPrecisionCurveEdits {
        val output = value.coerceIn(minimum, maximum).let { if (it == 0f) 0f else it }
        return when (activeKnot) {
            MasterCurveKnot.QUARTER -> curve.copy(quarter = output)
            MasterCurveKnot.MIDPOINT -> curve.copy(midpoint = output)
            MasterCurveKnot.THREE_QUARTERS -> curve.copy(threeQuarters = output)
        }
    }

    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp)
            .testTag("$tagPrefix-points"),
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        MasterCurveKnot.entries.forEach { item ->
            DockChip(item.inputLabel, item == activeKnot, enabled) {
                if (ownsControl() && item != knot) {
                    onCancel()
                    revision += 1
                    knot = item
                }
            }
        }
        DockChip("Reset curve", false, enabled && !curve.isNeutral) {
            if (ownsControl()) onCommit(RegularPrecisionCurveEdits())
        }
    }
    Text("Black and white endpoints stay fixed.", style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(horizontal = 12.dp))
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CurveThumb(points, Modifier.size(72.dp).testTag("$tagPrefix-graph"))
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f)) {
            key(capturedRevision) {
                SingleAdjustment(
                    title = activeKnot.outputLabel,
                    value = points.values[activeKnot.index],
                    low = if (canMove) minimum else 0f,
                    high = if (canMove) maximum else 1f,
                    enabled = enabled && canMove,
                    onReset = {
                        if (ownsControl()) onCommit(changed(activeKnot.index / 4f))
                    },
                    onChange = { if (ownsControl()) onSlide(changed(it)) },
                    onFinished = { if (ownsControl()) onFinish() },
                    horizontalPadding = 0
                )
            }
        }
    }
}
