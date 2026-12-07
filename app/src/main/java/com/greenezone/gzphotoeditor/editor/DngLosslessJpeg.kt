package com.greenezone.gzphotoeditor.editor

/**
 * Self-contained, unit-sampled SOF3 data using ITU-T T.81 Annex H.
 * The TIFF caller validates the image directory, FillOrder and DNG version before decoding.
 */
internal object DngLosslessJpeg {
    private const val SOS = 0xda
    private const val SOF3 = 0xc3
    private const val DHT = 0xc4
    private const val DRI = 0xdd
    private const val DNL = 0xdc
    private const val EOI = 0xd9
    private const val FIRST_RESTART = 0xd0
    private const val MAX_HEADER_MARKERS = 64
    private const val MAX_SCAN_COMPONENTS = 4
    private const val SAMPLE_MASK = 0xffff
    private const val MAX_REGISTERED_EDGE = 4608
    private const val MAX_REGISTERED_SAMPLES = 4312 * 2876

    data class ScanLayout(
        val width: Int, val height: Int, val components: Int, val precision: Int,
        val predictor: Int?, val pointTransform: Int?
    )

    /**
     * Decodes a borrowed strip or tile slice to unsigned samples in TIFF row-major order.
     * The JPEG frame may reshape or interleave the block when the total sample count is unchanged.
     * The returned buffer is complete only after the padding and exact EOI are checked.
     */
    fun decodeStrip(
        source: ByteArray,
        offset: Int,
        byteCount: Int,
        width: Int,
        rows: Int,
        bitsPerSample: Int,
        expectedLayout: ScanLayout? = null,
        checkActive: () -> Unit = {}
    ): ShortArray {
        validateRange(source, offset, byteCount)
        val supportedGeometry = if (expectedLayout == null) {
            width in 1..DngSensor.MAX_EDGE && rows in 1..DngSensor.MAX_EDGE &&
                width.toLong() * rows <= DngSensor.MAX_PIXELS
        } else {
            width in 1..MAX_REGISTERED_EDGE && rows in 1..MAX_REGISTERED_EDGE &&
                width.toLong() * rows <= MAX_REGISTERED_SAMPLES &&
                width.toLong() == expectedLayout.width.toLong() * expectedLayout.components &&
                rows == expectedLayout.height && bitsPerSample == expectedLayout.precision
        }
        supported(byteCount <= DngSensor.MAX_SOURCE_BYTES && supportedGeometry && bitsPerSample in 8..16,
            "Lossless JPEG exceeds the supported source strip range.")
        return decodeBlock(source, offset, byteCount, width * rows, bitsPerSample, expectedLayout, checkActive)
    }

    /** Registered LinearRaw: the JPEG frame matches each interleaved TIFF block exactly. */
    fun decodeLinearRawBlock(
        source: ByteArray, offset: Int, byteCount: Int, width: Int, rows: Int, checkActive: () -> Unit
    ): ShortArray {
        validateRange(source, offset, byteCount)
        supported(byteCount <= DngSensor.MAX_SOURCE_BYTES &&
            width in 1..DngSensor.MAX_EDGE && rows in 1..DngSensor.MAX_EDGE &&
            width.toLong() * rows <= DngSensor.MAX_PIXELS, "Lossless JPEG exceeds the supported LinearRaw block range.")
        // The scan parser validates the standard predictor and point transform. Camera layouts can pin both.
        val layout = ScanLayout(width, rows, components = 3, precision = 16, predictor = null, pointTransform = null)
        return decodeBlock(source, offset, byteCount, width * rows * layout.components, layout.precision, layout, checkActive)
    }

    private fun validateRange(source: ByteArray, offset: Int, byteCount: Int) {
        valid(offset >= 0 && byteCount >= 4 && byteCount <= source.size && offset <= source.size - byteCount,
            "Invalid lossless JPEG strip range.")
    }

