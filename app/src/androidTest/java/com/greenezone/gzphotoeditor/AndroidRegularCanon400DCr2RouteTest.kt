package com.greenezone.gzphotoeditor

import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CanonCr2Layout
import com.greenezone.gzphotoeditor.editor.CanonCr2Malformed
import com.greenezone.gzphotoeditor.editor.CanonCr2Sensor
import com.greenezone.gzphotoeditor.editor.CanonCr2Unsupported
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularCanon400DCr2RouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun twelveBitCanon400dDevelopsAndReopensWithNativePngAndWideColorTiff() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val assets = instrumentation.context.assets
        val original = assets.open("raw_samples/canon_400d_raw_pixls_1764.cr2").use { it.readBytes() }
        val anchors = readCanonCr2Anchors(assets, "raw_samples/canon_400d_color_anchors.json")
        val witness = CanonCr2Rgb16Witness(WIDTH, HEIGHT)
        val originalSha = MessageDigest.getInstance("SHA-256").digest(original).toHexString()
        assertEquals("0e752ddaf81795885efc6443c78e5fee4d5f8f00c8d979ef20e235424f98d595", originalSha)
        assertEquals(10_968_989, original.size)
        assertEquals(11, anchors.size)
        assertExactSensor(original)
        assertOversizedMakerNoteRefused(original)
        assertTrue(anchors.any { !it.srgb.contentEquals(it.p3) })
        val identity = RegularPrecisionSource.Identity(originalSha, original.size.toLong(), WIDTH, HEIGHT)
        val sentinel = byteArrayOf(71, 9, 51, 3)
        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.cr2("canon-400d-original", original)
            val rejected = assets.open("raw_samples/canon_350d_raw_pixls_758.cr2").use {
                fixture.cr2("other-supported-camera", it.readBytes())
            }
            // This CC0 file's ColorData3 word zero is the format revision.
            val metadata = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(1, metadata.getShort(COLOR_DATA).toInt())
            val unsupportedRevision = try {
                metadata.putShort(COLOR_DATA, 2)
                fixture.cr2("canon-400d-color-revision", original)
            } finally {
                metadata.putShort(COLOR_DATA, 1)
            }
            val calibrationError = assertThrows(CanonCr2Unsupported::class.java) {
                requireNotNull(resolver.openInputStream(unsupportedRevision)).use {
                    CanonCr2Sensor.open(it, CanonCr2Layout.EOS_400D)
                }
            }
            assertEquals("This CR2 color metadata revision is unsupported.", calibrationError.message)
            val png = fixture.png("canon-400d-native-png", sentinel)
            val tiff = fixture.tiff("canon-400d-native-p3-tiff", sentinel)
            lateinit var saved: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openCanon400dCr2(source)
                val opened = editor.awaitRegular { it.uri == source && it.precision == identity }
                assertEquals(RegularPrecisionFormat.CANON_400D_CR2, opened.precisionFormat)
                editor.exposureValue("+0.00")
                val rejectedNotice = "This Canon EOS 400D CR2 is unsupported or unreadable. Your current work is unchanged."
                editor.openCanon400dCr2(rejected)
                editor.waitText(rejectedNotice)
                assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })
                compose.waitUntil(15_000) { compose.onAllNodesWithText(rejectedNotice).fetchSemanticsNodes().isEmpty() }
                editor.openCanon400dCr2(unsupportedRevision)
                editor.waitText(rejectedNotice)
                assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })
                editor.openCanon400dCr2(null)
                assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })
                editor.setExposure(.5f, "+0.50")
                val exposed = editor.awaitRegular { it.ownerId == opened.ownerId && it.document.grade.exposure == .5f }
                assertEquals(opened.document, exposed.history.undo.last())
                editor.undo()
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document == opened.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document == exposed.document }
                editor.saveProject(PROJECT)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, PROJECT))
                assertEquals(exposed.document, named.content.document)
                saved = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.savedRef == named.project && it.clean == exposed.document
                }
            }
            fixture.withEditor(compose) { editor ->
                val restored = editor.awaitRegular { it.ownerId == saved.ownerId && it.savedRef == saved.savedRef }
                assertEquals(source, restored.uri)
                editor.openProject(PROJECT)
                val reopened = editor.awaitRegular {
                    it.ownerId != saved.ownerId && it.savedRef == saved.savedRef && it.document == saved.document
                }
                assertNotEquals(saved.ownerId, reopened.ownerId)
                assertEquals(saved.history, reopened.history)
                assertEquals(saved.reset, reopened.reset)
                assertEquals(identity, reopened.precision)
                editor.exposureValue("+0.50")
                val journal = PendingExportJournal(fixture.storage.filesDir)
                editor.sendExport(png) {
                    val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(pending))
                    assertEquals(reopened.ownerId, pending.nativeOwnerId)
                    assertEquals(RegularPrecisionFormat.CANON_400D_CR2, request.precisionFormat)
                    assertEquals(identity, request.precision)
                    assertEquals(reopened.document, request.edits)
                    assertArrayEquals(sentinel, fixture.read(png))
                }
                waitForOutput("Saved 3888 × 2592 · 16-bit PNG")
                witness.assertPng(resolver, png, fixture.storage.cacheDir, anchors)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                editor.sendTiff("Display P3", tiff) { assertArrayEquals(sentinel, fixture.read(tiff)) }
                waitForOutput("Saved 3888 × 2592 · 16-bit TIFF · Display P3")
                witness.assertTiff(resolver, tiff, anchors)
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
            }
            assertArrayEquals(original, fixture.read(source))
        }
    }

    private fun assertExactSensor(original: ByteArray) {
        val sensor = original.inputStream().use { CanonCr2Sensor.open(it, CanonCr2Layout.EOS_400D) }
        assertEquals(listOf(255, 255, 255, 255), sensor.blackLevels)
        assertEquals(3726, sensor.whiteLevel)
        assertEquals(listOf(1024.0 / 2479, 1.0, 1024.0 / 1393), sensor.asShotNeutral)
        val digest = MessageDigest.getInstance("SHA-256")
        val row = ByteBuffer.allocate(3948 * 2)
        for (y in 0 until 2622) {
            row.clear()
            for (x in 0 until 3948) row.putShort(sensor.rawSample(x, y).toShort())
            digest.update(row.array())
        }
        assertEquals("b08a2cd6275bca1f37cf26459403065a94c86f0be4af0653d6ebe918ddc8ef91",
            digest.digest().toHexString())
    }

    private fun assertOversizedMakerNoteRefused(original: ByteArray) {
        val header = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN)
        val originalCount = header.getInt(MAKER_NOTE_COUNT)
        assertEquals(76_646, originalCount)
        try {
            header.putInt(MAKER_NOTE_COUNT, CanonCr2Layout.EOS_400D.makerNoteLimit.toInt() + 1)
            val error = assertThrows(CanonCr2Malformed::class.java) {
                original.inputStream().use { CanonCr2Sensor.open(it, CanonCr2Layout.EOS_400D) }
            }
            assertEquals("The Canon MakerNote exceeds its supported bound.", error.message)
        } finally {
            header.putInt(MAKER_NOTE_COUNT, originalCount)
        }
    }

    private fun waitForOutput(text: String) {
        compose.waitUntil(75_000) {
            compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private companion object {
        const val WIDTH = 3888
        const val HEIGHT = 2592
        const val MAKER_NOTE_COUNT = 444
        const val COLOR_DATA = 3704
        const val PROJECT = "Canon 400D native fixture"
    }
}
