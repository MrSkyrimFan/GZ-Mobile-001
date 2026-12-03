package com.greenezone.gzphotoeditor.editor

import android.graphics.Bitmap

/** Keep sparse colors exactly. For photographs, choose a local palette from the frame's
 * actual RGB distribution using weighted median cut, including the within-bin means. */
internal class GifPalette(private val width: Int, private val cancel: (() -> Unit)?,
                          private val reserveTransparency: Boolean,
                          private val options: GifEncodingPalette = GifEncodingPalette.DEFAULT) {
    val colors = IntArray(256)
    var transparent = reserveTransparency
        private set
    // Each lane stays below 2^32: the encoder allows at most 16,777,216 pixels,
    // and a channel's within-bin residual is at most 7 per pixel.
    private val countAndRed = LongArray(32768)
    private val greenAndBlue = LongArray(countAndRed.size)
    private val mapping = ByteArray(countAndRed.size)
    private val keys = IntArray(1024) { -1 }
    private val indices = IntArray(keys.size)
    private val frequencies = IntArray(256)
    private val stripeRows = (32768 / width).coerceIn(1, 32)
    private val stripe = IntArray(stripeRows * width)
    private val populated = IntArray(countAndRed.size)
    private val partition = IntArray(countAndRed.size)
    private val bands = IntArray(32)

    init { GifFixedColors.populate(options.style, colors) }

    private fun bin(c: Int) = (c ushr 9 and 31744) or (c ushr 6 and 992) or (c ushr 3 and 31)
    private fun slot(c: Int): Int {
        var i = (c * -1640531527) ushr 22
        while (keys[i] != c && keys[i] >= 0) i = (i + 1) and 1023
        return i
    }

    private inline fun eachPixel(bitmap: Bitmap?, argb: IntArray?, height: Int, visit: (Int, Int) -> Unit) {
        var y = 0
        while (y < height) {
            cancel?.invoke()
            val rows = minOf(stripeRows, height - y)
            val start = y * width
            if (bitmap != null) {
                bitmap.getPixels(stripe, 0, width, 0, y, width, rows)
                for (i in 0 until rows * width) visit(start + i, stripe[i])
            } else {
                val source = requireNotNull(argb)
                for (position in start until start + rows * width) visit(position, source[position])
            }
            y += rows
        }
    }

    // Reader-owned video often has long runs of the same color. Keep runs inside the
    // original cancellation stripes and preserve the first occurrence of every color.
    private inline fun eachColorRun(
        bitmap: Bitmap?, argb: IntArray?, height: Int, visit: (Int, Int, Int) -> Unit
    ) {
        if (argb == null) {
            eachPixel(bitmap, null, height) { position, pixel -> visit(position, position + 1, pixel) }
            return
        }
        var position = 0
        while (position < argb.size) {
            cancel?.invoke()
            val stripeEnd = minOf(position + stripe.size, argb.size)
            var start = position
            var pixel = argb[position++]
            while (position < stripeEnd) {
                val next = argb[position]
                if (next != pixel) {
                    visit(start, position, pixel)
                    start = position
                    pixel = next
                }
                position++
            }
            visit(start, stripeEnd, pixel)
        }
    }

    private fun writeRun(pixels: ByteArray, start: Int, end: Int, index: Byte) {
        if (end == start + 1) pixels[start] = index
        else pixels.fill(index, start, end)
    }

    private fun count(bin: Int): Int = (countAndRed[bin] ushr 32).toInt()

    private fun addColor(color: Int, frequency: Int) {
        val b = bin(color)
        val red = ((color ushr 16) and 7) * frequency
        val green = ((color ushr 8) and 7) * frequency
        val blue = (color and 7) * frequency
        countAndRed[b] += ((frequency.toLong() shl 32) or red.toLong())
        greenAndBlue[b] += ((green.toLong() shl 32) or blue.toLong())
    }

    fun index(bitmap: Bitmap, pixels: ByteArray) {
        require(bitmap.width == width)
        index(bitmap, null, bitmap.height, pixels)
    }

    fun index(argb: GifFramePixels.BorrowedArgb, pixels: ByteArray) {
        require(argb.width == width)
        index(null, argb.pixels, argb.height, pixels)
    }

    private fun index(bitmap: Bitmap?, argb: IntArray?, height: Int, pixels: ByteArray) {
        transparent = reserveTransparency
        if (options.style != GifPaletteStyle.ADAPTIVE) {
            eachPixel(bitmap, argb, height) { position, pixel ->
                if (pixel ushr 24 < 128) {
                    transparent = true
                    pixels[position] = 0
                } else {
                    pixels[position] = GifFixedColors.index(pixel, position, width, options).toByte()
                }
            }
            return
        }
        keys.fill(-1)
        var exactCount = 0
        var dense = false
        fun startHistogram() {
            countAndRed.fill(0L)
            greenAndBlue.fill(0L)
            for (i in 0 until exactCount) addColor(colors[(i + 1) and 255], frequencies[i])
            dense = true
        }
        eachColorRun(bitmap, argb, height) { start, end, pixel ->
            val length = end - start
            if (pixel ushr 24 < 128) {
                transparent = true
                writeRun(pixels, start, end, 0)
                if (!dense && exactCount == 256) startHistogram()
            } else {
                val color = pixel and 0xffffff
                if (!dense) {
                    val s = slot(color)
                    if (keys[s] < 0 && exactCount == (if (transparent) 255 else 256)) {
                        startHistogram()
                    } else {
                        if (keys[s] < 0) {
                            keys[s] = color
                            indices[s] = exactCount
                            frequencies[exactCount] = 0
                            // Reserve index zero until all pixels have been checked for alpha.
                            // With 256 opaque colors the last color can use index zero.
                            colors[(exactCount + 1) and 255] = color
                            exactCount++
                        }
                        val ordinal = indices[s]
                        frequencies[ordinal] += length
                        writeRun(pixels, start, end, (ordinal + 1).toByte())
                    }
                }
                if (dense) addColor(color, length)
            }
        }
        if (!dense) return
        build(if (transparent) 1 else 0)
        eachColorRun(bitmap, argb, height) { start, end, pixel ->
            writeRun(pixels, start, end, if (pixel ushr 24 < 128) 0 else mapping[bin(pixel)])
        }
    }

    private data class Box(val start: Int, val end: Int, val axis: Int, val score: Long)
    private fun box(start: Int, end: Int): Box {
        var r0 = 31; var r1 = 0
        var g0 = 31; var g1 = 0
        var b0 = 31; var b1 = 0
        var weight = 0
        for (i in start until end) {
            val b = populated[i]
            val r = b ushr 10; val g = b ushr 5 and 31; val z = b and 31
            r0 = minOf(r0,r); r1 = maxOf(r1,r)
            g0 = minOf(g0,g); g1 = maxOf(g1,g)
            b0 = minOf(b0,z); b1 = maxOf(b1,z)
            weight += count(b)
        }
        val range = maxOf(r1 - r0, g1 - g0, b1 - b0)
        val axis = when (range) { g1 - g0 -> 5; r1 - r0 -> 10; else -> 0 }
        return Box(start, end, axis, weight.toLong() * range * range)
    }

    private fun build(first: Int) {
        val boxes = java.util.PriorityQueue<Box>(compareByDescending { it.score })
        var populatedCount = 0
        for (i in countAndRed.indices) if (count(i) != 0) populated[populatedCount++] = i
        boxes.add(box(0, populatedCount))
        while (boxes.size < 256 - first && boxes.peek()!!.score > 0) {
            cancel?.invoke()
            val parent = boxes.remove()
            bands.fill(0)
            for (i in parent.start until parent.end) {
                val bin = populated[i]
                bands[bin ushr parent.axis and 31] += count(bin)
            }
            val half = (bands.sum() + 1) / 2
            val last = bands.indexOfLast { it > 0 }
            var boundary = bands.indexOfFirst { it > 0 }
            var total = bands[boundary]
            while (total < half && boundary < last - 1) total += bands[++boundary]
            var left = parent.start
            var other = 0
            for (i in parent.start until parent.end) {
                val b = populated[i]
                if ((b ushr parent.axis and 31) <= boundary) populated[left++] = b
                else partition[other++] = b
            }
            val split = left
            partition.copyInto(populated, split, 0, other)
            boxes.add(box(parent.start, split))
            boxes.add(box(split, parent.end))
        }
        var index = first
        for (box in boxes) {
            var weight = 0; var rs = 0L; var gs = 0L; var bs = 0L
            for (i in box.start until box.end) {
                val b = populated[i]
                val countAndRedTotal = countAndRed[b]
                val greenAndBlueTotal = greenAndBlue[b]
                val count = countAndRedTotal ushr 32
                weight += count.toInt()
                rs += (b ushr 10) * 8 * count + countAndRedTotal.toInt()
                gs += (b ushr 5 and 31) * 8 * count + (greenAndBlueTotal ushr 32)
                bs += (b and 31) * 8 * count + greenAndBlueTotal.toInt()
                mapping[b] = index.toByte()
            }
            fun average(sum: Long) = ((sum + weight / 2) / weight).toInt()
            colors[index++] = (average(rs) shl 16) or (average(gs) shl 8) or average(bs)
        }
    }
}
