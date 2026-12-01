package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CropRatio
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.ImagePipeline
import com.greenezone.gzphotoeditor.editor.Looks
import com.greenezone.gzphotoeditor.editor.NativeWorkFiles
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProMath
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreen
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceSession
import com.greenezone.gzphotoeditor.ui.GifMakerScreenContent
import com.greenezone.gzphotoeditor.ui.GifWorkspaceRoute
import com.greenezone.gzphotoeditor.ui.GifWorkspaceSession
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import com.greenezone.gzphotoeditor.ui.ProViewport
import com.greenezone.gzphotoeditor.ui.ProViewportSemanticsKey
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.After
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CollageTileRecoveryStore
import com.greenezone.gzphotoeditor.editor.GifStore
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidBackNavigationTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val savedFixtures = mutableListOf<Pair<String, String>>()

    @After fun removeSavedDepartureFixtures() {
        val context = instrumentation.targetContext
        java.io.File(context.filesDir, "native-work-v1").deleteRecursively()
        savedFixtures.forEach { (kind, name) ->
            when (kind) {
                "photo" -> ProjectStore.delete(context, name)
                "pro" -> ProStore.delete(context, name)
                "collage" -> CollageStore.delete(context, name)
                "gif" -> GifStore.deleteProject(context, name)
            }
        }
    }

    private fun command(label: String) {
        val options = rule.onNodeWithTag("workspace-options", useUnmergedTree = true)
        rule.waitUntil(15_000) {
            options.isDisplayed() && runCatching { options.assertIsEnabled() }.isSuccess
        }
        options.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.onNodeWithText(label, substring = false).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
    }

    // Save the actual working snapshot before testing retained workspace history.
    // Discard would intentionally remove that unsaved branch under the new contract.
    private fun saveDeparture(kind: String, expectedDestination: String? = null, storage: Context? = null) {
        rule.onNodeWithText("Save").performClick()
        val name = "back-$kind-" + System.nanoTime().toString().takeLast(12)
        if (storage == null) savedFixtures.add(kind to name)
        rule.onNode(hasSetTextAction()).performTextInput(name)
        rule.onNodeWithText("Save").performClick()
        rule.waitUntil(15_000) {
            val context = storage ?: instrumentation.targetContext
            val saved = when (kind) {
                "photo" -> ProjectStore.loadNamed(context, name) != null
                "pro" -> ProStore.loadNamed(context, name) != null
                "collage" -> CollageStore.loadNamed(context, name) != null
                "gif" -> GifStore.loadNamed(context, name) != null
                else -> false
            }
            // Named Save publishes on IO before its continuation commits the new route.
            saved && (expectedDestination == null ||
                rule.onNodeWithText(expectedDestination, substring = false).isDisplayed())
        }
        rule.waitForIdle()
    }

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val resolver get() = instrumentation.targetContext.contentResolver

    private fun createPhoto(
        ownedFolder: File,
        label: String,
        width: Int = 96,
        height: Int = 64,
        colorAt: ((Int, Int) -> Int)? = null
    ): Uri {
        val owned = File(ownedFolder, "$label.png")
        val app = instrumentation.targetContext
        val uri = FileProvider.getUriForFile(app, app.packageName + ".nativework", owned)
        requireNotNull(resolver.openOutputStream(uri, "wt")).use { writePhotoPng(width, height, colorAt, it) }
        val length = requireNotNull(resolver.openFileDescriptor(uri, "r")).use { it.statSize }
        check(length == owned.length() && length > 0L)
        return uri
    }

    private fun writePhotoPng(width: Int, height: Int, colorAt: ((Int, Int) -> Int)?, output: OutputStream) {
        val pixels = IntArray(width * height) { index ->
            val x = index % width
            val y = index / width
            colorAt?.invoke(x, y) ?: if (x < width / 2) Color.rgb(24, 72, 120)
            else Color.rgb(232, 184, 72)
        }
        val bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        try {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
        } finally {
            bitmap.recycle()
        }
    }

    private fun withOwnedPhotoFolder(test: (File) -> Unit) {
        val root = File(instrumentation.targetContext.filesDir, "collage-package-sources-v1")
        check(root.isDirectory || root.mkdirs())
        val folder = Files.createTempDirectory(root.toPath(), "back-navigation-test-").toFile()
        Closeable {
            check(folder.deleteRecursively()) { "Could not remove the owned Back-navigation photo fixture." }
        }.use { test(folder) }
    }

    private fun withOwnedPhoto(
        label: String,
        width: Int = 96,
        height: Int = 64,
        colorAt: ((Int, Int) -> Int)? = null,
        test: (Uri) -> Unit
    ) = withOwnedPhotoFolder { folder -> test(createPhoto(folder, label, width, height, colorAt)) }

    private fun withHandoffPhoto(
        label: String,
        width: Int = 96,
        height: Int = 64,
        colorAt: ((Int, Int) -> Int)? = null,
        test: (Uri, ByteArray) -> Unit
    ) {
        val app = instrumentation.targetContext
        val root = File(app.filesDir, "regular-hdr-v1")
        check(root.isDirectory || root.mkdirs())
        val folder = Files.createTempDirectory(root.toPath(), "back-handoff-").toFile()
        Closeable {
            check(folder.deleteRecursively()) { "Could not remove the owned Back-navigation handoff fixture." }
        }.use {
            // A nested PNG stays ordinary on this resolver path. Managed HDR requires a top-level UUID .gzhdr.
            val uri = FileProvider.getUriForFile(app, app.packageName + ".hdrmerge", File(folder, "$label.png"))
            assertEquals("image/png", resolver.getType(uri))
            val nativeFiles = NativeWorkFiles(app)
            assertFalse(nativeFiles.ownsHdrSourceUri(uri))
            assertEquals(null, nativeFiles.derivativeSha(uri))
            val expected = ByteArrayOutputStream().use { output ->
                writePhotoPng(width, height, colorAt, output)
                output.toByteArray()
            }
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(expected) }
            assertArrayEquals("Seeded handoff PNG differs from its fixture bytes", expected,
                requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
            test(uri, expected)
        }
    }

    private class VideoFixture(val uri: Uri, private val file: File) : Closeable {
        override fun close() {
            check(!file.exists() || file.delete()) { "The owned GIF Back fixture could not be removed." }
        }
    }

    private fun createVideoFixture(): VideoFixture {
        val app = instrumentation.targetContext
        val directory = File(app.cacheDir, "gif-source-snapshots-v1")
        check(directory.isDirectory || directory.mkdirs() || directory.isDirectory)
        val file = File.createTempFile("back-gif-fixture-", ".mp4", directory)
        try {
            file.outputStream().use { output ->
                instrumentation.context.assets.open("gif_phone_60fps_bframes.mp4").use { it.copyTo(output) }
            }
            val uri = FileProvider.getUriForFile(app, app.packageName + ".nativework", file)
            val length = requireNotNull(resolver.openFileDescriptor(uri, "r")).use { it.statSize }
            check(length == file.length() && length > 0L) { "The editor must be able to read its exact test video." }
            return VideoFixture(uri, file)
        } catch (failure: Throwable) {
            if (!file.delete()) failure.addSuppressed(IllegalStateException("The owned test video was not removed."))
            throw failure
        }
    }

    private fun visibleGifFrameLabel(): String {
        return rule.onAllNodesWithText("Frame ", substring = true)
            .fetchSemanticsNodes()
            .flatMap { node ->
                if (SemanticsProperties.Text in node.config) {
                    node.config[SemanticsProperties.Text].map { it.text }
                } else emptyList()
            }
            .single { it.startsWith("Frame ") && " of " in it }
    }

    private fun pressBackThroughDispatcher() {
        rule.runOnIdle {
            rule.activity.onBackPressedDispatcher.onBackPressed()
        }
        rule.waitForIdle()
    }

    private fun waitForTextOrTimeout(text: String, timeoutMillis: Long): Boolean = try {
        rule.waitUntil(timeoutMillis) {
            rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        true
    } catch (_: ComposeTimeoutException) {
        false
    }

    private fun awaitVisibleCollageAfterTile() {
        val parentHeader = rule.onNodeWithText("Collage ▾", substring = false)
        rule.waitUntil(15_000) {
            check(
                rule.onAllNodesWithText("Could not close the tile draft. Your edits are still open.")
                    .fetchSemanticsNodes().isEmpty(),
            ) { "Tile draft retirement failed." }
            check(
                rule.onAllNodesWithText("Could not retain the completed tile edit.", substring = true)
                    .fetchSemanticsNodes().isEmpty(),
            ) { "Tile edit checkpoint publication failed." }
            parentHeader.isDisplayed() && rule.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isEmpty()
        }
        parentHeader.assertIsDisplayed()
    }

    private fun singlePhotoPicker(uri: Uri, exportDestination: Uri? = null): ActivityResultRegistryOwner =
        object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?
                ) {
                    val result = when (contract) {
                        is ActivityResultContracts.PickVisualMedia -> uri
                        is ActivityResultContracts.StartActivityForResult -> {
                            val request = input as Intent
                            check(request.action == Intent.ACTION_CREATE_DOCUMENT)
                            assertEquals("image/png", request.type)
                            assertEquals("GZEditorPro_Pro.png", request.getStringExtra(Intent.EXTRA_TITLE))
                            requireNotNull(exportDestination)
                        }
                        else -> error("Unexpected activity result: $contract")
                    }
                    dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(result))
                }
            }
        }

    private fun withLoadedRegular(
        width: Int = 96,
        height: Int = 64,
        colorAt: ((Int, Int) -> Int)? = null,
        exportDestination: Uri? = null,
        handoffSource: Boolean = false,
        storage: Context? = null,
        test: (Uri, ByteArray) -> Unit
    ) {
        val load: (Uri, ByteArray) -> Unit = { uri, original ->
            val mounted = mutableStateOf(true)
            var contentSet = false
            Closeable {
                if (contentSet) {
                    rule.runOnIdle { mounted.value = false }
                    rule.waitForIdle()
                }
            }.use {
                val picker = singlePhotoPicker(uri, exportDestination)
                rule.setContent {
                    val context = storage ?: LocalContext.current
                    CompositionLocalProvider(
                        LocalContext provides context,
                        LocalActivityResultRegistryOwner provides picker
                    ) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            if (mounted.value) PhotoEditorScreen()
                        }
                    }
                }
                contentSet = true
                command("New Photo")
                rule.waitUntil(15_000) {
                    rule.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isNotEmpty()
                }
                test(uri, original)
            }
        }
        val label = "gz-back-regular-" + System.nanoTime()
        if (handoffSource) withHandoffPhoto(label, width, height, colorAt, load)
        else withOwnedPhoto(label, width, height, colorAt) { uri ->
            load(uri, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
        }
    }

    private fun requestProHandoff() {
        rule.onNodeWithContentDescription("Choose editing workspace").assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
        rule.onNodeWithText("Photo editing Pro", substring = false).assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
        rule.onNodeWithText("Bring current work", substring = false).performScrollTo().assertIsDisplayed().assertIsEnabled()
    }

    private fun acceptProHandoff(source: Uri, expected: ByteArray) {
        assertArrayEquals("Source PNG changed before bringing it into Pro", expected,
            requireNotNull(resolver.openInputStream(source)).use { it.readBytes() })
        fun dialogText(): Set<String> = rule.onAllNodes(hasAnyAncestor(isDialog())).fetchSemanticsNodes()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
            .map { it.text }.toSet()
        val initialText = dialogText()
        rule.onNodeWithText("Bring current work", substring = false).performScrollTo()
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        var preparingWasShown = false
        try {
            rule.waitUntil(15_000) {
                if (rule.onAllNodesWithText("Photo Pro ▾").fetchSemanticsNodes().isNotEmpty()) true
                else {
                    val currentText = dialogText()
                    preparingWasShown = preparingWasShown || "Preparing the workspace…" in currentText
                    val changes = currentText - initialText - "Preparing the workspace…"
                    check(changes.isEmpty()) { "Regular to Pro handoff failed for $source: ${changes.joinToString()}" }
                    false
                }
            }
        } catch (timeout: ComposeTimeoutException) {
            val visibleText = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
                .fetchSemanticsNodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                .map { it.text }.distinct().take(32)
            val proMounted = rule.onAllNodesWithContentDescription("Pro editable composition")
                .fetchSemanticsNodes().isNotEmpty()
            throw AssertionError(
                "Regular to Pro did not complete within 15 s. Preparing shown=$preparingWasShown, " +
                    "Pro canvas mounted=$proMounted, dialog=${dialogText()}, editor text=$visibleText",
                timeout
            )
        }
    }

    private fun photoSample(node: SemanticsNodeInteraction): Int {
        val frame = node.captureToImage().asAndroidBitmap()
        val fittedWidth = minOf(frame.width, frame.height * 3 / 2)
        val sampleX = (frame.width - fittedWidth) / 2 + fittedWidth * 3 / 4
        return frame.getPixel(sampleX, frame.height / 2)
    }

    private fun pixelDistance(left: Int, right: Int): Int =
        kotlin.math.abs(Color.red(left) - Color.red(right)) +
            kotlin.math.abs(Color.green(left) - Color.green(right)) +
            kotlin.math.abs(Color.blue(left) - Color.blue(right))

    private fun mountTile(
        uri: Uri,
        onDone: (CollagePhoto) -> Unit,
        onCancel: () -> Unit,
        replacementUri: Uri = uri
    ) {
        val picker = singlePhotoPicker(replacementUri)
        rule.setContent {
            var editing by remember { mutableStateOf(true) }
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    if (editing) {
                        PhotoEditorScreen(
                            initialCollagePhoto = CollagePhoto(uri.toString()),
                            onDoneCollagePhoto = {
                                onDone(it)
                                editing = false
                            },
                            onCancelCollagePhoto = {
                                onCancel()
                                editing = false
                            }
                        )
                    } else {
                        Text("Tile host")
                    }
                }
            }
        }
        rule.waitUntil(15_000) {
            rule.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun withSelectedCollageTile(
        initial: CollageDocument,
        replacementUri: Uri? = null,
        onDocument: (CollageDocument) -> Unit,
        test: () -> Unit
    ) {
        val picker = singlePhotoPicker(
            replacementUri ?: Uri.parse(initial.photos[1].uri)
        )
        val mounted = mutableStateOf(true)
        var contentSet = false
        try {
            rule.setContent {
                var document by remember { mutableStateOf(initial) }
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        if (mounted.value) {
                            CollageWorkspaceScreen(
                                document = document,
                                onDocument = {
                                    document = it
                                    onDocument(it)
                                },
                                onBack = {}
                            )
                        }
                    }
                }
            }
            contentSet = true
            rule.onNodeWithTag("collage-sections").performScrollToNode(hasText("Photos"))
            rule.onNode(hasText("Photos", substring = false) and hasClickAction()).performClick()
            rule.onNodeWithText("Photo 2").performClick()
            rule.onNodeWithTag("collage-tile-actions")
                .performScrollToNode(hasText("Edit selected"))
            rule.onNodeWithText("Edit selected").performClick()
            rule.waitUntil(15_000) {
                rule.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isNotEmpty()
            }
            if (replacementUri != null) {
                command("New Photo")
                rule.waitUntil(15_000) {
                    rule.onAllNodesWithText("Media opened").fetchSemanticsNodes().isNotEmpty()
                }
            }
            test()
        } finally {
            if (contentSet) {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
            }
        }
    }

    private fun withCollageFixtures(test: (Uri, Uri, Uri) -> Unit) = withOwnedPhotoFolder { folder ->
        val entry = createPhoto(folder, "entry")
        val neighbor = createPhoto(folder, "neighbor")
        val replacement = createPhoto(folder, "replacement")
        test(entry, neighbor, replacement)
    }

    @Test fun loadedRegularProGifBackRestoresProThenLoadedRegular() {
        val root = Files.createTempDirectory(
            instrumentation.targetContext.cacheDir.toPath(), "back-workspace-"
        ).toFile()
        Closeable {
            check(root.deleteRecursively()) { "Could not remove the owned Back workspace." }
        }.use {
            val files = File(root, "files").apply { check(mkdir()) }
            val cache = File(root, "cache").apply { check(mkdir()) }
            val storage = object : ContextWrapper(rule.activity) {
                override fun getFilesDir(): File = files
                override fun getCacheDir(): File = cache
            }
            verifyRegularProGifBack(storage)
        }
    }

    private fun assertNoWorkspaceDialog(boundary: String) {
        val count = rule.onAllNodes(isDialog()).fetchSemanticsNodes().size
        if (count == 0) return
        val texts = rule.onAllNodes(hasAnyAncestor(isDialog()), useUnmergedTree = true)
            .fetchSemanticsNodes().flatMap { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
            }
        assertEquals("$boundary must have no dialogs. Dialog text $texts", 0, count)
    }

    private fun verifyRegularProGifBack(storage: Context) =
        withLoadedRegular(handoffSource = true, storage = storage) { uri, original ->
            assertNoWorkspaceDialog("Initial Regular workspace")
            rule.onNodeWithText("Golden").performClick()
            rule.onNodeWithContentDescription("Undo").assertIsEnabled()
            requestProHandoff()
            acceptProHandoff(uri, original)
            rule.onNodeWithText("Photo Pro ▾").assertIsDisplayed()

            rule.openProTool("Layers")
            rule.onNodeWithText("+ Add layer").performScrollTo().performClick()
            rule.onNodeWithText("Shape layer", substring = false).performClick()
            rule.onNodeWithText("Shapes · Shape layer 2 · Shape", substring = false).assertIsDisplayed()
            rule.openProTool("Transform")
            rule.onNodeWithText("Transform · Shape layer 2 · Shape", substring = false).assertIsDisplayed()
            rule.onNodeWithContentDescription("Undo").assertIsEnabled()
            rule.waitUntil(15_000) {
                rule.onAllNodesWithContentDescription("Pro editable composition")
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }

            val canvas = rule.onNodeWithTag("pro-canvas")
            val defaultViewport = ProViewport()
            canvas.performTouchInput {
                val radius = minOf(width, height) * .13f
                down(0, center - Offset(radius, 0f))
                down(1, center + Offset(radius, 0f))
                updatePointerTo(0, center - Offset(2 * radius, 0f))
                updatePointerTo(1, center + Offset(2 * radius, 0f))
                move()
                up(0)
                up(1)
            }
            rule.waitUntil(15_000) {
                canvas.fetchSemanticsNode().config[ProViewportSemanticsKey] !=
                    defaultViewport
            }
            val proViewport =
                canvas.fetchSemanticsNode().config[ProViewportSemanticsKey]

            rule.onNodeWithContentDescription("Choose editing workspace").performClick()
            rule.onNodeWithText("GIF maker").performClick()
            rule.onNodeWithText("Unsaved Pro changes").assertIsDisplayed()
            saveDeparture("pro", expectedDestination = "GIF ▾", storage = storage)
            rule.onNodeWithText("GIF ▾").assertIsDisplayed()

            pressBackThroughDispatcher()
            rule.onNodeWithText("Photo Pro ▾").assertIsDisplayed()
            rule.onNodeWithTag("pro-canvas").assert(SemanticsMatcher.expectValue(
                SemanticsProperties.StateDescription, "Selected Shape layer 2, Shape"))
            rule.onNodeWithText("Transform · Shape layer 2 · Shape", substring = false).assertIsDisplayed()
            rule.onNodeWithContentDescription("Undo").assertIsEnabled()
            assertEquals(
                proViewport,
                rule.onNodeWithTag("pro-canvas").fetchSemanticsNode()
                    .config[ProViewportSemanticsKey]
            )
            rule.onNodeWithContentDescription("Undo").performClick()
            rule.openProTool("Layers")
            rule.onNodeWithTag("pro-layer-0").performScrollTo().assertIsDisplayed()
            rule.onNodeWithTag("pro-layer-1").assertDoesNotExist()
            rule.onNodeWithContentDescription("Redo").performClick()
            rule.onNodeWithTag("pro-layer-0").assertExists()
            rule.onNodeWithTag("pro-layer-1").performScrollTo().assertIsDisplayed()
                .assert(hasText("Shape layer 2", substring = false))
            assertNoWorkspaceDialog("Returned Pro workspace after Redo")
            rule.onNodeWithText("Photo Pro ▾").assertIsDisplayed()

            pressBackThroughDispatcher()
            rule.onNodeWithText("Photo ▾").assertIsDisplayed()
            rule.onNodeWithTag("photo-tools").assertIsDisplayed()
            rule.onNodeWithContentDescription("Undo").assertIsEnabled()
        }

    @Test fun videoGifBackRestoresTabPausedPlayheadAndHistoryOwner(): Unit = createVideoFixture().use { video ->
        val picker = singlePhotoPicker(video.uri)
        val mounted = mutableStateOf(true)
        try {
            rule.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        if (mounted.value) PhotoEditorScreen()
                    }
                }
            }
            rule.onNodeWithContentDescription("Choose editing workspace").performClick()
            rule.onNodeWithText("Photo editing Pro").performClick()
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Photo Pro ▾").fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithContentDescription("Choose editing workspace").performClick()
            rule.onNodeWithText("GIF maker").performClick()
            command("Open video…")
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Play").fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithText("Reverse").performClick()
            rule.onNodeWithContentDescription("Undo").assertIsEnabled()

            rule.onNodeWithContentDescription("Scrub GIF frames")
                .performSemanticsAction(SemanticsActions.SetProgress) { setProgress ->
                    check(setProgress(5f))
                }
            rule.waitUntil(15_000) { !visibleGifFrameLabel().startsWith("Frame 1 ") }
            val playhead = visibleGifFrameLabel()

            rule.onNodeWithText("Playback").performClick()
            rule.onNodeWithText("Source timing").assertIsDisplayed()

            rule.onNodeWithContentDescription("Choose editing workspace").performClick()
            rule.onNodeWithText("Photo editing Pro").performClick()
            saveDeparture("gif")
            rule.onNodeWithText("Photo Pro ▾").assertIsDisplayed()

            pressBackThroughDispatcher()
            rule.onNodeWithText("GIF ▾").assertIsDisplayed()
            rule.onNodeWithText("Source timing").assertIsDisplayed()
            rule.onNodeWithText("Play").assertIsDisplayed()
            rule.onNodeWithContentDescription("Undo").assertIsEnabled()
            rule.onNodeWithText("Timeline").performClick()
            assertEquals(playhead, visibleGifFrameLabel())

            rule.onNodeWithText("Playback").performClick()
            rule.onNodeWithText("Play").performClick()
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Pause").fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithContentDescription("Choose editing workspace").performClick()
            rule.onNodeWithText("Photo editing Pro").performClick()
            rule.onNodeWithText("Photo Pro ▾").assertIsDisplayed()
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("GIF maker").fetchSemanticsNodes().isEmpty()
            }
            pressBackThroughDispatcher()
            rule.onNodeWithText("GIF ▾").assertIsDisplayed()
            rule.onNodeWithText("Source timing").assertIsDisplayed()
            rule.onNodeWithText("Play").assertIsDisplayed()

            rule.onNodeWithText("Reverse").assertIsSelected()
            rule.onNodeWithContentDescription("Undo").performClick()
            rule.onNodeWithText("Reverse").assertIsNotSelected()
            rule.onNodeWithContentDescription("Redo").performClick()
            rule.onNodeWithText("Reverse").assertIsSelected()
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
        }
    }

    @Test fun collageBackRestoresSelectedTileSectionAndUndoOwner() =
        withCollageFixtures { entry, neighbor, _ ->
            val initial = CollageDocument(photos = listOf(
                CollagePhoto(entry.toString()),
                CollagePhoto(neighbor.toString())
            ))
            val mounted = mutableStateOf(true)
            var latest = initial
            var contentSet = false
            try {
                rule.setContent {
                    var document by remember { mutableStateOf(initial) }
                    var session by remember { mutableStateOf(CollageWorkspaceSession()) }
                    var collageVisible by remember { mutableStateOf(true) }
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        if (mounted.value) {
                            if (collageVisible) {
                                CollageWorkspaceScreenContent(
                                    document = document,
                                    onDocument = {
                                        document = it
                                        latest = it
                                    },
                                    onBack = { collageVisible = false },
                                    onSwitch = { _ -> collageVisible = false },
                                    session = session,
                                    onSession = { session = it }
                                )
                            } else {
                                BackHandler { collageVisible = true }
                                Text("Other workspace")
                            }
                        }
                    }
                }
                contentSet = true
                rule.waitUntil(15_000) {
                    rule.onAllNodesWithContentDescription("Photo collage preview")
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }
                rule.onNodeWithTag("collage-sections")
                    .performScrollToNode(hasText("Photos"))
                rule.onNode(hasText("Photos", substring = false) and hasClickAction()).performClick()
                rule.onNodeWithText("Photo 2").performClick()
                rule.onNodeWithTag("collage-sections")
                    .performScrollToNode(hasText("Spacing"))
                rule.onNodeWithText("Spacing").performClick()
                rule.onNodeWithText("Outside margin").performClick()
                rule.onNodeWithContentDescription("Adjust Outside margin")
                    .performSemanticsAction(SemanticsActions.SetProgress) { setProgress ->
                        check(setProgress(.06f))
                    }
                rule.waitUntil(15_000) {
                    rule.onAllNodesWithText("Updating", substring = true)
                        .fetchSemanticsNodes()
                        .isEmpty()
                }

                pressBackThroughDispatcher()
                saveDeparture("collage")
                rule.onNodeWithText("Other workspace").assertIsDisplayed()
                pressBackThroughDispatcher()
                rule.onNodeWithContentDescription("Adjust Outside margin").assertIsDisplayed()
                rule.onNodeWithContentDescription("Undo").assertIsEnabled()
                rule.onNodeWithContentDescription("Undo").performClick()
                rule.runOnIdle {
                    assertEquals(initial.layout.margin, latest.layout.margin)
                }

                rule.onNodeWithTag("collage-sections")
                    .performScrollToNode(hasText("Photos"))
                rule.onNode(hasText("Photos", substring = false) and hasClickAction()).performClick()
                rule.onNodeWithText("Edit selected").performClick()
                rule.waitUntil(15_000) {
                    rule.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isNotEmpty()
                }
                rule.onNodeWithText("Golden").performClick()
                rule.onNodeWithText("Done").performClick()
                rule.runOnIdle {
                    assertEquals(EditDocument(), latest.photos[0].edits)
                    assertNotEquals(EditDocument(), latest.photos[1].edits)
                }
            } finally {
                if (contentSet) {
                    rule.runOnIdle { mounted.value = false }
                    rule.waitForIdle()
                }
            }
        }

    @Test fun photoGifBackRestoresToolFrameAndExactTimingUndo() =
        withCollageFixtures { entry, neighbor, _ ->
            val initial = GifDocument(
                frames = listOf(entry.toString(), neighbor.toString()),
                delayMs = 350
            )
            val mounted = mutableStateOf(true)
            var latest = initial
            var contentSet = false
            try {
                rule.setContent {
                    var document by remember { mutableStateOf(initial) }
                    var session by remember {
                        mutableStateOf(
                            GifWorkspaceSession(route = GifWorkspaceRoute.PHOTOS)
                        )
                    }
                    var gifVisible by remember { mutableStateOf(true) }
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        if (mounted.value) {
                            if (gifVisible) {
                                GifMakerScreenContent(
                                    document = document,
                                    onDocument = {
                                        document = it
                                        latest = it
                                    },
                                    onBack = { gifVisible = false },
                                    onSwitch = { _ -> gifVisible = false },
                                    session = session,
                                    onSession = { session = it }
                                )
                            } else {
                                BackHandler { gifVisible = true }
                                Text("Other workspace")
                            }
                        }
                    }
                }
                contentSet = true
                rule.onNode(hasText("Photos", substring = false) and hasClickAction()).performClick()
                rule.onNodeWithText("Photo 2").performClick()
                rule.onNodeWithText("Timing").performClick()
                rule.onNodeWithContentDescription("Photo GIF frame duration")
                    .performSemanticsAction(SemanticsActions.SetProgress) { setProgress ->
                        check(setProgress(800f))
                    }
                rule.onNodeWithText("Frame duration: 800 ms").assertIsDisplayed()

                pressBackThroughDispatcher()
                saveDeparture("gif")
                rule.onNodeWithText("Other workspace").assertIsDisplayed()
                pressBackThroughDispatcher()
                rule.onNodeWithText("Frame duration: 800 ms").assertIsDisplayed()
                rule.onNodeWithContentDescription("Undo").assertIsEnabled()
                rule.onNodeWithContentDescription("Undo").performClick()
                rule.onNodeWithText("Frame duration: 350 ms").assertIsDisplayed()

                rule.onNode(hasText("Photos", substring = false) and hasClickAction()).performClick()
                rule.onNodeWithText("Remove photo").performClick()
                rule.runOnIdle {
                    assertEquals(listOf(entry.toString()), latest.frames)
                }
            } finally {
                if (contentSet) {
                    rule.runOnIdle { mounted.value = false }
                    rule.waitForIdle()
                }
            }
        }

    @Test fun emptyProVisitWithoutRegularPhotoDoesNotSuppressLaterHandoff() =
        withHandoffPhoto("gz-back-pro-seed-" + System.nanoTime()) { uri, original ->
            val picker = singlePhotoPicker(uri)
            val mounted = mutableStateOf(true)
            var contentSet = false
            Closeable {
                if (contentSet) {
                    rule.runOnIdle { mounted.value = false }
                    rule.waitForIdle()
                }
            }.use {
                rule.setContent {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            if (mounted.value) PhotoEditorScreen()
                        }
                    }
                }
                contentSet = true

                rule.onNodeWithContentDescription("Choose editing workspace").performClick()
                rule.onNodeWithText("Photo editing Pro").performClick()
                rule.waitUntil(15_000) {
                    rule.onAllNodesWithText("Open a photo or create a canvas from Options.").fetchSemanticsNodes().isNotEmpty()
                }
                pressBackThroughDispatcher()
                rule.onNodeWithText("Photo ▾").assertIsDisplayed()

                command("New Photo")
                rule.waitUntil(15_000) {
                    rule.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isNotEmpty()
                }
                requestProHandoff()
                acceptProHandoff(uri, original)
                rule.onNode(hasText("Original photo · Image", substring = true) and
                    hasAnyAncestor(hasTestTag("workspace-tools-bar"))).assertIsDisplayed()
            }
        }

    @Test fun declinedHandoffOpensBlankProAndExplicitRegularSwitchRestoresTheDraft() =
        withLoadedRegular { uri, original ->
            val name = "before-discard-" + System.nanoTime().toString().takeLast(12)
            val context = instrumentation.targetContext
            assertTrue(ProjectStore.save(context, name, uri, EditDocument()))
            savedFixtures += "photo" to name

            rule.onNodeWithText("Golden").performClick()
            requestProHandoff()
            rule.onNodeWithText("Cancel", substring = false).performClick()
            rule.onNodeWithText("Bring current work", substring = false).assertDoesNotExist()
            rule.onNodeWithTag("photo-tools").assertIsDisplayed()
            rule.onNodeWithContentDescription("Undo").assertIsEnabled()

            requestProHandoff()
            rule.onNodeWithText("Discard", substring = false).performClick()
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Open a photo or create a canvas from Options.", substring = false)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithText("Original photo", substring = true).assertDoesNotExist()
            rule.onNodeWithContentDescription("Choose editing workspace").performClick()
            rule.onNodeWithText("Photo editing", substring = false).performClick()
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Photo ▾", substring = false).fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithTag("photo-tools").assertDoesNotExist()
            rule.onNodeWithContentDescription("Undo").assertIsNotEnabled()
            assertEquals(EditDocument(), requireNotNull(ProjectStore.loadNamed(context, name)).content.document)

            command("Open project…")
            rule.waitUntil(15_000) { rule.onAllNodesWithText(name, substring = false).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText(name, substring = false).performClick()
            rule.onNodeWithText("Open project", substring = false).performClick()
            rule.waitUntil(15_000) { rule.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithContentDescription("Undo").assertIsNotEnabled()
            assertArrayEquals(original, resolver.openInputStream(uri)!!.use { it.readBytes() })
        }

    @Test fun acceptedHandoffRendersTheCurrentEditedPhotoInPro() = withLoadedRegular(handoffSource = true) { uri, original ->
        val regular = rule.onNodeWithContentDescription("Photo editing canvas", substring = true)
        val before = photoSample(regular)
        rule.onNodeWithText("Golden").performClick()
        rule.waitUntil(15_000) { pixelDistance(photoSample(regular), before) > 16 }
        val edited = photoSample(regular)
        requestProHandoff()
        acceptProHandoff(uri, original)
        rule.onNode(hasText("Original photo · Image", substring = true) and
            hasAnyAncestor(hasTestTag("workspace-tools-bar"))).assertIsDisplayed()
        rule.waitUntil(15_000) {
            val preview = rule.onAllNodesWithContentDescription("Pro editable composition")
            preview.fetchSemanticsNodes().isNotEmpty() && pixelDistance(photoSample(preview[0]), edited) <= 8
        }
        pressBackThroughDispatcher()
        rule.onNodeWithTag("photo-tools").assertIsDisplayed()
        rule.waitUntil(15_000) { pixelDistance(photoSample(regular), edited) <= 8 }
        rule.onNodeWithContentDescription("Undo").performClick()
        rule.waitUntil(15_000) { pixelDistance(photoSample(regular), before) <= 8 }
        assertArrayEquals(original, resolver.openInputStream(uri)!!.use { it.readBytes() })
    }

    @Test fun offCenterCropAndLookSurviveRegularProHandoffAndProjectSave() =
        withOwnedPhoto("gz-pro-exact-export-" + System.nanoTime(), width = 1, height = 1) { output ->
            verifyExactHandoffExport(output)
        }

    private fun verifyExactHandoffExport(output: Uri) =
        withLoadedRegular(width = 120, height = 80, exportDestination = output, handoffSource = true, colorAt = { x, y ->
            val column = x / 20
            val row = y / 20
            Color.rgb(32 + 34 * column, 32 + 52 * row, 28 + 33 * ((column + row * 2) % 6))
        }) { uri, sourceBytes ->
            val context = instrumentation.targetContext
            val name = "crop-handoff-" + System.nanoTime().toString().takeLast(10)
            val original = ImagePipeline.decode(resolver, uri, 120, 9_600)
            // An 80x80 centered square starts at x=20. The drag below moves it 12px right.
            // Build the expected crop directly from source pixels, independently of CropMath.
            val cropped = Bitmap.createBitmap(original, 32, 0, 80, 80)
            val look = Looks.all.single { it.name == "Golden" }.grade
            val expected = ImagePipeline.render(cropped, EditDocument(grade = look))
            val probes = listOf(.15f, .4f, .65f, .9f)
            fun exportAndCheck() {
                rule.onNodeWithText("Options").performClick()
                rule.onNodeWithText("Export image…").performClick()
                rule.onNodeWithText("Output: 80 × 80 pixels").performScrollTo().assertIsDisplayed()
                if (rule.onAllNodesWithText("JPEG · JPG", substring = true).fetchSemanticsNodes().isNotEmpty()) {
                    rule.onNodeWithText("JPEG · JPG", substring = true).performScrollTo().performClick()
                    rule.onNodeWithText("PNG · Lossless").performClick()
                }
                rule.onNodeWithText("Save PNG").performClick()
                rule.waitUntil(30_000) {
                    rule.onAllNodesWithText("Exported 80 × 80.", substring = true).fetchSemanticsNodes().isNotEmpty()
                }
                val decoded = requireNotNull(resolver.openInputStream(output)?.use { BitmapFactory.decodeStream(it) })
                try {
                    assertEquals(80, decoded.width)
                    assertEquals(80, decoded.height)
                    for (y in probes) for (x in probes) {
                        val column = (x * 80).toInt()
                        val row = (y * 80).toInt()
                        assertTrue("Export pixel $column,$row changed",
                            pixelDistance(decoded.getPixel(column, row), expected.getPixel(column, row)) <= 12)
                    }
                } finally {
                    decoded.recycle()
                }
            }
            fun matchesEditedCrop(node: SemanticsNodeInteraction): Boolean {
                val shown = node.captureToImage().asAndroidBitmap()
                val edge = minOf(shown.width, shown.height)
                val left = (shown.width - edge) / 2
                val top = (shown.height - edge) / 2
                return try {
                    probes.all { y ->
                        probes.all { x ->
                            val actual = shown.getPixel(left + (x * edge).toInt(), top + (y * edge).toInt())
                            val reference = expected.getPixel((x * 80).toInt(), (y * 80).toInt())
                            pixelDistance(actual, reference) <= 12
                        }
                    }
                } finally {
                    shown.recycle()
                }
            }

            try {
                val tools = rule.onNodeWithTag("photo-tools")
                tools.performScrollToNode(hasText("Crop"))
                rule.onNodeWithText("Crop").performClick()
                rule.onNodeWithText("1:1").performScrollTo().performClick()
                rule.waitUntil(15_000) { rule.onAllNodesWithTag("crop-frame").fetchSemanticsNodes().isNotEmpty() }
                val gutter = with(rule.density) { 16.dp.roundToPx() }
                rule.onNodeWithTag("crop-frame").performTouchInput {
                    val fittedWidth = minOf(
                        (width - 2 * gutter).toFloat(), (height - 2 * gutter) * (120f / 80f)
                    )
                    down(center)
                    moveTo(center + Offset(fittedWidth / 10f, 0f))
                    up()
                }
                tools.performScrollToNode(hasText("Looks"))
                rule.onNodeWithText("Looks").performClick()
                rule.onNodeWithText("Golden").performClick()
                val regular = rule.onNodeWithContentDescription("Photo editing canvas", substring = true)
                // Exclude chrome from the full-photo pixel grid. Reopen it to choose Pro.
                regular.performSemanticsAction(SemanticsActions.OnClick)
                rule.waitUntil(15_000) { matchesEditedCrop(regular) }
                regular.performSemanticsAction(SemanticsActions.OnClick)

                requestProHandoff()
                acceptProHandoff(uri, sourceBytes)
                rule.waitUntil(15_000) {
                    val previews = rule.onAllNodesWithContentDescription("Pro editable composition")
                    previews.fetchSemanticsNodes().isNotEmpty() && matchesEditedCrop(previews[0])
                }
                rule.onNodeWithText("Options").performClick()
                rule.onNodeWithText("Save project").performClick()
                rule.onNode(hasSetTextAction()).performTextInput(name)
                rule.onNodeWithText("Save", ignoreCase = true).performClick()
                rule.waitUntil(15_000) {
                    rule.onAllNodesWithText("Save Pro project").fetchSemanticsNodes().isEmpty() &&
                        ProStore.names(context).contains(name)
                }
                val saved = requireNotNull(ProStore.load(context, name))
                val layer = saved.layers.single()
                assertEquals(uri.toString(), layer.uri)
                assertEquals(1f, saved.canvasAspectRatio, .001f)
                assertEquals(1f, layer.aspect, .001f)
                assertEquals(CropRatio.SQUARE, layer.edits.crop)
                assertTrue(layer.edits.cropFrameRatioLocked)
                assertEquals(look, layer.edits.grade)
                val frame = requireNotNull(layer.edits.cropFrame)
                assertEquals(32f / 120f, frame.left, .01f)
                assertEquals(112f / 120f, frame.right, .01f)
                assertEquals(0f, frame.top, .001f)
                assertEquals(1f, frame.bottom, .001f)

                exportAndCheck()
                rule.onNodeWithText("Options").performClick()
                rule.onNodeWithText("Open project…").performClick()
                rule.waitUntil(15_000) { rule.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty() }
                rule.onNodeWithText(name).performScrollTo().performClick()
                rule.waitUntil(15_000) {
                    rule.onAllNodesWithText(name, substring = false).fetchSemanticsNodes().isEmpty() &&
                        rule.onAllNodes(hasContentDescription("Choose editing workspace") and isEnabled())
                            .fetchSemanticsNodes().isNotEmpty()
                }
                rule.waitUntil(15_000) {
                    val previews = rule.onAllNodesWithContentDescription("Pro editable composition")
                    previews.fetchSemanticsNodes().isNotEmpty() && matchesEditedCrop(previews[0])
                }
                exportAndCheck()

                pressBackThroughDispatcher()
                rule.onNodeWithTag("photo-tools").assertIsDisplayed()
                regular.performSemanticsAction(SemanticsActions.OnClick)
                rule.waitUntil(15_000) { matchesEditedCrop(regular) }
                assertArrayEquals(sourceBytes, resolver.openInputStream(uri)!!.use { it.readBytes() })
            } finally {
                ProStore.delete(context, name)
                if (expected !== cropped) expected.recycle()
                cropped.recycle()
                original.recycle()
            }
        }

    @Test fun portraitCropTopAndBottomEdgesStayReachableWithEditorControlsVisible() =
        withLoadedRegular(width = 64, height = 120) { uri, original ->
            rule.onNodeWithTag("photo-tools").performScrollToNode(hasText("Crop"))
            rule.onNodeWithText("Crop").performClick()
            rule.waitUntil(15_000) { rule.onAllNodesWithTag("crop-frame").fetchSemanticsNodes().isNotEmpty() }
            val overlay = rule.onNodeWithTag("crop-frame")
            val frame = overlay.fetchSemanticsNode().boundsInRoot
            val gutter = with(rule.density) { 16.dp.roundToPx() }
            val topControl = rule.onNodeWithTag("workspace-header").fetchSemanticsNode().boundsInRoot
            val bottomControls = rule.onNodeWithTag("photo-tools").fetchSemanticsNode().boundsInRoot
            assertTrue(frame.top >= topControl.bottom - 1f)
            assertTrue(frame.bottom <= bottomControls.top + 1f)

            fun dragEdge(top: Boolean) {
                overlay.performTouchInput {
                    val fittedHeight = minOf(
                        (height - 2 * gutter).toFloat(), (width - 2 * gutter) * (120f / 64f)
                    )
                    val inset = (height - fittedHeight) / 2f
                    val direction = if (top) 1f else -1f
                    val border = if (top) inset else height - inset
                    val start = Offset(center.x, border - direction * gutter * .75f)
                    down(start)
                    moveTo(start + Offset(0f, direction * fittedHeight / 10f))
                    up()
                }
            }
            val undo = rule.onNodeWithContentDescription("Undo")
            undo.assertIsNotEnabled()
            dragEdge(top = true)
            undo.assertIsEnabled()
            dragEdge(top = false)
            undo.performClick()
            undo.assertIsEnabled()
            undo.performClick()
            undo.assertIsNotEnabled()
            rule.onNodeWithTag("photo-tools").assertIsDisplayed()
            assertArrayEquals(original, resolver.openInputStream(uri)!!.use { it.readBytes() })
        }

    @Test fun sourceMatchedProCanvasSurvivesAProjectRoundTrip() {
        val original = ProDocument(
            layers = listOf(ProLayer(uri = "content://fixture/original", aspect = 1.5f)),
            background = ProBackground.TRANSPARENT,
            sourceAspectRatio = 1.5f
        )
        val restored = requireNotNull(ProStore.decode(ProStore.encode(original)))
        assertEquals(original, restored)
        assertEquals(96 to 64, ProMath.dimensions(restored, 96, 24_000_000L))
    }

    @Test fun cleanLoadedRegularBackReturnsToEmptyStart() = withLoadedRegular { uri, original ->
        pressBackThroughDispatcher()
        rule.onNodeWithText("Choose Options → New Photo to begin.").assertIsDisplayed()
        rule.onNodeWithText("Create collage").assertDoesNotExist()
        rule.onNodeWithTag("photo-tools").assertDoesNotExist()
        assertArrayEquals(original, resolver.openInputStream(uri)!!.use { it.readBytes() })
    }

    @Test fun dirtyLoadedRegularBackCanStayOrDiscardWithoutChangingSource() =
        withLoadedRegular { uri, original ->
            rule.onNodeWithText("Golden").performClick()
            rule.waitUntil(15_000) {
                try {
                    rule.onNodeWithContentDescription("Undo").assertIsEnabled()
                    true
                } catch (_: AssertionError) {
                    false
                }
            }
            rule.onNodeWithContentDescription("Undo").assertIsEnabled()
            pressBackThroughDispatcher()
            rule.onNodeWithText("Unsaved changes").assertIsDisplayed()

            rule.onNodeWithText("Cancel").performClick()
            rule.onNodeWithTag("photo-tools").assertIsDisplayed()

            pressBackThroughDispatcher()
            rule.onNodeWithText("Discard").performClick()
            rule.onNodeWithText("Choose Options → New Photo to begin.").assertIsDisplayed()
        rule.onNodeWithText("Create collage").assertDoesNotExist()
            rule.onNodeWithTag("photo-tools").assertDoesNotExist()
            assertArrayEquals(original, resolver.openInputStream(uri)!!.use { it.readBytes() })
        }

    @Test fun cleanTileBackCancelsWithoutApplying() =
        withOwnedPhoto("gz-back-clean-tile-" + System.nanoTime()) { uri ->
            var doneCount = 0
            var cancelCount = 0
            mountTile(uri, onDone = { doneCount++ }, onCancel = { cancelCount++ })
            pressBackThroughDispatcher()
            rule.onNodeWithText("Tile host").assertIsDisplayed()
            rule.runOnIdle {
                assertEquals(0, doneCount)
                assertEquals(1, cancelCount)
            }
        }

    @Test fun dirtyTileBackDiscardsWithoutApplying() =
        withOwnedPhoto("gz-back-discard-tile-" + System.nanoTime()) { uri ->
            var doneCount = 0
            var cancelCount = 0
            mountTile(uri, onDone = { doneCount++ }, onCancel = { cancelCount++ })
            rule.onNodeWithText("Golden").performClick()
            pressBackThroughDispatcher()
            rule.onNodeWithText("Apply tile changes?").assertIsDisplayed()
            rule.onNodeWithText("Discard tile changes").performClick()
            rule.onNodeWithText("Tile host").assertIsDisplayed()
            rule.runOnIdle {
                assertEquals(0, doneCount)
                assertEquals(1, cancelCount)
            }
        }

    @Test fun dirtyTileBackAppliesExactlyOnce() =
        withOwnedPhoto("gz-back-apply-tile-" + System.nanoTime()) { uri ->
            var applied: CollagePhoto? = null
            var doneCount = 0
            var cancelCount = 0
            mountTile(uri, onDone = {
                doneCount++
                applied = it
            }, onCancel = { cancelCount++ })
            rule.onNodeWithText("Golden").performClick()
            pressBackThroughDispatcher()
            rule.onNodeWithText("Apply to tile").performClick()
            rule.onNodeWithText("Tile host").assertIsDisplayed()
            rule.runOnIdle {
                assertEquals(1, doneCount)
                assertEquals(0, cancelCount)
                assertNotNull(applied)
                assertNotEquals(EditDocument(), applied!!.edits)
            }
        }

    @Test fun savingStandaloneProjectDoesNotCleanActualTileDraft() =
        withCollageFixtures { entry, neighbor, _ ->
            val projectName = "Tile" + System.nanoTime()
            val initial = CollageDocument(photos = listOf(
                CollagePhoto(entry.toString()),
                CollagePhoto(neighbor.toString())
            ))
            var committed = initial
            var commitCount = 0
            try {
                withSelectedCollageTile(
                    initial = initial,
                    onDocument = {
                        committed = it
                        commitCount++
                    }
                ) {
                    rule.onNodeWithText("Golden").performClick()
                    command("Save photo project")
                    rule.onNode(hasSetTextAction()).performTextInput(projectName)
                    rule.onNodeWithText("Save").performClick()
                    val savedNotice = rule.onNodeWithText("Project saved on your phone")
                    rule.waitUntil(15_000) {
                        savedNotice.isDisplayed() &&
                            ProjectStore.loadNamed(instrumentation.targetContext, projectName) != null
                    }
                    savedNotice.assertIsDisplayed()

                    // Project naming can leave the system IME owning the first Back.
                    // Wait for the application prompt before deciding the IME consumed it.
                    pressBackThroughDispatcher()
                    if (!waitForTextOrTimeout("Apply tile changes?", 5_000)) {
                        pressBackThroughDispatcher()
                    }
                    rule.onNodeWithText("Apply tile changes?").assertIsDisplayed()
                    rule.onNodeWithText("Discard tile changes").performClick()
                    awaitVisibleCollageAfterTile()
                    rule.runOnIdle {
                        assertEquals(initial, committed)
                        assertEquals(0, commitCount)
                    }
                }
            } finally {
                ProjectStore.delete(instrumentation.targetContext, projectName)
            }
        }

    @Test fun replacedTileDiscardLeavesActualCollageUnchanged() =
        withCollageFixtures { entry, neighbor, replacement ->
            val initial = CollageDocument(photos = listOf(
                CollagePhoto(entry.toString()),
                CollagePhoto(neighbor.toString())
            ))
            var committed = initial
            var commitCount = 0
            withSelectedCollageTile(
                initial = initial,
                replacementUri = replacement,
                onDocument = {
                    committed = it
                    commitCount++
                }
            ) {
                pressBackThroughDispatcher()
                rule.onNodeWithText("Apply tile changes?").assertIsDisplayed()
                rule.onNodeWithText("Discard tile changes").performClick()
                awaitVisibleCollageAfterTile()
                rule.runOnIdle {
                    assertEquals(initial, committed)
                    assertEquals(0, commitCount)
                }
            }
        }

    @Test fun replacedTileKeepThenApplyChangesOnlySelectedActualTile() =
        withCollageFixtures { entry, neighbor, replacement ->
            val initial = CollageDocument(photos = listOf(
                CollagePhoto(entry.toString()),
                CollagePhoto(neighbor.toString())
            ))
            var committed = initial
            var commitCount = 0
            withSelectedCollageTile(
                initial = initial,
                replacementUri = replacement,
                onDocument = {
                    committed = it
                    commitCount++
                }
            ) {
                pressBackThroughDispatcher()
                rule.onNodeWithText("Apply tile changes?").assertIsDisplayed()
                rule.onNode(hasText("Cancel", substring = false) and hasAnyAncestor(isDialog())).performClick()
                rule.onNodeWithTag("photo-tools").assertIsDisplayed()

                pressBackThroughDispatcher()
                rule.onNodeWithText("Apply tile changes?").assertIsDisplayed()
                rule.onNodeWithText("Apply to tile").performClick()
                rule.onNodeWithText("Collage ▾").assertIsDisplayed()
                rule.runOnIdle {
                    assertEquals(1, commitCount)
                    assertEquals(initial.photos[0], committed.photos[0])
                    assertEquals(replacement.toString(), committed.photos[1].uri)
                    assertEquals(initial.layout, committed.layout)
                }
            }
        }

    @Test fun visibleDoneCommitsOnlySelectedActualTile() =
        withCollageFixtures { entry, neighbor, replacement ->
            val initial = CollageDocument(photos = listOf(
                CollagePhoto(entry.toString()),
                CollagePhoto(neighbor.toString())
            ))
            var committed = initial
            var commitCount = 0
            withSelectedCollageTile(
                initial = initial,
                replacementUri = replacement,
                onDocument = {
                    committed = it
                    commitCount++
                }
            ) {
                rule.onNodeWithText("Done").performClick()
                rule.onNodeWithText("Collage ▾").assertIsDisplayed()
                rule.runOnIdle {
                    assertEquals(1, commitCount)
                    assertEquals(initial.photos[0], committed.photos[0])
                    assertEquals(replacement.toString(), committed.photos[1].uri)
                    assertEquals(initial.layout, committed.layout)
                }
            }
        }

    @Test fun verifiedChildReplacementKeepsTheSiblingAndCommitsTheReplacementIdentity() =
        withOwnedPhotoFolder { folder ->
            fun photo(label: String, color: Int): Uri =
                createPhoto(folder, "gz-child-binding-$label-${System.nanoTime()}", colorAt = { _, _ -> color })
            val first = photo("first", Color.RED)
            val selected = photo("selected", Color.GREEN)
            val replacement = photo("replacement", Color.BLUE)
            val sourceBytes = listOf(first, selected, replacement).associateWith { uri ->
                requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
            }
            fun identity(uri: Uri): ProMaskSourceRef {
                val raw = sourceBytes.getValue(uri)
                val sha = java.security.MessageDigest.getInstance("SHA-256").digest(raw)
                    .joinToString("") { "%02x".format(it.toInt() and 255) }
                return ProMaskSourceRef(sha, raw.size.toLong(), ProPixelSize(96, 64))
            }
            assertNotEquals(identity(selected), identity(replacement))
            val original = CollageDocument(photos = listOf(
                CollagePhoto(first.toString(), sourceIdentity = identity(first)),
                CollagePhoto(selected.toString(), sourceIdentity = identity(selected))
            ))
            var current = original
            var changes = 0
            withSelectedCollageTile(original, replacement, onDocument = {
                current = it
                changes++
            }) {
                assertEquals(original, current)
                rule.onNodeWithText("Done").performClick()
                awaitVisibleCollageAfterTile()
                val retained = requireNotNull(CollageTileRecoveryStore.read(instrumentation.targetContext).draft)
                rule.runOnIdle {
                    assertEquals(1, changes)
                    assertEquals(original.photos.first(), current.photos.first())
                    assertEquals(original.photos.last().copy(uri = replacement.toString(),
                        sourceIdentity = identity(replacement)), current.photos.last())
                    assertEquals(current, retained.document)
                    assertEquals(original.photos.last().id, retained.selectedTileId)
                    assertEquals(original.layout, current.layout)
                }
            }
            sourceBytes.forEach { (uri, saved) ->
                assertArrayEquals(saved, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
            }
        }

}

