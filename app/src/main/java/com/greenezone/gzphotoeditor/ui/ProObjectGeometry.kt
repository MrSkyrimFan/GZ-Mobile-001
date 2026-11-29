package com.greenezone.gzphotoeditor.ui

import androidx.compose.ui.geometry.Offset
import com.greenezone.gzphotoeditor.editor.BrushPoint
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerKind
import com.greenezone.gzphotoeditor.editor.ProMath
import com.greenezone.gzphotoeditor.editor.ProGeometryPoint
import com.greenezone.gzphotoeditor.editor.ProLayerPrecision
import com.greenezone.gzphotoeditor.editor.ProPrecisionProjection
import com.greenezone.gzphotoeditor.editor.cubicFrame
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** The same fitted artboard projects bitmap pixels, guides and pointer positions. */
internal class ProCanvasFrame(
    val width: Float, val height: Float, val imageWidth: Int, val imageHeight: Int, view: ProViewport
) {
    val scale = min(width / imageWidth, height / imageHeight) * view.zoom
    val w = imageWidth * scale
    val h = imageHeight * scale
    val left = width / 2 - view.x * w
    val top = height / 2 - view.y * h

    fun point(position: Offset) = BrushPoint((position.x - left) / w, (position.y - top) / h)
    fun screen(x: Float, y: Float) = Offset(left + x * scale, top + y * scale)
}

internal data class ProObjectTransform(val x: Float, val y: Float, val scale: Float, val rotationDegrees: Float)

internal enum class ProObjectRole { MOVE, RESIZE, ROTATE }

internal data class ProObjectHandle(val anchor: Offset, val position: Offset)

