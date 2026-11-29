package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.TextArc

@Composable
internal fun RegularTextPathControls(
    arc: TextArc?,
    enabled: Boolean,
    onCommit: (TextArc?) -> Unit,
    onSlide: (TextArc) -> Unit,
    onFinished: () -> Unit
) {
    var baseline by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        DockChip("Straight text", arc == null, enabled) { if (arc != null) onCommit(null) }
        DockChip("Arc path", arc != null, enabled) { if (arc == null) onCommit(TextArc()) }
    }
    if (arc == null) return
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        DockChip("Curvature", !baseline, enabled) { baseline = false }
        DockChip("Baseline", baseline, enabled) { baseline = true }
    }
    val sweep = !baseline
    fun updated(value: Float): TextArc {
        val canonical = if (value == 0f) 0f else value
        return if (sweep) arc.copy(sweepDegrees = canonical) else arc.copy(baselineOffset = canonical)
    }
    Text(
        if (sweep) "Positive angles turn clockwise. Negative angles turn counterclockwise."
        else "Move the curved baseline within the text box.",
        modifier = Modifier.padding(horizontal = 12.dp),
        style = MaterialTheme.typography.bodySmall
    )
    androidx.compose.runtime.key(sweep) {
        val max = if (sweep) TextArc.MAX_SWEEP else 1f
        SingleAdjustment(
            title = if (sweep) "Arc angle" else "Path baseline",
            value = if (sweep) arc.sweepDegrees else arc.baselineOffset,
            low = -max, high = max, enabled = enabled,
            onReset = { onCommit(updated(if (sweep) TextArc.DEFAULT_SWEEP else 0f)) },
            onChange = { onSlide(updated(it)) },
            onFinished = onFinished
        )
    }
}
