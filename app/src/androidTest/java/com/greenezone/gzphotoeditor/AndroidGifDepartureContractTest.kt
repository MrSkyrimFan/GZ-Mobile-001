package com.greenezone.gzphotoeditor

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Movie
import android.graphics.Rect
import android.graphics.Color
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityOptionsCompat
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.GifAspect
import com.greenezone.gzphotoeditor.editor.GifEncoder
import com.greenezone.gzphotoeditor.editor.GifEncodingPalette
import com.greenezone.gzphotoeditor.editor.GifFit
import com.greenezone.gzphotoeditor.editor.GifPaletteStyle
import com.greenezone.gzphotoeditor.editor.GifColorBarSize
import com.greenezone.gzphotoeditor.editor.GifSize
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifDiagnosticKind
import com.greenezone.gzphotoeditor.editor.GifDiagnosticStage
import com.greenezone.gzphotoeditor.editor.GifPreviewDiagnostics
import com.greenezone.gzphotoeditor.editor.GifPreviewRoute
import com.greenezone.gzphotoeditor.editor.GifFrameReader
import com.greenezone.gzphotoeditor.editor.NamedProject
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.NamedProjectRef
import com.greenezone.gzphotoeditor.editor.GifCaptionAppearanceKey
import com.greenezone.gzphotoeditor.editor.GifCaptionAppearanceKeys
import com.greenezone.gzphotoeditor.editor.GifCaptionPlacement
import com.greenezone.gzphotoeditor.editor.GifCaptionTone
import com.greenezone.gzphotoeditor.editor.GifVideoClip
import com.greenezone.gzphotoeditor.editor.GifVideoMath
import com.greenezone.gzphotoeditor.editor.GifTimedCaption
import com.greenezone.gzphotoeditor.editor.GifTimedCaptions
import com.greenezone.gzphotoeditor.editor.GifTimedOverlayKind
import com.greenezone.gzphotoeditor.editor.GifPhotoDirection
import com.greenezone.gzphotoeditor.editor.GifPhotoFrame
import com.greenezone.gzphotoeditor.editor.GifPhotoTrack
import com.greenezone.gzphotoeditor.editor.GifStore
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.VideoGifSource
import com.greenezone.gzphotoeditor.ui.GifMakerScreenContent
import com.greenezone.gzphotoeditor.ui.DefaultGifVideoReaders
import com.greenezone.gzphotoeditor.ui.GifVideoReaderRequest
import com.greenezone.gzphotoeditor.ui.GifVideoReaders
import com.greenezone.gzphotoeditor.ui.LocalGifVideoReaders
import com.greenezone.gzphotoeditor.ui.GifWorkspaceSession
import com.greenezone.gzphotoeditor.ui.GifWorkspaceRoute
import com.greenezone.gzphotoeditor.ui.PendingGifRecipe
import com.greenezone.gzphotoeditor.ui.applicationGifPreviewPreparation
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Locale
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

