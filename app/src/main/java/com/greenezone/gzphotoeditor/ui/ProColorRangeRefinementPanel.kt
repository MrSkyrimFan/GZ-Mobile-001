package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.ProColorRangeRefinement
import com.greenezone.gzphotoeditor.editor.ProColorRangeRefinementOperation
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProColorRangeRefinementPanel(
    layerName: String,
    spec: ProColorRangeRefinement?,
    after: Boolean,
    ready: Boolean,
    verifying: Boolean,
    enabled: Boolean,
    message: String?,
    onSpec: (ProColorRangeRefinement?) -> Unit,
    onCompare: (Boolean) -> Unit,
    onApply: () -> Unit,
    onCancel: () -> Unit,
    title: String = "Refine Color range",
    canClear: Boolean = true
) {
    val canEdit = enabled && !verifying
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("pro-color-range-refinement-panel"),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, color = EditorWhite, fontSize = 16.sp)
        Text(layerName, color = EditorMuted, fontSize = 13.sp)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = onCancel,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-color-range-refine-cancel")) {
                Text("Cancel")
            }
            TextButton(onClick = onApply, enabled = canEdit && ready && after,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-color-range-refine-apply")) {
                Text("Apply refinement")
            }
        }
        for (notice in listOfNotNull(message, if (verifying) "Checking the original photo…" else null)) {
            Text(notice, color = EditorMuted, fontSize = 13.sp)
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (operation in ProColorRangeRefinementOperation.entries) {
                TextButton(onClick = { onSpec(ProColorRangeRefinement(operation, spec?.radiusPx ?: 1)) },
                    enabled = canEdit, modifier = Modifier.heightIn(min = 48.dp)
                        .testTag("pro-color-range-refine-${operation.name.lowercase()}")
                        .semantics { selected = operation == spec?.operation }) { Text(operation.label) }
            }
        }
        if (spec != null) {
            Text("Radius · ${spec.radiusPx} original px", color = EditorWhite, fontSize = 13.sp)
            Slider(spec.radiusPx.toFloat(), { onSpec(spec.copy(radiusPx = it.roundToInt())) },
                valueRange = 1f..ProColorRangeRefinement.MAX_RADIUS.toFloat(),
                steps = ProColorRangeRefinement.MAX_RADIUS - 2, enabled = canEdit,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .testTag("pro-color-range-refine-radius")
                    .semantics { contentDescription = "Refinement radius in original pixels" })
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { onCompare(false) }, enabled = canEdit,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-color-range-refine-before")
                    .semantics { selected = !after }) { Text("Before") }
            TextButton(onClick = { onCompare(true) }, enabled = canEdit,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-color-range-refine-after")
                    .semantics { selected = after }) { Text("After") }
            if (canClear) {
                TextButton(onClick = { onSpec(null) }, enabled = canEdit && spec != null,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pro-color-range-refine-clear")) {
                    Text("Clear refinement")
                }
            }
        }
    }
}
