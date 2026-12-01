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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.ProActionCapture
import com.greenezone.gzphotoeditor.editor.ProActionLibrary
import com.greenezone.gzphotoeditor.editor.ProActionLibraryEntry
import com.greenezone.gzphotoeditor.editor.ProActionPreflight
import com.greenezone.gzphotoeditor.editor.ProEffectAction
import com.greenezone.gzphotoeditor.editor.ProEffectActionMode
import com.greenezone.gzphotoeditor.editor.ProEffectActionPlan
import com.greenezone.gzphotoeditor.editor.ProEffectScope

internal data class ProEffectActionDialogModel(
    val entries: List<ProActionLibraryEntry> = emptyList(),
    val selection: String? = null,
    val capture: ProActionCapture? = null,
    val targetNames: List<String> = emptyList(),
    val preflight: ProActionPreflight? = null,
    val requestedName: String? = null,
    val confirmRemove: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null,
    val mode: ProEffectActionMode = ProEffectActionMode.REPLACE,
    val groupTarget: Boolean = false
) {
    val selected: ProActionLibraryEntry? get() = entries.firstOrNull { it.id == selection }
}

internal sealed interface ProEffectActionEvent {
    data class Select(val id: String) : ProEffectActionEvent
    data class SetMode(val mode: ProEffectActionMode) : ProEffectActionEvent
    data class SetName(val name: String) : ProEffectActionEvent
    data object StartSave : ProEffectActionEvent
    data object Save : ProEffectActionEvent
    data object StartRemove : ProEffectActionEvent
    data object Remove : ProEffectActionEvent
    data class Apply(val plan: ProEffectActionPlan) : ProEffectActionEvent
    data object Back : ProEffectActionEvent
}

@Composable
internal fun ProEffectActionDialog(
    model: ProEffectActionDialogModel,
    onEvent: (ProEffectActionEvent) -> Unit
) {
    val scroll = rememberScrollState()
    LaunchedEffect(model.selection, model.requestedName != null, model.confirmRemove) {
        scroll.scrollTo(0)
    }
    val selection = model.selected
    val ready = (model.preflight as? ProActionPreflight.Ready)?.plan
    val name = model.requestedName
    val title = when {
        name != null -> "Save effect action"
        model.confirmRemove -> "Remove saved action"
        else -> "Saved actions"
    }
    AlertDialog(
        onDismissRequest = { if (!model.busy) onEvent(ProEffectActionEvent.Back) },
        modifier = Modifier.testTag("pro-effect-actions-dialog"),
        title = { Text(title) },
        text = {
            Column(
                Modifier.heightIn(max = 368.dp).verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                model.error?.let { Text(it) }
                when {
                    name != null -> {
                        Text(if (model.groupTarget) "Save the group's ordered point effects for use in other isolated groups."
                            else "Save the ordered effect settings for use in other compatible Pro documents.")
                        OutlinedTextField(
                            value = name,
                            onValueChange = { onEvent(ProEffectActionEvent.SetName(it.take(80))) },
                            enabled = !model.busy,
                            label = { Text("Action name") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("pro-effect-action-name")
                        )
                    }
                    model.confirmRemove && selection != null -> {
                        Text("Remove ${selection.name} from Saved actions?")
                    }
                    else -> {
                        val targetLabel = when {
                            !model.groupTarget -> "Targets"
                            model.targetNames.size == 1 -> "Group"
                            else -> "Groups"
                        }
                        Text("$targetLabel · ${model.targetNames.joinToString(", ")}")
                        if (model.capture != null) {
                            TextButton(
                                onClick = { onEvent(ProEffectActionEvent.StartSave) },
                                enabled = !model.busy && model.capture is ProActionCapture.Ready &&
                                    model.entries.size < ProActionLibrary.MAX_ACTIONS,
                                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-effect-action-save-open")
                            ) { Text("Save current stack…") }
                            if (model.capture is ProActionCapture.Declined) Text(model.capture.message)
                        }
                        when (selection) {
                            is ProActionLibraryEntry.Available -> {
                                Text(selection.name)
                                if (selection.action.pattern.scope == ProEffectScope.GROUP_OUTPUT) Text("Isolated group effects")
                                Text(selection.action.pattern.effects.joinToString(" → ") { effect ->
                                    effect.kind.label + if (effect.enabled) "" else " (off)"
                                })
                                for (effect in selection.action.pattern.effects) {
                                    val range = effect.brightnessRange ?: continue
                                    val softness = if (range.softness == 0) "" else ", softness ${range.softness}"
                                    Text("${effect.kind.label} · ${range.channel.label} ${range.minimum}–${range.maximum}$softness")
                                }
                                ProEffectActionReview(model, onEvent)
                                TextButton(
                                    onClick = { onEvent(ProEffectActionEvent.StartRemove) },
                                    enabled = !model.busy,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) { Text("Remove saved action…") }
                            }
                            is ProActionLibraryEntry.Unavailable -> Text(selection.reason)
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
                name != null -> TextButton(
                    onClick = { onEvent(ProEffectActionEvent.Save) },
                    enabled = !model.busy && ProEffectAction.actionName(name) != null
                ) { Text("Save action") }
                model.confirmRemove -> TextButton(
                    onClick = { onEvent(ProEffectActionEvent.Remove) }, enabled = !model.busy
                ) { Text("Remove action") }
                selection is ProActionLibraryEntry.Available -> TextButton(
                    onClick = { ready?.let { onEvent(ProEffectActionEvent.Apply(it)) } },
                    enabled = !model.busy && (ready?.changedCount ?: 0) > 0,
                    modifier = Modifier.testTag("pro-effect-action-apply")
                ) { Text("Apply action") }
            }
        },
        dismissButton = {
            TextButton(onClick = { onEvent(ProEffectActionEvent.Back) }, enabled = !model.busy) {
                Text(if (name != null || model.confirmRemove) "Cancel" else "Close")
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProEffectActionReview(model: ProEffectActionDialogModel, onEvent: (ProEffectActionEvent) -> Unit) {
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
    } else if ((model.selected as? ProActionLibraryEntry.Available)?.action?.pattern?.hasBrightnessRanges == true) {
        Text("Replacing effects also replaces their ranges.")
    }
    when (val preflight = model.preflight) {
        is ProActionPreflight.Declined -> Text(preflight.message)
        is ProActionPreflight.Ready -> {
            val plan = preflight.plan
            val targetType = if (model.groupTarget) "groups" else "layers"
            val oneGroup = model.groupTarget && plan.targets.size == 1
            if (plan.changedCount == 0) Text(if (oneGroup) "This group already uses these ordered effects."
                else "These $targetType already use these ordered effects.")
            else {
                val verb = if (plan.mode == ProEffectActionMode.APPEND) "Append" else "Replace"
                val link = if (plan.mode == ProEffectActionMode.APPEND) "to" else "on"
                Text(if (oneGroup) "$verb ordered effects $link the selected group."
                    else "$verb ordered effects $link ${plan.changedCount} of ${plan.targets.size} selected $targetType.")
                for (target in plan.targets.filter { it.changes }) {
                    Text("${target.name} · ${target.existingCount} → ${target.resultingCount} effects")
                }
            }
        }
        null -> Unit
    }
}
