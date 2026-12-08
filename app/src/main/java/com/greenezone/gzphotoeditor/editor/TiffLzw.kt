package com.greenezone.gzphotoeditor.editor

/** TIFF 6.0 high-bit-first LZW. Each strip or tile starts with a fresh dictionary. */
internal class TiffLzw {
    private val prefix = IntArray(DICTIONARY_SIZE)
    private val suffix = ByteArray(DICTIONARY_SIZE)
    private val reversed = ByteArray(DICTIONARY_SIZE)

    fun decode(
        source: ByteArray, inputOffset: Int, inputLength: Int,
        output: ByteArray, outputOffset: Int, expectedLength: Int, checkActive: () -> Unit
    ) {
        val input = Codes(source, inputOffset, inputOffset + inputLength)
        val outputEnd = outputOffset + expectedLength
        var written = outputOffset
        var width = INITIAL_WIDTH
        var next = FIRST_ENTRY
        var previous = -1
        var readCount = 0

        if (input.read(width) != CLEAR) malformed("A TIFF LZW block must start with ClearCode.")
        while (true) {
            if ((readCount++ and 255) == 0) checkActive()
            val code = input.read(width)
            when (code) {
                END -> {
                    if (written != outputEnd || !input.atEnd) {
                        malformed("TIFF LZW block did not match its declared sample count or byte range.")
                    }
                    return
                }
                CLEAR -> {
                    width = INITIAL_WIDTH
                    next = FIRST_ENTRY
                    previous = -1
                    continue
                }
            }

            if (code > next || code >= DICTIONARY_SIZE || (previous < 0 && code > 255)) {
                malformed("Invalid TIFF LZW dictionary code.")
            }
            val addsFirstByte = code == next
            var entry = if (addsFirstByte) previous else code
            var length = 0
            while (entry >= FIRST_ENTRY) {
                reversed[length++] = suffix[entry]
                entry = prefix[entry]
            }
            val first = entry.toByte()
            val needed = length + if (addsFirstByte) 2 else 1
            if (needed > outputEnd - written) malformed("TIFF LZW block expands past its sample count.")
            output[written++] = first
            while (length > 0) output[written++] = reversed[--length]
            if (addsFirstByte) output[written++] = first

            if (previous >= 0 && next < DICTIONARY_SIZE) {
                prefix[next] = previous
                suffix[next++] = first
                // The reader changes width after installing entries 510, 1022 and 2046.
                if (width < MAX_WIDTH && next == (1 shl width) - 1) width++
            }
            previous = code
        }
    }

    private class Codes(private val source: ByteArray, private var position: Int, private val end: Int) {
        private var cached = 0
        private var bits = 0
        val atEnd: Boolean get() = position == end

        fun read(width: Int): Int {
            while (bits < width) {
                if (position == end) malformed("Truncated TIFF LZW code stream.")
                cached = (cached shl 8) or (source[position++].toInt() and 255)
                bits += 8
            }
            bits -= width
            val code = cached ushr bits
            cached = cached and ((1 shl bits) - 1)
            return code
        }
    }

    private companion object {
        const val INITIAL_WIDTH = 9
        const val MAX_WIDTH = 12
        const val CLEAR = 256
        const val END = 257
        const val FIRST_ENTRY = 258
        const val DICTIONARY_SIZE = 1 shl MAX_WIDTH

        fun malformed(message: String): Nothing = throw PrecisionTiff16Reader.Malformed(message)
    }
}
