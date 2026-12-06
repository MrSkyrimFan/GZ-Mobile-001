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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
        perspectiveOnly = controls.layer.paintedMask?.attachment?.linked == false,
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
    perspectiveOnly: Boolean = false,
    owner: Any,
    draft: Any?,
    onUpdatePose: ((ProPrecisionTransform) -> ProPrecisionTransform) -> Unit,
    onExactPose: (ProPrecisionTransform) -> Boolean,
    onApply: () -> Unit,
    onCancel: () -> Unit
) {
    val scaleRange = ProPrecisionProjection.MIN_AXIS_FACTOR.toFloat()..ProPrecisionProjection.MAX_AXIS_FACTOR.toFloat()
    val skew = ProLayerPrecision.MAX_SKEW.toFloat()
    var exactRequest by remember(owner) { mutableStateOf<ProAdvancedValueRequest?>(null) }
    val shownRequest = exactRequest
    val visibleRequest = shownRequest?.takeIf { it.owner === owner && it.draft === draft && it.base === pose }
    val panelControl = remember(owner, shownRequest) { Any() }
    val currentPanelControl by rememberUpdatedState(panelControl)
    val panelEnabled = enabled && visibleRequest == null

    fun ownsPanelInput() = panelEnabled && exactRequest === shownRequest && currentPanelControl === panelControl

    fun updateFromPanel(change: (ProPrecisionTransform) -> ProPrecisionTransform) {
        if (ownsPanelInput()) onUpdatePose(change)
    }

    key(panelControl) {
        Column(Modifier.padding(horizontal = 12.dp).testTag("pro-advanced-transform-panel")) {
            Text("Advanced transform · $name", color = EditorWhite, fontSize = 15.sp)
            Row(Modifier.fillMaxWidth()) {
                TextButton(enabled = panelEnabled && changed,
                    onClick = { if (ownsPanelInput() && changed) onApply() },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pro-advanced-transform-apply")) {
                    Text("Apply")
                }
                TextButton(enabled = panelEnabled, onClick = { if (ownsPanelInput()) onCancel() },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pro-advanced-transform-cancel")) {
                    Text("Cancel")
                }
            }
            TextButton(enabled = panelEnabled, onClick = {
                if (ownsPanelInput()) exactRequest = ProAdvancedValueRequest(owner, draft, pose)
            }, modifier = Modifier.heightIn(min = 48.dp).testTag("pro-advanced-exact-open")) {
                Text("Enter exact values…")
            }
            if (perspectiveOnly) {
                Text("Perspective leaves the fixed mask in place.", color = EditorMuted, fontSize = 13.sp)
            } else {
                Text("The pivot stays at the layer’s X/Y position.", color = EditorMuted, fontSize = 13.sp)
                AdvancedTransformSlider("Scale X", "scale-x", pose.scaleX, scaleRange, panelEnabled) {
                    updateFromPanel { current -> current.copy(scaleX = it) }
                }
                AdvancedTransformSlider("Scale Y", "scale-y", pose.scaleY, scaleRange, panelEnabled) {
                    updateFromPanel { current -> current.copy(scaleY = it) }
                }
                AdvancedTransformSlider("Skew X", "skew-x", pose.skewX, -skew..skew, panelEnabled) {
                    updateFromPanel { current -> current.copy(skewX = it) }
                }
                AdvancedTransformSlider("Skew Y", "skew-y", pose.skewY, -skew..skew, panelEnabled) {
                    updateFromPanel { current -> current.copy(skewY = it) }
                }
                AdvancedTransformSlider("Pivot X", "pivot-x", pose.pivotX, 0f..1f, panelEnabled) {
                    updateFromPanel { current -> current.copy(pivotX = it) }
                }
                AdvancedTransformSlider("Pivot Y", "pivot-y", pose.pivotY, 0f..1f, panelEnabled) {
                    updateFromPanel { current -> current.copy(pivotY = it) }
                }
            }
            if (allowPerspective) {
                val perspective = ProLayerPrecision.MAX_PERSPECTIVE.toFloat()
                AdvancedTransformSlider("Perspective X", "perspective-x", pose.perspectiveX,
                    -perspective..perspective, panelEnabled) {
                    updateFromPanel { current -> current.copy(perspectiveX = it) }
                }
                AdvancedTransformSlider("Perspective Y", "perspective-y", pose.perspectiveY,
                    -perspective..perspective, panelEnabled) {
                    updateFromPanel { current -> current.copy(perspectiveY = it) }
                }
            } else Text("Perspective is available on eligible photos and editable vector paths without masks.",
                color = EditorMuted, fontSize = 13.sp)
            TextButton(enabled = panelEnabled && pose != ProLayerPrecision.neutral,
                onClick = { if (ownsPanelInput()) onExactPose(ProLayerPrecision.neutral) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-advanced-transform-reset")) {
                Text("Reset advanced transform")
            }
        }
    }
    visibleRequest?.let { request ->
        ProAdvancedTransformValueDialog(request.base, allowPerspective = allowPerspective, enabled = enabled,
            perspectiveOnly = perspectiveOnly,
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
