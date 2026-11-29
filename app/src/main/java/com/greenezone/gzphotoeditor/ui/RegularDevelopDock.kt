package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.Grade

private enum class DevelopControl(val label: String) {
    EXPOSURE("Exposure"), DISTORTION("Distortion"), RED("Red fringe"), BLUE("Blue fringe"), LIGHT("Vignette")
}

@Composable
internal fun RegularDevelopDock(
    document: EditDocument,
    enabled: Boolean,
    onCancel: () -> Unit,
    onCommit: (EditDocument) -> Unit,
    onSlide: (EditDocument) -> Unit,
    onFinish: () -> Unit
) {
    var control by remember { mutableStateOf(DevelopControl.EXPOSURE) }
    val lens = document.precisionLens
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        DevelopControl.entries.forEach { item ->
            DockChip(item.label, item == control, enabled = enabled) {
                if (item != control) {
                    onCancel()
                    control = item
                }
            }
        }
    }
    val value = when (control) {
        DevelopControl.EXPOSURE -> document.grade.exposure
        DevelopControl.DISTORTION -> lens.distortion
        DevelopControl.RED -> lens.redShift
        DevelopControl.BLUE -> lens.blueShift
        DevelopControl.LIGHT -> lens.edgeLight
    }
    fun recipe(value: Float): EditDocument {
        val amount = if (value == 0f) 0f else value
        return when (control) {
            DevelopControl.EXPOSURE -> document.copy(grade = Grade(exposure = amount))
            DevelopControl.DISTORTION -> document.copy(precisionLens = lens.copy(distortion = amount))
            DevelopControl.RED -> document.copy(precisionLens = lens.copy(redShift = amount))
            DevelopControl.BLUE -> document.copy(precisionLens = lens.copy(blueShift = amount))
            DevelopControl.LIGHT -> document.copy(precisionLens = lens.copy(edgeLight = amount))
        }
    }
    val limit = if (control == DevelopControl.EXPOSURE) 2f else 1f
    androidx.compose.runtime.key(control) {
        SingleAdjustment(control.label, value, -limit, limit, enabled,
            onReset = { onCommit(recipe(0f)) }, onChange = { onSlide(recipe(it)) }, onFinished = onFinish)
    }
}
