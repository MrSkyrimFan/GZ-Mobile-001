package com.greenezone.gzphotoeditor.ui

import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.StagePixelSize
import java.io.DataInputStream
import java.io.InputStream
import java.io.IOException
import java.util.zip.CRC32

/** Reads only the encoded PNG IHDR or JPEG frame header of a private completed stage. */
internal object RegularBatchImageHeader {
    const val MAX_HEADER_BYTES = 128 * 1024
    private val pngSignature = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
    private val ihdr = byteArrayOf(73, 72, 68, 82)

    fun read(source: InputStream, byteCount: Long, format: ImageExportFormat, nativePng16: Boolean = false): StagePixelSize {
        checked(!nativePng16 || format == ImageExportFormat.PNG)
        return when (format) {
            ImageExportFormat.PNG -> png(DataInputStream(source), byteCount, nativePng16)
            ImageExportFormat.JPEG -> jpeg(DataInputStream(source), minOf(byteCount, MAX_HEADER_BYTES.toLong()).toInt())
            else -> throw IOException("The batch format has no encoded dimension reader.")
        }
    }

    private fun png(input: DataInputStream, byteCount: Long, nativePng16: Boolean): StagePixelSize {
        checked(byteCount >= 33)
        checked(ByteArray(8).also(input::readFully).contentEquals(pngSignature))
        checked(input.readInt() == 13)
        checked(ByteArray(4).also(input::readFully).contentEquals(ihdr))
        val payload = ByteArray(13).also(input::readFully)
        val checksum = CRC32().apply {
            update(ihdr)
            update(payload)
        }
        checked(input.readInt() == checksum.value.toInt())
        if (nativePng16) {
            checked(payload[8] == 16.toByte() && (payload[9] == 2.toByte() || payload[9] == 6.toByte()) &&
                payload[10] == 0.toByte() && payload[11] == 0.toByte() && payload[12] == 0.toByte())
        }
        DataInputStream(payload.inputStream()).use { dimensions ->
            return StagePixelSize(dimensions.readInt(), dimensions.readInt())
        }
    }

    private fun jpeg(input: DataInputStream, limit: Int): StagePixelSize {
        checked(limit >= 4 && input.readUnsignedShort() == 0xffd8)
        var remaining = limit - 2
        while (remaining >= 4) {
            checked(input.readUnsignedByte() == 0xff)
            remaining--
            var marker: Int
            do {
                checked(remaining > 2)
                marker = input.readUnsignedByte()
                remaining--
            } while (marker == 0xff)
            checked(marker in 0xc0..0xfe && marker !in 0xd0..0xda)
            val length = input.readUnsignedShort()
            checked(length in 2..remaining)
            if (marker == 0xc0 || marker == 0xc1 || marker == 0xc2) {
                checked(length >= 11 && input.readUnsignedByte() == 8)
                val height = input.readUnsignedShort()
                val width = input.readUnsignedShort()
                val components = input.readUnsignedByte()
                checked(components in 1..4 && length == 8 + 3 * components)
                return StagePixelSize(width, height)
            }
            val payload = length - 2
            checked(input.skipBytes(payload) == payload)
            remaining -= length
        }
        throw IOException("No JPEG frame was found within the bounded batch header.")
    }

    private fun checked(condition: Boolean) {
        if (!condition) throw IOException("Invalid encoded batch image header.")
    }
}
