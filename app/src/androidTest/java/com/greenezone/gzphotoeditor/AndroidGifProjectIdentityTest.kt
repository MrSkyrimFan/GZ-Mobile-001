package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect as AndroidRect
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifStore
import com.greenezone.gzphotoeditor.editor.GifVideoFingerprint
import com.greenezone.gzphotoeditor.editor.GifVideoMath
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.ProjectSaveFailure
import com.greenezone.gzphotoeditor.editor.ProjectSaveIntent
import com.greenezone.gzphotoeditor.editor.ProjectSaveResult
import com.greenezone.gzphotoeditor.editor.VideoGifSource
import com.greenezone.gzphotoeditor.ui.GifMakerScreen
import com.greenezone.gzphotoeditor.ui.GifMakerScreenContent
import com.greenezone.gzphotoeditor.ui.GifRootRecoveryStore
import com.greenezone.gzphotoeditor.ui.GifWorkspaceSession
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.util.Base64
import kotlin.math.abs
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class AndroidGifProjectIdentityTest {
    // Queue composition when media and store work return from background threads.
    val rule = createComposeRule()

    @get:Rule
    val testRules: RuleChain = RuleChain.outerRule(AndroidNativeCompactProfile.rule()).around(rule)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val resolver = target.contentResolver
    private var workspaceGeneration by mutableIntStateOf(0)
    @Volatile private var current = GifDocument()

    @Test fun videoRecipesSaveToTheOpenedProjectAndReopenIndependently() = withProjects { storage ->
        val firstUri = video("gif_sample_2sec_h264.mp4")
        val secondUri = video("gif_portrait_motion_fixture.mp4")
        val first = VideoGifSource.document(target, firstUri)
        val second = VideoGifSource.document(target, secondUri)
        assertTrue(GifStore.save(storage, "Beta video", second))
        mount(storage.filesDir, first, chooseVideo = { firstUri })
        waitVideo(firstUri, first.video!!.reverse)

        videoSave()
        submitName("Alpha video")
        assertEquals(first, GifStore.load(storage, "Alpha video"))

        videoOpen("Beta video")
        waitVideo(secondUri, second.video!!.reverse)
        rule.onNodeWithText("Reverse").performClick()
        waitVideo(secondUri, !second.video!!.reverse)
        val editedSecond = current
        val targetBeforeSave = requireNotNull(GifStore.loadNamed(storage, "Beta video")).project
        videoSave()
        rule.waitUntil(15_000) { GifStore.load(storage, "Beta video") == editedSecond }
        val targetAfterSave = requireNotNull(GifStore.loadNamed(storage, "Beta video")).project
        assertEquals("Save must retain the opened project's stable identity", targetBeforeSave.id, targetAfterSave.id)
        assertEquals("Saving B must leave A's source and recipe intact",
            first, GifStore.load(storage, "Alpha video"))
        assertEquals(editedSecond, GifStore.load(storage, "Beta video"))
        assertEquals("Beta video", targetAfterSave.name)

        videoFile("Save project as…")
        rule.onNode(hasSetTextAction()).performTextReplacement("  Alpha   video  ")
        rule.onNodeWithText("Save").performClick()
        rule.onNodeWithText("Replace GIF project?").assertIsDisplayed()
        rule.onNodeWithText("Cancel").performClick()
        // Collision Cancel ends the entire captured save/departure attempt.
        rule.onNodeWithText("Replace GIF project?").assertDoesNotExist()
        rule.onNode(hasSetTextAction()).assertDoesNotExist()
        assertEquals(first, GifStore.load(storage, "Alpha video"))
        assertEquals(editedSecond, GifStore.load(storage, "Beta video"))

        videoFile("Open video…")
        waitVideo(firstUri, first.video!!.reverse)
        videoSave()
        assertEquals("", draftName())
        rule.onNodeWithText("Cancel").performClick()
        rule.onNodeWithContentDescription("Undo").performClick()
        waitVideo(secondUri, editedSecond.video!!.reverse)
        videoSave()
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText("Saving GIF project").fetchSemanticsNodes().isEmpty()
        }
        assertEquals("Undo must restore the correct named save target", targetBeforeSave.id,
            requireNotNull(GifStore.loadNamed(storage, "Beta video")).project.id)
        assertEquals(first, GifStore.load(storage, "Alpha video"))
        rule.onNodeWithContentDescription("Redo").performClick()
        waitVideo(firstUri, first.video!!.reverse)
        videoSave()
        assertEquals("", draftName())
        rule.onNodeWithText("Cancel").performClick()

        restartWorkspace()
        videoOpen("Alpha video")
        waitVideo(firstUri, first.video!!.reverse)
        assertEquals(first, current)
        videoOpen("Beta video")
        waitVideo(secondUri, editedSecond.video!!.reverse)
        assertEquals(editedSecond, current)
    }

    @Test fun invalidVideoTimestampUpdatesLeaveNamedGifOpenable() = withProjects { storage ->
        val source = video("gif_sample_2sec_h264.mp4")
        val originalBytes = requireNotNull(resolver.openInputStream(source)).use { it.readBytes() }
        val original = VideoGifSource.document(target, source)
        val sourceClip = requireNotNull(original.video)
        assertTrue(sourceClip.sourceTimesMs.size >= 2)
        val trimEnd = sourceClip.startMs + (sourceClip.sourceTimesMs.last() - sourceClip.startMs) / 2
        val clip = sourceClip.copy(endMs = trimEnd, fps = 8)
        assertTrue("The saved trim must retain a source timestamp beyond its end",
            clip.sourceTimesMs.any { it > clip.endMs && it < clip.durationMs })
        val forwardTimes = GifVideoMath.frameTimesMs(clip)
        assertTrue("The trimmed clip must have motion to reverse", forwardTimes.size >= 2)
        assertTrue(forwardTimes.all { it in clip.startMs until clip.endMs })
        val project = original.copy(video = clip)
        val name = "Timestamp GIF"
        val create = GifStore.saveNamed(storage, ProjectSaveIntent.Create(name), project)
        assertTrue("Expected the trimmed recipe to save, got $create", create is ProjectSaveResult.Saved)
        val saved = create as ProjectSaveResult.Saved
        val before = requireNotNull(GifStore.loadNamed(storage, name))
        assertEquals(saved.project, before.project)
        assertEquals(project, before.content)
        val key = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8))
        val namedFile = File(storage.filesDir, "gz_gif_projects/$key.gzgif")
        val acknowledged = namedFile.readBytes()
        val duplicates = clip.sourceTimesMs.toMutableList().apply { this[1] = this[0] }
        val pastEnd = clip.sourceTimesMs.toMutableList().apply { this[lastIndex] = clip.durationMs }
        for (invalidTimes in listOf(duplicates, pastEnd)) {
            val invalid = project.copy(video = clip.copy(sourceTimesMs = invalidTimes))
            assertNull("The recipe reader must refuse invalid source times", GifStore.decode(GifStore.encode(invalid)))
            assertEquals(ProjectSaveResult.Rejected(ProjectSaveFailure.INVALID_DOCUMENT),
                GifStore.saveNamed(storage, ProjectSaveIntent.Update(before.project), invalid))
            assertArrayEquals(acknowledged, namedFile.readBytes())
            assertEquals(before, GifStore.loadNamed(storage, name))
        }

        mount(storage.filesDir)
        videoOpen(name)
        waitVideo(source, false)
        assertEquals(project, current)
        assertEquals(forwardTimes, GifVideoMath.frameTimesMs(requireNotNull(current.video)))
        rule.onNodeWithText("Reverse", substring = false).assertIsEnabled().performClick()
        waitVideo(source, true)
        val edited = current
        val reversedClip = requireNotNull(edited.video)
        assertEquals(clip.endMs, reversedClip.endMs)
        assertEquals(forwardTimes.asReversed(), GifVideoMath.frameTimesMs(reversedClip))
        videoSave()
        rule.waitUntil(15_000) {
            GifStore.loadNamed(storage, name)?.content == edited &&
                rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
        }
        val updated = requireNotNull(GifStore.loadNamed(storage, name))
        assertEquals(before.project.id, updated.project.id)
        assertNotEquals(before.project.version, updated.project.version)
        restartWorkspace()
        videoOpen(name)
        waitVideo(source, true)
        assertEquals(edited, current)
        assertEquals(sourceClip.sourceTimesMs, requireNotNull(current.video).sourceTimesMs)
        assertArrayEquals(originalBytes, requireNotNull(resolver.openInputStream(source)).use { it.readBytes() })
    }

    @Test fun malformedVideoTimesOpenKeepsDirtyNamedGifAndLegacyOpenReindexes() = withProjects { storage ->
        val workingSource = video("gif_sample_2sec_h264.mp4")
        val targetSource = video("gif_portrait_motion_fixture.mp4")
        assertNotEquals(workingSource, targetSource)
        val originals = listOf(workingSource, targetSource).associateWith { uri ->
            requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
        }
        val workingInput = VideoGifSource.document(storage, workingSource)
        val workingClip = requireNotNull(workingInput.video)
        val workingBytes = originals.getValue(workingSource)
        val fingerprint = GifVideoFingerprint(NamedProjectIdentity.version(workingBytes), workingBytes.size.toLong())
        val working = workingInput.copy(video = workingClip.copy(fingerprint = fingerprint))
        val workingName = "Working video"
        val malformedName = "Malformed times"
        val legacyName = "Legacy v2 video"
        assertTrue(GifStore.save(storage, workingName, working))
        val savedWorking = requireNotNull(GifStore.loadNamed(storage, workingName))
        assertEquals(working, savedWorking.content)

        fun namedFile(name: String): File {
            val key = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8))
            return File(storage.filesDir, "gz_gif_projects/$key.gzgif")
        }

        val targetDocument = VideoGifSource.document(storage, targetSource)
        val indexed = requireNotNull(targetDocument.video)
        assertTrue(indexed.sourceTimesMs.size > 2)
        val currentWire = GifStore.encode(targetDocument)
        assertEquals(5, JSONObject(currentWire).getInt("version"))
        assertEquals("A current recipe accepts its exact integral timestamp array",
            targetDocument, GifStore.decode(currentWire))
        fun withTimes(value: Any): String = JSONObject(currentWire).apply {
            getJSONObject("video").put("times", value)
        }.toString()
        val emptyTimes = requireNotNull(GifStore.decode(withTimes(JSONArray())))
        assertEquals(targetDocument.copy(video = indexed.copy(sourceTimesMs = emptyList())), emptyTimes)
        val firstStamp = indexed.sourceTimesMs.first()
        for (invalid in listOf(firstStamp.toString(), firstStamp.toDouble() + 0.5, JSONObject.NULL)) {
            val times = JSONArray(indexed.sourceTimesMs).put(0, invalid)
            assertNull("A present timestamp must be an exact integer", GifStore.decode(withTimes(times)))
        }
        namedFile(malformedName).writeText(withTimes(JSONObject()), Charsets.UTF_8)

        val legacyClip = indexed.copy(
            startMs = indexed.sourceTimesMs[1], endMs = indexed.durationMs, fps = 8,
            displayWidth = null, displayHeight = null
        )
        val legacy = targetDocument.copy(video = legacyClip)
        // The 43effa41 v2 writer emitted these seven clip fields without source timestamps or geometry.
        val legacyWire = JSONObject().apply {
            put("version", 2)
            put("delayMs", legacy.delayMs)
            put("size", legacy.size.name)
            put("fit", legacy.fit.name)
            put("aspect", legacy.aspect.name)
            put("forever", legacy.forever)
            put("frames", JSONArray(legacy.frames))
            put("video", JSONObject().apply {
                put("uri", legacyClip.uri)
                put("durationMs", legacyClip.durationMs)
                put("startMs", legacyClip.startMs)
                put("endMs", legacyClip.endMs)
                put("fps", legacyClip.fps)
                put("speed", legacyClip.speedPercent)
                put("reverse", legacyClip.reverse)
            })
        }.toString()
        assertTrue(requireNotNull(GifStore.decode(legacyWire)?.video).sourceTimesMs.isEmpty())
        namedFile(legacyName).writeText(legacyWire, Charsets.UTF_8)
        val records = listOf(workingName, malformedName, legacyName).associateWith { name ->
            namedFile(name).readBytes()
        }
        fun assertFilesIntact() {
            records.forEach { (name, bytes) -> assertArrayEquals(name, bytes, namedFile(name).readBytes()) }
            originals.forEach { (uri, bytes) ->
                assertArrayEquals(uri.toString(), bytes, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
            }
        }

        var retained = GifWorkspaceSession()
        current = GifDocument()
        rule.setContent {
            val base = LocalContext.current
            val context = remember(base) { isolate(base, storage.filesDir) }
            var document by remember { mutableStateOf(GifDocument()) }
            var session by remember { mutableStateOf(GifWorkspaceSession()) }
            CompositionLocalProvider(LocalContext provides context) {
                GifMakerScreenContent(document, { document = it; current = it }, {}, {},
                    session, { session = it; retained = it })
            }
        }

        val dialog = hasAnyAncestor(isDialog())
        val options = hasText("Options", substring = false) and hasClickAction() and isEnabled()
        val open = hasText("Open project…", substring = false) and hasClickAction() and isEnabled()
        fun chooseSaved(name: String) {
            rule.waitUntil(15_000) { rule.onAllNodes(options).fetchSemanticsNodes().size == 1 }
            rule.onNode(options).assertIsDisplayed().performClick()
            rule.waitUntil(15_000) { rule.onAllNodes(open).fetchSemanticsNodes().size == 1 }
            rule.onNode(open).assertIsDisplayed().performClick()
            val row = hasText(name, substring = false) and hasClickAction() and isEnabled() and dialog
            rule.onNode(row).performScrollTo().assertIsDisplayed().performTouchInput { click(center) }
        }
        fun acceptProvisionalDiscard() {
            rule.onNode(hasText("Save the current GIF project before leaving these edits?", substring = false) and dialog)
                .assertIsDisplayed()
            rule.onNode(hasText("Discard", substring = false) and hasClickAction() and dialog)
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }

        chooseSaved(workingName)
        waitVideo(workingSource, false)
        assertEquals(savedWorking.project, rule.runOnIdle { retained.identity?.project })
        val reverse = rule.onNode(hasText("Reverse", substring = false) and hasClickAction())
        reverse.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        val dirty = working.copy(video = requireNotNull(working.video).copy(reverse = true))
        rule.waitUntil(15_000) { current == dirty }
        reverse.assertIsSelected().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { current == working }
        val undo = rule.onNodeWithContentDescription("Undo", substring = false)
        val redo = rule.onNodeWithContentDescription("Redo", substring = false)
        undo.assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { current == dirty }

        val selected = 2
        val count = GifVideoMath.frameCount(requireNotNull(dirty.video))
        assertTrue(count > selected)
        val scrub = rule.onNodeWithContentDescription("Scrub GIF frames", substring = false)
        scrub.performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(selected.toFloat())) }
        val preview = hasContentDescription("GIF preview, frame ${selected + 1}", substring = false)
        rule.waitUntil(15_000) { rule.onAllNodes(preview).fetchSemanticsNodes().size == 1 }
        rule.onNode(preview).assertIsDisplayed()
        val selectedLabel = rule.onNodeWithText("Frame ${selected + 1} of $count", substring = false)
        selectedLabel.performScrollTo().assertIsDisplayed()

        // The real recovery checkpoint samples live history, owner and seek, even when no named Save fires.
        rule.waitUntil(20_000) {
            val capture = GifRootRecoveryStore.read(storage).draft?.capture
            capture != null && capture.document == dirty && capture.session.videoPosition == selected &&
                capture.session.videoSeek == selected && capture.session.history.undo.isNotEmpty() &&
                capture.session.history.redo.isNotEmpty()
        }
        val checkpoint = GifRootRecoveryStore.read(storage)
        val before = requireNotNull(checkpoint.draft).capture
        val workingOwner = requireNotNull(before.session.identity)
        assertEquals(savedWorking.project, workingOwner.project)
        assertEquals(working, workingOwner.baseline)
        assertEquals(working, before.session.history.undo.last().document)
        assertEquals(working, before.session.history.redo.single().document)

        chooseSaved(malformedName)
        acceptProvisionalDiscard()
        val unreadable = "Could not read the saved project or its source file."
        awaitText(unreadable)
        rule.waitUntil(15_000) {
            rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() &&
                rule.onAllNodes(options).fetchSemanticsNodes().size == 1 &&
                rule.onAllNodes(preview).fetchSemanticsNodes().size == 1
        }
        rule.onNodeWithText(unreadable, substring = false).assertIsDisplayed()
        rule.onNode(preview).assertIsDisplayed()
        selectedLabel.performScrollTo().assertIsDisplayed()
        reverse.assertIsSelected()
        undo.assertIsEnabled()
        redo.assertIsEnabled()
        assertEquals(dirty, rule.runOnIdle { current })
        assertEquals(workingOwner, rule.runOnIdle { retained.identity })
        assertEquals(checkpoint, GifRootRecoveryStore.read(storage))
        assertEquals(savedWorking, GifStore.loadNamed(storage, workingName))
        assertFilesIntact()

        chooseSaved(legacyName)
        acceptProvisionalDiscard()
        waitVideo(targetSource, false)
        rule.waitUntil(15_000) {
            current == legacy && rule.runOnIdle { retained.identity?.project?.name == legacyName }
        }
        val opened = requireNotNull(GifStore.loadNamed(storage, legacyName))
        val openedOwner = requireNotNull(rule.runOnIdle { retained.identity })
        assertEquals(opened.project, openedOwner.project)
        assertNotEquals(workingOwner.ownerId, openedOwner.ownerId)
        assertNotEquals(savedWorking.project.id, opened.project.id)
        assertEquals(NamedProjectIdentity.version(records.getValue(legacyName)), opened.project.version)
        assertEquals(legacy, opened.content)
        val reopenedClip = requireNotNull(rule.runOnIdle { current.video })
        assertEquals(indexed.sourceTimesMs, reopenedClip.sourceTimesMs)
        assertEquals(GifVideoMath.frameTimesMs(legacyClip), GifVideoMath.frameTimesMs(reopenedClip))
        assertEquals(GifVideoMath.frameDelaysMs(legacyClip), GifVideoMath.frameDelaysMs(reopenedClip))
        assertFilesIntact()
    }

    @Test fun photoRecipesKeepTheirPixelsAndTimingAcrossSaveAndFreshOpen() = withProjects { storage ->
        val red = photo("gz-project-red.png", Color.RED)
        val blue = photo("gz-project-blue.png", Color.BLUE)
        val first = GifDocument(frames = listOf(red.toString(), blue.toString()), delayMs = 350)
        val second = first.copy(frames = first.frames.reversed(), delayMs = 650)
        assertTrue(GifStore.save(storage, "Beta photos", second))
        mount(storage.filesDir, first)
        waitPhotoColor(Color.RED)

        photoSave()
        submitName("Alpha photos")
        assertEquals(first, GifStore.load(storage, "Alpha photos"))
        rule.onNode(hasText("Photos") and hasClickAction()).performScrollTo().performClick()
        photoOpen("Beta photos")
        waitPhotoColor(Color.BLUE)

        rule.onNodeWithText("Timing").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Photo GIF frame duration").performSemanticsAction(
            SemanticsActions.SetProgress
        ) { it(720f) }
        rule.waitUntil(15_000) { current.delayMs == 720 }
        val editedSecond = current
        val targetBeforeSave = requireNotNull(GifStore.loadNamed(storage, "Beta photos")).project
        photoSave()
        rule.waitUntil(15_000) { GifStore.load(storage, "Beta photos") == editedSecond }
        val targetAfterSave = requireNotNull(GifStore.loadNamed(storage, "Beta photos")).project
        assertEquals("Save must retain the opened photo project's identity", targetBeforeSave.id, targetAfterSave.id)
        assertEquals("Saving B must leave A's photo order and timing intact",
            first, GifStore.load(storage, "Alpha photos"))
        assertEquals(editedSecond, GifStore.load(storage, "Beta photos"))
        assertEquals("Beta photos", targetAfterSave.name)

        restartWorkspace()
        videoOpen("Alpha photos")
        waitPhotoColor(Color.RED)
        assertEquals(first, current)
        photoOpen("Beta photos")
        waitPhotoColor(Color.BLUE)
        assertEquals(editedSecond, current)
    }

    @Test fun undoingTheFirstVideoImportLeavesRedoAvailableUntilAnotherImport() = withProjects { storage ->
        val first = video("gif_sample_2sec_h264.mp4")
        val second = video("gif_portrait_motion_fixture.mp4")
        var source = first
        mount(storage.filesDir, chooseVideo = { source })

        videoFile("Open video…")
        waitVideo(first, false)
        rule.onNodeWithContentDescription("Undo").performClick()
        rule.onNodeWithText("Select one video to turn into a GIF").assertIsDisplayed()
        rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
        waitVideo(first, false)
        rule.onNodeWithContentDescription("Undo").performClick()
        rule.runOnIdle { source = second }
        videoFile("Open video…")
        waitVideo(second, false)
        rule.onNodeWithContentDescription("Redo").assertIsNotEnabled()
    }

    @Test fun deletingNamedBackupOnlyProjectReclaimsCapacityWithoutLosingCurrentEdits() = withProjects { storage ->
        val red = photo("gz-quota-red.png", Color.RED)
        val blue = photo("gz-quota-blue.png", Color.BLUE)
        val recipe = GifDocument(frames = listOf(red.toString(), blue.toString()))
        val protected = (1..11).associate { slot ->
            "Slot $slot" to recipe.copy(delayMs = 350 + 10 * slot)
        }
        for ((name, document) in protected) assertTrue(GifStore.save(storage, name, document))
        val obsoleteName = "Obsolete GIF"
        assertTrue(GifStore.save(storage, obsoleteName, recipe))
        mount(storage.filesDir)

        videoFile("Open project…")
        rule.onNodeWithContentDescription("Delete $obsoleteName").performScrollTo().performClick()
        awaitText("Delete GIF project?")
        rule.onNodeWithText("Delete GIF project?").assertIsDisplayed()
        rule.onNodeWithText("Cancel").performClick()
        rule.onNodeWithText(obsoleteName).performScrollTo().performClick()
        waitPhotoColor(Color.RED)
        rule.onNodeWithText("Timing").performScrollTo().performClick()
        rule.onNodeWithText("Play once").performClick()
        rule.waitUntil(15_000) { !current.forever }
        val working = current

        videoFile("Save project as…")
        rule.onNode(hasSetTextAction()).performTextReplacement("New GIF recipe")
        rule.onNodeWithText("Save").performClick()
        rule.onNodeWithText("The saved GIF project list is full", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Cancel").performClick()

        val key = Base64.getUrlEncoder().withoutPadding().encodeToString(obsoleteName.toByteArray(Charsets.UTF_8))
        val base = File(storage.filesDir, "gz_gif_projects/$key.gzgif")
        val backup = File(base.path + ".bak")
        val blocked = File(base.path + ".new")
        assertTrue(base.renameTo(backup))
        assertTrue(blocked.mkdir())
        rule.onNode(hasText("Photos") and hasClickAction()).performScrollTo().performClick()
        videoFile("Open project…")
        fun requestDeleteObsolete() {
            rule.onNodeWithContentDescription("Delete $obsoleteName").performScrollTo().performClick()
        }
        requestDeleteObsolete()
        awaitText("Could not delete this GIF project.")
        rule.onNodeWithText("Could not delete this GIF project.").assertIsDisplayed()
        assertTrue(backup.isFile)
        assertTrue(blocked.delete())

        requestDeleteObsolete()
        awaitText("Delete GIF project?")
        rule.onNodeWithText("Delete").performClick()
        awaitText("Saved GIF projects")
        rule.onNodeWithText(obsoleteName).assertDoesNotExist()
        rule.onNodeWithText("Close").performClick()
        assertFalse(backup.exists())
        assertNull(GifStore.load(storage, obsoleteName))
        assertEquals(working, current)
        waitPhotoColor(Color.RED)
        photoSave()
        assertEquals("", draftName())
        submitName("New GIF recipe")

        assertEquals(working, GifStore.load(storage, "New GIF recipe"))
        for ((name, doc) in protected) assertEquals(name, doc, GifStore.load(storage, name))
        assertEquals(12, GifStore.names(storage).size)
        restartWorkspace()
        videoOpen("New GIF recipe")
        waitPhotoColor(Color.RED)
        assertEquals(working, current)
    }

    @Test fun unreadableNamedGifDeleteRejectsReplacementAndReclaimsOneSlot() = withProjects { storage ->
        val red = photo("gz-unreadable-shelf-red.png", Color.RED)
        val blue = photo("gz-unreadable-shelf-blue.png", Color.BLUE)
        val originals = listOf(red, blue).associateWith { uri ->
            requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
        }
        val recipe = GifDocument(frames = listOf(red.toString(), blue.toString()))
        val protected = (1..11).associate { slot -> "Protected GIF $slot" to recipe.copy(delayMs = 350 + 10 * slot) }
        val editingName = "Protected GIF 1"
        val brokenName = "Broken saved GIF"
        val newName = "Fresh shelf GIF"

        fun namedFile(name: String): File {
            val key = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8))
            return File(storage.filesDir, "gz_gif_projects/$key.gzgif")
        }

        protected.forEach { (name, document) -> assertTrue(GifStore.save(storage, name, document)) }
        val protectedRecords = protected.keys.associateWith { name -> requireNotNull(GifStore.loadNamed(storage, name)) }
        val protectedBytes = protected.keys.associateWith { name -> namedFile(name).readBytes() }
        val created = GifStore.saveNamed(storage, ProjectSaveIntent.Create(brokenName), recipe)
        assertTrue("The controlled record must first be acknowledged", created is ProjectSaveResult.Saved)
        val acknowledged = (created as ProjectSaveResult.Saved).project
        assertEquals(acknowledged, GifStore.loadNamed(storage, brokenName)?.project)
        val controlled = namedFile(brokenName)
        val acknowledgedBytes = controlled.readBytes()
        assertEquals(acknowledged.version, NamedProjectIdentity.version(acknowledgedBytes))

        fun removeRootFrames(bytes: ByteArray): ByteArray {
            val malformed = JSONObject(bytes.toString(Charsets.UTF_8)).apply {
                assertNotNull("The acknowledged recipe must contain root frames", remove("frames"))
            }.toString().toByteArray(Charsets.UTF_8)
            controlled.writeBytes(malformed)
            assertArrayEquals(malformed, controlled.readBytes())
            assertNull(GifStore.loadNamed(storage, brokenName))
            return malformed
        }

        val malformedBytes = removeRootFrames(acknowledgedBytes)
        val fullShelf = protected.keys + brokenName
        assertEquals(fullShelf, GifStore.names(storage).toSet())

        mount(storage.filesDir)
        videoOpen(editingName)
        waitPhotoColor(Color.RED)
        rule.onNodeWithText("Timing", substring = false).performScrollTo().performClick()
        rule.onNodeWithText("Play once", substring = false).assertIsDisplayed().performClick()
        val working = protected.getValue(editingName).copy(forever = false)
        rule.waitUntil(15_000) { current == working }

        val dialog = hasAnyAncestor(isDialog())
        fun dialogText(text: String) = hasText(text, substring = false) and dialog
        fun dialogAction(text: String) = dialogText(text) and hasClickAction()
        fun requireDialog(title: String) {
            rule.waitUntil(15_000) { rule.onAllNodes(dialogText(title)).fetchSemanticsNodes().size == 1 }
            rule.onAllNodes(isDialog()).assertCountEquals(1)
            rule.onNode(dialogText(title)).assertIsDisplayed()
        }
        fun clickDialogAction(text: String) {
            val action = dialogAction(text)
            rule.onAllNodes(action).assertCountEquals(1)
            rule.onNode(action).assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }
        fun requireShelf(hasControlledRow: Boolean) {
            requireDialog("Saved GIF projects")
            rule.onAllNodes(dialogAction(brokenName)).assertCountEquals(if (hasControlledRow) 1 else 0)
            rule.onAllNodes(hasContentDescription("Delete $brokenName", substring = false) and dialog)
                .assertCountEquals(if (hasControlledRow) 1 else 0)
        }
        fun requestDelete() {
            val delete = hasContentDescription("Delete $brokenName", substring = false) and hasClickAction() and dialog
            rule.onAllNodes(delete).assertCountEquals(1)
            rule.onNode(delete).performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            requireDialog("Delete GIF project?")
            rule.onNode(dialogText("Delete “$brokenName”? Your source media and current edits stay available."))
                .assertIsDisplayed()
            rule.onNode(dialogAction("Delete")).assertIsEnabled()
        }
        fun assertWorkingAndUnrelatedRecords() {
            assertEquals(working, rule.runOnIdle { current })
            protectedRecords.forEach { (name, record) ->
                assertEquals(name, record, GifStore.loadNamed(storage, name))
                assertArrayEquals(name, protectedBytes.getValue(name), namedFile(name).readBytes())
            }
            originals.forEach { (uri, bytes) ->
                assertArrayEquals(uri.toString(), bytes, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
            }
        }
        fun submitNewName() {
            videoFile("Save project as…")
            requireDialog("Save GIF project as")
            val name = hasSetTextAction() and dialog
            rule.onAllNodes(name).assertCountEquals(1)
            rule.onNode(name).assertIsDisplayed().performTextReplacement(newName)
            clickDialogAction("Save")
        }

        submitNewName()
        requireDialog("GIF project not saved")
        rule.onNode(dialogText("The saved GIF project list is full (12 projects). Delete a saved project to free a slot."))
            .assertIsDisplayed()
        clickDialogAction("Cancel")
        rule.onAllNodes(isDialog()).assertCountEquals(0)
        assertEquals(fullShelf, GifStore.names(storage).toSet())
        assertNull(GifStore.loadNamed(storage, newName))

        videoFile("Open project…")
        requireShelf(hasControlledRow = true)
        requestDelete()
        clickDialogAction("Cancel")
        requireShelf(hasControlledRow = true)
        assertArrayEquals(malformedBytes, controlled.readBytes())
        assertEquals(fullShelf, GifStore.names(storage).toSet())
        assertWorkingAndUnrelatedRecords()

        requestDelete()
        // A whitespace-only change preserves the malformed structure while changing the raw digest.
        val changedMalformedBytes = malformedBytes + "\n".toByteArray(Charsets.UTF_8)
        assertFalse(JSONObject(changedMalformedBytes.toString(Charsets.UTF_8)).has("frames"))
        val changedDigest = NamedProjectIdentity.version(changedMalformedBytes)
        assertNotEquals(NamedProjectIdentity.version(malformedBytes), changedDigest)
        controlled.writeBytes(changedMalformedBytes)
        requireDialog("Delete GIF project?")
        clickDialogAction("Delete")
        requireShelf(hasControlledRow = true)
        rule.onNode(dialogText("Could not delete this GIF project.")).assertIsDisplayed()
        assertArrayEquals(changedMalformedBytes, controlled.readBytes())
        assertNull(GifStore.loadNamed(storage, brokenName))
        assertEquals(fullShelf, GifStore.names(storage).toSet())
        assertWorkingAndUnrelatedRecords()

        requestDelete()
        // Replace binds the still-present, malformed bytes by their exact digest and existing UUID.
        val stale = acknowledged.copy(version = changedDigest)
        val replacement = recipe.copy(delayMs = 790)
        val replaced = GifStore.saveNamed(storage, ProjectSaveIntent.Replace(stale), replacement)
        assertTrue("The same named record must be replaced while confirmation is open", replaced is ProjectSaveResult.Saved)
        val replacementRef = (replaced as ProjectSaveResult.Saved).project
        val replacementBytes = controlled.readBytes()
        assertEquals(stale.id, replacementRef.id)
        assertEquals(stale.name, replacementRef.name)
        assertNotEquals(stale.version, replacementRef.version)
        assertEquals(replacementRef.version, NamedProjectIdentity.version(replacementBytes))
        requireDialog("Delete GIF project?")
        clickDialogAction("Delete")
        requireShelf(hasControlledRow = true)
        rule.onNode(dialogText("Could not delete this GIF project.")).assertIsDisplayed()
        val loaded = requireNotNull(GifStore.loadNamed(storage, brokenName))
        assertEquals(replacementRef, loaded.project)
        assertEquals(replacement, loaded.content)
        assertArrayEquals(replacementBytes, controlled.readBytes())
        assertEquals(fullShelf, GifStore.names(storage).toSet())
        assertWorkingAndUnrelatedRecords()

        removeRootFrames(replacementBytes)
        requestDelete()
        clickDialogAction("Delete")
        requireShelf(hasControlledRow = false)
        rule.onNode(dialogText("Could not delete this GIF project.")).assertDoesNotExist()
        assertFalse(controlled.exists())
        assertNull(GifStore.loadNamed(storage, brokenName))
        assertEquals(protected.keys, GifStore.names(storage).toSet())
        assertWorkingAndUnrelatedRecords()
        clickDialogAction("Close")
        rule.onAllNodes(isDialog()).assertCountEquals(0)
        waitPhotoColor(Color.RED)
        rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == protected.getValue(editingName) }
        rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == working }
        assertWorkingAndUnrelatedRecords()

        submitNewName()
        rule.waitUntil(15_000) {
            rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() &&
                GifStore.loadNamed(storage, newName)?.content == working
        }
        rule.onNodeWithText("GIF project saved", substring = false).assertIsDisplayed()
        assertEquals(protected.keys + newName, GifStore.names(storage).toSet())
        assertNull(GifStore.loadNamed(storage, brokenName))
        assertWorkingAndUnrelatedRecords()
    }

    @UseNativeCompactProfile
    @Test fun compactUnreadableGifDeleteCanBeCanceledWithoutChangingWork() = withProjects { storage ->
        val red = photo("gz-compact-shelf-red.png", Color.RED)
        val blue = photo("gz-compact-shelf-blue.png", Color.BLUE)
        val originalBytes = listOf(red, blue).associateWith { uri ->
            requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
        }
        val recipe = GifDocument(frames = listOf(red.toString(), blue.toString()))
        val protected = (1..11).associate { slot -> "Protected GIF $slot" to recipe.copy(delayMs = 350 + 10 * slot) }
        val editingName = "Protected GIF 1"
        val brokenName = "Broken saved GIF"

        fun recordFile(name: String): File {
            val key = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8))
            return File(storage.filesDir, "gz_gif_projects/$key.gzgif")
        }

        protected.forEach { (name, document) -> assertTrue(GifStore.save(storage, name, document)) }
        val saved = GifStore.saveNamed(storage, ProjectSaveIntent.Create(brokenName), recipe)
        assertTrue("The unreadable record must start as an acknowledged save", saved is ProjectSaveResult.Saved)
        assertNotNull(GifStore.loadNamed(storage, brokenName))
        val brokenFile = recordFile(brokenName)
        val unreadable = JSONObject(brokenFile.readText()).apply { assertNotNull(remove("frames")) }
        brokenFile.writeText(unreadable.toString())
        assertNull(GifStore.loadNamed(storage, brokenName))
        val shelfNames = protected.keys + brokenName
        val shelfBytes = shelfNames.associateWith { recordFile(it).readBytes() }
        val editingRecord = requireNotNull(GifStore.loadNamed(storage, editingName))
        // Only the exact broken name can produce the unreadable-project result.
        protected.forEach { (name, document) -> assertEquals(name, document, GifStore.load(storage, name)) }
        assertEquals(shelfNames, GifStore.names(storage).toSet())

        mount(storage.filesDir, compact = true)
        videoOpen(editingName)
        waitPhotoColor(Color.RED)
        rule.onNodeWithText("Timing", substring = false).performScrollTo().performClick()
        rule.onNodeWithText("Play once", substring = false).assertIsDisplayed().performClick()
        val draft = protected.getValue(editingName).copy(forever = false)
        rule.waitUntil(15_000) { current == draft }

        val dialog = hasAnyAncestor(isDialog())
        fun dialogText(text: String) = hasText(text, substring = false) and dialog
        fun dialogAction(text: String) = dialogText(text) and hasClickAction()
        val rowOpen = dialogAction(brokenName)
        val rowDelete = hasContentDescription("Delete $brokenName", substring = false) and hasClickAction() and dialog
        val shelfTitle = dialogText("Saved GIF projects")
        val promptTitle = dialogText("Delete GIF project?")
        val scrollViewport = dialog and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        val options = rule.onNodeWithTag("workspace-options")

        fun awaitStep(expected: String, condition: () -> Boolean) {
            try {
                rule.waitUntil(15_000, condition)
            } catch (timeout: ComposeTimeoutException) {
                throw AssertionError(expected, timeout)
            }
        }

        fun awaitDialog(title: SemanticsMatcher, after: String) {
            awaitStep("Expected exactly one ${title.description} after $after") {
                rule.onAllNodes(title).fetchSemanticsNodes().size == 1
            }
            rule.onAllNodes(isDialog()).assertCountEquals(1)
            rule.onNode(title).assertIsDisplayed()
        }

        fun assertCustody() {
            assertEquals(draft, rule.runOnIdle { current })
            assertEquals(editingRecord, GifStore.loadNamed(storage, editingName))
            assertEquals(shelfNames, GifStore.names(storage).toSet())
            assertNull(GifStore.loadNamed(storage, brokenName))
            shelfBytes.forEach { (name, bytes) -> assertArrayEquals(name, bytes, recordFile(name).readBytes()) }
            originalBytes.forEach { (uri, bytes) ->
                assertArrayEquals(uri.toString(), bytes, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
            }
        }

        options.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.onNodeWithText("Open project…", substring = false)
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        awaitDialog(shelfTitle, "Open project")
        rule.onAllNodes(rowDelete).assertCountEquals(1)
        rule.onNode(rowDelete).performScrollTo()
        rule.onNode(rowOpen).assertIsDisplayed().assertIsEnabled()
        tapCompactGifDialogAction(rowDelete, rowOpen, scrollViewport)

        awaitDialog(promptTitle, "near-edge Delete for $brokenName")
        rule.onNode(dialogText("Delete “$brokenName”? Your source media and current edits stay available."))
            .assertIsDisplayed()
        tapCompactGifDialogAction(dialogAction("Cancel"), dialogAction("Delete"))

        awaitDialog(shelfTitle, "Cancel in the named Delete prompt")
        rule.onNode(promptTitle).assertDoesNotExist()
        rule.onAllNodes(rowOpen).assertCountEquals(1)
        rule.onAllNodes(rowDelete).assertCountEquals(1)
        assertCustody()

        val unreadableNotice = hasText("Could not read the saved project or its source file.", substring = false)
        rule.onNode(unreadableNotice).assertDoesNotExist()
        rule.onNode(rowOpen).performScrollTo().assertIsDisplayed().assertIsEnabled()
        tapCompactGifDialogAction(rowOpen, rowDelete, scrollViewport, expectedOpenLabel = brokenName)

        awaitDialog(dialogText("Unsaved changes"), "near-edge Open for $brokenName")
        rule.onNode(dialogText("Save the current photo GIF project before leaving these edits?")).assertIsDisplayed()
        rule.onNode(promptTitle).assertDoesNotExist()
        rule.onNode(dialogAction("Discard")).assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        awaitStep("Expected the unreadable-project notice and enabled editor after opening $brokenName") {
            rule.onAllNodes(unreadableNotice).fetchSemanticsNodes().size == 1 &&
                rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() &&
                rule.onAllNodes(hasTestTag("workspace-options") and isEnabled()).fetchSemanticsNodes().size == 1
        }
        rule.onNode(unreadableNotice).assertIsDisplayed()
        assertCustody()

        rule.onNodeWithContentDescription("Undo", substring = false)
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        awaitStep("Undo must restore the opened GIF after the failed Open") { current == editingRecord.content }
        rule.onNodeWithContentDescription("Redo", substring = false)
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        awaitStep("Redo must restore the dirty GIF after the failed Open") { current == draft }
        assertCustody()
    }

    private fun tapCompactGifDialogAction(
        action: SemanticsMatcher,
        competingAction: SemanticsMatcher,
        scrollViewport: SemanticsMatcher? = null,
        expectedOpenLabel: String? = null,
    ) {
        fun describe(
            label: String,
            node: SemanticsNode,
            clip: Rect? = null,
            expectedDialog: SemanticsNode? = null,
            shelfAncestor: Int? = null,
        ): String {
            val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
            val description = node.config.getOrNull(SemanticsProperties.ContentDescription)
            val role = node.config.getOrNull(SemanticsProperties.Role)
            val position = node.positionInRoot
            val origin = node.positionInWindow - position
            val layout = Rect(position.x, position.y, position.x + node.size.width, position.y + node.size.height)
            val touch = node.touchBoundsInRoot
            val windowTouch = touch.translate(origin)
            val finalBounds = if (clip != null && expectedDialog != null && node.root === expectedDialog.root) {
                windowTouch.intersect(clip).toString()
            } else "unresolved window or clip"
            return "$label id=${node.id} text=$text description=$description role=$role " +
                "root=#${System.identityHashCode(node.root)} positionInRoot=$position positionInWindow=${node.positionInWindow} " +
                "layoutInRoot=$layout visibleLayoutInRoot=${node.boundsInRoot} layoutInWindow=${node.boundsInWindow} " +
                "touchInRoot=$touch origin=$origin touchInWindow=$windowTouch " +
                "shelfAncestor=$shelfAncestor clip=$clip finalInWindow=$finalBounds"
        }

        val dialogMatcher = isDialog()
        val locatedDialogs = rule.onAllNodes(dialogMatcher).fetchSemanticsNodes()
        check(locatedDialogs.size == 1) {
            "Expected one actual dialog; found ${locatedDialogs.size}. " +
                locatedDialogs.joinToString("\n") { describe("candidate dialog", it) }
        }
        val locatedDialog = locatedDialogs.single()
        val root = locatedDialog.root as? ViewRootForTest ?: error(describe("Expected Android dialog", locatedDialog))
        val localTap = rule.runOnIdle {
            check(root.view.isAttachedToWindow) { "Dialog root #${System.identityHashCode(root)} detached before measurement" }
            val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
            fun unique(matcher: SemanticsMatcher): SemanticsNode {
                val matches = nodes.filter(matcher::matches)
                check(matches.size == 1) {
                    "Expected one ${matcher.description} in dialog root #${System.identityHashCode(root)}, " +
                        "found ${matches.map { it.id }}"
                }
                return matches.single()
            }

            val dialogNode = unique(dialogMatcher)
            val actionNode = unique(action)
            val competingNode = unique(competingAction)
            val viewportNode = scrollViewport?.let(::unique)
            val enabledAction = hasAnyAncestor(dialogMatcher) and hasClickAction() and isEnabled()
            val peers = nodes.filter {
                enabledAction.matches(it) && it.id != actionNode.id && it.layoutInfo.isAttached && it.layoutInfo.isPlaced
            }
            val density = dialogNode.layoutInfo.density
            assertEquals("Dialog font scale", 2f, density.fontScale, 0f)
            assertEquals("Action font scale", 2f, actionNode.layoutInfo.density.fontScale, 0f)
            assertEquals("Action density", density.density, actionNode.layoutInfo.density.density, 0f)
            assertTrue("Dialog content is wider than 320 dp: ${dialogNode.size.width / density.density}",
                dialogNode.size.width <= 320f * density.density + 1f)

            val nativeVisible = AndroidRect()
            check(root.view.getLocalVisibleRect(nativeVisible)) { "The Android dialog root is not visible" }
            val nativeOrigin = IntArray(2)
            root.view.getLocationInWindow(nativeOrigin)
            val nativeViewport = Rect(
                (nativeOrigin[0] + nativeVisible.left).toFloat(), (nativeOrigin[1] + nativeVisible.top).toFloat(),
                (nativeOrigin[0] + nativeVisible.right).toFloat(), (nativeOrigin[1] + nativeVisible.bottom).toFloat(),
            )
            val rootToWindow = dialogNode.positionInWindow - dialogNode.positionInRoot
            val dialogWindow = dialogNode.boundsInWindow.intersect(nativeViewport)
            val shelfClip = viewportNode?.boundsInWindow?.intersect(dialogWindow)

            fun isInShelf(node: SemanticsNode): Boolean =
                viewportNode != null && generateSequence(node.parent) { it.parent }
                    .any { it.id == viewportNode.id && it.root === viewportNode.root }

            fun clipFor(node: SemanticsNode): Rect = if (isInShelf(node)) requireNotNull(shelfClip) else dialogWindow

            fun describeControl(label: String, node: SemanticsNode, clip: Rect): String =
                describe(label, node, clip, dialogNode, viewportNode?.id?.takeIf { isInShelf(node) })

            fun requireSameWindow(label: String, node: SemanticsNode, clip: Rect) {
                val ownOrigin = node.positionInWindow - node.positionInRoot
                assertTrue(
                    "Ambiguous dialog window: expected root #${System.identityHashCode(root)} origin=$rootToWindow. " +
                        describeControl(label, node, clip),
                    node.root === root && abs(ownOrigin.x - rootToWindow.x) < .01f &&
                        abs(ownOrigin.y - rootToWindow.y) < .01f,
                )
            }

            assertEquals(
                "The dialog changed between selection and measurement: ${describe("located dialog", locatedDialog)}; " +
                    describeControl("measured dialog", dialogNode, nativeViewport),
                locatedDialog.id, dialogNode.id,
            )
            requireSameWindow("dialog", dialogNode, nativeViewport)
            viewportNode?.let { requireSameWindow("shelf viewport", it, dialogWindow) }
            requireSameWindow("target", actionNode, clipFor(actionNode))
            requireSameWindow("named competitor", competingNode, clipFor(competingNode))
            if (viewportNode != null) {
                assertTrue(
                    "Target and named competitor must belong to the measured shelf viewport. " +
                        describeControl("shelf viewport", viewportNode, dialogWindow) + "\n" +
                        describeControl("target", actionNode, clipFor(actionNode)) + "\n" +
                        describeControl("named competitor", competingNode, clipFor(competingNode)),
                    isInShelf(actionNode) && isInShelf(competingNode),
                )
            }
            for (node in listOf(dialogNode, actionNode, competingNode)) {
                val clip = clipFor(node)
                assertTrue("Dialog control is not visible: ${describeControl("control", node, clip)}",
                    node.layoutInfo.isAttached && node.layoutInfo.isPlaced && !node.boundsInWindow.intersect(clip).isEmpty)
            }
            assertTrue("Target or named competitor is disabled",
                isEnabled().matches(actionNode) && isEnabled().matches(competingNode))

            fun windowTouch(node: SemanticsNode): Rect =
                node.touchBoundsInRoot.translate(node.positionInWindow - node.positionInRoot)

            val actionViewport = clipFor(actionNode)
            val hitBounds = windowTouch(actionNode)
            val visibleBounds = hitBounds.intersect(actionViewport)
            val minimum = (48f * density.density).roundToInt()
            assertEquals("Clipped dialog action: $hitBounds vs $actionViewport", hitBounds, visibleBounds)
            assertTrue("Visible action is smaller than 48 dp: $visibleBounds",
                visibleBounds.width >= minimum && visibleBounds.height >= minimum)
            assertTrue("Action layout is clipped: ${actionNode.boundsInWindow} vs ${actionNode.size}",
                actionNode.boundsInWindow.width + 1f >= actionNode.size.width &&
                    actionNode.boundsInWindow.height + 1f >= actionNode.size.height)

            peers.forEach { requireSameWindow("enabled peer", it, clipFor(it)) }
            for (peer in peers) {
                val clip = clipFor(peer)
                val peerBounds = windowTouch(peer).intersect(clip)
                if (!peerBounds.isEmpty && visibleBounds.overlaps(peerBounds)) {
                    fail(buildString {
                        appendLine("Action overlaps an enabled dialog control.")
                        appendLine(describeControl("dialog", dialogNode, nativeViewport))
                        viewportNode?.let { appendLine(describeControl("shelf viewport", it, dialogWindow)) }
                        appendLine(describeControl("target", actionNode, actionViewport))
                        appendLine(describeControl("named competitor", competingNode, clipFor(competingNode)))
                        append(describeControl("overlapping peer", peer, clip))
                    })
                }
            }

            if (expectedOpenLabel != null) {
                val label = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false).single { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == expectedOpenLabel } == true &&
                        generateSequence(node) { it.parent }.any { it.id == actionNode.id && it.root === root }
                }
                requireSameWindow("Open text", label, actionViewport)
                assertTrue("Open text must be attached and placed", label.layoutInfo.isAttached && label.layoutInfo.isPlaced)
                val readLayout = checkNotNull(label.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action) {
                    "Missing actual text layout for $expectedOpenLabel"
                }
                val layouts = mutableListOf<TextLayoutResult>()
                assertTrue("Could not read the actual Open text layout for $expectedOpenLabel", readLayout(layouts))
                val layout = layouts.single()
                assertEquals(expectedOpenLabel, layout.layoutInput.text.text)
                assertTrue("Open is smaller than the 14 sp Material button label: ${layout.layoutInput.style.fontSize}",
                    layout.layoutInput.style.fontSize.value >= 14f)
                val lineCount = layout.lineCount
                val lastLine = lineCount - 1
                val visibleLastEnd = if (lastLine >= 0) {
                    runCatching { layout.getLineEnd(lastLine, visibleEnd = true) }
                } else null
                val failedTerms = buildList {
                    if (lineCount <= 0) add("lineCount > 0")
                    if (layout.hasVisualOverflow) add("!hasVisualOverflow")
                    if (visibleLastEnd?.getOrNull() != expectedOpenLabel.length) {
                        add("visibleLastEnd == ${expectedOpenLabel.length}")
                    }
                }

                val textClip = label.boundsInWindow.intersect(visibleBounds)
                if (failedTerms.isNotEmpty()) {
                    val logicalLastEnd = if (lastLine >= 0) {
                        runCatching { layout.getLineEnd(lastLine, visibleEnd = false) }
                    } else null
                    val visibleEnd = visibleLastEnd?.getOrNull()
                    val glyphBounds = if (visibleEnd == null || visibleEnd !in 1..expectedOpenLabel.length) {
                        "unavailable (no valid visible end)"
                    } else {
                        runCatching {
                            (0 until visibleEnd).filterNot { expectedOpenLabel[it].isWhitespace() }
                                .joinToString { index ->
                                    val bounds = layout.getBoundingBox(index).translate(label.positionInWindow)
                                    "$index=$bounds"
                                }
                        }.fold(
                            onSuccess = { it },
                            onFailure = { "unavailable (${it.javaClass.simpleName}: ${it.message})" },
                        )
                    }
                    fail(buildString {
                        appendLine("Open only laid out part of ‘$expectedOpenLabel’. First failed term: ${failedTerms.first()}")
                        appendLine("Other failed terms: ${failedTerms.drop(1).ifEmpty { listOf("none") }.joinToString()}")
                        appendLine(
                            "lineCount=$lineCount logicalLastEnd=${logicalLastEnd ?: "unavailable (no lines)"} " +
                                "visibleLastEnd=${visibleLastEnd ?: "unavailable (no lines)"}",
                        )
                        appendLine("didOverflowWidth=${layout.didOverflowWidth} didOverflowHeight=${layout.didOverflowHeight}")
                        appendLine(
                            "paragraphWidth=${layout.multiParagraph.width} measuredSize=${layout.size} " +
                                "layoutInputConstraints=${layout.layoutInput.constraints}",
                        )
                        appendLine(
                            "placedLabelInWindow=${label.boundsInWindow} labelPositionInWindow=${label.positionInWindow} " +
                                "reachableActionInWindow=$visibleBounds viewportInWindow=$actionViewport",
                        )
                        append("glyphClipInWindow=$textClip visibleGlyphBoundsInWindow=$glyphBounds")
                    })
                }
                assertFalse("Open text is outside the visible action: $textClip", textClip.isEmpty)
                val textClipWithPixelTolerance = textClip.inflate(1f)
                expectedOpenLabel.indices.filterNot { expectedOpenLabel[it].isWhitespace() }.forEach { index ->
                    val character = layout.getBoundingBox(index).translate(label.positionInWindow)
                    assertTrue("Open text ‘${expectedOpenLabel[index]}’ at $index is clipped: $character vs $textClip",
                        !character.isEmpty && character == character.intersect(textClipWithPixelTolerance))
                }
            }

            val direction = competingNode.boundsInWindow.center - visibleBounds.center
            val inset = 3f * density.density
            val tapInWindow = if (abs(direction.x) >= abs(direction.y)) {
                val x = if (direction.x < 0f) visibleBounds.left + inset else visibleBounds.right - inset
                Offset(x, visibleBounds.center.y)
            } else {
                val y = if (direction.y < 0f) visibleBounds.top + inset else visibleBounds.bottom - inset
                Offset(visibleBounds.center.x, y)
            }
            tapInWindow - rootToWindow - dialogNode.boundsInRoot.topLeft
        }
        val sameDialog = dialogMatcher and SemanticsMatcher("measured dialog id ${locatedDialog.id} and root") {
            it.id == locatedDialog.id && it.root === root
        }
        rule.onNode(sameDialog).performTouchInput { click(localTap) }
    }

    @Test fun stalePhotoUpdateAndReplaceRequireAnExplicitNewProject() = withProjects { storage ->
        val red = photo("gz-stale-save-red.png", Color.RED)
        val blue = photo("gz-stale-save-blue.png", Color.BLUE)
        val originals = listOf(red, blue).associateWith { uri ->
            requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
        }
        val initial = GifDocument(frames = listOf(red.toString(), blue.toString()), delayMs = 350)
        val name = "Changed photo project"
        assertTrue(GifStore.save(storage, name, initial))
        val firstRef = requireNotNull(GifStore.loadNamed(storage, name)).project
        mount(storage.filesDir)
        videoOpen(name)
        waitPhotoColor(Color.RED)
        rule.onNodeWithText("Timing").performScrollTo().performClick()
        rule.onNodeWithText("Play once").performClick()
        rule.waitUntil(15_000) { !current.forever }
        val working = current
        val foreign = initial.copy(delayMs = 610)
        assertTrue(GifStore.save(storage, name, foreign))
        val foreignRef = requireNotNull(GifStore.loadNamed(storage, name)).project
        assertEquals(firstRef.id, foreignRef.id)
        assertNotEquals(firstRef.version, foreignRef.version)

        photoSave()
        awaitText("GIF project not saved")
        rule.onNodeWithText("Retry", substring = false).assertDoesNotExist()
        val abandonedCopy = requireNotNull(rule.onNodeWithText("Choose another name")
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        rule.onNodeWithText("Cancel").performClick()
        rule.runOnIdle { abandonedCopy() }
        rule.onNode(hasSetTextAction()).assertDoesNotExist()
        assertEquals(working, current)
        assertEquals(foreignRef, GifStore.loadNamed(storage, name)?.project)
        assertEquals(foreign, GifStore.load(storage, name))
        rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == initial }
        rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == working }

        photoSave()
        awaitText("GIF project not saved")
        rule.onNodeWithText("Choose another name").performClick()
        rule.onNodeWithText("Save GIF project as").assertIsDisplayed()
        assertEquals("", draftName())
        submitName("Rescued photo copy")
        val rescued = requireNotNull(GifStore.loadNamed(storage, "Rescued photo copy"))
        assertEquals(working, rescued.content)
        assertNotEquals(foreignRef.id, rescued.project.id)
        assertEquals(foreignRef, GifStore.loadNamed(storage, name)?.project)

        videoFile("Save project as…")
        rule.onNode(hasSetTextAction()).performTextReplacement(name)
        rule.onNodeWithText("Save", substring = false).performClick()
        awaitText("Replace GIF project?")
        val abandonedConflictName = requireNotNull(rule.onNodeWithText("Choose another name")
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        val abandonedConflictCancel = requireNotNull(rule.onNodeWithText("Cancel")
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        val secondForeign = initial.copy(delayMs = 830)
        assertTrue(GifStore.save(storage, name, secondForeign))
        val secondForeignRef = requireNotNull(GifStore.loadNamed(storage, name)).project
        assertNotEquals(foreignRef.version, secondForeignRef.version)
        rule.onNodeWithText("Replace", substring = false).performClick()
        awaitText("GIF project not saved")
        rule.onNodeWithText("Retry", substring = false).assertDoesNotExist()
        assertEquals(working, current)
        assertEquals(secondForeignRef, GifStore.loadNamed(storage, name)?.project)
        rule.runOnIdle { abandonedConflictName() }
        rule.onNodeWithText("GIF project not saved").assertIsDisplayed()
        rule.onNode(hasSetTextAction()).assertDoesNotExist()
        assertEquals(working, current)
        assertEquals(secondForeignRef, GifStore.loadNamed(storage, name)?.project)
        assertEquals(secondForeign, GifStore.load(storage, name))
        val abandonedRefusalCancel = requireNotNull(rule.onNodeWithText("Cancel")
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        rule.onNodeWithText("Choose another name").performClick()
        rule.onNode(hasSetTextAction()).performTextReplacement("Replacement rescued")
        rule.runOnIdle { abandonedConflictCancel() }
        rule.onNodeWithText("Save GIF project as").assertIsDisplayed()
        assertEquals("Replacement rescued", draftName())
        assertEquals(working, current)
        assertEquals(secondForeignRef, GifStore.loadNamed(storage, name)?.project)
        rule.runOnIdle { abandonedRefusalCancel() }
        rule.onNodeWithText("Save GIF project as").assertIsDisplayed()
        assertEquals("Replacement rescued", draftName())
        assertEquals(working, current)
        assertEquals(secondForeignRef, GifStore.loadNamed(storage, name)?.project)
        submitName()
        val secondCopy = requireNotNull(GifStore.loadNamed(storage, "Replacement rescued"))
        assertEquals(working, secondCopy.content)
        assertNotEquals(secondForeignRef.id, secondCopy.project.id)
        assertEquals(rescued, GifStore.loadNamed(storage, "Rescued photo copy"))
        assertEquals(secondForeign, GifStore.load(storage, name))

        restartWorkspace()
        videoOpen("Replacement rescued")
        rule.waitUntil(15_000) { current == working }
        waitPhotoColor(Color.RED)
        assertEquals(working, current)
        photoOpen(name)
        rule.waitUntil(15_000) { current == secondForeign }
        waitPhotoColor(Color.RED)
        assertEquals(secondForeign, current)
        assertEquals(secondForeignRef, GifStore.loadNamed(storage, name)?.project)
        originals.forEach { (uri, bytes) ->
            assertArrayEquals(bytes, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
        }
    }

    @Test fun fullPhotoLibraryReturnsToWorkAndStorageFailureStillRetries() = withProjects { storage ->
        val red = photo("gz-full-save-red.png", Color.RED)
        val blue = photo("gz-full-save-blue.png", Color.BLUE)
        val originals = listOf(red, blue).associateWith { uri ->
            requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
        }
        val initial = GifDocument(frames = listOf(red.toString(), blue.toString()))
        val protected = (1..12).associate { slot -> "Capacity $slot" to initial.copy(delayMs = 350 + slot * 10) }
        protected.forEach { (name, document) -> assertTrue(GifStore.save(storage, name, document)) }
        val references = protected.keys.associateWith { requireNotNull(GifStore.loadNamed(storage, it)).project }
        assertEquals(12, GifStore.names(storage).size)
        mount(storage.filesDir, initial)
        waitPhotoColor(Color.RED)
        rule.onNodeWithText("Timing").performScrollTo().performClick()
        rule.onNodeWithText("Play once").performClick()
        rule.waitUntil(15_000) { !current.forever }
        val working = current
        photoSave()
        val abandonedName = requireNotNull(rule.onNode(hasSetTextAction()).fetchSemanticsNode()
            .config[SemanticsActions.SetText].action)
        val abandonedSave = requireNotNull(rule.onNodeWithText("Save", substring = false).fetchSemanticsNode()
            .config[SemanticsActions.OnClick].action)
        submitName("Capacity recovery")
        awaitText("GIF project not saved")
        rule.runOnIdle {
            abandonedName(androidx.compose.ui.text.AnnotatedString("Retired name"))
            abandonedSave()
        }
        rule.onNodeWithText("The saved GIF project list is full", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Retry", substring = false).assertDoesNotExist()
        rule.onNodeWithText("Choose another name", substring = false).assertDoesNotExist()
        rule.onNodeWithText("Cancel").performClick()
        assertEquals(working, current)
        assertNull(GifStore.loadNamed(storage, "Capacity recovery"))
        assertEquals(12, GifStore.names(storage).size)

        videoFile("Open project…")
        rule.onNodeWithContentDescription("Delete Capacity 12").performScrollTo().performClick()
        awaitText("Delete GIF project?")
        rule.onNodeWithText("Delete", substring = false).performClick()
        awaitText("Saved GIF projects")
        rule.onNodeWithText("Close").performClick()
        assertEquals(working, current)
        assertEquals(11, GifStore.names(storage).size)

        val name = "Capacity recovery"
        val key = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8))
        val base = File(storage.filesDir, "gz_gif_projects/$key.gzgif")
        val obstruction = File(base.path + ".new")
        assertTrue(obstruction.mkdir())
        photoSave()
        rule.onNode(hasSetTextAction()).performTextReplacement(name)
        rule.runOnIdle {
            abandonedName(androidx.compose.ui.text.AnnotatedString("Retired name"))
            abandonedSave()
        }
        assertEquals(name, draftName())
        assertNull(GifStore.loadNamed(storage, name))
        assertEquals(working, current)
        submitName()
        awaitText("GIF project not saved")
        rule.onNodeWithText("Could not save this GIF project. Retry or cancel; your edits remain here.")
            .assertIsDisplayed()
        rule.onNodeWithText("Retry", substring = false).assertIsEnabled()
        assertEquals(working, current)
        assertNull(GifStore.loadNamed(storage, name))
        assertTrue(obstruction.isDirectory)
        assertTrue(obstruction.delete())
        rule.onNodeWithText("Retry", substring = false).performClick()
        rule.waitUntil(15_000) {
            GifStore.loadNamed(storage, name)?.content == working &&
                rule.onAllNodesWithText("Saving GIF project").fetchSemanticsNodes().isEmpty() &&
                rule.onAllNodesWithText("GIF project not saved").fetchSemanticsNodes().isEmpty()
        }
        assertEquals(working, current)
        assertEquals(12, GifStore.names(storage).size)
        protected.filterKeys { it != "Capacity 12" }.forEach { (savedName, document) ->
            assertEquals(document, GifStore.load(storage, savedName))
            assertEquals(references.getValue(savedName), GifStore.loadNamed(storage, savedName)?.project)
        }
        restartWorkspace()
        videoOpen(name)
        rule.waitUntil(15_000) { current == working }
        waitPhotoColor(Color.RED)
        assertEquals(working, current)
        originals.forEach { (uri, bytes) ->
            assertArrayEquals(bytes, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
        }
    }

    @Test fun failedNamedLegacyUpdateKeepsAcknowledgedGifOpenable() = withProjects { storage ->
        val red = photo("gz-legacy-update-red.png", Color.RED)
        val blue = photo("gz-legacy-update-blue.png", Color.BLUE)
        val originals = listOf(red, blue).associateWith { uri ->
            requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
        }
        val name = "Legacy GIF update"
        val legacy = GifDocument(frames = listOf(red.toString(), blue.toString()), delayMs = 105)
        assertTrue(GifStore.save(storage, name, legacy))
        val before = requireNotNull(GifStore.loadNamed(storage, name))
        val key = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8))
        val base = File(storage.filesDir, "gz_gif_projects/$key.gzgif")
        val acknowledged = base.readBytes()
        assertEquals(5, JSONObject(acknowledged.toString(Charsets.UTF_8)).getInt("version"))

        fun adoptHolds(): GifDocument {
            rule.onNodeWithText("Timing").performScrollTo().performClick()
            rule.onNodeWithText("Set individual holds").performScrollTo().performClick()
            rule.waitUntil(15_000) { current.photoTrack != null }
            val draft = current
            val track = requireNotNull(draft.photoTrack)
            assertEquals(legacy.frames, track.frames.map { it.uri })
            assertEquals(listOf(110, 110), track.frames.map { it.holdMs })
            assertEquals(105, draft.delayMs)
            return draft
        }

        mount(storage.filesDir)
        videoOpen(name)
        waitPhotoColor(Color.RED)
        assertEquals(legacy, current)
        val firstDraft = adoptHolds()
        val obstruction = File(base.path + ".new")
        assertTrue(obstruction.mkdir())
        val otherFile = File(obstruction, "keep")
        val otherBytes = byteArrayOf(17, 31, 53)
        otherFile.writeBytes(otherBytes)

        photoSave()
        awaitText("GIF project not saved")
        rule.onNodeWithText("Could not save this GIF project. Retry or cancel; your edits remain here.")
            .assertIsDisplayed()
        rule.onNodeWithText("Retry", substring = false).assertIsEnabled()
        assertEquals(firstDraft, current)
        assertArrayEquals(acknowledged, base.readBytes())
        assertArrayEquals(otherBytes, otherFile.readBytes())
        rule.onNodeWithText("Cancel", substring = false).performClick()
        rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == legacy }
        rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
        rule.waitUntil(15_000) { current == firstDraft }

        restartWorkspace()
        videoOpen(name)
        waitPhotoColor(Color.RED)
        assertEquals(legacy, current)
        assertEquals(before, GifStore.loadNamed(storage, name))
        assertArrayEquals(acknowledged, base.readBytes())
        assertArrayEquals(otherBytes, otherFile.readBytes())

        assertTrue(otherFile.delete())
        assertTrue(obstruction.delete())
        val acceptedDraft = adoptHolds()
        photoSave()
        rule.waitUntil(15_000) { GifStore.loadNamed(storage, name)?.content == acceptedDraft }
        awaitText("GIF project saved")
        val after = requireNotNull(GifStore.loadNamed(storage, name))
        assertEquals(before.project.id, after.project.id)
        assertNotEquals(before.project.version, after.project.version)
        assertEquals(6, JSONObject(base.readText(Charsets.UTF_8)).getInt("version"))
        assertEquals(listOf(name), GifStore.names(storage))

        restartWorkspace()
        videoOpen(name)
        waitPhotoColor(Color.RED)
        assertEquals(acceptedDraft, current)
        assertEquals(after, GifStore.loadNamed(storage, name))
        originals.forEach { (uri, bytes) ->
            assertArrayEquals(bytes, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
        }
    }

    private val media = mutableListOf<Uri>()

    private fun withProjects(test: (Context) -> Unit) {
        val folder = Files.createTempDirectory(target.cacheDir.toPath(), "gz-gif-identities-").toFile()
        try {
            test(isolate(target, folder))
        } finally {
            media.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    private fun isolate(base: Context, folder: File): Context =
        object : ContextWrapper(base) { override fun getFilesDir(): File = folder }

    private fun mount(
        folder: File,
        initial: GifDocument = GifDocument(),
        compact: Boolean = false,
        chooseVideo: () -> Uri? = { null }
    ) {
        current = initial
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?
                ) {
                    check(contract is ActivityResultContracts.PickVisualMedia)
                    val chosen = requireNotNull(chooseVideo())
                    dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(chosen))
                }
            }
        }
        rule.setContent {
            val base = LocalContext.current
            val isolated = remember(base) { isolate(base, folder) }
            CompositionLocalProvider(
                LocalContext provides isolated,
                LocalActivityResultRegistryOwner provides owner
            ) {
                if (compact) {
                    val configuration = base.resources.configuration
                    val displayMetrics = base.resources.displayMetrics
                    val density = LocalDensity.current
                    assertEquals("Native window width in dp", 320, configuration.screenWidthDp)
                    assertEquals("Native font scale", 2f, configuration.fontScale, 0f)
                    assertEquals("Editor density", displayMetrics.density, density.density, 0f)
                    assertEquals("Editor font scale", 2f, density.fontScale, 0f)
                    assertEquals("Native window width in pixels",
                        320f * density.density, displayMetrics.widthPixels.toFloat(), 1f)
                }
                key(workspaceGeneration) {
                    var document by remember {
                        mutableStateOf(if (workspaceGeneration == 0) initial else GifDocument())
                    }
                    GifMakerScreen(document, { document = it; current = it }, {}, {})
                }
            }
        }
    }

    private fun restartWorkspace() {
        rule.runOnIdle {
            current = GifDocument()
            workspaceGeneration++
        }
        rule.onNodeWithText("Select one video to turn into a GIF").assertIsDisplayed()
    }

    private fun video(asset: String): Uri = publish(
        MediaStore.Video.Media.EXTERNAL_CONTENT_URI, asset, "video/mp4"
    ) { out -> instrumentation.context.assets.open(asset).use { it.copyTo(out) } }

    private fun photo(name: String, marker: Int): Uri {
        val uri = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, name, "image/png") { out ->
            val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(marker)
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
            } finally {
                bitmap.recycle()
            }
        }
        val pending = MediaStore.MediaColumns.IS_PENDING
        requireNotNull(resolver.query(uri, arrayOf(pending), null, null, null)).use { row ->
            assertTrue("The photo fixture must be queryable after publication", row.moveToFirst())
            assertEquals("The photo fixture must be published before mounting GIF", 0, row.getInt(0))
        }
        val source = requireNotNull(resolver.openInputStream(uri)) { "Cannot reopen photo fixture $name" }.use { input ->
            requireNotNull(BitmapFactory.decodeStream(input)) { "Cannot decode photo fixture $name" }
        }
        try {
            assertEquals(32, source.width)
            assertEquals(32, source.height)
            assertEquals("The published photo fixture must contain its source marker", marker, source.getPixel(16, 16))
        } finally {
            source.recycle()
        }
        return uri
    }

    private fun publish(collection: Uri, name: String, mime: String, write: (OutputStream) -> Unit): Uri {
        val metadata = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = requireNotNull(resolver.insert(collection, metadata))
        media.add(uri)
        requireNotNull(resolver.openOutputStream(uri)).use(write)
        val published = resolver.update(
            uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null
        )
        assertEquals("MediaStore must publish the one fixture row", 1, published)
        return uri
    }

    private fun awaitText(text: String) {
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun videoFile(item: String) {
        rule.onNodeWithText("Options").performClick()
        rule.onNodeWithText(item).performClick()
    }

    private fun videoOpen(name: String) {
        videoFile("Open project…")
        rule.onNodeWithText(name).performScrollTo().performClick()
    }

    private fun videoSave() = videoFile("Save project")

    private fun photoOpen(name: String) {
        videoFile("Open project…")
        rule.onNodeWithText(name).performScrollTo().performClick()
    }

    private fun photoSave() = videoFile("Save project")

    private fun draftName(): String =
        rule.onNode(hasSetTextAction()).fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun submitName(name: String? = null) {
        if (name != null) rule.onNode(hasSetTextAction()).performTextReplacement(name)
        rule.onNodeWithText("Save").performClick()
         rule.waitUntil(15_000) {
            rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty() &&
                rule.onAllNodesWithText("Saving GIF project").fetchSemanticsNodes().isEmpty()
        }
    }

    private fun waitVideo(uri: Uri, reverse: Boolean) {
        rule.waitUntil(15_000) {
            val active = current.video
            active != null && active.uri == uri.toString() && active.reverse == reverse
        }
        awaitText("Play")
        rule.waitUntil(15_000) {
            rule.onAllNodesWithContentDescription("GIF preview, frame 1").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitPhotoColor(expected: Int) {
        val description = "Animated GIF frame preview"
        var observation = "no preview observation"
        var sawUnavailablePhoto = false
        try {
            rule.waitUntil(15_000) {
                val frames = rule.onAllNodesWithContentDescription(description).fetchSemanticsNodes()
                val headers = rule.onAllNodesWithTag("workspace-header").fetchSemanticsNodes()
                val playbackControls = rule.onAllNodes(hasText("▶ Play") and hasClickAction()).fetchSemanticsNodes()
                if (frames.size != 1 || headers.size != 1 || playbackControls.size != 1) {
                    sawUnavailablePhoto = sawUnavailablePhoto || rule.onAllNodesWithText(
                        "unavailable. Remove or replace it.", substring = true
                    ).fetchSemanticsNodes().isNotEmpty()
                    observation = "preview=${frames.size}, header=${headers.size}, " +
                        "Play=${playbackControls.size}, photoUnavailable=$sawUnavailablePhoto"
                    return@waitUntil false
                }
                val frame = frames.single().boundsInRoot
                val header = headers.single().boundsInRoot
                val playback = playbackControls.single().boundsInRoot

                // The square photo is fitted in a full-window node. Its screenshot also
                // includes the header and the lower controls drawn over that window.
                val halfSide = minOf(frame.width, frame.height) / 2
                val top = maxOf(frame.center.y - halfSide, header.bottom)
                val bottom = minOf(frame.center.y + halfSide, playback.top)
                observation = "frame=$frame, header=$header, playback=$playback"
                if (bottom - top < 8f) return@waitUntil false

                val image = rule.onNodeWithContentDescription(description).captureToImage().asAndroidBitmap()
                try {
                    val x = image.width / 2
                    val y = (((top + bottom) / 2 - frame.top) * image.height / frame.height).toInt()
                    val pixels = (-2..2).flatMap { dy -> (-2..2).map { dx ->
                        image.getPixel(x + dx, y + dy)
                    } }.toSet()
                    observation += ", capture=${image.width}×${image.height}, sample=($x,$y), " +
                        "colors=${pixels.map { it.toUInt().toString(16) }}"
                    pixels == setOf(expected)
                } finally {
                    image.recycle()
                }
            }
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError("Expected rendered GIF color ${expected.toUInt().toString(16)}; $observation", timeout)
        }
    }
}
