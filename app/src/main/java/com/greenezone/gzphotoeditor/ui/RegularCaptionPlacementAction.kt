package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.EditDocument

private class CaptionPlacementTarget(val document: EditDocument, val index: Int, val enabled: Boolean) {
    override fun equals(other: Any?): Boolean =
        other is CaptionPlacementTarget && document === other.document && index == other.index && enabled == other.enabled

    override fun hashCode(): Int = (System.identityHashCode(document) * 31 + index) * 31 + enabled.hashCode()

    fun ownsCaption() = enabled && index in document.creative.text.indices
}

private class CaptionPlacementRequest(val target: CaptionPlacementTarget)

@Composable
internal fun RegularCaptionPlacementAction(
    document: EditDocument,
    index: Int,
    enabled: Boolean,
    onCommit: (EditDocument) -> Unit
) {
    val current by rememberUpdatedState(CaptionPlacementTarget(document, index, enabled))
    val commit by rememberUpdatedState(onCommit)
    var opened by remember { mutableStateOf<CaptionPlacementRequest?>(null) }
    var mounted by remember { mutableStateOf(true) }
    DisposableEffect(Unit) {
        onDispose {
            mounted = false
            opened = null
        }
    }
    SideEffect {
        if (opened?.target?.let { it != current } == true) opened = null
    }
    TextButton(
        onClick = {
            val selection = current
            if (mounted && opened == null && selection.ownsCaption()) opened = CaptionPlacementRequest(selection)
        },
        enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp).testTag("regular-caption-precise-placement")
    ) {
        Text("Precise caption placement…")
    }
    val request = opened ?: return
    val captured = request.target
    if (!captured.ownsCaption() || captured != current) return
    val creative = captured.document.creative
    val caption = creative.text[captured.index]
    RegularCreativePlacementDialog(
        frame = CreativePlacement(caption.x, caption.y, caption.width, caption.height, caption.rotation),
        minimumWidthPercent = "7",
        minimumHeightPercent = "4",
        title = "Precise caption placement",
        tag = "regular-caption-placement",
        onDismiss = { if (opened === request) opened = null },
        onApply = apply@{ next ->
            if (!mounted || opened !== request || captured != current || !captured.ownsCaption()) return@apply
            opened = null
            val updated = caption.copy(x = next.x, y = next.y, width = next.width,
                height = next.height, rotation = next.rotation)
            if (updated != caption) {
                val captions = creative.text.toMutableList()
                captions[captured.index] = updated
                commit(captured.document.copy(creative = creative.copy(text = captions)))
            }
        }
    )
}
