package com.greenezone.gzphotoeditor.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick as onAccessibilityClick
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.CropAdjustment
import com.greenezone.gzphotoeditor.editor.ColorBand
import com.greenezone.gzphotoeditor.editor.Control
import com.greenezone.gzphotoeditor.editor.ControlCatalog
import com.greenezone.gzphotoeditor.editor.CropRatio
import com.greenezone.gzphotoeditor.editor.CropMath
import com.greenezone.gzphotoeditor.editor.CropFrame
import com.greenezone.gzphotoeditor.editor.CurveChannel
import com.greenezone.gzphotoeditor.editor.CurveMath
import com.greenezone.gzphotoeditor.editor.CurvePoints
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.Look
import com.greenezone.gzphotoeditor.editor.Looks
import com.greenezone.gzphotoeditor.editor.Panel
import com.greenezone.gzphotoeditor.editor.PrivacyKind
import com.greenezone.gzphotoeditor.editor.RegularFrameControl
import com.greenezone.gzphotoeditor.editor.TextVerticalAlignment
import java.util.Locale

internal val EditorMint = Color(0xFF96E5C2)
internal val EditorWhite = Color(0xFFF2F5F6)
internal val EditorMuted = Color(0xFFB1BBC4)
internal val EditorSurface = Color(0xE6171C25)
private val ChipIdle = Color(0xFF292F3C)
private val ChipSelected = Color(0xFF345548)

enum class EditTab(val title: String) {
    LOOKS("Looks"),
    LIGHT("Light"),
    COLOR("Color"),
    MIXER("Mix"),
    GRADE("Grading"),
    DETAIL("Detail"),
    EFFECTS("Effects"),
    CURVES("Curves"),
    PRIVACY("Blur & cover"),
    TEXT("Text"),
    DRAW("Draw"),
    SHAPES("Shapes"),
    CROP("Crop"),
    STICKERS("Stickers"),
    FRAMES("Frames")
}

data class MixerTarget(val band: ColorBand = ColorBand.RED, val index: Int = 0) {
    init {
        require(index in 0..2)
    }
}

private const val EDGE_LIGHTENING_LABEL = "Edge lightening"

sealed interface DevelopDockTarget {
    val tab: EditTab

    data class Slider(override val tab: EditTab, val name: String) : DevelopDockTarget {
        init {
            require((tab == EditTab.EFFECTS && name == EDGE_LIGHTENING_LABEL) ||
                globalSliderControls(tab)?.any { it.name == name } == true)
        }
    }

    data class Curve(val channel: CurveChannel, val knot: Int) : DevelopDockTarget {
        override val tab = EditTab.CURVES

        init {
            require(knot in CurveMath.identity.values.indices)
        }
    }
}

private fun globalSliderControls(tab: EditTab): List<Control>? {
    val panel = when (tab) {
        EditTab.LIGHT -> Panel.LIGHT
        EditTab.COLOR -> Panel.COLOR
        EditTab.DETAIL -> Panel.DETAIL
        EditTab.EFFECTS -> Panel.FILM
        EditTab.GRADE -> Panel.GRADE
        else -> return null
    }
    return ControlCatalog.groups.getValue(panel)
}

/**
 * One active tool at a time. The editor is a canvas with a shallow bottom dock,
 * not a vertically scrolling list of fifty-six controls.
 */
