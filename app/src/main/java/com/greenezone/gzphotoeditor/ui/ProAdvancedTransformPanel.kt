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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerPrecision
import com.greenezone.gzphotoeditor.editor.ProPrecisionProjection
import com.greenezone.gzphotoeditor.editor.ProPrecisionTransform
import com.greenezone.gzphotoeditor.editor.hasPerspective
import kotlin.math.roundToInt

internal class ProAdvancedLayerControls(
    val document: ProDocument,
    val layer: ProLayer,
    val draftLayer: ProLayer,
    val owner: Any,
    val draft: Any?,
    val frameReady: Boolean,
    val updatePose: ((ProPrecisionTransform) -> ProPrecisionTransform) -> Unit,
    val setExactPose: (ProPrecisionTransform) -> Boolean,
    val apply: () -> Unit,
    val cancel: () -> Unit
)

@Composable
internal fun ProAdvancedLayerTransform(controls: ProAdvancedLayerControls, enabled: Boolean) {
    val pose = controls.draftLayer.advancedPrecision ?: ProLayerPrecision.neutral
    val projectiveChange = pose.hasPerspective || controls.layer.advancedPrecision?.hasPerspective == true
    ProAdvancedTransformPanel(
        name = controls.layer.name,
        owner = controls.owner,
        draft = controls.draft,
        pose = pose,
        enabled = enabled,
        changed = controls.draftLayer != controls.layer && (!projectiveChange || controls.frameReady),
        allowPerspective = ProLayerPrecision.supportsPerspective(controls.document, controls.layer),
        onUpdatePose = controls.updatePose,
        onExactPose = controls.setExactPose,
        onApply = controls.apply,
        onCancel = controls.cancel
    )
}

private class ProAdvancedValueRequest(val owner: Any, val draft: Any?, val base: ProPrecisionTransform)

@Composable
internal fun ProAdvancedTransformPanel(
    name: String,
    pose: ProPrecisionTransform,
    enabled: Boolean,
    changed: Boolean,
    allowPerspective: Boolean = false,
    owner: Any,
    draft: Any?,
    onUpdatePose: ((ProPrecisionTransform) -> ProPrecisionTransform) -> Unit,
    onExactPose: (ProPrecisionTransform) -> Boolean,
    onApply: () -> Unit,
    onCancel: () -> Unit
) {
    val scaleRange = ProPrecisionProjection.MIN_AXIS_FACTOR.toFloat()..ProPrecisionProjection.MAX_AXIS_FACTOR.toFloat()
    val skew = ProLayerPrecision.MAX_SKEW.toFloat()
    var exactRequest by remember { mutableStateOf<ProAdvancedValueRequest?>(null) }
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
        TextButton(enabled = enabled, onClick = { exactRequest = ProAdvancedValueRequest(owner, draft, pose) },
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-advanced-exact-open")) {
            Text("Enter exact values…")
        }
        Text("The pivot stays at the layer’s X/Y position.", color = EditorMuted, fontSize = 13.sp)
        AdvancedTransformSlider("Scale X", "scale-x", pose.scaleX, scaleRange, enabled) {
            onUpdatePose { current -> current.copy(scaleX = it) }
        }
        AdvancedTransformSlider("Scale Y", "scale-y", pose.scaleY, scaleRange, enabled) {
            onUpdatePose { current -> current.copy(scaleY = it) }
        }
        AdvancedTransformSlider("Skew X", "skew-x", pose.skewX, -skew..skew, enabled) {
            onUpdatePose { current -> current.copy(skewX = it) }
        }
        AdvancedTransformSlider("Skew Y", "skew-y", pose.skewY, -skew..skew, enabled) {
            onUpdatePose { current -> current.copy(skewY = it) }
        }
        AdvancedTransformSlider("Pivot X", "pivot-x", pose.pivotX, 0f..1f, enabled) {
            onUpdatePose { current -> current.copy(pivotX = it) }
        }
        AdvancedTransformSlider("Pivot Y", "pivot-y", pose.pivotY, 0f..1f, enabled) {
            onUpdatePose { current -> current.copy(pivotY = it) }
        }
        if (allowPerspective) {
            val perspective = ProLayerPrecision.MAX_PERSPECTIVE.toFloat()
            AdvancedTransformSlider("Perspective X", "perspective-x", pose.perspectiveX,
                -perspective..perspective, enabled) {
                onUpdatePose { current -> current.copy(perspectiveX = it) }
            }
            AdvancedTransformSlider("Perspective Y", "perspective-y", pose.perspectiveY,
                -perspective..perspective, enabled) {
                onUpdatePose { current -> current.copy(perspectiveY = it) }
            }
        } else Text("Perspective is available on eligible photos and editable vector paths without masks.",
            color = EditorMuted, fontSize = 13.sp)
        TextButton(enabled = enabled && pose != ProLayerPrecision.neutral,
            onClick = { onExactPose(ProLayerPrecision.neutral) },
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-advanced-transform-reset")) {
            Text("Reset advanced transform")
        }
    }
    exactRequest?.takeIf { it.owner === owner && it.draft === draft && it.base === pose }?.let { request ->
        ProAdvancedTransformValueDialog(request.base, allowPerspective = allowPerspective, enabled = enabled,
            onSet = { requested ->
                (exactRequest === request && enabled && onExactPose(requested)).also { staged ->
                    if (staged) exactRequest = null
                }
            },
            onDismiss = { if (exactRequest === request) exactRequest = null }
        )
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
