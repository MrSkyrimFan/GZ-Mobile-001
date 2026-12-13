package com.greenezone.gzphotoeditor.ui

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.greenezone.gzphotoeditor.editor.ExportPixelSize
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.GeometryMath
import com.greenezone.gzphotoeditor.editor.ExportSizing
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.isOrdinaryRegularBatchOutput
import com.greenezone.gzphotoeditor.editor.ImageExportWriter
import com.greenezone.gzphotoeditor.editor.ImagePipeline
import com.greenezone.gzphotoeditor.editor.regularStickerBitmaps
import com.greenezone.gzphotoeditor.editor.NativeWorkFiles
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.RegularBatchExport
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Attempt
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Bytes
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Failure
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.JobStatus
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Output
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.OutputPlan
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Phase
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Publication
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Stage
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.StagePixelSize
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Update
import com.greenezone.gzphotoeditor.editor.RegularBatchExportCodec
import com.greenezone.gzphotoeditor.editor.RegularBatchExportStore
import com.greenezone.gzphotoeditor.editor.RegularBatchNumberedNames
import com.greenezone.gzphotoeditor.editor.RegularBatchCatalogMetadataOptions
import com.greenezone.gzphotoeditor.editor.RegularCatalog
import com.greenezone.gzphotoeditor.editor.RegularCatalogStore
import com.greenezone.gzphotoeditor.editor.RegularDevelopSource
import com.greenezone.gzphotoeditor.editor.RegularDngSource
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.editor.SocialPreset
import com.greenezone.gzphotoeditor.editor.writeDevelopedDisplayP3Png
import com.greenezone.gzphotoeditor.editor.writeDevelopedPng
import com.greenezone.gzphotoeditor.editor.writeDevelopedTiff
import com.greenezone.gzphotoeditor.editor.nativeDeliverySize
import com.greenezone.gzphotoeditor.editor.RegularCatalogXmp
import com.greenezone.gzphotoeditor.editor.writeDevelopedNativeWithXmp
import com.greenezone.gzphotoeditor.editor.writeSizedNativeDelivery
import com.greenezone.gzphotoeditor.editor.RegularJpegMetadata
import com.greenezone.gzphotoeditor.editor.RegularJpegRights
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Sequential foreground processing. Durable journal state survives host or process loss. */
internal class RegularBatchRunner(
    private val context: Context,
    private val documents: RegularBatchDocuments = SafRegularBatchDocuments(context.contentResolver),
    private val availableStageBytes: (File) -> Long = { it.usableSpace }
) {
    data class State(
        val job: RegularBatchExport,
        val unresolvedCreations: Set<UUID>,
        val warning: String? = null,
        val skippableReservations: Map<UUID, UUID> = emptyMap()
    )

    val customDeliveryPixelLimit = minOf(ExportPixelSize.MAX_PIXELS, GeometryMath.safeExportPixels(
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).memoryClass
    ))

    suspend fun active(): State? = withContext(Dispatchers.IO) {
        val id = activeId() ?: return@withContext null
        val snapshot = read(store(id))
        snapshot.job?.let(::state)
    }

    suspend fun start(
        catalog: RegularCatalogStore,
        items: List<RegularCatalogItemTarget>,
        tree: Uri,
        format: ImageExportFormat
    ): State = start(catalog, items, tree, listOf(format))

    suspend fun start(
        catalog: RegularCatalogStore,
        items: List<RegularCatalogItemTarget>,
        tree: Uri,
        formats: List<ImageExportFormat>,
        numberedNames: RegularBatchNumberedNames? = null
    ): State = startWithSettings(catalog, items, tree, formats.map { ExportSettings(format = it) }, numberedNames)

    suspend fun startWithSettings(
        catalog: RegularCatalogStore,
        items: List<RegularCatalogItemTarget>,
        tree: Uri,
        settings: List<ExportSettings>,
        numberedNames: RegularBatchNumberedNames? = null,
        embedCatalogCredit: Boolean = false,
        displayP3Png: Boolean = false,
        nativePng16: Boolean = false,
        nativeTiff16Profile: PrecisionTiff16.ColorSpace? = null,
        embedCatalogCopyright: Boolean = false,
        nativeCreditFormats: Set<ImageExportFormat>? = null,
        nativeCopyrightFormats: Set<ImageExportFormat>? = null,
        embedCatalogTitleCaption: Boolean = false,
        nativeTitleCaptionFormats: Set<ImageExportFormat>? = null,
        ordinaryTiffCatalogOptions: RegularBatchCatalogMetadataOptions? = null,
        ordinaryPngCatalogOptions: RegularBatchCatalogMetadataOptions? = null
    ): State {
        require(items.size in 1..RegularBatchExport.MAX_ITEMS)
        require(settings.size in 1..2)
        val selectedSettings = settings.toList()
        val selectedFormats = selectedSettings.map { it.format }
        if (nativeTiff16Profile != null) {
            val expected = if (nativePng16) listOf(ImageExportFormat.PNG, ImageExportFormat.TIFF)
                else listOf(ImageExportFormat.TIFF)
            require(selectedFormats == expected && selectedSettings.all { RegularBatchExport.validNativeDelivery(it, it.format) }) {
                "Choose 16-bit TIFF or paired PNG and TIFF for compatible native Catalog photos."
            }
        } else {
            require(selectedFormats.distinct().size == selectedFormats.size &&
                selectedFormats.all { it.isOrdinaryRegularBatchOutput }) {
                "Choose one or two distinct supported batch formats."
            }
        }
        val nativePrecision = nativePng16 || nativeTiff16Profile != null
        val ordinaryMetadataOptions = mapOf(
            ImageExportFormat.TIFF to ordinaryTiffCatalogOptions,
            ImageExportFormat.PNG to ordinaryPngCatalogOptions
        ).filterValues { it?.hasSelection == true }
        require(ordinaryMetadataOptions.isEmpty() ||
            (!nativePrecision && selectedFormats.containsAll(ordinaryMetadataOptions.keys))) {
            "Catalog metadata requires a selected ordinary 8-bit PNG or TIFF output."
        }
        val creditFormats = nativeCreditFormats?.toSet()
        val copyrightFormats = nativeCopyrightFormats?.toSet()
        val titleCaptionFormats = nativeTitleCaptionFormats?.toSet()
        require((creditFormats == null || nativePrecision && selectedFormats.containsAll(creditFormats)) &&
            (copyrightFormats == null || nativePrecision && selectedFormats.containsAll(copyrightFormats)) &&
            (titleCaptionFormats == null || nativePrecision && selectedFormats.containsAll(titleCaptionFormats))) {
            "Catalog metadata choices must match the selected native outputs."
        }
        require(!embedCatalogCopyright || nativePrecision || ImageExportFormat.JPEG in selectedFormats) {
            "Catalog copyright can be embedded in JPEG and 16-bit outputs."
        }
        require(!embedCatalogTitleCaption || !nativePrecision && ImageExportFormat.JPEG in selectedFormats) {
            "Catalog title and caption require an ordinary JPEG output."
        }
        require(!displayP3Png || ImageExportFormat.PNG in selectedFormats) { "Display P3 batch output requires PNG." }
        require(selectedSettings.all { settings ->
            val explicit = settings.customSize
            settings.quality in 1..100 && (explicit == null ||
                (settings.preset == SocialPreset.ORIGINAL && explicit.pixels <= customDeliveryPixelLimit))
        }) {
            "Choose supported batch delivery options."
        }
        if (nativePng16 && nativeTiff16Profile == null) {
            require(selectedSettings.size == 1 &&
                RegularBatchExport.validNativeDelivery(selectedSettings.single(), ImageExportFormat.PNG)) {
                "Choose 16-bit PNG for native photos."
            }
        }
        val selectedItems = items.toList()
        return serialized {
            val previous = activeId()
            if (previous != null && read(store(previous)).job?.let { !complete(it) } == true) {
                throw IOException("Resume the existing batch before creating another.")
            }
            documents.persistScope(tree)
            val jobId = UUID.randomUUID()
            var frozen: RegularBatchExport? = null
            val receipt = catalog.withVerifiedSnapshot { latest ->
                val selections = selectedItems.map { target ->
                    val item = latest.catalog.item(target.itemId)
                    if (item == null || item.version != target.itemVersion || item.head.id != target.revisionId ||
                        item.sourceAssetId != target.sourceAssetId) {
                        throw IOException("A selected catalog item changed. Select it again before exporting.")
                    }
                    val stem = fileStem(item.metadata.name)
                    val requests = selectedSettings.map { options ->
                        val allowsRights = nativePrecision || options.format == ImageExportFormat.JPEG
                        RegularBatchExport.Request(
                            UUID.randomUUID(), stem, tree.toString(), options,
                            embedCatalogCredit = creditFormats?.contains(options.format)
                                ?: (embedCatalogCredit && allowsRights),
                            displayP3Png = displayP3Png && options.format == ImageExportFormat.PNG,
                            nativePng16 = nativePng16 && options.format == ImageExportFormat.PNG,
                            nativeTiff16Profile = nativeTiff16Profile.takeIf { options.format == ImageExportFormat.TIFF },
                            embedCatalogCopyright = copyrightFormats?.contains(options.format)
                                ?: (embedCatalogCopyright && allowsRights),
                            embedCatalogTitleCaption = titleCaptionFormats?.contains(options.format)
                                ?: (embedCatalogTitleCaption && options.format == ImageExportFormat.JPEG),
                            ordinaryCatalogOptions = ordinaryMetadataOptions[options.format]
                        )
                    }
                    RegularBatchExport.Selection(item.id, item.version, item.head.id, requests)
                }
                frozen = RegularBatchExport.freeze(jobId, latest.catalog, selections, numberedNames)
            }
            val job = frozen.takeIf { receipt is RegularCatalogStore.Result.Ok }
                ?: throw IOException("The selected catalog revisions could not be verified.")
            // Store the pointer first. If creation is interrupted before publication, no provider work
            // exists for its empty journal, and the next start may replace that pointer safely.
            setActive(jobId)
            val saved = committed(store(jobId), null, job)
            state(requireNotNull(saved.job))
        }
    }

    suspend fun run(jobId: UUID, onUpdate: suspend (State) -> Unit): State =
        runOutputs(jobId, null, onUpdate)

    suspend fun runOutput(jobId: UUID, outputId: UUID, onUpdate: suspend (State) -> Unit): State =
        runOutputs(jobId, outputId, onUpdate)

    private suspend fun runOutputs(jobId: UUID, outputId: UUID?, onUpdate: suspend (State) -> Unit): State = serialized {
        val store = store(jobId)
        val opened = read(store)
        val head = requireNotNull(opened.job)
        if (outputId != null) {
            val output = head.output(outputId)
            if (head.status != JobStatus.ACTIVE ||
                (output?.phase != Phase.PLANNED && output?.phase != Phase.STAGED)) {
                throw IOException("This output is no longer waiting to resume.")
            }
        }
        if (head.items.any { item -> item.outputs.any { it.phase == Phase.COPYING } }) {
            val recovered = store.recoverInterrupted(requireNotNull(opened.identity))
            val unambiguous = when (recovered) {
                is RegularBatchExportStore.Result.Ok -> recovered.snapshot
                is RegularBatchExportStore.Result.Failed -> read(store)
            }
            if (unambiguous.job?.items?.any { item -> item.outputs.any { it.phase == Phase.COPYING } } != false) {
                throw IOException("The interrupted write could not be reconciled with the batch journal.")
            }
        }
        val files = stages(jobId)
        val settled = requireNotNull(read(store).job)
        files.cleanupUnreferenced(settled)
        if (settled.awaitingStorage) return@serialized state(settled)
        var warning: String? = null
        for (item in head.items) for (planned in item.outputs) {
            if (outputId != null && outputId != planned.plan.id) continue
            currentCoroutineContext().ensureActive()
            val current = requireNotNull(read(store).job)
            if (current.status != JobStatus.ACTIVE) return@serialized state(current)
            val output = requireNotNull(current.output(planned.plan.id))
            if (output.phase == Phase.PLANNED && !files.unconfirmedReservation(output)) {
                prepare(store, files, item, output)
            }
            val ready = requireNotNull(read(store).job?.output(planned.plan.id))
            if (ready.phase == Phase.STAGED && !files.unconfirmedReservation(ready)) {
                try {
                    publishOrRegenerate(store, files, item, ready)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    warning = error.message ?: "A batch output could not be published."
                }
            }
            val finishedOutput = requireNotNull(read(store).job)
            if (finishedOutput.awaitingStorage) return@serialized state(finishedOutput)
            onUpdate(state(finishedOutput).copy(warning = warning))
        }
        state(requireNotNull(read(store).job)).copy(warning = warning)
    }

    suspend fun cancel(jobId: UUID): State = withContext(Dispatchers.IO) {
        state(change(store(jobId)) { it.cancel(it.revision) })
    }

    suspend fun resumeCanceled(jobId: UUID): State = serialized {
        state(change(store(jobId)) { it.resumeCanceled(it.revision) })
    }

    suspend fun retryStorage(jobId: UUID): State = serialized {
        state(change(store(jobId)) { it.retryStorage(it.revision) })
    }

    suspend fun retryPreparation(jobId: UUID, outputId: UUID): State = serialized {
        state(change(store(jobId)) { it.retryPreparation(it.revision, outputId) })
    }

    suspend fun skipFailedPreparation(jobId: UUID, revision: Long, outputId: UUID): State = serialized {
        if (activeId() != jobId) throw IOException("This batch is no longer active.")
        val store = store(jobId)
        val opened = read(store)
        val job = requireNotNull(opened.job)
        val output = job.output(outputId)?.takeIf { it.canSkipFailedPreparation }
            ?: throw IOException("This output no longer has a preparation failure you can skip.")
        if (job.revision != revision || job.status != JobStatus.ACTIVE) {
            throw IOException("The batch changed. Review this output before skipping it.")
        }
        if (stages(jobId).unconfirmedReservation(output)) {
            throw IOException("Destination setup remains unconfirmed for this output.")
        }
        val skipped = job.skipFailedPreparation(revision, outputId) as? Update.Accepted
            ?: throw IOException("The batch changed. Review this output before skipping it.")
        state(requireNotNull(committed(store, requireNotNull(opened.identity), skipped.job).job))
    }

    suspend fun skipUnconfirmedDestination(jobId: UUID, revision: Long, outputId: UUID, reservationId: UUID): State =
        serialized {
            if (activeId() != jobId) throw IOException("This batch is no longer active.")
            val store = store(jobId)
            val opened = read(store)
            val job = requireNotNull(opened.job)
            val skipped = job.skipUnconfirmedDestination(revision, outputId, reservationId) as? Update.Accepted
                ?: throw IOException("The batch changed. Review this output before skipping it.")
            val output = requireNotNull(job.output(outputId))
            if (stages(jobId).unresolvedReservation(output)?.attemptId != reservationId) {
                throw IOException("Destination setup changed. Review this output before skipping it.")
            }
            state(requireNotNull(committed(store, requireNotNull(opened.identity), skipped.job).job))
        }

    /** Reconciliation reads the exact displayed target without opening it for writing. */
    suspend fun reconcile(jobId: UUID, revision: Long, outputId: UUID, attemptId: UUID): State = serialized {
        if (activeId() != jobId) throw IOException("This batch is no longer active.")
        val store = store(jobId)
        val opened = read(store)
        val current = requireNotNull(opened.job)
        if (current.revision != revision) throw IOException("The batch changed. Review this output before verifying.")
        val output = current.output(outputId)?.takeIf { it.phase == Phase.UNCERTAIN }
            ?: throw IOException("This output has no uncertain write to verify.")
        val attempt = output.currentAttempt?.takeIf { it.id == attemptId }
            ?: throw IOException("The batch changed. Review this output before verifying.")
        val stage = requireNotNull(output.stage)
        val job = currentCoroutineContext()
        fun measure(input: InputStream): Bytes {
            if (stage.pixelSize == null) return digest(input, stage.bytes.length) { job.ensureActive() }
            if (output.plan.settings.format == ImageExportFormat.PDF) {
                // PdfRenderer needs a seekable descriptor. Open only byte-identical provider output.
                val scratch = File.createTempFile("batch-pdf-readback-", ".pdf", context.cacheDir)
                try {
                    val observed = scratch.outputStream().use { copy ->
                        digest(input, stage.bytes.length, copyTo = copy) { job.ensureActive() }
                    }
                    if (observed == stage.bytes) {
                        scratch.inputStream().use { stage.verifyDimensions(it, output.plan) }
                    }
                    return observed
                } finally {
                    scratch.delete()
                }
            }
            val checked = input.buffered(RegularBatchImageHeader.MAX_HEADER_BYTES)
            checked.mark(RegularBatchImageHeader.MAX_HEADER_BYTES)
            stage.verifyDimensions(checked, output.plan)
            checked.reset()
            return digest(checked, stage.bytes.length) { job.ensureActive() }
        }
        val measured = if (output.plan.nativePrecision) {
            val source = current.items.single { item -> item.outputs.any { it.plan.id == outputId } }.source
            withVerifiedNativeOriginal(source, { job.ensureActive() }) { original ->
                val originals = nativeOriginalIdentities(current, source, original) { job.ensureActive() }
                documents.readNativeDelivery(attempt.destination, originals).use(::measure)
            }
        } else documents.read(attempt.destination).use(::measure)
        if (measured != stage.bytes) throw IOException("The destination could not be verified. It was left untouched.")
        val verified = current.verify(revision, outputId, Publication(attempt.id, attempt.destination, measured))
            as? Update.Accepted ?: throw IOException("The batch changed. Review this output before verifying.")
        val saved = committed(store, requireNotNull(opened.identity), verified.job)
        stages(jobId).removeStage(stage)
        state(requireNotNull(saved.job))
    }

    suspend fun redirectStaged(jobId: UUID, revision: Long, outputId: UUID, tree: Uri): State = serialized {
        if (activeId() != jobId) throw IOException("This batch is no longer active.")
        val store = store(jobId)
        val opened = read(store)
        val job = requireNotNull(opened.job)
        val output = job.output(outputId)?.takeIf { it.canRedirectStage }
            ?: throw IOException("This staged output changed. Choose its folder again.")
        if (job.revision != revision || job.status != JobStatus.ACTIVE || job.awaitingStorage) {
            throw IOException("This staged output changed. Choose its folder again.")
        }
        if (output.plan.scopeUri == tree.toString()) throw IOException("Choose a different folder for this output.")
        val files = stages(jobId)
        if (files.unconfirmedReservation(output)) throw IOException("Destination setup remains unconfirmed for this output.")
        val redirect = job.redirectStaged(revision, outputId, tree.toString()) as? Update.Accepted
            ?: throw IOException("This folder cannot be used for the staged output.")
        val identity = requireNotNull(opened.identity)
        val authorization = store.withCurrentSnapshot(identity) { documents.persistScope(tree) }
        if (authorization is RegularBatchExportStore.Result.Failed) {
            throw IOException("The batch changed before the folder could be authorized.")
        }
        val moved = requireNotNull(committed(store, identity, redirect.job).job)
        val item = moved.items.single { row -> row.outputs.any { it.plan.id == outputId } }
        publishOrRegenerate(store, files, item, requireNotNull(moved.output(outputId)))
        state(requireNotNull(read(store).job))
    }

    suspend fun renameStaged(jobId: UUID, revision: Long, outputId: UUID, basename: String): State = serialized {
        if (activeId() != jobId) throw IOException("This batch is no longer active.")
        val store = store(jobId)
        val opened = read(store)
        val job = requireNotNull(opened.job)
        val output = job.output(outputId)?.takeIf { it.canRedirectStage }
            ?: throw IOException("This staged output changed. Choose its name again.")
        if (job.revision != revision || job.status != JobStatus.ACTIVE || job.awaitingStorage) {
            throw IOException("This staged output changed. Choose its name again.")
        }
        val files = stages(jobId)
        if (files.unconfirmedReservation(output)) throw IOException("Destination setup remains unconfirmed for this output.")
        val name = RegularBatchNumberedNames.fromInput(basename)?.prefix
            ?: throw IOException("Enter a valid filename before the extension.")
        val rename = job.renameStaged(revision, outputId, name) as? Update.Accepted
            ?: throw IOException("Choose a different name that no output in this folder uses.")
        val renamed = requireNotNull(rename.job.output(outputId))
        val item = job.items.single { row -> row.outputs.any { it.plan.id == outputId } }
        val identity = requireNotNull(opened.identity)
        publish(store, files, item.source, renamed, renamed.plan, null) {
            documents.requireAvailableName(renamed.plan)
            if (activeId() != jobId) throw IOException("This batch is no longer active.")
            if (files.unconfirmedReservation(output)) {
                throw IOException("Destination setup remains unconfirmed for this output.")
            }
            committed(store, identity, rename.job)
        }
        state(requireNotNull(read(store).job))
    }

    suspend fun retryUncertain(
        jobId: UUID,
        outputId: UUID,
        attemptId: UUID,
        tree: Uri,
        expectedRevision: Long? = null,
        expectedStatus: JobStatus = JobStatus.ACTIVE
    ): State = serialized {
        if (activeId() != jobId) throw IOException("This batch is no longer active.")
        val store = store(jobId)
        val opened = read(store)
        val job = opened.job?.takeIf {
            it.status == expectedStatus && (expectedRevision == null || it.revision == expectedRevision) &&
                (it.status == JobStatus.ACTIVE || (it.status == JobStatus.CANCELED && expectedRevision != null))
        } ?: throw IOException(if (expectedRevision == null) "This batch is no longer active." else STALE_RETRY)
        val output = job.output(outputId) ?: throw IOException("The selected uncertain output changed.")
        val uncertain = output.currentAttempt?.takeIf { output.phase == Phase.UNCERTAIN && it.id == attemptId }
            ?: throw IOException("The selected uncertain output changed.")
        val scopeUri = tree.toString()
        if (uncertain.destination.scopeUri == scopeUri) throw IOException("Choose a different folder for this retry.")
        val files = stages(jobId)
        if (output.attempts.size >= RegularBatchExport.MAX_ATTEMPTS_PER_OUTPUT) {
            throw IOException("This output has reached its recorded attempt limit.")
        }
        if (files.unconfirmedReservation(output)) throw IOException("Destination setup remains unconfirmed for this output.")

        val retrySnapshot = requireNotNull(opened.identity)
        val authorization = store.withCurrentSnapshot(retrySnapshot) {
            documents.persistScope(tree)
        }
        if (authorization is RegularBatchExportStore.Result.Failed) {
            throw IOException(STALE_RETRY)
        }
        val source = job.items.single { item -> item.outputs.any { it.plan.id == outputId } }.source
        publish(store, files, source, output, output.plan.copy(scopeUri = scopeUri), attemptId, retrySnapshot)
        state(requireNotNull(read(store).job))
    }

    private suspend fun prepare(
        store: RegularBatchExportStore, files: StageFiles, item: RegularBatchExport.FrozenItem, output: Output
    ) {
        val stage = try {
            encodeStage(files, item, output)
        } catch (error: BatchPreparationFailure) {
            change(store, allowCanceled = true) { it.failPreparation(it.revision, output.plan.id, error.failure) }
            return
        }
        val saved = change(store, allowCanceled = true) { it.stage(it.revision, output.plan.id, stage) }
        if (saved.output(output.plan.id)?.stage != stage) files.removeStage(stage)
    }

    private suspend fun encodeStage(
        files: StageFiles, item: RegularBatchExport.FrozenItem, output: Output
    ): Stage {
        val explicit = output.plan.settings.customSize
        if (explicit != null && explicit.pixels > customDeliveryPixelLimit) {
            throw BatchPreparationFailure(Failure.ENCODE_FAILED)
        }
        if (output.plan.nativePrecision) return encodeNativeStage(files, item, output)
        val coroutine = currentCoroutineContext()
        val expected = item.source
        val media = try {
            files.requireStageSpace()
            readCatalogMedia(context, Uri.parse(expected.uri), CatalogMediaIdentity(expected.sha256, expected.byteLength),
                ImagePipeline.EXPORT_MAX_EDGE, 12_000_000L)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val failure = when {
                error is StageStorageLimit || error.isStorageExhausted() -> Failure.LOW_STORAGE
                error.message == "The catalog source has changed." -> Failure.SOURCE_CHANGED
                else -> Failure.SOURCE_UNAVAILABLE
            }
            throw BatchPreparationFailure(failure, error)
        } catch (error: OutOfMemoryError) {
            throw BatchPreparationFailure(Failure.ENCODE_FAILED, error)
        }
        var rendered: android.graphics.Bitmap? = null
        var sized: android.graphics.Bitmap? = null
        return try {
            if (media.dimensions != (media.bitmap.width to media.bitmap.height)) {
                throw IOException("This photo exceeds the supported original-size batch bounds.")
            }
            val image = ImagePipeline.renderWithStickers(media.bitmap, item.document(), regularStickerBitmaps(context)) {
                coroutine.ensureActive()
            }
            rendered = image
            val laidOut = ExportSizing.layout(image, output.plan.settings)
            sized = laidOut
            val (width, height) = ImageExportWriter.outputDimensions(laidOut, output.plan.settings)
            val expectedSize = StagePixelSize(width, height)
            files.createStage(output.plan, { expectedSize }, { coroutine.ensureActive() }) { stream ->
                val credit = output.plan.jpegCreditLine
                val copyright = output.plan.jpegCopyrightNotice
                val catalogText = output.plan.jpegTitleCaption
                val ordinaryMetadata = output.plan.ordinaryCatalogMetadata
                if (ordinaryMetadata != null && output.plan.settings.format == ImageExportFormat.TIFF) {
                    ImageExportWriter.writeTiffWithCatalogMetadata(laidOut, stream, ordinaryMetadata)
                } else if (output.plan.displayP3Png || ordinaryMetadata != null) {
                    val xmpPacket = ordinaryMetadata?.let {
                        RegularCatalogXmp.writeJpegExportMetadata(it.rights, it.titleCaption)
                    }
                    val readRow: (Int, IntArray) -> Unit = { y, row ->
                        laidOut.getPixels(row, 0, laidOut.width, 0, y, laidOut.width, 1)
                    }
                    if (output.plan.displayP3Png) {
                        PrecisionPng16.writeDisplayP3Sdr8(laidOut.width, laidOut.height, stream, laidOut.hasAlpha(),
                            { coroutine.ensureActive() }, xmpPacket, readRow)
                    } else {
                        PrecisionPng16.writeSrgbSdr8(laidOut.width, laidOut.height, stream, laidOut.hasAlpha(),
                            requireNotNull(xmpPacket), { coroutine.ensureActive() }, readRow)
                    }
                    true
                } else if (credit == null && copyright == null && catalogText == null) {
                    ImageExportWriter.write(laidOut, output.plan.settings, stream)
                } else {
                    val selection = if (credit == null && copyright == null) null else RegularJpegMetadata.Selection(
                        RegularJpegMetadata.Source(expected.sha256, expected.byteLength),
                        emptyMap(), RegularJpegRights(creditLine = credit, copyrightNotice = copyright)
                    )
                    RegularJpegMetadata.writeStaged(
                        context.cacheDir, laidOut, output.plan.settings, selection,
                        openDestination = { stream }, catalogText = catalogText
                    ) { coroutine.ensureActive() }
                    true
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: StageStorageLimit) {
            throw BatchPreparationFailure(Failure.LOW_STORAGE, error)
        } catch (error: Exception) {
            val failure = if (error.isStorageExhausted()) Failure.LOW_STORAGE else Failure.ENCODE_FAILED
            throw BatchPreparationFailure(failure, error)
        } catch (error: OutOfMemoryError) {
            throw BatchPreparationFailure(Failure.ENCODE_FAILED, error)
        } finally {
            sized?.takeUnless { it === rendered || it === media.bitmap }?.recycle()
            rendered?.takeUnless { it === media.bitmap }?.recycle()
            media.bitmap.recycle()
        }
    }

    private suspend fun encodeNativeStage(
        files: StageFiles, item: RegularBatchExport.FrozenItem, output: Output
    ): Stage {
        val active = currentCoroutineContext()
        return try {
            files.requireStageSpace()
            val input = context.contentResolver.openInputStream(Uri.parse(item.source.uri))
                ?: throw java.io.FileNotFoundException("The native Catalog source is unavailable.")
            val source = input.use { item.source.openPrecision(it) { active.ensureActive() } }
            var writtenSize: StagePixelSize? = null
            files.createStage(output.plan, { requireNotNull(writtenSize) }, { active.ensureActive() }) { destination ->
                val recipe = item.document()
                val tiffProfile = output.plan.nativeTiff16Profile
                val colorSpace = tiffProfile ?: if (output.plan.displayP3Png) PrecisionTiff16.ColorSpace.DISPLAY_P3
                    else PrecisionTiff16.ColorSpace.SRGB
                val rights = output.plan.nativeRights
                val catalogText = output.plan.nativeTitleCaption
                val xmpPacket = if (rights == null && catalogText == null) null
                    else RegularCatalogXmp.writeJpegExportMetadata(rights, catalogText)
                writtenSize = if (output.plan.settings.nativeDeliverySize() != null) {
                    val size = source.writeSizedNativeDelivery(destination, output.plan.settings, colorSpace,
                        recipe, context.cacheDir, xmpPacket) { active.ensureActive() }
                    StagePixelSize(size.width, size.height)
                } else if (xmpPacket != null) {
                    val size = source.writeDevelopedNativeWithXmp(destination, output.plan.settings.format,
                        colorSpace, recipe, context.cacheDir, xmpPacket) { active.ensureActive() }
                    StagePixelSize(size.width, size.height)
                } else if (tiffProfile != null) {
                    val info = source.writeDevelopedTiff(destination, tiffProfile, recipe, context.cacheDir) {
                        active.ensureActive()
                    }
                    StagePixelSize(info.width, info.height)
                } else {
                    val info = if (output.plan.displayP3Png) {
                        source.writeDevelopedDisplayP3Png(destination, recipe, context.cacheDir) { active.ensureActive() }
                    } else {
                        source.writeDevelopedPng(destination, recipe, context.cacheDir) { active.ensureActive() }
                    }
                    StagePixelSize(info.width, info.height)
                }
                true
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val failure = when {
                error is StageStorageLimit || error.isStorageExhausted() -> Failure.LOW_STORAGE
                error is RegularPrecisionSource.SourceChanged || error is RegularDngSource.SourceChanged -> Failure.SOURCE_CHANGED
                error is java.io.FileNotFoundException || error is SecurityException -> Failure.SOURCE_UNAVAILABLE
                else -> Failure.ENCODE_FAILED
            }
            throw BatchPreparationFailure(failure, error)
        } catch (error: OutOfMemoryError) {
            throw BatchPreparationFailure(Failure.ENCODE_FAILED, error)
        }
    }

    private suspend fun restoreRenamedStage(
        store: RegularBatchExportStore, files: StageFiles, item: RegularBatchExport.FrozenItem, output: Output
    ) {
        val opened = read(store)
        val job = requireNotNull(opened.job)
        if (job.status != JobStatus.ACTIVE || job.output(output.plan.id) != output ||
            !output.canRedirectStage || files.unconfirmedReservation(output)) {
            throw IOException("This staged output changed before its bytes could be restored.")
        }
        val original = requireNotNull(output.stage)
        val rebuilt = try {
            encodeStage(files, item, output)
        } catch (error: BatchPreparationFailure) {
            throw IOException(EXACT_STAGE_REFUSAL, error)
        }
        try {
            if (rebuilt.bytes != original.bytes || rebuilt.pixelSize != original.pixelSize) {
                throw IOException(EXACT_STAGE_REFUSAL)
            }
            val result = store.withCurrentSnapshot(requireNotNull(opened.identity)) {
                if (activeId() != job.jobId || files.unconfirmedReservation(output)) {
                    throw IOException("This staged output changed before its bytes could be restored.")
                }
                files.restoreStage(original, rebuilt)
            }
            if (result is RegularBatchExportStore.Result.Failed) {
                throw IOException("This staged output changed before its bytes could be restored.")
            }
        } finally {
            files.removeStage(rebuilt)
        }
    }

    private suspend fun publishOrRegenerate(
        store: RegularBatchExportStore, files: StageFiles, item: RegularBatchExport.FrozenItem, output: Output
    ) {
        try {
            publish(store, files, item.source, output, output.plan, null)
            return
        } catch (lost: BatchStageUnavailable) {
            if (output.attempts.isNotEmpty() || files.unconfirmedReservation(output)) throw lost
        }
        if (output.plan.basenameOverride != null) {
            restoreRenamedStage(store, files, item, output)
            publish(store, files, item.source, output, output.plan, null)
            return
        }

        val previous = requireNotNull(output.stage)
        val reset = change(store, allowCanceled = true) {
            it.regenerateStage(it.revision, output.plan.id, previous)
        }
        val planned = requireNotNull(reset.output(output.plan.id))
        if (planned.phase != Phase.PLANNED) return
        files.removeStage(previous)
        if (files.unconfirmedReservation(planned)) return

        prepare(store, files, item, planned)
        val next = requireNotNull(read(store).job?.output(output.plan.id))
        if (next.phase == Phase.STAGED && !files.unconfirmedReservation(next)) {
            publish(store, files, item.source, next, next.plan, null)
        }
    }

    private suspend fun publish(
        store: RegularBatchExportStore,
        files: StageFiles,
        source: RegularCatalog.SourceAsset,
        output: Output,
        plan: RegularBatchExport.OutputPlan,
        uncertainAttempt: UUID?,
        retrySnapshot: RegularBatchExportCodec.Identity? = null,
        beforeDestination: (suspend () -> Unit)? = null
    ) {
        val stage = requireNotNull(output.stage)
        val attemptId = UUID.randomUUID()
        val active = currentCoroutineContext()
        files.openVerified(stage, plan) { active.ensureActive() }.use { input ->
            active.ensureActive()
            withContext(NonCancellable) {
                beforeDestination?.invoke()
                val opened = read(store)
                val current = requireNotNull(opened.job)
                if (retrySnapshot != null && opened.identity != retrySnapshot) throw IOException(STALE_RETRY)
                if ((retrySnapshot == null && current.status != JobStatus.ACTIVE) || current.output(plan.id) != output) {
                    return@withContext
                }
                // An older marker matched to an acknowledged attempt is safe to remove. An
                // unknown create stays blocked, even when the provider returned no usable URI.
                if (files.unconfirmedReservation(output)) return@withContext
                // Let Cancel win during read-only first-delivery checks before authorizing creation.
                val preparedCreate = if (retrySnapshot == null && documents is RegularBatchCreatePreflight) {
                    documents.prepareCreate(plan)
                } else null
                var created: RegularBatchExport.Destination? = null
                val authorization = store.withCurrentSnapshot(requireNotNull(opened.identity)) {
                    active.ensureActive()
                    if (files.unconfirmedReservation(output)) {
                        throw IOException("Destination setup remains unconfirmed for this output.")
                    }
                    files.releaseReservation(plan.id)
                    val reserve = { files.reserve(plan.id, attemptId) }
                    created = if (preparedCreate == null) documents.create(plan, reserve) else preparedCreate(reserve)
                }
                if (authorization is RegularBatchExportStore.Result.Failed) {
                    if (retrySnapshot != null) throw IOException(STALE_RETRY)
                    return@withContext
                }
                val target = requireNotNull(created)
                val attempt = Attempt(attemptId, target)
                val copying = if (retrySnapshot == null) change(store, allowCanceled = true) {
                    it.beginCopy(it.revision, plan.id, attempt)
                } else {
                    val next = current.beginFreshCopy(current.revision, plan.id, requireNotNull(uncertainAttempt), attempt)
                    if (next !is Update.Accepted) throw IOException("The batch state changed before this action.")
                    requireNotNull(committed(store, retrySnapshot, next.job).job)
                }
                // A target without an acknowledged COPYING attempt retains its reservation.
                if (copying.output(plan.id)?.currentAttempt != attempt) return@withContext
                files.releaseReservation(plan.id)
                val measured = try {
                    if (plan.nativePrecision) {
                        withVerifiedNativeOriginal(source, {}) { original ->
                            val originals = nativeOriginalIdentities(current, source, original) {}
                            documents.writeNativePng16(target, originals).use { destination ->
                                transfer(input, destination, stage.bytes.length)
                            }
                            // Refresh the other URI bindings after a provider write before acknowledging delivery.
                            val readbackOriginals = nativeOriginalIdentities(current, source, original) {}
                            documents.readNativeDelivery(target, readbackOriginals).use { digest(it, stage.bytes.length) {} }
                        }
                    } else {
                        documents.write(target).use { destination -> transfer(input, destination, stage.bytes.length) }
                        documents.read(target).use { digest(it, stage.bytes.length) {} }
                    }
                } catch (_: Exception) {
                    null
                }
                if (measured != null && measured == stage.bytes) {
                    change(store) { it.verify(it.revision, plan.id, Publication(attempt.id, target, measured)) }
                    files.removeStage(stage)
                } else {
                    change(store) { it.markUncertain(it.revision, plan.id, attempt.id) }
                }
            }
        }
    }

    private fun <T> withVerifiedNativeOriginal(
        original: RegularCatalog.SourceAsset, checkActive: () -> Unit, action: (NativeBatchFileIdentity) -> T
    ): T {
        val descriptor = context.contentResolver.openAssetFileDescriptor(Uri.parse(original.uri), "r")
            ?: throw IOException("The native Catalog original could not be checked.")
        return descriptor.use {
            val originalStat = Os.fstat(it.fileDescriptor)
            if (!OsConstants.S_ISREG(originalStat.st_mode)) {
                throw IOException("The Catalog original must be a readable regular document for protected batch export.")
            }
            it.createInputStream().use { source ->
                if (digest(source, original.byteLength, check = checkActive) != Bytes(original.sha256, original.byteLength)) {
                    throw IOException("The Catalog original changed after this batch was frozen.")
                }
                action(nativeBatchFileIdentity(originalStat))
            }
        }
    }

    private fun nativeOriginalIdentities(
        batch: RegularBatchExport, owner: RegularCatalog.SourceAsset, ownerIdentity: NativeBatchFileIdentity,
        checkActive: () -> Unit
    ): Set<NativeBatchFileIdentity> {
        val visited = hashSetOf(owner.uri)
        val identities = hashSetOf(ownerIdentity)
        for (item in batch.items) {
            val uri = item.source.uri
            if (!visited.add(uri)) continue
            checkActive()
            val descriptor = context.contentResolver.openAssetFileDescriptor(Uri.parse(uri), "r")
                ?: throw IOException("A selected native Catalog original could not be checked.")
            val identity = descriptor.use {
                val stat = Os.fstat(it.fileDescriptor)
                if (!OsConstants.S_ISREG(stat.st_mode)) {
                    throw IOException("Selected native Catalog originals must be readable regular documents.")
                }
                nativeBatchFileIdentity(stat)
            }
            identities.add(identity)
        }
        checkActive()
        return identities
    }

    private suspend fun change(
        store: RegularBatchExportStore, allowCanceled: Boolean = false, move: (RegularBatchExport) -> Update
    ): RegularBatchExport {
        repeat(2) {
            val before = read(store)
            val job = requireNotNull(before.job)
            if (allowCanceled && job.status != JobStatus.ACTIVE) return job
            when (val next = move(job)) {
                is Update.Rejected -> throw IOException("The batch state changed before this action.")
                is Update.Accepted -> {
                    val written = tryCommit(store, before.identity, next.job)
                    if (written != null) return requireNotNull(written.job)
                }
            }
        }
        throw IOException("The batch changed before this action could be saved.")
    }

    private suspend fun committed(
        store: RegularBatchExportStore, expected: RegularBatchExportCodec.Identity?,
        job: RegularBatchExport
    ): RegularBatchExportStore.Snapshot =
        tryCommit(store, expected, job) ?: throw IOException("Another batch writer changed this job.")

    private suspend fun tryCommit(
        store: RegularBatchExportStore, expected: RegularBatchExportCodec.Identity?,
        job: RegularBatchExport
    ): RegularBatchExportStore.Snapshot? = when (val result = store.commit(expected, job)) {
        is RegularBatchExportStore.Result.Ok -> result.snapshot
        is RegularBatchExportStore.Result.Failed -> when (result.reason) {
            RegularBatchExportStore.Failure.STALE -> null
            RegularBatchExportStore.Failure.PUBLICATION_UNVERIFIED -> {
                val observed = read(store)
                if (result.attemptedIdentity == null || observed.identity != result.attemptedIdentity ||
                    observed.job?.snapshot != job.snapshot) throw IOException("The batch journal publication is unconfirmed.")
                observed
            }
            else -> throw IOException("The batch journal could not record this action.")
        }
    }

    private suspend fun read(store: RegularBatchExportStore): RegularBatchExportStore.Snapshot =
        when (val loaded = store.load()) {
            is RegularBatchExportStore.Result.Ok -> loaded.snapshot
            is RegularBatchExportStore.Result.Failed -> throw IOException("The batch journal could not be read.")
        }

    private fun state(job: RegularBatchExport): State {
        val files = stages(job.jobId)
        val unresolved = linkedSetOf<UUID>()
        val skippable = linkedMapOf<UUID, UUID>()
        for (item in job.items) for (output in item.outputs) {
            if (output.phase != Phase.PLANNED && output.phase != Phase.UNCERTAIN &&
                !output.canSkipUnconfirmedDestination && !output.canSkipFailedPreparation) continue
            val reservation = files.unresolvedReservation(output) ?: continue
            unresolved += output.plan.id
            val attemptId = reservation.attemptId
            if (attemptId != null && output.canSkipUnconfirmedDestination &&
                (job.status == JobStatus.ACTIVE || job.status == JobStatus.CANCELED)) {
                skippable[output.plan.id] = attemptId
            }
        }
        val warning = if (job.awaitingStorage)
            "Batch paused for storage. Free space or resolve pending writes to continue." else null
        return State(job, unresolved, warning, skippable)
    }

    private fun stages(id: UUID) = StageFiles(context, id, availableStageBytes)

    private fun store(id: UUID) = RegularBatchExportStore(context, id)

    private fun activeId(): UUID? = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        .getString(ACTIVE, null)?.let { UUID.fromString(it) }

    private fun setActive(id: UUID) {
        val prefs = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        if (!prefs.edit().putString(ACTIVE, id.toString()).commit() || activeId() != id) {
            throw IOException("The active batch could not be recorded.")
        }
    }

    private suspend fun <T> serialized(block: suspend () -> T): T =
        withContext(Dispatchers.IO) { worker.withLock { block() } }

    companion object {
        private const val PREFERENCES = "regular-batch-active"
        private const val ACTIVE = "job"
        private const val EXACT_STAGE_REFUSAL = "Could not restore the original staged bytes. No file was created."
        private const val STALE_RETRY = "The batch changed before this retry folder could be authorized."
        private val worker = Mutex()

        fun complete(job: RegularBatchExport): Boolean = job.items.all { item ->
            item.outputs.all { it.phase == Phase.VERIFIED || it.phase == Phase.SKIPPED }
        }

        private fun fileStem(name: String): String {
            val cleaned = name.map { if (it in "<>:\"/\\|?*" || it.isISOControl()) '_' else it }
                .joinToString("").take(48).dropLastWhile { Character.isHighSurrogate(it) }.trim().trimEnd('.')
            return cleaned.ifBlank { "Photo" }
        }
    }
}

private class StageStorageLimit : IOException("Not enough private storage to safely stage another batch output.")
private class StageOutputLimit : IOException("The batch output exceeds the supported single-file size.")

private fun Throwable.isStorageExhausted(): Boolean =
    generateSequence(this) { it.cause }.any {
        it is ErrnoException && (it.errno == OsConstants.ENOSPC || it.errno == OsConstants.EDQUOT)
    }

private class BatchPreparationFailure(val failure: Failure, cause: Throwable? = null) : IOException(null, cause)

private class BatchStageUnavailable(cause: IOException) :
    IOException("The local staged batch bytes could not be verified.", cause)

private class BatchStageDimensionsMismatch(cause: Throwable? = null) :
    IOException("The batch stage dimensions do not match its saved receipt. No output was changed.", cause)

private fun Stage.verifyDimensions(input: InputStream, plan: OutputPlan) {
    val expected = pixelSize ?: return
    val observed = try {
        RegularBatchImageHeader.read(input, bytes.length, plan.settings.format, plan.nativePrecision)
    } catch (error: IOException) {
        throw BatchStageDimensionsMismatch(error)
    } catch (error: IllegalArgumentException) {
        throw BatchStageDimensionsMismatch(error)
    }
    if (observed != expected) throw BatchStageDimensionsMismatch()
}

private class StageFiles(context: Context, jobId: UUID, private val availableBytes: (File) -> Long) {
    private val files = context.filesDir
    private val base = File(files, "regular-batch-stages")
    private val directory = File(base, jobId.toString())

    private fun encoded(id: UUID) = File(directory, id.toString() + ".image")
    private fun reservation(outputId: UUID) = File(directory, outputId.toString() + ".creation")

    private fun prepareDirectory() {
        NativeWorkFiles.mkdir(directory)
        NativeWorkFiles.syncDirectory(files)
        NativeWorkFiles.syncDirectory(base)
    }

    data class UnresolvedReservation(val attemptId: UUID?)

    fun unconfirmedReservation(output: Output): Boolean = unresolvedReservation(output) != null

    fun unresolvedReservation(output: Output): UnresolvedReservation? {
        val marker = reservation(output.plan.id)
        val path = marker.toPath()
        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return null
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || marker.length() != 36L) {
            return UnresolvedReservation(null)
        }
        val attempt = try {
            java.io.DataInputStream(Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)).use { input ->
                val bytes = ByteArray(36)
                input.readFully(bytes)
                val text = bytes.toString(Charsets.US_ASCII)
                UUID.fromString(text).takeIf {
                    input.read() == -1 && it.toString() == text &&
                        (it.mostSignificantBits != 0L || it.leastSignificantBits != 0L)
                }
            }
        } catch (_: Exception) { null }
        return if (attempt != null && output.attempts.any { it.id == attempt }) null
        else UnresolvedReservation(attempt)
    }

    fun cleanupUnreferenced(job: RegularBatchExport) {
        val keep = job.items.flatMap { it.outputs }.mapNotNullTo(HashSet()) {
            it.stage?.id?.takeUnless { _ -> it.phase == Phase.VERIFIED }
        }
        directory.listFiles().orEmpty().forEach { file ->
            val identity = try { UUID.fromString(file.name.substringBeforeLast('.')) }
                catch (_: IllegalArgumentException) { return@forEach }
            if (file.name != identity.toString() + ".part" &&
                (file.name != identity.toString() + ".image" || identity in keep)) return@forEach
            if (Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) file.delete()
        }
    }

    /** A durable create intent prevents a blind second create after an ambiguous provider response. */
    fun reserve(outputId: UUID, attemptId: UUID) {
        prepareDirectory()
        val marker = reservation(outputId)
        Files.createFile(marker.toPath())
        FileOutputStream(marker).use {
            it.write(attemptId.toString().toByteArray(Charsets.US_ASCII))
            it.fd.sync()
        }
        NativeWorkFiles.syncDirectory(directory)
    }

    fun releaseReservation(outputId: UUID) {
        val marker = reservation(outputId)
        if (Files.isRegularFile(marker.toPath(), LinkOption.NOFOLLOW_LINKS) && marker.delete()) {
            runCatching { NativeWorkFiles.syncDirectory(directory) }
        }
    }

    private fun remainingStageBytes(): Long {
        val stagedBytes = directory.listFiles().orEmpty().sumOf { file ->
            if (file.name.endsWith(".image") && Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS))
                file.length() else 0L
        }
        val storage = availableBytes(directory.takeIf { it.isDirectory } ?: files) - FREE_SPACE_RESERVE
        return minOf(MAX_JOB_STAGE_BYTES - stagedBytes, storage)
    }

    fun requireStageSpace() {
        if (remainingStageBytes() <= 0L) throw StageStorageLimit()
    }

    fun createStage(
        plan: OutputPlan, expectedSize: () -> StagePixelSize,
        check: () -> Unit, write: (OutputStream) -> Boolean
    ): Stage {
        prepareDirectory()
        val available = remainingStageBytes()
        if (available <= 0L) throw StageStorageLimit()
        val id = UUID.randomUUID()
        val part = File(directory, id.toString() + ".part")
        val target = encoded(id)
        var ownsTarget = false
        try {
            Files.createFile(part.toPath())
            val bytes = FileOutputStream(part).use { output ->
                var exceeded: IOException? = null
                val bounded = object : OutputStream() {
                    var size = 0L
                    private fun reserve(length: Int) {
                        check()
                        exceeded?.let { throw it }
                        exceeded = when {
                            size > RegularBatchExport.MAX_STAGE_BYTES - length -> StageOutputLimit()
                            size > available - length -> StageStorageLimit()
                            else -> null
                        }
                        exceeded?.let { throw it }
                        size += length
                    }
                    private fun writeToStage(length: Int, action: () -> Unit) {
                        reserve(length)
                        try {
                            action()
                        } catch (failure: IOException) {
                            // Some platform encoders turn a stream failure into a false return.
                            exceeded = failure
                            throw failure
                        }
                    }

                    override fun write(value: Int) = writeToStage(1) { output.write(value) }
                    override fun write(buffer: ByteArray, offset: Int, length: Int) =
                        writeToStage(length) { output.write(buffer, offset, length) }
                    override fun flush() = writeToStage(0) { output.flush() }
                }
                val complete = write(bounded)
                exceeded?.let { throw it }
                if (!complete) throw IOException("The batch encoder did not finish.")
                output.fd.sync()
                part.inputStream().use { digest(it, minOf(available, RegularBatchExport.MAX_STAGE_BYTES), check = check) }
            }
            check()
            val format = plan.settings.format
            val size = if (format.isOrdinaryRegularBatchOutput || plan.nativePrecision) {
                part.inputStream().use {
                    RegularBatchImageHeader.read(it, bytes.length, format, plan.nativePrecision)
                }.also {
                    if (it != expectedSize()) throw IOException("Batch encoder wrote unexpected dimensions.")
                }
            } else null
            check()
            Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            ownsTarget = true
            NativeWorkFiles.syncDirectory(directory)
            check()
            return Stage(id, bytes, size).also { ownsTarget = false }
        } finally {
            part.delete()
            if (ownsTarget) target.delete()
        }
    }

    fun openVerified(stage: Stage, plan: OutputPlan, check: () -> Unit): java.io.FileInputStream {
        val path = encoded(stage.id).toPath()
        val input = try {
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw IOException("The batch stage is missing.")
            path.toFile().inputStream()
        } catch (error: IOException) {
            throw BatchStageUnavailable(error)
        }
        try {
            if (digest(input, stage.bytes.length, check = check) != stage.bytes) throw IOException("Batch stage digest mismatch.")
            input.channel.position(0)
            if (stage.pixelSize != null) {
                check()
                stage.verifyDimensions(input, plan)
                input.channel.position(0)
            }
            return input
        } catch (failure: Throwable) {
            try { input.close() } catch (close: IOException) { failure.addSuppressed(close) }
            if (failure is IOException && failure !is BatchStageDimensionsMismatch) {
                throw BatchStageUnavailable(failure)
            }
            throw failure
        }
    }

    /** Keep the authority's existing stage ID and receipt while replacing only its exact staged bytes. */
    fun restoreStage(original: Stage, rebuilt: Stage) {
        require(original.id != rebuilt.id && original.bytes == rebuilt.bytes && original.pixelSize == rebuilt.pixelSize)
        val candidate = encoded(rebuilt.id).toPath()
        val target = encoded(original.id).toPath()
        if (!Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS) ||
            (Files.exists(target, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS))) {
            throw IOException("The private staged output could not be safely restored.")
        }
        Files.move(candidate, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        NativeWorkFiles.syncDirectory(directory)
    }

    fun removeStage(stage: Stage) {
        val target = encoded(stage.id)
        if (Files.isRegularFile(target.toPath(), LinkOption.NOFOLLOW_LINKS)) target.delete()
    }

    private companion object {
        const val MAX_JOB_STAGE_BYTES = 512L * 1024 * 1024
        const val FREE_SPACE_RESERVE = 64L * 1024 * 1024
    }
}

private fun digest(
    input: InputStream, limit: Long, copyTo: OutputStream? = null, check: () -> Unit
): Bytes {
    val hash = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    var length = 0L
    while (true) {
        check()
        val read = input.read(buffer, 0, minOf(buffer.size.toLong(), limit - length + 1).toInt())
        if (read < 0) break
        if (read == 0 || length > limit - read) throw IOException("The batch bytes exceed their verified length.")
        hash.update(buffer, 0, read)
        copyTo?.write(buffer, 0, read)
        length += read
    }
    if (length == 0L) throw IOException("The batch stream is empty.")
    return Bytes(hash.digest().joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }, length)
}

private fun transfer(input: InputStream, output: OutputStream, expected: Long) {
    val buffer = ByteArray(64 * 1024)
    var remaining = expected
    while (remaining > 0L) {
        val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
        if (read <= 0) throw IOException("The batch stage ended while copying.")
        output.write(buffer, 0, read)
        remaining -= read
    }
    if (input.read() != -1) throw IOException("The batch stage changed while copying.")
    output.flush()
}
