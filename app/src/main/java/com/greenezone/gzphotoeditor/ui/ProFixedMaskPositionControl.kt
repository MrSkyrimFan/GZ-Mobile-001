package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.ProMaskArtboardPose

@Composable
internal fun ProFixedMaskPositionControl(
    ownerId: String,
    pose: ProMaskArtboardPose,
    enabled: Boolean,
    onCommit: (Float, Float) -> Unit
) {
    var editing by remember(ownerId, pose) { mutableStateOf(false) }
    TextButton(onClick = { editing = true }, enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp).testTag("pro-mask-position-open")) {
        Text("Position mask…")
    }
    if (editing) {
        ProFixedMaskPositionDialog(
            ownerId, pose, enabled,
            onDismiss = { editing = false },
            onApply = { next ->
                editing = false
                onCommit(next.x, next.y)
            }
        )
    }
}

@Composable
internal fun ProFixedMaskPositionDialog(
    owner: Any,
    pose: ProMaskArtboardPose,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onApply: (ProMaskArtboardPose) -> Unit,
    title: String = "Position mask",
    tagPrefix: String = "pro-mask-position",
    allowRotation: Boolean = false,
    allowUnchanged: Boolean = false,
    onReset: (() -> Unit)? = null,
    onLinkKeepingPosition: (() -> Unit)? = null,
    positionUnavailable: String? = null
) {
    val originalX = (pose.x * 100f).toString().removeSuffix(".0")
    val originalY = (pose.y * 100f).toString().removeSuffix(".0")
    val originalRotation = pose.rotationDegrees.toString().removeSuffix(".0")
    var xText by remember(owner, pose) { mutableStateOf(originalX) }
    var yText by remember(owner, pose) { mutableStateOf(originalY) }
    var rotationText by remember(owner, pose) { mutableStateOf(originalRotation) }
    var inputRevision by remember(owner, pose) { mutableLongStateOf(0L) }
    val displayedInputRevision = inputRevision
    val x = if (xText == originalX) pose.x else xText.toFloatOrNull()?.div(100f)
    val y = if (yText == originalY) pose.y else yText.toFloatOrNull()?.div(100f)
    val rotation = if (allowRotation) rotationText.toFloatOrNull() else pose.rotationDegrees
    val next = if (x != null && y != null && rotation != null) {
        pose.copy(x = x, y = y, rotationDegrees = rotation).takeIf { it.isSerializable() }
    } else null
    val canPosition = enabled && positionUnavailable == null
    val canApply = canPosition && next != null && (allowUnchanged || next != pose)
    val canKeepPosition = enabled && next == pose
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            val fields = Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())
            Column(fields, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(positionUnavailable ?: "Set the mask center relative to the artboard. The left and top edges are 0%.")
                OutlinedTextField(
                    value = xText,
                    onValueChange = {
                        if (it.length <= 16 && it != xText) {
                            xText = it
                            inputRevision++
                        }
                    },
                    label = { Text("Horizontal position (%)") },
                    modifier = Modifier.testTag("$tagPrefix-x"),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    isError = xText.isNotEmpty() && (x == null || !pose.copy(x = x).isSerializable()),
                    enabled = canPosition,
                    singleLine = true
                )
                OutlinedTextField(
                    value = yText,
                    onValueChange = {
                        if (it.length <= 16 && it != yText) {
                            yText = it
                            inputRevision++
                        }
                    },
                    label = { Text("Vertical position (%)") },
                    modifier = Modifier.testTag("$tagPrefix-y"),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    isError = yText.isNotEmpty() && (y == null || !pose.copy(y = y).isSerializable()),
                    enabled = canPosition,
                    singleLine = true
                )
                if (allowRotation) {
                    OutlinedTextField(
                        value = rotationText,
                        onValueChange = {
                            if (it.length <= 16 && it != rotationText) {
                                rotationText = it
                                inputRevision++
                            }
                        },
                        label = { Text("Rotation (°)") },
                        supportingText = { Text("–180° to 180°") },
                        modifier = Modifier.testTag("$tagPrefix-rotation"),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        isError = rotationText.isNotEmpty() && (rotation == null || rotation !in -180f..180f),
                        enabled = canPosition,
                        singleLine = true
                    )
                }
                if (onLinkKeepingPosition != null) {
                    Text(if (next == pose)
                        "Link and keep position follows the photo without moving the mask."
                    else "Link and keep position uses the saved coordinates. Apply or cancel these position changes first.",
                        modifier = Modifier.testTag("$tagPrefix-link-help"))
                    TextButton(enabled = canKeepPosition, onClick = {
                        if (canKeepPosition && displayedInputRevision == inputRevision) onLinkKeepingPosition()
                    }, modifier = Modifier.testTag("$tagPrefix-keep-position")) {
                        Text("Link and keep position")
                    }
                }
                if (onReset != null) {
                    Text("Apply position keeps the mask fixed on the artboard. Reset and link to photo returns it to the photo.",
                        modifier = Modifier.testTag("$tagPrefix-actions-help"))
                    TextButton(enabled = enabled, onClick = onReset, modifier = Modifier.testTag("$tagPrefix-link")) {
                        Text("Reset and link to photo")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = canApply,
                onClick = {
                    if (canApply && displayedInputRevision == inputRevision) {
                        next?.let(onApply)
                    }
                },
                modifier = Modifier.testTag("$tagPrefix-apply")
            ) { Text("Apply position") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
