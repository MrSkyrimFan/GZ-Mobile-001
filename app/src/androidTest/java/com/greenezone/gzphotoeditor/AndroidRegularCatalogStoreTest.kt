package com.greenezone.gzphotoeditor

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.RegularCatalog
import com.greenezone.gzphotoeditor.editor.RegularCatalogCodec
import com.greenezone.gzphotoeditor.editor.RegularCatalogStore
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularCatalogStoreTest {
    @Test fun savesAHundredSourcesAndRecoversTheirExactStateFromAFreshReader() = runBlocking {
        withStore { fixture ->
            val bytes = byteArrayOf(0, 23, -1, 101)
            val sentinel = File(fixture.parent, "original-source-fixture").apply { writeBytes(bytes) }
            val initial = ok(fixture.store().load())
            assertNull(initial.identity)
            assertEquals(0, initial.catalog.itemCount)
            assertFalse(fixture.published.exists())

            var original = RegularCatalog.empty()
            for (index in 0 until 100) {
                val key = 1000L + index * 3
                original = add(original, key, "Item " + index)
            }
            val primary = id(1001)
            val alternate = id(2001)
            original = accept(original.edit(primary, 1, id(2000), exposure(.5f)))
            original = accept(original.virtualCopy(primary, 2, alternate, id(2002), "Alternate"))
            val portfolio = id(2003)
            original = accept(original.createCollection(portfolio, "Portfolio"))
            original = accept(original.setMembership(portfolio, 1, primary, true))
            original = accept(original.setMembership(portfolio, 2, alternate, true))
            val written = ok(fixture.store().commit(initial.identity, original))
            assertNotNull(written.identity)
            assertTrue(fixture.published.isFile)
            assertFalse(fixture.staging.exists())
            val fresh = ok(fixture.store().load())
            assertEquals(written.identity, fresh.identity)
            assertEquals(101, fresh.catalog.itemCount)
            assertEquals(100, fresh.catalog.sourceCount)
            assertEquals(original.query(), fresh.catalog.query())
            assertEquals(original.collections(), fresh.catalog.collections())
            assertEquals(exposure(.5f), fresh.catalog.item(alternate)?.head?.document())
            assertEquals(fresh.catalog.item(primary)?.sourceAssetId, fresh.catalog.item(alternate)?.sourceAssetId)
            assertEquals(RegularCatalog.ItemOrigin.Original, fresh.catalog.item(primary)?.origin)
            assertEquals(RegularCatalog.ItemOrigin.VirtualCopy(primary), fresh.catalog.item(alternate)?.origin)
            assertEquals(source(1000), fresh.catalog.sourceAsset(id(1000)))
            assertArrayEquals(bytes, sentinel.readBytes())
            val disk = fixture.published.inputStream().use {
                RegularCatalogCodec.read(it, requireNotNull(fresh.identity))
            }
            assertEquals(fresh.identity, disk.identity)
            assertEquals(100, disk.catalog.sourceCount)
        }
    }

    @Test fun exactCompareAndSetAdmitsOneContenderAtInitialAndPublishedVersions() = runBlocking {
        withStore { fixture ->
            val blank = ok(fixture.store().load())
            val original = add(blank.catalog, 1, "Initial")
            val item = id(2)
            val left = accept(original.renameItem(item, 1, "Left first"))
            val right = accept(original.renameItem(item, 1, "Right first"))
            val first = compete(fixture, blank.identity, left, right)
            assertEquals(1, first.catalog.sourceCount)
            assertEquals(1, first.catalog.itemCount)
            val winningName = requireNotNull(first.catalog.item(item)).metadata.name
            assertTrue(winningName in setOf("Left first", "Right first"))
            val firstIdentity = requireNotNull(first.identity)
            val firstVersion = requireNotNull(first.catalog.item(item)).version
            val edited = accept(first.catalog.edit(item, firstVersion, id(4), exposure(.25f)))
            val renamed = accept(first.catalog.renameItem(item, firstVersion, "Second rename"))
            val final = compete(fixture, firstIdentity, edited, renamed)
            assertNotEquals(firstIdentity, final.identity)
            assertEquals(source(1), final.catalog.sourceAsset(id(1)))
            assertEquals(1, final.catalog.sourceCount)
            assertEquals(1, final.catalog.itemCount)
            assertEquals(RegularCatalogStore.Result.Failed(RegularCatalogStore.Failure.STALE),
                fixture.store().commit(firstIdentity, original))
            assertEquals(RegularCatalogStore.Result.Failed(RegularCatalogStore.Failure.STALE),
                fixture.store().commit(null, original))
            assertEquals(final.identity, ok(fixture.store().load()).identity)
        }
    }

    @Test fun cancellationWithRealStageBytesAndAbandonedVerifiedStageRetainPublishedWork() = runBlocking {
        withStore { fixture ->
            val candidate = add(RegularCatalog.empty(), 1, "Protected")
            val current = ok(fixture.store().commit(null, candidate))
            val original = fixture.published.readBytes()
            val edited = accept(candidate.edit(id(2), 1, id(4), exposure(1f)))
            val cancelled = CancellationException("Cancelled during catalog staging")
            var bytesAtCancellation = 0L
            val thrown = try {
                fixture.store().commit(current.identity, edited) {
                    if (fixture.staging.isFile && fixture.staging.length() > 16) {
                        bytesAtCancellation = fixture.staging.length()
                        throw cancelled
                    }
                }
                null
            } catch (error: CancellationException) {
                error
            }
            assertEquals(cancelled.message, thrown?.message)
            assertTrue(bytesAtCancellation > 16)
            assertFalse(fixture.staging.exists())
            assertArrayEquals(original, fixture.published.readBytes())
            assertEquals(current.identity, ok(fixture.store().load()).identity)

            // A previous process could stop after staging a complete candidate and before rename.
            val unpublished = fixture.staging.outputStream().use {
                val identity = RegularCatalogCodec.write(edited, it)
                it.fd.sync()
                identity
            }
            assertNotEquals(current.identity, unpublished)
            assertEquals(unpublished, fixture.staging.inputStream().use { RegularCatalogCodec.read(it).identity })
            val fresh = ok(fixture.store().load())
            assertEquals(current.identity, fresh.identity)
            assertEquals(EditDocument(), fresh.catalog.item(id(2))?.head?.document())
            assertArrayEquals(original, fixture.published.readBytes())
            assertFalse(fixture.staging.exists())
        }
    }

    @Test fun failedStageAndCorruptAuthorityDoNotOverwriteAnyExistingFiles() = runBlocking {
        withStore { fixture ->
            val original = add(RegularCatalog.empty(), 1, "Original")
            val current = ok(fixture.store().commit(null, original))
            val bytes = fixture.published.readBytes()
            val change = accept(original.renameItem(id(2), 1, "New name"))
            assertTrue(fixture.staging.mkdir())
            val sentinelBytes = byteArrayOf(13, 17, 21)
            val sentinel = File(fixture.staging, "obstruction").apply { writeBytes(sentinelBytes) }
            assertEquals(RegularCatalogStore.Result.Failed(RegularCatalogStore.Failure.STORAGE),
                fixture.store().commit(current.identity, change))
            assertEquals(current.identity, ok(fixture.store().load()).identity)
            assertArrayEquals(bytes, fixture.published.readBytes())
            assertArrayEquals(sentinelBytes, sentinel.readBytes())

            val damaged = bytes.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
            fixture.published.writeBytes(damaged)
            val corrupt = RegularCatalogStore.Result.Failed(RegularCatalogStore.Failure.CORRUPT)
            assertEquals(corrupt, fixture.store().load())
            assertEquals(corrupt, fixture.store().commit(null, change))
            assertEquals(corrupt, fixture.store().commit(current.identity, change))
            assertArrayEquals(damaged, fixture.published.readBytes())
            assertArrayEquals(sentinelBytes, sentinel.readBytes())
        }
    }

    @Test fun unreadableRecoveryWithFailedDirectorySyncRemainsUnverified() = runBlocking {
        withStore { fixture ->
            check(fixture.published.parentFile!!.mkdir())
            val damage = byteArrayOf(12, -1, 32, 91)
            fixture.published.writeBytes(damage)
            val restored = add(RegularCatalog.empty(), 71, "Recovered photo")
            val store = fixture.store { directory ->
                assertEquals(fixture.published.parentFile, directory)
                assertFalse(fixture.published.readBytes().contentEquals(damage))
                throw IOException("Injected published catalog directory sync failure.")
            }
            val unreadable = store.loadForRecovery() as RegularCatalogStore.Result.Failed
            val identity = requireNotNull(unreadable.unreadable)

            val result = store.recoverUnreadable(identity, restored, verifyBackup = { true }, checkActive = {})
            assertEquals(RegularCatalogStore.Result.Failed(RegularCatalogStore.Failure.PUBLICATION_UNVERIFIED), result)

            // The matching bytes are visible after rename even though their name has not been synced.
            assertEquals(restored.query(), ok(fixture.store().load()).catalog.query())
            val retained = requireNotNull(fixture.published.parentFile!!.listFiles()).single {
                it.name.startsWith(RegularCatalogStore.UNREADABLE_DIR_PREFIX)
            }
            assertArrayEquals(damage, File(retained, RegularCatalogStore.PUBLISHED_FILE_NAME).readBytes())
            assertFalse(fixture.staging.exists())
        }
    }

    private suspend fun compete(
        fixture: Fixture,
        expected: RegularCatalogCodec.Identity?,
        left: RegularCatalog,
        right: RegularCatalog
    ): RegularCatalogStore.Snapshot = coroutineScope {
        val start = CompletableDeferred<Unit>()
        val workers = listOf(left, right).map { candidate ->
            async(Dispatchers.Default) {
                start.await()
                fixture.store().commit(expected, candidate)
            }
        }
        start.complete(Unit)
        val outcomes = workers.awaitAll()
        assertEquals(1, outcomes.count { it is RegularCatalogStore.Result.Ok })
        assertEquals(listOf(RegularCatalogStore.Result.Failed(RegularCatalogStore.Failure.STALE)),
            outcomes.filterIsInstance<RegularCatalogStore.Result.Failed>())
        val winner = outcomes.filterIsInstance<RegularCatalogStore.Result.Ok>().single().value
        val fresh = ok(fixture.store().load())
        assertEquals(winner.identity, fresh.identity)
        assertEquals(winner.catalog.query(), fresh.catalog.query())
        fresh
    }

    private class Fixture(target: Context) {
        val parent = Files.createTempDirectory(target.filesDir.toPath(), "catalog-store-fixture-").toFile()
        private val directory = File(parent, RegularCatalogStore.DIRECTORY_NAME)
        private val context = object : ContextWrapper(target) {
            override fun getFilesDir(): File = parent
        }
        val published = File(directory, RegularCatalogStore.PUBLISHED_FILE_NAME)
        val staging = File(directory, RegularCatalogStore.STAGE_FILE_NAME)

        fun store() = RegularCatalogStore(context)

        fun store(syncPublishedDirectory: (File) -> Unit) =
            RegularCatalogStore(context, syncPublishedDirectory = syncPublishedDirectory)
    }

    private suspend fun withStore(body: suspend (Fixture) -> Unit) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val fixture = Fixture(target)
        try {
            body(fixture)
        } finally {
            fixture.parent.deleteRecursively()
        }
    }

    private fun add(catalog: RegularCatalog, key: Long, name: String): RegularCatalog =
        accept(catalog.importOriginal(source(key), id(key + 1), id(key + 2), name))

    private fun source(key: Long) = RegularCatalog.SourceAsset(
        id(key), "content://catalog-store.fixture/original/./" + key + "?row=A%2FB",
        key.toString(16).padStart(64, '0'), 128L + key
    )

    private fun exposure(value: Float) = EditDocument(grade = Grade(exposure = value))

    private fun id(value: Long): UUID = UUID(0, value)

    private fun accept(update: RegularCatalog.Update): RegularCatalog = (update as RegularCatalog.Update.Accepted).catalog

    private fun ok(result: RegularCatalogStore.Result): RegularCatalogStore.Snapshot =
        (result as RegularCatalogStore.Result.Ok).value
}
