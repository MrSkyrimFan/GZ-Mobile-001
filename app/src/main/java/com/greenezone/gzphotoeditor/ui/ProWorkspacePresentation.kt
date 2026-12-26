package com.greenezone.gzphotoeditor.ui

import android.os.IBinder
import android.view.View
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
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import kotlin.math.ceil

internal data class ProAddRowContent(val properties: Boolean, val linkedPreview: Boolean, val showingPreview: Boolean)

internal data class ProAddMeasurements(val action: Modifier, val row: Modifier)

/** The workspace layout is compiled separately from its owner, controller and tool slots. */
@Composable
internal fun ProWorkspaceFrame(
    chrome: Boolean,
    progress: String?,
    landscape: Boolean,
    panelHeight: Dp,
    stripVisible: Boolean,
    ownerId: String,
    workId: Long,
    activePeer: ProSection,
    addRowContent: ProAddRowContent?,
    header: @Composable () -> Unit,
    canvas: @Composable BoxScope.() -> Unit,
    deck: @Composable (insideStrip: (@Composable () -> Unit)?, addMeasurements: ProAddMeasurements?) -> Unit,
    strip: @Composable () -> Unit,
    footer: @Composable () -> Unit
) {
    Box(Modifier.fillMaxSize().background(Color(0xFF080B10))) {
        val safeArea = if (chrome) Modifier.windowInsetsPadding(WindowInsets.safeDrawing) else Modifier
        val frameModifier = Modifier.fillMaxSize().then(safeArea)
        if (landscape) {
            ProLandscapeFrame(
                frameModifier, panelHeight, stripVisible, ownerId, workId, activePeer, addRowContent,
                header, canvas, deck, strip, footer
            )
        } else {
            Column(frameModifier) {
                Column(Modifier.weight(1f).fillMaxWidth()) {
                    header()
                    Column(Modifier.weight(1f).fillMaxWidth()) {
                        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds(),
                            contentAlignment = Alignment.Center, content = canvas)
                        deck(null, null)
                    }
                    strip()
                }
                footer()
            }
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

private class ProDeckMeasurements {
    var current: ProDeckWidthMeasurements? by mutableStateOf(null)
        private set
    var inside: Boolean by mutableStateOf(false)
        private set
    private var lastMiddle: Int? = null

    fun atWidth(width: Int): ProDeckWidthMeasurements {
        val observed = current
        if (observed != null && observed.width == width) return observed
        clear()
        return ProDeckWidthMeasurements(width).also { current = it }
    }

    fun keepOrApply(middleHeight: Int, measuredFit: Boolean?) {
        // A peer or row can remeasure within the same viewport. Keep the existing placement
        // until there is a current fit, without treating the missing dimensions as proof.
        if (measuredFit != null) {
            inside = measuredFit
        } else if (lastMiddle != middleHeight) {
            inside = false
        }
        lastMiddle = middleHeight
    }

    fun clear() {
        current = null
        inside = false
        lastMiddle = null
    }
}

private class ProDeckWidthMeasurements(val width: Int) {
    var add: IntSize? by mutableStateOf(null)
    var row: Pair<ProAddRowContent, Int>? by mutableStateOf(null)
    var peer: Pair<ProSection, Int>? by mutableStateOf(null)
}

private data class ProFrameWindow(val token: IBinder, val decor: View)

private fun View.proFrameWindow(): ProFrameWindow? =
    if (isAttachedToWindow) windowToken?.let { ProFrameWindow(it, rootView) } else null

@Composable
private fun proFrameWindow(): ProFrameWindow? {
    val view = LocalView.current
    var attached by remember(view) { mutableStateOf(view.proFrameWindow()) }
    DisposableEffect(view) {
        val listener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                attached = v.proFrameWindow()
            }

            override fun onViewDetachedFromWindow(v: View) {
                attached = null
            }
        }
        view.addOnAttachStateChangeListener(listener)
        attached = view.proFrameWindow()
        onDispose { view.removeOnAttachStateChangeListener(listener) }
    }
    return attached
}

@Composable
private fun resolvedDeckFont(resolver: FontFamily.Resolver, style: TextStyle, weight: FontWeight): Any =
    resolver.resolve(
        style.fontFamily, weight, style.fontStyle ?: FontStyle.Normal, style.fontSynthesis ?: FontSynthesis.All
    ).value

