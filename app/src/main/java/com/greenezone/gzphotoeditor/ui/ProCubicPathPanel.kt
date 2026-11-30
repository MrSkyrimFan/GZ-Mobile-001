package com.greenezone.gzphotoeditor.ui

import android.graphics.Canvas
import android.graphics.Paint
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.ProBackdropGradient
import com.greenezone.gzphotoeditor.editor.ProCubicContour
import com.greenezone.gzphotoeditor.editor.ProCubicNode
import com.greenezone.gzphotoeditor.editor.ProCubicNodeTarget
import com.greenezone.gzphotoeditor.editor.ProCubicPath
import com.greenezone.gzphotoeditor.editor.ProGeometryPoint
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProVectorFillRule
import com.greenezone.gzphotoeditor.editor.ProVectorStroke
import com.greenezone.gzphotoeditor.editor.cubicProjection

internal enum class ProCubicPointPart(val label: String) {
    ANCHOR("Anchor"), INCOMING("Incoming handle"), OUTGOING("Outgoing handle")
}

internal data class ProCubicEditing(
    val target: ProCubicNodeTarget,
    val part: ProCubicPointPart = ProCubicPointPart.ANCHOR
) {
    fun node(path: ProCubicPath): ProCubicNode? {
        if (path.id != target.pathId || path.layerId != target.layerId) return null
        return path.contours.firstOrNull { it.id == target.contourId }?.nodes?.firstOrNull { it.id == target.nodeId }
    }
}

internal data class ProCubicDifferenceDraft(
    val owner: ProLayerEditOwner,
    val source: ProCubicPath,
    val added: ProCubicContour?,
    val keepId: String
) {
    val operands: List<ProCubicContour> get() = if (added == null) source.contours else source.contours + added
}

internal val FIRST_CUBIC_STROKE = 0xff056d71.toInt()