@Composable
fun EditorDock(
    tab: EditTab,
    onTab: (EditTab) -> Unit,
    document: EditDocument,
    original: Bitmap?,
    thumbnails: List<Bitmap>,
    savedLooks: List<Look>,
    activeLook: String,
    busy: Boolean,
    selectedPrivacyIndex: Int,
    onSelectPrivacy: (Int) -> Unit,
    onAddPrivacy: (PrivacyKind) -> Unit,
    onDeletePrivacy: () -> Unit,
    onUndoPrivacyStroke: () -> Unit,
    onClearPrivacy: () -> Unit,
    onCommit: (EditDocument) -> Unit,
    onSlide: (EditDocument) -> Unit,
    onSlideFinished: () -> Unit,
    onSelectLook: (String, Grade) -> Unit,
    onAutoTone: (() -> Boolean) -> Unit,
    onAutoWB: (() -> Boolean) -> Unit,
    onSaveLook: () -> Unit,
    onSaveProject: () -> Unit,
    onProjects: () -> Unit,
    onOpen: () -> Unit,
    onCollage: () -> Unit = {},
    showCollage: Boolean = true,
    creativeTool: CreativeToolState = CreativeToolState(),
    onCreativeTool: (CreativeToolState) -> Unit = {},
    onNewText: () -> Unit = {},
    onEditText: () -> Unit = {},
    cropImageWidth: Int = 1,
    cropImageHeight: Int = 1,
    onHistogram: (() -> Unit)? = null,
    onCommitAndSelect: (EditDocument, CreativeToolState) -> Unit = { next, selected ->
        onCommit(next); onCreativeTool(selected)
    },
    onAddSticker: () -> Unit = {},
    onParagraphAlignment: ((Int, TextVerticalAlignment) -> Unit)? = null,
    onSavedLookFiles: (() -> Unit)? = null,
    ownsDevelopReset: (() -> Boolean)? = null,
    onDevelopControlTargetChange: (() -> Boolean)? = null,
    frameOwnerRevision: Pair<String, Long>? = null,
    mixerTarget: MixerTarget? = null,
    onMixerTarget: ((MixerTarget) -> Unit)? = null,
    developTarget: DevelopDockTarget? = null,
    onDevelopTarget: ((DevelopDockTarget) -> Unit)? = null,
    frameControl: RegularFrameControl? = null,
    onFrameControl: ((RegularFrameControl) -> Unit)? = null,
    cropAdjustment: CropAdjustment? = null,
    onCropAdjustment: ((CropAdjustment) -> Unit)? = null,
    allowEdgeLightening: Boolean = false,
    curveGestureEpoch: Long? = null,
    ownsCaptionNumericGesture: ((EditDocument, EditDocument?) -> Boolean)? = null
) {
    RegularDockSurface {
        when (tab) {
            EditTab.LOOKS -> LooksDeck(
                original, thumbnails, savedLooks, activeLook, !busy,
                onSelectLook, onSaveLook, onSavedLookFiles
            )
            EditTab.LIGHT, EditTab.COLOR, EditTab.DETAIL, EditTab.EFFECTS, EditTab.GRADE -> {
                if (tab == EditTab.LIGHT) AutoAdjustmentButton("Auto tone", !busy, onAutoTone)
                if (tab == EditTab.COLOR) AutoAdjustmentButton("Auto white balance", !busy, onAutoWB)
                GlobalDeck(tab, document, !busy, onCommit, onSlide, onSlideFinished,
                    ownsDevelopReset, onDevelopControlTargetChange, developTarget as? DevelopDockTarget.Slider, onDevelopTarget,
                    allowEdgeLightening = allowEdgeLightening && tab == EditTab.EFFECTS)
            }
            EditTab.MIXER -> MixerDeck(
                document, !busy, onCommit, onSlide, onSlideFinished, ownsDevelopReset, onDevelopControlTargetChange,
                mixerTarget, onMixerTarget
            )
            EditTab.CURVES -> CurveDeck(
                document, !busy, onCommit, onSlide, onSlideFinished, onDevelopControlTargetChange,
                selectedTarget = developTarget as? DevelopDockTarget.Curve,
                curveGestureEpoch = curveGestureEpoch,
                onTargetChange = onDevelopTarget
            )
            EditTab.PRIVACY -> PrivacyDeck(
                document, selectedPrivacyIndex, !busy, onSelectPrivacy, onAddPrivacy,
                onDeletePrivacy, onUndoPrivacyStroke, onClearPrivacy,
                onCommit, onSlide, onSlideFinished
            )
            EditTab.TEXT -> TextDeck(
                document, creativeTool, onCreativeTool, !busy, onNewText, onEditText,
                onCommit, onSlide, onSlideFinished,
                onParagraphAlignment = onParagraphAlignment, onCommitAndSelect = onCommitAndSelect,
                ownsCaptionNumericGesture = ownsCaptionNumericGesture
            )
            EditTab.STICKERS -> RegularStickerDeck(document, creativeTool, !busy, onCreativeTool, onAddSticker,
                onSlide, onSlideFinished, onCommitAndSelect)
            EditTab.DRAW -> DrawDeck(
                document, creativeTool, onCreativeTool, !busy, onCommit
            )
            EditTab.SHAPES -> ShapesDeck(
                document, creativeTool, onCreativeTool, !busy,
                onCommit, onSlide, onSlideFinished, onCommitAndSelect
            )
            EditTab.FRAMES -> RegularFrameDeck(
                document, !busy, onCommit, onSlide, onSlideFinished, onDevelopControlTargetChange,
                frameOwnerRevision, frameControl, onFrameControl
            )
            EditTab.CROP -> CropDeck(
                document, !busy, onCommit, onSlide, onSlideFinished,
                cropImageWidth, cropImageHeight, onDevelopControlTargetChange,
                cropAdjustment, onCropAdjustment
            )
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("photo-tools")
        ) {
            items(EditTab.entries) { item ->
                DockChip(
                    title = item.title,
                    selected = tab == item,
                    enabled = !busy,
                    onClick = { onTab(item) }
                )
            }
        }
    }
}

