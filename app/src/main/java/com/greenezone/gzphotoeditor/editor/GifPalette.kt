package com.greenezone.gzphotoeditor.editor

import android.graphics.Bitmap

/** Preserve sampled sparse colors exactly. Dense adaptive palettes use weighted median cut
 * over the RGB distribution, including the within-bin means. */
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
    private val diffusion = if (options.diffusionDither) GifDiffusion(width) else null
    private var sharedExactCount = 0
    private var sharedDense = false
    private var sharedEntries = 0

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
            diffusion?.reset()
            eachPixel(bitmap, argb, height) { position, pixel ->
                val opaque = pixel ushr 24 >= 128
                if (!opaque) transparent = true
                val index = diffusion?.indexStable(pixel, position % width, opaque)
                    ?: if (opaque) GifFixedColors.index(pixel, position, width, options) else 0
                pixels[position] = index.toByte()
            }
            return
        }
        if (options.sharedAdaptive) {
            check(sharedEntries > 0)
            diffusion?.reset()
            eachPixel(bitmap, argb, height) { position, pixel ->
                val opaque = pixel ushr 24 >= 128
                if (!opaque) transparent = true
                pixels[position] = when {
                    diffusion != null -> ditherShared(pixel, position % width, opaque, diffusion)
                    opaque -> sharedIndex(pixel and 0xffffff)
                    else -> 0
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
        eachPixel(bitmap, argb, height) { position, pixel ->
            if (pixel ushr 24 < 128) {
                transparent = true
                pixels[position] = 0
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
                        frequencies[ordinal]++
                        pixels[position] = (ordinal + 1).toByte()
                    }
                }
                if (dense) addColor(color, 1)
            }
        }
        if (!dense) return
        build(if (transparent) 1 else 0)
        eachPixel(bitmap, argb, height) { position, pixel ->
            pixels[position] = if (pixel ushr 24 < 128) 0 else mapping[bin(pixel)]
        }
    }

    private fun ditherShared(pixel: Int, x: Int, opaque: Boolean, errors: GifDiffusion): Byte {
        if (!opaque) {
            errors.advance(x)
            return 0
        }
        val offset = (x + 1) * 3
        val red = errors.sample(offset, pixel ushr 16 and 255)
        val green = errors.sample(offset + 1, pixel ushr 8 and 255)
        val blue = errors.sample(offset + 2, pixel and 255)
        val corrected = ((red + 8) / 16 shl 16) or ((green + 8) / 16 shl 8) or ((blue + 8) / 16)
        val index = sharedIndex(corrected)
        val chosen = colors[index.toInt() and 255]
        errors.spread(offset, red - (chosen ushr 16) * 16)
        errors.spread(offset + 1, green - (chosen ushr 8 and 255) * 16)
        errors.spread(offset + 2, blue - (chosen and 255) * 16)
        errors.advance(x)
        return index
    }

    fun sample(bitmap: Bitmap) {
        require(bitmap.width == width)
        sample(bitmap, null, bitmap.height)
    }

    fun sample(argb: GifFramePixels.BorrowedArgb) {
        require(argb.width == width)
        sample(null, argb.pixels, argb.height)
    }

    private fun sample(bitmap: Bitmap?, argb: IntArray?, height: Int) {
        check(options.sharedAdaptive && sharedEntries == 0)
        val columns = minOf(width, 256)
        val rows = minOf(height, 256)
        for (row in 0 until rows) {
            cancel?.invoke()
            val top = row * height / rows
            val bottom = (row + 1) * height / rows
            val y = top + row * 73 % (bottom - top)
            bitmap?.getPixels(stripe, 0, width, 0, y, width, 1)
            for (column in 0 until columns) {
                val left = column * width / columns
                val right = (column + 1) * width / columns
                // Stagger sample locations so a repeated spatial pattern does not select one phase.
                val x = left + (column * 37 + row * 53) % (right - left)
                val pixel = if (argb == null) stripe[x] else argb[y * width + x]
                if (pixel ushr 24 >= 128) collectShared(pixel and 0xffffff)
            }
        }
    }

    private fun collectShared(color: Int) {
        if (!sharedDense) {
            val s = slot(color)
            if (keys[s] >= 0) {
                frequencies[indices[s]]++
                return
            }
            if (sharedExactCount < 255) {
                keys[s] = color
                indices[s] = sharedExactCount
                frequencies[sharedExactCount++] = 1
                colors[sharedExactCount] = color
                return
            }
            for (i in 0 until sharedExactCount) addColor(colors[i + 1], frequencies[i])
            sharedDense = true
        }
        addColor(color, 1)
    }

    fun finishShared() {
        check(options.sharedAdaptive && sharedEntries == 0)
        // Reserve zero even if the sampled frames are opaque. A later frame may have alpha.
        sharedEntries = when {
            sharedDense -> build(1)
            sharedExactCount != 0 -> sharedExactCount + 1
            else -> {
                // A skipped visit can contain color even when every sampled pixel is transparent.
                GifFixedColors.populate(GifPaletteStyle.STABLE_RGB, colors)
                216 + 1
            }
        }
    }

    private fun sharedIndex(color: Int): Byte {
        if (!sharedDense) {
            val s = slot(color)
            if (keys[s] >= 0) return (indices[s] + 1).toByte()
        }
        val b = bin(color)
        val cached = mapping[b]
        if (cached != 0.toByte()) return cached
        // Cache by bin center so unseen colors have a stable mapping independent of frame order.
        val red = (b ushr 10) * 8 + 4
        val green = (b ushr 5 and 31) * 8 + 4
        val blue = (b and 31) * 8 + 4
        var best = 1
        var distance = Int.MAX_VALUE
        for (index in 1 until sharedEntries) {
            val entry = colors[index]
            val dr = red - (entry ushr 16)
            val dg = green - (entry ushr 8 and 255)
            val db = blue - (entry and 255)
            val squared = dr * dr + dg * dg + db * db
            if (squared < distance) {
                distance = squared
                best = index
            }
        }
        return best.toByte().also { mapping[b] = it }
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

    private fun build(first: Int): Int {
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
        return index
    }
}

/** Floyd–Steinberg errors in sixteenths of an RGB sample. Transparent pixels absorb error. */
private class GifDiffusion(private val width: Int) {
    private var current = IntArray((width + 2) * 3)
    private var next = IntArray(current.size)

    fun reset() {
        current.fill(0)
        next.fill(0)
    }

    fun sample(offset: Int, color: Int): Int = (color * 16 + current[offset]).coerceIn(0, 255 * 16)

    fun spread(offset: Int, error: Int) {
        current[offset + 3] += error * 7 / 16
        next[offset - 3] += error * 3 / 16
        next[offset] += error * 5 / 16
        next[offset + 3] += error / 16
    }

    fun advance(x: Int) {
        if (x == width - 1) {
            val spent = current
            current = next
            next = spent
            next.fill(0)
        }
    }

    fun indexStable(pixel: Int, x: Int, opaque: Boolean): Int {
        var cubeIndex = 0
        if (opaque) {
            for (channel in 0..2) {
                val offset = (x + 1) * 3 + channel
                val value = (pixel ushr (16 - channel * 8)) and 255
                val corrected = sample(offset, value)
                val level = (corrected + STEP / 2) / STEP
                spread(offset, corrected - level * STEP)
                cubeIndex = cubeIndex * 6 + level
            }
        }
        advance(x)
        return if (opaque) cubeIndex + 1 else 0
    }

    private companion object {
        const val STEP = 51 * 16
    }
}