/** The guides and touch roles share the renderer's object bounds, including the layer rotation. */
internal class ProObjectGeometry private constructor(
    private val frame: ProCanvasFrame,
    private val layer: ProLayer,
    private val halfWidth: Float,
    private val halfHeight: Float,
    private val touchRadius: Float,
    private val advanced: ProPrecisionProjection?
) {
    val center = frame.screen(layer.x * frame.imageWidth, layer.y * frame.imageHeight)
    val corners = advanced?.corners?.map { frame.screen(it.x.toFloat(), it.y.toFloat()) } ?: listOf(
        Offset(-halfWidth, -halfHeight), Offset(halfWidth, -halfHeight),
        Offset(halfWidth, halfHeight), Offset(-halfWidth, halfHeight)
    ).map { center + it.rotated(layer.rotationDegrees) }

    val resize: ProObjectHandle?
    val rotate: ProObjectHandle?

    init {
        // Keep each full 48dp target in the visible viewport and reserve the
        // object's center for body drags even when the object is very small.
        val gap = touchRadius * 2f + .5f
        val cornerOrder = listOf(corners[2], corners[1], corners[3], corners[0])
        val resizeCandidates = handleCandidates(cornerOrder, 0f)
        val sideOrder = listOf(0, 1, 2, 3).map { i -> (corners[i] + corners[(i + 1) % corners.size]) / 2f }
        val rotateCandidates = handleCandidates(sideOrder, touchRadius * 1.5f)
        val pair = resizeCandidates.firstNotNullOfOrNull { corner ->
            rotateCandidates.firstOrNull { (it.position - corner.position).getDistance() >= gap }
                ?.let { corner to it }
        }
        resize = pair?.first ?: resizeCandidates.firstOrNull()
        rotate = pair?.second ?: rotateCandidates.firstOrNull {
            resize == null || (it.position - resize.position).getDistance() >= gap
        }
    }

    private fun handleCandidates(anchors: List<Offset>, extension: Float): List<ProObjectHandle> {
        if (frame.width < touchRadius * 2f || frame.height < touchRadius * 2f ||
            corners.isOutside(frame)) return emptyList()
        val bodyClearance = touchRadius * 1.25f
        return anchors.mapNotNull { anchor ->
            val direction = anchor - center
            val distance = direction.getDistance()
            if (distance == 0f) return@mapNotNull null
            val preferred = center + direction * ((distance + extension).coerceAtLeast(bodyClearance) / distance)
            val position = Offset(
                preferred.x.coerceIn(touchRadius, frame.width - touchRadius),
                preferred.y.coerceIn(touchRadius, frame.height - touchRadius)
            )
            if ((position - center).getDistance() < bodyClearance - .01f) return@mapNotNull null
            ProObjectHandle(anchor, position) to (position - preferred).getDistance()
        }.sortedBy { it.second }.map { it.first }
    }

    fun hit(position: Offset): ProObjectRole? {
        if (rotate?.let { (position - it.position).getDistance() <= touchRadius } == true)
            return ProObjectRole.ROTATE
        if (resize?.let { (position - it.position).getDistance() <= touchRadius } == true)
            return ProObjectRole.RESIZE
        val point = frame.point(position)
        if (point.x !in 0f..1f || point.y !in 0f..1f) return null
        if (advanced != null) {
            return ProObjectRole.MOVE.takeIf {
                advanced.hit(ProGeometryPoint((point.x * frame.imageWidth).toDouble(),
                    (point.y * frame.imageHeight).toDouble())) != null
            }
        }
        val local = (position - center).rotated(-layer.rotationDegrees)
        return ProObjectRole.MOVE.takeIf { abs(local.x) <= halfWidth && abs(local.y) <= halfHeight }
    }

    /** Transform from the original down event. Applying samples never compounds rounding or scaling. */
    fun transform(role: ProObjectRole, start: Offset, point: Offset): ProObjectTransform? {
        val original = ProObjectTransform(layer.x, layer.y, layer.scale, layer.rotationDegrees)
        return when (role) {
            ProObjectRole.MOVE -> original.copy(
                x = (layer.x + (point.x - start.x) / frame.w).coerceIn(0f, 1f),
                y = (layer.y + (point.y - start.y) / frame.h).coerceIn(0f, 1f)
            )
            ProObjectRole.RESIZE -> {
                val baseline = (start - center).getDistance().coerceAtLeast(1f)
                original.copy(scale = (layer.scale * (point - center).getDistance() / baseline).coerceIn(.1f, 2f))
            }
            ProObjectRole.ROTATE -> {
                val from = start - center
                val to = point - center
                if (to.getDistance() < 1f) return null
                val sweep = (atan2(to.y, to.x) - atan2(from.y, from.x)) * (180f / PI.toFloat())
                val angle = layer.rotationDegrees + sweep
                val degrees = when {
                    angle > 180f -> angle - 360f
                    angle < -180f -> angle + 360f
                    else -> angle
                }
                original.copy(rotationDegrees = degrees)
            }
        }
    }

    companion object {
        fun project(layer: ProLayer, frame: ProCanvasFrame, touchRadius: Float): ProObjectGeometry? {
            if (!layer.visible || layer.opacity <= 0f || frame.scale <= 0f) return null
            val (width, height) = when (layer.kind) {
                ProLayerKind.IMAGE -> ProMath.bounds(layer, frame.imageWidth, frame.imageHeight).let {
                    (it.right - it.left) to (it.bottom - it.top)
                }
                ProLayerKind.SHAPE -> {
                    val cubic = layer.cubicFrame(frame.imageWidth, frame.imageHeight)
                    if (cubic != null) cubic.widthPx.toFloat() to cubic.heightPx.toFloat()
                    else {
                        val shape = layer.edits.creative.shapes.firstOrNull() ?: return null
                        (shape.width * layer.scale).coerceIn(.018f, 1f) * frame.imageWidth to
                            (shape.height * layer.scale).coerceIn(.018f, 1f) * frame.imageHeight
                    }
                }
                ProLayerKind.TEXT -> {
                    val text = layer.edits.creative.text.firstOrNull() ?: return null
                    (text.width * layer.scale).coerceIn(.07f, 1f) * frame.imageWidth to
                        (text.height * layer.scale).coerceIn(.04f, 1f) * frame.imageHeight
                }
                else -> return null
            }
            val advanced = layer.advancedPrecision?.let {
                ProLayerPrecision.projection(layer, frame.imageWidth, frame.imageHeight) ?: return null
            }
            return ProObjectGeometry(frame, layer, width * frame.scale / 2f, height * frame.scale / 2f,
                touchRadius, advanced)
        }
    }
}

private fun List<Offset>.isOutside(frame: ProCanvasFrame): Boolean =
    maxOf { it.x } < 0f || minOf { it.x } > frame.width ||
        maxOf { it.y } < 0f || minOf { it.y } > frame.height

private fun Offset.rotated(degrees: Float): Offset {
    val radians = degrees * (PI.toFloat() / 180f)
    val c = cos(radians)
    val s = sin(radians)
    return Offset(x * c - y * s, x * s + y * c)
}