// Only the photo dock supplies a width. Other workspaces share DockChip and own their sizing.
private val LocalPhotoChipWidth = staticCompositionLocalOf<Dp?> { null }

@Composable
private fun RegularDockSurface(content: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Both ends of the widest padded rail must fit even when the label wraps.
        val limit = (maxWidth - 24.dp).coerceAtLeast(48.dp)
        CompositionLocalProvider(LocalPhotoChipWidth provides limit) {
            Column(
                modifier = Modifier.fillMaxWidth().background(EditorSurface)
                    .padding(top = 10.dp, bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
                content = content
            )
        }
    }
}

@Composable
private fun AutoAdjustmentButton(label: String, enabled: Boolean, onAdjust: (() -> Boolean) -> Unit) {
    val mounted = remember { mutableStateOf(true) }
    DisposableEffect(mounted) { onDispose { mounted.value = false } }
    key(mounted) {
        TextButton(onClick = {
            if (mounted.value) onAdjust { mounted.value }
        }, enabled = enabled, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
            Text(label, color = EditorMint)
        }
    }
}

@Composable
internal fun DockChip(
    title: String,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    DockChip(title, selected, enabled, bindAccessibilityAction = false, onClick = onClick)
}

@Composable
internal fun DockChip(
    title: String,
    selected: Boolean,
    enabled: Boolean,
    bindAccessibilityAction: Boolean,
    onClick: () -> Unit
) = DockChip(title, selected, enabled, bindAccessibilityAction, Modifier, onClick)

@Composable
internal fun DockChip(
    title: String,
    selected: Boolean,
    enabled: Boolean,
    bindAccessibilityAction: Boolean,
    modifier: Modifier,
    onClick: () -> Unit
) {
    val photoWidth = LocalPhotoChipWidth.current
    val action = if (bindAccessibilityAction && enabled) Modifier.semantics {
        onAccessibilityClick {
            onClick()
            true
        }
    } else Modifier
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) ChipSelected else ChipIdle)
            .then(if (selected) Modifier.semantics { this.selected = true } else Modifier)
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = if (selected) EditorMint else Color(0xFF414B5B),
                shape = RoundedCornerShape(14.dp)
            )
            .then(action)
            .clickable(enabled = enabled, onClick = onClick)
            .then(if (photoWidth == null) Modifier else Modifier.sizeIn(
                minWidth = 48.dp, maxWidth = photoWidth, minHeight = 48.dp
            ))
            .padding(horizontal = 14.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center
    ) {
        if (photoWidth == null) {
            Text(
                title,
                color = if (selected) EditorWhite else EditorMuted,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                lineHeight = TextUnit.Unspecified,
                maxLines = 1
            )
        } else {
            Text(
                AnnotatedString(title),
                color = if (selected) EditorWhite else EditorMuted,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                lineHeight = 16.sp,
                maxLines = Int.MAX_VALUE
            )
        }
    }
}

