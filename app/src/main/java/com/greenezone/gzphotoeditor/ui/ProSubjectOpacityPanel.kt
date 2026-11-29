package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

internal sealed interface ProSubjectOpacityEvent {
    data class Amount(val percent: Int) : ProSubjectOpacityEvent
    data class Preview(val after: Boolean) : ProSubjectOpacityEvent
    data object Apply : ProSubjectOpacityEvent
    data object Cancel : ProSubjectOpacityEvent
}

@Composable
internal fun ProOpenSubjectOpacity(enabled: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp).testTag("pro-subject-opacity-open")) {
        Text("Translucent detail")
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProSubjectOpacityPanel(
    name: String, amount: Int, after: Boolean, ready: Boolean, changed: Boolean, enabled: Boolean,
    onEvent: (ProSubjectOpacityEvent) -> Unit
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("pro-subject-opacity-panel")) {
        Text("Translucent detail · $name", color = EditorWhite, fontSize = 15.sp)
        FlowRow(Modifier.fillMaxWidth()) {
            TextButton(onClick = { onEvent(ProSubjectOpacityEvent.Cancel) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-subject-opacity-cancel")) { Text("Cancel") }
            TextButton(onClick = { onEvent(ProSubjectOpacityEvent.Apply) },
                enabled = enabled && ready && changed && after,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-subject-opacity-apply")) { Text("Apply detail") }
            TextButton(onClick = { onEvent(ProSubjectOpacityEvent.Amount(0)) }, enabled = enabled && amount != 0,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-subject-opacity-reset")) { Text("Reset detail") }
        }
        FlowRow(Modifier.fillMaxWidth()) {
            FilterChip(selected = !after, enabled = enabled, onClick = { onEvent(ProSubjectOpacityEvent.Preview(false)) },
                label = { Text("Before") }, modifier = Modifier.heightIn(min = 48.dp).testTag("pro-subject-opacity-before"))
            FilterChip(selected = after, enabled = enabled, onClick = { onEvent(ProSubjectOpacityEvent.Preview(true)) },
                label = { Text("After") }, modifier = Modifier.heightIn(min = 48.dp).testTag("pro-subject-opacity-after"))
        }
        Text(if (ready) "Positive restores partly visible detail. Negative suppresses it."
            else "Rendering detail preview…", color = EditorMuted, fontSize = 13.sp,
            modifier = Modifier.testTag("pro-subject-opacity-status"))
        val prefix = if (amount > 0) "+" else ""
        Text("Detail opacity · $prefix$amount%", color = EditorWhite, fontSize = 13.sp)
        Slider(amount.toFloat(), { onEvent(ProSubjectOpacityEvent.Amount(it.roundToInt())) }, enabled = enabled,
            valueRange = -100f..100f,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("pro-subject-opacity-amount")
                .semantics { contentDescription = "Detail opacity" })
    }
}
