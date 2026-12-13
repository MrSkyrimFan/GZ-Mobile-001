package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.onClick as onAccessibilityClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.ShapeOverlay
import java.math.BigDecimal

private val placementDecimal = Regex("[+-]?(?:[0-9]+(?:[.,][0-9]*)?|[.,][0-9]+)")
private const val MaxPlacementEntry = 64

internal data class CreativePlacement(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val rotation: Float
)

private enum class PlacementField(
    val title: String,
    val tag: String,
    val read: (CreativePlacement) -> Float
) {
    CENTER_X("Horizontal center (%)", "x", CreativePlacement::x),
    CENTER_Y("Vertical center (%)", "y", CreativePlacement::y),
    WIDTH("Width (%)", "width", CreativePlacement::width),
    HEIGHT("Height (%)", "height", CreativePlacement::height),
    ROTATION("Rotation (°)", "rotation", CreativePlacement::rotation);

    private val percent get() = this != ROTATION
    private val high get() = if (percent) 100.toBigDecimal() else 180.toBigDecimal()

    private fun low(minWidth: BigDecimal, minHeight: BigDecimal) = when (this) {
        WIDTH -> minWidth
        HEIGHT -> minHeight
        ROTATION -> (-180).toBigDecimal()
        else -> BigDecimal.ZERO
    }

    fun format(placement: CreativePlacement): String {
        val number = BigDecimal(read(placement).toString())
        return (if (percent) number.movePointRight(2) else number).stripTrailingZeros().toPlainString()
    }

    fun parse(
        input: String,
        original: CreativePlacement,
        initial: String,
        minWidth: BigDecimal,
        minHeight: BigDecimal
    ): Float? {
        val typed = input.trim()
        if (typed.length > MaxPlacementEntry || !placementDecimal.matches(typed)) return null
        val number = typed.replace(',', '.').toBigDecimalOrNull() ?: return null
        if (number < low(minWidth, minHeight) || number > high) return null
        if (typed == initial) return read(original)
        return (if (percent) number.movePointLeft(2) else number).toFloat()
    }

    fun range(minWidth: BigDecimal, minHeight: BigDecimal): String =
        "${low(minWidth, minHeight).toPlainString()} to ${high.toPlainString()}"
}

@Composable
internal fun RegularShapePlacementDialog(
    shape: ShapeOverlay,
    onDismiss: () -> Unit,
    onApply: (ShapeOverlay) -> Unit
) {
    RegularCreativePlacementDialog(
        frame = CreativePlacement(shape.x, shape.y, shape.width, shape.height, shape.rotation),
        minimumWidthPercent = "1.8",
        minimumHeightPercent = "1.8",
        title = "Precise shape placement",
        tag = "regular-shape-placement",
        onDismiss = onDismiss,
        onApply = { next ->
            onApply(shape.copy(x = next.x, y = next.y, width = next.width,
                height = next.height, rotation = next.rotation))
        }
    )
}

@Composable
internal fun RegularCreativePlacementDialog(
    frame: CreativePlacement,
    minimumWidthPercent: String,
    minimumHeightPercent: String,
    title: String,
    tag: String,
    onDismiss: () -> Unit,
    onApply: (CreativePlacement) -> Unit
) {
    val fields = PlacementField.entries
    val minWidth = remember(minimumWidthPercent) { BigDecimal(minimumWidthPercent) }
    val minHeight = remember(minimumHeightPercent) { BigDecimal(minimumHeightPercent) }
    val initial = remember(frame) { fields.map { it.format(frame) } }
    val inputs = remember(frame) { mutableStateListOf<String>().apply { addAll(initial) } }
    fun currentValues() = fields.mapIndexed { index, field ->
        field.parse(inputs[index], frame, initial[index], minWidth, minHeight)
    }
    fun placed(values: List<Float?>): CreativePlacement? {
        return CreativePlacement(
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
        title = { Text(title) },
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
                        modifier = Modifier.fillMaxWidth().testTag(tag + "-" + field.tag),
                        label = { Text(field.title) },
                        isError = !valid,
                        supportingText = if (valid) null else { { Text("Enter ${field.range(minWidth, minHeight)}.") } },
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
                    if (latest != null && latest != frame) onApply(latest)
                },
                enabled = proposed != null && proposed != frame,
                modifier = Modifier.testTag(tag + "-apply")
            ) { Text("Apply") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag(tag + "-cancel")) {
                Text("Cancel")
            }
        }
    )
}

@Composable
internal fun RegularInkTransformDialog(
    canSendBackward: Boolean,
    canBringForward: Boolean,
    onDismiss: () -> Unit,
    onApply: (Double, Double, Int, Boolean, Boolean) -> String?
) {
    var size by remember { mutableStateOf("100") }
    var degrees by remember { mutableStateOf("0") }
    var orderOffset by remember { mutableStateOf(0) }
    var mirrorHorizontally by remember { mutableStateOf(false) }
    var mirrorVertically by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun selectOrder(offset: Int) {
        orderOffset = if (orderOffset == offset) 0 else offset
        error = null
    }

    fun applyChanges() {
        val scale = size.trim().replace(',', '.').toDoubleOrNull()
        val angle = degrees.trim().replace(',', '.').toDoubleOrNull()
        error = when {
            scale == null || scale !in 1.0..400.0 -> "Enter a size from 1% to 400%."
            angle == null || angle !in -180.0..180.0 -> "Enter a rotation from −180° to 180°."
            else -> onApply(scale, angle, orderOffset, mirrorHorizontally, mirrorVertically)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Transform stroke") },
        text = {
            Column(Modifier.heightIn(max = 350.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = size,
                    onValueChange = {
                        if (it.length <= MaxPlacementEntry) {
                            size = it
                            error = null
                        }
                    },
                    label = { Text("Size (%)") },
                    modifier = Modifier.fillMaxWidth().testTag("regular-ink-size"),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true
                )
                OutlinedTextField(
                    value = degrees,
                    onValueChange = {
                        if (it.length <= MaxPlacementEntry) {
                            degrees = it
                            error = null
                        }
                    },
                    label = { Text("Rotation (°)") },
                    modifier = Modifier.fillMaxWidth().testTag("regular-ink-rotation"),
                    singleLine = true
                )
                Row(Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DockChip("Mirror left–right", mirrorHorizontally) {
                        mirrorHorizontally = !mirrorHorizontally
                        error = null
                    }
                    DockChip("Mirror up–down", mirrorVertically) {
                        mirrorVertically = !mirrorVertically
                        error = null
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DockChip("Send backward", orderOffset == -1, canSendBackward) { selectOrder(-1) }
                    DockChip("Bring forward", orderOffset == 1, canBringForward) { selectOrder(1) }
                }
                error?.let { Text(it) }
            }
        },
        confirmButton = {
            TextButton(onClick = ::applyChanges, modifier = Modifier.semantics {
                onAccessibilityClick { applyChanges(); true }
            }) { Text("Apply") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
