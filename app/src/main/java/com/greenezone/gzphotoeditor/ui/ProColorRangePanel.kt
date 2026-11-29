package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.ProColorRangeMask
import com.greenezone.gzphotoeditor.editor.ProColorRangeOperation
import com.greenezone.gzphotoeditor.editor.ProColorRangeSettings
import com.greenezone.gzphotoeditor.editor.ProSampledSelectionMetric
import com.greenezone.gzphotoeditor.editor.ProSampledSelectionMode
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProColorRangePanel(
    layerName: String,
    settings: ProColorRangeSettings,
    operation: ProColorRangeOperation,
    sampleCount: Int,
    selectedPixels: Int?,
    sourceReady: Boolean,
    busy: Boolean,
    overlay: Boolean,
    message: String?,
    canApply: Boolean,
    onSettings: (ProColorRangeSettings) -> Unit,
    onOperation: (ProColorRangeOperation) -> Unit,
    onOverlay: (Boolean) -> Unit,
    onRemoveLast: () -> Unit,
    onApply: () -> Unit,
    onSavedRanges: () -> Unit,
    onClose: () -> Unit
) {
    val canEdit = sourceReady && !busy
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("pro-color-range-panel")) {
        Text("Color range · $layerName", color = EditorWhite, fontSize = 15.sp)
        FlowRow(Modifier.fillMaxWidth()) {
            TextButton(onClick = onClose, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)
                .testTag("pro-color-range-close")) { Text("Back to selection") }
            TextButton(onClick = onApply, enabled = canEdit && canApply,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-color-range-apply")) {
                Text("Apply color range mask")
            }
        }
        TextButton(onClick = onSavedRanges, enabled = canEdit,
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-color-range-saved-ranges")) {
            Text("Saved Color ranges")
        }
        Text(message ?: when {
            busy -> "Verifying the original photo…"
            !sourceReady -> "Reading the original photo…"
            sampleCount == 0 -> "Tap the photo to sample an area."
            selectedPixels == null -> "Finding matching pixels…"
            else -> "$selectedPixels pixels selected · $sampleCount/${ProColorRangeMask.MAX_PICKS} samples"
        }, color = EditorMuted, fontSize = 13.sp, modifier = Modifier.testTag("pro-color-range-status"))
        FlowRow(Modifier.fillMaxWidth()) {
            DockChip("Add samples", operation == ProColorRangeOperation.ADD, enabled = canEdit) {
                onOperation(ProColorRangeOperation.ADD)
            }
            DockChip("Subtract samples", operation == ProColorRangeOperation.SUBTRACT,
                enabled = canEdit && sampleCount > 0) {
                onOperation(ProColorRangeOperation.SUBTRACT)
            }
            DockChip("Intersect samples", operation == ProColorRangeOperation.INTERSECT,
                enabled = canEdit && sampleCount > 0) {
                onOperation(ProColorRangeOperation.INTERSECT)
            }
            TextButton(onClick = onRemoveLast, enabled = canEdit && sampleCount > 0,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-color-range-remove-sample")) {
                Text("Remove last sample")
            }
        }
        FlowRow(Modifier.fillMaxWidth()) {
            DockChip("Color", settings.metric == ProSampledSelectionMetric.COLOR, enabled = canEdit) {
                onSettings(settings.copy(metric = ProSampledSelectionMetric.COLOR))
            }
            DockChip("Luminance", settings.metric == ProSampledSelectionMetric.LUMINANCE, enabled = canEdit) {
                onSettings(settings.copy(metric = ProSampledSelectionMetric.LUMINANCE))
            }
            DockChip("All matching", settings.mode == ProSampledSelectionMode.GLOBAL, enabled = canEdit) {
                onSettings(settings.copy(mode = ProSampledSelectionMode.GLOBAL))
            }
            DockChip("Connected", settings.mode == ProSampledSelectionMode.CONTIGUOUS, enabled = canEdit) {
                onSettings(settings.copy(mode = ProSampledSelectionMode.CONTIGUOUS))
            }
        }
        Text("Tolerance · ${settings.tolerance}%", color = EditorWhite, fontSize = 13.sp)
        Slider(settings.tolerance.toFloat(), onValueChange = {
            onSettings(settings.copy(tolerance = it.roundToInt()))
        }, valueRange = 0f..100f, enabled = canEdit, modifier = Modifier.fillMaxWidth()
            .heightIn(min = 48.dp).testTag("pro-color-range-tolerance")
            .semantics { contentDescription = "Color range tolerance" })
        FlowRow(Modifier.fillMaxWidth()) {
            DockChip("Invert visible selection", settings.inverted, enabled = canEdit && sampleCount > 0) {
                onSettings(settings.copy(inverted = !settings.inverted))
            }
            DockChip("Overlay", overlay, enabled = canEdit) { onOverlay(true) }
            DockChip("Result", !overlay, enabled = canEdit && selectedPixels != null) { onOverlay(false) }
        }
        if (settings.inverted) {
            Text("Transparent pixels stay outside the selection.", color = EditorMuted, fontSize = 12.sp)
        }
    }
}
