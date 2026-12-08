package com.greenezone.gzphotoeditor.ui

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
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProGroupMask
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.withGroupEffectMask
import java.util.concurrent.atomic.AtomicBoolean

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
    var positionRequest by remember(editor) { mutableStateOf<ProGroupMask?>(null) }
    DisposableEffect(mounted) { onDispose { mounted.set(false) } }
    fun ownsCaptured(): Boolean = mounted.get() && liveAvailable && owns() && !editor.drawing &&
        liveDocument === document && liveMask === mask && editor.mask(document) === mask
    fun canAct(): Boolean = positionRequest == null && ownsCaptured()
    fun update(replacement: ProGroupMask?) {
        if (!canAct()) return
        val next = document.withGroupEffectMask(group.id, effect.id, mask, replacement) ?: return
        if (commit(next)) {
            if (replacement == null) close()
        } else failed()
    }
    ProEffectMaskPanel(
        effectName = effect.label, layerName = group.name, brush = editor.brush, view = editor.view,
        inspectionReady = inspectionReady, enabled = available && !editor.drawing && positionRequest == null,
        maskEnabled = mask.enabled, hasRefinedRange = false, canCopyRange = false, copyingRange = false,
        onCopyRange = {}, onView = { if (canAct()) editor.view = it },
        onBrush = { if (canAct()) editor.brush = it.copy(opacityPercent = 100) },
        onClose = { if (canAct()) close() },
        onSetMaskEnabled = { update(mask.copy(enabled = it)) }, onRemove = { update(null) },
        groupOutput = true, groupMaskLinked = mask.placement.linked,
        extraMaskActions = {
            FlowRow(Modifier.fillMaxWidth()) {
                TextButton(
                    enabled = available && !editor.drawing && positionRequest == null,
                    onClick = { update(mask.copy(placement = mask.placement.copy(linked = !mask.placement.linked))) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pro-effect-mask-link")
                ) { Text(if (mask.placement.linked) "Unlink effect mask" else "Link effect mask") }
                TextButton(
                    enabled = available && !editor.drawing && positionRequest == null,
                    onClick = { if (canAct()) positionRequest = mask },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pro-effect-mask-position")
                ) { Text("Position effect mask…") }
            }
        }
    )
    val request = positionRequest
    if (request != null && request === mask && available && !editor.drawing && owns()) {
        key(request) {
            fun dismiss() { if (positionRequest === request) positionRequest = null }
            DisposableEffect(request) { onDispose { dismiss() } }
            GroupMaskPositionDialog(
                request, baseOnly = false, onDismiss = ::dismiss,
                title = "Position effect mask", tagPrefix = "pro-effect-mask-"
            ) { left, top, scale, rotation ->
                if (positionRequest === request && ownsCaptured()) {
                    dismiss()
                    val placed = request.copy(placement = request.placement.copy(
                        x = left / request.artboard.width, y = top / request.artboard.height,
                        scalePercent = scale, rotationHundredths = rotation
                    ))
                    update(placed)
                }
            }
        }
    }
}
