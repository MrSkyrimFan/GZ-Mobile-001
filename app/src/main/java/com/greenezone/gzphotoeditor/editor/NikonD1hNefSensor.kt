package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

internal typealias NikonD1hNefSensor = NikonPackedNefSensor

/** Bounded MM-TIFF reader for the individually registered packed 12-bit Nikon sensor modes. */
internal class NikonPackedNefSensor private constructor(
    val variant: RegularRawCameraCapability,
    val sha256: String,
    val byteLength: Long,
    private val packed: ByteArray,
    private val strips: IntArray,
    private val rowsPerStrip: Int,
    private val redGain: Double,
    private val blueGain: Double
) {
    val asShotNeutral: List<Double> get() = listOf(1.0 / redGain, 1.0, 1.0 / blueGain)

    fun rawSample(x: Int, y: Int): Int {
        require(x in 0 until variant.sensorWidth && y in 0 until variant.sensorHeight)
        return unpack(x, y)
    }

    private fun unpack(x: Int, y: Int): Int {
        val offset = strips[y / rowsPerStrip] + y % rowsPerStrip * variant.rowBytes + x / 2 * 3
        return if (x and 1 == 0) {
            byte(offset) * 16 + (byte(offset + 1) ushr 4)
        } else (byte(offset + 1) and 15) * 256 + byte(offset + 2)
    }

    fun writeCameraRow(
        y: Int, left: Int, count: Int, target: FloatArray, checkActive: () -> Unit
    ) {
        require(y in 0 until variant.height && count in 1..variant.width &&
            left in 0..variant.width - count && target.size == count * 3)
        val sensorY = y + variant.cropTop
        checkActive()
        for (column in 0 until count) {
            if (column and 63 == 0) checkActive()
            val x = column + left + variant.cropLeft
            val center = unpack(x, sensorY).toDouble()
            val across = (unpack(x - 1, sensorY) + unpack(x + 1, sensorY)) / 2.0
            val along = (unpack(x, sensorY - 1) + unpack(x, sensorY + 1)) / 2.0
            val red: Double
            val green: Double
            val blue: Double
            val channel = variant.colorAt(x, sensorY)
            if (channel != 1) {
                val diagonals = (unpack(x - 1, sensorY - 1) + unpack(x + 1, sensorY - 1) +
                    unpack(x - 1, sensorY + 1) + unpack(x + 1, sensorY + 1)) / 4.0
                green = (across + along) / 2.0
                val isRed = channel == 0
                red = if (isRed) center else diagonals
                blue = if (isRed) diagonals else center
            } else {
                val redAcross = variant.colorAt(x xor 1, sensorY) == 0
                green = center
                red = if (redAcross) across else along
                blue = if (redAcross) along else across
            }
            target[column * 3] = (red / variant.whiteLevel * redGain).toFloat()
            target[column * 3 + 1] = (green / variant.whiteLevel).toFloat()
            target[column * 3 + 2] = (blue / variant.whiteLevel * blueGain).toFloat()
        }
        checkActive()
    }

    private fun byte(offset: Int): Int = packed[offset].toInt() and 255

    companion object {
        internal const val MAX_BYTES = 8 * 1024 * 1024

        class Unsupported(message: String) : IOException(message)

        fun open(source: InputStream, checkActive: () -> Unit = {}): NikonPackedNefSensor =
            open(source, RegularRawCameraCapability.NIKON_D1H_UNCOMPRESSED_12, checkActive)

        fun open(
            source: InputStream, variant: RegularRawCameraCapability, checkActive: () -> Unit = {}
        ): NikonPackedNefSensor {
            val bytes = readSource(source, checkActive)
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
            checkActive()
            val tiff = Tiff(bytes)
            unsupported(tiff.u16(0) == 0x4d4d && tiff.u16(2) == 42,
                "Expected Nikon big-endian NEF.")
            val root = tiff.directory(tiff.u32(4))
            unsupported(root.ascii(271) == variant.makeTag && root.ascii(272) == variant.modelTag,
                "The image is not from the selected ${variant.camera} camera.")
            unsupported(root.scalarOr(274, 1) == 1L,
                "This Nikon NEF orientation is unsupported.")
            unsupported(!root.contains(50706), "Choose the DNG command for a DNG source.")
            val raw = tiff.directory(root.scalar(330))
            unsupported(raw.scalar(254) == 0L && raw.scalar(256) == variant.sensorWidth.toLong() &&
                raw.scalar(257) == variant.sensorHeight.toLong() && raw.scalar(258) == 12L &&
                raw.scalar(259) == 1L && raw.scalar(262) == 32803L && raw.scalar(277) == 1L &&
                raw.scalarOr(266, 1) == 1L && raw.scalarOr(284, 1) == 1L &&
                raw.scalarOr(339, 1) == 1L && raw.scalarOr(274, 1) == 1L &&
                (322..325).none(raw::contains) && !raw.contains(50706),
                "Only registered uncompressed 12-bit Nikon Bayer strips are supported.")
            unsupported(raw.unsigned(33421, 2, 3).contentEquals(longArrayOf(2, 2)) &&
                variant.matchesCfa(raw.unsigned(33422, 4, 1)),
                "Unsupported Bayer pattern for this Nikon model.")

            val exif = tiff.directory(root.scalar(34665))
            val makerField = exif.field(37500)
            valid(makerField.type == 7 && makerField.count >= 6, "Invalid Nikon maker note.")
            val (redGain, blueGain) = when (variant) {
                RegularRawCameraCapability.NIKON_D1H_UNCOMPRESSED_12 -> typeOneBalance(tiff, makerField)
                RegularRawCameraCapability.NIKON_D2H_UNCOMPRESSED_12 -> typeTwoD2hBalance(tiff, makerField)
            }
            unsupported(redGain in .125..8.0 && blueGain in .125..8.0, "Unsupported Nikon white-balance gains.")

            val rows = raw.scalar(278)
            valid(rows in 1..variant.sensorHeight.toLong(), "Invalid Nikon strip row count.")
            val rowsPerStrip = rows.toInt()
            val count = (variant.sensorHeight + rowsPerStrip - 1) / rowsPerStrip
            val offsets = raw.unsigned(273, count, 4)
            val lengths = raw.unsigned(279, count, 4)
            val preview = root.previewStorage()
            val strips = IntArray(count)
            var previousEnd = 8L
            for (index in 0 until count) {
                checkActive()
                val expected = minOf(rowsPerStrip, variant.sensorHeight - index * rowsPerStrip) * variant.rowBytes
                val offset = offsets[index]
                val end = offset + lengths[index]
                valid(lengths[index] == expected.toLong() && offset >= previousEnd && end <= bytes.size,
                    "Nikon RAW strips are truncated, overlapping or have an invalid byte count.")
                val extent = (offset.toInt()) until end.toInt()
                valid(!tiff.intersectsMetadata(extent) && preview.none { overlap(it, extent) },
                    "Nikon RAW strips overlap metadata or preview data.")
                strips[index] = offset.toInt()
                previousEnd = end
            }
            checkActive()
            return NikonPackedNefSensor(variant, hash, bytes.size.toLong(), bytes, strips,
                rowsPerStrip, redGain, blueGain)
        }

        private fun typeOneBalance(tiff: Tiff, field: Field): Pair<Double, Double> {
            val maker = tiff.directory(field.start.toLong(), field.range, register = false)
            unsupported(maker.unsigned(1, 4, 7).contentEquals(longArrayOf(48, 49, 48, 49)) &&
                maker.ascii(3) == "COLOR", "Unsupported Nikon D1H maker note or color mode.")
            val white = maker.rationals(12, 4)
            unsupported(white.all { it in .125..8.0 } && white[2] == white[3],
                "Nikon D1H white-balance values are unsupported.")
            return white[0] / white[2] to white[1] / white[2]
        }

        private fun typeTwoD2hBalance(tiff: Tiff, field: Field): Pair<Double, Double> {
            val start = field.start
            val base = start + 10
            valid(field.size >= 24, "Incomplete Nikon D2H maker note.")
            unsupported(tiff.u32(start) == 0x4e696b6fL && tiff.u32(start + 4) == 0x6e000200L &&
                tiff.u16(start + 8) == 0 && tiff.u16(base) == 0x4d4d && tiff.u16(base + 2) == 42,
                "Unsupported Nikon D2H maker-note header.")
            val relative = tiff.u32(base + 4)
            valid(relative >= 8, "Invalid Nikon D2H maker-directory offset.")
            val maker = tiff.directory(base + relative, field.range, register = false, valueBase = base)
            val quality = maker.ascii(4)
            val balance = maker.field(0x97)
            unsupported(quality == "RAW" && balance.type == 7 && balance.count == 264 &&
                tiff.u32(balance.start) == 0x30313032L, "Unsupported Nikon D2H ColorBalance revision.")
            val at = balance.start + 10
            val red = tiff.u16(at)
            val greenOne = tiff.u16(at + 2)
            val greenTwo = tiff.u16(at + 4)
            val blue = tiff.u16(at + 6)
            unsupported(greenOne > 0 && greenOne == greenTwo,
                "Unequal or invalid Nikon D2H green white-balance gains.")
            return red.toDouble() / greenOne to blue.toDouble() / greenTwo
        }

        private fun readSource(source: InputStream, checkActive: () -> Unit): ByteArray {
            val output = ByteArrayOutputStream(4 * 1024 * 1024)
            val buffer = ByteArray(32 * 1024)
            while (true) {
                checkActive()
                val remaining = MAX_BYTES - output.size()
                val count = source.read(buffer, 0, minOf(buffer.size, remaining + 1))
                if (count < 0) break
                if (count == 0) {
                    val value = source.read()
                    if (value < 0) break
                    valid(remaining > 0, "Nikon NEF exceeds the supported size.")
                    output.write(value)
                } else {
                    valid(count <= remaining, "Nikon NEF exceeds the supported size.")
                    output.write(buffer, 0, count)
                }
            }
            return output.toByteArray()
        }

        private fun valid(test: Boolean, message: String) {
            if (!test) throw IOException(message)
        }

        private fun unsupported(test: Boolean, message: String) {
            if (!test) throw Unsupported(message)
        }

        private fun overlap(a: IntRange, b: IntRange): Boolean = a.first <= b.last && b.first <= a.last
    }

    private data class Field(val type: Int, val count: Int, val start: Int, val size: Int) {
        val range: IntRange get() = start until start + size
    }

    private class Tiff(private val bytes: ByteArray) {
        private val metadata = mutableListOf(0 until 8)

        fun u16(at: Int): Int {
            extent(at.toLong(), 2)
            return ((bytes[at].toInt() and 255) shl 8) or (bytes[at + 1].toInt() and 255)
        }

        fun u32(at: Int): Long = (u16(at).toLong() shl 16) or u16(at + 2).toLong()

        fun extent(start: Long, size: Long): IntRange {
            valid(start in 0..bytes.size.toLong() && size in 1..(bytes.size.toLong() - start),
                "Invalid Nikon NEF byte range.")
            return start.toInt() until (start + size).toInt()
        }

        fun directory(
            offset: Long, limits: IntRange? = null, register: Boolean = true, valueBase: Int = 0
        ): Directory {
            val origin = extent(offset, 2).first
            valid(origin >= 8 && (limits == null || origin in limits), "Invalid Nikon IFD offset.")
            val count = u16(origin)
            valid(count in 1..128, "Invalid Nikon IFD entry count.")
            val entries = extent(offset, 2L + count * 12L + 4L)
            valid(limits == null || entries.last in limits, "Nikon maker note extends outside its own span.")
            unsupported(u32(entries.last - 3) == 0L, "Multi-image Nikon TIFF directory chains are unsupported.")
            if (register) {
                valid(!intersectsMetadata(entries), "Nikon TIFF directories overlap.")
                metadata.add(entries)
            }
            val fields = mutableMapOf<Int, Field>()
            repeat(count) { index ->
                val at = origin + 2 + index * 12
                val tag = u16(at)
                val type = u16(at + 2)
                val n = u32(at + 4)
                val unit = when (type) {
                    1, 2, 6, 7 -> 1
                    3, 8 -> 2
                    4, 9, 11, 13 -> 4
                    5, 10, 12 -> 8
                    else -> throw IOException("Unknown Nikon TIFF field type.")
                }
                val length = n * unit
                val span = extent(if (length <= 4) (at + 8).toLong() else valueBase + u32(at + 8), length)
                if (valueBase != 0) valid(limits != null && span.first >= valueBase + 8 &&
                    span.first in limits && span.last in limits && (length <= 4L || !overlap(entries, span)),
                    "A relative Nikon field extends outside or overlaps its maker directory.")
                val field = Field(type, n.toInt(), span.first, length.toInt())
                valid(fields.put(tag, field) == null, "Duplicate Nikon TIFF field.")
                if (register && length > 4) metadata.add(span)
            }
            return Directory(this, fields, bytes, limits)
        }

        fun intersectsMetadata(span: IntRange): Boolean = metadata.any { overlap(it, span) }
    }

    private class Directory(
        private val tiff: Tiff,
        private val fields: Map<Int, Field>,
        private val bytes: ByteArray,
        private val limits: IntRange?
    ) {
        fun contains(tag: Int): Boolean = fields.containsKey(tag)

        fun field(tag: Int): Field = (fields[tag] ?: throw IOException("Required Nikon field is missing.")).also {
            valid(limits == null || (it.range.first in limits && it.range.last in limits),
                "Nikon maker note field extends outside its own span.")
        }

        fun scalarOr(tag: Int, fallback: Long): Long = if (contains(tag)) scalar(tag) else fallback

        fun scalar(tag: Int): Long {
            val item = field(tag)
            valid(item.count == 1 && item.type in setOf(3, 4, 13), "Invalid Nikon TIFF scalar.")
            return tiffValue(item, 0)
        }

        fun unsigned(tag: Int, count: Int, type: Int): LongArray {
            val item = field(tag)
            valid(item.count == count && item.type == type, "Invalid Nikon TIFF field width or count.")
            return LongArray(count) { tiffValue(item, it) }
        }

        fun ascii(tag: Int): String {
            val item = field(tag)
            valid(item.type == 2 && item.count in 2..80 && bytes[item.range.last] == 0.toByte(),
                "Invalid Nikon text field.")
            return String(bytes, item.start, item.count - 1, Charsets.US_ASCII).trimEnd(' ')
        }

        fun rationals(tag: Int, count: Int): DoubleArray {
            val item = field(tag)
            valid(item.type == 5 && item.count == count, "Invalid Nikon white-balance field.")
            return DoubleArray(count) { index ->
                val at = item.start + index * 8
                val denominator = tiff.u32(at + 4)
                valid(denominator != 0L, "Invalid Nikon white-balance denominator.")
                tiff.u32(at).toDouble() / denominator
            }
        }

        fun previewStorage(): List<IntRange> {
            val ranges = mutableListOf<IntRange>()
            if (contains(273) || contains(279)) {
                val count = field(273).count
                valid(count in 1..128, "Invalid Nikon thumbnail strip count.")
                val offsets = unsigned(273, count, 4)
                val sizes = unsigned(279, count, 4)
                for (index in 0 until count) ranges.add(tiff.extent(offsets[index], sizes[index]))
            }
            if (contains(513) || contains(514)) ranges.add(tiff.extent(scalar(513), scalar(514)))
            return ranges
        }

        private fun tiffValue(item: Field, index: Int): Long = when (item.type) {
            1, 7 -> (bytes[item.start + index].toInt() and 255).toLong()
            3 -> tiff.u16(item.start + index * 2).toLong()
            4, 13 -> tiff.u32(item.start + index * 4)
            else -> throw IOException("Invalid unsigned Nikon TIFF field.")
        }
    }
}
