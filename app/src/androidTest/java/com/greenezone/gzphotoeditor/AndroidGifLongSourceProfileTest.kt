package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.Intent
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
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
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Report results for rights-cleared CI media. The handset, long-export and short-fixture gates remain separate. */
@RunWith(AndroidJUnit4::class)
class AndroidGifLongSourceProfileTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val context = instrument.targetContext
    private val resolver = context.contentResolver

    @Test fun portrait120SecondsOpensPlaysAndSeeksThroughTheEditor() =
        profile("portrait-120", 120_000L, 720, 1280, 2880)

    @Test fun wide300SecondsOpensPlaysAndSeeksThroughTheEditor() =
        profile("wide-300", 300_000L, 1280, 720, 9000)

    private fun profile(case: String, duration: Long, width: Int, height: Int, frames: Int) {
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "gz-gif-long-profile-").toFile()
        var source: Uri? = null
        try {
            val uri = requireNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-f03-" + case + "-" + System.nanoTime() + ".mp4")
                    put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                })).also { source = it }
            val assetHash = instrument.context.assets.open("f03/" + case + ".mp4").use { input ->
                val digest = MessageDigest.getInstance("SHA-256")
                requireNotNull(resolver.openOutputStream(uri, "wt")).use { output ->
                    val buffer = ByteArray(65536)
                    while (true) {
                        val size = input.read(buffer)
                        if (size < 0) break
                        output.write(buffer, 0, size)
                        digest.update(buffer, 0, size)
                    }
                }
                digest.digest()
            }
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null))
            val pickedAt = AtomicLong()
            val picker = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                        input: I, options: ActivityOptionsCompat?) {
                        check(contract is ActivityResultContracts.PickVisualMedia)
                        check(pickedAt.compareAndSet(0L, SystemClock.elapsedRealtime()))
                        dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(uri))
                    }
                }
            }
            val document = mutableStateOf(GifDocument())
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
            rule.waitUntil(15_000) { document.value.video?.uri == uri.toString() }
            val publishedAt = SystemClock.elapsedRealtime()
            val opened = rule.runOnIdle { document.value }
            val clip = requireNotNull(opened.video)
            assertTrue(clip.durationMs in (duration - 100L)..(duration + 100L))
            assertEquals(width to height, clip.width to clip.height)
            assertEquals(frames, clip.sourceTimesMs.size)
            assertEquals(EditDocument(), opened.edits)
            assertEquals(0L, clip.startMs)
            assertEquals(clip.durationMs, clip.endMs)
            assertEquals(100, clip.speedPercent)
            assertFalse(clip.reverse)
            waitForStill(1)
            val stillAt = SystemClock.elapsedRealtime()
            val playedAt = SystemClock.elapsedRealtime()
            rule.onNodeWithText("Play", substring = false).assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            var playbackRoute = ""
            fun waitForPlaybackFrame(frame: Int) {
                try {
                    rule.waitUntil(15_000) {
                        val playback = shownPlaybackFrame()
                        if (playback.second >= frame) {
                            playbackRoute = playback.first
                            true
                        } else false
                    }
                } catch (failure: Throwable) {
                    Log.i("GzGifLongSource", "case=" + case + " waitingForFrame=" + frame +
                        " visible=" + shownPlaybackFrame() + " events=" +
                        GifPreviewDiagnostics.snapshot().takeLast(16).joinToString { event ->
                            event.stage.name + "/" + event.kind.name + "/" + event.route + "/" + event.frameIndex
                        })
                    throw failure
                }
            }
            waitForPlaybackFrame(5)
            val motionAt = SystemClock.elapsedRealtime()
            waitForPlaybackFrame(30)
            val cadenceAt = SystemClock.elapsedRealtime()
            rule.onNodeWithText("Pause", substring = false).performClick()
            val last = GifVideoMath.frameCount(clip) - 1
            val target = last * 7 / 8
            val seekAt = SystemClock.elapsedRealtime()
            rule.onNodeWithContentDescription("Scrub GIF frames").performSemanticsAction(SemanticsActions.SetProgress) {
                assertTrue(it(target.toFloat()))
            }
            waitForStill(target + 1)
            val seekMs = SystemClock.elapsedRealtime() - seekAt
            val editAt = SystemClock.elapsedRealtime()
            rule.onNodeWithText("Reverse", substring = false).performClick()
            rule.waitUntil(15_000) { document.value.video?.reverse == true }
            waitForStill(1)
            val editMs = SystemClock.elapsedRealtime() - editAt
            val reversed = rule.runOnIdle { requireNotNull(document.value.video) }
            assertEquals(clip, reversed.copy(reverse = false))
            assertEquals(GifVideoMath.frameTimesMs(clip).last(), GifVideoMath.frameTimesMs(reversed).first())
            assertArrayEquals(assetHash, requireNotNull(resolver.openInputStream(uri)).use(::hash))
            Log.i("GzGifLongSource", "case=" + case + " api=" + android.os.Build.VERSION.SDK_INT +
                " runtimeHeap=" + Runtime.getRuntime().maxMemory() + " durationMs=" + clip.durationMs +
                " coded=" + clip.width + "x" + clip.height + " display=" + GifMath.dimensions(opened) +
                " sourceFrames=" + clip.sourceTimesMs.size + " sha256=" +
                assetHash.joinToString("") { "%02x".format(it.toInt() and 255) } +
                " pickerToDocumentMs=" + (publishedAt - pickedAt.get()) +
                " pickerToFirstStillMs=" + (stillAt - pickedAt.get()) + " playToFrame5Ms=" + (motionAt - playedAt) +
                " playToFrame30Ms=" + (cadenceAt - playedAt) + " route=" + playbackRoute + " lateScrubToStillMs=" + seekMs +
                " reverseEditToStillMs=" + editMs)
        } finally {
            val activity = rule.activity
            instrument.runOnMainSync { activity.setContentView(FrameLayout(activity)) }
            source?.let { resolver.delete(it, null, null) }
            root.deleteRecursively()
        }
    }

    private fun waitForStill(index: Int) {
        rule.waitUntil(15_000) {
            rule.onAllNodesWithContentDescription("GIF preview, frame " + index).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun shownPlaybackFrame(): Pair<String, Int> {
        for (tag in listOf("gif-native-video", "gif-frame")) {
            val node = rule.onAllNodesWithTag(tag).fetchSemanticsNodes().singleOrNull() ?: continue
            val caption = if (SemanticsProperties.ContentDescription in node.config)
                node.config[SemanticsProperties.ContentDescription].singleOrNull() else null
            val index = caption?.substringAfterLast(' ')?.toIntOrNull() ?: continue
            return tag to index
        }
        return "none" to 0
    }

    private fun hash(input: java.io.InputStream): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = ByteArray(65536)
        while (true) {
            val n = input.read(bytes)
            if (n < 0) break
            digest.update(bytes, 0, n)
        }
        return digest.digest()
    }
}
