package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.CreativeRaster
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ShapeKind
import com.greenezone.gzphotoeditor.editor.ShapeOverlay
import java.util.Collections

private enum class ShapeAction(val label: String, val tag: String) {
    DUPLICATE("Duplicate shape", "duplicate"),
    FORWARD("Bring forward", "forward"),
    BACKWARD("Send backward", "backward"),
    ABOVE_INK("Place above stroke…", "above-ink"),
    PRECISE("Precise placement…", "precise"),
    CHANGE_KIND("Change shape…", "change-kind"),
    MIRROR_PLACEMENT("Mirror placement left–right", "mirror-placement"),
    MIRROR_PLACEMENT_VERTICAL("Mirror placement up–down", "mirror-placement-vertical"),
    FLIP_HORIZONTAL("Flip shape left–right", "flip-horizontal")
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
        ShapeAction.ABOVE_INK -> index in 0 until size && document.creative.strokes.isNotEmpty() &&
            document.creative.strokes.none { it.erase }
        ShapeAction.PRECISE, ShapeAction.CHANGE_KIND -> index in 0 until size
        ShapeAction.MIRROR_PLACEMENT, ShapeAction.MIRROR_PLACEMENT_VERTICAL ->
            document.creative.shapes.getOrNull(index)?.let {
                mirrorPlacement(it, vertically = action == ShapeAction.MIRROR_PLACEMENT_VERTICAL) != it
            } == true
        ShapeAction.FLIP_HORIZONTAL -> document.creative.shapes.getOrNull(index)?.let {
            mirroredAngle(it, vertically = false) != it.rotation
        } == true
    }

    fun withShape(shape: ShapeOverlay): EditDocument {
        val shapes = document.creative.shapes.toMutableList()
        shapes[index] = shape
        return document.copy(creative = document.creative.copy(shapes = shapes))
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
    var kindChange by remember { mutableStateOf<ShapeActionRequest?>(null) }
    var inkOrder by remember { mutableStateOf<ShapeActionRequest?>(null) }
    var mounted by remember { mutableStateOf(true) }
    DisposableEffect(Unit) {
        onDispose {
            mounted = false
            opened = null
            placement = null
            kindChange = null
            inkOrder = null
        }
    }
    SideEffect {
        if (opened?.target?.matches(current) == false) opened = null
        if (placement?.target?.matches(current) == false) placement = null
        if (kindChange?.target?.matches(current) == false) kindChange = null
        if (inkOrder?.target?.matches(current) == false) inkOrder = null
    }

    Box {
        TextButton(onClick = {
            val target = current
            if (mounted && target.enabled && placement == null && kindChange == null && inkOrder == null) {
                opened = ShapeActionRequest(target)
            }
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
                                shapes.add(start + 1, shape.copy(x = offset(shape.x), y = offset(shape.y), id = null))
                                start + 1
                            }
                            ShapeAction.FORWARD -> (start + 1).also { Collections.swap(shapes, start, it) }
                            ShapeAction.BACKWARD -> (start - 1).also { Collections.swap(shapes, start, it) }
                            ShapeAction.ABOVE_INK -> {
                                inkOrder = request
                                return@click
                            }
                            ShapeAction.PRECISE -> {
                                placement = request
                                return@click
                            }
                            ShapeAction.CHANGE_KIND -> {
                                kindChange = request
                                return@click
                            }
                            ShapeAction.MIRROR_PLACEMENT, ShapeAction.MIRROR_PLACEMENT_VERTICAL ->
                                start.also {
                                    shapes[it] = mirrorPlacement(shapes[it],
                                        vertically = action == ShapeAction.MIRROR_PLACEMENT_VERTICAL)
                                }
                            ShapeAction.FLIP_HORIZONTAL -> start.also {
                                val shape = shapes[it]
                                shapes[it] = shape.copy(rotation = mirroredAngle(shape, vertically = false))
                            }
                        }
                        val moved = if (action == ShapeAction.FORWARD || action == ShapeAction.BACKWARD) start else null
                        commit(original.copy(creative = original.creative.withShapes(shapes, movedIndex = moved)), next)
                    }
                )
            }
        }
    }
    val request = placement
    val target = request?.target
    if (request != null && target != null && target.matches(current)) {
        val shape = target.document.creative.shapes[target.index]
        RegularShapePlacementDialog(
            shape = shape,
            onDismiss = { if (placement === request) placement = null },
            onApply = apply@{ updated ->
                if (!mounted || placement !== request || !target.matches(current)) return@apply
                placement = null
                if (updated == shape) return@apply
                commit(target.withShape(updated), target.index)
            }
        )
    }

    val orderRequest = inkOrder
    val orderTarget = orderRequest?.target
    if (orderRequest != null && orderTarget != null && orderTarget.matches(current)) {
        val creative = orderTarget.document.creative
        val shape = creative.shapes[orderTarget.index]
        val order = creative.frameShapeOrder
        val shapeAt = order?.indexOfFirst { it.id == shape.id } ?: -1
        key(orderRequest) {
            AlertDialog(
                onDismissRequest = { if (inkOrder === orderRequest) inkOrder = null },
                title = { Text("Place shape above stroke") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        creative.strokes.forEachIndexed { strokeIndex, stroke ->
                            val strokeAt = order?.indexOfFirst { it.id == stroke.id } ?: -1
                            val placed = shapeAt >= 0 && strokeAt >= 0 && shapeAt == strokeAt + 1
                            TextButton(
                                onClick = choose@{
                                    if (!mounted || inkOrder !== orderRequest || !orderTarget.matches(current) ||
                                        !orderTarget.allows(ShapeAction.ABOVE_INK) || placed) return@choose
                                    val changed = creative.placeShapeAboveInk(orderTarget.index, strokeIndex)
                                        ?: return@choose
                                    inkOrder = null
                                    commit(orderTarget.document.copy(creative = changed.value), changed.index)
                                },
                                enabled = !stroke.erase && !placed,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    .testTag("regular-shape-above-ink-$strokeIndex")
                                    .semantics { selected = placed }
                            ) { Text("Stroke ${strokeIndex + 1}" + if (placed) " ✓" else "") }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { if (inkOrder === orderRequest) inkOrder = null },
                        modifier = Modifier.testTag("regular-shape-above-ink-cancel")) { Text("Cancel") }
                }
            )
        }
    }

    val kindRequest = kindChange
    val kindTarget = kindRequest?.target
    if (kindRequest != null && kindTarget != null && kindTarget.matches(current)) {
        val shape = kindTarget.document.creative.shapes[kindTarget.index]
        fun dismiss() {
            if (kindChange === kindRequest) kindChange = null
        }
        key(kindRequest) {
            AlertDialog(
                onDismissRequest = ::dismiss,
                title = { Text("Change shape") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        for (kind in ShapeKind.entries) {
                            TextButton(
                                onClick = choose@{
                                    if (!mounted || kindChange !== kindRequest || !kindTarget.matches(current) ||
                                        kind == shape.kind) return@choose
                                    kindChange = null
                                    commit(kindTarget.withShape(shape.copy(kind = kind)), kindTarget.index)
                                },
                                enabled = kind != shape.kind,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    .testTag("regular-shape-kind-${kind.name}")
                            ) { Text(kind.label) }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = ::dismiss, modifier = Modifier.testTag("regular-shape-kind-cancel")) {
                        Text("Cancel")
                    }
                }
            )
        }
    }
}

private fun mirrorPlacement(shape: ShapeOverlay, vertically: Boolean): ShapeOverlay {
    val rotation = mirroredAngle(shape, vertically)
    return if (vertically) shape.copy(y = 1f - shape.y, rotation = rotation)
        else shape.copy(x = 1f - shape.x, rotation = rotation)
}

private fun mirroredAngle(shape: ShapeOverlay, vertically: Boolean): Float {
    // Reflection negates the rotation. A half-turn uses the opposite local symmetry axis.
    val halfTurn = if (vertically) shape.kind == ShapeKind.TRIANGLE || shape.kind == ShapeKind.STAR
        else shape.kind == ShapeKind.ARROW
    val reflected = if (halfTurn) 180f - shape.rotation else -shape.rotation
    return when {
        reflected > 180f -> reflected - 360f
        reflected == 0f -> 0f
        shape.rotation == 180f && reflected == -180f -> 180f
        shape.rotation == -180f && reflected == 180f -> -180f
        else -> reflected
    }
}

private fun offset(position: Float): Float = if (position <= 1f - 1f / 32f)
    position + 1f / 32f else position - 1f / 32f
