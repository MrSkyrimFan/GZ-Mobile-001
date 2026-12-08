package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CropFrame
import com.greenezone.gzphotoeditor.editor.CropRatio
import com.greenezone.gzphotoeditor.editor.EditDocument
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
import com.greenezone.gzphotoeditor.editor.GifVideoFingerprint
import com.greenezone.gzphotoeditor.editor.GifVideoMath
import com.greenezone.gzphotoeditor.editor.NativeWorkFiles
import com.greenezone.gzphotoeditor.editor.VideoGifSource
import com.greenezone.gzphotoeditor.editor.correctedLegacyGifFraming
import com.greenezone.gzphotoeditor.ui.GifRootRecoveryController
import com.greenezone.gzphotoeditor.ui.GifRootRecoveryStore
import com.greenezone.gzphotoeditor.ui.GifWorkspaceSession
import com.greenezone.gzphotoeditor.ui.VideoGifScreen
import com.greenezone.gzphotoeditor.ui.VideoGifScreenContent
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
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
            val correction = requireNotNull(correctedLegacyGifFraming(old.content, decoded))
            val upgraded = correction.copy(video = requireNotNull(correction.video).copy(fingerprint = fingerprint(sample)))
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

            rememberCurrentSource()
            waitText("Current source remembered. Save the project to keep its fingerprint.")
            assertEquals(old.content.copy(video = requireNotNull(old.content.video).copy(
                fingerprint = fingerprint(sample))), current.value)
            assertEquals(320 to 256, GifMath.dimensions(current.value))
            assertEquals(oldPayload, savedFile.readText())
            compose.onNodeWithContentDescription("Undo").performClick()
            compose.waitUntil(15_000) { current.value == old.content }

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
            val changed = widerSampleAspect(sample)
            replacePublishedBytes(source, changed)
            tap("Save")
            waitText("The original source changed after preview. Restore it and retry, or cancel and compare again.")
            assertNull(GifStore.loadNamed(storage, copyName))
            assertEquals(old.content, current.value)
            assertEquals(oldPayload, savedFile.readText())
            assertArrayEquals(changed, requireNotNull(target.contentResolver.openInputStream(source)).use { it.readBytes() })

            replacePublishedBytes(source, sample)
            tap("Retry")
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
            assertEquals(GifCaptionTone.WHITE, requireNotNull(first.appearance).primary.tone)
            assertEquals(GifCaptionTone.CYAN, requireNotNull(keyed.appearance).primary.tone)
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

    @Test fun rememberRefusesChangedDisplayGeometryWithIdenticalEncodedFramesAndTimestamps() {
        val original = instrument.context.assets.open("gif_aspect_anamorphic.mp4").use { it.readBytes() }
        val changed = widerSampleAspect(original)
        val region = Files.createTempDirectory(target.cacheDir.toPath(), "gz-remember-framing-").toFile()
        val nonce = UUID.randomUUID().toString().take(8)
        val storage = object : ContextWrapper(target) {
            override fun getFilesDir(): File = File(region, "files").also { it.mkdirs() }
            override fun getCacheDir(): File = File(region, "cache").also { it.mkdirs() }
        }
        val name = "Current framing $nonce"
        val source = publish(original, nonce)
        try {
            val originalFrames = encodedFrameWitnesses(source)
            assertEquals(24, originalFrames.size)
            assertEquals(24, originalFrames.map { it.first }.toSet().size)
            val opened = VideoGifSource.document(storage, source)
            val clip = requireNotNull(opened.video)
            assertEquals(180 to 144, clip.width to clip.height)
            assertEquals(256 to 144, clip.displayWidth to clip.displayHeight)
            assertNull(clip.fingerprint)
            assertTrue(GifStore.save(storage, name, opened))
            val originalNamed = requireNotNull(GifStore.loadNamed(storage, name))

            val current = mutableStateOf(GifDocument())
            val session = mutableStateOf(GifWorkspaceSession())
            compose.setContent {
                CompositionLocalProvider(LocalContext provides storage) {
                    VideoGifScreenContent(current.value, { current.value = it }, {}, {}, {},
                        session.value, { session.value = it })
                }
            }
            command("workspace-command-open_project")
            tap(name)
            compose.waitUntil(15_000) { current.value == opened && session.value.identity?.project == originalNamed.project }
            val openedSession = compose.runOnIdle { session.value }
            tap("Reverse")
            val edited = opened.copy(video = clip.copy(reverse = true))
            compose.waitUntil(15_000) { current.value == edited }
            compose.onNodeWithContentDescription("Undo").assertIsEnabled()
            compose.onNodeWithContentDescription("Redo").assertIsNotEnabled()

            replacePublishedBytes(source, changed)
            assertNotEquals(fingerprint(original), fingerprint(changed))
            assertEquals(originalFrames, encodedFrameWitnesses(source))
            val modified = VideoGifSource.inspect(storage, source)
            assertEquals(clip.width to clip.height, modified.width to modified.height)
            assertEquals(clip.durationMs, modified.durationMs)
            assertEquals(clip.sourceTimesMs, modified.sourceTimesMs)
            assertEquals(320 to 144, modified.displayWidth to modified.displayHeight)

            rememberCurrentSource()
            waitText("The source timing or geometry changed since this edit was opened. Your edits are unchanged.")
            compose.runOnIdle {
                assertEquals(edited, current.value)
                assertNull(current.value.video?.fingerprint)
            }
            compose.onNodeWithContentDescription("Undo").assertIsEnabled()
            compose.onNodeWithContentDescription("Redo").assertIsNotEnabled()
            assertEquals(originalNamed, GifStore.loadNamed(storage, name))
            assertArrayEquals(changed, requireNotNull(target.contentResolver.openInputStream(source)).use { it.readBytes() })

            replacePublishedBytes(source, original)
            rememberCurrentSource()
            waitText("Current source remembered. Save the project to keep its fingerprint.")
            val remembered = edited.copy(video = requireNotNull(edited.video).copy(fingerprint = fingerprint(original)))
            compose.runOnIdle {
                assertEquals(remembered, current.value)
                assertEquals(openedSession.identity, session.value.identity)
                assertEquals(openedSession.contentRevision + 2, session.value.contentRevision)
                assertEquals(openedSession.history.undo.map { it.document } + listOf(opened, edited),
                    session.value.history.undo.map { it.document })
                assertTrue(session.value.history.redo.isEmpty())
            }
            assertEquals(originalNamed, GifStore.loadNamed(storage, name))

            compose.onNodeWithContentDescription("Undo").performClick()
            compose.waitUntil(15_000) { current.value == edited }
            compose.onNodeWithContentDescription("Undo").performClick()
            compose.waitUntil(15_000) { current.value == opened }
            compose.onNodeWithContentDescription("Redo").performClick()
            compose.waitUntil(15_000) { current.value == edited }
            compose.onNodeWithContentDescription("Redo").performClick()
            compose.waitUntil(15_000) { current.value == remembered }
        } finally {
            target.contentResolver.delete(source, null, null)
            region.deleteRecursively()
        }
    }

    @Test fun restoredExactLocatorCanAdoptAuthoredLegacyFraming() =
        verifyLegacyFramingRelink(moved = false)

    @Test fun movedExactOriginalCanAdoptAuthoredLegacyFraming() =
        verifyLegacyFramingRelink(moved = true)

    private fun verifyLegacyFramingRelink(moved: Boolean) {
        val sample = instrument.context.assets.open("gif_aspect_anamorphic.mp4").use { it.readBytes() }
        val region = Files.createTempDirectory(target.cacheDir.toPath(), "gz-framing-relink-").toFile()
        val sourceRoot = File(target.filesDir, "collage-package-sources-v1")
        check(sourceRoot.isDirectory || sourceRoot.mkdirs())
        val media = Files.createTempDirectory(sourceRoot.toPath(), "gif-framing-relink-").toFile()
        val storage = object : ContextWrapper(target) {
            override fun getFilesDir(): File = File(region, "files").also { it.mkdirs() }
            override fun getCacheDir(): File = File(region, "cache").also { it.mkdirs() }
        }
        val original = File(media, "original.mp4")
        val source = FileProvider.getUriForFile(target, "${target.packageName}.nativework", original)
        val suppliedFile = if (moved) File(media, "relocated.mp4") else original
        val supplied = FileProvider.getUriForFile(target, "${target.packageName}.nativework", suppliedFile)
        val legacyName = "Legacy viewport"
        val rememberedName = "Remembered viewport"
        val copyName = "Corrected viewport"
        val mounted = mutableStateOf(false)
        val current = mutableStateOf(GifDocument())
        val session = mutableStateOf(GifWorkspaceSession())
        val recovery = GifRootRecoveryController(storage)
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
                    check(contract is ActivityResultContracts.OpenDocument)
                    dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(supplied))
                }
            }
        }
        fun projectFile(name: String): File {
            val key = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8))
            val folder = File(storage.filesDir, "gz_gif_projects").also { it.mkdirs() }
            return File(folder, "$key.gzgif")
        }

        try {
            original.writeBytes(sample)
            val inspected = VideoGifSource.inspect(storage, source)
            val viewport = EditDocument(quarterTurns = 1, crop = CropRatio.FREE,
                cropFrame = CropFrame(.125f, .25f, .875f, .75f))
            val legacy = GifDocument(size = GifSize.SOURCE, fit = GifFit.FILL, aspect = GifAspect.SQUARE,
                edits = viewport, forever = false, repeatCount = 3,
                video = inspected.copy(displayWidth = null, displayHeight = null, startMs = inspected.durationMs / 5,
                    endMs = inspected.durationMs * 4 / 5, fps = 12, speedPercent = 50, reverse = true))
            val legacyPayload = JSONObject(GifStore.encode(legacy)).put("version", 4).toString()
            projectFile(legacyName).writeText(legacyPayload)
            val old = requireNotNull(GifStore.loadNamed(storage, legacyName))
            assertEquals(legacy, old.content)
            val remembered = legacy.copy(video = requireNotNull(legacy.video).copy(fingerprint = fingerprint(sample)))
            assertTrue(GifStore.save(storage, rememberedName, remembered))
            val rememberedBytes = projectFile(rememberedName).readBytes()
            val rememberedProject = requireNotNull(GifStore.loadNamed(storage, rememberedName))
            val rebound = remembered.copy(video = requireNotNull(remembered.video).copy(uri = supplied.toString()))
            val upgraded = requireNotNull(correctedLegacyGifFraming(rebound, inspected.copy(uri = supplied.toString())))
            assertEquals(180 to 180, GifMath.dimensions(remembered))
            assertEquals(256 to 256, GifMath.dimensions(upgraded))
            assertTrue(original.delete())

            compose.setContent {
                if (mounted.value) {
                    CompositionLocalProvider(LocalContext provides storage, LocalActivityResultRegistryOwner provides picker) {
                        LaunchedEffect(recovery) { recovery.run() }
                        VideoGifScreenContent(current.value, { current.value = it }, {}, {}, {},
                            session.value, { session.value = it }, rootRecovery = recovery)
                    }
                }
            }
            compose.runOnIdle { mounted.value = true }
            command("workspace-command-open_project")
            tap(rememberedName)
            waitText("The remembered source is unavailable. Relink it from Options.")
            val opened = compose.runOnIdle {
                assertEquals(remembered, current.value)
                assertEquals(rememberedProject.project, session.value.identity?.project)
                session.value
            }
            compose.onNodeWithTag("gif-frame").assertDoesNotExist()
            command("workspace-command-review_framing")
            waitText("This source has no verified display correction for the saved timeline.")
            compose.onNodeWithText("Compare GIF framing").assertDoesNotExist()

            suppliedFile.writeBytes(widerSampleAspect(sample))
            command("workspace-command-verify_gif_source")
            waitText("This file differs from the remembered source. Your edits are unchanged.")
            compose.runOnIdle {
                assertEquals(opened, session.value)
                assertEquals(remembered, current.value)
            }
            compose.onNodeWithTag("gif-frame").assertDoesNotExist()

            suppliedFile.writeBytes(sample)
            command("workspace-command-verify_gif_source")
            waitText("Original source relinked. Timing and edits are kept.")
            compose.waitUntil(20_000) { compose.onNodeWithTag("gif-frame").isDisplayed() }
            val relocated = compose.runOnIdle {
                assertEquals(rebound, current.value)
                if (moved) {
                    val identity = requireNotNull(session.value.identity)
                    val relink = identity.videoRelinks.single()
                    assertEquals(requireNotNull(opened.identity).copy(videoRelinks = listOf(relink)), identity)
                    assertEquals(supplied.toString(), relink.uri)
                    assertEquals(listOf(source.toString()), relink.replaced.toList())
                    assertEquals(fingerprint(sample), relink.fingerprint)
                    assertFalse(relink.isGif)
                } else assertEquals(opened, session.value)
                session.value
            }
            if (moved) {
                assertNotEquals(source, supplied)
                assertFalse(original.exists())
            }

            command("workspace-command-review_framing")
            waitText("Compare GIF framing")
            compose.onNodeWithContentDescription("Current GIF framing").assertIsDisplayed()
            compose.onNodeWithContentDescription("Corrected GIF framing").assertIsDisplayed()
            compose.onNodeWithText("180 × 180").assertIsDisplayed()
            compose.onNodeWithText("256 × 256").assertIsDisplayed()
            tap("Save corrected copy")
            waitText("Name corrected GIF copy")
            compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(copyName)
            tap("Save")
            waitText("Corrected copy saved")

            val saved = requireNotNull(GifStore.loadNamed(storage, copyName))
            assertNotEquals(rememberedProject.project.id, saved.project.id)
            assertEquals(upgraded, saved.content)
            assertEquals(viewport, saved.content.edits)
            assertEquals(GifAspect.SQUARE, saved.content.aspect)
            val keptClip = requireNotNull(remembered.video)
            val upgradedClip = requireNotNull(saved.content.video)
            assertEquals(GifVideoMath.frameTimesMs(keptClip), GifVideoMath.frameTimesMs(upgradedClip))
            assertEquals(GifVideoMath.frameDelaysMs(keptClip), GifVideoMath.frameDelaysMs(upgradedClip))
            val adopted = compose.runOnIdle {
                assertEquals(saved.content, current.value)
                assertEquals(saved.project, session.value.identity?.project)
                assertNotEquals(opened.identity?.ownerId, session.value.identity?.ownerId)
                session.value
            }
            compose.waitUntil(20_000) {
                GifRootRecoveryStore.read(storage).draft?.capture?.session?.identity == adopted.identity
            }
            val checkpoint = requireNotNull(GifRootRecoveryStore.read(storage).draft)
            GifRootRecoveryStore.verify(storage, checkpoint) {}
            assertEquals(saved.content, checkpoint.capture.document)
            assertEquals(adopted.contentRevision, checkpoint.capture.revision)
            assertEquals(relocated.identity, checkpoint.capture.session.history.undo.last().identity)
            assertEquals(rebound, checkpoint.capture.session.history.undo.last().document)
            assertEquals(old, GifStore.loadNamed(storage, legacyName))
            assertEquals(legacyPayload, projectFile(legacyName).readText())
            assertEquals(rememberedProject, GifStore.loadNamed(storage, rememberedName))
            assertArrayEquals(rememberedBytes, projectFile(rememberedName).readBytes())
            assertArrayEquals(sample, suppliedFile.readBytes())
            if (moved) assertFalse(original.exists())
        } finally {
            if (mounted.value) {
                compose.runOnIdle { mounted.value = false }
                compose.waitForIdle()
            }
            media.deleteRecursively()
            region.deleteRecursively()
        }
    }

    private fun rememberCurrentSource() {
        compose.onNodeWithTag("workspace-options").assertIsDisplayed().performClick()
        tap("Remember this source…")
    }

    private fun fingerprint(bytes: ByteArray) = GifVideoFingerprint(NativeWorkFiles.digest(bytes), bytes.size.toLong())

    private fun replacePublishedBytes(uri: Uri, bytes: ByteArray) {
        requireNotNull(target.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
    }

    private fun encodedFrameWitnesses(uri: Uri): List<Pair<Long, String>> {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(target, uri, null)
            val videoTrack = (0 until extractor.trackCount).single { track ->
                extractor.getTrackFormat(track).getString(MediaFormat.KEY_MIME) == "video/avc"
            }
            extractor.selectTrack(videoTrack)
            // The fixture is 7,584 bytes total, so this holds every individual sample.
            val buffer = ByteBuffer.allocate(8192)
            return buildList {
                do {
                    buffer.clear()
                    val size = extractor.readSampleData(buffer, 0)
                    check(size > 0)
                    add(extractor.sampleTime to NativeWorkFiles.digest(buffer.array().copyOf(size)))
                } while (extractor.advance())
            }
        } finally {
            extractor.release()
        }
    }

    private fun widerSampleAspect(original: ByteArray): ByteArray {
        val data = ByteBuffer.wrap(original.copyOf())
        // The repo's generated AVC fixture stores 64:45 in both pasp and the SPS
        // extended-SAR VUI. Change both paths to 16:9 without changing box or NAL lengths.
        assertEquals(0x70617370, data.getInt(605)) // pasp
        assertEquals(64, data.getInt(609))
        assertEquals(45, data.getInt(613))
        assertEquals(0x61766343, data.getInt(547)) // avcC
        assertEquals(0x010000b4, data.getInt(570))
        data.putInt(609, 16)
        data.putInt(613, 9)
        data.putInt(570, 0x00400024)

        // Keep the track header's display width in sync. It uses 16.16 fixed point.
        assertEquals(0x746b6864, data.getInt(160)) // tkhd
        assertEquals(256 shl 16, data.getInt(240))
        data.putInt(240, 320 shl 16)
        return data.array()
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
