package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.greenezone.gzphotoeditor.editor.ProLayerArrangement
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProGroupCompositing
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.ProLayerParentDirection
import com.greenezone.gzphotoeditor.editor.ProLayerParentMove
import com.greenezone.gzphotoeditor.editor.ProLayerTree
import com.greenezone.gzphotoeditor.editor.indexOfLayerId
import com.greenezone.gzphotoeditor.editor.layerParentMoves
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

internal sealed interface ProHierarchyTarget {
    val id: String

    data class Leaf(override val id: String) : ProHierarchyTarget
    data class Group(override val id: String) : ProHierarchyTarget
}

private data class HierarchyRow(
    val node: ProLayerNode,
    val depth: Int,
    val siblings: List<String>,
    val lockedByGroup: Boolean,
    val hiddenByGroup: Boolean
) {
    val target: ProHierarchyTarget get() = when (node) {
        is ProLayerNode.Group -> ProHierarchyTarget.Group(node.id)
        is ProLayerNode.Layer -> ProHierarchyTarget.Leaf(node.id)
    }
    val locked get() = node.locked || lockedByGroup
}

/** One inline Layers deck. The caller's scroll also covers the bounded tree. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProHierarchyPanel(
    document: ProDocument,
    selected: ProHierarchyTarget?,
    groupingSelection: Set<ProHierarchyTarget>?,
    visibilityActionOwner: Any?,
    enabled: Boolean,
    onSelect: (ProHierarchyTarget) -> Unit,
    onStartGrouping: () -> Unit,
    onToggleGrouping: (ProHierarchyTarget) -> Unit,
    onCancelGrouping: () -> Unit,
    onGroupSelected: () -> Unit,
    onSetSelectedVisibility: (Boolean) -> Unit,
    onArrangeSelection: () -> Unit,
    onRenameGroup: (ProHierarchyTarget.Group) -> Unit,
    onGroupOpacity: (ProHierarchyTarget.Group, Float) -> Unit,
    onGroupOpacityFinished: (ProHierarchyTarget.Group) -> Unit,
    onSetGroupLocked: (ProHierarchyTarget.Group, Boolean) -> Unit,
    onSetGroupVisibility: (ProHierarchyTarget.Group, ProLayerNode.Group) -> Unit,
    onUngroup: (ProHierarchyTarget.Group) -> Unit,
    onGroupCompositing: (ProHierarchyTarget.Group, ProGroupCompositing) -> Unit,
    onGroupMove: (ProHierarchyTarget.Group, Int) -> Unit,
    onGroupOffset: (ProHierarchyTarget.Group) -> Unit,
    onLayerParentMove: (ProLayerParentMove) -> Unit,
    onVisibility: (ProHierarchyTarget.Leaf) -> Unit,
    groupOpacityDraft: Float? = null,
    thumbnail: (@Composable (ProLayer) -> Unit)? = null,
    flatList: @Composable () -> Unit
) {
    val tree = remember(document.layerTree, document.layers.map { it.layerId }, groupingSelection != null) {
        document.layerTree ?: if (groupingSelection == null) null else {
            val ids = document.layers.mapNotNull { it.layerId }
            if (ids.size != document.layers.size || ids.isEmpty()) null
            else ProLayerTree(ids.map { ProLayerNode.Layer(it) })
        }
    }
    val rows = remember(tree) { tree?.rowsTopFirst().orEmpty() }
    val selectedGroup = (selected as? ProHierarchyTarget.Group)?.takeIf { groupingSelection == null }
    val selectedRow = selectedGroup?.let { group -> rows.firstOrNull { it.target == group } }
    val groupable = remember(tree, groupingSelection) {
        tree != null && groupingSelection != null && canCreateGroup(tree, rows, groupingSelection)
    }

    Column(Modifier.fillMaxWidth().testTag("pro-hierarchy-panel")) {
        if (groupingSelection == null) {
            if (document.layers.size >= 2) TextButton(
                onClick = onStartGrouping,
                enabled = enabled && document.layers.size >= 2 && (tree == null || rows.count { !it.locked } >= 2),
                modifier = Modifier.padding(horizontal = 8.dp).heightIn(min = 48.dp).testTag("pro-group-select")
            ) { Text("Select layers") }
        } else {
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                TextButton(onClick = onGroupSelected, enabled = enabled && groupable,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pro-group-create")) {
                    Text("Group selected")
                }
                TextButton(onClick = onCancelGrouping, enabled = enabled,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pro-group-select-done")) {
                    Text("Done selecting")
                }
            }
            if (groupingSelection.size >= 2) {
                key(visibilityActionOwner) {
                    val visibility = groupingSelection.mapNotNull { target ->
                        when (val node = tree?.node(target.id)) {
                            is ProLayerNode.Group -> node.visible
                            is ProLayerNode.Layer -> document.layers.getOrNull(document.indexOfLayerId(node.id))?.visible
                            null -> null
                        }
                    }
                    val mounted = remember { AtomicBoolean(true) }
                    DisposableEffect(mounted) {
                        onDispose { mounted.set(false) }
                    }
                    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(
                            onClick = { if (mounted.get()) onSetSelectedVisibility(false) },
                            enabled = enabled && visibility.any { it },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-selected-layers-hide")
                        ) { Text("Hide selected") }
                        TextButton(
                            onClick = { if (mounted.get()) onSetSelectedVisibility(true) },
                            enabled = enabled && visibility.any { !it },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-selected-layers-show")
                        ) { Text("Show selected") }
                    }
                }
            }
            TextButton(onClick = onArrangeSelection, enabled = enabled && groupingSelection.size >= 2,
                modifier = Modifier.padding(horizontal = 8.dp).heightIn(min = 48.dp)
                    .testTag("pro-arrange-selection")) { Text("Align and distribute") }
            Text(
                if (groupingSelection.size >= 2 && !groupable)
                    "Grouping requires adjacent items that can keep their clipping bases."
                else "Select unlocked layers or groups at the same level.",
                color = EditorMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp)
            )
        }

        if (selectedGroup != null && selectedRow != null) {
            val group = selectedRow.node as ProLayerNode.Group
            val ungroupable = remember(tree, selectedGroup) { tree?.ungroup(selectedGroup.id) != null }
            val moves = remember(tree, selectedGroup) {
                (tree?.moveGroupStack(selectedGroup.id, -1) != null) to
                    (tree?.moveGroupStack(selectedGroup.id, 1) != null)
            }
            ProGroupProperties(
                group, selectedRow.lockedByGroup, enabled, ungroupable,
                canPassThrough = tree?.canPassThrough(group.id) == true,
                canMoveBackward = groupOpacityDraft == null && moves.first,
                canMoveForward = groupOpacityDraft == null && moves.second,
                opacity = groupOpacityDraft ?: group.opacity,
                onRename = { onRenameGroup(selectedGroup) },
                onOpacity = { onGroupOpacity(selectedGroup, it) },
                onOpacityFinished = { onGroupOpacityFinished(selectedGroup) },
                onLock = { onSetGroupLocked(selectedGroup, !group.locked) },
                onVisibility = { onSetGroupVisibility(selectedGroup, group) },
                visibilityEnabled = groupOpacityDraft == null,
                onUngroup = { onUngroup(selectedGroup) },
                onCompositing = { onGroupCompositing(selectedGroup, it) },
                onMove = { onGroupMove(selectedGroup, it) },
                onOffset = { onGroupOffset(selectedGroup) }.takeIf {
                    groupOpacityDraft == null && ProLayerArrangement.canOffsetGroup(document, selectedGroup.id)
                }
            )
        }

        if (tree == null) flatList()
        else ProHierarchyRows(document, rows, selected, groupingSelection, enabled,
            onSelect, onToggleGrouping, onVisibility, thumbnail)
        if (groupingSelection == null && selected is ProHierarchyTarget.Leaf) {
            ProLayerParentActions(document, selected, enabled, onLayerParentMove)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProLayerParentActions(
    document: ProDocument,
    layer: ProHierarchyTarget.Leaf,
    enabled: Boolean,
    onMove: (ProLayerParentMove) -> Unit
) {
    val moves = remember(document, layer) { document.layerParentMoves(layer.id) }
    if (moves.isEmpty()) return
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        for (move in moves) {
            val group = document.layerTree?.node(move.groupId) as? ProLayerNode.Group ?: continue
            val label = when (move.direction) {
                ProLayerParentDirection.INTO_BELOW -> "Move into ${group.name} below"
                ProLayerParentDirection.INTO_ABOVE -> "Move into ${group.name} above"
                ProLayerParentDirection.OUT_BELOW -> "Move out of ${group.name} below"
                ProLayerParentDirection.OUT_ABOVE -> "Move out of ${group.name} above"
            }
            TextButton(
                onClick = { onMove(move) },
                enabled = enabled,
                modifier = Modifier.heightIn(min = 48.dp)
                    .testTag("pro-layer-parent-${move.direction.name.lowercase()}-${group.id}")
            ) { Text(label) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProGroupProperties(
    group: ProLayerNode.Group,
    lockedByGroup: Boolean,
    enabled: Boolean,
    ungroupable: Boolean,
    canPassThrough: Boolean,
    canMoveBackward: Boolean,
    canMoveForward: Boolean,
    opacity: Float,
    onRename: () -> Unit,
    onOpacity: (Float) -> Unit,
    onOpacityFinished: () -> Unit,
    onLock: () -> Unit,
    onVisibility: () -> Unit,
    visibilityEnabled: Boolean,
    onUngroup: () -> Unit,
    onCompositing: (ProGroupCompositing) -> Unit,
    onMove: (Int) -> Unit,
    onOffset: (() -> Unit)?
) {
    val editable = enabled && !lockedByGroup && !group.locked
    val value = "${(opacity * 100).roundToInt()}%"
    Column(Modifier.fillMaxWidth().testTag("pro-selected-group").padding(horizontal = 12.dp, vertical = 4.dp)) {
        Text(group.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = EditorWhite,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            TextButton(onClick = onRename, enabled = editable,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-group-rename")) {
                Text("Rename group")
            }
            TextButton(onClick = onLock, enabled = enabled && !lockedByGroup,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-group-lock")) {
                Text(if (group.locked) "Unlock group" else "Lock group")
            }
            TextButton(onClick = onUngroup, enabled = editable && ungroupable,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-group-ungroup")) {
                Text("Ungroup")
            }
        }
        val passThrough = group.compositing == ProGroupCompositing.PASS_THROUGH
        val mode = if (passThrough) "Pass through" else "Isolated"
        TextButton(
            onClick = {
                onCompositing(if (passThrough) ProGroupCompositing.ISOLATED else ProGroupCompositing.PASS_THROUGH)
            },
            enabled = editable && (passThrough || canPassThrough),
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-group-compositing")
                .semantics { stateDescription = mode }
        ) { Text("Compositing · $mode") }
        if (!canPassThrough) {
            val reason = if (group.effectStack != null) "Remove the group's effects before switching to Pass through or ungrouping."
                else "Release clipping above this group to use Pass through."
            Text(reason, color = EditorMuted, fontSize = 12.sp)
        }
        Text("Group opacity · $value", color = EditorWhite, fontSize = 13.sp)
        Slider(
            value = opacity, onValueChange = onOpacity, onValueChangeFinished = onOpacityFinished,
            valueRange = 0f..1f, enabled = editable,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("pro-group-opacity")
                .semantics { contentDescription = "Group opacity"; stateDescription = value },
            colors = SliderDefaults.colors(thumbColor = EditorMint, activeTrackColor = EditorMint)
        )
        if (onOffset != null) {
            TextButton(onClick = onOffset, enabled = editable,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-group-offset")) {
                Text("Transform group")
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { onMove(1) }, enabled = editable && canMoveForward,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-group-forward")) {
                Text("Bring group forward")
            }
            TextButton(onClick = { onMove(-1) }, enabled = editable && canMoveBackward,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-group-backward")) {
                Text("Send group backward")
            }
        }
        TextButton(onClick = onVisibility, enabled = editable && visibilityEnabled,
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-group-visibility")) {
            Text(if (group.visible) "Hide group" else "Show group")
        }
        if (!group.visible) Text("Show this group before ungrouping.", color = EditorMuted, fontSize = 12.sp)
        if (lockedByGroup) Text("Locked by parent group", color = EditorMuted, fontSize = 12.sp)
    }
}

@Composable
internal fun ProGroupTransformDialog(
    owner: Any, onApply: (Int, Int, Int, Int) -> String?, onDismiss: () -> Unit
) {
    var xInput by remember(owner) { mutableStateOf("0") }
    var yInput by remember(owner) { mutableStateOf("0") }
    var scaleInput by remember(owner) { mutableStateOf("100") }
    var angleInput by remember(owner) { mutableStateOf("0") }
    var error by remember(owner) { mutableStateOf<String?>(null) }
    val x = xInput.toIntOrNull()
    val y = yInput.toIntOrNull()
    val scale = scaleInput.toIntOrNull()
    val angle = angleInput.toIntOrNull()
    val scaleValid = scale != null && scale in 25..400
    val angleValid = angle != null && angle in -180..180
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Transform group") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Scale and rotation use the canvas center. Fixed masks stay in place.")
                OutlinedTextField(xInput, {
                    xInput = it
                    error = null
                }, singleLine = true,
                    label = { Text("Horizontal pixels") },
                    modifier = Modifier.testTag("pro-group-offset-x"))
                OutlinedTextField(yInput, {
                    yInput = it
                    error = null
                }, singleLine = true,
                    label = { Text("Vertical pixels") },
                    modifier = Modifier.testTag("pro-group-offset-y"))
                OutlinedTextField(scaleInput, {
                    scaleInput = it
                    error = null
                }, singleLine = true, isError = !scaleValid,
                    label = { Text("Scale percent") },
                    supportingText = if (scaleValid) null else { { Text("Enter 25–400.") } },
                    modifier = Modifier.testTag("pro-group-transform-scale"))
                OutlinedTextField(angleInput, {
                    angleInput = it
                    error = null
                }, singleLine = true, isError = !angleValid,
                    label = { Text("Rotation degrees") },
                    supportingText = if (angleValid) null else { { Text("Enter −180 to 180.") } },
                    modifier = Modifier.testTag("pro-group-transform-angle"))
                error?.let { Text(it) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = x != null && y != null && scaleValid && angleValid &&
                    (x != 0 || y != 0 || scale != 100 || angle != 0),
                modifier = Modifier.testTag("pro-group-offset-apply"),
                onClick = {
                    if (x != null && y != null && scale != null && angle != null) error = onApply(x, y, scale, angle)
                }
            ) { Text("Apply") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun ProHierarchyRows(
    document: ProDocument,
    rows: List<HierarchyRow>,
    selected: ProHierarchyTarget?,
    groupingSelection: Set<ProHierarchyTarget>?,
    enabled: Boolean,
    onSelect: (ProHierarchyTarget) -> Unit,
    onToggleGrouping: (ProHierarchyTarget) -> Unit,
    onVisibility: (ProHierarchyTarget.Leaf) -> Unit,
    thumbnail: (@Composable (ProLayer) -> Unit)?
) {
    val layerById = remember(document.layers) { document.layers.withIndex().associateBy { it.value.layerId } }
    val names = remember(rows, layerById) {
        rows.associate { row ->
            row.node.id to when (val node = row.node) {
                is ProLayerNode.Group -> node.name
                is ProLayerNode.Layer -> layerById.getValue(node.id).value.name
            }
        }
    }
    val duplicateNames = remember(names) {
        names.values.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
    }
    val grouping = groupingSelection != null
    val groupedIds = groupingSelection.orEmpty().mapTo(mutableSetOf()) { it.id }

    Column(Modifier.fillMaxWidth().testTag("pro-layer-list")
        .then(if (grouping) Modifier else Modifier.selectableGroup()).padding(horizontal = 10.dp)) {
        for ((position, row) in rows.withIndex()) key(row.node.id) {
            val target = row.target
            val indexedLayer = if (target is ProHierarchyTarget.Leaf) layerById.getValue(target.id) else null
            val layer = indexedLayer?.value
            val targetName = names.getValue(target.id).let { name ->
                when {
                    name !in duplicateNames -> name
                    indexedLayer != null -> "$name, layer ${indexedLayer.index + 1}"
                    else -> "$name, group ${position + 1}"
                }
            }
            val chosen = if (grouping) target in groupingSelection.orEmpty() else selected == target
            val canToggle = enabled && row.canToggle(groupedIds)
            val selection = if (grouping) Modifier.toggleable(
                value = chosen, enabled = canToggle, role = Role.Checkbox, onValueChange = { onToggleGrouping(target) }
            ) else Modifier.selectable(
                selected = chosen, enabled = enabled, role = Role.RadioButton, onClick = { onSelect(target) }
            )
            val rowTag = if (indexedLayer != null) "pro-layer-${indexedLayer.index}" else "pro-group-${target.id}"
            val lock = when {
                row.lockedByGroup -> "Locked by group"
                row.node.locked -> "Locked"
                else -> null
            }
            val summary = if (layer == null) {
                val group = row.node as ProLayerNode.Group
                listOfNotNull("Group", "Pass through".takeIf { group.compositing == ProGroupCompositing.PASS_THROUGH },
                    "${(group.opacity * 100).roundToInt()}% opacity", lock,
                    if (!group.visible) "Hidden" else "Hidden by group".takeIf { row.hiddenByGroup })
            } else {
                listOfNotNull(layer.kind.label, "Mask".takeIf { layer.mask != null || layer.paintedMask != null },
                    layer.blend.label, "${(layer.opacity * 100).roundToInt()}%", lock,
                    "Hidden by group".takeIf { row.hiddenByGroup })
            }.joinToString(" · ")
            val clip = (row.node as? ProLayerNode.Layer)?.clippingBase?.let(names::getValue)
            Row(
                Modifier.fillMaxWidth().padding(start = (row.depth * 10).dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    Modifier.weight(1f).heightIn(min = 48.dp).testTag(rowTag)
                        .background(if (chosen) Color(0xFF243C35) else Color.Transparent)
                        .then(selection).padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (grouping) Checkbox(checked = chosen, onCheckedChange = null, enabled = canToggle)
                    if (layer != null) thumbnail?.invoke(layer)
                    Column(Modifier.weight(1f)) {
                        Text(targetName, color = if (chosen) EditorMint else EditorWhite,
                            fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(summary, color = EditorMuted, fontSize = 11.sp)
                        if (clip != null) Text("Clipped to $clip", color = EditorMuted, fontSize = 11.sp)
                    }
                }
                if (!grouping && target is ProHierarchyTarget.Leaf && indexedLayer != null) {
                    TextButton(
                        onClick = { onVisibility(target) }, enabled = enabled && !row.locked,
                        modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp)
                            .testTag("pro-layer-visibility-${indexedLayer.index}")
                            .semantics {
                                contentDescription = (if (indexedLayer.value.visible) "Hide " else "Show ") +
                                    targetName
                                stateDescription = listOfNotNull(
                                    if (indexedLayer.value.visible) "Layer visibility on" else "Layer visibility off",
                                    "Hidden by group".takeIf { row.hiddenByGroup }
                                ).joinToString(" · ")
                            },
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Text(
                            if (row.hiddenByGroup) {
                                if (indexedLayer.value.visible) "Visibility on" else "Visibility off"
                            } else if (indexedLayer.value.visible) "Visible" else "Hidden",
                            color = EditorMuted
                        )
                    }
                }
            }
            HorizontalDivider()
        }
    }
}

private fun ProLayerTree.rowsTopFirst(): List<HierarchyRow> = buildList {
    fun addRows(nodes: List<ProLayerNode>, depth: Int, lockedByGroup: Boolean, hiddenByGroup: Boolean) {
        val siblings = nodes.map { it.id }
        val hiddenBases = nodes.filterIsInstance<ProLayerNode.Group>().filterNot { it.visible }.mapTo(mutableSetOf()) { it.id }
        for (node in nodes.asReversed()) {
            val clippedToHidden = node is ProLayerNode.Layer && node.clippingBase?.let { it in hiddenBases } == true
            add(HierarchyRow(node, depth, siblings, lockedByGroup, hiddenByGroup || clippedToHidden))
            if (node is ProLayerNode.Group) {
                addRows(node.children, depth + 1, lockedByGroup || node.locked, hiddenByGroup || !node.visible)
            }
        }
    }
    addRows(roots, 0, false, false)
}

private fun HierarchyRow.canToggle(chosen: Set<String>): Boolean = !locked && siblings.containsAll(chosen)

private fun canCreateGroup(tree: ProLayerTree, rows: List<HierarchyRow>, selection: Set<ProHierarchyTarget>): Boolean {
    if (selection.size < 2 || selection.any { target -> rows.none { it.target == target } }) return false
    val used = rows.mapTo(mutableSetOf()) { it.node.id }
    // Test the same immutable transaction without reserving or publishing a user ID.
    val unused = (1L..(used.size + 1L)).asSequence().map { UUID(0L, it).toString() }.first { it !in used }
    return tree.group(selection.mapTo(mutableSetOf()) { it.id }, unused, "Group") != null
}