private enum class ProCubicStyleTool { STROKE, GRADIENT }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProCubicPathPanel(
    layer: ProLayer,
    path: ProCubicPath,
    editing: ProCubicEditing?,
    enabled: Boolean,
    styleOwner: Any,
    onBeginStyle: () -> Boolean,
    onStroke: (ProVectorStroke?) -> Unit,
    onGradient: (ProBackdropGradient) -> Unit,
    onEditing: (ProCubicEditing?) -> Unit,
    onClosed: (String, Boolean) -> Unit,
    onFill: (Boolean) -> Unit,
    onClearHandle: (ProCubicEditing) -> Unit,
    onSplit: (ProCubicEditing) -> Unit,
    onRemoveNode: (ProCubicEditing) -> Unit,
    onReverseContour: (ProCubicEditing) -> Unit,
    onFillRule: (ProVectorFillRule) -> Unit,
    differenceDraft: ProCubicDifferenceDraft?,
    onBeginDifference: (String) -> Unit,
    onChooseDifferenceKeep: (ProCubicDifferenceDraft, String) -> Unit,
    onApplyDifference: (ProCubicDifferenceDraft) -> Unit,
    onCancelDifference: (ProCubicDifferenceDraft) -> Unit,
    onClearDifference: () -> Unit
) {
    var styleTool by remember(styleOwner, path.id) { mutableStateOf<ProCubicStyleTool?>(null) }
    if (styleTool != null) {
        BackHandler { styleTool = null }
        when (styleTool) {
            ProCubicStyleTool.STROKE -> ProCubicStrokePanel(path, enabled,
                onApply = {
                    styleTool = null
                    onStroke(it)
                },
                onCancel = { styleTool = null })
            ProCubicStyleTool.GRADIENT -> ProBackdropGradientEditor(
                path.style.gradientFill, enabled,
                onApply = {
                    styleTool = null
                    onGradient(it)
                },
                onCancel = { styleTool = null },
                initial = path.style.gradientFill
                    ?: ProBackdropGradient(startArgb = path.style.fillArgb ?: 0xff8ad5c0.toInt()))
            null -> Unit
        }
        return
    }
    if (differenceDraft != null) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Subtract one outline", color = EditorWhite, fontSize = 13.sp)
            Text("Choose the outline to keep. The other outline cuts a hole where they overlap.",
                color = EditorMuted, fontSize = 12.sp)
            CubicChoiceRow {
                differenceDraft.operands.forEachIndexed { index, operand ->
                    val label = if (operand === differenceDraft.added) "Keep new outline" else "Keep contour ${index + 1}"
                    CubicChoice(label, "difference-keep-${operand.id}", operand.id == differenceDraft.keepId, enabled) {
                        onChooseDifferenceKeep(differenceDraft, operand.id)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = { onCancelDifference(differenceDraft) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pro-cubic-difference-cancel")) { Text("Cancel") }
                TextButton(enabled = enabled, onClick = { onApplyDifference(differenceDraft) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pro-cubic-difference-apply")) { Text("Apply") }
            }
        }
        return
    }
    val current = editing?.takeIf { it.node(path) != null }
    val contour = path.contours.firstOrNull { it.id == current?.target?.contourId } ?: path.contours.first()
    val possibleFill = path.contours.any { it.closed }
    val nodeCount = path.contours.sumOf { it.nodes.size }
    val nodeLimit = if (path.difference == null) ProCubicPath.MAX_NODES else ProCubicPath.MAX_DIFFERENCE_NODES
    val canBeginDifference = path.contours.size in 1..2 && path.contours.all { it.closed } &&
        nodeCount + (if (path.contours.size == 1) 4 else 0) <= ProCubicPath.MAX_DIFFERENCE_NODES &&
        path.style.gradientFill == null && path.style.stroke?.dash == null
    Column(
        Modifier.fillMaxWidth().testTag("pro-cubic-path-panel").padding(horizontal = 12.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(layer.name, color = EditorWhite, fontSize = 13.sp)
        if (canBeginDifference) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(enabled = enabled, onClick = { onBeginDifference(contour.id) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pro-cubic-difference-open")) {
                    Text(when {
                        path.difference != null -> "Edit cutout…"
                        path.contours.size == 1 -> "Add cutout outline…"
                        else -> "Subtract outline…"
                    })
                }
                if (path.difference != null) {
                    TextButton(enabled = enabled, onClick = onClearDifference,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("pro-cubic-difference-clear")) {
                        Text("Clear cutout")
                    }
                }
            }
        }
        TextButton(enabled = enabled, modifier = Modifier.heightIn(min = 48.dp).testTag("pro-cubic-edit-nodes"),
            onClick = {
                if (current != null) onEditing(null)
                else onEditing(ProCubicEditing(ProCubicNodeTarget(path.layerId, path.id, contour.id, contour.nodes.first().id)))
            }) {
            Text(if (current == null) "Edit nodes" else "Move path")
        }
        if (current != null) {
            if (path.contours.size > 1) CubicChoiceRow {
                path.contours.forEachIndexed { index, item ->
                    CubicChoice("Contour " + (index + 1), "contour-${item.id}", item.id == contour.id, enabled) {
                        onEditing(ProCubicEditing(ProCubicNodeTarget(path.layerId, path.id, item.id, item.nodes.first().id)))
                    }
                }
            }
            CubicChoiceRow {
                contour.nodes.forEachIndexed { index, node ->
                    CubicChoice("Node " + (index + 1), "node-${node.id}", current.target.nodeId == node.id, enabled) {
                        onEditing(ProCubicEditing(current.target.copy(nodeId = node.id)))
                    }
                }
            }
            CubicChoiceRow {
                for (part in ProCubicPointPart.entries) {
                    CubicChoice(part.label, "part-" + part.name.lowercase(), current.part == part, enabled) {
                        onEditing(current.copy(part = part))
                    }
                }
            }
            Text("Tap or drag on the canvas to place the selected point.",
                color = EditorMuted, fontSize = 12.sp)
            val selectedNode = current.node(path)
            val canClear = when (current.part) {
                ProCubicPointPart.ANCHOR -> false
                ProCubicPointPart.INCOMING -> selectedNode?.incoming != null
                ProCubicPointPart.OUTGOING -> selectedNode?.outgoing != null
            }
            if (canClear) TextButton(enabled = enabled,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-cubic-clear-handle"),
                onClick = { onClearHandle(current) }) { Text("Clear handle") }
            if (current.part == ProCubicPointPart.ANCHOR) {
                val selectedIndex = contour.nodes.indexOfFirst { it.id == current.target.nodeId }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(
                        enabled = enabled && selectedIndex in contour.segments.indices &&
                            nodeCount < nodeLimit,
                        onClick = { onSplit(current) },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("pro-cubic-split-next")
                    ) { Text("Split next segment") }
                    TextButton(
                        enabled = enabled && contour.nodes.size > 2,
                        onClick = { onRemoveNode(current) },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("pro-cubic-remove-node")
                    ) { Text("Remove node") }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton(enabled = enabled && path.difference == null, modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                .testTag("pro-cubic-closed"), onClick = { onClosed(contour.id, !contour.closed) }) {
                Text(if (contour.closed) "Open path" else "Close path")
            }
            TextButton(enabled = enabled && (possibleFill || path.style.hasFill),
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("pro-cubic-fill"),
                onClick = { onFill(!path.style.hasFill) }) {
                Text(if (path.style.hasFill) "Remove fill" else "Fill path")
            }
        }
        TextButton(enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)
            .testTag("pro-cubic-stroke-style"), onClick = {
            if (onBeginStyle()) styleTool = ProCubicStyleTool.STROKE
        }) { Text("Stroke style…") }
        TextButton(enabled = enabled && possibleFill && path.difference == null, modifier = Modifier.heightIn(min = 48.dp)
            .testTag("pro-cubic-gradient-fill"), onClick = {
            if (onBeginStyle()) styleTool = ProCubicStyleTool.GRADIENT
        }) { Text(if (path.style.gradientFill == null) "Gradient fill…" else "Edit gradient fill…") }
        if (path.style.gradientFill != null) {
            TextButton(enabled = enabled, onClick = { onFill(true) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-cubic-solid-fill")) {
                Text("Use start color as solid")
            }
        }
        if (current != null && current.part == ProCubicPointPart.ANCHOR && contour.closed) {
            TextButton(enabled = enabled, onClick = { onReverseContour(current) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-cubic-contour-reverse")) {
                Text("Reverse contour direction")
            }
        }
        if (path.style.hasFill && path.contours.count { it.closed } > 1) {
            Text("Fill rule", color = EditorWhite, fontSize = 13.sp)
            FlowRow(Modifier.fillMaxWidth().selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                CubicChoice("Even–odd", "fill-rule-even-odd", path.style.fillRule == ProVectorFillRule.EVEN_ODD,
                    enabled) { onFillRule(ProVectorFillRule.EVEN_ODD) }
                CubicChoice("Nonzero", "fill-rule-nonzero", path.style.fillRule == ProVectorFillRule.NONZERO,
                    enabled) { onFillRule(ProVectorFillRule.NONZERO) }
            }
            Text(if (path.difference == null) "Nonzero uses contour direction. Even–odd alternates the fill at each boundary."
                else "The fill rule applies to each outline before subtraction.", color = EditorMuted, fontSize = 12.sp)
        }
    }
}

@Composable
private fun CubicChoiceRow(content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) { content() }
}

@Composable
private fun CubicChoice(label: String, tag: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).testTag("pro-cubic-$tag").clip(shape)
            .background(if (selected) Color(0xFF345548) else Color(0xFF292F3C))
            .border(1.dp, if (selected) EditorMint else Color(0xFF414B5B), shape)
            .selectable(selected, enabled, Role.RadioButton, onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) { Text(label, color = if (selected && enabled) EditorWhite else EditorMuted, fontSize = 13.sp) }
}

internal fun drawCubicPointGuides(
    canvas: Canvas, layer: ProLayer, editing: ProCubicEditing,
    width: Int, height: Int, radius: Float
) {
    val path = layer.cubicPath ?: return
    val selected = editing.node(path) ?: return
    val map = layer.cubicProjection(width, height)?.localToArtboard ?: return
    val anchor = map.map(selected.anchor) ?: return
    val visible = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = radius / 3f }
    fun mark(point: ProGeometryPoint, isActive: Boolean) {
        visible.color = if (isActive) 0xfffbd973.toInt() else 0xff91f1c4.toInt()
        canvas.drawCircle(point.x.toFloat(), point.y.toFloat(), if (isActive) radius else radius * .7f, visible)
    }
    for ((part, point) in listOf(ProCubicPointPart.INCOMING to selected.incoming,
        ProCubicPointPart.OUTGOING to selected.outgoing)) {
        val handle = point?.let(map::map) ?: continue
        visible.color = 0xff91f1c4.toInt()
        canvas.drawLine(anchor.x.toFloat(), anchor.y.toFloat(), handle.x.toFloat(), handle.y.toFloat(), visible)
        mark(handle, editing.part == part)
    }
    val contour = path.contours.first { it.id == editing.target.contourId }
    for (item in contour.nodes) {
        if (item.id == selected.id) continue
        map.map(item.anchor)?.let { mark(it, false) }
    }
    mark(anchor, editing.part == ProCubicPointPart.ANCHOR)
}
