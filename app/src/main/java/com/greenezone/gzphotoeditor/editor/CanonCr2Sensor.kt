package com.greenezone.gzphotoeditor.editor

import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

internal enum class CanonCr2Layout(
    val model: String,
    val sourceLimit: Int,
    val sensorWidth: Int,
    val sensorHeight: Int,
    val cropLeft: Int,
    val cropTop: Int,
    val outputWidth: Int,
    val outputHeight: Int,
    val bitsPerSample: Int,
    val fullSlices: Int,
    val sliceWidth: Int,
    val lastSliceWidth: Int,
    val colorWordCount: Long,
    val asShotWord: Int,
    val makerNoteLimit: Long = 65_536L,
    val components: Int = 2
) {
    EOS_350D("Canon EOS 350D DIGITAL", 16 * 1024 * 1024, 3516, 2328, 52, 19, 3456, 2304,
        12, 1, 1758, 1758, 582, 25),
    EOS_400D("Canon EOS 400D DIGITAL", 16 * 1024 * 1024, 3948, 2622, 52, 23, 3888, 2592,
        12, 1, 1974, 1974, 796, 0x3f, makerNoteLimit = 80 * 1024L),
    EOS_450D("Canon EOS 450D", 24 * 1024 * 1024, 4312, 2876, 32, 23, 4272, 2848,
        14, 2, 1440, 1432, 1227, 0x3f),
    EOS_40D("Canon EOS 40D", 16 * 1024 * 1024, 3944, 2622, 40, 23, 3888, 2592,
        14, 1, 1952, 1992, 692, 0x3f),
    EOS_30D("Canon EOS 30D", 16 * 1024 * 1024, 3596, 2360, 84, 19, 3504, 2336,
        12, 1, 1798, 1798, 796, 0x3f, makerNoteLimit = 80 * 1024L),
    EOS_1000D("Canon EOS 1000D", 16 * 1024 * 1024, 3948, 2622, 52, 23, 3888, 2592,
        12, 1, 1964, 1984, 1227, 0x3f),
    EOS_20D("Canon EOS 20D", 16 * 1024 * 1024, 3596, 2360, 84, 19, 3504, 2336,
        12, 0, 3596, 3596, 582, 25),
    EOS_500D("Canon EOS 500D", 24 * 1024 * 1024, 4832, 3204, 72, 31, 4752, 3168,
        14, 2, 1616, 1600, 1251, 0x3f, components = 4);

    fun acceptsModel(value: String?): Boolean = value == model ||
        (this == EOS_500D && (value == "Canon EOS REBEL T1i" || value == "Canon EOS Kiss X3"))

    val exactScan = DngLosslessJpeg.ScanLayout(
        sensorWidth / components, sensorHeight, components = components, precision = bitsPerSample,
        predictor = 1, pointTransform = 0
    )
}

