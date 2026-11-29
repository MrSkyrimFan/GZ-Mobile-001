package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CancellationException
import java.util.zip.CRC32
import java.util.zip.InflaterInputStream
import org.junit.Assert.*
import org.junit.Test

class RegularTiffSourceTest {
    @Test fun p3TiffDevelopsBothNativeGamutsAndSrgbPngWithExactStraightAlpha() {
        val bytes = fixture()
        val source = RegularDevelopSource.open(bytes.inputStream(), RegularPrecisionFormat.TIFF16, IDENTITY) {}
        assertEquals(IDENTITY, source.identity)
        assertEquals(RegularPrecisionFormat.TIFF16, source.format)
        assertEquals(PrecisionTiff16.ColorSpace.DISPLAY_P3, (source as RegularTiffSource).colorSpace)
        bytes.fill(0)

        val native = readTiff(source, PrecisionTiff16.ColorSpace.DISPLAY_P3, 0f)
        assertArrayEquals(intArrayOf(40123, 8123, 45234, 0, 65535, 0, 0, 32769, 983, 21177, 51142, 1, 16662, 42055, 33777, 65535), native)
        assertArrayEquals(intArrayOf(29154, 5181, 32983, 0, 48192, 0, 0, 32769, 492, 14961, 37409, 1, 11578, 30601, 24400, 65535),
            readTiff(source, PrecisionTiff16.ColorSpace.DISPLAY_P3, -1f))
        val expectedSrgb = intArrayOf(31928, 313, 34185, 0, 52761, 0, 0, 32769, 0, 15278, 38852, 1, 0, 31110, 24007, 65535)
        val converted = readTiff(source, PrecisionTiff16.ColorSpace.SRGB, -1f)
        assertArrayEquals(expectedSrgb, converted)
        val png = ByteArrayOutputStream()
        assertEquals(PrecisionPng16.Info(2, 2, true, 0), source.writePng(png, -1f))
        assertArrayEquals(expectedSrgb, readPng(png.toByteArray()))
        // The pure P3 red reaches >1 in linear sRGB before exposure, so -1 EV can recover it.
        assertEquals(52_761, converted[4])
        // Straight alpha 0 retains the original hidden RGB content through both writers.
        assertEquals(0, converted[3])
        assertEquals(31_928, converted[0])

        val proxy = source.displayProxy(2, -1f)
        assertEquals(2, proxy.width)
        assertEquals(2, proxy.height)
        assertArrayEquals(intArrayOf(0x007c0185, 0x80cd0000.toInt(), 0x00003b97, 0xff00795d.toInt()),
            proxy.straightArgb)
        assertArrayEquals(intArrayOf(0xff00795d.toInt()), source.displayProxy(1, -1f).straightArgb)
    }

    @Test fun sameSizeTrailingByteReplacementAndCancelledExportCannotUseAnOldIdentity() {
        val bytes = fixture()
        val altered = bytes.copyOf().apply { this[lastIndex] = 31 }
        val alternate = RegularTiffSource.open(altered.inputStream())
        assertEquals(IDENTITY.byteLength, alternate.identity.byteLength)
        assertEquals(IDENTITY.width, alternate.identity.width)
        assertNotEquals(IDENTITY.sha256, alternate.identity.sha256)
        assertThrows(RegularTiffSource.SourceChanged::class.java) {
            RegularDevelopSource.open(altered.inputStream(), RegularPrecisionFormat.TIFF16, IDENTITY) {}
        }
        assertThrows(RegularTiffSource.SourceChanged::class.java) {
            RegularTiffSource.open(bytes.inputStream(), IDENTITY.copy(height = 3))
        }

        val source = RegularTiffSource.open(bytes.inputStream(), IDENTITY)
        val destination = ByteArrayOutputStream().apply { write(19) }
        val cancel = CancellationException("Superseded TIFF develop")
        assertSame(cancel, assertThrows(CancellationException::class.java) {
            source.writePng(destination, 0f) { throw cancel }
        })
        assertSame(cancel, assertThrows(CancellationException::class.java) {
            source.writeTiff(destination, PrecisionTiff16.ColorSpace.SRGB, 0f) { throw cancel }
        })
        assertSame(cancel, assertThrows(CancellationException::class.java) {
            source.displayProxy(2, 0f) { throw cancel }
        })
        assertArrayEquals(byteArrayOf(19), destination.toByteArray())
    }

    @Test fun existingOpaquePngSourceRowEncoderRetainsTheOriginalCompressedBytes() {
        val ordinary = ByteArrayOutputStream()
        val alternate = ByteArrayOutputStream()
        val fill: (Int, FloatArray) -> Unit = { _, row -> floatArrayOf(.5f, 0f, 2f).copyInto(row) }
        val info = PrecisionPng16.writeLinearSrgb(1, 1, ordinary, -1f, fillRow = fill)
        assertEquals(PrecisionPng16.Info(1, 1, false, 0), info)
        PrecisionPng16.writeLinearSrgb(1, 1, alternate, hasAlpha = false, exposureEv = -1f, fillRow = fill)
        val expected = Base64.getDecoder().decode(OPAQUE_PNG)
        assertArrayEquals(expected, ordinary.toByteArray())
        assertArrayEquals(expected, alternate.toByteArray())
    }

