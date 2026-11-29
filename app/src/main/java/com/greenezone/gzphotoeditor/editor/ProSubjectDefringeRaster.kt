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
        val count = size.pixelCount.toInt()
        val original = IntArray(count)
        bitmap.getPixels(original, 0, size.width, 0, 0, size.width, size.height)
        val matte = effectiveMatte(mask, subject.mask, checkActive)
        val cleaned = ProSubjectDefringeKernel.clean(size.width, size.height, original, matte, settings, checkActive)
            ?: return bitmap
        val copy = checkNotNull(bitmap.copy(Bitmap.Config.ARGB_8888, true))
        try {
            for (row in 0 until size.height) {
                checkActive()
                val start = row * size.width
                var x = 0
                while (x < size.width) {
                    if (cleaned[start + x] == original[start + x]) {
                        x++
                        continue
                    }
                    val left = x
                    do { x++ } while (x < size.width && cleaned[start + x] != original[start + x])
                    copy.setPixels(cleaned, start + left, size.width, left, row, x - left, 1)
                }
            }
            return copy
        } catch (failure: Throwable) {
            copy.recycle()
            throw failure
        }
    }

    private fun effectiveMatte(
        mask: ProPaintedMask,
        subject: ProSubjectMask,
        checkActive: () -> Unit
    ): ByteArray {
        val width = subject.sampleSize.width
        val height = subject.sampleSize.height
        val base = subject.copySamples()
        if (mask.coverage.strokes.isEmpty()) return base
        val sampler = mask.coverage.sampler(width, height, checkActive)
        val rows = minOf(height, ProMaskRegion.MAX_PIXELS / width)
        val tile = IntArray(width * rows)
        val dx = 1.0 / width
        val dy = 1.0 / height
        for (top in 0 until height step rows) {
            checkActive()
            val region = ProMaskRegion(width, minOf(height - top, rows),
                dx * .5, dy * .5, dx, 0.0, 0.0, dy, rowOffset = top)
            val start = top * width
            for (i in 0 until region.size) tile[i] = base[start + i].toInt() and 255
            sampler.apply(region, tile, checkActive)
            for (i in 0 until region.size) base[start + i] = tile[i].toByte()
        }
        return base
    }
}
