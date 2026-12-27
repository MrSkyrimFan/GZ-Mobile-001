package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.CreativeRaster
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ShapeKind
import com.greenezone.gzphotoeditor.editor.ShapeOverlay
import com.greenezone.gzphotoeditor.editor.TextAlignment
import com.greenezone.gzphotoeditor.editor.TextBackdrop
import com.greenezone.gzphotoeditor.editor.TextFont
import com.greenezone.gzphotoeditor.editor.TextOverlay
import com.greenezone.gzphotoeditor.editor.TextVerticalAlignment
import java.util.UUID

data class CreativeToolState(
    val textIndex: Int = 0,
    val shapeIndex: Int = 0,
    val inkColor: Int = -1,
    val inkThickness: Float = .012f,
    val inkOpacity: Float = 1f,
    val erase: Boolean = false,
    val stickerId: UUID? = null,
    val moveInk: Boolean = false,
    val transformInk: Boolean = false
)

internal val EditingColors = listOf(
    "White" to 0xFFFFFFFF.toInt(),
    "Black" to 0xFF000000.toInt(),
    "Red" to 0xFFFF4F5A.toInt(),
    "Yellow" to 0xFFFFD34E.toInt(),
    "Mint" to 0xFF96E5C2.toInt(),
    "Blue" to 0xFF56A6FF.toInt(),
    "Pink" to 0xFFFF7EBB.toInt(),
    "Orange" to 0xFFFF9856.toInt(),
    "Purple" to 0xFFB58CFF.toInt(),
    "Gray" to 0xFFADB2BF.toInt(),
    "Cyan" to 0xFF40E5EA.toInt()
)

