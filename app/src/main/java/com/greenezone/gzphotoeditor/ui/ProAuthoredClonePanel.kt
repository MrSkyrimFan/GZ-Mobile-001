package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.ProAuthoredClone
import kotlin.math.roundToInt

internal data class ProCloneBrush(
    val radius: Float = .04f,
    val hardness: Float = 1f,
    val strength: Int = 255
)

@Composable
internal fun ProAuthoredClonePanel(
    layerName: String,
    strokeCount: Int,
    brush: ProCloneBrush,
    donorChosen: Boolean,
    checkingDonor: Boolean,
    enabled: Boolean,
    capturing: Boolean,
    onBrush: (ProCloneBrush) -> Unit,
    onClearDonor: () -> Unit,
    onBack: () -> Unit
) {
    Column(Modifier.padding(horizontal = 12.dp).testTag("pro-authored-clone-panel")) {
        TextButton(onClick = onBack, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)
            .testTag("pro-authored-clone-back")) { Text("Stamp and repair") }
        Text("Continuous clone · $layerName", color = EditorWhite, fontSize = 15.sp)
        val status = when {
            capturing -> "Capturing the donor from the original photo…"
            checkingDonor -> "Checking the original photo…"
            donorChosen -> "Drag on the photo to clone. Each stroke uses this donor."
            else -> "Tap the original photo to set a donor."
        }
        Text(status, color = EditorMuted, fontSize = 13.sp, modifier = Modifier.testTag("pro-clone-status"))
        if (strokeCount > 0) {
            Text(if (strokeCount == 1) "1 clone stroke" else "$strokeCount clone strokes",
                color = EditorMuted, fontSize = 13.sp, modifier = Modifier.testTag("pro-clone-stroke-count"))
        }
        if (donorChosen) {
            TextButton(onClick = onClearDonor, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)
                .testTag("pro-clone-reset-donor")) { Text("Reset donor") }
        }
        CloneBrushSlider("Brush radius", "${(brush.radius * 1000).roundToInt() / 10f}%",
            brush.radius, ProAuthoredClone.MIN_RADIUS..ProAuthoredClone.MAX_RADIUS, enabled) {
            onBrush(brush.copy(radius = it))
        }
        CloneBrushSlider("Hardness", "${(brush.hardness * 100).roundToInt()}%", brush.hardness, 0f..1f, enabled) {
            onBrush(brush.copy(hardness = it))
        }
        CloneBrushSlider("Strength", "${(brush.strength * 100 / 255f).roundToInt()}%",
            brush.strength.toFloat(), 1f..255f, enabled) {
            onBrush(brush.copy(strength = it.roundToInt()))
        }
    }
}

@Composable
private fun CloneBrushSlider(
    label: String, display: String, value: Float, range: ClosedFloatingPointRange<Float>,
    enabled: Boolean, onChange: (Float) -> Unit
) {
    Text("$label · $display", color = EditorWhite, fontSize = 13.sp)
    Slider(value = value, onValueChange = onChange, valueRange = range, enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = label })
}
