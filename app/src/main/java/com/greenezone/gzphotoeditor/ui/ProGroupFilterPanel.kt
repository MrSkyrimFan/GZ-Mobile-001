package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProGroupMask
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.withGroupEffectMask
import java.util.concurrent.atomic.AtomicBoolean

private class GroupFilterEdit(val mask: ProGroupMask, val edit: GroupMaskEdit)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProGroupFilterPanel(
    document: ProDocument, group: ProLayerNode.Group, editor: ProGroupFilterEditor,
    available: Boolean, inspectionReady: Boolean, owns: () -> Boolean,
    commit: (ProDocument) -> Boolean, close: () -> Unit, failed: () -> Unit
) {
    val effect = group.effectStack?.effects?.singleOrNull { it.id == editor.effectId } ?: return
    val mask = editor.mask(document) ?: return
    val liveDocument by rememberUpdatedState(document)
    val liveMask by rememberUpdatedState(mask)
    val liveAvailable by rememberUpdatedState(available)
    val mounted = remember(editor) { AtomicBoolean(true) }
    var editRequest by remember(editor) { mutableStateOf<GroupFilterEdit?>(null) }
    var selectionPicker by remember(editor, mask) { mutableStateOf<Any?>(null) }
    val shownPicker = selectionPicker
    DisposableEffect(mounted) { onDispose { mounted.set(false) } }
    fun ownsCaptured(): Boolean = mounted.get() && liveAvailable && owns() && !editor.drawing &&
        liveDocument === document && liveMask === mask && editor.mask(document) === mask
    fun canAct(): Boolean = editRequest == null && ownsCaptured()
    fun update(replacement: ProGroupMask?) {
        if (!canAct()) return
        val next = document.withGroupEffectMask(group.id, effect.id, mask, replacement) ?: return
        if (commit(next)) {
            if (replacement == null) close()
        } else failed()
    }
    ProEffectMaskPanel(
        effectName = effect.label, layerName = group.name, brush = editor.brush, view = editor.view,
        inspectionReady = inspectionReady, enabled = available && !editor.drawing && editRequest == null,
        maskEnabled = mask.enabled, hasRefinedRange = false, canCopyRange = false, copyingRange = false,
        onCopyRange = {}, onView = { if (canAct()) editor.view = it },
        onBrush = { if (canAct()) editor.brush = it.copy(opacityPercent = 100) },
        onClose = { if (canAct()) close() },
        onSetMaskEnabled = { update(mask.copy(enabled = it)) }, onRemove = { update(null) },
        groupOutput = true, groupMaskLinked = mask.placement.linked,
        extraMaskActions = {
            FlowRow(Modifier.fillMaxWidth()) {
                TextButton(
                    enabled = available && !editor.drawing && editRequest == null,
                    onClick = { update(mask.copy(placement = mask.placement.copy(linked = !mask.placement.linked))) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pro-effect-mask-link")
                ) { Text(if (mask.placement.linked) "Unlink effect mask" else "Link effect mask") }
                TextButton(
                    enabled = available && !editor.drawing && editRequest == null,
                    onClick = { if (canAct()) editRequest = GroupFilterEdit(mask, GroupMaskEdit.POSITION) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pro-effect-mask-position")
                ) { Text("Position effect mask…") }
                if (document.savedSelections.channels.isNotEmpty()) {
                    TextButton(
                        enabled = available && !editor.drawing && editRequest == null,
                        onClick = {
                            if (canAct() && selectionPicker === shownPicker) {
                                selectionPicker = if (shownPicker == null) Any() else null
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("pro-effect-mask-channels")
                    ) { Text(if (shownPicker == null) "Use saved selection" else "Hide saved selections") }
                }
                if (mask.selection != null) {
                    TextButton(enabled = available && !editor.drawing && editRequest == null,
                        onClick = { update(mask.copy(selection = null)) },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("pro-effect-mask-clear-selection")
                    ) { Text("Clear selection base") }
                    for (edit in GroupMaskEdit.entries) {
                        val step = edit.step ?: continue
                        if (mask.editableEdgeRadius(step) != null) {
                            TextButton(enabled = available && !editor.drawing && editRequest == null,
                                onClick = { if (canAct()) editRequest = GroupFilterEdit(mask, edit) },
                                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-effect-mask-" + edit.action)
                            ) { Text("${edit.label} effect mask…") }
                        }
                    }
                }
            }
            if (mask.selection != null) {
                Text("Base · Independent saved selection", color = EditorMuted, fontSize = 13.sp)
            }
            if (shownPicker != null) {
                DisposableEffect(shownPicker) {
                    onDispose { if (selectionPicker === shownPicker) selectionPicker = null }
                }
                Column(Modifier.fillMaxWidth().testTag("pro-effect-mask-channel-list")) {
                    for (channel in document.savedSelections.channels) key(channel.id) {
                        TextButton(enabled = available && !editor.drawing && editRequest == null,
                            onClick = {
                                if (selectionPicker === shownPicker && canAct() &&
                                    liveDocument.savedSelections.channels.any { it === channel }) {
                                    selectionPicker = null
                                    update(mask.copy(selection = channel.selection))
                                }
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .testTag("pro-effect-mask-channel-" + channel.id)
                        ) { Text(channel.name, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                    }
                }
            }
        }
    )
    val request = editRequest
    if (request != null && request.mask === mask && available && !editor.drawing && owns()) {
        key(request) {
            fun dismiss() { if (editRequest === request) editRequest = null }
            fun canApply() = editRequest === request && ownsCaptured()
            DisposableEffect(request) { onDispose { dismiss() } }
            when (request.edit) {
                GroupMaskEdit.POSITION -> GroupMaskPositionDialog(
                    request.mask, baseOnly = false, onDismiss = ::dismiss,
                    title = "Position effect mask", tagPrefix = "pro-effect-mask-"
                ) { left, top, scale, rotation ->
                    if (canApply()) {
                        dismiss()
                        val placed = request.mask.copy(placement = request.mask.placement.copy(
                            x = left / request.mask.artboard.width, y = top / request.mask.artboard.height,
                            scalePercent = scale, rotationHundredths = rotation
                        ))
                        update(placed)
                    }
                }
                GroupMaskEdit.FEATHER, GroupMaskEdit.GROW, GroupMaskEdit.SHRINK -> {
                    val step = requireNotNull(request.edit.step)
                    GroupMaskRefinementDialog(request.edit,
                        originalRadius = requireNotNull(request.mask.editableEdgeRadius(step)), onDismiss = ::dismiss,
                        title = "${request.edit.label} effect mask", tagPrefix = "pro-effect-mask-"
                    ) { radius ->
                        if (canApply()) {
                            dismiss()
                            update(request.mask.withEdgeRefinement(step, radius))
                        }
                    }
                }
                GroupMaskEdit.BASE_POSITION -> Unit
            }
        }
    }
}
