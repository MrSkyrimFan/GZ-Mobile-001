package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.StickerOverlay
import java.util.UUID

internal val LocalStickerSliderOwner = compositionLocalOf<Any?> { null }

internal fun CreativeToolState.selectedSticker(document: EditDocument): StickerOverlay? =
    document.creative.stickers.firstOrNull { it.id == stickerId } ?: document.creative.stickers.lastOrNull()

@Composable
internal fun RegularStickerDeck(
    document: EditDocument,
    tool: CreativeToolState,
    enabled: Boolean,
    onTool: (CreativeToolState) -> Unit,
    onAdd: () -> Unit,
    onSlide: (EditDocument) -> Unit,
    onFinish: () -> Unit,
    onCommitAndSelect: (EditDocument, CreativeToolState) -> Unit
) {
    val stickers = document.creative.stickers
    val atLimit = stickers.size >= StickerOverlay.LIMIT
    val active = tool.selectedSticker(document)
    LazyRow(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("regular-sticker-layers"),
        contentPadding = PaddingValues(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        item { DockChip("+ Add sticker", false, enabled && !atLimit, onAdd) }
        itemsIndexed(stickers, key = { _, layer -> layer.id.toString() }) { index, layer ->
            DockChip("Sticker " + (index + 1), active?.id == layer.id, enabled) {
                onTool(tool.copy(stickerId = layer.id))
            }
        }
    }
    if (atLimit) {
        Text("Limit of ${StickerOverlay.LIMIT} stickers reached. Delete one to add another.",
            color = EditorWhite, style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 14.dp))
    }
    if (active == null) {
        Text("Add a sticker from the offline library.", style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 14.dp))
        return
    }
    val index = stickers.indexOfFirst { it.id == active.id }
    var rotation by remember(active.id) { mutableStateOf(true) }
    val owner = LocalStickerSliderOwner.current
    val sliderMounted = remember(owner, active.id, rotation) { mutableStateOf(true) }
    DisposableEffect(sliderMounted) { onDispose { sliderMounted.value = false } }
    fun selectSlider(rotate: Boolean) {
        if (!enabled || !sliderMounted.value || rotation == rotate) return
        sliderMounted.value = false
        // Selecting another control cancels any unfinished edit through the existing tool callback.
        onTool(tool)
        rotation = rotate
    }

    fun changed(layers: List<StickerOverlay>): EditDocument =
        document.copy(creative = document.creative.copy(stickers = layers))
    fun apply(next: StickerOverlay, slide: Boolean = false) {
        val revised = stickers.toMutableList().apply { this[index] = next }
        val edit = changed(revised)
        if (slide) onSlide(edit) else onCommitAndSelect(edit, tool.copy(stickerId = active.id))
    }
    fun reorder(destination: Int) {
        if (!enabled || destination !in stickers.indices || destination == index) return
        val layers = stickers.toMutableList().apply { add(destination, removeAt(index)) }
        onCommitAndSelect(changed(layers), tool.copy(stickerId = active.id))
    }
    LazyRow(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("regular-sticker-layer-actions"),
        contentPadding = PaddingValues(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        item { DockChip("Rotate", rotation, enabled) { selectSlider(true) } }
        item { DockChip("Opacity", !rotation, enabled) { selectSlider(false) } }
        item { DockChip("Flip horizontally", active.flipHorizontal, enabled) {
            apply(active.copy(flipHorizontal = !active.flipHorizontal))
        } }
        item { DockChip("Flip vertically", active.flipVertical, enabled) {
            apply(active.copy(flipVertical = !active.flipVertical))
        } }
        item { DockChip("Duplicate sticker", false, enabled && !atLimit) {
            val copy = active.copy(id = UUID.randomUUID(), x = (active.x + .045f).coerceAtMost(1f),
                y = (active.y + .045f).coerceAtMost(1f))
            onCommitAndSelect(changed(stickers + copy), tool.copy(stickerId = copy.id))
        } }
        item { DockChip("Move sticker layer toward back", false, enabled && index > 0) { reorder(index - 1) } }
        item { DockChip("Move sticker layer toward front", false, enabled && index < stickers.lastIndex) { reorder(index + 1) } }
        item { DockChip("Delete sticker", false, enabled) {
            val layers = stickers.filterNot { it.id == active.id }
            val next = layers.getOrNull(index.coerceAtMost(layers.lastIndex))
            onCommitAndSelect(changed(layers), tool.copy(stickerId = next?.id))
        } }
        item { DockChip("Send sticker to back", false, enabled && index > 0) { reorder(0) } }
        item { DockChip("Bring sticker to front", false, enabled && index < stickers.lastIndex) {
            reorder(stickers.lastIndex)
        } }
    }
    val rotates = rotation
    key(sliderMounted) {
        SingleAdjustment(
            title = if (rotates) "Sticker rotation" else "Sticker opacity",
            value = if (rotates) active.rotation else active.opacity,
            low = if (rotates) -180f else 0f,
            high = if (rotates) 180f else 1f,
            enabled = enabled,
            onReset = {
                if (sliderMounted.value) {
                    apply(if (rotates) active.copy(rotation = 0f) else active.copy(opacity = 1f))
                }
            },
            onChange = { progress ->
                if (sliderMounted.value) {
                    val value = if (progress == 0f) 0f else progress
                    apply(if (rotates) active.copy(rotation = value) else active.copy(opacity = value), slide = true)
                }
            },
            onFinished = { if (sliderMounted.value) onFinish() }
        )
    }
}
