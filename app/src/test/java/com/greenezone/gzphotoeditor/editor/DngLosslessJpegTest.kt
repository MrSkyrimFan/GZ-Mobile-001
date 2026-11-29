package com.greenezone.gzphotoeditor.editor

import java.io.IOException
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class DngLosslessJpegTest {
    @Test fun independentlyEncodedSamplesCoverAllSevenPredictorsAndPointTransform() {
        val expected = intArrayOf(2000, 2012, 1960, 2004, 1992, 2080, 1920, 2140, 2040)
        for ((index, encoded) in PREDICTORS.withIndex()) {
            val data = fixture(encoded)
            if (index == 0) {
                assertEquals("34add6a12f7cebdeb2d949d1bea2f54929d2f8fb7caa671be3f36a58a985bc85", sha256(data))
            }
            assertArrayEquals("SOF3 predictor " + (index + 1), expected, decode(data, width = 3, rows = 3))
        }
        // The 12-bit frame fits TIFF's 12- and 16-bit declarations without rescaling.
        assertArrayEquals(expected, decode(fixture(PREDICTORS.first()), width = 3, rows = 3, bits = 12))
        // DNG Compression=7 permits a different strip shape with the same sample count.
        assertArrayEquals(expected, decode(fixture(PREDICTORS.first()), width = 9, rows = 1))
    }

    @Test fun signedDifferencesModuloSixteenAndCategorySixteenPreserveFullSensorRange() {
        val data = fixture(MODULO)
        assertEquals("0e2f4c881682bb8275e4272dee6be0ec7708a5e9ad701026063132dd0feaf64c", sha256(data))
        assertArrayEquals(intArrayOf(0, 65_535, 0, 65_535, 65_535, 0, 65_535, 0), decode(data, 4, 2))
        assertThrows(DngSensor.Malformed::class.java) { decode(data, 4, 2, bits = 14) }
    }

    @Test fun wholeRowRestartsResetPredictionAndKeepMarkerAndPaddingBoundaries() {
        val data = fixture(RESTART)
        assertEquals("be94acfcd35aa2c3ee2fd01bfa1c0e276b748cdcfd6fbb02d06990a78a84c200", sha256(data))
        assertArrayEquals(
            intArrayOf(300, 200, 901, 100, 700, 903, 4085, 4095, 23, 1, 0, 4092, 900, 305, 200),
            decode(data, 3, 5)
        )
        val firstRestart = 95
        assertEquals(0xff, unsigned(data[firstRestart]))
        assertEquals(0xd0, unsigned(data[firstRestart + 1]))
        assertThrows(DngSensor.Malformed::class.java) {
            decode(data.changed(firstRestart + 1, 0xd2), 3, 5)
        }
        assertThrows(DngSensor.Malformed::class.java) {
            val stuffedPadding = firstRestart - 2
            assertEquals(0xff, unsigned(data[stuffedPadding]))
            decode(data.changed(stuffedPadding, 0xfe), 3, 5)
        }
        // DRI's MCU count 5 is not a multiple of the JPEG frame width 3.
        assertThrows(DngSensor.Unsupported::class.java) { decode(data.changed(71, 5), 3, 5) }
    }

    @Test fun byteStuffingAndExactStripSliceAreIndependentOfTheOuterTiffBytes() {
        val strip = fixture(STUFFED)
        assertEquals("7bf017f53071928164b39c3981d8160f703e5c8d3944cec8a153d6d20a92a94b", sha256(strip))
        assertEquals(0xff, unsigned(strip[64]))
        assertEquals(0, unsigned(strip[65]))
        assertArrayEquals(intArrayOf(65_535, 65_535), decode(strip, 2, 1))
        assertThrows(DngSensor.Malformed::class.java) { decode(strip.changed(65, 0xd9), 2, 1) }

        val tiff = byteArrayOf(73, 73, 42, 0) + strip + byteArrayOf(77, 77, 0, 42)
        val decoded = DngLosslessJpeg.decodeStrip(tiff, offset = 4, byteCount = strip.size,
            width = 2, rows = 1, bitsPerSample = 16)
        assertArrayEquals(intArrayOf(65_535, 65_535), unsigned(decoded))
        assertThrows(DngSensor.Malformed::class.java) {
            DngLosslessJpeg.decodeStrip(tiff, 4, strip.size + 1, 2, 1, 16)
        }
        assertThrows(DngSensor.Malformed::class.java) {
            DngLosslessJpeg.decodeStrip(tiff, Int.MAX_VALUE, strip.size, 2, 1, 16)
        }
    }

    @Test fun rejectsTruncationExtraDataUnderfilledSamplesAndBadPadding() {
        val data = fixture(PREDICTORS.first())
        for (count in 0 until data.size) {
            assertThrows(IOException::class.java) { decode(data.copyOf(count), 3, 3) }
        }
        assertThrows(DngSensor.Malformed::class.java) { decode(data + byteArrayOf(0), 3, 3) }
        assertThrows(DngSensor.Malformed::class.java) { decode(data, width = 2, rows = 4) }
        // SOF3's point-reduced sample range cannot represent this unmodified stream.
        assertThrows(DngSensor.Malformed::class.java) { decode(data.changed(57, 3), 3, 3) }
        val padding = data.size - 3
        assertThrows(DngSensor.Malformed::class.java) {
            decode(data.changed(padding, unsigned(data[padding]) and 0xfe), 3, 3)
        }
        val markerPrefix = data.copyOfRange(0, data.size - 2)
        assertThrows(DngSensor.Malformed::class.java) {
            decode(markerPrefix + byteArrayOf(0, 0xff.toByte(), 0xd9.toByte()), 3, 3)
        }
    }

    @Test fun rejectsMalformedHuffmanTablesAndMissingOrOutOfRangeSelectors() {
        val data = fixture(PREDICTORS.first())
        val allOnesCode = data.changed(20, 2).changed(21, 0)
        val duplicateCategory = data.changed(37, 0)
        val unknownCategory = data.changed(52, 17)
        val absentTable = data.changed(72, 0x30)
        val invalidSelector = data.changed(72, 1)
        for (invalid in listOf(allOnesCode, duplicateCategory, unknownCategory, absentTable, invalidSelector)) {
            assertThrows(DngSensor.Malformed::class.java) { decode(invalid, 3, 3) }
        }
        val table = data.copyOfRange(15, 53)
        val otherTable = table.changed(4, 2)
        val prefix = data.copyOfRange(0, 15)
        val body = data.copyOfRange(53, data.size)
        assertArrayEquals(decode(data, 3, 3), decode(prefix + table + otherTable + body, 3, 3))
        assertThrows(DngSensor.Unsupported::class.java) { decode(prefix + table + table + body, 3, 3) }
    }

    @Test fun interleavedComponentsUseIndependentPredictorsAndDcTables() {
        val two = fixture("/9j/xABGAAAAAAARAAAAAAAAAAAAAAAAAQIDBAUGBwgJCgsMDQ4PEAEAAAAAEQAAAAAAAAAAAAAAEA8ODQwLCgkIBwYFBAMCAQD/wwAOEAACAAMCCxEAKBEA/90ABAAD/9oACgILACgQAQAAeD5xWIhPSbNGjI//0Hh88P8A+jm202TT/9k=")
        val four = fixture("/9j/xACKAAAAAAARAAAAAAAAAAAAAAAAAQIDBAUGBwgJCgsMDQ4PEAEAAAAAEQAAAAAAAAAAAAAAEA8ODQwLCgkIBwYFBAMCAQACAAAAABEAAAAAAAAAAAAAAAABAgMEBQYHCAkKCwwNDg8QAwAAAAARAAAAAAAAAAAAAAAQDw4NDAsKCQgHBgUEAwIBAP/DABQMAAIAAgQJEQATEQAdEQAnEQD/2gAOBAkAExAdICcwBAABUAJgxU+azim0tE0BxwcOsItcj8F4/9k=")
        assertArrayEquals(intArrayOf(1000, 44100, 1015, 44000, 1050, 44200, 2000, 65530, 1900, 65535, 1950, 65529),
            decode(two, width = 6, rows = 2))
        assertArrayEquals(intArrayOf(4, 100, 1000, 2000, 8, 110, 1040, 2160, 12, 94, 760, 1940, 22, 140, 1024, 2148),
            decode(four, width = 4, rows = 4, bits = 12))
    }

    @Test fun rejectsIncompleteDuplicateAndReorderedInterleavedComponentsBeforePublishing() {
        val two = fixture("/9j/xABGAAAAAAARAAAAAAAAAAAAAAAAAQIDBAUGBwgJCgsMDQ4PEAEAAAAAEQAAAAAAAAAAAAAAEA8ODQwLCgkIBwYFBAMCAQD/wwAOEAACAAMCCxEAKBEA/90ABAAD/9oACgILACgQAQAAeD5xWIhPSbNGjI//0Hh88P8A+jm202TT/9k=")
        fun marker(code: Int): Int = (0 until two.lastIndex).first {
            unsigned(two[it]) == 0xff && unsigned(two[it + 1]) == code
        }
        val frame = marker(0xc3)
        val scan = marker(0xda)
        val invalid = listOf(
            two.changed(frame + 13, unsigned(two[frame + 10])),
            two.changed(scan + 4, 1),
            two.changed(scan + 5, unsigned(two[scan + 7])),
            two.changed(scan + 6, 0x30)
        )
        invalid.forEach { bytes ->
            assertThrows(DngSensor.Malformed::class.java) { decode(bytes, width = 6, rows = 2) }
        }
        assertThrows(DngSensor.Malformed::class.java) { decode(two, width = 3, rows = 2) }
    }

    @Test fun rejectsUnexpectedFrameModesAndResourceRanges() {
        val data = fixture(PREDICTORS.first())
        val multi = data.copyOfRange(53, 66).copyOf(25).apply {
            this[3] = 23
            this[9] = 5
            for (i in 1..4) {
                this[10 + i * 3] = (17 + i).toByte()
                this[11 + i * 3] = 0x11
            }
        }
        assertThrows(DngSensor.Unsupported::class.java) {
            decode(data.copyOfRange(0, 53) + multi + data.copyOfRange(66, data.size), 3, 3)
        }
        for (unsupported in listOf(
            data.changed(54, 0xc0), // Baseline DCT SOF.
            data.changed(59, 0), // DNL would be required for a zero frame height.
            data.changed(64, 0x21), // Only unit sampling is supported.
            data.changed(73, 0), // Hierarchical predictor.
            data.changed(data.size - 1, 0xda) // Another scan.
        )) {
            assertThrows(DngSensor.Unsupported::class.java) { decode(unsupported, 3, 3) }
        }
        val app = byteArrayOf(0xff.toByte(), 0xe0.toByte(), 0, 2)
        val endlessHeaders = ByteArray(65 * app.size) { app[it % app.size] }
        assertThrows(DngSensor.Unsupported::class.java) {
            decode(data.copyOfRange(0, 2) + endlessHeaders + data.copyOfRange(2, data.size), 3, 3)
        }
        assertThrows(DngSensor.Unsupported::class.java) {
            decode(data, width = DngSensor.MAX_EDGE + 1, rows = 3)
        }
        assertThrows(DngSensor.Unsupported::class.java) { decode(data, width = 3, rows = 3, bits = 32) }
        // JPEG's own row width is bounded even if the TIFF caller is small.
        assertThrows(DngSensor.Unsupported::class.java) {
            decode(data.changed(60, 6), width = 3, rows = 3)
        }
    }

    @Test fun cancellationAfterHeaderOrBetweenSamplesLeavesBorrowedInputIntact() {
        val data = fixture(PREDICTORS.first())
        val before = data.copyOf()
        val cancel = CancellationException("Superseded lossless DNG strip")
        assertSame(cancel, assertThrows(CancellationException::class.java) {
            DngLosslessJpeg.decodeStrip(data, 0, data.size, 3, 3, 16) { throw cancel }
        })
        var checks = 0
        assertSame(cancel, assertThrows(CancellationException::class.java) {
            DngLosslessJpeg.decodeStrip(data, 0, data.size, 3, 3, 16) {
                if (++checks == 10) throw cancel
            }
        })
        assertArrayEquals(before, data)
        assertEquals(9, decode(data, 3, 3).size)
    }

    private fun decode(data: ByteArray, width: Int, rows: Int, bits: Int = 16): IntArray =
        unsigned(DngLosslessJpeg.decodeStrip(data, 0, data.size, width, rows, bits))

    private fun unsigned(value: ShortArray): IntArray = IntArray(value.size) { value[it].toInt() and 0xffff }

    private fun unsigned(value: Byte): Int = value.toInt() and 255

    private fun ByteArray.changed(index: Int, value: Int) = copyOf().apply { this[index] = value.toByte() }

    private fun fixture(base64: String): ByteArray = Base64.getDecoder().decode(base64)

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private companion object {
        // Independent T.81 codewords, 3 × 3 SOF3 at P=12, Pt=2. The last uses DC table 3.
        val PREDICTORS = listOf(
            "/9j/4QAFRE5H//4ABEFC/8QAJAABAQAAAA8AAAAAAAAAAAAAAAECAwQFBgcICQoLDA0ODxD/wwALDAADAAMBEREA/9oACAERAAEAAsjw8iuBnbNWm+Zv/9k=",
            "/9j/xAAkAAEBAAAADwAAAAAAAAAAAAAAAQIDBAUGBwgJCgsMDQ4PEP/DAAsMAAMAAwEREQD/2gAIAREAAgACyPDyK4rP2atJcl//2Q==",
            "/9j/xAAkAAEBAAAADwAAAAAAAAAAAAAAAQIDBAUGBwgJCgsMDQ4PEP/DAAsMAAMAAwEREQD/2gAIAREAAwACyPDyK4Occ1aRZZ//2Q==",
            "/9j/xAAkAAEBAAAADwAAAAAAAAAAAAAAAQIDBAUGBwgJCgsMDQ4PEP/DAAsMAAMAAwEREQD/2gAIAREABAACyPDyK4nSPNWnWiH/2Q==",
            "/9j/xAAkAAEBAAAADwAAAAAAAAAAAAAAAQIDBAUGBwgJCgsMDQ4PEP/DAAsMAAMAAwEREQD/2gAIAREABQACyPDyK4vPuatOdG//2Q==",
            "/9j/xAAkAAEBAAAADwAAAAAAAAAAAAAAAQIDBAUGBwgJCgsMDQ4PEP/DAAsMAAMAAwEREQD/2gAIAREABgACyPDyK4rSHNWmGY//2Q==",
            "/9j/xAAkAwEBAAAADwAAAAAAAAAAAAAAAQIDBAUGBwgJCgsMDQ4PEP/DAAsMAAMAAwEREQD/2gAIAREwBwACyPDyK4vPWatLs3f/2Q=="
        )
        const val RESTART = "/9j/4QAFRE5H//4ABEFC/8QAJAMBAQAAAA8AAAAAAAAAAAAAAAECAwQFBgcICQoLDA0ODxD/wwALDAAFAAMBEREA/90ABAAG/9oACAERMAYAAOSV6m+K92N+JY2B/wD/0Of65V0Av0AX0/13fl//0eXB8NZqW//Z"
        const val MODULO = "/9j/xAAkAAEBAAAADwAAAAAAAAAAAAAAAQIDBAUGBwgJCgsMDQ4PEP/DAAsQAAIABAEREQD/2gAIAREABAAA+lkwsHC//9k="
        const val STUFFED = "/9j/xAAkAAEBAAAADwAAAAAAAAAAAAAAAQIDBAUGBwgJCgsMDQ4PEP/DAAsQAAEAAgEREQD/2gAIAREAAQAA9/8A+//Z"
    }
}
