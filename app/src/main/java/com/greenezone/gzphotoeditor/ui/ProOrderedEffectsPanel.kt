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
import androidx.compose.runtime.getValue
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
import com.greenezone.gzphotoeditor.editor.ProInsetBevel
import com.greenezone.gzphotoeditor.editor.ProDisplacement
import com.greenezone.gzphotoeditor.editor.ProEffectOwner
import com.greenezone.gzphotoeditor.editor.ProEffectScope
import com.greenezone.gzphotoeditor.editor.ProEffectStack
import com.greenezone.gzphotoeditor.editor.ProPixelEffect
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

/** Owns only the inline chooser. Stack mutations and slider checkpoints belong to the workspace. */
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
    onStrength: (ProOrderedEffectTarget, Int) -> Unit,
    onAmount: (ProOrderedEffectTarget, Float) -> Unit,
    onValueFinished: (ProOrderedEffectTarget, ProOrderedEffectSetting) -> Unit,
    onMoveBefore: (ProOrderedEffectTarget, String?) -> Unit,
    onRemove: (ProOrderedEffectTarget) -> Unit,
    onAddInsetBevel: ((ProOrderedEffectsTarget) -> Unit)? = null,
    onBrightnessRange: ((ProOrderedEffectTarget, ProEffectBrightnessRange?) -> Unit)? = null,
    onAddDisplacement: ((ProOrderedEffectsTarget) -> Unit)? = null
) {
    Column(
        Modifier.fillMaxWidth().testTag("pro-ordered-effects-panel").padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (target == null || target.owner.scope == ProEffectScope.GROUP_OUTPUT ||
            (stack != null && stack.owner != target.owner)) {
            Text(unavailable ?: "Choose an image or adjustment layer to edit its effects.",
                color = EditorMuted, fontSize = 13.sp, modifier = Modifier.testTag("pro-effects-status"))
            return@Column
        }
        Text(
            "$layerName · Effects", color = EditorWhite, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("pro-effects-target")
        )
        val available = enabled && unavailable == null
        val records = stack?.effects.orEmpty()
        val mayAdd = available && canAdd && records.size < ProEffectStack.MAX_EFFECTS
        var choosing by remember(target, available, canAdd) { mutableStateOf(false) }
        if (unavailable != null) {
            Text(unavailable, color = EditorMuted, fontSize = 13.sp, modifier = Modifier.testTag("pro-effects-status"))
        }
        TextButton(
            onClick = { choosing = !choosing }, enabled = mayAdd,
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-effects-add").semantics {
                stateDescription = if (choosing && mayAdd) "Expanded" else "Collapsed"
            }
        ) {
            Text(if (choosing && mayAdd) "Cancel add effect" else "Add effect",
                color = if (mayAdd) EditorMint else EditorMuted)
        }
        if (choosing && mayAdd) {
            val supported = ProPixelEffect.entries.filter { it != ProPixelEffect.NONE }
            for (row in supported.chunked(2)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (kind in row) {
                        EffectAction(kind.label, "add-" + kind.name.lowercase(), true, Modifier.weight(1f)) {
                            choosing = false
                            onAdd(target, kind)
                        }
                    }
                }
            }
            if (onAddInsetBevel != null) {
                EffectAction("Inset bevel", "add-inset-bevel", true) {
                    choosing = false
                    onAddInsetBevel(target)
                }
            }
            if (onAddDisplacement != null) {
                EffectAction("Displace horizontally", "add-displacement", true) {
                    choosing = false
                    onAddDisplacement(target)
                }
            }
        }
        if (records.isEmpty()) return@Column

        val selection = records.indexOfFirst { it.id == selectedId }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup()
                .testTag("pro-effects-order"),
            horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically
        ) {
            records.forEachIndexed { index, instance ->
                EffectOrderChoice(instance, index + 1, selected = index == selection, enabled = available) {
                    choosing = false
                    onSelect(ProOrderedEffectTarget(target, instance.id))
                }
            }
        }
        if (selection < 0 || choosing && mayAdd) return@Column

        val current = records[selection]
        val effect = ProOrderedEffectTarget(target, current.id)
        Text(current.label, color = EditorWhite, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.testTag("pro-effects-selected"))
        val strength = ((current.strength * 100f / 255f).roundToInt()).toString() + "%"
        EffectSlider(
            "Effect strength", strength, "strength", current.strength.toFloat(), 0f..255f, steps = 0,
            enabled = available,
            onChange = { next ->
                val rounded = next.roundToInt()
                if (rounded != current.strength) onStrength(effect, rounded)
            },
            onFinished = { onValueFinished(effect, ProOrderedEffectSetting.STRENGTH) }
        )
        if (current.displacement != null) {
            DisplacementDistance(current.amount, "amount", available,
                onChange = { if (it != current.amount) onAmount(effect, it) },
                onFinished = { onValueFinished(effect, ProOrderedEffectSetting.AMOUNT) })
        } else if (current.insetBevel != null) {
            EffectSlider("Bevel width", bevelWidthLabel(current.amount), "amount",
                current.amount, 0f..1f, steps = 0, enabled = available,
                onChange = { if (it != current.amount) onAmount(effect, it) },
                onFinished = { onValueFinished(effect, ProOrderedEffectSetting.AMOUNT) })
        } else if (current.kind == ProPixelEffect.THRESHOLD || current.kind == ProPixelEffect.POSTERIZE) {
            val threshold = current.kind == ProPixelEffect.THRESHOLD
            val quantity = if (threshold) (current.amount * 255f).roundToInt().toString()
                else (2 + current.amount * 6f).roundToInt().toString() + " levels"
            EffectSlider(
                if (threshold) "Threshold amount" else "Posterize amount", quantity, "amount",
                current.amount, 0f..1f, steps = if (threshold) 0 else 5, enabled = available,
                onChange = { if (it != current.amount) onAmount(effect, it) },
                onFinished = { onValueFinished(effect, ProOrderedEffectSetting.AMOUNT) }
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            EffectAction("Move up", "move-up", available && selection > 0, Modifier.weight(1f)) {
                records.getOrNull(selection - 1)?.let { onMoveBefore(effect, it.id) }
            }
            EffectAction("Move down", "move-down", available && selection < records.lastIndex, Modifier.weight(1f)) {
                onMoveBefore(effect, records.getOrNull(selection + 2)?.id)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            EffectAction(if (current.enabled) "Disable effect" else "Enable effect", "enabled",
                available, Modifier.weight(1f)) { onEnabled(effect, !current.enabled) }
            EffectAction("Remove effect", "remove", available, Modifier.weight(1f)) { onRemove(effect) }
        }
        if (current.spatialSource == null && onBrightnessRange != null) {
            EffectBrightnessEditor(effect, current.brightnessRange, available) { onBrightnessRange(effect, it) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EffectBrightnessEditor(
    owner: ProOrderedEffectTarget, original: ProEffectBrightnessRange?, enabled: Boolean,
    apply: (ProEffectBrightnessRange?) -> Unit
) {
    var draft by remember(owner, original) { mutableStateOf<ProEffectBrightnessRange?>(null) }
    DisposableEffect(owner, original) {
        onDispose { draft = null }
    }
    val editing = draft
    if (editing == null) {
        val label = if (original == null) "Restrict effect range…"
            else "${original.channel.label} range · ${original.minimum}–${original.maximum}"
        EffectAction(label, "brightness-open", enabled) {
            if (draft == null) draft = original ?: ProEffectBrightnessRange(64, 191)
        }
        return
    }
    Text("Input range", color = EditorWhite, fontSize = 13.sp)
    FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (channel in ProEffectRangeChannel.entries) {
            FilterChip(selected = channel == editing.channel, onClick = {
                if (draft === editing) draft = editing.copy(channel = channel)
            }, label = { Text(channel.label) }, enabled = enabled,
                modifier = Modifier.heightIn(min = 48.dp)
                    .testTag("pro-effects-range-channel-${channel.name.lowercase()}"))
        }
    }
    Text("Uses the color entering this effect. Both limits are included.", color = EditorMuted, fontSize = 13.sp)
    val channelLabel = editing.channel.label.lowercase()
    EffectSlider("Minimum $channelLabel", editing.minimum.toString(), "brightness-min",
        editing.minimum.toFloat(), 0f..254f, steps = 0, enabled = enabled, onChange = { value ->
            draft = draft?.let {
                val lowerLimit = if (it.maximum == 255) 1 else 0
                it.copy(minimum = value.roundToInt().coerceIn(lowerLimit, it.maximum - 1))
            }
        }, onFinished = {})
    EffectSlider("Maximum $channelLabel", editing.maximum.toString(), "brightness-max",
        editing.maximum.toFloat(), 1f..255f, steps = 0, enabled = enabled, onChange = { value ->
            draft = draft?.let {
                val upperLimit = if (it.minimum == 0) 254 else 255
                it.copy(maximum = value.roundToInt().coerceIn(it.minimum + 1, upperLimit))
            }
        }, onFinished = {})
    EffectSlider("Soft edge", editing.softness.toString(), "brightness-softness",
        editing.softness.toFloat(), 0f..ProEffectBrightnessRange.MAX_SOFTNESS.toFloat(),
        steps = 0, enabled = enabled, onChange = { value ->
            draft = draft?.copy(softness = value.roundToInt())
        }, onFinished = {})
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        EffectAction("Apply range", "brightness-apply", enabled && editing != original, Modifier.weight(1f)) {
            if (draft === editing) {
                draft = null
                apply(editing)
            }
        }
        EffectAction("Cancel", "brightness-cancel", enabled, Modifier.weight(1f)) {
            if (draft === editing) draft = null
        }
    }
    if (original != null) EffectAction("Clear range", "brightness-clear", enabled) {
        if (draft === editing) {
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
            .semantics { stateDescription = if (instance.enabled) "Enabled" else "Disabled" }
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
    label: String, tag: String, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit
) {
    TextButton(onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 48.dp)
        .widthIn(min = 48.dp).testTag("pro-effects-$tag")) {
        Text(label, color = if (enabled) EditorMint else EditorMuted, textAlign = TextAlign.Center)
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
    onApply: () -> Unit, onCancel: () -> Unit, displacement: Boolean = false
) {
    val tag = if (displacement) "displacement" else "bevel"
    val label = if (displacement) "Displace horizontally" else "Inset bevel"
    val panel = if (displacement) "pro-displacement" else "pro-inset-bevel"
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("$panel-panel")) {
        Text("$label · $name", color = EditorWhite, fontSize = 15.sp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            EffectAction("Cancel", "$tag-cancel", !working, Modifier.weight(1f), onCancel)
            EffectAction(if (displacement) "Apply displacement" else "Apply bevel",
                "$tag-apply", ready && !working, Modifier.weight(1f), onApply)
        }
        Text(error ?: when {
            draft == null || working -> "Verifying the original photo…"
            !ready -> if (displacement) "Rendering displacement preview…" else "Rendering bevel preview…"
            else -> if (displacement) "Displacement preview ready." else "Bevel preview ready."
        }, color = EditorMuted, fontSize = 13.sp, modifier = Modifier.testTag("$panel-status"))
        if (draft != null) {
            if (displacement) {
                DisplacementDistance(draft.amount, "$tag-width", !working, onWidth)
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
    amount: Float, tag: String, enabled: Boolean, onChange: (Float) -> Unit, onFinished: () -> Unit = {}
) {
    Text("Brighter areas in the photo before effects sample farther right. The layer keeps its original alpha.",
        color = EditorMuted, fontSize = 12.sp)
    EffectSlider("Distance", "${ProDisplacement.sourceDistance(amount)} photo px", tag,
        amount, 0f..1f, steps = ProDisplacement.MAX_PIXELS - 1, enabled = enabled,
        onChange = onChange, onFinished = onFinished)
}

private fun bevelWidthLabel(amount: Float): String {
    val tenths = (ProInsetBevel.widthFraction(amount) * 1000).roundToInt()
    return "${tenths / 10}.${tenths % 10}% of the shorter edge"
}
