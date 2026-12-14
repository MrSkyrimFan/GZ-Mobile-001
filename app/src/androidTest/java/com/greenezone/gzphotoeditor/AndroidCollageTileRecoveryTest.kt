package com.greenezone.gzphotoeditor

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CollageTemplate
import com.greenezone.gzphotoeditor.editor.CollageTileRecoveryStore
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.Looks
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.ui.CollageSection
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceSession
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidCollageTileRecoveryTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val store = CollageTileRecoveryStore

    @Test fun completedTileRecoversThroughOptionsWithoutReplacingDirtyWorkOnCancelOrChangedSource() {
        val activity = rule.activity
        val resolver = activity.contentResolver
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "collage-tile-recovery-").toFile()
        val storage = privateStorage(activity, folder)
        var source: Uri? = null
        val mounted = mutableStateOf(true)
        val publicationStarted = CompletableDeferred<Unit>()
        val releasePublication = CompletableDeferred<Unit>()
        val publicationAttempts = AtomicInteger()
        var contentSet = false
        try {
            val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "gz-collage-tile-recovery.png")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            )).also { source = it }
            fun put(color: Int) {
                val bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(color)
                    requireNotNull(resolver.openOutputStream(uri, "wt")).use {
                        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                } finally {
                    bitmap.recycle()
                }
            }
            fun sourceBytes(): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
            put(Color.rgb(65, 105, 155))
            resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null)
            val originalBytes = sourceBytes()
            val identity = ProMaskSourceRef(
                MessageDigest.getInstance("SHA-256").digest(originalBytes).joinToString("") { "%02x".format(it) },
                originalBytes.size.toLong(), ProPixelSize(48, 48)
            )
            val first = CollagePhoto(uri.toString(), EditDocument(grade = Grade(exposure = -.25f)),
                sourceIdentity = identity)
            val second = CollagePhoto(uri.toString(), sourceIdentity = identity)
            val project = CollageDocument(listOf(first, second))
            assertTrue(CollageStore.save(storage, "Named original", project))
            val named = requireNotNull(CollageStore.loadNamed(storage, "Named original"))
            val expected = project.copy(photos = listOf(first, second.copy(
                edits = EditDocument(grade = Looks.all.single { it.name == "Golden" }.grade)
            )))

            val epoch = mutableIntStateOf(0)
            val displayed = mutableStateOf(project)
            val displayedSession = mutableStateOf(CollageWorkspaceSession())
            val other = CollageDocument(listOf(first.copy(id = UUID.randomUUID().toString())))
            rule.setContent {
                if (mounted.value) key(epoch.intValue) {
                    val initial = if (epoch.intValue == 0) project else other
                    val document = remember { mutableStateOf(initial) }
                    val session = remember { mutableStateOf(CollageWorkspaceSession(entryDocument = initial)) }
                    CompositionLocalProvider(LocalContext provides storage) {
                        CollageWorkspaceScreenContent(document.value, {
                            document.value = it
                            displayed.value = it
                        }, {}, {}, session.value, {
                            session.value = it
                            displayedSession.value = it
                        }, beforeCompletedTileWrite = {
                            if (publicationAttempts.getAndIncrement() == 0) {
                                publicationStarted.complete(Unit)
                                releasePublication.await()
                                throw IOException("The first mounted tile publication was withheld.")
                            }
                        })
                    }
                }
            }
            contentSet = true
            choose("collage-sections", "Photos")
            rule.onNodeWithText("Photo 2").performClick()
            choose("collage-tile-actions", "Edit selected")
            waitForText("Golden")
            rule.onNodeWithText("Golden").performClick()
            val heldUndo = requireNotNull(rule.onNodeWithContentDescription("Undo").assertIsEnabled()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            val heldLook = requireNotNull(rule.onNodeWithText("Natural").assertIsEnabled()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            rule.onNodeWithText("Done").performClick()
            rule.waitUntil(15_000) { publicationStarted.isCompleted }
            waitForText("Applying tile edit…")
            rule.runOnIdle {
                heldUndo()
                heldLook()
                assertEquals(project, displayed.value)
            }
            releasePublication.complete(Unit)
            waitForText("Work preserved")
            dialogAction("Keep editing")
            assertNull(store.read(storage).draft)
            rule.onNodeWithText("Done").assertIsEnabled().performClick()
            rule.waitUntil(15_000) {
                displayed.value == expected &&
                    rule.onAllNodesWithText("Collage ▾").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(2, publicationAttempts.get())
            val checkpoint = store.read(privateStorage(activity, folder))
            val savedDraft = requireNotNull(checkpoint.draft)
            assertEquals(second.id, savedDraft.selectedTileId)
            assertEquals(expected, savedDraft.document)
            assertEquals(named, CollageStore.loadNamed(storage, "Named original"))
            assertArrayEquals(originalBytes, sourceBytes())
            rule.runOnIdle { epoch.intValue++ }

            waitForText("Stacked")
            rule.onNodeWithText("Stacked").performClick()
            val dirty = other.copy(layout = other.layout.copy(template = CollageTemplate.STACKED))
            rule.runOnIdle {
                assertEquals(dirty, displayed.value)
                assertNotEquals(savedDraft.ownerId, displayedSession.value.documentId)
            }
            command("Recover last tile edit…")
            waitForText("Keep your collage edits?")
            dialogAction("Cancel")
            rule.runOnIdle { assertEquals(dirty, displayed.value) }
            assertEquals(checkpoint, store.read(storage))

            command("Recover last tile edit…")
            waitForText("Keep your collage edits?")
            // A same-size provider substitution after the discard choice was offered
            // must be caught before the active dirty collage can be abandoned.
            put(Color.rgb(150, 55, 90))
            dialogAction("Discard")
            waitForText("Work preserved")
            dialogAction("Keep editing")
            rule.runOnIdle { assertEquals(dirty, displayed.value) }
            assertEquals(checkpoint, store.read(storage))

            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(originalBytes) }
            command("Recover last tile edit…")
            waitForText("Keep your collage edits?")
            dialogAction("Discard")
            waitForText("Last tile edit recovered")
            rule.runOnIdle {
                assertEquals(expected, displayed.value)
                assertEquals(1, displayedSession.value.selectedPhoto)
                assertNotEquals(savedDraft.ownerId, displayedSession.value.documentId)
                assertNull(displayedSession.value.savedProject)
            }
            assertEquals(named, CollageStore.loadNamed(storage, "Named original"))
            assertArrayEquals(originalBytes, sourceBytes())

            command("Delete")
            dialogAction("Delete")
            waitForText("Collage deleted.")
            assertNull(store.read(storage).draft)
            command("Recover last tile edit…")
            waitForText("No completed tile edit to recover.")
            assertEquals(named, CollageStore.loadNamed(storage, "Named original"))
            assertArrayEquals(originalBytes, sourceBytes())
        } finally {
            releasePublication.complete(Unit)
            try {
                if (contentSet) {
                    rule.runOnIdle { mounted.value = false }
                    rule.waitForIdle()
                }
            } finally {
                source?.let { resolver.delete(it, null, null) }
                folder.deleteRecursively()
            }
        }
    }

    @Test fun inaccessibleSecondPhotoReopensCollapsedToolsAndExposesTileRecoveryActions() {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "collage-missing-preview-").toFile()
        val providerRoot = File(activity.filesDir, "collage-package-sources-v1")
        check(providerRoot.isDirectory || providerRoot.mkdirs())
        val sources = Files.createTempDirectory(providerRoot.toPath(), "collage-missing-preview-").toFile()
        val storage = privateStorage(activity, folder)
        val mounted = mutableStateOf(false)
        val allowPreview = CompletableDeferred<Unit>()
        try {
            fun source(name: String, color: Int): Pair<File, CollagePhoto> {
                val file = File(sources, name)
                val image = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
                try {
                    image.eraseColor(color)
                    file.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                } finally { image.recycle() }
                val bytes = file.readBytes()
                val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.nativework", file)
                return file to CollagePhoto(uri.toString(), sourceIdentity = ProMaskSourceRef(
                    NamedProjectIdentity.version(bytes), bytes.size.toLong(), ProPixelSize(48, 48)))
            }

            val (kept, first) = source("kept.png", Color.BLUE)
            val (missing, second) = source("missing.png", Color.RED)
            val keptBytes = kept.readBytes()
            val original = CollageDocument(listOf(first, second))
            val displayed = mutableStateOf(original)
            assertTrue(missing.delete())
            rule.setContent {
                if (mounted.value) {
                    val session = remember { mutableStateOf(CollageWorkspaceSession(entryDocument = original,
                        selectedPhoto = 0, section = CollageSection.TEMPLATES, toolsExpanded = false)) }
                    CompositionLocalProvider(LocalContext provides storage) {
                        CollageWorkspaceScreenContent(displayed.value, { displayed.value = it }, {}, {},
                            session.value, { session.value = it }, beforePreviewRender = { allowPreview.await() })
                    }
                }
            }
            rule.runOnIdle { mounted.value = true }
            rule.onNodeWithTag("collage-tile-actions").assertDoesNotExist()
            allowPreview.complete(Unit)

            waitForText("Photo 2 is inaccessible. Relink its source or replace the tile.")
            rule.onNodeWithText("Photo 2").assertIsSelected()
            rule.onNodeWithTag("collage-controls-dock").performScrollToNode(hasTestTag("collage-tile-actions"))
            rule.onNodeWithTag("collage-tile-actions").performScrollToNode(hasText("Relink source"))
            rule.onNodeWithText("Relink source").assertIsDisplayed().assertIsEnabled()
            choose("collage-tile-actions", "Replace")
            waitForText("Replace selected photo?")
            rule.onNodeWithText("Choose photo").assertIsEnabled()
            dialogAction("Cancel")

            rule.runOnIdle { assertEquals(original, displayed.value) }
            assertArrayEquals(keptBytes, kept.readBytes())
            assertFalse(missing.exists())
        } finally {
            allowPreview.complete(Unit)
            if (mounted.value) {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
            }
            check(sources.deleteRecursively())
            check(folder.deleteRecursively())
        }
    }

    @Test fun failedPublicationAndStaleWriterKeepTheTwentyTileCheckpoint() {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "collage-tile-store-").toFile()
        val storage = privateStorage(activity, folder)
        try {
            val photos = List(20) { index ->
                CollagePhoto("content://gz.example/$index", sourceIdentity = ProMaskSourceRef(
                    "%064x".format(index + 1), 1024L + index, ProPixelSize(48, 48)
                ))
            }
            val draft = CollageTileRecoveryStore.Draft(UUID.randomUUID().toString(), photos.last().id,
                CollageDocument(photos))
            val empty = store.read(storage)
            val older = store.publish(storage, empty, draft) {}
            assertEquals(older, store.read(privateStorage(activity, folder)))
            val published = store.publish(storage, older, draft) {}
            assertEquals(older.draft, published.draft)
            assertNotEquals(older.version, published.version)
            assertThrows(IOException::class.java) { store.publish(storage, older, draft) {} }
            assertEquals(published, store.read(privateStorage(activity, folder)))
            val next = draft.copy(selectedTileId = photos.first().id)
            assertThrows(IOException::class.java) { store.publish(storage, empty, next) {} }
            val authority = requireNotNull(folder.listFiles()).single()
            val protected = authority.readBytes()
            val obstacle = File(authority.path + ".new")
            assertTrue(obstacle.mkdir())
            assertThrows(IOException::class.java) { store.publish(storage, published, next) {} }
            assertTrue(obstacle.isDirectory)
            assertEquals(published, store.read(storage))
            assertArrayEquals(protected, authority.readBytes())
            assertTrue(obstacle.delete())

            store.discardOwned(storage, UUID.randomUUID().toString(), null)
            assertEquals(published, store.read(storage))
            store.discardOwned(storage, UUID.randomUUID().toString(), published.version)
            assertNull(store.read(storage).draft)
            assertThrows(IOException::class.java) { store.publish(storage, published, next) {} }

            val legacyRecipe = CollageStore.encode(draft.document).toByteArray(Charsets.UTF_8)
            DataOutputStream(authority.outputStream()).use { wire ->
                wire.writeUTF("GZ-COLLAGE-TILE-1")
                wire.writeUTF(draft.ownerId)
                wire.writeUTF(draft.selectedTileId)
                wire.writeInt(legacyRecipe.size)
                wire.write(legacyRecipe)
            }
            val legacy = store.read(storage)
            assertEquals(draft, legacy.draft)
            assertEquals(NamedProjectIdentity.version(authority.readBytes()), legacy.version)
            val upgraded = store.publish(storage, legacy, draft) {}
            assertEquals(draft, upgraded.draft)
            assertNotEquals(legacy.version, upgraded.version)
        } finally {
            folder.deleteRecursively()
        }
    }

    private fun privateStorage(host: Context, folder: File): Context = object : ContextWrapper(host) {
        override fun getFilesDir(): File = folder
    }

    private fun choose(tag: String, label: String) {
        rule.onNodeWithTag(tag).performScrollToNode(hasText(label))
        rule.onNodeWithText(label).performClick()
    }

    private fun command(label: String) {
        rule.onNodeWithTag("workspace-options").performClick()
        rule.onNodeWithText(label).performClick()
    }

    private fun dialogAction(label: String) {
        rule.onNode(hasText(label) and hasAnyAncestor(isDialog())).performClick()
    }

    private fun waitForText(label: String) {
        rule.waitUntil(15_000) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }
}
