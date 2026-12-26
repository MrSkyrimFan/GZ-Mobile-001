package com.greenezone.gzphotoeditor

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.IBinder
import android.os.SystemClock
import android.view.View
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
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
import com.greenezone.gzphotoeditor.editor.NamedProjectRef
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeWorkFailure
import com.greenezone.gzphotoeditor.editor.NativeWorkMode
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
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
        val developTools = hasTestTag(CANON_DEVELOP_TOOLS)
        val exposure = hasText("Exposure", substring = false) and hasAnyAncestor(developTools)
        val selectedExposure = compose.onNode(exposure and isSelected() and isEnabled())
        val exposureSlider = compose.onNode(hasContentDescription("Adjust Exposure", substring = false) and isEnabled())
        fun awaitMountedExposure(editor: RegularDngEditor) {
            awaitLensCheck("Mounted Exposure after Lens", lensDeadline()) {
                when {
                    !selectedExposure.isDisplayed() -> "Selected enabled Exposure visible expected=true observed=false"
                    !exposureSlider.isDisplayed() -> "Enabled Exposure slider visible expected=true observed=false"
                    else -> null
                }
            }
            editor.exposureValue("+0.50")
        }

        withOwnedOriginal(context, original) { fixture, source ->
            val activeGrid = fixture.lensCalibration("20d-active-grid", activeGridBytes)
            val storedGrid = fixture.lensCalibration("20d-stored-grid", storedGridBytes)
            val output = fixture.pngInDownloads("20d-calibrated-crop", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            fixture.withEditor(compose) { editor ->
                val host = captureLensHost()
                val opened = openLensThenRead(fixture, "Initial EOS 20D Open", host,
                    activate = { editor.openCanon20dCr2(source) }) { observed ->
                    lensSourceRefusal(observed, source, identity) ?: when {
                        observed.savedRef != null -> "Fresh unnamed Open has named reference expected=false observed=true"
                        observed.sourceId != observed.ownerId -> "Fresh source and owner match expected=true observed=false"
                        observed.sourceRevision != 0L -> "Fresh source revision expected=0 observed=" + observed.sourceRevision
                        else -> null
                    }
                }
                assertEquals(RegularPrecisionFormat.CANON_20D_CR2, opened.precisionFormat)
                assertTrue(opened.document.precisionLens.isManualNeutral)
                assertNull(opened.document.precisionLens.calibrationProfile)

                editor.setExposure(.5f, "+0.50")
                val exposed = awaitLensRegular(fixture, "Acknowledge EOS 20D Exposure") { observed ->
                    when {
                        observed.ownerId != opened.ownerId -> "Exposure owner matches opened owner expected=true observed=false"
                        observed.document.grade.exposure != .5f ->
                            "Exposure EV expected=0.5 observed=" + observed.document.grade.exposure
                        else -> null
                    }
                }
                assertEquals(opened.document, exposed.history.undo.last())

                val tools = compose.onNode(developTools)
                val lens = hasText("Lens calibration", substring = false) and hasAnyAncestor(developTools)
                awaitLensCheck("Mounted Develop tools", lensDeadline()) {
                    if (tools.isDisplayed()) null else "Develop tools visible expected=true observed=false"
                }
                tools.performScrollToNode(lens)
                val lensChip = compose.onNode(lens and isEnabled())
                awaitLensCheck("Mounted Lens calibration control", lensDeadline()) {
                    if (lensChip.isDisplayed()) null else "Enabled Lens calibration visible expected=true observed=false"
                }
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
                val refused = awaitLensRegular(fixture, "Read unchanged work after stored-grid refusal") { observed ->
                    if (observed.ownerId == opened.ownerId) null
                    else "Stored-grid refusal preserved owner expected=true observed=false"
                }
                assertEquals(exposed, refused)

                editor.chooseLensCalibration(activeGrid)
                editor.waitText("Apply lens calibration?")
                apply.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                editor.waitText("Calibration active · $WIDTH × $HEIGHT")
                val calibrated = awaitLensRegular(fixture, "Acknowledge active-grid calibration") { observed ->
                    when {
                        observed.ownerId != opened.ownerId -> "Calibration owner matches opened owner expected=true observed=false"
                        observed.document.precisionLens.calibrationProfile == null ->
                            "Calibration profile present expected=true observed=false"
                        else -> null
                    }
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
                val settled = awaitLensRegular(fixture, "Settle Exposure controls on calibrated work") { observed ->
                    when {
                        observed.ownerId != opened.ownerId -> "Settled owner matches opened owner expected=true observed=false"
                        observed.document != calibrated.document -> "Calibrated document unchanged expected=true observed=false"
                        observed.history != calibrated.history ->
                            "History matches expected=true observed=false. Undo/Redo counts expected=" +
                                calibrated.history.undo.size + "/" + calibrated.history.redo.size +
                                " observed=" + observed.history.undo.size + "/" + observed.history.redo.size
                        observed.viewport != null -> "Settled viewport override present expected=false observed=true"
                        else -> null
                    }
                }
                editor.saveProject(project, scrollToCommand = true)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
                assertEquals(project, named.project.name)
                assertEquals(source, named.content.image)
                assertEquals(settled.document, named.content.document)
                requireNotNull(named.content.linkedWork)
                val saved = awaitLensRegular(fixture, "Acknowledge named calibrated Save") { observed ->
                    when {
                        observed.ownerId != opened.ownerId -> "Saved owner matches opened owner expected=true observed=false"
                        observed.savedRef != named.project -> "Exact saved reference matches expected=true observed=false. " +
                            "Observed reference present=" + (observed.savedRef != null)
                        observed.clean != settled.document -> "Named clean document matches expected=true observed=false"
                        else -> null
                    }
                }
                assertEquals(settled.copy(savedRef = named.project, clean = settled.document), saved)

                val oldDock = compose.runOnIdle {
                    requireLensDock(inspectLensDock(host), "Named Open before chooser")
                }
                editor.openMountedPhotoOption("Open project…")
                editor.waitText(project)
                val dialog = hasAnyAncestor(isDialog())
                val row = hasText(project, substring = false) and dialog
                compose.onNode(row).performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                val open = compose.onNode(hasText("Open project", substring = false) and dialog and isEnabled())
                awaitLensCheck("Selected named project's Open control", lensDeadline()) {
                    if (open.isDisplayed()) null else "Enabled project Open visible expected=true observed=false"
                }
                compose.onNode(row and isSelected()).assertIsDisplayed()
                val chooser = requireNotNull(open.fetchSemanticsNode().root as? ViewRootForTest) {
                    "Selected project chooser has no Android semantics root"
                }
                val reopened = openLensThenRead(fixture, "Named calibrated EOS 20D Open", host,
                    priorDock = oldDock, chooser = chooser, activate = {
                        open.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    }) { observed ->
                    namedLensOwnerRefusal(observed, saved, named.project) ?: lensSourceRefusal(observed, source, identity)
                }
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
                val afterExport = awaitLensRegular(fixture, "Read exact reopened owner after calibrated export") { observed ->
                    if (observed.ownerId == reopened.ownerId) null
                    else "Export preserved reopened owner expected=true observed=false"
                }
                assertEquals(reopened, afterExport)
                assertArrayEquals(original, fixture.read(source))
                assertArrayEquals(activeGridBytes, fixture.read(activeGrid))
                assertArrayEquals(storedGridBytes, fixture.read(storedGrid))
            }
        }
    }

    private data class LensRegularRead(val state: NativeRegularState?, val refusal: String? = null)

    private fun lensDeadline() = SystemClock.elapsedRealtime() + 15_000L

    private fun awaitLensCheck(label: String, deadline: Long, checkSample: () -> String?) {
        var first: String? = null
        var latest: String? = null
        fun retain(refusal: String) {
            if (first == null) first = refusal
            latest = refusal
        }
        fun description() = label + ". First refusal=" + (first ?: "No sample before the deadline") +
            ". Latest refusal=" + (latest ?: "No sample before the deadline")
        val remaining = deadline - SystemClock.elapsedRealtime()
        if (remaining <= 0L) throw AssertionError(description())
        try {
            compose.waitUntil(label, remaining) {
                if (SystemClock.elapsedRealtime() >= deadline) return@waitUntil false
                val result = checkSample()
                val refusal = result ?: if (SystemClock.elapsedRealtime() >= deadline) {
                    "Sample matched after the original deadline"
                } else null
                if (refusal != null) retain(refusal)
                refusal == null
            }
        } catch (timeout: ComposeTimeoutException) {
            timeout.addSuppressed(AssertionError(description()))
            throw timeout
        } catch (failure: AssertionError) {
            retain(failure.message ?: "Current sample failed an assertion")
            throw AssertionError(description(), failure)
        }
    }

    private fun readLensRegular(fixture: RegularDngWorkspace, deadline: Long): LensRegularRead {
        val remaining = deadline - SystemClock.elapsedRealtime()
        if (remaining <= 0L) return LensRegularRead(null, "No durable read started before the original deadline")
        val observed = runBlocking {
            withTimeoutOrNull(remaining) {
                val catalog = when (val result = fixture.store.recover()) {
                    is NativeWorkResult.Ok -> result.value
                    is NativeWorkResult.Failed ->
                        throw AssertionError("Native catalog expected readable, observed=" + result.reason)
                }
                val active = catalog.active ?: return@withTimeoutOrNull LensRegularRead(null,
                    "Active native catalog entry expected present, observed absent")
                if (active.mode != NativeWorkMode.REGULAR) {
                    return@withTimeoutOrNull LensRegularRead(null, "Active route expected=REGULAR observed=" + active.mode)
                }
                val loaded = when (val result = fixture.store.load(active.ref)) {
                    is NativeWorkResult.Ok -> result.value
                    is NativeWorkResult.Failed -> {
                        if (result.reason != NativeWorkFailure.STALE) {
                            throw AssertionError("Exact active Regular record expected readable, observed=" + result.reason)
                        }
                        return@withTimeoutOrNull LensRegularRead(null,
                            "Exact active version expected readable, observed=STALE at revision=" + active.ref.revision)
                    }
                }
                if (loaded.ref != active.ref || loaded.state.id != active.ref.id) {
                    return@withTimeoutOrNull LensRegularRead(null, "Loaded active record identity matches expected=true observed=false")
                }
                if (loaded.state.mode != NativeWorkMode.REGULAR) {
                    return@withTimeoutOrNull LensRegularRead(null,
                        "Loaded native mode expected=REGULAR observed=" + loaded.state.mode)
                }
                val regular = loaded.state.regular ?: return@withTimeoutOrNull LensRegularRead(null,
                    "Active Regular payload expected present, observed absent")
                LensRegularRead(regular)
            }
        }
        if (observed == null || SystemClock.elapsedRealtime() >= deadline) {
            return LensRegularRead(null, observed?.refusal?.let { it + ". Durable sample returned after the deadline" }
                ?: "Exact durable read did not complete in the original budget")
        }
        return observed
    }

    private fun awaitLensRegular(
        fixture: RegularDngWorkspace, label: String, refusal: (NativeRegularState) -> String?
    ): NativeRegularState {
        val deadline = lensDeadline()
        var accepted: NativeRegularState? = null
        awaitLensCheck(label, deadline) {
            val sample = readLensRegular(fixture, deadline)
            val current = sample.state
            if (current == null) checkNotNull(sample.refusal)
            else refusal(current).also { if (it == null) accepted = current }
        }
        return checkNotNull(accepted)
    }

    private data class LensHost(
        val activity: MainActivity, val decor: View, val root: ViewRootForTest, val windowToken: IBinder
    )

    private data class LensDockRead(
        val id: Int? = null, val refusal: String? = null, val observation: String? = null
    )

    private data class LensExposureRead(
        val labels: Int, val actions: Int? = null, val enabled: Boolean? = null, val refusal: String? = null
    )

    private fun lensActivity(view: View): MainActivity? =
        generateSequence(view.context) { context ->
            (context as? ContextWrapper)?.baseContext?.takeUnless { it === context }
        }.filterIsInstance<MainActivity>().firstOrNull()

    private fun captureLensHost(): LensHost {
        val options = compose.onNodeWithTag("workspace-options", useUnmergedTree = true).fetchSemanticsNode()
        val root = requireNotNull(options.root as? ViewRootForTest) { "Regular Options has no Android semantics root" }
        return compose.runOnIdle {
            val view = root.view
            val activity = requireNotNull(lensActivity(view)) { "Regular root has no MainActivity" }
            val host = LensHost(activity, activity.window.decorView, root, requireNotNull(view.windowToken))
            lensHostRefusal(host)?.let { throw AssertionError(it) }
            host
        }
    }

    private fun lensHostRefusal(host: LensHost): String? {
        val view = host.root.view
        return when {
            lensActivity(view) !== host.activity || host.activity.isDestroyed ->
                "Mounted MainActivity matches expected=true observed=false"
            !view.isAttachedToWindow || !host.decor.isAttachedToWindow ->
                "Original Regular window attached expected=true observed=false"
            host.activity.window.decorView !== host.decor || view.rootView !== host.decor ||
                view.windowToken != host.windowToken -> "Original Regular window matches expected=true observed=false"
            !view.isShown -> "Original Regular root shown expected=true observed=false"
            else -> null
        }
    }

    private fun lensNodes(host: LensHost) =
        host.root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false, skipDeactivatedNodes = true)

    private fun lensNodeRefusal(host: LensHost, node: SemanticsNode, label: String): String? {
        if (node.root !== host.root) return "$label belongs to the captured Android root expected=true observed=false"
        if (!node.layoutInfo.isAttached) return "$label attached expected=true observed=false"
        if (!node.layoutInfo.isPlaced) return "$label placed expected=true observed=false"
        val bounds = node.boundsInWindow
        if (bounds.width <= 0f || bounds.height <= 0f) {
            return "$label visible area expected positive. Width=" + bounds.width + " height=" + bounds.height
        }
        return null
    }

    private fun inspectLensExposure(host: LensHost, dock: SemanticsNode, nodes: List<SemanticsNode>): LensExposureRead {
        val exposure = hasText("Exposure", substring = false)
        val labels = nodes.filter { node ->
            exposure.matches(node) && generateSequence(node.parent) { it.parent }.any { it.id == dock.id }
        }
        val label = labels.singleOrNull() ?: return LensExposureRead(labels.size,
            refusal = "Exposure label count inside current dock expected=1 observed=" + labels.size)
        lensNodeRefusal(host, label, "Exposure label")?.let { return LensExposureRead(labels.size, refusal = it) }
        val owners = generateSequence(label) { it.parent }.takeWhile { it.id != dock.id }
            .filter { SemanticsActions.OnClick in it.config }.toList()
        val action = owners.singleOrNull() ?: return LensExposureRead(labels.size, owners.size,
            refusal = "Exposure action owner count inside current dock expected=1 observed=" + owners.size)
        lensNodeRefusal(host, action, "Exposure action")?.let {
            return LensExposureRead(labels.size, owners.size, refusal = it)
        }
        val enabled = isEnabled().matches(action)
        return LensExposureRead(labels.size, owners.size, enabled,
            if (enabled) null else "Exposure action enabled expected=true observed=false")
    }

    // Observe the valid mounted host once on Main, even while its chooser owns focus.
    private fun inspectLensDock(host: LensHost, chooser: ViewRootForTest? = null, priorDock: Int? = null): LensDockRead {
        lensHostRefusal(host)?.let { return LensDockRead(refusal = it) }
        val chooserAttached = chooser?.view?.isAttachedToWindow == true
        val focused = host.root.view.hasWindowFocus()
        val nodes = lensNodes(host)
        val canvases = nodes.filter(hasContentDescription(CANON_EDITOR_CANVAS, substring = false)::matches)
        val canvas = canvases.singleOrNull()
        val canvasRefusal = canvas?.let { lensNodeRefusal(host, it, "Installed canvas") }
        val docks = nodes.filter(hasTestTag(CANON_DEVELOP_TOOLS)::matches)
        val dock = docks.singleOrNull()
        val dockRefusal = dock?.let { lensNodeRefusal(host, it, "Develop dock") }
        val exposure = if (dock != null && dockRefusal == null) inspectLensExposure(host, dock, nodes) else null
        val first = when {
            chooserAttached -> "Original project chooser attached expected=false observed=true"
            !focused -> "Original Regular window focused expected=true observed=false"
            canvas == null -> "Installed canvas count expected=1 observed=" + canvases.size
            canvasRefusal != null -> canvasRefusal
            dock == null -> "Develop dock count expected=1 observed=" + docks.size
            dockRefusal != null -> dockRefusal
            else -> exposure?.refusal
        }
        val observation = "Same sample: chooserAttached=$chooserAttached focused=$focused " +
            "canvasCount=" + canvases.size + " canvasId=" + canvas?.id +
            " dockCount=" + docks.size + " dockId=" + dock?.id + " priorDockId=" + priorDock +
            " canvasRefusal=" + canvasRefusal + " dockRefusal=" + dockRefusal +
            " exposureLabels=" + exposure?.labels + " exposureActions=" + exposure?.actions +
            " exposureEnabled=" + exposure?.enabled + " exposureRefusal=" + exposure?.refusal
        return if (first == null) LensDockRead(id = checkNotNull(dock).id, observation = observation)
            else LensDockRead(refusal = "$first. $observation")
    }

    private fun requireLensDock(sample: LensDockRead, label: String): Int =
        sample.id ?: throw AssertionError(label + ". " + sample.refusal)

    private fun namedLensOwnerRefusal(
        observed: NativeRegularState, saved: NativeRegularState, expectedRef: NamedProjectRef
    ): String? = when {
        observed.ownerId == saved.ownerId -> "Reopened owner differs from saved live owner expected=true observed=false"
        observed.savedRef != expectedRef -> "Exact reopened reference matches expected=true observed=false. " +
            "Observed reference present=" + (observed.savedRef != null)
        else -> null
    }

    private fun openLensThenRead(
        fixture: RegularDngWorkspace, label: String, host: LensHost, priorDock: Int? = null,
        chooser: ViewRootForTest? = null, activate: () -> Unit,
        refusal: (NativeRegularState) -> String?
    ): NativeRegularState {
        compose.runOnIdle {
            lensHostRefusal(host)?.let { throw AssertionError(label + " before input. " + it) }
            if (priorDock == null) {
                val nodes = lensNodes(host)
                val canvases = nodes.count(hasContentDescription(CANON_EDITOR_CANVAS, substring = false)::matches)
                val docks = nodes.count(hasTestTag(CANON_DEVELOP_TOOLS)::matches)
                assertEquals("Initial photo canvas count", 0, canvases)
                assertEquals("Initial Develop dock count", 0, docks)
            } else {
                val view = requireNotNull(chooser).view
                assertTrue("Named project chooser is attached to the original MainActivity",
                    view.isAttachedToWindow && lensActivity(view) === host.activity && view.rootView !== host.decor)
            }
        }
        activate()
        val deadline = lensDeadline()
        var mountedDock: Int? = null
        awaitLensCheck(label + " mounted Develop dock", deadline) {
            val sample = compose.runOnIdle { inspectLensDock(host, chooser, priorDock) }
            when {
                sample.id == null -> checkNotNull(sample.refusal)
                sample.id == priorDock -> "Develop dock differs from pre-chooser dock expected=true observed=false. " +
                    sample.observation
                else -> { mountedDock = sample.id; null }
            }
        }
        // The keyed dock is installed after acknowledgement. Confirm the exact owner once.
        val sample = readLensRegular(fixture, deadline)
        val state = sample.state ?: throw AssertionError(label + " after the Develop dock mounted. " + sample.refusal)
        refusal(state)?.let { throw AssertionError(label + " after the Develop dock mounted. " + it) }
        if (SystemClock.elapsedRealtime() >= deadline) throw AssertionError(label + ": dock recheck budget expired")
        val rechecked = compose.runOnIdle { inspectLensDock(host, chooser, priorDock) }
        assertEquals(label + " same mounted dock after durable owner check. " + rechecked.refusal,
            checkNotNull(mountedDock), requireLensDock(rechecked, label + " dock recheck"))
        if (SystemClock.elapsedRealtime() >= deadline) throw AssertionError(label + ": dock recheck exceeded the original deadline")
        return state
    }

    private fun lensSourceRefusal(
        observed: NativeRegularState, source: Uri, expected: RegularPrecisionSource.Identity
    ): String? {
        if (observed.uri != source) return "Registered URI matches expected=true observed=false"
        if (observed.precisionFormat != RegularPrecisionFormat.CANON_20D_CR2) {
            return "Precision format expected=CANON_20D_CR2 observed=" + observed.precisionFormat
        }
        val actual = observed.precision ?: return "Verified precision identity expected present, observed absent"
        return when {
            actual.sha256 != expected.sha256 -> "Registered source digest matches expected=true observed=false"
            actual.byteLength != expected.byteLength ->
                "Original byte length expected=" + expected.byteLength + " observed=" + actual.byteLength
            actual.width != expected.width || actual.height != expected.height ->
                "Active grid expected=" + expected.width + "x" + expected.height +
                    " observed=" + actual.width + "x" + actual.height
            actual != expected -> "Complete precision identity matches expected=true observed=false"
            else -> null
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
        const val CANON_EDITOR_CANVAS = "Photo editing canvas. Tap to hide or show tools."
        const val CANON_DEVELOP_TOOLS = "regular-develop-tools"
    }
}
