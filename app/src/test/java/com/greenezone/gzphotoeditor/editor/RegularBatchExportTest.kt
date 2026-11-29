package com.greenezone.gzphotoeditor.editor

import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Attempt
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Bytes
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Destination
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Failure
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.JobStatus
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Phase
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Publication
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Rejection
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Request
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Selection
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Stage
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Update
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class RegularBatchExportTest {
    @Test fun freezesCatalogVersionSourceRecipeAndVirtualCopyWithDeterministicNames() {
        val source = asset(10, "ordinary")
        val recipe = EditDocument(grade = Grade(exposure = .75f))
        val original = imported(RegularCatalog.empty(), source, 11, 12, recipe)
        val catalog = (original.virtualCopy(id(11), 1L, id(13), id(14), "Other edit")
            as RegularCatalog.Update.Accepted).catalog
        val job = RegularBatchExport.freeze(id(100), catalog, listOf(
            Selection(id(13), 1L, id(14), listOf(request(101, "  Cafe\u0301  "), request(102, "Café", ImageExportFormat.JPEG))),
            Selection(id(11), 1L, id(12), listOf(request(103, "Café")))
        ))
        assertEquals(listOf(id(13), id(11)), job.items.map { it.id })
        assertEquals(RegularCatalog.ItemOrigin.VirtualCopy(id(11)), job.items[0].origin)
        assertEquals(RegularCatalog.ItemOrigin.Original, job.items[1].origin)
        assertEquals(listOf(source, source), job.items.map { it.source })
        assertEquals(listOf(id(14), id(12)), job.items.map { it.revisionId })
        assertEquals(recipe, job.items[0].document())
        val names = job.items.flatMap { it.outputs }.map { it.plan.fileName }
        assertEquals(3, names.toSet().size)
        assertEquals("Café-00000000000000000000000000000065.png", names[0])
        assertTrue(names[1].endsWith("." + ImageExportFormat.JPEG.extension))
        assertEquals("image/jpeg", job.output(id(102))?.plan?.mime)

        val changed = (catalog.edit(id(13), 1L, id(15), EditDocument()) as RegularCatalog.Update.Accepted).catalog
        assertEquals(recipe, job.items[0].document())
        assertEquals(1L, job.items[0].version)
        assertThrows(IllegalArgumentException::class.java) {
            RegularBatchExport.freeze(id(200), changed, listOf(Selection(id(13), 1L, id(14), listOf(request(201)))))
        }
        assertThrows(IllegalArgumentException::class.java) {
            RegularBatchExport.freeze(id(100), catalog, listOf(Selection(id(11), 1L, id(12), listOf(request(101, "../x")))))
        }
    }

    @Test fun customDimensionsCannotBeFrozenWithTheLegacyBatchSettingsWire() {
        val catalog = imported(RegularCatalog.empty(), asset(10, "original"), 11, 12, EditDocument())
        val resized = request(201).copy(settings = ExportSettings(
            format = ImageExportFormat.PNG, customSize = ExportPixelSize(17, 13)
        ))
        val error = assertThrows(IllegalArgumentException::class.java) {
            RegularBatchExport.freeze(id(100), catalog, listOf(Selection(id(11), 1, id(12), listOf(resized))))
        }
        assertEquals("Batch export cannot preserve custom dimensions.", error.message)
    }

    @Test fun preparesAndRestoresOneHundredItemsWithTwoOutputsEach() {
        var catalog = RegularCatalog.empty()
        val inputs = ArrayList<Selection>()
        repeat(100) { index ->
            val base = 10 + index * 10
            val source = asset(base, "source-$index")
            catalog = imported(catalog, source, base + 1, base + 2,
                EditDocument(grade = Grade(exposure = index / 100f)))
            inputs += Selection(id(base + 1), 1, id(base + 2),
                listOf(request(base + 3, "Same name"), request(base + 4, "Same name", ImageExportFormat.WEBP_LOSSLESS)))
        }
        val job = RegularBatchExport.freeze(id(1), catalog, inputs)
        val encoded = wire(job)
        val opened = RegularBatchExportCodec.read(encoded.bytes.inputStream(), encoded.identity).job
        assertEquals(job.snapshot, opened.snapshot)
        assertEquals(100, opened.items.size)
        assertEquals(200, opened.items.flatMap { it.outputs }.map { it.plan.fileName }.toSet().size)
        assertEquals(EditDocument(grade = Grade(exposure = .99f)), opened.items.last().document())
        assertArrayEquals(encoded.bytes, wire(opened).bytes)
    }

    @Test fun interruptionNeverReissuesACompletedOrAmbiguousProviderWrite() {
        var job = job(3)
        val attemptA = attempt(1010, "a")
        val attemptB = attempt(1020, "b")
        job = accepted(job.stage(job.revision, id(201), stage(301)))
        job = accepted(job.stage(job.revision, id(202), stage(302)))
        reject(Rejection.STALE, job.beginCopy(job.revision - 1, id(201), attemptA))
        job = accepted(job.beginCopy(job.revision, id(201), attemptA))
        job = accepted(job.verify(job.revision, id(201), publication(attemptA)))
        job = accepted(job.beginCopy(job.revision, id(202), attemptB))

        // The process can stop after a provider close and before a verified receipt.
        val persisted = wire(job)
        val decoded = RegularBatchExportCodec.read(persisted.bytes.inputStream()).job
        job = accepted(decoded.recoverAfterInterruption(decoded.revision))
        assertEquals(Phase.VERIFIED, job.output(id(201))?.phase)
        assertEquals(publication(attemptA), job.output(id(201))?.publication)
        assertEquals(Phase.UNCERTAIN, job.output(id(202))?.phase)
        assertEquals(stage(302), job.output(id(202))?.stage)
        assertEquals(Phase.PLANNED, job.output(id(203))?.phase)
        reject(Rejection.WRONG_PHASE, job.beginCopy(job.revision, id(201), attempt(1030, "new-a")))
        reject(Rejection.WRONG_PHASE, job.beginCopy(job.revision, id(202), attempt(1031, "new-b")))
        reject(Rejection.EVIDENCE_MISMATCH, job.verify(job.revision, id(202),
            Publication(attemptB.id, attemptB.destination, Bytes("d".repeat(64), byteIdentity.length))))
        assertSame(job, accepted(job.recoverAfterInterruption(job.revision)))
        val reconciled = accepted(job.verify(job.revision, id(202), publication(attemptB)))
        assertEquals(Phase.VERIFIED, reconciled.output(id(202))?.phase)
        assertEquals(publication(attemptB), reconciled.output(id(202))?.publication)
        assertEquals(reconciled.snapshot, roundTrip(reconciled).snapshot)
    }

    @Test fun regenerationRequiresExactUnpublishedStageAndKeepsAuthoritativeReceipts() {
        var job = job(3)
        job = accepted(job.stage(job.revision, id(201), stage(301)))
        job = accepted(job.stage(job.revision, id(202), stage(302)))
        job = accepted(job.stage(job.revision, id(203), stage(303)))
        val verified = attempt(401, "verified")
        val uncertain = attempt(402, "unknown")
        job = accepted(job.beginCopy(job.revision, id(201), verified))
        job = accepted(job.verify(job.revision, id(201), publication(verified)))
        job = accepted(job.beginCopy(job.revision, id(202), uncertain))
        job = accepted(job.markUncertain(job.revision, id(202), uncertain.id))
        reject(Rejection.WRONG_PHASE, job.regenerateStage(job.revision, id(201), stage(301)))
        reject(Rejection.WRONG_PHASE, job.regenerateStage(job.revision, id(202), stage(302)))
        reject(Rejection.STALE, job.regenerateStage(job.revision - 1, id(203), stage(303)))
        reject(Rejection.EVIDENCE_MISMATCH, job.regenerateStage(job.revision, id(203), stage(313)))
        val canceled = accepted(job.cancel(job.revision))
        reject(Rejection.WRONG_PHASE, canceled.regenerateStage(canceled.revision, id(203), stage(303)))

        val reset = accepted(job.regenerateStage(job.revision, id(203), stage(303)))
        assertEquals(job.output(id(201)), reset.output(id(201)))
        assertEquals(job.output(id(202)), reset.output(id(202)))
        assertEquals(job.output(id(203))?.plan, reset.output(id(203))?.plan)
        assertEquals(Phase.PLANNED, reset.output(id(203))?.phase)
        assertNull(reset.output(id(203))?.stage)
        assertEquals(job.items.single().source, reset.items.single().source)
        assertEquals(job.items.single().recipe, reset.items.single().recipe)
        assertEquals(reset.snapshot, roundTrip(reset).snapshot)
    }

    @Test fun explicitFreshAttemptProtectsAllOriginalAndPreviouslyUsedDestinations() {
        var job = job(2)
        job = accepted(job.stage(job.revision, id(201), stage(301)))
        job = accepted(job.stage(job.revision, id(202), stage(302)))
        val first = attempt(1010, "answer")
        val aliasesOriginal = Attempt(id(1011), Destination(scope, "content://dest/items/original", "new-key"))
        reject(Rejection.UNSAFE_DESTINATION, job.beginCopy(job.revision, id(201), aliasesOriginal))
        val unrelatedFolder = attempt(1012, "misrouted", targetScope = "content://dest/tree/other")
        reject(Rejection.UNSAFE_DESTINATION, job.beginCopy(job.revision, id(201), unrelatedFolder))
        job = accepted(job.beginCopy(job.revision, id(201), first))
        job = accepted(job.markUncertain(job.revision, id(201), first.id))
        reject(Rejection.UNSAFE_DESTINATION, job.beginFreshCopy(job.revision, id(201), first.id,
            Attempt(id(1013), first.destination)))
        reject(Rejection.UNSAFE_DESTINATION, job.beginFreshCopy(job.revision, id(201), first.id,
            attempt(1014, "different-uri", objectKey = first.destination.objectKey)))
        reject(Rejection.UNSAFE_DESTINATION, job.beginCopy(job.revision, id(202),
            attempt(1015, "other-output", objectKey = first.destination.objectKey)))

        val fresh = attempt(1016, "fresh", targetScope = "content://dest/tree/explicit-new")
        reject(Rejection.WRONG_PHASE, job.beginFreshCopy(job.revision, id(201), id(99), fresh))
        job = accepted(job.beginFreshCopy(job.revision, id(201), first.id, fresh))
        assertEquals(listOf(first, fresh), job.output(id(201))?.attempts)
        reject(Rejection.EVIDENCE_MISMATCH, job.verify(job.revision, id(201), publication(first)))
        assertEquals(listOf(first, fresh), roundTrip(job).output(id(201))?.attempts)
        job = accepted(job.verify(job.revision, id(201), publication(fresh)))
        reject(Rejection.WRONG_PHASE, job.beginFreshCopy(job.revision, id(201), fresh.id, attempt(1020, "again")))
        assertEquals(publication(fresh), roundTrip(job).output(id(201))?.publication)
    }

    @Test fun storagePauseRetriesLegacyStoppedRowsInOneExactRevision() {
        var job = job(4)
        for (output in listOf(201, 202)) {
            job = accepted(job.failPreparation(job.revision, id(output), Failure.LOW_STORAGE))
        }
        val proven = attempt(1010, "already-proven")
        val unknown = attempt(1011, "unknown-write")
        job = accepted(job.stage(job.revision, id(203), stage(301)))
        job = accepted(job.beginCopy(job.revision, id(203), proven))
        job = accepted(job.verify(job.revision, id(203), publication(proven)))
        job = accepted(job.stage(job.revision, id(204), stage(302)))
        job = accepted(job.beginCopy(job.revision, id(204), unknown))
        job = accepted(job.markUncertain(job.revision, id(204), unknown.id))
        job = roundTrip(job)

        assertTrue(job.awaitingStorage)
        assertEquals(Failure.LOW_STORAGE, job.output(id(202))?.failure)
        reject(Rejection.STALE, job.retryStorage(job.revision - 1))
        val retried = accepted(job.retryStorage(job.revision))
        assertEquals(job.revision + 1, retried.revision)
        assertFalse(retried.awaitingStorage)
        for (output in listOf(201, 202)) {
            val before = requireNotNull(job.output(id(output)))
            assertEquals(before.copy(phase = Phase.PLANNED, failure = null), retried.output(id(output)))
        }
        assertEquals(job.output(id(203)), retried.output(id(203)))
        assertEquals(job.output(id(204)), retried.output(id(204)))
        reject(Rejection.WRONG_PHASE, retried.retryStorage(retried.revision))
        assertEquals(retried.snapshot, roundTrip(retried).snapshot)
    }

    @Test fun cancelSettlesAForegroundWriteAndResumeOnlyRestoresSafeWork() {
        var job = job(4)
        val active = attempt(1010, "active")
        job = accepted(job.stage(job.revision, id(201), stage(301)))
        job = accepted(job.stage(job.revision, id(202), stage(302)))
        job = accepted(job.beginCopy(job.revision, id(201), active))
        job = accepted(job.failPreparation(job.revision, id(203), Failure.LOW_STORAGE))
        assertEquals(Failure.LOW_STORAGE, job.output(id(203))?.failure)
        job = accepted(job.retryPreparation(job.revision, id(203)))
        job = accepted(job.failPreparation(job.revision, id(204), Failure.SOURCE_CHANGED))

        job = accepted(job.cancel(job.revision))
        assertEquals(JobStatus.CANCEL_REQUESTED, job.status)
        assertEquals(Phase.COPYING, job.output(id(201))?.phase)
        assertEquals(Phase.CANCELED, job.output(id(202))?.phase)
        assertEquals(stage(302), job.output(id(202))?.stage)
        assertEquals(Phase.CANCELED, job.output(id(203))?.phase)
        assertEquals(Phase.FAILED, job.output(id(204))?.phase)
        assertEquals(Failure.SOURCE_CHANGED, job.output(id(204))?.failure)
        reject(Rejection.WRONG_PHASE, job.resumeCanceled(job.revision))
        reject(Rejection.WRONG_PHASE, job.beginCopy(job.revision, id(202), attempt(1020, "later")))
        assertEquals(job.snapshot, roundTrip(job).snapshot)

        job = accepted(job.verify(job.revision, id(201), publication(active)))
        assertEquals(JobStatus.CANCELED, job.status)
        assertEquals(Phase.VERIFIED, job.output(id(201))?.phase)
        job = accepted(job.resumeCanceled(job.revision))
        assertEquals(JobStatus.ACTIVE, job.status)
        assertEquals(Phase.STAGED, job.output(id(202))?.phase)
        assertEquals(Phase.PLANNED, job.output(id(203))?.phase)
        assertEquals(Phase.FAILED, job.output(id(204))?.phase)
        assertEquals(Failure.SOURCE_CHANGED, job.output(id(204))?.failure)
        assertEquals(publication(active), job.output(id(201))?.publication)
        assertEquals(job.snapshot, roundTrip(job).snapshot)
        job = accepted(job.retryPreparation(job.revision, id(204)))
        assertEquals(Phase.PLANNED, job.output(id(204))?.phase)
    }

    @Test fun validatesWireChecksumEofCountsAndEverySnapshotGeneration() {
        val job = job(2)
        val first = wire(job)
        val stream = TrackingInput(first.bytes)
        assertEquals(job.snapshot, RegularBatchExportCodec.read(stream, first.identity).job.snapshot)
        assertFalse(stream.closed)
        assertEquals(first.bytes.size.toLong(), first.identity.byteLength)
        assertArrayEquals(byteArrayOf(0x47, 0x5a, 0x42, 0x4a, 0, 1), first.bytes.copyOf(6))
        val checkedBody = first.bytes.copyOf(first.bytes.size - 32)
        val sha = MessageDigest.getInstance("SHA-256").digest(checkedBody)
        assertArrayEquals(sha, first.bytes.takeLast(32).toByteArray())

        val next = accepted(job.stage(job.revision, id(201), stage(301)))
        assertThrows(RegularBatchExportCodec.Stale::class.java) {
            RegularBatchExportCodec.read(wire(next).bytes.inputStream(), first.identity)
        }
        val broken = first.bytes.copyOf().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }
        for (encoded in listOf(broken, first.bytes.copyOf(first.bytes.size - 1), first.bytes + 0.toByte())) {
            assertThrows(RegularBatchExportCodec.Malformed::class.java) {
                RegularBatchExportCodec.read(encoded.inputStream())
            }
        }
        val oversizeCount = DataInputStream(checkedBody.inputStream()).use { read ->
            assertEquals(30, read.skipBytes(30))
            repeat(2) {
                val size = read.readInt()
                assertEquals(size, read.skipBytes(size))
            }
            checkedBody.size - read.available()
        }
        ByteBuffer.wrap(checkedBody).putInt(oversizeCount, RegularBatchExport.MAX_ITEMS + 1)
        val sealedOversize = checkedBody + MessageDigest.getInstance("SHA-256").digest(checkedBody)
        assertThrows(RegularBatchExportCodec.Malformed::class.java) {
            RegularBatchExportCodec.read(sealedOversize.inputStream())
        }
        val fake = job.items.single().copy(outputs = job.items.single().outputs.map { it.copy(phase = Phase.VERIFIED) })
        assertThrows(IllegalArgumentException::class.java) {
            RegularBatchExport.adopt(job.snapshot.copy(items = listOf(fake)))
        }
    }

    @Test fun boundedAttemptsAndCancellationKeepThePriorReceipts() {
        var job = job(2)
        job = accepted(job.stage(job.revision, id(201), stage(301)))
        var currentAttempt = attempt(1010, "destination-0")
        job = accepted(job.beginCopy(job.revision, id(201), currentAttempt))
        repeat(RegularBatchExport.MAX_ATTEMPTS_PER_OUTPUT - 1) {
            job = accepted(job.markUncertain(job.revision, id(201), currentAttempt.id))
            val next = attempt(1011 + it, "destination-" + (it + 1))
            job = accepted(job.beginFreshCopy(job.revision, id(201), currentAttempt.id, next))
            currentAttempt = next
        }
        job = accepted(job.markUncertain(job.revision, id(201), currentAttempt.id))
        reject(Rejection.LIMIT, job.beginFreshCopy(job.revision, id(201), currentAttempt.id, attempt(2000, "beyond")))
        assertEquals(4, roundTrip(job).output(id(201))?.attempts?.size)
        val canceled = accepted(job.cancel(job.revision))
        assertEquals(Phase.UNCERTAIN, canceled.output(id(201))?.phase)
        assertEquals(job.output(id(201)), canceled.output(id(201)))

        var reads = 0
        val encoded = wire(job).bytes
        assertThrows(CancellationException::class.java) {
            RegularBatchExportCodec.read(encoded.inputStream(), checkActive = {
                if (++reads == 3) throw CancellationException("stop")
            })
        }
        val partial = ByteArrayOutputStream()
        var checkpoints = 0
        assertThrows(CancellationException::class.java) {
            RegularBatchExportCodec.write(job, partial) {
                if (++checkpoints == 3) throw CancellationException("stop")
            }
        }
        assertTrue(partial.size() in 1 until encoded.size)
        assertEquals(Phase.UNCERTAIN, job.output(id(201))?.phase)
    }

    private val scope = "content://dest/tree/batch"
    private val byteIdentity = Bytes("a".repeat(64), 128)

    private fun id(value: Int) = UUID(0L, value.toLong())
    private fun asset(identity: Int, name: String) =
        RegularCatalog.SourceAsset(id(identity), "content://dest/items/" + name, "b".repeat(64), 512)

    private fun imported(
        catalog: RegularCatalog, asset: RegularCatalog.SourceAsset, item: Int, revision: Int, recipe: EditDocument
    ) = (catalog.importOriginal(asset, id(item), id(revision), "Photo " + item, recipe)
        as RegularCatalog.Update.Accepted).catalog

    private fun request(output: Int, stem: String = "Edit", format: ImageExportFormat = ImageExportFormat.PNG) =
        Request(id(output), stem, scope, ExportSettings(format = format))

    private fun job(outputs: Int): RegularBatchExport {
        val catalog = imported(RegularCatalog.empty(), asset(10, "original"), 11, 12, EditDocument())
        return RegularBatchExport.freeze(id(100), catalog,
            listOf(Selection(id(11), 1, id(12), (1..outputs).map { request(200 + it) })))
    }

    private fun stage(stage: Int) = Stage(id(stage), byteIdentity)

    private fun attempt(
        attempt: Int,
        path: String,
        targetScope: String = scope,
        objectKey: String = "dest:" + path
    ) = Attempt(id(attempt), Destination(targetScope, "content://dest/document/" + path, objectKey))

    private fun publication(attempt: Attempt) = Publication(attempt.id, attempt.destination, byteIdentity)
    private fun accepted(update: Update): RegularBatchExport = (update as Update.Accepted).job
    private fun reject(expected: Rejection, update: Update) = assertEquals(Update.Rejected(expected), update)

    private data class Encoded(val bytes: ByteArray, val identity: RegularBatchExportCodec.Identity)

    private fun wire(job: RegularBatchExport): Encoded {
        val output = ByteArrayOutputStream()
        val identity = RegularBatchExportCodec.write(job, output)
        assertEquals(output.size().toLong(), identity.byteLength)
        return Encoded(output.toByteArray(), identity)
    }

    private fun roundTrip(job: RegularBatchExport): RegularBatchExport {
        val encoded = wire(job)
        return RegularBatchExportCodec.read(encoded.bytes.inputStream(), encoded.identity).job
    }

    private class TrackingInput(bytes: ByteArray) : ByteArrayInputStream(bytes) {
        var closed = false
            private set

        override fun close() {
            closed = true
            super.close()
        }
    }
}
