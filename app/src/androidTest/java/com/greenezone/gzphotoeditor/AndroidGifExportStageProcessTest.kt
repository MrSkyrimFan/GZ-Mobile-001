package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Movie
import android.net.Uri
import android.os.Process
import android.provider.MediaStore
import android.util.Log
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifEncoder
import com.greenezone.gzphotoeditor.editor.GifSize
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.ui.PendingGifRecipe
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The external runner force-stops the application between explicit seed and reopen invocations. */
@RunWith(AndroidJUnit4::class)
class AndroidGifExportStageProcessTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val target get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver get() = target.contentResolver
    private val journal get() = PendingExportJournal(target.filesDir)
    private val journalFile get() = File(target.filesDir, "pending-exports/GIF.json")
    private val receipt get() = File(target.filesDir, "gif-rv5-stage-process-receipt.json")

    @Test fun verifyRetainedGifRetry() {
        when (val phase = InstrumentationRegistry.getArguments().getString("processPhase")) {
            null -> verifyJournalFormat()
            "seed" -> seed()
            "reopen" -> reopen()
            else -> error("Unknown GIF recovery processPhase: $phase")
        }
    }

    private fun verifyJournalFormat() {
        val folder = Files.createTempDirectory(target.cacheDir.toPath(), "gif-rv5-stage-journal-").toFile()
        try {
            val store = PendingExportJournal(folder)
            val recipe = gifRecipe().encode()
            val initial = store.begin(ExportWorkspace.GIF, "image/gif", "fixture.gif", recipe)
            val captured = requireNotNull(store.failed(initial))
            val raw = File(folder, "pending-exports/GIF.json")
            assertFalse(raw.readText(Charsets.UTF_8).contains("\"stageId\""))
            assertEquals(captured, PendingExportJournal(folder).read(ExportWorkspace.GIF))

            val retry = store.retry(captured)
            assertNotEquals(captured.id, retry.id)
            assertEquals(captured.id, retry.stageId)
            assertEquals(recipe, retry.recipe)
            assertNull(retry.destination)
            assertEquals(retry, PendingExportJournal(folder).read(ExportWorkspace.GIF))
            assertNull(store.claim(captured, Uri.parse("content://test/stale")))
        } finally {
            folder.deleteRecursively()
        }
    }

    private fun seed() {
        assertFalse("Seed requires an unused process-test receipt", receipt.exists())
        assertNull("Seed requires a disposable app without an active GIF export", journal.read(ExportWorkspace.GIF))
        val source = publishGif("gz-rv5-process-source.gif") { output ->
            GifEncoder.write(output, gifRecipe().document) { index ->
                Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply {
                    eraseColor(if (index == 0) Color.RED else Color.BLUE)
                }
            }
        }
        val pid = Process.myPid()
        var keep = false
        try {
            val original = bytes(source)
            assertFrames(original, Color.RED, Color.BLUE)
            val picker = Picker(source)
            withHost(picker, pid) {
                compose.onNodeWithContentDescription("Choose editing workspace", substring = false)
                    .performTouchInput { click(center) }
                tap("GIF maker")
                option("Open GIF…")
                waitText("Play")
                tap("Reverse")
                option("Export GIF…")

                val pending = awaitPicker(picker, count = 1)
                assertNull(pending.stageId)
                assertTrue(requireNotNull(PendingGifRecipe.decode(pending.recipe)).document.video?.reverse == true)
                val staged = stage(pending).readBytes()
                assertFrames(staged, Color.BLUE, Color.RED)

                // The production source-alias guard must refuse the picked original before opening it for writing.
                compose.runOnIdle { picker.deliver(picker.calls.single(), source) }
                waitText("Choose a new filename to keep the original.", substring = true)
                val prior = requireNotNull(journal.read(ExportWorkspace.GIF))
                assertEquals(PendingExportPhase.RETRY, prior.phase)
                assertEquals(pending.id, prior.id)
                assertEquals(source.toString(), prior.destination)
                assertArrayEquals(staged, stage(prior).readBytes())
                assertArrayEquals(original, bytes(source))

                val raw = journalFile.readBytes()
                val collision = File(journalFile.path + ".new")
                check(collision.mkdir())
                val occupant = File(collision, "held")
                try {
                    occupant.writeText("Occupied test publication path")
                    tap("Retry export")
                    waitText("GIF export could not start a retry.", substring = true)
                    compose.runOnIdle { assertEquals(1, picker.calls.size) }
                    assertEquals(prior, journal.read(ExportWorkspace.GIF))
                    assertArrayEquals(raw, journalFile.readBytes())
                    assertArrayEquals(staged, stage(prior).readBytes())
                    assertArrayEquals(original, bytes(source))
                } finally {
                    occupant.delete()
                    check(collision.delete())
                }

                val expected = JSONObject()
                    .put("seedPid", pid).put("id", prior.id).put("stageKey", prior.stageKey)
                    .put("journalSha", sha(raw)).put("stageSha", sha(staged))
                    .put("stageBytes", staged.size).put("source", source.toString()).put("sourceSha", sha(original))
                FileOutputStream(receipt).use { output ->
                    output.write(expected.toString().toByteArray(Charsets.UTF_8))
                    output.fd.sync()
                }
                Log.i(TAG, "seed pid=$pid request=${prior.id} stageSha=${sha(staged)} phase=RETRY refusedPublication=true")
            }
            keep = true
        } finally {
            if (!keep) {
                journal.read(ExportWorkspace.GIF)?.let {
                    if (journal.discard(it)) stage(it).delete()
                }
                resolver.delete(source, null, null)
                receipt.delete()
            }
        }
    }

    private fun reopen() {
        val expected = JSONObject(receipt.readText(Charsets.UTF_8))
        val seedPid = expected.getInt("seedPid")
        val pid = Process.myPid()
        assertNotEquals("GIF recovery requires a new Android host process", seedPid, pid)
        val source = Uri.parse(expected.getString("source"))
        val destination = publishGif("gz-rv5-process-new-destination.gif") { it.write(DESTINATION_SENTINEL) }
        try {
            val prior = requireNotNull(journal.read(ExportWorkspace.GIF))
            assertEquals(expected.getString("id"), prior.id)
            assertEquals(expected.getString("stageKey"), prior.stageKey)
            assertEquals(PendingExportPhase.RETRY, prior.phase)
            assertEquals(source.toString(), prior.destination)
            assertEquals(expected.getString("journalSha"), sha(journalFile.readBytes()))
            val staged = stage(prior).readBytes()
            assertEquals(expected.getInt("stageBytes"), staged.size)
            assertEquals(expected.getString("stageSha"), sha(staged))
            assertEquals(expected.getString("sourceSha"), sha(bytes(source)))

            val picker = Picker()
            withHost(picker, pid) {
                waitText("Resume export")
                assertEquals(prior, journal.read(ExportWorkspace.GIF))
                assertEquals(expected.getString("journalSha"), sha(journalFile.readBytes()))
                assertArrayEquals(staged, stage(prior).readBytes())
                compose.runOnIdle { assertTrue(picker.calls.isEmpty()) }
                assertArrayEquals(DESTINATION_SENTINEL, bytes(destination))

                tap("Retry export")
                val retry = awaitPicker(picker, count = 1)
                assertNotEquals(prior.id, retry.id)
                assertEquals(prior.stageKey, retry.stageId)
                assertNull(retry.destination)
                assertEquals(prior.recipe, retry.recipe)
                assertEquals(prior.nativeOwnerId ?: prior.id, retry.nativeOwnerId)
                assertEquals(prior.restoreNativeDraft, retry.restoreNativeDraft)
                assertArrayEquals(staged, stage(retry).readBytes())
                assertFalse(File(stage(retry).parentFile, "${retry.id}.gif").exists())
                compose.runOnIdle { picker.deliver(picker.calls.single(), destination) }
                waitText("GIF saved")

                val output = bytes(destination)
                assertArrayEquals(staged, output)
                assertFrames(output, Color.BLUE, Color.RED)
                assertEquals(expected.getString("sourceSha"), sha(bytes(source)))
                assertNull(journal.read(ExportWorkspace.GIF))
                assertFalse(stage(prior).exists())
                Log.i(TAG, "reopen seedPid=$seedPid pid=$pid request=${retry.id}" +
                    " stageSha=${sha(output)} freshPicker=true decoded=true oldDestinationKept=true cleanup=true")
            }
        } finally {
            resolver.delete(destination, null, null)
            resolver.delete(source, null, null)
            receipt.delete()
        }
    }

    private fun withHost(picker: Picker, pid: Int, scenario: () -> Unit) {
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            activity.onActivity { host ->
                assertEquals(pid, Process.myPid())
                host.setContent {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            PhotoEditorScreen(recoverStandaloneRegular = true)
                        }
                    }
                }
            }
            scenario()
        }
    }

    private class Picker(private val source: Uri? = null) : ActivityResultRegistryOwner {
        val calls = CopyOnWriteArrayList<Int>()
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                when (contract) {
                    is ActivityResultContracts.OpenDocument ->
                        dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(requireNotNull(source)))
                    is ActivityResultContracts.StartActivityForResult -> {
                        val request = input as Intent
                        check(request.action == Intent.ACTION_CREATE_DOCUMENT && request.type == "image/gif")
                        calls += requestCode
                    }
                    else -> error("Unexpected activity result contract: $contract")
                }
            }
        }

        fun deliver(code: Int, destination: Uri) {
            activityResultRegistry.dispatchResult(code, Activity.RESULT_OK, Intent().setData(destination))
        }
    }

    private fun tap(label: String, scroll: Boolean = false) {
        val node = compose.onNodeWithText(label, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().performTouchInput { click(center) }
    }

    private fun option(label: String) {
        tap("Options")
        tap(label, scroll = true)
    }

    private fun waitText(label: String, substring: Boolean = false) {
        compose.waitUntil(25_000) { compose.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun awaitPicker(picker: Picker, count: Int): PendingExport {
        compose.waitUntil(25_000) { picker.calls.size == count }
        return requireNotNull(journal.read(ExportWorkspace.GIF)).also { assertEquals(PendingExportPhase.PICKING, it.phase) }
    }

    private fun stage(export: PendingExport) = File(target.cacheDir, "gz-gif-export/${export.stageKey}.gif")

    private fun gifRecipe() = PendingGifRecipe(
        GifDocument(frames = listOf("content://test/red", "content://test/blue"),
            delayMs = 450, size = GifSize.SMALL, forever = false), null
    )

    private fun publishGif(name: String, write: (OutputStream) -> Unit): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/gif")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use(write)
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))
            return uri
        } catch (failure: Throwable) {
            resolver.delete(uri, null, null)
            throw failure
        }
    }

    private fun bytes(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun assertFrames(data: ByteArray, first: Int, last: Int) {
        val movie = requireNotNull(Movie.decodeByteArray(data, 0, data.size))
        assertEquals(900, movie.duration())
        val frame = Bitmap.createBitmap(movie.width(), movie.height(), Bitmap.Config.ARGB_8888)
        try {
            movie.setTime(100)
            movie.draw(Canvas(frame), 0f, 0f)
            assertEquals(first, frame.getPixel(frame.width / 2, frame.height / 2))
            movie.setTime(600)
            movie.draw(Canvas(frame), 0f, 0f)
            assertEquals(last, frame.getPixel(frame.width / 2, frame.height / 2))
        } finally {
            frame.recycle()
        }
    }

    private fun sha(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private companion object {
        const val TAG = "GzGifStageProcess"
        val DESTINATION_SENTINEL = byteArrayOf(19, 41, 67, 79)
    }
}
