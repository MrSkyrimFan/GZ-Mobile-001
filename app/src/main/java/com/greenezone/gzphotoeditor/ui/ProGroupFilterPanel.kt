package com.greenezone.gzphotoeditor.ui

import androidx.compose.runtime.Composable
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProGroupMask
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.withGroupEffectMask

@Composable
internal fun ProGroupFilterPanel(
    document: ProDocument, group: ProLayerNode.Group, editor: ProGroupFilterEditor,
    available: Boolean, inspectionReady: Boolean, owns: () -> Boolean,
    commit: (ProDocument) -> Boolean, close: () -> Unit, failed: () -> Unit
) {
    val effect = group.effectStack?.effects?.singleOrNull { it.id == editor.effectId } ?: return
    val mask = editor.mask(document) ?: return
    fun update(replacement: ProGroupMask?) {
        if (!owns() || editor.drawing || editor.mask(document) !== mask) return
        val next = document.withGroupEffectMask(group.id, effect.id, mask, replacement) ?: return
        if (commit(next)) {
            if (replacement == null) close()
        } else failed()
    }
    ProEffectMaskPanel(
        effectName = effect.label, layerName = group.name, brush = editor.brush, view = editor.view,
        inspectionReady = inspectionReady, enabled = available && !editor.drawing,
        maskEnabled = mask.enabled, hasRefinedRange = false, canCopyRange = false, copyingRange = false,
        onCopyRange = {}, onView = { if (owns() && !editor.drawing) editor.view = it },
        onBrush = { if (owns() && !editor.drawing) editor.brush = it.copy(opacityPercent = 100) },
        onClose = { if (owns()) close() },
        onSetMaskEnabled = { update(mask.copy(enabled = it)) }, onRemove = { update(null) },
        groupOutput = true
    )
}
