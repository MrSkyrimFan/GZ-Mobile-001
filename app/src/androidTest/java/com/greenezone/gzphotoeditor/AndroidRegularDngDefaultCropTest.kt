package com.greenezone.gzphotoeditor

import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.InflaterInputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularDngDefaultCropTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun actualOddDefaultCropKeepsNeighborInterpolationAndExactNamedDngPixels() {
        val bytes = Base64.getDecoder().decode(FIXTURE)
        val fractionalOrigin = bytes.copyOf().apply {
            // Origin H changes from 3/3 to 3/6, with all sample bytes and other tags intact.
            ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).putInt(386, 6)
        }
        assertEquals(IDENTITY.byteLength, bytes.size.toLong())
        assertEquals(IDENTITY.sha256, MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) })
        val neutral = EditDocument()
        val reduced = EditDocument(grade = Grade(exposure = -1f))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        RegularDngWorkspace(context).use { fixture ->
            val active = fixture.sensor("odd-default-crop", bytes)
            val rejected = fixture.sensor("fractional-default-crop", fractionalOrigin)
            val ordinaryBytes = RegularDngTestBytes.regularPng()
            val ordinary = fixture.png("ordinary", ordinaryBytes)
            val sentinel = RegularDngTestBytes.destinationSentinel
            val output = fixture.png("default-crop-export", sentinel)
            lateinit var savedOwner: String
            fixture.withEditor(compose) { editor ->
                editor.openDng(active)
                editor.exposureValue("+0.00")
                val opened = editor.awaitRegular { it.uri == active && it.precision == IDENTITY }
                assertEquals(RegularPrecisionFormat.DNG, opened.precisionFormat)
                assertEquals(neutral, opened.document)
                editor.setExposure(-1f, "-1.00")
                editor.undo()
                editor.exposureValue("+0.00")
                editor.redo()
                editor.exposureValue("-1.00")
                val edited = editor.awaitRegular { it.ownerId == opened.ownerId && it.document == reduced }
                assertEquals(listOf(neutral), edited.history.undo)
                assertTrue(edited.history.redo.isEmpty())
                assertEquals(IDENTITY, edited.precision)

                editor.saveProject(PROJECT)
                val saved = requireNotNull(ProjectStore.loadNamed(fixture.storage, PROJECT))
                val manifest = requireNotNull(saved.content.linkedWork)
                val record = runBlocking {
                    when (val result = fixture.store.loadNamed(manifest, saved.project)) {
                        is NativeWorkResult.Ok -> requireNotNull(result.value.regular)
                        is NativeWorkResult.Failed -> error("The default-crop DNG could not reopen: " + result.reason)
                    }
                }
                assertEquals(active, record.uri)
                assertEquals(reduced, record.clean)
                assertEquals(IDENTITY, record.precision)
                assertEquals(RegularPrecisionFormat.DNG, record.precisionFormat)
                val savedWorking = editor.awaitRegular { it.savedRef == saved.project && it.clean == reduced }
                savedOwner = savedWorking.ownerId

                editor.openDng(rejected)
                editor.waitText("This DNG is unsupported or unreadable. Your current work is unchanged.")
                assertEquals(savedWorking, editor.awaitRegular { it.ownerId == savedOwner })
                assertArrayEquals(sentinel, fixture.read(output))
                assertArrayEquals(bytes, fixture.read(active))
                assertArrayEquals(fractionalOrigin, fixture.read(rejected))
            }
            fixture.withEditor(compose) { editor ->
                editor.exposureValue("-1.00")
                val recovered = editor.awaitRegular { it.uri == active && it.ownerId == savedOwner }
                assertEquals(IDENTITY, recovered.precision)
                editor.openOrdinary(ordinary)
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isNotEmpty()
                }
                val other = editor.awaitRegular { it.uri == ordinary }
                assertNull(other.precision)
                editor.openProject(PROJECT)
                editor.exposureValue("-1.00")
                val reopened = editor.awaitRegular { it.uri == active && it.precision == IDENTITY }
                assertNotEquals(savedOwner, reopened.ownerId)
                assertNotEquals(other.ownerId, reopened.ownerId)
                assertEquals(RegularPrecisionFormat.DNG, reopened.precisionFormat)
                assertEquals(reduced, reopened.document)
                assertEquals(reduced, reopened.clean)
                assertEquals(listOf(neutral), reopened.history.undo)
                assertTrue(reopened.history.redo.isEmpty())

                val journal = PendingExportJournal(fixture.storage.filesDir)
                editor.sendExport(output) {
                    assertArrayEquals(sentinel, fixture.read(output))
                    val request = requireNotNull(PhotoExportRequest.decode(requireNotNull(journal.read(ExportWorkspace.PHOTO))))
                    assertEquals(IDENTITY, request.precision)
                    assertEquals(RegularPrecisionFormat.DNG, request.precisionFormat)
                    assertEquals(reduced, request.edits)
                }
                editor.waitText("Saved 3 × 2 · 16-bit PNG", substring = true)
                assertCropPixels(fixture.read(output))
                assertNull(journal.read(ExportWorkspace.PHOTO))
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
                assertArrayEquals(bytes, fixture.read(active))
                assertArrayEquals(ordinaryBytes, fixture.read(ordinary))
                assertArrayEquals(fractionalOrigin, fixture.read(rejected))
            }
        }
    }

    private fun assertCropPixels(bytes: ByteArray) {
        val compressed = ByteArrayOutputStream()
        val chunks = mutableListOf<String>()
        DataInputStream(bytes.inputStream()).use { png ->
            assertEquals(0x89504E470D0A1A0AuL.toLong(), png.readLong())
            while (true) {
                val size = png.readInt()
                assertTrue(size in 0..1_024)
                val kind = ByteArray(4).also(png::readFully)
                val data = ByteArray(size).also(png::readFully)
                val expectedCrc = CRC32().apply { update(kind); update(data) }.value.toInt()
                assertEquals(expectedCrc, png.readInt())
                val name = kind.toString(Charsets.US_ASCII)
                chunks += name
                when (name) {
                    "IHDR" -> DataInputStream(data.inputStream()).use {
                        assertEquals(3, it.readInt())
                        assertEquals(2, it.readInt())
                        assertArrayEquals(byteArrayOf(16, 2, 0, 0, 0), it.readBytes())
                    }
                    "sRGB" -> assertArrayEquals(byteArrayOf(0), data)
                    "gAMA" -> assertEquals(45_455, DataInputStream(data.inputStream()).readInt())
                    "IDAT" -> compressed.write(data)
                    "IEND" -> {
                        assertEquals(0, size)
                        assertEquals(-1, png.read())
                        break
                    }
                    else -> error("Unexpected PNG chunk " + name)
                }
            }
        }
        assertEquals(listOf("IHDR", "sRGB", "gAMA", "IDAT", "IEND"), chunks)
        // Independent ActiveArea neighbors and black phases on the 5 × 5 lattice.
        // Stored ColorMatrix1 is XYZ D65→sRGB and AsShotNeutral is (1, 1, 1), so apply
        // -1 EV to each camera mean divided by (1024 - 40), then the sRGB transfer.
        val expected = listOf(
            intArrayOf(20884, 27927, 34127, 22152, 28789, 35034, 23985, 30186, 35913),
            intArrayOf(22726, 29292, 35493, 24091, 30581, 36483, 25952, 31731, 37441)
        )
        DataInputStream(InflaterInputStream(compressed.toByteArray().inputStream())).use { rows ->
            for (row in expected) {
                assertEquals(0, rows.readUnsignedByte())
                assertArrayEquals(row, IntArray(9) { rows.readUnsignedShort() })
            }
            assertEquals(-1, rows.read())
        }
    }

    private companion object {
        const val PROJECT = "DNG default crop fixture"
        val IDENTITY = RegularPrecisionSource.Identity(
            "cbf7270a7f2b8501eff82b73ee6c7d323757231eb9479db6bc8c402d6807558d", 597, 3, 2
        )
        // Independently encoded II TIFF, 7 × 7 packed Bayer, ActiveArea of 5 × 5,
        // integer-rational origin (1,1) and explicit 3 × 2 default crop.
        const val FIXTURE =
            "SUkqAAgAAAAaAP4ABAABAAAAAAAAAAABBAABAAAABwAAAAEBBAABAAAABwAAAAIBAwABAAAADAAAAAMBAwABAAAAAQAAAAYB" +
            "AwABAAAAI4AAAAoBAwABAAAAAQAAABEBBAADAAAARgEAABIBAwABAAAAAQAAABUBAwABAAAAAQAAABYBBAABAAAAAwAAABcB" +
            "BAADAAAAUgEAAI2CAwACAAAAAgACAI6CAQAEAAAAAAEBAhLGAQAEAAAAAQcBABPGAQAEAAAAAQAAABTGAgAYAAAAXgEAABnG" +
            "AwACAAAAAgACABrGAwAEAAAAdgEAAB3GBAABAAAAAAQAAB/GBQACAAAAfgEAACDGBAACAAAAjgEAACHGCgAJAAAAlgEAACjG" +
            "BQADAAAA3gEAAFrGAwABAAAAFQAAAI3GBAAEAAAA9gEAAAAAAAAGAgAAKAIAAEoCAAAhAAAAIQAAAAsAAABJbmRlcGVuZGVu" +
            "dCBJbnNldCBCYXllcgAQABgAIAAoAAMAAAADAAAABQAAAAUAAAADAAAAAgAAAB8yAAB3DwAAt/7//9YAAABK+P//dw8AALsA" +
            "8//aaA0A6ycZANpoDQCnjgAA2mgNAMECAACBMQAA5/X//4ExAADBAgAAmwIAAAEAAAABAAAAAQAAAAEAAAABAAAAAQAAAAEA" +
            "AAABAAAABgAAAAYAAADqfqfqfqfqfqfqf+pwgxJQpRUw3+p/6nE1H0FfIqGh6n8A6nC5FjDrGhE16n/qcX8kYbkowgvqf+px" +
            "FxyRWSFxs+p/AOp+p+p+p+p+p+p/"
    }
}
