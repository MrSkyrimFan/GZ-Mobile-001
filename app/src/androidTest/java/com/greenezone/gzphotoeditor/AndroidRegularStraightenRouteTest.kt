package com.greenezone.gzphotoeditor

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import com.greenezone.gzphotoeditor.ui.prepareRegularPhoto
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularStraightenRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun straighteningAnOpaqueNativePhotoKeepsItsSourceAndExportsTransparentReopenedGeometry() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = opaqueRgb16()
        val sentinel = byteArrayOf(75, 10, 13, 81)
        val expectedIdentity = RegularPrecisionSource.Identity(
            MessageDigest.getInstance("SHA-256").digest(original).joinToString("") {
                "%02x".format(it.toInt() and 255)
            },
            original.size.toLong(), WIDTH, HEIGHT
        )
        val name = "Precision straighten"
        RegularDngWorkspace(context).use { fixture ->
            val uri = fixture.png("straighten-original", original)
            val output = fixture.png("straighten-output", sentinel)
            lateinit var saved: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openPrecisionPng(uri)
                val before = editor.awaitRegular { it.uri == uri && it.precision == expectedIdentity }
                editor.exposureValue("+0.00")
                compose.onNodeWithText("Straighten", substring = false).performScrollTo().assertIsDisplayed()
                    .assertIsEnabled().performTouchInput { click(center) }
                val slider = compose.onNodeWithContentDescription("Adjust Straighten", substring = false)
                    .assertIsDisplayed().assertIsEnabled()
                slider.performTouchInput { swipe(center, Offset(width - 1f, center.y), durationMillis = 360) }
                assertEquals("Physical Straighten drag", 15f,
                    slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
                val rotated = editor.awaitRegular { it.ownerId == before.ownerId &&
                    it.document.precisionPerspective.straighten == 15f }
                val expected = before.document.copy(
                    precisionPerspective = before.document.precisionPerspective.copy(straighten = 15f)
                )
                assertEquals(expected, rotated.document)
                assertEquals(before.history.undo + before.document, rotated.history.undo)
                assertEquals(expectedIdentity, rotated.precision)
                assertThrows(IllegalArgumentException::class.java) { rotated.copy(precision = null) }
                assertThrows(IllegalArgumentException::class.java) {
                    before.copy(precision = null, history = before.history.copy(undo = listOf(expected)))
                }
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { prepareRegularPhoto(context.contentResolver, uri, expected) }
                }
                editor.undo()
                editor.awaitRegular { it.ownerId == before.ownerId && it.document == before.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == before.ownerId && it.document == expected }

                editor.saveProject(name)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                assertEquals(expected, named.content.document)
                saved = editor.awaitRegular { it.ownerId == before.ownerId && it.savedRef == named.project &&
                    it.document == expected && it.clean == expected }
            }
            fixture.withEditor(compose) { editor ->
                val cold = editor.awaitRegular { it.ownerId == saved.ownerId && it.savedRef == saved.savedRef &&
                    it.uri == uri && it.document == saved.document && it.precision == expectedIdentity }
                editor.exposureValue("+0.00")
                editor.openProject(name)
                val reopened = editor.awaitRegular { it.ownerId != cold.ownerId && it.savedRef == saved.savedRef &&
                    it.uri == uri && it.document == saved.document && it.precision == expectedIdentity }
                editor.exposureValue("+0.00")
                val journal = PendingExportJournal(fixture.storage.filesDir)
                editor.sendExport(output) {
                    val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(pending))
                    assertEquals(reopened.document, request.edits)
                    assertEquals(expectedIdentity, request.precision)
                    assertThrows(IllegalArgumentException::class.java) { request.copy(precision = null) }
                    assertArrayEquals(sentinel, fixture.read(output))
                }
                editor.waitText("Saved 33 × 21 · 16-bit PNG", substring = true)
                val samples = readRgba16(fixture.read(output))
                fun pixel(x: Int, y: Int) = samples.copyOfRange((y * WIDTH + x) * 4, (y * WIDTH + x) * 4 + 4)
                // Independent IEC sRGB inbound/outbound with the +15° inverse pixel mapping.
                // (1,3) draws a fractional footprint from source column zero.
                assertArrayEquals(intArrayOf(0, 0, 0, 0), pixel(0, 0))
                assertArrayEquals(intArrayOf(9000, 24960, 31002, 45834), pixel(1, 3))
                assertArrayEquals(intArrayOf(9468, 23763, 31002, 65535), pixel(2, 2))
                assertArrayEquals(intArrayOf(26776, 27770, 31002, 65535), pixel(16, 10))
                assertArrayEquals(intArrayOf(32645, 24371, 31002, 65535), pixel(22, 8))
                assertArrayEquals(intArrayOf(17983, 32880, 31002, 65535), pixel(7, 13))
                assertNull(journal.read(ExportWorkspace.PHOTO))
                assertArrayEquals(original, fixture.read(uri))
            }
        }
    }

    private fun opaqueRgb16(): ByteArray {
        val result = ByteArrayOutputStream()
        val png = DataOutputStream(result)
        png.write(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))
        val ihdr = ByteArrayOutputStream()
        DataOutputStream(ihdr).apply {
            writeInt(WIDTH)
            writeInt(HEIGHT)
            write(byteArrayOf(16, 2, 0, 0, 0))
        }
        chunk(png, "IHDR", ihdr.toByteArray())
        chunk(png, "sRGB", byteArrayOf(0))
        val compressed = ByteArrayOutputStream()
        DataOutputStream(DeflaterOutputStream(compressed)).use { data ->
            for (y in 0 until HEIGHT) {
                data.writeByte(0)
                for (x in 0 until WIDTH) {
                    data.writeShort(9000 + x * 1111)
                    data.writeShort(18000 + y * 977)
                    data.writeShort(31002)
                }
            }
        }
        chunk(png, "IDAT", compressed.toByteArray())
        chunk(png, "IEND", byteArrayOf())
        return result.toByteArray()
    }

    private fun chunk(output: DataOutputStream, name: String, body: ByteArray) {
        val type = name.toByteArray(Charsets.US_ASCII)
        output.writeInt(body.size)
        output.write(type)
        output.write(body)
        output.writeInt(CRC32().apply { update(type); update(body) }.value.toInt())
    }

    private fun readRgba16(bytes: ByteArray): IntArray {
        val input = DataInputStream(bytes.inputStream())
        val signature = ByteArray(8).also { input.readFully(it) }
        assertArrayEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10), signature)
        val idat = ByteArrayOutputStream()
        var headers = 0
        var profiles = 0
        while (true) {
            val size = input.readInt()
            check(size in 0..bytes.size)
            val type = ByteArray(4).also { input.readFully(it) }
            val body = ByteArray(size).also { input.readFully(it) }
            assertEquals(CRC32().apply { update(type); update(body) }.value.toInt(), input.readInt())
            when (type.toString(Charsets.US_ASCII)) {
                "IHDR" -> {
                    headers++
                    val header = DataInputStream(body.inputStream())
                    assertEquals(WIDTH, header.readInt())
                    assertEquals(HEIGHT, header.readInt())
                    assertArrayEquals(byteArrayOf(16, 6, 0, 0, 0), ByteArray(5).also { header.readFully(it) })
                }
                "sRGB" -> {
                    profiles++
                    assertArrayEquals(byteArrayOf(0), body)
                }
                "IDAT" -> idat.write(body)
                "IEND" -> break
            }
        }
        assertEquals(-1, input.read())
        assertEquals(1, headers)
        assertEquals(1, profiles)
        return DataInputStream(InflaterInputStream(idat.toByteArray().inputStream())).use { pixels ->
            val output = IntArray(WIDTH * HEIGHT * 4)
            for (y in 0 until HEIGHT) {
                assertEquals(0, pixels.readUnsignedByte())
                for (index in 0 until WIDTH * 4) output[y * WIDTH * 4 + index] = pixels.readUnsignedShort()
            }
            assertEquals(-1, pixels.read())
            output
        }
    }

    private companion object {
        const val WIDTH = 33
        const val HEIGHT = 21
    }
}
