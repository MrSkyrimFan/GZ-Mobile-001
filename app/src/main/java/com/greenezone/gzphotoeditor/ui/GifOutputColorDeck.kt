package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.GifEncodingPalette
import com.greenezone.gzphotoeditor.editor.GifPaletteStyle

@Composable
internal fun GifOutputColorDeck(
    colors: GifEncodingPalette, enabled: Boolean, onColors: (GifEncodingPalette) -> Unit,
    onPreview: () -> Unit
) {
    Column(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Palette", color = EditorWhite)
        GifOptions {
            GifPaletteStyle.entries.forEach { style ->
                DockChip(style.label, colors.style == style, enabled) {
                    if (colors.style != style) onColors(GifEncodingPalette(style))
                }
            }
        }
        if (colors.style != GifPaletteStyle.ADAPTIVE) {
            Text("Color table", color = EditorWhite)
            GifOptions {
                DockChip("Per frame", !colors.sharedTable, enabled) {
                    if (colors.sharedTable) onColors(colors.copy(sharedTable = false))
                }
                DockChip("Shared · 256 entries", colors.sharedTable, enabled) {
                    if (!colors.sharedTable) onColors(colors.copy(sharedTable = true))
                }
            }
        }
        if (colors.style == GifPaletteStyle.STABLE_RGB) {
            Text("Dither", color = EditorWhite)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DockChip("Off", !colors.orderedDither, enabled) {
                    if (colors.orderedDither) onColors(colors.copy(orderedDither = false))
                }
                DockChip("Ordered", colors.orderedDither, enabled) {
                    if (!colors.orderedDither) onColors(colors.copy(orderedDither = true))
                }
            }
        }
        TextButton(onClick = onPreview, enabled = enabled) { Text("Preview encoded GIF") }
    }
}
