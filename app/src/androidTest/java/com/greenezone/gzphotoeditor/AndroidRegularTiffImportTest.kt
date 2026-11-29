package com.greenezone.gzphotoeditor

import android.util.Base64
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.InflaterInputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularTiffImportTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun opensManagedTiffExportsExactPngAndReopensTheProtectedNamedSource() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val input = Base64.decode(P3_SOURCE, Base64.DEFAULT)
        assertEquals(IDENTITY.sha256, MessageDigest.getInstance("SHA-256").digest(input)
            .joinToString("") { "%02x".format(it.toInt() and 255) })
        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.tiff("p3-source", input)
            val invalid = fixture.tiff("unsupported", input.copyOf(32))
            val ordinary = fixture.png("ordinary", RegularDngTestBytes.regularPng())
            val sentinel = RegularDngTestBytes.destinationSentinel
            val output = fixture.png("from-tiff", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            fixture.withEditor(compose) { editor ->
                editor.openTiff(source)
                editor.exposureValue("+0.00")
                val opened = editor.awaitRegular { it.uri == source && it.precision == IDENTITY }
                assertEquals(RegularPrecisionFormat.TIFF16, opened.precisionFormat)

                editor.setExposure(-1f, "-1.00")
                editor.sendExport(output) {
                    assertArrayEquals(sentinel, fixture.read(output))
                    val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val recovered = requireNotNull(PhotoExportRequest.decode(pending))
                    assertEquals(RegularPrecisionFormat.TIFF16, recovered.precisionFormat)
                    assertEquals(IDENTITY, recovered.precision)
                    assertEquals("image/png", pending.mime)
                    assertEquals(-1f, recovered.edits.grade.exposure, 0f)
                }
                editor.waitText("Saved 2 × 2 · 16-bit PNG", substring = true)
                assertSrgbPng(fixture.read(output))
                assertNull(journal.read(ExportWorkspace.PHOTO))

                editor.saveProject("Managed TIFF")
                val saved = editor.awaitRegular { it.savedRef?.name == "Managed TIFF" }
                assertEquals(IDENTITY, saved.precision)
                editor.openTiff(invalid)
                editor.waitText("This TIFF is unsupported or unreadable. Your current work is unchanged.")
                assertEquals(saved, editor.awaitRegular { it.ownerId == saved.ownerId })
                editor.openTiff(null)
                assertEquals(saved, editor.awaitRegular { it.ownerId == saved.ownerId })

                editor.openOrdinary(ordinary)
                editor.awaitRegular { it.uri == ordinary && it.precision == null }
                editor.openProject("Managed TIFF")
                val reopened = editor.awaitRegular { it.uri == source && it.savedRef == saved.savedRef }
                assertEquals(IDENTITY, reopened.precision)
                assertEquals(RegularPrecisionFormat.TIFF16, reopened.precisionFormat)
                assertEquals(saved.document, reopened.document)
                editor.exposureValue("-1.00")
                editor.assertLaunchCounts(dng = 0, ordinary = 1, destination = 1, tiff = 3)
                assertArrayEquals(input, fixture.read(source))
            }
        }
    }

    private fun assertSrgbPng(bytes: ByteArray) {
        val encodedRows = ByteArrayOutputStream()
        val order = mutableListOf<String>()
        DataInputStream(bytes.inputStream()).use { png ->
            assertEquals(0x89504E470D0A1A0AuL.toLong(), png.readLong())
            while (true) {
                val length = png.readInt()
                assertTrue(length in 0..1024)
                val type = ByteArray(4).also(png::readFully)
                val data = ByteArray(length).also(png::readFully)
                assertEquals(CRC32().apply { update(type); update(data) }.value.toInt(), png.readInt())
                val name = type.toString(Charsets.US_ASCII)
                order += name
                when (name) {
                    "IHDR" -> DataInputStream(data.inputStream()).use {
                        assertEquals(2, it.readInt())
                        assertEquals(2, it.readInt())
                        assertArrayEquals(byteArrayOf(16, 6, 0, 0, 0), it.readBytes())
                    }
                    "sRGB" -> assertArrayEquals(byteArrayOf(0), data)
                    "gAMA" -> assertEquals(45_455, DataInputStream(data.inputStream()).readInt())
                    "IDAT" -> encodedRows.write(data)
                    "IEND" -> {
                        assertEquals(0, length)
                        assertEquals(-1, png.read())
                        break
                    }
                    else -> error("Unexpected PNG chunk $name")
                }
            }
        }
        assertEquals(listOf("IHDR", "sRGB", "gAMA", "IDAT", "IEND"), order)
        val expected = intArrayOf(31_928, 313, 34_185, 0, 52_761, 0, 0, 32_769,
            0, 15_278, 38_852, 1, 0, 31_110, 24_007, 65_535)
        DataInputStream(InflaterInputStream(encodedRows.toByteArray().inputStream())).use { raw ->
            repeat(2) { row ->
                assertEquals(0, raw.readUnsignedByte())
                assertArrayEquals(expected.copyOfRange(row * 8, row * 8 + 8),
                    IntArray(8) { raw.readUnsignedShort() })
            }
            assertEquals(-1, raw.read())
        }
    }

    private companion object {
        val IDENTITY = RegularPrecisionSource.Identity(
            "d4ed899d20ab09a6329aa210b9d4c62ce7d00682207c7de11a0f3934e5d0d00c", 864L, 2, 2
        )
        const val P3_SOURCE =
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
    }
}
