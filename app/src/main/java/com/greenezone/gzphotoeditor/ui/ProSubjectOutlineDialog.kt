package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.ProSubjectOutlineGuide
import com.greenezone.gzphotoeditor.editor.ProSubjectOutlineResult

@Composable
internal fun ProSubjectOutlineDialog(
    targetName: String,
    guides: List<ProSubjectOutlineGuide>,
    selectedId: String?,
    hideGuide: Boolean,
    replacing: Boolean,
    result: ProSubjectOutlineResult?,
    onSelect: (String) -> Unit,
    onHideGuide: (Boolean) -> Unit,
    onApply: () -> Unit,
    onDismiss: () -> Unit
) {
    val guide = guides.firstOrNull { it.id == selectedId }
    AlertDialog(
        modifier = Modifier.testTag("pro-subject-outline-dialog"),
        onDismissRequest = onDismiss,
        title = { Text("Trace subject with a path") },
        text = {
            Column(
                Modifier.heightIn(max = 348.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Keep the area of $targetName inside the chosen closed outline.")
                if (guides.isEmpty()) Text("Create a vector path with one closed contour in Shapes.")
                else Column(Modifier.selectableGroup()) {
                    for (candidate in guides) {
                        Row(
                            Modifier.heightIn(min = 48.dp)
                                .selectable(candidate.id == selectedId, role = Role.RadioButton,
                                    onClick = { onSelect(candidate.id) })
                                .testTag("pro-subject-outline-guide-${candidate.id}"),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(candidate.name, modifier = Modifier.padding(horizontal = 8.dp))
                        }
                    }
                }
                if (guide != null) {
                    if (guide.visible) Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(hideGuide, onCheckedChange = onHideGuide,
                            modifier = Modifier.testTag("pro-subject-outline-hide"))
                        Text("Hide vector guide on Apply")
                    }
                    if (replacing) Text("Applying this outline replaces the current linked selection mask.")
                    when (result) {
                        is ProSubjectOutlineResult.Declined -> Text(result.message)
                        is ProSubjectOutlineResult.Ready -> {
                            if (result.changed) Text("To update the mask, show the guide in Layers, edit it in Shapes, then apply it again.")
                            else Text("This outline is already applied.")
                        }
                        null -> Text("Checking the vector outline…")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onApply, enabled = (result as? ProSubjectOutlineResult.Ready)?.changed == true,
                modifier = Modifier.testTag("pro-subject-outline-apply")) { Text("Apply outline") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
