package com.greenezone.gzphotoeditor.editor

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.RectF
import android.graphics.Paint
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Pure geometry and conservative device-memory budget calculations. */
object GeometryMath {
    /** Centered rectangle inside a rotated image, excluding transparent corners. */
    fun safeStraightenCrop(width: Int, height: Int, angle: Float): Pair<Int, Int> {
        require(width > 0 && height > 0)
        if (abs(angle) < .001f) return width to height
        val radians = abs(angle.toDouble()) * PI / 180.0
        val c = abs(cos(radians))
        val s = abs(sin(radians))
        val aspect = width.toDouble() / height
        val maxHeight = min(
            width / (aspect * c + s),
            height / (aspect * s + c)
        ).coerceAtLeast(1.0)
        return ((maxHeight * aspect).toInt().coerceIn(1, width)) to
            (maxHeight.toInt().coerceIn(1, height))
    }

    fun cropOrigin(fullWidth: Int, fullHeight: Int, w: Int, h: Int, x: Float, y: Float): Pair<Int, Int> {
        require(w > 0 && h > 0 && fullWidth >= w && fullHeight >= h)
        val roomX = fullWidth - w
        val roomY = fullHeight - h
        val cx = if (x.isFinite()) x.coerceIn(0f, 1f) else .5f
        val cy = if (y.isFinite()) y.coerceIn(0f, 1f) else .5f
        return (roomX * cx).roundToInt().coerceIn(0, roomX) to
            (roomY * cy).roundToInt().coerceIn(0, roomY)
    }

    /** Allows extra decode/render/transform/canvas buffers and app overhead. */
    fun safeExportPixels(memoryClassMB: Int): Long {
        val available = (memoryClassMB - 64).coerceAtLeast(40).toLong() * 1024 * 1024
        return (available / 20L).coerceIn(2_000_000L, 24_000_000L)
    }
}

/**
 * All bitmap work is software sRGB, caller runs on Dispatchers.Default/IO.
 * No network and no writes to the source URI.
 */
object ImagePipeline {
    const val PREVIEW_MAX_EDGE = 1400
    const val MAX_EXPORT_PIXELS = 24_000_000L

    const val EXPORT_MAX_EDGE = 12_000

    internal fun decodeSize(
        width: Int, height: Int, maxEdge: Int, maxPixels: Long
    ): Pair<Int, Int> {
        require(width > 0 && height > 0 && maxEdge > 0 && maxPixels > 0)
        val sideScale = min(1.0, maxEdge.toDouble() / maxOf(width, height))
        val pixelScale = min(1.0, sqrt(maxPixels.toDouble() / (width.toLong() * height)))
        val scale = min(sideScale, pixelScale)
        return maxOf(1, (width * scale).roundToInt()) to maxOf(1, (height * scale).roundToInt())
    }

    fun decode(
        resolver: ContentResolver,
        uri: Uri,
        maxEdge: Int,
        maxPixels: Long,
        onHeader: ((width: Int, height: Int) -> Unit)? = null
    ): Bitmap = decodeSource(ImageDecoder.createSource(resolver, uri), maxEdge, maxPixels, onHeader)

    internal fun decodeSource(
        source: ImageDecoder.Source,
        maxEdge: Int,
        maxPixels: Long,
        onHeader: ((width: Int, height: Int) -> Unit)? = null
    ): Bitmap {
        require(maxEdge > 0 && maxPixels > 0) { "Invalid image decode budget" }
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val width = info.size.width
            val height = info.size.height
            val (targetWidth, targetHeight) = decodeSize(width, height, maxEdge, maxPixels)
            onHeader?.invoke(width, height)
            if (targetWidth != width || targetHeight != height) {
                decoder.setTargetSize(targetWidth, targetHeight)
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        }
    }

    fun centerCropSize(width: Int, height: Int, ratio: CropRatio): Pair<Int, Int> =
        CropMath.presetSize(width, height, ratio)

    /**
     * Each result owns its new cropped/rotated bitmaps; borrowed input is never recycled.
     * Straightening produces a transparent-cornered intermediate, then a conservative
     * centered safe crop before the regular aspect/position crop.
     */
    fun geometry(input: Bitmap, document: EditDocument): Bitmap =
        geometry(input, PhotoGeometryPlan(input.width, input.height, PhotoGeometry.from(document)))

