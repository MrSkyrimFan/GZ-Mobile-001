package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.app.ActivityOptionsCompat
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreen
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CollageReopenUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun duplicateUriSelectionSurvivesMovementAndUndo() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = target.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-tile-selection.png")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
        val source = Bitmap.createBitmap(12, 12, Bitmap.Config.ARGB_8888)
        try {
            source.eraseColor(Color.RED)
            requireNotNull(resolver.openOutputStream(uri, "wt")).use {
                assertTrue(source.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            val first = CollagePhoto(uri.toString(), EditDocument(grade = Grade(exposure = -.2f)))
            val second = CollagePhoto(uri.toString(), EditDocument(grade = Grade(exposure = .2f)))
            var observed = CollageDocument(listOf(first, second))
            rule.setContent {
                var current by remember { mutableStateOf(observed) }
                CollageWorkspaceScreen(current, { current = it; observed = it }, {})
            }
            rule.waitUntil(15_000) {
                rule.onAllNodesWithContentDescription("Photo collage preview").fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithText("Photos", substring = false).performClick()
            val actions = rule.onNodeWithTag("collage-tile-actions")
            actions.performScrollToNode(hasText("Move right"))
            rule.onNodeWithText("Move right").performClick()
            rule.runOnIdle { assertEquals(listOf(second, first), observed.photos) }
            rule.onNodeWithContentDescription("Undo").performClick()
            rule.runOnIdle { assertEquals(listOf(first, second), observed.photos) }

            actions.performScrollToNode(hasText("Remove photo"))
            rule.onNodeWithText("Remove photo").performClick()
            rule.runOnIdle { assertEquals(listOf(second), observed.photos) }
        } finally {
            source.recycle()
            resolver.delete(uri, null, null)
        }
    }

    @Test fun missingSavedTileClearsPreviousPreviewAndRelinksWithItsEdits() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = Files.createTempDirectory(target.cacheDir.toPath(), "collage-relink-").toFile()
        val storage = object : ContextWrapper(target) { override fun getFilesDir(): File = folder }
        val resolver = target.contentResolver
        val owned = mutableListOf<Uri>()
        val bitmap = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
        try {
            fun png(color: Int): ByteArray {
                bitmap.eraseColor(color)
                return ByteArrayOutputStream().also {
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }.toByteArray()
            }
            fun publish(bytes: ByteArray): Uri {
                val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-collage-relink-${System.nanoTime()}.png")
                        put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    })).also { owned += it }
                requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                assertEquals(1, resolver.update(uri,
                    ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null))
                return uri
            }
            fun read(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
            fun overwrite(uri: Uri, bytes: ByteArray) =
                requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            val selectedBytes = png(Color.RED)
            val siblingBytes = png(Color.GREEN)
            val wrongBytes = png(Color.BLUE)
            val changedDuringConfirmation = publish(selectedBytes)
            val adopted = publish(selectedBytes)
            val exactCopy = publish(selectedBytes)
            val different = publish(wrongBytes)
            val sibling = publish(siblingBytes)
            val hash = MessageDigest.getInstance("SHA-256").digest(selectedBytes)
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            val identity = ProMaskSourceRef(hash, selectedBytes.size.toLong(), ProPixelSize(24, 24))
            val keptEdits = EditDocument(grade = Grade(exposure = -.3f))
            val valid = CollagePhoto(sibling.toString(), EditDocument(mirrored = true))
            val missing = CollagePhoto("content://gz.test.unavailable/missing", keptEdits)
            val original = CollageDocument(listOf(missing, valid))
            assertTrue(CollageStore.save(storage, "Intact A", CollageDocument(listOf(valid, valid.copy(id = "second-A")))))
            assertTrue(CollageStore.save(storage, "Missing B", original))
            val originalRecord = requireNotNull(CollageStore.loadNamed(storage, "Missing B"))
            val originalFiles = File(folder, "gz_collages").listFiles()!!.filter { it.extension == "gzc" }
                .associateWith { it.readBytes() }
            assertEquals(2, originalFiles.size)

            var picked = changedDuringConfirmation
            val picker = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(
                        requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
                        options: ActivityOptionsCompat?
                    ) {
                        dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(picked))
                    }
                }
            }
            val epoch = mutableIntStateOf(0)
            var observed = CollageDocument()
            rule.setContent {
                val host = LocalContext.current
                val context = remember(host) {
                    object : ContextWrapper(host) { override fun getFilesDir(): File = folder }
                }
                CompositionLocalProvider(
                    LocalContext provides context, LocalActivityResultRegistryOwner provides picker
                ) {
                    key(epoch.intValue) {
                        var current by remember { mutableStateOf(CollageDocument()) }
                        CollageWorkspaceScreen(current, { current = it; observed = it }, {})
                    }
                }
            }
            fun waitText(message: String) {
                rule.waitUntil(15_000) {
                    rule.onAllNodesWithText(message, substring = true).fetchSemanticsNodes().isNotEmpty()
                }
            }
            fun tap(label: String) {
                val node = rule.onNodeWithText(label, substring = false)
                if (!node.isDisplayed()) node.performScrollTo()
                node.assertIsDisplayed().assertIsEnabled().performClick()
            }
            fun openNamed(name: String) {
                tap("Options")
                tap("Open project…")
                waitText(name)
                tap(name)
                tap("Open")
            }
            fun visiblePreview() {
                rule.waitUntil(15_000) {
                    rule.onNodeWithContentDescription("Photo collage preview").isDisplayed()
                }
            }
            fun relink() {
                rule.onNodeWithTag("collage-tile-actions").performScrollToNode(hasText("Relink source"))
                rule.onNodeWithText("Relink source", substring = false).assertIsEnabled().performClick()
            }
            fun confirmSource() {
                rule.onNode(hasText("Use this source", substring = false) and hasAnyAncestor(isDialog())).performClick()
            }

            openNamed("Intact A")
            visiblePreview()
            rule.onNodeWithText("Photos", substring = false).performClick()
            openNamed("Missing B")
            waitText("Photo 1 is inaccessible.")
            rule.onNodeWithContentDescription("Photo collage preview").assertDoesNotExist()
            relink()
            waitText("We could not compare the previous source bytes.")
            rule.onNodeWithText("Confirm tile source", substring = false).assertIsDisplayed()
            rule.runOnIdle {
                assertEquals("Relink must remain provisional until confirmation", original, observed)
            }
            overwrite(changedDuringConfirmation, wrongBytes)
            assertArrayEquals(wrongBytes, read(changedDuringConfirmation))
            confirmSource()
            waitText("The file changed while confirming.")
            rule.onNodeWithText("Confirm tile source", substring = false).assertDoesNotExist()
            rule.onNodeWithContentDescription("Photo collage preview").assertDoesNotExist()
            rule.runOnIdle {
                assertEquals(original, observed)
                picked = adopted
            }
            relink()
            waitText("We could not compare the previous source bytes.")
            rule.runOnIdle { assertEquals(original, observed) }
            confirmSource()
            val working = original.copy(photos = listOf(missing.copy(uri = adopted.toString(), sourceIdentity = identity), valid))
            rule.waitUntil(15_000) { observed == working }
            visiblePreview()
            assertArrayEquals(selectedBytes, read(adopted))

            tap("Options")
            tap("Save project as…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("Working relink")
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog())).assertIsEnabled().performClick()
            waitText("Collage project saved")
            assertEquals(working, CollageStore.loadNamed(storage, "Working relink")?.content)
            assertEquals(1, resolver.delete(adopted, null, null))
            owned.remove(adopted)
            rule.runOnIdle {
                observed = CollageDocument()
                epoch.intValue++
            }
            openNamed("Working relink")
            waitText("Photo 1 is inaccessible.")
            rule.onNodeWithContentDescription("Photo collage preview").assertDoesNotExist()
            rule.runOnIdle {
                assertEquals(working, observed)
                picked = different
            }
            relink()
            waitText("This file differs from the tile's source.")
            rule.onNodeWithText("Confirm tile source", substring = false).assertDoesNotExist()
            rule.runOnIdle {
                assertEquals(working, observed)
                picked = exactCopy
            }
            relink()
            waitText("The file matches the tile's source bytes exactly.")
            rule.runOnIdle { assertEquals(working, observed) }
            confirmSource()
            val restored = working.copy(photos = listOf(working.photos.first().copy(uri = exactCopy.toString()), valid))
            rule.waitUntil(15_000) { observed == restored }
            visiblePreview()

            assertEquals(originalRecord, CollageStore.loadNamed(storage, "Missing B"))
            assertEquals(working, CollageStore.loadNamed(storage, "Working relink")?.content)
            originalFiles.forEach { (file, bytes) -> assertArrayEquals(bytes, file.readBytes()) }
            assertArrayEquals(wrongBytes, read(changedDuringConfirmation))
            assertArrayEquals(wrongBytes, read(different))
            assertArrayEquals(selectedBytes, read(exactCopy))
            assertArrayEquals(siblingBytes, read(sibling))
        } finally {
            bitmap.recycle()
            owned.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    @Test fun staleCollageSaveAndReplaceKeepWorkingEditsForNewName() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = Files.createTempDirectory(target.cacheDir.toPath(), "collage-stale-save-").toFile()
        val storage = object : ContextWrapper(target) { override fun getFilesDir(): File = folder }
        val resolver = target.contentResolver
        val mounted = mutableStateOf(true)
        var hasContent = false
        var ownedSource: Uri? = null
        val updateName = "Update conflict"
        val replaceName = "Replace conflict"
        val newName = "Independent collage"
        try {
            val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-collage-stale-${System.nanoTime()}.png")
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                })).also { ownedSource = it }
            val bitmap = Bitmap.createBitmap(12, 12, Bitmap.Config.ARGB_8888)
            val originalBytes = try {
                bitmap.eraseColor(Color.RED)
                ByteArrayOutputStream().also { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                    .toByteArray()
            } finally {
                bitmap.recycle()
            }
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(originalBytes) }
            assertEquals(1, resolver.update(uri,
                ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null))

            fun save(intent: ProjectSaveIntent, content: CollageDocument): NamedProjectRef {
                val result = CollageStore.saveNamed(storage, intent, content)
                assertTrue("Fixture save: $result", result is ProjectSaveResult.Saved)
                return (result as ProjectSaveResult.Saved).project
            }
            fun assertOriginalBytes() {
                requireNotNull(resolver.openInputStream(uri)).use { assertArrayEquals(originalBytes, it.readBytes()) }
            }

            val first = CollagePhoto(uri.toString(), EditDocument(grade = Grade(exposure = -.2f)))
            val second = CollagePhoto(uri.toString(), EditDocument(grade = Grade(exposure = .2f)))
            val published = CollageDocument(listOf(first, second), CollageLayout(template = CollageTemplate.STACKED))
            val working = published.copy(photos = listOf(second, first))
            val updateTarget = save(ProjectSaveIntent.Create(updateName), published)
            val replaceTarget = save(ProjectSaveIntent.Create(replaceName), published)

            var observed = CollageDocument()
            rule.setContent {
                if (mounted.value) {
                    val host = LocalContext.current
                    val hostStorage = remember(host) {
                        object : ContextWrapper(host) { override fun getFilesDir(): File = folder }
                    }
                    var current by remember { mutableStateOf(CollageDocument()) }
                    CompositionLocalProvider(LocalContext provides hostStorage) {
                        CollageWorkspaceScreen(current, { current = it; observed = it }, {})
                    }
                }
            }
            hasContent = true

            val inDialog = hasAnyAncestor(isDialog())
            fun dialogText(label: String) = hasText(label, substring = false) and inDialog
            fun waitDialog(label: String) {
                rule.waitUntil(15_000) { rule.onAllNodes(dialogText(label)).fetchSemanticsNodes().isNotEmpty() }
            }
            fun action(label: String) {
                val node = rule.onNodeWithText(label, substring = false)
                if (!node.isDisplayed()) node.performScrollTo()
                node.assertIsDisplayed().assertIsEnabled().performClick()
            }
            fun option(label: String) {
                rule.onNodeWithTag("workspace-options").assertIsEnabled().performClick()
                action(label)
            }
            fun dialogAction(label: String) {
                rule.onNode(dialogText(label) and hasClickAction()).assertIsDisplayed().assertIsEnabled().performClick()
            }
            fun assertStaleSave() {
                waitDialog("Collage not saved")
                rule.onNode(dialogText("Retry")).assertDoesNotExist()
                rule.onNode(dialogText("Save as") and hasClickAction()).assertIsEnabled()
                rule.runOnIdle { assertEquals(working, observed) }
                assertOriginalBytes()
            }

            option("Open project…")
            waitDialog(updateName)
            dialogAction(updateName)
            dialogAction("Open")
            rule.waitUntil(15_000) { rule.onNodeWithContentDescription("Photo collage preview").isDisplayed() }
            rule.runOnIdle { assertEquals(published, observed) }
            action("Photos")
            rule.onNodeWithTag("collage-tile-actions").performScrollToNode(hasText("Move right"))
            action("Move right")
            rule.runOnIdle { assertEquals(working, observed) }

            option("Save project")
            waitDialog("Save collage changes?")
            val updated = published.copy(layout = published.layout.copy(gap = .03f))
            val newerUpdate = save(ProjectSaveIntent.Update(updateTarget), updated)
            assertEquals(updateTarget.id, newerUpdate.id)
            assertNotEquals(updateTarget.version, newerUpdate.version)
            dialogAction("Save")
            assertStaleSave()
            dialogAction("Cancel")
            rule.onNode(dialogText("Collage not saved")).assertDoesNotExist()
            rule.runOnIdle { assertEquals(working, observed) }
            assertEquals(NamedProject(newerUpdate, updated), CollageStore.loadNamed(storage, updateName))

            option("Save project as…")
            waitDialog("Save collage as")
            val name = rule.onNode(hasSetTextAction() and inDialog)
            name.performTextReplacement(replaceName)
            dialogAction("Save")
            waitDialog("Replace saved collage?")
            assertTrue(CollageStore.deleteNamed(storage, replaceTarget))
            val replacement = published.copy(layout = published.layout.copy(gap = .05f))
            val newerReplace = save(ProjectSaveIntent.Create(replaceName), replacement)
            assertNotEquals(replaceTarget.id, newerReplace.id)
            val priorPayloads = requireNotNull(File(folder, "gz_collages").listFiles())
                .filter { it.extension == "gzc" }.associateWith { it.readBytes() }
            assertEquals(2, priorPayloads.size)
            dialogAction("Replace")
            assertStaleSave()
            assertEquals(NamedProject(newerReplace, replacement), CollageStore.loadNamed(storage, replaceName))

            dialogAction("Save as")
            waitDialog("Save collage as")
            rule.onNode(dialogText("Save")).assertIsNotEnabled()
            name.performTextReplacement(replaceName)
            dialogAction("Save")
            rule.onNode(dialogText("Enter a new name for this collage.")).assertIsDisplayed()
            rule.onNode(dialogText("Replace saved collage?")).assertDoesNotExist()
            name.performTextReplacement(updateName)
            dialogAction("Save")
            waitDialog("That name is already in use. Choose a new name.")
            rule.onNode(dialogText("Replace saved collage?")).assertDoesNotExist()
            name.performTextReplacement(newName)
            dialogAction("Save")
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Collage project saved", substring = false).fetchSemanticsNodes().isNotEmpty()
            }

            val copied = requireNotNull(CollageStore.loadNamed(storage, newName))
            assertEquals(newName, copied.project.name)
            assertNotEquals(newerUpdate.id, copied.project.id)
            assertNotEquals(newerReplace.id, copied.project.id)
            assertEquals(working, copied.content)
            assertEquals(NamedProject(newerUpdate, updated), CollageStore.loadNamed(storage, updateName))
            assertEquals(NamedProject(newerReplace, replacement), CollageStore.loadNamed(storage, replaceName))
            priorPayloads.forEach { (file, bytes) -> assertArrayEquals(bytes, file.readBytes()) }
            rule.runOnIdle { assertEquals(working, observed) }
            assertOriginalBytes()
        } finally {
            if (hasContent) {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
            }
            ownedSource?.let { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    @Test fun fullCollageLibraryReturnsToTheCurrentEditsWithoutRetry() {
        val activity = rule.activity
        val bitmap = Bitmap.createBitmap(12, 12, Bitmap.Config.ARGB_8888)
        val originalBytes = try {
            bitmap.eraseColor(Color.RED)
            ByteArrayOutputStream().also { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                .toByteArray()
        } finally {
            bitmap.recycle()
        }
        RegularDngWorkspace(activity).use { fixture ->
            val storage = fixture.storage
            val uri = fixture.png("collage-save-full", originalBytes)
            assertEquals(1, activity.contentResolver.update(uri,
                ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null))
            val identity = ProMaskSourceRef(NamedProjectIdentity.version(originalBytes), originalBytes.size.toLong(),
                ProPixelSize(12, 12))
            val first = CollagePhoto(uri.toString(), EditDocument(grade = Grade(exposure = -.25f)),
                sourceIdentity = identity)
            val second = CollagePhoto(uri.toString(), EditDocument(grade = Grade(exposure = .25f)),
                sourceIdentity = identity)
            val original = CollageDocument(listOf(first, second), CollageLayout(template = CollageTemplate.STACKED))
            val working = original.copy(photos = listOf(second, first))
            val savedNames = (1..12).map { "Saved collage $it" }
            val savedBefore = savedNames.associateWith { name ->
                val result = CollageStore.saveNamed(storage, ProjectSaveIntent.Create(name), original)
                assertTrue("Fixture save: $result", result is ProjectSaveResult.Saved)
                requireNotNull(CollageStore.loadNamed(storage, name))
            }

            val mounted = mutableStateOf(true)
            var observed = original
            val inDialog = hasAnyAncestor(isDialog())
            fun dialogText(label: String) = hasText(label, substring = false) and inDialog
            fun action(label: String) {
                val node = rule.onNode(hasText(label, substring = false) and hasClickAction())
                if (!node.isDisplayed()) node.performScrollTo()
                node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            }
            fun assertProtected() {
                rule.runOnIdle { assertEquals(working, observed) }
                assertEquals(savedNames.toSet(), CollageStore.names(storage).toSet())
                savedBefore.forEach { (name, saved) -> assertEquals(saved, CollageStore.loadNamed(storage, name)) }
                assertArrayEquals(originalBytes, fixture.read(uri))
            }

            try {
                rule.setContent {
                    if (mounted.value) {
                        val host = LocalContext.current
                        val hostStorage = remember(host) {
                            object : ContextWrapper(host) { override fun getFilesDir(): File = storage.filesDir }
                        }
                        var current by remember { mutableStateOf(original) }
                        CompositionLocalProvider(LocalContext provides hostStorage) {
                            CollageWorkspaceScreen(current, { current = it; observed = it }, {})
                        }
                    }
                }
                val preview = rule.onNodeWithContentDescription("Photo collage preview")
                rule.waitUntil(15_000) { preview.isDisplayed() }
                action("Photos")
                rule.onNodeWithTag("collage-tile-actions").performScrollToNode(hasText("Move right"))
                action("Move right")
                rule.runOnIdle { assertEquals(working, observed) }

                val options = rule.onNodeWithTag("workspace-options")
                options.assertIsEnabled().performTouchInput { click(center) }
                action("Save project")
                rule.waitUntil(15_000) { rule.onNode(dialogText("Save editable collage")).isDisplayed() }
                val newName = "Collage over the limit"
                rule.onNode(hasSetTextAction() and inDialog).assertIsDisplayed().performTextReplacement(newName)
                rule.onNode(dialogText("Save") and hasClickAction()).assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                rule.waitUntil(15_000) { rule.onNode(dialogText("Collage not saved")).isDisplayed() }
                rule.onNode(dialogText("All 12 saved collage slots are full. Free a slot in Saved collages " +
                    "before saving a new project. Your current edits are still open.")).assertIsDisplayed()
                rule.onNode(dialogText("Retry")).assertDoesNotExist()
                assertNull(CollageStore.loadNamed(storage, newName))

                rule.onNode(dialogText("Back to collage") and hasClickAction()).assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                rule.onNode(dialogText("Collage not saved")).assertDoesNotExist()
                preview.assertIsDisplayed()
                rule.onNodeWithContentDescription("Undo").assertIsDisplayed().assertIsEnabled()
                assertProtected()
            } finally {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
            }
        }
    }

    @Test fun failedAtomicCollageWritePreservesPublishedProject() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = Files.createTempDirectory(target.cacheDir.toPath(), "collage-atomic-").toFile()
        val storage = object : ContextWrapper(target) { override fun getFilesDir(): File = folder }
        val previous = CollageDocument(listOf(CollagePhoto("content://gz.test/first"),
            CollagePhoto("content://gz.test/second")))
        try {
            assertTrue(CollageStore.save(storage, "Retain previous", previous))
            val published = File(folder, "gz_collages").listFiles()!!.single { it.extension == "gzc" }
            val before = published.readBytes()
            val previousIdentity = requireNotNull(CollageStore.loadNamed(storage, "Retain previous")).project
            val obstacle = File(published.path + ".new")
            assertTrue(obstacle.mkdir())
            File(obstacle, "blocker").writeText("test")
            val replacement = previous.copy(layout = previous.layout.copy(gap = .05f))
            assertFalse(CollageStore.save(storage, "Retain previous", replacement))
            assertArrayEquals(before, published.readBytes())
            assertEquals(previous, CollageStore.load(storage, "Retain previous"))
            val reopened = requireNotNull(CollageStore.loadNamed(storage, "Retain previous"))
            assertEquals(previousIdentity, reopened.project)
            assertEquals(previous, reopened.content)
            assertFalse("An unchanged healthy payload must not remain hidden behind a failed transaction",
                NamedProjectIdentity.hasPendingPublication(published))
            assertTrue("A failed save must not delete an unrelated staging obstacle", obstacle.isDirectory)
            assertEquals("test", File(obstacle, "blocker").readText())
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun emptyStagingDirectoryRejectsSaveWithoutHidingOrMutatingHealthyProject() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = Files.createTempDirectory(target.cacheDir.toPath(), "collage-empty-staging-").toFile()
        val storage = object : ContextWrapper(target) { override fun getFilesDir(): File = folder }
        val previous = CollageDocument(listOf(
            CollagePhoto("content://gz.test/empty-stage-first"),
            CollagePhoto("content://gz.test/empty-stage-second")
        ))
        try {
            assertTrue(CollageStore.save(storage, "Empty staging", previous))
            val published = File(folder, "gz_collages").listFiles()!!.single { it.extension == "gzc" }
            val before = published.readBytes()
            val original = requireNotNull(CollageStore.loadNamed(storage, "Empty staging"))
            val obstacle = File(published.path + ".new")
            assertTrue(obstacle.mkdir())
            assertTrue(requireNotNull(obstacle.listFiles()).isEmpty())
            val replacement = previous.copy(layout = previous.layout.copy(gap = .05f))

            // Both save APIs must refuse an empty non-file staging occupant.
            assertFalse(CollageStore.save(storage, "Empty staging", replacement))
            assertEquals(ProjectSaveResult.Rejected(ProjectSaveFailure.STORAGE_FAILURE),
                CollageStore.saveNamed(storage, ProjectSaveIntent.Update(original.project), replacement))
            assertArrayEquals(before, published.readBytes())
            assertTrue("Save deleted the empty staging directory", obstacle.isDirectory)
            assertFalse(NamedProjectIdentity.hasPendingPublication(published))

            // Legacy and identity-aware reads must still expose the healthy
            // project without treating the directory as disposable AtomicFile debris.
            assertEquals(previous, CollageStore.load(storage, "Empty staging"))
            assertTrue("Legacy read deleted the staging directory", obstacle.isDirectory)
            assertEquals(original, CollageStore.loadNamed(storage, "Empty staging"))
            assertTrue("Named read deleted the staging directory", obstacle.isDirectory)
            assertTrue(requireNotNull(obstacle.listFiles()).isEmpty())
            assertArrayEquals(before, published.readBytes())
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun emptyWorkspaceReopensSavedTilesInTheExistingExportSlot() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = Files.createTempDirectory(target.cacheDir.toPath(), "collage-reopen-").toFile()
        val storage = object : ContextWrapper(target) { override fun getFilesDir(): File = folder }
        val resolver = target.contentResolver
        val sources = mutableListOf<Uri>()
        val mounted = mutableStateOf(true)
        var hasContent = false
        fun photo(index: Int, color: Int): CollagePhoto {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-reopen-$index.png")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
            sources.add(uri)
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(color)
                requireNotNull(resolver.openOutputStream(uri, "wt")).use {
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { bitmap.recycle() }
            return CollagePhoto(uri.toString())
        }
        try {
            val first = photo(1, Color.RED).copy(edits = EditDocument(grade = Grade(exposure = -.3f)))
            val saved = CollageDocument(listOf(first, photo(2, Color.BLUE)),
                CollageLayout(template = CollageTemplate.STACKED))
            assertTrue(CollageStore.save(storage, "Two tile portrait", saved))
            var restored: CollageDocument? = null
            rule.setContent {
                if (mounted.value) {
                    val host = LocalContext.current
                    val context = remember(host) {
                        object : ContextWrapper(host) { override fun getFilesDir(): File = folder }
                    }
                    var current by remember { mutableStateOf(CollageDocument()) }
                    CompositionLocalProvider(LocalContext provides context) {
                        CollageWorkspaceScreen(current, { current = it; restored = it }, {})
                    }
                }
            }
            hasContent = true
            val options = rule.onNodeWithTag("workspace-options")
            options.assertIsDisplayed()
            val originalSlot = options.fetchSemanticsNode().boundsInRoot
            options.performClick()
            rule.onNodeWithText("Add photos…").assertIsDisplayed()
            rule.onNodeWithText("Open project…").performClick()
            rule.waitUntil(10_000) { rule.onAllNodesWithText("Two tile portrait").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText("Two tile portrait").performClick()
            rule.onNodeWithText("Open").performClick()
            rule.waitUntil(15_000) {
                rule.onAllNodesWithContentDescription("Photo collage preview").fetchSemanticsNodes().isNotEmpty()
            }
            rule.runOnIdle { assertEquals(saved, restored) }
            assertEquals(originalSlot, options.fetchSemanticsNode().boundsInRoot)
            options.performClick()
            val export = rule.onNode(hasText("Export image…") and hasClickAction())
            export.assertIsDisplayed()
            export.performClick()
            rule.onNodeWithText("Export image").assertIsDisplayed()
        } finally {
            if (hasContent) {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
            }
            sources.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }
}