    private fun decodeBlock(
        source: ByteArray, offset: Int, byteCount: Int, count: Int, bitsPerSample: Int,
        expectedLayout: ScanLayout?, checkActive: () -> Unit
    ): ShortArray {
        checkActive()
        val input = StripReader(source, offset, offset + byteCount, checkActive)
        valid(input.byte() == 0xff && input.byte() == 0xd8, "Missing lossless JPEG SOI.")
        val scan = readScan(input, count, bitsPerSample, expectedLayout, checkActive)
        expectedLayout?.let { exact ->
            supported((exact.predictor == null || scan.predictor == exact.predictor) &&
                (exact.pointTransform == null || scan.pointTransform == exact.pointTransform),
                "Lossless JPEG scan does not match the registered sensor layout.")
        }
        return readSamples(input, scan, count, checkActive)
    }

    private data class Frame(val width: Int, val rows: Int, val precision: Int, val components: IntArray)

    private data class Scan(
        val frame: Frame,
        val tables: List<Huffman>,
        val predictor: Int,
        val pointTransform: Int,
        val restartRows: Int
    )

    private fun readScan(input: StripReader, expected: Int, tiffBits: Int,
                         exact: ScanLayout?, checkActive: () -> Unit): Scan {
        var frame: Frame? = null
        var restartInterval: Int? = null
        val tables = arrayOfNulls<Huffman>(4)
        repeat(MAX_HEADER_MARKERS) {
            checkActive()
            when (val marker = input.marker()) {
                SOF3 -> {
                    valid(frame == null, "Duplicate lossless JPEG frame.")
                    frame = readFrame(input, expected, tiffBits, exact)
                }
                DHT -> readHuffmanTables(input, tables)
                DRI -> {
                    val end = input.segmentEnd()
                    valid(restartInterval == null && end - input.position == 2,
                        "Invalid lossless JPEG restart interval.")
                    restartInterval = input.word()
                }
                SOS -> return readScanHeader(input,
                    frame ?: throw DngSensor.Malformed("Missing lossless JPEG frame."),
                    tables, restartInterval ?: 0)
                in 0xe0..0xef, 0xfe -> input.skipSegment()
                EOI -> throw DngSensor.Malformed("Lossless JPEG ended before its scan.")
                else -> throw DngSensor.Unsupported("Unsupported lossless JPEG marker 0x" + marker.toString(16) + ".")
            }
        }
        throw DngSensor.Unsupported("Lossless JPEG exceeds the supported header marker count.")
    }

    private fun readFrame(input: StripReader, expected: Int, tiffBits: Int, exact: ScanLayout?): Frame {
        val end = input.segmentEnd()
        valid(end - input.position >= 6, "Truncated lossless JPEG frame.")
        val precision = input.byte()
        val rows = input.word()
        val width = input.word()
        val components = input.byte()
        valid(components > 0 && end - input.position == components * 3, "Invalid lossless JPEG frame components.")
        supported(components <= MAX_SCAN_COMPONENTS && rows != 0,
            "Lossless JPEG requires fixed height and at most four interleaved components.")
        valid(precision in 2..16, "Invalid lossless JPEG precision.")
        valid(precision <= tiffBits, "Lossless JPEG precision exceeds the TIFF sample depth.")
        if (exact == null) {
            supported(width in 1..DngSensor.MAX_EDGE && rows in 1..DngSensor.MAX_EDGE,
                "Lossless JPEG frame exceeds the supported edge limit.")
        } else {
            supported(width == exact.width && rows == exact.height && components == exact.components &&
                precision == exact.precision, "Lossless JPEG frame does not match the registered sensor layout.")
        }
        valid(width.toLong() * rows * components == expected.toLong(),
            "Lossless JPEG sample count differs from the TIFF block.")
        val ids = IntArray(components) {
            val component = input.byte()
            supported(input.byte() == 0x11, "Lossless JPEG component sampling must be 1 × 1.")
            valid(input.byte() == 0, "A lossless JPEG component must not select a quantization table.")
            component
        }
        valid(ids.toSet().size == components, "Duplicate lossless JPEG frame component.")
        return Frame(width, rows, precision, ids)
    }

