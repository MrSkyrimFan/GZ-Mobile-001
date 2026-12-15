package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.Density
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.GifCaptionAppearanceKey
import com.greenezone.gzphotoeditor.editor.GifCaptionAppearanceKeys
import com.greenezone.gzphotoeditor.editor.GifCaptionPlacement
import com.greenezone.gzphotoeditor.editor.GifCaptionTone
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifSize
import com.greenezone.gzphotoeditor.editor.GifStore
import com.greenezone.gzphotoeditor.editor.GifTimedCaption
import com.greenezone.gzphotoeditor.editor.GifTimedCaptions
import com.greenezone.gzphotoeditor.editor.NamedProjectRef
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.ui.GifMakerScreenContent
import com.greenezone.gzphotoeditor.ui.GifWorkspaceSession
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The real legacy-photo player must use the same centisecond holds as its exported GIF. */
@RunWith(AndroidJUnit4::class)
class GifLegacyTimingTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val target get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver get() = target.contentResolver
    private val media = mutableListOf<Uri>()
    @Volatile private var current = GifDocument()
    @Volatile private var retained = GifWorkspaceSession()

    @Test fun legacyOffGridPreviewMatchesOutput() = verifyLegacyTiming(105)

    @Test fun onGridPreviewKeepsExactTiming() = verifyLegacyTiming(110)

    @OptIn(ExperimentalTestApi::class)
    @Test fun timedPhotoCaptionKeepsOverLimitDraftEditableAndReopensExactCue() {
        val folder = Files.createTempDirectory(target.cacheDir.toPath(), "gif-timed-caption-").toFile()
        val storage = object : ContextWrapper(rule.activity) { override fun getFilesDir(): File = folder }
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val picker = ExportPicker()
        var bodyFailure: Throwable? = null
        try {
            val originals = listOf(Color.RED, Color.BLUE).mapIndexed { index, color ->
                val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
                val encoded = try {
                    bitmap.eraseColor(color)
                    ByteArrayOutputStream().also { stream ->
                        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
                    }.toByteArray()
                } finally { bitmap.recycle() }
                publish("timed-caption-$index.png", "image/png", encoded) to encoded
            }
            val cue = GifTimedCaption(
                id = UUID.randomUUID().toString(), text = "Starting cue", start = 10L, end = 90L,
                appearanceKeys = GifCaptionAppearanceKeys(listOf(
                    GifCaptionAppearanceKey(20L, GifCaptionPlacement.TOP, GifCaptionTone.CYAN)
                ))
            )
            val original = GifDocument(
                frames = originals.map { it.first.toString() }, delayMs = 600, size = GifSize.SMALL,
                forever = false, timedCaptions = GifTimedCaptions(listOf(cue))
            )
            val name = "Timed text owner"
            assertTrue(GifStore.save(storage, name, original))
            val baseline = requireNotNull(GifStore.loadNamed(storage, name))
            assertEquals(original, baseline.content)
            val projectKey = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8))
            val namedFile = File(storage.filesDir, "gz_gif_projects/$projectKey.gzgif")
            current = GifDocument()
            retained = GifWorkspaceSession()

            rule.setContent {
                if (mounted.value) key(generation.intValue) {
                    var document by remember { mutableStateOf(GifDocument()) }
                    var session by remember { mutableStateOf(GifWorkspaceSession()) }
                    val density = LocalDensity.current
                    CompositionLocalProvider(
                        LocalContext provides storage,
                        LocalDensity provides Density(density.density, fontScale = 2f),
                        LocalActivityResultRegistryOwner provides picker
                    ) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            GifMakerScreenContent(document, { document = it; current = it }, {}, {},
                                session, { session = it; retained = it })
                        }
                    }
                }
            }
            openNamed(name, original)
            awaitPreview(Color.RED)
            assertEquals(baseline.project, retained.identity?.project)

            val dialog = hasAnyAncestor(isDialog())
            val input = rule.onNode(hasTestTag("gif-timed-caption-text") and dialog)
            val apply = rule.onNode(hasTestTag("gif-timed-caption-apply") and dialog)
            val cancel = rule.onNode(hasText("Cancel", substring = false) and hasClickAction() and dialog)

            fun editCue() {
                selectTool("Captions")
                rule.onNodeWithTag("gif-edit-timed-overlay-${cue.id}")
                    .performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                input.assertIsDisplayed()
            }

            fun expectDraft(expected: String) {
                assertEquals("The field must retain the entire draft", expected,
                    input.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            }

            fun expectBlocked(expected: String, guidance: String) {
                expectDraft(expected)
                apply.assertIsNotEnabled()
                val message = rule.onNode(hasText(guidance, substring = false) and dialog)
                message.performScrollTo().assertIsDisplayed()
                    .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            }

            fun expectOverLimit(expected: String) {
                expectBlocked(expected, "Shorten the caption to apply.")
                rule.onNode(hasText("1 over the 100-unit limit.", substring = false) and dialog)
                    .performScrollTo().assertIsDisplayed()
            }

            fun applyText(text: String): GifDocument {
                expectDraft(text)
                apply.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                val expected = original.copy(timedCaptions = GifTimedCaptions(listOf(cue.copy(text = text))))
                rule.waitUntil(15_000) {
                    current == expected && rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
                }
                return expected
            }

            fun cancelAndVerify(
                expected: GifDocument, checkpoint: GifWorkspaceSession, project: NamedProjectRef, recipe: ByteArray
            ) {
                cancel.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                rule.waitUntil(15_000) { rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
                rule.runOnIdle {
                    assertEquals(expected, current)
                    assertEquals(checkpoint.identity, retained.identity)
                    assertEquals(checkpoint.history, retained.history)
                    assertEquals(checkpoint.contentRevision, retained.contentRevision)
                }
                assertEquals(project, GifStore.loadNamed(storage, name)?.project)
                assertArrayEquals(recipe, namedFile.readBytes())
            }

            fun saveAndReopen(expected: GifDocument, previous: NamedProjectRef): NamedProjectRef {
                val previousOwner = requireNotNull(retained.identity).ownerId
                option("Save project")
                rule.waitUntil(20_000) {
                    val saved = GifStore.loadNamed(storage, name)
                    saved != null && saved.content == expected && saved.project.id == previous.id &&
                        saved.project.version != previous.version && retained.identity?.project == saved.project &&
                        rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
                }
                val saved = requireNotNull(GifStore.loadNamed(storage, name))
                val recipe = namedFile.readBytes()
                assertArrayEquals(GifStore.encode(expected).toByteArray(Charsets.UTF_8), recipe)
                assertEquals(13, JSONObject(recipe.toString(Charsets.UTF_8)).getInt("version"))

                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
                rule.runOnIdle {
                    current = GifDocument()
                    retained = GifWorkspaceSession()
                    generation.intValue++
                    mounted.value = true
                }
                openNamed(name, expected)
                rule.waitUntil(15_000) {
                    retained.identity?.let { it.ownerId != previousOwner && it.project == saved.project } == true
                }
                awaitPreview(Color.RED)
                rule.runOnIdle {
                    assertEquals(expected, current)
                    assertEquals(expected.timedCaptions?.items?.single(), current.timedCaptions?.items?.single())
                    assertEquals(expected, retained.identity?.baseline)
                }
                assertEquals(saved, GifStore.loadNamed(storage, name))
                assertArrayEquals(recipe, namedFile.readBytes())
                originals.forEach { (uri, originalBytes) -> assertArrayEquals(originalBytes, bytes(uri)) }
                return saved.project
            }

            val emoji = "\uD83D\uDE42"
            val prefix = "a".repeat(49)
            val suffix = "z".repeat(49)
            val exactFit = prefix + suffix + emoji
            val overLimitPaste = "a".repeat(99) + emoji
            assertEquals(100, exactFit.length)
            assertEquals(101, overLimitPaste.length)
            editCue()
            input.performTextReplacement(exactFit)
            val firstDocument = applyText(exactFit)
            val first = saveAndReopen(firstDocument, baseline.project)
            val firstRecipe = namedFile.readBytes()
            val firstSession = rule.runOnIdle { retained }

            editCue()
            input.performTextClearance()
            expectDraft("")
            apply.assertIsNotEnabled()
            input.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))
            val emptyGuidance = rule.onNode(hasText("Enter caption text to apply.", substring = false) and dialog)
            emptyGuidance.performScrollTo().assertIsDisplayed()
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

            val onlySpaces = "   "
            input.performTextReplacement(onlySpaces)
            expectBlocked(onlySpaces, "Remove spaces or line breaks from the start or end.")

            val leadingWhitespace = " " + cue.text
            input.performTextReplacement(leadingWhitespace)
            expectBlocked(leadingWhitespace, "Remove spaces or line breaks from the start or end.")
            input.performTextReplacement(overLimitPaste)
            expectOverLimit(overLimitPaste)
            cancelAndVerify(firstDocument, firstSession, first, firstRecipe)

            editCue()
            expectDraft(exactFit)
            input.performTextInputSelection(TextRange(prefix.length))
            input.performTextInput("X")
            val inserted = prefix + "X" + suffix + emoji
            expectOverLimit(inserted)
            val firstSuffixIndex = prefix.length + 1
            input.performTextInputSelection(TextRange(firstSuffixIndex, firstSuffixIndex + 1))
            input.assertIsFocused().performKeyInput { pressKey(Key.Backspace) }
            val corrected = prefix + "X" + suffix.drop(1) + emoji
            assertEquals(100, corrected.length)
            val correctedDocument = applyText(corrected)
            val second = saveAndReopen(correctedDocument, first)
            assertEquals(baseline.project.id, second.id)
            assertNotEquals(first.version, second.version)

            val correctedSession = rule.runOnIdle { retained }
            val correctedRecipe = namedFile.readBytes()
            editCue()
            expectDraft(corrected)
            cancelAndVerify(correctedDocument, correctedSession, second, correctedRecipe)
        } catch (failure: Throwable) {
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

    @Suppress("DEPRECATION")
    private fun verifyLegacyTiming(storedDelay: Int) {
        val folder = Files.createTempDirectory(target.cacheDir.toPath(), "gif-legacy-clock-").toFile()
        val storage = object : ContextWrapper(rule.activity) { override fun getFilesDir(): File = folder }
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val picker = ExportPicker()
        var bodyFailure: Throwable? = null
        try {
            val originals = listOf(Color.RED, Color.GREEN, Color.BLUE).mapIndexed { index, color ->
                val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
                val encoded = try {
                    bitmap.eraseColor(color)
                    java.io.ByteArrayOutputStream().also {
                        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }.toByteArray()
                } finally { bitmap.recycle() }
                publish("clock-$index.png", "image/png", encoded) to encoded
            }
            val sentinel = byteArrayOf(17, 37, 57)
            val output = publish("clock-output.gif", "image/gif", sentinel)
            val verifiedOutput = publish("clock-verified.gif", "image/gif", sentinel)
            val initial = GifDocument(frames = originals.map { it.first.toString() },
                delayMs = storedDelay, size = GifSize.SMALL, forever = false)
            val seedName = "Legacy $storedDelay timing"
            val savedName = "Saved $storedDelay repeats"
            assertLegacy(initial, storedDelay)
            assertTrue(GifStore.save(storage, seedName, initial))
            val seed = requireNotNull(GifStore.loadNamed(storage, seedName))
            assertEquals(initial, seed.content)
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
            openNamed(seedName, initial)
            awaitPreview(Color.RED)

            selectTool("Timing")
            rule.onNodeWithText("Repeat…", substring = false).performScrollTo().assertIsEnabled().performClick()
            rule.onNode(hasSetTextAction()).performTextReplacement("19")
            rule.onNodeWithText("Apply repeats", substring = false).assertIsEnabled().performClick()
            val edited = initial.copy(repeatCount = 19)
            rule.waitUntil(15_000) { current == edited }
            assertLegacy(current, storedDelay)
            rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(initial, current) }
            rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(edited, current) }
            assertEquals(seed, GifStore.loadNamed(storage, seedName))

            option("Save project as…")
            rule.onNode(hasSetTextAction()).performTextReplacement(savedName)
            rule.onNodeWithText("Save", substring = false).assertIsEnabled().performClick()
            rule.waitUntil(20_000) {
                GifStore.loadNamed(storage, savedName)?.content == edited &&
                    retained.identity?.project?.name == savedName
            }
            val saved = requireNotNull(GifStore.loadNamed(storage, savedName))
            val previousOwner = requireNotNull(retained.identity).ownerId
            assertLegacy(saved.content, storedDelay)
            assertEquals(seed, GifStore.loadNamed(storage, seedName))

            // A fresh editor/session opens the actual named legacy record, with no in-memory timeline.
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            rule.runOnIdle {
                current = GifDocument()
                retained = GifWorkspaceSession()
                generation.intValue++
                mounted.value = true
            }
            openNamed(savedName, edited)
            rule.waitUntil(15_000) {
                retained.identity?.project == saved.project &&
                    retained.identity?.ownerId != previousOwner
            }
            selectTool("Photos")
            rule.onNodeWithText("Photo 1", substring = false).performScrollTo().assertIsEnabled().performClick()
            awaitPreview(Color.RED)

            val autoAdvance = rule.mainClock.autoAdvance
            try {
                rule.mainClock.autoAdvance = false
                rule.onNodeWithText("▶ Play", substring = false).assertIsEnabled().performClick()
                rule.mainClock.advanceTimeByFrame()
                rule.onNodeWithText("Pause", substring = false).assertExists()
                // Twenty cycles of three 110 ms output holds last 6,600 ms. Raw 105 ms
                // playback ends at 6,300 ms. This wide virtual-time gap avoids 5 ms wall-clock tests.
                rule.mainClock.advanceTimeBy(6_400L)
                rule.onNodeWithText("Pause", substring = false).assertExists()
                rule.onNodeWithText("▶ Play", substring = false).assertDoesNotExist()
                rule.mainClock.advanceTimeBy(304L)
                rule.onNodeWithText("▶ Play", substring = false).assertExists()
                rule.onNodeWithText("Pause", substring = false).assertDoesNotExist()
            } finally {
                rule.mainClock.autoAdvance = autoAdvance
            }
            awaitPreview(Color.BLUE)
            rule.runOnIdle { assertEquals(edited, current) }
            assertEquals(saved, GifStore.loadNamed(storage, savedName))
            assertEquals(seed, GifStore.loadNamed(storage, seedName))

            option("Export GIF…")
            rule.waitUntil(45_000) { picker.exportCount == 1 }
            assertArrayEquals(sentinel, bytes(output))
            rule.runOnIdle { picker.deliver(output) }
            val journal = PendingExportJournal(storage.filesDir)
            rule.waitUntil(45_000) {
                bytes(output).startsWithGif() && journal.read(ExportWorkspace.GIF) == null
            }
            val encoded = bytes(output)
            val structure = readGif(encoded)
            assertEquals(listOf(11, 11, 11), structure.delays)
            assertEquals(19, structure.repeats)
            val movie = requireNotNull(Movie.decodeByteArray(encoded, 0, encoded.size))
            assertEquals(330, movie.duration())
            assertEquals(320, movie.width())
            assertEquals(320, movie.height())
            val decoded = Bitmap.createBitmap(movie.width(), movie.height(), Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(decoded)
                for ((time, color) in listOf(55 to Color.RED, 165 to Color.GREEN, 275 to Color.BLUE)) {
                    decoded.eraseColor(Color.TRANSPARENT)
                    movie.setTime(time)
                    movie.draw(canvas, 0f, 0f)
                    assertEquals("Decoded original at $time ms", color,
                        decoded.getPixel(decoded.width / 2, decoded.height / 2))
                }
            } finally { decoded.recycle() }
            rule.runOnIdle { assertEquals(edited, current) }
            assertLegacy(current, storedDelay)
            assertEquals(saved, GifStore.loadNamed(storage, savedName))
            assertEquals(seed, GifStore.loadNamed(storage, seedName))
            originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }

            // Verifying one source must not silently retime a legacy sequence during promotion.
            val legacyOwner = requireNotNull(retained.identity).ownerId
            selectTool("Photos")
            rule.onNodeWithText("Photo 1", substring = false).performScrollTo().assertIsEnabled().performClick()
            awaitPreview(Color.RED)
            val verify = hasText("Verify original photo", substring = false) and hasClickAction() and isEnabled()
            rule.onNode(verify).performScrollTo().performClick()
            rule.waitUntil(20_000) { current.photoTrack?.frames?.first()?.sourceIdentity != null }
            val promoted = rule.runOnIdle { current }
            val track = requireNotNull(promoted.photoTrack)
            assertEquals(edited.copy(photoTrack = track), promoted)
            assertEquals(storedDelay, promoted.delayMs)
            assertNull(promoted.timedCaptions)
            assertEquals(initial.frames, track.frames.map { it.uri })
            assertEquals(listOf(110, 110, 110), track.frames.map { it.holdMs })
            assertEquals(3, track.frames.map { it.id }.toSet().size)
            assertNotNull(track.frames.first().sourceIdentity)
            assertEquals(originals.first().second.size.toLong(), track.frames.first().sourceIdentity?.bytes)
            assertTrue(track.frames.drop(1).all { it.sourceIdentity == null })
            assertEquals(legacyOwner, retained.identity?.ownerId)
            assertEquals(saved.project, retained.identity?.project)
            rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(edited, current) }
            assertLegacy(current, storedDelay)
            rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(promoted, current) }
            assertEquals(track, current.photoTrack)
            assertEquals(saved, GifStore.loadNamed(storage, savedName))
            assertEquals(seed, GifStore.loadNamed(storage, seedName))

            val verifiedName = "Verified $storedDelay timing"
            option("Save project as…")
            rule.onNode(hasSetTextAction()).performTextReplacement(verifiedName)
            rule.onNodeWithText("Save", substring = false).assertIsEnabled().performClick()
            rule.waitUntil(20_000) {
                GifStore.loadNamed(storage, verifiedName)?.content == promoted &&
                    retained.identity?.project?.name == verifiedName
            }
            val verified = requireNotNull(GifStore.loadNamed(storage, verifiedName))
            assertEquals(track, verified.content.photoTrack)
            assertEquals(storedDelay, verified.content.delayMs)
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            rule.runOnIdle {
                current = GifDocument()
                retained = GifWorkspaceSession()
                generation.intValue++
                mounted.value = true
            }
            openNamed(verifiedName, promoted)
            rule.waitUntil(15_000) {
                retained.identity?.project == verified.project && retained.identity?.ownerId != legacyOwner
            }
            assertEquals(track, current.photoTrack)
            awaitPreview(Color.RED)
            option("Export GIF…")
            rule.waitUntil(45_000) { picker.exportCount == 2 }
            assertArrayEquals(sentinel, bytes(verifiedOutput))
            rule.runOnIdle { picker.deliver(verifiedOutput) }
            rule.waitUntil(45_000) {
                bytes(verifiedOutput).startsWithGif() && journal.read(ExportWorkspace.GIF) == null
            }
            val verifiedBytes = bytes(verifiedOutput)
            assertArrayEquals("Source verification preserves every encoded frame, hold and loop", encoded, verifiedBytes)
            assertEquals(GifStructure(listOf(11, 11, 11), 19), readGif(verifiedBytes))
            rule.runOnIdle { assertEquals(promoted, current) }
            assertEquals(verified, GifStore.loadNamed(storage, verifiedName))
            assertEquals(saved, GifStore.loadNamed(storage, savedName))
            assertEquals(seed, GifStore.loadNamed(storage, seedName))
            originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
        } catch (failure: Throwable) {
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

    private fun assertLegacy(document: GifDocument, delay: Int) {
        assertEquals(delay, document.delayMs)
        assertNull(document.photoTrack)
        assertNull(document.timedCaptions)
        val wire = JSONObject(GifStore.encode(document))
        assertEquals(5, wire.getInt("version"))
        assertEquals(delay, wire.getInt("delayMs"))
        assertFalse(wire.has("photoTrack"))
        assertFalse(wire.has("timedCaptions"))
    }

    private fun option(label: String) {
        val options = hasText("Options", substring = false) and hasClickAction() and isEnabled()
        rule.waitUntil(15_000) { rule.onAllNodes(options).fetchSemanticsNodes().size == 1 }
        rule.onNode(options).performClick()
        val action = hasText(label, substring = false) and hasClickAction() and isEnabled()
        rule.waitUntil(15_000) { rule.onAllNodes(action).fetchSemanticsNodes().size == 1 }
        rule.onNode(action).performClick()
    }

    private fun selectTool(label: String) {
        // The same label also appears in the non-actionable Tools-bar summary.
        val action = hasText(label, substring = false) and hasClickAction() and isEnabled()
        rule.waitUntil(15_000) { rule.onAllNodes(action).fetchSemanticsNodes().size == 1 }
        rule.onNode(action).performScrollTo().performClick()
    }

    private fun openNamed(name: String, expected: GifDocument) {
        option("Open project…")
        val savedRow = hasText(name, substring = false) and hasClickAction() and isEnabled()
        rule.waitUntil(15_000) { rule.onAllNodes(savedRow).fetchSemanticsNodes().size == 1 }
        rule.onNode(savedRow).performScrollTo().performClick()
        rule.waitUntil(20_000) { current == expected && retained.identity?.project?.name == name }
        val photos = hasText("Photos", substring = false) and hasClickAction() and isEnabled()
        rule.waitUntil(15_000) { rule.onAllNodes(photos).fetchSemanticsNodes().size == 1 }
    }

    private fun awaitPreview(color: Int) {
        val preview = rule.onNodeWithContentDescription("Animated GIF frame preview", substring = false)
        rule.waitUntil(20_000) {
            rule.onAllNodesWithContentDescription("Animated GIF frame preview", substring = false)
                .fetchSemanticsNodes().isNotEmpty()
        }
        fun tapExposedCanvas() = preview.performTouchInput { click(Offset(width / 2f, height * .32f)) }
        tapExposedCanvas()
        rule.onNodeWithTag("workspace-options").assertDoesNotExist()
        try {
            rule.waitUntil(20_000) {
                val picture = preview.captureToImage().asAndroidBitmap()
                try { picture.getPixel(picture.width / 2, picture.height / 2) == color }
                finally { picture.recycle() }
            }
        } finally {
            tapExposedCanvas()
            rule.onNodeWithTag("workspace-options").assertIsDisplayed()
        }
    }

    private fun publish(label: String, mime: String, payload: ByteArray): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, UUID.randomUUID().toString().take(8) + "-" + label)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
        media += uri
        requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(payload) }
        assertEquals(1, resolver.update(uri, ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }, null, null))
        return uri
    }

    private fun bytes(uri: Uri): ByteArray =
        requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private class ExportPicker : ActivityResultRegistryOwner {
        @Volatile private var exportCode: Int? = null
        @Volatile var exportCount: Int = 0
            private set
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                input: I, options: ActivityOptionsCompat?) {
                check(contract is ActivityResultContracts.StartActivityForResult)
                val intent = input as Intent
                check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/gif")
                exportCode = requestCode
                exportCount++
            }
        }
        fun deliver(uri: Uri) {
            check(activityResultRegistry.dispatchResult(requireNotNull(exportCode),
                Activity.RESULT_OK, Intent().setData(uri)))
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
