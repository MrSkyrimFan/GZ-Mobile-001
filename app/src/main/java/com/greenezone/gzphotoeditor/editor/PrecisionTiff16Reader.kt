package com.greenezone.gzphotoeditor.editor

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.TreeMap
import java.util.zip.DataFormatException
import java.util.zip.Inflater
import kotlin.math.pow

/** Strict single-image classic TIFF RGB/RGBA, with native unsigned samples and a verified working profile. */
internal object PrecisionTiff16Reader {
    const val MAX_SOURCE_BYTES = PrecisionPng16.MAX_SOURCE_BYTES
    private const val MAX_IFD_ENTRIES = 64
    private const val READ_BLOCK_BYTES = 16 * 1024
    private const val MAX_TEXT_BYTES = 4 * 1024
    private const val XMP_PACKET = 700
    private const val IPTC_PACKET = 33_723
    private const val ICC_PROFILE = 34_675
    private const val BYTE = 1
    private const val ASCII = 2
    private const val SHORT = 3
    private const val LONG = 4
    private const val RATIONAL = 5
    private const val UNDEFINED = 7
    private const val MAX_SAMPLE = 65_535
    private const val ASSOCIATED_ALPHA = 1L
    private const val UNASSOCIATED_ALPHA = 2L
    private const val UNCOMPRESSED = 1L
    private const val TIFF_LZW = 5L
    private const val ADOBE_DEFLATE = 8L
    private const val PACK_BITS = 32_773L
    private const val LEGACY_DEFLATE = 32_946L
    private const val PREDICTOR_NONE = 1L
    private const val PREDICTOR_HORIZONTAL = 2L
    private const val TILE_WIDTH = 322
    private const val TILE_HEIGHT = 323
    private const val TILE_OFFSETS = 324
    private const val TILE_BYTE_COUNTS = 325
    private val tileFields = setOf(TILE_WIDTH, TILE_HEIGHT, TILE_OFFSETS, TILE_BYTE_COUNTS)

    private val textFields = setOf(269, 270, 271, 272, 305, 306, 315, 33_432)
    private val fields = setOf(
        254, 255, 256, 257, 258, 259, 262, 266, 273, 274, 277, 278, 279, 282, 283, 284, 296,
        317, 338, 339, XMP_PACKET, IPTC_PACKET, ICC_PROFILE
    ) + textFields + tileFields

    class Malformed(message: String) : IOException(message)
    class Unsupported(message: String) : IOException(message)
    internal class AssignmentRequired(val identity: RegularPrecisionSource.Identity) :
        IOException("This TIFF has no ICC profile.")

    data class Info(
        val width: Int,
        val height: Int,
        val hasAlpha: Boolean,
        val colorSpace: PrecisionTiff16.ColorSpace
    )

