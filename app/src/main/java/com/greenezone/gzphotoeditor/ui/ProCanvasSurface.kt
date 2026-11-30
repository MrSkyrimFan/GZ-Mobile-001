package com.greenezone.gzphotoeditor.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.greenezone.gzphotoeditor.editor.*

internal data class ProVisibleSubjectGuide(
    val kind: ProSubjectHintKind,
    val points: List<ProMaskPoint>,
    val radius: Float
)

internal data class ProViewport(val zoom: Float = 1f, val x: Float = .5f, val y: Float = .5f)

internal val ProViewportSemanticsKey =
    SemanticsPropertyKey<ProViewport>("ProViewport")
private var SemanticsPropertyReceiver.proViewportForTesting by ProViewportSemanticsKey

internal val ProGuideMatchSemanticsKey = SemanticsPropertyKey<ProGuideMatch>("ProGuideMatch")
private var SemanticsPropertyReceiver.proGuideMatch by ProGuideMatchSemanticsKey

internal val ProAuthoredGuidesSemanticsKey = SemanticsPropertyKey<ProAuthoredGuides>("ProAuthoredGuides")
private var SemanticsPropertyReceiver.proAuthoredGuides by ProAuthoredGuidesSemanticsKey

private data class ProGuidePreview(val axis: ProGuideAxis, val position: Float)

internal data class ProObjectDrag(
    val update: (ProObjectTransform) -> Unit,
    val finish: (cancel: Boolean) -> Unit
)

internal data class ProCanvasActions(
    val toggleControls: () -> Unit,
    val hold: (BrushPoint) -> Unit,
    val dragStart: (BrushPoint, ProBrushInput) -> Unit,
    val drag: (BrushPoint, BrushPoint, ProBrushInput) -> Unit,
    val dragEnd: (cancel: Boolean) -> Unit,
    val changeView: (ProViewport) -> Unit,
    val beginObject: ((ProLayer) -> ProObjectDrag?)? = null,
    val tapTool: ((BrushPoint, ProBrushInput) -> Boolean)? = null
)