@Composable
private fun PaletteBar(
    selectedColor: Int, onChoose: (Int) -> Unit, enabled: Boolean, modifier: Modifier = Modifier
) {
    LazyRow(modifier.fillMaxWidth().heightIn(min = 48.dp),
        contentPadding = PaddingValues(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        itemsIndexed(EditingColors, key = { i, _ -> i }) { _, (name, color) ->
            DockChip(name, selectedColor == color, enabled) { onChoose(color) }
        }
    }
}

private class ParagraphAlignmentTarget(val document: EditDocument, val index: Int, val enabled: Boolean)

private class CaptionControlDocument(private val document: EditDocument) {
    override fun equals(other: Any?): Boolean =
        other is CaptionControlDocument && document === other.document

    override fun hashCode(): Int = System.identityHashCode(document)
}

private class CaptionNumericSlide(
    val control: Any,
    val entry: EditDocument,
    val current: EditDocument,
    val entryGeneration: Int,
    val generation: Int,
    val ownsGesture: ((EditDocument, EditDocument?) -> Boolean)?
)

@Composable
fun TextDeck(
    document: EditDocument,
    tool: CreativeToolState,
    onTool: (CreativeToolState) -> Unit,
    enabled: Boolean,
    onNew: () -> Unit,
    onEdit: () -> Unit,
    onCommit: (EditDocument) -> Unit,
    onSlide: (EditDocument) -> Unit,
    onFinished: () -> Unit,
    onParagraphAlignment: ((Int, TextVerticalAlignment) -> Unit)? = null,
    onCommitAndSelect: (EditDocument, CreativeToolState) -> Unit = { next, selected ->
        onCommit(next); onTool(selected)
    },
    ownsCaptionNumericGesture: ((EditDocument, EditDocument?) -> Boolean)? = null
) {
    val layers = document.creative.text
    val atLimit = layers.size >= CreativeRaster.MAX_TEXT
    val index = tool.textIndex.coerceIn(0, layers.lastIndex.coerceAtLeast(0))
    val current = layers.getOrNull(index)
    var setting by remember { mutableIntStateOf(0) }
    var captionGeneration by remember { mutableIntStateOf(0) }
    var numericSlide by remember { mutableStateOf<CaptionNumericSlide?>(null) }
    val renderedGeneration = captionGeneration
    val liveCaption by rememberUpdatedState(ParagraphAlignmentTarget(document, index, enabled))
    var captionMounted by remember { mutableStateOf(true) }
    DisposableEffect(Unit) { onDispose { captionMounted = false } }

    fun ownsNumericSlide(slide: CaptionNumericSlide): Boolean =
        slide.generation == captionGeneration && slide.ownsGesture?.invoke(slide.entry, slide.current) != false

    val controls = listOf("Font", "Color", "Style", "Size", "Width", "Height",
        "Rotation", "Opacity", "Outline", "Shadow", "Spacing", "Outline color", "Path", "Paragraph",
        "Caption background")
    fun change(next: TextOverlay, slide: Boolean = false) {
        if (current == null) return
        captionGeneration++
        val list = layers.toMutableList()
        list[index] = next
        val document2 = document.copy(creative = document.creative.copy(text = list))
        if (slide) onSlide(document2) else onCommit(document2)
    }

    fun commitAndSelect(next: EditDocument, selected: CreativeToolState) {
        val active = liveCaption
        if (!captionMounted || !enabled || !active.enabled || active.document !== document ||
            active.index != index || renderedGeneration != captionGeneration) return
        captionGeneration++
        onCommitAndSelect(next, selected)
    }

    LazyRow(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("regular-text-layers"),
        contentPadding = PaddingValues(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        item {
            DockChip("+ Add text", false, enabled && !atLimit) {
                captionGeneration++
                onNew()
            }
        }
        itemsIndexed(layers, key = { index, _ -> index }) { i, _ ->
            DockChip("Text " + (i + 1), index == i, enabled) {
                captionGeneration++
                onTool(tool.copy(textIndex = i))
            }
        }
        if (current != null) {
            if (layers.size > 1) {
                item(key = "caption-order") {
                    RegularCaptionOrderMenu(document, index, enabled) { next, selected ->
                        commitAndSelect(next, tool.copy(textIndex = selected))
                    }
                }
            }
            item {
                DockChip("Edit words", false, enabled) {
                    captionGeneration++
                    onEdit()
                }
            }
            item(key = "caption-placement") {
                RegularCaptionPlacementAction(document, index, enabled) { next ->
                    captionGeneration++
                    onCommit(next)
                }
            }
            item { DockChip("Duplicate", false, enabled && !atLimit,
                bindAccessibilityAction = true) {
                commitAndSelect(document.copy(creative = document.creative.copy(
                    text = layers + current.copy(x = (current.x + .06f).coerceAtMost(1f),
                        y = (current.y + .06f).coerceAtMost(1f))
                )), tool.copy(textIndex = layers.size))
            } }
            item { DockChip("Delete", false, enabled, bindAccessibilityAction = true) {
                commitAndSelect(document.copy(creative = document.creative.copy(
                    text = layers.filterIndexed { i, _ -> i != index }
                )), tool.copy(textIndex = index.coerceAtMost(layers.lastIndex - 1).coerceAtLeast(0)))
            } }
        }
    }
    if (atLimit) {
        Text("Limit of ${CreativeRaster.MAX_TEXT} captions reached. Delete one to add another.",
            color = EditorWhite, fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 12.dp))
    }
    if (current == null) {
        Text("Add text to place an editable caption on the photo.",
            color = EditorWhite, fontSize = 13.sp,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp))
        return
    }
    LazyRow(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("regular-text-controls"),
        contentPadding = PaddingValues(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        itemsIndexed(controls) { i, title ->
            DockChip(title, setting == i, enabled) {
                if (setting != i) {
                    val finishNumeric = numericSlide?.let(::ownsNumericSlide) == true
                    numericSlide = null
                    captionGeneration++
                    if (finishNumeric) onFinished()
                }
                setting = i
            }
        }
    }
    when (controls[setting]) {
        "Font" -> LazyRow(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("regular-text-fonts"),
            contentPadding = PaddingValues(horizontal = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            itemsIndexed(TextFont.entries) { _, font ->
                DockChip(font.label, current.font == font, enabled) {
                    change(current.copy(font = font))
                }
            }
        }
        "Color" -> PaletteBar(current.color, { change(current.copy(color = it)) }, enabled)
        "Outline color" -> PaletteBar(current.outlineColor,
            { change(current.copy(outlineColor = it)) }, enabled)
        "Path" -> RegularTextPathControls(current.arc, enabled,
            onCommit = { change(current.copy(arc = it)) },
            onSlide = { change(current.copy(arc = it), slide = true) },
            onFinished = onFinished)
        "Paragraph" -> RegularParagraphControls(current, enabled,
            onCommit = { change(current.copy(paragraph = it)) },
            onSlide = { change(current.copy(paragraph = it), slide = true) },
            onFinished = onFinished,
            onVerticalAlignment = if (onParagraphAlignment == null) null else select@{ alignment ->
                val active = liveCaption
                if (!captionMounted || !enabled || !active.enabled || active.document !== document ||
                    active.index != index || captionGeneration != renderedGeneration || controls[setting] != "Paragraph") {
                    return@select
                }
                captionGeneration++
                onParagraphAlignment(index, alignment)
            })
        "Caption background" -> TextBackdropControls(
            backdrop = current.backdrop, enabled = enabled,
            onCommit = { change(current.copy(backdrop = it)) },
            onSlide = { change(current.copy(backdrop = it), slide = true) },
            onFinished = onFinished
        )
        "Style" -> LazyRow(Modifier.fillMaxWidth().heightIn(min = 48.dp),
            contentPadding = PaddingValues(horizontal = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            item { DockChip("Bold", current.bold, enabled) { change(current.copy(bold = !current.bold)) } }
            item { DockChip("Italic", current.italic, enabled) { change(current.copy(italic = !current.italic)) } }
            itemsIndexed(TextAlignment.entries) { _, align ->
                val label = if (current.arc == null && current.paragraph != null) when (align) {
                    TextAlignment.LEFT -> "Start"
                    TextAlignment.CENTER -> "Center"
                    TextAlignment.RIGHT -> "End"
                } else align.label
                DockChip(label, current.align == align, enabled) {
                    change(current.copy(align = align))
                }
            }
        }
        else -> {
            val v: Float
            val low: Float
            val high: Float
            val neutral: Float
            val update: (Float) -> TextOverlay
            when (controls[setting]) {
                "Size" -> { v = current.size; low = .012f; high = .24f; neutral = .075f; update = { current.copy(size = it) } }
                "Width" -> { v = current.width; low = .07f; high = 1f; neutral = .7f; update = { current.copy(width = it) } }
                "Height" -> { v = current.height; low = .04f; high = 1f; neutral = .24f; update = { current.copy(height = it) } }
                "Rotation" -> { v = current.rotation; low = -180f; high = 180f; neutral = 0f; update = { current.copy(rotation = it) } }
                "Opacity" -> { v = current.opacity; low = 0f; high = 1f; neutral = 1f; update = { current.copy(opacity = it) } }
                "Outline" -> { v = current.outline; low = 0f; high = 1f; neutral = 0f; update = { current.copy(outline = it) } }
                "Shadow" -> { v = current.shadow; low = 0f; high = 1f; neutral = 0f; update = { current.copy(shadow = it) } }
                else -> { v = current.letterSpacing; low = 0f; high = .3f; neutral = 0f; update = { current.copy(letterSpacing = it) } }
            }
            val reflectedSlide = numericSlide?.takeIf {
                it.current === document && it.generation == renderedGeneration
            }
            val entry = reflectedSlide?.entry ?: document
            val entryGeneration = reflectedSlide?.entryGeneration ?: renderedGeneration
            // A slider's own live updates must not remount it before its pointer is released.
            val control = remember(index, setting, enabled, entryGeneration, CaptionControlDocument(entry)) { Any() }
            val liveControl by rememberUpdatedState(control)
            var mounted by remember(control) { mutableStateOf(true) }
            DisposableEffect(control) { onDispose { mounted = false } }

            fun ownedSlide() = numericSlide?.takeIf { it.control === control && ownsNumericSlide(it) }

            fun ownsNumericControl() = captionMounted && mounted && enabled && liveCaption.enabled &&
                liveControl === control && (ownedSlide() != null ||
                    (renderedGeneration == captionGeneration && ownsCaptionNumericGesture?.invoke(entry, null) != false))

            key(control) {
                SingleAdjustment(
                    title = controls[setting], value = v, low = low, high = high,
                    enabled = enabled,
                    onReset = { if (ownsNumericControl()) change(update(neutral)) },
                    onChange = move@{ value ->
                        if (!ownsNumericControl()) return@move
                        val liveSlide = ownedSlide()
                        val previous = liveSlide?.current ?: document
                        val next = update(value)
                        if (previous.creative.text[index] == next) return@move
                        val updated = previous.creative.text.toMutableList().apply { this[index] = next }
                        val changed = previous.copy(creative = previous.creative.copy(text = updated))
                        captionGeneration++
                        numericSlide = CaptionNumericSlide(control, entry, changed, entryGeneration, captionGeneration,
                            liveSlide?.ownsGesture ?: ownsCaptionNumericGesture)
                        onSlide(changed)
                    },
                    onFinished = finish@{
                        if (!ownsNumericControl() || ownedSlide() == null) return@finish
                        // SetProgress can deliver both callbacks after the previous slider has retired.
                        numericSlide = null
                        captionGeneration++
                        onFinished()
                    }
                )
            }
        }
    }
}

@Composable
private fun TextBackdropControls(
    backdrop: TextBackdrop?,
    enabled: Boolean,
    onCommit: (TextBackdrop?) -> Unit,
    onSlide: (TextBackdrop) -> Unit,
    onFinished: () -> Unit
) {
    var editingOpacity by remember(backdrop != null) { mutableStateOf(false) }
    LazyRow(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("regular-text-background-actions"),
        contentPadding = PaddingValues(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        if (backdrop == null) {
            item { DockChip("Add text background", false, enabled) { onCommit(TextBackdrop()) } }
        } else {
            item { DockChip("Background color", !editingOpacity, enabled) { editingOpacity = false } }
            item { DockChip("Background opacity", editingOpacity, enabled) { editingOpacity = true } }
            item { DockChip("Remove text background", false, enabled) { onCommit(null) } }
        }
    }
    if (backdrop == null) return
    if (editingOpacity) {
        val default = TextBackdrop().opacity
        SingleAdjustment(
            title = "Background opacity", value = backdrop.opacity * 100f, low = 0f, high = 100f,
            enabled = enabled, valueSuffix = "%",
            onReset = { if (backdrop.opacity != default) onCommit(backdrop.copy(opacity = default)) },
            onChange = { onSlide(backdrop.copy(opacity = (it / 100f).coerceIn(0f, 1f))) },
            onFinished = onFinished
        )
    } else {
        PaletteBar(backdrop.color, { if (it != backdrop.color) onCommit(backdrop.copy(color = it)) },
            enabled, Modifier.testTag("regular-text-background-colors"))
    }
}

@Composable
fun DrawDeck(
    document: EditDocument,
    tool: CreativeToolState,
    onTool: (CreativeToolState) -> Unit,
    enabled: Boolean,
    onCommit: (EditDocument) -> Unit
) {
    var setting by remember { mutableIntStateOf(0) }
    LazyRow(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("regular-draw-actions"),
        contentPadding = PaddingValues(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        item { DockChip("Brush", !tool.erase && !tool.moveInk && !tool.transformInk, enabled) {
            onTool(tool.copy(erase = false, moveInk = false, transformInk = false))
        } }
        item { DockChip("Eraser", tool.erase, enabled) {
            onTool(tool.copy(erase = true, moveInk = false, transformInk = false))
        } }
        item { DockChip("Remove last stroke", false,
            enabled && document.creative.strokes.isNotEmpty(), bindAccessibilityAction = true) {
            onCommit(document.copy(creative = document.creative.withStrokes(document.creative.strokes.dropLast(1))))
        } }
        item { DockChip("Clear drawing", false,
            enabled && document.creative.strokes.isNotEmpty(), bindAccessibilityAction = true) {
            onCommit(document.copy(creative = document.creative.withStrokes(emptyList())))
        } }
        item { DockChip("Move stroke", tool.moveInk, enabled && document.creative.strokes.isNotEmpty()) {
            onTool(tool.copy(erase = false, moveInk = true, transformInk = false))
        } }
        item { DockChip("Transform stroke", tool.transformInk, enabled && document.creative.strokes.isNotEmpty()) {
            onTool(tool.copy(erase = false, moveInk = false, transformInk = true))
        } }
        if (!tool.moveInk && !tool.transformInk) {
            item { DockChip("Thickness", setting == 0, enabled) { setting = 0 } }
            item { DockChip("Opacity", setting == 1, enabled) { setting = 1 } }
        }
    }
    if (tool.moveInk) {
        Text("Touch a stroke and drag it to move.", color = EditorMuted, fontSize = 13.sp,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
        return
    }
    if (tool.transformInk) {
        Text("Tap a stroke to resize, rotate, or reorder it.", color = EditorMuted, fontSize = 13.sp,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
        return
    }
    PaletteBar(tool.inkColor, {
        onTool(tool.copy(inkColor = it, erase = false, moveInk = false, transformInk = false))
    }, enabled)
    SingleAdjustment(
        title = if (setting == 0) "Brush thickness" else "Brush opacity",
        value = if (setting == 0) tool.inkThickness else tool.inkOpacity,
        low = if (setting == 0) .0015f else 0f,
        high = if (setting == 0) .16f else 1f,
        enabled = enabled,
        onReset = {
            onTool(if (setting == 0) tool.copy(inkThickness = .012f)
                else tool.copy(inkOpacity = 1f))
        },
        onChange = {
            onTool(if (setting == 0) tool.copy(inkThickness = it)
                else tool.copy(inkOpacity = it))
        },
        onFinished = {}
    )
}

@Composable
fun ShapesDeck(
    document: EditDocument,
    tool: CreativeToolState,
    onTool: (CreativeToolState) -> Unit,
    enabled: Boolean,
    onCommit: (EditDocument) -> Unit,
    onSlide: (EditDocument) -> Unit,
    onFinished: () -> Unit,
    onCommitAndSelect: (EditDocument, CreativeToolState) -> Unit = { next, selected ->
        onCommit(next); onTool(selected)
    }
) {
    val layers = document.creative.shapes
    val atLimit = layers.size >= CreativeRaster.MAX_SHAPES
    val index = tool.shapeIndex.coerceIn(0, layers.lastIndex.coerceAtLeast(0))
    val current = layers.getOrNull(index)
    var setting by remember { mutableIntStateOf(0) }
    val settings = listOf("Color", "Width", "Height", "Rotation", "Thickness", "Opacity")
    fun change(next: ShapeOverlay, slide: Boolean = false) {
        if (current == null) return
        val copy = layers.toMutableList()
        copy[index] = next
        val nextDoc = document.copy(creative = document.creative.copy(shapes = copy))
        if (slide) onSlide(nextDoc) else onCommit(nextDoc)
    }
    LazyRow(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("regular-shape-layers"),
        contentPadding = PaddingValues(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        itemsIndexed(layers, key = { i, _ -> i }) { i, shape ->
            DockChip(shape.kind.label + " " + (i + 1), index == i, enabled) {
                onTool(tool.copy(shapeIndex = i))
            }
        }
        if (current != null) {
            item { DockChip("Fill", current.filled, enabled) {
                change(current.copy(filled = !current.filled))
            } }
            item { DockChip("Delete", false, enabled) {
                val remaining = layers.filterIndexed { i, _ -> i != index }
                onCommitAndSelect(document.copy(creative = document.creative.withShapes(remaining)),
                    tool.copy(shapeIndex = index.coerceAtMost(layers.lastIndex - 1).coerceAtLeast(0)))
            } }
        }
    }
    LazyRow(Modifier.fillMaxWidth().heightIn(min = 48.dp),
        contentPadding = PaddingValues(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        itemsIndexed(ShapeKind.entries) { _, kind ->
            DockChip("+ " + kind.label, false, enabled && !atLimit) {
                val added = layers + ShapeOverlay(kind = kind, color = tool.inkColor)
                onCommitAndSelect(document.copy(creative = document.creative.withShapes(added)),
                    tool.copy(shapeIndex = layers.size))
            }
        }
    }
    if (atLimit) {
        Text("Limit of ${CreativeRaster.MAX_SHAPES} shapes reached. Delete one to add another.",
            color = EditorWhite, fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 12.dp))
    }
    if (current == null) {
        Text("Add a shape, then drag to position and resize on the photo.",
            color = EditorWhite, fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp))
        return
    }
    LazyRow(Modifier.fillMaxWidth().heightIn(min = 48.dp),
        contentPadding = PaddingValues(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        item(key = "shape-actions") {
            RegularShapeActionsMenu(document, index, enabled) { next, selected ->
                onCommitAndSelect(next, tool.copy(shapeIndex = selected))
            }
        }
        itemsIndexed(settings) { i, name ->
            DockChip(name, setting == i, enabled) { setting = i }
        }
    }
    if (setting == 0) {
        PaletteBar(current.color, { change(current.copy(color = it)) }, enabled,
            modifier = Modifier.testTag("regular-shape-colors"))
    } else {
        val v: Float
        val low: Float
        val high: Float
        val neutral: Float
        val update: (Float) -> ShapeOverlay
        when (setting) {
            1 -> { v = current.width; low = .018f; high = 1f; neutral = .38f; update = { current.copy(width = it) } }
            2 -> { v = current.height; low = .018f; high = 1f; neutral = .25f; update = { current.copy(height = it) } }
            3 -> { v = current.rotation; low = -180f; high = 180f; neutral = 0f; update = { current.copy(rotation = it) } }
            4 -> { v = current.thickness; low = .002f; high = .1f; neutral = .009f; update = { current.copy(thickness = it) } }
            else -> { v = current.opacity; low = 0f; high = 1f; neutral = 1f; update = { current.copy(opacity = it) } }
        }
        SingleAdjustment(
            title = settings[setting], value = v, low = low, high = high, enabled = enabled,
            onReset = { change(update(neutral)) },
            onChange = { change(update(it), true) },
            onFinished = onFinished
        )
    }
}
