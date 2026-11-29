package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.GifCaptionPlacement
import com.greenezone.gzphotoeditor.editor.GifTimedCaption
import com.greenezone.gzphotoeditor.editor.GifTimedCaptions
import java.math.BigDecimal
import java.util.UUID

private data class GifCaptionDraft(
    val id: String,
    val text: String,
    val start: String,
    val end: String,
    val placement: GifCaptionPlacement
)

@Composable
internal fun GifTimedCaptionDeck(
    track: GifTimedCaptions?,
    duration: Long,
    enabled: Boolean,
    onCommit: (GifTimedCaptions?) -> Unit,
    onInspect: (GifTimedCaption) -> Unit
) {
    var draft by remember(track) { mutableStateOf<GifCaptionDraft?>(null) }
    val items = track?.items.orEmpty()
    TextButton(enabled = enabled && duration >= 2 && items.size < GifTimedCaptions.LIMIT, onClick = {
        val end = duration.coerceAtMost(GifTimedCaption.MAX_TIME)
        val after = items.lastOrNull()?.end?.takeIf { it + 2 <= end } ?: 0L
        draft = GifCaptionDraft(UUID.randomUUID().toString(), "", seconds(after),
            seconds((after + 100).coerceAtMost(end)), GifCaptionPlacement.BOTTOM)
    }, modifier = Modifier.testTag("gif-add-timed-caption")) {
        Text("Add timed caption")
    }
    for (item in items) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(item.text, maxLines = 1, modifier = Modifier.weight(1f))
            TextButton(enabled = enabled && item.start < duration, onClick = { onInspect(item) }) {
                Text("Preview")
            }
            TextButton(enabled = enabled, onClick = {
                draft = GifCaptionDraft(item.id, item.text, seconds(item.start), seconds(item.end), item.placement)
            }) { Text("Edit") }
        }
    }
    val current = draft ?: return
    val cue = try {
        GifTimedCaption(current.id, current.text.trim(), parseSeconds(current.start), parseSeconds(current.end),
            current.placement)
    } catch (_: IllegalArgumentException) {
        null
    }
    val next = cue?.let { authored ->
        runCatching {
            GifTimedCaptions((items.filterNot { it.id == authored.id } + authored).sortedBy { it.start })
        }.getOrNull()
    }
    val removing = items.any { it.id == current.id }
    AlertDialog(
        onDismissRequest = { draft = null },
        title = { Text(if (removing) "Edit timed caption" else "Timed caption") },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedTextField(current.text, { draft = current.copy(text = it.take(GifTimedCaption.MAX_TEXT)) },
                    modifier = Modifier.fillMaxWidth().testTag("gif-timed-caption-text"),
                    singleLine = true, label = { Text("Caption text") })
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(current.start, { draft = current.copy(start = it.take(9)) },
                        modifier = Modifier.weight(1f).testTag("gif-timed-caption-start"),
                        singleLine = true, label = { Text("Start (s)") })
                    OutlinedTextField(current.end, { draft = current.copy(end = it.take(9)) },
                        modifier = Modifier.weight(1f).testTag("gif-timed-caption-end"),
                        singleLine = true, label = { Text("End (s)") })
                }
                GifOptions {
                    GifCaptionPlacement.entries.forEach { placement ->
                        val label = when (placement) {
                            GifCaptionPlacement.TOP -> "Top"
                            GifCaptionPlacement.CENTER -> "Center"
                            GifCaptionPlacement.BOTTOM -> "Bottom"
                        }
                        DockChip(label, current.placement == placement, enabled) {
                            draft = current.copy(placement = placement)
                        }
                    }
                }
                if (cue != null && next == null) Text("Captions must have separate time ranges.",
                    color = MaterialTheme.colorScheme.error)
                if (removing) TextButton(enabled = enabled, onClick = {
                    val left = items.filterNot { it.id == current.id }
                    onCommit(left.takeIf { it.isNotEmpty() }?.let(::GifTimedCaptions))
                    draft = null
                }) { Text("Remove timed caption") }
            }
        },
        confirmButton = {
            TextButton(enabled = enabled && next != null, onClick = {
                next?.let(onCommit)
                draft = null
            }, modifier = Modifier.testTag("gif-timed-caption-apply")) { Text("Apply caption") }
        },
        dismissButton = { TextButton(onClick = { draft = null }) { Text("Cancel") } }
    )
}

private val decimalSeconds = Regex("[0-9]{1,5}(\\.[0-9]{1,2})?")

private fun parseSeconds(value: String): Long {
    require(decimalSeconds.matches(value.trim()))
    return BigDecimal(value.trim()).movePointRight(2).longValueExact()
}

private fun seconds(ticks: Long): String = BigDecimal.valueOf(ticks, 2).stripTrailingZeros().toPlainString()
