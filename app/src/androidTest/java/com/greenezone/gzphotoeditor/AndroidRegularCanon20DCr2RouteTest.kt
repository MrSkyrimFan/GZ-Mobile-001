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
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.OpenCvLensProfile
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

    @Test fun eos20dLensCalibrationUsesActiveCropThroughNamedReopen() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val original = instrumentation.context.assets.open("raw_samples/canon_20d_raw_pixls_1018.cr2")
            .use { it.readBytes() }
        val digest = MessageDigest.getInstance("SHA-256").digest(original).toHexString()
        assertEquals(7_489_116, original.size)
        assertEquals("db78660d48589130d99e0bc621424851eb0f84df052634fb5bc89c7a02fe7033", digest)
        val identity = RegularPrecisionSource.Identity(digest, original.size.toLong(), WIDTH, HEIGHT)

        fun calibration(width: Int, height: Int): ByteArray = """
            {
              "image_width": $width,
              "image_height": $height,
              "camera_model": "pinhole",
              "camera_matrix": {"rows": 3, "cols": 3, "dt": "d", "data": [2048, 0, 1284, 0, 2048, 1690, 0, 0, 1]},
              "distortion_coefficients": {
                "rows": 1, "cols": 5, "dt": "d",
                "data": [0, 0, -0.0013962882992791306, -0.0031861470946298338, 0]
              }
            }
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val activeGridBytes = calibration(WIDTH, HEIGHT)
        val activeGridDigest = MessageDigest.getInstance("SHA-256").digest(activeGridBytes).toHexString()
        val storedGridBytes = calibration(3596, 2360)
        val sentinel = byteArrayOf(41, 73, 19, 5)
        val project = "EOS 20D calibrated crop"
        val developTools = hasTestTag("regular-develop-tools")
        val exposure = hasText("Exposure", substring = false) and hasAnyAncestor(developTools)
        val selectedExposure = compose.onNode(exposure and isSelected() and isEnabled())
        val exposureSlider = compose.onNode(hasContentDescription("Adjust Exposure", substring = false) and isEnabled())
        fun awaitMountedExposure(editor: RegularDngEditor) {
            compose.waitUntil(15_000) { selectedExposure.isDisplayed() && exposureSlider.isDisplayed() }
            editor.exposureValue("+0.50")
        }

        withOwnedOriginal(context, original) { fixture, source ->
            val activeGrid = fixture.lensCalibration("20d-active-grid", activeGridBytes)
            val storedGrid = fixture.lensCalibration("20d-stored-grid", storedGridBytes)
            val output = fixture.pngInDownloads("20d-calibrated-crop", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            fixture.withEditor(compose) { editor ->
                editor.openCanon20dCr2(source)
                val opened = editor.awaitRegular { it.uri == source && it.precision == identity }
                assertEquals(RegularPrecisionFormat.CANON_20D_CR2, opened.precisionFormat)
                assertTrue(opened.document.precisionLens.isManualNeutral)
                assertNull(opened.document.precisionLens.calibrationProfile)

                editor.setExposure(.5f, "+0.50")
                val exposed = editor.awaitRegular { it.ownerId == opened.ownerId && it.document.grade.exposure == .5f }
                assertEquals(opened.document, exposed.history.undo.last())

                val tools = compose.onNode(developTools)
                val lens = hasText("Lens calibration", substring = false) and hasAnyAncestor(developTools)
                compose.waitUntil(15_000) { tools.isDisplayed() }
                tools.performScrollToNode(lens)
                val lensChip = compose.onNode(lens and isEnabled())
                compose.waitUntil(15_000) { lensChip.isDisplayed() }
                lensChip.performTouchInput { click(center) }
                editor.waitText("Pinhole OpenCV JSON must match the developed $WIDTH × $HEIGHT pixel grid.")

                val apply = compose.onNodeWithText("Apply calibration", substring = false)
                val activeProfileBytes = fixture.read(activeGrid)
                assertArrayEquals(activeGridBytes, activeProfileBytes)
                val activeProfile = OpenCvLensProfile.read(activeProfileBytes.inputStream(), WIDTH, HEIGHT)
                assertEquals(activeGridDigest, activeProfile.sha256)

                val storedProfileBytes = fixture.read(storedGrid)
                assertArrayEquals(storedGridBytes, storedProfileBytes)
                // The same JSON must be well formed on its declared grid before testing the active crop.
                OpenCvLensProfile.read(storedProfileBytes.inputStream(), 3596, 2360)
                val wrongGrid = assertThrows(IllegalArgumentException::class.java) {
                    OpenCvLensProfile.read(storedProfileBytes.inputStream(), WIDTH, HEIGHT)
                }
                assertEquals("The calibration dimensions must match the original photo.", wrongGrid.message)
                editor.chooseLensCalibration(storedGrid)
                editor.waitText("Use a supported pinhole OpenCV JSON calibration", substring = true)
                apply.assertDoesNotExist()
                assertEquals(exposed, editor.awaitRegular { it.ownerId == opened.ownerId })

                editor.chooseLensCalibration(activeGrid)
                editor.waitText("Apply lens calibration?")
                apply.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                editor.waitText("Calibration active · $WIDTH × $HEIGHT")
                val calibrated = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document.precisionLens.calibrationProfile != null
                }
                val profile = requireNotNull(calibrated.document.precisionLens.calibrationProfile)
                assertEquals(activeGridDigest, profile.sha256)
                assertEquals(WIDTH, profile.width)
                assertEquals(HEIGHT, profile.height)
                assertEquals(source, calibrated.uri)
                assertEquals(identity, calibrated.precision)
                assertEquals(
                    exposed.document.copy(precisionLens = exposed.document.precisionLens.copy(calibrationProfile = profile)),
                    calibrated.document
                )
                assertEquals(exposed.history.undo + exposed.document, calibrated.history.undo)
                assertTrue(calibrated.history.redo.isEmpty())

                tools.performScrollToNode(exposure)
                compose.onNode(exposure).assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                awaitMountedExposure(editor)
                val settled = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document == calibrated.document &&
                        it.history == calibrated.history && it.viewport == null
                }
                editor.saveProject(project, scrollToCommand = true)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
                assertEquals(project, named.project.name)
                assertEquals(source, named.content.image)
                assertEquals(settled.document, named.content.document)
                requireNotNull(named.content.linkedWork)
                val saved = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.savedRef == named.project && it.clean == settled.document
                }
                assertEquals(settled.copy(savedRef = named.project, clean = settled.document), saved)

                editor.openMountedPhotoOption("Open project…")
                editor.waitText(project)
                val dialog = hasAnyAncestor(isDialog())
                val row = hasText(project, substring = false) and dialog
                compose.onNode(row).performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                val open = compose.onNode(hasText("Open project", substring = false) and dialog and isEnabled())
                compose.waitUntil(15_000) { open.isDisplayed() }
                compose.onNode(row and isSelected()).assertIsDisplayed()
                open.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                val reopened = editor.awaitRegular { it.ownerId != saved.ownerId && it.savedRef == named.project }
                awaitMountedExposure(editor)
                assertEquals(saved.copy(ownerId = reopened.ownerId), reopened)

                editor.openMountedPhotoOption("Export image…")
                editor.deliverPngExport(output) {
                    val record = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(record))
                    assertEquals(ExportWorkspace.PHOTO, record.workspace)
                    assertEquals(PendingExportPhase.PICKING, record.phase)
                    assertEquals(reopened.ownerId, record.nativeOwnerId)
                    assertEquals(source, request.source)
                    assertEquals(identity, request.precision)
                    assertEquals(RegularPrecisionFormat.CANON_20D_CR2, request.precisionFormat)
                    assertEquals(reopened.document, request.edits)
                    assertEquals(ExportSettings(format = ImageExportFormat.PNG, background = ExportBackground.TRANSPARENT),
                        request.settings)
                    assertFalse(request.sizedPrecision)
                    assertFalse(request.displayP3Png)
                    assertNull(request.tiffColorSpace)
                    assertArrayEquals(sentinel, fixture.read(output))
                }
                waitForOutput("Saved $WIDTH × $HEIGHT · 16-bit PNG", journal)

                // Independent active-grid mapping: (1714,1150) reads (1713,1150), and the optical center stays fixed.
                // The exposure-only RGB at (1714,1150) is (16581,15571,17232).
                val points = listOf(
                    CanonCr2Rgb16Point(1714, 1150, intArrayOf(14662, 15914, 16735), intArrayOf()),
                    CanonCr2Rgb16Point(1284, 1690, intArrayOf(11921, 14813, 11894), intArrayOf())
                )
                CanonCr2Rgb16Witness(WIDTH, HEIGHT).assertPng(resolver, output, fixture.storage.cacheDir, points)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
                assertArrayEquals(original, fixture.read(source))
                assertArrayEquals(activeGridBytes, fixture.read(activeGrid))
                assertArrayEquals(storedGridBytes, fixture.read(storedGrid))
            }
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
