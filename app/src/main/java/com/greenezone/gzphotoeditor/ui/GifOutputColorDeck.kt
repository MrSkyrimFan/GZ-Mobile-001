package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
        Text("Changing palette resets the color table to Per frame and turns dither off.", color = EditorMuted)
        GifOptions {
            GifPaletteStyle.entries.forEach { style ->
                DockChip(style.label, colors.style == style, enabled) {
                    if (colors.style != style) onColors(GifEncodingPalette(style))
                }
            }
        }
        Text("Color table", color = EditorWhite)
        if (colors.sharedAdaptive && colors.diffusionDither) {
            Text("Choosing Per frame turns Diffusion off.", color = EditorMuted)
        }
        GifOptions {
            val perFrame = if (colors.style == GifPaletteStyle.ADAPTIVE) "Per frame · 256 entries" else "Per frame"
            DockChip(perFrame, !colors.sharedTable, enabled) {
                if (colors.sharedTable) onColors(colors.copy(sharedTable = false,
                    diffusionDither = colors.diffusionDither && !colors.sharedAdaptive))
            }
            DockChip("Shared · 256 entries", colors.sharedTable, enabled) {
                if (!colors.sharedTable) onColors(colors.copy(sharedTable = true))
            }
        }
        if (colors.style == GifPaletteStyle.STABLE_RGB || colors.sharedAdaptive) {
            Text("Dither", color = EditorWhite)
            GifOptions {
                val off = !colors.orderedDither && !colors.diffusionDither
                DockChip("Off", off, enabled) {
                    if (!off) onColors(colors.copy(orderedDither = false, diffusionDither = false))
                }
                if (colors.style == GifPaletteStyle.STABLE_RGB) {
                    DockChip("Ordered", colors.orderedDither, enabled) {
                        if (!colors.orderedDither) onColors(colors.copy(orderedDither = true, diffusionDither = false))
                    }
                }
                DockChip("Diffusion", colors.diffusionDither, enabled) {
                    if (!colors.diffusionDither) onColors(colors.copy(orderedDither = false, diffusionDither = true))
                }
            }
        }
        TextButton(onClick = onPreview, enabled = enabled) { Text("Preview encoded GIF") }
    }
}
