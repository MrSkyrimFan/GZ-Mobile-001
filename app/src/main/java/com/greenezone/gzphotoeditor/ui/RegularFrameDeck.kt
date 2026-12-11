package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.RegularFrame

enum class RegularFrameControl(val label: String) {
    WIDTH("Width"), INSET("Inset"), CORNERS("Corners"), OPACITY("Opacity"), COLOR("Color")
}

@Composable
internal fun RegularFrameDeck(
    document: EditDocument,
    enabled: Boolean,
    onCommit: (EditDocument) -> Unit,
    onSlide: (EditDocument) -> Unit,
    onFinished: () -> Unit,
    onControlTargetChange: (() -> Boolean)?,
    frameOwnerRevision: Pair<String, Long>?,
    restoredControl: RegularFrameControl?,
    onSelectControl: ((RegularFrameControl) -> Unit)?
) {
    val frame = document.creative.frame
    fun withFrame(next: RegularFrame?) = document.copy(creative = document.creative.copy(frame = next))
    var localControl by remember { mutableStateOf(RegularFrameControl.WIDTH) }
    var controlRevision by remember { mutableIntStateOf(0) }
    val displayedControl = restoredControl ?: localControl
    val displayedRevision = controlRevision
    val mounted = remember(frameOwnerRevision) { mutableStateOf(true) }
    DisposableEffect(mounted) {
        onDispose { mounted.value = false }
    }
    fun ownsControl() = mounted.value && displayedRevision == controlRevision

    LazyRow(
        Modifier.fillMaxWidth().height(46.dp).testTag("regular-frame-controls"),
        contentPadding = PaddingValues(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        if (frame == null) {
            item {
                key(frameOwnerRevision) {
                    DockChip("+ Add frame", false, enabled) {
                        if (ownsControl()) onCommit(withFrame(RegularFrame()))
                    }
                }
            }
        } else {
            items(RegularFrameControl.entries, key = { it.name }) { item ->
                key(frameOwnerRevision) {
                    DockChip(item.label, displayedControl == item, enabled) {
                        if (item != displayedControl && ownsControl() && onControlTargetChange?.invoke() != false) {
                            controlRevision += 1
                            if (onSelectControl == null) localControl = item else onSelectControl(item)
                        }
                    }
                }
            }
            item {
                key(frameOwnerRevision) {
                    DockChip("Remove frame", false, enabled) {
                        if (ownsControl()) onCommit(withFrame(null))
                    }
                }
            }
        }
    }
    if (frame == null) return
    if (displayedControl == RegularFrameControl.COLOR) {
        LazyRow(
            Modifier.fillMaxWidth().height(46.dp).testTag("regular-frame-colors"),
            contentPadding = PaddingValues(horizontal = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            items(EditingColors, key = { it.second }) { (name, color) ->
                key(frameOwnerRevision) {
                    DockChip(name, frame.color == color, enabled) {
                        if (ownsControl() && frame.color != color) onCommit(withFrame(frame.copy(color = color)))
                    }
                }
            }
        }
        return
    }
    val defaults = RegularFrame()
    val (value, low, high, initial) = when (displayedControl) {
        RegularFrameControl.WIDTH -> listOf(frame.width, RegularFrame.MIN_WIDTH, RegularFrame.MAX_WIDTH, defaults.width)
        RegularFrameControl.INSET -> listOf(frame.inset, 0f, RegularFrame.MAX_INSET, defaults.inset)
        RegularFrameControl.CORNERS -> listOf(frame.cornerRadius, 0f, RegularFrame.MAX_CORNER_RADIUS, defaults.cornerRadius)
        RegularFrameControl.OPACITY -> listOf(frame.opacity, 0f, 1f, defaults.opacity)
        RegularFrameControl.COLOR -> error("The frame color uses the palette")
    }
    fun update(amount: Float): EditDocument = withFrame(when (displayedControl) {
        RegularFrameControl.WIDTH -> frame.copy(width = amount)
        RegularFrameControl.INSET -> frame.copy(inset = amount)
        RegularFrameControl.CORNERS -> frame.copy(cornerRadius = amount)
        RegularFrameControl.OPACITY -> frame.copy(opacity = amount)
        RegularFrameControl.COLOR -> error("The frame color uses the palette")
    })
    key(displayedRevision, frameOwnerRevision) {
        SingleAdjustment(
            title = "Frame ${displayedControl.label.lowercase()}", value = value * 100f,
            low = low * 100f, high = high * 100f, enabled = enabled,
            onReset = { if (ownsControl() && value != initial) onCommit(update(initial)) },
            onChange = { if (ownsControl()) onSlide(update((it / 100f).coerceIn(low, high))) },
            onFinished = { if (ownsControl()) onFinished() }, valueSuffix = "%"
        )
    }
}
