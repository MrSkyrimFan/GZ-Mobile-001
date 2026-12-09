package com.greenezone.gzphotoeditor

import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.click
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportPixelSize
import com.greenezone.gzphotoeditor.editor.ExportPlacement
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NikonD1hNefSensor
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.PendingImageRecipe
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.editor.RegularRawCameraCapability
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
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
class AndroidRegularNefRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun actualLicensedD1hNefDevelopsAndReopensWithoutEmbeddedJpeg() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val original = instrumentation.context.assets.open("raw_samples/nikon_d1h_raw_pixls_5364.nef")
            .use { it.readBytes() }
        assertEquals(4_082_468, original.size)
        val digest = MessageDigest.getInstance("SHA-256").digest(original)
            .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        val camera = RegularRawCameraCapability.NIKON_D1H_UNCOMPRESSED_12
        assertEquals(camera.sampleSha256, digest)
        val sensor = NikonD1hNefSensor.open(original.inputStream())
        assertEquals(camera, sensor.variant)
        assertEquals(listOf(256.0 / 550, 1.0, 256.0 / 319), sensor.asShotNeutral)
        assertArrayEquals(intArrayOf(40, 59, 39, 146, 1510, 1654, 2443),
            intArrayOf(0, 1, 2, 33, 1004, 1005, 2011).map { sensor.rawSample(it, 0) }.toIntArray())
        assertArrayEquals(intArrayOf(32, 56, 36, 174, 1557, 1636, 1762),
            intArrayOf(0, 1, 2, 33, 1004, 1005, 2011).map { sensor.rawSample(it, 20) }.toIntArray())

        val identity = RegularPrecisionSource.Identity(digest, original.size.toLong(), WIDTH, HEIGHT)
        val nonAdmitted = original.copyOf().apply {
            // The original raw SubIFD Compression entry is SHORT 1 at this offset.
            assertEquals(1, this[85_933].toInt())
            this[85_933] = 7
        }
        val sentinel = byteArrayOf(26, 57, 31, 73)
        RegularDngWorkspace(instrumentation.targetContext).use { fixture ->
            val source = fixture.nef("original-d1h", original)
            val rejected = fixture.nef("compressed-flag", nonAdmitted)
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
                editor.openNef(source)
                val entry = editor.awaitRegular { it.uri == source && it.precision == identity }
                assertEquals(RegularPrecisionFormat.NIKON_D1H_NEF, entry.precisionFormat)
                editor.exposureValue("+0.00")
                editor.openNef(rejected)
                editor.waitText("This Nikon D1H NEF is unsupported or unreadable. Your current work is unchanged.")
                assertEquals(entry, editor.awaitRegular { it.ownerId == entry.ownerId })
                editor.openNef(null)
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
                assertEquals(RegularPrecisionFormat.NIKON_D1H_NEF, reopened.precisionFormat)
                assertEquals(identity, reopened.precision)
                editor.exposureValue("+0.50")
                val journal = PendingExportJournal(fixture.storage.filesDir)
                editor.sendExport(alias) {
                    val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(pending))
                    assertEquals(reopened.ownerId, pending.nativeOwnerId)
                    assertEquals(RegularPrecisionFormat.NIKON_D1H_NEF, request.precisionFormat)
                    assertEquals(identity, request.precision)
                    assertEquals(reopened.document, request.edits)
                    val wire = requireNotNull(PendingImageRecipe.decode(pending.recipe))
                    val payload = JSONObject(wire.payload)
                    assertEquals("nikon-d1h-nef-to-srgb-png16-v1", payload.getString("precisionSchema"))
                    payload.getJSONObject("precisionSource").put("width", 1999)
                    assertNull(PhotoExportRequest.decode(pending.copy(
                        recipe = wire.copy(payload = payload.toString()).encode()
                    )))
                    payload.getJSONObject("precisionSource").put("width", WIDTH)
                    payload.put("precisionSchema", "srgb-png16-v1")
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
                    compose.onAllNodesWithText("Saved 2000 × 1312 · 16-bit PNG", substring = true)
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

    @Test fun registeredNefResizesToWidePngAndRetriesWithoutChangingItsOriginal() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val original = instrumentation.context.assets.open("raw_samples/nikon_d1h_raw_pixls_5364.nef")
            .use { it.readBytes() }
        val digest = sha256(original)
        assertEquals(RegularRawCameraCapability.NIKON_D1H_UNCOMPRESSED_12.sampleSha256, digest)
        val identity = RegularPrecisionSource.Identity(digest, original.size.toLong(), WIDTH, HEIGHT)
        val outputWidth = 320
        val outputHeight = HEIGHT
        assertTrue(PrecisionPng16.supportsStandardDimensions(outputWidth, outputHeight))
        val sentinel = byteArrayOf(27, 46, 61, 82)
        RegularDngWorkspace(instrumentation.targetContext).use { fixture ->
            val source = fixture.nef("nef-resize-source", original)
            val alias = source.buildUpon().fragment("resized-nef-alias").build()
            val destination = fixture.png("p3-nef-sized", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            lateinit var edited: NativeRegularState
            lateinit var frozen: String

            fun pending() = requireNotNull(journal.read(ExportWorkspace.PHOTO)).also { record ->
                val request = requireNotNull(PhotoExportRequest.decode(record))
                assertEquals(record.recipe, request.encode())
                assertEquals(edited.ownerId, record.nativeOwnerId)
                assertEquals(source, request.source)
                assertEquals(RegularPrecisionFormat.NIKON_D1H_NEF, request.precisionFormat)
                assertEquals(identity, request.precision)
                assertEquals(edited.document, request.edits)
                assertEquals(ExportPixelSize(outputWidth, outputHeight), request.settings.customSize)
                assertEquals(ExportPlacement.FILL, request.settings.placement)
                assertEquals(ExportBackground.TRANSPARENT, request.settings.background)
                assertTrue(request.sizedPrecision && request.displayP3Png)
                assertNull(request.tiffColorSpace)
            }

            fixture.withEditor(compose) { editor ->
                editor.openNef(source)
                val entry = editor.awaitRegular { it.uri == source && it.precision == identity }
                editor.setExposure(.5f, "+0.50")
                edited = editor.awaitRegular { it.ownerId == entry.ownerId && it.document.grade.exposure == .5f }

                editor.openSizedPrecisionExport()
                val dialog = hasAnyAncestor(isDialog())
                compose.onNode(hasText("Display P3") and dialog).assertIsEnabled().performClick()
                compose.onNodeWithTag("regular-batch-size-PNG").assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                compose.onNodeWithTag("regular-native-size-custom").assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                compose.onNodeWithTag("regular-native-custom-width").performScrollTo()
                    .performTextReplacement(outputWidth.toString())
                compose.onNodeWithTag("regular-native-custom-height").performScrollTo()
                    .performTextReplacement(outputHeight.toString())
                val outputSize = "Output: $outputWidth × $outputHeight pixels"
                editor.waitText(outputSize)
                compose.onNodeWithText(outputSize).performScrollTo().assertIsDisplayed()
                compose.onNodeWithTag("regular-batch-placement-PNG").performScrollTo()
                    .assertIsEnabled().performTouchInput { click(center) }
                compose.onNodeWithTag("regular-batch-placement-PNG-FILL").assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                compose.onNodeWithTag("regular-native-size-export").assertIsEnabled().performClick()
                editor.deliverPngExport(alias) { frozen = pending().recipe }
                compose.waitUntil(60_000) {
                    compose.onAllNodesWithText("Export destination cannot overwrite the original.", substring = true)
                        .fetchSemanticsNodes().isNotEmpty()
                }
                assertEquals(PendingExportPhase.RETRY, pending().phase)
                assertArrayEquals(original, fixture.read(source))
                assertArrayEquals(sentinel, fixture.read(destination))
            }

            fixture.withEditor(compose) { editor ->
                editor.waitText("Resume export")
                assertEquals(frozen, pending().recipe)
                compose.onNodeWithText("Retry export").assertIsEnabled().performClick()
                editor.deliverPngExport(destination) { assertEquals(frozen, pending().recipe) }
                compose.waitUntil(60_000) {
                    compose.onAllNodesWithText("Saved $outputWidth × $outputHeight · 16-bit PNG", substring = true)
                        .fetchSemanticsNodes().isNotEmpty()
                }
                // Fill keeps the source's scale and rounds no sample positions in the centered
                // 320-column crop. Reference colors convert the original sRGB witnesses via D65 XYZ.
                assertPixels(fixture.read(destination), listOf(
                    Pixel(159, 653, intArrayOf(56228, 45842, 36451, 65535)),
                    Pixel(160, 654, intArrayOf(54947, 44943, 36911, 65535))
                ), width = outputWidth, height = outputHeight, displayP3 = true)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                assertEquals(edited, editor.awaitRegular { it.ownerId == edited.ownerId })
            }
            assertArrayEquals(original, fixture.read(source))
        }
    }

    @Test fun d1hNativeLensCalibrationSurvivesUndoNamedReopenAndExportsTheMappedRawPixels() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val original = instrumentation.context.assets.open("raw_samples/nikon_d1h_raw_pixls_5364.nef")
            .use { it.readBytes() }
        val digest = sha256(original)
        assertEquals(RegularRawCameraCapability.NIKON_D1H_UNCOMPRESSED_12.sampleSha256, digest)
        val identity = RegularPrecisionSource.Identity(digest, original.size.toLong(), WIDTH, HEIGHT)
        val profileBytes = d1hCalibration(WIDTH, HEIGHT)
        val wrongGrid = d1hCalibration(2012, 1324)
        val sentinel = byteArrayOf(15, 35, 55, 75)
        val project = "Nikon D1H optical grid"
        val preparedAt = AtomicLong()

        RegularDngWorkspace(instrumentation.targetContext,
            beforeNativeOpenPublication = { preparedAt.set(SystemClock.elapsedRealtime()) }
        ).use { fixture ->
            val source = fixture.nef("optical-source-d1h", original)
            val calibration = fixture.lensCalibration("d1h-calibration", profileBytes)
            val wrongCalibration = fixture.lensCalibration("d1h-uncropped-sensor-calibration", wrongGrid)
            val destination = fixture.png("d1h-calibrated-output", sentinel)
            lateinit var saved: NativeRegularState

            fixture.withEditor(compose) { editor ->
                editor.openNef(source)
                val opened = editor.awaitRegular { it.uri == source && it.precision == identity }
                editor.setExposure(.5f, "+0.50")
                val before = editor.awaitRegular { it.ownerId == opened.ownerId && it.document.grade.exposure == .5f }
                val tools = compose.onNodeWithTag("regular-develop-tools")
                compose.waitUntil(15_000) { tools.isDisplayed() }
                val lens = hasText("Lens calibration", substring = false)
                tools.performScrollToNode(lens)
                val lensChip = compose.onNode(lens and isEnabled())
                compose.waitUntil(15_000) { lensChip.isDisplayed() }
                lensChip.performClick()
                editor.waitText("Pinhole OpenCV JSON · 2000 × 1312 photo grid")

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
                val optics = requireNotNull(edited.document.precisionLens.calibrationProfile)
                assertEquals(sha256(profileBytes), optics.sha256)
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
                saved = editor.awaitRegular { it.ownerId == opened.ownerId &&
                    it.savedRef == named.project && it.document == edited.document }
            }
            fixture.withEditor(compose) { editor ->
                editor.awaitRecreatedPrecisionPhoto()
                editor.awaitRegular { it.ownerId == saved.ownerId && it.savedRef == saved.savedRef &&
                    it.document == saved.document && it.uri == source }
                editor.openMountedPhotoOption("Open project…")
                editor.waitText(project)
                compose.onNodeWithText(project, substring = false).performScrollTo()
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                editor.waitText("Open project")
                preparedAt.set(0L)
                val openStarted = SystemClock.elapsedRealtime()
                compose.onNodeWithText("Open project", substring = false)
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                var observed: NativeRegularState? = null
                val reopened = try {
                    editor.awaitRegular {
                        observed = it
                        it.ownerId != saved.ownerId && it.savedRef == saved.savedRef &&
                            it.document == saved.document && it.uri == source
                    }
                } catch (timeout: ComposeTimeoutException) {
                    val prepared = preparedAt.get().takeIf { it >= openStarted }?.minus(openStarted)
                    val openStatus = hasAnyAncestor(isDialog()) or
                        hasText("Could not open that project.", substring = true)
                    val mounted = runCatching {
                        compose.onAllNodes(openStatus).fetchSemanticsNodes()
                            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                            .map { it.text }.distinct().take(16)
                    }.getOrElse { listOf("Unavailable (${it.javaClass.simpleName})") }
                    val detail = "D1H named Open prepublicationMs=$prepared, sameOwner=${observed?.ownerId == saved.ownerId}, " +
                        "sameSavedRef=${observed?.savedRef == saved.savedRef}, " +
                        "sameDocument=${observed?.document == saved.document}, mounted=$mounted"
                    Log.i("GzD1hNamedOpen", detail)
                    timeout.addSuppressed(AssertionError(detail))
                    throw timeout
                }
                assertEquals(RegularPrecisionFormat.NIKON_D1H_NEF, reopened.precisionFormat)
                assertEquals(identity, reopened.precision)
                val journal = PendingExportJournal(fixture.storage.filesDir)
                lateinit var pickingId: String
                editor.openMountedPhotoOption("Export image…")
                editor.deliverPngExport(destination) {
                    val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(pending))
                    assertEquals(reopened.ownerId, pending.nativeOwnerId)
                    assertEquals(reopened.precisionFormat, request.precisionFormat)
                    assertEquals(identity, request.precision)
                    assertEquals(reopened.document, request.edits)
                    assertArrayEquals(sentinel, fixture.read(destination))
                    pickingId = pending.id
                }
                // The independent pinhole map fixes (999,653), pulls (1500,500) at (1492,503),
                // and samples above the source at (0,0). RGB values come from the existing
                // independent +0.50 EV witness for this exact original.
                val mappedPixels = listOf(
                    Pixel(999, 653, intArrayOf(58240, 45336, 35021)),
                    Pixel(1492, 503, intArrayOf(65535, 64042, 58767)),
                    Pixel(0, 0, intArrayOf(0, 0, 0))
                )
                try {
                    compose.waitUntil(60_000) {
                        compose.onAllNodesWithText("Saved 2000 × 1312 · 16-bit PNG", substring = true)
                            .fetchSemanticsNodes().isNotEmpty()
                    }
                } catch (timeout: ComposeTimeoutException) {
                    val journalState = runCatching {
                        journal.read(ExportWorkspace.PHOTO)?.let {
                            "phase=${it.phase}, picker ID matches=${it.id == pickingId}"
                        } ?: "cleared"
                    }.getOrElse { "unreadable (${it.javaClass.simpleName})" }
                    val destinationState = runCatching {
                        val bytes = fixture.read(destination)
                        when {
                            bytes.contentEquals(sentinel) -> "original sentinel (${bytes.size} bytes)"
                            bytes.isEmpty() -> "empty"
                            else -> {
                                val result = runCatching { assertPixels(bytes, mappedPixels) }
                                if (result.isSuccess) "verified mapped 16-bit PNG (${bytes.size} bytes)"
                                else "unverified output (${bytes.size} bytes, readback=${result.exceptionOrNull()?.javaClass?.simpleName})"
                            }
                        }
                    }.getOrElse { "unreadable (${it.javaClass.simpleName})" }
                    val notices = runCatching {
                        compose.onAllNodes(
                            hasText("export", substring = true, ignoreCase = true) or
                                hasText("Saved ", substring = true) or hasText("Choose another destination"),
                            useUnmergedTree = true
                        ).fetchSemanticsNodes().flatMap {
                            it.config.getOrNull(SemanticsProperties.Text).orEmpty()
                        }.map { it.text.take(140) }.distinct().take(6)
                    }.getOrElse { listOf("unavailable (${it.javaClass.simpleName})") }
                    timeout.addSuppressed(AssertionError(
                        "D1H export at timeout: journal=$journalState, destination=$destinationState, notices=$notices"
                    ))
                    throw timeout
                }
                assertPixels(fixture.read(destination), mappedPixels)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
            }
            assertArrayEquals(original, fixture.read(source))
            assertArrayEquals(profileBytes, fixture.read(calibration))
            assertArrayEquals(wrongGrid, fixture.read(wrongCalibration))
        }
    }

    private fun d1hCalibration(width: Int, height: Int): ByteArray = """
        {
          "image_width": $width,
          "image_height": $height,
          "camera_model": "pinhole",
          "camera_matrix": {"rows": 3, "cols": 3, "dt": "d",
              "data": [1000, 0, 999, 0, 656, 653, 0, 0, 1]},
          "distortion_coefficients": {"rows": 1, "cols": 5, "dt": "d",
              "data": [0, 0, -0.006764203075152703, 0.008286022571356442, 0]}
        }
    """.trimIndent().toByteArray(Charsets.UTF_8)

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private data class Pixel(val x: Int, val y: Int, val rgb: IntArray)

    private fun assertPixels(bytes: ByteArray, probes: List<Pixel> = listOf(
            Pixel(0, 0, intArrayOf(11991, 12375, 10186)),
            Pixel(999, 653, intArrayOf(58240, 45336, 35021)),
            Pixel(1000, 654, intArrayOf(56889, 44457, 35693)),
            Pixel(55, 14, intArrayOf(17822, 18779, 14167)),
            Pixel(1999, 1311, intArrayOf(57329, 56733, 54311)),
            Pixel(1500, 500, intArrayOf(65535, 64042, 58767)),
            Pixel(1700, 550, intArrayOf(61916, 59522, 54832))
        ),
        width: Int = WIDTH,
        height: Int = HEIGHT,
        displayP3: Boolean = false
    ) {
        val channels = if (displayP3) 4 else 3
        val samples = probes.groupBy(Pixel::y)
        val compressed = ByteArrayOutputStream()
        DataInputStream(bytes.inputStream()).use { input ->
            val signature = ByteArray(8).also(input::readFully)
            assertArrayEquals(byteArrayOf(0x89.toByte(),80,78,71,13,10,26,10), signature)
            var header = false
            var srgb = false
            var p3 = false
            while (true) {
                val length = input.readInt()
                assertTrue(length in 0..131_072)
                val name = ByteArray(4).also(input::readFully)
                val payload = ByteArray(length).also(input::readFully)
                assertEquals(CRC32().apply { update(name); update(payload) }.value.toInt(), input.readInt())
                when (String(name, Charsets.US_ASCII)) {
                    "IHDR" -> {
                        DataInputStream(payload.inputStream()).use { dimensions ->
                            assertEquals(width, dimensions.readInt())
                            assertEquals(height, dimensions.readInt())
                            val colorType: Byte = if (displayP3) 6 else 2
                            assertArrayEquals(byteArrayOf(16, colorType, 0, 0, 0),
                                ByteArray(5).also(dimensions::readFully))
                        }
                        header = true
                    }
                    "sRGB" -> srgb = true
                    "iCCP" -> {
                        val expectedName = "Display P3".toByteArray(Charsets.ISO_8859_1)
                        assertArrayEquals(expectedName, payload.copyOfRange(0, expectedName.size))
                        assertEquals(0, payload[expectedName.size].toInt())
                        assertEquals(0, payload[expectedName.size + 1].toInt())
                        val profile = InflaterInputStream(payload.inputStream(expectedName.size + 2,
                            payload.size - expectedName.size - 2)).use { it.readBytes() }
                        assertEquals("f8ca23ac787e3ea2da1a82b85d2c08c1da3999cb7a6a6eb57ef85116f631c436",
                            sha256(profile))
                        p3 = true
                    }
                    "IDAT" -> compressed.write(payload)
                    "IEND" -> {
                        assertEquals(-1, input.read())
                        break
                    }
                }
            }
            assertTrue(header)
            assertEquals(displayP3, p3)
            assertEquals(!displayP3, srgb)
        }
        DataInputStream(InflaterInputStream(compressed.toByteArray().inputStream())).use { input ->
            val row = ByteArray(width * channels * 2)
            for (y in 0 until height) {
                assertEquals(0, input.readUnsignedByte())
                input.readFully(row)
                for (point in samples[y].orEmpty()) {
                    val at = point.x * channels * 2
                    val rgb = IntArray(channels) { channel ->
                        val offset = at + channel * 2
                        (row[offset].toInt() and 255) * 256 + (row[offset + 1].toInt() and 255)
                    }
                    if (displayP3 && point.rgb[3] != 0) {
                        assertEquals(point.rgb[3], rgb[3])
                        for (channel in 0..2) {
                            assertEquals("sample ${point.x},${point.y}, channel $channel",
                                point.rgb[channel].toDouble(), rgb[channel].toDouble(), 2.0)
                        }
                    } else {
                        assertArrayEquals("sample ${point.x},${point.y}", point.rgb, rgb)
                    }
                }
            }
            assertEquals(-1, input.read())
        }
    }

    private companion object {
        const val WIDTH = 2000
        const val HEIGHT = 1312
        const val PROJECT = "Nikon D1H native fixture"
    }
}
