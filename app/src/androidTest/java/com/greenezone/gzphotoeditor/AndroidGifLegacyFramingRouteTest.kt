package com.greenezone.gzphotoeditor

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.GifAspect
import com.greenezone.gzphotoeditor.editor.GifCaptionAppearanceKey
import com.greenezone.gzphotoeditor.editor.GifCaptionAppearanceKeys
import com.greenezone.gzphotoeditor.editor.GifCaptionPlacement
import com.greenezone.gzphotoeditor.editor.GifCaptionTone
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifFit
import com.greenezone.gzphotoeditor.editor.GifMath
import com.greenezone.gzphotoeditor.editor.GifSize
import com.greenezone.gzphotoeditor.editor.GifStore
import com.greenezone.gzphotoeditor.editor.GifTimedCaption
import com.greenezone.gzphotoeditor.editor.GifTimedCaptions
import com.greenezone.gzphotoeditor.editor.GifVideoMath
import com.greenezone.gzphotoeditor.editor.VideoGifSource
import com.greenezone.gzphotoeditor.editor.correctedLegacyGifFraming
import com.greenezone.gzphotoeditor.ui.VideoGifScreen
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AndroidGifLegacyFramingRouteTest {
    @get:Rule val compose = createComposeRule()
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val target = instrument.targetContext

    @Test fun actualV4DisplayCopyPreviewsBothFramingsAndKeepsTheOriginalNamedBytes() {
        val sample = instrument.context.assets.open("gif_aspect_anamorphic.mp4").use { it.readBytes() }
        val region = Files.createTempDirectory(target.cacheDir.toPath(), "gz-legacy-framing-").toFile()
        val nonce = UUID.randomUUID().toString().take(8)
        val storage = object : ContextWrapper(target) {
            override fun getFilesDir(): File = File(region, "files").also { it.mkdirs() }
            override fun getCacheDir(): File = File(region, "cache").also { it.mkdirs() }
        }
        val currentName = "Legacy framing $nonce"
        val copyName = "Display copy $nonce"
        val source = publish(sample, nonce)
        try {
            val probed = VideoGifSource.document(storage, source)
            val decoded = requireNotNull(probed.video)
            assertEquals(180, decoded.width)
            assertEquals(256, requireNotNull(decoded.displayWidth))
            val oldPayload = JSONObject(GifStore.encode(probed.copy(
                size = GifSize.SMALL, fit = GifFit.FILL, forever = false, repeatCount = 3,
                video = decoded.copy(startMs = decoded.durationMs / 5, endMs = decoded.durationMs * 4 / 5,
                    fps = 12, speedPercent = 50, reverse = true)
            ))).apply {
                put("version", 4)
                getJSONObject("video").remove("displayWidth")
                getJSONObject("video").remove("displayHeight")
            }.toString()
            val savedFile = File(File(storage.filesDir, "gz_gif_projects").also { it.mkdirs() },
                Base64.getUrlEncoder().withoutPadding().encodeToString(currentName.toByteArray(Charsets.UTF_8)) + ".gzgif")
            savedFile.writeText(oldPayload)
            val old = requireNotNull(GifStore.loadNamed(storage, currentName))
            val upgraded = requireNotNull(correctedLegacyGifFraming(old.content, decoded))
            assertEquals(320 to 256, GifMath.dimensions(old.content))
            assertEquals(320 to 180, GifMath.dimensions(upgraded))
            assertNull(correctedLegacyGifFraming(old.content, decoded.copy(sourceTimesMs = listOf(0L))))
            val intentionalSquare = requireNotNull(correctedLegacyGifFraming(
                old.content.copy(aspect = GifAspect.SQUARE), decoded))
            assertEquals(GifAspect.SQUARE, intentionalSquare.aspect)
            assertEquals(320 to 320, GifMath.dimensions(intentionalSquare))

            val current = mutableStateOf(GifDocument())
            compose.setContent {
                CompositionLocalProvider(LocalContext provides storage) {
                    VideoGifScreen(current.value, { current.value = it }, {}, {}, {})
                }
            }
            command("workspace-command-open_project")
            tap(currentName)
            compose.waitUntil(15_000) { current.value == old.content }

            command("workspace-command-review_framing")
            waitText("Compare GIF framing")
            compose.onNodeWithContentDescription("Current GIF framing").assertIsDisplayed()
            compose.onNodeWithContentDescription("Corrected GIF framing").assertIsDisplayed()
            compose.onNodeWithText("320 × 256").assertIsDisplayed()
            compose.onNodeWithText("320 × 180").assertIsDisplayed()
            tap("Keep current")
            assertEquals(old.content, current.value)

            command("workspace-command-review_framing")
            waitText("Compare GIF framing")
            tap("Save corrected copy")
            waitText("Name corrected GIF copy")
            val nameInput = compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
            nameInput.performTextInput(currentName)
            tap("Save")
            waitText("Choose a different name to keep the existing project.")
            assertEquals(oldPayload, savedFile.readText())
            nameInput.performTextReplacement(copyName)
            tap("Save")
            waitText("Corrected copy saved")
            compose.waitUntil(15_000) { current.value == upgraded }

            val copied = requireNotNull(GifStore.loadNamed(storage, copyName))
            assertNotEquals(old.project.id, copied.project.id)
            assertEquals(upgraded, copied.content)
            assertEquals(GifVideoMath.frameTimesMs(requireNotNull(old.content.video)),
                GifVideoMath.frameTimesMs(requireNotNull(copied.content.video)))
            assertEquals(GifVideoMath.frameDelaysMs(requireNotNull(old.content.video)),
                GifVideoMath.frameDelaysMs(requireNotNull(copied.content.video)))
            compose.onNodeWithContentDescription("Undo").performClick()
            compose.waitUntil(15_000) { current.value == old.content }
            compose.onNodeWithContentDescription("Redo").performClick()
            compose.waitUntil(15_000) { current.value == upgraded }
            assertEquals(oldPayload, savedFile.readText())
            assertEquals(old, GifStore.loadNamed(storage, currentName))
            assertArrayEquals(sample, requireNotNull(target.contentResolver.openInputStream(source)).use { it.readBytes() })
        } finally {
            target.contentResolver.delete(source, null, null)
            region.deleteRecursively()
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun actualFramingComparisonKeepsTheInspectedCaptionKeyWithinTheSameSourceFrame() {
        val sample = instrument.context.assets.open("gif_aspect_anamorphic.mp4").use { it.readBytes() }
        val region = Files.createTempDirectory(target.cacheDir.toPath(), "gz-framing-caption-").toFile()
        val nonce = UUID.randomUUID().toString().take(8)
        val storage = object : ContextWrapper(target) {
            override fun getFilesDir(): File = File(region, "files").also { it.mkdirs() }
            override fun getCacheDir(): File = File(region, "cache").also { it.mkdirs() }
        }
        val source = publish(sample, nonce)
        try {
            val probed = VideoGifSource.document(storage, source)
            val clip = requireNotNull(probed.video)
            assertEquals(256, requireNotNull(clip.displayWidth))
            val key = GifCaptionAppearanceKey(2, GifCaptionPlacement.TOP, GifCaptionTone.CYAN)
            val cue = GifTimedCaption(UUID.randomUUID().toString(), "GZ CAPTION", 0, 12,
                GifCaptionPlacement.BOTTOM, GifCaptionAppearanceKeys(listOf(key)))
            val legacy = probed.copy(size = GifSize.SMALL, fit = GifFit.FILL,
                video = clip.copy(displayWidth = null, displayHeight = null, fps = 8),
                timedCaptions = GifTimedCaptions(listOf(cue)))
            val schedule = requireNotNull(legacy.captionSchedule())
            val first = requireNotNull(schedule.firstPartFor(cue.id))
            val keyed = requireNotNull(schedule.partForKey(cue, key))
            assertEquals(0, first.sourceIndex)
            assertEquals(first.sourceIndex, keyed.sourceIndex)
            assertTrue(keyed.start > first.start)
            assertEquals(GifCaptionTone.WHITE, requireNotNull(first.appearance).tone)
            assertEquals(GifCaptionTone.CYAN, requireNotNull(keyed.appearance).tone)
            val name = "Caption framing $nonce"
            assertTrue(GifStore.save(storage, name, legacy))
            val originalNamed = requireNotNull(GifStore.loadNamed(storage, name))

            val current = mutableStateOf(GifDocument())
            compose.setContent {
                CompositionLocalProvider(LocalContext provides storage) {
                    VideoGifScreen(current.value, { current.value = it }, {}, {}, {})
                }
            }
            command("workspace-command-open_project")
            tap(name)
            compose.waitUntil(15_000) { current.value == legacy }
            val descriptions = listOf("Current GIF framing", "Corrected GIF framing")
            fun topCyan(description: String): Int {
                val image = compose.onNodeWithContentDescription(description).assertIsDisplayed().captureToImage()
                val colors = image.toPixelMap()
                var count = 0
                for (y in 0 until image.height * 2 / 5) for (x in 0 until image.width) {
                    val pixel = colors[x, y]
                    if (pixel.red in .51f.. .64f && pixel.green >= .89f && pixel.blue >= .94f) count++
                }
                return count
            }

            command("workspace-command-review_framing")
            waitText("Compare GIF framing")
            val initial = descriptions.map(::topCyan)
            tap("Keep current")

            compose.onNodeWithText("Caption").performScrollTo().assertIsDisplayed().performClick()
            waitText("Preview key 1")
            compose.onNodeWithText("Preview key 1").performScrollTo().assertIsDisplayed()
                .performTouchInput { click(center) }
            command("workspace-command-review_framing")
            waitText("Compare GIF framing")
            val selected = descriptions.map(::topCyan)
            for (i in descriptions.indices) {
                assertTrue("${descriptions[i]} must show the chosen cyan top caption at the same source frame. " +
                    "Normal=${initial[i]}, key=${selected[i]}", selected[i] >= initial[i] + 4)
            }
            tap("Keep current")
            assertEquals(legacy, current.value)
            assertEquals(originalNamed, GifStore.loadNamed(storage, name))
            assertArrayEquals(sample, requireNotNull(target.contentResolver.openInputStream(source)).use { it.readBytes() })
        } finally {
            target.contentResolver.delete(source, null, null)
            region.deleteRecursively()
        }
    }

    private fun waitText(label: String) {
        compose.waitUntil(20_000) {
            compose.onAllNodesWithText(label, substring = false).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun tap(label: String) {
        waitText(label)
        compose.onNodeWithText(label, substring = false).assertIsDisplayed().performClick()
    }

    private fun command(tag: String) {
        compose.onNodeWithTag("workspace-options").assertIsDisplayed().performClick()
        val available = hasTestTag(tag) and isEnabled()
        compose.waitUntil(10_000) { compose.onAllNodes(available).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(available).assertIsDisplayed().performClick()
    }

    private fun publish(sample: ByteArray, nonce: String): Uri {
        val resolver = target.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-framing-$nonce.mp4")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/GzEditorTests")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri, "w")).use { it.write(sample) }
            check(resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) == 1)
            return uri
        } catch (failed: Throwable) {
            resolver.delete(uri, null, null)
            throw failed
        }
    }
}