    private fun readTiff(
        source: RegularDevelopSource, colorSpace: PrecisionTiff16.ColorSpace, exposureEv: Float
    ): IntArray {
        val output = ByteArrayOutputStream()
        val info = source.writeTiff(output, colorSpace, exposureEv)
        val written = PrecisionTiff16Reader.read(output.toByteArray().inputStream())
        assertEquals(colorSpace, info.colorSpace)
        assertEquals(PrecisionTiff16Reader.Info(2, 2, true, colorSpace), written.info)
        return IntArray(16) { i -> written.sample((i / 4) % 2, i / 8, i % 4) }
    }

    private fun readPng(bytes: ByteArray): IntArray {
        DataInputStream(bytes.inputStream()).use { png ->
            assertEquals(0x89504e470d0a1a0auL.toLong(), png.readLong())
            DataInputStream(readChunk(png, "IHDR").inputStream()).use {
                assertEquals(2, it.readInt())
                assertEquals(2, it.readInt())
                assertArrayEquals(byteArrayOf(16, 6, 0, 0, 0), it.readBytes())
            }
            assertArrayEquals(byteArrayOf(0), readChunk(png, "sRGB"))
            assertEquals(45_455, DataInputStream(readChunk(png, "gAMA").inputStream()).readInt())
            val data = readChunk(png, "IDAT")
            assertEquals(0, readChunk(png, "IEND").size)
            assertEquals(-1, png.read())
            return DataInputStream(InflaterInputStream(data.inputStream())).use { rows ->
                val result = IntArray(16)
                repeat(2) { y ->
                    assertEquals(0, rows.readUnsignedByte())
                    repeat(8) { x -> result[y * 8 + x] = rows.readUnsignedShort() }
                }
                assertEquals(-1, rows.read())
                result
            }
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

    private fun fixture(): ByteArray = Base64.getDecoder().decode(FIXTURE).also {
        val hash = MessageDigest.getInstance("SHA-256").digest(it)
            .joinToString("") { value -> "%02x".format(value.toInt() and 255) }
        assertEquals(IDENTITY.sha256, hash)
        assertEquals(IDENTITY.byteLength, it.size.toLong())
    }

    private companion object {
        val IDENTITY = RegularPrecisionSource.Identity(
            "d4ed899d20ab09a6329aa210b9d4c62ce7d00682207c7de11a0f3934e5d0d00c", 864L, 2, 2
        )

        // Independently encoded TIFF with exact P3 samples and two unreferenced EOF bytes.
        const val FIXTURE =
            "SUkqAAgAAAARAAABBAABAAAAAgAAAAEBBAABAAAAAgAAAAIBAwAEAAAA2gAAAAMBAwABAAAAAQAAAAYBAwABAAAAAgAAABEB" +
            "BAABAAAAPgMAABIBAwABAAAAAQAAABUBAwABAAAABAAAABYBBAABAAAAAgAAABcBBAABAAAAIAAAABoBBQABAAAA6gAAABsB" +
            "BQABAAAA6gAAABwBAwABAAAAAQAAACgBAwABAAAAAQAAAFIBAwABAAAAAgAAAFMBAwAEAAAA4gAAAHOHBwBMAgAA8gAAAAAA" +
            "AAAQABAAEAAQAAEAAQABAAEAAQAAAAEAAAAAAAJMAAAAAAQwAABtbnRyUkdCIFhZWiAH6gALABwAAAAAAABhY3NwAAAAAAAA" +
            "AAEAAAAAAAAAAAAAAAAAAAAAAAAAAQAA9tYAAQAAAADTLQAAAAAZC8zUcmz6QXMrcmRXK+G8AAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAAAAAAAAApkZXNjAAAA/AAAAExjcHJ0AAABSAAAAGh3dHB0AAABsAAAABRjaGFkAAABxAAAACxyWFlaAAAB8AAA" +
            "ABRnWFlaAAACBAAAABRiWFlaAAACGAAAABRyVFJDAAACLAAAACBnVFJDAAACLAAAACBiVFJDAAACLAAAACBtbHVjAAAAAAAA" +
            "AAEAAAAMZW5VUwAAADAAAAAcAEcAWgAgAEUAZABpAHQAbwByACAAUAByAG8AIABEAGkAcwBwAGwAYQB5ACAAUAAzbWx1YwAA" +
            "AAAAAAABAAAADGVuVVMAAABMAAAAHABDAG8AcAB5AHIAaQBnAGgAdAAgADIAMAAyADYAIABHAHIAZQBlAG4AZQB6AG8AbgBl" +
            "ACAAUwBvAGYAdAB3AGEAcgBlACAATABMAENYWVogAAAAAAAA9tYAAQAAAADTLXNmMzIAAAAAAAEMQgAABd7///MlAAAHkwAA" +
            "/ZD///uh///9ogAAA9wAAMBuWFlaIAAAAAAAAIPfAAA9v////7tYWVogAAAAAAAASr8AALE2AAAKuVhZWiAAAAAAAAAoOAAA" +
            "EQsAAMi5cGFyYQAAAAAAAwAAAAJmZgAA8qcAAA1ZAAAT0AAAClu7nLsfsrAAAP//AAAAAAGA1wO5UsbHAQAWQUek8YP//xMv"

        // Independent PNG of the preexisting opaque writer recipe [.5, 0, 2] at -1 EV.
        const val OPAQUE_PNG = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABEAIAAADA54+dAAAAAXNSR0IArs4c6QAAAARnQU1BAACxjwv8YQUAAAAPSURBVHicY+isZ2D4/x8ACLUDB67AM3EAAAAASUVORK5CYII="
    }
}
