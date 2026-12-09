package com.greenezone.gzphotoeditor.editor

import java.io.DataInputStream
import java.io.InputStream

/** The editor uses the source timeline. Android's Movie decoder gets a private,
 * uniformly timed view of the same compressed frames so a timestamp identifies an
 * exact frame regardless of how a given device interprets tiny or missing delays. */
internal object GifSourceMetadata {
    private const val DECODE_HOLD_MS = 100
    fun decoderTime(index: Int) = index * DECODE_HOLD_MS + DECODE_HOLD_MS / 2

    /** Count LZW expansion lengths without allocating or traversing decoded pixels. */
    private class ImageCodes {
        private val lengths = IntArray(4096)
        private var clear = 0
        private var next = 0
        private var initialWidth = 0
        private var width = 0
        private var bits = 0
        private var used = 0
        private var previousLength = 0
        private var pixels = 0
        private var expectedPixels = 0
        private var colors = 0
        private var ended = false

        fun begin(minimum: Int, count: Int, paletteSize: Int) {
            clear = 1 shl minimum
            initialWidth = minimum + 1
            resetTable()
            bits = 0
            used = 0
            pixels = 0
            expectedPixels = count
            colors = paletteSize
            ended = false
        }

        private fun resetTable() {
            next = clear + 2
            width = initialWidth
            previousLength = 0
            // Entries beyond next are inaccessible, so Clear needs no array fill.
        }

        private fun requireData(valid: Boolean) {
            require(valid) { "A GIF frame has invalid compressed image data." }
        }

        fun accept(data: ByteArray, offset: Int, count: Int) {
            for (index in offset until offset + count) {
                if (ended) return // The remaining packed bits/bytes belong to padding.
                bits = bits or ((data[index].toInt() and 255) shl used)
                used += 8
                while (used >= width) {
                    val code = bits and ((1 shl width) - 1)
                    bits = bits ushr width
                    used -= width
                    when (code) {
                        clear -> resetTable()
                        clear + 1 -> {
                            requireData(pixels == expectedPixels)
                            ended = true
                            return
                        }
                        else -> {
                            val length = when {
                                code < clear -> {
                                    // Without a color table the GIF specification permits an
                                    // external/default palette. Do not invent a refusal for it.
                                    requireData(colors == 0 || code < colors)
                                    1
                                }
                                code < next -> lengths[code]
                                code == next && next < lengths.size && previousLength > 0 -> previousLength + 1
                                else -> { requireData(false); 0 }
                            }
                            requireData(length > 0 && length <= expectedPixels - pixels)
                            pixels += length
                            if (previousLength > 0 && next < lengths.size) {
                                lengths[next++] = previousLength + 1
                                // A decoder inserts each entry one code after the encoder.
                                if (next == (1 shl width) && width < 12) width++
                            }
                            // A full table stays frozen until an actual Clear code.
                            previousLength = length
                        }
                    }
                }
            }
        }

        fun finish() = requireData(ended && pixels == expectedPixels)
    }

    private class Blocks(input: InputStream, private val inspect: Boolean, private val checkActive: () -> Unit) {
        private val stream = DataInputStream(input)
        private val imageCodes = ImageCodes()
        val chunk = ByteArray(1024)
        val times = mutableListOf<Long>()
        var width = 0
        var height = 0
        var pixelAspect = 0
        var duration = 0L
        var repeat = -1
        private var frames = 0
        private var holdMs = DECODE_HOLD_MS
        private var hasControl = false

        private fun unsigned(n: Int) = chunk[n].toInt() and 255
        private fun word(n: Int) = unsigned(n) or (unsigned(n + 1) shl 8)
        private suspend fun SequenceScope<Int>.colorTable(flags: Int) {
            if (flags and 128 != 0) {
                val bytes = 3 * (2 shl (flags and 7))
                stream.readFully(chunk, 0, bytes)
                yield(bytes)
            }
        }
        private suspend fun SequenceScope<Int>.subBlocks(loop: Boolean = false, imageData: Boolean = false) {
            var length = stream.readUnsignedByte()
            require(!imageData || length > 0) { "A GIF frame has no image data." }
            while (length > 0) {
                checkActive()
                chunk[0] = length.toByte()
                stream.readFully(chunk, 1, length)
                if (loop && length == 3 && unsigned(1) == 1) repeat = word(2)
                if (imageData) imageCodes.accept(chunk, 1, length)
                yield(length + 1)
                length = stream.readUnsignedByte()
            }
            if (imageData) imageCodes.finish()
            chunk[0] = 0
            yield(1)
        }

