package com.greenezone.gzphotoeditor.editor

import android.graphics.Bitmap
import android.graphics.Rect
import kotlin.math.floor
import kotlin.math.roundToInt

/** Rasterizes an oriented source-space mesh with premultiplied interpolation. */
internal object ProLiquifyRaster {
    private const val TILE_PIXELS = 16_384

    fun render(source: Bitmap, record: ProLiquifyRecord, checkActive: () -> Unit = {}): Bitmap {
        checkActive()
        val width = source.width
        val height = source.height
        require(width.toLong() * height <= ProLiquifyRecord.MAX_SOURCE_PIXELS)
        val warp = if (record.strokes.isEmpty()) null else ProLiquifyWarp.create(record, checkActive)
        val material = record.material
        val native = record.source.size
        val coverageSampler = material?.coverage?.takeIf { it.strokes.isNotEmpty() }
            ?.sampler(native.width, native.height, checkActive)
        val textureArea = material?.baseRegion?.let {
            Rect(projectEdge(it.left, native.width, width), projectEdge(it.top, native.height, height),
                projectEdge(it.right, native.width, width), projectEdge(it.bottom, native.height, height))
        }
        val weave = material?.let { ProMaterialWeave(it, native, width, height) }
        val pixels = IntArray(width * height)
        source.getPixels(pixels, 0, width, 0, 0, width, height)
        val bandRows = minOf(32, (TILE_PIXELS / width).coerceAtLeast(1), height)
        val band = IntArray(width * bandRows)
        val sample = DoubleArray(2)
        val textureSourcePoint = sample.takeIf { warp != null && material?.followsWarp == true }
        val coverage = material?.let { IntArray(band.size) }
        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            setHasAlpha(source.hasAlpha())
        }
        try {
            for (top in 0 until height step bandRows) {
                val rows = minOf(height - top, bandRows)
                if (coverage != null) {
                    coverage.fill(0, toIndex = rows * width)
                    if (textureArea != null) {
                        for (row in maxOf(0, textureArea.top - top) until minOf(rows, textureArea.bottom - top)) {
                            coverage.fill(255, row * width + textureArea.left, row * width + textureArea.right)
                        }
                    }
                    coverageSampler?.apply(ProMaskRegion(width, rows,
                        .5 / width, .5 / height, 1.0 / width, 0.0, 0.0, 1.0 / height, rowOffset = top),
                        coverage, checkActive)
                }
                for (row in 0 until rows) {
                    checkActive()
                    val y = (top + row + .5) / height
                    val start = row * width
                    for (column in 0 until width) {
                        val x = (column + .5) / width
                        warp?.map(x, y, sample)
                        val argb = if (warp == null || sample[0] == x && sample[1] == y) {
                            pixels[(top + row) * width + column]
                        } else {
                            interpolate(pixels, width, height, sample[0], sample[1])
                        }
                        val index = start + column
                        band[index] = if (weave == null || coverage == null) argb
                            else weave.shade(argb, coverage[index], column, top + row, textureSourcePoint)
                    }
                }
                output.setPixels(band, 0, width, 0, top, width, rows)
            }
            checkActive()
            return output
        } catch (problem: Throwable) {
            output.recycle()
            throw problem
        }
    }

    // First output pixel whose center is at or beyond this native edge.
    private fun projectEdge(edge: Int, nativeLength: Int, outputLength: Int): Int {
        val denominator = 2L * nativeLength
        val numerator = 2L * edge * outputLength - nativeLength
        return ((numerator + denominator - 1) / denominator).toInt().coerceIn(0, outputLength)
    }

    private fun interpolate(pixels: IntArray, width: Int, height: Int, x: Double, y: Double): Int {
        val px = (x * width - .5).coerceIn(0.0, width - 1.0)
        val py = (y * height - .5).coerceIn(0.0, height - 1.0)
        val left = floor(px).toInt()
        val top = floor(py).toInt()
        val right = minOf(width - 1, left + 1)
        val bottom = minOf(height - 1, top + 1)
        val wx = px - left
        val wy = py - top
        val p00 = pixels[top * width + left]
        val p10 = pixels[top * width + right]
        val p01 = pixels[bottom * width + left]
        val p11 = pixels[bottom * width + right]
        if (p00 == p10 && p00 == p01 && p00 == p11) return p00
        val a00 = (p00 ushr 24) * (1.0 - wx) * (1.0 - wy)
        val a10 = (p10 ushr 24) * wx * (1.0 - wy)
        val a01 = (p01 ushr 24) * (1.0 - wx) * wy
        val a11 = (p11 ushr 24) * wx * wy
        val alpha = a00 + a10 + a01 + a11
        val coverage = alpha.roundToInt().coerceIn(0, 255)
        if (coverage == 0) return 0
        fun channel(shift: Int): Int = ((((p00 ushr shift) and 255) * a00 +
            ((p10 ushr shift) and 255) * a10 + ((p01 ushr shift) and 255) * a01 +
            ((p11 ushr shift) and 255) * a11) / alpha).roundToInt().coerceIn(0, 255)
        return (coverage shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }
}
