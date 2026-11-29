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
import com.greenezone.gzphotoeditor.editor.CreativeRaster
import com.greenezone.gzphotoeditor.editor.EditDocument
import java.util.Collections

private enum class ShapeAction(val label: String, val tag: String) {
    DUPLICATE("Duplicate shape", "duplicate"),
    FORWARD("Bring forward", "forward"),
    BACKWARD("Send backward", "backward")
}

private data class ShapeActionTarget(val document: EditDocument, val index: Int, val enabled: Boolean) {
    private val size get() = document.creative.shapes.size

    fun matches(other: ShapeActionTarget): Boolean =
        enabled && other.enabled && document === other.document && index == other.index && index in 0 until size

    fun allows(action: ShapeAction): Boolean = when (action) {
        ShapeAction.DUPLICATE -> size < CreativeRaster.MAX_SHAPES
        ShapeAction.FORWARD -> index < size - 1
        ShapeAction.BACKWARD -> index > 0
    }
}

@Composable
internal fun RegularShapeActionsMenu(
    document: EditDocument, index: Int, enabled: Boolean, onCommit: (EditDocument, Int) -> Unit
) {
    val current by rememberUpdatedState(ShapeActionTarget(document, index, enabled))
    val commit by rememberUpdatedState(onCommit)
    var opened by remember { mutableStateOf<ShapeActionTarget?>(null) }

    Box {
        TextButton(onClick = {
            val target = current
            if (target.enabled) opened = target
        }, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp).testTag("regular-shape-actions")) {
            Text("Shape actions…")
        }
        val captured = opened
        DropdownMenu(expanded = captured != null && captured.matches(current), onDismissRequest = { opened = null }) {
            for (action in ShapeAction.entries) {
                DropdownMenuItem(
                    text = { Text(action.label) },
                    enabled = captured?.allows(action) == true,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("regular-shape-action-" + action.tag),
                    onClick = click@{
                        if (captured == null || opened !== captured || !captured.matches(current) ||
                            !captured.allows(action)) return@click
                        opened = null
                        val original = captured.document
                        val shapes = original.creative.shapes.toMutableList()
                        val start = captured.index
                        val next = when (action) {
                            ShapeAction.DUPLICATE -> {
                                val shape = shapes[start]
                                shapes.add(start + 1, shape.copy(x = offset(shape.x), y = offset(shape.y)))
                                start + 1
                            }
                            ShapeAction.FORWARD -> (start + 1).also { Collections.swap(shapes, start, it) }
                            ShapeAction.BACKWARD -> (start - 1).also { Collections.swap(shapes, start, it) }
                        }
                        commit(original.copy(creative = original.creative.copy(shapes = shapes)), next)
                    }
                )
            }
        }
    }
}

private fun offset(position: Float): Float = if (position <= 1f - 1f / 32f)
    position + 1f / 32f else position - 1f / 32f
