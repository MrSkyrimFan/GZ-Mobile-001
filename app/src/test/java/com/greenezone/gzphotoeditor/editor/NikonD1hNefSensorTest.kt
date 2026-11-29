package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NikonD1hNefSensorTest {
    @Test fun packedBayerUsesOriginalSensorCodesAndCapturedWhiteBalance() {
        val original = fixture()
        val source = object : ByteArrayInputStream(original) {
            var closed = false
            override fun close() { closed = true }
        }
        val frame = NikonD1hNefSensor.open(source)
        assertFalse(source.closed)
        assertEquals(-1, source.read())
        assertEquals(RegularRawCameraCapability.NIKON_D1H_UNCOMPRESSED_12, frame.variant)
        assertEquals(2000, frame.variant.width)
        assertEquals(1312, frame.variant.height)
        assertEquals(original.size.toLong(), frame.byteLength)
        assertEquals(listOf(.5, 1.0, 2.0 / 3.0), frame.asShotNeutral)
        assertEquals(500, frame.rawSample(0, 0))
        assertEquals(1520, frame.rawSample(2011, 0))
        assertEquals(1520, frame.rawSample(0, 1323))
        assertEquals(2120, frame.rawSample(2011, 1323))
        val row = FloatArray(6)
        frame.writeCameraRow(0, 0, 2, row) {}
        val red = 4240f / 4095
        val green = 1520f / 4095
        val blue = 750f / 4095
        assertTrue(red > 1f)
        assertArrayEquals(floatArrayOf(red, green, blue, red, green, blue), row, 1e-7f)
        frame.writeCameraRow(1311, 1998, 2, row) {}
        assertArrayEquals(floatArrayOf(red, green, blue, red, green, blue), row, 1e-7f)
    }

    @Test fun rejectsDifferentRawModelCompressionAndNonBayerSamples() {
        val original = fixture()
        val wrongCamera = original.copyOf().apply { this[128] = 'X'.code.toByte() }
        assertThrows(IOException::class.java) { NikonD1hNefSensor.open(wrongCamera.inputStream()) }
        assertThrows(IOException::class.java) { NikonD1hNefSensor.open(fixture(compression = 34713).inputStream()) }
        assertThrows(IOException::class.java) { NikonD1hNefSensor.open(fixture(cfa = 0x00010102).inputStream()) }
        assertThrows(IOException::class.java) { NikonD1hNefSensor.open(fixture(orientation = 6).inputStream()) }
    }

    @Test fun rejectsTruncatedOverlappingAndOutOfRangeMetadataAndCanCancel() {
        val original = fixture()
        assertThrows(IOException::class.java) {
            NikonD1hNefSensor.open(original.copyOf(original.size - 1).inputStream())
        }
        assertThrows(IOException::class.java) { NikonD1hNefSensor.open(fixture(stripOffset = 256).inputStream()) }
        val invalidGain = original.copyOf().apply { this[575] = 0 }
        assertThrows(IOException::class.java) { NikonD1hNefSensor.open(invalidGain.inputStream()) }
        var checks = 0
        assertThrows(CancellationException::class.java) {
            NikonD1hNefSensor.open(original.inputStream()) {
                if (++checks == 4) throw CancellationException()
            }
        }
    }

    private data class Entry(val tag: Int, val type: Int, val count: Int, val value: Int)

    private fun fixture(
        compression: Int = 1, cfa: Int = 0x02010100, orientation: Int = 1, stripOffset: Int = 1024
    ): ByteArray {
        val width = 2012
        val height = 1324
        val count = width * height * 12 / 8
        val buffer = ByteBuffer.allocate(1024 + count).order(ByteOrder.BIG_ENDIAN)
        buffer.putShort(0x4d4d).putShort(42).putInt(8)
        fun directory(at: Int, vararg entries: Entry) {
            buffer.position(at)
            buffer.putShort(entries.size.toShort())
            for (e in entries) {
                buffer.putShort(e.tag.toShort()).putShort(e.type.toShort())
                    .putInt(e.count).putInt(e.value)
            }
            buffer.putInt(0)
        }
        fun short(tag: Int, value: Int) = Entry(tag, 3, 1, value shl 16)
        fun long(tag: Int, value: Int) = Entry(tag, 4, 1, value)
        directory(8,
            Entry(271, 2, 18, 96), Entry(272, 2, 10, 120), short(274, orientation),
            long(330, 160), long(34665, 400))
        buffer.position(96)
        buffer.put("NIKON CORPORATION\u0000".toByteArray(Charsets.US_ASCII))
        buffer.position(120)
        buffer.put("NIKON D1H\u0000".toByteArray(Charsets.US_ASCII))
        directory(160, long(254, 0), long(256, width), long(257, height), short(258, 12),
            short(259, compression), short(262, 32803), long(273, stripOffset), short(277, 1),
            long(278, height), long(279, count), short(284, 1), Entry(33421, 3, 2, 0x00020002),
            Entry(33422, 1, 4, cfa))
        directory(400, Entry(37500, 7, 128, 512))
        directory(512, Entry(1, 7, 4, 0x30313031), Entry(3, 2, 6, 556), Entry(12, 5, 4, 568))
        buffer.position(556)
        buffer.put("COLOR\u0000".toByteArray(Charsets.US_ASCII))
        buffer.position(568)
        for (v in intArrayOf(2, 1, 3, 2, 1, 1, 1, 1)) buffer.putInt(v)
        buffer.position(1024)
        for (y in 0 until height) {
            val left = if (y and 1 == 0) 500 else 1520
            val right = if (y and 1 == 0) 1520 else 2120
            repeat(width / 2) {
                buffer.put((left ushr 4).toByte())
                buffer.put((((left and 15) shl 4) or (right ushr 8)).toByte())
                buffer.put(right.toByte())
            }
        }
        return buffer.array()
    }
}
