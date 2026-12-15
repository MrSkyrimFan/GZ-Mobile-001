package com.greenezone.gzphotoeditor.editor

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Own rendering pipeline for stacked, independently editable bitmap layers. */
object ProRaster {
    private const val MAX_GROUP_SCRATCH_BYTES = 32L * 1024 * 1024

    internal fun supportsGroupShadow(size: ProPixelSize, softness: Int = 0): Boolean =
        size.pixelCount * 4 + ProGroupShadow.softScratchBytes(size.width, size.height, size, softness) <=
            MAX_GROUP_SCRATCH_BYTES

    internal fun supportsGroupStroke(size: ProPixelSize): Boolean =
        size.pixelCount * 4 + ProGroupStroke.scratchBytes(size.width, size.height) <= MAX_GROUP_SCRATCH_BYTES

    class MissingLayer(val position: Int, cause: Throwable) :
        IllegalStateException("Layer " + (position + 1) + " cannot access its source photo", cause)

    private fun blend(mode: ProBlend): BlendMode = when (mode) {
        ProBlend.NORMAL -> BlendMode.SRC_OVER
        ProBlend.MULTIPLY -> BlendMode.MULTIPLY
        ProBlend.SCREEN -> BlendMode.SCREEN
        ProBlend.OVERLAY -> BlendMode.OVERLAY
        ProBlend.SOFT_LIGHT -> BlendMode.SOFT_LIGHT
        ProBlend.HARD_LIGHT -> BlendMode.HARD_LIGHT
        ProBlend.DARKEN -> BlendMode.DARKEN
        ProBlend.LIGHTEN -> BlendMode.LIGHTEN
        ProBlend.COLOR_DODGE -> BlendMode.COLOR_DODGE
        ProBlend.COLOR_BURN -> BlendMode.COLOR_BURN
        ProBlend.DIFFERENCE -> BlendMode.DIFFERENCE
        ProBlend.EXCLUSION -> BlendMode.EXCLUSION
        ProBlend.HUE -> BlendMode.HUE
        ProBlend.SATURATION -> BlendMode.SATURATION
        ProBlend.COLOR -> BlendMode.COLOR
        ProBlend.LUMINOSITY -> BlendMode.LUMINOSITY
    }

    private fun clipMask(canvas: Canvas, layer: ProLayer) {
        val mask = layer.mask ?: return
        if (mask.feather > 0f) return
        val path = ProToolMath.projectedPath(mask, layer, canvas.width, canvas.height)
        if (mask.inverted) canvas.clipOutPath(path) else canvas.clipPath(path)
    }

    private class FeatherMaskDrawing(layer: ProLayer, width: Int, height: Int) {
        private val mask = requireNotNull(layer.mask)
        private val path = ProToolMath.projectedPath(mask, layer, width, height)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            if (mask.inverted) blendMode = BlendMode.DST_OUT
            maskFilter = BlurMaskFilter(ProToolMath.featherRadius(mask, layer, width, height), BlurMaskFilter.Blur.NORMAL)
        }

