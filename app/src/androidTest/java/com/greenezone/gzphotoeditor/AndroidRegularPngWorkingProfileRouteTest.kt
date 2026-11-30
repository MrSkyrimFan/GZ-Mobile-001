package com.greenezone.gzphotoeditor

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.PrecisionWorkingProfiles
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularPngWorkingProfileRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun actualDisplayP3PngKeepsItsProfileThroughNamedReopenAndBoth16BitExports() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val profile = PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.DISPLAY_P3)
        val p3Bytes = fixturePng(profile)
        val conflict = fixturePng(profile, conflict = true)
        val identity = RegularPrecisionSource.Identity(sha256(p3Bytes), p3Bytes.size.toLong(), 3, 2)
        val adjusted = EditDocument(grade = Grade(exposure = -1f))
        val sentinel = byteArrayOf(41, 23, 70, 99)

        RegularDngWorkspace(context).use { fixture ->
            val input = fixture.png("p3-png-source", p3Bytes)
            val incompatible = fixture.png("p3-conflicting-authority", conflict)
            val pngOutput = fixture.png("p3-png-to-srgb", sentinel)
            val tiffOutput = fixture.tiff("p3-png-to-p3-tiff", sentinel)
            val p3PngOutput = fixture.pngInDownloads("p3-png-to-p3-png", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)

            fixture.withEditor(compose) { editor ->
                editor.openPrecisionPng(input)
                editor.exposureValue("+0.00")
                val neutral = editor.awaitRegular { it.precision == identity && it.uri == input }
                assertEquals(RegularPrecisionFormat.PNG16, neutral.precisionFormat)
                assertEquals(EditDocument(), neutral.document)
                editor.openPrecisionPng(incompatible)
                editor.waitText("Could not open photo:", substring = true)
                assertEquals(neutral, editor.awaitRegular { it.ownerId == neutral.ownerId })

                editor.setExposure(-1f, "-1.00")
                val edited = editor.awaitRegular { it.ownerId == neutral.ownerId && it.document == adjusted }
                assertEquals(listOf(EditDocument()), edited.history.undo)
                editor.undo()
                editor.awaitRegular { it.ownerId == neutral.ownerId && it.document == EditDocument() }
                editor.redo()
                editor.awaitRegular { it.ownerId == neutral.ownerId && it.document == adjusted }
                selectProfile()
                editor.waitText(ProfileSummary)
                editor.saveProject(Project)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, Project))
                assertEquals(adjusted, named.content.document)
                editor.awaitRegular { it.savedRef == named.project && it.precision == identity && it.clean == adjusted }
            }

            fixture.withEditor(compose) { editor ->
                val old = editor.awaitRegular { it.savedRef != null && it.precision == identity && it.document == adjusted }
                editor.openProject(Project)
                val opened = editor.awaitRegular { it.ownerId != old.ownerId && it.savedRef == old.savedRef &&
                    it.precision == identity && it.document == adjusted }
                assertEquals(input, opened.uri)
                selectProfile()
                editor.waitText(ProfileSummary)

                editor.sendExport(pngOutput) {
                    assertArrayEquals(sentinel, fixture.read(pngOutput))
                    val held = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val pending = requireNotNull(PhotoExportRequest.decode(held))
                    assertEquals(opened.ownerId, held.nativeOwnerId)
                    assertEquals(identity, pending.precision)
                    assertEquals(RegularPrecisionFormat.PNG16, pending.precisionFormat)
                    assertEquals(adjusted, pending.edits)
                    assertNull(pending.tiffColorSpace)
                }
                editor.waitText("Saved 3 × 2 · 16-bit PNG", substring = true)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                val rgb = readPng16(fixture.read(pngOutput))
                assertSamples(SrgbMinusOneEv, rgb)

                editor.sendTiff("Display P3", tiffOutput) {
                    assertArrayEquals(sentinel, fixture.read(tiffOutput))
                    val held = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val pending = requireNotNull(PhotoExportRequest.decode(held))
                    assertEquals(opened.ownerId, held.nativeOwnerId)
                    assertEquals(identity, pending.precision)
                    assertEquals(PrecisionTiff16.ColorSpace.DISPLAY_P3, pending.tiffColorSpace)
                }
                editor.waitText("16-bit TIFF · Display P3", substring = true)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                val p3 = readDisplayP3Tiff16(fixture.read(tiffOutput), profile)
                assertSamples(P3MinusOneEv, p3)
                assertNotEquals(p3[0], rgb[0])
                assertEquals(0, rgb[5])
                assertTrue(p3[5] > 3_900)

                compose.onNodeWithTag("workspace-options").assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                compose.onNodeWithTag("workspace-command-export_display_p3_png").performScrollTo()
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                lateinit var p3Recipe: String
                editor.deliverPngExport(input) {
                    val record = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(record))
                    assertTrue(request.displayP3Png)
                    assertNull(request.tiffColorSpace)
                    assertEquals(opened.ownerId, record.nativeOwnerId)
                    assertEquals(input, request.source)
                    assertEquals(identity, request.precision)
                    assertEquals(RegularPrecisionFormat.PNG16, request.precisionFormat)
                    assertEquals(adjusted, request.edits)
                    assertEquals(record.recipe, request.encode())
                    p3Recipe = record.recipe
                }
                editor.waitText("Export destination cannot overwrite the original.")
                assertEquals(PendingExportPhase.RETRY, journal.read(ExportWorkspace.PHOTO)?.phase)
                assertArrayEquals(p3Bytes, fixture.read(input))
                compose.onNodeWithText("Retry export").assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                editor.deliverPngExport(p3PngOutput) {
                    val record = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    assertEquals(p3Recipe, record.recipe)
                    assertEquals(opened.ownerId, record.nativeOwnerId)
                    assertTrue(requireNotNull(PhotoExportRequest.decode(record)).displayP3Png)
                    assertArrayEquals(sentinel, fixture.read(p3PngOutput))
                }
                editor.waitText("Saved 3 × 2 · 16-bit PNG · Display P3", substring = true)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                val p3PngBytes = fixture.read(p3PngOutput)
                val p3Png = readPng16(p3PngBytes, profile)
                assertSamples(P3MinusOneEv, p3Png)
                assertSamples(p3, p3Png)
                assertNotEquals(rgb[0], p3Png[0])
                assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })

                val exportedIdentity = RegularPrecisionSource.Identity(sha256(p3PngBytes), p3PngBytes.size.toLong(), 3, 2)
                editor.openPrecisionPng(p3PngOutput, scrollToCommand = true)
                val reopened = editor.awaitRegular { it.ownerId != opened.ownerId &&
                    it.uri == p3PngOutput && it.precision == exportedIdentity }
                assertEquals(EditDocument(), reopened.document)
                selectProfile()
                editor.waitText(ProfileSummary)
                assertEquals(opened.savedRef, ProjectStore.loadNamed(fixture.storage, Project)?.project)
            }
            assertArrayEquals(p3Bytes, fixture.read(input))
            assertArrayEquals(conflict, fixture.read(incompatible))
        }
    }

    private fun selectProfile() {
        compose.onNodeWithTag("regular-develop-tools").performScrollToNode(hasText("Color profile"))
        compose.onNodeWithText("Color profile", substring = false).assertIsDisplayed().assertIsEnabled().performClick()
    }

    private fun fixturePng(icc: ByteArray, conflict: Boolean = false): ByteArray = ByteArrayOutputStream().also { output ->
        DataOutputStream(output).use { png ->
            png.writeLong(0x89504E470D0A1A0AUL.toLong())
            fun chunk(type: String, payload: ByteArray) {
                val name = type.encodeToByteArray()
                png.writeInt(payload.size)
                png.write(name)
                png.write(payload)
                val crc = CRC32().apply {
                    update(name)
                    update(payload)
                }
                png.writeInt(crc.value.toInt())
            }
            chunk("IHDR", ByteBuffer.allocate(13).putInt(3).putInt(2)
                .put(16).put(6).put(0).put(0).put(0).array())
            chunk("iCCP", "Display P3 fixture".encodeToByteArray() + byteArrayOf(0, 0) + compressed(icc))
            if (conflict) chunk("sRGB", byteArrayOf(0))
            val rows = ByteBuffer.allocate(2 * (1 + 3 * 8))
            repeat(2) { y ->
                rows.put(0)
                for (index in y * 12 until (y + 1) * 12) rows.putShort(InputSamples[index].toShort())
            }
            chunk("IDAT", compressed(rows.array()))
            chunk("IEND", ByteArray(0))
        }
    }.toByteArray()

    private fun compressed(data: ByteArray): ByteArray = ByteArrayOutputStream().also { output ->
        DeflaterOutputStream(output).use { it.write(data) }
    }.toByteArray()

    private fun readPng16(bytes: ByteArray, profile: ByteArray? = null): IntArray = DataInputStream(
        bytes.inputStream()
    ).use { png ->
        assertEquals(0x89504E470D0A1A0AUL.toLong(), png.readLong())
        val compressed = ByteArrayOutputStream()
        var header = false
        var srgb = false
        var icc: ByteArray? = null
        while (true) {
            val size = png.readInt()
            val kind = ByteArray(4).also(png::readFully)
            val payload = ByteArray(size).also(png::readFully)
            val crc = CRC32().apply {
                update(kind)
                update(payload)
            }
            assertEquals(crc.value.toInt(), png.readInt())
            when (String(kind, Charsets.US_ASCII)) {
                "IHDR" -> {
                    val ihdr = ByteBuffer.wrap(payload)
                    assertEquals(3, ihdr.int)
                    assertEquals(2, ihdr.int)
                    assertEquals(16, ihdr.get().toInt())
                    assertEquals(6, ihdr.get().toInt())
                    header = true
                }
                "sRGB" -> srgb = true
                "iCCP" -> {
                    assertNull(icc)
                    val end = payload.indexOf(0)
                    assertTrue(end in 1..79 && end + 2 < payload.size)
                    assertEquals("Display P3", String(payload, 0, end, Charsets.ISO_8859_1))
                    assertEquals(0, payload[end + 1].toInt())
                    icc = InflaterInputStream(payload.inputStream(end + 2, payload.size - end - 2)).use { it.readBytes() }
                }
                "cICP" -> error("Unexpected HDR color metadata on SDR PNG")
                "IDAT" -> compressed.write(payload)
                "IEND" -> break
            }
        }
        assertTrue(header)
        if (profile == null) {
            assertTrue(srgb)
            assertNull(icc)
        } else {
            assertFalse(srgb)
            assertArrayEquals(profile, icc)
        }
        assertEquals(-1, png.read())
        DataInputStream(InflaterInputStream(compressed.toByteArray().inputStream())).use { samples ->
            val result = IntArray(24)
            repeat(2) { y ->
                assertEquals(0, samples.readUnsignedByte())
                repeat(12) { i -> result[y * 12 + i] = samples.readUnsignedShort() }
            }
            assertEquals(-1, samples.read())
            result
        }
    }

    private fun readDisplayP3Tiff16(bytes: ByteArray, profile: ByteArray): IntArray {
        val tiff = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x4949, tiff.short.toInt())
        assertEquals(42, tiff.short.toInt())
        tiff.position(tiff.int)
        val entries = tiff.short.toInt()
        val table = buildMap {
            repeat(entries) {
                val tag = tiff.short.toInt() and 65535
                val type = tiff.short.toInt()
                val count = tiff.int
                put(tag, intArrayOf(type, count, tiff.int))
            }
        }
        fun scalar(tag: Int): Int = table.getValue(tag).also { assertEquals(1, it[1]) }[2]
        assertEquals(3, scalar(256))
        assertEquals(2, scalar(257))
        assertEquals(1, scalar(259))
        assertEquals(4, scalar(277))
        assertEquals(48, scalar(279))
        assertEquals(2, scalar(338)) // straight/unassociated alpha
        val depth = table.getValue(258)
        assertEquals(4, depth[1])
        repeat(4) { assertEquals(16, tiff.getShort(depth[2] + it * 2).toInt()) }
        val icc = table.getValue(34_675)
        assertEquals(7, icc[0])
        assertArrayEquals(profile, bytes.copyOfRange(icc[2], icc[2] + icc[1]))
        val source = scalar(273)
        return IntArray(24) { tiff.getShort(source + it * 2).toInt() and 65535 }
    }

    private fun assertSamples(expected: IntArray, actual: IntArray) {
        assertEquals(expected.size, actual.size)
        for (i in expected.indices) {
            if (i % 4 == 3) assertEquals("straight alpha sample $i", expected[i], actual[i])
            else assertEquals("unsigned RGB sample $i", expected[i].toDouble(), actual[i].toDouble(), 1.0)
        }
    }

    private companion object {
        const val Project = "Display P3 PNG checkpoint"
        const val ProfileSummary = "Source · Display P3   Interpreted · Display P3   Working · Display P3"

        val InputSamples = intArrayOf(
            46_000, 23_000, 12_000, 12_345, 62_000, 6_550, 24_000, 54_001, 30_500, 30_500, 30_500, 65_535,
            20_000, 45_000, 12_000, 0, 1_000, 20_000, 42_000, 32_768, 65_535, 32_768, 32_770, 20_221
        )
        // IEC transfer after .5 linear exposure. The sRGB oracle additionally composes the
        // independent W3C Display P3→XYZ D65→sRGB matrix and then clips output RGB only.
        val P3MinusOneEv = intArrayOf(
            33_557, 16_326, 8_086, 12_345, 45_543, 4_003, 17_076, 54_001, 21_945, 21_945, 21_945, 65_535,
            14_079, 32_808, 8_086, 0, 500, 14_079, 30_560, 32_768, 48_192, 23_644, 23_646, 20_221
        )
        val SrgbMinusOneEv = intArrayOf(
            36_133, 15_062, 5_154, 12_345, 49_832, 0, 16_498, 54_001, 21_945, 21_945, 21_945, 65_535,
            0, 33_328, 0, 0, 0, 14_380, 31_701, 32_768, 51_827, 21_805, 22_809, 20_221
        )
        fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
