package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.ProGroupMask
import com.greenezone.gzphotoeditor.editor.ProGroupMaskPlacement
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProSavedSelections
import java.math.BigDecimal
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

private class GroupMaskPositionRequest(
    val mask: ProGroupMask, val baseOnly: Boolean, val ownsForeground: () -> Boolean
)

/** Inline group-mask controls. The workspace deck owns vertical scrolling and all writes. */
@Composable
internal fun ProGroupMaskPanel(
    groupId: String,
    groupName: String,
    mask: ProGroupMask?,
    savedSelections: ProSavedSelections,
    photoRanges: List<ProLayer>,
    copyingPhotoRange: Boolean,
    onCopyPhotoRange: (ProLayer) -> Unit,
    onCancelPhotoRangeCopy: () -> Unit,
    enabled: Boolean,
    onCreateRevealed: () -> Unit,
    onApplySelection: (String) -> Unit,
    ownsBasePosition: () -> Boolean,
    onSetBasePosition: (ProGroupMask, Int, Int) -> Unit,
    onSetPosition: (ProGroupMask, Double, Double, Int, Int) -> Unit,
    onToggleLink: (ProGroupMask) -> Unit,
    onSetEnabled: (Boolean) -> Unit,
    onInvert: () -> Unit,
    onDensityChange: (Int) -> Unit,
    onDensityFinished: () -> Unit,
    onRemove: () -> Unit,
    densityDraft: Int?,
    painting: Boolean,
    canPaint: Boolean,
    brush: ProEditableMaskBrush,
    onTogglePainting: () -> Unit,
    onBrushChange: (ProEditableMaskBrush) -> Unit,
    view: ProEditableMaskView,
    canInspect: Boolean,
    onView: (ProEditableMaskView) -> Unit
) {
    val current = mask?.takeIf { it.groupId == groupId }
    val available = enabled && (mask == null || current != null)
    var selectionPicker by remember(groupId) { mutableStateOf<Any?>(null) }
    val visibleSelectionPicker = selectionPicker
    val canChooseSelection by rememberUpdatedState(available)
    val liveSavedSelections by rememberUpdatedState(savedSelections.channels)
    var photoRangePicker by remember(groupId) { mutableStateOf<Any?>(null) }
    val visiblePhotoRangePicker = photoRangePicker
    val livePhotoRanges by rememberUpdatedState(photoRanges)
    val canChoosePhotoRange by rememberUpdatedState(available && !painting && !copyingPhotoRange)
    val channels = savedSelections.channels
    var positionRequest by remember(groupId) { mutableStateOf<GroupMaskPositionRequest?>(null) }
    val liveMask by rememberUpdatedState(current)
    val canPosition by rememberUpdatedState(
        available && !painting && !copyingPhotoRange && current != null && ownsBasePosition()
    )

    Column(
        Modifier.fillMaxWidth().testTag("pro-group-mask-panel").padding(horizontal = 12.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            "$groupName · Group mask", color = EditorWhite, fontWeight = FontWeight.SemiBold,
            fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis
        )
        if (current?.pixelBase != null) {
            Text("Base · Fixed to canvas", color = EditorMuted, fontSize = 12.sp)
        }
        if (current != null) {
            TextButton(
                onClick = onTogglePainting,
                enabled = available && canPaint && current.enabled && current.density > 0,
                modifier = maskAction("paint").semantics {
                    stateDescription = if (painting) "Painting" else "Off"
                }
            ) {
                Text(if (painting) "Done painting mask" else "Paint group mask")
            }
            if (painting && current.enabled) {
                Text("Brush on the canvas to edit this group’s mask.", color = EditorMuted, fontSize = 12.sp)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ProEditableMaskBrushMode.entries.forEach { mode ->
                        TextButton(onClick = { onBrushChange(brush.copy(mode = mode)) },
                            enabled = available && canPaint,
                            modifier = maskAction("paint-${mode.name.lowercase()}").semantics {
                                if (brush.mode == mode) stateDescription = "Selected"
                            }) {
                            Text(mode.label, color = if (brush.mode == mode && available) EditorMint else Color.Unspecified)
                        }
                    }
                }
                SingleAdjustment("Brush size", brush.radius * 100, .5f, 25f, available && canPaint,
                    onReset = { onBrushChange(brush.copy(radius = .05f)) },
                    onChange = { onBrushChange(brush.copy(radius = it / 100)) },
                    onFinished = {}, valueSuffix = "%")
                SingleAdjustment("Brush softness", brush.softness * 100f, 0f, 100f, available && canPaint,
                    onReset = { onBrushChange(brush.copy(softness = 0f)) },
                    onChange = { onBrushChange(brush.copy(softness = it / 100f)) },
                    onFinished = {}, valueSuffix = "%")
                if (brush.mode == ProEditableMaskBrushMode.PARTIAL) {
                    SingleAdjustment("Brush coverage", brush.partialCoverage * 100f / 255f, 1f, 99f, available && canPaint,
                        onReset = { onBrushChange(brush.copy(partialCoverage = 128)) },
                        onChange = { onBrushChange(brush.copy(partialCoverage = (it * 255 / 100).roundToInt())) },
                        onFinished = {}, valueSuffix = "%")
                }
                ProMaskFlowControls(brush, available && canPaint, onBrushChange, showHeading = true)
                val pressureEnabled = available && canPaint
                Text(
                    if (brush.penPressure) "Pen pressure · On" else "Pen pressure · Off",
                    color = if (brush.penPressure && pressureEnabled) EditorMint else EditorMuted,
                    fontSize = 13.sp,
                    modifier = maskAction("pen-pressure")
                        .selectable(brush.penPressure, pressureEnabled, role = Role.Checkbox) {
                            onBrushChange(brush.copy(penPressure = !brush.penPressure))
                        }
                        .padding(horizontal = 10.dp, vertical = 12.dp)
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (current == null) {
                TextButton(onClick = onCreateRevealed, enabled = available, modifier = maskAction("create")) {
                    Text("Create group mask")
                }
            } else {
                TextButton(onClick = { onSetEnabled(!current.enabled) }, enabled = available,
                    modifier = maskAction("enabled")) {
                    Text(if (current.enabled) "Disable group mask" else "Enable group mask")
                }
                TextButton(onClick = onInvert, enabled = available,
                    modifier = maskAction("invert").semantics {
                        stateDescription = if (current.inverted) "Inverted" else "Normal"
                    }) {
                    Text("Invert group mask", color = if (current.inverted && available) EditorMint else Color.Unspecified)
                }
            }
            if (channels.isNotEmpty()) {
                TextButton(onClick = {
                    if (canChooseSelection && selectionPicker === visibleSelectionPicker) {
                        selectionPicker = if (visibleSelectionPicker == null) Any() else null
                    }
                }, enabled = available, modifier = maskAction("channels").semantics {
                    stateDescription = if (visibleSelectionPicker != null) "Expanded" else "Collapsed"
                }) {
                    Text(if (visibleSelectionPicker != null) "Hide saved selections" else "Use saved selection")
                }
            }
        }

        if (copyingPhotoRange) {
            Text("Checking the photo and copying its refined range…", color = EditorMuted)
            TextButton(onClick = onCancelPhotoRangeCopy, modifier = maskAction("photo-copy-cancel")) {
                Text("Cancel copy")
            }
        } else if (photoRanges.isNotEmpty() && !painting) {
            TextButton(onClick = {
                if (canChoosePhotoRange && photoRangePicker === visiblePhotoRangePicker) {
                    photoRangePicker = if (visiblePhotoRangePicker == null) Any() else null
                }
            }, enabled = available, modifier = maskAction("photo-ranges").semantics {
                stateDescription = if (visiblePhotoRangePicker != null) "Expanded" else "Collapsed"
            }) {
                Text(if (visiblePhotoRangePicker != null) "Hide photos" else "Copy refined photo range…")
            }
            if (visiblePhotoRangePicker != null) {
                DisposableEffect(visiblePhotoRangePicker) {
                    onDispose {
                        if (photoRangePicker === visiblePhotoRangePicker) photoRangePicker = null
                    }
                }
                for (photo in photoRanges) key(photo.layerId) {
                    TextButton(
                        onClick = {
                            if (canChoosePhotoRange && photoRangePicker === visiblePhotoRangePicker &&
                                photo in livePhotoRanges) {
                                photoRangePicker = null
                                onCopyPhotoRange(photo)
                            }
                        },
                        enabled = available,
                        modifier = Modifier.fillMaxWidth().then(maskAction("photo-range-${photo.layerId}"))
                    ) {
                        Text(photo.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        if (current?.enabled == true) GroupMaskViews(view, canInspect, onView)

        if (visibleSelectionPicker != null && channels.isNotEmpty()) {
            DisposableEffect(visibleSelectionPicker) {
                onDispose {
                    if (selectionPicker === visibleSelectionPicker) selectionPicker = null
                }
            }
            Column(Modifier.fillMaxWidth().testTag("pro-group-mask-channel-list")) {
                for (channel in channels) key(channel.id) {
                    TextButton(
                        onClick = {
                            if (canChooseSelection && selectionPicker === visibleSelectionPicker &&
                                channel in liveSavedSelections) {
                                selectionPicker = null
                                onApplySelection(channel.id)
                            }
                        },
                        enabled = available,
                        modifier = Modifier.fillMaxWidth().then(maskAction("channel-${channel.id}"))
                    ) {
                        Text(channel.name, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }

        if (current != null) {
            key(current, ownsBasePosition, canPosition) {
                val mounted = remember { AtomicBoolean(true) }
                DisposableEffect(mounted) {
                    onDispose {
                        mounted.set(false)
                        if (positionRequest?.ownsForeground === ownsBasePosition) positionRequest = null
                    }
                }
                fun ownsPosition(): Boolean = mounted.get() && canPosition && liveMask === current &&
                    positionRequest == null && ownsBasePosition()
                if (current.pixelBase != null) {
                    TextButton(onClick = {
                        if (ownsPosition()) positionRequest = GroupMaskPositionRequest(current, true, ownsBasePosition)
                    }, enabled = canPosition, modifier = maskAction("base-position")) { Text("Position mask base…") }
                }
                TextButton(onClick = {
                    if (ownsPosition()) positionRequest = GroupMaskPositionRequest(current, false, ownsBasePosition)
                }, enabled = canPosition, modifier = maskAction("position")) { Text("Position group mask…") }
                TextButton(onClick = {
                    if (ownsPosition()) onToggleLink(current)
                }, enabled = canPosition, modifier = maskAction("link")) {
                    Text(if (current.placement.linked) "Unlink group mask" else "Link group mask")
                }
            }
            val density = (densityDraft ?: current.density).coerceIn(0, 255)
            val value = "${(density * 100f / 255).roundToInt()}%"
            Text("Mask density · $value", color = EditorWhite, fontSize = 13.sp)
            Slider(
                value = density.toFloat(),
                onValueChange = { onDensityChange(it.roundToInt()) },
                onValueChangeFinished = onDensityFinished,
                valueRange = 0f..255f,
                enabled = available,
                modifier = Modifier.fillMaxWidth().then(maskAction("density")).semantics {
                    contentDescription = "Mask density"
                    stateDescription = value
                },
                colors = SliderDefaults.colors(thumbColor = EditorMint, activeTrackColor = EditorMint)
            )
            TextButton(onClick = onRemove, enabled = available, modifier = maskAction("remove")) {
                Text("Remove group mask")
            }
        }
    }

    val positioned = positionRequest
    if (positioned != null && current === positioned.mask && canPosition &&
        positioned.ownsForeground === ownsBasePosition) {
        key(positioned) {
            DisposableEffect(positioned) {
                onDispose {
                    if (positionRequest === positioned) positionRequest = null
                }
            }
            GroupMaskPositionDialog(positioned, onDismiss = {
                if (positionRequest === positioned) positionRequest = null
            }) { left, top, scalePercent, rotationHundredths ->
                if (positionRequest === positioned && liveMask === positioned.mask && canPosition &&
                    positioned.ownsForeground()) {
                    positionRequest = null
                    if (positioned.baseOnly) onSetBasePosition(positioned.mask, left.toInt(), top.toInt())
                    else onSetPosition(positioned.mask, left, top, scalePercent, rotationHundredths)
                }
            }
        }
    }
}

private data class GroupMaskPositionInput(val left: String, val top: String, val scale: String, val rotation: String)

private val groupMaskAnglePattern = Regex("[+-]?(?:[0-9]{1,3}(?:\\.[0-9]{0,2})?|\\.[0-9]{1,2})")

@Composable
private fun GroupMaskPositionDialog(
    request: GroupMaskPositionRequest, onDismiss: () -> Unit, onApply: (Double, Double, Int, Int) -> Unit
) {
    val mask = request.mask
    val base = if (request.baseOnly) requireNotNull(mask.pixelBase) else null
    val minimumLeft = if (base == null) -mask.artboard.width else 0
    val minimumTop = if (base == null) -mask.artboard.height else 0
    val maximumLeft = mask.artboard.width - (base?.plane?.size?.width ?: 0)
    val maximumTop = mask.artboard.height - (base?.plane?.size?.height ?: 0)
    val originalLeft = base?.left?.toDouble() ?: mask.placement.x * mask.artboard.width
    val originalTop = base?.top?.toDouble() ?: mask.placement.y * mask.artboard.height
    val originalScale = mask.placement.scalePercent
    val originalRotation = mask.placement.rotationHundredths
    val tags = if (request.baseOnly) "base-" else "position-"
    val inputLimit = if (request.baseOnly) 6 else 24
    var input by remember {
        mutableStateOf(GroupMaskPositionInput(
            originalLeft.toString().removeSuffix(".0"), originalTop.toString().removeSuffix(".0"),
            originalScale.toString(),
            BigDecimal.valueOf(originalRotation.toLong(), 2).stripTrailingZeros().toPlainString()
        ))
    }
    fun updateInput(
        left: String = input.left, top: String = input.top,
        scale: String = input.scale, rotation: String = input.rotation
    ) {
        val next = GroupMaskPositionInput(left.take(inputLimit), top.take(inputLimit), scale.take(4), rotation.take(24))
        if (input != next) input = next
    }
    val displayed = input
    fun parse(value: String): Double? =
        if (request.baseOnly) value.toIntOrNull()?.toDouble() else value.toDoubleOrNull()
    val x = parse(displayed.left)
    val y = parse(displayed.top)
    val scale = displayed.scale.toIntOrNull()
    val rotation = displayed.rotation.takeIf(groupMaskAnglePattern::matches)
        ?.toBigDecimalOrNull()?.movePointRight(2)?.toInt()
    val scaleRange = ProGroupMaskPlacement.MIN_SCALE_PERCENT..ProGroupMaskPlacement.MAX_SCALE_PERCENT
    val rotationRange = ProGroupMaskPlacement.MIN_ROTATION_HUNDREDTHS..ProGroupMaskPlacement.MAX_ROTATION_HUNDREDTHS
    val canApply = x != null && y != null && scale != null && rotation != null &&
        x in minimumLeft.toDouble()..maximumLeft.toDouble() &&
        y in minimumTop.toDouble()..maximumTop.toDouble() && scale in scaleRange && rotation in rotationRange &&
        (x != originalLeft || y != originalTop || scale != originalScale || rotation != originalRotation)
    val keyboard = KeyboardOptions(keyboardType = if (request.baseOnly) KeyboardType.Number else KeyboardType.Text)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (request.baseOnly) "Position mask base" else "Position group mask") },
        text = {
            val scroll = if (request.baseOnly) Modifier else Modifier.verticalScroll(rememberScrollState())
            Column(modifier = scroll, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(displayed.left, { updateInput(left = it) }, label = { Text(if (request.baseOnly) "Left (px)" else "Horizontal offset (px)") },
                    supportingText = { Text("$minimumLeft–$maximumLeft") }, singleLine = true, keyboardOptions = keyboard,
                    modifier = Modifier.fillMaxWidth().then(maskAction("${tags}left")))
                OutlinedTextField(displayed.top, { updateInput(top = it) }, label = { Text(if (request.baseOnly) "Top (px)" else "Vertical offset (px)") },
                    supportingText = { Text("$minimumTop–$maximumTop") }, singleLine = true, keyboardOptions = keyboard,
                    modifier = Modifier.fillMaxWidth().then(maskAction("${tags}top")))
                if (!request.baseOnly) {
                    OutlinedTextField(displayed.scale, { updateInput(scale = it) }, label = { Text("Scale (%)") },
                        supportingText = { Text("${scaleRange.first}–${scaleRange.last}% · mask artboard center") },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth().then(maskAction("position-scale")))
                    OutlinedTextField(displayed.rotation, { updateInput(rotation = it) }, label = { Text("Rotation (°)") },
                        supportingText = { Text("−180–180° · positive turns clockwise") },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                        modifier = Modifier.fillMaxWidth().then(maskAction("position-rotation")))
                }
            }
        },
        confirmButton = {
            key(displayed) {
                TextButton(enabled = canApply, onClick = {
                    if (input === displayed && canApply) {
                        onApply(requireNotNull(x), requireNotNull(y), requireNotNull(scale), requireNotNull(rotation))
                    }
                }, modifier = maskAction("${tags}apply")) { Text("Apply position") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GroupMaskViews(
    selected: ProEditableMaskView, enabled: Boolean, onView: (ProEditableMaskView) -> Unit
) {
    FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (view in ProEditableMaskView.entries) {
            Text(view.label, color = if (view == selected && enabled) EditorMint else EditorMuted,
                fontSize = 13.sp, modifier = maskAction("view-" + view.name.lowercase())
                    .selectable(view == selected, enabled, role = Role.RadioButton) { onView(view) }
                    .padding(horizontal = 10.dp, vertical = 12.dp))
        }
    }
}

private fun maskAction(tag: String) =
    Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).testTag("pro-group-mask-$tag")
