package com.greenezone.gzphotoeditor.editor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32

internal object ProOraPngCodec {
    private val signature = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)

    fun encode(bitmap: Bitmap, checkActive: () -> Unit): ProOraPng {
        checkActive()
        val size = ProPixelSize(bitmap.width, bitmap.height)
        rejectUnless(ProOraLimits.supports(size), "A raster exceeds the OpenRaster pixel budget.")
        val output = ByteArrayOutputStream()
        rejectUnless(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output), "A raster could not be encoded as PNG.")
        checkActive()
        return inspect(output.toByteArray(), checkActive, verifyPixels = false)
    }

    fun inspect(bytes: ByteArray, checkActive: () -> Unit, verifyPixels: Boolean = true): ProOraPng {
        if (bytes.size !in 45..ProOraLimits.MAX_ENTRY_BYTES || !signature.indices.all { bytes[it] == signature[it] }) {
            throw ProOraRejected("A required OpenRaster asset is not a bounded PNG.")
        }
        var cursor = signature.size
        var size: ProPixelSize? = null
        var data = false
        var ended = false
        var interlaced = false
        var bitDepth = 0
        var externalColor = false
        var orientation = false
        while (cursor <= bytes.size - 12 && !ended) {
            checkActive()
            val length = bytes.intAt(cursor)
            rejectUnless(length >= 0 && length <= bytes.size - cursor - 12, "A PNG chunk is truncated.")
            val kind = bytes.toString(Charsets.US_ASCII, cursor + 4, 4)
            rejectUnless(kind.all { it in 'A'..'Z' || it in 'a'..'z' }, "A PNG chunk name is invalid.")
            val payload = cursor + 8
            val checksum = CRC32().apply { update(bytes, cursor + 4, length + 4) }.value
            rejectUnless(checksum == (bytes.intAt(payload + length).toLong() and 0xffffffffL),
                "A PNG asset failed its chunk integrity check.")
            if (size == null && kind != "IHDR") throw ProOraRejected("A PNG asset is missing a first image header.")
            when (kind) {
                "IHDR" -> {
                    rejectUnless(size == null && length == 13, "A PNG asset has a malformed or duplicate image header.")
                    val width = bytes.intAt(payload)
                    val height = bytes.intAt(payload + 4)
                    rejectUnless(width > 0 && height > 0, "A PNG asset has invalid dimensions.")
                    size = ProPixelSize(width, height)
                    rejectUnless(ProOraLimits.supports(size), "A PNG asset exceeds the OpenRaster pixel budget.")
                    bitDepth = bytes[payload + 8].toInt()
                    val channels = bytes[payload + 9].toInt()
                    val depths = when (channels) {
                        0 -> setOf(1, 2, 4, 8, 16)
                        2, 4, 6 -> setOf(8, 16)
                        3 -> setOf(1, 2, 4, 8)
                        else -> emptySet()
                    }
                    rejectUnless(bitDepth in depths && bytes[payload + 10] == 0.toByte() &&
                        bytes[payload + 11] == 0.toByte() && bytes[payload + 12].toInt() in 0..1,
                        "A PNG asset uses an invalid color or compression layout.")
                    interlaced = bytes[payload + 12] == 1.toByte()
                }
                "IDAT" -> if (length > 0) data = true
                "IEND" -> {
                    rejectUnless(data && length == 0, "A PNG asset has no complete pixel data.")
                    ended = true
                }
                "acTL", "fcTL", "fdAT" -> throw ProOraRejected("Animated PNG layers are outside the OpenRaster subset.")
                "iCCP", "cICP" -> externalColor = true
                "eXIf" -> orientation = true
                "PLTE" -> Unit
                else -> rejectUnless(kind[0].isLowerCase(), "A PNG asset uses an unsupported critical chunk.")
            }
            cursor += length + 12
        }
        rejectUnless(ended && cursor == bytes.size && size != null, "A PNG asset is incomplete or contains trailing bytes.")
        val imageSize = requireNotNull(size)
        if (verifyPixels) {
            checkActive()
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?: throw ProOraRejected("A required PNG asset could not be decoded.")
            try {
                rejectUnless(decoded.width == imageSize.width && decoded.height == imageSize.height,
                    "The PNG pixel data does not match its header.")
            } finally { decoded.recycle() }
        }
        return ProOraPng(imageSize, interlaced, bitDepth, externalColor, orientation, bytes)
    }

    private fun ByteArray.intAt(offset: Int): Int =
        ((this[offset].toInt() and 255) shl 24) or ((this[offset + 1].toInt() and 255) shl 16) or
            ((this[offset + 2].toInt() and 255) shl 8) or (this[offset + 3].toInt() and 255)

    private fun ByteArray.toString(charset: java.nio.charset.Charset, offset: Int, size: Int): String =
        String(this, offset, size, charset)
}

internal fun rejectUnless(condition: Boolean, message: String) {
    if (!condition) throw ProOraRejected(message)
}
