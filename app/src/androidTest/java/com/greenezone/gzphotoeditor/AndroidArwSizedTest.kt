package com.greenezone.gzphotoeditor

import android.content.ContentResolver
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportPixelSize
import com.greenezone.gzphotoeditor.editor.ExportPlacement
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.NamedProject
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeWorkCatalog
import com.greenezone.gzphotoeditor.editor.NativeWorkFailure
import com.greenezone.gzphotoeditor.editor.NativeWorkLoaded
import com.greenezone.gzphotoeditor.editor.NativeWorkRef
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.editor.SavedProject
import com.greenezone.gzphotoeditor.editor.SocialPreset
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidArwSizedTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun resizedSonyKeepsNamedWorkAndFrozenTiffRetryWithIndependentOutputs() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val sourceRoot = File(context.filesDir, "regular-hdr-v1")
        check(sourceRoot.mkdirs() || sourceRoot.isDirectory)
        val originals = Files.createTempDirectory(sourceRoot.toPath(), "arw-").toFile()
        try {
            val original = File(originals, "sony-sized.arw")
            instrumentation.context.assets.open(ASSET).use { input ->
                original.outputStream().use { input.copyTo(it) }
            }
            val expectedOriginal = SOURCE_BYTES to SOURCE_SHA
            assertEquals(expectedOriginal, original.inputStream().use(::fingerprint))
            val source = FileProvider.getUriForFile(context, context.packageName + ".hdrmerge", original)
            val alias = escapedFileProviderAlias(resolver, source)
            val identity = RegularPrecisionSource.Identity(SOURCE_SHA, SOURCE_BYTES, 4240, 2832)
            val size = ExportPixelSize(1060, 708)
            assertTrue(PrecisionPng16.supportsStandardDimensions(size.width, size.height))
            val witness = CanonCr2Rgb16Witness(size.width, size.height)
            val sentinel = byteArrayOf(17, 41, 63, 89)

            val firstPublicationAt = AtomicReference<Long?>(null)
            RegularDngWorkspace(context, beforeNativeOpenPublication = {
                firstPublicationAt.compareAndSet(null, SystemClock.elapsedRealtime())
            }).use { fixture ->
                val png = fixture.png("arw-sized", sentinel)
                val tiff = fixture.tiff("arw-sized", sentinel)
                val journal = PendingExportJournal(fixture.storage.filesDir)
                val stages = Collections.synchronizedList(mutableListOf<StageReceipt>())
                val lastStage = AtomicReference("No export started")
                fun stageReceipts(): List<StageReceipt> = synchronized(stages) { stages.toList() }
                fun assertNoStage() = assertTrue("Temporary image stages must be cleaned up", stageFiles(fixture).isEmpty())
                fun verifyOriginal() {
                    assertEquals(expectedOriginal, requireNotNull(resolver.openInputStream(source)).use(::fingerprint))
                    assertEquals(expectedOriginal, original.inputStream().use(::fingerprint))
                }
                lateinit var named: NamedProject<SavedProject>
                lateinit var saved: NativeRegularState
                lateinit var reopened: NativeRegularState
                lateinit var failedTiff: PendingExport
                lateinit var tiffStage: StageReceipt

                fun verifyNamed() {
                    assertEquals(PROJECT, named.project.name)
                    assertEquals(named, ProjectStore.loadNamed(fixture.storage, PROJECT))
                    assertEquals(source, named.content.image)
                    assertEquals(saved.document, named.content.document)
                    assertNotNull(named.content.linkedWork)
                }

                fun pending(format: ImageExportFormat, state: NativeRegularState): PendingExport {
                    val record = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(record))
                    assertEquals(ExportWorkspace.PHOTO, record.workspace)
                    assertEquals(record.recipe, request.encode())
                    assertEquals(state.ownerId, record.nativeOwnerId)
                    assertEquals(source, request.source)
                    assertEquals(identity, request.precision)
                    assertEquals(RegularPrecisionFormat.SONY_A7S_III_ARW, request.precisionFormat)
                    assertEquals(state.document, request.edits)
                    assertEquals(format, request.settings.format)
                    assertEquals(SocialPreset.ORIGINAL, request.settings.preset)
                    assertEquals(size, request.settings.customSize)
                    assertEquals(ExportPlacement.FIT, request.settings.placement)
                    assertEquals(ExportBackground.BLACK, request.settings.background)
                    assertEquals(PrecisionTiff16.ColorSpace.DISPLAY_P3.takeIf { format == ImageExportFormat.TIFF },
                        request.tiffColorSpace)
                    assertTrue(request.sizedPrecision)
                    assertFalse(request.displayP3Png || request.sharpenPngOutput || request.sharpenTiffOutput)
                    assertNull(request.nativeRights)
                    assertNull(request.catalogIdentity)
                    assertNull(request.layeredPrecisionParent)
                    return record
                }

                // Observe an already encoded file at the existing pre-copy hook. Never call
                // Compose from this IO callback, mutate a stage, or retain its file on Retry.
                fixture.onNativeExportStage = { stage ->
                    lastStage.set(stage)
                    if (stage == "Stage complete; opening destination") {
                        val file = stageFiles(fixture).single()
                        val record = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                        check(record.phase == PendingExportPhase.PREPARING)
                        val receipt = StageReceipt(record, file.inputStream().use(::fingerprint))
                        stages.add(receipt)
                    }
                }
                try {
                    assertNoStage()
                    fixture.withEditor(compose) { editor ->
                        val openStartedAt = SystemClock.elapsedRealtime()
                        editor.openSonyA7sIiiArw(source)
                        val pickerReturnedAt = SystemClock.elapsedRealtime()
                        val opened = awaitInitialSony(fixture, source, identity,
                            openStartedAt, pickerReturnedAt, firstPublicationAt)
                        assertEquals(RegularPrecisionFormat.SONY_A7S_III_ARW, opened.precisionFormat)
                        editor.setExposure(.5f, "+0.50")
                        val edited = editor.awaitRegular {
                            it.ownerId == opened.ownerId && it.document.grade.exposure == .5f
                        }
                        assertEquals(opened.history.undo + opened.document, edited.history.undo)
                        assertTrue(edited.history.redo.isEmpty())
                        assertEquals(opened.sourceId, edited.sourceId)
                        assertEquals(opened.sourceRevision, edited.sourceRevision)
                        assertEquals(opened.contentRevision + 1L, edited.contentRevision)
                        editor.saveProject(PROJECT, scrollToCommand = true)
                        named = requireNotNull(ProjectStore.loadNamed(fixture.storage, PROJECT))
                        saved = editor.awaitRegular {
                            it.ownerId == edited.ownerId && it.savedRef == named.project &&
                                it.document == edited.document && it.clean == edited.document
                        }
                        assertEquals(edited.history, saved.history)
                        verifyNamed()
                        verifyOriginal()
                    }

                    // Fresh Activity/composition, then a real named Open with a new owner.
                    fixture.withEditor(compose) { editor ->
                        assertEquals(saved, editor.awaitRegular { it.ownerId == saved.ownerId })
                        editor.openProject(PROJECT, restoredPhoto = true)
                        reopened = editor.awaitRegular {
                            it.ownerId != saved.ownerId && it.savedRef == named.project
                        }
                        assertEquals(saved.copy(ownerId = reopened.ownerId), reopened)
                        awaitExposureReady(lastStage)
                        editor.exposureValue("+0.50")
                        verifyNamed()

                        chooseSizedExport(editor, ImageExportFormat.PNG, size)
                        lateinit var pngPicker: PendingExport
                        editor.deliverPngExport(png) {
                            pngPicker = pending(ImageExportFormat.PNG, reopened)
                            assertEquals(PendingExportPhase.PICKING, pngPicker.phase)
                            assertNull(pngPicker.destination)
                            assertArrayEquals(sentinel, fixture.read(png))
                        }
                        awaitOutcome("Saved 1060 × 708 · 16-bit PNG", journal, lastStage)
                        assertNull(journal.read(ExportWorkspace.PHOTO))
                        val firstStages = stageReceipts()
                        assertEquals(1, firstStages.size)
                        assertEquals(pngPicker.copy(phase = PendingExportPhase.PREPARING,
                            destination = png.toString()), firstStages.single().record)
                        assertEquals(firstStages.single().fingerprint,
                            requireNotNull(resolver.openInputStream(png)).use(::fingerprint))
                        witness.assertPng(resolver, png, fixture.storage.cacheDir, ANCHORS)
                        assertPngPrivacy(resolver, png)
                        assertNoStage()
                        assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })

                        chooseSizedExport(editor, ImageExportFormat.TIFF, size)
                        lateinit var tiffPicker: PendingExport
                        editor.deliverPngExport(alias) {
                            tiffPicker = pending(ImageExportFormat.TIFF, reopened)
                            assertEquals(PendingExportPhase.PICKING, tiffPicker.phase)
                            assertArrayEquals(sentinel, fixture.read(tiff))
                        }
                        awaitOutcome("Export failed: Export destination cannot overwrite the original.",
                            journal, lastStage)
                        failedTiff = pending(ImageExportFormat.TIFF, reopened)
                        assertEquals(tiffPicker.copy(phase = PendingExportPhase.RETRY,
                            destination = alias.toString()), failedTiff)
                        val failedStages = stageReceipts()
                        assertEquals(2, failedStages.size)
                        tiffStage = failedStages.last()
                        assertEquals(tiffPicker.copy(phase = PendingExportPhase.PREPARING,
                            destination = alias.toString()), tiffStage.record)
                        assertArrayEquals(sentinel, fixture.read(tiff))
                        assertNoStage()
                        assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
                        verifyNamed()
                        verifyOriginal()
                    }

                    // The retained recipe survives a cold Activity mount. This is not process death.
                    fixture.withEditor(compose) { editor ->
                        editor.waitText("Resume export")
                        assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
                        assertEquals(failedTiff, pending(ImageExportFormat.TIFF, reopened))
                        assertEquals(2, stageReceipts().size)
                        assertArrayEquals(sentinel, fixture.read(tiff))
                        verifyNamed()
                        awaitExposureReady(lastStage)
                        editor.expectTiffDestination()
                        compose.onNodeWithText("Retry export", substring = false)
                            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                        lateinit var retryPicker: PendingExport
                        editor.deliverPngExport(tiff) {
                            retryPicker = pending(ImageExportFormat.TIFF, reopened)
                            assertNotEquals(failedTiff.id, retryPicker.id)
                            assertEquals(failedTiff.copy(id = retryPicker.id, phase = PendingExportPhase.PICKING,
                                destination = null), retryPicker)
                            assertArrayEquals(sentinel, fixture.read(tiff))
                        }
                        awaitOutcome("Saved 1060 × 708 · 16-bit TIFF · Display P3", journal, lastStage)
                        assertNull(journal.read(ExportWorkspace.PHOTO))
                        val finishedStages = stageReceipts()
                        assertEquals(3, finishedStages.size)
                        val retried = finishedStages.last()
                        assertEquals(retryPicker.copy(phase = PendingExportPhase.PREPARING,
                            destination = tiff.toString()), retried.record)
                        assertEquals("Retry must freshly encode the same frozen bytes",
                            tiffStage.fingerprint, retried.fingerprint)
                        assertEquals(retried.fingerprint,
                            requireNotNull(resolver.openInputStream(tiff)).use(::fingerprint))
                        witness.assertTiff(resolver, tiff, ANCHORS)
                        assertP3IccAndPrivacy(resolver, tiff)
                        assertEquals(finishedStages.first().fingerprint,
                            requireNotNull(resolver.openInputStream(png)).use(::fingerprint))
                        assertNoStage()
                        assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
                        verifyNamed()
                        verifyOriginal()
                    }
                } finally {
                    fixture.onNativeExportStage = null
                }
            }
        } finally {
            check(originals.deleteRecursively())
        }
    }

    // Observe the existing first-import gate without another store read or UI idle wait.
    private fun awaitInitialSony(
        fixture: RegularDngWorkspace, source: Uri, identity: RegularPrecisionSource.Identity,
        openStartedAt: Long, pickerReturnedAt: Long, publicationAt: AtomicReference<Long?>
    ): NativeRegularState {
        var matched: NativeRegularState? = null
        val waitStartedAt = SystemClock.elapsedRealtime()
        var phase = "before native poll"
        var phaseAt = waitStartedAt
        var polls = 0
        var staleLoads = 0
        var lastCatalog: NativeWorkCatalog? = null
        var catalogAt: Long? = null
        var requestedRef: NativeWorkRef? = null
        var lastLoaded: NativeWorkLoaded? = null
        var loadedAt: Long? = null
        var loadedPoll = 0
        var nativeFailure: String? = null

        fun reached(next: String) {
            phase = next
            phaseAt = SystemClock.elapsedRealtime()
        }

        fun observation(outcome: String): String {
            val now = SystemClock.elapsedRealtime()
            val publication = publicationAt.get()
            val state = lastLoaded?.state
            val regular = state?.regular
            return "$outcome; now=$now openStarted=$openStartedAt pickerReturned=$pickerReturnedAt" +
                " pickerMs=${pickerReturnedAt - openStartedAt} waitStarted=$waitStartedAt" +
                " waitMs=${now - waitStartedAt} publicationAt=$publication" +
                " publicationMs=${publication?.minus(openStartedAt)}" +
                " phase=$phase phaseAt=$phaseAt polls=$polls staleLoads=$staleLoads" +
                " nativeFailure=$nativeFailure expectedUri=$source expectedIdentity=$identity" +
                " catalogAt=$catalogAt catalogRevision=${lastCatalog?.revision}" +
                " route=${lastCatalog?.route} active=${lastCatalog?.active} requestedRef=$requestedRef" +
                " lastLoadedAt=$loadedAt lastLoadedPoll=$loadedPoll lastLoadedRef=${lastLoaded?.ref}" +
                " stateId=${state?.id} stateMode=${state?.mode} regularPresent=${regular != null}" +
                " owner=${regular?.ownerId} sourceId=${regular?.sourceId}" +
                " sourceRevision=${regular?.sourceRevision} contentRevision=${regular?.contentRevision}" +
                " uri=${regular?.uri} identity=${regular?.precision} format=${regular?.precisionFormat}" +
                " loadedUriMatches=${regular?.let { it.uri == source }}" +
                " loadedIdentityMatches=${regular?.let { it.precision == identity }}" +
                " predicateMatched=${matched != null}"
        }

        try {
            compose.waitUntil(15_000) {
                polls += 1
                requestedRef = null
                nativeFailure = null
                val state = runBlocking {
                    reached("recover")
                    val catalog = when (val result = fixture.store.recover()) {
                        is NativeWorkResult.Ok -> result.value.also {
                            lastCatalog = it
                            catalogAt = SystemClock.elapsedRealtime()
                        }
                        is NativeWorkResult.Failed -> {
                            nativeFailure = "recover:${result.reason}"
                            error("Native work catalog could not be read: " + result.reason)
                        }
                    }
                    reached("recover returned")
                    requestedRef = catalog.active?.ref
                    val ref = requestedRef ?: return@runBlocking null
                    reached("load")
                    when (val result = fixture.store.load(ref)) {
                        is NativeWorkResult.Ok -> {
                            lastLoaded = result.value
                            loadedAt = SystemClock.elapsedRealtime()
                            loadedPoll = polls
                            reached("load returned")
                            result.value.state
                        }
                        is NativeWorkResult.Failed -> {
                            nativeFailure = "load:${result.reason}"
                            reached("load returned")
                            check(result.reason == NativeWorkFailure.STALE)
                            staleLoads += 1
                            null
                        }
                    }
                }
                reached("predicate")
                matched = state?.regular?.takeIf { it.uri == source && it.precision == identity }
                matched != null
            }
        } catch (failure: Throwable) {
            try {
                Log.i("GzArwInitialImport", observation("failed ${failure.javaClass.name}: ${failure.message}"))
                if (failure is ComposeTimeoutException) logInitialSonyThreads()
            } catch (diagnosticFailure: Throwable) {
                if (diagnosticFailure !== failure) {
                    try { failure.addSuppressed(diagnosticFailure) } catch (_: Throwable) {}
                }
            }
            throw failure
        }
        try {
            Log.i("GzArwInitialImport", observation("acknowledged"))
        } catch (_: Throwable) {
            // Diagnostic logging must not change a successful acknowledgement.
        }
        return requireNotNull(matched)
    }

    private fun logInitialSonyThreads() {
        val current = Thread.currentThread()
        val applicationPrefix = "com.greenezone.gzphotoeditor."
        val relevant = Thread.getAllStackTraces().entries.filter { (thread, frames) ->
            thread !== current && (thread.name.startsWith("DefaultDispatcher-worker") ||
                frames.any { it.className.startsWith(applicationPrefix) })
        }.sortedBy { (thread, frames) ->
            (if (frames.any { it.className.startsWith(applicationPrefix) }) "0" else "1") + thread.name
        }
        Log.i("GzArwInitialImport", "Thread snapshot: relevant=${relevant.size}; limit=12 threads/40 frames")
        relevant.take(12).forEach { (thread, frames) ->
            Log.i("GzArwInitialImport", "Thread ${thread.name} id=${thread.id} state=${thread.state}" +
                " frames=${frames.size} omitted=${(frames.size - 40).coerceAtLeast(0)}")
            frames.take(40).forEach { Log.i("GzArwInitialImport", "  at $it") }
        }
        // Java stacks cannot prove that no suspended preparation coroutine remains.
    }

    private fun chooseSizedExport(editor: RegularDngEditor, format: ImageExportFormat, size: ExportPixelSize) {
        editor.openMountedPhotoOption("Export resized 16-bit…")
        touchTag("regular-native-size-format-" + format.name)
        compose.onNodeWithTag("regular-native-size-format-" + format.name).assertIsSelected()
        val profile = if (format == ImageExportFormat.TIFF) "Display P3" else "sRGB"
        val choice = hasText(profile, substring = false) and hasClickAction() and hasAnyAncestor(isDialog())
        compose.onNode(choice).assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        compose.onNode(choice).assertIsSelected()
        touchTag("regular-batch-size-" + format.name)
        touchTag("regular-native-size-custom")
        compose.onNodeWithTag("regular-native-custom-width").performScrollTo()
            .performTextReplacement(size.width.toString())
        compose.onNodeWithTag("regular-native-custom-height").performScrollTo()
            .performTextReplacement(size.height.toString())
        val sizeLabel = "Output: " + size.width + " × " + size.height + " pixels"
        editor.waitText(sizeLabel)
        compose.onNodeWithText(sizeLabel).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("regular-batch-background-" + format.name).performScrollTo()
        touchTag("regular-batch-background-" + format.name)
        touchTag("regular-batch-background-" + format.name + "-BLACK")
        if (format == ImageExportFormat.TIFF) editor.expectTiffDestination()
        touchTag("regular-native-size-export")
    }

    private fun touchTag(tag: String) {
        compose.onNodeWithTag(tag).assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun awaitExposureReady(lastStage: AtomicReference<String>) {
        val exposure = compose.onNode(hasContentDescription("Adjust Exposure", substring = false) and isEnabled())
        try {
            compose.waitUntil(15_000) { exposure.isDisplayed() }
        } catch (timeout: ComposeTimeoutException) {
            timeout.addSuppressed(AssertionError("The restored Sony editor never exposed enabled Exposure; " +
                "last export stage=" + lastStage.get()))
            throw timeout
        }
        exposure.assertIsDisplayed().assertIsEnabled()
    }

    private fun awaitOutcome(label: String, journal: PendingExportJournal, lastStage: AtomicReference<String>) {
        val outcome = hasText(label, substring = true) or hasText("Export failed:", substring = true)
        try {
            compose.waitUntil(90_000) {
                val notices = compose.onAllNodes(outcome).fetchSemanticsNodes()
                    .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                    .map { it.text.lineSequence().first() }
                if (label in notices || (label + " • Original unchanged") in notices) return@waitUntil true
                if (notices.any { it.startsWith("Export failed:") }) {
                    throw AssertionError("Expected " + label + "; phase=" +
                        journal.read(ExportWorkspace.PHOTO)?.phase + "; last stage=" + lastStage.get() +
                        "; notices=" + notices)
                }
                false
            }
        } catch (timeout: ComposeTimeoutException) {
            timeout.addSuppressed(AssertionError("Expected " + label + "; phase=" +
                journal.read(ExportWorkspace.PHOTO)?.phase + "; last stage=" + lastStage.get()))
            throw timeout
        }
    }

    private fun stageFiles(fixture: RegularDngWorkspace): List<File> =
        fixture.storage.cacheDir.listFiles().orEmpty().filter {
            it.isFile && it.name.startsWith("gz-image-") && it.name.endsWith(".tmp")
        }

    private fun assertPngPrivacy(resolver: ContentResolver, uri: Uri) {
        DataInputStream(requireNotNull(resolver.openInputStream(uri)).buffered()).use { input ->
            assertEquals(0x89504e470d0a1a0aUL.toLong(), input.readLong())
            var srgbChunks = 0
            while (true) {
                val length = input.readInt()
                assertTrue(length in 0..131_072)
                val name = ByteArray(4).also(input::readFully).toString(Charsets.US_ASCII)
                assertFalse("Default output must not copy original metadata: " + name,
                    name in setOf("eXIf", "tEXt", "zTXt", "iTXt"))
                val data = ByteArray(length).also(input::readFully)
                if (name == "sRGB") {
                    srgbChunks++
                    assertArrayEquals("sRGB output keeps its declared perceptual intent", byteArrayOf(0), data)
                }
                input.readInt() // The independent RGB16 witness verifies every chunk CRC.
                if (name == "IEND") {
                    assertEquals(1, srgbChunks)
                    assertEquals(-1, input.read())
                    break
                }
            }
        }
    }

    private fun assertP3IccAndPrivacy(resolver: ContentResolver, uri: Uri) {
        requireNotNull(resolver.openFileDescriptor(uri, "r")).use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).use { input ->
                val channel = input.channel
                fun readAt(offset: Long, count: Int): ByteBuffer {
                    val bytes = ByteBuffer.allocate(count).order(ByteOrder.LITTLE_ENDIAN)
                    while (bytes.hasRemaining()) check(channel.read(bytes, offset + bytes.position()) > 0)
                    bytes.flip()
                    return bytes
                }
                val header = readAt(0, 10)
                assertEquals(0x4949, header.short.toInt())
                assertEquals(42, header.short.toInt())
                assertEquals(8, header.int)
                val count = header.short.toInt() and 0xffff
                assertEquals(16, count)
                val ifd = readAt(10, count * 12 + 4)
                val tags = mutableMapOf<Int, TiffField>()
                var icc: ByteArray? = null
                repeat(count) {
                    val tag = ifd.short.toInt() and 0xffff
                    val type = ifd.short.toInt() and 0xffff
                    val size = ifd.int
                    val offset = ifd.int
                    assertNull("Each TIFF field must be unique", tags.put(tag, TiffField(type, size, offset)))
                    if (tag == 34_675) {
                        assertEquals(7, type)
                        assertEquals(588, size)
                        icc = readAt(offset.toLong(), size).array()
                    }
                }
                assertEquals(0, ifd.int)
                fun assertShort(tag: Int, expected: Int) {
                    val field = tags.getValue(tag)
                    assertEquals("TIFF field " + tag + " is SHORT", 3, field.type)
                    assertEquals("TIFF field " + tag + " has one value", 1, field.count)
                    assertEquals("TIFF field " + tag + " keeps its declared value", expected, field.value)
                }
                assertShort(262, 2) // RGB photometric interpretation.
                assertShort(274, 1) // Top-left orientation; samples are already in delivery order.
                assertShort(277, 3) // Opaque RGB has exactly three samples.
                assertShort(284, 1) // Contiguous channel samples.
                val sampleFormat = tags.getValue(339)
                assertEquals(3, sampleFormat.type)
                assertEquals(3, sampleFormat.count)
                assertTrue("TIFF SampleFormat is an out-of-line SHORT array",
                    sampleFormat.value >= 10 + count * 12 + 4)
                assertTrue("TIFF SampleFormat payload stays within the file",
                    sampleFormat.value.toLong() + sampleFormat.count * 2 <= channel.size())
                val sampleFormats = readAt(sampleFormat.value.toLong(), sampleFormat.count * 2)
                repeat(3) { assertEquals(1, sampleFormats.short.toInt() and 0xffff) }
                assertFalse("Opaque RGB must not carry extra alpha samples", 338 in tags)
                assertTrue("Unselected source metadata must stay absent",
                    listOf(700, 33_723, 34_665, 34_853).none { it in tags })
                val profile = requireNotNull(icc)
                assertEquals(P3_ICC_SHA, profile.inputStream().use(::fingerprint).second)
                val fields = ByteBuffer.wrap(profile).order(ByteOrder.BIG_ENDIAN)
                assertEquals(profile.size, fields.getInt(0))
                assertEquals(0x04300000, fields.getInt(8))
                assertEquals("mntr", String(profile, 12, 4, Charsets.US_ASCII))
                assertEquals("RGB ", String(profile, 16, 4, Charsets.US_ASCII))
                assertEquals("XYZ ", String(profile, 20, 4, Charsets.US_ASCII))
                assertEquals("acsp", String(profile, 36, 4, Charsets.US_ASCII))
                assertEquals(1, fields.getInt(64))
                assertEquals(10, fields.getInt(128))
            }
        }
    }

    private fun fingerprint(input: InputStream): Pair<Long, String> {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var bytes = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
            bytes += count
        }
        return bytes to digest.digest().toHexString()
    }

    private data class StageReceipt(val record: PendingExport, val fingerprint: Pair<Long, String>)
    private data class TiffField(val type: Int, val count: Int, val value: Int)

    private companion object {
        const val ASSET = "raw_samples/sony_a7s_iii_raw_pixls_5417.arw"
        const val SOURCE_BYTES = 26_533_888L
        const val SOURCE_SHA = "876c7b74c957b6d8c7f9a1c285806d4a3f62269c1a3af070965bcc02fcf903f1"
        const val PROJECT = "Sony sized RAW"
        // Independently packed ICC.1 v4.3 D50 matrix/TRC Display P3 profile, not a production lookup.
        const val P3_ICC_SHA = "f8ca23ac787e3ea2da1a82b85d2c08c1da3999cb7a6a6eb57ef85116f631c436"

        // Independent #5417 raw neighborhoods, bilinear RGGB, calibration and linear-light
        // quarter-size sampling at (4*x+1.5, 4*y+1.5), then +0.50 EV and SDR quantization.
        // All 36 previous full-resolution channels match the reference. Float64 versus the
        // declared Float32 row boundaries yields the same 36 resized integers; tolerance is ±1.
        val ANCHORS = listOf(
            CanonCr2Rgb16Point(0, 0, intArrayOf(23887, 25154, 27585), intArrayOf(24118, 25113, 27360)),
            CanonCr2Rgb16Point(25, 25, intArrayOf(34752, 34721, 36100), intArrayOf(34747, 34722, 35980)),
            CanonCr2Rgb16Point(250, 250, intArrayOf(38739, 37494, 38251), intArrayOf(38521, 37537, 38205)),
            CanonCr2Rgb16Point(750, 500, intArrayOf(19163, 17794, 14894), intArrayOf(18928, 17842, 15209)),
            CanonCr2Rgb16Point(1049, 699, intArrayOf(7491, 6357, 4575), intArrayOf(7302, 6398, 4783)),
            CanonCr2Rgb16Point(1059, 707, intArrayOf(5504, 6107, 5729), intArrayOf(5615, 6088, 5753))
        )
    }
}
