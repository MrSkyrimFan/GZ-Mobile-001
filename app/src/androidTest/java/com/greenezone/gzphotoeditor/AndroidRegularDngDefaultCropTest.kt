package com.greenezone.gzphotoeditor

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.DngBadPixels
import com.greenezone.gzphotoeditor.editor.DngSensor
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.InflaterInputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularDngDefaultCropTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun actualOddDefaultCropKeepsNeighborInterpolationAndExactNamedDngPixels() {
        val bytes = Base64.getDecoder().decode(FIXTURE)
        val fractionalOrigin = bytes.copyOf().apply {
            // Origin H changes from 3/3 to 3/6, with all sample bytes and other tags intact.
            ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).putInt(386, 6)
        }
        assertEquals(IDENTITY.byteLength, bytes.size.toLong())
        assertEquals(IDENTITY.sha256, MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) })
        val neutral = EditDocument()
        val reduced = EditDocument(grade = Grade(exposure = -1f))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        RegularDngWorkspace(context).use { fixture ->
            val active = fixture.sensor("odd-default-crop", bytes)
            val rejected = fixture.sensor("fractional-default-crop", fractionalOrigin)
            val ordinaryBytes = RegularDngTestBytes.regularPng()
            val ordinary = fixture.png("ordinary", ordinaryBytes)
            val sentinel = RegularDngTestBytes.destinationSentinel
            val output = fixture.png("default-crop-export", sentinel)
            lateinit var savedOwner: String
            fixture.withEditor(compose) { editor ->
                editor.openDng(active)
                editor.exposureValue("+0.00")
                val opened = editor.awaitRegular { it.uri == active && it.precision == IDENTITY }
                assertEquals(RegularPrecisionFormat.DNG, opened.precisionFormat)
                assertEquals(neutral, opened.document)
                editor.setExposure(-1f, "-1.00")
                editor.undo()
                editor.exposureValue("+0.00")
                editor.redo()
                editor.exposureValue("-1.00")
                val edited = editor.awaitRegular { it.ownerId == opened.ownerId && it.document == reduced }
                assertEquals(listOf(neutral), edited.history.undo)
                assertTrue(edited.history.redo.isEmpty())
                assertEquals(IDENTITY, edited.precision)

                editor.saveProject(PROJECT)
                val saved = requireNotNull(ProjectStore.loadNamed(fixture.storage, PROJECT))
                val manifest = requireNotNull(saved.content.linkedWork)
                val record = runBlocking {
                    when (val result = fixture.store.loadNamed(manifest, saved.project)) {
                        is NativeWorkResult.Ok -> requireNotNull(result.value.regular)
                        is NativeWorkResult.Failed -> error("The default-crop DNG could not reopen: " + result.reason)
                    }
                }
                assertEquals(active, record.uri)
                assertEquals(reduced, record.clean)
                assertEquals(IDENTITY, record.precision)
                assertEquals(RegularPrecisionFormat.DNG, record.precisionFormat)
                val savedWorking = editor.awaitRegular { it.savedRef == saved.project && it.clean == reduced }
                savedOwner = savedWorking.ownerId

                editor.openDng(rejected)
                editor.waitText("This DNG is unsupported or unreadable. Your current work is unchanged.")
                assertEquals(savedWorking, editor.awaitRegular { it.ownerId == savedOwner })
                assertArrayEquals(sentinel, fixture.read(output))
                assertArrayEquals(bytes, fixture.read(active))
                assertArrayEquals(fractionalOrigin, fixture.read(rejected))
            }
            fixture.withEditor(compose) { editor ->
                editor.exposureValue("-1.00")
                val recovered = editor.awaitRegular { it.uri == active && it.ownerId == savedOwner }
                assertEquals(IDENTITY, recovered.precision)
                editor.openOrdinary(ordinary)
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isNotEmpty()
                }
                val other = editor.awaitRegular { it.uri == ordinary }
                assertNull(other.precision)
                editor.openProject(PROJECT)
                editor.exposureValue("-1.00")
                val reopened = editor.awaitRegular { it.uri == active && it.precision == IDENTITY }
                assertNotEquals(savedOwner, reopened.ownerId)
                assertNotEquals(other.ownerId, reopened.ownerId)
                assertEquals(RegularPrecisionFormat.DNG, reopened.precisionFormat)
                assertEquals(reduced, reopened.document)
                assertEquals(reduced, reopened.clean)
                assertEquals(listOf(neutral), reopened.history.undo)
                assertTrue(reopened.history.redo.isEmpty())

                val journal = PendingExportJournal(fixture.storage.filesDir)
                editor.sendExport(output) {
                    assertArrayEquals(sentinel, fixture.read(output))
                    val request = requireNotNull(PhotoExportRequest.decode(requireNotNull(journal.read(ExportWorkspace.PHOTO))))
                    assertEquals(IDENTITY, request.precision)
                    assertEquals(RegularPrecisionFormat.DNG, request.precisionFormat)
                    assertEquals(reduced, request.edits)
                }
                editor.waitText("Saved 3 × 2 · 16-bit PNG", substring = true)
                assertCropPixels(fixture.read(output))
                assertNull(journal.read(ExportWorkspace.PHOTO))
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
                assertArrayEquals(bytes, fixture.read(active))
                assertArrayEquals(ordinaryBytes, fixture.read(ordinary))
                assertArrayEquals(fractionalOrigin, fixture.read(rejected))
            }
        }
    }

    @Test fun actualInterleavedFieldsDecodeTheLogicalBayerCropAndReopenNamed() {
        val bytes = Base64.getDecoder().decode(INTERLEAVED)
        val identity = RegularPrecisionSource.Identity("bf62143df498b29da92d98ff26124d74848e39edd424bba5d282717c20babafc", 621, 3, 2)
        val rejected = bytes.copyOf().apply {
            // LONG ColumnInterleaveFactor, with the rest of the physical source untouched.
            ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).putInt(342, 8)
        }
        assertEquals(identity.byteLength, bytes.size.toLong())
        assertEquals(identity.byteLength, rejected.size.toLong())
        assertEquals(identity.sha256, MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) })
        val frame = DngSensor.decode(bytes)
        assertEquals("1.7.1.0", frame.metadata.backwardVersion)
        assertEquals(DngSensor.ActiveArea(1, 1, 6, 6), frame.metadata.activeArea)
        val logical = intArrayOf(
            131, 293, 165, 339, 223,
            309, 500, 351, 554, 417,
            185, 355, 235, 417, 309,
            383, 582, 441, 652, 523,
            279, 457, 345, 535, 435
        )
        assertArrayEquals(logical, IntArray(25) { frame.rawSample(it % 5, it / 5) })
        val neutral = EditDocument()
        val edited = EditDocument(grade = Grade(exposure = -1f))
        val project = "DNG interleaved fields"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        RegularDngWorkspace(context).use { fixture ->
            val original = fixture.sensor("interleaved-dng", bytes)
            val invalid = fixture.sensor("interleaved-out-of-range", rejected)
            val ordinaryBytes = RegularDngTestBytes.regularPng()
            val ordinary = fixture.png("ordinary-before-interleaved-reopen", ordinaryBytes)
            val sentinel = RegularDngTestBytes.destinationSentinel
            val output = fixture.png("interleaved-dng-export", sentinel)
            lateinit var savedOwner: String
            fixture.withEditor(compose) { editor ->
                editor.openDng(original)
                editor.exposureValue("+0.00")
                val opened = editor.awaitRegular { it.uri == original && it.precision == identity }
                assertEquals(RegularPrecisionFormat.DNG, opened.precisionFormat)
                assertEquals(neutral, opened.document)
                editor.setExposure(-1f, "-1.00")
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document == edited }
                editor.undo()
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document == neutral }
                editor.redo()
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document == edited }
                editor.saveProject(project)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
                val saved = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == named.project &&
                    it.document == edited && it.clean == edited }
                assertEquals(edited, named.content.document)
                assertEquals(listOf(neutral), saved.history.undo)
                savedOwner = saved.ownerId

                editor.openDng(invalid)
                editor.waitText("This DNG is unsupported or unreadable. Your current work is unchanged.")
                assertEquals(saved, editor.awaitRegular { it.ownerId == savedOwner })
                assertArrayEquals(sentinel, fixture.read(output))
                assertArrayEquals(bytes, fixture.read(original))
                assertArrayEquals(rejected, fixture.read(invalid))
            }
            fixture.withEditor(compose) { editor ->
                editor.exposureValue("-1.00")
                val cold = editor.awaitRegular { it.uri == original && it.ownerId == savedOwner &&
                    it.document == edited && it.precision == identity }
                editor.openOrdinary(ordinary)
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isNotEmpty()
                }
                val other = editor.awaitRegular { it.uri == ordinary }
                assertNull(other.precision)
                editor.openProject(project)
                editor.exposureValue("-1.00")
                val reopened = editor.awaitRegular { it.uri == original && it.precision == identity &&
                    it.ownerId != cold.ownerId && it.ownerId != other.ownerId && it.savedRef == cold.savedRef }
                assertEquals(RegularPrecisionFormat.DNG, reopened.precisionFormat)
                assertEquals(edited, reopened.document)
                assertEquals(edited, reopened.clean)
                assertEquals(listOf(neutral), reopened.history.undo)

                val journal = PendingExportJournal(fixture.storage.filesDir)
                editor.sendExport(output) {
                    val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(pending))
                    assertEquals(reopened.ownerId, pending.nativeOwnerId)
                    assertEquals(identity, request.precision)
                    assertEquals(RegularPrecisionFormat.DNG, request.precisionFormat)
                    assertEquals(edited, request.edits)
                    assertArrayEquals(sentinel, fixture.read(output))
                }
                editor.waitText("Saved 3 × 2 · 16-bit PNG", substring = true)
                assertCropPixels(fixture.read(output))
                assertNull(journal.read(ExportWorkspace.PHOTO))
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
                assertArrayEquals(bytes, fixture.read(original))
                assertArrayEquals(rejected, fixture.read(invalid))
                assertArrayEquals(ordinaryBytes, fixture.read(ordinary))
            }
        }
    }

    @Test fun actualListedStageOneBadPixelRepairsTheNamedDngAndNativePng16() {
        val listed = verifyStageOneBadPixel(constantMarker = false)
        val marked = verifyStageOneBadPixel(constantMarker = true)
        assertArrayEquals(listed, marked)
        verifyStageOneRectangleRounding()
        verifyStageOneBadPixelRectangle()
    }

    private fun verifyStageOneRectangleRounding() {
        val width = 29
        fun repair(height: Int, defects: List<Pair<Int, Int>>, sample: (Int, Int) -> Int): Map<Int, Int> {
            val data = ByteBuffer.allocate(32 + defects.size * 16).order(ByteOrder.BIG_ENDIAN)
            data.putInt(1).putInt(5).putInt(0x01030000).putInt(0).putInt(data.capacity() - 20)
                .putInt(0).putInt(0).putInt(defects.size)
            defects.forEach { (x, y) -> data.putInt(y).putInt(x).putInt(y + 1).putInt(x + 1) }
            val repair = DngBadPixels.read(data.array(), 0x01070100, DngSensor.BayerPattern.RGGB, width, 16,
                DngSensor.ActiveArea(0, 0, height, width)) {}
            return repair.estimate(sample) {}
        }

        val midpoint = repair(3, (2..26 step 2).map { it to 1 }) { x, y ->
            assertEquals(1, y)
            when (x) {
                0 -> 16
                28 -> 469
                else -> error("The midpoint needs both known-good endpoints.")
            }
        }
        assertEquals(243, midpoint.getValue(width + 14))

        val crossed = (2..26 step 2).map { it to 4 } + listOf(14 to 2, 14 to 6, 14 to 8)
        val combined = repair(11, crossed) { x, y ->
            check((x to y) !in crossed)
            when (x to y) {
                0 to 4 -> 16
                28 to 4 -> 469
                14 to 0 -> 240
                14 to 10 -> 246
                else -> 300
            }
        }
        // 242.5 from the row and 242.4 from the column give 242.45 before rounding.
        assertEquals(242, combined.getValue(4 * width + 14))
    }

    private fun verifyStageOneBadPixelRectangle() {
        val bytes = Base64.getDecoder().decode(RECTANGULAR_DEFECT)
        val identity = RegularPrecisionSource.Identity(
            "9b2bce64fed4fe55326c290522256d1081fad07e1a64ebf4b0fc37d278421bf7", 682, 3, 2
        )
        assertEquals(identity.byteLength, bytes.size.toLong())
        assertEquals(identity.sha256, MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) })
        val unreadable = bytes.copyOf().also {
            // A valid half-open rectangle reaches the top and left of the active area.
            ByteBuffer.wrap(it, it.size - 16, 16).order(ByteOrder.BIG_ENDIAN)
                .putInt(1).putInt(1).putInt(3).putInt(3)
        }
        val emptyRectangle = bytes.copyOf().also {
            ByteBuffer.wrap(it, it.size - 8, 4).order(ByteOrder.BIG_ENDIAN).putInt(3)
        }
        assertThrows(DngSensor.Malformed::class.java) { DngSensor.decode(emptyRectangle) }
        assertThrows(DngSensor.Unsupported::class.java) { DngSensor.decode(unreadable) }

        val frame = DngSensor.decode(bytes)
        val black = intArrayOf(16, 24, 32, 40)
        for ((x, y, repaired) in listOf(Triple(2, 2, 228), Triple(3, 2, 340),
            Triple(2, 3, 510), Triple(3, 3, 658), Triple(4, 2, 252))) {
            assertEquals(1_023, frame.rawSample(x, y))
            val phase = (y and 1) * 2 + (x and 1)
            assertEquals((repaired - black[phase]) / 984f, frame.linearSample(x, y), .000001f)
        }
        assertEquals(542, frame.rawSample(4, 3))
        assertEquals((542 - 32) / 984f, frame.linearSample(4, 3), .000001f)

        val project = "DNG rectangular defect"
        val edited = EditDocument(grade = Grade(exposure = -1f))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.sensor("stage-one-rectangle", bytes)
            val insufficient = fixture.sensor("stage-one-unbracketed-rectangle", unreadable)
            val sentinel = RegularDngTestBytes.destinationSentinel
            val output = fixture.pngInDownloads("stage-one-rectangle-png16", sentinel)
            lateinit var saved: NativeRegularState
            fixture.withRecreatedEditor(compose, beforeRecreate = { editor ->
                editor.openDng(source)
                editor.exposureValue("+0.00")
                val opened = editor.awaitRegular { it.uri == source && it.precision == identity }
                assertEquals(RegularPrecisionFormat.DNG, opened.precisionFormat)
                editor.setExposure(-1f, "-1.00")
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document == edited }
                editor.saveProject(project, scrollToCommand = true)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
                saved = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == named.project && it.clean == edited }
            }, afterRecreate = { editor ->
                assertEquals(saved, editor.awaitRegular { it.ownerId == saved.ownerId })
                editor.openProject(project, restoredPhoto = true)
                val reopened = editor.awaitRegular {
                    it.ownerId != saved.ownerId && it.savedRef == saved.savedRef && it.uri == source &&
                        it.precision == identity && it.document == edited && it.clean == edited
                }
                val exposure = compose.onNode(
                    hasContentDescription("Adjust Exposure", substring = false) and isEnabled()
                )
                compose.waitUntil(15_000) { exposure.isDisplayed() }
                editor.exposureValue("-1.00")
                assertEquals(listOf(EditDocument()), reopened.history.undo)
                assertTrue(reopened.history.redo.isEmpty())
                val journal = PendingExportJournal(fixture.storage.filesDir)
                editor.openMountedPhotoOption("Export image…")
                editor.deliverPngExport(output) {
                    assertArrayEquals(sentinel, fixture.read(output))
                    val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(pending))
                    assertEquals(reopened.ownerId, pending.nativeOwnerId)
                    assertEquals(identity, request.precision)
                    assertEquals(RegularPrecisionFormat.DNG, request.precisionFormat)
                    assertEquals(edited, request.edits)
                }
                editor.waitText("Saved 3 × 2 · 16-bit PNG", substring = true)
                val delivered = fixture.read(output)
                val rows = readCropPixels(delivered)
                // Independent per-phase ramps, black subtraction, 3×3 Bayer means, -1 EV and IEC sRGB.
                val expected = listOf(
                    intArrayOf(23718, 31581, 38426, 24352, 28662, 38690, 24967, 32470, 38951),
                    intArrayOf(24038, 34735, 38806, 24662, 32470, 39066, 25267, 35784, 39324)
                )
                expected.indices.forEach { y ->
                    expected[y].indices.forEach { channel ->
                        assertEquals(expected[y][channel].toDouble(), rows[y][channel].toDouble(), 1.0)
                    }
                }
                assertNull(journal.read(ExportWorkspace.PHOTO))
                editor.openMountedDng(insufficient)
                editor.waitText("This DNG is unsupported or unreadable. Your current work is unchanged.")
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
                assertArrayEquals(delivered, fixture.read(output))
                assertArrayEquals(bytes, fixture.read(source))
                assertArrayEquals(unreadable, fixture.read(insufficient))
            })
        }
    }

    private fun verifyStageOneBadPixel(constantMarker: Boolean): ByteArray {
        val bytes = if (constantMarker) constantMarkerBayerDngBytes() else listedPointBayerDngBytes()
        val identity = if (constantMarker) RegularPrecisionSource.Identity(
            "3dccde7de9c1784005f22fe8f7db1160ee384a99c8d679e4f118d75bef9bed5d", 638, 3, 2
        ) else RegularPrecisionSource.Identity(
            "343bd869c5c0e05879084575fd44ea200ae7769a743c868041164c26566d9ee5", 650, 3, 2
        )
        assertEquals(identity.byteLength, bytes.size.toLong())
        assertEquals(identity.sha256, MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) })
        // The defect is stored at (3,3), or (2,2) in the ActiveArea and (1,1) in the export crop.
        assertEquals(1_023, DngSensor.decode(bytes).rawSample(2, 2))
        val neutral = EditDocument()
        val edited = EditDocument(grade = Grade(exposure = -1f))
        val name = if (constantMarker) "DNG marked bad pixel" else "DNG listed bad pixel"
        val role = if (constantMarker) "constant" else "listed"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        lateinit var delivered: ByteArray
        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.sensor("$role-stage-one-point", bytes)
            val sentinel = RegularDngTestBytes.destinationSentinel
            val output = fixture.pngInDownloads("$role-stage-one-png16", sentinel)
            lateinit var saved: NativeRegularState
            fixture.withRecreatedEditor(compose, beforeRecreate = { editor ->
                editor.openDng(source)
                editor.exposureValue("+0.00")
                val opened = editor.awaitRegular { it.uri == source && it.precision == identity }
                assertEquals(RegularPrecisionFormat.DNG, opened.precisionFormat)
                assertEquals(neutral, opened.document)
                editor.setExposure(-1f, "-1.00")
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document == edited }
                editor.saveProject(name, scrollToCommand = true)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                saved = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == named.project && it.clean == edited }
            }, afterRecreate = { editor ->
                assertEquals(saved, editor.awaitRegular { it.ownerId == saved.ownerId })
                editor.openProject(name, restoredPhoto = true)
                val reopened = editor.awaitRegular {
                    it.ownerId != saved.ownerId && it.savedRef == saved.savedRef && it.uri == source && it.precision == identity
                }
                val exposure = compose.onNode(
                    hasContentDescription("Adjust Exposure", substring = false) and isEnabled()
                )
                compose.waitUntil(15_000) { exposure.isDisplayed() }
                editor.exposureValue("-1.00")
                assertEquals(RegularPrecisionFormat.DNG, reopened.precisionFormat)
                assertEquals(edited, reopened.document)
                assertEquals(edited, reopened.clean)
                assertEquals(listOf(neutral), reopened.history.undo)
                assertTrue(reopened.history.redo.isEmpty())

                val journal = PendingExportJournal(fixture.storage.filesDir)
                editor.openMountedPhotoOption("Export image…")
                editor.deliverPngExport(output) {
                    assertArrayEquals(sentinel, fixture.read(output))
                    val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(pending))
                    assertEquals(reopened.ownerId, pending.nativeOwnerId)
                    assertEquals(identity, request.precision)
                    assertEquals(RegularPrecisionFormat.DNG, request.precisionFormat)
                    assertEquals(edited, request.edits)
                }
                editor.waitText("Saved 3 × 2 · 16-bit PNG", substring = true)
                delivered = fixture.read(output)
                val rows = readCropPixels(delivered)
                // All eight red donor sites are 320. With black 16, denominator (1024 - 40),
                // and -1 EV before sRGB encoding, repaired red is 28146. The defect would give 48693.
                assertEquals(28146.0, rows[1][3].toDouble(), 1.0)
                assertEquals(30581.0, rows[1][4].toDouble(), 1.0)
                assertEquals(36483.0, rows[1][5].toDouble(), 1.0)
                assertEquals(28146.0, rows[0][0].toDouble(), 1.0)
                assertEquals(27927.0, rows[0][1].toDouble(), 1.0)
                assertEquals(34127.0, rows[0][2].toDouble(), 1.0)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
                if (constantMarker) {
                    val invalidBytes = constantMarkerBayerDngBytes(phase = 4)
                    assertThrows(DngSensor.Unsupported::class.java) { DngSensor.decode(invalidBytes) }
                    val invalid = fixture.sensor("constant-stage-one-invalid-phase", invalidBytes)
                    editor.openMountedDng(invalid)
                    editor.waitText("This DNG is unsupported or unreadable. Your current work is unchanged.")
                    assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
                    assertArrayEquals(delivered, fixture.read(output))
                    assertArrayEquals(invalidBytes, fixture.read(invalid))
                }
                assertArrayEquals(bytes, fixture.read(source))
            })
        }
        return delivered
    }

    private fun readCropPixels(bytes: ByteArray): List<IntArray> {
        val compressed = ByteArrayOutputStream()
        val chunks = mutableListOf<String>()
        DataInputStream(bytes.inputStream()).use { png ->
            assertEquals(0x89504E470D0A1A0AuL.toLong(), png.readLong())
            while (true) {
                val size = png.readInt()
                assertTrue(size in 0..1_024)
                val kind = ByteArray(4).also(png::readFully)
                val data = ByteArray(size).also(png::readFully)
                val expectedCrc = CRC32().apply { update(kind); update(data) }.value.toInt()
                assertEquals(expectedCrc, png.readInt())
                val name = kind.toString(Charsets.US_ASCII)
                chunks += name
                when (name) {
                    "IHDR" -> DataInputStream(data.inputStream()).use {
                        assertEquals(3, it.readInt())
                        assertEquals(2, it.readInt())
                        assertArrayEquals(byteArrayOf(16, 2, 0, 0, 0), it.readBytes())
                    }
                    "sRGB" -> assertArrayEquals(byteArrayOf(0), data)
                    "gAMA" -> assertEquals(45_455, DataInputStream(data.inputStream()).readInt())
                    "IDAT" -> compressed.write(data)
                    "IEND" -> {
                        assertEquals(0, size)
                        assertEquals(-1, png.read())
                        break
                    }
                    else -> error("Unexpected PNG chunk " + name)
                }
            }
        }
        assertEquals(listOf("IHDR", "sRGB", "gAMA", "IDAT", "IEND"), chunks)
        return DataInputStream(InflaterInputStream(compressed.toByteArray().inputStream())).use { rows ->
            List(2) {
                assertEquals(0, rows.readUnsignedByte())
                IntArray(9) { rows.readUnsignedShort() }
            }.also { assertEquals(-1, rows.read()) }
        }
    }

    private fun assertCropPixels(bytes: ByteArray) {
        // Independent ActiveArea neighbors and black phases on the 5 × 5 lattice.
        // Stored ColorMatrix1 is XYZ D65→sRGB and AsShotNeutral is (1, 1, 1), so apply
        // -1 EV to each camera mean divided by (1024 - 40), then the sRGB transfer.
        val expected = listOf(
            intArrayOf(20884, 27927, 34127, 22152, 28789, 35034, 23985, 30186, 35913),
            intArrayOf(22726, 29292, 35493, 24091, 30581, 36483, 25952, 31731, 37441)
        )
        val rows = readCropPixels(bytes)
        expected.indices.forEach { assertArrayEquals(expected[it], rows[it]) }
    }

    private companion object {
        // Stored optical-black border, 6 × 6 ActiveArea, 3 × 2 crop. In stored coordinates
        // rectangle [3, 5) × [3, 5) covers all four phases and the list adds the red code at (5, 3).
        // The underlying R, Gr, Gb and B ramps are separately affine before codes are set to 1023.
        const val RECTANGULAR_DEFECT =
            "SUkqAAgAAAAbAP4ABAABAAAAAAAAAAABBAABAAAACAAAAAEBBAABAAAACAAAAAIBAwABAAAADAAAAAMBAwABAAAAAQAAAA" +
            "YBAwABAAAAI4AAAAoBAwABAAAAAQAAABEBBAABAAAAEgIAABIBAwABAAAAAQAAABUBAwABAAAAAQAAABYBBAABAAAACAAA" +
            "ABcBBAABAAAAYAAAAI2CAwACAAAAAgACAI6CAQAEAAAAAAEBAhLGAQAEAAAAAQcBABPGAQAEAAAAAQMAABTGAgAYAAAAag" +
            "EAABnGAwACAAAAAgACABrGAwAEAAAAggEAAB3GBAABAAAAAAQAAB/GBQACAAAAigEAACDGBAACAAAAmgEAACHGCgAJAAAA" +
            "ogEAACjGBQADAAAA6gEAAFrGAwABAAAAFQAAAI3GBAAEAAAAAgIAAEDHBwA4AAAAcgIAAAAAAAASAgAANAIAAFYCAAAhAA" +
            "AAIQAAAAsAAABJbmRlcGVuZGVudCBJbnNldCBCYXllcgAQABgAIAAoAAIAAAABAAAAAgAAAAEAAAADAAAAAgAAAB8yAAB3" +
            "DwAAt/7//9YAAABK+P//dw8AALsA8//aaA0A6ycZANpoDQCnjgAA2mgNAMECAACBMQAA5/X//4ExAADBAgAAmwIAAAEAAA" +
            "ABAAAAAQAAAAEAAAABAAAAAQAAAAEAAAABAAAABwAAAAcAAAA+c+c+c+c+c+c+c+c+cMASQNgTQPAUQ+c+cc4mYe4ngg4o" +
            "o+c+cMwUQ/8/8/8WQ+c+cd4oA/8/8h4qQ+c+cNgWQPAXQQgYQ+c+ce4pog4qwi4r4+c+c+c+c+c+c+c+c+cAAAABAAAABQ" +
            "EDAAAAAAAAAAAAJAAAAAMAAAABAAAAAQAAAAMAAAAFAAAAAwAAAAMAAAAFAAAABQ=="

        // The known logical lattice below, independently packed by listing physical row fields
        // [0,3,6,1,4,2,5] and column fields [0,2,4,6,1,3,5] across three TIFF strips.
        const val INTERLEAVED =
            "SUkqAAgAAAAcAP4ABAABAAAAAAAAAAABBAABAAAABwAAAAEBBAABAAAABwAAAAIBAwABAAAADAAAAAMBAwABAAAAAQAAAA" +
            "YBAwABAAAAI4AAAAoBAwABAAAAAQAAABEBBAADAAAAXgEAABIBAwABAAAAAQAAABUBAwABAAAAAQAAABYBBAABAAAAAwAA" +
            "ABcBBAADAAAAagEAAI2CAwACAAAAAgACAI6CAQAEAAAAAAEBAhLGAQAEAAAAAQcBABPGAQAEAAAAAQcBABTGAgAYAAAAdg" +
            "EAABnGAwACAAAAAgACABrGAwAEAAAAjgEAAB3GBAABAAAAAAQAAB/GBQACAAAAlgEAACDGBAACAAAApgEAACHGCgAJAAAA" +
            "rgEAACjGBQADAAAA9gEAAFrGAwABAAAAFQAAAI3GBAAEAAAADgIAAB/HAwABAAAAAwAAAEPNBAABAAAAAgAAAAAAAAAeAg" +
            "AAQAIAAGICAAAhAAAAIQAAAAsAAABJbmRlcGVuZGVudCBJbnNldCBCYXllcgAQABgAIAAoAAMAAAADAAAABQAAAAUAAAAD" +
            "AAAAAgAAAB8yAAB3DwAAt/7//9YAAABK+P//dw8AALsA8//aaA0A6ycZANpoDQCnjgAA2mgNAMECAACBMQAA5/X//4ExAA" +
            "DBAgAAmwIAAAEAAAABAAAAAQAAAAEAAAABAAAAAQAAAAEAAAABAAAABgAAAAYAAADqfqfqfqfqfqfqf+pxYxoepwuQ6xNf" +
            "6n6n6n6n6n6n6n8A6nElFT6nCDClDf/qckYozqcX8bkgv+px9CKupxNRXxofAOpxySF+pxFxWRs/"

        const val PROJECT = "DNG default crop fixture"
        val IDENTITY = RegularPrecisionSource.Identity(
            "cbf7270a7f2b8501eff82b73ee6c7d323757231eb9479db6bc8c402d6807558d", 597, 3, 2
        )
        // Independently encoded II TIFF, 7 × 7 packed Bayer, ActiveArea of 5 × 5,
        // integer-rational origin (1,1) and explicit 3 × 2 default crop.
        const val FIXTURE =
            "SUkqAAgAAAAaAP4ABAABAAAAAAAAAAABBAABAAAABwAAAAEBBAABAAAABwAAAAIBAwABAAAADAAAAAMBAwABAAAAAQAAAAYB" +
            "AwABAAAAI4AAAAoBAwABAAAAAQAAABEBBAADAAAARgEAABIBAwABAAAAAQAAABUBAwABAAAAAQAAABYBBAABAAAAAwAAABcB" +
            "BAADAAAAUgEAAI2CAwACAAAAAgACAI6CAQAEAAAAAAEBAhLGAQAEAAAAAQcBABPGAQAEAAAAAQAAABTGAgAYAAAAXgEAABnG" +
            "AwACAAAAAgACABrGAwAEAAAAdgEAAB3GBAABAAAAAAQAAB/GBQACAAAAfgEAACDGBAACAAAAjgEAACHGCgAJAAAAlgEAACjG" +
            "BQADAAAA3gEAAFrGAwABAAAAFQAAAI3GBAAEAAAA9gEAAAAAAAAGAgAAKAIAAEoCAAAhAAAAIQAAAAsAAABJbmRlcGVuZGVu" +
            "dCBJbnNldCBCYXllcgAQABgAIAAoAAMAAAADAAAABQAAAAUAAAADAAAAAgAAAB8yAAB3DwAAt/7//9YAAABK+P//dw8AALsA" +
            "8//aaA0A6ycZANpoDQCnjgAA2mgNAMECAACBMQAA5/X//4ExAADBAgAAmwIAAAEAAAABAAAAAQAAAAEAAAABAAAAAQAAAAEA" +
            "AAABAAAABgAAAAYAAADqfqfqfqfqfqfqf+pwgxJQpRUw3+p/6nE1H0FfIqGh6n8A6nC5FjDrGhE16n/qcX8kYbkowgvqf+px" +
            "FxyRWSFxs+p/AOp+p+p+p+p+p+p/"
    }
}

