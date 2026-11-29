package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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

internal data class ProEffectActionDialogModel(
    val entries: List<ProActionLibraryEntry> = emptyList(),
    val selection: String? = null,
    val capture: ProActionCapture? = null,
    val targetNames: List<String> = emptyList(),
    val preflight: ProActionPreflight? = null,
    val requestedName: String? = null,
    val confirmRemove: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null
) {
    val selected: ProActionLibraryEntry? get() = entries.firstOrNull { it.id == selection }
}

internal sealed interface ProEffectActionEvent {
    data class Select(val id: String) : ProEffectActionEvent
    data class SetName(val name: String) : ProEffectActionEvent
    data object StartSave : ProEffectActionEvent
    data object Save : ProEffectActionEvent
    data object StartRemove : ProEffectActionEvent
    data object Remove : ProEffectActionEvent
    data object Apply : ProEffectActionEvent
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
                        Text("Save the ordered effect settings for use in other compatible Pro documents.")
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
                        Text("Targets · " + model.targetNames.joinToString(", "))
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
                                Text(selection.action.pattern.effects.joinToString(" → ") { effect ->
                                    effect.kind.label + if (effect.enabled) "" else " (off)"
                                })
                                when (val preflight = model.preflight) {
                                    is ProActionPreflight.Declined -> Text(preflight.message)
                                    is ProActionPreflight.Ready -> {
                                        if (preflight.plan.changedCount == 0) Text("These layers already use these ordered effects.")
                                        else {
                                            Text("Replace ordered effects on ${preflight.plan.changedCount} of ${preflight.plan.targets.size} selected layers.")
                                            for (target in preflight.plan.targets.filter { it.changes }) {
                                                Text("${target.name} · ${target.existingCount} → ${selection.action.pattern.effects.size} effects")
                                            }
                                        }
                                    }
                                    null -> Unit
                                }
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
                    onClick = { onEvent(ProEffectActionEvent.Apply) }, enabled = !model.busy && (ready?.changedCount ?: 0) > 0,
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
