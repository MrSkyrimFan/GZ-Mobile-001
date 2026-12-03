package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Movie
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.GifMakerScreen
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

private const val GIF_LONG_FIXTURE = "gz-g08-portrait-125s.mp4"
private const val GIF_LONG_FIXTURE_HASH = "gifLongSourceSha256"

/** Diagnostic workload bound only. This does not replace the existing 6 s / 15 s acceptance gates. */
@RunWith(AndroidJUnit4::class)
class AndroidGifPreparationProfileTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrument.targetContext
    private val resolver get() = context.contentResolver
    private val media = mutableListOf<Uri>()
    @Volatile private var current = GifDocument()

    @Test fun originalSizeNeutralPortraitTrimMeasuresPreparationBeforeDestinationPicker() =
        profileOriginalSize(longSource = false)

    @Test fun verifiedTwoMinutePortraitSourceMeasuresLateTrimAndKeepsOriginal() =
        profileOriginalSize(longSource = true)

    private fun profileOriginalSize(longSource: Boolean) {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "gz-gif-default-profile-").toFile()
        try {
            verifyPortraitExport(folder, longSource)
        } finally {
            rule.runOnIdle { rule.activity.setContentView(android.widget.FrameLayout(rule.activity)) }
            media.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    private fun verifyPortraitExport(folder: File, longSource: Boolean) {
        val fixtureHash = if (longSource) InstrumentationRegistry.getArguments().getString(GIF_LONG_FIXTURE_HASH)
            else null
        val fixedSource = fixtureHash?.let {
            require(Regex("[0-9a-f]{64}").matches(it)) { "Expected a lowercase SHA-256 for the staged GIF fixture." }
            File(context.cacheDir, GIF_LONG_FIXTURE).also { fixture ->
                check(fixture.isFile && fixture.length() > 0) { "The staged GIF source is missing or empty." }
            }
        }
        val source = publish(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            "gz-default-profile.mp4", "video/mp4") { output ->
            if (longSource) {
                val input = fixedSource ?: buildRepeatedPortraitSource(folder, instrument.context.assets)
                input.inputStream().use { it.copyTo(output) }
            } else instrument.context.assets.open("gif_portrait_motion_fixture.mp4").use { it.copyTo(output) }
        }
        val sentinel = byteArrayOf(91, 17, -22, 11)
        val destination = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            "gz-default-profile.gif", "image/gif") { it.write(sentinel) }
        val destinationHash = hash(destination)
        val holdRealStage = longSource ||
            InstrumentationRegistry.getArguments().getString("gifStageBenchmark") == "true"
        val heldPicker = AtomicInteger(0)
        val originalHash = hash(source)
        if (fixtureHash != null) {
            assertEquals("The diagnostic source must match the staged fixture exactly", fixtureHash, hex(originalHash))
        }
        val scanStartedAt = SystemClock.elapsedRealtime()
        val opened = VideoGifSource.document(context, source)
        val scanMs = SystemClock.elapsedRealtime() - scanStartedAt
        val original = requireNotNull(opened.video)
        val measureVerifiedSource = longSource ||
            InstrumentationRegistry.getArguments().getString("gifVerifySourceTiming") == "true"
        val mountedSource = if (measureVerifiedSource) {
            val size = requireNotNull(resolver.openFileDescriptor(source, "r")).use { it.statSize }
            assertTrue("The test source has a known positive byte count", size > 0L)
            opened.copy(video = original.copy(fingerprint = GifVideoFingerprint(hex(originalHash), size)))
        } else opened
        assertEquals(1080 to 1920, original.width to original.height)
        assertEquals(if (longSource) 3750 else 150, original.sourceTimesMs.size)
        if (longSource) {
            assertTrue("Expected the 125-second portrait input: " + original.durationMs,
                original.durationMs in 124_950L..125_050L)
            val bytes = requireNotNull(mountedSource.video?.fingerprint).bytes
            Log.i("GzGifLongSourceProfile", "sourceSha256=" + hex(originalHash) + " sourceBytes=" + bytes +
                " sourceDurationMs=" + original.durationMs + " sourceFrames=" + original.sourceTimesMs.size +
                " sourceInspectionMs=" + scanMs)
        }
        val pickerAt = AtomicLong(0)
        val providerWriteStartedAt = AtomicLong(0)
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
                    check(contract is ActivityResultContracts.StartActivityForResult)
                    val intent = input as Intent
                    check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/gif")
                    check(pickerAt.compareAndSet(0, SystemClock.elapsedRealtimeNanos()))
                    if (holdRealStage) heldPicker.set(requestCode)
                    else dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(destination))
                }
            }
        }
        run {
            val initial = if (longSource) {
                val verified = requireNotNull(mountedSource.video)
                mountedSource.copy(video = verified.copy(startMs = 91_200, endMs = 93_866))
            } else mountedSource
            mount(folder, initial, picker)
            if (!longSource) {
                rule.onNodeWithContentDescription("Trim start and end").performScrollTo().performTouchInput {
                    swipe(Offset(width * .96f, center.y), Offset(width * .50f, center.y), 450)
                }
            }
            val recipe = rule.runOnIdle { current }
            val clip = requireNotNull(recipe.video)
            if (longSource) {
                assertEquals(91_200L, clip.startMs)
                assertEquals(93_866L, clip.endMs)
                assertEquals(mountedSource.video?.fingerprint, clip.fingerprint)
            } else {
                assertEquals(0L, clip.startMs)
                assertTrue("The actual end-thumb trim must be approximately 2.5 s: " + clip.endMs,
                    clip.endMs in 2_000L..3_000L)
            }
            assertEquals(GifSize.SOURCE, recipe.size)
            assertEquals(GifAspect.SOURCE, recipe.aspect)
            assertEquals(EditDocument(), recipe.edits)
            assertEquals(0, clip.fps)
            assertEquals(100, clip.speedPercent)
            assertFalse(clip.reverse)
            assertEquals(1080 to 1920, GifMath.dimensions(recipe))
            val expectedTimes = GifVideoMath.frameTimesMs(clip)
            val expectedDelays = GifVideoMath.frameDelaysMs(clip)
            if (longSource) {
                assertTrue("Late trim should retain 80 source-cadence frames", expectedTimes.size in 79..81)
                assertTrue(expectedTimes.first() in 91_200L..91_234L && expectedTimes.last() > 93_800L)
            }
            // Support the unchanged application's visible action for baseline measurement,
            // and the B1 authoritative Options route without touching encoder settings.
            val options = rule.onAllNodesWithText("Options").fetchSemanticsNodes().isNotEmpty()
            if (options) rule.onNodeWithText("Options").performClick()
            val began = SystemClock.elapsedRealtimeNanos()
            if (options) rule.onNodeWithText("Export GIF…").performClick()
            else rule.onNodeWithText("Save GIF").performClick()
            try {
                rule.waitUntil(360_000) {
                    failOnExportError("the GIF destination picker")
                    pickerAt.get() > 0
                }
            } finally {
                Log.i("GzGifDefaultProfile", "device=" + Build.MODEL + " api=" + Build.VERSION.SDK_INT +
                    " runtimeMaxHeapBytes=" + Runtime.getRuntime().maxMemory() +
                    " source=1080x1920 sourceFrames=" + original.sourceTimesMs.size +
                    " trimStartMs=" + clip.startMs + " trimEndMs=" + clip.endMs +
                    " canvas=1080x1920 fps=source speed=100 reverse=false neutral=true scheduledFrames=" + expectedTimes.size +
                    " preparationToPickerMs=" + if (pickerAt.get() > 0) (pickerAt.get() - began) / 1_000_000 else -1)
                if (fixtureHash != null) {
                    Log.i("GzGifLongSourceProfile",
                        "actionBootNanos=$began pickerCallbackBootNanos=" + pickerAt.get())
                }
            }
            val stagedDigest = if (holdRealStage) {
                rule.waitUntil(15_000) { heldPicker.get() != 0 }
                val journal = PendingExportJournal(File(folder, "files"))
                val request = requireNotNull(journal.read(ExportWorkspace.GIF))
                assertEquals(PendingExportPhase.PICKING, request.phase)
                assertNull(request.destination)
                assertArrayEquals(destinationHash, hash(destination))
                val stage = File(File(folder, "cache/gz-gif-export"), request.stageKey + ".gif")
                assertTrue(stage.isFile && stage.length() > 0)
                val stagedMetadata = stage.inputStream().use { GifSourceMetadata.read(it, source.toString()) }
                assertEquals(1080 to 1920, stagedMetadata.width to stagedMetadata.height)
                assertEquals(expectedTimes.size, stagedMetadata.sourceTimesMs.size)
                assertEquals(expectedDelays, GifVideoMath.frameDelaysMs(stagedMetadata))
                assertEquals(recipe.loopCount, stagedMetadata.loopCount)
                val digest = stage.inputStream().use(::digest)
                Log.i("GzGifDefaultProfile", "stageBytes=" + stage.length() + " stageSha256=" + hex(digest) +
                    " pid=" + android.os.Process.myPid() + " delayedPicker=true")
                rule.runOnIdle {
                    providerWriteStartedAt.set(SystemClock.elapsedRealtimeNanos())
                    picker.activityResultRegistry.dispatchResult(heldPicker.get(),
                        Activity.RESULT_OK, Intent().setData(destination))
                }
                digest
            } else null
            rule.waitUntil(30_000) {
                failOnExportError("GIF saved")
                rule.onAllNodesWithText("GIF saved", substring = false).fetchSemanticsNodes().isNotEmpty()
            }
            val savedObservedAt = SystemClock.elapsedRealtimeNanos()
            val completedMs = (savedObservedAt - began) / 1_000_000
            if (stagedDigest != null) {
                val provider = hash(destination)
                assertArrayEquals(stagedDigest, provider)
                Log.i("GzGifDefaultProfile", "providerSha256=" + hex(provider) +
                    " providerWriteAndObservedSaveMs=" +
                    (savedObservedAt - providerWriteStartedAt.get()) / 1_000_000)
            }
            val metadata = requireNotNull(resolver.openInputStream(destination)).use {
                GifSourceMetadata.read(it, destination.toString())
            }
            assertEquals(1080 to 1920, metadata.width to metadata.height)
            assertEquals(expectedTimes.size, metadata.sourceTimesMs.size)
            assertEquals(expectedDelays, GifVideoMath.frameDelaysMs(metadata))
            assertEquals(expectedDelays.sum().toLong(), metadata.durationMs)
            assertEquals(recipe.loopCount, metadata.loopCount)
            val decoded = requireNotNull(resolver.openInputStream(destination)).use { Movie.decodeStream(it) }
            assertNotNull("Independent Android GIF decoder must open the completed output", decoded)
            val movie = requireNotNull(decoded)
            val raster = Bitmap.createBitmap(metadata.width, metadata.height, Bitmap.Config.ARGB_8888)
            try {
                VideoGifSource.open(context, clip).use { reader ->
                    for (index in listOf(0, expectedTimes.size / 2, expectedTimes.lastIndex).distinct()) {
                        raster.eraseColor(Color.TRANSPARENT)
                        movie.setTime(metadata.sourceTimesMs[index].toInt())
                        movie.draw(Canvas(raster), 0f, 0f)
                        val reference = reader.frame(expectedTimes[index], 1920)
                        try {
                            var error = 0L
                            var samples = 0
                            for (row in 0 until 24) for (column in 0 until 16) {
                                val x = (2 * column + 1) * raster.width / 32
                                val y = (2 * row + 1) * raster.height / 48
                                val a = raster.getPixel(x, y)
                                val b = reference.getPixel(x, y)
                                for (shift in 0..16 step 8) {
                                    error += kotlin.math.abs((a ushr shift and 255) - (b ushr shift and 255))
                                    samples++
                                }
                            }
                            val averageError = error.toDouble() / samples
                            Log.i("GzGifDefaultProfile", "decodedFrame=" + index + " meanChannelError=" + averageError)
                            assertTrue("Default output diverged from independently sought source at frame " + index +
                                ": mean channel error=" + averageError, averageError <= 24.0)
                        } finally { reference.recycle() }
                    }
                }
            } finally { raster.recycle() }
            assertArrayEquals(originalHash, hash(source))
            Log.i("GzGifDefaultProfile", "completionMs=" + completedMs +
                " runtimeMaxHeapBytes=" + Runtime.getRuntime().maxMemory() +
                " encodedDurationMs=" + metadata.durationMs + " verifiedFrames=" + metadata.sourceTimesMs.size)
        }
    }

    @Test fun cancellationDuringOriginalSizePreparationStopsBeforeThePickerAndKeepsEdits() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "gz-gif-cancel-profile-").toFile()
        val source = publish(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            "gz-cancel-profile.mp4", "video/mp4") { output ->
            instrument.context.assets.open("gif_portrait_motion_fixture.mp4").use { it.copyTo(output) }
        }
        val sourceHash = hash(source)
        val opened = VideoGifSource.document(context, source)
        val recipe = opened.copy(video = requireNotNull(opened.video).copy(endMs = 2665L))
        val pickerCount = AtomicLong(0)
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
                    pickerCount.incrementAndGet()
                    dispatchResult(requestCode, Activity.RESULT_CANCELED, null)
                }
            }
        }
        try {
            mount(folder, recipe, picker)
            val header = rule.onNodeWithTag("workspace-header")
            val toolsBar = rule.onNodeWithTag("workspace-tools-bar")
            val headerBounds = header.fetchSemanticsNode().boundsInRoot
            val toolsBounds = toolsBar.fetchSemanticsNode().boundsInRoot
            rule.onNodeWithTag("workspace-tools").assertIsEnabled()
            rule.onNodeWithText("Options").performClick()
            rule.onNodeWithText("Export GIF…").performClick()
            rule.waitUntil(15_000) {
                failOnExportError("GIF frame-writing progress")
                rule.onAllNodesWithText("Writing frame ", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            header.assertIsDisplayed()
            toolsBar.assertIsDisplayed()
            assertEquals(headerBounds, header.fetchSemanticsNode().boundsInRoot)
            assertEquals(toolsBounds, toolsBar.fetchSemanticsNode().boundsInRoot)
            rule.onNodeWithTag("workspace-tools").assertIsNotEnabled()
            val requested = SystemClock.elapsedRealtimeNanos()
            rule.onNodeWithText("Cancel export").performClick()
            rule.waitUntil(5_000) {
                failOnExportError("GIF export cancellation")
                rule.onAllNodesWithText("GIF export cancelled", substring = false).fetchSemanticsNodes().isNotEmpty()
            }
            val observedStopMs = (SystemClock.elapsedRealtimeNanos() - requested) / 1_000_000
            Log.i("GzGifCancellationProfile", "api=" + Build.VERSION.SDK_INT +
                " runtimeMaxHeapBytes=" + Runtime.getRuntime().maxMemory() +
                " canvas=1080x1920 trimEndMs=2665 observedStopMs=" + observedStopMs)
            assertTrue("Local preparation cancellation exceeded 1000 ms: " + observedStopMs, observedStopMs <= 1000)
            assertEquals(0L, pickerCount.get())
            rule.runOnIdle { assertEquals(recipe, current) }
            assertNull(PendingExportJournal(File(folder, "files")).read(ExportWorkspace.GIF))
            rule.onNodeWithText("Options").assertIsEnabled()
            rule.onNodeWithTag("workspace-tools").assertIsEnabled()
            assertArrayEquals(sourceHash, hash(source))
        } finally {
            rule.runOnIdle { rule.activity.setContentView(android.widget.FrameLayout(rule.activity)) }
            media.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    private fun failOnExportError(waitingFor: String) {
        val errors = rule.onAllNodesWithText("GIF export failed.", substring = true)
            .fetchSemanticsNodes()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
            .map { it.text }
            .distinct()
        if (errors.isNotEmpty()) {
            throw AssertionError("While waiting for " + waitingFor + ": " + errors.joinToString(" | "))
        }
    }

    private fun mount(folder: File, opened: GifDocument, picker: ActivityResultRegistryOwner) {
        rule.setContent {
            val base = LocalContext.current
            val isolated = remember(base) {
                object : ContextWrapper(base) {
                    override fun getFilesDir() = File(folder, "files").also { it.mkdirs() }
                    override fun getCacheDir() = File(folder, "cache").also { it.mkdirs() }
                }
            }
            CompositionLocalProvider(LocalContext provides isolated, LocalActivityResultRegistryOwner provides picker) {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    var document by remember { mutableStateOf(opened) }
                    current = document
                    GifMakerScreen(document, { document = it; current = it }, {}, {})
                }
            }
        }
        rule.waitUntil(15_000) {
            rule.onAllNodesWithContentDescription("GIF preview, frame 1").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun hash(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use(::digest)

    private fun hex(value: ByteArray): String = value.joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun digest(input: java.io.InputStream): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65_536)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
        return digest.digest()
    }

    private fun publish(collection: Uri, name: String, mime: String, write: (OutputStream) -> Unit): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, UUID.randomUUID().toString() + "-" + name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = requireNotNull(resolver.insert(collection, values))
        media.add(uri)
        requireNotNull(resolver.openOutputStream(uri)).use(write)
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return uri
    }
}

/** Generates the remux once for an API 35 diagnostic that shares exact input bytes between arms. */
@RunWith(AndroidJUnit4::class)
class AndroidGifLongSourceFixtureGenerator {
    @Test fun stageTwoMinutePortraitSource() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("gifGenerateLongFixture") == "true")
        val instrument = InstrumentationRegistry.getInstrumentation()
        val cache = instrument.targetContext.cacheDir
        val folder = Files.createTempDirectory(cache.toPath(), "gz-gif-long-source-generator-").toFile()
        try {
            val generated = buildRepeatedPortraitSource(folder, instrument.context.assets)
            check(generated.length() > 0) { "The remuxed GIF source is empty." }
            Files.move(generated.toPath(), File(cache, GIF_LONG_FIXTURE).toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            folder.deleteRecursively()
        }
    }
}