@Composable
private fun LooksDeck(
    original: Bitmap?,
    thumbnails: List<Bitmap>,
    savedLooks: List<Look>,
    activeLook: String,
    enabled: Boolean,
    onSelect: (String, Grade) -> Unit,
    onSave: () -> Unit,
    onFiles: (() -> Unit)?
) {
    val mounted = remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        mounted.value = true
        onDispose { mounted.value = false }
    }
    fun selectMountedLook(key: String, grade: Grade) {
        if (mounted.value) onSelect(key, grade)
    }

    val compactControls = LocalCompactPhotoControls.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        if (!compactControls) {
            Text(
                "SWIPE LOOKS  •  TAP TO APPLY",
                color = EditorMuted,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.sp,
                modifier = Modifier.weight(1f)
            )
        }
        if (onFiles != null) {
            TextButton(
                onClick = onFiles, enabled = enabled,
                modifier = (if (compactControls) Modifier.weight(1f) else Modifier).testTag("regular-look-files")
            ) {
                Text("Look files…", color = EditorMint, fontSize = 12.sp)
            }
        }
        TextButton(
            onClick = onSave, enabled = enabled,
            modifier = if (compactControls) Modifier.weight(1f) else Modifier
        ) {
            Text("Save my look", color = EditorMint, fontSize = 12.sp)
        }
    }
    LazyRow(
        modifier = Modifier.fillMaxWidth().height(107.dp).testTag("regular-look-tiles"),
        contentPadding = PaddingValues(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(key = "no-filter") {
            LookTile("None", "No look", thumbnails.getOrNull(0) ?: original, activeLook == "none", enabled) {
                selectMountedLook("none", Grade())
            }
        }
        itemsIndexed(Looks.all, key = { index, _ -> "preset-$index" }) { index, look ->
            LookTile(
                look.name, "Preset look ${look.name}", thumbnails.getOrNull(index + 1),
                activeLook == "preset-$index", enabled
            ) { selectMountedLook("preset-$index", look.grade) }
        }
        items(savedLooks, key = { "saved-" + it.name }) { look ->
            LookTile(
                look.name, "Saved look ${look.name}", null, activeLook == "saved-" + look.name, enabled
            ) { selectMountedLook("saved-" + look.name, look.grade) }
        }
    }
}

@Composable
private fun LookTile(
    title: String,
    accessibleLabel: String,
    bitmap: Bitmap?,
    isSelected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier.width(84.dp).clickable(enabled = enabled, onClick = onClick).semantics {
            this.selected = isSelected
            contentDescription = accessibleLabel
        },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(
            modifier = Modifier.size(width = 82.dp, height = 74.dp)
                .clip(RoundedCornerShape(13.dp))
                .background(ChipIdle)
                .border(if (isSelected) 2.dp else 1.dp,
                    if (isSelected) EditorMint else Color(0xFF555E68),
                    RoundedCornerShape(13.dp)),
            contentAlignment = Alignment.Center
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.matchParentSize().clip(RoundedCornerShape(12.dp)),
                    contentScale = ContentScale.Crop
                )
            } else {
                Text("★", color = EditorMint, fontSize = 23.sp)
            }
            if (isSelected) Box(
                modifier = Modifier.align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(9.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(EditorMint)
            )
        }
        Text(
            title,
            color = if (isSelected) EditorWhite else EditorMuted,
            fontSize = 11.sp,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
internal fun GradeAdjustmentDeck(
    edits: EditDocument, enabled: Boolean,
    commit: (EditDocument) -> Unit, slide: (EditDocument) -> Unit, finish: () -> Unit
) {
    var panel by remember { mutableStateOf(EditTab.LIGHT) }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(EditTab.LIGHT, EditTab.COLOR, EditTab.DETAIL, EditTab.EFFECTS,
            EditTab.GRADE, EditTab.MIXER, EditTab.CURVES).forEach {
            DockChip(it.title, panel == it, enabled) { panel = it }
        }
    }
    when (panel) {
        EditTab.MIXER -> MixerDeck(edits, enabled, commit, slide, finish)
        EditTab.CURVES -> CurveDeck(edits, enabled, commit, slide, finish)
        else -> GlobalDeck(panel, edits, enabled, commit, slide, finish)
    }
}

