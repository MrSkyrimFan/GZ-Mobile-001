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
import androidx.compose.material3.Button
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.ProBackdropGradient
import com.greenezone.gzphotoeditor.editor.ProCubicBooleanKind
import com.greenezone.gzphotoeditor.editor.ProCubicContour
import com.greenezone.gzphotoeditor.editor.ProCubicNode
import com.greenezone.gzphotoeditor.editor.ProCubicNodeTarget
import com.greenezone.gzphotoeditor.editor.ProCubicPath
import com.greenezone.gzphotoeditor.editor.ProGeometryPoint
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProVectorFillRule
import com.greenezone.gzphotoeditor.editor.ProVectorStroke
import com.greenezone.gzphotoeditor.editor.cubicProjection
import kotlin.math.roundToInt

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

internal data class ProCubicBooleanDraft(
    val owner: ProLayerEditOwner,
    val source: ProCubicPath,
    val added: ProCubicContour?,
    val keepId: String,
    val kind: ProCubicBooleanKind
) {
    val operands: List<ProCubicContour> get() = if (added == null) source.contours else source.contours + added
}

internal val FIRST_CUBIC_STROKE = 0xff056d71.toInt()

private val DEFAULT_CUBIC_FILL = 0xff8ad5c0.toInt()

private enum class ProCubicStyleTool { STROKE, SOLID_FILL, GRADIENT }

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
    onSolidFill: (Int?) -> Unit,
    onClearHandle: (ProCubicEditing) -> Unit,
    onSplit: (ProCubicEditing) -> Unit,
    onRemoveNode: (ProCubicEditing) -> Unit,
    onRemoveContour: (ProCubicEditing) -> Unit,
    onReverseContour: (ProCubicEditing) -> Unit,
    onFillRule: (ProVectorFillRule) -> Unit,
    booleanDraft: ProCubicBooleanDraft?,
    booleanControlsInForeground: Boolean,
    onBeginBoolean: (String, Boolean) -> Unit,
    onChooseBoolean: (ProCubicBooleanDraft, ProCubicBooleanKind) -> Unit,
    onChooseBooleanKeep: (ProCubicBooleanDraft, String) -> Unit,
    onApplyBoolean: (ProCubicBooleanDraft) -> Unit,
    onCancelBoolean: (ProCubicBooleanDraft) -> Unit,
    onClearBoolean: () -> Unit
) {
    var styleTool by remember(styleOwner, path.id) { mutableStateOf<ProCubicStyleTool?>(null) }
    val solidFill = path.style.fillArgb
    val startColor = path.style.gradientFill?.startArgb
    if (styleTool != null) {
        BackHandler { styleTool = null }
        when (styleTool) {
            ProCubicStyleTool.STROKE -> ProCubicStrokePanel(path, enabled,
                onApply = {
                    styleTool = null
                    onStroke(it)
                },
                onCancel = { styleTool = null })
            ProCubicStyleTool.SOLID_FILL -> ProCubicSolidFillPanel(
                original = solidFill, initial = solidFill ?: startColor ?: DEFAULT_CUBIC_FILL, enabled = enabled,
                onApply = {
                    styleTool = null
                    onSolidFill(it)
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
                    ?: ProBackdropGradient(startArgb = solidFill ?: DEFAULT_CUBIC_FILL))
            null -> Unit
        }
        return
    }
    if (booleanDraft != null) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            CubicChoiceRow {
                CubicChoice("Subtract", "boolean-subtract", booleanDraft.kind == ProCubicBooleanKind.DIFFERENCE, enabled) {
                    onChooseBoolean(booleanDraft, ProCubicBooleanKind.DIFFERENCE)
                }
                CubicChoice("Union", "boolean-union", booleanDraft.kind == ProCubicBooleanKind.UNION, enabled) {
                    onChooseBoolean(booleanDraft, ProCubicBooleanKind.UNION)
                }
                CubicChoice("Intersect", "boolean-intersect", booleanDraft.kind == ProCubicBooleanKind.INTERSECT, enabled) {
                    onChooseBoolean(booleanDraft, ProCubicBooleanKind.INTERSECT)
                }
                CubicChoice("Exclude overlap", "boolean-xor", booleanDraft.kind == ProCubicBooleanKind.XOR, enabled) {
                    onChooseBoolean(booleanDraft, ProCubicBooleanKind.XOR)
                }
            }
            val multiple = booleanDraft.operands.size > 2
            val instruction = when (booleanDraft.kind) {
                ProCubicBooleanKind.DIFFERENCE -> if (multiple) {
                    "Choose the outline to keep. Every other outline cuts away its overlap."
                } else "Choose the outline to keep. The other cuts away the overlap."
                ProCubicBooleanKind.UNION -> if (multiple) "Keep the areas covered by any outline."
                    else "Keep the areas covered by either outline."
                ProCubicBooleanKind.INTERSECT -> "Keep only the overlap. This layer is transparent when there is no overlap."
                ProCubicBooleanKind.XOR -> if (multiple) "Keep the areas covered by an odd number of outlines."
                    else "Keep the areas covered by exactly one outline."
            }
            Text(instruction, color = EditorMuted, fontSize = 12.sp)
            if (booleanDraft.kind == ProCubicBooleanKind.DIFFERENCE) {
                CubicChoiceRow {
                    booleanDraft.operands.forEachIndexed { index, operand ->
                        val label = if (operand === booleanDraft.added) "Keep new outline" else "Keep contour ${index + 1}"
                        CubicChoice(label, "difference-keep-${operand.id}", operand.id == booleanDraft.keepId, enabled) {
                            onChooseBooleanKeep(booleanDraft, operand.id)
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = { onCancelBoolean(booleanDraft) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pro-cubic-difference-cancel")) { Text("Cancel") }
                TextButton(enabled = enabled, onClick = { onApplyBoolean(booleanDraft) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pro-cubic-difference-apply")) { Text("Apply") }
            }
        }
        return
    }
    val current = editing?.takeIf { it.node(path) != null }
    val contour = path.contours.firstOrNull { it.id == current?.target?.contourId } ?: path.contours.first()
    val possibleFill = path.contours.any { it.closed }
    val nodeCount = path.contours.sumOf { it.nodes.size }
    val nodeLimit = if (path.booleanOperation == null) ProCubicPath.MAX_NODES else ProCubicPath.MAX_BOOLEAN_NODES
    val canBeginBoolean = path.contours.all { it.closed } &&
        nodeCount + (if (path.contours.size == 1) 4 else 0) <= ProCubicPath.MAX_BOOLEAN_NODES
    val canAddBooleanOutline = path.contours.size in 2 until ProCubicPath.MAX_CONTOURS &&
        nodeCount + 4 <= ProCubicPath.MAX_BOOLEAN_NODES
    Column(
        Modifier.fillMaxWidth().testTag("pro-cubic-path-panel").padding(horizontal = 12.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(layer.name, color = EditorWhite, fontSize = 13.sp)
        if (canBeginBoolean) key(path, styleOwner, contour.id, enabled, booleanControlsInForeground) {
            val mounted = rememberProDialogMount(path)
            val canOpen = enabled && booleanControlsInForeground
            fun open(addOutline: Boolean) {
                if (mounted.get() && canOpen && styleTool == null) onBeginBoolean(contour.id, addOutline)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(enabled = canOpen, onClick = { open(false) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pro-cubic-difference-open")) {
                    Text(when (path.booleanOperation?.kind) {
                        ProCubicBooleanKind.DIFFERENCE -> "Edit cutout…"
                        ProCubicBooleanKind.UNION -> "Edit union…"
                        ProCubicBooleanKind.INTERSECT -> "Edit intersection…"
                        ProCubicBooleanKind.XOR -> "Edit excluded overlap…"
                        null -> if (path.contours.size == 1) "Add outline to combine…" else "Combine outlines…"
                    })
                }
                if (path.booleanOperation != null) {
                    TextButton(enabled = enabled, onClick = onClearBoolean,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("pro-cubic-difference-clear")) {
                        Text(when (path.booleanOperation.kind) {
                            ProCubicBooleanKind.DIFFERENCE -> "Clear cutout"
                            ProCubicBooleanKind.UNION -> "Clear union"
                            ProCubicBooleanKind.INTERSECT, ProCubicBooleanKind.XOR -> "Clear operation"
                        })
                    }
                }
            }
            if (canAddBooleanOutline) {
                TextButton(enabled = canOpen, onClick = { open(true) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pro-cubic-difference-add")) {
                    Text("Add another outline…")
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
            TextButton(enabled = enabled && path.booleanOperation == null, modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                .testTag("pro-cubic-closed"), onClick = { onClosed(contour.id, !contour.closed) }) {
                Text(if (contour.closed) "Open path" else "Close path")
            }
            TextButton(enabled = enabled && (possibleFill || path.style.hasFill),
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("pro-cubic-fill"),
                onClick = { onSolidFill(if (path.style.hasFill) null else DEFAULT_CUBIC_FILL) }) {
                Text(if (path.style.hasFill) "Remove fill" else "Fill path")
            }
        }
        TextButton(enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)
            .testTag("pro-cubic-stroke-style"), onClick = {
            if (onBeginStyle()) styleTool = ProCubicStyleTool.STROKE
        }) { Text("Stroke style…") }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton(enabled = enabled && possibleFill, modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                .testTag("pro-cubic-fill-color"), onClick = {
                if (onBeginStyle()) styleTool = ProCubicStyleTool.SOLID_FILL
            }) { Text("Solid fill color…") }
            TextButton(enabled = enabled && possibleFill,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("pro-cubic-gradient-fill"), onClick = {
                    if (onBeginStyle()) styleTool = ProCubicStyleTool.GRADIENT
                }) { Text(if (startColor == null) "Gradient fill…" else "Edit gradient fill…") }
        }
        if (startColor != null) {
            TextButton(enabled = enabled, onClick = { onSolidFill(startColor) },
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
            Text(if (path.booleanOperation == null) "Nonzero uses contour direction. Even–odd alternates the fill at each boundary."
                else "The fill rule applies to each outline before combining them.", color = EditorMuted, fontSize = 12.sp)
        }
        if (current != null && path.contours.size > 1) key(path, current, enabled, booleanControlsInForeground) {
            val mounted = rememberProDialogMount(path)
            val canRemove = enabled && booleanControlsInForeground && path.canRemoveContour(contour.id)
            TextButton(enabled = canRemove,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-cubic-remove-outline"),
                onClick = { if (mounted.get() && canRemove && styleTool == null) onRemoveContour(current) }) {
                Text("Remove outline")
            }
            if (path.booleanOperation != null && path.contours.size == 2) {
                Text("This ends the Boolean operation and keeps the other outline.",
                    color = EditorMuted, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun ProCubicSolidFillPanel(
    original: Int?,
    initial: Int,
    enabled: Boolean,
    onApply: (Int) -> Unit,
    onCancel: () -> Unit
) {
    var draft by remember(original, initial) { mutableIntStateOf(initial) }
    val alpha = draft ushr 24
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.fillMaxWidth().heightIn(min = 32.dp).background(Color(draft)))
        if (enabled) {
            ProColorPalette(draft or -0x1000000) { rgb ->
                draft = (draft and -0x1000000) or (rgb and 0x00ffffff)
            }
        }
        Text("Fill opacity · ${(alpha * 100f / 255).roundToInt()}%")
        Slider(
            value = alpha.toFloat(), enabled = enabled, valueRange = 0f..255f,
            onValueChange = { draft = (draft and 0x00ffffff) or (it.roundToInt() shl 24) },
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-cubic-fill-opacity").semantics {
                contentDescription = "Fill opacity"
            }
        )
        Button(enabled = enabled && draft != original, onClick = { onApply(draft) },
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-cubic-fill-apply")) { Text("Apply solid fill") }
        TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp).testTag("pro-cubic-fill-cancel")) {
            Text("Cancel")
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