/** The bitmap, guides, hit targets and brush share the same document-to-screen transform. */
@Composable
internal fun ProCanvasSurface(
    bitmap: Bitmap?,
    artboardSize: Pair<Int, Int>,
    background: Int,
    section: ProSection,
    layer: ProLayer?,
    view: ProViewport,
    controlsVisible: Boolean,
    enabled: Boolean,
    draft: ProSelection?,
    source: BrushPoint?,
    actions: ProCanvasActions,
    modifier: Modifier = Modifier,
    draftLayer: ProLayer? = null,
    toolGestureOwner: Any? = null,
    compoundCoverage: Bitmap? = null,
    subjectGuides: List<ProVisibleSubjectGuide> = emptyList(),
    cubicEditing: ProCubicEditing? = null,
    liquifyProtection: Bitmap? = null,
    captureStylusTilt: Boolean = false,
    filterMaskPressure: Boolean = false,
    moveGuides: Boolean = false,
    guideArtboard: ProGuideArtboard? = null,
    rulerSize: ProPixelSize? = null,
    polygonVertices: List<ProSelectionPoint> = emptyList(),
    lockControlsVisible: Boolean = false,
    liquifyArea: ProLiquifyAreaGuide? = null
) {
    val events by rememberUpdatedState(actions)
    val currentSize by rememberUpdatedState(artboardSize)
    val currentView by rememberUpdatedState(view)
    val currentLayer by rememberUpdatedState(layer)
    val stylusTilt by rememberUpdatedState(captureStylusTilt)
    val currentRulerSize by rememberUpdatedState(rulerSize)
    val currentGuideArtboard by rememberUpdatedState(guideArtboard)
    val guideEditingEnabled = enabled && section == ProSection.MOVE && actions.beginObject != null
    val currentGuideEditingEnabled by rememberUpdatedState(guideEditingEnabled)
    var rulerUnit by remember { mutableStateOf(ProRulerUnit.PIXELS) }
    var authoredGuides by remember(guideArtboard) { mutableStateOf(ProAuthoredGuides()) }
    var guidePreview by remember(guideArtboard) { mutableStateOf<ProGuidePreview?>(null) }
    fun ownsGuideControls(artboard: ProGuideArtboard): Boolean =
        currentGuideArtboard == artboard && currentRulerSize == artboard.size && currentGuideEditingEnabled
    val bitmapPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG) }
    var matchedGuides by remember { mutableStateOf(ProGuideMatch()) }
    val toggleLabel = if (controlsVisible) "Hide controls" else "Show controls"
    val (width, height) = artboardSize
    val displayedLayer = draftLayer ?: layer
    val objectContext = cubicEditing == null && hasObjectControls(section, layer)
    Canvas(modifier.testTag("pro-canvas").semantics {
        contentDescription = if (enabled) "Pro editable composition" else "Pro composition preview"
        proViewportForTesting = view
        if (moveGuides) proGuideMatch = matchedGuides
        if (guideArtboard != null) proAuthoredGuides = authoredGuides
        val selectionDescription = when {
            cubicEditing != null && displayedLayer != null -> "Selected ${displayedLayer.name}, editing ${cubicEditing.part.label}"
            objectContext && displayedLayer != null -> "Selected ${displayedLayer.name}, ${displayedLayer.kind.label}"
            else -> null
        }
        val rulerDescription = rulerSize?.let(rulerUnit::description)
        if (enabled && rulerSize != null) {
            customActions = buildList {
                add(CustomAccessibilityAction(rulerUnit.switchLabel) {
                    rulerUnit = rulerUnit.alternate()
                    true
                })
                if (guideArtboard == null || !guideEditingEnabled) return@buildList
                for (axis in ProGuideAxis.entries) {
                    val position = layer?.let { axis.position(BrushPoint(it.x, it.y), guideArtboard.size) }
                    if (position != null) {
                        add(CustomAccessibilityAction("Place ${axis.label} guide at layer center") {
                            if (!ownsGuideControls(guideArtboard) || currentLayer !== layer) false
                            else {
                                authoredGuides = authoredGuides.with(axis, position)
                                true
                            }
                        })
                    }
                    if (authoredGuides.position(axis) != null) {
                        add(CustomAccessibilityAction("Remove ${axis.label} guide") {
                            if (!ownsGuideControls(guideArtboard) || authoredGuides.position(axis) == null) false
                            else {
                                authoredGuides = authoredGuides.with(axis, null)
                                true
                            }
                        })
                    }
                }
            }
        }
        val guideDescriptions = if (guideArtboard != null && (moveGuides || rulerSize != null && guideEditingEnabled)) {
            authoredGuides.descriptions(guideArtboard.size)
        } else emptyList()
        val descriptions = listOfNotNull(selectionDescription) + guideDescriptions + listOfNotNull(rulerDescription)
        if (descriptions.isNotEmpty()) stateDescription = descriptions.joinToString(". ")
        if (enabled && !lockControlsVisible) onClick(label = toggleLabel) { events.toggleControls(); true }
    }.pointerInput(section, enabled, toolGestureOwner, moveGuides, filterMaskPressure, guideArtboard) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown()
            val (documentW, documentH) = currentSize
            val screenW = size.width.toFloat()
            val screenH = size.height.toFloat()
            var viewport = currentView
            val initial = ProCanvasFrame(screenW, screenH, documentW, documentH, viewport)
            val rulerAtDown = currentRulerSize
            val unitAtDown = rulerUnit
            val start = initial.point(down.position)
            val captureTilt = section == ProSection.PAINT && stylusTilt
            var initialInput = down.proBrushInput(currentEvent, captureTilt)
            var lastInput = initialInput
            val startsInside = start.x in 0f..1f && start.y in 0f..1f
            val selected = currentLayer
            val beginObject = events.beginObject
            val tapTool = events.tapTool
            val guideAxis = guideArtboard?.takeIf(::ownsGuideControls)?.let {
                ProArtboardRulers.guideRail(down.position, initial, it.size, unitAtDown, this)
            }
            val objectContext = hasObjectControls(section, selected) && beginObject != null
            val target = if (objectContext && selected != null) {
                ProObjectGeometry.project(selected, initial, 24.dp.toPx())
            } else null
            val role = if (guideAxis == null) target?.hit(down.position) else null
            var objectDrag = if (role != null && selected != null) beginObject?.invoke(selected) else null
            val snapMove = moveGuides && section == ProSection.MOVE && role == ProObjectRole.MOVE
            // Capture the same projected photo corners as the handles when this gesture takes ownership.
            val photoCorners = target?.corners?.takeIf { snapMove && selected?.kind == ProLayerKind.IMAGE }
            val horizontalTargets = ProArtboardGuides.withAuthoredGuide(
                if (photoCorners != null && selected != null) ProArtboardGuides.withPhotoEdges(
                    selected.x,
                    (photoCorners.minOf { it.x } - initial.left) / initial.w,
                    (photoCorners.maxOf { it.x } - initial.left) / initial.w
                ) else ProArtboardGuides.centerTargets,
                authoredGuides.x.takeIf { snapMove }
            )
            val verticalTargets = ProArtboardGuides.withAuthoredGuide(
                if (photoCorners != null && selected != null) ProArtboardGuides.withPhotoEdges(
                    selected.y,
                    (photoCorners.minOf { it.y } - initial.top) / initial.h,
                    (photoCorners.maxOf { it.y } - initial.top) / initial.h
                ) else ProArtboardGuides.centerTargets,
                authoredGuides.y.takeIf { snapMove }
            )
            var horizontalSnap: ProGuideAxisSnap? = null
            var verticalSnap: ProGuideAxisSnap? = null
            val acquire = 8.dp.toPx()
            val release = 12.dp.toPx()
            var navigating = false
            var dragging = false
            var toolDrag = false
            fun finishObject(cancel: Boolean) {
                val claimed = objectDrag ?: return
                objectDrag = null
                if (snapMove) matchedGuides = ProGuideMatch()
                claimed.finish(cancel)
            }
            fun finishToolDrag(cancel: Boolean) {
                if (!toolDrag) return
                toolDrag = false
                events.dragEnd(cancel)
            }
            down.consume()
            try {
                do {
                    val event = awaitPointerEvent()
                    val terminal = event.changes.singleOrNull()
                    // Compose dispatches a single-pointer cancellation as an already consumed release.
                    if (terminal != null && terminal.id == down.id && terminal.previousPressed &&
                        !terminal.pressed && terminal.isConsumed) return@awaitEachGesture
                    if (event.changes.size > 1) {
                        navigating = true
                        if (guideAxis != null) guidePreview = null
                        finishObject(true)
                        finishToolDrag(true)
                        dragging = false
                        if (event.changes.count { it.previousPressed && it.pressed } >= 2) {
                            val centroid = event.calculateCentroid()
                            val previous = centroid - event.calculatePan()
                            val oldFrame = ProCanvasFrame(screenW, screenH, documentW, documentH, viewport)
                            val anchor = oldFrame.point(previous)
                            val zoom = (viewport.zoom * event.calculateZoom()).coerceIn(1f, 12f)
                            val frame = ProCanvasFrame(screenW, screenH, documentW, documentH, ProViewport(zoom))
                            fun center(anchorValue: Float, pos: Float, screen: Float, extent: Float): Float {
                                val margin = (.5f * screen / extent).coerceAtMost(.5f)
                                return (anchorValue - (pos - screen / 2) / extent)
                                    .coerceIn(margin, 1f - margin)
                            }
                            viewport = ProViewport(zoom,
                                center(anchor.x, centroid.x, screenW, frame.w),
                                center(anchor.y, centroid.y, screenH, frame.h))
                            events.changeView(viewport)
                        }
                    } else if (!navigating) {
                        val change = event.changes.first()
                        if (change.pressed) lastInput = change.proBrushInput(event, captureTilt)
                        val moved = (change.position - down.position).getDistance()
                        if (guideAxis != null && guideArtboard != null &&
                            (dragging || moved > viewConfiguration.touchSlop)) {
                            dragging = true
                            val position = if (ownsGuideControls(guideArtboard) && unitAtDown == rulerUnit) {
                                ProArtboardRulers.guidePosition(change.position, initial, guideArtboard.size,
                                    unitAtDown, guideAxis, this)
                            } else null
                            if (change.pressed) guidePreview = position?.let { ProGuidePreview(guideAxis, it) }
                            else if (position != null && change.changedToUp()) {
                                authoredGuides = authoredGuides.with(guideAxis, position)
                            }
                            change.consume()
                            continue
                        }
                        if ((section == ProSection.MASK || filterMaskPressure) && !dragging && change.pressed &&
                            moved <= viewConfiguration.touchSlop) {
                            val initialPressure = initialInput.maskPenPressure
                            val observed = lastInput.maskPenPressure
                            if (initialPressure != null && observed != null && observed > initialPressure) {
                                initialInput = initialInput.copy(maskPenPressure = observed)
                            }
                        }
                        if (!dragging && moved > viewConfiguration.touchSlop) {
                            dragging = true
                            if (startsInside && !objectContext) {
                                toolDrag = true
                                events.dragStart(start, initialInput)
                            }
                        }
                        if (dragging) {
                            val claimed = objectDrag
                            if (claimed != null && target != null && role != null) {
                                target.transform(role, down.position, change.position)?.let { pose ->
                                    if (snapMove && selected != null) {
                                        horizontalSnap = ProArtboardGuides.snapAxis(pose.x, selected.x, initial.w,
                                            horizontalSnap, acquire, release, horizontalTargets)
                                        verticalSnap = ProArtboardGuides.snapAxis(pose.y, selected.y, initial.h,
                                            verticalSnap, acquire, release, verticalTargets)
                                        matchedGuides = ProGuideMatch(horizontalSnap?.guide, verticalSnap?.guide)
                                        claimed.update(pose.copy(
                                            x = horizontalSnap?.layerPosition ?: pose.x,
                                            y = verticalSnap?.layerPosition ?: pose.y
                                        ))
                                    } else claimed.update(pose)
                                }
                            } else if (toolDrag) {
                                val point = initial.point(change.position)
                                events.drag(start, BrushPoint(point.x.coerceIn(0f, 1f),
                                    point.y.coerceIn(0f, 1f)), lastInput)
                            }
                        } else if (!change.pressed) {
                            val handleClaimed = objectDrag != null &&
                                (role == ProObjectRole.RESIZE || role == ProObjectRole.ROTATE)
                            finishObject(true)
                            val isHold = change.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis
                            val rulerTap = !isHold && change.changedToUp() && rulerAtDown != null &&
                                rulerAtDown == currentRulerSize && unitAtDown == rulerUnit &&
                                ProArtboardRulers.hitsUnit(down.position, initial, rulerAtDown, unitAtDown, this) &&
                                ProArtboardRulers.hitsUnit(change.position, initial, rulerAtDown, unitAtDown, this)
                            if (rulerTap) {
                                rulerUnit = rulerUnit.alternate()
                            } else if (!handleClaimed) {
                                if (isHold) {
                                    if (startsInside) events.hold(start)
                                } else {
                                    val handled = startsInside && role == null && change.changedToUp() &&
                                        tapTool?.invoke(start, initialInput) == true
                                    if (!handled) events.toggleControls()
                                }
                            }
                        }
                    }
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
                finishObject(!dragging)
                finishToolDrag(false)
            } finally {
                if (guideAxis != null) guidePreview = null
                finishObject(true)
                finishToolDrag(true)
            }
        }
    }) {
        val frame = ProCanvasFrame(size.width, size.height, width, height, view)
        val canvas = drawContext.canvas.nativeCanvas
        val save = canvas.save()
        try {
            canvas.translate(frame.left, frame.top)
            canvas.scale(frame.scale, frame.scale)
            canvas.clipRect(0, 0, width, height)
            if (bitmap == null) {
                canvas.drawColor(background)
            } else {
                canvas.drawBitmap(bitmap, null, RectF(0f, 0f, width.toFloat(), height.toFloat()), bitmapPaint)
            }
            compoundCoverage?.let { coverage ->
                canvas.drawBitmap(coverage, null, RectF(0f, 0f, width.toFloat(), height.toFloat()), bitmapPaint)
            }
            val displayedGuides = guidePreview?.let { authoredGuides.with(it.axis, it.position) } ?: authoredGuides
            val hasPlacedGuide = displayedGuides.x != null || displayedGuides.y != null
            if ((moveGuides || rulerSize != null && guideEditingEnabled && hasPlacedGuide) && frame.scale > 0f) {
                drawArtboardGuides(canvas, width.toFloat(), height.toFloat(), 1.dp.toPx() / frame.scale,
                    if (moveGuides) matchedGuides else ProGuideMatch(), moveGuides, displayedGuides)
            }
            if (section == ProSection.SUBJECT && layer?.sourceSize != null && subjectGuides.isNotEmpty()) {
                drawSubjectGuides(canvas, layer, width, height, subjectGuides)
            }
            if (section == ProSection.SUBJECT && layer?.sourceSize != null && liquifyProtection != null) {
                ProLiquifyFreezeOverlay.draw(canvas, layer, width, height, liquifyProtection, bitmapPaint)
            }
            if (section == ProSection.SUBJECT && layer != null && layer.visible && layer.opacity > 0f) {
                liquifyArea?.draw(canvas, layer, width, height)
            }
            if (cubicEditing != null && displayedLayer?.visible == true && displayedLayer.opacity > 0f) {
                drawCubicPointGuides(canvas, displayedLayer, cubicEditing, width, height, 6.dp.toPx() / frame.scale)
            }
            val guide = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2.dp.toPx() / frame.scale
                color = 0xFF96E5C2.toInt()
            }
            if ((section == ProSection.SELECT || section == ProSection.MASK) &&
                layer?.visible == true && layer.opacity > 0f) {
                layer?.mask?.let { canvas.drawPath(ProToolMath.projectedPath(it, layer, width, height), guide) }
                if (section == ProSection.SELECT && draft != null && ProToolMath.valid(draft)) {
                    guide.color = android.graphics.Color.YELLOW
                    canvas.drawPath(ProToolMath.path(draft, width, height), guide)
                }
            }
            if (section == ProSection.SELECT && polygonVertices.isNotEmpty() && frame.scale > 0f) {
                drawPolygonVertices(canvas, polygonVertices, width, height, 1.dp.toPx() / frame.scale)
            }
            if (section == ProSection.RETOUCH && source != null) {
                val x = source.x * width
                val y = source.y * height
                val r = 8.dp.toPx() / frame.scale
                guide.color = android.graphics.Color.YELLOW
                canvas.drawCircle(x, y, r, guide)
                canvas.drawLine(x - r * 1.5f, y, x + r * 1.5f, y, guide)
                canvas.drawLine(x, y - r * 1.5f, x, y + r * 1.5f, guide)
            }
        } finally { canvas.restoreToCount(save) }
        if (rulerSize != null) ProArtboardRulers.draw(canvas, frame, rulerSize, rulerUnit, this)
        // Draw interactive controls outside the artboard clip. The viewport
        // still clips the overlay and the same projected targets handle input.
        if (objectContext && displayedLayer != null) {
            ProObjectGeometry.project(displayedLayer, frame, 24.dp.toPx())?.let {
                val overlay = canvas.save()
                try {
                    canvas.clipRect(0f, 0f, size.width, size.height)
                    drawObjectControls(canvas, it, 2.dp.toPx(), 6.dp.toPx(),
                        handlesEnabled = enabled && actions.beginObject != null)
                } finally { canvas.restoreToCount(overlay) }
            }
        }
    }
}

