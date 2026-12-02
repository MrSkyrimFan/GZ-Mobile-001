package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.ProCompoundSelection
import com.greenezone.gzphotoeditor.editor.ProSelectionCombine
import com.greenezone.gzphotoeditor.editor.ProSelectionKind

@Composable
internal fun ProCompoundSelectionPanel(
    selection: ProCompoundSelection,
    kind: ProSelectionKind,
    combine: ProSelectionCombine,
    enabled: Boolean,
    onKind: (ProSelectionKind) -> Unit,
    onCombine: (ProSelectionCombine) -> Unit,
    onUndo: () -> Unit,
    onDiscard: () -> Unit,
    onApply: () -> Unit,
    onLeave: () -> Unit
) {
    val hasShapes = selection.operations.isNotEmpty()
    Column(Modifier.fillMaxWidth()) {
        if (selection.hasCoverageCombinations) {
            Text("Drag a rectangle to edit the combined selection.",
                color = EditorMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp))
            if (!selection.canRefineCoverage) {
                Text("Undo a selection step before refining this combination.",
                    color = EditorMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp))
            }
        } else {
            Text("Draw a shape, then choose how the next shape changes the selection.",
                color = EditorMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp))
            SelectionChoices {
                ProSelectionKind.entries.forEach { option ->
                    DockChip(option.label, option == kind, enabled) { onKind(option) }
                }
            }
        }
        SelectionChoices {
            ProSelectionCombine.entries.forEach { option ->
                val label = when (option) {
                    ProSelectionCombine.REPLACE -> if (selection.hasCoverageCombinations) return@forEach else "Replace"
                    ProSelectionCombine.ADD -> "Add"
                    ProSelectionCombine.SUBTRACT -> "Subtract"
                    ProSelectionCombine.INTERSECT -> "Intersect"
                    ProSelectionCombine.INVERT, ProSelectionCombine.INVERT_REFINED -> return@forEach
                }
                DockChip(label, option == combine, enabled) { onCombine(option) }
            }
        }
        SelectionChoices {
            DockChip("Apply linked mask", false, enabled && hasShapes, onClick = onApply)
            DockChip("Undo selection step", false, enabled && hasShapes, onClick = onUndo)
            DockChip("Discard shapes", false, enabled && hasShapes, onClick = onDiscard)
            DockChip("Single shape", false, enabled && !hasShapes, onClick = onLeave)
        }
    }
}

@Composable
private fun SelectionChoices(content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).horizontalScroll(rememberScrollState())
            .padding(horizontal = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) { content() }
}
