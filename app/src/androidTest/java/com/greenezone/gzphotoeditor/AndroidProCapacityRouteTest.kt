package com.greenezone.gzphotoeditor

import android.app.Activity
import android.app.ActivityManager
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.DataOutputStream
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlin.concurrent.thread
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProCapacityRouteTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val resolver get() = rule.activity.contentResolver
    private val memoryClass get() = (rule.activity.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).memoryClass
    private val budget get() = GeometryMath.safeExportPixels(memoryClass)
    private val source12 = ProPixelSize(4000, 3000)
    private val source24 = ProPixelSize(6000, 4000)

    private class Work(val context: Context, val dir: File, val source: Uri, val name: String) {
        val document = mutableStateOf(ProDocument())
        val session = mutableStateOf(ProWorkspaceSession())
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        var output: Uri? = null
        var opened = 0
        var exportAttempts = 0
        val pickerResponse = AtomicLong()
    }

    @Test fun twelveMegapixelProviderOriginalUsesTheDisclosedNativeOrBudgetedOutput() =
        withWork(source12, "12mp") { work, owned, originalSha ->
            val expectFull = InstrumentationRegistry.getArguments().getString("proCapacityProfile", "standard") == "full12"
            assertEquals(12_000_000L, source12.pixelCount)
            val selected = source12.within(ProMath.MAX_EXPORT_EDGE, budget)
            if (expectFull) {
                assertTrue("The full12 probe requires actual platform and runtime space for a 12MP export.",
                    budget >= source12.pixelCount && Runtime.getRuntime().maxMemory() >= 293L * 1_048_576)
                assertEquals(source12, selected)
            }
            emit("12mp-profile", "requiredFull=$expectFull memoryClassMiB=$memoryClass exportBudget=$budget " +
                "source=${source12.width}x${source12.height} expected=${selected.width}x${selected.height} " +
                "sourceSha256=$originalSha")
            val opened = measure(work, "12mp-import-preview") { openSource(work, source12) }
            assertWorkingPhotoPixels()
            val expectedSession = rule.runOnIdle { work.session.value }

            measure(work, "12mp-mounted-picker-cancel") {
                openPngDialog(source12, selected, chooseFormat = true)
                touch("Save PNG")
                waitText("Export canceled.")
                rule.waitUntil(15_000) {
                    PendingExportJournal(work.context.filesDir).read(ExportWorkspace.PRO) == null
                }
                val observed = SystemClock.elapsedRealtimeNanos()
                val response = work.pickerResponse.get()
                assertTrue(response > 0L && observed >= response)
                emit("12mp-picker-cancel", "pickerResultToSettledMs=${(observed - response) / 1_000_000}")
            }
            rule.runOnIdle {
                assertEquals(1, work.exportAttempts)
                assertEquals(opened, work.document.value)
                assertEquals(expectedSession.history, work.session.value.history)
                assertEquals(expectedSession.sourceRevision, work.session.value.sourceRevision)
            }

            val output = exportPng(work, owned, source12, selected, chooseFormat = false, stage = "12mp-mounted-png")
            assertOutput(output, selected, withFilledShape = false)
            if (selected == source12) assertNativeHighFrequencyPixels(output)
            assertEquals(originalSha, digest(work.source))
            rule.runOnIdle {
                assertEquals(2, work.exportAttempts)
                assertEquals(opened, work.document.value)
                assertEquals(expectedSession.history, work.session.value.history)
            }
            emit("12mp-result", "nativeFull=${selected == source12} output=${selected.width}x${selected.height} " +
                "outputSha256=${digest(output)} sourceSha256=$originalSha")
        }

    @Test fun twentyFourMegapixelOriginalRemainsEditableAtTheLayerCapAndStopsCanceledRasterWork() =
        withWork(source24, "24mp") { work, owned, originalSha ->
            assertEquals(24_000_000L, source24.pixelCount)
            assertEquals(4096, ProMath.MAX_EXPORT_EDGE)
            assertEquals(12, ProMath.MAX_LAYERS)
            val outputSize = source24.within(ProMath.MAX_EXPORT_EDGE, budget)
            assertNotEquals(source24, outputSize)
            assertTrue(outputSize.edge <= 4096 && outputSize.pixelCount <= budget)
            emit("24mp-profile", "memoryClassMiB=$memoryClass exportBudget=$budget native=6000x4000 " +
                "output=${outputSize.width}x${outputSize.height} sourceSha256=$originalSha")
            val imported = measure(work, "24mp-import-preview") { openSource(work, source24) }
            assertWorkingPhotoPixels()
            val original = imported.layers.single()
            val seedName = work.name + " seed"
            val seed = imported.copy(layers = listOf(original) + List(10, ::smallCornerShape))
            assertTrue(ProMath.valid(seed))
            assertTrue(ProStore.save(work.context, seedName, seed))
            try {
                measure(work, "24mp-named-open-and-twelfth-layer") {
                    openNamed(work, seedName)
                    rule.waitUntil(20_000) { work.document.value == seed }
                    rule.openProTool("Layers")
                    touch("+ Add layer", scroll = true)
                    touch("Shape layer", scroll = true)
                    rule.waitUntil(20_000) { work.document.value.layers.size == 12 }
                    rule.openProTool("Shapes")
                    touch("Filled", scroll = true)
                    rule.waitUntil(20_000) {
                        work.document.value.layers.last().edits.creative.shapes.singleOrNull()?.filled == true
                    }
                    rule.openProTool("Layers")
                    rule.onNodeWithText("+ Add layer", substring = false).performScrollTo()
                        .assertIsDisplayed().assertIsNotEnabled()
                }
                val edited = rule.runOnIdle {
                    val doc = work.document.value
                    assertEquals(seed.layers, doc.layers.dropLast(1))
                    assertEquals(original, doc.layers.first())
                    assertEquals(source24, doc.canvasSize)
                    assertEquals(source24, doc.layers.first().sourceSize)
                    assertEquals(11, work.session.value.selectedLayer)
                    assertEquals(0xff111111.toInt(), doc.layers.last().edits.creative.shapes.single().color)
                    doc
                }
                val editHistory = rule.runOnIdle { work.session.value.history }
                measure(work, "24mp-decoded-raster-cancel") {
                    cancelActualRaster(work, edited, outputSize)
                }
                rule.runOnIdle {
                    assertEquals(edited, work.document.value)
                    assertEquals(editHistory, work.session.value.history)
                }
                assertEquals(originalSha, digest(work.source))

                val output = exportPng(work, owned, source24, outputSize, chooseFormat = true,
                    stage = "24mp-twelve-layer-png")
                assertOutput(output, outputSize, withFilledShape = true)
                measure(work, "24mp-save-and-open-editable-twelve-layers") {
                    option("Save project as…")
                    val field = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
                    field.performTextReplacement(work.name)
                    field.assertTextContains(work.name, substring = false)
                    val save = rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                    save.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    rule.waitUntil(20_000) { work.session.value.saveTarget.savedRef?.name == work.name }
                    assertEquals(edited, requireNotNull(ProStore.loadNamed(work.context, work.name)).content.document)
                    rule.runOnIdle {
                        work.document.value = ProDocument()
                        work.session.value = ProWorkspaceSession()
                        work.generation.intValue++
                    }
                    waitText("Open a photo or create a canvas from Options.")
                    openNamed(work, work.name)
                    rule.waitUntil(20_000) { work.document.value == edited }
                }
                val canvas = rule.onNodeWithTag("pro-canvas")
                rule.waitUntil(30_000) {
                    val image = canvas.captureToImage()
                    image.toPixelMap()[image.width / 2, image.height / 2].toArgb() == 0xff111111.toInt()
                }
                assertEquals(originalSha, digest(work.source))
                emit("24mp-result", "native=6000x4000 activeLayers=12 deniedLayer=13 " +
                    "output=${outputSize.width}x${outputSize.height} outputSha256=${digest(output)} " +
                    "sourceSha256=$originalSha")
            } finally {
                ProStore.delete(work.context, seedName)
            }
        }

    private fun openSource(work: Work, expected: ProPixelSize): ProDocument {
        option("New Photo")
        rule.waitUntil(30_000) { work.document.value.layers.singleOrNull()?.uri == work.source.toString() }
        waitForPreview()
        return rule.runOnIdle {
            assertEquals(1, work.opened)
            assertEquals(expected, work.document.value.canvasSize)
            val photo = work.document.value.layers.single()
            assertEquals(expected, photo.sourceSize)
            assertNotNull(photo.layerId)
            assertNotNull(photo.nativePlacementId)
            work.document.value
        }
    }

    private fun openNamed(work: Work, name: String) {
        option("Open project…")
        touch(name, scroll = true)
        rule.waitUntil(30_000) { work.session.value.saveTarget.savedRef?.name == name }
        waitForPreview()
    }

    private fun waitForPreview() = rule.waitUntil(30_000) {
        rule.onAllNodesWithContentDescription("Pro editable composition", substring = false)
            .fetchSemanticsNodes().isNotEmpty()
    }

    private fun assertWorkingPhotoPixels() {
        val canvas = rule.onNodeWithTag("pro-canvas")
        rule.waitUntil(30_000) {
            val image = canvas.captureToImage()
            val scale = minOf(image.width.toFloat(), image.height * 1.4f)
            val dx = (scale * .20f).roundToInt()
            val dy = (scale * .14f).roundToInt()
            val pixels = image.toPixelMap()
            pixels[image.width / 2 - dx, image.height / 2 - dy].toArgb() == Color.RED &&
                pixels[image.width / 2 + dx, image.height / 2 + dy].toArgb() == Color.YELLOW
        }
    }

    private fun openPngDialog(intended: ProPixelSize, safe: ProPixelSize, chooseFormat: Boolean) {
        option("Export image…")
        val shape = "${safe.width} × ${safe.height} pixels"
        val shown = if (safe == intended) shape else "$shape on this device. " +
            "Project canvas: ${intended.width} × ${intended.height} pixels."
        rule.onNodeWithText("Output: " + shown, substring = false).performScrollTo().assertIsDisplayed()
        if (chooseFormat) {
            touch("JPEG · JPG  ▾", scroll = true)
            touch("PNG · Lossless")
        }
    }

    private fun exportPng(
        work: Work, owned: MutableList<Uri>, intended: ProPixelSize, safe: ProPixelSize,
        chooseFormat: Boolean, stage: String
    ): Uri {
        val sink = media(owned, "output.png") { it.write(byteArrayOf(17, 23, 41)) }
        rule.runOnIdle { work.output = sink }
        measure(work, stage) {
            openPngDialog(intended, safe, chooseFormat)
            touch("Save PNG")
            waitText("Exported ${safe.width} × ${safe.height}.", substring = true)
            rule.waitUntil(45_000) {
                PendingExportJournal(work.context.filesDir).read(ExportWorkspace.PRO) == null
            }
        }
        return sink
    }

    private fun assertOutput(uri: Uri, expected: ProPixelSize, withFilledShape: Boolean) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        requireNotNull(resolver.openInputStream(uri)).use { BitmapFactory.decodeStream(it, null, bounds) }
        assertEquals(expected.width, bounds.outWidth)
        assertEquals(expected.height, bounds.outHeight)
        assertEquals("image/png", bounds.outMimeType)
        val bitmap = requireNotNull(resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = 8 })
        })
        try {
            fun at(x: Double, y: Double) = bitmap.getPixel((x * bitmap.width).toInt(), (y * bitmap.height).toInt())
            assertEquals(Color.RED, at(.24, .26))
            assertEquals(Color.GREEN, at(.76, .26))
            assertEquals(Color.BLUE, at(.24, .74))
            assertEquals(Color.YELLOW, at(.76, .74))
            if (withFilledShape) assertEquals(0xff111111.toInt(), at(.51, .51))
        } finally { bitmap.recycle() }
    }

    @Suppress("DEPRECATION")
    private fun assertNativeHighFrequencyPixels(uri: Uri) {
        requireNotNull(resolver.openInputStream(uri)).use { source ->
            val decoder = requireNotNull(BitmapRegionDecoder.newInstance(source, false))
            try {
                assertEquals(4000, decoder.width)
                assertEquals(3000, decoder.height)
                val pixels = requireNotNull(decoder.decodeRegion(Rect(998, 760, 1000, 761), BitmapFactory.Options()))
                try {
                    assertEquals(Color.MAGENTA, pixels.getPixel(0, 0))
                    assertEquals(Color.WHITE, pixels.getPixel(1, 0))
                } finally { pixels.recycle() }
            } finally { decoder.recycle() }
        }
    }

    private fun cancelActualRaster(work: Work, doc: ProDocument, size: ProPixelSize) {
        val decoded = CountDownLatch(1)
        val returnToRenderer = CountDownLatch(1)
        val requested = AtomicLong()
        val observed = AtomicLong()
        val stopped = AtomicLong()
        var photo: Bitmap? = null
        val signal = CancellationException("capacity fixture canceled after a decoded original")
        val worker = Executors.newSingleThreadExecutor()
        val task = worker.submit {
            try {
                val result = ProRaster.renderWithLoader(doc, size.width, size.height, preview = false, cancel = {
                    if (requested.get() != 0L) {
                        observed.compareAndSet(0L, SystemClock.elapsedRealtimeNanos())
                        throw signal
                    }
                }) { layer, edge, pixels ->
                    assertEquals(work.source.toString(), layer.uri)
                    val acquired = ImagePipeline.decode(resolver, Uri.parse(layer.uri), edge, pixels)
                    photo = acquired
                    decoded.countDown()
                    try {
                        check(returnToRenderer.await(15, TimeUnit.SECONDS))
                        acquired
                    } catch (error: Throwable) {
                        acquired.recycle()
                        throw error
                    }
                }
                result.recycle()
                fail("The real compositor published a canceled result")
            } catch (canceled: CancellationException) {
                assertSame(signal, canceled)
            } finally { stopped.set(SystemClock.elapsedRealtimeNanos()) }
        }
        try {
            assertTrue("The working raster reached real provider decode", decoded.await(40, TimeUnit.SECONDS))
            val image = requireNotNull(photo)
            val (width, height) = image.width to image.height
            assertTrue(width >= size.width && height >= size.height)
            assertTrue(width.toLong() * height <= 12_000_000L)
            assertFalse(image.isRecycled)
            val start = SystemClock.elapsedRealtimeNanos()
            requested.set(start)
            returnToRenderer.countDown()
            task.get(20, TimeUnit.SECONDS)
            assertTrue("The owned decode bitmap is recycled after worker teardown", image.isRecycled)
            assertTrue(observed.get() >= start && stopped.get() >= observed.get())
            emit("24mp-worker-cancel", "decode=${width}x${height} observedUs=${(observed.get() - start) / 1_000} " +
                "workerStoppedUs=${(stopped.get() - start) / 1_000} recycled=true")
        } finally {
            returnToRenderer.countDown()
            worker.shutdownNow()
        }
    }

    private fun smallCornerShape(index: Int): ProLayer =
        ProLayer("", name = "Corner " + (index + 1), kind = ProLayerKind.SHAPE,
            x = .02f + index * .015f, y = .03f, layerId = UUID.randomUUID().toString(),
            edits = EditDocument(creative = CreativeDocument(shapes = listOf(
                ShapeOverlay(width = .025f, height = .025f, color = Color.WHITE, filled = true)
            ))))

    private fun withWork(
        source: ProPixelSize, tag: String, body: (Work, MutableList<Uri>, String) -> Unit
    ) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-capacity-$tag").toFile()
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = File(folder, "files").apply { mkdirs() }
            override fun getCacheDir() = File(folder, "cache").apply { mkdirs() }
        }
        val owned = mutableListOf<Uri>()
        var fixture: Work? = null
        try {
            val uri = media(owned, "$tag.png") { writeFixturePng(it, source) }
            val sourceDigest = digest(uri)
            val work = Work(context, folder, uri, "Capacity " + System.nanoTime().toString().takeLast(8))
            fixture = work
            mount(work)
            body(work, owned, sourceDigest)
        } finally {
            fixture?.let { work ->
                rule.runOnIdle { work.mounted.value = false }
                rule.waitForIdle()
                ProStore.delete(work.context, work.name)
            }
            owned.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    private fun mount(work: Work) {
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
                ) {
                    val intent = contract.createIntent(rule.activity, input)
                    val uri = when (contract) {
                        is ActivityResultContracts.PickVisualMedia -> work.source.also { work.opened++ }
                        is ActivityResultContracts.StartActivityForResult -> {
                            assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                            assertEquals("image/png", intent.type)
                            work.exportAttempts++
                            work.pickerResponse.set(SystemClock.elapsedRealtimeNanos())
                            work.output
                        }
                        else -> error("Unexpected capacity picker")
                    }
                    if (uri == null) dispatchResult(requestCode, Activity.RESULT_CANCELED, null)
                    else dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(uri).apply {
                        clipData = ClipData.newUri(resolver, "Capacity fixture", uri)
                    })
                }
            }
        }
        rule.setContent {
            if (work.mounted.value) key(work.generation.intValue) {
                CompositionLocalProvider(LocalContext provides work.context, LocalActivityResultRegistryOwner provides owner) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        ProWorkspaceScreenContent(work.document.value, { work.document.value = it }, {}, {},
                            work.session.value, { work.session.value = it })
                    }
                }
            }
        }
    }

    private fun media(owned: MutableList<Uri>, label: String, write: (OutputStream) -> Unit): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-capacity-" + System.nanoTime() + "-" + label)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        owned += uri
        requireNotNull(resolver.openOutputStream(uri, "wt")).use(write)
        assertEquals(1, resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null))
        return uri
    }

    private fun digest(uri: Uri): String {
        val hash = MessageDigest.getInstance("SHA-256")
        requireNotNull(resolver.openInputStream(uri)).use { input ->
            val bytes = ByteArray(65_536)
            while (true) {
                val count = input.read(bytes)
                if (count < 0) break
                check(count > 0)
                hash.update(bytes, 0, count)
            }
        }
        return hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    private fun option(label: String) {
        touch("Options")
        touch(label, scroll = true)
    }

    private fun touch(label: String, scroll: Boolean = false) {
        val node = rule.onNodeWithText(label, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun waitText(label: String, substring: Boolean = false) {
        rule.waitUntil(60_000) {
            rule.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private data class Sample(
        val javaUsed: Long, val javaCommitted: Long, val nativeUsed: Long,
        val pssKiB: Int, val graphicsKiB: Long?, val cacheBytes: Long, val filesBytes: Long
    ) {
        fun combine(other: Sample) = Sample(
            maxOf(javaUsed, other.javaUsed), maxOf(javaCommitted, other.javaCommitted),
            maxOf(nativeUsed, other.nativeUsed), maxOf(pssKiB, other.pssKiB),
            listOfNotNull(graphicsKiB, other.graphicsKiB).maxOrNull(), maxOf(cacheBytes, other.cacheBytes),
            maxOf(filesBytes, other.filesBytes)
        )

        fun values() = "javaUsed=$javaUsed javaCommitted=$javaCommitted nativeUsed=$nativeUsed " +
            "pssKiB=$pssKiB graphicsKiB=${graphicsKiB ?: "unavailable"} cacheBytes=$cacheBytes filesBytes=$filesBytes"
    }

    private fun sample(work: Work): Sample {
        val runtime = Runtime.getRuntime()
        val info = Debug.MemoryInfo()
        Debug.getMemoryInfo(info)
        return Sample(runtime.totalMemory() - runtime.freeMemory(), runtime.totalMemory(),
            Debug.getNativeHeapAllocatedSize(), info.totalPss, info.getMemoryStat("summary.graphics")?.toLongOrNull(),
            ownedBytes(File(work.dir, "cache")), ownedBytes(File(work.dir, "files")))
    }

    private fun ownedBytes(dir: File): Long = dir.walkTopDown().maxDepth(3).filter(File::isFile).sumOf(File::length)

    private fun <T> measure(work: Work, label: String, run: () -> T): T {
        val stop = CountDownLatch(1)
        val initial = sample(work)
        var peak = initial
        var samples = 1
        val collector = thread(name = "pro-capacity-telemetry", isDaemon = true) {
            while (!stop.await(100, TimeUnit.MILLISECONDS)) {
                peak = peak.combine(sample(work))
                samples++
            }
        }
        val started = SystemClock.elapsedRealtimeNanos()
        var complete = false
        try {
            val result = run()
            complete = true
            return result
        } finally {
            val elapsed = (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000
            stop.countDown()
            collector.join(3000L)
            assertFalse("The bounded telemetry sampler did not stop", collector.isAlive)
            val final = sample(work)
            peak = peak.combine(final)
            emit(label, "completed=$complete elapsedMs=$elapsed samples=${samples + 1} periodMs=100 " +
                "runtimeMax=${Runtime.getRuntime().maxMemory()} " +
                "initial{${initial.values()}} peakSampled{${peak.values()}} final{${final.values()}}")
        }
    }

    private fun emit(name: String, values: String) {
        val line = "PRO_CAPACITY|$name|$values"
        android.util.Log.i("ProCapacity", line)
        InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
            putString("stream", "\n$line\n")
        })
    }

    /** Independent source fixture. Stream raw PNG scanlines in a bounded scratch buffer. */
    private fun writeFixturePng(stream: OutputStream, size: ProPixelSize) {
        val output = DataOutputStream(stream)
        output.write(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a))
        val header = java.io.ByteArrayOutputStream(13)
        DataOutputStream(header).let {
            it.writeInt(size.width)
            it.writeInt(size.height)
            it.write(byteArrayOf(8, 2, 0, 0, 0))
        }
        chunk(output, "IHDR", header.toByteArray(), 13)
        val idat = object : OutputStream() {
            override fun write(value: Int) = write(byteArrayOf(value.toByte()), 0, 1)
            override fun write(buffer: ByteArray, offset: Int, length: Int) {
                if (length == 0) return
                val bytes = if (offset == 0) buffer else buffer.copyOfRange(offset, offset + length)
                chunk(output, "IDAT", bytes, length)
            }
        }
        val compressor = Deflater(Deflater.BEST_SPEED)
        try {
            val compressed = DeflaterOutputStream(idat, compressor, 65_536)
            fun row(left: Int, right: Int): ByteArray = ByteArray(1 + size.width * 3).also { values ->
                for (column in 0 until size.width) {
                    val color = if (column < size.width / 2) left else right
                    setRgb(values, column, color)
                }
            }
            val top = row(Color.RED, Color.GREEN)
            val bottom = row(Color.BLUE, Color.YELLOW)
            val edge = top.copyOf()
            if (size == source12) {
                for (x in 980..1020) setRgb(edge, x, if (x % 2 == 0) Color.MAGENTA else Color.WHITE)
            }
            for (y in 0 until size.height) compressed.write(when {
                size == source12 && y in 740..800 -> edge
                y < size.height / 2 -> top
                else -> bottom
            })
            compressed.finish()
        } finally { compressor.end() }
        chunk(output, "IEND", byteArrayOf(), 0)
        output.flush()
    }

    private fun setRgb(row: ByteArray, column: Int, color: Int) {
        val at = 1 + column * 3
        row[at] = Color.red(color).toByte()
        row[at + 1] = Color.green(color).toByte()
        row[at + 2] = Color.blue(color).toByte()
    }

    private fun chunk(output: DataOutputStream, type: String, payload: ByteArray, length: Int) {
        val key = type.toByteArray(Charsets.US_ASCII)
        val crc = CRC32().apply {
            update(key)
            update(payload, 0, length)
        }
        output.writeInt(length)
        output.write(key)
        output.write(payload, 0, length)
        output.writeInt(crc.value.toInt())
    }
}
