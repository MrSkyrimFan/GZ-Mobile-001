package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProRectangleBoolean
import com.greenezone.gzphotoeditor.editor.ProRectangleBooleanOperation
import com.greenezone.gzphotoeditor.editor.ProRectangleBooleanPlan

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProRectangleBooleanPanel(
    document: ProDocument,
    ids: Set<String>,
    enabled: Boolean,
    onApply: (ProRectangleBooleanPlan, ProRectangleBooleanOperation) -> Boolean
) {
    var opened by remember { mutableStateOf(false) }
    var reviewed by remember { mutableStateOf<ProRectangleBooleanPlan?>(null) }
    var chosen by remember { mutableStateOf<ProRectangleBooleanOperation?>(null) }
    var refused by remember { mutableStateOf(false) }
    if (!opened) {
        TextButton(
            onClick = {
                reviewed = ProRectangleBoolean.prepare(document, ids)
                chosen = null
                refused = false
                opened = true
            },
            enabled = enabled,
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-rectangle-boolean-open")
        ) { Text("Shape Boolean") }
        return
    }

    val plan = reviewed
    val operation = chosen
    val canApply = plan != null && operation != null && ProRectangleBoolean.yieldsArea(plan, operation)
    if (plan == null) {
        Text("Select two adjacent top-level rectangles with opaque solid fills. Both must fit on the canvas and be unlocked, unrotated and unclipped.")
    } else {
        Text("Bottom · ${plan.lower.name}")
        Text("Top · ${plan.upper.name}")
        Text("The editable result keeps the bottom layer and its color. The top layer is removed. Undo restores both.")
        FlowRow {
            ProRectangleBooleanOperation.entries.forEach { option ->
                FilterChip(
                    selected = operation == option,
                    onClick = {
                        if (opened && reviewed === plan) {
                            chosen = option
                            refused = false
                        }
                    },
                    enabled = enabled,
                    label = { Text(option.label) },
                    modifier = Modifier.heightIn(min = 48.dp)
                        .testTag("pro-rectangle-boolean-${option.name.lowercase()}")
                )
            }
        }
        if (operation != null && !canApply) Text("This operation leaves no filled area.")
        if (refused) Text("Could not apply this result. The layers are unchanged.")
    }
    FlowRow {
        TextButton(
            onClick = {
                if (opened && reviewed === plan) {
                    opened = false
                    reviewed = null
                }
            },
            enabled = enabled,
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-rectangle-boolean-cancel")
        ) { Text("Cancel Boolean") }
        if (plan != null) {
            TextButton(
                onClick = {
                    if (operation != null && opened && reviewed === plan && chosen == operation) {
                        if (onApply(plan, operation)) {
                            opened = false
                            reviewed = null
                        } else refused = true
                    }
                },
                enabled = enabled && canApply,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-rectangle-boolean-apply")
            ) { Text("Apply Boolean") }
        }
    }
}
