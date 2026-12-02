package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.ProCubicPath
import com.greenezone.gzphotoeditor.editor.ProCubicPathRaster
import com.greenezone.gzphotoeditor.editor.ProProjectiveMap
import com.greenezone.gzphotoeditor.editor.ProVectorCap
import com.greenezone.gzphotoeditor.editor.ProVectorDash
import com.greenezone.gzphotoeditor.editor.ProVectorJoin
import com.greenezone.gzphotoeditor.editor.ProVectorStroke
import java.util.Locale

@Composable
internal fun ProCubicStrokePanel(
    path: ProCubicPath,
    enabled: Boolean,
    onApply: (ProVectorStroke?) -> Unit,
    onCancel: () -> Unit
) {
    val original = path.style.stroke
    var strokeOn by remember(path) { mutableStateOf(original != null) }
    var draft by remember(path) {
        mutableStateOf(original ?: ProVectorStroke(FIRST_CUBIC_STROKE,
            (minOf(path.referenceSize.width, path.referenceSize.height) * .04).coerceIn(.125, 256.0)))
    }
    var showColors by remember(path) { mutableStateOf(false) }
    var dashed by remember(path) { mutableStateOf(original?.dash != null) }
    val pending = if (strokeOn) draft.copy(dash = draft.dash.takeIf { dashed }) else null
    val preview = remember(path, pending) {
        path.withStyle(path.style.copy(stroke = pending))?.takeIf {
            !it.hasBooleanDash || ProCubicPathRaster.canBuildOutline(it)
        }
    }
    Column(Modifier.fillMaxWidth().testTag("pro-cubic-stroke-panel").padding(horizontal = 12.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (preview != null) StrokeGeometryPreview(preview)
        else Text("Use a longer dash or gap for this path.", color = EditorMuted)

        FilterChip(selected = strokeOn, enabled = enabled, onClick = {
            strokeOn = !strokeOn
            showColors = false
        }, label = { Text("Stroke") }, modifier = Modifier.heightIn(min = 48.dp).testTag("pro-cubic-stroke-enable"))
        if (strokeOn) {
            StrokeSlider("Stroke width", "width", draft.widthPx, .125f..256f, enabled) {
                draft = draft.copy(widthPx = it)
            }
            TextButton(enabled = enabled, onClick = { showColors = !showColors },
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-cubic-stroke-color")) { Text("Stroke color…") }
            if (showColors && enabled) {
                Box(Modifier.testTag("pro-cubic-stroke-palette")) {
                    ProColorPalette(draft.argb or -0x1000000) { rgb ->
                        draft = draft.copy(argb = (draft.argb and -0x1000000) or (rgb and 0x00ffffff))
                        showColors = false
                    }
                }
            }
            Text("End cap", color = EditorWhite)
            StrokeChoices(
                ProVectorCap.entries, draft.cap, "cap", enabled,
                label = { if (it == ProVectorCap.BUTT) "Flat" else styleLabel(it.name) },
                onChange = { draft = draft.copy(cap = it) }
            )
            Text("Corner join", color = EditorWhite)
            StrokeChoices(ProVectorJoin.entries, draft.join, "join", enabled,
                label = { styleLabel(it.name) }, onChange = { draft = draft.copy(join = it) })
            if (draft.join == ProVectorJoin.MITER) {
                StrokeSlider("Miter limit", "miter-limit", draft.miterLimit, 1f..8f, enabled, inPixels = false) {
                    draft = draft.copy(miterLimit = it)
                }
            }
            val dash = draft.dash
            FilterChip(selected = dashed, enabled = enabled, onClick = {
                if (!dashed && draft.dash == null) {
                    draft = draft.copy(dash = ProVectorDash(listOf((draft.widthPx * 3).coerceIn(6.0, 512.0),
                        (draft.widthPx * 2).coerceIn(4.0, 512.0))))
                }
                dashed = !dashed
            }, label = { Text("Dash pattern") }, modifier = Modifier.heightIn(min = 48.dp).testTag("pro-cubic-stroke-dashed"))
            if (dashed && dash != null) {
                fun updateIntervals(intervals: List<Double>) {
                    draft = draft.copy(dash = ProVectorDash(intervals, dash.phasePx % intervals.sum()))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(enabled = enabled && dash.intervalsPx.size < 8,
                        onClick = { updateIntervals(dash.intervalsPx + dash.intervalsPx.takeLast(2)) },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("pro-cubic-stroke-add-dash-pair")
                    ) { Text("Add dash and gap") }
                    TextButton(enabled = enabled && dash.intervalsPx.size > 2,
                        onClick = { updateIntervals(dash.intervalsPx.dropLast(2)) },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("pro-cubic-stroke-remove-dash-pair")
                    ) { Text("Remove last pair") }
                }
                for ((index, length) in dash.intervalsPx.withIndex()) {
                    val kind = if (index % 2 == 0) "Dash" else "Gap"
                    val number = index / 2 + 1
                    StrokeSlider("$kind $number", "${kind.lowercase()}-$number", length, .25f..512f, enabled) { next ->
                        updateIntervals(dash.intervalsPx.toMutableList().also { it[index] = next })
                    }
                }
                StrokeSlider("Dash phase", "phase", dash.phasePx, 0f..Math.nextDown(dash.period.toFloat()), enabled) {
                    draft = draft.copy(dash = ProVectorDash(dash.intervalsPx, it.coerceAtMost(Math.nextDown(dash.period))))
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = enabled && preview != null && pending != original, onClick = { onApply(pending) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-cubic-stroke-apply")) { Text("Apply stroke") }
            TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp)
                .testTag("pro-cubic-stroke-cancel")) { Text("Cancel") }
        }
    }
}

@Composable
private fun <T : Enum<T>> StrokeChoices(
    entries: List<T>, current: T, group: String, enabled: Boolean,
    label: (T) -> String, onChange: (T) -> Unit
) {
    Row(Modifier.fillMaxWidth().testTag("pro-cubic-stroke-$group-choices")
        .horizontalScroll(rememberScrollState()).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (value in entries) {
            FilterChip(selected = value == current, enabled = enabled, onClick = { onChange(value) },
                label = { Text(label(value)) }, modifier = Modifier.heightIn(min = 48.dp)
                    .testTag("pro-cubic-stroke-$group-${value.name.lowercase()}"))
        }
    }
}

@Composable
private fun StrokeSlider(
    name: String, tag: String, value: Double, range: ClosedFloatingPointRange<Float>,
    enabled: Boolean, inPixels: Boolean = true, onChange: (Double) -> Unit
) {
    val number = String.format(Locale.getDefault(), "%.2f", value)
    Text("$name · $number" + if (inPixels) " px" else "", color = EditorWhite)
    Slider(value = value.toFloat().coerceIn(range), valueRange = range, enabled = enabled,
        onValueChange = { onChange(it.toDouble()) },
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("pro-cubic-stroke-$tag")
            .semantics { contentDescription = name })
}

@Composable
private fun StrokeGeometryPreview(path: ProCubicPath) {
    Canvas(Modifier.fillMaxWidth().height(88.dp).background(EditorSurface).testTag("pro-cubic-stroke-preview")) {
        val pad = 8.dp.toPx()
        val roomWidth = (size.width - 2 * pad).toDouble()
        val roomHeight = (size.height - 2 * pad).toDouble()
        if (roomWidth <= 0.0 || roomHeight <= 0.0) return@Canvas
        val scale = minOf(roomWidth / path.referenceSize.width, roomHeight / path.referenceSize.height)
        val width = path.referenceSize.width * scale
        val height = path.referenceSize.height * scale
        val projection = ProProjectiveMap.affine(width, 0.0, (size.width - width) / 2, 0.0, height,
            (size.height - height) / 2) ?: return@Canvas
        drawIntoCanvas { canvas -> ProCubicPathRaster.draw(canvas.nativeCanvas, path, projection) }
    }
}

private fun styleLabel(name: String): String = name.lowercase().replaceFirstChar(Char::uppercaseChar)
