package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.ProEffectBrightnessRange
import com.greenezone.gzphotoeditor.editor.ProEffectInstance
import com.greenezone.gzphotoeditor.editor.ProEffectRangeChannel
import com.greenezone.gzphotoeditor.editor.ProGroupBevelLight
import com.greenezone.gzphotoeditor.editor.ProGroupShadow
import com.greenezone.gzphotoeditor.editor.ProGroupStroke
import com.greenezone.gzphotoeditor.editor.ProGroupStrokeColor
import com.greenezone.gzphotoeditor.editor.ProInsetBevel
import com.greenezone.gzphotoeditor.editor.ProDisplacement
import com.greenezone.gzphotoeditor.editor.ProDisplacementAxis
import com.greenezone.gzphotoeditor.editor.ProEffectOwner
import com.greenezone.gzphotoeditor.editor.ProEffectScope
import com.greenezone.gzphotoeditor.editor.ProEffectStack
import com.greenezone.gzphotoeditor.editor.ProPixelEffect
import com.greenezone.gzphotoeditor.editor.supportsIsolatedGroupOutput
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

internal data class ProOrderedEffectsTarget(
    val ownerId: String,
    val workId: Long,
    val owner: ProEffectOwner,
    val contentRevision: Long,
    val sourceRevision: Long = 0L
)

internal data class ProOrderedEffectTarget(val layer: ProOrderedEffectsTarget, val effectId: String)

internal enum class ProOrderedEffectSetting { STRENGTH, AMOUNT }