        fun drawInto(bitmap: Bitmap, top: Int = 0, reuse: Boolean = false) {
            if (mask.inverted || reuse) bitmap.eraseColor(if (mask.inverted) Color.WHITE else Color.TRANSPARENT)
            Canvas(bitmap).apply {
                translate(0f, -top.toFloat())
                drawPath(path, paint)
            }
        }
    }

    private fun featherMask(layer: ProLayer, width: Int, height: Int): Bitmap? {
        val mask = layer.mask ?: return null
        if (mask.feather == 0f) return null
        // Android draws ALPHA_8 bitmaps as paint coverage. DST_IN needs a color
        // image carrying source alpha; otherwise a soft cutout can stay opaque.
        // Adjustment layers only read mask samples and can use the smaller format.
        val format = if (layer.kind == ProLayerKind.IMAGE) Bitmap.Config.ARGB_8888 else Bitmap.Config.ALPHA_8
        val alpha = Bitmap.createBitmap(width, height, format)
        try {
            FeatherMaskDrawing(layer, width, height).drawInto(alpha)
            return alpha
        } catch (e: Throwable) { alpha.recycle(); throw e }
    }

    internal class FeatherCoverage(layer: ProLayer, width: Int, height: Int) : java.io.Closeable {
        private val drawing = FeatherMaskDrawing(layer, width, height)
        private val band = Bitmap.createBitmap(width, minOf(height, 128), Bitmap.Config.ALPHA_8)
        private var start = -1

        fun readRow(y: Int, destination: IntArray) {
            if (start < 0 || y !in start until start + band.height) {
                start = (y / band.height) * band.height
                // Skia includes the mask filter's margin beyond the clip.
                drawing.drawInto(band, start, reuse = true)
            }
            band.getPixels(destination, 0, band.width, 0, y - start, band.width, 1)
            for (x in 0 until band.width) destination[x] = destination[x] ushr 24
        }

        override fun close() = band.recycle()
    }

    private data class ProjectedFeatherTile(
        val path: Path, val radius: Float, val referenceWidth: Float, val scale: Float, val bounds: Rect
    ) {
        val byteCount: Long get() = bounds.width().toLong() * bounds.height() * 4
    }

    private fun projectedFeatherTile(mask: ProSelection, width: Int, height: Int): ProjectedFeatherTile {
        val anchor = requireNotNull(mask.anchor)
        val referenceWidth = height * anchor.canvasAspect
        val radius = (mask.feather * minOf(referenceWidth, height.toFloat())).coerceAtLeast(.001f)
        val path = ProToolMath.path(mask, width, height).apply {
            transform(Matrix().apply { setScale(referenceWidth / width, 1f) })
        }
        val bounds = RectF().also { path.computeBounds(it, true) }
        val margin = 3f * radius
        val maskWidth = bounds.width() + 2f * margin
        val maskHeight = bounds.height() + 2f * margin
        // Keep the authored scratch tile within the output pixel budget before its transparent border.
        val rasterScale = minOf(1.0, maxOf(width, height).toDouble() / maxOf(maskWidth, maskHeight),
            sqrt(width.toDouble() * height / (maskWidth.toDouble() * maskHeight))).toFloat()
        val left = floor((bounds.left - margin) * rasterScale).toInt() - 2
        val top = floor((bounds.top - margin) * rasterScale).toInt() - 2
        val right = ceil((bounds.right + margin) * rasterScale).toInt() + 2
        val bottom = ceil((bounds.bottom + margin) * rasterScale).toInt() + 2
        return ProjectedFeatherTile(path, radius, referenceWidth, rasterScale, Rect(left, top, right, bottom))
    }

    private fun applyProjectedFeather(canvas: Canvas, layer: ProLayer, mask: ProSelection) {
        val width = canvas.width
        val height = canvas.height
        val geometry = projectedFeatherTile(mask, width, height)
        val bounds = geometry.bounds
        val tile = Bitmap.createBitmap(bounds.width(), bounds.height(), Bitmap.Config.ARGB_8888)
        try {
            Canvas(tile).apply {
                translate(-bounds.left.toFloat(), -bounds.top.toFloat())
                scale(geometry.scale, geometry.scale)
                drawPath(geometry.path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    maskFilter = BlurMaskFilter(geometry.radius, BlurMaskFilter.Blur.NORMAL)
                })
            }
            val projection = ProToolMath.maskTransform(requireNotNull(mask.anchor), layer, width, height).apply {
                preScale(width / geometry.referenceWidth, 1f)
                preTranslate(bounds.left / geometry.scale, bounds.top / geometry.scale)
                preScale(1f / geometry.scale, 1f / geometry.scale)
            }
            val coverage = BitmapShader(tile, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(projection)
            }
            // Draw across the isolation layer so transparent coverage also clears outside the tile.
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), Paint(Paint.FILTER_BITMAP_FLAG).apply {
                shader = coverage
                blendMode = if (mask.inverted) BlendMode.DST_OUT else BlendMode.DST_IN
            })
        } finally { tile.recycle() }
    }

    private fun renderAdjustment(
        base: Bitmap, canvas: Canvas, layer: ProLayer, cancel: (() -> Unit)?
    ) {
        val ordered = layer.effectStack.active()
        val graded = ImagePipeline.render(base, EditDocument(grade = layer.edits.grade), cancel)
        try {
            val adjusted = ProEffectRaster.render(graded, layer.effect, layer.effectAmount, cancel)
            try {
                if (adjusted === base && ordered == null) return
                val saved = canvas.save()
                try {
                    clipMask(canvas, layer)
                    if (ordered == null && !base.hasAlpha() && (layer.mask?.feather ?: 0f) == 0f) {
                        val paint = Paint().apply {
                            alpha = (layer.opacity * 255).roundToInt()
                            blendMode = blend(layer.blend)
                        }
                        canvas.drawBitmap(adjusted, null, Rect(0, 0, base.width, base.height), paint)
                    } else {
                        val rows = ordered?.let { OrderedAdjustmentRows(adjusted, it, cancel ?: {}) }
                        compositeKeepingAlpha(base, canvas, layer, cancel) { y, changed ->
                            if (rows == null) adjusted.getPixels(changed, 0, base.width, 0, y, base.width, 1)
                            else rows.read(y, changed)
                        }
                    }
                } finally { canvas.restoreToCount(saved) }
            } finally { if (adjusted !== graded) adjusted.recycle() }
        } finally { if (graded !== base) graded.recycle() }
    }

    // Blend the colors independently of coverage. Painting a filtered copy over its
    // original with SRC_OVER would increase alpha at every translucent edge.
    private fun compositeKeepingAlpha(
        base: Bitmap, canvas: Canvas, layer: ProLayer, cancel: (() -> Unit)?,
        readAdjusted: (Int, IntArray) -> Unit
    ) {
        val width = base.width
        val old = IntArray(width)
        val changed = IntArray(width)
        val coverage = IntArray(width)
        val bottom = Bitmap.createBitmap(width, 1, Bitmap.Config.ARGB_8888)
        val top = Bitmap.createBitmap(width, 1, Bitmap.Config.ARGB_8888)
        val strip = Canvas(bottom)
        val rowRect = Rect(0, 0, width, 1)
        val dst = Rect()
        val mix = Paint().apply {
            alpha = (layer.opacity * 255).roundToInt()
            blendMode = blend(layer.blend)
        }
        val replace = Paint().apply { blendMode = BlendMode.SRC }
        val feather = featherMask(layer, width, base.height)
        val maskRow = if (feather == null) null else IntArray(width)
        try {
            val region = canvas.clipBounds
            for (y in region.top until region.bottom) {
                if ((y and 31) == 0) cancel?.invoke()
                base.getPixels(old, 0, width, 0, y, width, 1)
                readAdjusted(y, changed)
                if (feather != null && maskRow != null) feather.getPixels(maskRow, 0, width, 0, y, width, 1)
                for (x in old.indices) {
                    coverage[x] = old[x] and -0x1000000
                    old[x] = old[x] or -0x1000000
                    changed[x] = (changed[x] and 0xffffff) or ((maskRow?.get(x) ?: -1) and -0x1000000)
                }
                bottom.setPixels(old, 0, width, 0, 0, width, 1)
                top.setPixels(changed, 0, width, 0, 0, width, 1)
                strip.drawBitmap(top, null, rowRect, mix)
                bottom.getPixels(changed, 0, width, 0, 0, width, 1)
                for (x in changed.indices) changed[x] = coverage[x] or (changed[x] and 0xffffff)
                bottom.setPixels(changed, 0, width, 0, 0, width, 1)
                dst.set(0, y, width, y + 1)
                canvas.drawBitmap(bottom, null, dst, replace)
            }
        } finally { feather?.recycle(); bottom.recycle(); top.recycle() }
    }

    private fun ProEffectStack?.active(): ProEffectStack? =
        this?.takeIf { stack -> stack.effects.any { it.enabled && it.strength != 0 } }

    private class OrderedEffectTiles(
        stack: ProEffectStack, private val checkActive: () -> Unit,
        private val masks: ProEffectMaskReader? = null, private val displacementScale: Float? = null
    ) {
        private val sampler = requireNotNull(stack.samplerFor(stack.owner))
        private val pixels = IntArray(ProEffectTile.MAX_PIXELS)
        private val widestBevel = stack.effects.asSequence()
            .filter { (it.insetBevel != null || it.groupInsetBevel) && it.enabled && it.strength != 0 }
            .maxOfOrNull { it.amount }
        private val inset = widestBevel?.let { ProInsetBevelHalo(groupOutput = stack.owner.scope == ProEffectScope.GROUP_OUTPUT) }
        private val displacement = stack.effects.firstOrNull {
            it.displacement != null && it.enabled && it.strength != 0
        }
        private val gutter = displacement?.let {
            kotlin.math.ceil(ProDisplacement.sourceDistance(it.amount) * requireNotNull(displacementScale)).toInt()
        } ?: 0
        private val vertical = displacement?.displacement?.axis == ProDisplacementAxis.VERTICAL
        val gutterX = if (vertical) 0 else gutter
        val gutterY = if (vertical) gutter else 0

        fun read(source: Bitmap, tile: ProEffectTile): IntArray {
            checkActive()
            val width = minOf(source.width - tile.left, tile.width + gutterX)
            val height = minOf(source.height - tile.top, tile.height + gutterY)
            val region = tile.copy(width = width, height = height)
            source.getPixels(pixels, 0, width, tile.left, tile.top, width, height)
            if (inset != null && widestBevel != null) inset.prepare(source, region, widestBevel, checkActive)
            check(sampler.fillImage(region, pixels, pixels, masks, inset, checkActive, displacementScale))
            if (width != tile.width) {
                for (row in 1 until tile.height) {
                    pixels.copyInto(pixels, row * tile.width, row * width, row * width + tile.width)
                }
            }
            return pixels
        }
    }

    /** Streams point effects for adjustments without retaining another full canvas bitmap. */
    private class OrderedAdjustmentRows(
        private val source: Bitmap, stack: ProEffectStack, checkActive: () -> Unit
    ) {
        private val tiles = OrderedEffectTiles(stack, checkActive)
        private val width = source.width
        private val tileWidth = minOf(width, ProEffectTile.MAX_PIXELS)
        private val bandRows = minOf(128, ProEffectTile.MAX_PIXELS / tileWidth)
        private val band = IntArray(width * bandRows)
        private var bandTop = -1
        private var bandEnd = -1

        fun read(y: Int, row: IntArray) {
            if (y !in bandTop until bandEnd) {
                val height = minOf(bandRows, source.height - y)
                for (left in 0 until width step tileWidth) {
                    val columns = minOf(tileWidth, width - left)
                    val values = tiles.read(source, ProEffectTile(left, y, columns, height))
                    for (index in 0 until height) {
                        val start = index * columns
                        values.copyInto(band, index * width + left, start, start + columns)
                    }
                }
                bandTop = y
                bandEnd = y + height
            }
            val offset = (y - bandTop) * width
            band.copyInto(row, startIndex = offset, endIndex = offset + width)
        }
    }

    internal fun renderOrderedImage(
        source: Bitmap, stack: ProEffectStack, canReuse: Boolean, checkActive: () -> Unit,
        masks: ProEffectMaskReader? = null, displacementScale: Float = 1f
    ): Bitmap {
        checkActive()
        val output = if (canReuse && source.isMutable && source.config == Bitmap.Config.ARGB_8888) source
        else Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888).apply {
            setHasAlpha(source.hasAlpha())
        }
        try {
            require(displacementScale > 0f && displacementScale <= 1f)
            val tiles = OrderedEffectTiles(stack, checkActive, masks, displacementScale)
            val tileWidth = minOf(512, source.width)
            val tileHeight = minOf(128, ProEffectTile.MAX_PIXELS / (tileWidth + tiles.gutterX) - tiles.gutterY)
            // Displacement reads only taps to the right or below the pixels being written.
            // Bevel halos read unchanged alpha.
            for (top in 0 until source.height step tileHeight) {
                val height = minOf(tileHeight, source.height - top)
                for (left in 0 until source.width step tileWidth) {
                    val width = minOf(tileWidth, source.width - left)
                    val pixels = tiles.read(source, ProEffectTile(left, top, width, height))
                    output.setPixels(pixels, 0, width, left, top, width, height)
                }
            }
            checkActive()
            return output
        } catch (failure: Throwable) {
            if (output !== source) output.recycle()
            throw failure
        }
    }

    private fun renderGroupEffects(
        bitmap: Bitmap, stack: ProEffectStack, document: ProDocument, checkActive: () -> Unit,
        outputSize: ProPixelSize, originX: Int, originY: Int
    ) {
        val masks = if (stack.effects.any { it.groupMask != null }) {
            ProGroupEffectMaskTiles(stack, outputSize, originX, originY, checkActive)
        } else null
        if (stack.effects.none { it.expandsGroupAlpha }) {
            renderOrderedImage(bitmap, stack, canReuse = true, checkActive = checkActive, masks = masks)
            return
        }
        val effects = stack.effects.filter { !it.expandsGroupAlpha || it.enabled && it.strength > 0 }
        val nativeSize = ProMath.intendedCanvasSize(document)
        var segmentStart = 0
        fun renderSegment(end: Int) {
            if (segmentStart == end) return
            val segment = ProEffectStack(stack.owner, effects.subList(segmentStart, end))
            renderOrderedImage(bitmap, segment, canReuse = true, checkActive = checkActive, masks = masks)
        }
        effects.forEachIndexed { index, effect ->
            if (effect.expandsGroupAlpha) {
                renderSegment(index)
                val styleMask = effect.maskId?.let { maskId ->
                    ProGroupStyleMask(requireNotNull(masks), stack.owner, effect.id, maskId, checkActive)
                }
                val stroke = effect.groupOuterStroke
                if (stroke != null) {
                    ProGroupStroke.render(bitmap, nativeSize, ProGroupStroke.width(effect.amount),
                        effect.strength, stroke, effect.brightnessRange, styleMask, checkActive)
                } else {
                    renderGroupShadow(bitmap, ProGroupShadow.distance(effect.amount), effect.groupShadowSoftness,
                        effect.strength, effect.groupShadowColor.rgb, nativeSize, effect.brightnessRange,
                        styleMask, checkActive)
                }
                segmentStart = index + 1
            }
        }
        renderSegment(effects.size)
    }

    private fun renderGroupShadow(
        bitmap: Bitmap, distance: Int, softness: Int, strength: Int, color: Int,
        nativeSize: ProPixelSize, range: ProEffectBrightnessRange?,
        styleMask: ProGroupStyleMask?, checkActive: () -> Unit
    ) {
        checkActive()
        val dx = ProGroupShadow.scalePixels(distance, bitmap.width, nativeSize.width)
        val dy = ProGroupShadow.scalePixels(distance, bitmap.height, nativeSize.height)
        val radiusX = ProGroupShadow.scalePixels(softness, bitmap.width, nativeSize.width)
        val radiusY = ProGroupShadow.scalePixels(softness, bitmap.height, nativeSize.height)
        if (radiusX > 0 || radiusY > 0) {
            renderSoftGroupShadow(bitmap, dx, dy, radiusX, radiusY, strength, color, range, styleMask, checkActive)
            return
        }
        if (dx >= bitmap.width || dy >= bitmap.height) return
        val capacity = minOf(512, bitmap.width - dx)
        val donor = IntArray(capacity)
        val row = IntArray(capacity)
        // Right-to-left, bottom-to-top keeps each upstream donor sample untouched.
        // For overlapping samples within one chunk, read both rows before publishing.
        for (y in bitmap.height - 1 downTo dy) {
            var right = bitmap.width
            while (right > dx) {
                checkActive()
                val left = maxOf(dx, right - capacity)
                val count = right - left
                bitmap.getPixels(donor, 0, count, left - dx, y - dy, count, 1)
                bitmap.getPixels(row, 0, count, left, y, count, 1)
                val coverage = styleMask?.read(left, y, count)
                for (i in 0 until count) {
                    val shadowAlpha = (groupShadowDonorAlpha(donor[i], range) * strength + 127) / 255
                    row[i] = compositeProGroupStyleBehind(row[i], shadowAlpha, color, coverage?.get(i) ?: 255)
                }
                bitmap.setPixels(row, 0, count, left, y, count, 1)
                right = left
            }
        }
        checkActive()
    }

    private fun renderSoftGroupShadow(
        bitmap: Bitmap, dx: Int, dy: Int, radiusX: Int, radiusY: Int, strength: Int,
        color: Int, range: ProEffectBrightnessRange?,
        styleMask: ProGroupStyleMask?, checkActive: () -> Unit
    ) {
        val width = bitmap.width
        val height = bitmap.height
        val bufferedRows = ProGroupShadow.bufferedRows(height, radiusY)
        val horizontalSums = IntArray(width * bufferedRows)
        val verticalSums = IntArray(width)
        val row = IntArray(width)
        val opaqueWeight = (2L * radiusX + 1) * (2L * radiusY + 1) * 255

        fun addSourceRow(y: Int) {
            checkActive()
            val offset = y % bufferedRows * width
            bitmap.getPixels(row, 0, width, 0, y, width, 1)
            if (range != null) {
                // Weight each donor before its alpha enters the horizontal and vertical sums.
                for (x in row.indices) row[x] = groupShadowDonorAlpha(row[x], range) shl 24
            }
            var sum = 0
            for (x in 0 until (radiusX - dx + 1).coerceIn(0, width)) sum += row[x] ushr 24
            for (x in 0 until width) {
                horizontalSums[offset + x] = sum
                verticalSums[x] += sum
                val leaving = x - dx - radiusX
                val entering = x - dx + radiusX + 1
                if (leaving in row.indices) sum -= row[leaving] ushr 24
                if (entering in row.indices) sum += row[entering] ushr 24
            }
        }

        // Walking upward keeps every entering source row unmodified. Ring rows keep the
        // preceding stage's coverage even when its image row has since been composited.
        val bottomCenter = height - 1 - dy
        for (y in maxOf(0, bottomCenter - radiusY)..minOf(height - 1, bottomCenter + radiusY)) {
            addSourceRow(y)
        }
        for (y in height - 1 downTo 0) {
            checkActive()
            bitmap.getPixels(row, 0, width, 0, y, width, 1)
            var left = 0
            while (left < width) {
                val count = minOf(ProGroupStyleMask.CHUNK_PIXELS, width - left)
                val coverage = styleMask?.read(left, y, count)
                for (index in 0 until count) {
                    val x = left + index
                    val shadowAlpha = ((verticalSums[x].toLong() * strength + opaqueWeight / 2) / opaqueWeight).toInt()
                    row[x] = compositeProGroupStyleBehind(row[x], shadowAlpha, color, coverage?.get(index) ?: 255)
                }
                left += count
            }
            bitmap.setPixels(row, 0, width, 0, y, width, 1)

            val leaving = y - dy + radiusY
            if (leaving in 0 until height) {
                val offset = leaving % bufferedRows * width
                for (x in 0 until width) verticalSums[x] -= horizontalSums[offset + x]
            }
            val entering = y - dy - radiusY - 1
            if (entering in 0 until height) addSourceRow(entering)
        }
        checkActive()
    }

    private fun groupShadowDonorAlpha(pixel: Int, range: ProEffectBrightnessRange?): Int {
        val alpha = pixel ushr 24
        if (range == null || alpha == 0) return alpha
        return (alpha * range.coverage(pixel) + 127) / 255
    }

    /**
     * A brush gesture changes only one drawing layer. Reuse immutable, already corrected
     * source images while the same document is live and re-composite in stack order.
     * The cache owns its images and is confined to one sequential preview job.
     */
    internal class BrushPreview(
        private val resolver: ContentResolver,
        private val document: ProDocument,
        private val selectedLayer: Int,
        private val width: Int,
        private val height: Int,
        private val context: Context? = null
    ) : AutoCloseable {
        private val images = PreparedImages(document.layers.count {
            it.kind == ProLayerKind.IMAGE && it.visible && it.opacity > 0f
        })

        fun render(stroke: InkStroke, cancel: () -> Unit): Bitmap = render(stroke, null, cancel)

        fun render(stroke: InkStroke, dynamics: ProBrushDynamics?, cancel: () -> Unit): Bitmap =
            renderComposition(document, width, height, preview = true, cancel = cancel,
                images = images, draftLayer = selectedLayer, draftStroke = stroke, draftDynamics = dynamics,
                regularStickers = context?.let(::regularStickerBitmaps)) { layer, edge, pixels ->
                decodeSource(resolver, layer, edge, pixels, context, cancel)
            }

        override fun close() = images.close()
    }

    /** Only coverage changes during a stroke; cooked image layers remain owned by this renderer. */
    internal class MaskStrokePreview(
        private val context: Context,
        private val document: ProDocument,
        private val selectedLayer: Int,
        private val width: Int,
        private val height: Int
    ) : AutoCloseable {
        private val images = PreparedImages(0, boundDecode = false)

        fun render(layer: ProLayer, inspection: MaskInspection?, cancel: () -> Unit): Bitmap =
            renderComposition(document, width, height, preview = true, cancel = cancel,
                images = images, draftLayer = selectedLayer, draftImage = layer, inspection = inspection,
                regularStickers = regularStickerBitmaps(context)) { item, edge, pixels ->
                decodeSource(context.contentResolver, item, edge, pixels, context, cancel)
            }

        override fun close() = images.close()
    }

    private class PreparedImages(layerCount: Int, boundDecode: Boolean = true) : AutoCloseable {
        // Source-paint previews can use a smaller decode budget. Mask strokes must retain
        // the exact geometry of the ordinary preview; only keeping decoded pixels is optional.
        val pixelsPerSource = if (boundDecode) MAX_BRUSH_SOURCE_BYTES / 4L / layerCount.coerceAtLeast(1) else null
        private val retained = mutableMapOf<Int, PreparedImage>()
        private var bytes = 0L

        operator fun get(index: Int): PreparedImage? = retained[index]

        fun keep(index: Int, image: PreparedImage): Boolean {
            val size = image.bitmap.allocationByteCount.toLong()
            if (bytes + size > MAX_BRUSH_SOURCE_BYTES) return false
            retained[index] = image
            bytes += size
            return true
        }

        override fun close() {
            retained.values.forEach { it.bitmap.recycle() }
            retained.clear()
            bytes = 0L
        }
    }

    private const val MAX_BRUSH_SOURCE_BYTES = 8L * 1024 * 1024
    private data class PreparedImage(val bitmap: Bitmap, val decodedSize: ProPixelSize)

    private data class LoadedLayer(val bitmap: Bitmap, val bitmapEdits: EditDocument)

    private fun decodeSource(
        resolver: ContentResolver, layer: ProLayer, edge: Int, pixels: Long,
        context: Context? = null, cancel: (() -> Unit)? = null, comparisonSource: ProMaskSourceRef? = null
    ): LoadedLayer {
        val uri = Uri.parse(layer.uri)
        require(uri.scheme == "content")
        val bound = layer.boundPhotoSource()
        require(comparisonSource == null || bound == null || bound == comparisonSource)
        val privateSource = context?.let { EmbeddedProSources.proof(it, uri) }
        val expected = bound ?: comparisonSource ?: privateSource
        if (privateSource != null && privateSource != expected) throw ProMaskSource.Changed()
        layer.precisionPng16?.let { reference ->
            if (expected != null && expected != reference.source) throw ProMaskSource.Changed()
            val identity = ProPrecisionBridge.typedIdentity(reference)
            val checkActive = cancel ?: {}
            val source = ProPrecisionBridge.open(resolver, uri, identity, reference.inputProfile,
                reference.sourceFormat, checkActive)
            val (width, height) = ImagePipeline.decodeSize(identity.width, identity.height, edge, pixels)
            val color = ProPrecisionBridge.layerColorRecipe(layer.edits)
            val proxy = when {
                color != null -> ProPrecisionBridge.layerPreview(source, reference, color, maxOf(width, height), checkActive)
                reference.profileEdits.isNeutral ->
                    source.displayProxy(maxOf(width, height), exposureEv = 0f, cancelCheck = checkActive)
                else -> source.developedProxy(maxOf(width, height),
                    EditDocument(precisionProfile = reference.profileEdits), checkActive, scratchDirectory = null)
            }
            val bitmap = Bitmap.createBitmap(proxy.straightArgb, proxy.width, proxy.height, Bitmap.Config.ARGB_8888)
            val bitmapEdits = if (color == null) layer.edits else ProPrecisionBridge.bitmapEditsAfterDevelop(layer.edits)
            return LoadedLayer(bitmap, bitmapEdits)
        }
        val checkActive = cancel ?: {}
        val managed = context?.let { ProOraSourceStore.snapshot(it, uri, expected, checkActive) }
        val bitmap = when {
            managed != null -> managed.use { it.decode(edge, pixels, checkActive).bitmap }
            expected == null -> ImagePipeline.decode(resolver, uri, edge, pixels)
            else -> ProMaskSource.open(requireNotNull(context), uri, edge, pixels, expected, checkActive).bitmap
        }
        return LoadedLayer(bitmap, layer.edits)
    }

    internal data class MaskInspection(val layerId: String, val overlay: Boolean)

    private data class InspectPaintedMask(
        val projection: ProPaintedMaskProjection, val mask: ProPaintedMask, val bounds: Rect?,
        val refinedColorRange: ProColorRangeRefinedCoverage?
    )

    internal fun renderBoundSources(
        context: Context, document: ProDocument, width: Int, height: Int, preview: Boolean,
        inspection: MaskInspection? = null, cancel: (() -> Unit)? = null
    ): Bitmap = renderBoundSources(context, document, width, height, preview, inspection, null, cancel = cancel)

    internal fun renderBoundSources(
        context: Context, document: ProDocument, width: Int, height: Int, preview: Boolean,
        inspection: MaskInspection?, defringeComparisonLayerId: String?,
        sharpenComparison: ProLocalSharpenComparison? = null, cancel: (() -> Unit)?
    ): Bitmap = renderComposition(document, width, height, preview, cancel, inspection = inspection,
        regularStickers = regularStickerBitmaps(context), sharpenComparison = sharpenComparison) { layer, edge, pixels ->
        // Before and after use exactly the same oriented source lattice.
        val sourceSize = layer.paintedMask?.subject?.takeIf {
            defringeComparisonLayerId != null && defringeComparisonLayerId == layer.layerId && it.atNativeResolution
        }?.mask?.sampleSize
        decodeSource(context.contentResolver, layer, sourceSize?.edge ?: edge, sourceSize?.pixelCount ?: pixels,
            context, cancel, comparisonSource = sharpenComparison?.sourceFor(layer))
    }

    fun render(
        resolver: ContentResolver,
        document: ProDocument,
        width: Int, height: Int, preview: Boolean,
        cancel: (() -> Unit)? = null
    ): Bitmap = renderComposition(document, width, height, preview, cancel) { layer, edge, pixels ->
        decodeSource(resolver, layer, edge, pixels)
    }

    /** The requested dimensions belong to the native artboard. Finishes may change the output shape. */
    internal fun renderOutput(
        context: Context,
        document: ProDocument,
        baseSize: ProPixelSize,
        preview: Boolean,
        cancel: (() -> Unit)? = null
    ): Bitmap {
        val codec = NativeWorkCodec(NativeWorkFiles(context))
        val finishes = document.linkedFinishes.map(codec::finishRecipe)
        val layeredFinish = finishes.isNotEmpty() && ProPrecisionBridge.isLayeredPrecision(document)
        if (layeredFinish || finishes.any(ProPrecisionBridge::needsPrecisionFinishPreview)) {
            val reference = if (layeredFinish) document.layers.first().precisionPng16
                else document.layers.singleOrNull()?.precisionPng16
            val precision = requireNotNull(reference) {
                "Restore the full-frame 16-bit photo to preview its linked color finish."
            }
            return ProPrecisionBridge.preview(
                context, document, precision.profile, finishes, maxOf(baseSize.width, baseSize.height), cancel ?: {}
            )
        }
        var bitmap = renderBoundSources(context, document, baseSize.width, baseSize.height, preview, cancel = cancel)
        try {
            for ((reference, recipe) in document.linkedFinishes.zip(finishes)) {
                cancel?.invoke()
                val prior = ProPixelSize(bitmap.width, bitmap.height)
                val size = finishGeometry(prior, reference, recipe)
                val revised = ImagePipeline.renderWithStickers(bitmap, recipe, regularStickerBitmaps(context), cancel)
                if (revised !== bitmap) bitmap.recycle()
                bitmap = revised
                check(bitmap.width == size.width && bitmap.height == size.height)
            }
            return bitmap
        } catch (problem: Throwable) {
            bitmap.recycle()
            throw problem
        }
    }

    internal fun outputSize(context: Context, document: ProDocument, baseSize: ProPixelSize): ProPixelSize {
        val codec = NativeWorkCodec(NativeWorkFiles(context))
        return projectedSize(document, baseSize, codec::finishRecipe)
    }

    internal fun validateLinkedGeometry(document: ProDocument, recipe: (ProLinkedFinishRef) -> EditDocument) {
        if (document.linkedFinishes.isNotEmpty()) {
            projectedSize(document, ProMath.intendedCanvasSize(document), recipe)
        }
    }

    private fun projectedSize(
        document: ProDocument, baseSize: ProPixelSize, recipe: (ProLinkedFinishRef) -> EditDocument
    ): ProPixelSize = document.linkedFinishes.fold(baseSize) { size, reference ->
        finishGeometry(size, reference, recipe(reference))
    }

    private fun finishGeometry(
        prior: ProPixelSize, reference: ProLinkedFinishRef, recipe: EditDocument
    ): ProPixelSize {
        require(sameGeometry(prior, reference.input)) {
            "Canvas proportions changed. The linked Regular finish remains on its original canvas."
        }
        val plan = PhotoGeometryPlan(prior.width, prior.height, PhotoGeometry.from(recipe))
        val next = ProPixelSize(plan.width, plan.height)
        require(sameGeometry(next, reference.output)) {
            "The linked Regular finish cannot be projected on this canvas."
        }
        return next
    }

    private fun sameGeometry(actual: ProPixelSize, original: ProPixelSize): Boolean {
        val cross = kotlin.math.abs(actual.width.toLong() * original.height -
            actual.height.toLong() * original.width)
        // Up to two pixels from bounded raster sizing and normalized crop rounding.
        return cross <= 2L * maxOf(original.width, original.height)
    }

    fun renderWithLoader(
        document: ProDocument,
        width: Int, height: Int, preview: Boolean,
        cancel: (() -> Unit)? = null,
        loader: (ProLayer, Int, Long) -> Bitmap
    ): Bitmap = renderComposition(document, width, height, preview, cancel) { layer, edge, pixels ->
        LoadedLayer(loader(layer, edge, pixels), layer.edits)
    }

    internal fun renderWithLoader(
        document: ProDocument, width: Int, height: Int, preview: Boolean,
        sharpenComparison: ProLocalSharpenComparison, loader: (ProLayer, Int, Long) -> Bitmap
    ): Bitmap = renderComposition(document, width, height, preview, cancel = null,
        sharpenComparison = sharpenComparison) { layer, edge, pixels ->
        LoadedLayer(loader(layer, edge, pixels), layer.edits)
    }

    private fun renderComposition(
        document: ProDocument,
        width: Int, height: Int, preview: Boolean,
        cancel: (() -> Unit)?,
        images: PreparedImages? = null,
        regularStickers: RegularStickerBitmaps? = null,
        draftLayer: Int = -1,
        draftStroke: InkStroke? = null,
        draftDynamics: ProBrushDynamics? = null,
        draftImage: ProLayer? = null,
        inspection: MaskInspection? = null,
        sharpenComparison: ProLocalSharpenComparison? = null,
        loader: (ProLayer, Int, Long) -> LoadedLayer
    ): Bitmap {
        require(ProMath.valid(document))
        require(width > 0 && height > 0 && width.toLong() * height <= 24_000_000L)
        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val onlyMask = inspection?.overlay == false
        output.setHasAlpha(!onlyMask && document.background == ProBackground.TRANSPARENT)
        val canvas = Canvas(output)
        canvas.drawColor(if (onlyMask) Color.BLACK else document.background.argb)
        var inspectProjection: InspectPaintedMask? = null
        fun renderLayer(index: Int, committed: ProLayer, target: Bitmap, canvas: Canvas, isolate: Boolean = false) {
            cancel?.invoke()
            val inspectThis = inspection != null && inspection.layerId == committed.layerId &&
                committed.paintedMask != null
            if (onlyMask && !inspectThis) return
            val drawable = committed.visible && committed.opacity > 0f
            if (!drawable && !inspectThis) return
            val edited = when {
                index != draftLayer -> committed
                draftImage != null -> draftImage
                draftStroke != null && committed.kind == ProLayerKind.DRAWING ->
                    committed.withBrushStroke(draftStroke, draftDynamics)
                else -> committed
            }
            val layer = if (isolate) edited.copy(opacity = 1f, blend = ProBlend.NORMAL) else edited
            val compoundProjection = layer.compoundMask?.let { mask ->
                requireNotNull(mask.projectionFor(layer, width, height)) {
                    "The linked mask no longer matches its layer."
                }
            }
            if (layer.kind != ProLayerKind.IMAGE) {
                if (layer.kind == ProLayerKind.ADJUSTMENT) {
                    renderAdjustment(target, canvas, layer, cancel)
                } else {
                    val creative = layer.edits.creative
                    val overlay = when (layer.kind) {
                        ProLayerKind.TEXT -> CreativeDocument(text = creative.text.map {
                            it.copy(x = layer.x, y = layer.y,
                                width = (it.width * layer.scale).coerceIn(.07f, 1f),
                                height = (it.height * layer.scale).coerceIn(.04f, 1f),
                                size = (it.size * layer.scale).coerceIn(.012f, .24f),
                                rotation = layer.rotationDegrees)
                        })
                        ProLayerKind.SHAPE -> CreativeDocument(shapes = creative.shapes.map {
                            it.copy(x = layer.x, y = layer.y,
                                width = (it.width * layer.scale).coerceIn(.018f, 1f),
                                height = (it.height * layer.scale).coerceIn(.018f, 1f),
                                rotation = layer.rotationDegrees)
                        })
                        ProLayerKind.DRAWING -> CreativeDocument(strokes = creative.strokes)
                        else -> CreativeDocument()
                    }
                    val save = canvas.saveLayer(
                        0f, 0f, width.toFloat(), height.toFloat(),
                        Paint().apply {
                            alpha = (layer.opacity * 255).roundToInt().coerceIn(0, 255)
                            blendMode = blend(layer.blend)
                        })
                    try {
                        val path = layer.cubicPath
                        val backdropGradient = layer.backdropGradient
                        if (backdropGradient != null) {
                            ProBackdropGradientRaster.draw(canvas, width, height, overlay.shapes.single(),
                                backdropGradient, cancel ?: {})
                        } else if (layer.brushDynamics.isNotEmpty()) {
                            ProBrushRaster.draw(canvas, layer, width, height, cancel)
                        } else if (path == null) CreativeRaster.drawIntoCanvas(canvas, overlay, width, height, cancel)
                        else {
                            val projection = requireNotNull(layer.cubicProjection(width, height))
                            require(ProCubicPathRaster.draw(canvas, path, projection.localToArtboard, cancel ?: {})) {
                                "This cubic path cannot be projected on the current canvas."
                            }
                        }
                        if (compoundProjection != null) {
                            ProCompoundMaskRaster.apply(canvas, width, height, compoundProjection,
                                requireNotNull(layer.compoundMask).selection, cancel)
                        }
                    } finally { canvas.restoreToCount(save) }
                }
                return
            }
            // Defringe uses the moving draft coverage to decide which RGB samples can donate.
            val sourceCache = images?.takeUnless {
                index == draftLayer && draftImage != null &&
                    layer.paintedMask?.takeIf { it.enabled }?.subject?.defringe != null
            }
            val prepared = sourceCache?.get(index)
            val image = prepared ?: prepareImage(index, layer, width, height, preview,
                images?.pixelsPerSource, regularStickers, cancel, loader, sharpenComparison?.sourceFor(layer)?.size)
            val outputImage = image.bitmap
            var retained = prepared != null
            try {
                if (!retained) retained = sourceCache?.keep(index, image) == true
                val mask = layer.paintedMask
                val refinedColorRange = mask?.takeIf { it.density != 0 && (it.enabled || inspectThis) }?.let {
                    ProPaintedMaskRaster.resolveColorRange(it, cancel)
                }
                val attachment = mask?.attachment
                val maskPose = attachment?.resolve(layer)
                val contentGeometry = if (attachment != null) {
                    ProPaintedMaskProjection(layer, width, height, image.decodedSize)
                } else null
                val projection = if (inspectThis) {
                    ProPaintedMaskProjection(layer, width, height, image.decodedSize, maskPose,
                        attachment?.fixedPerspective).also {
                        val inspectionBounds = when {
                            mask?.linkedSelection != null -> Rect(0, 0, width, height)
                            contentGeometry == null -> null
                            onlyMask -> Rect(0, 0, width, height)
                            else -> contentGeometry.canvasBounds().apply { union(it.canvasBounds()) }
                        }
                        inspectProjection = InspectPaintedMask(it, requireNotNull(mask), inspectionBounds, refinedColorRange)
                    }
                } else null
                if (onlyMask || !drawable) return
                val frame = if (layer.sourceSize != null) ProMath.bounds(layer, width, height)
                    else ProMath.bounds(layer, width, height, outputImage.width, outputImage.height)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                    alpha = (layer.opacity * 255).roundToInt().coerceIn(0, 255)
                    blendMode = blend(layer.blend)
                }
                if (compoundProjection != null) {
                    val saved = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), paint)
                    try {
                        drawPlacedImage(canvas, outputImage, frame, layer, width, height, Paint(Paint.FILTER_BITMAP_FLAG))
                        ProCompoundMaskRaster.apply(canvas, width, height, compoundProjection,
                            requireNotNull(layer.compoundMask).selection, cancel)
                    } finally { canvas.restoreToCount(saved) }
                    return
                }
                val painted = mask?.takeIf { it.enabled && it.density != 0 && it.hasRasterCoverage }
                if (painted != null) {
                    val geometry = projection ?: ProPaintedMaskProjection(
                        layer, width, height, image.decodedSize, maskPose, attachment?.fixedPerspective
                    )
                    val bounds = if (painted.linkedSelection != null && attachment == null) Rect(0, 0, width, height)
                        else (contentGeometry ?: geometry).canvasBounds()
                    if (!bounds.isEmpty) {
                        val isolated = canvas.saveLayer(RectF(bounds), paint)
                        try {
                            drawPlacedImage(canvas, outputImage, frame, layer, width, height,
                                Paint(Paint.FILTER_BITMAP_FLAG))
                            ProPaintedMaskRaster.apply(canvas, bounds, geometry, painted, cancel, refinedColorRange)
                        } finally { canvas.restoreToCount(isolated) }
                    }
                    return
                }
                val projectedFeather = layer.mask?.takeIf { layer.hasPhotoPerspective && it.feather > 0f }
                val feather = if (projectedFeather == null) featherMask(layer, width, height) else null
                val hasFeather = feather != null || projectedFeather != null
                val saved = if (hasFeather) canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), paint)
                    else canvas.save()
                try {
                    clipMask(canvas, layer)
                    drawPlacedImage(canvas, outputImage, frame, layer, width, height,
                        if (hasFeather) Paint(Paint.FILTER_BITMAP_FLAG) else paint)
                    if (projectedFeather != null) applyProjectedFeather(canvas, layer, projectedFeather)
                    if (feather != null) {
                        canvas.drawBitmap(feather, null, Rect(0, 0, width, height),
                            Paint().apply { blendMode = BlendMode.DST_IN })
                    }
                } finally {
                    canvas.restoreToCount(saved)
                    feather?.recycle()
                }
            } finally {
                if (!retained) outputImage.recycle()
            }

        }

        val tree = document.layerTree
        val overlayOwner = inspection?.takeIf { it.overlay }?.layerId
        var inspectSuppressedLayer = false
        fun hasLayer(nodes: List<ProLayerNode>, id: String): Boolean = nodes.any { node ->
            when (node) {
                is ProLayerNode.Layer -> node.id == id
                is ProLayerNode.Group -> hasLayer(node.children, id)
            }
        }

        val regionalGroupBounds = mutableMapOf<String, Rect>()
        fun renderGroups(
            nodes: List<ProLayerNode>, destination: Bitmap, groupCanvas: Canvas = Canvas(destination)
        ) {
            var position = 0
            while (position < nodes.size) {
                cancel?.invoke()
                val node = nodes[position++]
                if (node is ProLayerNode.Group && !node.visible) {
                    if (overlayOwner != null && hasLayer(node.children, overlayOwner)) inspectSuppressedLayer = true
                    while (true) {
                        val clipped = nodes.getOrNull(position) as? ProLayerNode.Layer ?: break
                        if (clipped.clippingBase != node.id) break
                        if (clipped.id == overlayOwner) inspectSuppressedLayer = true
                        position++
                    }
                    continue
                }
                val firstClip = nodes.getOrNull(position) as? ProLayerNode.Layer
                val hasRun = firstClip?.clippingBase == node.id
                val baseIndex = if (node is ProLayerNode.Layer) document.indexOfLayerId(node.id) else -1
                val baseLayer = document.layers.getOrNull(baseIndex)
                if (node is ProLayerNode.Layer && !hasRun) {
                    renderLayer(baseIndex, requireNotNull(baseLayer), destination, groupCanvas)
                    continue
                }
                if (!contributesToGroup(node, baseLayer) && inspection == null) {
                    while ((nodes.getOrNull(position) as? ProLayerNode.Layer)?.clippingBase == node.id) position++
                    continue
                }
                if (node is ProLayerNode.Group && node.compositing == ProGroupCompositing.PASS_THROUGH) {
                    check(!hasRun)
                    if (ProPassThroughGroupRaster.needsBackdropCopy(node)) {
                        val after = requireNotNull(destination.copy(Bitmap.Config.ARGB_8888, true))
                        try {
                            renderGroups(node.children, after)
                            ProPassThroughGroupRaster.composite(destination, after, node, cancel ?: {})
                        } finally { after.recycle() }
                    } else renderGroups(node.children, destination)
                    continue
                }
                require(baseLayer?.kind != ProLayerKind.ADJUSTMENT) {
                    "An adjustment layer cannot supply standalone clipping coverage."
                }
                val region = regionalGroupBounds[node.id]
                val base = Bitmap.createBitmap(region?.width() ?: width, region?.height() ?: height,
                    Bitmap.Config.ARGB_8888)
                try {
                    fun scratchCanvas() = Canvas(base).apply {
                        if (region != null) translate(-region.left.toFloat(), -region.top.toFloat())
                    }
                    if (node is ProLayerNode.Group) {
                        renderGroups(node.children, base, scratchCanvas())
                        node.effectStack?.takeIf { stack -> stack.effects.any { it.enabled } }?.let { stack ->
                            renderGroupEffects(base, stack, document, cancel ?: {},
                                ProPixelSize(width, height), region?.left ?: 0, region?.top ?: 0)
                        }
                        node.mask?.let { ProCompoundMaskRaster.applyGroup(scratchCanvas(), width, height, it, cancel) }
                    } else renderLayer(baseIndex, requireNotNull(baseLayer), base, scratchCanvas(), isolate = true)
                    while (true) {
                        val clipped = nodes.getOrNull(position) as? ProLayerNode.Layer ?: break
                        if (clipped.clippingBase != node.id) break
                        position++
                        val index = document.indexOfLayerId(clipped.id)
                        val layer = document.layers[index]
                        require(layer.kind != ProLayerKind.ADJUSTMENT) {
                            "An adjustment layer cannot use a standalone clipping mask."
                        }
                        if (!layer.visible || layer.opacity == 0f) continue
                        val overlay = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        try {
                            renderLayer(index, layer, overlay, Canvas(overlay), isolate = true)
                            renderClippedContribution(base, overlay, layer, cancel)
                        } finally { overlay.recycle() }
                    }
                    val opacity = if (node is ProLayerNode.Group) node.opacity else requireNotNull(baseLayer).opacity
                    groupCanvas.drawBitmap(base, region?.left?.toFloat() ?: 0f, region?.top?.toFloat() ?: 0f, Paint().apply {
                        alpha = (opacity * 255).roundToInt()
                        blendMode = blend(baseLayer?.blend ?: ProBlend.NORMAL)
                    })
                } finally { base.recycle() }
            }
        }

        try {
            if (tree == null || onlyMask) {
                document.layers.forEachIndexed { index, layer -> renderLayer(index, layer, output, canvas) }
            } else {
                val allowRegionalGroups = inspection == null && draftLayer < 0 && draftImage == null &&
                    draftStroke == null && sharpenComparison == null
                val scratchBytes = groupScratchBytes(document, tree.roots, width, height,
                    inspect = inspection != null, regionalGroupBounds = regionalGroupBounds.takeIf { allowRegionalGroups })
                require(scratchBytes <= MAX_GROUP_SCRATCH_BYTES) {
                    "This group composition exceeds the current rendering budget."
                }
                renderGroups(tree.roots, output)
                if (inspectSuppressedLayer && overlayOwner != null) {
                    val index = document.indexOfLayerId(overlayOwner)
                    val selected = document.layers.getOrNull(index)
                    if (selected != null) renderLayer(index, selected.copy(visible = false), output, canvas)
                }
            }
            inspectProjection?.let { (projection, mask, bounds, refinedColorRange) ->
                ProPaintedMaskRaster.inspect(canvas, projection, mask, overlay = !onlyMask, cancel = cancel,
                    inspectionBounds = bounds, refinedColorRange = refinedColorRange)
            }
            return output
        } catch (problem: Throwable) {
            output.recycle()
            throw problem
        }
    }

    /** Check the native graph before an edit can publish an expanding group effect. */
    internal fun supportsGroupExpandingEffectComposition(document: ProDocument): Boolean {
        val stacks = document.layerTree?.groupEffectStacks ?: return true
        if (stacks.isEmpty()) return true
        val nativeSize = ProMath.intendedCanvasSize(document)
        for (stack in stacks) {
            val softness = stack.effects.firstOrNull { it.groupShadowSoftness > 0 }?.groupShadowSoftness
            if (softness != null && !supportsGroupShadow(nativeSize, softness)) return false
        }
        if (stacks.none { stack ->
                stack.effects.any {
                    (it.groupOuterStroke != null || it.groupShadowSoftness > 0 ||
                        it.expandsGroupAlpha && it.groupMask != null) && it.enabled && it.strength > 0
                }
            }) return true
        return supportsGroupComposition(document, nativeSize)
    }

    internal fun supportsGroupComposition(document: ProDocument, size: ProPixelSize): Boolean {
        val tree = document.layerTree ?: return true
        return groupScratchBytes(document, tree.roots, size.width, size.height, inspect = false,
            regionalGroupBounds = mutableMapOf()) <= MAX_GROUP_SCRATCH_BYTES
    }

    private fun contributesToGroup(node: ProLayerNode, layer: ProLayer?): Boolean = when (node) {
        is ProLayerNode.Group -> node.opacity != 0f
        is ProLayerNode.Layer -> layer?.let { it.visible && it.opacity > 0f } == true
    }

    internal fun supportsProjectedGroupComposition(document: ProDocument, size: ProPixelSize): Boolean =
        !(ProLayerPrecision.hasPhotoPerspectiveUnderGroupMask(document) ||
            ProLayerPrecision.hasFeatheredPhotoPerspectiveInGroup(document) ||
            ProLayerPrecision.hasNestedMaskedOrFeatheredPhotoPerspective(document) ||
            ProLayerPrecision.hasExtendedGroupPaintedPhotoPerspective(document)) ||
            supportsGroupComposition(document, size)

    private fun groupShadowScratch(
        width: Int, height: Int, nativeSize: ProPixelSize, effect: ProEffectInstance
    ): Long {
        val soft = ProGroupShadow.softScratchBytes(width, height, nativeSize, effect.groupShadowSoftness)
        if (soft > 0L || effect.groupMask == null) return soft
        val distance = ProGroupShadow.distance(effect.amount)
        val dx = ProGroupShadow.scalePixels(distance, width, nativeSize.width)
        val dy = ProGroupShadow.scalePixels(distance, height, nativeSize.height)
        if (dx >= width || dy >= height) return 0L
        // A masked hard shadow now enters aggregate admission, including both
        // existing pixel rows beside its additional bounded mask coverage.
        return 8L * minOf(ProGroupStyleMask.CHUNK_PIXELS, width - dx) + 256L
    }

    private fun groupScratchBytes(
        document: ProDocument,
        nodes: List<ProLayerNode>,
        width: Int,
        height: Int,
        inspect: Boolean,
        regionalGroupBounds: MutableMap<String, Rect>? = null,
        nativeSize: ProPixelSize = ProMath.intendedCanvasSize(document),
        groupDepth: Int = 0,
        behindGroupMask: Boolean = false
    ): Long {
        val fullScratch = width.toLong() * height * 4
        var peak = 0L
        var position = 0
        while (position < nodes.size) {
            val node = nodes[position++]
            val firstClip = position
            var liveClip = false
            while (true) {
                val clip = nodes.getOrNull(position) as? ProLayerNode.Layer ?: break
                if (clip.clippingBase != node.id) break
                position++
                if (!liveClip) {
                    val layer = document.layers.getOrNull(document.indexOfLayerId(clip.id))
                    liveClip = contributesToGroup(clip, layer)
                }
            }
            if (node is ProLayerNode.Group && !node.visible) continue
            val layer = if (node is ProLayerNode.Layer) {
                document.layers.getOrNull(document.indexOfLayerId(node.id))
            } else null
            if (!contributesToGroup(node, layer) && !inspect) continue
            if (node is ProLayerNode.Layer && position == firstClip) {
                val flatFeather = layer?.takeIf {
                    groupDepth > 0 && it.kind == ProLayerKind.IMAGE && !it.hasPhotoPerspective
                }?.mask?.takeIf { it.feather > 0f }
                if (flatFeather != null) {
                    // The full-size ARGB Feather bitmap and isolated photo surface
                    // coexist with every live ancestor Group surface.
                    peak = maxOf(peak, 2 * fullScratch)
                }
                val projected = layer?.takeIf { groupDepth > 0 && it.hasPhotoPerspective }
                val feather = projected
                    ?.mask?.takeIf { it.feather > 0f }
                if (feather != null) {
                    // The projected layer and its feather tile coexist inside the group's surface.
                    peak = maxOf(peak, fullScratch + projectedFeatherTile(feather, width, height).byteCount)
                }
                if (projected != null && (groupDepth > 1 || behindGroupMask)) {
                    val mask = projected.paintedMask?.takeIf { it.enabled && it.density > 0 && it.hasRasterCoverage }
                    if (mask != null) {
                        val bounds = ProPaintedMaskProjection(projected, width, height, mask.source.size).canvasBounds()
                        if (!bounds.isEmpty) {
                            val layerBytes = bounds.width().toLong() * bounds.height() * 4
                            peak = maxOf(peak, layerBytes + ProPaintedMaskRaster.scratchBytes(bounds))
                        }
                    }
                }
                continue
            }
            val region = if (regionalGroupBounds != null && position == firstClip &&
                node is ProLayerNode.Group) {
                isolatedPhotoGroupBounds(node, document, width, height)
            } else null
            val nested = when {
                region != null -> {
                    regionalGroupBounds?.set(node.id, region)
                    region.width().toLong() * region.height() * 4
                }
                node is ProLayerNode.Group -> {
                    val direct = node.compositing == ProGroupCompositing.PASS_THROUGH &&
                        !ProPassThroughGroupRaster.needsBackdropCopy(node)
                    val styleMaskScratch = node.effectStack?.effects?.count {
                        it.expandsGroupAlpha && it.groupMask != null && it.enabled && it.strength > 0
                    }?.times(ProGroupStyleMask.SCRATCH_BYTES) ?: 0L
                    val effectScratch = (node.effectStack?.effects?.maxOfOrNull { effect ->
                        when {
                            !effect.enabled || effect.strength == 0 -> 0L
                            effect.groupOuterStroke != null -> ProGroupStroke.scratchBytes(width, height)
                            effect.groupShadow -> groupShadowScratch(width, height, nativeSize, effect)
                            else -> 0L
                        }
                    } ?: 0L) + styleMaskScratch
                    val childScratch = groupScratchBytes(document, node.children, width, height, inspect,
                        nativeSize = nativeSize, groupDepth = groupDepth + 1,
                        behindGroupMask = behindGroupMask || node.mask != null)
                    maxOf(childScratch, effectScratch) + if (direct) 0L else fullScratch
                }
                else -> fullScratch
            }
            // Clip overlays are allocated after the nested group has released its scratch.
            peak = maxOf(peak, nested, if (liveClip) 2 * fullScratch else 0L)
        }
        return peak
    }

    /** A cropped scratch is safe only when every live leaf draws within its recorded image rectangle. */
    private fun isolatedPhotoGroupBounds(
        group: ProLayerNode.Group, document: ProDocument, width: Int, height: Int
    ): Rect? {
        if (group.compositing != ProGroupCompositing.ISOLATED ||
            group.effectStack?.effects?.any { it.isSpatial } == true) return null

        val bounds = Rect()
        val neutralEdits = EditDocument()
        for (node in group.children) {
            if (node !is ProLayerNode.Layer || node.clippingBase != null) return null
            val layer = document.layers.getOrNull(document.indexOfLayerId(node.id)) ?: return null
            if (!layer.visible || layer.opacity == 0f) continue
            val original = layer.sourceSize ?: return null
            if (layer.kind != ProLayerKind.IMAGE || layer.sourcePlacement?.valid() != true ||
                layer.aspect != original.aspect || layer.rotationDegrees != 0f || layer.advancedPrecision != null ||
                layer.edits != neutralEdits || layer.mask != null || layer.paintedMask != null ||
                layer.compoundMask != null || layer.effect != ProPixelEffect.NONE || layer.effectStack != null ||
                layer.retouches.isNotEmpty() || layer.authoredClone != null || layer.authoredHeal != null ||
                layer.liquify != null || layer.localTone != null) return null

            val frame = ProMath.bounds(layer, width, height)
            val left = frame.left.toInt()
            val top = frame.top.toInt()
            val right = frame.right.toInt()
            val bottom = frame.bottom.toInt()
            if (left.toFloat() != frame.left || top.toFloat() != frame.top ||
                right.toFloat() != frame.right || bottom.toFloat() != frame.bottom) return null
            // Keep the rectangle and the one-pixel filtering fringe in the same artboard coordinates.
            val padded = Rect(left - 1, top - 1, right + 1, bottom + 1)
            if (padded.intersect(0, 0, width, height)) bounds.union(padded)
        }
        return bounds.takeUnless { it.isEmpty || it.width() == width && it.height() == height }
    }

    private fun renderClippedContribution(
        base: Bitmap, overlay: Bitmap, layer: ProLayer, cancel: (() -> Unit)?
    ) {
        val onBase = Canvas(base)
        val opacity = (layer.opacity * 255).roundToInt()
        if (layer.blend == ProBlend.NORMAL) {
            onBase.drawBitmap(overlay, 0f, 0f, Paint().apply {
                alpha = opacity
                blendMode = BlendMode.SRC_ATOP
            })
            return
        }

        // Apply the same Android blend kernels as ordinary layers on the base's
        // straight color. Restore its original coverage after every bounded band.
        val width = base.width
        val rowsPerBand = minOf(base.height, maxOf(1, 16_384 / width))
        val colors = IntArray(width * rowsPerBand)
        val coverage = ByteArray(colors.size)
        val paint = Paint().apply { alpha = opacity; blendMode = blend(layer.blend) }
        for (top in 0 until base.height step rowsPerBand) {
            cancel?.invoke()
            val rows = minOf(rowsPerBand, base.height - top)
            val cells = width * rows
            base.getPixels(colors, 0, width, 0, top, width, rows)
            for (index in 0 until cells) {
                coverage[index] = (colors[index] ushr 24).toByte()
                colors[index] = colors[index] or -0x1000000
            }
            base.setPixels(colors, 0, width, 0, top, width, rows)
            val clip = onBase.save()
            try {
                onBase.clipRect(0, top, width, top + rows)
                onBase.drawBitmap(overlay, 0f, 0f, paint)
            } finally { onBase.restoreToCount(clip) }
            base.getPixels(colors, 0, width, 0, top, width, rows)
            for (index in 0 until cells) {
                colors[index] = (colors[index] and 0x00FFFFFF) or
                    ((coverage[index].toInt() and 255) shl 24)
            }
            base.setPixels(colors, 0, width, 0, top, width, rows)
        }
    }

    private fun drawPlacedImage(
        canvas: Canvas, image: Bitmap, frame: ProRect, layer: ProLayer,
        width: Int, height: Int, paint: Paint
    ) {
        val transform = canvas.save()
        try {
            if (layer.advancedPrecision != null) {
                val placement = requireNotNull(ProLayerPrecision.projection(layer, width, height))
                canvas.concat(ProLayerPrecision.androidMatrix(
                    placement.localToArtboard, image.width.toDouble(), image.height.toDouble()
                ))
                canvas.drawBitmap(image, null, RectF(0f, 0f, image.width.toFloat(), image.height.toFloat()), paint)
            } else {
                if (layer.rotationDegrees != 0f) {
                    canvas.rotate(layer.rotationDegrees, layer.x * width, layer.y * height)
                }
                canvas.drawBitmap(image, null, RectF(frame.left, frame.top, frame.right, frame.bottom), paint)
            }
        } finally { canvas.restoreToCount(transform) }
    }

    internal fun maskPreviewProjection(
        layer: ProLayer, width: Int, height: Int, usePhotoMaskPlacement: Boolean = false
    ): ProPaintedMaskProjection {
        val source = requireNotNull(layer.sourceSize)
        val (edge, pixels) = imageDecodeBudget(layer, width, height, preview = true)
        val (w, h) = ImagePipeline.decodeSize(source.width, source.height, edge, pixels)
        val attachment = if (usePhotoMaskPlacement) layer.paintedMask?.attachment else null
        return ProPaintedMaskProjection(layer, width, height, ProPixelSize(w, h),
            attachment?.resolve(layer), attachment?.fixedPerspective)
    }

    internal fun imageDecodeBudget(layer: ProLayer, width: Int, height: Int, preview: Boolean): Pair<Int, Long> {
        val original = layer.sourceSize
        val editedDimensions = original?.let { ProImageGeometry.editedSize(it, layer.edits) }
        val cropFactor = if (original != null && editedDimensions != null) {
            val turned = layer.edits.quarterTurns % 2 != 0
            val orientedWidth = if (turned) original.height else original.width
            val orientedHeight = if (turned) original.width else original.height
            maxOf(1.0, orientedWidth.toDouble() / editedDimensions.width, orientedHeight.toDouble() / editedDimensions.height)
        } else 1.0
        val magnification = layer.advancedPrecision?.let { pose ->
            val affine = maxOf(1.0, pose.scaleX * (1.0 + kotlin.math.abs(pose.skewY)),
                pose.scaleY * (1.0 + kotlin.math.abs(pose.skewX)))
            if (layer.hasPhotoPerspective) affine / ProLayerPrecision.minimumPhotoDivisor(pose) else affine
        } ?: 1.0
        val estimatedEdge = (maxOf(width, height) * layer.scale.coerceIn(.1f, 2f) * 1.3 * cropFactor * magnification)
            .roundToInt()
        val projectiveEdge = if (layer.hasPhotoPerspective && original != null && editedDimensions != null) {
            photoPerspectiveDecodeEdge(layer, width, height, original, editedDimensions)
        } else 0
        val edge = maxOf(estimatedEdge, projectiveEdge).coerceIn(96, if (preview) 2048 else 5600)
        val pixels = (width.toDouble() * height * 2 * cropFactor * cropFactor * magnification * magnification)
            .toLong()
            .coerceIn(250_000L, if (preview) 3_000_000L else 12_000_000L)
        return edge to pixels
    }

    private fun photoPerspectiveDecodeEdge(
        layer: ProLayer, width: Int, height: Int, source: ProPixelSize, edited: ProPixelSize
    ): Int {
        val map = ProLayerPrecision.projection(layer, width, height)?.localToArtboard ?: return 0
        val m = map.matrixValues()
        val w = minOf(m[8], m[8] + m[6], m[8] + m[7], m[8] + m[6] + m[7])
        // Each quotient-rule numerator is affine in the other coordinate, so its
        // largest magnitude occurs at an endpoint. Bound the denominator separately.
        fun derivative(row: Int, axis: Int, editedPixels: Int): Double {
            val other = 1 - axis
            val step = m[6 + axis]
            val start = m[row + axis] * m[8] - m[row + 2] * step
            val end = start + m[row + axis] * m[6 + other] - m[row + other] * step
            return maxOf(abs(start), abs(end)) / (w * w * editedPixels)
        }
        val xx = derivative(0, 0, edited.width)
        val xy = derivative(0, 1, edited.height)
        val yx = derivative(3, 0, edited.width)
        val yy = derivative(3, 1, edited.height)
        // Bound the local stretch in any direction from row and column norms.
        val rowSum = maxOf(xx + xy, yx + yy)
        val columnSum = maxOf(xx + yx, xy + yy)
        return ceil(source.edge * sqrt(rowSum * columnSum)).toInt()
    }

    private fun renderClonedImage(
        source: Bitmap, clone: ProAuthoredClone, canReuse: Boolean, checkActive: () -> Unit
    ): Bitmap {
        checkActive()
        val size = ProPixelSize(source.width, source.height)
        val sampler = requireNotNull(clone.recipe.samplerFor(clone.target, size, checkActive))
        val output = if (canReuse && source.isMutable && source.config == Bitmap.Config.ARGB_8888) source
        else Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888).apply {
            setHasAlpha(source.hasAlpha())
        }
        try {
            val tileWidth = minOf(256, size.width)
            val tileHeight = minOf(size.height, ProCloneRetouchSampler.MAX_TILE_PIXELS / tileWidth)
            val pixels = IntArray(tileWidth * tileHeight)
            for (top in 0 until size.height step tileHeight) {
                val height = minOf(tileHeight, size.height - top)
                for (left in 0 until size.width step tileWidth) {
                    val width = minOf(tileWidth, size.width - left)
                    checkActive()
                    source.getPixels(pixels, 0, width, left, top, width, height)
                    sampler.fill(ProCloneRegion(left, top, width, height), pixels, pixels, checkActive)
                    output.setPixels(pixels, 0, width, left, top, width, height)
                }
            }
            checkActive()
            return output
        } catch (failure: Throwable) {
            if (output !== source) output.recycle()
            throw failure
        }
    }

    private fun prepareImage(
        index: Int, layer: ProLayer, width: Int, height: Int, preview: Boolean,
        previewSourceLimit: Long?, regularStickers: RegularStickerBitmaps?, cancel: (() -> Unit)?,
        loader: (ProLayer, Int, Long) -> LoadedLayer, comparisonSize: ProPixelSize?
    ): PreparedImage {
        val painted = layer.paintedMask?.takeIf { it.enabled }
        val subject = painted?.subject?.takeIf { it.defringe != null }
        val (edge, pixels) = imageDecodeBudget(layer, width, height, preview)
        val loaded = try {
            val nativeSize = subject?.mask?.sampleSize
                ?: layer.localTone?.takeIf { it.hasSpatialStroke }?.source?.size
                ?: comparisonSize
            if (nativeSize == null) loader(layer, edge, minOf(pixels, previewSourceLimit ?: pixels))
            else loader(layer, nativeSize.edge, nativeSize.pixelCount)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            throw MissingLayer(index, error)
        }
        val source = loaded.bitmap
        var sourceEdit: Bitmap? = null
        var edgeCleaned: Bitmap? = null
        var edited: Bitmap? = null
        var prepared: Bitmap? = null
        var cloned: Bitmap? = null
        var localAdjusted: Bitmap? = null
        var result: Bitmap? = null
        try {
            val liquify = layer.liquify
            val sourceWithEdits = if (liquify != null) {
                check(liquify.belongsTo(layer))
                ProLiquifyRaster.render(source, liquify, cancel ?: {})
            } else layer.authoredHeal?.let {
                check(it.belongsTo(layer))
                renderClonedImage(source, it, canReuse = false, checkActive = cancel ?: {})
            } ?: source
            sourceEdit = sourceWithEdits
            val cleaned = if (subject != null) {
                ProSubjectDefringeRaster.render(sourceWithEdits, requireNotNull(painted), subject, cancel ?: {})
            } else sourceWithEdits
            edgeCleaned = cleaned
            val corrected = ImagePipeline.renderWithStickers(cleaned, loaded.bitmapEdits, regularStickers, cancel)
            edited = corrected
            val cooked = if (layer.retouches.isEmpty()) corrected
                else ProRetouchRaster.apply(corrected, layer.retouches, cancel)
            prepared = cooked
            val retouched = layer.authoredClone?.let {
                check(it.belongsTo(layer))
                renderClonedImage(cooked, it, canReuse = cooked !== source, checkActive = cancel ?: {})
            } ?: cooked
            cloned = retouched
            val toned = layer.localTone?.let {
                check(it.belongsTo(layer))
                ProLocalToneRaster.render(retouched, it, cancel ?: {})
            } ?: retouched
            localAdjusted = toned
            val filtered = layer.effectStack.active()?.let { stack ->
                val checkActive = cancel ?: {}
                val masks = if (stack.effects.any { it.paintedMask != null }) {
                    ProEffectImageMaskTiles(stack, layer, ProPixelSize(source.width, source.height),
                        toned.width, toned.height, ProPixelSize(width, height), checkActive)
                } else null
                val scale = stack.effects.firstNotNullOfOrNull { it.displacement }?.let { style ->
                    val rotated = layer.edits.quarterTurns % 2 != 0
                    val useSourceHeight = rotated xor (style.axis == ProDisplacementAxis.VERTICAL)
                    val decoded = if (useSourceHeight) source.height else source.width
                    val original = if (useSourceHeight) style.source.size.height else style.source.size.width
                    (decoded.toFloat() / original).coerceAtMost(1f)
                } ?: 1f
                renderOrderedImage(toned, stack, canReuse = toned !== source, checkActive = checkActive,
                    masks = masks, displacementScale = scale)
            } ?: toned
            result = filtered
            return PreparedImage(filtered, ProPixelSize(source.width, source.height))
        } finally {
            if (source !== sourceEdit && source !== edgeCleaned && source !== edited &&
                source !== prepared && source !== cloned && source !== localAdjusted && source !== result) source.recycle()
            if (sourceEdit !== edgeCleaned && sourceEdit !== edited && sourceEdit !== prepared &&
                sourceEdit !== cloned && sourceEdit !== localAdjusted && sourceEdit !== result) sourceEdit?.recycle()
            if (edgeCleaned !== edited && edgeCleaned !== prepared && edgeCleaned !== cloned &&
                edgeCleaned !== localAdjusted && edgeCleaned !== result) edgeCleaned?.recycle()
            if (edited !== prepared && edited !== cloned && edited !== localAdjusted && edited !== result) edited?.recycle()
            if (prepared !== cloned && prepared !== localAdjusted && prepared !== result) prepared?.recycle()
            if (cloned !== localAdjusted && cloned !== result) cloned?.recycle()
            if (localAdjusted !== result) localAdjusted?.recycle()
        }
    }
}

