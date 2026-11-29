package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.concurrent.CancellationException
import java.util.zip.CRC32
import java.util.zip.InflaterInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class RegularDngSourceTest {
    @Test fun exactBayerSourceProducesNativeSrgb16AndASeparateFittedDisplayProxy() {
        val input = TrackingSource(fixture())
        val source = RegularDngSource.open(input, EXPECTED)
        assertEquals(EXPECTED, source.identity)
        assertEquals("Adapter Bayer", source.metadata.uniqueCameraModel)
        assertEquals(DngSensor.ActiveArea(1, 1, 5, 4), source.metadata.activeArea)
        assertEquals(5, source.metadata.storedWidth)
        assertEquals(5, source.metadata.storedHeight)
        assertEquals(498, input.consumed)
        assertEquals(1, input.eofReads)
        assertFalse(input.closed)

        // Equal-energy source white; independent Bradford, RGB primary and sRGB encoding math.
        assertPng(source, 0f, intArrayOf(35832, 49040, 65535))
        assertPng(source, -1f, intArrayOf(25939, 35834, 49786))
        val full = source.displayProxy(4, 0f)
        assertEquals(3, full.width)
        assertEquals(4, full.height)
        assertArrayEquals(IntArray(12) { 0xFF8BBFFF.toInt() }, full.straightArgb)
        val fitted = source.displayProxy(2, -1f)
        assertEquals(2, fitted.width)
        assertEquals(2, fitted.height)
        assertArrayEquals(IntArray(4) { 0xFF658BC2.toInt() }, fitted.straightArgb)
        fitted.straightArgb.fill(0)
        assertArrayEquals(IntArray(4) { 0xFF658BC2.toInt() }, source.displayProxy(2, -1f).straightArgb)
    }

    @Test fun negativesClipAtSdrOutputAndHighlightsCanBeRecoveredByLowerExposure() {
        val blueBayer = fixture()
        for (y in 0 until 4) {
            for (x in 0 until 3) {
                if (x % 2 == 1 && y % 2 == 1) continue
                val offset = RAW_OFFSET + 2 * ((y + 1) * 5 + (x + 1))
                blueBayer[offset] = 0
                blueBayer[offset + 1] = 0
            }
        }
        val source = RegularDngSource.open(blueBayer.inputStream())
        // Linear calibrated RGB is about (-0.480194, 0.039765, 1.150968).
        assertPng(source, 0f, intArrayOf(0, 14433, 65535))
        assertPng(source, -1f, intArrayOf(0, 9909, 51317))
        assertArrayEquals(intArrayOf(0xFF0038FF.toInt()), source.displayProxy(1, 0f).straightArgb)
    }

    @Test fun equalSizedChangedBytesAndWrongActiveDimensionsCannotServeTheOriginalPhoto() {
        val replacement = fixture().apply { this[RAW_OFFSET + 12] = 1 }
        val actual = RegularDngSource.open(replacement.inputStream()).identity
        assertEquals(EXPECTED.byteLength, actual.byteLength)
        assertEquals(EXPECTED.width, actual.width)
        assertEquals(EXPECTED.height, actual.height)
        assertFalse(EXPECTED.sha256 == actual.sha256)
        assertThrows(RegularDngSource.SourceChanged::class.java) {
            RegularDngSource.open(replacement.inputStream(), EXPECTED)
        }
        assertThrows(RegularDngSource.SourceChanged::class.java) {
            RegularDngSource.open(fixture().inputStream(), EXPECTED.copy(width = 5))
        }
        assertThrows(RegularDngSource.SourceChanged::class.java) {
            RegularDngSource.open(fixture().copyOf(497).inputStream(), EXPECTED)
        }
        val appended = TrackingSource(fixture() + ByteArray(30))
        assertThrows(RegularDngSource.SourceChanged::class.java) {
            RegularDngSource.open(appended, EXPECTED)
        }
        assertEquals(499, appended.consumed)
        assertEquals(0, appended.eofReads)
        assertFalse(appended.closed)
    }

    @Test fun unverifiedOrMalformedCameraCalibrationNeverReturnsAColorSource() {
        val unsupported = fixture().apply {
            // Keep IFD ordering and the same Bayer source. Replace the distinct
            // light-source entry with a valid output-referred color declaration.
            val tiff = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
            check((tiff.getShort(262).toInt() and 0xffff) == 50_778)
            check((tiff.getShort(274).toInt() and 0xffff) == 50_829)
            copyOfRange(274, 286).copyInto(this, 262)
            tiff.putShort(274, 50_879.toShort()).putShort(276, 3).putInt(278, 1).putInt(282, 1)
        }
        assertEquals(3, DngSensor.decode(unsupported).width)
        assertThrows(DngSensor.Unsupported::class.java) { RegularDngSource.open(unsupported.inputStream()) }
        val malformed = fixture().apply { this[ANALOG_BALANCE_OFFSET + 4] = 0 }
        assertThrows(DngSensor.Malformed::class.java) { RegularDngSource.open(malformed.inputStream()) }
    }

    @Test fun hardCapUsesOnlyOneEofProbeAndDoesNotCloseTheBorrowedInput() {
        var bytesRead = 0
        var largestRead = 0
        var closed = false
        val oversized = object : InputStream() {
            override fun read(): Int {
                bytesRead++
                return 0
            }
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                largestRead = maxOf(largestRead, length)
                bytes.fill(0, offset, offset + length)
                bytesRead += length
                return length
            }
            override fun close() { closed = true }
        }
        assertThrows(DngSensor.Unsupported::class.java) { RegularDngSource.open(oversized) }
        assertEquals(DngSensor.MAX_SOURCE_BYTES + 1, bytesRead)
        assertEquals(16 * 1024, largestRead)
        assertFalse(closed)
    }

    @Test fun cancellationAndInvalidParametersDoNotReturnAProxyOrStartAnOutput() {
        val input = TrackingSource(fixture())
        val cancel = CancellationException("Superseded DNG source")
        assertSame(cancel, assertThrows(CancellationException::class.java) {
            RegularDngSource.open(input, EXPECTED) { if (input.consumed >= 9) throw cancel }
        })
        assertEquals(9, input.consumed)
        assertFalse(input.closed)

        val lateInput = TrackingSource(fixture())
        assertSame(cancel, assertThrows(CancellationException::class.java) {
            RegularDngSource.open(lateInput, EXPECTED) { if (lateInput.eofReads != 0) throw cancel }
        })
        assertEquals(498, lateInput.consumed)
        assertFalse(lateInput.closed)

        val source = RegularDngSource.open(fixture().inputStream())
        var proxyChecks = 0
        assertSame(cancel, assertThrows(CancellationException::class.java) {
            source.displayProxy(2, 0f) { if (++proxyChecks == 5) throw cancel }
        })
        assertThrows(IllegalArgumentException::class.java) {
            source.displayProxy(PrecisionPng16.MAX_EDGE + 1, 0f)
        }
        assertThrows(IllegalArgumentException::class.java) { source.displayProxy(2, Float.NaN) }

        val staged = ByteArrayOutputStream().apply { write(17) }
        assertSame(cancel, assertThrows(CancellationException::class.java) {
            source.writePng(staged, 0f) { throw cancel }
        })
        assertThrows(IllegalArgumentException::class.java) { source.writePng(staged, 2.1f) }
        assertArrayEquals(byteArrayOf(17), staged.toByteArray())
    }

    private fun assertPng(source: RegularDngSource, exposure: Float, rgb: IntArray) {
        val output = ByteArrayOutputStream()
        assertEquals(PrecisionPng16.Info(3, 4, false, 0), source.writePng(output, exposure))
        val png = DataInputStream(output.toByteArray().inputStream())
        assertEquals(0x89504E470D0A1A0AuL.toLong(), png.readLong())
        val header = DataInputStream(readChunk(png, "IHDR").inputStream())
        assertEquals(3, header.readInt())
        assertEquals(4, header.readInt())
        assertArrayEquals(byteArrayOf(16, 2, 0, 0, 0), header.readBytes())
        assertArrayEquals(byteArrayOf(0), readChunk(png, "sRGB"))
        assertEquals(45_455, DataInputStream(readChunk(png, "gAMA").inputStream()).readInt())
        val compressed = readChunk(png, "IDAT")
        assertArrayEquals(byteArrayOf(), readChunk(png, "IEND"))
        assertEquals(-1, png.read())

        DataInputStream(InflaterInputStream(compressed.inputStream())).use { rows ->
            repeat(4) {
                assertEquals(0, rows.readUnsignedByte())
                repeat(3) {
                    assertArrayEquals(rgb, IntArray(3) { rows.readUnsignedShort() })
                }
            }
            assertEquals(-1, rows.read())
        }
    }

    private fun readChunk(input: DataInputStream, name: String): ByteArray {
        val length = input.readInt()
        require(length in 0..1024)
        val type = ByteArray(4).also(input::readFully)
        assertEquals(name, type.toString(Charsets.US_ASCII))
        val payload = ByteArray(length).also(input::readFully)
        val crc = CRC32().apply {
            update(type)
            update(payload)
        }
        assertEquals(crc.value.toInt(), input.readInt())
        return payload
    }

    private class TrackingSource(private val bytes: ByteArray) : InputStream() {
        var consumed = 0
            private set
        var eofReads = 0
            private set
        var closed = false
            private set

        override fun read(): Int {
            if (consumed < bytes.size) return bytes[consumed++].toInt() and 255
            eofReads++
            return -1
        }

        override fun read(destination: ByteArray, offset: Int, length: Int): Int {
            val count = minOf(length, 3, bytes.size - consumed)
            if (count == 0) {
                eofReads++
                return -1
            }
            bytes.copyInto(destination, offset, consumed, consumed + count)
            consumed += count
            return count
        }

        override fun close() { closed = true }
    }

    private fun fixture(): ByteArray = Base64.getDecoder().decode(FIXTURE)

    private companion object {
        const val RAW_OFFSET = 448
        const val ANALOG_BALANCE_OFFSET = 384
        val EXPECTED = RegularPrecisionSource.Identity(
            "9a99a34bbe477222463334344e368e561328a2014c082a0980e54606d99565f0", 498L, 3, 4
        )

        // Independent little-endian classic TIFF, one RGGB strip and a 3 x 4 ActiveArea.
        const val FIXTURE =
            "SUkqAAgAAAAXAP4ABAABAAAAAAAAAAABBAABAAAABQAAAAEBBAABAAAABQAAAAIBAwABAAAAEAAAAAMBAwABAAAAAQAAAAYB" +
            "AwABAAAAI4AAABEBBAABAAAAwAEAABIBAwABAAAAAQAAABUBAwABAAAAAQAAABYBBAABAAAABQAAABcBBAABAAAAMgAAAI2C" +
            "AwACAAAAAgACAI6CAQAEAAAAAAEBAhLGAQAEAAAAAQcBABPGAQAEAAAAAQAAABTGAgAOAAAAIgEAAB3GBAABAAAAAAQAACDG" +
            "BAACAAAAMAEAACHGCgAJAAAAOAEAACfGBQADAAAAgAEAACjGBQADAAAAmAEAAFrGAwABAAAAFQAAAI3GBAAEAAAAsAEAAAAA" +
            "AABBZGFwdGVyIEJheWVyAAMAAAAEAAAAAQAAAAIAAAAAAAAAAQAAAAAAAAABAAAAAAAAAAEAAAABAAAAAQAAAAAAAAABAAAA" +
            "AAAAAAEAAAAAAAAAAQAAAAMAAAAEAAAAAQAAAAEAAAABAAAAAQAAAAEAAAABAAAAAQAAAAIAAAABAAAAAQAAAAMAAAAEAAAA" +
            "AQAAAAEAAAAFAAAABAAAAP///////////////wABAAIAAf////8AAgADAAL/////AAEAAgAB/////wACAAMAAv//"
    }
}
