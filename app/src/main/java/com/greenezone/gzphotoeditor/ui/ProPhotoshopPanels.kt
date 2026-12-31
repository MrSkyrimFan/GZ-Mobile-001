package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.ProAspect
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProBlend
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProMath
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerKind
import com.greenezone.gzphotoeditor.editor.ProPixelEffect
import com.greenezone.gzphotoeditor.editor.ProRetouchKind
import com.greenezone.gzphotoeditor.editor.ProSelection
import com.greenezone.gzphotoeditor.editor.ProSelectionKind
import com.greenezone.gzphotoeditor.editor.ProToolMath
import com.greenezone.gzphotoeditor.editor.hasPhotoPerspective
import kotlin.math.roundToInt

/** Shape-based selection tools. Applying a selection creates or replaces the layer mask. */
@Composable
internal fun ProSelectionPanel(
    layer: ProLayer,
    enabled: Boolean,
    selectedKind: ProSelectionKind,
    onKind: (ProSelectionKind) -> Unit,
    draft: ProSelection?,
    onApply: () -> Unit,
    onDiscard: () -> Unit
) {
    val unavailable = proAnalyticMaskUnavailableReason(layer)
    if (unavailable != null) {
        Text(unavailable, color = EditorMuted, fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 13.dp))
        return
    }

    Text("Drag on the canvas to select an area. Tap Apply layer mask to keep it.",
        color = EditorWhite, fontSize = 12.sp,
        modifier = Modifier.padding(horizontal = 13.dp))
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).horizontalScroll(rememberScrollState())
        .padding(horizontal = 9.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        ProSelectionKind.entries.forEach { option ->
            DockChip(option.label, option == selectedKind, enabled) { onKind(option) }
        }
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).horizontalScroll(rememberScrollState())
        .padding(horizontal = 9.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        DockChip("Apply layer mask", false,
            enabled = enabled && draft?.let(ProToolMath::valid) == true, onClick = onApply)
        DockChip("Discard selection", false, enabled = enabled && draft != null, onClick = onDiscard)
    }
}

/** Controls for the existing geometric layer mask. */
@Composable
internal fun ProAnalyticMaskPanel(
    layer: ProLayer,
    enabled: Boolean,
    featherEnabled: Boolean,
    onOpenSelect: () -> Unit,
    onInvert: () -> Unit,
    onRemove: () -> Unit,
    onFeather: (Float) -> Unit,
    onResetFeather: () -> Unit,
    onFinish: () -> Unit
) {
    val unavailable = proAnalyticMaskUnavailableReason(layer)
    if (unavailable != null) {
        Text(unavailable, color = EditorMuted, fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 13.dp))
        return
    }

    val mask = layer.mask
    val warped = layer.hasPhotoPerspective
    Text(
        if (mask == null) "This layer has no mask. Use Select to choose an area."
        else "Layer mask · " + mask.kind.label,
        color = EditorMuted, fontSize = 12.sp,
        modifier = Modifier.padding(horizontal = 13.dp)
    )
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).horizontalScroll(rememberScrollState())
        .padding(horizontal = 9.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        DockChip("New selection", false, enabled = enabled && !warped, onClick = onOpenSelect)
        if (mask != null) {
            DockChip("Invert mask", mask.inverted, enabled = enabled, onClick = onInvert)
            DockChip("Remove mask", false, enabled = enabled, onClick = onRemove)
        }
    }
    if (mask != null && warped) {
        Text(if (featherEnabled) "Reset photo perspective to replace this mask."
            else "Reset photo perspective to replace this mask or change its feather.",
            color = EditorMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 13.dp))
    }
    if (mask != null && featherEnabled) {
        SingleAdjustment("Feather", mask.feather, 0f, .2f, enabled,
            onReset = onResetFeather, onChange = onFeather, onFinished = onFinish)
    }
}

private fun proAnalyticMaskUnavailableReason(layer: ProLayer): String? = when {
    layer.kind != ProLayerKind.IMAGE && layer.kind != ProLayerKind.ADJUSTMENT ->
        "Choose an image or adjustment layer to create an editable mask."
    !layer.visible || layer.opacity <= 0f ->
        "Show this layer and raise its opacity to preview the mask."
    else -> null
}

