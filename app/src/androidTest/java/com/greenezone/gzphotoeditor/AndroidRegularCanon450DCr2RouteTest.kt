package com.greenezone.gzphotoeditor

import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CanonCr2Layout
import com.greenezone.gzphotoeditor.editor.CanonCr2Sensor
import com.greenezone.gzphotoeditor.editor.CanonCr2Unsupported
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.OpenCvLensProfile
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

    @Test fun canon450dLensCalibrationUsesTheDevelopedCropAndReopensWithExactPixels() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val assets = instrumentation.context.assets
        val original = assets.open("raw_samples/canon_450d_raw_pixls_1353.cr2").use { it.readBytes() }
        val originalSha = MessageDigest.getInstance("SHA-256").digest(original).toHexString()
        assertEquals("e975f71429b939701dd618a7bac4709c1409f4bb6aa1c3607ceeaa86031c1c4a", originalSha)
        assertEquals(17_582_091, original.size)
        val identity = RegularPrecisionSource.Identity(originalSha, original.size.toLong(), WIDTH, HEIGHT)
        val anchors = readCanonCr2Anchors(assets, "raw_samples/canon_450d_color_anchors.json")
        val inputAnchor = anchors.single { it.x == 1408 && it.y == 981 }
        val unwarped = anchors.single { it.x == 1407 && it.y == 981 }
        assertArrayEquals(intArrayOf(29_908, 28_450, 27_475), inputAnchor.srgb)
        assertTrue(!inputAnchor.srgb.contentEquals(unwarped.srgb))

        val fx = 2136.0
        val fy = 1424.0
        val cx = 867.0
        val cy = 981.0
        // Keep the center inside the supported normalized range. At (1407,981), the
        // radial addition dx*k1*(dx/fx)^2 is +1 for the exact 540px offset.
        val dx = unwarped.x - cx
        val k1 = fx * fx / (dx * dx * dx)
        assertEquals(inputAnchor.x.toDouble(), unwarped.x + dx * k1 * (dx / fx) * (dx / fx), 1e-9)
        val cornerDx = WIDTH - 1 - cx
        val cornerDy = HEIGHT - 1 - cy
        val radiusSquared = (cornerDx / fx) * (cornerDx / fx) + (cornerDy / fy) * (cornerDy / fy)
        val radial = 1.0 + k1 * radiusSquared
        assertTrue(cx + cornerDx * radial >= WIDTH && cy + cornerDy * radial >= HEIGHT)

        fun calibration(width: Int, height: Int): ByteArray = """
            {
              "image_width": $width,
              "image_height": $height,
              "camera_model": "pinhole",
              "camera_matrix": {"rows": 3, "cols": 3, "dt": "d", "data": [$fx, 0, $cx, 0, $fy, $cy, 0, 0, 1]},
              "distortion_coefficients": {"rows": 1, "cols": 5, "dt": "d", "data": [$k1, 0, 0, 0, 0]}
            }
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val profileBytes = calibration(WIDTH, HEIGHT)
        val profileSha = MessageDigest.getInstance("SHA-256").digest(profileBytes).toHexString()
        val sensorGridBytes = calibration(4312, 2876)
        val expectedProfile = profileBytes.inputStream().use { OpenCvLensProfile.read(it, WIDTH, HEIGHT) }
        val wrongGrid = assertThrows(IllegalArgumentException::class.java) {
            sensorGridBytes.inputStream().use { OpenCvLensProfile.read(it, WIDTH, HEIGHT) }
        }
        assertEquals("The calibration dimensions must match the original photo.", wrongGrid.message)
        val sentinel = byteArrayOf(71, 9, 51, 3)
        val project = "Canon 450D lens grid"
        val developTools = hasTestTag("regular-develop-tools")
        val exposureChip = hasText("Exposure", substring = false) and hasAnyAncestor(developTools) and isEnabled()

        fun awaitMountedExposure(editor: RegularDngEditor) {
            val selectedChip = compose.onNode(exposureChip and isSelected())
            val slider = compose.onNode(hasContentDescription("Adjust Exposure", substring = false) and isEnabled())
            compose.waitUntil(15_000) { selectedChip.isDisplayed() && slider.isDisplayed() }
            editor.exposureValue("+0.50")
        }

        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.cr2("canon-450d-optics-original", original)
            val profile = fixture.lensCalibration("canon-450d-developed-grid", profileBytes)
            val sensorGrid = fixture.lensCalibration("canon-450d-sensor-grid", sensorGridBytes)
            val output = fixture.png("canon-450d-calibrated-png", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            lateinit var saved: NativeRegularState
            var recreationStarted = 0L

            fixture.withRecreatedEditor(compose, beforeRecreate = { editor ->
                editor.openCanonCr2(source, eos450d = true)
                var observed: NativeRegularState? = null
                val opened = try {
                    editor.awaitRegular {
                        observed = it
                        it.uri == source && it.precision == identity &&
                            it.precisionFormat == RegularPrecisionFormat.CANON_450D_CR2
                    }
                } catch (timeout: ComposeTimeoutException) {
                    val lastState = observed?.let {
                        "sourceMatches=${it.uri == source}, precisionMatches=${it.precision == identity}, " +
                            "format=${it.precisionFormat}"
                    } ?: "no acknowledged Regular photo"
                    val notices = runCatching {
                        compose.onAllNodesWithText("Canon EOS 450D CR2", substring = true)
                            .fetchSemanticsNodes().flatMap { it.config.getOrNull(
                                SemanticsProperties.Text
                            ).orEmpty() }.joinToString { it.text }
                    }.getOrDefault("")
                    Log.i("GzCanonLensFixture", "After picker: $lastState. Mounted status: $notices")
                    throw timeout
                }
                editor.exposureValue("+0.00")
                editor.setExposure(.5f, "+0.50")
                val exposed = editor.awaitRegular { it.ownerId == opened.ownerId && it.document.grade.exposure == .5f }

                val tools = compose.onNode(developTools)
                val lens = hasText("Lens calibration", substring = false) and hasAnyAncestor(developTools)
                compose.waitUntil(15_000) { tools.isDisplayed() }
                tools.performScrollToNode(lens)
                val lensChip = compose.onNode(lens and isEnabled())
                compose.waitUntil(15_000) { lensChip.isDisplayed() }
                lensChip.performTouchInput { click(center) }
                editor.waitText("Pinhole OpenCV JSON · $WIDTH × $HEIGHT photo grid")

                editor.chooseLensCalibration(sensorGrid)
                editor.waitText("Use a supported pinhole OpenCV JSON calibration", substring = true)
                compose.onNodeWithText("Apply calibration", substring = false).assertDoesNotExist()
                assertEquals(exposed, editor.awaitRegular { it.ownerId == opened.ownerId })

                editor.chooseLensCalibration(profile)
                editor.waitText("Apply lens calibration?")
                compose.onNodeWithText("Apply calibration", substring = false)
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                editor.waitText("Calibration active · $WIDTH × $HEIGHT")
                val calibrated = editor.awaitRegular { it.ownerId == opened.ownerId &&
                    it.document.precisionLens.calibrationProfile != null }
                val lensProfile = requireNotNull(calibrated.document.precisionLens.calibrationProfile)
                assertEquals(profileSha, lensProfile.sha256)
                assertEquals(expectedProfile, lensProfile)
                assertEquals(WIDTH, lensProfile.width)
                assertEquals(HEIGHT, lensProfile.height)
                assertEquals(identity, calibrated.precision)
                assertEquals(exposed.document.copy(precisionLens = exposed.document.precisionLens.copy(
                    calibrationProfile = lensProfile
                )), calibrated.document)
                assertEquals(exposed.history.undo + exposed.document, calibrated.history.undo)

                editor.undo()
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document == exposed.document &&
                    it.history.redo == listOf(calibrated.document) }
                editor.redo()
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document == calibrated.document &&
                    it.history == calibrated.history }

                // Close the transient lens panel and confirm Exposure before saving.
                tools.performScrollToNode(exposureChip)
                compose.onNode(exposureChip).assertIsDisplayed().performTouchInput { click(center) }
                awaitMountedExposure(editor)
                editor.saveProject(project, scrollToCommand = true)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
                assertEquals(project, named.project.name)
                assertEquals(source, named.content.image)
                assertEquals(calibrated.document, named.content.document)
                saved = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == named.project &&
                    it.document == calibrated.document && it.clean == calibrated.document && it.viewport == null }
                recreationStarted = SystemClock.elapsedRealtime()
            }, afterRecreate = { editor ->
                val activityReturned = SystemClock.elapsedRealtime()
                assertEquals(saved, editor.awaitRegular { it.ownerId == saved.ownerId })
                val savedStateRead = SystemClock.elapsedRealtime()
                var mounted = false
                try {
                    editor.awaitRecreatedPrecisionPhoto()
                    mounted = true
                } finally {
                    Log.i("GzCanonLensFixture", "Activity recreation: " +
                        "newActivityMs=${activityReturned - recreationStarted}, " +
                        "savedStateReadMs=${savedStateRead - recreationStarted}, " +
                        "mountWaitMs=${SystemClock.elapsedRealtime() - savedStateRead}, ready=$mounted")
                }
                awaitMountedExposure(editor)

                val namedOpenStarted = SystemClock.elapsedRealtime()
                editor.openProject(project, restoredPhoto = true)
                val namedAcknowledged = editor.awaitRegular {
                    it.ownerId != saved.ownerId && it.savedRef == saved.savedRef &&
                        it.uri == source && it.precision == identity && it.document == saved.document
                }
                awaitMountedExposure(editor)
                Log.i("GzCanonLensFixture", "Named editor mounted after " +
                    "${SystemClock.elapsedRealtime() - namedOpenStarted}ms")
                val reopened = editor.awaitRegular { it.ownerId == namedAcknowledged.ownerId && it.viewport == null }
                assertEquals(namedAcknowledged, reopened)
                assertEquals(RegularPrecisionFormat.CANON_450D_CR2, reopened.precisionFormat)
                assertEquals(saved.history, reopened.history)

                editor.openMountedPhotoOption("Export image…")
                editor.deliverPngExport(output) {
                    val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(pending))
                    assertEquals(reopened.ownerId, pending.nativeOwnerId)
                    assertEquals(RegularPrecisionFormat.CANON_450D_CR2, request.precisionFormat)
                    assertEquals(identity, request.precision)
                    assertEquals(reopened.document, request.edits)
                    assertArrayEquals(sentinel, fixture.read(output))
                }
                waitForOutput("Saved $WIDTH × $HEIGHT · 16-bit PNG")
                val outside = CanonCr2Rgb16Point(WIDTH - 1, HEIGHT - 1, IntArray(3), IntArray(3))
                CanonCr2Rgb16Witness(WIDTH, HEIGHT).assertPng(context.contentResolver, output,
                    fixture.storage.cacheDir, listOf(inputAnchor.copy(x = unwarped.x), outside))
                assertNull(journal.read(ExportWorkspace.PHOTO))
                awaitMountedExposure(editor)
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId && it.viewport == null })
            })
            assertArrayEquals(original, fixture.read(source))
            assertArrayEquals(profileBytes, fixture.read(profile))
            assertArrayEquals(sensorGridBytes, fixture.read(sensorGrid))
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
