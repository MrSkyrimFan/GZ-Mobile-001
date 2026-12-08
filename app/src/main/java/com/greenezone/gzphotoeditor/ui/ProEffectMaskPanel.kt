package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.ProEffectInstance
import kotlin.math.roundToInt

@Composable
internal fun ProEffectMaskRangeActions(
    effect: ProEffectInstance,
    enabled: Boolean,
    onRefine: () -> Unit,
    onPosition: () -> Unit
) {
    val range = effect.paintedMask?.refinedRange ?: return
    if (!effect.acceptsRefinedMaskRange) return
    TextButton(
        onClick = onRefine,
        enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp).testTag("pro-effect-mask-refine-range")
    ) { Text("Refine effect range…") }
    if (effect.isSpatial) return
    TextButton(
        onClick = onPosition,
        enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp).testTag("pro-effect-mask-base-position-open")
    ) {
        Text(when (range.fixedAttachment?.linked) {
            true -> "Unlink and position filter mask base…"
            false -> "Position fixed filter mask base…"
            null -> "Position filter mask base…"
        })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProEffectMaskPanel(
    effectName: String,
    layerName: String,
    brush: ProEditableMaskBrush,
    view: ProEditableMaskView,
    inspectionReady: Boolean,
    enabled: Boolean,
    maskEnabled: Boolean,
    hasRefinedRange: Boolean,
    canCopyRange: Boolean,
    copyingRange: Boolean,
    onCopyRange: () -> Unit,
    onView: (ProEditableMaskView) -> Unit,
    onBrush: (ProEditableMaskBrush) -> Unit,
    onClose: () -> Unit,
    onSetMaskEnabled: (Boolean) -> Unit,
    onRemove: () -> Unit,
    groupOutput: Boolean = false,
    groupMaskLinked: Boolean = false,
    extraMaskActions: @Composable () -> Unit = {}
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("pro-effect-mask-panel")) {
        Text("Effect mask · $effectName", color = EditorWhite, fontSize = 15.sp)
        Text(layerName, color = EditorMuted, fontSize = 13.sp)
        if (groupOutput) Text(
            if (groupMaskLinked) "Effect coverage · Linked to group" else "Effect coverage · Fixed to canvas",
            color = EditorMuted, fontSize = 13.sp)
        FlowRow(Modifier.fillMaxWidth()) {
            TextButton(onClick = onClose, enabled = enabled,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-effect-mask-back")) { Text("Effect stack") }
            TextButton(onClick = { onSetMaskEnabled(!maskEnabled) }, enabled = enabled && !copyingRange,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-effect-mask-toggle")) {
                Text(if (maskEnabled) "Disable effect mask" else "Restore effect mask")
            }
            TextButton(onClick = onRemove, enabled = enabled,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-effect-mask-remove")) {
                Text("Remove effect mask")
            }
        }
        extraMaskActions()
        if (hasRefinedRange) {
            Text("Base · Refined photo Color range", color = EditorMuted, fontSize = 13.sp)
        }
        if (canCopyRange || copyingRange) {
            TextButton(
                onClick = onCopyRange,
                enabled = enabled && !copyingRange,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-effect-mask-copy-refined-range")
            ) { Text(if (copyingRange) "Checking original photo…" else "Copy refined photo range") }
        }
        FlowRow(Modifier.fillMaxWidth()) {
            val reveal = ProEditableMaskBrushMode.REVEAL
            val conceal = ProEditableMaskBrushMode.CONCEAL
            DockChip("Reveal effect", brush.mode == reveal, enabled = enabled) { onBrush(brush.copy(mode = reveal)) }
            DockChip("Conceal effect", brush.mode == conceal, enabled = enabled) { onBrush(brush.copy(mode = conceal)) }
            val partial = ProEditableMaskBrushMode.PARTIAL
            DockChip("Partial effect", brush.mode == partial, enabled = enabled) { onBrush(brush.copy(mode = partial)) }
            Text(
                if (brush.penPressure) "Pen pressure · On" else "Pen pressure · Off",
                color = if (brush.penPressure && enabled) EditorMint else EditorMuted,
                fontSize = 13.sp,
                modifier = Modifier.heightIn(min = 48.dp)
                    .testTag("pro-effect-mask-pen-pressure")
                    .selectable(brush.penPressure, enabled, role = Role.Checkbox) {
                        onBrush(brush.copy(penPressure = !brush.penPressure))
                    }
                    .padding(horizontal = 10.dp, vertical = 12.dp)
            )
        }
        FlowRow(Modifier.fillMaxWidth()) {
            for (item in ProEditableMaskView.entries) {
                TextButton(
                    onClick = { onView(item) },
                    enabled = enabled,
                    modifier = Modifier.heightIn(min = 48.dp)
                        .testTag("pro-effect-mask-view-${item.name.lowercase()}")
                        .semantics { selected = view == item }
                ) { Text(item.label) }
            }
        }
        if (view != ProEditableMaskView.COMPOSITE && !inspectionReady) {
            Text("Preparing effect mask view…", color = EditorMuted, fontSize = 13.sp)
        }
        Text(
            if (!maskEnabled) "Restore the effect mask to paint."
            else if (groupOutput) "Paint on the canvas to reveal or conceal only this effect. Each stroke adds one Undo step."
            else "Paint on the selected photo. Each stroke updates the effect and adds one Undo step.",
            color = EditorMuted,
            fontSize = 13.sp
        )
        if (brush.mode == ProEditableMaskBrushMode.PARTIAL) {
            Text("Effect coverage · ${(brush.partialCoverage * 100f / 255f).roundToInt()}%",
                color = EditorWhite, fontSize = 13.sp)
            Slider(brush.partialCoverage.toFloat(),
                { onBrush(brush.copy(partialCoverage = it.roundToInt())) },
                enabled = enabled, valueRange = 1f..254f,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .testTag("pro-effect-mask-coverage").semantics { contentDescription = "Effect mask coverage" })
        }
        if (!groupOutput) {
            Text("Brush opacity · ${brush.opacityPercent}%", color = EditorWhite, fontSize = 13.sp)
            Slider(brush.opacityPercent.toFloat(), { onBrush(brush.copy(opacityPercent = it.roundToInt())) },
                enabled = enabled, valueRange = 1f..100f,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .testTag("pro-effect-mask-opacity").semantics { contentDescription = "Effect mask brush opacity" })
        }
        Text("Brush radius · ${(brush.radius * 100).roundToInt()}%", color = EditorWhite, fontSize = 13.sp)
        Slider(brush.radius, { onBrush(brush.copy(radius = it)) }, enabled = enabled,
            valueRange = .01f..0.5f, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .testTag("pro-effect-mask-radius").semantics { contentDescription = "Effect mask brush radius" })
        Text("Softness · ${(brush.softness * 100).roundToInt()}%", color = EditorWhite, fontSize = 13.sp)
        Slider(brush.softness, { onBrush(brush.copy(softness = it)) }, enabled = enabled,
            valueRange = 0f..1f, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .testTag("pro-effect-mask-softness").semantics { contentDescription = "Effect mask brush softness" })
        ProMaskFlowControls(brush, enabled, onBrush, showHeading = true)
    }
}
