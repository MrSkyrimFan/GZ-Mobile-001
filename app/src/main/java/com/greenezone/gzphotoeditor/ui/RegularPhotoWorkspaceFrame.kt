package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val LocalCompactPhotoControls = compositionLocalOf { false }

@Composable
internal fun RegularPhotoWorkspaceFrame(
    showEmptyPhotoFooter: Boolean,
    showChrome: Boolean,
    measureExpandedDock: Boolean,
    busy: Boolean,
    exporting: Boolean,
    collageChildTool: EditTab?,
    standaloneToolScrollKey: Enum<*>? = null,
    onHeaderHeight: (Int) -> Unit,
    onDockHeight: (Int) -> Unit,
    canvas: @Composable () -> Unit,
    header: @Composable ColumnScope.() -> Unit,
    dock: @Composable ColumnScope.() -> Unit,
    footer: @Composable ColumnScope.() -> Unit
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
            val headerBackground = Brush.verticalGradient(
                listOf(Color(0xE5090C13), Color(0xC5090C13), Color.Transparent))
            val dockBackground = Color(0xE5090C13)
            val regularChrome: @Composable BoxScope.() -> Unit = {
                Column(
                    Modifier.align(Alignment.TopCenter).fillMaxWidth()
                        .onSizeChanged { onHeaderHeight(it.height) }
                        .background(headerBackground)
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
                        .background(dockBackground)
                ) {
                    dock()
                    footer()
                }
            }
            BoxWithConstraints(Modifier.fillMaxSize()) {
                if (maxHeight <= 400.dp && (!showEmptyPhotoFooter || collageChildTool != null)) {
                    CompactPhotoChrome(collageChildTool, standaloneToolScrollKey, headerBackground, dockBackground,
                        onHeaderHeight, onDockHeight, header, dock, footer)
                } else if (!showEmptyPhotoFooter && maxHeight > maxWidth &&
                    collageChildTool == null && standaloneToolScrollKey is EditTab) {
                    PortraitPhotoChrome(standaloneToolScrollKey, measureExpandedDock,
                        headerBackground, dockBackground, onHeaderHeight, onDockHeight, header, dock, footer)
                } else {
                    regularChrome()
                }
            }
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

// Ordinary standalone portraits can outgrow the available height even above the compact cutoff.
// Measure the actual footer (including its inset) before giving the dock any space.
@Composable
private fun PortraitPhotoChrome(
    tool: EditTab,
    measureExpandedDock: Boolean,
    headerBackground: Brush,
    dockBackground: Color,
    onHeaderHeight: (Int) -> Unit,
    onDockHeight: (Int) -> Unit,
    header: @Composable ColumnScope.() -> Unit,
    dock: @Composable ColumnScope.() -> Unit,
    footer: @Composable ColumnScope.() -> Unit
) {
    val controlsScroll = rememberScrollState()
    LaunchedEffect(tool) { controlsScroll.scrollTo(0) }
    val safeDrawing = WindowInsets.safeDrawing
    Layout(modifier = Modifier.fillMaxSize(), content = {
        Column(
            Modifier.fillMaxWidth().onSizeChanged { onHeaderHeight(it.height) }
                .background(headerBackground)
                .windowInsetsPadding(safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .testTag("regular-portrait-header")
                .verticalScroll(rememberScrollState()),
            content = header
        )
        Column(
            Modifier.fillMaxWidth().windowInsetsPadding(safeDrawing.only(WindowInsetsSides.Horizontal))
                .background(dockBackground)
                .testTag("regular-portrait-controls")
                .verticalScroll(controlsScroll),
            content = dock
        )
        Column(
            Modifier.fillMaxWidth().testTag("regular-portrait-footer")
                .windowInsetsPadding(safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                .background(dockBackground),
            content = footer
        )
    }) { children, constraints ->
        val loose = constraints.copy(minHeight = 0)
        val bottom = children[2].measure(loose)
        val available = constraints.maxHeight - bottom.height
        // Leave room to tap the canvas and for both Crop margins on inset owners.
        val canvas = minOf((if (measureExpandedDock) 96.dp else 48.dp).roundToPx(), available / 3)
        val reserve = minOf(96.dp.roundToPx(), (available - canvas) / 2)
        val top = children[0].measure(loose.copy(maxHeight = available - canvas - reserve))
        val controls = children[1].measure(loose.copy(maxHeight = available - canvas - top.height))
        val dockHeight = bottom.height + controls.height
        if (measureExpandedDock) onDockHeight(dockHeight)
        layout(constraints.maxWidth, constraints.maxHeight) {
            top.placeRelative(0, 0)
            controls.placeRelative(0, constraints.maxHeight - dockHeight)
            bottom.placeRelative(0, available)
        }
    }
}

@Composable
private fun CompactPhotoChrome(
    collageChildTool: EditTab?,
    standaloneToolScrollKey: Enum<*>?,
    headerBackground: Brush,
    dockBackground: Color,
    onHeaderHeight: (Int) -> Unit,
    onDockHeight: (Int) -> Unit,
    header: @Composable ColumnScope.() -> Unit,
    dock: @Composable ColumnScope.() -> Unit,
    footer: @Composable ColumnScope.() -> Unit
) {
    val controlsScroll = rememberScrollState()
    LaunchedEffect(collageChildTool, standaloneToolScrollKey) { controlsScroll.scrollTo(0) }
    val controlsHeight = remember { mutableIntStateOf(0) }
    val footerHeight = remember { mutableIntStateOf(0) }
    val safeDrawing = WindowInsets.safeDrawing
    Column(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            // The footer and its bottom inset are measured first. The header uses only
            // its remaining share, including its own safe top inset.
            val controlsReserve = minOf(96.dp, maxHeight / 2f)
            val headerMaxHeight = maxHeight - controlsReserve
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = headerMaxHeight)
                        .onSizeChanged { onHeaderHeight(it.height) }
                        .background(headerBackground)
                        .windowInsetsPadding(safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                        .verticalScroll(rememberScrollState()),
                    content = header
                )
                Column(
                    Modifier.weight(1f, fill = false).fillMaxWidth()
                        .onSizeChanged {
                            controlsHeight.intValue = it.height
                            onDockHeight(controlsHeight.intValue + footerHeight.intValue)
                        }
                        .windowInsetsPadding(safeDrawing.only(WindowInsetsSides.Horizontal))
                        .background(dockBackground)
                        .testTag("regular-compact-controls")
                        .verticalScroll(controlsScroll)
                ) {
                    CompositionLocalProvider(LocalCompactPhotoControls provides (collageChildTool != null)) { dock() }
                }
            }
        }
        Column(
            Modifier.fillMaxWidth()
                .onSizeChanged {
                    footerHeight.intValue = it.height
                    onDockHeight(controlsHeight.intValue + footerHeight.intValue)
                }
                .windowInsetsPadding(safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                .background(dockBackground),
            content = footer
        )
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
