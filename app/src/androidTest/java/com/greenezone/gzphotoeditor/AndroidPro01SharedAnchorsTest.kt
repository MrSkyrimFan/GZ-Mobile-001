package com.greenezone.gzphotoeditor

import android.app.Activity
import android.graphics.Bitmap
import android.content.ClipData
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.AssetFileDescriptor
import android.content.res.Configuration
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.VideoGifSource
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreen
import com.greenezone.gzphotoeditor.ui.GifMakerScreenContent
import com.greenezone.gzphotoeditor.ui.GifWorkspaceRoute
import com.greenezone.gzphotoeditor.ui.GifWorkspaceSession
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreen
import com.greenezone.gzphotoeditor.ui.VideoGifScreen
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidPro01SharedAnchorsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private enum class Scene { REGULAR, PRO, COLLAGE, CHILD, GIF_VIDEO, GIF_PHOTOS }
    private enum class Pick { PHOTO, PHOTOS, VIDEO, GIF }
    private data class PendingPick(val code: Int, val kind: Pick)
    private data class Source(val tag: String, val label: String, val kind: Pick? = null)

    private class Picker : ActivityResultRegistryOwner {
        var pending: PendingPick? = null
            private set

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?
            ) {
                check(pending == null)
                val kind = when (contract) {
                    is ActivityResultContracts.PickVisualMedia -> {
                        val request = input as PickVisualMediaRequest
                        if (request.mediaType == ActivityResultContracts.PickVisualMedia.VideoOnly) Pick.VIDEO
                        else {
                            check(request.mediaType == ActivityResultContracts.PickVisualMedia.ImageOnly)
                            Pick.PHOTO
                        }
                    }
                    is ActivityResultContracts.PickMultipleVisualMedia -> Pick.PHOTOS
                    is ActivityResultContracts.OpenDocument -> Pick.GIF
                    else -> error("Unexpected source picker " + contract)
                }
                pending = PendingPick(requestCode, kind)
            }
        }

        fun finish(uri: Uri? = null) {
            val request = requireNotNull(pending)
            pending = null
            val result = uri?.let { picked ->
                Intent().apply {
                    if (request.kind == Pick.PHOTOS) clipData = ClipData.newRawUri("Photo", picked)
                    else data = picked
                }
            }
            activityResultRegistry.dispatchResult(request.code,
                if (uri == null) Activity.RESULT_CANCELED else Activity.RESULT_OK, result)
        }
    }

    /** Keeps a genuine photo decode pending while the production workspace owns its busy state. */
    private class HeldPhotoSource(private val media: ContentResolver, private val source: Uri) : ContentProvider() {
        class Hold {
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
        }

        val uri: Uri = Uri.parse("content://gz-pro01-test/held-photo.png")
        val resolver: ContentResolver = ContentResolver.wrap(this)
        @Volatile private var active: Hold? = null

        fun begin(): Hold {
            check(active == null)
            return Hold().also { active = it }
        }

        fun release(hold: Hold) {
            check(hold === active)
            active = null
            hold.release.countDown()
        }

        private fun readable(uri: Uri): Uri {
            if (uri != this.uri) return uri
            active?.let { hold ->
                hold.entered.countDown()
                if (!hold.release.await(20, TimeUnit.SECONDS)) {
                    throw FileNotFoundException("Test photo decode was not released")
                }
            }
            return source
        }

        override fun onCreate() = true

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? =
            media.openFileDescriptor(readable(uri), mode)

        override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor? =
            media.openAssetFileDescriptor(readable(uri), mode)

        override fun openTypedAssetFile(uri: Uri, mimeTypeFilter: String, opts: Bundle?): AssetFileDescriptor? =
            media.openTypedAssetFileDescriptor(readable(uri), mimeTypeFilter, opts)

        override fun getType(uri: Uri): String? = media.getType(if (uri == this.uri) source else uri)

        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?
        ): Cursor? = media.query(if (uri == this.uri) source else uri, projection, selection, selectionArgs, sortOrder)

        override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
        override fun update(uri: Uri, values: ContentValues?, selection: String?,
            selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
        override fun delete(uri: Uri, selection: String?,
            selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
    }

    private data class Anchors(
        val options: Rect,
        val selector: Rect,
        val undo: Rect,
        val redo: Rect,
        val tools: Rect,
        val expansion: Rect
    )

    @Test fun portraitNativeWorkspacesShareAnchorsAndDispatchOnlyTheirDirectSourceActions() =
        exercise(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT, true)

    @Test fun landscapeNativeWorkspacesKeepTheSameReachableSafeAreaAnchors() =
        exercise(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE, false)

    @Test fun baselineRegularToolsInlineAndProToolsAndStackModal() {
        val activity = rule.activity
        val shots = File(activity.filesDir, "pre-video-a-ui").apply { check(isDirectory || mkdirs()) }
        fun record(node: SemanticsNodeInteraction, name: String) {
            val bitmap = node.captureToImage().asAndroidBitmap()
            File(shots, name).outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        }
        withCollageTestImage(activity) { source ->
            val pro = mutableStateOf(false)
            val picker = Picker()
            val document = ProDocument(listOf(ProLayer(source.toString(), name = "Baseline photo")))
            rule.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        if (pro.value) ProWorkspaceScreen(document, {}, {}, {}) else PhotoEditorScreen()
                    }
                }
            }
            selectSource("new")
            takePicker(picker, Pick.PHOTO, source)
            waitForRegularPixels()
            val tools = rule.onNodeWithTag("workspace-tools")
            val collapse = rule.onNodeWithContentDescription("Collapse tools")
            if (collapse.isDisplayed()) collapse.performTouchInput { click(center) }
            tools.performTouchInput { click(center) }
            rule.onNodeWithText("Light", substring = false).assertIsDisplayed()
            rule.onAllNodes(isDialog()).assertCountEquals(0)
            record(rule.onRoot(), "regular-inline.png")
            rule.runOnIdle { pro.value = true }
            tools.performTouchInput { click(center) }
            rule.onNodeWithText("Composition", substring = false).assertIsDisplayed()
            val dialog = rule.onNode(isDialog())
            dialog.assertIsDisplayed()
            record(dialog, "pro-modal-tools.png")
            rule.onNodeWithText("Layers", substring = false).performTouchInput { click(center) }
            rule.onNodeWithText("Stack (1)", substring = false).performTouchInput { click(center) }
            rule.onNodeWithText("Layer stack", substring = false).assertIsDisplayed()
            record(dialog, "pro-modal-stack.png")
            android.util.Log.i("GzPreVideoA", "Regular inline, Pro Tools and Stack modal at exact baseline")
        }
    }

    private fun exercise(request: Int, orientation: Int, verifyPickers: Boolean) {
        val previous = rule.activity.requestedOrientation
        val previousOrientation = rule.activity.resources.configuration.orientation
        rotate(request, orientation)
        val activity = rule.activity
        val folder = File(activity.cacheDir, "pro01-anchors-" + System.nanoTime()).apply { check(mkdirs()) }
        try {
            withCollageTestImage(activity) { source ->
                withVideo(activity) { video ->
                    val clip = VideoGifSource.document(activity, video)
                    val picker = Picker()
                    val heldSource = HeldPhotoSource(activity.contentResolver, source)
                    val context = object : ContextWrapper(activity) {
                        override fun getFilesDir(): File = folder
                    }
                    val photoContext = object : ContextWrapper(context) {
                        override fun getContentResolver(): ContentResolver = heldSource.resolver
                    }
                    val scene = mutableStateOf(Scene.REGULAR)
                    val populated = mutableStateOf(false)
                    val mounted = mutableStateOf(true)
                    val tile = CollagePhoto(source.toString())
                    val pro = ProDocument(listOf(ProLayer(source.toString(), name = "Anchor photo")))
                    val photoSequence = GifDocument(frames = listOf(source.toString(), source.toString()))
                    try {
                        rule.setContent {
                            val shownContext = if (scene.value in photoDecodeScenes) photoContext else context
                            CompositionLocalProvider(
                                LocalContext provides shownContext,
                                LocalActivityResultRegistryOwner provides picker
                            ) {
                                MaterialTheme(colorScheme = darkColorScheme()) {
                                    if (mounted.value) key(scene.value, populated.value) {
                                        when (scene.value) {
                                            Scene.REGULAR -> PhotoEditorScreen()
                                            Scene.PRO -> ProWorkspaceScreen(
                                                if (populated.value) pro else ProDocument(), {}, {}, {})
                                            Scene.COLLAGE -> {
                                                var document by remember {
                                                    mutableStateOf(if (populated.value) CollageDocument(listOf(tile))
                                                    else CollageDocument())
                                                }
                                                CollageWorkspaceScreen(document, { document = it }, {})
                                            }
                                            Scene.CHILD -> PhotoEditorScreen(
                                                initialCollagePhoto = tile,
                                                onDoneCollagePhoto = {},
                                                onCancelCollagePhoto = {},
                                                onRequestCollageWorkspace = { _, _ -> }
                                            )
                                            Scene.GIF_VIDEO -> VideoGifScreen(
                                                if (populated.value) clip else GifDocument(), {}, {}, {}, {})
                                            Scene.GIF_PHOTOS -> GifMakerScreenContent(
                                                if (populated.value) photoSequence else GifDocument(), {}, {}, {},
                                                GifWorkspaceSession(route = GifWorkspaceRoute.PHOTOS), {})
                                        }
                                    }
                                }
                            }
                        }
                        val common = anchors(Scene.REGULAR, "empty before scene changes")
                        Scene.entries.forEach { target ->
                            rule.runOnIdle {
                                scene.value = target
                                populated.value = false
                            }
                            if (target == Scene.CHILD) waitForRegularPixels()
                            checkAnchors(target, common, anchors(target,
                                if (target == Scene.CHILD) "loaded child on entry" else "empty"))
                            if (verifyPickers) {
                                verifySourceActions(target, picker, common)
                                if (target in photoDecodeScenes) verifyBusyPhotoDecode(target, picker, heldSource, common)
                            }
                            if (target == Scene.REGULAR) {
                                if (!verifyPickers) {
                                    selectSource("new")
                                    takePicker(picker, Pick.PHOTO, source)
                                    waitForRegularPixels()
                                }
                            } else if (target != Scene.CHILD) {
                                rule.runOnIdle { populated.value = true }
                                rule.onNodeWithTag("workspace-tools").assertIsEnabled()
                            }
                            val loaded = anchors(target, "loaded")
                            checkAnchors(target, common, loaded)
                            if (!verifyPickers && target == Scene.GIF_VIDEO) {
                                rule.onNodeWithText("Play", substring = false).assertIsDisplayed().assertIsEnabled()
                                rule.onNodeWithContentDescription("Scrub GIF frames", substring = false)
                                    .performScrollTo().assertIsDisplayed().assertIsEnabled()
                                rule.onNodeWithContentDescription("Trim start and end", substring = false)
                                    .performScrollTo().assertIsDisplayed().assertIsEnabled()
                                checkAnchors(target, loaded, anchors(target, "loaded after scrolling preview controls"))
                            }
                            rule.onNodeWithTag("workspace-options").performTouchInput { click(center) }
                            rule.onNodeWithTag("workspace-command-open_project")
                                .performScrollTo().assertIsDisplayed().assertIsEnabled()
                            back()
                            rule.onNodeWithTag("workspace-command-open_project").assertDoesNotExist()
                        }
                    } finally {
                        rule.runOnIdle { mounted.value = false }
                        rule.waitForIdle()
                    }
                }
            }
        } finally {
            folder.deleteRecursively()
            val restore = if (previousOrientation == Configuration.ORIENTATION_LANDSCAPE)
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            rotate(restore, previousOrientation)
            rule.runOnIdle { rule.activity.requestedOrientation = previous }
        }
    }

    private val photoDecodeScenes = setOf(Scene.REGULAR, Scene.CHILD, Scene.COLLAGE)

    private fun verifyBusyPhotoDecode(scene: Scene, picker: Picker, held: HeldPhotoSource, common: Anchors) {
        val command = fixedSourceActions(scene).first()
        val hold = held.begin()
        try {
            selectSource(command.tag)
            takePicker(picker, requireNotNull(command.kind), held.uri)
            rule.waitUntil(10_000) { hold.entered.count == 0L }
            rule.onNodeWithText(if (scene == Scene.COLLAGE) " Opening…" else "Processing…",
                substring = false).assertIsDisplayed()
            checkAnchors(scene, common, anchors(scene, "decoding picked photo"))
            rule.onNodeWithContentDescription("Choose editing workspace").assertIsNotEnabled()
            rule.onNodeWithTag("workspace-options").performTouchInput { click(center) }
            rule.onNodeWithTag("workspace-command-" + command.tag).assertIsNotEnabled()
            back()
        } finally {
            held.release(hold)
        }
        if (scene == Scene.COLLAGE) {
            rule.waitUntil(15_000) {
                rule.onAllNodesWithContentDescription("Photo collage preview").fetchSemanticsNodes().size == 1 &&
                    rule.onAllNodesWithText(" Opening…", substring = false).fetchSemanticsNodes().isEmpty()
            }
        } else waitForRegularPixels()
        rule.onNodeWithContentDescription("Choose editing workspace").assertIsEnabled()
    }

    private fun fixedSourceActions(scene: Scene): List<Source> = when (scene) {
        Scene.REGULAR, Scene.CHILD -> listOf(Source("new", "New Photo", Pick.PHOTO))
        Scene.PRO -> listOf(Source("open_media", "New Photo", Pick.PHOTO), Source("new", "New Canvas"))
        Scene.COLLAGE -> listOf(Source("open_media", "Add photos…", Pick.PHOTOS))
        Scene.GIF_VIDEO -> listOf(Source("open_media", "Open video…", Pick.VIDEO),
            Source("open_secondary_media", "Open GIF…", Pick.GIF))
        Scene.GIF_PHOTOS -> listOf(Source("open_media", "Open video…", Pick.VIDEO),
            Source("open_secondary_media", "Open GIF…", Pick.GIF), Source("add_photos", "Add photos…", Pick.PHOTOS))
    }

    private fun verifySourceActions(scene: Scene, picker: Picker, common: Anchors) {
        val commands = fixedSourceActions(scene)
        commands.forEachIndexed { index, command ->
            rule.onNodeWithTag("workspace-options").performTouchInput { click(center) }
            rule.onNodeWithText("New / Open media…").assertDoesNotExist()
            rule.onNodeWithText("Back to Options").assertDoesNotExist()
            commands.forEach {
                rule.onAllNodesWithTag("workspace-command-" + it.tag).assertCountEquals(1)
                rule.onNodeWithText(it.label, substring = false).assertExists()
            }
            if (scene == Scene.GIF_VIDEO) rule.onNodeWithText("Add photos…").assertDoesNotExist()
            rule.onNodeWithTag("workspace-command-" + command.tag)
                .performScrollTo().assertIsEnabled().performTouchInput { click(center) }
            val kind = command.kind
            if (kind == null) {
                rule.runOnIdle { assertNull(picker.pending) }
                rule.onNodeWithText("+ Add layer", substring = false).assertIsDisplayed()
            } else {
                waitForPick(picker, kind)
                if (index == 0 && scene in setOf(Scene.PRO, Scene.GIF_VIDEO, Scene.GIF_PHOTOS)) {
                    checkAnchors(scene, common, anchors(scene, "source picker pending"))
                    rule.onNodeWithContentDescription("Choose editing workspace").assertIsNotEnabled()
                    rule.onNodeWithTag("workspace-options").performTouchInput { click(center) }
                    rule.onNodeWithTag("workspace-command-" + command.tag).assertIsNotEnabled()
                    back()
                }
                rule.runOnIdle { picker.finish() }
            }
        }
    }

    private fun selectSource(tag: String) {
        rule.onNodeWithTag("workspace-options").performTouchInput { click(center) }
        rule.onNodeWithTag("workspace-command-" + tag).performScrollTo().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun waitForPick(picker: Picker, kind: Pick) {
        rule.waitUntil(5_000) { rule.runOnIdle { picker.pending != null } }
        rule.runOnIdle { assertEquals(kind, picker.pending?.kind) }
    }

    private fun takePicker(picker: Picker, kind: Pick, source: Uri) {
        waitForPick(picker, kind)
        rule.runOnIdle { picker.finish(source) }
    }

    private fun waitForRegularPixels() {
        rule.waitUntil(15_000) {
            rule.onAllNodesWithContentDescription("Photo editing canvas. Tap to hide or show tools.")
                .fetchSemanticsNodes().size == 1 &&
                rule.onAllNodesWithText("Processing…", substring = false).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun anchors(scene: Scene, stage: String): Anchors {
        val safeArea = viewport()
        fun bounds(control: String, node: SemanticsNodeInteraction): Rect {
            var geometry = "no semantics node"
            try {
                val found = node.fetchSemanticsNode()
                geometry = "visible bounds " + found.boundsInWindow + " and measured size " + found.size
                node.assertIsDisplayed()
                return found.boundsInWindow
            } catch (missing: AssertionError) {
                throw AssertionError(scene.name + " " + stage + " " + control + " in safe area " +
                    safeArea + " (" + geometry + ")", missing)
            }
        }
        val values = Anchors(
            options = bounds("Options", rule.onNodeWithTag("workspace-options")),
            selector = bounds("workspace selector", rule.onNodeWithContentDescription("Choose editing workspace")),
            undo = bounds("Undo", rule.onNodeWithContentDescription("Undo")),
            redo = bounds("Redo", rule.onNodeWithContentDescription("Redo")),
            tools = bounds("Tools", rule.onNodeWithTag("workspace-tools")),
            expansion = bounds("Tools expand/collapse",
                rule.onNode(hasContentDescription("Collapse tools") or hasContentDescription("Expand tools")))
        )
        assertEquals("Window geometry changed during anchor sampling", safeArea, viewport())
        val min = rule.runOnIdle { 48f * rule.activity.resources.displayMetrics.density }
        listOf(values.options, values.selector, values.undo, values.redo, values.tools, values.expansion).forEach {
            assertTrue("Control outside safe horizontal bounds " + it,
                it.left + 1f >= safeArea.left && it.right - 1f <= safeArea.right)
            assertTrue("Control outside safe vertical bounds " + it,
                it.top + 1f >= safeArea.top && it.bottom - 1f <= safeArea.bottom)
            assertTrue("Control is smaller than 48dp " + it, it.width + 1f >= min && it.height + 1f >= min)
        }
        return values
    }

    private fun viewport(): Rect = rule.runOnIdle {
        val decor = rule.activity.window.decorView
        val insets = requireNotNull(ViewCompat.getRootWindowInsets(decor))
            .getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        Rect(insets.left.toFloat(), insets.top.toFloat(),
            (decor.width - insets.right).toFloat(), (decor.height - insets.bottom).toFloat())
    }

    private fun checkAnchors(scene: Scene, expected: Anchors, actual: Anchors) {
        fun same(label: String, first: Rect, second: Rect, sharedWidth: Boolean = true) {
            assertEquals(scene.name + " " + label + " left", first.left, second.left, 1f)
            assertEquals(scene.name + " " + label + " top", first.top, second.top, 1f)
            assertEquals(scene.name + " " + label + " bottom", first.bottom, second.bottom, 1f)
            if (sharedWidth) assertEquals(scene.name + " " + label + " right", first.right, second.right, 1f)
        }
        same("Options", expected.options, actual.options)
        same("workspace selector", expected.selector, actual.selector, sharedWidth = false)
        same("Undo", expected.undo, actual.undo)
        same("Redo", expected.redo, actual.redo)
        same("Tools", expected.tools, actual.tools)
        same("Tools expand/collapse", expected.expansion, actual.expansion)
    }

    private fun back() {
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    private fun rotate(request: Int, expected: Int) {
        rule.runOnIdle { rule.activity.requestedOrientation = request }
        rule.waitUntil(15_000) {
            rule.runOnIdle {
                val activity = rule.activity
                val decor = activity.window.decorView
                activity.resources.configuration.orientation == expected && decor.isLaidOut && !decor.isLayoutRequested &&
                    ViewCompat.getRootWindowInsets(decor) != null &&
                    (if (expected == Configuration.ORIENTATION_LANDSCAPE) decor.width > decor.height
                    else decor.height >= decor.width)
            }
        }
        rule.runOnIdle {
            val window = rule.activity.window
            WindowCompat.setDecorFitsSystemWindows(window, false)
            WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.statusBars())
            ViewCompat.requestApplyInsets(window.decorView)
        }
        rule.waitUntil(5_000) {
            rule.runOnIdle {
                val decor = rule.activity.window.decorView
                decor.isLaidOut && !decor.isLayoutRequested && ViewCompat.getRootWindowInsets(decor) != null
            }
        }
    }

    private fun withVideo(context: Context, block: (Uri) -> Unit) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "pro01-anchors-" + System.nanoTime() + ".mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = requireNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values))
        try {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { output ->
                InstrumentationRegistry.getInstrumentation().context.assets.open("gif_sample_2sec_h264.mp4").use {
                    it.copyTo(output)
                }
            }
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Video.Media.IS_PENDING, 0)
            }, null, null))
            block(uri)
        } finally {
            resolver.delete(uri, null, null)
        }
    }
}
