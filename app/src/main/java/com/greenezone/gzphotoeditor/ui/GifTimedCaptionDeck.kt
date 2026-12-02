package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.GifCaptionAppearanceKey
import com.greenezone.gzphotoeditor.editor.GifCaptionAppearanceKeys
import com.greenezone.gzphotoeditor.editor.GifCaptionPlacement
import com.greenezone.gzphotoeditor.editor.GifCaptionSchedule
import com.greenezone.gzphotoeditor.editor.GifCaptionTone
import com.greenezone.gzphotoeditor.editor.GifTimedCaption
import com.greenezone.gzphotoeditor.editor.GifTimedCaptions
import com.greenezone.gzphotoeditor.editor.GifTimedOverlayKind
import java.math.BigDecimal
import java.util.UUID

private data class GifCaptionKeyDraft(
    val id: String,
    val time: String,
    val placement: GifCaptionPlacement,
    val tone: GifCaptionTone = GifCaptionTone.WHITE
)

private data class GifCaptionDraft(
    val id: String,
    val text: String,
    val start: String,
    val end: String,
    val placement: GifCaptionPlacement,
    val keys: List<GifCaptionKeyDraft> = emptyList(),
    val kind: GifTimedOverlayKind = GifTimedOverlayKind.TEXT,
    val inFront: Boolean = false
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GifTimedCaptionDeck(
    track: GifTimedCaptions?,
    duration: Long,
    enabled: Boolean,
    ownerId: String,
    playhead: GifCaptionSchedule.Part?,
    onCommit: (GifTimedCaptions?) -> Unit,
    canInspectKey: (GifTimedCaption, GifCaptionAppearanceKey) -> Boolean,
    onInspect: (GifTimedCaption, GifCaptionAppearanceKey?) -> Unit
) {
    var draft by remember(ownerId, track, duration) { mutableStateOf<GifCaptionDraft?>(null) }
    val items = track?.items.orEmpty()
    fun add(kind: GifTimedOverlayKind) {
        val end = duration.coerceAtMost(GifTimedCaption.MAX_TIME)
        val after = items.lastOrNull { it.kind == kind && !it.frontTextLayer }
            ?.end?.takeIf { it + 2 <= end } ?: 0L
        draft = GifCaptionDraft(UUID.randomUUID().toString(), "", seconds(after),
            seconds((after + 100).coerceAtMost(end)), GifCaptionPlacement.BOTTOM, kind = kind)
    }
    val canAdd = enabled && duration >= 2 && items.size < GifTimedCaptions.LIMIT
    TextButton(enabled = canAdd, onClick = { add(GifTimedOverlayKind.TEXT) },
        modifier = Modifier.testTag("gif-add-timed-caption")) {
        Text("Add timed caption")
    }
    TextButton(enabled = canAdd, onClick = { add(GifTimedOverlayKind.COLOR_BAR) },
        modifier = Modifier.testTag("gif-add-timed-color-bar")) {
        Text("Add timed color bar")
    }
    for (item in items) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            val label = if (item.kind == GifTimedOverlayKind.COLOR_BAR) "Color bar" else item.text
            Text(label, maxLines = 1, modifier = Modifier.weight(1f))
            TextButton(enabled = enabled && item.start < duration, onClick = { onInspect(item, null) }) {
                Text("Preview")
            }
            TextButton(enabled = enabled, onClick = {
                draft = GifCaptionDraft(item.id, item.text, seconds(item.start), seconds(item.end), item.placement,
                    item.appearanceKeys?.items.orEmpty().map { appearance ->
                        GifCaptionKeyDraft(UUID.randomUUID().toString(), seconds(appearance.offset),
                            appearance.placement, appearance.tone)
                    }, item.kind, item.aboveCaption || item.frontTextLayer)
            }, modifier = Modifier.testTag("gif-edit-timed-overlay-${item.id}")) { Text("Edit") }
        }
        item.appearanceKeys?.items?.takeIf { it.isNotEmpty() }?.let { appearances ->
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((index, appearance) in appearances.withIndex()) {
                    TextButton(enabled = enabled && canInspectKey(item, appearance),
                        onClick = { onInspect(item, appearance) },
                        modifier = Modifier.testTag("gif-preview-appearance-key-$index")) {
                        Text("Preview key ${index + 1}")
                    }
                }
            }
        }
    }
    val current = draft ?: return
    val isBar = current.kind == GifTimedOverlayKind.COLOR_BAR
    val start = runCatching { parseSeconds(current.start) }.getOrNull()
    val end = runCatching { parseSeconds(current.end) }.getOrNull()
    val keys = runCatching {
        current.keys.takeIf { it.isNotEmpty() }?.map {
            GifCaptionAppearanceKey(parseSeconds(it.time), it.placement, it.tone)
        }?.sortedBy { it.offset }?.let(::GifCaptionAppearanceKeys)
    }
    val cue = runCatching {
        GifTimedCaption(current.id, current.text.trim(), requireNotNull(start), requireNotNull(end),
            current.placement, keys.getOrThrow(), current.kind,
            aboveCaption = isBar && current.inFront, frontTextLayer = !isBar && current.inFront)
    }.getOrNull()
    val length = if (start != null && end != null) end - start else 0L
    val keyOffsets = keys.getOrNull()?.items.orEmpty().map { it.offset }
    val lastKey = keyOffsets.lastOrNull() ?: 0L
    val newKey = (lastKey + 50).coerceAtMost(length - 2).takeIf { it - lastKey >= 2 }
    val previous = items.firstOrNull { it.id == current.id }
    val removing = previous != null
    val overlappingText = if (!isBar && start != null && end != null) items.filter { item ->
        item.id != current.id && item.kind == GifTimedOverlayKind.TEXT &&
            maxOf(start, item.start) < minOf(end, item.end)
    } else emptyList()
    val swapWith = if (previous != null && previous.frontTextLayer != current.inFront) {
        overlappingText.singleOrNull { it.frontTextLayer == current.inFront }
    } else null
    val next = cue?.let { authored ->
        runCatching {
            val updated = if (removing) items.map { item ->
                when (item.id) {
                    authored.id -> authored
                    swapWith?.id -> item.copy(frontTextLayer = !authored.frontTextLayer)
                    else -> item
                }
            } else items + authored
            GifTimedCaptions(updated.sortedBy { it.start })
        }.getOrNull()
    }
    val overlapsCaption = isBar && start != null && end != null && items.any { item ->
        item.kind == GifTimedOverlayKind.TEXT && maxOf(start, item.start) < minOf(end, item.end, duration)
    }
    AlertDialog(
        onDismissRequest = { draft = null },
        title = { Text(when {
            isBar && removing -> "Edit timed color bar"
            isBar -> "Timed color bar"
            removing -> "Edit timed caption"
            else -> "Timed caption"
        }) },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (!isBar) {
                    OutlinedTextField(current.text, { draft = current.copy(text = it.take(GifTimedCaption.MAX_TEXT)) },
                        modifier = Modifier.fillMaxWidth().testTag("gif-timed-caption-text"),
                        singleLine = true, label = { Text("Caption text") })
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(current.start, { draft = current.copy(start = it.take(9)) },
                        modifier = Modifier.weight(1f).testTag("gif-timed-caption-start"),
                        singleLine = true, label = { Text("Start (s)") })
                    OutlinedTextField(current.end, { draft = current.copy(end = it.take(9)) },
                        modifier = Modifier.weight(1f).testTag("gif-timed-caption-end"),
                        singleLine = true, label = { Text("End (s)") })
                }
                val frameStart = playhead?.start?.takeIf { it <= GifTimedCaption.MAX_TIME - 2 }
                val frameEnd = playhead?.let { it.start + it.delay }?.takeIf { it in 2..GifTimedCaption.MAX_TIME }
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(enabled = enabled && frameStart != null, onClick = {
                        frameStart?.let { draft = draft?.copy(start = seconds(it)) }
                    }) { Text("Use frame start") }
                    TextButton(enabled = enabled && frameEnd != null, onClick = {
                        frameEnd?.let { draft = draft?.copy(end = seconds(it)) }
                    }) { Text("Use frame end") }
                }
                GifCaptionPlacementPicker(current.placement, enabled) {
                    draft = current.copy(placement = it)
                }
                val showBarOrder = isBar && removing && (overlapsCaption || current.inFront)
                val showTextOrder = !isBar && (overlappingText.isNotEmpty() || current.inFront)
                if (showBarOrder || showTextOrder) {
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (front in listOf(false, true)) {
                            FilterChip(selected = current.inFront == front, enabled = enabled,
                                onClick = {
                                    val live = draft
                                    if (live?.id == current.id) draft = live.copy(inFront = front)
                                },
                                label = { Text(when {
                                    isBar && front -> "In front of captions"
                                    isBar -> "Behind captions"
                                    front -> "Front caption layer"
                                    else -> "Back caption layer"
                                }) })
                        }
                    }
                    if (swapWith != null && next != null) Text("Swaps layers with “${swapWith.text}”.")
                }
                for ((index, appearance) in current.keys.withIndex()) key(appearance.id) {
                    Text("Appearance key ${index + 1}", style = MaterialTheme.typography.titleSmall)
                    fun update(change: (GifCaptionKeyDraft) -> GifCaptionKeyDraft) {
                        val live = draft ?: return
                        if (live.id != current.id) return
                        draft = live.copy(keys = live.keys.map { if (it.id == appearance.id) change(it) else it })
                    }
                    OutlinedTextField(appearance.time,
                        { value -> update { it.copy(time = value.take(9)) } },
                        modifier = Modifier.fillMaxWidth().testTag("gif-appearance-key-time-$index"),
                        singleLine = true, label = { Text("Time after caption start (s)") })
                    GifCaptionPlacementPicker(appearance.placement, enabled, "gif-key-$index") { placement ->
                        update { it.copy(placement = placement) }
                    }
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        GifCaptionTone.entries.forEach { tone ->
                            FilterChip(selected = appearance.tone == tone, enabled = enabled,
                                onClick = { update { it.copy(tone = tone) } },
                                label = { Text(tone.label) },
                                modifier = Modifier.testTag("gif-key-tone-$index-" + tone.name))
                        }
                    }
                    TextButton(enabled = enabled, onClick = {
                        val live = draft
                        if (live != null && live.id == current.id) {
                            draft = live.copy(keys = live.keys.filterNot { it.id == appearance.id })
                        }
                    }) { Text("Remove key ${index + 1}") }
                }
                if (current.keys.isNotEmpty() && (keys.isFailure || keyOffsets.any { it > length - 2 })) {
                    Text(if (isBar) "Set unique key times at least 0.02 seconds apart and inside the color bar range."
                        else "Set unique key times at least 0.02 seconds apart and inside the caption.",
                        color = MaterialTheme.colorScheme.error)
                }
                TextButton(enabled = enabled && keys.isSuccess && newKey != null &&
                    current.keys.size < GifCaptionAppearanceKeys.LIMIT, onClick = {
                    newKey?.let { offset ->
                        draft = current.copy(keys = current.keys + GifCaptionKeyDraft(UUID.randomUUID().toString(),
                            seconds(offset), current.placement))
                    }
                }, modifier = Modifier.testTag("gif-add-caption-appearance-key")) {
                    Text("Add appearance key")
                }
                if (cue != null && next == null) {
                    Text(if (isBar) "Color bars must have separate time ranges."
                        else "Captions on the same layer must have separate time ranges.",
                        color = MaterialTheme.colorScheme.error)
                }
                if (removing) TextButton(enabled = enabled, onClick = {
                    val left = items.filterNot { it.id == current.id }
                    onCommit(left.takeIf { it.isNotEmpty() }?.let(::GifTimedCaptions))
                    draft = null
                }) { Text(if (isBar) "Remove timed color bar" else "Remove timed caption") }
            }
        },
        confirmButton = {
            TextButton(enabled = enabled && next != null, onClick = {
                next?.let(onCommit)
                draft = null
            }, modifier = Modifier.testTag("gif-timed-caption-apply")) {
                Text(if (isBar) "Apply color bar" else "Apply caption")
            }
        },
        dismissButton = { TextButton(onClick = { draft = null }) { Text("Cancel") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GifCaptionPlacementPicker(
    choice: GifCaptionPlacement,
    enabled: Boolean,
    labelPrefix: String? = null,
    onSelect: (GifCaptionPlacement) -> Unit
) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        GifCaptionPlacement.entries.forEach { placement ->
            val label = when (placement) {
                GifCaptionPlacement.TOP -> "Top"
                GifCaptionPlacement.CENTER -> "Center"
                GifCaptionPlacement.BOTTOM -> "Bottom"
            }
            val modifier = if (labelPrefix == null) Modifier else Modifier.testTag(labelPrefix + "-" + placement.name)
            Box(modifier) { DockChip(label, choice == placement, enabled) { onSelect(placement) } }
        }
    }
}

private val decimalSeconds = Regex("[0-9]{1,5}(\\.[0-9]{1,2})?")

private fun parseSeconds(value: String): Long {
    require(decimalSeconds.matches(value.trim()))
    return BigDecimal(value.trim()).movePointRight(2).longValueExact()
}

private fun seconds(ticks: Long): String = BigDecimal.valueOf(ticks, 2).stripTrailingZeros().toPlainString()
