package com.greenezone.gzphotoeditor.editor

import android.graphics.Bitmap

/** Retouches cooked photo pixels before the ordered effects and final layer matte. */
internal object ProLocalToneRaster {
    fun render(source: Bitmap, record: ProLocalToneRecord, checkActive: () -> Unit): Bitmap {
        checkActive()
        val native = record.source.size
        val samplers = record.strokes.map { stroke ->
            ProMaskCoverage(listOf(stroke.cover)).sampler(native.width, native.height, checkActive)
        }
        val width = source.width
        val height = source.height
        val rowsPerTile = minOf(32, ProMaskRegion.MAX_PIXELS / width, height)
        require(rowsPerTile > 0 && width.toLong() * height <= ProAuthoredClone.MAX_SOURCE_PIXELS)
        val pixels = IntArray(width * rowsPerTile)
        val coverage = IntArray(pixels.size)
        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            it.setHasAlpha(source.hasAlpha())
        }
        try {
            for (top in 0 until height step rowsPerTile) {
                val rows = minOf(rowsPerTile, height - top)
                val region = ProMaskRegion(width, rows, .5 / width, .5 / height,
                    1.0 / width, 0.0, 0.0, 1.0 / height, rowOffset = top)
                checkActive()
                source.getPixels(pixels, 0, width, 0, top, width, rows)
                for ((index, stroke) in record.strokes.withIndex()) {
                    coverage.fill(0, toIndex = region.size)
                    samplers[index].apply(region, coverage, checkActive)
                    for (pixel in 0 until region.size) {
                        if (coverage[pixel] != 0) {
                            pixels[pixel] = localTonePixel(pixels[pixel], stroke.kind, stroke.strength, coverage[pixel])
                        }
                    }
                }
                output.setPixels(pixels, 0, width, 0, top, width, rows)
            }
            checkActive()
            return output
        } catch (problem: Throwable) {
            output.recycle()
            throw problem
        }
    }
}
