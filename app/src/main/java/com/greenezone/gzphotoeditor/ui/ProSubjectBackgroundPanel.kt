package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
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
import com.greenezone.gzphotoeditor.editor.ProBackdropGradient
import com.greenezone.gzphotoeditor.editor.ProSubjectBackground

internal sealed interface ProSubjectBackgroundAction {
    data object Photo : ProSubjectBackgroundAction
    data class Solid(val color: Int) : ProSubjectBackgroundAction
    data class Gradient(val value: ProBackdropGradient) : ProSubjectBackgroundAction
    data object Remove : ProSubjectBackgroundAction
    data class Cutout(val enabled: Boolean) : ProSubjectBackgroundAction
    data object Close : ProSubjectBackgroundAction
}

@Composable
internal fun ProOpenSubjectBackground(enabled: Boolean, onOpen: () -> Unit) {
    SubjectBackgroundButton("Background…", "pro-subject-background-open", enabled, onOpen)
}

@Composable
internal fun ProSubjectBackgroundPanel(
    subjectName: String,
    matteEnabled: Boolean?,
    target: ProSubjectBackground.Target,
    gradientOwner: Any,
    enabled: Boolean,
    onAction: (ProSubjectBackgroundAction) -> Unit
) {
    var showColors by remember(target.id) { mutableStateOf(false) }
    var editingGradient by remember(gradientOwner, target.id) { mutableStateOf(false) }
    if (editingGradient) {
        ProBackdropGradientEditor(target.existing?.backdropGradient, enabled && target.canSet,
            onApply = {
                editingGradient = false
                onAction(ProSubjectBackgroundAction.Gradient(it))
            },
            onCancel = { editingGradient = false })
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
        Text("Background · " + subjectName, style = MaterialTheme.typography.titleSmall)
        Text(if (target.existing == null) "Add a layer behind the composition."
            else "Editing the bottom layer “" + target.existing.name + "”.",
            style = MaterialTheme.typography.bodySmall)
        target.unavailable?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        SubjectBackgroundButton("Choose background photo…", "pro-subject-background-photo", enabled && target.canSet) {
            onAction(ProSubjectBackgroundAction.Photo)
        }
        SubjectBackgroundButton("Solid background color…", "pro-subject-background-solid", enabled && target.canSet) {
            showColors = !showColors
        }
        if (showColors && enabled && target.canSet) {
            val color = target.existing?.edits?.creative?.shapes?.singleOrNull()?.color ?: 0
            Box(Modifier.testTag("pro-subject-background-colors")) {
                ProColorPalette(color) {
                    showColors = false
                    onAction(ProSubjectBackgroundAction.Solid(it))
                }
            }
        }
        SubjectBackgroundButton("Gradient background…", "pro-subject-background-gradient", enabled && target.canSet) {
            showColors = false
            editingGradient = true
        }
        if (target.existing != null) {
            SubjectBackgroundButton("Remove background layer", "pro-subject-background-remove", enabled && target.canRemove) {
                onAction(ProSubjectBackgroundAction.Remove)
            }
        }
        if (matteEnabled != null) {
            SubjectBackgroundButton(if (matteEnabled) "Show original photo" else "Restore cutout",
                "pro-subject-background-cutout", enabled) {
                onAction(ProSubjectBackgroundAction.Cutout(!matteEnabled))
            }
        }
        SubjectBackgroundButton("Back to Subject", "pro-subject-background-close", enabled) {
            onAction(ProSubjectBackgroundAction.Close)
        }
    }
}

@Composable
private fun SubjectBackgroundButton(label: String, tag: String, enabled: Boolean, onClick: () -> Unit) {
    TextButton(enabled = enabled, onClick = onClick, modifier = Modifier.heightIn(min = 48.dp).testTag(tag)) {
        Text(label)
    }
}
