package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Color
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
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

/** A committed synthetic VFR fixture independently probed for time and pixel custody. */
@RunWith(AndroidJUnit4::class)
class AndroidGifVariableRateProfileTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val context = instrument.targetContext
    private val resolver = context.contentResolver

    @Test fun variableSourceRatePreservesItsFiveDistinctHolds() =
        profile("vfr-5", 5, 96, 64, expected = listOf(50, 150, 100, 250, 50))

    @Test fun physicalReverseReversesVariableFrameHoldsAndPictures() =
        profile("vfr-5", 5, 96, 64, reverse = true, expected = listOf(50, 250, 100, 150, 50))

    private fun profile(fixture: String, sourceFrames: Int, width: Int, height: Int,
        reverse: Boolean = false, expected: List<Int>) {
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "gz-gif-full-export-").toFile()
        val files = File(directory, "files").also { check(it.mkdir()) }
        val cache = File(directory, "cache").also { check(it.mkdir()) }
        val media = ArrayList<Uri>()
        val case = if (reverse) fixture + "-reverse" else fixture
        val captured = File(directory, case + ".gif")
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
                instrument.context.assets.open("f03/" + fixture + ".mp4").use { it.copyTo(out) }
            }
            val sourceHash = requireNotNull(resolver.openInputStream(uri)).use(::hash)
            assertEquals("4619393a0e6bafa01f7c7bdee5a66e11572047dae0aa2d4ad551f95a5be85d5a", hex(sourceHash))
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
            assertEquals(listOf(0L, 50L, 200L, 300L, 550L), clip.sourceTimesMs)
            val expectedDelays = expected
            assertEquals(sourceFrames, expectedDelays.size)
            var activeDocument = document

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
                    MaterialTheme {
                        var current by remember { mutableStateOf(document) }
                        VideoGifScreen(current, { current = it; activeDocument = it }, {}, {}, {})
                    }
                }
            }
            rule.waitUntil(15_000) {
                rule.onAllNodesWithContentDescription("GIF preview, frame 1").fetchSemanticsNodes().isNotEmpty()
            }
            if (reverse) {
                rule.onNodeWithText("Reverse", substring = false).assertIsDisplayed().performTouchInput { click(center) }
                rule.waitUntil(10_000) { activeDocument.video?.reverse == true }
            }
            rule.onNodeWithTag("workspace-options").performTouchInput { click(center) }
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
            val forwardColors = listOf(Color.rgb(240, 16, 16), Color.rgb(16, 230, 16), Color.rgb(16, 16, 235),
                Color.rgb(236, 228, 12), Color.rgb(14, 224, 228))
            val colors = if (reverse) forwardColors.asReversed() else forwardColors
            VideoGifSource.open(context, recorded).use { decoded ->
                for ((index, expectedColor) in colors.withIndex()) {
                    val frame = decoded.frame(recorded.sourceTimesMs[index], width)
                    try {
                        val actual = frame.getPixel(width / 2, height / 2)
                        assertEquals(255, Color.alpha(actual))
                        assertTrue("Decoded color at frame " + index, listOf(
                            kotlin.math.abs(Color.red(actual) - Color.red(expectedColor)),
                            kotlin.math.abs(Color.green(actual) - Color.green(expectedColor)),
                            kotlin.math.abs(Color.blue(actual) - Color.blue(expectedColor))).all { it <= 12 })
                    } finally {
                        frame.recycle()
                    }
                }
            }
            assertArrayEquals(sourceHash, requireNotNull(resolver.openInputStream(uri)).use(::hash))
            val outputHash = captured.inputStream().use(::hash)
            Log.i("GzGifLongExport", "case=" + case + " api=" + android.os.Build.VERSION.SDK_INT +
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
