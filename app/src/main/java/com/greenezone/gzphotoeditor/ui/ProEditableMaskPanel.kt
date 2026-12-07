package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerKind
import com.greenezone.gzphotoeditor.editor.isLinkedToPhoto
import java.text.NumberFormat
import kotlin.math.roundToInt

internal enum class ProEditableMaskTarget(val label: String) {
    CONTENT("Content"), MASK("Mask")
}

internal enum class ProEditableMaskView(val label: String) {
    COMPOSITE("Composite"), OVERLAY("Overlay"), MASK_ONLY("Mask only")
}

internal enum class ProEditableMaskBrushMode(val label: String) {
    REVEAL("Reveal"), CONCEAL("Conceal"), PARTIAL("Partial coverage")
}

private const val MIN_MASK_BRUSH_RADIUS = .005f

/** Tool parameters stay separate from the document. The owner commits a complete stroke. */
internal data class ProEditableMaskBrush(
    val mode: ProEditableMaskBrushMode = ProEditableMaskBrushMode.CONCEAL,
    val partialCoverage: Int = 128,
    val radius: Float = .05f,
    val softness: Float = .25f,
    val opacityPercent: Int = 100,
    val penPressure: Boolean = false,
    val flowPercent: Int? = null
) {
    init {
        require(partialCoverage in 1..254)
        require(radius in MIN_MASK_BRUSH_RADIUS..1f && softness in 0f..1f && opacityPercent in 1..100)
        require(flowPercent == null || flowPercent in 1..100)
    }

    val coverage: Int get() = when (mode) {
        ProEditableMaskBrushMode.REVEAL -> 255
        ProEditableMaskBrushMode.CONCEAL -> 0
        ProEditableMaskBrushMode.PARTIAL -> partialCoverage
    }
    val hardness: Float get() = 1f - softness
}

private enum class ProMaskBrushAdjustment(val label: String) {
    SIZE("Size"), SOFTNESS("Softness"), COVERAGE("Coverage"), OPACITY("Opacity"), FLOW("Flow")
}

