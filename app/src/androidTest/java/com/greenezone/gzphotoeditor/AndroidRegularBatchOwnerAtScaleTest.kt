package com.greenezone.gzphotoeditor

import android.app.ActivityManager
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Debug
import android.os.SystemClock
import android.provider.MediaStore
import android.system.Os
import android.util.Log
import android.view.KeyEvent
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
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.AndroidRegularBatchRunnerTest.Fixture
import com.greenezone.gzphotoeditor.AndroidRegularBatchRunnerTest.MediaDocuments
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportPlacement
import com.greenezone.gzphotoeditor.editor.ExportPixelSize
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.GeometryMath
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16Reader
import com.greenezone.gzphotoeditor.editor.PrecisionWorkingProfiles
import com.greenezone.gzphotoeditor.editor.SocialPreset
import com.greenezone.gzphotoeditor.editor.RegularBatchExport
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Failure
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.JobStatus
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Phase
import com.greenezone.gzphotoeditor.editor.RegularBatchExportCodec
import com.greenezone.gzphotoeditor.editor.RegularBatchExportStore
import com.greenezone.gzphotoeditor.editor.RegularCatalog
import com.greenezone.gzphotoeditor.editor.RegularCatalogStore
import com.greenezone.gzphotoeditor.editor.RegularCatalogXmp
import com.greenezone.gzphotoeditor.editor.RegularJpegRights
import com.greenezone.gzphotoeditor.editor.RegularJpegXmp
import com.greenezone.gzphotoeditor.ui.LocalRegularBatchRunnerFactory
import com.greenezone.gzphotoeditor.ui.NativeBatchFileIdentity
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import com.greenezone.gzphotoeditor.ui.RegularBatchCreatePreflight
import com.greenezone.gzphotoeditor.ui.RegularBatchDocuments
import com.greenezone.gzphotoeditor.ui.RegularBatchRunner
import com.greenezone.gzphotoeditor.ui.nativeBatchFileIdentity
import com.greenezone.gzphotoeditor.ui.openDistinctNativeBatchReadback
import com.greenezone.gzphotoeditor.ui.openEmptyNativePng16BatchDestination
import com.greenezone.gzphotoeditor.ui.RegularCatalogPanelTags as Tags
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.text.Normalizer
import java.text.NumberFormat
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.concurrent.thread
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.xml.sax.SAXException

@RunWith(AndroidJUnit4::class)
@LargeTest
class AndroidRegularBatchOwnerAtScaleTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun catalogSelectsOneHundredAndResumesTwoHundredExportsAfterStoragePause() = runBlocking {
        Fixture().use { fixture ->
            val inputs = fixture.catalog(101)
            val id = UUID.randomUUID()
            val baseline = snapshot(fixture.catalogStore)
            val excluded = requireNotNull(baseline.catalog.item(inputs.targets.last().itemId))
            val flagged = baseline.catalog.updateItem(excluded.id, excluded.version,
                excluded.metadata.copy(flag = RegularCatalog.Flag.PICKED)) as RegularCatalog.Update.Accepted
            val smart = flagged.catalog.createSmartCollection(id, "100 selected photos",
                RegularCatalog.SmartRule(flag = RegularCatalog.Flag.UNFLAGGED)) as RegularCatalog.Update.Accepted
            assertTrue(fixture.catalogStore.commit(baseline.identity, smart.catalog) is RegularCatalogStore.Result.Ok)
            val exactCatalog = snapshot(fixture.catalogStore)
            val included = exactCatalog.catalog.query(RegularCatalog.Query(collectionId = id))
            assertEquals(100, included.size)
            assertEquals(101, exactCatalog.catalog.sourceCount)
            assertTrue(included.none { it.id == excluded.id })

            val docs = MediaDocuments(fixture)
            val lowSpace = AtomicBoolean(true)
            val makeRunner: (Context) -> RegularBatchRunner = { context ->
                RegularBatchRunner(context, docs) { path ->
                    if (lowSpace.get() && docs.writeCalls >= 2) 0L else path.usableSpace
                }
            }
            val tree = Uri.parse("content://media/tree/batch")
            val blockedSource = inputs.targets.indexOfFirst { it.itemId == included[1].id }
            check(blockedSource >= 0)
            // If preparation reads the next changed source instead of respecting the storage pause,
            // it will report SOURCE_CHANGED rather than a retryable storage failure.
            fixture.replace(inputs.uris[blockedSource], inputs.sourceBytes.last())
            val paused = ActivityScenario.launch(MainActivity::class.java).use { host ->
                val picker = FolderPicker()
                mount(host, fixture, picker, makeRunner)
                openBatch(id)
                tap("PNG + JPEG")
                await("Original size · 0 selected · 0 files")
                tap("Select all shown")
                await("Original size · 100 selected · 200 files")
                tap("Choose output folder…")
                deliver(picker, null)
                assertNull(makeRunner(fixture.storage).active())
                assertEquals(0, docs.createCalls)

                tap("Choose output folder…")
                deliver(picker, tree)
                await("2 of 200 verified", 90_000)
                await("Retry storage and resume").assertIsDisplayed().assertIsEnabled()
                requireNotNull(makeRunner(fixture.storage).active()).job.also {
                    checkpoint("paused after two actual publications")
                }
            }
            assertEquals(2, docs.writeCalls)
            assertEquals(2, docs.createCalls)
            assertEquals(1, docs.scopeClaims)
            assertTrue(paused.awaitingStorage)
            val firstOutputs = paused.items.first().outputs
            assertTrue(firstOutputs.all { it.phase == Phase.VERIFIED && it.publication != null })
            assertEquals(included.map { it.id }, paused.items.map { it.id })
            val stopped = paused.items[1].outputs.first()
            assertEquals(Phase.FAILED, stopped.phase)
            assertEquals(Failure.LOW_STORAGE, stopped.failure)
            assertTrue(stopped.attempts.isEmpty())
            assertNull(stopped.stage)
            assertTrue(paused.items.drop(1).flatMap { it.outputs }.filterNot { it == stopped }.all {
                it.phase == Phase.PLANNED && it.attempts.isEmpty() && it.stage == null
            })
            fixture.replace(inputs.uris[blockedSource], inputs.sourceBytes[blockedSource])

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                val picker = FolderPicker()
                mount(host, fixture, picker, makeRunner)
                openBatch(id)
                await("2 of 200 verified")
                await("Retry storage and resume").assertIsDisplayed().assertIsEnabled()
                assertEquals(paused.snapshot, requireNotNull(makeRunner(fixture.storage).active()).job.snapshot)
                assertEquals(2, docs.writeCalls)
                assertEquals(2, docs.createCalls)
                lowSpace.set(false)
                checkpoint("fresh Activity resumed the existing saved batch")
                tap("Retry storage and resume")
                await("200 of 200 verified", 960_000).assertIsDisplayed()
                checkpoint("all 200 outputs verified")
            }