    private fun geometry(input: Bitmap, plan: PhotoGeometryPlan, ownsInput: Boolean = false): Bitmap {
        var working = input
        fun replace(next: Bitmap) {
            if (working !== next && (working !== input || ownsInput)) working.recycle()
            working = next
        }
        try {
            if (!plan.orientation.isIdentity) {
                replace(Bitmap.createBitmap(input, 0, 0, input.width, input.height, plan.orientation, true))
            }
            if (!plan.straighten.isIdentity) {
                replace(Bitmap.createBitmap(working, 0, 0, working.width, working.height, plan.straighten, true))
                if (plan.safeWidth < working.width || plan.safeHeight < working.height) {
                    replace(Bitmap.createBitmap(working, plan.safeLeft, plan.safeTop, plan.safeWidth, plan.safeHeight))
                }
            }
            if (!plan.upright.isIdentity) {
                val adjusted = Bitmap.createBitmap(working.width, working.height, Bitmap.Config.ARGB_8888)
                try {
                    Canvas(adjusted).drawBitmap(working, plan.upright, Paint(Paint.FILTER_BITMAP_FLAG))
                } catch (error: Throwable) {
                    adjusted.recycle()
                    throw error
                }
                replace(adjusted)
            }
            val (originX, originY, cropWidth, cropHeight) = plan.crop
            if (cropWidth < working.width || cropHeight < working.height) {
                replace(Bitmap.createBitmap(working, originX, originY, cropWidth, cropHeight))
            }
            return working
        } catch (error: Throwable) {
            if ((working !== input || ownsInput) && !working.isRecycled) working.recycle()
            throw error
        }
    }

    private const val LINEAR_SRGB_STEPS = 16_384
    private val edgeLighteningDecode by lazy {
        DoubleArray(256) { code ->
            val encoded = code / 255.0
            if (encoded <= .04045) encoded / 12.92 else ((encoded + .055) / 1.055).pow(2.4)
        }
    }
    private val edgeLighteningEncode by lazy {
        IntArray(LINEAR_SRGB_STEPS + 1) { index ->
            val linear = index.toDouble() / LINEAR_SRGB_STEPS
            val encoded = if (linear <= .0031308) linear * 12.92 else 1.055 * linear.pow(1.0 / 2.4) - .055
            (encoded * 255.0).roundToInt()
        }
    }

