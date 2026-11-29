package com.greenezone.gzphotoeditor.editor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

/** Preserve the accepted PSD's straight samples in the app-owned PNG source. */
internal object ProPsdPng {
    fun encode(pixels: ProPsdPixels, checkActive: () -> Unit): ProOraPng {
        val size = pixels.size
        val packed = IntArray(size.width)
        val channelCount = if (pixels.hasAlpha) 4 else 3
        val scanline = ByteArray(1 + size.width * channelCount)
        val compressed = ByteArrayOutputStream()
        DeflaterOutputStream(compressed).use { output ->
            for (y in 0 until size.height) {
                checkActive()
                pixels.copyArgbRow(y, packed)
                for (x in 0 until size.width) {
                    val index = 1 + x * channelCount
                    val rgba = packed[x]
                    scanline[index] = (rgba ushr 16).toByte()
                    scanline[index + 1] = (rgba ushr 8).toByte()
                    scanline[index + 2] = rgba.toByte()
                    if (pixels.hasAlpha) scanline[index + 3] = (rgba ushr 24).toByte()
                }
                output.write(scanline)
            }
        }
        val png = ByteArrayOutputStream()
        DataOutputStream(png).use { data ->
            data.write(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))
            val header = ByteArrayOutputStream()
            DataOutputStream(header).use {
                it.writeInt(size.width)
                it.writeInt(size.height)
                it.writeByte(8)
                it.writeByte(if (pixels.hasAlpha) 6 else 2)
                it.write(byteArrayOf(0, 0, 0))
            }
            data.chunk("IHDR", header.toByteArray())
            data.chunk("IDAT", compressed.toByteArray())
            data.chunk("IEND", byteArrayOf())
        }
        return ProOraPngCodec.inspect(png.toByteArray(), checkActive)
    }

    fun decode(png: ProOraPng, matteComposite: Boolean = false, checkActive: () -> Unit): ProPsdPixels {
        val bytes = png.copyBytes()
        checkActive()
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
            inPremultiplied = false
            inScaled = false
        }) ?: throw ProPsdRejected("The staged Pro raster could not be decoded for PSD.")
        try {
            requirePsd(bitmap.width == png.size.width && bitmap.height == png.size.height,
                "The staged Pro raster dimensions changed before PSD export.")
            return ProPsdPixels.fromArgbRows(png.size, bitmap.hasAlpha(), checkActive) { y, row ->
                bitmap.getPixels(row, 0, png.size.width, 0, y, png.size.width, 1)
                if (matteComposite && bitmap.hasAlpha()) {
                    for (x in row.indices) row[x] = compositeOverWhite(row[x])
                }
            }
        } finally {
            bitmap.recycle()
        }
    }

    /** Photoshop stores its merged preview RGB over white, separately from merged alpha. */
    private fun compositeOverWhite(color: Int): Int {
        val alpha = color ushr 24
        if (alpha == 255) return color
        fun matte(shift: Int): Int = (((color ushr shift and 255) * alpha) + 255 * (255 - alpha) + 127) / 255
        return (alpha shl 24) or (matte(16) shl 16) or (matte(8) shl 8) or matte(0)
    }

    private fun DataOutputStream.chunk(type: String, bytes: ByteArray) {
        val label = type.toByteArray(Charsets.US_ASCII)
        writeInt(bytes.size)
        write(label)
        write(bytes)
        val crc = CRC32().apply {
            update(label)
            update(bytes)
        }
        writeInt(crc.value.toInt())
    }
}
