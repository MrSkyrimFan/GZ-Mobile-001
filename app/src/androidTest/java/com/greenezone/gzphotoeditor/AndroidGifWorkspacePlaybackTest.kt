package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.Intent
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Movie
import android.graphics.Rect
import android.graphics.Region
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.LocalGifPausedFramePresentationGate
import com.greenezone.gzphotoeditor.ui.LocalGifPreviewPreparation
import com.greenezone.gzphotoeditor.ui.PendingGifRecipe
import com.greenezone.gzphotoeditor.ui.VideoGifScreen
import java.io.DataInputStream
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidGifWorkspacePlaybackTest {
    @get:Rule val rule = createComposeRule()
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val context = instrument.targetContext
    private val resolver = context.contentResolver

    private fun show(
        initial: GifDocument,
        destination: Uri? = null,
        pausedPresentation: (suspend (Int) -> Unit)? = null,
        fontScale: Float? = null,
        changed: (GifDocument) -> Unit = {}
    ) {
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
                    check(contract is ActivityResultContracts.StartActivityForResult && destination != null)
                    val intent = input as Intent
                    check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/gif")
                    dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(destination))
                }
            }
        }
        rule.setContent {
            var doc by remember { mutableStateOf(initial) }
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides owner,
                LocalGifPausedFramePresentationGate provides pausedPresentation,
                LocalDensity provides (fontScale?.let { Density(density.density, it) } ?: density)
            ) {
                VideoGifScreen(doc, { doc = it; changed(it) }, {}, {}, {})
            }
        }
    }

    private fun exportGif() {
        rule.onNodeWithText("Options").performClick()
        rule.onNodeWithText("Export GIF…").performClick()
    }

    private fun waitFrame(index: Int) {
        rule.waitUntil(15_000) {
            rule.onAllNodesWithContentDescription("GIF preview, frame $index").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun taggedFrame(tag: String): Int {
        val node = rule.onAllNodesWithTag(tag).fetchSemanticsNodes().singleOrNull() ?: return 0
        val label = if (SemanticsProperties.ContentDescription in node.config)
            node.config[SemanticsProperties.ContentDescription].singleOrNull() else null
        return label?.substringAfterLast(' ')?.toIntOrNull() ?: 0
    }

    private fun waitTaggedFrameAtLeast(tag: String, frame: Int) {
        rule.waitUntil(15_000) { taggedFrame(tag) >= frame }
    }

    private fun centerColor(): Int {
        val frame = rule.onNodeWithTag("gif-frame").captureToImage().asAndroidBitmap()
        return frame.getPixel(frame.width / 2, frame.height / 2)
    }

    private fun assertDecodedVideoFrames(
        bytes: ByteArray, source: GifVideoClip, times: List<Long>, delayMs: Int
    ) {
        val movie = requireNotNull(Movie.decodeByteArray(bytes, 0, bytes.size))
        val frame = Bitmap.createBitmap(movie.width(), movie.height(), Bitmap.Config.ARGB_8888)
        try {
            val canvas = android.graphics.Canvas(frame)
            VideoGifSource.open(context, source).use { reader ->
                for ((index, at) in times.withIndex()) {
                    frame.eraseColor(Color.TRANSPARENT)
                    movie.setTime(index * delayMs + delayMs / 2)
                    movie.draw(canvas, 0f, 0f)
                    val expected = reader.frame(at, 32)
                    try {
                        var error = 0L
                        for (y in 0 until frame.height) for (x in 0 until frame.width) {
                            val src = expected.getPixel(x, y)
                            val dst = frame.getPixel(x, y)
                            error += kotlin.math.abs(Color.red(src) - Color.red(dst))
                            error += kotlin.math.abs(Color.green(src) - Color.green(dst))
                            error += kotlin.math.abs(Color.blue(src) - Color.blue(dst))
                        }
                        assertTrue("Decoded frame $index differs from the source video frame at ${at}ms",
                            error < frame.width * frame.height * 3L * 9)
                    } finally { expected.recycle() }
                }
            }
        } finally { frame.recycle() }
    }

    private fun publish(collection: Uri, name: String, mime: String, write: (java.io.OutputStream) -> Unit): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = requireNotNull(resolver.insert(collection, values))
        try {
            resolver.openOutputStream(uri, "wt")!!.use(write)
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Throwable) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    @Test fun segmentEditsProtectTimedOverlaysOnTheirOriginalVisits() {
        val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
        val source = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "gz-segment-cue.gif", "image/gif") { out ->
            val photos = GifDocument(frames = colors.indices.map { "content://photo/$it" },
                delayMs = 350, size = GifSize.SMALL, forever = false)
            GifEncoder.write(out, photos) { index ->
                Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(colors[index]) }
            }
        }
        try {
            val sourceBytes = requireNotNull(resolver.openInputStream(source)).use { it.readBytes() }
            val imported = VideoGifSource.document(context, source)
            val clip = requireNotNull(imported.video)
            assertEquals(listOf(0L, 350L, 700L), clip.schedule.times)
            val segments = clip.schedule.times.map { start ->
                GifVideoSegment(UUID.randomUUID().toString(), start, start + 350)
            }
            val ids = segments.map { it.id }
            val caption = GifTimedCaption(UUID.randomUUID().toString(), "Green segment", 35L, 68L)
            val initial = imported.copy(video = clip.copy(segments = GifVideoSegments(segments)),
                timedCaptions = GifTimedCaptions(listOf(caption)))
            var edited = initial
            show(initial) { edited = it }
            waitFrame(1)

            fun tap(label: String) {
                rule.onNode(hasText(label, substring = false) and hasClickAction())
                    .performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            }

            fun refuse(label: String, message: String) {
                tap(label)
                rule.waitUntil(15_000) { rule.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty() }
                assertEquals(initial, rule.runOnIdle { edited })
            }

            tap("Timeline")
            refuse("Duplicate segment", "Duplicating this segment would change a timed overlay's frame appearance.")
            refuse("Later", "Moving this segment would change a timed overlay's frame appearance.")
            refuse("Remove segment", "Removing this segment would change a timed overlay on a remaining frame.")

            tap("Segment 3")
            waitFrame(3)
            tap("Duplicate segment")
            val duplicated = rule.runOnIdle { edited }
            val copiedIds = requireNotNull(duplicated.video?.segments).items.map { it.id }
            assertEquals(ids, copiedIds.take(3))
            assertEquals(4, copiedIds.toSet().size)
            assertEquals(listOf(0L, 350L, 700L, 700L), duplicated.video?.schedule?.times)
            assertEquals(List(4) { 350 }, duplicated.video?.schedule?.delays)
            assertEquals(caption, duplicated.captionSchedule()?.periodParts(1)?.first()?.caption)
            assertTrue(duplicated.captionSchedule()?.periodParts(3)?.all { it.caption == null } == true)
            assertEquals(duplicated, GifStore.decode(GifStore.encode(duplicated)))

            tap("Segment 4")
            waitFrame(4)
            tap("Earlier")
            val reordered = rule.runOnIdle { edited }
            assertEquals(listOf(ids[0], ids[1], copiedIds[3], ids[2]),
                reordered.video?.segments?.items?.map { it.id })
            assertEquals(duplicated.timedCaptions, reordered.timedCaptions)
            waitFrame(3)
            tap("Remove segment")
            assertEquals(initial, rule.runOnIdle { edited })
            assertArrayEquals(sourceBytes, requireNotNull(resolver.openInputStream(source)).use { it.readBytes() })
        } finally {
            resolver.delete(source, null, null)
        }
    }

    @Test fun forwardGifDuplicationProtectsTheTimedOverlayOnTheOriginalVisit() {
        val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
        val source = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "gz-forward-cue.gif", "image/gif") { output ->
            val input = GifDocument(frames = colors.indices.map { "content://photo/$it" },
                delayMs = 350, size = GifSize.SMALL, forever = false)
            GifEncoder.write(output, input) { index ->
                Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(colors[index]) }
            }
        }
        val destination = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "gz-forward-cue-copy.gif", "image/gif") {}
        try {
            val originalBytes = requireNotNull(resolver.openInputStream(source)).use { it.readBytes() }
            val original = VideoGifSource.document(context, source)
            var latest = original
            show(original, destination) { latest = it }
            waitFrame(1)
            rule.onNode(hasText("Caption", substring = false) and hasClickAction())
                .performScrollTo().assertIsEnabled().performClick()
            rule.onNodeWithTag("gif-add-timed-caption").performScrollTo().assertIsEnabled().performClick()
            rule.onNodeWithTag("gif-timed-caption-text").performTextReplacement("Green frame only")
            rule.onNodeWithTag("gif-timed-caption-start").performTextReplacement("0.35")
            rule.onNodeWithTag("gif-timed-caption-end").performTextReplacement("0.70")
            rule.onNodeWithTag("gif-timed-caption-apply").assertIsEnabled().performClick()
            val captioned = rule.runOnIdle { latest }
            val cue = requireNotNull(captioned.timedCaptions).items.single()
            val before = requireNotNull(captioned.captionSchedule())
            assertNull(before.periodParts(0).single().caption)
            assertEquals(cue, before.periodParts(1).single().caption)
            assertNull(before.periodParts(2).single().caption)

            rule.onNode(hasText("Timeline", substring = false) and hasClickAction())
                .performScrollTo().assertIsEnabled().performClick()
            fun duplicateAt(index: Int) {
                val scrub = rule.onNodeWithContentDescription("Scrub GIF frames").performScrollTo().assertIsEnabled()
                val progress = scrub.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
                if (progress != index.toFloat()) {
                    scrub.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(index.toFloat())) }
                }
                waitFrame(index + 1)
                val action = hasText("Duplicate frame", substring = false) and isEnabled()
                rule.waitUntil(15_000) { rule.onAllNodes(action).fetchSemanticsNodes().size == 1 }
                val button = rule.onNode(action)
                button.onParent().performScrollTo()
                button.performScrollTo().assertIsDisplayed().performTouchInput { click(center) }
            }

            duplicateAt(0)
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Duplicating this frame would change a timed overlay's frame appearance.")
                    .fetchSemanticsNodes().isNotEmpty()
            }
            assertSame(captioned, rule.runOnIdle { latest })
            duplicateAt(2)
            val expectedTimes = listOf(0L, 350L, 700L, 700L)
            rule.waitUntil(15_000) { rule.runOnIdle { latest.video?.schedule?.times == expectedTimes } }
            waitFrame(4)
            val copied = rule.runOnIdle { latest }
            val clip = requireNotNull(copied.video)
            assertEquals(List(4) { 350 }, clip.schedule.delays)
            val owners = requireNotNull(clip.schedule.segments)
            assertNotEquals(owners[2], owners[3])
            assertEquals(captioned.timedCaptions, copied.timedCaptions)
            val after = requireNotNull(copied.captionSchedule())
            assertTrue(after.preservesSurvivingAppearances(3, before))
            assertEquals(cue, after.periodParts(1).single().caption)
            assertNull(after.periodParts(3).single().caption)
            assertEquals(copied, GifStore.decode(GifStore.encode(copied)))

            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            assertEquals(captioned, rule.runOnIdle { latest })
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            assertEquals(copied, rule.runOnIdle { latest })
            exportGif()
            rule.waitUntil(25_000) { rule.onAllNodesWithText("Edit saved GIF").fetchSemanticsNodes().isNotEmpty() }
            val bytes = requireNotNull(resolver.openInputStream(destination)).use { it.readBytes() }
            val output = requireNotNull(VideoGifSource.document(context, destination).video)
            assertEquals(List(4) { 350 }, GifVideoMath.frameDelaysMs(output))
            val movie = requireNotNull(Movie.decodeByteArray(bytes, 0, bytes.size))
            val frame = Bitmap.createBitmap(movie.width(), movie.height(), Bitmap.Config.ARGB_8888)
            try {
                (colors + Color.BLUE).forEachIndexed { index, color ->
                    movie.setTime(index * 350 + 175)
                    frame.eraseColor(Color.TRANSPARENT)
                    movie.draw(android.graphics.Canvas(frame), 0f, 0f)
                    assertEquals(color, frame.getPixel(frame.width / 8, frame.height / 8))
                }
            } finally { frame.recycle() }
            assertArrayEquals(originalBytes, requireNotNull(resolver.openInputStream(source)).use { it.readBytes() })
        } finally {
            resolver.delete(source, null, null)
            resolver.delete(destination, null, null)
        }
    }

    @Test fun reverseControlChangesVisiblePixelsAndPlaysToOriginalFirstFrame() {
        val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
        val uri = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "gz-three-colors.gif", "image/gif") { out ->
            val photos = GifDocument(frames = colors.indices.map { "content://photo/$it" },
                delayMs = 350, size = GifSize.SMALL, forever = false)
            GifEncoder.write(out, photos) { i ->
                Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(colors[i]) }
            }
        }
        val destination = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "gz-reverse-output.gif", "image/gif") {}
        try {
            val sourceBytes = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
            val original = VideoGifSource.document(context, uri)
            assertEquals(3, GifVideoMath.frameCount(original.video!!))
            var latest = original
            show(original, destination) { latest = it }
            waitFrame(1)
            assertTrue(Color.red(centerColor()) > 200)
            rule.onNodeWithText("Reverse").performClick()
            rule.waitUntil(15_000) {
                Color.blue(centerColor()) > 200
            }
            rule.runOnIdle { assertTrue(latest.video!!.reverse) }
            rule.onNodeWithText("Play").performClick()
            waitFrame(3)
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Play").fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue(Color.red(centerColor()) > 200)
            rule.onNodeWithContentDescription("Undo").performClick()
            rule.runOnIdle { assertFalse(latest.video!!.reverse) }
            rule.onNodeWithContentDescription("Redo").performClick()
            rule.runOnIdle { assertTrue(latest.video!!.reverse) }

            fun editFrame(index: Int, label: String) {
                val scrub = rule.onNodeWithContentDescription("Scrub GIF frames")
                    .performScrollTo().assertIsEnabled()
                val offset = index.toFloat()
                if (scrub.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current != offset) {
                    scrub.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(offset)) }
                }
                waitFrame(index + 1)
                val action = hasText(label, substring = false) and isEnabled()
                rule.waitUntil(15_000) { rule.onAllNodes(action).fetchSemanticsNodes().size == 1 }
                assertEquals(offset,
                    scrub.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
                val button = rule.onNode(action)
                button.onParent().performScrollTo()
                button.performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            }

            val reversed = rule.runOnIdle { latest }
            assertEquals(listOf(700L, 350L, 0L), requireNotNull(reversed.video).schedule.times)
            rule.onNode(hasText("Caption", substring = false) and hasClickAction())
                .performScrollTo().assertIsEnabled().performClick()
            rule.onNodeWithTag("gif-add-timed-caption").performScrollTo().assertIsEnabled().performClick()
            rule.onNodeWithTag("gif-timed-caption-text").performTextReplacement("Green frame only")
            rule.onNodeWithTag("gif-timed-caption-start").performTextReplacement("0.35")
            rule.onNodeWithTag("gif-timed-caption-end").performTextReplacement("0.70")
            rule.onNodeWithTag("gif-timed-caption-apply").assertIsEnabled().performClick()
            val captioned = rule.runOnIdle { latest }
            val cue = requireNotNull(captioned.timedCaptions).items.single()
            assertEquals(listOf(35L, 70L), listOf(cue.start, cue.end))
            rule.onNode(hasText("Timeline", substring = false) and hasClickAction())
                .performScrollTo().assertIsEnabled().performClick()
            editFrame(0, "Duplicate frame")
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Duplicating this frame would change a timed overlay's frame appearance.")
                    .fetchSemanticsNodes().isNotEmpty()
            }
            assertSame(captioned, rule.runOnIdle { latest })
            editFrame(0, "Move frame later")
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Moving this frame would change a timed overlay's frame appearance.")
                    .fetchSemanticsNodes().isNotEmpty()
            }
            assertSame(captioned, rule.runOnIdle { latest })
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            assertEquals(reversed, rule.runOnIdle { latest })

            editFrame(0, "Duplicate frame")
            val fourTimes = listOf(700L, 700L, 350L, 0L)
            rule.waitUntil(15_000) { rule.runOnIdle { latest.video?.schedule?.times == fourTimes } }
            val duplicated = rule.runOnIdle { latest }
            val duplicatedClip = requireNotNull(duplicated.video)
            val duplicateSegments = requireNotNull(duplicatedClip.segments).items
            val duplicateVisits = requireNotNull(duplicatedClip.schedule.segments)
            assertEquals(duplicateSegments[2].id, duplicateVisits[0])
            assertEquals(duplicateSegments[1].id, duplicateVisits[1])
            assertEquals(List(4) { 350 }, duplicatedClip.schedule.delays)
            waitFrame(2)
            editFrame(2, "Remove frame")
            val editedTimes = listOf(700L, 700L, 0L)
            rule.waitUntil(15_000) { rule.runOnIdle { latest.video?.schedule?.times == editedTimes } }
            val edited = rule.runOnIdle { latest }
            assertTrue(requireNotNull(edited.video).reverse)
            assertEquals(List(3) { 350 }, requireNotNull(edited.video).schedule.delays)
            assertEquals(edited, GifStore.decode(GifStore.encode(edited)))
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            assertEquals(duplicated, rule.runOnIdle { latest })
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            assertEquals(edited, rule.runOnIdle { latest })

            editFrame(2, "Move frame earlier")
            val movedTimes = listOf(700L, 0L, 700L)
            rule.waitUntil(15_000) { rule.runOnIdle { latest.video?.schedule?.times == movedTimes } }
            waitFrame(2)
            val moved = rule.runOnIdle { latest }
            assertEquals(List(3) { 350 }, requireNotNull(moved.video).schedule.delays)
            assertEquals(moved, GifStore.decode(GifStore.encode(moved)))
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            assertEquals(edited, rule.runOnIdle { latest })
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            assertEquals(moved, rule.runOnIdle { latest })

            rule.onNodeWithText("Looks").performScrollTo().performClick()
            rule.onNodeWithText("B&W").performScrollTo().performClick()
            rule.waitUntil(15_000) {
                val gray = centerColor()
                kotlin.math.abs(Color.red(gray) - Color.blue(gray)) < 8 &&
                    kotlin.math.abs(Color.green(gray) - Color.blue(gray)) < 8
            }
            rule.runOnIdle { assertEquals(-1f, latest.edits.grade.saturation, .001f) }
            rule.onNodeWithText("Caption").performScrollTo().performClick()
            rule.onNodeWithText("Add caption").performClick()
            rule.onNode(hasSetTextAction()).performTextInput("Backwards")
            rule.onNodeWithText("Apply").performClick()
            rule.runOnIdle { assertEquals("Backwards", latest.edits.creative.text.single().content) }
            exportGif()
            rule.waitUntil(25_000) {
                rule.onAllNodesWithText("Edit saved GIF").fetchSemanticsNodes().isNotEmpty()
            }
            // Verify the actual SAF output before attempting to reopen it.
            // This catches fake success messages and malformed GIF bytes.
            val stored = requireNotNull(resolver.openInputStream(destination)).use {
                it.readBytes()
            }
            assertEquals("GIF89a", String(stored, 0, 6, Charsets.US_ASCII))
            val movie = requireNotNull(Movie.decodeByteArray(stored, 0, stored.size))
            assertTrue(movie.duration() > 0)
            assertEquals(3, GifVideoMath.frameCount(
                requireNotNull(VideoGifSource.document(context, destination).video)))
            val sample = Bitmap.createBitmap(movie.width(), movie.height(), Bitmap.Config.ARGB_8888)
            try {
                val canvas = android.graphics.Canvas(sample)
                val displayed = List(3) { index ->
                    sample.eraseColor(Color.TRANSPARENT)
                    movie.setTime(index * 350 + 175)
                    movie.draw(canvas, 0f, 0f)
                    sample.getPixel(2, 2)
                }
                assertEquals(displayed[0], displayed[2])
                assertTrue(Color.red(displayed[1]) - Color.red(displayed[0]) > 20)
            } finally { sample.recycle() }
            assertArrayEquals(sourceBytes, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
            rule.onNodeWithText("Edit saved GIF opens the rendered animation as a new source. Save the project to keep editable settings.",
                substring = false).assertIsDisplayed()
            // Reopen the bytes written by the actual Save GIF action.
            rule.onNodeWithText("Edit saved GIF").performClick()
            rule.onNodeWithText("Discard", substring = false).performClick()
            rule.waitUntil(15_000) { latest.video?.uri == destination.toString() }
            rule.runOnIdle {
                assertEquals(EditDocument(), latest.edits)
                assertEquals(3, GifVideoMath.frameCount(latest.video!!))
                assertEquals(original.video!!.durationMs, latest.video!!.durationMs)
            }
        } finally {
            resolver.delete(destination, null, null)
            resolver.delete(uri, null, null)
        }
    }

    @Test fun customRepeatReachesTheActualGifDestinationWithItsOriginalFrameSchedule() {
        val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
        val source = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            "gz-repeat-source-${UUID.randomUUID()}.gif", "image/gif") { out ->
            val recipe = GifDocument(frames = colors.indices.map { "content://photo/$it" },
                delayMs = 200, size = GifSize.SMALL, forever = false, repeatCount = 2)
            GifEncoder.write(out, recipe) { i ->
                Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(colors[i]) }
            }
        }
        val destination = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            "gz-repeat-output-${UUID.randomUUID()}.gif", "image/gif") {}
        val journal = PendingExportJournal(context.filesDir)
        try {
            val originalBytes = requireNotNull(resolver.openInputStream(source)).use { it.readBytes() }
            val original = VideoGifSource.document(context, source)
            assertEquals(2, original.loopCount)
            var latest = original
            show(original, destination) { latest = it }
            waitFrame(1)
            val playbackTab = hasText("Playback") and isEnabled() and hasClickAction()
            rule.waitUntil(15_000) { rule.onAllNodes(playbackTab).fetchSemanticsNodes().isNotEmpty() }
            rule.onNode(playbackTab).performClick()

            fun openRepeat() = rule.onNodeWithText("Repeat…").performScrollTo().assertIsEnabled().performClick()
            openRepeat()
            rule.onNode(hasSetTextAction()).performTextReplacement("65536")
            rule.onNodeWithText("Apply repeats").assertIsNotEnabled()
            rule.onNodeWithText("Cancel").performClick()
            rule.runOnIdle { assertEquals(original, latest) }

            openRepeat()
            rule.onNode(hasSetTextAction()).performTextReplacement("4")
            rule.onNodeWithText("Apply repeats").assertIsEnabled().performClick()
            val revised = original.copy(repeatCount = 4)
            rule.runOnIdle { assertEquals(revised, latest) }
            rule.onNodeWithContentDescription("Undo").performClick()
            rule.runOnIdle { assertEquals(original, latest) }
            rule.onNodeWithContentDescription("Redo").performClick()
            rule.runOnIdle { assertEquals(revised, latest) }
            assertEquals(revised, GifStore.decode(GifStore.encode(revised)))

            rule.onNodeWithText("Output colors", substring = false).performScrollTo().assertIsEnabled().performClick()
            rule.onNodeWithText("Preview encoded GIF", substring = false).performScrollTo().assertIsEnabled().performClick()
            val authoredLabel = "File repeats 4 times"
            val onceLabel = "Preview plays once · $authoredLabel"
            rule.waitUntil(25_000) {
                visibleDialogBounds("Encoded GIF animation") != null &&
                    visibleDialogBounds(authoredLabel) != null && visibleDialogBounds("Play once", action = true) != null
            }
            assertTrue(requireNotNull(resolver.openInputStream(destination)).use { it.readBytes() }.isEmpty())
            val request = requireNotNull(journal.read(ExportWorkspace.GIF))
            assertEquals(revised, PendingGifRecipe.decode(request.recipe)?.document)
            val staged = File(context.cacheDir, "gz-gif-export/${request.stageKey}.gif").readBytes()
            val actualPreview = GifSourceMetadata.read(staged.inputStream(), "content://fixture/repeat-preview")
            assertEquals(4, actualPreview.loopCount)
            assertEquals(GifMath.dimensions(revised), actualPreview.width to actualPreview.height)
            assertEquals(listOf(200, 200, 200), GifVideoMath.frameDelaysMs(actualPreview))

            tapDialogAction("Play once")
            rule.waitUntil(15_000) { visibleDialogBounds(onceLabel) != null }
            tapDialogAction("Replay")
            rule.waitUntil(15_000) { visibleDialogBounds(authoredLabel) != null }
            tapDialogAction("Play once")
            rule.waitUntil(15_000) { visibleDialogBounds(onceLabel) != null }
            tapDialogAction("Save this GIF")
            rule.waitUntil(25_000) {
                rule.onAllNodesWithText("Edit saved GIF").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(revised, rule.runOnIdle { latest })
            val stored = requireNotNull(resolver.openInputStream(destination)).use { it.readBytes() }
            assertArrayEquals(staged, stored)
            val repeatBlock = byteArrayOf(0x21, 0xff.toByte(), 0x0b) +
                "NETSCAPE2.0".toByteArray(Charsets.US_ASCII) + byteArrayOf(3, 1, 4, 0, 0)
            assertTrue(stored.toString(Charsets.ISO_8859_1).contains(repeatBlock.toString(Charsets.ISO_8859_1)))
            val reopened = VideoGifSource.document(context, destination)
            assertEquals(4, reopened.loopCount)
            assertEquals(listOf(200, 200, 200), GifVideoMath.frameDelaysMs(requireNotNull(reopened.video)))
            assertArrayEquals(originalBytes, requireNotNull(resolver.openInputStream(source)).use { it.readBytes() })
        } finally {
            journal.read(ExportWorkspace.GIF)?.takeIf {
                PendingGifRecipe.decode(it.recipe)?.document?.video?.uri == source.toString()
            }?.let { journal.discard(it) }
            resolver.delete(destination, null, null)
            resolver.delete(source, null, null)
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun staticCaptionKeepsOverLimitTextEditableThroughNamedSave() {
        val suffix = UUID.randomUUID().toString().take(8)
        val source = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            "gz-caption-$suffix.gif", "image/gif") { out ->
            val colors = listOf(Color.RED, Color.BLUE)
            val recipe = GifDocument(frames = colors.indices.map { "content://photo/$it" },
                delayMs = 200, size = GifSize.SMALL, forever = false)
            GifEncoder.write(out, recipe) { index ->
                Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(colors[index]) }
            }
        }
        val name = "Caption $suffix"
        try {
            val originalBytes = requireNotNull(resolver.openInputStream(source)).use { it.readBytes() }
            val original = VideoGifSource.document(context, source)
            val originalClip = requireNotNull(original.video)
            var latest = original
            var publications = 0
            show(original, fontScale = 2f) { latest = it; publications++ }
            waitFrame(1)
            val dialog = hasAnyAncestor(isDialog())
            val input = rule.onNode(hasSetTextAction() and dialog)
            val apply = rule.onNode(hasText("Apply", substring = false) and dialog)
            val guidance = rule.onNode(hasText("Shorten the caption to apply.", substring = true) and dialog)

            fun openCaption(label: String) {
                rule.onNode(hasText("Caption", substring = false) and hasClickAction())
                    .performScrollTo().assertIsEnabled().performClick()
                rule.onNode(hasText(label, substring = false) and hasClickAction())
                    .performScrollTo().assertIsEnabled().performClick()
                input.assertIsDisplayed()
            }

            fun expectText(expected: String) {
                assertEquals("The caption field must keep the entire editable draft", expected,
                    input.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            }

            fun expectOverLimit(expected: String) {
                expectText(expected)
                apply.assertIsNotEnabled()
                guidance.assertIsDisplayed()
                    .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            }

            fun applyCaption(expected: String): GifDocument {
                expectText(expected)
                guidance.assertDoesNotExist()
                apply.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                val edited = rule.runOnIdle { latest }
                assertEquals(expected, edited.edits.creative.text.single().content)
                assertEquals(originalClip, edited.video)
                return edited
            }

            fun saveAndReopen(expected: GifDocument, first: Boolean): NamedProjectRef {
                rule.onNodeWithText("Options", substring = false).performClick()
                rule.onNodeWithText("Save project", substring = false).performClick()
                if (first) {
                    rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
                    rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                        .assertIsEnabled().performClick()
                }
                rule.waitUntil(15_000) {
                    GifStore.loadNamed(context, name)?.content == expected &&
                        rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
                }
                val saved = requireNotNull(GifStore.loadNamed(context, name))
                val beforeOpen = rule.runOnIdle { publications }
                rule.onNodeWithText("Options", substring = false).performClick()
                rule.onNodeWithText("Open project…", substring = false).performClick()
                rule.onNode(hasText(name, substring = false) and hasAnyAncestor(isDialog()))
                    .performScrollTo().assertIsEnabled().performClick()
                rule.waitUntil(15_000) { rule.runOnIdle { publications > beforeOpen && latest == expected } }
                waitFrame(1)
                assertEquals(expected.edits.creative.text.single().content,
                    rule.runOnIdle { latest.edits.creative.text.single().content })
                assertEquals(originalClip.schedule, rule.runOnIdle { requireNotNull(latest.video).schedule })
                assertArrayEquals(originalBytes, requireNotNull(resolver.openInputStream(source)).use { it.readBytes() })
                return saved.project
            }

            val emoji = "\uD83D\uDE42"
            val prefix = " " + "a".repeat(77)
            val suffixText = "z".repeat(79) + " "
            val fits = prefix + suffixText + emoji
            val crosses = prefix + suffixText + "z" + emoji
            assertEquals(160, fits.length)
            assertEquals(161, crosses.length)

            openCaption("Add caption")
            input.performTextReplacement(fits)
            val firstDocument = applyCaption(fits)
            val first = saveAndReopen(firstDocument, first = true)

            openCaption("Edit caption")
            input.performTextReplacement(crosses)
            expectOverLimit(crosses)
            rule.onNode(hasText("Cancel", substring = false) and dialog)
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            assertEquals(firstDocument, rule.runOnIdle { latest })
            assertEquals(first, GifStore.loadNamed(context, name)?.project)

            openCaption("Edit caption")
            expectText(fits)
            input.performTextInputSelection(TextRange(prefix.length))
            input.performTextInput(emoji)
            val inserted = prefix + emoji + suffixText + emoji
            expectOverLimit(inserted)
            input.performTextInputSelection(TextRange(inserted.length - emoji.length, inserted.length))
            input.assertIsFocused().performKeyInput { pressKey(Key.Backspace) }
            val corrected = prefix + emoji + suffixText
            assertEquals(160, corrected.length)
            val second = saveAndReopen(applyCaption(corrected), first = false)
            assertEquals(first.id, second.id)
            assertNotEquals(first.version, second.version)
        } finally {
            GifStore.deleteProject(context, name)
            resolver.delete(source, null, null)
        }
    }

    @Test fun timedGraphicBarUsesKeyedTimeAndColorsInActualGifSave() =
        verifyTimedGraphicBar(editOpacity = false)

    @Test fun colorBarOpacityHoldsAndResetsThroughNamedReopenAndGifSave() =
        verifyTimedGraphicBar(editOpacity = true)

    private fun verifyTimedGraphicBar(editOpacity: Boolean) {
        val suffix = UUID.randomUUID().toString()
        val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
        val source = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            "gz-band-source-$suffix.gif", "image/gif") { out ->
            val recipe = GifDocument(frames = colors.indices.map { "content://photo/$it" },
                delayMs = 200, size = GifSize.SMALL, forever = false)
            GifEncoder.write(out, recipe) { index ->
                Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(colors[index]) }
            }
        }
        val destination = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            "gz-band-output-$suffix.gif", "image/gif") {}
        val name = "Band " + suffix.take(12)
        val alternateName = "Alternate " + suffix.take(12)
        val journal = PendingExportJournal(context.filesDir)
        fun saveMounted(projectName: String, expected: GifDocument) {
            rule.onNodeWithText("Options", substring = false).performClick()
            rule.onNodeWithText("Save project as…", substring = false).performClick()
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(projectName)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsEnabled().performClick()
            rule.waitUntil(15_000) {
                GifStore.loadNamed(context, projectName)?.content == expected &&
                    rule.onAllNodesWithText("Project saved", substring = false).fetchSemanticsNodes().isNotEmpty()
            }
        }
        try {
            val originalBytes = requireNotNull(resolver.openInputStream(source)).use { it.readBytes() }
            val original = VideoGifSource.document(context, source)
            var latest = original
            var publications = 0
            show(original, destination) { latest = it; publications++ }
            waitFrame(1)
            val captionTab = hasText("Caption") and isEnabled() and hasClickAction()
            rule.waitUntil(15_000) { rule.onAllNodes(captionTab).fetchSemanticsNodes().isNotEmpty() }
            rule.onNode(captionTab).performScrollTo().performClick()
            rule.onNodeWithTag("gif-add-timed-color-bar").performScrollTo().assertIsEnabled().performClick()
            rule.onNodeWithTag("gif-timed-caption-start").performTextReplacement("0.10")
            rule.onNodeWithTag("gif-timed-caption-end").performTextReplacement("0.50")
            if (editOpacity) {
                val opacity = rule.onNodeWithTag("gif-bar-start-opacity").performScrollTo()
                opacity.performTextReplacement("101")
                rule.onNodeWithTag("gif-timed-caption-apply").assertIsNotEnabled()
                opacity.performTextReplacement("50")
            }
            rule.onNodeWithTag("gif-add-caption-appearance-key").performScrollTo().assertIsEnabled().performClick()
            rule.onNodeWithTag("gif-appearance-key-time-0").performScrollTo().performTextReplacement("0.20")
            rule.onNodeWithTag("gif-key-0-TOP").performScrollTo().performTouchInput { click() }
            rule.onNodeWithTag("gif-key-tone-0-CYAN").performScrollTo().assertIsEnabled().performClick()
            if (editOpacity) {
                rule.onNodeWithTag("gif-key-bar-opacity-0").performScrollTo().performTextReplacement("100")
                rule.onNodeWithTag("gif-add-caption-appearance-key").performScrollTo().assertIsEnabled().performClick()
                rule.onNodeWithTag("gif-appearance-key-time-1").performScrollTo().performTextReplacement("0.30")
                rule.onNodeWithTag("gif-key-bar-opacity-1").performScrollTo().performTextReplacement("0")
            }
            rule.onNodeWithText("Apply color bar").assertIsEnabled().performClick()
            val authored = rule.runOnIdle { latest }
            val band = requireNotNull(authored.timedCaptions).items.single()
            assertEquals(GifTimedOverlayKind.COLOR_BAR, band.kind)
            assertEquals(10L, band.start)
            assertEquals(50L, band.end)
            val fullColor = GifCaptionAppearanceKey(20, GifCaptionPlacement.TOP, GifCaptionTone.CYAN,
                barOpacityPercent = if (editOpacity) 100 else null)
            if (editOpacity) {
                assertEquals(50, band.barOpacityPercent)
                assertEquals(listOf(fullColor, fullColor.copy(offset = 30, barOpacityPercent = 0)),
                    requireNotNull(band.appearanceKeys).items)
            } else {
                assertEquals(fullColor, requireNotNull(band.appearanceKeys).items.single())
            }
            if (editOpacity) {
                saveMounted(name, authored)
            } else {
                assertTrue(GifStore.save(context, name, authored))
            }
            val named = requireNotNull(GifStore.loadNamed(context, name)).content
            assertEquals(authored, named)
            val shared = authored.copy(encodingPalette = if (editOpacity) {
                GifEncodingPalette(GifPaletteStyle.ADAPTIVE, sharedTable = true, diffusionDither = true)
            } else GifEncodingPalette(GifPaletteStyle.STABLE_RGB, sharedTable = true))
            val sharedWire = org.json.JSONObject(GifStore.encode(shared))
            assertEquals(if (editOpacity) 29 else 16, sharedWire.getInt("version"))
            assertEquals(shared, GifStore.decode(sharedWire.toString()))
            assertNull(GifStore.decode(sharedWire.put("version", if (editOpacity) 28 else 15).toString()))
            val staged = if (editOpacity) {
                assertEquals(named, GifStore.decodeRecovery(GifStore.encodeRecovery(named)))
                val malformed = org.json.JSONObject(GifStore.encode(named))
                malformed.getJSONArray("timedCaptions").getJSONObject(0).put("barOpacity", 101)
                assertNull(GifStore.decode(malformed.toString()))
                rule.onNodeWithTag("gif-edit-timed-overlay-${band.id}").performScrollTo()
                    .assertIsEnabled().performClick()
                rule.onNodeWithTag("gif-bar-start-opacity").performScrollTo().performTextReplacement("75")
                rule.onNodeWithTag("gif-timed-caption-apply").assertIsEnabled().performClick()
                val alternate = named.copy(timedCaptions = GifTimedCaptions(listOf(band.copy(barOpacityPercent = 75))))
                assertEquals(alternate, rule.runOnIdle { latest })
                saveMounted(alternateName, alternate)
                assertEquals(named, requireNotNull(GifStore.loadNamed(context, name)).content)

                val beforeOpen = rule.runOnIdle { publications }
                rule.onNodeWithText("Options", substring = false).performClick()
                rule.onNodeWithText("Open project…", substring = false).performClick()
                rule.onNode(hasText(name, substring = false) and hasAnyAncestor(isDialog()))
                    .performScrollTo().assertIsEnabled().performClick()
                rule.waitUntil(15_000) { rule.runOnIdle { publications > beforeOpen && latest == named } }
                waitFrame(1)

                val outputColors = hasText("Output colors", substring = false) and isEnabled() and hasClickAction()
                rule.waitUntil(15_000) { rule.onAllNodes(outputColors).fetchSemanticsNodes().isNotEmpty() }
                rule.onNode(outputColors).performScrollTo().performClick()
                rule.onNodeWithText("Preview encoded GIF", substring = false)
                    .performScrollTo().assertIsEnabled().performClick()
                rule.waitUntil(25_000) { visibleDialogBounds("Encoded GIF animation") != null }
                val request = requireNotNull(journal.read(ExportWorkspace.GIF))
                assertEquals(named, PendingGifRecipe.decode(request.recipe)?.document)
                val exactBytes = File(context.cacheDir, "gz-gif-export/${request.stageKey}.gif").readBytes()
                tapDialogAction("Save this GIF")
                exactBytes
            } else {
                exportGif()
                null
            }
            rule.waitUntil(25_000) {
                rule.onAllNodesWithText("Edit saved GIF").fetchSemanticsNodes().isNotEmpty()
            }
            val output = requireNotNull(resolver.openInputStream(destination)).use { it.readBytes() }
            if (staged != null) assertArrayEquals(staged, output)
            val movie = requireNotNull(Movie.decodeByteArray(output, 0, output.size))
            val reopened = VideoGifSource.document(context, destination)
            assertEquals(List(6) { 100 }, GifVideoMath.frameDelaysMs(requireNotNull(reopened.video)))
            assertEquals(600, movie.duration())
            val frame = Bitmap.createBitmap(movie.width(), movie.height(), Bitmap.Config.ARGB_8888)
            try {
                fun assertColor(expected: Int, actual: Int) {
                    assertEquals(255, Color.alpha(actual))
                    assertTrue("Expected ${Integer.toHexString(expected)}, got ${Integer.toHexString(actual)}",
                        kotlin.math.abs(Color.red(expected) - Color.red(actual)) <= 24 &&
                        kotlin.math.abs(Color.green(expected) - Color.green(actual)) <= 24 &&
                        kotlin.math.abs(Color.blue(expected) - Color.blue(actual)) <= 24)
                }
                val cyan = 0xff8ff0ff.toInt()
                val top = listOf(Color.RED, Color.RED, Color.GREEN, cyan, if (editOpacity) Color.BLUE else cyan,
                    Color.BLUE)
                val bottom = listOf(Color.RED, if (editOpacity) Color.rgb(255, 128, 128) else Color.WHITE,
                    if (editOpacity) Color.rgb(128, 255, 128) else Color.WHITE, Color.GREEN, Color.BLUE, Color.BLUE)
                repeat(6) { index ->
                    frame.eraseColor(Color.TRANSPARENT)
                    movie.setTime(index * 100 + 50)
                    movie.draw(android.graphics.Canvas(frame), 0f, 0f)
                    assertColor(top[index], frame.getPixel(frame.width / 2, (frame.height * .16f).toInt()))
                    val bottomPixel = frame.getPixel(frame.width / 2, (frame.height * .84f).toInt())
                    if (editOpacity && index in 1..2) assertEquals(bottom[index], bottomPixel)
                    else assertColor(bottom[index], bottomPixel)
                    assertColor(colors[index / 2], frame.getPixel(frame.width / 2, frame.height / 2))
                }
            } finally {
                frame.recycle()
            }
            assertArrayEquals(originalBytes, requireNotNull(resolver.openInputStream(source)).use { it.readBytes() })
        } finally {
            journal.read(ExportWorkspace.GIF)?.takeIf {
                PendingGifRecipe.decode(it.recipe)?.document?.video?.uri == source.toString()
            }?.let { journal.discard(it) }
            if (editOpacity) GifStore.deleteProject(context, alternateName)
            GifStore.deleteProject(context, name)
            resolver.delete(destination, null, null)
            resolver.delete(source, null, null)
        }
    }

    @Test fun pausedOutputFrameSetsCaptionRangeAtTheInspectedOverlayKey() {
        val suffix = UUID.randomUUID().toString()
        val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
        // Leave enough time to observe the keyed part and tap the real Pause control.
        val sourceDelays = listOf(200, 3200, 200)
        val source = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            "gz-range-source-$suffix.gif", "image/gif") { out ->
            val fixture = GifDocument(frames = colors.indices.map { "content://photo/$it" },
                delayMs = 200, size = GifSize.SMALL, forever = false)
            GifEncoder.writeFrames(out, fixture, colors.size, fixture.delayMs, delayAt = sourceDelays::get) { index ->
                Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(colors[index]) }
            }
        }
        val destination = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            "gz-range-output-$suffix.gif", "image/gif") {}
        val name = "Overlay range " + suffix.take(10)
        try {
            val originalBytes = requireNotNull(resolver.openInputStream(source)).use { it.readBytes() }
            val bar = GifTimedCaption(UUID.randomUUID().toString(), "", 5L, 350L, GifCaptionPlacement.TOP,
                GifCaptionAppearanceKeys(listOf(GifCaptionAppearanceKey(25L, GifCaptionPlacement.TOP, GifCaptionTone.CYAN))),
                GifTimedOverlayKind.COLOR_BAR)
            val caption = GifTimedCaption(UUID.randomUUID().toString(), "Range", 10L, 360L)
            val original = VideoGifSource.document(context, source)
                .copy(timedCaptions = GifTimedCaptions(listOf(bar, caption)))
            assertEquals(sourceDelays, GifVideoMath.frameDelaysMs(requireNotNull(original.video)))
            var latest = original
            show(original, destination) { latest = it }
            waitFrame(1)
            val captionTab = hasText("Caption") and isEnabled() and hasClickAction()
            rule.waitUntil(15_000) { rule.onAllNodes(captionTab).fetchSemanticsNodes().isNotEmpty() }
            rule.onNode(captionTab).performScrollTo().performClick()
            val edit = rule.onNodeWithTag("gif-edit-timed-overlay-${caption.id}")
            edit.performScrollTo().performClick()
            rule.onNodeWithText("Use frame end").performScrollTo().assertIsEnabled().performTouchInput { click() }
            rule.onNodeWithText("Apply caption").assertIsNotEnabled()
            rule.onNodeWithText("Cancel", substring = false).performClick()
            assertEquals(original, rule.runOnIdle { latest })

            fun usePreviewRange() {
                edit.performScrollTo().performClick()
                val settledRange = hasText("Use frame start", substring = false) and isEnabled()
                rule.waitUntil(15_000) { rule.onAllNodes(settledRange).fetchSemanticsNodes().isNotEmpty() }
                rule.onNode(settledRange).performScrollTo().performTouchInput { click() }
                rule.onNodeWithText("Use frame end").performScrollTo().assertIsEnabled().performTouchInput { click() }
            }
            fun assertDraftTime(field: String, expected: String) {
                val config = rule.onNodeWithTag("gif-timed-caption-$field").fetchSemanticsNode().config
                assertEquals(expected, config[SemanticsProperties.EditableText].text)
            }

            val secondFrame = hasContentDescription("GIF preview, frame 2", substring = false)
            rule.onNodeWithText("Play", substring = false).performClick()
            rule.waitUntil(15_000) {
                if (rule.onAllNodes(secondFrame).fetchSemanticsNodes().isEmpty()) {
                    false
                } else {
                    val image = rule.onNode(secondFrame).captureToImage().asAndroidBitmap()
                    try {
                        val edge = minOf(image.width, image.height)
                        val y = (image.height - edge) / 2 + (edge * .16f).toInt()
                        val pixel = image.getPixel(image.width / 2, y)
                        Color.red(pixel) in 119..167 && Color.green(pixel) >= 216 && Color.blue(pixel) >= 231
                    } finally {
                        image.recycle()
                    }
                }
            }
            rule.onNodeWithText("Pause", substring = false).performTouchInput { click() }
            usePreviewRange()
            assertDraftTime("start", "0.3")
            assertDraftTime("end", "3.4")
            rule.onNodeWithText("Cancel", substring = false).performClick()

            rule.onNodeWithText("Play", substring = false).performClick()
            rule.waitUntil(15_000) { rule.onAllNodesWithText("Play", substring = false).fetchSemanticsNodes().isNotEmpty() }
            waitFrame(3)
            usePreviewRange()
            assertDraftTime("start", "3.5")
            assertDraftTime("end", "3.6")
            rule.onNodeWithText("Cancel", substring = false).performClick()
            assertEquals(original, rule.runOnIdle { latest })

            rule.onNodeWithTag("gif-preview-appearance-key-0").performScrollTo().assertIsEnabled().performClick()
            waitFrame(2)
            usePreviewRange()
            rule.onNodeWithText("Apply caption").assertIsEnabled().performClick()
            val authored = rule.runOnIdle { latest }
            val updated = caption.copy(start = 30L, end = 340L)
            assertEquals(original.copy(timedCaptions = GifTimedCaptions(listOf(bar, updated))), authored)
            assertTrue(GifStore.save(context, name, authored))
            assertEquals(authored, requireNotNull(GifStore.loadNamed(context, name)).content)

            exportGif()
            rule.waitUntil(25_000) {
                rule.onAllNodesWithText("Edit saved GIF").fetchSemanticsNodes().isNotEmpty()
            }
            val exported = VideoGifSource.document(context, destination)
            assertEquals(listOf(50, 150, 100, 3100, 100, 100), GifVideoMath.frameDelaysMs(requireNotNull(exported.video)))
            val bytes = requireNotNull(resolver.openInputStream(destination)).use { it.readBytes() }
            val movie = requireNotNull(Movie.decodeByteArray(bytes, 0, bytes.size))
            assertEquals(3600, movie.duration())
            val bitmap = Bitmap.createBitmap(movie.width(), movie.height(), Bitmap.Config.ARGB_8888)
            try {
                fun hasWhiteCaption(at: Int): Boolean {
                    bitmap.eraseColor(Color.TRANSPARENT)
                    movie.setTime(at)
                    movie.draw(android.graphics.Canvas(bitmap), 0f, 0f)
                    return ((bitmap.height * .76f).toInt() until (bitmap.height * .92f).toInt()).any { y ->
                        ((bitmap.width * .3f).toInt() until (bitmap.width * .7f).toInt()).any { x ->
                            val pixel = bitmap.getPixel(x, y)
                            Color.red(pixel) > 233 && Color.green(pixel) > 233 && Color.blue(pixel) > 233
                        }
                    }
                }
                assertFalse(hasWhiteCaption(250))
                assertTrue(hasWhiteCaption(350))
                assertFalse(hasWhiteCaption(3450))
            } finally {
                bitmap.recycle()
            }
            assertArrayEquals(originalBytes, requireNotNull(resolver.openInputStream(source)).use { it.readBytes() })
        } finally {
            GifStore.deleteProject(context, name)
            resolver.delete(destination, null, null)
            resolver.delete(source, null, null)
        }
    }

    @Test fun captionAndColorBarShareAnEncodedIntervalAndKeepIndependentEnds() {
        val suffix = UUID.randomUUID().toString()
        val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
        val source = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            "gz-overlap-source-$suffix.gif", "image/gif") { out ->
            val fixture = GifDocument(frames = colors.indices.map { "content://photo/$it" },
                delayMs = 200, size = GifSize.SMALL, forever = false)
            GifEncoder.write(out, fixture) { index ->
                Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(colors[index]) }
            }
        }
        val destination = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            "gz-overlap-output-$suffix.gif", "image/gif") {}
        val name = "Overlap " + suffix.take(12)
        try {
            val originalBytes = requireNotNull(resolver.openInputStream(source)).use { it.readBytes() }
            val caption = GifTimedCaption(UUID.randomUUID().toString(), "Hi", 30, 40, GifCaptionPlacement.TOP)
            val original = VideoGifSource.document(context, source)
                .copy(timedCaptions = GifTimedCaptions(listOf(caption)))
            var latest = original
            show(original, destination) { latest = it }
            waitFrame(1)
            val captionTab = hasText("Caption") and isEnabled() and hasClickAction()
            rule.waitUntil(15_000) { rule.onAllNodes(captionTab).fetchSemanticsNodes().isNotEmpty() }
            rule.onNode(captionTab).performScrollTo().performClick()
            val previewCaption = hasText("Preview", substring = false) and
                hasAnyAncestor(hasTestTag("gif-overlay-row-${caption.id}")) and hasClickAction()
            rule.onNode(previewCaption).performScrollTo().assertIsEnabled().performClick()
            waitFrame(2)
            rule.onNodeWithTag("gif-add-timed-color-bar").performScrollTo().assertIsEnabled().performClick()
            rule.onNodeWithTag("gif-timed-caption-start").performTextReplacement("0.10")
            rule.onNodeWithTag("gif-timed-caption-end").performTextReplacement("0.50")
            rule.onNodeWithText("Top", substring = false).performScrollTo().assertIsEnabled().performClick()
            rule.onNodeWithTag("gif-add-caption-appearance-key").performScrollTo().assertIsEnabled().performClick()
            rule.onNodeWithTag("gif-appearance-key-time-0").performScrollTo().performTextReplacement("0.10")
            rule.onNodeWithTag("gif-key-tone-0-GOLD").performScrollTo().assertIsEnabled().performClick()
            val addAtFrame = hasTestTag("gif-add-caption-key-at-frame") and isEnabled()
            rule.waitUntil(15_000) { rule.onAllNodes(addAtFrame).fetchSemanticsNodes().isNotEmpty() }
            rule.onNode(addAtFrame).performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            val timedKey = rule.onNodeWithTag("gif-appearance-key-time-1").performScrollTo().fetchSemanticsNode()
            assertEquals("0.2", timedKey.config[SemanticsProperties.EditableText].text)
            rule.onNodeWithTag("gif-key-tone-1-GOLD").performScrollTo().assertIsSelected()
            rule.onNodeWithTag("gif-add-caption-key-at-frame").performScrollTo().assertIsNotEnabled()
            rule.onNodeWithText("Choose a frame at least 0.02 seconds from every existing key.", substring = false)
                .performScrollTo().assertIsDisplayed()
            rule.onNodeWithTag("gif-key-tone-1-CYAN").performScrollTo().assertIsEnabled().performClick()
            rule.onNodeWithText("Apply color bar").assertIsEnabled().performClick()
            val authored = rule.runOnIdle { latest }
            val track = requireNotNull(authored.timedCaptions)
            assertTrue(track.hasOverlap)
            assertEquals(caption, track.items.single { it.kind == GifTimedOverlayKind.TEXT })
            val bar = track.items.single { it.kind == GifTimedOverlayKind.COLOR_BAR }
            assertEquals(listOf(
                GifCaptionAppearanceKey(10L, GifCaptionPlacement.TOP, GifCaptionTone.GOLD),
                GifCaptionAppearanceKey(20L, GifCaptionPlacement.TOP, GifCaptionTone.CYAN)
            ), requireNotNull(bar.appearanceKeys).items)
            assertTrue(GifStore.save(context, name, authored))
            assertEquals(authored, requireNotNull(GifStore.loadNamed(context, name)).content)
            val wire = org.json.JSONObject(GifStore.encode(authored))
            assertEquals(17, wire.getInt("version"))
            assertNull(GifStore.decode(wire.put("version", 16).toString()))
            val legacy = authored.copy(timedCaptions =
                GifTimedCaptions(track.items.filter { it.kind == GifTimedOverlayKind.COLOR_BAR }))
            assertEquals(16, org.json.JSONObject(GifStore.encode(legacy)).getInt("version"))
            assertEquals(legacy, GifStore.decode(GifStore.encode(legacy)))

            exportGif()
            rule.waitUntil(25_000) {
                rule.onAllNodesWithText("Edit saved GIF").fetchSemanticsNodes().isNotEmpty()
            }
            val bytes = requireNotNull(resolver.openInputStream(destination)).use { it.readBytes() }
            val movie = requireNotNull(Movie.decodeByteArray(bytes, 0, bytes.size))
            val clip = requireNotNull(VideoGifSource.document(context, destination).video)
            assertEquals(List(6) { 100 }, GifVideoMath.frameDelaysMs(clip))
            assertEquals(GifMath.dimensions(original), movie.width() to movie.height())
            assertEquals(600, movie.duration())
            val frame = Bitmap.createBitmap(movie.width(), movie.height(), Bitmap.Config.ARGB_8888)
            try {
                fun sample(at: Int): Pair<Int, Int> {
                    frame.eraseColor(Color.TRANSPARENT)
                    movie.setTime(at)
                    movie.draw(android.graphics.Canvas(frame), 0f, 0f)
                    var textWhite = 0
                    for (y in (frame.height * .08f).toInt() until (frame.height * .24f).toInt()) {
                        for (x in (frame.width * .3f).toInt() until (frame.width * .7f).toInt()) {
                            val color = frame.getPixel(x, y)
                            if (Color.red(color) > 233 && Color.green(color) > 233 && Color.blue(color) > 233) textWhite++
                        }
                    }
                    return frame.getPixel((frame.width * .16f).toInt(), (frame.height * .16f).toInt()) to textWhite
                }
                fun cyan(value: Int): Boolean =
                    Color.red(value) in 119..167 && Color.green(value) >= 216 && Color.blue(value) >= 231

                assertTrue(Color.red(sample(50).first) >= 231)
                assertTrue(Color.blue(sample(150).first) >= 231)
                val gold = sample(250).first
                assertTrue(Color.red(gold) >= 231 && Color.green(gold) in 170..232 && Color.blue(gold) in 65..150)
                val overlap = sample(350)
                assertTrue("Bar must remain visible next to the text", cyan(overlap.first))
                assertTrue("White caption must render above the cyan bar", overlap.second > 0)
                val afterCaption = sample(450)
                assertTrue("Ending the text must preserve the active bar", cyan(afterCaption.first))
                assertEquals(0, afterCaption.second)
                val afterBar = sample(550)
                assertTrue(Color.red(afterBar.first) <= 24 && Color.blue(afterBar.first) >= 231)
                assertEquals(0, afterBar.second)
            } finally {
                frame.recycle()
            }
            assertArrayEquals(originalBytes, requireNotNull(resolver.openInputStream(source)).use { it.readBytes() })
        } finally {
            GifStore.deleteProject(context, name)
            resolver.delete(destination, null, null)
            resolver.delete(source, null, null)
        }
    }

    // The playing platform Drawable can keep the Compose dialog's layout busy.
    // Observe the active window without asking the animated layout to become idle.
    @Suppress("DEPRECATION")
    private fun visibleDialogBounds(label: String, action: Boolean = false, requireTouchWindow: Boolean = false): Rect? {
        val automation = checkNotNull(instrument.uiAutomation)
        val root = automation.rootInActiveWindow ?: return null

        fun search(node: AccessibilityNodeInfo, clickableAncestor: Rect?): Rect? {
            val bounds = Rect().also(node::getBoundsInScreen)
            val visible = node.isVisibleToUser && !bounds.isEmpty
            val clickableBounds = if (visible && node.isEnabled && node.isClickable) bounds
                else clickableAncestor
            val exactLabel = node.text?.toString() == label ||
                node.contentDescription?.toString() == label
            if (visible && exactLabel && (!action ||
                    (node.isEnabled && clickableBounds != null && bounds.intersect(clickableBounds)))
            ) return bounds

            for (index in 0 until node.childCount) {
                val child = node.getChild(index) ?: continue
                try {
                    search(child, clickableBounds)?.let { return it }
                } finally {
                    child.recycle()
                }
            }
            return null
        }

        return try {
            if (root.packageName?.toString() != context.packageName) return null
            val bounds = search(root, null) ?: return null
            if (!requireTouchWindow) return bounds
            val windows = automation.windows
            try {
                val window = windows.firstOrNull { it.id == root.windowId && it.isFocused } ?: return null
                if (Build.VERSION.SDK_INT >= 33) {
                    val region = Region().also(window::getRegionInScreen)
                    bounds.takeIf { region.contains(it.centerX(), it.centerY()) }
                } else {
                    val windowBounds = Rect().also(window::getBoundsInScreen)
                    bounds.takeIf { windowBounds.contains(it.centerX(), it.centerY()) }
                }
            } finally {
                windows.forEach { it.recycle() }
            }
        } finally {
            root.recycle()
        }
    }

    @Suppress("DEPRECATION")
    private fun dialogActionFailure(label: String): String {
        val root = checkNotNull(instrument.uiAutomation).rootInActiveWindow
        val window = try {
            root?.let { "${it.packageName}/${it.className} id=${it.windowId}" } ?: "no active root"
        } finally { root?.recycle() }
        return "No visible, enabled dialog action: $label. Active window=$window, " +
            "animation bounds=${visibleDialogBounds("Encoded GIF animation")}, " +
            "label bounds=${visibleDialogBounds(label)}, action bounds=${visibleDialogBounds(label, action = true)}, " +
            "touch-ready bounds=${visibleDialogBounds(label, action = true, requireTouchWindow = true)}"
    }

    private fun tapDialogAction(label: String, previewDeadline: Long? = null) {
        val automation = checkNotNull(instrument.uiAutomation)
        val service = checkNotNull(automation.serviceInfo)
        val originalFlags = service.flags
        val windowFlag = AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        val needsWindows = originalFlags and windowFlag == 0
        if (needsWindows) {
            service.flags = originalFlags or windowFlag
            automation.serviceInfo = service
        }
        try {
            val deadline = previewDeadline ?: (SystemClock.uptimeMillis() + 15_000L)
            fun targetBounds() = visibleDialogBounds(label, action = true, requireTouchWindow = true)
            var target = targetBounds()
            val remaining = deadline - SystemClock.uptimeMillis()
            if (target == null && remaining > 0) {
                try {
                    rule.waitUntil(remaining) {
                        target = targetBounds()
                        target != null
                    }
                } catch (timeout: ComposeTimeoutException) {
                    throw AssertionError(dialogActionFailure(label), timeout)
                }
            }
            val bounds = requireNotNull(target?.takeIf {
                SystemClock.uptimeMillis() <= deadline
            }) { dialogActionFailure(label) }
            val downTime = SystemClock.uptimeMillis()
            for (eventAction in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), eventAction,
                    bounds.exactCenterX(), bounds.exactCenterY(), 0)
                try {
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    assertTrue("Could not touch $label", automation.injectInputEvent(event, true))
                } finally {
                    event.recycle()
                }
            }
        } finally {
            if (needsWindows) {
                service.flags = originalFlags
                automation.serviceInfo = service
            }
        }
    }

    @Test fun colorBarOrderChangesTheDecodedPreviewAndTheSameSavedGif() {
        val suffix = UUID.randomUUID().toString()
        val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
        val source = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            "gz-bar-order-source-$suffix.gif", "image/gif") { out ->
            val fixture = GifDocument(frames = colors.indices.map { "content://photo/$it" },
                delayMs = 200, size = GifSize.SMALL, forever = false)
            GifEncoder.write(out, fixture) { index ->
                Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(colors[index]) }
            }
        }
        val sentinel = byteArrayOf(17, 33, 49)
        val destination = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            "gz-bar-order-output-$suffix.gif", "image/gif") { it.write(sentinel) }
        val name = "Bar order " + suffix.take(12)
        val journal = PendingExportJournal(context.filesDir)
        fun bytes(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

        try {
            val sourceBytes = bytes(source)
            val bar = GifTimedCaption(UUID.randomUUID().toString(), "", 10, 50, GifCaptionPlacement.TOP,
                GifCaptionAppearanceKeys(listOf(GifCaptionAppearanceKey(20, GifCaptionPlacement.TOP, GifCaptionTone.CYAN))),
                GifTimedOverlayKind.COLOR_BAR)
            val caption = GifTimedCaption(UUID.randomUUID().toString(), "Hi", 10, 40, GifCaptionPlacement.TOP)
            val original = VideoGifSource.document(context, source)
                .copy(timedCaptions = GifTimedCaptions(listOf(bar, caption)))
            val front = original.copy(timedCaptions = GifTimedCaptions(listOf(bar.copy(aboveCaption = true), caption)))
            val oldWire = GifStore.encode(original)
            assertEquals(17, JSONObject(oldWire).getInt("version"))
            assertEquals(oldWire, GifStore.encode(requireNotNull(GifStore.decode(oldWire))))
            assertNull(GifStore.decode(JSONObject(oldWire).put("version", 16).toString()))
            val barOnlyWire = GifStore.encode(original.copy(timedCaptions = GifTimedCaptions(listOf(bar))))
            assertEquals(16, JSONObject(barOnlyWire).getInt("version"))
            assertEquals(barOnlyWire, GifStore.encode(requireNotNull(GifStore.decode(barOnlyWire))))
            var latest = original
            show(original, destination) { latest = it }
            waitFrame(1)

            fun tab(label: String) {
                val action = hasText(label, substring = false) and isEnabled() and hasClickAction()
                rule.waitUntil(15_000) { rule.onAllNodes(action).fetchSemanticsNodes().isNotEmpty() }
                rule.onNode(action).performScrollTo().performClick()
            }
            fun stage(expected: GifDocument): ByteArray {
                tab("Output colors")
                rule.onNodeWithText("Preview encoded GIF", substring = false)
                    .performScrollTo().assertIsEnabled().performClick()
                rule.waitUntil(25_000) { visibleDialogBounds("Encoded GIF animation") != null }
                assertArrayEquals(sentinel, bytes(destination))
                val request = requireNotNull(journal.read(ExportWorkspace.GIF))
                assertEquals(expected, PendingGifRecipe.decode(request.recipe)?.document)
                return File(context.cacheDir, "gz-gif-export/${request.stageKey}.gif").readBytes()
            }
            fun verifyDecoded(encoded: ByteArray, captionInFront: Boolean) {
                val metadata = GifSourceMetadata.read(encoded.inputStream(), "content://test/bar-order")
                assertEquals(List(6) { 100 }, GifVideoMath.frameDelaysMs(metadata))
                val movie = requireNotNull(Movie.decodeByteArray(encoded, 0, encoded.size))
                assertEquals(600, movie.duration())
                val frame = Bitmap.createBitmap(movie.width(), movie.height(), Bitmap.Config.ARGB_8888)
                try {
                    fun sample(at: Int): Pair<Int, Boolean> {
                        frame.eraseColor(Color.TRANSPARENT)
                        movie.setTime(at)
                        movie.draw(android.graphics.Canvas(frame), 0f, 0f)
                        val interiorX = (frame.width * .3f).toInt() until (frame.width * .7f).toInt()
                        val interiorY = (frame.height * .13f).toInt() until (frame.height * .19f).toInt()
                        val hasWhiteInsideBar = interiorY.any { y ->
                            interiorX.any { x ->
                                val pixel = frame.getPixel(x, y)
                                Color.red(pixel) > 233 && Color.green(pixel) > 233 && Color.blue(pixel) > 233
                            }
                        }
                        return frame.getPixel((frame.width * .16f).toInt(), (frame.height * .16f).toInt()) to
                            hasWhiteInsideBar
                    }
                    fun cyan(value: Int): Boolean =
                        Color.red(value) in 119..167 && Color.green(value) >= 216 && Color.blue(value) >= 231

                    val before = sample(50)
                    assertTrue(Color.red(before.first) >= 231)
                    assertFalse(before.second)
                    val overlap = sample(350)
                    assertTrue(cyan(overlap.first))
                    assertEquals("Caption pixels inside the bar at the keyed tick", captionInFront, overlap.second)
                    val afterCaption = sample(450)
                    assertTrue(cyan(afterCaption.first))
                    assertFalse(afterCaption.second)
                    val afterBar = sample(550)
                    assertTrue(Color.blue(afterBar.first) >= 231)
                    assertFalse(afterBar.second)
                } finally { frame.recycle() }
            }

            val oldStage = stage(original)
            tapDialogAction("Close preview")
            rule.waitUntil(15_000) { journal.read(ExportWorkspace.GIF) == null }
            verifyDecoded(oldStage, captionInFront = true)
            tab("Caption")

            fun order(label: String, apply: Boolean = true) {
                rule.onNodeWithTag("gif-edit-timed-overlay-${bar.id}").performScrollTo().performClick()
                rule.onNodeWithText(label, substring = false).performScrollTo().assertIsEnabled()
                    .performTouchInput { click() }
                rule.onNodeWithText(if (apply) "Apply color bar" else "Cancel", substring = false)
                    .assertIsEnabled().performClick()
            }
            order("In front of captions", apply = false)
            assertEquals(original, rule.runOnIdle { latest })
            order("In front of captions")
            assertEquals(front, rule.runOnIdle { latest })
            rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
            assertEquals(original, rule.runOnIdle { latest })
            rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
            assertEquals(front, rule.runOnIdle { latest })
            order("Behind captions")
            assertEquals(oldWire, GifStore.encode(rule.runOnIdle { latest }))
            rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
            assertEquals(front, rule.runOnIdle { latest })

            val wire = GifStore.encode(front)
            assertEquals(18, JSONObject(wire).getInt("version"))
            assertEquals(front, GifStore.decode(wire))
            assertEquals(front, GifStore.decodeRecovery(GifStore.encodeRecovery(front)))
            assertNull(GifStore.decode(JSONObject(wire).put("version", 17).toString()))
            assertNull(GifStore.decode(JSONObject(oldWire).put("version", 18).toString()))
            assertNull(GifStore.decode(JSONObject(wire).apply {
                getJSONArray("timedCaptions").getJSONObject(0).put("aboveCaption", false)
            }.toString()))
            assertNull(GifStore.decode(JSONObject(wire).apply {
                getJSONArray("timedCaptions").getJSONObject(1).put("aboveCaption", true)
            }.toString()))

            rule.onNodeWithText("Options", substring = false).performClick()
            rule.onNodeWithText("Save project as…", substring = false).performClick()
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsEnabled().performClick()
            rule.waitUntil(15_000) { GifStore.loadNamed(context, name)?.content == front }

            val frontStage = stage(front)
            verifyDecoded(frontStage, captionInFront = false)
            tapDialogAction("Save this GIF")
            rule.waitUntil(25_000) {
                rule.onAllNodesWithText("Edit saved GIF").fetchSemanticsNodes().isNotEmpty()
            }
            assertArrayEquals(frontStage, bytes(destination))
            assertArrayEquals(sourceBytes, bytes(source))
        } finally {
            journal.read(ExportWorkspace.GIF)?.takeIf {
                PendingGifRecipe.decode(it.recipe)?.document?.video?.uri == source.toString()
            }?.let { journal.discard(it) }
            GifStore.deleteProject(context, name)
            resolver.delete(destination, null, null)
            resolver.delete(source, null, null)
        }
    }

    @Test fun overlappingTextLayersKeepIndependentKeysAndDecodedOrder() {
        val suffix = UUID.randomUUID().toString()
        val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
        val source = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            "gz-text-layer-source-$suffix.gif", "image/gif") { out ->
            val fixture = GifDocument(frames = colors.indices.map { "content://photo/$it" },
                delayMs = 200, size = GifSize.SMALL, forever = false)
            GifEncoder.write(out, fixture) { index ->
                Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(colors[index]) }
            }
        }
        val sentinel = byteArrayOf(17, 33, 49)
        val destination = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            "gz-text-layer-output-$suffix.gif", "image/gif") { it.write(sentinel) }
        val name = "Caption layers " + suffix.take(8)
        val journal = PendingExportJournal(context.filesDir)
        fun bytes(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

        fun tab(label: String) {
            val action = hasText(label, substring = false) and isEnabled() and hasClickAction()
            rule.waitUntil(15_000) { rule.onAllNodes(action).fetchSemanticsNodes().isNotEmpty() }
            rule.onNode(action).performScrollTo().performClick()
        }

        fun cyan(color: Int): Boolean =
            Color.red(color) in 105..188 && Color.green(color) >= 210 && Color.blue(color) >= 224

        fun white(color: Int): Boolean =
            Color.red(color) > 233 && Color.green(color) > 233 && Color.blue(color) > 233

        fun hasColor(bitmap: Bitmap, from: Float, to: Float, match: (Int) -> Boolean): Boolean {
            val xs = (bitmap.width * .3f).toInt() until (bitmap.width * .7f).toInt()
            val ys = (bitmap.height * from).toInt() until (bitmap.height * to).toInt()
            return ys.any { y -> xs.any { x -> match(bitmap.getPixel(x, y)) } }
        }

        fun stage(expected: GifDocument): ByteArray {
            tab("Output colors")
            rule.onNodeWithText("Preview encoded GIF", substring = false)
                .performScrollTo().assertIsEnabled().performClick()
            rule.waitUntil(25_000) {
                rule.onAllNodesWithTag("staged-gif-encoded-preview").fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithTag("staged-gif-encoded-preview").assertIsDisplayed()
            assertArrayEquals(sentinel, bytes(destination))
            val request = requireNotNull(journal.read(ExportWorkspace.GIF))
            assertEquals(expected, PendingGifRecipe.decode(request.recipe)?.document)
            return File(context.cacheDir, "gz-gif-export/${request.stageKey}.gif").readBytes()
        }

        fun verifyDecoded(encoded: ByteArray, cyanInFront: Boolean) {
            val metadata = GifSourceMetadata.read(encoded.inputStream(), "content://test/text-layers")
            assertEquals(listOf(100, 100, 100, 100, 100, 100), GifVideoMath.frameDelaysMs(metadata))
            val movie = requireNotNull(Movie.decodeByteArray(encoded, 0, encoded.size))
            assertEquals(600, movie.duration())
            val frame = Bitmap.createBitmap(movie.width(), movie.height(), Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(frame)
            try {
                fun sample(at: Int) {
                    frame.eraseColor(Color.TRANSPARENT)
                    movie.setTime(at)
                    movie.draw(canvas, 0f, 0f)
                }
                sample(50)
                assertTrue(hasColor(frame, .08f, .24f, ::white))
                sample(250)
                val topCenter = if (cyanInFront) ::cyan else ::white
                assertTrue("The front text must cover the same glyph", hasColor(frame, .08f, .24f, topCenter))
                if (cyanInFront) assertFalse(hasColor(frame, .08f, .24f, ::white))
                sample(350)
                assertTrue("The back caption must remain after the front caption moves", hasColor(frame, .08f, .24f, ::white))
                assertTrue(hasColor(frame, .76f, .92f, ::cyan))
                sample(450)
                assertFalse(hasColor(frame, .08f, .24f, ::white))
                assertTrue("The second caption keeps its own end time", hasColor(frame, .76f, .92f, ::cyan))
                sample(550)
                assertFalse(hasColor(frame, .76f, .92f, ::cyan))
            } finally {
                frame.recycle()
            }
        }

        try {
            val sourceBytes = bytes(source)
            val back = GifTimedCaption(UUID.randomUUID().toString(), "Hi", 0L, 40L, GifCaptionPlacement.TOP)
            val original = VideoGifSource.document(context, source).copy(timedCaptions = GifTimedCaptions(listOf(back)))
            var latest = original
            show(original, destination) { latest = it }
            waitFrame(1)
            tab("Caption")
            rule.onNodeWithTag("gif-add-timed-caption").performScrollTo().assertIsEnabled().performClick()
            rule.onNodeWithTag("gif-timed-caption-text").performTextReplacement("Hi")
            rule.onNodeWithTag("gif-timed-caption-start").performTextReplacement("0.10")
            rule.onNodeWithTag("gif-timed-caption-end").performTextReplacement("0.50")
            rule.onNodeWithTag("gif-timed-caption-apply").assertIsNotEnabled()
            rule.onNodeWithText("Front caption layer", substring = false)
                .performScrollTo().assertIsEnabled().performTouchInput { click() }
            rule.onNodeWithText("Top", substring = false).performScrollTo().performClick()
            for ((index, time) in listOf("0.10", "0.20").withIndex()) {
                rule.onNodeWithTag("gif-add-caption-appearance-key").performScrollTo().assertIsEnabled().performClick()
                rule.onNodeWithTag("gif-appearance-key-time-$index").performScrollTo().performTextReplacement(time)
                rule.onNodeWithTag("gif-key-tone-$index-CYAN").performScrollTo().performClick()
            }
            rule.onNodeWithTag("gif-key-1-BOTTOM").performScrollTo().performTouchInput { click() }
            rule.onNodeWithTag("gif-timed-caption-apply").assertIsEnabled().performClick()
            val authored = rule.runOnIdle { latest }
            val items = requireNotNull(authored.timedCaptions).items
            val front = items.single { it.frontTextLayer }
            assertEquals(listOf(back, front), items)
            assertEquals(10L, front.start)
            assertEquals(50L, front.end)
            assertEquals(listOf(
                GifCaptionAppearanceKey(10, GifCaptionPlacement.TOP, GifCaptionTone.CYAN),
                GifCaptionAppearanceKey(20, GifCaptionPlacement.BOTTOM, GifCaptionTone.CYAN)
            ), front.appearanceKeys?.items)
            rule.onNodeWithTag("gif-preview-appearance-key-0").performScrollTo().performClick()
            waitFrame(2)
            rule.waitUntil(15_000) {
                val frame = rule.onNodeWithTag("gif-frame").captureToImage().asAndroidBitmap()
                hasColor(frame, 0f, .55f, ::cyan)
            }

            verifyDecoded(stage(authored), cyanInFront = true)
            rule.onNodeWithText("Close preview", substring = false).performClick()
            rule.waitUntil(15_000) { journal.read(ExportWorkspace.GIF) == null }
            tab("Caption")
            rule.onNodeWithTag("gif-edit-timed-overlay-${back.id}").performScrollTo().performClick()
            rule.onNodeWithText("Front caption layer", substring = false)
                .performScrollTo().assertIsEnabled().performTouchInput { click() }
            rule.onNodeWithTag("gif-timed-caption-apply").assertIsEnabled().performClick()
            val swapped = authored.copy(timedCaptions = GifTimedCaptions(
                listOf(back.copy(frontTextLayer = true), front.copy(frontTextLayer = false))))
            assertEquals(swapped, rule.runOnIdle { latest })
            rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
            assertEquals(authored, rule.runOnIdle { latest })
            rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
            assertEquals(swapped, rule.runOnIdle { latest })

            val wire = GifStore.encode(swapped)
            assertEquals(19, JSONObject(wire).getInt("version"))
            assertEquals(swapped, GifStore.decode(wire))
            assertEquals(swapped, GifStore.decodeRecovery(GifStore.encodeRecovery(swapped)))
            assertEquals(wire, GifStore.encode(requireNotNull(GifStore.decode(wire))))
            assertNull(GifStore.decode(JSONObject(wire).put("version", 18).toString()))
            assertNull(GifStore.decode(JSONObject(GifStore.encode(original)).put("version", 19).toString()))
            assertNull(GifStore.decode(JSONObject(wire).apply {
                getJSONArray("timedCaptions").getJSONObject(0).put("frontTextLayer", false)
            }.toString()))
            assertNull(GifStore.decode(JSONObject(wire).apply {
                getJSONArray("timedCaptions").getJSONObject(1).put("frontTextLayer", true)
            }.toString()))

            rule.onNodeWithText("Options", substring = false).performClick()
            rule.onNodeWithText("Save project as…", substring = false).performClick()
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsEnabled().performClick()
            rule.waitUntil(15_000) { GifStore.loadNamed(context, name)?.content == swapped }

            val staged = stage(swapped)
            verifyDecoded(staged, cyanInFront = false)
            rule.onNodeWithText("Save this GIF", substring = false).assertIsEnabled().performClick()
            rule.waitUntil(25_000) {
                rule.onAllNodesWithText("Edit saved GIF").fetchSemanticsNodes().isNotEmpty()
            }
            assertArrayEquals(staged, bytes(destination))
            assertArrayEquals(sourceBytes, bytes(source))
        } finally {
            journal.read(ExportWorkspace.GIF)?.takeIf {
                PendingGifRecipe.decode(it.recipe)?.document?.video?.uri == source.toString()
            }?.let { journal.discard(it) }
            GifStore.deleteProject(context, name)
            resolver.delete(destination, null, null)
            resolver.delete(source, null, null)
        }
    }

    @Test fun compactGifStackSelectsAndMovesOnlyTheNamedEqualRangeBar() {
        fun retireReader(reader: Mutex) {
            val started = SystemClock.uptimeMillis()
            var first = "no sample"
            var latest = first
            fun detail(elapsed: Long) =
                "GIF reader after unmount expected lock before 15000ms, first=$first latest=$latest " +
                    "elapsed=${elapsed}ms. Source retained."
            try {
                val locked = reader.isLocked
                val initial = SystemClock.uptimeMillis() - started
                first = "locked=$locked at ${initial}ms"
                latest = first
                check(initial < 15_000L) { "Expired before acquiring reader" }
                runBlocking {
                    withTimeout(15_000L - initial) {
                        reader.withLock {
                            val elapsed = SystemClock.uptimeMillis() - started
                            latest = "acquired at ${elapsed}ms"
                            check(elapsed < 15_000L) { "Expired acquisition" }
                        }
                    }
                }
            } catch (failure: Throwable) {
                throw AssertionError(detail(SystemClock.uptimeMillis() - started), failure)
            }
            val returned = SystemClock.uptimeMillis() - started
            check(returned < 15_000L) { "Expired return " + detail(returned) }
        }
        val mounted = mutableStateOf(true)
        var mounting = false
        var readerOwner: Mutex? = null
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-equal-range-" + UUID.randomUUID() + ".gif")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/gif")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val source = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
        java.io.Closeable {
            if (mounting) {
                rule.runOnUiThread { mounted.value = false }
                rule.waitForIdle()
                rule.onNodeWithTag("compact-gif-stack").assertDoesNotExist()
                retireReader(checkNotNull(readerOwner) { "Missing GIF reader owner. Source retained." })
            }
            val deleted = resolver.delete(source, null, null)
            check(deleted == 1) { "GIF cleanup expected one deletion, observed $deleted" }
        }.use {
            requireNotNull(resolver.openOutputStream(source, "wt")).use { out ->
                val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
                val frames = colors.indices.map { "content://photo/$it" }
                val clip = GifDocument(frames = frames, delayMs = 200, size = GifSize.SMALL, forever = false)
                GifEncoder.write(out, clip) { i ->
                    Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(colors[i]) }
                }
            }
            val published = resolver.update(source, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null)
            check(published == 1) { "GIF setup expected one publication, observed $published" }
            fun bytes() = requireNotNull(resolver.openInputStream(source)).use { it.readBytes() }
            val original = bytes()
            fun bar(tone: GifCaptionTone) = GifTimedCaption(UUID.randomUUID().toString(), "", 20, 50,
                kind = GifTimedOverlayKind.COLOR_BAR, initialTone = tone)
            val a = bar(GifCaptionTone.GOLD)
            val b = bar(GifCaptionTone.CYAN)
            val c = bar(GifCaptionTone.WHITE)
            val items = listOf(a, b, c)
            val initial = VideoGifSource.document(context, source).copy(
                timedCaptions = GifTimedCaptions(items, listOf(a.id, b.id, c.id)))
            val moved = initial.copy(timedCaptions = GifTimedCaptions(items, listOf(a.id, c.id, b.id)))
            val document = mutableStateOf(initial)
            val updates = mutableListOf<GifDocument>()
            var host: ComponentActivity? = null
            var scale = 0f
            var pixels = 0f
            mounting = true
            rule.setContent {
                if (mounted.value) {
                    val owner = LocalActivity.current as ComponentActivity
                    val reader = LocalGifPreviewPreparation.current.videoReaderOwner
                    val density = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                        val actual = LocalDensity.current
                        SideEffect {
                            host = owner
                            readerOwner = reader
                            scale = actual.fontScale
                            pixels = actual.density
                        }
                        Box(Modifier.requiredSize(320.dp, 360.dp).testTag("compact-gif-stack")) {
                            VideoGifScreen(document.value, { next ->
                                updates += next
                                document.value = next
                            },
                                { error("Unexpected Back") }, { error("Unexpected switch") }, { error("Replaced GIF") })
                        }
                    }
                }
            }
            fun frame(index: Int) {
                val expected = "GIF preview, frame $index"
                val started = SystemClock.uptimeMillis()
                var first = "no sample"
                var latest = first
                var matched = false
                fun detail(elapsed: Long) =
                    "gif-frame expected one node with [$expected] before 15000ms, first=$first latest=$latest elapsed=${elapsed}ms"
                try {
                    rule.waitUntil(15_000L) {
                        val descriptions = rule.onAllNodesWithTag("gif-frame").fetchSemanticsNodes().map { node ->
                            node.config.getOrNull(SemanticsProperties.ContentDescription)
                        }
                        val label = descriptions.singleOrNull()?.singleOrNull()
                        val status = when {
                            descriptions.isEmpty() -> "absent"
                            descriptions.size > 1 -> "duplicate"
                            label == expected -> "match"
                            label == null || !label.matches(Regex("GIF preview, frame [1-9][0-9]*")) -> "malformed"
                            else -> "wrong frame"
                        }
                        val elapsed = SystemClock.uptimeMillis() - started
                        latest = "$status count=${descriptions.size} labels=$descriptions at ${elapsed}ms"
                        if (first == "no sample") first = latest
                        check(elapsed < 15_000L) { "Expired sample" }
                        matched = label == expected
                        matched
                    }
                } catch (timeout: ComposeTimeoutException) {
                    throw AssertionError("Timeout " + detail(SystemClock.uptimeMillis() - started), timeout)
                } catch (failure: Throwable) {
                    throw AssertionError("Failed " + detail(SystemClock.uptimeMillis() - started), failure)
                }
                val returned = SystemClock.uptimeMillis() - started
                check(matched && returned < 15_000L) { "Rejected return " + detail(returned) }
            }
            frame(1)
            val activity = requireNotNull(rule.runOnIdle { host })
            val viewport = rule.onNodeWithTag("compact-gif-stack").fetchSemanticsNode().boundsInWindow
            assertEquals("Mounted font scale", 2f, scale, 0f)
            assertEquals("Viewport width", 320 * pixels, viewport.width, 1f)
            assertEquals("Viewport height", 360 * pixels, viewport.height, 1f)
            val caption = rule.onNode(hasText("Caption") and hasClickAction())
            caption.performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            caption.assertIsSelected()
            rule.onNodeWithContentDescription("Scrub GIF frames").assertDoesNotExist()

            fun target(index: Int) = "overlay $index, color bar, 0.2–0.5 s"
            fun ready(node: SemanticsNodeInteraction, name: String, enabled: Boolean = true): SemanticsNodeInteraction {
                node.performScrollTo().assertIsDisplayed().assert(hasContentDescription(name))
                if (enabled) node.assertIsEnabled() else node.assertIsNotEnabled()
                rule.waitForIdle()
                assertSame("GIF Activity changed", activity, rule.runOnIdle { host })
                caption.assertIsSelected()
                val action = node.fetchSemanticsNode()
                val area = action.boundsInWindow
                assertTrue("$name minimum 48dp at $pixels observed $area",
                    area.width + 1 >= 48 * pixels && area.height + 1 >= 48 * pixels)
                assertTrue("$name clipped, size=" + action.size + " bounds=" + area + " viewport=" + viewport,
                    area.width + 1 >= action.size.width && area.height + 1 >= action.size.height &&
                        area.left >= viewport.left && area.right <= viewport.right &&
                        area.top >= viewport.top && area.bottom <= viewport.bottom)
                return node
            }
            fun selector(item: GifTimedCaption) = rule.onNodeWithTag("gif-select-overlay-" + item.id)
            fun selection(frontToBack: List<GifTimedCaption>, chosen: GifTimedCaption) {
                for ((i, item) in frontToBack.withIndex()) {
                    val chip = selector(item).assert(hasContentDescription("Select " + target(i + 1)))
                        .assert(hasText("${i + 1}. Color bar · 0.2–0.5 s"))
                    if (item == chosen) chip.assertIsSelected() else chip.assertIsNotSelected()
                }
            }
            fun state(vararg expected: GifDocument) {
                val actual = rule.runOnIdle { updates.toList() }
                assertEquals("GIF publications", expected.size, actual.size)
                assertTrue("Unexpected current GIF", rule.runOnIdle { document.value } == (expected.lastOrNull() ?: initial))
                expected.forEachIndexed { i, doc -> assertTrue("Wrong GIF or sibling payload at $i", doc == actual[i]) }
                assertArrayEquals(original, bytes())
            }
            val order = listOf(c, b, a)
            val forward = rule.onNodeWithTag("gif-move-overlay-forward")
            val back = rule.onNodeWithTag("gif-move-overlay-back")
            val undo = rule.onNodeWithContentDescription("Undo")
            val redo = rule.onNodeWithContentDescription("Redo")
            selection(order, c)
            val blocked = "Move forward, " + target(1)
            nativeWorkspaceControl(activity, ready(forward, blocked, false), blocked, enabled = false)
            forward.performTouchInput { click(center) }
            selection(order, c)
            undo.assertIsNotEnabled()
            state()

            val choose = "Select " + target(2)
            nativeWorkspaceControl(activity, ready(selector(b), choose), choose, true, click = true, selected = false)
            selection(order, b)
            nativeWorkspaceControl(activity, ready(selector(b), choose), choose, true, selected = true)
            val row = hasAnyAncestor(hasTestTag("gif-overlay-row-" + b.id))
            val preview = "Preview " + target(2)
            nativeWorkspaceControl(activity, ready(rule.onNode(hasText("Preview") and row), preview),
                preview, true, click = true)
            frame(2)
            selection(order, b)
            ready(rule.onNode(hasText("Edit") and row), "Edit " + target(2)).performTouchInput { click(center) }
            rule.onNodeWithTag("gif-start-tone-CYAN").performScrollTo().assertIsDisplayed().assertIsSelected()
            rule.onNode(hasText("Cancel") and hasAnyAncestor(isDialog())).performTouchInput { click(center) }
            rule.onNodeWithTag("gif-timed-caption-apply").assertDoesNotExist()
            selection(order, b)
            state()

            val move = "Move forward, " + target(2)
            val stale = requireNotNull(ready(forward, move).fetchSemanticsNode()
                .config.getOrNull(SemanticsActions.OnClick)?.action)
            ready(selector(a), "Select " + target(3)).performTouchInput { click(center) }
            selection(order, a)
            val last = "Move back, " + target(3)
            nativeWorkspaceControl(activity, ready(back, last, false), last, false)
            ready(selector(b), choose).performTouchInput { click(center) }
            selection(order, b)
            rule.runOnIdle { stale() }
            undo.assertIsNotEnabled()
            state()

            ready(forward, move).performTouchInput { click(center) }
            selection(listOf(b, c, a), b)
            state(moved)
            // Reordering can move the selected action to the upper edge of the compact controls.
            // Reveal it from an earlier sibling only in that case. Never invoke the sibling.
            val publishedDocument = rule.runOnIdle { document.value }
            val publishedReader = requireNotNull(rule.runOnIdle { readerOwner })
            val compact = rule.onNodeWithTag("compact-gif-stack").fetchSemanticsNode()
            fun checkPublication() {
                rule.waitForIdle()
                rule.runOnIdle {
                    assertSame("GIF Activity changed during reveal", activity, host)
                    assertSame("GIF reader changed during reveal", publishedReader, readerOwner)
                    assertSame("GIF document changed during reveal", publishedDocument, document.value)
                    assertSame("GIF publication changed during reveal", publishedDocument, updates.single())
                }
                caption.assertIsSelected()
                selection(listOf(b, c, a), b)
                undo.assertIsEnabled()
                redo.assertIsNotEnabled()
                rule.onNodeWithTag("gif-timed-caption-apply").assertDoesNotExist()
                state(moved)
            }
            fun scrollOwner(node: SemanticsNode): SemanticsNode {
                val owners = generateSequence(node.parent) { it.parent }
                    .filter { SemanticsProperties.VerticalScrollAxisRange in it.config }.toList()
                assertEquals("Caption vertical scroll owners", 1, owners.size)
                return owners.single().also {
                    check(SemanticsActions.ScrollBy in it.config) { "Missing Caption scroll action" }
                }
            }
            fun raw(node: SemanticsNode): androidx.compose.ui.geometry.Rect {
                val origin = node.positionInRoot
                return androidx.compose.ui.geometry.Rect(origin.x, origin.y,
                    origin.x + node.size.width, origin.y + node.size.height)
            }
            val disabled = ready(forward, blocked, false)
            val button = disabled.fetchSemanticsNode()
            val controls = scrollOwner(button)
            val clip = controls.boundsInRoot.intersect(compact.boundsInRoot)
            check(clip.height >= button.size.height && clip.height <= viewport.height * .42f + 1f) {
                "Unexpected Caption viewport $clip in $viewport"
            }
            fun sample(revealed: Boolean): Pair<androidx.compose.ui.geometry.Rect, Float> {
                checkPublication()
                val box = rule.onNodeWithTag("compact-gif-stack").fetchSemanticsNode()
                assertEquals("GIF root changed", compact.id, box.id)
                assertEquals("GIF viewport moved", viewport, box.boundsInWindow)
                val node = disabled.assertIsNotEnabled().assert(hasContentDescription(blocked)).fetchSemanticsNode()
                val owner = scrollOwner(node)
                assertEquals("Forward owner changed", controls.id, owner.id)
                assertEquals("Caption viewport changed", clip, owner.boundsInRoot.intersect(box.boundsInRoot))
                assertEquals("Moved Forward replaced", button.id, node.id)
                assertEquals("Moved Forward resized", button.size, node.size)
                val bounds = raw(node)
                val range = owner.config[SemanticsProperties.VerticalScrollAxisRange]
                val offset = range.value()
                check(!range.reverseScrolling && offset in 0f..range.maxValue()) { "Invalid Caption offset $offset" }
                if (revealed) {
                    check(bounds.intersect(clip) == bounds && bounds == node.boundsInRoot) {
                        "Forward raw=$bounds visible=${node.boundsInRoot} clip=$clip offset=$offset"
                    }
                }
                return bounds to offset
            }
            val (before, startOffset) = sample(revealed = true)
            if (before.top <= clip.top + 1f) {
                val anchor = rule.onNodeWithTag("gif-add-timed-caption")
                val add = anchor.assert(hasText("Add timed caption")).assertIsEnabled().fetchSemanticsNode()
                val first = rule.onNodeWithTag("gif-overlay-row-" + b.id).fetchSemanticsNode()
                assertEquals(controls.id, scrollOwner(add).id)
                assertEquals(controls.id, scrollOwner(first).id)
                check(raw(add).bottom <= raw(first).top && raw(first).bottom <= before.top &&
                    raw(add).bottom < clip.top) {
                    "Unexpected overlay order add=${raw(add)} first=${raw(first)} forward=$before clip=$clip"
                }
                anchor.performScrollTo().assertIsDisplayed().assertIsEnabled()
                val (away, anchorOffset) = sample(revealed = false)
                val visibleAdd = anchor.fetchSemanticsNode()
                val anchorBounds = raw(visibleAdd)
                assertEquals("Caption anchor changed", add.id, visibleAdd.id)
                assertEquals(controls.id, scrollOwner(visibleAdd).id)
                check(anchorBounds.intersect(clip) == anchorBounds && anchorBounds == visibleAdd.boundsInRoot &&
                    anchorOffset < startOffset && away.bottom > clip.bottom + 1f &&
                    kotlin.math.abs(away.top - before.top - (startOffset - anchorOffset)) <= 1f) {
                    "Caption reveal failed add=$anchorBounds clip=$clip forward=$before→$away scroll=$startOffset→$anchorOffset"
                }
                ready(disabled, blocked, false)
                val (after, endOffset) = sample(revealed = true)
                check(endOffset > anchorOffset && endOffset < startOffset && after.top > clip.top + 1f &&
                    after.top > before.top + 1f &&
                    kotlin.math.abs(after.top - before.top - (startOffset - endOffset)) <= 1f) {
                    "Forward reveal failed clip=$clip action=$before→$away→$after scroll=$startOffset→$anchorOffset→$endOffset"
                }
            }
            nativeWorkspaceControl(activity, disabled, blocked, false)
            checkPublication()
            undo.assertIsEnabled().performTouchInput { click(center) }
            selection(order, b)
            undo.assertIsNotEnabled()
            redo.assertIsEnabled()
            state(moved, initial)
            nativeWorkspaceControl(activity, ready(forward, move), move, true, click = true)
            selection(listOf(b, c, a), b)
            redo.assertIsNotEnabled()
            state(moved, initial, moved)
            val restore = "Move back, " + target(1)
            nativeWorkspaceControl(activity, ready(back, restore), restore, true, click = true)
            selection(order, b)
            state(moved, initial, moved, initial)
        }
    }

    @Test fun editableOverlayStackRetainsIndependentColorBarsAndSavesTheReopenedDecodedOrder() {
        val suffix = UUID.randomUUID().toString()
        val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
        val source = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            "gz-overlay-stack-source-$suffix.gif", "image/gif") { out ->
            val fixture = GifDocument(frames = colors.indices.map { "content://photo/$it" },
                delayMs = 200, size = GifSize.SMALL, forever = false)
            GifEncoder.write(out, fixture) { index ->
                Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(colors[index]) }
            }
        }
        val sentinel = byteArrayOf(17, 33, 49)
        val destination = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            "gz-overlay-stack-output-$suffix.gif", "image/gif") { it.write(sentinel) }
        val name = "Overlay stack " + suffix.take(12)
        val journal = PendingExportJournal(context.filesDir)
        fun bytes(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
        fun tab(label: String) {
            val action = hasText(label, substring = false) and isEnabled() and hasClickAction()
            rule.waitUntil(15_000) { rule.onAllNodes(action).fetchSemanticsNodes().isNotEmpty() }
            rule.onNode(action).performScrollTo().performClick()
        }

        fun retainedClick(node: SemanticsNodeInteraction): () -> Boolean = requireNotNull(
            node.fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)?.action
        )

        fun stage(expected: GifDocument): Pair<ByteArray, Long> {
            tab("Output colors")
            rule.onNodeWithText("Preview encoded GIF", substring = false)
                .performScrollTo().assertIsEnabled().performClick()
            // The animation and the action must both appear within this one preview budget.
            val previewDeadline = SystemClock.uptimeMillis() + 25_000
            rule.waitUntil(25_000) { visibleDialogBounds("Encoded GIF animation") != null }
            assertArrayEquals(sentinel, bytes(destination))
            val request = requireNotNull(journal.read(ExportWorkspace.GIF))
            assertEquals(expected, PendingGifRecipe.decode(request.recipe)?.document)
            return File(context.cacheDir, "gz-gif-export/${request.stageKey}.gif").readBytes() to previewDeadline
        }

        fun verifyDecoded(bytes: ByteArray, goldInFront: Boolean) {
            val metadata = GifSourceMetadata.read(bytes.inputStream(), "content://test/overlay-stack")
            assertEquals(listOf(100, 50, 50, 50, 50, 100, 100, 50, 50), GifVideoMath.frameDelaysMs(metadata))
            val movie = requireNotNull(Movie.decodeByteArray(bytes, 0, bytes.size))
            assertEquals(600, movie.duration())
            val frame = Bitmap.createBitmap(movie.width(), movie.height(), Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(frame)
            val cyan = GifCaptionTone.CYAN.color
            val gold = GifCaptionTone.GOLD.color
            try {
                fun sample(at: Int, top: Int, center: Int, bottom: Int = center) {
                    frame.eraseColor(Color.TRANSPARENT)
                    movie.setTime(at)
                    movie.draw(canvas, 0f, 0f)
                    val x = (frame.width * .16f).toInt()
                    for ((height, want) in listOf(.16f to top, .5f to center, .84f to bottom)) {
                        val actual = frame.getPixel(x, (frame.height * height).toInt())
                        assertTrue("At ${at}ms, y=$height expected 0x${want.toUInt().toString(16)}, " +
                            "decoded 0x${actual.toUInt().toString(16)}",
                            kotlin.math.abs(Color.red(actual) - Color.red(want)) <= 24 &&
                            kotlin.math.abs(Color.green(actual) - Color.green(want)) <= 24 &&
                            kotlin.math.abs(Color.blue(actual) - Color.blue(want)) <= 24)
                    }
                }
                sample(50, Color.RED, Color.RED)
                sample(125, Color.WHITE, Color.RED)
                sample(175, cyan, Color.RED)
                sample(225, if (goldInFront) Color.WHITE else cyan, Color.GREEN)
                sample(275, if (goldInFront) gold else cyan, Color.GREEN)
                sample(350, gold, Color.GREEN, cyan)
                sample(425, gold, Color.BLUE, cyan)
                sample(525, Color.BLUE, Color.BLUE, cyan)
                sample(575, Color.BLUE, Color.BLUE)
            } finally {
                frame.recycle()
            }
        }

        try {
            val sourceBytes = bytes(source)
            val back = GifTimedCaption(UUID.randomUUID().toString(), "Hi", 0, 40, GifCaptionPlacement.TOP)
            val front = GifTimedCaption(UUID.randomUUID().toString(), "Hi", 10, 40, GifCaptionPlacement.TOP,
                frontTextLayer = true)
            val goldKey = GifCaptionAppearanceKey(5, GifCaptionPlacement.TOP, GifCaptionTone.GOLD)
            val firstBar = GifTimedCaption(UUID.randomUUID().toString(), "", 20, 50, GifCaptionPlacement.TOP,
                GifCaptionAppearanceKeys(listOf(goldKey)), GifTimedOverlayKind.COLOR_BAR, aboveCaption = true)
            val legacy = GifTimedCaptions(listOf(back, front, firstBar))
            val initial = VideoGifSource.document(context, source).copy(timedCaptions = legacy)
            val oldWire = GifStore.encode(initial)
            assertEquals(19, JSONObject(oldWire).getInt("version"))
            assertEquals(oldWire, GifStore.encode(requireNotNull(GifStore.decode(oldWire))))

            fun parts(track: GifTimedCaptions): List<GifCaptionSchedule.Part> {
                val delays = listOf(200, 200, 200)
                val schedule = GifCaptionSchedule(delays, track)
                return delays.indices.flatMap(schedule::periodParts).map { part ->
                    val layers = part.appearance?.layers?.map { appearance ->
                        appearance.copy(caption = appearance.caption.copy(aboveCaption = false, frontTextLayer = false))
                    }
                    part.copy(appearance = layers?.let(::GifCaptionStack))
                }
            }
            val behind = GifTimedCaptions(listOf(back, front, firstBar.copy(aboveCaption = false)))
            assertEquals(listOf(firstBar.id, back.id, front.id), behind.enableStack().stackOrder)
            assertEquals(parts(behind), parts(behind.enableStack()))

            var latest = initial
            var publishes = 0
            show(initial, destination) {
                latest = it
                publishes++
            }
            waitFrame(1)
            tab("Caption")
            rule.onNodeWithTag("gif-enable-overlay-stack").performScrollTo().assertIsEnabled().performClick()
            val adopted = requireNotNull(rule.runOnIdle { latest.timedCaptions })
            assertEquals(listOf(back.id, front.id, firstBar.id), adopted.stackOrder)
            assertEquals(parts(legacy), parts(adopted))

            val addBar = rule.onNodeWithTag("gif-add-timed-color-bar")
            val applyBar = rule.onNodeWithTag("gif-timed-caption-apply")
            addBar.performScrollTo().assertIsEnabled().performClick()
            val oldApply = retainedClick(applyBar.assertIsEnabled())
            val cancelDraft = retainedClick(rule.onNode(hasText("Cancel", substring = false) and hasAnyAncestor(isDialog())))
            rule.runOnIdle {
                cancelDraft()
                oldApply()
                assertEquals(adopted, latest.timedCaptions)
            }
            addBar.performScrollTo().assertIsEnabled().performClick()
            rule.runOnIdle {
                oldApply()
                assertEquals(adopted, latest.timedCaptions)
            }
            applyBar.assertIsDisplayed()
            rule.onNodeWithTag("gif-timed-caption-start").performTextReplacement("0.10")
            rule.onNodeWithTag("gif-timed-caption-end").performTextReplacement("0.55")
            rule.onNode(hasText("Top", substring = false) and hasAnyAncestor(isDialog()))
                .performScrollTo().performClick()
            for ((index, time) in listOf("0.05", "0.20").withIndex()) {
                rule.onNodeWithTag("gif-add-caption-appearance-key").performScrollTo().assertIsEnabled().performClick()
                rule.onNodeWithTag("gif-appearance-key-time-$index").performScrollTo().performTextReplacement(time)
                rule.onNodeWithTag("gif-key-tone-$index-CYAN").performScrollTo().performClick()
            }
            rule.onNodeWithTag("gif-key-1-BOTTOM").performScrollTo().performTouchInput { click() }
            rule.onNodeWithTag("gif-add-caption-appearance-key").performScrollTo().assertIsEnabled().performClick()
            rule.onNodeWithTag("gif-key-tone-2-CYAN").performScrollTo().assertIsSelected()
            applyBar.assertIsEnabled().performClick()
            val authored = rule.runOnIdle { latest }
            val authoredTrack = requireNotNull(authored.timedCaptions)
            val secondBar = authoredTrack.items.single { cue -> adopted.items.none { it.id == cue.id } }
            val secondKeys = GifCaptionAppearanceKeys(listOf(
                GifCaptionAppearanceKey(5, GifCaptionPlacement.TOP, GifCaptionTone.CYAN),
                GifCaptionAppearanceKey(20, GifCaptionPlacement.BOTTOM, GifCaptionTone.CYAN),
                GifCaptionAppearanceKey(43, GifCaptionPlacement.BOTTOM, GifCaptionTone.CYAN)
            ))
            assertEquals(GifTimedCaption(secondBar.id, "", 10, 55, GifCaptionPlacement.TOP,
                secondKeys, GifTimedOverlayKind.COLOR_BAR), secondBar)
            assertEquals(adopted.items, authoredTrack.items.filterNot { it.id == secondBar.id })
            assertEquals(listOf(back.id, front.id, firstBar.id, secondBar.id), authoredTrack.stackOrder)

            fun namedAction(description: String, text: String, ancestor: String): SemanticsNodeInteraction =
                rule.onNode(hasContentDescription(description, substring = false) and
                    hasAnyAncestor(hasTestTag(ancestor)))
                    .assert(hasText(text, substring = false)).assert(hasClickAction()).assertIsEnabled()

            fun assertOverlayName(id: String, target: String, displayed: Boolean = false) {
                val preview = namedAction("Preview $target", "Preview", "gif-overlay-row-$id")
                val edit = namedAction("Edit $target", "Edit", "gif-overlay-row-$id")
                    .assert(hasTestTag("gif-edit-timed-overlay-$id"))
                if (displayed) {
                    preview.performScrollTo().assertIsDisplayed()
                    edit.performScrollTo().assertIsDisplayed()
                }
            }
            assertOverlayName(secondBar.id, "overlay 1, color bar, 0.1–0.55 s", displayed = true)
            assertOverlayName(firstBar.id, "overlay 2, color bar, 0.2–0.5 s", displayed = true)
            assertOverlayName(front.id, "overlay 3, caption Hi, 0.1–0.4 s", displayed = true)
            assertOverlayName(back.id, "overlay 4, caption Hi, 0–0.4 s", displayed = true)
            val beforeInspections = rule.runOnIdle { publishes }
            fun inspectNamedKey(id: String, target: String, at: String, frameIndex: Int,
                baseColor: Int, originalStart: String
            ) {
                namedAction("Preview key 1 for $target, at $at s", "Preview key 1", "gif-overlay-keys-$id")
                    .assert(hasTestTag("gif-preview-appearance-key-0"))
                    .performScrollTo().assertIsDisplayed().performTouchInput { click(center) }
                waitFrame(frameIndex)
                rule.waitUntil(15_000) {
                    val image = rule.onNodeWithTag("gif-frame").captureToImage().asAndroidBitmap()
                    try {
                        val pixel = image.getPixel(image.width / 2, image.height / 2)
                        kotlin.math.abs(Color.red(pixel) - Color.red(baseColor)) <= 24 &&
                            kotlin.math.abs(Color.green(pixel) - Color.green(baseColor)) <= 24 &&
                            kotlin.math.abs(Color.blue(pixel) - Color.blue(baseColor)) <= 24
                    } finally { image.recycle() }
                }
                namedAction("Edit $target", "Edit", "gif-overlay-row-$id")
                    .assert(hasTestTag("gif-edit-timed-overlay-$id"))
                    .performScrollTo().assertIsDisplayed().performTouchInput { click(center) }
                val startField = rule.onNodeWithTag("gif-timed-caption-start")
                assertEquals(originalStart, startField.fetchSemanticsNode()
                    .config[SemanticsProperties.EditableText].text)
                val useFrame = hasText("Use frame start", substring = false) and isEnabled() and
                    hasAnyAncestor(isDialog())
                rule.waitUntil(15_000) { rule.onAllNodes(useFrame).fetchSemanticsNodes().isNotEmpty() }
                rule.onNode(useFrame).performScrollTo().assertIsDisplayed().performTouchInput { click(center) }
                assertEquals(at, startField.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                rule.onNode(hasText("Cancel", substring = false) and hasAnyAncestor(isDialog()))
                    .assertIsDisplayed().performTouchInput { click(center) }
                rule.runOnIdle {
                    assertEquals(authored, latest)
                    assertEquals(beforeInspections, publishes)
                }
            }
            inspectNamedKey(firstBar.id, "overlay 2, color bar, 0.2–0.5 s",
                "0.25", 2, Color.GREEN, "0.2")
            inspectNamedKey(secondBar.id, "overlay 1, color bar, 0.1–0.55 s",
                "0.15", 1, Color.RED, "0.1")

            val firstBarRow = rule.onNodeWithTag("gif-select-overlay-${firstBar.id}")
            val secondBarRow = rule.onNodeWithTag("gif-select-overlay-${secondBar.id}")
            val moveForward = rule.onNodeWithTag("gif-move-overlay-forward")
            firstBarRow.performScrollTo().assertIsEnabled().performClick()
            val firstMove = retainedClick(moveForward.performScrollTo().assertIsEnabled())
            val selectSecondBar = retainedClick(secondBarRow)
            val selectFirstBar = retainedClick(firstBarRow)
            rule.runOnIdle {
                selectSecondBar()
                firstMove()
                assertEquals(authored, latest)
                selectFirstBar()
                firstMove()
                assertEquals(authored, latest)
            }

            val leaveDeckMove = retainedClick(moveForward.performScrollTo().assertIsEnabled())
            val outputTab = hasText("Output colors", substring = false) and isEnabled() and hasClickAction()
            val leaveCaption = retainedClick(rule.onNode(outputTab).performScrollTo())
            rule.runOnIdle {
                leaveCaption()
                leaveDeckMove()
                assertEquals(authored, latest)
            }
            val (beforeMove, closeDeadline) = stage(authored)
            verifyDecoded(beforeMove, goldInFront = false)
            tapDialogAction("Close preview", closeDeadline)
            rule.waitUntil(15_000) { journal.read(ExportWorkspace.GIF) == null }
            tab("Caption")
            firstBarRow.performScrollTo().assertIsEnabled().performClick()
            rule.runOnIdle {
                leaveDeckMove()
                assertEquals(authored, latest)
            }
            moveForward.performScrollTo().assertIsEnabled().performClick()
            val reorderedTrack = GifTimedCaptions(authoredTrack.items, listOf(back.id, front.id, secondBar.id, firstBar.id))
            val reordered = authored.copy(timedCaptions = reorderedTrack)
            assertEquals(reordered, rule.runOnIdle { latest })
            assertOverlayName(firstBar.id, "overlay 1, color bar, 0.2–0.5 s")
            assertOverlayName(secondBar.id, "overlay 2, color bar, 0.1–0.55 s")
            namedAction("Preview key 1 for overlay 1, color bar, 0.2–0.5 s, at 0.25 s",
                "Preview key 1", "gif-overlay-keys-${firstBar.id}")
                .assert(hasTestTag("gif-preview-appearance-key-0"))
            namedAction("Preview key 1 for overlay 2, color bar, 0.1–0.55 s, at 0.15 s",
                "Preview key 1", "gif-overlay-keys-${secondBar.id}")
                .assert(hasTestTag("gif-preview-appearance-key-0"))
            rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
            assertEquals(authored, rule.runOnIdle { latest })
            rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
            assertEquals(reordered, rule.runOnIdle { latest })

            val wire = GifStore.encode(reordered)
            assertEquals(20, JSONObject(wire).getInt("version"))
            assertEquals(reordered, GifStore.decode(wire))
            assertEquals(reordered, GifStore.decodeRecovery(GifStore.encodeRecovery(reordered)))
            assertEquals(wire, GifStore.encode(requireNotNull(GifStore.decode(wire))))
            assertEquals(oldWire, GifStore.encode(initial))
            assertNull(GifStore.decode(JSONObject(wire).put("version", 19).toString()))
            assertNull(GifStore.decode(JSONObject(wire).apply { remove("timedOverlayOrder") }.toString()))
            assertNull(GifStore.decode(JSONObject(wire).apply {
                getJSONArray("timedOverlayOrder").put(0, firstBar.id)
            }.toString()))
            assertNull(GifStore.decode(JSONObject(wire).apply {
                val keys = getJSONArray("timedCaptions").getJSONObject(reorderedTrack.items.indexOf(secondBar))
                    .getJSONArray("appearanceKeys")
                keys.getJSONObject(1).put("offset", secondKeys.items[0].offset)
            }.toString()))

            rule.onNodeWithText("Options", substring = false).performClick()
            rule.onNodeWithText("Save project as…", substring = false).performClick()
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsEnabled().performClick()
            rule.waitUntil(15_000) { GifStore.loadNamed(context, name)?.content == reordered }
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Project saved", substring = false).fetchSemanticsNodes().isNotEmpty()
            }

            val beforeOpen = rule.runOnIdle { publishes }
            rule.onNodeWithText("Options", substring = false).performClick()
            rule.onNodeWithText("Open project…", substring = false).performClick()
            rule.onNode(hasText(name, substring = false) and hasAnyAncestor(isDialog()))
                .performScrollTo().assertIsEnabled().performClick()
            rule.waitUntil(15_000) { rule.runOnIdle { publishes > beforeOpen && latest == reordered } }
            waitFrame(1)
            tab("Caption")
            rule.onNodeWithTag("gif-select-overlay-${firstBar.id}").performScrollTo().assertIsDisplayed()
            assertOverlayName(firstBar.id, "overlay 1, color bar, 0.2–0.5 s")
            assertOverlayName(secondBar.id, "overlay 2, color bar, 0.1–0.55 s")
            assertOverlayName(front.id, "overlay 3, caption Hi, 0.1–0.4 s")
            assertOverlayName(back.id, "overlay 4, caption Hi, 0–0.4 s")

            val (staged, saveDeadline) = stage(reordered)
            verifyDecoded(staged, goldInFront = true)
            tapDialogAction("Save this GIF", saveDeadline)
            rule.waitUntil(25_000) { rule.onAllNodesWithText("Edit saved GIF").fetchSemanticsNodes().isNotEmpty() }
            assertArrayEquals(staged, bytes(destination))
            assertArrayEquals(sourceBytes, bytes(source))
        } finally {
            journal.read(ExportWorkspace.GIF)?.takeIf {
                PendingGifRecipe.decode(it.recipe)?.document?.video?.uri == source.toString()
            }?.let { journal.discard(it) }
            GifStore.deleteProject(context, name)
            resolver.delete(destination, null, null)
            resolver.delete(source, null, null)
        }
    }

    @Test fun sizedTimedBarKeepsItsKeyedGeometryThroughNamedReopenAndEncodedSave() {
        val root = File(context.filesDir, "collage-package-sources-v1")
        check(root.mkdirs() || root.isDirectory)
        val fixture = Files.createTempDirectory(root.toPath(), "gif-sized-bar-").toFile()
        fun uri(file: File) = FileProvider.getUriForFile(context, context.packageName + ".nativework", file)
        val sourceFile = File(fixture, "source.gif")
        val source = uri(sourceFile)
        val sentinel = byteArrayOf(11, 29, 47)
        val destination = File(fixture, "destination.gif").apply { writeBytes(sentinel) }
        val name = "Sized bar " + UUID.randomUUID().toString().take(12)
        val journal = PendingExportJournal(context.filesDir)
        fun tab(label: String) {
            val action = hasText(label, substring = false) and isEnabled() and hasClickAction()
            rule.waitUntil(15_000) { rule.onAllNodes(action).fetchSemanticsNodes().isNotEmpty() }
            rule.onNode(action).performScrollTo().performClick()
        }

        try {
            val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
            sourceFile.outputStream().use { out ->
                val recipe = GifDocument(frames = colors.indices.map { "content://fixture/photo/$it" },
                    delayMs = 200, size = GifSize.SMALL, forever = false)
                GifEncoder.write(out, recipe) { index ->
                    Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(colors[index]) }
                }
            }
            val originalBytes = sourceFile.readBytes()
            val bar = GifTimedCaption(UUID.randomUUID().toString(), "", 10, 50,
                GifCaptionPlacement.BOTTOM, GifCaptionAppearanceKeys(listOf(
                    GifCaptionAppearanceKey(20, GifCaptionPlacement.TOP, GifCaptionTone.CYAN)
                )), GifTimedOverlayKind.COLOR_BAR)
            val initial = VideoGifSource.document(context, source).copy(timedCaptions = GifTimedCaptions(listOf(bar)))
            val legacyWire = GifStore.encode(initial)
            assertEquals(16, JSONObject(legacyWire).getInt("version"))
            assertEquals(legacyWire, GifStore.encode(requireNotNull(GifStore.decode(legacyWire))))

            var latest = initial
            var publishes = 0
            show(initial, uri(destination)) { latest = it; publishes++ }
            waitFrame(1)
            tab("Caption")
            val edit = rule.onNodeWithTag("gif-edit-timed-overlay-${bar.id}")
            edit.performScrollTo().assertIsEnabled().performClick()
            val width = rule.onNodeWithTag("gif-bar-width")
            val height = rule.onNodeWithTag("gif-bar-height")
            val apply = rule.onNodeWithTag("gif-timed-caption-apply")
            width.performScrollTo().performTextReplacement("100")
            apply.assertIsNotEnabled()
            width.performTextReplacement("34")
            height.performScrollTo().performTextReplacement("24")
            apply.assertIsEnabled().performClick()

            val resizedBar = bar.copy(colorBarSize = GifColorBarSize(34, 24))
            val sized = initial.copy(timedCaptions = GifTimedCaptions(listOf(resizedBar)))
            assertEquals(sized, rule.runOnIdle { latest })
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            assertEquals(initial, rule.runOnIdle { latest })
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            assertEquals(sized, rule.runOnIdle { latest })

            val wire = GifStore.encode(sized)
            assertEquals(21, JSONObject(wire).getInt("version"))
            assertEquals(sized, GifStore.decode(wire))
            assertEquals(sized, GifStore.decodeRecovery(GifStore.encodeRecovery(sized)))
            val stacked = sized.copy(timedCaptions = requireNotNull(sized.timedCaptions).enableStack())
            assertEquals(stacked, GifStore.decode(GifStore.encode(stacked)))
            assertNull(GifStore.decode(JSONObject(wire).put("version", 20).toString()))
            assertNull(GifStore.decode(JSONObject(wire).apply {
                getJSONArray("timedCaptions").getJSONObject(0).getJSONObject("colorBarSize").put("width", 99)
            }.toString()))
            assertNull(GifStore.decode(JSONObject(wire).apply {
                getJSONArray("timedCaptions").getJSONObject(0).put("colorBarSize",
                    JSONObject().put("width", 75).put("height", 9))
            }.toString()))
            assertEquals(legacyWire, GifStore.encode(initial))

            rule.onNodeWithTag("gif-enable-overlay-stack").performScrollTo().assertIsEnabled().performClick()
            assertEquals(stacked, rule.runOnIdle { latest })
            edit.performScrollTo().assertIsEnabled().performClick()
            rule.onNodeWithTag("gif-duplicate-timed-overlay").performScrollTo()
                .assertIsEnabled().performTouchInput { click(center) }
            assertEquals(stacked, rule.runOnIdle { latest })
            assertEquals("34", width.performScrollTo().fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            assertEquals("24", height.performScrollTo().fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            rule.onNodeWithTag("gif-timed-caption-start").performScrollTo().performTextReplacement("0.20")
            rule.onNodeWithTag("gif-timed-caption-end").performTextReplacement("0.60")
            width.performScrollTo().performTextReplacement("20")
            height.performScrollTo().performTextReplacement("12")
            apply.assertIsEnabled().performClick()
            val layered = rule.runOnIdle { latest }
            val layeredTrack = requireNotNull(layered.timedCaptions)
            val duplicate = layeredTrack.items.single { it.id != bar.id }
            assertEquals(resizedBar, layeredTrack.items.single { it.id == bar.id })
            assertEquals(resizedBar.copy(id = duplicate.id, start = 20, end = 60,
                colorBarSize = GifColorBarSize(20, 12)), duplicate)
            assertEquals(listOf(resizedBar.id, duplicate.id), layeredTrack.stackOrder)
            assertEquals(layered, GifStore.decode(GifStore.encode(layered)))

            rule.onNodeWithText("Options", substring = false).performClick()
            rule.onNodeWithText("Save project as…", substring = false).performClick()
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsEnabled().performClick()
            rule.waitUntil(15_000) {
                GifStore.loadNamed(context, name)?.content == layered &&
                    rule.onAllNodesWithText("Project saved", substring = false).fetchSemanticsNodes().isNotEmpty()
            }
            val beforeOpen = rule.runOnIdle { publishes }
            rule.onNodeWithText("Options", substring = false).performClick()
            rule.onNodeWithText("Open project…", substring = false).performClick()
            rule.onNode(hasText(name, substring = false) and hasAnyAncestor(isDialog()))
                .performScrollTo().assertIsEnabled().performClick()
            rule.waitUntil(15_000) { rule.runOnIdle { publishes > beforeOpen && latest == layered } }
            waitFrame(1)

            tab("Output colors")
            rule.onNodeWithText("Preview encoded GIF", substring = false)
                .performScrollTo().assertIsEnabled().performClick()
            rule.waitUntil(25_000) { visibleDialogBounds("Encoded GIF animation") != null }
            assertArrayEquals(sentinel, destination.readBytes())
            val request = requireNotNull(journal.read(ExportWorkspace.GIF))
            assertEquals(layered, PendingGifRecipe.decode(request.recipe)?.document)
            val staged = File(context.cacheDir, "gz-gif-export/${request.stageKey}.gif").readBytes()
            val timing = GifSourceMetadata.read(staged.inputStream(), "content://fixture/sized-bar")
            assertEquals(GifMath.dimensions(initial), timing.width to timing.height)
            assertEquals(List(6) { 100 }, GifVideoMath.frameDelaysMs(timing))
            val movie = requireNotNull(Movie.decodeByteArray(staged, 0, staged.size))
            assertEquals(600, movie.duration())
            val frame = Bitmap.createBitmap(movie.width(), movie.height(), Bitmap.Config.ARGB_8888)
            try {
                val canvas = android.graphics.Canvas(frame)
                fun draw(at: Int) {
                    frame.eraseColor(Color.TRANSPARENT)
                    movie.setTime(at)
                    movie.draw(canvas, 0f, 0f)
                }
                fun matches(actual: Int, expected: Int): Boolean = Color.alpha(actual) == 255 &&
                    kotlin.math.abs(Color.red(actual) - Color.red(expected)) <= 24 &&
                    kotlin.math.abs(Color.green(actual) - Color.green(expected)) <= 24 &&
                    kotlin.math.abs(Color.blue(actual) - Color.blue(expected)) <= 24
                fun pixel(at: Int, x: Float, y: Float, expected: Int) {
                    draw(at)
                    val actual = frame.getPixel((frame.width * x).toInt(), (frame.height * y).toInt())
                    assertTrue("Decoded pixel at ${at}ms ($x, $y): ${actual.toUInt().toString(16)}",
                        matches(actual, expected))
                }
                fun assertSpan(pixels: List<Int>, startPercent: Int, endPercent: Int,
                               length: Int, label: String) {
                    val first = (0 until length).first { (2 * it + 1) * 50 >= startPercent * length }
                    val last = (0 until length).last { (2 * it + 1) * 50 < endPercent * length }
                    assertTrue("$label missing expected interior", pixels.isNotEmpty())
                    assertEquals("$label contains holes", (pixels.first()..pixels.last()).toList(), pixels)
                    assertTrue("$label start expected $first, got ${pixels.first()}",
                        kotlin.math.abs(pixels.first() - first) <= 1)
                    assertTrue("$label end expected $last, got ${pixels.last()}",
                        kotlin.math.abs(pixels.last() - last) <= 1)
                }
                fun bounds(at: Int, centerPercent: Int, upper: Int, lower: Int, expected: Int) {
                    draw(at)
                    val y = frame.height * centerPercent / 100
                    val x = frame.width / 2
                    assertSpan((0 until frame.width).filter { matches(frame.getPixel(it, y), expected) },
                        33, 67, frame.width, "Horizontal span at ${at}ms")
                    assertSpan((0 until frame.height).filter { matches(frame.getPixel(x, it), expected) },
                        upper, lower, frame.height, "Vertical span at ${at}ms")
                }
                pixel(50, .40f, .76f, Color.RED)
                pixel(150, .40f, .76f, Color.WHITE)
                pixel(150, .20f, .84f, Color.RED)
                pixel(350, .40f, .24f, GifCaptionTone.CYAN.color)
                pixel(350, .20f, .16f, Color.GREEN)
                pixel(350, .40f, .30f, Color.GREEN)
                pixel(350, .50f, .84f, Color.WHITE)
                pixel(550, .50f, .16f, GifCaptionTone.CYAN.color)
                pixel(550, .35f, .16f, Color.BLUE)
                pixel(550, .40f, .24f, Color.BLUE)
                bounds(150, 84, 72, 96, Color.WHITE)
                bounds(350, 16, 4, 28, GifCaptionTone.CYAN.color)
            } finally {
                frame.recycle()
            }
            tapDialogAction("Save this GIF")
            rule.waitUntil(25_000) { rule.onAllNodesWithText("Edit saved GIF").fetchSemanticsNodes().isNotEmpty() }
            assertArrayEquals(staged, destination.readBytes())
            assertArrayEquals(originalBytes, sourceFile.readBytes())
        } finally {
            journal.read(ExportWorkspace.GIF)?.takeIf {
                PendingGifRecipe.decode(it.recipe)?.document?.video?.uri == source.toString()
            }?.let { journal.discard(it) }
            GifStore.deleteProject(context, name)
            fixture.deleteRecursively()
        }
    }

    @Test fun keyedBarSizePreviewsAndExportsHeldDimensionsAndAnExplicitDefault() {
        val root = File(context.filesDir, "collage-package-sources-v1")
        check(root.mkdirs() || root.isDirectory)
        val fixture = Files.createTempDirectory(root.toPath(), "gif-keyed-size-").toFile()
        fun uri(file: File) = FileProvider.getUriForFile(context, context.packageName + ".nativework", file)
        val sourceFile = File(fixture, "source.gif")
        val source = uri(sourceFile)
        val sentinel = byteArrayOf(11, 29, 47)
        val destination = File(fixture, "destination.gif").apply { writeBytes(sentinel) }
        val name = "Keyed bar " + UUID.randomUUID().toString().take(12)
        val journal = PendingExportJournal(context.filesDir)
        fun tab(label: String) {
            val action = hasText(label, substring = false) and isEnabled() and hasClickAction()
            rule.waitUntil(15_000) { rule.onAllNodes(action).fetchSemanticsNodes().isNotEmpty() }
            rule.onNode(action).performScrollTo().performClick()
        }

        try {
            val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
            sourceFile.outputStream().use { out ->
                val recipe = GifDocument(frames = colors.indices.map { "content://fixture/photo/$it" },
                    delayMs = 200, size = GifSize.SMALL, forever = false)
                GifEncoder.write(out, recipe) { index ->
                    Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(colors[index]) }
                }
            }
            val originalBytes = sourceFile.readBytes()
            val first = GifCaptionAppearanceKey(20, GifCaptionPlacement.TOP, GifCaptionTone.CYAN)
            val second = GifCaptionAppearanceKey(40, GifCaptionPlacement.TOP, GifCaptionTone.GOLD)
            val bar = GifTimedCaption(UUID.randomUUID().toString(), "", 0, 60, GifCaptionPlacement.BOTTOM,
                GifCaptionAppearanceKeys(listOf(first, second)), GifTimedOverlayKind.COLOR_BAR,
                colorBarSize = GifColorBarSize(34, 24))
            val initial = VideoGifSource.document(context, source).copy(timedCaptions = GifTimedCaptions(listOf(bar)))
            val finalBar = bar.copy(appearanceKeys = GifCaptionAppearanceKeys(listOf(
                first.copy(colorBarSize = GifColorBarSize(60, 16)),
                second.copy(colorBarSize = GifColorBarSize(75, 9))
            )))
            val sizeOnly = initial.copy(timedCaptions = GifTimedCaptions(listOf(finalBar)))

            var latest = initial
            var publications = 0
            show(initial, uri(destination)) { latest = it; publications++ }
            waitFrame(1)
            tab("Caption")
            rule.onNodeWithTag("gif-edit-timed-overlay-${bar.id}").performScrollTo().assertIsEnabled().performClick()
            val apply = rule.onNodeWithTag("gif-timed-caption-apply")
            fun sizeField(index: Int, field: String, value: String) {
                rule.onNodeWithTag("gif-key-bar-$field-$index").performScrollTo().performTextReplacement(value)
            }
            rule.onAllNodesWithText("Leave both dimensions blank to keep the size, or enter both.", substring = false)
                .onFirst().performScrollTo().assertIsDisplayed()
            sizeField(0, "width", "60")
            apply.assertIsNotEnabled()
            rule.onNodeWithText("Enter both dimensions. Width 5–95%, height 4–30%.", substring = false)
                .performScrollTo().assertIsDisplayed()
            sizeField(0, "height", "16")
            sizeField(1, "width", "75")
            sizeField(1, "height", "9")
            apply.assertIsEnabled().performClick()
            assertEquals(sizeOnly, rule.runOnIdle { latest })
            rule.onNodeWithTag("gif-preview-appearance-key-0").performScrollTo().assertIsEnabled().performClick()
            waitFrame(2)
            rule.onNodeWithTag("gif-preview-appearance-key-1").performScrollTo().assertIsEnabled().performClick()
            waitFrame(3)

            val wire = GifStore.encode(sizeOnly)
            assertEquals(23, JSONObject(wire).getInt("version"))
            assertEquals(sizeOnly, GifStore.decode(wire))
            assertEquals(sizeOnly, GifStore.decodeRecovery(GifStore.encodeRecovery(sizeOnly)))
            assertNull(GifStore.decode(JSONObject(wire).put("version", 22).toString()))
            assertNull(GifStore.decode(JSONObject(GifStore.encode(initial)).put("version", 23).toString()))
            val grayscale = sizeOnly.copy(encodingPalette = GifEncodingPalette(GifPaletteStyle.GRAYSCALE, sharedTable = true))
            assertEquals(23, JSONObject(GifStore.encode(grayscale)).getInt("version"))
            assertEquals(grayscale, GifStore.decode(GifStore.encode(grayscale)))
            val legacyGrayscale = initial.copy(encodingPalette = grayscale.encodingPalette)
            val legacyWire = GifStore.encode(legacyGrayscale)
            assertEquals(22, JSONObject(legacyWire).getInt("version"))
            assertEquals(legacyGrayscale, GifStore.decode(legacyWire))

            rule.onNodeWithTag("gif-edit-timed-overlay-${bar.id}").performScrollTo().assertIsEnabled().performClick()
            rule.onNodeWithTag("gif-start-tone-GOLD").performScrollTo().assertIsEnabled().performClick()
            apply.assertIsEnabled().performClick()
            val expected = sizeOnly.copy(timedCaptions = GifTimedCaptions(listOf(
                finalBar.copy(initialTone = GifCaptionTone.GOLD)
            )))
            assertEquals(expected, rule.runOnIdle { latest })
            val tonedWire = GifStore.encode(expected)
            assertEquals(25, JSONObject(tonedWire).getInt("version"))
            assertEquals(expected, GifStore.decode(tonedWire))
            assertEquals(expected, GifStore.decodeRecovery(GifStore.encodeRecovery(expected)))
            assertNull(GifStore.decode(JSONObject(tonedWire).put("version", 24).toString()))
            assertNull(GifStore.decode(JSONObject(wire).put("version", 25).toString()))
            val withDiffusion = expected.copy(encodingPalette = GifEncodingPalette(
                style = GifPaletteStyle.STABLE_RGB, diffusionDither = true
            ))
            assertEquals(withDiffusion, GifStore.decode(GifStore.encode(withDiffusion)))

            rule.onNodeWithText("Options", substring = false).performClick()
            rule.onNodeWithText("Save project as…", substring = false).performClick()
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsEnabled().performClick()
            rule.waitUntil(15_000) {
                GifStore.loadNamed(context, name)?.content == expected &&
                    rule.onAllNodesWithText("Project saved", substring = false).fetchSemanticsNodes().isNotEmpty()
            }
            val beforeOpen = rule.runOnIdle { publications }
            rule.onNodeWithText("Options", substring = false).performClick()
            rule.onNodeWithText("Open project…", substring = false).performClick()
            rule.onNode(hasText(name, substring = false) and hasAnyAncestor(isDialog()))
                .performScrollTo().assertIsEnabled().performClick()
            rule.waitUntil(15_000) { rule.runOnIdle { publications > beforeOpen && latest == expected } }
            waitFrame(1)
            tab("Output colors")
            rule.onNodeWithText("Preview encoded GIF", substring = false)
                .performScrollTo().assertIsEnabled().performClick()
            rule.waitUntil(25_000) { visibleDialogBounds("Encoded GIF animation") != null }
            assertArrayEquals(sentinel, destination.readBytes())
            val request = requireNotNull(journal.read(ExportWorkspace.GIF))
            assertEquals(expected, PendingGifRecipe.decode(request.recipe)?.document)
            val staged = File(context.cacheDir, "gz-gif-export/${request.stageKey}.gif").readBytes()
            val timing = GifSourceMetadata.read(staged.inputStream(), "content://fixture/keyed-bar")
            assertEquals(listOf(200, 200, 200), GifVideoMath.frameDelaysMs(timing))
            val movie = requireNotNull(Movie.decodeByteArray(staged, 0, staged.size))
            assertEquals(600, movie.duration())
            val frame = Bitmap.createBitmap(movie.width(), movie.height(), Bitmap.Config.ARGB_8888)
            try {
                val canvas = android.graphics.Canvas(frame)
                fun pixel(at: Int, x: Float, y: Float, color: Int) {
                    frame.eraseColor(Color.TRANSPARENT)
                    movie.setTime(at)
                    movie.draw(canvas, 0f, 0f)
                    val actual = frame.getPixel((frame.width * x).toInt(), (frame.height * y).toInt())
                    assertTrue("Decoded pixel at ${at}ms ($x, $y): ${actual.toUInt().toString(16)}",
                        Color.alpha(actual) == 255 &&
                            kotlin.math.abs(Color.red(actual) - Color.red(color)) <= 24 &&
                            kotlin.math.abs(Color.green(actual) - Color.green(color)) <= 24 &&
                            kotlin.math.abs(Color.blue(actual) - Color.blue(color)) <= 24)
                }
                pixel(100, .5f, .84f, GifCaptionTone.GOLD.color)
                pixel(100, .2f, .84f, Color.RED)
                pixel(300, .25f, .22f, GifCaptionTone.CYAN.color)
                pixel(300, .15f, .16f, Color.GREEN)
                pixel(500, .15f, .16f, GifCaptionTone.GOLD.color)
                pixel(500, .25f, .22f, Color.BLUE)
            } finally {
                frame.recycle()
            }
            tapDialogAction("Save this GIF")
            rule.waitUntil(25_000) { rule.onAllNodesWithText("Edit saved GIF").fetchSemanticsNodes().isNotEmpty() }
            assertArrayEquals(staged, destination.readBytes())
            assertArrayEquals(originalBytes, sourceFile.readBytes())
        } finally {
            journal.read(ExportWorkspace.GIF)?.takeIf {
                PendingGifRecipe.decode(it.recipe)?.document?.video?.uri == source.toString()
            }?.let { journal.discard(it) }
            GifStore.deleteProject(context, name)
            fixture.deleteRecursively()
        }
    }

    @Test fun keyedCaptionSizeHoldsAndResetsInTheDecodedPreviewAndSavedGif() {
        val root = File(context.filesDir, "collage-package-sources-v1")
        check(root.mkdirs() || root.isDirectory)
        val fixture = Files.createTempDirectory(root.toPath(), "gif-caption-size-").toFile()
        fun uri(file: File) = FileProvider.getUriForFile(context, context.packageName + ".nativework", file)
        val sourceFile = File(fixture, "source.gif")
        val source = uri(sourceFile)
        val sentinel = byteArrayOf(11, 29, 47)
        val destination = File(fixture, "destination.gif").apply { writeBytes(sentinel) }
        val name = "Caption size " + UUID.randomUUID().toString().take(10)
        val journal = PendingExportJournal(context.filesDir)

        fun tab(label: String) {
            val action = hasText(label, substring = false) and isEnabled() and hasClickAction()
            rule.waitUntil(15_000) { rule.onAllNodes(action).fetchSemanticsNodes().isNotEmpty() }
            rule.onNode(action).performScrollTo().performClick()
        }
        fun whitePixels(frame: Bitmap): Int {
            var white = 0
            for (y in (frame.height * .3f).toInt() until (frame.height * .7f).toInt()) {
                for (x in (frame.width * .2f).toInt() until (frame.width * .8f).toInt()) {
                    val pixel = frame.getPixel(x, y)
                    if (Color.red(pixel) > 223 && Color.green(pixel) > 223 && Color.blue(pixel) > 223) white++
                }
            }
            return white
        }

        try {
            val colors = listOf(Color.RED, Color.BLUE, Color.GREEN, Color.MAGENTA)
            sourceFile.outputStream().use { out ->
                val recipe = GifDocument(frames = colors.indices.map { "content://fixture/photo/$it" },
                    delayMs = 200, size = GifSize.SMALL, forever = false)
                GifEncoder.write(out, recipe) { index ->
                    Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(colors[index]) }
                }
            }
            val originalBytes = sourceFile.readBytes()
            val keys = listOf(20L, 40L, 60L).map {
                GifCaptionAppearanceKey(it, GifCaptionPlacement.CENTER, GifCaptionTone.WHITE)
            }
            val cue = GifTimedCaption(UUID.randomUUID().toString(), "WWW", 0, 80, GifCaptionPlacement.CENTER,
                GifCaptionAppearanceKeys(keys))
            val before = VideoGifSource.document(context, source).copy(timedCaptions = GifTimedCaptions(listOf(cue)))
            val expectedCue = cue.copy(textSizePercent = 50, appearanceKeys = GifCaptionAppearanceKeys(listOf(
                keys[0].copy(textSizePercent = 150), keys[1], keys[2].copy(textSizePercent = 100))))
            val expected = before.copy(timedCaptions = GifTimedCaptions(listOf(expectedCue)))
            var latest = before
            var publications = 0
            show(before, uri(destination)) { latest = it; publications++ }
            waitFrame(1)
            tab("Caption")
            rule.onNodeWithTag("gif-edit-timed-overlay-${cue.id}").performScrollTo().assertIsEnabled().performClick()
            val starting = rule.onNodeWithTag("gif-caption-start-size")
            val apply = rule.onNodeWithTag("gif-timed-caption-apply")
            starting.performScrollTo().performTextReplacement("49")
            apply.assertIsNotEnabled()
            starting.performTextReplacement("50")
            rule.onNodeWithTag("gif-key-caption-size-0").performScrollTo().performTextReplacement("150")
            rule.onNodeWithTag("gif-key-caption-size-2").performScrollTo().performTextReplacement("100")
            apply.assertIsEnabled().performClick()
            assertEquals(expected, rule.runOnIdle { latest })

            val wire = GifStore.encode(expected)
            assertEquals(26, JSONObject(wire).getInt("version"))
            assertEquals(expected, GifStore.decode(wire))
            assertEquals(expected, GifStore.decodeRecovery(GifStore.encodeRecovery(expected)))
            assertNull(GifStore.decode(JSONObject(wire).put("version", 25).toString()))
            assertNull(GifStore.decode(JSONObject(GifStore.encode(before)).put("version", 26).toString()))
            assertNull(GifStore.decode(JSONObject(wire).apply {
                getJSONArray("timedCaptions").getJSONObject(0).put("textSize", 100)
            }.toString()))

            rule.onNodeWithText("Options", substring = false).performClick()
            rule.onNodeWithText("Save project as…", substring = false).performClick()
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsEnabled().performClick()
            rule.waitUntil(15_000) {
                GifStore.loadNamed(context, name)?.content == expected &&
                    rule.onAllNodesWithText("Project saved", substring = false).fetchSemanticsNodes().isNotEmpty()
            }
            val beforeOpen = rule.runOnIdle { publications }
            rule.onNodeWithText("Options", substring = false).performClick()
            rule.onNodeWithText("Open project…", substring = false).performClick()
            rule.onNode(hasText(name, substring = false) and hasAnyAncestor(isDialog()))
                .performScrollTo().assertIsEnabled().performClick()
            rule.waitUntil(15_000) { rule.runOnIdle { publications > beforeOpen && latest == expected } }
            waitFrame(1)
            tab("Caption")
            for (index in 0..2) {
                rule.onNodeWithTag("gif-preview-appearance-key-$index").performScrollTo().assertIsEnabled().performClick()
                waitFrame(index + 2)
            }

            tab("Output colors")
            rule.onNodeWithText("Preview encoded GIF", substring = false)
                .performScrollTo().assertIsEnabled().performClick()
            rule.waitUntil(25_000) { visibleDialogBounds("Encoded GIF animation") != null }
            assertArrayEquals(sentinel, destination.readBytes())
            val request = requireNotNull(journal.read(ExportWorkspace.GIF))
            assertEquals(expected, PendingGifRecipe.decode(request.recipe)?.document)
            val staged = File(context.cacheDir, "gz-gif-export/${request.stageKey}.gif").readBytes()
            val timing = GifSourceMetadata.read(staged.inputStream(), "content://fixture/caption-size")
            assertEquals(listOf(200, 200, 200, 200), GifVideoMath.frameDelaysMs(timing))
            val movie = requireNotNull(Movie.decodeByteArray(staged, 0, staged.size))
            assertEquals(800, movie.duration())
            val frame = Bitmap.createBitmap(movie.width(), movie.height(), Bitmap.Config.ARGB_8888)
            try {
                val canvas = android.graphics.Canvas(frame)
                val counts = listOf(100, 300, 500, 700).map { at ->
                    frame.eraseColor(Color.TRANSPARENT)
                    movie.setTime(at)
                    movie.draw(canvas, 0f, 0f)
                    whitePixels(frame)
                }
                assertTrue("Expected increasing physical text coverage for 50, 100 and 150 percent: $counts",
                    counts[0] > 0 && counts[0] < counts[3] && counts[3] < counts[1])
                assertTrue("An unset key size holds its rendered coverage across source colors: $counts",
                    kotlin.math.abs(counts[1] - counts[2]) <= maxOf(4, counts[1] / 20))
            } finally {
                frame.recycle()
            }
            tapDialogAction("Save this GIF")
            rule.waitUntil(25_000) { rule.onAllNodesWithText("Edit saved GIF").fetchSemanticsNodes().isNotEmpty() }
            assertArrayEquals(staged, destination.readBytes())
            assertArrayEquals(originalBytes, sourceFile.readBytes())
        } finally {
            journal.read(ExportWorkspace.GIF)?.takeIf {
                PendingGifRecipe.decode(it.recipe)?.document?.video?.uri == source.toString()
            }?.let { journal.discard(it) }
            GifStore.deleteProject(context, name)
            fixture.deleteRecursively()
        }
    }

    @Test fun diffusionDitherSurvivesNamedReopenAndEncodesThePreviewBytes() {
        val root = File(context.filesDir, "collage-package-sources-v1")
        check(root.mkdirs() || root.isDirectory)
        val fixture = Files.createTempDirectory(root.toPath(), "gif-diffusion-").toFile()
        fun uri(file: File) = FileProvider.getUriForFile(context, context.packageName + ".nativework", file)
        val sourceFile = File(fixture, "source.gif")
        val source = uri(sourceFile)
        val sentinel = byteArrayOf(11, 29, 47)
        val destination = File(fixture, "destination.gif").apply { writeBytes(sentinel) }
        val name = "GIF diffusion " + UUID.randomUUID().toString().take(10)
        val journal = PendingExportJournal(context.filesDir)
        fun tap(label: String) = rule.onNode(hasText(label, substring = false) and hasClickAction())
            .performScrollTo().assertIsEnabled().performClick()
        fun stage(expected: GifDocument): Pair<File, ByteArray> {
            tap("Preview encoded GIF")
            rule.waitUntil(25_000) {
                visibleDialogBounds("Encoded GIF animation") != null &&
                    visibleDialogBounds("File repeats 4 times") != null
            }
            assertArrayEquals(sentinel, destination.readBytes())
            val request = requireNotNull(journal.read(ExportWorkspace.GIF))
            assertEquals(expected, PendingGifRecipe.decode(request.recipe)?.document)
            val file = File(context.cacheDir, "gz-gif-export/${request.stageKey}.gif")
            return file to file.readBytes()
        }
        fun closeStage(file: File) {
            tapDialogAction("Close preview")
            rule.waitUntil(15_000) { !file.exists() && journal.read(ExportWorkspace.GIF) == null }
            assertArrayEquals(sentinel, destination.readBytes())
        }

        try {
            // Fixed source with background disposal, retained partial frames and restore-previous.
            // Its four nonuniform delays and two repeats were authored independently of GifEncoder.
            sourceFile.outputStream().use { output ->
                instrument.context.assets.open("gif_stable_disposal.gif").use { it.copyTo(output) }
            }
            val sourceBytes = sourceFile.readBytes()
            val initial = VideoGifSource.document(context, source)
                .copy(size = GifSize.SOURCE, aspect = GifAspect.SOURCE)
            val clip = requireNotNull(initial.video)
            assertEquals(2, initial.loopCount)
            assertEquals(listOf(0L, 70L, 200L, 510L), clip.sourceTimesMs)
            assertEquals(600L, clip.durationMs)
            var latest = initial
            var publications = 0
            show(initial, uri(destination)) { latest = it; publications++ }
            waitFrame(1)

            tap("Timeline")
            rule.onNodeWithContentDescription("Scrub GIF frames").performScrollTo().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(1f)) }
            waitFrame(2)
            val hold = hasText("Hold frame +250 ms", substring = false) and isEnabled() and hasClickAction()
            rule.waitUntil(15_000) { rule.onAllNodes(hold).fetchSemanticsNodes().size == 1 }
            tap("Hold frame +250 ms")
            val held = initial.copy(video = clip.copy(frameHolds = GifVideoFrameHolds(listOf(GifVideoFrameHold(70L, 25)))))
            assertEquals(held, rule.runOnIdle { latest })

            tap("Playback")
            tap("Repeat…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("4")
            rule.onNodeWithText("Apply repeats", substring = false).assertIsEnabled().performClick()
            val authored = held.copy(repeatCount = 4)
            assertEquals(authored, rule.runOnIdle { latest })

            tap("Output colors")
            tap("Stable colors")
            val local = authored.copy(encodingPalette = GifEncodingPalette(GifPaletteStyle.STABLE_RGB))
            assertEquals(local, rule.runOnIdle { latest })
            val (localFile, localBytes) = stage(local)
            assertStableDitherBlocks(localBytes, sharedTable = false)
            assertStableDitherFrames(localBytes, setOf(102), setOf(204), leftWitness = 102, rightWitness = 204)
            closeStage(localFile)

            tap("Shared · 256 entries")
            val off = local.copy(encodingPalette = local.encodingPalette.copy(sharedTable = true))
            assertEquals(off, rule.runOnIdle { latest })
            val legacy = GifStore.encode(off)
            assertEquals(15, JSONObject(legacy).getInt("version"))
            tap("Ordered")
            val ordered = off.copy(encodingPalette = off.encodingPalette.copy(orderedDither = true))
            assertEquals(ordered, rule.runOnIdle { latest })
            assertEquals(ordered, GifStore.decode(GifStore.encode(ordered)))
            val (orderedFile, orderedBytes) = stage(ordered)
            assertStableDitherBlocks(orderedBytes, sharedTable = true)
            assertStableDitherFrames(orderedBytes, setOf(102, 153), setOf(153, 204), leftWitness = 102, rightWitness = 153)
            closeStage(orderedFile)

            tap("Off")
            assertEquals(off, rule.runOnIdle { latest })
            tap("Diffusion")
            val expected = off.copy(encodingPalette = off.encodingPalette.copy(diffusionDither = true))
            assertEquals(expected, rule.runOnIdle { latest })
            val wire = GifStore.encode(expected)
            assertEquals(24, JSONObject(wire).getInt("version"))
            assertEquals(expected, GifStore.decode(wire))
            assertEquals(expected, GifStore.decodeRecovery(GifStore.encodeRecovery(expected)))
            assertNull(GifStore.decode(JSONObject(wire).put("version", 23).toString()))
            assertNull(GifStore.decode(JSONObject(legacy).put("version", 24).toString()))
            assertEquals(off, GifStore.decode(legacy))

            rule.onNodeWithText("Options", substring = false).performClick()
            rule.onNodeWithText("Save project as…", substring = false).performClick()
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsEnabled().performClick()
            rule.waitUntil(15_000) {
                GifStore.loadNamed(context, name)?.content == expected &&
                    rule.onAllNodesWithText("Project saved", substring = false).fetchSemanticsNodes().isNotEmpty()
            }
            val beforeOpen = rule.runOnIdle { publications }
            rule.onNodeWithText("Options", substring = false).performClick()
            rule.onNodeWithText("Open project…", substring = false).performClick()
            rule.onNode(hasText(name, substring = false) and hasAnyAncestor(isDialog()))
                .performScrollTo().assertIsEnabled().performClick()
            rule.waitUntil(15_000) { rule.runOnIdle { publications > beforeOpen && latest == expected } }

            waitFrame(1)
            tap("Output colors")
            val (_, staged) = stage(expected)
            assertStableDitherBlocks(staged, sharedTable = true)
            assertStableDitherFrames(staged, setOf(102, 153), setOf(153, 204), leftWitness = 153, rightWitness = 204)
            tapDialogAction("Save this GIF")
            rule.waitUntil(25_000) { rule.onAllNodesWithText("Edit saved GIF").fetchSemanticsNodes().isNotEmpty() }
            assertArrayEquals(staged, destination.readBytes())
            assertArrayEquals(sourceBytes, sourceFile.readBytes())
            assertEquals(expected, GifStore.loadNamed(context, name)?.content)
        } finally {
            journal.read(ExportWorkspace.GIF)?.takeIf {
                PendingGifRecipe.decode(it.recipe)?.document?.video?.uri == source.toString()
            }?.let { journal.discard(it) }
            GifStore.deleteProject(context, name)
            fixture.deleteRecursively()
        }
    }

    @Test fun adaptiveSharedPaletteSurvivesReopenAndSavesTheStagedGif() {
        val root = File(context.filesDir, "collage-package-sources-v1")
        check(root.mkdirs() || root.isDirectory)
        val fixture = Files.createTempDirectory(root.toPath(), "gif-adp-").toFile()
        fun uri(file: File) = FileProvider.getUriForFile(context, context.packageName + ".nativework", file)
        val sourceFile = File(fixture, "source.gif")
        val source = uri(sourceFile)
        val sentinel = byteArrayOf(17, 35, 59)
        val destination = File(fixture, "destination.gif").apply { writeBytes(sentinel) }
        val name = "GIF adaptive " + UUID.randomUUID().toString().take(10)
        val journal = PendingExportJournal(context.filesDir)
        fun tap(label: String) = rule.onNode(hasText(label, substring = false) and hasClickAction())
            .performScrollTo().assertIsEnabled().performClick()

        try {
            sourceFile.outputStream().use { output ->
                instrument.context.assets.open("gif_stable_disposal.gif").use { it.copyTo(output) }
            }
            val original = sourceFile.readBytes()
            val imported = VideoGifSource.document(context, source)
            val clip = requireNotNull(imported.video)
            assertEquals(listOf(0L, 70L, 200L, 510L), clip.sourceTimesMs)
            // Keep the bar edges on integral rows and columns for the exact color check.
            val caption = GifTimedCaption(UUID.randomUUID().toString(), "", 20L, 25L,
                placement = GifCaptionPlacement.CENTER, kind = GifTimedOverlayKind.COLOR_BAR,
                colorBarSize = GifColorBarSize(25, 25), initialTone = GifCaptionTone.GOLD)
            val initial = imported.copy(size = GifSize.SOURCE, aspect = GifAspect.SOURCE, repeatCount = 4,
                video = clip.copy(frameHolds = GifVideoFrameHolds(listOf(GifVideoFrameHold(70L, 25)))),
                timedCaptions = GifTimedCaptions(listOf(caption)))
            val legacy = GifStore.encode(initial)
            assertEquals(25, JSONObject(legacy).getInt("version"))
            var latest = initial
            var publications = 0
            show(initial, uri(destination)) { latest = it; publications++ }
            waitFrame(1)
            tap("Output colors")
            tap("Shared · 256 entries")
            val expected = initial.copy(encodingPalette = GifEncodingPalette(sharedTable = true))
            assertEquals(expected, rule.runOnIdle { latest })
            val wire = GifStore.encode(expected)
            assertEquals(27, JSONObject(wire).getInt("version"))
            assertEquals(expected, GifStore.decode(wire))
            assertEquals(expected, GifStore.decodeRecovery(GifStore.encodeRecovery(expected)))
            assertNull(GifStore.decode(JSONObject(wire).put("version", 26).toString()))
            assertNull(GifStore.decode(JSONObject(legacy).put("version", 27).toString()))
            assertEquals(legacy, GifStore.encode(requireNotNull(GifStore.decode(legacy))))

            rule.onNodeWithText("Options", substring = false).performClick()
            rule.onNodeWithText("Save project as…", substring = false).performClick()
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsEnabled().performClick()
            rule.waitUntil(15_000) {
                GifStore.loadNamed(context, name)?.content == expected &&
                    rule.onAllNodesWithText("Project saved", substring = false).fetchSemanticsNodes().isNotEmpty()
            }
            val beforeOpen = rule.runOnIdle { publications }
            rule.onNodeWithText("Options", substring = false).performClick()
            rule.onNodeWithText("Open project…", substring = false).performClick()
            rule.onNode(hasText(name, substring = false) and hasAnyAncestor(isDialog()))
                .performScrollTo().assertIsEnabled().performClick()
            rule.waitUntil(15_000) { rule.runOnIdle { publications > beforeOpen && latest == expected } }

            waitFrame(1)
            tap("Output colors")
            tap("Preview encoded GIF")
            rule.waitUntil(25_000) {
                visibleDialogBounds("Encoded GIF animation") != null &&
                    visibleDialogBounds("File repeats 4 times") != null
            }
            assertArrayEquals(sentinel, destination.readBytes())
            val request = requireNotNull(journal.read(ExportWorkspace.GIF))
            assertEquals(expected, PendingGifRecipe.decode(request.recipe)?.document)
            val staged = File(context.cacheDir, "gz-gif-export/${request.stageKey}.gif").readBytes()
            assertAdaptiveSharedOutput(staged)
            tapDialogAction("Save this GIF")
            rule.waitUntil(25_000) { rule.onAllNodesWithText("Edit saved GIF").fetchSemanticsNodes().isNotEmpty() }
            assertArrayEquals(staged, destination.readBytes())
            val reopened = VideoGifSource.document(context, uri(destination))
            assertEquals(4, reopened.loopCount)
            assertEquals(listOf(70, 130, 50, 200, 310, 90),
                GifVideoMath.frameDelaysMs(requireNotNull(reopened.video)))
            assertArrayEquals(original, sourceFile.readBytes())
        } finally {
            journal.read(ExportWorkspace.GIF)?.takeIf {
                PendingGifRecipe.decode(it.recipe)?.document?.video?.uri == source.toString()
            }?.let { journal.discard(it) }
            GifStore.deleteProject(context, name)
            fixture.deleteRecursively()
        }
    }

    private fun assertAdaptiveSharedOutput(bytes: ByteArray) {
        val pink = Color.rgb(204, 51, 153)
        val blue = Color.rgb(51, 153, 204)
        val gold = Color.rgb(255, 211, 106)
        fun gray(value: Int) = Color.rgb(value, value, value)
        DataInputStream(bytes.inputStream()).use { input ->
            fun byte() = input.readUnsignedByte()
            fun word() = byte() or (byte() shl 8)
            fun ascii(size: Int) = ByteArray(size).also { input.readFully(it) }.toString(Charsets.US_ASCII)
            fun expect(vararg values: Int) = assertEquals(values.toList(), List(values.size) { byte() })

            assertEquals("GIF89a", ascii(6))
            assertEquals(64, word())
            assertEquals(32, word())
            expect(0xf7, 0, 0)
            val table = List(256) { Color.rgb(byte(), byte(), byte()) }
            assertEquals(Color.BLACK, table.first())
            val expected = ((120..123).map(::gray) + (180..183).map(::gray) + listOf(pink, blue, gold)).toSet()
            assertEquals(expected, table.drop(1).filter { it != Color.BLACK }.toSet())
            expect(0x21, 0xff, 11)
            assertEquals("NETSCAPE2.0", ascii(11))
            expect(3, 1, 4, 0, 0)
            for (ticks in listOf(7, 13, 5, 20, 31, 9)) {
                expect(0x21, 0xf9, 4, 0x09)
                assertEquals(ticks, word())
                expect(0, 0, 0x2c)
                assertEquals(listOf(0, 0, 64, 32), List(4) { word() })
                expect(0, 8) // No local color table, with an eight-bit LZW minimum.
                while (true) {
                    val size = byte()
                    if (size == 0) break
                    assertEquals(size, input.skipBytes(size))
                }
            }
            expect(0x3b)
            assertEquals(-1, input.read())
        }

        val movie = requireNotNull(Movie.decodeByteArray(bytes, 0, bytes.size))
        assertEquals(850, movie.duration())
        val frame = Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888)
        try {
            val canvas = android.graphics.Canvas(frame)
            fun at(ms: Int, vararg pixels: Triple<Int, Int, Int>) {
                frame.eraseColor(Color.TRANSPARENT)
                movie.setTime(ms)
                movie.draw(canvas, 0f, 0f)
                for ((x, y, color) in pixels) {
                    assertEquals("GIF pixel ($x,$y) at $ms ms", color, frame.getPixel(x, y))
                }
            }
            at(65, Triple(8, 9, gray(120)), Triple(46, 9, Color.TRANSPARENT))
            at(75, Triple(8, 9, Color.TRANSPARENT), Triple(46, 9, gray(182)))
            at(220, Triple(46, 9, gray(182)), Triple(32, 16, gold))
            at(255, Triple(46, 9, gray(182)), Triple(32, 16, Color.TRANSPARENT))
            at(455, Triple(22, 12, pink), Triple(46, 9, gray(182)))
            at(765, Triple(22, 12, Color.TRANSPARENT), Triple(4, 4, blue), Triple(46, 9, gray(182)))
        } finally {
            frame.recycle()
        }
    }

    private fun assertStableDitherBlocks(bytes: ByteArray, sharedTable: Boolean) {
        DataInputStream(bytes.inputStream()).use { input ->
            fun byte() = input.readUnsignedByte()
            fun word() = byte() or (byte() shl 8)
            fun ascii(size: Int) = ByteArray(size).also { input.readFully(it) }.toString(Charsets.US_ASCII)
            fun expect(vararg values: Int) = assertEquals(values.toList(), List(values.size) { byte() })
            fun skip(size: Int) = assertEquals(size, input.skipBytes(size))
            fun tableEntries(flags: Int) = if (flags and 0x80 == 0) 0 else 2 shl (flags and 7)

            assertEquals("GIF89a", ascii(6))
            assertEquals(64, word())
            assertEquals(32, word())
            val globalEntries = tableEntries(byte())
            assertEquals(if (sharedTable) 256 else 2, globalEntries)
            expect(0, 0)
            skip(globalEntries * 3)
            expect(0x21, 0xff, 11)
            assertEquals("NETSCAPE2.0", ascii(11))
            expect(3, 1, 4, 0, 0)
            for (ticks in listOf(7, 38, 31, 9)) {
                expect(0x21, 0xf9, 4, 0x09) // Restore background with transparent index zero.
                assertEquals(ticks, word())
                expect(0, 0, 0x2c)
                skip(8)
                val localEntries = tableEntries(byte())
                assertEquals(if (sharedTable) 0 else 256, localEntries)
                skip(localEntries * 3)
                expect(8)
                while (true) {
                    val size = byte()
                    if (size == 0) break
                    skip(size)
                }
            }
            expect(0x3b)
            assertEquals(-1, input.read())
        }
    }

    private fun assertStableDitherFrames(
        bytes: ByteArray, leftLevels: Set<Int>, rightLevels: Set<Int>, leftWitness: Int, rightWitness: Int
    ) {
        val movie = requireNotNull(Movie.decodeByteArray(bytes, 0, bytes.size))
        assertEquals(850, movie.duration())
        assertEquals(64, movie.width())
        assertEquals(32, movie.height())
        val frame = Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888)
        try {
            val canvas = android.graphics.Canvas(frame)
            fun decode(at: Int): IntArray {
                frame.eraseColor(Color.TRANSPARENT)
                movie.setTime(at)
                movie.draw(canvas, 0f, 0f)
                return IntArray(64 * 32).also { frame.getPixels(it, 0, 64, 0, 0, 64, 32) }
            }
            fun verify(
                at: Int, left: Int, levels: Set<Int>, witnessX: Int, witnessShade: Int,
                accent: Rect? = null, accentColor: Int = Color.TRANSPARENT
            ): IntArray {
                val pixels = decode(at)
                val strip = Rect(left, 8, left + 16, 24)
                val observed = mutableSetOf<Int>()
                for (y in 0 until 32) for (x in 0 until 64) {
                    val pixel = pixels[y * 64 + x]
                    val label = "GIF pixel ($x,$y) at $at ms"
                    when {
                        strip.contains(x, y) -> {
                            val gray = Color.red(pixel)
                            assertEquals(label, Color.rgb(gray, gray, gray), pixel)
                            observed += gray
                        }
                        accent?.contains(x, y) == true -> assertEquals(label, accentColor, pixel)
                        else -> assertEquals(label, 0, Color.alpha(pixel))
                    }
                }
                assertEquals(levels, observed)
                assertEquals(Color.rgb(witnessShade, witnessShade, witnessShade), pixels[9 * 64 + witnessX])
                return pixels
            }
            verify(65, 6, leftLevels, 8, leftWitness)
            val held = verify(75, 38, rightLevels, 46, rightWitness)
            assertArrayEquals(held, decode(205))
            assertArrayEquals(held, decode(445))
            val overlay = verify(455, 38, rightLevels, 46, rightWitness,
                Rect(20, 11, 28, 19), Color.rgb(204, 51, 153))
            assertArrayEquals(overlay, decode(755))
            val restored = verify(765, 38, rightLevels, 46, rightWitness,
                Rect(3, 3, 11, 7), Color.rgb(51, 153, 204))
            assertArrayEquals(restored, decode(845))
            for (y in 8 until 24) for (x in 38 until 54) {
                val index = y * 64 + x
                assertEquals(held[index], overlay[index])
                assertEquals(held[index], restored[index])
            }
        } finally {
            frame.recycle()
        }
    }

    @Test fun liveReverseKeepsTheHeldPingPongFrameAndExportsTheExactReversedCycle() {
        val root = File(context.filesDir, "collage-package-sources-v1")
        check(root.mkdirs() || root.isDirectory)
        val fixture = Files.createTempDirectory(root.toPath(), "gif-ping-pong-reverse-").toFile()
        fun uri(file: File) = FileProvider.getUriForFile(context, context.packageName + ".nativework", file)
        fun touch(text: String, scroll: Boolean = false) {
            val node = rule.onNodeWithText(text)
            if (scroll) node.performScrollTo()
            node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }
        try {
            val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
            val track = GifPhotoTrack(listOf(120, 1_500, 200).mapIndexed { index, hold ->
                GifPhotoFrame(UUID.randomUUID().toString(), "content://fixture/photo/$index", hold)
            })
            val sourceFile = File(fixture, "source.gif")
            sourceFile.outputStream().use { output ->
                GifEncoder.write(output, GifDocument(size = GifSize.SMALL, forever = false).withPhotoTrack(track)) { index ->
                    Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(colors[index]) }
                }
            }
            val sourceBytes = sourceFile.readBytes()
            val outputFile = File(fixture, "destination.gif").apply { writeBytes(byteArrayOf(9, 24, 63)) }
            val destination = uri(outputFile)
            val imported = VideoGifSource.document(context, uri(sourceFile))
            val clip = requireNotNull(imported.video)
            assertEquals(listOf(0L, 120L, 1_620L), clip.sourceTimesMs)
            assertEquals(1_820L, clip.durationMs)
            val segments = GifVideoSegments(listOf(
                GifVideoSegment(UUID.randomUUID().toString(), 0, 120),
                GifVideoSegment(UUID.randomUUID().toString(), 120, 1_620,
                    GifVideoFrameHolds(listOf(GifVideoFrameHold(120, 150)))),
                GifVideoSegment(UUID.randomUUID().toString(), 1_620, 1_820)
            ))
            val initial = imported.copy(video = clip.copy(segments = segments), forever = false, repeatCount = null)
            var current = initial
            val mountSequence = GifPreviewDiagnostics.snapshot().lastOrNull()?.sequence ?: 0L
            show(initial, destination) { current = it }
            waitFrame(1)
            touch("Playback", scroll = true)
            touch("Ping-pong", scroll = true)
            rule.runOnIdle {
                assertTrue(requireNotNull(current.video).pingPong)
                assertEquals(segments, current.video?.segments)
            }
            touch("Play")
            waitFrame(2)
            assertEquals(Color.GREEN, centerColor())

            val previous = GifPreviewDiagnostics.snapshot().last {
                it.sequence > mountSequence && it.stage == GifDiagnosticStage.G3_CONTINUOUS_PLAY &&
                    it.kind == GifDiagnosticKind.FRAME_SETTLED && it.frameIndex == 1
            }
            val boundary = GifPreviewDiagnostics.snapshot().last().sequence
            touch("Reverse")
            rule.runOnIdle {
                val reversed = requireNotNull(current.video)
                assertTrue(reversed.reverse && reversed.pingPong)
                assertEquals(segments, reversed.segments)
                assertEquals(listOf(1_620L, 120L, 0L, 120L), reversed.schedule.times)
                assertEquals(listOf(200, 3_000, 120, 3_000), reversed.schedule.delays)
            }
            val commit = GifPreviewDiagnostics.snapshot().first {
                it.sequence > boundary && it.operationId == previous.operationId &&
                    it.kind == GifDiagnosticKind.DOCUMENT_COMMITTED
            }
            assertEquals(1, commit.frameIndex)
            fun firstResumed() = GifPreviewDiagnostics.snapshot().firstOrNull {
                it.sequence > commit.sequence && it.operationId == previous.operationId &&
                    it.generation != previous.generation && it.stage == GifDiagnosticStage.G3_CONTINUOUS_PLAY &&
                    it.kind == GifDiagnosticKind.FRAME_SETTLED
            }
            rule.waitUntil(15_000) { firstResumed() != null }
            assertEquals(1, firstResumed()?.frameIndex)
            waitFrame(2)
            assertEquals(Color.GREEN, centerColor())
            touch("Pause")

            touch("Timeline", scroll = true)
            val scrub = rule.onNodeWithContentDescription("Scrub GIF frames").performScrollTo().assertIsEnabled()
            scrub.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(3f)) }
            waitFrame(4)
            assertEquals(Color.GREEN, centerColor())
            fun editReturnHold(label: String) {
                rule.waitUntil(15_000) {
                    rule.onAllNodes(hasText(label, substring = false) and isEnabled()).fetchSemanticsNodes().size == 1
                }
                val beforeEdit = GifPreviewDiagnostics.snapshot().last().sequence
                touch(label, scroll = true)
                rule.runOnIdle {
                    val holdCommit = GifPreviewDiagnostics.snapshot().first {
                        it.sequence > beforeEdit && it.operationId == previous.operationId &&
                            it.stage == GifDiagnosticStage.G5_EDIT && it.kind == GifDiagnosticKind.DOCUMENT_COMMITTED
                    }
                    assertEquals(3, holdCommit.frameIndex)
                    assertEquals(4, holdCommit.frameCount)
                }
                waitFrame(4)
            }
            editReturnHold("Clear frame hold")
            rule.runOnIdle {
                assertEquals(listOf(200, 1_500, 120, 1_500), requireNotNull(current.video).schedule.delays)
            }
            editReturnHold("Hold frame +250 ms")
            rule.runOnIdle {
                val updated = requireNotNull(current.video)
                assertEquals(listOf(200, 1_750, 120, 1_750), updated.schedule.delays)
                assertEquals(listOf(1_620L, 120L, 0L, 120L), updated.schedule.times)
            }
            repeat(2) {
                rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled()
                    .performTouchInput { click(center) }
            }
            rule.runOnIdle {
                val restored = requireNotNull(current.video)
                assertEquals(segments, restored.segments)
                assertEquals(listOf(200, 3_000, 120, 3_000), restored.schedule.delays)
            }

            touch("Options")
            touch("Export GIF…", scroll = true)
            rule.waitUntil(25_000) { rule.onAllNodesWithText("Edit saved GIF").fetchSemanticsNodes().isNotEmpty() }
            val output = outputFile.readBytes()
            val timing = GifSourceMetadata.read(output.inputStream(), destination.toString())
            assertEquals(listOf(0L, 200L, 3_200L, 3_320L), timing.sourceTimesMs)
            assertEquals(6_320L, timing.durationMs)
            val movie = requireNotNull(Movie.decodeByteArray(output, 0, output.size))
            assertEquals(6_320, movie.duration())
            val bitmap = Bitmap.createBitmap(movie.width(), movie.height(), Bitmap.Config.ARGB_8888)
            try {
                val canvas = android.graphics.Canvas(bitmap)
                for ((time, color) in listOf(195 to Color.BLUE, 205 to Color.GREEN, 3_195 to Color.GREEN,
                    3_205 to Color.RED, 3_315 to Color.RED, 3_325 to Color.GREEN, 6_315 to Color.GREEN)) {
                    bitmap.eraseColor(Color.TRANSPARENT)
                    movie.setTime(time)
                    movie.draw(canvas, 0f, 0f)
                    assertEquals("Decoded color at ${time}ms", color, bitmap.getPixel(movie.width() / 2, movie.height() / 2))
                }
            } finally {
                bitmap.recycle()
            }
            assertArrayEquals(sourceBytes, sourceFile.readBytes())
        } finally {
            fixture.deleteRecursively()
        }
    }

    @Test fun sixtyFpsBFramesAdvanceThroughScheduledOrMeasuredFallbackAndExportTwoSeconds() {
        val uri = publish(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "gz-phone-60fps.mp4", "video/mp4") { out ->
            instrument.context.assets.open("gif_phone_60fps_bframes.mp4").use { it.copyTo(out) }
        }
        try {
            val startingSequence = GifPreviewDiagnostics.snapshot().lastOrNull()?.sequence ?: 0L
            val doc = VideoGifSource.document(context, uri)
            val clip = requireNotNull(doc.video)
            assertEquals(720 to 1280, clip.width to clip.height)
            assertEquals(120, clip.sourceTimesMs.size)
            val times = GifVideoMath.frameTimesMs(clip)
            assertEquals(80, times.size)
            show(doc)
            waitFrame(1)
            var operationId = 0L
            rule.runOnIdle {
                operationId = requireNotNull(GifPreviewDiagnostics.snapshot().lastOrNull {
                    it.sequence > startingSequence &&
                        it.kind == GifDiagnosticKind.OPERATION_STARTED
                }).operationId
            }

            val scheduledTag = "gif-scheduled-video"
            val bitmapTag = "gif-frame"
            rule.onNodeWithText("Play").performClick()
            rule.waitUntil(15_000) {
                taggedFrame(scheduledTag) >= 5 || taggedFrame(bitmapTag) >= 5
            }

            // Playback can reach the end between a Pause query and a click.
            // These color patches are invariant, so capture the stable final still.
            rule.waitUntil(15_000) { rule.onAllNodesWithText("Play").fetchSemanticsNodes().isNotEmpty() }
            waitFrame(times.size)

            // The common header can wrap on a small API29 window, leaving a
            // landscape-shaped ContentScale.Fit container around portrait content.
            // Use the actual free-canvas tap to inspect the stable frame full-screen;
            // retain the portrait, pixel, schedule and export assertions below.
            rule.onNodeWithTag(bitmapTag).performClick()
            rule.onNodeWithText("Options").assertDoesNotExist()
            waitFrame(times.size)
            // These patches remain cyan and blue through the moving test pattern.
            // Their positions come from independently decoding the rotated MP4 fixture.
            val visible = rule.onNodeWithTag(bitmapTag).captureToImage().asAndroidBitmap()
            fun verifyPortraitPatches(image: Bitmap) {
                assertTrue(image.height > image.width)
                // captureToImage() includes the whole ContentScale.Fit node, including
                // any letterbox gutters. Map fixture coordinates into the centered 9:16
                // content rectangle so different API insets cannot turn this into a UI
                // background-color assertion.
                val contentWidth = minOf(image.width, image.height * 9 / 16)
                val contentHeight = minOf(image.height, image.width * 16 / 9)
                val left = (image.width - contentWidth) / 2
                val top = (image.height - contentHeight) / 2
                val cyan = image.getPixel(left + contentWidth / 5, top + contentHeight / 10)
                val blue = image.getPixel(left + contentWidth / 5, top + contentHeight * 45 / 100)
                assertTrue("rotated cyan patch = $cyan", Color.red(cyan) < 80 && Color.green(cyan) > 170 && Color.blue(cyan) > 170)
                assertTrue("rotated blue patch = $blue", Color.red(blue) < 80 && Color.green(blue) < 80 && Color.blue(blue) > 170)
            }
            verifyPortraitPatches(visible)

            rule.runOnIdle {
                val events = GifPreviewDiagnostics.snapshot().filter {
                    it.sequence > startingSequence && it.operationId == operationId
                }
                assertTrue(events.any {
                    it.kind == GifDiagnosticKind.PREVIEW_ROUTE_SELECTED &&
                        it.route == GifPreviewRoute.SCHEDULED_CODEC
                })
                assertFalse(events.any { it.kind == GifDiagnosticKind.PREVIEW_FAILED })
                val scheduledAdvanced = events.any {
                    it.kind == GifDiagnosticKind.FRAME_SETTLED &&
                        it.route == GifPreviewRoute.SCHEDULED_CODEC &&
                        (it.frameIndex ?: -1) >= 4
                }
                val fallbackStarted = events.any {
                    it.kind == GifDiagnosticKind.FALLBACK_STARTED &&
                        it.route == GifPreviewRoute.SCHEDULED_CODEC
                }
                val bitmapAdvanced = events.any {
                    it.kind == GifDiagnosticKind.FRAME_SETTLED &&
                        it.route == GifPreviewRoute.BITMAP_RETRIEVER &&
                        (it.frameIndex ?: -1) >= 4
                }
                assertTrue("Preview neither advanced on the scheduled route nor completed its measured fallback",
                    scheduledAdvanced || fallbackStarted && bitmapAdvanced)
                if (fallbackStarted) {
                    assertTrue(events.any {
                        it.kind == GifDiagnosticKind.PREVIEW_ROUTE_SELECTED &&
                            it.route == GifPreviewRoute.BITMAP_RETRIEVER
                    })
                    assertTrue(bitmapAdvanced)
                }
            }

            val small = doc.copy(size = GifSize.SMALL)
            val baseline = java.io.ByteArrayOutputStream()
            val baselineStart = SystemClock.elapsedRealtime()
            VideoGifSource.writeVideoFrames(context, small, baseline, allowScaledBatches = false)
            val baselineMs = SystemClock.elapsedRealtime() - baselineStart
            val output = java.io.ByteArrayOutputStream()
            val optimizedStart = SystemClock.elapsedRealtime()
            VideoGifSource.write(context, small, output)
            val optimizedMs = SystemClock.elapsedRealtime() - optimizedStart
            Log.i("GzGifExportPerf", "720p60 long GOP to 180x320, 80 frames: timestamp=${baselineMs}ms production=${optimizedMs}ms")
            val encoded = GifSourceMetadata.read(output.toByteArray().inputStream(), "content://test/output")
            val reference = GifSourceMetadata.read(baseline.toByteArray().inputStream(), encoded.uri)
            assertEquals(reference, encoded)
            assertEquals(2000L, encoded.durationMs)
            assertEquals(80, encoded.sourceTimesMs.size)
            assertEquals(180 to 320, encoded.width to encoded.height)
            assertEquals(GifVideoMath.frameDelaysMs(clip), GifVideoMath.frameDelaysMs(encoded))
            val bytes = output.toByteArray()
            val movie = requireNotNull(Movie.decodeByteArray(bytes, 0, bytes.size))
            val final = Bitmap.createBitmap(encoded.width, encoded.height, Bitmap.Config.ARGB_8888)
            try {
                movie.setTime(movie.duration() - 5)
                movie.draw(android.graphics.Canvas(final), 0f, 0f)
                verifyPortraitPatches(final)
                val original = baseline.toByteArray()
                val expected = requireNotNull(Movie.decodeByteArray(original, 0, original.size))
                compareDecodedMotion(expected, movie, encoded.sourceTimesMs, GifVideoMath.frameDelaysMs(clip))
            } finally { final.recycle() }
            assertTrue("Production export took ${optimizedMs}ms versus ${baselineMs}ms with per-frame seeks",
                optimizedMs * 2 <= baselineMs)
        } finally { resolver.delete(uri, null, null) }
    }

    private fun compareDecodedMotion(expected: Movie, actual: Movie, starts: List<Long>, delays: List<Int>) {
        val a = Bitmap.createBitmap(expected.width(), expected.height(), Bitmap.Config.ARGB_8888)
        val b = Bitmap.createBitmap(actual.width(), actual.height(), Bitmap.Config.ARGB_8888)
        val previous = IntArray(24 * 32)
        var movingSamples = 0
        var movingError = 0L
        fun error(left: Int, right: Int): Int =
            kotlin.math.abs(Color.red(left) - Color.red(right)) +
                kotlin.math.abs(Color.green(left) - Color.green(right)) +
                kotlin.math.abs(Color.blue(left) - Color.blue(right))
        try {
            starts.forEachIndexed { index, start ->
                val t = start.toInt() + delays[index] / 2
                expected.setTime(t)
                actual.setTime(t)
                expected.draw(android.graphics.Canvas(a), 0f, 0f)
                actual.draw(android.graphics.Canvas(b), 0f, 0f)
                var frameError = 0
                for (row in 0 until 32) for (column in 0 until 24) {
                    val x = (2 * column + 1) * a.width / 48
                    val y = (2 * row + 1) * a.height / 64
                    val color = a.getPixel(x, y)
                    val delta = error(color, b.getPixel(x, y))
                    frameError += delta
                    val sample = row * 24 + column
                    if (index > 0 && error(color, previous[sample]) >= 90) {
                        movingSamples++
                        movingError += delta
                    }
                    previous[sample] = color
                }
                assertTrue("Decoded frame $index differs from timestamp export: $frameError",
                    frameError < previous.size * 3 * 10)
            }
            assertTrue("The fixture must exercise moving pixels", movingSamples > 200)
            assertTrue("Color error at $movingSamples moving samples was $movingError",
                movingError < movingSamples * 3L * 18)
        } finally { a.recycle(); b.recycle() }
    }

    @Test fun longerAudioTrackDoesNotExtendVideoExportOrPlayback() {
        // The fixture contains 16 video frames at 8 fps and a 5-second silent AAC track.
        val uri = publish(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "gz-audio-tail.mp4", "video/mp4") { out ->
            instrument.context.assets.open("gif_video_with_audio_tail.mp4").use { it.copyTo(out) }
        }
        try {
            val doc = VideoGifSource.document(context, uri)
            val clip = requireNotNull(doc.video)
            assertEquals(2000L, clip.durationMs)
            val output = java.io.ByteArrayOutputStream()
            VideoGifSource.write(context, doc, output)
            val gif = GifSourceMetadata.read(output.toByteArray().inputStream(), "content://test/output")
            assertEquals(2000L, gif.durationMs)
            assertEquals(16, gif.sourceTimesMs.size)

            // Reopen old projects that persisted the container end, including explicit trims.
            val name = "Audio tail migration"
            val key = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray())
            val folder = java.io.File(context.filesDir, "gz_gif_projects").apply { mkdirs() }
            val file = java.io.File(folder, "$key.gzgif")
            try {
                for ((start, end, expectedEnd) in listOf(Triple(0L, 5000L, 2000L),
                    Triple(250L, 1250L, 1250L), Triple(3000L, 4000L, 4000L))) {
                    val old = doc.copy(video = clip.copy(durationMs = 5000, startMs = start, endMs = end,
                        speedPercent = 50, reverse = true))
                    file.writeText(org.json.JSONObject(GifStore.encode(old)).put("version", 3).toString())
                    val restored = requireNotNull(GifStore.load(context, name)?.video)
                    assertEquals(start, restored.startMs)
                    assertEquals(expectedEnd, restored.endMs)
                    assertEquals(50, restored.speedPercent)
                    assertTrue(restored.reverse)
                }
            } finally { file.delete() }

            show(doc)
            waitFrame(1)
            rule.onNodeWithText("Play").performClick()
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Pause").fetchSemanticsNodes().isNotEmpty() &&
                    rule.onAllNodes(hasTestTag("gif-frame") and
                        !hasContentDescription("GIF preview, frame 1")).fetchSemanticsNodes().isNotEmpty()
            }
            rule.waitUntil(15_000) { rule.onAllNodesWithText("Play").fetchSemanticsNodes().isNotEmpty() }
            waitFrame(16)
        } finally { resolver.delete(uri, null, null) }
    }

    @Test fun largeTextCompactGifKeepsToolsAndCaptionEntryReachable() {
        val uri = publish(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "gz-compact-gif.mp4", "video/mp4") { out ->
            instrument.context.assets.open("gif_sample_2sec_h264.mp4").use { it.copyTo(out) }
        }
        try {
            val original = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
            val initial = VideoGifSource.document(context, uri)
            var latest = initial
            var pixelsPerDp = 0f
            rule.setContent {
                val density = LocalDensity.current
                SideEffect { pixelsPerDp = density.density }
                var document by remember { mutableStateOf(initial) }
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                    Box(Modifier.requiredSize(320.dp, 360.dp)) {
                        VideoGifScreen(document, { document = it; latest = it }, {}, {}, {})
                    }
                }
            }
            waitFrame(1)
            val options = rule.onNodeWithTag("workspace-options").assertIsDisplayed().fetchSemanticsNode().boundsInWindow
            val tools = rule.onNodeWithTag("workspace-tools").assertIsDisplayed().assertIsEnabled()
            val originalTools = tools.fetchSemanticsNode().boundsInWindow
            val collapse = rule.onNodeWithContentDescription("Collapse tools").assertIsDisplayed().assertIsEnabled()
            val originalCollapse = collapse.fetchSemanticsNode().boundsInWindow
            val minTarget = 48 * rule.runOnIdle { pixelsPerDp }
            for (target in listOf(options, originalTools, originalCollapse)) {
                assertTrue(target.width + 1 >= minTarget && target.height + 1 >= minTarget)
            }
            assertTrue(options.bottom < originalTools.top && originalTools.right <= originalCollapse.left)
            rule.onNodeWithText("Play", substring = false).assertIsDisplayed().assertIsEnabled()

            tools.performTouchInput { click(center) }
            rule.onNode(hasText("Caption", substring = false) and hasClickAction() and hasAnyAncestor(isPopup()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            val addCaption = rule.onNodeWithTag("gif-add-timed-caption")
            addCaption.performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.onNodeWithTag("gif-timed-caption-text").assertIsDisplayed()
            tapDialogAction("Cancel")
            rule.onNodeWithTag("gif-timed-caption-text").assertDoesNotExist()

            collapse.performTouchInput { click(center) }
            addCaption.assertDoesNotExist()
            val expand = rule.onNodeWithContentDescription("Expand tools").assertIsDisplayed().assertIsEnabled()
            assertEquals(originalCollapse, expand.fetchSemanticsNode().boundsInWindow)
            assertEquals(originalTools, tools.fetchSemanticsNode().boundsInWindow)
            expand.performTouchInput { click(center) }
            addCaption.performScrollTo().assertIsDisplayed().assertIsEnabled()
            assertEquals(options, rule.onNodeWithTag("workspace-options").fetchSemanticsNode().boundsInWindow)
            assertEquals(initial, rule.runOnIdle { latest })
            assertArrayEquals(original, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
        } finally {
            resolver.delete(uri, null, null)
        }
    }

    @Test fun mp4PlaysPausesAndSeeksThroughActualEditorControls() {
        val uri = publish(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "gz-editor-preview.mp4", "video/mp4") { out ->
            instrument.context.assets.open("gif_sample_2sec_h264.mp4").use { it.copyTo(out) }
        }
        val destination = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            "gz-editor-removed-frame-${UUID.randomUUID()}.gif", "image/gif") {}
        try {
            val sourceBytes = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
            val doc = VideoGifSource.document(context, uri)
            var latest = doc
            val holdUndoFirstFrame = AtomicBoolean(false)
            val undoFirstFrame = CompletableDeferred<Unit>()
            val releaseUndoFirstFrame = CompletableDeferred<Unit>()
            show(doc, destination, pausedPresentation = { frame ->
                if (frame == 0 && holdUndoFirstFrame.compareAndSet(true, false)) {
                    undoFirstFrame.complete(Unit)
                    releaseUndoFirstFrame.await()
                }
            }) { latest = it }
            waitFrame(1)
            val startedAt = SystemClock.elapsedRealtime()
            rule.onNodeWithText("Play").performClick()
            rule.waitUntil(15_000) {
                val native = rule.onAllNodesWithTag("gif-native-video").fetchSemanticsNodes().singleOrNull()
                val label = if (native != null && SemanticsProperties.ContentDescription in native.config)
                    native.config[SemanticsProperties.ContentDescription].singleOrNull() else null
                val frame = label?.substringAfterLast(' ')?.toIntOrNull() ?: 0
                frame >= 5
            }
            Log.i("GzGifTiming", "2 s, 8 fps MP4: Play to frame 5 or later = ${SystemClock.elapsedRealtime() - startedAt} ms")
            rule.onNodeWithText("Pause").performClick()
            rule.onNodeWithText("Play").assertIsDisplayed()
            rule.onNodeWithContentDescription("Scrub GIF frames").performSemanticsAction(
                androidx.compose.ui.semantics.SemanticsActions.SetProgress
            ) { it((GifVideoMath.frameCount(doc.video!!) - 1).toFloat()) }
            waitFrame(GifVideoMath.frameCount(doc.video!!))

            val removedIndex = 7
            fun tapMiddleFrameAction(expected: GifDocument, label: String, afterSeek: () -> Unit = {}) {
                val scrub = rule.onNodeWithContentDescription("Scrub GIF frames").performScrollTo().assertIsEnabled()
                val target = removedIndex.toFloat()
                fun progress() = scrub.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
                if (progress() != target) {
                    scrub.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(target)) }
                }
                afterSeek()
                val preview = hasContentDescription("GIF preview, frame ${removedIndex + 1}", substring = false)
                val action = hasText(label, substring = false) and isEnabled()
                try {
                    rule.waitUntil(15_000) {
                        rule.onAllNodes(preview).fetchSemanticsNodes().size == 1 &&
                            rule.onAllNodes(action).fetchSemanticsNodes().size == 1
                    }
                } catch (timeout: ComposeTimeoutException) {
                    val shown = rule.onAllNodesWithTag("gif-frame").fetchSemanticsNodes().map {
                        it.config.getOrNull(SemanticsProperties.ContentDescription)
                    }
                    val controlStates = rule.onAllNodesWithText(label, substring = false).fetchSemanticsNodes()
                        .map { isEnabled().matches(it) }
                    val trace = GifPreviewDiagnostics.snapshot().takeLast(18).joinToString {
                        "${it.generation}/${it.kind}/${it.frameIndex}"
                    }
                    throw AssertionError("$label at ${progress()} expected $target. Displayed $shown, " +
                        "enabled controls $controlStates. Preview events $trace", timeout)
                }
                assertEquals(target, progress(), 0f)
                rule.onNode(preview).assertIsDisplayed()
                rule.runOnIdle {
                    assertSame(expected, latest)
                    val ownedClip = requireNotNull(latest.video)
                    assertEquals(uri.toString(), ownedClip.uri)
                    assertEquals(875L, GifVideoMath.frameTimesMs(ownedClip)[removedIndex])
                }
                rule.onNode(action).performScrollTo().assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
            }
            tapMiddleFrameAction(doc, "Remove frame")
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Removing this frame would change the remaining timing or exceed the segment limits.")
                    .fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(doc, rule.runOnIdle { latest })

            // At half speed, each native 125 ms video visit is exactly 25 GIF centiseconds.
            rule.onNodeWithText("Playback", substring = false).performScrollTo().performClick()
            rule.onNodeWithText("50%", substring = false).performScrollTo().assertIsEnabled().performClick()
            rule.onNodeWithText("Timeline", substring = false).performScrollTo().performClick()
            val slowed = rule.runOnIdle { latest }
            val originalClip = requireNotNull(slowed.video)
            val nativeTimes = List(16) { it * 125L }
            assertEquals(nativeTimes, GifVideoMath.frameTimesMs(originalClip))
            assertEquals(List(16) { 250 }, GifVideoMath.frameDelaysMs(originalClip))

            rule.onNodeWithText("Caption", substring = false).performScrollTo().performClick()
            rule.onNodeWithTag("gif-add-timed-caption").performScrollTo().assertIsEnabled().performClick()
            rule.onNodeWithTag("gif-timed-caption-text").performTextReplacement("Final frame")
            rule.onNodeWithTag("gif-timed-caption-start").performTextReplacement("3.75")
            rule.onNodeWithTag("gif-timed-caption-end").performTextReplacement("4.00")
            rule.onNodeWithTag("gif-timed-caption-apply").assertIsEnabled().performClick()
            val captioned = rule.runOnIdle { latest }
            val caption = requireNotNull(captioned.timedCaptions).items.single()
            assertEquals(375L, caption.start)
            assertEquals(400L, caption.end)
            val finalPart = requireNotNull(captioned.captionSchedule()).periodParts(nativeTimes.lastIndex).single()
            assertEquals(caption, finalPart.caption)
            assertEquals(375L, finalPart.start)
            assertEquals(25, finalPart.delay)

            rule.onNodeWithText("Timeline", substring = false).performScrollTo().performClick()
            tapMiddleFrameAction(captioned, "Duplicate frame")
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Duplicating this frame would change a timed overlay's frame appearance.")
                    .fetchSemanticsNodes().isNotEmpty()
            }
            assertSame(captioned, rule.runOnIdle { latest })

            tapMiddleFrameAction(captioned, "Remove frame")
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Removing this frame would change a timed overlay on a remaining frame.")
                    .fetchSemanticsNodes().isNotEmpty()
            }
            assertSame(captioned, rule.runOnIdle { latest })
            holdUndoFirstFrame.set(true)
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            val restored = rule.runOnIdle { latest }
            assertEquals(slowed, restored)
            try {
                rule.waitUntil(15_000) { undoFirstFrame.isCompleted }
                tapMiddleFrameAction(restored, "Duplicate frame") {
                    assertTrue(releaseUndoFirstFrame.complete(Unit))
                }
            } finally {
                releaseUndoFirstFrame.complete(Unit)
            }
            val duplicateIndex = removedIndex + 1
            val duplicatedTimes = nativeTimes.toMutableList().apply { add(duplicateIndex, 875L) }
            rule.waitUntil(15_000) { rule.runOnIdle { latest.video?.schedule?.times == duplicatedTimes } }
            waitFrame(duplicateIndex + 1)
            val duplicated = rule.runOnIdle { latest }
            val duplicatedClip = requireNotNull(duplicated.video)
            val duplicateTrack = requireNotNull(duplicatedClip.segments).items
            assertEquals(originalClip.copy(segments = duplicatedClip.segments), duplicatedClip)
            assertEquals(List(17) { 250 }, GifVideoMath.frameDelaysMs(duplicatedClip))
            assertEquals(listOf(0L to 875L, 875L to 1000L, 875L to 1000L, 1000L to 2000L),
                duplicateTrack.map { it.startMs to it.endMs })
            assertEquals(4, duplicateTrack.map { it.id }.toSet().size)
            val visits = requireNotNull(duplicatedClip.schedule.segments)
            assertEquals(duplicateTrack[1].id, visits[removedIndex])
            assertEquals(duplicateTrack[2].id, visits[duplicateIndex])
            assertEquals(duplicated, GifStore.decode(GifStore.encode(duplicated)))
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            val removeSource = rule.runOnIdle { latest }
            assertEquals(slowed, removeSource)

            tapMiddleFrameAction(removeSource, "Remove frame")
            rule.waitUntil(15_000) { rule.runOnIdle { latest.video?.segments != null } }

            val edited = rule.runOnIdle { latest }
            val editedClip = requireNotNull(edited.video)
            val survivingTimes = nativeTimes.filterIndexed { index, _ -> index != removedIndex }
            assertEquals(survivingTimes, GifVideoMath.frameTimesMs(editedClip))
            assertEquals(List(15) { 250 }, GifVideoMath.frameDelaysMs(editedClip))
            assertEquals(originalClip.uri, editedClip.uri)
            val segments = requireNotNull(editedClip.segments).items
            assertEquals(listOf(0L to 875L, 1000L to 2000L), segments.map { it.startMs to it.endMs })
            assertEquals(2, segments.map { it.id }.toSet().size)
            val staticTrack = GifTimedCaptions(listOf(caption.copy(start = 0L)))
            val staticBefore = requireNotNull(restored.copy(timedCaptions = staticTrack).captionSchedule())
            val staticAfter = requireNotNull(edited.copy(timedCaptions = staticTrack).captionSchedule())
            assertTrue(staticBefore.preservesSurvivingAppearances(removedIndex, staticAfter))
            assertEquals(edited, GifStore.decode(GifStore.encode(edited)))
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            assertEquals(slowed, rule.runOnIdle { latest })
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            assertEquals(edited, rule.runOnIdle { latest })

            exportGif()
            rule.waitUntil(25_000) {
                rule.onAllNodesWithText("Edit saved GIF").fetchSemanticsNodes().isNotEmpty()
            }
            val bytes = requireNotNull(resolver.openInputStream(destination)).use { it.readBytes() }
            val metadata = GifSourceMetadata.read(bytes.inputStream(), destination.toString())
            assertEquals(32 to 24, metadata.width to metadata.height)
            assertEquals(List(15) { it * 250L }, metadata.sourceTimesMs)
            assertEquals(3750L, metadata.durationMs)
            assertDecodedVideoFrames(bytes, originalClip, survivingTimes, 250)
            assertArrayEquals(sourceBytes, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
        } finally {
            resolver.delete(destination, null, null)
            resolver.delete(uri, null, null)
        }
    }

    @Test fun fixedRateVideoFrameActionsKeepExactVisitsThroughNamedOpenAndExport() {
        val projectName = "Fixed-rate GIF ${UUID.randomUUID().toString().take(12)}"
        val source = publish(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "gz-fixed-rate.mp4", "video/mp4") { out ->
            instrument.context.assets.open("gif_sample_2sec_h264.mp4").use { it.copyTo(out) }
        }
        val destination = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "gz-fixed-rate.gif", "image/gif") {}
        try {
            fun bytes(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
            val sourceBytes = bytes(source)
            val original = VideoGifSource.document(context, source)
            var latest = original
            var publishes = 0
            show(original, destination) { latest = it; publishes++ }
            waitFrame(1)
            fun tab(name: String) = rule.onNode(hasText(name, substring = false) and hasClickAction())
                .performScrollTo().assertIsEnabled().performClick()
            tab("Playback")
            rule.onNodeWithText("10 FPS", substring = false).performScrollTo().assertIsEnabled().performClick()
            val fixed = rule.runOnIdle { latest }
            val fixedClip = requireNotNull(fixed.video)
            assertEquals(10, fixedClip.fps)
            val originalTimes = List(20) { it * 100L }
            assertEquals(originalTimes, fixedClip.schedule.times)

            tab("Timeline")
            fun editFrame(index: Int, label: String, expected: List<Long>): GifDocument {
                val scrub = rule.onNodeWithContentDescription("Scrub GIF frames").performScrollTo().assertIsEnabled()
                if (scrub.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current != index.toFloat()) {
                    scrub.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(index.toFloat())) }
                }
                waitFrame(index + 1)
                val action = hasText(label, substring = false) and isEnabled()
                rule.waitUntil(15_000) { rule.onAllNodes(action).fetchSemanticsNodes().size == 1 }
                rule.onNode(action).performScrollTo().assertIsDisplayed().performTouchInput { click(center) }
                rule.waitUntil(15_000) { rule.runOnIdle { latest.video?.schedule?.times == expected } }
                return rule.runOnIdle { latest }
            }
            val duplicatedTimes = originalTimes.toMutableList().apply { add(3, 200L) }
            val duplicated = requireNotNull(editFrame(2, "Duplicate frame", duplicatedTimes).video)
            assertEquals(List(21) { 100 }, duplicated.schedule.delays)
            assertNotEquals(duplicated.schedule.segments?.get(2), duplicated.schedule.segments?.get(3))
            val removed = editFrame(3, "Remove frame", originalTimes)
            assertEquals(List(20) { 100 }, removed.video?.schedule?.delays)
            val movedTimes = originalTimes.toMutableList().apply { this[2] = 300; this[3] = 200 }
            val moved = editFrame(2, "Move frame later", movedTimes)
            assertEquals(List(20) { 100 }, moved.video?.schedule?.delays)
            assertEquals(10, moved.video?.fps)
            assertEquals(source.toString(), moved.video?.uri)

            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            assertEquals(removed, rule.runOnIdle { latest })
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            assertEquals(moved, rule.runOnIdle { latest })

            rule.onNodeWithText("Options", substring = false).performClick()
            rule.onNodeWithText("Save project as…", substring = false).performClick()
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(projectName)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsEnabled().performClick()
            rule.waitUntil(15_000) {
                GifStore.loadNamed(context, projectName)?.content == moved &&
                    rule.onAllNodesWithText("Project saved", substring = false).fetchSemanticsNodes().isNotEmpty()
            }
            val beforeOpen = rule.runOnIdle { publishes }
            rule.onNodeWithText("Options", substring = false).performClick()
            rule.onNodeWithText("Open project…", substring = false).performClick()
            rule.onNode(hasText(projectName, substring = false) and hasAnyAncestor(isDialog()))
                .performScrollTo().assertIsEnabled().performClick()
            rule.waitUntil(15_000) { rule.runOnIdle { publishes > beforeOpen && latest == moved } }
            waitFrame(1)

            exportGif()
            rule.waitUntil(25_000) { rule.onAllNodesWithText("Edit saved GIF").fetchSemanticsNodes().isNotEmpty() }
            val encoded = bytes(destination)
            val output = GifSourceMetadata.read(encoded.inputStream(), destination.toString())
            assertEquals(originalTimes, output.sourceTimesMs)
            assertEquals(2_000L, output.durationMs)
            assertDecodedVideoFrames(encoded, fixedClip, movedTimes, 100)
            assertArrayEquals(sourceBytes, bytes(source))
        } finally {
            GifStore.deleteProject(context, projectName)
            resolver.delete(destination, null, null)
            resolver.delete(source, null, null)
        }
    }

    @Test fun portraitVideoPlaysAgainAfterTrimAndRapidScrub() {
        val uri = publish(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            "gz-portrait-motion.mp4", "video/mp4") { out ->
            instrument.context.assets.open("gif_portrait_motion_fixture.mp4").use { it.copyTo(out) }
        }
        val destination = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            "gz-portrait-edited.gif", "image/gif") {}
        try {
            val source = VideoGifSource.document(context, uri)
            val clip = requireNotNull(source.video)
            assertEquals(1080 to 1920, clip.width to clip.height)
            assertEquals(150, clip.sourceTimesMs.size)
            var latest = source
            show(source, destination) { latest = it }
            waitFrame(1)
            rule.onNodeWithText("Play").performClick()
            rule.waitUntil(15_000) {
                taggedFrame("gif-native-video") >= 12 || taggedFrame("gif-scheduled-video") >= 12
            }
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Play").fetchSemanticsNodes().isNotEmpty()
            }
            waitFrame(GifVideoMath.frameCount(clip))
            rule.onNodeWithContentDescription("Trim start and end").performScrollTo().performTouchInput {
                swipe(androidx.compose.ui.geometry.Offset(width * .04f, center.y),
                    androidx.compose.ui.geometry.Offset(width * .44f, center.y), 450)
            }
            rule.runOnIdle {
                val trimmed = requireNotNull(latest.video)
                assertTrue("Trim thumb did not move to the intended range: ${trimmed.startMs}",
                    trimmed.startMs in 1_700L..2_600L)
                assertEquals(clip.endMs, trimmed.endMs)
            }
            val reverseSequence = GifPreviewDiagnostics.snapshot().lastOrNull()?.sequence ?: 0L
            rule.onNodeWithText("Reverse").performClick()
            rule.onNodeWithText("Looks").performScrollTo().performClick()
            rule.onNodeWithText("B&W").performScrollTo().performClick()
            rule.onNodeWithText("Adjust").performScrollTo().performClick()
            rule.onNodeWithContentDescription("Adjust Exposure").performScrollTo().performTouchInput {
                swipe(center, center + androidx.compose.ui.geometry.Offset(width * .07f, 0f), 300)
            }
            rule.onNodeWithText("Timeline").performScrollTo().performClick()
            val scrub = rule.onNodeWithContentDescription("Scrub GIF frames").performScrollTo()
            scrub.performTouchInput {
                swipe(androidx.compose.ui.geometry.Offset(width * .06f, center.y),
                    androidx.compose.ui.geometry.Offset(width * .77f, center.y), 260)
                swipe(androidx.compose.ui.geometry.Offset(width * .77f, center.y),
                    androidx.compose.ui.geometry.Offset(width * .06f, center.y), 260)
            }
            scrub.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(0f) }
            waitFrame(1)
            val edited = rule.runOnIdle { latest }
            val reversed = requireNotNull(edited.video)
            assertTrue(reversed.reverse)
            assertEquals(-1f, edited.edits.grade.saturation, .001f)
            assertTrue("The Adjust slider did not apply exposure: ${edited.edits.grade.exposure}",
                edited.edits.grade.exposure in 0.1f..0.6f)

            // Evaluate the marker positions from the fixture's generating geometry,
            // independent of the reverse preview/export schedule.
            val forward = GifVideoMath.frameTimesMs(reversed.copy(reverse = false))
            val early = forward.first()
            val late = forward.last()
            fun markerAt(image: Bitmap, sourceMs: Long): Int {
                val width = minOf(image.width, image.height * 9 / 16)
                val height = minOf(image.height, image.width * 16 / 9)
                val x = (210.0 + 125.0 * sourceMs / 1_000) / 1080
                val y = (430.0 + 190.0 * sourceMs / 1_000) / 1920
                return image.getPixel((image.width - width) / 2 + (width * x).toInt(),
                    (image.height - height) / 2 + (height * y).toInt())
            }
            fun showsMarker(image: Bitmap, visibleAt: Long, clearAt: Long): Boolean {
                val marker = markerAt(image, visibleAt)
                val background = markerAt(image, clearAt)
                val channels = listOf(Color.red(marker), Color.green(marker), Color.blue(marker))
                return channels.min() > 175 && channels.max() - channels.min() <= 12 &&
                    Color.red(background) < 100
            }
            fun previewShowsMarker(visibleAt: Long, clearAt: Long): Boolean {
                val image = rule.onNodeWithTag("gif-frame").captureToImage().asAndroidBitmap()
                return try { showsMarker(image, visibleAt, clearAt) } finally { image.recycle() }
            }
            rule.waitUntil(15_000) { previewShowsMarker(late, early) }
            assertTrue("The paused reverse preview must prepare the first source frame before Play",
                GifPreviewDiagnostics.snapshot().any {
                    it.sequence > reverseSequence && it.kind == GifDiagnosticKind.FRAME_SETTLED &&
                        it.stage == GifDiagnosticStage.G4_SEEK && it.frameIndex == 0 &&
                        it.route == GifPreviewRoute.BITMAP_CODEC
                })

            fun sampleMotion(): List<Int> {
                val image = rule.onNodeWithTag("gif-frame").captureToImage().asAndroidBitmap()
                return try {
                    (1..13).flatMap { row ->
                        (1..7).map { column ->
                            val x = image.width / 4 + image.width * column / 16
                            val y = image.height / 12 + image.height * row / 17
                            Color.red(image.getPixel(x, y)) / 24
                        }
                    }
                } finally { image.recycle() }
            }
            val samples = mutableSetOf(sampleMotion())
            val startingSequence = GifPreviewDiagnostics.snapshot().lastOrNull()?.sequence ?: 0L
            val playStartedNanos = System.nanoTime()
            val playAt = SystemClock.elapsedRealtime()
            rule.onNodeWithText("Play").performClick()
            try {
                rule.waitUntil(6_000) {
                    if (taggedFrame("gif-frame") > 0) samples.add(sampleMotion())
                    samples.size >= 5
                }
            } finally {
                Log.i("GzGifTiming", "Trim + reverse + B&W, 1080x1920: ${samples.size} distinct visible samples in ${SystemClock.elapsedRealtime() - playAt}ms")
                val frames = GifPreviewDiagnostics.snapshot().filter {
                    it.sequence > startingSequence && it.stage == GifDiagnosticStage.G3_CONTINUOUS_PLAY &&
                        it.kind == GifDiagnosticKind.FRAME_SETTLED && it.route in setOf(
                            GifPreviewRoute.BITMAP_CODEC, GifPreviewRoute.BITMAP_RETRIEVER)
                }
                val timeline = frames.take(30).joinToString { frame ->
                    val elapsedMs = (frame.timestampNanos - playStartedNanos) / 1_000_000
                    val decodeMs = (frame.latencyNanos ?: 0L) / 1_000_000
                    "${frame.frameIndex}@${elapsedMs}ms/${decodeMs}ms"
                }
                Log.i("GzGifTiming", "Edited reverse decode (${frames.firstOrNull()?.route}): $timeline")
            }
            val count = GifVideoMath.frameCount(reversed)
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Play").fetchSemanticsNodes().isNotEmpty()
            }
            waitFrame(count)
            rule.waitUntil(15_000) { previewShowsMarker(early, late) }
            val playbackEnded = GifPreviewDiagnostics.snapshot().any {
                it.sequence > startingSequence && it.kind == GifDiagnosticKind.PLAYBACK_ENDED &&
                    it.frameIndex == count - 1 && it.route in setOf(
                        GifPreviewRoute.BITMAP_CODEC, GifPreviewRoute.BITMAP_RETRIEVER)
            }
            assertTrue("Edited reverse playback did not reach the original trim start", playbackEnded)

            rule.onNodeWithText("Canvas").performScrollTo().performClick()
            rule.onNodeWithText(GifSize.SMALL.label).performScrollTo().performClick()
            val exportSequence = GifPreviewDiagnostics.snapshot().lastOrNull()?.sequence ?: 0L
            val exportAt = SystemClock.elapsedRealtime()
            exportGif()
            rule.waitUntil(120_000) {
                rule.onAllNodesWithText("Edit saved GIF").fetchSemanticsNodes().isNotEmpty()
            }
            val exportMs = SystemClock.elapsedRealtime() - exportAt
            val saveLimitMs = 15_000L
            if (exportMs > saveLimitMs) {
                runCatching {
                    val report = instrument.uiAutomation.executeShellCommand("dumpsys -t 2 cpuinfo")
                    ParcelFileDescriptor.AutoCloseInputStream(report).bufferedReader().use { reader ->
                        reader.lineSequence().take(40).forEach { Log.i("GzGifTiming", "Guest CPU after Save: $it") }
                    }
                }.onFailure { Log.w("GzGifTiming", "Guest CPU report unavailable", it) }
            }
            val exportEvents = GifPreviewDiagnostics.snapshot().filter { it.sequence > exportSequence }
            val started = requireNotNull(exportEvents.firstOrNull { it.kind == GifDiagnosticKind.EXPORT_STARTED })
            val staged = requireNotNull(exportEvents.firstOrNull { it.kind == GifDiagnosticKind.EXPORT_STAGED })
            assertTrue(exportEvents.any { it.kind == GifDiagnosticKind.EXPORT_COMPLETED })
            val stagedMs = (staged.timestampNanos - started.timestampNanos) / 1_000_000
            val bytes = requireNotNull(resolver.openInputStream(destination)).use { it.readBytes() }
            val exported = GifSourceMetadata.read(bytes.inputStream(), destination.toString())
            assertEquals(180 to 320, exported.width to exported.height)
            assertEquals(count, exported.sourceTimesMs.size)
            val expectedDelays = GifVideoMath.frameDelaysMs(reversed)
            assertEquals(expectedDelays.sum().toLong(), exported.durationMs)
            assertEquals(expectedDelays, GifVideoMath.frameDelaysMs(exported))
            Log.i("GzGifTiming", "Edited export: ${exported.width}x${exported.height}, $count frames, ${exported.durationMs}ms duration, saved in ${exportMs}ms, staged in ${stagedMs}ms")
            val movie = requireNotNull(Movie.decodeByteArray(bytes, 0, bytes.size))
            val pixels = Bitmap.createBitmap(exported.width, exported.height, Bitmap.Config.ARGB_8888)
            try {
                val canvas = android.graphics.Canvas(pixels)
                movie.setTime(0)
                movie.draw(canvas, 0f, 0f)
                assertTrue("Saved GIF must begin at the late, B&W marker",
                    showsMarker(pixels, late, early))
                movie.setTime(movie.duration() - 5)
                movie.draw(canvas, 0f, 0f)
                assertTrue("Saved GIF must end at the early, B&W marker",
                    showsMarker(pixels, early, late))
            } finally { pixels.recycle() }
            rule.onNodeWithText("Edit saved GIF").performClick()
            rule.onNodeWithText("Discard", substring = false).performClick()
            rule.waitUntil(15_000) { latest.video?.uri == destination.toString() }
            rule.runOnIdle {
                assertTrue(requireNotNull(latest.video).isGif)
                assertEquals(count, GifVideoMath.frameCount(requireNotNull(latest.video)))
            }
            waitFrame(1)
            rule.waitUntil(15_000) { previewShowsMarker(late, early) }
            rule.onNodeWithText("Play").performClick()
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Play").fetchSemanticsNodes().isNotEmpty() &&
                    taggedFrame("gif-frame") == count
            }
            rule.waitUntil(15_000) { previewShowsMarker(early, late) }
            assertTrue("Saving the edited portrait GIF took ${exportMs}ms",
                exportMs <= saveLimitMs)
        } finally {
            resolver.delete(destination, null, null)
            resolver.delete(uri, null, null)
        }
    }

    @Test fun editedBitmapCodecMatchesRetrieverOnMetadataRotatedVideo() {
        val uri = publish(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "gz-edited-rotated.mp4", "video/mp4") { out ->
            instrument.context.assets.open("gif_phone_60fps_bframes.mp4").use { it.copyTo(out) }
        }
        try {
            val source = requireNotNull(VideoGifSource.document(context, uri).video)
            assertEquals(720 to 1280, source.width to source.height)
            val edited = source.copy(startMs = source.sourceTimesMs[10],
                endMs = source.sourceTimesMs[95], reverse = true)
            val at = GifVideoMath.frameTimesMs(edited).first()
            val actual = EditedVideoPreviewReader.open(context, edited) {}.use { it.frame(at, 480) }
            try {
                val expected = VideoGifSource.open(context, edited).use { it.frame(at, 480) }
                try {
                    assertEquals(270 to 480, actual.width to actual.height)
                    assertEquals(expected.width to expected.height, actual.width to actual.height)
                    fun rgb(color: Int) = listOf(Color.red(color), Color.green(color), Color.blue(color))
                    for (y in listOf(actual.height / 10, actual.height * 45 / 100)) {
                        val x = actual.width / 5
                        val delta = rgb(actual.getPixel(x, y)).zip(rgb(expected.getPixel(x, y)))
                            .sumOf { (a, b) -> kotlin.math.abs(a - b) }
                        assertTrue("Edited codec color/orientation differs at ($x, $y): $delta", delta < 60)
                    }
                    val cyan = actual.getPixel(actual.width / 5, actual.height / 10)
                    assertTrue(Color.red(cyan) < 80 && Color.green(cyan) > 170 && Color.blue(cyan) > 170)
                    val blue = actual.getPixel(actual.width / 5, actual.height * 45 / 100)
                    assertTrue(Color.red(blue) < 80 && Color.green(blue) < 80 && Color.blue(blue) > 170)
                } finally { expected.recycle() }
            } finally { actual.recycle() }

            val shortReverse = edited.copy(startMs = source.sourceTimesMs[75])
            val reverseTimes = GifVideoMath.frameTimesMs(shortReverse)
            val window = EditedVideoPreviewReader.ReversePreviewWindow()
            val paused = EditedVideoPreviewReader.open(context, shortReverse, reversePreviewWindow = window) {}
                .use { it.frame(reverseTimes[0], 480) }
            try {
                assertTrue("The prepared first frame must survive reader closure",
                    window.contains(source.sourceTimesMs.indexOf(reverseTimes[0])))
                assertTrue("The next reverse frame must also be prepared",
                    window.contains(source.sourceTimesMs.indexOf(reverseTimes[1])))
                EditedVideoPreviewReader.open(context, shortReverse, prefetchReverseFrames = true,
                    reversePreviewWindow = window) {}.use { reader ->
                    val resumed = reader.frame(reverseTimes[0], 480)
                    try {
                        assertTrue("The prepared first frame must preserve the paused pixels", paused.sameAs(resumed))
                    } finally { resumed.recycle() }
                }
            } finally { paused.recycle() }
        } finally { resolver.delete(uri, null, null) }
    }

    @Test fun editedVideoKeepsAdvancingAcrossReverseLookAndSpeedChanges() {
        val uri = publish(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            "gz-edited-preview.mp4", "video/mp4") { out ->
            instrument.context.assets.open("gif_sample_2sec_h264.mp4").use { it.copyTo(out) }
        }
        try {
            val startingSequence = GifPreviewDiagnostics.snapshot().lastOrNull()?.sequence ?: 0L
            val doc = VideoGifSource.document(context, uri)
            show(doc)
            waitFrame(1)
            var operationId = 0L
            rule.runOnIdle {
                operationId = requireNotNull(GifPreviewDiagnostics.snapshot().lastOrNull {
                    it.sequence > startingSequence &&
                        it.kind == GifDiagnosticKind.OPERATION_STARTED
                }).operationId
            }

            rule.onNodeWithText("Play").performClick()
            waitTaggedFrameAtLeast("gif-native-video", 4)
            rule.onNodeWithText("Pause").performClick()
            rule.onNodeWithContentDescription("Scrub GIF frames").performSemanticsAction(
                androidx.compose.ui.semantics.SemanticsActions.SetProgress
            ) { it(0f) }

            rule.onNodeWithText("Reverse").performClick()
            waitFrame(1)
            rule.onNodeWithText("Play").performClick()
            waitTaggedFrameAtLeast("gif-frame", 4)
            rule.onNodeWithText("Pause").performClick()

            rule.onNodeWithText("Looks").performScrollTo().performClick()
            rule.onNodeWithText("B&W").performScrollTo().performClick()
            rule.onNodeWithText("Timeline").performScrollTo().performClick()
            rule.onNodeWithContentDescription("Scrub GIF frames").performSemanticsAction(
                androidx.compose.ui.semantics.SemanticsActions.SetProgress
            ) { it(0f) }
            rule.waitUntil(15_000) {
                val gray = centerColor()
                kotlin.math.abs(Color.red(gray) - Color.green(gray)) < 12 &&
                    kotlin.math.abs(Color.green(gray) - Color.blue(gray)) < 12
            }
            rule.onNodeWithText("Play").performClick()
            waitTaggedFrameAtLeast("gif-frame", 4)
            rule.onNodeWithText("Pause").performClick()

            rule.onNodeWithText("Playback").performScrollTo().performClick()
            rule.onNodeWithText("200%").performScrollTo().performClick()
            rule.onNodeWithText("Timeline").performScrollTo().performClick()
            rule.onNodeWithContentDescription("Scrub GIF frames").performSemanticsAction(
                androidx.compose.ui.semantics.SemanticsActions.SetProgress
            ) { it(0f) }
            waitFrame(1)
            rule.onNodeWithText("Play").performClick()
            waitTaggedFrameAtLeast("gif-frame", 4)
            rule.onNodeWithText("Pause").performClick()

            rule.runOnIdle {
                val events = GifPreviewDiagnostics.snapshot().filter {
                    it.sequence > startingSequence && it.operationId == operationId
                }
                assertTrue(events.any {
                    it.kind == GifDiagnosticKind.PREVIEW_ROUTE_SELECTED &&
                        it.route == GifPreviewRoute.NATIVE_SOURCE
                })
                assertTrue(events.any {
                    it.kind == GifDiagnosticKind.PREVIEW_ROUTE_SELECTED &&
                        (it.route == GifPreviewRoute.BITMAP_CODEC || it.route == GifPreviewRoute.BITMAP_RETRIEVER)
                })
                val editedFrames = events.filter {
                    it.kind == GifDiagnosticKind.FRAME_SETTLED &&
                        (it.route == GifPreviewRoute.BITMAP_CODEC || it.route == GifPreviewRoute.BITMAP_RETRIEVER)
                }.mapNotNull { it.frameIndex }.distinct()
                assertTrue("Edited preview did not settle three distinct frames: $editedFrames",
                    editedFrames.size >= 3)
                assertFalse(events.any { it.kind == GifDiagnosticKind.PREVIEW_FAILED })
            }
        } finally {
            resolver.delete(uri, null, null)
        }
    }

}
