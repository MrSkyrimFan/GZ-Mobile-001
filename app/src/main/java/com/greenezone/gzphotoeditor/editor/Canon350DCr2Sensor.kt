package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** The registered EOS 350D CR2 stores one 12-bit Bayer sensor in two vertical slices. */
internal class Canon350DCr2Sensor private constructor(
    val sha256: String,
    val byteLength: Long,
    val asShotNeutral: List<Double>,
    private val samples: ShortArray
) {
    fun rawSample(x: Int, y: Int): Int {
        require(x in 0 until SENSOR_WIDTH && y in 0 until SENSOR_HEIGHT)
        val slice = x / SLICE_WIDTH
        return samples[slice * SLICE_SAMPLES + y * SLICE_WIDTH + x % SLICE_WIDTH].toInt() and 0xffff
    }

    fun writeCameraRow(y: Int, left: Int, count: Int, target: FloatArray, checkActive: () -> Unit) =
        RegularRawCameraCapability.CANON_EOS_350D_LOSSLESS_12.writeCameraRow(
            y, left, count, target, 1.0 / asShotNeutral[0], 1.0 / asShotNeutral[2], ::rawSample, checkActive
        )

    companion object {
        const val MIN_BYTES = 4096
        const val MAX_BYTES = 16 * 1024 * 1024
        const val SENSOR_WIDTH = 3516
        const val SENSOR_HEIGHT = 2328
        const val CROP_LEFT = 52
        const val CROP_TOP = 19
        const val WIDTH = 3456
        const val HEIGHT = 2304

        private const val SLICE_WIDTH = 1758
        private const val SLICE_SAMPLES = SLICE_WIDTH * SENSOR_HEIGHT
        private const val MAX_ENTRIES = 512
        private const val CR2_V2 = 0x00025243L
        private val expectedLayout = DngLosslessJpeg.ScanLayout(
            SLICE_WIDTH, SENSOR_HEIGHT, components = 2, precision = 12, predictor = 1, pointTransform = 0
        )

        fun open(source: InputStream, expected: RegularPrecisionSource.Identity? = null,
                 checkActive: () -> Unit = {}): Canon350DCr2Sensor {
            val bytes = ByteArrayOutputStream()
            val digest = MessageDigest.getInstance("SHA-256")
            val chunk = ByteArray(64 * 1024)
            while (true) {
                checkActive()
                val count = source.read(chunk)
                if (count < 0) break
                if (count == 0 || bytes.size() > MAX_BYTES - count)
                    throw IOException("The Canon CR2 original exceeds the supported file range.")
                bytes.write(chunk, 0, count)
                digest.update(chunk, 0, count)
            }
            val sha = digest.digest().toHexString()
            val byteLength = bytes.size().toLong()
            if (expected != null && expected != RegularPrecisionSource.Identity(sha, byteLength, WIDTH, HEIGHT))
                throw IOException("The CR2 source no longer matches the opened photo.")
            return read(bytes.toByteArray(), sha, checkActive)
        }

        private fun read(bytes: ByteArray, sha: String, checkActive: () -> Unit): Canon350DCr2Sensor {
            if (bytes.size < MIN_BYTES) throw CanonCr2Malformed("The Canon CR2 original is truncated.")
            val tiff = CanonTiff(bytes)
            if (tiff.u16(0) != 0x4949 || tiff.u16(2) != 42 || tiff.u32(8) != CR2_V2)
                throw CanonCr2Unsupported("Choose a little-endian Canon CR2 v2 original.")
            val rawOffset = tiff.offset(tiff.u32(12), 2, bytes.size)
            val root = tiff.directory(tiff.u32(4), rawOffset)
            if (tiff.text(root, 271, rawOffset) != "Canon" ||
                tiff.text(root, 272, rawOffset) != "Canon EOS 350D DIGITAL")
                throw CanonCr2Unsupported("This CR2 camera model is outside the registered Canon EOS 350D scope.")
            if (root.containsKey(274) && tiff.scalar(root, 274, 3) != 1L)
                throw CanonCr2Unsupported("This Canon CR2 orientation is outside the registered sensor scope.")
            val exif = tiff.directory(tiff.scalar(root, 34665, 4), rawOffset)
            val maker = tiff.field(exif, 37500)
            if (maker.count !in 8L..32_768L) throw CanonCr2Malformed("The Canon MakerNote exceeds its supported bound.")
            val makerStart = tiff.payload(maker, 7, maker.count, rawOffset)
            val makerEnd = makerStart + maker.count.toInt()
            val settings = tiff.directory(makerStart.toLong(), makerEnd)
            val sensor = tiff.payload(tiff.field(settings, 0x00e0), 3, 17, makerEnd)
            val sensorWords = IntArray(9) { tiff.u16(sensor + 2 * it) }
            if (!sensorWords.contentEquals(
                    intArrayOf(34, SENSOR_WIDTH, SENSOR_HEIGHT, 1, 1, CROP_LEFT, CROP_TOP,
                        CROP_LEFT + WIDTH - 1, CROP_TOP + HEIGHT - 1)))
                throw CanonCr2Unsupported("This Canon CR2 sensor geometry is outside the registered scope.")
            val colorData = tiff.payload(tiff.field(settings, 0x4001), 3, 582, makerEnd)
            val settingsEnd = makerStart + 6 + 12 * settings.size
            if (sensor < settingsEnd || colorData < settingsEnd ||
                (sensor < colorData + 1164 && colorData < sensor + 34))
                throw CanonCr2Malformed("Canon sensor metadata overlaps the MakerNote directory or another sensor field.")
            val red = tiff.u16(colorData + 50)
            // ColorData1 records both greens. Its reference as-shot transform uses the first.
            val green = tiff.u16(colorData + 52)
            val blue = tiff.u16(colorData + 56)
            if (green !in 1..8192 || red.toDouble() / green !in .125..8.0 || blue.toDouble() / green !in .125..8.0)
                throw CanonCr2Unsupported("This Canon CR2 white balance is outside the supported calibration.")

            val raw = tiff.directory(rawOffset.toLong(), bytes.size)
            if (tiff.scalar(raw, 259, 3) != 6L)
                throw CanonCr2Unsupported("This Canon CR2 requires the registered lossless JPEG RAW encoding.")
            val sliceField = tiff.field(raw, 0xc640)
            val count = tiff.scalar(raw, 279, 4)
            val start = tiff.offset(tiff.scalar(raw, 273, 4), count, bytes.size)
            val rawDirectoryEnd = rawOffset + 6 + 12 * raw.size
            if (count < 4 || start + count != bytes.size.toLong() || rawDirectoryEnd > start)
                throw CanonCr2Malformed("The Canon RAW slice overlaps metadata or does not end at the container boundary.")
            val slice = tiff.payload(sliceField, 3, 3, start)
            if (slice < rawDirectoryEnd || tiff.u16(slice) != 1 || tiff.u16(slice + 2) != SLICE_WIDTH ||
                tiff.u16(slice + 4) != SLICE_WIDTH)
                throw CanonCr2Unsupported("This Canon CR2 slice layout is outside the registered sensor scope.")
            checkActive()
            val samples = DngLosslessJpeg.decodeStrip(
                bytes, start, count.toInt(), SENSOR_WIDTH, SENSOR_HEIGHT, 12, expectedLayout, checkActive
            )
            return Canon350DCr2Sensor(sha, bytes.size.toLong(),
                listOf(green.toDouble() / red, 1.0, green.toDouble() / blue), samples)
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
