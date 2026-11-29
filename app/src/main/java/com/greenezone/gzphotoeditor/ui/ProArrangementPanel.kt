package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.ProArrangementAction

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProArrangementPanel(
    count: Int,
    available: Boolean,
    busy: Boolean,
    unavailable: String?,
    onAction: (ProArrangementAction) -> Unit,
    onBack: () -> Unit
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("pro-arrangement-panel")) {
        TextButton(onClick = onBack, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)
            .testTag("pro-arrangement-back")) { Text("Back to selected layers") }
        Text(if (busy) "Measuring selected layers…" else "$count selected · Align and distribute",
            color = EditorWhite, fontSize = 15.sp)
        Text(unavailable ?: "Align visible bounds or space the gaps evenly between the end items.",
            color = EditorMuted, fontSize = 13.sp)
        for (horizontal in listOf(true, false)) {
            FlowRow(Modifier.fillMaxWidth()) {
                ProArrangementAction.entries.filter { it.horizontal == horizontal }.forEach { action ->
                    TextButton(onClick = { onAction(action) },
                        enabled = available && unavailable == null && (!action.distributes || count >= 3),
                        modifier = Modifier.heightIn(min = 48.dp).testTag("pro-arrange-${action.name.lowercase()}")) {
                        Text(action.label)
                    }
                }
            }
        }
    }
}