private fun drawArtboardGuides(
    canvas: Canvas, width: Float, height: Float, unit: Float, matched: ProGuideMatch,
    presets: Boolean, authored: ProAuthoredGuides
) {
    val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    val dashed = DashPathEffect(floatArrayOf(5 * unit, 4 * unit), 0f)
    fun line(x1: Float, y1: Float, x2: Float, y2: Float, active: Boolean, placed: Boolean = false) {
        guidePaint.color = when {
            active -> 0xFFFAE082.toInt()
            placed -> 0xFF56D6C0.toInt()
            else -> 0x9A56D6C0.toInt()
        }
        guidePaint.strokeWidth = when {
            active -> 2 * unit
            placed -> 1.5f * unit
            else -> unit
        }
        guidePaint.pathEffect = if (active || placed) null else dashed
        canvas.drawLine(x1, y1, x2, y2, guidePaint)
    }
    if (presets) for (position in ProArtboardGuides.positions) {
        if (position != authored.x) line(position * width, 0f, position * width, height, position == matched.x)
        if (position != authored.y) line(0f, position * height, width, position * height, position == matched.y)
    }
    authored.x?.let { line(it * width, 0f, it * width, height, it == matched.x, placed = true) }
    authored.y?.let { line(0f, it * height, width, it * height, it == matched.y, placed = true) }
    matched.x?.takeIf { it == 0f || it == 1f }?.let { line(it * width, 0f, it * width, height, true) }
    matched.y?.takeIf { it == 0f || it == 1f }?.let { line(0f, it * height, width, it * height, true) }
}

