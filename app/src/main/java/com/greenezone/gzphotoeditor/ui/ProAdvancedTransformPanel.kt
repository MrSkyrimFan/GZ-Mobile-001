package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import com.greenezone.gzphotoeditor.editor.ProLayerPrecision
import com.greenezone.gzphotoeditor.editor.ProPrecisionProjection
import com.greenezone.gzphotoeditor.editor.ProPrecisionTransform
import kotlin.math.roundToInt

@Composable
internal fun ProAdvancedTransformPanel(
    name: String,
    pose: ProPrecisionTransform,
    enabled: Boolean,
    changed: Boolean,
    vectorPerspective: Boolean = false,
    onPose: (ProPrecisionTransform) -> Unit,
    onApply: () -> Unit,
    onCancel: () -> Unit
) {
    val scaleRange = ProPrecisionProjection.MIN_AXIS_FACTOR.toFloat()..ProPrecisionProjection.MAX_AXIS_FACTOR.toFloat()
    val skew = ProLayerPrecision.MAX_SKEW.toFloat()
    Column(Modifier.padding(horizontal = 12.dp).testTag("pro-advanced-transform-panel")) {
        Text("Advanced transform · $name", color = EditorWhite, fontSize = 15.sp)
        Row(Modifier.fillMaxWidth()) {
            TextButton(enabled = enabled && changed, onClick = onApply,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-advanced-transform-apply")) {
                Text("Apply")
            }
            TextButton(enabled = enabled, onClick = onCancel,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-advanced-transform-cancel")) {
                Text("Cancel")
            }
        }
        Text("The pivot stays at the layer’s X/Y position.", color = EditorMuted, fontSize = 13.sp)
        AdvancedTransformSlider("Scale X", "scale-x", pose.scaleX, scaleRange, enabled) {
            onPose(pose.copy(scaleX = it))
        }
        AdvancedTransformSlider("Scale Y", "scale-y", pose.scaleY, scaleRange, enabled) {
            onPose(pose.copy(scaleY = it))
        }
        AdvancedTransformSlider("Skew X", "skew-x", pose.skewX, -skew..skew, enabled) {
            onPose(pose.copy(skewX = it))
        }
        AdvancedTransformSlider("Skew Y", "skew-y", pose.skewY, -skew..skew, enabled) {
            onPose(pose.copy(skewY = it))
        }
        AdvancedTransformSlider("Pivot X", "pivot-x", pose.pivotX, 0f..1f, enabled) {
            onPose(pose.copy(pivotX = it))
        }
        AdvancedTransformSlider("Pivot Y", "pivot-y", pose.pivotY, 0f..1f, enabled) {
            onPose(pose.copy(pivotY = it))
        }
        if (vectorPerspective) {
            val perspective = ProLayerPrecision.MAX_VECTOR_PERSPECTIVE.toFloat()
            AdvancedTransformSlider("Perspective X", "perspective-x", pose.perspectiveX,
                -perspective..perspective, enabled) {
                onPose(pose.copy(perspectiveX = it))
            }
            AdvancedTransformSlider("Perspective Y", "perspective-y", pose.perspectiveY,
                -perspective..perspective, enabled) {
                onPose(pose.copy(perspectiveY = it))
            }
        } else Text("Perspective is available on editable vector paths without a layer mask.",
            color = EditorMuted, fontSize = 13.sp)
        TextButton(enabled = enabled && pose != ProLayerPrecision.neutral,
            onClick = { onPose(ProLayerPrecision.neutral) },
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-advanced-transform-reset")) {
            Text("Reset advanced transform")
        }
    }
}

@Composable
private fun AdvancedTransformSlider(
    label: String, tag: String, value: Double, range: ClosedFloatingPointRange<Float>,
    enabled: Boolean, onChange: (Double) -> Unit
) {
    Text("$label · ${(value * 100).roundToInt()}%", color = EditorWhite, fontSize = 13.sp)
    Slider(value = value.toFloat(), onValueChange = { onChange(it.toDouble()) }, valueRange = range,
        enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .testTag("pro-advanced-$tag").semantics { contentDescription = label })
}
