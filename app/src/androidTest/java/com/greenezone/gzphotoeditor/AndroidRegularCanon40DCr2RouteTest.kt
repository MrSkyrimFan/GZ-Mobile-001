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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularCanon40DCr2RouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun eos40dFullRawDevelopsReopensAndExportsIndependentColorWitnesses() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val assets = instrumentation.context.assets
        val original = assets.open("raw_samples/canon_40d_raw_pixls_2101.cr2").use { it.readBytes() }
        val anchors = readCanonCr2Anchors(assets, "raw_samples/canon_40d_color_anchors.json")
        val witness = CanonCr2Rgb16Witness(WIDTH, HEIGHT)
        val originalSha = MessageDigest.getInstance("SHA-256").digest(original).toHexString()
        assertEquals("775c806358fedddec7622113a5e399a3330bd5a65e35e37ae1108d8bf58067be", originalSha)
        assertEquals(10_931_826, original.size)
        assertExactSensor(original)
        assertEquals(11, anchors.size)
        assertTrue(anchors.any { !it.srgb.contentEquals(it.p3) })
        val identity = RegularPrecisionSource.Identity(originalSha, original.size.toLong(), WIDTH, HEIGHT)
        assertTrue(identity.matchesFormat(RegularPrecisionFormat.CANON_40D_CR2))
        assertFalse(identity.matchesFormat(RegularPrecisionFormat.CANON_400D_CR2))
        val sentinel = byteArrayOf(71, 9, 51, 3)
        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.cr2("canon-40d-original", original)
            val rejected = assets.open("raw_samples/canon_400d_raw_pixls_1764.cr2").use {
                fixture.cr2("other-supported-camera", it.readBytes())
            }
            // ColorData version 3 holds the four integer gains after this exact MakerNote offset.
            val green2 = 5778 + 2 * (0x3f + 2)
            val tint = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(1171, tint.getShort(green2 - 2).toInt())
            assertEquals(1171, tint.getShort(green2).toInt())
            val unequalGreens = try {
                tint.putShort(green2, 1172)
                fixture.cr2("canon-40d-unequal-green", original)
            } finally {
                tint.putShort(green2, 1171)
            }
            val calibrationError = assertThrows(CanonCr2Unsupported::class.java) {
                requireNotNull(resolver.openInputStream(unequalGreens)).use {
                    CanonCr2Sensor.open(it, CanonCr2Layout.EOS_40D)
                }
            }
            assertEquals("The two Canon green white-balance gains differ.", calibrationError.message)
            val png = fixture.png("canon-40d-native-png", sentinel)
            val tiff = fixture.tiff("canon-40d-native-p3-tiff", sentinel)
            lateinit var saved: NativeRegularState
            fixture.withRecreatedEditor(compose, beforeRecreate = { editor ->
                editor.openCanon40dCr2(source)
                val opened = editor.awaitRegular { it.uri == source && it.precision == identity }
                assertEquals(RegularPrecisionFormat.CANON_40D_CR2, opened.precisionFormat)
                editor.exposureValue("+0.00")
                val rejectedNotice = "This Canon EOS 40D CR2 is unsupported or unreadable. Your current work is unchanged."
                editor.openCanon40dCr2(rejected)
                editor.waitText(rejectedNotice)
                assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })
                compose.waitUntil(15_000) { compose.onAllNodesWithText(rejectedNotice).fetchSemanticsNodes().isEmpty() }
                editor.openCanon40dCr2(unequalGreens)
                editor.waitText(rejectedNotice)
                assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })
                editor.openCanon40dCr2(null)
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
            }, afterRecreate = { editor ->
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
                    assertEquals(RegularPrecisionFormat.CANON_40D_CR2, request.precisionFormat)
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
            })
            assertArrayEquals(original, fixture.read(source))
        }
    }

    private fun assertExactSensor(original: ByteArray) {
        val layout = CanonCr2Layout.EOS_40D
        val sensor = original.inputStream().use { CanonCr2Sensor.open(it, layout) }
        assertEquals(listOf(1021, 1021, 1021, 1021), sensor.blackLevels)
        assertEquals(16_224, sensor.whiteLevel)
        assertEquals(listOf(1171.0 / 1921, 1.0, 1171.0 / 2241), sensor.asShotNeutral)
        assertEquals(1680, sensor.rawSample(40, 23))
        assertEquals(2288, sensor.rawSample(1951, 1100))
        assertEquals(2046, sensor.rawSample(1952, 1100))
        assertEquals(1510, sensor.rawSample(3927, 2614))
        val digest = MessageDigest.getInstance("SHA-256")
        val row = ByteBuffer.allocate(layout.sensorWidth * 2)
        for (y in 0 until layout.sensorHeight) {
            row.clear()
            for (x in 0 until layout.sensorWidth) row.putShort(sensor.rawSample(x, y).toShort())
            digest.update(row.array())
        }
        assertEquals("28cc4f74b967f945d0c2d1542d810c5cdba242d464c37bbc7685bbb1f15ee963",
            digest.digest().toHexString())

        // The JPEG ends before the exact original's one-byte word alignment.
        assertEquals(0.toByte(), original.last())
        original[original.lastIndex] = 1
        try {
            assertThrows(CanonCr2Malformed::class.java) {
                original.inputStream().use { CanonCr2Sensor.open(it, layout) }
            }
        } finally {
            original[original.lastIndex] = 0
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
        const val PROJECT = "Canon 40D native fixture"
    }
}