private fun buildRepeatedPortraitSource(folder: File, assets: AssetManager): File {
    val original = File(folder, "portrait-segment.mp4")
    assets.open("gif_portrait_motion_fixture.mp4").use { input ->
        original.outputStream().use { input.copyTo(it) }
    }
    val output = File(folder, "portrait-125s.mp4")
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(original.absolutePath)
        val track = (0 until extractor.trackCount).first {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == "video/avc"
        }
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val destinationTrack = muxer.addTrack(format)
            muxer.start()
            val sample = ByteBuffer.allocate(256 * 1024)
            val info = MediaCodec.BufferInfo()
            repeat(25) { segment ->
                extractor.seekTo(0L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                var count = 0
                while (extractor.sampleTime >= 0L) {
                    sample.clear()
                    val size = extractor.readSampleData(sample, 0)
                    check(size in 1..sample.capacity())
                    val sourceTimeUs = extractor.sampleTime
                    check(sourceTimeUs in 0L until 5_000_000L)
                    val isSync = (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                    check(count != 0 || isSync)
                    val codecFlags = if (isSync) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    info.set(0, size, sourceTimeUs + segment * 5_000_000L, codecFlags)
                    muxer.writeSampleData(destinationTrack, sample, info)
                    count++
                    if (!extractor.advance()) break
                }
                check(count == 150)
            }
            muxer.stop()
        } finally {
            muxer.release()
        }
    } finally {
        extractor.release()
    }
    return output
}