private fun drawSubjectGuides(
    canvas: Canvas, layer: ProLayer, width: Int, height: Int, guides: List<ProVisibleSubjectGuide>
) {
    val size = requireNotNull(layer.sourceSize)
    val projection = ProPaintedMaskProjection(layer, width, height)
    val saved = projection.enterSourceSpace(canvas)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    try {
        for (guide in guides) {
            val start = guide.points.firstOrNull() ?: continue
            val radius = guide.radius * minOf(size.width, size.height)
            paint.color = if (guide.kind == ProSubjectHintKind.KEEP) 0xCF39E6A1.toInt() else 0xCFFF668B.toInt()
            if (guide.points.size == 1) {
                paint.style = Paint.Style.FILL
                canvas.drawCircle(start.x * size.width, start.y * size.height, radius, paint)
            } else {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = radius * 2f
                val line = Path().apply {
                    moveTo(start.x * size.width, start.y * size.height)
                    for (point in guide.points.drop(1)) lineTo(point.x * size.width, point.y * size.height)
                }
                canvas.drawPath(line, paint)
            }
        }
    } finally { canvas.restoreToCount(saved) }
}

private fun hasObjectControls(section: ProSection, layer: ProLayer?): Boolean =
    section == ProSection.LAYERS || section == ProSection.MOVE ||
        section == ProSection.STYLE && layer?.kind == ProLayerKind.SHAPE

private fun drawObjectControls(
    canvas: Canvas, objectFrame: ProObjectGeometry, stroke: Float, radius: Float, handlesEnabled: Boolean
) {
    val guide = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = stroke
        color = 0xFF96E5C2.toInt()
    }
    val corners = objectFrame.corners
    val outline = Path().apply {
        moveTo(corners[0].x, corners[0].y)
        for (corner in corners.drop(1)) lineTo(corner.x, corner.y)
        close()
    }
    canvas.drawPath(outline, guide)
    if (!handlesEnabled) return
    for (handle in listOfNotNull(objectFrame.resize, objectFrame.rotate)) {
        canvas.drawLine(handle.anchor.x, handle.anchor.y, handle.position.x, handle.position.y, guide)
    }
    guide.style = Paint.Style.FILL
    objectFrame.resize?.position?.let { center ->
        canvas.drawRect(center.x - radius, center.y - radius, center.x + radius, center.y + radius, guide)
    }
    objectFrame.rotate?.position?.let { center ->
        canvas.drawCircle(center.x, center.y, radius, guide)
    }
}
