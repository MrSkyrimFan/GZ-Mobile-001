package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
    if (!editing) return

    val originalX = (pose.x * 100f).toString().removeSuffix(".0")
    val originalY = (pose.y * 100f).toString().removeSuffix(".0")
    var xText by remember(ownerId, pose) { mutableStateOf(originalX) }
    var yText by remember(ownerId, pose) { mutableStateOf(originalY) }
    val x = if (xText == originalX) pose.x else xText.toFloatOrNull()?.div(100f)
    val y = if (yText == originalY) pose.y else yText.toFloatOrNull()?.div(100f)
    val next = if (x != null && y != null) pose.copy(x = x, y = y).takeIf { it.isSerializable() } else null
    AlertDialog(
        onDismissRequest = { editing = false },
        title = { Text("Position mask") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Set the mask center relative to the artboard. The left and top edges are 0%.")
                OutlinedTextField(
                    value = xText,
                    onValueChange = { if (it.length <= 16) xText = it },
                    label = { Text("Horizontal position (%)") },
                    modifier = Modifier.testTag("pro-mask-position-x"),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    isError = xText.isNotEmpty() && (x == null || !pose.copy(x = x).isSerializable()),
                    enabled = enabled,
                    singleLine = true
                )
                OutlinedTextField(
                    value = yText,
                    onValueChange = { if (it.length <= 16) yText = it },
                    label = { Text("Vertical position (%)") },
                    modifier = Modifier.testTag("pro-mask-position-y"),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    isError = yText.isNotEmpty() && (y == null || !pose.copy(y = y).isSerializable()),
                    enabled = enabled,
                    singleLine = true
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = enabled && next != null && next != pose,
                onClick = {
                    editing = false
                    next?.let { onCommit(it.x, it.y) }
                },
                modifier = Modifier.testTag("pro-mask-position-apply")
            ) { Text("Apply position") }
        },
        dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } }
    )
}
