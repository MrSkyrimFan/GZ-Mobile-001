package com.greenezone.gzphotoeditor

import android.app.Activity
import android.app.ActivityManager
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.greenezone.gzphotoeditor.editor.CollageAspect
import com.greenezone.gzphotoeditor.editor.CollageBackground
import com.greenezone.gzphotoeditor.editor.CollageCellMode
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollageMath
import com.greenezone.gzphotoeditor.editor.CollageTemplate
import com.greenezone.gzphotoeditor.editor.CollageLayout
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageQuality
import com.greenezone.gzphotoeditor.editor.CollageSourceSnapshots
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.GeometryMath
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PrivacyEdit
import com.greenezone.gzphotoeditor.editor.PrivacyKind
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ShapeOverlay
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreen
import com.greenezone.gzphotoeditor.ui.EditTab
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.math.abs
import kotlin.math.sqrt

@RunWith(AndroidJUnit4::class)
class CollageExportUiTest {
    @get:Rule val rule = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver
    private val journal = PendingExportJournal(context.filesDir)
    private val temporaryMedia = mutableListOf<Uri>()

    private fun document(name: String, mime: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        return requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
            .also { temporaryMedia.add(it) }
    }

    @After fun removeTestMedia() {
        journal.read(ExportWorkspace.COLLAGE)?.let { journal.discard(it) }
        temporaryMedia.forEach { resolver.delete(it, null, null) }
    }

