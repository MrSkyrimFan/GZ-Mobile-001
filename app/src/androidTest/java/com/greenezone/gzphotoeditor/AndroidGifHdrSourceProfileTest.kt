package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.VideoGifScreen
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Measures full requested exports. The short locked timing fixtures run independently. */
@RunWith(AndroidJUnit4::class)
class AndroidGifHdrSourceProfileTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val context = instrument.targetContext
    private val resolver = context.contentResolver

    @Test fun pqSourceExercisesActualGifPreviewAndProvider() =
        profile("pq10", MediaFormat.COLOR_TRANSFER_ST2084)

    @Test fun hlgSourceExercisesActualGifPreviewAndProvider() =
        profile("hlg10", MediaFormat.COLOR_TRANSFER_HLG)

    private fun profile(fixture: String, transfer: Int) {
        val width = 96
        val height = 64
        val sourceFrames = 5
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "gz-gif-full-export-").toFile()
        val files = File(directory, "files").also { check(it.mkdir()) }
        val cache = File(directory, "cache").also { check(it.mkdir()) }
        val media = ArrayList<Uri>()
        val report = File(context.filesDir, "f03-full-output").also { check(it.isDirectory || it.mkdir()) }
        val captured = File(report, fixture + ".gif")
        fun mediaEntry(collection: Uri, name: String, mime: String, content: (java.io.OutputStream) -> Unit): Uri {
            val uri = requireNotNull(resolver.insert(collection, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-f03-" + System.nanoTime() + "-" + name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
            media.add(uri)
            requireNotNull(resolver.openOutputStream(uri, "wt")).use(content)
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null))
            return uri
        }
        val requestCode = AtomicInteger()
        val pickerAt = AtomicLong()
        try {
            val uri = mediaEntry(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, fixture + ".mp4", "video/mp4") { out ->
                instrument.context.assets.open("gif-hdr/" + fixture + ".mp4").use { it.copyTo(out) }
            }
            val sourceHash = requireNotNull(resolver.openInputStream(uri)).use(::hash)
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(context, uri, null)
                val format = (0 until extractor.trackCount).map(extractor::getTrackFormat).single {
                    it.getString(MediaFormat.KEY_MIME) == "video/hevc"
                }
                val keys = listOf(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.KEY_COLOR_RANGE)
                assertTrue("The Android input must identify the actual source transfer", keys.all(format::containsKey))
                assertEquals(MediaFormat.COLOR_STANDARD_BT2020, format.getInteger(MediaFormat.KEY_COLOR_STANDARD))
                assertEquals(transfer, format.getInteger(MediaFormat.KEY_COLOR_TRANSFER))
                assertEquals(MediaFormat.COLOR_RANGE_LIMITED, format.getInteger(MediaFormat.KEY_COLOR_RANGE))
                Log.i("GzGifHdrProbe", "case=$fixture input=$format sourceSha=" + hex(sourceHash))
            } finally {
                extractor.release()
            }
            inspectDecoders(uri, fixture, width, height)
            val sentinel = byteArrayOf(5, 11, 89)
            val destination = mediaEntry(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, fixture + ".gif", "image/gif") {
                it.write(sentinel)
            }
            val document = VideoGifSource.document(context, uri)
            val clip = requireNotNull(document.video)
            assertEquals(sourceFrames, clip.sourceTimesMs.size)
            assertEquals(width to height, GifMath.dimensions(document))
            assertEquals(0, clip.fps)
            assertEquals(100, clip.speedPercent)
            assertEquals(0L, clip.startMs)
            assertEquals(clip.durationMs, clip.endMs)
            assertEquals(EditDocument(), document.edits)
            val expectedDelays = listOf(200, 200, 200, 200, 200)
            assertEquals(listOf(0L, 200L, 400L, 600L, 800L), clip.sourceTimesMs)
            assertEquals(expectedDelays, GifVideoMath.frameDelaysMs(clip))

            val picker = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(request: Int, contract: ActivityResultContract<I, O>,
                        input: I, options: ActivityOptionsCompat?) {
                        check(contract is ActivityResultContracts.StartActivityForResult)
                        check((input as Intent).action == Intent.ACTION_CREATE_DOCUMENT && input.type == "image/gif")
                        check(pickerAt.compareAndSet(0L, SystemClock.elapsedRealtime()))
                        requestCode.set(request)
                    }
                }
            }
            rule.setContent {
                val host = LocalContext.current
                val storage = remember(host) {
                    object : ContextWrapper(host) {
                        override fun getFilesDir() = files
                        override fun getCacheDir() = cache
                    }
                }
                CompositionLocalProvider(LocalContext provides storage, LocalActivityResultRegistryOwner provides picker) {
                    MaterialTheme { VideoGifScreen(document, {}, {}, {}, {}) }
                }
            }
            rule.waitUntil(20_000) {
                val notice = rule.onAllNodesWithText("Preview unavailable", substring = true).fetchSemanticsNodes()
                    .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                    .joinToString(" | ") { it.text }
                if (notice.isNotEmpty()) {
                    Log.i("GzGifHdrProbe", "case=$fixture preview-notice=$notice")
                    error("Android could not decode the exact verified $fixture preview. $notice")
                }
                rule.onAllNodesWithContentDescription("GIF preview, frame 1").fetchSemanticsNodes().isNotEmpty()
            }
            VideoGifSource.open(context, clip).use { exactReader ->
                val preview = exactReader.frame(0, width)
                try {
                    val bands = listOf(12, 36, 60, 84).map { x ->
                        val color = preview.getPixel(x, height / 2)
                        listOf(Color.red(color), Color.green(color), Color.blue(color))
                    }
                    Log.i("GzGifHdrProbe", "case=$fixture fallbackConfig=" + preview.config +
                        " space=" + preview.colorSpace?.name + " rgb=" + bands)
                } finally { preview.recycle() }
            }
            rule.onNodeWithTag("workspace-options").performClick()
            val started = SystemClock.elapsedRealtime()
            rule.onNodeWithText("Export GIF…", substring = false).performTouchInput { click(center) }
            rule.waitUntil(1_200_000) {
                check(rule.onAllNodesWithText("GIF export failed", substring = true).fetchSemanticsNodes().isEmpty()) {
                    "The actual GIF export reported a failure while preparing " + fixture
                }
                requestCode.get() != 0
            }
            assertArrayEquals(sentinel, requireNotNull(resolver.openInputStream(destination)).use { it.readBytes() })
            val printAt = SystemClock.elapsedRealtime()
            rule.runOnIdle { picker.activityResultRegistry.dispatchResult(
                requestCode.get(), Activity.RESULT_OK, Intent().setData(destination)
            ) }
            val journal = PendingExportJournal(files)
            rule.waitUntil(180_000) {
                check(rule.onAllNodesWithText("GIF export failed", substring = true).fetchSemanticsNodes().isEmpty())
                journal.read(ExportWorkspace.GIF) == null &&
                    rule.onAllNodesWithText("GIF saved", substring = false).fetchSemanticsNodes().isNotEmpty()
            }
            val finished = SystemClock.elapsedRealtime()
            requireNotNull(resolver.openInputStream(destination)).use { input ->
                captured.outputStream().buffered(65_536).use { output -> input.copyTo(output, 65_536) }
            }
            val recorded = captured.inputStream().buffered().use {
                GifSourceMetadata.read(it, destination.toString())
            }
            assertEquals(width to height, recorded.width to recorded.height)
            assertEquals(sourceFrames, recorded.sourceTimesMs.size)
            assertEquals(expectedDelays.sumOf(Int::toLong), recorded.durationMs)
            var boundary = 0L
            expectedDelays.forEachIndexed { index, delay ->
                assertEquals("Encoded boundary at frame " + index, boundary, recorded.sourceTimesMs[index])
                boundary += delay
            }
            assertArrayEquals(sourceHash, requireNotNull(resolver.openInputStream(uri)).use(::hash))
            val outputHash = captured.inputStream().use(::hash)
            Log.i("GzGifLongExport", "case=" + fixture + " api=" + android.os.Build.VERSION.SDK_INT +
                " runtimeHeap=" + Runtime.getRuntime().maxMemory() + " dimensions=" + width + "x" + height +
                " frames=" + recorded.sourceTimesMs.size + " durationMs=" + recorded.durationMs +
                " preparationToPickerMs=" + (pickerAt.get() - started) + " providerToCompletionMs=" + (finished - printAt) +
                " outputBytes=" + captured.length() + " sha256=" + hex(outputHash) + " sourceSha256=" + hex(sourceHash))
        } finally {
            val activity = rule.activity
            instrument.runOnMainSync { activity.setContentView(FrameLayout(activity)) }
            media.forEach { resolver.delete(it, null, null) }
            directory.deleteRecursively()
        }
    }

    private fun inspectDecoders(uri: Uri, tag: String, width: Int, height: Int) {
        fun emit(result: String) = Log.i("GzGifHdrProbe", "case=$tag decoder=$result")
        fun bitmap(label: String, load: (MediaMetadataRetriever) -> Bitmap?) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                val result = load(retriever)
                try {
                    emit(label + "=" + (result?.let {
                        "size=" + it.width + "x" + it.height + " config=" + it.config + " color=" + it.colorSpace?.name
                    } ?: "null"))
                } finally {
                    result?.recycle()
                }
            } catch (problem: Exception) {
                emit(label + "=" + problem.javaClass.simpleName + " " + problem.message)
            } finally {
                retriever.release()
            }
        }
        bitmap("retriever-scaled") {
            it.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST, width, height)
        }
        bitmap("retriever-full") {
            it.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST)
        }
        bitmap("retriever-sync") {
            it.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        }

        fun withTrack(block: (MediaExtractor, MediaFormat) -> Unit) {
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(context, uri, null)
                val index = (0 until extractor.trackCount).single {
                    extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == "video/hevc"
                }
                extractor.selectTrack(index)
                block(extractor, extractor.getTrackFormat(index))
            } finally { extractor.release() }
        }

        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        val infos = list.codecInfos.filter { !it.isEncoder && it.supportedTypes.contains("video/hevc") }
        emit("hevc-count=" + infos.size)
        withTrack { _, format ->
            emit("native-selection=" + runCatching { list.findDecoderForFormat(format) }.getOrNull())
            for (info in infos) {
                val c = info.getCapabilitiesForType("video/hevc")
                emit("info=" + info.name + " profiles=" + c.profileLevels.joinToString(",") { it.profile.toString() } +
                    " colors=" + c.colorFormats.joinToString(",") + " size=" +
                    c.videoCapabilities?.isSizeSupported(width, height) +
                    " acceptsExact=" + runCatching { c.isFormatSupported(format) }.getOrNull())
            }
        }
        for (info in infos.filter { info ->
            info.getCapabilitiesForType("video/hevc").profileLevels.any {
                it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 ||
                    it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10 ||
                    it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus
            }
        }.take(2)) {
            val caps = info.getCapabilitiesForType("video/hevc")
            val p010 = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUVP010.takeIf { it in caps.colorFormats }
            for (color in listOfNotNull(p010, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)) {
                try {
                    withTrack { extractor, format ->
                        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, color)
                        val codec = MediaCodec.createByCodecName(info.name)
                        try {
                            codec.configure(format, null, null, 0)
                            codec.start()
                            val out = MediaCodec.BufferInfo()
                            var eos = false
                            val deadline = SystemClock.elapsedRealtime() + 3_000
                            while (SystemClock.elapsedRealtime() < deadline) {
                                if (!eos) {
                                    val i = codec.dequeueInputBuffer(10_000)
                                    if (i >= 0) {
                                        val data = checkNotNull(codec.getInputBuffer(i))
                                        data.clear()
                                        val count = extractor.readSampleData(data, 0)
                                        if (count < 0) {
                                            codec.queueInputBuffer(i, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                            eos = true
                                        } else {
                                            codec.queueInputBuffer(i, 0, count, extractor.sampleTime, 0)
                                            extractor.advance()
                                        }
                                    }
                                }
                                val index = codec.dequeueOutputBuffer(out, 10_000)
                                if (index < 0) continue
                                try {
                                    if (out.size > 0) {
                                        val image = codec.getOutputImage(index)
                                        try {
                                            emit("codec=" + info.name + " requested=" + color +
                                                " imageFormat=" + image?.format + " output=" + codec.outputFormat +
                                                " firstPts=" + out.presentationTimeUs + " bytes=" + out.size)
                                        } finally { image?.close() }
                                        return@withTrack
                                    }
                                    if ((out.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                                } finally { codec.releaseOutputBuffer(index, false) }
                            }
                            emit("codec=" + info.name + " requested=" + color + " no-frame")
                        } finally { codec.release() }
                    }
                } catch (problem: Exception) {
                    emit("codec=" + info.name + " requested=" + color + " failure=" +
                        problem.javaClass.simpleName + " " + problem.message)
                }
            }
        }
    }

    private fun hex(value: ByteArray): String = value.joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun hash(input: java.io.InputStream): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65_536)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            md.update(buffer, 0, count)
        }
        return md.digest()
    }
}