/** Independently packed II TIFF with one listed Stage 1 defect and eight constant red donor sites. */
internal fun listedPointBayerDngBytes(): ByteArray = Base64.getDecoder().decode(
    "SUkqAAgAAAAbAP4ABAABAAAAAAAAAAABBAABAAAABwAAAAEBBAABAAAABwAAAAIBAwABAAAADAAAAAMBAwABAAAAAQAAAAYB" +
    "AwABAAAAI4AAAAoBAwABAAAAAQAAABEBBAADAAAAUgEAABIBAwABAAAAAQAAABUBAwABAAAAAQAAABYBBAABAAAAAwAAABcB" +
    "BAADAAAAXgEAAI2CAwACAAAAAgACAI6CAQAEAAAAAAEBAhLGAQAEAAAAAQcBABPGAQAEAAAAAQMAABTGAgAYAAAAagEAABnG" +
    "AwACAAAAAgACABrGAwAEAAAAggEAAB3GBAABAAAAAAQAAB/GBQACAAAAigEAACDGBAACAAAAmgEAACHGCgAJAAAAogEAACjG" +
    "BQADAAAA6gEAAFrGAwABAAAAFQAAAI3GBAAEAAAAAgIAAEDHBwAoAAAAYgIAAAAAAAASAgAANAIAAFYCAAAhAAAAIQAAAAsA" +
    "AABJbmRlcGVuZGVudCBJbnNldCBCYXllcgAQABgAIAAoAAMAAAADAAAABQAAAAUAAAADAAAAAgAAAB8yAAB3DwAAt/7//9YA" +
    "AABK+P//dw8AALsA8//aaA0A6ycZANpoDQCnjgAA2mgNAMECAACBMQAA5/X//4ExAADBAgAAmwIAAAEAAAABAAAAAQAAAAEA" +
    "AAABAAAAAQAAAAEAAAABAAAABgAAAAYAAADqfqfqfqfqfqfqf+pxQBJRQBUxQOp/6nE1H0FfIqGh6n8A6nFAFjP/GhFA6n/q" +
    "cX8kYbkowgvqf+pxQByRQCFxQOp/AOp+p+p+p+p+p+p/AAAAAAEAAAAFAQMAAAAAAAAAAAAUAAAAAwAAAAEAAAAAAAAAAwAA" +
    "AAM="
)

/** Replace only the final Stage 1 declaration, leaving the independently packed sensor codes intact. */
private fun constantMarkerBayerDngBytes(phase: Int = 3): ByteArray {
    val listed = listedPointBayerDngBytes()
    val tiff = ByteBuffer.wrap(listed).order(ByteOrder.LITTLE_ENDIAN)
    val ifd = tiff.getInt(4)
    val entry = (0 until tiff.getShort(ifd).toInt()).map { ifd + 2 + it * 12 }.single {
        (tiff.getShort(it).toInt() and 0xffff) == 51_008
    }
    val offset = tiff.getInt(entry + 8)
    check(tiff.getInt(entry + 4) == 40 && offset + 40 == listed.size)
    val constant = listed.copyOf(offset + 28)
    ByteBuffer.wrap(constant).order(ByteOrder.LITTLE_ENDIAN).putInt(entry + 4, 28)
    ByteBuffer.wrap(constant, offset, 28).order(ByteOrder.BIG_ENDIAN)
        .putInt(1).putInt(4).putInt(0x01030000).putInt(0).putInt(8)
        .putInt(1_023).putInt(phase)
    return constant
}
