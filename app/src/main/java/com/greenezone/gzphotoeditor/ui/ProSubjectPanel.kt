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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerKind
import com.greenezone.gzphotoeditor.editor.ProSubjectHintKind

internal enum class ProSubjectProgress { GUIDES, RUNNING, OUTDATED, READY }

internal enum class ProSubjectPreview { BEFORE, AFTER }

internal data class ProSubjectPanelState(
    val layerId: String,
    val hint: ProSubjectHintKind = ProSubjectHintKind.KEEP,
    val keepCount: Int = 0,
    val removeCount: Int = 0,
    val progress: ProSubjectProgress = ProSubjectProgress.GUIDES,
    val preview: ProSubjectPreview = ProSubjectPreview.BEFORE,
    val canRun: Boolean = keepCount > 0 && removeCount > 0,
    val canApply: Boolean = progress == ProSubjectProgress.READY,
    val message: String? = null
)

/** The workspace owns the gesture, preview and one editable mask commit for this stable layer. */
@Composable
internal fun ProSubjectPanel(
    layer: ProLayer?,
    state: ProSubjectPanelState?,
    enabled: Boolean,
    unavailable: String?,
    onHint: (String, ProSubjectHintKind) -> Unit,
    onUndoGuide: (String) -> Unit,
    onClearGuides: (String) -> Unit,
    onRun: (String) -> Unit,
    onCancel: (String) -> Unit,
    onPreview: (String, ProSubjectPreview) -> Unit,
    onApply: (String) -> Unit
) {
    Column(
        Modifier.fillMaxWidth().testTag("pro-subject-panel").padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (layer == null || layer.kind != ProLayerKind.IMAGE) {
            SubjectStatus("Select an image layer to cut out its subject.")
            return@Column
        }
        Text(
            layer.name + " · Image", color = EditorWhite, fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("pro-subject-target")
        )
        val id = layer.layerId
        val current = state?.takeIf { id != null && it.layerId == id }
        if (id == null || current == null) {
            SubjectStatus(unavailable ?: "Select an image with an available source to start.")
            return@Column
        }
        val running = current.progress == ProSubjectProgress.RUNNING
        val ready = current.progress == ProSubjectProgress.READY
        val available = enabled && unavailable == null && !running
        val hasGuides = current.keepCount > 0 || current.removeCount > 0

        Row(
            Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            SubjectChoice("Keep", "keep", current.hint == ProSubjectHintKind.KEEP, available,
                Modifier.weight(1f)) { onHint(id, ProSubjectHintKind.KEEP) }
            SubjectChoice("Remove", "remove", current.hint == ProSubjectHintKind.REMOVE, available,
                Modifier.weight(1f)) { onHint(id, ProSubjectHintKind.REMOVE) }
        }
        if (hasGuides) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SubjectButton("Undo guide", "undo-guide", available, Modifier.weight(1f)) { onUndoGuide(id) }
                SubjectButton("Clear guides", "clear-guides", available, Modifier.weight(1f)) { onClearGuides(id) }
            }
        }
        val message = when {
            running -> "Finding the subject…"
            unavailable != null -> unavailable
            !enabled -> "Finish the current operation first."
            !current.message.isNullOrBlank() -> current.message
            ready -> "Compare Before and After. Use Mask to refine the cutout after applying it."
            current.keepCount == 0 -> "Use Keep to mark part of the subject."
            current.removeCount == 0 && !current.canRun -> "Use Remove to mark part of the background."
            current.progress == ProSubjectProgress.OUTDATED -> "Update the preview to use the revised guides."
            else -> "Preview the cutout and add guides where the edges need work."
        }
        SubjectStatus(message)

        when {
            running -> SubjectButton("Cancel preview", "cancel", true) { onCancel(id) }
            ready -> {
                Row(
                    Modifier.fillMaxWidth().selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    SubjectChoice("Before", "before", current.preview == ProSubjectPreview.BEFORE, available,
                        Modifier.weight(1f)) { onPreview(id, ProSubjectPreview.BEFORE) }
                    SubjectChoice("After", "after", current.preview == ProSubjectPreview.AFTER, available,
                        Modifier.weight(1f)) { onPreview(id, ProSubjectPreview.AFTER) }
                }
                SubjectButton("Apply as editable mask", "apply", available && current.canApply) { onApply(id) }
            }
            else -> {
                val label = if (current.progress == ProSubjectProgress.OUTDATED) "Update preview" else "Preview cutout"
                SubjectButton(label, "run", available && current.canRun && current.keepCount > 0) { onRun(id) }
            }
        }
    }
}

@Composable
private fun SubjectStatus(message: String) {
    Text(
        message, color = EditorMuted, fontSize = 13.sp,
        modifier = Modifier.testTag("pro-subject-status").semantics { liveRegion = LiveRegionMode.Polite }
    )
}

@Composable
private fun SubjectChoice(
    label: String,
    tag: String,
    selected: Boolean,
    enabled: Boolean,
    modifier: Modifier,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).testTag("pro-subject-$tag").clip(shape)
            .background(if (selected) Color(0xFF345548) else Color(0xFF292F3C))
            .border(if (selected) 1.5.dp else 1.dp, if (selected) EditorMint else Color(0xFF414B5B), shape)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label, color = if (selected && enabled) EditorWhite else EditorMuted, fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun SubjectButton(
    label: String,
    tag: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    TextButton(
        onClick = onClick, enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).testTag("pro-subject-$tag")
    ) {
        Text(label, color = if (enabled) EditorMint else EditorMuted, textAlign = TextAlign.Center)
    }
}