/** Owns the inline effect controls. Stack mutations and slider checkpoints belong to the workspace. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProOrderedEffectsPanel(
    target: ProOrderedEffectsTarget?,
    layerName: String,
    stack: ProEffectStack?,
    selectedId: String?,
    enabled: Boolean,
    canAdd: Boolean,
    unavailable: String?,
    onAdd: (ProOrderedEffectsTarget, ProPixelEffect) -> Unit,
    onSelect: (ProOrderedEffectTarget) -> Unit,
    onEnabled: (ProOrderedEffectTarget, Boolean) -> Unit,
    onStrength: ((ProOrderedEffectTarget, Int) -> Unit)? = null,
    onAmount: ((ProOrderedEffectTarget, Float) -> Unit)? = null,
    onValueFinished: ((ProOrderedEffectTarget, ProOrderedEffectSetting) -> Unit)? = null,
    onMoveBefore: (ProOrderedEffectTarget, String?) -> Unit,
    onRemove: (ProOrderedEffectTarget) -> Unit,
    onAddInsetBevel: ((ProOrderedEffectsTarget) -> Unit)? = null,
    onBrightnessRange: ((ProOrderedEffectTarget, ProEffectBrightnessRange?) -> Unit)? = null,
    onAddDisplacement: ((ProOrderedEffectsTarget, ProDisplacementAxis) -> Unit)? = null,
    onApplyGroupSettings: ((ProOrderedEffectTarget, ProEffectInstance) -> Boolean)? = null,
    onAddGroupShadow: ((ProOrderedEffectsTarget) -> Unit)? = null,
    onAddGroupOuterStroke: ((ProOrderedEffectsTarget) -> Unit)? = null,
    onGroupMask: ((ProOrderedEffectTarget) -> Unit)? = null
) {
    Column(
        Modifier.fillMaxWidth().testTag("pro-ordered-effects-panel").padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (target == null || (stack != null && stack.owner != target.owner)) {
            Text(unavailable ?: "Choose an image or adjustment layer to edit its effects.",
                color = EditorMuted, fontSize = 13.sp, modifier = Modifier.testTag("pro-effects-status"))
            return@Column
        }
        Text(
            "$layerName · Effects", color = EditorWhite, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("pro-effects-target")
        )
        val groupOutput = target.owner.scope == ProEffectScope.GROUP_OUTPUT
        val available = enabled && unavailable == null && (!groupOutput || onApplyGroupSettings != null)
        val records = stack?.effects.orEmpty()
        val selection = records.indexOfFirst { it.id == selectedId }
        val current = records.getOrNull(selection)
        // Keep the draft guard shared by callbacks from every effect selection in this deck.
        // A new owner, revision or locked state retires both the draft and its selection.
        var groupSettings by remember(target, available) { mutableStateOf<ProEffectInstance?>(null) }
        var groupSettingsEffectId by remember(target, available) { mutableStateOf(selectedId) }
        var groupSelectionRevision by remember(target, available) { mutableLongStateOf(0L) }
        val groupRange = remember(target, available) { mutableStateOf<EffectBrightnessDraft?>(null) }
        fun canChangeStack(): Boolean = !groupOutput || (groupSettings == null && groupRange.value == null)
        val stackAvailable = available && canChangeStack()
        val stackFull = records.size >= ProEffectStack.MAX_EFFECTS
        val mayAdd = stackAvailable && canAdd && !stackFull
        var choosing by remember(target, available, canAdd) { mutableStateOf(false) }
        if (unavailable != null) {
            Text(unavailable, color = EditorMuted, fontSize = 13.sp, modifier = Modifier.testTag("pro-effects-status"))
        }
        if (available && (stackFull || !canAdd)) {
            val limit = when {
                !stackFull -> "This project has reached its effect limit."
                groupOutput -> "This group has reached its effect limit."
                else -> "This layer has reached its effect limit."
            }
            Text(limit,
                color = EditorMuted, fontSize = 13.sp, modifier = Modifier.testTag("pro-effects-limit"))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (groupOutput && records.isEmpty() && !choosing) {
                EffectAction("Add Invert", "add", mayAdd, Modifier.weight(1f), groupTag = true) {
                    if (canChangeStack()) onAdd(target, ProPixelEffect.INVERT)
                }
            }
            TextButton(
                onClick = { if (canChangeStack()) choosing = !choosing }, enabled = mayAdd,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-effects-add").semantics {
                    stateDescription = if (choosing && mayAdd) "Expanded" else "Collapsed"
                }
            ) {
                Text(if (choosing && mayAdd) "Cancel add effect" else "Add effect",
                    color = if (mayAdd) EditorMint else EditorMuted)
            }
        }
        if (choosing && mayAdd) {
            val supported = ProPixelEffect.entries.filter {
                if (groupOutput) it.supportsIsolatedGroupOutput() else it != ProPixelEffect.NONE
            }
            for (row in supported.chunked(2)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (kind in row) {
                        EffectAction(kind.label, "add-" + kind.name.lowercase(), true, Modifier.weight(1f)) {
                            if (canChangeStack()) {
                                choosing = false
                                onAdd(target, kind)
                            }
                        }
                    }
                }
            }
            if (onAddInsetBevel != null) {
                EffectAction("Inset bevel", "add-inset-bevel", true) {
                    if (canChangeStack()) {
                        choosing = false
                        onAddInsetBevel(target)
                    }
                }
            }
            if (onAddGroupShadow != null && records.none { it.groupShadow }) {
                EffectAction("Offset shadow", "add-offset-shadow", true) {
                    if (canChangeStack()) {
                        choosing = false
                        onAddGroupShadow(target)
                    }
                }
            }
            if (onAddGroupOuterStroke != null && records.none { it.groupOuterStroke != null }) {
                EffectAction("Outer stroke", "add-outer-stroke", true) {
                    if (canChangeStack()) {
                        choosing = false
                        onAddGroupOuterStroke(target)
                    }
                }
            }
            if (!groupOutput && onAddDisplacement != null) {
                ProDisplacementAxis.entries.forEach { axis ->
                    val tag = if (axis == ProDisplacementAxis.HORIZONTAL) "add-displacement" else "add-vertical-displacement"
                    EffectAction(axis.label, tag, true) {
                        if (canChangeStack()) {
                            choosing = false
                            onAddDisplacement(target, axis)
                        }
                    }
                }
            }
        }
        if (records.isEmpty()) return@Column

        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup()
                .testTag("pro-effects-order"),
            horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically
        ) {
            records.forEachIndexed { index, instance ->
                EffectOrderChoice(instance, index + 1, selected = index == selection, enabled = stackAvailable) {
                    if (canChangeStack()) {
                        if (groupOutput && groupSettingsEffectId != instance.id) {
                            groupSettingsEffectId = instance.id
                            groupSelectionRevision++
                        }
                        choosing = false
                        onSelect(ProOrderedEffectTarget(target, instance.id))
                    }
                }
            }
        }
        if (current == null || choosing && mayAdd) return@Column

        val effect = ProOrderedEffectTarget(target, current.id)
        val displayed = groupSettings ?: current
        val settingsAvailable = available && groupRange.value == null
        fun ownsGroupSelection(): Boolean = groupSettingsEffectId == current.id && !choosing
        fun stageGroupSettings(edit: (ProEffectInstance) -> ProEffectInstance) {
            if (ownsGroupSelection() && groupRange.value == null) {
                groupSettings = edit(groupSettings ?: current).takeUnless { it == current }
            }
        }
        Text(current.label, color = EditorWhite, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.testTag("pro-effects-selected"))
        val strength = ((displayed.strength * 100f / 255f).roundToInt()).toString() + "%"
        EffectSlider(
            "Effect strength", strength, "strength", displayed.strength.toFloat(), 0f..255f, steps = 0,
            enabled = settingsAvailable,
            onChange = { next ->
                val rounded = next.roundToInt()
                if (groupOutput) {
                    stageGroupSettings { it.copy(strength = rounded) }
                } else if (rounded != current.strength) onStrength?.invoke(effect, rounded)
            },
            onFinished = { if (!groupOutput) onValueFinished?.invoke(effect, ProOrderedEffectSetting.STRENGTH) }
        )
        val displacementAxis = current.displacement?.axis
        if (displacementAxis != null) {
            DisplacementDistance(displacementAxis, current.amount, "amount", available,
                onChange = { if (it != current.amount) onAmount?.invoke(effect, it) },
                onFinished = { onValueFinished?.invoke(effect, ProOrderedEffectSetting.AMOUNT) })
        } else if (current.groupShadow) {
            val selectedRevision = groupSelectionRevision
            GroupShadowSettings(
                effect, displayed, settingsAvailable,
                ownsSelection = { selectedRevision == groupSelectionRevision && ownsGroupSelection() },
                onStage = ::stageGroupSettings
            )
        } else if (current.groupOuterStroke != null) {
            val widths = ProGroupStroke.widths
            val width = ProGroupStroke.width(displayed.amount)
            EffectSlider(
                "Stroke width", "$width px", "amount", width.toFloat(),
                widths.first.toFloat()..widths.last.toFloat(), steps = 0, enabled = settingsAvailable,
                onChange = { value ->
                    val selectedWidth = value.roundToInt().coerceIn(widths)
                    stageGroupSettings { it.copy(amount = ProGroupStroke.amount(selectedWidth)) }
                },
                onFinished = {}
            )
            Text("Stroke color", color = EditorWhite, fontSize = 13.sp)
            FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (color in ProGroupStrokeColor.entries) {
                    FilterChip(selected = displayed.groupOuterStroke == color, enabled = settingsAvailable,
                        onClick = { stageGroupSettings { it.copy(groupOuterStroke = color) } },
                        label = { Text(color.label) },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("pro-effects-stroke-${color.name.lowercase()}"))
                }
            }
        } else if (current.groupInsetBevel) {
            val width = (ProInsetBevel.groupWidthFraction(displayed.amount) * 10_000).roundToInt()
            val label = "${width / 100}.${(width % 100).toString().padStart(2, '0')}% of canvas"
            EffectSlider("Bevel width", label, "amount", displayed.amount, 0f..1f, steps = 0,
                enabled = settingsAvailable,
                onChange = { next -> stageGroupSettings { it.copy(amount = next) } },
                onFinished = {})
            Text("Light direction", color = EditorWhite, fontSize = 13.sp)
            FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (light in ProGroupBevelLight.entries) {
                    FilterChip(selected = displayed.groupBevelLight == light, enabled = settingsAvailable,
                        onClick = { stageGroupSettings { it.copy(groupBevelLight = light) } },
                        label = { Text(light.label) },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("pro-effects-group-light-${light.name.lowercase()}"))
                }
            }
        } else if (current.insetBevel != null) {
            EffectSlider("Bevel width", bevelWidthLabel(current.amount), "amount",
                current.amount, 0f..1f, steps = 0, enabled = available,
                onChange = { if (it != current.amount) onAmount?.invoke(effect, it) },
                onFinished = { onValueFinished?.invoke(effect, ProOrderedEffectSetting.AMOUNT) })
        } else if (current.kind == ProPixelEffect.THRESHOLD || current.kind == ProPixelEffect.POSTERIZE) {
            val threshold = current.kind == ProPixelEffect.THRESHOLD
            val quantity = if (threshold) (displayed.amount * 255f).roundToInt().toString()
                else (2 + displayed.amount * 6f).roundToInt().toString() + " levels"
            EffectSlider(
                if (threshold) "Threshold amount" else "Posterize amount", quantity, "amount",
                displayed.amount, 0f..1f, steps = if (threshold) 0 else 5, enabled = settingsAvailable,
                onChange = {
                    if (groupOutput) {
                        stageGroupSettings { draft -> draft.copy(amount = it) }
                    } else if (it != current.amount) onAmount?.invoke(effect, it)
                },
                onFinished = { if (!groupOutput) onValueFinished?.invoke(effect, ProOrderedEffectSetting.AMOUNT) }
            )
        }
        val pending = groupSettings
        if (pending != null && onApplyGroupSettings != null) {
            Text("Apply to update the preview.", color = EditorMuted, fontSize = 12.sp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                EffectAction("Apply settings", "apply-setting", available, Modifier.weight(1f)) {
                    if (groupSettings === pending &&
                        onApplyGroupSettings(effect, pending)) {
                        groupSettings = null
                    }
                }
                EffectAction("Cancel", "cancel-setting", available, Modifier.weight(1f)) {
                    if (groupSettings === pending) groupSettings = null
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            EffectAction("Move up", "move-up", stackAvailable && selection > 0, Modifier.weight(1f)) {
                if (canChangeStack()) records.getOrNull(selection - 1)?.let { onMoveBefore(effect, it.id) }
            }
            EffectAction("Move down", "move-down", stackAvailable && selection < records.lastIndex, Modifier.weight(1f)) {
                if (canChangeStack()) onMoveBefore(effect, records.getOrNull(selection + 2)?.id)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val subject = when {
                !groupOutput -> "effect"
                current.kind == ProPixelEffect.INVERT -> "Invert"
                else -> current.label
            }
            EffectAction(if (current.enabled) "Disable $subject" else "Enable $subject",
                if (groupOutput) "toggle" else "enabled", stackAvailable,
                Modifier.weight(1f), groupTag = groupOutput) {
                if (canChangeStack()) onEnabled(effect, !current.enabled)
            }
            EffectAction("Remove $subject", "remove", stackAvailable, Modifier.weight(1f), groupTag = groupOutput) {
                if (canChangeStack()) onRemove(effect)
            }
        }
        if (groupOutput && onGroupMask != null && current.acceptsGroupMask) {
            TextButton(enabled = stackAvailable,
                onClick = { if (canChangeStack() && ownsGroupSelection()) onGroupMask(effect) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-group-effect-mask-open")) {
                Text(if (current.groupMask == null) "Add effect mask" else "Edit effect mask")
            }
        }
        if (current.acceptsBrightnessRange && onBrightnessRange != null) {
            EffectBrightnessEditor(
                owner = effect,
                original = current.brightnessRange,
                enabled = available && groupSettings == null,
                outerStroke = current.groupOuterStroke != null,
                groupDraft = groupRange.takeIf { groupOutput },
                ownsGroupSelection = { ownsGroupSelection() && groupSettings == null }
            ) { onBrightnessRange(effect, it) }
        }
    }
}

private class EffectBrightnessDraft(initial: ProEffectBrightnessRange) {
    var range by mutableStateOf(initial)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EffectBrightnessEditor(
    owner: ProOrderedEffectTarget,
    original: ProEffectBrightnessRange?,
    enabled: Boolean,
    outerStroke: Boolean,
    groupDraft: MutableState<EffectBrightnessDraft?>?,
    ownsGroupSelection: () -> Boolean,
    apply: (ProEffectBrightnessRange?) -> Unit
) {
    val localDraft = remember(owner, original) { mutableStateOf<EffectBrightnessDraft?>(null) }
    var draft by (groupDraft ?: localDraft)
    DisposableEffect(owner, original) {
        onDispose { localDraft.value = null }
    }
    val openedDraft = draft
    val editing = openedDraft?.range
    fun ownsOpenDraft(): Boolean =
        groupDraft == null || (draft === openedDraft && ownsGroupSelection())
    if (editing == null) {
        val label = if (original == null) "Restrict effect range…"
            else "${original.channel.label} range · ${original.minimum}–${original.maximum}"
        EffectAction(label, "brightness-open", enabled) {
            if (draft == null && ownsOpenDraft()) {
                draft = EffectBrightnessDraft(original ?: ProEffectBrightnessRange(64, 191))
            }
        }
        return
    }
    Text("Input range", color = EditorWhite, fontSize = 13.sp)
    FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (channel in ProEffectRangeChannel.entries) {
            FilterChip(selected = channel == editing.channel, onClick = {
                if (ownsOpenDraft()) {
                    draft?.takeIf { it.range === editing }?.let { it.range = editing.copy(channel = channel) }
                }
            }, label = { Text(channel.label) }, enabled = enabled,
                modifier = Modifier.heightIn(min = 48.dp)
                    .testTag("pro-effects-range-channel-${channel.name.lowercase()}"))
        }
    }
    fun changeRange(edit: (ProEffectBrightnessRange) -> ProEffectBrightnessRange) {
        if (ownsOpenDraft()) draft?.let { it.range = edit(it.range) }
    }
    val rangeHelp = if (outerStroke) "Uses incoming group colors to choose which pixels generate the stroke."
        else "Uses the color entering this effect."
    Text("$rangeHelp Both limits are included.", color = EditorMuted, fontSize = 13.sp)
    val channelLabel = editing.channel.label.lowercase()
    EffectSlider("Minimum $channelLabel", editing.minimum.toString(), "brightness-min",
        editing.minimum.toFloat(), 0f..254f, steps = 0, enabled = enabled, onChange = { value ->
            changeRange {
                val lowerLimit = if (it.maximum == 255) 1 else 0
                it.copy(minimum = value.roundToInt().coerceIn(lowerLimit, it.maximum - 1))
            }
        }, onFinished = {})
    EffectSlider("Maximum $channelLabel", editing.maximum.toString(), "brightness-max",
        editing.maximum.toFloat(), 1f..255f, steps = 0, enabled = enabled, onChange = { value ->
            changeRange {
                val upperLimit = if (it.minimum == 0) 254 else 255
                it.copy(maximum = value.roundToInt().coerceIn(it.minimum + 1, upperLimit))
            }
        }, onFinished = {})
    EffectSlider("Soft edge", editing.softness.toString(), "brightness-softness",
        editing.softness.toFloat(), 0f..ProEffectBrightnessRange.MAX_SOFTNESS.toFloat(),
        steps = 0, enabled = enabled, onChange = { value ->
            changeRange { it.copy(softness = value.roundToInt()) }
        }, onFinished = {})
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        EffectAction("Apply range", "brightness-apply", enabled && editing != original, Modifier.weight(1f)) {
            if (ownsOpenDraft() && draft?.range === editing) {
                draft = null
                apply(editing)
            }
        }
        EffectAction("Cancel", "brightness-cancel", enabled, Modifier.weight(1f)) {
            if (ownsOpenDraft() && draft?.range === editing) draft = null
        }
    }
    if (original != null) EffectAction("Clear range", "brightness-clear", enabled) {
        if (ownsOpenDraft() && draft?.range === editing) {
            draft = null
            apply(null)
        }
    }
}

@Composable
private fun EffectOrderChoice(
    instance: ProEffectInstance,
    position: Int,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(14.dp)
    val closed = if (instance.enabled) "" else " · Off"
    Box(
        Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).testTag("pro-effect-instance-${instance.id}")
            .clip(shape).background(if (selected) Color(0xFF345548) else Color(0xFF292F3C))
            .border(if (selected) 1.5.dp else 1.dp, if (selected) EditorMint else Color(0xFF414B5B), shape)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .semantics { stateDescription = if (instance.enabled) "On" else "Off" }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            "$position. ${instance.label}$closed", color = if (selected && enabled) EditorWhite else EditorMuted,
            fontSize = 13.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1
        )
    }
}

@Composable
private fun EffectAction(
    label: String, tag: String, enabled: Boolean, modifier: Modifier = Modifier,
    groupTag: Boolean = false, onClick: () -> Unit
) {
    val prefix = if (groupTag) "pro-group-effect" else "pro-effects"
    TextButton(onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 48.dp)
        .widthIn(min = 48.dp).testTag("$prefix-$tag")) {
        Text(label, color = if (enabled) EditorMint else EditorMuted, textAlign = TextAlign.Center)
    }
}

@Composable
private fun GroupShadowSettings(
    owner: ProOrderedEffectTarget,
    effect: ProEffectInstance,
    enabled: Boolean,
    ownsSelection: () -> Boolean,
    onStage: ((ProEffectInstance) -> ProEffectInstance) -> Unit
) {
    val mounted = remember(owner, enabled) { AtomicBoolean(false) }
    DisposableEffect(mounted) {
        mounted.set(true)
        onDispose { mounted.set(false) }
    }
    fun stage(edit: (ProEffectInstance) -> ProEffectInstance) {
        if (enabled && mounted.get() && ownsSelection()) onStage(edit)
    }
    val distances = ProGroupShadow.distances
    val distance = ProGroupShadow.distance(effect.amount)
    EffectSlider(
        "Offset down and right", "$distance px", "amount", distance.toFloat(),
        distances.first.toFloat()..distances.last.toFloat(), steps = 0, enabled = enabled,
        onChange = { next ->
            val selectedDistance = next.roundToInt().coerceIn(distances)
            stage { it.copy(amount = ProGroupShadow.amount(selectedDistance)) }
        },
        onFinished = {}
    )
    val softness = effect.groupShadowSoftness
    val range = ProGroupShadow.softnesses
    EffectSlider(
        "Shadow softness", "$softness px", "shadow-softness", softness.toFloat(),
        range.first.toFloat()..range.last.toFloat(), steps = 0, enabled = enabled,
        onChange = { next ->
            stage { it.copy(groupShadowSoftness = next.roundToInt().coerceIn(range)) }
        },
        onFinished = {}
    )
    Text("Shadow color", color = EditorWhite, fontSize = 13.sp)
    FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (color in ProGroupStrokeColor.entries) {
            FilterChip(selected = effect.groupShadowColor == color, enabled = enabled,
                onClick = { stage { it.copy(groupShadowColor = color) } },
                label = { Text(color.label) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-effects-shadow-${color.name.lowercase()}"))
        }
    }
}

@Composable
private fun EffectSlider(
    label: String,
    quantity: String,
    tag: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    enabled: Boolean,
    onChange: (Float) -> Unit,
    onFinished: () -> Unit
) {
    Text("$label · $quantity", color = EditorWhite, fontSize = 13.sp,
        modifier = Modifier.testTag("pro-effects-$tag-value"))
    Slider(
        value = value, onValueChange = onChange, onValueChangeFinished = onFinished,
        enabled = enabled, valueRange = range, steps = steps,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("pro-effects-$tag").semantics {
            contentDescription = label
            stateDescription = quantity
        },
        colors = SliderDefaults.colors(thumbColor = EditorMint, activeTrackColor = EditorMint)
    )
}


@Composable
internal fun ProInsetBevelDraftPanel(
    name: String, draft: ProEffectInstance?, ready: Boolean, working: Boolean, error: String?,
    onWidth: (Float) -> Unit, onStrength: (Int) -> Unit,
    onApply: () -> Unit, onCancel: () -> Unit, displacementAxis: ProDisplacementAxis? = null
) {
    val displacement = displacementAxis != null
    val tag = if (displacement) "displacement" else "bevel"
    val label = displacementAxis?.label ?: "Inset bevel"
    val panel = if (displacement) "pro-displacement" else "pro-inset-bevel"
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("$panel-panel")) {
        Text("$label · $name", color = EditorWhite, fontSize = 15.sp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            EffectAction("Cancel", "$tag-cancel", !working, Modifier.weight(1f), onClick = onCancel)
            EffectAction(if (displacement) "Apply displacement" else "Apply bevel",
                "$tag-apply", ready && !working, Modifier.weight(1f), onClick = onApply)
        }
        Text(error ?: when {
            draft == null || working -> "Verifying the original photo…"
            !ready -> if (displacement) "Rendering displacement preview…" else "Rendering bevel preview…"
            else -> if (displacement) "Displacement preview ready." else "Bevel preview ready."
        }, color = EditorMuted, fontSize = 13.sp, modifier = Modifier.testTag("$panel-status"))
        if (draft != null) {
            if (displacementAxis != null) {
                DisplacementDistance(displacementAxis, draft.amount, "$tag-width", !working, onWidth)
            } else {
                Text("Light and shadow follow the photo's transparency edges.", color = EditorMuted, fontSize = 12.sp)
                EffectSlider("Bevel width", bevelWidthLabel(draft.amount), "$tag-width",
                    draft.amount, 0f..1f, steps = 0, enabled = !working,
                    onChange = onWidth, onFinished = {})
            }
            EffectSlider("Effect strength", ((draft.strength * 100f / 255).roundToInt()).toString() + "%",
                "$tag-strength", draft.strength.toFloat(), 0f..255f, steps = 0, enabled = !working,
                onChange = { onStrength(it.roundToInt()) }, onFinished = {})
        }
    }
}

@Composable
private fun DisplacementDistance(
    axis: ProDisplacementAxis,
    amount: Float, tag: String, enabled: Boolean, onChange: (Float) -> Unit, onFinished: () -> Unit = {}
) {
    val guidance = when (axis) {
        ProDisplacementAxis.HORIZONTAL ->
            "Brighter areas in the photo before effects sample farther right. The layer keeps its original alpha."
        ProDisplacementAxis.VERTICAL ->
            "Brighter areas in the photo before effects sample farther down. The layer keeps its original alpha."
    }
    Text(guidance, color = EditorMuted, fontSize = 12.sp)
    EffectSlider("Distance", "${ProDisplacement.sourceDistance(amount)} photo px", tag,
        amount, 0f..1f, steps = ProDisplacement.MAX_PIXELS - 1, enabled = enabled,
        onChange = onChange, onFinished = onFinished)
}

private fun bevelWidthLabel(amount: Float): String {
    val tenths = (ProInsetBevel.widthFraction(amount) * 1000).roundToInt()
    return "${tenths / 10}.${tenths % 10}% of the shorter edge"
}