            val completed = requireNotNull(makeRunner(fixture.storage).active()).job
            assertEquals(paused.jobId, completed.jobId)
            assertTrue(RegularBatchRunner.complete(completed))
            assertEquals(firstOutputs, completed.items.first().outputs)
            assertEquals(included.map { it.id }, completed.items.map { it.id })
            assertEquals(200, docs.createCalls)
            assertEquals(200, docs.writeCalls)
            assertEquals(1, docs.scopeClaims)
            val published = mutableSetOf<Uri>()
            val names = mutableSetOf<String>()
            for ((index, frozen) in completed.items.withIndex()) {
                val item = included[index]
                assertEquals(item.version, frozen.version)
                assertEquals(item.head.id, frozen.revisionId)
                assertEquals(item.head.recipe, frozen.recipe)
                assertEquals(exactCatalog.catalog.sourceAsset(item.sourceAssetId), frozen.source)
                assertEquals(listOf(ImageExportFormat.PNG, ImageExportFormat.JPEG),
                    frozen.outputs.map { it.plan.settings.format })
                for (output in frozen.outputs) {
                    assertEquals(Phase.VERIFIED, output.phase)
                    assertEquals(1, output.attempts.size)
                    assertTrue(names.add(output.plan.fileName))
                    val proof = requireNotNull(output.publication)
                    assertEquals(tree.toString(), proof.destination.scopeUri)
                    val uri = Uri.parse(proof.destination.uri)
                    assertTrue(published.add(uri))
                    assertEquals(docs.created.getValue(output.plan.id), uri)
                    val bytes = fixture.read(uri)
                    assertEquals(RegularBatchExport.Bytes(sha256(bytes), bytes.size.toLong()), proof.independentlyRead)
                    val header = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, header)
                    assertEquals(3, header.outWidth)
                    assertEquals(2, header.outHeight)
                    assertEquals(output.plan.mime, header.outMimeType)
                }
            }
            assertEquals(200, published.size)
            assertEquals(200, names.size)
            assertEquals(exactCatalog.identity, snapshot(fixture.catalogStore).identity)
            inputs.uris.forEachIndexed { index, uri ->
                assertArrayEquals("Original source $index", inputs.sourceBytes[index], fixture.read(uri))
            }
        }
    }

    @Test fun originalSizeBatchReportsPhotoScaleWriteAndReadback() = runBlocking {
        val width = 3000
        val height = 2000
        val sourceCount = 3
        val formats = listOf(ImageExportFormat.PNG, ImageExportFormat.JPEG)
        val outputCount = sourceCount * formats.size
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val providerRoot = File(context.filesDir, "regular-hdr-v1")
        check(providerRoot.mkdirs() || providerRoot.isDirectory)
        val folder = Files.createTempDirectory(providerRoot.toPath(), "catalog-batch-photo-scale-").toFile()
        try {
            Fixture().use { fixture ->
                val authority = context.packageName + ".hdrmerge"
                val tree = Uri.parse("content://$authority/tree/photo-scale")
                val destinationFolder = File(folder, "deliveries").apply { check(mkdir()) }
                val existingText = "Existing unrelated file"
                val existing = File(destinationFolder, "existing.txt").apply { writeText(existingText) }

                val sources = List(sourceCount) { index ->
                    val file = File(folder, "landscape-$index.jpg")
                    writeBatchLandscapeJpeg(file, width, height, index)
                    val uri = FileProvider.getUriForFile(context, authority, file)
                    val bytes = measurePhotoScaleBytes(fixture.resolver, uri)
                    RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(), bytes.sha256, bytes.length)
                }
                assertEquals(sourceCount, sources.map { it.sha256 }.toSet().size)
                val sourceIndexById = sources.withIndex().associate { it.value.id to it.index }
                val recipe = EditDocument(grade = Grade(exposure = -.5f))
                val catalog = sources.foldIndexed(RegularCatalog.empty()) { index, model, source ->
                    (model.importOriginal(source, UUID.randomUUID(), UUID.randomUUID(),
                        "Landscape ${index + 1}", recipe) as RegularCatalog.Update.Accepted).catalog
                }
                assertTrue(fixture.catalogStore.commit(null, catalog) is RegularCatalogStore.Result.Ok)
                val exactCatalog = snapshot(fixture.catalogStore)

                val documents = PhotoScaleBatchDocuments(context, authority, tree, destinationFolder)
                val makeRunner: (Context) -> RegularBatchRunner = { RegularBatchRunner(it, documents) }
                val memory = PhotoScaleMemorySamples()
                ActivityScenario.launch(MainActivity::class.java).use { host ->
                    val picker = FolderPicker()
                    mount(host, fixture, picker, makeRunner)
                    openBatch()
                    tap("PNG + JPEG")
                    tap("Select all shown")
                    await("Original size · $sourceCount selected · $outputCount files").assertIsDisplayed()
                    tap("Choose output folder…")

                    val baseline = memory.read()
                    val sampler = thread(name = "catalog-batch-memory", isDaemon = true) {
                        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                        try {
                            while (true) {
                                Thread.sleep(500)
                                memory.sample()
                            }
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                        }
                    }
                    val start = SystemClock.elapsedRealtimeNanos()
                    var reachedVerified = false
                    try {
                        deliver(picker, tree)
                        // Bound this observation without adding a product throughput target.
                        await("$outputCount of $outputCount verified", 120_000).assertIsDisplayed()
                        reachedVerified = true
                    } finally {
                        val end = SystemClock.elapsedRealtimeNanos()
                        val elapsedMs = (end - start) / 1_000_000L
                        sampler.interrupt()
                        sampler.join()
                        val finalReading = memory.read()
                        checkpoint("photo-size api=${Build.VERSION.SDK_INT} sourcePixels=${width}x$height " +
                            "sources=$sourceCount outputsPlanned=$outputCount verifiedUi=$reachedVerified " +
                            "sourceBytes=${sources.sumOf { it.byteLength }} elapsedMs=$elapsedMs " +
                            "runtimeMaxHeapBytes=${Runtime.getRuntime().maxMemory()} " +
                            "baseline=$baseline final=$finalReading ${memory.inFlightReceipt(start, end)}")
                    }
                }

                val completed = requireNotNull(makeRunner(fixture.storage).active()).job
                assertTrue(RegularBatchRunner.complete(completed))
                val expectedItems = exactCatalog.catalog.query()
                assertEquals(expectedItems.map { it.id }, completed.items.map { it.id })
                assertEquals(outputCount, documents.deliveries.size)
                val destinationUris = hashSetOf<Uri>()
                val outputNames = hashSetOf<String>()
                val outputHashes = hashSetOf<String>()
                var outputBytes = 0L
                for ((index, frozen) in completed.items.withIndex()) {
                    val expected = expectedItems[index]
                    assertEquals(expected.version, frozen.version)
                    assertEquals(expected.head.id, frozen.revisionId)
                    assertEquals(expected.head.recipe, frozen.recipe)
                    assertEquals(exactCatalog.catalog.sourceAsset(expected.sourceAssetId), frozen.source)
                    assertEquals(formats, frozen.outputs.map { it.plan.settings.format })
                    for (output in frozen.outputs) {
                        assertEquals(Phase.VERIFIED, output.phase)
                        assertEquals(1, output.attempts.size)
                        assertEquals(RegularBatchExport.StagePixelSize(width, height), output.stage?.pixelSize)
                        val delivery = documents.deliveries.getValue(output.plan.id)
                        val proof = requireNotNull(output.publication)
                        assertEquals(delivery.destination, proof.destination)
                        val uri = Uri.parse(proof.destination.uri)
                        assertTrue(destinationUris.add(uri))
                        assertTrue(outputNames.add(output.plan.fileName))
                        val read = measurePhotoScaleBytes(fixture.resolver, uri)
                        assertEquals(read, proof.independentlyRead)
                        assertTrue(outputHashes.add(read.sha256))
                        outputBytes += read.length
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        requireNotNull(fixture.resolver.openInputStream(uri)).use {
                            BitmapFactory.decodeStream(it, null, bounds)
                        }
                        assertEquals(width, bounds.outWidth)
                        assertEquals(height, bounds.outHeight)
                        assertEquals(output.plan.mime, bounds.outMimeType)
                        val previewOptions = BitmapFactory.Options().apply { inSampleSize = 16 }
                        val preview = requireNotNull(fixture.resolver.openInputStream(uri)).use {
                            requireNotNull(BitmapFactory.decodeStream(it, null, previewOptions))
                        }
                        try {
                            assertPhotoScaleMarker(preview, sourceIndexById.getValue(frozen.source.id),
                                output.plan.settings.format)
                        } finally {
                            preview.recycle()
                        }
                        checkpoint("photo-size item=${index + 1} format=${output.plan.settings.format} " +
                            "bytes=${read.length} copyMs=${requireNotNull(delivery.copyNanos) / 1_000_000.0} " +
                            "readbackMs=${requireNotNull(delivery.readbackNanos) / 1_000_000.0}")
                    }
                }
                assertEquals(outputCount, destinationUris.size)
                assertEquals(outputNames + existing.name, requireNotNull(destinationFolder.list()).toSet())
                assertEquals(existingText, existing.readText())
                assertEquals(exactCatalog.identity, snapshot(fixture.catalogStore).identity)
                for ((index, source) in sources.withIndex()) {
                    assertEquals("Original source $index", RegularBatchExport.Bytes(source.sha256, source.byteLength),
                        measurePhotoScaleBytes(fixture.resolver, Uri.parse(source.uri)))
                }
                checkpoint("photo-size verifiedOutputs=$outputCount outputBytes=$outputBytes overwrites=0 " +
                    "sourceHashes=${sources.joinToString(",") { it.sha256 }}")
            }
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun catalogSelectsOneHundredNativePairsAndResumesAfterStoragePause() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val providerRoot = File(context.filesDir, "regular-hdr-v1")
        check(providerRoot.mkdirs() || providerRoot.isDirectory)
        val folder = Files.createTempDirectory(providerRoot.toPath(), "catalog-batch-native-scale-").toFile()
        try {
            Fixture().use { fixture ->
                val sourceCount = 100
                val outputCount = sourceCount * 2
                val authority = context.packageName + ".hdrmerge"
                val destinationFolder = Uri.parse("content://$authority/tree/native-scale")
                fun uri(file: File) = FileProvider.getUriForFile(context, authority, file)
                val alphas = List(sourceCount) { 0x8123 + it }
                val sources = alphas.mapIndexed { index, alpha ->
                    val bytes = batchRgba16Fixture(alpha)
                    val file = File(folder, "original-$index.png").apply { writeBytes(bytes) }
                    RegularCatalog.SourceAsset(UUID.randomUUID(), uri(file).toString(), sha256(bytes), bytes.size.toLong(),
                        png16Srgb = RegularCatalog.Png16Srgb(3, 2))
                }
                assertEquals(sourceCount, sources.map { it.sha256 }.toSet().size)
                val originalIdentities = sources.map { source ->
                    requireNotNull(fixture.resolver.openFileDescriptor(Uri.parse(source.uri), "r")).use {
                        nativeBatchFileIdentity(Os.fstat(it.fileDescriptor))
                    }
                }
                val originalSet = originalIdentities.toSet()
                assertEquals(sourceCount, originalSet.size)
                val names = List(sourceCount) { "Native scale $it" }
                val indexByStem = names.withIndex().associate { (index, name) -> name to index }
                val itemIds = List(sourceCount) { UUID.randomUUID() }
                val indexById = itemIds.withIndex().associate { (index, id) -> id to index }
                val recipe = EditDocument(grade = Grade(exposure = -1f))
                val catalog = sources.foldIndexed(RegularCatalog.empty()) { index, model, source ->
                    (model.importOriginal(source, itemIds[index], UUID.randomUUID(), names[index], recipe)
                        as RegularCatalog.Update.Accepted).catalog
                }
                assertTrue(fixture.catalogStore.commit(null, catalog) is RegularCatalogStore.Result.Ok)
                val exactCatalog = snapshot(fixture.catalogStore)
                val expectedItems = exactCatalog.catalog.query()

                val written = AtomicInteger()
                val readBack = AtomicInteger()
                val created = ConcurrentHashMap<UUID, Uri>()
                val ownerByDestination = ConcurrentHashMap<Uri, NativeBatchFileIdentity>()
                val lowSpace = AtomicBoolean(true)
                fun observeOriginals(
                    uri: Uri, originals: Set<NativeBatchFileIdentity>, counter: AtomicInteger
                ) {
                    assertEquals(sourceCount, originals.size)
                    assertTrue(ownerByDestination.getValue(uri) in originals)
                    assertTrue(originalIdentities.first() in originals)
                    assertTrue(originalIdentities.last() in originals)
                    val boundary = counter.incrementAndGet()
                    if (boundary == 1 || boundary == 3 || boundary == outputCount) {
                        assertEquals(originalSet, originals)
                    }
                }

                val documents = object : RegularBatchDocuments {
                    override fun persistScope(tree: Uri) = requireScope(tree)
                    override fun requireScope(tree: Uri) { check(tree == destinationFolder) }

                    override fun create(
                        plan: RegularBatchExport.OutputPlan, beforeCreate: () -> Unit
                    ): RegularBatchExport.Destination {
                        requireScope(Uri.parse(plan.scopeUri))
                        val index = indexByStem.getValue(plan.stem)
                        beforeCreate()
                        val output = File(folder, plan.fileName).apply { check(createNewFile()) }
                        val target = uri(output)
                        check(created.put(plan.id, target) == null)
                        check(ownerByDestination.put(target, originalIdentities[index]) == null)
                        return RegularBatchExport.Destination(plan.scopeUri, target.toString(),
                            "$authority:${plan.fileName}")
                    }

                    override fun write(target: RegularBatchExport.Destination): OutputStream =
                        error("Native pairs require a protected destination descriptor.")

                    override fun read(target: RegularBatchExport.Destination): InputStream =
                        error("Native pairs require a protected readback descriptor.")

                    override fun writeNativePng16(
                        target: RegularBatchExport.Destination, originals: Set<NativeBatchFileIdentity>
                    ): OutputStream {
                        val uri = Uri.parse(target.uri)
                        observeOriginals(uri, originals, written)
                        return openEmptyNativePng16BatchDestination(fixture.resolver, uri, originals)
                    }

                    override fun readNativeDelivery(
                        target: RegularBatchExport.Destination, originals: Set<NativeBatchFileIdentity>
                    ): InputStream {
                        val uri = Uri.parse(target.uri)
                        observeOriginals(uri, originals, readBack)
                        return openDistinctNativeBatchReadback(fixture.resolver, uri, originals)
                    }
                }
                val makeRunner: (Context) -> RegularBatchRunner = { storage ->
                    RegularBatchRunner(storage, documents) { path ->
                        if (lowSpace.get() && written.get() >= 2) 0L else path.usableSpace
                    }
                }

                val (paused, pauseMs) = ActivityScenario.launch(MainActivity::class.java).use { host ->
                    val picker = FolderPicker()
                    mount(host, fixture, picker, makeRunner)
                    openBatch()
                    tap("Select all shown")
                    val pair = await("16-bit Display P3 PNG + TIFF")
                    if (!pair.isDisplayed()) pair.performScrollTo()
                    pair.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    await("Original size · 100 selected · 200 files").assertIsDisplayed()
                    tap("Choose output folder…")
                    val start = SystemClock.elapsedRealtime()
                    deliver(picker, destinationFolder)
                    await("2 of 200 verified", 90_000).assertIsDisplayed()
                    await("Retry storage and resume").assertIsEnabled()
                    requireNotNull(makeRunner(fixture.storage).active()).job to
                        (SystemClock.elapsedRealtime() - start)
                }
                assertEquals(2, created.size)
                assertEquals(2, written.get())
                assertEquals(2, readBack.get())
                val firstOutputs = paused.items.first().outputs
                assertTrue(firstOutputs.all { it.phase == Phase.VERIFIED && it.publication != null })
                assertTrue(paused.awaitingStorage)
                val stopped = paused.items[1].outputs.first()
                assertEquals(Phase.FAILED, stopped.phase)
                assertEquals(Failure.LOW_STORAGE, stopped.failure)
                assertNull(stopped.stage)
                assertTrue(stopped.attempts.isEmpty())
                assertTrue(paused.items.drop(1).flatMap { it.outputs }.filterNot { it == stopped }.all {
                    it.phase == Phase.PLANNED && it.stage == null && it.attempts.isEmpty()
                })

                val resumeMs = ActivityScenario.launch(MainActivity::class.java).use { host ->
                    val picker = FolderPicker()
                    mount(host, fixture, picker, makeRunner)
                    openBatch()
                    await("2 of 200 verified").assertIsDisplayed()
                    await("Retry storage and resume").assertIsDisplayed().assertIsEnabled()
                    assertEquals(paused.snapshot, requireNotNull(makeRunner(fixture.storage).active()).job.snapshot)
                    assertEquals(2, created.size)
                    lowSpace.set(false)
                    val start = SystemClock.elapsedRealtime()
                    tap("Retry storage and resume")
                    await("200 of 200 verified", 960_000).assertIsDisplayed()
                    SystemClock.elapsedRealtime() - start
                }

                val completed = requireNotNull(makeRunner(fixture.storage).active()).job
                assertEquals(paused.jobId, completed.jobId)
                assertEquals(firstOutputs, completed.items.first().outputs)
                assertEquals(expectedItems.map { it.id }, completed.items.map { it.id })
                assertTrue(RegularBatchRunner.complete(completed))
                assertEquals(outputCount, created.size)
                assertEquals(outputCount, written.get())
                assertEquals(outputCount, readBack.get())
                val deliveries = mutableSetOf<Uri>()
                val filenames = mutableSetOf<String>()
                for ((index, frozen) in completed.items.withIndex()) {
                    val expected = expectedItems[index]
                    val sourceIndex = indexById.getValue(expected.id)
                    assertEquals(expected.head.id, frozen.revisionId)
                    assertEquals(expected.head.recipe, frozen.recipe)
                    assertEquals(sources[sourceIndex], frozen.source)
                    val (png, tiff) = frozen.outputs
                    assertEquals(ImageExportFormat.PNG, png.plan.settings.format)
                    assertTrue(png.plan.nativePng16 && png.plan.displayP3Png)
                    assertEquals(ImageExportFormat.TIFF, tiff.plan.settings.format)
                    assertEquals(PrecisionTiff16.ColorSpace.DISPLAY_P3, tiff.plan.nativeTiff16Profile)
                    for (output in frozen.outputs) {
                        assertEquals(Phase.VERIFIED, output.phase)
                        assertEquals(1, output.attempts.size)
                        assertEquals(RegularBatchExport.StagePixelSize(3, 2), output.stage?.pixelSize)
                        assertTrue(filenames.add(output.plan.fileName))
                        val publication = requireNotNull(output.publication)
                        val target = Uri.parse(publication.destination.uri)
                        assertEquals(destinationFolder.toString(), publication.destination.scopeUri)
                        assertTrue(deliveries.add(target))
                        assertEquals(created.getValue(output.plan.id), target)
                        val bytes = fixture.read(target)
                        assertEquals(RegularBatchExport.Bytes(sha256(bytes), bytes.size.toLong()),
                            publication.independentlyRead)
                        val alpha = alphas[sourceIndex]
                        if (output == png) assertNativeBatchPng16Delivery(bytes, displayP3 = true, bayerDng = false,
                            firstAlpha = alpha)
                        else assertNativeBatchTiff16Delivery(bytes, firstAlpha = alpha)
                    }
                }
                assertEquals(outputCount, deliveries.size)
                assertEquals(outputCount, filenames.size)
                assertEquals(exactCatalog.identity, snapshot(fixture.catalogStore).identity)
                sources.forEachIndexed { index, source ->
                    assertArrayEquals("Native original $index", batchRgba16Fixture(alphas[index]),
                        fixture.read(Uri.parse(source.uri)))
                }
                checkpoint("native pair scale sourceCount=$sourceCount outputCount=$outputCount " +
                    "sourcePixels=3x2 pauseMs=$pauseMs resumeMs=$resumeMs writeChecks=${written.get()} " +
                    "readbackChecks=${readBack.get()} protectedIdentitiesPerCheck=$sourceCount")
            }
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun resumeOneFrozenOutputThenColdResumeRestWithoutDuplicateWrites() = runBlocking {
        Fixture().use { fixture ->
            val inputs = fixture.catalog(2)
            val originalCatalog = snapshot(fixture.catalogStore)
            val documents = MediaDocuments(fixture)
            val makeRunner: (Context) -> RegularBatchRunner = { context -> RegularBatchRunner(context, documents) }
            val tree = Uri.parse("content://media/tree/batch")
            val runner = makeRunner(fixture.storage)
            // The app can close after enqueue publishes the exact job and before any output begins.
            val frozen = runner.start(fixture.catalogStore, inputs.targets, tree,
                listOf(ImageExportFormat.PNG, ImageExportFormat.JPEG)).job
            val plans = frozen.items.flatMap { it.outputs }
            assertEquals(4, plans.size)
            val target = frozen.items[1].outputs.single { it.plan.settings.format == ImageExportFormat.PNG }
            assertEquals(0, documents.createCalls)
            assertEquals(0, documents.writeCalls)

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                val picker = FolderPicker()
                mount(host, fixture, picker, makeRunner)
                openBatch()
                await("0 of 4 verified").assertIsDisplayed()
                val resumeTag = "regular-batch-resume-output-${target.plan.id}"
                compose.onNodeWithTag("regular-batch-outputs").performScrollToKey(target.plan.id)
                touchTag(resumeTag)
                await("1 of 4 verified").assertIsDisplayed()
                assertNull(picker.pending)
            }

            val partial = requireNotNull(runner.active()).job
            val selected = requireNotNull(partial.output(target.plan.id))
            assertEquals(frozen.jobId, partial.jobId)
            assertEquals(Phase.VERIFIED, selected.phase)
            assertEquals(1, documents.createCalls)
            assertEquals(1, documents.writeCalls)
            assertEquals(setOf(target.plan.id), documents.created.keys)
            assertEquals(1, selected.attempts.size)
            for (other in plans.filterNot { it.plan.id == target.plan.id }) {
                assertEquals(other, partial.output(other.plan.id))
            }

            val receipt = requireNotNull(selected.publication)
            val destination = Uri.parse(receipt.destination.uri)
            val exported = fixture.read(destination)
            assertEquals(RegularBatchExport.Bytes(sha256(exported), exported.size.toLong()), receipt.independentlyRead)
            val pixels = requireNotNull(BitmapFactory.decodeByteArray(exported, 0, exported.size))
            try {
                assertEquals(3, pixels.width)
                assertEquals(2, pixels.height)
                val actual = IntArray(6)
                pixels.getPixels(actual, 0, 3, 0, 0, 3, 2)
                // The independent PNG fixture for the second photo uses a red seed of 21.
                val expected = IntArray(6) { index ->
                    val red = 21 + 3 * index
                    Color.rgb(red, red + 24, red + 53)
                }
                assertArrayEquals(expected, actual)
            } finally {
                pixels.recycle()
            }

            ActivityScenario.launch(MainActivity::class.java).use { fresh ->
                mount(fresh, fixture, FolderPicker(), makeRunner)
                openBatch()
                await("1 of 4 verified").assertIsDisplayed()
                assertEquals(partial.snapshot, requireNotNull(runner.active()).job.snapshot)
                tap("Resume batch")
                await("4 of 4 verified", 60_000).assertIsDisplayed()
            }
            val complete = requireNotNull(runner.active()).job
            assertTrue(RegularBatchRunner.complete(complete))
            assertEquals(selected, complete.output(target.plan.id))
            assertEquals(4, documents.createCalls)
            assertEquals(4, documents.writeCalls)
            assertEquals(4, documents.created.values.toSet().size)
            assertEquals(1, documents.scopeClaims)
            assertArrayEquals(exported, fixture.read(destination))
            assertEquals(originalCatalog.identity, snapshot(fixture.catalogStore).identity)
            for ((index, uri) in inputs.uris.withIndex()) {
                assertArrayEquals(inputs.sourceBytes[index], fixture.read(uri))
            }
        }
    }

    @Test fun skipsOneFailedPreparationAndFinishesTheSavedBatchAfterReopen() = runBlocking {
        Fixture().use { fixture ->
            val inputs = fixture.catalog(3)
            val originalCatalog = snapshot(fixture.catalogStore)
            val documents = MediaDocuments(fixture)
            val makeRunner: (Context) -> RegularBatchRunner = { context -> RegularBatchRunner(context, documents) }
            val runner = makeRunner(fixture.storage)
            val tree = Uri.parse("content://media/tree/batch")
            val frozen = runner.start(fixture.catalogStore, inputs.targets, tree, listOf(ImageExportFormat.PNG)).job
            val plans = inputs.uris.map { uri ->
                frozen.items.single { it.source.uri == uri.toString() }.outputs.single().plan
            }
            val verifiedId = plans[0].id
            val failedId = plans[1].id
            val waitingId = plans[2].id
            val first = runner.runOutput(frozen.jobId, verifiedId) {}.job
            val verified = requireNotNull(first.output(verifiedId))
            val verifiedReceipt = requireNotNull(verified.publication)
            val verifiedUri = Uri.parse(verifiedReceipt.destination.uri)
            val verifiedBytes = fixture.read(verifiedUri)
            val changedBytes = inputs.sourceBytes[2]
            assertNotEquals(sha256(inputs.sourceBytes[1]), sha256(changedBytes))

            fixture.replace(inputs.uris[1], changedBytes)
            val failedJob = runner.runOutput(frozen.jobId, failedId) {}.job
            assertArrayEquals(changedBytes, fixture.read(inputs.uris[1]))
            val failed = requireNotNull(failedJob.output(failedId))
            val waiting = requireNotNull(failedJob.output(waitingId))
            assertEquals(Phase.FAILED, failed.phase)
            assertEquals(Failure.SOURCE_CHANGED, failed.failure)
            assertNull(failed.stage)
            assertTrue(failed.attempts.isEmpty())
            assertNull(failed.publication)
            assertEquals(Phase.PLANNED, waiting.phase)
            assertEquals(verified, failedJob.output(verifiedId))
            assertEquals(failedJob.snapshot, assertBatchJournalVersion(fixture, failedJob.jobId, 3).snapshot)
            val expected = failedJob.snapshot.copy(
                revision = failedJob.revision + 1,
                items = failedJob.items.map { item ->
                    item.copy(outputs = item.outputs.map { output ->
                        if (output.plan.id == failedId) output.copy(phase = Phase.SKIPPED) else output
                    })
                }
            )

            fun providerCalls() = listOf(documents.scopeClaims, documents.createCalls, documents.writeCalls, documents.readCalls)
            val callsBeforeSkip = providerCalls()
            assertEquals(listOf(1, 1, 1, 1), callsBeforeSkip)
            val stale = runCatching { runner.skipFailedPreparation(failedJob.jobId, first.revision, failedId) }.exceptionOrNull()
            assertTrue(stale is IOException)
            val store = RegularBatchExportStore(fixture.storage, failedJob.jobId)
            val stored = (store.load() as RegularBatchExportStore.Result.Ok).snapshot
            val compound = RegularBatchExport.adopt(expected.copy(items = expected.items.map { item ->
                item.copy(outputs = item.outputs.map { output ->
                    if (output.plan.id == waitingId) output.copy(phase = Phase.FAILED, failure = Failure.SOURCE_UNAVAILABLE)
                    else output
                })
            }))
            val refused = store.commit(stored.identity, compound)
            assertEquals(RegularBatchExportStore.Failure.INVALID_SUCCESSOR,
                (refused as RegularBatchExportStore.Result.Failed).reason)
            assertEquals(failedJob.snapshot, requireNotNull(runner.active()).job.snapshot)
            assertEquals(callsBeforeSkip, providerCalls())

            try {
                ActivityScenario.launch(MainActivity::class.java).use { host ->
                    val picker = FolderPicker()
                    mount(host, fixture, picker, makeRunner)
                    openBatch()
                    await("1 of 3 verified").assertIsDisplayed()
                    compose.onNodeWithTag("regular-batch-outputs").performScrollToKey(failedId)
                    await("Source changed since it was cataloged").assertIsDisplayed()
                    await("No file was created for this output.").performScrollTo().assertIsDisplayed()
                    touchTag("regular-batch-skip-output-$failedId")
                    await("1 of 3 verified · 1 skipped").assertIsDisplayed()
                    await("Skipped · Source changed since it was cataloged").assertIsDisplayed()
                    assertNull(picker.pending)
                    assertEquals(expected, assertBatchJournalVersion(fixture, failedJob.jobId, 27).snapshot)
                    assertEquals(callsBeforeSkip, providerCalls())
                    assertArrayEquals(verifiedBytes, fixture.read(verifiedUri))
                    assertArrayEquals(changedBytes, fixture.read(inputs.uris[1]))
                }
            } finally {
                fixture.replace(inputs.uris[1], inputs.sourceBytes[1])
            }

            ActivityScenario.launch(MainActivity::class.java).use { fresh ->
                val picker = FolderPicker()
                mount(fresh, fixture, picker, makeRunner)
                openBatch()
                await("1 of 3 verified · 1 skipped").assertIsDisplayed()
                compose.onNodeWithTag("regular-batch-outputs").performScrollToKey(failedId)
                await("Skipped · Source changed since it was cataloged").assertIsDisplayed()
                compose.onNodeWithTag("regular-batch-skip-output-$failedId").assertDoesNotExist()
                assertEquals(expected, requireNotNull(runner.active()).job.snapshot)
                assertEquals(callsBeforeSkip, providerCalls())

                compose.onNodeWithTag("regular-batch-outputs").performScrollToKey(waitingId)
                touchTag("regular-batch-resume-output-$waitingId")
                await("2 of 3 verified · 1 skipped", 60_000).assertIsDisplayed()
                tap("New batch")
                await("Choose output folder…").assertIsDisplayed()
                compose.onNodeWithTag("regular-batch-outputs").assertDoesNotExist()
                assertNull(picker.pending)
            }

            val settled = assertBatchJournalVersion(fixture, failedJob.jobId, 27)
            assertTrue(RegularBatchRunner.complete(settled))
            assertEquals(failed.copy(phase = Phase.SKIPPED), settled.output(failedId))
            assertEquals(verified, settled.output(verifiedId))
            assertArrayEquals(verifiedBytes, fixture.read(verifiedUri))
            assertEquals(listOf(1, 2, 2, 2), providerCalls())
            assertEquals(setOf(verifiedId, waitingId), documents.created.keys)
            val publication = requireNotNull(settled.output(waitingId)?.publication)
            val delivered = fixture.read(Uri.parse(publication.destination.uri))
            assertEquals(RegularBatchExport.Bytes(sha256(delivered), delivered.size.toLong()), publication.independentlyRead)
            val bitmap = requireNotNull(BitmapFactory.decodeByteArray(delivered, 0, delivered.size))
            try {
                assertEquals(3, bitmap.width)
                assertEquals(2, bitmap.height)
                val samples = IntArray(6)
                bitmap.getPixels(samples, 0, 3, 0, 0, 3, 2)
                assertArrayEquals(IntArray(6) { i ->
                    val red = 22 + 3 * i
                    Color.rgb(red, red + 24, red + 53)
                }, samples)
            } finally {
                bitmap.recycle()
            }
            assertEquals(originalCatalog.identity, snapshot(fixture.catalogStore).identity)
            inputs.uris.forEachIndexed { index, uri -> assertArrayEquals(inputs.sourceBytes[index], fixture.read(uri)) }
        }
    }

    @Test fun skipsOnlyTheExactUnconfirmedDestinationAfterCancelAndReopen() = runBlocking {
        Fixture().use { fixture ->
            val inputs = fixture.catalog(2)
            val originalCatalog = snapshot(fixture.catalogStore)
            val tree = Uri.parse("content://media/tree/batch")
            val possibleFileBytes = inputs.sourceBytes[1]
            val documents = MediaDocuments(fixture)
            val competingAttempt = UUID.randomUUID()
            val competingMarker = competingAttempt.toString()
            val journalAtPreflight = AtomicReference<ByteArray>()
            lateinit var journal: File
            lateinit var marker: File
            var blockedId: UUID? = null
            val interruptedProvider = object : RegularBatchDocuments by documents, RegularBatchCreatePreflight {
                override fun prepareCreate(plan: RegularBatchExport.OutputPlan):
                    (() -> Unit) -> RegularBatchExport.Destination {
                    if (plan.id == blockedId && journalAtPreflight.get() == null) {
                        val snapshot = journal.readBytes()
                        Files.write(marker.toPath(), competingMarker.toByteArray(Charsets.US_ASCII),
                            StandardOpenOption.CREATE_NEW)
                        journalAtPreflight.set(snapshot)
                    }
                    return { beforeCreate -> create(plan, beforeCreate) }
                }

                override fun create(
                    plan: RegularBatchExport.OutputPlan, beforeCreate: () -> Unit
                ): RegularBatchExport.Destination {
                    val target = documents.create(plan, beforeCreate)
                    if (plan.id == blockedId) {
                        fixture.replace(Uri.parse(target.uri), possibleFileBytes)
                        throw IOException("Provider create result was lost.")
                    }
                    return target
                }
            }
            val makeRunner: (Context) -> RegularBatchRunner = { RegularBatchRunner(it, interruptedProvider) }
            val runner = makeRunner(fixture.storage)
            val started = runner.start(fixture.catalogStore, inputs.targets, tree, ImageExportFormat.PNG).job
            val plans = inputs.uris.map { uri ->
                started.items.single { it.source.uri == uri.toString() }.outputs.single().plan
            }
            val affected = plans[0].id
            val pending = plans[1].id
            blockedId = affected
            val journalRoot = File(fixture.storage.filesDir, RegularBatchExportStore.DIRECTORY_NAME)
            journal = File(File(journalRoot, started.jobId.toString()), RegularBatchExportStore.PUBLISHED_FILE_NAME)
            val stageRoot = File(fixture.storage.filesDir, "regular-batch-stages")
            marker = File(File(stageRoot, started.jobId.toString()), "$affected.creation")
            fun providerCalls() =
                listOf(documents.scopeClaims, documents.createCalls, documents.writeCalls, documents.readCalls)

            val guarded = try {
                val refused = runner.runOutput(started.jobId, affected) {}
                assertEquals("Destination setup remains unconfirmed for this output.", refused.warning)
                assertEquals(competingMarker, marker.readText(Charsets.US_ASCII))
                assertEquals(setOf(affected), refused.unresolvedCreations)
                assertEquals(mapOf(affected to competingAttempt), refused.skippableReservations)
                assertEquals(listOf(1, 0, 0, 0), providerCalls())
                assertTrue(documents.created.isEmpty())
                assertArrayEquals(requireNotNull(journalAtPreflight.get()), journal.readBytes())
                refused.job
            } finally {
                if (marker.isFile && marker.readText(Charsets.US_ASCII) == competingMarker) {
                    Files.delete(marker.toPath())
                }
            }
            assertFalse(marker.exists())
            val staged = requireNotNull(guarded.output(affected))
            assertEquals(Phase.STAGED, staged.phase)
            assertTrue(staged.attempts.isEmpty())
            assertNull(staged.publication)
            val stage = requireNotNull(staged.stage)
            val stageFile = fixture.stage(started.jobId, stage)
            val stageBytes = stageFile.readBytes()
            val beforeCreate = requireNotNull(journalAtPreflight.get())
            assertEquals(started.snapshot.copy(revision = started.revision + 1,
                items = started.items.map { item ->
                    item.copy(outputs = item.outputs.map { if (it.plan.id == affected) staged else it })
                }), guarded.snapshot)
            assertEquals(RegularBatchExport.Bytes(sha256(stageBytes), stageBytes.size.toLong()), stage.bytes)
            assertNotEquals(sha256(possibleFileBytes), sha256(stageBytes))

            val interrupted = runner.runOutput(started.jobId, affected) {}
            assertEquals("Provider create result was lost.", interrupted.warning)
            assertEquals(guarded.snapshot, interrupted.job.snapshot)
            assertArrayEquals(beforeCreate, journal.readBytes())
            assertArrayEquals(stageBytes, stageFile.readBytes())
            val originalMarker = marker.readText(Charsets.US_ASCII)
            val reservationId = UUID.fromString(originalMarker)
            assertNotEquals(competingAttempt, reservationId)
            assertEquals(mapOf(affected to reservationId), interrupted.skippableReservations)
            val possibleFile = documents.created.getValue(affected)

            val canceled = runner.cancel(started.jobId)
            assertEquals(JobStatus.CANCELED, canceled.job.status)
            assertEquals(staged.copy(phase = Phase.CANCELED), canceled.job.output(affected))
            val canceledPending = requireNotNull(canceled.job.output(pending))
            assertEquals(Phase.CANCELED, canceledPending.phase)
            assertNull(canceledPending.stage)
            assertEquals(setOf(affected), canceled.unresolvedCreations)
            assertEquals(mapOf(affected to reservationId), canceled.skippableReservations)
            val beforeSkip = journal.readBytes()
            val originalCalls = listOf(1, 1, 0, 0)
            assertEquals(originalCalls, providerCalls())
            fun assertCustody(expectedMarker: String) {
                assertEquals(expectedMarker, marker.readText(Charsets.US_ASCII))
                assertArrayEquals(stageBytes, stageFile.readBytes())
                assertArrayEquals(possibleFileBytes, fixture.read(possibleFile))
            }
            fun assertRefusalKeptJournal() {
                assertArrayEquals(beforeSkip, journal.readBytes())
                assertEquals(originalCalls, providerCalls())
            }

            val staleRevision = runCatching {
                runner.skipUnconfirmedDestination(started.jobId, interrupted.job.revision, affected, reservationId)
            }.exceptionOrNull()
            assertTrue(staleRevision is IOException &&
                staleRevision.message == "The batch changed. Review this output before skipping it.")
            assertRefusalKeptJournal()

            val actionTag = "regular-batch-skip-unconfirmed-output-$affected"
            val confirmationTag = "regular-batch-confirm-unconfirmed-skip"
            val changed = "Destination setup changed. Review this output before skipping it."
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                val picker = FolderPicker()
                mount(host, fixture, picker, makeRunner)
                openBatch()
                await("0 of 2 verified").assertIsDisplayed()
                compose.onNodeWithTag("regular-batch-outputs").performScrollToKey(affected)
                await("A file may already exist in the selected folder.").performScrollTo().assertIsDisplayed()
                touchTag(actionTag)
                await("Skip unconfirmed output?").assertIsDisplayed()
                await("“${plans[0].fileName}” may already exist. " +
                    "Skipping keeps any existing files and your prepared copy.").assertIsDisplayed()
                val replacement = UUID.randomUUID().toString()
                try {
                    marker.writeText(replacement, Charsets.US_ASCII)
                    touchTag(confirmationTag)
                    await(changed).assertIsDisplayed()
                    assertRefusalKeptJournal()
                    assertCustody(replacement)
                    assertNull(picker.pending)
                } finally {
                    marker.writeText(originalMarker, Charsets.US_ASCII)
                }
            }

            try {
                marker.writeText("invalid-reservation", Charsets.US_ASCII)
                val invalid = requireNotNull(runner.active())
                assertEquals(setOf(affected), invalid.unresolvedCreations)
                assertTrue(invalid.skippableReservations.isEmpty())
                val malformed = runCatching {
                    runner.skipUnconfirmedDestination(started.jobId, canceled.job.revision, affected, reservationId)
                }.exceptionOrNull()
                assertTrue(malformed is IOException && malformed.message == changed)
                assertRefusalKeptJournal()
                Files.delete(marker.toPath())
                assertTrue(requireNotNull(runner.active()).skippableReservations.isEmpty())
                val missing = runCatching {
                    runner.skipUnconfirmedDestination(started.jobId, canceled.job.revision, affected, reservationId)
                }.exceptionOrNull()
                assertTrue(missing is IOException && missing.message == changed)
                assertRefusalKeptJournal()
            } finally {
                marker.writeText(originalMarker, Charsets.US_ASCII)
            }

            val skipped = requireNotNull(canceled.job.output(affected)).copy(
                phase = Phase.SKIPPED, skippedDestinationSetup = reservationId
            )
            val expected = canceled.job.snapshot.copy(revision = canceled.job.revision + 1,
                items = canceled.job.items.map { item ->
                    item.copy(outputs = item.outputs.map { if (it.plan.id == affected) skipped else it })
                })
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                val picker = FolderPicker()
                mount(host, fixture, picker, makeRunner)
                openBatch()
                await("0 of 2 verified").assertIsDisplayed()
                compose.onNodeWithTag("regular-batch-outputs").performScrollToKey(affected)
                touchTag(actionTag)
                await("Skip unconfirmed output?").assertIsDisplayed()
                touchTag(confirmationTag)
                await("0 of 2 verified · 1 skipped").assertIsDisplayed()
                await("Skipped · Destination setup unconfirmed").assertIsDisplayed()
                assertEquals(expected, assertBatchJournalVersion(fixture, started.jobId, 28).snapshot)
                assertEquals(originalCalls, providerCalls())
                assertCustody(originalMarker)
                assertNull(picker.pending)
            }

            ActivityScenario.launch(MainActivity::class.java).use { fresh ->
                val picker = FolderPicker()
                mount(fresh, fixture, picker, makeRunner)
                openBatch()
                await("0 of 2 verified · 1 skipped").assertIsDisplayed()
                compose.onNodeWithTag("regular-batch-outputs").performScrollToKey(affected)
                await("Skipped · Destination setup unconfirmed").assertIsDisplayed()
                compose.onNodeWithTag(actionTag).assertDoesNotExist()
                assertEquals(expected, requireNotNull(runner.active()).job.snapshot)
                assertEquals(originalCalls, providerCalls())
                assertCustody(originalMarker)
                tap("Resume batch")
                await("1 of 2 verified · 1 skipped", 60_000).assertIsDisplayed()
                tap("New batch")
                await("Choose output folder…").assertIsDisplayed()
                compose.onNodeWithTag("regular-batch-outputs").assertDoesNotExist()
                assertNull(picker.pending)
            }

            val settled = assertBatchJournalVersion(fixture, started.jobId, 28)
            assertTrue(RegularBatchRunner.complete(settled))
            assertEquals(skipped, settled.output(affected))
            val delivered = requireNotNull(settled.output(pending)?.publication)
            val bytes = fixture.read(Uri.parse(delivered.destination.uri))
            assertEquals(RegularBatchExport.Bytes(sha256(bytes), bytes.size.toLong()), delivered.independentlyRead)
            assertEquals(listOf(1, 2, 1, 1), providerCalls())
            assertEquals(setOf(affected, pending), documents.created.keys)
            assertCustody(originalMarker)
            assertEquals(originalCatalog.identity, snapshot(fixture.catalogStore).identity)
            inputs.uris.forEachIndexed { index, uri -> assertArrayEquals(inputs.sourceBytes[index], fixture.read(uri)) }
        }
    }

    @Test fun skipsAnUnconfirmedFreshRetryAfterThePriorOutputCannotBeVerified() = runBlocking {
        Fixture().use { fixture ->
            val inputs = fixture.catalog(1)
            val catalogBefore = snapshot(fixture.catalogStore).identity
            val firstFolder = Uri.parse("content://media/tree/batch-skip-prior")
            val retryFolder = Uri.parse("content://media/tree/batch-skip-fresh")
            val freshBytes = inputs.sourceBytes.single()
            val providerActions = CopyOnWriteArrayList<Pair<String, Uri>>()
            val destinations = ConcurrentHashMap<Uri, Uri>()
            fun changedTrailer(bytes: ByteArray) = bytes.copyOf().also {
                check(it.size > 33)
                it[it.lastIndex] = (it.last().toInt() xor 1).toByte()
            }
            val documents = object : RegularBatchDocuments {
                override fun persistScope(tree: Uri) {
                    requireScope(tree)
                    providerActions += "grant" to tree
                }

                override fun requireScope(tree: Uri) {
                    check(tree == firstFolder || tree == retryFolder)
                }

                override fun create(
                    plan: RegularBatchExport.OutputPlan, beforeCreate: () -> Unit
                ): RegularBatchExport.Destination {
                    val scope = Uri.parse(plan.scopeUri)
                    requireScope(scope)
                    beforeCreate()
                    val payload = if (scope == retryFolder) freshBytes else byteArrayOf()
                    val uri = fixture.media(plan.fileName, payload, plan.mime)
                    check(destinations.putIfAbsent(scope, uri) == null)
                    providerActions += "create" to scope
                    if (scope == retryFolder) throw IOException("Provider fresh create result was lost.")
                    return RegularBatchExport.Destination(plan.scopeUri, uri.toString(), "media:" + uri.lastPathSegment)
                }

                override fun write(target: RegularBatchExport.Destination): OutputStream {
                    val uri = Uri.parse(target.uri)
                    providerActions += "write" to uri
                    val stream = requireNotNull(fixture.resolver.openOutputStream(uri, "wt"))
                    return object : FilterOutputStream(stream) {
                        override fun close() {
                            super.close()
                            // Simulate provider corruption while keeping the PNG header and length.
                            fixture.replace(uri, changedTrailer(fixture.read(uri)))
                        }
                    }
                }

                override fun read(target: RegularBatchExport.Destination): InputStream {
                    val uri = Uri.parse(target.uri)
                    providerActions += "read" to uri
                    return requireNotNull(fixture.resolver.openInputStream(uri))
                }
            }
            val makeRunner: (Context) -> RegularBatchRunner = { RegularBatchRunner(it, documents) }
            val runner = makeRunner(fixture.storage)
            val started = runner.start(fixture.catalogStore, inputs.targets, firstFolder, ImageExportFormat.PNG).job
            val selected = started.items.single().outputs.single().plan.id
            val waiting = runner.runOutput(started.jobId, selected) {}.job
            val uncertain = requireNotNull(waiting.output(selected))
            assertEquals(JobStatus.ACTIVE, waiting.status)
            assertEquals(Phase.UNCERTAIN, uncertain.phase)
            assertNull(uncertain.publication)
            val prior = uncertain.attempts.single()
            val oldUri = Uri.parse(prior.destination.uri)
            assertEquals(destinations[firstFolder], oldUri)
            val stage = requireNotNull(uncertain.stage)
            val stageFile = fixture.stage(started.jobId, stage)
            val stageBytes = stageFile.readBytes()
            val oldBytes = changedTrailer(stageBytes)
            assertArrayEquals(oldBytes, fixture.read(oldUri))
            assertEquals(RegularBatchExport.Bytes(sha256(stageBytes), stageBytes.size.toLong()), stage.bytes)
            val marker = File(stageFile.parentFile, "$selected.creation")
            assertFalse(marker.exists())
            val journalRoot = File(fixture.storage.filesDir, RegularBatchExportStore.DIRECTORY_NAME)
            val journal = File(File(journalRoot, started.jobId.toString()), RegularBatchExportStore.PUBLISHED_FILE_NAME)
            val waitingJournal = journal.readBytes()
            val beforeRetry = listOf("grant" to firstFolder, "create" to firstFolder, "write" to oldUri, "read" to oldUri)
            assertEquals(beforeRetry, providerActions.toList())
            val retryTag = "regular-batch-retry-destination-$selected"
            val verifyTag = "regular-batch-verify-output-$selected"
            val skipTag = "regular-batch-skip-unconfirmed-output-$selected"
            val afterRetryCalls = beforeRetry + listOf("grant" to retryFolder, "create" to retryFolder)
            val afterVerifyCalls = afterRetryCalls + ("read" to oldUri)

            fun withOutput(output: RegularBatchExport.Output) = waiting.snapshot.copy(revision = waiting.revision + 1,
                items = listOf(waiting.items.single().copy(outputs = listOf(output))))

            val expected = ActivityScenario.launch(MainActivity::class.java).use { host ->
                val picker = FolderPicker()
                mount(host, fixture, picker, makeRunner)
                openBatch()
                compose.onNodeWithTag("regular-batch-outputs").performScrollToKey(selected)
                await("Destination uncertain").assertIsDisplayed()
                touchTag(retryTag)
                deliver(picker, retryFolder)
                await("Provider fresh create result was lost.").assertIsDisplayed()
                await("The retry may have created a file in the new folder.").performScrollTo().assertIsDisplayed()
                await("Verify earlier copy").performScrollTo().assertIsDisplayed()
                compose.onNodeWithTag(retryTag).assertDoesNotExist()
                assertEquals(afterRetryCalls, providerActions.toList())
                val freshUri = destinations.getValue(retryFolder)
                assertNotEquals(oldUri, freshUri)
                val reservedBytes = marker.readBytes()
                val reservationId = UUID.fromString(reservedBytes.toString(Charsets.US_ASCII))
                assertArrayEquals(reservationId.toString().toByteArray(Charsets.US_ASCII), reservedBytes)
                assertNotEquals(prior.id, reservationId)
                val afterRetry = requireNotNull(runner.active())
                assertEquals(waiting.snapshot, afterRetry.job.snapshot)
                assertEquals(mapOf(selected to reservationId), afterRetry.skippableReservations)
                assertArrayEquals(waitingJournal, journal.readBytes())

                touchTag(verifyTag)
                await("The destination could not be verified. It was left untouched.").assertIsDisplayed()
                assertEquals(afterVerifyCalls, providerActions.toList())
                assertEquals(waiting.snapshot, requireNotNull(runner.active()).job.snapshot)
                assertArrayEquals(waitingJournal, journal.readBytes())
                assertArrayEquals(oldBytes, fixture.read(oldUri))
                assertArrayEquals(freshBytes, fixture.read(freshUri))
                assertArrayEquals(stageBytes, stageFile.readBytes())
                assertArrayEquals(reservedBytes, marker.readBytes())
                assertEquals(RegularBatchExport.Update.Rejected(RegularBatchExport.Rejection.EVIDENCE_MISMATCH),
                    waiting.skipUnconfirmedDestination(waiting.revision, selected, prior.id))
                val skipped = uncertain.copy(phase = Phase.SKIPPED, skippedDestinationSetup = reservationId)
                val duplicate = runCatching {
                    RegularBatchExport.adopt(withOutput(skipped.copy(skippedDestinationSetup = prior.id)))
                }.exceptionOrNull()
                assertTrue(duplicate is IllegalArgumentException &&
                    duplicate.message == "Duplicate or invalid batch identity.")

                touchTag(skipTag)
                await("Skip unconfirmed output?").assertIsDisplayed()
                await("“${uncertain.plan.fileName}” may already exist. " +
                    "Skipping keeps any existing files and your prepared copy.").assertIsDisplayed()
                tap("Cancel")
                compose.onNodeWithText("Skip unconfirmed output?").assertDoesNotExist()
                assertEquals(waiting.snapshot, requireNotNull(runner.active()).job.snapshot)
                assertEquals(afterVerifyCalls, providerActions.toList())
                assertArrayEquals(waitingJournal, journal.readBytes())
                assertArrayEquals(reservedBytes, marker.readBytes())
                touchTag(skipTag)
                touchTag("regular-batch-confirm-unconfirmed-skip")
                await("0 of 1 verified · 1 skipped").assertIsDisplayed()
                await("Skipped · Destination setup unconfirmed").assertIsDisplayed()
                await("New batch").assertIsEnabled()
                assertNull(picker.pending)
                val snapshot = withOutput(skipped)
                assertEquals(snapshot, assertBatchJournalVersion(fixture, started.jobId, 28).snapshot)
                assertEquals(afterVerifyCalls, providerActions.toList())
                assertArrayEquals(reservedBytes, marker.readBytes())
                snapshot
            }

            val terminalJournal = journal.readBytes()
            val terminalMarker = marker.readBytes()
            val freshUri = destinations.getValue(retryFolder)
            ActivityScenario.launch(MainActivity::class.java).use { fresh ->
                val picker = FolderPicker()
                mount(fresh, fixture, picker, makeRunner)
                openBatch()
                await("0 of 1 verified · 1 skipped").assertIsDisplayed()
                compose.onNodeWithTag("regular-batch-outputs").performScrollToKey(selected)
                await("Skipped · Destination setup unconfirmed").assertIsDisplayed()
                compose.onNodeWithTag(retryTag).assertDoesNotExist()
                compose.onNodeWithTag(verifyTag).assertDoesNotExist()
                compose.onNodeWithTag(skipTag).assertDoesNotExist()
                val reopened = assertBatchJournalVersion(fixture, started.jobId, 28)
                assertEquals(expected, reopened.snapshot)
                assertTrue(RegularBatchRunner.complete(reopened))
                tap("New batch")
                await("Choose output folder…").assertIsDisplayed()
                compose.onNodeWithTag("regular-batch-outputs").assertDoesNotExist()
                assertNull(picker.pending)
            }
            assertEquals(afterVerifyCalls, providerActions.toList())
            assertArrayEquals(terminalJournal, journal.readBytes())
            assertArrayEquals(terminalMarker, marker.readBytes())
            assertArrayEquals(stageBytes, stageFile.readBytes())
            assertArrayEquals(oldBytes, fixture.read(oldUri))
            assertArrayEquals(freshBytes, fixture.read(freshUri))
            assertArrayEquals(freshBytes, fixture.read(inputs.uris.single()))
            assertEquals(catalogBefore, snapshot(fixture.catalogStore).identity)
        }
    }

    @Test fun catalogTitleSortSetsNumberedBatchOrderAndMixedSelectionRequiresSeparateJobs() = runBlocking {
        Fixture().use { fixture ->
            val ordinary = fixture.catalog(2)
            val zuluId = ordinary.targets[0].itemId
            val alphaId = ordinary.targets[1].itemId
            val managedId = UUID.randomUUID()
            val managedBytes = batchRgba16Fixture()
            val managedUri = fixture.media("managed-order-" + UUID.randomUUID() + ".png", managedBytes)
            val managed = RegularCatalog.SourceAsset(UUID.randomUUID(), managedUri.toString(),
                sha256(managedBytes), managedBytes.size.toLong(), png16Srgb = RegularCatalog.Png16Srgb(3, 2))
            val before = snapshot(fixture.catalogStore)
            fun rename(catalog: RegularCatalog, itemId: UUID, title: String): RegularCatalog {
                val item = requireNotNull(catalog.item(itemId))
                return (catalog.updateItem(item.id, item.version, item.metadata.copy(name = title))
                    as RegularCatalog.Update.Accepted).catalog
            }
            val titled = rename(rename(before.catalog, zuluId, "Zulu ordinary"), alphaId, "Alpha ordinary")
            val ready = (titled.importOriginal(managed, managedId, UUID.randomUUID(), "Bravo native", EditDocument())
                as RegularCatalog.Update.Accepted).catalog
            assertEquals(listOf(zuluId, alphaId, managedId), ready.query().map { it.id })
            assertTrue(fixture.catalogStore.commit(before.identity, ready) is RegularCatalogStore.Result.Ok)

            val documents = MediaDocuments(fixture)
            val makeRunner: (Context) -> RegularBatchRunner = { context -> RegularBatchRunner(context, documents) }
            val tree = Uri.parse("content://media/tree/batch")
            val prefix = "Sorted-" + UUID.randomUUID().toString().take(8)
            val expectedIds = listOf(alphaId, zuluId)
            val expectedNames = listOf(prefix + "-001.png", prefix + "-002.png")
            fun providerCalls() = listOf(documents.scopeClaims, documents.createCalls, documents.writeCalls, documents.readCalls)

            val frozen = ActivityScenario.launch(MainActivity::class.java).use { host ->
                val picker = FolderPicker()
                mount(host, fixture, picker, makeRunner)
                openBatch(sort = RegularCatalog.SortOrder.TITLE)
                val rows = hasTestTag("regular-batch-items")
                val indexOfPhoto = compose.onNode(rows).fetchSemanticsNode().config[SemanticsProperties.IndexForKey]
                assertEquals(listOf(0, 1, 2), listOf(alphaId, managedId, zuluId).map { indexOfPhoto(it) })
                tap("Select all shown")
                await("Original size · 3 selected").assertIsDisplayed()
                val folder = compose.onNodeWithText("Choose output folder…", substring = false)
                fun assertMixedSelectionRefused() {
                    await("Select ordinary and 16-bit Catalog photos separately for Batch export.").assertIsDisplayed()
                    folder.assertIsDisplayed().assertIsNotEnabled()
                    assertNull(picker.pending)
                    assertEquals(listOf(0, 0, 0, 0), providerCalls())
                }
                fun format(label: String) {
                    val chip = compose.onNodeWithText(label, substring = false)
                    if (!chip.isDisplayed()) chip.performScrollTo()
                    chip.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    chip.assertIsSelected()
                }
                assertMixedSelectionRefused()
                format("16-bit sRGB PNG")
                assertMixedSelectionRefused()
                format("PNG")

                tap("Clear")
                fun selectPhoto(title: String) {
                    val label = hasText(title, substring = false)
                    compose.onNode(rows).performScrollToNode(label)
                    compose.onNode(label and hasAnyAncestor(rows)).assertIsDisplayed().assertIsOff()
                        .assertIsEnabled().performTouchInput { click(center) }
                    compose.onNode(label and hasAnyAncestor(rows)).assertIsOn()
                }
                // The two checked rows are tapped in the opposite order from Title A–Z.
                selectPhoto("Zulu ordinary")
                selectPhoto("Alpha ordinary")
                await("Original size · 2 selected").assertIsDisplayed()
                compose.onNodeWithText("Select ordinary and 16-bit Catalog photos separately for Batch export.",
                    substring = false).assertDoesNotExist()
                touchTag("regular-batch-naming")
                compose.onNodeWithTag("regular-batch-name-prefix").performScrollTo()
                    .assertIsDisplayed().performTextReplacement(prefix)
                touchTag("regular-batch-name-use")

                tap("Choose output folder…")
                deliver(picker, null)
                assertNull(makeRunner(fixture.storage).active())
                assertEquals(listOf(0, 0, 0, 0), providerCalls())
                tap("Choose output folder…")
                deliver(picker, tree)
                await("2 of 2 verified", 60_000).assertIsDisplayed()
                val completed = requireNotNull(makeRunner(fixture.storage).active()).job
                assertTrue(RegularBatchRunner.complete(completed))
                assertEquals(expectedIds, completed.items.map { it.id })
                assertEquals(expectedNames, completed.items.map { it.outputs.single().plan.fileName })
                assertEquals(prefix, completed.snapshot.numberedNames?.prefix)
                assertEquals(listOf(1, 2, 2, 2), providerCalls())

                tap("Back to catalog")
                chooseCatalogSort(RegularCatalog.SortOrder.ADDED)
                tap("Batch export…")
                await("2 of 2 verified").assertIsDisplayed()
                assertEquals(completed.snapshot, requireNotNull(makeRunner(fixture.storage).active()).job.snapshot)
                assertEquals(listOf(1, 2, 2, 2), providerCalls())
                assertNull(picker.pending)
                completed
            }

            fun pixels(bytes: ByteArray): IntArray {
                val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                try {
                    assertEquals(3 to 2, bitmap.width to bitmap.height)
                    return IntArray(bitmap.width * bitmap.height).also {
                        bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                    }
                } finally { bitmap.recycle() }
            }
            val alphaPixels = pixels(ordinary.sourceBytes[1])
            val zuluPixels = pixels(ordinary.sourceBytes[0])
            assertFalse(alphaPixels.contentEquals(zuluPixels))
            for ((index, item) in frozen.items.withIndex()) {
                val plannedFrom = requireNotNull(ready.item(expectedIds[index]))
                assertEquals(plannedFrom.version, item.version)
                assertEquals(plannedFrom.head.id, item.revisionId)
                assertEquals(ready.sourceAsset(plannedFrom.sourceAssetId), item.source)
                val output = item.outputs.single()
                assertEquals(Phase.VERIFIED, output.phase)
                assertEquals(1, output.attempts.size)
                val receipt = requireNotNull(output.publication)
                assertEquals(tree.toString(), receipt.destination.scopeUri)
                val delivered = Uri.parse(receipt.destination.uri)
                assertEquals(documents.created.getValue(output.plan.id), delivered)
                val actualName = fixture.resolver.query(delivered,
                    arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)!!.use {
                    check(it.moveToFirst())
                    it.getString(0)
                }
                assertEquals(expectedNames[index], actualName)
                val bytes = fixture.read(delivered)
                assertEquals(RegularBatchExport.Bytes(sha256(bytes), bytes.size.toLong()), receipt.independentlyRead)
                assertArrayEquals(if (index == 0) alphaPixels else zuluPixels, pixels(bytes))
            }
            ordinary.uris.forEachIndexed { index, uri -> assertArrayEquals(ordinary.sourceBytes[index], fixture.read(uri)) }
            assertArrayEquals(managedBytes, fixture.read(managedUri))
        }
    }

    @Test fun numberedNamesStayFrozenThroughACaseCollisionAndColdResume() = runBlocking {
        Fixture().use { fixture ->
            val inputs = fixture.catalog(3)
            val collectionId = UUID.randomUUID()
            val originalCatalog = snapshot(fixture.catalogStore)
            val excluded = requireNotNull(originalCatalog.catalog.item(inputs.targets[2].itemId))
            val flagged = originalCatalog.catalog.updateItem(excluded.id, excluded.version,
                excluded.metadata.copy(flag = RegularCatalog.Flag.PICKED)) as RegularCatalog.Update.Accepted
            val filtered = flagged.catalog.createSmartCollection(collectionId, "Two selected photos",
                RegularCatalog.SmartRule(flag = RegularCatalog.Flag.UNFLAGGED)) as RegularCatalog.Update.Accepted
            assertTrue(fixture.catalogStore.commit(originalCatalog.identity, filtered.catalog) is RegularCatalogStore.Result.Ok)
            val baseline = snapshot(fixture.catalogStore)
            val ordered = baseline.catalog.query(RegularCatalog.Query(collectionId = collectionId))
            assertEquals(2, ordered.size)
            assertTrue(ordered.none { it.id == excluded.id })
            val prefix = "Vacación " + UUID.randomUUID().toString().take(8)
            val firstPng = prefix + "-001.png"
            val names = listOf(firstPng, prefix + "-001.jpg", prefix + "-002.png", prefix + "-002.jpg")
            val preexisting = byteArrayOf(12, 33, 40, 71, 98)
            val collisionName = Normalizer.normalize(firstPng.uppercase(Locale.ROOT), Normalizer.Form.NFD)
            val collision = fixture.media(collisionName, preexisting)
            val delegate = MediaDocuments(fixture)
            fun displayName(uri: Uri): String = fixture.resolver.query(
                uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null
            )!!.use {
                check(it.moveToFirst())
                it.getString(0)
            }
            val collidingName = displayName(collision)
            assertTrue(collidingName != firstPng && Normalizer.normalize(collidingName, Normalizer.Form.NFC)
                .equals(firstPng, ignoreCase = true))
            val documents = object : RegularBatchDocuments by delegate {
                // The MediaStore test adapter mirrors the SAF pre-create display-name rejection.
                override fun create(plan: RegularBatchExport.OutputPlan, beforeCreate: () -> Unit): RegularBatchExport.Destination {
                    if (plan.matchesFileName(displayName(collision))) {
                        throw IOException("This batch filename already exists. No existing file was changed.")
                    }
                    return delegate.create(plan, beforeCreate)
                }
            }
            val runner: (Context) -> RegularBatchRunner = { context -> RegularBatchRunner(context, documents) }
            val tree = Uri.parse("content://media/tree/batch")
            val pending = ActivityScenario.launch(MainActivity::class.java).use { host ->
                val chooser = FolderPicker()
                mount(host, fixture, chooser, runner)
                openBatch(collectionId)
                tap("PNG + JPEG")
                tap("Select all shown")
                await("Original size · 2 selected · 4 files")
                touchTag("regular-batch-naming")
                val field = compose.onNodeWithTag("regular-batch-name-prefix")
                field.performScrollTo().assertIsDisplayed().performTextReplacement("../invalid")
                compose.onNodeWithTag("regular-batch-name-use").assertIsDisplayed().assertIsNotEnabled()
                assertNull(chooser.pending)
                field.performTextReplacement("  " + prefix + "  ")
                compose.onNodeWithTag("regular-batch-name-first").performScrollTo().assertIsDisplayed()
                    .assertTextContains("First photo · " + firstPng + " · " + names[1])
                compose.onNodeWithTag("regular-batch-name-last").performScrollTo().assertIsDisplayed()
                    .assertTextContains("Last photo · " + names[2] + " · " + names[3])
                touchTag("regular-batch-name-use")
                await("Naming · Numbered prefix").assertIsDisplayed()
                tap("Choose output folder…")
                deliver(chooser, null)
                assertNull(runner(fixture.storage).active())
                assertEquals(0, delegate.createCalls)
                tap("Choose output folder…")
                deliver(chooser, tree)
                await("3 of 4 verified", 60_000).assertIsDisplayed()
                await("This batch filename already exists. No existing file was changed.").assertIsDisplayed()
                await("Resume batch").assertIsEnabled()
                requireNotNull(runner(fixture.storage).active()).job
            }
            assertEquals(prefix, pending.snapshot.numberedNames?.prefix)
            assertEquals(ordered.map { it.id }, pending.items.map { it.id })
            val first = pending.items.first().outputs.first()
            assertEquals(Phase.STAGED, first.phase)
            assertTrue(first.attempts.isEmpty() && first.stage != null)
            val finished = pending.items.flatMap { it.outputs }.filter { it.phase == Phase.VERIFIED }
            assertEquals(3, finished.size)
            assertEquals(names, pending.items.flatMap { item -> item.outputs.map { it.plan.fileName } })
            assertEquals(3, delegate.createCalls)
            assertEquals(collidingName, displayName(collision))
            assertArrayEquals(preexisting, fixture.read(collision))

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, FolderPicker(), runner)
                openBatch(collectionId)
                await("3 of 4 verified").assertIsDisplayed()
                assertEquals(pending.snapshot, requireNotNull(runner(fixture.storage).active()).job.snapshot)
                assertEquals(1, fixture.resolver.update(collision, ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "preserved-" + UUID.randomUUID() + ".png")
                }, null, null))
                assertArrayEquals(preexisting, fixture.read(collision))
                tap("Resume batch")
                await("4 of 4 verified", 60_000).assertIsDisplayed()
            }

            val completed = requireNotNull(runner(fixture.storage).active()).job
            assertEquals(pending.jobId, completed.jobId)
            assertTrue(RegularBatchRunner.complete(completed))
            assertEquals(finished, completed.items.flatMap { it.outputs }.filter { it.plan.id != first.plan.id })
            assertEquals(4, delegate.createCalls)
            assertEquals(4, delegate.writeCalls)
            assertEquals(1, delegate.scopeClaims)
            for (item in completed.items) {
                val catalog = ordered.single { it.id == item.id }
                assertEquals(catalog.head.id, item.revisionId)
                assertEquals(catalog.version, item.version)
                assertEquals(baseline.catalog.sourceAsset(catalog.sourceAssetId), item.source)
                val original = BitmapFactory.decodeByteArray(fixture.read(Uri.parse(item.source.uri)), 0,
                    item.source.byteLength.toInt())
                try {
                    for (output in item.outputs) {
                        assertEquals(1, output.attempts.size)
                        val publication = requireNotNull(output.publication)
                        val uri = Uri.parse(publication.destination.uri)
                        assertEquals(delegate.created.getValue(output.plan.id), uri)
                        assertEquals(output.plan.fileName, displayName(uri))
                        val bytes = fixture.read(uri)
                        assertEquals(RegularBatchExport.Bytes(sha256(bytes), bytes.size.toLong()), publication.independentlyRead)
                        val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, info)
                        assertEquals(output.plan.mime, info.outMimeType)
                        assertEquals(3, info.outWidth)
                        assertEquals(2, info.outHeight)
                        if (output.plan.settings.format == ImageExportFormat.PNG) {
                            val actual = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                            try {
                                assertEquals(original.getPixel(1, 1), actual.getPixel(1, 1))
                            } finally {
                                actual.recycle()
                            }
                        }
                    }
                } finally {
                    original.recycle()
                }
            }
            assertArrayEquals(preexisting, fixture.read(collision))
            assertEquals(baseline.identity, snapshot(fixture.catalogStore).identity)
            inputs.uris.forEachIndexed { i, uri -> assertArrayEquals(inputs.sourceBytes[i], fixture.read(uri)) }
        }
    }

    @Test fun verifiesOnlyTheDisplayedExistingBatchOutputWithoutRewritingIt() = runBlocking {
        Fixture().use { fixture ->
            val inputs = fixture.catalog(2)
            val folder = Uri.parse("content://media/tree/batch-verify-existing")
            val documents = MediaDocuments(fixture, obstructReadAfterWrite = true)
            val runner = RegularBatchRunner(fixture.storage, documents)
            val started = runner.start(fixture.catalogStore, inputs.targets, folder, ImageExportFormat.PNG).job
            val (selected, sibling) = started.items.map { it.outputs.single() }
            val waiting = runner.runOutput(started.jobId, selected.plan.id) {}.job
            val uncertain = requireNotNull(waiting.output(selected.plan.id))
            val stage = requireNotNull(uncertain.stage)
            val attempt = uncertain.attempts.single()
            val outputUri = Uri.parse(attempt.destination.uri)
            val completedBytes = fixture.read(outputUri)
            val measured = RegularBatchExport.Bytes(sha256(completedBytes), completedBytes.size.toLong())
            assertEquals(Phase.UNCERTAIN, uncertain.phase)
            assertEquals(stage.bytes, measured)
            assertEquals(sibling, waiting.output(sibling.plan.id))
            assertEquals(1, documents.createCalls)
            assertEquals(1, documents.writeCalls)
            assertEquals(1, documents.readCalls)
            assertEquals(1, documents.scopeClaims)

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, FolderPicker()) { RegularBatchRunner(it, documents) }
                openBatch()
                val outputs = compose.onNodeWithTag("regular-batch-outputs")
                val verifyTag = "regular-batch-verify-output-${selected.plan.id}"
                outputs.performScrollToKey(selected.plan.id)
                await("Destination uncertain").assertIsDisplayed()
                compose.onNodeWithTag(verifyTag).assertIsDisplayed().assertIsEnabled()

                val canceled = runner.cancel(started.jobId).job
                assertEquals(JobStatus.CANCELED, canceled.status)
                assertTrue(canceled.revision > waiting.revision)
                assertEquals(uncertain, canceled.output(selected.plan.id))
                assertEquals(sibling.copy(phase = Phase.CANCELED), canceled.output(sibling.plan.id))
                touchTag(verifyTag)
                await("The batch changed. Review this output before verifying.").assertIsDisplayed()
                assertEquals(canceled.snapshot, requireNotNull(runner.active()).job.snapshot)
                assertEquals(1, documents.readCalls)
                assertEquals(1, documents.createCalls)
                assertEquals(1, documents.writeCalls)
                assertEquals(1, documents.scopeClaims)
                assertTrue(fixture.stage(started.jobId, stage).isFile)
                assertArrayEquals(completedBytes, fixture.read(outputUri))

                outputs.performScrollToKey(selected.plan.id)
                touchTag(verifyTag)
                await("1 of 2 verified").assertIsDisplayed()
                val verified = requireNotNull(runner.active()).job
                val receipt = RegularBatchExport.Publication(attempt.id, attempt.destination, measured)
                val expectedItems = canceled.items.map { item ->
                    item.copy(outputs = item.outputs.map { output ->
                        if (output.plan.id == selected.plan.id) {
                            uncertain.copy(phase = Phase.VERIFIED, publication = receipt)
                        } else output
                    })
                }
                assertEquals(canceled.snapshot.copy(revision = canceled.revision + 1, items = expectedItems),
                    verified.snapshot)
                assertEquals(2, documents.readCalls)
                assertEquals(1, documents.createCalls)
                assertEquals(1, documents.writeCalls)
                assertEquals(1, documents.scopeClaims)
                assertFalse(fixture.stage(started.jobId, stage).exists())
            }

            fun pixels(bytes: ByteArray): IntArray {
                val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                try {
                    assertEquals(3, bitmap.width)
                    assertEquals(2, bitmap.height)
                    return IntArray(6).also { bitmap.getPixels(it, 0, 3, 0, 0, 3, 2) }
                } finally {
                    bitmap.recycle()
                }
            }
            val selectedItem = started.items.single { item -> item.outputs.any { it.plan.id == selected.plan.id } }
            val sourceIndex = inputs.uris.indexOf(Uri.parse(selectedItem.source.uri))
            val actual = fixture.read(outputUri)
            assertArrayEquals(completedBytes, actual)
            assertArrayEquals(pixels(inputs.sourceBytes[sourceIndex]), pixels(actual))
            inputs.uris.forEachIndexed { index, uri ->
                assertArrayEquals(inputs.sourceBytes[index], fixture.read(uri))
            }
        }
    }

    @Test fun cancelBatchStopsBeforeCreateAndSettlesAnActiveCopyBeforeResume() = runBlocking {
        Fixture().use { fixture ->
            val inputs = fixture.catalog(3)
            val catalogBefore = snapshot(fixture.catalogStore).identity
            val folder = Uri.parse("content://media/tree/held-batch-cancel")
            val media = MediaDocuments(fixture)
            val selectedId = AtomicReference<UUID>()
            val pausePreflight = AtomicBoolean(true)
            val preflightEntered = CountDownLatch(1)
            val releasePreflight = CountDownLatch(1)
            val copyEntered = CountDownLatch(1)
            val releaseCopy = CountDownLatch(1)
            val prefixSize = 12
            val documents = object : RegularBatchDocuments by media, RegularBatchCreatePreflight {
                private fun holdPreflight(plan: RegularBatchExport.OutputPlan) {
                    if (plan.id == selectedId.get() && pausePreflight.compareAndSet(true, false)) {
                        preflightEntered.countDown()
                        check(releasePreflight.await(45, TimeUnit.SECONDS)) { "Batch create preflight was not released." }
                    }
                }

                override fun prepareCreate(plan: RegularBatchExport.OutputPlan):
                    (() -> Unit) -> RegularBatchExport.Destination {
                    holdPreflight(plan)
                    return { beforeCreate -> media.create(plan, beforeCreate) }
                }

                override fun create(
                    plan: RegularBatchExport.OutputPlan, beforeCreate: () -> Unit
                ): RegularBatchExport.Destination {
                    holdPreflight(plan)
                    return media.create(plan, beforeCreate)
                }

                override fun write(target: RegularBatchExport.Destination): OutputStream {
                    val stream = media.write(target)
                    if (media.created[selectedId.get()]?.toString() != target.uri) return stream
                    return object : FilterOutputStream(stream) {
                        override fun write(buffer: ByteArray, offset: Int, length: Int) {
                            if (copyEntered.count == 0L) {
                                out.write(buffer, offset, length)
                                return
                            }
                            check(length > prefixSize)
                            out.write(buffer, offset, prefixSize)
                            out.flush()
                            copyEntered.countDown()
                            check(releaseCopy.await(45, TimeUnit.SECONDS)) { "Batch provider copy was not released." }
                            out.write(buffer, offset + prefixSize, length - prefixSize)
                        }
                    }
                }
            }
            val runner = RegularBatchRunner(fixture.storage, documents)
            val started = runner.start(fixture.catalogStore, inputs.targets, folder, ImageExportFormat.PNG).job
            val (prior, selected, pending) = started.items.map { it.outputs.single() }
            selectedId.set(selected.plan.id)
            val jobId = started.jobId
            val seeded = runner.runOutput(jobId, prior.plan.id) {}.job
            val kept = requireNotNull(seeded.output(prior.plan.id))
            assertEquals(Phase.VERIFIED, kept.phase)
            assertEquals(selected, seeded.output(selected.plan.id))
            assertEquals(pending, seeded.output(pending.plan.id))

            fun providerCounts() = listOf(media.scopeClaims, media.createCalls, media.writeCalls, media.readCalls)
            fun replaceOutputs(job: RegularBatchExport, vararg rows: RegularBatchExport.Output) = job.items.map { item ->
                item.copy(outputs = item.outputs.map { existing ->
                    rows.firstOrNull { it.plan.id == existing.plan.id } ?: existing
                })
            }
            suspend fun awaitStatus(status: JobStatus): RegularBatchExport = withTimeout(15_000) {
                var job = requireNotNull(runner.active()).job
                while (job.status != status) {
                    delay(25)
                    job = requireNotNull(runner.active()).job
                }
                job
            }
            fun deliveredBytes(output: RegularBatchExport.Output, sourceIndex: Int): ByteArray {
                val receipt = requireNotNull(output.publication)
                assertEquals(output.attempts.single().id, receipt.attemptId)
                val bytes = fixture.read(Uri.parse(receipt.destination.uri))
                assertEquals(RegularBatchExport.Bytes(sha256(bytes), bytes.size.toLong()), receipt.independentlyRead)
                val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                try {
                    assertEquals(3, bitmap.width)
                    assertEquals(2, bitmap.height)
                    val samples = IntArray(6)
                    bitmap.getPixels(samples, 0, 3, 0, 0, 3, 2)
                    val expected = IntArray(6) { index ->
                        val red = 20 + sourceIndex + 3 * index
                        Color.rgb(red, red + 24, red + 53)
                    }
                    assertArrayEquals(expected, samples)
                } finally {
                    bitmap.recycle()
                }
                return bytes
            }

            val keptBytes = deliveredBytes(kept, 0)
            val canceledPending = pending.copy(phase = Phase.CANCELED)
            val settled = ActivityScenario.launch(MainActivity::class.java).use { host ->
                val picker = FolderPicker()
                try {
                    mount(host, fixture, picker) { RegularBatchRunner(it, documents) }
                    openBatch()
                    await("1 of 3 verified").assertIsDisplayed()
                    tap("Resume batch")
                    compose.waitUntil(15_000) { preflightEntered.count == 0L }
                    val beforeCreate = requireNotNull(runner.active()).job
                    val staged = requireNotNull(beforeCreate.output(selected.plan.id))
                    assertEquals(Phase.STAGED, staged.phase)
                    assertEquals(selected.copy(phase = Phase.STAGED, stage = staged.stage), staged)
                    assertEquals(seeded.snapshot.copy(revision = seeded.revision + 1,
                        items = replaceOutputs(seeded, staged)), beforeCreate.snapshot)
                    val stage = requireNotNull(staged.stage)
                    val stageFile = fixture.stage(jobId, stage)
                    val frozenBytes = stageFile.readBytes()
                    val reservation = File(stageFile.parentFile, "${selected.plan.id}.creation")
                    assertEquals(listOf(1, 1, 1, 1), providerCounts())

                    tap("Cancel batch")
                    val canceledBeforeCreate = awaitStatus(JobStatus.CANCELED)
                    assertEquals(beforeCreate.snapshot.copy(revision = beforeCreate.revision + 1,
                        status = JobStatus.CANCELED,
                        items = replaceOutputs(beforeCreate, staged.copy(phase = Phase.CANCELED), canceledPending)),
                        canceledBeforeCreate.snapshot)
                    await("Canceling…").assertIsDisplayed()
                    releasePreflight.countDown()
                    await("Resume batch").assertIsEnabled()
                    assertEquals(canceledBeforeCreate.snapshot, requireNotNull(runner.active()).job.snapshot)
                    assertEquals(listOf(1, 1, 1, 1), providerCounts())
                    assertEquals(setOf(prior.plan.id), media.created.keys)
                    assertFalse(reservation.exists())
                    assertArrayEquals(frozenBytes, stageFile.readBytes())

                    tap("Resume batch")
                    compose.waitUntil(15_000) { copyEntered.count == 0L }
                    val copying = requireNotNull(runner.active()).job
                    val active = requireNotNull(copying.output(selected.plan.id))
                    assertEquals(Phase.COPYING, active.phase)
                    val attempt = active.attempts.single()
                    val target = Uri.parse(attempt.destination.uri)
                    assertEquals(staged.copy(phase = Phase.COPYING, attempts = listOf(attempt)), active)
                    assertEquals(canceledBeforeCreate.snapshot.copy(
                        revision = canceledBeforeCreate.revision + 2, status = JobStatus.ACTIVE,
                        items = replaceOutputs(canceledBeforeCreate, active, pending)), copying.snapshot)
                    assertEquals(setOf(prior.plan.id, selected.plan.id), media.created.keys)
                    assertEquals(target, media.created[selected.plan.id])
                    assertEquals(listOf(1, 2, 2, 1), providerCounts())
                    assertArrayEquals(frozenBytes.copyOf(prefixSize), fixture.read(target))

                    tap("Cancel batch")
                    val canceling = awaitStatus(JobStatus.CANCEL_REQUESTED)
                    assertEquals(copying.snapshot.copy(revision = copying.revision + 1,
                        status = JobStatus.CANCEL_REQUESTED, items = replaceOutputs(copying, canceledPending)),
                        canceling.snapshot)
                    await("Canceling…").assertIsDisplayed()
                    await("1 of 3 verified").assertIsDisplayed()
                    assertEquals(listOf(1, 2, 2, 1), providerCounts())

                    releaseCopy.countDown()
                    await("2 of 3 verified").assertIsDisplayed()
                    await("Resume batch").assertIsEnabled()
                    assertNull(picker.pending)
                    val finished = requireNotNull(runner.active()).job
                    val receipt = RegularBatchExport.Publication(attempt.id, attempt.destination, stage.bytes)
                    val verified = active.copy(phase = Phase.VERIFIED, publication = receipt)
                    assertEquals(canceling.snapshot.copy(revision = canceling.revision + 1,
                        status = JobStatus.CANCELED, items = replaceOutputs(canceling, verified)), finished.snapshot)
                    assertArrayEquals(frozenBytes, deliveredBytes(verified, 1))
                    assertFalse(stageFile.exists())
                    assertFalse(reservation.exists())
                    assertEquals(listOf(1, 2, 2, 2), providerCounts())
                    finished
                } finally {
                    releasePreflight.countDown()
                    releaseCopy.countDown()
                }
            }

            val verified = requireNotNull(settled.output(selected.plan.id))
            val copiedBytes = deliveredBytes(verified, 1)
            ActivityScenario.launch(MainActivity::class.java).use { fresh ->
                val picker = FolderPicker()
                mount(fresh, fixture, picker) { RegularBatchRunner(it, documents) }
                openBatch()
                await("2 of 3 verified").assertIsDisplayed()
                assertEquals(settled.snapshot, requireNotNull(runner.active()).job.snapshot)
                tap("Resume batch")
                await("3 of 3 verified").assertIsDisplayed()
                await("New batch").assertIsEnabled()
                assertNull(picker.pending)
            }
            val complete = requireNotNull(runner.active()).job
            val resumed = requireNotNull(complete.output(pending.plan.id))
            assertEquals(Phase.VERIFIED, resumed.phase)
            assertEquals(pending.plan, resumed.plan)
            assertEquals(settled.snapshot.copy(revision = settled.revision + 4, status = JobStatus.ACTIVE,
                items = replaceOutputs(settled, resumed)), complete.snapshot)
            assertEquals(setOf(prior.plan.id, selected.plan.id, pending.plan.id), media.created.keys)
            assertEquals(3, media.created.values.toSet().size)
            assertEquals(listOf(1, 3, 3, 3), providerCounts())
            assertArrayEquals(keptBytes, deliveredBytes(kept, 0))
            assertArrayEquals(copiedBytes, deliveredBytes(verified, 1))
            deliveredBytes(resumed, 2)
            assertEquals(catalogBefore, snapshot(fixture.catalogStore).identity)
            inputs.uris.forEachIndexed { index, uri ->
                assertArrayEquals(inputs.sourceBytes[index], fixture.read(uri))
            }
        }
    }

    @Test fun canceledBatchRetriesOnlyTheUncertainOutputThroughTheFolderPicker() = runBlocking {
        Fixture().use { fixture ->
            val inputs = fixture.catalog(2)
            val firstFolder = Uri.parse("content://media/tree/canceled-batch-first")
            val retryFolder = Uri.parse("content://media/tree/canceled-batch-retry")
            val providerActions = CopyOnWriteArrayList<Pair<String, Uri>>()
            val interruptedBytes = 12
            val documents = object : RegularBatchDocuments {
                override fun persistScope(tree: Uri) {
                    requireScope(tree)
                    providerActions += "grant" to tree
                }

                override fun requireScope(tree: Uri) {
                    check(tree == firstFolder || tree == retryFolder)
                }

                override fun create(
                    plan: RegularBatchExport.OutputPlan, beforeCreate: () -> Unit
                ): RegularBatchExport.Destination {
                    val scope = Uri.parse(plan.scopeUri)
                    requireScope(scope)
                    beforeCreate()
                    val uri = fixture.media(plan.fileName, byteArrayOf(), plan.mime)
                    providerActions += "create" to scope
                    return RegularBatchExport.Destination(plan.scopeUri, uri.toString(), "media:" + uri.lastPathSegment)
                }

                override fun write(target: RegularBatchExport.Destination): OutputStream {
                    val uri = Uri.parse(target.uri)
                    providerActions += "write" to uri
                    val stream = requireNotNull(fixture.resolver.openOutputStream(uri, "wt"))
                    if (target.scopeUri != firstFolder.toString()) return stream
                    return object : FilterOutputStream(stream) {
                        override fun write(buffer: ByteArray, offset: Int, length: Int) {
                            stream.write(buffer, offset, minOf(interruptedBytes, length))
                            throw IOException("The first provider copy stopped partway through.")
                        }
                    }
                }

                override fun read(target: RegularBatchExport.Destination): InputStream {
                    val uri = Uri.parse(target.uri)
                    providerActions += "read" to uri
                    return requireNotNull(fixture.resolver.openInputStream(uri))
                }
            }
            val runner = RegularBatchRunner(fixture.storage, documents)
            val started = runner.start(fixture.catalogStore, inputs.targets, firstFolder, ImageExportFormat.PNG).job
            val (selected, sibling) = started.items.map { it.outputs.single() }
            val active = runner.runOutput(started.jobId, selected.plan.id) {}.job
            val uncertain = requireNotNull(active.output(selected.plan.id))
            assertEquals(JobStatus.ACTIVE, active.status)
            assertEquals(Phase.UNCERTAIN, uncertain.phase)
            assertEquals(sibling, active.output(sibling.plan.id))
            assertEquals(Phase.PLANNED, sibling.phase)
            val oldAttempt = uncertain.attempts.single()
            val oldUri = Uri.parse(oldAttempt.destination.uri)
            val stage = requireNotNull(uncertain.stage)
            val frozenBytes = fixture.stage(started.jobId, stage).readBytes()
            val oldBytes = fixture.read(oldUri)
            assertEquals(interruptedBytes, oldBytes.size)
            assertArrayEquals(frozenBytes.copyOfRange(0, interruptedBytes), oldBytes)
            val beforeRetry = listOf("grant" to firstFolder, "create" to firstFolder, "write" to oldUri)
            assertEquals(beforeRetry, providerActions.toList())

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                val picker = FolderPicker()
                mount(host, fixture, picker) { RegularBatchRunner(it, documents) }
                openBatch()
                await("Destination uncertain").assertIsDisplayed()
                val retryTag = "regular-batch-retry-destination-" + selected.plan.id
                compose.onNodeWithTag("regular-batch-outputs").performScrollToKey(selected.plan.id)
                touchTag(retryTag)
                compose.waitUntil(15_000) { picker.pending != null }

                val canceled = runner.cancel(started.jobId).job
                val canceledSibling = requireNotNull(canceled.output(sibling.plan.id))
                assertEquals(JobStatus.CANCELED, canceled.status)
                assertEquals(uncertain, canceled.output(selected.plan.id))
                assertEquals(sibling.copy(phase = Phase.CANCELED), canceledSibling)
                assertTrue(canceled.revision > active.revision)

                deliver(picker, retryFolder)
                await("The batch changed before this retry folder could be authorized.").assertIsDisplayed()
                assertEquals(canceled.snapshot, requireNotNull(runner.active()).job.snapshot)
                assertEquals(beforeRetry, providerActions.toList())

                compose.onNodeWithTag("regular-batch-outputs").performScrollToKey(selected.plan.id)
                touchTag(retryTag)
                deliver(picker, retryFolder)
                await("1 of 2 verified", 60_000).assertIsDisplayed()

                val finished = requireNotNull(runner.active()).job
                val recovered = requireNotNull(finished.output(selected.plan.id))
                assertEquals(JobStatus.CANCELED, finished.status)
                assertEquals(canceled.revision + 2, finished.revision)
                val expectedItems = canceled.items.map { item ->
                    item.copy(outputs = item.outputs.map { if (it.plan.id == selected.plan.id) recovered else it })
                }
                assertEquals(canceled.snapshot.copy(revision = finished.revision, items = expectedItems), finished.snapshot)
                assertEquals(canceledSibling, finished.output(sibling.plan.id))
                assertEquals(Phase.VERIFIED, recovered.phase)
                assertEquals(uncertain.plan, recovered.plan)
                assertEquals(stage, recovered.stage)
                assertEquals(2, recovered.attempts.size)
                assertEquals(oldAttempt, recovered.attempts.first())
                val receipt = requireNotNull(recovered.publication)
                assertEquals(retryFolder.toString(), receipt.destination.scopeUri)
                assertEquals(recovered.attempts.last().id, receipt.attemptId)
                val retriedUri = Uri.parse(receipt.destination.uri)
                assertNotEquals(oldUri, retriedUri)
                assertEquals(beforeRetry + listOf("grant" to retryFolder, "create" to retryFolder,
                    "write" to retriedUri, "read" to retriedUri), providerActions.toList())

                val delivered = fixture.read(retriedUri)
                val measured = RegularBatchExport.Bytes(sha256(delivered), delivered.size.toLong())
                assertEquals(stage.bytes, measured)
                assertEquals(measured, receipt.independentlyRead)
                assertArrayEquals(frozenBytes, delivered)
                assertArrayEquals(oldBytes, fixture.read(oldUri))

                fun pixels(bytes: ByteArray): IntArray {
                    val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                    try {
                        assertEquals(3, bitmap.width)
                        assertEquals(2, bitmap.height)
                        return IntArray(bitmap.width * bitmap.height).also {
                            bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                        }
                    } finally {
                        bitmap.recycle()
                    }
                }

                val verifiedSource = started.items.single { item ->
                    item.outputs.any { it.plan.id == selected.plan.id }
                }.source.uri
                val sourceIndex = inputs.uris.indexOf(Uri.parse(verifiedSource))
                assertArrayEquals(pixels(inputs.sourceBytes[sourceIndex]), pixels(delivered))
                inputs.uris.forEachIndexed { index, uri ->
                    assertArrayEquals(inputs.sourceBytes[index], fixture.read(uri))
                }
                assertNull(picker.pending)
            }
        }
    }

    @Test fun stagedCollisionOutputCanChooseAnotherFolderWithoutRepublishingSiblings() = runBlocking {
        Fixture().use { fixture ->
            val inputs = fixture.catalog(2)
            val baseline = snapshot(fixture.catalogStore)
            val prefix = "Vacación " + UUID.randomUUID().toString().take(8)
            val firstPng = "$prefix-001.png"
            val initialTree = Uri.parse("content://media/tree/batch")
            val freshTree = Uri.parse("content://media/tree/redirect-unpublished")
            val sentinel = byteArrayOf(12, 33, 40, 71, 98)
            val collisionName = Normalizer.normalize(firstPng.uppercase(Locale.ROOT), Normalizer.Form.NFD)
            val collision = fixture.media(collisionName, sentinel)
            fun displayName(uri: Uri): String = requireNotNull(fixture.resolver.query(
                uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null
            )).use {
                check(it.moveToFirst())
                it.getString(0)
            }
            val priorName = displayName(collision)
            assertTrue(priorName != firstPng && Normalizer.normalize(priorName, Normalizer.Form.NFC)
                .equals(firstPng, ignoreCase = true))

            fun readJournal(jobId: UUID): RegularBatchExport.Snapshot {
                val directory = File(fixture.storage.filesDir, RegularBatchExportStore.DIRECTORY_NAME)
                val journal = File(File(directory, jobId.toString()), RegularBatchExportStore.PUBLISHED_FILE_NAME)
                return journal.inputStream().use { RegularBatchExportCodec.read(it).job.snapshot }
            }

            val delegate = MediaDocuments(fixture)
            var selectedJobId: UUID? = null
            var beforeFreshCreate: RegularBatchExport.Snapshot? = null
            val documents = object : RegularBatchDocuments by delegate {
                override fun create(
                    plan: RegularBatchExport.OutputPlan, beforeCreate: () -> Unit
                ): RegularBatchExport.Destination {
                    if (plan.scopeUri == initialTree.toString() && plan.matchesFileName(displayName(collision))) {
                        throw IOException("This batch filename already exists. No existing file was changed.")
                    }
                    if (plan.scopeUri == freshTree.toString()) {
                        beforeFreshCreate = readJournal(requireNotNull(selectedJobId))
                    }
                    return delegate.create(plan, beforeCreate)
                }
            }
            val makeRunner: (Context) -> RegularBatchRunner = { RegularBatchRunner(it, documents) }
            val before = ActivityScenario.launch(MainActivity::class.java).use { host ->
                val picker = FolderPicker()
                mount(host, fixture, picker, makeRunner)
                openBatch()
                tap("PNG + JPEG")
                tap("Select all shown")
                touchTag("regular-batch-display-p3-png")
                compose.onNodeWithTag("regular-batch-display-p3-png").assertIsSelected()
                touchTag("regular-batch-naming")
                compose.onNodeWithTag("regular-batch-name-prefix").performScrollTo().performTextReplacement(prefix)
                touchTag("regular-batch-name-use")
                tap("Choose output folder…")
                deliver(picker, initialTree)
                await("3 of 4 verified", 60_000).assertIsDisplayed()
                await("This batch filename already exists. No existing file was changed.").assertIsDisplayed()
                requireNotNull(makeRunner(fixture.storage).active()).job
            }
            val allBefore = before.items.flatMap { it.outputs }
            val blocked = allBefore.single { it.plan.fileName == firstPng }
            val siblings = allBefore.filter { it.plan.id != blocked.plan.id }
            assertEquals(Phase.STAGED, blocked.phase)
            assertTrue(blocked.attempts.isEmpty())
            assertTrue(blocked.plan.displayP3Png)
            assertEquals(initialTree.toString(), blocked.plan.scopeUri)
            assertEquals(3, siblings.size)
            assertTrue(siblings.all { it.phase == Phase.VERIFIED })
            val recordedStage = requireNotNull(blocked.stage)
            val stagedBytes = fixture.stage(before.jobId, recordedStage).readBytes()
            assertEquals(RegularBatchExport.Bytes(sha256(stagedBytes), stagedBytes.size.toLong()), recordedStage.bytes)
            val siblingBytes = siblings.associate { output ->
                val uri = Uri.parse(requireNotNull(output.publication).destination.uri)
                uri to fixture.read(uri)
            }
            assertEquals(3, delegate.createCalls)
            assertEquals(3, delegate.writeCalls)
            assertArrayEquals(sentinel, fixture.read(collision))

            val stale = runCatching {
                makeRunner(fixture.storage).redirectStaged(before.jobId, before.revision - 1, blocked.plan.id, freshTree)
            }.exceptionOrNull()
            assertEquals("This staged output changed. Choose its folder again.", stale?.message)
            assertEquals(before.snapshot, readJournal(before.jobId))
            assertEquals(1, delegate.scopeClaims)

            selectedJobId = before.jobId
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                val picker = FolderPicker()
                mount(host, fixture, picker, makeRunner)
                openBatch()
                await("3 of 4 verified").assertIsDisplayed()
                assertEquals(before.snapshot, requireNotNull(makeRunner(fixture.storage).active()).job.snapshot)
                compose.onNodeWithTag("regular-batch-outputs").performScrollToKey(blocked.plan.id)
                tap("Choose another folder for this output")
                deliver(picker, freshTree)
                await("4 of 4 verified", 60_000).assertIsDisplayed()
            }
            val movedPlan = blocked.plan.copy(scopeUri = freshTree.toString())
            val movedItems = before.items.map { item ->
                item.copy(outputs = item.outputs.map { if (it.plan.id == blocked.plan.id) it.copy(plan = movedPlan) else it })
            }
            assertEquals(before.snapshot.copy(revision = before.revision + 1, items = movedItems), beforeFreshCreate)
            val completed = requireNotNull(makeRunner(fixture.storage).active()).job
            assertEquals(before.jobId, completed.jobId)
            assertEquals(before.snapshot.numberedNames, completed.snapshot.numberedNames)
            assertEquals(before.items.map { it.copy(outputs = emptyList()) },
                completed.items.map { it.copy(outputs = emptyList()) })
            assertEquals(siblings, completed.items.flatMap { it.outputs }.filter { it.plan.id != blocked.plan.id })
            val delivered = requireNotNull(completed.output(blocked.plan.id))
            assertEquals(Phase.VERIFIED, delivered.phase)
            assertEquals(movedPlan, delivered.plan)
            assertEquals(recordedStage, delivered.stage)
            val attempt = delivered.attempts.single()
            val receipt = requireNotNull(delivered.publication)
            assertEquals(freshTree.toString(), attempt.destination.scopeUri)
            assertEquals(attempt.id, receipt.attemptId)
            assertEquals(attempt.destination, receipt.destination)
            assertEquals(recordedStage.bytes, receipt.independentlyRead)
            val destination = Uri.parse(receipt.destination.uri)
            assertEquals(delegate.created.getValue(blocked.plan.id), destination)
            assertEquals(firstPng, displayName(destination))
            val bytes = fixture.read(destination)
            assertArrayEquals(stagedBytes, bytes)
            val dimensions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, dimensions)
            assertEquals("image/png", dimensions.outMimeType)
            assertEquals(3, dimensions.outWidth)
            assertEquals(2, dimensions.outHeight)
            DataInputStream(bytes.inputStream()).use { png ->
                assertEquals(0x89504E470D0A1A0AUL.toLong(), png.readLong())
                assertEquals(13, png.readInt())
                assertEquals("IHDR", ByteArray(4).also(png::readFully).toString(Charsets.US_ASCII))
                png.readFully(ByteArray(17))
                val size = png.readInt()
                assertTrue(size in 12..2_048)
                assertEquals("iCCP", ByteArray(4).also(png::readFully).toString(Charsets.US_ASCII))
                val chunk = ByteArray(size).also(png::readFully)
                val header = "Display P3".toByteArray(Charsets.US_ASCII) + byteArrayOf(0, 0)
                assertArrayEquals(header, chunk.copyOfRange(0, header.size))
                val icc = InflaterInputStream(chunk.inputStream(header.size, chunk.size - header.size))
                    .use { it.readBytes() }
                assertEquals("f8ca23ac787e3ea2da1a82b85d2c08c1da3999cb7a6a6eb57ef85116f631c436", sha256(icc))
            }
            assertEquals(completed.snapshot, readJournal(completed.jobId))
            assertEquals(4, delegate.createCalls)
            assertEquals(4, delegate.writeCalls)
            assertEquals(2, delegate.scopeClaims)
            assertEquals(priorName, displayName(collision))
            assertArrayEquals(sentinel, fixture.read(collision))
            siblingBytes.forEach { (uri, original) -> assertArrayEquals(original, fixture.read(uri)) }
            assertEquals(baseline.identity, snapshot(fixture.catalogStore).identity)
            inputs.uris.forEachIndexed { index, uri -> assertArrayEquals(inputs.sourceBytes[index], fixture.read(uri)) }
        }
    }

    @Test fun stagedCollisionOutputCanBeRenamedWithoutChangingItsFolderOrBytes() = runBlocking {
        Fixture().use { fixture ->
            val inputs = fixture.catalog(2)
            val baseline = snapshot(fixture.catalogStore)
            val suffix = UUID.randomUUID().toString().take(8)
            val prefix = "Vacación " + suffix
            val firstPng = "$prefix-001.png"
            val tree = Uri.parse("content://media/tree/batch")
            val reservedName = "Already reserved $suffix"
            val replacement = "Revised $suffix"
            val sentinel = byteArrayOf(12, 33, 40, 71, 98)
            val reservedBytes = byteArrayOf(22, 44, 66)
            val collision = fixture.media(Normalizer.normalize(firstPng.uppercase(Locale.ROOT), Normalizer.Form.NFD),
                sentinel)
            val reserved = fixture.media("$reservedName.png", reservedBytes)
            fun displayName(uri: Uri): String = requireNotNull(fixture.resolver.query(
                uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null
            )).use {
                check(it.moveToFirst())
                it.getString(0)
            }
            val displayNames = listOf(collision, reserved).associateWith(::displayName)
            assertTrue(Normalizer.normalize(displayNames.getValue(collision), Normalizer.Form.NFC)
                .equals(firstPng, ignoreCase = true))

            fun readJournal(jobId: UUID): RegularBatchExport.Snapshot {
                val root = File(fixture.storage.filesDir, RegularBatchExportStore.DIRECTORY_NAME)
                val journal = File(File(root, jobId.toString()), RegularBatchExportStore.PUBLISHED_FILE_NAME)
                return journal.inputStream().use { RegularBatchExportCodec.read(it).job.snapshot }
            }
            val delegate = MediaDocuments(fixture)
            var jobForRename: UUID? = null
            var beforeRenameCreate: RegularBatchExport.Snapshot? = null
            val documents = object : RegularBatchDocuments by delegate {
                override fun requireAvailableName(plan: RegularBatchExport.OutputPlan) {
                    assertEquals(tree.toString(), plan.scopeUri)
                    if (displayNames.values.any(plan::matchesFileName)) {
                        throw IOException("This batch filename already exists. No existing file was changed.")
                    }
                }

                override fun create(
                    plan: RegularBatchExport.OutputPlan, beforeCreate: () -> Unit
                ): RegularBatchExport.Destination {
                    requireAvailableName(plan)
                    if (plan.basenameOverride == replacement) {
                        beforeRenameCreate = readJournal(requireNotNull(jobForRename))
                    }
                    return delegate.create(plan, beforeCreate)
                }
            }
            val makeRunner: (Context) -> RegularBatchRunner = { RegularBatchRunner(it, documents) }
            val before = ActivityScenario.launch(MainActivity::class.java).use { host ->
                val picker = FolderPicker()
                mount(host, fixture, picker, makeRunner)
                openBatch()
                tap("PNG + JPEG")
                tap("Select all shown")
                touchTag("regular-batch-display-p3-png")
                touchTag("regular-batch-naming")
                compose.onNodeWithTag("regular-batch-name-prefix").performScrollTo().performTextReplacement(prefix)
                touchTag("regular-batch-name-use")
                tap("Choose output folder…")
                deliver(picker, tree)
                await("3 of 4 verified", 60_000).assertIsDisplayed()
                await("This batch filename already exists. No existing file was changed.").assertIsDisplayed()
                requireNotNull(makeRunner(fixture.storage).active()).job
            }
            jobForRename = before.jobId
            val blocked = before.items.flatMap { it.outputs }.single { it.plan.fileName == firstPng }
            val siblings = before.items.flatMap { it.outputs }.filter { it.plan.id != blocked.plan.id }
            val siblingPng = siblings.single { it.plan.settings.format == ImageExportFormat.PNG }
            val siblingBytes = siblings.associate { output ->
                val uri = Uri.parse(requireNotNull(output.publication).destination.uri)
                uri to fixture.read(uri)
            }
            val stage = requireNotNull(blocked.stage)
            val stagedBytes = fixture.stage(before.jobId, stage).readBytes()
            assertEquals(RegularBatchExport.Bytes(sha256(stagedBytes), stagedBytes.size.toLong()), stage.bytes)
            assertEquals(Phase.STAGED, blocked.phase)
            assertTrue(blocked.attempts.isEmpty())
            assertTrue(blocked.plan.displayP3Png)
            assertTrue(siblings.all { it.phase == Phase.VERIFIED })
            assertEquals(3, delegate.createCalls)
            assertEquals(3, delegate.writeCalls)
            assertEquals(1, delegate.scopeClaims)
            val stale = runCatching {
                makeRunner(fixture.storage).renameStaged(before.jobId, before.revision - 1, blocked.plan.id, replacement)
            }.exceptionOrNull()
            assertEquals("This staged output changed. Choose its name again.", stale?.message)
            assertEquals(before.snapshot, readJournal(before.jobId))

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, FolderPicker(), makeRunner)
                openBatch()
                await("3 of 4 verified").assertIsDisplayed()
                assertEquals(before.snapshot, readJournal(before.jobId))

                fun openRename(name: String) {
                    compose.onNodeWithTag("regular-batch-outputs").performScrollToKey(blocked.plan.id)
                    touchTag("regular-batch-rename-output-${blocked.plan.id}")
                    compose.onNodeWithTag("regular-batch-output-basename").assertIsDisplayed().performTextReplacement(name)
                }
                openRename("bad/name")
                compose.onNodeWithTag("regular-batch-apply-output-name").assertIsNotEnabled()
                assertEquals(before.snapshot, readJournal(before.jobId))
                compose.onNodeWithTag("regular-batch-output-basename")
                    .performTextReplacement(siblingPng.plan.fileName.removeSuffix(".png"))
                touchTag("regular-batch-apply-output-name")
                await("Choose a different name that no output in this folder uses.").assertIsDisplayed()
                assertEquals(before.snapshot, readJournal(before.jobId))

                openRename(reservedName.uppercase(Locale.ROOT))
                touchTag("regular-batch-apply-output-name")
                await("This batch filename already exists. No existing file was changed.").assertIsDisplayed()
                assertEquals(before.snapshot, readJournal(before.jobId))
                assertArrayEquals(stagedBytes, fixture.stage(before.jobId, stage).readBytes())
                assertEquals(3, delegate.createCalls)
                assertEquals(3, delegate.writeCalls)

                openRename(replacement)
                touchTag("regular-batch-apply-output-name")
                await("4 of 4 verified", 60_000).assertIsDisplayed()
            }
            val renamedPlan = blocked.plan.copy(basenameOverride = replacement)
            val renamedItems = before.items.map { item ->
                item.copy(outputs = item.outputs.map {
                    if (it.plan.id == blocked.plan.id) it.copy(plan = renamedPlan) else it
                })
            }
            assertEquals(before.snapshot.copy(revision = before.revision + 1, items = renamedItems), beforeRenameCreate)
            val finished = requireNotNull(makeRunner(fixture.storage).active()).job
            assertEquals(finished.snapshot, readJournal(before.jobId))
            assertEquals(before.snapshot.numberedNames, finished.snapshot.numberedNames)
            assertEquals(siblings, finished.items.flatMap { it.outputs }.filter { it.plan.id != blocked.plan.id })
            val delivered = requireNotNull(finished.output(blocked.plan.id))
            assertEquals(Phase.VERIFIED, delivered.phase)
            assertEquals(renamedPlan, delivered.plan)
            assertEquals(stage, delivered.stage)
            val attempt = delivered.attempts.single()
            val publication = requireNotNull(delivered.publication)
            assertEquals(tree.toString(), attempt.destination.scopeUri)
            assertEquals(attempt.id, publication.attemptId)
            assertEquals(attempt.destination, publication.destination)
            assertEquals(stage.bytes, publication.independentlyRead)
            val deliveredUri = Uri.parse(publication.destination.uri)
            assertEquals(delegate.created.getValue(blocked.plan.id), deliveredUri)
            assertEquals("$replacement.png", displayName(deliveredUri))
            val deliveredBytes = fixture.read(deliveredUri)
            assertArrayEquals(stagedBytes, deliveredBytes)
            val dimensions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(deliveredBytes, 0, deliveredBytes.size, dimensions)
            assertEquals("image/png", dimensions.outMimeType)
            assertEquals(3, dimensions.outWidth)
            assertEquals(2, dimensions.outHeight)
            assertEquals(4, delegate.createCalls)
            assertEquals(4, delegate.writeCalls)
            assertEquals(1, delegate.scopeClaims)
            assertEquals(displayNames.getValue(collision), displayName(collision))
            assertEquals(displayNames.getValue(reserved), displayName(reserved))
            assertArrayEquals(sentinel, fixture.read(collision))
            assertArrayEquals(reservedBytes, fixture.read(reserved))
            siblingBytes.forEach { (uri, original) -> assertArrayEquals(original, fixture.read(uri)) }
            assertEquals(baseline.identity, snapshot(fixture.catalogStore).identity)
            inputs.uris.forEachIndexed { index, uri -> assertArrayEquals(inputs.sourceBytes[index], fixture.read(uri)) }
        }
    }

    @Test fun renamedBatchOutputRestoresExactStageAfterALateCollision() = runBlocking {
        Fixture().use { fixture ->
            val input = fixture.catalog(1)
            val originalUri = input.uris.single()
            val originalBytes = input.sourceBytes.single()
            val baseline = snapshot(fixture.catalogStore)
            val suffix = UUID.randomUUID().toString().take(8)
            val prefix = "Restore $suffix"
            val renamed = "Reserved later $suffix"
            val tree = Uri.parse("content://media/tree/batch")
            val sentinel = byteArrayOf(9, 18, 27)
            val lateBytes = byteArrayOf(14, 28, 42)
            val firstName = "$prefix-001.png"
            val collision = fixture.media(firstName, sentinel)
            var lateCollision: Uri? = null
            var renameNameChecks = 0
            var renameCreateChecks = 0
            val delegate = MediaDocuments(fixture)
            val documents = object : RegularBatchDocuments by delegate {
                override fun requireAvailableName(plan: RegularBatchExport.OutputPlan) {
                    assertEquals(tree.toString(), plan.scopeUri)
                    if (plan.basenameOverride == renamed) renameNameChecks++
                }

                override fun create(
                    plan: RegularBatchExport.OutputPlan, beforeCreate: () -> Unit
                ): RegularBatchExport.Destination {
                    if (plan.matchesFileName(firstName)) {
                        throw IOException("This batch filename already exists. No existing file was changed.")
                    }
                    if (plan.basenameOverride == renamed && ++renameCreateChecks == 1) {
                        assertEquals(1, renameNameChecks)
                        lateCollision = fixture.media(plan.fileName, lateBytes)
                        throw IOException("A file appeared before this batch output could be created.")
                    }
                    return delegate.create(plan, beforeCreate)
                }
            }
            val makeRunner: (Context) -> RegularBatchRunner = { RegularBatchRunner(it, documents) }
            lateinit var renamedSnapshot: RegularBatchExport.Snapshot
            lateinit var stagedBytes: ByteArray
            lateinit var outputId: UUID
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                val picker = FolderPicker()
                mount(host, fixture, picker, makeRunner)
                openBatch()
                tap("PNG + JPEG")
                tap("Select all shown")
                touchTag("regular-batch-display-p3-png")
                touchTag("regular-batch-naming")
                compose.onNodeWithTag("regular-batch-name-prefix").performScrollTo().performTextReplacement(prefix)
                touchTag("regular-batch-name-use")
                tap("Choose output folder…")
                deliver(picker, tree)
                await("1 of 2 verified", 60_000).assertIsDisplayed()
                await("This batch filename already exists. No existing file was changed.").assertIsDisplayed()
                val before = requireNotNull(makeRunner(fixture.storage).active()).job
                val blocked = before.items.single().outputs.single { it.plan.fileName == firstName }
                outputId = blocked.plan.id
                val stage = requireNotNull(blocked.stage)
                stagedBytes = fixture.stage(before.jobId, stage).readBytes()
                compose.onNodeWithTag("regular-batch-outputs").performScrollToKey(outputId)
                touchTag("regular-batch-rename-output-$outputId")
                compose.onNodeWithTag("regular-batch-output-basename").performTextReplacement(renamed)
                touchTag("regular-batch-apply-output-name")
                await("A file appeared before this batch output could be created.").assertIsDisplayed()
                val retained = requireNotNull(makeRunner(fixture.storage).active())
                val expected = blocked.copy(plan = blocked.plan.copy(basenameOverride = renamed))
                val expectedItems = before.items.map { item ->
                    item.copy(outputs = item.outputs.map { if (it.plan.id == outputId) expected else it })
                }
                assertEquals(before.snapshot.copy(revision = before.revision + 1, items = expectedItems),
                    retained.job.snapshot)
                assertTrue(retained.unresolvedCreations.isEmpty())
                assertEquals(1, delegate.createCalls)
                assertEquals(1, delegate.writeCalls)
                renamedSnapshot = retained.job.snapshot
                assertArrayEquals(stagedBytes, fixture.stage(before.jobId, stage).readBytes())
                check(fixture.stage(before.jobId, stage).delete())
            }
            val competing = requireNotNull(lateCollision)
            assertArrayEquals(lateBytes, fixture.read(competing))
            fixture.removeOwned(competing)
            val retainedOutput = renamedSnapshot.items.single().outputs.single { it.plan.id == outputId }
            val originalStage = requireNotNull(retainedOutput.stage)
            val marker = File(fixture.stage(renamedSnapshot.jobId, originalStage).parentFile, "$outputId.creation")
            assertFalse(marker.exists())

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, FolderPicker(), makeRunner)
                openBatch()
                await("1 of 2 verified").assertIsDisplayed()
                assertEquals(renamedSnapshot, requireNotNull(makeRunner(fixture.storage).active()).job.snapshot)
                fun resume() {
                    compose.onNodeWithTag("regular-batch-outputs").performScrollToKey(outputId)
                    val tag = "regular-batch-resume-output-$outputId"
                    compose.waitUntil(15_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
                    touchTag(tag)
                }
                try {
                    fixture.replace(originalUri, originalBytes.copyOf().apply {
                        this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte()
                    })
                    resume()
                    await("Could not restore the original staged bytes. No file was created.").assertIsDisplayed()
                    assertEquals(renamedSnapshot, requireNotNull(makeRunner(fixture.storage).active()).job.snapshot)
                    assertEquals(1, renameCreateChecks)
                    assertEquals(1, delegate.createCalls)
                    assertEquals(1, delegate.writeCalls)
                    assertFalse(marker.exists())
                } finally {
                    fixture.replace(originalUri, originalBytes)
                }
                resume()
                await("2 of 2 verified", 60_000).assertIsDisplayed()
            }

            val completed = requireNotNull(makeRunner(fixture.storage).active()).job
            val restored = requireNotNull(completed.output(outputId))
            assertEquals(Phase.VERIFIED, restored.phase)
            assertEquals(retainedOutput.plan, restored.plan)
            assertEquals(originalStage, restored.stage)
            val attempt = restored.attempts.single()
            val published = requireNotNull(restored.publication)
            assertEquals(attempt.id, published.attemptId)
            assertEquals(retainedOutput.plan.scopeUri, published.destination.scopeUri)
            assertEquals(originalStage.bytes, published.independentlyRead)
            assertArrayEquals(stagedBytes, fixture.read(Uri.parse(published.destination.uri)))
            assertEquals(renamedSnapshot.items.single().outputs.single { it.plan.id != outputId },
                completed.items.single().outputs.single { it.plan.id != outputId })
            assertEquals(2, renameCreateChecks)
            assertEquals(2, delegate.createCalls)
            assertEquals(2, delegate.writeCalls)
            assertEquals(1, delegate.scopeClaims)
            assertFalse(marker.exists())
            assertArrayEquals(sentinel, fixture.read(collision))
            assertArrayEquals(originalBytes, fixture.read(originalUri))
            assertEquals(baseline.identity, snapshot(fixture.catalogStore).identity)
        }
    }

    @Test fun deliverySizesStayFrozenAndShownAfterColdBatchResume() = runBlocking {
        verifyOrdinaryDeliverySizes(null)
    }

    @Test fun customJpegBatchDimensionsSurviveColdRetryWithTheVerifiedPngUntouched() = runBlocking {
        verifyOrdinaryDeliverySizes(ExportPixelSize(72, 64))
    }

    private suspend fun verifyOrdinaryDeliverySizes(custom: ExportPixelSize?) {
        val preset = if (custom == null) SocialPreset.INSTAGRAM_SQUARE else SocialPreset.ORIGINAL
        val width = custom?.width ?: preset.width
        val height = custom?.height ?: preset.height
        val summary = "PNG Original · JPEG $width × $height · 1 selected · 2 files"
        Fixture().use { fixture ->
            val inputs = fixture.catalog(1)
            val collectionId = UUID.randomUUID()
            val saved = snapshot(fixture.catalogStore)
            val collection = saved.catalog.createSmartCollection(collectionId, "Size proof",
                RegularCatalog.SmartRule(flag = RegularCatalog.Flag.UNFLAGGED)) as RegularCatalog.Update.Accepted
            assertTrue(fixture.catalogStore.commit(saved.identity, collection.catalog) is RegularCatalogStore.Result.Ok)
            val catalog = snapshot(fixture.catalogStore)
            val source = requireNotNull(catalog.catalog.sourceAsset(inputs.targets.single().sourceAssetId))
            assertEquals(sha256(inputs.sourceBytes.single()), source.sha256)
            val documents = MediaDocuments(fixture)
            val lowSpace = AtomicBoolean(true)
            val makeRunner: (Context) -> RegularBatchRunner = { context ->
                RegularBatchRunner(context, documents) { path ->
                    if (lowSpace.get() && documents.writeCalls >= 1) 0L else path.usableSpace
                }
            }
            val tree = Uri.parse("content://media/tree/batch")
            val paused = ActivityScenario.launch(MainActivity::class.java).use { host ->
                val picker = FolderPicker()
                mount(host, fixture, picker, makeRunner)
                openBatch(collectionId)
                tap("PNG + JPEG")
                tap("Select all shown")
                await("Original size · 1 selected · 2 files").assertIsDisplayed()

                touchTag("regular-batch-output-sizes")
                touchTag("regular-batch-size-JPEG")
                touchTag("regular-batch-preset-INSTAGRAM_SQUARE")
                tap("Cancel")
                await("Original size · 1 selected · 2 files").assertIsDisplayed()

                touchTag("regular-batch-output-sizes")
                touchTag("regular-batch-size-JPEG")
                if (custom == null) touchTag("regular-batch-preset-INSTAGRAM_SQUARE")
                else verifyAndSetCustomBatchJpegSize(fixture.storage, custom)
                tap("Apply sizes")
                await(summary).assertIsDisplayed()
                val oldFolder = requireNotNull(await("Choose output folder…").assertIsEnabled()
                    .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                val quality = "regular-batch-jpeg-quality"
                compose.onNodeWithTag(quality).performScrollTo()
                await("JPEG quality · ${ExportSettings().quality}").assertIsDisplayed()
                touchTag(quality)
                touchTag("$quality-100")
                await("JPEG quality · 100").assertIsDisplayed()
                compose.runOnIdle {
                    assertTrue(oldFolder())
                    assertNull(picker.pending)
                }
                tap("Choose output folder…")
                deliver(picker, null)
                assertEquals(0, documents.createCalls)
                assertNull(makeRunner(fixture.storage).active())
                await(summary).assertIsDisplayed()
                tap("Choose output folder…")
                deliver(picker, tree)
                await("1 of 2 verified", 60_000).assertIsDisplayed()
                await("Retry storage and resume").assertIsDisplayed()
                await("Saved 3 × 2").assertIsDisplayed()
                requireNotNull(makeRunner(fixture.storage).active()).job
            }
            val (first, waiting) = paused.items.single().outputs
            assertEquals(source, paused.items.single().source)
            assertEquals(SocialPreset.ORIGINAL, first.plan.settings.preset)
            assertEquals(ExportSettings().quality, first.plan.settings.quality)
            assertEquals(RegularBatchExport.StagePixelSize(3, 2), first.stage?.pixelSize)
            assertEquals(preset, waiting.plan.settings.preset)
            assertEquals(custom, waiting.plan.settings.customSize)
            if (custom != null) assertNull(first.plan.settings.customSize)
            assertEquals(100, waiting.plan.settings.quality)
            assertEquals(Failure.LOW_STORAGE, waiting.failure)
            assertTrue(waiting.attempts.isEmpty())
            val pngReceipt = requireNotNull(first.publication)
            val pngUri = Uri.parse(pngReceipt.destination.uri)
            val png = fixture.read(pngUri)
            assertEquals(RegularBatchExport.Bytes(sha256(png), png.size.toLong()), pngReceipt.independentlyRead)
            val pngHeader = ByteBuffer.wrap(png)
            assertEquals(0x49484452, pngHeader.getInt(12))
            assertEquals(3, pngHeader.getInt(16))
            assertEquals(2, pngHeader.getInt(20))
            assertEquals(1, documents.createCalls)
            assertEquals(1, documents.writeCalls)

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, FolderPicker(), makeRunner)
                openBatch(collectionId)
                await("1 of 2 verified").assertIsDisplayed()
                await("Saved 3 × 2").assertIsDisplayed()
                compose.onNodeWithTag("regular-batch-outputs").performScrollToKey(waiting.plan.id)
                await("JPEG quality · 100").assertIsDisplayed()
                if (custom != null) await("Output: $width × $height").assertIsDisplayed()
                assertEquals(paused.snapshot, requireNotNull(makeRunner(fixture.storage).active()).job.snapshot)
                lowSpace.set(false)
                tap("Retry storage and resume")
                await("2 of 2 verified", 60_000).assertIsDisplayed()
                await("Saved $width × $height").assertIsDisplayed()
            }

            val completed = requireNotNull(makeRunner(fixture.storage).active()).job
            assertEquals(paused.jobId, completed.jobId)
            assertEquals(first, completed.output(first.plan.id))
            assertArrayEquals(png, fixture.read(pngUri))
            val second = requireNotNull(completed.output(waiting.plan.id))
            assertEquals(waiting.plan, second.plan)
            assertEquals(1, second.attempts.size)
            assertEquals(RegularBatchExport.StagePixelSize(width, height), second.stage?.pixelSize)
            val jpegReceipt = requireNotNull(second.publication)
            val jpegUri = Uri.parse(jpegReceipt.destination.uri)
            val jpeg = fixture.read(jpegUri)
            assertEquals(RegularBatchExport.Bytes(sha256(jpeg), jpeg.size.toLong()), jpegReceipt.independentlyRead)
            assertEquals(width to height, baselineJpegFrame(jpeg, expectedLumaDcQuantizer = 1))
            assertEquals(2, documents.createCalls)
            assertEquals(2, documents.writeCalls)
            assertEquals(1, documents.scopeClaims)
            assertTrue(jpegUri != pngUri && jpegUri != inputs.uris.single())

            val rendered = requireNotNull(BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size))
            val native = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
            try {
                assertEquals(width, rendered.width)
                assertEquals(height, rendered.height)
                val padding = rendered.getPixel(width / 2, if (custom == null) 20 else 2)
                val fixed = rendered.getPixel(width / 2, height / 2)
                val original = native.getPixel(1, 1)
                assertEquals(0xff203855.toInt(), original)
                for (shift in listOf(0, 8, 16)) {
                    assertTrue(((padding ushr shift) and 255) <= 2)
                    assertTrue(kotlin.math.abs(((fixed ushr shift) and 255) - ((original ushr shift) and 255)) < 14)
                }
                assertTrue((fixed and 0xffffff) > 0x121820)
            } finally {
                rendered.recycle()
                native.recycle()
            }
            assertArrayEquals(inputs.sourceBytes.single(), fixture.read(inputs.uris.single()))
            assertEquals(catalog.identity, snapshot(fixture.catalogStore).identity)
        }
    }

    @Test fun jpegBatchKeepsOptedInCatalogTitleAndCaptionAcrossColdRetry() = runBlocking {
        Fixture().use { fixture ->
            val inputs = fixture.catalog(1, copyright = "© GZ Studio")
            val itemId = inputs.targets.single().itemId
            val title = "Café & river"
            val caption = "Water <at dusk>\nCafé reunion."
            val start = snapshot(fixture.catalogStore)
            val initial = requireNotNull(start.catalog.item(itemId))
            val prepared = (start.catalog.updateItem(itemId, initial.version,
                initial.metadata.copy(name = title, description = caption)) as RegularCatalog.Update.Accepted).catalog
            assertTrue(fixture.catalogStore.commit(start.identity, prepared) is RegularCatalogStore.Result.Ok)
            val documents = MediaDocuments(fixture)
            val lowSpace = AtomicBoolean(true)
            val makeRunner: (Context) -> RegularBatchRunner = { context ->
                RegularBatchRunner(context, documents) { path ->
                    if (lowSpace.get() && documents.writeCalls >= 1) 0L else path.usableSpace
                }
            }
            val target = Uri.parse("content://media/tree/batch")
            val paused = ActivityScenario.launch(MainActivity::class.java).use { host ->
                val picker = FolderPicker()
                mount(host, fixture, picker, makeRunner)
                openBatch()
                tap("PNG + JPEG")
                tap("Select all shown")
                val titleChoice = compose.onNodeWithTag("regular-batch-embed-jpeg-title")
                titleChoice.performScrollTo().assertIsNotSelected()
                touchTag("regular-batch-embed-jpeg-title")
                titleChoice.assertIsSelected()
                touchTag("regular-batch-embed-jpeg-copyright")
                tap("Choose output folder…")
                deliver(picker, target)
                await("1 of 2 verified", 60_000).assertIsDisplayed()
                await("Retry storage and resume").assertIsDisplayed().assertIsEnabled()
                requireNotNull(makeRunner(fixture.storage).active()).job
            }
            val (png, jpeg) = paused.items.single().outputs
            assertEquals(Phase.VERIFIED, png.phase)
            assertEquals(Phase.FAILED, jpeg.phase)
            assertEquals(Failure.LOW_STORAGE, jpeg.failure)
            assertNull(jpeg.stage)
            assertTrue(jpeg.attempts.isEmpty())
            assertEquals(RegularCatalogXmp.TitleCaption(title, caption), jpeg.plan.jpegTitleCaption)
            assertEquals("© GZ Studio", jpeg.plan.jpegCopyrightNotice)
            assertNull(png.plan.jpegTitleCaption)
            assertEquals(1, documents.createCalls)

            val beforeEdit = snapshot(fixture.catalogStore)
            val item = requireNotNull(beforeEdit.catalog.item(itemId))
            val changed = (beforeEdit.catalog.updateItem(itemId, item.version, item.metadata.copy(
                name = "New title", description = "New caption", copyrightNotice = "© New"
            )) as RegularCatalog.Update.Accepted).catalog
            assertTrue(fixture.catalogStore.commit(beforeEdit.identity, changed) is RegularCatalogStore.Result.Ok)
            val completed = ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, FolderPicker(), makeRunner)
                openBatch()
                await("Retry storage and resume").assertIsDisplayed().assertIsEnabled()
                assertEquals(paused.snapshot, requireNotNull(makeRunner(fixture.storage).active()).job.snapshot)
                lowSpace.set(false)
                tap("Retry storage and resume")
                await("2 of 2 verified", 60_000).assertIsDisplayed()
                requireNotNull(makeRunner(fixture.storage).active()).job
            }

            assertEquals(png, completed.output(png.plan.id))
            val savedJpeg = requireNotNull(completed.output(jpeg.plan.id))
            assertEquals(jpeg.plan, savedJpeg.plan)
            val receipt = requireNotNull(savedJpeg.publication)
            val bytes = fixture.read(Uri.parse(receipt.destination.uri))
            val packet = requireNotNull(RegularJpegXmp.read(bytes.inputStream()))
            val metadata = RegularCatalogXmp.read(packet.inputStream())
            assertEquals(title, metadata.name)
            assertEquals(caption, metadata.description)
            assertEquals("© GZ Studio", metadata.copyrightNotice)
            assertNull(metadata.creditLine)
            assertNull(metadata.tags)
            assertNull(metadata.rating)
            assertEquals(receipt.independentlyRead, RegularBatchExport.Bytes(sha256(bytes), bytes.size.toLong()))
            assertEquals(2, documents.createCalls)
            assertEquals(2, documents.writeCalls)
            assertEquals("New caption", snapshot(fixture.catalogStore).catalog.item(itemId)?.metadata?.description)
            assertArrayEquals(inputs.sourceBytes.single(), fixture.read(inputs.uris.single()))
        }
    }

    @Test fun catalogSelectsEightBitTiffAndDeliversItsChosenSize() = runBlocking {
        Fixture().use { fixture ->
            val input = fixture.catalog(1)
            val documents = MediaDocuments(fixture)
            val target = Uri.parse("content://media/tree/batch")
            val makeRunner: (Context) -> RegularBatchRunner = { RegularBatchRunner(it, documents) }
            val chosen = ExportPixelSize(17, 13)

            val output = ActivityScenario.launch(MainActivity::class.java).use { host ->
                val picker = FolderPicker()
                mount(host, fixture, picker, makeRunner)
                openBatch()
                val tiff = await("8-bit TIFF")
                tiff.performScrollTo()
                tiff.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                tap("Select all shown")

                touchTag("regular-batch-output-sizes")
                touchTag("regular-batch-size-TIFF")
                setBatchCustomSize("TIFF", chosen)
                touchTag("regular-batch-background-TIFF")
                compose.onNodeWithTag("regular-batch-background-TIFF-TRANSPARENT").assertDoesNotExist()
                touchTag("regular-batch-background-TIFF-WHITE")
                tap("Apply sizes")
                await("TIFF 17 × 13 · 1 selected").assertIsDisplayed()
                tap("Choose output folder…")
                deliver(picker, target)
                await("1 of 1 verified", 60_000).assertIsDisplayed()
                await("Saved 17 × 13").assertIsDisplayed()
                requireNotNull(makeRunner(fixture.storage).active()).job.items.single().outputs.single()
            }

            assertEquals(ImageExportFormat.TIFF, output.plan.settings.format)
            assertEquals(chosen, output.plan.settings.customSize)
            assertEquals(ExportPlacement.FIT, output.plan.settings.placement)
            assertEquals(ExportBackground.WHITE, output.plan.settings.background)
            assertEquals(target.toString(), output.plan.scopeUri)
            assertFalse(output.plan.nativePrecision)
            assertEquals(Phase.VERIFIED, output.phase)
            assertEquals(RegularBatchExport.StagePixelSize(chosen.width, chosen.height), output.stage?.pixelSize)
            val receipt = requireNotNull(output.publication)
            val destination = Uri.parse(receipt.destination.uri)
            assertEquals(requireNotNull(documents.created[output.plan.id]), destination)
            val bytes = fixture.read(destination)
            assertEquals(RegularBatchExport.Bytes(sha256(bytes), bytes.size.toLong()), receipt.independentlyRead)
            val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(0x002a4949, header.getInt(0))
            val directory = header.getInt(4)
            assertEquals(chosen.width, header.getInt(directory + 2 + 8))
            assertEquals(chosen.height, header.getInt(directory + 2 + 12 + 8))
            assertNull(ordinaryTiffEntry(bytes, 700))
            assertEquals(1, documents.createCalls)
            assertEquals(1, documents.writeCalls)
            assertArrayEquals(input.sourceBytes.single(), fixture.read(input.uris.single()))
        }
    }

    @Test fun catalogJpegAndTiff8KeepSeparateSizesAndMetadataAcrossColdResume() = runBlocking {
        Fixture().use { fixture ->
            val sample = 112
            val copyright = "© Studio original"
            val title = "River & field"
            val caption = "After dusk <north bank>"
            val inputs = fixture.catalog(1, copyright = copyright, credit = "Unselected credit") { _ ->
                val bitmap = Bitmap.createBitmap(12, 6, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(Color.rgb(sample, sample, sample))
                    ByteArrayOutputStream().also { bytes ->
                        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
                    }.toByteArray()
                } finally { bitmap.recycle() }
            }
            val itemId = inputs.targets.single().itemId
            val baseline = snapshot(fixture.catalogStore)
            val item = requireNotNull(baseline.catalog.item(itemId))
            val labeled = (baseline.catalog.updateItem(itemId, item.version, item.metadata.copy(
                name = title, description = caption, tags = setOf("Catalog only"), rating = 4
            )) as RegularCatalog.Update.Accepted).catalog
            assertTrue(fixture.catalogStore.commit(baseline.identity, labeled) is RegularCatalogStore.Result.Ok)

            val jpegSize = ExportPixelSize(24, 20)
            val tiffSize = ExportPixelSize(20, 14)
            val prefix = "Delivery " + UUID.randomUUID().toString().take(8)
            val jpegName = "$prefix-001.${ImageExportFormat.JPEG.extension}"
            val tiffName = "$prefix-001.${ImageExportFormat.TIFF.extension}"
            val documents = MediaDocuments(fixture)
            val lowSpace = AtomicBoolean(true)
            val makeRunner: (Context) -> RegularBatchRunner = { context ->
                RegularBatchRunner(context, documents) { path ->
                    if (lowSpace.get() && documents.writeCalls >= 1) 0L else path.usableSpace
                }
            }
            val tree = Uri.parse("content://media/tree/batch")
            val paused = ActivityScenario.launch(MainActivity::class.java).use { host ->
                val picker = FolderPicker()
                mount(host, fixture, picker, makeRunner)
                openBatch()
                await("JPEG + 8-bit TIFF").performScrollTo().assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                tap("Select all shown")
                await("Original size · 1 selected · 2 files").assertIsDisplayed()

                val jpegText = compose.onNodeWithTag("regular-batch-embed-jpeg-title")
                jpegText.performScrollTo().assertIsNotSelected().assertTextContains("Embed JPEG title and caption")
                touchTag("regular-batch-embed-jpeg-title")
                jpegText.assertIsSelected()
                val tiffCopyright = compose.onNodeWithTag("regular-batch-tiff-copyright")
                tiffCopyright.performScrollTo().assertIsNotSelected().assertTextContains("Embed TIFF catalog copyright")
                touchTag("regular-batch-tiff-copyright")
                tiffCopyright.assertIsSelected()

                touchTag("regular-batch-jpeg-quality")
                touchTag("regular-batch-jpeg-quality-100")
                await("JPEG quality · 100").assertIsDisplayed()
                touchTag("regular-batch-output-sizes")
                touchTag("regular-batch-size-JPEG")
                setBatchCustomSize("JPEG", jpegSize)
                touchTag("regular-batch-size-TIFF")
                setBatchCustomSize("TIFF", tiffSize)
                touchTag("regular-batch-background-TIFF")
                touchTag("regular-batch-background-TIFF-WHITE")
                tap("Apply sizes")
                await("JPEG 24 × 20 · TIFF 20 × 14 · 1 selected · 2 files").assertIsDisplayed()

                touchTag("regular-batch-naming")
                compose.onNodeWithTag("regular-batch-name-prefix").performScrollTo().assertIsDisplayed()
                    .performTextReplacement(prefix)
                compose.onNodeWithTag("regular-batch-name-first").performScrollTo().assertIsDisplayed()
                    .assertTextContains("First photo · $jpegName · $tiffName")
                touchTag("regular-batch-name-use")
                await("Naming · Numbered prefix").assertIsDisplayed()
                tap("Choose output folder…")
                deliver(picker, tree)
                await("1 of 2 verified", 60_000).assertIsDisplayed()
                await("Retry storage and resume").assertIsDisplayed().assertIsEnabled()
                requireNotNull(makeRunner(fixture.storage).active()).job
            }

            val (jpeg, tiff) = paused.items.single().outputs
            assertEquals(prefix, paused.snapshot.numberedNames?.prefix)
            assertEquals(paused.snapshot, assertBatchJournalVersion(fixture, paused.jobId, 24).snapshot)
            assertEquals(
                ExportSettings(quality = 100, format = ImageExportFormat.JPEG, preset = SocialPreset.ORIGINAL,
                    placement = ExportPlacement.FIT, background = ExportBackground.BLACK, customSize = jpegSize),
                jpeg.plan.settings
            )
            assertEquals(
                ExportSettings(format = ImageExportFormat.TIFF, preset = SocialPreset.ORIGINAL,
                    placement = ExportPlacement.FIT, background = ExportBackground.WHITE, customSize = tiffSize),
                tiff.plan.settings
            )
            assertEquals(Phase.VERIFIED, jpeg.phase)
            assertEquals(RegularBatchExport.StagePixelSize(jpegSize.width, jpegSize.height), jpeg.stage?.pixelSize)
            assertFalse(tiff.plan.nativePrecision)
            assertEquals(Phase.FAILED, tiff.phase)
            assertEquals(Failure.LOW_STORAGE, tiff.failure)
            assertNull(tiff.stage)
            assertTrue(tiff.attempts.isEmpty())
            assertEquals(RegularCatalogXmp.TitleCaption(title, caption), jpeg.plan.jpegTitleCaption)
            assertNull(jpeg.plan.jpegCreditLine)
            assertNull(jpeg.plan.jpegCopyrightNotice)
            val tiffMetadata = requireNotNull(tiff.plan.ordinaryCatalogMetadata)
            assertEquals(RegularJpegRights(copyrightNotice = copyright), tiffMetadata.rights)
            assertNull(tiffMetadata.titleCaption)
            assertEquals(1, documents.createCalls)
            assertEquals(1, documents.writeCalls)

            fun readVerified(output: RegularBatchExport.Output, filename: String): ByteArray {
                assertEquals(filename, output.plan.fileName)
                assertEquals(tree.toString(), output.plan.scopeUri)
                assertEquals(Phase.VERIFIED, output.phase)
                assertEquals(1, output.attempts.size)
                val publication = requireNotNull(output.publication)
                val uri = Uri.parse(publication.destination.uri)
                assertEquals(documents.created.getValue(output.plan.id), uri)
                requireNotNull(fixture.resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                    null, null, null)).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(filename, cursor.getString(0))
                }
                val bytes = fixture.read(uri)
                assertEquals(RegularBatchExport.Bytes(sha256(bytes), bytes.size.toLong()), publication.independentlyRead)
                return bytes
            }

            val jpegBefore = readVerified(jpeg, jpegName)
            val current = snapshot(fixture.catalogStore)
            val currentItem = requireNotNull(current.catalog.item(itemId))
            val changed = (current.catalog.updateItem(itemId, currentItem.version, currentItem.metadata.copy(
                name = "Updated title", description = "Updated caption", copyrightNotice = "© Updated"
            )) as RegularCatalog.Update.Accepted).catalog
            assertTrue(fixture.catalogStore.commit(current.identity, changed) is RegularCatalogStore.Result.Ok)

            val completed = ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, FolderPicker(), makeRunner)
                openBatch()
                await("1 of 2 verified").assertIsDisplayed()
                await("Retry storage and resume").assertIsDisplayed().assertIsEnabled()
                assertEquals(paused.snapshot, requireNotNull(makeRunner(fixture.storage).active()).job.snapshot)
                lowSpace.set(false)
                tap("Retry storage and resume")
                await("2 of 2 verified", 60_000).assertIsDisplayed()
                requireNotNull(makeRunner(fixture.storage).active()).job
            }

            assertEquals(paused.jobId, completed.jobId)
            assertEquals(jpeg, completed.output(jpeg.plan.id))
            val savedTiff = requireNotNull(completed.output(tiff.plan.id))
            assertEquals(tiff.plan, savedTiff.plan)
            assertEquals(RegularBatchExport.StagePixelSize(tiffSize.width, tiffSize.height), savedTiff.stage?.pixelSize)
            assertArrayEquals(jpegBefore, readVerified(requireNotNull(completed.output(jpeg.plan.id)), jpegName))
            assertEquals(2, documents.createCalls)
            assertEquals(2, documents.writeCalls)
            assertEquals(1, documents.scopeClaims)
            assertArrayEquals(inputs.sourceBytes.single(), fixture.read(inputs.uris.single()))
            assertEquals("Updated caption", snapshot(fixture.catalogStore).catalog.item(itemId)?.metadata?.description)

            val jpegInfo = BitmapFactory.Options()
            val jpegPixels = requireNotNull(BitmapFactory.decodeByteArray(jpegBefore, 0, jpegBefore.size, jpegInfo))
            try {
                assertEquals("image/jpeg", jpegInfo.outMimeType)
                assertEquals(jpegSize.width, jpegPixels.width)
                assertEquals(jpegSize.height, jpegPixels.height)
                fun assertGray(pixel: Int, expected: Int) {
                    for (channel in listOf(Color.red(pixel), Color.green(pixel), Color.blue(pixel))) {
                        assertEquals(expected.toDouble(), channel.toDouble(), 4.0)
                    }
                }
                // The 2:1 gray source fills the central 24 × 12 band, leaving black Fit padding.
                assertGray(jpegPixels.getPixel(12, 10), sample)
                assertGray(jpegPixels.getPixel(12, 0), 0)
            } finally { jpegPixels.recycle() }
            val jpegPacket = requireNotNull(RegularJpegXmp.read(jpegBefore.inputStream()))
            val jpegFields = RegularCatalogXmp.read(jpegPacket.inputStream())
            assertEquals(title, jpegFields.name)
            assertEquals(caption, jpegFields.description)
            assertNull(jpegFields.creditLine)
            assertNull(jpegFields.copyrightNotice)
            assertNull(jpegFields.tags)
            assertNull(jpegFields.rating)

            val tiffBytes = readVerified(savedTiff, tiffName)
            val header = ByteBuffer.wrap(tiffBytes).order(ByteOrder.LITTLE_ENDIAN)
            fun entry(tag: Int) = requireNotNull(ordinaryTiffEntry(tiffBytes, tag))
            assertEquals(tiffSize.width, header.getInt(entry(256) + 8))
            assertEquals(tiffSize.height, header.getInt(entry(257) + 8))
            val bitsEntry = entry(258)
            assertEquals(3, header.getInt(bitsEntry + 4))
            val bits = header.getInt(bitsEntry + 8)
            repeat(3) { assertEquals(8, header.getShort(bits + 2 * it).toInt()) }
            val strip = header.getInt(entry(273) + 8)
            val stripSize = header.getInt(entry(279) + 8)
            assertEquals(tiffSize.width * tiffSize.height * 3, stripSize)
            assertTrue(strip >= 8 && strip.toLong() + stripSize <= tiffBytes.size)
            fun tiffPixel(x: Int, y: Int): List<Int> {
                val pixel = strip + (y * tiffSize.width + x) * 3
                return List(3) { channel -> tiffBytes[pixel + channel].toInt() and 255 }
            }
            // The TIFF's separate Fit setup adds white padding around a 20 × 10 gray band.
            assertEquals(listOf(sample, sample, sample), tiffPixel(10, 7))
            assertEquals(listOf(255, 255, 255), tiffPixel(10, 0))
            val xmp = entry(700)
            assertEquals(1, header.getShort(xmp + 2).toInt())
            val packetSize = header.getInt(xmp + 4)
            val packetStart = header.getInt(xmp + 8)
            assertTrue(packetSize > 4 && packetStart >= 8 && packetStart.toLong() + packetSize <= tiffBytes.size)
            val tiffFields = RegularCatalogXmp.read(tiffBytes.copyOfRange(packetStart, packetStart + packetSize).inputStream())
            assertEquals(copyright, tiffFields.copyrightNotice)
            assertNull(tiffFields.name)
            assertNull(tiffFields.description)
            assertNull(tiffFields.creditLine)
            assertNull(tiffFields.tags)
            assertNull(tiffFields.rating)
        }
    }

    @Test fun catalogTiff8FreezesSelectedFieldsAcrossColdRetry() = runBlocking {
        Fixture().use { fixture ->
            val copyright = "© GZ Studio"
            val title = "Café & river"
            val caption = "Water <at dusk>\nCafé reunion."
            val inputs = fixture.catalog(1, copyright = copyright, credit = "Credit left off")
            val itemId = inputs.targets.single().itemId
            val start = snapshot(fixture.catalogStore)
            val item = requireNotNull(start.catalog.item(itemId))
            val titled = (start.catalog.updateItem(itemId, item.version, item.metadata.copy(
                name = title, description = caption, tags = setOf("Catalog only"), rating = 4
            )) as RegularCatalog.Update.Accepted).catalog
            assertTrue(fixture.catalogStore.commit(start.identity, titled) is RegularCatalogStore.Result.Ok)

            val documents = MediaDocuments(fixture)
            val lowSpace = AtomicBoolean(true)
            val makeRunner: (Context) -> RegularBatchRunner = { context ->
                RegularBatchRunner(context, documents) { path -> if (lowSpace.get()) 0L else path.usableSpace }
            }
            val target = Uri.parse("content://media/tree/batch")
            val paused = ActivityScenario.launch(MainActivity::class.java).use { host ->
                val picker = FolderPicker()
                mount(host, fixture, picker, makeRunner)
                openBatch()
                await("8-bit TIFF").performScrollTo().assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                tap("Select all shown")
                val credit = compose.onNodeWithTag("regular-batch-tiff-credit")
                val copyrightChoice = compose.onNodeWithTag("regular-batch-tiff-copyright")
                val titleChoice = compose.onNodeWithTag("regular-batch-tiff-title")
                credit.performScrollTo().assertIsNotSelected()
                copyrightChoice.performScrollTo().assertIsNotSelected()
                titleChoice.performScrollTo().assertIsNotSelected()
                touchTag("regular-batch-tiff-copyright")
                touchTag("regular-batch-tiff-title")
                credit.performScrollTo().assertIsNotSelected()
                copyrightChoice.performScrollTo().assertIsSelected()
                titleChoice.performScrollTo().assertIsSelected()
                tap("Choose output folder…")
                deliver(picker, target)
                await("Retry storage and resume", 60_000).assertIsDisplayed().assertIsEnabled()
                requireNotNull(makeRunner(fixture.storage).active()).job
            }
            val pending = paused.items.single().outputs.single()
            assertEquals(ImageExportFormat.TIFF, pending.plan.settings.format)
            assertFalse(pending.plan.nativePrecision)
            assertEquals(Phase.FAILED, pending.phase)
            assertEquals(Failure.LOW_STORAGE, pending.failure)
            assertNull(pending.stage)
            assertTrue(pending.attempts.isEmpty())
            val frozen = requireNotNull(pending.plan.ordinaryCatalogMetadata)
            assertEquals(paused.snapshot, assertBatchJournalVersion(fixture, paused.jobId, 24).snapshot)
            assertEquals(RegularCatalogXmp.TitleCaption(title, caption), frozen.titleCaption)
            assertEquals(RegularJpegRights(copyrightNotice = copyright), frozen.rights)
            assertEquals(0, documents.createCalls)

            val beforeEdit = snapshot(fixture.catalogStore)
            val current = requireNotNull(beforeEdit.catalog.item(itemId))
            val renamed = (beforeEdit.catalog.updateItem(itemId, current.version, current.metadata.copy(
                name = "Changed title", description = "Changed caption", copyrightNotice = "Changed rights"
            )) as RegularCatalog.Update.Accepted).catalog
            assertTrue(fixture.catalogStore.commit(beforeEdit.identity, renamed) is RegularCatalogStore.Result.Ok)
            val delivered = ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, FolderPicker(), makeRunner)
                openBatch()
                await("Retry storage and resume").assertIsDisplayed().assertIsEnabled()
                assertEquals(paused.snapshot, requireNotNull(makeRunner(fixture.storage).active()).job.snapshot)
                lowSpace.set(false)
                tap("Retry storage and resume")
                await("1 of 1 verified", 60_000).assertIsDisplayed()
                requireNotNull(makeRunner(fixture.storage).active()).job.items.single().outputs.single()
            }

            assertEquals(pending.plan, delivered.plan)
            assertEquals(Phase.VERIFIED, delivered.phase)
            val receipt = requireNotNull(delivered.publication)
            val bytes = fixture.read(Uri.parse(receipt.destination.uri))
            assertEquals(RegularBatchExport.Bytes(sha256(bytes), bytes.size.toLong()), receipt.independentlyRead)
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val entry = requireNotNull(ordinaryTiffEntry(bytes, 700))
            assertEquals(1, buffer.getShort(entry + 2).toInt() and 0xffff)
            val packetLength = buffer.getInt(entry + 4)
            val packetStart = buffer.getInt(entry + 8)
            assertTrue(packetLength > 4 && packetStart >= 8 &&
                packetStart.toLong() + packetLength <= bytes.size)
            val metadata = RegularCatalogXmp.read(
                bytes.copyOfRange(packetStart, packetStart + packetLength).inputStream()
            )
            assertEquals(title, metadata.name)
            assertEquals(caption, metadata.description)
            assertEquals(copyright, metadata.copyrightNotice)
            assertNull(metadata.creditLine)
            assertNull(metadata.tags)
            assertNull(metadata.rating)

            val input = inputs.sourceBytes.single()
            val bitmap = requireNotNull(BitmapFactory.decodeByteArray(input, 0, input.size))
            try {
                assertEquals(bitmap.width, buffer.getInt(requireNotNull(ordinaryTiffEntry(bytes, 256)) + 8))
                assertEquals(bitmap.height, buffer.getInt(requireNotNull(ordinaryTiffEntry(bytes, 257)) + 8))
                val bitsEntry = requireNotNull(ordinaryTiffEntry(bytes, 258))
                assertEquals(3, buffer.getInt(bitsEntry + 4))
                val bits = buffer.getInt(bitsEntry + 8)
                repeat(3) { assertEquals(8, buffer.getShort(bits + it * 2).toInt()) }
                val strip = buffer.getInt(requireNotNull(ordinaryTiffEntry(bytes, 273)) + 8)
                val size = buffer.getInt(requireNotNull(ordinaryTiffEntry(bytes, 279)) + 8)
                val rgb = ByteArray(bitmap.width * bitmap.height * 3)
                assertEquals(rgb.size, size)
                repeat(bitmap.width * bitmap.height) { pixel ->
                    val expected = bitmap.getPixel(pixel % bitmap.width, pixel / bitmap.width)
                    rgb[pixel * 3] = Color.red(expected).toByte()
                    rgb[pixel * 3 + 1] = Color.green(expected).toByte()
                    rgb[pixel * 3 + 2] = Color.blue(expected).toByte()
                }
                assertArrayEquals(rgb, bytes.copyOfRange(strip, strip + size))
            } finally {
                bitmap.recycle()
            }
            assertEquals(1, documents.createCalls)
            assertEquals(1, documents.writeCalls)
            assertEquals("Changed caption", snapshot(fixture.catalogStore).catalog.item(itemId)?.metadata?.description)
            assertArrayEquals(input, fixture.read(inputs.uris.single()))
        }
    }

    private fun ordinaryTiffEntry(bytes: ByteArray, tag: Int): Int? {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x002a4949, buffer.getInt(0))
        val directory = buffer.getInt(4)
        val entryCount = buffer.getShort(directory).toInt() and 0xffff
        return (0 until entryCount).map { directory + 2 + 12 * it }
            .firstOrNull { (buffer.getShort(it).toInt() and 0xffff) == tag }
    }

    @Test fun catalogP3Png8FreezesSelectedFieldsWithoutChangingJpegAcrossColdRetry() = runBlocking {
        Fixture().use { fixture ->
            val input = seedPng8MetadataCatalog(fixture)
            val metadata = input.metadata
            val lowSpace = AtomicBoolean(true)
            val documents = MediaDocuments(fixture)
            val makeRunner: (Context) -> RegularBatchRunner = { context ->
                RegularBatchRunner(context, documents) { path -> if (lowSpace.get()) 0L else path.usableSpace }
            }
            val paused = ActivityScenario.launch(MainActivity::class.java).use { host ->
                val picker = FolderPicker()
                mount(host, fixture, picker, makeRunner)
                openBatch()
                tap("PNG + JPEG")
                tap("Select all shown")
                touchTag("regular-batch-display-p3-png")
                compose.onNodeWithTag("regular-batch-display-p3-png").assertIsSelected()
                val credit = compose.onNodeWithTag("regular-batch-png-credit")
                val copyright = compose.onNodeWithTag("regular-batch-png-copyright")
                val title = compose.onNodeWithTag("regular-batch-png-title")
                credit.performScrollTo().assertIsNotSelected()
                copyright.performScrollTo().assertIsNotSelected()
                title.performScrollTo().assertIsNotSelected()
                touchTag("regular-batch-png-copyright")
                touchTag("regular-batch-png-title")
                credit.performScrollTo().assertIsNotSelected()
                copyright.performScrollTo().assertIsSelected()
                title.performScrollTo().assertIsSelected()
                compose.onNodeWithTag("regular-batch-embed-jpeg-title").performScrollTo().assertIsNotSelected()
                tap("Choose output folder…")
                deliver(picker, Uri.parse("content://media/tree/batch"))
                await("Retry storage and resume", 60_000).assertIsDisplayed().assertIsEnabled()
                requireNotNull(makeRunner(fixture.storage).active()).job
            }

            val originalItem = paused.items.single()
            assertEquals(input.source, originalItem.source)
            val (pendingPng, pendingJpeg) = originalItem.outputs
            assertEquals(ImageExportFormat.PNG, pendingPng.plan.settings.format)
            assertTrue(pendingPng.plan.displayP3Png)
            assertFalse(pendingPng.plan.nativePrecision)
            assertEquals(Phase.FAILED, pendingPng.phase)
            assertEquals(Failure.LOW_STORAGE, pendingPng.failure)
            assertNull(pendingPng.stage)
            assertTrue(pendingPng.attempts.isEmpty())
            val frozen = requireNotNull(pendingPng.plan.ordinaryCatalogMetadata)
            assertEquals(RegularJpegRights(copyrightNotice = metadata.copyrightNotice), frozen.rights)
            val frozenText = RegularCatalogXmp.TitleCaption(metadata.name, metadata.description)
            assertEquals(frozenText, frozen.titleCaption)
            assertEquals(ImageExportFormat.JPEG, pendingJpeg.plan.settings.format)
            assertEquals(Phase.PLANNED, pendingJpeg.phase)
            assertNull(pendingJpeg.plan.ordinaryCatalogMetadata)
            assertNull(pendingJpeg.plan.jpegCreditLine)
            assertNull(pendingJpeg.plan.jpegCopyrightNotice)
            assertNull(pendingJpeg.plan.jpegTitleCaption)
            assertEquals(0, documents.createCalls)
            val savedJob = assertBatchJournalVersion(fixture, paused.jobId, 25)
            assertEquals(paused.snapshot, savedJob.snapshot)

            val current = snapshot(fixture.catalogStore)
            val item = requireNotNull(current.catalog.item(input.itemId))
            val changed = (current.catalog.updateItem(item.id, item.version, item.metadata.copy(
                name = "Changed PNG title", description = "Changed PNG caption",
                creditLine = "Changed PNG credit", copyrightNotice = "Changed PNG copyright"
            )) as RegularCatalog.Update.Accepted).catalog
            assertTrue(fixture.catalogStore.commit(current.identity, changed) is RegularCatalogStore.Result.Ok)
            val finished = ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, FolderPicker(), makeRunner)
                openBatch()
                await("Retry storage and resume").assertIsDisplayed().assertIsEnabled()
                assertEquals(paused.snapshot, requireNotNull(makeRunner(fixture.storage).active()).job.snapshot)
                lowSpace.set(false)
                tap("Retry storage and resume")
                await("2 of 2 verified", 60_000).assertIsDisplayed()
                requireNotNull(makeRunner(fixture.storage).active()).job
            }

            assertEquals(paused.jobId, finished.jobId)
            val (png, jpeg) = finished.items.single().outputs
            assertEquals(pendingPng.plan, png.plan)
            assertEquals(pendingJpeg.plan, jpeg.plan)
            assertEquals(Phase.VERIFIED, png.phase)
            assertEquals(Phase.VERIFIED, jpeg.phase)
            val pngReceipt = requireNotNull(png.publication)
            val pngBytes = fixture.read(Uri.parse(pngReceipt.destination.uri))
            assertEquals(RegularBatchExport.Bytes(sha256(pngBytes), pngBytes.size.toLong()), pngReceipt.independentlyRead)
            val (plainPng, packet) = separatePng8CatalogMetadata(pngBytes)
            assertDisplayP3BatchPng(plainPng)
            assertNativeCatalogText(packet, frozenText)
            val observed = RegularCatalogXmp.read(packet.inputStream())
            assertEquals(metadata.copyrightNotice, observed.copyrightNotice)
            assertNull(observed.creditLine)
            assertNull(observed.tags)
            assertNull(observed.rating)

            val jpegReceipt = requireNotNull(jpeg.publication)
            assertNotEquals(pngReceipt.destination.uri, jpegReceipt.destination.uri)
            val jpegBytes = fixture.read(Uri.parse(jpegReceipt.destination.uri))
            assertEquals(RegularBatchExport.Bytes(sha256(jpegBytes), jpegBytes.size.toLong()), jpegReceipt.independentlyRead)
            assertEquals(3 to 2, baselineJpegFrame(jpegBytes))
            assertNull(RegularJpegXmp.read(jpegBytes.inputStream()))
            assertEquals(2, documents.createCalls)
            assertEquals(2, documents.writeCalls)
            assertEquals("Changed PNG caption", snapshot(fixture.catalogStore).catalog.item(input.itemId)?.metadata?.description)
            assertArrayEquals(input.bytes, fixture.read(Uri.parse(input.source.uri)))
        }
    }

    @Test fun catalogSrgbPng8WritesOnlySelectedCreditAndKeepsRgba8() = runBlocking {
        Fixture().use { fixture ->
            val input = seedPng8MetadataCatalog(fixture)
            val documents = MediaDocuments(fixture)
            val makeRunner: (Context) -> RegularBatchRunner = { context -> RegularBatchRunner(context, documents) }
            val finished = ActivityScenario.launch(MainActivity::class.java).use { host ->
                val picker = FolderPicker()
                mount(host, fixture, picker, makeRunner)
                openBatch()
                tap("PNG")
                tap("Select all shown")
                compose.onNodeWithTag("regular-batch-display-p3-png").performScrollTo().assertIsNotSelected()
                touchTag("regular-batch-png-credit")
                compose.onNodeWithTag("regular-batch-png-credit").assertIsSelected()
                compose.onNodeWithTag("regular-batch-png-copyright").performScrollTo().assertIsNotSelected()
                compose.onNodeWithTag("regular-batch-png-title").performScrollTo().assertIsNotSelected()
                tap("Choose output folder…")
                deliver(picker, Uri.parse("content://media/tree/batch"))
                await("1 of 1 verified", 60_000).assertIsDisplayed()
                requireNotNull(makeRunner(fixture.storage).active()).job
            }
            val output = finished.items.single().outputs.single()
            assertEquals(ImageExportFormat.PNG, output.plan.settings.format)
            assertFalse(output.plan.displayP3Png)
            assertFalse(output.plan.nativePrecision)
            val frozen = requireNotNull(output.plan.ordinaryCatalogMetadata)
            assertEquals(RegularJpegRights(creditLine = input.metadata.creditLine), frozen.rights)
            assertNull(frozen.titleCaption)
            assertEquals(Phase.VERIFIED, output.phase)
            assertEquals(finished.snapshot, assertBatchJournalVersion(fixture, finished.jobId, 25).snapshot)
            val receipt = requireNotNull(output.publication)
            val bytes = fixture.read(Uri.parse(receipt.destination.uri))
            assertEquals(RegularBatchExport.Bytes(sha256(bytes), bytes.size.toLong()), receipt.independentlyRead)
            val (plainPng, packet) = separatePng8CatalogMetadata(bytes)
            val header = ByteBuffer.wrap(plainPng).order(ByteOrder.BIG_ENDIAN)
            assertEquals(3, header.getInt(16))
            assertEquals(2, header.getInt(20))
            assertEquals(8, header.get(24).toInt())
            assertEquals(6, header.get(25).toInt())
            val decoded = requireNotNull(BitmapFactory.decodeByteArray(plainPng, 0, plainPng.size))
            try {
                assertTrue(decoded.colorSpace?.isSrgb == true)
                val expected = intArrayOf(Color.RED, 0xadff0000.toInt(), Color.BLACK)
                val row = IntArray(3)
                repeat(2) { y ->
                    decoded.getPixels(row, 0, 3, 0, y, 3, 1)
                    assertArrayEquals(expected, row)
                }
            } finally {
                decoded.recycle()
            }
            assertNativeCatalogText(packet, null)
            val observed = RegularCatalogXmp.read(packet.inputStream())
            assertEquals(input.metadata.creditLine, observed.creditLine)
            assertNull(observed.copyrightNotice)
            assertNull(observed.tags)
            assertNull(observed.rating)
            assertEquals(1, documents.createCalls)
            assertEquals(1, documents.writeCalls)
            assertArrayEquals(input.bytes, fixture.read(Uri.parse(input.source.uri)))
        }
    }

    private data class Png8CatalogInput(
        val itemId: UUID,
        val source: RegularCatalog.SourceAsset,
        val metadata: RegularCatalog.Metadata,
        val bytes: ByteArray
    )

    private suspend fun seedPng8MetadataCatalog(fixture: Fixture): Png8CatalogInput {
        val sourceBytes = ByteArrayOutputStream().also { out ->
            val image = Bitmap.createBitmap(3, 2, Bitmap.Config.ARGB_8888)
            try {
                val pixels = intArrayOf(Color.RED, 0xadff0000.toInt(), Color.BLACK)
                repeat(2) { y -> image.setPixels(pixels, 0, 3, 0, y, 3, 1) }
                assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, out))
            } finally {
                image.recycle()
            }
        }.toByteArray()
        val uri = fixture.media("batch-png-meta-" + UUID.randomUUID() + ".png", sourceBytes)
        val source = RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(), sha256(sourceBytes),
            sourceBytes.size.toLong())
        val id = UUID.randomUUID()
        val original = (RegularCatalog.empty().importOriginal(
            source, id, UUID.randomUUID(), "Café & river", EditDocument()
        ) as RegularCatalog.Update.Accepted).catalog
        val item = requireNotNull(original.item(id))
        val metadata = item.metadata.copy(description = "Water <at dusk>\nCafé reunion.",
            creditLine = "GZ Catalog credit", copyrightNotice = "© GZ Catalog", tags = setOf("Catalog only"), rating = 4)
        val catalog = (original.updateItem(id, item.version, metadata) as RegularCatalog.Update.Accepted).catalog
        assertTrue(fixture.catalogStore.commit(null, catalog) is RegularCatalogStore.Result.Ok)
        return Png8CatalogInput(id, source, metadata, sourceBytes)
    }

    private fun assertBatchJournalVersion(fixture: Fixture, jobId: UUID, expected: Int): RegularBatchExport {
        val root = File(fixture.storage.filesDir, RegularBatchExportStore.DIRECTORY_NAME)
        val journal = File(File(root, jobId.toString()), RegularBatchExportStore.PUBLISHED_FILE_NAME)
        DataInputStream(journal.inputStream()).use { header ->
            assertEquals(0x475a424a, header.readInt())
            assertEquals(expected, header.readUnsignedShort())
        }
        return journal.inputStream().use { RegularBatchExportCodec.read(it).job }
    }

    private fun separatePng8CatalogMetadata(bytes: ByteArray): Pair<ByteArray, ByteArray> {
        val image = ByteArrayOutputStream()
        val xmpHeader = "XML:com.adobe.xmp".toByteArray(Charsets.US_ASCII) + ByteArray(5)
        var packet: ByteArray? = null
        DataInputStream(bytes.inputStream()).use { input ->
            DataOutputStream(image).use { output ->
                val signature = input.readLong()
                assertEquals(0x89504E470D0A1A0AUL.toLong(), signature)
                output.writeLong(signature)
                while (true) {
                    val count = input.readInt()
                    assertTrue(count in 0..(input.available() - 8))
                    val type = ByteArray(4).also(input::readFully)
                    val data = ByteArray(count).also(input::readFully)
                    val crc = input.readInt()
                    assertEquals(CRC32().apply { update(type); update(data) }.value.toInt(), crc)
                    val kind = type.toString(Charsets.US_ASCII)
                    if (kind == "iTXt") {
                        assertNull(packet)
                        assertTrue(data.size > xmpHeader.size)
                        assertArrayEquals(xmpHeader, data.copyOfRange(0, xmpHeader.size))
                        packet = data.copyOfRange(xmpHeader.size, data.size)
                    } else {
                        output.writeInt(count)
                        output.write(type)
                        output.write(data)
                        output.writeInt(crc)
                    }
                    if (kind == "IEND") {
                        assertEquals(0, count)
                        assertEquals(-1, input.read())
                        break
                    }
                }
            }
        }
        return image.toByteArray() to requireNotNull(packet)
    }

    @Test fun catalogWebPVariantsPreserveAlphaAndReopenFrozenDelivery() = runBlocking {
        Fixture().use { fixture ->
            val width = 120
            val height = 40
            val pixels = IntArray(width * height) { index ->
                val x = index % width
                val y = index / width
                when {
                    x in 52..58 && y in 8..14 -> Color.TRANSPARENT
                    x < 40 -> Color.RED
                    x < 80 -> Color.GREEN
                    else -> Color.BLUE
                }
            }
            val sourceBytes = ByteArrayOutputStream().use { stream ->
                val bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
                try {
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
                    stream.toByteArray()
                } finally {
                    bitmap.recycle()
                }
            }
            val sourceUri = fixture.media("batch-webp-${UUID.randomUUID()}.png", sourceBytes)
            val source = RegularCatalog.SourceAsset(
                UUID.randomUUID(), sourceUri.toString(), sha256(sourceBytes), sourceBytes.size.toLong()
            )
            val catalog = (RegularCatalog.empty().importOriginal(
                source, UUID.randomUUID(), UUID.randomUUID(), "WebP source", EditDocument()
            ) as RegularCatalog.Update.Accepted).catalog
            assertTrue(fixture.catalogStore.commit(null, catalog) is RegularCatalogStore.Result.Ok)
            val catalogIdentity = snapshot(fixture.catalogStore).identity
            val documents = MediaDocuments(fixture)
            val target = Uri.parse("content://media/tree/batch")
            val makeRunner: (Context) -> RegularBatchRunner = { RegularBatchRunner(it, documents) }

            val (losslessJob, lossyJob) = ActivityScenario.launch(MainActivity::class.java).use { host ->
                val picker = FolderPicker()
                mount(host, fixture, picker, makeRunner)
                openBatch()
                compose.onNodeWithText("Lossless WebP").performScrollTo()
                tap("Lossless WebP")
                tap("Select all shown")
                val effort = "regular-batch-webp-lossless-effort"
                val losslessQuality = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    touchTag(effort)
                    touchTag("$effort-75")
                    75
                } else {
                    compose.onNodeWithTag(effort).assertDoesNotExist()
                    ExportSettings().quality
                }
                tap("Choose output folder…")
                deliver(picker, target)
                await("1 of 1 verified", 60_000).assertIsDisplayed()
                await("Saved 120 × 40").assertIsDisplayed()
                val first = requireNotNull(makeRunner(fixture.storage).active()).job
                assertEquals(losslessQuality, first.items.single().outputs.single().plan.settings.quality)

                tap("New batch")
                compose.onNodeWithText("WebP").performScrollTo()
                tap("WebP")
                val custom = ExportPixelSize(120, 80)
                touchTag("regular-batch-output-sizes")
                touchTag("regular-batch-size-WebP")
                setBatchCustomSize("WebP", custom)
                touchTag("regular-batch-background-WebP")
                touchTag("regular-batch-background-WebP-TRANSPARENT")
                tap("Apply sizes")
                val quality = "regular-batch-webp-quality"
                touchTag(quality)
                touchTag("$quality-80")
                await("WebP quality · 80").assertIsDisplayed()
                tap("Choose output folder…")
                deliver(picker, target)
                await("1 of 1 verified", 60_000).assertIsDisplayed()
                await("Saved 120 × 80").assertIsDisplayed()
                val second = requireNotNull(makeRunner(fixture.storage).active()).job
                val settings = second.items.single().outputs.single().plan.settings
                assertEquals(80, settings.quality)
                assertEquals(custom, settings.customSize)
                assertEquals(ExportBackground.TRANSPARENT, settings.background)
                first to second
            }

            for ((job, format, expectedHeight) in listOf(
                Triple(losslessJob, ImageExportFormat.WEBP_LOSSLESS, height),
                Triple(lossyJob, ImageExportFormat.WEBP, 80)
            )) {
                val item = job.items.single()
                val output = item.outputs.single()
                val receipt = requireNotNull(output.publication)
                val uri = Uri.parse(receipt.destination.uri)
                val bytes = fixture.read(uri)
                assertEquals(source, item.source)
                assertEquals(format, output.plan.settings.format)
                assertEquals("image/webp", fixture.resolver.getType(uri))
                assertTrue(output.plan.fileName.endsWith(".webp"))
                assertEquals(RegularBatchExport.StagePixelSize(width, expectedHeight), output.stage?.pixelSize)
                assertEquals(RegularBatchExport.Bytes(sha256(bytes), bytes.size.toLong()), receipt.independentlyRead)
                assertEquals(0x52494646, ByteBuffer.wrap(bytes).getInt(0))
                assertEquals(0x57454250, ByteBuffer.wrap(bytes).getInt(8))
                val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                try {
                    assertEquals(width, bitmap.width)
                    assertEquals(expectedHeight, bitmap.height)
                    if (format == ImageExportFormat.WEBP_LOSSLESS) {
                        val decoded = IntArray(pixels.size)
                        bitmap.getPixels(decoded, 0, width, 0, 0, width, height)
                        assertArrayEquals(pixels, decoded)
                    } else {
                        assertEquals(0, Color.alpha(bitmap.getPixel(55, 30)))
                        assertEquals(0, Color.alpha(bitmap.getPixel(60, 5)))
                        val red = bitmap.getPixel(15, 40)
                        assertEquals(255, Color.alpha(red))
                        assertTrue(Color.red(red) > 225 && Color.green(red) < 30 && Color.blue(red) < 30)
                    }
                } finally {
                    bitmap.recycle()
                }
            }

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, FolderPicker(), makeRunner)
                openBatch()
                await("1 of 1 verified").assertIsDisplayed()
                await("Saved 120 × 80").assertIsDisplayed()
            }
            val reopened = makeRunner(fixture.storage)
            assertEquals(lossyJob.snapshot, requireNotNull(reopened.active()).job.snapshot)
            assertEquals(lossyJob.snapshot, reopened.run(lossyJob.jobId) {}.job.snapshot)
            assertEquals(2, documents.createCalls)
            assertEquals(2, documents.writeCalls)
            assertArrayEquals(sourceBytes, fixture.read(sourceUri))
            assertEquals(catalogIdentity, snapshot(fixture.catalogStore).identity)
        }
    }

    @Test fun deliveryPlacementStaysIndependentAcrossColdBatchRetry() = runBlocking {
        Fixture().use { fixture ->
            val sourceBytes = ByteArrayOutputStream().use { stream ->
                val colors = intArrayOf(Color.RED, Color.GREEN, Color.BLUE)
                val pixels = IntArray(120 * 40) { index ->
                    val x = index % 120
                    val y = index / 120
                    if (x in 53..57 && y in 9..13) Color.TRANSPARENT else colors[x / 40]
                }
                val bitmap = Bitmap.createBitmap(pixels, 120, 40, Bitmap.Config.ARGB_8888)
                try {
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
                    stream.toByteArray()
                } finally {
                    bitmap.recycle()
                }
            }
            val sourceUri = fixture.media("batch-placement-${UUID.randomUUID()}.png", sourceBytes)
            val source = RegularCatalog.SourceAsset(
                UUID.randomUUID(), sourceUri.toString(), sha256(sourceBytes), sourceBytes.size.toLong()
            )
            val catalog = (RegularCatalog.empty().importOriginal(
                source, UUID.randomUUID(), UUID.randomUUID(), "Placement proof", EditDocument()
            ) as RegularCatalog.Update.Accepted).catalog
            assertTrue(fixture.catalogStore.commit(null, catalog) is RegularCatalogStore.Result.Ok)
            val catalogIdentity = snapshot(fixture.catalogStore).identity

            val documents = MediaDocuments(fixture)
            val lowSpace = AtomicBoolean(true)
            val makeRunner: (Context) -> RegularBatchRunner = { context ->
                RegularBatchRunner(context, documents) { path ->
                    if (lowSpace.get() && documents.writeCalls >= 1) 0L else path.usableSpace
                }
            }
            val paused = ActivityScenario.launch(MainActivity::class.java).use { host ->
                val picker = FolderPicker()
                mount(host, fixture, picker, makeRunner)
                openBatch()
                tap("PNG + JPEG")
                tap("Select all shown")
                touchTag("regular-batch-output-sizes")
                touchTag("regular-batch-size-PNG")
                touchTag("regular-batch-preset-INSTAGRAM_SQUARE")
                touchTag("regular-batch-size-JPEG")
                touchTag("regular-batch-preset-INSTAGRAM_PORTRAIT")

                val pngPlacement = "regular-batch-placement-PNG"
                touchTag(pngPlacement)
                val pngFill = compose.onNodeWithTag("$pngPlacement-FILL")
                val dismissedFill = requireNotNull(
                    pngFill.fetchSemanticsNode().config[SemanticsActions.OnClick].action
                )
                val instrumentation = InstrumentationRegistry.getInstrumentation()
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                pngFill.assertDoesNotExist()

                touchTag(pngPlacement)
                compose.runOnIdle { dismissedFill() }
                pngFill.assertIsDisplayed()
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                await("PNG · Fit entire image").assertIsDisplayed()

                touchTag("regular-batch-placement-JPEG")
                compose.runOnIdle { dismissedFill() }
                touchTag("regular-batch-placement-JPEG-FILL")
                await("PNG · Fit entire image").performScrollTo().assertIsDisplayed()
                await("JPEG · Fill frame, crop edges").performScrollTo().assertIsDisplayed()

                touchTag("regular-batch-background-PNG")
                touchTag("regular-batch-background-PNG-TRANSPARENT")
                await("PNG background · Transparent").assertIsDisplayed()
                touchTag("regular-batch-background-JPEG")
                compose.onNodeWithTag("regular-batch-background-JPEG-TRANSPARENT").assertDoesNotExist()
                touchTag("regular-batch-background-JPEG-WHITE")
                await("JPEG background · White").assertIsDisplayed()
                tap("Apply sizes")
                await("PNG 1080 × 1080 · JPEG 1080 × 1350 · Fill · 1 selected · 2 files").assertIsDisplayed()

                tap("Choose output folder…")
                deliver(picker, Uri.parse("content://media/tree/batch"))
                await("1 of 2 verified", 60_000).assertIsDisplayed()
                await("Retry storage and resume").assertIsDisplayed()
                requireNotNull(makeRunner(fixture.storage).active()).job
            }
            val (fit, waiting) = paused.items.single().outputs
            assertEquals(source, paused.items.single().source)
            assertEquals(Phase.VERIFIED, fit.phase)
            assertEquals(ImageExportFormat.PNG, fit.plan.settings.format)
            assertEquals(SocialPreset.INSTAGRAM_SQUARE, fit.plan.settings.preset)
            assertEquals(ExportPlacement.FIT, fit.plan.settings.placement)
            assertEquals(ExportBackground.TRANSPARENT, fit.plan.settings.background)
            assertEquals(ImageExportFormat.JPEG, waiting.plan.settings.format)
            assertEquals(SocialPreset.INSTAGRAM_PORTRAIT, waiting.plan.settings.preset)
            assertEquals(ExportPlacement.FILL, waiting.plan.settings.placement)
            assertEquals(ExportBackground.WHITE, waiting.plan.settings.background)
            assertEquals(Failure.LOW_STORAGE, waiting.failure)
            assertTrue(waiting.attempts.isEmpty())

            val journal = File(fixture.storage.filesDir,
                "${RegularBatchExportStore.DIRECTORY_NAME}/${paused.jobId}/${RegularBatchExportStore.PUBLISHED_FILE_NAME}")
            DataInputStream(journal.inputStream()).use {
                assertEquals(0x475a424a, it.readInt())
                assertEquals(3, it.readUnsignedShort())
            }
            val fitReceipt = requireNotNull(fit.publication)
            val fitUri = Uri.parse(fitReceipt.destination.uri)
            val fitBytes = fixture.read(fitUri)
            assertEquals(RegularBatchExport.Bytes(sha256(fitBytes), fitBytes.size.toLong()), fitReceipt.independentlyRead)
            val padded = requireNotNull(BitmapFactory.decodeByteArray(fitBytes, 0, fitBytes.size))
            try {
                assertEquals(1080, padded.width)
                assertEquals(1080, padded.height)
                assertTrue(padded.hasAlpha())
                assertEquals(Color.TRANSPARENT, padded.getPixel(540, 30))
                assertEquals(Color.TRANSPARENT, padded.getPixel(499, 463))
                assertEquals(Color.RED, padded.getPixel(90, 540))
                assertEquals(Color.GREEN, padded.getPixel(540, 540))
                assertEquals(Color.BLUE, padded.getPixel(990, 540))
            } finally {
                padded.recycle()
            }
            assertEquals(1, documents.createCalls)
            assertEquals(1, documents.writeCalls)

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, FolderPicker(), makeRunner)
                openBatch()
                await("1 of 2 verified").assertIsDisplayed()
                val outputs = compose.onNodeWithTag("regular-batch-outputs")
                outputs.performScrollToKey(fit.plan.id)
                await("Fit entire image").assertIsDisplayed()
                await("Background · Transparent").assertIsDisplayed()
                outputs.performScrollToKey(waiting.plan.id)
                await("Fill frame, crop edges").assertIsDisplayed()
                await("Background · White").assertIsDisplayed()
                assertEquals(paused.snapshot, requireNotNull(makeRunner(fixture.storage).active()).job.snapshot)
                lowSpace.set(false)
                tap("Retry storage and resume")
                await("2 of 2 verified", 60_000).assertIsDisplayed()
                await("Saved 1080 × 1350").assertIsDisplayed()
            }

            val completed = requireNotNull(makeRunner(fixture.storage).active()).job
            assertEquals(paused.jobId, completed.jobId)
            assertEquals(fit, completed.output(fit.plan.id))
            assertArrayEquals(fitBytes, fixture.read(fitUri))
            val fill = requireNotNull(completed.output(waiting.plan.id))
            assertEquals(waiting.plan, fill.plan)
            assertEquals(1, fill.attempts.size)
            assertEquals(RegularBatchExport.StagePixelSize(1080, 1350), fill.stage?.pixelSize)
            val fillReceipt = requireNotNull(fill.publication)
            val fillUri = Uri.parse(fillReceipt.destination.uri)
            assertTrue(fillUri != fitUri && fillUri != sourceUri && fitUri != sourceUri)
            val fillBytes = fixture.read(fillUri)
            assertEquals(RegularBatchExport.Bytes(sha256(fillBytes), fillBytes.size.toLong()), fillReceipt.independentlyRead)
            assertEquals(1080 to 1350, baselineJpegFrame(fillBytes))
            val cropped = requireNotNull(BitmapFactory.decodeByteArray(fillBytes, 0, fillBytes.size))
            try {
                val matte = cropped.getPixel(388, 388)
                assertTrue("JPEG should flatten the transparent area over white",
                    Color.red(matte) >= 250 && Color.green(matte) >= 250 && Color.blue(matte) >= 250)
                for ((x, y) in listOf(96 to 60, 540 to 675, 984 to 1290)) {
                    val pixel = cropped.getPixel(x, y)
                    assertTrue("Fill should retain only the center stripe at $x, $y",
                        Color.red(pixel) <= 14 && Color.green(pixel) >= 241 && Color.blue(pixel) <= 14)
                }
            } finally {
                cropped.recycle()
            }
            assertEquals(2, documents.createCalls)
            assertEquals(2, documents.writeCalls)
            assertEquals(1, documents.scopeClaims)
            assertArrayEquals(sourceBytes, fixture.read(sourceUri))
            assertEquals(catalogIdentity, snapshot(fixture.catalogStore).identity)
        }
    }

    @Test fun jpegCreditFreezesAtEnqueueAndSurvivesCatalogEditAndColdStorageRetry() = runBlocking {
        Fixture().use { fixture ->
            val inputs = fixture.catalog(1)
            val itemId = inputs.targets.single().itemId
            val startedCatalog = snapshot(fixture.catalogStore)
            val item = requireNotNull(startedCatalog.catalog.item(itemId))
            val frozenCredit = "Café & <Studio> 山"
            val editedCredit = "Updated catalog credit"
            val privateDescription = "Catalog description stays private"
            val seeded = (startedCatalog.catalog.updateItem(
                item.id, item.version, item.metadata.copy(creditLine = frozenCredit, description = privateDescription)
            ) as RegularCatalog.Update.Accepted).catalog
            val collectionId = UUID.randomUUID()
            val catalog = (seeded.createSmartCollection(collectionId, "JPEG credit",
                RegularCatalog.SmartRule(flag = RegularCatalog.Flag.UNFLAGGED)) as RegularCatalog.Update.Accepted).catalog
            assertTrue(fixture.catalogStore.commit(startedCatalog.identity, catalog) is RegularCatalogStore.Result.Ok)

            val documents = MediaDocuments(fixture)
            val lowSpace = AtomicBoolean(true)
            val makeRunner: (Context) -> RegularBatchRunner = { context ->
                RegularBatchRunner(context, documents) { path ->
                    if (lowSpace.get() && documents.writeCalls >= 1) 0L else path.usableSpace
                }
            }
            val paused = ActivityScenario.launch(MainActivity::class.java).use { host ->
                val picker = FolderPicker()
                mount(host, fixture, picker, makeRunner)
                openBatch(collectionId)
                tap("PNG + JPEG")
                tap("Select all shown")
                val credit = compose.onNodeWithTag("regular-batch-embed-jpeg-credit")
                credit.assertIsNotSelected()
                touchTag("regular-batch-embed-jpeg-credit")
                credit.assertIsSelected()
                tap("Choose output folder…")
                deliver(picker, Uri.parse("content://media/tree/batch"))
                await("1 of 2 verified", 60_000).assertIsDisplayed()
                await("Retry storage and resume").assertIsDisplayed()
                val job = requireNotNull(makeRunner(fixture.storage).active()).job
                assertNull(job.items.single().outputs.first().plan.jpegCreditLine)
                val jpeg = job.items.single().outputs.last()
                assertEquals(frozenCredit, jpeg.plan.jpegCreditLine)
                assertEquals(Failure.LOW_STORAGE, jpeg.failure)
                assertTrue(jpeg.attempts.isEmpty())

                tap("Back to catalog")
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.item(itemId))
                touchTag(Tags.item(itemId))
                touchTag("regular-catalog-edit-details")
                compose.onNodeWithTag("regular-catalog-credit").performScrollTo().performTextReplacement(editedCredit)
                touchTag("regular-catalog-save-details")
                await("Photo details saved.").assertIsDisplayed()
                assertEquals(editedCredit, snapshot(fixture.catalogStore).catalog.item(itemId)?.metadata?.creditLine)
                job
            }

            val png = paused.items.single().outputs.first()
            val waiting = paused.items.single().outputs.last()
            val pngUri = Uri.parse(requireNotNull(png.publication).destination.uri)
            val originalPng = fixture.read(pngUri)
            assertEquals(1, documents.createCalls)
            assertEquals(1, documents.writeCalls)

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, FolderPicker(), makeRunner)
                openBatch(collectionId)
                await("1 of 2 verified").assertIsDisplayed()
                assertEquals(paused.snapshot, requireNotNull(makeRunner(fixture.storage).active()).job.snapshot)
                lowSpace.set(false)
                tap("Retry storage and resume")
                await("2 of 2 verified", 60_000).assertIsDisplayed()
            }

            val completed = requireNotNull(makeRunner(fixture.storage).active()).job
            assertEquals(paused.jobId, completed.jobId)
            assertEquals(png, completed.output(png.plan.id))
            assertArrayEquals(originalPng, fixture.read(pngUri))
            val jpeg = requireNotNull(completed.output(waiting.plan.id))
            assertEquals(waiting.plan, jpeg.plan)
            assertEquals(1, jpeg.attempts.size)
            val receipt = requireNotNull(jpeg.publication)
            val jpegBytes = fixture.read(Uri.parse(receipt.destination.uri))
            assertEquals(RegularBatchExport.Bytes(sha256(jpegBytes), jpegBytes.size.toLong()), receipt.independentlyRead)
            assertEquals(3 to 2, baselineJpegFrame(jpegBytes))
            assertEquals(frozenCredit, independentJpegCredit(jpegBytes))

            val renderedJpeg = requireNotNull(BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size))
            val renderedPng = requireNotNull(BitmapFactory.decodeByteArray(originalPng, 0, originalPng.size))
            try {
                val fixed = renderedPng.getPixel(1, 1)
                assertEquals(0xff203855.toInt(), fixed)
                val sample = renderedJpeg.getPixel(1, 1)
                for (shift in listOf(0, 8, 16)) {
                    assertTrue(kotlin.math.abs(((sample ushr shift) and 255) - ((fixed ushr shift) and 255)) <= 14)
                }
            } finally {
                renderedJpeg.recycle()
                renderedPng.recycle()
            }
            assertEquals(2, documents.createCalls)
            assertEquals(2, documents.writeCalls)
            assertArrayEquals(inputs.sourceBytes.single(), fixture.read(inputs.uris.single()))
            val retained = requireNotNull(snapshot(fixture.catalogStore).catalog.item(itemId))
            assertEquals(editedCredit, retained.metadata.creditLine)
            assertEquals(privateDescription, retained.metadata.description)
        }
    }

    @Test fun displayP3BatchKeepsFrozenPngProfileAcrossColdRetryAndWritesNativeSamples() = runBlocking {
        Fixture().use { fixture ->
            val sourceBytes = ByteArrayOutputStream().also { out ->
                val image = Bitmap.createBitmap(3, 2, Bitmap.Config.ARGB_8888)
                try {
                    val pixels = intArrayOf(Color.RED, 0xadff0000.toInt(), Color.BLACK)
                    repeat(2) { y -> image.setPixels(pixels, 0, 3, 0, y, 3, 1) }
                    assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, out))
                } finally {
                    image.recycle()
                }
            }.toByteArray()
            val sourceUri = fixture.media("batch-p3-source-${UUID.randomUUID()}.png", sourceBytes)
            val source = RegularCatalog.SourceAsset(
                UUID.randomUUID(), sourceUri.toString(), sha256(sourceBytes), sourceBytes.size.toLong()
            )
            val itemId = UUID.randomUUID()
            val original = requireNotNull((RegularCatalog.empty().importOriginal(
                source, itemId, UUID.randomUUID(), "Original capture", EditDocument()
            ) as? RegularCatalog.Update.Accepted)).catalog
            val collection = UUID.randomUUID()
            val catalog = (original.createSmartCollection(collection, "Display P3 deliveries",
                RegularCatalog.SmartRule(flag = RegularCatalog.Flag.UNFLAGGED)) as RegularCatalog.Update.Accepted).catalog
            assertTrue(fixture.catalogStore.commit(null, catalog) is RegularCatalogStore.Result.Ok)

            val lowSpace = AtomicBoolean(true)
            val documents = MediaDocuments(fixture)
            val makeRunner: (Context) -> RegularBatchRunner = { context ->
                RegularBatchRunner(context, documents) { path -> if (lowSpace.get()) 0L else path.usableSpace }
            }
            val paused = ActivityScenario.launch(MainActivity::class.java).use { host ->
                val picker = FolderPicker()
                mount(host, fixture, picker, makeRunner)
                openBatch(collection)
                tap("PNG + JPEG")
                tap("Select all shown")
                val profile = compose.onNodeWithTag("regular-batch-display-p3-png")
                profile.assertIsNotSelected()
                touchTag("regular-batch-display-p3-png")
                profile.assertIsSelected()
                tap("Choose output folder…")
                deliver(picker, Uri.parse("content://media/tree/batch"))
                await("Retry storage and resume").assertIsDisplayed()
                val job = requireNotNull(makeRunner(fixture.storage).active()).job
                val (png, jpeg) = job.items.single().outputs
                assertEquals(source, job.items.single().source)
                assertEquals(ImageExportFormat.PNG, png.plan.settings.format)
                assertTrue(png.plan.displayP3Png)
                assertEquals(Failure.LOW_STORAGE, png.failure)
                assertTrue(png.attempts.isEmpty())
                assertEquals(ImageExportFormat.JPEG, jpeg.plan.settings.format)
                assertTrue(!jpeg.plan.displayP3Png)
                assertEquals(Phase.PLANNED, jpeg.phase)
                assertEquals(0, documents.createCalls)
                job
            }

            val journal = File(fixture.storage.filesDir,
                "${RegularBatchExportStore.DIRECTORY_NAME}/${paused.jobId}/${RegularBatchExportStore.PUBLISHED_FILE_NAME}")
            journal.inputStream().use { stream ->
                val header = DataInputStream(stream)
                assertEquals(0x475a424a, header.readInt())
                assertEquals(5, header.readUnsignedShort())
            }
            val restored = journal.inputStream().use { RegularBatchExportCodec.read(it).job }
            assertEquals(paused.snapshot, restored.snapshot)
            val current = snapshot(fixture.catalogStore)
            val item = requireNotNull(current.catalog.item(itemId))
            val renamed = (current.catalog.updateItem(item.id, item.version, item.metadata.copy(name = "Renamed after enqueue"))
                as RegularCatalog.Update.Accepted).catalog
            assertTrue(fixture.catalogStore.commit(current.identity, renamed) is RegularCatalogStore.Result.Ok)

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, FolderPicker(), makeRunner)
                openBatch(collection)
                await("Display P3 PNG · 8-bit").assertIsDisplayed()
                assertEquals(paused.snapshot, requireNotNull(makeRunner(fixture.storage).active()).job.snapshot)
                lowSpace.set(false)
                tap("Retry storage and resume")
                await("2 of 2 verified", 60_000).assertIsDisplayed()
            }
            val completed = requireNotNull(makeRunner(fixture.storage).active()).job
            assertEquals(paused.jobId, completed.jobId)
            assertEquals(paused.items.single().outputs.map { it.plan }, completed.items.single().outputs.map { it.plan })
            val (png, jpeg) = completed.items.single().outputs
            val pngReceipt = requireNotNull(png.publication)
            val managed = fixture.read(Uri.parse(pngReceipt.destination.uri))
            assertEquals(RegularBatchExport.Bytes(sha256(managed), managed.size.toLong()), pngReceipt.independentlyRead)
            assertDisplayP3BatchPng(managed)
            val jpegBytes = fixture.read(Uri.parse(requireNotNull(jpeg.publication).destination.uri))
            assertEquals(3 to 2, baselineJpegFrame(jpegBytes))
            assertEquals(2, documents.createCalls)
            assertEquals(2, documents.writeCalls)
            assertArrayEquals(sourceBytes, fixture.read(sourceUri))
        }
    }

    @Test fun nativeCatalogBatchPng16RefusesOriginalAliasAndColdRetriesFrozenRgba16() = runBlocking {
        nativeCatalogBatchRefusalAndColdRetry(displayP3 = false)
        nativeCatalogBatchRefusalAndColdRetry(displayP3 = false, embeddedSrgb = true)
    }

    @Test fun nativeCatalogBatchDisplayP3Png16KeepsProfileAndRgba16ThroughColdRetry() = runBlocking {
        nativeCatalogBatchRefusalAndColdRetry(displayP3 = true)
    }

    @Test fun nativeCatalogBatchBayerDngWritesCalibratedRgb16ThroughColdRetry() = runBlocking {
        nativeCatalogBatchRefusalAndColdRetry(displayP3 = false, bayerDng = true)
    }

    @Test fun nativeCatalogBatchDisplayP3OriginalKeepsBothTargetProfilesThroughProtectedDelivery() = runBlocking {
        nativeCatalogBatchRefusalAndColdRetry(displayP3 = true, p3Original = true)
    }

    @Test fun mixedNativeCatalogPng16UsesOneOutputProfileAndColdRetriesWithoutTouchingEitherOriginal() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val providerRoot = File(context.filesDir, "regular-hdr-v1")
        check(providerRoot.mkdirs() || providerRoot.isDirectory)
        val folder = Files.createTempDirectory(providerRoot.toPath(), "catalog-batch-mixed-png16-").toFile()
        try {
            Fixture().use { fixture ->
                val profile = PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.DISPLAY_P3)
                assertEquals("f8ca23ac787e3ea2da1a82b85d2c08c1da3999cb7a6a6eb57ef85116f631c436", sha256(profile))
                val originals = listOf(batchRgba16Fixture(), independentlyPackedDisplayP3Png16(profile))
                val authority = context.packageName + ".hdrmerge"
                val names = listOf("Mixed sRGB", "Mixed P3")
                val sourceUris = originals.mapIndexed { index, bytes ->
                    val file = File(folder, "source-$index.png").apply { writeBytes(bytes) }
                    FileProvider.getUriForFile(context, authority, file)
                }
                val outputUris = names.indices.map { index ->
                    val file = File(folder, "output-$index.png").apply { check(createNewFile()) }
                    FileProvider.getUriForFile(context, authority, file)
                }
                val otherOriginalAlias = escapedFileProviderAlias(fixture.resolver, sourceUris[1])
                val firstFolder = Uri.parse("content://$authority/tree/mixed-first")
                val secondFolder = Uri.parse("content://$authority/tree/mixed-fresh")
                val raceFolder = Uri.parse("content://$authority/tree/mixed-uncertain")
                val raceRetryFolder = Uri.parse("content://$authority/tree/mixed-uncertain-retry")
                val raceDestinations = names.indices.map { index ->
                    val file = File(folder, "race-output-$index.png").apply { check(createNewFile()) }
                    FileProvider.getUriForFile(context, authority, file)
                }
                val raceAliases = listOf(otherOriginalAlias, escapedFileProviderAlias(fixture.resolver, sourceUris[0]))
                val refusal = AtomicReference<String?>()
                val grantedFolders = java.util.concurrent.CopyOnWriteArrayList<Uri>()
                val createCalls = AtomicInteger()
                val writeCalls = AtomicInteger()
                fun providerCalls() = Triple(grantedFolders.toList(), createCalls.get(), writeCalls.get())
                val documents = object : RegularBatchDocuments {
                    override fun persistScope(tree: Uri) {
                        requireScope(tree)
                        grantedFolders.add(tree)
                    }
                    override fun requireScope(tree: Uri) {
                        check(tree == firstFolder || tree == secondFolder || tree == raceFolder || tree == raceRetryFolder)
                    }

                    override fun create(plan: RegularBatchExport.OutputPlan, beforeCreate: () -> Unit): RegularBatchExport.Destination {
                        val tree = Uri.parse(plan.scopeUri)
                        requireScope(tree)
                        check(plan.nativePng16 && plan.displayP3Png && plan.mime == "image/png")
                        val index = names.indexOf(plan.stem)
                        check(index >= 0)
                        beforeCreate()
                        createCalls.incrementAndGet()
                        val target = when {
                            tree == raceFolder -> raceAliases[index]
                            tree == raceRetryFolder -> raceDestinations[index]
                            index == 0 && tree == firstFolder -> otherOriginalAlias
                            else -> outputUris[index]
                        }
                        return RegularBatchExport.Destination(plan.scopeUri, target.toString(), "$authority:${tree.lastPathSegment}:$index")
                    }

                    override fun write(target: RegularBatchExport.Destination): OutputStream =
                        error("Native PNG16 must use the protected descriptor writer.")

                    override fun writeNativePng16(target: RegularBatchExport.Destination, originals: Set<NativeBatchFileIdentity>): OutputStream =
                        try {
                            writeCalls.incrementAndGet()
                            openEmptyNativePng16BatchDestination(fixture.resolver, Uri.parse(target.uri), originals)
                        } catch (failure: IOException) {
                            refusal.set(failure.message)
                            throw failure
                        }

                    override fun read(target: RegularBatchExport.Destination) =
                        requireNotNull(fixture.resolver.openInputStream(Uri.parse(target.uri)))
                    override fun readNativeDelivery(target: RegularBatchExport.Destination, originals: Set<NativeBatchFileIdentity>) =
                        openDistinctNativeBatchReadback(fixture.resolver, Uri.parse(target.uri), originals)
                }
                val sources = sourceUris.mapIndexed { index, uri ->
                    val bytes = originals[index]
                    RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(), sha256(bytes), bytes.size.toLong(),
                        png16Srgb = if (index == 0) RegularCatalog.Png16Srgb(3, 2) else null,
                        png16DisplayP3 = if (index == 1) RegularCatalog.Png16DisplayP3(3, 2) else null)
                }
                val itemIds = List(sources.size) { UUID.randomUUID() }
                val recipe = EditDocument(grade = Grade(exposure = -1f))
                val catalog = sources.foldIndexed(RegularCatalog.empty()) { index, current, source ->
                    (current.importOriginal(source, itemIds[index], UUID.randomUUID(), names[index], recipe)
                        as RegularCatalog.Update.Accepted).catalog
                }
                assertTrue(fixture.catalogStore.commit(null, catalog) is RegularCatalogStore.Result.Ok)
                val runner: (Context) -> RegularBatchRunner = { storage -> RegularBatchRunner(storage, documents) }

                val paused = ActivityScenario.launch(MainActivity::class.java).use { host ->
                    val picker = FolderPicker()
                    mount(host, fixture, picker, runner)
                    openBatch()
                    tap("Select all shown")
                    compose.onNodeWithText("Choose output folder…").assertIsNotEnabled()
                    val precision = await("16-bit Display P3 PNG")
                    if (!precision.isDisplayed()) precision.performScrollTo()
                    precision.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    compose.onNodeWithText("Output sizes…").assertIsNotEnabled()
                    tap("Choose output folder…")
                    deliver(picker, firstFolder)
                    await("1 of 2 verified", 60_000).assertIsDisplayed()
                    await("Retry in a different folder…").assertIsEnabled()
                    requireNotNull(runner(fixture.storage).active()).job
                }

                assertEquals("The batch destination refers to the original. It was left untouched.", refusal.get())
                for (index in sources.indices) assertArrayEquals(originals[index], fixture.read(sourceUris[index]))
                assertEquals(0, fixture.read(outputUris[0]).size)
                val frozen = itemIds.map { id -> paused.items.single { it.id == id } }
                val attempted = frozen[0].outputs.single()
                val priorPublication = frozen[1].outputs.single()
                assertEquals(Phase.UNCERTAIN, attempted.phase)
                assertEquals(otherOriginalAlias.toString(), attempted.currentAttempt?.destination?.uri)
                assertEquals(Phase.VERIFIED, priorPublication.phase)
                val alreadyWritten = fixture.read(outputUris[1])
                for (index in frozen.indices) {
                    assertEquals(sources[index], frozen[index].source)
                    assertEquals(recipe, frozen[index].document())
                    assertEquals(RegularBatchExport.StagePixelSize(3, 2), frozen[index].outputs.single().stage?.pixelSize)
                }

                val journal = File(fixture.storage.filesDir,
                    "${RegularBatchExportStore.DIRECTORY_NAME}/${paused.jobId}/${RegularBatchExportStore.PUBLISHED_FILE_NAME}")
                DataInputStream(journal.inputStream()).use { wire ->
                    assertEquals(0x475a424a, wire.readInt())
                    assertEquals(10, wire.readUnsignedShort())
                }
                assertEquals(paused.snapshot, journal.inputStream().use { RegularBatchExportCodec.read(it).job.snapshot })
                val latest = snapshot(fixture.catalogStore)
                val changedItem = requireNotNull(latest.catalog.item(itemIds[0]))
                val changed = (latest.catalog.edit(changedItem.id, changedItem.version, UUID.randomUUID(), EditDocument())
                    as RegularCatalog.Update.Accepted).catalog
                assertTrue(fixture.catalogStore.commit(latest.identity, changed) is RegularCatalogStore.Result.Ok)

                ActivityScenario.launch(MainActivity::class.java).use { host ->
                    val picker = FolderPicker()
                    mount(host, fixture, picker, runner)
                    openBatch()
                    await("1 of 2 verified").assertIsDisplayed()
                    assertEquals(paused.snapshot, requireNotNull(runner(fixture.storage).active()).job.snapshot)
                    tap("Retry in a different folder…")
                    deliver(picker, secondFolder)
                    await("2 of 2 verified", 60_000).assertIsDisplayed()
                }

                val completed = requireNotNull(runner(fixture.storage).active()).job
                assertEquals(paused.jobId, completed.jobId)
                val outputs = frozen.map { earlier ->
                    val item = completed.items.single { it.id == earlier.id }
                    assertEquals(earlier.source, item.source)
                    assertEquals(earlier.revisionId, item.revisionId)
                    assertEquals(earlier.recipe, item.recipe)
                    val output = item.outputs.single()
                    assertEquals(earlier.outputs.single().plan, output.plan)
                    assertEquals(earlier.outputs.single().stage, output.stage)
                    assertEquals(Phase.VERIFIED, output.phase)
                    output
                }
                assertEquals(priorPublication, outputs[1])
                assertEquals(attempted.currentAttempt, outputs[0].attempts.first())
                assertEquals(2, outputs[0].attempts.size)
                val delivered = outputUris.map(fixture::read)
                for (index in outputs.indices) {
                    val publication = requireNotNull(outputs[index].publication)
                    assertEquals(outputUris[index].toString(), publication.destination.uri)
                    assertEquals(RegularBatchExport.Bytes(sha256(delivered[index]), delivered[index].size.toLong()),
                        publication.independentlyRead)
                    assertArrayEquals(originals[index], fixture.read(sourceUris[index]))
                }
                assertArrayEquals(alreadyWritten, delivered[1])
                assertNativeBatchPng16Delivery(delivered[0], displayP3 = true, bayerDng = false)
                assertNativeP3InputFirstSample(independentlyReadProfilePng16(delivered[1], profile),
                    intArrayOf(33557, 16326, 8086))

                val liveCatalog = snapshot(fixture.catalogStore)
                val changedRecipe = requireNotNull(liveCatalog.catalog.item(itemIds[0]))
                val authored = (liveCatalog.catalog.edit(changedRecipe.id, changedRecipe.version, UUID.randomUUID(), recipe)
                    as RegularCatalog.Update.Accepted).catalog
                assertTrue(fixture.catalogStore.commit(liveCatalog.identity, authored) is RegularCatalogStore.Result.Ok)
                ActivityScenario.launch(MainActivity::class.java).use { host ->
                    val picker = FolderPicker()
                    mount(host, fixture, picker, runner)
                    openBatch()
                    tap("New batch")
                    tap("Select all shown")
                    val precision = await("16-bit Display P3 PNG")
                    if (!precision.isDisplayed()) precision.performScrollTo()
                    precision.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    tap("Choose output folder…")
                    deliver(picker, raceFolder)
                    await("0 of 2 verified", 60_000).assertIsDisplayed()
                    val started = requireNotNull(runner(fixture.storage).active()).job
                    val outputIds = itemIds.map { id -> started.items.single { it.id == id }.outputs.single().plan.id }
                    val outputList = compose.onNodeWithTag("regular-batch-outputs")
                    fun showRetry(index: Int, timeoutMillis: Long = 15_000): SemanticsNodeInteraction {
                        val id = outputIds[index]
                        outputList.performScrollToKey(id)
                        val tag = "regular-batch-retry-destination-$id"
                        compose.waitUntil(timeoutMillis) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
                        return compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertIsEnabled()
                    }
                    fun retryAction(index: Int) = requireNotNull(showRetry(index)
                        .fetchSemanticsNode().config[SemanticsActions.OnClick].action)

                    showRetry(0, 60_000).performTouchInput { click(center) }
                    val bothUncertain = requireNotNull(runner(fixture.storage).active()).job
                    val unresolved = outputIds.map { requireNotNull(bothUncertain.output(it)) }
                    assertEquals(listOf(Phase.UNCERTAIN, Phase.UNCERTAIN), unresolved.map { it.phase })
                    assertEquals(raceAliases.map(Uri::toString), unresolved.map { it.currentAttempt?.destination?.uri })
                    val beforeRetry = providerCalls()
                    compose.waitUntil(15_000) { picker.pending != null }
                    val retired = requireNotNull(picker.pending)
                    deliver(picker, null)
                    assertEquals(bothUncertain.snapshot, requireNotNull(runner(fixture.storage).active()).job.snapshot)
                    assertEquals(beforeRetry, providerCalls())

                    val second = retryAction(1)
                    val first = retryAction(0)
                    compose.runOnIdle {
                        first()
                        second()
                    }
                    compose.waitUntil(15_000) { picker.pending != null }
                    assertNotEquals(retired, picker.pending)
                    compose.runOnIdle { picker.replay(retired, secondFolder) }
                    deliver(picker, raceRetryFolder)
                    await("1 of 2 verified", 60_000).assertIsDisplayed()
                    assertEquals(Triple(beforeRetry.first + raceRetryFolder, beforeRetry.second + 1, beforeRetry.third + 1),
                        providerCalls())
                    val firstRecovered = requireNotNull(runner(fixture.storage).active()).job
                    assertEquals(unresolved[1], firstRecovered.output(unresolved[1].plan.id))
                    assertEquals(0, fixture.read(raceDestinations[1]).size)
                    val accepted = requireNotNull(firstRecovered.output(unresolved[0].plan.id))
                    assertEquals(Phase.VERIFIED, accepted.phase)
                    assertEquals(unresolved[0].currentAttempt, accepted.attempts.first())
                    assertEquals(2, accepted.attempts.size)
                    val acceptedReceipt = requireNotNull(accepted.publication)
                    assertEquals(raceDestinations[0].toString(), acceptedReceipt.destination.uri)
                    val recoveredBytes = fixture.read(raceDestinations[0])
                    assertArrayEquals(delivered[0], recoveredBytes)
                    assertEquals(RegularBatchExport.Bytes(sha256(recoveredBytes), recoveredBytes.size.toLong()),
                        acceptedReceipt.independentlyRead)

                    showRetry(1).performTouchInput { click(center) }
                    compose.waitUntil(15_000) { picker.pending != null }
                    val beforeCancel = providerCalls()
                    val canceled = runner(fixture.storage).cancel(firstRecovered.jobId).job
                    assertEquals(RegularBatchExport.JobStatus.CANCELED, canceled.status)
                    deliver(picker, raceRetryFolder)
                    await("This batch is no longer active.").assertIsDisplayed()
                    assertEquals(beforeCancel, providerCalls())
                    assertEquals(canceled.snapshot, requireNotNull(runner(fixture.storage).active()).job.snapshot)
                    assertEquals(unresolved[1], canceled.output(unresolved[1].plan.id))
                    assertEquals(accepted, canceled.output(accepted.plan.id))
                    assertEquals(0, fixture.read(raceDestinations[1]).size)

                    tap("Resume batch")
                    showRetry(1).performTouchInput { click(center) }
                    deliver(picker, raceRetryFolder)
                    await("2 of 2 verified", 60_000).assertIsDisplayed()
                    val final = requireNotNull(runner(fixture.storage).active()).job
                    assertEquals(accepted, final.output(accepted.plan.id))
                    assertEquals(unresolved[1].currentAttempt, final.output(unresolved[1].plan.id)?.attempts?.first())
                    assertEquals(raceDestinations[1].toString(), final.output(unresolved[1].plan.id)?.publication?.destination?.uri)
                    assertArrayEquals(delivered[1], fixture.read(raceDestinations[1]))
                    for (index in sources.indices) {
                        assertArrayEquals(originals[index], fixture.read(sourceUris[index]))
                        assertArrayEquals(delivered[index], fixture.read(outputUris[index]))
                    }
                }
            }
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun nativeCatalogBatchTiff16KeepsProfileAndFrozenPixelsThroughProtectedColdRetry() = runBlocking {
        nativeCatalogBatchRefusalAndColdRetry(displayP3 = true, tiffOutput = true)
    }

    @Test fun nativeCatalogBatchPairedPngAndTiffColdRetryKeepsVerifiedSibling() = runBlocking {
        nativeCatalogBatchPairedProfilesColdRetry(PrecisionTiff16.ColorSpace.DISPLAY_P3)
    }

    @Test fun nativeCatalogBatchMixedPngAndTiffProfilesColdRetryKeepsVerifiedSibling() = runBlocking {
        nativeCatalogBatchPairedProfilesColdRetry(PrecisionTiff16.ColorSpace.SRGB)
    }

    @Test fun customNativeBatchDimensionsPreserveProfilesAndRetryOnlyTheUnverifiedOutput() = runBlocking {
        nativeCatalogBatchPairedProfilesColdRetry(PrecisionTiff16.ColorSpace.SRGB, custom = true)
    }

    @Test fun pairedCatalogOutputRightsStaySeparateAcrossColdRetry() = runBlocking {
        nativeCatalogBatchPairedProfilesColdRetry(PrecisionTiff16.ColorSpace.DISPLAY_P3, separateRights = true)
    }

    @Test fun pairedCatalogTitleAndCaptionStayWithTheSelectedNativeOutputAcrossColdRetry() = runBlocking {
        nativeCatalogBatchPairedProfilesColdRetry(PrecisionTiff16.ColorSpace.DISPLAY_P3, separateRights = true,
            nativeText = true)
    }

    private suspend fun nativeCatalogBatchPairedProfilesColdRetry(
        tiffProfile: PrecisionTiff16.ColorSpace,
        custom: Boolean = false,
        separateRights: Boolean = false,
        nativeText: Boolean = false
    ) {
        val customPng = ExportPixelSize(34, 30).takeIf { custom }
        val customTiff = ExportPixelSize(24, 18).takeIf { custom }
        val pairedLabel = if (tiffProfile == PrecisionTiff16.ColorSpace.DISPLAY_P3) {
            "16-bit Display P3 PNG + TIFF"
        } else {
            "16-bit Display P3 PNG + sRGB TIFF"
        }
        val journalVersion = when {
            nativeText -> 23
            separateRights -> 20
            custom -> 19
            tiffProfile == PrecisionTiff16.ColorSpace.DISPLAY_P3 -> 12
            else -> 13
        }
        val pngRights = RegularJpegRights(creditLine = "Photo credit · Zoë").takeIf { separateRights }
        val tiffRights = RegularJpegRights(copyrightNotice = "© Fotografía").takeIf { separateRights }
        val tiffText = RegularCatalogXmp.TitleCaption("Café & river", "Water <at dusk>\nCafé reunion.")
            .takeIf { nativeText }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val providerRoot = File(context.filesDir, "regular-hdr-v1")
        check(providerRoot.mkdirs() || providerRoot.isDirectory)
        val folder = Files.createTempDirectory(providerRoot.toPath(), "catalog-batch-native-pair-").toFile()
        try {
            Fixture().use { fixture ->
                val bytes = batchRgba16Fixture()
                val authority = context.packageName + ".hdrmerge"
                fun uri(name: String, content: ByteArray = byteArrayOf()): Uri =
                    FileProvider.getUriForFile(context, authority, File(folder, name).apply { writeBytes(content) })
                val originalUri = uri("original.png", bytes)
                val originalAlias = escapedFileProviderAlias(fixture.resolver, originalUri)
                val pngUri = uri("png-output.png")
                val tiffUri = uri("tiff-output.tif")
                val firstFolder = Uri.parse("content://$authority/tree/pair")
                val retryFolder = Uri.parse("content://$authority/tree/tiff-retry")
                val created = java.util.concurrent.CopyOnWriteArrayList<ImageExportFormat>()
                val refusal = AtomicReference<String?>()
                val documents = object : RegularBatchDocuments {
                    override fun persistScope(tree: Uri) = requireScope(tree)
                    override fun requireScope(tree: Uri) { check(tree == firstFolder || tree == retryFolder) }
                    override fun create(plan: RegularBatchExport.OutputPlan, beforeCreate: () -> Unit): RegularBatchExport.Destination {
                        val tree = Uri.parse(plan.scopeUri)
                        requireScope(tree)
                        val target = when (plan.settings.format) {
                            ImageExportFormat.PNG -> {
                                check(tree == firstFolder && plan.nativePng16 && plan.displayP3Png &&
                                    plan.nativeTiff16Profile == null && plan.mime == "image/png")
                                pngUri
                            }
                            ImageExportFormat.TIFF -> {
                                check(!plan.nativePng16 && !plan.displayP3Png && plan.mime == "image/tiff" &&
                                    plan.nativeTiff16Profile == tiffProfile)
                                if (tree == firstFolder) originalAlias else tiffUri
                            }
                            else -> error("Unexpected native batch format")
                        }
                        beforeCreate()
                        created.add(plan.settings.format)
                        return RegularBatchExport.Destination(plan.scopeUri, target.toString(),
                            "$authority:${tree.lastPathSegment}:${plan.settings.format.name}")
                    }
                    override fun write(target: RegularBatchExport.Destination): OutputStream =
                        error("Both outputs must use the protected native descriptor writer.")
                    override fun writeNativePng16(target: RegularBatchExport.Destination, originals: Set<NativeBatchFileIdentity>): OutputStream {
                        return try {
                            openEmptyNativePng16BatchDestination(fixture.resolver, Uri.parse(target.uri), originals)
                        } catch (failure: IOException) {
                            refusal.set(failure.message)
                            throw failure
                        }
                    }
                    override fun read(target: RegularBatchExport.Destination) =
                        requireNotNull(fixture.resolver.openInputStream(Uri.parse(target.uri)))
                    override fun readNativeDelivery(target: RegularBatchExport.Destination, originals: Set<NativeBatchFileIdentity>) =
                        openDistinctNativeBatchReadback(fixture.resolver, Uri.parse(target.uri), originals)
                }
                val source = RegularCatalog.SourceAsset(UUID.randomUUID(), originalUri.toString(), sha256(bytes),
                    bytes.size.toLong(), png16Srgb = RegularCatalog.Png16Srgb(3, 2))
                val itemId = UUID.randomUUID()
                val recipe = EditDocument(grade = Grade(exposure = -1f))
                val imported = RegularCatalog.empty().importOriginal(source, itemId, UUID.randomUUID(),
                    "Paired native original", recipe) as RegularCatalog.Update.Accepted
                val catalog = if (separateRights) {
                    val item = requireNotNull(imported.catalog.item(itemId))
                    (imported.catalog.updateItem(item.id, item.version, item.metadata.copy(
                        name = tiffText?.title ?: item.metadata.name,
                        description = tiffText?.caption ?: item.metadata.description,
                        creditLine = pngRights?.creditLine, copyrightNotice = tiffRights?.copyrightNotice
                    )) as RegularCatalog.Update.Accepted).catalog
                } else imported.catalog
                assertTrue(fixture.catalogStore.commit(null, catalog) is RegularCatalogStore.Result.Ok)
                val runner: (Context) -> RegularBatchRunner = { storage -> RegularBatchRunner(storage, documents) }
                val paused = ActivityScenario.launch(MainActivity::class.java).use { host ->
                    val picker = FolderPicker()
                    mount(host, fixture, picker, runner)
                    openBatch()
                    tap("Select all shown")
                    compose.onNodeWithText("Choose output folder…").assertIsNotEnabled()
                    val paired = await(pairedLabel)
                    if (!paired.isDisplayed()) paired.performScrollTo()
                    paired.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    compose.onNodeWithText("Output sizes…").assertIsEnabled()
                    await("Original size · 1 selected · 2 files").assertIsDisplayed()
                    if (separateRights) {
                        val oldChoose = requireNotNull(await("Choose output folder…").assertIsEnabled()
                            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                        touchTag("regular-batch-embed-native-credit-PNG")
                        touchTag("regular-batch-embed-native-copyright-TIFF")
                        compose.onNodeWithTag("regular-batch-embed-native-credit-PNG").assertIsSelected()
                        compose.onNodeWithTag("regular-batch-embed-native-copyright-TIFF").assertIsSelected()
                        compose.onNodeWithTag("regular-batch-embed-native-copyright-PNG").assertIsNotSelected()
                        compose.onNodeWithTag("regular-batch-embed-native-credit-TIFF").assertIsNotSelected()
                        val preTextChoose = if (nativeText) {
                            val action = requireNotNull(await("Choose output folder…").assertIsEnabled()
                                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                            touchTag("regular-batch-embed-native-title-TIFF")
                            compose.onNodeWithTag("regular-batch-embed-native-title-TIFF").assertIsSelected()
                            compose.onNodeWithTag("regular-batch-embed-native-title-PNG").assertIsNotSelected()
                            action
                        } else null
                        compose.runOnIdle {
                            assertTrue(oldChoose())
                            preTextChoose?.let { assertTrue(it()) }
                            assertNull(picker.pending)
                        }
                        compose.waitForIdle()
                        assertNull(picker.pending)
                        await("Choose output folder…").assertIsEnabled()
                    }
                    if (tiffProfile == PrecisionTiff16.ColorSpace.SRGB) {
                        val retainedChoose = requireNotNull(await("Choose output folder…").assertIsEnabled()
                            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                        val clear = requireNotNull(await("Clear").assertIsEnabled()
                            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                        compose.runOnIdle {
                            assertTrue(clear())
                            assertTrue(retainedChoose())
                            assertNull(picker.pending)
                        }
                        await("Original size · 0 selected · 0 files").assertIsDisplayed()
                        await("Choose output folder…").assertIsNotEnabled()
                        tap("Select all shown")
                    }
                    if (customPng != null && customTiff != null) {
                        touchTag("regular-batch-output-sizes")
                        touchTag("regular-batch-size-PNG")
                        setBatchCustomSize("PNG", customPng)
                        touchTag("regular-batch-background-PNG")
                        touchTag("regular-batch-background-PNG-TRANSPARENT")
                        touchTag("regular-batch-size-TIFF")
                        setBatchCustomSize("TIFF", customTiff)
                        touchTag("regular-batch-placement-TIFF")
                        touchTag("regular-batch-placement-TIFF-FILL")
                        tap("Apply sizes")
                        await("PNG 34 × 30 · TIFF 24 × 18 · Fill · 1 selected · 2 files").assertIsDisplayed()
                    }
                    tap("Choose output folder…")
                    deliver(picker, firstFolder)
                    await("Destination uncertain", 60_000).assertIsDisplayed()
                    await("1 of 2 verified").assertIsDisplayed()
                    requireNotNull(runner(fixture.storage).active()).job
                }
                val frozen = paused.items.single()
                val (png, uncertainTiff) = frozen.outputs
                assertEquals(source, frozen.source)
                assertEquals(recipe, frozen.document())
                assertEquals(Phase.VERIFIED, png.phase)
                assertEquals(Phase.UNCERTAIN, uncertainTiff.phase)
                assertEquals("The batch destination refers to the original. It was left untouched.", refusal.get())
                assertEquals(originalAlias.toString(), requireNotNull(uncertainTiff.currentAttempt).destination.uri)
                assertArrayEquals(bytes, fixture.read(originalUri))
                val pngBytes = fixture.read(pngUri)
                assertEquals(customPng, png.plan.settings.customSize)
                assertEquals(customTiff, uncertainTiff.plan.settings.customSize)
                if (customPng == null) {
                    assertNativeBatchPng16Delivery(pngBytes, displayP3 = true, bayerDng = false, hasXmp = separateRights)
                } else {
                    assertEquals(RegularBatchExport.StagePixelSize(customPng.width, customPng.height), png.stage?.pixelSize)
                    val nativePng = PrecisionPng16.readManaged(pngBytes.inputStream()) {}
                    assertEquals(customPng.width to customPng.height, nativePng.info.width to nativePng.info.height)
                    assertEquals(PrecisionTiff16.ColorSpace.DISPLAY_P3, nativePng.info.colorSpace)
                    assertTrue(nativePng.info.hasAlpha)
                    val row = FloatArray(customPng.width * 4)
                    nativePng.writeLinearSrgbRow(0, row)
                    assertEquals(0f, row[3], 0f)
                    nativePng.writeLinearSrgbRow(customPng.height / 2, row)
                    assertTrue(row[3] in .49f..0.52f)
                }
                assertEquals(RegularBatchExport.Bytes(sha256(pngBytes), pngBytes.size.toLong()),
                    requireNotNull(png.publication).independentlyRead)
                assertEquals(pngRights, png.plan.nativeRights)
                assertEquals(tiffRights, uncertainTiff.plan.nativeRights)
                assertNull(png.plan.nativeTitleCaption)
                assertEquals(tiffText, uncertainTiff.plan.nativeTitleCaption)
                if (separateRights) {
                    val packet = requireNotNull(PrecisionPng16.readEmbeddedXmp(pngBytes.inputStream()))
                    assertEquals(pngRights, RegularCatalogXmp.readJpegRights(packet.inputStream(), includeCopyright = true))
                    if (nativeText) assertNativeCatalogText(packet, null)
                }
                assertEquals(0, fixture.read(tiffUri).size)

                val stored = File(fixture.storage.filesDir,
                    "${RegularBatchExportStore.DIRECTORY_NAME}/${paused.jobId}/${RegularBatchExportStore.PUBLISHED_FILE_NAME}")
                DataInputStream(stored.inputStream()).use {
                    assertEquals(0x475a424a, it.readInt())
                    assertEquals(journalVersion, it.readUnsignedShort())
                }
                assertEquals(paused.snapshot, stored.inputStream().use { RegularBatchExportCodec.read(it).job.snapshot })
                val latest = snapshot(fixture.catalogStore)
                val edited = (latest.catalog.edit(itemId, requireNotNull(latest.catalog.item(itemId)).version,
                    UUID.randomUUID(), EditDocument()) as RegularCatalog.Update.Accepted).catalog
                val changed = if (separateRights) {
                    val item = requireNotNull(edited.item(itemId))
                    (edited.updateItem(item.id, item.version, item.metadata.copy(
                        name = if (nativeText) "Later title" else item.metadata.name,
                        description = if (nativeText) "Later caption" else item.metadata.description,
                        creditLine = "Later credit", copyrightNotice = "Later copyright"
                    )) as RegularCatalog.Update.Accepted).catalog
                } else edited
                assertTrue(fixture.catalogStore.commit(latest.identity, changed) is RegularCatalogStore.Result.Ok)

                ActivityScenario.launch(MainActivity::class.java).use { host ->
                    val picker = FolderPicker()
                    mount(host, fixture, picker, runner)
                    openBatch()
                    await("1 of 2 verified").assertIsDisplayed()
                    assertEquals(paused.snapshot, requireNotNull(runner(fixture.storage).active()).job.snapshot)
                    tap("Retry in a different folder…")
                    deliver(picker, retryFolder)
                    await("2 of 2 verified", 60_000).assertIsDisplayed()
                }

                val finished = requireNotNull(runner(fixture.storage).active()).job.items.single()
                val (samePng, tiff) = finished.outputs
                assertEquals(frozen.recipe, finished.recipe)
                assertEquals(png, samePng)
                assertEquals(uncertainTiff.stage, tiff.stage)
                assertEquals(uncertainTiff.plan, tiff.plan)
                assertEquals(2, tiff.attempts.size)
                assertEquals(uncertainTiff.currentAttempt, tiff.attempts.first())
                assertEquals(listOf(ImageExportFormat.PNG, ImageExportFormat.TIFF, ImageExportFormat.TIFF), created.toList())
                assertArrayEquals(pngBytes, fixture.read(pngUri))
                val tiffBytes = fixture.read(tiffUri)
                assertEquals(Phase.VERIFIED, tiff.phase)
                if (separateRights) {
                    val packet = requireNotNull(PrecisionTiff16Reader.readEmbeddedXmp(File(folder, "tiff-output.tif")))
                    assertEquals(tiffRights, RegularCatalogXmp.readJpegRights(packet.inputStream(), includeCopyright = true))
                    if (nativeText) assertNativeCatalogText(packet, tiffText)
                }
                if (customTiff == null) assertNativeBatchTiff16Delivery(tiffBytes, colorSpace = tiffProfile)
                else {
                    assertEquals(RegularBatchExport.StagePixelSize(customTiff.width, customTiff.height), tiff.stage?.pixelSize)
                    val nativeTiff = PrecisionTiff16Reader.read(tiffBytes.inputStream())
                    assertEquals(customTiff.width to customTiff.height, nativeTiff.info.width to nativeTiff.info.height)
                    assertEquals(tiffProfile, nativeTiff.info.colorSpace)
                    assertFalse(nativeTiff.info.hasAlpha)
                }
                val verifiedTiff = requireNotNull(tiff.publication)
                assertEquals(tiffUri.toString(), verifiedTiff.destination.uri)
                assertEquals(RegularBatchExport.Bytes(sha256(tiffBytes), tiffBytes.size.toLong()), verifiedTiff.independentlyRead)
                assertArrayEquals(bytes, fixture.read(originalUri))
            }
        } finally {
            folder.deleteRecursively()
        }
    }

    private suspend fun nativeCatalogBatchRefusalAndColdRetry(
        displayP3: Boolean, bayerDng: Boolean = false, p3Original: Boolean = false,
        tiffOutput: Boolean = false, embeddedSrgb: Boolean = false
    ) {
        val profileLabel = if (tiffOutput) "16-bit Display P3 TIFF"
            else if (displayP3) "16-bit Display P3 PNG" else "16-bit sRGB PNG"
        val tiffProfile = if (tiffOutput) PrecisionTiff16.ColorSpace.DISPLAY_P3 else null
        val outputFormat = if (tiffOutput) ImageExportFormat.TIFF else ImageExportFormat.PNG
        val outputMime = if (tiffOutput) "image/tiff" else "image/png"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val providerRoot = File(context.filesDir, "regular-hdr-v1")
        check(providerRoot.mkdirs() || providerRoot.isDirectory)
        val folder = Files.createTempDirectory(providerRoot.toPath(), "catalog-batch-png16-").toFile()
        try {
            Fixture().use { fixture ->
                val inputProfile = if (p3Original) PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.DISPLAY_P3) else null
                if (inputProfile != null) assertEquals(
                    "f8ca23ac787e3ea2da1a82b85d2c08c1da3999cb7a6a6eb57ef85116f631c436", sha256(inputProfile)
                )
                val srgbIcc = if (embeddedSrgb) PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.SRGB)
                    else null
                if (srgbIcc != null) assertEquals(
                    "eb6cc98bea01536a45646fc1fbe57f0de8ae79440734fea099a9fe5672e2e262", sha256(srgbIcc)
                )
                val originalBytes = when {
                    inputProfile != null -> independentlyPackedDisplayP3Png16(inputProfile)
                    bayerDng -> listedPointBayerDngBytes()
                    else -> batchRgba16Fixture(srgbIcc = srgbIcc)
                }
                if (bayerDng) {
                    assertEquals(650, originalBytes.size)
                    assertEquals("343bd869c5c0e05879084575fd44ea200ae7769a743c868041164c26566d9ee5",
                        sha256(originalBytes))
                }
                val authority = context.packageName + ".hdrmerge"
                val extension = if (bayerDng) "dng" else "png"
                val sourceFile = File(folder, "sample.$extension").apply { writeBytes(originalBytes) }
                val outputFile = File(folder, "new.${outputFormat.extension}").apply { check(createNewFile()) }
                val sourceUri = FileProvider.getUriForFile(context, authority, sourceFile)
                val alias = escapedFileProviderAlias(fixture.resolver, sourceUri)
                val outputUri = FileProvider.getUriForFile(context, authority, outputFile)
                val convertedUri = if (p3Original) FileProvider.getUriForFile(context, authority,
                    File(folder, "converted.png").apply { check(createNewFile()) }) else null
                val firstFolder = Uri.parse("content://$authority/tree/first")
                val secondFolder = Uri.parse("content://$authority/tree/second")
                val conversionFolder = Uri.parse("content://$authority/tree/conversion")
                val refusal = AtomicReference<String?>()
                val documents = object : RegularBatchDocuments {
                    override fun persistScope(tree: Uri) = requireScope(tree)
                    override fun requireScope(tree: Uri) {
                        check(tree == firstFolder || tree == secondFolder || (convertedUri != null && tree == conversionFolder))
                    }
                    override fun create(plan: RegularBatchExport.OutputPlan, beforeCreate: () -> Unit): RegularBatchExport.Destination {
                        val tree = Uri.parse(plan.scopeUri)
                        requireScope(tree)
                        check(plan.nativePng16 == !tiffOutput && plan.nativeTiff16Profile == tiffProfile &&
                            plan.displayP3Png == (!tiffOutput && displayP3 && tree != conversionFolder) &&
                            plan.mime == outputMime && plan.settings.format == outputFormat)
                        beforeCreate()
                        val target = when (tree) {
                            firstFolder -> alias
                            conversionFolder -> requireNotNull(convertedUri)
                            else -> outputUri
                        }
                        return RegularBatchExport.Destination(plan.scopeUri, target.toString(), "$authority:${tree.lastPathSegment}")
                    }

                    override fun write(target: RegularBatchExport.Destination): OutputStream =
                        error("Native PNG16 must use the protected descriptor writer.")

                    override fun writeNativePng16(target: RegularBatchExport.Destination, originals: Set<NativeBatchFileIdentity>): OutputStream {
                        return try {
                            openEmptyNativePng16BatchDestination(fixture.resolver, Uri.parse(target.uri), originals)
                        } catch (failure: IOException) {
                            refusal.set(failure.message)
                            throw failure
                        }
                    }

                    override fun read(target: RegularBatchExport.Destination): InputStream =
                        error("Native batch must use the protected readback descriptor.")
                    override fun readNativeDelivery(target: RegularBatchExport.Destination, originals: Set<NativeBatchFileIdentity>) =
                        openDistinctNativeBatchReadback(fixture.resolver, Uri.parse(target.uri), originals)
                }
                val source = RegularCatalog.SourceAsset(UUID.randomUUID(), sourceUri.toString(), sha256(originalBytes),
                    originalBytes.size.toLong(), png16Srgb = if (bayerDng || p3Original) null else RegularCatalog.Png16Srgb(3, 2),
                    bayerDng = if (bayerDng) RegularCatalog.BayerDng(3, 2) else null,
                    png16DisplayP3 = if (p3Original) RegularCatalog.Png16DisplayP3(3, 2) else null)
                val itemId = UUID.randomUUID()
                val recipe = EditDocument(grade = Grade(exposure = -1f))
                val original = (RegularCatalog.empty().importOriginal(source, itemId, UUID.randomUUID(),
                    "Precision Batch", recipe) as RegularCatalog.Update.Accepted).catalog
                val collectionId = UUID.randomUUID()
                val catalog = (original.createSmartCollection(collectionId, "Native batch deliveries",
                    RegularCatalog.SmartRule(flag = RegularCatalog.Flag.UNFLAGGED)) as RegularCatalog.Update.Accepted).catalog
                assertTrue(fixture.catalogStore.commit(null, catalog) is RegularCatalogStore.Result.Ok)
                val runner: (Context) -> RegularBatchRunner = { storage -> RegularBatchRunner(storage, documents) }

                val paused = ActivityScenario.launch(MainActivity::class.java).use { host ->
                    val picker = FolderPicker()
                    mount(host, fixture, picker, runner)
                    openBatch(collectionId)
                    tap("Select all shown")
                    compose.onNodeWithText("Choose output folder…").assertIsNotEnabled()
                    val precision = await(profileLabel)
                    if (tiffOutput || !precision.isDisplayed()) precision.performScrollTo()
                    precision.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    if (bayerDng) compose.onNodeWithText("16-bit Display P3 PNG").assertDoesNotExist()
                    compose.onNodeWithText("Output sizes…").assertIsNotEnabled()
                    tap("Choose output folder…")
                    deliver(picker, firstFolder)
                    await("Destination uncertain").assertIsDisplayed()
                    requireNotNull(runner(fixture.storage).active()).job
                }
                assertEquals("The batch destination refers to the original. It was left untouched.", refusal.get())
                assertArrayEquals(originalBytes, fixture.read(sourceUri))
                assertEquals(0L, outputFile.length())
                val frozen = paused.items.single()
                val attempted = frozen.outputs.single()
                assertEquals(recipe, frozen.document())
                assertEquals(source, frozen.source)
                assertEquals(!tiffOutput, attempted.plan.nativePng16)
                assertEquals(tiffProfile, attempted.plan.nativeTiff16Profile)
                assertEquals(!tiffOutput && displayP3, attempted.plan.displayP3Png)
                assertEquals(Phase.UNCERTAIN, attempted.phase)
                assertEquals(alias.toString(), requireNotNull(attempted.currentAttempt).destination.uri)
                val stage = requireNotNull(attempted.stage)
                assertEquals(RegularBatchExport.StagePixelSize(3, 2), stage.pixelSize)

                val journal = File(fixture.storage.filesDir,
                    "${RegularBatchExportStore.DIRECTORY_NAME}/${paused.jobId}/${RegularBatchExportStore.PUBLISHED_FILE_NAME}")
                DataInputStream(journal.inputStream()).use { wire ->
                    assertEquals(0x475a424a, wire.readInt())
                    assertEquals(when {
                        tiffOutput -> 11
                        p3Original -> 9
                        bayerDng -> 8
                        displayP3 -> 7
                        else -> 6
                    }, wire.readUnsignedShort())
                }
                assertEquals(paused.snapshot, journal.inputStream().use { RegularBatchExportCodec.read(it).job.snapshot })
                val latest = snapshot(fixture.catalogStore)
                val changed = (latest.catalog.edit(itemId, requireNotNull(latest.catalog.item(itemId)).version,
                    UUID.randomUUID(), EditDocument()) as RegularCatalog.Update.Accepted).catalog
                assertTrue(fixture.catalogStore.commit(latest.identity, changed) is RegularCatalogStore.Result.Ok)

                ActivityScenario.launch(MainActivity::class.java).use { host ->
                    val picker = FolderPicker()
                    mount(host, fixture, picker, runner)
                    openBatch(collectionId)
                    await(profileLabel).assertIsDisplayed()
                    assertEquals(paused.snapshot, requireNotNull(runner(fixture.storage).active()).job.snapshot)
                    tap("Retry in a different folder…")
                    deliver(picker, secondFolder)
                    await("1 of 1 verified", 60_000).assertIsDisplayed()
                }

                val completed = requireNotNull(runner(fixture.storage).active()).job
                val finalItem = completed.items.single()
                val final = finalItem.outputs.single()
                assertEquals(frozen.recipe, finalItem.recipe)
                assertEquals(frozen.source, finalItem.source)
                assertEquals(attempted.plan, final.plan)
                assertEquals(stage, final.stage)
                assertEquals(2, final.attempts.size)
                assertEquals(attempted.currentAttempt, final.attempts.first())
                val output = fixture.read(outputUri)
                val publication = requireNotNull(final.publication)
                assertEquals(outputUri.toString(), publication.destination.uri)
                assertEquals(RegularBatchExport.Bytes(sha256(output), output.size.toLong()), publication.independentlyRead)
                if (inputProfile != null && convertedUri != null) {
                    val p3 = independentlyReadProfilePng16(output, inputProfile)
                    assertNativeP3InputFirstSample(p3, intArrayOf(33557, 16326, 8086))
                    val changedCatalog = snapshot(fixture.catalogStore)
                    val changedItem = requireNotNull(changedCatalog.catalog.item(itemId))
                    assertEquals(EditDocument(), changedItem.head.document())
                    val authored = (changedCatalog.catalog.edit(itemId, changedItem.version, UUID.randomUUID(), recipe)
                        as RegularCatalog.Update.Accepted).catalog
                    assertTrue(fixture.catalogStore.commit(changedCatalog.identity, authored) is RegularCatalogStore.Result.Ok)
                    ActivityScenario.launch(MainActivity::class.java).use { host ->
                        val picker = FolderPicker()
                        mount(host, fixture, picker, runner)
                        openBatch(collectionId)
                        tap("New batch")
                        tap("Select all shown")
                        val srgbFormat = await("16-bit sRGB PNG")
                        if (!srgbFormat.isDisplayed()) srgbFormat.performScrollTo()
                        srgbFormat.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                        tap("Choose output folder…")
                        deliver(picker, conversionFolder)
                        await("1 of 1 verified", 60_000).assertIsDisplayed()
                    }
                    val convertedJob = requireNotNull(runner(fixture.storage).active()).job
                    assertTrue(completed.jobId != convertedJob.jobId)
                    val converted = convertedJob.items.single()
                    assertEquals(source, converted.source)
                    assertEquals(recipe, converted.document())
                    assertEquals(requireNotNull(authored.item(itemId)).head.id, converted.revisionId)
                    val convertedOutput = converted.outputs.single()
                    assertTrue(convertedOutput.plan.nativePng16 && !convertedOutput.plan.displayP3Png)
                    assertEquals(Phase.VERIFIED, convertedOutput.phase)
                    assertEquals(1, convertedOutput.attempts.size)
                    val convertedProof = requireNotNull(convertedOutput.publication)
                    assertEquals(convertedUri.toString(), convertedProof.destination.uri)
                    val delivered = fixture.read(convertedUri)
                    assertEquals(RegularBatchExport.Bytes(sha256(delivered), delivered.size.toLong()), convertedProof.independentlyRead)
                    val convertedJournal = File(fixture.storage.filesDir,
                        "${RegularBatchExportStore.DIRECTORY_NAME}/${convertedJob.jobId}/${RegularBatchExportStore.PUBLISHED_FILE_NAME}")
                    DataInputStream(convertedJournal.inputStream()).use {
                        assertEquals(0x475a424a, it.readInt())
                        assertEquals(9, it.readUnsignedShort())
                    }
                    assertEquals(convertedJob.snapshot, convertedJournal.inputStream().use {
                        RegularBatchExportCodec.read(it).job.snapshot
                    })
                    val srgb = independentlyReadProfilePng16(delivered)
                    assertNativeP3InputFirstSample(srgb, intArrayOf(36133, 15062, 5154))
                    assertArrayEquals(output, fixture.read(outputUri))
                } else if (tiffOutput) {
                    assertNativeBatchTiff16Delivery(output)
                } else {
                    assertNativeBatchPng16Delivery(
                        output, displayP3, bayerDng, expectedSrgbIntent = if (srgbIcc != null) 1 else 0
                    )
                }
                assertArrayEquals(originalBytes, fixture.read(sourceUri))
            }
        } finally {
            folder.deleteRecursively()
        }
    }

    private fun assertNativeP3InputFirstSample(samples: IntArray, rgb: IntArray) {
        for (i in rgb.indices) assertEquals(rgb[i].toDouble(), samples[i].toDouble(), 1.0)
        assertEquals(12345, samples[3])
    }

    private fun batchRgba16Fixture(
        firstAlpha: Int = 0x8123, srgbIcc: ByteArray? = null
    ): ByteArray = ByteArrayOutputStream().also { result ->
        fun DataOutputStream.chunk(name: String, data: ByteArray) {
            val tag = name.toByteArray(Charsets.US_ASCII)
            writeInt(data.size)
            write(tag)
            write(data)
            writeInt(CRC32().apply { update(tag); update(data) }.value.toInt())
        }
        DataOutputStream(result).use { png ->
            png.writeLong(0x89504E470D0A1A0AUL.toLong())
            png.chunk("IHDR", ByteBuffer.allocate(13).putInt(3).putInt(2).put(byteArrayOf(16, 6, 0, 0, 0)).array())
            if (srgbIcc == null) {
                png.chunk("sRGB", byteArrayOf(0))
            } else {
                val profile = ByteArrayOutputStream()
                DeflaterOutputStream(profile).use { it.write(srgbIcc) }
                png.chunk("iCCP", "Batch sRGB".encodeToByteArray() + byteArrayOf(0, 0) + profile.toByteArray())
            }
            val compressed = ByteArrayOutputStream()
            DataOutputStream(DeflaterOutputStream(compressed)).use { rows ->
                repeat(2) {
                    rows.writeByte(0)
                    intArrayOf(32768, 16384, 49152, firstAlpha, 32776, 0, 65535, 0xffff,
                        40000, 200, 9876, 0x1234).forEach(rows::writeShort)
                }
            }
            png.chunk("IDAT", compressed.toByteArray())
            png.chunk("IEND", byteArrayOf())
        }
    }.toByteArray()

    private fun assertNativeBatchTiff16Delivery(
        bytes: ByteArray, firstAlpha: Int = 0x8123,
        colorSpace: PrecisionTiff16.ColorSpace = PrecisionTiff16.ColorSpace.DISPLAY_P3
    ) {
        val tiff = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun short(at: Int) = tiff.getShort(at).toInt() and 0xffff
        assertEquals(0x4949, short(0))
        assertEquals(42, short(2))
        val directory = tiff.getInt(4)
        val count = short(directory)
        val entries = (0 until count).associate { index ->
            val at = directory + 2 + index * 12
            short(at) to at
        }
        assertEquals(count, entries.size)
        assertEquals(0, tiff.getInt(directory + 2 + count * 12))
        fun entry(tag: Int) = requireNotNull(entries[tag])
        fun scalar(tag: Int): Int {
            val at = entry(tag)
            assertEquals(1, tiff.getInt(at + 4))
            return when (short(at + 2)) {
                3 -> short(at + 8)
                4 -> tiff.getInt(at + 8)
                else -> error("Unexpected TIFF field type")
            }
        }
        assertEquals(3, scalar(256))
        assertEquals(2, scalar(257))
        assertEquals(1, scalar(259)) // Uncompressed.
        assertEquals(2, scalar(262)) // RGB.
        assertEquals(4, scalar(277))
        assertEquals(2, scalar(278))
        assertEquals(1, scalar(284))
        assertEquals(2, scalar(338)) // Straight alpha.
        val depth = entry(258)
        assertEquals(3, short(depth + 2))
        assertEquals(4, tiff.getInt(depth + 4))
        assertArrayEquals(intArrayOf(16, 16, 16, 16), IntArray(4) { short(tiff.getInt(depth + 8) + 2 * it) })
        val icc = entry(34_675)
        assertEquals(7, short(icc + 2))
        val profileLength = tiff.getInt(icc + 4)
        val (expectedLength, expectedSha) = when (colorSpace) {
            PrecisionTiff16.ColorSpace.SRGB -> 576 to
                "eb6cc98bea01536a45646fc1fbe57f0de8ae79440734fea099a9fe5672e2e262"
            PrecisionTiff16.ColorSpace.DISPLAY_P3 -> 588 to
                "f8ca23ac787e3ea2da1a82b85d2c08c1da3999cb7a6a6eb57ef85116f631c436"
        }
        assertEquals(expectedLength, profileLength)
        val start = tiff.getInt(icc + 8)
        assertEquals(expectedSha, sha256(bytes.copyOfRange(start, start + profileLength)))
        val strip = scalar(273)
        assertEquals(48, scalar(279))
        assertEquals(bytes.size, strip + 48)
        // IEC sRGB transfer at 0.5 linear exposure, with the D65 matrix conversion for Display P3.
        val rgb = when (colorSpace) {
            PrecisionTiff16.ColorSpace.SRGB -> intArrayOf(23644, 11370, 35918, 23650, 0, 48192, 29062, 100, 6494)
            PrecisionTiff16.ColorSpace.DISPLAY_P3 -> intArrayOf(22042, 12015, 34648, 21518, 2991, 46291, 26509, 4368, 7281)
        }
        repeat(2) { row ->
            val rgba = IntArray(12) { short(strip + row * 24 + it * 2) }
            for (i in rgb.indices) {
                assertEquals("$colorSpace TIFF16 sample $i", rgb[i].toDouble(), rgba[i + i / 3].toDouble(), 1.0)
            }
            assertArrayEquals(intArrayOf(firstAlpha, 0xffff, 0x1234), intArrayOf(rgba[3], rgba[7], rgba[11]))
        }
    }

    private fun assertNativeBatchPng16Delivery(
        bytes: ByteArray, displayP3: Boolean, bayerDng: Boolean, firstAlpha: Int = 0x8123,
        expectedSrgbIntent: Int = 0, hasXmp: Boolean = false
    ) {
        val compressed = ByteArrayOutputStream()
        val chunks = mutableListOf<String>()
        DataInputStream(bytes.inputStream()).use { png ->
            assertEquals(0x89504E470D0A1A0AUL.toLong(), png.readLong())
            while (true) {
                val size = png.readInt()
                assertTrue(size in 0..4096)
                val tag = ByteArray(4).also(png::readFully)
                val data = ByteArray(size).also(png::readFully)
                assertEquals(CRC32().apply { update(tag); update(data) }.value.toInt(), png.readInt())
                val kind = tag.toString(Charsets.US_ASCII)
                chunks += kind
                when (kind) {
                    "IHDR" -> assertArrayEquals(
                        ByteBuffer.allocate(13).putInt(3).putInt(2).put(byteArrayOf(16, (if (bayerDng) 2 else 6).toByte(), 0, 0, 0)).array(), data
                    )
                    "sRGB" -> assertArrayEquals(byteArrayOf(expectedSrgbIntent.toByte()), data)
                    "gAMA" -> assertArrayEquals(ByteBuffer.allocate(4).putInt(45455).array(), data)
                    "iCCP" -> {
                        val signature = "Display P3".toByteArray(Charsets.US_ASCII) + byteArrayOf(0, 0)
                        assertArrayEquals(signature, data.copyOfRange(0, signature.size))
                        val icc = InflaterInputStream(data.inputStream(signature.size, data.size - signature.size))
                            .use { it.readBytes() }
                        assertEquals(588, icc.size)
                        assertEquals("f8ca23ac787e3ea2da1a82b85d2c08c1da3999cb7a6a6eb57ef85116f631c436", sha256(icc))
                    }
                    "iTXt" -> assertTrue(hasXmp)
                    "IDAT" -> compressed.write(data)
                    "IEND" -> {
                        assertEquals(0, size)
                        assertEquals(-1, png.read())
                        break
                    }
                    else -> error("Unexpected native batch PNG chunk $kind")
                }
            }
        }
        val expectedChunks = if (displayP3) listOf("IHDR", "iCCP", "IDAT", "IEND")
            else listOf("IHDR", "sRGB", "gAMA", "IDAT", "IEND")
        assertEquals(if (hasXmp) 1 else 0, chunks.count { it == "iTXt" })
        assertEquals(expectedChunks, chunks.filterNot { it == "iTXt" })
        DataInputStream(InflaterInputStream(compressed.toByteArray().inputStream())).use { rows ->
            if (bayerDng) {
                val rgb = List(2) {
                    assertEquals(0, rows.readUnsignedByte())
                    IntArray(9) { rows.readUnsignedShort() }
                }
                // Independently calibrated -1 EV after the listed repair in the exact 3 × 2 native crop.
                // The unrepaired red at (1,1) would be 48693 instead of 28146.
                val repaired = intArrayOf(28146, 30581, 36483)
                val reference = intArrayOf(28146, 27927, 34127)
                for (i in repaired.indices) {
                    assertEquals(repaired[i].toDouble(), rgb[1][i + 3].toDouble(), 1.0)
                    assertEquals(reference[i].toDouble(), rgb[0][i].toDouble(), 1.0)
                }
                assertEquals(-1, rows.read())
                return
            }
            repeat(2) {
                assertEquals(0, rows.readUnsignedByte())
                val rgba = IntArray(12) { rows.readUnsignedShort() }
                if (displayP3) {
                    // W3C CSS Color 4 D65 matrices, with independently computed IEC transfer and 0.5 linear exposure.
                    val rgb = intArrayOf(22042, 12015, 34648, 21518, 2991, 46291, 26509, 4368, 7281)
                    for (i in rgb.indices) {
                        assertEquals("Display P3 RGB16 sample $i", rgb[i].toDouble(), rgba[i + i / 3].toDouble(), 1.0)
                    }
                } else {
                    // Independent sRGB transfer of the first two red codes at 0.5 linear exposure.
                    assertEquals(23644, rgba[0])
                    assertEquals(23650, rgba[4])
                }
                assertArrayEquals(intArrayOf(firstAlpha, 0xffff, 0x1234), intArrayOf(rgba[3], rgba[7], rgba[11]))
            }
            assertEquals(-1, rows.read())
        }
    }

    private fun assertDisplayP3BatchPng(bytes: ByteArray) {
        val compressed = ByteArrayOutputStream()
        val chunks = mutableListOf<String>()
        DataInputStream(bytes.inputStream()).use { png ->
            assertEquals(0x89504E470D0A1A0AUL.toLong(), png.readLong())
            while (true) {
                val count = png.readInt()
                assertTrue(count in 0..2_048)
                val type = ByteArray(4).also(png::readFully)
                val data = ByteArray(count).also(png::readFully)
                assertEquals(CRC32().apply { update(type); update(data) }.value.toInt(), png.readInt())
                val name = type.toString(Charsets.US_ASCII)
                chunks += name
                when (name) {
                    "IHDR" -> DataInputStream(data.inputStream()).use {
                        assertEquals(3, it.readInt())
                        assertEquals(2, it.readInt())
                        assertArrayEquals(byteArrayOf(8, 6, 0, 0, 0), it.readBytes())
                    }
                    "iCCP" -> {
                        val signature = "Display P3".toByteArray(Charsets.US_ASCII) + byteArrayOf(0, 0)
                        assertArrayEquals(signature, data.copyOfRange(0, signature.size))
                        val icc = InflaterInputStream(data.inputStream(signature.size, data.size - signature.size)).use { it.readBytes() }
                        assertEquals(588, icc.size)
                        assertEquals("f8ca23ac787e3ea2da1a82b85d2c08c1da3999cb7a6a6eb57ef85116f631c436", sha256(icc))
                    }
                    "IDAT" -> compressed.write(data)
                    "IEND" -> {
                        assertEquals(0, count)
                        assertEquals(-1, png.read())
                        break
                    }
                    else -> error("Unexpected managed PNG chunk $name")
                }
            }
        }
        assertEquals(listOf("IHDR", "iCCP", "IDAT", "IEND"), chunks)
        DataInputStream(InflaterInputStream(compressed.toByteArray().inputStream())).use { rows ->
            repeat(2) {
                assertEquals(0, rows.readUnsignedByte())
                // Display P3 native codes for sRGB red with full and partial straight alpha, and opaque black.
                assertArrayEquals(intArrayOf(234, 51, 35, 255, 234, 51, 35, 173, 0, 0, 0, 255),
                    IntArray(12) { rows.readUnsignedByte() })
            }
            assertEquals(-1, rows.read())
        }
    }

    private fun independentJpegCredit(bytes: ByteArray): String {
        val prefix = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.US_ASCII)
        val packets = mutableListOf<ByteArray>()
        DataInputStream(bytes.inputStream()).use { jpeg ->
            assertEquals(0xffd8, jpeg.readUnsignedShort())
            while (true) {
                val marker = jpeg.readUnsignedShort()
                if (marker == 0xffda) break
                assertEquals(0xff00, marker and 0xff00)
                val length = jpeg.readUnsignedShort() - 2
                assertTrue(length >= 0 && length <= jpeg.available())
                val body = ByteArray(length).also(jpeg::readFully)
                if (marker == 0xffe1 && body.size >= prefix.size &&
                    body.copyOfRange(0, prefix.size).contentEquals(prefix)) {
                    packets += body.copyOfRange(prefix.size, body.size)
                }
            }
        }
        val parser = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences = false
        }.newDocumentBuilder()
        parser.setEntityResolver { _, _ -> throw SAXException("Unexpected external resource") }
        val xmp = parser.parse(packets.single().inputStream())
        val credit = xmp.getElementsByTagNameNS("http://ns.adobe.com/photoshop/1.0/", "Credit")
        assertEquals(1, credit.length)
        assertEquals(0, xmp.getElementsByTagNameNS("http://purl.org/dc/elements/1.1/", "description").length)
        assertEquals(0, xmp.getElementsByTagNameNS("http://ns.adobe.com/xap/1.0/rights/", "UsageTerms").length)
        assertEquals(0, xmp.getElementsByTagNameNS("http://ns.adobe.com/exif/1.0/", "GPSLatitude").length)
        return credit.item(0).textContent
    }

    private fun assertNativeCatalogText(packet: ByteArray, expected: RegularCatalogXmp.TitleCaption?) {
        val parser = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences = false
        }.newDocumentBuilder()
        parser.setEntityResolver { _, _ -> throw SAXException("Unexpected external resource") }
        val document = parser.parse(packet.inputStream())
        for ((tag, text) in listOf("title" to expected?.title, "description" to expected?.caption)) {
            val property = document.getElementsByTagNameNS("http://purl.org/dc/elements/1.1/", tag)
            assertEquals(if (text == null) 0 else 1, property.length)
            if (text != null) {
                val element = property.item(0) as org.w3c.dom.Element
                val entries = element.getElementsByTagNameNS("http://www.w3.org/1999/02/22-rdf-syntax-ns#", "li")
                assertEquals(1, entries.length)
                val entry = entries.item(0) as org.w3c.dom.Element
                assertEquals("x-default", entry.getAttributeNS("http://www.w3.org/XML/1998/namespace", "lang"))
                assertEquals(text, entry.textContent)
            }
        }
    }

    private fun baselineJpegFrame(bytes: ByteArray, expectedLumaDcQuantizer: Int? = null): Pair<Int, Int> {
        val header = ByteBuffer.wrap(bytes)
        assertEquals(0xffd8, header.short.toInt() and 0xffff)
        var segment = 2
        var lumaDcQuantizer: Int? = null
        while (segment + 9 < bytes.size) {
            val marker = header.getShort(segment).toInt() and 0xffff
            val length = header.getShort(segment + 2).toInt() and 0xffff
            assertTrue((marker and 0xff00) == 0xff00 && length >= 2)
            if (marker == 0xffdb && length >= 67 && header.get(segment + 4).toInt() == 0) {
                lumaDcQuantizer = header.get(segment + 5).toInt() and 0xff
            }
            if (marker == 0xffc0) {
                if (expectedLumaDcQuantizer != null) {
                    assertEquals("JPEG luminance DC quantizer", expectedLumaDcQuantizer, lumaDcQuantizer)
                }
                assertEquals(8, header.get(segment + 4).toInt())
                return (header.getShort(segment + 7).toInt() and 0xffff) to
                    (header.getShort(segment + 5).toInt() and 0xffff)
            }
            assertTrue(marker != 0xffda)
            segment += 2 + length
        }
        error("The provider JPEG did not contain a baseline frame.")
    }

    private fun writeBatchLandscapeJpeg(file: File, width: Int, height: Int, index: Int) {
        // Original synthetic terrain, gradual tones and bounded texture. Keep one bitmap and one row.
        val ridge = IntArray(width) { x ->
            val phase = x * 9.0 / width + index * .6
            (height * (.54 + .08 * StrictMath.sin(phase) + .016 * StrictMath.sin(phase * 3.7))).toInt()
        }
        val random = java.util.Random(54021L + index)
        val row = IntArray(width)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.setHasAlpha(false)
            for (y in 0 until height) {
                for (x in row.indices) {
                    val depth = y - ridge[x]
                    val band = (x + y / 2 + index * 29) % 93
                    val texture = (minOf(band, 92 - band) - 23) / 3 + random.nextInt(33) - 16
                    row[x] = if (depth < 0) {
                        val light = 85 + 52 * y / height + texture
                        Color.rgb(light, light + 22, light + 50)
                    } else {
                        val light = 45 + 95 * depth / height + texture
                        Color.rgb(light + 22, light + 34, light + 12)
                    }
                }
                bitmap.setPixels(row, 0, width, 0, y, width, 1)
            }
            val markerEdge = 256
            val left = width / 4 - markerEdge / 2
            val top = height / 4 - markerEdge / 2
            row.fill(photoScaleMarker(index), 0, markerEdge)
            repeat(markerEdge) { y ->
                bitmap.setPixels(row, 0, markerEdge, left, top + y, markerEdge, 1)
            }
            file.outputStream().buffered().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
        } finally {
            bitmap.recycle()
        }
    }

    private fun photoScaleMarker(sourceIndex: Int): Int = when (sourceIndex) {
        0 -> Color.rgb(224, 96, 96)
        1 -> Color.rgb(96, 224, 96)
        2 -> Color.rgb(96, 96, 224)
        else -> error("Unknown photo-scale source index $sourceIndex")
    }

    private fun assertPhotoScaleMarker(bitmap: Bitmap, sourceIndex: Int, format: ImageExportFormat) {
        val marker = photoScaleMarker(sourceIndex)
        // With the other grade controls neutral, −0.5 EV scales each encoded channel by 1/√2.
        // The centers of the flat JPEG patches allow a small tolerance for both codec passes.
        fun exposed(channel: Int) = (channel / StrictMath.sqrt(2.0) + .5).toInt()
        val expected = listOf(exposed(Color.red(marker)), exposed(Color.green(marker)), exposed(Color.blue(marker)))
        val centerX = bitmap.width / 4
        val centerY = bitmap.height / 4
        val label = "Photo-scale source ${sourceIndex + 1} $format exposure marker"
        for (y in centerY - 1..centerY + 1) {
            for (x in centerX - 1..centerX + 1) {
                val pixel = bitmap.getPixel(x, y)
                assertEquals("$label red", expected[0].toDouble(), Color.red(pixel).toDouble(), 8.0)
                assertEquals("$label green", expected[1].toDouble(), Color.green(pixel).toDouble(), 8.0)
                assertEquals("$label blue", expected[2].toDouble(), Color.blue(pixel).toDouble(), 8.0)
            }
        }
    }

    private fun measurePhotoScaleBytes(resolver: ContentResolver, uri: Uri): RegularBatchExport.Bytes {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var length = 0L
        requireNotNull(resolver.openInputStream(uri)).use { source ->
            while (true) {
                val count = source.read(buffer)
                if (count < 0) break
                check(count > 0)
                digest.update(buffer, 0, count)
                length += count
            }
        }
        val sha = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        return RegularBatchExport.Bytes(sha, length)
    }

    private class PhotoScaleBatchDocuments(
        private val context: Context,
        private val authority: String,
        private val tree: Uri,
        private val folder: File
    ) : RegularBatchDocuments {
        class Delivery(val destination: RegularBatchExport.Destination, val file: File) {
            @Volatile var copyNanos: Long? = null
            @Volatile var readbackNanos: Long? = null
        }

        val deliveries = ConcurrentHashMap<UUID, Delivery>()
        private val resolver = context.contentResolver

        override fun persistScope(tree: Uri) = requireScope(tree)
        override fun requireScope(tree: Uri) { check(tree == this.tree) }

        override fun create(
            plan: RegularBatchExport.OutputPlan, beforeCreate: () -> Unit
        ): RegularBatchExport.Destination {
            requireScope(Uri.parse(plan.scopeUri))
            beforeCreate()
            val file = File(folder, plan.fileName).apply { check(createNewFile()) }
            val uri = FileProvider.getUriForFile(context, authority, file)
            val target = RegularBatchExport.Destination(plan.scopeUri, uri.toString(), "$authority:${plan.fileName}")
            check(deliveries.putIfAbsent(plan.id, Delivery(target, file)) == null)
            return target
        }

        override fun write(target: RegularBatchExport.Destination): OutputStream {
            val delivery = deliveries.values.single { it.destination == target }
            check(delivery.copyNanos == null && delivery.file.isFile && delivery.file.length() == 0L)
            val start = SystemClock.elapsedRealtimeNanos()
            val stream = requireNotNull(resolver.openOutputStream(Uri.parse(target.uri), "wt"))
            return object : FilterOutputStream(stream) {
                override fun write(buffer: ByteArray, offset: Int, length: Int) = stream.write(buffer, offset, length)

                override fun close() {
                    super.close()
                    delivery.copyNanos = SystemClock.elapsedRealtimeNanos() - start
                }
            }
        }

        override fun read(target: RegularBatchExport.Destination): InputStream {
            val delivery = deliveries.values.single { it.destination == target }
            check(delivery.copyNanos != null && delivery.readbackNanos == null)
            val start = SystemClock.elapsedRealtimeNanos()
            val stream = requireNotNull(resolver.openInputStream(Uri.parse(target.uri)))
            return object : FilterInputStream(stream) {
                override fun close() {
                    super.close()
                    delivery.readbackNanos = SystemClock.elapsedRealtimeNanos() - start
                }
            }
        }
    }

    private class PhotoScaleMemorySamples {
        data class Reading(val pssKiB: Long, val managedBytes: Long, val nativeBytes: Long)
        private data class Sample(val start: Long, val end: Long, val reading: Reading)

        private val runtime = Runtime.getRuntime()
        private val samples = mutableListOf<Sample>()

        fun read() = Reading(Debug.getPss(), runtime.totalMemory() - runtime.freeMemory(),
            Debug.getNativeHeapAllocatedSize())

        fun sample() {
            val start = SystemClock.elapsedRealtimeNanos()
            val reading = read()
            samples += Sample(start, SystemClock.elapsedRealtimeNanos(), reading)
        }

        // Called after joining the sampler. Keep only reads wholly inside the timed window.
        fun inFlightReceipt(start: Long, end: Long): String {
            val inFlight = samples.filter { it.start >= start && it.end <= end }
            if (inFlight.isEmpty()) return "inFlightSamples=0"
            val max = Reading(inFlight.maxOf { it.reading.pssKiB },
                inFlight.maxOf { it.reading.managedBytes }, inFlight.maxOf { it.reading.nativeBytes })
            val costMs = inFlight.sumOf { it.end - it.start } / 1_000_000.0
            return "inFlightSamples=${inFlight.size} inFlightMax=$max inFlightSamplingCostMs=$costMs"
        }
    }

    private fun mount(
        host: ActivityScenario<MainActivity>,
        fixture: Fixture,
        picker: FolderPicker,
        makeRunner: (Context) -> RegularBatchRunner
    ) {
        host.onActivity { activity ->
            val storage = fixture.contextFor(activity)
            activity.setContent {
                CompositionLocalProvider(
                    LocalContext provides storage,
                    LocalActivityResultRegistryOwner provides picker,
                    LocalRegularBatchRunnerFactory provides makeRunner
                ) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        PhotoEditorScreen(recoverStandaloneRegular = true)
                    }
                }
            }
        }
    }

    private fun openBatch(collectionId: UUID? = null, sort: RegularCatalog.SortOrder? = null) {
        tap("Options")
        val catalogCommand = "workspace-command-open_catalog"
        compose.waitUntil(15_000) { compose.onAllNodesWithTag(catalogCommand).fetchSemanticsNodes().isNotEmpty() }
        touchTag(catalogCommand)
        compose.waitUntil(15_000) { compose.onNodeWithTag(Tags.PANEL).isDisplayed() }
        if (collectionId != null) {
            touchTag(Tags.FILTER)
            compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.collection(collectionId))
            touchTag(Tags.collection(collectionId))
        }
        if (sort != null) chooseCatalogSort(sort)
        tap("Batch export…")
        compose.waitUntil(15_000) { compose.onNodeWithTag("regular-batch-panel").isDisplayed() }
    }

    private fun chooseCatalogSort(order: RegularCatalog.SortOrder) {
        compose.onNodeWithTag(Tags.LIST).performScrollToKey("metadata-filters")
        touchTag(Tags.SORT)
        touchTag(Tags.sort(order))
    }

    private fun verifyAndSetCustomBatchJpegSize(context: Context, size: ExportPixelSize) {
        val memory = requireNotNull(context.getSystemService(ActivityManager::class.java))
        val maxEdge = ExportPixelSize.MAX_EDGE
        val pixelLimit = minOf(ExportPixelSize.MAX_PIXELS, GeometryMath.safeExportPixels(memory.memoryClass))
        assertTrue("Two individually allowed sides must exceed the current total pixel budget.",
            maxEdge.toLong() * maxEdge > pixelLimit)

        touchTag("regular-batch-custom-size-JPEG")
        val fieldTag = "regular-batch-custom-JPEG"
        val width = compose.onNodeWithTag("$fieldTag-width")
        val height = compose.onNodeWithTag("$fieldTag-height")
        val error = compose.onNodeWithTag("$fieldTag-error")
        val apply = await("Apply sizes")

        fun enter(field: SemanticsNodeInteraction, value: Int) {
            field.performScrollTo().assertIsDisplayed().assertIsEnabled().performTextReplacement(value.toString())
        }

        enter(width, maxEdge + 1)
        enter(height, size.height)
        error.performScrollTo().assertIsDisplayed().assertTextContains("Enter a width from 1 to $maxEdge pixels.")
        apply.assertIsDisplayed().assertIsNotEnabled()

        enter(width, maxEdge)
        enter(height, maxEdge)
        val numbers = NumberFormat.getIntegerInstance()
        val total = numbers.format(pixelLimit)
        val maxHeight = numbers.format(pixelLimit / maxEdge)
        error.performScrollTo().assertIsDisplayed().assertTextContains(
            "This device can export up to $total total pixels. " +
                "At this width, enter a height of $maxHeight pixels or less."
        )
        apply.assertIsDisplayed().assertIsNotEnabled()

        enter(width, size.width)
        enter(height, size.height)
        error.assertDoesNotExist()
        apply.assertIsDisplayed().assertIsEnabled()
    }

    private fun setBatchCustomSize(format: String, size: ExportPixelSize) {
        touchTag("regular-batch-custom-size-$format")
        compose.onNodeWithTag("regular-batch-custom-$format-width").performScrollTo()
            .performTextReplacement(size.width.toString())
        compose.onNodeWithTag("regular-batch-custom-$format-height").performScrollTo()
            .performTextReplacement(size.height.toString())
    }

    private fun touchTag(tag: String) {
        val node = compose.onNodeWithTag(tag)
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun await(label: String, timeoutMillis: Long = 15_000): SemanticsNodeInteraction {
        compose.waitUntil(timeoutMillis) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        return compose.onNodeWithText(label)
    }

    private fun tap(label: String) {
        val node = await(label)
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun deliver(picker: FolderPicker, uri: Uri?) {
        compose.waitUntil(15_000) { picker.pending != null }
        compose.runOnIdle { picker.deliver(uri) }
    }

    private class FolderPicker : ActivityResultRegistryOwner {
        @Volatile var pending: Int? = null
            private set
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?
            ) {
                check(contract is ActivityResultContracts.OpenDocumentTree && input == null && pending == null)
                pending = requestCode
            }
        }

        fun deliver(uri: Uri?) {
            val code = checkNotNull(pending)
            pending = null
            check(activityResultRegistry.dispatchResult(code, uri))
        }

        fun replay(code: Int, uri: Uri?) {
            activityResultRegistry.dispatchResult(code, uri)
        }
    }

    private suspend fun snapshot(store: RegularCatalogStore): RegularCatalogStore.Snapshot =
        (store.load() as RegularCatalogStore.Result.Ok).value

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun checkpoint(message: String) { Log.i("RegularBatchOwnerScale", message) }
}
