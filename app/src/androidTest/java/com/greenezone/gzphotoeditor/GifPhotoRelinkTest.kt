package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Movie
import android.net.Uri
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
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
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.ui.GifMakerScreenContent
import com.greenezone.gzphotoeditor.ui.GifRootRecoveryStore
import com.greenezone.gzphotoeditor.ui.GifWorkspaceSession
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Returning an exact original at its existing locator refreshes pixels without authoring an edit. */
@RunWith(AndroidJUnit4::class)
class GifPhotoRelinkTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val target get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver get() = target.contentResolver
    private val media = mutableListOf<Uri>()
    @Volatile private var current = GifDocument()
    @Volatile private var retained = GifWorkspaceSession()
    private var phase = "setup"

    @Test fun sameLocatorOriginalRestoresPreviewWithoutAnEdit() {
        val folder = Files.createTempDirectory(target.cacheDir.toPath(), "r-").toFile()
        val cache = File(folder, "cache").apply { check(mkdirs()) }
        val storage = object : ContextWrapper(rule.activity) {
            override fun getFilesDir(): File = folder
            override fun getCacheDir(): File = cache
            override fun getApplicationContext(): Context = this
        }
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val picker = Picker()
        val journal = PendingExportJournal(folder)
        var bodyFailure: Throwable? = null
        var expectedDocument: GifDocument? = null
        try {
            val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
            val originals = colors.mapIndexed { index, color ->
                val payload = png(color)
                assertOriginalPixels(payload, color)
                publish("r$index.png", "image/png", payload) to payload
            }
            val red = originals[0].first
            val blue = originals[2].first
            val redBytes = originals[0].second
            val blueBytes = originals[2].second
            val sentinel = byteArrayOf(19, 39, 59, 79)
            val beforeOutput = publish("before.gif", "image/gif", sentinel)
            val afterOutput = publish("after.gif", "image/gif", sentinel)
            val holds = listOf(230, 470, 310)
            val frames = originals.mapIndexed { index, (uri, payload) ->
                GifPhotoFrame(UUID.randomUUID().toString(), uri.toString(), holds[index],
                    ProMaskSourceRef(digest(payload), payload.size.toLong(), ProPixelSize(32, 32)))
            }
            val initial = GifDocument(frames = frames.map { it.uri }, size = GifSize.SMALL,
                forever = false, repeatCount = 2, photoTrack = GifPhotoTrack(frames))
            val baseName = "Relink base"
            val workName = "Relink edited"
            assertTrue(GifStore.save(storage, baseName, initial))
            val base = requireNotNull(GifStore.loadNamed(storage, baseName))
            val baseBytes = projectBytes(storage, baseName)
            current = GifDocument()
            retained = GifWorkspaceSession()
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

            phase = "open verified named timeline"
            openNamed(baseName, initial)
            action("Photos")
            awaitPreview(Color.RED)
            phase = "author the existing reorder"
            action("Later →")
            val edited = initial.withPhotoTrack(GifPhotoTrack(listOf(frames[1], frames[0], frames[2])))
            expectedDocument = edited
            await("the selected red frame moves to Photo 2") { current == edited }
            rule.onNodeWithText("Photo 2", substring = false).assertIsSelected()
            awaitPreview(Color.RED)
            saveAs(storage, workName, edited)
            val working = requireNotNull(GifStore.loadNamed(storage, workName))
            val workingBytes = projectBytes(storage, workName)
            val unchangedSession = rule.runOnIdle { retained }
            assertTrue(unchangedSession.history.undo.isNotEmpty())
            assertEquals(initial, unchangedSession.history.undo.last().document)
            assertEquals(1, unchangedSession.photoIndex)
            assertEquals(working.project, unchangedSession.identity?.project)
            await("the edited timeline has a complete acknowledged recovery capture") {
                GifRootRecoveryStore.read(storage).draft?.capture?.let {
                    it.document == edited && it.session == unchangedSession
                } == true
            }

            phase = "export actual pre-loss baseline"
            val baseline = export(beforeOutput, sentinel, 1, picker, journal)
            assertAnimation(baseline)
            assertArrayEquals(sentinel, bytes(afterOutput))
            val beforeLoss = requireNotNull(GifRootRecoveryStore.read(storage).draft)
            assertEquals(edited, beforeLoss.capture.document)
            assertEquals(unchangedSession, beforeLoss.capture.session)

            fun assertFiles(expectedRed: ByteArray) {
                assertArrayEquals(expectedRed, bytes(red))
                originals.drop(1).forEach { (uri, payload) -> assertArrayEquals(payload, bytes(uri)) }
                assertEquals(base, GifStore.loadNamed(storage, baseName))
                assertEquals(working, GifStore.loadNamed(storage, workName))
                assertArrayEquals(baseBytes, projectBytes(storage, baseName))
                assertArrayEquals(workingBytes, projectBytes(storage, workName))
                assertArrayEquals(baseline, bytes(beforeOutput))
                assertArrayEquals(sentinel, bytes(afterOutput))
                assertNull(journal.read(ExportWorkspace.GIF))
                assertEquals(1, picker.exportCount)
            }
            fun assertLiveUnchanged() {
                rule.runOnIdle {
                    assertEquals(edited, current)
                    assertEquals(unchangedSession, retained)
                }
                rule.onNodeWithText("Photo 2", substring = false).assertIsSelected()
            }

            phase = "observe changed selected source fail"
            overwrite(red, blueBytes)
            action("Photo 3")
            awaitPreview(Color.BLUE)
            action("Photo 2")
            await("the changed verified Photo 2 has no rendered preview") {
                rule.onAllNodesWithContentDescription("Animated GIF frame preview", substring = false)
                    .fetchSemanticsNodes().isEmpty()
            }
            actionReady("Relink original photo…")
            await("recovery retains the last successfully rendered Photo 3") {
                GifRootRecoveryStore.read(storage).draft?.capture?.let {
                    it.document == edited && it.revision == unchangedSession.contentRevision &&
                        it.session.photoIndex == 2 && it.session.photoChromeVisible
                } == true
            }
            val failed = GifRootRecoveryStore.read(storage)
            val failedCapture = requireNotNull(failed.draft).capture
            assertEquals(beforeLoss.capture,
                failedCapture.copy(session = failedCapture.session.copy(photoIndex = 1)))
            assertLiveUnchanged()
            assertFiles(blueBytes)

            phase = "cancel actual relink picker"
            action("Relink original photo…")
            await("first original picker launches") { picker.sourceCount == 1 }
            rule.runOnIdle { picker.deliverSource(null) }
            actionReady("Relink original photo…")
            assertEquals(1, picker.sourceDeliveries)
            assertLiveUnchanged()
            assertEquals(failed, GifRootRecoveryStore.read(storage))
            assertFiles(blueBytes)

            phase = "refuse different original bytes"
            action("Relink original photo…")
            await("second original picker launches") { picker.sourceCount == 2 }
            val refusal = "This file could not be verified as the original photo. No edits changed."
            val automaticClock = rule.mainClock.autoAdvance
            try {
                rule.mainClock.autoAdvance = false
                rule.runOnIdle { picker.deliverSource(blue) }
                await("wrong bytes produce the actual source-verification refusal") {
                    rule.mainClock.advanceTimeByFrame()
                    rule.onAllNodesWithText(refusal, substring = false).fetchSemanticsNodes().isNotEmpty()
                }
                rule.onNodeWithText(refusal, substring = false).assertIsDisplayed()
            } finally {
                rule.mainClock.autoAdvance = automaticClock
            }
            actionReady("Relink original photo…")
            assertEquals(2, picker.sourceDeliveries)
            assertLiveUnchanged()
            assertEquals(failed, GifRootRecoveryStore.read(storage))
            rule.onNodeWithContentDescription("Animated GIF frame preview", substring = false).assertDoesNotExist()
            assertFiles(blueBytes)

            phase = "recover exact original at the unchanged locator"
            overwrite(red, redBytes)
            assertArrayEquals(redBytes, bytes(red))
            action("Relink original photo…")
            await("third original picker launches") { picker.sourceCount == 3 }
            rule.runOnIdle { picker.deliverSource(red) }
            // Do not select, edit or remount here: any of those would hide a missing retry.
            // The canvas tap below only hides chrome after the image already exists.
            awaitPreview(Color.RED)
            actionReady("Relink original photo…")
            assertEquals(3, picker.sourceDeliveries)
            assertLiveUnchanged()
            await("the restored selected frame is acknowledged without an edit") {
                GifRootRecoveryStore.read(storage).draft?.capture == beforeLoss.capture
            }
            val restored = requireNotNull(GifRootRecoveryStore.read(storage).draft)
            assertEquals(beforeLoss.sources, restored.sources)
            GifRootRecoveryStore.verify(storage, restored) {}
            assertFiles(redBytes)

            phase = "undo and redo only the authored reorder"
            rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
            await("Undo restores the original photo order") { current == initial }
            awaitPreview(Color.RED)
            await("Undo advances exactly one authored revision") {
                GifRootRecoveryStore.read(storage).draft?.capture?.let {
                    it.document == initial && it.revision == unchangedSession.contentRevision + 1
                } == true
            }
            rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
            await("Redo restores the edited photo order") { current == edited }
            awaitPreview(Color.RED)
            await("Redo advances exactly one authored revision") {
                GifRootRecoveryStore.read(storage).draft?.capture?.let {
                    it.document == edited && it.revision == unchangedSession.contentRevision + 2
                } == true
            }
            assertFiles(redBytes)

            phase = "save and freshly reopen the restored named work"
            option("Save project")
            await("Save persists the completed Undo/Redo session") {
                retained.contentRevision == unchangedSession.contentRevision + 2 &&
                    GifStore.loadNamed(storage, workName)?.content == edited
            }
            actionReady("Photos")
            val saved = requireNotNull(GifStore.loadNamed(storage, workName))
            assertEquals(working, saved)
            assertArrayEquals(workingBytes, projectBytes(storage, workName))
            val priorOwner = requireNotNull(retained.identity).ownerId
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            rule.runOnIdle {
                current = GifDocument()
                retained = GifWorkspaceSession()
                generation.intValue++
                mounted.value = true
            }
            openNamed(workName, edited)
            await("fresh named open owns the exact restored recipe") {
                retained.identity?.project == saved.project && retained.identity?.ownerId != priorOwner
            }
            awaitPreview(Color.GREEN)
            phase = "export and independently inspect the restored sequence"
            val emitted = export(afterOutput, sentinel, 2, picker, journal)
            assertArrayEquals("Relink, history and fresh named open preserve every encoded byte", baseline, emitted)
            assertAnimation(emitted)
            rule.runOnIdle { assertEquals(edited, current) }
            assertEquals(base, GifStore.loadNamed(storage, baseName))
            assertEquals(saved, GifStore.loadNamed(storage, workName))
            assertArrayEquals(baseBytes, projectBytes(storage, baseName))
            assertArrayEquals(workingBytes, projectBytes(storage, workName))
            originals.forEach { (uri, payload) -> assertArrayEquals(payload, bytes(uri)) }
            assertArrayEquals(baseline, bytes(beforeOutput))
            assertEquals(3, picker.sourceCount)
            assertEquals(3, picker.sourceDeliveries)
            assertEquals(2, picker.exportCount)
            assertEquals(2, picker.exportDeliveries)
        } catch (failure: Throwable) {
            runCatching {
                "phase=$phase; currentMatches=" + (current == expectedDocument) +
                    "; owner=" + retained.identity?.ownerId + "; revision=" + retained.contentRevision +
                    "; photoIndex=" + retained.photoIndex + "; undo=" + retained.history.undo.size +
                    "; redo=" + retained.history.redo.size + "; sourcePickers=" + picker.sourceCount +
                    "; sourceResults=" + picker.sourceDeliveries + "; exportPickers=" + picker.exportCount +
                    "; journal=" + journal.read(ExportWorkspace.GIF)?.phase
            }.onSuccess { failure.addSuppressed(AssertionError(it)) }
                .onFailure { failure.addSuppressed(it) }
            bodyFailure = failure
            throw failure
        } finally {
            try {
                rule.runOnUiThread {
                    rule.activityRule.scenario.onActivity { activity ->
                        activity.setContentView(android.widget.FrameLayout(activity))
                    }
                }
                media.forEach { resolver.delete(it, null, null) }
                check(folder.deleteRecursively())
            } catch (cleanupFailure: Throwable) {
                val primary = bodyFailure ?: throw cleanupFailure
                primary.addSuppressed(cleanupFailure)
            }
        }
    }

    private fun await(description: String, timeout: Long = 20_000L, condition: () -> Boolean) =
        rule.waitUntil("$phase: $description", timeout, condition)

    private fun actionReady(label: String) {
        val action = hasText(label, substring = false) and hasClickAction() and isEnabled()
        await("enabled action '$label'") { rule.onAllNodes(action).fetchSemanticsNodes().size == 1 }
    }

    private fun action(label: String) {
        actionReady(label)
        rule.onNode(hasText(label, substring = false) and hasClickAction() and isEnabled())
            .performScrollTo().performClick()
    }

    private fun option(label: String) {
        actionReady("Options")
        rule.onNode(hasText("Options", substring = false) and hasClickAction() and isEnabled()).performClick()
        action(label)
    }

    private fun openNamed(name: String, expected: GifDocument) {
        option("Open project…")
        action(name)
        await("named project '$name' opens its expected recipe") {
            current == expected && retained.identity?.project?.name == name
        }
        actionReady("Photos")
    }

    private fun saveAs(context: Context, name: String, expected: GifDocument) {
        option("Save project as…")
        rule.onNode(hasSetTextAction()).performTextReplacement(name)
        rule.onNodeWithText("Save", substring = false).assertIsEnabled().performClick()
        await("named copy '$name' saves its expected recipe and owner") {
            GifStore.loadNamed(context, name)?.content == expected &&
                retained.identity?.project?.name == name
        }
        actionReady("Photos")
    }

    private fun awaitPreview(color: Int) {
        val preview = rule.onNodeWithContentDescription("Animated GIF frame preview", substring = false)
        await("the actual selected-photo preview appears") {
            rule.onAllNodesWithContentDescription("Animated GIF frame preview", substring = false)
                .fetchSemanticsNodes().size == 1
        }
        fun tapCanvas() = preview.performTouchInput { click(Offset(width / 2f, height * .32f)) }
        tapCanvas()
        rule.onNodeWithTag("workspace-options").assertDoesNotExist()
        try {
            await("the unobscured preview center equals $color") {
                val picture = preview.captureToImage().asAndroidBitmap()
                try { picture.getPixel(picture.width / 2, picture.height / 2) == color }
                finally { picture.recycle() }
            }
        } finally {
            tapCanvas()
            rule.onNodeWithTag("workspace-options").assertIsDisplayed()
        }
    }

    private fun export(destination: Uri, sentinel: ByteArray, ordinal: Int,
        picker: Picker, journal: PendingExportJournal): ByteArray {
        option("Export GIF…")
        await("export picker $ordinal launches", 45_000L) { picker.exportCount == ordinal }
        assertArrayEquals(sentinel, bytes(destination))
        rule.runOnIdle { picker.deliverExport(destination) }
        await("export $ordinal publishes a GIF and clears its journal", 45_000L) {
            bytes(destination).startsWithGif() && journal.read(ExportWorkspace.GIF) == null
        }
        return bytes(destination)
    }

    @Suppress("DEPRECATION")
    private fun assertAnimation(payload: ByteArray) {
        assertEquals(GifStructure(listOf(47, 23, 31), 2), readGif(payload))
        val movie = requireNotNull(Movie.decodeByteArray(payload, 0, payload.size))
        assertEquals(1_010, movie.duration())
        assertEquals(320, movie.width())
        assertEquals(320, movie.height())
        val decoded = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(decoded)
            val pixels = IntArray(320 * 320)
            for ((time, color) in listOf(235 to Color.GREEN, 585 to Color.RED, 855 to Color.BLUE)) {
                decoded.eraseColor(Color.TRANSPARENT)
                movie.setTime(time)
                movie.draw(canvas, 0f, 0f)
                decoded.getPixels(pixels, 0, 320, 0, 0, 320, 320)
                assertTrue("Decoded GIF frame at $time ms has the independently expected pixels",
                    pixels.all { it == color })
            }
        } finally { decoded.recycle() }
    }

    private fun png(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(color)
            java.io.ByteArrayOutputStream().also {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }.toByteArray()
        } finally { bitmap.recycle() }
    }

    private fun assertOriginalPixels(payload: ByteArray, color: Int) {
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(payload, 0, payload.size))
        try {
            assertEquals(32, bitmap.width)
            assertEquals(32, bitmap.height)
            val pixels = IntArray(32 * 32)
            bitmap.getPixels(pixels, 0, 32, 0, 0, 32, 32)
            assertTrue(pixels.all { it == color })
        } finally { bitmap.recycle() }
    }

    private fun digest(payload: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }

    private fun projectBytes(context: Context, name: String): ByteArray =
        File(context.filesDir, "gz_gif_projects/" +
            Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8)) + ".gzgif").readBytes()

    private fun publish(label: String, mime: String, payload: ByteArray): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, UUID.randomUUID().toString().take(8) + "-" + label)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
        media += uri
        overwrite(uri, payload)
        assertEquals(1, resolver.update(uri, ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }, null, null))
        return uri
    }

    private fun overwrite(uri: Uri, payload: ByteArray) {
        requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(payload) }
    }

    private fun bytes(uri: Uri): ByteArray =
        requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private class Picker : ActivityResultRegistryOwner {
        private var sourceCode: Int? = null
        private var exportCode: Int? = null
        @Volatile var sourceCount = 0
            private set
        @Volatile var sourceDeliveries = 0
            private set
        @Volatile var exportCount = 0
            private set
        @Volatile var exportDeliveries = 0
            private set
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                input: I, options: ActivityOptionsCompat?) {
                when (contract) {
                    is ActivityResultContracts.OpenDocument -> {
                        assertArrayEquals(arrayOf("image/*"), input as Array<*>)
                        sourceCode = requestCode
                        sourceCount++
                    }
                    is ActivityResultContracts.StartActivityForResult -> {
                        val intent = input as Intent
                        check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/gif")
                        exportCode = requestCode
                        exportCount++
                    }
                    else -> error("Unexpected picker contract")
                }
            }
        }
        fun deliverSource(uri: Uri?) {
            val code = requireNotNull(sourceCode)
            sourceCode = null
            check(activityResultRegistry.dispatchResult(code,
                if (uri == null) Activity.RESULT_CANCELED else Activity.RESULT_OK,
                uri?.let { Intent().setData(it) }))
            sourceDeliveries++
        }
        fun deliverExport(uri: Uri) {
            val code = requireNotNull(exportCode)
            exportCode = null
            check(activityResultRegistry.dispatchResult(code, Activity.RESULT_OK, Intent().setData(uri)))
            exportDeliveries++
        }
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