    private fun readHuffmanTables(input: StripReader, tables: Array<Huffman?>) {
        val end = input.segmentEnd()
        valid(end > input.position, "Empty lossless JPEG Huffman segment.")
        while (input.position < end) {
            valid(end - input.position >= 17, "Truncated lossless JPEG Huffman table.")
            val tableId = input.byte()
            valid(tableId in tables.indices, "Invalid lossless JPEG DC table selector.")
            supported(tables[tableId] == null, "Redefined lossless JPEG DC tables are unsupported.")
            val counts = IntArray(16) { input.byte() }
            val total = counts.sum()
            valid(total in 1..17 && total <= end - input.position, "Invalid lossless JPEG Huffman symbol count.")
            var seen = 0
            val symbols = IntArray(total) {
                val symbol = input.byte()
                valid(symbol in 0..16 && (seen and (1 shl symbol)) == 0,
                    "Invalid or duplicate lossless JPEG difference category.")
                seen = seen or (1 shl symbol)
                symbol
            }
            tables[tableId] = Huffman(counts, symbols)
        }
    }

    private fun readScanHeader(input: StripReader, frame: Frame, tables: Array<Huffman?>, restartInterval: Int): Scan {
        val end = input.segmentEnd()
        val count = frame.components.size
        valid(end - input.position == 4 + 2 * count && input.byte() == count,
            "The lossless JPEG scan must include every frame component.")
        val scanTables = List(count) { index ->
            valid(input.byte() == frame.components[index], "Invalid lossless JPEG scan component order.")
            val selector = input.byte()
            valid((selector and 15) == 0 && (selector ushr 4) in tables.indices, "Invalid lossless JPEG scan table.")
            tables[selector ushr 4] ?: throw DngSensor.Malformed("Missing lossless JPEG DC table.")
        }
        val predictor = input.byte()
        supported(predictor in 1..7, "Unsupported lossless JPEG predictor.")
        valid(input.byte() == 0, "Invalid lossless JPEG spectral limit.")
        val point = input.byte()
        valid(point < frame.precision, "Invalid lossless JPEG point transform.")
        supported(restartInterval % frame.width == 0,
            "Only whole-row lossless JPEG restart intervals are supported.")
        val restartRows = if (restartInterval == 0) frame.rows else restartInterval / frame.width
        return Scan(frame, scanTables, predictor, point, restartRows)
    }

    private fun readSamples(input: StripReader, scan: Scan, count: Int, checkActive: () -> Unit): ShortArray {
        val bits = Entropy(input)
        val width = scan.frame.width
        val reducedPrecision = scan.frame.precision - scan.pointTransform
        val firstPrediction = 1 shl (reducedPrecision - 1)
        val maxSample = (1 shl reducedPrecision) - 1
        val samples = ShortArray(count)
        val components = scan.frame.components.size
        var previous = IntArray(width * components)
        var current = IntArray(width * components)
        var position = 0
        var restart = 0
        for (y in 0 until scan.frame.rows) {
            checkActive()
            val firstLine = y % scan.restartRows == 0
            if (firstLine && y != 0) {
                valid(bits.boundaryMarker() == FIRST_RESTART + (restart and 7),
                    "Missing or out-of-order lossless JPEG restart marker.")
                restart++
            }
            for (x in 0 until width) {
                if (x % 64 == 0) checkActive()
                val start = x * components
                for (component in 0 until components) {
                    val index = start + component
                    val prediction = when {
                        firstLine && x == 0 -> firstPrediction
                        firstLine -> current[index - components]
                        x == 0 -> previous[index]
                        else -> predict(scan.predictor, current[index - components], previous[index],
                            previous[index - components])
                    }
                    val sample = (prediction + bits.difference(scan.tables[component])) and SAMPLE_MASK
                    valid(sample <= maxSample, "Lossless JPEG sample exceeds the transformed precision.")
                    current[index] = sample
                    samples[position++] = (sample shl scan.pointTransform).toShort()
                }
            }
            val spare = previous
            previous = current
            current = spare
        }
        val marker = bits.boundaryMarker()
        supported(marker != DNL && marker != SOS, "Lossless JPEG DNL and multiple scans are unsupported.")
        valid(marker == EOI && input.atEnd, "Lossless JPEG strip must end exactly at EOI.")
        checkActive()
        return samples
    }

