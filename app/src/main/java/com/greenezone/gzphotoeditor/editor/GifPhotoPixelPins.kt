package com.greenezone.gzphotoeditor.editor

import android.graphics.Bitmap
import android.graphics.ColorSpace
import java.io.IOException
import java.security.MessageDigest

/**
 * Per-export consistency for decoded photos that the encoder will load more than once.
 * Call from the serial photo loader before captions or edits. The caller retains bitmap
 * ownership, including recycling it when this check throws; this class never retains it.
 * A high-bit sRGB bitmap is temporarily tagged for precise reads, then restored in finally.
 */
internal class GifPhotoPixelPins(document: GifDocument) {
    // Shared adaptive export already byte-pins every read, including palette sampling.
    // Ordinary export must also compare mixed verified/unverified visits to one locator.
    private val recurring: Set<String> = if (document.encodingPalette.sharedAdaptive) emptySet() else {
        val visits = document.photoPlayback()?.map { it.frame.uri } ?: document.frames
        visits.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
    }
    // The validated document contains at most GifMath.MAX_FRAMES (20) source locators.
    private val pins = mutableMapOf<String, Fingerprint>()
    private var scratch: Scratch? = null

    fun check(locator: String, bitmap: Bitmap, checkActive: () -> Unit) {
        checkActive()
        if (locator !in recurring) return
        val width = bitmap.width
        val height = bitmap.height
        val previous = pins[locator]
        if (previous != null && (previous.width != width || previous.height != height)) changed()

        val work = scratch ?: Scratch().also { scratch = it }
        val digest = MessageDigest.getInstance("SHA-256")
        // ImagePipeline requests software sRGB, but decoding can retain more than 8 bits.
        // Keep the ordinary path cheap without referencing configs added after API 29.
        val highPrecision = when (bitmap.config) {
            Bitmap.Config.ARGB_8888, Bitmap.Config.RGB_565, Bitmap.Config.ALPHA_8 -> false
            else -> true
        }
        // Bitmap.getColor uses an 8-bit shortcut for sRGB, even with 10-bit storage.
        // Retagging changes no pixels. A same-range tag selects its native F16 read;
        // the read's source/destination color space match, so no color transform occurs.
        val restoreColorSpace = bitmap.colorSpace?.takeIf {
            highPrecision && it == ColorSpace.get(ColorSpace.Named.SRGB)
        }
        try {
            if (restoreColorSpace != null) {
                bitmap.setColorSpace(ColorSpace.get(ColorSpace.Named.LINEAR_SRGB))
            }
            for (y in 0 until height) {
                var x = 0
                while (x < width) {
                    checkActive()
                    val count = minOf(CHUNK_PIXELS, width - x)
                    if (highPrecision) {
                        for (i in 0 until count) {
                            val color = bitmap.getColor(x + i, y)
                            work.component(i * BYTES_PER_PIXEL, color.red())
                            work.component(i * BYTES_PER_PIXEL + 4, color.green())
                            work.component(i * BYTES_PER_PIXEL + 8, color.blue())
                            work.component(i * BYTES_PER_PIXEL + 12, color.alpha())
                        }
                    } else {
                        bitmap.getPixels(work.pixels, 0, count, x, y, count, 1)
                        for (i in 0 until count) {
                            val pixel = work.pixels[i]
                            // Use the same component representation as the F16 path so an
                            // equivalent decoded color does not depend on bitmap storage.
                            work.component(i * BYTES_PER_PIXEL, ((pixel ushr 16) and 255) / 255f)
                            work.component(i * BYTES_PER_PIXEL + 4, ((pixel ushr 8) and 255) / 255f)
                            work.component(i * BYTES_PER_PIXEL + 8, (pixel and 255) / 255f)
                            work.component(i * BYTES_PER_PIXEL + 12, (pixel ushr 24) / 255f)
                        }
                    }
                    digest.update(work.bytes, 0, count * BYTES_PER_PIXEL)
                    x += count
                }
            }
        } finally {
            if (restoreColorSpace != null) bitmap.setColorSpace(restoreColorSpace)
        }
        val hash = digest.digest()
        checkActive()
        if (previous == null) {
            pins[locator] = Fingerprint(width, height, hash)
        } else if (!MessageDigest.isEqual(previous.sha256, hash)) {
            changed()
        }
    }

    private class Fingerprint(val width: Int, val height: Int, val sha256: ByteArray)

    private class Scratch {
        val pixels = IntArray(CHUNK_PIXELS)
        val bytes = ByteArray(CHUNK_PIXELS * BYTES_PER_PIXEL)

        fun component(offset: Int, value: Float) {
            val bits = (if (value == 0f) 0f else value).toBits()
            bytes[offset] = (bits ushr 24).toByte()
            bytes[offset + 1] = (bits ushr 16).toByte()
            bytes[offset + 2] = (bits ushr 8).toByte()
            bytes[offset + 3] = bits.toByte()
        }
    }

    private fun changed(): Nothing = throw IOException(
        "A photo changed while preparing this GIF. Try again after the source finishes changing."
    )

    private companion object {
        const val CHUNK_PIXELS = 1_024
        const val BYTES_PER_PIXEL = 16
    }
}
