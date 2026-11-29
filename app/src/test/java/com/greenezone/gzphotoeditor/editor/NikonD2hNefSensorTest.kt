package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

class NikonD2hNefSensorTest {
    @Test fun typeTwoMakerNoteAndGbrgUseIndependentNativeChannels() {
        val bytes = fixture()
        val input = object : ByteArrayInputStream(bytes) {
            var closed = false
            override fun close() { closed = true }
        }
        val frame = NikonPackedNefSensor.open(input, D2H)
        assertFalse(input.closed)
        assertEquals(-1, input.read())
        assertEquals(2464, frame.variant.width)
        assertEquals(1632, frame.variant.height)
        assertEquals(listOf(256.0 / 466, 1.0, 256.0 / 463), frame.asShotNeutral)
        assertEquals(600, frame.rawSample(16, 8))
        assertEquals(120, frame.rawSample(17, 8))
        assertEquals(900, frame.rawSample(16, 9))
        assertEquals(602, frame.rawSample(17, 9))
        val row = FloatArray(6)
        frame.writeCameraRow(0, 0, 2, row) {}
        assertEquals((900.0 / 4095 * 466 / 256).toFloat(), row[0], .000001f)
        assertEquals((600.0 / 4095).toFloat(), row[1], .000001f)
        assertEquals((120.0 / 4095 * 463 / 256).toFloat(), row[2], .000001f)
        assertEquals(row[0], row[3], .000001f)
        assertEquals((601.0 / 4095).toFloat(), row[4], .000001f)
        assertEquals(row[2], row[5], .000001f)
        assertThrows(IOException::class.java) { NikonD1hNefSensor.open(bytes.inputStream()) }
    }

    @Test fun wrongModelAndMalformedRelativeMakerFieldsFailClosed() {
        val bytes = fixture()
        fun rejectAfter(mutate: (ByteBuffer) -> Unit) {
            val changed = bytes.copyOf()
            mutate(ByteBuffer.wrap(changed).order(ByteOrder.BIG_ENDIAN))
            assertThrows(IOException::class.java) { NikonPackedNefSensor.open(changed.inputStream(), D2H) }
        }
        rejectAfter { it.put(MODEL + 8, 'X'.code.toByte()) }
        rejectAfter { it.putInt(MAKER_BASE + 4, 0x7fffffff) }
        rejectAfter { it.putInt(MAKER_BASE + 8 + 2 + 12 + 8, 400) }
        rejectAfter { it.putInt(MAKER_BASE + 8 + 2 + 12 + 8, 8) }
        rejectAfter { it.putShort(MAKER_BASE + 120 + 14, 255.toShort()) }
        rejectAfter { it.put(MAKER_BASE + 123, '3'.code.toByte()) }
    }

    @Test fun secondLatticeAdmissionDoesNotExpandLegacyOrOtherCameraFormats() {
        val digest = "0".repeat(64)
        val identity = RegularPrecisionSource.Identity(digest, 6_351_288, 2464, 1632)
        assertTrue(identity.matchesFormat(RegularPrecisionFormat.NIKON_D2H_NEF))
        assertFalse(identity.matchesFormat(RegularPrecisionFormat.NIKON_D1H_NEF))
        assertFalse(identity.matchesFormat(RegularPrecisionFormat.PNG16))
        assertFalse(PrecisionPng16.supportsStandardDimensions(2464, 1632))
        assertTrue(PrecisionPng16.supportsOutputDimensions(2464, 1632, RegularPrecisionFormat.NIKON_D2H_NEF))
        assertFalse(PrecisionPng16.supportsOutputDimensions(2464, 1632, RegularPrecisionFormat.NIKON_D1H_NEF))
        assertThrows(IllegalArgumentException::class.java) { identity.copy(height = 1633) }
    }

    private fun fixture(): ByteArray {
        val bytes = ByteArray(RASTER + 2496 * 1648 * 3 / 2)
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)

        fun long(tag: Int, value: Int) {
            data.putShort(tag.toShort()).putShort(4).putInt(1).putInt(value)
        }
        fun short(tag: Int, value: Int) {
            data.putShort(tag.toShort()).putShort(3).putInt(1).putShort(value.toShort()).putShort(0)
        }
        fun span(tag: Int, type: Int, count: Int, offset: Int) {
            data.putShort(tag.toShort()).putShort(type.toShort()).putInt(count).putInt(offset)
        }

        data.putShort(0x4d4d).putShort(42).putInt(8).putShort(5)
        span(271, 2, 18, 300)
        span(272, 2, 10, MODEL)
        short(274, 1)
        long(330, 600)
        long(34665, 500)
        data.putInt(0)
        data.position(300)
        data.put("NIKON CORPORATION\u0000".encodeToByteArray())
        data.position(MODEL)
        data.put("NIKON D2H\u0000".encodeToByteArray())

        data.position(500)
        data.putShort(1)
        span(37500, 7, 400, MAKER)
        data.putInt(0)
        data.position(600)
        data.putShort(12)
        long(254, 0)
        long(256, 2496)
        long(257, 1648)
        short(258, 12)
        short(259, 1)
        short(262, 32803)
        long(273, RASTER)
        short(277, 1)
        long(278, 1648)
        long(279, bytes.size - RASTER)
        span(33421, 3, 2, 0x00020002)
        span(33422, 1, 4, 0x01020001)
        data.putInt(0)

        data.position(MAKER)
        data.put(byteArrayOf(78, 105, 107, 111, 110, 0, 2, 0, 0, 0))
        data.putShort(0x4d4d).putShort(42).putInt(8)
        data.putShort(2)
        span(4, 2, 8, 80)
        span(0x97, 7, 264, 120)
        data.putInt(0)
        data.position(MAKER_BASE + 80)
        data.put("RAW    \u0000".encodeToByteArray())
        data.position(MAKER_BASE + 120)
        data.put("0102".encodeToByteArray())
        data.position(MAKER_BASE + 130)
        data.putShort(466).putShort(256).putShort(256).putShort(463)

        data.position(RASTER)
        repeat(1648) { row ->
            val first = if (row % 2 == 0) 600 else 900
            val second = if (row % 2 == 0) 120 else 602
            repeat(1248) {
                data.put((first ushr 4).toByte())
                data.put(((first and 15) * 16 + second / 256).toByte())
                data.put(second.toByte())
            }
        }
        return bytes
    }

    private companion object {
        const val MODEL = 340
        const val MAKER = 1000
        const val MAKER_BASE = MAKER + 10
        const val RASTER = 1600
        val D2H = RegularRawCameraCapability.NIKON_D2H_UNCOMPRESSED_12
    }
}
