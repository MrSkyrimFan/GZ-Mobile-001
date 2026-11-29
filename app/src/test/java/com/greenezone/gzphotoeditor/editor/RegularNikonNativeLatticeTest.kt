package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class RegularNikonNativeLatticeTest {
    @Test fun exactCameraLatticeDoesNotWidenOtherInputIdentities() {
        val camera = RegularRawCameraCapability.NIKON_D1H_UNCOMPRESSED_12
        val original = RegularPrecisionSource.Identity(camera.sampleSha256, 4_082_468, WIDTH, HEIGHT)
        assertTrue(original.matchesFormat(NEF))
        for (format in RegularPrecisionFormat.entries.filter { it != NEF }) {
            assertFalse(original.matchesFormat(format))
        }
        assertFalse(original.copy(byteLength = 32).matchesFormat(NEF))
        assertThrows(IllegalArgumentException::class.java) { original.copy(width = WIDTH - 1) }
        assertThrows(IllegalArgumentException::class.java) { original.copy(height = HEIGHT + 1) }
        val ordinary = original.copy(width = 1_400, height = 1_400)
        assertTrue(ordinary.matchesFormat(RegularPrecisionFormat.PNG16))
        assertFalse(ordinary.matchesFormat(NEF))
        assertThrows(IllegalArgumentException::class.java) { ordinary.copy(width = 1_401) }
    }

    @Test fun onlyAdmittedCameraRowsCanEncodeTheirFullNativePngAndTiffLattices() {
        val png = ByteArrayOutputStream()
        assertThrows(IllegalArgumentException::class.java) {
            PrecisionPng16.writeLinearSrgb(WIDTH, HEIGHT, png) { _, row -> row.fill(.25f) }
        }
        val pngInfo = PrecisionPng16.writeLinearSrgb(
            WIDTH, HEIGHT, png, hasAlpha = false, exposureEv = 0f, cancelCheck = {}, sourceFormat = NEF
        ) { _, row -> row.fill(.25f) }
        val pngBytes = png.toByteArray()
        val header = ByteBuffer.wrap(pngBytes)
        assertEquals(WIDTH, pngInfo.width)
        assertEquals(HEIGHT, pngInfo.height)
        assertEquals(WIDTH, header.getInt(16))
        assertEquals(HEIGHT, header.getInt(20))
        assertEquals(16, pngBytes[24].toInt())
        assertThrows(IOException::class.java) { PrecisionPng16.read(pngBytes.inputStream()) }

        val tiff = HeaderAndLength()
        val color = PrecisionTiff16.ColorSpace.SRGB
        val profile = PrecisionWorkingProfiles.bytes(color)
        assertThrows(IllegalArgumentException::class.java) {
            PrecisionTiff16.writeLinearRgb(WIDTH, HEIGHT, tiff, color, profile) { _, row -> row.fill(.25f) }
        }
        val tiffInfo = PrecisionTiff16.writeLinearRgb(
            WIDTH, HEIGHT, tiff, color, profile, hasAlpha = false,
            exposureEv = 0f, cancelCheck = {}, sourceFormat = NEF
        ) { _, row -> row.fill(.25f) }
        val ifd = ByteBuffer.wrap(tiff.header).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(42, ifd.getShort(2).toInt())
        val directory = ifd.getInt(4)
        val tags = (0 until ifd.getShort(directory).toInt()).associate { index ->
            val entry = directory + 2 + index * 12
            ifd.getShort(entry).toInt() to ifd.getInt(entry + 8)
        }
        assertEquals(WIDTH, tags.getValue(256))
        assertEquals(HEIGHT, tags.getValue(257))
        assertEquals(WIDTH, tiffInfo.width)
        assertEquals(HEIGHT, tiffInfo.height)
        assertEquals(tiffInfo.byteCount, tiff.length)
        assertTrue(tiff.length >= WIDTH.toLong() * HEIGHT * 6)
    }

    @Test fun exactCameraWidthCanUseTheBoundedNativeDetailRows() {
        val detail = RegularDetail(
            WIDTH, HEIGHT, false, RegularDetailEdits(sharpen = .3f), PrecisionTiff16.ColorSpace.SRGB, NEF
        ) { _, row ->
            row.fill(.25f)
        }
        val row = FloatArray(WIDTH * 3)
        detail.writeRow(HEIGHT - 1, row)
        assertTrue(row.all { it == .25f })
    }

    private class HeaderAndLength : OutputStream() {
        val header = ByteArray(1_024)
        var length = 0L
            private set

        override fun write(value: Int) {
            if (length < header.size) header[length.toInt()] = value.toByte()
            length++
        }

        override fun write(bytes: ByteArray, offset: Int, count: Int) {
            val prefix = minOf(count, (header.size - length).coerceAtLeast(0).toInt())
            if (prefix > 0) bytes.copyInto(header, length.toInt(), offset, offset + prefix)
            length += count
        }
    }

    private companion object {
        const val WIDTH = 2_000
        const val HEIGHT = 1_312
        val NEF = RegularPrecisionFormat.NIKON_D1H_NEF
    }
}
