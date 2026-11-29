package com.greenezone.gzphotoeditor

import android.content.ContentValues
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Process
import android.provider.MediaStore
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifEncoder
import com.greenezone.gzphotoeditor.editor.GifStore
import com.greenezone.gzphotoeditor.editor.GifVideoFingerprint
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.VideoGifSource
import com.greenezone.gzphotoeditor.ui.GifMakerScreenContent
import com.greenezone.gzphotoeditor.ui.GifRootRecoveryStore
import com.greenezone.gzphotoeditor.ui.GifWorkspaceSession
import java.io.File
import java.nio.file.Files
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidGifVideoProjectRecoveryTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val recovery = GifRootRecoveryStore

    @Test fun coldAnimatedSourceRestoresActualPlayheadAndSeparateNamedHistory() {
        val activity = rule.activity
        val mode = InstrumentationRegistry.getArguments().getString("gzGifVideoRootPhase", "full")
        require(mode in setOf("full", "seed", "resume"))
        val folder = if (mode == "full") Files.createTempDirectory(activity.cacheDir.toPath(), "gif-video-root-").toFile()
        else File(activity.filesDir, "gif-video-root-process-proof").also {
            if (mode == "seed") check(it.mkdir()) else check(it.isDirectory)
        }
        val storage = object : ContextWrapper(activity) {
            override fun getFilesDir() = folder
        }
        val resolver = activity.contentResolver
        val mounted = mutableStateOf(true)
        val epoch = mutableIntStateOf(0)
        val displayed = mutableStateOf(GifDocument())
        val sessionView = mutableStateOf(GifWorkspaceSession())
        val marker = File(folder, "test-owner-pid")
        var provider: Uri? = null
        try {
            rule.setContent {
                if (mounted.value) key(epoch.intValue) {
                    val work = remember { mutableStateOf(GifDocument()) }
                    val session = remember { mutableStateOf(GifWorkspaceSession()) }
                    CompositionLocalProvider(LocalContext provides storage) {
                        GifMakerScreenContent(work.value, {
                            work.value = it
                            displayed.value = it
                        }, {}, {}, session.value, {
                            session.value = it
                            sessionView.value = it
                        })
                    }
                }
            }
            if (mode != "resume") {
                val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, "gz-gif-clip-" + UUID.randomUUID() + ".gif")
                        put(MediaStore.Images.Media.MIME_TYPE, "image/gif")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    })).also { provider = it }
                val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
                val document = GifDocument(frames = colors.indices.map { "content://gz.example/frame/" + it }, delayMs = 350)
                requireNotNull(resolver.openOutputStream(uri, "wt")).use { output ->
                    GifEncoder.write(output, document) { frame ->
                        Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(colors[frame]) }
                    }
                }
                assertEquals(1, resolver.update(uri, ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }, null, null))
                val raw = VideoGifSource.document(activity, uri)
                val source = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
                val digest = NamedProjectIdentity.version(source)
                val clip = requireNotNull(raw.video)
                val initial = raw.copy(video = clip.copy(fingerprint = GifVideoFingerprint(digest, source.size.toLong())))
                assertEquals(listOf(0L, 350L, 700L), initial.video?.sourceTimesMs)
                assertTrue(GifStore.save(storage, "Root animated original", initial))

                option("Open project…")
                waitText("Root animated original")
                tap("Root animated original")
                waitText("Frame 1 of 3")
                rule.waitUntil(24_000) {
                    rule.onAllNodesWithContentDescription("GIF preview, frame 1").fetchSemanticsNodes().isNotEmpty()
                }
                tap("Reverse")
                tap("Reverse")
                rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
                rule.onNodeWithContentDescription("Scrub GIF frames")
                    .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(1f)) }
                waitText("Frame 2 of 3")
                rule.waitUntil(30_000) {
                    recovery.read(storage).draft?.capture?.let {
                        it.document.video?.reverse == true && it.session.videoPosition == 1 &&
                            it.session.videoSeek == 1 && it.session.history.redo.singleOrNull()?.document?.video?.reverse == false
                    } ?: false
                }
                if (mode == "seed") {
                    val receipt = requireNotNull(recovery.read(storage).version)
                    marker.writeText(Process.myPid().toString() + "\n" + receipt + "\n" + digest)
                    Log.i("GzGifVideoRootProcess", "seed pid=" + Process.myPid() + " version=" + receipt)
                    return
                }
                rule.runOnIdle {
                    displayed.value = GifDocument()
                    sessionView.value = GifWorkspaceSession()
                    epoch.intValue++
                }
            }
            val snapshot = recovery.read(storage)
            val capture = requireNotNull(snapshot.draft).capture
            val original = requireNotNull(GifStore.loadNamed(storage, "Root animated original"))
            val uri = Uri.parse(requireNotNull(original.content.video).uri).also { provider = it }
            val sourceBytes = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
            if (mode == "resume") {
                val seed = marker.readLines()
                assertNotEquals(seed[0].toInt(), Process.myPid())
                assertEquals(seed[1], snapshot.version)
                assertEquals(seed[2], NamedProjectIdentity.version(sourceBytes))
                Log.i("GzGifVideoRootProcess", "resume pid=" + Process.myPid() + " oldPid=" + seed[0] +
                    " version=" + snapshot.version)
            }
            assertEquals(original.project, capture.session.identity?.project)
            assertEquals(original.content, capture.session.identity?.entryDocument)
            assertEquals(original.content, capture.session.identity?.savedDocument)
            assertEquals(true, capture.document.video?.reverse)
            assertEquals(1, capture.session.videoPosition)
            assertEquals(1, capture.session.videoSeek)
            option("Recover GIF project…")
            waitText("Frame 2 of 3")
            rule.waitUntil(24_000) {
                rule.onAllNodesWithContentDescription("GIF preview, frame 2").fetchSemanticsNodes().isNotEmpty()
            }
            rule.runOnIdle {
                assertEquals(capture.document, displayed.value)
                assertEquals(capture.session, sessionView.value)
            }

            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(false, displayed.value.video?.reverse) }
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(capture.document, displayed.value) }
            assertEquals(original, GifStore.loadNamed(storage, "Root animated original"))
            assertArrayEquals(sourceBytes, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            if (mode != "seed" || !marker.isFile) {
                provider?.let { resolver.delete(it, null, null) }
                folder.deleteRecursively()
            }
        }
    }

    private fun option(label: String) {
        rule.onNodeWithTag("workspace-options").performClick()
        tap(label)
    }

    private fun tap(label: String) {
        val node = rule.onNodeWithText(label)
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performClick()
    }

    private fun waitText(label: String) = rule.waitUntil(24_000) {
        rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    }
}
