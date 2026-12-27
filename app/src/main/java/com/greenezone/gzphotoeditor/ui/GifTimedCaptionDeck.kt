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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.GifCaptionAppearanceKey
import com.greenezone.gzphotoeditor.editor.GifCaptionAppearanceKeys
import com.greenezone.gzphotoeditor.editor.GifCaptionPlacement
import com.greenezone.gzphotoeditor.editor.GifCaptionSchedule
import com.greenezone.gzphotoeditor.editor.GifCaptionTone
import com.greenezone.gzphotoeditor.editor.GifColorBarSize
import com.greenezone.gzphotoeditor.editor.GifTimedCaption
import com.greenezone.gzphotoeditor.editor.GifTimedCaptions
import com.greenezone.gzphotoeditor.editor.GifTimedOverlayKind
import java.math.BigDecimal
import java.util.UUID
import kotlin.math.abs

private data class GifCaptionKeyDraft(
    val id: String,
    val time: String,
    val placement: GifCaptionPlacement,
    val tone: GifCaptionTone = GifCaptionTone.WHITE,
    val widthPercent: String = "",
    val heightPercent: String = "",
    val textSizePercent: String = "",
    val barOpacityPercent: String = ""
)

private data class GifCaptionDraft(
    val id: String,
    val text: String,
    val start: String,
    val end: String,
    val placement: GifCaptionPlacement,
    val keys: List<GifCaptionKeyDraft> = emptyList(),
    val kind: GifTimedOverlayKind = GifTimedOverlayKind.TEXT,
    val inFront: Boolean = false,
    val widthPercent: String = GifColorBarSize.DEFAULT_WIDTH.toString(),
    val heightPercent: String = GifColorBarSize.DEFAULT_HEIGHT.toString(),
    val initialTone: GifCaptionTone = GifCaptionTone.WHITE,
    val textSizePercent: String = GifTimedCaption.DEFAULT_TEXT_SIZE.toString(),
    val barOpacityPercent: String = GifTimedCaption.DEFAULT_BAR_OPACITY.toString(),
    val instance: Any = Any()
)

private class GifCaptionDeckMount {
    var active = false
}

