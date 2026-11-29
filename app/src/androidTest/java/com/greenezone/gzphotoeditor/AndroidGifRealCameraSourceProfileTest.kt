package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Debug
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Original-size edited GIF from real ISS camera footage attributed in the CI receipt. */
@RunWith(AndroidJUnit4::class)
class AndroidGifRealCameraSourceProfileTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrument.targetContext
    private val resolver get() = context.contentResolver

    @Test fun originalSizeLateTrimRetainsEarthCameraPixelsAndTiming() =
        profile("earth-1080", 48_000L, 1920, 1080, 1152, 37_000L, 39_500L, 60)

    private fun profile(case: String, sourceDuration: Long, width: Int, height: Int, sourceFrames: Int,
        start: Long, end: Long, frames: Int) {
        val duration = end - start
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "gz-gif-full-profile-").toFile()
        val source = media(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "$case-independent.mp4", "video/mp4",
            "Movies/gz-f03-proof") { output ->
            instrument.context.assets.open("f03/$case.mp4").use { it.copyTo(output) }
        }
        val sourceHash = hash(requireNotNull(resolver.openInputStream(source)))
        val destination = media(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "$case-result.gif", "image/gif",
            "Pictures/gz-f03-proof") { it.write(byteArrayOf(19, 7, 31)) }
        val destinationBefore = hash(requireNotNull(resolver.openInputStream(destination)))
        val pickedSourceAt = AtomicLong()
        val pickedOutputAt = AtomicLong()
        val heldOutputRequest = AtomicInteger()
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
                    val now = SystemClock.elapsedRealtime()
                    when (contract) {
                        is ActivityResultContracts.PickVisualMedia -> {
                            check(pickedSourceAt.compareAndSet(0L, now))
                            dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(source))
                        }
                        is ActivityResultContracts.StartActivityForResult -> {
                            val intent = input as Intent
                            check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/gif")
                            check(pickedOutputAt.compareAndSet(0L, now))
                            heldOutputRequest.set(requestCode)
                        }
                        else -> error("Unexpected GIF workspace picker: " + contract.javaClass.name)
                    }
                }
            }
        }
        val document = mutableStateOf(GifDocument())
        val measuring = AtomicBoolean(false)
        val javaPeak = AtomicLong()
        val nativePeak = AtomicLong()
        val pssPeak = AtomicLong()
        var sampler: Thread? = null
        var requestedAt = 0L
        try {
            rule.setContent {
                val host = LocalContext.current
                val storage = androidx.compose.runtime.remember(host) {
                    object : ContextWrapper(host) {
                        override fun getFilesDir() = File(root, "files").also { it.mkdirs() }
                        override fun getCacheDir() = File(root, "cache").also { it.mkdirs() }
                    }
                }
                CompositionLocalProvider(LocalContext provides storage, LocalActivityResultRegistryOwner provides picker) {
                    androidx.compose.material3.MaterialTheme {
                        VideoGifScreen(document.value, { document.value = it }, {}, {}, {})
                    }
                }
            }
            rule.onNodeWithTag("workspace-options").performClick()
            rule.onNodeWithText("Open video…", substring = false).performClick()
            rule.waitUntil(30_000) { document.value.video?.uri == source.toString() }
            val publishedAt = SystemClock.elapsedRealtime()
            val opened = requireNotNull(rule.runOnIdle { document.value.video })
            assertEquals(sourceDuration, opened.durationMs)
            assertEquals(sourceFrames, opened.sourceTimesMs.size)
            rule.waitUntil(30_000) {
                rule.onAllNodesWithContentDescription("GIF preview, frame 1").fetchSemanticsNodes().isNotEmpty()
            }
            val stillAt = SystemClock.elapsedRealtime()
            val trimStartedAt = SystemClock.elapsedRealtime()
            setTrimThumb(sourceDuration, end, sourceDuration)
            rule.waitUntil(30_000) { document.value.video?.endMs == end }
            setTrimThumb(0, start, end)
            rule.waitUntil(30_000) { document.value.video?.startMs == start }
            val editedAt = SystemClock.elapsedRealtime()
            val recipe = rule.runOnIdle { document.value }
            val clip = requireNotNull(recipe.video)
            assertEquals(sourceDuration, clip.durationMs)
            assertEquals(start, clip.startMs)
            assertEquals(end, clip.endMs)
            assertEquals(0, clip.fps)
            assertEquals(100, clip.speedPercent)
            assertFalse(clip.reverse)
            assertFalse(clip.pingPong)
            assertNull(clip.segments)
            assertEquals(EditDocument(), recipe.edits)
            assertEquals(GifSize.SOURCE, recipe.size)
            assertEquals(GifAspect.SOURCE, recipe.aspect)
            assertEquals(GifEncodingPalette.DEFAULT, recipe.encodingPalette)
            assertEquals(width to height, GifMath.dimensions(recipe))
            assertEquals(sourceFrames, clip.sourceTimesMs.size)
            val delays = GifVideoMath.frameDelaysMs(clip)
            assertEquals(frames, delays.size)
            assertEquals(duration, delays.sumOf(Int::toLong))

            measuring.set(true)
            sampler = thread(name = "gif-profile-memory", isDaemon = true) {
                val runtime = Runtime.getRuntime()
                while (measuring.get()) {
                    javaPeak.updateAndGet { maxOf(it, runtime.totalMemory() - runtime.freeMemory()) }
                    nativePeak.updateAndGet { maxOf(it, Debug.getNativeHeapAllocatedSize()) }
                    pssPeak.updateAndGet { maxOf(it, Debug.getPss()) }
                    Thread.sleep(500)
                }
            }
            rule.onNodeWithTag("workspace-options").performClick()
            requestedAt = SystemClock.elapsedRealtime()
            rule.onNodeWithText("Export GIF…", substring = false).performClick()
            rule.waitUntil(360_000L) {
                assertNoExportFailure()
                heldOutputRequest.get() != 0
            }
            val journal = PendingExportJournal(File(root, "files"))
            val request = requireNotNull(journal.read(ExportWorkspace.GIF))
            assertEquals(PendingExportPhase.PICKING, request.phase)
            assertNull(request.destination)
            assertArrayEquals(destinationBefore, hash(requireNotNull(resolver.openInputStream(destination))))
            val stage = File(File(root, "cache/gz-gif-export"), request.stageKey + ".gif")
            assertTrue("The exact provider file must follow a nonempty private stage", stage.isFile && stage.length() > 0)
            val stageBytes = stage.length()
            val stageHash = hash(stage.inputStream())
            val staged = stage.inputStream().use { GifSourceMetadata.read(it, source.toString()) }
            assertEquals(width to height, staged.width to staged.height)
            assertEquals(frames, staged.sourceTimesMs.size)
            assertEquals(delays, GifVideoMath.frameDelaysMs(staged))
            assertEquals(duration, staged.durationMs)
            assertEquals(recipe.loopCount, staged.loopCount)

            val copyStarted = SystemClock.elapsedRealtime()
            rule.runOnIdle {
                picker.activityResultRegistry.dispatchResult(heldOutputRequest.get(),
                    Activity.RESULT_OK, Intent().setData(destination))
            }
            rule.waitUntil(90_000) {
                assertNoExportFailure()
                rule.onAllNodesWithText("GIF saved", substring = false).fetchSemanticsNodes().isNotEmpty()
            }
            val savedAt = SystemClock.elapsedRealtime()
            assertNull(journal.read(ExportWorkspace.GIF))
            val providerHash = hash(requireNotNull(resolver.openInputStream(destination)))
            assertArrayEquals(stageHash, providerHash)
            assertArrayEquals(sourceHash, hash(requireNotNull(resolver.openInputStream(source))))
            val retainedOutput = File(context.filesDir, "gif-real-camera-output.gif")
            requireNotNull(resolver.openInputStream(destination)).use { provider ->
                retainedOutput.outputStream().use { exactCopy -> provider.copyTo(exactCopy, 65_536) }
            }
            assertEquals(stageBytes, retainedOutput.length())
            assertArrayEquals(providerHash, hash(retainedOutput.inputStream()))
            Log.i("GzGifFullProfile", "case=$case api=" + Build.VERSION.SDK_INT + " model=" + Build.MODEL +
                " sourceSha256=" + hex(sourceHash) + " stageSha256=" + hex(stageHash) +
                " providerSha256=" + hex(providerHash) + " stageBytes=$stageBytes durationMs=$duration " +
                "trimStartMs=$start trimEndMs=$end sourceDurationMs=$sourceDuration " +
                "trimCommitMs=" + (editedAt - trimStartedAt) + " " +
                "canvas=${width}x$height frames=$frames loop=" + recipe.loopCount +
                " pickerToPublishedMs=" + (publishedAt - pickedSourceAt.get()) +
                " pickerToFirstStillMs=" + (stillAt - pickedSourceAt.get()) +
                " preparingToPickerMs=" + (pickedOutputAt.get() - requestedAt) +
                " destinationCopyToVisibleMs=" + (savedAt - copyStarted) +
                " sampledJavaBytes=" + javaPeak.get() + " sampledNativeBytes=" + nativePeak.get() +
                " sampledPssKiB=" + pssPeak.get() + " runtimeMaxHeapBytes=" + Runtime.getRuntime().maxMemory())
        } finally {
            measuring.set(false)
            sampler?.join(1_500)
            if (requestedAt != 0L && pickedOutputAt.get() == 0L) {
                Log.i("GzGifFullProfile", "case=$case terminalBeforePicker=true elapsedMs=" +
                    (SystemClock.elapsedRealtime() - requestedAt) + " sampledNativeBytes=" + nativePeak.get())
            }
            val activity = rule.activity
            instrument.runOnMainSync { activity.setContentView(FrameLayout(activity)) }
            resolver.delete(source, null, null)
            root.deleteRecursively()
        }
    }

    private fun setTrimThumb(from: Long, to: Long, minimumRangeEnd: Long) {
        val thumb = SemanticsMatcher("timeline trim thumb at " + from) { node ->
            val range = node.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)
            val action = node.config.getOrNull(SemanticsActions.SetProgress)
            range != null && action != null && range.current == from.toFloat() &&
                range.range.endInclusive >= minimumRangeEnd.toFloat()
        }
        val node = rule.onNode(thumb, useUnmergedTree = true)
        node.performSemanticsAction(SemanticsActions.SetProgress) { change ->
            assertTrue("The actual timeline must accept the trim endpoint", change(to.toFloat()))
        }
    }

    private fun assertNoExportFailure() {
        val failure = rule.onAllNodesWithText("GIF export failed", substring = true).fetchSemanticsNodes()
        val startFailure = rule.onAllNodesWithText("GIF export could not start", substring = true).fetchSemanticsNodes()
        assertTrue("The owner export surfaced a preparation or delivery failure", failure.isEmpty() && startFailure.isEmpty())
    }

    private fun media(collection: Uri, name: String, mime: String, directory: String,
        write: (java.io.OutputStream) -> Unit): Uri {
        val uri = requireNotNull(resolver.insert(collection, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, directory)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use(write)
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null))
            return uri
        } catch (failure: Throwable) {
            resolver.delete(uri, null, null)
            throw failure
        }
    }

    private fun hash(input: java.io.InputStream): ByteArray = input.use {
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = ByteArray(65_536)
        while (true) {
            val length = it.read(bytes)
            if (length < 0) break
            digest.update(bytes, 0, length)
        }
        digest.digest()
    }

    private fun hex(data: ByteArray) = data.joinToString("") { "%02x".format(it.toInt() and 255) }
}
