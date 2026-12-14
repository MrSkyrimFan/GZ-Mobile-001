package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.ProCloneOperation
import com.greenezone.gzphotoeditor.editor.ProCloneSampling
import com.greenezone.gzphotoeditor.editor.canResampleDonor

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProCloneDonorReviewPanel(
    name: String,
    operations: List<ProCloneOperation>,
    selected: ProCloneOperation?,
    comparing: Boolean,
    after: Boolean,
    ready: Boolean,
    working: Boolean,
    enabled: Boolean,
    issue: String?,
    canChoose: (ProCloneOperation) -> Boolean,
    onChoose: (ProCloneOperation) -> Unit,
    onCompare: (Boolean) -> Unit,
    onPickAgain: () -> Unit,
    onApply: () -> Unit,
    onBack: () -> Unit,
    kind: ProAuthoredRepairKind = ProAuthoredRepairKind.CLONE,
    onRefresh: (() -> Unit)? = null
) {
    val healing = kind == ProAuthoredRepairKind.HEAL
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("pro-clone-donor-review"),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(if (healing) "Earlier heals · $name" else "Captured donors · $name",
            color = EditorWhite, fontSize = 15.sp)
        TextButton(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp)
            .testTag("pro-clone-resample-back")) {
            Text(when {
                selected == null && healing -> "Back to Sampled heal"
                selected == null -> "Back to Clone"
                healing -> "Keep existing heal"
                else -> "Keep existing donor"
            })
        }
        issue?.let { Text(it, color = EditorMuted, fontSize = 13.sp) }
        if (selected == null) {
            val sampled = operations.any { it.sampling != ProCloneSampling.ORIGINAL }
            Text(if (healing) "Choose an earlier heal to revise its texture donor using its saved source scope."
                else if (sampled) "Choose a donor repair to sample again using its saved source scope."
                else "Choose a donor repair to change its sample from the original photo.",
                color = EditorMuted, fontSize = 13.sp)
            operations.forEachIndexed { index, op ->
                if (op.canResampleDonor) {
                    TextButton(enabled = enabled && !working && canChoose(op), onClick = { onChoose(op) },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("pro-clone-resample-row-${op.id}")) {
                        val aligned = op.stroke.alignedDestination != null
                        val detail = when {
                            aligned && op.sampling == ProCloneSampling.ORIGINAL -> "aligned donor"
                            aligned -> "aligned donor · ${op.sampling.label}"
                            op.sampling == ProCloneSampling.ORIGINAL -> "fixed donor"
                            else -> op.sampling.label
                        }
                        Text(if (healing) "Heal ${index + 1} · ${op.sampling.label}"
                            else "Repair ${index + 1} · $detail")
                    }
                }
            }
        } else {
            if (healing) {
                val selectedIndex = operations.indexOfFirst { it.id == selected.id }
                Text(if (selectedIndex >= 0) "Heal ${selectedIndex + 1}" else "Selected heal",
                    color = EditorWhite, fontSize = 13.sp)
            }
            if (healing || selected.sampling != ProCloneSampling.ORIGINAL) {
                Text("Sample from · ${selected.sampling.label}", color = EditorMuted, fontSize = 13.sp)
            }
            val status = when {
                working && selected.sampling != ProCloneSampling.ORIGINAL -> "Verifying the sampled photo stack…"
                working -> "Verifying the original photo…"
                !comparing && ready && selected.sampling != ProCloneSampling.ORIGINAL ->
                    "Tap a replacement donor in the sampled stack."
                !comparing && selected.sampling != ProCloneSampling.ORIGINAL -> "Preparing the sampled photo stack…"
                !comparing && ready -> "Tap a replacement donor on the original photo."
                !comparing -> "Preparing the original photo…"
                !after -> "Showing the existing repair."
                ready && healing -> "Previewing the revised heal."
                ready -> "Previewing the replacement donor."
                else -> "Rendering the repair preview…"
            }
            Text(status, color = EditorMuted, fontSize = 13.sp, modifier = Modifier.testTag("pro-clone-resample-status"))
            if (onRefresh != null && ready && !working && !comparing) {
                TextButton(enabled = enabled, onClick = onRefresh,
                    modifier = Modifier.heightIn(min = 48.dp)
                        .testTag(if (healing) "pro-heal-resample-refresh" else "pro-clone-resample-refresh")) {
                    Text("Refresh saved donor")
                }
            }
            if (comparing) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = !after, enabled = enabled && !working, onClick = { onCompare(false) },
                    label = { Text(if (healing) "Existing heal" else "Existing repair") }, modifier = Modifier.heightIn(min = 48.dp)
                        .testTag("pro-clone-resample-before"))
                FilterChip(selected = after, enabled = enabled && !working, onClick = { onCompare(true) },
                    label = { Text(if (healing) "Revised heal" else "Replacement") }, modifier = Modifier.heightIn(min = 48.dp)
                        .testTag("pro-clone-resample-after"))
                TextButton(enabled = enabled && !working, onClick = onPickAgain,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pro-clone-resample-pick-again")) {
                    Text("Pick another donor")
                }
                TextButton(enabled = enabled && ready && after && !working, onClick = onApply,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pro-clone-resample-apply")) {
                    Text(if (healing) "Apply revised heal" else "Apply new donor")
                }
            }
        }
    }
}
