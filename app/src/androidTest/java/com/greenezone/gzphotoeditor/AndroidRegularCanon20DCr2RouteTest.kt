package com.greenezone.gzphotoeditor

import android.content.Context
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CanonCr2Layout
import com.greenezone.gzphotoeditor.editor.CanonCr2Malformed
import com.greenezone.gzphotoeditor.editor.CanonCr2Sensor
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularCanon20DCr2RouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun eos20dFullRawValidatesDecisionDataAndExportsIndependentColorWitnesses() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val assets = instrumentation.context.assets
        val original = assets.open("raw_samples/canon_20d_raw_pixls_1018.cr2").use { it.readBytes() }
        assertEquals(7_489_116, original.size)
        val digest = MessageDigest.getInstance("SHA-256").digest(original).toHexString()
        assertEquals("db78660d48589130d99e0bc621424851eb0f84df052634fb5bc89c7a02fe7033", digest)
        val identity = RegularPrecisionSource.Identity(digest, original.size.toLong(), WIDTH, HEIGHT)
        assertTrue(identity.matchesFormat(RegularPrecisionFormat.CANON_20D_CR2))
        assertFalse(identity.matchesFormat(RegularPrecisionFormat.CANON_30D_CR2))
        assertSensor(original, identity)

        val invalidFooter = original.copyOf().apply {
            // Keep the JPEG, size and footer version intact while moving a recorded source range.
            ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).putInt(size - 160 + 32 + 2 * 32 + 4, 115)
        }
        assertThrows(CanonCr2Malformed::class.java) {
            CanonCr2Sensor.open(invalidFooter.inputStream(), CanonCr2Layout.EOS_20D)
        }

        val anchors = readCanonCr2Anchors(assets, "raw_samples/canon_20d_color_anchors.json")
        assertEquals(11, anchors.size)
        assertTrue(anchors.any { !it.srgb.contentEquals(it.p3) })
        val witness = CanonCr2Rgb16Witness(WIDTH, HEIGHT)
        val sentinel = byteArrayOf(29, 61, 89, 103)
        withOwnedOriginal(context, original) { fixture, source ->
            val alias = escapedFileProviderAlias(resolver, source)
            val corrupt = fixture.cr2("canon-20d-invalid-decision-data", invalidFooter)
            val png = fixture.pngInDownloads("canon-20d-srgb-png16", sentinel)
            val tiff = fixture.tiff("canon-20d-p3-tiff16", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            lateinit var saved: NativeRegularState
            fixture.withRecreatedEditor(compose, beforeRecreate = { editor ->
                editor.openCanon20dCr2(source)
                val opened = editor.awaitRegular {
                    it.uri == source && it.precision == identity && it.precisionFormat == RegularPrecisionFormat.CANON_20D_CR2
                }
                editor.exposureValue("+0.00")

                editor.openCanon20dCr2(corrupt)
                editor.waitText("This Canon EOS 20D CR2 is unsupported or unreadable. Your current work is unchanged.")
                assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })
                editor.openCanon30dCr2(source)
                editor.waitText("This Canon EOS 30D CR2 is unsupported or unreadable. Your current work is unchanged.")
                assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })
                editor.openCanon20dCr2(null)
                assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })

                editor.setExposure(.5f, "+0.50")
                val exposed = editor.awaitRegular { it.ownerId == opened.ownerId && it.document.grade.exposure == .5f }
                assertEquals(opened.document, exposed.history.undo.last())
                editor.saveProject(PROJECT, scrollToCommand = true)
                saved = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef != null && it.clean == exposed.document }
            }, afterRecreate = { editor ->
                assertEquals(saved, editor.awaitRegular { it.ownerId == saved.ownerId })
                editor.awaitRecreatedPrecisionPhoto()
                val savedRef = requireNotNull(saved.savedRef)
                assertEquals(PROJECT, savedRef.name)
                editor.openMountedPhotoOption("Open project…")
                editor.waitText(savedRef.name)
                compose.onNodeWithText(savedRef.name, substring = false).performScrollTo().assertIsDisplayed()
                    .performTouchInput { click(center) }
                editor.waitText("Open project")
                compose.onNodeWithText("Open project", substring = false).assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                val reopened = editor.awaitRegular { it.ownerId != saved.ownerId && it.savedRef == savedRef }
                assertEquals(source, reopened.uri)
                assertEquals(saved.document, reopened.document)
                assertEquals(saved.history, reopened.history)
                assertEquals(identity, reopened.precision)
                assertEquals(RegularPrecisionFormat.CANON_20D_CR2, reopened.precisionFormat)
                assertEquals(savedRef, ProjectStore.loadNamed(fixture.storage, savedRef.name)?.project)
                editor.exposureValue("+0.50")

                editor.openMountedPhotoOption("Export image…")
                lateinit var recipe: String
                editor.deliverPngExport(alias) {
                    val record = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(record))
                    assertEquals(reopened.ownerId, record.nativeOwnerId)
                    assertEquals(RegularPrecisionFormat.CANON_20D_CR2, request.precisionFormat)
                    assertEquals(identity, request.precision)
                    assertEquals(reopened.document, request.edits)
                    assertTrue(record.recipe.contains("canon-20d-cr2-to-srgb-png16-v1"))
                    assertEquals(record.recipe, request.encode())
                    recipe = record.recipe
                    assertArrayEquals(sentinel, fixture.read(png))
                }
                val aliasFailure = "Export failed: Export destination cannot overwrite the original."
                waitForOutput(aliasFailure, journal)
                val rejected = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                assertEquals(PendingExportPhase.RETRY, rejected.phase)
                assertEquals(recipe, rejected.recipe)
                assertArrayEquals(original, fixture.read(source))
                compose.onNodeWithText("Retry export").assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                editor.deliverPngExport(png) {
                    val record = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    assertEquals(recipe, record.recipe)
                    assertEquals(reopened.ownerId, record.nativeOwnerId)
                    assertArrayEquals(sentinel, fixture.read(png))
                }
                compose.waitUntil(15_000) { compose.onAllNodesWithText(aliasFailure).fetchSemanticsNodes().isEmpty() }
                waitForOutput("Saved 3504 × 2336 · 16-bit PNG", journal)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                witness.assertPng(resolver, png, fixture.storage.cacheDir, anchors)

                editor.sendTiff("Display P3", tiff) {
                    val record = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(record))
                    assertEquals(PendingExportPhase.PICKING, record.phase)
                    assertEquals(reopened.ownerId, record.nativeOwnerId)
                    assertEquals(RegularPrecisionFormat.CANON_20D_CR2, request.precisionFormat)
                    assertEquals(identity, request.precision)
                    assertEquals(reopened.document, request.edits)
                    assertArrayEquals(sentinel, fixture.read(tiff))
                }
                waitForOutput("Saved 3504 × 2336 · 16-bit TIFF · Display P3", journal)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                witness.assertTiff(resolver, tiff, anchors)
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
            })
            assertArrayEquals(original, fixture.read(source))
            assertArrayEquals(invalidFooter, fixture.read(corrupt))
        }
    }

    private fun withOwnedOriginal(context: Context, bytes: ByteArray, run: (RegularDngWorkspace, Uri) -> Unit) {
        val root = File(context.filesDir, "regular-hdr-v1")
        check(root.mkdirs() || root.isDirectory)
        val file = Files.createTempFile(root.toPath(), "canon-20d-original-", ".cr2").toFile()
        Closeable { check(file.delete()) }.use {
            file.outputStream().use { it.write(bytes) }
            val uri = FileProvider.getUriForFile(context, context.packageName + ".hdrmerge", file)
            RegularDngWorkspace(context).use { fixture -> run(fixture, uri) }
        }
    }

    private fun waitForOutput(label: String, journal: PendingExportJournal) {
        val failurePrefix = "Export failed:"
        val outcome = hasText(label, substring = true) or hasText(failurePrefix, substring = true)
        val savedNotice = "$label • Original unchanged"
        compose.waitUntil(75_000) {
            val notices = compose.onAllNodes(outcome).fetchSemanticsNodes()
                .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                .map { it.text.lineSequence().first() }
            if (label in notices || savedNotice in notices) return@waitUntil true
            if (notices.any { it.startsWith(failurePrefix) }) {
                val phase = journal.read(ExportWorkspace.PHOTO)?.phase
                throw AssertionError("Expected $label. Export phase is $phase. Displayed notices: $notices")
            }
            false
        }
    }

    private fun assertSensor(bytes: ByteArray, identity: RegularPrecisionSource.Identity) {
        val sensor = CanonCr2Sensor.open(bytes.inputStream(), CanonCr2Layout.EOS_20D, identity)
        assertEquals(listOf(1144.0 / 1774, 1.0, 1144.0 / 2487), sensor.asShotNeutral)
        assertEquals(listOf(126, 126, 126, 126), sensor.blackLevels)
        assertEquals(4095, sensor.whiteLevel)
        assertEquals(467, sensor.rawSample(84, 19))
        assertEquals(250, sensor.rawSample(1797, 1000))
        assertEquals(203, sensor.rawSample(1798, 1000))
        assertEquals(212, sensor.rawSample(3587, 2354))
        val digest = MessageDigest.getInstance("SHA-256")
        val row = ByteBuffer.allocate(3596 * 2)
        for (y in 0 until 2360) {
            row.clear()
            for (x in 0 until 3596) row.putShort(sensor.rawSample(x, y).toShort())
            digest.update(row.array())
        }
        assertEquals("fdf70777cc5e703d2b6da417d4926da3fe0bafe08d9efb1bb1c48711c14073a3",
            digest.digest().toHexString())
    }

    private companion object {
        const val WIDTH = 3504
        const val HEIGHT = 2336
        const val PROJECT = "EOS 20D crop fixture"
    }
}
