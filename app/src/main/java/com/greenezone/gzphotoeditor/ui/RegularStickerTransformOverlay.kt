package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.StickerOverlay
import java.util.Locale
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.isActive

internal class StickerCanvasEdit(
    val update: (StickerOverlay) -> Unit,
    val finish: (cancel: Boolean) -> Unit
)

internal enum class StickerCanvasRole { MOVE, RESIZE, ROTATE }

internal data class StickerCanvasHandle(val anchor: Offset, val position: Offset)

/** One fitted bitmap supplies the same physical coordinates to guides, hit tests and edits. */
internal class StickerCanvasGeometry(
    private val image: ImageSpace,
    private val viewport: Size,
    private val layer: StickerOverlay,
    private val touchRadius: Float
) {
    val center = Offset(image.left + layer.x * image.w, image.top + layer.y * image.h)
    private val halfWidth = layer.width * image.w / 2f
    private val halfHeight = layer.height * image.h / 2f
    val corners = listOf(Offset(-halfWidth, -halfHeight), Offset(halfWidth, -halfHeight),
        Offset(halfWidth, halfHeight), Offset(-halfWidth, halfHeight))
        .map { center + it.rotated(layer.rotation) }

    val resize: StickerCanvasHandle?
    val rotate: StickerCanvasHandle?

    init {
        val clearance = touchRadius * 2f + .5f
        val resizeCandidates = handles(listOf(corners[2], corners[1], corners[3], corners[0]), 0f)
        val sides = corners.indices.map { i -> (corners[i] + corners[(i + 1) % corners.size]) * .5f }
        val rotateCandidates = handles(sides, touchRadius * 1.5f) + handles(sides, touchRadius * 3f)
        val pair = resizeCandidates.firstNotNullOfOrNull { scale ->
            rotateCandidates.firstOrNull { (it.position - scale.position).getDistance() >= clearance }
                ?.let { scale to it }
        }
        resize = pair?.first ?: resizeCandidates.firstOrNull()
        rotate = pair?.second ?: rotateCandidates.firstOrNull {
            resize == null || (it.position - resize.position).getDistance() >= clearance
        }
    }

    private fun handles(anchors: List<Offset>, extension: Float): List<StickerCanvasHandle> {
        if (viewport.width < 2f * touchRadius || viewport.height < 2f * touchRadius) return emptyList()
        val bodyClearance = touchRadius * 1.25f
        return anchors.mapNotNull { anchor ->
            val ray = anchor - center
            val distance = ray.getDistance()
            if (distance <= 0f) return@mapNotNull null
            val preferred = center + ray * (maxOf(distance + extension, bodyClearance) / distance)
            val position = Offset(
                preferred.x.coerceIn(touchRadius, viewport.width - touchRadius),
                preferred.y.coerceIn(touchRadius, viewport.height - touchRadius)
            )
            if ((position - center).getDistance() < bodyClearance - .01f) return@mapNotNull null
            StickerCanvasHandle(anchor, position) to (preferred - position).getDistance()
        }.sortedBy { it.second }.map { it.first }
    }

    fun hit(point: Offset): StickerCanvasRole? {
        if (rotate?.let { (point - it.position).getDistance() <= touchRadius } == true) return StickerCanvasRole.ROTATE
        if (resize?.let { (point - it.position).getDistance() <= touchRadius } == true) return StickerCanvasRole.RESIZE
        if (image.point(point) == null) return null
        val local = (point - center).rotated(-layer.rotation)
        return StickerCanvasRole.MOVE.takeIf { abs(local.x) <= halfWidth && abs(local.y) <= halfHeight }
    }

    /** All updates are relative to the same down-time values, including the sticker's UUID. */
    fun transform(role: StickerCanvasRole, start: Offset, point: Offset): StickerOverlay? {
        if (start == point) return layer
        return when (role) {
            StickerCanvasRole.MOVE -> layer.copy(
                x = (layer.x + (point.x - start.x) / image.w).coerceIn(0f, 1f).canonicalZero(),
                y = (layer.y + (point.y - start.y) / image.h).coerceIn(0f, 1f).canonicalZero()
            )
            StickerCanvasRole.RESIZE -> {
                val ray = start - center
                val target = point - center
                val lengthSquared = ray.x * ray.x + ray.y * ray.y
                if (lengthSquared < 1f) return null
                layer.scaledBy((target.x * ray.x + target.y * ray.y) / lengthSquared)
            }
            StickerCanvasRole.ROTATE -> {
                val ray = start - center
                val target = point - center
                if (target.getDistance() < 1f) return null
                val angularDelta = atan2(ray.x * target.y - ray.y * target.x, ray.x * target.x + ray.y * target.y)
                val sum = layer.rotation + angularDelta * (180f / PI.toFloat())
                val angle = when {
                    sum > 180f -> sum - 360f
                    sum < -180f -> sum + 360f
                    else -> sum
                }
                layer.copy(rotation = angle.canonicalZero())
            }
        }
    }
}

private fun Offset.rotated(degrees: Float): Offset {
    val angle = degrees * (PI / 180).toFloat()
    return Offset(x * cos(angle) - y * sin(angle), x * sin(angle) + y * cos(angle))
}

