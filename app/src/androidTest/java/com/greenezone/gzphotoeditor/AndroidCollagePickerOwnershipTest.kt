package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollageLayout
import com.greenezone.gzphotoeditor.editor.CollageQuality
import com.greenezone.gzphotoeditor.editor.CollageTemplate
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.CropFrame
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.PhotoProjectFiles
import com.greenezone.gzphotoeditor.editor.ProjectSaveIntent
import com.greenezone.gzphotoeditor.editor.ProjectSaveResult
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.ShapeOverlay
import com.greenezone.gzphotoeditor.ui.CollageRootRecoveryStore
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceSession
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Actual picker routes plus the named publication boundary used by nested photo saves. */
@RunWith(AndroidJUnit4::class)
class AndroidCollagePickerOwnershipTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val target get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver get() = target.contentResolver
    private val media = mutableListOf<Uri>()
    @Volatile private var current = CollageDocument()

    @Test fun oldAddPhotosResultCannotConsumeTheNextPickerOrAddTwice() = isolated { storage ->
        val original = photo("gz-collage-picker-original.png", Color.RED)
        val obsolete = photo("gz-collage-picker-obsolete.png", Color.GREEN)
        val chosen = photo("gz-collage-picker-chosen.png", Color.BLUE)
        val originals = media.associateWith(::bytes)
        val initial = CollageDocument(photos = listOf(CollagePhoto(original.toString())))
        val picker = DelayedPicker()
        mount(storage.filesDir, initial, picker)

        option("Add photos…")
        awaitLaunches(picker, 1)
        deliver(picker, picker.codes[0], null)
        assertEquals(initial, current)
        option("Add photos…")
        awaitLaunches(picker, 2)
        assertNotEquals("Each logical picker owns a distinct registration", picker.codes[0], picker.codes[1])
        deliver(picker, picker.codes[0], obsolete)
        deliver(picker, picker.codes[0], null)
        assertEquals("Old success and cancellation must leave B pending", initial, current)

        deliver(picker, picker.codes[1], chosen)
        rule.waitUntil(15_000) { current.photos.size == 2 }
        assertEquals(listOf(original.toString(), chosen.toString()), current.photos.map { it.uri })
        assertEquals(identity(originals.getValue(chosen)), current.photos[1].sourceIdentity)
        val completed = current
        deliver(picker, picker.codes[1], obsolete)
        assertEquals("Duplicate completion must not import another photo", completed, current)
        rule.onNodeWithContentDescription("Undo").performClick()
        rule.runOnIdle { assertEquals(initial, current) }
        originals.forEach { (uri, expected) -> assertArrayEquals(expected, bytes(uri)) }
    }

    @Test fun addPhotosOverflowReportsCountsAndKeepsPickerOrder() = isolated { storage ->
        val original = photo("gz-limit-retained.png", Color.RED)
        val skipped = photo("gz-limit-skipped.png", Color.YELLOW)
        val second = photo("gz-limit-second.png", Color.BLUE)
        val first = photo("gz-limit-first.png", Color.GREEN)
        val originals = media.associateWith(::bytes)
        val originalIdentity = identity(originals.getValue(original))
        val retained = CollagePhoto(original.toString(), EditDocument(mirrored = true), sourceIdentity = originalIdentity)
        val initial = CollageDocument(photos = listOf(retained) +
            List(17) { CollagePhoto(original.toString(), sourceIdentity = originalIdentity) })
        val picker = DelayedPicker()
        mount(storage.filesDir, initial, picker)

        option("Add photos…")
        awaitLaunches(picker, 1)
        val result = Intent().apply {
            clipData = ClipData.newRawUri("Selected photos", first).apply {
                addItem(ClipData.Item(second))
                addItem(ClipData.Item(skipped))
            }
        }
        rule.runOnIdle {
            picker.activityResultRegistry.dispatchResult(picker.codes.single(), Activity.RESULT_OK, result)
        }
        rule.waitUntil(15_000) { current.photos.size == 20 }
        rule.onNodeWithText("Added 2 photos. Skipped 1 photo because the collage reached its 20-photo limit.",
            substring = false).assertIsDisplayed()

        val imported = current
        assertEquals(initial.photos, imported.photos.take(initial.photos.size))
        assertEquals(initial.layout, imported.layout)
        val added = imported.photos.drop(initial.photos.size)
        assertEquals(listOf(first.toString(), second.toString()), added.map { it.uri })
        assertEquals(listOf(identity(originals.getValue(first)), identity(originals.getValue(second))),
            added.map { it.sourceIdentity })

        rule.onNodeWithContentDescription("Undo").assertIsDisplayed().assertIsEnabled().performClick()
        rule.runOnIdle { assertEquals(initial, current) }
        originals.forEach { (uri, expected) -> assertArrayEquals(expected, bytes(uri)) }
    }

    @Test fun oldReplacementResultCannotConsumeTheNextTileChoiceOrResetItsEdits() = isolated { storage ->
        val original = photo("gz-collage-tile-original.png", Color.RED)
        val second = photo("gz-collage-tile-second.png", Color.YELLOW)
        val obsolete = photo("gz-collage-tile-obsolete.png", Color.GREEN)
        val chosen = photo("gz-collage-tile-chosen.png", Color.BLUE)
        val originals = media.associateWith(::bytes)
        val initial = CollageDocument(photos = listOf(
            CollagePhoto(original.toString(), EditDocument(mirrored = true)),
            CollagePhoto(second.toString(), EditDocument(quarterTurns = 1))))
        val picker = DelayedPicker()
        mount(storage.filesDir, initial, picker)
        rule.onNodeWithText("Photos", substring = false).performScrollTo().performClick()
        fun replaceAction(label: String): SemanticsNodeInteraction =
            rule.onNode(hasText(label, substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled()
        fun retainedAction(label: String): () -> Boolean =
            requireNotNull(replaceAction(label).fetchSemanticsNode().config[SemanticsActions.OnClick].action)

        openReplaceConfirmation()
        val obsoleteChoose = retainedAction("Choose photo")
        val obsoleteCancel = retainedAction("Cancel")
        replaceAction("Choose photo").performTouchInput { click() }
        awaitLaunches(picker, 1)
        deliver(picker, picker.codes[0], null)
        assertEquals(initial, current)

        rule.onNodeWithText("Photo 2", substring = false).performClick().assertIsSelected()
        openReplaceConfirmation()
        rule.runOnIdle { assertTrue(obsoleteChoose()) }
        rule.waitForIdle()
        assertEquals("A retired confirmation cannot relaunch the first tile's picker", 1, picker.codes.size)
        replaceAction("Choose photo")
        rule.runOnIdle { assertTrue(obsoleteCancel()) }
        assertEquals(initial, current)

        replaceAction("Choose photo").performTouchInput { click() }
        awaitLaunches(picker, 2)
        assertNotEquals(picker.codes[0], picker.codes[1])
        deliver(picker, picker.codes[0], obsolete)
        deliver(picker, picker.codes[0], null)
        assertEquals("A late result cannot reset B's tile edits", initial, current)
        deliver(picker, picker.codes[1], chosen)
        rule.waitUntil(15_000) { current.photos[1].uri == chosen.toString() }
        assertEquals(initial.photos[1].id, current.photos[1].id)
        assertEquals(EditDocument(), current.photos[1].edits)
        assertEquals("Other tiles remain independent", initial.photos[0], current.photos[0])
        val completed = current
        deliver(picker, picker.codes[1], obsolete)
        assertEquals(completed, current)
        rule.onNodeWithContentDescription("Undo").performClick()
        rule.runOnIdle { assertEquals("Undo restores the complete old tile", initial, current) }
        originals.forEach { (uri, expected) -> assertArrayEquals(expected, bytes(uri)) }
    }

    @Test fun verifiedRelinkKeepsEditsOnlyForTheExactOriginalBytes() = isolated { storage ->
        val original = photo("gz-relink-original.png", Color.RED)
        val exact = photo("gz-relink-copy.png", Color.RED)
        val different = photo("gz-relink-different.png", Color.BLUE)
        val sibling = photo("gz-relink-sibling.png", Color.YELLOW)
        val sourceBytes = media.associateWith(::bytes)
        assertArrayEquals(sourceBytes.getValue(original), sourceBytes.getValue(exact))
        assertFalse(sourceBytes.getValue(original).contentEquals(sourceBytes.getValue(different)))

        val unavailable = Uri.withAppendedPath(original, "unavailable")
        val tile = CollagePhoto(unavailable.toString(), EditDocument(mirrored = true),
            sourceIdentity = identity(sourceBytes.getValue(original)))
        val other = CollagePhoto(sibling.toString(), EditDocument(quarterTurns = 1))
        val initial = CollageDocument(photos = listOf(tile, other))
        val wire = CollageStore.encode(initial)
        assertTrue(wire.startsWith("{\"version\":2,"))
        assertEquals(initial, CollageStore.decode(wire))
        assertNull(CollageStore.decode(wire.replaceFirst("\"version\":2", "\"version\":1")))
        val picker = DelayedPicker()
        mount(storage.filesDir, initial, picker)
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText("Photo 1 is inaccessible", substring = true).fetchSemanticsNodes().isNotEmpty()
        }

        fun relink() {
            rule.onNodeWithTag("collage-tile-actions").performScrollToNode(hasText("Relink source"))
            rule.onNodeWithText("Relink source", substring = false).performClick()
        }
        relink()
        awaitLaunches(picker, 1)
        deliver(picker, picker.codes[0], different)
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText("This file differs from the tile's source.", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("Confirm tile source", substring = false).assertDoesNotExist()
        assertEquals(initial, current)

        relink()
        awaitLaunches(picker, 2)
        deliver(picker, picker.codes[1], exact)
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText("The file matches the tile's source bytes exactly.", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(initial, current)
        rule.onNodeWithText("Use this source", substring = false).performClick()
        val linked = initial.copy(photos = listOf(tile.copy(uri = exact.toString()), other))
        rule.waitUntil(15_000) { current == linked }
        rule.onNodeWithContentDescription("Undo").performClick()
        rule.waitUntil(15_000) { current == initial }

        replaceSelected()
        awaitLaunches(picker, 3)
        deliver(picker, picker.codes[2], different)
        rule.waitUntil(15_000) { current.photos[0].uri == different.toString() }
        assertEquals(tile.copy(uri = different.toString(), edits = EditDocument(),
            sourceIdentity = identity(sourceBytes.getValue(different))), current.photos.first())
        assertEquals(other, current.photos.last())
        for ((uri, saved) in sourceBytes) assertArrayEquals(saved, bytes(uri))
    }

    @Test fun readableSelectedTileRelinksToAnExactCopyAndReopensWithoutTouchingItsSibling() = isolated { storage ->
        val original = photo("gz-readable-tile.png", Color.RED)
        val copy = photo("gz-readable-tile-copy.png", Color.RED)
        val sibling = photo("gz-readable-tile-sibling.png", Color.BLUE)
        val originals = media.associateWith(::bytes)
        val originalBytes = originals.getValue(original)
        assertNotEquals(original, copy)
        assertArrayEquals(originalBytes, originals.getValue(copy))
        val edits = EditDocument(quarterTurns = 1, mirrored = true, cropFrame = CropFrame(.125f, .25f, .875f, .75f),
            creative = CreativeDocument(shapes = listOf(ShapeOverlay(width = .25f, height = .25f,
                color = Color.GREEN, filled = true))))
        val tile = CollagePhoto(original.toString(), edits, sourceIdentity = identity(originalBytes))
        val other = CollagePhoto(sibling.toString(), sourceIdentity = identity(originals.getValue(sibling)))
        val initial = CollageDocument(photos = listOf(tile, other),
            layout = CollageLayout(template = CollageTemplate.SIDE_BY_SIDE, gap = 0f, margin = 0f,
                cornerRadius = 0f, quality = CollageQuality.STANDARD))
        val relocated = initial.copy(photos = listOf(tile.copy(uri = copy.toString()), other))
        val picker = DelayedPicker()
        val publisher = AndroidCollageRootRecoveryTest.HeldRootPublish()
        mount(storage.filesDir, initial, picker, publisher)
        rule.waitUntil(15_000) {
            rule.onNodeWithContentDescription("Photo collage preview").isDisplayed()
        }
        rule.onNodeWithText("Photos", substring = false).performScrollTo().performClick()
        fun relinkControl(): SemanticsNodeInteraction {
            rule.onNodeWithTag("collage-tile-actions").performScrollToNode(hasText("Relink source", substring = false))
            return rule.onNodeWithText("Relink source", substring = false).assertIsEnabled()
        }
        fun retainedRelink(): () -> Boolean = requireNotNull(
            relinkControl().fetchSemanticsNode().config[SemanticsActions.OnClick].action)

        fun selectPhoto(number: Int) {
            rule.onNodeWithText("Photo $number", substring = false).assertIsDisplayed().performClick()
        }

        val oldSelection = retainedRelink()
        fun assertOldActionCannotLaunch() {
            rule.runOnIdle { oldSelection() }
            rule.waitForIdle()
            assertTrue("A retained Relink action cannot launch after leaving its selection", picker.codes.isEmpty())
            assertEquals(initial, current)
        }

        selectPhoto(2)
        assertOldActionCannotLaunch()
        selectPhoto(1)
        assertOldActionCannotLaunch()

        relinkControl().performClick()
        awaitLaunches(picker, 1)
        val oldPicker = picker.codes.single()
        selectPhoto(2)
        selectPhoto(1)
        deliver(picker, oldPicker, copy)
        rule.onNodeWithText("Confirm tile source", substring = false).assertDoesNotExist()
        assertEquals(initial, current)

        relinkControl().performClick()
        awaitLaunches(picker, 2)
        val currentPicker = picker.codes.last()
        assertNotEquals(oldPicker, currentPicker)
        deliver(picker, oldPicker, copy)
        deliver(picker, currentPicker, copy)
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText("The file matches the tile's source bytes exactly.", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(initial, current)
        rule.onNodeWithText("Use this source", substring = false).performClick()
        rule.waitUntil(15_000) { current == relocated }
        assertEquals(tile.id, current.photos.first().id)
        assertEquals(edits, current.photos.first().edits)
        assertEquals(other, current.photos.last())
        rule.onNodeWithContentDescription("Undo").performClick()
        rule.waitUntil(15_000) { current == initial }
        rule.onNodeWithContentDescription("Redo").performClick()
        rule.waitUntil(15_000) { current == relocated }

        val oldSource = retainedRelink()
        rule.onNodeWithTag("collage-tile-actions").performScrollToNode(hasText("Replace", substring = false))
        replaceSelected()
        awaitLaunches(picker, 3)
        deliver(picker, picker.codes.last(), sibling)
        val replaced = relocated.copy(photos = listOf(tile.copy(uri = sibling.toString(),
            edits = EditDocument(), sourceIdentity = other.sourceIdentity), other))
        rule.waitUntil(15_000) { current == replaced }
        rule.runOnIdle { oldSource() }
        rule.waitForIdle()
        assertEquals(3, picker.codes.size)
        assertEquals(replaced, current)
        rule.onNodeWithContentDescription("Undo").performClick()
        rule.waitUntil(15_000) { current == relocated }

        val name = "Readable source migration"
        option("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog())).performClick()
        rule.waitUntil(15_000) {
            rule.onNodeWithText("Collage project saved", substring = false).isDisplayed() &&
                CollageStore.loadNamed(storage, name)?.content == relocated
        }
        val saved = requireNotNull(CollageStore.loadNamed(storage, name)).project
        rule.waitUntil(15_000) {
            val checkpoint = CollageRootRecoveryStore.read(storage).draft
            checkpoint != null && checkpoint.document == relocated && checkpoint.session.savedProject == saved
        }
        rule.runOnIdle { publisher.arm() }
        try {
            rule.onNodeWithContentDescription("Undo").performClick()
            rule.waitUntil(15_000) { current == initial && publisher.hasEntered() }
            option("Open project…")
            rule.waitUntil(15_000) { rule.onNodeWithText(name, substring = false).isDisplayed() }
            rule.onNodeWithText(name, substring = false).performClick()
            rule.onNodeWithText("Open", substring = false).performClick()
            rule.waitUntil(15_000) {
                rule.onNodeWithText("Keep your collage edits?", substring = false).isDisplayed()
            }
            val discard = requireNotNull(rule.onNodeWithText("Discard", substring = false)
                .assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            val returned = CountDownLatch(1)
            rule.activity.runOnUiThread {
                discard()
                returned.countDown()
            }
            assertTrue("Discard must leave the main thread free while recovery publishes",
                returned.await(10, TimeUnit.SECONDS))
            assertEquals(initial, current)
        } finally {
            publisher.release()
        }
        val opened = rule.onNodeWithText("Saved collage opened", substring = false)
        try {
            rule.waitUntil(15_000) { current == relocated && opened.isDisplayed() }
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError("Named Collage reopen: exactDocument=${current == relocated}, " +
                "savedNotice=${opened.isDisplayed()}, workPreserved=" +
                rule.onNodeWithText("Work preserved", substring = false).isDisplayed(), timeout)
        }
        assertNull("The previous recovery revision was retired", CollageRootRecoveryStore.read(storage).draft)

        val destination = photo("gz-readable-tile-export.png", Color.WHITE)
        option("Export image…")
        rule.onNodeWithText("JPEG · JPG  ▾", substring = false).performClick()
        rule.onNodeWithText("PNG · Lossless", substring = false).performClick()
        rule.onNodeWithText("Save PNG", substring = false).performClick()
        awaitLaunches(picker, 4)
        deliver(picker, picker.codes.last(), destination)
        rule.waitUntil(15_000) {
            rule.onNodeWithText("Collage saved • 1600 × 1600", substring = true).isDisplayed()
        }
        val png = requireNotNull(resolver.openInputStream(destination)?.use(BitmapFactory::decodeStream))
        try {
            assertEquals(1600, png.width)
            assertEquals(1600, png.height)
            assertEquals(Color.GREEN, png.getPixel(400, 800))
            assertEquals(Color.RED, png.getPixel(160, 320))
            assertEquals(Color.BLUE, png.getPixel(1200, 800))
        } finally { png.recycle() }
        originals.forEach { (uri, retained) -> assertArrayEquals(retained, bytes(uri)) }
    }

    private fun identity(bytes: ByteArray): ProMaskSourceRef {
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        return ProMaskSourceRef(sha, bytes.size.toLong(), ProPixelSize(32, 32))
    }

    @Test fun failedPhotoPublicationReadbackRestoresThePreviousNamedRecipeAndReference() = isolated { storage ->
        val source = photo("gz-photo-publication-source.png", Color.RED)
        val sourceBytes = bytes(source)
        val original = EditDocument()
        val saved = ProjectStore.saveNamed(storage, ProjectSaveIntent.Create("Publication"),
            source, original) as ProjectSaveResult.Saved
        val index = PhotoProjectFiles.indexFile(storage)
        val previousIndex = index.readBytes()
        val previousPayload = requireNotNull(regularProjectPayloadFile(storage, "Publication")).readBytes()
        var rejectedAfterReadback = false

        val rejected = ProjectStore.saveNamed(storage, ProjectSaveIntent.Update(saved.project),
            source, original.copy(mirrored = true), verifyIndex = { published, expected, limit ->
                NamedProjectIdentity.verify(published, expected, limit)
                rejectedAfterReadback = true
                throw IOException("Injected readback failure after successful publication")
            })
        assertTrue("The fault must run after the new index is published", rejectedAfterReadback)
        assertTrue("Post-publication readback failure must be reported", rejected is ProjectSaveResult.Rejected)
        val fresh = ContextWrapper(storage)
        assertArrayEquals(previousIndex, index.readBytes())
        assertArrayEquals(previousPayload, requireNotNull(regularProjectPayloadFile(fresh, "Publication")).readBytes())
        val reloaded = requireNotNull(ProjectStore.loadNamed(fresh, "Publication"))
        assertEquals(original, reloaded.content.document)
        assertEquals(saved.project, reloaded.project)
        val retry = ProjectStore.saveNamed(storage, ProjectSaveIntent.Update(saved.project),
            source, original.copy(mirrored = true)) as ProjectSaveResult.Saved
        assertEquals(saved.project.id, retry.project.id)
        assertNotEquals(saved.project.version, retry.project.version)
        assertArrayEquals(sourceBytes, bytes(source))
    }

    @Test fun failedPhotoRollbackIsRecoveredBeforeAFreshReaderCanExposeRejectedBytes() = isolated { storage ->
        val source = photo("gz-photo-recovery-source.png", Color.BLUE)
        val original = EditDocument(quarterTurns = 1)
        val saved = ProjectStore.saveNamed(storage, ProjectSaveIntent.Create("Recoverable"),
            source, original) as ProjectSaveResult.Saved
        val index = PhotoProjectFiles.indexFile(storage)
        val previousIndex = index.readBytes()
        val previousGeneration = requireNotNull(regularProjectPayloadFile(storage, "Recoverable"))
        val previousPayload = previousGeneration.readBytes()
        val previous = File(index.path + ".save-previous")
        val unavailable = File(index.path + ".test-preserved")

        val rejected = ProjectStore.saveNamed(storage, ProjectSaveIntent.Update(saved.project),
            source, original.copy(mirrored = true), verifyIndex = { published, expected, limit ->
                NamedProjectIdentity.verify(published, expected, limit)
                assertTrue(previous.renameTo(unavailable))
                throw IOException("Injected readback failure with the previous index unavailable")
            })
        assertTrue(rejected is ProjectSaveResult.Rejected)
        assertTrue(NamedProjectIdentity.hasPendingPublication(index))
        assertFalse("The injected failure leaves the rejected index published", previousIndex.contentEquals(index.readBytes()))
        val attempted = requireNotNull(regularProjectPayloadFile(storage, "Recoverable"))
        assertFalse("The rejected index points to the attempted recipe", previousPayload.contentEquals(attempted.readBytes()))
        assertArrayEquals(previousPayload, previousGeneration.readBytes())
        assertNull("A blocked rollback must not expose rejected content", ProjectStore.loadNamed(storage, "Recoverable"))
        assertTrue(ProjectStore.load(storage).isEmpty())

        assertTrue(unavailable.renameTo(previous))
        val fresh = ContextWrapper(storage)
        val recovered = requireNotNull(ProjectStore.loadNamed(fresh, "Recoverable"))
        assertEquals(original, recovered.content.document)
        assertEquals(saved.project, recovered.project)
        assertArrayEquals(previousIndex, index.readBytes())
        assertArrayEquals(previousPayload, requireNotNull(regularProjectPayloadFile(fresh, "Recoverable")).readBytes())
        assertEquals(listOf(recovered.content), ProjectStore.load(fresh))
    }

    private class DelayedPicker : ActivityResultRegistryOwner {
        val codes = CopyOnWriteArrayList<Int>()
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                when (contract) {
                    is ActivityResultContracts.PickMultipleVisualMedia, is ActivityResultContracts.PickVisualMedia -> Unit
                    is ActivityResultContracts.StartActivityForResult -> {
                        val intent = input as Intent
                        check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png")
                    }
                    else -> error("Unexpected picker contract: $contract")
                }
                codes += requestCode
            }
        }
        fun deliver(code: Int, uri: Uri?) {
            activityResultRegistry.dispatchResult(code,
                if (uri == null) Activity.RESULT_CANCELED else Activity.RESULT_OK,
                uri?.let { Intent().setData(it) })
        }
    }

    private fun mount(folder: File, initial: CollageDocument, picker: DelayedPicker,
        publisher: AndroidCollageRootRecoveryTest.HeldRootPublish? = null) {
        current = initial
        rule.setContent {
            val base = LocalContext.current
            val context = remember(base, folder) {
                object : ContextWrapper(base) {
                    override fun getFilesDir(): File {
                        publisher?.beforeFilesDir()
                        return folder
                    }
                }
            }
            CompositionLocalProvider(LocalContext provides context, LocalActivityResultRegistryOwner provides picker) {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    var document by remember { mutableStateOf(initial) }
                    var session by remember { mutableStateOf(CollageWorkspaceSession()) }
                    CollageWorkspaceScreenContent(document,
                        onDocument = { document = it; current = it }, onBack = {}, onSwitch = {},
                        session = session, onSession = { session = it })
                }
            }
        }
        rule.waitForIdle()
    }

    private fun option(label: String) {
        rule.onNodeWithText("Options").performClick()
        rule.onNodeWithText(label).performClick()
    }
    private fun openReplaceConfirmation() =
        rule.onNodeWithText("Replace", substring = false).performScrollTo().performClick()

    private fun replaceSelected() {
        openReplaceConfirmation()
        rule.onNodeWithText("Choose photo").performClick()
    }
    private fun awaitLaunches(picker: DelayedPicker, count: Int) {
        rule.waitUntil(15_000) { picker.codes.size == count }
    }
    private fun deliver(picker: DelayedPicker, code: Int, uri: Uri?) {
        rule.runOnIdle { picker.deliver(code, uri) }
        rule.waitForIdle()
    }

    private fun photo(name: String, color: Int): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
        media += uri
        val image = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        try {
            image.eraseColor(color)
            requireNotNull(resolver.openOutputStream(uri)).use {
                check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { image.recycle() }
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return uri
    }
    private fun bytes(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun isolated(test: (Context) -> Unit) = withRegularProjectFixture { fixture ->
        try {
            test(fixture.context())
        } finally {
            rule.runOnIdle { rule.activity.setContentView(android.widget.FrameLayout(rule.activity)) }
            media.forEach { resolver.delete(it, null, null) }
        }
    }
}