    /** Owns verified TIFF samples and the identity of the encoded original. */
    class Frame private constructor(
        val info: Info,
        val identity: RegularPrecisionSource.Identity,
        private val input: ByteBuffer,
        private val blocks: ImageBlocks,
        private val blockOffsets: IntArray,
        private val orientation: TiffOrientation,
        private val associatedAlpha: Boolean
    ) {
        private val channels = if (info.hasAlpha) 4 else 3
        private val samplesPerRow = info.width * channels

        /** Returns the oriented encoded sample in the original TIFF storage convention. */
        fun sample(x: Int, y: Int, channel: Int): Int {
            require(x in 0 until info.width && y in 0 until info.height && channel in 0 until channels) {
                "Invalid TIFF sample position."
            }
            val storedX = orientation.firstX(y) + x * orientation.stepX
            val storedY = orientation.firstY(y) + x * orientation.stepY
            return storedSample(blockIndex(storedX, storedY), offsetInBlock(storedX, storedY), channel)
        }

        /** Emits a complete row in the embedded linear working gamut, preserving straight alpha. */
        fun writeLinearRgbRow(y: Int, destination: FloatArray, cancelCheck: () -> Unit = {}) {
            require(y in 0 until info.height && destination.size >= samplesPerRow) {
                "Invalid TIFF row destination."
            }
            cancelCheck()
            val row = FloatArray(samplesPerRow)
            val firstX = orientation.firstX(y)
            val firstY = orientation.firstY(y)
            val firstBlock = blockIndex(firstX, firstY)
            val firstOffset = offsetInBlock(firstX, firstY)
            val byteStep = orientation.stepX * blocks.pixelBytes
            val contiguous = orientation.stepY == 0 && blocks.across == 1
            for (x in 0 until info.width) {
                if (x % 64 == 0) cancelCheck()
                val outputOffset = x * channels
                val storedX = firstX + x * orientation.stepX
                val storedY = firstY + x * orientation.stepY
                val block = if (contiguous) firstBlock else blockIndex(storedX, storedY)
                val offset = if (contiguous) firstOffset + x * byteStep else offsetInBlock(storedX, storedY)
                val alpha = if (info.hasAlpha) storedSample(block, offset, 3) else MAX_SAMPLE
                // TIFF associated alpha multiplies encoded color components before storage.
                val denominator = if (associatedAlpha) alpha else MAX_SAMPLE
                for (channel in 0..2) {
                    val encoded = if (denominator == 0) 0.0
                        else storedSample(block, offset, channel) / denominator.toDouble()
                    val linear = if (encoded <= .04045) encoded / 12.92
                        else ((encoded + .055) / 1.055).pow(2.4)
                    row[outputOffset + channel] = linear.toFloat()
                }
                if (info.hasAlpha) {
                    row[outputOffset + 3] = alpha / MAX_SAMPLE.toFloat()
                }
            }
            cancelCheck()
            row.copyInto(destination)
        }

        private fun blockIndex(x: Int, y: Int): Int =
            (y / blocks.height) * blocks.across + x / blocks.width

        private fun offsetInBlock(x: Int, y: Int): Int =
            ((y % blocks.height) * blocks.width + x % blocks.width) * blocks.pixelBytes

        private fun storedSample(block: Int, offset: Int, channel: Int): Int =
            if (blocks.planar) input.u16(blockOffsets[channel * blocks.perPlane + block] + offset)
            else input.u16(blockOffsets[block] + offset + channel * 2)

        companion object {
            internal fun read(
                source: InputStream, cancelCheck: () -> Unit,
                assignment: RegularWorkingProfile? = null, inspectUntagged: Boolean = false
            ): Frame {
                val bytes = capture(source, cancelCheck)
                val file = Directory(bytes.size) { start, length -> bytes.copyOfRange(start, start + length) }
                val layout = file.readLayout(cancelCheck)
                val embedded = layout.embeddedProfile
                if (embedded != null && assignment != null) {
                    throw Unsupported("A profile can only be assigned to a TIFF without an ICC profile.")
                }
                if (embedded == null && assignment == null && !inspectUntagged) {
                    throw Unsupported("TIFF must contain an RGB working ICC profile.")
                }
                cancelCheck()
                val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
                cancelCheck()
                val hex = "0123456789abcdef"
                val sha256 = buildString(64) {
                    for (byte in digest) {
                        val value = byte.toInt() and 255
                        append(hex[value ushr 4])
                        append(hex[value and 15])
                    }
                }
                val orientation = layout.orientation
                val identity = RegularPrecisionSource.Identity(
                    sha256, bytes.size.toLong(), orientation.width, orientation.height, assignment
                )
                val pixels = decodeBlocks(bytes, file.order, layout, cancelCheck)
                val color = embedded ?: assignment?.space ?: throw AssignmentRequired(identity)
                val info = Info(orientation.width, orientation.height, layout.hasAlpha, color)
                return Frame(info, identity, pixels.buffer, layout.blocks, pixels.offsets, orientation,
                    layout.associatedAlpha)
            }
        }
    }

    /**
     * Reads one borrowed stream through EOF. TIFF gaps and unreferenced bytes are part of the
     * identity. Referenced metadata and image block ranges must be valid and cannot overlap.
     */
    fun read(source: InputStream, cancelCheck: () -> Unit = {}): Frame = Frame.read(source, cancelCheck)

    /** Reads an Adobe XMP packet from the primary IFD of a verified classic TIFF16 original. */
    fun readEmbeddedXmp(source: File, cancelCheck: () -> Unit = {}): ByteArray? =
        readEmbeddedCatalogPacket(source, XMP_PACKET, RegularCatalogXmp.MAX_BYTES, cancelCheck)

