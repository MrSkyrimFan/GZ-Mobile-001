package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.ProActionCapture
import com.greenezone.gzphotoeditor.editor.ProActionIssue
import com.greenezone.gzphotoeditor.editor.ProActionLibrary
import com.greenezone.gzphotoeditor.editor.ProActionLibraryEntry
import com.greenezone.gzphotoeditor.editor.ProActionPattern
import com.greenezone.gzphotoeditor.editor.ProActionPreflight
import com.greenezone.gzphotoeditor.editor.ProEffectAction
import com.greenezone.gzphotoeditor.editor.ProEffectActionMode
import com.greenezone.gzphotoeditor.editor.ProEffectActionPattern
import com.greenezone.gzphotoeditor.editor.ProEffectActionPlan
import com.greenezone.gzphotoeditor.editor.ProEffectActionTarget
import com.greenezone.gzphotoeditor.editor.ProGroupStrokeColor
import com.greenezone.gzphotoeditor.editor.ProEffectScope
import com.greenezone.gzphotoeditor.editor.ProGroupCompositing
import com.greenezone.gzphotoeditor.editor.ProGroupAppearanceActionPattern
import com.greenezone.gzphotoeditor.editor.ProGroupAppearanceTarget
import com.greenezone.gzphotoeditor.editor.ProGroupOpacityActionPattern
import com.greenezone.gzphotoeditor.editor.ProGroupVisibilityActionPattern
import com.greenezone.gzphotoeditor.editor.ProGroupVisibilityActionTarget
import com.greenezone.gzphotoeditor.editor.ProOpacityActionPattern
import com.greenezone.gzphotoeditor.editor.ProOpacityActionTarget
import com.greenezone.gzphotoeditor.editor.ProPhotoOpacityActionPattern
import com.greenezone.gzphotoeditor.editor.ProPhotoBlendActionPattern
import com.greenezone.gzphotoeditor.editor.ProPhotoBlendOpacityActionPattern
import com.greenezone.gzphotoeditor.editor.ProPhotoBlendOpacityTarget
import com.greenezone.gzphotoeditor.editor.ProPhotoAppearanceActionPattern
import com.greenezone.gzphotoeditor.editor.ProPhotoAppearanceTarget
import com.greenezone.gzphotoeditor.editor.ProBlendActionTarget
import com.greenezone.gzphotoeditor.editor.ProPhotoVisibilityActionPattern
import com.greenezone.gzphotoeditor.editor.ProPhotoVisibilityActionTarget

internal data class ProActionSaveDraft(
    val pattern: ProActionPattern, val name: String = "", val identity: Any = Any()
)

internal class ProActionRemoval(val action: ProEffectAction)

internal data class ProEffectActionDialogModel(
    val entries: List<ProActionLibraryEntry> = emptyList(),
    val selection: String? = null,
    val capture: ProActionCapture? = null,
    val opacityCapture: ProOpacityActionPattern? = null,
    val blendCapture: ProPhotoBlendActionPattern? = null,
    val appearanceCapture: ProPhotoAppearanceActionPattern? = null,
    val visibilityCapture: ProPhotoVisibilityActionPattern? = null,
    val targetNames: List<String> = emptyList(),
    val preflight: ProActionPreflight? = null,
    val saveDraft: ProActionSaveDraft? = null,
    val removal: ProActionRemoval? = null,
    val busy: Boolean = false,
    val error: String? = null,
    val mode: ProEffectActionMode = ProEffectActionMode.REPLACE,
    val groupTarget: Boolean = false,
    val groupVisibilityCapture: ProGroupVisibilityActionPattern? = null,
    val groupAppearanceCapture: ProGroupAppearanceActionPattern? = null,
    val blendOpacityCapture: ProPhotoBlendOpacityActionPattern? = null
) {
    val selected: ProActionLibraryEntry? get() = entries.firstOrNull { it.id == selection }
}