    private fun predict(selection: Int, left: Int, above: Int, diagonal: Int): Int = when (selection) {
        1 -> left
        2 -> above
        3 -> diagonal
        4 -> left + above - diagonal
        5 -> left + ((above - diagonal) shr 1)
        6 -> above + ((left - diagonal) shr 1)
        7 -> (left + above) shr 1
        else -> error("Invalid verified lossless JPEG predictor.")
    }

    private class Huffman(private val counts: IntArray, private val symbols: IntArray) {
        private val firstCode = IntArray(16)
        private val firstSymbol = IntArray(16)

        init {
            var code = 0
            var symbol = 0
            for (i in counts.indices) {
                firstCode[i] = code
                firstSymbol[i] = symbol
                val end = code + counts[i]
                // Annex C reserves the all-ones code at every length for marker padding.
                valid(end < (1 shl (i + 1)), "Overfull or unpadded lossless JPEG Huffman table.")
                code = end shl 1
                symbol += counts[i]
            }
        }

        fun decode(bits: Entropy): Int {
            var code = 0
            for (i in counts.indices) {
                code = (code shl 1) or bits.bit()
                val index = code - firstCode[i]
                if (index in 0 until counts[i]) return symbols[firstSymbol[i] + index]
            }
            throw DngSensor.Malformed("Unknown lossless JPEG Huffman code.")
        }
    }

    private class Entropy(private val input: StripReader) {
        private var value = 0
        private var remaining = 0

        fun bit(): Int {
            if (remaining == 0) {
                value = input.byte()
                if (value == 0xff) {
                    valid(input.byte() == 0, "Unexpected marker within lossless JPEG samples.")
                }
                remaining = 8
            }
            remaining--
            return (value ushr remaining) and 1
        }

        fun difference(table: Huffman): Int {
            val category = table.decode(this)
            if (category == 0) return 0
            if (category == 16) return 32_768 // T.81 H.1.2.2 has no extra bits for category 16.
            var magnitude = 0
            repeat(category) { magnitude = (magnitude shl 1) or bit() }
            return if (magnitude < (1 shl (category - 1))) magnitude - ((1 shl category) - 1) else magnitude
        }

        fun boundaryMarker(): Int {
            val padding = (1 shl remaining) - 1
            valid((value and padding) == padding, "Invalid lossless JPEG entropy padding.")
            remaining = 0
            return input.marker()
        }
    }

    private class StripReader(
        private val bytes: ByteArray,
        offset: Int,
        private val end: Int,
        private val checkActive: () -> Unit
    ) {
        var position = offset
            private set
        val atEnd: Boolean get() = position == end

        fun byte(): Int {
            valid(position < end, "Truncated lossless JPEG strip.")
            return bytes[position++].toInt() and 255
        }

        fun word(): Int = (byte() shl 8) or byte()

        fun marker(): Int {
            valid(byte() == 0xff, "Expected a lossless JPEG marker.")
            var marker = byte()
            while (marker == 0xff) {
                if (position % 1024 == 0) checkActive()
                marker = byte()
            }
            valid(marker != 0, "Found stuffed bytes outside lossless JPEG samples.")
            return marker
        }

        fun segmentEnd(): Int {
            val length = word()
            valid(length >= 2 && length - 2 <= end - position, "Invalid lossless JPEG segment length.")
            return position + length - 2
        }

        fun skipSegment() {
            position = segmentEnd()
        }
    }

    private fun valid(condition: Boolean, message: String) {
        if (!condition) throw DngSensor.Malformed(message)
    }

    private fun supported(condition: Boolean, message: String) {
        if (!condition) throw DngSensor.Unsupported(message)
    }
}
