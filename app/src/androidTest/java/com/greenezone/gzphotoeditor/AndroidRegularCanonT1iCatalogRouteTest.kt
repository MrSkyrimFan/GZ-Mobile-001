package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportPixelSize
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeWorkCatalog
import com.greenezone.gzphotoeditor.editor.NativeWorkFailure
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.NativeWorkStore
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.RegularCatalogStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.editor.RegularRawCameraCapability
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import com.greenezone.gzphotoeditor.ui.RegularCatalogPanelTags as Tags
import java.io.Closeable
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularCanonT1iCatalogRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun catalogAutoOpenRetainsRegisteredT1iThroughSizedSrgbPng16() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val assets = instrumentation.context.assets
        val camera = RegularRawCameraCapability.CANON_EOS_500D_LOSSLESS_14
        val identity = RegularPrecisionSource.Identity(
            "19690738ec7f3d0a80dbc50c6a5ee49eae38978cd42cb8f410551b0a3ae134a3",
            23_440_801L, 4752, 3168
        )
        val size = ExportPixelSize(528, 352)
        val points = readCanonCr2Anchors(assets, "raw_samples/canon_t1i_anchors.json")
            .filter { it.y == 110 && it.x in 171..172 }
        assertEquals(2, points.size)
        val witness = CanonCr2Rgb16Witness(size.width, size.height)
        val fixture = RegularDngWorkspace(context)
        var hostStarted = false
        var hostClosed = false
        var complete = false
        var primary: Throwable? = null
        try {
            val source = assets.open("raw_samples/canon_t1i_pixls_1222.cr2").use { fixture.cr2("t1i-catalog", it) }
            val sentinel = byteArrayOf(16, 52, 73, 96)
            val destination = fixture.png("t1i-catalog-delivery", sentinel)
            assertNotEquals(source, destination)
            verifyOriginal(context, source, identity)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            assertNull(journal.read(ExportWorkspace.PHOTO))
            val picker = CatalogExportPicker(context)
            val writerStage = AtomicReference("No export stage")
            hostStarted = true
            val host = ActivityScenario.launch(MainActivity::class.java)
            Closeable {
                host.close()
                hostClosed = true
            }.use {
                host.onActivity { activity ->
                    val storage = object : ContextWrapper(activity) {
                        override fun getFilesDir() = fixture.storage.filesDir
                        override fun getCacheDir() = fixture.storage.cacheDir
                        override fun getSharedPreferences(name: String, mode: Int) =
                            fixture.storage.getSharedPreferences(name, mode)
                    }
                    activity.setContent {
                        CompositionLocalProvider(
                            LocalContext provides storage,
                            LocalActivityResultRegistryOwner provides picker
                        ) {
                            MaterialTheme(colorScheme = darkColorScheme()) {
                                PhotoEditorScreen(recoverStandaloneRegular = true, onNativeExportStage = writerStage::set)
                            }
                        }
                    }
                }

                openOption("Open catalog", hasTestTag("workspace-command-open_catalog"))
                awaitNode("Catalog panel", hasTestTag(Tags.PANEL), stepDeadline())
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.IMPORT_CAMERA_RAW)
                tap(compose.onNodeWithTag(Tags.IMPORT_CAMERA_RAW))
                val incoming = awaitPicker(picker, PickerKind.CATALOG_RAW, stepDeadline())
                val importDeadline = stepDeadline()
                compose.runOnIdle { picker.deliver(incoming, source) }
                // Catalog disables its header actions during the mutation. Its feedback is optional.
                awaitEnabled("Catalog RAW import settled", hasTestTag(Tags.CLOSE), importDeadline)
                val (catalog, prior) = readBefore(importDeadline, "Catalog registration") {
                    val loaded = RegularCatalogStore(fixture.storage).load()
                    val registered = (loaded as? RegularCatalogStore.Result.Ok)?.value?.catalog
                        ?: error("Catalog registration expected a verified snapshot; observed " + loaded::class.simpleName)
                    registered to verifiedWorkCatalog(fixture.store)
                }
                assertNull("Catalog import alone must leave the new editor without an active owner", prior.active)
                val items = catalog.query()
                assertEquals("Exactly one registered Catalog item", 1, items.size)
                val item = items.single()
                val registered = requireNotNull(catalog.sourceAsset(item.sourceAssetId))
                check(registered.uri == source.toString()) { "Catalog source URI expected exact match=true; observed false" }
                assertEquals(camera, registered.rawCamera)
                assertEquals(camera.format, registered.precisionFormat)
                assertEquals(identity, registered.precisionIdentity())

                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.item(item.id))
                compose.onNodeWithTag(Tags.item(item.id)).assertIsDisplayed().assertIsSelected()
                val open = compose.onNodeWithTag(Tags.OPEN_EDITS)
                if (!open.isDisplayed()) open.performScrollTo()
                val openDeadline = stepDeadline()
                tap(open)
                val exposureControl = hasContentDescription("Adjust Exposure", substring = false)
                awaitObserved("Mounted Catalog Open", openDeadline) {
                    val nodes = compose.onAllNodes(hasTestTag(Tags.PANEL) or exposureControl).fetchSemanticsNodes()
                    val panels = nodes.count { it.config.getOrNull(SemanticsProperties.TestTag) == Tags.PANEL }
                    val controls = nodes.filter { it.config.getOrNull(SemanticsProperties.TestTag) != Tags.PANEL }
                    when {
                        panels != 0 -> "Catalog panel count expected 0; observed " + panels
                        controls.size != 1 -> "Exposure control count expected 1; observed " + controls.size
                        controls.single().config.contains(SemanticsProperties.Disabled) ->
                            "Exposure control enabled expected=true; observed false"
                        else -> null
                    }
                }
                val sourceId = "regular-catalog:" + registered.id
                val neutral = EditDocument()
                val opened = awaitNative(fixture.store, openDeadline, "Active Catalog Open", prior) { active ->
                    when {
                        active.sourceId != sourceId -> "Catalog asset binding expected match=true; observed false"
                        active.uri != source -> "Active URI expected exact match=true; observed false"
                        active.precisionFormat != camera.format ->
                            "Active format expected " + camera.format + "; observed " + active.precisionFormat
                        active.precision != identity -> "Active precision expected " + identity + "; observed " + active.precision
                        active.document != neutral ->
                            "Neutral document expected=true; observed false, exposure=" + active.document.grade.exposure
                        else -> null
                    }
                }

                compose.onNode(exposureControl).assertIsDisplayed().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { apply -> assertTrue(apply(.50f)) }
                val editDeadline = stepDeadline()
                awaitNode("Displayed +0.50 EV", hasText("+0.50"), editDeadline)
                val expectedEdit = neutral.copy(grade = neutral.grade.copy(exposure = .50f))
                val edited = awaitNative(fixture.store, editDeadline, "Active +0.50 EV") { active ->
                    when {
                        active.ownerId != opened.ownerId -> "Edited owner expected same=true; observed false"
                        active.sourceId != sourceId -> "Edited Catalog binding expected match=true; observed false"
                        active.uri != source -> "Edited URI expected exact match=true; observed false"
                        active.precisionFormat != camera.format ->
                            "Edited format expected " + camera.format + "; observed " + active.precisionFormat
                        active.precision != identity -> "Edited precision expected " + identity + "; observed " + active.precision
                        active.document != expectedEdit ->
                            "Exact +0.50 EV document expected=true; observed false, exposure=" + active.document.grade.exposure
                        active.history.undo != listOf(neutral) ->
                            "Undo expected one neutral predecessor; observed count=" + active.history.undo.size
                        active.history.redo.isNotEmpty() -> "Redo expected 0; observed " + active.history.redo.size
                        else -> null
                    }
                }

                val sizedExport = "Export resized 16-bit…"
                openOption(sizedExport, hasText(sizedExport))
                tap(compose.onNodeWithTag("regular-batch-size-PNG"))
                tap(compose.onNodeWithTag("regular-native-size-custom"))
                compose.onNodeWithTag("regular-native-custom-width").performScrollTo()
                    .performTextReplacement(size.width.toString())
                compose.onNodeWithTag("regular-native-custom-height").performScrollTo()
                    .performTextReplacement(size.height.toString())
                val dimensions = "Output: " + size.width + " × " + size.height + " pixels"
                awaitNode("Sized export dimensions", hasText(dimensions), stepDeadline())
                compose.onNodeWithText(dimensions).performScrollTo().assertIsDisplayed()
                tap(compose.onNodeWithTag("regular-batch-background-PNG").performScrollTo())
                tap(compose.onNodeWithTag("regular-batch-background-PNG-BLACK"))
                tap(compose.onNodeWithTag("regular-native-size-export"))
                val outgoing = awaitPicker(picker, PickerKind.PNG_DESTINATION, stepDeadline())
                val record = requireNotNull(journal.read(ExportWorkspace.PHOTO)) { "Expected a frozen PHOTO PICKING record" }
                assertEquals(PendingExportPhase.PICKING, record.phase)
                assertEquals(edited.ownerId, record.nativeOwnerId)
                assertNull(record.destination)
                val request = requireNotNull(PhotoExportRequest.decode(record)) { "Expected a readable frozen PNG16 recipe" }
                assertEquals(record.recipe, request.encode())
                check(request.source == source) { "Frozen source URI expected exact match=true; observed false" }
                assertEquals(identity, request.precision)
                assertEquals(camera.format, request.precisionFormat)
                assertEquals(edited.document, request.edits)
                assertEquals(ImageExportFormat.PNG, request.settings.format)
                assertEquals(size, request.settings.customSize)
                assertEquals(ExportBackground.BLACK, request.settings.background)
                assertTrue(request.sizedPrecision)
                assertTrue(request.protectCatalogOriginal)
                assertEquals("sRGB PNG expected without Display P3 output flag", false, request.displayP3Png)
                assertNull(request.tiffColorSpace)
                assertArrayEquals(sentinel, fixture.read(destination))
                compose.runOnIdle { picker.deliver(outgoing, destination) }

                val saved = "Saved 528 × 352 · 16-bit PNG • Original unchanged"
                val custodyDeadline = stepDeadline(60_000L)
                awaitObserved("Owned PNG16 completion", custodyDeadline) {
                    val markers = compose.onAllNodes(hasTestTag("regular-export-completion")).fetchSemanticsNodes()
                    if (markers.size != 1) {
                        "Expected one exact owner completion, observed count=" + markers.size + "; writer=" + writerStage.get()
                    } else {
                        val exact = markers.single().config.getOrNull(SemanticsProperties.Text)
                            .orEmpty().any { it.text == saved }
                        if (exact) null else "Expected 528 × 352 sRGB PNG16 completion; observed a different marker"
                    }
                }
                assertNull(journal.read(ExportWorkspace.PHOTO))
                compose.runOnIdle { picker.assertComplete() }
                witness.assertPng(context.contentResolver, destination, fixture.storage.cacheDir, points)
                verifyOriginal(context, source, identity)
                complete = true
            }
        } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            if (!hostStarted || (complete && hostClosed)) {
                try {
                    fixture.close()
                } catch (cleanup: Throwable) {
                    val failure = primary
                    if (failure == null) throw cleanup
                    failure.addSuppressed(cleanup)
                }
            } else {
                // A timed-out writer or an interrupted host can still hold the invocation's files.
                primary?.addSuppressed(AssertionError("Retained owned fixture data because route and host retirement were not both proved."))
            }
        }
    }

    private fun openOption(stage: String, command: SemanticsMatcher) {
        val options = hasTestTag("workspace-options")
        awaitEnabled("Options before " + stage, options, stepDeadline())
        tap(compose.onNode(options))
        awaitNode("Options command " + stage, command, stepDeadline())
        tap(compose.onNode(command).performScrollTo())
    }

    private fun tap(node: SemanticsNodeInteraction) {
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun awaitNode(stage: String, matcher: SemanticsMatcher, deadline: Long) = awaitObserved(stage, deadline) {
        val count = compose.onAllNodes(matcher).fetchSemanticsNodes().size
        if (count == 1) null else "Matching nodes expected 1; observed " + count
    }

    private fun awaitEnabled(stage: String, matcher: SemanticsMatcher, deadline: Long) = awaitObserved(stage, deadline) {
        val nodes = compose.onAllNodes(matcher).fetchSemanticsNodes()
        when {
            nodes.size != 1 -> "Matching nodes expected 1; observed " + nodes.size
            nodes.single().config.contains(SemanticsProperties.Disabled) -> "Enabled expected=true; observed false"
            else -> null
        }
    }

    private fun awaitPicker(picker: CatalogExportPicker, expected: PickerKind, deadline: Long): PickerLaunch {
        var verified: PickerLaunch? = null
        awaitObserved("Picker " + expected.name, deadline) {
            val sample = picker.pending
            if (sample?.kind == expected) {
                verified = sample
                null
            } else "Pending picker expected " + expected.name + "; observed " + (sample?.kind?.name ?: "none")
        }
        return requireNotNull(verified)
    }

    private fun awaitNative(
        store: NativeWorkStore, deadline: Long, stage: String, previous: NativeWorkCatalog? = null,
        refusal: (NativeRegularState) -> String?
    ): NativeRegularState {
        var verified: NativeRegularState? = null
        awaitObserved(stage, deadline) {
            val observation = readBefore(deadline, stage) { nativeSample(store) }
            val state = observation.state
            if (state == null) observation.refusal else {
                val stale = previous?.let {
                    freshPublicationRefusal(it.revision, it.active?.ref?.id, observation.revision, state.ownerId)
                }
                (stale ?: refusal(state)).also { if (it == null) verified = state }
            }
        }
        return requireNotNull(verified)
    }

    private fun freshPublicationRefusal(
        priorRevision: Long, priorOwner: String?, revision: Long, owner: String
    ): String? = when {
        revision <= priorRevision -> "Catalog Open publication expected revision above " + priorRevision + "; observed " + revision
        owner == priorOwner -> "Catalog Open publication expected a different owner; observed the pre-Open owner"
        else -> null
    }

    private data class NativeSample(val revision: Long, val state: NativeRegularState?, val refusal: String)

    private suspend fun verifiedWorkCatalog(store: NativeWorkStore): NativeWorkCatalog =
        when (val result = store.recover()) {
            is NativeWorkResult.Ok -> result.value
            is NativeWorkResult.Failed -> error("Active native catalog expected verified; observed " + result.reason)
        }

    private suspend fun nativeSample(store: NativeWorkStore): NativeSample {
        val catalog = verifiedWorkCatalog(store)
        val active = catalog.active
            ?: return NativeSample(catalog.revision, null, "Active native owner expected present; observed absent")
        return when (val loaded = store.load(active.ref)) {
            is NativeWorkResult.Ok -> {
                val state = loaded.value.state
                NativeSample(catalog.revision, state.regular, "Active Regular state expected present; observed mode=" + state.mode)
            }
            is NativeWorkResult.Failed -> {
                check(loaded.reason == NativeWorkFailure.STALE) { "Active manifest expected readable; observed " + loaded.reason }
                NativeSample(catalog.revision, null, "Expected current manifest; observed " + loaded.reason)
            }
        }
    }

    private class WaitDeadlineFailure(message: String, cause: Throwable? = null) : AssertionError(message, cause)

    private fun awaitObserved(stage: String, deadline: Long, refusal: () -> String?) {
        var first: String? = null
        var latest: String? = null
        var sampled = false
        fun details(at: Long, outcome: String): String {
            val missing = if (sampled) "none" else "no sample"
            return deadlineDetail(stage, deadline, at, outcome) +
                "; first refusal=" + (first ?: missing) + "; latest refusal=" + (latest ?: missing)
        }

        val started = SystemClock.elapsedRealtime()
        if (started >= deadline) throw WaitDeadlineFailure(details(started, "cutoff before polling"))
        try {
            compose.waitUntil(deadline - started) {
                val beforeSample = SystemClock.elapsedRealtime()
                if (beforeSample >= deadline) {
                    throw WaitDeadlineFailure(details(beforeSample, "cutoff before another sample"))
                }
                val sample = refusal()
                val afterSample = SystemClock.elapsedRealtime()
                sampled = true
                if (sample != null) {
                    if (first == null) first = sample
                    latest = sample
                }
                if (afterSample >= deadline) {
                    val outcome = if (sample == null) "matching sample reached cutoff" else "refused sample reached cutoff"
                    throw WaitDeadlineFailure(details(afterSample, outcome))
                }
                sample == null
            }
        } catch (failure: WaitDeadlineFailure) {
            throw failure
        } catch (failure: ComposeTimeoutException) {
            throw WaitDeadlineFailure(details(SystemClock.elapsedRealtime(), "Compose wait expired"), failure)
        } catch (failure: Throwable) {
            failure.addSuppressed(AssertionError(details(SystemClock.elapsedRealtime(), "sampling threw")))
            throw failure
        }
    }

    private fun stepDeadline(budget: Long = STEP_MS): Long = SystemClock.elapsedRealtime() + budget

    private fun deadlineDetail(stage: String, deadline: Long, at: Long, outcome: String): String =
        stage + " expected completion before elapsedRealtime=" + deadline + " ms; observed " + at + " ms (" + outcome + ")"

    private fun <T> readBefore(deadline: Long, stage: String, read: suspend () -> T): T {
        val result = try {
            runBlocking {
                val started = SystemClock.elapsedRealtime()
                if (started >= deadline) {
                    throw AssertionError(deadlineDetail(stage, deadline, started, "cutoff before store read; no sample"))
                }
                withTimeout(deadline - started) { read() }
            }
        } catch (failure: TimeoutCancellationException) {
            throw AssertionError(deadlineDetail(stage, deadline, SystemClock.elapsedRealtime(),
                "store read timed out; no completed sample"), failure)
        }
        val completed = SystemClock.elapsedRealtime()
        if (completed >= deadline) {
            throw AssertionError(deadlineDetail(stage, deadline, completed, "store sample reached cutoff"))
        }
        return result
    }

    private fun verifyOriginal(context: Context, source: Uri, expected: RegularPrecisionSource.Identity) {
        val digest = MessageDigest.getInstance("SHA-256")
        val length = requireNotNull(context.contentResolver.openInputStream(source)).use { input ->
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                check(count > 0) { "Original stream expected forward progress; observed " + count }
                total += count
                check(total <= expected.byteLength) { "Original exceeded expected byte length " + expected.byteLength }
                digest.update(buffer, 0, count)
            }
            total
        }
        assertEquals(expected.byteLength, length)
        assertEquals(expected.sha256, digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) })
    }

    private enum class PickerKind { CATALOG_RAW, PNG_DESTINATION }

    private data class PickerLaunch(val code: Int, val kind: PickerKind)

    private class CatalogExportPicker(private val context: Context) : ActivityResultRegistryOwner {
        @Volatile var pending: PickerLaunch? = null
            private set
        private val launches = mutableListOf<PickerKind>()
        private val deliveries = mutableListOf<PickerKind>()
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                assertNull("Previous picker must be retired", pending)
                val intent = contract.createIntent(context, input)
                val kind = when (contract) {
                    is ActivityResultContracts.OpenDocument -> {
                        assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
                        assertEquals(listOf(
                            "image/x-nikon-nef", "image/nef", "image/x-canon-cr2", "image/cr2",
                            "image/x-sony-arw", "image/arw", "application/octet-stream"
                        ), intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.toList())
                        PickerKind.CATALOG_RAW
                    }
                    is ActivityResultContracts.StartActivityForResult -> {
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                        assertTrue(intent.hasCategory(Intent.CATEGORY_OPENABLE))
                        assertEquals("image/png", intent.type)
                        assertEquals("GZEditorPro_16bit.png", intent.getStringExtra(Intent.EXTRA_TITLE))
                        PickerKind.PNG_DESTINATION
                    }
                    else -> error("Unexpected picker contract " + contract.javaClass.simpleName)
                }
                assertEquals(PickerKind.entries.getOrNull(launches.size), kind)
                launches += kind
                pending = PickerLaunch(requestCode, kind)
            }
        }

        fun deliver(expected: PickerLaunch, uri: Uri) {
            check(pending === expected) { "Delivery expected the exact pending picker; observed mismatch" }
            pending = null
            deliveries += expected.kind
            val grant = if (expected.kind == PickerKind.CATALOG_RAW) Intent.FLAG_GRANT_READ_URI_PERMISSION
            else Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            assertTrue(activityResultRegistry.dispatchResult(expected.code, Activity.RESULT_OK, Intent().setData(uri).addFlags(grant)))
        }

        fun assertComplete() {
            assertNull(pending)
            assertEquals(PickerKind.entries.toList(), launches)
            assertEquals(PickerKind.entries.toList(), deliveries)
        }
    }

    private companion object {
        const val STEP_MS = 15_000L
    }
}
