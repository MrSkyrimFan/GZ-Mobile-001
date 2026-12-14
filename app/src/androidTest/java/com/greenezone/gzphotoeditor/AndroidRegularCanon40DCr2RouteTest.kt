package com.greenezone.gzphotoeditor

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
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
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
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
        val trace = OpenTrace(compose, resolver)
        withCanon40DWorkspace(context, { trace.beforePublication() }) { fixture, owned ->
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
            val png = owned.create("sRGB", "png", "image/png", sentinel)
            val tiff = owned.create("display-p3", "tif", "image/tiff", sentinel)
            lateinit var saved: NativeRegularState
            fixture.withRecreatedEditor(compose, beforeRecreate = { editor ->
                val opened = trace.open("initial", editor, source, action = { editor.openCanon40dCr2(source) }) {
                    it.uri == source && it.precision == identity
                }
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
                val reopened = trace.open("named", editor, source, saved, action = { editor.openProject(PROJECT) }) {
                    it.ownerId != saved.ownerId && it.savedRef == saved.savedRef && it.document == saved.document
                }
                assertEquals(source, reopened.uri)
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
                waitForOutput("Saved 3888 × 2592 · 16-bit PNG", journal)
                witness.assertPng(resolver, png, fixture.storage.cacheDir, anchors)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                editor.sendTiff("Display P3", tiff) { assertArrayEquals(sentinel, fixture.read(tiff)) }
                waitForOutput("Saved 3888 × 2592 · 16-bit TIFF · Display P3", journal)
                witness.assertTiff(resolver, tiff, anchors)
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
            })
            assertArrayEquals(original, fixture.read(source))
        }
    }

    @Test fun eos40dLensCalibrationUsesTheDevelopedGridAndSurvivesNamedReopen() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val assets = instrumentation.context.assets
        val original = assets.open("raw_samples/canon_40d_raw_pixls_2101.cr2").use { it.readBytes() }
        val originalSha = MessageDigest.getInstance("SHA-256").digest(original).toHexString()
        assertEquals("775c806358fedddec7622113a5e399a3330bd5a65e35e37ae1108d8bf58067be", originalSha)
        assertEquals(10_931_826, original.size)
        val identity = RegularPrecisionSource.Identity(originalSha, original.size.toLong(), WIDTH, HEIGHT)
        val anchors = readCanonCr2Anchors(assets, "raw_samples/canon_40d_color_anchors.json")
        val unwarped = anchors.single { it.x == 1911 && it.y == 1077 }
        val input = anchors.single { it.x == 1912 && it.y == 1077 }
        assertFalse(unwarped.srgb.contentEquals(input.srgb))

        val fx = 1944.0
        val fy = 1296.0
        val cx = 800.0
        val cy = unwarped.y.toDouble()
        val dx = unwarped.x - cx
        val k1 = fx * fx / (dx * dx * dx)
        assertEquals(input.x.toDouble(), unwarped.x + k1 * dx * (dx / fx) * (dx / fx), 1e-9)
        val cornerDx = WIDTH - 1 - cx
        val cornerDy = HEIGHT - 1 - cy
        val radiusSquared = (cornerDx / fx) * (cornerDx / fx) + (cornerDy / fy) * (cornerDy / fy)
        val cornerScale = 1.0 + k1 * radiusSquared
        assertTrue(cx + cornerDx * cornerScale >= WIDTH && cy + cornerDy * cornerScale >= HEIGHT)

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
        val sensorGridBytes = calibration(3944, 2622)
        val sentinel = byteArrayOf(71, 9, 51, 3)
        val project = "Canon 40D lens grid"
        val developTools = hasTestTag("regular-develop-tools")
        val exposureChip = hasText("Exposure", substring = false) and hasAnyAncestor(developTools) and isEnabled()

        fun awaitMountedExposure(editor: RegularDngEditor) {
            val selectedChip = compose.onNode(exposureChip and isSelected())
            val slider = compose.onNode(hasContentDescription("Adjust Exposure", substring = false) and isEnabled())
            compose.waitUntil(15_000) { selectedChip.isDisplayed() && slider.isDisplayed() }
            editor.exposureValue("+0.50")
        }

        val trace = OpenTrace(compose, resolver)
        withCanon40DWorkspace(context, { trace.beforePublication() }) { fixture, owned ->
            fixture.onNativeRestoreStage = trace::recordPreparationStage
            val source = fixture.cr2("canon-40d-optics-original", original)
            val profile = fixture.lensCalibration("canon-40d-developed-grid", profileBytes)
            val sensorGrid = fixture.lensCalibration("canon-40d-sensor-grid", sensorGridBytes)
            val output = owned.create("calibrated-sRGB", "png", "image/png", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)

            fixture.withEditor(compose) { editor ->
                val opened = trace.open("initial optics", editor, source, action = { editor.openCanon40dCr2(source) }) {
                    it.uri == source && it.precision == identity && it.precisionFormat == RegularPrecisionFormat.CANON_40D_CR2
                }
                editor.setExposure(.5f, "+0.50")
                val exposed = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document.grade.exposure == .5f
                }
                val tools = compose.onNode(developTools)
                val lens = hasText("Lens calibration", substring = false) and hasAnyAncestor(developTools)
                compose.waitUntil(15_000) { tools.isDisplayed() }
                tools.performScrollToNode(lens)
                val lensChip = compose.onNode(lens and isEnabled())
                compose.waitUntil(15_000) { lensChip.isDisplayed() }
                lensChip.performTouchInput { click(center) }
                editor.waitText("Pinhole OpenCV JSON must match the developed $WIDTH × $HEIGHT pixel grid.")

                val apply = compose.onNodeWithText("Apply calibration", substring = false)
                editor.chooseLensCalibration(sensorGrid)
                editor.waitText("Use a supported pinhole OpenCV JSON calibration", substring = true)
                apply.assertDoesNotExist()
                assertEquals(exposed, editor.awaitRegular { it.ownerId == opened.ownerId })

                editor.chooseLensCalibration(profile)
                editor.waitText("Apply lens calibration?")
                apply.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                editor.waitText("Calibration active · $WIDTH × $HEIGHT")
                val calibrated = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document.precisionLens.calibrationProfile != null
                }
                val lensProfile = requireNotNull(calibrated.document.precisionLens.calibrationProfile)
                assertEquals(profileSha, lensProfile.sha256)
                assertEquals(WIDTH, lensProfile.width)
                assertEquals(HEIGHT, lensProfile.height)
                assertEquals(identity, calibrated.precision)
                // Use the ordinary cache for this profile, with room for the bilinear neighbor.
                assertTrue(lensProfile.calibration(WIDTH, HEIGHT).sourceRowWindow(HEIGHT) <= 13)
                assertEquals(exposed.document.copy(precisionLens = exposed.document.precisionLens.copy(
                    calibrationProfile = lensProfile
                )), calibrated.document)
                assertEquals(exposed.history.undo + exposed.document, calibrated.history.undo)
                assertTrue(calibrated.history.redo.isEmpty())

                tools.performScrollToNode(exposureChip)
                compose.onNode(exposureChip).assertIsDisplayed().performTouchInput { click(center) }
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

                val dialog = hasAnyAncestor(isDialog())
                val projectRow = hasText(project, substring = false) and dialog
                val open = hasText("Open project", substring = false) and dialog
                val enabledOpen = compose.onNode(open and isEnabled())
                fun awaitNamedOpen() {
                    compose.onNode(projectRow and isSelected()).assertIsDisplayed()
                    compose.waitUntil(15_000) { enabledOpen.isDisplayed() }
                }
                fun tapNamedOpen() {
                    compose.onNode(projectRow and isSelected()).assertIsDisplayed()
                    enabledOpen.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                }
                fun writeSourceLastByte(value: Int) {
                    requireNotNull(resolver.openOutputStream(source, "wt")).use {
                        it.write(original, 0, original.lastIndex)
                        it.write(value)
                    }
                }

                editor.openMountedPhotoOption("Open project…")
                editor.waitText(project)
                compose.onNode(projectRow).performScrollTo().assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                awaitNamedOpen()
                val lastByte = original.last().toInt()
                try {
                    writeSourceLastByte(lastByte xor 1)
                    trace.refuseChangedNamedSource(editor, source, saved, ::tapNamedOpen)
                    val retained = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
                    assertEquals(named.project, retained.project)
                    assertEquals(named.content.image, retained.content.image)
                    assertEquals(named.content.document, retained.content.document)
                    assertEquals(named.content.linkedWork, retained.content.linkedWork)
                } finally {
                    writeSourceLastByte(lastByte)
                }
                compose.onNode(hasText("OK", substring = false) and dialog)
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }

                awaitNamedOpen()
                val reopened = trace.open("named optics", editor, source, saved, action = ::tapNamedOpen) {
                    it.ownerId != saved.ownerId && it.savedRef == named.project &&
                        it.document == saved.document && it.uri == source && it.precision == identity
                }
                awaitMountedExposure(editor)
                assertEquals(saved.copy(ownerId = reopened.ownerId), reopened)
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId && it.viewport == null })

                editor.openMountedPhotoOption("Export image…")
                editor.deliverPngExport(output) {
                    val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(pending))
                    assertEquals(reopened.ownerId, pending.nativeOwnerId)
                    assertEquals(RegularPrecisionFormat.CANON_40D_CR2, request.precisionFormat)
                    assertEquals(identity, request.precision)
                    assertEquals(reopened.document, request.edits)
                    assertArrayEquals(sentinel, fixture.read(output))
                }
                waitForOutput("Saved $WIDTH × $HEIGHT · 16-bit PNG", journal)
                val outside = CanonCr2Rgb16Point(WIDTH - 1, HEIGHT - 1, IntArray(3), IntArray(3))
                CanonCr2Rgb16Witness(WIDTH, HEIGHT).assertPng(resolver, output, fixture.storage.cacheDir,
                    listOf(input.copy(x = unwarped.x), outside))
                assertNull(journal.read(ExportWorkspace.PHOTO))
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
                assertArrayEquals(original, fixture.read(source))
                assertArrayEquals(profileBytes, fixture.read(profile))
                assertArrayEquals(sensorGridBytes, fixture.read(sensorGrid))
            }
        }
    }

    private fun withCanon40DWorkspace(
        context: Context,
        beforePublication: suspend () -> Unit,
        body: (RegularDngWorkspace, OutputDocuments) -> Unit
    ) {
        RegularDngWorkspace(context, beforePublication).use { fixture ->
            OutputDocuments(context).use { files -> body(fixture, files) }
        }
    }

    private class OutputDocuments(context: Context) : Closeable {
        private val resolver = context.contentResolver
        private val documents = mutableListOf<Uri>()

        fun create(role: String, extension: String, mime: String, bytes: ByteArray): Uri {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-canon40d-$role-${UUID.randomUUID()}.$extension")
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
            documents += uri
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            return uri
        }

        override fun close() {
            var failure: Throwable? = null
            for (uri in documents.asReversed()) {
                try {
                    assertEquals("Could not remove owned EOS 40D output $uri", 1, resolver.delete(uri, null, null))
                } catch (error: Throwable) {
                    val first = failure
                    if (first == null) failure = error else if (first !== error) first.addSuppressed(error)
                }
            }
            failure?.let { throw it }
        }
    }

    private class OpenTrace(
        private val compose: ComposeTestRule,
        private val resolver: ContentResolver
    ) {
        private val active = AtomicReference<Attempt?>(null)
        private val mountedOriginalVerification = listOf(
            "40D named manifest load started",
            "40D named manifest loaded",
            "40D named work staged",
            "40D mounted original verification started"
        )

        private class Attempt(val phase: String, val startedAt: Long, val traceNamedPreparation: Boolean) {
            fun elapsedMs(): Long = SystemClock.elapsedRealtime() - startedAt
            val reachedPreparation = AtomicBoolean(false)
            val stages = ConcurrentLinkedQueue<String>()

            fun stageNames(): List<String> = stages.map { it.substringBeforeLast(" at ") }

            fun stageReceipt(): String =
                if (stages.isEmpty()) "" else " stages=[${stages.joinToString(limit = 12)}]."
        }

        fun recordPreparationStage(stage: String) {
            val attempt = active.get()?.takeIf { it.traceNamedPreparation } ?: return
            val entry = "$stage at ${attempt.elapsedMs()}ms"
            attempt.stages.add(entry)
            Log.i(TAG, "${attempt.phase} $entry")
        }

        fun beforePublication() {
            val attempt = active.get() ?: return
            attempt.reachedPreparation.set(true)
            Log.i(TAG, "${attempt.phase} prepared before native owner publication in ${attempt.elapsedMs()}ms")
        }

        fun refuseChangedNamedSource(
            editor: RegularDngEditor, source: Uri, saved: NativeRegularState, action: () -> Unit
        ) {
            val sourceBefore = sourceReceipt(source)
            val attempt = Attempt("changed named source", SystemClock.elapsedRealtime(), traceNamedPreparation = true)
            val dialog = hasAnyAncestor(isDialog())
            val title = compose.onNode(hasText("Could not open the work", substring = false) and dialog)
            val detail = compose.onNode(hasText("A source for this saved work is unavailable.", substring = false) and dialog)
            check(active.compareAndSet(null, attempt))
            try {
                action()
                compose.waitUntil(15_000) { title.isDisplayed() && detail.isDisplayed() }
                assertEquals(mountedOriginalVerification, attempt.stageNames())
                assertFalse("A changed original must not reach publication", attempt.reachedPreparation.get())
                assertEquals(saved, editor.awaitRegular { true })
                Log.i(TAG, "${attempt.phase} refused in ${attempt.elapsedMs()}ms. $sourceBefore${attempt.stageReceipt()}")
            } catch (timeout: ComposeTimeoutException) {
                val message = "${attempt.phase} timed out in ${attempt.elapsedMs()}ms. " +
                    "prepared=${attempt.reachedPreparation.get()}, $sourceBefore. ${mountedReceipt()}${attempt.stageReceipt()}"
                Log.i(TAG, message)
                timeout.addSuppressed(AssertionError(message))
                throw timeout
            } finally {
                active.compareAndSet(attempt, null)
            }
        }

        fun open(
            phase: String,
            editor: RegularDngEditor,
            source: Uri,
            saved: NativeRegularState? = null,
            action: () -> Unit,
            matches: (NativeRegularState) -> Boolean
        ): NativeRegularState {
            val sourceBefore = sourceReceipt(source)
            val traceNamedPreparation = saved?.let {
                it.precisionFormat == RegularPrecisionFormat.CANON_40D_CR2 &&
                    it.document.precisionLens.calibrationProfile != null
            } == true
            val attempted = Attempt(phase, SystemClock.elapsedRealtime(), traceNamedPreparation)
            check(active.compareAndSet(null, attempted))
            var invoked = false
            var observed: NativeRegularState? = null
            try {
                Log.i(TAG, "$phase before Open: ${sourceBefore}; saved=${saved?.ownerId}/${saved?.savedRef}")
                action()
                invoked = true
                val opened = editor.awaitRegular {
                    observed = it
                    matches(it)
                }
                if (traceNamedPreparation) {
                    assertEquals("Named 40D Open must verify the mounted original around both fresh previews",
                        mountedOriginalVerification + listOf(
                            "40D mounted original verified",
                            "Neutral preview started",
                            "Neutral preview ready",
                            "Edited preview started",
                            "Edited preview ready",
                            "40D mounted original recheck started",
                            "40D mounted original rechecked",
                            "40D named photo prepared"
                        ), attempted.stageNames())
                    assertTrue("Prepared 40D must reach the native owner publication boundary",
                        attempted.reachedPreparation.get())
                }
                Log.i(TAG, "$phase committed owner=${opened.ownerId}, ref=${opened.savedRef}, " +
                    "prepared=${attempted.reachedPreparation.get()}, elapsed=${attempted.elapsedMs()}ms" +
                    attempted.stageReceipt())
                return opened
            } catch (timeout: ComposeTimeoutException) {
                val owner = observed
                val message = "$phase Open timed out in ${attempted.elapsedMs()}ms. actionReturned=$invoked, " +
                    "prepared=${attempted.reachedPreparation.get()}, " +
                    "saved=${saved?.ownerId}/${saved?.savedRef}, observed=${owner?.ownerId}/${owner?.savedRef}, " +
                    "observedUriMatches=${owner?.uri == source}, " +
                    "observedDocumentMatches=${saved != null && owner?.document == saved.document}. " +
                    "${sourceReceipt(source)}. ${mountedReceipt()}${attempted.stageReceipt()}"
                Log.i(TAG, message)
                timeout.addSuppressed(AssertionError(message))
                throw timeout
            } finally {
                active.compareAndSet(attempted, null)
            }
        }

        private fun sourceReceipt(uri: Uri): String {
            val stat = runCatching {
                requireNotNull(resolver.openFileDescriptor(uri, "r")).use { it.statSize }.toString()
            }.getOrElse { "${it.javaClass.simpleName}: ${it.message}" }
            val read = runCatching {
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(64 * 1024)
                var bytes = 0L
                requireNotNull(resolver.openInputStream(uri)).use { input ->
                    while (true) {
                        val count = input.read(buffer)
                        if (count == -1) break
                        bytes += count
                        check(bytes <= CanonCr2Layout.EOS_40D.sourceLimit.toLong()) { "CR2 source exceeds its bound." }
                        digest.update(buffer, 0, count)
                    }
                }
                "bytes=$bytes sha256=${digest.digest().toHexString()}"
            }.getOrElse { "${it.javaClass.simpleName}: ${it.message}" }
            return "resolver stat=$stat, read=$read"
        }

        private fun mountedReceipt(): String = runCatching {
            val dialog = compose.onAllNodes(hasAnyAncestor(isDialog())).fetchSemanticsNodes()
                .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                .map { it.text }.distinct().take(8)
            val notices = listOf(
                "Opening photo…",
                "Open precision photos from the standalone Regular workspace.",
                "This Canon EOS 40D CR2 is unsupported or unreadable. Your current work is unchanged.",
                "There is not enough memory to open this photo.",
                "Could not open that project. Your photo is unchanged."
            ).filter { compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }
            "mounted dialog=$dialog, notices=$notices"
        }.getOrElse { "mounted diagnostic unavailable: ${it.javaClass.simpleName}: ${it.message}" }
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

    private fun waitForOutput(text: String, journal: PendingExportJournal) {
        try {
            compose.waitUntil(75_000) {
                compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
            }
        } catch (timeout: ComposeTimeoutException) {
            val pending = runCatching { journal.read(ExportWorkspace.PHOTO) }
                .fold({ "phase=${it?.phase}, owner=${it?.nativeOwnerId}" },
                    { "journal unavailable: ${it.javaClass.simpleName}: ${it.message}" })
            val notice = runCatching {
                listOf("Export destination cannot overwrite the original.", "Export failed:", "Exporting image…", "Saved ")
                    .flatMap { compose.onAllNodesWithText(it, substring = true).fetchSemanticsNodes() }
                    .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                    .map { it.text }.distinct().take(8)
            }.fold({ "notices=$it" }, { "notices unavailable: ${it.javaClass.simpleName}: ${it.message}" })
            val receipt = "Waiting for $text. $pending, $notice"
            Log.i(TAG, receipt)
            timeout.addSuppressed(AssertionError(receipt))
            throw timeout
        }
    }

    private companion object {
        const val WIDTH = 3888
        const val HEIGHT = 2592
        const val PROJECT = "Canon 40D native fixture"
        const val TAG = "GzCanon40DOpen"
    }
}
