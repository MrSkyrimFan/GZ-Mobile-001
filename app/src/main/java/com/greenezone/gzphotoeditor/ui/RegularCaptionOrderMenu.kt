package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.EditDocument
import java.util.Collections

private enum class CaptionMove(val label: String, val tag: String, val step: Int) {
    FORWARD("Bring caption forward", "forward", 1),
    BACKWARD("Send caption backward", "backward", -1)
}

private data class CaptionTarget(val document: EditDocument, val index: Int, val enabled: Boolean) {
    fun sameSelection(live: CaptionTarget): Boolean =
        enabled && live.enabled && document === live.document && index == live.index &&
            index in document.creative.text.indices

    fun canMove(move: CaptionMove): Boolean = index + move.step in document.creative.text.indices
}

@Composable
internal fun RegularCaptionOrderMenu(
    document: EditDocument,
    index: Int,
    enabled: Boolean,
    onCommit: (EditDocument, Int) -> Unit
) {
    val live by rememberUpdatedState(CaptionTarget(document, index, enabled))
    val commit by rememberUpdatedState(onCommit)
    var opened by remember { mutableStateOf<CaptionTarget?>(null) }
    Box {
        TextButton(
            onClick = { if (live.enabled && live.index in live.document.creative.text.indices) opened = live },
            enabled = enabled, modifier = Modifier.heightIn(min = 46.dp).testTag("regular-caption-order")
        ) { Text("Caption order…") }
        val captured = opened
        DropdownMenu(expanded = captured?.sameSelection(live) == true, onDismissRequest = { opened = null }) {
            for (move in CaptionMove.entries) {
                DropdownMenuItem(
                    text = { Text(move.label) },
                    enabled = captured?.canMove(move) == true,
                    modifier = Modifier.testTag("regular-caption-order-" + move.tag),
                    onClick = action@{
                        if (captured == null || opened !== captured || !captured.sameSelection(live) ||
                            !captured.canMove(move)) return@action
                        opened = null
                        val documentAtOpen = captured.document
                        val creative = documentAtOpen.creative
                        val captions = creative.text.toMutableList()
                        val destination = captured.index + move.step
                        Collections.swap(captions, captured.index, destination)
                        commit(documentAtOpen.copy(creative = creative.copy(text = captions)), destination)
                    }
                )
            }
        }
    }
}