/** Reads registered unit-sampled Canon CR2 geometry and exact original bytes. */
internal class CanonCr2Sensor private constructor(
    val sha256: String,
    val byteLength: Long,
    val layout: CanonCr2Layout,
    val asShotNeutral: List<Double>,
    val blackLevels: List<Int>,
    val whiteLevel: Int,
    private val samples: ShortArray
) {
    fun rawSample(x: Int, y: Int): Int {
        require(x in 0 until layout.sensorWidth && y in 0 until layout.sensorHeight)
        val slice = minOf(x / layout.sliceWidth, layout.fullSlices)
        val width = if (slice < layout.fullSlices) layout.sliceWidth else layout.lastSliceWidth
        val at = slice * layout.sliceWidth * layout.sensorHeight + y * width + x - slice * layout.sliceWidth
        return samples[at].toInt() and 0xffff
    }

    fun writeCameraRow(y: Int, left: Int, count: Int, target: FloatArray, checkActive: () -> Unit) {
        val redGain = 1.0 / asShotNeutral[0]
        val blueGain = 1.0 / asShotNeutral[2]
        when (layout) {
            CanonCr2Layout.EOS_350D -> RegularRawCameraCapability.CANON_EOS_350D_LOSSLESS_12.writeCameraRow(
                y, left, count, target, redGain, blueGain, ::rawSample, checkActive
            )
            CanonCr2Layout.EOS_400D -> RegularRawCameraCapability.CANON_EOS_400D_LOSSLESS_12.writeCameraRow(
                y, left, count, target, redGain, blueGain, ::rawSample, checkActive
            )
            CanonCr2Layout.EOS_30D -> RegularRawCameraCapability.CANON_EOS_30D_LOSSLESS_12.writeCameraRow(
                y, left, count, target, redGain, blueGain, ::rawSample, checkActive
            )
            CanonCr2Layout.EOS_20D -> RegularRawCameraCapability.CANON_EOS_20D_LOSSLESS_12.writeCameraRow(
                y, left, count, target, redGain, blueGain, ::rawSample, checkActive
            )
            CanonCr2Layout.EOS_40D -> RegularRawCameraCapability.CANON_EOS_40D_LOSSLESS_14.writeCameraRow(
                y, left, count, target, redGain, blueGain, ::rawSample, checkActive
            )
            CanonCr2Layout.EOS_450D -> RegularRawCameraCapability.CANON_EOS_450D_LOSSLESS_14.writeDemosaicedCameraRow(
                y, left, count, target, redGain, blueGain, ::calibratedSample, { it }, checkActive
            )
            CanonCr2Layout.EOS_1000D -> RegularRawCameraCapability.CANON_EOS_1000D_LOSSLESS_12.writeDemosaicedCameraRow(
                y, left, count, target, redGain, blueGain, ::calibratedSample, { it }, checkActive
            )
            CanonCr2Layout.EOS_500D -> {
                // Resolve the shared tables on the first sample, after validation and cancellation checks.
                var lookup: PreviewSamples? = null
                RegularRawCameraCapability.CANON_EOS_500D_LOSSLESS_14.writeDemosaicedCameraRow(
                    y, left, count, target, redGain, blueGain,
                    { x, row -> (lookup ?: previewSamples.also { lookup = it }).at(x, row) },
                    { it }, checkActive
                )
            }
        }
    }

    private val previewSamples by lazy { PreviewSamples(layout, blackLevels, whiteLevel, samples) }

    fun writePreviewCameraRow(y: Int, columns: IntArray, target: FloatArray, checkActive: () -> Unit) {
        val camera = when (layout) {
            CanonCr2Layout.EOS_40D -> RegularRawCameraCapability.CANON_EOS_40D_LOSSLESS_14
            CanonCr2Layout.EOS_450D -> RegularRawCameraCapability.CANON_EOS_450D_LOSSLESS_14
            CanonCr2Layout.EOS_500D -> RegularRawCameraCapability.CANON_EOS_500D_LOSSLESS_14
            else -> throw IllegalArgumentException("This Canon camera has no sparse preview renderer.")
        }
        val redGain = 1.0 / asShotNeutral[0]
        val blueGain = 1.0 / asShotNeutral[2]
        if (layout == CanonCr2Layout.EOS_40D) {
            // The 40D full row interpolates raw codes before applying the camera's black and white levels.
            val black = camera.blackLevel
            val range = (camera.whiteLevel - black).toDouble()
            camera.writeDemosaicedCameraRow(
                y, 0, columns.size, target, redGain, blueGain,
                { x, row -> rawSample(x, row).toDouble() }, { (it - black) / range }, checkActive, columns = columns
            )
        } else {
            camera.writeDemosaicedCameraRow(
                y, 0, columns.size, target, redGain, blueGain, previewSamples::at, { it }, checkActive, columns = columns
            )
        }
    }

    private val canon40dProjectedSamples by lazy { RawPreviewSamples(layout, samples) }

    fun write40dProjectedCameraRow(y: Int, columns: IntArray, target: FloatArray, checkActive: () -> Unit) {
        require(layout == CanonCr2Layout.EOS_40D)
        val camera = RegularRawCameraCapability.CANON_EOS_40D_LOSSLESS_14
        val black = camera.blackLevel
        val range = (camera.whiteLevel - black).toDouble()
        // Average the raw codes before applying the registered 40D normalization and gains.
        camera.writeDemosaicedCameraRow(
            y, 0, columns.size, target, 1.0 / asShotNeutral[0], 1.0 / asShotNeutral[2],
            canon40dProjectedSamples::at, { (it - black) / range }, checkActive, columns = columns
        )
    }

    private class RawPreviewSamples(layout: CanonCr2Layout, private val samples: ShortArray) {
        private val offsets = IntArray(layout.sensorWidth) { x ->
            val sliceStart = minOf(x / layout.sliceWidth, layout.fullSlices) * layout.sliceWidth
            sliceStart * layout.sensorHeight + x - sliceStart
        }
        private val strides = IntArray(layout.sensorWidth) { x ->
            if (x < layout.fullSlices * layout.sliceWidth) layout.sliceWidth else layout.lastSliceWidth
        }

        fun at(x: Int, y: Int): Double =
            (samples[offsets[x] + y * strides[x]].toInt() and 0xffff).toDouble()
    }

    private class PreviewSamples(
        layout: CanonCr2Layout, blackLevels: List<Int>, whiteLevel: Int, private val samples: ShortArray
    ) {
        // The lossless scan is slice-major. Precompute each column's slice offset and row stride.
        private val offsets = IntArray(layout.sensorWidth) { x ->
            val sliceStart = minOf(x / layout.sliceWidth, layout.fullSlices) * layout.sliceWidth
            sliceStart * layout.sensorHeight + x - sliceStart
        }
        private val strides = IntArray(layout.sensorWidth) { x ->
            if (x < layout.fullSlices * layout.sliceWidth) layout.sliceWidth else layout.lastSliceWidth
        }
        private val normalized = Array(4) { site ->
            val black = blackLevels[site]
            DoubleArray(1 shl layout.bitsPerSample) { code -> (code - black).toDouble() / (whiteLevel - black) }
        }

        fun at(x: Int, y: Int): Double {
            val code = samples[offsets[x] + y * strides[x]].toInt() and 0xffff
            return normalized[(y and 1) * 2 + (x and 1)][code]
        }
    }

    private fun calibratedSample(x: Int, y: Int): Double {
        val black = blackLevels[(y and 1) * 2 + (x and 1)]
        return (rawSample(x, y) - black).toDouble() / (whiteLevel - black)
    }

    companion object {
        const val MIN_BYTES = 4096

        private const val MAX_ENTRIES = 512
        private const val CR2_V2 = 0x00025243L

        fun open(source: InputStream, layout: CanonCr2Layout, expected: RegularPrecisionSource.Identity? = null,
                 checkActive: () -> Unit = {}): CanonCr2Sensor {
            // Fill one bounded buffer. The verified used length is passed separately to every parser.
            val bytes = ByteArray(layout.sourceLimit)
            val digest = MessageDigest.getInstance("SHA-256")
            var length = 0
            while (length < bytes.size) {
                checkActive()
                var count = source.read(bytes, length, minOf(64 * 1024, bytes.size - length))
                if (count == 0) {
                    val value = source.read()
                    if (value < 0) break
                    bytes[length] = value.toByte()
                    count = 1
                }
                if (count < 0) break
                digest.update(bytes, length, count)
                length += count
            }
            checkActive()
            if (length == bytes.size && source.read() != -1)
                throw IOException("The Canon CR2 original exceeds the supported file range.")
            if (length < MIN_BYTES) throw CanonCr2Malformed("The Canon CR2 original is truncated.")
            val sha = digest.digest().toHexString()
            if (expected != null &&
                expected != RegularPrecisionSource.Identity(sha, length.toLong(), layout.outputWidth, layout.outputHeight))
                throw IOException("The CR2 source no longer matches the opened photo.")
            return read(bytes, length, sha, layout, checkActive)
        }

        private fun read(bytes: ByteArray, length: Int, sha: String, layout: CanonCr2Layout,
                         checkActive: () -> Unit): CanonCr2Sensor {
            val tiff = CanonTiff(bytes)
            if (tiff.u16(0) != 0x4949 || tiff.u16(2) != 42 || tiff.u32(8) != CR2_V2)
                throw CanonCr2Unsupported("Choose a little-endian Canon CR2 v2 original.")
            val rawOffset = tiff.offset(tiff.u32(12), 2, length)
            val root = tiff.directory(tiff.u32(4), rawOffset)
            if (tiff.text(root, 271, rawOffset) != "Canon" || !layout.acceptsModel(tiff.text(root, 272, rawOffset)))
                throw CanonCr2Unsupported("This CR2 model does not match the selected camera.")
            if (root.containsKey(274) && tiff.scalar(root, 274, 3) != 1L)
                throw CanonCr2Unsupported("The CR2 orientation is outside the registered sensor scope.")
            val exif = tiff.directory(tiff.scalar(root, 34665, 4), rawOffset)
            val maker = tiff.field(exif, 37500)
            if (maker.count !in 8L..layout.makerNoteLimit)
                throw CanonCr2Malformed("The Canon MakerNote exceeds its supported bound.")
            val makerStart = tiff.payload(maker, 7, maker.count, rawOffset)
            val makerEnd = makerStart + maker.count.toInt()
            val settings = tiff.directory(makerStart.toLong(), makerEnd)
            val sensor = tiff.payload(tiff.field(settings, 0x00e0), 3, 17, makerEnd)
            val expectedSensor = intArrayOf(34, layout.sensorWidth, layout.sensorHeight, 1, 1,
                layout.cropLeft, layout.cropTop, layout.cropLeft + layout.outputWidth - 1,
                layout.cropTop + layout.outputHeight - 1)
            if (!IntArray(9) { tiff.u16(sensor + 2 * it) }.contentEquals(expectedSensor))
                throw CanonCr2Unsupported("The CR2 sensor geometry is outside the registered scope.")
            val colorData = tiff.payload(tiff.field(settings, 0x4001), 3, layout.colorWordCount, makerEnd)
            val colorBytes = layout.colorWordCount.toInt() * 2
            val settingsEnd = makerStart + 6 + 12 * settings.size
            if (sensor < settingsEnd || colorData < settingsEnd ||
                (sensor < colorData + colorBytes && colorData < sensor + 34))
                throw CanonCr2Malformed("Canon sensor metadata overlaps its directory or another field.")
            fun color(word: Int) = tiff.u16(colorData + word * 2)
            val red = color(layout.asShotWord)
            val green = color(layout.asShotWord + 1)
            val blue = color(layout.asShotWord + 3)
            if (green !in 1..8192 || red.toDouble() / green !in .125..8.0 || blue.toDouble() / green !in .125..8.0)
                throw CanonCr2Unsupported("This CR2 white balance is outside the supported calibration.")
            val (metadataBlack, white) = when (layout) {
                CanonCr2Layout.EOS_350D -> listOf(255, 255, 255, 255) to 4095
                CanonCr2Layout.EOS_20D -> {
                    if (color(layout.asShotWord + 2) != green)
                        throw CanonCr2Unsupported("The two Canon green white-balance gains differ.")
                    val camera = RegularRawCameraCapability.CANON_EOS_20D_LOSSLESS_12
                    List(4) { camera.blackLevel } to camera.whiteLevel
                }
                CanonCr2Layout.EOS_400D, CanonCr2Layout.EOS_30D -> {
                    if (color(0) != 1) throw CanonCr2Unsupported("This CR2 color metadata revision is unsupported.")
                    if (color(layout.asShotWord + 2) != green)
                        throw CanonCr2Unsupported("The two Canon green white-balance gains differ.")
                    val camera = RegularRawCameraCapability.entries.single { it.canonLayout == layout }
                    List(4) { camera.blackLevel } to camera.whiteLevel
                }
                CanonCr2Layout.EOS_40D -> {
                    if (color(0) != 3) throw CanonCr2Unsupported("This CR2 color metadata revision is unsupported.")
                    if (color(layout.asShotWord + 2) != green)
                        throw CanonCr2Unsupported("The two Canon green white-balance gains differ.")
                    val camera = RegularRawCameraCapability.CANON_EOS_40D_LOSSLESS_14
                    List(4) { camera.blackLevel } to camera.whiteLevel
                }
                CanonCr2Layout.EOS_450D -> {
                    // The EOS 450D ColorData4 layout has version 5 and four individual RGGB black levels.
                    if (color(0) != 5) throw CanonCr2Unsupported("This CR2 color metadata revision is unsupported.")
                    if (color(layout.asShotWord + 2) != green)
                        throw CanonCr2Unsupported("The two Canon green white-balance gains differ.")
                    (0x2b4..0x2b7).map(::color) to color(0x2b8)
                }
                CanonCr2Layout.EOS_500D -> {
                    if (color(0) != 7) throw CanonCr2Unsupported("This CR2 color metadata revision is unsupported.")
                    if (color(layout.asShotWord + 2) != green)
                        throw CanonCr2Unsupported("The two Canon green white-balance gains differ.")
                    (0x2cb..0x2ce).map(::color) to color(0x2cf)
                }
                CanonCr2Layout.EOS_1000D -> {
                    if (color(0) != 5) throw CanonCr2Unsupported("This CR2 color metadata revision is unsupported.")
                    if (color(layout.asShotWord + 2) != green)
                        throw CanonCr2Unsupported("The two Canon green white-balance gains differ.")
                    // This 12-bit scan does not use the 14-bit-scale levels in ColorData4.
                    null to RegularRawCameraCapability.CANON_EOS_1000D_LOSSLESS_12.whiteLevel
                }
            }
            if (white !in 1..((1 shl layout.bitsPerSample) - 1) || metadataBlack?.any { it !in 0 until white } == true)
                throw CanonCr2Malformed("The Canon CR2 black and white calibration is invalid.")

            val raw = tiff.directory(rawOffset.toLong(), length)
            if (tiff.scalar(raw, 259, 3) != 6L)
                throw CanonCr2Unsupported("The CR2 requires the registered lossless JPEG RAW encoding.")
            val count = tiff.scalar(raw, 279, 4)
            val start = tiff.offset(tiff.scalar(raw, 273, 4), count, length)
            val rawDirectoryEnd = rawOffset + 6 + 12 * raw.size
            val rawEnd = start + count
            if (count < 4 || rawDirectoryEnd > start)
                throw CanonCr2Malformed("The Canon RAW slice overlaps metadata or crosses the original boundary.")
            if (layout == CanonCr2Layout.EOS_20D) {
                if (raw.containsKey(0xc640))
                    throw CanonCr2Unsupported("The registered EOS 20D requires one unsliced RAW strip.")
                verifyEos20dDecisionData(tiff, settings, tiff.field(root, 274).valueOffset, start, rawEnd, length)
            } else {
                // The registered 40D layout can word-align the file after the exact JPEG strip.
                val aligned40d = layout == CanonCr2Layout.EOS_40D && (rawEnd and 1L) != 0L &&
                    rawEnd + 1 == length.toLong() && bytes[length - 1] == 0.toByte()
                if (rawEnd != length.toLong() && !aligned40d)
                    throw CanonCr2Malformed("The Canon RAW slice overlaps metadata or crosses the original boundary.")
                val slice = tiff.payload(tiff.field(raw, 0xc640), 3, 3, start)
                if (slice < rawDirectoryEnd || tiff.u16(slice) != layout.fullSlices ||
                    tiff.u16(slice + 2) != layout.sliceWidth || tiff.u16(slice + 4) != layout.lastSliceWidth)
                    throw CanonCr2Unsupported("The CR2 slice layout does not match the registered sensor.")
            }
            checkActive()
            val samples = DngLosslessJpeg.decodeStrip(bytes, start, count.toInt(),
                layout.sensorWidth, layout.sensorHeight, layout.bitsPerSample, layout.exactScan, checkActive)
            val black = metadataBlack ?: eos1000dMaskedBlack(samples, layout, checkActive)
            if (black.any { it !in 0 until white })
                throw CanonCr2Malformed("The Canon CR2 black and white calibration is invalid.")
            return CanonCr2Sensor(sha, length.toLong(), layout,
                listOf(green.toDouble() / red, 1.0, green.toDouble() / blue), black, white, samples)
        }

        private fun verifyEos20dDecisionData(
            tiff: CanonTiff, settings: Map<Int, Field>, orientationField: Int,
            stripStart: Int, stripEnd: Long, fileLength: Int
        ) {
            val headerBytes = 32
            val recordBytes = 32
            val recordCount = 4
            val footerBytes = headerBytes + recordBytes * recordCount
            val footerOffset = tiff.scalar(settings, 0x0083, 4)
            val footer = tiff.offset(footerOffset, footerBytes.toLong(), fileLength)
            if (footerOffset != stripEnd || footer != fileLength - footerBytes ||
                tiff.u32(footer) != 0xffffffffL || tiff.u32(footer + 4) != 2L ||
                tiff.u32(footer + 28) != recordCount.toLong())
                throw CanonCr2Unsupported("The EOS 20D Original Decision Data footer does not match the registered layout.")

            // The metadata ranges exclude the orientation and decision-data offset value fields.
            // The opaque authentication values do not affect development.
            val decisionField = tiff.field(settings, 0x0083).valueOffset.toLong()
            val starts = longArrayOf(stripStart.toLong(), 0L, orientationField + 4L, decisionField + 4L)
            val ends = longArrayOf(stripEnd, orientationField.toLong(), decisionField, stripStart.toLong())
            for (index in 0 until recordCount) {
                val record = footer + headerBytes + index * recordBytes
                val size = ends[index] - starts[index]
                if (size <= 0L || tiff.u32(record) != index.toLong() ||
                    tiff.u32(record + 4) != starts[index] || tiff.u32(record + 8) != size)
                    throw CanonCr2Malformed("The EOS 20D verification footer has invalid source ranges.")
            }
        }

        private fun eos1000dMaskedBlack(
            samples: ShortArray, layout: CanonCr2Layout, checkActive: () -> Unit
        ): List<Int> {
            // RawSpeed identifies the first 41 sensor columns as masked. They are in the first verified slice.
            val bins = Array(4) { IntArray(1 shl layout.bitsPerSample) }
            val counts = IntArray(4)
            for (y in layout.cropTop until layout.cropTop + layout.outputHeight) {
                checkActive()
                val row = y * layout.sliceWidth
                for (x in 0 until 41) {
                    val site = (y and 1) * 2 + (x and 1)
                    bins[site][samples[row + x].toInt() and 0xffff]++
                    counts[site]++
                }
            }
            return bins.mapIndexed { site, histogram ->
                var cumulative = 0
                histogram.indexOfFirst { count ->
                    cumulative += count
                    cumulative > counts[site] / 2
                }
            }
        }

        private data class Field(val type: Int, val count: Long, val valueOffset: Int)

        private class CanonTiff(bytes: ByteArray) {
            private val view = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

            fun u16(at: Int): Int = view.getShort(at).toInt() and 0xffff
            fun u32(at: Int): Long = view.getInt(at).toLong() and 0xffffffffL

            fun offset(start: Long, length: Long, upper: Int): Int {
                if (start < 16 || length < 1 || start > upper.toLong() - length)
                    throw CanonCr2Malformed("A Canon TIFF value falls outside its metadata or source range.")
                return start.toInt()
            }

            fun directory(address: Long, upper: Int): Map<Int, Field> {
                val start = offset(address, 2, upper)
                if ((start and 1) != 0) throw CanonCr2Malformed("A Canon TIFF directory is unaligned.")
                val count = u16(start)
                if (count !in 1..MAX_ENTRIES) throw CanonCr2Malformed("A Canon TIFF directory exceeds its entry bound.")
                offset(address, 6L + count * 12, upper)
                return buildMap(count) {
                    repeat(count) { i ->
                        val entry = start + 2 + i * 12
                        val tag = u16(entry)
                        if (put(tag, Field(u16(entry + 2), u32(entry + 4), entry + 8)) != null)
                            throw CanonCr2Malformed("Duplicate Canon TIFF tag.")
                    }
                }
            }

            fun field(directory: Map<Int, Field>, tag: Int): Field = directory[tag]
                ?: throw CanonCr2Malformed("A required Canon TIFF tag is missing.")

            fun payload(field: Field, type: Int, length: Long, upper: Int): Int {
                if (field.type != type || field.count != length)
                    throw CanonCr2Malformed("A Canon TIFF tag has the wrong type or length.")
                val size = length * if (type == 3) 2 else 1
                return offset(if (size <= 4) field.valueOffset.toLong() else u32(field.valueOffset), size, upper)
            }

            fun scalar(directory: Map<Int, Field>, tag: Int, type: Int): Long {
                val field = field(directory, tag)
                if (field.type != type || field.count != 1L)
                    throw CanonCr2Malformed("A Canon TIFF scalar has the wrong type or length.")
                return if (type == 3) u16(field.valueOffset).toLong() else u32(field.valueOffset)
            }

            fun text(directory: Map<Int, Field>, tag: Int, upper: Int): String {
                val field = field(directory, tag)
                if (field.count !in 2L..64L) throw CanonCr2Malformed("The Canon TIFF camera name is invalid.")
                val p = payload(field, 2, field.count, upper)
                if (view.get(p + field.count.toInt() - 1).toInt() != 0)
                    throw CanonCr2Malformed("The Canon TIFF camera name is unterminated.")
                return buildString {
                    for (i in 0 until field.count.toInt() - 1) {
                        val value = view.get(p + i).toInt()
                        if (value !in 32..126) throw CanonCr2Malformed("The Canon TIFF camera name is invalid.")
                        append(value.toChar())
                    }
                }
            }
        }
    }
}

internal class CanonCr2Malformed(message: String) : IOException(message)
internal class CanonCr2Unsupported(message: String) : IOException(message)
