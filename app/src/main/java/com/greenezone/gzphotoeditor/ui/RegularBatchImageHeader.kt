package com.greenezone.gzphotoeditor.ui

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.StagePixelSize
import java.io.DataInputStream
import java.io.FileInputStream
import java.io.InputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

/** Reads bounded encoded image metadata from a completed batch stage. */
internal object RegularBatchImageHeader {
    const val MAX_HEADER_BYTES = 128 * 1024
    private val pngSignature = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
    private val ihdr = byteArrayOf(73, 72, 68, 82)

    fun read(source: InputStream, byteCount: Long, format: ImageExportFormat, nativePrecision: Boolean = false): StagePixelSize {
        checked(!nativePrecision || format == ImageExportFormat.PNG || format == ImageExportFormat.TIFF)
        return when (format) {
            ImageExportFormat.PNG -> png(DataInputStream(source), byteCount, nativePrecision)
            ImageExportFormat.JPEG -> jpeg(DataInputStream(source), minOf(byteCount, MAX_HEADER_BYTES.toLong()).toInt())
            ImageExportFormat.WEBP, ImageExportFormat.WEBP_LOSSLESS ->
                webp(DataInputStream(source), byteCount, lossless = format == ImageExportFormat.WEBP_LOSSLESS)
            ImageExportFormat.BMP -> bmp(DataInputStream(source), byteCount)
            ImageExportFormat.TIFF -> tiff(DataInputStream(source), byteCount, nativePrecision)
            ImageExportFormat.PDF -> pdf(source)
        }
    }

    private fun bmp(input: DataInputStream, byteCount: Long): StagePixelSize {
        checked(byteCount >= 54)
        val header = ByteBuffer.wrap(ByteArray(54).also(input::readFully)).order(ByteOrder.LITTLE_ENDIAN)
        checked(header.short.toInt() == 0x4d42 && header.int.toLong() == byteCount)
        checked(header.int == 0 && header.int == 54 && header.int == 40)
        val size = StagePixelSize(header.int, header.int)
        checked(header.short.toInt() == 1 && header.short.toInt() == 24 && header.int == 0)
        val rowBytes = (size.width * 3L + 3) / 4 * 4
        val imageBytes = rowBytes * size.height
        checked(header.int.toLong() == imageBytes && 54 + imageBytes == byteCount)
        return size
    }

    private fun tiff(input: DataInputStream, byteCount: Long, nativePrecision: Boolean): StagePixelSize {
        // Both writers emit classic little-endian TIFF with width, height and sample depth first.
        val prefixLength = 8 + 2 + 3 * 12
        checked(byteCount >= prefixLength)
        val header = ByteBuffer.wrap(ByteArray(prefixLength).also(input::readFully)).order(ByteOrder.LITTLE_ENDIAN)
        checked(header.int == 0x002a4949 && header.int == 8)
        val entryCount = header.short.toInt()
        checked(entryCount in 3..64)
        fun dimension(tag: Int): Int {
            checked(header.short.toInt() == tag && header.short.toInt() == 4 && header.int == 1)
            return header.int
        }
        val size = StagePixelSize(dimension(256), dimension(257))
        checked(header.short.toInt() == 258 && header.short.toInt() == 3)
        val channels = header.int
        checked(channels == 3 || nativePrecision && channels == 4)
        val bytesPerSample = if (nativePrecision) 2 else 1
        val depthOffset = header.int
        val directoryEnd = 8 + 2 + entryCount * 12 + 4
        val depthEnd = depthOffset.toLong() + channels * 2
        checked(depthOffset >= directoryEnd && depthEnd <= MAX_HEADER_BYTES &&
            depthEnd + size.width.toLong() * size.height * channels * bytesPerSample <= byteCount)
        val remaining = depthOffset - prefixLength
        checked(input.skipBytes(remaining) == remaining)
        repeat(channels) { checked(input.readUnsignedByte() == bytesPerSample * 8 && input.readUnsignedByte() == 0) }
        return size
    }

    private fun pdf(source: InputStream): StagePixelSize {
        val file = source as? FileInputStream ?: throw IOException("A seekable staged PDF is required.")
        val descriptor = ParcelFileDescriptor.dup(file.fd)
        val renderer = try {
            PdfRenderer(descriptor)
        } catch (failure: Exception) {
            try { descriptor.close() } catch (close: IOException) { failure.addSuppressed(close) }
            throw failure
        }
        return renderer.use {
            checked(it.pageCount == 1)
            it.openPage(0).use { page -> StagePixelSize(page.width, page.height) }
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

    /** RFC 9649 simple and extended still-image headers. */
    private fun webp(input: DataInputStream, byteCount: Long, lossless: Boolean): StagePixelSize {
        checked(byteCount >= 20 && input.readInt() == 0x52494646)
        fun unsignedLittleInt() = Integer.reverseBytes(input.readInt()).toLong() and 0xffff_ffffL
        fun littleShort() = input.readUnsignedByte() or (input.readUnsignedByte() shl 8)
        fun littleMedium() = littleShort() or (input.readUnsignedByte() shl 16)

        checked(unsignedLittleInt() == byteCount - 8 && input.readInt() == 0x57454250)
        val kind = input.readInt()
        val length = unsignedLittleInt()
        checked(20 + length + (length and 1) <= byteCount)
        return when (kind) {
            0x56503820 -> { // VP8
                checked(!lossless && length >= 10)
                checked(input.readUnsignedByte() and 1 == 0)
                input.readUnsignedShort()
                checked(input.readUnsignedByte() == 0x9d && input.readUnsignedShort() == 0x012a)
                StagePixelSize(littleShort() and 0x3fff, littleShort() and 0x3fff)
            }
            0x5650384c -> { // VP8L
                checked(lossless && length >= 5 && input.readUnsignedByte() == 0x2f)
                val bits = unsignedLittleInt()
                checked(bits ushr 29 == 0L)
                StagePixelSize((bits and 0x3fffL).toInt() + 1, ((bits ushr 14) and 0x3fffL).toInt() + 1)
            }
            0x56503858 -> { // VP8X
                checked(length == 10L)
                val flags = input.readUnsignedByte()
                checked(flags and 0xc3 == 0 && littleMedium() == 0)
                StagePixelSize(littleMedium() + 1, littleMedium() + 1)
            }
            else -> throw IOException("No WebP still-image header was found in the batch stage.")
        }
    }

    private fun checked(condition: Boolean) {
        if (!condition) throw IOException("Invalid encoded batch image header.")
    }
}
