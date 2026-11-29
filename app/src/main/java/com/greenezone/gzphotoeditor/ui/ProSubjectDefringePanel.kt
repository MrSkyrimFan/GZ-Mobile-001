package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.ProSubjectDefringe
import kotlin.math.roundToInt

internal sealed interface ProSubjectDefringeEvent {
    data class Radius(val pixels: Int) : ProSubjectDefringeEvent
    data class Strength(val percent: Int) : ProSubjectDefringeEvent
    data class Preview(val after: Boolean) : ProSubjectDefringeEvent
    data object Remove : ProSubjectDefringeEvent
    data object Apply : ProSubjectDefringeEvent
    data object Cancel : ProSubjectDefringeEvent
}

@Composable
internal fun ProOpenSubjectDefringe(enabled: Boolean, onOpen: () -> Unit) {
    TextButton(enabled = enabled, onClick = onOpen,
        modifier = Modifier.heightIn(min = 48.dp).testTag("pro-subject-defringe-open")) {
        Text("Defringe…")
    }
}

@Composable
internal fun ProSubjectDefringePanel(
    layerName: String,
    settings: ProSubjectDefringe?,
    after: Boolean,
    ready: Boolean,
    changed: Boolean,
    enabled: Boolean,
    onEvent: (ProSubjectDefringeEvent) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
        Text("Defringe · " + layerName, style = MaterialTheme.typography.titleSmall)
        Text("Reduces color spill along soft subject edges. Paint the mask to change the edge shape.",
            style = MaterialTheme.typography.bodySmall)
        val values = settings ?: ProSubjectDefringe()
        Text("Radius · " + values.radiusPx + " source px")
        Slider(values.radiusPx.toFloat(), { onEvent(ProSubjectDefringeEvent.Radius(it.roundToInt())) },
            enabled = enabled, valueRange = 1f..ProSubjectDefringe.MAX_RADIUS_PX.toFloat(),
            steps = ProSubjectDefringe.MAX_RADIUS_PX - 2,
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-subject-defringe-radius").semantics {
                contentDescription = "Defringe radius in source pixels"
            })
        Text("Strength · " + values.strength + "%")
        Slider(values.strength.toFloat(), { onEvent(ProSubjectDefringeEvent.Strength(it.roundToInt())) },
            enabled = enabled, valueRange = 1f..ProSubjectDefringe.MAX_STRENGTH.toFloat(),
            steps = ProSubjectDefringe.MAX_STRENGTH - 2,
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-subject-defringe-strength").semantics {
                contentDescription = "Defringe strength"
            })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !after, onClick = { onEvent(ProSubjectDefringeEvent.Preview(false)) },
                enabled = enabled, label = { Text("Before") }, modifier = Modifier.heightIn(min = 48.dp)
                    .testTag("pro-subject-defringe-before"))
            FilterChip(selected = after, onClick = { onEvent(ProSubjectDefringeEvent.Preview(true)) },
                enabled = enabled, label = { Text("After") }, modifier = Modifier.heightIn(min = 48.dp)
                    .testTag("pro-subject-defringe-after"))
        }
        if (settings == null) {
            Text("Edge cleanup is off.", style = MaterialTheme.typography.bodySmall)
        } else {
            TextButton(enabled = enabled, onClick = { onEvent(ProSubjectDefringeEvent.Remove) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-subject-defringe-remove")) {
                Text("Remove cleanup")
            }
        }
        Button(enabled = enabled && changed && ready, onClick = { onEvent(ProSubjectDefringeEvent.Apply) },
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-subject-defringe-apply")) {
            Text("Apply defringe")
        }
        TextButton(onClick = { onEvent(ProSubjectDefringeEvent.Cancel) },
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-subject-defringe-cancel")) {
            Text("Cancel")
        }
    }
}
