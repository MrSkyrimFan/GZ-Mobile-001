package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** The workspace layout is compiled separately from its owner, controller and tool slots. */
@Composable
internal fun ProWorkspaceFrame(
    chrome: Boolean,
    progress: String?,
    header: @Composable () -> Unit,
    canvas: @Composable BoxScope.() -> Unit,
    deck: @Composable () -> Unit,
    strip: @Composable () -> Unit,
    footer: @Composable () -> Unit
) {
    Box(Modifier.fillMaxSize().background(Color(0xFF080B10))) {
        val safeArea = if (chrome) Modifier.windowInsetsPadding(WindowInsets.safeDrawing) else Modifier
        Column(Modifier.fillMaxSize().then(safeArea)) {
            Column(Modifier.weight(1f).fillMaxWidth()) {
                header()
                Column(Modifier.weight(1f).fillMaxWidth()) {
                    Box(Modifier.weight(1f).fillMaxWidth().clipToBounds(),
                        contentAlignment = Alignment.Center, content = canvas)
                    deck()
                }
                strip()
            }
            footer()
        }
        if (progress != null) {
            Row(Modifier.align(Alignment.Center)
                .background(Color(0xE0212630), RoundedCornerShape(14.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(color = EditorMint, modifier = Modifier.padding(end = 10.dp))
                Text(progress, color = EditorWhite)
            }
        }
    }
}

@Composable
internal fun ProSavedProjectShelfDialog(
    savedNames: List<String>,
    workingDrafts: List<Pair<String, String>>,
    busy: Boolean,
    error: String?,
    onNamedOpen: (String) -> Unit,
    onDraftOpen: (String) -> Unit,
    onPrepareDelete: (String) -> Unit,
    onDismiss: () -> Unit,
    onClose: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Saved Pro projects") },
        text = {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                error?.let { Text(it, color = EditorMuted) }
                if (busy) Text("Opening project…", color = EditorMuted)
                if (workingDrafts.isNotEmpty()) {
                    Text("Working drafts", color = EditorWhite)
                    workingDrafts.forEach { (key, title) ->
                        TextButton(onClick = { onDraftOpen(key) }, enabled = !busy) {
                            Text(title, color = EditorMint)
                        }
                    }
                    Text("Named projects", color = EditorWhite)
                }
                if (savedNames.isEmpty()) Text("No saved Pro projects yet.", color = EditorMuted)
                savedNames.forEach { name ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { onNamedOpen(name) }, enabled = !busy) {
                            Text(name, color = EditorMint)
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(
                            onClick = { onPrepareDelete(name) }, enabled = !busy,
                            modifier = Modifier.semantics { contentDescription = "Delete saved project $name" }
                        ) { Text("Delete", color = Color(0xFFFF9D9D)) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose, enabled = !busy) { Text("Close") } }
    )
}

@Composable
internal fun ProNamedProjectDeleteDialog(
    name: String, busy: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete saved Pro project?") },
        text = { Text("Delete the saved project “$name” permanently? Your open work and source photos will be kept.") },
        confirmButton = {
            TextButton(enabled = !busy, onClick = onConfirm) {
                Text("Delete saved project", color = Color(0xFFFF9D9D))
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") } }
    )
}