@Composable
private fun GlobalDeck(
    tab: EditTab,
    document: EditDocument,
    enabled: Boolean,
    onCommit: (EditDocument) -> Unit,
    onSlide: (EditDocument) -> Unit,
    onFinished: () -> Unit,
    ownsReset: (() -> Boolean)? = null,
    onControlTargetChange: (() -> Boolean)? = null,
    selectedTarget: DevelopDockTarget.Slider? = null,
    onTargetChange: ((DevelopDockTarget) -> Unit)? = null,
    allowEdgeLightening: Boolean = false
) {
    val controls = globalSliderControls(tab) ?: ControlCatalog.groups.getValue(Panel.GRADE)
    val controlNames = controls.map { it.name }.let { names ->
        if (allowEdgeLightening) names + EDGE_LIGHTENING_LABEL else names
    }
    var selected by remember(tab) { mutableIntStateOf(0) }
    var controlGeneration by remember(tab) { mutableIntStateOf(0) }
    val displayedGeneration = controlGeneration
    val controlMount = if (onControlTargetChange != null || ownsReset != null) {
        val mounted = remember(tab) { mutableStateOf(true) }
        DisposableEffect(mounted) { onDispose { mounted.value = false } }
        mounted
    } else null
    fun ownsControl(): Boolean =
        controlMount == null || (controlMount.value && displayedGeneration == controlGeneration)
    val ordinary = onControlTargetChange != null && ownsReset == null
    val resetMount = if (ordinary) {
        // A document echo replaces Reset without interrupting the slider's live drag.
        val mounted = remember(controlMount, displayedGeneration, document) { mutableStateOf(true) }
        DisposableEffect(mounted) { onDispose { mounted.value = false } }
        mounted
    } else null

    val savedName = selectedTarget?.takeIf { it.tab == tab }?.name
    val index = savedName?.let(controlNames::indexOf)?.takeIf { it >= 0 }
        ?: selected.coerceIn(0, controlNames.lastIndex)
    val control = controls.getOrNull(index)
    fun adjusted(value: Float): EditDocument =
        if (control != null) document.copy(grade = control.write(document.grade, value))
        else document.copy(edgeLightening = if (value == 0f) 0f else value)
    val photoDock = LocalPhotoChipWidth.current != null
    val measured = photoDock || tab == EditTab.DETAIL
    val minimumHeight = Modifier.heightIn(min = 48.dp)
    LazyRow(
        modifier = Modifier.fillMaxWidth().then(if (measured) minimumHeight else Modifier.height(44.dp))
            .then(if (photoDock) Modifier.testTag("regular-property-choices") else Modifier),
        contentPadding = PaddingValues(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        itemsIndexed(controlNames, key = { _, name -> name }) { i, name ->
            DockChip(
                title = name,
                selected = index == i,
                enabled = enabled,
                bindAccessibilityAction = false,
                modifier = if (measured) minimumHeight else Modifier,
                onClick = {
                    if (i != index && ownsControl() && onControlTargetChange?.invoke() != false) {
                        if (controlMount != null) controlGeneration += 1
                        if (onTargetChange == null) selected = i else onTargetChange(DevelopDockTarget.Slider(tab, name))
                    }
                }
            )
        }
    }
    key(controlMount?.let { displayedGeneration }) {
        SingleAdjustment(
            title = controlNames[index],
            value = control?.read?.invoke(document.grade) ?: document.edgeLightening,
            low = control?.min ?: 0f,
            high = control?.max ?: 1f,
            enabled = enabled,
            resetControlKey = resetMount ?: controlMount?.let { Triple(it, displayedGeneration, document) },
            onReset = {
                if (ownsControl() && resetMount?.value != false && ownsReset?.invoke() != false) {
                    if (ordinary) controlGeneration += 1
                    onCommit(adjusted(0f))
                }
            },
            onChange = { if (ownsControl()) onSlide(adjusted(it)) },
            onFinished = {
                if (ownsControl()) {
                    // Even a net-zero gesture must retire its progress and finish callbacks.
                    if (ordinary) controlGeneration += 1
                    onFinished()
                }
            }
        )
    }
}

@Composable
private fun MixerDeck(
    document: EditDocument,
    enabled: Boolean,
    onCommit: (EditDocument) -> Unit,
    onSlide: (EditDocument) -> Unit,
    onFinished: () -> Unit,
    ownsReset: (() -> Boolean)? = null,
    onControlTargetChange: (() -> Boolean)? = null,
    selectedTarget: MixerTarget? = null,
    onTargetChange: ((MixerTarget) -> Unit)? = null
) {
    var localTarget by remember { mutableStateOf(MixerTarget()) }
    val target = selectedTarget ?: localTarget
    var controlGeneration by remember { mutableIntStateOf(0) }
    val displayedGeneration = controlGeneration
    val controlMount = if (onControlTargetChange != null || ownsReset != null) {
        val mounted = remember { mutableStateOf(true) }
        DisposableEffect(mounted) { onDispose { mounted.value = false } }
        mounted
    } else null
    fun ownsControl(): Boolean =
        controlMount == null || (controlMount.value && displayedGeneration == controlGeneration)

    fun selectControl(next: MixerTarget) {
        if (next == target || !ownsControl() || onControlTargetChange?.invoke() == false) return
        if (controlMount != null) controlGeneration += 1
        if (onTargetChange == null) localTarget = next else onTargetChange(next)
    }

    val control = ControlCatalog.mixer.getValue(target.band)[target.index]
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        ColorBand.entries.forEach { item ->
            DockChip(item.label, target.band == item, enabled) {
                selectControl(target.copy(band = item))
            }
        }
    }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        listOf("Hue", "Saturation", "Luminance").forEachIndexed { i, name ->
            DockChip(name, target.index == i, enabled) {
                selectControl(target.copy(index = i))
            }
        }
    }
    key(controlMount?.let { displayedGeneration }) {
        SingleAdjustment(
            control.name, control.read(document.grade), control.min, control.max, enabled,
            resetControlKey = controlMount?.let { Triple(it, displayedGeneration, document) },
            onReset = {
                if (ownsControl() && ownsReset?.invoke() != false) {
                    onCommit(document.copy(grade = control.write(document.grade, 0f)))
                }
            },
            onChange = { if (ownsControl()) onSlide(document.copy(grade = control.write(document.grade, it))) },
            onFinished = { if (ownsControl()) onFinished() }
        )
    }
}