        val parts = sequence {
            checkActive()
            stream.readFully(chunk, 0, 13)
            require(String(chunk, 0, 6, Charsets.US_ASCII) in setOf("GIF87a", "GIF89a"))
            width = word(6); height = word(8)
            require(width > 0 && height > 0 && width.toLong() * height <= 16_777_216L) {
                "This GIF exceeds the decoder's 16-megapixel canvas"
            }
            val flags = unsigned(10)
            val globalColors = if (flags and 128 != 0) 2 shl (flags and 7) else 0
            pixelAspect = unsigned(12)
            // The private decoder sees coded pixels. The editor applies the display geometry once.
            if (!inspect) chunk[12] = 0
            yield(13)
            colorTable(flags)
            while (true) {
                checkActive()
                when (stream.readUnsignedByte()) {
                    0x21 -> {
                        val label = stream.readUnsignedByte()
                        val n = stream.readUnsignedByte()
                        chunk[0] = 0x21; chunk[1] = label.toByte(); chunk[2] = n.toByte()
                        stream.readFully(chunk, 3, n)
                        val loop = label == 0xff && n == 11 &&
                            String(chunk, 3, n, Charsets.US_ASCII) in setOf("NETSCAPE2.0", "ANIMEXTS1.0")
                        when (label) {
                            0xf9 -> {
                                require(n == 4) { "Invalid GIF frame controls" }
                                val ticks = word(4)
                                holdMs = if (ticks < 2) DECODE_HOLD_MS else ticks * 10
                                hasControl = true
                                chunk[4] = (DECODE_HOLD_MS / 10).toByte()
                                chunk[5] = 0
                            }
                            // A plain-text block consumes the previous graphics controls.
                            0x01 -> { hasControl = false; holdMs = DECODE_HOLD_MS }
                        }
                        yield(n + 3)
                        if (label == 0xf9) {
                            require(stream.readUnsignedByte() == 0) { "Invalid GIF graphics-control terminator" }
                            chunk[0] = 0
                            yield(1)
                        } else if (n != 0) subBlocks(loop)
                    }
                    0x2c -> {
                        if (!hasControl) {
                            byteArrayOf(0x21, 0xf9.toByte(), 4, 0, (DECODE_HOLD_MS / 10).toByte(),
                                0, 0, 0).copyInto(chunk)
                            yield(8)
                        }
                        chunk[0] = 0x2c
                        stream.readFully(chunk, 1, 9)
                        val left = word(1)
                        val top = word(3)
                        val frameWidth = word(5)
                        val frameHeight = word(7)
                        require(frameWidth > 0 && frameHeight > 0 &&
                            left + frameWidth <= width && top + frameHeight <= height) {
                            "A GIF frame extends outside its logical canvas"
                        }
                        val local = unsigned(9)
                        yield(10)
                        colorTable(local)
                        stream.readFully(chunk, 0, 1)
                        val minimum = unsigned(0)
                        require(minimum in 2..8) { "A GIF frame has an invalid compression header." }
                        val colors = if (local and 128 != 0) 2 shl (local and 7) else globalColors
                        imageCodes.begin(minimum, frameWidth * frameHeight, colors)
                        yield(1)
                        subBlocks(imageData = true)
                        if (inspect) times.add(duration)
                        duration += holdMs
                        frames++
                        require(frames <= GifVideoMath.MAX_OUTPUT_FRAMES &&
                            duration <= GifVideoMath.MAX_CLIP_MS) { "GIF duration exceeds supported range" }
                        holdMs = DECODE_HOLD_MS
                        hasControl = false
                    }
                    0x3b -> {
                        require(frames > 0) { "The GIF has no image frames" }
                        chunk[0] = 0x3b
                        yield(1)
                        break
                    }
                    else -> error("Invalid GIF image block")
                }
            }
        }
    }

    fun read(input: InputStream, uri: String, checkActive: () -> Unit = {}): GifVideoClip {
        val blocks = Blocks(input, inspect = true, checkActive = checkActive)
        for (part in blocks.parts) { /* Validate compressed frames without allocating pixel buffers. */ }
        val aspect = blocks.pixelAspect.takeIf { it != 0 }?.let { (it + 15).toDouble() to 64.0 }
        val display = GifVideoMath.resolveDisplaySize(blocks.width, blocks.height, aspect, sideways = false)
            .takeUnless { it == (blocks.width to blocks.height) }
        return GifVideoClip(uri, blocks.duration, width = blocks.width, height = blocks.height,
            sourceTimesMs = blocks.times, isGif = true, loopCount = blocks.repeat,
            displayWidth = display?.first, displayHeight = display?.second)
    }

    /** Streams provider bytes with a reusable block buffer and bounded code-length table. */
    fun indexedStream(input: InputStream, checkActive: () -> Unit = {}): InputStream = object : InputStream() {
        private val blocks = Blocks(input, inspect = false, checkActive = checkActive)
        private val parts = blocks.parts.iterator()
        private var position = 0
        private var length = 0
        private fun availableBlock(): Boolean {
            if (position < length) return true
            if (!parts.hasNext()) return false
            length = parts.next()
            position = 0
            return true
        }
        override fun read(): Int = if (availableBlock()) blocks.chunk[position++].toInt() and 255 else -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            var count = 0
            while (count < len && availableBlock()) {
                val n = minOf(len - count, length - position)
                blocks.chunk.copyInto(b, off + count, position, position + n)
                position += n
                count += n
            }
            return if (count == 0 && len > 0) -1 else count
        }
    }
}
