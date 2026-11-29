package com.greenezone.gzphotoeditor.editor

import android.graphics.Bitmap

/** Retouches cooked photo pixels before the ordered effects and final layer matte. */
internal object ProLocalToneRaster {
    fun render(source: Bitmap, record: ProLocalToneRecord, checkActive: () -> Unit): Bitmap {
        checkActive()
        val native = record.source.size
        val nativeGrid = record.hasSpatialStroke
        if (nativeGrid) require(source.width == native.width && source.height == native.height &&
            ProLocalToneRecord.supportsNativeGrid(native))
        val samplers = record.strokes.map { stroke ->
            ProMaskCoverage(listOf(stroke.cover)).sampler(native.width, native.height, checkActive)
        }
        val seeds = record.strokes.map { it.grainSeed?.let(ProLocalGrain::decodeSeed) }
        val width = source.width
        val height = source.height
        val rowsPerTile = minOf(32, ProMaskRegion.MAX_PIXELS / width, height)
        require(rowsPerTile > 0 && width.toLong() * height <= ProAuthoredClone.MAX_SOURCE_PIXELS)
        val pixels = IntArray(width * rowsPerTile)
        val coverage = IntArray(pixels.size)
        val halo = if (record.hasSharpen || record.hasBlur) IntArray(width * minOf(rowsPerTile + 2, height)) else null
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
                val haloTop = maxOf(0, top - 1)
                val haloRows = minOf(height, top + rows + 1) - haloTop
                if (halo != null) source.getPixels(halo, 0, width, 0, haloTop, width, haloRows)
                for ((index, stroke) in record.strokes.withIndex()) {
                    coverage.fill(0, toIndex = region.size)
                    samplers[index].apply(region, coverage, checkActive)
                    if (stroke.kind == ProLocalToneKind.GRAIN) {
                        val seed = requireNotNull(seeds[index])
                        for (row in 0 until rows) {
                            checkActive()
                            val offset = row * width
                            for (column in 0 until width) {
                                val pixel = offset + column
                                if (coverage[pixel] != 0) {
                                    pixels[pixel] = ProLocalGrain.pixel(pixels[pixel], column, top + row,
                                        seed, stroke.strength, coverage[pixel])
                                }
                            }
                        }
                    } else if (stroke.kind.usesNativeGrid) {
                        val blur = stroke.kind == ProLocalToneKind.BLUR
                        val basis = requireNotNull(halo)
                        for (row in 0 until rows) {
                            checkActive()
                            val offset = row * width
                            val sourceRow = top + row - haloTop
                            for (column in 0 until width) {
                                val pixel = offset + column
                                if (coverage[pixel] != 0) {
                                    pixels[pixel] = localSpatialTonePixel(pixels[pixel], basis, width, haloRows,
                                        column, sourceRow, stroke.strength, coverage[pixel], blur = blur)
                                }
                            }
                        }
                    } else for (pixel in 0 until region.size) {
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