@Composable
internal fun CurveDeck(
    document: EditDocument,
    enabled: Boolean,
    onCommit: (EditDocument) -> Unit,
    onSlide: (EditDocument) -> Unit,
    onFinished: () -> Unit,
    onControlTargetChange: (() -> Boolean)? = null,
    selectedTarget: DevelopDockTarget.Curve? = null,
    curveGestureEpoch: Long? = null,
    onTargetChange: ((DevelopDockTarget) -> Unit)? = null
) {
    var localTarget by remember { mutableStateOf(DevelopDockTarget.Curve(CurveChannel.MASTER, 2)) }
    val target = selectedTarget ?: localTarget
    val mounted = remember { mutableStateOf(true) }
    DisposableEffect(mounted) {
        onDispose { mounted.value = false }
    }
    var controlRevision by remember { mutableIntStateOf(0) }
    val capturedRevision = controlRevision
    val activeChannel = target.channel
    val activeKnot = target.knot
    val points = CurveMath.get(document.grade, activeChannel)

    fun ownsControl(): Boolean = mounted.value && capturedRevision == controlRevision

    fun selectControl(next: DevelopDockTarget.Curve) {
        if (next == target || !ownsControl() || onControlTargetChange?.invoke() == false) return
        controlRevision += 1
        if (onTargetChange == null) localTarget = next else onTargetChange(next)
    }

    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp)
            .testTag("regular-curve-channels"),
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        CurveChannel.entries.forEach { item ->
            DockChip(item.title, activeChannel == item, enabled) {
                selectControl(target.copy(channel = item))
            }
        }
        key(capturedRevision) {
            DockChip("Reset", false, enabled) {
                if (ownsControl()) onCommit(document.copy(grade =
                    CurveMath.put(document.grade, activeChannel, CurveMath.identity)))
            }
        }
    }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        listOf("Black", "Shadows", "Midtone", "Highlights", "White").forEachIndexed { i, name ->
            DockChip(name, activeKnot == i, enabled) {
                selectControl(target.copy(knot = i))
            }
        }
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CurveThumb(points, Modifier.size(72.dp))
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f)) {
            key(capturedRevision, curveGestureEpoch) {
                SingleAdjustment(
                    title = activeChannel.title + " • " +
                        listOf("Black", "Shadows", "Mid", "Highlights", "White")[activeKnot],
                    value = points.values[activeKnot],
                    low = 0f,
                    high = 1f,
                    enabled = enabled,
                    onReset = {
                        if (ownsControl()) onCommit(document.copy(grade = CurveMath.put(
                            document.grade, activeChannel,
                            points.change(activeKnot, CurveMath.identity.values[activeKnot])
                        )))
                    },
                    onChange = {
                        if (ownsControl()) onSlide(document.copy(grade = CurveMath.put(
                            document.grade, activeChannel, points.change(activeKnot, it)
                        )))
                    },
                    onFinished = { if (ownsControl()) onFinished() },
                    horizontalPadding = 0
                )
            }
        }
    }
}

@Composable
internal fun CurveThumb(points: CurvePoints, modifier: Modifier = Modifier) {
    val curve = remember(points) { CurveMath.prepare(points) }
    Canvas(modifier.clip(RoundedCornerShape(8.dp)).background(Color(0xFF262E39))) {
        val path = Path()
        for (i in 0..64) {
            val x = i / 64f
            val y = curve.evaluate(x)
            if (i == 0) path.moveTo(x * size.width, (1f - y) * size.height)
            else path.lineTo(x * size.width, (1f - y) * size.height)
        }
        drawLine(Color(0xFF515D68), Offset(0f, size.height), Offset(size.width, 0f), 1f)
        drawPath(path, EditorMint, style = Stroke(width = 2.5f))
    }
}

