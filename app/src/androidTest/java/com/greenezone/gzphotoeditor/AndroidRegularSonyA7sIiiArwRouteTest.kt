package com.greenezone.gzphotoeditor

import android.net.Uri
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.editor.RegularRawCameraCapability
import com.greenezone.gzphotoeditor.editor.SonyTaggedArwSensor
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularSonyA7sIiiArwRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun sonyA7sIiiUncompressedArwReopensAndExportsIndependentRgb16Witnesses() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val sourceRoot = File(context.filesDir, "regular-hdr-v1")
        check(sourceRoot.mkdirs() || sourceRoot.isDirectory)
        val originals = Files.createTempDirectory(sourceRoot.toPath(), "sony-a7s-iii-").toFile()
        val original = File(originals, "sony-a7s-iii-original.arw")
        val rejected = File(originals, "sony-a7s-iii-unsupported-compression.arw")
        try {
            instrumentation.context.assets.open(FIXTURE).use { asset ->
                original.outputStream().use { output -> asset.copyTo(output) }
            }
            assertEquals(FILE_BYTES, original.length())
            assertEquals(SHA256, original.inputStream().use(::sha256))
            val identity = RegularPrecisionSource.Identity(SHA256, FILE_BYTES, WIDTH, HEIGHT)
            assertTrue(identity.matchesFormat(FORMAT))
            assertCameraSamples(original, identity)

            original.copyTo(rejected)
            RandomAccessFile(rejected, "rw").use { mutant ->
                // Modify only the little-endian Compression value in the real RAW SubIFD.
                mutant.seek(141_166)
                assertEquals(1, mutant.readUnsignedByte())
                assertEquals(0, mutant.readUnsignedByte())
                mutant.seek(141_166)
                mutant.writeByte(7)
            }
            fun uri(file: File): Uri = FileProvider.getUriForFile(context, context.packageName + ".hdrmerge", file)
            val source = uri(original)
            val unsupported = uri(rejected)

            RegularDngWorkspace(context).use { fixture ->
                val sentinel = byteArrayOf(29, 61, 89, 103)
                val png = fixture.png("sony-a7s-iii-srgb-png16", sentinel)
                val tiff = fixture.tiff("sony-a7s-iii-p3-tiff16", sentinel)
                val witness = CanonCr2Rgb16Witness(WIDTH, HEIGHT)
                val journal = PendingExportJournal(fixture.storage.filesDir)
                lateinit var saved: NativeRegularState
                fixture.withRecreatedEditor(compose, beforeRecreate = { editor ->
                    editor.openSonyA7sIiiArw(source)
                    val opened = editor.awaitRegular {
                        it.uri == source && it.precision == identity && it.precisionFormat == FORMAT
                    }
                    editor.exposureValue("+0.00")

                    editor.openSonyA7sIiiArw(unsupported)
                    editor.waitText("This Sony A7S III ARW is unsupported or unreadable. Your current work is unchanged.")
                    assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })

                    editor.setExposure(.5f, "+0.50")
                    val exposed = editor.awaitRegular { it.ownerId == opened.ownerId && it.document.grade.exposure == .5f }
                    assertEquals(opened.document, exposed.history.undo.last())
                    editor.saveProject(PROJECT, scrollToCommand = true)
                    saved = editor.awaitRegular {
                        it.ownerId == opened.ownerId && it.savedRef != null && it.clean == exposed.document
                    }
                }, afterRecreate = { editor ->
                    assertEquals(saved, editor.awaitRegular { it.ownerId == saved.ownerId })
                    editor.awaitRecreatedPrecisionPhoto()
                    val savedRef = requireNotNull(saved.savedRef)
                    assertEquals(PROJECT, savedRef.name)
                    editor.openProject(PROJECT, restoredPhoto = true)
                    val reopened = editor.awaitRegular { it.ownerId != saved.ownerId && it.savedRef == savedRef }
                    assertEquals(source, reopened.uri)
                    assertEquals(saved.document, reopened.document)
                    assertEquals(saved.history, reopened.history)
                    assertEquals(identity, reopened.precision)
                    assertEquals(FORMAT, reopened.precisionFormat)
                    assertEquals(savedRef, ProjectStore.loadNamed(fixture.storage, PROJECT)?.project)
                    editor.exposureValue("+0.50")

                    fun assertPendingDestination(destination: Uri) {
                        val record = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                        val request = requireNotNull(PhotoExportRequest.decode(record))
                        assertEquals(PendingExportPhase.PICKING, record.phase)
                        assertEquals(reopened.ownerId, record.nativeOwnerId)
                        assertEquals(FORMAT, request.precisionFormat)
                        assertEquals(identity, request.precision)
                        assertEquals(reopened.document, request.edits)
                        assertEquals(record.recipe, request.encode())
                        assertArrayEquals(sentinel, fixture.read(destination))
                    }

                    editor.openMountedPhotoOption("Export image…")
                    editor.deliverPngExport(png) { assertPendingDestination(png) }
                    waitForOutput("Saved 4240 × 2832 · 16-bit PNG", journal)
                    assertNull(journal.read(ExportWorkspace.PHOTO))
                    witness.assertPng(resolver, png, fixture.storage.cacheDir, ANCHORS)

                    editor.sendTiff("Display P3", tiff) { assertPendingDestination(tiff) }
                    waitForOutput("Saved 4240 × 2832 · 16-bit TIFF · Display P3", journal)
                    assertNull(journal.read(ExportWorkspace.PHOTO))
                    witness.assertTiff(resolver, tiff, ANCHORS)
                    assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
                })
                assertEquals(FILE_BYTES, original.length())
                assertEquals(SHA256, requireNotNull(resolver.openInputStream(source)).use(::sha256))
            }
        } finally {
            check(originals.deleteRecursively())
        }
    }

    private fun waitForOutput(label: String, journal: PendingExportJournal) {
        val failurePrefix = "Export failed:"
        val outcome = hasText(label, substring = true) or hasText(failurePrefix, substring = true)
        compose.waitUntil(90_000) {
            val notices = compose.onAllNodes(outcome).fetchSemanticsNodes()
                .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                .map { it.text.lineSequence().first() }
            if (label in notices || "$label • Original unchanged" in notices) return@waitUntil true
            if (notices.any { it.startsWith(failurePrefix) }) {
                val phase = journal.read(ExportWorkspace.PHOTO)?.phase
                throw AssertionError("Expected $label. Export phase is $phase. Displayed notices: $notices")
            }
            false
        }
    }

    private fun assertCameraSamples(original: File, identity: RegularPrecisionSource.Identity) {
        val sensor = original.inputStream().use {
            SonyTaggedArwSensor.open(it, RegularRawCameraCapability.SONY_A7S_III_UNCOMPRESSED_14, identity) {}
        }
        assertEquals(listOf(1024.0 / 2554.0, 1.0, 1024.0 / 1472.0), sensor.asShotNeutral)
        assertEquals(1051, sensor.rawSample(12, 8))
        assertEquals(1938, sensor.rawSample(13, 8))
        assertEquals(1916, sensor.rawSample(12, 9))
        assertEquals(1631, sensor.rawSample(13, 9))
        assertEquals(1635, sensor.rawSample(100, 100))
        assertEquals(1904, sensor.rawSample(1000, 1000))
        assertEquals(562, sensor.rawSample(4172, 2800))
    }

    private fun sha256(input: InputStream): String {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count == -1) break
            hash.update(buffer, 0, count)
        }
        return hash.digest().toHexString()
    }

    private companion object {
        const val FIXTURE = "raw_samples/sony_a7s_iii_raw_pixls_5417.arw"
        const val FILE_BYTES = 26_533_888L
        const val SHA256 = "876c7b74c957b6d8c7f9a1c285806d4a3f62269c1a3af070965bcc02fcf903f1"
        const val WIDTH = 4240
        const val HEIGHT = 2832
        const val PROJECT = "Sony A7S III RAW fixture"
        val FORMAT = RegularPrecisionFormat.SONY_A7S_III_ARW

        // Literal fixture neighborhoods, bilinear RGGB, black/white normalization, inverse
        // camera calibration, Bradford D65 adaptation and +0.50 EV SDR quantization.
        val ANCHORS = listOf(
            CanonCr2Rgb16Point(0, 0, intArrayOf(24005, 24445, 27518), intArrayOf(24084, 24431, 27254)),
            CanonCr2Rgb16Point(1, 0, intArrayOf(23776, 24795, 27595), intArrayOf(23961, 24762, 27344)),
            CanonCr2Rgb16Point(88, 92, intArrayOf(34739, 34242, 35701), intArrayOf(34651, 34259, 35582)),
            CanonCr2Rgb16Point(988, 992, intArrayOf(38751, 37278, 38448), intArrayOf(38495, 37329, 38370)),
            CanonCr2Rgb16Point(4160, 2792, intArrayOf(7841, 5187, 4979), intArrayOf(7434, 5293, 5055)),
            CanonCr2Rgb16Point(4161, 2793, intArrayOf(6674, 5529, 5531), intArrayOf(6484, 5570, 5552))
        )
    }
}
