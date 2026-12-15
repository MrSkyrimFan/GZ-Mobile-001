package com.greenezone.gzphotoeditor

import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import kotlin.math.pow
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularTiff16RouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun exportsOneDngInTwoManagedTiffGamutsThroughRealDestinations() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        RegularDngWorkspace(context).use { fixture ->
            val original = RegularDngTestBytes.losslessJpeg()
            val source = fixture.sensor("tiff-source", original)
            val sentinel = RegularDngTestBytes.destinationSentinel
            val srgb = fixture.tiff("srgb", sentinel)
            val p3 = fixture.tiff("p3", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            val identity = RegularDngTestBytes.losslessJpegIdentity

            fixture.withEditor(compose) { editor ->
                editor.openDng(source)
                editor.exposureValue("+0.00")
                editor.setExposure(-1f, "-1.00")
                val current = editor.awaitRegular { it.precision == identity && it.document.grade.exposure == -1f }
                for ((choice, output, space) in listOf(
                    Triple("sRGB", srgb, PrecisionTiff16.ColorSpace.SRGB),
                    Triple("Display P3", p3, PrecisionTiff16.ColorSpace.DISPLAY_P3)
                )) {
                    editor.sendTiff(choice, output) {
                        assertArrayEquals(sentinel, fixture.read(output))
                        val record = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                        assertEquals("image/tiff", record.mime)
                        val recovered = requireNotNull(PhotoExportRequest.decode(record))
                        assertEquals(source, recovered.source)
                        assertEquals(identity, recovered.precision)
                        assertEquals(RegularPrecisionFormat.DNG, recovered.precisionFormat)
                        assertEquals(space, recovered.tiffColorSpace)
                        assertEquals(-1f, recovered.edits.grade.exposure, 0f)
                        assertNull(PhotoExportRequest.decode(record.copy(mime = "image/png")))
                    }
                    editor.waitText("Saved 3 × 4 · 16-bit TIFF · $choice", substring = true)
                    assertNull(journal.read(ExportWorkspace.PHOTO))
                    assertEquals(current, editor.awaitRegular { it.ownerId == current.ownerId })
                }
                // Independent D65 Bradford and RGB-to-XYZ matrices, exposed at -1 EV.
                assertTiff(fixture.read(srgb), intArrayOf(25_939, 35_834, 49_786),
                    "eb6cc98bea01536a45646fc1fbe57f0de8ae79440734fea099a9fe5672e2e262")
                assertTiff(fixture.read(p3), intArrayOf(28_022, 35_560, 48_649),
                    "f8ca23ac787e3ea2da1a82b85d2c08c1da3999cb7a6a6eb57ef85116f631c436")
                editor.assertLaunchCounts(dng = 1, ordinary = 0, destination = 2)
                assertArrayEquals(original, fixture.read(source))
            }
        }
    }

    @Test fun taggedSrgbRampRetainsAll512NeutralLevelsInDeliveredTiff16() {
        val width = 32
        val height = 16
        val inputCodes = IntArray(width * height) { index -> 24_001 + index * 3 }
        val original = taggedNeutralRampPng(width, height, inputCodes)
        assertTrue("Ramp PNG must fit in one small fixture file", original.size in 1..4_096)
        val identity = RegularPrecisionSource.Identity(sha256(original), original.size.toLong(), width, height)
        val expectedCodes = IntArray(inputCodes.size) { index ->
            // These codes are all above the sRGB toe. Decode, halve linear light, then encode once.
            val normalized = inputCodes[index] / 65_535.0
            val halfLight = ((normalized + .055) / 1.055).pow(2.4) / 2.0
            ((1.055 * halfLight.pow(1.0 / 2.4) - .055) * 65_535.0).roundToInt()
        }
        assertEquals("The reference must distinguish every authored level", 512, expectedCodes.toSet().size)

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.png("tiff-ramp-source", original)
            val sentinel = RegularDngTestBytes.destinationSentinel
            val output = fixture.tiff("tiff-ramp-output", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            assertArrayEquals("Provider source before input selection", original, fixture.read(source))

            fixture.withEditor(compose) { editor ->
                editor.openPrecisionPng(source, scrollToCommand = true)
                editor.exposureValue("+0.00")
                val opened = editor.awaitRegular {
                    it.uri == source && it.precision == identity && it.precisionFormat == RegularPrecisionFormat.PNG16
                }
                editor.setExposure(-1f, "-1.00")
                val edited = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.uri == source && it.precision == identity &&
                        it.document.grade.exposure == -1f
                }
                editor.sendTiff("sRGB", output) {
                    assertArrayEquals("Destination must be untouched before delivery", sentinel, fixture.read(output))
                    val record = requireNotNull(journal.read(ExportWorkspace.PHOTO)) {
                        "No frozen request after selecting sRGB TIFF"
                    }
                    assertEquals("Frozen request phase", PendingExportPhase.PICKING, record.phase)
                    assertEquals("Frozen destination MIME", "image/tiff", record.mime)
                    val request = requireNotNull(PhotoExportRequest.decode(record)) { "Unusable frozen TIFF request" }
                    assertEquals("Frozen provider source", source, request.source)
                    assertEquals("Frozen native source identity", identity, request.precision)
                    assertEquals("Frozen source format", RegularPrecisionFormat.PNG16, request.precisionFormat)
                    assertEquals("Frozen TIFF output profile", PrecisionTiff16.ColorSpace.SRGB, request.tiffColorSpace)
                    assertEquals("Frozen authored recipe", edited.document, request.edits)
                    assertFalse("This route exports original dimensions", request.sizedPrecision)
                    assertFalse("The gradient does not request output sharpening", request.sharpenTiffOutput)
                }
                val receipt = "Saved $width × $height · 16-bit TIFF · sRGB"
                try {
                    compose.waitUntil("the provider TIFF ramp save receipt: $receipt", 15_000) {
                        compose.onAllNodesWithText(receipt, substring = true).fetchSemanticsNodes().isNotEmpty()
                    }
                } catch (timeout: ComposeTimeoutException) {
                    val diagnostic = runCatching {
                        val phase = journal.read(ExportWorkspace.PHOTO)?.phase
                        val failure = compose.onAllNodesWithText("Export failed:", substring = true)
                            .fetchSemanticsNodes().firstOrNull()?.config
                        "journal phase=$phase, failure=$failure"
                    }.getOrElse { "inspection failed: ${it.message}" }
                    timeout.addSuppressed(AssertionError("TIFF ramp delivery stopped: $diagnostic"))
                    throw timeout
                }
                assertNull("Successful delivery retires the frozen request", journal.read(ExportWorkspace.PHOTO))
                assertTiffRamp(fixture.read(output), width, height, expectedCodes)

                val afterExport = editor.awaitRegular { it.ownerId == edited.ownerId }
                assertEquals("Export retains the mounted provider source", source, afterExport.uri)
                assertEquals("Export retains the native source identity", identity, afterExport.precision)
                assertEquals("Export retains the authored document", edited.document, afterExport.document)
                assertEquals("Export leaves history intact", edited.history, afterExport.history)
                editor.assertLaunchCounts(dng = 0, ordinary = 1, destination = 1)
                assertArrayEquals("TIFF delivery must leave the original PNG byte-identical", original, fixture.read(source))
            }
        }
    }

    private fun taggedNeutralRampPng(width: Int, height: Int, codes: IntArray): ByteArray {
        val header = ByteBuffer.allocate(13).putInt(width).putInt(height)
            .put(byteArrayOf(16, 2, 0, 0, 0)).array()
        val imageData = ByteArrayOutputStream()
        DataOutputStream(DeflaterOutputStream(imageData)).use { rows ->
            for (y in 0 until height) {
                rows.writeByte(0)
                for (x in 0 until width) {
                    val code = codes[y * width + x]
                    repeat(3) { rows.writeShort(code) }
                }
            }
        }
        val png = ByteArrayOutputStream()
        DataOutputStream(png).use { output ->
            fun writeChunk(name: String, values: ByteArray) {
                val type = name.toByteArray(Charsets.US_ASCII)
                output.writeInt(values.size)
                output.write(type)
                output.write(values)
                val crc = CRC32().apply {
                    update(type)
                    update(values)
                }
                output.writeInt(crc.value.toInt())
            }
            output.write(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))
            writeChunk("IHDR", header)
            writeChunk("sRGB", byteArrayOf(1))
            writeChunk("IDAT", imageData.toByteArray())
            writeChunk("IEND", byteArrayOf())
        }
        return png.toByteArray()
    }

    private fun assertTiffRamp(bytes: ByteArray, width: Int, height: Int, expectedCodes: IntArray) {
        val rasterBytes = width * height * 3 * Short.SIZE_BYTES
        assertTrue("Unexpected provider TIFF length: ${bytes.size}",
            bytes.size in (rasterBytes + 132)..(rasterBytes + 64 * 1_024 + 1_024))
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun ushort(offset: Int): Int = data.getShort(offset).toInt() and 0xffff

        assertEquals("TIFF byte order", 0x4949, ushort(0))
        assertEquals("TIFF version", 42, ushort(2))
        val ifd = data.getInt(4)
        assertTrue("Invalid TIFF directory offset: $ifd", ifd in 8..(bytes.size - 6))
        val count = ushort(ifd)
        val ifdEnd = ifd + 2 + 12 * count + 4
        assertTrue("Truncated TIFF directory: count=$count", ifdEnd <= bytes.size)
        val tags = (0 until count).associate { index ->
            val at = ifd + 2 + 12 * index
            ushort(at) to at
        }
        assertEquals("Each TIFF tag must occur once", count, tags.size)
        assertEquals("Exactly one TIFF image directory", 0, data.getInt(ifdEnd - 4))

        fun field(tag: Int): Int = requireNotNull(tags[tag]) { "Delivered TIFF is missing tag $tag" }
        fun scalar(tag: Int): Int {
            val at = field(tag)
            assertEquals("Scalar count for TIFF tag $tag", 1, data.getInt(at + 4))
            return when (val type = ushort(at + 2)) {
                3 -> ushort(at + 8)
                4 -> data.getInt(at + 8)
                else -> error("Unexpected type $type for TIFF tag $tag")
            }
        }
        fun threeShorts(tag: Int): IntArray {
            val at = field(tag)
            assertEquals("SHORT type for TIFF tag $tag", 3, ushort(at + 2))
            assertEquals("Three samples for TIFF tag $tag", 3, data.getInt(at + 4))
            val start = data.getInt(at + 8)
            assertTrue("TIFF tag $tag points outside the value area: $start", start in ifdEnd..(bytes.size - 6))
            return IntArray(3) { channel -> ushort(start + channel * 2) }
        }

        assertEquals("Delivered TIFF width", width, scalar(256))
        assertEquals("Delivered TIFF height", height, scalar(257))
        assertArrayEquals("16-bit RGB fields", intArrayOf(16, 16, 16), threeShorts(258))
        assertEquals("Uncompressed TIFF", 1, scalar(259))
        assertEquals("RGB TIFF interpretation", 2, scalar(262))
        assertEquals("Top-left orientation", 1, scalar(274))
        assertEquals("Opaque RGB channel count", 3, scalar(277))
        assertEquals("Rows in the single strip", height, scalar(278))
        assertEquals("Exact raster byte count", rasterBytes, scalar(279))
        assertEquals("Interleaved channel layout", 1, scalar(284))
        assertArrayEquals("Unsigned samples", intArrayOf(1, 1, 1), threeShorts(339))

        val pixelStart = scalar(273)
        assertTrue("TIFF raster cannot overlap the directory", pixelStart >= ifdEnd)
        assertEquals("The raster consumes the rest of the TIFF", bytes.size - rasterBytes, pixelStart)
        val icc = field(34_675)
        assertEquals("ICC profile field type", 7, ushort(icc + 2))
        val profileSize = data.getInt(icc + 4)
        val profileStart = data.getInt(icc + 8)
        assertTrue("Invalid ICC size: $profileSize", profileSize in 132..(pixelStart - ifdEnd))
        assertTrue("Invalid ICC offset: $profileStart", profileStart in ifdEnd..(pixelStart - profileSize))
        val profile = bytes.copyOfRange(profileStart, profileStart + profileSize)
        assertEquals("Exact embedded sRGB working-profile SHA-256",
            "eb6cc98bea01536a45646fc1fbe57f0de8ae79440734fea099a9fe5672e2e262", sha256(profile))

        val deliveredRedCodes = mutableSetOf<Int>()
        for ((index, expected) in expectedCodes.withIndex()) {
            val pixel = pixelStart + index * 6
            deliveredRedCodes += ushort(pixel)
            for (channel in 0..2) {
                assertEquals("TIFF ramp pixel (${index % width}, ${index / width}) channel $channel",
                    expected, ushort(pixel + channel * 2))
            }
        }
        assertTrue("An 8-bit path produced only ${deliveredRedCodes.size} distinct red codes",
            deliveredRedCodes.size > 256)
        assertEquals("Every authored ramp level survived delivery", 512, deliveredRedCodes.size)
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun assertTiff(bytes: ByteArray, expected: IntArray, profileSha: String) {
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun short(offset: Int) = data.getShort(offset).toInt() and 0xffff
        assertEquals(0x4949, short(0))
        assertEquals(42, short(2))
        val ifd = data.getInt(4)
        val count = short(ifd)
        val entries = (0 until count).associate { index ->
            val at = ifd + 2 + index * 12
            short(at) to at
        }
        assertEquals(count, entries.size)
        assertEquals(0, data.getInt(ifd + 2 + 12 * count))
        fun field(tag: Int) = requireNotNull(entries[tag])
        fun scalar(tag: Int): Int {
            val at = field(tag)
            assertEquals(1, data.getInt(at + 4))
            return when (short(at + 2)) {
                3 -> short(at + 8)
                4 -> data.getInt(at + 8)
                else -> error("Unexpected TIFF scalar type")
            }
        }
        assertEquals(3, scalar(256))
        assertEquals(4, scalar(257))
        assertEquals(1, scalar(259))
        assertEquals(2, scalar(262))
        assertEquals(3, scalar(277))
        assertEquals(1, scalar(284))
        val depth = field(258)
        assertEquals(3, short(depth + 2))
        assertEquals(3, data.getInt(depth + 4))
        assertArrayEquals(intArrayOf(16, 16, 16),
            IntArray(3) { short(data.getInt(depth + 8) + it * 2) })
        val icc = field(34675)
        assertEquals(7, short(icc + 2))
        val length = data.getInt(icc + 4)
        val start = data.getInt(icc + 8)
        val profile = bytes.copyOfRange(start, start + length)
        assertEquals(profileSha, MessageDigest.getInstance("SHA-256").digest(profile)
            .joinToString("") { "%02x".format(it.toInt() and 255) })
        val strip = scalar(273)
        assertEquals(72, scalar(279))
        repeat(12) { pixel ->
            assertArrayEquals(expected, IntArray(3) { short(strip + (pixel * 3 + it) * 2) })
        }
    }
}
