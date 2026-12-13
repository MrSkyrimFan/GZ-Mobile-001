package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.RegularCatalog
import com.greenezone.gzphotoeditor.editor.RegularCatalogBackupIo
import com.greenezone.gzphotoeditor.editor.RegularCatalogCodec
import com.greenezone.gzphotoeditor.editor.RegularCatalogStore
import com.greenezone.gzphotoeditor.ui.CatalogBackupTags
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import com.greenezone.gzphotoeditor.ui.RegularCatalogPanelTags as Tags
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidCatalogBackupTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun restoresAfterSecondMove() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        RegularDngWorkspace(context).use { fixture ->
            withArchive(context) { archive ->
                val originalBytes = RegularDngTestBytes.regularPng()
                val otherBytes = greenPng()
                val first = fixture.png("first", originalBytes)
                val second = fixture.png("second", originalBytes)
                val archivedUri = fixture.png("old", originalBytes)
                val unrelated = fixture.png("unrelated", otherBytes)
                val asset = source(archivedUri, originalBytes)
                val originalId = UUID.randomUUID()
                val copyId = UUID.randomUUID()
                val copyEdits = EditDocument(grade = Grade(exposure = .5f))
                val original = accept(RegularCatalog.empty().importOriginal(
                    asset, originalId, UUID.randomUUID(), "Original photo", EditDocument(grade = Grade(exposure = .25f))))
                val copy = accept(original.virtualCopy(originalId, 1, copyId, UUID.randomUUID(), "Edited copy"))
                val edited = accept(copy.edit(copyId, 1, UUID.randomUUID(), copyEdits))
                val later = accept(edited.edit(copyId, 2, UUID.randomUUID(),
                    EditDocument(grade = Grade(exposure = -1f))))
                val archived = accept(later.undo(copyId, 3))
                val live = accept(archived.importOriginal(source(unrelated, otherBytes), UUID.randomUUID(),
                    UUID.randomUUID(), "Unrelated photo"))
                val store = RegularCatalogStore(fixture.storage)
                runBlocking {
                    RegularCatalogBackupIo(fixture.storage, 56L * 1024 * 1024).publish(archived, archive, null)
                    assertTrue(store.commit(null, live) is RegularCatalogStore.Result.Ok)
                }
                val archiveBytes = fixture.read(archive)
                assertEquals(archived.dehydrate(), RegularCatalogCodec.read(archiveBytes.inputStream()).catalog.dehydrate())

                fun replacePhoto(uri: Uri, bytes: ByteArray) {
                    requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                }

                // The old location is still readable after the move, but holds a different photo.
                replacePhoto(archivedUri, otherBytes)

                fun current() = runBlocking { (store.load() as RegularCatalogStore.Result.Ok).value.catalog.dehydrate() }

                // The Catalog codec stores sources in canonical ID order.
                val before = current()
                fun expectedAt(uri: Uri) = before.copy(sources = before.sources.map {
                    if (it.id == asset.id) it.copy(uri = uri.toString()) else it
                })

                val pickers = OpenDocuments()
                withCatalogHost(fixture, pickers) {
                    openCatalog()
                    compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.BACKUP)
                    click(Tags.BACKUP)

                    fun inspectBackup() {
                        click(CatalogBackupTags.READ)
                        deliver(pickers, archive, listOf(RegularCatalogBackupIo.MIME, "application/octet-stream"))
                        waitText("One original photo needs relinking.")
                        compose.onNodeWithTag(CatalogBackupTags.RESTORE).assertIsNotEnabled()
                    }

                    fun chooseOriginal(uri: Uri) {
                        val link = CatalogBackupTags.link(asset.id)
                        compose.onNodeWithTag(CatalogBackupTags.LIST).performScrollToKey(link)
                        click(link)
                        deliver(pickers, uri, listOf("image/jpeg", "image/png", "image/tiff"))
                    }

                    fun restore() {
                        waitText("Original photo verified.")
                        click(CatalogBackupTags.RESTORE)
                        waitText("Catalog backup restored.")
                    }

                    inspectBackup()
                    chooseOriginal(first)
                    restore()
                    assertEquals(expectedAt(first), current())
                    assertArrayEquals(originalBytes, fixture.read(first))

                    replacePhoto(first, otherBytes)
                    inspectBackup()
                    chooseOriginal(first)
                    waitText("The selected photo does not match the backup source.")
                    compose.onNodeWithTag(CatalogBackupTags.RESTORE).assertIsNotEnabled()
                    assertEquals(expectedAt(first), current())

                    chooseOriginal(second)
                    waitText("Original photo verified.")
                    replacePhoto(first, originalBytes)
                    click(CatalogBackupTags.RESTORE)
                    waitText("All backup entries are already in the catalog.")
                    assertEquals(expectedAt(first), current())

                    replacePhoto(first, otherBytes)
                    inspectBackup()
                    chooseOriginal(second)
                    restore()
                    assertEquals(expectedAt(second), current())
                }

                val name = "Relinked Catalog Copy"
                lateinit var saved: NativeRegularState
                fixture.withEditor(compose) { editor ->
                    openCatalog()
                    compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.item(copyId))
                    click(Tags.item(copyId))
                    compose.onNodeWithTag(Tags.item(copyId)).assertIsSelected()
                    click(Tags.OPEN_EDITS)
                    val opened = editor.awaitRegular { it.uri == second && it.document == copyEdits }
                    assertEquals("regular-catalog:${asset.id}", opened.sourceId)
                    editor.saveProject(name, scrollToCommand = true)
                    saved = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef?.name == name }
                }
                fixture.withEditor(compose) { editor ->
                    editor.openProject(name, restoredPhoto = true)
                    val reopened = editor.awaitRegular { it.ownerId != saved.ownerId && it.savedRef == saved.savedRef }
                    assertEquals(second, reopened.uri)
                    // The separate named photo reopens with its own native source owner.
                    assertEquals(reopened.ownerId, reopened.sourceId)
                    assertEquals(copyEdits, reopened.document)
                    assertEquals(name, reopened.savedRef?.name)
                }

                assertEquals(expectedAt(second), current())
                assertArrayEquals(archiveBytes, fixture.read(archive))
                assertArrayEquals(originalBytes, fixture.read(second))
                assertArrayEquals(otherBytes, fixture.read(archivedUri))
                assertArrayEquals(otherBytes, fixture.read(first))
                assertArrayEquals(otherBytes, fixture.read(unrelated))
            }
        }
    }

    @Test fun restoresCatalogEditsWithAMissingOriginalAndRepairsItLater() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        RegularDngWorkspace(context).use { fixture ->
            withArchive(context) { archive ->
                val missingBytes = RegularDngTestBytes.regularPng()
                val availableBytes = greenPng()
                val unrelatedBytes = greenPng(Color.BLUE)
                val old = fixture.png("offline-original", missingBytes)
                val replacement = fixture.png("moved-original", missingBytes)
                val available = fixture.png("readable-original", availableBytes)
                val unrelated = fixture.png("current-original", unrelatedBytes)
                val missing = source(old, missingBytes)
                val readable = source(available, availableBytes)
                val kept = source(unrelated, unrelatedBytes)
                val originalId = UUID.randomUUID()
                val availableId = UUID.randomUUID()
                val unrelatedId = UUID.randomUUID()
                val copyId = UUID.randomUUID()
                val collectionId = UUID.randomUUID()
                val copyEdits = EditDocument(grade = Grade(exposure = .5f))
                val first = accept(RegularCatalog.empty().importOriginal(missing, originalId,
                    UUID.randomUUID(), "Offline original"))
                val second = accept(first.importOriginal(readable, availableId, UUID.randomUUID(), "Readable original"))
                val copy = accept(second.virtualCopy(originalId, 1, copyId, UUID.randomUUID(), "Offline copy"))
                val edited = accept(copy.edit(copyId, 1, UUID.randomUUID(), copyEdits))
                val later = accept(edited.edit(copyId, 2, UUID.randomUUID(), EditDocument(grade = Grade(exposure = -1f))))
                val undo = accept(later.undo(copyId, 3))
                val collection = accept(undo.createCollection(collectionId, "Retained collection"))
                val archived = accept(collection.setMembership(collectionId, 1, copyId, present = true))
                val live = accept(RegularCatalog.empty().importOriginal(kept, unrelatedId, UUID.randomUUID(), "Current original"))
                val store = RegularCatalogStore(fixture.storage)
                runBlocking {
                    RegularCatalogBackupIo(fixture.storage, 56L * 1024 * 1024).publish(archived, archive, null)
                    assertTrue(store.commit(null, live) is RegularCatalogStore.Result.Ok)
                }
                val archiveBytes = fixture.read(archive)
                requireNotNull(context.contentResolver.openOutputStream(old, "wt")).use { it.write(unrelatedBytes) }
                fun current() = runBlocking { (store.load() as RegularCatalogStore.Result.Ok).value.catalog }

                val pickers = OpenDocuments()
                withCatalogHost(fixture, pickers) {
                    openCatalog()
                    compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.BACKUP)
                    click(Tags.BACKUP)
                    click(CatalogBackupTags.READ)
                    deliver(pickers, archive, listOf(RegularCatalogBackupIo.MIME, "application/octet-stream"))
                    waitText("One original photo needs relinking.")
                    compose.onNodeWithTag(CatalogBackupTags.RESTORE).assertIsNotEnabled()
                    assertEquals(live.dehydrate(), current().dehydrate())
                    compose.onNodeWithTag(CatalogBackupTags.LIST).performScrollToKey(CatalogBackupTags.KEEP_MISSING)
                    click(CatalogBackupTags.KEEP_MISSING)
                    waitText("Catalog restored. Use Repair photo links to reconnect missing originals.")

                    val restored = current()
                    assertEquals(missing, restored.sourceAsset(missing.id))
                    assertEquals(readable, restored.sourceAsset(readable.id))
                    assertEquals(live.item(unrelatedId), restored.item(unrelatedId))
                    assertEquals(archived.item(originalId), restored.item(originalId))
                    assertEquals(archived.item(copyId), restored.item(copyId))
                    assertEquals(archived.collection(collectionId), restored.collection(collectionId))

                    compose.onNodeWithTag(CatalogBackupTags.LIST).performScrollToKey(CatalogBackupTags.REPAIR)
                    click(CatalogBackupTags.REPAIR)
                    waitText("One original photo needs relinking.")
                    val link = CatalogBackupTags.link(missing.id)
                    compose.onNodeWithTag(CatalogBackupTags.LIST).performScrollToKey(link)
                    click(link)
                    deliver(pickers, old, listOf("image/jpeg", "image/png", "image/tiff"))
                    waitText("The selected photo does not match the catalog original.")
                    assertEquals(restored.dehydrate(), current().dehydrate())
                    click(link)
                    deliver(pickers, replacement, listOf("image/jpeg", "image/png", "image/tiff"))
                    waitText("Original photo verified.")
                    click(CatalogBackupTags.APPLY_REPAIR)
                    waitText("Photo link repaired.")
                    val expected = restored.dehydrate()
                    assertEquals(expected.copy(sources = expected.sources.map {
                        if (it.id == missing.id) it.copy(uri = replacement.toString()) else it
                    }), current().dehydrate())
                }
                fixture.withEditor(compose) { editor ->
                    openCatalog()
                    compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.item(copyId))
                    click(Tags.item(copyId))
                    click(Tags.OPEN_EDITS)
                    val opened = editor.awaitRegular { it.uri == replacement && it.document == copyEdits }
                    assertEquals("regular-catalog:${missing.id}", opened.sourceId)
                }
                assertArrayEquals(archiveBytes, fixture.read(archive))
                assertArrayEquals(missingBytes, fixture.read(replacement))
                assertArrayEquals(availableBytes, fixture.read(available))
                assertArrayEquals(unrelatedBytes, fixture.read(old))
                assertArrayEquals(unrelatedBytes, fixture.read(unrelated))
            }
        }
    }

    @Test fun refusesCatalogBackupChangedAfterReview() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        RegularDngWorkspace(context).use { fixture ->
            withArchive(context) { archive ->
                val liveBytes = greenPng(Color.BLUE)
                val firstBytes = greenPng()
                val secondBytes = RegularDngTestBytes.regularPng()
                val liveUri = fixture.png("unchanged-catalog-original", liveBytes)
                val firstUri = fixture.png("first-backup-original", firstBytes)
                val secondUri = fixture.png("newer-backup-original", secondBytes)
                val liveSource = source(liveUri, liveBytes)
                val firstSource = source(firstUri, firstBytes)
                val secondSource = source(secondUri, secondBytes)
                val liveId = UUID.randomUUID()
                val firstId = UUID.randomUUID()
                val secondId = UUID.randomUUID()
                val before = accept(RegularCatalog.empty().importOriginal(liveSource, liveId,
                    UUID.randomUUID(), "Current photo"))
                val reviewed = accept(RegularCatalog.empty().importOriginal(firstSource, firstId,
                    UUID.randomUUID(), "Reviewed photo"))
                val replacement = accept(reviewed.importOriginal(secondSource, secondId,
                    UUID.randomUUID(), "Newer archive photo"))
                fun encode(catalog: RegularCatalog): ByteArray = ByteArrayOutputStream().use { output ->
                    RegularCatalogCodec.write(catalog, output)
                    output.toByteArray()
                }
                val reviewedBytes = encode(reviewed)
                val replacementBytes = encode(replacement)
                fun replaceArchive(bytes: ByteArray) {
                    requireNotNull(context.contentResolver.openOutputStream(archive, "wt")).use { it.write(bytes) }
                }

                val store = RegularCatalogStore(fixture.storage)
                val initial = runBlocking { (store.commit(null, before) as RegularCatalogStore.Result.Ok).value }
                fun current() = runBlocking { (store.load() as RegularCatalogStore.Result.Ok).value }

                replaceArchive(reviewedBytes)
                val pickers = OpenDocuments()
                withCatalogHost(fixture, pickers) {
                    openCatalog()
                    compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.BACKUP)
                    click(Tags.BACKUP)

                    fun reviewItems(count: Int) {
                        click(CatalogBackupTags.READ)
                        deliver(pickers, archive, listOf(RegularCatalogBackupIo.MIME, "application/octet-stream"))
                        waitText("$count catalog items · 0 collections")
                        compose.onNodeWithTag(CatalogBackupTags.RESTORE).assertIsEnabled()
                    }

                    fun refuseChangedArchive() {
                        click(CatalogBackupTags.RESTORE)
                        waitText("The catalog backup changed. Choose it again to review.")
                    }

                    reviewItems(1)
                    replaceArchive(replacementBytes)
                    refuseChangedArchive()
                    assertEquals(initial.identity, current().identity)
                    assertEquals(before.dehydrate(), current().catalog.dehydrate())
                    assertArrayEquals(replacementBytes, fixture.read(archive))

                    reviewItems(2)
                    click(CatalogBackupTags.RESTORE)
                    waitText("Catalog backup restored.")
                    val restored = current()
                    assertEquals(before.item(liveId), restored.catalog.item(liveId))
                    assertEquals(replacement.item(firstId), restored.catalog.item(firstId))
                    assertEquals(replacement.item(secondId), restored.catalog.item(secondId))
                    assertEquals(liveSource, restored.catalog.sourceAsset(liveSource.id))
                    assertEquals(firstSource, restored.catalog.sourceAsset(firstSource.id))
                    assertEquals(secondSource, restored.catalog.sourceAsset(secondSource.id))
                    assertEquals(3, restored.catalog.itemCount)

                    reviewItems(2)
                    replaceArchive(reviewedBytes)
                    refuseChangedArchive()
                    val after = current()
                    assertEquals(restored.identity, after.identity)
                    assertEquals(restored.catalog.dehydrate(), after.catalog.dehydrate())
                }
                assertArrayEquals(reviewedBytes, fixture.read(archive))
                assertArrayEquals(liveBytes, fixture.read(liveUri))
                assertArrayEquals(firstBytes, fixture.read(firstUri))
                assertArrayEquals(secondBytes, fixture.read(secondUri))
            }
        }
    }

    private fun withCatalogHost(fixture: RegularDngWorkspace, pickers: OpenDocuments, block: () -> Unit) {
        ActivityScenario.launch(MainActivity::class.java).use { host ->
            host.onActivity { activity ->
                val storage = object : ContextWrapper(activity) {
                    override fun getFilesDir() = fixture.storage.filesDir
                    override fun getCacheDir() = fixture.storage.cacheDir
                    override fun getSharedPreferences(name: String, mode: Int) =
                        fixture.storage.getSharedPreferences(name, mode)
                }
                activity.setContent {
                    CompositionLocalProvider(LocalContext provides storage,
                        LocalActivityResultRegistryOwner provides pickers) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            PhotoEditorScreen(recoverStandaloneRegular = true)
                        }
                    }
                }
            }
            block()
        }
    }

    private fun openCatalog() {
        val options = compose.onNode(hasTestTag("workspace-options") and isEnabled())
        compose.waitUntil(15_000) { options.isDisplayed() }
        options.assertIsDisplayed().performClick()
        click("workspace-command-open_catalog")
        compose.waitUntil(15_000) { compose.onNodeWithTag(Tags.PANEL).isDisplayed() }
    }

    private fun click(tag: String) {
        val action = compose.onNodeWithTag(tag)
        if (!action.isDisplayed()) action.performScrollTo()
        action.assertIsDisplayed().assertIsEnabled().performClick()
    }

    private fun waitText(text: String) {
        compose.waitUntil(15_000) { compose.onNodeWithText(text).isDisplayed() }
    }

    private fun deliver(pickers: OpenDocuments, uri: Uri, types: List<String>) {
        compose.waitUntil(15_000) { pickers.pending != null }
        compose.runOnIdle {
            assertEquals(types, pickers.pending?.types)
            pickers.deliver(uri)
        }
    }

    private class OpenDocuments : ActivityResultRegistryOwner {
        data class Request(val code: Int, val types: List<String>)

        @Volatile var pending: Request? = null
            private set
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                check(pending == null && contract is ActivityResultContracts.OpenDocument)
                pending = Request(requestCode, (input as Array<*>).map { it as String })
            }
        }

        fun deliver(uri: Uri) {
            val request = requireNotNull(pending)
            pending = null
            activityResultRegistry.dispatchResult(request.code, Activity.RESULT_OK, Intent().setData(uri))
        }
    }

    private fun withArchive(context: Context, block: (Uri) -> Unit) {
        val resolver = context.contentResolver
        val archive = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "backup-${UUID.randomUUID().toString().take(8)}.gzrc")
            put(MediaStore.MediaColumns.MIME_TYPE, RegularCatalogBackupIo.MIME)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(archive, "wt")).close()
            block(archive)
        } finally {
            resolver.delete(archive, null, null)
        }
    }

    private fun greenPng(color: Int = Color.GREEN): ByteArray {
        val bitmap = Bitmap.createBitmap(3, 4, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(color)
            ByteArrayOutputStream().also { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    private fun source(uri: Uri, bytes: ByteArray): RegularCatalog.SourceAsset {
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        return RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(), sha, bytes.size.toLong())
    }

    private fun accept(update: RegularCatalog.Update) = (update as RegularCatalog.Update.Accepted).catalog
}
