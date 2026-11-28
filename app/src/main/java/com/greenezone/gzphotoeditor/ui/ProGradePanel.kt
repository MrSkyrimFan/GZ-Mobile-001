package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.ColorBand
import com.greenezone.gzphotoeditor.editor.ControlCatalog
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.Panel
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerKind

private val gradeGroups = Panel.entries.filter { it != Panel.MASKS }

@Composable
internal fun ProGradePanel(
    layer: ProLayer,
    enabled: Boolean,
    canAdd: Boolean,
    onOpenAddLayer: () -> Unit,
    onLeaveControl: () -> Boolean,
    onGrade: (Grade) -> Unit,
    onFinish: () -> Unit,
    onCommitGrade: (Grade) -> Unit
) {
    if (layer.kind != ProLayerKind.IMAGE && layer.kind != ProLayerKind.ADJUSTMENT) {
        Text("Choose an image or adjustment layer to edit its properties.",
            color = EditorMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 13.dp))
        TextButton(enabled = enabled && canAdd, onClick = onOpenAddLayer) {
            Text("Add adjustment layer")
        }
        return
    }

    val scope = if (layer.kind == ProLayerKind.IMAGE) "Changes apply to this image layer."
        else if (layer.mask != null) "Changes apply to the masked area of the composition below."
        else "Changes apply to the visible composition below this layer."
    Text(scope, color = EditorMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 13.dp))

    var group by remember { mutableStateOf(Panel.LIGHT) }
    var band by remember { mutableStateOf(ColorBand.RED) }
    var index by remember(group, band) { mutableIntStateOf(0) }
    var controlRevision by remember { mutableIntStateOf(0) }
    val capturedRevision = controlRevision
    fun selectControl(change: () -> Unit) {
        if (onLeaveControl()) {
            controlRevision += 1
            change()
        }
    }
    ProGradeChoices(gradeGroups, group, enabled, { it.title }) {
        val next = it
        if (next != group) selectControl { group = next }
    }

    if (group == Panel.CURVES) {
        CurveDeck(layer.edits, enabled,
            onCommit = { if (capturedRevision == controlRevision) onCommitGrade(it.grade) },
            onSlide = { if (capturedRevision == controlRevision) onGrade(it.grade) },
            onFinished = { if (capturedRevision == controlRevision) onFinish() },
            onControlTargetChange = { capturedRevision == controlRevision && onLeaveControl() })
        return
    }

    val controls = if (group == Panel.HSL) {
        ProGradeChoices(ColorBand.entries, band, enabled, { it.label }) {
            val next = it
            if (next != band) selectControl { band = next }
        }
        ControlCatalog.mixer.getValue(band)
    } else {
        ControlCatalog.groups.getValue(group)
    }
    ProGradeChoices(controls.indices.toList(), index, enabled, { controls[it].name }) {
        val next = it
        if (next != index) selectControl { index = next }
    }

    val control = controls[index]
    key(capturedRevision) {
        SingleAdjustment(
            title = control.name,
            value = control.read(layer.edits.grade),
            low = control.min,
            high = control.max,
            enabled = enabled,
            onReset = {
                if (capturedRevision == controlRevision) onCommitGrade(control.write(layer.edits.grade, 0f))
            },
            onChange = {
                if (capturedRevision == controlRevision) onGrade(control.write(layer.edits.grade, it))
            },
            onFinished = { if (capturedRevision == controlRevision) onFinish() }
        )
    }
}

@Composable
private fun <T> ProGradeChoices(
    choices: List<T>,
    selected: T,
    enabled: Boolean,
    title: (T) -> String,
    onSelect: (T) -> Unit
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        choices.forEach { choice ->
            DockChip(title(choice), choice == selected, enabled) { onSelect(choice) }
        }
    }
}
