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
import java.text.Normalizer
import java.util.Locale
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
        val job = RegularBatchExport.freeze(id(100), catalog,
            listOf(Selection(id(11), 1, id(12), listOf(resized))))
        val encoded = wire(job)
        assertEquals(19, ByteBuffer.wrap(encoded.bytes).getShort(4).toInt())
        assertEquals(job.snapshot, roundTrip(job).snapshot)
        val downgraded = encoded.bytes.copyOf(encoded.bytes.size - 32).also { it[5] = 1 }
        val resealed = downgraded + MessageDigest.getInstance("SHA-256").digest(downgraded)
        assertThrows(RegularBatchExportCodec.Malformed::class.java) {
            RegularBatchExportCodec.read(resealed.inputStream())
        }
        val original = RegularBatchExport.freeze(id(100), catalog,
            listOf(Selection(id(11), 1, id(12), listOf(request(201)))))
        assertEquals(1, ByteBuffer.wrap(wire(original).bytes).getShort(4).toInt())

        val incomplete = stage(301)
        reject(Rejection.EVIDENCE_MISMATCH, job.stage(job.revision, id(201), incomplete))
        reject(Rejection.EVIDENCE_MISMATCH, job.stage(job.revision, id(201),
            incomplete.copy(pixelSize = RegularBatchExport.StagePixelSize(17, 14))))
        val completed = accepted(job.stage(job.revision, id(201),
            incomplete.copy(pixelSize = RegularBatchExport.StagePixelSize(17, 13))))
        assertEquals(completed.snapshot, roundTrip(completed).snapshot)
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

        val sharedRecipe = job.items.first().recipe
        val withSharedRecipe = job.items.toMutableList().apply {
            this[1] = this[1].copy(recipe = sharedRecipe)
        }
        val shared = RegularBatchExport.adopt(job.snapshot.copy(items = withSharedRecipe))
        assertEquals(List(2) { sharedRecipe }, shared.items.take(2).map { it.recipe })
        withSharedRecipe[2] = withSharedRecipe[2].copy(recipe = sharedRecipe + "\n")
        val invalid = assertThrows(IllegalArgumentException::class.java) {
            RegularBatchExport.adopt(job.snapshot.copy(items = withSharedRecipe))
        }
        assertEquals("Invalid or noncanonical frozen edit recipe.", invalid.message)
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

    @Test fun numberedNamesFreezeVisibleOrderAndBothFormatsWithoutChangingOrdinarySchema() {
        val sourceA = asset(10, "first")
        val sourceB = asset(20, "second")
        var catalog = imported(RegularCatalog.empty(), sourceA, 11, 12, EditDocument())
        val secondRecipe = EditDocument(grade = Grade(exposure = .5f))
        catalog = imported(catalog, sourceB, 21, 22, secondRecipe)
        val selections = listOf(
            Selection(id(21), 1, id(22), listOf(request(201), request(202, format = ImageExportFormat.JPEG))),
            Selection(id(11), 1, id(12), listOf(request(203), request(204, format = ImageExportFormat.JPEG)))
        )
        val standard = RegularBatchExport.freeze(id(100), catalog, selections)
        val numbered = requireNotNull(RegularBatchNumberedNames.fromInput("  Cafe\u0301 - Session  "))
        val planned = RegularBatchExport.freeze(id(100), catalog, selections, numbered)
        assertEquals("Café - Session", numbered.prefix)
        assertEquals(listOf("Café - Session-001.png", "Café - Session-001.jpg",
            "Café - Session-002.png", "Café - Session-002.jpg"), planned.items.flatMap { item ->
            item.outputs.map { it.plan.fileName }
        })
        assertEquals(listOf(sourceB, sourceA), planned.items.map { it.source })
        assertEquals(secondRecipe, planned.items.first().document())
        assertEquals(listOf(1, 2), listOf(wire(standard).bytes[5].toInt(), wire(planned).bytes[5].toInt()))
        assertEquals(standard.snapshot, roundTrip(standard).snapshot)
        assertEquals(planned.snapshot, roundTrip(planned).snapshot)
        val numberedPlan = planned.items[0].outputs[0].plan
        val numberedAlias = Normalizer.normalize(numberedPlan.fileName.uppercase(Locale.ROOT), Normalizer.Form.NFD)
        assertTrue(numberedPlan.matchesFileName(numberedAlias))
        assertFalse(numberedPlan.matchesFileName("Other-001.png"))
        val legacyPlan = standard.items[0].outputs[0].plan
        assertTrue(legacyPlan.matchesFileName(legacyPlan.fileName.uppercase(Locale.ROOT)))
        val withAccent = legacyPlan.copy(stem = "Café")
        assertFalse(withAccent.matchesFileName(Normalizer.normalize(withAccent.fileName, Normalizer.Form.NFD)))

        val stage = accepted(planned.stage(planned.revision, id(201), stage(300)))
        val targetAlias = Attempt(id(301), Destination(scope, sourceB.uri, "dest:source"))
        reject(Rejection.UNSAFE_DESTINATION, stage.beginCopy(stage.revision, id(201), targetAlias))
        assertEquals(stage.snapshot, roundTrip(stage).snapshot)
    }

    @Test fun numberedWireRejectsRenamedOrReorderedFrozenOutputsEvenWithValidChecksum() {
        val catalog = imported(RegularCatalog.empty(), asset(10, "one"), 11, 12, EditDocument())
        val names = requireNotNull(RegularBatchNumberedNames.fromInput("Trip"))
        val selections = listOf(Selection(id(11), 1, id(12), listOf(request(201))))
        val job = RegularBatchExport.freeze(id(100), catalog, selections, names)
        val exact = wire(job).bytes
        assertArrayEquals(exact, wire(roundTrip(job)).bytes)
        val body = exact.copyOf(exact.size - 32)
        val original = "Trip-001".encodeToByteArray()
        val at = body.indices.single { offset -> offset <= body.size - original.size &&
            original.indices.all { body[offset + it] == original[it] } }
        body[at + original.lastIndex] = '2'.code.toByte()
        val sealed = body + MessageDigest.getInstance("SHA-256").digest(body)
        assertThrows(RegularBatchExportCodec.Malformed::class.java) { RegularBatchExportCodec.read(sealed.inputStream()) }

        val duplicate = listOf(Selection(id(11), 1, id(12), listOf(request(201), request(202))))
        assertThrows(IllegalArgumentException::class.java) {
            RegularBatchExport.freeze(id(100), catalog, duplicate, names)
        }
    }

    @Test fun numberedPrefixUsesPortablePathBoundariesAndFinalCatalogueOrdinal() {
        for (invalid in listOf("", "  ", ".", ".hidden", "dot.", "../file", "a/b", "a\\b",
            "a\u202eb", "a\uDB40\uDC01b", "a\u0000b", "路".repeat(41))) {
            assertNull(RegularBatchNumberedNames.fromInput(invalid))
        }
        assertNull(RegularBatchNumberedNames.readCanonical("  Trip"))
        assertNull(RegularBatchNumberedNames.readCanonical("Cafe\u0301"))
        val names = requireNotNull(RegularBatchNumberedNames.fromInput("Vacación - 2026"))
        assertEquals("Vacación - 2026-100.png", names.fileName(100, ImageExportFormat.PNG))
        assertEquals("Vacación - 2026-128", names.stem(128))
        assertThrows(IllegalArgumentException::class.java) { names.stem(0) }
        assertThrows(IllegalArgumentException::class.java) { names.stem(129) }
    }

    @Test fun frozenJpegCreditUsesV4OnlyForAnExplicitJpegSelection() {
        val original = imported(RegularCatalog.empty(), asset(10, "credit"), 11, 12, EditDocument())
        val item = requireNotNull(original.item(id(11)))
        val credit = "Café & Studio 山"
        val catalog = (original.updateItem(item.id, item.version, item.metadata.copy(creditLine = credit))
            as RegularCatalog.Update.Accepted).catalog
        val current = requireNotNull(catalog.item(item.id))
        val jpeg = request(202, format = ImageExportFormat.JPEG)
        val png = request(201).copy(embedCatalogCredit = true)
        fun freeze(jpegRequest: Request) = RegularBatchExport.freeze(
            id(100), catalog, listOf(Selection(current.id, current.version, current.head.id, listOf(png, jpegRequest)))
        )
        val legacy = freeze(jpeg)
        assertEquals(1, wire(legacy).bytes[5].toInt())
        assertArrayEquals(wire(legacy).bytes, wire(roundTrip(legacy)).bytes)
        assertNull(legacy.output(id(202))?.plan?.jpegCreditLine)

        val job = freeze(jpeg.copy(embedCatalogCredit = true))
        assertNull(job.output(id(201))?.plan?.jpegCreditLine)
        assertEquals(credit, job.output(id(202))?.plan?.jpegCreditLine)
        val prepared = accepted(job.stage(job.revision, id(202), stage(301).copy(
            pixelSize = RegularBatchExport.StagePixelSize(5, 3)
        )))
        for (snapshot in listOf(job, prepared)) {
            val encoded = wire(snapshot).bytes
            assertEquals(4, encoded[5].toInt())
            assertEquals(snapshot.snapshot, roundTrip(snapshot).snapshot)
            assertArrayEquals(encoded, wire(roundTrip(snapshot)).bytes)
        }

        val bytes = wire(job).bytes
        val body = bytes.copyOf(bytes.size - 32)
        val utf8 = credit.toByteArray(Charsets.UTF_8)
        val offset = body.indices.single { start ->
            start <= body.size - utf8.size && utf8.indices.all { body[start + it] == utf8[it] }
        }
        body[offset] = 1
        val forged = body + MessageDigest.getInstance("SHA-256").digest(body)
        assertThrows(RegularBatchExportCodec.Malformed::class.java) {
            RegularBatchExportCodec.read(forged.inputStream())
        }
    }

    @Test fun jpegTitleWithAnEmptyCaptionRoundTripsWithoutChangingLegacyJournals() {
        val catalog = imported(RegularCatalog.empty(), asset(10, "title"), 11, 12, EditDocument())
        val item = requireNotNull(catalog.item(id(11)))
        val png = request(201).copy(embedCatalogTitleCaption = true)
        val jpeg = request(202, format = ImageExportFormat.JPEG)
        fun freeze(jpegRequest: Request) = RegularBatchExport.freeze(id(100), catalog, listOf(
            Selection(item.id, item.version, item.head.id, listOf(png, jpegRequest))
        ))
        val optedOut = freeze(jpeg)
        assertEquals(1, wire(optedOut).bytes[5].toInt())
        assertNull(optedOut.output(id(202))?.plan?.jpegTitleCaption)
        assertArrayEquals(wire(optedOut).bytes, wire(roundTrip(optedOut)).bytes)

        val chosen = freeze(jpeg.copy(embedCatalogTitleCaption = true,
            settings = jpeg.settings.copy(customSize = ExportPixelSize(17, 13))))
        assertEquals(22, wire(chosen).bytes[5].toInt())
        assertEquals(19, wire(chosen).bytes[6].toInt())
        assertNull(chosen.output(id(201))?.plan?.jpegTitleCaption)
        assertEquals(RegularCatalogXmp.TitleCaption(item.metadata.name, ""),
            chosen.output(id(202))?.plan?.jpegTitleCaption)
        assertEquals(chosen.snapshot, roundTrip(chosen).snapshot)
        assertArrayEquals(wire(chosen).bytes, wire(roundTrip(chosen)).bytes)
    }

    @Test fun stagedDimensionsAreCanonicalInV3WithoutChangingV1OrV2() {
        val catalog = imported(RegularCatalog.empty(), asset(10, "sizes"), 11, 12, EditDocument())
        val requests = listOf(
            request(201),
            Request(id(202), "Edit", scope, ExportSettings(ImageExportFormat.JPEG, SocialPreset.INSTAGRAM_SQUARE))
        )
        val selected = listOf(Selection(id(11), 1, id(12), requests))
        val numbering = requireNotNull(RegularBatchNumberedNames.fromInput("Sized"))
        for ((index, names) in listOf(null, numbering).withIndex()) {
            val job = RegularBatchExport.freeze(id(100), catalog, selected, names)
            val legacy = accepted(job.stage(job.revision, id(201), stage(300)))
            assertEquals(index + 1, wire(legacy).bytes[5].toInt())
            assertArrayEquals(wire(legacy).bytes, wire(roundTrip(legacy)).bytes)

            val size = RegularBatchExport.StagePixelSize(1080, 1080)
            val checked = stage(301).copy(pixelSize = size)
            reject(Rejection.EVIDENCE_MISMATCH, legacy.stage(legacy.revision, id(202),
                checked.copy(pixelSize = size.copy(width = 1079))))
            val prepared = accepted(legacy.stage(legacy.revision, id(202), checked))
            val attempt = attempt(310, "sized")
            val writing = accepted(prepared.beginCopy(prepared.revision, id(202), attempt))
            val verified = accepted(writing.verify(writing.revision, id(202), publication(attempt)))
            val exact = wire(verified).bytes
            assertEquals(3, exact[5].toInt())
            assertEquals(verified.snapshot, roundTrip(verified).snapshot)
            assertArrayEquals(exact, wire(roundTrip(verified)).bytes)
            assertNull(verified.output(id(201))?.stage?.pixelSize)
            assertEquals(size, verified.output(id(202))?.stage?.pixelSize)

            val body = exact.copyOf(exact.size - 32)
            val evidence = ByteBuffer.allocate(9).put(1.toByte()).putInt(1080).putInt(1080).array()
            val at = body.indices.single { offset -> offset <= body.size - evidence.size &&
                evidence.indices.all { body[offset + it] == evidence[it] } }
            ByteBuffer.wrap(body).putInt(at + 1, 1079)
            val resealed = body + MessageDigest.getInstance("SHA-256").digest(body)
            assertThrows(RegularBatchExportCodec.Malformed::class.java) {
                RegularBatchExportCodec.read(resealed.inputStream())
            }
        }
    }

    @Test fun mixedNativePng16FreezesBothInputProfilesAndOneIndependentOutputProfile() {
        val srgb = asset(10, "mixed-srgb").copy(png16Srgb = RegularCatalog.Png16Srgb(3, 2))
        val p3 = asset(20, "mixed-p3").copy(sha256 = "c".repeat(64), byteLength = 550,
            png16DisplayP3 = RegularCatalog.Png16DisplayP3(4, 5))
        val sources = listOf(srgb, p3)
        val bases = listOf(10, 20)
        val native = imported(imported(RegularCatalog.empty(), srgb, 11, 12, EditDocument()),
            p3, 21, 22, EditDocument(grade = Grade(exposure = -1f)))
        val catalog = imported(native, asset(30, "ordinary"), 31, 32, EditDocument())
        fun freeze(order: List<Int>, displayP3: Boolean): RegularBatchExport =
            RegularBatchExport.freeze(id(100), catalog, order.map { base ->
                val output = request(200 + base).copy(nativePng16 = true, displayP3Png = displayP3)
                Selection(id(base + 1), 1, id(base + 2), listOf(output))
            })

        for (displayP3 in listOf(false, true)) {
            for (order in listOf(bases, bases.reversed())) {
                val job = freeze(order, displayP3)
                assertEquals(order.map { sources[bases.indexOf(it)] }, job.items.map { it.source })
                assertTrue(job.items.all { item ->
                    item.outputs.single().plan.let { it.nativePng16 && it.displayP3Png == displayP3 }
                })
                val payload = wire(job)
                assertEquals(10, payload.bytes[5].toInt())
                val reopened = RegularBatchExportCodec.read(payload.bytes.inputStream(), payload.identity).job
                assertEquals(job.snapshot, reopened.snapshot)
                assertArrayEquals(payload.bytes, wire(reopened).bytes)
            }
            val srgbOnly = freeze(listOf(10), displayP3)
            val p3Only = freeze(listOf(20), displayP3)
            assertEquals(if (displayP3) 7 else 6, wire(srgbOnly).bytes[5].toInt())
            assertEquals(9, wire(p3Only).bytes[5].toInt())
            for (legacy in listOf(srgbOnly, p3Only)) {
                assertArrayEquals(wire(legacy).bytes, wire(roundTrip(legacy)).bytes)
            }
        }

        assertThrows(IllegalArgumentException::class.java) { freeze(listOf(10, 30), false) }
        val planned = freeze(bases, true)
        val staged = accepted(planned.stage(planned.revision, id(210),
            stage(301).copy(pixelSize = RegularBatchExport.StagePixelSize(3, 2))))
        val otherOriginal = Attempt(id(302), Destination(scope, p3.uri, "dest:other-original"))
        reject(Rejection.UNSAFE_DESTINATION, staged.beginCopy(staged.revision, id(210), otherOriginal))

        val encoded = wire(planned).bytes
        val body = encoded.copyOf(encoded.size - 32)
        val uri = p3.uri.toByteArray(Charsets.UTF_8)
        val uriStart = body.indices.single { offset -> offset <= body.size - uri.size &&
            uri.indices.all { body[offset + it] == uri[it] } }
        val profileOffset = uriStart + uri.size + 32 + Long.SIZE_BYTES
        assertEquals(1, body[profileOffset].toInt())
        for (invalid in byteArrayOf(0, 2)) {
            // Recompute the checksum so the reader rejects the profile declaration itself.
            body[profileOffset] = invalid
            val sealed = body + MessageDigest.getInstance("SHA-256").digest(body)
            assertThrows(RegularBatchExportCodec.Malformed::class.java) {
                RegularBatchExportCodec.read(sealed.inputStream())
            }
        }
    }

    @Test fun rawNativePngAndTiffModesRetainLegacyJournalsAndExactOutputProfiles() {
        val bayer = asset(10, "batch-bayer").copy(bayerDng = RegularCatalog.BayerDng(3, 2))
        val linear = asset(20, "batch-linear").copy(sha256 = "c".repeat(64),
            linearDng = RegularCatalog.LinearDng(4, 5))
        val capability = RegularRawCameraCapability.NIKON_D1H_UNCOMPRESSED_12
        val camera = asset(30, "batch-camera").copy(
            sha256 = capability.sampleSha256, byteLength = 4_082_468L, rawCamera = capability)
        val imported = imported(imported(imported(RegularCatalog.empty(),
            bayer, 11, 12, EditDocument()), linear, 21, 22, EditDocument()), camera, 31, 32, EditDocument())
        val item = requireNotNull(imported.item(id(11)))
        val metadata = item.metadata.copy(creditLine = "RAW credit", copyrightNotice = "RAW copyright")
        val catalog = (imported.updateItem(item.id, item.version, metadata) as RegularCatalog.Update.Accepted).catalog
        val srgb = PrecisionTiff16.ColorSpace.SRGB
        val p3 = PrecisionTiff16.ColorSpace.DISPLAY_P3
        fun png(base: Int, p3Output: Boolean) = request(100 + base).copy(nativePng16 = true, displayP3Png = p3Output)
        fun tiff(base: Int, profile: PrecisionTiff16.ColorSpace) =
            request(200 + base, format = ImageExportFormat.TIFF).copy(nativeTiff16Profile = profile)
        fun freeze(bases: List<Int>, outputs: (Int) -> List<Request>): RegularBatchExport {
            val selection = bases.map { base ->
                val current = requireNotNull(catalog.item(id(base + 1)))
                Selection(current.id, current.version, current.head.id, outputs(base))
            }
            return RegularBatchExport.freeze(id(100), catalog, selection)
        }
        fun roundTrip(job: RegularBatchExport, header: List<Int>): Encoded {
            val encoded = wire(job)
            assertEquals(header, encoded.bytes.drop(5).take(header.size).map { it.toInt() and 255 })
            val decoded = RegularBatchExportCodec.read(encoded.bytes.inputStream(), encoded.identity).job
            assertEquals(job.snapshot, decoded.snapshot)
            assertArrayEquals(encoded.bytes, wire(decoded).bytes)
            return encoded
        }

        roundTrip(freeze(listOf(10)) { listOf(png(it, false)) }, listOf(8))
        roundTrip(freeze(listOf(20)) { listOf(png(it, false)) }, listOf(17, 0))
        val all = listOf(10, 20, 30)
        roundTrip(freeze(all) { listOf(png(it, false)) }, listOf(18, 0))

        val p3Png = freeze(all) { listOf(png(it, true)) }
        val pngWire = roundTrip(p3Png, listOf(21, 0, 0))
        for ((offset, invalid) in listOf(5 to 18, 6 to 1, 6 to 2, 7 to 3)) {
            val body = pngWire.bytes.copyOf(pngWire.bytes.size - 32)
            body[offset] = invalid.toByte()
            val resealed = body + MessageDigest.getInstance("SHA-256").digest(body)
            assertThrows(RegularBatchExportCodec.Malformed::class.java) {
                RegularBatchExportCodec.read(resealed.inputStream())
            }
        }
        assertEquals(listOf(bayer, linear, camera), p3Png.items.map { it.source })

        for (profile in PrecisionTiff16.ColorSpace.entries) {
            roundTrip(freeze(all) { listOf(tiff(it, profile)) }, listOf(21, 0, 1))
            for (p3Output in listOf(false, true)) {
                val pair = freeze(all) { listOf(png(it, p3Output), tiff(it, profile)) }
                val staged = accepted(pair.stage(pair.revision, id(210),
                    stage(400).copy(pixelSize = RegularBatchExport.StagePixelSize(3, 2))))
                roundTrip(staged, listOf(21, 0, 2))
            }
        }
        val rightsAndSize = freeze(all) { base ->
            val resized = tiff(base, p3)
            listOf(png(base, false), resized.copy(
                settings = resized.settings.copy(customSize = ExportPixelSize(9, 12)),
                embedCatalogCredit = true, embedCatalogCopyright = true
            ))
        }
        roundTrip(rightsAndSize, listOf(20, 19, 21, 1, 2))
    }

    @Test fun nativeBatchTiff16JournalRetainsIndependentInputAndOutputProfiles() {
        val srgb = asset(10, "tiff-srgb").copy(png16Srgb = RegularCatalog.Png16Srgb(3, 2))
        val p3 = asset(20, "tiff-p3").copy(sha256 = "d".repeat(64), byteLength = 590,
            png16DisplayP3 = RegularCatalog.Png16DisplayP3(4, 5))
        val dng = asset(30, "tiff-dng").copy(bayerDng = RegularCatalog.BayerDng(3, 2))
        val catalog = imported(imported(imported(RegularCatalog.empty(), srgb, 11, 12, EditDocument()),
            p3, 21, 22, EditDocument(grade = Grade(exposure = -1f))), dng, 31, 32, EditDocument())
        fun select(base: Int, profile: PrecisionTiff16.ColorSpace): Selection {
            val output = request(200 + base, format = ImageExportFormat.TIFF).copy(nativeTiff16Profile = profile)
            return Selection(id(base + 1), 1, id(base + 2), listOf(output))
        }
        for (profile in PrecisionTiff16.ColorSpace.entries) {
            val planned = RegularBatchExport.freeze(id(100), catalog, listOf(select(20, profile), select(10, profile)))
            assertEquals(listOf(p3, srgb), planned.items.map { it.source })
            assertTrue(planned.items.all { item ->
                val plan = item.outputs.single().plan
                plan.nativePrecision && !plan.nativePng16 && !plan.displayP3Png &&
                    plan.nativeTiff16Profile == profile && plan.mime == "image/tiff"
            })
            reject(Rejection.EVIDENCE_MISMATCH, planned.stage(planned.revision, id(220), stage(300)))
            val staged = accepted(planned.stage(planned.revision, id(220),
                stage(300).copy(pixelSize = RegularBatchExport.StagePixelSize(4, 5))))
            for (snapshot in listOf(planned, staged)) {
                val encoded = wire(snapshot)
                val decoded = RegularBatchExportCodec.read(encoded.bytes.inputStream(), encoded.identity).job
                assertEquals(11, encoded.bytes[5].toInt())
                assertEquals(snapshot.snapshot, decoded.snapshot)
                assertArrayEquals(encoded.bytes, wire(decoded).bytes)
            }
        }
        val srgbTarget = PrecisionTiff16.ColorSpace.SRGB
        val p3Target = PrecisionTiff16.ColorSpace.DISPLAY_P3
        assertThrows(IllegalArgumentException::class.java) {
            RegularBatchExport.freeze(id(100), catalog, listOf(select(10, srgbTarget), select(20, p3Target)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            RegularBatchExport.freeze(id(100), catalog, listOf(select(30, srgbTarget), select(10, srgbTarget)))
        }
    }

    @Test fun pairedNativeBatchFreezesOnePngAndOneTiffPerSourceWithoutReinterpretingOlderWire() {
        val srgb = asset(10, "pair-srgb").copy(png16Srgb = RegularCatalog.Png16Srgb(3, 2))
        val p3 = asset(20, "pair-p3").copy(sha256 = "d".repeat(64), byteLength = 590,
            png16DisplayP3 = RegularCatalog.Png16DisplayP3(4, 5))
        val dng = asset(30, "pair-dng").copy(bayerDng = RegularCatalog.BayerDng(3, 2))
        val catalog = imported(imported(imported(RegularCatalog.empty(), srgb, 11, 12, EditDocument()),
            p3, 21, 22, EditDocument(grade = Grade(exposure = -1f))), dng, 31, 32, EditDocument())
        fun pair(base: Int, pngProfile: PrecisionTiff16.ColorSpace, tiffProfile: PrecisionTiff16.ColorSpace): Selection {
            val png = request(200 + base).copy(nativePng16 = true,
                displayP3Png = pngProfile == PrecisionTiff16.ColorSpace.DISPLAY_P3)
            val tiff = request(300 + base, format = ImageExportFormat.TIFF).copy(nativeTiff16Profile = tiffProfile)
            return Selection(id(base + 1), 1, id(base + 2), listOf(png, tiff))
        }
        for (pngProfile in PrecisionTiff16.ColorSpace.entries) {
            for (tiffProfile in PrecisionTiff16.ColorSpace.entries) {
                val srgbPair = pair(10, pngProfile, tiffProfile)
                val p3Pair = pair(20, pngProfile, tiffProfile)
                val job = RegularBatchExport.freeze(id(100), catalog, listOf(srgbPair, p3Pair))
                assertEquals(listOf(srgb, p3), job.items.map { it.source })
                for (item in job.items) {
                    val (png, tiff) = item.outputs.map { it.plan }
                    assertEquals("image/png", png.mime)
                    assertTrue(png.nativePng16)
                    assertEquals(pngProfile == PrecisionTiff16.ColorSpace.DISPLAY_P3, png.displayP3Png)
                    assertEquals("image/tiff", tiff.mime)
                    assertEquals(tiffProfile, tiff.nativeTiff16Profile)
                    assertFalse(tiff.displayP3Png)
                }
                val staged = accepted(job.stage(job.revision, id(310),
                    stage(400).copy(pixelSize = RegularBatchExport.StagePixelSize(3, 2))))
                val encoded = wire(staged)
                val expectedVersion = if (pngProfile == tiffProfile) 12 else 13
                assertEquals(expectedVersion, encoded.bytes[5].toInt())
                val decoded = RegularBatchExportCodec.read(encoded.bytes.inputStream(), encoded.identity).job
                assertEquals(staged.snapshot, decoded.snapshot)
                assertArrayEquals(encoded.bytes, wire(decoded).bytes)
                for (wrongVersion in (6..13).filter { it != expectedVersion }) {
                    val body = encoded.bytes.copyOf(encoded.bytes.size - 32)
                    body[5] = wrongVersion.toByte()
                    val resealed = body + MessageDigest.getInstance("SHA-256").digest(body)
                    assertThrows(RegularBatchExportCodec.Malformed::class.java) {
                        RegularBatchExportCodec.read(resealed.inputStream())
                    }
                }
            }
        }
        val srgbProfile = PrecisionTiff16.ColorSpace.SRGB
        val p3Profile = PrecisionTiff16.ColorSpace.DISPLAY_P3
        val srgbPair = pair(10, srgbProfile, srgbProfile)
        val p3Pair = pair(20, srgbProfile, p3Profile)
        assertThrows(IllegalArgumentException::class.java) {
            RegularBatchExport.freeze(id(100), catalog, listOf(srgbPair.copy(outputs = srgbPair.outputs.reversed())))
        }
        assertThrows(IllegalArgumentException::class.java) {
            RegularBatchExport.freeze(id(100), catalog, listOf(srgbPair, p3Pair.copy(outputs = p3Pair.outputs.take(1))))
        }
        assertThrows(IllegalArgumentException::class.java) {
            RegularBatchExport.freeze(id(100), catalog, listOf(pair(30, srgbProfile, srgbProfile), srgbPair))
        }
        assertThrows(IllegalArgumentException::class.java) {
            RegularBatchExport.freeze(id(100), catalog, listOf(srgbPair, p3Pair))
        }
        val anotherPng = request(310).copy(nativePng16 = true)
        assertThrows(IllegalArgumentException::class.java) {
            RegularBatchExport.freeze(id(100), catalog,
                listOf(srgbPair.copy(outputs = listOf(srgbPair.outputs[0], anotherPng))))
        }
    }

    @Test fun taggedTiffInputsKeepTheirProfilesAndOutputModeAcrossBatchJournalReopen() {
        val srgb = asset(10, "tiff-srgb").copy(tiff16 = RegularCatalog.Tiff16(3, 2, RegularWorkingProfile.SRGB))
        val p3 = asset(20, "tiff-p3").copy(sha256 = "d".repeat(64), byteLength = 590,
            tiff16 = RegularCatalog.Tiff16(4, 5, RegularWorkingProfile.DISPLAY_P3))
        val catalog = imported(imported(RegularCatalog.empty(), srgb, 11, 12, EditDocument()),
            p3, 21, 22, EditDocument(grade = Grade(exposure = -1f)))
        fun selection(base: Int, outputMode: Int): Selection {
            val png = request(200 + base).copy(nativePng16 = true, displayP3Png = true)
            val tiff = request(300 + base, format = ImageExportFormat.TIFF)
                .copy(nativeTiff16Profile = PrecisionTiff16.ColorSpace.SRGB)
            val outputs = when (outputMode) {
                0 -> listOf(png)
                1 -> listOf(tiff)
                else -> listOf(png, tiff)
            }
            return Selection(id(base + 1), 1, id(base + 2), outputs)
        }
        for (mode in 0..2) {
            val job = RegularBatchExport.freeze(id(100), catalog, listOf(selection(10, mode), selection(20, mode)))
            assertEquals(listOf(srgb, p3), job.items.map { it.source })
            val encoded = wire(job)
            assertEquals(14, encoded.bytes[5].toInt())
            assertEquals(mode, encoded.bytes[6].toInt())
            val decoded = RegularBatchExportCodec.read(encoded.bytes.inputStream(), encoded.identity).job
            assertEquals(job.snapshot, decoded.snapshot)
            assertArrayEquals(encoded.bytes, wire(decoded).bytes)
        }
    }

    @Test fun boundedEncodedHeaderUsesPngCrcAndJpegMarkerFrame() {
        val dimensions = com.greenezone.gzphotoeditor.ui.RegularBatchImageHeader
        val ihdr = ByteBuffer.allocate(17).put("IHDR".encodeToByteArray()).putInt(14).putInt(5)
            .put(byteArrayOf(8, 2, 0, 0, 0)).array()
        val crc = java.util.zip.CRC32().apply { update(ihdr) }.value.toInt()
        val png = ByteBuffer.allocate(33).put(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))
            .putInt(13).put(ihdr).putInt(crc).array()
        val size = RegularBatchExport.StagePixelSize(14, 5)
        assertEquals(size, dimensions.read(png.inputStream(), png.size.toLong(), ImageExportFormat.PNG))
        png[32] = (png[32].toInt() xor 1).toByte()
        assertThrows(java.io.IOException::class.java) {
            dimensions.read(png.inputStream(), png.size.toLong(), ImageExportFormat.PNG)
        }

        val jpeg = intArrayOf(0xff, 0xd8, 0xff, 0xe0, 0, 4, 74, 70, 0xff, 0xff, 0xc0, 0, 11, 8,
            0, 5, 0, 14, 1, 1, 0x11, 0).map { it.toByte() }.toByteArray()
        assertEquals(size, dimensions.read(jpeg.inputStream(), jpeg.size.toLong(), ImageExportFormat.JPEG))
        assertThrows(java.io.IOException::class.java) {
            dimensions.read(jpeg.inputStream(), jpeg.size.toLong() - 1, ImageExportFormat.JPEG)
        }
        jpeg[10] = 0xda.toByte()
        assertThrows(java.io.IOException::class.java) {
            dimensions.read(jpeg.inputStream(), jpeg.size.toLong(), ImageExportFormat.JPEG)
        }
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
