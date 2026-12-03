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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
    var operation by remember { mutableStateOf(Any()) }
    var mounted by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        mounted = true
        onDispose { mounted = false }
    }
    val capturedOperation = operation
    val sourceAssignment = assigning
    val targetScroll = rememberScrollState()
    fun ownsRenderedOperation() = mounted && enabled && operation === capturedOperation
    fun selectOperation(assign: Boolean) {
        if (!ownsRenderedOperation() || assign == sourceAssignment) return
        assigning = assign
        operation = Any()
    }
    fun changeProfile(target: RegularWorkingProfile?) {
        if (!ownsRenderedOperation()) return
        val next = if (sourceAssignment) edits.copy(assignedSource = target) else edits.copy(convertedTo = target)
        if (next != edits) onChange(next)
    }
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
        key(capturedOperation) {
            DockChip("Assign source", sourceAssignment, enabled = enabled) { selectOperation(true) }
            DockChip("Convert working", !sourceAssignment, enabled = enabled) { selectOperation(false) }
        }
    }
    Text(
        if (sourceAssignment) "Assign keeps the source channel values and changes how they are interpreted."
        else if (edits.assignedSource == null)
            "Automatic uses the preview or export space. Choose a fixed profile to develop in one color space."
        else "Match interpretation follows the assigned source. Choose a profile to develop in a fixed color space.",
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(horizontal = 14.dp)
    )
    Row(
        Modifier.fillMaxWidth().horizontalScroll(targetScroll).padding(horizontal = 9.dp)
            .testTag("regular-working-profile-targets"),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        key(capturedOperation, edits) {
            val fallback = when {
                sourceAssignment && assignedSourceProfile != null -> "Use opening assignment"
                sourceAssignment -> "Use source profile"
                edits.assignedSource == null -> "Automatic working"
                else -> "Match interpretation"
            }
            val selected = if (sourceAssignment) edits.assignedSource else edits.convertedTo
            DockChip(fallback, selected == null, enabled = enabled) { changeProfile(null) }
            for (choice in RegularWorkingProfile.entries) {
                val label = when {
                    sourceAssignment -> "Assign " + choice.label
                    choice == interpreted -> "Use " + choice.label + " for development"
                    else -> "Convert to " + choice.label
                }
                val targetEnabled = enabled && (!sourceAssignment || choice != input)
                DockChip(label, selected == choice, enabled = targetEnabled) {
                    if (targetEnabled) changeProfile(choice)
                }
            }
        }
    }
}