    fun readEmbeddedIptc(source: File, cancelCheck: () -> Unit = {}): ByteArray? =
        readEmbeddedCatalogPacket(source, IPTC_PACKET, RegularJpegIptc.MAX_PACKET_BYTES, cancelCheck)

    private fun readEmbeddedCatalogPacket(
        source: File, tag: Int, maxBytes: Int, cancelCheck: () -> Unit
    ): ByteArray? = RandomAccessFile(source, "r").use { input ->
        cancelCheck()
        val length = input.length()
        supported(length <= MAX_SOURCE_BYTES, "TIFF exceeds the supported input byte limit.")
        val directory = Directory(length.toInt()) { start, count ->
            input.seek(start.toLong())
            ByteArray(count).also(input::readFully)
        }
        directory.readCatalogPacket(tag, maxBytes, cancelCheck)
    }

    private fun capture(source: InputStream, cancelCheck: () -> Unit): ByteArray {
        cancelCheck()
        var buffer = ByteArray(READ_BLOCK_BYTES)
        val scratch = ByteArray(READ_BLOCK_BYTES)
        var length = 0
        while (length < MAX_SOURCE_BYTES) {
            cancelCheck()
            if (length == buffer.size) buffer = buffer.copyOf(minOf(buffer.size * 2, MAX_SOURCE_BYTES))
            val requested = minOf(READ_BLOCK_BYTES, buffer.size - length)
            val count = source.read(scratch, 0, requested)
            if (count == -1) break
            if (count !in 0..requested) throw IOException("Invalid read from the TIFF source stream.")
            if (count == 0) {
                val byte = source.read()
                if (byte == -1) break
                buffer[length++] = byte.toByte()
            } else {
                scratch.copyInto(buffer, length, endIndex = count)
                length += count
            }
        }
        cancelCheck()
        if (length == MAX_SOURCE_BYTES && source.read() != -1) {
            throw Unsupported("TIFF exceeds the supported input byte limit.")
        }
        cancelCheck()
        return if (length == buffer.size) buffer else buffer.copyOf(length)
    }

    private data class ImageBlock(val offset: Int, val length: Int, val rows: Int)

    private data class ImageBlocks(
        val width: Int,
        val height: Int,
        val across: Int,
        val perPlane: Int,
        val planar: Boolean,
        val pixelBytes: Int,
        val entries: List<ImageBlock>,
        val label: String
    )

    private enum class Compression { UNCOMPRESSED, LZW, DEFLATE, PACK_BITS }

    private data class Layout(
        val orientation: TiffOrientation, val hasAlpha: Boolean, val embeddedProfile: PrecisionTiff16.ColorSpace?,
        val blocks: ImageBlocks, val compression: Compression, val horizontalPredictor: Boolean,
        val associatedAlpha: Boolean, val xmp: Field?, val iptc: Field?
    )

    private data class DecodedBlocks(val buffer: ByteBuffer, val offsets: IntArray)

    private fun decodeBlocks(
        source: ByteArray, order: ByteOrder, layout: Layout, checkActive: () -> Unit
    ): DecodedBlocks {
        val blocks = layout.blocks
        if (layout.compression == Compression.UNCOMPRESSED) {
            return DecodedBlocks(ByteBuffer.wrap(source).order(order),
                IntArray(blocks.entries.size) { blocks.entries[it].offset })
        }
        val pixelBytes = blocks.pixelBytes
        val rowBytes = blocks.width * pixelBytes
        val expanded = ByteArray(blocks.entries.sumOf { it.rows * rowBytes })
        val buffer = ByteBuffer.wrap(expanded).order(order)
        val offsets = IntArray(blocks.entries.size)
        val trailer = ByteArray(1)
        val inflater = if (layout.compression == Compression.DEFLATE) Inflater() else null
        val lzw = if (layout.compression == Compression.LZW) TiffLzw() else null
        var offset = 0
        try {
            for ((index, block) in blocks.entries.withIndex()) {
                val end = offset + block.rows * rowBytes
                offsets[index] = offset
                if (layout.compression == Compression.PACK_BITS) {
                    decodePackBits(source, block, expanded, offset, rowBytes, checkActive)
                } else if (inflater == null) {
                    requireNotNull(lzw).decode(source, block.offset, block.length, expanded, offset,
                        end - offset, checkActive)
                } else {
                    inflater.reset()
                    inflater.setInput(source, block.offset, block.length)
                    var cursor = offset
                    while (cursor < end) {
                        checkActive()
                        val count = inflater.inflate(expanded, cursor, minOf(READ_BLOCK_BYTES, end - cursor))
                        valid(count > 0, "Incomplete TIFF Deflate ${blocks.label}.")
                        cursor += count
                    }
                    if (!inflater.finished()) {
                        valid(inflater.inflate(trailer) == 0 && inflater.finished(),
                            "TIFF Deflate ${blocks.label} did not end at the declared sample count.")
                    }
                    valid(inflater.remaining == 0, "Unexpected bytes after a TIFF Deflate ${blocks.label}.")
                }
                if (layout.horizontalPredictor) {
                    for (start in offset until end step rowBytes) {
                        checkActive()
                        for (sample in start + pixelBytes until start + rowBytes step 2) {
                            val restored = buffer.u16(sample) + buffer.u16(sample - pixelBytes)
                            buffer.putShort(sample, restored.toShort())
                        }
                    }
                }
                offset = end
            }
        } catch (error: DataFormatException) {
            throw Malformed("Invalid TIFF Deflate data.").also { it.initCause(error) }
        } finally {
            inflater?.end()
        }
        checkActive()
        return DecodedBlocks(buffer, offsets)
    }

