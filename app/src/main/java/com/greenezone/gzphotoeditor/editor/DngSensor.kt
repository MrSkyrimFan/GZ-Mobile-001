package com.greenezone.gzphotoeditor.editor

import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CharacterCodingException
import java.util.Collections
import java.util.TreeMap
import kotlin.math.pow

/**
 * Classic TIFF/DNG 1.x RGB Bayer and bounded three-plane LinearRaw strips and tiles.
 * One full-resolution raw IFD can share the file with rendered preview SubIFDs.
 * Uncompressed samples are packed unsigned 10-, 12- or 14-bit values or word-aligned
 * 16-bit values. Uncompressed LinearRaw uses three interleaved planes.
 * Registered three-component lossless JPEG LinearRaw uses unsigned 16-bit samples.
 * Lossless JPEG uses one unit-sampled interleaved scan, with unsigned TIFF sample depth 8–16.
 * 16-bit uncompressed tiles can contain rectangular DNG sub-tile blocks.
 * Output is camera-linear sensor data in ActiveArea coordinates, with optional DNG lookup linearization
 * and signed horizontal and vertical black-level corrections. Supported stage-two gain maps
 * take effect in ActiveArea coordinates before demosaic. DNG row/column interleave fields
 * map the full stored raster to logical sensor positions before any of these operations.
 *
 * This product includes DNG technology under license by Adobe.
 */
internal object DngSensor {
    const val MAX_EDGE = 1_400
    const val MAX_PIXELS = 2_000_000
    const val MAX_SOURCE_BYTES = 20 * 1024 * 1024
    const val MAX_IFD_ENTRIES = 128

    private const val BYTE = 1
    private const val UNDEFINED = 7
    private const val XMP = 700
    private const val IPTC = 33_723
    private const val ASCII = 2
    private const val CAMERA_CALIBRATION_SIGNATURE = 50_931
    private const val PROFILE_CALIBRATION_SIGNATURE = 50_932
    private const val LINEARIZATION_TABLE = 50_712
    private const val MAX_LINEARIZATION_ENTRIES = 65_536
    private const val BLACK_LEVEL_DELTA_H = 50_715
    private const val BLACK_LEVEL_DELTA_V = 50_716
    private const val SUB_TILE_BLOCK_SIZE = 50_974
    private const val MIN_SUB_TILE_BACKWARD = 0x01020000
    private const val ROW_INTERLEAVE_FACTOR = 50_975
    private const val COLUMN_INTERLEAVE_FACTOR = 52_547
    private const val MIN_ROW_INTERLEAVE_BACKWARD = 0x01020000
    private const val MIN_COLUMN_INTERLEAVE_BACKWARD = 0x01070100
    private const val OPCODE_LIST_1 = 51_008
    private const val OPCODE_LIST_2 = 51_009
    private const val OPCODE_LIST_3 = 51_022
    private const val DEFAULT_CROP_ORIGIN = 50_719
    private const val DEFAULT_CROP_SIZE = 50_720
    private const val FORWARD_MATRIX_1 = 50_964
    private const val FORWARD_MATRIX_2 = 50_965
    private const val COLOR_MATRIX_2 = 50_722
    private const val CAMERA_CALIBRATION_2 = 50_724
    private const val CALIBRATION_ILLUMINANT_2 = 50_779
    private const val MIN_FORWARD_MATRIX_VERSION = 0x01020000
    private const val MIN_DUAL_CALIBRATION_VERSION = 0x01020000
    private const val MAX_CALIBRATION_SIGNATURE_BYTES = 1_024
    private const val SHORT = 3
    private const val LONG = 4
    private const val RATIONAL = 5
    private const val SRATIONAL = 10
    private const val IFD = 13
    private const val SUB_IFDS = 330
    private const val MAX_SUB_IFDS = 8
    private const val ALTERNATE_PREVIEW = 0x10001L
    private const val MIN_ALTERNATE_PREVIEW_VERSION = 0x01020000
    private const val CFA = 32_803L
    private const val LINEAR_RAW = 34_892L
    private const val UNCOMPRESSED = 1L
    private const val LOSSLESS_JPEG = 7L
    private const val MIN_STANDARD_JPEG_DNG_VERSION = 0x01010000
    private const val MAX_DNG_VERSION = 0x01070100
    private const val OUTPUT_REFERRED_CALIBRATION_MESSAGE = "Output-referred DNG color is unsupported."

    class Malformed(message: String) : IOException(message)
    class Unsupported(message: String, val reason: Reason) : IOException(message) {
        // Calibration carries its technical message from sensor inspection to the color transform.
        constructor(message: String) : this(message,
            if (message == OUTPUT_REFERRED_CALIBRATION_MESSAGE) Reason.OUTPUT_REFERRED_CALIBRATION else Reason.OTHER)

        enum class Reason { OTHER, CFA_LAYOUT, OUTPUT_REFERRED_CALIBRATION, REQUIRED_OPCODE }
    }

    /** Independent of whether the sensor samples can be inspected. */
    sealed interface CalibrationSupport {
        data object Verified : CalibrationSupport
        data class Unsupported(val reason: String) : CalibrationSupport
        data class Malformed(val reason: String) : CalibrationSupport
    }

    enum class BayerPattern(private val colors: String) {
        RGGB("RGGB"), GRBG("GRBG"), GBRG("GBRG"), BGGR("BGGR");

        fun channelAt(x: Int, y: Int): Int = when (colors[(y and 1) * 2 + (x and 1)]) {
            'R' -> 0
            'G' -> 1
            else -> 2
        }

        companion object {
            internal fun fromIndices(indices: LongArray): BayerPattern? = entries.singleOrNull { pattern ->
                indices.indices.all { i -> indices[i] == pattern.channelAt(i % 2, i / 2).toLong() }
            }
        }
    }

