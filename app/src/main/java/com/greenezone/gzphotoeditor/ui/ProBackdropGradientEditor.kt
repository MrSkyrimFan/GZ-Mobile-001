package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.ProBackdropGradient
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
internal fun ProBackdropGradientEditor(
    original: ProBackdropGradient?,
    enabled: Boolean,
    onApply: (ProBackdropGradient) -> Unit,
    onCancel: (() -> Unit)? = null,
    initial: ProBackdropGradient = original ?: ProBackdropGradient()
) {
    var draft by remember(original, initial) { mutableStateOf(initial) }
    var start by remember(original, initial) { mutableStateOf(true) }
    var showColors by remember(original, initial) { mutableStateOf(false) }
    val stop = if (start) draft.startArgb else draft.endArgb
    fun updateStop(color: Int) {
        draft = if (start) draft.copy(startArgb = color) else draft.copy(endArgb = color)
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
        GradientSwatch(draft)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = start, enabled = enabled, onClick = {
                start = true
                showColors = false
            },
                label = { Text("Start stop") }, modifier = Modifier.heightIn(min = 48.dp).testTag("pro-gradient-start"))
            FilterChip(selected = !start, enabled = enabled, onClick = {
                start = false
                showColors = false
            },
                label = { Text("End stop") }, modifier = Modifier.heightIn(min = 48.dp).testTag("pro-gradient-end"))
        }
        TextButton(enabled = enabled, onClick = { showColors = !showColors },
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-gradient-color")) {
            Text(if (start) "Start color…" else "End color…")
        }
        if (showColors && enabled) {
            Box(Modifier.testTag("pro-gradient-palette")) {
                ProColorPalette(stop or -0x1000000) { rgb ->
                    updateStop((stop and -0x1000000) or (rgb and 0x00ffffff))
                    showColors = false
                }
            }
        }
        val alpha = stop ushr 24
        Text((if (start) "Start opacity · " else "End opacity · ") + (alpha * 100f / 255).roundToInt() + "%")
        Slider(value = alpha.toFloat(), enabled = enabled, valueRange = 0f..255f,
            onValueChange = { updateStop((stop and 0x00ffffff) or (it.roundToInt() shl 24)) },
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-gradient-opacity").semantics {
                contentDescription = if (start) "Start stop opacity" else "End stop opacity"
            })
        Text("Direction · " + draft.angleDegrees + "°")
        Slider(value = draft.angleDegrees.toFloat(), enabled = enabled, valueRange = 0f..359f,
            onValueChange = { draft = draft.copy(angleDegrees = it.roundToInt()) },
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-gradient-angle").semantics {
                contentDescription = "Gradient angle in degrees"
            })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(enabled = enabled, onClick = { draft = draft.copy(angleDegrees = 0) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-gradient-horizontal")) { Text("Horizontal") }
            TextButton(enabled = enabled, onClick = { draft = draft.copy(angleDegrees = 90) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-gradient-vertical")) { Text("Vertical") }
        }
        Button(enabled = enabled && draft != original, onClick = { onApply(draft) },
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-gradient-apply")) { Text("Apply gradient") }
        if (onCancel != null) {
            TextButton(enabled = enabled, onClick = onCancel,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-gradient-cancel")) { Text("Cancel gradient") }
        }
    }
}

@Composable
private fun GradientSwatch(gradient: ProBackdropGradient) {
    val colors = remember(gradient) { List(33) { Color(gradient.sample(it, 32)) } }
    Canvas(Modifier.fillMaxWidth().heightIn(min = 32.dp).testTag("pro-gradient-preview")) {
        val cells = 12
        val cell = Size(size.width / cells, size.height / 2f)
        repeat(2) { row ->
            repeat(cells) { column ->
                drawRect(if ((row + column) % 2 == 0) Color(0xffd9dae0) else Color(0xff888a94),
                    topLeft = Offset(column * cell.width, row * cell.height), size = cell)
            }
        }
        val radians = Math.toRadians(gradient.angleDegrees.toDouble())
        val x = cos(radians).toFloat()
        val y = sin(radians).toFloat()
        val extent = (abs(x) * size.width + abs(y) * size.height) / 2f
        val distance = Offset(x * extent, y * extent)
        drawRect(Brush.linearGradient(colors, start = center - distance, end = center + distance))
    }
}
