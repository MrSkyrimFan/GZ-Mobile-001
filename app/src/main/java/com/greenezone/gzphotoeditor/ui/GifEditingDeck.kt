package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.*

@Composable
internal fun GifOptions(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), content = content)
}

@Composable
internal fun GifLooksDeck(edits: EditDocument, enabled: Boolean, commit: (EditDocument) -> Unit) {
    GifOptions {
        DockChip("None", edits.grade == Grade(), enabled) { commit(edits.copy(grade = Grade())) }
        Looks.all.forEach { look ->
            DockChip(look.name, edits.grade == look.grade, enabled) {
                commit(edits.copy(grade = look.grade))
            }
        }
    }
}

private const val GIF_CAPTION_TEXT_LIMIT = 160
private const val GIF_CAPTION_LIMIT_GUIDANCE = "Shorten the caption to apply."

@Composable
internal fun GifCaptionDeck(
    edits: EditDocument, enabled: Boolean, commit: (EditDocument) -> Unit,
    slide: (EditDocument) -> Unit, finish: () -> Unit
) {
    val caption = edits.creative.text.firstOrNull()
    var input by remember { mutableStateOf<String?>(null) }
    fun replace(value: TextOverlay?): EditDocument {
        val text = listOfNotNull(value) + edits.creative.text.drop(1)
        return edits.copy(creative = edits.creative.copy(text = text))
    }
    GifOptions {
        DockChip(if (caption == null) "Add caption" else "Edit caption", false, enabled) {
            input = caption?.content.orEmpty()
        }
        if (caption != null) {
            DockChip("Remove caption", false, enabled) { commit(replace(null)) }
            listOf("Top" to .16f, "Center" to .5f, "Bottom" to .84f).forEach { (label, y) ->
                DockChip(label, caption.y == y, enabled) { commit(replace(caption.copy(y = y))) }
            }
        }
    }
    if (caption != null) {
        SingleAdjustment("Text size", caption.size, .025f, .18f, enabled,
            { commit(replace(caption.copy(size = .075f))) },
            { slide(replace(caption.copy(size = it))) }, finish)
        GifOptions {
            TextFont.entries.forEach { font ->
                DockChip(font.label, caption.font == font, enabled) { commit(replace(caption.copy(font = font))) }
            }
        }
    }
    input?.let { draft ->
        val length = draft.length
        val overLimit = length > GIF_CAPTION_TEXT_LIMIT
        AlertDialog(
            onDismissRequest = { input = null },
            title = { Text("Caption") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { input = it },
                        modifier = Modifier.fillMaxWidth().then(if (overLimit) {
                            Modifier.semantics { error(GIF_CAPTION_LIMIT_GUIDANCE) }
                        } else Modifier),
                        label = { Text("Text on every frame") },
                        maxLines = 3,
                        isError = overLimit,
                        supportingText = {
                            Column {
                                Text("$length / $GIF_CAPTION_TEXT_LIMIT text units.")
                                if (overLimit) Text(GIF_CAPTION_LIMIT_GUIDANCE,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                                else Text("Emoji can use more than one.")
                            }
                        }
                    )
                }
            },
            confirmButton = {
                TextButton(enabled = draft.isNotBlank() && !overLimit, onClick = {
                    val text = input ?: return@TextButton
                    if (text.isBlank() || text.length > GIF_CAPTION_TEXT_LIMIT) return@TextButton
                    val item = caption ?: TextOverlay(y = .84f, width = .9f, bold = true, outline = .14f)
                    commit(replace(item.copy(content = text)))
                    input = null
                }) { Text("Apply") }
            },
            dismissButton = { TextButton(onClick = { input = null }) { Text("Cancel") } }
        )
    }
}
