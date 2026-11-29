package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun RegularPhotoWorkspaceFrame(
    showEmptyPhotoFooter: Boolean,
    showChrome: Boolean,
    measureExpandedDock: Boolean,
    busy: Boolean,
    exporting: Boolean,
    onHeaderHeight: (Int) -> Unit,
    onDockHeight: (Int) -> Unit,
    canvas: @Composable () -> Unit,
    header: @Composable ColumnScope.() -> Unit,
    dock: @Composable ColumnScope.() -> Unit
) {
    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xFF080B10)).clipToBounds(),
        contentAlignment = Alignment.Center
    ) {
        canvas()

        if (showEmptyPhotoFooter) {
            Text(
                "© 2026 Greenezone Software LLC", color = EditorMuted, fontSize = 10.sp,
                modifier = Modifier.align(Alignment.BottomStart).navigationBarsPadding()
                    .padding(start = 16.dp, bottom = 60.dp)
            )
        }

        if (showChrome) {
            Column(
                Modifier.align(Alignment.TopCenter).fillMaxWidth()
                    .onSizeChanged { onHeaderHeight(it.height) }
                    .background(Brush.verticalGradient(
                        listOf(Color(0xE5090C13), Color(0xC5090C13), Color.Transparent)))
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(
                        WindowInsetsSides.Top + WindowInsetsSides.Horizontal
                    )),
                content = header
            )
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .then(if (measureExpandedDock) {
                        Modifier.onSizeChanged { onDockHeight(it.height) }
                    } else Modifier)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(
                        WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal
                    ))
                    .background(Color(0xE5090C13)),
                content = dock
            )
        }

        if (busy || exporting) {
            Row(
                Modifier.align(Alignment.Center)
                    .background(Color(0xD9212930), RoundedCornerShape(16.dp))
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(24.dp),
                    color = EditorMint, strokeWidth = 2.dp
                )
                Text(
                    if (exporting) "Exporting locally…" else "Processing…",
                    color = EditorWhite, fontSize = 13.sp
                )
            }
        }
    }
}

@Composable
internal fun RegularPhotoOverlayLayers(
    editor: @Composable () -> Unit,
    projects: @Composable () -> Unit,
    departure: @Composable () -> Unit
) {
    editor()
    projects()
    departure()
}