/** Inline controls for exactly the image layer supplied by the workspace owner. */
@Composable
internal fun ProEditableMaskPanel(
    layer: ProLayer,
    target: ProEditableMaskTarget,
    view: ProEditableMaskView,
    brush: ProEditableMaskBrush,
    enabled: Boolean,
    creationUnavailable: String?,
    onTarget: (ProEditableMaskTarget) -> Unit,
    onView: (ProEditableMaskView) -> Unit,
    onBrush: (ProEditableMaskBrush) -> Unit,
    onCreate: () -> Unit,
    onSetMaskEnabled: (Boolean) -> Unit,
    paintingUnavailable: String? = null,
    onSetLinked: ((Boolean) -> Unit)? = null,
    onResetPlacement: (() -> Unit)? = null,
    onSetFixedPosition: ((Float, Float) -> Unit)? = null,
    onEditCorrections: (() -> Unit)? = null,
    onRefineColorRange: (() -> Unit)? = null,
    densityDraft: Int? = null,
    densityOwner: Any = layer,
    onDensity: ((Int?) -> Unit)? = null,
    linkUnavailable: String? = null
) {
    if (layer.mask != null) return
    val mask = layer.paintedMask
    var adjustment by remember { mutableStateOf(ProMaskBrushAdjustment.SIZE) }

    Column(
        Modifier.fillMaxWidth().testTag("pro-editable-mask-panel").padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        if (layer.kind != ProLayerKind.IMAGE) {
            Text("Choose an image layer to edit its mask.", color = EditorMuted, fontSize = 13.sp)
            return@Column
        }
        Text(layer.name + " · " + layer.kind.label, color = EditorWhite, fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("pro-mask-layer-name"))
        if (mask?.importedPixelMask != null) {
            Text("Imported PSD pixel mask", color = EditorMuted, fontSize = 13.sp)
        }
        MaskChoiceRow {
            ProEditableMaskTarget.entries.forEach { item ->
                MaskChoice(
                    label = item.label,
                    tag = "pro-mask-target-" + item.name.lowercase(),
                    selected = item == target && (item != ProEditableMaskTarget.MASK || mask != null),
                    enabled = enabled && (item != ProEditableMaskTarget.MASK || mask != null),
                    onClick = { onTarget(item) }
                )
            }
        }

        if (mask == null) {
            Text(creationUnavailable ?: if (enabled) "Create a mask to hide or reveal parts of this image."
                else "Finish the current operation first.", color = EditorMuted, fontSize = 13.sp)
            val canCreate = enabled && creationUnavailable == null
            TextButton(onClick = onCreate, enabled = canCreate,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-mask-create")) {
                Text("Create layer mask", color = if (canCreate) EditorMint else EditorMuted)
            }
            return@Column
        }

        ProMaskViewChoices(view, enabled && target == ProEditableMaskTarget.MASK, onView)
        TextButton(onClick = { onSetMaskEnabled(!mask.enabled) }, enabled = enabled,
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-mask-toggle")) {
            Text(if (mask.enabled) "Disable mask" else "Enable mask", color = if (enabled) EditorMint else EditorMuted)
        }

        val reason = when {
            !enabled -> "Finish the current operation first."
            !mask.enabled -> "Enable the mask to paint."
            target != ProEditableMaskTarget.MASK -> "Select Mask to inspect or paint."
            else -> paintingUnavailable
        }
        if (reason != null) Text(reason, color = EditorMuted, fontSize = 13.sp)
        if (target != ProEditableMaskTarget.MASK) return@Column
        if (mask.enabled) {
            var editingDensity by remember(mask.id) { mutableStateOf(false) }
            val canPaint = reason == null

            MaskChoiceRow {
                ProEditableMaskBrushMode.entries.forEach { mode ->
                    MaskChoice(mode.label, "pro-mask-brush-mode-" + mode.name.lowercase(),
                        selected = mode == brush.mode, enabled = canPaint, onClick = { onBrush(brush.copy(mode = mode)) })
                }
            }
            val hasPartial = brush.mode == ProEditableMaskBrushMode.PARTIAL
            val activeAdjustment = if (!hasPartial && adjustment == ProMaskBrushAdjustment.COVERAGE) {
                ProMaskBrushAdjustment.SIZE
            } else adjustment
            MaskChoiceRow {
                ProMaskBrushAdjustment.entries
                    .filter { hasPartial || it != ProMaskBrushAdjustment.COVERAGE }
                    .forEach { item ->
                        MaskChoice(item.label, "pro-mask-adjust-" + item.name.lowercase(),
                            selected = !editingDensity && item == activeAdjustment, enabled = canPaint, onClick = {
                                adjustment = item
                                editingDensity = false
                            })
                    }
                if (onDensity != null) {
                    MaskChoice("Mask density", "pro-mask-density-open", selected = editingDensity, enabled = enabled,
                        onClick = { editingDensity = true })
                }
            }

            val percent = remember { NumberFormat.getPercentInstance().apply { maximumFractionDigits = 1 } }
            if (editingDensity && onDensity != null) {
                val mounted = rememberProDialogMount(densityOwner)
                val sendDensity by rememberUpdatedState(onDensity)
                val finish: () -> Unit = remember(mounted) { { if (mounted.get()) sendDensity(null) } }
                val density = densityDraft ?: mask.density
                val label = "${(density * 100f / 255).roundToInt()}%"
                MaskAdjustment("Mask density", label, "pro-mask-density", density.toFloat(), 0f..255f, enabled,
                    onFinished = finish) {
                    if (mounted.get()) sendDensity(it.roundToInt())
                }
            } else when (activeAdjustment) {
                ProMaskBrushAdjustment.SIZE -> {
                    val diameter = brush.radius * 2f
                    val display = percent.format(diameter)
                    MaskAdjustment("Brush diameter", "$display of the short edge", "pro-mask-brush-radius",
                        brush.radius, MIN_MASK_BRUSH_RADIUS..1f, canPaint) {
                        onBrush(brush.copy(radius = it))
                    }
                }
                ProMaskBrushAdjustment.SOFTNESS -> MaskAdjustment(
                    "Brush softness", percent.format(brush.softness), "pro-mask-brush-softness",
                    brush.softness, 0f..1f, canPaint
                ) { onBrush(brush.copy(softness = it)) }
                ProMaskBrushAdjustment.COVERAGE -> MaskAdjustment(
                    "Mask coverage", percent.format(brush.partialCoverage / 255f), "pro-mask-brush-coverage",
                    brush.partialCoverage.toFloat(), 1f..254f, canPaint
                ) { onBrush(brush.copy(partialCoverage = it.roundToInt().coerceIn(1, 254))) }
                ProMaskBrushAdjustment.OPACITY -> MaskAdjustment(
                    "Brush opacity", percent.format(brush.opacityPercent / 100f), "pro-mask-brush-opacity",
                    brush.opacityPercent.toFloat(), 1f..100f, canPaint
                ) { onBrush(brush.copy(opacityPercent = it.roundToInt().coerceIn(1, 100))) }
                ProMaskBrushAdjustment.FLOW -> ProMaskFlowControls(brush, canPaint, onBrush)
            }
        }

        if (mask.enabled) {
            MaskChoice("Pen pressure", "pro-mask-pen-pressure", brush.penPressure, enabled && reason == null) {
                onBrush(brush.copy(penPressure = !brush.penPressure))
            }
        }
        if (onRefineColorRange != null) {
            TextButton(enabled = enabled && reason == null, onClick = onRefineColorRange,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-color-range-refine-open")) {
                Text("Refine Color range…")
            }
        } else if (mask.colorRange != null) {
            Text("Color range refinement supports up to 262,144 original pixels.",
                color = EditorMuted, fontSize = 12.sp)
        }
        if (onEditCorrections != null) {
            TextButton(enabled = enabled && reason == null, onClick = onEditCorrections,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-mask-corrections-open")) {
                Text("Edit mask corrections…")
            }
        }
        if (onSetLinked != null) {
            val linked = mask.isLinkedToPhoto
            Text(if (linked) "Mask follows photo" else "Mask fixed on canvas",
                color = EditorMuted, fontSize = 13.sp, modifier = Modifier.testTag("pro-mask-placement-status"))
            TextButton(onClick = { onSetLinked(!linked) }, enabled = enabled && linkUnavailable == null,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-mask-link-toggle")) {
                Text(if (linked) "Unlink mask" else "Link mask")
            }
            linkUnavailable?.let { Text(it, color = EditorMuted, fontSize = 12.sp) }
            if (!linked && onSetFixedPosition != null) {
                mask.attachment?.mask?.let { pose ->
                    ProFixedMaskPositionControl(mask.id, pose, enabled, onSetFixedPosition)
                }
            }
            if (onResetPlacement != null) {
                TextButton(onClick = onResetPlacement, enabled = enabled,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pro-mask-reset-placement")) {
                    Text("Reset mask placement")
                }
            }
        }
    }
}