private fun Float.canonicalZero(): Float = if (this == 0f) 0f else this

private fun StickerOverlay.scaledBy(factor: Float): StickerOverlay {
    val minimum = maxOf(StickerOverlay.MIN_SIZE / width, StickerOverlay.MIN_SIZE / height)
    val maximum = minOf(1f / width, 1f / height)
    val scale = factor.coerceIn(minimum, maximum)
    return copy(
        width = (width * scale).coerceIn(StickerOverlay.MIN_SIZE, 1f),
        height = (height * scale).coerceIn(StickerOverlay.MIN_SIZE, 1f)
    )
}

@Composable
internal fun RegularStickerTransformOverlay(
    imageWidth: Int,
    imageHeight: Int,
    item: StickerOverlay,
    targetKey: Any,
    onBegin: (UUID) -> StickerCanvasEdit?,
    onTransformStep: (StickerOverlay) -> Boolean,
    onTap: () -> Unit
) {
    val latest by rememberUpdatedState(item)
    val begin by rememberUpdatedState(onBegin)
    val tap by rememberUpdatedState(onTap)
    val actionScope = rememberCoroutineScope()
    fun transformAction(label: String, next: StickerOverlay): CustomAccessibilityAction? =
        if (next == item) null else CustomAccessibilityAction(label) { actionScope.isActive && onTransformStep(next) }

    fun moveAction(label: String, dx: Float, dy: Float) = transformAction(label, item.copy(
        x = (item.x + dx).coerceIn(0f, 1f).canonicalZero(),
        y = (item.y + dy).coerceIn(0f, 1f).canonicalZero()
    ))

    Canvas(
        Modifier.fillMaxSize().testTag("regular-sticker-transform")
            .semantics {
                contentDescription = "Selected sticker on canvas"
                stateDescription = "${(item.x * 100).roundToInt()}% from left, ${(item.y * 100).roundToInt()}% from top. " +
                    String.format(Locale.getDefault(), "%.1f%% wide, %.1f%% high.", item.width * 100, item.height * 100)
                val step = .05f
                val resizeStep = 1.1f
                customActions = listOfNotNull(
                    moveAction("Move sticker left", -step, 0f),
                    moveAction("Move sticker right", step, 0f),
                    moveAction("Move sticker up", 0f, -step),
                    moveAction("Move sticker down", 0f, step),
                    transformAction("Make sticker smaller", item.scaledBy(1f / resizeStep)),
                    transformAction("Make sticker larger", item.scaledBy(resizeStep))
                )
            }
            .pointerInput(imageWidth, imageHeight, targetKey) {
                val radius = 24.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val measured = size
                    val viewport = Size(measured.width.toFloat(), measured.height.toFloat())
                    if (viewport.width <= 0f || viewport.height <= 0f) return@awaitEachGesture
                    val image = imageSpace(viewport.width, viewport.height, imageWidth, imageHeight)
                    val current = latest
                    val geometry = StickerCanvasGeometry(image, viewport, current, radius)
                    val role = geometry.hit(down.position)
                    val edit = if (role != null) begin(current.id) else null
                    down.consume()
                    var moved = false
                    var completed = false
                    try {
                        do {
                            val pointer = awaitPointerEvent().changes.singleOrNull() ?: return@awaitEachGesture
                            if (size != measured || pointer.id != down.id || pointer.isConsumed) return@awaitEachGesture
                            moved = moved || (pointer.position - down.position).getDistance() > viewConfiguration.touchSlop
                            if (moved && role != null && edit != null) {
                                geometry.transform(role, down.position, pointer.position)?.let(edit.update)
                            }
                            pointer.consume()
                        } while (pointer.pressed)
                        completed = true
                        edit?.finish(false)
                        if (!moved && (role == null || role == StickerCanvasRole.MOVE)) tap()
                    } finally {
                        if (!completed) edit?.finish(true)
                    }
                }
            }
    ) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        val image = imageSpace(size.width, size.height, imageWidth, imageHeight)
        val geometry = StickerCanvasGeometry(image, size, item, 24.dp.toPx())
        val guide = Color(0xFF9CE9CB)
        val path = Path().apply {
            val first = geometry.corners.first()
            moveTo(first.x, first.y)
            geometry.corners.drop(1).forEach { lineTo(it.x, it.y) }
            close()
        }
        drawPath(path, guide, style = Stroke(1.5.dp.toPx()))
        geometry.resize?.let {
            drawLine(guide, it.anchor, it.position, 1.5.dp.toPx())
            drawCircle(guide, 6.dp.toPx(), it.position)
            drawCircle(Color.Black, 2.dp.toPx(), it.position)
        }
        geometry.rotate?.let {
            drawLine(guide, it.anchor, it.position, 1.5.dp.toPx())
            drawCircle(Color(0xFF080B10), 7.dp.toPx(), it.position)
            drawCircle(guide, 7.dp.toPx(), it.position, style = Stroke(1.5.dp.toPx()))
            drawCircle(guide, 2.dp.toPx(), it.position)
        }
    }
}
