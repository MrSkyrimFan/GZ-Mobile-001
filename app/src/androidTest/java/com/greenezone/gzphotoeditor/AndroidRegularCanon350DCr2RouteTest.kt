package com.greenezone.gzphotoeditor

import android.content.ContentResolver
import android.net.Uri
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.InflaterInputStream
import kotlin.math.abs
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
class AndroidRegularCanon350DCr2RouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun cameraProducedCr2DevelopsAndReopensWithNativePngAndWideColorTiff() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val assets = instrumentation.context.assets
        val original = assets.open("raw_samples/canon_350d_raw_pixls_758.cr2").use { it.readBytes() }
        val anchors = assets.open("raw_samples/canon_350d_color_anchors.json").use {
            val data = JSONObject(it.bufferedReader().readText())
            data.keys().asSequence().map { key ->
                val (x, y) = key.split(',').map(String::toInt)
                val samples = data.getJSONArray(key)
                Point(x, y, IntArray(3) { samples.getJSONArray(0).getInt(it) },
                    IntArray(3) { samples.getJSONArray(1).getInt(it) })
            }.toList()
        }
        val originalSha = MessageDigest.getInstance("SHA-256").digest(original).toHexString()
        assertEquals("8cbb84e04d93b005fe082da9c954122a612b5281af00aa088d767850f343fd38", originalSha)
        assertEquals(10_586_467, original.size)
        assertEquals(10, anchors.size)
        assertTrue(anchors.any { !it.srgb.contentEquals(it.p3) })
        val identity = RegularPrecisionSource.Identity(originalSha, original.size.toLong(), WIDTH, HEIGHT)
        val profileBytes = calibrationBytes(WIDTH)
        val wrongGrid = calibrationBytes(WIDTH + 1)
        val sentinel = byteArrayOf(71, 9, 51, 3)
        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.cr2("canon-350d-original", original)
            val rejected = fixture.cr2("unsupported-canon", original.copyOf().apply {
                assertEquals('C'.code, this[202].toInt())
                this[202] = 'X'.code.toByte()
            })
            val png = fixture.png("canon-350d-native-png", sentinel)
            val tiff = fixture.tiff("canon-350d-native-p3-tiff", sentinel)
            val profile = fixture.lensCalibration("canon-350d-calibration", profileBytes)
            val wrongProfile = fixture.lensCalibration("canon-350d-wrong-grid", wrongGrid)
            val calibratedPng = fixture.png("canon-350d-calibrated-png", sentinel)
            lateinit var saved: NativeRegularState
            fixture.withRecreatedEditor(compose, beforeRecreate = { editor ->
                editor.openCanonCr2(source)
                val opened = editor.awaitRegular { it.uri == source && it.precision == identity }
                assertEquals(RegularPrecisionFormat.CANON_350D_CR2, opened.precisionFormat)
                editor.exposureValue("+0.00")
                editor.openCanonCr2(rejected)
                editor.waitText(
                    "Could not open file. Work unchanged. In Options → Open Canon EOS 350D CR2…, " +
                        "choose an original full-resolution 12-bit lossless CR2."
                )
                assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })
                editor.openCanonCr2(null)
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
                try {
                    editor.openProject(PROJECT)
                } catch (timeout: ComposeTimeoutException) {
                    fun observe(read: () -> Any): String = runCatching { read().toString() }
                        .getOrElse { "unavailable (${it.javaClass.simpleName})" }

                    val exactOptionsMatches = observe {
                        compose.onAllNodesWithText("Options", substring = false).fetchSemanticsNodes().size
                    }
                    val optionsVisible = observe { compose.onNodeWithTag("workspace-options").isDisplayed() }
                    val headerVisible = observe { compose.onNodeWithTag("workspace-header").isDisplayed() }
                    val restoringVisible = observe {
                        compose.onNodeWithText("Restoring work…", substring = false).isDisplayed()
                    }
                    timeout.addSuppressed(AssertionError(
                        "Named Open after Activity recreation timed out. Exact Options matches=$exactOptionsMatches, " +
                            "Options visible=$optionsVisible, header visible=$headerVisible, " +
                            "Restoring work visible=$restoringVisible. Acknowledged owner=${restored.ownerId}, " +
                            "contentRevision=${restored.contentRevision}, savedRef=${restored.savedRef}"
                    ))
                    throw timeout
                }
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
                    assertEquals(RegularPrecisionFormat.CANON_350D_CR2, request.precisionFormat)
                    assertEquals(identity, request.precision)
                    assertEquals(reopened.document, request.edits)
                    assertArrayEquals(sentinel, fixture.read(png))
                }
                waitForOutput("Saved 3456 × 2304 · 16-bit PNG")
                assertPng(resolver, png, fixture.storage.cacheDir, anchors)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                editor.sendTiff("Display P3", tiff) { assertArrayEquals(sentinel, fixture.read(tiff)) }
                waitForOutput("Saved 3456 × 2304 · 16-bit TIFF · Display P3")
                assertTiff(resolver, tiff, anchors)
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })

                val tools = compose.onNodeWithTag("regular-develop-tools")
                compose.waitUntil(15_000) { tools.isDisplayed() }
                val lens = hasText("Lens calibration", substring = false)
                tools.performScrollToNode(lens)
                compose.onNode(lens).assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                editor.waitText("Pinhole OpenCV JSON must match the developed 3456 × 2304 pixel grid.")

                editor.chooseLensCalibration(wrongProfile)
                editor.waitText("Use a supported pinhole OpenCV JSON calibration", substring = true)
                compose.onNodeWithText("Apply calibration", substring = false).assertDoesNotExist()
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })

                editor.chooseLensCalibration(profile)
                editor.waitText("Apply lens calibration?")
                compose.onNodeWithText("Apply calibration", substring = false)
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                val calibrated = editor.awaitRegular {
                    it.ownerId == reopened.ownerId && it.document.precisionLens.calibrationProfile != null
                }
                val optics = requireNotNull(calibrated.document.precisionLens.calibrationProfile)
                assertEquals(MessageDigest.getInstance("SHA-256").digest(profileBytes).toHexString(), optics.sha256)
                assertEquals(identity, calibrated.precision)
                assertEquals(reopened.document.copy(precisionLens = reopened.document.precisionLens.copy(
                    calibrationProfile = optics)), calibrated.document)
                assertEquals(reopened.history.undo + reopened.document, calibrated.history.undo)
                editor.undo()
                editor.awaitRegular { it.ownerId == reopened.ownerId && it.document == reopened.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == reopened.ownerId && it.document == calibrated.document }

                editor.openMountedPhotoOption("Save project as…")
                editor.waitText("Save editable project")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(CALIBRATED_PROJECT)
                compose.onNodeWithText("Save", substring = false)
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                editor.waitText("Project saved on your phone")
                val namedCalibration = requireNotNull(ProjectStore.loadNamed(fixture.storage, CALIBRATED_PROJECT))
                assertEquals(CALIBRATED_PROJECT, namedCalibration.project.name)
                assertEquals(calibrated.document, namedCalibration.content.document)
                assertEquals(reopened.document, ProjectStore.loadNamed(fixture.storage, PROJECT)?.content?.document)
                val savedCalibration = editor.awaitRegular { it.ownerId == reopened.ownerId &&
                    it.savedRef == namedCalibration.project && it.clean == calibrated.document }

                editor.openProject(namedCalibration.project.name, restoredPhoto = true)
                val restoredCalibration = editor.awaitRegular {
                    it.ownerId != savedCalibration.ownerId && it.savedRef == namedCalibration.project &&
                        it.document == calibrated.document && it.uri == source && it.precision == identity
                }
                editor.openMountedPhotoOption("Export image…")
                editor.deliverPngExport(calibratedPng) {
                    val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(pending))
                    assertEquals(restoredCalibration.ownerId, pending.nativeOwnerId)
                    assertEquals(RegularPrecisionFormat.CANON_350D_CR2, request.precisionFormat)
                    assertEquals(identity, request.precision)
                    assertEquals(calibrated.document, request.edits)
                    assertArrayEquals(sentinel, fixture.read(calibratedPng))
                }
                waitForOutput("Saved 3456 × 2304 · 16-bit PNG")
                // The synthetic inverse warp pulls the independently measured (1706,981)
                // sample into (1705,981) and leaves the far corner outside the source grid.
                val neighbor = anchors.single { it.x == 1706 && it.y == 981 }
                val unwarped = anchors.single { it.x == 1705 && it.y == 981 }
                assertTrue(!unwarped.srgb.contentEquals(neighbor.srgb))
                val black = intArrayOf(0, 0, 0)
                assertPng(resolver, calibratedPng, fixture.storage.cacheDir,
                    listOf(neighbor.copy(x = 1705), Point(WIDTH - 1, HEIGHT - 1, black, black)))
                assertNull(journal.read(ExportWorkspace.PHOTO))
                assertEquals(restoredCalibration, editor.awaitRegular { it.ownerId == restoredCalibration.ownerId })
            })
            assertArrayEquals(original, fixture.read(source))
            assertArrayEquals(profileBytes, fixture.read(profile))
            assertArrayEquals(wrongGrid, fixture.read(wrongProfile))
        }
    }

    private fun calibrationBytes(width: Int): ByteArray = """
        {
          "image_width": $width,
          "image_height": $HEIGHT,
          "camera_model": "pinhole",
          "camera_matrix": {"rows": 3, "cols": 3, "dt": "d",
              "data": [1728, 0, 1005, 0, 1152, 981, 0, 0, 1]},
          "distortion_coefficients": {"rows": 1, "cols": 5, "dt": "d",
              "data": [0.008705492711370262, 0, 0, 0, 0]}
        }
    """.trimIndent().toByteArray()

    private fun waitForOutput(text: String) {
        compose.waitUntil(75_000) {
            compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun assertPng(resolver: ContentResolver, uri: Uri, cache: File, points: List<Point>) {
        val compressed = File.createTempFile("cr2-color", ".idat", cache)
        try {
            compressed.outputStream().use { output ->
                DataInputStream(requireNotNull(resolver.openInputStream(uri)).buffered()).use { input ->
                    assertEquals(0x89504e470d0a1a0aUL.toLong(), input.readLong())
                    var srgb = false
                    var header = false
                    while (true) {
                        val length = input.readInt()
                        assertTrue(length in 0..131_072)
                        val name = ByteArray(4).also(input::readFully)
                        val bytes = ByteArray(length).also(input::readFully)
                        assertEquals(CRC32().apply { update(name); update(bytes) }.value.toInt(), input.readInt())
                        when (name.toString(Charsets.US_ASCII)) {
                            "IHDR" -> {
                                val shape = ByteBuffer.wrap(bytes)
                                assertEquals(WIDTH, shape.int)
                                assertEquals(HEIGHT, shape.int)
                                assertArrayEquals(byteArrayOf(16, 2, 0, 0, 0), ByteArray(5).also { shape.get(it) })
                                header = true
                            }
                            "sRGB" -> srgb = true
                            "IDAT" -> output.write(bytes)
                            "IEND" -> {
                                assertEquals(-1, input.read())
                                break
                            }
                        }
                    }
                    assertTrue(header && srgb)
                }
            }
            val rows = points.groupBy(Point::y)
            DataInputStream(InflaterInputStream(compressed.inputStream().buffered())).use { input ->
                val bytes = ByteArray(WIDTH * 6)
                val samples = ByteBuffer.wrap(bytes)
                for (y in 0 until HEIGHT) {
                    assertEquals(0, input.readUnsignedByte())
                    input.readFully(bytes)
                    for (point in rows[y].orEmpty()) compare(point, point.srgb, samples, point.x * 6)
                }
                assertEquals(-1, input.read())
            }
        } finally {
            check(compressed.delete())
        }
    }

    private fun assertTiff(resolver: ContentResolver, uri: Uri, points: List<Point>) {
        requireNotNull(resolver.openFileDescriptor(uri, "r")).use { descriptor ->
            java.io.FileInputStream(descriptor.fileDescriptor).use { file ->
                val channel = file.channel
                fun readAt(offset: Long, count: Int): ByteBuffer {
                    val data = ByteBuffer.allocate(count).order(ByteOrder.LITTLE_ENDIAN)
                    while (data.hasRemaining()) check(channel.read(data, offset + data.position()) > 0)
                    data.flip()
                    return data
                }
                val header = readAt(0, 10)
                assertEquals(0x4949, header.short.toInt())
                assertEquals(42, header.short.toInt())
                assertEquals(8, header.int)
                val entryCount = header.short.toInt()
                assertEquals(16, entryCount)
                val ifd = readAt(10, entryCount * 12 + 4)
                val fields = buildMap {
                    repeat(entryCount) {
                        val tag = ifd.short.toInt() and 0xffff
                        ifd.short
                        val size = ifd.int
                        put(tag, size to ifd.int)
                    }
                }
                assertEquals(0, ifd.int)
                assertEquals(WIDTH, fields.getValue(256).second)
                assertEquals(HEIGHT, fields.getValue(257).second)
                assertEquals(1, fields.getValue(259).second)
                assertEquals(3, fields.getValue(277).second)
                val bits = readAt(fields.getValue(258).second.toLong(), 6)
                repeat(3) { assertEquals(16, bits.short.toInt()) }
                val (profileLength, profileOffset) = fields.getValue(34_675)
                assertTrue(profileLength in 132..65_536)
                val profile = readAt(profileOffset.toLong(), profileLength).array()
                assertEquals(PrecisionTiff16.ColorSpace.DISPLAY_P3, PrecisionTiff16.workingProfileColorSpace(profile))
                val rows = fields.getValue(278).second
                val strips = fields.getValue(273).second
                for (point in points) {
                    val start = readAt(strips + (point.y / rows) * 4L, 4).int.toLong()
                    val at = start + ((point.y % rows) * WIDTH + point.x) * 6L
                    compare(point, point.p3, readAt(at, 6), 0)
                }
            }
        }
    }

    private fun compare(point: Point, expected: IntArray, data: ByteBuffer, at: Int) {
        for (channel in 0..2) {
            val actual = data.getShort(at + channel * 2).toInt() and 0xffff
            assertTrue("Sample ${point.x},${point.y} channel $channel expected ${expected[channel]}, got $actual",
                abs(expected[channel] - actual) <= 1)
        }
    }

    private data class Point(val x: Int, val y: Int, val srgb: IntArray, val p3: IntArray)

    private companion object {
        const val WIDTH = 3456
        const val HEIGHT = 2304
        const val PROJECT = "Canon 350D native fixture"
        const val CALIBRATED_PROJECT = "Canon 350D calibration"
    }
}