internal sealed interface ProEffectActionEvent {
    data class Select(val id: String) : ProEffectActionEvent
    data class SetMode(val mode: ProEffectActionMode) : ProEffectActionEvent
    data class StartSave(val pattern: ProActionPattern) : ProEffectActionEvent
    data class SetName(val identity: Any, val name: String) : ProEffectActionEvent
    data class Save(val draft: ProActionSaveDraft) : ProEffectActionEvent
    data class StartRemove(val displayed: ProEffectActionDialogModel, val action: ProEffectAction) : ProEffectActionEvent
    data class Remove(val request: ProActionRemoval) : ProEffectActionEvent
    data class CancelRemove(val request: ProActionRemoval) : ProEffectActionEvent
    data class CancelSave(val identity: Any) : ProEffectActionEvent
    data class Apply(val plan: ProEffectActionPlan) : ProEffectActionEvent
    data object Back : ProEffectActionEvent
}

@Composable
internal fun ProEffectActionDialog(
    model: ProEffectActionDialogModel,
    onEvent: (ProEffectActionEvent) -> Unit
) {
    val scroll = rememberScrollState()
    LaunchedEffect(model.selection, model.saveDraft != null, model.removal) {
        scroll.scrollTo(0)
    }
    val selection = model.selected
    val ready = (model.preflight as? ProActionPreflight.Ready)?.plan
    val draft = model.saveDraft
    val removal = model.removal
    val dismiss = removal?.let { ProEffectActionEvent.CancelRemove(it) }
        ?: draft?.let { ProEffectActionEvent.CancelSave(it.identity) } ?: ProEffectActionEvent.Back
    val title = when {
        draft?.pattern is ProGroupVisibilityActionPattern -> "Save group visibility action"
        draft?.pattern is ProGroupOpacityActionPattern -> "Save group opacity action"
        draft?.pattern is ProPhotoOpacityActionPattern -> "Save photo opacity action"
        draft?.pattern is ProPhotoBlendActionPattern -> "Save photo blend action"
        draft?.pattern is ProPhotoBlendOpacityActionPattern -> "Save blend and opacity action"
        draft?.pattern is ProPhotoAppearanceActionPattern -> "Save photo appearance action"
        draft?.pattern is ProGroupAppearanceActionPattern -> "Save group appearance action"
        draft?.pattern is ProPhotoVisibilityActionPattern -> "Save photo visibility action"
        draft != null -> "Save effect action"
        removal != null -> "Remove saved action"
        else -> "Saved actions"
    }
    AlertDialog(
        onDismissRequest = { if (!model.busy) onEvent(dismiss) },
        modifier = Modifier.testTag("pro-effect-actions-dialog"),
        title = { Text(title) },
        text = {
            Column(
                Modifier.heightIn(max = 368.dp).verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                model.error?.let { Text(it) }
                when {
                    draft != null -> {
                        Text(when (val pattern = draft.pattern) {
                            is ProGroupOpacityActionPattern -> if (pattern.compositing == ProGroupCompositing.ISOLATED)
                                "Group opacity · ${opacityLabel(pattern.opacity)}"
                                else "Pass through group opacity · ${opacityLabel(pattern.opacity)}"
                            is ProPhotoOpacityActionPattern -> "Photo opacity · ${opacityLabel(pattern.opacity)}"
                            is ProPhotoBlendActionPattern -> "Photo blend mode · ${pattern.blend.label}"
                            is ProPhotoBlendOpacityActionPattern ->
                                "Photo blend + opacity · ${pattern.blend.label} · ${opacityLabel(pattern.opacity)}"
                            is ProPhotoAppearanceActionPattern -> "Save the ordered effects, blend mode and opacity together."
                            is ProGroupAppearanceActionPattern -> "Save the group's ordered effects and opacity together."
                            is ProGroupVisibilityActionPattern -> "Group visibility · ${visibilityLabel(pattern.visible)}"
                            is ProPhotoVisibilityActionPattern -> "Photo visibility · ${visibilityLabel(pattern.visible)}"
                            is ProEffectActionPattern -> if (model.groupTarget)
                                "Save the group's ordered effects for use in other isolated groups."
                            else "Save the ordered effect settings for use in other compatible Pro documents."
                        })
                        OutlinedTextField(
                            value = draft.name,
                            onValueChange = { onEvent(ProEffectActionEvent.SetName(draft.identity, it.take(80))) },
                            enabled = !model.busy,
                            label = { Text("Action name") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("pro-effect-action-name")
                        )
                    }
                    removal != null -> Text("Remove ${removal.action.name} from Saved actions?")
                    else -> {
                        val targetLabel = when {
                            !model.groupTarget -> "Targets"
                            model.targetNames.size == 1 -> "Group"
                            else -> "Groups"
                        }
                        Text("$targetLabel · ${model.targetNames.joinToString(", ")}")
                        if (model.entries.size >= ProActionLibrary.MAX_ACTIONS) {
                            Text(
                                "Saved actions is full (${ProActionLibrary.MAX_ACTIONS}).",
                                modifier = Modifier.testTag("pro-effect-action-limit")
                            )
                            Text(
                                if (model.entries.any { it is ProActionLibraryEntry.Available })
                                    "Select an available action and use Remove saved action to make room. Your Pro document is kept."
                                else "All saved actions are unavailable. They are kept, and none can be removed here to free a slot.",
                                modifier = Modifier.testTag("pro-effect-action-limit-help")
                            )
                        }
                        if (model.capture != null) {
                            val capture = model.capture as? ProActionCapture.Ready
                            TextButton(
                                onClick = { capture?.let { onEvent(ProEffectActionEvent.StartSave(it.pattern)) } },
                                enabled = !model.busy && capture != null &&
                                    model.entries.size < ProActionLibrary.MAX_ACTIONS,
                                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-effect-action-save-open")
                            ) { Text("Save current stack…") }
                            if (model.capture is ProActionCapture.Declined) {
                                ProActionIssues(model.capture.message, model.capture.issues)
                            }
                        }
                        model.opacityCapture?.let { pattern ->
                            val target = if (pattern is ProGroupOpacityActionPattern) "group" else "photo"
                            TextButton(
                                onClick = { onEvent(ProEffectActionEvent.StartSave(pattern)) },
                                enabled = !model.busy && model.entries.size < ProActionLibrary.MAX_ACTIONS,
                                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-$target-opacity-action-save-open")
                            ) { Text(if (pattern is ProGroupOpacityActionPattern &&
                                pattern.compositing == ProGroupCompositing.PASS_THROUGH)
                                "Save Pass through group opacity…" else "Save $target opacity…") }
                        }
                        model.blendCapture?.let { pattern ->
                            TextButton(
                                onClick = { onEvent(ProEffectActionEvent.StartSave(pattern)) },
                                enabled = !model.busy && model.entries.size < ProActionLibrary.MAX_ACTIONS,
                                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-photo-blend-action-save-open")
                            ) { Text("Save photo blend mode…") }
                        }
                        model.blendOpacityCapture?.let { pattern ->
                            TextButton(
                                onClick = { onEvent(ProEffectActionEvent.StartSave(pattern)) },
                                enabled = !model.busy && model.entries.size < ProActionLibrary.MAX_ACTIONS,
                                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-photo-blend-opacity-action-save-open")
                            ) { Text("Save blend and opacity…") }
                        }
                        model.appearanceCapture?.let { pattern ->
                            TextButton(
                                onClick = { onEvent(ProEffectActionEvent.StartSave(pattern)) },
                                enabled = !model.busy && model.entries.size < ProActionLibrary.MAX_ACTIONS,
                                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-photo-appearance-action-save-open")
                            ) { Text("Save effects, blend and opacity…") }
                        }
                        model.groupAppearanceCapture?.let { pattern ->
                            TextButton(
                                onClick = { onEvent(ProEffectActionEvent.StartSave(pattern)) },
                                enabled = !model.busy && model.entries.size < ProActionLibrary.MAX_ACTIONS,
                                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-group-appearance-action-save-open")
                            ) { Text("Save effects and opacity…") }
                        }
                        model.visibilityCapture?.let { pattern ->
                            TextButton(
                                onClick = { onEvent(ProEffectActionEvent.StartSave(pattern)) },
                                enabled = !model.busy && model.entries.size < ProActionLibrary.MAX_ACTIONS,
                                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-photo-visibility-action-save-open")
                            ) { Text("Save photo visibility…") }
                        }
                        model.groupVisibilityCapture?.let { pattern ->
                            TextButton(
                                onClick = { onEvent(ProEffectActionEvent.StartSave(pattern)) },
                                enabled = !model.busy && model.entries.size < ProActionLibrary.MAX_ACTIONS,
                                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-group-visibility-action-save-open")
                            ) { Text("Save group visibility…") }
                        }
                        when (selection) {
                            is ProActionLibraryEntry.Available -> {
                                Text(selection.name)
                                when (val pattern = selection.action.pattern) {
                                    is ProGroupOpacityActionPattern ->
                                        Text("${pattern.compositingLabel} group opacity · ${opacityLabel(pattern.opacity)}")
                                    is ProPhotoOpacityActionPattern ->
                                        Text("Photo opacity · ${opacityLabel(pattern.opacity)}")
                                    is ProPhotoBlendActionPattern ->
                                        Text("Photo blend mode · ${pattern.blend.label}")
                                    is ProPhotoBlendOpacityActionPattern ->
                                        Text("Photo blend + opacity · ${pattern.blend.label} · ${opacityLabel(pattern.opacity)}")
                                    is ProPhotoAppearanceActionPattern ->
                                        Text("${pattern.effects.effects.size} effects · ${pattern.blend.label} · ${opacityLabel(pattern.opacity)}")
                                    is ProGroupVisibilityActionPattern ->
                                        Text("Group visibility · ${visibilityLabel(pattern.visible)}")
                                    is ProPhotoVisibilityActionPattern ->
                                        Text("Photo visibility · ${visibilityLabel(pattern.visible)}")
                                    is ProGroupAppearanceActionPattern -> {
                                        Text("Isolated group appearance · ${opacityLabel(pattern.opacity)}")
                                        OrderedEffectActionSummary(pattern.effects)
                                    }
                                    is ProEffectActionPattern -> OrderedEffectActionSummary(pattern)
                                }
                                ProEffectActionReview(model, selection.action.pattern, onEvent)
                                TextButton(
                                    onClick = { onEvent(ProEffectActionEvent.StartRemove(model, selection.action)) },
                                    enabled = !model.busy,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) { Text("Remove saved action…") }
                            }
                            is ProActionLibraryEntry.Unavailable -> {
                                Text(selection.reason)
                                Text(
                                    "This action cannot be applied. It remains in Saved actions; your Pro document is unchanged.",
                                    modifier = Modifier.testTag("pro-effect-action-unavailable-help")
                                )
                            }
                            null -> if (model.entries.isEmpty() && !model.busy) Text("No saved actions")
                        }
                        for (entry in model.entries) {
                            TextButton(
                                onClick = { onEvent(ProEffectActionEvent.Select(entry.id)) },
                                enabled = !model.busy,
                                modifier = Modifier.heightIn(min = 48.dp).semantics { selected = entry.id == model.selection }
                                    .testTag("pro-effect-action-${entry.id}")
                            ) { Text(entry.name) }
                        }
                        if (model.busy) Text("Reading saved actions…")
                    }
                }
            }
        },
        confirmButton = {
            when {
                draft != null -> TextButton(
                    onClick = { onEvent(ProEffectActionEvent.Save(draft)) },
                    enabled = !model.busy && ProEffectAction.actionName(draft.name) != null
                ) { Text("Save action") }
                removal != null -> TextButton(
                    onClick = { onEvent(ProEffectActionEvent.Remove(removal)) }, enabled = !model.busy
                ) { Text("Remove action") }
                selection is ProActionLibraryEntry.Available -> key(ready) {
                    TextButton(
                        onClick = { ready?.let { onEvent(ProEffectActionEvent.Apply(it)) } },
                        enabled = !model.busy && (ready?.changedCount ?: 0) > 0,
                        modifier = Modifier.testTag("pro-effect-action-apply")
                    ) { Text("Apply action") }
                }
            }
        },
        dismissButton = {
            key(draft?.identity, removal) {
                TextButton(onClick = { onEvent(dismiss) }, enabled = !model.busy) {
                    Text(if (draft != null || removal != null) "Cancel" else "Close")
                }
            }
        }
    )
}

@Composable
private fun OrderedEffectActionSummary(pattern: ProEffectActionPattern) {
    if (pattern.scope == ProEffectScope.GROUP_OUTPUT) Text("Isolated group effects")
    Text(pattern.effects.joinToString(" → ") { effect ->
        effect.label + if (effect.enabled) "" else " (off)"
    })
    for (effect in pattern.effects) {
        val shadowDistance = effect.shadowDistance
        if (shadowDistance != null) {
            val color = effect.shadowColor.takeUnless { it == ProGroupStrokeColor.BLACK }
            val description = "Offset shadow · $shadowDistance px offset · ${effect.shadowSoftness} px softness"
            Text(if (color == null) description else "$description · ${color.label}")
        }
        val strokeWidth = effect.strokeWidth
        if (strokeWidth != null) {
            val color = requireNotNull(effect.strokeColor)
            Text("Outer stroke · $strokeWidth px · ${color.label}")
        }
        val range = effect.brightnessRange ?: continue
        val softness = if (range.softness == 0) "" else ", softness ${range.softness}"
        Text("${effect.label} · ${range.channel.label} ${range.minimum}–${range.maximum}$softness")
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProEffectActionReview(
    model: ProEffectActionDialogModel,
    pattern: ProActionPattern,
    onEvent: (ProEffectActionEvent) -> Unit
) {
    if (pattern is ProEffectActionPattern) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = model.mode == ProEffectActionMode.REPLACE,
                onClick = { onEvent(ProEffectActionEvent.SetMode(ProEffectActionMode.REPLACE)) },
                enabled = !model.busy,
                label = { Text("Replace effects") },
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-effect-action-mode-replace")
            )
            FilterChip(
                selected = model.mode == ProEffectActionMode.APPEND,
                onClick = { onEvent(ProEffectActionEvent.SetMode(ProEffectActionMode.APPEND)) },
                enabled = !model.busy,
                label = { Text("Append effects") },
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-effect-action-mode-append")
            )
        }
        if (model.mode == ProEffectActionMode.APPEND) {
            Text("New effects run after existing effects. Existing effects and their masks are kept.")
        } else if (pattern.hasBrightnessRanges) {
            Text("Replacing effects also replaces their ranges.")
        }
    }
    when (val preflight = model.preflight) {
        is ProActionPreflight.Declined -> ProActionIssues(preflight.message, preflight.issues)
        is ProActionPreflight.Ready -> {
            val plan = preflight.plan
            when (pattern) {
                is ProOpacityActionPattern -> OpacityActionReview(plan, pattern)
                is ProPhotoBlendActionPattern -> {
                    Text(if (plan.changedCount == 0) "The selected photos already use this blend mode."
                        else "Set blend mode on ${plan.changedCount} of ${plan.targets.size} selected photos.")
                    for (target in plan.targets.filterIsInstance<ProBlendActionTarget>()) {
                        Text("${target.name} · ${target.existingBlend.label} → ${target.resultingBlend.label}")
                    }
                }
                is ProPhotoBlendOpacityActionPattern -> {
                    Text(if (plan.changedCount == 0) "The selected photos already use this blend mode and opacity."
                        else "Set blend and opacity on ${plan.changedCount} of ${plan.targets.size} selected photos.")
                    Text("Each photo keeps its own effects.")
                    for (target in plan.targets.filterIsInstance<ProPhotoBlendOpacityTarget>()) {
                        Text("${target.name} blend · ${target.blend.existingBlend.label} → ${target.blend.resultingBlend.label}")
                        Text("${target.name} opacity · ${opacityLabel(target.opacity.existingOpacity)} → " +
                            opacityLabel(target.opacity.resultingOpacity))
                    }
                }
                is ProPhotoAppearanceActionPattern -> {
                    Text(if (plan.changedCount == 0) "The selected photos already use these settings."
                        else "Apply effects, blend and opacity to ${plan.changedCount} of ${plan.targets.size} selected photos.")
                    for (target in plan.targets.filterIsInstance<ProPhotoAppearanceTarget>().filter { it.changes }) {
                        Text("${target.name} · ${target.effectTarget.existingCount} → ${target.effectTarget.resultingCount} effects")
                        Text("${target.blend.existingBlend.label} → ${target.blend.resultingBlend.label} · " +
                            "${opacityLabel(target.opacity.existingOpacity)} → ${opacityLabel(target.opacity.resultingOpacity)}")
                    }
                }
                is ProGroupAppearanceActionPattern -> {
                    Text(if (plan.changedCount == 0) "The selected groups already use these settings."
                        else "Apply ordered effects and opacity to ${plan.changedCount} of ${plan.targets.size} selected groups.")
                    for (target in plan.targets.filterIsInstance<ProGroupAppearanceTarget>()) {
                        Text("${target.name} · ${target.effectTarget.existingCount} → ${target.effectTarget.resultingCount} effects")
                        Text("${target.name} opacity · ${opacityLabel(target.opacity.existingOpacity)} → " +
                            opacityLabel(target.opacity.resultingOpacity))
                    }
                }
                is ProGroupVisibilityActionPattern -> {
                    Text(if (plan.changedCount == 0) "The selected groups already use this visibility."
                        else "Set visibility on ${plan.changedCount} of ${plan.targets.size} selected groups.")
                    for (target in plan.targets.filterIsInstance<ProGroupVisibilityActionTarget>()) {
                        Text("${target.name} · ${visibilityLabel(target.existingVisibility)} → " +
                            visibilityLabel(target.resultingVisibility))
                    }
                }
                is ProPhotoVisibilityActionPattern -> {
                    Text(if (plan.changedCount == 0) "The selected photos already use this visibility."
                        else "Set visibility on ${plan.changedCount} of ${plan.targets.size} selected photos.")
                    for (target in plan.targets.filterIsInstance<ProPhotoVisibilityActionTarget>()) {
                        Text("${target.name} · ${visibilityLabel(target.existingVisibility)} → " +
                            visibilityLabel(target.resultingVisibility))
                    }
                }
                is ProEffectActionPattern -> {
                    val targetType = if (model.groupTarget) "groups" else "layers"
                    val oneGroup = model.groupTarget && plan.targets.size == 1
                    if (plan.changedCount == 0) Text(if (oneGroup) "This group already uses these ordered effects."
                        else "These $targetType already use these ordered effects.")
                    else {
                        val verb = if (plan.mode == ProEffectActionMode.APPEND) "Append" else "Replace"
                        val link = if (plan.mode == ProEffectActionMode.APPEND) "to" else "on"
                        Text(if (oneGroup) "$verb ordered effects $link the selected group."
                            else "$verb ordered effects $link ${plan.changedCount} of ${plan.targets.size} selected $targetType.")
                        for (target in plan.targets.filterIsInstance<ProEffectActionTarget>().filter { it.changes }) {
                            Text("${target.name} · ${target.existingCount} → ${target.resultingCount} effects")
                        }
                    }
                }
            }
        }
        null -> Unit
    }
}