private class GifCaptionSelection(val cueId: String)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GifTimedCaptionDeck(
    track: GifTimedCaptions?,
    duration: Long,
    enabled: Boolean,
    ownerId: String,
    playhead: GifCaptionSchedule.Part?,
    canCommit: () -> Boolean,
    onCommit: (GifTimedCaptions?) -> Unit,
    canInspectKey: (GifTimedCaption, GifCaptionAppearanceKey) -> Boolean,
    onInspect: (GifTimedCaption, GifCaptionAppearanceKey?) -> Unit
) {
    var draft by remember(ownerId, track, duration) { mutableStateOf<GifCaptionDraft?>(null) }
    var selection by remember(ownerId) { mutableStateOf<GifCaptionSelection?>(null) }
    val latestPlayhead by rememberUpdatedState(playhead)
    val mount = remember(ownerId, track, duration, enabled, draft != null) { GifCaptionDeckMount() }
    DisposableEffect(mount) {
        mount.active = true
        onDispose { mount.active = false }
    }
    val items = track?.items.orEmpty()
    val stackOrder = track?.stackOrder
    fun selectedOverlayId(target: GifCaptionSelection?): String? =
        target?.cueId?.takeIf { stackOrder?.contains(it) == true } ?: stackOrder?.lastOrNull()

    // A queued move belongs to its exact displayed selection, even if the same cue is selected again.
    val displayedSelection = selection
    val selectedId = selectedOverlayId(displayedSelection)
    fun isActive() = mount.active && enabled && canCommit()
    fun canActOnList() = isActive() && draft == null
    fun moveOverlay(id: String, towardFront: Boolean) {
        if (canActOnList() && selection === displayedSelection && id == selectedId) {
            track?.moveOverlay(id, towardFront)?.let(onCommit)
        }
    }

    fun add(kind: GifTimedOverlayKind) {
        if (!canActOnList()) return
        val end = duration.coerceAtMost(GifTimedCaption.MAX_TIME)
        val preferredStart = if (stackOrder != null) playhead?.start
            else items.lastOrNull { it.kind == kind && !it.frontTextLayer }?.end
        val after = preferredStart?.takeIf { it + 2 <= end } ?: 0L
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
    if (track != null && stackOrder == null) {
        TextButton(enabled = enabled, onClick = {
            if (canActOnList()) onCommit(track.enableStack())
        }, modifier = Modifier.testTag("gif-enable-overlay-stack")) { Text("Edit overlay stack") }
    }
    if (stackOrder != null) {
        Text("Front to back", modifier = Modifier.padding(horizontal = 10.dp))
    }
    val rows = stackOrder?.asReversed()?.map { id -> items.first { it.id == id } } ?: items
    for ((rowIndex, item) in rows.withIndex()) key(item.id) {
        val range = seconds(item.start) + "–" + seconds(item.end) + " s"
        val kind = if (item.kind == GifTimedOverlayKind.COLOR_BAR) "color bar" else "caption " + item.text
        val targetDescription = "overlay ${rowIndex + 1}, $kind, $range"
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 10.dp).testTag("gif-overlay-row-${item.id}"),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val label = if (item.kind == GifTimedOverlayKind.COLOR_BAR) "Color bar" else item.text
            if (stackOrder == null) {
                Text(label, modifier = Modifier.fillMaxWidth())
            } else {
                FilterChip(selected = selectedId == item.id, enabled = enabled,
                    onClick = {
                        if (canActOnList() && selectedOverlayId(selection) != item.id) {
                            selection = GifCaptionSelection(item.id)
                        }
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("gif-select-overlay-${item.id}")
                        .semantics { contentDescription = "Select $targetDescription" },
                    label = {
                        Text("${rowIndex + 1}. $label · $range")
                    })
            }
            TextButton(enabled = enabled && item.start < duration,
                onClick = { if (canActOnList()) onInspect(item, null) },
                modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Preview $targetDescription" }) {
                Text("Preview")
            }
            TextButton(enabled = enabled, onClick = {
                if (!canActOnList()) return@TextButton
                draft = GifCaptionDraft(item.id, item.text, seconds(item.start), seconds(item.end), item.placement,
                    item.appearanceKeys?.items.orEmpty().map { appearance ->
                        GifCaptionKeyDraft(UUID.randomUUID().toString(), seconds(appearance.offset),
                            appearance.placement, appearance.tone,
                            appearance.colorBarSize?.widthPercent?.toString().orEmpty(),
                            appearance.colorBarSize?.heightPercent?.toString().orEmpty(),
                            appearance.textSizePercent?.toString().orEmpty(),
                            appearance.barOpacityPercent?.toString().orEmpty())
                    }, item.kind, item.aboveCaption || item.frontTextLayer,
                    widthPercent = (item.colorBarSize?.widthPercent ?: GifColorBarSize.DEFAULT_WIDTH).toString(),
                    heightPercent = (item.colorBarSize?.heightPercent ?: GifColorBarSize.DEFAULT_HEIGHT).toString(),
                    initialTone = item.initialTone,
                    textSizePercent = (item.textSizePercent ?: GifTimedCaption.DEFAULT_TEXT_SIZE).toString(),
                    barOpacityPercent = item.barOpacityPercent.toString())
            }, modifier = Modifier.heightIn(min = 48.dp).testTag("gif-edit-timed-overlay-${item.id}").semantics {
                contentDescription = "Edit $targetDescription"
            }) { Text("Edit") }
        }
        if (stackOrder != null && item.id == selectedId) {
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(enabled = enabled && item.id != stackOrder.last(),
                    onClick = { moveOverlay(item.id, towardFront = true) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("gif-move-overlay-forward")
                        .semantics { contentDescription = "Move forward, $targetDescription" }) { Text("Move forward") }
                TextButton(enabled = enabled && item.id != stackOrder.first(),
                    onClick = { moveOverlay(item.id, towardFront = false) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("gif-move-overlay-back")
                        .semantics { contentDescription = "Move back, $targetDescription" }) { Text("Move back") }
            }
        }
        item.appearanceKeys?.items?.takeIf { it.isNotEmpty() }?.let { appearances ->
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 10.dp).testTag("gif-overlay-keys-${item.id}"),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((index, appearance) in appearances.withIndex()) {
                    TextButton(enabled = enabled && canInspectKey(item, appearance),
                        onClick = { if (canActOnList()) onInspect(item, appearance) },
                        modifier = Modifier.testTag("gif-preview-appearance-key-$index").semantics {
                            contentDescription = "Preview key ${index + 1} for $targetDescription, at " +
                                seconds(item.start + appearance.offset) + " s"
                        }) {
                        Text("Preview key ${index + 1}")
                    }
                }
            }
        }
    }
    val current = draft ?: return
    fun updateDraft(change: (GifCaptionDraft) -> GifCaptionDraft) {
        val live = draft ?: return
        if (isActive() && live.instance === current.instance) draft = change(live)
    }
    fun dismissDraft() {
        if (draft?.instance === current.instance) draft = null
    }
    fun commitDraft(next: GifTimedCaptions?) {
        if (!isActive() || draft !== current) return
        draft = null
        onCommit(next)
    }

    val isBar = current.kind == GifTimedOverlayKind.COLOR_BAR
    val captionText = current.text
    val captionUnitsLeft = GifTimedCaption.MAX_TEXT - captionText.length
    val captionTextError = when {
        isBar -> null
        captionUnitsLeft < 0 -> "Shorten the caption to apply."
        captionText.isEmpty() -> null
        captionText.any(Char::isISOControl) -> "Remove line breaks or other control characters to apply."
        captionText != captionText.trim() -> "Remove spaces or line breaks from the start or end."
        !Charsets.UTF_8.newEncoder().canEncode(captionText) -> "Replace the incomplete character to apply."
        else -> null
    }
    val start = runCatching { parseSeconds(current.start) }.getOrNull()
    val end = runCatching { parseSeconds(current.end) }.getOrNull()
    val keySizes = current.keys.map { key ->
        runCatching {
            if (!isBar || (key.widthPercent.isBlank() && key.heightPercent.isBlank())) null
            else GifColorBarSize(requireNotNull(key.widthPercent.toIntOrNull()), requireNotNull(key.heightPercent.toIntOrNull()))
        }
    }
    fun parseTextSize(value: String): Int = value.toInt().also { require(it in GifTimedCaption.TEXT_SIZE_RANGE) }
    val keyTextSizes = current.keys.map { key ->
        runCatching { if (isBar || key.textSizePercent.isBlank()) null else parseTextSize(key.textSizePercent) }
    }
    val startingTextSize = runCatching {
        if (isBar) null else parseTextSize(current.textSizePercent).takeUnless { it == GifTimedCaption.DEFAULT_TEXT_SIZE }
    }
    fun parseBarOpacity(value: String): Int = value.toInt().also { require(it in GifTimedCaption.BAR_OPACITY_RANGE) }
    val keyBarOpacities = current.keys.map { key ->
        runCatching { if (isBar && key.barOpacityPercent.isNotBlank()) parseBarOpacity(key.barOpacityPercent) else null }
    }
    val startingBarOpacity = runCatching {
        if (isBar) parseBarOpacity(current.barOpacityPercent) else GifTimedCaption.DEFAULT_BAR_OPACITY
    }
    val keys = runCatching {
        current.keys.takeIf { it.isNotEmpty() }?.mapIndexed { index, key ->
            GifCaptionAppearanceKey(parseSeconds(key.time), key.placement, key.tone,
                keySizes[index].getOrThrow(), keyTextSizes[index].getOrThrow(), keyBarOpacities[index].getOrThrow())
        }?.sortedBy { it.offset }?.let(::GifCaptionAppearanceKeys)
    }
    val size = runCatching {
        if (!isBar) null else {
            val width = requireNotNull(current.widthPercent.toIntOrNull())
            val height = requireNotNull(current.heightPercent.toIntOrNull())
            if (width == GifColorBarSize.DEFAULT_WIDTH && height == GifColorBarSize.DEFAULT_HEIGHT) null
            else GifColorBarSize(width, height)
        }
    }
    val cue = if (captionTextError != null) null else runCatching {
        GifTimedCaption(current.id, captionText, requireNotNull(start), requireNotNull(end),
            current.placement, keys.getOrThrow(), current.kind,
            aboveCaption = stackOrder == null && isBar && current.inFront,
            frontTextLayer = stackOrder == null && !isBar && current.inFront,
            colorBarSize = size.getOrThrow(), initialTone = current.initialTone,
            textSizePercent = startingTextSize.getOrThrow(),
            barOpacityPercent = startingBarOpacity.getOrThrow())
    }.getOrNull()
    val length = if (start != null && end != null) end - start else 0L
    val appearanceKeys = keys.getOrNull()?.items.orEmpty()
    fun keyDraftAt(offset: Long): GifCaptionKeyDraft {
        val held = appearanceKeys.lastOrNull { it.offset < offset }
        return GifCaptionKeyDraft(UUID.randomUUID().toString(), seconds(offset),
            held?.placement ?: current.placement, held?.tone ?: current.initialTone)
    }

    val keyOffsets = appearanceKeys.map { it.offset }
    val lastKey = keyOffsets.lastOrNull() ?: 0L
    val newKey = (lastKey + 50).coerceAtMost(length - 2).takeIf { it - lastKey >= 2 }
    val canAddKey = enabled && keys.isSuccess && current.keys.size < GifCaptionAppearanceKeys.LIMIT
    val frameOffset = if (start == null) null else playhead?.start?.minus(start)
    val frameInsideRange = frameOffset?.let { it in 2..(length - 2) } == true
    val keysInsideRange = keyOffsets.all { it <= length - 2 }
    val frameSeparated = frameOffset?.let { offset -> keyOffsets.all { abs(it - offset) >= 2 } } == true
    val frameKey = frameOffset?.takeIf { frameInsideRange && keysInsideRange && frameSeparated }
    val frameKeyUnavailable = when {
        !enabled -> null
        current.keys.size >= GifCaptionAppearanceKeys.LIMIT ->
            "Maximum " + GifCaptionAppearanceKeys.LIMIT + " appearance keys. Remove a key to add another."
        keys.isFailure -> "Complete or correct the existing appearance keys first."
        start == null || end == null || length <= 0L -> "Set a valid start and end before adding a key at frame."
        playhead == null -> "Pause and wait for the output frame before adding a key."
        !keysInsideRange -> "Move existing keys inside the current range before adding another."
        !frameInsideRange -> "Extend the range or choose a frame at least 0.02 seconds inside both ends."
        !frameSeparated -> "Choose a frame at least 0.02 seconds from every existing key."
        else -> null
    }
    val previous = items.firstOrNull { it.id == current.id }
    val removing = previous != null
    val overlappingText = if (!isBar && start != null && end != null) items.filter { item ->
        item.id != current.id && item.kind == GifTimedOverlayKind.TEXT &&
            maxOf(start, item.start) < minOf(end, item.end)
    } else emptyList()
    val swapWith = if (stackOrder == null && previous != null && previous.frontTextLayer != current.inFront) {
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
            val order = if (removing) stackOrder else stackOrder?.plus(authored.id)
            GifTimedCaptions(updated.sortedBy { it.start }, order)
        }.getOrNull()
    }
    val overlapsCaption = isBar && start != null && end != null && items.any { item ->
        item.kind == GifTimedOverlayKind.TEXT && maxOf(start, item.start) < minOf(end, item.end, duration)
    }
    val draftScroll = key(current.instance) { rememberScrollState() }
    AlertDialog(
        onDismissRequest = ::dismissDraft,
        title = { Text(when {
            isBar && removing -> "Edit timed color bar"
            isBar -> "Timed color bar"
            removing -> "Edit timed caption"
            else -> "Timed caption"
        }) },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(draftScroll),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (!isBar) {
                    OutlinedTextField(
                        value = current.text,
                        onValueChange = { value -> updateDraft { it.copy(text = value) } },
                        modifier = Modifier.fillMaxWidth().testTag("gif-timed-caption-text")
                            .then(if (captionTextError != null) {
                                Modifier.semantics { error(captionTextError) }
                            } else Modifier),
                        singleLine = true,
                        label = { Text("Caption text") },
                        isError = captionTextError != null,
                        supportingText = {
                            Column {
                                Text(if (captionUnitsLeft >= 0) {
                                    "$captionUnitsLeft of ${GifTimedCaption.MAX_TEXT} text units left."
                                } else {
                                    "${-captionUnitsLeft} over the ${GifTimedCaption.MAX_TEXT}-unit limit."
                                })
                                when {
                                    captionTextError != null -> Text(captionTextError,
                                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                                    captionText.isEmpty() -> Text("Enter caption text to apply.")
                                    else -> Text("Emoji can use more than one text unit.")
                                }
                            }
                        }
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(current.start, { value -> updateDraft { it.copy(start = value.take(9)) } },
                        modifier = Modifier.weight(1f).testTag("gif-timed-caption-start"),
                        singleLine = true, label = { Text("Start (s)") })
                    OutlinedTextField(current.end, { value -> updateDraft { it.copy(end = value.take(9)) } },
                        modifier = Modifier.weight(1f).testTag("gif-timed-caption-end"),
                        singleLine = true, label = { Text("End (s)") })
                }
                val frameStart = playhead?.start?.takeIf { it <= GifTimedCaption.MAX_TIME - 2 }
                val frameEnd = playhead?.let { it.start + it.delay }?.takeIf { it in 2..GifTimedCaption.MAX_TIME }
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(enabled = enabled && frameStart != null, onClick = {
                        frameStart?.let { tick -> updateDraft { it.copy(start = seconds(tick)) } }
                    }) { Text("Use frame start") }
                    TextButton(enabled = enabled && frameEnd != null, onClick = {
                        frameEnd?.let { tick -> updateDraft { it.copy(end = seconds(tick)) } }
                    }) { Text("Use frame end") }
                }
                GifCaptionPlacementPicker(current.placement, enabled) { placement ->
                    updateDraft { it.copy(placement = placement) }
                }
                Text("Starting color", style = MaterialTheme.typography.titleSmall)
                GifCaptionTonePicker(current.initialTone, enabled, "gif-start-tone") { tone ->
                    updateDraft { it.copy(initialTone = tone) }
                }
                if (isBar) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(current.widthPercent, { value ->
                            updateDraft { it.copy(widthPercent = value) }
                        }, modifier = Modifier.weight(1f).testTag("gif-bar-width"),
                            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            label = { Text("Width (%)") })
                        OutlinedTextField(current.heightPercent, { value ->
                            updateDraft { it.copy(heightPercent = value) }
                        }, modifier = Modifier.weight(1f).testTag("gif-bar-height"),
                            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            label = { Text("Height (%)") })
                    }
                    if (size.isFailure) Text("Use a width of 5–95% and a height of 4–30%.",
                        color = MaterialTheme.colorScheme.error)
                    OutlinedTextField(current.barOpacityPercent,
                        { value -> updateDraft { it.copy(barOpacityPercent = value.take(3)) } },
                        modifier = Modifier.fillMaxWidth().testTag("gif-bar-start-opacity"),
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        label = { Text("Starting opacity (%)") })
                    if (startingBarOpacity.isFailure) Text("Use an opacity of 0–100%.",
                        color = MaterialTheme.colorScheme.error)
                } else {
                    OutlinedTextField(current.textSizePercent,
                        { value -> updateDraft { it.copy(textSizePercent = value.take(3)) } },
                        modifier = Modifier.fillMaxWidth().testTag("gif-caption-start-size"),
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        label = { Text("Starting text size (%)") })
                    if (startingTextSize.isFailure) Text("Use a text size of 50–150%.",
                        color = MaterialTheme.colorScheme.error)
                }
                val showBarOrder = isBar && removing && (overlapsCaption || current.inFront)
                val showTextOrder = !isBar && (overlappingText.isNotEmpty() || current.inFront)
                if (stackOrder == null && (showBarOrder || showTextOrder)) {
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (front in listOf(false, true)) {
                            FilterChip(selected = current.inFront == front, enabled = enabled,
                                onClick = { updateDraft { it.copy(inFront = front) } },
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
                        updateDraft { live ->
                            live.copy(keys = live.keys.map { if (it.id == appearance.id) change(it) else it })
                        }
                    }
                    OutlinedTextField(appearance.time,
                        { value -> update { it.copy(time = value.take(9)) } },
                        modifier = Modifier.fillMaxWidth().testTag("gif-appearance-key-time-$index"),
                        singleLine = true, label = { Text("Time after caption start (s)") })
                    GifCaptionPlacementPicker(appearance.placement, enabled, "gif-key-$index") { placement ->
                        update { it.copy(placement = placement) }
                    }
                    GifCaptionTonePicker(appearance.tone, enabled, "gif-key-tone-$index") { tone ->
                        update { it.copy(tone = tone) }
                    }
                    if (isBar) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(appearance.widthPercent,
                                { value -> update { it.copy(widthPercent = value.take(3)) } },
                                modifier = Modifier.weight(1f).testTag("gif-key-bar-width-$index"),
                                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                label = { Text("Width (%)") })
                            OutlinedTextField(appearance.heightPercent,
                                { value -> update { it.copy(heightPercent = value.take(3)) } },
                                modifier = Modifier.weight(1f).testTag("gif-key-bar-height-$index"),
                                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                label = { Text("Height (%)") })
                        }
                        Text("Leave both dimensions blank to keep the size, or enter both.")
                        if (keySizes[index].isFailure) Text("Enter both dimensions. Width 5–95%, height 4–30%.",
                            color = MaterialTheme.colorScheme.error)
                        OutlinedTextField(appearance.barOpacityPercent,
                            { value -> update { it.copy(barOpacityPercent = value.take(3)) } },
                            modifier = Modifier.fillMaxWidth().testTag("gif-key-bar-opacity-$index"),
                            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            label = { Text("Opacity (%)") }, placeholder = { Text("Keep opacity") })
                        if (keyBarOpacities[index].isFailure) Text("Use an opacity of 0–100%.",
                            color = MaterialTheme.colorScheme.error)
                    } else {
                        OutlinedTextField(appearance.textSizePercent,
                            { value -> update { it.copy(textSizePercent = value.take(3)) } },
                            modifier = Modifier.fillMaxWidth().testTag("gif-key-caption-size-$index"),
                            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            label = { Text("Text size (%)") }, placeholder = { Text("Keep size") })
                        if (keyTextSizes[index].isFailure) Text("Use a text size of 50–150%.",
                            color = MaterialTheme.colorScheme.error)
                    }
                    TextButton(enabled = enabled, onClick = {
                        updateDraft { live -> live.copy(keys = live.keys.filterNot { it.id == appearance.id }) }
                    }) { Text("Remove key ${index + 1}") }
                }
                if (current.keys.isNotEmpty() && keySizes.none { it.isFailure } &&
                    keyTextSizes.none { it.isFailure } && keyBarOpacities.none { it.isFailure } &&
                    (keys.isFailure || keyOffsets.any { it > length - 2 })) {
                    Text(if (isBar) "Set unique key times at least 0.02 seconds apart and inside the color bar range."
                        else "Set unique key times at least 0.02 seconds apart and inside the caption.",
                        color = MaterialTheme.colorScheme.error)
                }
                TextButton(enabled = canAddKey && newKey != null, onClick = {
                    if (isActive() && draft === current) newKey?.let { offset ->
                        draft = current.copy(keys = current.keys + keyDraftAt(offset))
                    }
                }, modifier = Modifier.testTag("gif-add-caption-appearance-key")) {
                    Text("Add appearance key")
                }
                TextButton(enabled = canAddKey && frameKey != null, onClick = {
                    if (isActive() && draft === current && latestPlayhead == playhead) frameKey?.let { offset ->
                        draft = current.copy(keys = (current.keys + keyDraftAt(offset)).sortedBy { parseSeconds(it.time) })
                    }
                }, modifier = Modifier.testTag("gif-add-caption-key-at-frame")) {
                    Text("Add key at frame")
                }
                frameKeyUnavailable?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (stackOrder == null && cue != null && next == null) {
                    Text(if (isBar) "Color bars must have separate time ranges."
                        else "Captions on the same layer must have separate time ranges.",
                        color = MaterialTheme.colorScheme.error)
                }
                if (removing) {
                    val canDuplicate = enabled && cue != null && items.size < GifTimedCaptions.LIMIT
                    TextButton(enabled = canDuplicate, onClick = {
                        if (canDuplicate && isActive() && draft === current) {
                            draft = current.copy(id = UUID.randomUUID().toString(), instance = Any())
                        }
                    }, modifier = Modifier.testTag("gif-duplicate-timed-overlay")) {
                        Text(if (isBar) "Duplicate color bar" else "Duplicate caption")
                    }
                    TextButton(enabled = enabled, onClick = {
                        val left = items.filterNot { it.id == current.id }
                        commitDraft(left.takeIf { it.isNotEmpty() }?.let {
                            GifTimedCaptions(it, stackOrder?.filterNot { id -> id == current.id })
                        })
                    }) { Text(if (isBar) "Remove timed color bar" else "Remove timed caption") }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = enabled && next != null, onClick = {
                next?.let(::commitDraft)
            }, modifier = Modifier.testTag("gif-timed-caption-apply")) {
                Text(if (isBar) "Apply color bar" else "Apply caption")
            }
        },
        dismissButton = { TextButton(onClick = ::dismissDraft) { Text("Cancel") } }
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GifCaptionTonePicker(
    choice: GifCaptionTone, enabled: Boolean, tagPrefix: String, onSelect: (GifCaptionTone) -> Unit
) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (tone in GifCaptionTone.entries) {
            FilterChip(selected = choice == tone, enabled = enabled, onClick = { onSelect(tone) },
                label = { Text(tone.label) }, modifier = Modifier.testTag("$tagPrefix-" + tone.name))
        }
    }
}

private val decimalSeconds = Regex("[0-9]{1,5}(\\.[0-9]{1,2})?")

private fun parseSeconds(value: String): Long {
    require(decimalSeconds.matches(value.trim()))
    return BigDecimal(value.trim()).movePointRight(2).longValueExact()
}

private fun seconds(ticks: Long): String = BigDecimal.valueOf(ticks, 2).stripTrailingZeros().toPlainString()