    private fun decodePackBits(
        source: ByteArray, block: ImageBlock, destination: ByteArray, offset: Int, rowBytes: Int,
        checkActive: () -> Unit
    ) {
        var readAt = block.offset
        val sourceEnd = block.offset + block.length
        var writeAt = offset
        // TIFF 6.0 §9 encodes each row separately, including padded rows inside a tile.
        repeat(block.rows) {
            checkActive()
            val rowEnd = writeAt + rowBytes
            var commands = 0
            while (writeAt < rowEnd) {
                if (++commands and 255 == 0) checkActive()
                valid(readAt < sourceEnd, "Incomplete TIFF PackBits row.")
                val header = source[readAt++].toInt()
                if (header >= 0) {
                    val count = header + 1
                    valid(count <= sourceEnd - readAt && count <= rowEnd - writeAt,
                        "TIFF PackBits literal exceeds its row or block.")
                    source.copyInto(destination, writeAt, readAt, readAt + count)
                    writeAt += count
                    readAt += count
                } else if (header != -128) {
                    val count = 1 - header
                    valid(readAt < sourceEnd && count <= rowEnd - writeAt,
                        "TIFF PackBits repeat exceeds its row or block.")
                    destination.fill(source[readAt++], writeAt, writeAt + count)
                    writeAt += count
                }
            }
        }
        while (readAt < sourceEnd) {
            if (readAt and 255 == 0) checkActive()
            valid(source[readAt++].toInt() == -128, "Unexpected bytes after TIFF PackBits rows.")
        }
    }

    private data class Field(val type: Int, val count: Int, val offset: Int)

    private data class Range(val end: Int, val resolution: Boolean)

