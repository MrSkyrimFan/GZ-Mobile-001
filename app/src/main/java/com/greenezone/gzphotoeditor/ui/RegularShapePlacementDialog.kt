package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.ShapeOverlay
import java.math.BigDecimal

private val shapePlacementDecimal = Regex("[+-]?(?:[0-9]+(?:[.,][0-9]*)?|[.,][0-9]+)")
private const val MaxPlacementEntry = 64

private enum class PlacementField(
    val title: String,
    val tag: String,
    minimum: String,
    maximum: String,
    val read: (ShapeOverlay) -> Float
) {
    CENTER_X("Horizontal center (%)", "x", "0", "100", ShapeOverlay::x),
    CENTER_Y("Vertical center (%)", "y", "0", "100", ShapeOverlay::y),
    WIDTH("Width (%)", "width", "1.8", "100", ShapeOverlay::width),
    HEIGHT("Height (%)", "height", "1.8", "100", ShapeOverlay::height),
    ROTATION("Rotation (°)", "rotation", "-180", "180", ShapeOverlay::rotation);

    private val low = BigDecimal(minimum)
    private val high = BigDecimal(maximum)
    private val percent get() = this != ROTATION

    fun format(shape: ShapeOverlay): String {
        val number = BigDecimal(read(shape).toString())
        return (if (percent) number.movePointRight(2) else number).stripTrailingZeros().toPlainString()
    }

    fun parse(input: String, original: ShapeOverlay, initial: String): Float? {
        val typed = input.trim()
        if (typed.length > MaxPlacementEntry || !shapePlacementDecimal.matches(typed)) return null
        val number = typed.replace(',', '.').toBigDecimalOrNull() ?: return null
        if (number < low || number > high) return null
        if (typed == initial) return read(original)
        return (if (percent) number.movePointLeft(2) else number).toFloat()
    }

    fun range(): String = "${low.toPlainString()} to ${high.toPlainString()}"
}

@Composable
internal fun RegularShapePlacementDialog(
    shape: ShapeOverlay,
    onDismiss: () -> Unit,
    onApply: (ShapeOverlay) -> Unit
) {
    val fields = PlacementField.entries
    val initial = remember(shape) { fields.map { it.format(shape) } }
    val inputs = remember(shape) { mutableStateListOf<String>().apply { addAll(initial) } }
    fun currentValues() = fields.mapIndexed { index, field -> field.parse(inputs[index], shape, initial[index]) }
    fun placed(values: List<Float?>): ShapeOverlay? {
        return shape.copy(
            x = values[0] ?: return null,
            y = values[1] ?: return null,
            width = values[2] ?: return null,
            height = values[3] ?: return null,
            rotation = values[4] ?: return null
        )
    }
    val values = currentValues()
    val proposed = placed(values)
    val focus = LocalFocusManager.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Precise shape placement") },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 350.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Percentages use the photo frame. Positive angles turn clockwise.")
                fields.forEachIndexed { index, field ->
                    val rotation = field == PlacementField.ROTATION
                    val valid = values[index] != null
                    OutlinedTextField(
                        value = inputs[index],
                        onValueChange = { if (it.length <= MaxPlacementEntry) inputs[index] = it },
                        modifier = Modifier.fillMaxWidth().testTag("regular-shape-placement-" + field.tag),
                        label = { Text(field.title) },
                        isError = !valid,
                        supportingText = if (valid) null else { { Text("Enter ${field.range()}.") } },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = if (rotation) KeyboardType.Text else KeyboardType.Decimal,
                            imeAction = if (rotation) ImeAction.Done else ImeAction.Next
                        ),
                        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() })
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val latest = placed(currentValues())
                    if (latest != null && latest != shape) onApply(latest)
                },
                enabled = proposed != null && proposed != shape,
                modifier = Modifier.testTag("regular-shape-placement-apply")
            ) { Text("Apply") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("regular-shape-placement-cancel")) {
                Text("Cancel")
            }
        }
    )
}