// Keep the frame in its normal composition. The older whole-workspace BoxWithConstraints
// tied activity teardown to a nested layout composition that owned Pro editing work.
@Composable
private fun ProLandscapeFrame(
    modifier: Modifier,
    panelHeight: Dp,
    stripVisible: Boolean,
    ownerId: String,
    workId: Long,
    activePeer: ProSection,
    addRowContent: ProAddRowContent?,
    header: @Composable () -> Unit,
    canvas: @Composable BoxScope.() -> Unit,
    deck: @Composable (insideStrip: (@Composable () -> Unit)?, addMeasurements: ProAddMeasurements?) -> Unit,
    strip: @Composable () -> Unit,
    footer: @Composable () -> Unit
) {
    val touchSlop = ceil(LocalViewConfiguration.current.touchSlop).toInt()
    val labelStyle = MaterialTheme.typography.labelLarge
    val peerStyle = LocalTextStyle.current
    val resolver = LocalFontFamilyResolver.current
    val typefaces = listOf(
        resolvedDeckFont(resolver, labelStyle, labelStyle.fontWeight ?: FontWeight.Normal),
        resolvedDeckFont(resolver, peerStyle, FontWeight.Bold),
        resolvedDeckFont(resolver, peerStyle, FontWeight.Medium)
    )
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val direction = LocalLayoutDirection.current
    val window = proFrameWindow()
    val observations = remember(
        ownerId, workId, window, stripVisible, density.density, density.fontScale, configuration, direction,
        labelStyle, peerStyle, resolver, typefaces
    ) { ProDeckMeasurements() }
    val measured = observations.current
    val inside = observations.inside
    val add = if (measured != null && addRowContent != null) {
        remember(measured, addRowContent) {
            ProAddMeasurements(
                Modifier.onSizeChanged { measured.add = it },
                Modifier.onSizeChanged { size ->
                    measured.row = if (size.width == measured.width && size.height > 0) {
                        addRowContent to size.height
                    } else null
                }
            )
        }
    } else null
    val stripSize = if (measured != null) {
        Modifier.layout { measurable, constraints ->
            val actual = measurable.measure(constraints)
            measured.peer = if (actual.width == measured.width && actual.height in 1 until constraints.maxHeight) {
                activePeer to actual.height
            } else null
            layout(actual.width, actual.height) { actual.placeRelative(0, 0) }
        }
    } else Modifier
    val currentStrip by rememberUpdatedState(strip)
    val movableStrip = remember {
        movableContentOf<Modifier> { measurement -> Box(measurement) { currentStrip() } }
    }
    val measuredStrip: @Composable () -> Unit = { movableStrip(stripSize) }

    Layout(modifier = modifier, content = {
        Box { header() }
        Box(Modifier.fillMaxWidth().clipToBounds(), contentAlignment = Alignment.Center, content = canvas)
        Box { deck(if (inside) measuredStrip else null, add) }
        Box { if (!inside) measuredStrip() }
        Box { footer() }
    }) { children, constraints ->
        // Fixed footer, header and outside strip take their space before the deck and canvas.
        val footerBar = children[4].measure(constraints.copy(minHeight = 0))
        val headerBar = children[0].measure(constraints.afterHeight(footerBar.height))
        val middle = constraints.afterHeight(footerBar.height + headerBar.height)
        val outsideStrip = children[3].measure(middle)
        val toolsRoom = middle.afterHeight(outsideStrip.height)
        val tools = children[2].measure(toolsRoom)
        val canvasRoom = toolsRoom.afterHeight(tools.height)
        val picture = children[1].measure(
            if (canvasRoom.hasBoundedHeight) canvasRoom.copy(minHeight = canvasRoom.maxHeight) else canvasRoom
        )

        val minAction = 48.dp.roundToPx()
        val narrowWidth = 320.dp.roundToPx()
        if (window != null && stripVisible && middle.hasBoundedHeight && middle.hasBoundedWidth &&
            middle.maxWidth in minAction..narrowWidth
        ) {
            val current = observations.atWidth(middle.maxWidth)
            val addHeight = current.add?.takeIf { it.width in minAction..middle.maxWidth }?.height
            if (addRowContent == null) current.row = null
            val rowHeight = current.row?.takeIf { it.first == addRowContent }?.second
            val stripHeight = current.peer?.takeIf { it.first == activePeer }?.second
            val fit = if (addHeight != null && rowHeight != null && stripHeight != null) {
                proStripNeedsDeck(
                    middle.maxHeight, middle.maxWidth, panelHeight.roundToPx(), minAction, 56.dp.roundToPx(),
                    32.dp.roundToPx(), narrowWidth, 4.dp.roundToPx(), touchSlop, addHeight, rowHeight, stripHeight
                )
            } else null
            observations.keepOrApply(middle.maxHeight, fit)
        } else {
            observations.clear()
        }

        val slots = listOf(headerBar, picture, tools, outsideStrip, footerBar)
        val width = constraints.constrainWidth(slots.maxOf { it.width })
        val height = constraints.constrainHeight(slots.sumOf { it.height })
        layout(width, height) {
            var y = 0
            for (slot in slots) {
                slot.placeRelative(0, y)
                y += slot.height
            }
        }
    }
}

private fun Constraints.afterHeight(used: Int): Constraints =
    copy(minHeight = 0, maxHeight = if (hasBoundedHeight) maxHeight - used else Constraints.Infinity)

private fun proStripNeedsDeck(
    middleHeight: Int,
    width: Int,
    preferredHeight: Int,
    minAction: Int,
    oneRow: Int,
    canvasReserve: Int,
    narrowWidth: Int,
    gap: Int,
    touchSlop: Int,
    addHeight: Int?,
    addRowHeight: Int?,
    stripHeight: Int?
): Boolean {
    if (width !in minAction..narrowWidth || addHeight == null || addHeight < minAction ||
        addRowHeight == null || addRowHeight < addHeight || stripHeight == null || stripHeight < minAction
    ) return false
    // The Add button is centered vertically in the first row.
    val actionBottom = addRowHeight - (addRowHeight - addHeight) / 2
    val stackedMiddle = (middleHeight - stripHeight).coerceAtLeast(0)
    val stackedDeck = proToolDeckMaxHeight(
        stackedMiddle, 0, width, preferredHeight, minAction, oneRow, canvasReserve, narrowWidth, true
    )
    if (stackedDeck >= actionBottom) return false
    val compactDeck = proToolDeckMaxHeight(
        middleHeight, 0, width, preferredHeight, minAction, oneRow, canvasReserve, narrowWidth, true,
        insideStrip = true
    )
    val reveal = (stripHeight + gap + actionBottom - compactDeck).coerceAtLeast(0)
    return compactDeck >= addHeight && compactDeck > stripHeight + gap &&
        reveal + touchSlop < compactDeck - 1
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
