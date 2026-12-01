package com.greenezone.gzphotoeditor.editor

import android.graphics.Bitmap

internal object ProSubjectDefringeRaster {
    fun render(
        bitmap: Bitmap,
        mask: ProPaintedMask,
        subject: ProSubjectMatte,
        checkActive: () -> Unit
    ): Bitmap {
        val settings = requireNotNull(subject.defringe)
        val size = subject.mask.sampleSize
        require(mask.enabled && subject == mask.subject && subject.atNativeResolution &&
            size.width == bitmap.width && size.height == bitmap.height)
        checkActive()
        return if (subject.usesExtendedCoverage) renderBanded(bitmap, mask, subject, settings, checkActive)
        else renderSmall(bitmap, mask, subject.mask, settings, checkActive)
    }

    private fun renderSmall(
        bitmap: Bitmap, mask: ProPaintedMask, subject: ProSubjectMask,
        settings: ProSubjectDefringe, checkActive: () -> Unit
    ): Bitmap {
        val width = bitmap.width
        val height = bitmap.height
        val original = IntArray(width * height)
        bitmap.getPixels(original, 0, width, 0, 0, width, height)
        val matte = subject.copySamples()
        val brushes = BrushCoverage(mask, subject.sampleSize, checkActive)
        brushes.apply(matte, 0, height, checkActive)
        val cleaned = ProSubjectDefringeKernel.clean(width, height, original, matte, settings, checkActive)
            ?: return bitmap
        val copy = checkNotNull(bitmap.copy(Bitmap.Config.ARGB_8888, true))
        try {
            writeChangedRows(copy, 0, height, 0, original, cleaned, checkActive)
            return copy
        } catch (failure: Throwable) {
            copy.recycle()
            throw failure
        }
    }

    private fun renderBanded(
        bitmap: Bitmap, mask: ProPaintedMask, subject: ProSubjectMatte,
        settings: ProSubjectDefringe, checkActive: () -> Unit
    ): Bitmap {
        val master = subject.mask
        val size = master.sampleSize
        val width = size.width
        val refiner = subject.refinement?.let { ProSubjectRefinementTiles(size, it) }
        val opacity = subject.opacity?.lookup()
        val brushes = BrushCoverage(mask, size, checkActive)
        var result: Bitmap? = null
        try {
            ProSubjectDefringeKernel.cleanBanded(size, settings,
                readBand = { top, rows, original, matte ->
                    bitmap.getPixels(original, 0, width, 0, top, width, rows)
                    if (refiner == null) readCoverage(master, 0, top, width, rows, matte, checkActive)
                    else refiner.fillBand(top, rows, matte, checkActive) { part, scratch ->
                        readCoverage(master, part.columnOffset, part.rowOffset, part.width, part.height,
                            scratch, checkActive)
                    }
                    if (opacity != null) {
                        for (row in 0 until rows) {
                            checkActive()
                            val start = row * width
                            for (i in start until start + width) matte[i] = opacity[matte[i].toInt() and 255].toByte()
                        }
                    }
                    brushes.apply(matte, top, rows, checkActive)
                },
                writeBand = { top, rows, offset, original, cleaned ->
                    val copy = result ?: checkNotNull(bitmap.copy(Bitmap.Config.ARGB_8888, true)).also { result = it }
                    writeChangedRows(copy, top, rows, offset, original, cleaned, checkActive)
                },
                checkActive = checkActive
            )
            return result ?: bitmap
        } catch (failure: Throwable) {
            result?.recycle()
            throw failure
        }
    }

    private fun readCoverage(
        master: ProSubjectMask, left: Int, top: Int, width: Int, rows: Int, output: ByteArray,
        checkActive: () -> Unit
    ) {
        for (row in 0 until rows) {
            checkActive()
            val start = row * width
            for (x in 0 until width) output[start + x] = master.coverageAt(left + x, top + row).toByte()
        }
    }

    private fun writeChangedRows(
        bitmap: Bitmap, top: Int, rows: Int, offset: Int, original: IntArray, cleaned: IntArray,
        checkActive: () -> Unit
    ) {
        val width = bitmap.width
        for (row in 0 until rows) {
            checkActive()
            val start = offset + row * width
            var x = 0
            while (x < width) {
                if (cleaned[start + x] == original[start + x]) {
                    x++
                    continue
                }
                val left = x
                do { x++ } while (x < width && cleaned[start + x] != original[start + x])
                bitmap.setPixels(cleaned, start + left, width, left, top + row, x - left, 1)
            }
        }
    }

    /** Replays the existing brush sampler in the original photo's coordinates. */
    private class BrushCoverage(mask: ProPaintedMask, size: ProPixelSize, checkActive: () -> Unit) {
        private val width = size.width
        private val rows = minOf(size.height, ProMaskRegion.MAX_PIXELS / width)
        private val sampler = mask.coverage.takeIf { it.strokes.isNotEmpty() }?.sampler(width, size.height, checkActive)
        private val tile = if (sampler == null) IntArray(0) else IntArray(width * rows)
        private val dx = 1.0 / width
        private val dy = 1.0 / size.height

        fun apply(matte: ByteArray, top: Int, height: Int, checkActive: () -> Unit) {
            val brush = sampler ?: return
            for (localTop in 0 until height step rows) {
                checkActive()
                val region = ProMaskRegion(width, minOf(height - localTop, rows),
                    dx * .5, dy * .5, dx, 0.0, 0.0, dy, rowOffset = top + localTop)
                val start = localTop * width
                for (i in 0 until region.size) tile[i] = matte[start + i].toInt() and 255
                brush.apply(region, tile, checkActive)
                for (i in 0 until region.size) matte[start + i] = tile[i].toByte()
            }
        }
    }
}