    private class Directory(
        private val byteLength: Int,
        private val readAt: (Int, Int) -> ByteArray
    ) {
        val order: ByteOrder
        private val ifdOffset: Long
        private val ranges = TreeMap<Int, Range>().apply { put(0, Range(8, false)) }

        init {
            valid(byteLength >= 8, "Truncated TIFF header.")
            val header = readAt(0, 8)
            order = when {
                header[0] == 0x49.toByte() && header[1] == 0x49.toByte() -> ByteOrder.LITTLE_ENDIAN
                header[0] == 0x4d.toByte() && header[1] == 0x4d.toByte() -> ByteOrder.BIG_ENDIAN
                else -> throw Malformed("Invalid TIFF byte order.")
            }
            val input = ByteBuffer.wrap(header).order(order)
            val version = input.u16(2)
            supported(version != 43, "BigTIFF is unsupported.")
            valid(version == 42, "Invalid classic TIFF header.")
            ifdOffset = input.u32(4)
        }

        fun readCatalogPacket(tag: Int, maxBytes: Int, cancelCheck: () -> Unit): ByteArray? {
            val layout = readLayout(cancelCheck)
            val field = (if (tag == XMP_PACKET) layout.xmp else layout.iptc) ?: return null
            val kind = if (tag == XMP_PACKET) "XMP" else "IPTC"
            supported(field.count <= maxBytes, "TIFF $kind exceeds the supported packet size.")
            cancelCheck()
            return readAt(field.offset, field.count).also { cancelCheck() }
        }

        fun readLayout(cancelCheck: () -> Unit): Layout {
            val directory = readDirectory(cancelCheck)
            val width = number(directory, 256, shortOrLong = true)
            val height = number(directory, 257, shortOrLong = true)
            supported(width in 1L..PrecisionTiff16.MAX_EDGE.toLong() &&
                height in 1L..PrecisionTiff16.MAX_EDGE.toLong() && width * height <= PrecisionTiff16.MAX_PIXELS,
                "TIFF dimensions exceed the supported range.")
            val channels = number(directory, 277)
            supported(channels == 3L || channels == 4L, "Only TIFF RGB and RGBA are supported.")
            val hasAlpha = channels == 4L
            val bits = unsigned(directory, 258, channels.toInt())
            supported(bits.all { it == 16L }, "Only unsigned 16-bit TIFF samples are supported.")
            directory[339]?.let {
                supported(unsigned(directory, 339, channels.toInt()).all { sample -> sample == 1L },
                    "TIFF sample format must be unsigned integer.")
            }
            val compression = when (number(directory, 259, default = UNCOMPRESSED)) {
                UNCOMPRESSED -> Compression.UNCOMPRESSED
                TIFF_LZW -> Compression.LZW
                ADOBE_DEFLATE, LEGACY_DEFLATE -> Compression.DEFLATE
                PACK_BITS -> Compression.PACK_BITS
                else -> throw Unsupported("Choose uncompressed, LZW, Deflate or PackBits RGB TIFF.")
            }
            supported(number(directory, 262) == 2L, "Only TIFF RGB and RGBA are supported.")
            val orientation = number(directory, 274, default = 1)
            supported(orientation in 1L..8L, "TIFF orientation is unsupported.")
            val predictor = number(directory, 317, default = PREDICTOR_NONE)
            supported(predictor == PREDICTOR_NONE ||
                (compression == Compression.LZW || compression == Compression.DEFLATE) &&
                    predictor == PREDICTOR_HORIZONTAL,
                "TIFF predictor is unsupported for this compression.")
            val planarConfiguration = number(directory, 284, default = 1)
            supported(number(directory, 266, default = 1) == 1L && planarConfiguration in 1L..2L,
                "TIFF fill order or sample layout is unsupported.")
            val planar = planarConfiguration == 2L
            directory[254]?.let { valid(it.type == LONG, "TIFF NewSubfileType must use LONG.") }
            supported(number(directory, 254, default = 0, shortOrLong = true) == 0L &&
                number(directory, 255, default = 1) == 1L, "Only a full-resolution TIFF image is supported.")
            val associatedAlpha = if (hasAlpha) {
                val alphaMode = number(directory, 338, default = 0)
                supported(alphaMode == ASSOCIATED_ALPHA || alphaMode == UNASSOCIATED_ALPHA,
                    "TIFF alpha must be explicitly associated or unassociated.")
                alphaMode == ASSOCIATED_ALPHA
            } else {
                supported(338 !in directory, "RGB TIFF must not declare extra samples.")
                false
            }
            verifyMetadata(directory)

            val blocks = readImageBlocks(directory, width.toInt(), height.toInt(), channels.toInt(), planar,
                compression == Compression.UNCOMPRESSED, cancelCheck)
            return Layout(TiffOrientation(width.toInt(), height.toInt(), orientation.toInt()),
                hasAlpha, readProfile(directory), blocks, compression, predictor == PREDICTOR_HORIZONTAL,
                associatedAlpha, directory[XMP_PACKET], directory[IPTC_PACKET])
        }

        private fun readImageBlocks(
            directory: Map<Int, Field>, width: Int, height: Int, channels: Int,
            planar: Boolean, uncompressed: Boolean, cancelCheck: () -> Unit
        ): ImageBlocks {
            val tiled = tileFields.any { it in directory }
            val blockWidth: Int
            val blockHeight: Int
            if (tiled) {
                valid(273 !in directory && 278 !in directory && 279 !in directory,
                    "TIFF must use either tiles or strips.")
                val tileWidth = number(directory, TILE_WIDTH, shortOrLong = true)
                val tileHeight = number(directory, TILE_HEIGHT, shortOrLong = true)
                valid(tileWidth > 0 && tileHeight > 0 && tileWidth % 16 == 0L && tileHeight % 16 == 0L,
                    "TIFF tile dimensions must be positive multiples of 16.")
                supported(tileWidth <= PrecisionTiff16.MAX_EDGE && tileHeight <= PrecisionTiff16.MAX_EDGE,
                    "TIFF tile dimensions exceed the supported range.")
                valid(directory[TILE_OFFSETS]?.type == LONG, "TIFF TileOffsets must use LONG.")
                blockWidth = tileWidth.toInt()
                blockHeight = tileHeight.toInt()
            } else {
                val declaredRows = number(directory, 278, default = 0xffff_ffffL, shortOrLong = true)
                valid(declaredRows > 0, "TIFF RowsPerStrip must be positive.")
                blockWidth = width
                blockHeight = minOf(declaredRows, height.toLong()).toInt()
            }
            val across = (width + blockWidth - 1) / blockWidth
            val perPlane = across * ((height + blockHeight - 1) / blockHeight)
            val count = if (planar) perPlane * channels else perPlane
            val pixelBytes = if (planar) 2 else channels * 2
            if (tiled) {
                supported(blockWidth.toLong() * blockHeight * perPlane <= PrecisionTiff16.MAX_PIXELS,
                    "TIFF padded tiles exceed the supported sample limit.")
            }
            val offsets = unsigned(directory, if (tiled) TILE_OFFSETS else 273, count, shortOrLong = true)
            val lengths = unsigned(directory, if (tiled) TILE_BYTE_COUNTS else 279, count, shortOrLong = true)
            val label = if (tiled) "tile" else "strip"
            val blocks = List(count) { index ->
                cancelCheck()
                val rows = if (tiled) blockHeight else minOf(blockHeight, height - index % perPlane * blockHeight)
                val length = lengths[index]
                if (uncompressed) {
                    valid(length == rows.toLong() * blockWidth * pixelBytes,
                        "Incorrect uncompressed TIFF $label byte count.")
                }
                ImageBlock(reserve(offsets[index], length, "image $label"), length.toInt(), rows)
            }
            return ImageBlocks(blockWidth, blockHeight, across, perPlane, planar, pixelBytes, blocks, label)
        }

        private fun readDirectory(cancelCheck: () -> Unit): Map<Int, Field> {
            valid(ifdOffset >= 8 && ifdOffset % 2L == 0L, "Invalid TIFF IFD offset.")
            val start = position(ifdOffset, 2, "IFD header")
            val count = buffer(start, 2).u16(0)
            valid(count > 0, "Empty TIFF directory.")
            supported(count <= MAX_IFD_ENTRIES, "TIFF exceeds the supported directory field count.")
            reserve(ifdOffset, 2 + count * 12L + 4, "IFD")
            val input = buffer(start + 2, count * 12 + 4)
            supported(input.u32(count * 12) == 0L, "Additional TIFF images are unsupported.")
            var previous = 0
            return buildMap {
                repeat(count) { index ->
                    cancelCheck()
                    val entry = index * 12
                    val tag = input.u16(entry)
                    valid(tag > previous, "TIFF tags are duplicated or not sorted.")
                    previous = tag
                    supported(tag in fields, "Unsupported TIFF field " + tag + ".")
                    val type = input.u16(entry + 2)
                    val size = if (tag == XMP_PACKET || tag == IPTC_PACKET) {
                        val kind = if (tag == XMP_PACKET) "XMP" else "IPTC"
                        valid(type == BYTE || type == UNDEFINED, "The TIFF $kind field must use BYTE or UNDEFINED.")
                        1
                    } else when (type) {
                        ASCII, UNDEFINED -> 1
                        SHORT -> 2
                        LONG -> 4
                        RATIONAL -> 8
                        else -> throw Malformed("Invalid TIFF field type for tag " + tag + ".")
                    }
                    val values = input.u32(entry + 4)
                    val length = values * size
                    valid(values > 0 && length <= byteLength, "Invalid TIFF field count.")
                    val valueOffset = if (length <= 4) start + 2 + entry + 8 else {
                        val address = input.u32(entry + 8)
                        valid(address % 2L == 0L, "Unaligned TIFF field value.")
                        reserve(address, length, "field " + tag, resolution = tag == 282 || tag == 283)
                    }
                    put(tag, Field(type, values.toInt(), valueOffset))
                }
            }
        }

        private fun verifyMetadata(directory: Map<Int, Field>) {
            for (tag in textFields) {
                val field = directory[tag] ?: continue
                valid(field.type == ASCII && field.count <= MAX_TEXT_BYTES, "Invalid TIFF ASCII field.")
                val text = readAt(field.offset, field.count)
                valid(text.last() == 0.toByte() && text.all { it >= 0 }, "Invalid TIFF ASCII field.")
            }
            for (tag in listOf(282, 283)) {
                val field = directory[tag] ?: continue
                valid(field.type == RATIONAL && field.count == 1, "Invalid TIFF resolution.")
                val rational = buffer(field.offset, 8)
                valid(rational.u32(0) != 0L && rational.u32(4) != 0L, "Invalid TIFF resolution.")
            }
            valid(number(directory, 296, default = 2) in 1L..3L, "Invalid TIFF resolution unit.")
        }

        private fun readProfile(directory: Map<Int, Field>): PrecisionTiff16.ColorSpace? {
            val profile = directory[ICC_PROFILE] ?: return null
            valid(profile.type == UNDEFINED, "The TIFF ICC field must use type UNDEFINED.")
            supported(profile.count in 132..PrecisionTiff16.MAX_PROFILE_BYTES, "Unsupported TIFF ICC profile size.")
            return try {
                PrecisionTiff16.workingProfileColorSpace(readAt(profile.offset, profile.count))
            } catch (error: IllegalArgumentException) {
                throw Unsupported("The TIFF ICC profile is outside the supported working RGB subset.")
                    .also { it.initCause(error) }
            }
        }

        private fun number(
            directory: Map<Int, Field>, tag: Int, default: Long? = null, shortOrLong: Boolean = false
        ): Long = if (tag !in directory && default != null) default else unsigned(directory, tag, 1, shortOrLong)[0]

        private fun unsigned(
            directory: Map<Int, Field>, tag: Int, count: Int, shortOrLong: Boolean = false
        ): LongArray {
            val field = directory[tag] ?: throw Malformed("Missing TIFF field " + tag + ".")
            valid(field.count == count && (field.type == SHORT || shortOrLong && field.type == LONG),
                "Invalid TIFF field type or count for tag " + tag + ".")
            val width = if (field.type == SHORT) 2 else 4
            val input = buffer(field.offset, count * width)
            return LongArray(count) { i ->
                if (width == 2) input.u16(i * width).toLong() else input.u32(i * width)
            }
        }

        private fun buffer(offset: Int, length: Int): ByteBuffer =
            ByteBuffer.wrap(readAt(offset, length)).order(order)

        private fun reserve(offset: Long, length: Long, name: String, resolution: Boolean = false): Int {
            val start = position(offset, length, name)
            val end = start + length.toInt()
            val existing = ranges[start]
            // XResolution and YResolution may intentionally reference the same RATIONAL.
            if (resolution && existing?.resolution == true && existing.end == end) return start
            valid((ranges.floorEntry(start)?.value?.end ?: 0) <= start &&
                (ranges.ceilingKey(start) ?: byteLength) >= end, "Overlapping TIFF range in " + name + ".")
            ranges[start] = Range(end, resolution)
            return start
        }

        private fun position(offset: Long, length: Long, name: String): Int {
            valid(offset >= 0 && length > 0 && offset <= byteLength.toLong() - length,
                "TIFF range exceeds the source in " + name + ".")
            return offset.toInt()
        }
    }

    private fun ByteBuffer.u16(offset: Int): Int = getShort(offset).toInt() and MAX_SAMPLE

    private fun ByteBuffer.u32(offset: Int): Long = getInt(offset).toLong() and 0xffff_ffffL

    private fun valid(condition: Boolean, message: String) {
        if (!condition) throw Malformed(message)
    }

    private fun supported(condition: Boolean, message: String) {
        if (!condition) throw Unsupported(message)
    }
}
