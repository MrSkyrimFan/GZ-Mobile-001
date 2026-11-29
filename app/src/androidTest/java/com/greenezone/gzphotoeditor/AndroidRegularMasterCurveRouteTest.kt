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
import com.greenezone.gzphotoeditor.editor.RegularPrecisionCurveEdits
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
class AndroidRegularMasterCurveRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun physicalNativeMasterCurveKeepsAdjacentSixteenBitValuesAfterNamedReopenAndExport() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = photoRgba16()
        val digest = MessageDigest.getInstance("SHA-256").digest(original).joinToString("") { "%02x".format(it.toInt() and 255) }
        val identity = RegularPrecisionSource.Identity(digest, original.size.toLong(), WIDTH, HEIGHT)
        val name = "Native master curve"
        val otherName = "Protected curve peer"
        val other = photoRgba16(STOCK_ROW.copyOf().apply { this[0] = 23000 })
        val otherSha = MessageDigest.getInstance("SHA-256").digest(other).joinToString("") { "%02x".format(it.toInt() and 255) }
        val otherIdentity = RegularPrecisionSource.Identity(otherSha, other.size.toLong(), WIDTH, HEIGHT)
        val sentinel = byteArrayOf(93, 52, 38, 40)
        val chosen = RegularPrecisionCurveEdits(quarter = .5f)
        RegularDngWorkspace(context).use { fixture ->
            val uri = fixture.png("curve-rgba16-original", original)
            val otherUri = fixture.png("curve-rgba16-peer", other)
            val output = fixture.png("curve-rgba16-output", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            lateinit var saved: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openPrecisionPng(otherUri)
                val peer = editor.awaitRegular { it.uri == otherUri && it.precision == otherIdentity }
                editor.exposureValue("+0.00")
                editor.setExposure(.25f, "+0.25")
                val peerEdit = editor.awaitRegular {
                    it.ownerId == peer.ownerId && it.document.grade.exposure == .25f
                }
                editor.saveProject(otherName)
                val peerNamed = requireNotNull(ProjectStore.loadNamed(fixture.storage, otherName))
                editor.awaitRegular { it.ownerId == peer.ownerId && it.savedRef == peerNamed.project &&
                    it.clean == peerEdit.document }
                editor.openPrecisionPng(uri)
                val before = editor.awaitRegular { it.uri == uri && it.precision == identity }
                editor.exposureValue("+0.00")
                touch("Master curve")
                compose.onNodeWithTag("regular-master-curve-graph").assertIsDisplayed()
                touch("25% input")
                val slider = compose.onNodeWithContentDescription("Adjust 25% output", substring = false)
                    .assertIsDisplayed().assertIsEnabled()
                assertEquals(.5f, slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
                    .range.endInclusive, 0f)
                slider.performTouchInput {
                    down(0, center)
                    moveTo(0, Offset(width * .68f, center.y), delayMillis = 60)
                    moveTo(0, Offset(width * .82f, center.y), delayMillis = 60)
                }
                try {
                    val draft = slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
                    assertTrue("The held drag must move the live quarter output from 0.25. Observed " + draft, draft > .25f)
                    // Invoke the public accessibility control while the real slider pointer is still down.
                    compose.onNodeWithContentDescription("Collapse tools").assertIsDisplayed().assertIsEnabled()
                        .performSemanticsAction(SemanticsActions.OnClick) { collapse -> assertTrue(collapse()) }
                    compose.onNodeWithTag("regular-master-curve-graph").assertDoesNotExist()
                } finally {
                    compose.onRoot().performTouchInput { up(0) }
                }
                compose.onNodeWithContentDescription("Expand tools").assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                touch("Master curve")
                touch("25% input")
                assertEquals(.25f, slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
                assertEquals(before, editor.awaitRegular { it.ownerId == before.ownerId })

                slider.performTouchInput { swipe(center, Offset(width - 1f, center.y), durationMillis = 360) }
                assertEquals(.5f, slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
                val curved = editor.awaitRegular { it.ownerId == before.ownerId && it.document.precisionCurve == chosen }
                assertEquals(before.document.copy(precisionCurve = chosen), curved.document)
                assertEquals(before.history.undo + before.document, curved.history.undo)
                assertEquals(identity, curved.precision)
                assertThrows(IllegalArgumentException::class.java) { curved.copy(precision = null) }
                editor.undo()
                editor.awaitRegular { it.ownerId == before.ownerId && it.document == before.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == before.ownerId && it.document == curved.document }
                editor.saveProject(name)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                assertEquals(curved.document, named.content.document)
                saved = editor.awaitRegular { it.ownerId == before.ownerId && it.savedRef == named.project &&
                    it.document == curved.document && it.clean == curved.document }
            }
            fixture.withEditor(compose) { editor ->
                val cold = editor.awaitRegular { it.ownerId == saved.ownerId && it.savedRef == saved.savedRef &&
                    it.uri == uri && it.precision == identity && it.document == saved.document }
                editor.exposureValue("+0.00")
                editor.openProject(name)
                val opened = editor.awaitRegular { it.ownerId != cold.ownerId && it.savedRef == saved.savedRef &&
                    it.uri == uri && it.precision == identity && it.document == saved.document }
                editor.exposureValue("+0.00")
                val expiredExposureReset = retainedClick("Reset")
                touch("Master curve")
                val expiredCurveReset = retainedClick("Reset curve")
                editor.sendExport(output) {
                    val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(pending))
                    assertEquals(opened.document, request.edits)
                    assertEquals(identity, request.precision)
                    assertEquals(opened.ownerId, pending.nativeOwnerId)
                    assertThrows(IllegalArgumentException::class.java) { request.copy(precision = null) }
                    val wrapper = requireNotNull(PendingImageRecipe.decode(pending.recipe))
                    val invalid = JSONObject(wrapper.payload).put("masterCurve", RegularPrecisionCurveEdits().wire())
                    assertNull(PhotoExportRequest.decode(pending.copy(
                        recipe = wrapper.copy(payload = invalid.toString()).encode()
                    )))
                    assertArrayEquals(sentinel, fixture.read(output))
                }
                editor.waitText("Saved 6 × 4 · 16-bit PNG", substring = true)
                // Independent Hermite and sRGB transfer. The first two inputs differ by one
                // 16-bit code and remain distinct at the destination. Alpha and hidden RGB are exact.
                assertRows(fixture.read(output), intArrayOf(
                    30524, 30524, 30524, 32768, 30525, 30525, 30525, 65535,
                    47354, 47354, 47354, 50000, 48769, 48769, 48769, 65535,
                    64000, 59000, 45000, 0, 62206, 46631, 21321, 12345
                ))
                assertArrayEquals(original, fixture.read(uri))
                assertNull(journal.read(ExportWorkspace.PHOTO))

                // Hold real mounted callbacks across actual named Open on the same Activity.
                editor.openProject(otherName)
                val peer = editor.awaitRegular { it.ownerId != opened.ownerId && it.uri == otherUri &&
                    it.precision == otherIdentity && it.document.grade.exposure == .25f && it.savedRef != null }
                compose.runOnIdle {
                    expiredCurveReset()
                    expiredExposureReset()
                }
                editor.exposureValue("+0.25")
                assertEquals(peer, editor.awaitRegular { it.ownerId == peer.ownerId })
                assertArrayEquals(other, fixture.read(otherUri))
            }
        }
    }

    private fun retainedClick(label: String): () -> Boolean = requireNotNull(
        compose.onNodeWithText(label, substring = false).assertIsDisplayed().assertIsEnabled()
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action
    )

    private fun touch(label: String) {
        compose.onNodeWithText(label, substring = false).performScrollTo()
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun photoRgba16(row: IntArray = STOCK_ROW): ByteArray {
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
                row.forEach(data::writeShort)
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
            20000, 20000, 20000, 32768, 20001, 20001, 20001, 65535,
            32769, 32769, 32769, 50000, 50000, 50000, 50000, 65535,
            64000, 59000, 45000, 0, 64000, 48000, 22000, 12345
        )
    }
}
