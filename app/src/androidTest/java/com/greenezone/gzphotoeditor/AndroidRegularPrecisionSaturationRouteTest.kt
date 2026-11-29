package com.greenezone.gzphotoeditor

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingImageRecipe
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSaturationEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularPrecisionSaturationRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun verifiedSaturationCancelsAnUnfinishedDragAndExportsAReopenedHighBitOwner() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = photoRgba16()
        val digest = MessageDigest.getInstance("SHA-256").digest(original)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val identity = RegularPrecisionSource.Identity(digest, original.size.toLong(), WIDTH, HEIGHT)
        val projectName = "Native saturation fixture"
        val untouched = byteArrayOf(73, 25, 88)
        val saturated = RegularPrecisionSaturationEdits(1f)
        RegularDngWorkspace(context).use { fixture ->
            val uri = fixture.png("precision-saturation-source", original)
            val output = fixture.png("precision-saturation-output", untouched)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            lateinit var saved: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openPrecisionPng(uri)
                val before = editor.awaitRegular { it.uri == uri && it.precision == identity }
                editor.exposureValue("+0.00")
                chooseSaturation()
                val slider = compose.onNodeWithContentDescription("Adjust Saturation", substring = false)
                    .assertIsDisplayed().assertIsEnabled()
                val initial = slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
                assertEquals(-1f, initial.range.start, 0f)
                assertEquals(1f, initial.range.endInclusive, 0f)
                slider.performTouchInput {
                    down(0, center)
                    moveTo(0, Offset(width * .30f, center.y), delayMillis = 60)
                    moveTo(0, Offset(width * .16f, center.y), delayMillis = 60)
                }
                try {
                    val draft = slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
                    assertTrue("The held drag must reduce visible saturation before cancellation. Observed " + draft, draft < 0f)
                    compose.onNodeWithContentDescription("Collapse tools").assertIsDisplayed().assertIsEnabled()
                        .performSemanticsAction(SemanticsActions.OnClick) { collapse -> assertTrue(collapse()) }
                    slider.assertDoesNotExist()
                } finally {
                    compose.onRoot().performTouchInput { up(0) }
                }
                compose.onNodeWithContentDescription("Expand tools").assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                chooseSaturation()
                assertEquals(0f, slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
                assertEquals(before, editor.awaitRegular { it.ownerId == before.ownerId })

                slider.performTouchInput { swipe(center, Offset(width - 1f, center.y), durationMillis = 360) }
                assertEquals(1f, slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
                val changed = editor.awaitRegular { it.ownerId == before.ownerId && it.document.precisionSaturation == saturated }
                assertEquals(before.document.copy(precisionSaturation = saturated), changed.document)
                assertEquals(before.history.undo + before.document, changed.history.undo)
                assertThrows(IllegalArgumentException::class.java) { changed.copy(precision = null) }
                editor.undo()
                editor.awaitRegular { it.ownerId == before.ownerId && it.document == before.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == before.ownerId && it.document == changed.document }
                editor.saveProject(projectName)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, projectName))
                assertEquals(changed.document, named.content.document)
                saved = editor.awaitRegular { it.ownerId == before.ownerId && it.savedRef == named.project &&
                    it.document == changed.document && it.clean == changed.document }
            }
            fixture.withEditor(compose) { editor ->
                val cold = editor.awaitRegular { it.ownerId == saved.ownerId && it.savedRef == saved.savedRef &&
                    it.uri == uri && it.precision == identity && it.document == saved.document }
                editor.exposureValue("+0.00")
                editor.openProject(projectName)
                val opened = editor.awaitRegular { it.ownerId != cold.ownerId && it.savedRef == saved.savedRef &&
                    it.uri == uri && it.precision == identity && it.document == saved.document }
                editor.exposureValue("+0.00")
                editor.sendExport(output) {
                    val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(pending))
                    assertEquals(opened.document, request.edits)
                    assertEquals(identity, request.precision)
                    assertEquals(opened.ownerId, pending.nativeOwnerId)
                    assertThrows(IllegalArgumentException::class.java) { request.copy(precision = null) }
                    val wrapper = requireNotNull(PendingImageRecipe.decode(pending.recipe))
                    val invalid = JSONObject(wrapper.payload).put("saturation", "1065353217")
                    assertNull(PhotoExportRequest.decode(pending.copy(
                        recipe = wrapper.copy(payload = invalid.toString()).encode()
                    )))
                    assertArrayEquals(untouched, fixture.read(output))
                }
                editor.waitText("Saved 6 × 4 · 16-bit PNG", substring = true)
                // Independent D65 Y, linear chroma expansion, and IEC 16-bit transfer oracle.
                // Opaque white, straight alpha, and hidden RGB keep their original samples.
                assertRows(fixture.read(output), intArrayOf(
                    64318, 26193, 0, 20001, 0, 39321, 65078, 65535,
                    30999, 31001, 31003, 45000, 0, 2971, 9545, 65535,
                    64000, 59000, 45000, 0, 65535, 65535, 65535, 22222
                ))
                assertArrayEquals(original, fixture.read(uri))
                assertNull(journal.read(ExportWorkspace.PHOTO))
            }
        }
    }

    private fun chooseSaturation() {
        compose.onNodeWithText("Saturation", substring = false).performScrollTo()
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun photoRgba16(): ByteArray {
        val bytes = ByteArrayOutputStream()
        val output = DataOutputStream(bytes)
        output.writeLong(PNG_MAGIC)
        val header = ByteArrayOutputStream()
        DataOutputStream(header).apply {
            writeInt(WIDTH)
            writeInt(HEIGHT)
            write(byteArrayOf(16, 6, 0, 0, 0))
        }
        chunk(output, "IHDR", header.toByteArray())
        chunk(output, "sRGB", byteArrayOf(0))
        val compressed = ByteArrayOutputStream()
        DataOutputStream(DeflaterOutputStream(compressed)).use { data ->
            repeat(HEIGHT) {
                data.writeByte(0)
                STOCK_ROW.forEach(data::writeShort)
            }
        }
        chunk(output, "IDAT", compressed.toByteArray())
        chunk(output, "IEND", byteArrayOf())
        return bytes.toByteArray()
    }

    private fun chunk(output: DataOutputStream, kind: String, data: ByteArray) {
        val tag = kind.toByteArray(Charsets.US_ASCII)
        output.writeInt(data.size)
        output.write(tag)
        output.write(data)
        output.writeInt(CRC32().apply { update(tag); update(data) }.value.toInt())
    }

    private fun assertRows(bytes: ByteArray, expected: IntArray) {
        val imageData = ByteArrayOutputStream()
        var srgb = false
        var imageHeader = false
        DataInputStream(bytes.inputStream()).use { input ->
            assertEquals(PNG_MAGIC, input.readLong())
            while (true) {
                val count = input.readInt()
                check(count in 0..bytes.size)
                val tag = ByteArray(4).also { input.readFully(it) }
                val body = ByteArray(count).also { input.readFully(it) }
                assertEquals(CRC32().apply { update(tag); update(body) }.value.toInt(), input.readInt())
                when (tag.toString(Charsets.US_ASCII)) {
                    "IHDR" -> {
                        imageHeader = true
                        DataInputStream(body.inputStream()).use { header ->
                            assertEquals(WIDTH, header.readInt())
                            assertEquals(HEIGHT, header.readInt())
                            assertArrayEquals(byteArrayOf(16, 6, 0, 0, 0), header.readBytes())
                        }
                    }
                    "sRGB" -> {
                        srgb = true
                        assertArrayEquals(byteArrayOf(0), body)
                    }
                    "IDAT" -> imageData.write(body)
                    "IEND" -> {
                        assertEquals(0, count)
                        break
                    }
                }
            }
            assertEquals(-1, input.read())
        }
        assertEquals(true, imageHeader)
        assertEquals(true, srgb)
        DataInputStream(InflaterInputStream(imageData.toByteArray().inputStream())).use { samples ->
            repeat(HEIGHT) {
                assertEquals(0, samples.readUnsignedByte())
                assertArrayEquals(expected, IntArray(WIDTH * 4) { samples.readUnsignedShort() })
            }
            assertEquals(-1, samples.read())
        }
    }

    private companion object {
        const val WIDTH = 6
        const val HEIGHT = 4
        val PNG_MAGIC = 0x89504E470D0A1A0AuL.toLong()
        val STOCK_ROW = intArrayOf(
            53145, 32460, 18029, 20001, 16666, 37777, 53222, 65535,
            31000, 31001, 31002, 45000, 1000, 3000, 7000, 65535,
            64000, 59000, 45000, 0, 65535, 65535, 65535, 22222
        )
    }
}
