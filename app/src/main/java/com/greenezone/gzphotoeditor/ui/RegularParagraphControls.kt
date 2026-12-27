package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.TextDirection
import com.greenezone.gzphotoeditor.editor.TextOverlay
import com.greenezone.gzphotoeditor.editor.TextParagraph
import com.greenezone.gzphotoeditor.editor.TextVerticalAlignment

@Composable
internal fun RegularParagraphControls(
    text: TextOverlay,
    enabled: Boolean,
    onCommit: (TextParagraph?) -> Unit,
    onSlide: (TextParagraph) -> Unit,
    onFinished: () -> Unit,
    onVerticalAlignment: ((TextVerticalAlignment) -> Unit)?
) {
    if (text.arc != null) {
        Text("Use Path → Straight text before editing the paragraph layout.",
            modifier = Modifier.padding(horizontal = 12.dp),
            style = MaterialTheme.typography.bodySmall)
        return
    }
    val paragraph = text.paragraph
    LazyRow(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("regular-text-paragraph-directions"),
        contentPadding = PaddingValues(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        item {
            DockChip("Basic layout", paragraph == null, enabled) {
                if (paragraph != null) onCommit(null)
            }
        }
        items(TextDirection.entries, key = { it.name }) { direction ->
            DockChip(direction.label, paragraph?.direction == direction, enabled) {
                val next = paragraph?.copy(direction = direction) ?: TextParagraph(direction)
                if (next != paragraph) onCommit(next)
            }
        }
        if (paragraph != null) {
            item {
                DockChip("Natural", !paragraph.justified, enabled) {
                    if (paragraph.justified) onCommit(paragraph.copy(justified = false))
                }
            }
            item {
                DockChip("Justify", paragraph.justified, enabled) {
                    if (!paragraph.justified) onCommit(paragraph.copy(justified = true))
                }
            }
        }
    }
    if (paragraph != null) {
        SingleAdjustment(
            title = "Line spacing", value = paragraph.lineSpacing,
            low = 1f, high = TextParagraph.MAX_LINE_SPACING, enabled = enabled,
            onReset = { if (paragraph.lineSpacing != 1f) onCommit(paragraph.copy(lineSpacing = 1f)) },
            onChange = { onSlide(paragraph.copy(lineSpacing = it)) },
            onFinished = onFinished
        )
        if (onVerticalAlignment != null) {
            LazyRow(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("regular-text-paragraph-vertical-alignment"),
                contentPadding = PaddingValues(horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                item { Text("Vertical alignment", style = MaterialTheme.typography.bodySmall) }
                items(TextVerticalAlignment.entries, key = { it.name }) { alignment ->
                    DockChip(alignment.label, paragraph.verticalAlignment == alignment, enabled) {
                        if (paragraph.verticalAlignment != alignment) onVerticalAlignment(alignment)
                    }
                }
            }
        }
    }
}
