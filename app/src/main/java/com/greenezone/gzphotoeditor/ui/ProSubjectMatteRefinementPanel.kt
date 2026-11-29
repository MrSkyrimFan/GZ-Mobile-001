package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.ProSubjectMatteOperation
import com.greenezone.gzphotoeditor.editor.ProSubjectMatteRefinement
import kotlin.math.roundToInt

internal sealed interface ProSubjectMatteRefinementChange {
    data class Operation(val value: ProSubjectMatteOperation) : ProSubjectMatteRefinementChange
    data class Radius(val operation: ProSubjectMatteOperation, val value: Int) : ProSubjectMatteRefinementChange
    data object Clear : ProSubjectMatteRefinementChange
}

@Composable
internal fun ProOpenSubjectMatteRefinement(enabled: Boolean, onOpen: () -> Unit) {
    TextButton(onClick = onOpen, enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp).testTag("pro-subject-matte-refine-open")) {
        Text("Refine matte")
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProSubjectMatteRefinementPanel(
    layerName: String,
    refinement: ProSubjectMatteRefinement?,
    after: Boolean,
    ready: Boolean,
    changed: Boolean,
    enabled: Boolean,
    onRefinement: (ProSubjectMatteRefinementChange) -> Unit,
    onPreview: (Boolean) -> Unit,
    onApply: () -> Unit,
    onCancel: () -> Unit
) {
    Text("Refine matte · $layerName")
    FlowRow {
        ProSubjectMatteOperation.entries.forEach { operation ->
            FilterChip(
                selected = refinement?.operation == operation,
                onClick = {
                    onRefinement(ProSubjectMatteRefinementChange.Operation(operation))
                },
                enabled = enabled,
                label = { Text(operation.label) },
                modifier = Modifier.heightIn(min = 48.dp)
                    .testTag("pro-subject-matte-refine-${operation.name.lowercase()}")
            )
        }
    }
    if (refinement != null) {
        val maxRadius = ProSubjectMatteRefinement.MAX_RADIUS
        Text("Radius · ${refinement.radiusPx} source px")
        Slider(
            value = refinement.radiusPx.toFloat(),
            onValueChange = {
                onRefinement(ProSubjectMatteRefinementChange.Radius(refinement.operation, it.roundToInt()))
            },
            valueRange = 1f..maxRadius.toFloat(),
            steps = maxRadius - 2,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("pro-subject-matte-refine-radius")
        )
    }
    FlowRow {
        FilterChip(selected = !after, onClick = { onPreview(false) }, enabled = enabled,
            label = { Text("Before") },
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-subject-matte-refine-before"))
        FilterChip(selected = after, onClick = { onPreview(true) }, enabled = enabled,
            label = { Text("After") },
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-subject-matte-refine-after"))
        TextButton(onClick = { onRefinement(ProSubjectMatteRefinementChange.Clear) },
            enabled = enabled && refinement != null,
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-subject-matte-refine-clear")) {
            Text("Clear refinement")
        }
    }
    if (!ready) Text("Updating matte preview…", modifier = Modifier.testTag("pro-subject-matte-refine-rendering"))
    FlowRow {
        TextButton(onClick = onCancel, enabled = enabled,
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-subject-matte-refine-cancel")) {
            Text("Cancel")
        }
        TextButton(onClick = onApply, enabled = enabled && changed && after && ready,
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-subject-matte-refine-apply")) {
            Text("Apply refinement")
        }
    }
}