@Composable
internal fun ProMaskFlowControls(
    brush: ProEditableMaskBrush,
    enabled: Boolean,
    onBrush: (ProEditableMaskBrush) -> Unit,
    showHeading: Boolean = false
) {
    val flow = brush.flowPercent
    if (showHeading && flow == null) {
        Text("Brush flow", color = EditorWhite, fontSize = 13.sp)
    }
    MaskChoiceRow {
        MaskChoice("Continuous", "pro-mask-flow-continuous", selected = flow == null, enabled = enabled) {
            onBrush(brush.copy(flowPercent = null))
        }
        MaskChoice("Build up", "pro-mask-flow-build-up", selected = flow != null, enabled = enabled) {
            if (flow == null) onBrush(brush.copy(flowPercent = 50))
        }
    }
    if (flow != null) {
        val percent = remember { NumberFormat.getPercentInstance().apply { maximumFractionDigits = 1 } }
        MaskAdjustment("Brush flow", percent.format(flow / 100f), "pro-mask-brush-flow",
            flow.toFloat(), 1f..100f, enabled
        ) { onBrush(brush.copy(flowPercent = it.roundToInt().coerceIn(1, 100))) }
    }
}

@Composable
internal fun ProMaskViewChoices(view: ProEditableMaskView, enabled: Boolean, onView: (ProEditableMaskView) -> Unit) {
    MaskChoiceRow {
        ProEditableMaskView.entries.forEach { item ->
            MaskChoice(item.label, "pro-mask-view-" + item.name.lowercase(),
                selected = item == view, enabled = enabled, onClick = { onView(item) })
        }
    }
}

@Composable
private fun MaskChoiceRow(content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) { content() }
}

@Composable
private fun MaskChoice(label: String, tag: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).testTag(tag).clip(shape)
            .background(if (selected) Color(0xFF345548) else Color(0xFF292F3C))
            .border(if (selected) 1.5.dp else 1.dp,
                if (selected) EditorMint else Color(0xFF414B5B), shape)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = if (selected && enabled) EditorWhite else EditorMuted, fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun MaskAdjustment(
    title: String, valueLabel: String, tag: String, value: Float, range: ClosedFloatingPointRange<Float>,
    enabled: Boolean, onFinished: (() -> Unit)? = null, onChange: (Float) -> Unit
) {
    Column(Modifier.fillMaxWidth()) {
        Text(title, color = EditorWhite, fontSize = 13.sp)
        Text(valueLabel, color = EditorMint, fontSize = 12.sp)
        Slider(
            value = value, onValueChange = onChange, onValueChangeFinished = onFinished,
            valueRange = range, enabled = enabled,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag)
                .semantics {
                    contentDescription = title
                    stateDescription = valueLabel
                },
            colors = SliderDefaults.colors(thumbColor = EditorMint, activeTrackColor = EditorMint)
        )
    }
}
