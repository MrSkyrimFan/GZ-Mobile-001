package com.greenezone.gzphotoeditor

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.RegularBatchExport
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Attempt
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Bytes
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Destination
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Phase
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Publication
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Request
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Selection
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Stage
import com.greenezone.gzphotoeditor.editor.RegularBatchExportCodec
import com.greenezone.gzphotoeditor.editor.RegularBatchExportStore
import com.greenezone.gzphotoeditor.editor.RegularBatchExportStore.Boundary
import com.greenezone.gzphotoeditor.editor.RegularBatchExportStore.Failure
import com.greenezone.gzphotoeditor.editor.RegularBatchExportStore.Result
import com.greenezone.gzphotoeditor.editor.RegularBatchExportStore.Snapshot
import com.greenezone.gzphotoeditor.editor.RegularCatalog
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularBatchExportStoreTest {
    @Test fun recoversOneHundredFrozenItemsAndDoesNotReissueAnInterruptedCopy() = runBlocking {
        Fixture().use { fixture ->
            val job = freeze(100)
            val store = fixture.store()
            var persisted = successful(store.commit(null, job))
            assertEquals(100, persisted.job?.items?.size)
            assertEquals(200, persisted.job?.items?.sumOf { it.outputs.size })
            assertEquals(job.snapshot, persisted.job?.snapshot)

            val first = id(14)
            val second = id(15)
            val a = attempt(5_001, "first")
            val b = attempt(5_002, "second")
            persisted = save(store, persisted) { it.stage(it.revision, first, stage(6_001)) }
            persisted = save(store, persisted) { it.beginCopy(it.revision, first, a) }
            persisted = save(store, persisted) { it.verify(it.revision, first, receipt(a)) }
            persisted = save(store, persisted) { it.stage(it.revision, second, stage(6_002)) }
            persisted = save(store, persisted) { it.beginCopy(it.revision, second, b) }

            val reopenedStore = fixture.store()
            val unopened = successful(reopenedStore.load())
            assertEquals(persisted.identity, unopened.identity)
            assertEquals(persisted.job?.snapshot, unopened.job?.snapshot)
            assertEquals(Phase.COPYING, unopened.job?.output(second)?.phase)
            val recovered = successful(reopenedStore.recoverInterrupted(requireNotNull(unopened.identity)))
            val active = requireNotNull(recovered.job)
            assertEquals(Phase.VERIFIED, active.output(first)?.phase)
            assertEquals(receipt(a), active.output(first)?.publication)
            assertEquals(Phase.UNCERTAIN, active.output(second)?.phase)
            assertEquals(listOf(b), active.output(second)?.attempts)
            assertEquals(stage(6_002), active.output(second)?.stage)
            assertEquals(Phase.PLANNED, active.output(id(1_004))?.phase)
            assertEquals(RegularBatchExport.Update.Rejected(RegularBatchExport.Rejection.WRONG_PHASE),
                active.beginCopy(active.revision, second, attempt(5_003, "not-approved")))
            val persistedAgain = successful(fixture.store().load())
            assertEquals(recovered.identity, persistedAgain.identity)
            assertEquals(active.snapshot, persistedAgain.job?.snapshot)
            val repeated = successful(reopenedStore.recoverInterrupted(requireNotNull(recovered.identity)))
            assertEquals(recovered.identity, repeated.identity)
            assertEquals(active.revision, repeated.job?.revision)
        }
    }

    @Test fun concurrentCompareAndSetAdmitsOneWriterAndKeepsAcknowledgedReceipts() = runBlocking {
        Fixture().use { fixture ->
            val base = freeze(1)
            val store = fixture.store()
            val initial = successful(store.commit(null, base))
            val first = id(14)
            val second = id(15)
            val a = accepted(base.stage(base.revision, first, stage(6_001)))
            val b = accepted(base.stage(base.revision, second, stage(6_002)))
            val release = CompletableDeferred<Unit>()
            val contenders = listOf(a, b).map { candidate ->
                async(Dispatchers.Default) {
                    release.await()
                    fixture.store().commit(initial.identity, candidate)
                }
            }
            release.complete(Unit)
            val completed = contenders.awaitAll()
            assertEquals(1, completed.count { it is Result.Ok })
            assertEquals(1, completed.count { it == Result.Failed(Failure.STALE) })
            var head = successful(fixture.store().load())
            val winner = completed.filterIsInstance<Result.Ok>().single().snapshot
            assertEquals(winner.identity, head.identity)
            assertEquals(winner.job?.snapshot, head.job?.snapshot)
            assertEquals(Result.Failed(Failure.STALE), store.commit(null, base))
            assertEquals(Result.Failed(Failure.STALE), store.recoverInterrupted(requireNotNull(initial.identity)))

            val picked = requireNotNull(head.job).items.single().outputs.single { it.phase == Phase.STAGED }.plan.id
            val target = attempt(5_010, "winner")
            head = save(store, head) { it.beginCopy(it.revision, picked, target) }
            head = save(store, head) { it.verify(it.revision, picked, receipt(target)) }
            val acknowledged = requireNotNull(head.job)
            val forged = RegularBatchExport.adopt(base.snapshot.copy(revision = acknowledged.revision + 1))
            assertEquals(Result.Failed(Failure.INVALID_SUCCESSOR), store.commit(head.identity, forged))
            val unchanged = successful(fixture.store().load())
            assertEquals(head.identity, unchanged.identity)
            assertEquals(acknowledged.snapshot, unchanged.job?.snapshot)
            assertEquals(receipt(target), unchanged.job?.output(picked)?.publication)
        }
    }

    @Test fun faultsBeforeAndAfterPublicationHaveDifferentDurableOutcomes() = runBlocking {
        Fixture().use { fixture ->
            val initialJob = freeze(1)
            val previous = successful(fixture.store().commit(null, initialJob))
            val candidate = accepted(initialJob.stage(initialJob.revision, id(14), stage(6_001)))
            var stagedVisited = false
            val failingBefore = fixture.store { boundary ->
                if (boundary == Boundary.STAGE_VERIFIED) {
                    stagedVisited = true
                    assertEquals(candidate.snapshot, fixture.stage.inputStream().use {
                        RegularBatchExportCodec.read(it).job.snapshot
                    })
                    throw IOException("Before publication")
                }
            }
            assertEquals(Result.Failed(Failure.STORAGE), failingBefore.commit(previous.identity, candidate))
            assertTrue(stagedVisited)
            assertFalse(fixture.stage.exists())
            assertEquals(previous.identity, successful(fixture.store().load()).identity)

            var movedVisited = false
            val failingAfter = fixture.store { boundary ->
                if (boundary == Boundary.AUTHORITY_MOVED) {
                    movedVisited = true
                    throw IOException("After durable authority move")
                }
            }
            val uncertain = failingAfter.commit(previous.identity, candidate) as Result.Failed
            assertEquals(Failure.PUBLICATION_UNVERIFIED, uncertain.reason)
            assertTrue(movedVisited)
            val attempted = requireNotNull(uncertain.attemptedIdentity)
            val recovered = successful(fixture.store().load())
            assertEquals(attempted, recovered.identity)
            assertNotEquals(previous.identity, recovered.identity)
            assertEquals(candidate.snapshot, recovered.job?.snapshot)
            assertFalse(fixture.stage.exists())
            assertEquals(Result.Failed(Failure.STALE), fixture.store().commit(previous.identity, candidate))
            assertEquals(recovered.identity, successful(fixture.store().commit(attempted, candidate)).identity)
        }
    }

    @Test fun malformedAuthorityAndAnObstructedStageArePreserved() = runBlocking {
        Fixture().use { fixture ->
            val initial = freeze(1)
            val store = fixture.store()
            val good = successful(store.commit(null, initial))
            val candidate = accepted(initial.stage(initial.revision, id(14), stage(6_001)))
            val original = fixture.published.readBytes()
            assertTrue(fixture.stage.mkdir())
            val sentinel = File(fixture.stage, "do-not-touch").apply { writeText("stage owner") }
            assertEquals(Result.Failed(Failure.STORAGE), store.commit(good.identity, candidate))
            assertArrayEquals(original, fixture.published.readBytes())
            assertEquals("stage owner", sentinel.readText())
            assertTrue(sentinel.delete())
            assertTrue(fixture.stage.delete())

            val damaged = original.copyOf().apply { this[lastIndex] = (last().toInt() xor 4).toByte() }
            fixture.published.writeBytes(damaged)
            val abandoned = byteArrayOf(41, -7, 0, 12)
            fixture.stage.writeBytes(abandoned)
            assertEquals(Result.Failed(Failure.CORRUPT), store.load())
            assertEquals(Result.Failed(Failure.CORRUPT), store.commit(good.identity, candidate))
            assertArrayEquals(damaged, fixture.published.readBytes())
            assertArrayEquals(abandoned, fixture.stage.readBytes())
        }
    }

    @Test fun cancellationBeforeMoveLeavesThePriorAuthorityAndClearsOnlyItsJournalStage() = runBlocking {
        Fixture().use { fixture ->
            val initial = freeze(1)
            val previous = successful(fixture.store().commit(null, initial))
            val candidate = accepted(initial.stage(initial.revision, id(14), stage(6_001)))
            val testStageReceipt = File(fixture.root, "encoded-media-stage").apply { writeBytes(byteArrayOf(9, 31, 17)) }
            var cancel = false
            val store = fixture.store { if (it == Boundary.STAGE_VERIFIED) cancel = true }
            val stopped = try {
                store.commit(previous.identity, candidate) {
                    if (cancel) throw CancellationException("Cancel before authority move")
                }
                false
            } catch (_: CancellationException) {
                true
            }
            assertTrue(stopped)
            val readback = successful(fixture.store().load())
            assertEquals(previous.identity, readback.identity)
            assertEquals(initial.snapshot, readback.job?.snapshot)
            assertFalse(fixture.stage.exists())
            assertArrayEquals(byteArrayOf(9, 31, 17), testStageReceipt.readBytes())
        }
    }

    private suspend fun save(
        store: RegularBatchExportStore,
        previous: Snapshot,
        move: (RegularBatchExport) -> RegularBatchExport.Update
    ): Snapshot = successful(store.commit(previous.identity, accepted(move(requireNotNull(previous.job)))))

    private fun successful(result: Result): Snapshot {
        assertTrue(result.toString(), result is Result.Ok)
        return (result as Result.Ok).snapshot
    }

    private fun accepted(update: RegularBatchExport.Update): RegularBatchExport =
        (update as RegularBatchExport.Update.Accepted).job

    private fun id(value: Int) = UUID(0L, value.toLong())

    private fun freeze(count: Int): RegularBatchExport {
        var catalog = RegularCatalog.empty()
        val selections = ArrayList<Selection>()
        repeat(count) { index ->
            val key = 10 + 10 * index
            val source = RegularCatalog.SourceAsset(id(key), "content://batch.source/photo/" + key,
                "a".repeat(64), 512L)
            val photo = EditDocument(grade = Grade(exposure = index / 100f))
            catalog = (catalog.importOriginal(source, id(key + 1), id(key + 2), "Photo " + index, photo)
                as RegularCatalog.Update.Accepted).catalog
            selections += Selection(id(key + 1), 1L, id(key + 2), listOf(
                Request(id(key + 4), "Edit", scope, ExportSettings(format = ImageExportFormat.PNG)),
                Request(id(key + 5), "Edit", scope, ExportSettings(format = ImageExportFormat.JPEG))
            ))
        }
        return RegularBatchExport.freeze(jobId, catalog, selections)
    }

    private fun attempt(value: Int, key: String) = Attempt(id(value),
        Destination(scope, "content://batch.dest/document/" + key, "batch.dest:" + key))

    private fun stage(value: Int) = Stage(id(value), outputBytes)
    private fun receipt(attempt: Attempt) = Publication(attempt.id, attempt.destination, outputBytes)

    private class Fixture : Closeable {
        private val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "batch-journal-fixture-").toFile()
        private val files = File(root, "files").apply { check(mkdir()) }
        private val storage = object : ContextWrapper(base) {
            override fun getFilesDir(): File = files
        }
        private val jobDirectory = File(File(files, RegularBatchExportStore.DIRECTORY_NAME), jobId.toString())
        val published = File(jobDirectory, RegularBatchExportStore.PUBLISHED_FILE_NAME)
        val stage = File(jobDirectory, RegularBatchExportStore.STAGE_FILE_NAME)

        fun store(fault: (Boundary) -> Unit = {}) = RegularBatchExportStore(storage, jobId, fault)

        override fun close() { root.deleteRecursively() }
    }

    companion object {
        private val jobId = UUID(0L, 1L)
        private const val scope = "content://batch.dest/tree/output"
        private val outputBytes = Bytes("b".repeat(64), 2_048L)
    }
}
