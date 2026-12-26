package com.greenezone.gzphotoeditor

import android.net.Uri
import android.os.IBinder
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.tryPerformAccessibilityChecks
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportPixelSize
import com.greenezone.gzphotoeditor.editor.ExportPlacement
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeWorkFailure
import com.greenezone.gzphotoeditor.editor.NativeWorkMode
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.NativeWorkState
import com.greenezone.gzphotoeditor.editor.OpenCvLensProfile
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularLensProfile
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.editor.RegularRawCameraCapability
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidCanon500dTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun canon500dDevelopsAndReopensWithVerifiedSizedNativeOutputs() =
        verifyCamera("canon_500d_raw_pixls_911.cr2", 19_156_997,
            RegularRawCameraCapability.CANON_EOS_500D_LOSSLESS_14.sampleSha256,
            "canon500d_anchors.json", verifyWrongCamera = true)

    @Test fun rebelT1iDevelopsAndReopensWithVerifiedSizedNativeOutputs() =
        verifyCamera("canon_t1i_pixls_1222.cr2", 23_440_801,
            "19690738ec7f3d0a80dbc50c6a5ee49eae38978cd42cb8f410551b0a3ae134a3",
            "canon_t1i_anchors.json")

    @Test fun kissX3DevelopsAndReopensWithVerifiedSizedNativeOutputs() =
        verifyCamera("canon_kiss_pixls_1258.cr2", 22_438_430,
            "bf089ee834e39316d803488b404ca39846e4ba65a6d65603ffc57052cfdebd3e",
            "canon_kiss_anchors.json")

    private fun verifyCamera(
        rawAsset: String, rawBytes: Int, expectedSha: String, anchorAsset: String,
        verifyWrongCamera: Boolean = false
    ) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val assets = instrumentation.context.assets
        val wrongCamera = "raw_samples/canon_350d_raw_pixls_758.cr2".takeIf { verifyWrongCamera }
        val identity = RegularPrecisionSource.Identity(expectedSha, rawBytes.toLong(), 4752, 3168)
        val size = ExportPixelSize(528, 352)
        assertTrue(PrecisionPng16.supportsStandardDimensions(size.width, size.height))
        val points = readCanonCr2Anchors(assets, "raw_samples/$anchorAsset")
        val witness = CanonCr2Rgb16Witness(size.width, size.height)
        val project = "EOS 500D fixture"
        val sentinel = byteArrayOf(16, 52, 73, 96)

        fun touchTag(tag: String) {
            compose.onNodeWithTag(tag).assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
        }

        RegularDngWorkspace(context).use { fixture ->
            val source = assets.open("raw_samples/$rawAsset").use { fixture.cr2("canon-500d", it) }
            val rejected = wrongCamera?.let { name ->
                assets.open(name).use { fixture.cr2("canon-other-model", it) }
            }
            fun verifyOriginal() {
                val observed = requireNotNull(context.contentResolver.openInputStream(source)).use(::fingerprint)
                assertEquals(rawBytes.toLong() to expectedSha, observed)
            }
            verifyOriginal()
            val png = fixture.png("canon-500d-rgb16", sentinel)
            val tiff = fixture.tiff("canon-500d-p3", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            lateinit var saved: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openCanon500dCr2(source)
                val opened = editor.awaitRegular { it.uri == source && it.precision == identity }
                assertEquals(RegularPrecisionFormat.CANON_500D_CR2, opened.precisionFormat)
                if (rejected != null) {
                    editor.openCanon500dCr2(rejected)
                    editor.waitText("This Canon 500D family CR2 is unsupported or unreadable. Your current work is unchanged.")
                    assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })
                }
                editor.setExposure(.5f, "+0.50")
                val edited = editor.awaitRegular { it.ownerId == opened.ownerId && it.document.grade.exposure == .5f }
                assertEquals(opened.document, edited.history.undo.last())
                editor.saveProject(project, scrollToCommand = true)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
                assertEquals(edited.document, named.content.document)
                saved = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == named.project &&
                    it.document == edited.document && it.clean == edited.document }
            }

            fixture.withEditor(compose) { editor ->
                val recovered = editor.awaitRegular { it.ownerId == saved.ownerId && it.savedRef == saved.savedRef }
                assertEquals(saved, recovered)
                editor.openProject(project, restoredPhoto = true)
                val reopened = editor.awaitRegular { it.ownerId != recovered.ownerId &&
                    it.uri == source && it.savedRef == saved.savedRef && it.document == saved.document }
                assertEquals(RegularPrecisionFormat.CANON_500D_CR2, reopened.precisionFormat)
                assertEquals(identity, reopened.precision)

                fun deliver(format: ImageExportFormat, destination: Uri) {
                    val wide = format == ImageExportFormat.TIFF
                    val outputSpace = PrecisionTiff16.ColorSpace.DISPLAY_P3.takeIf { wide }
                    editor.openMountedPhotoOption("Export resized 16-bit…")
                    if (wide) {
                        touchTag("regular-native-size-format-TIFF")
                        compose.onNodeWithText("Display P3", substring = false).assertIsEnabled()
                            .performTouchInput { click(center) }
                    }
                    touchTag("regular-batch-size-${format.name}")
                    touchTag("regular-native-size-custom")
                    compose.onNodeWithTag("regular-native-custom-width").performScrollTo()
                        .performTextReplacement(size.width.toString())
                    compose.onNodeWithTag("regular-native-custom-height").performScrollTo()
                        .performTextReplacement(size.height.toString())
                    val sizeLabel = "Output: ${size.width} × ${size.height} pixels"
                    editor.waitText(sizeLabel)
                    compose.onNodeWithText(sizeLabel).performScrollTo().assertIsDisplayed()
                    compose.onNodeWithTag("regular-batch-background-${format.name}").performScrollTo()
                    touchTag("regular-batch-background-${format.name}")
                    touchTag("regular-batch-background-${format.name}-BLACK")
                    if (wide) editor.expectTiffDestination()
                    touchTag("regular-native-size-export")
                    editor.deliverPngExport(destination) {
                        val record = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                        val request = requireNotNull(PhotoExportRequest.decode(record))
                        assertEquals(record.recipe, request.encode())
                        assertEquals(reopened.ownerId, record.nativeOwnerId)
                        assertEquals(identity, request.precision)
                        assertEquals(RegularPrecisionFormat.CANON_500D_CR2, request.precisionFormat)
                        assertEquals(reopened.document, request.edits)
                        assertEquals(format, request.settings.format)
                        assertEquals(size, request.settings.customSize)
                        assertEquals(ExportBackground.BLACK, request.settings.background)
                        assertEquals(outputSpace, request.tiffColorSpace)
                        assertTrue(request.sizedPrecision)
                        assertArrayEquals(sentinel, fixture.read(destination))
                    }
                    compose.waitUntil(60_000) {
                        compose.onAllNodesWithText("Saved 528 × 352 · 16-bit ${format.name}", substring = true)
                            .fetchSemanticsNodes().isNotEmpty()
                    }
                    assertNull(journal.read(ExportWorkspace.PHOTO))
                }

                deliver(ImageExportFormat.PNG, png)
                witness.assertPng(context.contentResolver, png, fixture.storage.cacheDir, points)
                deliver(ImageExportFormat.TIFF, tiff)
                witness.assertTiff(context.contentResolver, tiff, points)
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
            }
            verifyOriginal()
            if (rejected != null) {
                val expectedWrong = assets.open(requireNotNull(wrongCamera)).use(::fingerprint)
                val actualWrong = requireNotNull(context.contentResolver.openInputStream(rejected)).use(::fingerprint)
                assertEquals(expectedWrong, actualWrong)
            }
        }
    }


    @Test fun canon500dLensCalibrationUsesActiveCropThroughNamedReopen() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val originalAsset = "raw_samples/canon_500d_raw_pixls_911.cr2"
        val rawBytes = 19_156_997L
        val rawSha = "0b57eb8b0dece6f63d4ea61660279488121c9a0aa250113852fa84c051c6da3e"
        val identity = RegularPrecisionSource.Identity(rawSha, rawBytes, 4752, 3168)
        val activeBytes = canon500dLensJson(4752, 3168)
        val storedBytes = canon500dLensJson(4832, 3204)
        val activeProfile = OpenCvLensProfile.read(activeBytes.inputStream(), 4752, 3168)
        assertEquals(4832, OpenCvLensProfile.read(storedBytes.inputStream(), 4832, 3204).width)
        val wrongGrid = runCatching { OpenCvLensProfile.read(storedBytes.inputStream(), 4752, 3168) }
        assertEquals("The calibration dimensions must match the original photo.",
            wrongGrid.exceptionOrNull()?.message)

        val size = ExportPixelSize(528, 352)
        val points = listOf(
            CanonCr2Rgb16Point(171, 113, intArrayOf(32982, 32097, 35315), intArrayOf(32827, 32127, 35056)),
            CanonCr2Rgb16Point(348, 202, intArrayOf(17234, 19794, 18938), intArrayOf(17721, 19716, 18974))
        )
        val witness = CanonCr2Rgb16Witness(size.width, size.height)
        val project = "EOS 500D calibrated crop"
        val sentinel = byteArrayOf(16, 52, 73, 96)

        val fixture = RegularDngWorkspace(context)
        var hostStarted = false
        var firstFailure: Throwable? = null
        try {
            val source = instrumentation.context.assets.open(originalAsset).use { fixture.cr2("500d-lens-original", it) }
            val stored = fixture.lensCalibration("500d-stored-grid", storedBytes)
            val active = fixture.lensCalibration("500d-active-grid", activeBytes)
            val png = fixture.png("500d-calibrated-srgb", sentinel)
            val tiff = fixture.tiff("500d-calibrated-p3", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            val receipt = Canon500dExportReceipt(journal)
            fixture.onNativeExportStage = receipt::stage

            fun verifyInputs() {
                val sourceFingerprint = requireNotNull(context.contentResolver.openInputStream(source)).use(::fingerprint)
                assertEquals(rawBytes to rawSha, sourceFingerprint)
                assertArrayEquals(activeBytes, fixture.read(active))
                assertArrayEquals(storedBytes, fixture.read(stored))
            }
            fun exactSource(state: NativeRegularState): String? = when {
                state.uri != source -> "original URI changed"
                state.precisionFormat != RegularPrecisionFormat.CANON_500D_CR2 -> "500D format missing"
                state.precision != identity -> "original fingerprint or active dimensions changed"
                else -> null
            }
            fun exactLens(state: NativeRegularState): String? =
                exactSource(state) ?: "active calibration wire changed".takeUnless {
                    state.document.precisionLens.calibrationProfile == activeProfile
                }

            verifyInputs()
            lateinit var saved: NativeRegularState
            lateinit var firstMount: Canon500dMount
            hostStarted = true
            fixture.withEditor(compose) { editor ->
                val initial = canon500dRoot(requireFocus = false)
                val initialRoot = checkNotNull(initial.value) { initial.refusal.orEmpty() }
                assertNull(readCanon500dWork(fixture)?.regular)
                editor.openCanon500dCr2(source)
                val opened = awaitMountedCanon500d(fixture, "initial Open", root = initialRoot) { state ->
                    exactSource(state) ?: "initial Open already has named or calibrated work".takeIf {
                        state.savedRef != null || state.document.precisionLens.calibrationProfile != null
                    }
                }
                firstMount = opened.mount
                editor.setExposure(.5f, "+0.50")
                val exposed = awaitMountedCanon500d(fixture, "Exposure applied", sameMount = firstMount) { state ->
                    exactSource(state) ?: when {
                        state.ownerId != opened.state.ownerId -> "Exposure owner changed"
                        state.document.grade.exposure != .5f -> "Exposure revision has not applied"
                        else -> null
                    }
                }.state
                assertEquals(opened.state.document, exposed.history.undo.last())

                val tools = hasTestTag("regular-develop-tools")
                val lens = hasText("Lens calibration", substring = false) and hasAnyAncestor(tools)
                compose.onNode(tools).performScrollToNode(lens)
                compose.onNode(lens).assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                awaitCanon500dText("active-grid guidance", firstMount,
                    "Pinhole OpenCV JSON must match the developed 4752 × 3168 pixel grid.")

                val dialog = hasAnyAncestor(isDialog())
                val apply = hasText("Apply calibration", substring = false) and dialog
                editor.chooseLensCalibration(stored)
                val gridRefusal = "Could not open calibration. Use a supported pinhole OpenCV JSON calibration " +
                    "for the developed 4752 × 3168 pixel grid."
                awaitCanon500dCondition("stored-grid refusal", 15_000) {
                    check(compose.onAllNodes(apply).fetchSemanticsNodes().isEmpty()) {
                        "Stored-grid delivery exposed an Apply action"
                    }
                    val matches = compose.onAllNodesWithText(gridRefusal, substring = false).fetchSemanticsNodes()
                        .filter { it.root === firstMount.root }
                    when {
                        matches.size > 1 -> error("Stored-grid refusal is ambiguous")
                        matches.isEmpty() || !compose.onNodeWithText(gridRefusal, substring = false).isDisplayed() ->
                            "exact stored-grid refusal is not displayed"
                        else -> {
                            val state = readCanon500dWork(fixture)?.takeIf { it.mode == NativeWorkMode.REGULAR }?.regular
                            val read = readCanon500dMount(firstMount.root, requireExposure = false)
                            val mount = read.value
                            if (mount == null) read.refusal
                            else if (!firstMount.sameAs(mount)) "grid refusal is from a different Develop owner"
                            else if (state == null) "working Regular state missing after grid refusal" else {
                                assertEquals(exposed.copy(viewport = state.viewport), state)
                                null
                            }
                        }
                    }
                }

                editor.chooseLensCalibration(active)
                val confirmation = "Use this 4752 × 3168 profile if it belongs to the camera and lens used for " +
                    "this photo. Manual lens settings stay saved while the calibration is active."
                tapCanon500dDialog(firstMount, Canon500dBudget("active-grid Apply", 15_000),
                    "Apply lens calibration?", "Apply calibration", detail = confirmation)

                val calibrated = awaitMountedCanon500d(fixture, "applied calibration", sameMount = firstMount,
                    requireExposure = false) { state ->
                    exactLens(state) ?: "calibration owner changed".takeIf { state.ownerId != exposed.ownerId }
                }.state
                compose.onNodeWithTag("regular-lens-calibration-active").assertIsDisplayed()
                assertEquals(exposed.document.copy(precisionLens =
                    exposed.document.precisionLens.copy(calibrationProfile = activeProfile)), calibrated.document)
                assertEquals(exposed.history.undo + exposed.document, calibrated.history.undo)
                assertTrue(calibrated.history.redo.isEmpty())
                assertEquals(exposed.entry, calibrated.entry)
                assertEquals(exposed.reset, calibrated.reset)

                editor.openMountedPhotoOption("Save project")
                val saveBudget = Canon500dBudget("named Save dialog", 15_000)
                val saveTitle = "Save editable project"
                var capturedSave: Canon500dDialog? = null
                var capturedField: SemanticsNode? = null
                awaitCanon500dCondition(saveBudget) {
                    val registered = compose.onAllNodes(isDialog()).fetchSemanticsNodes(atLeastOneRootRequired = false)
                    compose.runOnUiThread {
                        val read = readCanon500dDialogOnMain(firstMount, registered, saveTitle)
                        val dialog = read.value ?: return@runOnUiThread read.refusal
                        val fields = canon500dDialogChildren(canon500dDialogNodes(dialog.root), dialog.node)
                            .filter(hasSetTextAction()::matches)
                        val field = fields.singleOrNull()
                            ?: return@runOnUiThread "Name field count=" + fields.size + " expected=1"
                        val placement = canon500dPlacement(dialog.root, field)
                        if (placement != null) return@runOnUiThread "Name field: $placement"
                        if (!isEnabled().matches(field)) return@runOnUiThread "Name field enabled=false"
                        capturedSave = dialog
                        capturedField = field
                        null
                    }
                }
                val field = requireNotNull(capturedField)
                saveBudget.remaining("before the original Name input")
                compose.onNode(SemanticsMatcher("captured Save Name field") { sameCanon500dNode(it, field) })
                    .assertIsDisplayed().assertIsEnabled().performTextInput(project)
                tapCanon500dDialog(firstMount, saveBudget, saveTitle, "Save",
                    pinned = requireNotNull(capturedSave), waitForAction = false)
                saved = awaitMountedCanon500d(fixture, "named Save", sameMount = firstMount,
                    requireExposure = false) { state ->
                    val named = ProjectStore.loadNamed(fixture.storage, project)
                    exactLens(state) ?: when {
                        state.ownerId != calibrated.ownerId -> "Save changed the owner"
                        named == null -> "exact named record is absent"
                        named.content.image != source -> "named original URI differs from the opened original"
                        named.content.document != calibrated.document || named.content.linkedWork == null ->
                            "named record has no exact calibrated native carrier"
                        state.savedRef != named.project -> "exact named reference not acknowledged"
                        state.document != calibrated.document || state.clean != calibrated.document ->
                            "calibrated revision has not settled as clean"
                        state.history != calibrated.history -> "Save changed ordered history"
                        else -> null
                    }
                }.state
            }

            fixture.withEditor(compose) { editor ->
                val recovered = awaitMountedCanon500d(fixture, "recreated 500D surface", priorActivity = firstMount) { state ->
                    exactLens(state) ?: if (state == saved) null else "recreated work is not the exact saved revision"
                }
                editor.openMountedPhotoOption("Open project…")
                val shelfTitle = "My editable projects"
                val row = tapCanon500dDialog(recovered.mount, Canon500dBudget("named project row", 15_000),
                    shelfTitle, project, reveal = true)
                tapCanon500dDialog(recovered.mount, Canon500dBudget("selected named Open action", 15_000),
                    shelfTitle, "Open project", pinned = row.dialog, selected = row.action)

                val reopened = awaitMountedCanon500d(fixture, "explicit named Open",
                    replacedMount = recovered.mount) { state ->
                    exactLens(state) ?: when {
                        state.ownerId == recovered.state.ownerId -> "durable owner did not change"
                        state != saved.copy(ownerId = state.ownerId) -> "exact saved revision or history changed"
                        else -> null
                    }
                }

                exportCalibratedCanon500d(editor, fixture, journal, receipt, reopened, source, identity, activeProfile,
                    ImageExportFormat.PNG, size, png, sentinel)
                witness.assertPng(context.contentResolver, png, fixture.storage.cacheDir, points)
                exportCalibratedCanon500d(editor, fixture, journal, receipt, reopened, source, identity, activeProfile,
                    ImageExportFormat.TIFF, size, tiff, sentinel)
                witness.assertTiff(context.contentResolver, tiff, points)
                assertEquals(reopened.state, readCanon500dWork(fixture)?.regular)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
                assertEquals(saved.savedRef, named.project)
                assertEquals(source, named.content.image)
                assertEquals(saved.document, named.content.document)
                assertNull(journal.read(ExportWorkspace.PHOTO))
            }
            verifyInputs()
            check(receipt.hasRetiredBoth()) { "Two exact export receipts have not retired" }
            check(unresolvedCanon500dJournal(fixture) == null) { "Owned PHOTO journal is unresolved after Activity close" }
        } catch (failure: Throwable) {
            firstFailure = failure
            throw failure
        } finally {
            // This check-only method runs in a fresh guest. An Activity can leave a checkpoint writer
            // live after its public observation, so preserve these inputs for guest disposal after host entry.
            if (!hostStarted) finishCanon500d(firstFailure) { fixture.close() }
            else firstFailure?.addSuppressed(AssertionError("Retained the owned 500D fixture for guest disposal"))
        }
    }

    private data class Canon500dMount(val root: ViewRootForTest, val window: IBinder, val dock: SemanticsNode) {
        fun sameAs(other: Canon500dMount): Boolean =
            root === other.root && window === other.window && dock.id == other.dock.id &&
                dock.layoutInfo === other.dock.layoutInfo
    }

    private data class MountedCanon500d(val mount: Canon500dMount, val state: NativeRegularState)


    private data class Canon500dRead<T>(val value: T?, val refusal: String?)
    private fun <T> canon500dReady(value: T) = Canon500dRead(value, null)
    private fun <T> canon500dRefused(reason: String) = Canon500dRead<T>(null, reason)

    private companion object {
        fun sameCanon500dNode(first: SemanticsNode, second: SemanticsNode): Boolean =
            first.root === second.root && first.id == second.id && first.layoutInfo === second.layoutInfo
    }

    private fun canon500dPlacement(root: ViewRootForTest, node: SemanticsNode): String? {
        if (node.root !== root) return "root differs"
        val info = node.layoutInfo
        if (!info.isAttached) return "node attached=false"
        if (!info.isPlaced) return "node placed=false"
        val bounds = node.boundsInRoot
        if (!bounds.left.isFinite() || !bounds.top.isFinite() || !bounds.right.isFinite() || !bounds.bottom.isFinite()) {
            return "node bounds are nonfinite"
        }
        if (bounds.isEmpty) return "node bounds empty=true"
        return null
    }

    private fun canon500dRoot(requireFocus: Boolean = true): Canon500dRead<ViewRootForTest> {
        val options = compose.onAllNodesWithTag("workspace-options", useUnmergedTree = true)
            .fetchSemanticsNodes(atLeastOneRootRequired = false)
        return compose.runOnUiThread {
            if (options.size != 1) return@runOnUiThread canon500dRefused("workspace Options count=" + options.size)
            val root = options.single().root as? ViewRootForTest
                ?: return@runOnUiThread canon500dRefused("workspace Options has no Android root")
            val view = root.view
            when {
                !view.isAttachedToWindow -> canon500dRefused("workspace root attached=false")
                view.windowToken == null -> canon500dRefused("workspace root window token absent")
                requireFocus && !view.hasWindowFocus() -> canon500dRefused("workspace root focused=false")
                else -> canon500dReady(root)
            }
        }
    }

    private fun readCanon500dMountOnMain(
        root: ViewRootForTest, requireExposure: Boolean, requireFocus: Boolean
    ): Canon500dRead<Canon500dMount> {
        val view = root.view
        if (!view.isAttachedToWindow) return canon500dRefused("Develop root attached=false")
        val window = view.windowToken ?: return canon500dRefused("Develop root window token absent")
        if (requireFocus && !view.hasWindowFocus()) return canon500dRefused("Develop root focused=false")
        if (root.hasPendingMeasureOrLayout) return canon500dRefused("Develop layout pending=true")
        val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false, skipDeactivatedNodes = true)
        fun read(matcher: SemanticsMatcher, label: String): Canon500dRead<SemanticsNode> {
            val hits = nodes.filter(matcher::matches)
            val node = hits.singleOrNull() ?: return canon500dRefused("$label count=" + hits.size + " expected=1")
            val refusal = canon500dPlacement(root, node)
            return if (refusal == null) canon500dReady(node) else canon500dRefused("$label: $refusal")
        }

        val header = read(hasTestTag("workspace-header"), "Regular header")
        if (header.refusal != null) return canon500dRefused(header.refusal)
        val deck = read(hasTestTag("regular-develop-tools"), "Regular Develop dock")
        val dock = deck.value ?: return canon500dRefused(requireNotNull(deck.refusal))
        val canvas = read(hasContentDescription("Photo editing canvas. Tap to hide or show tools.", substring = false),
            "Regular photo canvas")
        if (canvas.refusal != null) return canon500dRefused(canvas.refusal)
        if (requireExposure) {
            val exposure = read(hasContentDescription("Adjust Exposure", substring = false), "Regular Exposure")
            val control = exposure.value ?: return canon500dRefused(requireNotNull(exposure.refusal))
            if (!isEnabled().matches(control)) return canon500dRefused("Regular Exposure enabled=false")
        }
        return canon500dReady(Canon500dMount(root, window, dock))
    }

    private fun readCanon500dMount(
        root: ViewRootForTest, requireExposure: Boolean, requireFocus: Boolean = true
    ): Canon500dRead<Canon500dMount> = compose.runOnUiThread {
        readCanon500dMountOnMain(root, requireExposure, requireFocus)
    }
    private fun readCanon500dWorkSample(fixture: RegularDngWorkspace): Canon500dRead<NativeWorkState> = runBlocking {
        val catalog = fixture.store.recover()
        check(catalog is NativeWorkResult.Ok) { "Regular native catalog read failed" }
        val ref = catalog.value.active?.ref ?: return@runBlocking canon500dRefused("durable catalog has no active revision")
        when (val result = fixture.store.load(ref)) {
            is NativeWorkResult.Ok -> canon500dReady(result.value.state)
            is NativeWorkResult.Failed -> {
                check(result.reason == NativeWorkFailure.STALE) { "Regular native revision read failed" }
                canon500dRefused("durable active revision changed during native load")
            }
        }
    }

    private fun readCanon500dWork(fixture: RegularDngWorkspace): NativeWorkState? = readCanon500dWorkSample(fixture).value

    private fun awaitMountedCanon500d(
        fixture: RegularDngWorkspace, phase: String, root: ViewRootForTest? = null,
        sameMount: Canon500dMount? = null, priorActivity: Canon500dMount? = null,
        replacedMount: Canon500dMount? = null, requireExposure: Boolean = true,
        refusalFor: (NativeRegularState) -> String?
    ): MountedCanon500d {
        var result: MountedCanon500d? = null
        awaitCanon500dCondition(phase, 15_000) {
            val rootRead = canon500dRoot()
            val liveRoot = rootRead.value ?: return@awaitCanon500dCondition rootRead.refusal
            val expectedRoot = root ?: sameMount?.root ?: replacedMount?.root
            if (expectedRoot != null && liveRoot !== expectedRoot) {
                return@awaitCanon500dCondition "focused Activity root changed"
            }
            if (priorActivity != null && (liveRoot === priorActivity.root || compose.runOnUiThread {
                priorActivity.root.view.isAttachedToWindow
            })) return@awaitCanon500dCondition "earlier Activity has not retired"

            val beforeRead = readCanon500dMount(liveRoot, requireExposure)
            val before = beforeRead.value ?: return@awaitCanon500dCondition "before native read: " + beforeRead.refusal
            if (priorActivity != null && priorActivity.window === before.window) {
                return@awaitCanon500dCondition "recreation reused the earlier Activity window"
            }
            if (sameMount != null && !sameMount.sameAs(before)) {
                return@awaitCanon500dCondition "previously admitted Develop owner changed"
            }
            if (replacedMount != null) {
                if (replacedMount.window !== before.window) return@awaitCanon500dCondition "named Open window changed"
                if (replacedMount.sameAs(before)) return@awaitCanon500dCondition "old Develop owner still mounted"
            }

            val workRead = readCanon500dWorkSample(fixture)
            val work = workRead.value ?: return@awaitCanon500dCondition workRead.refusal
            if (work.mode != NativeWorkMode.REGULAR) return@awaitCanon500dCondition "durable mode=" + work.mode
            if (work.pro != null) return@awaitCanon500dCondition "durable Pro state present=true"
            if (work.link != null) return@awaitCanon500dCondition "durable link present=true"
            val regular = work.regular ?: return@awaitCanon500dCondition "durable Regular state absent"
            val refusal = refusalFor(regular)
            if (refusal != null) return@awaitCanon500dCondition refusal
            val afterRead = readCanon500dMount(liveRoot, requireExposure)
            val after = afterRead.value ?: return@awaitCanon500dCondition "after native read: " + afterRead.refusal
            if (!before.sameAs(after)) {
                return@awaitCanon500dCondition "mounted Develop owner changed during the durable read"
            }
            result = MountedCanon500d(after, regular)
            null
        }
        return requireNotNull(result)
    }


    private class Canon500dBudget(val phase: String, timeout: Long) {
        val cutoff = SystemClock.elapsedRealtime() + timeout
        private var observations = 0
        private var firstRefusal: String? = null
        private var latestRefusal: String? = null
        private var current: String? = null

        fun remaining(step: String): Long = (cutoff - SystemClock.elapsedRealtime()).also {
            if (it <= 0) throw failure("$step expired; remainingMs=$it")
        }

        fun sample(observe: () -> String?): Boolean {
            remaining("before observation")
            val refusal = observe()
            observations++
            current = refusal ?: "matched"
            if (refusal != null) {
                if (firstRefusal == null) firstRefusal = refusal
                latestRefusal = refusal
            }
            remaining("after observation")
            return refusal == null
        }

        fun failure(reason: String, cause: Throwable? = null): AssertionError =
            AssertionError("$phase: $reason; first=" + (firstRefusal ?: "none") +
                "; latest refusal=" + (latestRefusal ?: "none") +
                "; current=" + (current ?: "no completed sample") + "; samples=$observations", cause)
    }

    private fun awaitCanon500dCondition(phase: String, timeoutMillis: Long, observe: () -> String?) =
        awaitCanon500dCondition(Canon500dBudget(phase, timeoutMillis), observe)

    private fun awaitCanon500dCondition(budget: Canon500dBudget, observe: () -> String?) {
        try {
            compose.waitUntil(budget.remaining("before wait")) { budget.sample(observe) }
        } catch (timeout: ComposeTimeoutException) {
            throw budget.failure("condition did not settle", timeout)
        }
    }

    private fun awaitCanon500dText(phase: String, owner: Canon500dMount, expected: String) {
        awaitCanon500dCondition(phase, 15_000) {
            val nodes = compose.onAllNodesWithText(expected, substring = false).fetchSemanticsNodes()
            compose.runOnUiThread {
                val state = readCanon500dMountOnMain(owner.root, requireExposure = false, requireFocus = true)
                val current = state.value ?: return@runOnUiThread state.refusal
                if (!owner.sameAs(current)) return@runOnUiThread "current Develop owner changed"
                val matched = nodes.filter { it.root === owner.root }
                val exact = matched.singleOrNull()
                    ?: return@runOnUiThread "exact owner text count=" + matched.size + " total=" + nodes.size
                canon500dPlacement(owner.root, exact)
            }
        }
    }

    private fun finishCanon500d(primary: Throwable?, action: () -> Unit) {
        try {
            action()
        } catch (failure: Throwable) {
            if (primary == null) throw failure
            if (primary !== failure) primary.addSuppressed(failure)
        }
    }

    private data class Canon500dDialog(
        val root: ViewRootForTest, val window: Window, val view: View, val token: IBinder,
        val decor: View, val node: SemanticsNode
    ) {
        fun sameAs(other: Canon500dDialog): Boolean =
            root === other.root && window === other.window && view === other.view && token === other.token &&
                decor === other.decor && sameCanon500dNode(node, other.node)

        fun ownsAttachment(): Boolean =
            root.view === view && view.isAttachedToWindow && view.windowToken === token &&
                view.rootView === decor && window.decorView === decor &&
                (view.parent as? DialogWindowProvider)?.window === window
    }

    private data class Canon500dDialogTarget(
        val dialog: Canon500dDialog, val action: SemanticsNode, val bounds: Rect,
        val center: Offset, val originX: Int, val originY: Int
    ) {
        fun sameTarget(other: Canon500dDialogTarget): Boolean =
            dialog.sameAs(other.dialog) && sameCanon500dNode(action, other.action)

        fun sameTouch(other: Canon500dDialogTarget): Boolean = sameTarget(other) &&
            bounds == other.bounds && center == other.center && originX == other.originX && originY == other.originY
    }

    private fun readCanon500dDialogOnMain(
        owner: Canon500dMount, registered: List<SemanticsNode>, title: String,
        pinned: Canon500dDialog? = null
    ): Canon500dRead<Canon500dDialog> {
        val appRead = readCanon500dMountOnMain(owner.root, requireExposure = false, requireFocus = false)
        val app = appRead.value ?: return canon500dRefused("dialog owner: " + appRead.refusal)
        if (!owner.sameAs(app)) return canon500dRefused("underlying Develop owner or window changed")
        val appView = owner.root.view
        val lifecycle = appView.findViewTreeLifecycleOwner() as? ComponentActivity
            ?: return canon500dRefused("underlying app Activity lifecycle absent")
        if (lifecycle.isFinishing) return canon500dRefused("underlying Activity finishing=true")
        if (lifecycle.isDestroyed) return canon500dRefused("underlying Activity destroyed=true")
        if (lifecycle.window.decorView !== appView.rootView) return canon500dRefused("underlying Activity decor changed")
        val registeredDialog = registered.singleOrNull()
            ?: return canon500dRefused("registered dialog count=" + registered.size + " expected=1")
        val root = registeredDialog.root as? ViewRootForTest
            ?: return canon500dRefused("registered dialog Android root absent")
        val view = root.view
        val window = (view.parent as? DialogWindowProvider)?.window
            ?: return canon500dRefused("registered dialog Window provider absent")
        val decor = window.decorView
        val token = view.windowToken ?: return canon500dRefused("dialog window token absent")
        if (!view.isAttachedToWindow) return canon500dRefused("dialog attached=false")
        if (!view.isShown) return canon500dRefused("dialog shown=false")
        if (!view.matrix.isIdentity) return canon500dRefused("dialog View translation space changed")
        if (view.rootView !== decor || decor === appView.rootView) return canon500dRefused("dialog decor mismatched")
        if (view.findViewTreeLifecycleOwner() !== lifecycle) return canon500dRefused("dialog Activity owner mismatched")
        if (!view.hasWindowFocus()) return canon500dRefused("dialog focus=false")
        if (window.attributes.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0) {
            return canon500dRefused("dialog touchable=false")
        }
        if (root.hasPendingMeasureOrLayout) return canon500dRefused("dialog layout pending=true")
        val nodes = canon500dDialogNodes(root)
        val dialogs = nodes.filter(isDialog()::matches)
        val dialog = dialogs.singleOrNull()
            ?: return canon500dRefused("live dialog count=" + dialogs.size + " expected=1")
        if (!sameCanon500dNode(registeredDialog, dialog)) return canon500dRefused("registered dialog was replaced")
        val live = Canon500dDialog(root, window, view, token, decor, dialog)
        if (pinned != null && !pinned.sameAs(live)) return canon500dRefused("captured dialog or Window was replaced")
        val titles = canon500dDialogChildren(nodes, dialog).filter(hasText(title, substring = false)::matches)
        val exact = titles.singleOrNull() ?: return canon500dRefused("exact dialog title count=" + titles.size + " expected=1")
        val refused = canon500dPlacement(root, exact)
        if (refused != null) return canon500dRefused("exact dialog title: $refused")
        return canon500dReady(live)
    }

    private fun canon500dDialogNodes(root: ViewRootForTest): List<SemanticsNode> =
        root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true, skipDeactivatedNodes = true)

    private fun canon500dDialogChildren(nodes: List<SemanticsNode>, dialog: SemanticsNode): List<SemanticsNode> =
        nodes.filter { node -> generateSequence(node.parent) { it.parent }.any { it.id == dialog.id } }

    private fun readCanon500dDialogTargetOnMain(
        owner: Canon500dMount, registered: List<SemanticsNode>, title: String, action: String,
        pinned: Canon500dDialog?, detail: String?, selected: SemanticsNode?, allowClipped: Boolean
    ): Canon500dRead<Canon500dDialogTarget> {
        val read = readCanon500dDialogOnMain(owner, registered, title, pinned)
        val dialog = read.value ?: return canon500dRefused(requireNotNull(read.refusal))
        val owned = canon500dDialogChildren(canon500dDialogNodes(dialog.root), dialog.node)
        if (detail != null) {
            val rows = owned.filter(hasText(detail, substring = false)::matches)
            val row = rows.singleOrNull() ?: return canon500dRefused("exact active-grid row count=" + rows.size)
            val refusal = canon500dPlacement(dialog.root, row)
            if (refusal != null) return canon500dRefused("exact active-grid row: $refusal")
        }
        if (selected != null) {
            val row = owned.singleOrNull { sameCanon500dNode(selected, it) }
                ?: return canon500dRefused("the exact previously tapped named row is missing")
            if (!isSelected().matches(row)) return canon500dRefused("exact named row selected=false")
            val refusal = canon500dPlacement(dialog.root, row)
            if (refusal != null) return canon500dRefused("selected named row: $refusal")
        }
        val actions = owned.filter(hasText(action, substring = false)::matches)
        val target = actions.singleOrNull()
            ?: return canon500dRefused("exact action count=" + actions.size + " expected=1")
        if (!hasClickAction().matches(target) || target.config.getOrNull(SemanticsActions.OnClick)?.action == null) {
            return canon500dRefused("exact action has no enabled click callback")
        }
        if (!isEnabled().matches(target)) return canon500dRefused("exact action enabled=false")
        val placement = canon500dPlacement(dialog.root, target)
        if (placement != null && (!allowClipped || placement != "node bounds empty=true")) {
            return canon500dRefused("exact action: $placement")
        }
        val bounds = target.boundsInRoot
        val center = Offset(bounds.left + bounds.width.roundToInt() / 2f, bounds.top + bounds.height.roundToInt() / 2f)
        if (!allowClipped && (!bounds.contains(center) ||
                !Rect(0f, 0f, dialog.view.width.toFloat(), dialog.view.height.toFloat()).contains(center))) {
            return canon500dRefused("touch center outside the current action or dialog View bounds")
        }
        val origin = IntArray(2).also(dialog.view::getLocationOnScreen)
        return canon500dReady(Canon500dDialogTarget(dialog, target, bounds, center, origin[0], origin[1]))
    }

    private fun tapCanon500dDialog(
        owner: Canon500dMount, budget: Canon500dBudget, title: String, action: String,
        pinned: Canon500dDialog? = null, detail: String? = null, selected: SemanticsNode? = null,
        reveal: Boolean = false, waitForAction: Boolean = true
    ): Canon500dDialogTarget {
        fun registered() = compose.onAllNodes(isDialog()).fetchSemanticsNodes(atLeastOneRootRequired = false)
        fun read(nodes: List<SemanticsNode>, expected: Canon500dDialog? = pinned, allowClipped: Boolean = false) =
            readCanon500dDialogTargetOnMain(owner, nodes, title, action, expected, detail, selected, allowClipped)
        var prepared: Canon500dDialogTarget? = null
        val observe = {
            val nodes = registered()
            val sample = compose.runOnUiThread { read(nodes, allowClipped = reveal) }
            prepared = sample.value
            sample.refusal
        }
        if (waitForAction) awaitCanon500dCondition(budget, observe)
        else if (!budget.sample(observe)) throw budget.failure("dialog action not available")
        val original = requireNotNull(prepared)
        if (reveal) {
            budget.remaining("before the existing named row reveal")
            compose.onNode(SemanticsMatcher("captured named row") { sameCanon500dNode(it, original.action) })
                .performScrollTo()
        }
        budget.remaining("before dialog accessibility and root collection")
        compose.onNode(isDialog()).tryPerformAccessibilityChecks()
        val dialogs = registered()
        return compose.runOnUiThread {
            fun admit(step: String, initial: Canon500dDialogTarget? = null): Canon500dDialogTarget {
                var target: Canon500dDialogTarget? = null
                val allowed = budget.sample {
                    val observed = read(dialogs, original.dialog)
                    target = observed.value
                    val actual = observed.value
                    observed.refusal ?: when {
                        actual == null -> "exact action unavailable"
                        !original.sameTarget(actual) -> "prepared action identity changed"
                        initial != null && !initial.sameTouch(actual) -> "active touch geometry changed"
                        else -> null
                    }
                }
                if (!allowed) throw budget.failure("dialog input refused before $step")
                return requireNotNull(target)
            }

            val initial = admit("DOWN")
            val view = initial.dialog.view
            val downTime = compose.mainClock.currentTime
            var detached = false
            val listened = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) = Unit
                override fun onViewDetachedFromWindow(view: View) {
                    if (view === initial.dialog.view) detached = true
                }
            }
            var downMayHaveReached = false
            var primary: Throwable? = null
            fun send(target: Canon500dDialogTarget, actionCode: Int, step: String, eventTime: Long): Boolean =
                dispatchCanon500dTouch(target, actionCode, downTime, eventTime, onUp = { downMayHaveReached = false }) {
                    budget.remaining("before $step dispatch")
                    if (detached) throw budget.failure("dialog detached before $step dispatch")
                    if (actionCode == MotionEvent.ACTION_DOWN) downMayHaveReached = true
                }

            try {
                view.addOnAttachStateChangeListener(listened)
                if (!send(initial, MotionEvent.ACTION_DOWN, "DOWN", downTime)) {
                    throw budget.failure("the owned dialog declined DOWN")
                }
                compose.mainClock.advanceTimeBy(16L, ignoreFrameDuration = true)
                val endTime = downTime + 16L
                send(admit("MOVE", initial), MotionEvent.ACTION_MOVE, "MOVE", endTime)
                if (!send(admit("UP", initial), MotionEvent.ACTION_UP, "UP", endTime)) {
                    throw budget.failure("the owned dialog declined UP")
                }
                compose.mainClock.scheduler.runCurrent()
                initial
            } catch (problem: Throwable) {
                primary = problem
                if (downMayHaveReached && !detached && initial.dialog.ownsAttachment()) {
                    finishCanon500d(problem) {
                        dispatchCanon500dTouch(initial, MotionEvent.ACTION_CANCEL, downTime, compose.mainClock.currentTime)
                    }
                }
                throw problem
            } finally {
                finishCanon500d(primary) { view.removeOnAttachStateChangeListener(listened) }
            }
        }
    }

    private fun dispatchCanon500dTouch(
        touch: Canon500dDialogTarget, code: Int, downTime: Long, eventTime: Long,
        onUp: () -> Unit = {}, before: () -> Unit = {}
    ): Boolean {
        val pointer = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_FINGER
        }
        val coordinates = MotionEvent.PointerCoords().apply {
            x = touch.originX + touch.center.x
            y = touch.originY + touch.center.y
        }
        val event = MotionEvent.obtain(downTime, eventTime, code, 1,
            arrayOf(pointer), arrayOf(coordinates), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        var primary: Throwable? = null
        try {
            event.offsetLocation(-touch.originX.toFloat(), -touch.originY.toFloat())
            before()
            val handled = touch.dialog.view.dispatchTouchEvent(event)
            if (handled && code == MotionEvent.ACTION_UP) onUp()
            return handled
        } catch (problem: Throwable) {
            primary = problem
            throw problem
        } finally {
            finishCanon500d(primary) { event.recycle() }
        }
    }

    private class Canon500dExportReceipt(private val journal: PendingExportJournal) {
        private var pending: PendingExport? = null
        private var output: String? = null
        private var deadline = 0L
        private var phase = "unarmed"
        private var firstProblem: String? = null
        private var completed = 0

        @Synchronized
        fun arm(request: PendingExport, destination: Uri, pickerBudget: Canon500dBudget) {
            check(firstProblem == null && phase == "unarmed") { "Previous export receipt is unresolved" }
            pickerBudget.remaining("before the typed destination handoff")
            pending = request
            output = destination.toString()
            deadline = pickerBudget.cutoff
            phase = "armed"
        }

        @Synchronized
        fun stage(stage: String) {
            // This observer records a refusal without interrupting the product callback.
            try {
                when {
                    stage == "Destination claimed" -> {
                        val expected = pending
                        val actual = journal.read(ExportWorkspace.PHOTO)
                        when {
                            phase != "armed" || expected == null -> fail("destination claim while receipt=$phase")
                            SystemClock.elapsedRealtime() >= deadline -> fail("destination claim returned after picker cutoff")
                            actual != expected.copy(phase = PendingExportPhase.PREPARING, destination = output) ->
                                fail("destination claim did not match the typed request, phase and destination")
                            else -> phase = "claimed"
                        }
                    }
                    stage == "Destination write closed" -> {
                        if (phase != "claimed") fail("write closed while receipt=$phase")
                        else phase = "closed"
                    }
                    stage == "Completion acknowledged" -> {
                        if (phase != "closed") fail("completion acknowledged while receipt=$phase")
                        else phase = "acknowledged"
                    }
                    stage.startsWith("Writer failed:") -> fail("writer reported failure while receipt=$phase")
                }
            } catch (_: Throwable) {
                fail("could not verify the product stage receipt")
            }
        }

        private fun fail(reason: String) {
            if (firstProblem == null) firstProblem = reason
        }

        @Synchronized
        fun refusal(): String? = firstProblem ?: "export receipt phase=$phase expected=acknowledged"
            .takeUnless { phase == "acknowledged" }

        @Synchronized
        fun retire() {
            check(refusal() == null) { refusal().orEmpty() }
            completed++
            pending = null
            output = null
            phase = "unarmed"
        }

        @Synchronized
        fun hasRetiredBoth(): Boolean = completed == 2 && pending == null && phase == "unarmed" && firstProblem == null
    }

    private fun unresolvedCanon500dJournal(fixture: RegularDngWorkspace): String? {
        val directory = File(fixture.storage.filesDir, "pending-exports")
        if (Files.notExists(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) return null
        if (!Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) return "export journal directory is unverifiable"
        val file = File(directory, "PHOTO.json")
        val suffixes = listOf("", ".bak", ".new", ".save-pending", ".save-pending.bak", ".save-pending.new")
        for (suffix in suffixes) {
            val path = File(file.path + suffix).toPath()
            if (!Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return "PHOTO journal marker present or unreadable: $suffix"
        }
        if (NamedProjectIdentity.hasPendingPublication(file)) return "PHOTO journal publication is unresolved"
        return null
    }

    private fun awaitCanon500dSize(owner: Canon500dMount, expected: String) {
        awaitCanon500dCondition("native delivery size", 15_000) {
            val dialogs = compose.onAllNodes(isDialog()).fetchSemanticsNodes(atLeastOneRootRequired = false)
            compose.runOnUiThread {
                val read = readCanon500dDialogOnMain(owner, dialogs, "Resize 16-bit export")
                val dialog = read.value ?: return@runOnUiThread read.refusal
                val rows = canon500dDialogChildren(canon500dDialogNodes(dialog.root), dialog.node)
                val observed = rows.filter(hasText("Output: ", substring = true)::matches)
                val matches = observed.filter(hasText(expected, substring = false)::matches)
                if (matches.size != 1) {
                    val dimensions = observed.flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                        .mapNotNull { Regex("^Output: ([0-9]+) \\u00d7 ([0-9]+) pixels$").matchEntire(it.text)?.groupValues }
                        .map { it[1] + "x" + it[2] }
                    return@runOnUiThread "exact dimensions count=" + matches.size + " observed=" + dimensions
                }
                val refusal = canon500dPlacement(dialog.root, matches.single())
                // The existing scroll immediately after this read reveals the exact size label.
                if (refusal == "node bounds empty=true") null else refusal
            }
        }
    }
    private fun exportCalibratedCanon500d(
        editor: RegularDngEditor, fixture: RegularDngWorkspace, journal: PendingExportJournal,
        receipt: Canon500dExportReceipt, reopened: MountedCanon500d, source: Uri, identity: RegularPrecisionSource.Identity,
        profile: RegularLensProfile, format: ImageExportFormat, size: ExportPixelSize,
        destination: Uri, sentinel: ByteArray
    ) {
        fun touchTag(tag: String) {
            compose.onNodeWithTag(tag).assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }
        fun requireMount(requireFocus: Boolean) {
            val read = readCanon500dMount(reopened.mount.root, requireExposure = false, requireFocus = requireFocus)
            val current = checkNotNull(read.value) { "Export mount: " + read.refusal }
            check(reopened.mount.sameAs(current)) { "Export no longer owns the reopened Develop surface" }
        }

        val wide = format == ImageExportFormat.TIFF
        val outputSpace = PrecisionTiff16.ColorSpace.DISPLAY_P3.takeIf { wide }
        requireMount(requireFocus = true)
        check(unresolvedCanon500dJournal(fixture) == null) { "Previous PHOTO journal is unresolved" }
        editor.openMountedPhotoOption("Export resized 16-bit…")
        if (wide) {
            touchTag("regular-native-size-format-TIFF")
            compose.onNodeWithText("Display P3", substring = false).assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
        }
        touchTag("regular-batch-size-$format")
        touchTag("regular-native-size-custom")
        compose.onNodeWithTag("regular-native-custom-width").performScrollTo()
            .performTextReplacement(size.width.toString())
        compose.onNodeWithTag("regular-native-custom-height").performScrollTo()
            .performTextReplacement(size.height.toString())
        val sizeLabel = "Output: " + size.width + " × " + size.height + " pixels"
        awaitCanon500dSize(reopened.mount, sizeLabel)
        compose.onNodeWithText(sizeLabel, substring = false).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("regular-batch-background-$format").performScrollTo()
        touchTag("regular-batch-background-$format")
        touchTag("regular-batch-background-$format-BLACK")
        if (wide) editor.expectTiffDestination()
        touchTag("regular-native-size-export")

        val pickerBudget = Canon500dBudget("$format typed destination", 15_000)
        editor.deliverPngExport(destination) {
            requireMount(requireFocus = false)
            val record = requireNotNull(journal.read(ExportWorkspace.PHOTO))
            assertEquals(ExportWorkspace.PHOTO, record.workspace)
            assertEquals(PendingExportPhase.PICKING, record.phase)
            assertEquals(reopened.state.ownerId, record.nativeOwnerId)
            val request = requireNotNull(PhotoExportRequest.decode(record))
            assertEquals(record.recipe, request.encode())
            check(request.source == source) { "Frozen export source URI differs from the opened original" }
            assertEquals(identity, request.precision)
            assertEquals(RegularPrecisionFormat.CANON_500D_CR2, request.precisionFormat)
            assertEquals(reopened.state.document, request.edits)
            assertEquals(profile, request.edits.precisionLens.calibrationProfile)
            assertEquals(format, request.settings.format)
            assertEquals(size, request.settings.customSize)
            assertEquals("Frozen sized placement", ExportPlacement.FIT, request.settings.placement)
            assertEquals(ExportBackground.BLACK, request.settings.background)
            assertEquals(outputSpace, request.tiffColorSpace)
            assertTrue(request.sizedPrecision)
            check(!request.displayP3Png) { "The sized PNG must use sRGB" }
            assertArrayEquals(sentinel, fixture.read(destination))
            receipt.arm(record, destination, pickerBudget)
        }
        val magic = if (wide) byteArrayOf(73, 73, 42, 0) else byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
        awaitCanon500dCondition("$format sized delivery", 60_000) {
            val refusal = receipt.refusal() ?: unresolvedCanon500dJournal(fixture)
            if (refusal != null) refusal
            else {
                val matches = fixture.storage.contentResolver.openInputStream(destination)?.use { input ->
                    magic.all { input.read() == (it.toInt() and 255) }
                } == true
                if (!matches) "$format destination has no delivered signature" else null
            }
        }
        requireMount(requireFocus = true)
        receipt.retire()
    }

    private fun canon500dLensJson(width: Int, height: Int): ByteArray = """
        {
            "image_width": $width,
            "image_height": $height,
            "camera_model": "pinhole",
            "camera_matrix": {
                "rows": 3, "cols": 3, "dt": "d",
                "data": [3000.0, 0.0, 2375.5, 0.0, 3000.0, 1583.5, 0.0, 0.0, 1.0]
            },
            "distortion_coefficients": {
                "rows": 1, "cols": 5, "dt": "d", "data": [0.125, 0.0, 0.0, 0.0, 0.0]
            }
        }
    """.trimIndent().toByteArray(Charsets.UTF_8)

    private fun fingerprint(input: java.io.InputStream): Pair<Long, String> {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var bytes = 0L
        while (true) {
            val size = input.read(buffer)
            if (size < 0) break
            check(size > 0) { "Fixture provider stream made no progress." }
            bytes += size
            digest.update(buffer, 0, size)
        }
        return bytes to digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
