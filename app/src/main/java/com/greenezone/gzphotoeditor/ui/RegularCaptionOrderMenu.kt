package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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

private class CaptionTarget(val document: EditDocument, val index: Int, val enabled: Boolean) {
    override fun equals(other: Any?): Boolean =
        other is CaptionTarget && document === other.document && index == other.index && enabled == other.enabled

    override fun hashCode(): Int = (System.identityHashCode(document) * 31 + index) * 31 + enabled.hashCode()

    fun sameSelection(live: CaptionTarget): Boolean =
        enabled && this == live && index in document.creative.text.indices

    fun canMove(move: CaptionMove): Boolean = index + move.step in document.creative.text.indices
}

private class CaptionPopup(val target: CaptionTarget)

@Composable
internal fun RegularCaptionOrderMenu(
    document: EditDocument,
    index: Int,
    enabled: Boolean,
    onCommit: (EditDocument, Int) -> Unit
) {
    val target = CaptionTarget(document, index, enabled)
    val live by rememberUpdatedState(target)
    val commit by rememberUpdatedState(onCommit)
    var opened by remember { mutableStateOf<CaptionPopup?>(null) }
    DisposableEffect(target) {
        onDispose { if (opened?.target == target) opened = null }
    }
    Box {
        TextButton(
            onClick = {
                val selection = live
                if (selection.enabled && selection.index in selection.document.creative.text.indices) {
                    opened = CaptionPopup(selection)
                }
            },
            enabled = enabled, modifier = Modifier.heightIn(min = 46.dp).testTag("regular-caption-order")
        ) { Text("Caption order…") }
        val popup = opened
        val captured = popup?.target
        DropdownMenu(expanded = captured?.sameSelection(live) == true,
            onDismissRequest = { if (opened === popup) opened = null }) {
            for (move in CaptionMove.entries) {
                DropdownMenuItem(
                    text = { Text(move.label) },
                    enabled = captured?.canMove(move) == true,
                    modifier = Modifier.testTag("regular-caption-order-" + move.tag),
                    onClick = action@{
                        if (captured == null || opened !== popup || !captured.sameSelection(live) ||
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