    private fun lightenEdges(input: Bitmap, amount: Float, cancelCheck: (() -> Unit)?): Bitmap {
        val width = input.width
        val height = input.height
        cancelCheck?.invoke()
        val corrected = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            corrected.setHasAlpha(input.hasAlpha())
            val row = IntArray(width)
            // Use the same unit focal radius as the native manual lens correction.
            val xRadiusSquared = DoubleArray(width) { x ->
                val nx = (x + .5) * 2.0 / width - 1.0
                nx * nx
            }
            val strength = .25 * amount
            val toLinear = edgeLighteningDecode
            val toEncoded = edgeLighteningEncode
            fun lightened(code: Int, gain: Double): Int {
                val index = (toLinear[code] * gain * LINEAR_SRGB_STEPS)
                    .roundToInt().coerceAtMost(LINEAR_SRGB_STEPS)
                return toEncoded[index]
            }
            for (y in 0 until height) {
                cancelCheck?.invoke()
                input.getPixels(row, 0, width, 0, y, width, 1)
                val ny = (y + .5) * 2.0 / height - 1.0
                val yRadiusSquared = ny * ny
                for (x in row.indices) {
                    if (x and 511 == 0) cancelCheck?.invoke()
                    val pixel = row[x]
                    val gain = 1.0 / (1.0 - strength * (xRadiusSquared[x] + yRadiusSquared))
                    val red = lightened((pixel ushr 16) and 255, gain)
                    val green = lightened((pixel ushr 8) and 255, gain)
                    val blue = lightened(pixel and 255, gain)
                    row[x] = (pixel and 0xff000000.toInt()) or (red shl 16) or (green shl 8) or blue
                }
                corrected.setPixels(row, 0, width, 0, y, width, 1)
            }
            return corrected
        } catch (error: Throwable) {
            corrected.recycle()
            throw error
        }
    }

    /** Bounded, exact cache for repeated colors and local detail in one GIF export. */
    internal class GifColors private constructor(internal val prepared: ToneMath.Prepared) {
        private val keys = IntArray(16_384)
        private val detailKeys = IntArray(keys.size)
        private val results = IntArray(keys.size)
        private val occupied = BooleanArray(keys.size)
        var hits = 0L
            private set
        var misses = 0L
            private set

        fun adjust(argb: Int, detail: Float = 0f): Int {
            // Detail has already been calculated from this frame's neighborhood.
            // Preserve its exact bits; equal colors with different surroundings must
            // never share a result merely because their source ARGB values match.
            val detailKey = detail.toRawBits()
            val slot = ((argb * -1640531527) xor (detailKey * -1640531527)) ushr 18
            if (occupied[slot] && keys[slot] == argb && detailKeys[slot] == detailKey) {
                hits++
                return results[slot]
            }
            val adjusted = ToneMath.adjustPrepared(argb, prepared, 0, 0, 1, 1, detail)
            keys[slot] = argb
            detailKeys[slot] = detailKey
            results[slot] = adjusted
            occupied[slot] = true
            misses++
            return adjusted
        }

        companion object {
            fun forGrade(grade: Grade): GifColors? {
                // Coordinate-dependent effects cannot share results. Denoise is
                // already included in the input pixel; local detail is in the key.
                if (grade.vignette > 0f || grade.grain > 0f) return null
                val prepared = ToneMath.prepare(grade)
                return if (prepared.isNeutral) null else GifColors(prepared)
            }
        }
    }

    /**
     * Five sliding source rows and one rendered row. Does not allocate frame-sized
     * pixel IntArrays. Detail, curves and masks share one final-resolution render.
     */
    fun render(input: Bitmap, document: EditDocument, cancelCheck: (() -> Unit)? = null): Bitmap =
        render(input, document, null, cancelCheck)

    internal fun render(
        input: Bitmap, document: EditDocument, gifColors: GifColors?, cancelCheck: (() -> Unit)?
    ): Bitmap = render(input, document, gifColors, null, cancelCheck)

    internal fun renderWithStickers(
        input: Bitmap, document: EditDocument, stickers: RegularStickerBitmaps?, cancelCheck: (() -> Unit)? = null
    ): Bitmap = render(input, document, null, stickers, cancelCheck)

    internal fun renderWithFrameBounds(
        input: Bitmap, document: EditDocument, stickers: RegularStickerBitmaps?, cancelCheck: (() -> Unit)?,
        frameBounds: (Int, Int) -> RectF
    ): Bitmap = render(input, document, null, stickers, cancelCheck, frameBounds)

    private fun render(
        input: Bitmap, document: EditDocument, gifColors: GifColors?, stickers: RegularStickerBitmaps?,
        cancelCheck: (() -> Unit)?, frameBounds: ((Int, Int) -> RectF)? = null
    ): Bitmap {
        require(document.precisionLens.isNeutral && document.precisionPerspective.isNeutral) {
            "This optical recipe needs its verified high-bit source."
        }
        val view = PhotoGeometry.from(document)
        val plan = PhotoGeometryPlan(input.width, input.height, view)
        val source = if (document.edgeLightening == 0f) geometry(input, plan)
        else geometry(lightenEdges(input, document.edgeLightening, cancelCheck), plan, ownsInput = true)
        val projections = HashMap<PhotoGeometry, PrivacyProjection>()
        fun project(mark: PrivacyEdit): PrivacyProjection? {
            val anchor = mark.authoringGeometry?.takeUnless { it == view } ?: return null
            return projections.getOrPut(anchor) {
                plan.projectFrom(PhotoGeometryPlan(input.width, input.height, anchor))
            }
        }
        var output: Bitmap? = null
        var returnedGeometry = false
        try {
            fun composite(image: Bitmap, owned: Boolean): Bitmap {
                if (CreativeRaster.isEmpty(document.creative)) return image
                val target = if (owned && image.isMutable) image
                    else image.copy(Bitmap.Config.ARGB_8888, true)
                        ?: throw IllegalStateException("Cannot allocate drawing layer")
                try {
                    CreativeRaster.drawIntoWithFrameBounds(target, document.creative, stickers, cancelCheck,
                        frameBounds?.invoke(target.width, target.height))
                } catch (error: Throwable) {
                    if (target !== image && !target.isRecycled) target.recycle()
                    throw error
                }
                return target
            }
            val prepared = gifColors?.prepared ?: ToneMath.prepare(document.grade)
            val masks = MaskMath.prepare(document.masks)
            if (prepared.isNeutral && masks.isEmpty()) {
                if (document.privacy.isEmpty() && CreativeRaster.isEmpty(document.creative)) {
                    returnedGeometry = true
                    return source
                }
                val photo = if (document.privacy.isEmpty()) source
                    else PrivacyRaster.applyProjected(source, document.privacy, cancelCheck, ::project)
                try {
                    return composite(photo, photo !== source)
                } catch (error: Throwable) {
                    if (photo !== source && !photo.isRecycled) photo.recycle()
                    throw error
                }
            }

            val width = source.width
            val height = source.height
            val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            result.setHasAlpha(source.hasAlpha())
            output = result
            val rows = Array(5) { IntArray(width) }
            val rendered = IntArray(width)
            val hasDenoise = document.grade.denoise > 0f
            val hasDetail = document.grade.sharpen != 0f || document.grade.texture != 0f ||
                document.grade.clarity != 0f
            val lightRows = if (hasDetail) Array(5) { FloatArray(width) } else null
            val vertical3 = if (hasDetail) FloatArray(width) else null
            val vertical5 = if (hasDetail) FloatArray(width) else null

            fun readRow(index: Int, row: Int) {
                source.getPixels(rows[index], 0, width, 0, row.coerceIn(0, height - 1), width, 1)
                val lights = lightRows?.get(index)
                if (lights != null) for (x in 0 until width) {
                    lights[x] = DetailMath.luminance(rows[index][x])
                }
            }
            for (i in 0..4) readRow(i, i - 2)

            for (y in 0 until height) {
                if (y % 16 == 0) cancelCheck?.invoke()
                var horizontal3 = 0f
                var horizontal5 = 0f
                if (lightRows != null && vertical3 != null && vertical5 != null) {
                    for (x in 0 until width) {
                        vertical3[x] = lightRows[1][x] + lightRows[2][x] + lightRows[3][x]
                        vertical5[x] = vertical3[x] + lightRows[0][x] + lightRows[4][x]
                    }
                    horizontal3 = vertical3[0] * 2f + vertical3[min(1, width - 1)]
                    horizontal5 = vertical5[0] * 3f + vertical5[min(1, width - 1)] +
                        vertical5[min(2, width - 1)]
                }
                for (x in 0 until width) {
                    val sourcePixel = if (hasDenoise) {
                        DetailMath.denoise(rows, x, document.grade.denoise)
                    } else rows[2][x]
                    val detail = if (lightRows != null) {
                        DetailMath.detailDeltaFromAverages(
                            lightRows[2][x], horizontal3 / 9f, horizontal5 / 25f, document.grade
                        )
                    } else 0f
                    val base = gifColors?.adjust(sourcePixel, detail)
                        ?: ToneMath.adjustPrepared(sourcePixel, prepared, x, y, width, height, detail)
                    rendered[x] = MaskMath.adjust(base, masks, x, y, width, height)
                    if (vertical3 != null && vertical5 != null) {
                        horizontal3 += vertical3[min(width - 1, x + 2)] -
                            vertical3[maxOf(0, x - 1)]
                        horizontal5 += vertical5[min(width - 1, x + 3)] -
                            vertical5[maxOf(0, x - 2)]
                    }
                }
                result.setPixels(rendered, 0, width, 0, y, width, 1)
                if (y < height - 1) {
                    val reusable = rows[0]
                    for (i in 0..3) rows[i] = rows[i + 1]
                    rows[4] = reusable
                    if (lightRows != null) {
                        val old = lightRows[0]
                        for (i in 0..3) lightRows[i] = lightRows[i + 1]
                        lightRows[4] = old
                    }
                    readRow(4, min(y + 3, height - 1))
                }
            }
            if (document.privacy.isNotEmpty()) {
                val privacyResult = PrivacyRaster.applyProjected(result, document.privacy, cancelCheck, ::project)
                output = privacyResult
                result.recycle()
            }
            val finalPhoto = composite(output ?: result, true)
            output = null
            return finalPhoto
        } catch (error: Throwable) {
            if (output != null && !output.isRecycled) output.recycle()
            throw error
        } finally {
            if (!returnedGeometry && source !== input && !source.isRecycled) source.recycle()
        }
    }

    /** Histogram reads at most about 12,000 sampled pixels. Run off UI thread. */
    fun luminanceHistogram(image: Bitmap, buckets: Int = 64): IntArray {
        require(buckets > 1)
        val counts = IntArray(buckets)
        val total = image.width.toLong() * image.height
        val stride = maxOf(1, sqrt(total / 12000.0).roundToInt())
        for (y in 0 until image.height step stride) {
            for (x in 0 until image.width step stride) {
                val light = DetailMath.luminance(image.getPixel(x, y))
                counts[(light * (buckets - 1)).roundToInt().coerceIn(0, buckets - 1)]++
            }
        }
        return counts
    }

    /**
     * Only needed when converting transparency to JPEG. JPEG has no alpha.
     * Caller owns and recycles returned temporary.
     */
    fun compositeWhite(source: Bitmap): Bitmap {
        val opaque = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        opaque.setHasAlpha(false)
        val canvas = android.graphics.Canvas(opaque)
        canvas.drawColor(android.graphics.Color.WHITE)
        canvas.drawBitmap(source, 0f, 0f, null)
        return opaque
    }
}