@Composable
internal fun ProRetouchPanel(
    layer: ProLayer,
    mode: ProRetouchKind,
    onMode: (ProRetouchKind) -> Unit,
    radius: Float,
    onRadius: (Float) -> Unit,
    strength: Float,
    onStrength: (Float) -> Unit,
    sourceChosen: Boolean,
    onClearSource: () -> Unit,
    onUndoMark: () -> Unit,
    onClearMarks: () -> Unit
) {
    if (layer.kind != ProLayerKind.IMAGE) {
        Text("Choose an image layer to use Clone stamp or Soft repair.",
            color = EditorMuted, fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 13.dp))
        return
    }
    if (!layer.visible || layer.opacity <= 0f) {
        Text("Show this image and raise its opacity to preview retouching.",
            color = EditorMuted, fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 13.dp))
        return
    }
    Text(if (sourceChosen) "Press and hold a destination to stamp. Reset source to sample again."
        else "Press and hold a clean source, then hold each area to repair. A short tap hides the controls.",
        color = EditorWhite, fontSize = 12.sp,
        modifier = Modifier.padding(horizontal = 13.dp))
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
        .padding(horizontal = 9.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ProRetouchKind.entries.forEach { option ->
            DockChip(option.label, mode == option) { onMode(option) }
        }
        DockChip("Reset source", false, enabled = sourceChosen, onClick = onClearSource)
    }
    Text("Repair radius", color = EditorMuted, fontSize = 11.sp,
        modifier = Modifier.padding(start = 14.dp))
    Slider(value = radius, valueRange = .005f.. .20f,
        onValueChange = onRadius,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
    Text("Brush strength", color = EditorMuted, fontSize = 11.sp,
        modifier = Modifier.padding(start = 14.dp))
    Slider(value = strength, valueRange = .1f..1f,
        onValueChange = onStrength,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
        .padding(horizontal = 9.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        DockChip("Undo last repair", false,
            enabled = layer.retouches.isNotEmpty(), onClick = onUndoMark)
        DockChip("Clear repairs", false,
            enabled = layer.retouches.isNotEmpty(), onClick = onClearMarks)
    }
}

@Composable
internal fun ProPixelEffectPanel(
    layer: ProLayer,
    canAdd: Boolean,
    enabled: Boolean,
    onAdd: () -> Unit,
    onEffect: (ProPixelEffect) -> Unit,
    onAmount: (Float) -> Unit,
    onAmountDone: () -> Unit
) {
    if (layer.kind != ProLayerKind.ADJUSTMENT) {
        TextButton(enabled = canAdd && enabled, onClick = onAdd) {
            Text("Add adjustment layer", color = EditorMint)
        }
        return
    }
    Text(if (layer.mask == null) "Applies to the visible composition below this layer."
        else "Applies to the masked area of the composition below.",
        color = EditorMuted, fontSize = 12.sp,
        modifier = Modifier.padding(horizontal = 13.dp))
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
        .padding(horizontal = 9.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ProPixelEffect.entries.forEach { effect ->
            val label = if (effect == ProPixelEffect.GRAYSCALE) "Black & white" else effect.label
            DockChip(label, layer.effect == effect, enabled = enabled) { onEffect(effect) }
        }
    }
    if (layer.effect == ProPixelEffect.THRESHOLD ||
        layer.effect == ProPixelEffect.POSTERIZE) {
        Text("Effect amount", color = EditorMuted, fontSize = 11.sp,
            modifier = Modifier.padding(start = 14.dp))
        Slider(value = layer.effectAmount.coerceIn(0f, 1f), valueRange = 0f..1f,
            enabled = enabled, onValueChange = onAmount, onValueChangeFinished = onAmountDone,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
    }
}


/** The selected layer owns its blend property even when it contributes no visible pixels. */
@Composable
internal fun ProBlendPanel(
    layer: ProLayer,
    backdrop: String,
    guidance: String,
    enabled: Boolean,
    onMode: (ProBlend) -> Unit,
    onOpacity: (Float) -> Unit,
    onOpacityDone: () -> Unit
) {
    ProBlendPanel(layer, backdrop, guidance, enabled, onMode, onOpacity, onOpacityDone, null)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProBlendPanel(
    layer: ProLayer,
    backdrop: String,
    guidance: String,
    enabled: Boolean,
    onMode: (ProBlend) -> Unit,
    onOpacity: (Float) -> Unit,
    onOpacityDone: () -> Unit,
    disabledReason: String?
) {
    var choicesOpen by remember { mutableStateOf(false) }
    LaunchedEffect(enabled) {
        if (!enabled) choicesOpen = false
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 13.dp)) {
        Text(backdrop, color = EditorWhite, fontSize = 12.sp)
        Text(guidance, color = EditorMuted, fontSize = 12.sp)
        if (!enabled) {
            Text(disabledReason ?: "Finish the current operation to change this layer.",
                color = EditorMuted, fontSize = 12.sp)
        }
        Box {
            TextButton(
                onClick = { choicesOpen = true },
                enabled = enabled,
                modifier = Modifier.heightIn(min = 48.dp)
            ) { Text("Blend mode: " + layer.blend.label) }
            DropdownMenu(
                expanded = choicesOpen && enabled,
                onDismissRequest = { choicesOpen = false },
                modifier = Modifier.heightIn(max = 320.dp).widthIn(min = 176.dp).testTag("pro-blend-menu")
            ) {
                ProBlend.entries.forEach { mode ->
                    val active = mode == layer.blend
                    DropdownMenuItem(
                        text = { Text(mode.label, color = if (active) EditorMint else EditorWhite) },
                        modifier = Modifier.heightIn(min = 48.dp).semantics { selected = active },
                        onClick = {
                            choicesOpen = false
                            onMode(mode)
                        }
                    )
                }
            }
        }
        val percentage = (layer.opacity * 100).roundToInt().toString() + "%"
        Text("Layer opacity · " + percentage, color = EditorMuted, fontSize = 12.sp)
        val opacityInteractions = remember { MutableInteractionSource() }
        val opacityColors = SliderDefaults.colors()
        Slider(
            value = layer.opacity,
            enabled = enabled,
            onValueChange = onOpacity,
            onValueChangeFinished = onOpacityDone,
            modifier = Modifier.fillMaxWidth().testTag("pro-layer-opacity").semantics {
                contentDescription = "Layer opacity"
                stateDescription = percentage
            },
            interactionSource = opacityInteractions,
            colors = opacityColors,
            thumb = {
                Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                    SliderDefaults.Thumb(
                        interactionSource = opacityInteractions,
                        colors = opacityColors,
                        enabled = enabled
                    )
                }
            }
        )
    }
}

@Composable
internal fun ProPreciseTransformDialog(
    layer: ProLayer,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onApply: (x: Float, y: Float, scale: Float, rotation: Float) -> Unit
) {
    fun display(value: Float): String = String.format(java.util.Locale.ROOT, "%.3f", value)
        .trimEnd('0').trimEnd('.')

    val initialX = display(layer.x * 100f)
    val initialY = display(layer.y * 100f)
    val initialScale = display(layer.scale * 100f)
    val initialRotation = display(layer.rotationDegrees)
    var x by remember { mutableStateOf(initialX) }
    var y by remember { mutableStateOf(initialY) }
    var scale by remember { mutableStateOf(initialScale) }
    var rotation by remember { mutableStateOf(initialRotation) }
    fun number(text: String, range: ClosedFloatingPointRange<Float>): Float? =
        text.trim().replace(',', '.').toFloatOrNull()?.takeIf { it.isFinite() && it in range }

    val xValue = number(x, 0f..100f)
    val yValue = number(y, 0f..100f)
    val scaleValue = number(scale, 10f..200f)
    val rotationValue = number(rotation, -180f..180f)
    val valid = enabled && xValue != null && yValue != null && scaleValue != null && rotationValue != null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Precise transform") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(layer.name + " · " + layer.kind.label)
                Text("X and Y position the layer center on the canvas. Scale is uniform.")
                OutlinedTextField(value = x, onValueChange = { x = it }, singleLine = true,
                    label = { Text("X position (%)") }, isError = xValue == null,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                OutlinedTextField(value = y, onValueChange = { y = it }, singleLine = true,
                    label = { Text("Y position (%)") }, isError = yValue == null,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                OutlinedTextField(value = scale, onValueChange = { scale = it }, singleLine = true,
                    label = { Text("Scale (%)") }, isError = scaleValue == null,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                OutlinedTextField(value = rotation, onValueChange = { rotation = it }, singleLine = true,
                    label = { Text("Rotation (°)") }, isError = rotationValue == null,
                    modifier = Modifier.fillMaxWidth())
                Text("Position 0–100%. Scale 10–200%. Rotation −180 to 180°.")
                if (!enabled) Text("The selected layer changed.")
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = {
                if (enabled && xValue != null && yValue != null && scaleValue != null && rotationValue != null) {
                    onApply(
                        if (x == initialX) layer.x else xValue / 100f,
                        if (y == initialY) layer.y else yValue / 100f,
                        if (scale == initialScale) layer.scale else scaleValue / 100f,
                        if (rotation == initialRotation) layer.rotationDegrees else rotationValue
                    )
                }
            }) { Text("Apply") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
internal fun ProCanvasProperties(document: ProDocument, enabled: Boolean, onEdit: (ProDocument) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        if (document.sourceAspectRatio != null) {
            Text("Source aspect", color = EditorMint, modifier = Modifier.align(Alignment.CenterVertically))
        }
        ProAspect.entries.forEach { aspect ->
            DockChip(aspect.label, document.sourceAspectRatio == null && document.aspect == aspect, enabled) {
                onEdit(ProMath.withAspect(document, aspect))
            }
        }
    }
    Row(Modifier.testTag("pro-canvas-backgrounds")
        .horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        ProBackground.entries.forEach { background ->
            DockChip(background.label, document.background == background, enabled) {
                onEdit(document.copy(background = background))
            }
        }
    }
}
