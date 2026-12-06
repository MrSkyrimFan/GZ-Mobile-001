package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.ProAdvancedTransformValue
import com.greenezone.gzphotoeditor.editor.ProPrecisionTransform

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProAdvancedTransformValueDialog(
    base: ProPrecisionTransform, allowPerspective: Boolean, enabled: Boolean,
    onSet: (ProPrecisionTransform) -> Boolean, perspectiveOnly: Boolean = false, onDismiss: () -> Unit
) {
    val fields = ProAdvancedTransformValue.entries.filter {
        if (perspectiveOnly) it.isPerspective else allowPerspective || !it.isPerspective
    }
    var field by remember(base, perspectiveOnly) { mutableStateOf(fields.first()) }
    var raw by remember(base) { mutableStateOf(field.currentPercent(base)) }
    var rejected by remember(base) { mutableStateOf(false) }
    val currentField = field
    val currentInput = raw
    val parsed = currentField.parsePercent(currentInput)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Exact transform value") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (choice in fields) {
                        FilterChip(selected = field == choice, onClick = {
                            if (field != choice) {
                                field = choice
                                raw = choice.currentPercent(base)
                                rejected = false
                            }
                        }, label = { Text(choice.label) }, enabled = enabled,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-advanced-exact-axis-${choice.tag}"))
                    }
                }
                OutlinedTextField(raw, { value ->
                    if (value.length <= 28) {
                        raw = value
                        rejected = false
                    }
                }, label = { Text("${field.label} percent") }, suffix = { Text("%") },
                    singleLine = true, enabled = enabled,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    isError = rejected || parsed == null && raw.isNotBlank(),
                    modifier = Modifier.fillMaxWidth().testTag("pro-advanced-exact-value"))
                if (field.allowsNegative) {
                    TextButton(enabled = enabled, onClick = {
                        raw = when {
                            raw.startsWith('-') -> raw.drop(1)
                            raw.startsWith('+') -> "-" + raw.drop(1)
                            raw.length < 28 -> "-$raw"
                            else -> raw
                        }
                        rejected = false
                    }, modifier = Modifier.heightIn(min = 48.dp).testTag("pro-advanced-exact-sign")) {
                        Text("Change sign")
                    }
                }
                Text("${field.rangeLabel}. Use a point or comma for decimals. Omit digit grouping.")
                if (rejected) Text("This value cannot be applied to the current layer or path.",
                    color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(enabled = enabled && parsed != null, onClick = {
                if (parsed != null && field == currentField && raw == currentInput) {
                    rejected = !onSet(currentField.update(base, parsed))
                }
            }, modifier = Modifier.heightIn(min = 48.dp).testTag("pro-advanced-exact-set")) {
                Text("Set value")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)
                .testTag("pro-advanced-exact-cancel")) { Text("Cancel") }
        }
    )
}