    private fun source(index: Int, color: Int): Uri {
        val uri = document("gz-collage-$index.png", "image/png")
        val image = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        try {
            image.eraseColor(color)
            requireNotNull(resolver.openOutputStream(uri, "wt")).use {
                assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { image.recycle() }
        return uri
    }

    private fun chooseDestination(
        destination: Uri, format: ImageExportFormat, cancelFirst: Boolean = false, replacement: Uri? = null,
        onReplacementLaunch: () -> Unit = {}
    ) =
        object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                private var launches = 0

                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
                    if (contract is ActivityResultContracts.PickVisualMedia) {
                        val source = requireNotNull(replacement)
                        onReplacementLaunch()
                        dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(source))
                        return
                    }
                    check(contract is ActivityResultContracts.StartActivityForResult && input is Intent)
                    assertEquals(Intent.ACTION_CREATE_DOCUMENT, input.action)
                    assertEquals(format.mime, input.type)
                    launches++
                    if (cancelFirst && launches == 1) dispatchResult(requestCode, Activity.RESULT_CANCELED, null)
                    else dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(destination))
                }
            }
        }

    private fun verifyExport(format: ImageExportFormat, columns: Int, rows: Int) {
        val colors = List(columns * rows) { i -> Color.rgb((23 + i * 11) % 256,
            (37 + i * 29) % 256, (181 + i * 13) % 256) }
        val photos = colors.mapIndexed { i, color ->
            val edits = if (i == 0) EditDocument(privacy = listOf(PrivacyEdit(
                kind = PrivacyKind.BLACK_BAR, width = .5f, height = .5f))) else EditDocument()
            CollagePhoto(source(i, color).toString(), edits)
        }
        val collage = CollageDocument(photos, CollageLayout(quality = CollageQuality.STANDARD))
        val destination = document("gz-collage-export.${format.extension}", format.mime)
        val readableBefore = runCatching { resolver.openInputStream(destination)?.use { true } == true }
            .getOrDefault(false)
        val chooser = chooseDestination(destination, format)
        rule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides chooser) {
                CollageWorkspaceScreen(collage, {}, {})
            }
        }
        rule.onNodeWithText("Options").performClick()
        rule.onNodeWithText("Export image…").performClick()
        if (format == ImageExportFormat.PNG) {
            rule.onNodeWithText("JPEG · JPG  ▾").performClick()
            rule.onNodeWithText("PNG · Lossless").performClick()
        }
        rule.onNodeWithText("Save " + format.extension.uppercase()).performClick()
        rule.waitUntil(30_000) {
            rule.onAllNodesWithText("Collage saved", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertNull(journal.read(ExportWorkspace.COLLAGE))
        val actualBytes = requireNotNull(resolver.openInputStream(destination)).use { it.readBytes() }
        val digest = MessageDigest.getInstance("SHA-256").digest(actualBytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        Log.i("GzCollageDestinationProof", "format=${format.extension} tiles=${colors.size} " +
            "readableBefore=$readableBefore verifiedBytes=${actualBytes.size} sha256=$digest")
        val info = BitmapFactory.Options()
        val output = requireNotNull(BitmapFactory.decodeByteArray(actualBytes, 0, actualBytes.size, info))
        try {
            assertEquals(format.mime, info.outMimeType)
            assertEquals(output.width, output.height)
            assertTrue("Expected full export, not the 960px preview", output.width in 961..1600)
            val tolerance = if (format == ImageExportFormat.JPEG) 4 else 0
            for (i in colors.indices) {
                val cx = ((i % columns + .5f) * output.width / columns).toInt()
                val cy = ((i / columns + .5f) * output.height / rows).toInt()
                val actual = output.getPixel(cx, cy)
                val expected = if (i == 0) Color.BLACK else colors[i]
                assertTrue("Tile $i in $format: expected $expected, got $actual",
                    abs(Color.red(expected) - Color.red(actual)) <= tolerance &&
                    abs(Color.green(expected) - Color.green(actual)) <= tolerance &&
                    abs(Color.blue(expected) - Color.blue(actual)) <= tolerance)
            }
        } finally { output.recycle() }
        val original = requireNotNull(resolver.openInputStream(Uri.parse(photos[0].uri))).use {
            requireNotNull(BitmapFactory.decodeStream(it))
        }
        try {
            assertEquals(colors[0], original.getPixel(original.width / 2, original.height / 2))
        } finally { original.recycle() }
    }

    @Test fun missingTilePreservesExistingCollageDestination() {
        val missing = document("gz-invalid-tile.png", "image/png")
        val photos = listOf(CollagePhoto(source(0, Color.BLUE).toString()), CollagePhoto(missing.toString()))
        val destination = source(7, Color.MAGENTA)
        val before = resolver.openInputStream(destination)!!.use { it.readBytes() }
        val chooser = chooseDestination(destination, ImageExportFormat.JPEG)
        rule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides chooser) {
                CollageWorkspaceScreen(CollageDocument(photos), {}, {})
            }
        }
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText("Photo 2 is inaccessible", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("Options").performClick()
        rule.onNodeWithText("Export image…").performClick()
        rule.onNodeWithText("Save JPG").performClick()
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText("Export failed", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertArrayEquals(before, resolver.openInputStream(destination)!!.use { it.readBytes() })
    }

    @Test fun verifiedPreviewReusesExactBytesWhileAFreshRenderRejectsProviderMutation() {
        val original = source(0, Color.RED)
        val fixture = read(original)
        val tile = verifiedTile(original, fixture)
        val collage = CollageDocument(listOf(tile, tile.copy(id = java.util.UUID.randomUUID().toString())))
        runBlocking {
            CollageSourceSnapshots(context).use { preview ->
                val before = preview.render(collage, 128, 128, preview = true) {}
                try { assertEquals(Color.RED, before.getPixel(32, 64)) } finally { before.recycle() }
                rewrite(original, read(source(1, Color.BLUE)))
                val changedLayout = collage.copy(layout = collage.layout.copy(gap = .06f))
                val after = preview.render(changedLayout, 128, 128, preview = true) {}
                try {
                    assertEquals(Color.RED, after.getPixel(32, 64))
                    assertEquals(Color.RED, after.getPixel(96, 64))
                } finally { after.recycle() }
                CollageSourceSnapshots(context).use { fresh ->
                    try {
                        fresh.render(changedLayout, 128, 128, preview = true) {}.recycle()
                        fail("Fresh rendering accepted a changed provider file")
                    } catch (missing: com.greenezone.gzphotoeditor.editor.CollageRaster.MissingPhoto) {
                        assertEquals(0, missing.position)
                    }
                }
            }
        }
        assertEquals(Color.BLUE, requireNotNull(resolver.openInputStream(original)).use { input ->
            val bitmap = requireNotNull(BitmapFactory.decodeStream(input))
            try { bitmap.getPixel(16, 16) } finally { bitmap.recycle() }
        })
    }

    @Test fun verifiedExportRejectsLiveProviderReplacementAndRetriesWithTheOriginal() {
        val original = source(0, Color.RED)
        val fixture = read(original)
        val sibling = source(1, Color.GREEN)
        val siblingBytes = read(sibling)
        val mutator = source(2, Color.BLUE)
        val destination = source(7, Color.MAGENTA)
        val prior = read(destination)
        val chooser = chooseDestination(destination, ImageExportFormat.PNG)
        val collage = CollageDocument(listOf(verifiedTile(original, fixture), verifiedTile(sibling, siblingBytes)))
        rule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides chooser) {
                CollageWorkspaceScreen(collage, {}, {})
            }
        }
        rule.waitUntil(15_000) {
            rule.onAllNodesWithContentDescription("Photo collage preview").fetchSemanticsNodes().isNotEmpty()
        }
        rewrite(original, read(mutator))
        rule.onNodeWithText("Options").performClick()
        rule.onNodeWithText("Export image…").performClick()
        rule.onNodeWithText("JPEG · JPG  ▾").performClick()
        rule.onNodeWithText("PNG · Lossless").performClick()
        rule.onNodeWithText("Save PNG").performClick()
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText("Retry export").fetchSemanticsNodes().isNotEmpty()
        }
        assertNotNull(journal.read(ExportWorkspace.COLLAGE))
        assertArrayEquals(prior, read(destination))
        assertArrayEquals(siblingBytes, read(sibling))
        rule.onNode(hasText("Retry export keeps the saved settings. To change size or quality, " +
            "choose Discard request and start a new export.", substring = true) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()

        rewrite(original, fixture)
        rule.onNodeWithText("Retry export").performClick()
        rule.waitUntil(30_000) {
            rule.onAllNodesWithText("Collage saved", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        val bitmap = requireNotNull(resolver.openInputStream(destination)).use {
            requireNotNull(BitmapFactory.decodeStream(it))
        }
        try {
            assertEquals(Color.RED, bitmap.getPixel(bitmap.width / 4, bitmap.height / 2))
            assertEquals(Color.GREEN, bitmap.getPixel(bitmap.width * 3 / 4, bitmap.height / 2))
        } finally { bitmap.recycle() }
        assertNull(journal.read(ExportWorkspace.COLLAGE))
        assertArrayEquals(fixture, read(original))
        assertArrayEquals(siblingBytes, read(sibling))
    }

    private fun read(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun rewrite(uri: Uri, data: ByteArray) {
        requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(data) }
    }

    private fun verifiedTile(uri: Uri, bytes: ByteArray): CollagePhoto {
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        return CollagePhoto(uri.toString(), sourceIdentity = ProMaskSourceRef(sha, bytes.size.toLong(), ProPixelSize(32, 32)))
    }

    @Test fun cancelingCollagePickerKeepsDestinationAndAllowsAnotherExport() {
        val photos = listOf(CollagePhoto(source(0, Color.BLUE).toString()),
            CollagePhoto(source(1, Color.GREEN).toString()))
        val destination = source(7, Color.MAGENTA)
        val before = resolver.openInputStream(destination)!!.use { it.readBytes() }
        val chooser = chooseDestination(destination, ImageExportFormat.PNG, cancelFirst = true)
        rule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides chooser) {
                CollageWorkspaceScreen(CollageDocument(photos), {}, {})
            }
        }
        rule.onNodeWithText("Options").performClick()
        rule.onNodeWithText("Export image…").performClick()
        rule.onNodeWithText("JPEG · JPG  ▾").performClick()
        rule.onNodeWithText("PNG · Lossless").performClick()
        rule.onNodeWithText("Save PNG").performClick()
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText("Collage export canceled").fetchSemanticsNodes().isNotEmpty()
        }
        assertArrayEquals(before, resolver.openInputStream(destination)!!.use { it.readBytes() })
        assertNull(journal.read(ExportWorkspace.COLLAGE))

        rule.onNodeWithText("Options").performClick()
        rule.onNodeWithText("Export image…").performClick()
        rule.onNodeWithText("Save PNG").performClick()
        rule.waitUntil(30_000) {
            rule.onAllNodesWithText("Collage saved", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        val output = requireNotNull(resolver.openInputStream(destination)).use {
            requireNotNull(BitmapFactory.decodeStream(it))
        }
        try {
            assertTrue(output.width > 32)
        } finally { output.recycle() }
        assertNull(journal.read(ExportWorkspace.COLLAGE))
    }

    @Test fun sevenActualLayoutsAndFrameControlsReachAnOrientedTransparentPng() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "collage-inline-margin-reset-").toFile()
        val ownedMedia = mutableListOf<Uri>()
        val mounted = mutableStateOf(true)
        val lifetime = Job()
        var ownedView: ComposeView? = null
        var ownedRecomposer: Recomposer? = null
        var settled = false
        Closeable {
            try {
                check(Looper.myLooper() != Looper.getMainLooper())
                rule.runOnUiThread {
                    mounted.value = false
                    try {
                        ownedView?.let { view ->
                            (view.parent as? ViewGroup)?.removeView(view)
                            view.disposeComposition()
                            check(!view.isAttachedToWindow) { "Collage fixture view is still attached." }
                        }
                    } finally {
                        try { ownedRecomposer?.cancel() }
                        finally { lifetime.cancel() }
                    }
                }
                // The preview and export coroutines await their provider work inside this lifetime.
                runBlocking {
                    withTimeout(15_000) {
                        ownedRecomposer?.join()
                        lifetime.join()
                    }
                }
            } catch (failure: Throwable) {
                throw IOException("Collage fixture shutdown is unverified. Keeping $folder and $ownedMedia.", failure)
            }
            if (settled || ownedView == null) {
                var cleanupFailure: Throwable? = null
                fun clean(action: () -> Unit) {
                    try { action() }
                    catch (failure: Throwable) {
                        val first = cleanupFailure
                        if (first == null) cleanupFailure = failure
                        else if (first !== failure) first.addSuppressed(failure)
                    }
                }
                ownedMedia.forEach { uri ->
                    clean { check(resolver.delete(uri, null, null) == 1) { "Could not remove $uri." } }
                }
                clean { check(folder.deleteRecursively()) { "Could not remove $folder." } }
                cleanupFailure?.let { throw it }
            } else {
                Log.w("CollageMarginReset", "Preserving unsettled fixture $folder with its test-owned media $ownedMedia")
            }
        }.use {
            val activity = rule.runOnUiThread {
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<ComponentActivity>().single()
            }
            val storage = object : ContextWrapper(activity) {
                private val files = File(folder, "files").apply { check(mkdir()) }
                override fun getFilesDir() = files
                override fun getCacheDir() = folder
            }
            fun allocatePng(name: String): Uri = document(name, "image/png").also { uri ->
                ownedMedia += uri
                check(temporaryMedia.remove(uri))
            }
            fun mediaBytes(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
            fun solidPng(name: String, color: Int): Uri {
                val uri = allocatePng(name)
                val image = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
                try {
                    image.eraseColor(color)
                    requireNotNull(resolver.openOutputStream(uri, "wt")).use {
                        assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                } finally { image.recycle() }
                return uri
            }
            val striped = allocatePng("gz-collage-oriented.png")
            val strip = Bitmap.createBitmap(48, 24, Bitmap.Config.ARGB_8888)
            try {
                val pixels = IntArray(48 * 24) { i ->
                    if (i / 48 < 12) Color.RED else Color.argb(128, 0, 200, 0)
                }
                strip.setPixels(pixels, 0, 48, 0, 0, 48, 24)
                requireNotNull(resolver.openOutputStream(striped, "wt")).use {
                    check(strip.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { strip.recycle() }
            val originals = listOf(striped, solidPng("gz-collage-1.png", Color.BLUE),
                solidPng("gz-collage-2.png", Color.YELLOW))
            val originalBytes = originals.map(::mediaBytes)
            fun assertOriginals() {
                originals.forEachIndexed { index, uri -> assertArrayEquals(originalBytes[index], mediaBytes(uri)) }
            }
            val photos = originals.mapIndexed { index, uri ->
                CollagePhoto(uri.toString(), EditDocument(quarterTurns = if (index == 0) 1 else 0))
            }

            class ExportAttempt(val destination: Uri, val sentinel: ByteArray) {
                var launches = 0
            }
            var activeAttempt: ExportAttempt? = null
            val picker = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(
                        requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
                        options: ActivityOptionsCompat?
                    ) {
                        check(contract is ActivityResultContracts.StartActivityForResult && input is Intent)
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, input.action)
                        assertEquals(ImageExportFormat.PNG.mime, input.type)
                        val attempt = checkNotNull(activeAttempt)
                        check(++attempt.launches == 1) { "More than one picker launch for ${attempt.destination}." }
                        dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(attempt.destination))
                    }
                }
            }
            val initial = CollageDocument(photos, CollageLayout(quality = CollageQuality.STANDARD))
            var observed = initial
            var applied: CollageDocument? = null
            val frameReady = CountDownLatch(1)
            val ownedMainFrame = AtomicBoolean(false)
            rule.runOnUiThread {
                check(mounted.value && ownedView == null)
                check(ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .any { it === activity }) { "The Collage fixture Activity is no longer resumed." }
                val view = ComposeView(activity)
                ownedView = view
                val recomposer = view.createLifecycleAwareWindowRecomposer(
                    coroutineContext = lifetime,
                    lifecycle = activity.lifecycle
                )
                ownedRecomposer = recomposer
                view.setParentCompositionContext(recomposer)
                view.setContent {
                    if (mounted.value) {
                        LaunchedEffect(view) {
                            val effect = currentCoroutineContext()[Job]
                            val ownedEffect = lifetime.children.any { parent ->
                                parent.children.any { it === effect }
                            }
                            withFrameNanos {
                                ownedMainFrame.set(ownedEffect && view.isAttachedToWindow &&
                                    Looper.myLooper() == Looper.getMainLooper())
                                frameReady.countDown()
                            }
                        }
                        var doc by remember { mutableStateOf(initial) }
                        val renderedDocument = doc
                        CompositionLocalProvider(
                            LocalContext provides storage,
                            LocalActivityResultRegistryOwner provides picker
                        ) {
                            CollageWorkspaceScreen(renderedDocument, { doc = it; observed = it }, {})
                            SideEffect { applied = renderedDocument }
                        }
                    }
                }
                activity.setContentView(view)
            }
            assertTrue("The Collage fixture did not deliver an Android frame.",
                frameReady.await(15, TimeUnit.SECONDS))
            assertTrue("Collage did not compose under the owned main-thread lifetime.", ownedMainFrame.get())
            val mountView = checkNotNull(ownedView)
            val mountRecomposer = checkNotNull(ownedRecomposer)
            val mountWindow = rule.runOnUiThread { checkNotNull(mountView.windowToken) }

            fun assertSameMount() {
                check(mounted.value && lifetime.isActive && ownedView === mountView &&
                    ownedRecomposer === mountRecomposer && mountView.isAttachedToWindow &&
                    mountView.windowToken == mountWindow && mountView.rootView === activity.window.decorView) {
                    "The original Collage fixture mount is unavailable."
                }
            }

            fun remaining(deadline: Long): Long = (deadline - SystemClock.elapsedRealtime()).also {
                check(it > 0) { "The Collage fixture deadline expired." }
            }

            fun awaitOwnedComposition(deadline: Long) {
                check(Looper.myLooper() != Looper.getMainLooper())
                rule.runOnUiThread {
                    assertSameMount()
                    Snapshot.sendApplyNotifications()
                }
                runBlocking { withTimeout(remaining(deadline)) { mountRecomposer.awaitIdle() } }
                rule.runOnUiThread { assertSameMount() }
                remaining(deadline)
            }

            fun waitMounted(label: String, condition: () -> Boolean) {
                val deadline = SystemClock.elapsedRealtime() + 15_000L
                rule.waitUntil(label, remaining(deadline)) {
                    if (condition()) true
                    else {
                        awaitOwnedComposition(deadline)
                        condition()
                    }
                }
            }

            fun matchesApplied(matches: (CollageDocument) -> Boolean): Boolean =
                rule.runOnUiThread { applied?.let(matches) == true }

            fun hasOne(matcher: androidx.compose.ui.test.SemanticsMatcher): Boolean =
                rule.onAllNodes(matcher).fetchSemanticsNodes().size == 1

            fun chipMatcher(tag: String, label: String) =
                hasText(label, substring = false) and hasAnyAncestor(hasTestTag(tag))

            fun selectedChip(tag: String, label: String) =
                hasOne(chipMatcher(tag, label) and isSelected() and isEnabled())

            fun chip(tag: String, label: String): androidx.compose.ui.test.SemanticsNodeInteraction {
                waitMounted("$tag is mounted") { hasOne(hasTestTag(tag)) }
                rule.onNodeWithTag(tag).performScrollToNode(hasText(label, substring = false))
                val match = chipMatcher(tag, label) and isEnabled()
                waitMounted("$label is enabled in $tag") { hasOne(match) }
                return rule.onNode(match).assertIsDisplayed().assertIsEnabled()
            }

            fun choose(tag: String, label: String, matches: (CollageDocument) -> Boolean = { true }) {
                chip(tag, label).performClick()
                val sectionRow = if (tag == "collage-sections") when (label) {
                    "Aspect" -> "collage-aspects"
                    "Spacing" -> "collage-frame-controls"
                    "Style" -> "collage-backgrounds"
                    "Photos" -> "collage-photos"
                    else -> error("Unexpected Collage fixture section $label")
                } else null
                waitMounted("$label is selected and applied") {
                    selectedChip(tag, label) && (sectionRow == null || hasOne(hasTestTag(sectionRow))) &&
                        matchesApplied(matches)
                }
            }

            fun button(label: String): androidx.compose.ui.test.SemanticsNodeInteraction {
                val match = hasText(label, substring = false) and isEnabled()
                waitMounted("$label is enabled") { hasOne(match) }
                return rule.onNode(match)
            }

            fun exportPng(name: String, sentinel: ByteArray, chooseFormat: Boolean = false): Bitmap {
                val destination = allocatePng(name)
                val attempt = ExportAttempt(destination, sentinel)
                requireNotNull(resolver.openOutputStream(destination, "wt")).use { it.write(attempt.sentinel) }
                assertArrayEquals(attempt.sentinel, mediaBytes(destination))
                button("Options").performClick()
                button("Export image…").performClick()
                if (chooseFormat) {
                    button("JPEG · JPG  ▾").performClick()
                    button("PNG · Lossless").performClick()
                }
                val save = button("Save PNG").assertIsDisplayed()
                rule.runOnUiThread {
                    assertSameMount()
                    check(activeAttempt == null)
                    activeAttempt = attempt
                }
                val deadline = SystemClock.elapsedRealtime() + 30_000L
                save.performClick()
                val success = hasText("Collage saved • 900 × 1600 • No watermark", substring = false)
                val enabledUndo = androidx.compose.ui.test.hasContentDescription("Undo", substring = false) and isEnabled()
                rule.waitUntil("This PNG export completes within its dispatch deadline", remaining(deadline)) {
                    val launched = rule.runOnUiThread {
                        assertSameMount()
                        assertSame(attempt, activeAttempt)
                        attempt.launches == 1
                    }
                    if (!launched || requireNotNull(resolver.openFileDescriptor(destination, "r"))
                            .use { it.statSize } <= attempt.sentinel.size) {
                        false
                    } else {
                        // The writer updates the current busy notice before this destination can grow.
                        awaitOwnedComposition(deadline)
                        hasOne(success) && hasOne(enabledUndo)
                    }
                }
                rule.runOnUiThread {
                    assertSameMount()
                    assertSame(attempt, activeAttempt)
                    assertEquals(1, attempt.launches)
                    activeAttempt = null
                }
                remaining(deadline)

                val journalFile = File(storage.filesDir, "pending-exports/COLLAGE.json")
                for (publication in listOf("", ".save-pending", ".save-previous")) {
                    for (atomic in listOf("", ".bak", ".new")) {
                        val path = File(journalFile.path + publication + atomic)
                        assertTrue("Completed export left $path",
                            Files.notExists(path.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
                    }
                }

                val bytes = mediaBytes(destination)
                val signature = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
                val end = byteArrayOf(0, 0, 0, 0, 0x49, 0x45, 0x4e, 0x44, 0xae.toByte(), 0x42, 0x60, 0x82.toByte())
                assertTrue(bytes.size > signature.size + end.size)
                assertArrayEquals(signature, bytes.copyOfRange(0, signature.size))
                assertArrayEquals(end, bytes.copyOfRange(bytes.size - end.size, bytes.size))
                val info = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
                val png = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, info))
                try {
                    assertEquals("image/png", info.outMimeType)
                    assertEquals(900, png.width)
                    assertEquals(1600, png.height)
                    return png
                } catch (failure: Throwable) {
                    png.recycle()
                    throw failure
                }
            }

            fun waitTemplate(template: CollageTemplate) {
                chip("collage-layouts", template.label)
                waitMounted("${template.label} is selected and applied") {
                    selectedChip("collage-layouts", template.label) && matchesApplied {
                        it.layout.template == template && it.photos == photos
                    }
                }
            }
            CollageTemplate.entries.forEach { layout ->
                choose("collage-layouts", layout.label) { it.layout.template == layout && it.photos == photos }
                val chosen = rule.runOnIdle { observed }
                assertEquals(layout, chosen.layout.template)
                assertEquals(photos, chosen.photos)
            }
            rule.onNodeWithContentDescription("Undo").performClick()
            waitTemplate(CollageTemplate.MAGAZINE)
            assertEquals(CollageTemplate.MAGAZINE, rule.runOnIdle { observed.layout.template })
            rule.onNodeWithContentDescription("Redo").performClick()
            waitTemplate(CollageTemplate.MOSAIC)
            assertEquals(CollageTemplate.MOSAIC, rule.runOnIdle { observed.layout.template })
            choose("collage-layouts", CollageTemplate.STACKED.label) {
                it.layout.template == CollageTemplate.STACKED && it.photos == photos
            }
            choose("collage-sections", "Aspect")
            choose("collage-aspects", CollageAspect.STORY.label) { it.layout.aspect == CollageAspect.STORY }
            choose("collage-sections", "Spacing")
            fun progress(label: String): Float? {
                val match = androidx.compose.ui.test.hasContentDescription("Adjust $label", substring = false) and
                    hasAnyAncestor(hasTestTag("collage-controls-dock")) and isEnabled()
                return rule.onAllNodes(match).fetchSemanticsNodes().singleOrNull()
                    ?.config?.get(androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo)?.current
            }
            fun adjust(label: String, range: ClosedFloatingPointRange<Float>, value: (CollageLayout) -> Float) {
                choose("collage-frame-controls", label)
                waitMounted("The $label slider is enabled") { progress(label) != null }
                rule.onNodeWithContentDescription("Adjust " + label).performTouchInput {
                    swipe(Offset(width * .3f, height * .5f), Offset(width * .75f, height * .5f))
                }
                waitMounted("The $label adjustment is rendered and applied") {
                    val displayed = progress(label)
                    displayed != null && displayed in range && matchesApplied { value(it.layout) == displayed }
                }
            }
            adjust("Spacing", 0.045f..0.08f) { it.gap }
            adjust("Outside margin", 0.055f..0.10f) { it.margin }
            adjust("Corner roundness", 0.055f..0.10f) { it.cornerRadius }
            adjust("Border width", 0.014f..0.025f) { it.border }
            val geometry = rule.runOnIdle { observed.layout }
            assertTrue(geometry.gap in 0.045f..0.08f)
            assertTrue(geometry.margin in 0.055f..0.10f)
            assertTrue(geometry.cornerRadius in 0.055f..0.10f)
            assertTrue(geometry.border in 0.014f..0.025f)
            choose("collage-sections", "Style")
            choose("collage-backgrounds", CollageBackground.TRANSPARENT.label) {
                it.layout.background == CollageBackground.TRANSPARENT
            }
            val dockTag = "collage-controls-dock"
            choose(dockTag, CollageCellMode.FIT.label) { it.layout.cellMode == CollageCellMode.FIT }
            assertEquals(CollageCellMode.FIT, rule.runOnIdle { observed.layout.cellMode })
            choose(dockTag, CollageCellMode.FILL.label) { it.layout.cellMode == CollageCellMode.FILL }
            assertEquals(CollageCellMode.FILL, rule.runOnIdle { observed.layout.cellMode })
            choose(dockTag, CollageCellMode.FIT.label) { it.layout.cellMode == CollageCellMode.FIT }
            val final = rule.runOnIdle { observed }
            assertEquals(geometry.copy(background = CollageBackground.TRANSPARENT, cellMode = CollageCellMode.FIT), final.layout)
            assertEquals(photos, final.photos)
            waitMounted("The complete baseline is applied") { matchesApplied { it == final } }
            val png = exportPng("gz-collage-layout-proof.png", byteArrayOf(11, 21, 31), chooseFormat = true)
            try {
                assertEquals(900, png.width)
                assertEquals(1600, png.height)
                assertEquals(0, Color.alpha(png.getPixel(0, 0)))
                val cells = CollageMath.innerFrames(3, final.layout)
                val first = cells.first()
                val middle = cells[1]
                val cy = ((first.top + first.bottom) * png.height / 2).toInt()
                val stripeOffset = ((first.bottom - first.top) * png.height / 8).toInt()
                val left = png.getPixel(png.width / 2 - stripeOffset, cy)
                assertEquals(128, Color.alpha(left))
                assertTrue(Color.green(left) in 197..203)
                assertEquals(Color.RED, png.getPixel(png.width / 2 + stripeOffset, cy))
                assertEquals(0, Color.alpha(png.getPixel(png.width / 4, cy)))
                val firstGap = ((first.bottom + middle.top) * png.height / 2).toInt()
                assertEquals(0, Color.alpha(png.getPixel(png.width / 2, firstGap)))
                val borderX = kotlin.math.ceil(middle.left * png.width).toInt()
                val borderY = ((middle.top + middle.bottom) * png.height / 2).toInt()
                assertTrue(Color.alpha(png.getPixel(borderX, borderY)) in 112..144)
                val nearCorner = png.getPixel(
                    (middle.left * png.width).toInt() + 9, (middle.top * png.height).toInt() + 9
                )
                assertEquals(0, Color.alpha(nearCorner))
                assertEquals(Color.BLUE, png.getPixel(png.width / 2, borderY))
                assertEquals(0, Color.alpha(png.getPixel(4, 800)))
                assertEquals(Color.BLUE, png.getPixel(450, 800))
                assertOriginals()

                choose("collage-sections", "Photos")
                val photoTwo = chip("collage-photos", "Photo 2").assertIsDisplayed().assertIsEnabled()
                photoTwo.performTouchInput { click(center) }
                val selectedId = final.photos[1].id
                waitMounted("The baseline and selected Photo 2 are applied") {
                    selectedChip("collage-photos", "Photo 2") &&
                        matchesApplied { it == final && it.photos[1].id == selectedId }
                }
                photoTwo.assertIsSelected()
                val baseline = rule.runOnIdle { observed }
                assertEquals(final, baseline)
                assertEquals(selectedId, baseline.photos[1].id)

                fun assertParentAndSelection(expected: CollageDocument) {
                    waitMounted("The exact parent document is applied") {
                        matchesApplied { it == expected && it.photos[1].id == selectedId }
                    }
                    choose("collage-sections", "Photos")
                    val selectedPhoto = chip("collage-photos", "Photo 2")
                    waitMounted("The same Photo 2 remains selected") {
                        selectedChip("collage-photos", "Photo 2") &&
                            matchesApplied { it == expected && it.photos[1].id == selectedId }
                    }
                    selectedPhoto.assertIsSelected()
                    rule.runOnIdle {
                        assertEquals(expected, observed)
                        assertEquals(selectedId, observed.photos[1].id)
                    }
                }

                choose("collage-sections", "Spacing")
                choose("collage-frame-controls", "Outside margin") { it == baseline }
                waitMounted("The selected Outside margin slider shows the baseline value") {
                    selectedChip("collage-frame-controls", "Outside margin") &&
                        progress("Outside margin") == baseline.layout.margin && baseline.layout.margin > 0f
                }
                val marginLabel = "Adjust Outside margin"
                rule.onNodeWithTag(dockTag).performScrollToNode(
                    androidx.compose.ui.test.hasContentDescription(marginLabel, substring = false)
                )
                val margin = rule.onNodeWithContentDescription(marginLabel, substring = false)
                    .assertIsDisplayed().assertIsEnabled().fetchSemanticsNode()
                val progress = margin.config[androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo]
                assertEquals(baseline.layout.margin, progress.current, 0f)
                assertTrue(progress.current > 0f)
                val reset = hasText("Reset", substring = false)
                rule.onNodeWithTag(dockTag).performScrollToNode(reset)
                rule.onNode(reset and hasAnyAncestor(hasTestTag(dockTag)))
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }

                val zeroMargin = baseline.copy(layout = baseline.layout.copy(margin = 0f))
                assertParentAndSelection(zeroMargin)
                val zero = exportPng("gz-collage-margin-reset.png", byteArrayOf(12, 22, 32))
                try {
                    assertTrue(Color.alpha(zero.getPixel(4, 800)) in 112..144)
                    assertEquals(png.getPixel(450, 800), zero.getPixel(450, 800))
                } finally { zero.recycle() }
                assertParentAndSelection(zeroMargin)
                assertOriginals()

                rule.onNodeWithContentDescription("Undo", substring = false)
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                assertParentAndSelection(baseline)
                val undone = exportPng("gz-collage-margin-undo.png", byteArrayOf(13, 23, 33))
                try {
                    assertTrue("Undo export must restore every baseline pixel", png.sameAs(undone))
                } finally { undone.recycle() }
                assertParentAndSelection(baseline)
                assertOriginals()
            } finally { png.recycle() }
            settled = true
        }
    }

    @Test fun mountedStyleReopensExactFramesAndExportsIndependentFitAndFillPixels() {
        fun ownedPng(role: String): Uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-collage-style-$role-${UUID.randomUUID()}.png")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            })).also { temporaryMedia += it }

        fun bytes(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

        fun photo(role: String, width: Int, height: Int, color: (column: Int) -> Int): Pair<CollagePhoto, ByteArray> {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val png = try {
                bitmap.setPixels(IntArray(width * height) { color(it % width) }, 0, width, 0, 0, width, height)
                ByteArrayOutputStream().use {
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                    it.toByteArray()
                }
            } finally { bitmap.recycle() }
            val uri = ownedPng(role)
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(png) }
            assertArrayEquals(png, bytes(uri))
            val identity = ProMaskSourceRef(NamedProjectIdentity.version(png), png.size.toLong(), ProPixelSize(width, height))
            return CollagePhoto(uri.toString(), sourceIdentity = identity) to png
        }

        val striped = photo("stripes", 96, 32) { column ->
            when (column) {
                in 0..23 -> Color.RED
                in 24..71 -> Color.GREEN
                else -> Color.BLUE
            }
        }
        val solid = photo("solid", 36, 36) { Color.MAGENTA }
        val originals = listOf(striped, solid)
        val initial = CollageDocument(originals.map { it.first }, CollageLayout(quality = CollageQuality.STANDARD))
        val sentinel = byteArrayOf(23, 34, 45)
        fun destination(role: String): Uri = ownedPng(role).also { uri ->
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(sentinel) }
            assertArrayEquals(sentinel, bytes(uri))
        }
        val fitDestination = destination("fit")
        val fillDestination = destination("fill")
        val picker = mutableStateOf(chooseDestination(fitDestination, ImageExportFormat.PNG))
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "collage-style-").toFile()
        val mounted = mutableStateOf(true)
        val epoch = mutableIntStateOf(0)
        var observed = initial
        var contentSet = false
        Closeable { check(folder.deleteRecursively()) { "Could not remove isolated Collage style work." } }.use {
            val storage = object : ContextWrapper(context) {
                private val files = File(folder, "files").apply { check(mkdir()) }
                override fun getFilesDir() = files
                override fun getCacheDir() = folder
            }
            val exportJournal = PendingExportJournal(storage.filesDir)
            Closeable {
                if (contentSet) {
                    rule.runOnIdle { mounted.value = false }
                    rule.waitForIdle()
                }
            }.use {
                rule.setContent {
                    if (mounted.value) key(epoch.intValue) {
                        var current by remember { mutableStateOf(if (epoch.intValue == 0) initial else CollageDocument()) }
                        CompositionLocalProvider(LocalContext provides storage,
                            LocalActivityResultRegistryOwner provides picker.value) {
                            CollageWorkspaceScreen(current, { current = it; observed = it }, {})
                        }
                    }
                }
                contentSet = true

                fun choose(tag: String, label: String) {
                    val match = hasText(label, substring = false)
                    rule.onNodeWithTag(tag).performScrollToNode(match)
                    rule.onNode(match and hasAnyAncestor(hasTestTag(tag))).performClick()
                }
                fun option(label: String) {
                    rule.onNodeWithText("Options", substring = false).performClick()
                    rule.onNodeWithText(label, substring = false).performClick()
                }
                fun waitText(label: String) = rule.waitUntil(30_000) {
                    rule.onAllNodesWithText(label, substring = false).fetchSemanticsNodes().isNotEmpty()
                }
                fun export(destination: Uri, chooseFormat: Boolean): Bitmap {
                    option("Export image…")
                    if (chooseFormat) {
                        rule.onNodeWithText("JPEG · JPG  ▾").performClick()
                        rule.onNodeWithText("PNG · Lossless").performClick()
                    }
                    rule.onNodeWithText("Save PNG").performClick()
                    rule.waitUntil(30_000) {
                        rule.onAllNodesWithText("Collage saved", substring = true).fetchSemanticsNodes().isNotEmpty() &&
                            exportJournal.read(ExportWorkspace.COLLAGE) == null &&
                            requireNotNull(resolver.openFileDescriptor(destination, "r")).use { it.statSize } > sentinel.size
                    }
                    val png = bytes(destination)
                    val info = BitmapFactory.Options()
                    val pixels = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size, info))
                    assertEquals("image/png", info.outMimeType)
                    assertEquals(900, pixels.width)
                    assertEquals(1600, pixels.height)
                    return pixels
                }

                choose("collage-layouts", CollageTemplate.SIDE_BY_SIDE.label)
                choose("collage-sections", "Aspect")
                choose("collage-aspects", CollageAspect.STORY.label)
                choose("collage-sections", "Spacing")
                for (label in listOf("Spacing", "Outside margin", "Corner roundness", "Border width")) {
                    choose("collage-frame-controls", label)
                    rule.onNodeWithContentDescription("Adjust $label").performTouchInput {
                        swipe(Offset(width * .3f, center.y), Offset(width * .75f, center.y))
                    }
                }
                choose("collage-sections", "Style")
                choose("collage-backgrounds", CollageBackground.TRANSPARENT.label)
                rule.onNodeWithText(CollageCellMode.FIT.label, substring = false).performClick()
                val expected = rule.runOnIdle { observed }
                val layout = expected.layout
                assertEquals(initial.photos, expected.photos)
                assertEquals(CollageTemplate.SIDE_BY_SIDE, layout.template)
                assertEquals(CollageAspect.STORY, layout.aspect)
                assertEquals(CollageBackground.TRANSPARENT, layout.background)
                assertEquals(CollageCellMode.FIT, layout.cellMode)
                assertTrue(layout.gap in 0.045f..0.08f)
                assertTrue(layout.margin in 0.055f..0.10f)
                assertTrue(layout.cornerRadius in 0.055f..0.10f)
                assertTrue(layout.border in 0.014f..0.025f)

                val name = "Exact Collage style"
                option("Save project")
                rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
                rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog())).performClick()
                waitText("Collage project saved")
                val named = requireNotNull(CollageStore.loadNamed(storage, name))
                assertEquals(expected, named.content)

                rule.runOnIdle { observed = CollageDocument(); epoch.intValue++ }
                waitText("Use Options to add photos or open a saved project.")
                option("Open project…")
                waitText(name)
                rule.onNodeWithText(name, substring = false).performClick()
                rule.onNode(hasText("Open", substring = false) and hasAnyAncestor(isDialog())).performClick()
                waitText("Saved collage opened")
                assertEquals(expected, rule.runOnIdle { observed })

                fun verifyFrame(bitmap: Bitmap, fit: Boolean) {
                    // Equal side-by-side cells keep the seam at x=450. The outer margin begins well past x/y=20.
                    assertEquals(0, bitmap.getPixel(20, 800))
                    assertEquals(0, bitmap.getPixel(220, 20))
                    assertEquals(0, bitmap.getPixel(450, 800))
                    assertEquals(Color.GREEN, bitmap.getPixel(220, 800))
                    assertEquals(Color.MAGENTA, bitmap.getPixel(680, 800))
                    val left = (layout.margin * bitmap.width).toInt()
                    val top = (layout.margin * bitmap.height).toInt()
                    assertEquals(0, bitmap.getPixel(left + 4, top + 4))
                    if (fit) {
                        assertEquals(128, Color.alpha(bitmap.getPixel(left, 420)))
                        assertEquals(Color.RED, bitmap.getPixel(115, 800))
                        assertEquals(Color.BLUE, bitmap.getPixel(380, 800))
                        assertEquals(0, bitmap.getPixel(220, 420))
                    } else {
                        assertEquals(Color.GREEN, bitmap.getPixel(115, 800))
                        assertEquals(Color.GREEN, bitmap.getPixel(380, 800))
                        assertEquals(Color.GREEN, bitmap.getPixel(220, 420))
                    }
                }
                val fit = export(fitDestination, chooseFormat = true)
                try { verifyFrame(fit, fit = true) } finally { fit.recycle() }

                choose("collage-sections", "Style")
                rule.onNodeWithText(CollageCellMode.FILL.label, substring = false).performClick()
                assertEquals(expected.copy(layout = layout.copy(cellMode = CollageCellMode.FILL)),
                    rule.runOnIdle { observed })
                rule.runOnIdle { picker.value = chooseDestination(fillDestination, ImageExportFormat.PNG) }
                val fill = export(fillDestination, chooseFormat = false)
                try { verifyFrame(fill, fit = false) } finally { fill.recycle() }
                assertEquals(named, CollageStore.loadNamed(storage, name))
                originals.forEach { (photo, png) -> assertArrayEquals(png, bytes(Uri.parse(photo.uri))) }
            }
        }
    }

    @Test fun ultraPngRespectsTheDevicePixelCapAndKeepsTwentyIndependentTileEdits() {
        val sourceRoot = File(context.filesDir, "collage-package-sources-v1")
        check(sourceRoot.isDirectory || sourceRoot.mkdirs())
        val folder = Files.createTempDirectory(sourceRoot.toPath(), "collage-ultra-test-").toFile()
        val mounted = mutableStateOf(true)
        try {
            val storage = object : ContextWrapper(context) {
                private val work = File(folder, "work").apply { check(mkdir()) }
                override fun getFilesDir() = work
                override fun getCacheDir() = work
            }
            fun uri(file: File) =
                FileProvider.getUriForFile(context, context.packageName + ".nativework", file)
            val originalFile = File(folder, "original.png")
            val sentinel = byteArrayOf(23, 34, 45)
            val targetFile = File(folder, "export.png").apply { writeBytes(sentinel) }
            val original = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
            val background = Color.rgb(24, 28, 32)
            try {
                original.eraseColor(background)
                originalFile.outputStream().use { assertTrue(original.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { original.recycle() }
            val originalBytes = originalFile.readBytes()
            val sourceUri = uri(originalFile)
            val outputUri = uri(targetFile)
            val identity = ProMaskSourceRef(NamedProjectIdentity.version(originalBytes),
                originalBytes.size.toLong(), ProPixelSize(512, 512))
            val colors = List(20) { i -> Color.rgb(31 + i * 9, 79 + i * 4, 216 - i * 6) }
            val photos = colors.map { color ->
                CollagePhoto(sourceUri.toString(), EditDocument(creative = CreativeDocument(
                    shapes = listOf(ShapeOverlay(color = color, filled = true))
                )), sourceIdentity = identity)
            }
            val initial = CollageDocument(photos, CollageLayout(gap = 0f, margin = 0f, cornerRadius = 0f,
                quality = CollageQuality.STANDARD))
            val observed = mutableStateOf(initial)
            val replacementFile = File(folder, "replacement.png")
            val second = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
            try {
                second.eraseColor(Color.MAGENTA)
                replacementFile.outputStream().use { assertTrue(second.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { second.recycle() }
            val replacementBytes = replacementFile.readBytes()
            val replacementUri = uri(replacementFile)
            val replacementIdentity = ProMaskSourceRef(NamedProjectIdentity.version(replacementBytes),
                replacementBytes.size.toLong(), ProPixelSize(512, 512))
            var replacementLaunches = 0
            val picker = chooseDestination(outputUri, ImageExportFormat.PNG, replacement = replacementUri) {
                replacementLaunches++
            }
            val exportJournal = PendingExportJournal(storage.filesDir)
            rule.setContent {
                if (mounted.value) {
                    CompositionLocalProvider(LocalContext provides storage,
                        LocalActivityResultRegistryOwner provides picker) {
                        CollageWorkspaceScreen(observed.value, { observed.value = it }, {})
                    }
                }
            }
            fun option(label: String) {
                rule.onNodeWithText("Options", substring = false).performClick()
                rule.onNodeWithText(label, substring = false).performClick()
            }
            fun waitForText(label: String) = rule.waitUntil(30_000) {
                rule.onAllNodesWithText(label, substring = false).fetchSemanticsNodes().isNotEmpty()
            }

            val order = listOf(1, 0) + (2 until photos.size)
            val reordered = initial.copy(photos = order.map(photos::get))
            val sections = rule.onNodeWithTag("collage-sections")
            val photoSection = hasText("Photos", substring = false)
            sections.performScrollToNode(photoSection)
            rule.onNode(photoSection).performClick()
            rule.onNodeWithText("Photo 1", substring = false).assertIsSelected()

            val moveRight = hasText("Move right", substring = false)
            rule.onNodeWithTag("collage-tile-actions").performScrollToNode(moveRight)
            rule.onNode(moveRight).assertIsDisplayed().performTouchInput { click(center) }
            rule.runOnIdle { assertEquals(reordered, observed.value) }
            rule.onNodeWithText("Photo 2", substring = false).assertIsSelected()

            val undo = rule.onNodeWithContentDescription("Undo")
            val redo = rule.onNodeWithContentDescription("Redo")
            undo.performTouchInput { click(center) }
            rule.runOnIdle { assertEquals(initial, observed.value) }
            rule.onNodeWithText("Photo 1", substring = false).assertIsSelected()
            undo.assertIsNotEnabled()
            redo.performTouchInput { click(center) }
            rule.runOnIdle { assertEquals(reordered, observed.value) }
            rule.onNodeWithText("Photo 2", substring = false).assertIsSelected()
            redo.assertIsNotEnabled()

            val quality = hasText("Quality", substring = false)
            sections.performScrollToNode(quality)
            rule.onNode(quality).performClick()
            val ultra = hasText(CollageQuality.ULTRA.label, substring = false)
            rule.onNodeWithTag("collage-quality-presets").performScrollToNode(ultra)
            rule.onNode(ultra).performClick()
            val expected = reordered.copy(layout = reordered.layout.copy(quality = CollageQuality.ULTRA))
            rule.runOnIdle { assertEquals(expected, observed.value) }

            val projectName = "Twenty edited tiles"
            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(projectName)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog())).performClick()
            waitForText("Collage project saved")
            val named = requireNotNull(CollageStore.loadNamed(storage, projectName))
            assertEquals(expected, named.content)

            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            rule.runOnIdle {
                observed.value = CollageDocument()
                mounted.value = true
            }
            waitForText("Use Options to add photos or open a saved project.")
            option("Open project…")
            waitForText(projectName)
            rule.onNodeWithText(projectName, substring = false).performClick()
            rule.onNode(hasText("Open", substring = false) and hasAnyAncestor(isDialog())).performClick()
            waitForText("Saved collage opened")
            rule.runOnIdle { assertEquals(expected, observed.value) }

            option("Export image…")
            rule.onNodeWithText("JPEG · JPG  ▾").performClick()
            rule.onNodeWithText("PNG · Lossless").performClick()
            assertArrayEquals(sentinel, targetFile.readBytes())
            val started = SystemClock.elapsedRealtime()
            rule.onNodeWithText("Save PNG", substring = false).performClick()
            rule.waitUntil(30_000) {
                rule.onAllNodesWithText("Collage saved", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            val elapsed = SystemClock.elapsedRealtime() - started
            assertNull(exportJournal.read(ExportWorkspace.COLLAGE))

            val memoryClass = requireNotNull(context.getSystemService(ActivityManager::class.java)).memoryClass
            val cap = GeometryMath.safeExportPixels(memoryClass)
            val maxWholeEdge = sqrt(cap.toDouble()).toInt().coerceAtMost(4_096)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            requireNotNull(resolver.openInputStream(outputUri)).use { BitmapFactory.decodeStream(it, null, bounds) }
            assertEquals("image/png", bounds.outMimeType)
            assertEquals(maxWholeEdge, bounds.outWidth)
            assertEquals(maxWholeEdge, bounds.outHeight)
            assertTrue(bounds.outWidth.toLong() * bounds.outHeight <= cap)
            val options = BitmapFactory.Options().apply { inSampleSize = 4 }
            val decoded = requireNotNull(resolver.openInputStream(outputUri)).use {
                requireNotNull(BitmapFactory.decodeStream(it, null, options))
            }
            try {
                order.forEachIndexed { index, originalIndex ->
                    val x = ((index % 5 + .5) * decoded.width / 5).toInt()
                    val y = ((index / 5 + .5) * decoded.height / 4).toInt()
                    assertEquals("Independent tile ${originalIndex + 1} in cell ${index + 1}",
                        colors[originalIndex], decoded.getPixel(x, y))
                }
                assertEquals(background, decoded.getPixel(4, 4))
            } finally { decoded.recycle() }
            assertEquals(named, CollageStore.loadNamed(storage, projectName))
            assertArrayEquals(originalBytes, requireNotNull(resolver.openInputStream(sourceUri)).use { it.readBytes() })
            Log.i("GzCollageUltraProof", "tiles=20 source=512x512 memoryClass=$memoryClass cap=$cap " +
                "png=${bounds.outWidth}x${bounds.outHeight} bytes=${targetFile.length()} mountedSaveMs=$elapsed")

            sections.performScrollToNode(photoSection)
            rule.onNode(photoSection).performClick()
            rule.onNodeWithText("Photo 1", substring = false).assertIsSelected()
            val replace = hasText("Replace", substring = false)
            val tileActions = rule.onNodeWithTag("collage-tile-actions")
            tileActions.performScrollToNode(replace)
            val staleReplace = requireNotNull(rule.onNode(replace).fetchSemanticsNode()
                .config[SemanticsActions.OnClick].action)
            rule.onNodeWithText("Photo 2", substring = false).performClick().assertIsSelected()
            rule.runOnIdle { staleReplace() }
            rule.onNodeWithText("Replace selected photo?", substring = false).assertDoesNotExist()

            fun requestReplacement() {
                tileActions.performScrollToNode(replace)
                rule.onNode(replace).performTouchInput { click(center) }
                waitForText("Replace selected photo?")
            }
            requestReplacement()
            rule.onNode(hasText("Cancel", substring = false) and hasAnyAncestor(isDialog())).performClick()
            rule.runOnIdle {
                assertEquals(expected, observed.value)
                assertEquals(0, replacementLaunches)
            }
            requestReplacement()
            rule.onNode(hasText("Choose photo", substring = false) and hasAnyAncestor(isDialog())).performClick()
            waitForText("Photo replaced; its old adjustments were cleared.")
            val replacedPhoto = expected.photos[1].copy(uri = replacementUri.toString(),
                edits = EditDocument(), sourceIdentity = replacementIdentity)
            val replaced = expected.copy(photos = expected.photos.mapIndexed { index, item ->
                if (index == 1) replacedPhoto else item
            })
            rule.waitUntil(10_000) { observed.value == replaced }
            rule.runOnIdle { assertEquals(1, replacementLaunches) }
            rule.onNodeWithText("Photo 2", substring = false).assertIsSelected()
            undo.performTouchInput { click(center) }
            rule.runOnIdle { assertEquals(expected, observed.value) }
            rule.onNodeWithText("Photo 2", substring = false).assertIsSelected()
            redo.performTouchInput { click(center) }
            rule.runOnIdle { assertEquals(replaced, observed.value) }
            rule.onNodeWithText("Photo 2", substring = false).assertIsSelected()

            val replacementName = "Twenty tiles replaced"
            option("Save project as…")
            val replacementNameField = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
            replacementNameField.performTextReplacement(replacementName)
            replacementNameField.assertTextContains(replacementName)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsEnabled().performClick()
            rule.waitUntil(15_000) { CollageStore.loadNamed(storage, replacementName) != null }
            val savedReplacement = requireNotNull(CollageStore.loadNamed(storage, replacementName))
            assertEquals(replaced, savedReplacement.content)
            assertEquals(named, CollageStore.loadNamed(storage, projectName))
            assertArrayEquals(originalBytes, originalFile.readBytes())
            assertArrayEquals(replacementBytes, replacementFile.readBytes())
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            check(folder.deleteRecursively())
        }
    }

    @Test fun mountedPrivacyTilesKeepBlurAndPixelationIndependentInNamedPng() {
        val original = document("gz-tile-privacy.png", "image/png")
        val target = document("gz-tile-privacy-output.png", "image/png")
        val pattern = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        val originalBytes = try {
            val pixels = IntArray(32 * 32) { if (it % 2 == 0) Color.WHITE else Color.BLACK }
            pattern.setPixels(pixels, 0, 32, 0, 0, 32, 32)
            ByteArrayOutputStream().use { output ->
                assertTrue(pattern.compress(Bitmap.CompressFormat.PNG, 100, output))
                output.toByteArray()
            }
        } finally {
            pattern.recycle()
        }
        rewrite(original, originalBytes)
        val sentinel = byteArrayOf(47, 61, 83)
        rewrite(target, sentinel)
        val initial = CollageDocument(
            List(3) { verifiedTile(original, originalBytes) },
            CollageLayout(template = CollageTemplate.SIDE_BY_SIDE, gap = 0f, margin = 0f,
                cornerRadius = 0f, border = 0f, quality = CollageQuality.STANDARD)
        )
        val workFolder = Files.createTempDirectory(context.cacheDir.toPath(), "privacy-tiles-").toFile()
        val storage = object : ContextWrapper(context) {
            private val files = File(workFolder, "files").apply { check(mkdir()) }
            override fun getFilesDir() = files
            override fun getCacheDir() = workFolder
        }
        val exportJournal = PendingExportJournal(storage.filesDir)
        val picker = chooseDestination(target, ImageExportFormat.PNG)
        val active = mutableStateOf(true)
        val epoch = mutableIntStateOf(0)
        var lastDocument = initial
        fun waitText(label: String) = rule.waitUntil(30_000) {
            rule.onAllNodesWithText(label, substring = false).fetchSemanticsNodes().isNotEmpty()
        }
        fun tap(label: String) = rule.onNodeWithText(label, substring = false).assertIsEnabled()
            .performTouchInput { click(center) }
        fun choose(tag: String, label: String) {
            val match = hasText(label, substring = false)
            rule.onNodeWithTag(tag).performScrollToNode(match)
            rule.onNode(match and hasAnyAncestor(hasTestTag(tag))).assertIsEnabled().performTouchInput { click(center) }
        }
        fun option(label: String) {
            tap("Options")
            tap(label)
        }
        try {
            rule.setContent {
                if (active.value) key(epoch.intValue) {
                    var content by remember { mutableStateOf(if (epoch.intValue == 0) initial else CollageDocument()) }
                    CompositionLocalProvider(LocalContext provides storage,
                        LocalActivityResultRegistryOwner provides picker) {
                        CollageWorkspaceScreen(content, { content = it; lastDocument = it }, {})
                    }
                }
            }
            val kinds = listOf(PrivacyKind.BLUR, PrivacyKind.PIXELATE)
            for ((index, kind) in kinds.withIndex()) {
                choose("collage-sections", "Photos")
                tap("Photo ${index + 1}")
                choose("collage-tile-actions", "Edit selected")
                rule.waitUntil(20_000) { rule.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().size == 1 }
                choose("photo-tools", EditTab.PRIVACY.title)
                choose("privacy-edits", "+ ${kind.title}")
                val strength = rule.onNodeWithContentDescription("Adjust Strength", substring = false)
                strength.assertIsDisplayed().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(1f)) }
                tap("Done")
                rule.waitUntil(20_000) { rule.runOnIdle { lastDocument.photos[index].edits.privacy.singleOrNull()?.kind == kind } }
                val applied = rule.runOnIdle { lastDocument }
                assertEquals(1f, applied.photos[index].edits.privacy.single().strength, 0f)
                assertEquals(initial.photos.map { it.id }, applied.photos.map { it.id })
                assertEquals(initial.photos[2], applied.photos[2])
            }
            val edited = rule.runOnIdle { lastDocument }
            assertEquals(kinds, edited.photos.take(2).map { it.edits.privacy.single().kind })
            val name = "Private collage tiles"
            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog())).performClick()
            waitText("Collage project saved")
            assertEquals(edited, requireNotNull(CollageStore.loadNamed(storage, name)).content)
            rule.runOnIdle { lastDocument = CollageDocument(); epoch.intValue++ }
            waitText("Use Options to add photos or open a saved project.")
            option("Open project…")
            waitText(name)
            tap(name)
            rule.onNode(hasText("Open", substring = false) and hasAnyAncestor(isDialog())).performClick()
            waitText("Saved collage opened")
            assertEquals(edited, rule.runOnIdle { lastDocument })
            option("Export image…")
            tap("JPEG · JPG  ▾")
            tap("PNG · Lossless")
            assertArrayEquals(sentinel, read(target))
            tap("Save PNG")
            rule.waitUntil(30_000) {
                rule.onAllNodesWithText("Collage saved", substring = true).fetchSemanticsNodes().isNotEmpty() &&
                    exportJournal.read(ExportWorkspace.COLLAGE) == null
            }
            val data = read(target)
            val info = BitmapFactory.Options()
            val png = requireNotNull(BitmapFactory.decodeByteArray(data, 0, data.size, info))
            try {
                assertEquals("image/png", info.outMimeType)
                val memoryClass = requireNotNull(context.getSystemService(ActivityManager::class.java)).memoryClass
                val cap = GeometryMath.safeExportPixels(memoryClass)
                val edge = minOf(edited.layout.quality.maxEdge, sqrt(cap.toDouble()).toInt())
                assertEquals(edge, png.width)
                assertEquals(edge, png.height)
                fun stripeRange(tile: Int, y: Int): Int {
                    val left = png.width * (tile + .36f) / 3f
                    val right = png.width * (tile + .64f) / 3f
                    val red = (left.toInt()..right.toInt() step 2).map { x ->
                        val pixel = png.getPixel(x, y)
                        assertEquals(255, Color.alpha(pixel))
                        Color.red(pixel)
                    }
                    return red.max() - red.min()
                }
                val center = png.height / 2
                val sibling = stripeRange(2, center)
                assertTrue("Independent source sibling must retain its black and white pattern", sibling >= 200)
                val blurred = Color.red(png.getPixel(png.width / 6, center))
                val pixelated = Color.red(png.getPixel(png.width / 2, center))
                assertTrue("Blur must blend black and white, got $blurred", blurred in 32..223)
                assertTrue("Pixelate must retain one sampled stripe, got $pixelated", pixelated <= 8 || pixelated >= 247)
                for (tile in 0..1) {
                    assertTrue("${kinds[tile]} must conceal the stripe pattern inside its region",
                        stripeRange(tile, center) <= 70)
                    assertTrue("${kinds[tile]} must keep the stripe pattern outside its region",
                        stripeRange(tile, png.height / 4) >= 200)
                }
            } finally {
                png.recycle()
            }
            assertEquals(edited, requireNotNull(CollageStore.loadNamed(storage, name)).content)
            assertArrayEquals(originalBytes, read(original))
        } finally {
            rule.runOnIdle { active.value = false }
            rule.waitForIdle()
            check(workFolder.deleteRecursively())
        }
    }

    @Test fun savePngKeepsTwentyIndependentTilesAndTheSourcePhoto() {
        verifyExport(ImageExportFormat.PNG, columns = 5, rows = 4)
    }

    @Test fun saveJpegKeepsBothTilesAndTheSourcePhoto() {
        verifyExport(ImageExportFormat.JPEG, columns = 2, rows = 1)
    }
}