/** Real Back/save flows: source-supported GIF consistency coverage, not a reported phone exit failure. */
@RunWith(AndroidJUnit4::class)
class AndroidGifDepartureContractTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val target get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver get() = target.contentResolver
    private val media = mutableListOf<Uri>()
    @Volatile private var current = GifDocument()
    @Volatile private var retained = GifWorkspaceSession()
    @Volatile private var departures = 0
    @Volatile private var sessionUpdates = 0

    @Test fun dirtyPhotoBackCancelsThenDiscardsOnlyTheUnsavedBranch() = isolated { context ->
        val red = photo("gz-departure-red.png", Color.RED)
        val blue = photo("gz-departure-blue.png", Color.BLUE)
        val original = GifDocument(frames = listOf(red.toString(), blue.toString()))
        val originalBytes = listOf(bytes(red), bytes(blue))
        mount(context.filesDir, original)
        rule.onNodeWithText("Timing").performScrollTo().performClick()
        rule.onNodeWithText("Play once").performClick()
        rule.waitUntil(15_000) { !current.forever }
        val edited = current

        back()
        assertEquals("Dirty Back must wait for a disposition", 0, departures)
        rule.onNodeWithText("Discard", substring = false).assertIsDisplayed()
        rule.onNodeWithText("Cancel", substring = false).performClick()
        rule.runOnIdle {
            assertEquals(edited, current)
            assertEquals(0, departures)
        }

        back()
        rule.onNodeWithText("Discard", substring = false).performClick()
        rule.waitUntil(15_000) { departures == 1 }
        rule.runOnIdle {
            assertEquals(original, current)
            assertTrue("Discard must not retain the abandoned redo branch", retained.history.redo.isEmpty())
            assertFalse("Discarded edit cannot remain as current undo content",
                retained.history.undo.any { it.document == edited })
        }
        assertArrayEquals(originalBytes[0], bytes(red))
        assertArrayEquals(originalBytes[1], bytes(blue))
        assertTrue(GifStore.names(context).isEmpty())
    }

    @Test fun softImeBackThenNamingBackKeepsDirtyNamedPhotoGif() = isolated { context ->
        val owner = dirtyCompressionHeaderOwner(context, DelayedPicker())
        val originalProject = requireNotNull(owner.checkpoint.identity?.project)
        val originalName = originalProject.name
        val saved = requireNotNull(GifStore.loadNamed(context, originalName))
        assertEquals(originalProject, saved.project)
        assertEquals(owner.original, saved.content)
        val copyName = "GIF IME copy"
        val projectKey = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(originalName.toByteArray(Charsets.UTF_8))
        val namedFile = File(context.filesDir, "gz_gif_projects/$projectKey.gzgif")
        val savedBytes = namedFile.readBytes()

        fun assertExactOwner() {
            assertCompressionHeaderOwner(owner)
            assertEquals(listOf(originalName), GifStore.names(context))
            assertEquals(saved, GifStore.loadNamed(context, originalName))
            assertNull(GifStore.loadNamed(context, copyName))
            assertArrayEquals(savedBytes, namedFile.readBytes())
            owner.photos.zip(owner.originalBytes).forEach { (uri, original) ->
                assertArrayEquals(original, bytes(uri))
            }
        }
        assertExactOwner()

        compressionHeaderOption("Save project as…")
        val dialog = hasAnyAncestor(isDialog())
        val title = rule.onNode(hasText("Save GIF project as", substring = false) and dialog)
        title.assertIsDisplayed()
        val nameMatcher = hasSetTextAction() and isEnabled() and dialog
        val name = rule.onNode(nameMatcher)
        val dialogView = (checkNotNull(name.assertIsDisplayed().fetchSemanticsNode().root)
            as ViewRootForTest).view
        rule.waitUntil("focused GIF naming dialog before touching Name", 8_000) {
            rule.runOnUiThread { dialogView.isAttachedToWindow && dialogView.hasWindowFocus() }
        }
        name.performTouchInput { click(center) }
        name.assertIsFocused().performTextReplacement(copyName)
        assertEquals(copyName, name.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = checkNotNull(instrumentation.uiAutomation)
        val service = checkNotNull(automation.serviceInfo)
        val oldFlags = service.flags
        service.flags = oldFlags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        automation.serviceInfo = service
        try {
            fun awaitIme(visible: Boolean, description: String) {
                var settledBounds: Rect? = null
                var settledSince = 0L
                rule.waitUntil(description, 10_000) {
                    val windows = automation.windows
                    val bounds = windows.asSequence()
                        .filter { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
                        .map { window -> Rect().also(window::getBoundsInScreen) }
                        .firstOrNull { !it.isEmpty }
                    val windowMatches = windows.any { it.type == AccessibilityWindowInfo.TYPE_APPLICATION } &&
                        (bounds != null) == visible &&
                        rule.runOnUiThread { dialogView.isAttachedToWindow && dialogView.hasWindowFocus() }
                    val nameNode = if (windowMatches) {
                        rule.onAllNodes(nameMatcher).fetchSemanticsNodes().singleOrNull()
                    } else null
                    val sameDialog = (nameNode?.root as? ViewRootForTest)?.view === dialogView
                    val observed = sameDialog &&
                        (!visible || nameNode?.config?.getOrNull(SemanticsProperties.Focused) == true)
                    if (!observed) {
                        settledSince = 0L
                        return@waitUntil false
                    }
                    val now = SystemClock.uptimeMillis()
                    if (settledSince == 0L || bounds != settledBounds) {
                        settledBounds = bounds
                        settledSince = now
                    }
                    now - settledSince >= 300L
                }
                Log.i("GzGifImeBack", "$description, IME bounds=$settledBounds")
            }

            awaitIme(true, "Guest prerequisite: focused GIF Name with a settled visible soft IME")
            name.assertIsFocused()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            awaitIme(false, "First Android Back hides the visible soft IME")
            title.assertIsDisplayed()
            val retainedDialogView = (checkNotNull(name.assertIsDisplayed().fetchSemanticsNode().root)
                as ViewRootForTest).view
            assertSame("First Back must retain the same naming dialog", dialogView, retainedDialogView)
            assertEquals(copyName, name.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            rule.onNode(hasText("Save", substring = false) and dialog).assertIsEnabled()
            assertExactOwner()

            awaitIme(false, "Same GIF naming window with no visible soft IME before second Android Back")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            rule.waitUntil("Second Android Back closes only the GIF naming dialog", 10_000) {
                rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
            }
        } finally {
            service.flags = oldFlags
            automation.serviceInfo = service
        }

        compressionHeaderReady("Animated GIF frame preview")
        assertExactOwner()
        rule.waitUntil("mounted GIF editor focused for fresh Android Back", 8_000) {
            rule.runOnUiThread { rule.activity.window.decorView.hasWindowFocus() }
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        val message = hasText("Save the current photo GIF project before leaving these edits?",
            substring = false) and dialog
        rule.waitUntil("one fresh dirty GIF departure decision", 15_000) {
            rule.onAllNodes(message).fetchSemanticsNodes().size == 1 &&
                rule.onAllNodes(isDialog()).fetchSemanticsNodes().size == 1
        }
        rule.onNode(hasText("Discard", substring = false) and dialog).assertIsEnabled()
        rule.onNode(hasText("Cancel", substring = false) and hasClickAction() and dialog)
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil("Cancel closes the fresh departure decision", 8_000) {
            rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
        }
        assertExactOwner()
    }

    @Test fun toolsPopupBackKeepsSelectedPhotoAndDirtyNamedGif() = isolated { context ->
        val owner = dirtyCompressionHeaderOwner(context, DelayedPicker())
        val originalProject = requireNotNull(owner.checkpoint.identity?.project)
        val originalName = originalProject.name
        val saved = requireNotNull(GifStore.loadNamed(context, originalName))
        assertEquals(originalProject, saved.project)
        assertEquals(owner.original, saved.content)
        val projectKey = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(originalName.toByteArray(Charsets.UTF_8))
        val namedFile = File(context.filesDir, "gz_gif_projects/$projectKey.gzgif")
        val savedBytes = namedFile.readBytes()

        fun assertExactOwner(revision: Long = owner.checkpoint.contentRevision) {
            assertCompressionHeaderOwner(owner, revision)
            assertEquals(listOf(originalName), GifStore.names(context))
            assertEquals(saved, GifStore.loadNamed(context, originalName))
            assertArrayEquals(savedBytes, namedFile.readBytes())
            owner.photos.zip(owner.originalBytes).forEach { (uri, original) ->
                assertArrayEquals(original, bytes(uri))
            }
        }

        val popup = hasAnyAncestor(isPopup())
        val photosAction = hasText("Photos", substring = false) and hasClickAction() and isEnabled()
        rule.onNode(photosAction and !popup).performScrollTo()
            .assertIsDisplayed().performTouchInput { click(center) }
        val photoOne = rule.onNode(hasText("Photo 1", substring = false) and hasClickAction())
        val photoTwo = rule.onNode(hasText("Photo 2", substring = false) and hasClickAction())
        photoTwo.performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        fun assertPhotoTwoSelected() {
            photoTwo.assertIsDisplayed().assertIsSelected()
            photoOne.assertIsDisplayed().assertIsEnabled().assert(!isSelected())
        }
        fun assertLiveHistoryControls() {
            rule.onNodeWithContentDescription("Undo", substring = false).assertIsDisplayed().assertIsEnabled()
            rule.onNodeWithContentDescription("Redo", substring = false).assertIsDisplayed().assertIsEnabled()
        }
        assertPhotoTwoSelected()
        assertExactOwner()
        rule.onAllNodes(isPopup()).assertCountEquals(0)
        rule.onAllNodes(isDialog()).assertCountEquals(0)

        val decor = rule.runOnUiThread { rule.activity.window.decorView }
        rule.waitUntil("mounted GIF editor is attached and focused before opening Tools", 8_000) {
            rule.runOnUiThread { decor.isAttachedToWindow && decor.hasWindowFocus() }
        }
        val editorToken = requireNotNull(rule.runOnUiThread { decor.windowToken })
        rule.onNode(hasTestTag("workspace-tools") and hasText("Tools", substring = false) and hasClickAction())
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }

        val popupPhotosMatcher = photosAction and popup
        rule.waitUntil("one actionable Photos row inside the Tools popup", 8_000) {
            rule.onAllNodes(popupPhotosMatcher).fetchSemanticsNodes().size == 1
        }
        rule.onAllNodes(isPopup()).assertCountEquals(1)
        val popupPhotos = rule.onNode(popupPhotosMatcher).assertIsDisplayed()
        val rowRoot = checkNotNull(popupPhotos.fetchSemanticsNode().root) as ViewRootForTest
        val popupView = rule.runOnUiThread { rowRoot.view.rootView }
        rule.waitUntil("the GIF Tools row belongs to the focused app-owned popup window", 8_000) {
            rule.runOnUiThread {
                val focusedPopup = WindowInspector.getGlobalWindowViews().singleOrNull { window ->
                    window.javaClass.name == "androidx.compose.ui.window.PopupLayout" &&
                        window.isAttachedToWindow && window.hasWindowFocus() &&
                        window.applicationWindowToken == editorToken
                }
                decor.isAttachedToWindow && decor.windowToken == editorToken && !decor.hasWindowFocus() &&
                    focusedPopup === popupView && popupView.windowToken != null && popupView.windowToken != editorToken
            }
        }

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        rule.waitUntil("first Android Back retires only Tools and refocuses the same GIF editor", 8_000) {
            rule.onAllNodes(isPopup()).fetchSemanticsNodes().isEmpty() &&
                rule.runOnUiThread {
                    !popupView.isAttachedToWindow &&
                        decor.isAttachedToWindow && decor.windowToken == editorToken && decor.hasWindowFocus()
                }
        }
        rule.onAllNodes(isDialog()).assertCountEquals(0)
        assertPhotoTwoSelected()
        assertLiveHistoryControls()
        assertExactOwner()

        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        val dialog = hasAnyAncestor(isDialog())
        val prompt = hasText("Save the current photo GIF project before leaving these edits?",
            substring = false) and dialog
        rule.waitUntil("second Android Back offers one dirty GIF departure decision", 15_000) {
            rule.onAllNodes(prompt).fetchSemanticsNodes().size == 1 &&
                rule.onAllNodes(isDialog()).fetchSemanticsNodes().size == 1
        }
        rule.onNode(prompt).assertIsDisplayed()
        assertExactOwner()
        rule.onNode(hasText("Discard", substring = false) and hasClickAction() and dialog)
            .assertIsDisplayed().assertIsEnabled()
        rule.onNode(hasText("Cancel", substring = false) and hasClickAction() and dialog)
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil("Cancel closes the decision and refocuses the same GIF editor", 8_000) {
            rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() &&
                rule.runOnUiThread { decor.isAttachedToWindow && decor.windowToken == editorToken && decor.hasWindowFocus() }
        }
        rule.onAllNodes(isPopup()).assertCountEquals(0)
        assertPhotoTwoSelected()
        assertLiveHistoryControls()
        assertExactOwner()

        val replayed = compressionHeaderHistory(owner.original, owner.edited)
        val revisionDelta = 4L // Two Undo actions and two Redo actions.
        assertCompressionHeaderCheckpoint(owner.emptyCheckpoint, replayed,
            owner.emptyCheckpoint.contentRevision + revisionDelta)
        assertExactOwner(owner.checkpoint.contentRevision + revisionDelta)
    }

    @Test fun rememberedVideoRelinksOnlyItsOriginalBytesAndKeepsTheOutput() = isolated { context ->
        val source = publish(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "gz-remember-video.mp4", "video/mp4") { out ->
            InstrumentationRegistry.getInstrumentation().context.assets.open("gif_sample_2sec_h264.mp4").use {
                it.copyTo(out)
            }
        }
        val sourceBytes = bytes(source)
        val recoveredSource = publish(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "gz-recovered-video.mp4", "video/mp4") {
            it.write(sourceBytes)
        }
        val differentBytes = byteArrayOf(7, 22, 51, 55)
        val wrong = publish(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "gz-wrong-video.mp4", "video/mp4") {
            it.write(differentBytes)
        }
        val sentinel = byteArrayOf(14, 21, 40)
        val firstOutput = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "gz-video-before.gif", "image/gif") {
            it.write(sentinel)
        }
        val secondOutput = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "gz-video-after.gif", "image/gif") {
            it.write(sentinel)
        }
        val initial = VideoGifSource.document(context, source)
        val clip = requireNotNull(initial.video)
        val edited = initial.copy(video = clip.copy(reverse = true), size = GifSize.SMALL)
        val picker = DelayedPicker()
        mount(context.filesDir, edited, picker)
        val journal = PendingExportJournal(context.filesDir)
        fun export(uri: Uri, ordinal: Int): ByteArray {
            // A published named record is not the mounted preview/command boundary.
            compressionHeaderReady("GIF preview, frame 1")
            val sequence = GifPreviewDiagnostics.snapshot().lastOrNull()?.sequence ?: 0L
            compressionHeaderOption("Export GIF…")
            try {
                rule.waitUntil(30_000) { picker.exportCodes.size == ordinal }
            } catch (failure: Throwable) {
                val phase = runCatching { journal.read(ExportWorkspace.GIF)?.phase?.name }.getOrNull()
                val previewMounted = runCatching {
                    rule.onAllNodesWithContentDescription("GIF preview, frame 1", substring = false)
                        .fetchSemanticsNodes().isNotEmpty()
                }.getOrNull()
                val events = GifPreviewDiagnostics.snapshot().filter {
                    it.sequence > sequence && it.stage == GifDiagnosticStage.G6_EXPORT
                }.joinToString { it.kind.name + ":" + (it.failureClass ?: "") }
                throw AssertionError("Export " + ordinal + " picker did not launch; phase=" + phase +
                    ", previewMounted=" + previewMounted + ", events=[" + events + "]", failure)
            }
            val events = GifPreviewDiagnostics.snapshot().filter {
                it.sequence > sequence && it.stage == GifDiagnosticStage.G6_EXPORT
            }
            val started = requireNotNull(events.lastOrNull { it.kind == GifDiagnosticKind.EXPORT_STARTED })
            assertTrue("The exact export must stage before its picker",
                events.any { it.operationId == started.operationId && it.kind == GifDiagnosticKind.EXPORT_STAGED })
            assertArrayEquals(sentinel, bytes(uri))
            rule.runOnIdle { picker.deliver(picker.exportCodes.last(), uri) }
            rule.waitUntil(30_000) { bytes(uri).startsWithGif() && journal.read(ExportWorkspace.GIF) == null }
            return bytes(uri)
        }
        val expectedGif = export(firstOutput, 1)

        option("Remember this source…")
        rule.waitUntil(15_000) { current.video?.fingerprint != null }
        val bound = current
        val fingerprint = requireNotNull(bound.video?.fingerprint)
        assertEquals(sourceBytes.size.toLong(), fingerprint.bytes)
        assertEquals(edited, bound.copy(video = bound.video?.copy(fingerprint = null)))
        val wire = GifStore.encode(bound)
        assertTrue(wire.startsWith("{\"version\":11,"))
        assertEquals(bound, GifStore.decode(wire))
        assertNull(GifStore.decode(wire.replaceFirst("\"version\":11", "\"version\":8")))
        assertNull(GifStore.decode(wire.replaceFirst(fingerprint.sha256, "invalid")))

        requireNotNull(resolver.openOutputStream(source, "wt")).use { it.write(differentBytes) }
        rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == edited }
        rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == bound }
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText("The remembered source is unavailable. Relink it from Options.")
                .fetchSemanticsNodes().isNotEmpty()
        }
        val owner = requireNotNull(retained.identity).ownerId

        option("Relink original media…")
        rule.waitUntil(15_000) { picker.sourceCodes.size == 1 }
        rule.runOnIdle { picker.deliver(picker.sourceCodes.last(), wrong) }
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText("This file differs from the remembered source. Your edits are unchanged.")
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(bound, current)
        assertEquals(owner, requireNotNull(retained.identity).ownerId)
        assertArrayEquals(sentinel, bytes(secondOutput))

        option("Relink original media…")
        rule.waitUntil(15_000) { picker.sourceCodes.size == 2 }
        rule.runOnIdle { picker.deliver(picker.sourceCodes.last(), recoveredSource) }
        val recovered = bound.copy(video = requireNotNull(bound.video).copy(uri = recoveredSource.toString()))
        rule.waitUntil(15_000) { current == recovered }
        rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == bound }
        rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == recovered }
        option("Save project")
        rule.onNode(hasSetTextAction()).performTextInput("Remembered video")
        rule.onNodeWithText("Save", substring = false).performClick()
        rule.waitUntil(15_000) {
            GifStore.loadNamed(context, "Remembered video")?.content == recovered &&
                retained.identity?.project?.name == "Remembered video"
        }
        option("Open project…")
        rule.onNodeWithText("Remembered video", substring = false).performClick()
        rule.waitUntil(15_000) { retained.identity?.ownerId != owner && current == recovered }
        assertArrayEquals(expectedGif, export(secondOutput, 2))
        assertArrayEquals(differentBytes, bytes(source))
        assertArrayEquals(differentBytes, bytes(wrong))
        assertArrayEquals(sourceBytes, bytes(recoveredSource))
    }

    @Test fun videoSegmentsKeepTheirOrderIdentityAndExactEncodedTimingThroughNamedOpen() = isolated { context ->
        val source = publish(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "gz-segmented-video.mp4", "video/mp4") { out ->
            InstrumentationRegistry.getInstrumentation().context.assets.open("gif_sample_2sec_h264.mp4").use { it.copyTo(out) }
        }
        val untouched = bytes(source)
        val sentinel = byteArrayOf(8, 31, 44)
        val destination = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "gz-segmented-output.gif", "image/gif") {
            it.write(sentinel)
        }
        val clip = requireNotNull(VideoGifSource.document(context, source).video)
        val input = GifDocument(size = GifSize.SMALL, video = clip)
        val picker = DelayedPicker()
        mount(context.filesDir, input, picker)
        val pivot = GifVideoMath.frameCount(clip) / 2
        val splitTime = GifVideoMath.frameTimesMs(clip)[pivot]
        rule.onNodeWithContentDescription("Scrub GIF frames")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { go ->
                assertTrue(go(pivot.toFloat()))
            }
        rule.onNodeWithText("Split at playhead").performScrollTo().assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current.video?.segments?.items?.size == 2 }
        val split = requireNotNull(current.video?.segments).items
        assertEquals(listOf(0L to splitTime, splitTime to clip.durationMs),
            split.map { it.startMs to it.endMs })
        assertEquals(2, split.map { it.id }.toSet().size)
        rule.onNodeWithText("Play", substring = false).performClick()
        rule.onNodeWithText("Duplicate segment", substring = false).performScrollTo().assertIsNotEnabled()
        rule.onNodeWithText("Pause", substring = false).performClick()
        rule.onNodeWithText("Segment 2", substring = false).performScrollTo().performClick()
        rule.onNodeWithText("Duplicate segment", substring = false).performScrollTo().performClick()
        rule.waitUntil(15_000) { current.video?.segments?.items?.size == 3 }
        val duplicate = requireNotNull(current.video?.segments).items.last()
        assertNotEquals(split[1].id, duplicate.id)
        assertEquals(split[1], duplicate.copy(id = split[1].id))
        rule.onNodeWithText("Segment 3", substring = false).performScrollTo().performClick()
        rule.onNodeWithText("Earlier", substring = false).performScrollTo().performClick()
        rule.waitUntil(15_000) { current.video?.segments?.items == listOf(split[0], duplicate, split[1]) }
        rule.onNodeWithText("Segment 1", substring = false).performScrollTo().performClick()
        rule.onNodeWithText("Later", substring = false).performScrollTo().performClick()
        rule.waitUntil(15_000) { current.video?.segments?.items == listOf(duplicate, split[0], split[1]) }
        rule.onNodeWithText("Segment 3", substring = false).performScrollTo().performClick()
        rule.onNodeWithText("Remove segment", substring = false).performScrollTo().performClick()
        rule.waitUntil(15_000) { current.video?.segments?.items == listOf(duplicate, split[0]) }
        val edited = current
        val timeline = requireNotNull(edited.video)
        assertEquals(splitTime, GifVideoMath.frameTimesMs(timeline).first())
        assertEquals(0L, GifVideoMath.frameTimesMs(timeline).first { it < splitTime })
        assertEquals(clip, timeline.copy(segments = null))
        rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current.video?.segments?.items == listOf(duplicate, split[0], split[1]) }
        rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == edited }

        val wire = GifStore.encode(edited)
        assertTrue(wire.startsWith("{\"version\":12,"))
        assertEquals(edited, GifStore.decode(wire))
        assertNull(GifStore.decode(wire.replaceFirst("\"version\":12", "\"version\":11")))
        assertNull(GifStore.decode(wire.replaceFirst(duplicate.id, split[0].id)))
        val withKey = edited.copy(timedCaptions = GifTimedCaptions(listOf(
            GifTimedCaption(java.util.UUID.randomUUID().toString(), "Segments and color", 3, 50,
                appearanceKeys = GifCaptionAppearanceKeys(listOf(
                    GifCaptionAppearanceKey(10, GifCaptionPlacement.TOP, GifCaptionTone.GOLD)
                )))
        )))
        val bothWire = GifStore.encode(withKey)
        assertTrue(bothWire.startsWith("{\"version\":13,"))
        assertEquals(withKey, GifStore.decode(bothWire))
        assertNull(GifStore.decode(bothWire.replaceFirst("\"version\":13", "\"version\":12")))
        assertTrue(GifStore.save(context, "Segments and color", withKey))
        assertEquals(withKey, GifStore.loadNamed(context, "Segments and color")?.content)
        val beforeOwner = requireNotNull(retained.identity).ownerId
        option("Save project")
        rule.onNode(hasSetTextAction()).performTextInput("Video segments")
        rule.onNodeWithText("Save", substring = false).performClick()
        rule.waitUntil(15_000) {
            GifStore.loadNamed(context, "Video segments")?.content == edited &&
                retained.identity?.project?.name == "Video segments"
        }
        option("Open project…")
        rule.onNodeWithText("Video segments", substring = false).performClick()
        rule.waitUntil(15_000) { current == edited && retained.identity?.ownerId != beforeOwner }

        option("Export GIF…")
        rule.waitUntil(45_000) { picker.exportCodes.size == 1 }
        assertArrayEquals(sentinel, bytes(destination))
        rule.runOnIdle { picker.deliver(picker.exportCodes.single(), destination) }
        val journal = PendingExportJournal(context.filesDir)
        rule.waitUntil(45_000) { bytes(destination).startsWithGif() && journal.read(ExportWorkspace.GIF) == null }
        assertEquals(GifVideoMath.frameDelaysMs(timeline).map { it / 10 }, readGifDelays(bytes(destination)))
        assertArrayEquals(untouched, bytes(source))
    }

    @Test fun dirtyVideoBackSavesCapturedRecipeBeforeOneDeparture() = isolated { context ->
        val source = publish(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            "gz-departure-video.mp4", "video/mp4") { output ->
            InstrumentationRegistry.getInstrumentation().context.assets
                .open("gif_sample_2sec_h264.mp4").use { it.copyTo(output) }
        }
        val originalBytes = bytes(source)
        val original = VideoGifSource.document(context, source)
        mount(context.filesDir, original)
        rule.onNodeWithText("Reverse").performClick()
        rule.waitUntil(15_000) { current.video?.reverse == true }
        val edited = current

        back()
        assertEquals("Dirty Back must not navigate before saving", 0, departures)
        rule.onNodeWithText("Save", substring = false).performClick()
        rule.onNode(hasSetTextAction()).performTextReplacement("Departure video")
        rule.onNodeWithText("Save", substring = false).performClick()
        rule.waitUntil(15_000) { departures == 1 }
        assertEquals(edited, GifStore.load(context, "Departure video"))
        rule.runOnIdle {
            assertEquals(edited, current)
            assertEquals(1, departures)
        }
        assertArrayEquals(originalBytes, bytes(source))
    }


    @Test fun canceledReplacementPreservesEditsAndAnOldPickerCannotSatisfyTheNextRequest() = isolated { context ->
        val red = photo("gz-picker-red.png", Color.RED)
        val blue = photo("gz-picker-blue.png", Color.BLUE)
        val original = GifDocument(frames = listOf(red.toString(), blue.toString()))
        val originalBytes = listOf(bytes(red), bytes(blue))
        val video = publish(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            "gz-picker-video.mp4", "video/mp4") { output ->
            InstrumentationRegistry.getInstrumentation().context.assets
                .open("gif_sample_2sec_h264.mp4").use { it.copyTo(output) }
        }
        val picker = DelayedPicker()
        mount(context.filesDir, original, picker)
        rule.onNodeWithText("Timing").performScrollTo().performClick()
        rule.onNodeWithText("Play once").performClick()
        rule.waitUntil(15_000) { !current.forever }
        val edited = current

        option("Open video…")
        rule.onNodeWithText("Discard", substring = false).performClick()
        rule.waitUntil(15_000) { picker.sourceCodes.size == 1 }
        rule.runOnIdle {
            assertEquals("Discard is provisional until a usable source exists", edited, current)
            picker.deliver(picker.sourceCodes.first(), null)
        }
        rule.waitForIdle()
        assertEquals(edited, current)
        rule.onNodeWithContentDescription("Undo").performClick()
        rule.runOnIdle { assertEquals(original, current) }
        rule.onNodeWithContentDescription("Redo").performClick()
        rule.runOnIdle { assertEquals(edited, current) }

        option("Open video…")
        rule.onNodeWithText("Discard", substring = false).performClick()
        rule.waitUntil(15_000) { picker.sourceCodes.size == 2 }
        assertNotEquals(picker.sourceCodes[0], picker.sourceCodes[1])
        rule.runOnIdle { picker.deliver(picker.sourceCodes[0], video) }
        rule.waitForIdle()
        rule.runOnIdle {
            assertEquals("Old callback must not consume the newer replacement", edited, current)
            assertNull(current.video)
            picker.deliver(picker.sourceCodes[1], null)
        }
        rule.waitForIdle()
        assertEquals(edited, current)
        assertEquals(0, departures)
        assertArrayEquals(originalBytes[0], bytes(red))
        assertArrayEquals(originalBytes[1], bytes(blue))
    }

    @Test fun emptyGifFrameKeepsOwner() = isolated { context ->
        val source = InstrumentationRegistry.getInstrumentation().context.assets
            .open("gif_source_timing.gif").use { it.readBytes() }
        // Preserve the second partial image descriptor, local palette and data terminator.
        val dataStart = 139
        val dataEnd = 170
        assertEquals(dataEnd - dataStart - 1, source[dataStart].toInt())
        assertEquals(0, source[dataEnd].toInt())
        val emptyFrame = source.copyOfRange(0, dataStart) + source.copyOfRange(dataEnd, source.size)
        val malformed = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "gz-empty-frame.gif", "image/gif") {
            it.write(emptyFrame)
        }

        val photos = listOf(photo("gz-empty-frame-red.png", Color.RED), photo("gz-empty-frame-blue.png", Color.BLUE))
        val originals = photos.map(::bytes)
        val previous = GifDocument(frames = photos.map(Uri::toString))
        val picker = DelayedPicker()
        mount(context.filesDir, GifDocument(), picker)
        option("New photo sequence")
        rule.waitUntil(15_000) { picker.photoCodes.size == 1 }
        rule.runOnIdle { picker.deliverPhotos(picker.photoCodes.single(), photos) }
        rule.waitUntil(15_000) { current == previous && retained.identity != null }
        rule.onNodeWithText("Timing").performScrollTo().performClick()
        rule.onNodeWithText("Play once").performClick()
        rule.waitUntil(15_000) { !current.forever }
        val edited = current
        val owner = requireNotNull(retained.identity).ownerId

        option("Open GIF…")
        rule.onNodeWithText("Discard", substring = false).performClick()
        rule.waitUntil(15_000) { picker.sourceCodes.size == 1 }
        rule.runOnIdle {
            assertEquals(edited, current)
            assertTrue(picker.deliver(picker.sourceCodes.single(), malformed))
        }
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText("Could not open this source. A GIF frame has no image data.")
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(edited, current)
        rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == previous }
        rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == edited }
        assertEquals(owner, requireNotNull(retained.identity).ownerId)
        assertEquals(0, departures)
        photos.forEachIndexed { index, uri -> assertArrayEquals(originals[index], bytes(uri)) }
        assertArrayEquals(emptyFrame, bytes(malformed))
    }

    @Test fun invalidGifCompressedFramesKeepDirtyOwnerAndRedo() = isolated { context ->
        val picker = DelayedPicker()
        val owner = dirtyCompressionHeaderOwner(context, picker)
        val saved = requireNotNull(GifStore.loadNamed(context, "GIF header owner"))
        val fixture = compressionHeaderGif(2)
        val originalBytes = fixture.bytes.copyOf()
        val payloads = listOf("3c417005", "7401", "44e802", "4454", "443450", "4434", "44")
        val providers = mutableListOf<Pair<Uri, ByteArray>>()
        var ordinal = 0
        for (frame in 0..1) for ((case, payload) in payloads.withIndex()) {
            val malformed = replaceCompressionCodes(fixture, frame, payload).bytes
            if (frame == 1 && case == 0) {
                // Exact recorded undefined-code witness: second frame byte 0x1c -> 0x3c.
                assertEquals(listOf(89), malformed.indices.filter { malformed[it] != originalBytes[it] })
                assertEquals(0x1c, originalBytes[89].toInt() and 255)
                assertEquals(0x3c, malformed[89].toInt() and 255)
            }
            val name = "codes-bad-" + frame + "-" + case + ".gif"
            assertTrue(name.length <= 28)
            val source = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, name, "image/gif") {
                it.write(malformed)
            }
            providers += source to malformed.copyOf()
            compressionHeaderOption("Open GIF…")
            rule.onNodeWithText("Discard", substring = false).assertIsDisplayed().performClick()
            ordinal++
            rule.waitUntil(15_000) { picker.sourceCodes.size == ordinal }
            assertEquals(ordinal, picker.sourceCodes.toSet().size)
            assertCompressionHeaderOwner(owner)
            rule.runOnIdle { assertTrue(picker.deliver(picker.sourceCodes.last(), source)) }
            rule.waitForIdle()
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Could not open this source. A GIF frame has invalid compressed image data.",
                    substring = false).fetchSemanticsNodes().isNotEmpty() &&
                    rule.onAllNodes(hasText("Options", substring = false) and isEnabled())
                        .fetchSemanticsNodes().size == 1
            }
            rule.waitForIdle()
            assertCompressionHeaderOwner(owner)
            assertEquals(saved, GifStore.loadNamed(context, "GIF header owner"))
            assertArrayEquals(malformed, bytes(source))
            owner.photos.forEachIndexed { index, uri -> assertArrayEquals(owner.originalBytes[index], bytes(uri)) }
        }
        rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == owner.original }
        rule.onNodeWithContentDescription("Redo", substring = false).assertIsNotEnabled()
        rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == owner.edited }
        val after = compressionHeaderHistory(owner.original, owner.edited)
        assertCompressionHeaderCheckpoint(owner.emptyCheckpoint, after, owner.emptyCheckpoint.contentRevision + 6)
        assertCompressionHeaderOwner(owner, owner.checkpoint.contentRevision + 6)
        assertEquals(saved, GifStore.loadNamed(context, "GIF header owner"))
        assertEquals(0, departures)
        assertArrayEquals(originalBytes, fixture.bytes)
        providers.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
        owner.photos.forEachIndexed { index, uri -> assertArrayEquals(owner.originalBytes[index], bytes(uri)) }
    }

    @Test fun gifCodeWidthBoundariesOpenAndReopenExactFrames() = isolated { context ->
        val picker = DelayedPicker()
        val owner = dirtyCompressionHeaderOwner(context, picker)
        val savedOwner = requireNotNull(GifStore.loadNamed(context, "GIF header owner"))
        // Independent fixed vectors both decode indices [0,1,2,3]. The first grows
        // from 3 to 4 bits; the second is legal without an initial Clear.
        val fixture = replaceCompressionCodes(
            replaceCompressionCodes(compressionHeaderGif(2), 0, "443405"), 1, "88a600")
        val originalBytes = fixture.bytes.copyOf()
        val source = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "code-widths.gif", "image/gif") {
            it.write(originalBytes)
        }
        val clip = GifVideoClip(source.toString(), 120, width = 2, height = 2,
            sourceTimesMs = listOf(0L, 30L), isGif = true, loopCount = 2)
        val expected = GifDocument(video = clip, forever = false, repeatCount = 2)
        compressionHeaderOption("Open GIF…")
        rule.onNodeWithText("Discard", substring = false).assertIsDisplayed().performClick()
        rule.waitUntil(15_000) { picker.sourceCodes.size == 1 }
        assertCompressionHeaderOwner(owner)
        rule.runOnIdle { assertTrue(picker.deliver(picker.sourceCodes.single(), source)) }
        rule.waitUntil(15_000) {
            current == expected && retained.identity?.ownerId != owner.checkpoint.identity?.ownerId &&
                retained.identity?.entryDocument == expected
        }
        compressionHeaderReady("GIF preview, frame 1")
        assertNull(retained.savedName)
        assertNull(retained.identity?.project)
        assertEquals(savedOwner, GifStore.loadNamed(context, "GIF header owner"))
        assertEquals(expected, GifStore.decode(GifStore.encode(current)))
        assertCodeWidthFrames(context, requireNotNull(current.video))
        assertArrayEquals(originalBytes, bytes(source))

        val name = "GIF code widths"
        assertTrue(name.length <= 28)
        compressionHeaderOption("Save project as…")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog())).assertIsEnabled().performClick()
        rule.waitUntil(15_000) {
            GifStore.loadNamed(context, name)?.content == expected && retained.identity?.project?.name == name
        }
        val saved = requireNotNull(GifStore.loadNamed(context, name))
        assertEquals(name, saved.project.name)
        val savedId = requireNotNull(retained.identity).ownerId
        back()
        rule.waitUntil(15_000) { departures == 1 }
        val reopenedPicker = DelayedPicker()
        current = GifDocument()
        retained = GifWorkspaceSession()
        rule.activityRule.scenario.recreate()
        rule.activityRule.scenario.onActivity { activity ->
            activity.setContent { Workspace(context.filesDir, GifDocument(), reopenedPicker) }
        }
        rule.waitForIdle()
        compressionHeaderOption("Open project…")
        rule.onNodeWithText(name, substring = false).performScrollTo().assertIsEnabled().performClick()
        rule.waitUntil(15_000) {
            current == expected && retained.identity?.project == saved.project && retained.identity?.ownerId != savedId
        }
        compressionHeaderReady("GIF preview, frame 1")
        assertEquals(name, retained.savedName)
        assertCodeWidthFrames(context, requireNotNull(current.video))
        val videoCheckpoint = rule.runOnIdle { retained }
        assertEquals(listOf(GifDocument()), videoCheckpoint.history.undo.map { it.document })
        assertTrue(videoCheckpoint.history.redo.isEmpty())

        // Exercise admission from the mounted source-GIF route as well as Photos.
        // As in the passing dirty-video fixture, Reverse is an enabled top-level control.
        rule.onNodeWithText("Reverse", substring = false).assertIsEnabled().performClick()
        val edited = expected.copy(video = clip.copy(reverse = true))
        rule.waitUntil(15_000) { current == edited }
        rule.onNodeWithText("Reverse", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == expected }
        rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == edited }
        rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled()

        val malformed = replaceCompressionCodes(fixture, 1, "3c417005").bytes
        val badSource = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "codes-video-bad.gif", "image/gif") {
            it.write(malformed)
        }
        compressionHeaderOption("Open GIF…")
        rule.onNodeWithText("Discard", substring = false).assertIsDisplayed().performClick()
        rule.waitUntil(15_000) { reopenedPicker.sourceCodes.size == 1 }
        assertEquals(edited, current)
        rule.runOnIdle { assertTrue(reopenedPicker.deliver(reopenedPicker.sourceCodes.single(), badSource)) }
        rule.waitForIdle()
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText("A GIF frame has invalid compressed image data.",
                substring = false).fetchSemanticsNodes().isNotEmpty() &&
                rule.onAllNodes(hasText("Options", substring = false) and isEnabled())
                    .fetchSemanticsNodes().size == 1
        }
        rule.runOnIdle {
            assertEquals(edited, current)
            assertCompressionHeaderCheckpoint(videoCheckpoint, retained)
        }
        // Video edits also keep a private live history. Prove every state through
        // public Undo/Redo rather than treating the published checkpoint as live.
        rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == expected }
        rule.onNodeWithContentDescription("Redo", substring = false).assertIsNotEnabled()
        for (document in listOf(edited, expected, GifDocument())) {
            rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
            rule.waitUntil(15_000) { current == document }
        }
        rule.onNodeWithContentDescription("Undo", substring = false).assertIsNotEnabled()
        for (document in listOf(expected, edited, expected)) {
            rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
            rule.waitUntil(15_000) { current == document }
        }
        rule.onNodeWithContentDescription("Redo", substring = false).assertIsNotEnabled()
        rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == edited }
        assertCompressionHeaderCheckpoint(videoCheckpoint, retained)
        assertEquals(saved, GifStore.loadNamed(context, name))
        assertEquals(savedOwner, GifStore.loadNamed(context, "GIF header owner"))
        assertEquals(1, departures)
        assertArrayEquals(malformed, bytes(badSource))
        assertArrayEquals(originalBytes, bytes(source))
        assertArrayEquals(originalBytes, fixture.bytes)
        owner.photos.forEachIndexed { index, uri -> assertArrayEquals(owner.originalBytes[index], bytes(uri)) }
    }

    private fun replaceCompressionCodes(
        fixture: CompressionHeaderGif, frame: Int, encoded: String
    ): CompressionHeaderGif {
        val payload = encoded.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        require(payload.size in 1..255)
        val offset = fixture.codeOffsets[frame]
        val oldSize = fixture.bytes[offset + 1].toInt() and 255
        assertEquals(2, fixture.bytes[offset].toInt() and 255)
        assertEquals(0, fixture.bytes[offset + 2 + oldSize].toInt())
        val output = ByteArrayOutputStream()
        output.write(fixture.bytes, 0, offset + 1)
        output.write(payload.size); output.write(payload)
        output.write(fixture.bytes, offset + 2 + oldSize, fixture.bytes.size - offset - 2 - oldSize)
        val delta = payload.size - oldSize
        return CompressionHeaderGif(output.toByteArray(),
            fixture.codeOffsets.map { if (it > offset) it + delta else it })
    }

    private fun assertCodeWidthFrames(context: Context, clip: GifVideoClip) {
        assertEquals(120L, clip.durationMs)
        assertEquals(listOf(0L, 30L), clip.sourceTimesMs)
        assertEquals(listOf(30, 90), GifVideoMath.frameDelaysMs(clip))
        assertEquals(2, clip.loopCount)
        val expected = intArrayOf(Color.RED, Color.BLACK, Color.BLACK, Color.BLUE)
        VideoGifSource.open(context, clip).use { reader ->
            for (time in listOf(0L, 30L)) {
                val image = reader.frame(time, 2)
                try {
                    assertEquals(2, image.width)
                    assertEquals(2, image.height)
                    val pixels = IntArray(4)
                    image.getPixels(pixels, 0, 2, 0, 0, 2, 2)
                    assertArrayEquals(expected, pixels)
                } finally { image.recycle() }
            }
        }
    }

    @Test fun invalidGifCompressionHeadersKeepDirtyOwnerAndRedo() = isolated { context ->
        val picker = DelayedPicker()
        val owner = dirtyCompressionHeaderOwner(context, picker)
        val saved = requireNotNull(GifStore.loadNamed(context, "GIF header owner"))
        val fixture = compressionHeaderGif(2)
        val validBytes = fixture.bytes.copyOf()
        val providers = mutableListOf<Pair<Uri, ByteArray>>()
        var ordinal = 0
        for (frame in 0..1) for (invalid in listOf(0, 1, 9, 255)) {
            val offset = fixture.codeOffsets[frame]
            assertEquals(2, validBytes[offset].toInt() and 255)
            val malformed = validBytes.copyOf().also { it[offset] = invalid.toByte() }
            assertEquals(listOf(offset), malformed.indices.filter { malformed[it] != validBytes[it] })
            val name = "header-bad-" + frame + "-" + invalid + ".gif"
            assertTrue(name.length <= 28)
            val source = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, name, "image/gif") {
                it.write(malformed)
            }
            providers += source to malformed.copyOf()
            compressionHeaderOption("Open GIF…")
            rule.onNodeWithText("Discard", substring = false).assertIsDisplayed().performClick()
            ordinal++
            rule.waitUntil(15_000) { picker.sourceCodes.size == ordinal }
            assertEquals(ordinal, picker.sourceCodes.toSet().size)
            assertCompressionHeaderOwner(owner)
            rule.runOnIdle { assertTrue(picker.deliver(picker.sourceCodes.last(), source)) }
            rule.waitForIdle()
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Could not open this source. A GIF frame has an invalid compression header.",
                    substring = false).fetchSemanticsNodes().isNotEmpty() &&
                    rule.onAllNodes(hasText("Options", substring = false) and isEnabled())
                        .fetchSemanticsNodes().size == 1
            }
            rule.waitForIdle()
            assertCompressionHeaderOwner(owner)
            assertEquals(saved, GifStore.loadNamed(context, "GIF header owner"))
            assertArrayEquals(malformed, bytes(source))
            owner.photos.forEachIndexed { index, uri -> assertArrayEquals(owner.originalBytes[index], bytes(uri)) }
        }
        assertArrayEquals(validBytes, fixture.bytes)
        // Exercise the pre-existing redo branch, then compare the whole history at the
        // same public route boundary used before replacement. Ordinary photo edits do
        // not publish onSession; retained is a checkpoint, not live photo history.
        rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == owner.original }
        rule.onNodeWithContentDescription("Redo", substring = false).assertIsNotEnabled()
        rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == owner.edited }
        val after = compressionHeaderHistory(owner.original, owner.edited)
        assertCompressionHeaderCheckpoint(owner.emptyCheckpoint, after, owner.emptyCheckpoint.contentRevision + 6)
        assertCompressionHeaderOwner(owner, owner.checkpoint.contentRevision + 6)
        assertEquals(saved, GifStore.loadNamed(context, "GIF header owner"))
        assertEquals(0, departures)
        providers.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
        owner.photos.forEachIndexed { index, uri -> assertArrayEquals(owner.originalBytes[index], bytes(uri)) }
    }

    @Test fun twoBitGifCompressionHeaderOpensAndReopensExactFrames() = verifyValidCompressionHeader(2)

    @Test fun eightBitGifCompressionHeaderOpensAndReopensExactFrames() = verifyValidCompressionHeader(8)

    private data class CompressionHeaderOwner(
        val original: GifDocument, val edited: GifDocument, val photos: List<Uri>,
        val originalBytes: List<ByteArray>, val checkpoint: GifWorkspaceSession,
        val emptyCheckpoint: GifWorkspaceSession
    )

    private fun dirtyCompressionHeaderOwner(
        context: Context, picker: DelayedPicker, readers: GifVideoReaders = DefaultGifVideoReaders,
        onDocumentObserved: (GifDocument) -> Unit = {}
    ): CompressionHeaderOwner {
        val photos = listOf(photo("header-red.png", Color.RED), photo("header-blue.png", Color.BLUE))
        val originalBytes = photos.map(::bytes)
        val previous = GifDocument(frames = photos.map(Uri::toString))
        mount(context.filesDir, GifDocument(), picker, readers, onDocumentObserved)
        compressionHeaderOption("New photo sequence")
        rule.waitUntil(15_000) { picker.photoCodes.size == 1 }
        rule.runOnIdle { picker.deliverPhotos(picker.photoCodes.single(), photos) }
        rule.waitUntil(15_000) { current == previous && retained.identity != null }
        // A real named baseline makes saved-target preservation observable, not merely null.
        val name = "GIF header owner"
        assertTrue(name.length <= 28)
        compressionHeaderOption("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog())).assertIsEnabled().performClick()
        rule.waitUntil(15_000) {
            GifStore.loadNamed(context, name)?.content == previous && retained.identity?.project?.name == name
        }
        val savedIdentity = rule.runOnIdle { retained.identity }
        compressionHeaderReady("Animated GIF frame preview")
        rule.onNodeWithText("Timing").performScrollTo().assertIsEnabled().performClick()
        rule.onNodeWithText("Play once", substring = false).performClick()
        val edited = previous.copy(forever = false)
        rule.waitUntil(15_000) { current == edited }
        rule.onNodeWithText("Loop forever", substring = false).performClick()
        rule.waitUntil(15_000) { current == previous }
        rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == edited }
        rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled()
        rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled()
        val emptyCheckpoint = compressionHeaderHistory(previous, edited)
        val checkpoint = rule.runOnIdle { retained }
        assertEquals(savedIdentity, checkpoint.identity)
        assertEquals(name, checkpoint.savedName)
        assertEquals(name, requireNotNull(checkpoint.identity).project?.name)
        assertEquals(previous, checkpoint.identity!!.baseline)
        assertNotEquals(edited, checkpoint.identity!!.baseline)
        return CompressionHeaderOwner(previous, edited, photos, originalBytes, checkpoint, emptyCheckpoint)
    }

    private fun compressionHeaderHistory(original: GifDocument, edited: GifDocument): GifWorkspaceSession {
        rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == original }
        rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) {
            current == GifDocument() && retained.route == GifWorkspaceRoute.VIDEO &&
                retained.history.undo.isEmpty()
        }
        compressionHeaderReady()
        val emptyCheckpoint = rule.runOnIdle { retained }
        assertEquals(listOf(original, edited, original), emptyCheckpoint.history.redo.map { it.document })
        rule.onNodeWithContentDescription("Undo", substring = false).assertIsNotEnabled()
        rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == original && retained.route == GifWorkspaceRoute.PHOTOS }
        compressionHeaderReady("Animated GIF frame preview")
        rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == edited }
        rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled()
        rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled()
        return emptyCheckpoint
    }

    private fun assertCompressionHeaderCheckpoint(
        expected: GifWorkspaceSession, actual: GifWorkspaceSession, revision: Long = expected.contentRevision
    ) {
        assertEquals(expected.history, actual.history)
        assertEquals(expected.identity, actual.identity)
        assertEquals(expected.identities, actual.identities)
        assertEquals(expected.savedName, actual.savedName)
        assertEquals(expected.identity?.project, actual.identity?.project)
        assertEquals(expected.route, actual.route)
        assertEquals(revision, actual.contentRevision)
    }

    private fun assertCompressionHeaderOwner(
        owner: CompressionHeaderOwner, revision: Long = owner.checkpoint.contentRevision
    ) = rule.runOnIdle {
        assertEquals(owner.edited, current)
        assertCompressionHeaderCheckpoint(owner.checkpoint, retained, revision)
        assertEquals(0, departures)
    }

    private fun compressionHeaderReady(preview: String? = null) {
        rule.waitUntil(15_000) {
            rule.onAllNodesWithTag("workspace-header").fetchSemanticsNodes().size == 1 &&
                rule.onAllNodes(hasText("Options", substring = false) and isEnabled())
                    .fetchSemanticsNodes().size == 1 &&
                (preview == null || rule.onAllNodesWithContentDescription(preview, substring = false)
                    .fetchSemanticsNodes().size == 1)
        }
    }

    private fun compressionHeaderOption(label: String) {
        compressionHeaderReady()
        rule.onNodeWithText("Options", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) {
            rule.onAllNodes(hasText(label, substring = false) and isEnabled()).fetchSemanticsNodes().size == 1
        }
        rule.onNodeWithText(label, substring = false).assertIsEnabled().performClick()
    }

    private fun verifyValidCompressionHeader(minimum: Int) = isolated { context ->
        val picker = DelayedPicker()
        val owner = dirtyCompressionHeaderOwner(context, picker)
        val savedOwner = requireNotNull(GifStore.loadNamed(context, "GIF header owner"))
        val fixture = compressionHeaderGif(minimum)
        val originalBytes = fixture.bytes.copyOf()
        val sourceName = "header-" + minimum + ".gif"
        assertTrue(sourceName.length <= 28)
        val source = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, sourceName, "image/gif") {
            it.write(originalBytes)
        }
        val clip = GifVideoClip(source.toString(), 120, width = 2, height = 2,
            sourceTimesMs = listOf(0L, 30L), isGif = true, loopCount = 2)
        val expected = GifDocument(video = clip, forever = false, repeatCount = 2)
        compressionHeaderOption("Open GIF…")
        rule.onNodeWithText("Discard", substring = false).assertIsDisplayed().performClick()
        rule.waitUntil(15_000) { picker.sourceCodes.size == 1 }
        assertCompressionHeaderOwner(owner)
        rule.runOnIdle { assertTrue(picker.deliver(picker.sourceCodes.single(), source)) }
        rule.waitUntil(15_000) {
            current == expected && retained.identity?.ownerId != owner.checkpoint.identity?.ownerId &&
                retained.identity?.entryDocument == expected
        }
        compressionHeaderReady("GIF preview, frame 1")
        assertNull(retained.savedName)
        assertNull(retained.identity?.project)
        assertEquals(savedOwner, GifStore.loadNamed(context, "GIF header owner"))
        assertEquals(expected, GifStore.decode(GifStore.encode(current)))
        assertCompressionHeaderFrames(context, requireNotNull(current.video))
        assertArrayEquals(originalBytes, bytes(source))

        val name = "GIF header " + minimum
        assertTrue(name.length <= 28)
        compressionHeaderOption("Save project as…")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog())).assertIsEnabled().performClick()
        rule.waitUntil(15_000) {
            GifStore.loadNamed(context, name)?.content == expected && retained.identity?.project?.name == name
        }
        val saved = requireNotNull(GifStore.loadNamed(context, name))
        assertEquals(name, saved.project.name)
        val savedId = requireNotNull(retained.identity).ownerId
        back()
        rule.waitUntil(15_000) { departures == 1 }
        val reopenedPicker = DelayedPicker()
        current = GifDocument()
        retained = GifWorkspaceSession()
        rule.activityRule.scenario.recreate()
        rule.activityRule.scenario.onActivity { activity ->
            activity.setContent { Workspace(context.filesDir, GifDocument(), reopenedPicker) }
        }
        rule.waitForIdle()
        compressionHeaderOption("Open project…")
        rule.onNodeWithText(name, substring = false).performScrollTo().assertIsEnabled().performClick()
        rule.waitUntil(15_000) {
            current == expected && retained.identity?.project == saved.project && retained.identity?.ownerId != savedId
        }
        compressionHeaderReady("GIF preview, frame 1")
        assertEquals(name, retained.savedName)
        assertCompressionHeaderFrames(context, requireNotNull(current.video))
        assertEquals(saved, GifStore.loadNamed(context, name))
        assertEquals(savedOwner, GifStore.loadNamed(context, "GIF header owner"))
        assertArrayEquals(originalBytes, bytes(source))
        assertArrayEquals(originalBytes, fixture.bytes)
        owner.photos.forEachIndexed { index, uri -> assertArrayEquals(owner.originalBytes[index], bytes(uri)) }
    }

    private fun assertCompressionHeaderFrames(context: Context, clip: GifVideoClip) {
        assertEquals(120L, clip.durationMs)
        assertEquals(listOf(0L, 30L), clip.sourceTimesMs)
        assertEquals(listOf(30, 90), GifVideoMath.frameDelaysMs(clip))
        assertEquals(2, clip.loopCount)
        val expected = listOf(intArrayOf(Color.RED, Color.BLUE, Color.BLUE, Color.RED),
            intArrayOf(Color.BLUE, Color.RED, Color.RED, Color.BLUE))
        VideoGifSource.open(context, clip).use { reader ->
            for ((index, time) in listOf(0L, 30L).withIndex()) {
                val image = reader.frame(time, 2)
                try {
                    assertEquals(2, image.width)
                    assertEquals(2, image.height)
                    val pixels = IntArray(4)
                    image.getPixels(pixels, 0, 2, 0, 0, 2, 2)
                    assertArrayEquals(expected[index], pixels)
                } finally { image.recycle() }
            }
        }
    }

    private data class CompressionHeaderGif(val bytes: ByteArray, val codeOffsets: List<Int>)

    private fun compressionHeaderGif(minimum: Int): CompressionHeaderGif {
        require(minimum == 2 || minimum == 8)
        val output = ByteArrayOutputStream()
        fun word(value: Int) { output.write(value and 255); output.write(value ushr 8) }
        fun hex(value: String) = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        output.write("GIF89a".toByteArray(Charsets.US_ASCII))
        word(2); word(2)
        output.write(128 or (minimum - 1))
        output.write(0); output.write(0)
        val colors = 1 shl minimum
        repeat(colors) { index ->
            output.write(if (index == 0) 255 else 0)
            output.write(0)
            output.write(if (index == colors - 1) 255 else 0)
        }
        output.write(byteArrayOf(0x21, 0xff.toByte(), 11))
        output.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
        output.write(byteArrayOf(3, 1, 2, 0, 0))
        // Independent fixed payloads: clear,literal for each of four pixels, then end.
        // Index 0 is red and the last palette index is blue. No production GIF encoder.
        val payloads = if (minimum == 2) listOf("04c71105", "1c417005")
            else listOf("000100fc07f01f40000101", "00ff0104001000c07f0101")
        val offsets = mutableListOf<Int>()
        for ((index, payload) in payloads.withIndex()) {
            output.write(byteArrayOf(0x21, 0xf9.toByte(), 4, (if (index == 0) 4 else 8).toByte()))
            word(if (index == 0) 3 else 9)
            output.write(0); output.write(0)
            output.write(0x2c)
            word(0); word(0); word(2); word(2)
            output.write(0)
            offsets += output.size()
            output.write(minimum)
            val packed = hex(payload)
            output.write(packed.size); output.write(packed); output.write(0)
        }
        output.write(0x3b)
        val result = output.toByteArray()
        assertEquals(if (minimum == 2) listOf(62, 87) else listOf(818, 850), offsets)
        assertEquals(if (minimum == 2) 95 else 865, result.size)
        assertEquals(listOf(minimum, minimum), offsets.map { result[it].toInt() and 255 })
        return CompressionHeaderGif(result, offsets)
    }

    @Test fun newPhotoSequenceUsesTheRealPickerAndPreservesOwnershipUntilValidation() = isolated { context ->
        val red = photo("gz-sequence-red.png", Color.RED)
        val blue = photo("gz-sequence-blue.png", Color.BLUE)
        val broken = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "gz-sequence-broken.png", "image/png") {
            it.write(byteArrayOf(9, 19, 29))
        }
        val redBytes = bytes(red)
        val blueBytes = bytes(blue)
        val picker = DelayedPicker()
        mount(context.filesDir, GifDocument(), picker)
        option("New photo sequence")
        rule.waitUntil(15_000) { picker.photoCodes.size == 1 }
        assertEquals(GifDocument(), current)
        rule.runOnIdle { picker.deliverPhotos(picker.photoCodes.single(), listOf(blue, red)) }
        val newSequence = GifDocument(frames = listOf(blue.toString(), red.toString()))
        rule.waitUntil(15_000) { current == newSequence }
        rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == GifDocument() }
        rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == newSequence }

        rule.onNodeWithText("Timing").performScrollTo().performClick()
        rule.onNodeWithText("Play once").performClick()
        rule.waitUntil(15_000) { !current.forever }
        val edited = current
        val owner = requireNotNull(retained.identity).ownerId
        option("New photo sequence")
        rule.onNodeWithText("Discard", substring = false).performClick()
        rule.waitUntil(15_000) { picker.photoCodes.size == 2 }
        rule.runOnIdle {
            assertEquals(edited, current)
            picker.deliverPhotos(picker.photoCodes.last(), listOf(red, broken))
        }
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText("Photo 2 could not be read. Your current work is unchanged.")
                .fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == newSequence }
        rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == edited }
        assertEquals(owner, requireNotNull(retained.identity).ownerId)

        option("New photo sequence")
        rule.onNodeWithText("Discard", substring = false).performClick()
        rule.waitUntil(15_000) { picker.photoCodes.size == 3 }
        rule.runOnIdle { picker.deliverPhotos(picker.photoCodes.last(), emptyList()) }
        rule.waitForIdle()
        assertEquals(edited, current)
        assertEquals(owner, requireNotNull(retained.identity).ownerId)
        assertArrayEquals(redBytes, bytes(red))
        assertArrayEquals(blueBytes, bytes(blue))
    }

    @Test fun reversedTrimKeepsItsStartAndCommitsTheShownRange() = isolated { context ->
        val red = photo("gz-trim-red.png", Color.RED)
        val blue = photo("gz-trim-blue.png", Color.BLUE)
        val green = photo("gz-trim-green.png", Color.GREEN)
        val originals = listOf(red, blue, green).associateWith(::bytes)
        val frames = listOf(red, blue, green, red).mapIndexed { index, uri ->
            GifPhotoFrame(java.util.UUID.randomUUID().toString(), uri.toString(),
                listOf(100, 200, 350, 400)[index])
        }
        val original = GifDocument(size = GifSize.SMALL).withPhotoTrack(GifPhotoTrack(frames))
        mount(context.filesDir, original)
        fun checkpoint() = savePhotoCheckpoint(context, "GIF trim checkpoint")
        checkpoint()
        val owner = requireNotNull(retained.identity).ownerId
        fun action(label: String) {
            rule.onNodeWithText(label, substring = false).performScrollTo().assertIsEnabled().performClick()
        }
        fun shown(label: String) {
            rule.onNodeWithText(label, substring = false).performScrollTo().assertIsDisplayed()
        }
        fun notice(label: String) {
            rule.waitUntil(15_000) { rule.onAllNodesWithText(label, substring = false).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText(label, substring = false).assertIsDisplayed()
        }
        val undo = rule.onNodeWithContentDescription("Undo", substring = false)
        val redo = rule.onNodeWithContentDescription("Redo", substring = false)

        rule.onNodeWithText("Split hold", substring = false).performScrollTo().assertIsNotEnabled()
        shown("Split hold needs at least 200 ms (two 100 ms photos).")
        action("Photo 2")
        action("Split hold")
        rule.waitUntil(15_000) { current.photoTrack?.frames?.size == 5 }
        val split = requireNotNull(current.photoTrack).frames
        assertEquals(listOf(100, 100, 100, 350, 400), split.map { it.holdMs })
        assertEquals(frames[1].id, split[1].id)
        assertNotEquals(split[1].id, split[2].id)
        assertEquals(frames.sumOf { it.holdMs }, split.sumOf { it.holdMs })
        undo.assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == original }
        checkpoint()
        assertTrue(retained.history.undo.isEmpty())

        action("Photo 3")
        action("Set trim start")
        shown("Trim range: Photo 3 only")
        action("Photo 2")
        shown("Trim start: Photo 3. Choose Photo 3 or later.")
        checkpoint()
        val refusedHistory = retained.history
        val refusedRevision = retained.contentRevision
        action("Keep through this photo")
        notice("Trim end is before Photo 3. Start kept at Photo 3.")
        checkpoint()
        assertEquals(original, current)
        assertEquals(refusedHistory.undo, retained.history.undo)
        assertEquals(refusedHistory.redo, retained.history.redo)
        assertEquals(refusedRevision, retained.contentRevision)
        assertEquals(owner, requireNotNull(retained.identity).ownerId)
        action("Photo 3")
        rule.onNodeWithText("Trim start set", substring = false).performScrollTo().assertIsEnabled()
        action("Photo 4")
        shown("Trim range: Photos 3–4 (2 photos)")
        val heldEnd = requireNotNull(rule.onNodeWithText("Keep through this photo", substring = false)
            .performScrollTo().assertIsEnabled().fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)?.action)
        action("Photo 3")
        rule.runOnIdle { heldEnd() }
        checkpoint()
        assertEquals(original, current)
        assertEquals(refusedHistory.undo, retained.history.undo)
        action("Photo 4")
        shown("Trim range: Photos 3–4 (2 photos)")
        action("Keep through this photo")
        val trimmed = original.withPhotoTrack(GifPhotoTrack(frames.drop(2)))
        rule.waitUntil(15_000) { current == trimmed }
        notice("Kept Photos 3–4 (2 photos).")
        checkpoint()
        assertEquals(1, retained.history.undo.size)
        assertEquals(frames.drop(2), requireNotNull(current.photoTrack).frames)
        assertEquals(original, retained.history.undo.single().document)
        assertTrue(retained.history.redo.isEmpty())
        assertEquals(owner, requireNotNull(retained.identity).ownerId)
        rule.onNodeWithText("Keep through this photo", substring = false).performScrollTo().assertIsNotEnabled()
        assertEquals(trimmed, GifStore.decodeRecovery(GifStore.encodeRecovery(trimmed)))

        undo.assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == original }
        checkpoint()
        assertTrue(retained.history.undo.isEmpty())
        assertEquals(frames, requireNotNull(current.photoTrack).frames)
        redo.assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == trimmed }
        action("Photo 1")
        action("Set trim start")
        action("Photo 2")
        shown("Trim range: Photos 1–2 (2 photos)")
        checkpoint()
        val wholeHistory = retained.history
        val wholeRevision = retained.contentRevision
        action("Keep through this photo")
        notice("This range already includes every photo. Trim start kept.")
        checkpoint()
        assertEquals(trimmed, current)
        assertEquals(wholeHistory.undo, retained.history.undo)
        assertEquals(wholeHistory.redo, retained.history.redo)
        assertEquals(wholeRevision, retained.contentRevision)
        action("Photo 1")
        rule.onNodeWithText("Trim start set", substring = false).performScrollTo().assertIsEnabled()
        assertEquals(owner, requireNotNull(retained.identity).ownerId)
        originals.forEach { (uri, originalBytes) -> assertArrayEquals(originalBytes, bytes(uri)) }
    }

    @Test fun partialPhotoImportReportsActualCountsAndKeepsOrder() = isolated { context ->
        val red = photo("gz-count-red.png", Color.RED)
        val blue = photo("gz-count-blue.png", Color.BLUE)
        val green = photo("gz-count-green.png", Color.GREEN)
        val broken = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "gz-count-broken.png", "image/png") {
            it.write(byteArrayOf(9, 19, 29))
        }
        val originals = listOf(red, blue, green, broken).associateWith(::bytes)
        val frames = List(18) { index ->
            GifPhotoFrame(java.util.UUID.randomUUID().toString(),
                (if (index % 2 == 0) red else blue).toString(), 350)
        }
        val original = GifDocument(size = GifSize.SMALL).withPhotoTrack(GifPhotoTrack(frames))
        val picker = DelayedPicker()
        mount(context.filesDir, original, picker)
        fun checkpoint() = savePhotoCheckpoint(context, "GIF count checkpoint")
        checkpoint()
        val owner = requireNotNull(retained.identity).ownerId
        fun notice(label: String) {
            rule.waitUntil(15_000) { rule.onAllNodesWithText(label, substring = false).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText(label, substring = false).assertIsDisplayed()
        }
        fun pick(uris: List<Uri>) {
            val count = picker.photoCodes.size
            option("Add photos…")
            rule.waitUntil(15_000) { picker.photoCodes.size == count + 1 }
            rule.runOnIdle { picker.deliverPhotos(picker.photoCodes.last(), uris) }
        }
        val undo = rule.onNodeWithContentDescription("Undo", substring = false)
        val redo = rule.onNodeWithContentDescription("Redo", substring = false)
        pick(listOf(green, blue, red))
        rule.waitUntil(15_000) { current.photoTrack?.frames?.size == 20 }
        val firstImport = current
        val imported = requireNotNull(firstImport.photoTrack).frames
        notice("Added 2 photos · skipped 1 photo (20 maximum).")
        checkpoint()
        assertEquals(1, retained.history.undo.size)
        assertEquals(frames, imported.take(18))
        assertEquals(listOf(green.toString(), blue.toString()), imported.drop(18).map { it.uri })
        assertEquals(20, imported.map { it.id }.toSet().size)
        assertEquals(original, retained.history.undo.single().document)
        assertEquals(owner, requireNotNull(retained.identity).ownerId)
        rule.onNodeWithText("Split hold", substring = false).performScrollTo().assertIsNotEnabled()
        rule.onNodeWithText("Split hold needs a free photo slot (20 maximum).", substring = false)
            .performScrollTo().assertIsDisplayed()
        assertEquals(firstImport, GifStore.decodeRecovery(GifStore.encodeRecovery(firstImport)))
        undo.assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == original }
        checkpoint()
        assertTrue(retained.history.undo.isEmpty())
        redo.assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == firstImport }
        checkpoint()
        assertEquals(1, retained.history.undo.size)
        undo.assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == original }
        checkpoint()
        assertTrue(retained.history.undo.isEmpty())

        rule.onNodeWithText("Duplicate photo", substring = false).performScrollTo().assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current.photoTrack?.frames?.size == 19 }
        checkpoint()
        assertEquals(1, retained.history.undo.size)
        val nineteen = current
        val retainedNineteen = requireNotNull(nineteen.photoTrack).frames
        pick(listOf(green, blue, red))
        rule.waitUntil(15_000) { current.photoTrack?.frames?.size == 20 }
        notice("Added 1 photo · skipped 2 photos (20 maximum).")
        checkpoint()
        assertEquals(2, retained.history.undo.size)
        assertEquals(retainedNineteen, requireNotNull(current.photoTrack).frames.take(19))
        assertEquals(green.toString(), requireNotNull(current.photoTrack).frames.last().uri)
        undo.assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == nineteen }
        checkpoint()
        assertEquals(1, retained.history.undo.size)
        pick(listOf(green))
        rule.waitUntil(15_000) { current.photoTrack?.frames?.size == 20 }
        notice("Added 1 photo.")
        checkpoint()
        assertEquals(2, retained.history.undo.size)
        undo.assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == nineteen }
        checkpoint()
        assertEquals(1, retained.history.undo.size)

        val preservedHistory = retained.history
        val preservedRevision = retained.contentRevision
        pick(emptyList())
        rule.waitForIdle()
        checkpoint()
        assertEquals(nineteen, current)
        assertEquals(preservedHistory.undo, retained.history.undo)
        assertEquals(preservedHistory.redo, retained.history.redo)
        assertEquals(preservedRevision, retained.contentRevision)
        val canceledCode = picker.photoCodes.last()
        rule.runOnIdle { picker.deliverPhotos(canceledCode, listOf(red)) }
        rule.waitForIdle()
        checkpoint()
        assertEquals(nineteen, current)

        val picks = picker.photoCodes.size
        option("New photo sequence")
        rule.waitUntil(15_000) { picker.photoCodes.size == picks + 1 }
        rule.runOnIdle { picker.deliverPhotos(picker.photoCodes.last(), listOf(blue, broken)) }
        notice("Photo 2 could not be read. Your current work is unchanged.")
        checkpoint()
        assertEquals(nineteen, current)
        assertEquals(preservedHistory.undo, retained.history.undo)
        assertEquals(preservedHistory.redo, retained.history.redo)
        assertEquals(preservedRevision, retained.contentRevision)
        assertEquals(owner, requireNotNull(retained.identity).ownerId)
        assertEquals(nineteen, GifStore.decodeRecovery(GifStore.encodeRecovery(nineteen)))
        originals.forEach { (uri, originalBytes) -> assertArrayEquals(originalBytes, bytes(uri)) }
    }

    /** Read the live retained session through the existing Save callback, not a stale mount snapshot. */
    private fun savePhotoCheckpoint(context: Context, name: String): GifWorkspaceSession {
        val expected = current
        val callbacks = sessionUpdates
        val firstSave = retained.identity?.project == null
        option("Save project")
        if (firstSave) {
            rule.onNode(hasSetTextAction()).performTextInput(name)
            rule.onNodeWithText("Save", substring = false).assertIsEnabled().performClick()
        }
        rule.waitUntil(15_000) {
            sessionUpdates > callbacks && retained.identity?.project?.name == name &&
                GifStore.loadNamed(context, name)?.content == expected &&
                rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
        }
        assertEquals(expected, current)
        return retained
    }

    @Suppress("DEPRECATION")
    @Test fun legacyPhotoActionsPromoteOnceAndKeepTheEditedHoldThroughNamedReopen() = isolated { context ->
        val red = photo("gz-direct-holds-red.png", Color.RED)
        val blue = photo("gz-direct-holds-blue.png", Color.BLUE)
        val green = photo("gz-direct-holds-green.png", Color.GREEN)
        val originals = listOf(red, blue, green).associateWith(::bytes)
        val sentinel = byteArrayOf(19, 39, 59)
        val output = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "gz-direct-holds-output.gif", "image/gif") {
            it.write(sentinel)
        }
        val legacyName = "Original uniform holds"
        val editedName = "Duplicate and split holds"
        val original = GifDocument(frames = listOf(red.toString(), blue.toString(), green.toString()), size = GifSize.SMALL)
        val legacyWire = GifStore.encode(original)
        assertTrue(legacyWire.startsWith("{\"version\":5,"))
        assertTrue(GifStore.save(context, legacyName, original))
        val legacy = requireNotNull(GifStore.loadNamed(context, legacyName))
        mount(context.filesDir, legacy.content)

        fun action(label: String) {
            rule.onNodeWithText(label, substring = false).performScrollTo().assertIsEnabled().performClick()
        }
        fun heldAction(label: String): () -> Boolean = requireNotNull(
            rule.onNodeWithText(label, substring = false).performScrollTo().assertIsEnabled()
                .fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)?.action
        )
        fun selected(slot: Int) {
            rule.onNodeWithText("Photo " + slot, substring = false).assertIsSelected()
        }
        val undo = rule.onNodeWithContentDescription("Undo", substring = false)
        val redo = rule.onNodeWithContentDescription("Redo", substring = false)

        val twoPhotos = original.copy(frames = original.frames.take(2))
        val onePhoto = original.copy(frames = original.frames.take(1))
        action("Photo 1")
        val heldLegacyRemove = heldAction("Remove photo")
        action("Photo 3")
        rule.runOnIdle {
            heldLegacyRemove()
            assertEquals(original, current)
        }
        selected(3)
        undo.assertIsNotEnabled()
        action("Remove photo")
        rule.waitUntil(15_000) { current == twoPhotos }
        action("Photo 2")
        action("Remove photo")
        rule.waitUntil(15_000) { current == onePhoto }
        rule.onNodeWithTag("workspace-options").performClick()
        rule.onNodeWithTag("workspace-command-save").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithTag("workspace-command-export").performScrollTo().assertIsNotEnabled()
        back()
        assertEquals(0, departures)

        for ((label, holds) in listOf("Duplicate photo" to listOf(350, 350), "Split hold" to listOf(175, 175))) {
            action(label)
            rule.waitUntil(15_000) { current.photoTrack?.frames?.size == 2 }
            val recovered = requireNotNull(current.photoTrack).frames
            assertEquals(listOf(red.toString(), red.toString()), recovered.map { it.uri })
            assertEquals(holds, recovered.map { it.holdMs })
            assertNotEquals(recovered.first().id, recovered.last().id)
            selected(1)
            undo.assertIsEnabled().performClick()
            rule.waitUntil(15_000) { current == onePhoto }
        }
        undo.assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == twoPhotos }
        undo.assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == original }
        undo.assertIsNotEnabled()

        action("Photo 2")
        rule.onNodeWithText("Set trim start", substring = false).assertDoesNotExist()
        action("Split hold")
        rule.waitUntil(15_000) { current.photoTrack?.frames?.size == 4 }
        val firstSplit = requireNotNull(current.photoTrack).frames
        val repeatedBlue = listOf(red.toString(), blue.toString(), blue.toString(), green.toString())
        assertEquals(repeatedBlue, firstSplit.map { it.uri })
        assertEquals(listOf(350, 175, 175, 350), firstSplit.map { it.holdMs })
        assertEquals(4, firstSplit.map { it.id }.toSet().size)
        selected(2)
        undo.assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == original }
        undo.assertIsNotEnabled()
        selected(2)

        action("Duplicate photo")
        rule.waitUntil(15_000) { current.photoTrack?.frames?.size == 4 }
        val duplicated = current
        val duplicatedWire = GifStore.encode(duplicated)
        val frames = requireNotNull(duplicated.photoTrack).frames
        assertTrue(duplicatedWire.startsWith("{\"version\":6,"))
        assertEquals(repeatedBlue, frames.map { it.uri })
        assertEquals(List(4) { 350 }, frames.map { it.holdMs })
        assertEquals(4, frames.map { it.id }.toSet().size)
        val originalBlue = frames[1]
        val duplicate = frames[2]
        assertEquals(originalBlue, duplicate.copy(id = originalBlue.id))
        selected(2)
        undo.assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == original }
        assertEquals(legacyWire, GifStore.encode(current))
        undo.assertIsNotEnabled()
        selected(2)
        redo.assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == duplicated }
        assertEquals(duplicatedWire, GifStore.encode(current))
        selected(2)

        action("Photo 3")
        val heldAssembly = listOf("← Earlier", "Later →", "Remove photo", "Set trim start")
            .associateWith(::heldAction)
        action("Photo 2")
        heldAssembly.forEach { (label, invoke) ->
            rule.runOnIdle {
                invoke()
                assertEquals("Held " + label + " changed the selected sibling", duplicated, current)
            }
            selected(2)
        }
        rule.onNodeWithText("Keep through this photo", substring = false).assertIsNotEnabled()

        action("Set trim start")
        action("Photo 3")
        val heldTrimEnd = heldAction("Keep through this photo")
        action("Photo 4")
        rule.runOnIdle {
            heldTrimEnd()
            assertEquals(duplicated, current)
        }
        selected(4)
        action("Photo 3")
        action("Keep through this photo")
        val trimmed = duplicated.withPhotoTrack(GifPhotoTrack(listOf(originalBlue, duplicate)))
        rule.waitUntil(15_000) { current == trimmed }
        selected(2)
        undo.assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == duplicated }
        selected(3)

        action("Later →")
        val moved = listOf(frames[0], originalBlue, frames[3], duplicate)
        rule.waitUntil(15_000) { current.photoTrack?.frames == moved }
        selected(4)
        action("Photo 2")
        action("Remove photo")
        rule.waitUntil(15_000) { current.photoTrack?.frames == listOf(frames[0], frames[3], duplicate) }
        action("Photo 3")
        action("Split hold")
        rule.waitUntil(15_000) { current.photoTrack?.frames?.size == 4 }
        val edited = current
        val split = requireNotNull(edited.photoTrack).frames
        assertEquals(listOf(frames[0], frames[3], duplicate.copy(holdMs = 175)), split.take(3))
        assertEquals(split[2], split[3].copy(id = duplicate.id))
        assertEquals(4, split.map { it.id }.toSet().size)
        assertTrue(split.none { it.id == originalBlue.id })
        selected(3)

        option("Save project")
        rule.onNode(hasSetTextAction()).performTextInput(editedName)
        rule.onNodeWithText("Save", substring = false).performClick()
        rule.waitUntil(15_000) {
            GifStore.loadNamed(context, editedName)?.content == edited && retained.identity?.project?.name == editedName
        }
        val saved = requireNotNull(GifStore.loadNamed(context, editedName))
        val owner = requireNotNull(retained.identity).ownerId
        back()
        rule.waitUntil(15_000) { departures == 1 }

        val picker = DelayedPicker()
        current = GifDocument()
        retained = GifWorkspaceSession()
        rule.activityRule.scenario.recreate()
        rule.activityRule.scenario.onActivity { activity ->
            activity.setContent { Workspace(context.filesDir, GifDocument(), picker) }
        }
        rule.waitForIdle()
        option("Open project…")
        rule.onNodeWithText(editedName, substring = false).performClick()
        rule.waitUntil(15_000) {
            current == edited && retained.identity?.project == saved.project && retained.identity?.ownerId != owner
        }
        assertEquals(split.map { it.id }, requireNotNull(current.photoTrack).frames.map { it.id })
        option("Export GIF…")
        rule.waitUntil(30_000) { picker.exportCodes.size == 1 }
        assertArrayEquals(sentinel, bytes(output))
        rule.runOnIdle { picker.deliver(picker.exportCodes.single(), output) }
        val journal = PendingExportJournal(context.filesDir)
        rule.waitUntil(30_000) { bytes(output).startsWithGif() && journal.read(ExportWorkspace.GIF) == null }
        val encoded = bytes(output)
        assertEquals(listOf(35, 35, 18, 17), readGifDelays(encoded))
        val movie = requireNotNull(Movie.decodeByteArray(encoded, 0, encoded.size))
        assertEquals(1_050, movie.duration())
        val bitmap = Bitmap.createBitmap(movie.width(), movie.height(), Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            for ((time, color) in listOf(175 to Color.RED, 525 to Color.GREEN, 790 to Color.BLUE, 960 to Color.BLUE)) {
                bitmap.eraseColor(Color.TRANSPARENT)
                movie.setTime(time)
                movie.draw(canvas, 0f, 0f)
                assertEquals("Decoded photo at " + time + " ms", color, bitmap.getPixel(bitmap.width / 2, bitmap.height / 2))
            }
        } finally { bitmap.recycle() }
        assertEquals(saved, GifStore.loadNamed(context, editedName))
        assertEquals(legacy, GifStore.loadNamed(context, legacyName))
        assertEquals(legacyWire, GifStore.encode(requireNotNull(GifStore.loadNamed(context, legacyName)).content))
        originals.forEach { (uri, originalBytes) -> assertArrayEquals(originalBytes, bytes(uri)) }
    }

    @Test fun individualHoldsAndPingPongReachNamedSaveAndExactGifControlWords() = isolated { context ->
        val red = photo("gz-timing-red.png", Color.RED)
        val blue = photo("gz-timing-blue.png", Color.BLUE)
        val green = photo("gz-timing-green.png", Color.GREEN)
        val originalBytes = listOf(red, blue, green).associateWith(::bytes)
        val sentinel = byteArrayOf(19, 29, 39)
        val output = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "gz-timing-output.gif", "image/gif") {
            it.write(sentinel)
        }
        val pickup = DelayedPicker()
        val initial = GifDocument(frames = listOf(red.toString(), blue.toString(), green.toString()), size = GifSize.SMALL)
        val legacyWire = GifStore.encode(initial)
        assertEquals(initial, GifStore.decode(legacyWire))
        assertTrue(legacyWire.startsWith("{\"version\":5,"))
        mount(context.filesDir, initial, pickup)

        rule.onNodeWithText("Timing").performScrollTo().performClick()
        rule.onNodeWithText("Set individual holds", substring = false).performScrollTo().performClick()
        rule.waitUntil(15_000) { current.photoTrack != null }
        val adopted = requireNotNull(current.photoTrack)
        assertEquals(initial.frames, adopted.frames.map { it.uri })
        assertEquals(3, adopted.frames.map { it.id }.toSet().size)
        rule.onNodeWithText("Photos", substring = false).performScrollTo().performClick()
        rule.onNodeWithText("Split hold", substring = false).performScrollTo().performClick()
        rule.waitUntil(15_000) { current.photoTrack?.frames?.size == 4 }
        val split = requireNotNull(current.photoTrack)
        assertEquals(listOf(175, 175, 350, 350), split.frames.map { it.holdMs })
        assertEquals(listOf(red.toString(), red.toString(), blue.toString(), green.toString()),
            split.frames.map { it.uri })
        assertEquals(adopted.frames[0].id, split.frames[0].id)
        assertEquals(adopted.frames.drop(1), split.frames.drop(2))
        assertEquals(4, split.frames.map { it.id }.toSet().size)

        rule.onNodeWithText("Timing", substring = false).performScrollTo().performClick()
        rule.onNodeWithText("Ping-pong", substring = false).performScrollTo().performClick()
        rule.waitUntil(15_000) { current.photoDirection == GifPhotoDirection.PING_PONG }
        rule.onNodeWithText("200%", substring = false).performScrollTo().performClick()
        rule.waitUntil(15_000) { current.photoSpeedPercent == 200 }
        val timed = current
        val payload = GifStore.encode(timed)
        assertTrue(payload.startsWith("{\"version\":6,"))
        assertEquals(timed, GifStore.decode(payload))
        assertNull(GifStore.decode(payload.replaceFirst("\"version\":6", "\"version\":5")))
        assertNull(GifStore.decode(payload.replaceFirst("\"holdMs\":175", "\"holdMs\":175,\"holdMs\":175")))
        assertEquals(legacyWire, GifStore.encode(initial))

        option("Save project")
        rule.onNode(hasSetTextAction()).performTextInput("Exact photo holds")
        rule.onNodeWithText("Save", substring = false).performClick()
        rule.waitUntil(15_000) { GifStore.loadNamed(context, "Exact photo holds")?.content == timed }
        option("Export GIF…")
        rule.waitUntil(30_000) { pickup.exportCodes.size == 1 }
        assertArrayEquals(sentinel, bytes(output))
        rule.runOnIdle { pickup.deliver(pickup.exportCodes.single(), output) }
        val journal = PendingExportJournal(context.filesDir)
        rule.waitUntil(30_000) {
            bytes(output).startsWithGif() && journal.read(ExportWorkspace.GIF) == null
        }
        assertEquals(listOf(9, 9, 17, 18, 17, 9), readGifDelays(bytes(output)))
        assertEquals(timed, GifStore.loadNamed(context, "Exact photo holds")?.content)
        originalBytes.forEach { (uri, saved) -> assertArrayEquals(saved, bytes(uri)) }
    }

    @Suppress("DEPRECATION")
    @Test fun verifiedPhotoRelinksOnlyExactBytesAndKeepsTheSavedSequence() = isolated { context ->
        val red = photo("gz-relink-red.png", Color.RED)
        val blue = photo("gz-relink-blue.png", Color.BLUE)
        val redBytes = bytes(red)
        val blueBytes = bytes(blue)
        val replacement = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "gz-relink-identical.png", "image/png") {
            it.write(redBytes)
        }
        val sentinel = byteArrayOf(19, 39, 59)
        val originalOutput = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "gz-relink-before.gif", "image/gif") {
            it.write(sentinel)
        }
        val recoveredOutput = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "gz-relink-after.gif", "image/gif") {
            it.write(sentinel)
        }
        val track = GifPhotoTrack(listOf(
            GifPhotoFrame("71c80511-cc86-466e-b8dd-92a679f4e06b", red.toString(), 230),
            GifPhotoFrame("7fc162bf-caf6-4023-9873-78c1e8e7d7f1", blue.toString(), 470)
        ))
        val initial = GifDocument(size = GifSize.SMALL).withPhotoTrack(track)
        val oldWire = GifStore.encode(initial)
        assertTrue(oldWire.startsWith("{\"version\":6,"))
        assertEquals(initial, GifStore.decode(oldWire))

        val picker = DelayedPicker()
        val journal = PendingExportJournal(context.filesDir)
        fun export(destination: Uri, ordinal: Int): ByteArray {
            option("Export GIF…")
            rule.waitUntil(30_000) { picker.exportCodes.size == ordinal }
            assertArrayEquals(sentinel, bytes(destination))
            rule.runOnIdle { picker.deliver(picker.exportCodes.last(), destination) }
            rule.waitUntil(30_000) {
                bytes(destination).startsWithGif() && journal.read(ExportWorkspace.GIF) == null
            }
            return bytes(destination)
        }

        mount(context.filesDir, initial, picker)
        val exactGif = export(originalOutput, 1)
        assertEquals(listOf(23, 47), readGifDelays(exactGif))

        rule.onNode(hasText("Photos", substring = false) and hasClickAction()).performScrollTo().performClick()
        rule.onNodeWithText("Verify original photo", substring = false).performScrollTo().performClick()
        rule.waitUntil(15_000) { current.photoTrack?.frames?.first()?.sourceIdentity != null }
        val bound = current
        val boundTrack = requireNotNull(bound.photoTrack)
        val fingerprint = requireNotNull(boundTrack.frames.first().sourceIdentity)
        assertEquals(redBytes.size.toLong(), fingerprint.bytes)
        assertEquals(track.frames.first(), boundTrack.frames.first().copy(sourceIdentity = null))
        assertEquals(track.frames.last(), boundTrack.frames.last())
        val verifiedWire = GifStore.encode(bound)
        assertTrue(verifiedWire.startsWith("{\"version\":10,"))
        assertEquals(bound, GifStore.decode(verifiedWire))
        assertNull(GifStore.decode(verifiedWire.replaceFirst("\"version\":10", "\"version\":6")))
        assertNull(GifStore.decode(verifiedWire.replace(fingerprint.sha256, "not-a-digest")))

        // Change the test-owned provider entry after verification, then trigger a real preview read.
        requireNotNull(resolver.openOutputStream(red, "wt")).use { it.write(blueBytes) }
        rule.onNodeWithText("Photo 2", substring = false).performScrollTo().performClick()
        rule.onNodeWithText("Photo 1", substring = false).performScrollTo().performClick()
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText("Photo 1 unavailable. Relink its original source.")
                .fetchSemanticsNodes().isNotEmpty()
        }
        val owner = requireNotNull(retained.identity).ownerId
        val beforeRejectedRelink = retained.history
        val relink = "Relink original photo…"
        rule.onNodeWithText(relink).performScrollTo().performClick()
        rule.waitUntil(15_000) { picker.sourceCodes.size == 1 }
        val code = picker.sourceCodes.single()
        assertArrayEquals(blueBytes, bytes(blue))
        val refusal = "This file could not be verified as the original photo. No edits changed."
        val autoAdvance = rule.mainClock.autoAdvance
        // The refusal clears on the Compose clock. Observe each frame before it can expire.
        rule.mainClock.autoAdvance = false
        try {
            val dispatched = rule.runOnIdle { picker.deliver(code, blue) }
            try {
                rule.waitUntil(15_000) {
                    rule.mainClock.advanceTimeByFrame()
                    rule.onAllNodesWithText(refusal, substring = false).fetchSemanticsNodes().isNotEmpty()
                }
            } catch (timeout: ComposeTimeoutException) {
                val relinkEnabled = rule.onAllNodesWithText(relink, substring = false).fetchSemanticsNodes()
                    .any { SemanticsProperties.Disabled !in it.config }
                val visibleText = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
                    .fetchSemanticsNodes().filter { !it.boundsInRoot.isEmpty }
                    .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                    .joinToString(limit = 24) { it.text }
                throw AssertionError("Wrong-source picker code $code dispatched=$dispatched, " +
                    "relinkEnabled=$relinkEnabled, visible text=[$visibleText]", timeout)
            }
            assertTrue("Wrong-source picker code $code must be recognized", dispatched)
            rule.onNodeWithText(refusal, substring = false).assertIsDisplayed()
        } finally {
            rule.mainClock.autoAdvance = autoAdvance
        }
        assertEquals(bound, current)
        assertEquals(verifiedWire, GifStore.encode(current))
        assertEquals(owner, requireNotNull(retained.identity).ownerId)
        assertEquals(beforeRejectedRelink, retained.history)
        assertArrayEquals(sentinel, bytes(recoveredOutput))

        rule.onNodeWithText("Relink original photo…").performScrollTo().performClick()
        rule.waitUntil(15_000) { picker.sourceCodes.size == 2 }
        rule.runOnIdle { picker.deliver(picker.sourceCodes.last(), replacement) }
        val recovered = bound.withPhotoTrack(GifPhotoTrack(listOf(
            boundTrack.frames.first().copy(uri = replacement.toString()), boundTrack.frames.last()
        )))
        rule.waitUntil(15_000) { current == recovered }
        assertEquals(owner, requireNotNull(retained.identity).ownerId)
        rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == bound }
        rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == recovered }

        option("Save project")
        rule.onNode(hasSetTextAction()).performTextInput("Verified original")
        rule.onNodeWithText("Save", substring = false).performClick()
        rule.waitUntil(15_000) {
            GifStore.loadNamed(context, "Verified original")?.content == recovered &&
                retained.identity?.project?.name == "Verified original"
        }
        option("Open project…")
        rule.onNodeWithText("Verified original", substring = false).performClick()
        rule.waitUntil(15_000) {
            retained.identity?.ownerId != owner && current == recovered
        }
        assertArrayEquals(exactGif, export(recoveredOutput, 2))
        assertArrayEquals(blueBytes, bytes(red))
        assertArrayEquals(blueBytes, bytes(blue))
        assertArrayEquals(redBytes, bytes(replacement))

        val savedBefore = requireNotNull(GifStore.loadNamed(context, "Verified original"))
        val partialOwner = requireNotNull(retained.identity).ownerId
        val surviving = requireNotNull(recovered.photoTrack).frames.first()
        val partial = recovered.withPhotoTrack(GifPhotoTrack(listOf(surviving)))
        val rescuedOriginal = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "gz-relink-last-original.png",
            "image/png") { it.write(redBytes) }
        fun photoAction(label: String) {
            rule.onNode(hasText(label, substring = false) and hasClickAction())
                .performScrollTo().assertIsEnabled().performClick()
        }

        photoAction("Photos")
        photoAction("Photo 2")
        try {
            // The remaining slot keeps its verified red fingerprint when its locator stops matching.
            requireNotNull(resolver.openOutputStream(replacement, "wt")).use { it.write(blueBytes) }
            photoAction("Remove photo")
            rule.waitUntil(15_000) { current == partial }
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Photo 1 unavailable. Relink its original source.", substring = false)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            val retainedRelink = requireNotNull(rule.onNode(hasText(relink, substring = false) and hasClickAction())
                .performScrollTo().assertIsEnabled().fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)?.action)
            option("Open project…")
            val projects = rule.onNodeWithText("Saved GIF projects", substring = false)
            rule.waitUntil(15_000) { projects.isDisplayed() }
            rule.runOnIdle { retainedRelink() }
            rule.waitForIdle()
            projects.assertIsDisplayed()
            assertEquals(2, picker.sourceCodes.size)
            assertEquals(partial, current)
            rule.onNode(hasText("Close", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsEnabled().performClick()
            rule.waitUntil(15_000) { rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }

            photoAction(relink)
            rule.waitUntil(15_000) { picker.sourceCodes.size == 3 }
            rule.runOnIdle { assertTrue(picker.deliver(picker.sourceCodes.last(), rescuedOriginal)) }
            val relinkedFrame = surviving.copy(uri = rescuedOriginal.toString())
            val relinkedPartial = partial.withPhotoTrack(GifPhotoTrack(listOf(relinkedFrame)))
            rule.waitUntil(15_000) { current == relinkedPartial }
            rule.onNodeWithText("Photo 1", substring = false).assertIsSelected()
            assertEquals(partialOwner, requireNotNull(retained.identity).ownerId)
            assertEquals(relinkedPartial, GifStore.decodeRecovery(GifStore.encodeRecovery(relinkedPartial)))

            rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
            rule.waitUntil(15_000) { current == partial }
            rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
            rule.waitUntil(15_000) { current == relinkedPartial }

            rule.onNodeWithTag("workspace-options").performClick()
            rule.onNodeWithTag("workspace-command-save").performScrollTo().assertIsNotEnabled()
            rule.onNodeWithTag("workspace-command-export").performScrollTo().assertIsNotEnabled()
            back()
            assertEquals(0, departures)
            option("Add photos…")
            rule.waitUntil(15_000) { picker.photoCodes.size == 1 }
            rule.runOnIdle { picker.deliverPhotos(picker.photoCodes.single(), listOf(blue)) }
            rule.waitUntil(15_000) { current.photoTrack?.frames?.size == 2 }
            val reassembled = current
            val restoredFrames = requireNotNull(reassembled.photoTrack).frames
            assertEquals(relinkedFrame, restoredFrames.first())
            assertEquals(blue.toString(), restoredFrames.last().uri)
            assertEquals(listOf(230, 350), restoredFrames.map { it.holdMs })
            assertNotEquals(restoredFrames.first().id, restoredFrames.last().id)
            rule.onNodeWithText("Photo 1", substring = false).assertIsSelected()

            val restoredName = "Recovered last photo"
            option("Save project as…")
            rule.onNode(hasSetTextAction()).performTextReplacement(restoredName)
            rule.onNodeWithText("Save", substring = false).performClick()
            rule.waitUntil(15_000) {
                GifStore.loadNamed(context, restoredName)?.content == reassembled &&
                    retained.identity?.project?.name == restoredName
            }
            val savedRestored = requireNotNull(GifStore.loadNamed(context, restoredName))
            option("Open project…")
            rule.onNodeWithText(restoredName, substring = false).performClick()
            rule.waitUntil(15_000) {
                current == reassembled && retained.identity?.project == savedRestored.project &&
                    retained.identity?.ownerId != partialOwner
            }

            val restoredOutput = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "gz-relink-last-restored.gif",
                "image/gif") { it.write(sentinel) }
            val encoded = export(restoredOutput, 3)
            assertEquals(listOf(23, 35), readGifDelays(encoded))
            val movie = requireNotNull(Movie.decodeByteArray(encoded, 0, encoded.size))
            assertEquals(580, movie.duration())
            val frame = Bitmap.createBitmap(movie.width(), movie.height(), Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(frame)
                for ((time, color) in listOf(100 to Color.RED, 400 to Color.BLUE)) {
                    frame.eraseColor(Color.TRANSPARENT)
                    movie.setTime(time)
                    movie.draw(canvas, 0f, 0f)
                    assertEquals("Reopened photo at " + time + " ms", color, frame.getPixel(frame.width / 2, frame.height / 2))
                }
            } finally { frame.recycle() }
            assertEquals(savedRestored, GifStore.loadNamed(context, restoredName))
            assertArrayEquals(redBytes, bytes(rescuedOriginal))
            assertArrayEquals(blueBytes, bytes(blue))
            assertArrayEquals(blueBytes, bytes(red))
        } finally {
            requireNotNull(resolver.openOutputStream(replacement, "wt")).use { it.write(redBytes) }
        }
        assertEquals(savedBefore, GifStore.loadNamed(context, "Verified original"))
        assertArrayEquals(redBytes, bytes(replacement))
    }

    @Suppress("DEPRECATION")
    @Test fun timedPhotoCaptionSplitsHoldsAndChangesOnlyItsEncodedTimeRange() = isolated { context ->
        val red = photo("gz-timed-caption-red.png", Color.RED)
        val blue = photo("gz-timed-caption-blue.png", Color.BLUE)
        val originals = listOf(red, blue).associateWith(::bytes)
        val sentinel = byteArrayOf(11, 42, 79)
        val output = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "gz-timed-caption.gif", "image/gif") {
            it.write(sentinel)
        }
        val picker = DelayedPicker()
        val initial = GifDocument(frames = listOf(red.toString(), blue.toString()), size = GifSize.SMALL)
        val legacy = GifStore.encode(initial)
        mount(context.filesDir, initial, picker)

        rule.onNodeWithText("Captions", substring = false).performScrollTo().performClick()
        rule.onNodeWithTag("gif-add-timed-caption").performScrollTo().performClick()
        rule.onNodeWithTag("gif-timed-caption-text").performTextReplacement("TIMED")
        rule.onNodeWithTag("gif-timed-caption-start").performTextReplacement("0.10")
        rule.onNodeWithTag("gif-timed-caption-end").performTextReplacement("0.50")
        rule.onNodeWithTag("gif-timed-caption-apply").assertIsDisplayed().assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current.timedCaptions != null }
        val edited = current
        val cue = requireNotNull(edited.timedCaptions).items.single()
        assertEquals(10L, cue.start)
        assertEquals(50L, cue.end)
        assertEquals("TIMED", cue.text)
        val wire = GifStore.encode(edited)
        assertTrue(wire.startsWith("{\"version\":7,"))
        assertEquals(edited, GifStore.decode(wire))
        assertNull(GifStore.decode(wire.replaceFirst("\"version\":7", "\"version\":6")))
        assertEquals(legacy, GifStore.encode(initial))

        option("Save project")
        rule.onNode(hasSetTextAction()).performTextInput("Timed photo caption")
        rule.onNodeWithText("Save", substring = false).performClick()
        rule.waitUntil(15_000) { GifStore.loadNamed(context, "Timed photo caption")?.content == edited }
        option("Export GIF…")
        rule.waitUntil(30_000) { picker.exportCodes.size == 1 }
        assertArrayEquals(sentinel, bytes(output))
        rule.runOnIdle { picker.deliver(picker.exportCodes.single(), output) }
        val journal = PendingExportJournal(context.filesDir)
        rule.waitUntil(30_000) {
            bytes(output).startsWithGif() && journal.read(ExportWorkspace.GIF) == null
        }
        val gif = bytes(output)
        assertEquals(listOf(10, 25, 15, 20), readGifDelays(gif))
        val movie = requireNotNull(Movie.decodeByteArray(gif, 0, gif.size))
        fun whitePixels(atMs: Int): Int {
            movie.setTime(atMs)
            val bitmap = Bitmap.createBitmap(movie.width(), movie.height(), Bitmap.Config.ARGB_8888)
            try {
                movie.draw(Canvas(bitmap), 0f, 0f)
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                return pixels.count { pixel ->
                    Color.red(pixel) >= 224 && Color.green(pixel) >= 224 && Color.blue(pixel) >= 224
                }
            } finally {
                bitmap.recycle()
            }
        }
        assertEquals(0, whitePixels(50))
        assertTrue(whitePixels(210) > 40)
        assertTrue(whitePixels(415) > 40)
        assertEquals(0, whitePixels(560))
        option("Preview saved GIF")
        rule.waitUntil(15_000) {
            rule.onAllNodesWithTag("saved-gif-encoded-preview").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithTag("saved-gif-encoded-preview").assertIsDisplayed()
        rule.onNodeWithText("Close preview", substring = false).performClick()
        assertEquals(edited, current)
        assertEquals(edited, GifStore.loadNamed(context, "Timed photo caption")?.content)
        originals.forEach { (uri, saved) -> assertArrayEquals(saved, bytes(uri)) }
    }

    @Suppress("DEPRECATION")
    @Test fun captionAppearanceKeyMovesAndColorsTheSameSourceFrameThroughNamedOpenAndExport() = isolated { context ->
        val suffix = java.util.UUID.randomUUID().toString()
        val green = photo("gz-caption-key-green-$suffix.png", Color.rgb(18, 100, 50))
        val blue = photo("gz-caption-key-blue-$suffix.png", Color.BLUE)
        val originalGreen = bytes(green)
        val originalBlue = bytes(blue)
        val sentinel = byteArrayOf(17, 65, 23)
        val target = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "gz-caption-key-$suffix.gif", "image/gif") {
            it.write(sentinel)
        }
        val picker = DelayedPicker()
        val initial = GifDocument(frames = listOf(green.toString(), blue.toString()), size = GifSize.SMALL)
        val legacy = GifStore.encode(initial)
        mount(context.filesDir, initial, picker)
        rule.onNodeWithText("Captions", substring = false).performScrollTo().performClick()
        rule.onNodeWithTag("gif-add-timed-caption").performScrollTo().performClick()
        rule.onNodeWithTag("gif-timed-caption-text").performTextReplacement("KEY")
        rule.onNodeWithTag("gif-timed-caption-start").performTextReplacement("0.10")
        rule.onNodeWithTag("gif-timed-caption-end").performTextReplacement("0.50")
        rule.onNodeWithTag("gif-add-caption-appearance-key").performScrollTo().performClick()
        rule.onNodeWithTag("gif-appearance-key-time-0").performScrollTo().performTextReplacement("0.10")
        rule.onNode(hasText("Top") and hasAnyAncestor(hasTestTag("gif-key-0-TOP")))
            .performScrollTo().performClick()
        val goldChoice = rule.onNodeWithTag("gif-key-tone-0-GOLD")
        goldChoice.performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click() }
        goldChoice.assertIsSelected()
        rule.onNodeWithTag("gif-timed-caption-apply").assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current.timedCaptions != null }
        val edited = current
        val caption = requireNotNull(edited.timedCaptions).items.single()
        assertEquals(GifCaptionPlacement.BOTTOM, caption.placement)
        assertEquals(listOf(GifCaptionAppearanceKey(10L, GifCaptionPlacement.TOP, GifCaptionTone.GOLD)),
            caption.appearanceKeys?.items)
        val wire = GifStore.encode(edited)
        assertTrue(wire.startsWith("{\"version\":13,"))
        assertEquals(edited, GifStore.decode(wire))
        assertNull(GifStore.decode(wire.replaceFirst("\"version\":13", "\"version\":12")))
        assertNull(GifStore.decode(wire.replaceFirst("\"offset\":10", "\"offset\":39")))
        assertEquals(legacy, GifStore.encode(initial))
        val preview = rule.onNodeWithContentDescription("Animated GIF frame preview")
        fun previewGoldPixels(): Int {
            val image = preview.captureToImage().toPixelMap()
            var result = 0
            for (y in 0 until image.height / 2) for (x in 0 until image.width) {
                val pixel = image[x, y]
                if (pixel.red > .75f && pixel.green > .57f && pixel.blue < .63f &&
                    pixel.red - pixel.green > .059f) result++
            }
            return result
        }
        rule.onNodeWithText("Preview", substring = false).performScrollTo().performClick()
        assertEquals(0, previewGoldPixels())
        rule.onNodeWithTag("gif-preview-appearance-key-0").performScrollTo().performClick()
        rule.waitUntil(15_000) { previewGoldPixels() > 20 }

        val autoAdvance = rule.mainClock.autoAdvance
        try {
            rule.mainClock.autoAdvance = false
            rule.onNodeWithText("▶ Play", substring = false).performClick()
            // Pause before either the initial 100 ms part or the inspected 150 ms part can end.
            rule.mainClock.advanceTimeBy(48)
            rule.onNodeWithText("Pause", substring = false).performClick()
            rule.mainClock.advanceTimeByFrame()
        } finally {
            rule.mainClock.autoAdvance = autoAdvance
        }
        rule.onNodeWithTag("gif-edit-timed-overlay-${caption.id}").performScrollTo().performClick()
        val startGuide = hasText("Use frame start", substring = false) and isEnabled()
        rule.waitUntil(15_000) { rule.onAllNodes(startGuide).fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(startGuide).performScrollTo().performClick()
        val guidedStart = rule.onNodeWithTag("gif-timed-caption-start").fetchSemanticsNode()
            .config[SemanticsProperties.EditableText].text
        assertEquals("Play must start at the inspected part of the held photo", "0.2", guidedStart)
        rule.onNodeWithText("Cancel", substring = false).performClick()

        option("Save project")
        rule.onNode(hasSetTextAction()).performTextInput("Caption appearance keys")
        rule.onNodeWithText("Save", substring = false).performClick()
        rule.waitUntil(15_000) {
            GifStore.loadNamed(context, "Caption appearance keys")?.content == edited &&
                retained.identity?.project?.name == "Caption appearance keys"
        }
        val owner = requireNotNull(retained.identity).ownerId
        option("Open project…")
        rule.onNodeWithText("Caption appearance keys", substring = false).performClick()
        rule.waitUntil(15_000) { retained.identity?.ownerId != owner && current == edited }
        option("Export GIF…")
        rule.waitUntil(30_000) { picker.exportCodes.size == 1 }
        assertArrayEquals(sentinel, bytes(target))
        rule.runOnIdle { picker.deliver(picker.exportCodes.single(), target) }
        val journal = PendingExportJournal(context.filesDir)
        rule.waitUntil(30_000) { bytes(target).startsWithGif() && journal.read(ExportWorkspace.GIF) == null }
        val gif = bytes(target)
        assertEquals(listOf(10, 10, 15, 15, 20), readGifDelays(gif))
        val movie = requireNotNull(Movie.decodeByteArray(gif, 0, gif.size))
        fun count(time: Int, from: Float, through: Float, selected: (Int) -> Boolean): Int {
            val raster = Bitmap.createBitmap(movie.width(), movie.height(), Bitmap.Config.ARGB_8888)
            try {
                movie.setTime(time)
                movie.draw(Canvas(raster), 0f, 0f)
                val start = (raster.height * from).toInt()
                val height = (raster.height * through).toInt() - start
                val sample = IntArray(raster.width * height)
                raster.getPixels(sample, 0, raster.width, 0, start, raster.width, height)
                return sample.count(selected)
            } finally {
                raster.recycle()
            }
        }
        val white: (Int) -> Boolean = { Color.red(it) >= 224 && Color.green(it) >= 224 && Color.blue(it) >= 224 }
        val gold: (Int) -> Boolean = {
            Color.red(it) > 190 && Color.green(it) > 145 && Color.blue(it) < 160 && Color.red(it) - Color.green(it) > 15
        }
        assertEquals(0, count(60, 0f, 1f, white))
        assertTrue(count(150, .67f, 1f, white) > 20)
        assertEquals(0, count(150, 0f, .33f, gold))
        assertTrue(count(250, 0f, .33f, gold) > 20)
        assertEquals(0, count(250, .67f, 1f, white))
        assertTrue(count(440, 0f, .33f, gold) > 20)
        assertEquals(0, count(560, 0f, 1f, gold))
        assertEquals(edited, current)
        assertArrayEquals(originalGreen, bytes(green))
        assertArrayEquals(originalBlue, bytes(blue))
    }

    @Suppress("DEPRECATION")
    @Test fun timedVideoCaptionUsesBitmapPreviewAndTheSameOutputTimeBoundary() = isolated { context ->
        val source = publish(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            "gz-timed-caption-video.mp4", "video/mp4") { output ->
            InstrumentationRegistry.getInstrumentation().context.assets
                .open("gif_sample_2sec_h264.mp4").use { it.copyTo(output) }
        }
        val originalBytes = bytes(source)
        val unedited = VideoGifSource.document(context, source)
        val clip = requireNotNull(unedited.video).copy(fps = 8)
        val original = unedited.copy(video = clip, size = GifSize.SMALL)
        val baseDelays = GifVideoMath.frameDelaysMs(clip).map { ((it + 5) / 10).coerceAtLeast(1) }
        val first = baseDelays.first()
        assertTrue(first >= 8)
        val start = 3
        val end = first - 3
        fun seconds(ticks: Int) = String.format(Locale.US, "%.2f", ticks / 100.0)
        val baseline = ByteArrayOutputStream().also { VideoGifSource.write(context, original, it) }.toByteArray()
        val sentinel = byteArrayOf(19, 33, 49)
        val destination = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "gz-timed-video.gif", "image/gif") {
            it.write(sentinel)
        }
        val picker = DelayedPicker()
        mount(context.filesDir, original, picker)

        rule.onNodeWithText("Caption", substring = false).performScrollTo().performClick()
        rule.onNodeWithTag("gif-add-timed-caption").performScrollTo().performClick()
        rule.onNodeWithTag("gif-timed-caption-text").performTextReplacement("VIDEO CAPTION")
        rule.onNodeWithTag("gif-timed-caption-start").performTextReplacement(seconds(start))
        rule.onNodeWithTag("gif-timed-caption-end").performTextReplacement(seconds(end))
        rule.onNodeWithTag("gif-timed-caption-apply").assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current.timedCaptions != null }
        val edited = current
        assertEquals(edited, GifStore.decode(GifStore.encode(edited)))
        rule.onNodeWithText("Preview", substring = false).performScrollTo().performClick()
        rule.waitUntil(15_000) { rule.onAllNodesWithTag("gif-frame").fetchSemanticsNodes().isNotEmpty() }

        option("Export GIF…")
        rule.waitUntil(30_000) { picker.exportCodes.size == 1 }
        assertArrayEquals(sentinel, bytes(destination))
        rule.runOnIdle { picker.deliver(picker.exportCodes.single(), destination) }
        val journal = PendingExportJournal(context.filesDir)
        rule.waitUntil(30_000) {
            bytes(destination).startsWithGif() && journal.read(ExportWorkspace.GIF) == null
        }
        val exported = bytes(destination)
        assertEquals(baseDelays, readGifDelays(baseline))
        assertEquals(listOf(start, end - start, first - end) + baseDelays.drop(1), readGifDelays(exported))
        fun pixels(raw: ByteArray, timeMs: Int): IntArray {
            val gif = requireNotNull(Movie.decodeByteArray(raw, 0, raw.size))
            gif.setTime(timeMs)
            val bitmap = Bitmap.createBitmap(gif.width(), gif.height(), Bitmap.Config.ARGB_8888)
            try {
                gif.draw(Canvas(bitmap), 0f, 0f)
                return IntArray(bitmap.width * bitmap.height).also {
                    bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                }
            } finally {
                bitmap.recycle()
            }
        }
        assertArrayEquals(pixels(baseline, 10), pixels(exported, 10))
        assertFalse(pixels(baseline, (start + 1) * 10).contentEquals(pixels(exported, (start + 1) * 10)))
        assertArrayEquals(pixels(baseline, (end + 1) * 10), pixels(exported, (end + 1) * 10))
        assertEquals(edited, current)
        assertArrayEquals(originalBytes, bytes(source))
    }

    @Test fun unchangedImportedGifCopiesExactlyAndTimedCaptionForcesEncodedWork() = isolated { context ->
        val originalBytes = ByteArrayOutputStream().also { output ->
            GifEncoder.write(output, GifDocument(frames = listOf("content://fixture/red", "content://fixture/blue"),
                size = GifSize.SMALL)) { index ->
                Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply {
                    eraseColor(if (index == 0) Color.RED else Color.BLUE)
                }
            }
        }.toByteArray()
        val source = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "gz-original-caption-target.gif", "image/gif") {
            it.write(originalBytes)
        }
        val original = VideoGifSource.document(context, source)
        val copied = ByteArrayOutputStream().also { VideoGifSource.write(context, original, it) }.toByteArray()
        assertArrayEquals(originalBytes, copied)
        val edit = original.copy(timedCaptions = GifTimedCaptions(listOf(
            GifTimedCaption(java.util.UUID.randomUUID().toString(), "Existing animation", 10, 50)
        )))
        val rendered = ByteArrayOutputStream().also { VideoGifSource.write(context, edit, it) }.toByteArray()
        assertFalse(originalBytes.contentEquals(rendered))
        assertEquals(listOf(10, 25, 15, 20), readGifDelays(rendered))
        assertArrayEquals(originalBytes, bytes(source))
    }

    @Test fun realVideoPingPongUsesExactReturnFramesInTheSavedGif() = isolated { context ->
        val source = publish(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            "gz-ping-pong-video.mp4", "video/mp4") { output ->
            InstrumentationRegistry.getInstrumentation().context.assets
                .open("gif_sample_2sec_h264.mp4").use { it.copyTo(output) }
        }
        val originalBytes = bytes(source)
        val discovered = VideoGifSource.document(context, source)
        val originalClip = requireNotNull(discovered.video)
        val clip = originalClip.copy(endMs = minOf(originalClip.durationMs, 1_000), fps = 4)
        val original = discovered.copy(video = clip, size = GifSize.SMALL, forever = false)
        val base = GifVideoMath.frameDelaysMs(clip)
        assertEquals(4, base.size)
        assertTrue(GifStore.encode(original).startsWith("{\"version\":5,"))
        val sentinel = byteArrayOf(5, 15, 51)
        val output = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "gz-ping-pong-video.gif", "image/gif") {
            it.write(sentinel)
        }
        val picker = DelayedPicker()
        mount(context.filesDir, original, picker)

        rule.onNodeWithText("Playback", substring = false).performScrollTo().performClick()
        rule.onNodeWithText("Ping-pong", substring = false).performScrollTo()
            .assertIsDisplayed().assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current.video?.pingPong == true }
        val edited = current
        val wire = GifStore.encode(edited)
        assertTrue(wire.startsWith("{\"version\":8,"))
        assertNull(GifStore.decode(wire.replaceFirst("\"version\":8", "\"version\":7")))
        assertEquals(edited, GifStore.decode(wire))
        assertEquals(6, GifVideoMath.frameCount(requireNotNull(edited.video)))

        option("Export GIF…")
        rule.waitUntil(30_000) { picker.exportCodes.size == 1 }
        assertArrayEquals(sentinel, bytes(output))
        rule.runOnIdle { picker.deliver(picker.exportCodes.single(), output) }
        val journal = PendingExportJournal(context.filesDir)
        rule.waitUntil(30_000) {
            bytes(output).startsWithGif() && journal.read(ExportWorkspace.GIF) == null
        }
        assertEquals(base.map { it / 10 } + listOf(base[2] / 10, base[1] / 10), readGifDelays(bytes(output)))
        assertArrayEquals(originalBytes, bytes(source))
    }

    @Test fun actualOrderedPreviewAndProviderCopyKeepOneVerifiedGifStage() = isolated { context ->
        val gray = photo("gz-ordered-mid-gray.png", Color.rgb(128, 128, 128))
        val blue = photo("gz-ordered-blue.png", Color.BLUE)
        val originalGray = bytes(gray)
        val originalBlue = bytes(blue)
        val original = GifDocument(frames = listOf(gray.toString(), blue.toString()), size = GifSize.SMALL)
        val sentinel = byteArrayOf(26, 52, 79)
        val destination = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "gz-ordered-stage.gif", "image/gif") {
            it.write(sentinel)
        }
        val picker = DelayedPicker()
        mount(context.filesDir, original, picker)
        rule.onNodeWithText("Output colors", substring = false).performScrollTo().performClick()
        rule.onNodeWithText("Stable colors", substring = false).performScrollTo().performClick()
        rule.onNodeWithText("Ordered", substring = false).performScrollTo().performClick()
        rule.waitUntil(15_000) { current.encodingPalette.orderedDither }
        val edited = current
        val wire = GifStore.encode(edited)
        assertTrue(wire.startsWith("{\"version\":9,"))
        assertEquals(edited, GifStore.decode(wire))
        assertNull(GifStore.decode(wire.replaceFirst("\"version\":9", "\"version\":8")))

        fun prepare(): Pair<File, ByteArray> {
            rule.onNodeWithText("Preview encoded GIF", substring = false).performScrollTo().performClick()
            rule.waitUntil(30_000) {
                rule.onAllNodesWithTag("staged-gif-encoded-preview").fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue(picker.exportCodes.isEmpty())
            assertArrayEquals(sentinel, bytes(destination))
            val request = requireNotNull(PendingExportJournal(context.filesDir).read(ExportWorkspace.GIF))
            val stage = File(File(target.cacheDir, "gz-gif-export"), request.stageKey + ".gif")
            return stage to stage.readBytes().also { assertTrue(it.startsWithGif()) }
        }

        val journal = PendingExportJournal(context.filesDir)
        val (cancelledStage, discardedBytes) = prepare()
        rule.onNodeWithText("Close preview", substring = false).performClick()
        rule.waitUntil(15_000) { !cancelledStage.exists() && journal.read(ExportWorkspace.GIF) == null }
        assertTrue(picker.exportCodes.isEmpty())
        assertEquals(edited, current)

        val (stage, stagedBytes) = prepare()
        assertArrayEquals(discardedBytes, stagedBytes)
        val decoded = requireNotNull(Movie.decodeByteArray(stagedBytes, 0, stagedBytes.size))
        val bitmap = Bitmap.createBitmap(decoded.width(), decoded.height(), Bitmap.Config.ARGB_8888)
        try {
            decoded.setTime(1)
            decoded.draw(Canvas(bitmap), 0f, 0f)
            assertEquals(Color.rgb(153, 153, 153), bitmap.getPixel(0, 0))
            assertEquals(Color.rgb(102, 102, 102), bitmap.getPixel(1, 0))
            decoded.setTime(355)
            decoded.draw(Canvas(bitmap), 0f, 0f)
            assertEquals(Color.BLUE, bitmap.getPixel(0, 0))
        } finally {
            bitmap.recycle()
        }
        assertEquals(listOf(35, 35), readGifDelays(stagedBytes))
        rule.onNodeWithText("Save this GIF", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { picker.exportCodes.size == 1 }
        assertArrayEquals(stagedBytes, stage.readBytes())
        assertArrayEquals(sentinel, bytes(destination))
        rule.runOnIdle { picker.deliver(picker.exportCodes.single(), destination) }
        rule.waitUntil(15_000) { journal.read(ExportWorkspace.GIF) == null && !stage.exists() }
        assertArrayEquals(stagedBytes, bytes(destination))
        assertArrayEquals(originalGray, bytes(gray))
        assertArrayEquals(originalBlue, bytes(blue))
        assertEquals(edited, current)
    }

    @Test fun sharedGrayscalePreservesEncodedPixelsAndTimingThroughProjectSaveAndProviderCopy() =
        verifySharedPhotoPalette(adaptive = false)

    @Test fun adaptiveSharedPhotoSequenceReopensAndSavesExactColors() =
        verifySharedPhotoPalette(adaptive = true) { blue, picker, awaitMounted, pinVerified, previewAndClose ->
            val gray = Color.rgb(128, 128, 128)
            val striped = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "gz-adaptive-framing.png", "image/png") {
                val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
                try {
                    val pixels = IntArray(32 * 32) { index ->
                        val row = index / 32
                        if (row in 3..5 || row in 12..14) Color.BLUE else gray
                    }
                    bitmap.setPixels(pixels, 0, 32, 0, 0, 32, 32)
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                } finally { bitmap.recycle() }
            }
            val sourceBytes = bytes(striped)
            val blueBytes = bytes(blue)
            fun assertFramingSources() {
                assertArrayEquals(sourceBytes, bytes(striped))
                assertArrayEquals(blueBytes, bytes(blue))
            }

            fun choose(label: String, touch: Boolean = false, scroll: Boolean = true) {
                val action = hasText(label, substring = false) and hasClickAction() and isEnabled()
                awaitMounted("$label is enabled") {
                    rule.onAllNodes(action).fetchSemanticsNodes().size == 1
                }
                val node = rule.onNode(action)
                if (scroll) node.performScrollTo()
                node.assertIsDisplayed().assertIsEnabled()
                if (touch) node.performTouchInput { click(center) } else node.performClick()
            }

            val launches = picker.photoCodes.size
            choose("Options", scroll = false)
            choose("New photo sequence", scroll = false)
            awaitMounted("Clean named work launches one photo picker") {
                picker.photoCodes.size == launches + 1
            }
            assertEquals(1, picker.exportCodes.size)
            rule.runOnUiThread { picker.deliverPhotos(picker.photoCodes.last(), listOf(striped, blue)) }
            val fresh = GifDocument(frames = listOf(striped.toString(), blue.toString()))
            awaitMounted("The exact fresh photo sequence is applied") {
                current == fresh &&
                    rule.onAllNodesWithText("Photo sequence opened · 2 frames", substring = false)
                        .fetchSemanticsNodes().size == 1
            }
            assertEquals(350, fresh.delayMs)

            choose("Timing")
            choose("Set individual holds")
            awaitMounted("Two ordered native holds are applied") { current.photoTrack?.frames?.size == 2 }
            val tracked = current
            val frames = checkNotNull(tracked.photoTrack).frames
            val ids = frames.map { it.id }
            assertEquals(fresh, tracked.copy(photoTrack = null))
            assertEquals(fresh.frames, frames.map { it.uri })
            assertEquals(listOf(350, 350), frames.map { it.holdMs })
            assertEquals(2, ids.toSet().size)
            ids.forEach { assertEquals(it, UUID.fromString(it).toString()) }
            assertTrue(frames.all { it.sourceIdentity == null })

            choose("Photos")
            choose("Verify all originals")
            val identities = listOf(sourceBytes, blueBytes).map {
                ProMaskSourceRef(NamedProjectIdentity.version(it), it.size.toLong(), ProPixelSize(32, 32))
            }
            val verified = tracked.copy(photoTrack = GifPhotoTrack(frames.zip(identities).map { (frame, identity) ->
                frame.copy(sourceIdentity = identity)
            }))
            awaitMounted("Both exact originals are verified on the mounted sequence") {
                current == verified && rule.onAllNodesWithText("Original photos verified", substring = false)
                    .fetchSemanticsNodes().size == 1
            }
            pinVerified(verified)

            choose("Canvas")
            choose(GifSize.SMALL.label)
            awaitMounted("Small canvas is applied") { current == verified.copy(size = GifSize.SMALL) }
            choose(GifAspect.LANDSCAPE.label)
            val framed = verified.copy(size = GifSize.SMALL, aspect = GifAspect.LANDSCAPE)
            awaitMounted("Landscape Fit is applied") { current == framed }
            rule.onNodeWithText(GifFit.FIT.label, substring = false).performScrollTo().assertIsSelected()
            choose("Output colors")
            choose("Shared · 256 entries")
            val fit = framed.copy(encodingPalette = GifEncodingPalette(sharedTable = true))
            awaitMounted("Adaptive Shared Fit is applied") {
                current == fit && rule.onAllNodes(
                    hasText("Shared · 256 entries", substring = false) and isSelected()
                ).fetchSemanticsNodes().size == 1
            }

            val (fitOwner, fitBytes) = previewAndClose(fit, ::assertFramingSources)
            choose("Canvas")
            choose(GifFit.FILL.label, touch = true)
            val fill = fit.copy(fit = GifFit.FILL)
            awaitMounted("The single Fill edit is applied") {
                current == fill && rule.onAllNodes(
                    hasText(GifFit.FILL.label, substring = false) and isSelected()
                ).fetchSemanticsNodes().size == 1
            }
            choose("Output colors")
            val (fillOwner, fillBytes) = previewAndClose(fill, ::assertFramingSources)
            assertEquals(fitOwner, fillOwner)
            assertEquals(fill, current)

            fun assertFraming(data: ByteArray, expected: List<Int>) {
                assertEquals(listOf(35, 35), readGifDelays(data))
                val movie = requireNotNull(Movie.decodeByteArray(data, 0, data.size))
                assertEquals(700, movie.duration())
                assertEquals(320, movie.width())
                assertEquals(180, movie.height())
                val bitmap = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
                try {
                    val canvas = Canvas(bitmap)
                    movie.setTime(50)
                    movie.draw(canvas, 0f, 0f)
                    val points = listOf(160 to 25, 160 to 60, 160 to 90, 40 to 90)
                    assertEquals(expected, points.map { (x, y) -> bitmap.getPixel(x, y) })
                    bitmap.eraseColor(Color.TRANSPARENT)
                    movie.setTime(400)
                    movie.draw(canvas, 0f, 0f)
                    val second = IntArray(176 * 180)
                    bitmap.getPixels(second, 0, 176, 72, 0, 176, 180)
                    assertTrue("The second source must remain blue across the common image area",
                        second.all { it == Color.BLUE })
                } finally { bitmap.recycle() }
            }
            assertFraming(fitBytes, listOf(Color.BLUE, gray, gray, Color.BLACK))
            assertFraming(fillBytes, listOf(gray, Color.BLUE, gray, gray))
            assertFramingSources()
            assertEquals(launches + 1, picker.photoCodes.size)
            assertEquals(1, picker.exportCodes.size)
        }

    @Test fun adaptiveSharedDiffusionPhotoSequenceStagesAndReopens() =
        verifySharedPhotoPalette(adaptive = true, diffusion = true)

    private fun verifySharedPhotoPalette(
        adaptive: Boolean,
        diffusion: Boolean = false,
        continuation: ((
            blue: Uri, picker: DelayedPicker, awaitMounted: (String, () -> Boolean) -> Unit,
            pinVerified: (GifDocument) -> Unit,
            previewAndClose: (GifDocument, () -> Unit) -> Pair<String, ByteArray>
        ) -> Unit)? = null
    ) {
        val owned = continuation != null
        val lifecycleJob = if (owned) Job() else null
        var view: ComposeView? = null
        var recomposer: Recomposer? = null
        val allowContent = mutableStateOf(true)
        var finished = false
        val ownedTeardown: ((Context) -> Boolean)? = if (!owned) null else { storage ->
            val ownerJob = checkNotNull(lifecycleJob)
            check(Looper.myLooper() != Looper.getMainLooper())
            rule.runOnUiThread {
                allowContent.value = false
                try {
                    view?.let { ownedView ->
                        (ownedView.parent as? ViewGroup)?.removeView(ownedView)
                        ownedView.disposeComposition()
                        check(!ownedView.isAttachedToWindow)
                    }
                } finally {
                    try { recomposer?.cancel() } finally { ownerJob.cancel() }
                }
            }
            runBlocking {
                withTimeout(15_000) {
                    val ownedRecomposer = recomposer
                    if (ownedRecomposer != null) {
                        ownedRecomposer.currentState.first { it == Recomposer.State.ShutDown }
                    }
                    ownerJob.join()
                }
            }
            val previewActive = rule.runOnUiThread {
                applicationGifPreviewPreparation.isRunning(storage.filesDir)
            }
            finished && !previewActive
        }
        isolated(ownedTeardown = ownedTeardown) { context ->
            val gray = photo("gz-shared-gray.png", Color.rgb(128, 128, 128))
            val blue = photo("gz-shared-gray-blue.png", Color.BLUE)
            val grayBytes = bytes(gray)
            val blueBytes = bytes(blue)
            val original = GifDocument(frames = listOf(gray.toString(), blue.toString()), size = GifSize.SMALL)
            val sentinel = byteArrayOf(26, 52, 79)
            val destination = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "gz-shared-gray.gif", "image/gif") {
                it.write(sentinel)
            }
            val journal = PendingExportJournal(context.filesDir)
            val picker = DelayedPicker()
            val ownedMount: ((@Composable () -> Unit) -> Unit)? = if (!owned) null else { content ->
                val frameReady = CountDownLatch(1)
                val mainFrame = AtomicBoolean(false)
                val ownerJob = checkNotNull(lifecycleJob)
                rule.activityRule.scenario.onActivity { activity ->
                    check(view == null && allowContent.value)
                    val ownedView = ComposeView(activity)
                    view = ownedView
                    val ownedRecomposer = ownedView.createLifecycleAwareWindowRecomposer(
                        coroutineContext = ownerJob, lifecycle = activity.lifecycle
                    )
                    recomposer = ownedRecomposer
                    ownedView.setParentCompositionContext(ownedRecomposer)
                    val storage = object : ContextWrapper(activity) {
                        override fun getFilesDir() = context.filesDir
                        override fun getCacheDir() = context.cacheDir
                    }
                    ownedView.setContent {
                        if (allowContent.value) {
                            LaunchedEffect(ownedView) {
                                val effect = currentCoroutineContext()[Job]
                                val ownedEffect = ownerJob.children.any { parent ->
                                    parent.children.any { it === effect }
                                }
                                withFrameNanos {
                                    mainFrame.set(ownedEffect && ownedView.isAttachedToWindow &&
                                        Looper.myLooper() == Looper.getMainLooper())
                                    frameReady.countDown()
                                }
                            }
                            CompositionLocalProvider(LocalContext provides storage) { content() }
                        }
                    }
                    activity.setContentView(ownedView)
                }
                assertTrue("The owned GIF mount did not deliver a frame.", frameReady.await(15, TimeUnit.SECONDS))
                assertTrue("The GIF frame must belong to the owned main-thread composition.", mainFrame.get())
            }
            mount(context.filesDir, original, picker, ownedMount = ownedMount)
            val mountedToken = if (owned) rule.runOnUiThread { checkNotNull(view?.windowToken) } else null

            fun waitMounted(label: String, timeout: Long = 15_000L, condition: () -> Boolean) {
                val deadline = SystemClock.elapsedRealtime() + timeout
                rule.waitUntil(label, timeout) {
                    if (condition()) true
                    else {
                        check(Looper.myLooper() != Looper.getMainLooper())
                        rule.runOnUiThread {
                            check(allowContent.value && view?.isAttachedToWindow == true && view?.windowToken == mountedToken)
                            Snapshot.sendApplyNotifications()
                        }
                        val remaining = deadline - SystemClock.elapsedRealtime()
                        check(remaining > 0L) { "Timed out waiting for $label." }
                        runBlocking { withTimeout(remaining) { checkNotNull(recomposer).awaitIdle() } }
                        condition()
                    }
                }
                rule.runOnUiThread {
                    check(allowContent.value && view?.isAttachedToWindow == true && view?.windowToken == mountedToken)
                }
            }

            fun waitEnabled(label: String) {
                val action = hasText(label, substring = false) and hasClickAction() and isEnabled()
                waitMounted("$label is enabled on the owned GIF mount") {
                    rule.onAllNodes(action).fetchSemanticsNodes().size == 1
                }
            }

            fun chooseColor(label: String) {
                if (owned) waitEnabled(label)
                rule.onNodeWithText(label, substring = false).performScrollTo().assertIsEnabled().performClick()
            }

            fun paletteOption(label: String) {
                if (!owned) option(label)
                else {
                    waitEnabled("Options")
                    rule.onNodeWithText("Options", substring = false).performClick()
                    waitEnabled(label)
                    rule.onNodeWithText(label, substring = false).performClick()
                }
            }

            val journalFile = File(context.filesDir, "pending-exports/GIF.json")
            val stageFolder = File(context.cacheDir, "gz-gif-export")
            val requestIds = mutableSetOf<String>()
            val stageKeys = mutableSetOf<String>()
            data class Preview(val id: String, val key: String, val owner: String, val file: File, val bytes: ByteArray)
            var baselinePreview: Preview? = null
            fun publicationPaths(base: File, includeBase: Boolean) =
                listOf("", ".save-pending", ".save-previous").flatMap { publication ->
                    listOf("", ".bak", ".new").mapNotNull { atomic ->
                        val suffix = publication + atomic
                        if (includeBase || suffix.isNotEmpty()) File(base.path + suffix).toPath() else null
                    }
                }
            fun assertRawPaths(base: File, includeBase: Boolean) {
                for (path in publicationPaths(base, includeBase)) {
                    assertTrue("Unexpected fixture path $path", Files.notExists(path, LinkOption.NOFOLLOW_LINKS))
                }
            }
            fun rawSettled(base: File): ByteArray {
                assertRawPaths(base, includeBase = false)
                assertTrue("Missing fixture file $base", Files.isRegularFile(base.toPath(), LinkOption.NOFOLLOW_LINKS))
                val bytes = base.readBytes()
                assertRawPaths(base, includeBase = false)
                return bytes
            }
            fun assertAppPreviewIdle() {
                assertFalse("Application preview preparation still owns the fixture.",
                    rule.runOnUiThread { applicationGifPreviewPreparation.isRunning(context.filesDir) })
            }
            fun assertPreviewRemoved(preview: Preview) {
                assertAppPreviewIdle()
                assertTrue(Files.notExists(preview.file.toPath(), LinkOption.NOFOLLOW_LINKS))
                assertTrue(Files.notExists(File(stageFolder, "${preview.id}.part").toPath(), LinkOption.NOFOLLOW_LINKS))
                assertRawPaths(journalFile, includeBase = true)
            }

            val previewTag = "staged-gif-encoded-preview"
            val cancelledNotice = "GIF export cancelled"
            fun capturePreview(expected: GifDocument, saved: NamedProjectRef?, launchCount: Int): Preview {
                assertAppPreviewIdle()
                assertRawPaths(journalFile, includeBase = true)
                rule.onNodeWithTag(previewTag).assertDoesNotExist()
                waitMounted("The requested GIF recipe is applied") { current == expected }
                chooseColor("Preview encoded GIF")
                waitMounted("The current encoded preview is mounted", 30_000) {
                    rule.onAllNodesWithTag(previewTag).fetchSemanticsNodes().size == 1
                }
                assertEquals(launchCount, picker.exportCodes.size)
                val raw = JSONObject(rawSettled(journalFile).toString(Charsets.UTF_8))
                assertEquals("GIF", raw.getString("workspace"))
                assertEquals("PICKING", raw.getString("phase"))
                assertTrue(raw.getBoolean("reviewGifBeforeSaving"))
                assertEquals("", raw.optString("destination"))
                val recipe = requireNotNull(PendingGifRecipe.decode(raw.getString("recipe")))
                assertEquals(expected, recipe.document)
                assertEquals(saved, recipe.savedProject)
                val id = raw.getString("id")
                val key = raw.optString("stageId", id)
                val owner = raw.getString("nativeOwnerId")
                for (uuid in listOf(id, key, owner)) assertEquals(uuid, UUID.fromString(uuid).toString())
                assertTrue("Preview request was reused", requestIds.add(id))
                assertTrue("Preview stage was reused", stageKeys.add(key))
                val stage = File(stageFolder, "$key.gif")
                assertAppPreviewIdle()
                return Preview(id, key, owner, stage, rawSettled(stage))
            }

            fun closePreview(preview: Preview, touch: Boolean = false) {
                rule.onNodeWithText(cancelledNotice, substring = false).assertDoesNotExist()
                waitEnabled("Close preview")
                val close = rule.onNodeWithText("Close preview", substring = false).assertIsDisplayed().assertIsEnabled()
                if (touch) close.performTouchInput { click(center) } else close.performClick()
                waitMounted("The current preview emitted its cancellation") {
                    rule.onAllNodesWithTag(previewTag).fetchSemanticsNodes().isEmpty() &&
                        rule.onAllNodesWithText(cancelledNotice, substring = false).fetchSemanticsNodes().size == 1
                }
                assertPreviewRemoved(preview)
            }

            fun stagePreview(expected: GifDocument): Pair<File, ByteArray> {
                if (owned) {
                    val saved = retained.identity?.project
                    val preview = capturePreview(expected, saved, launchCount = 0)
                    baselinePreview = preview
                    assertTrue(picker.exportCodes.isEmpty())
                    assertArrayEquals(sentinel, bytes(destination))
                    val request = requireNotNull(journal.read(ExportWorkspace.GIF))
                    assertEquals(preview.id, request.id)
                    assertEquals(preview.key, request.stageKey)
                    assertEquals(expected, PendingGifRecipe.decode(request.recipe)?.document)
                    return preview.file to preview.bytes
                }
                chooseColor("Preview encoded GIF")
                rule.waitUntil(30_000) {
                    rule.onAllNodesWithTag("staged-gif-encoded-preview").fetchSemanticsNodes().isNotEmpty()
                }
                assertTrue(picker.exportCodes.isEmpty())
                assertArrayEquals(sentinel, bytes(destination))
                val request = requireNotNull(journal.read(ExportWorkspace.GIF))
                assertEquals(expected, PendingGifRecipe.decode(request.recipe)?.document)
                val stage = File(target.cacheDir, "gz-gif-export/${request.stageKey}.gif")
                return stage to stage.readBytes()
            }

            fun assertPaletteAnimation(data: ByteArray) {
                assertEquals(listOf(35, 35), readGifDelays(data))
                val movie = requireNotNull(Movie.decodeByteArray(data, 0, data.size))
                assertEquals(700, movie.duration())
                assertEquals(320, movie.width())
                assertEquals(320, movie.height())
                val frame = Bitmap.createBitmap(movie.width(), movie.height(), Bitmap.Config.ARGB_8888)
                try {
                    val canvas = Canvas(frame)
                    val pixels = IntArray(frame.width * frame.height)
                    val secondColor = if (adaptive) Color.BLUE else Color.rgb(19, 19, 19)
                    for ((time, expectedColor) in listOf(50 to Color.rgb(128, 128, 128), 400 to secondColor)) {
                        frame.eraseColor(Color.TRANSPARENT)
                        movie.setTime(time)
                        movie.draw(canvas, 0f, 0f)
                        frame.getPixels(pixels, 0, frame.width, 0, 0, frame.width, frame.height)
                        assertTrue("Every pixel should match the reference color at ${time}ms",
                            pixels.all { it == expectedColor })
                    }
                } finally { frame.recycle() }
            }

            chooseColor("Output colors")
            if (!adaptive) chooseColor("Grayscale")
            val local = if (adaptive) original
                else original.copy(encodingPalette = GifEncodingPalette(GifPaletteStyle.GRAYSCALE))
            rule.runOnIdle { assertEquals(local, current) }
            val localLabel = if (adaptive) "Per frame · 256 entries" else "Per frame"
            if (owned) waitMounted("Output colors and the local table are selected") {
                current == local && rule.onAllNodes(hasText("Output colors", substring = false) and isSelected())
                    .fetchSemanticsNodes().size == 1 &&
                    rule.onAllNodes(hasText(localLabel, substring = false) and isSelected())
                        .fetchSemanticsNodes().size == 1
            }
            rule.onNodeWithText(localLabel, substring = false).performScrollTo().assertIsSelected()
            if (diffusion) rule.onNodeWithText("Diffusion", substring = false).assertDoesNotExist()
            val (localStage, localBytes) = stagePreview(local)
            assertPaletteAnimation(localBytes)
            if (owned) closePreview(checkNotNull(baselinePreview))
            else rule.onNodeWithText("Close preview", substring = false).performClick()
            rule.waitUntil(15_000) { !localStage.exists() && journal.read(ExportWorkspace.GIF) == null }

            chooseColor("Shared · 256 entries")
            val shared = local.copy(encodingPalette = local.encodingPalette.copy(sharedTable = true,
                diffusionDither = diffusion))
            if (diffusion) {
                rule.onNodeWithText("Off", substring = false).performScrollTo().assertIsSelected()
                chooseColor("Diffusion")
                rule.runOnIdle { assertEquals(shared, current) }
                chooseColor(localLabel)
                rule.runOnIdle { assertEquals(local, current) }
                rule.onNodeWithText("Diffusion", substring = false).assertDoesNotExist()
                rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
                rule.waitUntil(15_000) { current == shared }
            } else {
                if (owned) waitMounted("The shared palette is selected and applied") {
                    current == shared && rule.onAllNodes(
                        hasText("Shared · 256 entries", substring = false) and isSelected()
                    ).fetchSemanticsNodes().size == 1
                }
                rule.runOnIdle { assertEquals(shared, current) }
            }
            val wire = GifStore.encode(shared)
            val sharedVersion = if (diffusion) 28 else if (adaptive) 27 else 22
            val localVersion = if (adaptive) 5 else 9
            assertTrue(wire.startsWith("{\"version\":$sharedVersion,"))
            assertEquals(shared, GifStore.decode(wire))
            assertNull(GifStore.decode(GifStore.encode(local)
                .replaceFirst("\"version\":$localVersion", "\"version\":$sharedVersion")))
            assertNull(GifStore.decode(wire
                .replaceFirst("\"version\":$sharedVersion", "\"version\":${sharedVersion - 1}")))
            val sizedBar = GifTimedCaptions(listOf(GifTimedCaption(
                "00000000-0000-0000-0000-000000000022", "", 0, 20,
                kind = GifTimedOverlayKind.COLOR_BAR, colorBarSize = GifColorBarSize(80, 12)
            )))
            val withBar = shared.copy(timedCaptions = sizedBar)
            assertEquals(withBar, GifStore.decode(GifStore.encode(withBar)))

            val name = when {
                diffusion -> "Shared dithered photos"
                adaptive -> "Adaptive shared photos"
                else -> "Shared grayscale"
            }
            paletteOption("Save project")
            if (owned) waitMounted("The GIF naming field is ready") {
                rule.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog())).fetchSemanticsNodes().size == 1
            }
            rule.onNode(hasSetTextAction()).performTextInput(name)
            if (owned) waitEnabled("Save")
            rule.onNodeWithText("Save", substring = false).assertIsEnabled().performClick()
            val key = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8))
            val payload = File(context.filesDir, "gz_gif_projects/$key.gzgif")
            val identity = File(context.filesDir, "named-project-identities/gif/$key.id")
            val baselineRef: NamedProjectRef?
            val payloadBytes: ByteArray?
            val identityBytes: ByteArray?
            if (owned) {
                waitMounted("The mounted GIF acknowledges the exact named save") {
                    retained.identity?.project?.name == name &&
                        retained.identity?.savedDocument == shared && current == shared
                }
                baselineRef = requireNotNull(retained.identity?.project)
                payloadBytes = rawSettled(payload)
                identityBytes = rawSettled(identity)
                assertEquals(baselineRef.version, NamedProjectIdentity.version(payloadBytes))
                assertArrayEquals(baselineRef.id.toByteArray(Charsets.UTF_8), identityBytes)
                val stored = requireNotNull(GifStore.loadNamed(context, name))
                assertEquals(baselineRef, stored.project)
                assertEquals(shared, stored.content)
            } else {
                baselineRef = null
                payloadBytes = null
                identityBytes = null
                rule.waitUntil(15_000) {
                    GifStore.loadNamed(context, name)?.content == shared && retained.identity?.project?.name == name
                }
            }

            if (adaptive) {
                val owner = requireNotNull(retained.identity).ownerId
                paletteOption("Open project…")
                if (owned) waitEnabled(name)
                rule.onNodeWithText(name, substring = false).assertIsDisplayed().assertIsEnabled().performClick()
                val reopened = {
                    retained.identity?.ownerId != owner && retained.identity?.project?.name == name && current == shared
                }
                if (owned) waitMounted("The named GIF has a fresh mounted owner and exact shared recipe") {
                    reopened() && rule.onAllNodes(
                        hasText("Output colors", substring = false) and isSelected()
                    ).fetchSemanticsNodes().size == 1
                }
                else rule.waitUntil(15_000, condition = reopened)
                rule.onNode(hasText("Output colors", substring = false) and hasClickAction()).assertIsSelected()
                if (diffusion) rule.onNodeWithText("Diffusion", substring = false).performScrollTo().assertIsSelected()
            }
            val (sharedStage, sharedBytes) = stagePreview(shared)
            assertEquals(0xf0, localBytes[10].toInt() and 255)
            assertEquals(0xf7, sharedBytes[10].toInt() and 255)
            assertEquals(774, localBytes.size - sharedBytes.size)
            if (adaptive) {
                val table = (0 until 256).map { index ->
                    val offset = 13 + index * 3
                    Color.rgb(sharedBytes[offset].toInt() and 255, sharedBytes[offset + 1].toInt() and 255,
                        sharedBytes[offset + 2].toInt() and 255)
                }
                assertEquals(Color.BLACK, table.first())
                assertEquals(setOf(Color.rgb(128, 128, 128), Color.BLUE), table.drop(1).filter { it != Color.BLACK }.toSet())
            }
            assertPaletteAnimation(sharedBytes)
            if (owned) waitEnabled("Save this GIF")
            rule.onNodeWithText("Save this GIF", substring = false).assertIsEnabled().performClick()
            rule.waitUntil(15_000) { picker.exportCodes.size == 1 }
            assertArrayEquals(sharedBytes, sharedStage.readBytes())
            assertArrayEquals(sentinel, bytes(destination))
            rule.runOnIdle { picker.deliver(picker.exportCodes.single(), destination) }
            if (owned) {
                waitMounted("The baseline GIF delivery is acknowledged") {
                    rule.onAllNodesWithText("GIF exported · 2 frames · no watermark", substring = false)
                        .fetchSemanticsNodes().size == 1
                }
                assertPreviewRemoved(checkNotNull(baselinePreview))
            }
            rule.waitUntil(15_000) { journal.read(ExportWorkspace.GIF) == null && !sharedStage.exists() }
            assertArrayEquals(sharedBytes, bytes(destination))
            assertArrayEquals(grayBytes, bytes(gray))
            assertArrayEquals(blueBytes, bytes(blue))
            assertEquals(shared, current)

            if (continuation != null) {
                val savedRef = requireNotNull(baselineRef)
                val oldOwner = requireNotNull(retained.identity).ownerId
                assertEquals(savedRef, retained.identity?.project)
                assertEquals(oldOwner, checkNotNull(baselinePreview).owner)
                val rootFile = File(context.filesDir, "gz_gif_last_root")
                val rootSidecars = publicationPaths(rootFile, includeBase = false)
                data class NativeCheckpoint(val owner: String, val revision: Long, val bytes: ByteArray)

                fun rawNativeCheckpoint(expected: GifDocument, tool: String): NativeCheckpoint? {
                    if (!Files.isRegularFile(rootFile.toPath(), LinkOption.NOFOLLOW_LINKS) ||
                        rootSidecars.any { !Files.notExists(it, LinkOption.NOFOLLOW_LINKS) }) return null
                    val bytes = try { Files.readAllBytes(rootFile.toPath()) }
                    catch (_: java.nio.file.NoSuchFileException) { return null }
                    if (rootSidecars.any { !Files.notExists(it, LinkOption.NOFOLLOW_LINKS) }) return null
                    val raw = JSONObject(bytes.toString(Charsets.UTF_8))
                    if (raw.optString("route") != "PHOTOS" || raw.optString("tool") != tool) return null
                    val recipes = raw.getJSONArray("recipes")
                    val recipe = requireNotNull(GifStore.decodeRecovery(recipes.getString(raw.getInt("active"))))
                    if (recipe != expected) return null
                    val active = raw.getJSONArray("identity").getJSONObject(raw.getInt("owner"))
                    val owner = active.getString("id")
                    val revision = raw.getLong("revision")
                    assertEquals(owner, UUID.fromString(owner).toString())
                    assertNotEquals(oldOwner, owner)
                    assertTrue("The fresh owner must have no named association", !active.has("project"))
                    assertEquals(0, raw.getInt("photo"))
                    assertTrue(revision > 0)
                    return NativeCheckpoint(owner, revision, bytes)
                }

                fun waitNativeCheckpoint(expected: GifDocument, tool: String): NativeCheckpoint {
                    var matched: NativeCheckpoint? = null
                    waitMounted("The matching native $tool checkpoint is settled") {
                        if (current != expected) false
                        else {
                            matched = rawNativeCheckpoint(expected, tool)
                            matched != null
                        }
                    }
                    val checkpoint = requireNotNull(matched)
                    assertArrayEquals(checkpoint.bytes, rawSettled(rootFile))
                    assertEquals(expected, current)
                    return checkpoint
                }

                fun assertBaseline(assertNewSources: () -> Unit = {}) {
                    assertArrayEquals(requireNotNull(payloadBytes), rawSettled(payload))
                    assertArrayEquals(requireNotNull(identityBytes), rawSettled(identity))
                    assertArrayEquals(grayBytes, bytes(gray))
                    assertArrayEquals(blueBytes, bytes(blue))
                    assertArrayEquals(sharedBytes, bytes(destination))
                    assertNewSources()
                    val saved = requireNotNull(GifStore.loadNamed(context, name))
                    assertEquals(savedRef, saved.project)
                    assertEquals(shared, saved.content)
                }

                assertBaseline()
                var verified: NativeCheckpoint? = null
                continuation(blue, picker, { label, condition -> waitMounted(label, condition = condition) },
                    { expected -> verified = waitNativeCheckpoint(expected, "FRAMES") }
                ) { expected, assertNewSources ->
                    val initial = requireNotNull(verified)
                    val checkpoint = waitNativeCheckpoint(expected, "OUTPUT")
                    assertEquals(initial.owner, checkpoint.owner)
                    val edits = if (expected.fit == GifFit.FILL) 4L else 3L
                    assertEquals(initial.revision + edits, checkpoint.revision)
                    val preview = capturePreview(expected, saved = null, launchCount = 1)
                    assertEquals(checkpoint.owner, preview.owner)
                    assertArrayEquals(checkpoint.bytes, rawSettled(rootFile))
                    closePreview(preview, touch = true)
                    assertEquals(expected, current)
                    assertEquals(1, picker.exportCodes.size)
                    assertArrayEquals(checkpoint.bytes, rawSettled(rootFile))
                    assertBaseline(assertNewSources)
                    preview.owner to preview.bytes
                }
                assertBaseline()
                finished = true
            } else {
                assertEquals(shared, GifStore.loadNamed(context, name)?.content)
            }
        }
    }

    private fun ByteArray.startsWithGif(): Boolean =
        size >= 13 && copyOfRange(0, 6).toString(Charsets.US_ASCII) == "GIF89a"

    private fun readGifDelays(bytes: ByteArray): List<Int> {
        assertTrue(bytes.startsWithGif())
        var offset = 13
        fun byte() = bytes[offset++].toInt() and 255
        fun skipBlocks() {
            while (true) {
                val count = byte()
                if (count == 0) return
                offset += count
            }
        }
        fun paletteSize(packed: Int) = if (packed and 0x80 == 0) 0 else 3 * (2 shl (packed and 7))
        offset += paletteSize(bytes[10].toInt() and 255)
        var delay: Int? = null
        val delays = mutableListOf<Int>()
        while (true) when (byte()) {
            0x21 -> if (byte() == 0xF9) {
                assertEquals(4, byte())
                byte()
                val low = byte()
                delay = low or (byte() shl 8)
                byte()
                assertEquals(0, byte())
            } else skipBlocks()
            0x2C -> {
                offset += 8
                val palette = paletteSize(byte())
                offset += palette
                byte()
                skipBlocks()
                delays += requireNotNull(delay)
                delay = null
            }
            0x3B -> {
                assertEquals(bytes.size, offset)
                return delays
            }
            else -> error("Unexpected GIF block")
        }
    }

    @Test fun discardingRecoveredNativeEditsDoesNotDeleteOrRestoreTheCapturedExport() = isolated { context ->
        val red = photo("gz-discard-recovery-red.png", Color.RED)
        val blue = photo("gz-discard-recovery-blue.png", Color.BLUE)
        val originalBytes = listOf(bytes(red), bytes(blue))
        val recipe = GifDocument(frames = listOf(red.toString(), blue.toString()),
            delayMs = 450, size = GifSize.SMALL, forever = false)
        val journal = PendingExportJournal(context.filesDir)
        val initial = journal.begin(ExportWorkspace.GIF, "image/gif", "retained.gif",
            PendingGifRecipe(recipe, null).encode(), nativeOwnerId = "recovered-native-owner")
        val pending = requireNotNull(journal.failed(initial))
        val stage = File(context.cacheDir, "gz-gif-export/" + pending.id + ".gif")
        stage.parentFile?.mkdirs()
        stage.outputStream().use { output ->
            GifEncoder.write(output, recipe) { index ->
                Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply {
                    eraseColor(if (index == 0) Color.RED else Color.BLUE)
                }
            }
        }
        val stageBytes = stage.readBytes()
        val destination = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            "gz-retained-retry.gif", "image/gif") { it.write(byteArrayOf(6, 7, 8)) }
        val picker = DelayedPicker()
        try {
            mount(context.filesDir, GifDocument(), picker)
            rule.waitUntil(15_000) { current == recipe }
            rule.onNodeWithText("Resume export").assertIsDisplayed()
            back() // Dismiss the recovery dialog; retain the independent request.
            back() // Request native departure.
            rule.onNodeWithText("Discard", substring = false).performClick()
            rule.waitUntil(15_000) { departures == 1 }
            val retainedExport = requireNotNull(journal.read(ExportWorkspace.GIF))
            assertFalse(retainedExport.restoreNativeDraft)
            assertEquals("recovered-native-owner", retainedExport.nativeOwnerId)
            assertEquals(pending.recipe, retainedExport.recipe)
            assertArrayEquals(stageBytes, stage.readBytes())
            assertEquals(GifDocument(), current)

            current = GifDocument()
            retained = GifWorkspaceSession()
            rule.activityRule.scenario.recreate()
            rule.activityRule.scenario.onActivity { activity ->
                activity.setContent { Workspace(context.filesDir, GifDocument(), picker) }
            }
            rule.waitForIdle()
            rule.onNodeWithText("Resume export").assertIsDisplayed()
            assertEquals("Native Discard must survive activity recreation", GifDocument(), current)
            assertNotEquals("recovered-native-owner", retained.identity?.ownerId)
            rule.onNodeWithText("Retry export").performClick()
            rule.waitUntil(15_000) { picker.exportCodes.size == 1 }
            val retried = requireNotNull(journal.read(ExportWorkspace.GIF))
            assertFalse(retried.restoreNativeDraft)
            assertEquals(pending.recipe, retried.recipe)
            rule.runOnIdle { picker.deliver(picker.exportCodes.single(), destination) }
            rule.waitUntil(15_000) { journal.read(ExportWorkspace.GIF) == null }
            assertArrayEquals("Retry must preserve the captured output bytes", stageBytes, bytes(destination))
            assertArrayEquals(originalBytes[0], bytes(red))
            assertArrayEquals(originalBytes[1], bytes(blue))
        } finally {
            journal.read(ExportWorkspace.GIF)?.let { journal.discard(it) }
            stage.delete()
        }
    }

    @Test fun gifFirstFrameKeepsPhotoOwnerUntilReady() =
        verifyGifFirstFrameInput(priorVideo = false)

    @Test fun gifFirstFrameKeepsVideoOwnerUntilReady() =
        verifyGifFirstFrameInput(priorVideo = true)

    @Test fun failedGifFirstDecodeKeepsPhotoOwner() =
        verifyFailedGifFirstFrameInput(priorVideo = false)

    @Test fun failedGifFirstDecodeKeepsVideoOwner() =
        verifyFailedGifFirstFrameInput(priorVideo = true)

    @Test fun cancelingLateGifDecodeKeepsPhotoOwner() =
        verifyCanceledGifFirstFrameInput(priorVideo = false)

    @Test fun cancelingLateGifDecodeKeepsVideoOwner() =
        verifyCanceledGifFirstFrameInput(priorVideo = true)

    private fun verifyGifFirstFrameInput(priorVideo: Boolean) = isolated { context ->
        val input = firstFrameGifSource("g01-first-frame.gif")
        // A real, fully inspected GIF reaches the Android reader. Expected pixels,
        // source times, delays and finite loop value come from the literal fixture.
        assertEquals(input.expected, VideoGifSource.document(context, input.uri))
        val plan = VideoInputPlan(holdFirstFrame = true)
        val readers = VideoInputReaders(mapOf(input.uri.toString() to plan))
        withVideoInputReaders(readers) {
            val picker = DelayedPicker()
            val owner = videoInputOwner(context, picker, readers, priorVideo)
            pickGifFirstFrameInput(context, owner, picker, input.uri)
            rule.waitUntil(15_000) { plan.entered.count == 0L }
            assertVideoInputOwner(context, owner)
            val probe = readers.attempts(input.uri).single()
            assertEquals(GifPreviewRoute.BITMAP_RETRIEVER, probe.route)
            assertTrue(probe.acquired)
            assertEquals(1, probe.frameCalls.get())
            assertEquals(0L, probe.frames.single().timeMs)
            assertGifFirstFramePixels(probe.frames.single().bitmap)
            assertEquals(0, probe.closeCalls.get())
            assertTrue(readers.adoptions.isEmpty())
            assertArrayEquals(input.originalBytes, bytes(input.uri))
            plan.release.countDown()

            assertGifFirstFrameAdopted(context, owner, input, readers)
            val name = "GIF first frame"
            assertTrue(name.length <= 28)
            compressionHeaderOption("Save project as…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsEnabled().performClick()
            rule.waitUntil(15_000) {
                GifStore.loadNamed(context, name)?.content == input.expected &&
                    retained.identity?.project?.name == name
            }
            val saved = requireNotNull(GifStore.loadNamed(context, name))
            val oldId = requireNotNull(retained.identity).ownerId
            assertEquals(input.expected, saved.content)
            assertEquals(owner.saved, GifStore.loadNamed(context, owner.saved.project.name))
            back()
            rule.waitUntil(15_000) { departures == 1 }

            val reopenedPicker = DelayedPicker()
            current = GifDocument()
            retained = GifWorkspaceSession()
            rule.activityRule.scenario.recreate()
            rule.activityRule.scenario.onActivity { activity ->
                activity.setContent {
                    Workspace(context.filesDir, GifDocument(), reopenedPicker, readers, readers::observe)
                }
            }
            rule.waitForIdle()
            compressionHeaderOption("Open project…")
            rule.onNodeWithText(name, substring = false).performScrollTo().assertIsEnabled().performClick()
            rule.waitUntil(15_000) {
                current == input.expected && retained.identity?.project == saved.project &&
                    retained.identity?.ownerId != oldId
            }
            compressionHeaderReady("GIF preview, frame 1")
            assertEquals(name, retained.savedName)
            assertGifFirstFrameDisplayed()
            assertGifFirstFrameTiming(context, requireNotNull(current.video))
            assertEquals(input.expected, GifStore.decode(GifStore.encode(current)))
            rule.runOnIdle {
                assertEquals(listOf(GifDocument()), retained.history.undo.map { it.document })
                assertTrue(retained.history.redo.isEmpty())
            }
            assertGifFinitePlayback(input.expected)
            assertEquals(saved, GifStore.loadNamed(context, name))
            assertEquals(owner.saved, GifStore.loadNamed(context, owner.saved.project.name))
            assertEquals(setOf(name, owner.saved.project.name), GifStore.names(context).toSet())
            assertArrayEquals(input.originalBytes, bytes(input.uri))
            owner.originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
            assertEquals(1, departures)
        }
    }

    private fun verifyFailedGifFirstFrameInput(priorVideo: Boolean) = isolated { context ->
        val opening = firstFrameGifSource("g01-gif-open-fail.gif")
        val decoding = firstFrameGifSource("g01-gif-frame-fail.gif")
        val inputs = listOf(opening, decoding)
        inputs.forEach { assertEquals(it.expected, VideoGifSource.document(context, it.uri)) }
        val readers = VideoInputReaders(mapOf(
            opening.uri.toString() to VideoInputPlan(VideoInputOutcome.OPEN_FAILURE),
            decoding.uri.toString() to VideoInputPlan(VideoInputOutcome.FRAME_FAILURE)
        ))
        withVideoInputReaders(readers) {
            val picker = DelayedPicker()
            val owner = videoInputOwner(context, picker, readers, priorVideo)
            var revisionDelta = 0L
            for ((input, outcome) in listOf(
                opening to VideoInputOutcome.OPEN_FAILURE,
                decoding to VideoInputOutcome.FRAME_FAILURE
            )) {
                pickGifFirstFrameInput(context, owner, picker, input.uri, revisionDelta)
                rule.waitUntil(15_000) {
                    val attempts = readers.attempts(input.uri)
                    attempts.size == 1 && attempts.single().closedAsExpected() &&
                        rule.onAllNodesWithText(outcome.message, substring = true)
                            .fetchSemanticsNodes().isNotEmpty()
                }
                compressionHeaderReady(owner.preview)
                assertVideoInputOwner(context, owner, revisionDelta)
                assertTrue(readers.adoptions.isEmpty())
                val attempt = readers.attempts(input.uri).single()
                assertEquals("A GIF must not try a video-codec fallback",
                    GifPreviewRoute.BITMAP_RETRIEVER, attempt.route)
                assertEquals(outcome != VideoInputOutcome.OPEN_FAILURE, attempt.acquired)
                assertEquals(if (attempt.acquired) 1 else 0, attempt.frameCalls.get())
                assertTrue(attempt.frames.isEmpty())
                assertTrue(attempt.closedAsExpected())
                revisionDelta = assertVideoInputHistory(context, owner, revisionDelta)
                inputs.forEach { assertArrayEquals(it.originalBytes, bytes(it.uri)) }
            }
            assertEquals(12L, revisionDelta)
            assertVideoInputOwner(context, owner, revisionDelta)
        }
    }

    private fun verifyCanceledGifFirstFrameInput(priorVideo: Boolean) = isolated { context ->
        val input = firstFrameGifSource("g01-gif-late.gif")
        assertEquals(input.expected, VideoGifSource.document(context, input.uri))
        val plan = VideoInputPlan(holdFirstFrame = true)
        val readers = VideoInputReaders(mapOf(input.uri.toString() to plan))
        withVideoInputReaders(readers) {
            val picker = DelayedPicker()
            val owner = videoInputOwner(context, picker, readers, priorVideo)
            pickGifFirstFrameInput(context, owner, picker, input.uri)
            rule.waitUntil(15_000) { plan.entered.count == 0L }
            assertVideoInputOwner(context, owner)
            val probe = readers.attempts(input.uri).single()
            assertEquals(GifPreviewRoute.BITMAP_RETRIEVER, probe.route)
            assertTrue(probe.acquired)
            assertEquals(1, probe.frameCalls.get())
            assertGifFirstFramePixels(probe.frames.single().bitmap)
            assertEquals(0, probe.closeCalls.get())
            if (priorVideo) {
                rule.onNodeWithText("Cancel source check", substring = false)
                    .assertIsDisplayed().assertIsEnabled().performClick()
            } else back()
            assertVideoInputOwner(context, owner)
            // Return the real Movie-decoded picture after public UI cancellation.
            plan.release.countDown()
            rule.waitUntil(15_000) {
                probe.closedAsExpected() && probe.frames.single().bitmap.isRecycled
            }
            compressionHeaderReady(owner.preview)
            assertVideoInputOwner(context, owner)
            assertEquals("Late GIF completion cannot try a video codec", 1, readers.attempts(input.uri).size)
            assertTrue(readers.adoptions.isEmpty())
            assertVideoInputHistory(context, owner, 0L)

            compressionHeaderOption("Open GIF…")
            val next = picker.sourceCodes.size + 1
            rule.onNodeWithText("Discard", substring = false).assertIsEnabled().performClick()
            rule.waitUntil(15_000) { picker.sourceCodes.size == next }
            rule.runOnIdle { assertTrue(picker.deliver(picker.sourceCodes.last(), null)) }
            compressionHeaderReady(owner.preview)
            assertVideoInputOwner(context, owner, 6L)
            assertArrayEquals(input.originalBytes, bytes(input.uri))
        }
    }

    private data class GifFirstFrameInput(
        val uri: Uri, val originalBytes: ByteArray, val expected: GifDocument
    )

    private fun firstFrameGifSource(name: String): GifFirstFrameInput {
        assertTrue(name.length <= 28)
        val source = compressionHeaderGif(2).bytes
        val encoded = source.copyOf()
        // The existing literal 2x2 GIF has independent red/blue diagonals and loop 2.
        // Lengthen only the two literal GCE words so finite playback is observable.
        assertEquals(3, encoded[48].toInt() and 255)
        assertEquals(9, encoded[73].toInt() and 255)
        assertEquals(0, encoded[49].toInt())
        assertEquals(0, encoded[74].toInt())
        encoded[48] = 30
        encoded[73] = 90
        assertEquals(listOf(48, 73), encoded.indices.filter { encoded[it] != source[it] })
        assertEquals(listOf(30, 90), readGifDelays(encoded))
        assertEquals(2, encoded[41].toInt() and 255)
        assertEquals(0, encoded[42].toInt())
        val uri = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, name, "image/gif") {
            it.write(encoded)
        }
        val clip = GifVideoClip(uri.toString(), 1200, width = 2, height = 2,
            sourceTimesMs = listOf(0L, 300L), isGif = true, loopCount = 2)
        return GifFirstFrameInput(uri, encoded, GifDocument(video = clip, forever = false, repeatCount = 2))
    }

    private fun pickGifFirstFrameInput(
        context: Context, owner: VideoInputOwner, picker: DelayedPicker, source: Uri,
        revisionDelta: Long = 0L
    ) {
        compressionHeaderOption("Open GIF…")
        val next = picker.sourceCodes.size + 1
        rule.onNodeWithText("Discard", substring = false).assertIsDisplayed().assertIsEnabled().performClick()
        rule.waitUntil(15_000) { picker.sourceCodes.size == next }
        assertEquals(next, picker.sourceCodes.toSet().size)
        assertVideoInputOwner(context, owner, revisionDelta)
        rule.runOnIdle { assertTrue(picker.deliver(picker.sourceCodes.last(), source)) }
    }

    private fun assertGifFirstFramePixels(bitmap: Bitmap, second: Boolean = false) {
        assertFalse(bitmap.isRecycled)
        assertEquals(2, bitmap.width)
        assertEquals(2, bitmap.height)
        val expected = if (second) intArrayOf(Color.BLUE, Color.RED, Color.RED, Color.BLUE)
            else intArrayOf(Color.RED, Color.BLUE, Color.BLUE, Color.RED)
        val pixels = IntArray(4)
        bitmap.getPixels(pixels, 0, 2, 0, 0, 2, 2)
        assertArrayEquals(expected, pixels)
    }

    private fun assertGifFirstFrameDisplayed() {
        compressionHeaderReady("GIF preview, frame 1")
        val image = rule.onNodeWithTag("gif-frame").assertIsDisplayed().captureToImage()
        val pixels = image.toPixelMap()
        val scale = minOf(image.width / 2f, image.height / 2f)
        val left = (image.width - 2 * scale) / 2f
        val top = (image.height - 2 * scale) / 2f
        val expected = intArrayOf(Color.RED, Color.BLUE, Color.BLUE, Color.RED)
        for (y in 0..1) for (x in 0..1) {
            val actual = pixels[
                (left + (x + 0.5f) * scale).toInt().coerceIn(0, image.width - 1),
                (top + (y + 0.5f) * scale).toInt().coerceIn(0, image.height - 1)]
            val color = expected[y * 2 + x]
            val differences = listOf(
                kotlin.math.abs(Color.red(color) - actual.red * 255f),
                kotlin.math.abs(Color.green(color) - actual.green * 255f),
                kotlin.math.abs(Color.blue(color) - actual.blue * 255f))
            assertTrue("Literal first GIF frame differs at ($x, $y): $differences",
                differences.all { it <= 12f })
        }
    }

    private fun assertGifFirstFrameTiming(context: Context, clip: GifVideoClip) {
        assertTrue(clip.isGif)
        assertEquals(1200L, clip.durationMs)
        assertEquals(listOf(0L, 300L), clip.sourceTimesMs)
        assertEquals(listOf(0L, 300L), GifVideoMath.frameTimesMs(clip))
        assertEquals(listOf(300, 900), GifVideoMath.frameDelaysMs(clip))
        assertEquals(2, clip.loopCount)
        VideoGifSource.open(context, clip).use { reader ->
            for ((index, time) in listOf(0L, 300L).withIndex()) {
                val frame = reader.frame(time, 2)
                try { assertGifFirstFramePixels(frame, second = index == 1) }
                finally { frame.recycle() }
            }
        }
    }

    private fun assertGifFirstFrameAdopted(
        context: Context, owner: VideoInputOwner, input: GifFirstFrameInput, readers: VideoInputReaders
    ) {
        rule.waitUntil(15_000) {
            current == input.expected && retained.identity?.ownerId != owner.checkpoint.identity?.ownerId &&
                retained.identity?.entryDocument == input.expected
        }
        assertGifFirstFrameDisplayed()
        val adoption = readers.adoptions.single { it.uri == input.uri.toString() }
        assertEquals(listOf(GifPreviewRoute.BITMAP_RETRIEVER), adoption.routes)
        assertEquals(1, adoption.frames)
        assertEquals(listOf(0L), adoption.times)
        assertEquals("Probe bitmap must be recycled before GIF adoption", 1, adoption.recycledFrames)
        assertTrue("Every probe reader must close before GIF adoption", adoption.closedBeforeAdoption)
        val preview = readers.attempts(input.uri).drop(adoption.attempts)
        assertEquals(listOf(GifPreviewRoute.GIF_MOVIE), preview.map { it.route })
        val picture = preview.single().frames.single()
        assertEquals(0L, picture.timeMs)
        assertGifFirstFramePixels(picture.bitmap)
        assertGifFirstFrameTiming(context, requireNotNull(current.video))
        rule.runOnIdle {
            assertEquals(input.expected, current)
            assertFalse(current.forever)
            assertEquals(2, current.repeatCount)
            assertEquals(2, current.loopCount)
            assertNull(retained.savedName)
            assertNull(retained.identity?.project)
            assertEquals(listOf(owner.original), retained.history.undo.map { it.document })
            assertTrue(retained.history.redo.isEmpty())
            assertFalse(retained.history.undo.any { it.document == owner.edited })
            assertEquals(0, departures)
        }
        assertVideoInputFiles(context, owner)
        assertArrayEquals(input.originalBytes, bytes(input.uri))
    }

    private fun assertGifFinitePlayback(expected: GifDocument) {
        val before = GifPreviewDiagnostics.snapshot().lastOrNull()?.sequence ?: 0L
        rule.onNodeWithText("Play", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) {
            GifPreviewDiagnostics.snapshot().any {
                it.sequence > before && it.stage == GifDiagnosticStage.G3_CONTINUOUS_PLAY &&
                    it.kind == GifDiagnosticKind.PLAYBACK_ENDED
            }
        }
        val events = GifPreviewDiagnostics.snapshot().filter { it.sequence > before }
        val ended = events.single {
            it.stage == GifDiagnosticStage.G3_CONTINUOUS_PLAY && it.kind == GifDiagnosticKind.PLAYBACK_ENDED
        }
        val frames = events.filter {
            it.operationId == ended.operationId && it.generation == ended.generation &&
                it.stage == GifDiagnosticStage.G3_CONTINUOUS_PLAY && it.kind == GifDiagnosticKind.FRAME_SETTLED
        }
        val first = frames.first()
        assertEquals(0, first.frameIndex)
        assertEquals(2, first.frameCount)
        assertEquals(GifPreviewRoute.GIF_MOVIE, ended.route)
        assertEquals(1, ended.frameIndex)
        assertEquals(2, ended.frameCount)
        // Literal source holds 300+900ms, repeated twice after its initial play.
        // Use the existing completion event and deadline, not frame-poll scheduling.
        assertTrue("A finite loop value 2 must play for three 1200ms periods",
            ended.timestampNanos - first.timestampNanos >= TimeUnit.MILLISECONDS.toNanos(3500L))
        compressionHeaderReady("GIF preview, frame 2")
        rule.onNodeWithText("Play", substring = false).assertIsEnabled()
        rule.onNodeWithText("Pause", substring = false).assertDoesNotExist()
        assertEquals(expected, current)
        assertFalse(current.forever)
        assertEquals(2, current.repeatCount)
        assertEquals(2, current.loopCount)
    }

    @Test fun ordinaryVideoPickerKeepsPhotoOwnerUntilItsFrameIsReady() =
        verifyOrdinaryVideoInput(priorVideo = false)

    @Test fun ordinaryVideoPickerKeepsVideoOwnerUntilItsFrameIsReady() =
        verifyOrdinaryVideoInput(priorVideo = true)

    @Test fun unavailableVideoReadersKeepPhotoOwnerBeforeCodecFallback() =
        verifyUnavailableVideoInput(priorVideo = false)

    @Test fun unavailableVideoReadersKeepVideoOwnerBeforeCodecFallback() =
        verifyUnavailableVideoInput(priorVideo = true)

    @Test fun cancelingHeldVideoReadKeepsPhotoOwnerAndHistory() =
        verifyCanceledVideoInput(priorVideo = false)

    @Test fun cancelingHeldVideoReadKeepsVideoOwnerAndHistory() =
        verifyCanceledVideoInput(priorVideo = true)

    @Test fun repeatedSystemBackCancelsHeldSourceWithPhotoEditsIntact() =
        verifyCanceledVideoInput(priorVideo = false, systemBack = true)

    @Test fun repeatedSystemBackCancelsHeldSourceWithVideoEditsIntact() =
        verifyCanceledVideoInput(priorVideo = true, systemBack = true)

    private fun verifyOrdinaryVideoInput(priorVideo: Boolean) = isolated { context ->
        val source = videoInputSource("g01-real.mp4")
        val originalBytes = bytes(source)
        val plan = VideoInputPlan(holdFirstFrame = true)
        val readers = VideoInputReaders(mapOf(source.toString() to plan))
        withVideoInputReaders(readers) {
            val picker = DelayedPicker()
            val owner = videoInputOwner(context, picker, readers, priorVideo)
            val expected = VideoGifSource.document(context, source)
            pickVideoInput(context, owner, picker, source)
            rule.waitUntil(15_000) { plan.entered.count == 0L }
            assertVideoInputOwner(context, owner)
            val probe = readers.attempts(source).single()
            assertTrue(probe.acquired)
            assertEquals(1, probe.frameCalls.get())
            assertEquals(32 to 24, probe.frames.single().size)
            assertFalse(probe.frames.single().bitmap.isRecycled)
            assertEquals(0, probe.closeCalls.get())
            assertTrue(readers.adoptions.isEmpty())
            plan.release.countDown()
            assertVideoInputAdopted(context, owner, expected, readers,
                listOf(GifPreviewRoute.BITMAP_RETRIEVER))
            assertArrayEquals(originalBytes, bytes(source))
        }
    }

    private fun verifyUnavailableVideoInput(priorVideo: Boolean) = isolated { context ->
        val openFailure = videoInputSource("g01-open-fail.mp4")
        val frameFailure = videoInputSource("g01-frame-fail.mp4")
        val fallback = videoInputSource("g01-codec.mp4")
        val inputs = listOf(openFailure, frameFailure, fallback).map { it to bytes(it) }
        val readers = VideoInputReaders(mapOf(
            openFailure.toString() to VideoInputPlan(VideoInputOutcome.OPEN_FAILURE, VideoInputOutcome.OPEN_FAILURE),
            frameFailure.toString() to VideoInputPlan(VideoInputOutcome.FRAME_FAILURE, VideoInputOutcome.FRAME_FAILURE),
            fallback.toString() to VideoInputPlan(VideoInputOutcome.OPEN_FAILURE, VideoInputOutcome.REAL)
        ))
        withVideoInputReaders(readers) {
            val picker = DelayedPicker()
            val owner = videoInputOwner(context, picker, readers, priorVideo)
            var revisionDelta = 0L
            for ((source, outcome) in listOf(
                openFailure to VideoInputOutcome.OPEN_FAILURE,
                frameFailure to VideoInputOutcome.FRAME_FAILURE
            )) {
                pickVideoInput(context, owner, picker, source, revisionDelta)
                rule.waitUntil(15_000) {
                    val attempts = readers.attempts(source)
                    attempts.size == 2 && attempts.all { it.closedAsExpected() } &&
                        rule.onAllNodesWithText(outcome.message, substring = true)
                            .fetchSemanticsNodes().isNotEmpty()
                }
                compressionHeaderReady(owner.preview)
                assertVideoInputOwner(context, owner, revisionDelta)
                assertTrue(readers.adoptions.isEmpty())
                val attempts = readers.attempts(source)
                assertEquals(listOf(GifPreviewRoute.BITMAP_RETRIEVER, GifPreviewRoute.BITMAP_CODEC),
                    attempts.map { it.route })
                attempts.forEach {
                    assertEquals(outcome != VideoInputOutcome.OPEN_FAILURE, it.acquired)
                    assertEquals(if (it.acquired) 1 else 0, it.frameCalls.get())
                    assertTrue(it.frames.isEmpty())
                    assertTrue(it.closedAsExpected())
                }
                revisionDelta = assertVideoInputHistory(context, owner, revisionDelta)
                inputs.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
            }
            val expected = VideoGifSource.document(context, fallback)
            pickVideoInput(context, owner, picker, fallback, revisionDelta)
            assertVideoInputAdopted(context, owner, expected, readers,
                listOf(GifPreviewRoute.BITMAP_RETRIEVER, GifPreviewRoute.BITMAP_CODEC))
            inputs.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
        }
    }

    private fun verifyCanceledVideoInput(
        priorVideo: Boolean,
        systemBack: Boolean = false
    ) = isolated { context ->
        val source = videoInputSource("g01-late-frame.mp4")
        val originalBytes = bytes(source)
        val plan = VideoInputPlan(holdFirstFrame = true)
        val readers = VideoInputReaders(mapOf(source.toString() to plan))
        withVideoInputReaders(readers) {
            val picker = DelayedPicker()
            val owner = videoInputOwner(context, picker, readers, priorVideo)
            pickVideoInput(context, owner, picker, source)
            rule.waitUntil(15_000) { plan.entered.count == 0L }
            assertVideoInputOwner(context, owner)
            val probe = readers.attempts(source).single()
            assertTrue(probe.acquired)
            assertEquals(32 to 24, probe.frames.single().size)
            assertFalse(probe.frames.single().bitmap.isRecycled)
            assertEquals(0, probe.closeCalls.get())
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            when {
                systemBack -> instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                priorVideo -> rule.onNodeWithText("Cancel source check", substring = false)
                    .assertIsDisplayed().assertIsEnabled().performClick()
                else -> back()
            }
            rule.onNodeWithText("Canceling source check…", substring = false).assertIsDisplayed()
            rule.onNodeWithText("Source check canceled.", substring = false).assertDoesNotExist()
            rule.onNodeWithText("Cancel source check", substring = false).assertIsNotEnabled()
            if (systemBack) {
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                rule.onNodeWithText("Canceling source check…", substring = false).assertIsDisplayed()
                rule.onNodeWithText("Discard", substring = false).assertDoesNotExist()
            }
            assertEquals(0, probe.closeCalls.get())
            assertVideoInputOwner(context, owner)
            // Return a real picture after UI cancellation, like a noninterruptible native read.
            plan.release.countDown()
            rule.waitUntil(15_000) {
                probe.closedAsExpected() && probe.frames.single().bitmap.isRecycled &&
                    rule.onAllNodesWithText("Source check canceled.", substring = false)
                        .fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithText("Canceling source check…", substring = false).assertDoesNotExist()
            compressionHeaderReady(owner.preview)
            assertVideoInputOwner(context, owner)
            assertEquals("Cancellation must not try an alternate reader", 1, readers.attempts(source).size)
            assertTrue(readers.adoptions.isEmpty())
            val revisionDelta = assertVideoInputHistory(context, owner, 0L)
            if (systemBack) {
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                rule.onNodeWithText("Discard", substring = false).assertIsDisplayed().assertIsEnabled()
                rule.onNodeWithText("Cancel", substring = false).performClick()
                assertVideoInputOwner(context, owner, revisionDelta)
            }
            // The canceled request must not keep the departure gate or next picker occupied.
            compressionHeaderOption("Open video…")
            val next = picker.sourceCodes.size + 1
            rule.onNodeWithText("Discard", substring = false).assertIsEnabled().performClick()
            rule.waitUntil(15_000) { picker.sourceCodes.size == next }
            rule.runOnIdle { assertTrue(picker.deliver(picker.sourceCodes.last(), null)) }
            compressionHeaderReady(owner.preview)
            assertVideoInputOwner(context, owner, revisionDelta)
            assertArrayEquals(originalBytes, bytes(source))
        }
    }


    @Test fun cancelingVideoIndexKeepsPhotoOwnerAndOpensNextSource() =
        verifyCanceledVideoIndex(priorVideo = false)

    @Test fun cancelingVideoIndexKeepsVideoOwnerAndOpensNextSource() =
        verifyCanceledVideoIndex(priorVideo = true)

    @Test fun ordinaryVideoIndexPreservesBFramePresentationTimes() = isolated { context ->
        val source = publish(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "g01-bframes.mp4", "video/mp4") { out ->
            InstrumentationRegistry.getInstrumentation().context.assets.open("gif_phone_60fps_bframes.mp4")
                .use { it.copyTo(out) }
        }
        val originalBytes = bytes(source)
        val packets = videoPacketTimes(context, source)
        assertEquals("The committed B-frame fixture contains 120 packets", 120, packets.size)
        val checks = AtomicInteger()
        val clip = VideoGifSource.inspect(context, source) { checks.incrementAndGet(); Unit }
        assertEquals(120, clip.sourceTimesMs.size)
        assertEquals(packets.map { Math.round(it / 1000.0) }.toSet(), clip.sourceTimesMs.toSet())
        assertTrue("Presentation timestamps must be strictly increasing",
            clip.sourceTimesMs.zipWithNext().all { (first, second) -> first < second })
        assertEquals(2000L, clip.durationMs)
        assertEquals(80, GifVideoMath.frameCount(clip))
        assertEquals(2000L, GifVideoMath.frameDelaysMs(clip).sumOf(Int::toLong))
        // The entry check, one check per real packet, and the completed-index check.
        assertEquals(packets.size + 2, checks.get())
        assertArrayEquals(originalBytes, bytes(source))
    }

    private fun verifyCanceledVideoIndex(priorVideo: Boolean) = isolated { context ->
        val source = videoInputSource("g01-index-stop.mp4")
        val nextSource = videoInputSource("g01-index-next.mp4")
        val inputs = listOf(source, nextSource).map { it to bytes(it) }
        val packets = videoPacketTimes(context, source)
        assertEquals("The real H.264 fixture contains 16 packets", 16, packets.size)
        val indexedBeforeCancel = 3
        assertTrue(packets.size > indexedBeforeCancel)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val unwound = CountDownLatch(1)
        val checks = AtomicInteger()
        val acceptedChecks = AtomicInteger()
        val canceled = AtomicBoolean(false)
        val returned = AtomicBoolean(false)
        val readers = VideoInputReaders(mapOf(
            source.toString() to VideoInputPlan(), nextSource.toString() to VideoInputPlan()))
        val inputReaders = object : GifVideoReaders by readers {
            override fun inspect(context: Context, uri: Uri, checkActive: () -> Unit): GifDocument {
                if (uri != source) return readers.inspect(context, uri, checkActive)
                try {
                    return readers.inspect(context, uri) {
                        val ordinal = checks.incrementAndGet()
                        // inspect checks once at entry. The fifth check is the fourth
                        // real sample-loop head: three packets processed, one still ready.
                        // Keep this ordinal bound to the source's checker layout.
                        if (ordinal == indexedBeforeCancel + 2) {
                            entered.countDown()
                            check(release.await(30, TimeUnit.SECONDS)) { "Held video index was not released" }
                        }
                        // Forward the mounted request's actual coroutine cancellation.
                        checkActive()
                        acceptedChecks.incrementAndGet()
                        Unit
                    }.also { returned.set(true) }
                } catch (cancellation: CancellationException) {
                    canceled.set(true)
                    throw cancellation
                } finally {
                    unwound.countDown()
                }
            }
        }
        withVideoInputReaders(readers) {
            try {
                val picker = DelayedPicker()
                val owner = videoInputOwner(context, picker, readers, priorVideo, inputReaders)
                pickVideoInput(context, owner, picker, source)
                rule.waitUntil(15_000) { entered.count == 0L }
                assertEquals(indexedBeforeCancel + 2, checks.get())
                assertEquals(indexedBeforeCancel + 1, acceptedChecks.get())
                assertEquals(1L, unwound.count)
                assertFalse(returned.get())
                assertVideoInputOwner(context, owner)
                assertTrue("Indexing must precede first-frame reader acquisition", readers.attempts(source).isEmpty())
                assertTrue(readers.adoptions.isEmpty())
                rule.onNodeWithText("Cancel source check", substring = false)
                    .assertIsDisplayed().assertIsEnabled().performClick()
                release.countDown()
                rule.waitUntil(15_000) { unwound.count == 0L }
                assertTrue("The actual coroutine checker must cancel real inspection", canceled.get())
                assertFalse("The canceled index must not reach normal completion", returned.get())
                assertEquals("No later packet or EOF check may run", indexedBeforeCancel + 2, checks.get())
                assertEquals(indexedBeforeCancel + 1, acceptedChecks.get())
                assertTrue(readers.attempts(source).isEmpty())
                assertTrue(readers.adoptions.isEmpty())
                compressionHeaderReady(owner.preview)
                assertVideoInputOwner(context, owner)
                val revisionDelta = assertVideoInputHistory(context, owner, 0L)
                inputs.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }

                val expected = VideoGifSource.document(context, nextSource)
                pickVideoInput(context, owner, picker, nextSource, revisionDelta)
                assertVideoInputAdopted(context, owner, expected, readers,
                    listOf(GifPreviewRoute.BITMAP_RETRIEVER))
                assertTrue("The canceled source must never be adopted",
                    readers.adoptions.none { it.uri == source.toString() })
                assertTrue(readers.attempts(source).isEmpty())
                assertEquals(indexedBeforeCancel + 2, checks.get())
                inputs.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
                Log.i("GzGifIndexCancel", "priorVideo=" + priorVideo + " packets=" + packets.size +
                    " checks=" + checks.get() + " acceptedChecks=" + acceptedChecks.get() +
                    " canceled=" + canceled.get() + " returned=" + returned.get() + " nextOpened=true")
            } finally {
                release.countDown()
            }
        }
    }

    /** Independent native inventory; no application indexing or schedule helper. */
    private fun videoPacketTimes(context: Context, uri: Uri): List<Long> {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            val tracks = (0 until extractor.trackCount).filter {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            }
            assertEquals(1, tracks.size)
            extractor.selectTrack(tracks.single())
            val times = mutableListOf<Long>()
            while (true) {
                val time = extractor.sampleTime
                if (time < 0L) break
                times += time
                if (!extractor.advance()) break
            }
            return times
        } finally {
            extractor.release()
        }
    }

    private data class VideoInputOwner(
        val original: GifDocument,
        val edited: GifDocument,
        val root: GifDocument,
        val priorVideo: Boolean,
        val originals: List<Pair<Uri, ByteArray>>,
        val saved: NamedProject<GifDocument>,
        val checkpoint: GifWorkspaceSession,
        val boundary: GifWorkspaceSession
    ) {
        val preview get() = if (priorVideo) "GIF preview, frame 1" else "Animated GIF frame preview"
    }

    private fun videoInputOwner(
        context: Context, picker: DelayedPicker, readers: VideoInputReaders, priorVideo: Boolean,
        inputReaders: GifVideoReaders = readers
    ): VideoInputOwner {
        if (!priorVideo) {
            val owner = dirtyCompressionHeaderOwner(context, picker, inputReaders, readers::observe)
            return VideoInputOwner(owner.original, owner.edited, GifDocument(), false,
                owner.photos.zip(owner.originalBytes),
                requireNotNull(GifStore.loadNamed(context, "GIF header owner")),
                owner.checkpoint, owner.emptyCheckpoint)
        }
        val photos = listOf(photo("g01-old-red.png", Color.RED), photo("g01-old-blue.png", Color.BLUE))
        val oldVideo = videoInputSource("g01-old.mp4")
        val originals = (photos + oldVideo).map { it to bytes(it) }
        val root = GifDocument(frames = photos.map(Uri::toString))
        val original = VideoGifSource.document(context, oldVideo)
        mount(context.filesDir, root, picker, inputReaders, readers::observe)
        compressionHeaderOption("Open video…")
        rule.waitUntil(15_000) { picker.sourceCodes.size == 1 }
        rule.runOnIdle { assertTrue(picker.deliver(picker.sourceCodes.single(), oldVideo)) }
        rule.waitUntil(15_000) {
            current == original && retained.route == GifWorkspaceRoute.VIDEO &&
                retained.identity?.entryDocument == original
        }
        compressionHeaderReady("GIF preview, frame 1")
        val name = "GIF source owner"
        assertTrue(name.length <= 28)
        compressionHeaderOption("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsEnabled().performClick()
        rule.waitUntil(15_000) {
            GifStore.loadNamed(context, name)?.content == original && retained.identity?.project?.name == name
        }
        val saved = requireNotNull(GifStore.loadNamed(context, name))
        val savedIdentity = rule.runOnIdle { retained.identity }
        compressionHeaderReady("GIF preview, frame 1")
        rule.onNodeWithText("Reverse", substring = false).assertIsEnabled().performClick()
        val edited = original.copy(video = requireNotNull(original.video).copy(reverse = true))
        rule.waitUntil(15_000) { current == edited }
        rule.onNodeWithText("Reverse", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == original }
        rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == edited }
        val boundary = videoInputHistory(root, original, edited, priorVideo = true)
        val checkpoint = rule.runOnIdle { retained }
        assertEquals(savedIdentity, checkpoint.identity)
        assertEquals(original, checkpoint.identity?.baseline)
        assertEquals(name, checkpoint.savedName)
        return VideoInputOwner(original, edited, root, true, originals, saved, checkpoint, boundary)
    }

    private fun videoInputHistory(
        root: GifDocument, original: GifDocument, edited: GifDocument, priorVideo: Boolean
    ): GifWorkspaceSession {
        if (!priorVideo) return compressionHeaderHistory(original, edited)
        rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == original }
        rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) {
            current == root && retained.route == GifWorkspaceRoute.PHOTOS && retained.history.undo.isEmpty()
        }
        compressionHeaderReady("Animated GIF frame preview")
        val boundary = rule.runOnIdle { retained }
        assertEquals(listOf(original, edited, original), boundary.history.redo.map { it.document })
        rule.onNodeWithContentDescription("Undo", substring = false).assertIsNotEnabled()
        rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == original && retained.route == GifWorkspaceRoute.VIDEO }
        compressionHeaderReady("GIF preview, frame 1")
        rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == edited }
        compressionHeaderReady("GIF preview, frame 1")
        rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled()
        rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled()
        return boundary
    }

    private fun assertVideoInputOwner(context: Context, owner: VideoInputOwner, revisionDelta: Long = 0L) {
        rule.runOnIdle {
            assertEquals(owner.edited, current)
            assertCompressionHeaderCheckpoint(owner.checkpoint, retained,
                owner.checkpoint.contentRevision + revisionDelta)
            assertEquals(0, departures)
        }
        assertVideoInputFiles(context, owner)
    }

    private fun assertVideoInputFiles(context: Context, owner: VideoInputOwner) {
        assertEquals(listOf(owner.saved.project.name), GifStore.names(context))
        assertEquals(owner.saved, GifStore.loadNamed(context, owner.saved.project.name))
        owner.originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
    }

    private fun assertVideoInputHistory(context: Context, owner: VideoInputOwner, revisionDelta: Long): Long {
        rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == owner.original }
        rule.onNodeWithContentDescription("Redo", substring = false).assertIsNotEnabled()
        rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == owner.edited }
        val after = videoInputHistory(owner.root, owner.original, owner.edited, owner.priorVideo)
        val nextDelta = revisionDelta + 6L
        assertCompressionHeaderCheckpoint(owner.boundary, after, owner.boundary.contentRevision + nextDelta)
        assertVideoInputOwner(context, owner, nextDelta)
        return nextDelta
    }

    private fun pickVideoInput(
        context: Context, owner: VideoInputOwner, picker: DelayedPicker, source: Uri, revisionDelta: Long = 0L
    ) {
        compressionHeaderOption("Open video…")
        val next = picker.sourceCodes.size + 1
        rule.onNodeWithText("Discard", substring = false).assertIsDisplayed().assertIsEnabled().performClick()
        rule.waitUntil(15_000) { picker.sourceCodes.size == next }
        assertEquals(next, picker.sourceCodes.toSet().size)
        assertVideoInputOwner(context, owner, revisionDelta)
        rule.runOnIdle { assertTrue(picker.deliver(picker.sourceCodes.last(), source)) }
    }

    private fun assertVideoInputAdopted(
        context: Context, owner: VideoInputOwner, expected: GifDocument, readers: VideoInputReaders,
        probeRoutes: List<GifPreviewRoute>
    ) {
        val source = Uri.parse(requireNotNull(expected.video).uri)
        rule.waitUntil(15_000) {
            current == expected && retained.identity?.ownerId != owner.checkpoint.identity?.ownerId &&
                retained.identity?.entryDocument == expected
        }
        compressionHeaderReady("GIF preview, frame 1")
        val displayed = rule.onNodeWithTag("gif-frame").assertIsDisplayed()
        rule.onNodeWithContentDescription("GIF preview, frame 1", substring = false).assertIsDisplayed()
        val captured = displayed.captureToImage()
        assertTrue(captured.width > 0 && captured.height > 0)
        val adoption = readers.adoptions.single { it.uri == source.toString() }
        assertEquals(probeRoutes, adoption.routes)
        assertEquals("Probe must return a real frame before adoption", 1, adoption.frames)
        assertEquals("Probe bitmap must be recycled before adoption", 1, adoption.recycledFrames)
        assertTrue("Every acquired probe reader must close before adoption", adoption.closedBeforeAdoption)
        val preview = readers.attempts(source).drop(adoption.attempts)
        assertEquals("The mounted preview must use the same available reader route", probeRoutes,
            preview.map { it.route })
        val picture = preview.flatMap { it.frames }.single()
        val firstTime = GifVideoMath.frameTimesMs(requireNotNull(expected.video)).first()
        assertEquals(listOf(firstTime), adoption.times)
        assertEquals(firstTime, picture.timeMs)
        assertEquals(32 to 24, picture.size)
        assertFalse("The displayed frame must remain usable", picture.bitmap.isRecycled)
        // The image node fills the preview box; fit centers its real first picture inside it.
        val pixels = captured.toPixelMap()
        val scale = minOf(captured.width / 32f, captured.height / 24f)
        val left = (captured.width - 32 * scale) / 2f
        val top = (captured.height - 24 * scale) / 2f
        for (y in listOf(4, 12, 20)) for (x in listOf(4, 16, 28)) {
            val displayedPixel = pixels[
                (left + (x + 0.5f) * scale).toInt().coerceIn(0, captured.width - 1),
                (top + (y + 0.5f) * scale).toInt().coerceIn(0, captured.height - 1)]
            val decodedPixel = picture.bitmap.getPixel(x, y)
            val differences = listOf(
                kotlin.math.abs(Color.red(decodedPixel) - displayedPixel.red * 255f),
                kotlin.math.abs(Color.green(decodedPixel) - displayedPixel.green * 255f),
                kotlin.math.abs(Color.blue(decodedPixel) - displayedPixel.blue * 255f))
            assertTrue("First-frame pixels at ($x, $y) differ: $differences", differences.all { it <= 12f })
        }
        rule.runOnIdle {
            assertEquals(expected, current)
            assertNull(retained.savedName)
            assertNull(retained.identity?.project)
            assertEquals(listOf(owner.original), retained.history.undo.map { it.document })
            assertTrue(retained.history.redo.isEmpty())
            assertFalse(retained.history.undo.any { it.document == owner.edited })
            assertEquals(0, departures)
        }
        assertVideoInputFiles(context, owner)
    }

    private fun videoInputSource(name: String): Uri {
        assertTrue(name.length <= 28)
        return publish(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, name, "video/mp4") { output ->
            InstrumentationRegistry.getInstrumentation().context.assets.open("gif_sample_2sec_h264.mp4")
                .use { it.copyTo(output) }
        }
    }

    private enum class VideoInputOutcome(val message: String) {
        REAL(""),
        OPEN_FAILURE("Controlled video reader could not open."),
        FRAME_FAILURE("Controlled video reader could not supply a frame.")
    }

    private class VideoInputPlan(
        val retriever: VideoInputOutcome = VideoInputOutcome.REAL,
        val codec: VideoInputOutcome = VideoInputOutcome.REAL,
        val holdFirstFrame: Boolean = false
    ) {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(if (holdFirstFrame) 1 else 0)
        val held = AtomicBoolean(false)
    }

    private data class VideoInputBitmap(val bitmap: Bitmap, val size: Pair<Int, Int>, val timeMs: Long)

    private class VideoInputAttempt(val uri: String, val route: GifPreviewRoute) {
        @Volatile var acquired = false
        @Volatile var openFinished = false
        @Volatile var closeFinished = false
        val frameCalls = AtomicInteger()
        val closeCalls = AtomicInteger()
        val frames = CopyOnWriteArrayList<VideoInputBitmap>()
        fun closedAsExpected() = openFinished &&
            if (acquired) closeCalls.get() == 1 && closeFinished else closeCalls.get() == 0
    }

    private data class VideoInputAdoption(
        val uri: String,
        val attempts: Int,
        val routes: List<GifPreviewRoute>,
        val frames: Int,
        val times: List<Long>,
        val recycledFrames: Int,
        val closedBeforeAdoption: Boolean
    )

    private class VideoInputReaders(private val plans: Map<String, VideoInputPlan>) : GifVideoReaders {
        private val opened = CopyOnWriteArrayList<VideoInputAttempt>()
        val adoptions = CopyOnWriteArrayList<VideoInputAdoption>()
        fun attempts(uri: Uri) = opened.filter { it.uri == uri.toString() }
        fun observe(document: GifDocument) {
            val uri = document.video?.uri ?: return
            if (uri !in plans) return
            val attempts = opened.filter { it.uri == uri }
            val frames = attempts.flatMap { it.frames }
            adoptions += VideoInputAdoption(uri, attempts.size, attempts.map { it.route }, frames.size,
                frames.map { it.timeMs }, frames.count { it.bitmap.isRecycled }, attempts.all { it.closedAsExpected() })
        }
        override fun open(
            context: Context, request: GifVideoReaderRequest, checkActive: () -> Unit
        ): GifFrameReader {
            val plan = plans[request.clip.uri] ?: return DefaultGifVideoReaders.open(context, request, checkActive)
            val outcome = when (request.route) {
                GifPreviewRoute.BITMAP_RETRIEVER -> plan.retriever
                GifPreviewRoute.BITMAP_CODEC -> plan.codec
                GifPreviewRoute.GIF_MOVIE -> {
                    check(request.clip.isGif)
                    plan.retriever
                }
                else -> error("Unexpected ordinary input reader route: " + request.route)
            }
            val attempt = VideoInputAttempt(request.clip.uri, request.route)
            opened += attempt
            if (outcome == VideoInputOutcome.OPEN_FAILURE) {
                attempt.openFinished = true
                throw IOException(outcome.message)
            }
            val reader = try {
                DefaultGifVideoReaders.open(context, request, checkActive).also { attempt.acquired = true }
            } finally {
                attempt.openFinished = true
            }
            return object : GifFrameReader {
                override fun frame(atMs: Long, edge: Int): Bitmap {
                    attempt.frameCalls.incrementAndGet()
                    if (outcome == VideoInputOutcome.FRAME_FAILURE) throw IOException(outcome.message)
                    val bitmap = reader.frame(atMs, edge)
                    attempt.frames += VideoInputBitmap(bitmap, bitmap.width to bitmap.height, atMs)
                    try {
                        if (plan.holdFirstFrame && plan.held.compareAndSet(false, true)) {
                            plan.entered.countDown()
                            check(plan.release.await(30, TimeUnit.SECONDS)) { "Held video read was not released" }
                        }
                    } catch (failure: Throwable) {
                        if (!bitmap.isRecycled) bitmap.recycle()
                        throw failure
                    }
                    // Deliberately return after cancellation; production must reject and recycle it.
                    return bitmap
                }
                override fun close() {
                    attempt.closeCalls.incrementAndGet()
                    reader.close()
                    attempt.closeFinished = true
                }
            }
        }
        fun releaseReads() { plans.values.forEach { it.release.countDown() } }
        fun allClosed() = opened.all { it.closedAsExpected() }
    }

    private fun withVideoInputReaders(readers: VideoInputReaders, block: () -> Unit) {
        var bodyFailure: Throwable? = null
        try {
            block()
        } catch (failure: Throwable) {
            bodyFailure = failure
            throw failure
        } finally {
            readers.releaseReads()
            try {
                rule.runOnUiThread {
                    rule.activityRule.scenario.onActivity { activity ->
                        activity.setContentView(android.widget.FrameLayout(activity))
                    }
                }
                rule.waitUntil(15_000) { readers.allClosed() }
                assertTrue("Every acquired input/preview reader must close exactly once", readers.allClosed())
            } catch (cleanupFailure: Throwable) {
                val primary = bodyFailure ?: throw cleanupFailure
                primary.addSuppressed(cleanupFailure)
            }
        }
    }

    private class DelayedPicker : ActivityResultRegistryOwner {
        val sourceCodes = CopyOnWriteArrayList<Int>()
        val exportCodes = CopyOnWriteArrayList<Int>()
        val photoCodes = CopyOnWriteArrayList<Int>()
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                when (contract) {
                    is ActivityResultContracts.PickVisualMedia, is ActivityResultContracts.OpenDocument ->
                        sourceCodes += requestCode
                    is ActivityResultContracts.PickMultipleVisualMedia -> photoCodes += requestCode
                    is ActivityResultContracts.StartActivityForResult -> {
                        check((input as Intent).action == Intent.ACTION_CREATE_DOCUMENT)
                        exportCodes += requestCode
                    }
                    else -> error("Unexpected contract: " + contract)
                }
            }
        }
        fun deliverPhotos(code: Int, uris: List<Uri>) {
            val data = uris.firstOrNull()?.let { first ->
                Intent().apply {
                    clipData = ClipData.newRawUri("Photos", first).apply {
                        uris.drop(1).forEach { addItem(ClipData.Item(it)) }
                    }
                }
            }
            activityResultRegistry.dispatchResult(code,
                if (data == null) Activity.RESULT_CANCELED else Activity.RESULT_OK, data)
        }

        fun deliver(code: Int, uri: Uri?): Boolean = activityResultRegistry.dispatchResult(
            code, if (uri == null) Activity.RESULT_CANCELED else Activity.RESULT_OK, uri?.let { Intent().setData(it) }
        )
    }

    private fun option(label: String) {
        rule.onNodeWithText("Options").performClick()
        rule.onNodeWithText(label).performClick()
    }

    private fun back() {
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    private fun mount(
        folder: File, initial: GifDocument, picker: DelayedPicker? = null,
        readers: GifVideoReaders = DefaultGifVideoReaders, onDocumentObserved: (GifDocument) -> Unit = {},
        ownedMount: ((@Composable () -> Unit) -> Unit)? = null
    ) {
        current = initial
        departures = 0
        retained = GifWorkspaceSession()
        if (ownedMount == null) {
            rule.setContent { Workspace(folder, initial, picker, readers, onDocumentObserved) }
            rule.waitForIdle()
        } else {
            ownedMount {
                val registry = picker ?: requireNotNull(LocalActivityResultRegistryOwner.current)
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registry,
                    LocalGifVideoReaders provides readers) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        var document by remember { mutableStateOf(initial) }
                        var session by remember { mutableStateOf(GifWorkspaceSession()) }
                        val appliedDocument = document
                        val appliedSession = session
                        GifMakerScreenContent(appliedDocument,
                            onDocument = { onDocumentObserved(it); document = it },
                            onBack = { departures++ }, onSwitch = { departures++ },
                            session = appliedSession, onSession = { session = it; sessionUpdates++ })
                        SideEffect {
                            current = appliedDocument
                            retained = appliedSession
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun Workspace(
        folder: File, initial: GifDocument, picker: DelayedPicker?,
        readers: GifVideoReaders = DefaultGifVideoReaders, onDocumentObserved: (GifDocument) -> Unit = {}
    ) {
        val base = LocalContext.current
        val context = remember(base, folder) {
            object : ContextWrapper(base) { override fun getFilesDir(): File = folder }
        }
        val registry = picker ?: requireNotNull(LocalActivityResultRegistryOwner.current)
        CompositionLocalProvider(LocalContext provides context, LocalActivityResultRegistryOwner provides registry,
            LocalGifVideoReaders provides readers) {
            MaterialTheme(colorScheme = darkColorScheme()) {
                var document by remember { mutableStateOf(initial) }
                var session by remember { mutableStateOf(GifWorkspaceSession()) }
                GifMakerScreenContent(document,
                    onDocument = { onDocumentObserved(it); document = it; current = it },
                    onBack = { departures++ }, onSwitch = { departures++ },
                    session = session, onSession = { session = it; retained = it; sessionUpdates++ })
            }
        }
    }

    private fun photo(name: String, color: Int): Uri =
        publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, name, "image/png") { output ->
            val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(color)
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            } finally { bitmap.recycle() }
        }

    private fun publish(collection: Uri, name: String, mime: String, write: (OutputStream) -> Unit): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = requireNotNull(resolver.insert(collection, values))
        media.add(uri)
        requireNotNull(resolver.openOutputStream(uri)).use(write)
        resolver.update(uri, ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }, null, null)
        return uri
    }

    private fun bytes(uri: Uri): ByteArray =
        requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun isolated(ownedTeardown: ((Context) -> Boolean)? = null, test: (Context) -> Unit) {
        val folder = Files.createTempDirectory(target.cacheDir.toPath(), "gz-gif-departure-").toFile()
        val privateCache = File(folder, "cache")
        val context = object : ContextWrapper(target) {
            override fun getFilesDir(): File = folder
            override fun getCacheDir(): File = if (ownedTeardown == null) super.getCacheDir() else privateCache
        }
        var bodyFailure: Throwable? = null
        try {
            if (ownedTeardown != null) check(privateCache.mkdir())
            test(context)
        } catch (failure: Throwable) {
            bodyFailure = failure
            throw failure
        } finally {
            try {
                if (ownedTeardown == null) {
                    // Detach on the main thread so pending layout cannot block fixture cleanup.
                    rule.runOnUiThread {
                        rule.activityRule.scenario.onActivity { activity ->
                            activity.setContentView(android.widget.FrameLayout(activity))
                        }
                    }
                    media.forEach { resolver.delete(it, null, null) }
                    folder.deleteRecursively()
                } else if (ownedTeardown(context)) {
                    var cleanupFailure: Throwable? = null
                    fun clean(action: () -> Unit) {
                        try { action() } catch (failure: Throwable) {
                            val first = cleanupFailure
                            if (first == null) cleanupFailure = failure
                            else if (first !== failure) first.addSuppressed(failure)
                        }
                    }
                    media.forEach { uri ->
                        clean { check(resolver.delete(uri, null, null) == 1) { "Could not delete $uri." } }
                    }
                    clean { check(folder.deleteRecursively()) { "Could not delete $folder." } }
                    cleanupFailure?.let { throw it }
                } else {
                    Log.w("GifAdaptiveFraming", "Preserving unsettled GIF fixture $folder and $media")
                }
            } catch (cleanupFailure: Throwable) {
                val primary = bodyFailure ?: throw cleanupFailure
                primary.addSuppressed(cleanupFailure)
            }
        }
    }
}
