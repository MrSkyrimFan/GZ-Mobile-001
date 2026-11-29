package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import com.greenezone.gzphotoeditor.editor.CreativeRaster
import com.greenezone.gzphotoeditor.editor.EditDocument
import java.util.Collections

private enum class ShapeAction(val label: String, val tag: String) {
    DUPLICATE("Duplicate shape", "duplicate"),
    FORWARD("Bring forward", "forward"),
    BACKWARD("Send backward", "backward"),
    PRECISE("Precise placement…", "precise")
}

private class ShapeActionTarget(val document: EditDocument, val index: Int, val enabled: Boolean) {
    private val size get() = document.creative.shapes.size

    override fun equals(other: Any?): Boolean =
        other is ShapeActionTarget && document === other.document && index == other.index && enabled == other.enabled

    override fun hashCode(): Int =
        31 * (31 * System.identityHashCode(document) + index) + enabled.hashCode()

    fun matches(other: ShapeActionTarget): Boolean =
        enabled && other.enabled && document === other.document && index == other.index && index in 0 until size

    fun allows(action: ShapeAction): Boolean = when (action) {
        ShapeAction.DUPLICATE -> size < CreativeRaster.MAX_SHAPES
        ShapeAction.FORWARD -> index < size - 1
        ShapeAction.BACKWARD -> index > 0
        ShapeAction.PRECISE -> index in 0 until size
    }
}

private class ShapeActionRequest(val target: ShapeActionTarget)

@Composable
internal fun RegularShapeActionsMenu(
    document: EditDocument, index: Int, enabled: Boolean, onCommit: (EditDocument, Int) -> Unit
) {
    val current by rememberUpdatedState(ShapeActionTarget(document, index, enabled))
    val commit by rememberUpdatedState(onCommit)
    var opened by remember { mutableStateOf<ShapeActionRequest?>(null) }
    var placement by remember { mutableStateOf<ShapeActionRequest?>(null) }
    var mounted by remember { mutableStateOf(true) }
    DisposableEffect(Unit) {
        onDispose {
            mounted = false
            opened = null
            placement = null
        }
    }
    SideEffect {
        if (opened?.target?.matches(current) == false) opened = null
        if (placement?.target?.matches(current) == false) placement = null
    }

    Box {
        TextButton(onClick = {
            val target = current
            if (mounted && target.enabled && placement == null) opened = ShapeActionRequest(target)
        }, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp).testTag("regular-shape-actions")) {
            Text("Shape actions…")
        }
        val request = opened
        val captured = request?.target
        DropdownMenu(
            expanded = captured?.matches(current) == true,
            onDismissRequest = { if (opened === request) opened = null }
        ) {
            for (action in ShapeAction.entries) {
                DropdownMenuItem(
                    text = { Text(action.label) },
                    enabled = captured?.allows(action) == true,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("regular-shape-action-" + action.tag),
                    onClick = click@{
                        if (!mounted || request == null || captured == null || opened !== request ||
                            !captured.matches(current) || !captured.allows(action)) return@click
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
                            ShapeAction.PRECISE -> {
                                placement = request
                                return@click
                            }
                        }
                        commit(original.copy(creative = original.creative.copy(shapes = shapes)), next)
                    }
                )
            }
        }
    }
    val request = placement
    val target = request?.target
    if (request != null && target != null && target.matches(current)) {
        val original = target.document
        val shape = original.creative.shapes[target.index]
        RegularShapePlacementDialog(
            shape = shape,
            onDismiss = { if (placement === request) placement = null },
            onApply = apply@{ updated ->
                if (!mounted || placement !== request || !target.matches(current)) return@apply
                placement = null
                if (updated == shape) return@apply
                val shapes = original.creative.shapes.toMutableList()
                shapes[target.index] = updated
                commit(original.copy(creative = original.creative.copy(shapes = shapes)), target.index)
            }
        )
    }
}

private fun offset(position: Float): Float = if (position <= 1f - 1f / 32f)
    position + 1f / 32f else position - 1f / 32f