    data class ActiveArea(val top: Int, val left: Int, val bottom: Int, val right: Int) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
    }

    /** Integer output crop in ActiveArea-relative sensor coordinates. */
    data class DefaultCrop(val left: Int, val top: Int, val width: Int, val height: Int)

    class Metadata internal constructor(
        val byteOrder: ByteOrder,
        val version: String,
        val backwardVersion: String,
        val uniqueCameraModel: String,
        val storedWidth: Int,
        val storedHeight: Int,
        val activeArea: ActiveArea,
        val defaultCrop: DefaultCrop,
        val bayer: BayerPattern?,
        whiteLevels: IntArray,
        val blackRepeatRows: Int,
        val blackRepeatColumns: Int,
        blackLevels: DoubleArray,
        asShotNeutral: DoubleArray,
        colorMatrix1: DoubleArray,
        val calibrationIlluminant1: Int,
        val calibrationSupport: CalibrationSupport,
        analogBalance: DoubleArray?,
        activeCameraCalibration: DoubleArray?,
        forwardMatrix1: DoubleArray?,
        val linearizationEntries: Int,
        maximumBlackLevels: DoubleArray,
        dualCalibration: DngColorTransform.CalibrationSet? = null,
        internal val baselineExposureGain: Double = 1.0,
        val orientation: Int = 1
    ) {
        val blackLevels: List<Double> = Collections.unmodifiableList(blackLevels.toList())
        val whiteLevels: List<Int> = Collections.unmodifiableList(whiteLevels.toList())
        val maximumBlackLevels: List<Double> = Collections.unmodifiableList(maximumBlackLevels.toList())
        // Scalar sensor inspection is used by Bayer callers.
        val whiteLevel: Int get() = whiteLevels.single()
        val maximumBlackLevel: Double get() = maximumBlackLevels.single()
        val asShotNeutral: List<Double> = Collections.unmodifiableList(asShotNeutral.toList())
        val colorMatrix1: List<Double> = Collections.unmodifiableList(colorMatrix1.toList())
        internal val analogBalance: List<Double>? = analogBalance?.let { Collections.unmodifiableList(it.toList()) }
        internal val activeCameraCalibration: List<Double>? = activeCameraCalibration?.let {
            Collections.unmodifiableList(it.toList())
        }
        internal val forwardMatrix1: List<Double>? = forwardMatrix1?.let { Collections.unmodifiableList(it.toList()) }
        internal val effectiveColorMatrix: List<Double> =
            dualCalibration?.colorMatrix?.let { Collections.unmodifiableList(it) } ?: this.colorMatrix1
        internal val effectiveCameraCalibration: List<Double>? =
            dualCalibration?.cameraCalibration?.let { Collections.unmodifiableList(it) } ?: this.activeCameraCalibration
        internal val effectiveForwardMatrix: List<Double>? =
            dualCalibration?.forwardMatrix?.let { Collections.unmodifiableList(it) } ?: this.forwardMatrix1
    }

    class Frame private constructor(
        val metadata: Metadata,
        private val samples: SensorSamples,
        private val linearization: ShortArray?,
        private val blackDeltas: BlackDeltas?,
        private val stageTwoOperations: List<DngLinearOpcode>,
        private val stageThree: DngStageThreePlan,
        private val correctedSamples: Map<Int, Int>?
    ) {
        val width: Int get() = metadata.activeArea.width
        val height: Int get() = metadata.activeArea.height
        private val active = metadata.activeArea
        private val black = metadata.blackLevels.toDoubleArray()
        private val denominators = DoubleArray(metadata.whiteLevels.size) {
            metadata.whiteLevels[it] - metadata.maximumBlackLevels[it]
        }
        private val neutral = metadata.asShotNeutral
        private val gains = DoubleArray(3) { neutral[1] / neutral[it] }
        private var cachedWarpInput: FloatArray? = null

        /** Read a value in its storage plane. CFA has one plane. */
        fun rawSample(x: Int, y: Int, plane: Int = 0): Int {
            require(x in 0 until width && y in 0 until height && plane in denominators.indices)
            return readSample(x, y, plane)
        }

        fun linearSample(x: Int, y: Int, plane: Int = 0): Float {
            require(x in 0 until width && y in 0 until height && plane in denominators.indices)
            return linearAt(x, y, plane).toFloat()
        }

        /**
         * Writes one full interleaved RGB row. The captured neutral balances the
         * three camera channels relative to green. Highlights may exceed 1 here.
         */
        fun writeCameraRgbRow(y: Int, destination: FloatArray, checkActive: () -> Unit = {}) =
            writeCameraRgbSpan(y, 0, width, destination, checkActive)

        // The output span does not move CFA phases or limit the neighbors used by demosaic.
        internal fun writeCameraRgbSpan(
            y: Int, left: Int, count: Int, destination: FloatArray, checkActive: () -> Unit = {}
        ) = writeCameraRgbLine(left, y, count, 1, 0, destination, checkActive)

        internal fun writeCameraRgbLine(
            startX: Int, startY: Int, count: Int, stepX: Int, stepY: Int,
            destination: FloatArray, checkActive: () -> Unit
        ) {
            require(stepX in -1..1 && stepY in -1..1 && (stepX == 0) != (stepY == 0))
            require(count in 1..maxOf(width, height) && destination.size >= count * 3)
            require(startX in 0 until width && startY in 0 until height &&
                startX + (count - 1) * stepX in 0 until width &&
                startY + (count - 1) * stepY in 0 until height)
            checkActive()
            val row = FloatArray(count * 3)
            val bayer = metadata.bayer
            val warp = stageThree.warp?.sampler(warpInput(checkActive))
            val localOperations = if (warp == null) stageThree.beforeWarp else stageThree.afterWarp
            for (column in 0 until count) {
                if (column % 64 == 0) checkActive()
                val x = startX + column * stepX
                val y = startY + column * stepY
                val native = bayer?.channelAt(x, y)
                warp?.position(x, y)
                for (channel in 0..2) {
                    val sample = warp?.sample(channel) ?: nativeRgbAt(x, y, channel, bayer, native)
                    val corrected = applyOperations(localOperations, x, y, channel, sample)
                    row[column * 3 + channel] = (corrected * gains[channel]).toFloat()
                }
            }
            checkActive()
            row.copyInto(destination)
        }

        private fun nativeRgbAt(x: Int, y: Int, channel: Int, bayer: BayerPattern?, native: Int?): Double = when {
            bayer == null -> linearAt(x, y, channel)
            channel == native -> linearAt(x, y, plane = 0)
            else -> interpolate(x, y, channel, bayer)
        }

        private fun applyOperations(
            operations: List<DngLinearOpcode>, x: Int, y: Int, channel: Int, input: Double
        ): Double {
            var result = input
            for (operation in operations) result = operation.apply(x, y, channel, result)
            return result
        }

        // A warp can sample outside the default crop. Reuse one bounded active RGB raster.
        @Synchronized
        private fun warpInput(checkActive: () -> Unit): FloatArray {
            cachedWarpInput?.let { return it }
            val pixels = FloatArray(width * height * 3)
            val bayer = metadata.bayer
            var offset = 0
            for (y in 0 until height) {
                checkActive()
                for (x in 0 until width) {
                    if (x and 63 == 0) checkActive()
                    val native = bayer?.channelAt(x, y)
                    for (channel in 0..2) {
                        val value = nativeRgbAt(x, y, channel, bayer, native)
                        pixels[offset++] = applyOperations(stageThree.beforeWarp, x, y, channel, value).toFloat()
                    }
                }
            }
            checkActive()
            cachedWarpInput = pixels
            return pixels
        }

        private fun readSample(x: Int, y: Int, plane: Int): Int = samples.read(x + active.left, y + active.top, plane)

        private fun linearAt(x: Int, y: Int, plane: Int): Double {
            val phase = (y % metadata.blackRepeatRows) * metadata.blackRepeatColumns + x % metadata.blackRepeatColumns
            val blackIndex = phase * denominators.size + plane
            val stored = correctedSamples?.get((y + active.top) * metadata.storedWidth + x + active.left)
                ?: readSample(x, y, plane)
            // Adobe DNG 1.7.1.0, Chapter 5: apply the lookup before subtracting black.
            val decoded = linearization?.let { it[minOf(stored, it.lastIndex)].toInt() and 65_535 } ?: stored
            val pixelBlack = blackDeltas?.at(x, y, black[blackIndex]) ?: black[blackIndex]
            var linear = ((decoded - pixelBlack) / denominators[plane]).coerceAtMost(1.0)
            if (stageTwoOperations.isEmpty()) return linear
            for (operation in stageTwoOperations) linear = operation.apply(x, y, plane, linear)
            return linear
        }

        private fun interpolate(x: Int, y: Int, channel: Int, bayer: BayerPattern): Double {
            var total = 0.0
            var count = 0
            for (ny in maxOf(0, y - 1)..minOf(height - 1, y + 1)) {
                for (nx in maxOf(0, x - 1)..minOf(width - 1, x + 1)) {
                    if (bayer.channelAt(nx, ny) == channel) {
                        total += linearAt(nx, ny, plane = 0)
                        count++
                    }
                }
            }
            return total / count
        }

        companion object {
            internal fun decode(source: ByteArray, checkActive: () -> Unit): Frame {
                supported(source.size <= MAX_SOURCE_BYTES, "DNG exceeds the supported input byte limit.")
                valid(source.size >= 8, "Truncated TIFF header.")
                checkActive()
                val tiff = Tiff(source.copyOf())
                checkActive()
                val ifd0 = tiff.directory(tiff.u32(4), checkActive)
                supported(ifd0.next == 0L, "Additional top-level DNG directories are unsupported.")
                val version = version(ifd0, 50_706)
                val backward = if (ifd0.has(50_707)) version(ifd0, 50_707) else version and -65_536
                valid(backward <= version, "DNG backward version exceeds its file version.")
                supported(version ushr 24 == 1 && backward ushr 24 == 1 && version <= MAX_DNG_VERSION,
                    "This DNG version is unsupported.")
                val orientation = ifd0.integer(274, SHORT)
                supported(orientation in 1L..8L, "The DNG orientation is unsupported.")

                val raw = readRawDirectory(tiff, ifd0, version, checkActive)

                supported(raw === ifd0 || raw.integer(274, SHORT, default = orientation) == orientation,
                    "The raw SubIFD and DNG image orientations disagree.")
                valid(raw === ifd0 || !ifd0.has(LINEARIZATION_TABLE),
                    "DNG LinearizationTable belongs in the raw IFD.")
                valid(raw === ifd0 || (!ifd0.has(BLACK_LEVEL_DELTA_H) && !ifd0.has(BLACK_LEVEL_DELTA_V)),
                    "DNG black-level deltas belong in the raw IFD.")
                valid(raw === ifd0 || !ifd0.has(OPCODE_LIST_1), "DNG OpcodeList1 belongs in the raw IFD.")
                valid(raw === ifd0 || !ifd0.has(OPCODE_LIST_2), "DNG OpcodeList2 belongs in the raw IFD.")
                valid(raw === ifd0 || !ifd0.has(OPCODE_LIST_3), "DNG OpcodeList3 belongs in the raw IFD.")
                valid(raw === ifd0 || !ifd0.has(SUB_TILE_BLOCK_SIZE), "DNG SubTileBlockSize belongs in the raw IFD.")
                valid(raw === ifd0 || (
                    ifd0.integer(ROW_INTERLEAVE_FACTOR, shortOrLong, default = 1) == 1L &&
                    ifd0.integer(COLUMN_INTERLEAVE_FACTOR, shortOrLong, default = 1) == 1L
                ), "DNG interleaved sensor fields belong in the raw IFD.")
                val geometry = readGeometry(raw, version, backward)
                val stageTwoOperations = if (raw.has(OPCODE_LIST_2)) {
                    val data = raw.undefined(OPCODE_LIST_2, DngGainMap.maxListBytes(geometry.samplesPerPixel))
                    DngGainMap.read(data, version, geometry.active.width, geometry.active.height,
                        geometry.samplesPerPixel, checkActive)
                } else emptyList()
                val stageThree = if (raw.has(OPCODE_LIST_3)) {
                    val data = raw.undefined(OPCODE_LIST_3, DngGainMap.maxListBytes(3))
                    DngGainMap.readStageThree(data, version, geometry.active.width, geometry.active.height, checkActive)
                } else DngStageThreePlan(emptyList())
                val linearization = if (raw.has(LINEARIZATION_TABLE)) {
                    raw.unsignedShortTable(LINEARIZATION_TABLE, MAX_LINEARIZATION_ENTRIES, checkActive)
                } else null
                val calibration = readCalibration(ifd0)
                val channels = geometry.samplesPerPixel
                val bayer = if (channels == 1) readBayer(raw) else {
                    requireLinearRawCalibration(ifd0, calibration)
                    null
                }
                val repairs = if (raw.has(OPCODE_LIST_1)) {
                    val pattern = bayer ?: throw Unsupported("DNG bad-pixel repair requires a Bayer mosaic.")
                    val data = raw.undefined(OPCODE_LIST_1, DngBadPixels.MAX_LIST_BYTES)
                    DngBadPixels.read(data, version, pattern, geometry.width, geometry.bitsPerSample, geometry.active, checkActive)
                } else null
                val blackRepeat = if (raw.has(50_713)) raw.integers(50_713, 2, shortType)
                    else longArrayOf(1, 1)
                if (channels == 1) {
                    supported(blackRepeat[0] in 1L..2L && blackRepeat[1] in 1L..2L,
                        "Only black-level repeat dimensions up to 2 by 2 are supported.")
                } else {
                    supported(blackRepeat.all { it == 1L }, "LinearRaw DNG requires a constant black level per plane.")
                }
                val blackCount = (blackRepeat[0] * blackRepeat[1]).toInt() * channels
                val black = if (raw.has(50_714)) raw.numbers(50_714, blackCount, unsignedOrRational)
                    else DoubleArray(blackCount)
                val maxSample = (1L shl geometry.bitsPerSample) - 1
                val white = if (raw.has(50_717)) raw.integers(50_717, channels, shortOrLong)
                    else LongArray(channels) { maxSample }
                val maxReference = if (linearization == null) maxSample else 65_535L
                valid(white.all { it in 1L..maxReference } && black.all { it >= 0 },
                    "DNG black and white levels do not define a valid sensor range.")
                val deltas = if (channels == 1) {
                    BlackDeltas.read(raw, geometry.active, blackRepeat[0].toInt(), blackRepeat[1].toInt(), black, checkActive)
                } else null
                val maximumBlack = if (channels == 1) doubleArrayOf(deltas?.maximum ?: black.max()) else black
                valid(maximumBlack.indices.all { maximumBlack[it].isFinite() && maximumBlack[it] < white[it] },
                    if (deltas == null) "DNG black and white levels do not define a valid sensor range."
                    else "DNG computed black level must remain below white.")
                val samples = readSensorSamples(tiff, raw, geometry, checkActive)
                val transforms = inspectCalibration(ifd0, raw, calibration, version)
                val neutral = transforms.dualCalibration?.neutral ?: calibration.neutral ?: resolveWhiteChromaticity(calibration, transforms)
                val metadata = Metadata(
                    tiff.order, displayVersion(version), displayVersion(backward), ifd0.ascii(50_708),
                    geometry.width, geometry.height,
                    geometry.active, geometry.crop, bayer, IntArray(channels) { white[it].toInt() },
                    blackRepeat[0].toInt(), blackRepeat[1].toInt(),
                    black,
                    neutral, calibration.matrix, calibration.illuminant,
                    transforms.support, transforms.analogBalance, transforms.activeCameraCalibration,
                    transforms.forwardMatrix1, linearization?.size ?: 0, maximumBlack,
                    transforms.dualCalibration?.matrices, transforms.baselineExposureGain, orientation.toInt()
                )
                checkActive()
                val corrected = repairs?.estimate({ x, y -> samples.read(x, y, 0) }, checkActive)
                checkActive()
                return Frame(metadata, samples, linearization, deltas, stageTwoOperations, stageThree, corrected)
            }
        }
    }

    fun decode(source: ByteArray, checkActive: () -> Unit = {}): Frame = Frame.decode(source, checkActive)

    private data class Geometry(
        val width: Int, val height: Int, val active: ActiveArea, val crop: DefaultCrop,
        val compression: Long, val bitsPerSample: Int, val samplesPerPixel: Int,
        val rowInterleave: Int, val columnInterleave: Int, val subTileBlocks: SubTileBlocks?
    )

    private data class SubTileBlocks(val rows: Int, val columns: Int) {
        fun sampleIndex(x: Int, y: Int, tileWidth: Int): Int {
            val block = (y / rows) * (tileWidth / columns) + x / columns
            return block * rows * columns + (y % rows) * columns + x % columns
        }
    }

    private data class Calibration(
        val neutral: DoubleArray?, val whiteXy: DoubleArray?, val matrix: DoubleArray, val illuminant: Int
    )
    private data class ProfileTransforms(
        val support: CalibrationSupport,
        val analogBalance: DoubleArray? = null,
        val activeCameraCalibration: DoubleArray? = null,
        val forwardMatrix1: DoubleArray? = null,
        val dualCalibration: DngColorTransform.DualCalibration? = null,
        val baselineExposureGain: Double = 1.0
    )
    private fun interface SensorSamples {
        fun read(storedX: Int, storedY: Int, plane: Int): Int
    }

    private fun interface BlockSamples {
        fun read(block: Int, index: Int): Int
    }

    private val shortType = intArrayOf(SHORT)
    private val longType = intArrayOf(LONG)
    private val shortOrLong = intArrayOf(SHORT, LONG)
    private val longOrIfd = intArrayOf(LONG, IFD)
    private val unsignedOrRational = intArrayOf(SHORT, LONG, RATIONAL)

    private class BlackDeltas(
        private val horizontal: DoubleArray?,
        private val vertical: DoubleArray?,
        val maximum: Double
    ) {
        fun at(x: Int, y: Int, base: Double): Double =
            base + (horizontal?.get(x) ?: 0.0) + (vertical?.get(y) ?: 0.0)

        companion object {
            fun read(
                raw: Directory, area: ActiveArea, rows: Int, columns: Int,
                base: DoubleArray, checkActive: () -> Unit
            ): BlackDeltas? {
                if (!raw.has(BLACK_LEVEL_DELTA_H) && !raw.has(BLACK_LEVEL_DELTA_V)) return null
                val horizontal = raw.signedRationalAxis(BLACK_LEVEL_DELTA_H, area.width, checkActive)
                val vertical = raw.signedRationalAxis(BLACK_LEVEL_DELTA_V, area.height, checkActive)
                val columnMaxima = phaseMaxima(horizontal, columns)
                val rowMaxima = phaseMaxima(vertical, rows)
                // In an active rectangle every x/y combination of a given phase exists.
                // The same phase must supply the base, horizontal and vertical maxima.
                val maximum = base.indices.maxOf { phase ->
                    base[phase] + columnMaxima[phase % columns] + rowMaxima[phase / columns]
                }
                return BlackDeltas(horizontal, vertical, maximum)
            }

            private fun phaseMaxima(values: DoubleArray?, repeat: Int): DoubleArray {
                if (values == null) return DoubleArray(repeat)
                val maximum = DoubleArray(repeat) { Double.NEGATIVE_INFINITY }
                for (index in values.indices) {
                    val phase = index % repeat
                    maximum[phase] = maxOf(maximum[phase], values[index])
                }
                return maximum
            }
        }
    }

    private fun readGeometry(raw: Directory, version: Int, backward: Int): Geometry {
        val photometric = raw.integer(262, SHORT)
        val linearRaw = photometric == LINEAR_RAW
        val channels = if (linearRaw) 3 else 1
        supported(raw.integer(254, LONG, default = 0) == 0L &&
            (photometric == CFA || linearRaw) && raw.integer(277, SHORT, default = 1) == channels.toLong() &&
            raw.integer(284, SHORT, default = 1) == 1L &&
            (linearRaw || raw.integer(339, SHORT, default = 1) == 1L),
            if (linearRaw) "LinearRaw DNG requires a full-resolution, interleaved three-plane image."
            else "Only full-resolution unsigned CFA data is supported.")
        val compression = raw.integer(259, SHORT, default = UNCOMPRESSED)
        val bitsPerSample = if (linearRaw) readLinearRawDepth(raw, compression) else raw.integer(258, SHORT)
        when (compression) {
            UNCOMPRESSED -> supported(supportedUncompressedDepth(bitsPerSample),
                "Uncompressed DNG requires unsigned 8- to 16-bit samples.")
            LOSSLESS_JPEG -> {
                supported(version >= MIN_STANDARD_JPEG_DNG_VERSION,
                    "DNG versions before 1.1 require a different lossless JPEG decoder.")
                supported(bitsPerSample in 8L..16L, "Lossless JPEG DNG sample depth must be from 8 to 16 bits.")
                supported(!raw.has(347), "Separate DNG JPEG tables are unsupported.")
            }
            else -> throw Unsupported("Unsupported DNG sensor compression: " + compression + ".")
        }
        supported(raw.integer(266, SHORT, default = 1) == 1L && raw.integer(317, SHORT, default = 1) == 1L,
            "The DNG sample order is unsupported.")
        val deferred = intArrayOf(338, 51_125)
        supported(deferred.none(raw::has), "DNG extra samples and these opcodes are unsupported.")
        val width = raw.integer(256, shortOrLong)
        val height = raw.integer(257, shortOrLong)
        supported(width in 2L..MAX_EDGE.toLong() && height in 2L..MAX_EDGE.toLong() &&
            width * height <= MAX_PIXELS, "DNG dimensions exceed the supported sensor range.")
        val rowInterleave = raw.integer(ROW_INTERLEAVE_FACTOR, shortOrLong, default = 1)
        val columnInterleave = raw.integer(COLUMN_INTERLEAVE_FACTOR, shortOrLong, default = 1)
        valid(rowInterleave in 1..height && columnInterleave in 1..width,
            "A DNG interleave factor must fit its sensor dimension.")
        supported(rowInterleave == 1L || backward >= MIN_ROW_INTERLEAVE_BACKWARD,
            "DNG row interleaving requires backward version 1.2.0.0 or later.")
        supported(columnInterleave == 1L || backward >= MIN_COLUMN_INTERLEAVE_BACKWARD,
            "DNG column interleaving requires backward version 1.7.1.0.")

        val subTileBlocks = if (raw.has(SUB_TILE_BLOCK_SIZE)) {
            val (rows, columns) = raw.integers(SUB_TILE_BLOCK_SIZE, 2, shortOrLong)
            valid(rows > 0 && columns > 0, "DNG sub-tile block dimensions must be positive.")
            if (rows == 1L && columns == 1L) null else {
                valid(rows >= 2, "Non-default DNG sub-tile blocks require at least two rows.")
                supported(backward >= MIN_SUB_TILE_BACKWARD, "DNG sub-tile blocks require backward version 1.2.0.0.")
                supported(compression == UNCOMPRESSED && bitsPerSample == 16L &&
                    rowInterleave == 1L && columnInterleave == 1L,
                    "DNG sub-tile blocks require uncompressed 16-bit samples without interleaved sensor fields.")
                supported(rows <= MAX_EDGE && columns <= MAX_EDGE, "DNG sub-tile blocks exceed the supported size.")
                SubTileBlocks(rows.toInt(), columns.toInt())
            }
        } else null

        val bounds = if (raw.has(50_829)) raw.integers(50_829, 4, shortOrLong)
            else longArrayOf(0, 0, height, width)
        valid(bounds[0] in 0..height && bounds[1] in 0..width &&
            bounds[2] in bounds[0]..height && bounds[3] in bounds[1]..width &&
            bounds[2] - bounds[0] >= 2 && bounds[3] - bounds[1] >= 2, "Invalid DNG ActiveArea.")
        val active = ActiveArea(bounds[0].toInt(), bounds[1].toInt(), bounds[2].toInt(), bounds[3].toInt())
        supported(!raw.has(50_718) || raw.numbers(50_718, 2, intArrayOf(RATIONAL)).all { it == 1.0 },
            "Non-square DNG default scaling is unsupported.")
        val crop = readDefaultCrop(raw, active)
        if (linearRaw) {
            supported(rowInterleave == 1L && columnInterleave == 1L && subTileBlocks == null,
                "LinearRaw DNG interleaved fields and sub-tile blocks are unsupported.")
        }
        return Geometry(width.toInt(), height.toInt(), active, crop, compression, bitsPerSample.toInt(),
            channels, rowInterleave.toInt(), columnInterleave.toInt(), subTileBlocks)
    }

    private fun supportedUncompressedDepth(depth: Long): Boolean = depth in 8L..16L

    private fun readLinearRawDepth(raw: Directory, compression: Long): Long {
        supported(compression == UNCOMPRESSED || compression == LOSSLESS_JPEG,
            "LinearRaw DNG requires uncompressed or registered lossless JPEG storage.")
        val planes = raw.integers(258, 3, shortType)
        val depth = planes[0]
        supported((depth == 16L || compression == UNCOMPRESSED && supportedUncompressedDepth(depth)) &&
            planes.all { it == depth } &&
            (!raw.has(339) || raw.integers(339, 3, shortType).all { it == 1L }),
            "LinearRaw DNG requires equal unsigned 8- to 16-bit uncompressed planes, or 16-bit lossless JPEG planes.")
        supported(intArrayOf(33_421, 33_422, 50_710, 50_711, LINEARIZATION_TABLE,
            BLACK_LEVEL_DELTA_H, BLACK_LEVEL_DELTA_V, OPCODE_LIST_1).none(raw::has),
            "LinearRaw DNG CFA records, linearization, black-level deltas and stage-one opcodes are unsupported.")
        return depth
    }

    private fun readDefaultCrop(raw: Directory, active: ActiveArea): DefaultCrop {
        // DNG §4 records H then V before scaling. ActiveArea offsets are
        // intentionally separate from the crop origin.
        val origin = if (raw.has(DEFAULT_CROP_ORIGIN)) raw.numbers(DEFAULT_CROP_ORIGIN, 2, unsignedOrRational)
            else doubleArrayOf(0.0, 0.0)
        supported(origin.all { it == kotlin.math.floor(it) }, "Fractional DNG default crop origins are unsupported.")
        if (!raw.has(DEFAULT_CROP_SIZE)) {
            // Preserve the supported no-crop ActiveArea output. An inset origin
            // needs an explicit size; the DNG size default is the stored image size.
            supported(origin.all { it == 0.0 }, "An inset DNG default crop requires an explicit size.")
            return DefaultCrop(0, 0, active.width, active.height)
        }

        val size = raw.numbers(DEFAULT_CROP_SIZE, 2, unsignedOrRational)
        supported(size.all { it == kotlin.math.floor(it) }, "Fractional DNG default crop sizes are unsupported.")
        val (left, top) = origin
        val (width, height) = size
        valid(left >= 0.0 && top >= 0.0 && width > 0.0 && height > 0.0 &&
            left + width <= active.width && top + height <= active.height,
            "The DNG default crop is outside the supported active image.")
        supported(width >= 2.0 && height >= 2.0, "DNG default crops narrower than two pixels are unsupported.")
        return DefaultCrop(left.toInt(), top.toInt(), width.toInt(), height.toInt())
    }

    private fun readCalibration(ifd0: Directory): Calibration {
        val neutral = if (ifd0.has(50_728)) ifd0.numbers(50_728, 3, intArrayOf(SHORT, RATIONAL)) else null
        valid(neutral == null || neutral.all { it > 0 && it.isFinite() }, "Invalid DNG AsShotNeutral.")
        val xy = if (neutral == null) ifd0.optionalNumbers(50_729, 2, RATIONAL) else null
        supported(neutral != null || xy != null, "A captured DNG white balance is required.")
        val matrix = ifd0.numbers(50_721, 9, intArrayOf(SRATIONAL))
        valid(isInvertible(matrix), "Invalid DNG ColorMatrix1.")
        return Calibration(neutral, xy, matrix, ifd0.integer(50_778, SHORT, default = 0).toInt())
    }

    private fun requireLinearRawCalibration(ifd0: Directory, calibration: Calibration) {
        supported(calibration.neutral != null && DngCalibrationIlluminant.fromTag(calibration.illuminant) != null &&
            intArrayOf(COLOR_MATRIX_2, CAMERA_CALIBRATION_2, CALIBRATION_ILLUMINANT_2, FORWARD_MATRIX_2).none(ifd0::has),
            "LinearRaw DNG requires one Standard A, D50, D55 or D65 calibration with AsShotNeutral.")
    }

    private fun resolveWhiteChromaticity(calibration: Calibration, profile: ProfileTransforms): DoubleArray {
        when (val support = profile.support) {
            CalibrationSupport.Verified -> Unit
            is CalibrationSupport.Unsupported -> throw Unsupported(support.reason)
            is CalibrationSupport.Malformed -> throw Malformed(support.reason)
        }
        val xy = requireNotNull(calibration.whiteXy)
        return try {
            DngColorTransform.neutralFromWhiteXy(xy[0], xy[1], calibration.matrix.toList(),
                profile.analogBalance?.toList(), profile.activeCameraCalibration?.toList())
        } catch (error: IllegalArgumentException) {
            throw Malformed(error.message ?: "Invalid DNG AsShotWhiteXY.").also { it.initCause(error) }
        }
    }

    // Additional illuminant/calibration sets, Adobe DNG 1.7.1.0 Chapter 4.
    private val unsupportedCalibrationMatrices = intArrayOf(50_725, 50_726, 52_530, 52_531, 52_538)
    private val unsupportedCalibrationIlluminants = intArrayOf(52_529, 52_534, 52_535)
    private const val FORWARD_MATRIX_3 = 52_532
    // ICC pairs, extra and explicitly selected profiles, color/look tables and gain maps.
    private val extraProfiles = intArrayOf(50_831, 50_832, 50_833, 50_834, 50_933, 50_934)
    private val profileAdjustments = intArrayOf(
        50_937, 50_938, 50_939, 50_940, 50_981, 50_982, 51_110,
        52_537, 52_543, 52_544, 52_551
    )
    private val ifd0ProfileFields =
        intArrayOf(50_721, 50_723, 50_727, 50_728, 50_729, 50_730, 50_778, 50_879, 51_109, 52_533, 52_525,
            CAMERA_CALIBRATION_SIGNATURE, PROFILE_CALIBRATION_SIGNATURE, FORWARD_MATRIX_1, FORWARD_MATRIX_2,
            FORWARD_MATRIX_3, COLOR_MATRIX_2, CAMERA_CALIBRATION_2, CALIBRATION_ILLUMINANT_2) +
            unsupportedCalibrationMatrices + unsupportedCalibrationIlluminants + extraProfiles + profileAdjustments

    private fun inspectCalibration(
        ifd0: Directory, raw: Directory, capture: Calibration, version: Int
    ): ProfileTransforms = try {
        // ProfileGainTableMap can also be stored in the raw IFD in earlier DNG versions.
        val sensorGainTable = raw.has(52_525) || ifd0.has(52_525)
        valid(raw === ifd0 || ifd0ProfileFields.none { it != 52_525 && raw.has(it) },
            "DNG profile metadata is misplaced on the RAW IFD.")

        val analog = ifd0.optionalNumbers(50_727, 3, RATIONAL)
        valid(analog == null || analog.all { it > 0.0 }, "Invalid DNG AnalogBalance.")
        val calibration = ifd0.optionalNumbers(50_723, 9, SRATIONAL)
        valid(calibration == null || isInvertible(calibration), "Invalid DNG CameraCalibration1.")
        val cameraSignature = ifd0.calibrationSignature(CAMERA_CALIBRATION_SIGNATURE)
        val profileSignature = ifd0.calibrationSignature(PROFILE_CALIBRATION_SIGNATURE)
        val colorimetricReference = ifd0.integer(50_879, SHORT, default = 0)
        valid(colorimetricReference in 0L..2L, "Invalid DNG colorimetric reference.")
        val exposure = ifd0.optionalNumbers(50_730, 1, SRATIONAL)?.single() ?: 0.0
        // The specification lists RATIONAL. Adobe's reference profile also stores signed EV offsets.
        val exposureOffset = if (ifd0.has(51_109)) {
            ifd0.numbers(51_109, 1, intArrayOf(RATIONAL, SRATIONAL)).single()
        } else 0.0
        val exposureGain = 2.0.pow(exposure + exposureOffset)

        if (ifd0.has(50_729) && ifd0.has(50_728)) {
            ifd0.numbers(50_729, 2, intArrayOf(RATIONAL))
            throw Malformed("DNG AsShotWhiteXY conflicts with AsShotNeutral.")
        }
        val forward = ifd0.optionalNumbers(FORWARD_MATRIX_1, 9, SRATIONAL)
        valid(forward == null || version >= MIN_FORWARD_MATRIX_VERSION, "ForwardMatrix1 requires DNG 1.2 or later.")
        valid(forward == null || isInvertible(forward), "Invalid DNG ForwardMatrix1.")
        val forward2 = ifd0.optionalNumbers(FORWARD_MATRIX_2, 9, SRATIONAL)
        val color2 = ifd0.optionalNumbers(COLOR_MATRIX_2, 9, SRATIONAL)
        val calibration2 = ifd0.optionalNumbers(CAMERA_CALIBRATION_2, 9, SRATIONAL)
        val illuminant2 = if (ifd0.has(CALIBRATION_ILLUMINANT_2)) {
            ifd0.integer(CALIBRATION_ILLUMINANT_2, SHORT).toInt()
        } else null
        for (tag in unsupportedCalibrationMatrices) ifd0.optionalNumbers(tag, 9, SRATIONAL)
        ifd0.optionalNumbers(FORWARD_MATRIX_3, 9, SRATIONAL)
        if (ifd0.has(52_529)) ifd0.integer(52_529, SHORT)
        valid(capture.illuminant != 255 || ifd0.has(52_533), "DNG custom illuminant data is missing.")
        val hasDualFields = color2 != null || calibration2 != null || illuminant2 != null || forward2 != null
        val firstIlluminant = if (hasDualFields) DngCalibrationIlluminant.fromTag(capture.illuminant) else null
        val secondIlluminant = illuminant2?.let { DngCalibrationIlluminant.fromTag(it) }

        val reason = when {
            colorimetricReference != 0L -> OUTPUT_REFERRED_CALIBRATION_MESSAGE
            ifd0.has(FORWARD_MATRIX_3) -> "Alternate DNG ForwardMatrix profiles are unsupported."
            unsupportedCalibrationMatrices.any(ifd0::has) || unsupportedCalibrationIlluminants.any(ifd0::has) ->
                "More than one DNG color calibration is unsupported with reduction, custom or third-set tags."
            capture.illuminant == 255 || illuminant2 == 255 || (hasDualFields && ifd0.has(52_533)) ->
                "Custom DNG illuminants are unsupported."
            hasDualFields && (color2 == null || illuminant2 == null) ->
                if (forward2 != null) "Alternate DNG ForwardMatrix profiles are unsupported without a complete calibration."
                else "More than one DNG color calibration requires both ColorMatrix and illuminant tags."
            hasDualFields && (firstIlluminant == null || secondIlluminant == null || firstIlluminant == secondIlluminant) ->
                "More than one DNG color calibration requires distinct Standard A, D50, D55 or D65 illuminants."
            hasDualFields && version < MIN_DUAL_CALIBRATION_VERSION -> "Dual DNG calibrations require DNG 1.2 or later."
            hasDualFields && ((forward == null) != (forward2 == null)) ->
                "Dual DNG calibration requires a matched ForwardMatrix pair."
            hasDualFields && ((calibration == null) != (calibration2 == null)) ->
                "Dual DNG calibration requires a matched CameraCalibration pair."
            exposureGain !in Float.MIN_VALUE.toDouble()..Float.MAX_VALUE.toDouble() ->
                "DNG profile exposure exceeds the supported linear RGB range."
            extraProfiles.any(ifd0::has) -> "Embedded or selected DNG profiles are unsupported."
            sensorGainTable || profileAdjustments.any(ifd0::has) -> "DNG profile curves and gain tables are unsupported."
            else -> null
        }
        if (reason != null) ProfileTransforms(CalibrationSupport.Unsupported(reason))
        else {
            // Adobe DNG 1.7.1.0, Chapters 4 and 6: use identity on a signature mismatch.
            val matched = calibration?.takeIf {
                cameraSignature == profileSignature && it.indices.any { i ->
                    it[i] != if (i % 4 == 0) 1.0 else 0.0
                }
            }
            val analogBalance = analog?.takeIf { it.any { gain -> gain != 1.0 } }
            val dual = if (color2 != null) {
                val useIndividualCalibration = cameraSignature == profileSignature
                val first = DngColorTransform.CalibrationSet(capture.matrix.toList(),
                    calibration?.takeIf { useIndividualCalibration }?.toList(), forward?.toList())
                val second = DngColorTransform.CalibrationSet(color2.toList(),
                    calibration2?.takeIf { useIndividualCalibration }?.toList(), forward2?.toList())
                valid(calibration2 == null || isInvertible(calibration2), "Invalid DNG CameraCalibration2.")
                try {
                    DngColorTransform.resolveDualCalibration(first, requireNotNull(firstIlluminant),
                        second, requireNotNull(secondIlluminant), analogBalance?.toList(), capture.neutral, capture.whiteXy)
                } catch (error: IllegalArgumentException) {
                    throw Malformed(error.message ?: "Invalid dual DNG color calibration.").also { it.initCause(error) }
                }
            } else null
            ProfileTransforms(CalibrationSupport.Verified, analogBalance, matched, forward, dual, exposureGain)
        }
    } catch (error: Malformed) {
        ProfileTransforms(CalibrationSupport.Malformed(error.message ?: "Invalid optional DNG profile metadata."))
    }

    private fun isInvertible(matrix: DoubleArray): Boolean {
        val determinant =
            matrix[0] * (matrix[4] * matrix[8] - matrix[5] * matrix[7]) -
            matrix[1] * (matrix[3] * matrix[8] - matrix[5] * matrix[6]) +
            matrix[2] * (matrix[3] * matrix[7] - matrix[4] * matrix[6])
        return determinant.isFinite() && determinant != 0.0
    }

    private fun readBayer(raw: Directory): BayerPattern {
        val dims = raw.integers(33_421, 2, shortType)
        if (!dims.contentEquals(longArrayOf(2, 2)) || raw.integer(50_711, SHORT, default = 1) != 1L) {
            throw Unsupported("Only rectangular 2 by 2 CFA is supported.", Unsupported.Reason.CFA_LAYOUT)
        }
        val byteType = intArrayOf(BYTE)
        supported(!raw.has(50_710) ||
            raw.integers(50_710, 3, byteType).contentEquals(longArrayOf(0, 1, 2)),
            "Only standard RGB CFA plane order is supported.")
        return BayerPattern.fromIndices(raw.integers(33_422, 4, byteType))
            ?: throw Unsupported("The CFA pattern is not RGB Bayer.")
    }

    private fun readSensorSamples(
        tiff: Tiff,
        raw: Directory,
        geometry: Geometry,
        checkActive: () -> Unit
    ): SensorSamples {
        val tiled = raw.has(322) || raw.has(323) || raw.has(324) || raw.has(325)
        val physical = if (tiled) {
            valid(!raw.has(273) && !raw.has(278) && !raw.has(279), "DNG mixes tile and strip tags.")
            readTiles(tiff, raw, geometry, checkActive)
        } else {
            supported(geometry.subTileBlocks == null, "DNG sub-tile blocks require tiled storage.")
            readStrips(tiff, raw, geometry, checkActive)
        }
        val xOrder = interleaveOrder(geometry.width, geometry.columnInterleave, checkActive)
        val yOrder = interleaveOrder(geometry.height, geometry.rowInterleave, checkActive)
        if (xOrder == null && yOrder == null) return physical
        // Storage groups full sensor coordinates by field, independently of strip/tile boundaries.
        // The Frame still sees logical coordinates for CFA, black levels, GainMap and crop.
        return SensorSamples { x, y, plane -> physical.read(xOrder?.get(x) ?: x, yOrder?.get(y) ?: y, plane) }
    }

    private fun interleaveOrder(length: Int, fields: Int, checkActive: () -> Unit): IntArray? {
        if (fields == 1 || fields == length) return null
        val quotient = length / fields
        val remainder = length % fields
        return IntArray(length) { logical ->
            if (logical % 64 == 0) checkActive()
            val field = logical % fields
            // Earlier fields own one additional sample when the dimension is uneven.
            field * quotient + minOf(field, remainder) + logical / fields
        }
    }

    private fun readStrips(tiff: Tiff, raw: Directory, geometry: Geometry, checkActive: () -> Unit): SensorSamples {
        val declared = raw.integer(278, shortOrLong, default = 0xffff_ffffL)
        valid(declared > 0, "DNG RowsPerStrip must be positive.")
        val rows = minOf(declared, geometry.height.toLong()).toInt()
        val count = (geometry.height + rows - 1) / rows
        val offsets = raw.integers(273, count, shortOrLong)
        val lengths = raw.integers(279, count, shortOrLong)
        val heights = IntArray(count) { minOf(rows, geometry.height - it * rows) }
        val samples = readBlocks(tiff, geometry, offsets, lengths, geometry.width, heights, "strip", checkActive)
        return SensorSamples { x, y, plane ->
            val pixel = (y % rows) * geometry.width + x
            samples.read(y / rows, pixel * geometry.samplesPerPixel + plane)
        }
    }

    private fun readTiles(tiff: Tiff, raw: Directory, geometry: Geometry, checkActive: () -> Unit): SensorSamples {
        val tileWidth = raw.integer(322, shortOrLong)
        val tileHeight = raw.integer(323, shortOrLong)
        valid(tileWidth > 0 && tileHeight > 0 && tileWidth % 16 == 0L && tileHeight % 16 == 0L,
            "DNG tile dimensions must be positive multiples of 16.")
        supported(tileWidth <= MAX_EDGE && tileHeight <= MAX_EDGE, "DNG tile dimensions exceed the supported range.")
        val width = tileWidth.toInt()
        val height = tileHeight.toInt()
        val blocks = geometry.subTileBlocks
        if (blocks != null) {
            valid(width % blocks.columns == 0 && height % blocks.rows == 0,
                "DNG sub-tile blocks must divide the padded tile dimensions.")
        }
        val across = (geometry.width + width - 1) / width
        val down = (geometry.height + height - 1) / height
        val count = across * down
        supported(tileWidth * tileHeight * count <= MAX_PIXELS, "DNG padded sensor tiles exceed the sample limit.")
        val offsets = raw.integers(324, count, longType)
        val lengths = raw.integers(325, count, shortOrLong)
        val samples = readBlocks(tiff, geometry, offsets, lengths, width, IntArray(count) { height }, "tile", checkActive)
        if (blocks != null) {
            // Adobe DNG 1.7.1, SubTileBlockSize: the blocks and the samples inside each use row-scan order.
            return SensorSamples { x, y, _ ->
                val tile = (y / height) * across + x / width
                samples.read(tile, blocks.sampleIndex(x % width, y % height, width))
            }
        }
        return SensorSamples { x, y, plane ->
            val tile = (y / height) * across + x / width
            val pixel = (y % height) * width + x % width
            samples.read(tile, pixel * geometry.samplesPerPixel + plane)
        }
    }

    private fun readBlocks(
        tiff: Tiff,
        geometry: Geometry,
        offsets: LongArray,
        lengths: LongArray,
        width: Int,
        heights: IntArray,
        kind: String,
        checkActive: () -> Unit
    ): BlockSamples {
        val bits = geometry.bitsPerSample
        val samplesPerRow = width * geometry.samplesPerPixel
        val rowBytes = (samplesPerRow * bits + 7) / 8
        val ranges = IntArray(offsets.size) { index ->
            checkActive()
            if (geometry.compression == UNCOMPRESSED) {
                valid(lengths[index] == heights[index].toLong() * rowBytes, "DNG $kind byte count is incorrect.")
            }
            tiff.reserve(offsets[index], lengths[index], "raw $kind")
        }
        if (geometry.compression == UNCOMPRESSED) {
            if (bits == 16) return BlockSamples { block, index -> tiff.u16(ranges[block] + index * 2) }
            return BlockSamples { block, index ->
                val row = ranges[block] + index / samplesPerRow * rowBytes
                tiff.packedSample(row, index % samplesPerRow, bits)
            }
        }
        val decoded = Array(offsets.size) { index ->
            tiff.decodeLosslessBlock(
                ranges[index], lengths[index].toInt(), width, heights[index], geometry.bitsPerSample,
                geometry.samplesPerPixel, checkActive
            )
        }
        return BlockSamples { block, index -> decoded[block][index].toInt() and 65_535 }
    }

    private fun readRawDirectory(tiff: Tiff, root: Directory, version: Int, checkActive: () -> Unit): Directory {
        val children = if (root.has(SUB_IFDS)) {
            val count = root.count(SUB_IFDS)
            supported(count <= MAX_SUB_IFDS.toLong(), "DNG exceeds the supported SubIFD count.")
            root.integers(SUB_IFDS, count.toInt(), longOrIfd).map { offset ->
                tiff.directory(offset, checkActive).also { child ->
                    supported(child.next == 0L && !child.has(SUB_IFDS), "Nested or chained DNG SubIFDs are unsupported.")
                }
            }
        } else emptyList()

        // Adobe DNG 1.7.1, SubIFD Trees: the full-resolution image uses NewSubFileType 0.
        var raw: Directory? = null
        for (directory in listOf(root) + children) {
            val photometric = directory.integer(262, SHORT)
            val role = directory.integer(254, LONG, default = 0)
            if (role == 0L && (photometric == CFA || photometric == LINEAR_RAW)) {
                valid(raw == null, "DNG contains multiple full-resolution raw IFDs.")
                raw = directory
            } else {
                val preview = role == 1L || role == ALTERNATE_PREVIEW && version >= MIN_ALTERNATE_PREVIEW_VERSION
                supported(preview && (photometric == 1L || photometric == 2L || photometric == 6L),
                    "DNG contains an unsupported image directory.")
                reservePreview(tiff, directory, checkActive)
            }
        }
        return raw ?: throw Unsupported("DNG must contain a full-resolution CFA or LinearRaw IFD.")
    }

    private fun reservePreview(tiff: Tiff, preview: Directory, checkActive: () -> Unit) {
        if (preview.has(273) || preview.has(279)) {
            val count = preview.count(273)
            supported(count in 1L..MAX_EDGE.toLong(), "The embedded preview exceeds the supported strip count.")
            val offsets = preview.integers(273, count.toInt(), shortOrLong)
            val lengths = preview.integers(279, count.toInt(), shortOrLong)
            for (i in offsets.indices) {
                checkActive()
                tiff.reserve(offsets[i], lengths[i], "preview strip")
            }
        } else {
            supported(preview.has(513) && preview.has(514), "Embedded preview layout is unsupported.")
            tiff.reserve(preview.integer(513, LONG), preview.integer(514, LONG), "preview image")
        }
    }

    private fun version(root: Directory, tag: Int): Int = root.integers(tag, 4, intArrayOf(BYTE))
        .fold(0) { packed, v -> (packed shl 8) or v.toInt() }

    private fun displayVersion(value: Int): String =
        (3 downTo 0).joinToString(".") { (value ushr (it * 8) and 255).toString() }

    fun readEmbeddedXmp(source: File, checkActive: () -> Unit): ByteArray? =
        catalogDirectory(source, checkActive)
            .metadataPacket(XMP, RegularCatalogXmp.MAX_BYTES, intArrayOf(BYTE, UNDEFINED))?.bytes

    fun readEmbeddedIptc(source: File, checkActive: () -> Unit): RegularJpegIptc.Inspection {
        val packet = catalogDirectory(source, checkActive)
            .metadataPacket(IPTC, RegularJpegIptc.MAX_PACKET_BYTES, intArrayOf(BYTE, UNDEFINED, LONG))
            ?: return RegularJpegIptc.Inspection(null)
        if (packet.type != LONG) return RegularJpegIptc.readDatasets(packet.bytes, checkActive)

        // Some legacy TIFF writers reversed each LONG word in an IIM packet.
        // Try their order only if the complete packet fails in its stored order.
        val bytes = packet.bytes
        return try {
            RegularJpegIptc.readDatasets(bytes, allowTrailingPadding = true, checkActive = checkActive)
        } catch (storedOrder: RegularJpegIptc.Malformed) {
            val words = ByteBuffer.wrap(bytes)
            while (words.hasRemaining()) {
                val offset = words.position()
                words.putInt(offset, Integer.reverseBytes(words.int))
            }
            try {
                RegularJpegIptc.readDatasets(bytes, allowTrailingPadding = true, checkActive = checkActive)
            } catch (_: RegularJpegIptc.Malformed) {
                throw storedOrder
            }
        }
    }

    private fun catalogDirectory(source: File, checkActive: () -> Unit): Directory {
        val length = source.length()
        valid(length >= 8, "Truncated TIFF header.")
        supported(length <= MAX_SOURCE_BYTES, "DNG exceeds the supported input byte limit.")
        checkActive()
        val bytes = ByteArray(length.toInt())
        DataInputStream(source.inputStream()).use { it.readFully(bytes) }
        val tiff = Tiff(bytes)
        val root = tiff.directory(tiff.u32(4), checkActive)
        valid(version(root, 50_706) ushr 24 == 1, "Invalid DNG version.")
        return root
    }

    private data class MetadataPacket(val bytes: ByteArray, val type: Int)

    private data class Field(val type: Int, val count: Long, val offset: Int, val elementBytes: Int)

    private class Directory(private val tiff: Tiff, private val fields: Map<Int, Field>, val next: Long) {
        fun has(tag: Int): Boolean = tag in fields
        fun count(tag: Int): Long = field(tag).count

        fun metadataPacket(tag: Int, maxBytes: Int, types: IntArray): MetadataPacket? {
            val field = fields[tag] ?: return null
            valid(field.type in types, "Invalid DNG metadata field type for tag " + tag + ".")
            val length = field.count * field.elementBytes
            supported(length <= maxBytes, "The DNG metadata packet exceeds the supported byte limit.")
            return MetadataPacket(tiff.copyFieldBytes(field), field.type)
        }

        fun undefined(tag: Int, maxBytes: Int): ByteArray {
            val field = field(tag)
            valid(field.type == UNDEFINED, "DNG opcode data must be an UNDEFINED TIFF field.")
            supported(field.count <= maxBytes, "The DNG opcode list exceeds the supported byte limit.")
            return tiff.copyFieldBytes(field)
        }

        fun ascii(tag: Int): String {
            val field = field(tag)
            valid(field.type == 2 && field.count in 2L..256L, "Invalid DNG ASCII field.")
            return tiff.ascii(field)
        }

        fun integer(tag: Int, type: Int, default: Long? = null): Long =
            integer(tag, intArrayOf(type), default)

        fun integer(tag: Int, types: IntArray, default: Long? = null): Long =
            if (!has(tag) && default != null) default else integers(tag, 1, types).single()

        fun unsignedShortTable(tag: Int, maxCount: Int, checkActive: () -> Unit): ShortArray {
            val field = field(tag)
            valid(field.type == SHORT, "DNG LinearizationTable must contain unsigned SHORT values.")
            supported(field.count in 1L..maxCount.toLong(), "DNG LinearizationTable exceeds the supported range.")
            return ShortArray(field.count.toInt()) { index ->
                if (index % 256 == 0) checkActive()
                tiff.u16(field.offset + index * 2).toShort()
            }
        }

        fun signedRationalAxis(tag: Int, count: Int, checkActive: () -> Unit): DoubleArray? {
            if (!has(tag)) return null
            val field = checkedField(tag, count, intArrayOf(SRATIONAL))
            return DoubleArray(count) { index ->
                if (index % 128 == 0) checkActive()
                tiff.rational(field, index)
            }
        }

        fun integers(tag: Int, count: Int, types: IntArray): LongArray {
            val field = checkedField(tag, count, types)
            return LongArray(count) { tiff.unsigned(field, it) }
        }

        fun calibrationSignature(tag: Int): String {
            val signature = fields[tag] ?: return ""
            valid(signature.type == ASCII || signature.type == BYTE, "Invalid DNG calibration signature type.")
            valid(signature.count in 1L..MAX_CALIBRATION_SIGNATURE_BYTES.toLong(),
                "DNG calibration signature exceeds its supported size.")
            return tiff.calibrationSignature(signature)
        }

        fun optionalNumbers(tag: Int, count: Int, type: Int): DoubleArray? =
            if (has(tag)) numbers(tag, count, intArrayOf(type)) else null

        fun numbers(tag: Int, count: Int, types: IntArray): DoubleArray {
            val field = checkedField(tag, count, types)
            return DoubleArray(count) { i ->
                if (field.type == RATIONAL || field.type == SRATIONAL) tiff.rational(field, i)
                else tiff.unsigned(field, i).toDouble()
            }
        }

        private fun field(tag: Int): Field = fields[tag] ?: throw Malformed("Missing DNG tag " + tag + ".")

        private fun checkedField(tag: Int, count: Int, types: IntArray): Field = field(tag).also {
            valid(it.count == count.toLong() && it.type in types, "Invalid DNG tag type or count: " + tag + ".")
        }
    }

    private class Tiff(private val bytes: ByteArray) {
        val order = when {
            bytes[0].toInt() == 0x49 && bytes[1].toInt() == 0x49 -> ByteOrder.LITTLE_ENDIAN
            bytes[0].toInt() == 0x4d && bytes[1].toInt() == 0x4d -> ByteOrder.BIG_ENDIAN
            else -> throw Malformed("Invalid TIFF byte order.")
        }
        private val input = ByteBuffer.wrap(bytes).order(order)
        private val ranges = TreeMap<Int, Int>().apply { put(0, 8) }

        init {
            supported(u16(2) != 43, "BigTIFF DNG is unsupported.")
            valid(u16(2) == 42, "Invalid classic TIFF magic.")
        }

        fun copyFieldBytes(field: Field): ByteArray =
            bytes.copyOfRange(field.offset, field.offset + field.count.toInt() * field.elementBytes)

        fun u16(offset: Int): Int = input.getShort(offset).toInt() and 65_535
        fun u32(offset: Int): Long = input.getInt(offset).toLong() and 0xffff_ffffL

        // DNG 1.7.1.0, BitsPerSample: packed depths use MSB-first FillOrder 1
        // independently of TIFF field endianness. TIFF starts each scanline on a byte.
        fun packedSample(rowOffset: Int, sample: Int, bits: Int): Int {
            val firstBit = sample * bits
            val from = rowOffset + firstBit / 8
            val usedBits = firstBit % 8 + bits
            val bytesNeeded = (usedBits + 7) / 8
            var word = 0
            for (index in 0 until bytesNeeded) {
                word = (word shl 8) or (bytes[from + index].toInt() and 255)
            }
            return (word ushr (bytesNeeded * 8 - usedBits)) and ((1 shl bits) - 1)
        }

        fun decodeLosslessBlock(
            offset: Int, length: Int, width: Int, rows: Int, bitsPerSample: Int, samplesPerPixel: Int,
            checkActive: () -> Unit
        ): ShortArray = if (samplesPerPixel == 3) {
            DngLosslessJpeg.decodeLinearRawBlock(bytes, offset, length, width, rows, checkActive)
        } else {
            DngLosslessJpeg.decodeStrip(bytes, offset, length, width, rows, bitsPerSample, checkActive = checkActive)
        }

        fun directory(offset: Long, checkActive: () -> Unit): Directory {
            checkActive()
            valid(offset >= 8 && offset % 2 == 0L, "Invalid TIFF IFD offset.")
            val start = position(offset, 2, "IFD header")
            val count = u16(start)
            supported(count > 0 && count <= MAX_IFD_ENTRIES, "DNG IFD entry count exceeds the supported range.")
            reserve(offset, 2L + count * 12L + 4L, "IFD")
            val fields = LinkedHashMap<Int, Field>()
            var previous = -1
            repeat(count) { index ->
                checkActive()
                val entry = start + 2 + index * 12
                val tag = u16(entry)
                valid(tag > previous, "Duplicate or out-of-order TIFF tags.")
                previous = tag
                val type = u16(entry + 2)
                val values = u32(entry + 4)
                val elementBytes = when (type) {
                    1, 2, 6, 7 -> 1
                    3, 8 -> 2
                    4, 9, 11, 13 -> 4
                    5, 10, 12 -> 8
                    else -> throw Unsupported("Unsupported TIFF field type: " + type + ".")
                }
                val length = values * elementBytes
                valid(values > 0 && length <= input.capacity(), "Invalid TIFF field value count.")
                val data = if (length <= 4L) entry + 8 else {
                    val address = u32(entry + 8)
                    valid(address % 2L == 0L, "Unaligned TIFF field value offset.")
                    reserve(address, length, "field " + tag)
                }
                fields[tag] = Field(type, values, data, elementBytes)
            }
            return Directory(this, fields, u32(start + 2 + count * 12))
        }

        fun reserve(start: Long, length: Long, label: String): Int {
            val offset = position(start, length, label)
            val end = offset + length.toInt()
            valid((ranges.floorEntry(offset)?.value ?: 0) <= offset &&
                (ranges.ceilingKey(offset) ?: input.capacity()) >= end, "TIFF ranges overlap in " + label + ".")
            ranges[offset] = end
            return offset
        }

        private fun position(start: Long, length: Long, label: String): Int {
            valid(start >= 0 && length > 0 && start <= input.capacity().toLong() - length,
                "TIFF range exceeds the source in " + label + ".")
            return start.toInt()
        }

        fun ascii(field: Field): String {
            val count = field.count.toInt()
            valid(input.get(field.offset + count - 1).toInt() == 0, "Unterminated DNG ASCII field.")
            return buildString(count - 1) {
                for (i in 0 until count - 1) {
                    val value = input.get(field.offset + i).toInt()
                    valid(value in 32..126, "DNG camera model must be ASCII.")
                    append(value.toChar())
                }
            }
        }

        fun calibrationSignature(field: Field): String {
            val end = field.offset + field.count.toInt() - 1
            valid(input.get(end).toInt() == 0 && (field.offset until end).none { input.get(it).toInt() == 0 },
                "Invalid DNG calibration signature termination.")
            val slice = input.asReadOnlyBuffer()
            slice.position(field.offset)
            slice.limit(end)
            return try {
                Charsets.UTF_8.newDecoder().decode(slice).toString()
            } catch (_: CharacterCodingException) {
                throw Malformed("Invalid UTF-8 DNG calibration signature.")
            }
        }

        fun unsigned(field: Field, index: Int): Long {
            val offset = field.offset + index * field.elementBytes
            return when (field.type) {
                BYTE -> input.get(offset).toLong() and 255
                SHORT -> u16(offset).toLong()
                LONG, IFD -> u32(offset)
                else -> error("Expected an unsigned TIFF field.")
            }
        }

        fun rational(field: Field, index: Int): Double {
            val offset = field.offset + index * field.elementBytes
            val numerator = if (field.type == SRATIONAL) input.getInt(offset).toLong() else u32(offset)
            val denominator = if (field.type == SRATIONAL) input.getInt(offset + 4).toLong() else u32(offset + 4)
            valid(denominator != 0L, "Invalid TIFF rational denominator.")
            return numerator.toDouble() / denominator
        }
    }

    private fun valid(condition: Boolean, message: String) {
        if (!condition) throw Malformed(message)
    }

    private fun supported(condition: Boolean, message: String) {
        if (!condition) throw Unsupported(message)
    }
}
