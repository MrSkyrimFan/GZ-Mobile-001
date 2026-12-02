package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProSelectionRefinement
import com.greenezone.gzphotoeditor.editor.ProSelectionRefinementKind
import kotlin.math.roundToInt

/** Captured target and reference grid for a specific version of the draft selection. */
internal data class ProSelectionRefinementTarget(
    val ownerId: String,
    val workId: Long,
    val layerId: String,
    val contentRevision: Long,
    val selectionRevision: Long,
    val artboard: ProPixelSize,
    val sourceRevision: Long = 0L
)

internal data class ProSelectionRefinementSpec(
    val kind: ProSelectionRefinementKind = ProSelectionRefinementKind.GROW,
    val radiusPx: Int = 4
) {
    init {
        require(radiusPx in 1..ProSelectionRefinement.MAX_RADIUS)
    }
}

internal data class ProSelectionRefinementPanelState(
    val target: ProSelectionRefinementTarget,
    val spec: ProSelectionRefinementSpec = ProSelectionRefinementSpec(),
    val previewed: ProSelectionRefinementSpec? = null,
    val rendering: Boolean = false,
    val message: String? = null
)

/** Only the workspace can generate coverage or apply a change to the current selection. */
@Composable
internal fun ProSelectionRefinementPanel(
    target: ProSelectionRefinementTarget?,
    layerName: String,
    state: ProSelectionRefinementPanelState?,
    enabled: Boolean,
    unavailable: String?,
    onChange: (ProSelectionRefinementTarget, ProSelectionRefinementSpec) -> Unit,
    onPreview: (ProSelectionRefinementTarget, ProSelectionRefinementSpec) -> Unit,
    onApply: (ProSelectionRefinementTarget, ProSelectionRefinementSpec) -> Unit,
    onRevert: (ProSelectionRefinementTarget) -> Unit,
    featherOnly: Boolean = false
) {
    Column(
        Modifier.fillMaxWidth().testTag("pro-selection-refinement-panel").padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (target == null || state?.target != target) {
            RefinementStatus(unavailable ?: "Draw a selection on an editable layer first.")
            return@Column
        }
        val current = checkNotNull(state)
        val spec = current.spec
        val available = enabled && unavailable == null && !current.rendering
        val ready = current.previewed == spec && !current.rendering
        Text(
            "$layerName · Selection", color = EditorWhite, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("pro-selection-refinement-target")
        )
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val kinds = if (featherOnly) listOf(ProSelectionRefinementKind.FEATHER) else ProSelectionRefinementKind.entries
            kinds.forEach { kind ->
                RefinementChoice(kind, spec.kind == kind, available, Modifier.weight(1f)) {
                    if (kind != spec.kind) onChange(target, spec.copy(kind = kind))
                }
            }
        }
        val radius = "${spec.radiusPx} px"
        Text(
            "Radius $radius on the ${target.artboard.width} × ${target.artboard.height} artboard",
            color = EditorWhite, fontSize = 13.sp, modifier = Modifier.testTag("pro-selection-refinement-units")
        )
        Slider(
            value = spec.radiusPx.toFloat(),
            onValueChange = {
                val next = it.roundToInt()
                if (next != spec.radiusPx) onChange(target, spec.copy(radiusPx = next))
            },
            enabled = available,
            steps = ProSelectionRefinement.MAX_RADIUS - 2,
            valueRange = 1f..ProSelectionRefinement.MAX_RADIUS.toFloat(),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("pro-selection-refinement-radius")
                .semantics {
                    contentDescription = "Artboard radius"
                    stateDescription = radius
                },
            colors = SliderDefaults.colors(thumbColor = EditorMint, activeTrackColor = EditorMint)
        )
        val status = when {
            current.rendering -> "Preparing the refinement preview…"
            unavailable != null -> unavailable
            !enabled -> "Finish the current operation first."
            !current.message.isNullOrBlank() -> current.message
            ready -> "Apply to keep this change, or revert to see the original selection."
            current.previewed != null -> "Preview again to see the new settings."
            else -> when (spec.kind) {
                ProSelectionRefinementKind.GROW -> "Grow extends the selection past its edge."
                ProSelectionRefinementKind.SHRINK -> "Shrink pulls the selection edge inward."
                ProSelectionRefinementKind.FEATHER -> "Feather softens the selection edge."
            }
        }
        RefinementStatus(status)
        RefinementButton("Preview refinement", "preview", available && !ready) { onPreview(target, spec) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            RefinementButton("Revert preview", "revert", current.rendering || (available && current.previewed != null),
                Modifier.weight(1f)) { onRevert(target) }
            RefinementButton("Apply refinement", "apply", available && ready, Modifier.weight(1f)) {
                onApply(target, spec)
            }
        }
    }
}

@Composable
private fun RefinementStatus(message: String) {
    Text(message, color = EditorMuted, fontSize = 13.sp,
        modifier = Modifier.testTag("pro-selection-refinement-status").semantics {
            liveRegion = LiveRegionMode.Polite
        })
}

@Composable
private fun RefinementChoice(
    kind: ProSelectionRefinementKind,
    selected: Boolean,
    enabled: Boolean,
    modifier: Modifier,
    onClick: () -> Unit
) {
    val label = when (kind) {
        ProSelectionRefinementKind.GROW -> "Grow"
        ProSelectionRefinementKind.SHRINK -> "Shrink"
        ProSelectionRefinementKind.FEATHER -> "Feather"
    }
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier.heightIn(min = 48.dp).testTag("pro-selection-refinement-" + kind.name.lowercase())
            .clip(shape).background(if (selected) Color(0xFF345548) else Color(0xFF292F3C))
            .border(if (selected) 1.5.dp else 1.dp, if (selected) EditorMint else Color(0xFF414B5B), shape)
            .selectable(selected, enabled, Role.RadioButton, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label, color = if (selected && enabled) EditorWhite else EditorMuted,
            fontSize = 13.sp, textAlign = TextAlign.Center,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
        )
    }
}

@Composable
private fun RefinementButton(
    label: String,
    tag: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    TextButton(onClick = onClick, enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp).testTag("pro-selection-refinement-$tag")) {
        Text(label, color = if (enabled) EditorMint else EditorMuted, textAlign = TextAlign.Center)
    }
}
