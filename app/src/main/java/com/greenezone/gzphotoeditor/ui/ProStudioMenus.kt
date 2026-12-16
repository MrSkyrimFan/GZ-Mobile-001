package com.greenezone.gzphotoeditor.ui

import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.util.Size
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.CreativeRaster
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerKind
import java.io.IOException
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

internal enum class ProSection(val title: String) {
    LAYERS("Layers"), MOVE("Transform"), BLEND("Blend"), CANVAS("Canvas"),
    SELECT("Select"), RETOUCH("Repair"), PAINT("Paint"), STYLE("Shapes"),
    GRADE("Adjustments"), PIXEL("Effects"), MASK("Mask"), SUBJECT("Subject")
}

private val proToolPeers = listOf(
    ProSection.LAYERS, ProSection.SELECT, ProSection.MASK, ProSection.MOVE,
    ProSection.PAINT, ProSection.RETOUCH, ProSection.STYLE, ProSection.GRADE,
    ProSection.PIXEL, ProSection.SUBJECT, ProSection.CANVAS
)

internal data class ProActiveToolRevealRequest(
    val id: Long,
    val section: ProSection,
    val requestKeyboardFocus: Boolean
)

@Composable
internal fun ProToolStrip(
    section: ProSection,
    onTool: (ProSection) -> Unit,
    enabled: Boolean,
    state: LazyListState = rememberLazyListState(),
    activeToolRevealRequest: ProActiveToolRevealRequest? = null,
    onActiveToolRevealConsumed: (Long) -> Boolean = { false },
    isActiveToolRevealCurrent: (Long) -> Boolean = { false }
) {
    val active = if (section == ProSection.BLEND) ProSection.LAYERS else section
    val activeIndex = proToolPeers.indexOf(active)
    var passiveRevealPending by remember(active, state) { mutableStateOf(true) }
    val activeTabFocus = remember(active) { FocusRequester() }
    var activeTabCoordinates by remember(active) { mutableStateOf<LayoutCoordinates?>(null) }
    val inputModeManager = LocalInputModeManager.current
    val isRevealCurrent by rememberUpdatedState(isActiveToolRevealCurrent)
    val consumeReveal by rememberUpdatedState(onActiveToolRevealConsumed)
    val reveal = activeToolRevealRequest?.takeIf { enabled && it.section == section }

    fun activeTabIsVisible(layout: LazyListLayoutInfo): Boolean {
        val chip = layout.visibleItemsInfo.firstOrNull { it.index == activeIndex } ?: return false
        return chip.offset >= layout.viewportStartOffset &&
            chip.offset + chip.size <= layout.viewportEndOffset
    }

    LaunchedEffect(active, state, reveal?.id) {
        var consumptionAttempted = false
        val startedInKeyboard = reveal?.requestKeyboardFocus == true && inputModeManager.inputMode == InputMode.Keyboard
        try {
            if (reveal == null && !passiveRevealPending) return@LaunchedEffect
            if (reveal != null && !isRevealCurrent(reveal.id)) return@LaunchedEffect
            val layout = snapshotFlow { state.layoutInfo }.first { it.totalItemsCount == proToolPeers.size }
            if (reveal == null) {
                passiveRevealPending = false
                if (!activeTabIsVisible(layout)) state.animateScrollToItem(activeIndex)
                return@LaunchedEffect
            }

            if (!isRevealCurrent(reveal.id)) return@LaunchedEffect
            passiveRevealPending = false
            val keyboardBeforeScroll = startedInKeyboard && inputModeManager.inputMode == InputMode.Keyboard
            if (!activeTabIsVisible(layout)) state.scrollToItem(activeIndex)
            if (!isRevealCurrent(reveal.id)) return@LaunchedEffect

            val readyToFocus = if (keyboardBeforeScroll && inputModeManager.inputMode == InputMode.Keyboard &&
                activeTabIsVisible(state.layoutInfo)) {
                snapshotFlow {
                    when {
                        !isRevealCurrent(reveal.id) || state.isScrollInProgress ||
                            inputModeManager.inputMode != InputMode.Keyboard ||
                            !activeTabIsVisible(state.layoutInfo) -> false
                        activeTabCoordinates?.isAttached == true -> true
                        else -> null
                    }
                }.first { it != null } == true
            } else false

            val canFocus = readyToFocus && inputModeManager.inputMode == InputMode.Keyboard &&
                activeTabCoordinates?.isAttached == true && !state.isScrollInProgress &&
                activeTabIsVisible(state.layoutInfo)
            if (!isRevealCurrent(reveal.id)) return@LaunchedEffect
            consumptionAttempted = true
            if (consumeReveal(reveal.id) && canFocus) activeTabFocus.requestFocus()
        } finally {
            // A competing user scroll can cancel the reveal without changing its request ID.
            if (reveal != null && !consumptionAttempted && isRevealCurrent(reveal.id)) {
                consumeReveal(reveal.id)
            }
        }
    }

    LazyRow(
        state = state,
        contentPadding = PaddingValues(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .testTag("pro-tool-strip").selectableGroup()
    ) {
        items(proToolPeers, key = { it.name }) { tool ->
            val selected = tool == active
            val shape = RoundedCornerShape(14.dp)
            val focus = if (selected) {
                Modifier.focusRequester(activeTabFocus)
                    .onGloballyPositioned { activeTabCoordinates = it }
            } else Modifier
            Box(
                modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp)
                    .testTag("pro-tool-" + tool.name.lowercase())
                    .clip(shape)
                    .background(if (selected) Color(0xFF345548) else Color(0xFF292F3C))
                    .border(
                        if (selected) 1.5.dp else 1.dp,
                        if (selected) EditorMint else Color(0xFF414B5B),
                        shape
                    )
                    .then(focus)
                    .selectable(selected, enabled = enabled, role = Role.Tab, onClick = { onTool(tool) })
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    tool.title,
                    color = if (selected) EditorWhite else EditorMuted,
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
internal fun ProLayerList(
    document: ProDocument,
    selected: Int,
    enabled: Boolean,
    onSelect: (Int) -> Unit,
    onVisibility: (Int) -> Unit,
    thumbnailWorkKey: Any? = null
) {
    val duplicateNames = remember(document.layers) {
        document.layers.groupingBy { it.name }.eachCount().filterValues { it > 1 }.keys
    }
    Column(Modifier.fillMaxWidth().testTag("pro-layer-list").selectableGroup().padding(horizontal = 10.dp)) {
        document.layers.indices.reversed().forEach { index ->
            val layer = document.layers[index]
            val targetName = if (layer.name in duplicateNames) "${layer.name}, layer ${index + 1}" else layer.name
            key(layer.layerId, layer.nativePlacementId, index.takeIf {
                layer.layerId == null && layer.nativePlacementId == null
            }) {
                val isSelected = index == selected
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier.weight(1f).heightIn(min = 48.dp).testTag("pro-layer-" + index)
                            .selectable(isSelected, enabled = enabled, role = Role.RadioButton,
                                onClick = { onSelect(index) })
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ProLayerThumbnail(layer, enabled, thumbnailWorkKey)
                        Column(Modifier.weight(1f)) {
                            Text(targetName, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                fontWeight = FontWeight.SemiBold, color = if (isSelected) EditorMint else EditorWhite)
                            Text(
                                listOfNotNull(layer.kind.label, "Mask".takeIf { layer.mask != null || layer.paintedMask != null },
                                    layer.blend.label, "${(100 * layer.opacity).toInt()}%").joinToString(" · "),
                                fontSize = 11.sp, color = EditorMuted
                            )
                        }
                    }
                    TextButton(
                        onClick = { onVisibility(index) },
                        enabled = enabled,
                        modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp)
                            .testTag("pro-layer-visibility-" + index)
                            .semantics {
                                contentDescription = (if (layer.visible) "Hide " else "Show ") + targetName
                                stateDescription = if (layer.visible) "Layer visibility on" else "Layer visibility off"
                            },
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Text(if (layer.visible) "Visible" else "Hidden", color = EditorMuted)
                    }
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
internal fun ProLayerThumbnail(layer: ProLayer, enabled: Boolean, workKey: Any?) {
    val source = if (layer.kind == ProLayerKind.IMAGE) {
        rememberProSourceThumbnail(layer, enabled, workKey)
    } else null
    val shape = layer.edits.creative.shapes.firstOrNull().takeIf { layer.kind == ProLayerKind.SHAPE }
    val preview = remember(shape) {
        shape?.let {
            val scale = .68f / maxOf(it.width, it.height, .018f)
            CreativeDocument(shapes = listOf(it.copy(
                x = .5f, y = .5f, width = it.width * scale, height = it.height * scale,
                thickness = it.thickness.coerceAtLeast(.045f)
            )))
        }
    }
    Box(
        modifier = Modifier.size(36.dp).clip(RoundedCornerShape(6.dp))
            .background(Color(0xFF292F3C)).clearAndSetSemantics {},
        contentAlignment = Alignment.Center
    ) {
        if (source != null) {
            Image(source, contentDescription = null, modifier = Modifier.size(32.dp),
                contentScale = ContentScale.Fit)
        } else if (preview == null) {
            val glyph = when (layer.kind) {
                ProLayerKind.IMAGE -> "▧"
                ProLayerKind.TEXT -> "Aa"
                ProLayerKind.SHAPE -> "◇"
                ProLayerKind.DRAWING -> "✎"
                ProLayerKind.ADJUSTMENT -> "◐"
            }
            Text(glyph, color = EditorMuted, fontSize = 13.sp, maxLines = 1)
        } else {
            Canvas(Modifier.size(32.dp)) {
                val edge = size.minDimension.toInt()
                drawIntoCanvas { CreativeRaster.drawIntoCanvas(it.nativeCanvas, preview, edge, edge) }
            }
        }
    }
}

private val proThumbnailDispatcher = Dispatchers.IO.limitedParallelism(1)

// A result with no bitmap remembers an unavailable thumbnail for this source and working owner.
private data class ProSourceThumbnail(val bitmap: ImageBitmap?)

@Composable
private fun rememberProSourceThumbnail(layer: ProLayer, enabled: Boolean, workKey: Any?): ImageBitmap? {
    val resolver = LocalContext.current.contentResolver
    val uri = remember(layer.uri) { Uri.parse(layer.uri).takeIf { it.scheme == "content" } }
    val edge = with(LocalDensity.current) { 36.dp.roundToPx() }.coerceIn(32, 96)
    var thumbnail by remember(resolver, workKey, uri, layer.nativePlacementId, edge) {
        mutableStateOf<ProSourceThumbnail?>(null)
    }
    LaunchedEffect(resolver, workKey, uri, layer.nativePlacementId, edge, enabled) {
        if (enabled && uri != null && thumbnail == null) {
            val result = ProSourceThumbnail(loadProSourceThumbnail(resolver, uri, edge))
            withContext(Dispatchers.Main.immediate) { thumbnail = result }
        }
    }
    return thumbnail?.bitmap
}

private suspend fun loadProSourceThumbnail(
    resolver: ContentResolver, uri: Uri, edge: Int
): ImageBitmap? = withContext(proThumbnailDispatcher) {
    suspendCancellableCoroutine { continuation ->
        val signal = CancellationSignal()
        continuation.invokeOnCancellation { signal.cancel() }
        val bitmap = try {
            resolver.loadThumbnail(uri, Size(edge, edge), signal).asImageBitmap()
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: UnsupportedOperationException) {
            null
        } catch (_: OperationCanceledException) {
            null
        }
        continuation.resume(bitmap)
    }
}
