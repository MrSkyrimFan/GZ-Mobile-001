package com.greenezone.gzphotoeditor

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NikonPackedNefSensor
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.PendingImageRecipe
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.editor.RegularRawCameraCapability
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.InflaterInputStream
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularD2hNefRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun actualLicensedD2hNefDevelopsAndReopensWithoutEmbeddedJpeg() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val original = instrumentation.context.assets.open("raw_samples/nikon_d2h_raw_pixls_5632.nef")
            .use { it.readBytes() }
        assertEquals(6_351_288, original.size)
        val digest = MessageDigest.getInstance("SHA-256").digest(original)
            .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        val camera = RegularRawCameraCapability.NIKON_D2H_UNCOMPRESSED_12
        assertEquals(camera.sampleSha256, digest)
        val sensor = NikonPackedNefSensor.open(original.inputStream(), camera)
        assertEquals(camera, sensor.variant)
        assertEquals(listOf(256.0 / 466, 1.0, 256.0 / 463), sensor.asShotNeutral)
        val columns = intArrayOf(0, 2, 6, 16, 255, 1248, 2479, 2495)
        assertArrayEquals(intArrayOf(192, 195, 159, 189, 25, 679, 34, 203),
            columns.map { sensor.rawSample(it, 0) }.toIntArray())
        assertArrayEquals(intArrayOf(198, 198, 110, 109, 147, 313, 91, 196),
            columns.map { sensor.rawSample(it, 17) }.toIntArray())
        // The last stored sample is 0x0c2 from the low nibble of 0xf0 and the final 0xc2 byte.
        assertArrayEquals(intArrayOf(195, 199, 34, 40, 90, 60, 166, 194),
            columns.map { sensor.rawSample(it, 1647) }.toIntArray())
        assertArrayEquals(intArrayOf(200, 31, 105, 188, 128), listOf(16 to 8, 17 to 8,
            16 to 9, 17 to 9, 2479 to 1639).map { (x, y) -> sensor.rawSample(x, y) }.toIntArray())

        val identity = RegularPrecisionSource.Identity(digest, original.size.toLong(), WIDTH, HEIGHT)
        val nonAdmitted = original.copyOf().apply {
            // The authentic type-2 MakerNote ColorBalance starts with ASCII 0102.
            assertEquals('2'.code, this[6335].toInt())
            this[6335] = '3'.code.toByte()
        }
        val sentinel = byteArrayOf(26, 57, 31, 73)
        RegularDngWorkspace(instrumentation.targetContext).use { fixture ->
            val source = fixture.nef("original-d2h", original)
            val rejected = fixture.nef("unsupported-balance", nonAdmitted)
            val alias = source.buildUpon().fragment("raw-delivery-alias").build()
            assertNotEquals(source, alias)
            val resolver = instrumentation.targetContext.contentResolver
            val sourceStat = requireNotNull(resolver.openFileDescriptor(source, "r")).use {
                android.system.Os.fstat(it.fileDescriptor)
            }
            val aliasStat = requireNotNull(resolver.openFileDescriptor(alias, "r")).use {
                android.system.Os.fstat(it.fileDescriptor)
            }
            assertEquals(sourceStat.st_dev, aliasStat.st_dev)
            assertEquals(sourceStat.st_ino, aliasStat.st_ino)
            val destination = fixture.png("developed-nef", sentinel)
            lateinit var saved: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openNef(source, d2h = true)
                val entry = editor.awaitRegular { it.uri == source && it.precision == identity }
                assertEquals(RegularPrecisionFormat.NIKON_D2H_NEF, entry.precisionFormat)
                editor.exposureValue("+0.00")
                editor.openNef(rejected, d2h = true)
                editor.waitText("This Nikon D2H NEF is unsupported or unreadable. Your current work is unchanged.")
                assertEquals(entry, editor.awaitRegular { it.ownerId == entry.ownerId })
                editor.openNef(source)
                editor.waitText("This Nikon D1H NEF is unsupported or unreadable. Your current work is unchanged.")
                assertEquals(entry, editor.awaitRegular { it.ownerId == entry.ownerId })
                editor.openNef(null, d2h = true)
                assertEquals(entry, editor.awaitRegular { it.ownerId == entry.ownerId })
                editor.setExposure(.5f, "+0.50")
                val exposed = editor.awaitRegular { it.ownerId == entry.ownerId && it.document.grade.exposure == .5f }
                assertEquals(entry.document, exposed.history.undo.last())
                editor.undo()
                editor.awaitRegular { it.ownerId == entry.ownerId && it.document == entry.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == entry.ownerId && it.document == exposed.document }
                editor.saveProject(PROJECT)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, PROJECT))
                assertEquals(PROJECT, named.project.name)
                assertEquals(exposed.document, named.content.document)
                saved = editor.awaitRegular { it.ownerId == entry.ownerId && it.savedRef == named.project &&
                    it.document == exposed.document && it.clean == exposed.document }
            }
            fixture.withEditor(compose) { editor ->
                val cold = editor.awaitRegular { it.ownerId == saved.ownerId && it.uri == source &&
                    it.savedRef == saved.savedRef && it.document == saved.document }
                assertEquals(identity, cold.precision)
                editor.openProject(PROJECT)
                val reopened = editor.awaitRegular { it.ownerId != cold.ownerId && it.uri == source &&
                    it.savedRef == cold.savedRef && it.document == cold.document }
                assertEquals(RegularPrecisionFormat.NIKON_D2H_NEF, reopened.precisionFormat)
                assertEquals(identity, reopened.precision)
                editor.exposureValue("+0.50")
                val journal = PendingExportJournal(fixture.storage.filesDir)
                editor.sendExport(alias) {
                    val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(pending))
                    assertEquals(reopened.ownerId, pending.nativeOwnerId)
                    assertEquals(RegularPrecisionFormat.NIKON_D2H_NEF, request.precisionFormat)
                    assertEquals(identity, request.precision)
                    assertEquals(reopened.document, request.edits)
                    val wire = requireNotNull(PendingImageRecipe.decode(pending.recipe))
                    val payload = JSONObject(wire.payload)
                    assertEquals("nikon-d2h-nef-to-srgb-png16-v1", payload.getString("precisionSchema"))
                    payload.getJSONObject("precisionSource").put("width", 2463)
                    assertNull(PhotoExportRequest.decode(pending.copy(
                        recipe = wire.copy(payload = payload.toString()).encode()
                    )))
                    payload.getJSONObject("precisionSource").put("width", WIDTH)
                    payload.put("precisionSchema", "nikon-d1h-nef-to-srgb-png16-v1")
                    assertNull(PhotoExportRequest.decode(pending.copy(
                        recipe = wire.copy(payload = payload.toString()).encode()
                    )))
                    assertArrayEquals(sentinel, fixture.read(destination))
                }
                compose.waitUntil(60_000) {
                    compose.onAllNodesWithText("Export destination cannot overwrite the original.", substring = true)
                        .fetchSemanticsNodes().isNotEmpty()
                }
                val failed = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                assertEquals(PendingExportPhase.RETRY, failed.phase)
                assertArrayEquals(original, fixture.read(source))
                compose.onNodeWithText("Retry export", substring = false).assertIsDisplayed().assertIsEnabled()
                    .performClick()
                editor.deliverPngExport(destination) {
                    val retry = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    assertNotEquals(failed.id, retry.id)
                    assertEquals(failed.recipe, retry.recipe)
                    assertArrayEquals(sentinel, fixture.read(destination))
                }
                compose.waitUntil(60_000) {
                    compose.onAllNodesWithText("Saved 2464 × 1632 · 16-bit PNG", substring = true)
                        .fetchSemanticsNodes().isNotEmpty()
                }
                assertPixels(fixture.read(destination))
                assertNull(journal.read(ExportWorkspace.PHOTO))
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
            }
            assertArrayEquals(original, fixture.read(source))
            assertArrayEquals(nonAdmitted, fixture.read(rejected))
        }
    }

    @Test fun d2hNativeLensCalibrationRequiresTheDevelopedCropAndSurvivesNamedReopen() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val original = instrumentation.context.assets.open("raw_samples/nikon_d2h_raw_pixls_5632.nef")
            .use { it.readBytes() }
        val digest = sha256(original)
        assertEquals(RegularRawCameraCapability.NIKON_D2H_UNCOMPRESSED_12.sampleSha256, digest)
        val identity = RegularPrecisionSource.Identity(digest, original.size.toLong(), WIDTH, HEIGHT)
        val profileBytes = d2hCalibration(WIDTH, HEIGHT)
        val rawGrid = d2hCalibration(2496, 1648)
        val sentinel = byteArrayOf(31, 49, 67, 85)
        val project = "Nikon D2H optical grid"

        RegularDngWorkspace(instrumentation.targetContext).use { fixture ->
            val source = fixture.nef("optical-source-d2h", original)
            val calibration = fixture.lensCalibration("d2h-calibration", profileBytes)
            val wrongCalibration = fixture.lensCalibration("d2h-uncropped-sensor-calibration", rawGrid)
            val destination = fixture.png("d2h-calibrated-output", sentinel)
            lateinit var saved: NativeRegularState

            fixture.withEditor(compose) { editor ->
                editor.openNef(source, d2h = true)
                val opened = editor.awaitRegular { it.uri == source && it.precision == identity }
                assertEquals(RegularPrecisionFormat.NIKON_D2H_NEF, opened.precisionFormat)
                editor.setExposure(.5f, "+0.50")
                val before = editor.awaitRegular { it.ownerId == opened.ownerId && it.document.grade.exposure == .5f }
                val tools = compose.onNodeWithTag("regular-develop-tools")
                compose.waitUntil(15_000) { tools.isDisplayed() }
                val lens = hasText("Lens calibration", substring = false)
                tools.performScrollToNode(lens)
                val lensChip = compose.onNode(lens and isEnabled())
                compose.waitUntil(15_000) { lensChip.isDisplayed() }
                lensChip.performClick()
                editor.waitText("Pinhole OpenCV JSON · 2464 × 1632 photo grid")

                editor.chooseLensCalibration(wrongCalibration)
                editor.waitText("Use a supported pinhole OpenCV JSON calibration", substring = true)
                compose.onNodeWithText("Apply calibration", substring = false).assertDoesNotExist()
                assertEquals(before, editor.awaitRegular { it.ownerId == opened.ownerId })

                editor.chooseLensCalibration(calibration)
                editor.waitText("Apply lens calibration?")
                compose.onNodeWithText("Apply calibration", substring = false)
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                val edited = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document.precisionLens.calibrationProfile != null
                }
                val profile = requireNotNull(edited.document.precisionLens.calibrationProfile)
                assertEquals(sha256(profileBytes), profile.sha256)
                assertEquals(WIDTH, profile.width)
                assertEquals(HEIGHT, profile.height)
                assertEquals(identity, edited.precision)
                assertEquals(before.document, edited.document.copy(
                    precisionLens = edited.document.precisionLens.copy(calibrationProfile = null)
                ))
                assertEquals(before.history.undo + before.document, edited.history.undo)
                editor.undo()
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document == before.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document == edited.document }

                editor.saveProject(project)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
                assertEquals(source, named.content.image)
                assertEquals(edited.document, named.content.document)
                saved = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.savedRef == named.project &&
                        it.document == edited.document && it.clean == edited.document
                }
            }
            fixture.withEditor(compose) { editor ->
                editor.awaitRecreatedPrecisionPhoto()
                editor.openProject(project, restoredPhoto = true)
                val reopened = editor.awaitRegular {
                    it.ownerId != saved.ownerId && it.savedRef == saved.savedRef &&
                        it.document == saved.document && it.uri == source
                }
                assertEquals(RegularPrecisionFormat.NIKON_D2H_NEF, reopened.precisionFormat)
                assertEquals(identity, reopened.precision)
                val journal = PendingExportJournal(fixture.storage.filesDir)
                editor.openMountedPhotoOption("Export image…")
                editor.deliverPngExport(destination) {
                    val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(pending))
                    assertEquals(reopened.ownerId, pending.nativeOwnerId)
                    assertEquals(reopened.precisionFormat, request.precisionFormat)
                    assertEquals(identity, request.precision)
                    assertEquals(reopened.document, request.edits)
                    val wire = requireNotNull(PendingImageRecipe.decode(pending.recipe))
                    assertEquals("nikon-d2h-nef-to-srgb-png16-v1", JSONObject(wire.payload).getString("precisionSchema"))
                    assertArrayEquals(sentinel, fixture.read(destination))
                }
                compose.waitUntil(60_000) {
                    compose.onAllNodesWithText("Saved 2464 × 1632 · 16-bit PNG", substring = true)
                        .fetchSemanticsNodes().isNotEmpty()
                }
                // The independent pinhole map fixes (1221,815), pulls (1349,201) at
                // (1344,204), and maps (2463,0) to (2499.211,-15.865), beyond the source.
                // The in-bounds RGB16 values are from the independent +0.50 EV witness.
                assertPixels(fixture.read(destination), listOf(
                    Pixel(1221, 815, intArrayOf(27302, 25682, 0)),
                    Pixel(1344, 204, intArrayOf(65535, 64279, 26360)),
                    Pixel(2463, 0, intArrayOf(0, 0, 0))
                ))
                assertNull(journal.read(ExportWorkspace.PHOTO))
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
            }
            assertArrayEquals(original, fixture.read(source))
            assertArrayEquals(profileBytes, fixture.read(calibration))
            assertArrayEquals(rawGrid, fixture.read(wrongCalibration))
        }
    }

    private fun d2hCalibration(width: Int, height: Int): ByteArray = """
        {
          "image_width": $width,
          "image_height": $height,
          "camera_model": "pinhole",
          "camera_matrix": {"rows": 3, "cols": 3, "dt": "d",
              "data": [1232, 0, 1221, 0, 816, 815, 0, 0, 1]},
          "distortion_coefficients": {"rows": 1, "cols": 5, "dt": "d",
              "data": [0, 0, -0.0016014737626713436, 0.006466682323071877, 0]}
        }
    """.trimIndent().toByteArray(Charsets.UTF_8)

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

    private data class Pixel(val x: Int, val y: Int, val rgb: IntArray)

    private fun assertPixels(bytes: ByteArray, probes: List<Pixel> = listOf(
            Pixel(0, 0, intArrayOf(19516, 21628, 0)),
            Pixel(1, 0, intArrayOf(20402, 21451, 0)),
            Pixel(0, 1, intArrayOf(20263, 21211, 0)),
            Pixel(3, 9, intArrayOf(21847, 21182, 0)),
            Pixel(1221, 815, intArrayOf(27302, 25682, 0)),
            Pixel(1349, 201, intArrayOf(65535, 64279, 26360)),
            Pixel(2343, 536, intArrayOf(17461, 25004, 25479)),
            Pixel(2414, 804, intArrayOf(31156, 30986, 25765)),
            Pixel(2463, 1631, intArrayOf(16658, 17306, 0))
        )
    ) {
        val samples = probes.groupBy(Pixel::y)
        val compressed = ByteArrayOutputStream()
        DataInputStream(bytes.inputStream()).use { input ->
            val signature = ByteArray(8).also(input::readFully)
            assertArrayEquals(byteArrayOf(0x89.toByte(),80,78,71,13,10,26,10), signature)
            var header = false
            var srgb = false
            while (true) {
                val length = input.readInt()
                assertTrue(length in 0..131_072)
                val name = ByteArray(4).also(input::readFully)
                val payload = ByteArray(length).also(input::readFully)
                assertEquals(CRC32().apply { update(name); update(payload) }.value.toInt(), input.readInt())
                when (String(name, Charsets.US_ASCII)) {
                    "IHDR" -> {
                        DataInputStream(payload.inputStream()).use { dimensions ->
                            assertEquals(WIDTH, dimensions.readInt())
                            assertEquals(HEIGHT, dimensions.readInt())
                            assertArrayEquals(byteArrayOf(16,2,0,0,0), ByteArray(5).also(dimensions::readFully))
                        }
                        header = true
                    }
                    "sRGB" -> srgb = true
                    "IDAT" -> compressed.write(payload)
                    "IEND" -> {
                        assertEquals(-1, input.read())
                        break
                    }
                }
            }
            assertTrue(header && srgb)
        }
        DataInputStream(InflaterInputStream(compressed.toByteArray().inputStream())).use { input ->
            val row = ByteArray(WIDTH * 6)
            for (y in 0 until HEIGHT) {
                assertEquals(0, input.readUnsignedByte())
                input.readFully(row)
                for (point in samples[y].orEmpty()) {
                    val at = point.x * 6
                    val rgb = IntArray(3) { channel ->
                        val offset = at + channel * 2
                        (row[offset].toInt() and 255) * 256 + (row[offset + 1].toInt() and 255)
                    }
                    assertArrayEquals("sample ${point.x},${point.y}", point.rgb, rgb)
                }
            }
            assertEquals(-1, input.read())
        }
    }

    private companion object {
        const val WIDTH = 2464
        const val HEIGHT = 1632
        const val PROJECT = "Nikon D2H native fixture"
    }
}
