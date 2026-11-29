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
    onChange: (RegularProfileEdits) -> Unit
) {
    var assigning by remember { mutableStateOf(true) }
    val interpreted = edits.interpretation(input)
    val working = edits.working(input)
    Text(
        "Source · " + input.label + "   Interpreted · " + interpreted.label + "   Working · " + working.label,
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
        else "Convert changes channel values to preserve appearance. Output proof shows the limits of a destination gamut.",
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(horizontal = 14.dp)
    )
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 9.dp)
            .testTag("regular-working-profile-targets"),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        val fallback = if (assigning) "Use source profile" else "Match interpretation"
        DockChip(fallback, if (assigning) edits.assignedSource == null else edits.convertedTo == null,
            enabled = enabled) {
            onChange(if (assigning) edits.copy(assignedSource = null) else edits.copy(convertedTo = null))
        }
        for (choice in RegularWorkingProfile.entries) {
            val selected = if (assigning) edits.assignedSource else edits.convertedTo
            DockChip((if (assigning) "Assign " else "Convert to ") + choice.label,
                selected == choice, enabled = enabled && choice != (if (assigning) input else interpreted)) {
                onChange(if (assigning) edits.copy(assignedSource = choice) else edits.copy(convertedTo = choice))
            }
        }
    }
}
