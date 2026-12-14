package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Movie
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifPhotoFrame
import com.greenezone.gzphotoeditor.editor.GifPhotoTrack
import com.greenezone.gzphotoeditor.editor.GifSize
import com.greenezone.gzphotoeditor.editor.GifStore
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.ui.GifMakerScreenContent
import com.greenezone.gzphotoeditor.ui.GifRootRecoveryStore
import com.greenezone.gzphotoeditor.ui.GifWorkspaceSession
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

import android.os.Process
import androidx.core.content.FileProvider
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.ui.PendingGifRecipe

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import android.view.KeyEvent
import com.greenezone.gzphotoeditor.editor.GifEncoder
import com.greenezone.gzphotoeditor.editor.GifVideoFingerprint
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.VideoGifSource
import com.greenezone.gzphotoeditor.ui.VideoGifTab

/** Cold compositions exercise native/video ownership; no external process-stop claim. */
@RunWith(AndroidJUnit4::class)
class GifPendingClipTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val target get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var state: File
    private lateinit var media: File
    private lateinit var storage: Context
    private lateinit var picker: Picker
    private val mounted = mutableStateOf(false)
    private val generation = mutableIntStateOf(0)
    @Volatile private var current = GifDocument()
    @Volatile private var retained = GifWorkspaceSession()
    private var phase = "setup"
    private val journal get() = PendingExportJournal(state)
    private val name = "Pending clip baseline"
    private val sentinel = byteArrayOf(17, 31, 47, 83)

    @Test fun pendingClipKeepsNewerNativeWorkAcrossColdMounts() {
        state = Files.createTempDirectory(target.cacheDir.toPath(), "g2c-").toFile()
        val sourceRoot = File(target.filesDir, "collage-package-sources-v1")
        check(sourceRoot.isDirectory || sourceRoot.mkdirs())
        media = Files.createTempDirectory(sourceRoot.toPath(), "g2c-").toFile()
        storage = object : ContextWrapper(rule.activity) {
            override fun getFilesDir(): File = state
            override fun getCacheDir(): File = File(state, "cache")
            override fun getApplicationContext(): Context = target.applicationContext
        }
        check(storage.cacheDir.mkdirs())
        picker = Picker()
        var contentSet = false
        var failure: Throwable? = null
        try {
            val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
            val holds = listOf(230, 470, 310)
            val frames = colors.indices.map { index ->
                GifPhotoFrame(UUID.randomUUID().toString(), "content://gz.example/clip/" + index, holds[index])
            }
            val source = File(media, "source.gif")
            source.outputStream().use { output ->
                GifEncoder.write(output, GifDocument(frames = frames.map { it.uri }, size = GifSize.SMALL,
                    forever = false, repeatCount = 2, photoTrack = GifPhotoTrack(frames))) { index ->
                    Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(colors[index]) }
                }
            }
            val original = source.readBytes()
            assertAnimation(original, colors, listOf(23, 47, 31))
            val raw = VideoGifSource.document(storage, uri(source))
            val clip = requireNotNull(raw.video)
            assertTrue(clip.isGif)
            assertEquals(listOf(0L, 230L, 700L), clip.sourceTimesMs)
            val initial = raw.copy(size = GifSize.SMALL, forever = false, repeatCount = 2,
                video = clip.copy(fingerprint = GifVideoFingerprint(
                    NamedProjectIdentity.version(original), original.size.toLong())))
            assertTrue(GifStore.save(storage, name, initial))
            val named = requireNotNull(GifStore.loadNamed(storage, name))
            assertEquals(name, named.project.name)
            val namedBytes = projectBytes()
            val frozenOutput = File(media, "frozen.gif").apply { writeBytes(sentinel) }
            val nativeOutput = File(media, "native.gif").apply { writeBytes(sentinel) }
            fun custody() {
                assertArrayEquals(original, source.readBytes())
                assertEquals(named, GifStore.loadNamed(storage, name))
                assertArrayEquals(namedBytes, projectBytes())
            }
            rule.setContent {
                if (mounted.value) key(generation.intValue) {
                    var document by remember { mutableStateOf(GifDocument()) }
                    var session by remember { mutableStateOf(GifWorkspaceSession()) }
                    CompositionLocalProvider(LocalContext provides storage,
                        LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            GifMakerScreenContent(document, { document = it; current = it }, {}, {},
                                session, { session = it; retained = it })
                        }
                    }
                }
            }
            contentSet = true
            mount()
            phase = "open named imported GIF and stage frozen export"
            option("Open project…")
            action(name)
            await("the exact named animation opens") {
                current == initial && retained.identity?.project == named.project
            }
            preview(0, Color.RED)
            action("Reverse")
            val frozen = initial.copy(video = requireNotNull(initial.video).copy(reverse = true))
            await("the reversed recipe is current") { current == frozen }
            preview(0, Color.BLUE)
            action("Output colors")
            action("Preview encoded GIF")
            await("the actual encoded preview is staged", 45_000L) {
                rule.onAllNodesWithTag("staged-gif-encoded-preview").fetchSemanticsNodes().size == 1
            }
            val prepared = requireNotNull(journal.read(ExportWorkspace.GIF))
            assertEquals(frozen, requireNotNull(PendingGifRecipe.decode(prepared.recipe)).document)
            val encoded = stage(prepared).readBytes()
            assertAnimation(encoded, listOf(Color.BLUE, Color.GREEN, Color.RED), listOf(31, 47, 23))
            rule.onNodeWithText("Save this GIF", substring = false).assertIsEnabled().performClick()
            await("the real destination chooser opens") { picker.count == 1 }
            rule.runOnIdle { picker.deliver(uri(source)) }
            await("source destination refusal retains the stage", 45_000L) {
                journal.read(ExportWorkspace.GIF)?.phase == PendingExportPhase.RETRY &&
                    rule.onAllNodesWithText("Resume export", substring = false).fetchSemanticsNodes().size == 1
            }
            val pending = requireNotNull(journal.read(ExportWorkspace.GIF))
            assertEquals(prepared.id, pending.id)
            assertEquals(prepared.recipe, pending.recipe)
            assertArrayEquals(encoded, stage(pending).readBytes())
            val requestBytes = File(state, "pending-exports/GIF.json").readBytes()
            dismissReview()
            custody()

            phase = "acknowledge newer native work with Undo and Redo"
            action("Timeline")
            action("Reverse")
            await("the newer native direction is current") { current == initial }
            action("Reverse")
            await("the temporary redo recipe is current") { current == frozen }
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            await("Undo restores the newer native recipe") { current == initial }
            rule.onNodeWithContentDescription("Scrub GIF frames").performScrollTo()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(1f)) }
            preview(1, Color.GREEN)
            action("Playback")
            val before = awaitRoot(initial, 1)
            val capture = requireNotNull(before.draft).capture
            assertTrue(capture.revision > 1)
            assertTrue(capture.session.history.undo.isNotEmpty())
            assertEquals(frozen, capture.session.history.redo.last().document)
            assertEquals(pending.nativeOwnerId, capture.session.identity?.ownerId)
            assertEquals(named.project, capture.session.identity?.project)
            assertEquals(initial, capture.session.identity?.savedDocument)
            assertArrayEquals(requestBytes, File(state, "pending-exports/GIF.json").readBytes())
            assertArrayEquals(encoded, stage(pending).readBytes())

            phase = "cold mount restores newer full native capture"
            unmount()
            mount()
            await("the entire acknowledged native session is restored", 30_000L) {
                current == capture.document && retained == capture.session
            }
            dismissReview()
            preview(1, Color.GREEN)
            assertEquals(before, GifRootRecoveryStore.read(storage))
            actionReady("Ping-pong")
            assertFalse(requireNotNull(current.video).pingPong)
            rule.onNode(hasText("Ping-pong", substring = false) and hasClickAction())
                .assertIsEnabled()
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
            phase = "edit the restored Playback control without reselection"
            action("Ping-pong")
            val edited = initial.copy(video = requireNotNull(initial.video).copy(pingPong = true))
            await("the fresh native edit is live") { current == edited }
            preview(0, Color.RED)
            val afterOne = awaitRoot(edited, 0)
            val one = requireNotNull(afterOne.draft).capture
            assertEquals(capture.revision + 1, one.revision)
            assertEquals(capture.session.identity, one.session.identity)
            assertEquals(capture.session.history.undo.size + 1, one.session.history.undo.size)
            assertEquals(initial, one.session.history.undo.last().document)
            assertTrue(one.session.history.redo.isEmpty())
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            await("the fresh edit is undoable") { current == initial }
            awaitRoot(initial, 0)
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            await("the fresh edit is redoable") { current == edited }
            preview(0, Color.RED)
            val finalRoot = awaitRoot(edited, 0)
            val finalCapture = requireNotNull(finalRoot.draft).capture
            assertEquals(one.session.history, finalCapture.session.history)
            assertEquals(one.session.identity, finalCapture.session.identity)
            assertArrayEquals(requestBytes, File(state, "pending-exports/GIF.json").readBytes())
            assertArrayEquals(encoded, stage(pending).readBytes())
            custody()

            phase = "second cold mount restores the post-edit native state"
            unmount()
            mount()
            await("full post-edit native state is restored", 30_000L) {
                current == finalCapture.document && retained == finalCapture.session
            }
            dismissReview()
            preview(0, Color.RED)
            rule.onNode(hasText("Ping-pong", substring = false) and hasClickAction()).assertIsSelected()
            assertEquals(finalRoot, GifRootRecoveryStore.read(storage))

            phase = "deliver the older frozen GIF independently"
            option("Export GIF…")
            await("retained export review opens") {
                rule.onAllNodesWithText("Resume export", substring = false).fetchSemanticsNodes().size == 1
            }
            rule.onNodeWithText("Retry export", substring = false).assertIsEnabled().performClick()
            await("the retained request chooses a new destination", 45_000L) { picker.count == 1 }
            val retry = requireNotNull(journal.read(ExportWorkspace.GIF))
            assertNotEquals(pending.id, retry.id)
            assertEquals(pending.stageKey, retry.stageKey)
            assertEquals(pending.recipe, retry.recipe)
            assertEquals(pending.nativeOwnerId, retry.nativeOwnerId)
            assertArrayEquals(encoded, stage(retry).readBytes())
            assertArrayEquals(sentinel, frozenOutput.readBytes())
            rule.runOnIdle { picker.deliver(uri(frozenOutput)) }
            await("the actual frozen output completes", 45_000L) {
                journal.read(ExportWorkspace.GIF) == null && frozenOutput.readBytes().startsWithGif() &&
                    !stage(pending).exists()
            }
            assertArrayEquals(encoded, frozenOutput.readBytes())
            assertAnimation(frozenOutput.readBytes(), listOf(Color.BLUE, Color.GREEN, Color.RED), listOf(31, 47, 23))
            assertEquals(edited, current)
            assertEquals(finalRoot, GifRootRecoveryStore.read(storage))
            assertFalse(stage(pending).exists())

            phase = "deliver the distinct current native GIF"
            option("Export GIF…")
            await("the current recipe chooses a destination", 45_000L) { picker.count == 2 }
            val native = requireNotNull(journal.read(ExportWorkspace.GIF))
            assertEquals(edited, requireNotNull(PendingGifRecipe.decode(native.recipe)).document)
            val nativeStage = stage(native).readBytes()
            assertArrayEquals(sentinel, nativeOutput.readBytes())
            rule.runOnIdle { picker.deliver(uri(nativeOutput)) }
            await("the actual current native output completes", 45_000L) {
                journal.read(ExportWorkspace.GIF) == null && nativeOutput.readBytes().startsWithGif()
            }
            assertArrayEquals(nativeStage, nativeOutput.readBytes())
            assertAnimation(nativeOutput.readBytes(), listOf(Color.RED, Color.GREEN, Color.BLUE, Color.GREEN),
                listOf(23, 47, 31, 47))
            assertFalse(encoded.contentEquals(nativeOutput.readBytes()))
            assertArrayEquals(encoded, frozenOutput.readBytes())
            assertEquals(edited, current)
            assertEquals(finalRoot, GifRootRecoveryStore.read(storage))
            custody()
            assertEquals(2, picker.count)
            assertEquals(2, picker.deliveries)
        } catch (caught: Throwable) {
            failure = caught
            caught.addSuppressed(AssertionError("phase=" + phase + " pid=" + Process.myPid() +
                " owner=" + retained.identity?.ownerId + " revision=" + retained.contentRevision +
                " root=" + runCatching { GifRootRecoveryStore.read(storage) }.getOrNull() +
                " pending=" + runCatching { journal.read(ExportWorkspace.GIF) }.getOrNull() +
                " pickers=" + picker.count + "/" + picker.deliveries +
                " files=" + state.walkTopDown().filter { it.isFile }.map { it.relativeTo(state).path }.toList()))
            throw caught
        } finally {
            try {
                if (contentSet) unmount()
                check(state.deleteRecursively())
                check(media.deleteRecursively())
            } catch (cleanup: Throwable) {
                if (failure == null) throw cleanup else failure.addSuppressed(cleanup)
            }
        }
    }

    private fun mount() {
        picker = Picker()
        rule.runOnIdle {
            current = GifDocument()
            retained = GifWorkspaceSession()
            generation.intValue++
            mounted.value = true
        }
    }
    private fun unmount() {
        rule.runOnIdle { mounted.value = false }
        rule.waitForIdle()
    }
    private fun awaitRoot(document: GifDocument, frame: Int): GifRootRecoveryStore.Snapshot {
        await("the full native Playback view is durable", 30_000L) {
            GifRootRecoveryStore.read(storage).draft?.capture?.let {
                it.document == document && it.session.videoSeek == frame && it.session.videoPosition == frame &&
                    it.session.videoTab == VideoGifTab.PLAYBACK && it.session.videoChromeVisible &&
                    !it.session.videoCollapsed
            } == true
        }
        return GifRootRecoveryStore.read(storage)
    }
    private fun dismissReview() {
        await("the retained export review appears") {
            rule.onAllNodesWithText("Resume export", substring = false).fetchSemanticsNodes().size == 1
        }
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        await("dialog Back dismisses the review") {
            rule.onAllNodesWithText("Resume export", substring = false).fetchSemanticsNodes().isEmpty()
        }
        rule.onNodeWithText("Unsaved changes", substring = false).assertDoesNotExist()
    }
    private fun preview(index: Int, color: Int) {
        await("the actual frame preview is mounted", 24_000L) {
            rule.onAllNodesWithContentDescription("GIF preview, frame " + (index + 1), substring = false)
                .fetchSemanticsNodes().isNotEmpty()
        }
        await("the actual preview center equals its expected source color", 24_000L) {
            val image = rule.onNodeWithTag("gif-frame").captureToImage().asAndroidBitmap()
            try { image.getPixel(image.width / 2, image.height / 2) == color }
            finally { image.recycle() }
        }
    }
    private fun await(description: String, timeout: Long = 20_000L, condition: () -> Boolean) =
        rule.waitUntil(phase + ": " + description, timeout, condition)
    private fun actionReady(label: String) {
        val matcher = hasText(label, substring = false) and hasClickAction() and isEnabled()
        await("the unique enabled action '" + label + "' appears") {
            rule.onAllNodes(matcher).fetchSemanticsNodes().size == 1
        }
    }
    private fun action(label: String) {
        actionReady(label)
        val node = rule.onNode(hasText(label, substring = false) and hasClickAction() and isEnabled())
        if (label == "Reverse") node.performClick() else node.performScrollTo().performClick()
    }
    private fun option(label: String) {
        actionReady("Options")
        rule.onNode(hasText("Options", substring = false) and hasClickAction() and isEnabled()).performClick()
        action(label)
    }
    private fun uri(file: File): Uri =
        FileProvider.getUriForFile(target, target.packageName + ".nativework", file)
    private fun stage(pending: PendingExport) = File(storage.cacheDir, "gz-gif-export/" + pending.stageKey + ".gif")
    private fun projectBytes(): ByteArray = File(state, "gz_gif_projects/" +
        Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8)) + ".gzgif").readBytes()

    private class Picker : ActivityResultRegistryOwner {
        private var code: Int? = null
        @Volatile var count = 0
            private set
        @Volatile var deliveries = 0
            private set
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                input: I, options: ActivityOptionsCompat?) {
                require(contract is ActivityResultContracts.StartActivityForResult)
                val intent = input as Intent
                assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                assertEquals("image/gif", intent.type)
                code = requestCode
                count++
            }
        }
        fun deliver(uri: Uri) {
            val request = requireNotNull(code)
            code = null
            check(activityResultRegistry.dispatchResult(request, Activity.RESULT_OK, Intent().setData(uri)))
            deliveries++
        }
    }

    @Suppress("DEPRECATION")
    private fun assertAnimation(payload: ByteArray, colors: List<Int>, delays: List<Int>) {
        assertEquals(GifStructure(delays, 2), readGif(payload))
        val movie = requireNotNull(Movie.decodeByteArray(payload, 0, payload.size))
        assertEquals(delays.sum() * 10, movie.duration())
        assertEquals(320, movie.width())
        assertEquals(320, movie.height())
        val decoded = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(decoded)
            val pixels = IntArray(320 * 320)
            var elapsed = 0
            colors.forEachIndexed { index, color ->
                val time = elapsed + delays[index] * 5
                decoded.eraseColor(Color.TRANSPARENT)
                movie.setTime(time)
                movie.draw(canvas, 0f, 0f)
                decoded.getPixels(pixels, 0, 320, 0, 0, 320, 320)
                assertTrue("Independent decoded pixels at $time ms", pixels.all { it == color })
                elapsed += delays[index] * 10
            }
        } finally { decoded.recycle() }
    }


    private data class GifStructure(val delays: List<Int>, val repeats: Int?)

    private fun ByteArray.startsWithGif(): Boolean =
        size >= 13 && copyOfRange(0, 6).toString(Charsets.US_ASCII) == "GIF89a"

    /** Independent container check: parse the actual image controls and Netscape loop extension. */
    private fun readGif(bytes: ByteArray): GifStructure {
        assertTrue(bytes.startsWithGif())
        var offset = 13
        fun byte(): Int = bytes[offset++].toInt() and 255
        fun paletteSize(packed: Int): Int = if (packed and 0x80 == 0) 0 else 3 * (2 shl (packed and 7))
        fun skipBlocks() {
            while (true) {
                val count = byte()
                if (count == 0) return
                offset += count
            }
        }
        offset += paletteSize(bytes[10].toInt() and 255)
        var delay: Int? = null
        var repeats: Int? = null
        val delays = mutableListOf<Int>()
        while (true) when (byte()) {
            0x21 -> when (byte()) {
                0xF9 -> {
                    assertEquals(4, byte())
                    byte()
                    val low = byte()
                    delay = low or (byte() shl 8)
                    byte()
                    assertEquals(0, byte())
                }
                0xFF -> {
                    val length = byte()
                    val name = bytes.copyOfRange(offset, offset + length).toString(Charsets.US_ASCII)
                    offset += length
                    if (name == "NETSCAPE2.0") {
                        assertEquals(3, byte())
                        assertEquals(1, byte())
                        val low = byte()
                        repeats = low or (byte() shl 8)
                        assertEquals(0, byte())
                    } else skipBlocks()
                }
                else -> skipBlocks()
            }
            0x2C -> {
                offset += 8
                val localPalette = paletteSize(byte())
                offset += localPalette
                byte()
                skipBlocks()
                delays += requireNotNull(delay)
                delay = null
            }
            0x3B -> {
                assertEquals(bytes.size, offset)
                return GifStructure(delays, repeats)
            }
            else -> error("Unexpected GIF block")
        }
    }
}