@Composable
private fun ProActionIssues(message: String, issues: List<ProActionIssue>) {
    Text(message)
    for (issue in issues) {
        issue.step?.let { step ->
            Text("${step.targetName} · Step ${step.number} · ${step.effectName}")
        }
        if (issue.message != message) Text(issue.message)
    }
}

@Composable
private fun OpacityActionReview(plan: ProEffectActionPlan, pattern: ProOpacityActionPattern) {
    val single = plan.targets.size == 1
    val group = pattern as? ProGroupOpacityActionPattern
    val targetName = when {
        group == null -> "photo"
        group.compositing == ProGroupCompositing.PASS_THROUGH -> "Pass through group"
        else -> "group"
    }
    Text(when {
        plan.changedCount == 0 && single -> "This $targetName already uses this opacity."
        plan.changedCount == 0 -> "These ${targetName}s already use this opacity."
        single -> "Set opacity on the selected $targetName."
        else -> "Set opacity on ${plan.changedCount} of ${plan.targets.size} selected ${targetName}s."
    })
    for (target in plan.targets.filterIsInstance<ProOpacityActionTarget>()) {
        Text("${target.name} · ${opacityLabel(target.existingOpacity)} → ${opacityLabel(target.resultingOpacity)}")
    }
}

private fun opacityLabel(value: Float): String =
    value.toString().toBigDecimal().movePointRight(2).stripTrailingZeros().toPlainString() + "%"

private fun visibilityLabel(visible: Boolean): String = if (visible) "Shown" else "Hidden"
