package com.greenezone.gzphotoeditor

import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CanonCr2Layout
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
class AndroidRegularCanon450DCr2RouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun fourteenBitCanonDevelopsAndReopensWithNativePngAndWideColorTiff() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val assets = instrumentation.context.assets
        val original = assets.open("raw_samples/canon_450d_raw_pixls_1353.cr2").use { it.readBytes() }
        val anchors = readCanonCr2Anchors(assets, "raw_samples/canon_450d_color_anchors.json")
        val witness = CanonCr2Rgb16Witness(WIDTH, HEIGHT)
        val originalSha = MessageDigest.getInstance("SHA-256").digest(original).toHexString()
        assertEquals("e975f71429b939701dd618a7bac4709c1409f4bb6aa1c3607ceeaa86031c1c4a", originalSha)
        assertEquals(17_582_091, original.size)
        assertEquals(11, anchors.size)
        assertTrue(anchors.any { !it.srgb.contentEquals(it.p3) })
        val identity = RegularPrecisionSource.Identity(originalSha, original.size.toLong(), WIDTH, HEIGHT)
        val sentinel = byteArrayOf(71, 9, 51, 3)
        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.cr2("canon-450d-original", original)
            val rejected = assets.open("raw_samples/canon_350d_raw_pixls_758.cr2").use {
                fixture.cr2("other-supported-camera", it.readBytes())
            }
            // Checked ColorData4 location and equal original greens from the pinned raw fixture.
            val green2 = 6646 + 2 * (0x3f + 2)
            val tint = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(1024, tint.getShort(green2 - 2).toInt())
            assertEquals(1024, tint.getShort(green2).toInt())
            val unequalGreens = try {
                tint.putShort(green2, 1025)
                fixture.cr2("canon-450d-unequal-green", original)
            } finally {
                tint.putShort(green2, 1024)
            }
            val calibrationError = assertThrows(CanonCr2Unsupported::class.java) {
                requireNotNull(resolver.openInputStream(unequalGreens)).use {
                    CanonCr2Sensor.open(it, CanonCr2Layout.EOS_450D)
                }
            }
            assertEquals("The two Canon green white-balance gains differ.", calibrationError.message)
            val png = fixture.png("canon-450d-native-png", sentinel)
            val tiff = fixture.tiff("canon-450d-native-p3-tiff", sentinel)
            lateinit var saved: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openCanonCr2(source, eos450d = true)
                val opened = editor.awaitRegular { it.uri == source && it.precision == identity }
                assertEquals(RegularPrecisionFormat.CANON_450D_CR2, opened.precisionFormat)
                editor.exposureValue("+0.00")
                val rejectedNotice = "This Canon EOS 450D CR2 is unsupported or unreadable. Your current work is unchanged."
                editor.openCanonCr2(rejected, eos450d = true)
                editor.waitText(rejectedNotice)
                assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })
                compose.waitUntil(15_000) { compose.onAllNodesWithText(rejectedNotice).fetchSemanticsNodes().isEmpty() }
                editor.openCanonCr2(unequalGreens, eos450d = true)
                editor.waitText(rejectedNotice)
                assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })
                editor.openCanonCr2(null, eos450d = true)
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
                    assertEquals(RegularPrecisionFormat.CANON_450D_CR2, request.precisionFormat)
                    assertEquals(identity, request.precision)
                    assertEquals(reopened.document, request.edits)
                    assertArrayEquals(sentinel, fixture.read(png))
                }
                waitForOutput("Saved 4272 × 2848 · 16-bit PNG")
                witness.assertPng(resolver, png, fixture.storage.cacheDir, anchors)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                editor.sendTiff("Display P3", tiff) { assertArrayEquals(sentinel, fixture.read(tiff)) }
                waitForOutput("Saved 4272 × 2848 · 16-bit TIFF · Display P3")
                witness.assertTiff(resolver, tiff, anchors)
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
            }
            assertArrayEquals(original, fixture.read(source))
        }
    }

    private fun waitForOutput(text: String) {
        compose.waitUntil(75_000) {
            compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private companion object {
        const val WIDTH = 4272
        const val HEIGHT = 2848
        const val PROJECT = "Canon 450D native fixture"
    }
}
