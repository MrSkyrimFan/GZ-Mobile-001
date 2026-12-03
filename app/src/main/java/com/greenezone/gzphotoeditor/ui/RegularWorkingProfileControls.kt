package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.RegularProfileEdits
import com.greenezone.gzphotoeditor.editor.RegularWorkingProfile

@Composable
internal fun RegularWorkingProfileControls(
    input: RegularWorkingProfile,
    edits: RegularProfileEdits,
    enabled: Boolean,
    assignedSourceProfile: RegularWorkingProfile? = null,
    onChange: (RegularProfileEdits) -> Unit
) {
    var assigning by remember { mutableStateOf(true) }
    val interpreted = edits.interpretation(input)
    val workingLabel = if (edits.isNeutral) "Automatic" else edits.working(input).label
    val sourceLabel = assignedSourceProfile?.let { "Untagged · Assigned " + it.label } ?: input.label
    Text(
        "Source · " + sourceLabel + "   Interpreted · " + interpreted.label + "   Working · " + workingLabel,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(horizontal = 14.dp).testTag("regular-working-profile-state")
    )
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        DockChip("Assign source", assigning, enabled = enabled) { assigning = true }
        DockChip("Convert working", !assigning, enabled = enabled) { assigning = false }
    }
    Text(
        if (assigning) "Assign keeps the source channel values and changes how they are interpreted."
        else if (edits.assignedSource == null)
            "Automatic uses the preview or export space. Choose a fixed profile to develop in one color space."
        else "Match interpretation follows the assigned source. Choose a profile to develop in a fixed color space.",
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(horizontal = 14.dp)
    )
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 9.dp)
            .testTag("regular-working-profile-targets"),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        val fallback = when {
            assigning && assignedSourceProfile != null -> "Use opening assignment"
            assigning -> "Use source profile"
            edits.assignedSource == null -> "Automatic working"
            else -> "Match interpretation"
        }
        val selected = if (assigning) edits.assignedSource else edits.convertedTo
        DockChip(fallback, selected == null, enabled = enabled) {
            onChange(if (assigning) edits.copy(assignedSource = null) else edits.copy(convertedTo = null))
        }
        for (choice in RegularWorkingProfile.entries) {
            val label = when {
                assigning -> "Assign " + choice.label
                choice == interpreted -> "Use " + choice.label + " for development"
                else -> "Convert to " + choice.label
            }
            DockChip(label, selected == choice, enabled = enabled && (!assigning || choice != input)) {
                onChange(if (assigning) edits.copy(assignedSource = choice) else edits.copy(convertedTo = choice))
            }
        }
    }
}
