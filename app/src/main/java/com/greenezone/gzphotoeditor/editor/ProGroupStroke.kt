package com.greenezone.gzphotoeditor.editor

import android.graphics.Bitmap
import kotlin.math.roundToInt

enum class ProGroupStrokeColor(val label: String, internal val rgb: Int) {
    BLACK("Black", 0x000000), WHITE("White", 0xffffff),
    GOLD("Gold", 0xf8cb60), CYAN("Cyan", 0x78e1ee)
}

/** A square outer stroke measured in native artboard pixels, behind the current group output. */
internal object ProGroupStroke {
    val widths = 1..16
    const val DEFAULT_WIDTH = 4

    fun amount(width: Int): Float = (width - widths.first).toFloat() / (widths.last - widths.first)

    fun width(amount: Float): Int = widths.first + (amount * (widths.last - widths.first)).roundToInt()

    fun scratchBytes(width: Int, height: Int): Long =
        width.toLong() * height + 4L * width + 8L * maxOf(width, height) + 256L

    fun render(
        bitmap: Bitmap, nativeSize: ProPixelSize, width: Int, strength: Int,
        color: ProGroupStrokeColor, range: ProEffectBrightnessRange?, checkActive: () -> Unit
    ) {
        val w = bitmap.width
        val h = bitmap.height
        val rx = (width.toDouble() * w / nativeSize.width).roundToInt()
        val ry = (width.toDouble() * h / nativeSize.height).roundToInt()
        if (rx == 0 && ry == 0) return

        val alpha = ByteArray(w * h)
        val row = IntArray(w)
        val indices = IntArray(maxOf(w, h))
        val values = IntArray(indices.size)
        for (y in 0 until h) {
            checkActive()
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            dilate(w, rx, indices, values, { i ->
                // Scope the incoming alpha before it spreads into transparent pixels.
                val pixel = row[i]
                val sourceAlpha = pixel ushr 24
                if (range == null || sourceAlpha == 0) sourceAlpha
                else (sourceAlpha * range.coverage(pixel) + 127) / 255
            }) { i, value ->
                alpha[y * w + i] = value.toByte()
            }
        }
        if (ry > 0) for (x in 0 until w) {
            checkActive()
            dilate(h, ry, indices, values, { i -> alpha[i * w + x].toInt() and 255 }) { i, value ->
                alpha[i * w + x] = value.toByte()
            }
        }
        for (y in 0 until h) {
            checkActive()
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val stroke = ((alpha[y * w + x].toInt() and 255) * strength + 127) / 255
                row[x] = strokeBehind(row[x], stroke, color.rgb)
            }
            bitmap.setPixels(row, 0, w, 0, y, w, 1)
        }
        checkActive()
    }

    // The deque keeps values as well as indices, so writing a column cannot change its remaining inputs.
    private inline fun dilate(
        length: Int, radius: Int, indices: IntArray, values: IntArray,
        read: (Int) -> Int, write: (Int, Int) -> Unit
    ) {
        var first = 0
        var end = 0
        var next = 0
        for (position in 0 until length) {
            while (next < length && next <= position + radius) {
                val value = read(next)
                while (first < end && values[end - 1] <= value) end--
                indices[end] = next++
                values[end++] = value
            }
            while (first < end && indices[first] < position - radius) first++
            write(position, values[first])
        }
    }

    private fun strokeBehind(pixel: Int, strokeAlpha: Int, rgb: Int): Int {
        val alpha = pixel ushr 24
        val outside = (strokeAlpha * (255 - alpha) + 127) / 255
        if (outside == 0) return pixel
        val combined = alpha + outside
        fun channel(shift: Int): Int =
            (((pixel ushr shift and 255) * alpha + (rgb ushr shift and 255) * outside +
                combined / 2) / combined) shl shift
        return (combined shl 24) or channel(16) or channel(8) or channel(0)
    }
}
