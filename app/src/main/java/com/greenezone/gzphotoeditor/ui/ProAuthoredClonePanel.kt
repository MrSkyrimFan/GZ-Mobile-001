package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.ProAuthoredClone
import com.greenezone.gzphotoeditor.editor.ProCloneOperation
import com.greenezone.gzphotoeditor.editor.ProCloneOperationKind
import com.greenezone.gzphotoeditor.editor.ProCloneSampling
import kotlin.math.roundToInt

internal enum class ProAuthoredRepairKind(val title: String, val stroke: String) {
    CLONE("Continuous clone", "clone"), HEAL("Sampled heal", "heal"),
    PATCH("Match patch", "repair"), FILL("Fill from edges", "fill"),
    BLEND("Seamless blend", "blend");

    val needsDonor: Boolean get() = this == CLONE || this == HEAL || this == BLEND
    val samplesStack: Boolean get() = this == CLONE || this == HEAL
    val usesSmallPatch: Boolean get() = this == FILL || this == BLEND
}

internal enum class ProCloneDonorMode(val label: String) {
    FIXED("Fixed donor"), ALIGNED("Aligned donor")
}

internal data class ProCloneBrush(
    val radius: Float = .04f,
    val hardness: Float = 1f,
    val strength: Int = 255
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProAuthoredClonePanel(
    layerName: String,
    strokeCount: Int,
    brush: ProCloneBrush,
    donorChosen: Boolean,
    checkingDonor: Boolean,
    enabled: Boolean,
    capturing: Boolean,
    kind: ProAuthoredRepairKind = ProAuthoredRepairKind.CLONE,
    maximumRadius: Float = ProAuthoredClone.MAX_RADIUS,
    onBrush: (ProCloneBrush) -> Unit,
    onClearDonor: () -> Unit,
    onBack: () -> Unit,
    onCancelCapture: (() -> Unit)? = null,
    donorMode: ProCloneDonorMode = ProCloneDonorMode.FIXED,
    alignmentSet: Boolean = false,
    onDonorMode: (ProCloneDonorMode) -> Unit = {},
    sampling: ProCloneSampling = ProCloneSampling.ORIGINAL,
    availableSampling: List<ProCloneSampling> = listOf(ProCloneSampling.ORIGINAL),
    onSampling: (ProCloneSampling) -> Unit = {},
    onEditDonors: (() -> Unit)? = null,
    onEditFills: (() -> Unit)? = null,
    onEditStrength: (() -> Unit)? = null
) {
    Column(Modifier.padding(horizontal = 12.dp).testTag("pro-authored-clone-panel")) {
        TextButton(onClick = onBack, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)
            .testTag("pro-authored-clone-back")) { Text("Stamp and repair") }
        Text("${kind.title} · $layerName", color = EditorWhite, fontSize = 15.sp)
        if (kind == ProAuthoredRepairKind.HEAL) {
            Text("Transfer the donor’s texture while keeping the target’s local color and light. Use opaque areas.",
                color = EditorMuted, fontSize = 13.sp)
        }
        val status = when {
            capturing && kind == ProAuthoredRepairKind.BLEND -> "Blending the donor into the marked area…"
            capturing && kind == ProAuthoredRepairKind.PATCH -> "Finding a matching patch in the original photo…"
            capturing && kind == ProAuthoredRepairKind.FILL -> "Blending the edges of the marked area…"
            capturing && sampling != ProCloneSampling.ORIGINAL -> "Capturing the donor from the sampled stack…"
            capturing -> "Capturing the donor from the original photo…"
            kind == ProAuthoredRepairKind.PATCH -> "Tap or paint a small object. Nearby texture fills the mark."
            kind == ProAuthoredRepairKind.FILL -> "Tap or paint a small mark on an opaque part of the original photo. Nearby colors fill the mark."
            checkingDonor && sampling != ProCloneSampling.ORIGINAL -> "Checking the sampled photo stack…"
            checkingDonor -> "Checking the original photo…"
            donorChosen -> when (kind) {
                ProAuthoredRepairKind.CLONE -> when {
                    donorMode == ProCloneDonorMode.FIXED -> "Drag on the photo to clone. Each stroke uses this donor."
                    alignmentSet -> "Drag to clone with the same distance and direction from the donor."
                    else -> "Start a clone stroke to set the distance and direction from the donor."
                }
                ProAuthoredRepairKind.BLEND -> "Paint a small opaque area. The donor detail blends into the colors at the edge of your mark."
                else -> "Drag on the photo to heal with this texture donor."
            }
            kind == ProAuthoredRepairKind.BLEND -> "Tap an opaque area away from the photo edge to set the donor."
            kind == ProAuthoredRepairKind.HEAL -> if (sampling == ProCloneSampling.ORIGINAL) {
                "Tap the original photo to set a texture donor."
            } else "Tap inside the photo to set a texture donor from ${sampling.label.lowercase()}."
            sampling != ProCloneSampling.ORIGINAL -> "Tap inside the photo to set a donor from ${sampling.label.lowercase()}."
            else -> "Tap the original photo to set a donor."
        }
        Text(status, color = EditorMuted, fontSize = 13.sp, modifier = Modifier.testTag("pro-clone-status"))
        if (capturing && onCancelCapture != null) {
            TextButton(onClick = onCancelCapture, modifier = Modifier.heightIn(min = 48.dp)
                .testTag("pro-cancel-repair-capture")) { Text("Cancel repair") }
        }
        if (strokeCount > 0) {
            val label = if (kind == ProAuthoredRepairKind.PATCH) "donor" else kind.stroke
            Text(if (strokeCount == 1) "1 $label stroke" else "$strokeCount $label strokes",
                color = EditorMuted, fontSize = 13.sp, modifier = Modifier.testTag("pro-clone-stroke-count"))
        }
        if (donorChosen) {
            TextButton(onClick = onClearDonor, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)
                .testTag("pro-clone-reset-donor")) { Text("Reset donor") }
        }
        if (kind.samplesStack && (availableSampling.size > 1 || sampling != ProCloneSampling.ORIGINAL)) {
            Text("Sample from", color = EditorMuted, fontSize = 13.sp)
            FlowRow {
                for (scope in ProCloneSampling.entries) {
                    FilterChip(selected = scope == sampling,
                        enabled = enabled && !capturing && scope in availableSampling,
                        onClick = { onSampling(scope) }, label = { Text(scope.label) },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("pro-clone-sample-${scope.name.lowercase()}"))
                }
            }
        }
        if (kind == ProAuthoredRepairKind.CLONE) {
            FlowRow {
                for (mode in ProCloneDonorMode.entries) {
                    FilterChip(selected = mode == donorMode, enabled = enabled && !capturing,
                        onClick = { onDonorMode(mode) }, label = { Text(mode.label) },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("pro-clone-donor-${mode.name.lowercase()}"))
                }
            }
        }
        CloneBrushSlider("Brush radius", "${(brush.radius * 1000).roundToInt() / 10f}%",
            brush.radius, ProAuthoredClone.MIN_RADIUS..maximumRadius, enabled) {
            onBrush(brush.copy(radius = it))
        }
        CloneBrushSlider("Hardness", "${(brush.hardness * 100).roundToInt()}%", brush.hardness, 0f..1f, enabled) {
            onBrush(brush.copy(hardness = it))
        }
        CloneBrushSlider("Strength", "${(brush.strength * 100 / 255f).roundToInt()}%",
            brush.strength.toFloat(), 1f..255f, enabled) {
            onBrush(brush.copy(strength = it.roundToInt()))
        }
        if (onEditFills != null) {
            TextButton(enabled = enabled && !capturing, onClick = onEditFills,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-fill-review-open")) {
                Text("Edit earlier fills")
            }
        }
        if (onEditStrength != null) {
            TextButton(enabled = enabled && !capturing, onClick = onEditStrength,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-repair-strength-open")) {
                Text("Edit earlier repairs")
            }
        }
        if (onEditDonors != null) {
            TextButton(enabled = enabled && !capturing, onClick = onEditDonors,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-clone-resample-open")) {
                Text("Edit captured donors…")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProFillReviewPanel(
    layerName: String,
    fills: List<ProCloneOperation>,
    selected: ProCloneOperation?,
    strength: Int?,
    after: Boolean,
    ready: Boolean,
    verifying: Boolean,
    enabled: Boolean,
    onSelect: (ProCloneOperation) -> Unit,
    onAdjustStrength: () -> Unit,
    onStrength: (Int) -> Unit,
    onCompare: (Boolean) -> Unit,
    onApply: () -> Unit,
    onCancelSelection: () -> Unit,
    onClose: () -> Unit,
    kind: ProAuthoredRepairKind = ProAuthoredRepairKind.FILL,
    hardness: Float? = null,
    onAdjustHardness: (() -> Unit)? = null,
    onHardness: ((Float) -> Unit)? = null
) {
    val filling = kind == ProAuthoredRepairKind.FILL
    val noun = if (filling) "Fill" else if (kind == ProAuthoredRepairKind.HEAL) "Heal" else "Repair"
    val selectedIndex = fills.indexOfFirst { it.id == selected?.id }
    val adjustingHardness = !filling && selected?.kind == ProCloneOperationKind.DONOR && hardness != null
    val validHardness = hardness?.takeIf { it.isFinite() && it in 0f..1f }
    val removing = strength == null && !adjustingHardness
    val canPreview = if (adjustingHardness) {
        validHardness != null && validHardness != selected?.stroke?.destination?.hardness
    } else strength == null || strength != selected?.stroke?.strength
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(if (filling) "Earlier fills · $layerName" else "Earlier repairs · $layerName",
            color = EditorWhite, fontSize = 15.sp)
        TextButton(onClick = onClose, modifier = Modifier.heightIn(min = 48.dp)
            .testTag("pro-fill-review-close")) { Text("Back to ${kind.title}") }
        if (selectedIndex < 0) {
            Text(if (filling) "Choose a fill to adjust its strength or remove it."
                else if (onAdjustHardness != null) "Choose a repair to adjust its strength or hardness while keeping its captured pixels."
                else "Choose a repair to adjust its strength while keeping its captured pixels.",
                color = EditorMuted, fontSize = 13.sp)
            fills.forEachIndexed { index, operation ->
                TextButton(enabled = enabled && !verifying, onClick = { onSelect(operation) },
                    modifier = Modifier.heightIn(min = 48.dp).fillMaxWidth().testTag("pro-fill-review-row-$index")) {
                    Text("$noun ${index + 1}")
                }
            }
        } else {
            Text("$noun ${selectedIndex + 1}", color = EditorWhite, fontSize = 13.sp)
            if (strength == null || adjustingHardness) {
                TextButton(enabled = enabled && !verifying, onClick = onAdjustStrength,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pro-fill-review-adjust-strength")) {
                    Text("Adjust strength")
                }
            }
            if (adjustingHardness) {
                val value = hardness?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
                    ?: selected?.stroke?.destination?.hardness ?: 1f
                CloneBrushSlider("Repair hardness", "${(value * 100).roundToInt()}%",
                    value, 0f..1f, enabled && !verifying && onHardness != null) {
                    if (it.isFinite()) onHardness?.invoke(it.coerceIn(0f, 1f))
                }
            } else if (strength != null) {
                CloneBrushSlider(if (filling) "Fill strength" else "Repair strength",
                    "${(strength * 100 / 255f).roundToInt()}%",
                    strength.toFloat(), 1f..255f, enabled && !verifying) {
                    onStrength(it.roundToInt())
                }
            }
            if (!filling && !adjustingHardness && strength != null &&
                selected?.kind == ProCloneOperationKind.DONOR && onAdjustHardness != null) {
                TextButton(enabled = enabled && !verifying, onClick = onAdjustHardness,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pro-fill-review-adjust-hardness")) {
                    Text("Adjust hardness")
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !after, enabled = enabled && canPreview && !verifying,
                    onClick = { onCompare(false) },
                    label = { Text(if (removing) "Before removal" else "Before adjustment") },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pro-fill-review-before"))
                FilterChip(selected = after, enabled = enabled && canPreview && !verifying,
                    onClick = { onCompare(true) },
                    label = { Text(if (removing) "Preview removal" else "Preview adjustment") },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pro-fill-review-after"))
            }
            if (verifying || canPreview && after && !ready) {
                Text(if (verifying) "Verifying the original photo…" else "Rendering the preview…",
                    color = EditorMuted, fontSize = 13.sp)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(enabled = enabled && after && ready && !verifying, onClick = onApply,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pro-fill-review-apply")) {
                    Text(when {
                        adjustingHardness -> "Apply hardness"
                        removing -> "Remove fill"
                        else -> "Apply strength"
                    })
                }
                TextButton(onClick = onCancelSelection, modifier = Modifier.heightIn(min = 48.dp)
                    .testTag("pro-fill-review-cancel")) {
                    Text(if (removing) "Keep fill" else "Cancel adjustment")
                }
            }
        }
    }
}

@Composable
private fun CloneBrushSlider(
    label: String, display: String, value: Float, range: ClosedFloatingPointRange<Float>,
    enabled: Boolean, onChange: (Float) -> Unit
) {
    Text("$label · $display", color = EditorWhite, fontSize = 13.sp)
    Slider(value = value, onValueChange = onChange, valueRange = range, enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = label })
}
