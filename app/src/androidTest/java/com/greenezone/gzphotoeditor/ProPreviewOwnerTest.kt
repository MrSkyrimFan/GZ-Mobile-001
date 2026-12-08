package com.greenezone.gzphotoeditor

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProImageGeometry
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProMath
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.editor.withNewLayerId
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ThreadContextElement
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A real preview read outlives physical named Open. No app hook, manifest provider, or process claim. */
@RunWith(AndroidJUnit4::class)
class ProPreviewOwnerTest {
    private val jobs = JobProbe()
    @Suppress("DEPRECATION")
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>(effectContext = jobs)

    @Test fun oldPreviewBytesCannotReplaceNewNamedDocument() = checkLatePreview(failRead = false)
    @Test fun oldPreviewFailureCannotClearNewNamedDocument() = checkLatePreview(failRead = true)

    // This observes existing coroutine ownership without replacing its dispatcher or Job.
    private class JobProbe : ThreadContextElement<Job?>, AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<JobProbe>
        val current = ThreadLocal<Job?>()
        val seen = ConcurrentHashMap.newKeySet<Job>()
        override fun updateThreadContext(context: CoroutineContext): Job? {
            val old = current.get()
            val job = context[Job]
            if (job != null) seen.add(job)
            current.set(job)
            return old
        }
        override fun restoreThreadContext(context: CoroutineContext, oldState: Job?) {
            current.set(oldState)
        }
        fun ownerOf(job: Job): Job = requireNotNull(seen.singleOrNull { candidate ->
            candidate !== job && candidate.children.any { it === job }
        }) { "The held ProRaster read did not expose its actual owning effect Job." }
    }

    private class HeldRead(
        val renderJob: Job,
        val ownerJob: Job,
        val stage: File,
        val descriptor: FileDescriptor,
        val stack: String
    ) {
        val calls = AtomicInteger()
        val bytes = AtomicInteger()
        val eof = AtomicInteger()
        val closes = AtomicInteger()
        val injectedFailure = AtomicBoolean()
        val terminalCause = AtomicReference<Throwable?>()
        val completed = CountDownLatch(1)
    }

    private class Hold(
        val file: File, val cache: File, val probe: JobProbe, val failRead: Boolean
    ) {
        val uri: Uri = Uri.parse("content://gz.preview.hold/old")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val claimed = AtomicBoolean()
        val receipt = AtomicReference<HeldRead?>()
        val setupFailure = AtomicReference<Throwable?>()
        val activeStreams = AtomicInteger()

        fun stream(pfd: ParcelFileDescriptor): FileInputStream {
            activeStreams.incrementAndGet()
            return object : ParcelFileDescriptor.AutoCloseInputStream(pfd) {
                private var held: HeldRead? = null
                private val closed = AtomicBoolean()

                override fun read(buffer: ByteArray): Int = read(buffer, 0, buffer.size)

                override fun read(buffer: ByteArray, offset: Int, count: Int): Int {
                    if (!claimed.get()) {
                        val frames = Thread.currentThread().stackTrace
                        // Internal Kotlin functions have a JVM module suffix (renderBoundSources$app).
                        // Keep the exact declaring class and base method; metadata and thumbnail
                        // reads must still never satisfy the held-preview precondition.
                        val actualPreview = frames.any {
                            it.className == "com.greenezone.gzphotoeditor.editor.ProRaster" &&
                                it.methodName.substringBefore('$') == "renderBoundSources"
                        } && frames.any {
                            it.className == "com.greenezone.gzphotoeditor.editor.ProMaskSource" &&
                                it.methodName == "snapshot"
                        } && frames.any {
                            it.className.startsWith("com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenKt$") &&
                                it.methodName == "invokeSuspend"
                        }
                        if (actualPreview && claimed.compareAndSet(false, true)) {
                            try {
                                val job = requireNotNull(probe.current.get())
                                val owner = probe.ownerOf(job)
                                val stage = cache.listFiles().orEmpty().single {
                                    it.name.startsWith("pro-mask-source-") && it.extension == "img"
                                }
                                held = HeldRead(job, owner, stage, pfd.fileDescriptor, frames.joinToString("\n"))
                                val read = requireNotNull(held)
                                owner.invokeOnCompletion {
                                    read.terminalCause.set(it)
                                    read.completed.countDown()
                                }
                                receipt.set(read)
                                Log.i(LOG, "entered real ProRaster preview read\n" + read.stack)
                                entered.countDown()
                            } catch (failure: Throwable) {
                                setupFailure.set(failure)
                                Log.e(LOG, "Could not establish the actual preview owner", failure)
                                throw failure
                            }
                            if (!release.await(45, TimeUnit.SECONDS)) {
                                throw IOException("The test did not release its held preview read.")
                            }
                        }
                    }
                    held?.calls?.incrementAndGet()
                    if (held != null && failRead) {
                        held?.injectedFailure?.set(true)
                        throw IOException("Controlled late old-preview read failure")
                    }
                    val result = super.read(buffer, offset, count)
                    held?.let {
                        if (result < 0) it.eof.incrementAndGet() else it.bytes.addAndGet(result)
                    }
                    return result
                }

                override fun close() {
                    if (!closed.compareAndSet(false, true)) return
                    try { super.close() }
                    finally {
                        activeStreams.decrementAndGet()
                        held?.let {
                            it.closes.incrementAndGet()
                            Log.i(LOG, "closed old preview stream; fdValid=" + it.descriptor.valid())
                        }
                    }
                }
            }
        }
    }

    // ContentResolver.wrap(ContentProvider) is public from API29. All unrelated URIs use the real resolver.
    private class Provider(val hold: Hold, val real: ContentResolver) : ContentProvider() {
        override fun onCreate() = true
        override fun getType(uri: Uri): String? = if (uri == hold.uri) "image/png" else real.getType(uri)
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?): Cursor? =
            real.query(uri, projection, selection, selectionArgs, sortOrder)
        override fun insert(uri: Uri, values: ContentValues?): Uri? = real.insert(uri, values)
        override fun update(uri: Uri, values: ContentValues?, selection: String?,
            selectionArgs: Array<out String>?): Int = real.update(uri, values, selection, selectionArgs)
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
            real.delete(uri, selection, selectionArgs)
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? =
            if (uri == hold.uri) ParcelFileDescriptor.open(hold.file, ParcelFileDescriptor.MODE_READ_ONLY)
            else real.openFileDescriptor(uri, mode)
        override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor? =
            openAssetFile(uri, mode, null)
        override fun openAssetFile(uri: Uri, mode: String, signal: CancellationSignal?): AssetFileDescriptor? {
            if (uri != hold.uri) return real.openAssetFileDescriptor(uri, mode, signal)
            require(mode == "r")
            val pfd = ParcelFileDescriptor.open(hold.file, ParcelFileDescriptor.MODE_READ_ONLY)
            return object : AssetFileDescriptor(pfd, 0, AssetFileDescriptor.UNKNOWN_LENGTH) {
                override fun createInputStream(): FileInputStream = hold.stream(pfd)
            }
        }
        override fun openTypedAssetFile(uri: Uri, mimeTypeFilter: String, opts: Bundle?,
            signal: CancellationSignal?): AssetFileDescriptor? =
            if (uri == hold.uri) openAssetFile(uri, "r", signal)
            else real.openTypedAssetFileDescriptor(uri, mimeTypeFilter, opts, signal)
    }

    private data class Snapshot(val document: ProDocument, val session: ProWorkspaceSession)

    private fun checkLatePreview(failRead: Boolean) {
        val activity = rule.activity
        val root = Files.createTempDirectory(activity.cacheDir.toPath(), "po-").toFile()
        val files = File(root, "files").apply { check(mkdir()) }
        val sourceRoot = File(activity.filesDir, "collage-package-sources-v1")
        check(sourceRoot.isDirectory || sourceRoot.mkdirs())
        val photos = Files.createTempDirectory(sourceRoot.toPath(), "po-").toFile()
        val redFile = File(photos, "red.png")
        val blueFile = File(photos, "blue.png")
        writePhoto(redFile) { _, _ -> Color.RED }
        writePhoto(blueFile) { x, y -> if (x >= EDGE / 2 && y < EDGE / 2) Color.GREEN else Color.BLUE }
        val redBytes = redFile.readBytes()
        val blueBytes = blueFile.readBytes()
        val blueUri = FileProvider.getUriForFile(activity, activity.packageName + ".nativework", blueFile)
        val hold = Hold(redFile, root, jobs, failRead)
        val wrapped = ContentResolver.wrap(Provider(hold, activity.contentResolver))
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = root
            override fun getContentResolver() = wrapped
        }
        val name = "Preview blue " + System.nanoTime().toString().takeLast(6)
        fun document(uri: Uri, bytes: ByteArray, label: String): ProDocument {
            val size = ProPixelSize(EDGE, EDGE)
            val source = ProMaskSourceRef(sha(bytes), bytes.size.toLong(), size)
            val layer = ProImageGeometry.recordImport(
                ProLayer(uri.toString(), name = label, originalIdentity = source).withNewLayerId(), size)
            return ProDocument(listOf(layer), background = ProBackground.TRANSPARENT, canvasSize = size)
                .also { assertTrue(ProMath.valid(it)) }
        }
        val old = document(hold.uri, redBytes, "Old red")
        val blue = document(blueUri, blueBytes, "Named blue")
        val mounted = mutableStateOf(true)
        val current = mutableStateOf(old)
        val session = mutableStateOf(ProWorkspaceSession(documentEstablished = true,
            entryDocument = old, resetDocument = old, panelExpanded = false))
        try {
            assertTrue(name.length <= 28)
            assertTrue(ProStore.save(context, name, blue))
            val named = requireNotNull(ProStore.loadNamed(context, name))
            assertEquals(blue, named.content.document)
            // The oracle is the stable owned PNG and exact named native source, not a second Pro render.
            val decoded = requireNotNull(BitmapFactory.decodeByteArray(blueBytes, 0, blueBytes.size))
            try {
                assertEquals(EDGE, decoded.width)
                assertEquals(EDGE, decoded.height)
                for (y in 0 until EDGE) for (x in 0 until EDGE) {
                    assertEquals(if (x >= EDGE / 2 && y < EDGE / 2) Color.GREEN else Color.BLUE,
                        decoded.getPixel(x, y))
                }
            } finally { decoded.recycle() }
            rule.setContent {
                if (mounted.value) CompositionLocalProvider(LocalContext provides context) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        ProWorkspaceScreenContent(document = current.value, onDocument = { current.value = it },
                            onBack = {}, onSwitch = {}, session = session.value, onSession = { session.value = it })
                    }
                }
            }
            rule.waitUntil(15_000) { hold.entered.count == 0L || hold.setupFailure.get() != null }
            hold.setupFailure.get()?.let { throw AssertionError("Actual preview owner setup failed", it) }
            val held = requireNotNull(hold.receipt.get())
            assertTrue(held.renderJob.isActive)
            assertTrue(held.ownerJob.isActive)
            assertTrue(held.stage.exists())
            assertTrue(held.descriptor.valid())
            rule.waitUntil(15_000) { hold.activeStreams.get() == 1 }
            val before = rule.runOnIdle { Snapshot(current.value, session.value) }
            assertEquals(old, before.document)

            // Do not bypass a disabled command or replace composition/session from the test.
            tap("Options")
            tap("Open project…", scroll = true)
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText(name, substring = false).fetchSemanticsNodes().isNotEmpty()
            }
            tap(name, scroll = true)
            rule.waitUntil(15_000) {
                current.value == named.content.document && session.value.saveTarget.savedRef == named.project
            }
            rule.waitUntil(15_000) { held.ownerJob.isCancelled && held.renderJob.isCancelled }
            assertFalse(held.ownerJob.isCompleted)
            assertEquals(0L, hold.entered.count)
            assertEquals(1L, hold.release.count)
            waitBlueCanvas()
            val accepted = rule.runOnIdle { Snapshot(current.value, session.value) }
            assertEquals(blue, accepted.document)
            assertEquals(named.project, accepted.session.saveTarget.savedRef)
            assertEquals(named.content.resetDocument, accepted.session.resetDocument)
            assertEquals(0, accepted.session.selectedLayer)
            assertEquals(before.session.history.undo.size + 1, accepted.session.history.undo.size)
            assertEquals(old, accepted.session.history.undo.last().document)
            assertTrue(accepted.session.history.redo.isEmpty())
            assertNoStaleNotice()

            Log.i(LOG, "new named document displayed; old effect canceled but still held")
            hold.release.countDown()
            rule.waitUntil(15_000) {
                held.completed.count == 0L && held.closes.get() == 1 && !held.stage.exists()
            }
            rule.waitForIdle()
            assertTrue(held.ownerJob.isCompleted)
            assertTrue(held.renderJob.isCompleted)
            assertTrue("Old preview owner must finish as canceled", held.terminalCause.get() is CancellationException)
            assertFalse(held.descriptor.valid())
            assertEquals(0, hold.activeStreams.get())
            assertEquals(1, held.calls.get())
            assertEquals(0, held.eof.get())
            assertEquals(failRead, held.injectedFailure.get())
            assertEquals(if (failRead) 0 else redBytes.size, held.bytes.get())
            // Every old completion/failure handler has now run; this is not an early pre-release snapshot.
            val after = rule.runOnIdle { Snapshot(current.value, session.value) }
            assertEquals(accepted, after)
            assertSame(accepted.document, after.document)
            assertNoStaleNotice()
            assertBlueCanvas()
            assertEquals(named, ProStore.loadNamed(context, name))
            assertArrayEquals(redBytes, redFile.readBytes())
            assertArrayEquals(blueBytes, blueFile.readBytes())
            assertTrue(root.listFiles().orEmpty().none { it.name.startsWith("pro-mask-source-") })
            Log.i(LOG, "latePreview failRead=" + failRead + " canceled=true closed=1 bytes=" + held.bytes.get() +
                " document/history/named source/current pixels retained")
        } finally {
            hold.release.countDown()
            rule.runOnIdle { mounted.value = false }
            rule.waitUntil(15_000) {
                hold.activeStreams.get() == 0 && hold.receipt.get()?.ownerJob?.isCompleted != false
            }
            rule.waitForIdle()
            ProStore.delete(context, name)
            check(photos.deleteRecursively())
            check(root.deleteRecursively())
        }
    }

    private fun tap(label: String, scroll: Boolean = false) {
        val node = rule.onNodeWithText(label, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun canvasSamples(): IntArray {
        val image = rule.onNodeWithTag("pro-canvas").assertIsDisplayed().captureToImage().toPixelMap()
        val edge = minOf(image.width, image.height)
        return listOf(-.12f to -.12f, .12f to -.12f, -.12f to .12f, .12f to .12f).map { (x, y) ->
            image[(image.width / 2f + x * edge).roundToInt(), (image.height / 2f + y * edge).roundToInt()].toArgb()
        }.toIntArray()
    }

    private fun blueMatches(pixels: IntArray): Boolean = pixels.zip(intArrayOf(Color.BLUE, Color.GREEN, Color.BLUE, Color.BLUE))
        .all { (actual, expected) -> Color.alpha(actual) == 255 &&
            kotlin.math.abs(Color.red(actual) - Color.red(expected)) <= 2 &&
            kotlin.math.abs(Color.green(actual) - Color.green(expected)) <= 2 &&
            kotlin.math.abs(Color.blue(actual) - Color.blue(expected)) <= 2 }

    private fun waitBlueCanvas() = rule.waitUntil(15_000) { blueMatches(canvasSamples()) }
    private fun assertBlueCanvas() {
        val actual = canvasSamples()
        assertTrue("Current owned blue/green source was not retained: " + actual.joinToString(), blueMatches(actual))
    }

    private fun assertNoStaleNotice() {
        for (text in listOf("This linked original", "Source for image layer", "Preview failed:",
            "Preview has too many pixels", "Controlled late old-preview")) {
            rule.onAllNodesWithText(text, substring = true).assertCountEquals(0)
        }
    }

    private fun writePhoto(file: File, pixel: (Int, Int) -> Int) {
        val image = Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888)
        try {
            for (y in 0 until EDGE) for (x in 0 until EDGE) image.setPixel(x, y, pixel(x, y))
            file.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { image.recycle() }
    }
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private companion object {
        const val EDGE = 64
        const val LOG = "ProPreviewOwner"
    }
}
