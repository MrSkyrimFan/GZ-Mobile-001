package com.greenezone.gzphotoeditor

import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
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