@Composable
private fun CropDeck(
    document: EditDocument,
    enabled: Boolean,
    onCommit: (EditDocument) -> Unit,
    onSlide: (EditDocument) -> Unit,
    onFinished: () -> Unit,
    imageWidth: Int,
    imageHeight: Int,
    onTargetChange: (() -> Boolean)?,
    cropAdjustment: CropAdjustment?,
    onCropAdjustment: ((CropAdjustment) -> Unit)?
) {
    var localAdjustment by remember { mutableStateOf(CropAdjustment.STRAIGHTEN) }
    var adjustmentRevision by remember { mutableIntStateOf(0) }
    val displayedRevision = adjustmentRevision
    val displayed = if (onCropAdjustment == null) localAdjustment else cropAdjustment ?: CropAdjustment.STRAIGHTEN
    val straighten = displayed == CropAdjustment.STRAIGHTEN
    fun ownsAdjustment() = displayedRevision == adjustmentRevision
    fun selectAdjustment(target: CropAdjustment) {
        if (ownsAdjustment() && onTargetChange?.invoke() != false) {
            adjustmentRevision += 1
            val next = if (displayed == target) CropAdjustment.STRAIGHTEN else target
            if (onCropAdjustment == null) localAdjustment = next else onCropAdjustment(next)
        }
    }
    LazyRow(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("crop-transforms"),
        contentPadding = PaddingValues(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        item { DockChip("Rotate left", false, enabled) {
            onCommit(CropMath.rotate(document, imageWidth, imageHeight, clockwise = false))
        } }
        item { DockChip("Rotate right", false, enabled) {
            onCommit(CropMath.rotate(document, imageWidth, imageHeight, clockwise = true))
        } }
        item { DockChip(CropAdjustment.VERTICAL_UPRIGHT.title, displayed == CropAdjustment.VERTICAL_UPRIGHT, enabled) {
            selectAdjustment(CropAdjustment.VERTICAL_UPRIGHT)
        } }
        item { DockChip(CropAdjustment.HORIZONTAL_UPRIGHT.title, displayed == CropAdjustment.HORIZONTAL_UPRIGHT, enabled) {
            selectAdjustment(CropAdjustment.HORIZONTAL_UPRIGHT)
        } }
        item { DockChip("Flip horizontal", document.mirrored, enabled) {
            onCommit(document.copy(mirrored = !document.mirrored))
        } }
        item { DockChip("Flip vertical", document.flipVertical, enabled) {
            onCommit(document.copy(flipVertical = !document.flipVertical))
        } }
        item { DockChip("Reset crop", false, enabled) {
            onCommit(document.copy(crop = CropRatio.ORIGINAL, cropFrame = null,
                cropCenterX = .5f, cropCenterY = .5f, straightenDegrees = 0f,
                cropFrameRatioLocked = false, verticalUpright = 0f, horizontalUpright = 0f))
        } }
    }
    LazyRow(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        contentPadding = PaddingValues(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        items(CropRatio.entries) { ratio ->
            DockChip(ratio.label, document.crop == ratio, enabled) {
                val frame = when (ratio) {
                    CropRatio.ORIGINAL -> null
                    CropRatio.FREE -> CropFrame(.08f, .08f, .92f, .92f)
                    else -> CropMath.initial(imageWidth.coerceAtLeast(1),
                        imageHeight.coerceAtLeast(1), ratio)
                }
                onCommit(document.copy(crop = ratio, cropFrame = frame,
                    cropCenterX = .5f, cropCenterY = .5f, cropFrameRatioLocked = ratio.ratio != null))
            }
        }
    }
    Text(
        "Drag inside to move. Drag an edge or corner dot to resize.",
        color = EditorMuted, fontSize = 12.sp,
        modifier = Modifier.padding(horizontal = 13.dp)
    )
    fun adjust(value: Float): EditDocument = when (displayed) {
        CropAdjustment.STRAIGHTEN -> document.copy(straightenDegrees = value)
        CropAdjustment.VERTICAL_UPRIGHT -> document.copy(verticalUpright = (value / 100f).coerceIn(-1f, 1f))
        CropAdjustment.HORIZONTAL_UPRIGHT -> document.copy(horizontalUpright = (value / 100f).coerceIn(-1f, 1f))
    }
    val value = when (displayed) {
        CropAdjustment.STRAIGHTEN -> document.straightenDegrees
        CropAdjustment.VERTICAL_UPRIGHT -> document.verticalUpright * 100f
        CropAdjustment.HORIZONTAL_UPRIGHT -> document.horizontalUpright * 100f
    }
    key(displayed, displayedRevision) {
        SingleAdjustment(
            title = displayed.title,
            value = value,
            low = if (straighten) -15f else -100f,
            high = if (straighten) 15f else 100f,
            enabled = enabled,
            valueSuffix = if (straighten) "°" else "%",
            onReset = { if (ownsAdjustment()) onCommit(adjust(0f)) },
            onChange = { if (ownsAdjustment()) onSlide(adjust(it)) },
            onFinished = { if (ownsAdjustment()) onFinished() }
        )
    }
}
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun SingleAdjustment(
    title: String,
    value: Float,
    low: Float,
    high: Float,
    enabled: Boolean,
    onReset: () -> Unit,
    onChange: (Float) -> Unit,
    onFinished: () -> Unit,
    valueSuffix: String = "",
    horizontalPadding: Int = 14,
    resetControlKey: Any? = null,
    inlineAction: (@Composable () -> Unit)? = null
) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = horizontalPadding.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val actionsBelow = inlineAction != null && (maxWidth < 340.dp || LocalDensity.current.fontScale >= 1.5f)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                maxItemsInEachRow = if (actionsBelow) 1 else 2
            ) {
                Row(
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).align(Alignment.CenterVertically)
                        .testTag("regular-adjustment-summary"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(title, color = EditorWhite, fontWeight = FontWeight.Medium, fontSize = 14.sp,
                        modifier = Modifier.weight(1f))
                    Text(String.format(Locale.US, "%+.2f", value) + valueSuffix,
                        color = EditorMint, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
                Row(Modifier.align(Alignment.CenterVertically), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    inlineAction?.invoke()
                    // A retained accessibility action must belong to the same mounted Reset control.
                    key(resetControlKey) {
                        TextButton(
                            onClick = onReset,
                            enabled = enabled,
                            modifier = Modifier.sizeIn(minWidth = 70.dp, minHeight = 48.dp),
                            contentPadding = PaddingValues(horizontal = 4.dp)
                        ) {
                            Text("Reset", color = EditorMint, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
        Slider(
            modifier = Modifier.fillMaxWidth().height(48.dp)
                .semantics { contentDescription = "Adjust " + title },
            value = value.coerceIn(low, high),
            valueRange = low..high,
            enabled = enabled,
            onValueChange = onChange,
            onValueChangeFinished = onFinished,
            colors = SliderDefaults.colors(
                thumbColor = EditorMint,
                activeTrackColor = EditorMint,
                inactiveTrackColor = Color(0xFF505967)
            ),
            thumb = {
                // Material measures the inner gesture area from the track and thumb slots.
                Box(Modifier.width(19.dp).height(48.dp), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier.size(19.dp)
                            .clip(CircleShape)
                            .background(if (enabled) EditorMint else EditorMuted)
                            .border(2.dp, Color(0xFF1C2530), CircleShape)
                    )
                }
            },
            track = { sliderState ->
                Canvas(Modifier.fillMaxWidth().height(6.dp)) {
                    val fraction = ((sliderState.value - low) / (high - low)).coerceIn(0f, 1f)
                    val neutral = if (low < 0f && high > 0f) (-low / (high - low)) else 0f
                    val start = minOf(fraction, neutral)
                    val end = maxOf(fraction, neutral)
                    val round = CornerRadius(size.height / 2f, size.height / 2f)
                    drawRoundRect(color = Color(0xFF56606F), cornerRadius = round)
                    if (end - start > .001f) {
                        drawRoundRect(
                            color = EditorMint,
                            topLeft = Offset(size.width * start, 0f),
                            size = Size(size.width * (end - start), size.height),
                            cornerRadius = round
                        )
                    }
                    if (low < 0f && high > 0f) {
                        val x = neutral * size.width
                        drawLine(
                            color = Color(0xFFF1F7F6).copy(alpha = .65f),
                            start = Offset(x, -5f),
                            end = Offset(x, size.height + 5f),
                            strokeWidth = 2f
                        )
                    }
                }
            }
        )
    }
}
