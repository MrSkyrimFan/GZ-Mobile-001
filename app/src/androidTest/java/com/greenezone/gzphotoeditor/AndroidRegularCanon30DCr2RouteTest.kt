package com.greenezone.gzphotoeditor

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CanonCr2Layout
import com.greenezone.gzphotoeditor.editor.CanonCr2Sensor
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularDevelopSource
import com.greenezone.gzphotoeditor.editor.RegularRawCameraSource
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularCanon30DCr2RouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun eos30dFullRawDevelopsReopensAndExportsIndependentColorWitnesses() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val assets = instrumentation.context.assets
        val original = assets.open("raw_samples/canon_30d_raw_pixls_1791.cr2").use { it.readBytes() }
        val digest = MessageDigest.getInstance("SHA-256").digest(original).toHexString()
        assertEquals("fb216f8df8d7abca4eb9d9f8dc594c1d2b69d0a6369fb8b4107743343c37144f", digest)
        assertEquals(9_254_110, original.size)
        val identity = RegularPrecisionSource.Identity(digest, original.size.toLong(), WIDTH, HEIGHT)
        assertTrue(identity.matchesFormat(RegularPrecisionFormat.CANON_30D_CR2))
        assertFalse(identity.matchesFormat(RegularPrecisionFormat.CANON_400D_CR2))
        assertCaptureSensor(original, identity)
        val anchors = readCanonCr2Anchors(assets, "raw_samples/canon_30d_color_anchors.json")
        assertEquals(11, anchors.size)
        assertTrue(anchors.any { !it.srgb.contentEquals(it.p3) })
        val witness = CanonCr2Rgb16Witness(WIDTH, HEIGHT)
        val sentinel = byteArrayOf(63, 71, 91, 107)
        withOwnedOriginal(context, original) { fixture, source ->
            val alias = escapedFileProviderAlias(resolver, source)
            val differentCamera = assets.open("raw_samples/canon_400d_raw_pixls_1764.cr2").use {
                fixture.cr2("canon-30d-wrong-camera", it.readBytes())
            }
            val png = fixture.pngInDownloads("canon-30d-srgb-png16", sentinel)
            val tiff = fixture.tiff("canon-30d-p3-tiff16", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            lateinit var saved: NativeRegularState
            fixture.withRecreatedEditor(compose, beforeRecreate = { editor ->
                editor.openCanon30dCr2(source)
                val opened = editor.awaitRegular { it.uri == source && it.precision == identity &&
                    it.precisionFormat == RegularPrecisionFormat.CANON_30D_CR2 }
                editor.exposureValue("+0.00")
                editor.openCanon30dCr2(differentCamera)
                editor.waitText("This Canon EOS 30D CR2 is unsupported or unreadable. Your current work is unchanged.")
                assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })
                editor.openCanon30dCr2(null)
                assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })
                editor.setExposure(.5f, "+0.50")
                val exposed = editor.awaitRegular { it.ownerId == opened.ownerId && it.document.grade.exposure == .5f }
                assertEquals(opened.document, exposed.history.undo.last())
                editor.saveProject(PROJECT)
                saved = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef != null &&
                    it.clean == exposed.document }
            }, afterRecreate = { editor ->
                val recreatedAt = SystemClock.elapsedRealtime()
                assertEquals(saved, editor.awaitRegular { it.ownerId == saved.ownerId })
                val durableAt = SystemClock.elapsedRealtime()
                editor.awaitRecreatedPrecisionPhoto()
                val readyAt = SystemClock.elapsedRealtime()
                Log.i("GzCanon30dRestore", "Recreated Activity first mounted photo controls " +
                    "after ${readyAt - recreatedAt} ms (durable owner read in ${durableAt - recreatedAt} ms).")
                editor.openMountedPhotoOption("Open project…")
                editor.waitText(PROJECT)
                compose.onNodeWithText(PROJECT, substring = false).performScrollTo().assertIsDisplayed()
                    .performTouchInput { click(center) }
                editor.waitText("Open project")
                compose.onNodeWithText("Open project", substring = false).assertIsDisplayed()
                    .assertIsEnabled().performTouchInput { click(center) }
                val reopened = editor.awaitRegular { it.ownerId != saved.ownerId && it.savedRef == saved.savedRef }
                assertEquals(source, reopened.uri)
                assertEquals(saved.document, reopened.document)
                assertEquals(saved.history, reopened.history)
                assertEquals(identity, reopened.precision)
                assertEquals(RegularPrecisionFormat.CANON_30D_CR2, reopened.precisionFormat)
                assertEquals(reopened.savedRef, ProjectStore.loadNamed(fixture.storage, PROJECT)?.project)
                editor.exposureValue("+0.50")

                editor.openMountedPhotoOption("Export image…")
                lateinit var recipe: String
                editor.deliverPngExport(alias) {
                    val record = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(record))
                    assertEquals(reopened.ownerId, record.nativeOwnerId)
                    assertEquals(RegularPrecisionFormat.CANON_30D_CR2, request.precisionFormat)
                    assertEquals(identity, request.precision)
                    assertEquals(reopened.document, request.edits)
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

                editor.sendTiff("Display P3", tiff) { assertArrayEquals(sentinel, fixture.read(tiff)) }
                waitForOutput("Saved 3504 × 2336 · 16-bit TIFF · Display P3", journal)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                witness.assertTiff(resolver, tiff, anchors)
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
            })
            assertArrayEquals(original, fixture.read(source))
        }

        val camera = original.inputStream().use {
            RegularDevelopSource.open(it, RegularPrecisionFormat.CANON_30D_CR2, identity) {}
        } as RegularRawCameraSource
        val (neutral, adjusted) = camera.neutralAndEditedProxies(37, .5f) {}
        val expectedNeutral = camera.displayProxy(37, 0f) {}
        val expectedAdjusted = camera.displayProxy(37, .5f) {}
        assertEquals(expectedNeutral.width to expectedNeutral.height, neutral.width to neutral.height)
        assertEquals(expectedAdjusted.width to expectedAdjusted.height, adjusted.width to adjusted.height)
        assertArrayEquals(expectedNeutral.straightArgb, neutral.straightArgb)
        assertArrayEquals(expectedAdjusted.straightArgb, adjusted.straightArgb)
        assertFalse(neutral.straightArgb.contentEquals(adjusted.straightArgb))
    }

    private fun withOwnedOriginal(
        context: Context, bytes: ByteArray, run: (RegularDngWorkspace, Uri) -> Unit
    ) {
        val root = File(context.filesDir, "regular-hdr-v1")
        check(root.mkdirs() || root.isDirectory)
        val file = Files.createTempFile(root.toPath(), "canon-30d-original-", ".cr2").toFile()
        Closeable { check(file.delete()) }.use {
            file.outputStream().use { it.write(bytes) }
            val uri = FileProvider.getUriForFile(context, context.packageName + ".hdrmerge", file)
            RegularDngWorkspace(context).use { fixture -> run(fixture, uri) }
        }
    }

    private fun waitForOutput(label: String, journal: PendingExportJournal) {
        val failurePrefix = "Export failed:"
        val notice = hasText(label, substring = true) or hasText(failurePrefix, substring = true)
        val savedNotice = if (label.startsWith("Saved ")) "$label • Original unchanged" else label
        compose.waitUntil(75_000) {
            val mountedNotices = compose.onAllNodes(notice).fetchSemanticsNodes()
                .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                .map { it.text }.distinct()
            val firstLines = mountedNotices.map { it.lineSequence().first() }
            if (label in firstLines || savedNotice in firstLines) return@waitUntil true
            if (firstLines.any { it.startsWith(failurePrefix) }) {
                val phase = journal.read(ExportWorkspace.PHOTO)?.phase
                throw AssertionError("Expected $label. Export phase is $phase. Displayed notices: $mountedNotices")
            }
            false
        }
    }

    private fun assertCaptureSensor(bytes: ByteArray, identity: RegularPrecisionSource.Identity) {
        val sensor = CanonCr2Sensor.open(bytes.inputStream(), CanonCr2Layout.EOS_30D, identity)
        assertEquals(listOf(1024.0 / 2009, 1.0, 1024.0 / 1783), sensor.asShotNeutral)
        assertEquals(listOf(127, 127, 127, 127), sensor.blackLevels)
        assertEquals(3398, sensor.whiteLevel)
        assertEquals(762, sensor.rawSample(1797, 1200))
        assertEquals(555, sensor.rawSample(1798, 1200))
        val digest = MessageDigest.getInstance("SHA-256")
        val row = ByteBuffer.allocate(3596 * 2)
        for (y in 0 until 2360) {
            row.clear()
            for (x in 0 until 3596) row.putShort(sensor.rawSample(x, y).toShort())
            digest.update(row.array())
        }
        assertEquals("1615eed825767d9d715271295d648da4050836135d84e988563547c49d60eba8",
            digest.digest().toHexString())
    }

    private companion object {
        const val WIDTH = 3504
        const val HEIGHT = 2336
        const val PROJECT = "Canon EOS 30D named fixture"
    }
}
